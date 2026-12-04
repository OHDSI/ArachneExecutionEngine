package com.odysseusinc.arachne.executionengine.execution.r;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.command.LogContainerCmd;
import com.github.dockerjava.api.command.StopContainerCmd;
import com.github.dockerjava.api.command.WaitContainerCmd;
import com.github.dockerjava.api.command.WaitContainerResultCallback;
import com.github.dockerjava.api.exception.InternalServerErrorException;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.Stage;
import com.odysseusinc.arachne.executionengine.execution.RetainedStdout;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DockerOverseerTest {
    @Test
    void deadlineRetriesARejectedStopAfterLosingTheWaitStream() throws Exception {
        DockerClient client = mock(DockerClient.class, RETURNS_DEEP_STUBS);
        when(client.logContainerCmd("id")).thenReturn(mock(LogContainerCmd.class, RETURNS_SELF));
        WaitContainerCmd wait = mock(WaitContainerCmd.class);
        when(client.waitContainerCmd("id")).thenReturn(wait);
        when(wait.exec(any(WaitContainerResultCallback.class)))
                .thenThrow(new IllegalStateException("wait disconnected"));
        when(client.inspectContainerCmd("id").exec().getState().getStatus()).thenReturn("running");
        StopContainerCmd stop = mock(StopContainerCmd.class, RETURNS_SELF);
        when(client.stopContainerCmd("id")).thenReturn(stop);
        CountDownLatch retry = new CountDownLatch(1);
        CountDownLatch confirm = new CountDownLatch(1);
        doThrow(new InternalServerErrorException("stop rejected")).doAnswer(call -> {
            retry.countDown();
            assertTrue(confirm.await(10, TimeUnit.SECONDS));
            return null;
        }).when(stop).exec();

        DockerOverseer overseer = new DockerOverseer(1, client, Instant.now(), 1, new RetainedStdout(65536),
                CompletableFuture.completedFuture("id"), 50, (stage, log) -> { }, "test", 1);
        try {
            assertTrue(retry.await(10, TimeUnit.SECONDS));
            assertFalse(overseer.getResult().isDone());
            overseer.abort(); // An overlapping cancel shares the deadline's in-flight stop.
            confirm.countDown();
            var outcome = overseer.getResult().get(4, TimeUnit.SECONDS);
            assertEquals(Stage.EXECUTE, outcome.getStage());
            assertEquals("Docker execution timed out after 1 s", outcome.getError());
            verify(stop, times(2)).exec();
        } finally {
            confirm.countDown();
            overseer.getExecutor().shutdownNow();
        }
    }

    @Test
    void slowStopDoesNotBlockAbortAndFailedStopKeepsLiveContainerMonitored() throws Exception {
        DockerClient client = mock(DockerClient.class, RETURNS_DEEP_STUBS);
        when(client.logContainerCmd("id")).thenReturn(mock(LogContainerCmd.class, RETURNS_SELF));
        WaitContainerCmd wait = mock(WaitContainerCmd.class);
        when(client.waitContainerCmd("id")).thenReturn(wait);
        CountDownLatch waitFailure = new CountDownLatch(1);
        when(wait.exec(any(WaitContainerResultCallback.class))).thenAnswer(call -> {
            assertTrue(waitFailure.await(10, TimeUnit.SECONDS));
            throw new IllegalStateException("Docker wait timed out");
        });
        StopContainerCmd stop = mock(StopContainerCmd.class, RETURNS_SELF);
        when(client.stopContainerCmd("id")).thenReturn(stop);
        CountDownLatch releaseStop = new CountDownLatch(1);
        doAnswer(call -> {
            assertTrue(releaseStop.await(10, TimeUnit.SECONDS));
            throw new InternalServerErrorException("stop rejected");
        }).doAnswer(call -> null).when(stop).exec();
        CountDownLatch inspected = new CountDownLatch(1);
        InspectContainerResponse.ContainerState state = client.inspectContainerCmd("id").exec().getState();
        when(state.getStatus()).thenAnswer(call -> {
            inspected.countDown();
            return "running";
        });

        CountDownLatch stopError = new CountDownLatch(1);
        DockerOverseer overseer = new DockerOverseer(1, client, Instant.now(), 60, new RetainedStdout(65536),
                CompletableFuture.completedFuture("id"), 50, (stage, log) -> {
                    if (log.contains("stop rejected")) {
                        stopError.countDown();
                    }
                }, "test", 2);
        try {
            // Bound the invocation itself as well as its returned future.
            var ack = CompletableFuture.supplyAsync(overseer::abort).thenCompose(future -> future);
            assertEquals(Stage.ABORT, ack.get(2, TimeUnit.SECONDS).getStage());
            verify(stop, timeout(2000)).exec();
            overseer.abort();
            verify(stop, times(1)).exec();
            releaseStop.countDown();
            assertTrue(stopError.await(2, TimeUnit.SECONDS));
            waitFailure.countDown();
            assertTrue(inspected.await(2, TimeUnit.SECONDS));
            assertFalse(overseer.getResult().isDone());
            assertTrue(overseer.getStdout().contains("stop rejected"));
            overseer.abort();
            assertEquals(Stage.ABORTED, overseer.getResult().get(4, TimeUnit.SECONDS).getStage());
            verify(stop, times(2)).exec();
        } finally {
            releaseStop.countDown();
            waitFailure.countDown();
            overseer.getExecutor().shutdownNow();
        }
    }
}
