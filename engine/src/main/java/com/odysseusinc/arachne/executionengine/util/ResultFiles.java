package com.odysseusinc.arachne.executionengine.util;

import com.odysseusinc.arachne.executionengine.config.properties.ResultLimits;
import java.io.File;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.FileHeader;
import org.springframework.http.HttpStatus;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ResponseStatusException;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.READ;

/** Engine-owned copies shared by multipart delivery, callback retries and ZIP creation. */
public final class ResultFiles implements AutoCloseable {
    private static final AntPathMatcher MATCHER = new AntPathMatcher();
    private final Path staging;
    private final Path contents;
    private final ResultStaging.Lease lease;
    private final List<String> exclusions;
    private final List<File> files = new ArrayList<>();

    private final Runnable release;
    private final byte[] buffer = new byte[16384];
    private final long maxFileBytes;
    private long remaining;
    private int zipEntriesLeft;
    private long zipMetadataBytesLeft;
    private boolean closed;

    private ResultFiles(ResultStaging.Lease lease, String exclusions, long remaining, ResultLimits limits, Runnable release) {
        this.maxFileBytes = remaining;
        this.remaining = remaining;
        zipEntriesLeft = limits.maxZipEntries();
        zipMetadataBytesLeft = limits.maxZipMetadataSize().toBytes();
        this.release = release;
        this.lease = lease;
        this.staging = lease.directory;
        this.contents = staging.resolve("files");
        this.exclusions = Arrays.stream((exclusions == null ? "" : exclusions).split(","))
                .map(String::trim).filter(pattern -> !pattern.isEmpty())
                .map(pattern -> pattern.replace(File.separatorChar, '/')).toList();
    }

    static ResultFiles collect(Path job, String exclusions, long remaining, ResultLimits limits, ResultStaging.Lease lease, Runnable release) throws IOException {
        Path root = job.toAbsolutePath();
        ResultFiles snapshot = new ResultFiles(lease, exclusions, remaining, limits, release);
        try (var parent = Files.newDirectoryStream(root.getParent())) {
            if (!(parent instanceof SecureDirectoryStream<Path> secure)) {
                throw new IOException("Result collection requires a filesystem supporting secure directory streams");
            }
            Files.createDirectory(snapshot.contents);
            try (var directory = secure.newDirectoryStream(root.getFileName(), NOFOLLOW_LINKS)) {
                snapshot.copyDirectory(directory, root);
            }
            snapshot.files.sort(Comparator.naturalOrder());
            return snapshot;
        }
    }

    private void copyDirectory(SecureDirectoryStream<Path> directory, Path root) throws IOException {
        for (Path entry : directory) {
            Path name = entry.getFileName();
            Path relative = root.relativize(entry);
            if (excluded(relative.toString().replace(File.separatorChar, '/'))) {
                continue;
            }
            var view = directory.getFileAttributeView(name, BasicFileAttributeView.class, NOFOLLOW_LINKS);
            BasicFileAttributes attrs = view.readAttributes();
            if (attrs.isDirectory()) {
                try (var child = directory.newDirectoryStream(name, NOFOLLOW_LINKS)) {
                    copyDirectory(child, root);
                }
            } else if (attrs.isRegularFile()) {
                // A multiply-linked inode can also have a name outside the workspace.
                if (entry.getFileSystem().supportedFileAttributeViews().contains("unix")
                        && ((Number) Files.getAttribute(entry, "unix:nlink", NOFOLLOW_LINKS)).longValue() > 1) {
                    continue;
                }
                Path copy = contents.resolve(relative);
                Files.createDirectories(copy.getParent());
                if (attrs.size() > remaining) {
                    throw ResultSnapshots.sizeExceeded();
                }
                try (var input = Channels.newInputStream(directory.newByteChannel(name, Set.of(READ, NOFOLLOW_LINKS)));
                     var output = Files.newOutputStream(copy)) {
                    for (int count; (count = input.read(buffer)) != -1; ) {
                        if (count > remaining) {
                            throw ResultSnapshots.sizeExceeded();
                        }
                        lease.reserve(count);
                        output.write(buffer, 0, count);
                        remaining -= count;
                    }
                }
                if (attrs.fileKey() == null || !attrs.fileKey().equals(view.readAttributes().fileKey())) {
                    throw new IOException("Result file changed during collection");
                }
                if (name.toString().endsWith(".zip")) {
                    long before = Files.size(copy);
                    filterArchive(copy, before);
                    remaining -= Math.max(0, Files.size(copy) - before);
                    if (remaining < 0) {
                        throw ResultSnapshots.sizeExceeded();
                    }
                }
                files.add(copy.toFile());
            }
        }
    }

    private boolean excluded(String path) {
        String prefix = "";
        for (String part : path.split("/")) {
            if (part.equals(".") || part.isEmpty()) {
                continue;
            }
            if (part.startsWith(".") || part.equals("renv") || part.endsWith(".jar")) {
                return true;
            }
            prefix = prefix.isEmpty() ? part : prefix + "/" + part;
            for (String pattern : exclusions) {
                if (MATCHER.match(pattern, prefix)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean excludedHeader(FileHeader header) {
        // ZIP stores the Unix file type in the upper bits of its external attributes.
        boolean symlink = (header.getExternalFileAttributes()[3] & 0xf0) == 0xa0;
        return symlink || excluded(header.getFileName().replace('\\', '/'));
    }

    private void filterArchive(Path copy, long fileSize) throws IOException {
        ZipDirectory.Directory directory = ZipDirectory.inspect(copy.toFile());
        long metadataBytes = directory.metadataBytes(fileSize);
        if (directory.entries() > zipEntriesLeft || metadataBytes > zipMetadataBytesLeft) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "Result ZIP metadata limit exceeded");
        }
        zipEntriesLeft -= (int) directory.entries();
        zipMetadataBytesLeft -= metadataBytes;
        try (ZipFile zip = new ZipFile(copy.toFile())) {
            List<String> remove = zip.getFileHeaders().stream().filter(this::excludedHeader)
                    .map(FileHeader::getFileName).toList();
            if (!remove.isEmpty()) {
                // zip4j rewrites retained raw entries to a sibling file, then regenerates its directory.
                // Budget for the input span, UTF-8 re-encoding (up to 3 bytes per original byte),
                // and ZIP64 extra fields/footer before it creates that temporary copy.
                long scratch = Math.addExact(fileSize, Math.addExact(3 * metadataBytes,
                        128L * (zip.getFileHeaders().size() + 1L)));
                lease.reserve(scratch);
                zip.removeFiles(remove);
                long retainedBytes = Files.size(copy);
                lease.refund(scratch - retainedBytes + fileSize);
                if (zip.getFileHeaders().stream().anyMatch(this::excludedHeader)) {
                    throw new IOException("Unable to apply result exclusions to archive");
                }
            }
        }
    }

    public void writeStdout(byte[] bytes) throws IOException {
        lease.reserve(bytes.length);
        Files.write(stdoutPath(), bytes);
    }

    public Path stdoutPath() {
        return staging.resolve("stdout.txt");
    }

    public List<File> files() {
        return List.copyOf(files);
    }

    public List<File> compress(String archiveName, Long maximumSize) throws IOException {
        Path output = Files.createDirectory(staging.resolve("archive"));
        ZipUtils.compressAndSplit(contents, files, output.resolve(archiveName), maximumSize, maxFileBytes, lease);
        try (var parts = Files.list(output)) {
            return parts.sorted().map(Path::toFile).toList();
        }
    }

    @Override
    public synchronized void close() {
        if (!closed) {
            closed = true;
            try {
                lease.close();
            } finally {
                release.run();
            }
        }
    }
}
