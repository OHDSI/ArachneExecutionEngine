package com.odysseusinc.arachne.executionengine.service;

import com.odysseusinc.arachne.commons.types.DBMSType;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.DataSourceUnsecuredDTO;
import com.odysseusinc.arachne.executionengine.service.sql.SqlMetadataService;
import com.odysseusinc.arachne.executionengine.service.sql.SqlMetadataServiceFactory;
import com.odysseusinc.arachne.executionengine.service.versiondetector.VersionDetectionService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CdmMetadataFilesTest {
    @TempDir
    Path parent;
    private final DataSourceUnsecuredDTO ds = new DataSourceUnsecuredDTO();
    private final CdmMetadataService service = new CdmMetadataService();
    private final VersionDetectionService detector = mock(VersionDetectionService.class);
    private Path job;

    @BeforeEach
    void configure() throws IOException {
        job = Files.createDirectory(parent.resolve("job"));
        ds.setType(DBMSType.POSTGRESQL);
        ds.setConnectionString("jdbc:postgresql://localhost/test?password=fixture-secret&customToken=fixture-token");
        var metadata = mock(SqlMetadataServiceFactory.class);
        when(metadata.getMetadataService(ds)).thenReturn(mock(SqlMetadataService.class));
        var versions = mock(VersionDetectionServiceFactory.class);
        when(versions.getService(ds.getType())).thenReturn(detector);
        ReflectionTestUtils.setField(service, "sqlMetadataServiceFactory", metadata);
        ReflectionTestUtils.setField(service, "versionDetectionServiceFactory", versions);
    }

    @Test
    void publishesCompletedFilesWithoutWritingThroughExistingLinks() throws Exception {
        Path original = Files.writeString(parent.resolve("original"), "unchanged");
        Path version = Files.createSymbolicLink(job.resolve("cdm_version.txt"), original);
        Path notes = Files.createLink(job.resolve("cdm_detection_notes.txt"), original);
        when(detector.detectCDMVersion(ds)).thenReturn(Pair.of("V5_4", "test notes"));

        service.extractMetadata(ds, job.toFile());

        assertThat(original).hasContent("unchanged");
        assertThat(Files.isSymbolicLink(version)).isFalse();
        assertThat(Files.isSameFile(notes, original)).isFalse();
        assertThat(notes).hasContent("test notes");
        assertThat(Files.readAllLines(version).getFirst()).isEqualTo("#CDM database POSTGRESQL");
        assertThat(version).content().doesNotContain("jdbc:", "fixture-secret", "fixture-token");
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(version)) {
            properties.load(reader);
        }
        assertThat(properties.getProperty("cdm_version")).isEqualTo("V5_4");

        when(detector.detectCDMVersion(ds)).thenReturn(Pair.of("V5_5", null));
        service.extractMetadata(ds, job.toFile());
        assertThat(notes).doesNotExist();
        assertThat(version).content().contains("cdm_version=V5_5");
        try (var entries = Files.list(parent)) {
            assertThat(entries).containsExactlyInAnyOrder(original, job);
        }
    }

    @Test
    void refusesALinkInPlaceOfTheJobDirectory() throws IOException {
        Path alias = Files.createSymbolicLink(parent.resolve("alias"), job);
        assertThatIOException().isThrownBy(() -> service.extractMetadata(ds, alias.toFile()));
        assertThat(job).isEmptyDirectory();
    }
}
