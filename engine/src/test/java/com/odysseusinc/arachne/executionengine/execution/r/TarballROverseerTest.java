package com.odysseusinc.arachne.executionengine.execution.r;

import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.ExecutionOutcome;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.Stage;
import com.odysseusinc.arachne.executionengine.execution.RetainedStdout;
import java.io.InputStream;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TarballROverseerTest {
    private final Process process = mock(Process.class);

    private TarballROverseer start(int updateInterval) {
        when(process.getInputStream()).thenReturn(InputStream.nullInputStream());
        return new TarballROverseer(1L, process, 60, (stage, log) -> {}, updateInterval,
                Instant.now(), "test", 1, new RetainedStdout(65536));
    }

    @Test
    void lateAbortPreservesExitBeforeFirstPoll() throws Exception {
        when(process.exitValue()).thenReturn(3);
        TarballROverseer overseer = start(60_000);
        ExecutionOutcome result = overseer.abort().get(2, TimeUnit.SECONDS);
        assertEquals(Stage.EXECUTE, result.getStage());
        assertEquals("Exit code 3", result.getError());
        verify(process, never()).destroyForcibly();
    }

    @Test
    void confirmedAbortRepliesBeforeJailCleanupFinishes() throws Exception {
        when(process.isAlive()).thenReturn(true);
        when(process.destroyForcibly()).thenReturn(process);
        when(process.waitFor(anyLong(), eq(TimeUnit.NANOSECONDS))).thenReturn(true);
        when(process.exitValue()).thenReturn(137);
        TarballROverseer overseer = start(60_000);
        CountDownLatch cleanupStarted = new CountDownLatch(1);
        CountDownLatch releaseCleanup = new CountDownLatch(1);
        overseer.whenComplete((result, failure) -> {
            cleanupStarted.countDown();
            try {
                assertTrue(releaseCleanup.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        });
        try {
            var response = overseer.abort();
            assertTrue(cleanupStarted.await(2, TimeUnit.SECONDS));
            assertEquals(Stage.ABORTED, response.get(1, TimeUnit.SECONDS).getStage());
            assertFalse(overseer.getResult().isDone());
        } finally {
            releaseCleanup.countDown();
        }
        assertEquals(Stage.ABORTED, overseer.getResult().get(2, TimeUnit.SECONDS).getStage());
    }

    @Test
    void killTimeoutLeavesFinalizersPendingUntilRealExit() throws Exception {
        AtomicBoolean alive = new AtomicBoolean(true);
        when(process.isAlive()).thenAnswer(call -> alive.get());
        when(process.destroyForcibly()).thenReturn(process);
        when(process.exitValue()).thenReturn(3);
        TarballROverseer overseer = start(20);
        var aliveAtCleanup = overseer.getResult().thenApply(result -> alive.get());
        try {
            ExecutionOutcome attempt = overseer.abort().get(2, TimeUnit.SECONDS);
            assertEquals(Stage.ABORT, attempt.getStage());
            assertEquals("Timed out waiting for termination", attempt.getError());
            assertFalse(aliveAtCleanup.isDone());
        } finally {
            alive.set(false);
        }
        assertFalse(aliveAtCleanup.get(2, TimeUnit.SECONDS));
        assertEquals("Exit code 3", overseer.getResult().join().getError());
    }
}
