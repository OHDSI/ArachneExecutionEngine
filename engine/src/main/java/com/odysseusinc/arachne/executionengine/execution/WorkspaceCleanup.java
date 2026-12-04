package com.odysseusinc.arachne.executionengine.execution;

import com.google.common.io.MoreFiles;
import java.io.File;
import java.io.IOException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class WorkspaceCleanup {
    private final boolean enabled;

    public WorkspaceCleanup(@Value("${submission.cleanupResults}") boolean enabled) {
        this.enabled = enabled;
    }

    /** Release the server-created workspace without following links left by the analysis. */
    public void release(File workspace) {
        if (enabled && workspace != null) {
            try {
                MoreFiles.deleteRecursively(workspace.toPath());
            } catch (IOException | SecurityException e) {
                log.warn("Unable to remove submission workspace [{}]", workspace, e);
            }
        }
    }
}
