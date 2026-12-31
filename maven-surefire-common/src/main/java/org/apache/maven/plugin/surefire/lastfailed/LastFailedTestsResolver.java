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
package org.apache.maven.plugin.surefire.lastfailed;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.apache.maven.plugin.surefire.booterclient.ForkStarter;
import org.apache.maven.plugin.surefire.log.api.ConsoleLogger;
import org.apache.maven.plugins.surefire.report.ReportTestCase;
import org.apache.maven.plugins.surefire.report.ReportTestSuite;
import org.apache.maven.plugins.surefire.report.TestSuiteXmlParser;
import org.apache.maven.surefire.api.testset.ResolvedTest;
import org.apache.maven.surefire.api.testset.TestListResolver;

import static java.util.Collections.singletonList;
import static org.apache.maven.plugin.surefire.report.FileReporterUtils.stripIllegalFilenameChars;
import static org.apache.maven.surefire.api.testset.TestListResolver.toClassFileName;
import static org.apache.maven.surefire.shared.lang3.StringUtils.isBlank;

/**
 * Finds the tests to run again for {@code runLastFailed}, by reading the XML reports of the last run.
 * <br>
 * It picks the test methods that failed, and the classes that didn't finish because the last run stopped
 * early. When a class has to run whole, the classes of the failed methods run whole too, so no nested class is
 * left out. The result uses the {@code -Dtest} syntax and never goes beyond what the user asked for.
 */
public final class LastFailedTestsResolver {
    private static final String REPORT_PREFIX = "TEST-";

    private static final String REPORT_EXTENSION = ".xml";

    private final File reportsDirectory;

    private final RunInProgressMarker marker;

    private final String reportNameSuffix;

    private final boolean phrasedClassNames;

    private final boolean phrasedMethodNames;

    private final ConsoleLogger logger;

    /**
     * @param reportsDirectory where the last run wrote its {@code TEST-*.xml} files
     * @param marker tells us if the last run finished
     * @param reportNameSuffix the {@code reportNameSuffix} parameter, added to class names in the reports
     * @param phrasedClassNames the reports show display names instead of class names
     * @param phrasedMethodNames the reports show display names instead of method names
     * @param logger where to log
     */
    public LastFailedTestsResolver(
            File reportsDirectory,
            RunInProgressMarker marker,
            String reportNameSuffix,
            boolean phrasedClassNames,
            boolean phrasedMethodNames,
            ConsoleLogger logger) {
        this.reportsDirectory = reportsDirectory;
        this.marker = marker;
        this.reportNameSuffix = reportNameSuffix;
        this.phrasedClassNames = phrasedClassNames;
        this.phrasedMethodNames = phrasedMethodNames;
        this.logger = logger;
    }

    /**
     * @param scannedClasses the test classes this run would normally run
     * @param userFilter what the user asked for: {@code -Dtest}, includes and excludes
     * @return the tests to run
     */
    public LastFailedTests resolve(Collection<String> scannedClasses, TestListResolver userFilter) {
        if (phrasedClassNames) {
            logger.warning("runLastFailed can't map display names in the XML reports back to test classes"
                    + " (usePhrasedTestCaseClassName is on), running all tests.");
            return LastFailedTests.runAll();
        }

        Map<ReportTestSuite, String> suites = readReports();
        Set<String> unfinishedRunClasses = null;
        long unfinishedRunStart = 0;
        if (marker.exists()) {
            try {
                unfinishedRunStart = marker.getStartTime();
                unfinishedRunClasses = marker.readTestClasses();
            } catch (IOException e) {
                logger.warning("Could not read " + marker.getFile() + ": " + e.getMessage());
            }
        }

        if (suites.isEmpty() && unfinishedRunClasses == null) {
            logger.info("No reports from a previous run in " + reportsDirectory + ", running all tests.");
            return LastFailedTests.runAll();
        }

        Set<String> scannedTopLevelClasses = new HashSet<>();
        for (String scannedClass : scannedClasses) {
            scannedTopLevelClasses.add(topLevelClass(scannedClass));
        }

        // sorted, so the result is always the same
        Map<String, Set<String>> failedMethods = new TreeMap<>();
        Set<String> failedClasses = new TreeSet<>();
        Set<String> unfinishedClasses = new TreeSet<>();
        // the class whose report holds a failed method, e.g. OrderTest for OrderTest$Create
        Map<String, String> reportClasses = new HashMap<>();
        // with usePhrasedFileName, the report of a class that was not started has another name than its real one, so
        // it is still there after the class ran again
        Map<String, Long> newestReports = new HashMap<>();
        for (ReportTestSuite suite : suites.keySet()) {
            newestReports.merge(suite.getFullClassName(), suite.getLastModified(), Math::max);
        }
        for (Map.Entry<ReportTestSuite, String> report : suites.entrySet()) {
            String reportClass = report.getValue();
            for (ReportTestCase testCase : report.getKey().getTestCases()) {
                boolean notStarted = testCase.hasSkipped()
                        && ForkStarter.NOT_STARTED.equals(testCase.getFailureMessage())
                        && report.getKey().getLastModified() >= newestReports.get(testCase.getFullClassName());
                if (!testCase.hasFailure() && !testCase.hasError() && !notStarted) {
                    continue;
                }
                String className = toClassName(testCase.getFullClassName());
                if (className == null || !scannedTopLevelClasses.contains(topLevelClass(className))) {
                    // the class is gone, or this run doesn't include it
                    logger.debug("runLastFailed ignores " + testCase.getFullName() + ", not a test class of this run");
                    continue;
                }
                String methodName =
                        notStarted || phrasedMethodNames ? null : toMethodName(testCase.getName(), className);
                if (methodName == null) {
                    if (shouldRun(userFilter, className, reportClass, null)) {
                        (notStarted ? unfinishedClasses : failedClasses).add(className);
                    }
                } else if (shouldRun(userFilter, className, reportClass, methodName)) {
                    failedMethods
                            .computeIfAbsent(className, c -> new TreeSet<>())
                            .add(methodName);
                    reportClasses.put(className, reportClass);
                }
            }
        }

        if (unfinishedRunClasses != null) {
            Set<String> finishedTopLevelClasses = new HashSet<>();
            for (ReportTestSuite suite : suites.keySet()) {
                String className = toClassName(suite.getFullClassName());
                if (className != null && suite.getLastModified() >= unfinishedRunStart) {
                    finishedTopLevelClasses.add(topLevelClass(className));
                }
            }
            for (String className : unfinishedRunClasses) {
                String topLevelClass = topLevelClass(className);
                if (scannedTopLevelClasses.contains(topLevelClass)
                        && !finishedTopLevelClasses.contains(topLevelClass)
                        && userFilter.shouldRun(toClassFileName(className), null)) {
                    unfinishedClasses.add(className);
                }
            }
        }
        unfinishedClasses.removeAll(failedClasses);

        Set<String> wholeClasses = new TreeSet<>(failedClasses);
        wholeClasses.addAll(unfinishedClasses);

        List<String> tests = new ArrayList<>();
        for (String className : wholeClasses) {
            tests.addAll(wholeClassPatterns(className, userFilter));
        }
        // Naming a method turns on the fork's method filter. Before 3.7.1 it checked each test by its own class:
        // next to a class we run whole, it would leave out its @Nested classes, and the reports can't always tell
        // us those. So then we run the class of each failed method whole instead. Not when -Dtest names methods
        // itself, the filter is on in any case and we name the failed methods.
        boolean nameMethods = wholeClasses.isEmpty() || userFilter.hasMethodPatterns();
        Set<String> classesRunWhole = new HashSet<>(wholeClasses);
        int failedMethodCount = 0;
        for (Map.Entry<String, Set<String>> entry : failedMethods.entrySet()) {
            String className = entry.getKey();
            List<String> enclosingClasses = enclosingClasses(className, reportClasses.get(className));
            if (wholeClasses.contains(className)
                    || (!nameMethods && enclosingClasses.stream().anyMatch(wholeClasses::contains))) {
                // runs again with the class that failed or didn't finish
                continue;
            }
            failedMethodCount += entry.getValue().size();
            if (nameMethods) {
                tests.add(className + "#" + String.join("+", entry.getValue()));
            } else if (enclosingClasses.stream().noneMatch(classesRunWhole::contains)) {
                // sorted, so an enclosing class we run whole comes first
                tests.addAll(wholeClassPatterns(className, userFilter));
                classesRunWhole.add(className);
            }
        }

        if (tests.isEmpty()) {
            return LastFailedTests.nothing();
        }

        // keep the user's excludes
        for (ResolvedTest excluded : userFilter.getExcludedPatterns()) {
            String pattern = excluded.toString();
            if (!pattern.isEmpty()) {
                tests.add("!" + pattern);
            }
        }

        return LastFailedTests.some(
                String.join(",", tests), failedMethodCount, failedClasses.size(), unfinishedClasses.size());
    }

    /**
     * Stays inside the user's filter: with {@code -Dtest=FooTest#a} we run {@code FooTest#a},
     * not the whole {@code FooTest}.
     */
    private static List<String> wholeClassPatterns(String className, TestListResolver userFilter) {
        String classFile = toClassFileName(className);
        List<String> patterns = new ArrayList<>();
        for (ResolvedTest included : userFilter.getIncludedPatterns()) {
            if (included.matchAsInclusive(classFile, null)) {
                if (!included.hasTestMethodPattern() || included.isRegexTestMethodPattern()) {
                    // we can't mix a regex with our class name, so run the whole class
                    return singletonList(className);
                }
                patterns.add(className + "#" + included.getTestMethodPattern());
            }
        }
        return patterns.isEmpty() ? singletonList(className) : patterns;
    }

    /**
     * The report of {@code OrderTest} also holds the tests of its {@code @Nested} class {@code OrderTest$Create}.
     * {@code -Dtest=OrderTest} runs them too, also when another entry names a method. An exclude of the nested
     * class still counts, the next run gets it as well. So does an exclude of a class it sits in, unless
     * {@code -Dtest} names a method: then the fork only looks at the classes from the one {@code -Dtest} includes
     * down to the nested class, and the same is done here.
     *
     * @param reportClass the class whose report holds the test
     */
    private static boolean shouldRun(
            TestListResolver userFilter, String className, String reportClass, String methodName) {
        List<String> enclosingClasses = enclosingClasses(className, reportClass);
        if (userFilter.hasMethodPatterns()) {
            // the fork's method filter does the same, it takes in the classes nested in an entry without a method
            List<String> enclosingClassFiles = new ArrayList<>();
            for (String enclosingClass : enclosingClasses) {
                enclosingClassFiles.add(toClassFileName(enclosingClass));
            }
            return userFilter.shouldRun(toClassFileName(className), methodName, null, enclosingClassFiles);
        }
        List<String> classes = new ArrayList<>(enclosingClasses);
        classes.add(className);
        // an exclude of FooTest$Inner also leaves out FooTest$Inner$Deep, even when FooTest* takes it in
        if (classes.stream()
                .anyMatch(c -> userFilter.getExcludedPatterns().stream()
                        .anyMatch(excluded -> excluded.matchAsExclusive(toClassFileName(c), methodName)))) {
            return false;
        }
        return classes.stream().anyMatch(c -> userFilter.shouldRun(toClassFileName(c), methodName));
    }

    /**
     * The classes that hold {@code className}, from the class of its report down: {@code pkg.A} and
     * {@code pkg.A$B} for {@code pkg.A$B$C} in the report of {@code pkg.A}. None when the report has another
     * name, a display name for instance, as we can't tell then how the class ran.
     */
    static List<String> enclosingClasses(String className, String reportClass) {
        List<String> classes = new ArrayList<>();
        if (className.startsWith(reportClass + "$")) {
            classes.add(reportClass);
            for (int i = className.indexOf('$', reportClass.length() + 1); i != -1; i = className.indexOf('$', i + 1)) {
                classes.add(className.substring(0, i));
            }
        }
        return classes;
    }

    /**
     * Reads the reports. Each suite comes with the class its report is named after: {@code pkg.FooTest} for
     * {@code TEST-pkg.FooTest.xml}, which also holds the tests of the nested classes of {@code FooTest}.
     */
    private Map<ReportTestSuite, String> readReports() {
        File[] reports = reportsDirectory.listFiles(
                (dir, name) -> name.startsWith(REPORT_PREFIX) && name.endsWith(REPORT_EXTENSION));
        if (reports == null) {
            return Collections.emptyMap();
        }
        // a class can be in two reports, so read them in the same order every time
        Arrays.sort(reports);
        Map<ReportTestSuite, String> suites = new LinkedHashMap<>();
        for (File report : reports) {
            String name = report.getName();
            String reportClass = name.substring(REPORT_PREFIX.length(), name.length() - REPORT_EXTENSION.length());
            String suffix = isBlank(reportNameSuffix) ? null : stripIllegalFilenameChars("-" + reportNameSuffix);
            if (suffix != null && reportClass.endsWith(suffix)) {
                reportClass = reportClass.substring(0, reportClass.length() - suffix.length());
            }
            try {
                for (ReportTestSuite suite : new TestSuiteXmlParser(logger).parse(report.getAbsolutePath())) {
                    suites.put(suite, reportClass);
                }
            } catch (Exception e) {
                // e.g. a report cut short when the run was killed
                logger.warning("runLastFailed skips the report " + report + ", it can't be read: " + e.getMessage());
            }
        }
        return suites;
    }

    /**
     * Removes the {@code (reportNameSuffix)} we add to class names in the reports.
     */
    private String toClassName(String reportClassName) {
        if (isBlank(reportClassName)) {
            return null;
        }
        String className = reportClassName.trim();
        if (!isBlank(reportNameSuffix)) {
            String suffix = "(" + reportNameSuffix + ")";
            if (className.endsWith(suffix)) {
                className = className.substring(0, className.length() - suffix.length());
            }
        }
        return className.isEmpty() ? null : className;
    }

    /**
     * Gets the Java method name from a test name in the report, e.g. {@code square} from
     * {@code square(int, int)[1]}.
     *
     * @return the method name, or {@code null} when we should run the whole class instead
     */
    static String toMethodName(String testName, String className) {
        if (isBlank(testName)) {
            return null;
        }
        String name = testName.trim();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '(' || c == '[') {
                name = name.substring(0, i).trim();
                break;
            }
        }
        if (name.isEmpty()
                || name.equals("initializationError")
                || name.equals("executionError")
                || name.equals(className)
                || name.equals(simpleClassName(className))
                || !Character.isJavaIdentifierStart(name.charAt(0))) {
            return null;
        }
        for (int i = 1; i < name.length(); i++) {
            if (!Character.isJavaIdentifierPart(name.charAt(i))) {
                return null;
            }
        }
        return name;
    }

    private static String simpleClassName(String className) {
        int dot = className.lastIndexOf('.');
        String simpleName = dot == -1 ? className : className.substring(dot + 1);
        int dollar = simpleName.lastIndexOf('$');
        return dollar == -1 ? simpleName : simpleName.substring(dollar + 1);
    }

    /**
     * Returns {@code a.b.Outer} for {@code a.b.Outer$Inner}. The scanner only lists outer classes.
     */
    static String topLevelClass(String className) {
        int dollar = className.indexOf('$');
        return dollar == -1 ? className : className.substring(0, dollar);
    }
}
