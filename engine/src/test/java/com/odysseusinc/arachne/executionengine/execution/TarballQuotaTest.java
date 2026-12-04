package com.odysseusinc.arachne.executionengine.execution;

import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisSyncRequestDTO;
import com.odysseusinc.arachne.executionengine.config.properties.ResultLimits;
import com.odysseusinc.arachne.executionengine.config.properties.UploadArchiveLimits;
import com.odysseusinc.arachne.executionengine.config.runtimeservice.RIsolatedRuntimeProperties;
import com.odysseusinc.arachne.executionengine.execution.r.TarballRService;
import com.odysseusinc.arachne.executionengine.execution.r.TarballResourceLimits;
import com.odysseusinc.arachne.executionengine.model.descriptor.Descriptor;
import com.odysseusinc.arachne.executionengine.model.descriptor.DescriptorBundle;
import com.odysseusinc.arachne.executionengine.service.DescriptorService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.unit.DataSize;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

@EnabledOnOs({OS.LINUX, OS.MAC})
class TarballQuotaTest {
    @TempDir
    Path root;

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void immediateExitRetainsQuotaFailureAfterCleanup(int cleanupExitCode) throws Exception {
        Path workspace = Files.createDirectories(root.resolve("lease/job"));
        Files.createFile(workspace.resolve("study.R"));
        Path jail = workspace.resolveSibling("job.runtime");

        // Model a full volume whose inodes become available as soon as cleanup removes the jail.
        var volume = spy(new WorkspaceVolume(root, Files.getAttribute(root, "unix:dev")));
        doAnswer(call -> Files.exists(jail) ? SubmissionWorkspaces.EXHAUSTED : null).when(volume).failure();
        var workspaces = new SubmissionWorkspaces(root.toString(), true, UploadArchiveLimits.DEFAULTS,
                List.of(), null, null);
        ReflectionTestUtils.setField(workspaces, "slots", List.of(volume));

        var runtime = new RIsolatedRuntimeProperties();
        runtime.setRunCmd(new String[]{"sh"});
        runtime.setJailSh(Files.writeString(root.resolve("launch.sh"), "mkdir \"$1.runtime\" && exit 1").toString());
        runtime.setCleanupSh(Files.writeString(root.resolve("cleanup.sh"),
                "rmdir \"$1.runtime\" && exit " + cleanupExitCode).toString());
        var descriptor = new Descriptor();
        descriptor.setId("test");
        var descriptors = mock(DescriptorService.class);
        when(descriptors.getDescriptorBundle(workspace.toFile(), 1L, "test"))
                .thenReturn(new DescriptorBundle("unused.tar.gz", descriptor));

        var service = new TarballRService();
        ReflectionTestUtils.setField(service, "resources", mock(TarballResourceLimits.class, RETURNS_DEEP_STUBS));
        ReflectionTestUtils.setField(service, "workspaces", workspaces);
        ReflectionTestUtils.setField(service, "rIsolatedRuntimeProps", runtime);
        ReflectionTestUtils.setField(service, "descriptorService", descriptors);
        ReflectionTestUtils.setField(service, "resourceLoader", new DefaultResourceLoader());
        ReflectionTestUtils.setField(service, "runtimeTimeOutSec", 60);
        ReflectionTestUtils.setField(service, "resultLimits", new ResultLimits(
                DataSize.ofMegabytes(1), 1, 1024, 1, DataSize.ofKilobytes(1)));
        var request = new AnalysisSyncRequestDTO();
        request.setId(1L);
        request.setRequestedDescriptorId("test");
        request.setExecutableFileName("study.R");
        BiConsumer<String, String> progress = (stage, text) -> {};
        Overseer job = ReflectionTestUtils.invokeMethod(service, "analyze", request, workspace.toFile(),
                10, new HashMap<String, String>(), progress);

        var outcome = job.getResult().get(5, TimeUnit.SECONDS);
        assertThat(jail).doesNotExist();
        assertThat(outcome.getError()).isEqualTo(SubmissionWorkspaces.EXHAUSTED);
    }
}
