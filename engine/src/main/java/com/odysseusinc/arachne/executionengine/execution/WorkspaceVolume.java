package com.odysseusinc.arachne.executionengine.execution;

import com.odysseusinc.arachne.execution_engine_common.api.v1.dto.Stage;
import com.odysseusinc.arachne.executionengine.config.properties.UploadArchiveLimits;
import com.odysseusinc.arachne.executionengine.util.AnalisysUtils;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import static com.odysseusinc.arachne.executionengine.execution.SubmissionWorkspaces.EXHAUSTED;
import static com.odysseusinc.arachne.executionengine.execution.SubmissionWorkspaces.UNAVAILABLE;

/** One dedicated bounded Linux filesystem, shared with the runtime. */
@Slf4j
record WorkspaceVolume(Path path, Object device) {
    static WorkspaceVolume open(Path path, Path root, long maxBytes, long maxInodes) throws IOException {
        Object device = Files.getAttribute(path, "unix:dev");
        if (!Files.isDirectory(path) || device.equals(Files.getAttribute(root, "unix:dev"))
                || device.equals(Files.getAttribute(path.getParent(), "unix:dev"))) {
            throw new IOException("Workspace slot needs its own mounted filesystem: " + path);
        }
        WorkspaceVolume volume = new WorkspaceVolume(path, device);
        Capacity capacity = volume.capacity();
        if (capacity.bytes <= 0 || capacity.bytes > maxBytes || capacity.inodes <= 0 || capacity.inodes > maxInodes) {
            throw new IOException("Workspace filesystem exceeds configured byte or inode capacity: " + path);
        }
        return volume;
    }

    private void verifyMounted() throws IOException {
        if (!device.equals(Files.getAttribute(path, "unix:dev"))) {
            throw new IOException("Workspace filesystem changed: " + path);
        }
    }

    Optional<File> tryStage(List<MultipartFile> files, boolean compressed, UploadArchiveLimits archives) throws IOException {
        verifyMounted();
        Path lease = path.resolve("lease");
        try {
            Files.createDirectory(lease);
        } catch (FileAlreadyExistsException busy) {
            return Optional.empty();
        }
        try {
            return Optional.of(AnalisysUtils.extractFiles(files, lease.toString(), compressed, archives));
        } catch (IOException | RuntimeException failure) {
            try {
                Files.delete(lease);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            if (failure instanceof IOException io && outOfSpace(io)) {
                throw new ResponseStatusException(HttpStatus.INSUFFICIENT_STORAGE, EXHAUSTED, failure);
            }
            throw failure;
        }
    }

    private static boolean outOfSpace(IOException failure) {
        String reason = failure instanceof FileSystemException fs ? fs.getReason() : failure.getMessage();
        return "No space left on device".equals(reason) || "Disk quota exceeded".equals(reason);
    }

    private record Capacity(long bytes, long availableBlocks, long inodes, long availableInodes) {}

    private Capacity capacity() throws IOException {
        // Java FileStore has no inode counters. GNU stat reads all counters in one statfs call.
        Process stat = new ProcessBuilder("/usr/bin/stat", "-f", "-c", "%S %b %a %c %d", "--", path.toString()).start();
        try (var output = stat.inputReader(StandardCharsets.US_ASCII)) {
            if (!stat.waitFor(5, TimeUnit.SECONDS) || stat.exitValue() != 0) {
                throw new IOException("Cannot read workspace filesystem capacity: " + path);
            }
            String line = output.readLine();
            String[] fields = line == null ? new String[0] : line.trim().split(" +");
            if (fields.length != 5) {
                throw new IOException("Unexpected workspace filesystem statistics");
            }
            return new Capacity(Math.multiplyExact(Long.parseLong(fields[0]), Long.parseLong(fields[1])),
                    Long.parseLong(fields[2]), Long.parseLong(fields[3]), Long.parseLong(fields[4]));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted reading workspace capacity", e);
        } catch (NumberFormatException | ArithmeticException e) {
            throw new IOException("Invalid workspace filesystem statistics", e);
        } finally {
            stat.destroyForcibly();
        }
    }

    String failure() {
        try {
            Capacity capacity = capacity();
            return capacity.availableBlocks == 0 || capacity.availableInodes == 0 ? EXHAUSTED : null;
        } catch (IOException e) {
            log.warn("Unable to inspect workspace [{}]", path, e);
            return UNAVAILABLE;
        }
    }

    void supervise(Overseer job) {
        AtomicReference<String> failure = new AtomicReference<>();
        CountDownLatch finished = new CountDownLatch(1);
        Thread.startVirtualThread(() -> {
            try {
                while (!finished.await(1, TimeUnit.SECONDS)) {
                    if (failure.get() == null) {
                        failure.set(failure());
                    }
                    if (failure.get() != null) {
                        // Retry stop requests until the runtime confirms termination.
                        job.abort();
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        job.whenComplete((outcome, error) -> {
            finished.countDown();
            if (outcome != null) {
                String reason = failure.get();
                if (reason == null) {
                    reason = failure();
                }
                if (reason != null) {
                    outcome.setStage(Stage.EXECUTE);
                    outcome.setError(reason);
                }
            }
        });
    }
}
