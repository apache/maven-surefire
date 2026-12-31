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
package org.apache.maven.surefire.junitplatform;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.stream.Stream;

import org.apache.maven.surefire.api.report.OutputReportEntry;
import org.apache.maven.surefire.api.report.RunMode;
import org.apache.maven.surefire.api.report.SafeThrowable;
import org.apache.maven.surefire.api.report.SimpleReportEntry;
import org.apache.maven.surefire.api.report.StackTraceWriter;
import org.apache.maven.surefire.api.report.Stoppable;
import org.apache.maven.surefire.api.report.TestOutputReceiver;
import org.apache.maven.surefire.api.report.TestOutputReportEntry;
import org.apache.maven.surefire.api.report.TestReportListener;
import org.apache.maven.surefire.report.ClassMethodIndexer;
import org.apache.maven.surefire.report.RunModeSetter;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

import static java.util.Collections.emptyList;
import static java.util.Collections.emptyMap;
import static java.util.Collections.emptySet;
import static java.util.Collections.unmodifiableSet;
import static java.util.Comparator.comparing;
import static java.util.stream.Collectors.joining;
import static java.util.stream.Collectors.toList;
import static org.apache.maven.surefire.api.report.RunMode.RERUN_TEST_AFTER_FAILURE;
import static org.apache.maven.surefire.api.util.internal.ObjectUtils.systemProps;
import static org.apache.maven.surefire.shared.lang3.StringUtils.isNotBlank;
import static org.junit.platform.engine.TestExecutionResult.Status.ABORTED;
import static org.junit.platform.engine.TestExecutionResult.Status.SUCCESSFUL;

/**
 * @since 2.22.0
 */
final class RunListenerAdapter implements TestExecutionListener, TestOutputReceiver<OutputReportEntry>, RunModeSetter {
    /**
     * Name of a class failure when none of its tests passed, like a failing {@code @BeforeAll} /
     * {@code @BeforeClass}. The class is rerun and becomes a flake if it passes then.
     */
    private static final String INITIALIZATION_ERROR = "initializationError";

    /**
     * Name of a class failure after some of its tests passed, like a failing {@code @AfterAll} /
     * {@code @AfterClass}. It stays a real error and is not rerun (#3412).
     */
    private static final String EXECUTION_ERROR = "executionError";

    private final ClassMethodIndexer classMethodIndexer = new ClassMethodIndexer();
    private final ConcurrentMap<TestIdentifier, Long> testStartTime = new ConcurrentHashMap<>();
    private final ConcurrentMap<TestIdentifier, TestExecutionResult> failures = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, TestIdentifier> runningTestIdentifiersByUniqueId = new ConcurrentHashMap<>();
    // Some custom runners execute tests removed by post-discovery filtering. Do not
    // report those executions or associate their output with a targeted rerun.
    private final ThreadLocal<Boolean> suppressOutput = new ThreadLocal<>();
    /** Unique IDs of class containers that had at least one descendant test start in the current adapter cycle. */
    private final Set<String> classContainersWithStartedTests = ConcurrentHashMap.newKeySet();
    /** Unique IDs of class containers that had at least one descendant test pass in the current adapter cycle. */
    private final Set<String> classContainersWithPassedTests = ConcurrentHashMap.newKeySet();
    /**
     * Unique IDs of containers below a class that were reported on their own in the current adapter cycle, like an
     * aborted or failed {@code @ParameterizedTest} or dynamic container.
     */
    private final Set<String> reportedContainers = ConcurrentHashMap.newKeySet();

    private volatile Set<UniqueId> rerunTestIds = emptySet();

    private final TestReportListener<TestOutputReportEntry> runListener;
    private final Stoppable stoppable;
    private volatile TestPlan testPlan;
    private volatile RunMode runMode;
    private volatile CancellationTokenAdapter cancellationToken;

    RunListenerAdapter(TestReportListener<TestOutputReportEntry> runListener, Stoppable stoppable) {
        this.runListener = runListener;
        this.stoppable = stoppable;
    }

    /**
     * @param cancellationToken what stops the tests after too many failures, {@code null} if JUnit can't do that
     */
    void setCancellationToken(CancellationTokenAdapter cancellationToken) {
        this.cancellationToken = cancellationToken;
    }

    @Override
    public void setRunMode(RunMode runMode) {
        this.runMode = runMode;
    }

    @Override
    public void testPlanExecutionStarted(TestPlan testPlan) {
        this.testPlan = testPlan;
    }

    @Override
    public void testPlanExecutionFinished(TestPlan testPlan) {
        this.testPlan = null;
        testStartTime.clear();
        suppressOutput.remove();
    }

    @Override
    public void executionStarted(TestIdentifier testIdentifier) {
        if (!isRerunTarget(testIdentifier)) {
            suppressOutput.set(true);
            return;
        }
        suppressOutput.remove();

        runningTestIdentifiersByUniqueId.put(testIdentifier.getUniqueId(), testIdentifier);

        if (isClassContainer(testIdentifier)) {
            testStartTime.put(testIdentifier, System.currentTimeMillis());
            if (opensTestSet(testIdentifier)) {
                runListener.testSetStarting(createReportEntry(testIdentifier));
            }
        } else if (testIdentifier.isTest()) {
            testStartTime.put(testIdentifier, System.currentTimeMillis());
            runListener.testStarting(createReportEntry(testIdentifier));
            recordInClassAncestors(testIdentifier, classContainersWithStartedTests);
        }
    }

    @Override
    public void executionFinished(TestIdentifier testIdentifier, TestExecutionResult testExecutionResult) {
        if (!isRerunTarget(testIdentifier)) {
            return;
        }
        suppressOutput.remove();

        boolean isClass = isClassContainer(testIdentifier);

        boolean isTestSet = isClass && opensTestSet(testIdentifier);

        boolean isTest = testIdentifier.isTest();

        boolean successful = testExecutionResult.getStatus() == SUCCESSFUL;

        boolean isAssertionError = testExecutionResult
                .getThrowable()
                .filter(AssertionError.class::isInstance)
                .isPresent();

        boolean isRootContainer =
                testIdentifier.isContainer() && !testIdentifier.getParentId().isPresent();

        if (!successful || isClass || isTest) {
            Integer elapsed = computeElapsedTime(testIdentifier);
            switch (testExecutionResult.getStatus()) {
                case ABORTED:
                    if (isTest) {
                        SimpleReportEntry aborted = createReportEntry(testIdentifier, testExecutionResult, elapsed);
                        runListener.testAssumptionFailure(aborted);
                        forgetTestRunId(testIdentifier, aborted);
                    } else if (isClass) {
                        reportAbortedClass(testIdentifier, testExecutionResult, elapsed, isTestSet);
                    } else if (isMethodContainerWithoutTests(testIdentifier) && isRerunAsAWhole(testIdentifier)) {
                        // Like a @ParameterizedTest whose arguments source hit an assumption: count it as skipped
                        SimpleReportEntry aborted = createReportEntry(testIdentifier, testExecutionResult, elapsed);
                        runListener.testAssumptionFailure(aborted);
                        reportedContainers.add(testIdentifier.getUniqueId());
                        recordInClassAncestors(testIdentifier, classContainersWithStartedTests);
                    }
                    break;
                case FAILED:
                    String reason =
                            safeGetMessage(testExecutionResult.getThrowable().orElse(null));
                    SimpleReportEntry reportEntry =
                            createReportEntry(testIdentifier, testExecutionResult, reason, elapsed);
                    if (isAssertionError) {
                        runListener.testFailed(reportEntry);
                    } else {
                        runListener.testError(reportEntry);
                    }
                    if (isTestSet || isRootContainer) {
                        runListener.testSetCompleted(
                                createReportEntry(testIdentifier, null, systemProps(), null, elapsed));
                    }
                    if (!isClass) {
                        // like a @ParameterizedTest without arguments: its class must not count it again if aborted
                        recordInClassAncestors(testIdentifier, classContainersWithStartedTests);
                    }
                    if (!isClass && !isTest) {
                        // nor must its factory, if the failed one is a dynamic container
                        reportedContainers.add(testIdentifier.getUniqueId());
                    }
                    // A class that failed after some of its tests passed (AfterAll/AfterClass) is not rerun: running
                    // them again can't fix the teardown, and failed tests are rerun on their own (#3412).
                    if (!(isClass && EXECUTION_ERROR.equals(reportEntry.getName()))) {
                        failures.put(testIdentifier, testExecutionResult);
                    }
                    fireStopEvent();
                    break;
                default:
                    if (isTest) {
                        SimpleReportEntry succeeded = createReportEntry(testIdentifier, null, elapsed);
                        runListener.testSucceeded(succeeded);
                        forgetTestRunId(testIdentifier, succeeded);
                        recordInClassAncestors(testIdentifier, classContainersWithPassedTests);
                    } else if (isTestSet) {
                        runListener.testSetCompleted(
                                createReportEntry(testIdentifier, null, systemProps(), null, elapsed));
                    }
            }
        }

        if (isClass) {
            classContainersWithStartedTests.remove(testIdentifier.getUniqueId());
            classContainersWithPassedTests.remove(testIdentifier.getUniqueId());
        }
        runningTestIdentifiersByUniqueId.remove(testIdentifier.getUniqueId());
    }

    private void reportAbortedClass(
            TestIdentifier testIdentifier,
            TestExecutionResult testExecutionResult,
            Integer elapsed,
            boolean isTestSet) {
        if (classContainersWithStartedTests.contains(testIdentifier.getUniqueId())) {
            if (isTestSet) {
                runListener.testSetCompleted(
                        createReportEntry(testIdentifier, testExecutionResult, systemProps(), null, elapsed));
            }
            return;
        }

        List<TestIdentifier> discoveredTests = testPlan == null
                ? emptyList()
                : testPlan.getDescendants(testIdentifier).stream()
                        .filter(TestIdentifier::isTest)
                        .sorted(comparing(TestIdentifier::getUniqueId))
                        .collect(toList());
        List<TestIdentifier> targetedTests =
                discoveredTests.stream().filter(this::isRerunTarget).collect(toList());

        if (discoveredTests.isEmpty()) {
            runListener.testAssumptionFailure(createReportEntry(testIdentifier, testExecutionResult, elapsed));
        } else {
            for (TestIdentifier test : targetedTests) {
                SimpleReportEntry aborted = createReportEntry(test, testExecutionResult, null);
                runListener.testAssumptionFailure(aborted);
                forgetTestRunId(test, aborted);
            }
        }

        if (isTestSet) {
            runListener.testSetCompleted(createReportEntry(testIdentifier, null, systemProps(), null, elapsed));
        }
    }

    /**
     * A method container, like a {@code @ParameterizedTest} or a {@code @TestFactory}, none of whose invocations got
     * registered. Invocations that did run were reported on their own, so the container must not be counted again.
     * Neither must it when a dynamic container inside it was already reported, as aborted or failed.
     */
    private boolean isMethodContainerWithoutTests(TestIdentifier testIdentifier) {
        TestPlan currentTestPlan = testPlan;
        return testIdentifier.getSource().filter(MethodSource.class::isInstance).isPresent()
                && (currentTestPlan == null
                        || currentTestPlan.getDescendants(testIdentifier).stream()
                                .noneMatch(d -> d.isTest() || reportedContainers.contains(d.getUniqueId())));
    }

    /**
     * Outside a rerun, or when the container is rerun as a whole: it failed itself, or its class did. A container
     * rerun only for one of its invocations wasn't counted in the first run, so it isn't counted on the rerun either.
     */
    private boolean isRerunAsAWhole(TestIdentifier testIdentifier) {
        if (runMode != RERUN_TEST_AFTER_FAILURE || rerunTestIds.isEmpty()) {
            return true;
        }
        UniqueId containerId = UniqueId.parse(testIdentifier.getUniqueId());
        return rerunTestIds.stream().anyMatch(containerId::hasPrefix);
    }

    private void recordInClassAncestors(TestIdentifier testIdentifier, Set<String> classContainers) {
        TestPlan currentTestPlan = testPlan;
        if (currentTestPlan == null) {
            return;
        }

        Optional<TestIdentifier> parent = currentTestPlan.getParent(testIdentifier);
        while (parent.isPresent()) {
            TestIdentifier ancestor = parent.get();
            if (isClassContainer(ancestor)) {
                classContainers.add(ancestor.getUniqueId());
            }
            parent = currentTestPlan.getParent(ancestor);
        }
    }

    /**
     * A test that passed or was skipped will not run again, so we can forget its id. Keeping all of them made big
     * suites run out of memory (#3511). Failed tests keep their id for the rerun. Method containers, like a
     * {@code @ParameterizedTest}, keep theirs: there's one per method, and a rerun of their class must report
     * them under the same id.
     */
    private void forgetTestRunId(TestIdentifier testIdentifier, SimpleReportEntry report) {
        if (testIdentifier.isTest()) {
            classMethodIndexer.forgetClassMethod(report.getSourceName(), testIdentifier.getUniqueId());
        }
    }

    /**
     * The key of something that gets its run id from its reported name. A unique id in the default format can't
     * start with {@code name:}, so a name, like the display name of a dynamic container, can't take the run id of a
     * unique id.
     */
    private static String reportedNameKey(String methodName) {
        return methodName == null ? null : "name:" + methodName;
    }

    /**
     * Tests and method containers, like a {@code @ParameterizedTest}, get their run id from their unique id.
     */
    private static boolean isIndexedByUniqueId(TestIdentifier testIdentifier) {
        return testIdentifier.isTest()
                || testIdentifier
                        .getSource()
                        .filter(MethodSource.class::isInstance)
                        .isPresent();
    }

    private static boolean isClassContainer(TestIdentifier testIdentifier) {
        return testIdentifier.isContainer()
                && testIdentifier
                        .getSource()
                        .filter(ClassSource.class::isInstance)
                        .isPresent();
    }

    /**
     * A class gets its own test set only when its tests are reported under its name. Classes inside another
     * one, like JUnit 5 {@code @Nested} classes or the nested suites of a JUnit 3 {@code suite()}, report into
     * the outer class and share its test set. Giving each of them a set of its own made Surefire rewrite the
     * outer class report again and again (#3511).
     */
    private boolean opensTestSet(TestIdentifier classContainer) {
        TestIdentifier reportedUnder = findTopParent(classContainer);
        return reportedUnder.getUniqueId().equals(classContainer.getUniqueId()) || !hasClassSource(reportedUnder);
    }

    private Integer computeElapsedTime(TestIdentifier testIdentifier) {
        Long startTime = testStartTime.remove(testIdentifier);
        long endTime = System.currentTimeMillis();
        return startTime == null ? null : (int) (endTime - startTime);
    }

    private Stream<TestIdentifier> collectAllTestIdentifiersInHierarchy(TestIdentifier testIdentifier) {
        return testIdentifier
                .getParentId()
                .map(runningTestIdentifiersByUniqueId::get)
                .map(parentTestIdentifier -> Stream.concat(
                        Stream.of(parentTestIdentifier), collectAllTestIdentifiersInHierarchy(parentTestIdentifier)))
                .orElseGet(Stream::empty);
    }

    /**
     * Collect every {@code [class-template-invocation:#N]} / {@code [test-template-invocation:#N]}
     * index from the unique id. Nested {@code @ParameterizedClass} declarations emit more than
     * one class segment; taking only the last would collapse outer #1/inner #1 with outer #2/inner #1.
     *
     * @param uniqueId the platform unique id string
     * @param segmentType {@code class-template-invocation} or {@code test-template-invocation}
     * @return {@code [outer][inner]} or empty when the id has no such segment
     */
    private static String extractInvocationIndexSuffix(String uniqueId, String segmentType) {
        if (uniqueId == null || uniqueId.isEmpty()) {
            return "";
        }
        try {
            StringBuilder suffix = new StringBuilder();
            for (UniqueId.Segment segment : UniqueId.parse(uniqueId).getSegments()) {
                if (!segmentType.equals(segment.getType())) {
                    continue;
                }
                String value = segment.getValue();
                if (value.startsWith("#")) {
                    value = value.substring(1);
                }
                suffix.append('[').append(value).append(']');
            }
            return suffix.toString();
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private String safeGetMessage(Throwable throwable) {
        try {
            SafeThrowable t = throwable == null ? null : new SafeThrowable(throwable);
            return t == null ? null : t.getMessage();
        } catch (Throwable t) {
            return t.getMessage();
        }
    }

    @Override
    public void executionSkipped(TestIdentifier testIdentifier, String reason) {
        if (!isRerunTarget(testIdentifier)) {
            suppressOutput.set(true);
            return;
        }
        suppressOutput.remove();
        // its classes must not count it again if their @AfterAll hits an assumption
        recordInClassAncestors(testIdentifier, classContainersWithStartedTests);

        boolean isClass = isClassContainer(testIdentifier);

        testStartTime.remove(testIdentifier);

        boolean isTestSet = isClass && opensTestSet(testIdentifier);
        SimpleReportEntry report = isTestSet ? createReportEntry(testIdentifier) : null;
        if (isTestSet) {
            runListener.testSetStarting(report);
        }
        reportSkipped(testIdentifier, isStopped() ? Stoppable.SKIP_MESSAGE : reason);
        if (isTestSet) {
            runListener.testSetCompleted(report);
        }
    }

    /**
     * Whether Surefire stopped the tests after too many failures. The reruns of failed tests are not stopped.
     */
    private boolean isStopped() {
        return runMode == RunMode.NORMAL_RUN && cancellationToken != null && cancellationToken.isCancelled();
    }

    /**
     * Nothing inside a skipped class gets an event of its own, so a class reports its tests one by one, nested
     * classes too. Anything else counts as one test: a test, a {@code @ParameterizedTest}, and a class whose tests
     * are not known yet, like a {@code @ParameterizedClass}.
     */
    private void reportSkipped(TestIdentifier skipped, String reason) {
        Set<TestIdentifier> children = isClassContainer(skipped) ? testPlan.getChildren(skipped) : emptySet();
        if (!children.isEmpty()) {
            for (TestIdentifier child : children) {
                reportSkipped(child, reason);
            }
        } else {
            SimpleReportEntry entry = createReportEntry(skipped, null, emptyMap(), reason, null);
            runListener.testSkipped(entry);
            forgetTestRunId(skipped, entry);
        }
    }

    private SimpleReportEntry createReportEntry(
            TestIdentifier testIdentifier,
            TestExecutionResult testExecutionResult,
            Map<String, String> systemProperties,
            String reason,
            Integer elapsedTime) {
        ResultDisplay classMethodName = toClassMethodName(testIdentifier);

        String className = classMethodName.getClassName();
        String qualifiedClassName = classMethodName.getQualifiedClassName();

        String classText = classMethodName.getDisplayName();
        if (Objects.equals(className, classText)) {
            classText = null;
        }
        if (classMethodName.getClassDisplayName() != null) {
            classText = classMethodName.getClassDisplayName();
        }

        // classText = classMethodName[0]; // testIdentifier.getLegacyReportingName();

        boolean notSuccessful = testExecutionResult == null || testExecutionResult.getStatus() != SUCCESSFUL;
        String methodName = notSuccessful || testIdentifier.isTest() ? classMethodName.getMethodSignature() : null;
        String methodText = notSuccessful || testIdentifier.isTest() ? classMethodName.getMethodDisplayName() : null;

        // Some engines, notably JUnit Vintage with JUnitParams, attach ClassSource to
        // individual tests. They are tests nevertheless and need a test name rather
        // than being reported as an unnamed class-level event. So does a class counted
        // as one skipped test, like a @ParameterizedClass inside a skipped class.
        boolean countedAsSkippedTest = testExecutionResult == null && reason != null;
        if ((testIdentifier.isTest() || countedAsSkippedTest)
                && methodName == null
                && testIdentifier
                        .getSource()
                        .filter(ClassSource.class::isInstance)
                        .isPresent()) {
            methodName = testIdentifier.getLegacyReportingName();
            methodText = testIdentifier.getDisplayName();
        }

        if (testExecutionResult != null
                && testExecutionResult.getStatus() != org.junit.platform.engine.TestExecutionResult.Status.SUCCESSFUL
                && testIdentifier.isContainer()
                && methodName == null) {
            // Once one of its own tests passed it's a teardown failure, before that a setup failure.
            // Only this container's tests count: a passing outer test says nothing about a nested class.
            if (classContainersWithPassedTests.contains(testIdentifier.getUniqueId())) {
                methodName = EXECUTION_ERROR;
                methodText = EXECUTION_ERROR;
            } else {
                methodName = INITIALIZATION_ERROR;
                methodText = INITIALIZATION_ERROR;
            }
        }

        if (Objects.equals(methodName, methodText)) {
            methodText = null;
        }
        StackTraceWriter stw =
                testExecutionResult == null ? null : toStackTraceWriter(className, methodName, testExecutionResult);
        // A method container, like a @ParameterizedTest, goes by its unique id too: a nested class can have a
        // method with the same signature, and both report under the outer class. So does a class counted as one
        // skipped test: each invocation of an outer @ParameterizedClass has its own.
        boolean byUniqueId =
                isIndexedByUniqueId(testIdentifier) || countedAsSkippedTest && isClassContainer(testIdentifier);
        String testId = byUniqueId ? testIdentifier.getUniqueId() : reportedNameKey(methodName);
        return new SimpleReportEntry(
                runMode,
                classMethodIndexer.indexClassMethod(className, testId),
                className,
                classText,
                qualifiedClassName,
                methodName,
                methodText,
                stw,
                elapsedTime,
                reason,
                systemProperties);
    }

    private SimpleReportEntry createReportEntry(TestIdentifier testIdentifier) {
        return createReportEntry(testIdentifier, null, null);
    }

    private SimpleReportEntry createReportEntry(
            TestIdentifier testIdentifier, TestExecutionResult testExecutionResult, Integer elapsedTime) {
        // TestNG aborts the tests it doesn't run any more
        boolean aborted = testExecutionResult != null && testExecutionResult.getStatus() == ABORTED;
        String reason = aborted && isStopped() ? Stoppable.SKIP_MESSAGE : null;
        return createReportEntry(testIdentifier, testExecutionResult, emptyMap(), reason, elapsedTime);
    }

    private SimpleReportEntry createReportEntry(
            TestIdentifier testIdentifier,
            TestExecutionResult testExecutionResult,
            String reason,
            Integer elapsedTime) {
        return createReportEntry(testIdentifier, testExecutionResult, emptyMap(), reason, elapsedTime);
    }

    private StackTraceWriter toStackTraceWriter(
            String realClassName, String realMethodName, TestExecutionResult testExecutionResult) {
        switch (testExecutionResult.getStatus()) {
            case ABORTED:
            case FAILED:
                // Failed tests must have a StackTraceWriter, otherwise Surefire will fail
                Throwable exception = testExecutionResult.getThrowable().orElse(null);
                return toStackTraceWriter(realClassName, realMethodName, exception);
            default:
                return testExecutionResult
                        .getThrowable()
                        .map(t -> toStackTraceWriter(realClassName, realMethodName, t))
                        .orElse(null);
        }
    }

    private StackTraceWriter toStackTraceWriter(String realClassName, String realMethodName, Throwable throwable) {
        return new DefaultStackTraceWriter(realClassName, realMethodName, throwable);
    }

    private TestIdentifier findTopParent(TestIdentifier testIdentifier) {
        Optional<TestIdentifier> parentOptional = resolveParent(testIdentifier);
        if (!parentOptional.isPresent()) {
            return testIdentifier;
        }
        TestIdentifier parent = parentOptional.get();
        if (!resolveParent(parent).isPresent()) {
            return testIdentifier;
        }
        // Inside a Suite the hierarchy contains a nested engine (like junit-jupiter under
        // junit-platform-suite). Stop at that boundary so the test is attributed to its real test
        // class rather than the Suite class. The ClassSource guard keeps traversing up for engines
        // that expose no test class below them (like Cucumber features/scenarios), so those tests
        // fall back to the enclosing Suite class instead of being dropped.
        if (isEngineIdentifier(parent) && hasClassSource(testIdentifier)) {
            return testIdentifier;
        }
        return findTopParent(parent);
    }

    private static boolean hasClassSource(TestIdentifier testIdentifier) {
        return testIdentifier.getSource().filter(ClassSource.class::isInstance).isPresent();
    }

    private static boolean isEngineIdentifier(TestIdentifier testIdentifier) {
        String uniqueId = testIdentifier.getUniqueId();
        int lastOpen = uniqueId.lastIndexOf('[');
        if (lastOpen >= 0) {
            int colon = uniqueId.indexOf(':', lastOpen);
            if (colon > lastOpen) {
                return "engine".equals(uniqueId.substring(lastOpen + 1, colon));
            }
        }
        return false;
    }

    /**
     * Resolve the parent identifier via {@link TestPlan#getParent(TestIdentifier)}.
     * That API has existed since JUnit Platform 1.0. Prefer it over
     * {@code TestIdentifier#getParentIdObject()}, which is only available from 1.8 and
     * previously gated parent walks so pre-1.8 launchers (for example Cucumber via
     * vintage) lost class-level source names and reported {@code Tests run: 0}.
     *
     * @param testIdentifier the test identifier whose parent is needed
     * @return the parent, or empty when the identifier is at the root of the plan
     */
    private Optional<TestIdentifier> resolveParent(TestIdentifier testIdentifier) {
        return testPlan.getParent(testIdentifier);
    }

    private TestIdentifier findFirstParentContainerAndSourceClass(TestIdentifier testIdentifier) {
        if (!resolveParent(testIdentifier).isPresent()
                || (testIdentifier.isContainer()
                        && testIdentifier
                                .getSource()
                                .filter(ClassSource.class::isInstance)
                                .isPresent())) {
            return testIdentifier;
        }
        TestIdentifier parent = resolveParent(testIdentifier).get();
        return findFirstParentContainerAndSourceClass(parent);
    }

    /**
     * <ul>
     * <li>[0] class name - used in stacktrace parser</li>
     * <li>[1] class display name</li>
     * <li>[2] method signature - used in stacktrace parser</li>
     * <li>[3] method display name</li>
     * </ul>
     *
     * @param testIdentifier a class or method
     * @return 4 elements string array
     */
    private ResultDisplay toClassMethodName(TestIdentifier testIdentifier) {

        // find the first class or method source in the hierarchy just below the root
        // level
        // without parent and with ClassSource
        Optional<String> classLevelName = Optional.empty();
        TestIdentifier parent = findTopParent(testIdentifier);
        if (parent != null
                && parent.getSource().filter(ClassSource.class::isInstance).isPresent()) {
            ClassSource classSource = (ClassSource) parent.getSource().get();
            classLevelName = Optional.of(classSource.getClassName());
        }

        String classDisplayName = null;

        if (testIdentifier.isTest()) {
            TestIdentifier parentContainer = findFirstParentContainerAndSourceClass(testIdentifier);
            Optional<String> parentDisplayNameTagValue = findDisplayNameTagValue(parentContainer);
            classDisplayName = parentDisplayNameTagValue.orElse(parentContainer.getLegacyReportingName());
        }
        Optional<TestSource> testSource = testIdentifier.getSource();
        String display = testIdentifier.getDisplayName();

        if (testSource.filter(MethodSource.class::isInstance).isPresent()) {
            MethodSource methodSource = testSource.map(MethodSource.class::cast).get();
            String realClassName = methodSource.getClassName();
            ResultDisplay source = collectAllTestIdentifiersInHierarchy(testIdentifier)
                    .filter(i ->
                            i.getSource().map(ClassSource.class::isInstance).orElse(false))
                    .findFirst()
                    .map(this::toClassMethodName)
                    .map(s -> new ResultDisplay(
                            s.getClassName(), s.getDisplayName(), null, null, s.getClassDisplayName(), null))
                    .orElse(new ResultDisplay(realClassName, realClassName, null, null, classDisplayName, null));

            String parentDisplay = collectAllTestIdentifiersInHierarchy(testIdentifier)
                    .filter(identifier -> identifier
                            .getSource()
                            .filter(MethodSource.class::isInstance)
                            .isPresent())
                    .map(TestIdentifier::getDisplayName)
                    .collect(joining(" "));

            boolean needsSpaceSeparator = isNotBlank(parentDisplay) && !display.startsWith("[");
            String methodDisplay = parentDisplay + (needsSpaceSeparator ? " " : "") + display;

            boolean isParameterized = isNotBlank(methodSource.getMethodParameterTypes());
            boolean hasParameterizedParent = collectAllTestIdentifiersInHierarchy(testIdentifier)
                    .filter(identifier -> !identifier.getSource().isPresent())
                    .map(TestIdentifier::getLegacyReportingName)
                    .anyMatch(legacyReportingName -> legacyReportingName.matches("^\\[.+]$"));
            boolean isTestTemplate = testIdentifier.getLegacyReportingName().matches("^.*\\[\\d+]$");
            // JUnit 6 @ParameterizedClass parents have a ClassSource, so they are missed by
            // hasParameterizedParent, and the method legacy name no longer includes [N] (#3303).
            String uniqueId = testIdentifier.getUniqueId();
            String classTemplateInvocationSuffix = extractInvocationIndexSuffix(uniqueId, "class-template-invocation");
            String testTemplateInvocationSuffix = extractInvocationIndexSuffix(uniqueId, "test-template-invocation");

            boolean parameterized = isParameterized
                    || hasParameterizedParent
                    || isTestTemplate
                    || !classTemplateInvocationSuffix.isEmpty();
            String methodName = methodSource.getMethodName();
            String description = testIdentifier.getLegacyReportingName();
            boolean equalDescriptions = methodDisplay.equals(description);
            boolean hasLegacyDescription = description.startsWith(methodName + '(');
            boolean hasDisplayName = !equalDescriptions || !hasLegacyDescription;
            String methodDesc = parameterized ? description : methodName;
            // Rebuild as [class][method]. A contains() check on the class index alone
            // treated foo()[2] (method #2) as already tagged for class #2, and
            // foo()[1] + class #2 became foo()[1][2] instead of foo()[2][1].
            if (!classTemplateInvocationSuffix.isEmpty()) {
                String desired = classTemplateInvocationSuffix + testTemplateInvocationSuffix;
                if (!methodDesc.endsWith(desired)) {
                    if (!testTemplateInvocationSuffix.isEmpty() && methodDesc.endsWith(testTemplateInvocationSuffix)) {
                        methodDesc =
                                methodDesc.substring(0, methodDesc.length() - testTemplateInvocationSuffix.length())
                                        + desired;
                    } else {
                        methodDesc = methodDesc + classTemplateInvocationSuffix;
                    }
                }
            }
            String methodDisp = hasDisplayName ? methodDisplay : methodDesc;

            // The behavior of methods getLegacyReportingName() and getDisplayName().
            // junit4 || legacy | display
            // ==============||==========|==========
            // normal || m | m
            // param || m[0] | m[0]
            // param+displ || m[displ] | m[displ]

            // junit5 || legacy | display
            // ==============||==========|==========
            // normal || m() | m()
            // normal+displ || m() | displ
            // param || m()[1] | [1] <param>
            // param+displ || m()[1] | displ

            return new ResultDisplay(
                    classLevelName.orElse(source.getClassName()),
                    source.getDisplayName(),
                    methodDesc,
                    methodDisp,
                    classDisplayName,
                    realClassName);
        } else if (testSource.filter(ClassSource.class::isInstance).isPresent()) {
            ClassSource classSource = testSource.map(ClassSource.class::cast).get();
            String className = classSource.getClassName();
            Optional<String> displayNameTagValue = findDisplayNameTagValue(testIdentifier);
            return new ResultDisplay(
                    classLevelName.orElse(className),
                    displayNameTagValue.orElse(className),
                    null,
                    null,
                    classDisplayName, // != null ? classDisplayName : className);
                    className);
        } else {
            String source = testPlan.getParent(testIdentifier)
                    .map(TestIdentifier::getDisplayName)
                    .orElse(display);
            // No class of its own, like a dynamic test with a classpath: source. Inside a nested class it gets
            // that class, so a pass shows the nested @BeforeAll passed. Top-level reports stay as they were.
            TestIdentifier owner = findFirstParentContainerAndSourceClass(testIdentifier);
            String qualifiedClassName = parent == null || owner.getUniqueId().equals(parent.getUniqueId())
                    ? null
                    : owner.getSource()
                            .filter(ClassSource.class::isInstance)
                            .map(s -> ((ClassSource) s).getClassName())
                            .orElse(null);
            return new ResultDisplay(
                    classLevelName.orElse(source), source, display, display, classDisplayName, qualifiedClassName);
        }
    }

    private Optional<String> findDisplayNameTagValue(TestIdentifier testIdentifier) {
        try {
            Class<? extends Annotation> displayNameClazz = (Class<? extends Annotation>)
                    Thread.currentThread().getContextClassLoader().loadClass("org.junit.jupiter.api.DisplayName");
            Optional<?> displayNameAnn = testIdentifier
                    .getSource()
                    .filter(ClassSource.class::isInstance)
                    .map(s -> ((ClassSource) s).getJavaClass())
                    .filter(m -> m.isAnnotationPresent(displayNameClazz))
                    .map(method -> method.getAnnotation(displayNameClazz));

            Method valueMethod = displayNameClazz.getMethod("value");
            return displayNameAnn.map(a -> {
                try {
                    return (String) valueMethod.invoke(a);
                } catch (Throwable e) {
                    return null;
                }
            });
        } catch (Exception e) {
            // very old version of JUnit 5, may not have DisplayName annotation
            return Optional.empty();
        }
    }

    private static class ResultDisplay {
        private String className, displayName, methodSignature, methodDisplayName, classDisplayName, qualifiedClassName;

        ResultDisplay(
                String className,
                String displayName,
                String methodSignature,
                String methodDisplayName,
                String classDisplayName,
                String qualifiedClassName) {
            this.className = className;
            this.displayName = displayName;
            this.methodSignature = methodSignature;
            this.methodDisplayName = methodDisplayName;
            this.classDisplayName = classDisplayName;
            this.qualifiedClassName = qualifiedClassName;
        }

        public String getClassName() {
            return className;
        }

        public String getDisplayName() {
            return displayName;
        }

        public String getMethodSignature() {
            return methodSignature;
        }

        public String getMethodDisplayName() {
            return methodDisplayName;
        }

        public String getClassDisplayName() {
            return classDisplayName;
        }

        public String getQualifiedClassName() {
            return qualifiedClassName;
        }
    }

    /**
     * @return map of tests that failed
     */
    Map<TestIdentifier, TestExecutionResult> getFailures() {
        return failures;
    }

    void setRerunTestIds(Set<UniqueId> rerunTestIds) {
        this.rerunTestIds = unmodifiableSet(new LinkedHashSet<>(rerunTestIds));
    }

    private boolean isRerunTarget(TestIdentifier testIdentifier) {
        if (runMode != RERUN_TEST_AFTER_FAILURE || rerunTestIds.isEmpty()) {
            return true;
        }

        UniqueId candidateId = UniqueId.parse(testIdentifier.getUniqueId());
        return rerunTestIds.stream()
                .anyMatch(failureId -> candidateId.hasPrefix(failureId) || failureId.hasPrefix(candidateId));
    }

    boolean hasFailingTests() {
        return !getFailures().isEmpty();
    }

    void reset() {
        getFailures().clear();
        testPlan = null;
        classContainersWithStartedTests.clear();
        classContainersWithPassedTests.clear();
        reportedContainers.clear();
    }

    @Override
    public void writeTestOutput(OutputReportEntry reportEntry) {
        if (Boolean.TRUE.equals(suppressOutput.get())) {
            return;
        }
        Long testRunId = classMethodIndexer.getLocalIndex();
        runListener.writeTestOutput(new TestOutputReportEntry(reportEntry, runMode, testRunId));
    }

    private void fireStopEvent() {
        if (runMode == RunMode.NORMAL_RUN) {
            stoppable.fireStopEvent();
        }
    }
}
