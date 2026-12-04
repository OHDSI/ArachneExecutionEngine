package com.odysseusinc.arachne.executionengine.config.properties;

import com.github.dockerjava.core.DefaultDockerClientConfig;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

@ConfigurationProperties("docker")
public record DockerConnectionProperties(String host, String certPath) {

    public void applyTo(DefaultDockerClientConfig.Builder builder) {
        if (StringUtils.hasText(host)) {
            builder.withDockerHost(host);
        }
        if (StringUtils.hasText(certPath)) {
            builder.withDockerCertPath(certPath).withDockerTlsVerify(true);
        }
    }
}
