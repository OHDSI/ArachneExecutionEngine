package com.odysseusinc.arachne.executionengine.api.v1;

import com.odysseusinc.arachne.executionengine.util.ResultFiles;
import jakarta.annotation.PreDestroy;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.RequestScope;

/** Keep engine-owned response files until MVC finishes writing the multipart body. */
@Component
@RequestScope
public class SynchronousResultFiles {
    private final Path stdout;
    private ResultFiles snapshot;

    public SynchronousResultFiles() throws IOException {
        stdout = Files.createTempFile("ee-stdout-", ".txt");
    }

    public Path stdout() {
        return stdout;
    }

    public List<File> collect(Path job, String exclusions) throws IOException {
        snapshot = ResultFiles.collect(job, exclusions);
        return snapshot.files();
    }

    @PreDestroy
    public void close() throws IOException {
        try {
            if (snapshot != null) {
                snapshot.close();
            }
        } finally {
            Files.deleteIfExists(stdout);
        }
    }
}
