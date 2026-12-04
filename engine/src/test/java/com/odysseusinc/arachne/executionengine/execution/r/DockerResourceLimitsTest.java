package com.odysseusinc.arachne.executionengine.execution.r;

import com.github.dockerjava.api.model.HostConfig;
import com.odysseusinc.arachne.executionengine.config.properties.DockerResourceLimits;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DockerResourceLimitsTest {
    @EnableConfigurationProperties(DockerResourceLimits.class)
    static class Config {}

    private final ApplicationContextRunner context = new ApplicationContextRunner().withUserConfiguration(Config.class);

    @Test
    void defaultsAreFiniteAndDisallowAdditionalSwap() {
        context.run(app -> {
            var config = HostConfig.newHostConfig();
            app.getBean(DockerResourceLimits.class).applyTo(config);
            assertThat(config.getNanoCPUs()).isEqualTo(1_000_000_000L);
            assertThat(config.getMemory()).isEqualTo(8L << 30);
            assertThat(config.getMemorySwap()).isEqualTo(config.getMemory());
            assertThat(config.getPidsLimit()).isEqualTo(512L);
        });
    }

    @Test
    void fractionalCpuAndAdditionalSwapMapToDockerUnits() {
        context.withPropertyValues("docker.resources.cpus=0.25", "docker.resources.memory=128MB",
                "docker.resources.swap=16MB", "docker.resources.pids=48").run(app -> {
                    var config = HostConfig.newHostConfig();
                    var limits = app.getBean(DockerResourceLimits.class);
                    limits.applyTo(config);
                    assertThat(config.getNanoCPUs()).isEqualTo(250_000_000L);
                    assertThat(config.getMemory()).isEqualTo(128L << 20);
                    assertThat(config.getMemorySwap()).isEqualTo(144L << 20);
                    assertThat(config.getPidsLimit()).isEqualTo(48L);
                    limits.verify(config);
                    config.withPidsLimit(0L);
                    assertThatThrownBy(() -> limits.verify(config)).isInstanceOf(IllegalStateException.class);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"cpus=0", "cpus=0.1_foo", "cpus=1.0000000001", "memory=0B",
            "swap=-1B", "swap=9223372036854775807B", "pids=0"})
    void invalidLimitsFailAtStartup(String setting) {
        context.withPropertyValues("docker.resources." + setting).run(app -> assertThat(app).hasFailed());
    }
}
