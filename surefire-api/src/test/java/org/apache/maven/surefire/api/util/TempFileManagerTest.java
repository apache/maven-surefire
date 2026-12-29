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
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Unit test for the surefire temp file manager.
 *
 * @author Markus Spann
 */
public class TempFileManagerTest {

    @Test
    public void testDefaultInstance() throws Exception {
        TempFileManager tfm = TempFileManager.instance();
        assertSame(tfm, TempFileManager.instance((File) null));
        assertSame(tfm, TempFileManager.instance((String) null));
        assertSame(tfm, TempFileManager.instance(new File(System.getProperty("java.io.tmpdir"))));

        assertThat(tfm.getTempDir()).isEqualTo(new File(System.getProperty("java.io.tmpdir")));
        assertThat(tfm.toString()).contains("tempDir=" + tfm.getTempDir().getPath());
        assertThat(tfm.toString()).contains("baseName=" + getInternalState(tfm, "baseName"));
    }

    @Test
    public void testSubdirInstance() {
        String subDirName = TempFileManagerTest.class.getSimpleName() + new Random().nextLong();
        TempFileManager tfm = TempFileManager.instance(subDirName);
        assertEquals(tfm.getTempDir(), new File(System.getProperty("java.io.tmpdir"), subDirName));
        assertFalse(tfm.getTempDir().exists(), tfm.getTempDir() + " should not exist");
    }

    @Test
    public void testCreateTempFileAndDelete() throws Exception {
        String subDirName = TempFileManagerTest.class.getSimpleName() + new Random().nextLong();
        TempFileManager tfm = TempFileManager.instance(subDirName);
        String prefix = "prefix";
        String suffix = "suffix";
        File tempFile = tfm.createTempFile(prefix, suffix);
        assertThat(tempFile).exists();
        assertThat(tempFile).isWritable();
        assertTrue(tempFile.getParentFile().equals(tfm.getTempDir()));
        assertThat(tempFile.getName()).startsWith(prefix);
        assertThat(tempFile.getName()).endsWith(suffix);
        assertThat(tempFile.getName()).contains((String) getInternalState(tfm, "baseName"));

        List<File> tempFiles = getInternalState(tfm, "tempFiles");
        assertThat(tempFiles).contains(tempFile);
        assertThat(tempFiles).size().isEqualTo(1);

        tfm.deleteAll();
        assertThat(tempFile).doesNotExist();
        assertThat(tfm.getTempDir()).doesNotExist();
    }

    @Test
    public void testNameTakenByDanglingLink() throws Exception {
        TempFileManager tfm =
                TempFileManager.instance(TempFileManagerTest.class.getSimpleName() + new Random().nextLong());
        String first = tfm.createTempFile("prefix", ".tmp").getName();
        int separator = first.lastIndexOf('_') + 1;
        int id = Integer.parseInt(first.substring(separator, first.length() - ".tmp".length()));
        Path directory = tfm.getTempDir().toPath();
        Path target = directory.resolve("missing");
        // other tests in this JVM can take an id too, so cover more than the next one
        List<Path> links = new ArrayList<>();
        try {
            for (int i = 1; i <= 5; i++) {
                links.add(Files.createSymbolicLink(
                        directory.resolve(first.substring(0, separator) + (id + i) + ".tmp"), target));
            }
        } catch (IOException | UnsupportedOperationException e) {
            assumeTrue(false, "symbolic links not supported: " + e);
        }

        File second = tfm.createTempFile("prefix", ".tmp");

        assertFalse(Files.isSymbolicLink(second.toPath()));
        assertThat(second).isFile();
        for (Path link : links) {
            Files.delete(link);
        }
        tfm.deleteAll();
    }

    @Test
    public void testDeleteForgetsTheFile() throws Exception {
        TempFileManager tfm =
                TempFileManager.instance(TempFileManagerTest.class.getSimpleName() + new Random().nextLong());
        File tempFile = tfm.createTempFile("prefix", "suffix");

        assertTrue(tfm.delete(tempFile));

        assertThat(tempFile).doesNotExist();
        List<File> tempFiles = getInternalState(tfm, "tempFiles");
        assertThat(tempFiles).isEmpty();
        tfm.deleteAll();
    }

    @Test
    public void testFileCreateTempFile() throws IOException {
        File tempFile = File.createTempFile("TempFileManager", ".tmp");
        assertTrue(tempFile.exists());
        assertTrue(tempFile.delete());
        assertFalse(tempFile.exists());
    }

    @Test
    public void testDeleteOnExit() {
        TempFileManager tfm = TempFileManager.instance();

        assertFalse(tfm.isDeleteOnExit());
        tfm.setDeleteOnExit(true);
        assertTrue(tfm.isDeleteOnExit());
    }

    @SuppressWarnings("unchecked")
    private static <T> T getInternalState(Object target, String fieldName) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        return (T) field.get(target);
    }
}
