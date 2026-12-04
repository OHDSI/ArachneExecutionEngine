package com.odysseusinc.arachne.executionengine.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.util.unit.DataSize;
import com.odysseusinc.arachne.executionengine.config.properties.ResultLimits;

import static org.assertj.core.api.Assertions.assertThat;

class ZipUtilsTest {
    private final ResultLimits limits = new ResultLimits(DataSize.ofMegabytes(1), 2, 1024, 10000, DataSize.ofMegabytes(4));
    private final ResultSnapshots snapshots;
    @AutoClose private final ResultStaging staging;

    ZipUtilsTest(@TempDir Path directory) throws IOException {
        staging = new ResultStaging(directory, DataSize.ofMegabytes(8));
        snapshots = new ResultSnapshots(limits, staging);
    }

    @TempDir
    Path temp;

    @Test
    void appliesExactPathsAndGlobsToOuterAndEmbeddedZipEntries() throws IOException {
        Path results = Files.createDirectory(temp.resolve("results"));
        Path inner = results.resolve("inner.zip");
        List<String> entries = List.of("exclude.txt", "sub/exclude.txt", "sub/omit.csv", "keep.csv", "sub/log.tmp");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(inner))) {
            for (String name : entries) {
                Path file = results.resolve(name);
                Files.createDirectories(file.getParent());
                Files.createFile(file);
                zip.putNextEntry(new ZipEntry(name));
                zip.closeEntry();
            }
        }

        Files.createSymbolicLink(results.resolve("shortcut"), inner);
        Files.createSymbolicLink(results.resolve("linked-dir"), temp);
        Files.createLink(results.resolve("another-name"), results.resolve("sub/log.tmp"));
        Files.createFile(results.resolve("library.jar"));
        Files.createDirectories(results.resolve("renv"));
        Files.createFile(results.resolve("renv/package"));
        Files.createFile(results.resolve(".private"));

        try (ResultFiles snapshot = snapshots.collect(results, " exclude.txt , sub/omit.csv , **/*.tmp ", 0)) {
            assertThat(snapshot.files()).extracting(java.io.File::getName)
                    .containsExactlyInAnyOrder("exclude.txt", "keep.csv", "inner.zip");
            try (var original = new java.util.zip.ZipFile(inner.toFile())) {
                assertThat(original.size()).isEqualTo(entries.size());
            }
            var archive = snapshot.compress("results.zip", null).getFirst();
            try (java.util.zip.ZipFile outer = new java.util.zip.ZipFile(archive)) {
                assertThat(outer.stream().map(ZipEntry::getName))
                        .containsExactlyInAnyOrder("sub/exclude.txt", "keep.csv", "inner.zip");
                try (ZipInputStream embedded = new ZipInputStream(outer.getInputStream(outer.getEntry("inner.zip")))) {
                    List<String> names = new ArrayList<>();
                    for (ZipEntry entry; (entry = embedded.getNextEntry()) != null; ) {
                        names.add(entry.getName());
                    }
                    assertThat(names).containsExactlyInAnyOrder("sub/exclude.txt", "keep.csv");
                }
            }
        }
    }
}
