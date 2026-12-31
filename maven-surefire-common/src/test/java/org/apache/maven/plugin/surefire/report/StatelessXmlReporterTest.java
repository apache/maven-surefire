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
package org.apache.maven.plugin.surefire.report;

import javax.xml.parsers.DocumentBuilderFactory;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.io.Reader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.maven.plugin.surefire.booterclient.output.DeserializedStacktraceWriter;
import org.apache.maven.surefire.api.report.ReportEntry;
import org.apache.maven.surefire.api.report.SafeThrowable;
import org.apache.maven.surefire.api.report.SimpleReportEntry;
import org.apache.maven.surefire.api.report.StackTraceWriter;
import org.apache.maven.surefire.shared.io.IOUtils;
import org.apache.maven.surefire.shared.xml.Xpp3Dom;
import org.apache.maven.surefire.shared.xml.Xpp3DomBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.Files.readAllLines;
import static java.util.Collections.emptyMap;
import static java.util.Collections.singletonMap;
import static org.apache.maven.plugin.surefire.report.ReportEntryType.ERROR;
import static org.apache.maven.plugin.surefire.report.ReportEntryType.SKIPPED;
import static org.apache.maven.plugin.surefire.report.ReportEntryType.SUCCESS;
import static org.apache.maven.surefire.api.report.RunMode.NORMAL_RUN;
import static org.apache.maven.surefire.api.report.RunMode.RERUN_TEST_AFTER_FAILURE;
import static org.apache.maven.surefire.api.util.internal.ObjectUtils.systemProps;
import static org.apache.maven.surefire.api.util.internal.StringUtils.NL;
import static org.apache.maven.surefire.shared.lang3.StringUtils.isBlank;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 *
 */
@SuppressWarnings({"ResultOfMethodCallIgnored", "checkstyle:magicnumber"})
public class StatelessXmlReporterTest {
    private static final String XSD =
            "https://maven.apache.org/surefire/maven-surefire-plugin/xsd/surefire-test-report.xsd";
    private static final String TEST_ONE = "aTestMethod";
    private static final String TEST_TWO = "bTestMethod";
    private static final String TEST_THREE = "cTestMethod";
    private static final String OUTER_CLASS = "pkg.OuterTest";
    private static final String NESTED_CLASS = OUTER_CLASS + "$Inner";
    private static final AtomicInteger DIRECTORY_PREFIX = new AtomicInteger();

    private TestSetStats stats;
    private TestSetStats rerunStats;
    private File expectedReportFile;
    private File reportDir;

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

    private static void setInternalState(Object target, String fieldName, Object value) {
        try {
            Class<?> clazz = target.getClass();
            while (clazz != null) {
                try {
                    Field field = clazz.getDeclaredField(fieldName);
                    field.setAccessible(true);
                    field.set(target, value);
                    return;
                } catch (NoSuchFieldException e) {
                    clazz = clazz.getSuperclass();
                }
            }
            throw new NoSuchFieldException(fieldName);
        } catch (NoSuchFieldException | IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T invokeMethod(Object target, String methodName, Object... args) throws Exception {
        Class<?> clazz = target.getClass();
        while (clazz != null) {
            for (Method method : clazz.getDeclaredMethods()) {
                if (method.getName().equals(methodName) && method.getParameterCount() == args.length) {
                    method.setAccessible(true);
                    return (T) method.invoke(target, args);
                }
            }
            clazz = clazz.getSuperclass();
        }
        throw new NoSuchMethodException(methodName);
    }

    @BeforeEach
    protected void setUp() throws Exception {
        stats = new TestSetStats(false, true);
        rerunStats = new TestSetStats(false, true);

        File basedir = new File(".");
        File target = new File(basedir.getCanonicalFile(), "target");
        target.mkdir();
        String reportRelDir = getClass().getSimpleName() + "-" + DIRECTORY_PREFIX.incrementAndGet();
        reportDir = new File(target, reportRelDir);
        reportDir.mkdir();
    }

    @AfterEach
    protected void tearDown() {
        if (expectedReportFile != null) {
            expectedReportFile.delete();
        }
    }

    @Test
    public void testFileNameWithoutSuffix() {
        StatelessXmlReporter reporter = new StatelessXmlReporter(
                reportDir,
                null,
                false,
                0,
                new ConcurrentHashMap<String, Deque<WrappedReportEntry>>(),
                XSD,
                "3.0.2",
                false,
                false,
                false,
                false,
                true,
                true,
                false);
        reporter.cleanTestHistoryMap();

        ReportEntry reportEntry = new SimpleReportEntry(
                NORMAL_RUN, 0L, getClass().getName(), null, getClass().getName(), null, 12);
        WrappedReportEntry testSetReportEntry = new WrappedReportEntry(
                reportEntry, ReportEntryType.SUCCESS, 1771085631L, 12, null, null, systemProps());
        stats.testSucceeded(testSetReportEntry);
        reporter.testSetCompleted(testSetReportEntry, stats);

        expectedReportFile = new File(reportDir, "TEST-" + getClass().getName() + ".xml");
        assertTrue(
                expectedReportFile.exists(),
                "Report file (" + expectedReportFile.getAbsolutePath() + ") doesn't exist");
    }

    @Test
    public void phrasedReportReplacesTheOneNamedAfterTheClass() {
        // skipAfterFailureCount was reached before these classes, so they have no display name yet
        phrasedFileReport("pkg.FooTest", null);
        phrasedFileReport("pkg.FooTest$SlowTest", null);

        phrasedFileReport("pkg.FooTest$SlowTest", "Slow orders");
        assertThat(reportDir.list()).containsExactlyInAnyOrder("TEST-pkg.FooTest.xml", "TEST-Slow orders.xml");

        phrasedFileReport("pkg.FooTest", "Orders");
        assertThat(reportDir.list()).containsExactlyInAnyOrder("TEST-Orders.xml", "TEST-Slow orders.xml");
    }

    private void phrasedFileReport(String className, String displayName) {
        StatelessXmlReporter reporter = new StatelessXmlReporter(
                reportDir,
                null,
                false,
                0,
                new ConcurrentHashMap<>(),
                XSD,
                "3.0.2",
                true,
                false,
                false,
                false,
                true,
                true,
                false);
        reporter.testSetCompleted(
                new WrappedReportEntry(
                        new SimpleReportEntry(NORMAL_RUN, 0L, className, displayName, null, null, 12),
                        SUCCESS,
                        1771085631L,
                        12,
                        null,
                        null,
                        systemProps()),
                new TestSetStats(false, true));
    }

    @Test
    public void testAllFieldsSerialized() throws Exception {
        ReportEntry reportEntry =
                new SimpleReportEntry(NORMAL_RUN, 0L, getClass().getName(), null, TEST_ONE, null, 12);
        WrappedReportEntry testSetReportEntry =
                new WrappedReportEntry(reportEntry, SUCCESS, 1771085631L, 12, null, null, systemProps());
        expectedReportFile = new File(reportDir, "TEST-" + getClass().getName() + ".xml");

        stats.testSucceeded(testSetReportEntry);
        StackTraceWriter stackTraceWriter = new DeserializedStacktraceWriter("A fud msg", "trimmed", "fail at foo");
        Utf8RecodingDeferredFileOutputStream stdOut = new Utf8RecodingDeferredFileOutputStream("fds");
        String stdOutPrefix;
        String stdErrPrefix;
        if (defaultCharsetSupportsSpecialChar()) {
            stdErrPrefix = "std-\u0115rr";
            stdOutPrefix = "st]]>d-o\u00DCt";
        } else {
            stdErrPrefix = "std-err";
            stdOutPrefix = "st]]>d-out";
        }

        stdOut.write(stdOutPrefix + "<null>!\u0020\u0000\u001F", false, null);

        Utf8RecodingDeferredFileOutputStream stdErr = new Utf8RecodingDeferredFileOutputStream("fds");

        stdErr.write(stdErrPrefix + "?&-&amp;&#163;\u0020\u0000\u001F", false, null);
        WrappedReportEntry t2 = new WrappedReportEntry(
                new SimpleReportEntry(NORMAL_RUN, 0L, getClass().getName(), null, TEST_TWO, null, stackTraceWriter, 13),
                ReportEntryType.ERROR,
                1771085631L,
                13,
                stdOut,
                stdErr);

        stats.testSucceeded(t2);
        StatelessXmlReporter reporter = new StatelessXmlReporter(
                reportDir,
                null,
                false,
                0,
                new ConcurrentHashMap<>(),
                XSD,
                "3.0.2",
                false,
                false,
                false,
                false,
                true,
                true,
                false);
        reporter.testSetCompleted(testSetReportEntry, stats);

        Xpp3Dom testSuite;
        try (FileInputStream fileInputStream = new FileInputStream(expectedReportFile);
                InputStreamReader reader = new InputStreamReader(fileInputStream, UTF_8)) {
            testSuite = Xpp3DomBuilder.build(reader);
        }
        assertEquals("testsuite", testSuite.getName());
        Xpp3Dom properties = testSuite.getChild("properties");
        assertEquals(System.getProperties().size(), properties.getChildCount());
        Xpp3Dom child = properties.getChild(1);
        assertFalse(isBlank(child.getAttribute("value")));
        assertFalse(isBlank(child.getAttribute("name")));

        Xpp3Dom[] testcase = testSuite.getChildren("testcase");
        Xpp3Dom tca = testcase[0];
        assertEquals(TEST_ONE, tca.getAttribute("name"));
        assertEquals("0.012", tca.getAttribute("time"));
        assertEquals(getClass().getName(), tca.getAttribute("classname"));

        Xpp3Dom tcb = testcase[1];
        assertEquals(TEST_TWO, tcb.getAttribute("name"));
        assertEquals("0.013", tcb.getAttribute("time"));
        assertEquals(getClass().getName(), tcb.getAttribute("classname"));
        Xpp3Dom errorNode = tcb.getChild("error");
        assertNotNull(errorNode);
        assertEquals("A fud msg", errorNode.getAttribute("message"));
        assertEquals("fail at foo", errorNode.getAttribute("type"));
        assertEquals(
                stdOutPrefix + "<null>! &amp#0;&amp#31;",
                tcb.getChild("system-out").getValue());

        assertEquals(
                stdErrPrefix + "?&-&amp;&#163; &amp#0;&amp#31;",
                tcb.getChild("system-err").getValue());
    }

    @Test
    public void testCharactersIllegalInXmlAreReplaced() throws Exception {
        // the emoji is legal and must stay as it is
        String illegal = "\uFFFE\uFFFF\u0001 \uD83D\uDE00";
        String inAttribute = "&#65534;&#65535;&#1; \uD83D\uDE00";
        String inText = "&amp#65534;&amp#65535;&amp#1; \uD83D\uDE00";
        StackTraceWriter trace = new DeserializedStacktraceWriter(null, null, "trace " + illegal);
        ReportEntry failed = new SimpleReportEntry(
                NORMAL_RUN,
                0L,
                getClass().getName(),
                null,
                "name " + illegal,
                null,
                trace,
                13,
                "message " + illegal,
                emptyMap());
        stats.testError(new WrappedReportEntry(
                failed, ERROR, 1771085631L, 13, createStdOutput("out " + illegal), createStdOutput("err " + illegal)));

        Xpp3Dom testSuite = writeReport(singletonMap("key " + illegal, "value " + illegal));

        Xpp3Dom property = testSuite.getChild("properties").getChild("property");
        assertEquals("key " + inAttribute, property.getAttribute("name"));
        assertEquals("value " + inAttribute, property.getAttribute("value"));
        Xpp3Dom testCase = testSuite.getChild("testcase");
        assertEquals("name " + inAttribute, testCase.getAttribute("name"));
        Xpp3Dom error = testCase.getChild("error");
        assertEquals("message " + inAttribute, error.getAttribute("message"));
        assertEquals("trace " + inText, error.getValue());
        assertEquals("out " + inText, testCase.getChild("system-out").getValue());
        assertEquals("err " + inText, testCase.getChild("system-err").getValue());
    }

    @Test
    public void testLongOutputIsKept() throws Exception {
        // long output is read in parts, and a part can end anywhere, even inside a character or inside "]]>"
        StringBuilder output = new StringBuilder();
        for (int i = 0; i < 20_000; i++) {
            output.append("]]>\uD83D\uDE00").append(i % 7 == 0 ? "]" : "");
        }
        ReportEntry passed = new SimpleReportEntry(NORMAL_RUN, 0L, getClass().getName(), null, TEST_ONE, null, 13);
        stats.testSucceeded(
                new WrappedReportEntry(passed, SUCCESS, 1771085631L, 13, createStdOutput(output.toString()), null));

        Xpp3Dom testCase = writeReport(emptyMap()).getChild("testcase");

        assertEquals(output.toString(), testCase.getChild("system-out").getValue());
    }

    private Xpp3Dom writeReport(Map<String, String> systemProperties) throws Exception {
        ReportEntry testSet = new SimpleReportEntry(NORMAL_RUN, 0L, getClass().getName(), null, null, null, 12);
        StatelessXmlReporter reporter = new StatelessXmlReporter(
                reportDir,
                null,
                false,
                0,
                new ConcurrentHashMap<>(),
                XSD,
                "3.0.2",
                false,
                false,
                false,
                false,
                true,
                true,
                false);
        reporter.testSetCompleted(
                new WrappedReportEntry(testSet, null, 1771085631L, 12, null, null, systemProperties), stats);

        expectedReportFile = new File(reportDir, "TEST-" + getClass().getName() + ".xml");
        // a real parser, it rejects what XML does not allow
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(expectedReportFile);
        try (Reader reader = new InputStreamReader(new FileInputStream(expectedReportFile), UTF_8)) {
            return Xpp3DomBuilder.build(reader);
        }
    }

    @Test
    public void testOutputRerunFlakyFailure() throws Exception {
        WrappedReportEntry testSetReportEntry = new WrappedReportEntry(
                new SimpleReportEntry(NORMAL_RUN, 0L, getClass().getName(), null, TEST_ONE, null, 12),
                ReportEntryType.SUCCESS,
                1771085631L,
                12,
                null,
                null,
                systemProps());
        expectedReportFile = new File(reportDir, "TEST-" + getClass().getName() + ".xml");

        stats.testSucceeded(testSetReportEntry);
        StackTraceWriter stackTraceWriterOne = new DeserializedStacktraceWriter("A fud msg", "trimmed", "fail at foo");
        StackTraceWriter stackTraceWriterTwo =
                new DeserializedStacktraceWriter("A fud msg two", "trimmed two", "fail at foo two");

        String firstRunOut = "first run out";
        String firstRunErr = "first run err";
        String secondRunOut = "second run out";
        String secondRunErr = "second run err";

        String cls = getClass().getName();
        WrappedReportEntry testTwoFirstError = new WrappedReportEntry(
                new SimpleReportEntry(NORMAL_RUN, 0L, cls, null, TEST_TWO, null, stackTraceWriterOne, 5),
                ReportEntryType.ERROR,
                1771085631L,
                5,
                createStdOutput(firstRunOut),
                createStdOutput(firstRunErr));

        WrappedReportEntry testTwoSecondError = new WrappedReportEntry(
                new SimpleReportEntry(RERUN_TEST_AFTER_FAILURE, 0L, cls, null, TEST_TWO, null, stackTraceWriterTwo, 13),
                ReportEntryType.ERROR,
                1771085631L,
                13,
                createStdOutput(secondRunOut),
                createStdOutput(secondRunErr));

        WrappedReportEntry testThreeFirstRun = new WrappedReportEntry(
                new SimpleReportEntry(NORMAL_RUN, 2L, cls, null, TEST_THREE, null, stackTraceWriterOne, 13),
                ReportEntryType.FAILURE,
                1771085631L,
                13,
                createStdOutput(firstRunOut),
                createStdOutput(firstRunErr));

        WrappedReportEntry testThreeSecondRun = new WrappedReportEntry(
                new SimpleReportEntry(
                        RERUN_TEST_AFTER_FAILURE, 2L, cls, null, TEST_THREE, null, stackTraceWriterTwo, 2),
                ReportEntryType.SUCCESS,
                1771085631L,
                2,
                createStdOutput(secondRunOut),
                createStdOutput(secondRunErr));

        stats.testSucceeded(testTwoFirstError);
        stats.testSucceeded(testThreeFirstRun);
        rerunStats.testSucceeded(testTwoSecondError);
        rerunStats.testSucceeded(testThreeSecondRun);

        StatelessXmlReporter reporter = new StatelessXmlReporter(
                reportDir,
                null,
                false,
                1,
                new HashMap<String, Deque<WrappedReportEntry>>(),
                XSD,
                "3.0.2",
                false,
                false,
                false,
                false,
                true,
                true,
                false);

        reporter.testSetCompleted(testSetReportEntry, stats);
        reporter.testSetCompleted(testSetReportEntry, rerunStats);

        Xpp3Dom testSuite;
        try (FileInputStream fileInputStream = new FileInputStream(expectedReportFile);
                InputStreamReader reader = new InputStreamReader(fileInputStream, UTF_8)) {
            testSuite = Xpp3DomBuilder.build(reader);
        }
        assertEquals("testsuite", testSuite.getName());
        assertEquals("0.012", testSuite.getAttribute("time"));
        Xpp3Dom properties = testSuite.getChild("properties");
        assertEquals(System.getProperties().size(), properties.getChildCount());
        Xpp3Dom child = properties.getChild(1);
        assertFalse(isBlank(child.getAttribute("value")));
        assertFalse(isBlank(child.getAttribute("name")));

        Xpp3Dom[] testcase = testSuite.getChildren("testcase");
        Xpp3Dom testCaseOne = testcase[0];
        assertEquals(TEST_ONE, testCaseOne.getAttribute("name"));
        assertEquals("0.012", testCaseOne.getAttribute("time"));
        assertEquals(getClass().getName(), testCaseOne.getAttribute("classname"));

        Xpp3Dom testCaseTwo = testcase[1];
        assertEquals(TEST_TWO, testCaseTwo.getAttribute("name"));
        // Run time for a rerun failing test is the run time of the first run
        assertEquals("0.005", testCaseTwo.getAttribute("time"));
        assertEquals(getClass().getName(), testCaseTwo.getAttribute("classname"));
        Xpp3Dom errorNode = testCaseTwo.getChild("error");
        Xpp3Dom rerunErrorNode = testCaseTwo.getChild("rerunError");
        assertNotNull(errorNode);
        assertNotNull(rerunErrorNode);

        assertEquals("A fud msg", errorNode.getAttribute("message"));
        assertEquals("fail at foo", errorNode.getAttribute("type"));

        // Check rerun error node contains all the information
        assertEquals(firstRunOut, testCaseTwo.getChild("system-out").getValue());
        assertEquals(firstRunErr, testCaseTwo.getChild("system-err").getValue());
        assertEquals(secondRunOut, rerunErrorNode.getChild("system-out").getValue());
        assertEquals(secondRunErr, rerunErrorNode.getChild("system-err").getValue());
        assertEquals("A fud msg two", rerunErrorNode.getAttribute("message"));
        assertEquals("fail at foo two", rerunErrorNode.getAttribute("type"));

        // Check flaky failure node
        Xpp3Dom testCaseThree = testcase[2];
        assertEquals(TEST_THREE, testCaseThree.getAttribute("name"));
        // Run time for a flaky test is the run time of the first successful run
        assertEquals("0.002", testCaseThree.getAttribute("time"));
        assertEquals(getClass().getName(), testCaseThree.getAttribute("classname"));
        Xpp3Dom flakyFailureNode = testCaseThree.getChild("flakyFailure");
        assertNotNull(flakyFailureNode);
        assertEquals(firstRunOut, flakyFailureNode.getChild("system-out").getValue());
        assertEquals(firstRunErr, flakyFailureNode.getChild("system-err").getValue());
        // system-out and system-err should not be present for flaky failures
        assertNull(testCaseThree.getChild("system-out"));
        assertNull(testCaseThree.getChild("system-err"));
    }

    @Test
    public void testOutputRerunFlakyAssumption() throws Exception {
        expectedReportFile = new File(reportDir, "TEST-" + getClass().getName() + ".xml");

        StackTraceWriter stackTraceWriterOne = new DeserializedStacktraceWriter("A fud msg", "trimmed", "fail at foo");

        StackTraceWriter stackTraceWriterTwo =
                new DeserializedStacktraceWriter("A fud msg two", "trimmed two", "fail at foo two");

        String firstRunOut = "first run out";
        String firstRunErr = "first run err";
        String secondRunOut = "second run out";
        String secondRunErr = "second run err";

        WrappedReportEntry testTwoFirstError = new WrappedReportEntry(
                new SimpleReportEntry(
                        NORMAL_RUN, 1L, getClass().getName(), null, TEST_TWO, null, stackTraceWriterOne, 5),
                ERROR,
                1771085631L,
                5,
                createStdOutput(firstRunOut),
                createStdOutput(firstRunErr));

        stats.testSucceeded(testTwoFirstError);

        WrappedReportEntry testTwoSecondError = new WrappedReportEntry(
                new SimpleReportEntry(
                        RERUN_TEST_AFTER_FAILURE,
                        1L,
                        getClass().getName(),
                        null,
                        TEST_TWO,
                        null,
                        stackTraceWriterTwo,
                        13),
                SKIPPED,
                1771085631L,
                13,
                createStdOutput(secondRunOut),
                createStdOutput(secondRunErr));

        rerunStats.testSucceeded(testTwoSecondError);

        StatelessXmlReporter reporter = new StatelessXmlReporter(
                reportDir,
                null,
                false,
                1,
                new HashMap<>(),
                XSD,
                "3.0.2",
                false,
                false,
                false,
                false,
                true,
                true,
                false);

        WrappedReportEntry testSetReportEntry = new WrappedReportEntry(
                new SimpleReportEntry(
                        RERUN_TEST_AFTER_FAILURE, 1L, getClass().getName(), null, null, null, stackTraceWriterOne, 5),
                ERROR,
                1771085631L,
                20,
                createStdOutput(firstRunOut),
                createStdOutput(firstRunErr));

        reporter.testSetCompleted(testSetReportEntry, stats);
        reporter.testSetCompleted(testSetReportEntry, rerunStats);

        Xpp3Dom testSuite;
        try (FileInputStream fileInputStream = new FileInputStream(expectedReportFile);
                InputStreamReader reader = new InputStreamReader(fileInputStream, UTF_8)) {
            testSuite = Xpp3DomBuilder.build(reader);
        }
        assertEquals("testsuite", testSuite.getName());
        assertEquals("0.02", testSuite.getAttribute("time"));

        Xpp3Dom[] testcase = testSuite.getChildren("testcase");
        assertEquals(1, testcase.length);
        Xpp3Dom testCaseOne = testcase[0];
        assertEquals(getClass().getName(), testCaseOne.getAttribute("classname"));
        assertEquals(TEST_TWO, testCaseOne.getAttribute("name"));
        assertEquals("0.005", testCaseOne.getAttribute("time"));

        Xpp3Dom[] testCaseElements = testCaseOne.getChildren();
        assertEquals(3, testCaseElements.length);
        assertEquals("error", testCaseElements[0].getName());
        assertEquals("system-out", testCaseElements[1].getName());
        assertEquals("system-err", testCaseElements[2].getName());
        long linesWithComments = readAllLines(expectedReportFile.toPath(), UTF_8).stream()
                .filter(line -> line.contains("<!-- a skipped test execution in re-run phase -->"))
                .count();
        assertEquals(1, linesWithComments);
    }

    @Test
    public void testIdenticalNamesWithDistinctIdsRemainSeparate() throws Exception {
        expectedReportFile = new File(reportDir, "TEST-" + getClass().getName() + ".xml");
        StackTraceWriter failure = new DeserializedStacktraceWriter("failure", "trimmed", "failed");

        WrappedReportEntry skipped = new WrappedReportEntry(
                new SimpleReportEntry(NORMAL_RUN, 1L, getClass().getName(), null, TEST_ONE, null, 1),
                SKIPPED,
                1771085631L,
                1,
                null,
                null);
        WrappedReportEntry failed = new WrappedReportEntry(
                new SimpleReportEntry(NORMAL_RUN, 2L, getClass().getName(), null, TEST_ONE, null, failure, 2),
                ReportEntryType.FAILURE,
                1771085631L,
                2,
                null,
                null);
        WrappedReportEntry succeeded = new WrappedReportEntry(
                new SimpleReportEntry(NORMAL_RUN, 3L, getClass().getName(), null, TEST_ONE, null, 3),
                SUCCESS,
                1771085631L,
                3,
                null,
                null);
        WrappedReportEntry failedAgain = new WrappedReportEntry(
                new SimpleReportEntry(
                        RERUN_TEST_AFTER_FAILURE, 2L, getClass().getName(), null, TEST_ONE, null, failure, 4),
                ReportEntryType.FAILURE,
                1771085631L,
                4,
                null,
                null);
        stats.testSucceeded(skipped);
        stats.testSucceeded(failed);
        stats.testSucceeded(succeeded);
        rerunStats.testSucceeded(failedAgain);

        WrappedReportEntry testSet = new WrappedReportEntry(
                new SimpleReportEntry(NORMAL_RUN, 0L, getClass().getName(), null, null, null, 10),
                SUCCESS,
                1771085631L,
                10,
                null,
                null,
                systemProps());
        StatelessXmlReporter reporter = new StatelessXmlReporter(
                reportDir,
                null,
                false,
                1,
                new HashMap<>(),
                XSD,
                "3.0.2",
                false,
                false,
                false,
                false,
                true,
                true,
                false);

        reporter.testSetCompleted(testSet, stats);
        reporter.testSetCompleted(testSet, rerunStats);

        Xpp3Dom testSuite;
        try (FileInputStream fileInputStream = new FileInputStream(expectedReportFile);
                InputStreamReader reader = new InputStreamReader(fileInputStream, UTF_8)) {
            testSuite = Xpp3DomBuilder.build(reader);
        }
        assertEquals("3", testSuite.getAttribute("tests"));
        assertEquals("1", testSuite.getAttribute("failures"));
        assertEquals("1", testSuite.getAttribute("skipped"));
        assertEquals("0", testSuite.getAttribute("flakes"));
        assertEquals(3, testSuite.getChildren("testcase").length);
    }

    @Test
    public void testSkippedExecutionInFlakeDoesNotCreateEmptyElement() throws Exception {
        expectedReportFile = new File(reportDir, "TEST-" + getClass().getName() + ".xml");
        StackTraceWriter failure = new DeserializedStacktraceWriter("failure", "trimmed", "failed");

        stats.testSucceeded(new WrappedReportEntry(
                new SimpleReportEntry(NORMAL_RUN, 1L, getClass().getName(), null, TEST_ONE, null, failure, 1),
                ReportEntryType.FAILURE,
                1771085631L,
                1,
                null,
                null));
        stats.testSucceeded(new WrappedReportEntry(
                new SimpleReportEntry(NORMAL_RUN, 1L, getClass().getName(), null, TEST_ONE, null, 1),
                SKIPPED,
                1771085631L,
                1,
                null,
                null));
        rerunStats.testSucceeded(new WrappedReportEntry(
                new SimpleReportEntry(RERUN_TEST_AFTER_FAILURE, 1L, getClass().getName(), null, TEST_ONE, null, 1),
                SUCCESS,
                1771085631L,
                1,
                null,
                null));

        WrappedReportEntry testSet = new WrappedReportEntry(
                new SimpleReportEntry(NORMAL_RUN, 0L, getClass().getName(), null, null, null, 3),
                SUCCESS,
                1771085631L,
                3,
                null,
                null,
                systemProps());
        StatelessXmlReporter reporter = new StatelessXmlReporter(
                reportDir,
                null,
                false,
                1,
                new HashMap<>(),
                XSD,
                "3.0.2",
                false,
                false,
                false,
                false,
                true,
                true,
                false);

        reporter.testSetCompleted(testSet, stats);
        reporter.testSetCompleted(testSet, rerunStats);

        try (FileInputStream fileInputStream = new FileInputStream(expectedReportFile);
                InputStreamReader reader = new InputStreamReader(fileInputStream, UTF_8)) {
            Xpp3Dom testSuite = Xpp3DomBuilder.build(reader);
            assertEquals("1", testSuite.getAttribute("flakes"));
            assertNotNull(testSuite.getChild("testcase").getChild("flakyFailure"));
        }
        assertThat(readAllLines(expectedReportFile.toPath(), UTF_8))
                .anyMatch(line -> line.contains("<!-- a skipped test execution in re-run phase -->"));
    }

    @Test
    public void nestedBeforeAllFailingOnEveryRunIsAnErrorEvenIfAnOuterTestPassed() throws Exception {
        stats.testSucceeded(passed(1L, OUTER_CLASS, "passes"));
        stats.testError(setUpFailed(NESTED_CLASS));
        rerunStats.testError(setUpFailed(NESTED_CLASS));

        Xpp3Dom testSuite = writeOuterClassReport();

        assertEquals("1", testSuite.getAttribute("errors"));
        assertEquals("0", testSuite.getAttribute("flakes"));
        assertNotNull(setUpTestCase(testSuite, NESTED_CLASS).getChild("error"));
    }

    @Test
    public void nestedBeforeAllPassingOnRerunIsAFlake() throws Exception {
        stats.testSucceeded(passed(1L, OUTER_CLASS, "passes"));
        stats.testError(setUpFailed(NESTED_CLASS));
        rerunStats.testSucceeded(passed(3L, NESTED_CLASS, "t"));

        Xpp3Dom testSuite = writeOuterClassReport();

        assertEquals("0", testSuite.getAttribute("errors"));
        assertEquals("1", testSuite.getAttribute("flakes"));
        assertNotNull(setUpTestCase(testSuite, NESTED_CLASS).getChild("flakyError"));
    }

    @Test
    public void outerBeforeAllPassingOnRerunIsAFlakeWhenOnlyNestedTestsRun() throws Exception {
        stats.testError(setUpFailed(OUTER_CLASS));
        rerunStats.testSucceeded(passed(3L, NESTED_CLASS, "t"));

        Xpp3Dom testSuite = writeOuterClassReport();

        assertEquals("0", testSuite.getAttribute("errors"));
        assertEquals("1", testSuite.getAttribute("flakes"));
        assertNotNull(setUpTestCase(testSuite, OUTER_CLASS).getChild("flakyError"));
    }

    @Test
    public void siblingNestedBeforeAllFailuresAreReportedApart() throws Exception {
        // both setUp failures come with the same name and run id, only the nested class tells them apart
        String otherNestedClass = OUTER_CLASS + "$Other";
        stats.testSucceeded(passed(1L, OUTER_CLASS, "passes"));
        stats.testError(setUpFailed(otherNestedClass));
        stats.testError(setUpFailed(NESTED_CLASS));
        rerunStats.testError(setUpFailed(otherNestedClass));
        rerunStats.testSucceeded(passed(3L, NESTED_CLASS, "t"));

        Xpp3Dom testSuite = writeOuterClassReport();

        assertEquals("1", testSuite.getAttribute("errors"));
        assertEquals("1", testSuite.getAttribute("flakes"));
        assertNotNull(setUpTestCase(testSuite, otherNestedClass).getChild("error"));
        assertNotNull(setUpTestCase(testSuite, NESTED_CLASS).getChild("flakyError"));
    }

    // A run and its rerun of OuterTest, as the JUnit Platform provider reports a nested class: under its outer class
    private Xpp3Dom writeOuterClassReport() throws Exception {
        expectedReportFile = new File(reportDir, "TEST-" + OUTER_CLASS + ".xml");
        WrappedReportEntry testSet = new WrappedReportEntry(
                new SimpleReportEntry(NORMAL_RUN, 0L, OUTER_CLASS, null, null, null, 3),
                SUCCESS,
                1771085631L,
                3,
                null,
                null,
                systemProps());
        StatelessXmlReporter reporter = new StatelessXmlReporter(
                reportDir,
                null,
                false,
                1,
                new HashMap<>(),
                XSD,
                "3.0.2",
                false,
                false,
                false,
                false,
                true,
                true,
                false);
        reporter.testSetCompleted(testSet, stats);
        reporter.testSetCompleted(testSet, rerunStats);

        try (FileInputStream fileInputStream = new FileInputStream(expectedReportFile);
                InputStreamReader reader = new InputStreamReader(fileInputStream, UTF_8)) {
            return Xpp3DomBuilder.build(reader);
        }
    }

    private static Xpp3Dom setUpTestCase(Xpp3Dom testSuite, String qualifiedClass) {
        for (Xpp3Dom testCase : testSuite.getChildren("testcase")) {
            if ("initializationError".equals(testCase.getAttribute("name"))
                    && qualifiedClass.equals(testCase.getAttribute("classname"))) {
                return testCase;
            }
        }
        throw new AssertionError("no initializationError testcase for " + qualifiedClass);
    }

    private static WrappedReportEntry passed(long id, String qualifiedClass, String method) {
        SimpleReportEntry entry = new SimpleReportEntry(
                NORMAL_RUN, id, OUTER_CLASS, null, qualifiedClass, method, null, null, 1, null, emptyMap());
        return new WrappedReportEntry(entry, SUCCESS, 1771085631L, 1, null, null);
    }

    private static WrappedReportEntry setUpFailed(String qualifiedClass) {
        StackTraceWriter trace = new DeserializedStacktraceWriter("setUp failed", "setUp failed", "setUp failed");
        SimpleReportEntry entry = new SimpleReportEntry(
                NORMAL_RUN,
                2L,
                OUTER_CLASS,
                null,
                qualifiedClass,
                "initializationError",
                null,
                trace,
                1,
                null,
                emptyMap());
        return new WrappedReportEntry(entry, ERROR, 1771085631L, 1, null, null);
    }

    @Test
    public void testNoWritesOnDeferredFile() throws Exception {
        Utf8RecodingDeferredFileOutputStream out = new Utf8RecodingDeferredFileOutputStream("test");
        out.free();
        out.write("a", false, null);
        assertThat((boolean) getInternalState(out, "isDirty")).isFalse();
    }

    @Test
    public void testLengthOnDeferredFile() throws Exception {
        Utf8RecodingDeferredFileOutputStream out = new Utf8RecodingDeferredFileOutputStream("test");

        assertThat(out.getByteCount()).isZero();

        File f = File.createTempFile("test", "tmp");
        RandomAccessFile storage = new RandomAccessFile(f, "rw");
        setInternalState(out, "storage", storage);
        setInternalState(out, "file", f.toPath());
        storage.writeByte(0);
        storage.getFD().sync();
        assertThat(out.getByteCount()).isEqualTo(1);

        storage.close();
        assertThat(f.delete()).isTrue();
        assertThat(out.getByteCount()).isZero();
        out.free();
    }

    @Test
    @SuppressWarnings("checkstyle:magicnumber")
    public void testWritesOnDeferredFile() throws Exception {
        Utf8RecodingDeferredFileOutputStream out = new Utf8RecodingDeferredFileOutputStream("test");
        for (int i = 0; i < 33_000; i++) {
            out.write("A", false, null);
            out.write("B", true, null);
        }
        out.write(null, false, null);
        out.write(null, true, null);

        assertThat(out.getByteCount()).isEqualTo(33_000 * (1 + 1 + NL.length()) + 4 + 4 + NL.length());

        StringBuilder expectedContent = new StringBuilder(150_000);
        for (int i = 0; i < 33_000; i++) {
            expectedContent.append('A').append('B').append(NL);
        }
        expectedContent.append("null").append("null").append(NL);
        try (Reader reader = out.openReader()) {
            assertThat(IOUtils.toString(reader)).isEqualTo(expectedContent.toString());
        }

        out.free();
    }

    @Test
    public void testFreeOnDeferredFile() throws Exception {
        Utf8RecodingDeferredFileOutputStream out = new Utf8RecodingDeferredFileOutputStream("test");
        setInternalState(out, "cache", ByteBuffer.allocate(0));
        Path path = mock(Path.class);
        File file = mock(File.class);
        when(path.toFile()).thenReturn(file);
        setInternalState(out, "file", path);
        RandomAccessFile storage = mock(RandomAccessFile.class);
        doThrow(IOException.class).when(storage).close();
        setInternalState(out, "storage", storage);
        out.free();
        assertThat((boolean) getInternalState(out, "closed")).isTrue();
        verify(file, times(1)).deleteOnExit();
    }

    @Test
    public void testCacheOnDeferredFile() throws Exception {
        Utf8RecodingDeferredFileOutputStream out = new Utf8RecodingDeferredFileOutputStream("test");
        byte[] b1 = invokeMethod(out, "getLargeCache", 1);
        byte[] b2 = invokeMethod(out, "getLargeCache", 1);
        assertThat(b1).isSameAs(b2);
        assertThat(b1).hasSize(1);

        byte[] b3 = invokeMethod(out, "getLargeCache", 2);
        assertThat(b3).isNotSameAs(b1);
        assertThat(b3).hasSize(2);

        byte[] b4 = invokeMethod(out, "getLargeCache", 1);
        assertThat(b4).isSameAs(b3);
        assertThat(b3).hasSize(2);
    }

    @Test
    public void testSyncOnDeferredFile() throws Exception {
        Utf8RecodingDeferredFileOutputStream out = new Utf8RecodingDeferredFileOutputStream("test");
        Buffer cache = ByteBuffer.wrap(new byte[] {1, 2, 3});
        cache.position(3);
        setInternalState(out, "cache", cache);
        assertThat((boolean) getInternalState(out, "isDirty")).isFalse();
        setInternalState(out, "isDirty", true);
        File file = new File(reportDir, "test");
        setInternalState(out, "file", file.toPath());
        RandomAccessFile storage = new RandomAccessFile(file, "rw");
        setInternalState(out, "storage", storage);
        invokeMethod(out, "sync");
        assertThat((boolean) getInternalState(out, "isDirty")).isFalse();
        storage.seek(0L);
        assertThat(storage.read()).isEqualTo(1);
        assertThat(storage.read()).isEqualTo(2);
        assertThat(storage.read()).isEqualTo(3);
        assertThat(storage.read()).isEqualTo(-1);
        assertThat(storage.length()).isEqualTo(3L);
        assertThat(cache.position()).isEqualTo(0);
        assertThat(cache.limit()).isEqualTo(3);
        storage.seek(3L);
        invokeMethod(out, "sync");
        assertThat((boolean) getInternalState(out, "isDirty")).isFalse();
        assertThat(storage.length()).isEqualTo(3L);
        assertThat(out.getByteCount()).isEqualTo(3L);
        assertThat((boolean) getInternalState(out, "closed")).isFalse();
        out.free();
        assertThat((boolean) getInternalState(out, "closed")).isTrue();
        // todo assertThat( file ).doesNotExist();
        out.free();
        assertThat((boolean) getInternalState(out, "closed")).isTrue();
    }

    @Test
    public void testReporterHandlesATestWithoutMessageAndWithEmptyStackTrace() {
        StackTraceWriter stackTraceWriterOne = new DeserializedStacktraceWriter(null, null, "");

        WrappedReportEntry testReport = new WrappedReportEntry(
                new SimpleReportEntry(
                        NORMAL_RUN, 1L, getClass().getName(), null, "a test name", null, stackTraceWriterOne, 5),
                ERROR,
                1771085631L,
                5,
                null,
                null);

        StatelessXmlReporter reporter = new StatelessXmlReporter(
                reportDir,
                null,
                false,
                1,
                new HashMap<>(),
                XSD,
                "3.0.2",
                false,
                false,
                false,
                false,
                true,
                true,
                false);

        reporter.testSetCompleted(testReport, stats);
    }

    @Test
    public void testErrorTypeWhenOnlyLocalizedMessageIsSet() throws Exception {
        assertEquals(OnlyLocalizedMessage.class.getName(), errorTypeOf(new OnlyLocalizedMessage()));
    }

    @Test
    public void testErrorTypeWhenOnlyMessageIsSet() throws Exception {
        assertEquals(OnlyMessage.class.getName(), errorTypeOf(new OnlyMessage()));
    }

    @Test
    public void testErrorTypeWhenToStringHidesTheMessage() throws Exception {
        assertEquals(NameOnlyToString.class.getName(), errorTypeOf(new NameOnlyToString()));
    }

    @Test
    public void testErrorTypeWhenOnlyToStringKeepsTheMessage() throws Exception {
        assertEquals(MessageOnlyInToString.class.getName(), errorTypeOf(new MessageOnlyInToString()));
    }

    @Test
    public void testErrorWithMessageButNoStackTrace() throws Exception {
        Xpp3Dom errorNode = errorNodeOf(new DeserializedStacktraceWriter("boom", null, null));
        assertNull(errorNode.getAttribute("type"));
        assertEquals("boom", errorNode.getAttribute("message"));
    }

    /**
     * Writes a report for one test that failed with {@code error} and returns the type attribute of its error.
     * The stack trace writer hands over the real throwable, as it does with forkCount=0.
     */
    private String errorTypeOf(Throwable error) throws Exception {
        // the first line of a trace is Throwable.toString(), built from the localized message
        String trace = error + NL + "\tat pkg.ATest.aTestMethod(ATest.java:42)";
        StackTraceWriter stackTraceWriter = new StackTraceWriter() {
            @Override
            public String writeTraceToString() {
                return trace;
            }

            @Override
            public String writeTrimmedTraceToString() {
                return trace;
            }

            @Override
            public String smartTrimmedStackTrace() {
                return trace;
            }

            @Override
            public SafeThrowable getThrowable() {
                return new SafeThrowable(error);
            }
        };
        return errorNodeOf(stackTraceWriter).getAttribute("type");
    }

    // writes a report for one test that failed with what stackTraceWriter gives, and returns its error element
    private Xpp3Dom errorNodeOf(StackTraceWriter stackTraceWriter) throws Exception {
        WrappedReportEntry testSetReportEntry = new WrappedReportEntry(
                new SimpleReportEntry(
                        NORMAL_RUN, 0L, getClass().getName(), null, getClass().getName(), null, 12),
                SUCCESS,
                1771085631L,
                12,
                null,
                null);
        WrappedReportEntry testReport = new WrappedReportEntry(
                new SimpleReportEntry(NORMAL_RUN, 1L, getClass().getName(), null, TEST_ONE, null, stackTraceWriter, 5),
                ERROR,
                1771085631L,
                5,
                null,
                null);
        stats.testError(testReport);
        expectedReportFile = new File(reportDir, "TEST-" + getClass().getName() + ".xml");

        StatelessXmlReporter reporter = new StatelessXmlReporter(
                reportDir,
                null,
                false,
                0,
                new ConcurrentHashMap<>(),
                XSD,
                "3.0.2",
                false,
                false,
                false,
                false,
                true,
                true,
                false);
        reporter.testSetCompleted(testSetReportEntry, stats);

        Xpp3Dom testSuite;
        try (FileInputStream fileInputStream = new FileInputStream(expectedReportFile);
                InputStreamReader reader = new InputStreamReader(fileInputStream, UTF_8)) {
            testSuite = Xpp3DomBuilder.build(reader);
        }
        Xpp3Dom errorNode = testSuite.getChildren("testcase")[0].getChild("error");
        assertNotNull(errorNode);
        return errorNode;
    }

    // getMessage() is null, getLocalizedMessage() is not
    private static class OnlyLocalizedMessage extends RuntimeException {
        @Override
        public String getLocalizedMessage() {
            return "localized only";
        }
    }

    // getMessage() is set, getLocalizedMessage() is null
    private static class OnlyMessage extends RuntimeException {
        OnlyMessage() {
            super("message only");
        }

        @Override
        public String getLocalizedMessage() {
            return null;
        }
    }

    // has a message, but toString() prints only the class name, so the first ':' of the trace is in a frame
    private static class NameOnlyToString extends RuntimeException {
        NameOnlyToString() {
            super("hidden message");
        }

        @Override
        public String toString() {
            return getClass().getName();
        }
    }

    // getLocalizedMessage() is null, but toString() still prints the message
    private static class MessageOnlyInToString extends RuntimeException {
        MessageOnlyInToString() {
            super("msg");
        }

        @Override
        public String getLocalizedMessage() {
            return null;
        }

        @Override
        public String toString() {
            return getClass().getName() + ": " + getMessage();
        }
    }

    @Test
    public void testClassnameUsesActualClassNameWhenPhrasedClassNameDisabled() throws Exception {
        String actualClassName = "MyTest";
        String displayName = "NewName";

        ReportEntry reportEntry = new SimpleReportEntry(
                NORMAL_RUN,
                0L,
                actualClassName,
                displayName,
                actualClassName,
                TEST_ONE,
                null,
                null,
                12,
                null,
                Collections.<String, String>emptyMap());
        WrappedReportEntry testSetReportEntry =
                new WrappedReportEntry(reportEntry, SUCCESS, 1771085631L, 12, null, null, systemProps());
        expectedReportFile = new File(reportDir, "TEST-" + actualClassName + ".xml");

        stats.testSucceeded(testSetReportEntry);

        StatelessXmlReporter reporter = new StatelessXmlReporter(
                reportDir,
                null,
                false,
                0,
                new ConcurrentHashMap<>(),
                XSD,
                "3.0.2",
                false,
                false,
                false, // phrasedClassName = false
                false,
                true,
                true,
                false);
        reporter.testSetCompleted(testSetReportEntry, stats);

        Xpp3Dom testSuite;
        try (FileInputStream fileInputStream = new FileInputStream(expectedReportFile);
                InputStreamReader reader = new InputStreamReader(fileInputStream, UTF_8)) {
            testSuite = Xpp3DomBuilder.build(reader);
        }
        Xpp3Dom testcase = testSuite.getChildren("testcase")[0];
        assertEquals(
                actualClassName,
                testcase.getAttribute("classname"),
                "classname should be the actual class name, not the @DisplayName value");
    }

    private boolean defaultCharsetSupportsSpecialChar() {
        // some charsets are not able to deal with \u0115 on both ways of the conversion
        return "\u0115\u00DC".equals(new String("\u0115\u00DC".getBytes()));
    }

    private Utf8RecodingDeferredFileOutputStream createStdOutput(String content) throws IOException {
        Utf8RecodingDeferredFileOutputStream stdOut = new Utf8RecodingDeferredFileOutputStream("fds2");
        stdOut.write(content, false, null);
        return stdOut;
    }
}
