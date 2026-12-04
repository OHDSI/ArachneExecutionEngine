package com.odysseusinc.arachne.executionengine.execution;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RetainedStdoutTest {
    @Test
    void reportsTheMarkerOnceAndStopsRetainingOutput() {
        var stdout = new RetainedStdout(32);
        stdout.append("a".repeat(32));
        assertThat(stdout.drainDelta()).isEqualTo("a".repeat(32));
        stdout.append("b");
        assertThat(stdout.drainDelta()).isEqualTo("\n[stdout truncated]\n");
        stdout.append("x".repeat(4096));
        assertThat(stdout.drainDelta()).isEmpty();
        assertThat(stdout.toString()).isEqualTo("a".repeat(12) + "\n[stdout truncated]\n");
    }

    @Test
    void truncationHonorsSmallLimitsAndPreservesUnicode() {
        assertThat(RetainedStdout.limit("abcd", 3)).hasSize(3);
        assertThat(RetainedStdout.limit("a😀" + "b".repeat(80), 22)).isEqualTo("a\n[stdout truncated]\n");
    }
}
