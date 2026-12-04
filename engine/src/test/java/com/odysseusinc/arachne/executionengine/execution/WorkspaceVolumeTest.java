package com.odysseusinc.arachne.executionengine.execution;

import com.odysseusinc.arachne.executionengine.config.properties.UploadArchiveLimits;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.util.unit.DataSize;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledOnOs({OS.LINUX, OS.MAC})
class WorkspaceVolumeTest {
    @TempDir
    Path root;

    @Test
    void refusesOrdinaryDirectoriesAndLimitsWithoutSlots() throws IOException {
        Files.createDirectory(root.resolve("slot"));
        assertThatThrownBy(() -> new SubmissionWorkspaces(root.toString(), true, UploadArchiveLimits.DEFAULTS,
                List.of("slot"), null, null)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> new SubmissionWorkspaces(root.toString(), true, UploadArchiveLimits.DEFAULTS,
                List.of(), DataSize.ofMegabytes(10), null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void failedStagingReleasesTheLeaseAndOccupiedSlotsRejectNewJobs() throws IOException {
        WorkspaceVolume slot = new WorkspaceVolume(root, Files.getAttribute(root, "unix:dev"));
        var upload = new MockMultipartFile("file", "study.sql", null, new byte[1]);
        var limits = UploadArchiveLimits.DEFAULTS;
        assertThatThrownBy(() -> slot.tryStage(List.of(upload, upload), false, limits)).isInstanceOf(IOException.class);
        assertThat(root).isEmptyDirectory();
        var job = slot.tryStage(List.of(upload), false, limits).orElseThrow();
        assertThat(job.toPath().getParent()).isEqualTo(root.resolve("lease"));
        assertThat(slot.tryStage(List.of(upload), false, limits)).isEmpty();
        assertThat(job.toPath().resolve("study.sql")).isRegularFile();
    }
}
