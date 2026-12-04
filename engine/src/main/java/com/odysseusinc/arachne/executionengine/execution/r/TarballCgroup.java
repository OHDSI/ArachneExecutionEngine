package com.odysseusinc.arachne.executionengine.execution.r;

import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.ExecutionOutcome;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.Stage;
import com.odysseusinc.arachne.executionengine.execution.SubmissionWorkspaces;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

record TarballCgroup(Path path) {
    void configure(String control, String value) throws IOException {
        Path file = path.resolve(control);
        Files.writeString(file, value, StandardOpenOption.WRITE);
        if (!value.equals(Files.readString(file).strip())) {
            throw new IOException("Tarball R cgroup did not retain " + control + "=" + value);
        }
    }

    void attach(ProcessBuilder builder) {
        // Join before exec so even the launcher's first child inherits the limits. Preserve stdin for credentials.
        var command = new ArrayList<>(List.of("/bin/sh", "-ec",
                "echo \"$$\" > \"$1/cgroup.procs\"; shift; exec \"$@\"", "tarball-cgroup", path.toString()));
        command.addAll(builder.command());
        builder.command(command);
    }

    void kill() throws IOException {
        Files.writeString(path.resolve("cgroup.kill"), "1", StandardOpenOption.WRITE);
    }

    void finish(ExecutionOutcome outcome, int timeoutSeconds) throws IOException {
        kill();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (Files.readAllLines(path.resolve("cgroup.events")).contains("populated 1")) {
            if (System.nanoTime() >= deadline) {
                throw new IOException("Timed out draining tarball cgroup " + path);
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted draining tarball cgroup " + path, e);
            }
        }
        try {
            if (outcome != null && !SubmissionWorkspaces.workspaceFailure(outcome)
                    && Files.readAllLines(path.resolve("memory.events")).stream()
                            .anyMatch(line -> line.startsWith("oom_kill ") && !line.equals("oom_kill 0"))) {
                outcome.setStage(Stage.EXECUTE);
                outcome.setError("Tarball R memory limit exceeded");
            }
        } finally {
            Files.delete(path);
        }
    }
}
