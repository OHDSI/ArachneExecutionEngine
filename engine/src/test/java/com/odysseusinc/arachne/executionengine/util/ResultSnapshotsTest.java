package com.odysseusinc.arachne.executionengine.util;

import com.odysseusinc.arachne.executionengine.config.properties.ResultLimits;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.util.unit.DataSize;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class ResultSnapshotsTest {
    @TempDir
    Path job;

    private final ResultSnapshots snapshots;
    @AutoClose private final ResultStaging staging;

    ResultSnapshotsTest(@TempDir Path directory) throws IOException {
        staging = new ResultStaging(directory, DataSize.ofMegabytes(8));
        snapshots = new ResultSnapshots(new ResultLimits(DataSize.ofBytes(10), 1, 128, 10000, DataSize.ofMegabytes(4)), staging);
    }

    @Test
    void countsFilesAndStdoutTogetherAndReleasesCapacityOnFailure() throws Exception {
        Files.writeString(job.resolve("one"), "first");
        Files.writeString(job.resolve("two"), "two");
        Files.writeString(job.resolve("skip"), "over-budget-on-its-own");
        assertThatExceptionOfType(ResponseStatusException.class)
                .isThrownBy(() -> snapshots.collect(job, "skip", 3))
                .extracting(ResponseStatusException::getStatusCode).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
        try (var exact = snapshots.collect(job, "skip", 2)) {
            assertThat(exact.files()).hasSize(2);
        }
        assertThatExceptionOfType(ResponseStatusException.class)
                .isThrownBy(() -> snapshots.collect(job, "**", 11))
                .extracting(ResponseStatusException::getStatusCode).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
    }

    @Test
    void holdsExactlyOnePermitThroughDelivery() throws Exception {
        var first = snapshots.collect(job, null, 0);
        try (first) {
            assertBusy();
        }
        try (var second = snapshots.collect(job, null, 0)) {
            first.close();
            assertBusy();
        }
    }

    private void assertBusy() {
        assertThatExceptionOfType(ResponseStatusException.class)
                .isThrownBy(() -> snapshots.collect(job, null, 0))
                .extracting(ResponseStatusException::getStatusCode).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void countsArchiveOverheadEvenForAnEmptyResult() throws Exception {
        try (var result = snapshots.collect(job, null, 0)) {
            assertThatExceptionOfType(ResponseStatusException.class)
                    .isThrownBy(() -> result.compress("result.zip", null))
                    .extracting(ResponseStatusException::getStatusCode).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
        }
    }
}
