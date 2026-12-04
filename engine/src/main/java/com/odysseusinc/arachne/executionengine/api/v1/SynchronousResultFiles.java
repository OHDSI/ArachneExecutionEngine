package com.odysseusinc.arachne.executionengine.api.v1;

import com.odysseusinc.arachne.executionengine.execution.WorkspaceCleanup;
import com.odysseusinc.arachne.executionengine.util.AnalisysUtils;
import com.odysseusinc.arachne.executionengine.util.ResultFiles;
import jakarta.annotation.PreDestroy;
import java.io.File;
import java.io.IOException;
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
    private final Path stdout;
    private final WorkspaceCleanup cleanup;
    private File workspace;
    private ResultFiles snapshot;

    public SynchronousResultFiles(WorkspaceCleanup cleanup) throws IOException {
        this.cleanup = cleanup;
        stdout = Files.createTempFile("ee-stdout-", ".txt");
    }

    public File stage(List<MultipartFile> files, String parentDir) throws IOException {
        workspace = AnalisysUtils.extractFiles(files, parentDir, false);
        return workspace;
    }

    public Path stdout() {
        return stdout;
    }

    public List<File> collect(String exclusions) throws IOException {
        snapshot = ResultFiles.collect(workspace.toPath(), exclusions);
        return snapshot.files();
    }

    @PreDestroy
    public void close() throws IOException {
        try (ResultFiles responseFiles = snapshot) {
            Files.deleteIfExists(stdout);
        } finally {
            cleanup.release(workspace);
        }
    }
}
