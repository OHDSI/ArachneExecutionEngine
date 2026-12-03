package com.odysseusinc.arachne.executionengine.execution.r;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledOnOs({OS.LINUX, OS.MAC})
class TarballLauncherEnvironmentTest {
    @TempDir
    Path temp;

    @Test
    void keepsLauncherSettingsSeparateAndTransportsLiteralValues() throws Exception {
        String schema = "quoted \"schema\"\nwith=unicode 例";
        Path probe = temp.resolve("launcher.sh");
        Files.writeString(probe, """
                set -eu
                test -z "${DBMS_SCHEMA+x}${HOST_ONLY+x}"
                command -v bash >/dev/null
                IFS= read -r -d '' record
                printf '%s' "$record"
                IFS= read -r -d '' end
                test -z "$end"
                """);
        var builder = new ProcessBuilder("bash", probe.toString()).redirectErrorStream(true);
        builder.environment().put("HOST_ONLY", "host");
        var payload = TarballRService.encodeWorkerEnvironment(Map.of(
                "DBMS_SCHEMA", schema, "PATH", "/unused", "HOME", "/unused"));
        Process process = TarballRService.startLauncher(builder, payload);
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
        assertEquals("DBMS_SCHEMA=" + schema, output);
    }

    @Test
    void workerUsesTheJobDirectoryAndAPrivateTemporaryHome() throws Exception {
        Path job = Files.createDirectory(temp.resolve("study directory"));
        Path rscript = temp.resolve("Rscript");
        Files.writeString(rscript, """
                #!/bin/sh
                test -d "$HOME" && test -w "$HOME" || exit 4
                printf '%s' "$HOME" > home-path
                printf '%s' "$DBMS_SCHEMA" > "$1"
                """);
        assertTrue(rscript.toFile().setExecutable(true));
        var command = new ProcessBuilder("bash", "-ec",
                Files.readString(Path.of(getClass().getResource("/tarball-worker.sh").toURI())),
                "bash", "output file", job.toString()).redirectErrorStream(true);
        command.environment().put("PATH", temp + ":" + System.getenv("PATH"));
        Path input = Files.write(temp.resolve("input"), TarballRService.encodeWorkerEnvironment(
                Map.of("DBMS_SCHEMA", "study schema")));
        Process process = command.redirectInput(input.toFile()).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        var id = new com.sun.security.auth.module.UnixSystem();
        if (id.getUid() == 0 || id.getGid() == 0) {
            assertEquals(1, process.waitFor(), output);
            assertFalse(Files.exists(job.resolve("output file")));
        } else {
            assertEquals(0, process.waitFor(), output);
            assertEquals("study schema", Files.readString(job.resolve("output file")));
            assertFalse(Files.exists(Path.of(Files.readString(job.resolve("home-path")))));
        }
    }

    @Test
    void rejectsEmbeddedRecordSeparatorsBeforeLaunching() {
        assertThrows(IllegalArgumentException.class, () ->
                TarballRService.encodeWorkerEnvironment(Map.of("DBMS_SCHEMA", "first\0second")));
    }
}
