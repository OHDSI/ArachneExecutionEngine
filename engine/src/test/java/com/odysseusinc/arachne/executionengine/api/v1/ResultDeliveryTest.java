package com.odysseusinc.arachne.executionengine.api.v1;

import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisRequestDTO;
import com.odysseusinc.arachne.executionengine.config.properties.UploadArchiveLimits;
import com.odysseusinc.arachne.executionengine.execution.AnalysisService;
import com.odysseusinc.arachne.executionengine.execution.CallbackService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ResultDeliveryTest {
    @TempDir
    Path parent;

    @Test
    void allThreeDeliveryModesHonorTheRequestExclusions() throws Exception {
        var request = new AnalysisRequestDTO();
        request.setId(1L);
        request.setResultExclusions("omit.csv");
        var callback = new CallbackService();
        var responseFiles = new SynchronousResultFiles();
        Path stagedFile;
        try {
            var controller = new AnalysisController(mock(AnalysisService.class), callback, null,
                    UploadArchiveLimits.DEFAULTS, responseFiles);
            ReflectionTestUtils.setField(controller, "analysisParentDir", parent.toString());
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
        assertThat(stagedFile).doesNotExist();
        assertThat(responseFiles.stdout()).doesNotExist();

        Path job = Files.createDirectory(parent.resolve("callback"));
        Files.write(job.resolve("keep.csv"), new byte[]{42});
        Files.write(job.resolve("omit.csv"), new byte[]{24});
        try (var plain = callback.packResults(request, job.toFile(), false, null)) {
            assertThat(plain.getValue()).extracting(Resource::getFilename).containsExactly("keep.csv");
        }
        try (var compressed = callback.packResults(request, job.toFile(), true, null);
             var zip = new ZipFile(compressed.getValue().getFirst().getFile())) {
            assertThat(zip.size()).isOne();
            assertThat(zip.getEntry("keep.csv")).isNotNull();
        }
    }
}
