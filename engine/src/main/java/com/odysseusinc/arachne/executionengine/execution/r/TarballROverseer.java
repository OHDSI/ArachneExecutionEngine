package com.odysseusinc.arachne.executionengine.execution.r;

import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisRequestTypeDTO;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.ExecutionOutcome;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.Stage;
import com.odysseusinc.arachne.executionengine.execution.AbstractOverseer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class TarballROverseer extends AbstractOverseer {
    private final ScheduledExecutorService executor = new ScheduledThreadPoolExecutor(1) {{
        setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }};

    private final Process process;
    private final BufferedReader reader;
    private CompletableFuture<ExecutionOutcome> abortAttempt;

    /**
     * Creates a new process overseer.
     *  @param id             Execution identifier, for logging.
     * @param process        Process to manage
     * @param timeout        Timeout (in seconds). Once this amount of time is passed, the process will be terminated.
     * @param callback       Consumer to send progress. First argument is current stage, second is log.
     * @param updateInterval Log polling interval, in milliseconds.
     * @param started        The moment when execution has been requested
     * @param environment    Id of the descriptor used for execution
     * @param killTimeout    Timeout (in seconds to wait for the process to die after trying to kill it).
     */
    public TarballROverseer(
            long id, Process process, int timeout, BiConsumer<String, String> callback, int updateInterval, Instant started, String environment, int killTimeout
    ) {
        super(id, callback, started, environment, killTimeout, new StringBuffer(), new CompletableFuture<ExecutionOutcome>());
        this.process = process;

        reader = new BufferedReader(new InputStreamReader(process.getInputStream()));
        executor.schedule(() -> {
            if (process.isAlive()) {
                log.info("Terminating [{}] after {} seconds of inactivity", id, timeout);
                terminate(false);
            }
        }, timeout, TimeUnit.SECONDS);
        log.info("For [{}], initialized watchdog job with {} seconds timeout", id, timeout);

        executor.scheduleAtFixedRate(() -> writeLogs(Stage.EXECUTE), updateInterval, updateInterval, TimeUnit.MILLISECONDS);
    }

    @Override
    public AnalysisRequestTypeDTO getType() {
        return AnalysisRequestTypeDTO.R;
    }

    @Override
    public synchronized CompletableFuture<ExecutionOutcome> abort() {
        if (outcome.isDone()) {
            return result;
        }
        if (abortAttempt == null || abortAttempt.isDone()) {
            // Serialize kill, log reads and exit observation on the overseer's own executor.
            abortAttempt = CompletableFuture.supplyAsync(() -> terminate(true), executor);
        }
        return abortAttempt;
    }

    private ExecutionOutcome terminate(boolean requested) {
        if (process.isAlive()) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(killTimeoutSec);
            try {
                // The tarball launcher is a shell. Let it reap its children before killing it
                // so that cleanup cannot remove a jail that still has R running inside.
                for (ProcessHandle child : process.children().toList()) {
                    killTree(child, deadline);
                }
                if (!process.destroyForcibly().waitFor(remaining(deadline), TimeUnit.NANOSECONDS)) {
                    throw new TimeoutException();
                }
            } catch (TimeoutException | InterruptedException | ExecutionException | RuntimeException e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                String message = e instanceof TimeoutException ? "Timed out waiting for termination"
                        : "Unable to terminate process: " + e;
                log.warn("Execution [{}] {}", id, message);
                callback.accept(Stage.ABORT, message);
                return new ExecutionOutcome(Stage.ABORT, message, stdout.toString());
            }
            readLogs(Stage.ABORT);
            complete(requested && process.exitValue() != 0 ? Stage.ABORTED : exitStage());
        } else {
            writeLogs(Stage.EXECUTE);
        }
        return outcome.join();
    }

    private static long remaining(long deadline) {
        return Math.max(0, deadline - System.nanoTime());
    }

    private static void killTree(ProcessHandle process, long deadline)
            throws InterruptedException, ExecutionException, TimeoutException {
        for (ProcessHandle child : process.children().toList()) {
            killTree(child, deadline);
        }
        if (process.isAlive()) {
            process.destroyForcibly();
            process.onExit().get(remaining(deadline), TimeUnit.NANOSECONDS);
        }
    }

    private void writeLogs(String stage) {
        readLogs(stage);
        if (!process.isAlive()) {
            complete(exitStage());
        }
    }

    private void readLogs(String stage) {
        try {
            char[] buffer = new char[1024];
            StringBuilder sb = new StringBuilder();
            while (reader.ready()) {
                int read = reader.read(buffer);
                if (read < 0) {
                    break;
                }
                sb.append(buffer, 0, read);
            }
            if (sb.length() != 0) {
                String delta = sb.toString();
                log.info("STDOUT [{}]:\n{}", id, delta);
                stdout.append(delta);
                callback.accept(stage, delta);
            }
        } catch (IOException | RuntimeException e) {
            log.warn("Execution [{}] unable to deliver process log", id, e);
        }
    }

    private String exitStage() {
        return process.exitValue() == 0 ? Stage.COMPLETED : Stage.EXECUTE;
    }

    private void complete(String stage) {
        String error = Stage.EXECUTE.equals(stage) ? "Exit code " + process.exitValue() : null;
        outcome.complete(new ExecutionOutcome(stage, error, stdout.toString()));
        synchronized (this) {
            executor.shutdown();
        }
    }
}
