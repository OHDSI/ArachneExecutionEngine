package com.odysseusinc.arachne.executionengine.execution.r;

import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.ExecutionOutcome;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.Stage;
import com.odysseusinc.arachne.executionengine.execution.SubmissionWorkspaces;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import lombok.extern.slf4j.Slf4j;

/** R can release temporary files during error unwinding, before the launcher observes its exit. */
@Slf4j
final class TarballQuotaProbe implements AutoCloseable {
    private final Path path;
    private final FileChannel signal;

    TarballQuotaProbe(Path workspace) throws IOException {
        path = Files.createTempFile(workspace, ".ee-quota-", ".tmp");
        signal = FileChannel.open(path, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        try {
            signal.write(ByteBuffer.wrap(new byte[]{1}));
        } catch (IOException e) {
            close();
            throw e;
        }
    }

    String filename() {
        return path.getFileName().toString();
    }

    void apply(ExecutionOutcome outcome) {
        if (outcome != null) {
            try {
                if (signal.size() == 0) {
                    outcome.setStage(Stage.EXECUTE);
                    outcome.setError(SubmissionWorkspaces.EXHAUSTED);
                }
            } catch (IOException e) {
                log.warn("Cannot read tarball workspace quota observation", e);
                outcome.setStage(Stage.EXECUTE);
                outcome.setError(SubmissionWorkspaces.UNAVAILABLE);
            }
        }
    }

    @Override
    public void close() {
        try (signal) {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("Cannot release tarball workspace quota probe", e);
        }
    }
}
