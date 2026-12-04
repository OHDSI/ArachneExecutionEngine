package com.odysseusinc.arachne.executionengine.service;

import com.odysseusinc.arachne.executionengine.config.properties.UploadArchiveLimits;
import com.odysseusinc.arachne.executionengine.service.impl.DescriptorServiceImpl;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.unit.DataSize;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class DescriptorArchiveLimitsTest {
    @TempDir
    Path job;

    @Test
    void sharesBudgetsAcrossReadAndSkippedEntriesInAllArchives() throws IOException {
        byte[] lock = Files.readAllBytes(Path.of("src/test/resources/analysis/strategus-match/renv.lock"));
        archive("bundle.zip", "study/renv.lock", lock);
        archive("data.zip", "ignored.txt", new byte[8193]);
        int exact = lock.length + 8193;

        assertThat(lookup(exact, 2)).isEqualTo("descriptor_strategus_0.0.6");
        assertLimit(exact - 1, 2);
        assertLimit(exact, 1);
    }

    @Test
    void countsUnreadTrailingBytesAndEmptyDirectoryEntries() throws IOException {
        byte[] lock = Files.readAllBytes(Path.of("src/test/resources/analysis/strategus-match/renv.lock"));
        byte[] padded = Arrays.copyOf(lock, lock.length + 32768);
        Arrays.fill(padded, lock.length, padded.length, (byte) ' ');
        archive("bundle.zip", "renv.lock", padded);
        archive("empty.zip", "folder/", new byte[0]);

        assertThat(lookup(padded.length, 2)).isEqualTo("descriptor_strategus_0.0.6");
        assertLimit(padded.length - 1, 2);
        assertLimit(16, 2);
        assertLimit(padded.length, 1);
    }

    private void archive(String file, String entry, byte[] contents) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(job.resolve(file)))) {
            zip.putNextEntry(new ZipEntry(entry));
            zip.write(contents);
            zip.closeEntry();
        }
    }

    private String lookup(long bytes, int entries) {
        var limits = new UploadArchiveLimits(DataSize.ofBytes(bytes), entries);
        var service = new DescriptorServiceImpl(Path.of("src/test/resources/environments"), null, false, limits);
        ReflectionTestUtils.invokeMethod(service, "refresh");
        return service.getDescriptorBundle(job.toFile(), 42L, null).getDescriptor().getId();
    }

    private void assertLimit(long bytes, int entries) {
        assertThatExceptionOfType(ResponseStatusException.class).isThrownBy(() -> lookup(bytes, entries))
                .extracting(ResponseStatusException::getStatusCode).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
    }
}
