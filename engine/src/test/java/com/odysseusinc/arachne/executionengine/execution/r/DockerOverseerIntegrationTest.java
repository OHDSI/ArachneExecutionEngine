package com.odysseusinc.arachne.executionengine.execution.r;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.CreateContainerResponse;
import com.github.dockerjava.api.command.PullImageResultCallback;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientImpl;
import com.github.dockerjava.httpclient5.ApacheDockerHttpClient;
import com.github.dockerjava.transport.DockerHttpClient;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.ExecutionOutcome;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.Stage;
import com.odysseusinc.arachne.executionengine.execution.RetainedStdout;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Integration test for {@link DockerOverseer}. Requires a running Docker daemon; the whole class is
 * skipped (assumption aborted) when Docker is not reachable. Each test starts a real short-lived
 * container running actual R code and asserts the resulting {@link ExecutionOutcome} status.
 */
class DockerOverseerIntegrationTest {

    private static final String IMAGE = "r-base:4.4.1";
    private static final int TIMEOUT_SEC = 120;
    private static final int UPDATE_INTERVAL_MS = 500;
    private static final int KILL_TIMEOUT_SEC = 10;

    private static DockerClient client;
    private final List<String> startedContainers = new ArrayList<>();

    @BeforeAll
    static void setUp() throws InterruptedException {
        try {
            DefaultDockerClientConfig config = DefaultDockerClientConfig.createDefaultConfigBuilder().build();
            DockerHttpClient httpClient = new ApacheDockerHttpClient.Builder()
                    .dockerHost(config.getDockerHost())
                    .sslConfig(config.getSSLConfig())
                    .maxConnections(10)
                    .build();
            client = DockerClientImpl.getInstance(config, httpClient);
            client.pingCmd().exec();
        } catch (RuntimeException e) {
            if (Boolean.getBoolean("requireDockerTests")) {
                throw e;
            }
            Assumptions.abort("Docker daemon is unavailable: " + e.getMessage());
        }
        ensureImage();
    }

    private static void ensureImage() throws InterruptedException {
        try {
            client.inspectImageCmd(IMAGE).exec();
        } catch (NotFoundException notPresent) {
            assertTrue(client.pullImageCmd(IMAGE).exec(new PullImageResultCallback()).awaitCompletion(3, TimeUnit.MINUTES),
                    "Timed out pulling " + IMAGE);
        }
    }

    @AfterEach
    void cleanUp() {
        for (String id : startedContainers) {
            try {
                client.removeContainerCmd(id).withForce(true).exec();
            } catch (RuntimeException alreadyGone) {
                // container used --rm and was auto-removed on exit, or never created
            }
        }
        startedContainers.clear();
    }

    @Test
    void completedOnSuccess() throws Exception {
        ExecutionOutcome outcome = runR("x <- 1:10; cat('sum:', sum(x), '\\n')").getResult().get(60, TimeUnit.SECONDS);

        assertEquals(Stage.COMPLETED, outcome.getStage());
        assertNull(outcome.getError());
        assertTrue(outcome.getStdout().contains("sum: 55"), "stdout should contain R computation result");
    }

    @Test
    void executeStageOnNonZeroExit() throws Exception {
        ExecutionOutcome outcome = runR("quit(status=3, save='no')").getResult().get(60, TimeUnit.SECONDS);

        assertEquals(Stage.EXECUTE, outcome.getStage());
        assertEquals("Exit code 3", outcome.getError());
    }

    @Test
    void abortedOnCancel() throws Exception {
        DockerOverseer overseer = runR("Sys.sleep(120)");

        ExecutionOutcome ack = overseer.abort().get(5, TimeUnit.SECONDS);
        assertEquals(Stage.ABORT, ack.getStage(), "abort() should acknowledge immediately with ABORT");

        ExecutionOutcome outcome = overseer.getResult().get(30, TimeUnit.SECONDS);
        assertEquals(Stage.ABORTED, outcome.getStage());
    }

    @Test
    void deadlineStopsTheContainerAndReportsAnExecutionError() throws Exception {
        DockerOverseer overseer = runR("Sys.sleep(120)", 2);
        String containerId = overseer.getInit().join();

        ExecutionOutcome outcome = overseer.getResult().get(30, TimeUnit.SECONDS);

        assertEquals(Stage.EXECUTE, outcome.getStage());
        assertEquals("Docker execution timed out after 2 s", outcome.getError());
        assertTrue(client.listContainersCmd().withIdFilter(List.of(containerId)).exec().isEmpty(),
                "The workload must stop before the timeout result becomes visible");
        assertEquals(outcome.getError(), overseer.abort().join().getError());
    }

    @Test
    void tarballProfileRecordsInodeExhaustionBeforeRDeletesItsTempDirectory() throws Exception {
        String profile;
        try (var input = getClass().getResourceAsStream("/tarball-quota.R")) {
            profile = new String(input.readAllBytes(), StandardCharsets.UTF_8).replace("@quotaMarker@", "probe");
        }
        String script = """
                cd /work
                printf '%s' "$1" > /tmp/profile.R
                export R_PROFILE_USER=/tmp/profile.R TMPDIR=/work
                check_error() {
                    printf x > probe
                    exec 3<>probe
                    rc=0
                    Rscript -e "$1" || rc=$?
                    test "$rc" = 1
                    test "$(stat -Lc %s /proc/self/fd/3)" = "$2"
                    test "$(stat -f -c %d /work)" -gt 0
                    exec 3>&-
                }
                check_error 'stop("unrelated analysis error")' 1
                check_error 'for (i in 1:64) stopifnot(file.create(as.character(i)))' 0
                """;
        var config = HostConfig.newHostConfig().withTmpFs(Map.of("/work", "size=1m,nr_inodes=32"));
        var result = runContainer(config, TIMEOUT_SEC, "sh", "-ec", script, "sh", profile)
                .getResult().get(60, TimeUnit.SECONDS);
        assertEquals(Stage.COMPLETED, result.getStage(), result.getStdout());
    }

    private DockerOverseer runR(String rExpr) {
        return runR(rExpr, TIMEOUT_SEC);
    }

    private DockerOverseer runR(String rExpr, int timeoutSec) {
        return runContainer(HostConfig.newHostConfig(), timeoutSec, "Rscript", "-e", rExpr);
    }

    private DockerOverseer runContainer(HostConfig config, int timeoutSec, String... args) {
        CreateContainerResponse container = client.createContainerCmd(IMAGE)
                .withHostConfig(config.withAutoRemove(true))
                .withCmd(args)
                .exec();
        startedContainers.add(container.getId());
        client.startContainerCmd(container.getId()).exec();
        return new DockerOverseer(
                1L, client, Instant.now(), timeoutSec, new RetainedStdout(65536),
                CompletableFuture.completedFuture(container.getId()), UPDATE_INTERVAL_MS,
                (stage, log) -> { }, IMAGE, KILL_TIMEOUT_SEC
        );
    }
}
