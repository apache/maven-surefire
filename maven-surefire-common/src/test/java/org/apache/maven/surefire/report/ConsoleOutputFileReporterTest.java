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
package org.apache.maven.surefire.report;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.apache.maven.plugin.surefire.report.ConsoleOutputFileReporter;
import org.apache.maven.surefire.api.report.SimpleReportEntry;
import org.apache.maven.surefire.api.report.TestOutputReportEntry;
import org.apache.maven.surefire.api.report.TestSetReportEntry;
import org.apache.maven.surefire.shared.io.FileUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.apache.maven.surefire.api.report.RunMode.NORMAL_RUN;
import static org.apache.maven.surefire.api.report.TestOutputReportEntry.stdOut;
import static org.apache.maven.surefire.api.report.TestOutputReportEntry.stdOutln;
import static org.apache.maven.surefire.api.util.internal.StringUtils.NL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 *
 */
public class ConsoleOutputFileReporterTest {
    /*
     * Test method for 'org.codehaus.surefire.report.ConsoleOutputFileReporter.testSetCompleted(ReportEntry report)'
     */
    @Test
    public void testFileNameWithoutSuffix() throws IOException {
        File reportDir = new File(new File(System.getProperty("user.dir"), "target"), "tmp1");
        if (Files.exists(reportDir.toPath())) {
            FileUtils.deleteDirectory(reportDir);
        }
        Files.createDirectories(reportDir.toPath());
        TestSetReportEntry reportEntry = new SimpleReportEntry(
                NORMAL_RUN, 1L, getClass().getName(), null, getClass().getName(), null);
        ConsoleOutputFileReporter reporter = new ConsoleOutputFileReporter(reportDir, null, false, null, "UTF-8");
        reporter.testSetStarting(reportEntry);
        reporter.writeTestOutput((TestOutputReportEntry) stdOut("some "));
        reporter.testSetCompleted(reportEntry);
        reporter.close();

        File expectedReportFile = new File(reportDir, getClass().getName() + "-output.txt");

        assertTrue(
                expectedReportFile.exists(),
                "Report file (" + expectedReportFile.getAbsolutePath() + ") doesn't exist");

        assertThat(FileUtils.readFileToString(expectedReportFile, US_ASCII.name()))
                .contains("some ");

        //noinspection ResultOfMethodCallIgnored
        expectedReportFile.delete();
    }

    /*
     * Test method for 'org.codehaus.surefire.report.ConsoleOutputFileReporter.testSetCompleted(ReportEntry report)'
     */
    @Test
    public void testFileNameWithSuffix() throws IOException {
        File reportDir = new File(new File(System.getProperty("user.dir"), "target"), "tmp2");
        if (Files.exists(reportDir.toPath())) {
            FileUtils.deleteDirectory(reportDir);
        }
        Files.createDirectories(reportDir.toPath());
        String suffixText = "sampleSuffixText";
        TestSetReportEntry reportEntry = new SimpleReportEntry(
                NORMAL_RUN, 1L, getClass().getName(), null, getClass().getName(), null);
        ConsoleOutputFileReporter reporter = new ConsoleOutputFileReporter(reportDir, suffixText, false, null, "UTF-8");
        reporter.testSetStarting(reportEntry);
        reporter.writeTestOutput(stdOutln(null));
        reporter.writeTestOutput(stdOutln("some "));
        reporter.testSetCompleted(reportEntry);
        reporter.close();

        File expectedReportFile = new File(reportDir, getClass().getName() + "-" + suffixText + "-output.txt");

        assertTrue(
                expectedReportFile.exists(),
                "Report file (" + expectedReportFile.getAbsolutePath() + ") doesn't exist");

        assertThat(FileUtils.readFileToString(expectedReportFile, US_ASCII.name()))
                .contains("some ");

        assertThat(expectedReportFile).hasSize(9 + 2 * System.lineSeparator().length());

        //noinspection ResultOfMethodCallIgnored
        expectedReportFile.delete();
    }

    @Test
    public void testPhrasedFileNameFallsBackToTheClassName(@TempDir File reportDir) throws IOException {
        TestSetReportEntry plain = new SimpleReportEntry(NORMAL_RUN, 1L, "pkg.PlainTest", null, null, null);
        TestSetReportEntry phrased = new SimpleReportEntry(NORMAL_RUN, 2L, "pkg.PhrasedTest", "a phrase", null, null);
        ConsoleOutputFileReporter reporter = new ConsoleOutputFileReporter(reportDir, null, true, null, "UTF-8");

        reporter.testSetStarting(plain);
        reporter.writeTestOutput((TestOutputReportEntry) stdOut("from plain"));
        reporter.testSetCompleted(plain);
        reporter.testSetStarting(phrased);
        reporter.writeTestOutput((TestOutputReportEntry) stdOut("from phrased"));
        reporter.testSetCompleted(phrased);
        reporter.close();

        assertThat(new File(reportDir, "pkg.PlainTest-output.txt")).hasContent("from plain");
        assertThat(new File(reportDir, "a phrase-output.txt")).hasContent("from phrased");
    }

    @Test
    public void testNullReportFile() throws IOException {
        File reportDir = new File(new File(System.getProperty("user.dir"), "target"), "tmp3");
        if (Files.exists(reportDir.toPath())) {
            FileUtils.deleteDirectory(reportDir);
        }
        Files.createDirectories(reportDir.toPath());
        ConsoleOutputFileReporter reporter = new ConsoleOutputFileReporter(reportDir, null, false, null, "UTF-8");
        reporter.writeTestOutput((TestOutputReportEntry) stdOut("some text"));
        reporter.testSetCompleted(new SimpleReportEntry(
                NORMAL_RUN, 1L, getClass().getName(), null, getClass().getName(), null));
        reporter.close();

        File expectedReportFile = new File(reportDir, "null-output.txt");

        assertTrue(
                expectedReportFile.exists(),
                "Report file (" + expectedReportFile.getAbsolutePath() + ") doesn't exist");

        assertThat(FileUtils.readFileToString(expectedReportFile, US_ASCII.name()))
                .contains("some ");

        //noinspection ResultOfMethodCallIgnored
        expectedReportFile.delete();
    }

    @Test
    public void testOutputWithoutStackTraceUsesCurrentReportFile() throws IOException {
        File reportDir = new File(new File(System.getProperty("user.dir"), "target"), "tmp3-without-stack");
        if (Files.exists(reportDir.toPath())) {
            FileUtils.deleteDirectory(reportDir);
        }
        Files.createDirectories(reportDir.toPath());
        TestSetReportEntry reportEntry = new SimpleReportEntry(
                NORMAL_RUN, 1L, getClass().getName(), null, getClass().getName(), null);
        ConsoleOutputFileReporter reporter = new ConsoleOutputFileReporter(reportDir, null, false, null, "UTF-8");
        reporter.testSetStarting(reportEntry);
        reporter.writeTestOutput(new TestOutputReportEntry("some text", true, false, NORMAL_RUN, 1L, null));
        reporter.close();

        File expectedReportFile = new File(reportDir, getClass().getName() + "-output.txt");
        File nullReportFile = new File(reportDir, "null-output.txt");

        assertThat(expectedReportFile).exists();
        assertThat(FileUtils.readFileToString(expectedReportFile, US_ASCII.name()))
                .contains("some text");
        assertThat(nullReportFile).doesNotExist();

        //noinspection ResultOfMethodCallIgnored
        expectedReportFile.delete();
    }

    @Test
    public void testConcurrentAccessReportFile() throws Exception {
        File reportDir = new File(new File(System.getProperty("user.dir"), "target"), "tmp4");
        if (Files.exists(reportDir.toPath())) {
            FileUtils.deleteDirectory(reportDir);
        }
        final ConsoleOutputFileReporter reporter = new ConsoleOutputFileReporter(reportDir, null, false, null, "UTF-8");
        reporter.testSetStarting(new SimpleReportEntry(
                NORMAL_RUN, 1L, getClass().getName(), null, getClass().getName(), null));
        ExecutorService scheduler = Executors.newFixedThreadPool(10);
        List<Callable<Void>> jobs = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            jobs.add(() -> {
                reporter.writeTestOutput((TestOutputReportEntry) stdOut("some text\n"));
                return null;
            });
        }
        scheduler.invokeAll(jobs);
        scheduler.shutdown();
        reporter.close();

        File expectedReportFile =
                new File(reportDir, "org.apache.maven.surefire.report.ConsoleOutputFileReporterTest-output.txt");

        assertTrue(
                expectedReportFile.exists(),
                "Report file (" + expectedReportFile.getAbsolutePath() + ") doesn't exist");

        assertThat(FileUtils.readFileToString(expectedReportFile, US_ASCII.name()))
                .contains("some text");

        StringBuilder expectedText = new StringBuilder();
        for (int i = 0; i < 10; i++) {
            expectedText.append("some text\n");
        }

        assertThat(FileUtils.readFileToString(expectedReportFile, US_ASCII.name()))
                .isEqualTo(expectedText.toString());

        //noinspection ResultOfMethodCallIgnored
        expectedReportFile.delete();
    }

    @Test
    public void testFileIsWrittenWhenTestSetCompletes(@TempDir File reportDir) throws IOException {
        TestSetReportEntry reportEntry = new SimpleReportEntry(
                NORMAL_RUN, 1L, getClass().getName(), null, getClass().getName(), null);
        File reportFile = new File(reportDir, getClass().getName() + "-output.txt");
        ConsoleOutputFileReporter reporter = new ConsoleOutputFileReporter(reportDir, null, false, null, "UTF-8");
        try {
            reporter.testSetStarting(reportEntry);
            reporter.writeTestOutput(new TestOutputReportEntry("some text", true, true, NORMAL_RUN, 1L, null));
            reporter.testSetCompleted(reportEntry);

            // on disk before close()
            assertThat(FileUtils.readFileToString(reportFile, US_ASCII.name())).isEqualTo("some text" + NL);

            // late output is added to the file, not wiping it
            reporter.writeTestOutput(new TestOutputReportEntry("late text", true, true, NORMAL_RUN, 1L, null));
        } finally {
            reporter.close();
        }

        assertThat(FileUtils.readFileToString(reportFile, US_ASCII.name()))
                .isEqualTo("some text" + NL + "late text" + NL);
    }

    @Test
    public void testRerunOfSameClassStartsNewFile(@TempDir File reportDir) throws IOException {
        TestSetReportEntry reportEntry = new SimpleReportEntry(
                NORMAL_RUN, 1L, getClass().getName(), null, getClass().getName(), null);
        ConsoleOutputFileReporter reporter = new ConsoleOutputFileReporter(reportDir, null, false, null, "UTF-8");
        try {
            reporter.testSetStarting(reportEntry);
            reporter.writeTestOutput(new TestOutputReportEntry("first run", true, true, NORMAL_RUN, 1L, null));
            reporter.testSetCompleted(reportEntry);
            reporter.testSetStarting(reportEntry);
            reporter.writeTestOutput(new TestOutputReportEntry("second run", true, true, NORMAL_RUN, 1L, null));
            reporter.testSetCompleted(reportEntry);
        } finally {
            reporter.close();
        }

        File reportFile = new File(reportDir, getClass().getName() + "-output.txt");
        assertThat(FileUtils.readFileToString(reportFile, US_ASCII.name())).isEqualTo("second run" + NL);
    }

    @Test
    public void testLateOutputOfFinishedClassGoesToItsOwnFile(@TempDir File reportDir) throws IOException {
        TestSetReportEntry a = new SimpleReportEntry(NORMAL_RUN, 1L, "pkg.ATest", null, "pkg.ATest", null);
        TestSetReportEntry b = new SimpleReportEntry(NORMAL_RUN, 2L, "pkg.BTest", null, "pkg.BTest", null);
        ConsoleOutputFileReporter reporter = new ConsoleOutputFileReporter(reportDir, null, false, null, "UTF-8");
        try {
            reporter.testSetStarting(a);
            reporter.writeTestOutput(new TestOutputReportEntry("A main", true, true, NORMAL_RUN, 1L, "pkg.ATest#test"));
            reporter.testSetCompleted(a);
            reporter.testSetStarting(b);
            reporter.writeTestOutput(new TestOutputReportEntry("B main", true, true, NORMAL_RUN, 2L, "pkg.BTest#test"));
            // a thread started by ATest still prints while BTest runs
            reporter.writeTestOutput(new TestOutputReportEntry(
                    "A background", true, true, NORMAL_RUN, 2L, "pkg.ATest#lambda$test$0;java.lang.Thread#run"));
            reporter.testSetCompleted(b);
        } finally {
            reporter.close();
        }

        assertThat(FileUtils.readFileToString(new File(reportDir, "pkg.ATest-output.txt"), US_ASCII.name()))
                .isEqualTo("A main" + NL + "A background" + NL);
        assertThat(FileUtils.readFileToString(new File(reportDir, "pkg.BTest-output.txt"), US_ASCII.name()))
                .isEqualTo("B main" + NL);
    }

    @Test
    public void testLateOutputOfTwoFinishedClassesKeepsBothFilesOpen(@TempDir File reportDir) throws IOException {
        TestSetReportEntry a = new SimpleReportEntry(NORMAL_RUN, 1L, "pkg.ATest", null, "pkg.ATest", null);
        TestSetReportEntry b = new SimpleReportEntry(NORMAL_RUN, 2L, "pkg.BTest", null, "pkg.BTest", null);
        TestSetReportEntry c = new SimpleReportEntry(NORMAL_RUN, 3L, "pkg.CTest", null, "pkg.CTest", null);
        File aFile = new File(reportDir, "pkg.ATest-output.txt");
        File bFile = new File(reportDir, "pkg.BTest-output.txt");
        ConsoleOutputFileReporter reporter = new ConsoleOutputFileReporter(reportDir, null, false, null, "UTF-8");
        try {
            reporter.testSetStarting(a);
            reporter.writeTestOutput(new TestOutputReportEntry("A main", true, true, NORMAL_RUN, 1L, "pkg.ATest#test"));
            reporter.testSetCompleted(a);
            reporter.testSetStarting(b);
            reporter.writeTestOutput(new TestOutputReportEntry("B main", true, true, NORMAL_RUN, 2L, "pkg.BTest#test"));
            reporter.testSetCompleted(b);
            // both classes are done, but threads they started still print, taking turns
            reporter.writeTestOutput(
                    new TestOutputReportEntry("A late 1", true, true, NORMAL_RUN, 1L, "pkg.ATest#lambda$test$0"));
            reporter.writeTestOutput(
                    new TestOutputReportEntry("B late 1", true, true, NORMAL_RUN, 2L, "pkg.BTest#lambda$test$0"));
            reporter.writeTestOutput(
                    new TestOutputReportEntry("A late 2", true, true, NORMAL_RUN, 1L, "pkg.ATest#lambda$test$0"));

            // B's line must not close A's file and reopen it, so A's late lines are still buffered
            assertThat(FileUtils.readFileToString(aFile, US_ASCII.name())).isEqualTo("A main" + NL);
            assertThat(FileUtils.readFileToString(bFile, US_ASCII.name())).isEqualTo("B main" + NL);

            // the next class writes them out
            reporter.testSetStarting(c);
            assertThat(FileUtils.readFileToString(aFile, US_ASCII.name()))
                    .isEqualTo("A main" + NL + "A late 1" + NL + "A late 2" + NL);
            assertThat(FileUtils.readFileToString(bFile, US_ASCII.name())).isEqualTo("B main" + NL + "B late 1" + NL);
            reporter.testSetCompleted(c);
        } finally {
            reporter.close();
        }
    }

    @Test
    public void testAtMost64LateFilesStayOpen(@TempDir File reportDir) throws IOException {
        int max = 64;
        ConsoleOutputFileReporter reporter = new ConsoleOutputFileReporter(reportDir, null, false, null, "UTF-8");
        try {
            for (int i = 0; i <= max; i++) {
                String className = "pkg.C" + i + "Test";
                TestSetReportEntry entry = new SimpleReportEntry(NORMAL_RUN, 1L, className, null, className, null);
                reporter.testSetStarting(entry);
                reporter.testSetCompleted(entry);
            }
            // all the classes are done, and a thread of each one prints a line
            for (int i = 0; i < max; i++) {
                reporter.writeTestOutput(new TestOutputReportEntry(
                        "late " + i, true, true, NORMAL_RUN, 1L, "pkg.C" + i + "Test#lambda$test$0"));
            }
            // these late files stay open, so nothing is on disk yet
            for (int i = 0; i < max; i++) {
                assertThat(new File(reportDir, "pkg.C" + i + "Test-output.txt")).isEmpty();
            }

            // one more closes the oldest one
            reporter.writeTestOutput(new TestOutputReportEntry(
                    "late " + max, true, true, NORMAL_RUN, 1L, "pkg.C" + max + "Test#lambda$test$0"));
            assertThat(FileUtils.readFileToString(new File(reportDir, "pkg.C0Test-output.txt"), US_ASCII.name()))
                    .isEqualTo("late 0" + NL);
            for (int i = 1; i <= max; i++) {
                assertThat(new File(reportDir, "pkg.C" + i + "Test-output.txt")).isEmpty();
            }
        } finally {
            reporter.close();
        }

        for (int i = 0; i <= max; i++) {
            assertThat(FileUtils.readFileToString(
                            new File(reportDir, "pkg.C" + i + "Test-output.txt"), US_ASCII.name()))
                    .isEqualTo("late " + i + NL);
        }
    }

    @Test
    public void testLateOutputIsFlushedWhenTheNextClassCompletes(@TempDir File reportDir) throws IOException {
        TestSetReportEntry a = new SimpleReportEntry(NORMAL_RUN, 1L, "pkg.ATest", null, "pkg.ATest", null);
        TestSetReportEntry b = new SimpleReportEntry(NORMAL_RUN, 2L, "pkg.BTest", null, "pkg.BTest", null);
        File aFile = new File(reportDir, "pkg.ATest-output.txt");
        ConsoleOutputFileReporter reporter = new ConsoleOutputFileReporter(reportDir, null, false, null, "UTF-8");
        try {
            reporter.testSetStarting(a);
            reporter.writeTestOutput(new TestOutputReportEntry("A main", true, true, NORMAL_RUN, 1L, "pkg.ATest#test"));
            reporter.testSetCompleted(a);
            reporter.testSetStarting(b);
            reporter.writeTestOutput(
                    new TestOutputReportEntry("A late", true, true, NORMAL_RUN, 2L, "pkg.ATest#lambda$test$0"));
            reporter.testSetCompleted(b);

            assertThat(FileUtils.readFileToString(aFile, US_ASCII.name())).isEqualTo("A main" + NL + "A late" + NL);

            // more late output still goes to the end of the file
            reporter.writeTestOutput(
                    new TestOutputReportEntry("A later", true, true, NORMAL_RUN, 2L, "pkg.ATest#lambda$test$0"));
        } finally {
            reporter.close();
        }

        assertThat(FileUtils.readFileToString(aFile, US_ASCII.name()))
                .isEqualTo("A main" + NL + "A late" + NL + "A later" + NL);
    }

    @Test
    public void testRerunAfterLateOutputStartsNewFile(@TempDir File reportDir) throws IOException {
        TestSetReportEntry a = new SimpleReportEntry(NORMAL_RUN, 1L, "pkg.ATest", null, "pkg.ATest", null);
        ConsoleOutputFileReporter reporter = new ConsoleOutputFileReporter(reportDir, null, false, null, "UTF-8");
        try {
            reporter.testSetStarting(a);
            reporter.writeTestOutput(
                    new TestOutputReportEntry("A first", true, true, NORMAL_RUN, 1L, "pkg.ATest#test"));
            reporter.testSetCompleted(a);
            reporter.writeTestOutput(
                    new TestOutputReportEntry("A late", true, true, NORMAL_RUN, 1L, "pkg.ATest#lambda$test$0"));
            // A is rerun while its late output is still buffered
            reporter.testSetStarting(a);
            reporter.writeTestOutput(
                    new TestOutputReportEntry("A rerun", true, true, NORMAL_RUN, 1L, "pkg.ATest#test"));
            reporter.testSetCompleted(a);
        } finally {
            reporter.close();
        }

        assertThat(FileUtils.readFileToString(new File(reportDir, "pkg.ATest-output.txt"), US_ASCII.name()))
                .isEqualTo("A rerun" + NL);
    }

    @Test
    public void testNothingIsWrittenAfterClose(@TempDir File reportDir) throws IOException {
        TestSetReportEntry a = new SimpleReportEntry(NORMAL_RUN, 1L, "pkg.ATest", null, "pkg.ATest", null);
        ConsoleOutputFileReporter reporter = new ConsoleOutputFileReporter(reportDir, null, false, null, "UTF-8");
        try {
            reporter.testSetStarting(a);
            reporter.writeTestOutput(new TestOutputReportEntry("A main", true, true, NORMAL_RUN, 1L, "pkg.ATest#test"));
            reporter.testSetCompleted(a);
            reporter.close();
            // a thread left running by ATest still prints after the run is over
            reporter.writeTestOutput(
                    new TestOutputReportEntry("A after close", true, true, NORMAL_RUN, 1L, "pkg.ATest#lambda$test$0"));
            // and a late event of a fork starts ATest again
            reporter.testSetStarting(a);
            reporter.testSetCompleted(a);
        } finally {
            // writes out anything a late line opened again after the first close()
            reporter.close();
        }

        assertThat(FileUtils.readFileToString(new File(reportDir, "pkg.ATest-output.txt"), US_ASCII.name()))
                .isEqualTo("A main" + NL);
    }

    @Test
    public void testFileThatFailedToOpenIsNotWipedLater(@TempDir File reportDir) throws IOException {
        TestSetReportEntry a = new SimpleReportEntry(NORMAL_RUN, 1L, "pkg.ATest", null, "pkg.ATest", null);
        TestSetReportEntry b = new SimpleReportEntry(NORMAL_RUN, 2L, "pkg.BTest", null, "pkg.BTest", null);
        File aFile = new File(reportDir, "pkg.ATest-output.txt");
        ConsoleOutputFileReporter reporter = new ConsoleOutputFileReporter(reportDir, null, false, null, "UTF-8");
        try {
            // a directory in its place, so the file can't be opened when ATest starts
            assertTrue(aFile.mkdir());
            assertThrows(RuntimeException.class, () -> reporter.testSetStarting(a));
            assertTrue(aFile.delete());

            reporter.writeTestOutput(new TestOutputReportEntry("A main", true, true, NORMAL_RUN, 1L, null));
            reporter.testSetCompleted(a);
            reporter.writeTestOutput(
                    new TestOutputReportEntry("A late", true, true, NORMAL_RUN, 1L, "pkg.ATest#lambda$test$0"));
            reporter.testSetStarting(b);
            reporter.writeTestOutput(new TestOutputReportEntry("B main", true, true, NORMAL_RUN, 2L, "pkg.BTest#test"));
            reporter.writeTestOutput(
                    new TestOutputReportEntry("A later", true, true, NORMAL_RUN, 2L, "pkg.ATest#lambda$test$0"));
            reporter.testSetCompleted(b);
        } finally {
            reporter.close();
        }

        assertThat(FileUtils.readFileToString(aFile, US_ASCII.name()))
                .isEqualTo("A main" + NL + "A late" + NL + "A later" + NL);
        assertThat(FileUtils.readFileToString(new File(reportDir, "pkg.BTest-output.txt"), US_ASCII.name()))
                .isEqualTo("B main" + NL);
    }

    @Test
    public void testOutputIsKeptWhenTheThreadIsInterrupted(@TempDir File reportDir) throws IOException {
        // with forkCount=0 the test thread closes the file, and an @AfterAll can leave it interrupted
        TestSetReportEntry a = new SimpleReportEntry(NORMAL_RUN, 1L, "pkg.ATest", null, "pkg.ATest", null);
        ConsoleOutputFileReporter reporter = new ConsoleOutputFileReporter(reportDir, null, false, null, "UTF-8");
        try {
            reporter.testSetStarting(a);
            reporter.writeTestOutput(new TestOutputReportEntry("A main", true, true, NORMAL_RUN, 1L, "pkg.ATest#test"));
            Thread.currentThread().interrupt();
            reporter.testSetCompleted(a);
        } finally {
            Thread.interrupted();
            reporter.close();
        }

        assertThat(FileUtils.readFileToString(new File(reportDir, "pkg.ATest-output.txt"), US_ASCII.name()))
                .isEqualTo("A main" + NL);
    }

    @Test
    public void testFileThatFailsToOpenAgainDoesNotFailThePrint(@TempDir File reportDir) throws IOException {
        TestSetReportEntry a = new SimpleReportEntry(NORMAL_RUN, 1L, "pkg.ATest", null, "pkg.ATest", null);
        TestSetReportEntry b = new SimpleReportEntry(NORMAL_RUN, 2L, "pkg.BTest", null, "pkg.BTest", null);
        File aFile = new File(reportDir, "pkg.ATest-output.txt");
        ConsoleOutputFileReporter reporter = new ConsoleOutputFileReporter(reportDir, null, false, null, "UTF-8");
        try {
            reporter.testSetStarting(a);
            reporter.testSetCompleted(a);
            reporter.testSetStarting(b);
            // ATest's file can't be opened again, say locked by a virus scanner
            assertTrue(aFile.delete());
            assertTrue(aFile.mkdir());

            // with forkCount=0 this runs inside the System.out.println of a test
            reporter.writeTestOutput(
                    new TestOutputReportEntry("A late", true, true, NORMAL_RUN, 2L, "pkg.ATest#lambda$test$0"));
            reporter.writeTestOutput(new TestOutputReportEntry("B main", true, true, NORMAL_RUN, 2L, "pkg.BTest#test"));
            reporter.testSetCompleted(b);
        } finally {
            reporter.close();
        }

        assertThat(FileUtils.readFileToString(new File(reportDir, "pkg.BTest-output.txt"), US_ASCII.name()))
                .isEqualTo("B main" + NL);
    }
}
