package com.odysseusinc.arachne.executionengine.execution.r;

import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.boot.context.properties.bind.Name;

@ConfigurationProperties("docker.image")
public record DockerImageProperties(@Name("default") String defaultImage, String filter,
                                    @DefaultValue("MISSING") DockerPullPolicy pull, Set<String> allowedPulls) {
    public DockerImageProperties {
        allowedPulls = allowedPulls == null ? Set.of() : Set.copyOf(allowedPulls);
    }

    String approvedPullReference(String image) {
        if (image == null || image.isBlank()
                || !(image.equals(defaultImage) || allowedPulls.contains(image) || allowedPulls.contains("*"))) {
            throw new IllegalArgumentException("Docker image pull is not approved by the engine operator");
        }
        if (image.endsWith(":") || image.endsWith("@")) {
            throw new IllegalArgumentException("Approved Docker image has an empty tag or digest");
        }
        // A bare repository may request every tag from the daemon. Pull only its implicit latest tag.
        if (image.indexOf('@') < 0 && image.lastIndexOf(':') <= image.lastIndexOf('/')) {
            return image + ":latest";
        }
        return image;
    }
}
