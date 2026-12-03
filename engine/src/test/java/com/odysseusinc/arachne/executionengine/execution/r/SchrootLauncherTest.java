package com.odysseusinc.arachne.executionengine.execution.r;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledOnOs({OS.LINUX, OS.MAC})
class SchrootLauncherTest {
    @TempDir
    Path workingDir;

    @ParameterizedTest
    @CsvSource({"0,0,0", "23,0,23", "23,7,23", "0,7,7"})
    void runsTheRequestedEntryAndReturnsItsStatusAfterCleanup(int scriptStatus, int cleanupStatus, int expected)
            throws Exception {
        Path bin = Files.createDirectory(workingDir.resolve("fixture tools"));
        Path schroot = bin.resolve("schroot");
        Files.writeString(schroot, """
                #!/bin/sh
                case "$1" in
                    -b) echo test-session ;;
                    -r) [ "$4" = "-u" ] && [ "$5" != root ] || exit 98
                        while [ "$1" != "--" ]; do shift; done; shift; exec "$@" ;;
                    -e) echo "$3" > cleanup-session; exit "$CLEANUP_STATUS" ;;
                esac
                """);
        assertTrue(schroot.toFile().setExecutable(true));
        Path setpriv = bin.resolve("setpriv");
        Files.writeString(setpriv, """
                #!/bin/sh
                [ "$1" = "--no-new-privs" ] || exit 97
                shift
                exec "$@"
                """);
        assertTrue(setpriv.toFile().setExecutable(true));
        Path rscript = bin.resolve("Rscript");
        Files.writeString(rscript, """
                #!/bin/sh
                [ "$#" -eq 1 ] || exit 99
                exec /bin/sh "$1"
                """);
        assertTrue(rscript.toFile().setExecutable(true));

        Path study = Files.createDirectory(workingDir.resolve("study with spaces"));
        Files.writeString(study.resolve("run analysis.R"),
                "echo \"$ANALYSIS_ID:$DBMS_SCHEMA\" > ran-script\nexit " + scriptStatus + "\n");
        Path launcher = Path.of(getClass().getResource("/jail-schroot.sh").toURI());
        ProcessBuilder command = new ProcessBuilder("bash", launcher.toString(), workingDir.toString(),
                "study with spaces/run analysis.R", "unused.tar.gz",
                "while IFS= read -r -d '' record && [[ -n $record ]]; do export \"$record\"; done; Rscript \"$1\"").directory(workingDir.toFile());
        command.environment().put("PATH", bin + ":" + System.getenv("PATH"));
        command.environment().put("CLEANUP_STATUS", String.valueOf(cleanupStatus));
        Path output = workingDir.resolve("launcher.log");
        Process process = command.redirectErrorStream(true).redirectOutput(output.toFile()).start();

        try (var stdin = process.getOutputStream()) {
            stdin.write(TarballRService.encodeWorkerEnvironment(java.util.Map.of(
                    "ANALYSIS_ID", "441", "DBMS_SCHEMA", "schema with spaces")));
        }

        assertEquals(expected, process.waitFor(), Files.readString(output));
        assertEquals("test-session", Files.readString(workingDir.resolve("cleanup-session")).trim());
        assertEquals("441:schema with spaces", Files.readString(workingDir.resolve("ran-script")).trim());
    }
}
