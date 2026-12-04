package com.odysseusinc.arachne.executionengine.execution.r;

import com.odysseusinc.arachne.executionengine.ExecutionEngineStarter;
import com.odysseusinc.arachne.executionengine.api.v1.DescriptorController;
import com.odysseusinc.arachne.executionengine.execution.AnalysisService;
import com.odysseusinc.arachne.executionengine.service.DescriptorService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = ExecutionEngineStarter.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"runtime.local=true", "docker.enable=true",
                "submission.results.staging-directory=target/local-runtime-test-staging"})
class LocalRuntimeConfigurationTest {
    @Autowired private ApplicationContext context;
    @Autowired private AnalysisService analyses;
    @Autowired private DescriptorController descriptors;

    @Test
    void localModeDoesNotStartIsolatedExecutionOrDiscovery() {
        assertInstanceOf(LocalRService.class, context.getBean(RRuntime.class));
        assertTrue(context.getBeansOfType(DockerService.class).isEmpty());
        assertTrue(context.getBeansOfType(DockerEnvironmentService.class).isEmpty());
        assertTrue(context.getBeansOfType(TarballRService.class).isEmpty());
        assertTrue(context.getBeansOfType(DescriptorService.class).isEmpty());
    }

    @Test
    void statusAndLegacyDescriptorEndpointsReportOnlyAvailableRuntimes() {
        var environments = analyses.getStatus(null).getEnvironments();
        assertTrue(environments.getDocker().isEmpty());
        assertTrue(environments.getTarball().isEmpty());
        assertEquals(1, environments.getLocal().size());
        assertEquals("local", environments.getLocal().get(0).getId());
        var all = descriptors.getDescriptors();
        assertFalse(all.isDocker());
        assertTrue(all.getDescriptors().isEmpty());
        var filtered = descriptors.getDescriptors("missing-descriptor");
        assertFalse(filtered.isDocker());
        assertTrue(filtered.getDescriptors().isEmpty());
    }
}
