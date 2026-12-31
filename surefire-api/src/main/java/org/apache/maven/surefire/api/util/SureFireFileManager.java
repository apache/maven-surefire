/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.maven.surefire.api.util;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Centralized file management of temporary files in surefire.<br>
 * Files are deleted on VM exit.
 *
 * @author Markus Spann
 */
public final class SureFireFileManager {

    private static TempFileManager instance;

    /**
     * Each JVM gets a new directory, which only the current user can access where the file system supports it.
     */
    private static TempFileManager create() {
        String subDirName = "surefire";

        // create directory name suffix from legal chars in the current user name
        // or a timestamp with millisecond resolution as fallback
        String userSuffix = Stream.of("user.name", "USER", "USERNAME")
                .map(System::getProperty)
                .filter(Objects::nonNull)
                .findFirst()
                .map(u -> u.replaceAll("[^A-Za-z0-9\\-_]", ""))
                .map(u -> u.isEmpty() ? null : u)
                .orElse(Long.toString(System.currentTimeMillis()));

        if (userSuffix != null) {
            subDirName += "-" + userSuffix;
        }

        File parent = new File(TempFileManager.getJavaIoTmpDir());
        // may point to a directory that doesn't exist yet
        parent.mkdirs();
        try {
            TempFileManager tfm = TempFileManager.instance(
                    Files.createTempDirectory(parent.toPath(), subDirName + "-").toFile());
            tfm.setDeleteOnExit(true);
            return tfm;
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to create temporary directory in " + parent, e);
        }
    }

    public static synchronized File createTempFile(String prefix, String suffix) {
        // the directory can be gone in a long running JVM, when the system cleans up old temporary files
        if (instance == null || !instance.getTempDir().isDirectory()) {
            instance = create();
        }
        return instance.createTempFile(prefix, suffix);
    }
}
