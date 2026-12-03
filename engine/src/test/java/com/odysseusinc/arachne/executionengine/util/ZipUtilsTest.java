package com.odysseusinc.arachne.executionengine.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class ZipUtilsTest {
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

        Path archive = temp.resolve("results.zip");
        ZipUtils.compressAndSplit(results.toFile(), archive.toFile(), null,
                " exclude.txt , sub/omit.csv , **/*.tmp ");
        try (java.util.zip.ZipFile outer = new java.util.zip.ZipFile(archive.toFile())) {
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
