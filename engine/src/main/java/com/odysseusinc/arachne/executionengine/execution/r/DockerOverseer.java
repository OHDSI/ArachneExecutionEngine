package com.odysseusinc.arachne.executionengine.execution.r;

import static com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisRequestTypeDTO.R;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.WaitContainerResultCallback;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.Frame;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisRequestTypeDTO;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.ExecutionOutcome;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.Stage;
import com.odysseusinc.arachne.executionengine.execution.AbstractOverseer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;

@Slf4j
@Getter
public class DockerOverseer extends AbstractOverseer {
    // Keep the deadline runnable even while a log callback is blocked.
    private final ScheduledExecutorService executor = new ScheduledThreadPoolExecutor(2) {{
        setRemoveOnCancelPolicy(true);
        setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }};
    private final CompletableFuture<String> init;

    /**
     * Last position in stdout that was submitted to callback.
     */
    private int pos;
    private final DockerClient client;
    // True only when Docker confirmed the stop. A failed request can be retried.
    private record StopAttempt(String timeoutError, CompletableFuture<Boolean> confirmed) { }
    @Getter(AccessLevel.NONE)
    private volatile StopAttempt requestedStop;

    public CompletableFuture<Boolean> getStopAttempt() {
        StopAttempt attempt = requestedStop;
        return attempt == null ? null : attempt.confirmed();
    }

    public DockerOverseer(
            long id, DockerClient client, Instant started, int timeoutSec, StringBuffer stdout, CompletableFuture<String> init,
            int updateInterval, BiConsumer<String, String> callback, String image, int killTimeoutSec
    ) {
        super(id, callback, started, image, killTimeoutSec, stdout, new CompletableFuture<>());
        pos = stdout.length();
        this.client = client;
        this.init = init;

        // Shut the executor down exactly once, when the run ends (no leak).
        outcome.whenComplete((r, t) -> executor.shutdown());

        // Only REGISTER the container-startup handler here; it never blocks, so the shared pool thread is freed instantly.
        init.whenComplete((containerId, throwable) -> {
            if (throwable != null) {
                onInitFailed(throwable);
            } else {
                onContainerStarted(containerId, timeoutSec, updateInterval);
            }
        });
    }

    private void onInitFailed(Throwable throwable) {
        String out = stdout.append("\r\n").append(ExceptionUtils.getStackTrace(throwable)).toString();
        outcome.complete(new ExecutionOutcome(Stage.INITIALIZE, throwable.getMessage(), out));
    }

    private void onContainerStarted(String containerId, int timeoutSec, int updateInterval) {
        executor.scheduleWithFixedDelay(this::writeLogs, updateInterval, updateInterval, TimeUnit.MILLISECONDS);
        String timeoutError = "Docker execution timed out after " + timeoutSec + " s";
        // Retry an unsuccessful stop while Docker still owns the workload.
        executor.scheduleWithFixedDelay(() -> requestStop(timeoutError), timeoutSec, 5, TimeUnit.SECONDS);
        Thread.startVirtualThread(() -> awaitAndComplete(containerId));
    }

    private void awaitAndComplete(String containerId) {
        try (WaitContainerResultCallback wait = new WaitContainerResultCallback();
             ResultCallback.Adapter<Frame> logs = logAdapter(id, stdout)) {
            client.logContainerCmd(containerId).withStdOut(true).withStdErr(true).withFollowStream(true).exec(logs);
            client.waitContainerCmd(containerId).exec(wait);
            // A confirmed stop can finish the job even when the daemon's wait stream stalls.
            outcome.whenComplete((r, t) -> IOUtils.closeQuietly(wait));
            completeFromExit(wait.awaitStatusCode());
        } catch (Exception e) {
            if (!outcome.isDone()) {
                log.warn("Execution [{}] lost the Docker wait stream", id, e);
                checkAfterWaitFailure(containerId, e);
            }
        }
    }

    private void checkAfterWaitFailure(String containerId, Exception waitError) {
        if (outcome.isDone()) {
            return;
        }
        // Losing the wait stream alone never establishes that the workload exited.
        StopAttempt attempt = requestedStop;
        if (attempt != null && Boolean.TRUE.equals(attempt.confirmed().getNow(false))) {
            finishStopped(attempt);
            return;
        }
        try {
            InspectContainerResponse.ContainerState state = client.inspectContainerCmd(containerId).exec().getState();
            if ("exited".equals(state.getStatus()) || "dead".equals(state.getStatus())) {
                completeFromExit(state.getExitCodeLong().intValue());
                return;
            }
        } catch (NotFoundException gone) {
            // Production containers are auto-removed. Stop may still be receiving its HTTP response.
            finishAfterExit(requestedStop, Stage.EXECUTE, waitError.getMessage());
            return;
        } catch (RuntimeException e) {
            log.warn("Execution [{}] unable to inspect container: {}", id, e.getMessage());
        }
        executor.schedule(() -> checkAfterWaitFailure(containerId, waitError), 1, TimeUnit.SECONDS);
    }

    private void completeFromExit(int exitCode) {
        log.info("Execution [{}] Rscript exit code {}", id, exitCode);
        String stage = exitCode == 0 ? Stage.COMPLETED : Stage.EXECUTE;
        String error = exitCode == 0 ? null : "Exit code " + exitCode;
        StopAttempt attempt = requestedStop;
        if (exitCode == 0 && attempt != null && attempt.timeoutError() == null) {
            // Preserve a normal completion that raced with explicit cancellation.
            finish(stage, error);
        } else {
            finishAfterExit(attempt, stage, error);
        }
    }

    private void finishAfterExit(StopAttempt attempt, String stage, String error) {
        if (attempt == null) {
            finish(stage, error);
            return;
        }
        // Exit is confirmed. A stalled stop response must not hold the final result forever.
        attempt.confirmed().copy().completeOnTimeout(false, killTimeoutSec, TimeUnit.SECONDS)
                .thenAccept(stopped -> {
                    if (stopped) {
                        finishStopped(attempt);
                    } else {
                        finish(stage, error);
                    }
                });
    }

    private void finishStopped(StopAttempt attempt) {
        finish(attempt.timeoutError() == null ? Stage.ABORTED : Stage.EXECUTE, attempt.timeoutError());
    }

    private void finish(String stage, String error) {
        writeLogs();
        outcome.complete(new ExecutionOutcome(stage, error, stdout.toString()));
    }

    @Override
    public synchronized CompletableFuture<ExecutionOutcome> abort() {
        if (outcome.isDone()) {
            return result;
        }
        requestStop(null);
        return CompletableFuture.completedFuture(new ExecutionOutcome(Stage.ABORT, null, stdout.toString()));
    }

    private synchronized void requestStop(String timeoutError) {
        if (outcome.isDone() || (requestedStop != null && !Boolean.FALSE.equals(requestedStop.confirmed().getNow(null)))) {
            return;
        }
        StopAttempt attempt = new StopAttempt(timeoutError, new CompletableFuture<>());
        requestedStop = attempt;
        init.whenCompleteAsync((containerId, failure) -> {
            if (failure != null || outcome.isDone()) {
                attempt.confirmed().complete(false);
                return;
            }
            try {
                client.stopContainerCmd(containerId).withTimeout(0).exec();
                attempt.confirmed().complete(true);
                // Give a healthy wait stream time to deliver the exit status and final logs.
                CompletableFuture.delayedExecutor(killTimeoutSec, TimeUnit.SECONDS).execute(() -> {
                    if (!outcome.isDone()) {
                        finishStopped(attempt);
                    }
                });
            } catch (RuntimeException e) {
                String message = "Unable to stop Docker container: " + e.getMessage();
                log.warn("Execution [{}] {}", id, message);
                stdout.append("\n").append(message).append("\n");
                attempt.confirmed().complete(false);
            }
        }, Thread::startVirtualThread);
    }

    private static ResultCallback.Adapter<Frame> logAdapter(long id, StringBuffer stdout) {
        return new ResultCallback.Adapter<>() {
            @Override
            public void onNext(Frame item) {
                super.onNext(item);
                String output = new String(item.getPayload(), StandardCharsets.UTF_8);
                log.debug("Execution [{}] STDOUT: {}", id, output.trim());
                stdout.append(output);
            }

            @Override
            public void onError(Throwable throwable) {
                if (!(throwable instanceof NotFoundException)) {
                    log.error("Execution [{}] error: {}", id, throwable.getMessage(), throwable);
                    stdout.append("Execution error: ").append(throwable.getMessage());
                    super.onError(throwable);
                }
            }
        };
    }

    @Override
    public AnalysisRequestTypeDTO getType() {
        return R;
    }

    private void writeLogs() {
        String delta;
        synchronized (stdout) {
            int length = stdout.length();
            if (length == pos) {
                return;
            }
            delta = stdout.substring(pos, length);
            pos = length;
        }
        try {
            callback.accept(Stage.EXECUTE, delta);
        } catch (RuntimeException e) {
            log.warn("Execution [{}] log callback failed", id, e);
        }
    }
}
