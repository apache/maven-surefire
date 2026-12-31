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
package org.apache.maven.plugin.surefire.runorder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.apache.maven.plugin.surefire.log.api.ConsoleLogger;
import org.apache.maven.surefire.api.report.ReportEntry;
import org.apache.maven.surefire.api.report.SimpleReportEntry;
import org.apache.maven.surefire.api.report.Stoppable;
import org.apache.maven.surefire.api.runorder.RunEntryStatistics;
import org.apache.maven.surefire.api.runorder.RunEntryStatisticsMap;
import org.apache.maven.surefire.api.util.SureFireFileManager;
import org.apache.maven.surefire.api.util.internal.ClassMethod;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.apache.maven.surefire.api.report.RunMode.NORMAL_RUN;
import static org.apache.maven.surefire.api.util.internal.StringUtils.NL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.condition.OS.WINDOWS;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/**
 * @author Kristian Rosenvold
 */
public class RunEntryStatisticsMapTest {

    @SuppressWarnings("unchecked")
    private static <T> T getInternalState(Object target, String fieldName) {
        try {
            Class<?> clazz = target.getClass();
            while (clazz != null) {
                try {
                    Field field = clazz.getDeclaredField(fieldName);
                    field.setAccessible(true);
                    return (T) field.get(target);
                } catch (NoSuchFieldException e) {
                    clazz = clazz.getSuperclass();
                }
            }
            throw new NoSuchFieldException(fieldName);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    public void testPrioritizedClassRuntime() {
        final RunEntryStatisticsMap runEntryStatisticsMap = RunEntryStatisticsMap.fromStream(getStatisticsFile());
        final List<Class<?>> list = Arrays.asList(A.class, B.class, C.class);
        final List<Class<?>> prioritizedTestsClassRunTime =
                runEntryStatisticsMap.getPrioritizedTestsClassRunTime(list, 2);
        assertEquals(C.class, prioritizedTestsClassRunTime.get(0));
        assertEquals(B.class, prioritizedTestsClassRunTime.get(1));
        assertEquals(A.class, prioritizedTestsClassRunTime.get(2));
    }

    @Test
    public void testPrioritizedFailureFirst() {
        final RunEntryStatisticsMap runEntryStatisticsMap = RunEntryStatisticsMap.fromStream(getStatisticsFile());
        final List<Class<?>> list = Arrays.asList(A.class, B.class, NewClass.class, C.class);
        final List<Class<?>> prioritizedTestsClassRunTime =
                runEntryStatisticsMap.getPrioritizedTestsByFailureFirst(list);
        assertEquals(A.class, prioritizedTestsClassRunTime.get(0));
        assertEquals(NewClass.class, prioritizedTestsClassRunTime.get(1));
        assertEquals(C.class, prioritizedTestsClassRunTime.get(2));
        assertEquals(B.class, prioritizedTestsClassRunTime.get(3));
    }

    private InputStream getStatisticsFile() {
        String content = "0,17,org.apache.maven.plugin.surefire.runorder.RunEntryStatisticsMapTest$A,testA\n"
                + "2,42,org.apache.maven.plugin.surefire.runorder.RunEntryStatisticsMapTest$B,testB\n"
                + "1,100,org.apache.maven.plugin.surefire.runorder.RunEntryStatisticsMapTest$C,testC\n";
        return new ByteArrayInputStream(content.getBytes(UTF_8));
    }

    @Test
    @SuppressWarnings("checkstyle:magicnumber")
    public void testSerializeClass() throws Exception {
        File data = SureFireFileManager.createTempFile("surefire-unit", "test");
        RunEntryStatisticsMap newResults = new RunEntryStatisticsMap();
        ReportEntry reportEntry = new SimpleReportEntry(NORMAL_RUN, 0L, "abc", null, null, null, 42);
        newResults.add(newResults.createNextGeneration(reportEntry));
        newResults.serialize(data);

        List<String> lines = Files.readAllLines(data.toPath(), UTF_8);
        assertThat(lines).hasSize(1);
        assertThat(lines).containsSequence("1,42,abc,");
    }

    @Test
    @SuppressWarnings("checkstyle:magicnumber")
    public void testSerializeKeepsWhatIsThereAndCleansUpWhenTheMoveFails(@TempDir File dir) throws Exception {
        // a directory that isn't empty can't be replaced, so the move fails once the temp file is written
        File statsFile = new File(dir, ".surefire-stats");
        assertThat(statsFile.mkdir()).isTrue();
        File kept = new File(statsFile, "kept");
        Files.write(kept.toPath(), "old".getBytes(UTF_8));
        RunEntryStatisticsMap newResults = new RunEntryStatisticsMap();
        newResults.add(
                newResults.createNextGeneration(new SimpleReportEntry(NORMAL_RUN, 0L, "abc", null, null, null, 42)));

        assertThrows(IOException.class, () -> newResults.serialize(statsFile));

        assertThat(Files.readAllLines(kept.toPath(), UTF_8)).containsExactly("old");
        // no temp file is left next to it
        assertThat(dir.list()).containsExactly(statsFile.getName());
    }

    @Test
    @DisabledOnOs(WINDOWS)
    @SuppressWarnings("checkstyle:magicnumber")
    public void testSerializeReplacesSymlinkInsteadOfWritingThroughIt(@TempDir File dir) throws Exception {
        File statsFile = new File(dir, ".surefire-stats");
        File linkTarget = new File(dir, "elsewhere");
        Files.createSymbolicLink(statsFile.toPath(), linkTarget.toPath());
        RunEntryStatisticsMap newResults = new RunEntryStatisticsMap();
        newResults.add(
                newResults.createNextGeneration(new SimpleReportEntry(NORMAL_RUN, 0L, "abc", null, null, null, 42)));

        newResults.serialize(statsFile);

        assertThat(Files.isSymbolicLink(statsFile.toPath())).isFalse();
        assertThat(Files.readAllLines(statsFile.toPath(), UTF_8)).containsExactly("1,42,abc,");
        assertThat(linkTarget).doesNotExist();
    }

    @Test
    @SuppressWarnings("checkstyle:magicnumber")
    public void testSerializeClassFollowedByMethod() throws Exception {
        File data = SureFireFileManager.createTempFile("surefire-unit", "test");
        RunEntryStatisticsMap newResults = new RunEntryStatisticsMap();
        newResults.add(
                newResults.createNextGeneration(new SimpleReportEntry(NORMAL_RUN, 0L, "abc", null, null, null, 42)));
        newResults.add(
                newResults.createNextGeneration(new SimpleReportEntry(NORMAL_RUN, 0L, "abd", null, "test", null, 50)));
        newResults.serialize(data);

        List<String> lines = Files.readAllLines(data.toPath(), UTF_8);
        assertThat(lines).containsExactly("1,42,abc,", "1,50,abd,test");

        Map<ClassMethod, ?> readBack = getInternalState(RunEntryStatisticsMap.fromFile(data), "runEntryStatistics");
        assertThat(readBack).hasSize(2).containsKey(new ClassMethod("abd", "test"));
    }

    @Test
    @SuppressWarnings("checkstyle:magicnumber")
    public void testDeserializeClass() throws Exception {
        File data = SureFireFileManager.createTempFile("surefire-unit", "test");
        Files.write(data.toPath(), "1,42,abc".getBytes(UTF_8));
        RunEntryStatisticsMap existingEntries = RunEntryStatisticsMap.fromFile(data);
        Map<?, ?> runEntryStatistics = getInternalState(existingEntries, "runEntryStatistics");
        assertThat(runEntryStatistics).hasSize(1);
        ClassMethod cm = (ClassMethod) runEntryStatistics.keySet().iterator().next();
        assertThat(cm.getClazz()).isEqualTo("abc");
        assertThat(cm.getMethod()).isNull();
        RunEntryStatistics statistics =
                (RunEntryStatistics) runEntryStatistics.values().iterator().next();
        assertThat(statistics.getRunTime()).isEqualTo(42);
        assertThat(statistics.getSuccessfulBuilds()).isEqualTo(1);
    }

    @Test
    @SuppressWarnings("checkstyle:magicnumber")
    public void testMalformedLinesAreSkippedWithWarning(@TempDir File dir) throws Exception {
        File data = new File(dir, ".surefire-stats");
        String content = "1,42,abc,good\n"
                + "no commas\n"
                + "1,17\n"
                + "x,17,abc,notANumber\n"
                // continues the line skipped before, must not end up in the method name of another entry
                + " orphan\n"
                + "2,50,abd,alsoGood\n";
        Files.write(data.toPath(), content.getBytes(UTF_8));
        ConsoleLogger logger = mock(ConsoleLogger.class);

        Map<ClassMethod, RunEntryStatistics> entries =
                getInternalState(RunEntryStatisticsMap.fromFile(data, logger), "runEntryStatistics");

        assertThat(entries).containsOnlyKeys(new ClassMethod("abc", "good"), new ClassMethod("abd", "alsoGood"));
        RunEntryStatistics alsoGood = entries.get(new ClassMethod("abd", "alsoGood"));
        assertThat(alsoGood.getSuccessfulBuilds()).isEqualTo(2);
        assertThat(alsoGood.getRunTime()).isEqualTo(50);
        for (int line = 2; line <= 5; line++) {
            verify(logger).warning("Skipping malformed line " + line + " of the run order statistics file " + data);
        }
        verifyNoMoreInteractions(logger);
    }

    @Test
    @SuppressWarnings("checkstyle:magicnumber")
    public void testBlankLineIsSkippedWithWarning(@TempDir File dir) throws Exception {
        File data = new File(dir, ".surefire-stats");
        Files.write(data.toPath(), "1,42,abc,first\n\n1,17,abc,second\n".getBytes(UTF_8));
        ConsoleLogger logger = mock(ConsoleLogger.class);

        Map<ClassMethod, ?> entries =
                getInternalState(RunEntryStatisticsMap.fromFile(data, logger), "runEntryStatistics");

        assertThat(entries).containsOnlyKeys(new ClassMethod("abc", "first"), new ClassMethod("abc", "second"));
        verify(logger).warning("Skipping malformed line 2 of the run order statistics file " + data);
        verifyNoMoreInteractions(logger);
    }

    @Test
    @SuppressWarnings("checkstyle:magicnumber")
    public void testWarningsForMalformedLinesStopAfterTen(@TempDir File dir) throws Exception {
        File data = new File(dir, ".surefire-stats");
        StringBuilder content = new StringBuilder("1,42,abc,good\n");
        for (int i = 0; i < 13; i++) {
            content.append("malformed\n");
        }
        Files.write(data.toPath(), content.toString().getBytes(UTF_8));
        ConsoleLogger logger = mock(ConsoleLogger.class);

        Map<ClassMethod, ?> entries =
                getInternalState(RunEntryStatisticsMap.fromFile(data, logger), "runEntryStatistics");

        assertThat(entries).containsOnlyKeys(new ClassMethod("abc", "good"));
        for (int line = 2; line <= 11; line++) {
            verify(logger).warning("Skipping malformed line " + line + " of the run order statistics file " + data);
        }
        verify(logger).warning("Skipped 3 more malformed lines of the run order statistics file " + data);
        verifyNoMoreInteractions(logger);
    }

    @Test
    @SuppressWarnings("checkstyle:magicnumber")
    public void testTenMalformedLinesGetNoSummaryWarning(@TempDir File dir) throws Exception {
        File data = new File(dir, ".surefire-stats");
        StringBuilder content = new StringBuilder();
        for (int i = 0; i < 10; i++) {
            content.append("malformed\n");
        }
        Files.write(data.toPath(), content.toString().getBytes(UTF_8));
        ConsoleLogger logger = mock(ConsoleLogger.class);

        Map<ClassMethod, ?> entries =
                getInternalState(RunEntryStatisticsMap.fromFile(data, logger), "runEntryStatistics");

        assertThat(entries).isEmpty();
        for (int line = 1; line <= 10; line++) {
            verify(logger).warning("Skipping malformed line " + line + " of the run order statistics file " + data);
        }
        verifyNoMoreInteractions(logger);
    }

    @Test
    public void testMissingStatisticsFileIsEmptyWithoutWarning(@TempDir File dir) {
        File data = new File(dir, ".surefire-stats");
        ConsoleLogger logger = mock(ConsoleLogger.class);

        Map<ClassMethod, ?> entries =
                getInternalState(RunEntryStatisticsMap.fromFile(data, logger), "runEntryStatistics");

        assertThat(entries).isEmpty();
        verifyNoInteractions(logger);
    }

    @Test
    public void testStatisticsFileThatCannotBeReadIsIgnoredWithWarning(@TempDir File dir) {
        // a directory fails when it is opened on some platforms and when it is read on others
        File data = new File(dir, ".surefire-stats");
        assertThat(data.mkdir()).isTrue();
        ConsoleLogger logger = mock(ConsoleLogger.class);

        Map<ClassMethod, ?> entries =
                getInternalState(RunEntryStatisticsMap.fromFile(data, logger), "runEntryStatistics");

        assertThat(entries).isEmpty();
        verify(logger).warning(startsWith("Could not read the run order statistics file " + data + ": "));
        verifyNoMoreInteractions(logger);
    }

    @Test
    @SuppressWarnings("checkstyle:magicnumber")
    public void testValidFileRoundTripsWithoutWarnings(@TempDir File dir) throws Exception {
        File data = new File(dir, ".surefire-stats");
        RunEntryStatisticsMap written = new RunEntryStatisticsMap();
        written.add(written.createNextGeneration(
                new SimpleReportEntry(NORMAL_RUN, 0L, "abc", null, "line1\nline2", null, 42)));
        written.add(written.createNextGenerationFailure(
                new SimpleReportEntry(NORMAL_RUN, 0L, "abd", null, "test", null, 17)));
        written.serialize(data);
        ConsoleLogger logger = mock(ConsoleLogger.class);

        Map<ClassMethod, RunEntryStatistics> readBack =
                getInternalState(RunEntryStatisticsMap.fromFile(data, logger), "runEntryStatistics");

        assertThat(readBack)
                .containsOnlyKeys(new ClassMethod("abc", "line1" + NL + "line2"), new ClassMethod("abd", "test"));
        RunEntryStatistics multiLine = readBack.get(new ClassMethod("abc", "line1" + NL + "line2"));
        assertThat(multiLine.getSuccessfulBuilds()).isEqualTo(1);
        assertThat(multiLine.getRunTime()).isEqualTo(42);
        RunEntryStatistics failed = readBack.get(new ClassMethod("abd", "test"));
        assertThat(failed.getSuccessfulBuilds()).isEqualTo(0);
        assertThat(failed.getRunTime()).isEqualTo(17);
        verifyNoInteractions(logger);
    }

    @Test
    @SuppressWarnings("checkstyle:magicnumber")
    public void testSerialize() throws Exception {
        File data = SureFireFileManager.createTempFile("surefire-unit", "test");
        RunEntryStatisticsMap existingEntries = RunEntryStatisticsMap.fromFile(data);
        RunEntryStatisticsMap newResults = new RunEntryStatisticsMap();

        ReportEntry reportEntry1 = new SimpleReportEntry(NORMAL_RUN, 0L, "abc", null, "method1", null, 42);
        ReportEntry reportEntry2 = new SimpleReportEntry(NORMAL_RUN, 0L, "abc", null, "willFail", null, 17);
        ReportEntry reportEntry3 = new SimpleReportEntry(NORMAL_RUN, 0L, "abc", null, "method3", null, 100);

        newResults.add(existingEntries.createNextGeneration(reportEntry1));
        newResults.add(existingEntries.createNextGeneration(reportEntry2));
        newResults.add(existingEntries.createNextGeneration(reportEntry3));

        newResults.serialize(data);
        List<String> lines = Files.readAllLines(data.toPath(), UTF_8);
        assertThat(lines).hasSize(3);
        assertThat(lines).containsSequence("1,17,abc,willFail", "1,42,abc,method1", "1,100,abc,method3");

        RunEntryStatisticsMap nextRun = RunEntryStatisticsMap.fromFile(data);
        newResults = new RunEntryStatisticsMap();

        ReportEntry newRunReportEntry1 = new SimpleReportEntry(NORMAL_RUN, 0L, "abc", null, "method1", null, 52);
        ReportEntry newRunReportEntry2 = new SimpleReportEntry(NORMAL_RUN, 0L, "abc", null, "willFail", null, 27);
        ReportEntry newRunReportEntry3 = new SimpleReportEntry(NORMAL_RUN, 0L, "abc", null, "method3", null, 110);

        newResults.add(nextRun.createNextGeneration(newRunReportEntry1));
        newResults.add(nextRun.createNextGenerationFailure(newRunReportEntry2));
        newResults.add(nextRun.createNextGeneration(newRunReportEntry3));

        newResults.serialize(data);
        lines = Files.readAllLines(data.toPath(), UTF_8);
        assertThat(lines).hasSize(3);
        assertThat(lines).containsSequence("0,27,abc,willFail", "2,52,abc,method1", "2,110,abc,method3");
    }

    @Test
    @SuppressWarnings("checkstyle:magicnumber")
    public void testMultiLineTestMethodName() throws IOException {
        File data = SureFireFileManager.createTempFile("surefire-unit", "test");
        RunEntryStatisticsMap reportEntries = RunEntryStatisticsMap.fromFile(data);
        ReportEntry reportEntry =
                new SimpleReportEntry(NORMAL_RUN, 0L, "abc", null, "line1\nline2" + NL + " line3", null, 42);
        reportEntries.add(reportEntries.createNextGeneration(reportEntry));

        reportEntries.serialize(data);
        List<String> lines = Files.readAllLines(data.toPath(), UTF_8);
        assertThat(lines).hasSize(3);
        assertThat(lines).containsSequence("1,42,abc,line1", " line2", "  line3");

        RunEntryStatisticsMap nextRun = RunEntryStatisticsMap.fromFile(data);
        assertThat(data.delete()).isTrue();
        nextRun.serialize(data);

        lines = Files.readAllLines(data.toPath(), UTF_8);
        assertThat(lines).hasSize(3);
        assertThat(lines).containsSequence("1,42,abc,line1", " line2", "  line3");
    }

    @Test
    @SuppressWarnings("checkstyle:magicnumber")
    public void testCombinedMethodNames() throws IOException {
        File data = SureFireFileManager.createTempFile("surefire-unit", "test");
        RunEntryStatisticsMap reportEntries = RunEntryStatisticsMap.fromFile(data);
        reportEntries.add(reportEntries.createNextGeneration(
                new SimpleReportEntry(NORMAL_RUN, 0L, "abc", null, "line1\nline2", null, 42)));
        reportEntries.add(reportEntries.createNextGeneration(
                new SimpleReportEntry(NORMAL_RUN, 0L, "abc", null, "test", null, 10)));

        reportEntries.serialize(data);
        List<String> lines = Files.readAllLines(data.toPath(), UTF_8);
        assertThat(lines).hasSize(3);
        assertThat(lines).containsSequence("1,10,abc,test", "1,42,abc,line1", " line2");

        RunEntryStatisticsMap nextRun = RunEntryStatisticsMap.fromFile(data);
        assertThat(data.delete()).isTrue();
        nextRun.serialize(data);
        lines = Files.readAllLines(data.toPath(), UTF_8);
        assertThat(lines).hasSize(3);
        assertThat(lines).containsSequence("1,10,abc,test", "1,42,abc,line1", " line2");
    }

    @Test
    public void stoppedClassKeepsTheHistoryOfItsTests(@TempDir File dir) throws IOException {
        File data = new File(dir, "stats");
        Files.write(
                data.toPath(), Arrays.asList("0,21,pkg.FooTest,a", "5,18,pkg.FooTest,b", "7,3,pkg.BarTest,a"), UTF_8);
        StatisticsReporter reporter = new StatisticsReporter(data);

        // "a" ran before the limit was reached
        reporter.testSucceeded(new SimpleReportEntry(NORMAL_RUN, 1L, "pkg.FooTest", null, "a", null, 9));
        reporter.testSkipped(SimpleReportEntry.ignored(
                NORMAL_RUN, 1L, "pkg.FooTest", null, "pkg.FooTest", null, Stoppable.SKIP_MESSAGE));
        reporter.testSkipped(new SimpleReportEntry(NORMAL_RUN, 2L, "pkg.BarTest", null, "a", null));
        reporter.testSetCompleted();
        reporter.runCompleted();

        assertThat(Files.readAllLines(data.toPath(), UTF_8))
                .containsExactlyInAnyOrder("1,9,pkg.FooTest,a", "5,18,pkg.FooTest,b", "8,0,pkg.BarTest,a");
    }

    class A {}

    class B {}

    class C {}

    class NewClass {}
}
