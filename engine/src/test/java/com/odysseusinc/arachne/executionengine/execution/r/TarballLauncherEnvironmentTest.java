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
    void rejectsEmbeddedRecordSeparatorsBeforeLaunching() {
        assertThrows(IllegalArgumentException.class, () ->
                TarballRService.encodeWorkerEnvironment(Map.of("DBMS_SCHEMA", "first\0second")));
    }
}
