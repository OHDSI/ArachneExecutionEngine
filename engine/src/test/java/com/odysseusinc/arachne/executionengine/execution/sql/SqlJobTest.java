package com.odysseusinc.arachne.executionengine.execution.sql;

import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.ExecutionOutcome;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.Stage;
import com.odysseusinc.arachne.executionengine.execution.RetainedStdout;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

class SqlJobTest {
    private final ThreadPoolTaskExecutor workers = new ThreadPoolTaskExecutor();
    private final ScheduledThreadPoolExecutor deadlines = new ScheduledThreadPoolExecutor(1);

    @BeforeEach
    void start() {
        workers.setCorePoolSize(1);
        workers.setMaxPoolSize(1);
        workers.setQueueCapacity(1);
        workers.initialize();
    }

    @AfterEach
    void stop() {
        deadlines.shutdownNow();
        workers.shutdown();
    }

    private SqlJob job() {
        return new SqlJob(1, new RetainedStdout(128), workers, deadlines, 30);
    }

    @Test
    void queuedAbortRemovesTaskAndMakesQueueSpace() throws Exception {
        var release = new CountDownLatch(1);
        workers.execute(() -> await(release));
        var queued = job();
        try {
            queued.submit(() -> fail("Cancelled job ran"));
            assertThat(queued.abort().get(2, TimeUnit.SECONDS).getStage()).isEqualTo(Stage.ABORTED);
            var next = workers.submit(() -> 42);
            release.countDown();
            assertThat(next.get(2, TimeUnit.SECONDS)).isEqualTo(42);
        } finally {
            release.countDown();
        }
    }

    @Test
    void lateLoginClosesConnectionAfterWorkerHasBeenReleased() throws Exception {
        Connection late = mock(Connection.class);
        var release = new CountDownLatch(1);
        var slots = new Semaphore(1);
        var job = job();
        try {
            job.submit(() -> {
                try {
                    job.connect(() -> {
                        // Model a driver that ignores interruption until login returns.
                        while (release.getCount() != 0) {
                            try {
                                release.await();
                            } catch (InterruptedException ignored) { }
                        }
                        return late;
                    }, slots, 1);
                    return fail("Login exceeded its deadline");
                } catch (SQLException expected) {
                    return new ExecutionOutcome();
                }
            });
            assertThat(job.getResult().get(4, TimeUnit.SECONDS).getError()).contains("connection timed out");
            assertThat(workers.submit(() -> 42).get(1, TimeUnit.SECONDS)).isEqualTo(42);
            assertThat(slots.availablePermits()).isZero();
            release.countDown();
            verify(late, timeout(2000)).close();
        } finally {
            release.countDown();
        }
    }

    @Test
    void blockedStatementCancelDoesNotPreventConnectionAbortOrPrematurelyFinishTheJob() throws Exception {
        var running = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        var aborted = new CountDownLatch(1);
        var allowExit = new CountDownLatch(1);
        Connection conn = mock(Connection.class);
        Statement statement = mock(Statement.class);
        doAnswer(call -> { cancelled.countDown(); await(allowExit); return null; }).when(statement).cancel();
        doAnswer(call -> { aborted.countDown(); return null; }).when(conn).abort(any());
        var job = job();
        try {
            job.submit(() -> {
                try (var active = job.connect(() -> conn, new Semaphore(1), 5)) {
                    job.track(statement);
                    running.countDown();
                    await(allowExit);
                    return new ExecutionOutcome(Stage.COMPLETED, null, "");
                } catch (SQLException e) {
                    throw new AssertionError(e);
                }
            });
            await(running);
            var result = job.abort();
            await(cancelled);
            await(aborted);
            assertThat(result).isNotDone();
            allowExit.countDown();
            assertThat(result.get(2, TimeUnit.SECONDS).getStage()).isEqualTo(Stage.ABORTED);
            verify(conn).close();
            assertThat(workers.submit(() -> 42).get(1, TimeUnit.SECONDS)).isEqualTo(42);
        } finally {
            allowExit.countDown();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }
}
