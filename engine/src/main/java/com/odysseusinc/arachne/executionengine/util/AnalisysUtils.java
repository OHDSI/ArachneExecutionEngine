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
 * Created: March 24, 2017
 *
 */

package com.odysseusinc.arachne.executionengine.util;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FileUtils;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.multipart.MultipartFile;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

@Slf4j
public class AnalisysUtils {
    private static final String VISITOR_ACCESS_ERROR = "Access error when access to file '{}'. Skipped";
    public static final PathMatcher EXCLUDE_JARS_MATCHER = FileSystems.getDefault().getPathMatcher("glob:**.jar");

    public static List<File> getDirectoryItems(File parentDir, Function<Path, Optional<File>> func) {

        if (!parentDir.isDirectory()) {
            throw new IllegalArgumentException();
        }
        List<File> result = new ArrayList<>();
        try {
            Files.walkFileTree(parentDir.toPath(), new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path path, BasicFileAttributes attrs) throws IOException {

                    func.apply(path).ifPresent(result::add);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) throws IOException {

                    log.info(VISITOR_ACCESS_ERROR, file.getFileName().toString());
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ex) {
            log.error(ex.getMessage(), ex);
        }
        result.sort(Comparator.comparing(File::getName));
        return result;
    }

    public static List<File> getDirectoryItems(File parentDir) {

        return getDirectoryItems(parentDir, p -> Optional.of(p.toFile()));
    }

    public static List<File> getDirectoryItemsFiltered(File parentDir, PathMatcher matcher) {

        return getDirectoryItems(parentDir, p -> matcher.matches(p) ? Optional.of(p.toFile()) : Optional.empty());
    }

    public static List<File> getDirectoryItemsExclude(File parentDir, PathMatcher exclude) {

        return getDirectoryItems(parentDir, p -> exclude.matches(p) ? Optional.empty() : Optional.of(p.toFile()));
    }

    public static File extractFiles(List<MultipartFile> files, String parentDir, boolean compressed) throws IOException {
        Path parent = Path.of(parentDir);
        Path directory = Files.createTempDirectory(parent, "exec-");
        try {
            if (compressed) {
                Path archives = Files.createTempDirectory(parent, "archives-");
                try {
                    List<Path> staged = writeUploads(archives, files);
                    for (Path archive : staged.stream().sorted().toList()) {
                        ZipUtils.unzipFiles(archive.toFile(), directory.toFile());
                    }
                } finally {
                    FileUtils.deleteDirectory(archives.toFile());
                }
            } else {
                writeUploads(directory, files);
            }
            return directory.toFile();
        } catch (IOException | RuntimeException e) {
            FileUtils.deleteDirectory(directory.toFile());
            throw e;
        }
    }

    private static List<Path> writeUploads(Path directory, List<MultipartFile> files) throws IOException {
        List<Path> staged = new ArrayList<>();
        for (MultipartFile file : files) {
            String name = file.getOriginalFilename();
            if (name == null || name.isBlank() || name.equals(".") || name.equals("..")
                    || name.contains("/") || name.contains("\\") || name.contains(":") || name.indexOf('\0') >= 0) {
                throw new InvalidUploadException("Each uploaded part requires a plain filename.");
            }
            Path target = directory.resolve(name);
            try (InputStream input = file.getInputStream()) {
                Files.copy(input, target);
            } catch (FileAlreadyExistsException e) {
                throw new InvalidUploadException("Uploaded filenames must be unique.");
            }
            staged.add(target);
        }
        return staged;
    }

    @ResponseStatus(HttpStatus.BAD_REQUEST)
    private static class InvalidUploadException extends IOException {
        InvalidUploadException(String message) {
            super(message);
        }
    }
}
