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
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;

@Slf4j
@Getter
public class DockerOverseer extends AbstractOverseer {
    /**
     * Two threads: one blocks on awaitStatusCode for the whole run, the other runs the periodic log flush.
     */
    private final ScheduledExecutorService executor = new ScheduledThreadPoolExecutor(2) {{
        setRemoveOnCancelPolicy(true);
    }};
    private final CompletableFuture<String> init;

    /**
     * Last position in stdout that was submitted to callback.
     */
    private int pos;
    private final DockerClient client;
    // True only when Docker confirmed the stop. A failed request can be retried.
    private volatile CompletableFuture<Boolean> stopAttempt;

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
        // Flush logs to the callback periodically (one pool thread).
        executor.scheduleWithFixedDelay(this::writeLogs, updateInterval, updateInterval, TimeUnit.MILLISECONDS);
        // Block on the wait on our OWN pool (another thread), not on the shared analysisTaskExecutor.
        executor.execute(() -> awaitAndComplete(containerId, timeoutSec));
    }

    private void awaitAndComplete(String containerId, int timeoutSec) {
        try (WaitContainerResultCallback wait = new WaitContainerResultCallback();
             ResultCallback.Adapter<Frame> logs = logAdapter(id, stdout)) {
            client.logContainerCmd(containerId).withStdOut(true).withStdErr(true).withFollowStream(true).exec(logs);
            int exitCode = client.waitContainerCmd(containerId).exec(wait).awaitStatusCode(timeoutSec, TimeUnit.SECONDS);
            completeFromExit(exitCode);
        } catch (Exception e) {
            log.error("Execution [{}] error waiting for container", id, e);
            if (stopAttempt == null) {
                outcome.complete(new ExecutionOutcome(Stage.EXECUTE, e.getMessage(), stdout.toString()));
            } else {
                checkAfterWaitFailure(containerId, e);
            }
        }
    }

    private void checkAfterWaitFailure(String containerId, Exception waitError) {
        // A wait timeout or a disconnected daemon says nothing about whether R is still running.
        CompletableFuture<Boolean> attempt = stopAttempt;
        if (Boolean.TRUE.equals(attempt.getNow(false))) {
            finish(Stage.ABORTED, null);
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
            finishAfterExit(attempt, waitError.getMessage());
            return;
        } catch (RuntimeException e) {
            log.warn("Execution [{}] unable to inspect container: {}", id, e.getMessage());
        }
        executor.schedule(() -> checkAfterWaitFailure(containerId, waitError), 1, TimeUnit.SECONDS);
    }

    private void completeFromExit(int exitCode) {
        log.info("Execution [{}] Rscript exit code {}", id, exitCode);
        CompletableFuture<Boolean> attempt = stopAttempt;
        if (exitCode == 0) {
            finish(Stage.COMPLETED, null);
        } else if (attempt == null) {
            finish(Stage.EXECUTE, "Exit code " + exitCode);
        } else {
            finishAfterExit(attempt, "Exit code " + exitCode);
        }
    }

    private void finishAfterExit(CompletableFuture<Boolean> attempt, String exitError) {
        // Exit is confirmed. A stalled stop response must not hold the final result forever.
        attempt.copy().completeOnTimeout(false, killTimeoutSec, TimeUnit.SECONDS)
                .thenAccept(stopped -> finish(stopped ? Stage.ABORTED : Stage.EXECUTE, stopped ? null : exitError));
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
        if (stopAttempt == null || Boolean.FALSE.equals(stopAttempt.getNow(null))) {
            CompletableFuture<Boolean> attempt = new CompletableFuture<>();
            stopAttempt = attempt;
            init.whenCompleteAsync((containerId, failure) -> {
                if (failure != null || outcome.isDone()) {
                    attempt.complete(false);
                    return;
                }
                try {
                    client.stopContainerCmd(containerId).withTimeout(0).exec();
                    attempt.complete(true);
                    // Docker confirmed termination. Give the wait stream time to deliver the exit
                    // code and final logs, even if its connection never returns.
                    CompletableFuture.delayedExecutor(killTimeoutSec, TimeUnit.SECONDS).execute(() -> {
                        if (!outcome.isDone()) {
                            finish(Stage.ABORTED, null);
                        }
                    });
                } catch (RuntimeException e) {
                    String message = "Unable to stop Docker container: " + e.getMessage();
                    log.warn("Execution [{}] {}", id, message);
                    stdout.append("\n").append(message).append("\n");
                    attempt.complete(false);
                }
            }, Thread::startVirtualThread);
        }
        return CompletableFuture.completedFuture(new ExecutionOutcome(Stage.ABORT, null, stdout.toString()));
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
