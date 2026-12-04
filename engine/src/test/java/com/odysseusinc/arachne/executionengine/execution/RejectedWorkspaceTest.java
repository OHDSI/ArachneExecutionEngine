package com.odysseusinc.arachne.executionengine.execution;

import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisRequestDTO;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.DataSourceUnsecuredDTO;
import com.odysseusinc.arachne.executionengine.auth.AuthEffects;
import com.odysseusinc.arachne.executionengine.auth.CredentialsProvider;
import com.odysseusinc.arachne.executionengine.config.properties.UploadArchiveLimits;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

import static com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisRequestTypeDTO.NOT_RECOGNIZED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RejectedWorkspaceTest {
    @TempDir
    Path parent;

    @ParameterizedTest
    @CsvSource({"sql,true", "sql,false", "unknown,true", "unknown,false"})
    void stagedRejectionsHonorRetention(String extension, boolean cleanup) throws Exception {
        var backend = mock(ExecutionService.class);
        when(backend.getExtension()).thenReturn("sql");
        when(backend.analyze(any(), any(), any(), any(), any())).thenThrow(new RejectedExecutionException());
        var auth = mock(AuthEffects.Cleanup.class);
        CredentialsProvider provider = (source, directory, mount) -> auth;
        var service = new AnalysisService(List.of(backend), 60);
        ReflectionTestUtils.setField(service, "credentialProviders", List.of(provider));
        ReflectionTestUtils.setField(service, "drivers", new DriverLocations());
        ReflectionTestUtils.setField(service, "workspaces", new SubmissionWorkspaces(parent.toString(), cleanup,
                UploadArchiveLimits.DEFAULTS, List.of(), null, null));

        Path workspace = Files.createTempDirectory(parent, "exec-");
        var request = new AnalysisRequestDTO();
        request.setId(42L);
        request.setExecutableFileName("main." + extension);
        Files.writeString(workspace.resolve(request.getExecutableFileName()), "input");
        var source = new DataSourceUnsecuredDTO();
        source.setConnectionString("jdbc:postgresql://localhost/test");
        request.setDataSource(source);

        assertThat(service.analyze(request, workspace.toFile(), false, false, 1024L).getType()).isEqualTo(NOT_RECOGNIZED);
        assertThat(Files.exists(workspace)).isEqualTo(!cleanup);
        if (extension.equals("sql")) {
            verify(auth).cleanup();
        }
    }
}
