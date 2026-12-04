package com.odysseusinc.arachne.executionengine.util;

import com.odysseusinc.arachne.executionengine.config.properties.ResultLimits;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.lingala.zip4j.model.Zip4jConfig;
import net.lingala.zip4j.model.ZipModel;
import net.lingala.zip4j.model.ZipParameters;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.util.unit.DataSize;
import org.springframework.web.server.ResponseStatusException;

import static java.util.zip.ZipFile.CENHDR;
import static java.util.zip.ZipFile.ENDHDR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class ResultZipLimitsTest {
    @AutoClose private final ResultStaging staging;

    ResultZipLimitsTest(@TempDir Path directory) throws IOException {
        staging = new ResultStaging(directory, DataSize.ofMegabytes(8));
    }

    @TempDir
    Path job;

    @Test
    void sharesBothBudgetsAcrossArchivesAndCountsExcludedEntriesBeforeFiltering() throws IOException {
        for (String archive : new String[]{"first.zip", "second.zip"}) {
            try (var zip = new ZipOutputStream(Files.newOutputStream(job.resolve(archive)))) {
                zip.setComment("note");
                for (String name : new String[]{"keep", "omit"}) {
                    zip.putNextEntry(new ZipEntry(name));
                    zip.closeEntry();
                }
            }
        }
        int bytes = 2 * (2 * (CENHDR + 4) + ENDHDR + 4);
        try (var snapshot = snapshots(4, bytes).collect(job, "omit", 0)) {
            assertThat(snapshot.files()).hasSize(2);
            for (var file : snapshot.files()) {
                try (var zip = new java.util.zip.ZipFile(file)) {
                    assertThat(zip.size()).isOne();
                    assertThat(zip.getEntry("keep")).isNotNull();
                }
            }
        }
        assertRejected(snapshots(3, bytes));
        var limited = snapshots(4, bytes - 1);
        assertRejected(limited);
        // A rejected snapshot releases its slot; an excluded archive consumes no budget.
        try (var snapshot = limited.collect(job, "second.zip", 0)) {
            assertThat(snapshot.files()).hasSize(1);
        }
    }

    @Test
    void chargesZip64EndRecordsBeforeFiltering() throws IOException {
        Path archive = job.resolve("study.zip");
        var model = new ZipModel();
        model.setZip64Format(true);
        var config = new Zip4jConfig(null, 4096, true);
        try (var zip = new net.lingala.zip4j.io.outputstream.ZipOutputStream(
                Files.newOutputStream(archive), null, config, model)) {
            var params = new ZipParameters();
            params.setFileNameInZip("keep");
            zip.putNextEntry(params);
            zip.write(42);
        }
        // The ordinary directory and footer would fit without the ZIP64 end records.
        assertRejected(snapshots(1, CENHDR + 4 + ENDHDR));
        try (var snapshot = snapshots(1, Files.size(archive)).collect(job, null, 0)) {
            assertThat(snapshot.files()).hasSize(1);
        }
    }

    private ResultSnapshots snapshots(int entries, long bytes) {
        return new ResultSnapshots(new ResultLimits(DataSize.ofMegabytes(1), 1, 128, entries, DataSize.ofBytes(bytes)), staging);
    }

    private void assertRejected(ResultSnapshots limits) {
        assertThatExceptionOfType(ResponseStatusException.class)
                .isThrownBy(() -> limits.collect(job, "omit", 0))
                .extracting(ResponseStatusException::getStatusCode).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
    }
}
