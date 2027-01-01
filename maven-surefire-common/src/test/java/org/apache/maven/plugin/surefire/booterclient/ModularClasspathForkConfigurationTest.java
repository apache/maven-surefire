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
package org.apache.maven.plugin.surefire.booterclient;

import java.io.File;
import java.io.FileWriter;
import java.nio.file.Files;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Properties;

import org.apache.maven.plugin.surefire.booterclient.lazytestprovider.Commandline;
import org.apache.maven.plugin.surefire.log.api.NullConsoleLogger;
import org.apache.maven.surefire.api.util.SureFireFileManager;
import org.apache.maven.surefire.booter.ClassLoaderConfiguration;
import org.apache.maven.surefire.booter.Classpath;
import org.apache.maven.surefire.booter.ForkedBooter;
import org.apache.maven.surefire.booter.ModularClasspath;
import org.apache.maven.surefire.booter.ModularClasspathConfiguration;
import org.apache.maven.surefire.booter.StartupConfiguration;
import org.apache.maven.surefire.extensions.ForkNodeFactory;
import org.junit.jupiter.api.Test;

import static java.io.File.pathSeparatorChar;
import static java.io.File.separator;
import static java.io.File.separatorChar;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.Files.readAllLines;
import static java.util.Arrays.asList;
import static java.util.Collections.singleton;
import static org.apache.maven.plugin.surefire.SurefireHelper.escapeToPlatformPath;
import static org.apache.maven.surefire.booter.Classpath.emptyClasspath;
import static org.apache.maven.surefire.shared.lang3.StringUtils.replace;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * @author <a href="mailto:tibordigana@apache.org">Tibor Digana (tibor17)</a>
 * @since 2.21.0.Jigsaw
 */
public class ModularClasspathForkConfigurationTest {
    @Test
    @SuppressWarnings("ResultOfMethodCallIgnored")
    public void shouldCreateModularArgsFile() throws Exception {
        Classpath booter = new Classpath(asList("booter.jar", "non-modular.jar"));
        File target = new File("target").getCanonicalFile();
        File tmp = new File(target, "surefire");
        tmp.mkdirs();
        File pwd = new File(".").getCanonicalFile();

        ModularClasspathForkConfiguration config = new ModularClasspathForkConfiguration(
                booter,
                tmp,
                "",
                pwd,
                new Properties(),
                "",
                Collections.<String, String>emptyMap(),
                new String[0],
                true,
                1,
                true,
                new Platform(),
                new NullConsoleLogger(),
                mock(ForkNodeFactory.class));

        File patchFile = new File("target" + separatorChar + "test-classes");
        File descriptor = new File(tmp, "module-info.class");
        descriptor.createNewFile();
        List<String> modulePath = asList("modular.jar", "target" + separatorChar + "classes");
        List<String> classPath = asList("booter.jar", "non-modular.jar", patchFile.getPath());
        Collection<String> packages = singleton("org.apache.abc");
        String startClassName = ForkedBooter.class.getName();

        File jigsawArgsFile = config.createArgsFile(
                "abc",
                modulePath,
                classPath,
                packages,
                patchFile,
                startClassName,
                true,
                Collections.<String[]>emptyList());

        assertThat(jigsawArgsFile).isNotNull();

        List<String> argsFileLines = readAllLines(jigsawArgsFile.toPath(), UTF_8);

        assertThat(argsFileLines).hasSize(13);

        assertThat(argsFileLines.get(0)).isEqualTo("--module-path");

        assertThat(argsFileLines.get(1))
                .isEqualTo("\"modular.jar"
                        + pathSeparatorChar
                        + "target" + (separatorChar == '\\' ? "\\\\" : "/") + "classes\"");

        assertThat(argsFileLines.get(2)).isEqualTo("--class-path");

        assertThat(argsFileLines.get(3))
                .isEqualTo("\"booter.jar"
                        + pathSeparatorChar
                        + "non-modular.jar"
                        + pathSeparatorChar
                        + replace(patchFile.getPath(), "\\", "\\\\")
                        + "\"");

        assertThat(argsFileLines.get(4)).isEqualTo("--patch-module");

        assertThat(argsFileLines.get(5)).isEqualTo("abc=\"" + replace(patchFile.getPath(), "\\", "\\\\") + "\"");

        assertThat(argsFileLines.get(6)).isEqualTo("--add-opens");

        assertThat(argsFileLines.get(7)).isEqualTo("abc/org.apache.abc=ALL-UNNAMED");

        assertThat(argsFileLines.get(8)).isEqualTo("--add-reads");

        assertThat(argsFileLines.get(9)).isEqualTo("abc=ALL-UNNAMED");

        assertThat(argsFileLines.get(10)).isEqualTo("--add-modules");

        assertThat(argsFileLines.get(11)).isEqualTo("ALL-MODULE-PATH");

        assertThat(argsFileLines.get(12)).isEqualTo(ForkedBooter.class.getName());

        ModularClasspath modularClasspath = new ModularClasspath("abc", modulePath, packages, patchFile, true);
        Classpath testClasspathUrls = new Classpath(singleton("target" + separator + "test-classes"));
        Classpath surefireClasspathUrls = Classpath.emptyClasspath();
        ModularClasspathConfiguration modularClasspathConfiguration = new ModularClasspathConfiguration(
                modularClasspath, testClasspathUrls, surefireClasspathUrls, emptyClasspath(), true, true);
        ClassLoaderConfiguration clc = new ClassLoaderConfiguration(true, true);
        StartupConfiguration startupConfiguration = new StartupConfiguration(
                "JUnitCoreProvider", modularClasspathConfiguration, clc, null, Collections.<String[]>emptyList());
        Commandline cli = new Commandline();
        config.resolveClasspath(
                cli,
                ForkedBooter.class.getName(),
                startupConfiguration,
                pwd,
                SureFireFileManager.createTempFile("surefire", "surefire-reports"));

        assertThat(cli.getArguments()).isNotNull();
        assertThat(cli.getArguments()).hasSize(1);
        assertThat(cli.getArguments()[0]).startsWith("@");
        // the file behind the argument: on Windows a long path gets a \\?\ prefix in the argument
        assertThat(cli.getTempFiles()).hasSize(1);
        File argFile = cli.getTempFiles().get(0);
        assertThat(cli.getArguments()[0]).isEqualTo("@" + escapeToPlatformPath(argFile.getAbsolutePath()));
        assertThat(argFile).isFile();
        List<String> argsFileLines2 = readAllLines(argFile.toPath(), UTF_8);
        assertThat(argsFileLines2).hasSize(13);
        for (int i = 0; i < argsFileLines2.size(); i++) {
            String line = argsFileLines2.get(i);
            assertThat(line).isEqualTo(argsFileLines.get(i));
        }
    }

    @Test
    @SuppressWarnings("ResultOfMethodCallIgnored")
    public void shouldUseModuleInfoPatchArgsWhenPresent() throws Exception {
        Classpath booter = new Classpath(asList("booter.jar", "non-modular.jar"));
        File target = new File("target").getCanonicalFile();
        File tmp = new File(target, "surefire");
        tmp.mkdirs();
        File pwd = new File(".").getCanonicalFile();

        ModularClasspathForkConfiguration config = new ModularClasspathForkConfiguration(
                booter,
                tmp,
                "",
                pwd,
                new Properties(),
                "",
                Collections.<String, String>emptyMap(),
                new String[0],
                true,
                1,
                true,
                new Platform(),
                new NullConsoleLogger(),
                mock(ForkNodeFactory.class));

        // Create a patchFile directory with module-info-patch.args
        File patchFile = Files.createTempDirectory("surefire-test-patch").toFile();
        try {
            File metaInf = new File(patchFile, "META-INF/maven");
            metaInf.mkdirs();
            File patchArgs = new File(metaInf, "module-info-patch.args");
            try (FileWriter fw = new FileWriter(patchArgs)) {
                fw.write("--add-modules junit,org.junit.jupiter.api\n");
                fw.write("--add-reads mymod=junit,org.junit.jupiter.api,ALL-UNNAMED\n");
                fw.write("--add-exports mymod/com.example.internal=ALL-UNNAMED\n");
            }

            List<String> modulePath = asList("modular.jar", "target" + separatorChar + "classes");
            List<String> classPath = asList("booter.jar", "non-modular.jar", patchFile.getPath());
            Collection<String> packages = singleton("com.example.test");
            String startClassName = ForkedBooter.class.getName();

            File jigsawArgsFile = config.createArgsFile(
                    "mymod",
                    modulePath,
                    classPath,
                    packages,
                    patchFile,
                    startClassName,
                    true,
                    Collections.<String[]>emptyList());

            assertThat(jigsawArgsFile).isNotNull();
            List<String> lines = readAllLines(jigsawArgsFile.toPath(), UTF_8);

            // Should contain --patch-module (always generated by surefire)
            assertThat(lines).anyMatch(l -> l.equals("--patch-module"));

            // Should contain --add-exports from module-info-patch.args (not auto-generated)
            assertThat(lines).anyMatch(l -> l.equals("--add-exports mymod/com.example.internal=ALL-UNNAMED"));

            // Should NOT contain --add-modules from module-info-patch.args (surefire skips these)
            assertThat(lines)
                    .noneMatch(l -> l.contains("junit,org.junit.jupiter.api") && !l.contains("ALL-MODULE-PATH"));

            // Should contain --add-reads with ALL-UNNAMED (surefire's own, not from file)
            assertThat(lines).anyMatch(l -> l.equals("mymod=ALL-UNNAMED"));

            // Should STILL contain auto-generated --add-opens for test packages
            // (surefire always generates these for JUnit reflection access)
            assertThat(lines).anyMatch(l -> l.equals("mymod/com.example.test=ALL-UNNAMED"));

            // Should still have --add-modules ALL-MODULE-PATH
            assertThat(lines).anyMatch(l -> l.equals("ALL-MODULE-PATH"));
        } finally {
            // Cleanup
            new File(new File(patchFile, "META-INF/maven"), "module-info-patch.args").delete();
            new File(patchFile, "META-INF/maven").delete();
            new File(patchFile, "META-INF").delete();
            patchFile.delete();
        }
    }

    @Test
    @SuppressWarnings("ResultOfMethodCallIgnored")
    public void shouldFallbackWithoutModuleInfoPatchArgs() throws Exception {
        Classpath booter = new Classpath(asList("booter.jar", "non-modular.jar"));
        File target = new File("target").getCanonicalFile();
        File tmp = new File(target, "surefire");
        tmp.mkdirs();
        File pwd = new File(".").getCanonicalFile();

        ModularClasspathForkConfiguration config = new ModularClasspathForkConfiguration(
                booter,
                tmp,
                "",
                pwd,
                new Properties(),
                "",
                Collections.<String, String>emptyMap(),
                new String[0],
                true,
                1,
                true,
                new Platform(),
                new NullConsoleLogger(),
                mock(ForkNodeFactory.class));

        // Create a patchFile directory WITHOUT module-info-patch.args
        File patchFile = Files.createTempDirectory("surefire-test-nopatch").toFile();
        try {
            List<String> modulePath = asList("modular.jar", "target" + separatorChar + "classes");
            List<String> classPath = asList("booter.jar", "non-modular.jar", patchFile.getPath());
            Collection<String> packages = singleton("com.example.test");
            String startClassName = ForkedBooter.class.getName();

            File jigsawArgsFile = config.createArgsFile(
                    "mymod",
                    modulePath,
                    classPath,
                    packages,
                    patchFile,
                    startClassName,
                    true,
                    Collections.<String[]>emptyList());

            assertThat(jigsawArgsFile).isNotNull();
            List<String> lines = readAllLines(jigsawArgsFile.toPath(), UTF_8);

            // Should contain auto-generated --add-opens for the test package
            assertThat(lines).anyMatch(l -> l.equals("mymod/com.example.test=ALL-UNNAMED"));

            // Should contain auto-generated --add-reads
            assertThat(lines).anyMatch(l -> l.equals("mymod=ALL-UNNAMED"));

            // Should contain --patch-module
            assertThat(lines).anyMatch(l -> l.equals("--patch-module"));
        } finally {
            patchFile.delete();
        }
    }

    @Test
    @SuppressWarnings("ResultOfMethodCallIgnored")
    public void shouldNotSwallowDirectiveAfterSameLineSkippedOption() throws Exception {
        Classpath booter = new Classpath(asList("booter.jar", "non-modular.jar"));
        File target = new File("target").getCanonicalFile();
        File tmp = new File(target, "surefire");
        tmp.mkdirs();
        File pwd = new File(".").getCanonicalFile();

        ModularClasspathForkConfiguration config = new ModularClasspathForkConfiguration(
                booter,
                tmp,
                "",
                pwd,
                new Properties(),
                "",
                Collections.<String, String>emptyMap(),
                new String[0],
                true,
                1,
                true,
                new Platform(),
                new NullConsoleLogger(),
                mock(ForkNodeFactory.class));

        // maven-compiler-plugin 4.x writes option and value on the SAME line.
        // A directive directly after a skipped option must not be swallowed.
        File patchFile = Files.createTempDirectory("surefire-test-patch-order").toFile();
        try {
            File metaInf = new File(patchFile, "META-INF/maven");
            metaInf.mkdirs();
            File patchArgs = new File(metaInf, "module-info-patch.args");
            try (FileWriter fw = new FileWriter(patchArgs)) {
                fw.write("--add-modules junit,org.junit.jupiter.api\n");
                fw.write("--add-exports mymod/com.example.internal=ALL-UNNAMED\n");
                fw.write("--add-reads mymod=junit,org.junit.jupiter.api,ALL-UNNAMED\n");
            }

            List<String> modulePath = asList("modular.jar", "target" + separatorChar + "classes");
            List<String> classPath = asList("booter.jar", "non-modular.jar", patchFile.getPath());
            Collection<String> packages = singleton("com.example.test");
            String startClassName = ForkedBooter.class.getName();

            File jigsawArgsFile = config.createArgsFile(
                    "mymod",
                    modulePath,
                    classPath,
                    packages,
                    patchFile,
                    startClassName,
                    true,
                    Collections.<String[]>emptyList());

            assertThat(jigsawArgsFile).isNotNull();
            List<String> lines = readAllLines(jigsawArgsFile.toPath(), UTF_8);

            // The --add-exports following the skipped --add-modules must survive
            assertThat(lines).anyMatch(l -> l.equals("--add-exports mymod/com.example.internal=ALL-UNNAMED"));

            // The skipped options must not leak through from the file
            assertThat(lines)
                    .noneMatch(l -> l.contains("junit,org.junit.jupiter.api") && !l.contains("ALL-MODULE-PATH"));
        } finally {
            new File(new File(patchFile, "META-INF/maven"), "module-info-patch.args").delete();
            new File(patchFile, "META-INF/maven").delete();
            new File(patchFile, "META-INF").delete();
            patchFile.delete();
        }
    }
}
