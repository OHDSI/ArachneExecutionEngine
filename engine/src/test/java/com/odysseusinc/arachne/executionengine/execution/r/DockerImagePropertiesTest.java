package com.odysseusinc.arachne.executionengine.execution.r;

import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class DockerImagePropertiesTest {
    @EnableConfigurationProperties(DockerImageProperties.class)
    static class Config {}

    private final ApplicationContextRunner context = new ApplicationContextRunner().withUserConfiguration(Config.class);

    @Test
    void discoveryAloneDoesNotApprovePulls() {
        context.withPropertyValues("docker.image.filter=.*").run(app -> {
            var images = app.getBean(DockerImageProperties.class);
            assertThat(images.pull()).isEqualTo(DockerPullPolicy.MISSING);
            assertThatIllegalArgumentException().isThrownBy(() -> images.approvedPullReference("r-base:4.4.1"));
        });
    }

    @Test
    void bindsOperatorDefaultAndExactAdditionalReferences() {
        String digest = "registry.example:5000/team/r@sha256:" + "a".repeat(64);
        context.withPropertyValues("docker.image.default=r-base:4.4.1", "docker.image.pull=FORCE",
                "docker.image.allowed-pulls[0]=" + digest, "docker.image.allowed-pulls[1]=registry.example:5000/team/r")
                .run(app -> {
                    var images = app.getBean(DockerImageProperties.class);
                    assertThat(images.pull()).isEqualTo(DockerPullPolicy.FORCE);
                    assertThat(images.approvedPullReference("r-base:4.4.1")).isEqualTo("r-base:4.4.1");
                    assertThat(images.approvedPullReference(digest)).isEqualTo(digest);
                    assertThat(images.approvedPullReference("registry.example:5000/team/r"))
                            .isEqualTo("registry.example:5000/team/r:latest");
                    for (String other : new String[]{"r-base:4.4.2", "r-base:4x4x1", "other/r-base:4.4.1",
                            "registry.example:5000/team/r:other", digest.replace("aaaa", "bbbb")}) {
                        assertThatIllegalArgumentException().isThrownBy(() -> images.approvedPullReference(other));
                    }
                });
    }

    @Test
    void explicitWildcardApprovesTaggedAndUntaggedImages() {
        context.withPropertyValues("docker.image.allowed-pulls=*").run(app -> {
            var images = app.getBean(DockerImageProperties.class);
            assertThat(images.approvedPullReference("r-base:4.4.2")).isEqualTo("r-base:4.4.2");
            assertThat(images.approvedPullReference("registry.example:5000/team/r"))
                    .isEqualTo("registry.example:5000/team/r:latest");
            assertThatIllegalArgumentException().isThrownBy(() -> images.approvedPullReference(" "));
            assertThatIllegalArgumentException().isThrownBy(() -> images.approvedPullReference("r-base:"));
        });
    }

    @Test
    void partialWildcardsDoNotApproveOtherReferences() {
        context.withPropertyValues("docker.image.allowed-pulls=team/*").run(app ->
                assertThatIllegalArgumentException().isThrownBy(() ->
                        app.getBean(DockerImageProperties.class).approvedPullReference("team/study:1")));
    }

    @Test
    void rejectsEmptyTagOrDigestEvenIfListed() {
        var images = new DockerImageProperties(null, null, DockerPullPolicy.ALWAYS, Set.of("r-base:", "r-base@"));
        assertThatIllegalArgumentException().isThrownBy(() -> images.approvedPullReference("r-base:"));
        assertThatIllegalArgumentException().isThrownBy(() -> images.approvedPullReference("r-base@"));
    }
}
