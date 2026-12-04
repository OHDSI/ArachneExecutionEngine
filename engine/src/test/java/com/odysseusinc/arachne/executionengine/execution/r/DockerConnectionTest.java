package com.odysseusinc.arachne.executionengine.execution.r;

import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.LocalDirectorySSLConfig;
import com.odysseusinc.arachne.executionengine.config.properties.DockerConnectionProperties;
import com.odysseusinc.arachne.executionengine.config.properties.DockerRegistryProperties;
import java.net.URI;
import java.nio.file.Path;
import java.security.KeyStoreException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class DockerConnectionTest {
    @TempDir
    Path directory;

    @Test
    void absentEngineSettingsPreserveDockerJavaHostAndTls() {
        String host = "tcp://docker.example:2376";
        var builder = new DefaultDockerClientConfig.Builder()
                .withDockerConfig(directory.toString())
                .withDockerHost(host)
                .withDockerCertPath(directory.toString())
                .withDockerTlsVerify(true);

        new DockerConnectionProperties(null, null).applyTo(builder);

        var config = builder.build();
        assertThat(config.getDockerHost()).isEqualTo(URI.create(host));
        assertThat(config.getSSLConfig()).isInstanceOfSatisfying(LocalDirectorySSLConfig.class,
                tls -> assertThat(tls.getDockerCertPath()).isEqualTo(directory.toString()));
    }

    @Test
    void missingPemFilesPreventClientCreationWithLegacySpringProperty() {
        new ApplicationContextRunner()
                .withUserConfiguration(DockerService.class)
                .withBean(DockerRegistryProperties.class, DockerRegistryProperties::new)
                .withPropertyValues("docker.host=tcp://localhost:2376", "docker.certPath=" + directory)
                .run(context -> assertThat(context.getStartupFailure())
                        .hasRootCauseInstanceOf(KeyStoreException.class)
                        .hasStackTraceContaining("ca.pem, cert.pem and key.pem"));
    }
}
