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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.maven.plugin.surefire.log.api.ConsoleLogger;
import org.apache.maven.plugin.surefire.report.DefaultReporterFactory.TestResultType;
import org.apache.maven.plugin.surefire.runorder.StatisticsReporter;
import org.apache.maven.surefire.api.report.SimpleReportEntry;
import org.apache.maven.surefire.api.report.TestOutputReportEntry;
import org.apache.maven.surefire.extensions.ConsoleOutputReportEventListener;
import org.apache.maven.surefire.extensions.StatelessTestsetInfoConsoleReportEventListener;
import org.apache.maven.surefire.extensions.StatelessTestsetInfoFileReportEventListener;
import org.junit.jupiter.api.Test;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.apache.maven.plugin.surefire.report.DefaultReporterFactory.getTestResultType;
import static org.apache.maven.plugin.surefire.report.ReportEntryType.ERROR;
import static org.apache.maven.plugin.surefire.report.ReportEntryType.FAILURE;
import static org.apache.maven.plugin.surefire.report.ReportEntryType.SUCCESS;
import static org.apache.maven.surefire.api.report.RunMode.NORMAL_RUN;
import static org.apache.maven.surefire.api.util.internal.StringUtils.NL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests which test gets which output in {@link TestSetRunListener}.
 */
@SuppressWarnings("unchecked")
class TestSetRunListenerTest {
    private final Map<String, String> stdOutPerTest = new HashMap<>();

    private final Map<String, String> stdErrPerTest = new HashMap<>();

    private final ConsoleLogger logger = mock(ConsoleLogger.class);

    private final StatisticsReporter statisticsReporter = mock(StatisticsReporter.class);

    private TestSetRunListener listener = newListener(mock(StatelessTestsetInfoFileReportEventListener.class));

    @Test
    void testsRunningAtTheSameTimeKeepTheirOwnOutput() {
        SimpleReportEntry classA = entry(1L << 32, "pkg.ATest", null);
        SimpleReportEntry classB = entry(2L << 32, "pkg.BTest", null);
        SimpleReportEntry testA = entry((1L << 32) | 1, "pkg.ATest", "a");
        SimpleReportEntry testB = entry((2L << 32) | 2, "pkg.BTest", "b");

        listener.testSetStarting(classA);
        listener.testSetStarting(classB);
        listener.testStarting(testA);
        listener.testStarting(testB);
        out(testA, "out-a-1");
        out(testB, "out-b-1");
        err(testA, "err-a");
        err(testB, "err-b");
        out(testA, "out-a-2");
        listener.testSucceeded(testA);
        listener.testSetCompleted(classA);
        // testB still runs after ATest is done
        out(testB, "out-b-2");
        listener.testSucceeded(testB);
        listener.testSetCompleted(classB);

        assertThat(stdOutPerTest).containsEntry("a", "out-a-1" + NL + "out-a-2" + NL);
        assertThat(stdErrPerTest).containsEntry("a", "err-a" + NL);
        assertThat(stdOutPerTest).containsEntry("b", "out-b-1" + NL + "out-b-2" + NL);
        assertThat(stdErrPerTest).containsEntry("b", "err-b" + NL);
    }

    @Test
    void testRunAloneGetsTheOutputAroundIt() {
        SimpleReportEntry classA = entry(1L << 32, "pkg.ATest", null);
        SimpleReportEntry test1 = entry((1L << 32) | 1, "pkg.ATest", "a1");
        SimpleReportEntry test2 = entry((1L << 32) | 2, "pkg.ATest", "a2");

        listener.testSetStarting(classA);
        // like a @BeforeAll method
        out(classA, "before-all");
        listener.testStarting(test1);
        out(test1, "a1");
        // like a thread started by the test
        out(null, "thread");
        listener.testSucceeded(test1);
        listener.testStarting(test2);
        out(test2, "a2");
        listener.testSucceeded(test2);
        listener.testSetCompleted(classA);

        assertThat(stdOutPerTest).containsEntry("a1", "before-all" + NL + "a1" + NL + "thread" + NL);
        assertThat(stdOutPerTest).containsEntry("a2", "a2" + NL);
    }

    @Test
    void outputOfAClassGoesToATestOfThatClass() {
        SimpleReportEntry classA = entry(1L << 32, "pkg.ATest", null);
        SimpleReportEntry classB = entry(2L << 32, "pkg.BTest", null);
        SimpleReportEntry testA1 = entry((1L << 32) | 1, "pkg.ATest", "a1");
        SimpleReportEntry testA2 = entry((1L << 32) | 3, "pkg.ATest", "a2");
        SimpleReportEntry testB = entry((2L << 32) | 2, "pkg.BTest", "b");

        listener.testSetStarting(classA);
        listener.testSetStarting(classB);
        listener.testStarting(testA1);
        // like the @BeforeAll of BTest, while a test of ATest runs
        out(classB, "b-before-all");
        out(testA1, "a1");
        listener.testSucceeded(testA1);
        // ATest prints before its next test starts, the thread still has the id of a1
        out(testA1, "a-between");
        listener.testStarting(testA2);
        out(testA2, "a2");
        listener.testSucceeded(testA2);
        listener.testSetCompleted(classA);
        listener.testStarting(testB);
        out(testB, "b");
        listener.testSucceeded(testB);
        listener.testSetCompleted(classB);

        assertThat(stdOutPerTest).containsEntry("a1", "a1" + NL);
        assertThat(stdOutPerTest).containsEntry("a2", "a-between" + NL + "a2" + NL);
        assertThat(stdOutPerTest).containsEntry("b", "b-before-all" + NL + "b" + NL);
    }

    @Test
    void outputOfAnUnknownThreadIsKeptWhileTestsRunInParallel() {
        SimpleReportEntry classA = entry(1L << 32, "pkg.ATest", null);
        SimpleReportEntry classB = entry(2L << 32, "pkg.BTest", null);
        SimpleReportEntry testA = entry((1L << 32) | 1, "pkg.ATest", "a");
        SimpleReportEntry testB = entry((2L << 32) | 2, "pkg.BTest", "b");

        listener.testSetStarting(classA);
        listener.testSetStarting(classB);
        listener.testStarting(testA);
        listener.testStarting(testB);
        // like an async logger, while both tests run: it goes to the test that started last
        out(null, "async");
        listener.testSucceeded(testA);
        listener.testSetCompleted(classA);
        listener.testSucceeded(testB);
        listener.testSetCompleted(classB);

        assertThat(stdOutPerTest).containsEntry("a", "");
        assertThat(stdOutPerTest).containsEntry("b", "async" + NL);
    }

    @Test
    void testStartingWhileAnotherClassCompletesKeepsItsOutput() {
        // with forkCount=0 the JUnit threads call the listener, so BTest can start a test while ATest is reported
        SimpleReportEntry classA = entry(1L << 32, "pkg.ATest", null);
        SimpleReportEntry classB = entry(2L << 32, "pkg.BTest", null);
        SimpleReportEntry testA = entry((1L << 32) | 1, "pkg.ATest", "a");
        SimpleReportEntry testB = entry((2L << 32) | 2, "pkg.BTest", "b");
        StatelessTestsetInfoFileReportEventListener<WrappedReportEntry, TestSetStats> fileReporter =
                mock(StatelessTestsetInfoFileReportEventListener.class);
        doAnswer(invocation -> {
                    listener.testStarting(testB);
                    return null;
                })
                .doNothing()
                .when(fileReporter)
                .testSetCompleted(any(), any(), any());
        listener = newListener(fileReporter);

        // BTest isn't started, so if ATest's buffers were still there, testB would take them as the only open class
        listener.testSetStarting(classA);
        listener.testStarting(testA);
        listener.testSucceeded(testA);
        listener.testSetCompleted(classA);
        out(testB, "b");
        listener.testSucceeded(testB);
        listener.testSetCompleted(classB);

        assertThat(stdOutPerTest).containsEntry("b", "b" + NL);
    }

    @Test
    void outputOfAnUnknownThreadBeforeATestGoesToTheClassStartedLast() {
        SimpleReportEntry suite = entry(1L << 32, "pkg.ASuite", null);
        SimpleReportEntry classA = entry(2L << 32, "pkg.ATest", null);
        SimpleReportEntry testA = entry((2L << 32) | 1, "pkg.ATest", "a");

        // a @Suite runs ATest, so two classes are open
        listener.testSetStarting(suite);
        listener.testSetStarting(classA);
        // like a server started in @BeforeAll, logging from its own thread
        out(null, "listening");
        listener.testStarting(testA);
        out(testA, "a");
        listener.testSucceeded(testA);
        listener.testSetCompleted(classA);
        listener.testSetCompleted(suite);

        assertThat(stdOutPerTest).containsEntry("a", "listening" + NL + "a" + NL);
    }

    @Test
    void outputAfterASkippedTestStaysWithItsClass() {
        SimpleReportEntry classA = entry(1L << 32, "pkg.ATest", null);
        SimpleReportEntry classB = entry(2L << 32, "pkg.BTest", null);
        SimpleReportEntry testA1 = entry((1L << 32) | 1, "pkg.ATest", "a1");
        SimpleReportEntry testA2 = entry((1L << 32) | 3, "pkg.ATest", "a2");
        SimpleReportEntry afterAllA = entry((1L << 32) | 4, "pkg.ATest", "executionError");
        SimpleReportEntry testB = entry((2L << 32) | 2, "pkg.BTest", "b");

        listener.testSetStarting(classA);
        listener.testSetStarting(classB);
        listener.testStarting(testA1);
        listener.testStarting(testB);
        listener.testSucceeded(testA1);
        // a @Disabled test never starts, but the thread keeps its id
        listener.testSkipped(testA2);
        // like the @AfterAll of ATest, which then fails
        out(testA2, "a-after-all");
        listener.testError(afterAllA);
        listener.testSetCompleted(classA);
        out(testB, "b");
        listener.testSucceeded(testB);
        listener.testSetCompleted(classB);

        assertThat(stdOutPerTest).containsEntry("executionError", "a-after-all" + NL);
        assertThat(stdOutPerTest).containsEntry("b", "b" + NL);
    }

    @Test
    void skippingTheRestOfTheTestsKeepsTheOutput() {
        SimpleReportEntry classA = entry(1L << 32, "pkg.ATest", null);
        SimpleReportEntry testA = entry((1L << 32) | 1, "pkg.ATest", "a");

        out(null, "before");
        // with forkCount=0 and skipAfterFailureCount, a failure tells the listener to skip the rest
        listener.testExecutionSkippedByUser();
        listener.testSetStarting(classA);
        listener.testStarting(testA);
        listener.testSucceeded(testA);
        listener.testSetCompleted(classA);

        assertThat(stdOutPerTest).containsEntry("a", "before" + NL);
    }

    @Test
    void duplicateResultDoesNotTurnAFailureIntoAFlake() {
        SimpleReportEntry classA = entry(1L << 32, "pkg.ATest", null);
        SimpleReportEntry testA = entry((1L << 32) | 1, "pkg.ATest", "a");

        listener.testSetStarting(classA);
        listener.testStarting(testA);
        listener.testFailed(testA);
        // a second result for the same execution, like a duplicate event from the fork
        listener.testSucceeded(testA);
        listener.testSetCompleted(classA);

        assertThat(resultTypes()).containsExactly(FAILURE);
        assertThat(getTestResultType(resultTypes(), 1)).isEqualTo(TestResultType.FAILURE);
        verify(statisticsReporter, never()).testSucceeded(any());
        verify(logger).warning(anyString());
    }

    @Test
    void duplicateResultLeavesTheClassOutputAlone() {
        SimpleReportEntry classA = entry(1L << 32, "pkg.ATest", null);
        SimpleReportEntry testA = entry((1L << 32) | 1, "pkg.ATest", "a");
        SimpleReportEntry testB = entry((1L << 32) | 2, "pkg.ATest", "b");

        listener.testSetStarting(classA);
        listener.testStarting(testA);
        listener.testError(testA);
        out(classA, "before-b");
        // duplicates of any kind must not take what the class printed for its next test
        listener.testError(testA);
        listener.testSkipped(testA);
        listener.testStarting(testB);
        out(testB, "b");
        listener.testSucceeded(testB);
        listener.testSetCompleted(classA);

        assertThat(resultTypes()).containsExactly(ERROR, SUCCESS);
        assertThat(stdOutPerTest).containsEntry("b", "before-b" + NL + "b" + NL);
        verify(logger, times(2)).warning(anyString());
    }

    @Test
    void rerunOfAFailedTestKeepsBothResults() {
        SimpleReportEntry classA = entry(1L << 32, "pkg.ATest", null);
        SimpleReportEntry testA = entry((1L << 32) | 1, "pkg.ATest", "a");

        listener.testSetStarting(classA);
        listener.testStarting(testA);
        listener.testFailed(testA);
        listener.testSetCompleted(classA);
        // the rerun reports the failed test under the same run id
        listener.testSetStarting(classA);
        listener.testStarting(testA);
        listener.testSucceeded(testA);
        listener.testSetCompleted(classA);

        assertThat(resultTypes()).containsExactly(FAILURE, SUCCESS);
        assertThat(getTestResultType(resultTypes(), 1)).isEqualTo(TestResultType.FLAKE);
        verify(logger, never()).warning(anyString());
    }

    @Test
    void rerunStartingBeforeTheClassCompletesKeepsBothResults() {
        SimpleReportEntry classA = entry(1L << 32, "pkg.ATest", null);
        SimpleReportEntry testA = entry((1L << 32) | 1, "pkg.ATest", "a");

        listener.testSetStarting(classA);
        listener.testStarting(testA);
        listener.testFailed(testA);
        // the test starts again under the same run id while its class is still running
        listener.testStarting(testA);
        listener.testSucceeded(testA);
        listener.testSetCompleted(classA);

        assertThat(resultTypes()).containsExactly(FAILURE, SUCCESS);
        assertThat(getTestResultType(resultTypes(), 1)).isEqualTo(TestResultType.FLAKE);
        verify(logger, never()).warning(anyString());
    }

    @Test
    void resultAfterTheClassCompletedIsKept() {
        SimpleReportEntry classA = entry(1L << 32, "pkg.ATest", null);
        SimpleReportEntry testA = entry((1L << 32) | 1, "pkg.ATest", "a");

        listener.testSetStarting(classA);
        listener.testStarting(testA);
        listener.testFailed(testA);
        listener.testSetCompleted(classA);
        // the class forgot the test when it completed, so a late result without a new start counts again
        listener.testSucceeded(testA);

        verify(statisticsReporter).testSucceeded(testA);
        verify(logger, never()).warning(anyString());
    }

    @Test
    void anotherTestWithTheSameRunIdKeepsItsResult() {
        SimpleReportEntry classA = entry(1L << 32, "pkg.ATest", null);
        SimpleReportEntry testA = entry((1L << 32) | 1, "pkg.ATest", "a");
        // a container reported under its own name can be given the same run id as a test
        SimpleReportEntry container =
                entry((1L << 32) | 1, "pkg.ATest", "[engine:junit-jupiter]/[class:pkg.ATest]/[method:a()]");
        SimpleReportEntry testB = entry((1L << 32) | 2, "pkg.ATest", "b");

        listener.testSetStarting(classA);
        listener.testStarting(testA);
        listener.testFailed(testA);
        out(classA, "container");
        listener.testError(container);
        listener.testStarting(testB);
        out(testB, "b");
        listener.testSucceeded(testB);
        listener.testSetCompleted(classA);

        assertThat(resultTypes()).containsExactly(FAILURE, ERROR, SUCCESS);
        assertThat(stdOutPerTest)
                .containsEntry(container.getName(), "container" + NL)
                .containsEntry("b", "b" + NL);
        verify(statisticsReporter).testError(container);
        verify(logger, never()).warning(anyString());
    }

    private TestSetRunListener newListener(
            StatelessTestsetInfoFileReportEventListener<WrappedReportEntry, TestSetStats> fileReporter) {
        StatelessTestsetInfoConsoleReportEventListener<WrappedReportEntry, TestSetStats> consoleReporter =
                mock(StatelessTestsetInfoConsoleReportEventListener.class);
        when(consoleReporter.getConsoleLogger()).thenReturn(logger);
        return new TestSetRunListener(
                consoleReporter,
                fileReporter,
                (testSet, stats) -> {
                    for (WrappedReportEntry test : stats.getReportEntries()) {
                        stdOutPerTest.put(test.getName(), read(test.getStdout()));
                        stdErrPerTest.put(test.getName(), read(test.getStdErr()));
                    }
                },
                mock(ConsoleOutputReportEventListener.class),
                statisticsReporter,
                false,
                false,
                false,
                new Object(),
                true);
    }

    private List<ReportEntryType> resultTypes() {
        List<ReportEntryType> types = new ArrayList<>();
        listener.getTestMethodStats().forEach(stats -> types.add(stats.getResultType()));
        return types;
    }

    private void out(SimpleReportEntry test, String line) {
        Long testRunId = test == null ? null : test.getTestRunId();
        listener.writeTestOutput(new TestOutputReportEntry(line, true, true, NORMAL_RUN, testRunId));
    }

    private void err(SimpleReportEntry test, String line) {
        listener.writeTestOutput(new TestOutputReportEntry(line, false, true, NORMAL_RUN, test.getTestRunId()));
    }

    private static SimpleReportEntry entry(long testRunId, String className, String methodName) {
        return new SimpleReportEntry(NORMAL_RUN, testRunId, className, null, methodName, null);
    }

    private static String read(Utf8RecodingDeferredFileOutputStream stream) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            stream.writeTo(bytes);
            return new String(bytes.toByteArray(), UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
