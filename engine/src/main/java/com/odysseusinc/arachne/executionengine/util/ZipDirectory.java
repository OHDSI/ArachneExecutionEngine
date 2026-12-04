package com.odysseusinc.arachne.executionengine.util;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.zip.ZipException;
import net.lingala.zip4j.headers.HeaderReader;
import net.lingala.zip4j.headers.HeaderSignature;
import net.lingala.zip4j.io.inputstream.NumberedSplitRandomAccessFile;
import net.lingala.zip4j.model.Zip4jConfig;
import net.lingala.zip4j.model.ZipModel;
import net.lingala.zip4j.util.FileUtils;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static java.util.zip.ZipFile.ENDHDR;
import static java.util.zip.ZipFile.ENDOFF;
import static java.util.zip.ZipFile.ENDSIG;
import static java.util.zip.ZipFile.ENDSIZ;
import static java.util.zip.ZipFile.ENDTOT;

/** Reads the ZIP footer before zip4j allocates the central-directory model. */
final class ZipDirectory {
    private static final int MAX_COMMENT = 0xffff;
    private static final int ZIP64_LOCATOR_SIZE = 20;
    private static final int ZIP64_END_SIZE = 56;

    private ZipDirectory() { }

    static ZipModel open(File archive, int entriesLeft) throws IOException {
        File[] parts = FileUtils.isNumberedSplitFile(archive) ? FileUtils.getAllSortedNumberedSplitFiles(archive) : null;
        long lastPartStart = parts == null ? 0 : (parts.length - 1L) * parts[0].length();
        long lastPartSize = parts == null ? archive.length() : parts[parts.length - 1].length();
        try (RandomAccessFile file = parts == null ? new RandomAccessFile(archive, "r")
                : new NumberedSplitRandomAccessFile(archive, "r", parts)) {
            long count = readDirectory(file, lastPartStart, lastPartSize).entries();
            if (count > entriesLeft) {
                throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "ZIP entry limit exceeded");
            }
            if (file instanceof NumberedSplitRandomAccessFile split) {
                split.openLastSplitFileForReading();
            }
            ZipModel model = new HeaderReader().readAllHeaders(file, new Zip4jConfig(null, 4096, true));
            model.setZipFile(archive);
            if (model.getCentralDirectory().getFileHeaders().size() != count) {
                throw new ZipException("Inconsistent ZIP entry count");
            }
            return model;
        }
    }

    record Directory(long entries, long offset, long declaredSize, long end) {
        long metadataBytes(long fileSize) throws ZipException {
            if (offset < 0 || offset > end || declaredSize < 0 || declaredSize > end - offset) {
                throw new ZipException("Invalid ZIP central directory bounds");
            }
            // Charge the physical span, including the footer, comment and any ZIP64 extensible data.
            return fileSize - offset;
        }
    }

    /** Result filtering operates on an immutable, single staged .zip file. */
    static Directory inspect(File archive) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(archive, "r")) {
            return readDirectory(file, 0, file.length());
        }
    }

    private static Directory readDirectory(RandomAccessFile file, long lastPartStart, long lastPartSize) throws IOException {
        int length = (int) Math.min(lastPartSize, ENDHDR + MAX_COMMENT + ZIP64_LOCATOR_SIZE);
        long start = lastPartStart + lastPartSize - length;
        ByteBuffer tail = read(file, start, length);
        for (int end = length - ENDHDR; end >= Math.max(0, length - ENDHDR - MAX_COMMENT); end--) {
            if (tail.getInt(end) == ENDSIG) {
                int locator = end - ZIP64_LOCATOR_SIZE;
                if (locator >= 0 && tail.getInt(locator) == HeaderSignature.ZIP64_END_CENTRAL_DIRECTORY_LOCATOR.getValue()) {
                    long offset = tail.getLong(locator + 8);
                    return readZip64Directory(file, offset, start + locator);
                }
                return new Directory(Short.toUnsignedInt(tail.getShort(end + ENDTOT)),
                        Integer.toUnsignedLong(tail.getInt(end + ENDOFF)),
                        Integer.toUnsignedLong(tail.getInt(end + ENDSIZ)), start + end);
            }
        }
        throw new ZipException("Missing ZIP central directory");
    }

    private static Directory readZip64Directory(RandomAccessFile file, long offset, long locator) throws IOException {
        if (offset < 0 || offset > locator - ZIP64_END_SIZE) {
            throw new ZipException("Invalid ZIP64 directory offset");
        }
        ByteBuffer end = read(file, offset, ZIP64_END_SIZE);
        long size = end.getLong(4);
        long count = end.getLong(32);
        if (end.getInt(0) != HeaderSignature.ZIP64_END_CENTRAL_DIRECTORY_RECORD.getValue()
                || size < ZIP64_END_SIZE - 12 || size > locator - offset - 12 || count < 0) {
            throw new ZipException("Invalid ZIP64 central directory");
        }
        return new Directory(count, end.getLong(48), end.getLong(40), offset);
    }

    private static ByteBuffer read(RandomAccessFile file, long offset, int length) throws IOException {
        byte[] bytes = new byte[length];
        file.seek(offset);
        file.readFully(bytes);
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }
}
