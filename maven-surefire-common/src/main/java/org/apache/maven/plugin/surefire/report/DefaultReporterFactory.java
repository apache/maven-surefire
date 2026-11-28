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

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;

import org.apache.maven.plugin.surefire.StartupReportConfiguration;
import org.apache.maven.plugin.surefire.log.api.ConsoleLogger;
import org.apache.maven.plugin.surefire.log.api.Level;
import org.apache.maven.plugin.surefire.runorder.StatisticsReporter;
import org.apache.maven.surefire.api.report.ReporterFactory;
import org.apache.maven.surefire.api.report.StackTraceWriter;
import org.apache.maven.surefire.api.report.TestOutputReportEntry;
import org.apache.maven.surefire.api.report.TestReportListener;
import org.apache.maven.surefire.api.suite.RunResult;
import org.apache.maven.surefire.extensions.ConsoleOutputReportEventListener;
import org.apache.maven.surefire.extensions.StatelessReportEventListener;
import org.apache.maven.surefire.extensions.StatelessTestsetInfoConsoleReportEventListener;
import org.apache.maven.surefire.extensions.StatelessTestsetInfoFileReportEventListener;
import org.apache.maven.surefire.report.RunStatistics;
import org.apache.maven.surefire.shared.lang3.StringUtils;
import org.apache.maven.surefire.shared.utils.logging.MessageBuilder;

import static org.apache.maven.plugin.surefire.log.api.Level.resolveLevel;
import static org.apache.maven.plugin.surefire.report.ConsoleReporter.PLAIN;
import static org.apache.maven.plugin.surefire.report.DefaultReporterFactory.TestResultType.ERROR;
import static org.apache.maven.plugin.surefire.report.DefaultReporterFactory.TestResultType.FAILURE;
import static org.apache.maven.plugin.surefire.report.DefaultReporterFactory.TestResultType.FLAKE;
import static org.apache.maven.plugin.surefire.report.DefaultReporterFactory.TestResultType.SKIPPED;
import static org.apache.maven.plugin.surefire.report.DefaultReporterFactory.TestResultType.SUCCESS;
import static org.apache.maven.plugin.surefire.report.DefaultReporterFactory.TestResultType.UNKNOWN;
import static org.apache.maven.plugin.surefire.report.ReportEntryType.ERROR;
import static org.apache.maven.plugin.surefire.report.ReportEntryType.FAILURE;
import static org.apache.maven.plugin.surefire.report.ReportEntryType.SUCCESS;
import static org.apache.maven.surefire.api.util.internal.ObjectUtils.useNonNull;
import static org.apache.maven.surefire.shared.utils.logging.MessageUtils.buffer;

/**
 * Provides reporting modules on the plugin side.
 * <br>
 * Keeps a centralized count of test run results.
 *
 * @author Kristian Rosenvold
 */
public class DefaultReporterFactory implements ReporterFactory, ReportsMerger {
    private final Collection<TestSetRunListener> listeners = new ConcurrentLinkedQueue<>();
    private final StartupReportConfiguration reportConfiguration;
    private final ConsoleLogger consoleLogger;
    private final Integer forkNumber;

    private RunStatistics globalStats = new RunStatistics();

    // from test identity -> statistics about all the runs for success tests
    private Map<TestMethodKey, List<TestMethodStats>> successTests;

    // from test identity -> statistics about all the runs for flaky tests
    private Map<TestMethodKey, List<TestMethodStats>> flakyTests;

    // from test identity -> statistics about all the runs for failed tests
    private Map<TestMethodKey, List<TestMethodStats>> failedTests;

    // from test identity -> statistics about all the runs for error tests
    private Map<TestMethodKey, List<TestMethodStats>> errorTests;

    public DefaultReporterFactory(StartupReportConfiguration reportConfiguration, ConsoleLogger consoleLogger) {
        this(reportConfiguration, consoleLogger, null);
    }

    public DefaultReporterFactory(
            StartupReportConfiguration reportConfiguration, ConsoleLogger consoleLogger, Integer forkNumber) {
        this.reportConfiguration = reportConfiguration;
        this.consoleLogger = consoleLogger;
        this.forkNumber = forkNumber;
    }

    @Override
    public TestReportListener<TestOutputReportEntry> createTestReportListener() {
        TestSetRunListener testSetRunListener = new TestSetRunListener(
                createConsoleReporter(),
                createFileReporter(),
                createSimpleXMLReporter(),
                createConsoleOutputReceiver(),
                createStatisticsReporter(),
                reportConfiguration.isTrimStackTrace(),
                PLAIN.equals(reportConfiguration.getReportFormat()),
                reportConfiguration.isBriefOrPlainFormat(),
                consoleLogger,
                reportConfiguration.getReporterFactoryOptions().isStatPerSourceName());
        addListener(testSetRunListener);
        return testSetRunListener;
    }

    @Override
    public File getReportsDirectory() {
        return reportConfiguration.getReportsDirectory();
    }

    private StatelessTestsetInfoConsoleReportEventListener<WrappedReportEntry, TestSetStats> createConsoleReporter() {
        StatelessTestsetInfoConsoleReportEventListener<WrappedReportEntry, TestSetStats> consoleReporter =
                reportConfiguration.instantiateConsoleReporter(consoleLogger);
        return useNonNull(consoleReporter, NullConsoleReporter.INSTANCE);
    }

    private StatelessTestsetInfoFileReportEventListener<WrappedReportEntry, TestSetStats> createFileReporter() {
        StatelessTestsetInfoFileReportEventListener<WrappedReportEntry, TestSetStats> fileReporter =
                reportConfiguration.instantiateFileReporter(forkNumber);
        return useNonNull(fileReporter, NullFileReporter.INSTANCE);
    }

    private StatelessReportEventListener<WrappedReportEntry, TestSetStats> createSimpleXMLReporter() {
        StatelessReportEventListener<WrappedReportEntry, TestSetStats> xmlReporter =
                reportConfiguration.instantiateStatelessXmlReporter(forkNumber);
        return useNonNull(xmlReporter, NullStatelessXmlReporter.INSTANCE);
    }

    private ConsoleOutputReportEventListener createConsoleOutputReceiver() {
        ConsoleOutputReportEventListener outputReporter =
                reportConfiguration.instantiateConsoleOutputFileReporter(forkNumber);
        return useNonNull(outputReporter, NullConsoleOutputReceiver.INSTANCE);
    }

    private StatisticsReporter createStatisticsReporter() {
        StatisticsReporter statisticsReporter = reportConfiguration.getStatisticsReporter();
        return useNonNull(statisticsReporter, NullStatisticsReporter.INSTANCE);
    }

    @Override
    public void mergeFromOtherFactories(Collection<DefaultReporterFactory> factories) {
        for (DefaultReporterFactory factory : factories) {
            listeners.addAll(factory.listeners);
        }
    }

    final void addListener(TestSetRunListener listener) {
        listeners.add(listener);
    }

    @Override
    public RunResult close() {
        mergeTestHistoryResult();
        runCompleted();
        for (TestSetRunListener listener : listeners) {
            listener.close();
        }
        try {
            createStatisticsReporter().runCompleted();
        } catch (RuntimeException e) {
            // the file only helps runOrder=balanced/failedfirst, not worth failing the build or skipping the cleanup
            consoleLogger.warning("Could not write the run order statistics file "
                    + reportConfiguration.getStatisticsFile() + ": " + e.getMessage());
        }
        return globalStats.getRunResult();
    }

    @Override
    public void runStarting() {
        if (reportConfiguration.isPrintSummary()) {
            log("");
            log("-------------------------------------------------------");
            log(" T E S T S");
            log("-------------------------------------------------------");
        }
    }

    private void runCompleted() {
        if (reportConfiguration.isPrintSummary()) {
            log("");
            log("Results:");
            log("");
        }
        boolean printedFailures = printTestFailures(TestResultType.FAILURE);
        boolean printedErrors = printTestFailures(TestResultType.ERROR);
        boolean printedFlakes = printTestFailures(TestResultType.FLAKE);
        if (reportConfiguration.isPrintSummary()) {
            if (printedFailures | printedErrors | printedFlakes) {
                log("");
            }
            boolean hasSuccessful = globalStats.getCompletedCount() > 0;
            boolean hasSkipped = globalStats.getSkipped() > 0;
            log(globalStats.getSummary(), hasSuccessful, printedFailures, printedErrors, hasSkipped, printedFlakes);
            log("");
        }
    }

    public RunStatistics getGlobalRunStatistics() {
        mergeTestHistoryResult();
        return globalStats;
    }

    /**
     * Get the result of a test based on all its runs. If it has success and failures/errors, then it is a flake;
     * if it only has errors or failures, then count its result based on its first run.
     *
     * @param reportEntries the list of test run report type for a given test
     * @param rerunFailingTestsCount configured rerun count for failing tests
     * @return the type of test result
     */
    // Use default visibility for testing
    static TestResultType getTestResultType(List<ReportEntryType> reportEntries, int rerunFailingTestsCount) {
        if (reportEntries == null || reportEntries.isEmpty()) {
            return UNKNOWN;
        }

        boolean seenSuccess = false, seenFailure = false, seenError = false;
        for (ReportEntryType resultType : reportEntries) {
            if (resultType == ReportEntryType.SUCCESS) {
                seenSuccess = true;
            } else if (resultType == ReportEntryType.FAILURE) {
                seenFailure = true;
            } else if (resultType == ReportEntryType.ERROR) {
                seenError = true;
            }
        }

        if (seenFailure || seenError) {
            if (seenSuccess && rerunFailingTestsCount > 0) {
                return TestResultType.FLAKE;
            } else {
                return seenError ? TestResultType.ERROR : TestResultType.FAILURE;
            }
        } else if (seenSuccess) {
            return TestResultType.SUCCESS;
        } else {
            return SKIPPED;
        }
    }

    /**
     * Merge all the TestMethodStats in each TestRunListeners and put results into flakyTests, failedTests and
     * errorTests, indexed by test class and method name. Update globalStatistics based on the result of the merge.
     */
    private void mergeTestHistoryResult() {
        globalStats = new RunStatistics();
        successTests = new TreeMap<>();
        flakyTests = new TreeMap<>();
        failedTests = new TreeMap<>();
        errorTests = new TreeMap<>();

        Map<TestMethodKey, List<TestMethodStats>> mergedTestHistoryResult = new HashMap<>();
        // Merge all the stats for tests from listeners
        for (TestSetRunListener listener : listeners) {
            for (TestMethodStats methodStats : listener.getTestMethodStats()) {
                TestMethodKey testMethodKey = methodStats.getTestMethodKey();
                List<TestMethodStats> currentMethodStats = mergedTestHistoryResult.get(testMethodKey);
                if (currentMethodStats == null) {
                    currentMethodStats = new ArrayList<>();
                    currentMethodStats.add(methodStats);
                    mergedTestHistoryResult.put(testMethodKey, currentMethodStats);
                } else {
                    currentMethodStats.add(methodStats);
                }
            }
        }

        // Update globalStatistics by iterating through mergedTestHistoryResult
        int completedCount = 0, skipped = 0;
        Map<String, List<TestMethodStats>> beforeAllFailures = new HashMap<>();

        for (Map.Entry<TestMethodKey, List<TestMethodStats>> entry : mergedTestHistoryResult.entrySet()) {
            List<TestMethodStats> testMethodStats = entry.getValue();
            TestMethodKey testMethodKey = entry.getKey();
            String testClassMethodName = testMethodKey.getTestClassMethodName();

            // Handle @BeforeAll failures (null, empty, ends with ".null" or ".initializationError" method names).
            // Do NOT include ".executionError" (AfterAll/AfterClass) — those stay as real errors (#3412).
            // But only if they actually failed (ERROR or FAILURE), not if they were skipped
            if ((StringUtils.isBlank(testClassMethodName)
                            || testClassMethodName.endsWith(".null")
                            || testClassMethodName.endsWith(".initializationError"))
                    && (testClassMethodName == null || !testClassMethodName.contains("$"))) {

                // Extract class name from the test class method name
                String className = extractClassNameFromMethodName(testClassMethodName);
                // A nested class is reported under its outer class, so group by the class that really failed
                Map<String, List<TestMethodStats>> statsPerClass = new LinkedHashMap<>();
                for (TestMethodStats methodStats : testMethodStats) {
                    String failedClass = methodStats.getSourceQualifiedName();
                    statsPerClass
                            .computeIfAbsent(failedClass == null ? className : failedClass, k -> new ArrayList<>())
                            .add(methodStats);
                }
                List<TestMethodStats> notFailed = new ArrayList<>();
                for (Map.Entry<String, List<TestMethodStats>> classStats : statsPerClass.entrySet()) {
                    // Check if this is actually a failure/error (not skipped or success)
                    boolean isActualFailure = classStats.getValue().stream()
                            .anyMatch(stat -> stat.getResultType() == ReportEntryType.ERROR
                                    || stat.getResultType() == ReportEntryType.FAILURE);
                    if (!isActualFailure) {
                        notFailed.addAll(classStats.getValue());
                    } else if (className != null) {
                        beforeAllFailures
                                .computeIfAbsent(classStats.getKey(), k -> new ArrayList<>())
                                .addAll(classStats.getValue());
                    }
                }
                // Skip normal processing of @BeforeAll failures because it needs special care.
                // A class that was only skipped or passed, like by an assumption, falls through to normal processing.
                if (notFailed.isEmpty()) {
                    continue;
                }
                testMethodStats = notFailed;
            }

            completedCount++;

            List<ReportEntryType> resultTypes = new ArrayList<>();
            for (TestMethodStats methodStats : testMethodStats) {
                resultTypes.add(methodStats.getResultType());
            }

            switch (getTestResultType(resultTypes, reportConfiguration.getRerunFailingTestsCount())) {
                case SUCCESS:
                    // If there are multiple successful runs of the same test, count all of them
                    int successCount = 0;
                    for (ReportEntryType type : resultTypes) {
                        if (type == ReportEntryType.SUCCESS) {
                            successCount++;
                        }
                    }
                    completedCount += successCount - 1;
                    successTests.put(testMethodKey, testMethodStats);
                    break;
                case SKIPPED:
                    skipped++;
                    break;
                case FLAKE:
                    flakyTests.put(testMethodKey, testMethodStats);
                    break;
                case FAILURE:
                    failedTests.put(testMethodKey, testMethodStats);
                    break;
                case ERROR:
                    errorTests.put(testMethodKey, testMethodStats);
                    break;
                default:
                    throw new IllegalStateException("Get unknown test result type");
            }
        }

        // Loop over all passing tests and find those that are passed flakes for beforeAll failures.
        // A flaky test passed too, but only its passing runs go into the beforeAll history.
        Map<TestMethodKey, List<TestMethodStats>> passedTests = new TreeMap<>(successTests);
        passedTests.putAll(flakyTests);
        for (Map.Entry<TestMethodKey, List<TestMethodStats>> entry : passedTests.entrySet()) {
            List<TestMethodStats> testMethodStats = new ArrayList<>(entry.getValue());
            testMethodStats.removeIf(stats -> stats.getResultType() != ReportEntryType.SUCCESS);
            // If current test belong to class that failed during beforeAll store that info to proper log info
            String className = reportClassOf(testMethodStats.get(0));
            String qualifiedName = testMethodStats.get(0).getSourceQualifiedName();
            for (Map.Entry<String, List<TestMethodStats>> failure : beforeAllFailures.entrySet()) {
                // all the failures of one class are reported under the same class name
                String failedReportClass = reportClassOf(failure.getValue().get(0));
                if (passedAfterBeforeAllFailure(failure.getKey(), failedReportClass, qualifiedName, className)) {
                    failure.getValue().addAll(testMethodStats);
                }
            }
        }

        // Process @BeforeAll failures after we know which classes have successful tests
        for (Map.Entry<String, List<TestMethodStats>> entry : beforeAllFailures.entrySet()) {
            String failedClass = entry.getKey();
            List<TestMethodStats> testMethodStats = entry.getValue();
            TestMethodKey classNameKey = new TestMethodKey(failedClass + ".<beforeAll>", null);

            if (reportConfiguration.getRerunFailingTestsCount() > 0
                    && testMethodStats.stream()
                            .anyMatch(methodStats -> methodStats.getTestClassMethodName() != null
                                    && !methodStats.getTestClassMethodName().isEmpty()
                                    && methodStats.getResultType().equals(ReportEntryType.SUCCESS))) {
                flakyTests.put(classNameKey, testMethodStats);
            } else {
                errorTests.put(classNameKey, testMethodStats);
                completedCount++;
            }
        }

        globalStats.set(completedCount, errorTests.size(), failedTests.size(), skipped, flakyTests.size());
    }

    /**
     * Print failed tests and flaked tests. A test is considered as a failed test if it failed/got an error with
     * all the runs. If a test passes in ever of the reruns, it will be count as a flaked test.
     *
     * @param type   the type of results to be printed, could be error, failure or flake
     * @return {@code true} if printed some lines
     */
    // Use default visibility for testing
    boolean printTestFailures(TestResultType type) {
        final Map<TestMethodKey, List<TestMethodStats>> testStats;
        final Level level;
        switch (type) {
            case FAILURE:
                testStats = failedTests;
                level = Level.FAILURE;
                break;
            case ERROR:
                testStats = errorTests;
                level = Level.FAILURE;
                break;
            case FLAKE:
                testStats = flakyTests;
                level = Level.UNSTABLE;
                break;
            default:
                return false;
        }

        boolean printed = false;
        if (!testStats.isEmpty()) {
            log(type.getLogPrefix(), level);
            printed = true;
        }

        for (Map.Entry<TestMethodKey, List<TestMethodStats>> entry : testStats.entrySet()) {
            List<TestMethodStats> testMethodStats = entry.getValue();
            if (testMethodStats.size() == 1) {
                // No rerun, follow the original output format
                failure("  " + testMethodStats.get(0).getStackTraceWriter().smartTrimmedStackTrace());
            } else {
                log(entry.getKey().getTestClassMethodName(), level);
                for (int i = 0; i < testMethodStats.size(); i++) {
                    StackTraceWriter failureStackTrace = testMethodStats.get(i).getStackTraceWriter();
                    if (failureStackTrace == null) {
                        success("  Run " + (i + 1) + ": PASS");
                    } else {
                        failure("  Run " + (i + 1) + ": " + failureStackTrace.smartTrimmedStackTrace());
                    }
                }
                log("");
            }
        }
        return printed;
    }

    /**
     * Whether a passing test shows that a class whose {@code @BeforeAll} failed got through it on a rerun.
     *
     * @param failedClass qualified name of the class whose {@code @BeforeAll} failed, {@code null} if unknown
     * @param failedReportClass class name the failure is reported under
     * @param passedClass qualified name of the class of the passing test, {@code null} if unknown
     * @param passedReportClass class name the passing test is reported under
     */
    static boolean passedAfterBeforeAllFailure(
            String failedClass, String failedReportClass, String passedClass, String passedReportClass) {
        if (failedReportClass == null || !failedReportClass.equals(passedReportClass)) {
            return false;
        }
        // A top-level class, or no qualified name: any test reported under the same class counts
        if (failedClass == null || failedClass.equals(failedReportClass)) {
            return true;
        }
        // A nested class is reported under its outer class. Only its own tests, or the tests of
        // classes nested in it, show that its @BeforeAll passed. A passing outer test doesn't, nor does
        // a test with no class, like a dynamic test with a classpath: source.
        return passedClass != null && (passedClass.equals(failedClass) || passedClass.startsWith(failedClass + '$'));
    }

    /**
     * The class a test is reported under. Taken from the provider when known, a test name can hold a dot.
     */
    private static String reportClassOf(TestMethodStats stats) {
        String sourceName = stats.getSourceName();
        return sourceName != null ? sourceName : extractClassNameFromMethodName(stats.getTestClassMethodName());
    }

    /**
     * Extract class name from test class method name like "com.example.TestClass.methodName"
     */
    private static String extractClassNameFromMethodName(String testClassMethodName) {
        if (StringUtils.isBlank(testClassMethodName)) {
            return null;
        }
        int lastDotIndex = testClassMethodName.lastIndexOf('.');
        if (lastDotIndex > 0) {
            return testClassMethodName.substring(0, lastDotIndex);
        }
        return null;
    }

    /**
     * Extract class name from stack trace when method name is null (e.g., @BeforeAll failures)
     */
    private static String extractClassNameFromStackTrace(TestMethodStats stats) {
        if (stats.getStackTraceWriter() == null) {
            return null;
        }
        String stackTrace = stats.getStackTraceWriter().smartTrimmedStackTrace();
        if (stackTrace == null || stackTrace.isEmpty()) {
            return null;
        }

        // Strip everything after the first whitespace character
        int firstWhitespace = stackTrace.indexOf(' ');
        if (firstWhitespace > 0) {
            stackTrace = stackTrace.substring(0, firstWhitespace);
        }

        return extractClassNameFromMethodName(stackTrace);
    }

    // Describe the result of a given test
    enum TestResultType {
        ERROR("Errors: "),
        FAILURE("Failures: "),
        FLAKE("Flakes: "),
        SUCCESS("Success: "),
        SKIPPED("Skipped: "),
        UNKNOWN("Unknown: ");

        private final String logPrefix;

        TestResultType(String logPrefix) {
            this.logPrefix = logPrefix;
        }

        public String getLogPrefix() {
            return logPrefix;
        }
    }

    private void log(String s, boolean success, boolean failures, boolean errors, boolean skipped, boolean flakes) {
        Level level = resolveLevel(success, failures, errors, skipped, flakes);
        log(s, level);
    }

    private void log(String s, Level level) {
        switch (level) {
            case FAILURE:
                failure(s);
                break;
            case UNSTABLE:
                warning(s);
                break;
            case SUCCESS:
                success(s);
                break;
            default:
                info(s);
        }
    }

    private void log(String s) {
        consoleLogger.info(s);
    }

    private void info(String s) {
        MessageBuilder builder = buffer();
        consoleLogger.info(builder.a(s).toString());
    }

    private void warning(String s) {
        MessageBuilder builder = buffer();
        consoleLogger.warning(builder.warning(s).toString());
    }

    private void success(String s) {
        MessageBuilder builder = buffer();
        consoleLogger.info(builder.success(s).toString());
    }

    private void failure(String s) {
        MessageBuilder builder = buffer();
        consoleLogger.error(builder.failure(s).toString());
    }
}
