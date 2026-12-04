package com.odysseusinc.arachne.executionengine.execution;

import com.google.common.io.MoreFiles;
import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.ExecutionOutcome;
import com.odysseusinc.arachne.executionengine.config.properties.UploadArchiveLimits;
import com.odysseusinc.arachne.executionengine.util.AnalisysUtils;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Slf4j
@Component
public class SubmissionWorkspaces {
    public static final String EXHAUSTED = "Workspace disk or inode quota exhausted";
    public static final String UNAVAILABLE = "Workspace quota could not be verified";

    private final Path root;
    private final boolean cleanup;
    private final UploadArchiveLimits archives;
    private final List<WorkspaceVolume> slots = new ArrayList<>();

    public SubmissionWorkspaces(@Value("${analysis.dir:/etc/executions}") String directory,
                                @Value("${submission.cleanupResults}") boolean cleanup,
                                UploadArchiveLimits archives,
                                @Value("${submission.workspace.slots:}") List<String> names,
                                @Value("${submission.workspace.max-size:#{null}}") DataSize maxSize,
                                @Value("${submission.workspace.max-inodes:#{null}}") Long maxInodes) throws IOException {
        this.root = Path.of(directory);
        this.cleanup = cleanup;
        this.archives = archives;
        if (names.isEmpty() && (maxSize != null || maxInodes != null)) {
            throw new IllegalArgumentException("Workspace quota limits require submission.workspace.slots");
        }
        if (!names.isEmpty() && !cleanup) {
            throw new IllegalArgumentException("Workspace slots require submission.cleanupResults=true");
        }
        Path base = root.toAbsolutePath().normalize();
        long bytes = maxSize == null ? DataSize.ofGigabytes(10).toBytes() : maxSize.toBytes();
        long inodes = maxInodes == null ? 1_000_000L : maxInodes;
        Set<Object> devices = new HashSet<>();
        for (String name : names) {
            Path slot = base.resolve(name).normalize();
            if (Path.of(name).isAbsolute() || !slot.startsWith(base)
                    || !base.toRealPath().resolve(name).normalize().equals(slot.toRealPath())) {
                throw new IllegalArgumentException("Workspace slot must be mounted under analysis.dir: " + name);
            }
            WorkspaceVolume volume = WorkspaceVolume.open(slot, base, bytes, inodes);
            if (!devices.add(volume.device())) {
                throw new IllegalArgumentException("Workspace slots must have independent filesystems");
            }
            slots.add(volume);
        }
    }

    public File stage(List<MultipartFile> files, boolean compressed) throws IOException {
        if (slots.isEmpty()) {
            return AnalisysUtils.extractFiles(files, root.toString(), compressed, archives);
        }
        for (WorkspaceVolume slot : slots) {
            Optional<File> workspace = slot.tryStage(files, compressed, archives);
            if (workspace.isPresent()) {
                return workspace.get();
            }
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "All workspace slots are occupied");
    }

    public boolean quotasEnabled() {
        return !slots.isEmpty();
    }

    public static boolean workspaceFailure(ExecutionOutcome outcome) {
        return outcome != null && (EXHAUSTED.equals(outcome.getError())
                || UNAVAILABLE.equals(outcome.getError()));
    }

    public void supervise(File workspace, Overseer job) {
        if (!slots.isEmpty()) {
            Path parent = workspace.toPath().getParent().getParent();
            WorkspaceVolume volume = slots.stream().filter(slot -> slot.path().equals(parent)).findFirst().orElseThrow();
            volume.supervise(job);
        }
    }

    public void release(File workspace) {
        if (cleanup && workspace != null) {
            try {
                MoreFiles.deleteRecursively(workspace.toPath());
                if (!slots.isEmpty()) {
                    // A leftover runtime or staging directory keeps the slot unavailable.
                    Files.delete(workspace.toPath().getParent());
                }
            } catch (IOException | SecurityException e) {
                log.warn("Unable to remove submission workspace [{}]", workspace, e);
            }
        }
    }
}
