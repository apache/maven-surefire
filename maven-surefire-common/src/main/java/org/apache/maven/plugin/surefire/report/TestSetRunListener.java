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

import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentMap;

import org.apache.maven.plugin.surefire.runorder.StatisticsReporter;
import org.apache.maven.surefire.api.report.ReportEntry;
import org.apache.maven.surefire.api.report.TestOutputReportEntry;
import org.apache.maven.surefire.api.report.TestReportListener;
import org.apache.maven.surefire.api.report.TestSetReportEntry;
import org.apache.maven.surefire.extensions.ConsoleOutputReportEventListener;
import org.apache.maven.surefire.extensions.StatelessReportEventListener;
import org.apache.maven.surefire.extensions.StatelessTestsetInfoConsoleReportEventListener;
import org.apache.maven.surefire.extensions.StatelessTestsetInfoFileReportEventListener;

import static org.apache.maven.plugin.surefire.report.ReportEntryType.ERROR;
import static org.apache.maven.plugin.surefire.report.ReportEntryType.FAILURE;
import static org.apache.maven.plugin.surefire.report.ReportEntryType.SKIPPED;
import static org.apache.maven.plugin.surefire.report.ReportEntryType.SUCCESS;

/**
 * Reports data for a single test set.
 * <br>
 *
 * @author Kristian Rosenvold
 */
public class TestSetRunListener implements TestReportListener<TestOutputReportEntry> {
    private final Queue<TestMethodStats> testMethodStats = new ConcurrentLinkedQueue<>();

    /**
     * Will be used only if report entry have a sourceName other than that #currentTestSetStats will be used
     * it looks some provider doesn't provide enough information so we assume to use previous technique
     * class field (this is definitely hackish)
     */
    private final ConcurrentMap<String, TestSetStats> detailsPerSource = new ConcurrentHashMap<>();

    private final TestSetStats currentTestSetStats;

    private final ConsoleOutputReportEventListener testOutputReceiver;

    private final boolean briefOrPlainFormat;

    private final StatelessReportEventListener<WrappedReportEntry, TestSetStats> simpleXMLReporter;

    private final StatelessTestsetInfoConsoleReportEventListener<WrappedReportEntry, TestSetStats> consoleReporter;

    private final StatelessTestsetInfoFileReportEventListener<WrappedReportEntry, TestSetStats> fileReporter;

    private final StatisticsReporter statisticsReporter;

    private final Object lock;

    private final boolean trimStackTrace;

    private final boolean isPlainFormat;

    private final boolean statPerSourceName;

    private Utf8RecodingDeferredFileOutputStream testStdOut = initDeferred("stdout");

    private Utf8RecodingDeferredFileOutputStream testStdErr = initDeferred("stderr");

    /**
     * Output of the tests running now, by test run id, in the order they started. Test classes can run in parallel
     * in one fork, so each test gets its own buffers. Guarded by {@link #lock}.
     */
    private final Map<Long, TestOutput> runningTestsOutput = new LinkedHashMap<>();

    /**
     * What each test class running now printed outside its tests, like in {@code @BeforeAll}, in the order the classes
     * started. Its next test takes it. Output printed while no class runs goes to {@link #testStdOut} and
     * {@link #testStdErr}. Guarded by {@link #lock}.
     */
    private final Map<String, TestOutput> classOutput = new LinkedHashMap<>();

    /**
     * The test class of each run id, the class's own id and the ids of its tests, until the class completes.
     * Guarded by {@link #lock}.
     */
    private final Map<Long, String> classOfRunId = new HashMap<>();

    /**
     * The tests that started and got their result, by run id, until their class completes. Another result for the same
     * test and run id without a new start, like a duplicate event, is ignored: it could turn a failure into a flake.
     * A rerun starts the test again, which gives it new buffers, so its result is kept. Guarded by {@link #lock}.
     */
    private final Map<Long, String> finishedTests = new HashMap<>();

    @SuppressWarnings("checkstyle:parameternumber")
    public TestSetRunListener(
            StatelessTestsetInfoConsoleReportEventListener<WrappedReportEntry, TestSetStats> consoleReporter,
            StatelessTestsetInfoFileReportEventListener<WrappedReportEntry, TestSetStats> fileReporter,
            StatelessReportEventListener<WrappedReportEntry, TestSetStats> simpleXMLReporter,
            ConsoleOutputReportEventListener testOutputReceiver,
            StatisticsReporter statisticsReporter,
            boolean trimStackTrace,
            boolean isPlainFormat,
            boolean briefOrPlainFormat,
            Object lock,
            boolean statPerSourceName) {
        this.consoleReporter = consoleReporter;
        this.fileReporter = fileReporter;
        this.statisticsReporter = statisticsReporter;
        this.simpleXMLReporter = simpleXMLReporter;
        this.testOutputReceiver = testOutputReceiver;
        this.briefOrPlainFormat = briefOrPlainFormat;
        this.trimStackTrace = trimStackTrace;
        this.isPlainFormat = isPlainFormat;
        this.currentTestSetStats = new TestSetStats(trimStackTrace, isPlainFormat);
        this.lock = lock;
        this.statPerSourceName = statPerSourceName;
    }

    @Override
    public boolean isDebugEnabled() {
        return consoleReporter.getConsoleLogger().isDebugEnabled();
    }

    @Override
    public void debug(String message) {
        synchronized (lock) {
            consoleReporter.getConsoleLogger().debug(trimTrailingNewLine(message));
        }
    }

    @Override
    public boolean isInfoEnabled() {
        return consoleReporter.getConsoleLogger().isInfoEnabled();
    }

    @Override
    public void info(String message) {
        synchronized (lock) {
            consoleReporter.getConsoleLogger().info(trimTrailingNewLine(message));
        }
    }

    @Override
    public boolean isWarnEnabled() {
        return consoleReporter.getConsoleLogger().isWarnEnabled();
    }

    @Override
    public void warning(String message) {
        synchronized (lock) {
            consoleReporter.getConsoleLogger().warning(trimTrailingNewLine(message));
        }
    }

    @Override
    public boolean isErrorEnabled() {
        return consoleReporter.getConsoleLogger().isErrorEnabled();
    }

    @Override
    public void error(String message) {
        synchronized (lock) {
            consoleReporter.getConsoleLogger().error(trimTrailingNewLine(message));
        }
    }

    @Override
    public void error(String message, Throwable t) {
        synchronized (lock) {
            consoleReporter.getConsoleLogger().error(trimTrailingNewLine(message), t);
        }
    }

    @Override
    public void error(Throwable t) {
        synchronized (lock) {
            consoleReporter.getConsoleLogger().error(t);
        }
    }

    @Override
    public void writeTestOutput(TestOutputReportEntry reportEntry) {
        try {
            synchronized (lock) {
                TestOutput testOutput = outputOf(reportEntry.getTestRunId());
                Utf8RecodingDeferredFileOutputStream stream;
                if (testOutput == null) {
                    stream = reportEntry.isStdOut() ? testStdOut : testStdErr;
                } else {
                    stream = reportEntry.isStdOut() ? testOutput.stdOut : testOutput.stdErr;
                }
                stream.write(reportEntry.getLog(), reportEntry.isNewLine(), reportEntry.getStack());
                testOutputReceiver.writeTestOutput(reportEntry);
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private TestOutput outputOf(Long testRunId) {
        if (testRunId != null) {
            TestOutput testOutput = runningTestsOutput.get(testRunId);
            if (testOutput != null) {
                return testOutput;
            }
            // printed outside a test, in @BeforeAll or between two tests, the thread still has the id of the last one
            testOutput = classOutput.get(classOfRunId.get(testRunId));
            if (testOutput != null) {
                return testOutput;
            }
        }
        // A thread the provider doesn't know, like a logger. The test or else the class that started last gets it,
        // so it isn't lost.
        TestOutput lastStarted = last(runningTestsOutput.values());
        return lastStarted == null ? last(classOutput.values()) : lastStarted;
    }

    private static TestOutput last(Collection<TestOutput> outputs) {
        TestOutput last = null;
        for (TestOutput output : outputs) {
            last = output;
        }
        return last;
    }

    /**
     * The test class running now that the test or class of {@code report} belongs to, or {@code null}.
     */
    private String classOf(ReportEntry report) {
        String className = report.getSourceName();
        if (classOutput.containsKey(className)) {
            return className;
        }
        return classOutput.size() == 1 ? classOutput.keySet().iterator().next() : null;
    }

    /**
     * Hands over what the class printed outside its tests, or the shared buffers when the class isn't known.
     * Called with {@link #lock} held.
     */
    private TestOutput takeClassOutput(String className) {
        return className == null ? takeSharedOutput() : classOutput.put(className, newOutput());
    }

    private TestSetStats getTestSetStats(ReportEntry report) {
        if (statPerSourceName) {
            return detailsPerSource.computeIfAbsent(
                    report.getSourceName(), s -> new TestSetStats(trimStackTrace, isPlainFormat));
        }
        return currentTestSetStats;
    }

    @Override
    public void testSetStarting(TestSetReportEntry report) {
        synchronized (lock) {
            String className = report.getSourceName();
            if (!classOutput.containsKey(className)) {
                // run alone, the class also gets what was printed before it started
                classOutput.put(className, classOutput.isEmpty() ? takeSharedOutput() : newOutput());
            }
            if (report.getTestRunId() != null) {
                classOfRunId.put(report.getTestRunId(), className);
            }
        }
        getTestSetStats(report).testSetStart();
        consoleReporter.testSetStarting(report);
        testOutputReceiver.testSetStarting(report);
    }

    @Override
    public void testSetCompleted(TestSetReportEntry report) {
        TestOutput output;
        synchronized (lock) {
            // taken under the lock, so a test starting now in another class can't get these buffers
            String className = classOf(report);
            output = className == null ? takeSharedOutput() : classOutput.remove(className);
            if (className != null) {
                finishedTests.keySet().removeIf(id -> className.equals(classOfRunId.get(id)));
                classOfRunId.values().removeIf(c -> c.equals(className));
            }
        }
        final WrappedReportEntry wrap = wrapTestSet(report, output);
        TestSetStats testSetStats = getTestSetStats(report);
        final List<String> testResults = briefOrPlainFormat ? testSetStats.getTestResults() : Collections.emptyList();
        fileReporter.testSetCompleted(wrap, testSetStats, testResults);
        simpleXMLReporter.testSetCompleted(wrap, testSetStats);
        statisticsReporter.testSetCompleted();
        consoleReporter.testSetCompleted(wrap, testSetStats, testResults);
        testOutputReceiver.testSetCompleted(wrap);
        consoleReporter.reset();

        wrap.getStdout().free();
        wrap.getStdErr().free();

        addTestMethodStats(report);
        testSetStats.reset();
    }

    // ----------------------------------------------------------------------
    // Test callback methods:
    // ----------------------------------------------------------------------

    @Override
    public void testStarting(ReportEntry report) {
        getTestSetStats(report).testStart();
        Long testRunId = report.getTestRunId();
        if (testRunId != null) {
            synchronized (lock) {
                String className = classOf(report);
                if (className != null) {
                    classOfRunId.put(testRunId, className);
                }
                // the test also gets what its class printed since the previous test, like the output of @BeforeAll
                runningTestsOutput.computeIfAbsent(testRunId, id -> takeClassOutput(className));
            }
        }
    }

    @Override
    public void testSucceeded(ReportEntry reportEntry) {
        WrappedReportEntry wrapped = wrap(reportEntry, SUCCESS);
        if (wrapped == null) {
            return;
        }
        getTestSetStats(reportEntry).testSucceeded(wrapped);
        statisticsReporter.testSucceeded(reportEntry);
        commit(wrapped);
    }

    @Override
    public void testError(ReportEntry reportEntry) {
        WrappedReportEntry wrapped = wrap(reportEntry, ERROR);
        if (wrapped == null) {
            return;
        }
        getTestSetStats(reportEntry).testError(wrapped);
        statisticsReporter.testError(reportEntry);
        commit(wrapped);
    }

    @Override
    public void testFailed(ReportEntry reportEntry) {
        WrappedReportEntry wrapped = wrap(reportEntry, FAILURE);
        if (wrapped == null) {
            return;
        }
        getTestSetStats(reportEntry).testFailure(wrapped);
        statisticsReporter.testFailed(reportEntry);
        commit(wrapped);
    }

    // ----------------------------------------------------------------------
    // Counters
    // ----------------------------------------------------------------------

    @Override
    public void testSkipped(ReportEntry reportEntry) {
        WrappedReportEntry wrapped = wrap(reportEntry, SKIPPED);
        if (wrapped == null) {
            return;
        }
        getTestSetStats(reportEntry).testSkipped(wrapped);
        statisticsReporter.testSkipped(reportEntry);
        commit(wrapped);
    }

    @Override
    public void testExecutionSkippedByUser() {
        // nothing to reset, each test has its own buffers
    }

    @Override
    public void testAssumptionFailure(ReportEntry report) {
        testSkipped(report);
    }

    /**
     * Wraps a result, or returns {@code null} for another result of a test that already got one since it started.
     */
    private WrappedReportEntry wrap(ReportEntry other, ReportEntryType reportEntryType) {
        int estimatedElapsed = 0;
        // Skipped tests don't call testStart, and thus fallback on current time
        long startTimestamp = System.currentTimeMillis();
        TestSetStats testSetStats = getTestSetStats(other);

        if (reportEntryType != SKIPPED) {
            Integer etime = other.getElapsed();
            estimatedElapsed = etime == null ? testSetStats.getElapsedSinceLastStart() : etime;
            startTimestamp = testSetStats.getTestStartAt();
        }

        TestOutput testOutput = takeOutput(other);
        if (testOutput == null) {
            warning("Ignoring another result for " + testName(other) + ", which already has one");
            return null;
        }
        return new WrappedReportEntry(
                other, reportEntryType, startTimestamp, estimatedElapsed, testOutput.stdOut, testOutput.stdErr);
    }

    /**
     * Takes the buffers of a finished test. A test that never started, like a skipped one, gets what its class
     * printed until now. Returns {@code null} if the test already got its result since it started: checking and
     * taking under one lock keeps two results of one test, even at the same time, from both being counted.
     */
    private TestOutput takeOutput(ReportEntry report) {
        synchronized (lock) {
            Long testRunId = report.getTestRunId();
            TestOutput testOutput = testRunId == null ? null : runningTestsOutput.remove(testRunId);
            if (testOutput != null) {
                // only tests of a known class are tracked, so that the class can forget them when it completes
                if (classOfRunId.get(testRunId) != null) {
                    finishedTests.put(testRunId, testName(report));
                }
                return testOutput;
            }
            // another test can share the run id, so it is a duplicate only if the reported test is the same as well
            if (testRunId != null && testName(report).equals(finishedTests.get(testRunId))) {
                // null means a duplicate to ignore: the buffers taken below are never null
                return null;
            }
            String className = classOf(report);
            if (testRunId != null && className != null) {
                // the thread keeps this id, so what it prints next, like in @AfterAll, stays with the class
                classOfRunId.put(testRunId, className);
            }
            return takeClassOutput(className);
        }
    }

    /**
     * The name the rerun history groups results by, together with the run id, like {@link TestMethodKey}.
     */
    private static String testName(ReportEntry report) {
        return report.getSourceName() + "." + report.getName();
    }

    /**
     * Hands over the shared buffers and starts new ones. Called with {@link #lock} held.
     */
    private TestOutput takeSharedOutput() {
        TestOutput testOutput = new TestOutput(testStdOut, testStdErr);
        testStdOut = initDeferred("stdout");
        testStdErr = initDeferred("stderr");
        return testOutput;
    }

    private static TestOutput newOutput() {
        return new TestOutput(initDeferred("stdout"), initDeferred("stderr"));
    }

    private static void commit(WrappedReportEntry wrapped) {
        wrapped.getStdout().commit();
        wrapped.getStdErr().commit();
    }

    private WrappedReportEntry wrapTestSet(TestSetReportEntry other, TestOutput output) {
        TestSetStats testSetStats = getTestSetStats(other);
        return new WrappedReportEntry(
                other,
                null,
                testSetStats.getTestSetStartAt(),
                other.getElapsed() != null ? other.getElapsed() : testSetStats.getElapsedSinceTestSetStart(),
                output.stdOut,
                output.stdErr,
                other.getSystemProperties());
    }

    public void close() {
        testOutputReceiver.close();
    }

    private void addTestMethodStats(TestSetReportEntry report) {
        for (WrappedReportEntry reportEntry : getTestSetStats(report).getReportEntries()) {
            TestMethodStats methodStats = new TestMethodStats(
                    reportEntry.getClassMethodName(),
                    reportEntry.getTestRunId(),
                    reportEntry.getReportEntryType(),
                    reportEntry.getStackTraceWriter(),
                    reportEntry.getSourceName(),
                    reportEntry.getOriginalSourceQualifiedName());
            testMethodStats.add(methodStats);
        }
    }

    public Queue<TestMethodStats> getTestMethodStats() {
        return testMethodStats;
    }

    private static String trimTrailingNewLine(final String message) {
        final int e = message == null ? 0 : lineBoundSymbolWidth(message);
        return message != null && e != 0 ? message.substring(0, message.length() - e) : message;
    }

    private static int lineBoundSymbolWidth(String message) {
        return message.endsWith("\r\n") ? 2 : (message.endsWith("\n") || message.endsWith("\r") ? 1 : 0);
    }

    private static Utf8RecodingDeferredFileOutputStream initDeferred(String channel) {
        return new Utf8RecodingDeferredFileOutputStream(channel);
    }

    private static final class TestOutput {
        private final Utf8RecodingDeferredFileOutputStream stdOut;

        private final Utf8RecodingDeferredFileOutputStream stdErr;

        TestOutput(Utf8RecodingDeferredFileOutputStream stdOut, Utf8RecodingDeferredFileOutputStream stdErr) {
            this.stdOut = stdOut;
            this.stdErr = stdErr;
        }
    }
}
