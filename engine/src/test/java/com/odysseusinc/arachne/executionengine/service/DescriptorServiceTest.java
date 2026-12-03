package com.odysseusinc.arachne.executionengine.service;

import com.odysseusinc.arachne.executionengine.model.descriptor.DescriptorBundle;
import com.odysseusinc.arachne.executionengine.service.impl.DescriptorServiceImpl;
import java.io.File;
import java.nio.file.Path;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

public class DescriptorServiceTest {
    private final static String DEFAULT = "Default";
    private final static Path ENVS = new File("src/test/resources/environments").toPath();

    @Test
    public void requestedHades() {
        DescriptorServiceImpl subj = refreshedService(null, true);
        DescriptorBundle bundle = subj.getDescriptorBundle(analysisFolder("strategus-match"), 1L, "hades_0.0.1");
        Assertions.assertEquals("hades_0.0.1", bundle.getDescriptor().getId());
        Assertions.assertNotNull(bundle.getDescriptor());
        Assertions.assertFalse(bundle.getDescriptor().getExecutionRuntimes().isEmpty(), "Execution Runtimes is empty");
    }

    @Test
    public void requestedUnknownFallbackToMatching() {
        DescriptorServiceImpl subj = refreshedService(null, true);
        DescriptorBundle bundle = subj.getDescriptorBundle(analysisFolder("strategus-match"), 1L, "foo");
        Assertions.assertEquals("descriptor_strategus_0.0.6", bundle.getDescriptor().getId());
    }

    @Test
    public void requestedUnknownFallbackToMatchingFails() {
        DescriptorServiceImpl subj = refreshedService("descriptor_base.json", true);
        DescriptorBundle bundle = subj.getDescriptorBundle(analysisFolder("strategus-mismatch"), 1L, "foo");
        Assertions.assertEquals(DEFAULT, bundle.getDescriptor().getId());
    }

    @Test
    public void matchingEnabledStrategus() {
        DescriptorServiceImpl subj = refreshedService(null, true);
        DescriptorBundle bundle = subj.getDescriptorBundle(analysisFolder("strategus-match"), 1L, null);
        Assertions.assertEquals("descriptor_strategus_0.0.6", bundle.getDescriptor().getId());
    }

    @Test
    public void matchingEnabledStrategusNested() {
        DescriptorServiceImpl subj = refreshedService(null, true);
        DescriptorBundle bundle = subj.getDescriptorBundle(analysisFolder("strategus-nested"), 1L, null);
        Assertions.assertEquals("descriptor_strategus_0.0.6", bundle.getDescriptor().getId());
    }

    @Test
    public void matchingEnabledStrategusInZip() {
        DescriptorServiceImpl subj = refreshedService(null, true);
        DescriptorBundle bundle = subj.getDescriptorBundle(analysisFolder("strategus-zip"), 1L, null);
        Assertions.assertEquals("descriptor_strategus_0.0.6", bundle.getDescriptor().getId());
    }

    @Test
    public void matchingDisabledStrategus() {
        // DependencyMatching flag controls logging, not matching!
        DescriptorServiceImpl subj = refreshedService(null, false);
        DescriptorBundle bundle = subj.getDescriptorBundle(analysisFolder("strategus-match"), 1L, null);
        Assertions.assertEquals("descriptor_strategus_0.0.6", bundle.getDescriptor().getId());
    }

    @Test
    public void matchingEnabledStrategusMismatch() {
        DescriptorServiceImpl subj = refreshedService("descriptor_base.json", true);
        Assertions.assertEquals(DEFAULT, subj.getDescriptorBundle(analysisFolder("strategus-mismatch"), 1L, null).getDescriptor().getId());
    }

    private static DescriptorServiceImpl refreshedService(String defaultDescriptor, boolean dependencyMatching) {
        DescriptorServiceImpl service = new DescriptorServiceImpl(ENVS, defaultDescriptor, dependencyMatching);
        // These tests construct the service outside Spring, so trigger its scheduled scan once.
        ReflectionTestUtils.invokeMethod(service, "refresh");
        return service;
    }

    private static File analysisFolder(String subfolder) {
        return new File("src/test/resources/analysis/" + subfolder);
    }
}
