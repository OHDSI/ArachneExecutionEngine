package com.odysseusinc.arachne.executionengine.api.v1;

import com.odysseusinc.arachne.executionengine.config.properties.ResultLimits;
import com.odysseusinc.arachne.executionengine.execution.RetainedStdout;
import com.odysseusinc.arachne.executionengine.execution.WorkspaceCleanup;
import com.odysseusinc.arachne.executionengine.util.AnalisysUtils;
import com.odysseusinc.arachne.executionengine.util.ResultFiles;
import com.odysseusinc.arachne.executionengine.util.ResultSnapshots;
import jakarta.annotation.PreDestroy;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.RequestScope;
import org.springframework.web.multipart.MultipartFile;

/** Keep engine-owned response files until MVC finishes writing the multipart body. */
@Component
@RequestScope
public class SynchronousResultFiles {
    private final ResultSnapshots snapshots;
    private final RetainedStdout log;
    private final WorkspaceCleanup cleanup;
    private File workspace;
    private ResultFiles snapshot;

    public SynchronousResultFiles(WorkspaceCleanup cleanup, ResultSnapshots snapshots, ResultLimits limits) {
        this.cleanup = cleanup;
        this.snapshots = snapshots;
        log = new RetainedStdout(limits.maxStdoutChars());
    }

    public File stage(List<MultipartFile> files, String parentDir) throws IOException {
        workspace = AnalisysUtils.extractFiles(files, parentDir, false);
        return workspace;
    }

    public Path stdout() {
        return snapshot.stdoutPath();
    }

    public RetainedStdout log() {
        return log;
    }

    public List<File> collect(String exclusions) throws IOException {
        byte[] bytes = log.toString().getBytes(StandardCharsets.UTF_8);
        snapshot = snapshots.collect(workspace.toPath(), exclusions, bytes.length);
        Files.write(stdout(), bytes);
        return snapshot.files();
    }

    @PreDestroy
    public void close() {
        try {
            if (snapshot != null) {
                snapshot.close();
            }
        } finally {
            cleanup.release(workspace);
        }
    }
}
