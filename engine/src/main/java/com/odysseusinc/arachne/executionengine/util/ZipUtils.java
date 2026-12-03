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

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipOutputStream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.UnzipParameters;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.CompressionLevel;

@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class ZipUtils {
    public static void unzipFiles(File zipArchive, File destination) throws IOException {
        UnzipParameters options = new UnzipParameters();
        options.setExtractSymbolicLinks(false);
        try (ZipFile zipFile = new ZipFile(zipArchive)) {
            zipFile.extractAll(destination.getAbsolutePath(), options);
        }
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
