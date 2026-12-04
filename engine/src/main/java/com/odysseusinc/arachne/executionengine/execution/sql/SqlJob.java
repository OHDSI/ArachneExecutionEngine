package com.odysseusinc.arachne.executionengine.execution.sql;

import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisRequestTypeDTO;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.ExecutionOutcome;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.Stage;
import com.odysseusinc.arachne.executionengine.execution.AbstractOverseer;
import com.odysseusinc.arachne.executionengine.execution.RetainedStdout;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.SQLTimeoutException;
import java.time.Instant;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** Owns one worker's JDBC handles. No driver call or completion callback runs under the job lock. */
@Slf4j
final class SqlJob extends AbstractOverseer implements Runnable {
    private final ThreadPoolTaskExecutor workers;
    private final ScheduledExecutorService timer;
    private final int timeoutSeconds;
    private final CompletableFuture<Void> login = new CompletableFuture<>();
    private Supplier<ExecutionOutcome> work;
    private Thread connector;
    private Connection connection;
    private Statement statement;
    private volatile ExecutionOutcome stopped;
    private boolean finished;
    private volatile boolean datasourceAvailable;

    SqlJob(long id, RetainedStdout stdout, ThreadPoolTaskExecutor workers, ScheduledExecutorService timer,
           int timeoutSeconds) {
        super(id, (stage, text) -> {}, Instant.now(), null, 0, stdout, new CompletableFuture<>());
        this.workers = workers;
        this.timer = timer;
        this.timeoutSeconds = timeoutSeconds;
    }

    void submit(Supplier<ExecutionOutcome> work) {
        this.work = work;
        workers.execute(this);
    }

    @Override
    public void run() {
        Supplier<ExecutionOutcome> task;
        synchronized (this) {
            task = work;
            work = null;
        }
        if (task == null) {
            return; // Cancelled while queued.
        }
        ScheduledFuture<?> deadline = null;
        ExecutionOutcome value;
        try {
            deadline = timer.schedule(() -> stop(Stage.EXECUTE, "SQL execution timed out after " + timeoutSeconds + " s"),
                    timeoutSeconds, TimeUnit.SECONDS);
            value = task.get();
        } catch (Throwable failure) {
            log.error("Execution [{}] SQL worker failed ({})", id, failure.getClass().getSimpleName());
            value = new ExecutionOutcome(Stage.EXECUTE, "SQL worker failed: " + failure.getClass().getSimpleName(), getStdout());
        } finally {
            if (deadline != null) {
                deadline.cancel(false);
            }
        }
        synchronized (this) {
            finished = true;
            connection = null;
            statement = null;
        }
        if (stopped == null) {
            outcome.complete(value);
        } else {
            // Callback delivery and cleanup may block. The cancelled SQL worker has finished its JDBC work.
            Thread.startVirtualThread(() -> outcome.complete(stopped));
        }
    }

    Connection connect(Callable<Connection> open, Semaphore slots, int seconds) throws SQLException {
        synchronized (this) {
            checkRunning();
            if (!slots.tryAcquire()) {
                throw new SQLException("SQL connection attempts are at capacity");
            }
            connector = Thread.startVirtualThread(() -> {
                try {
                    Connection candidate = open.call();
                    synchronized (this) {
                        if (stopped == null && !finished) {
                            connection = candidate;
                            datasourceAvailable = true;
                            login.complete(null);
                            return;
                        }
                    }
                    candidate.close(); // A driver may finish login after timeout or cancellation.
                } catch (Throwable failure) {
                    login.completeExceptionally(failure);
                } finally {
                    slots.release();
                }
            });
        }
        try {
            login.get(seconds, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            stop(Stage.EXECUTE, "SQL connection timed out after " + seconds + " s");
        } catch (InterruptedException e) {
            stop(Stage.ABORTED, null);
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof SQLException sql) {
                throw sql;
            }
            throw new SQLException("SQL connection attempt failed");
        } finally {
            synchronized (this) {
                connector = null;
            }
        }
        synchronized (this) {
            checkRunning();
            return connection;
        }
    }

    synchronized void track(Statement active) throws SQLException {
        checkRunning();
        statement = active;
    }

    synchronized void clearStatement() {
        statement = null;
    }

    void jdbcFailure(SQLException error) {
        String state = error.getSQLState();
        if (error instanceof SQLTimeoutException || (state != null && state.startsWith("08"))) {
            datasourceAvailable = false;
        }
    }

    @Override
    public boolean canCollectCdmMetadata() {
        return !isStopped() && datasourceAvailable;
    }

    boolean isStopped() {
        return stopped != null;
    }

    void checkRunning() throws SQLException {
        if (stopped != null) {
            throw new SQLException("SQL execution stopped");
        }
    }

    @Override
    public CompletableFuture<ExecutionOutcome> abort() {
        stop(Stage.ABORTED, null);
        return outcome;
    }

    private void stop(String stage, String error) {
        Connection activeConnection;
        Statement activeStatement;
        Thread pendingLogin;
        boolean queued;
        synchronized (this) {
            if (finished || stopped != null) {
                return;
            }
            stopped = new ExecutionOutcome(stage, error, getStdout());
            queued = work != null;
            work = null;
            activeConnection = connection;
            activeStatement = statement;
            pendingLogin = connector;
            login.complete(null);
        }
        if (pendingLogin != null) {
            pendingLogin.interrupt();
        }
        if (queued) {
            workers.getThreadPoolExecutor().remove(this);
            Thread.startVirtualThread(() -> outcome.complete(stopped));
        }
        if (activeStatement != null) {
            Thread.startVirtualThread(() -> {
                try {
                    activeStatement.cancel();
                } catch (SQLException | RuntimeException | AbstractMethodError e) {
                    log.debug("Execution [{}] statement cancellation failed ({})", id, e.getClass().getSimpleName());
                }
            });
        }
        if (activeConnection != null) {
            // Independent of cancel(): a blocking driver must not prevent transport teardown.
            Thread.startVirtualThread(() -> {
                if (activeStatement != null) {
                    try {
                        outcome.get(1, TimeUnit.SECONDS);
                        return;
                    } catch (TimeoutException | ExecutionException ignored) {
                        // JDBC work is still in progress.
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                try {
                    activeConnection.abort(Runnable::run);
                } catch (SQLException | RuntimeException | AbstractMethodError e) {
                    try {
                        activeConnection.close();
                    } catch (SQLException closeError) {
                        log.warn("Execution [{}] connection close failed ({})", id, closeError.getClass().getSimpleName());
                    }
                }
            });
        }
    }

    @Override
    public AnalysisRequestTypeDTO getType() {
        return AnalysisRequestTypeDTO.SQL;
    }
}
