/*
 *
 * Copyright 2018 Odysseus Data Services, inc.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Company: Odysseus Data Services, Inc.
 * Product Owner/Architecture: Gregory Klebanov
 * Authors: Pavel Grafkin, Alexandr Cumarav, Vitaly Koulakov, Anton Gackovka, Maria Pozhidaeva, Mikhail Mironov
 * Created: May 12, 2017
 *
 */

package com.odysseusinc.arachne.executionengine.service;

import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.DataSourceUnsecuredDTO;
import com.odysseusinc.arachne.executionengine.aspect.FileDescriptorCount;
import com.odysseusinc.arachne.executionengine.model.CdmSource;
import com.odysseusinc.arachne.executionengine.model.Vocabulary;
import com.odysseusinc.arachne.executionengine.service.sql.SqlMetadataService;
import com.odysseusinc.arachne.executionengine.service.sql.SqlMetadataServiceFactory;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.text.StrSubstitutor;
import org.apache.commons.lang3.tuple.Pair;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SecureDirectoryStream;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeSet;
import java.util.concurrent.Callable;

import static com.odysseusinc.arachne.executionengine.util.CdmSourceFields.CDM_ETL_REFERENCE;
import static com.odysseusinc.arachne.executionengine.util.CdmSourceFields.CDM_HOLDER;
import static com.odysseusinc.arachne.executionengine.util.CdmSourceFields.CDM_RELEASE_DATE;
import static com.odysseusinc.arachne.executionengine.util.CdmSourceFields.CDM_SOURCE_ABBREVIATION;
import static com.odysseusinc.arachne.executionengine.util.CdmSourceFields.CDM_SOURCE_NAME;
import static com.odysseusinc.arachne.executionengine.util.CdmSourceFields.CDM_VERSION;
import static com.odysseusinc.arachne.executionengine.util.CdmSourceFields.SOURCE_DESCRIPTION;
import static com.odysseusinc.arachne.executionengine.util.CdmSourceFields.SOURCE_DOCUMENTATION_REFERENCE;
import static com.odysseusinc.arachne.executionengine.util.CdmSourceFields.SOURCE_RELEASE_DATE;
import static com.odysseusinc.arachne.executionengine.util.CdmSourceFields.VOCABULARY_VERSION;
import static com.odysseusinc.arachne.executionengine.util.DateUtil.defaultFormat;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static org.apache.commons.lang3.ObjectUtils.firstNonNull;
import static org.apache.commons.lang3.StringUtils.defaultString;
import static org.apache.commons.lang3.StringUtils.isNotBlank;

@Slf4j
@Service
public class CdmMetadataService {
    private static final String COMMENT = "CDM database ${database}";
    private static final String PROPERTIES_FILE_NAME = "cdm_version.txt";
    private static final String DETECTION_REMARKS_NAME = "cdm_detection_notes.txt";
    private static final String REGEX_V5 = "^V(5+|6+)_.*";

    @Autowired
    private SqlMetadataServiceFactory sqlMetadataServiceFactory;
    @Autowired
    private VersionDetectionServiceFactory versionDetectionServiceFactory;

    @FileDescriptorCount
    public void extractMetadata(DataSourceUnsecuredDTO dataSource, File dir) throws SQLException, IOException {
        Path job = dir.toPath().toAbsolutePath();
        try (var parent = Files.newDirectoryStream(job.getParent())) {
            if (!(parent instanceof SecureDirectoryStream<Path> secure)) {
                throw new IOException("CDM metadata publication requires secure directory streams");
            }
            try (var destination = secure.newDirectoryStream(job.getFileName(), NOFOLLOW_LINKS)) {
                // A sibling on the same filesystem is outside the job mount and supports atomic moves.
                Path staging = Files.createTempDirectory(job.getParent(), "cdm-metadata-");
                try (var source = secure.newDirectoryStream(staging.getFileName(), NOFOLLOW_LINKS)) {
                    generateMetadata(dataSource, staging.toFile());
                    Path version = Path.of(PROPERTIES_FILE_NAME);
                    source.move(version, destination, version);
                    Path notes = Path.of(DETECTION_REMARKS_NAME);
                    if (Files.exists(staging.resolve(notes))) {
                        source.move(notes, destination, notes);
                    } else {
                        try {
                            destination.deleteFile(notes);
                        } catch (NoSuchFileException ignored) {
                            // Detection produced no notes and the job did not supply that name.
                        }
                    }
                } finally {
                    FileUtils.deleteDirectory(staging.toFile());
                }
            }
        } catch (IllegalArgumentException e) {
            log.warn("Could not extract CDM metadata", e);
        }
    }

    private void generateMetadata(DataSourceUnsecuredDTO dataSource, File dir) throws SQLException, IOException {
        SqlMetadataService metadataService = sqlMetadataServiceFactory.getMetadataService(dataSource);
        String cdmVersion = null;
        try {
            final Pair<String, String> versionDetectionResult = logTime(
                    String.format("[%s] CDM Version detection", dataSource.getType()),
                    () -> detectCdmVersion(dataSource));

            cdmVersion = versionDetectionResult.getKey();
            writeVersionDetectionRemarks(dir, versionDetectionResult);
        } catch (Exception e) {
            log.error("Failed to detect CDM Version, {}", e.getMessage());
        }
        log.debug("[{}] CDM version: {}", dataSource.getType(), firstNonNull(cdmVersion, "not detected"));
        final String cdmVersionName = cdmVersion != null ? cdmVersion : "";
        List<Vocabulary> vocabularies = Collections.emptyList();

        try {
            vocabularies = logTime(String.format("[%s] vocabulary versions resolving", dataSource.getType()),
                    () -> metadataService.getVocabularyVersions(cdmVersionName));
        } catch (Exception e) {
            log.error("Failed to get metadata, {}", e.getMessage());
        }

        Properties properties = new Properties() {
            @Override
            public synchronized Enumeration<Object> keys() {

                return Collections.enumeration(new TreeSet<>(super.keySet()));
            }
        };
        properties.setProperty("cdm_version", cdmVersionName);

        if (cdmVersionName.matches(REGEX_V5)) {
            List<CdmSource> cdmSources = metadataService.getCdmSources();
            for (int i = 0; i < cdmSources.size(); i++) {
                String index = String.format("cdm_source.%03d.", i);
                CdmSource source = cdmSources.get(i);
                properties.setProperty(index + CDM_SOURCE_NAME, source.getName());
                properties.setProperty(index + CDM_SOURCE_ABBREVIATION,
                        defaultString(source.getAbbreviation()));
                properties.setProperty(index + CDM_HOLDER, defaultString(source.getHolder()));
                properties.setProperty(index + SOURCE_DESCRIPTION, defaultString(source.getDescription()));
                properties.setProperty(index + SOURCE_DOCUMENTATION_REFERENCE,
                        defaultString(source.getDocumentationReference()));
                properties.setProperty(index + CDM_ETL_REFERENCE, defaultString(source.getEtlReference()));
                properties.setProperty(index + SOURCE_RELEASE_DATE, defaultFormat("%tc", source.getSourceReleaseDate()));
                properties.setProperty(index + CDM_RELEASE_DATE, defaultFormat("%tc", source.getCdmReleaseDate()));
                properties.setProperty(index + CDM_VERSION, defaultString(source.getCdmVersion()));
                properties.setProperty(index + VOCABULARY_VERSION, defaultString(source.getVocabularyVersion()));
            }
        }

        for (int i = 0; i < vocabularies.size(); i++) {
            String index = String.format("vocabulary.%03d.", i);
            Vocabulary vocabulary = vocabularies.get(i);
            properties.setProperty(index + "name", vocabulary.getName());
            if (StringUtils.isNotBlank(vocabulary.getVersion())) {
                properties.setProperty(index + "version", vocabulary.getVersion());
            }
        }
        writeCDMVersionFile(dataSource, dir, properties);
    }

    private void writeVersionDetectionRemarks(File dir, Pair<String, String> versionDetectionResult) {
        if (versionDetectionResult != null && isNotBlank(versionDetectionResult.getValue())) {
            try (BufferedWriter writer = Files.newBufferedWriter(Paths.get(dir.getPath(), DETECTION_REMARKS_NAME))) {
                writer.write(versionDetectionResult.getValue());
            } catch (IOException ex) {
                log.error("cannot write to file: {}/{}", dir, DETECTION_REMARKS_NAME);
            }
        }
    }

    private void writeCDMVersionFile(DataSourceUnsecuredDTO dataSource, File dir, Properties properties) throws IOException {
        File file = new File(dir, PROPERTIES_FILE_NAME);
        try (BufferedWriter bufferedWriter = new BufferedWriter(new FileWriter(file)) {
            @Override
            public void newLine() throws IOException {

                write("\r\n"); //To make file readable in Windows Notepad
            }
        }) {
            properties.store(bufferedWriter, composeComment(dataSource));
        }
    }

    private String composeComment(DataSourceUnsecuredDTO dataSource) {

        Map<String, String> values = new HashMap<>();
        values.put("database", dataSource.getConnectionString());
        return new StrSubstitutor(values).replace(COMMENT);
    }

    private Pair<String, String> detectCdmVersion(DataSourceUnsecuredDTO dataSource) throws SQLException {

        return versionDetectionServiceFactory.getService(dataSource.getType()).detectCDMVersion(dataSource);
    }

    private <V> V logTime(String actionName, Callable<V> statement) throws Exception {
        Instant start = Instant.now();
        try {
            return statement.call();
        } finally {
            Instant finish = Instant.now();
            long delta = start.until(finish, ChronoUnit.MILLIS);
            log.debug("Execution of {} took: {}", actionName, delta);
        }
    }

}
