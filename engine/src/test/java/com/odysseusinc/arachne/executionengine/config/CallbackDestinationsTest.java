package com.odysseusinc.arachne.executionengine.config;

import com.odysseusinc.arachne.executionengine.config.properties.CallbackDestinations;
import java.net.URI;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class CallbackDestinationsTest {
    @Test
    void matchesWholeOriginsIncludingSchemeAndEffectivePort() {
        var policy = new CallbackDestinations(Set.of(URI.create("https://DataNode/"), URI.create("http://webapi:8080")));
        assertThat(policy.permits(URI.create("https://datanode:443/status/1"))).isTrue();
        assertThat(policy.permits(URI.create("http://webapi:8080/results?id=1"))).isTrue();
        assertThat(policy.permits(URI.create("http://datanode/status"))).isFalse();
        assertThat(policy.permits(URI.create("http://webapi/results"))).isFalse();
        assertThat(policy.permits(URI.create("https://another-datanode/results"))).isFalse();
    }

    @Test
    void noOriginsAreAllowedByDefaultAndPathConfigurationIsRejected() {
        assertThat(new CallbackDestinations(null).permits(URI.create("https://datanode"))).isFalse();
        assertThatIllegalArgumentException().isThrownBy(() ->
                new CallbackDestinations(Set.of(URI.create("https://datanode/results"))));
    }
}
