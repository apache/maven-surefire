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

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.Reader;
import java.io.StringReader;
import java.io.Writer;
import java.nio.file.Files;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.concurrent.ConcurrentLinkedDeque;

import org.apache.maven.plugin.surefire.booterclient.output.InPluginProcessDumpSingleton;
import org.apache.maven.surefire.api.report.SafeThrowable;
import org.apache.maven.surefire.extensions.StatelessReportEventListener;
import org.apache.maven.surefire.shared.xml.PrettyPrintXMLWriter;
import org.apache.maven.surefire.shared.xml.XMLWriter;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.apache.maven.plugin.surefire.report.DefaultReporterFactory.TestResultType;
import static org.apache.maven.plugin.surefire.report.FileReporterUtils.stripIllegalFilenameChars;
import static org.apache.maven.plugin.surefire.report.ReportEntryType.ERROR;
import static org.apache.maven.plugin.surefire.report.ReportEntryType.FAILURE;
import static org.apache.maven.plugin.surefire.report.ReportEntryType.SKIPPED;
import static org.apache.maven.plugin.surefire.report.ReportEntryType.SUCCESS;
import static org.apache.maven.surefire.shared.lang3.StringUtils.isBlank;
import static org.apache.maven.surefire.shared.lang3.StringUtils.isNotBlank;

// CHECKSTYLE_OFF: LineLength
/**
 * XML format reporter writing to <code>TEST-<i>reportName</i>[-<i>suffix</i>].xml</code> file like written and read
 * by Ant's <a href="http://ant.apache.org/manual/Tasks/junit.html"><code>&lt;junit&gt;</code></a> and
 * <a href="http://ant.apache.org/manual/Tasks/junitreport.html"><code>&lt;junitreport&gt;</code></a> tasks,
 * then supported by many tools like CI servers.
 * <br>
 * <pre>&lt;?xml version="1.0" encoding="UTF-8"?&gt;
 * &lt;testsuite name="<i>suite name</i>" [group="<i>group</i>"] tests="<i>0</i>" failures="<i>0</i>" errors="<i>0</i>" skipped="<i>0</i>" time="<i>{float}</i>"&gt;
 *  &lt;properties&gt;
 *    &lt;property name="<i>name</i>" value="<i>value</i>"/&gt;
 *    [...]
 *  &lt;/properties&gt;
 *  &lt;testcase time="<i>{float}</i>" name="<i>test name</i> [classname="<i>class name</i>"] [group="<i>group</i>"]"/&gt;
 *  &lt;testcase time="<i>{float}</i>" name="<i>test name</i> [classname="<i>class name</i>"] [group="<i>group</i>"]"&gt;
 *    &lt;<b>error</b> message="<i>message</i>" type="<i>exception class name</i>"&gt;<i>stacktrace</i>&lt;/error&gt;
 *    &lt;system-out&gt;<i>system out content (present only if not empty)</i>&lt;/system-out&gt;
 *    &lt;system-err&gt;<i>system err content (present only if not empty)</i>&lt;/system-err&gt;
 *  &lt;/testcase&gt;
 *  &lt;testcase time="<i>{float}</i>" name="<i>test name</i> [classname="<i>class name</i>"] [group="<i>group</i>"]"&gt;
 *    &lt;<b>failure</b> message="<i>message</i>" type="<i>exception class name</i>"&gt;<i>stacktrace</i>&lt;/failure&gt;
 *    &lt;system-out&gt;<i>system out content (present only if not empty)</i>&lt;/system-out&gt;
 *    &lt;system-err&gt;<i>system err content (present only if not empty)</i>&lt;/system-err&gt;
 *  &lt;/testcase&gt;
 *  &lt;testcase time="<i>{float}</i>" name="<i>test name</i> [classname="<i>class name</i>"] [group="<i>group</i>"]"&gt;
 *    &lt;<b>skipped</b>/&gt;
 *  &lt;/testcase&gt;
 *  [...]</pre>
 *
 * @author Kristian Rosenvold
 * @see <a href="https://cwiki.apache.org/confluence/pages/viewpage.action?pageId=115528872">Ant's format enhancement proposal</a>
 *      (not yet implemented by Ant 1.8.2)
 * @see <a href="https://github.com/apache/ant/blob/6f68fbdefad521741b37304cfdfc6d8646cf1839/src/main/org/apache/tools/ant/taskdefs/optional/junit/XMLJUnitResultFormatter.java">Ant's <code>XMLJUnitResultFormatter</code></a>
 */
@SuppressWarnings({"javadoc", "checkstyle:javadoctype"})
// TODO this is no more stateless due to existence of testClassMethodRunHistoryMap since of 2.19.
public class StatelessXmlReporter implements StatelessReportEventListener<WrappedReportEntry, TestSetStats> {
    private static final float ONE_SECOND = 1000.0f;

    private static final String XML_INDENT = "  ";

    private static final String XML_NL = "\n";

    private final File reportsDirectory;

    private final String reportNameSuffix;

    private final boolean trimStackTrace;

    private final int rerunFailingTestsCount;

    private final String xsdSchemaLocation;

    private final String xsdVersion;

    // Map between test class name and a map between test method name
    // and the list of runs for each test method
    private final Map<String, Deque<WrappedReportEntry>> testClassMethodRunHistoryMap;

    private final boolean phrasedFileName;

    private final boolean phrasedSuiteName;

    private final boolean phrasedClassName;

    private final boolean phrasedMethodName;

    private final boolean enableOutErrElements;

    private final boolean enablePropertiesElement;

    private final boolean reportTestTimestamp;

    /**
     * @deprecated Prefer adding a new constructor that accepts a configuration object, e.g.
     *             {@link org.apache.maven.surefire.extensions.StatelessReportMojoConfiguration}.
     */
    @Deprecated
    public StatelessXmlReporter(
            File reportsDirectory,
            String reportNameSuffix,
            boolean trimStackTrace,
            int rerunFailingTestsCount,
            Map<String, Deque<WrappedReportEntry>> testClassMethodRunHistoryMap,
            String xsdSchemaLocation,
            String xsdVersion,
            boolean phrasedFileName,
            boolean phrasedSuiteName,
            boolean phrasedClassName,
            boolean phrasedMethodName,
            boolean enableOutErrElements,
            boolean enablePropertiesElement,
            boolean reportTestTimestamp) {
        this.reportsDirectory = reportsDirectory;
        this.reportNameSuffix = reportNameSuffix;
        this.trimStackTrace = trimStackTrace;
        this.rerunFailingTestsCount = rerunFailingTestsCount;
        this.testClassMethodRunHistoryMap = testClassMethodRunHistoryMap;
        this.xsdSchemaLocation = xsdSchemaLocation;
        this.xsdVersion = xsdVersion;
        this.phrasedFileName = phrasedFileName;
        this.phrasedSuiteName = phrasedSuiteName;
        this.phrasedClassName = phrasedClassName;
        this.phrasedMethodName = phrasedMethodName;
        this.enableOutErrElements = enableOutErrElements;
        this.enablePropertiesElement = enablePropertiesElement;
        this.reportTestTimestamp = reportTestTimestamp;
    }

    @Override
    public void testSetCompleted(WrappedReportEntry testSetReportEntry, TestSetStats testSetStats) {
        Map<String, Map<TestMethodKey, List<WrappedReportEntry>>> classMethodStatistics =
                arrangeMethodStatistics(testSetReportEntry, testSetStats);

        try (Writer writer = getWriter(testSetReportEntry)) {
            ReportXmlWriter ppw = new ReportXmlWriter(writer);

            createTestSuiteElement(ppw, testSetReportEntry, classMethodStatistics); // TestSuite

            if (enablePropertiesElement) {
                showProperties(ppw, testSetReportEntry.getSystemProperties());
            } else {
                boolean hasNonSuccess = false;
                for (Map<TestMethodKey, List<WrappedReportEntry>> statistics : classMethodStatistics.values()) {
                    for (List<WrappedReportEntry> thisMethodRuns : statistics.values()) {
                        if (thisMethodRuns.stream()
                                .anyMatch(entry -> entry.getReportEntryType() != ReportEntryType.SUCCESS)) {
                            hasNonSuccess = true;
                            break;
                        }
                    }
                    if (hasNonSuccess) {
                        break;
                    }
                }

                if (hasNonSuccess) {
                    showProperties(ppw, testSetReportEntry.getSystemProperties());
                }
            }

            for (Entry<String, Map<TestMethodKey, List<WrappedReportEntry>>> statistics :
                    classMethodStatistics.entrySet()) {
                Map<TestMethodKey, List<WrappedReportEntry>> methodStatistics = statistics.getValue();
                for (Entry<TestMethodKey, List<WrappedReportEntry>> thisMethodRuns : methodStatistics.entrySet()) {
                    serializeTestClass(ppw, thisMethodRuns.getValue(), methodStatistics);
                }
            }

            ppw.endElement(); // TestSuite
        } catch (IOException e) {
            // It's not a test error.
            // This method must be sail-safe and errors are in a dump log.
            // The control flow must not be broken in TestSetRunListener#testSetCompleted.
            InPluginProcessDumpSingleton.getSingleton().dumpException(e, e.getLocalizedMessage(), reportsDirectory);
        }
    }

    private Map<String, Map<TestMethodKey, List<WrappedReportEntry>>> arrangeMethodStatistics(
            WrappedReportEntry testSetReportEntry, TestSetStats testSetStats) {
        Map<String, Map<TestMethodKey, List<WrappedReportEntry>>> classMethodStatistics = new LinkedHashMap<>();
        for (WrappedReportEntry methodEntry : aggregateCacheFromMultipleReruns(testSetReportEntry, testSetStats)) {
            String testClassName = methodEntry.getSourceName();
            Map<TestMethodKey, List<WrappedReportEntry>> stats =
                    classMethodStatistics.computeIfAbsent(testClassName, k -> new LinkedHashMap<>());
            String keyName = methodEntry.getClassMethodName();
            String failedClass = methodEntry.getOriginalSourceQualifiedName();
            // Sibling nested classes report their setUp failure with the same name and run id
            if ("initializationError".equals(methodEntry.getName()) && failedClass != null) {
                keyName = failedClass + "." + methodEntry.getName();
            }
            TestMethodKey methodKey = new TestMethodKey(keyName, methodEntry.getTestRunId());
            List<WrappedReportEntry> methodRuns = stats.computeIfAbsent(methodKey, k -> new ArrayList<>());
            methodRuns.add(methodEntry);
        }
        return classMethodStatistics;
    }

    private Deque<WrappedReportEntry> aggregateCacheFromMultipleReruns(
            WrappedReportEntry testSetReportEntry, TestSetStats testSetStats) {
        String suiteClassName = testSetReportEntry.getSourceName();
        Deque<WrappedReportEntry> methodRunHistory = getAddMethodRunHistoryMap(suiteClassName);
        methodRunHistory.addAll(testSetStats.getReportEntries());
        return methodRunHistory;
    }

    private void serializeTestClass(
            ReportXmlWriter ppw,
            List<WrappedReportEntry> methodEntries,
            Map<TestMethodKey, List<WrappedReportEntry>> methodStatistics)
            throws IOException {
        if (rerunFailingTestsCount > 0) {
            serializeTestClassWithRerun(ppw, methodEntries, methodStatistics);
        } else {
            // rerunFailingTestsCount is smaller than 1, but for some reasons a test could be run
            // for more than once
            serializeTestClassWithoutRerun(ppw, methodEntries);
        }
    }

    private void serializeTestClassWithoutRerun(ReportXmlWriter ppw, List<WrappedReportEntry> methodEntries)
            throws IOException {
        for (WrappedReportEntry methodEntry : methodEntries) {
            startTestElement(ppw, methodEntry);
            if (methodEntry.getReportEntryType() != SUCCESS) {
                getTestProblems(
                        ppw,
                        methodEntry,
                        trimStackTrace,
                        methodEntry.getReportEntryType().getXmlTag(),
                        false);
            }
            if (methodEntry.getReportEntryType() != SUCCESS || enableOutErrElements) {
                createOutErrElements(ppw, methodEntry);
            }
            ppw.endElement();
        }
    }

    private void serializeTestClassWithRerun(
            ReportXmlWriter ppw,
            List<WrappedReportEntry> methodEntries,
            Map<TestMethodKey, List<WrappedReportEntry>> methodStatistics)
            throws IOException {
        WrappedReportEntry firstMethodEntry = methodEntries.get(0);

        TestResultType resultType =
                getTestResultTypeWithBeforeAllHandling(firstMethodEntry.getName(), methodEntries, methodStatistics);

        switch (resultType) {
            case SUCCESS:
                for (WrappedReportEntry methodEntry : methodEntries) {
                    if (methodEntry.getReportEntryType() == SUCCESS) {
                        startTestElement(ppw, methodEntry);
                        ppw.endElement();
                    }
                }
                break;
            case ERROR:
            case FAILURE:
                // When rerunFailingTestsCount is set to larger than 0
                startTestElement(ppw, firstMethodEntry);
                boolean firstRun = true;
                for (WrappedReportEntry singleRunEntry : methodEntries) {
                    if (firstRun) {
                        firstRun = false;
                        getTestProblems(
                                ppw,
                                singleRunEntry,
                                trimStackTrace,
                                singleRunEntry.getReportEntryType().getXmlTag(),
                                false);
                        createOutErrElements(ppw, singleRunEntry);
                    } else if (singleRunEntry.getReportEntryType() == SKIPPED) {
                        // The version 3.1.0 should produce a new XSD schema with version 3.1.0, see SUREFIRE-1986,
                        // and the XSD schema should add a new element "rerunSkipped"
                        // then ReportEntryType should update the enum to SKIPPED( "skipped", "", "rerunSkipped" ).
                        // The teams should be notified - Jenkins reports.
                        addCommentElementTestCase("a skipped test execution in re-run phase", ppw);
                    } else {
                        getTestProblems(
                                ppw,
                                singleRunEntry,
                                trimStackTrace,
                                singleRunEntry.getReportEntryType().getRerunXmlTag(),
                                true);
                    }
                }
                ppw.endElement();
                break;
            case FLAKE:
                WrappedReportEntry successful = null;
                // Get the run time of the first successful run
                for (WrappedReportEntry singleRunEntry : methodEntries) {
                    if (singleRunEntry.getReportEntryType() == SUCCESS) {
                        successful = singleRunEntry;
                        break;
                    }
                }
                WrappedReportEntry firstOrSuccessful = successful == null ? methodEntries.get(0) : successful;
                startTestElement(ppw, firstOrSuccessful);
                for (WrappedReportEntry singleRunEntry : methodEntries) {
                    if (singleRunEntry.getReportEntryType() == SKIPPED) {
                        addCommentElementTestCase("a skipped test execution in re-run phase", ppw);
                    } else if (singleRunEntry.getReportEntryType() != SUCCESS) {
                        getTestProblems(
                                ppw,
                                singleRunEntry,
                                trimStackTrace,
                                singleRunEntry.getReportEntryType().getFlakyXmlTag(),
                                true);
                    }
                }
                ppw.endElement();
                break;
            case SKIPPED:
                startTestElement(ppw, firstMethodEntry);
                getTestProblems(
                        ppw,
                        firstMethodEntry,
                        trimStackTrace,
                        firstMethodEntry.getReportEntryType().getXmlTag(),
                        false);
                ppw.endElement();
                break;
            default:
                throw new IllegalStateException("Get unknown test result type");
        }
    }

    /**
     * Clean testClassMethodRunHistoryMap.
     */
    public void cleanTestHistoryMap() {
        testClassMethodRunHistoryMap.clear();
    }

    /**
     * Get the result of a test from a list of its runs in WrappedReportEntry.
     *
     * @param methodEntryList the list of runs for a given test
     * @return the TestResultType for the given test
     */
    private TestResultType getTestResultType(List<WrappedReportEntry> methodEntryList) {
        List<ReportEntryType> testResultTypeList = new ArrayList<>();
        for (WrappedReportEntry singleRunEntry : methodEntryList) {
            testResultTypeList.add(singleRunEntry.getReportEntryType());
        }

        return DefaultReporterFactory.getTestResultType(testResultTypeList, rerunFailingTestsCount);
    }

    /**
     * Determines the final result type for a test method, applying special handling for @BeforeAll failures.
     * If a @BeforeAll fails but a test of that same class succeeds on a later rerun, it's classified as a FLAKE.
     * <p>
     * AfterAll/AfterClass failures are reported as {@code executionError} by the JUnit Platform provider and
     * are intentionally <em>not</em> covered here — they must remain errors (#3412).
     *
     * @param methodName the name of the test method (null, "null", or "initializationError" for @BeforeAll)
     * @param methodRuns the list of runs for this method
     * @param methodStatistics all method statistics for the test class
     * @return the final TestResultType
     */
    private TestResultType getTestResultTypeWithBeforeAllHandling(
            String methodName,
            List<WrappedReportEntry> methodRuns,
            Map<TestMethodKey, List<WrappedReportEntry>> methodStatistics) {
        TestResultType resultType = getTestResultType(methodRuns);

        // Special handling for @BeforeAll failures only (not @AfterAll "executionError" or null-named
        // teardown failures). If @BeforeAll failed but any actual test methods succeeded on a later
        // run, treat it as a flake. Do not match methodName == null: AfterAll/AfterClass may also
        // surface with an empty name and must remain errors (#3412).
        if (("null".equals(methodName) || "initializationError".equals(methodName))
                && (resultType == TestResultType.ERROR || resultType == TestResultType.FAILURE)) {
            // Several nested classes can share this entry: each one that failed needs a passing test of its own
            boolean recovered = methodRuns.stream()
                    .filter(run -> run.getReportEntryType() == ERROR || run.getReportEntryType() == FAILURE)
                    .allMatch(failed -> hasPassingTestAfterBeforeAllFailure(failed, methodStatistics));

            if (recovered) {
                resultType = TestResultType.FLAKE;
            }
        }

        return resultType;
    }

    private static boolean hasPassingTestAfterBeforeAllFailure(
            WrappedReportEntry failed, Map<TestMethodKey, List<WrappedReportEntry>> methodStatistics) {
        // only actual test methods count, not synthetic class-level names
        return methodStatistics.values().stream()
                .filter(entries -> !entries.isEmpty()
                        && isActualTestMethodName(entries.get(0).getName()))
                .flatMap(List::stream)
                .anyMatch(passed -> passed.getReportEntryType() == SUCCESS
                        && DefaultReporterFactory.passedAfterBeforeAllFailure(
                                failed.getOriginalSourceQualifiedName(),
                                failed.getSourceName(),
                                passed.getOriginalSourceQualifiedName(),
                                passed.getSourceName()));
    }

    /**
     * Whether the method name refers to a real test method rather than a synthetic class-level failure.
     */
    private static boolean isActualTestMethodName(String methodName) {
        return methodName != null
                && !methodName.equals("null")
                && !methodName.equals("initializationError")
                && !methodName.equals("executionError");
    }

    private Deque<WrappedReportEntry> getAddMethodRunHistoryMap(String testClassName) {
        Deque<WrappedReportEntry> methodRunHistory = testClassMethodRunHistoryMap.get(testClassName);
        if (methodRunHistory == null) {
            methodRunHistory = new ConcurrentLinkedDeque<>();
            testClassMethodRunHistoryMap.put(testClassName == null ? "null" : testClassName, methodRunHistory);
        }
        return methodRunHistory;
    }

    private Writer getWriter(WrappedReportEntry testSetReportEntry) throws IOException {
        String className = testSetReportEntry.getSourceName();
        File reportFile = getReportFile(phrasedFileName ? testSetReportEntry.getReportSourceName() : className);
        // skipAfterFailureCount may have left a report under the class name, even with usePhrasedFileName
        //noinspection ResultOfMethodCallIgnored
        getReportFile(className).delete();
        File reportDir = reportFile.getParentFile();
        //noinspection ResultOfMethodCallIgnored
        reportFile.delete();
        //noinspection ResultOfMethodCallIgnored
        reportDir.mkdirs();
        OutputStream outputStream = new BufferedOutputStream(Files.newOutputStream(reportFile.toPath()), 64 * 1024);
        return new OutputStreamWriter(outputStream, UTF_8);
    }

    private File getReportFile(String sourceName) {
        String reportName = "TEST-" + sourceName;
        String customizedReportName = isBlank(reportNameSuffix) ? reportName : reportName + "-" + reportNameSuffix;
        return new File(reportsDirectory, stripIllegalFilenameChars(customizedReportName + ".xml"));
    }

    private void startTestElement(XMLWriter ppw, WrappedReportEntry report) throws IOException {
        ppw.startElement("testcase");
        String name = phrasedMethodName ? report.getReportName() : report.getName();
        ppw.addAttribute("name", name == null ? "" : name);

        if (report.getGroup() != null) {
            ppw.addAttribute("group", report.getGroup());
        }

        String className = phrasedClassName
                ? report.getReportSourceName(reportNameSuffix)
                : report.getSourceQualifiedName(reportNameSuffix);
        if (className != null) {
            ppw.addAttribute("classname", className);
        }

        if (report.getElapsed() != null) {
            ppw.addAttribute("time", String.valueOf(report.getElapsed() / ONE_SECOND));
        }

        if (reportTestTimestamp && report.getStartTime() > 0L) {
            ppw.addAttribute(
                    "timestamp", Instant.ofEpochMilli(report.getStartTime()).toString());
        }
    }

    private void createTestSuiteElement(
            XMLWriter ppw,
            WrappedReportEntry report,
            Map<String, Map<TestMethodKey, List<WrappedReportEntry>>> classMethodStatistics)
            throws IOException {
        ppw.startElement("testsuite");

        ppw.addAttribute("xmlns:xsi", "http://www.w3.org/2001/XMLSchema-instance");
        ppw.addAttribute("xsi:noNamespaceSchemaLocation", xsdSchemaLocation);
        ppw.addAttribute("version", xsdVersion);

        String reportName = phrasedSuiteName
                ? report.getReportSourceName(reportNameSuffix)
                : report.getSourceName(reportNameSuffix);
        ppw.addAttribute("name", reportName == null ? "" : reportName);

        if (report.getGroup() != null) {
            ppw.addAttribute("group", report.getGroup());
        }

        if (report.getElapsed() != null) {
            ppw.addAttribute("time", String.valueOf(report.getElapsed() / ONE_SECOND));
        }

        if (reportTestTimestamp && report.getStartTime() > 0L) {
            ppw.addAttribute(
                    "timestamp", Instant.ofEpochMilli(report.getStartTime()).toString());
        }

        // Count actual unique test methods and their final results from classMethodStatistics (accumulated across
        // reruns)
        int actualTestCount = 0;
        int errors = 0;
        int failures = 0;
        int skipped = 0;
        int flakes = 0;

        for (Map<TestMethodKey, List<WrappedReportEntry>> methodStats : classMethodStatistics.values()) {
            actualTestCount += methodStats.size();
            for (Map.Entry<TestMethodKey, List<WrappedReportEntry>> methodEntry : methodStats.entrySet()) {
                List<WrappedReportEntry> methodRuns = methodEntry.getValue();
                String methodName = methodRuns.get(0).getName();
                TestResultType resultType = getTestResultTypeWithBeforeAllHandling(methodName, methodRuns, methodStats);

                switch (resultType) {
                    case ERROR:
                        errors++;
                        break;
                    case FAILURE:
                        failures++;
                        break;
                    case SKIPPED:
                        skipped++;
                        break;
                    case FLAKE:
                        flakes++;
                        break;
                    case SUCCESS:
                    default:
                        break;
                }
            }
        }

        ppw.addAttribute("tests", String.valueOf(actualTestCount));
        ppw.addAttribute("errors", String.valueOf(errors));
        ppw.addAttribute("skipped", String.valueOf(skipped));
        ppw.addAttribute("failures", String.valueOf(failures));
        ppw.addAttribute("flakes", String.valueOf(flakes));
    }

    private static void getTestProblems(
            ReportXmlWriter ppw,
            WrappedReportEntry report,
            boolean trimStackTrace,
            String testErrorType,
            boolean createNestedOutErrElements)
            throws IOException {
        ppw.startElement(testErrorType);

        String stackTrace = report.getStackTrace(trimStackTrace);

        if (report.getMessage() != null && !report.getMessage().isEmpty()) {
            ppw.addAttribute("message", report.getMessage());
        }

        if (report.getStackTraceWriter() != null) {
            //noinspection ThrowableResultOfMethodCallIgnored
            SafeThrowable t = report.getStackTraceWriter().getThrowable();
            if (t != null && isNotBlank(stackTrace)) {
                // the first line is the exception's toString(), "class" or "class: message",
                // and the frames below it have ':' too, so only look for the ':' on that line
                String firstLine = stackTrace.split("\\R", 2)[0];
                int delimiter = firstLine.indexOf(':');
                String type = delimiter == -1 ? firstLine : firstLine.substring(0, delimiter);
                ppw.addAttribute("type", type);
            }
        }

        /* This structure is inconsistent due to bad legacy design choices for the XML schema.
         * Ideally, all elements would be complex and strackTrace would have its own element.
         * See SUREFIRE-2230 for details to how improve and unify the schema in the future.
         */
        if (createNestedOutErrElements) {
            ppw.startElement("stackTrace");
            if (stackTrace != null) {
                ppw.writeCdata(new StringReader(stackTrace));
            }
            ppw.endElement();

            createOutErrElements(ppw, report);
        } else if (stackTrace != null) {
            ppw.writeCdata(new StringReader(stackTrace));
        }

        ppw.endElement(); // entry type
    }

    // Create system-out and system-err elements
    private static void createOutErrElements(ReportXmlWriter xmlWriter, WrappedReportEntry report) throws IOException {
        addOutputElement(xmlWriter, report.getStdout(), "system-out");
        addOutputElement(xmlWriter, report.getStdErr(), "system-err");
    }

    private static void addOutputElement(
            ReportXmlWriter xmlWriter, Utf8RecodingDeferredFileOutputStream output, String name) throws IOException {
        if (output != null && output.getByteCount() > 0) {
            xmlWriter.startElement(name);
            try (Reader text = output.openReader()) {
                xmlWriter.writeCdata(text);
            }
            output.free();
            xmlWriter.endElement();
        }
    }

    /**
     * Adds system properties to the XML report.
     * <br>
     *
     * @param xmlWriter the test suite to report to
     */
    private static void showProperties(XMLWriter xmlWriter, Map<String, String> systemProperties) throws IOException {
        xmlWriter.startElement("properties");
        for (final Entry<String, String> entry : systemProperties.entrySet()) {
            final String key = entry.getKey();
            String value = entry.getValue();

            if (value == null) {
                value = "null";
            }

            xmlWriter.startElement("property");

            xmlWriter.addAttribute("name", key);

            xmlWriter.addAttribute("value", value);

            xmlWriter.endElement();
        }
        xmlWriter.endElement();
    }

    // todo: SUREFIRE-1986
    private static void addCommentElementTestCase(String comment, XMLWriter xmlWriter) {
        xmlWriter.writeMarkup(XML_NL + XML_INDENT + XML_INDENT + "<!-- " + comment + " --> " + XML_NL + XML_INDENT);
    }

    /**
     * Writes only what XML 1.0 allows. Some characters can't be in XML at all, not even escaped, so we write their
     * number as plain text (SUREFIRE-456).
     *
     * @see <a href="https://www.w3.org/TR/xml/#charsets">Characters in XML 1.0</a>
     */
    private static final class ReportXmlWriter extends PrettyPrintXMLWriter {
        private final Writer writer;

        ReportXmlWriter(Writer writer) {
            super(new PrintWriter(writer), XML_INDENT, XML_NL, UTF_8.name(), null);
            this.writer = writer;
        }

        @Override
        public void addAttribute(String key, String value) {
            StringBuilder legalValue = new StringBuilder(value.length());
            for (int i = 0; i < value.length(); i++) {
                appendLegal(legalValue, value.charAt(i), "&#");
            }
            super.addAttribute(key, legalValue.toString());
        }

        /**
         * Writes the text of an element part by part, the output of a test can be very long.
         */
        void writeCdata(Reader text) throws IOException {
            writeMarkup("<![CDATA[");
            char[] buffer = new char[8 * 1024];
            StringBuilder part = new StringBuilder();
            int closingBrackets = 0;
            for (int length = text.read(buffer); length != -1; length = text.read(buffer)) {
                part.setLength(0);
                for (int i = 0; i < length; i++) {
                    char c = buffer[i];
                    if (c == '>' && closingBrackets > 1) {
                        // "]]>" would end the section, so split it over two sections
                        part.append("]]><![CDATA[");
                    }
                    appendLegal(part, c, "&amp#");
                    closingBrackets = c == ']' ? closingBrackets + 1 : 0;
                }
                writer.append(part);
            }
            writer.write("]]>");
        }

        // half of a surrogate pair isn't legal either, but it gets encoded as a question mark
        private static void appendLegal(StringBuilder text, char c, String numberPrefix) {
            if (c < ' ' && c != '\n' && c != '\r' && c != '\t' || c > '\uFFFD') {
                text.append(numberPrefix).append((int) c).append(';');
            } else {
                text.append(c);
            }
        }
    }
}
