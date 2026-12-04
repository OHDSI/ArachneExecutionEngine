package com.odysseusinc.arachne.executionengine.util;

import com.odysseusinc.arachne.executionengine.config.properties.UploadArchiveLimits;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.util.unit.DataSize;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class UploadStagingTest {
    @TempDir
    Path parent;

    private MockMultipartFile part(String name, byte[] contents) {
        return new MockMultipartFile("file", name, null, contents);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsPathNamesAndCleansUpEarlierParts(boolean compressed) {
        var files = List.of(part("first", new byte[0]), part("folder/second", new byte[0]));
        assertThatIOException().isThrownBy(() ->
                AnalisysUtils.extractFiles(List.copyOf(files), parent.toString(), compressed));
        assertThat(parent).isEmptyDirectory();
    }

    @Test
    void rejectsDuplicatePartsAndRemovesWorkspace() {
        var file = part("analysis.R", new byte[0]);
        assertThatIOException().isThrownBy(() ->
                AnalisysUtils.extractFiles(List.of(file, file), parent.toString(), false));
        assertThat(parent).isEmptyDirectory();
    }

    @Test
    void rejectsUnreadableArchiveAndRemovesStagingDirectories() {
        assertThatIOException().isThrownBy(() ->
                AnalisysUtils.extractFiles(List.of(part("analysis.zip", new byte[0])), parent.toString(), true));
        assertThat(parent).isEmptyDirectory();
    }

    private MockMultipartFile archive(String name, Map<String, Integer> entries) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.setComment("upload staging test");
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(new byte[entry.getValue()]);
            }
        }
        return part(name, bytes.toByteArray());
    }

    @Test
    void acceptsTheExactAggregateLimitsAcrossArchives() throws IOException {
        var first = archive("a.zip", Map.of("code/", 0, "code/analysis.R", 8192));
        var last = archive("b.zip", Map.of("params", 1));
        var limits = new UploadArchiveLimits(DataSize.ofBytes(8193), 3);
        var empty = archive("empty.zip", Map.of());
        Path job = AnalisysUtils.extractFiles(List.of(first, last, empty), parent.toString(), true, limits).toPath();
        assertThat(job.resolve("code/analysis.R")).hasSize(8192);
        assertThat(job.resolve("params")).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rejectsAggregateExcessAndRemovesBothStagingDirectories(boolean sizeLimit) throws IOException {
        var first = archive("a.zip", Map.of("input/", 0, "input/data", 1));
        var last = archive("b.zip", Map.of("more", 8193));
        var limits = new UploadArchiveLimits(DataSize.ofBytes(sizeLimit ? 8193 : 8194), sizeLimit ? 3 : 2);
        assertThatExceptionOfType(ResponseStatusException.class).isThrownBy(() ->
                        AnalisysUtils.extractFiles(List.of(first, last), parent.toString(), true, limits))
                .satisfies(e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE));
        assertThat(parent).isEmptyDirectory();
    }

    @Test
    void countsNumberedSplitZipEntriesFromTheLastPart() throws IOException {
        byte[] zip = archive("study.zip", Map.of("study.R", 40)).getBytes();
        int split = zip.length / 2;
        Path first = Files.write(parent.resolve("study.zip.001"), java.util.Arrays.copyOf(zip, split));
        Files.write(parent.resolve("study.zip.002"), java.util.Arrays.copyOfRange(zip, split, zip.length));

        Path job = Files.createDirectory(parent.resolve("job"));
        ZipUtils.unzipFiles(List.of(first), job, new UploadArchiveLimits(DataSize.ofBytes(40), 1));
        assertThat(job.resolve("study.R")).hasSize(40);
    }

    @Test
    void readsZip64EntryCountForSmallUploads() throws IOException {
        var bytes = new ByteArrayOutputStream();
        var model = new net.lingala.zip4j.model.ZipModel();
        model.setZip64Format(true);
        var config = new net.lingala.zip4j.model.Zip4jConfig(null, 4096, true);
        try (var zip = new net.lingala.zip4j.io.outputstream.ZipOutputStream(bytes, null, config, model)) {
            var params = new net.lingala.zip4j.model.ZipParameters();
            params.setFileNameInZip("study.R");
            zip.putNextEntry(params);
            zip.write(42);
        }
        var limits = new UploadArchiveLimits(DataSize.ofBytes(1), 1);
        Path job = AnalisysUtils.extractFiles(List.of(part("study.zip", bytes.toByteArray())),
                parent.toString(), true, limits).toPath();
        assertThat(Files.readAllBytes(job.resolve("study.R"))).containsExactly(42);
    }

    @Test
    void extractsNestedArchiveContentsAndRemovesStagingDirectory() throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("folder/analysis.R"));
            zip.write(42);
        }
        Path job = AnalisysUtils.extractFiles(List.of(part("study files.zip", bytes.toByteArray())),
                parent.toString(), true).toPath();
        assertThat(Files.readAllBytes(job.resolve("folder/analysis.R"))).containsExactly(42);
        try (var entries = Files.list(parent)) {
            assertThat(entries).containsExactly(job);
        }
    }
}
