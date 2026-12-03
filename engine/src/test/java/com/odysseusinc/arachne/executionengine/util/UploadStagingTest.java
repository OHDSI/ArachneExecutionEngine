package com.odysseusinc.arachne.executionengine.util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;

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
