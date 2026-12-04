package com.odysseusinc.arachne.executionengine.api.v1;

import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisRequestDTO;
import com.odysseusinc.arachne.executionengine.config.properties.ResultLimits;
import com.odysseusinc.arachne.executionengine.config.properties.UploadArchiveLimits;
import com.odysseusinc.arachne.executionengine.execution.AnalysisService;
import com.odysseusinc.arachne.executionengine.execution.CallbackService;
import com.odysseusinc.arachne.executionengine.execution.SubmissionWorkspaces;
import com.odysseusinc.arachne.executionengine.util.ResultSnapshots;
import com.odysseusinc.arachne.executionengine.util.ResultStaging;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.util.unit.DataSize;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ResultDeliveryTest {
    private final ResultLimits limits = new ResultLimits(DataSize.ofMegabytes(1), 2, 1024, 10000, DataSize.ofMegabytes(4));
    private final ResultSnapshots snapshots;
    @AutoClose private final ResultStaging staging;

    ResultDeliveryTest(@TempDir Path directory) throws IOException {
        staging = new ResultStaging(directory, DataSize.ofMegabytes(8));
        snapshots = new ResultSnapshots(limits, staging);
    }

    @TempDir
    Path parent;

    private SubmissionWorkspaces workspaces(boolean cleanup) throws Exception {
        return new SubmissionWorkspaces(parent.toString(), cleanup, UploadArchiveLimits.DEFAULTS, List.of(), null, null);
    }

    @Test
    void allThreeDeliveryModesHonorTheRequestExclusions() throws Exception {
        var request = new AnalysisRequestDTO();
        request.setId(1L);
        request.setResultExclusions("omit.csv");
        var callback = new CallbackService(snapshots);
        var workspaces = workspaces(true);
        var responseFiles = new SynchronousResultFiles(workspaces, snapshots, limits);
        Path stagedFile;
        try {
            var controller = new AnalysisController(mock(AnalysisService.class), callback, null,
                    workspaces, responseFiles);
            var sync = controller.analyzeSync(request, List.of(
                    new MockMultipartFile("file", "keep.csv", null, new byte[]{42}),
                    new MockMultipartFile("file", "omit.csv", null, new byte[]{24})));
            var parts = sync.getBody().get("file");
            assertThat(parts).hasSize(1);
            var file = (FileSystemResource) ((HttpEntity<?>) parts.getFirst()).getBody();
            assertThat(file.getFilename()).isEqualTo("keep.csv");
            stagedFile = file.getFile().toPath();
            assertThat(stagedFile).hasBinaryContent(new byte[]{42});
            assertThat(responseFiles.stdout()).isRegularFile();
        } finally {
            responseFiles.close();
        }
        assertThat(parent).isEmptyDirectory();
        assertThat(stagedFile).doesNotExist();
        assertThat(responseFiles.stdout()).doesNotExist();

        Path job = Files.createDirectory(parent.resolve("callback"));
        Files.write(job.resolve("keep.csv"), new byte[]{42});
        Files.write(job.resolve("omit.csv"), new byte[]{24});
        try (var plain = callback.packResults(request, job.toFile(), false, null, null)) {
            assertThat(plain.getValue()).extracting(Resource::getFilename).containsExactly("keep.csv");
        }
        try (var compressed = callback.packResults(request, job.toFile(), true, null, null);
             var zip = new ZipFile(compressed.getValue().getFirst().getFile())) {
            assertThat(zip.size()).isOne();
            assertThat(zip.getEntry("keep.csv")).isNotNull();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void requestTeardownHonorsWorkspaceRetentionAndPreservesSiblings(boolean cleanup) throws Exception {
        Path sibling = Files.createDirectory(parent.resolve("other-job"));
        Path marker = Files.writeString(sibling.resolve("result.txt"), "keep");
        var response = new SynchronousResultFiles(workspaces(cleanup), snapshots, limits);
        Path workspace;
        Path snapshot;
        try {
            workspace = response.stage(List.of(new MockMultipartFile("file", "input.csv", null, new byte[]{42}))).toPath();
            Files.createSymbolicLink(workspace.resolve("link"), sibling);
            snapshot = response.collect(null).getFirst().toPath();
            assertThat(workspace.resolve("input.csv")).isRegularFile();
            assertThat(snapshot).hasBinaryContent(new byte[]{42});
        } finally {
            response.close();
        }
        assertThat(Files.exists(workspace)).isEqualTo(!cleanup);
        assertThat(marker).hasContent("keep");
        assertThat(snapshot).doesNotExist();
        assertThat(response.stdout()).doesNotExist();
    }
}
