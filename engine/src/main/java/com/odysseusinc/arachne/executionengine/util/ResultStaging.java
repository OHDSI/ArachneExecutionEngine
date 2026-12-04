package com.odysseusinc.arachne.executionengine.util;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FileUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;
import org.springframework.web.server.ResponseStatusException;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** A single engine owns this directory. Reservations cover staged bytes until their copies are deleted. */
@Component
@Slf4j
public final class ResultStaging implements AutoCloseable {
    private final Path root;
    private final FileChannel owner;
    private long available;

    public ResultStaging(@Value("${submission.results.staging-directory:${java.io.tmpdir}/arachne-result-staging}") Path directory,
                         @Value("${submission.results.staging-budget:8GB}") DataSize budget) throws IOException {
        if (budget.toBytes() <= 0) {
            throw new IllegalArgumentException("Result staging budget must be positive");
        }
        root = prepareDirectory(directory);
        owner = FileChannel.open(root.resolve(".engine.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
        try {
            if (owner.tryLock() == null) {
                throw new IOException("Result staging directory already in use: " + root);
            }
            // Only account for leftovers. An operator may have other files on this volume.
            long existing = 0;
            try (var entries = Files.newDirectoryStream(root, "ee-results-*")) {
                for (Path path : entries) {
                    if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
                        existing = Math.addExact(existing, FileUtils.sizeOfDirectory(path.toFile()));
                    }
                }
            }
            available = Math.min(budget.toBytes() - existing, Files.getFileStore(root).getUsableSpace());
        } catch (IOException | RuntimeException e) {
            owner.close();
            throw e;
        }
    }

    private static Path prepareDirectory(Path directory) throws IOException {
        if (directory.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.createDirectories(directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            var mode = Files.getPosixFilePermissions(directory, NOFOLLOW_LINKS);
            if (Files.isSymbolicLink(directory) || mode.contains(PosixFilePermission.GROUP_WRITE)
                    || mode.contains(PosixFilePermission.OTHERS_WRITE)) {
                throw new IOException("Result staging directory must be writable only by its owner: " + directory);
            }
            // A container's effective UID may have no entry in /etc/passwd.
            Path probe = Files.createTempFile("ee-staging-owner-", ".tmp");
            try {
                if (!Files.getOwner(directory, NOFOLLOW_LINKS).equals(Files.getOwner(probe, NOFOLLOW_LINKS))) {
                    throw new IOException("Result staging directory must be owned by the engine: " + directory);
                }
            } finally {
                Files.delete(probe);
            }
        } else {
            Files.createDirectories(directory);
        }
        return directory.toRealPath();
    }

    Lease open(Path job) throws IOException {
        Path workspace = job.toRealPath();
        if (root.startsWith(workspace) || workspace.startsWith(root)) {
            throw new IOException("Result staging and job workspaces must be in separate directories");
        }
        return new Lease(Files.createTempDirectory(root, "ee-results-"));
    }

    @Override
    @PreDestroy
    public void close() throws IOException {
        owner.close();
    }

    final class Lease implements AutoCloseable {
        final Path directory;
        private long reserved;

        private Lease(Path directory) {
            this.directory = directory;
        }

        void reserve(long bytes) {
            synchronized (ResultStaging.this) {
                if (bytes > available) {
                    throw new ResponseStatusException(HttpStatus.INSUFFICIENT_STORAGE, "Result staging disk budget exhausted");
                }
                available -= bytes;
                reserved += bytes;
            }
        }

        void refund(long bytes) {
            synchronized (ResultStaging.this) {
                available += bytes;
                reserved -= bytes;
            }
        }

        @Override
        public void close() {
            try {
                FileUtils.deleteDirectory(directory.toFile());
                refund(reserved);
            } catch (IOException e) {
                // Refunding here would let later deliveries reuse space still occupied on disk.
                log.error("Cannot release result staging directory [{}]; retaining its disk reservation", directory, e);
            }
        }
    }
}
