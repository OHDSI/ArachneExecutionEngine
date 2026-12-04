package com.odysseusinc.arachne.executionengine.execution.r;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TarballResourceLimitsTest {
    @EnableConfigurationProperties(TarballResourceLimits.class)
    static class Config {}

    private final ApplicationContextRunner context = new ApplicationContextRunner().withUserConfiguration(Config.class);

    @Test
    void defaultsAreFiniteAndRequireARealCgroup(@TempDir Path ordinaryDirectory) {
        context.withPropertyValues("tarball.resources.parent=" + ordinaryDirectory).run(app -> {
            var limits = app.getBean(TarballResourceLimits.class);
            assertThat(limits.cpus()).isEqualByComparingTo("1");
            assertThat(limits.memory().toBytes()).isEqualTo(8L << 30);
            assertThat(limits.swap().toBytes()).isZero();
            assertThat(limits.pids()).isEqualTo(512);
            assertThatThrownBy(limits::createGroup).isInstanceOf(IOException.class).hasMessageContaining("cgroup v2");
            assertThat(ordinaryDirectory).isEmptyDirectory();
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"parent=relative", "cpus=0", "cpus=1.000001", "memory=5MB", "swap=-1B", "pids=0"})
    void invalidLimitsFailAtStartup(String setting) {
        context.withPropertyValues("tarball.resources." + setting).run(app -> assertThat(app).hasFailed());
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void joinsBeforeExecAndPreservesArgumentsAndStdin(@TempDir Path dir) throws Exception {
        var group = new TarballCgroup(Files.createDirectory(dir.resolve("group with spaces")));
        var builder = new ProcessBuilder("sh", "-ec",
                "read -r value; test \"$value\" = \"worker input\"; test \"$1\" = 'entry file.R'; echo \"$$\"",
                "launcher", "entry file.R");
        group.attach(builder);
        Process process = builder.start();
        try (var stdin = process.getOutputStream()) {
            stdin.write("worker input\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        assertThat(process.waitFor()).isZero();
        String pid = Long.toString(process.pid());
        assertThat(process.inputReader().readLine()).isEqualTo(pid);
        assertThat(Files.readString(group.path().resolve("cgroup.procs")).strip()).isEqualTo(pid);
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void membershipFailurePreventsLauncherExecution(@TempDir Path dir) throws Exception {
        var builder = new ProcessBuilder("touch", dir.resolve("launched").toString());
        new TarballCgroup(dir.resolve("missing")).attach(builder);
        assertThat(builder.start().waitFor()).isNotZero();
        assertThat(dir.resolve("launched")).doesNotExist();
    }
}
