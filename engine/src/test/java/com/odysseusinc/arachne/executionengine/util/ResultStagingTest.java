package com.odysseusinc.arachne.executionengine.util;

import com.odysseusinc.arachne.executionengine.config.properties.ResultLimits;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.lingala.zip4j.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.util.unit.DataSize;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class ResultStagingTest {
    @TempDir Path temp;
    private final ResultLimits limits = new ResultLimits(DataSize.ofMegabytes(1), 4, 4096, 1000, DataSize.ofMegabytes(1));

    @Test
    void splitPartsShareTheSnapshotBudgetUntilClose() throws Exception {
        Path job = Files.createDirectory(temp.resolve("job"));
        byte[] content = new byte[180_000];
        new Random(11).nextBytes(content);
        Files.write(job.resolve("data.bin"), content);
        Path directory = temp.resolve("delivery");
        try (var staging = new ResultStaging(directory, DataSize.ofBytes(400_000))) {
            var snapshots = new ResultSnapshots(limits, staging);
            try (var snapshot = snapshots.collect(job, null, 0)) {
                var files = snapshot.compress("result.zip", 65536L);
                assertThat(files).extracting(java.io.File::getName).containsExactly("result.z01", "result.z02", "result.zip");
                try (var zip = new ZipFile(files.getLast());
                     var input = zip.getInputStream(zip.getFileHeader("data.bin"))) {
                    assertThat(input.readAllBytes()).isEqualTo(content);
                }
                assertThatExceptionOfType(ResponseStatusException.class)
                        .isThrownBy(() -> snapshots.collect(job, null, 0))
                        .extracting(ResponseStatusException::getStatusCode).isEqualTo(HttpStatus.INSUFFICIENT_STORAGE);
            }
            try (var next = snapshots.collect(job, null, 0)) {
                assertThat(next.files().getFirst().toPath()).startsWith(directory);
            }
        }
        try (var entries = Files.list(directory)) {
            assertThat(entries.map(path -> path.getFileName().toString())).containsExactly(".engine.lock");
        }
    }

    @Test
    void filteringAnEmbeddedArchiveRequiresScratchSpaceAndReleasesItOnRejection() throws Exception {
        Path job = Files.createDirectory(temp.resolve("job"));
        Path archive = job.resolve("study.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            for (String name : new String[]{"keep.csv", "omit.csv"}) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(42);
                zip.closeEntry();
            }
        }
        try (var staging = new ResultStaging(temp.resolve("delivery"), DataSize.ofBytes(Files.size(archive)))) {
            var snapshots = new ResultSnapshots(limits, staging);
            assertThatExceptionOfType(ResponseStatusException.class)
                    .isThrownBy(() -> snapshots.collect(job, "omit.csv", 0))
                    .extracting(ResponseStatusException::getStatusCode).isEqualTo(HttpStatus.INSUFFICIENT_STORAGE);
            try (var next = snapshots.collect(job, null, 0)) {
                assertThat(next.files().getFirst()).hasSameBinaryContentAs(archive.toFile());
            }
        }
    }

    @Test
    void leftoverSnapshotsAndSynchronousStdoutCountAgainstCapacity() throws Exception {
        Path directory = Files.createDirectory(temp.resolve("delivery"));
        Path leftover = Files.createDirectory(directory.resolve("ee-results-interrupted"));
        Files.write(leftover.resolve("old"), new byte[40]);
        Path job = Files.createDirectory(temp.resolve("job"));
        Files.write(job.resolve("answer"), new byte[55]);
        try (var staging = new ResultStaging(directory, DataSize.ofBytes(100))) {
            var snapshots = new ResultSnapshots(limits, staging);
            try (var first = snapshots.collect(job, null, 6)) {
                assertThatExceptionOfType(ResponseStatusException.class).isThrownBy(() -> first.writeStdout(new byte[6]))
                        .extracting(ResponseStatusException::getStatusCode).isEqualTo(HttpStatus.INSUFFICIENT_STORAGE);
                assertThat(first.stdoutPath()).doesNotExist();
            }
            try (var next = snapshots.collect(job, null, 5)) {
                next.writeStdout(new byte[5]);
                assertThat(next.stdoutPath()).hasSize(5);
            }
            assertThat(leftover.resolve("old")).hasSize(40);
        }
    }
}
