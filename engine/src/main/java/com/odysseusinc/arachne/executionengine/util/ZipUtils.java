/*
 *
 * Copyright 2018 Odysseus Data Services, inc.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Company: Odysseus Data Services, Inc.
 * Product Owner/Architecture: Gregory Klebanov
 * Authors: Pavel Grafkin, Alexandr Ryabokon, Vitaly Koulakov, Anton Gackovka, Maria Pozhidaeva, Mikhail Mironov
 * Created: August 08, 2017
 *
 */

package com.odysseusinc.arachne.executionengine.util;

import com.odysseusinc.arachne.executionengine.config.properties.UploadArchiveLimits;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.zip.ZipOutputStream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.FileHeader;
import net.lingala.zip4j.model.ZipModel;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.CompressionLevel;
import net.lingala.zip4j.util.UnzipUtil;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class ZipUtils {
    public static void unzipFiles(File zipArchive, File destination) throws IOException {
        unzipFiles(List.of(zipArchive.toPath()), destination.toPath(), UploadArchiveLimits.DEFAULTS);
    }

    static void unzipFiles(List<Path> archives, Path destination, UploadArchiveLimits limits) throws IOException {
        Files.createDirectories(destination);
        Path root = destination.toRealPath();
        long bytesLeft = limits.maxExpandedSize().toBytes();
        int entriesLeft = limits.maxEntries();
        byte[] buffer = new byte[8192];
        for (Path archive : archives) {
            ZipModel zip = ZipDirectory.open(archive.toFile(), entriesLeft);
            List<FileHeader> headers = zip.getCentralDirectory().getFileHeaders();
            entriesLeft -= headers.size();
            for (FileHeader header : headers) {
                bytesLeft -= extractEntry(zip, header, root, buffer, bytesLeft);
            }
        }
    }

    private static long extractEntry(ZipModel zip, FileHeader header, Path root, byte[] buffer,
                                     long bytesLeft) throws IOException {
        String name = header.getFileName().replace('\\', '/');
        // zip4j marks Unix symbolic links in bit 5 of the high mode byte.
        if ((header.getExternalFileAttributes()[3] & 0x20) != 0 || name.startsWith("__MACOSX")) {
            return 0;
        }
        Path target = root.resolve(name).toFile().getCanonicalFile().toPath();
        if (!target.startsWith(root) || (target.equals(root) && !header.isDirectory())) {
            throw new IOException("ZIP entry is outside the job directory");
        }
        if (header.isDirectory()) {
            // Keep staging directories traversable so a later rejected part can be cleaned up.
            Files.createDirectories(target);
            return 0;
        }
        Files.createDirectories(target.getParent());
        long written = 0;
        try (var input = UnzipUtil.createZipInputStream(zip, header, null);
             var output = Files.newOutputStream(target, StandardOpenOption.CREATE,
                     StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS)) {
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (count > bytesLeft - written) {
                    throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "ZIP expanded size limit exceeded");
                }
                output.write(buffer, 0, count);
                written += count;
            }
        }
        UnzipUtil.applyFileAttributes(header, target.toFile());
        return written;
    }

    static void compressAndSplit(Path root, List<File> files, Path archive, Long maximumSize) throws IOException {
        if (files.isEmpty()) {
            try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
                zip.finish();
            }
            return;
        }
        ZipParameters parameters = new ZipParameters();
        parameters.setCompressionLevel(CompressionLevel.MAXIMUM);
        parameters.setDefaultFolderPath(root.toString());
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            if (maximumSize == null) {
                zip.addFiles(files, parameters);
            } else {
                zip.createSplitZipFile(files, parameters, true, maximumSize);
            }
        }
    }
}
