package com.odysseusinc.arachne.executionengine.execution.r;

import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.AnalysisSyncRequestDTO;
import com.odysseusinc.arachne.executionengine.auth.AuthEffects;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.EngineStatus.Environments;
import com.odysseusinc.arachne.executionengine.model.descriptor.converter.DescriptorConverter;
import com.odysseusinc.arachne.executionengine.execution.Overseer;
import com.odysseusinc.arachne.executionengine.service.DescriptorService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;

import java.io.File;
import java.util.function.BiConsumer;

@Service
@ConditionalOnProperty(name = "runtime.local", havingValue = "false", matchIfMissing = true)
@Slf4j
public class RExecutionService implements RRuntime {
    @Autowired
    private TarballRService tarballService;
    @Autowired
    private DescriptorService descriptorService;
    @Autowired
    private DockerService dockerService;
    @Autowired
    private DockerEnvironmentService dockerEnvironments;

    @Override
    public Environments getEnvironments() {
        return new Environments(descriptorService.getDescriptors().stream().map(DescriptorConverter::toDto).toList(),
                dockerEnvironments.getEnvironments());
    }

    @Override
    public Overseer analyze(AnalysisSyncRequestDTO analysis, File dir, BiConsumer<String, String> callback, Integer updateInterval, AuthEffects auth) {
        RService delegate = calcEnv(analysis.getId(), analysis.getDockerImage(), analysis.getRequestedDescriptorId());
        return delegate.analyze(analysis, dir, callback, updateInterval, auth);
    }

    private RService calcEnv(Long id, String image, String descriptorId) {
        if (image != null) {
            log.info("Analysis [{}] requested image [{}], force DOCKER runtime", id, image);
            return dockerService;
        } else if (descriptorId != null) {
            log.info("Analysis [{}] requested descriptor [{}], force TARBALL runtime", id, descriptorId);
            return tarballService;
        } else if (CollectionUtils.isEmpty(descriptorService.getDescriptors())) {
            log.info("Analysis [{}] will be executed in default DOCKER environment", id);
            return dockerService;
        } else {
            log.info("Analysis [{}] will be executed in default TARBALL environment", id);
            return tarballService;
        }
    }
}
