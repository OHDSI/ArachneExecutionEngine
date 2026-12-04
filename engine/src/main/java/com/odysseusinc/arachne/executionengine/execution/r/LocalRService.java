package com.odysseusinc.arachne.executionengine.execution.r;

import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisSyncRequestDTO;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.EngineStatus.Environments;
import com.odysseusinc.arachne.execution_engine_common.descriptor.dto.LocalEnvironmentDTO;
import com.odysseusinc.arachne.executionengine.execution.Overseer;
import com.odysseusinc.arachne.executionengine.execution.RetainedStdout;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

@Service
@Slf4j
@ConditionalOnProperty(name = "runtime.local", havingValue = "true")
public class LocalRService extends RService implements RRuntime {
    private static final String ENVIRONMENT_ID = "local";

    @Override
    public Environments getEnvironments() {
        return new Environments(List.of(), List.of(), List.of(new LocalEnvironmentDTO(ENVIRONMENT_ID)));
    }

    @Override
    protected Map<String, String> runtimeDefaults() {
        // ProcessBuilder already inherits the host environment, including its R library and executable paths.
        return Map.of();
    }

    @Override
    protected Overseer analyze(AnalysisSyncRequestDTO analysis, File file, Integer updateInterval, Map<String, String> envp, BiConsumer<String, String> callback) {
        Long id = analysis.getId();
        String executableFileName = analysis.getExecutableFileName();

        try {
            Instant started = Instant.now();
            ProcessBuilder pb = new ProcessBuilder(EXECUTION_COMMAND, "./" + executableFileName).directory(file).redirectErrorStream(true);
            pb.environment().putAll(envp);
            pb.environment().put("ANALYSIS_ID", id.toString());
            log.info("Execution [{}] start local R process: {}", id, pb.command());
            Process process = pb.start();

            Overseer job = new TarballROverseer(
                    id, process, runtimeTimeOutSec, callback, updateInterval, started, ENVIRONMENT_ID, killTimeoutSec, new RetainedStdout(resultLimits.maxStdoutChars())
            );
            workspaces.supervise(file, job);
            return job;

        } catch (IOException ex) {
            throw new UncheckedIOException("Unable to start Rscript for analysis " + id, ex);
        }
    }

}
