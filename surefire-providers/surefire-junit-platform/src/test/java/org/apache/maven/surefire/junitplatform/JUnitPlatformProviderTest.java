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

import java.io.PrintStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

import org.apache.maven.surefire.api.provider.ProviderParameters;
import org.apache.maven.surefire.api.report.ReportEntry;
import org.apache.maven.surefire.api.report.ReporterFactory;
import org.apache.maven.surefire.api.report.RunListener;
import org.apache.maven.surefire.api.report.SimpleReportEntry;
import org.apache.maven.surefire.api.report.Stoppable;
import org.apache.maven.surefire.api.report.TestOutputReceiver;
import org.apache.maven.surefire.api.report.TestOutputReportEntry;
import org.apache.maven.surefire.api.report.TestReportListener;
import org.apache.maven.surefire.api.report.TestSetReportEntry;
import org.apache.maven.surefire.api.testset.TestListResolver;
import org.apache.maven.surefire.api.testset.TestRequest;
import org.apache.maven.surefire.api.testset.TestSetFailedException;
import org.apache.maven.surefire.api.util.RunOrderCalculator;
import org.apache.maven.surefire.api.util.ScanResult;
import org.apache.maven.surefire.api.util.TestsToRun;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.engine.JupiterTestEngine;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.discovery.ClassNameFilter;
import org.junit.platform.engine.discovery.ClassSelector;
import org.junit.platform.engine.discovery.UniqueIdSelector;
import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.launcher.EngineFilter;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.LauncherSession;
import org.junit.platform.launcher.LauncherSessionListener;
import org.junit.platform.launcher.PostDiscoveryFilter;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherConfig;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import org.junit.platform.launcher.listeners.TestExecutionSummary;
import org.junit.platform.launcher.listeners.TestExecutionSummary.Failure;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import static java.util.Collections.emptyMap;
import static java.util.Collections.singletonMap;
import static java.util.stream.Collectors.toSet;
import static org.apache.maven.surefire.api.booter.ProviderParameterNames.EXCLUDEDGROUPS_PROP;
import static org.apache.maven.surefire.api.booter.ProviderParameterNames.EXCLUDES_SCAN_LIST;
import static org.apache.maven.surefire.api.booter.ProviderParameterNames.EXCLUDE_JUNIT5_ENGINES_PROP;
import static org.apache.maven.surefire.api.booter.ProviderParameterNames.GROUPS_PROP;
import static org.apache.maven.surefire.api.booter.ProviderParameterNames.INCLUDES_SCAN_LIST;
import static org.apache.maven.surefire.api.booter.ProviderParameterNames.INCLUDE_JUNIT5_ENGINES_PROP;
import static org.apache.maven.surefire.api.booter.ProviderParameterNames.JUNIT4_ONLY_DETECTED;
import static org.apache.maven.surefire.api.report.RunMode.NORMAL_RUN;
import static org.apache.maven.surefire.junitplatform.JUnitPlatformProvider.CLASS_ORDER_DEFAULT;
import static org.apache.maven.surefire.junitplatform.JUnitPlatformProvider.CONFIGURATION_PARAMETERS;
import static org.apache.maven.surefire.junitplatform.JUnitPlatformProvider.METHOD_ORDER_DEFAULT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/**
 * Unit tests for {@link JUnitPlatformProvider}.
 *
 * @since 2.22.0
 */
// some tests set JVM-wide system properties that other test classes would see
@Isolated
public class JUnitPlatformProviderTest {
    @Test
    public void shouldPassSurefireRandomSeedToJupiter() {
        Map<String, String> providerProperties = new HashMap<>();
        providerProperties.put("runOrder", "random");
        providerProperties.put("runOrderRandomSeed", "1234");
        ProviderParameters providerParameters = providerParametersMock();
        when(providerParameters.getProviderProperties()).thenReturn(providerProperties);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

        // DefaultRunOrderCalculator already shuffled the classes, so Jupiter's class orderer must stay unset (#3544)
        assertThat(provider.getConfigurationParameters())
                .containsEntry("junit.jupiter.execution.order.random.seed", "1234")
                .containsEntry(METHOD_ORDER_DEFAULT, "org.junit.jupiter.api.MethodOrderer$Random")
                .doesNotContainKey(CLASS_ORDER_DEFAULT);
    }

    @Test
    public void shouldPreferExplicitJupiterRandomSeed() {
        Map<String, String> providerProperties = new HashMap<>();
        providerProperties.put("runOrder", "random");
        providerProperties.put("runOrderRandomSeed", "1234");
        providerProperties.put(CONFIGURATION_PARAMETERS, "junit.jupiter.execution.order.random.seed=5678");
        ProviderParameters providerParameters = providerParametersMock();
        when(providerParameters.getProviderProperties()).thenReturn(providerProperties);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

        assertThat(provider.getConfigurationParameters())
                .containsEntry("junit.jupiter.execution.order.random.seed", "5678");
    }

    @Test
    public void runOrderShouldSetBothOrderersWhenNoneIsConfigured() {
        ProviderParameters providerParameters = providerParametersMock();
        when(providerParameters.getProviderProperties()).thenReturn(singletonMap("runOrder", "alphabetical"));

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

        assertThat(provider.getConfigurationParameters())
                .containsEntry(METHOD_ORDER_DEFAULT, "org.junit.jupiter.api.MethodOrderer$MethodName")
                .containsEntry(CLASS_ORDER_DEFAULT, "org.junit.jupiter.api.ClassOrderer$ClassName");
    }

    @Test
    public void runOrderShouldKeepClassOrdererFromConfigurationParameters() {
        Map<String, String> providerProperties = new HashMap<>();
        providerProperties.put("runOrder", "alphabetical");
        providerProperties.put(CONFIGURATION_PARAMETERS, CLASS_ORDER_DEFAULT + "=com.acme.MyOrderer");
        ProviderParameters providerParameters = providerParametersMock();
        when(providerParameters.getProviderProperties()).thenReturn(providerProperties);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

        assertThat(provider.getConfigurationParameters())
                .containsEntry(CLASS_ORDER_DEFAULT, "com.acme.MyOrderer")
                .containsEntry(METHOD_ORDER_DEFAULT, "org.junit.jupiter.api.MethodOrderer$MethodName");
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    public void runOrderShouldKeepClassOrdererFromSystemProperty() {
        ProviderParameters providerParameters = providerParametersMock();
        when(providerParameters.getProviderProperties()).thenReturn(singletonMap("runOrder", "alphabetical"));

        System.setProperty(CLASS_ORDER_DEFAULT, "com.acme.MyOrderer");
        try {
            JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

            // left out, so JUnit uses the system property
            assertThat(provider.getConfigurationParameters())
                    .doesNotContainKey(CLASS_ORDER_DEFAULT)
                    .containsEntry(METHOD_ORDER_DEFAULT, "org.junit.jupiter.api.MethodOrderer$MethodName");
        } finally {
            System.clearProperty(CLASS_ORDER_DEFAULT);
        }
    }

    @Test
    public void rerunsClassSourceTestByClassWithUniqueIdFilter() {
        RunListenerAdapter adapter = new RunListenerAdapter(runListenerMock(), Stoppable.NOOP);
        UniqueId parentId = UniqueId.forEngine("junit-vintage")
                .append("runner", TestClass1.class.getName())
                .append("test", "parameterized");
        UniqueId failedId = parentId.append("test", "[0]");
        TestDescriptor failedTest = testDescriptor(failedId, ClassSource.from(TestClass1.class));
        adapter.getFailures().put(TestIdentifier.from(failedTest), TestExecutionResult.failed(new AssertionError()));

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParametersMock());
        LauncherDiscoveryRequest request = provider.buildLauncherDiscoveryRequestForRerunFailures(adapter);

        assertThat(request.getSelectorsByType(ClassSelector.class))
                .extracting(ClassSelector::getClassName)
                .containsExactly(TestClass1.class.getName());
        assertThat(request.getSelectorsByType(UniqueIdSelector.class)).isEmpty();

        PostDiscoveryFilter filter = request.getPostDiscoveryFilters().get(0);
        TestDescriptor parent = testDescriptor(parentId, ClassSource.from(TestClass1.class));
        TestDescriptor sibling = testDescriptor(parentId.append("test", "[1]"), ClassSource.from(TestClass1.class));
        assertThat(filter.apply(parent).included()).isTrue();
        assertThat(filter.apply(failedTest).included()).isTrue();
        assertThat(filter.apply(sibling).included()).isFalse();
    }

    private static TestDescriptor testDescriptor(UniqueId uniqueId, ClassSource source) {
        return new AbstractTestDescriptor(uniqueId, uniqueId.toString(), source) {
            @Override
            public Type getType() {
                return Type.TEST;
            }
        };
    }

    @Test
    public void shouldFailClassOnBeforeAll() throws Exception {
        TestReportListener<TestOutputReportEntry> listener = mock(TestReportListener.class);

        RunListenerAdapter adapter = new RunListenerAdapter(listener, Stoppable.NOOP);
        adapter.setRunMode(NORMAL_RUN);

        JUnitPlatformProvider provider =
                new JUnitPlatformProvider(providerParametersMock(), createLauncherSessionWithListeners(adapter));

        ArgumentCaptor<ReportEntry> testCaptor = ArgumentCaptor.forClass(ReportEntry.class);
        ArgumentCaptor<TestSetReportEntry> testSetCaptor = ArgumentCaptor.forClass(TestSetReportEntry.class);

        TestsToRun testsToRun = newTestsToRun(FailingBeforeAllJupiterTest.class);
        invokeProvider(provider, testsToRun);
        InOrder inOrder = inOrder(listener);
        inOrder.verify(listener, times(1)).testSetStarting(testSetCaptor.capture());
        inOrder.verify(listener, never()).testStarting(any(ReportEntry.class));
        inOrder.verify(listener, times(1)).testFailed(testCaptor.capture());
        inOrder.verify(listener, times(1)).testSetCompleted(testSetCaptor.capture());

        assertThat(testSetCaptor.getAllValues()).hasSize(2);

        assertThat(testSetCaptor.getAllValues().get(0).getSourceName())
                .isEqualTo(FailingBeforeAllJupiterTest.class.getName());

        assertThat(testSetCaptor.getAllValues().get(0).getName()).isNull();

        assertThat(testCaptor.getAllValues()).hasSize(1);

        assertThat(testCaptor.getValue().getSourceName()).isEqualTo(FailingBeforeAllJupiterTest.class.getName());

        assertThat(testCaptor.getValue().getName()).isEqualTo("initializationError");

        assertThat(testSetCaptor.getAllValues().get(1).getSourceName())
                .isEqualTo(FailingBeforeAllJupiterTest.class.getName());

        assertThat(testSetCaptor.getAllValues().get(1).getName()).isNull();
    }

    @Test
    public void shouldErrorClassOnBeforeAll() throws Exception {
        TestReportListener<TestOutputReportEntry> listener = mock(TestReportListener.class);

        RunListenerAdapter adapter = new RunListenerAdapter(listener, Stoppable.NOOP);
        adapter.setRunMode(NORMAL_RUN);

        JUnitPlatformProvider provider =
                new JUnitPlatformProvider(providerParametersMock(), createLauncherSessionWithListeners(adapter));

        ArgumentCaptor<ReportEntry> testCaptor = ArgumentCaptor.forClass(ReportEntry.class);
        ArgumentCaptor<TestSetReportEntry> testSetCaptor = ArgumentCaptor.forClass(TestSetReportEntry.class);

        TestsToRun testsToRun = newTestsToRun(FailingWithErrorBeforeAllJupiterTest.class);
        invokeProvider(provider, testsToRun);
        InOrder inOrder = inOrder(listener);
        inOrder.verify(listener, times(1)).testSetStarting(testSetCaptor.capture());
        inOrder.verify(listener, never()).testStarting(any(ReportEntry.class));
        inOrder.verify(listener, times(1)).testError(testCaptor.capture());
        inOrder.verify(listener, times(1)).testSetCompleted(testSetCaptor.capture());

        assertThat(testSetCaptor.getAllValues()).hasSize(2);

        assertThat(testSetCaptor.getAllValues().get(0).getSourceName())
                .isEqualTo(FailingWithErrorBeforeAllJupiterTest.class.getName());

        assertThat(testSetCaptor.getAllValues().get(0).getName()).isNull();

        assertThat(testCaptor.getAllValues()).hasSize(1);

        assertThat(testCaptor.getValue().getSourceName())
                .isEqualTo(FailingWithErrorBeforeAllJupiterTest.class.getName());

        assertThat(testCaptor.getValue().getName()).isEqualTo("initializationError");

        assertThat(testSetCaptor.getAllValues().get(1).getSourceName())
                .isEqualTo(FailingWithErrorBeforeAllJupiterTest.class.getName());

        assertThat(testSetCaptor.getAllValues().get(1).getName()).isNull();
    }

    @Test
    public void shouldErrorClassOnAfterAll() throws Exception {
        TestReportListener<TestOutputReportEntry> listener = mock(TestReportListener.class);

        RunListenerAdapter adapter = new RunListenerAdapter(listener, Stoppable.NOOP);
        adapter.setRunMode(NORMAL_RUN);

        JUnitPlatformProvider provider =
                new JUnitPlatformProvider(providerParametersMock(), createLauncherSessionWithListeners(adapter));

        ArgumentCaptor<ReportEntry> testCaptor = ArgumentCaptor.forClass(ReportEntry.class);
        ArgumentCaptor<TestSetReportEntry> testSetCaptor = ArgumentCaptor.forClass(TestSetReportEntry.class);

        TestsToRun testsToRun = newTestsToRun(FailingWithErrorAfterAllJupiterTest.class);
        invokeProvider(provider, testsToRun);
        InOrder inOrder = inOrder(listener);
        inOrder.verify(listener, times(1)).testSetStarting(testSetCaptor.capture());
        inOrder.verify(listener, times(1)).testStarting(any(ReportEntry.class));
        inOrder.verify(listener, times(1)).testSucceeded(any(ReportEntry.class));
        inOrder.verify(listener, times(1)).testError(testCaptor.capture());
        inOrder.verify(listener, times(1)).testSetCompleted(testSetCaptor.capture());

        assertThat(testCaptor.getValue().getSourceName())
                .isEqualTo(FailingWithErrorAfterAllJupiterTest.class.getName());
        // AfterAll must be reported as executionError (not initializationError) so reporters
        // keep it as a real error instead of a flaky BeforeAll (#3412).
        assertThat(testCaptor.getValue().getName()).isEqualTo("executionError");
        // Teardown failures must not be recorded for rerun of already-passing tests
        assertThat(adapter.hasFailingTests()).isFalse();
    }

    @Test
    public void getSuitesReturnsScannedClasses() {
        ProviderParameters providerParameters = providerParametersMock(TestClass1.class, TestClass2.class);
        List<LauncherSession> createdSessions = new ArrayList<>();
        LauncherSessionFactory launcherSessionFactory = spyingLauncherSessionFactory(createdSessions);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters, launcherSessionFactory);

        assertThat(provider.getSuites()).containsOnly(TestClass1.class, TestClass2.class);
        assertThat(createdSessions).hasSize(1);
        verify(createdSessions.get(0)).close();
    }

    @Test
    public void invokeThrowsForWrongForkTestSet() {
        ProviderParameters providerParameters = providerParametersMock(Integer.class);
        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

        assertThrows(IllegalArgumentException.class, () -> invokeProvider(provider, "wrong forkTestSet"));
    }

    @Test
    public void allGivenTestsToRunAreInvoked() throws Exception {
        TestPlanSummaryListener executionListener = new TestPlanSummaryListener();

        JUnitPlatformProvider provider = new JUnitPlatformProvider(
                providerParametersMock(), createLauncherSessionWithListeners(executionListener));

        TestsToRun testsToRun = newTestsToRun(TestClass1.class, TestClass2.class);
        invokeProvider(provider, testsToRun);

        assertThat(executionListener.summaries).hasSize(1);
        TestExecutionSummary summary = executionListener.summaries.get(0);
        assertEquals(TestClass1.TESTS_FOUND + TestClass2.TESTS_FOUND, summary.getTestsFoundCount());
        assertEquals(TestClass1.TESTS_STARTED + TestClass2.TESTS_STARTED, summary.getTestsStartedCount());
        assertEquals(TestClass1.TESTS_SKIPPED + TestClass2.TESTS_SKIPPED, summary.getTestsSkippedCount());
        assertEquals(TestClass1.TESTS_SUCCEEDED + TestClass2.TESTS_SUCCEEDED, summary.getTestsSucceededCount());
        assertEquals(TestClass1.TESTS_ABORTED + TestClass2.TESTS_ABORTED, summary.getTestsAbortedCount());
        assertEquals(TestClass1.TESTS_FAILED + TestClass2.TESTS_FAILED, summary.getTestsFailedCount());
    }

    @Test
    public void junit4OnlyProjectRunsOneTestClassPerLaunch() throws Exception {
        ProviderParameters parameters = providerParametersMock();
        when(parameters.getProviderProperties()).thenReturn(singletonMap(JUNIT4_ONLY_DETECTED, "true"));
        TestPlanSummaryListener executionListener = new TestPlanSummaryListener();
        JUnitPlatformProvider provider =
                new JUnitPlatformProvider(parameters, createLauncherSessionWithListeners(executionListener));

        invokeProvider(provider, newTestsToRun(TestClass1.class, TestClass2.class));

        assertThat(executionListener.summaries).hasSize(2);
        assertEquals(TestClass1.TESTS_FOUND, executionListener.summaries.get(0).getTestsFoundCount());
        assertEquals(TestClass2.TESTS_FOUND, executionListener.summaries.get(1).getTestsFoundCount());
    }

    @Test
    public void junit4OnlyProjectRunningClassesInParallelKeepsOneLaunch() throws Exception {
        Map<String, String> properties = new HashMap<>();
        properties.put(JUNIT4_ONLY_DETECTED, "true");
        properties.put("junit.vintage.execution.parallel.enabled", "true");
        properties.put("junit.vintage.execution.parallel.classes", "true");
        ProviderParameters parameters = providerParametersMock();
        when(parameters.getProviderProperties()).thenReturn(properties);
        TestPlanSummaryListener executionListener = new TestPlanSummaryListener();
        JUnitPlatformProvider provider =
                new JUnitPlatformProvider(parameters, createLauncherSessionWithListeners(executionListener));

        invokeProvider(provider, newTestsToRun(TestClass1.class, TestClass2.class));

        assertThat(executionListener.summaries).hasSize(1);
        assertEquals(
                TestClass1.TESTS_FOUND + TestClass2.TESTS_FOUND,
                executionListener.summaries.get(0).getTestsFoundCount());
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    public void junit4OnlyProjectRunningClassesInParallelFromSystemPropertiesKeepsOneLaunch() throws Exception {
        ProviderParameters parameters = providerParametersMock();
        when(parameters.getProviderProperties()).thenReturn(singletonMap(JUNIT4_ONLY_DETECTED, "true"));

        assertThat(launchesWithVintageParallelClassesSystemProperties(parameters))
                .hasSize(1);
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    public void junit4OnlyProjectKeepsParallelDisabledInPomOverSystemProperties() throws Exception {
        Map<String, String> properties = new HashMap<>();
        properties.put(JUNIT4_ONLY_DETECTED, "true");
        properties.put(CONFIGURATION_PARAMETERS, "junit.vintage.execution.parallel.enabled=false");
        ProviderParameters parameters = providerParametersMock();
        when(parameters.getProviderProperties()).thenReturn(properties);

        assertThat(launchesWithVintageParallelClassesSystemProperties(parameters))
                .hasSize(2);
    }

    // system properties are read the same way as junit-platform.properties
    private List<TestExecutionSummary> launchesWithVintageParallelClassesSystemProperties(ProviderParameters parameters)
            throws Exception {
        TestPlanSummaryListener executionListener = new TestPlanSummaryListener();
        JUnitPlatformProvider provider =
                new JUnitPlatformProvider(parameters, createLauncherSessionWithListeners(executionListener));
        System.setProperty("junit.vintage.execution.parallel.enabled", "true");
        System.setProperty("junit.vintage.execution.parallel.classes", "true");
        try {
            invokeProvider(provider, newTestsToRun(TestClass1.class, TestClass2.class));
        } finally {
            System.clearProperty("junit.vintage.execution.parallel.enabled");
            System.clearProperty("junit.vintage.execution.parallel.classes");
        }
        return executionListener.summaries;
    }

    @Test
    public void junit4OnlyProjectRerunsFailingTestsAfterTheLastClass() throws Exception {
        ProviderParameters parameters = providerParametersMock();
        when(parameters.getProviderProperties()).thenReturn(singletonMap(JUNIT4_ONLY_DETECTED, "true"));
        when(parameters.getTestRequest().getRerunFailingTestsCount()).thenReturn(1);
        TestPlanSummaryListener executionListener = new TestPlanSummaryListener();
        JUnitPlatformProvider provider =
                new JUnitPlatformProvider(parameters, createLauncherSessionWithListeners(executionListener));

        invokeProvider(provider, newTestsToRun(TestClass1.class, TestClass2.class));

        assertThat(executionListener.summaries).hasSize(3);
        TestExecutionSummary rerun = executionListener.summaries.get(2);
        assertEquals(TestClass1.TESTS_FAILED + TestClass2.TESTS_FAILED, rerun.getTestsFoundCount());
    }

    @Test
    public void singleTestClassIsInvoked() throws Exception {
        TestPlanSummaryListener executionListener = new TestPlanSummaryListener();

        JUnitPlatformProvider provider = new JUnitPlatformProvider(
                providerParametersMock(), createLauncherSessionWithListeners(executionListener));

        invokeProvider(provider, TestClass1.class);

        assertThat(executionListener.summaries).hasSize(1);
        TestExecutionSummary summary = executionListener.summaries.get(0);
        assertEquals(TestClass1.TESTS_FOUND, summary.getTestsFoundCount());
        assertEquals(TestClass1.TESTS_STARTED, summary.getTestsStartedCount());
        assertEquals(TestClass1.TESTS_SKIPPED, summary.getTestsSkippedCount());
        assertEquals(TestClass1.TESTS_SUCCEEDED, summary.getTestsSucceededCount());
        assertEquals(TestClass1.TESTS_ABORTED, summary.getTestsAbortedCount());
        assertEquals(TestClass1.TESTS_FAILED, summary.getTestsFailedCount());
    }

    @Test
    public void singleTestClassIsInvokedLazily() throws Exception {
        TestPlanSummaryListener executionListener = new TestPlanSummaryListener();

        JUnitPlatformProvider provider = new JUnitPlatformProvider(
                providerParametersMock(), createLauncherSessionWithListeners(executionListener));

        invokeProvider(provider, newTestsToRunLazily(TestClass1.class));

        assertThat(executionListener.summaries).hasSize(1);
        TestExecutionSummary summary = executionListener.summaries.get(0);
        assertEquals(TestClass1.TESTS_FOUND, summary.getTestsFoundCount());
        assertEquals(TestClass1.TESTS_STARTED, summary.getTestsStartedCount());
        assertEquals(TestClass1.TESTS_SKIPPED, summary.getTestsSkippedCount());
        assertEquals(TestClass1.TESTS_SUCCEEDED, summary.getTestsSucceededCount());
        assertEquals(TestClass1.TESTS_ABORTED, summary.getTestsAbortedCount());
        assertEquals(TestClass1.TESTS_FAILED, summary.getTestsFailedCount());
    }

    @Test
    public void failingTestCaseAfterRerun() throws Exception {
        ProviderParameters parameters = providerParametersMock();
        // Mock the rerun variable
        when(parameters.getTestRequest().getRerunFailingTestsCount()).thenReturn(1);

        TestPlanSummaryListener executionListener = new TestPlanSummaryListener();

        JUnitPlatformProvider provider =
                new JUnitPlatformProvider(parameters, createLauncherSessionWithListeners(executionListener));

        invokeProvider(provider, TestClass2.class);

        assertThat(executionListener.summaries).hasSize(2);
        TestExecutionSummary summary = executionListener.summaries.get(0);
        assertEquals(TestClass2.TESTS_FOUND, summary.getTestsFoundCount());
        assertEquals(TestClass2.TESTS_STARTED, summary.getTestsStartedCount());
        assertEquals(TestClass2.TESTS_SKIPPED, summary.getTestsSkippedCount());
        assertEquals(TestClass2.TESTS_SUCCEEDED, summary.getTestsSucceededCount());
        assertEquals(TestClass2.TESTS_ABORTED, summary.getTestsAbortedCount());
        assertEquals(TestClass2.TESTS_FAILED, summary.getTestsFailedCount());

        // Should only be re-running one unit test
        // - And it should only fail
        summary = executionListener.summaries.get(1);
        assertEquals(1, summary.getTestsFoundCount());
        assertEquals(1, summary.getTestsStartedCount());
        assertEquals(0, summary.getTestsSkippedCount());
        assertEquals(0, summary.getTestsSucceededCount());
        assertEquals(0, summary.getTestsAbortedCount());
        assertEquals(1, summary.getTestsFailedCount());
    }

    @Test
    public void rerunStillFailing() throws Exception {
        ProviderParameters parameters = providerParametersMock();
        // Mock the rerun variable
        when(parameters.getTestRequest().getRerunFailingTestsCount()).thenReturn(2);

        TestPlanSummaryListener executionListener = new TestPlanSummaryListener();

        JUnitPlatformProvider provider =
                new JUnitPlatformProvider(parameters, createLauncherSessionWithListeners(executionListener));

        // 3 unit tests:
        // - fail always
        // - fail twice (pass on 2nd rerun)
        // - pass always
        invokeProvider(provider, TestClass4.class);

        assertThat(executionListener.summaries).hasSize(3);
        TestExecutionSummary summary = executionListener.summaries.get(0);
        assertEquals(6, summary.getTestsFoundCount());
        assertEquals(5, summary.getTestsStartedCount());
        assertEquals(1, summary.getTestsSkippedCount());
        assertEquals(1, summary.getTestsSucceededCount());
        assertEquals(1, summary.getTestsAbortedCount());
        assertEquals(3, summary.getTestsFailedCount());
        Set<String> failDisplays = new HashSet<>();
        for (TestExecutionSummary.Failure failure : summary.getFailures()) {
            failDisplays.add(failure.getTestIdentifier().getDisplayName());
        }
        assertEquals(3, failDisplays.size());
        assertTrue(failDisplays.contains("Fails twice"));
        assertTrue(failDisplays.contains("testAlwaysFail()"));
        assertTrue(failDisplays.contains("testAlwaysError()"));

        // Should rerun both of the failures
        summary = executionListener.summaries.get(1);
        assertEquals(3, summary.getTestsFoundCount());
        assertEquals(3, summary.getTestsStartedCount());
        assertEquals(0, summary.getTestsSkippedCount());
        assertEquals(0, summary.getTestsSucceededCount());
        assertEquals(0, summary.getTestsAbortedCount());
        assertEquals(3, summary.getTestsFailedCount());
        failDisplays.clear();
        for (TestExecutionSummary.Failure failure : summary.getFailures()) {
            failDisplays.add(failure.getTestIdentifier().getDisplayName());
        }
        assertEquals(3, failDisplays.size());
        assertTrue(failDisplays.contains("Fails twice"));
        assertTrue(failDisplays.contains("testAlwaysFail()"));
        assertTrue(failDisplays.contains("testAlwaysError()"));

        // now only one failure should remain
        summary = executionListener.summaries.get(2);
        assertEquals(3, summary.getTestsFoundCount());
        assertEquals(3, summary.getTestsStartedCount());
        assertEquals(0, summary.getTestsSkippedCount());
        assertEquals(1, summary.getTestsSucceededCount());
        assertEquals(0, summary.getTestsAbortedCount());
        assertEquals(2, summary.getTestsFailedCount());
        failDisplays.clear();
        for (TestExecutionSummary.Failure failure : summary.getFailures()) {
            failDisplays.add(failure.getTestIdentifier().getDisplayName());
        }
        assertEquals(2, failDisplays.size());
        assertTrue(failDisplays.contains("testAlwaysFail()"));
        assertTrue(failDisplays.contains("testAlwaysError()"));
    }

    @Test
    public void rerunWithSuccess() throws Exception {
        ProviderParameters parameters = providerParametersMock();
        // Mock the rerun variable
        when(parameters.getTestRequest().getRerunFailingTestsCount()).thenReturn(2);
        when(parameters.getProviderProperties())
                .thenReturn(singletonMap(
                        JUnitPlatformProvider.CONFIGURATION_PARAMETERS, "forkCount = 1\nreuseForks = true"));

        TestPlanSummaryListener executionListener = new TestPlanSummaryListener();

        JUnitPlatformProvider provider =
                new JUnitPlatformProvider(parameters, createLauncherSessionWithListeners(executionListener));

        invokeProvider(provider, TestClass5.class);

        assertThat(executionListener.summaries).hasSize(3);
        TestExecutionSummary summary = executionListener.summaries.get(0);
        assertEquals(1, summary.getTestsFoundCount());
        assertEquals(1, summary.getTestsStartedCount());
        assertEquals(0, summary.getTestsSucceededCount());
        assertEquals(1, summary.getTestsFailedCount());

        summary = executionListener.summaries.get(1);
        assertEquals(1, summary.getTestsFoundCount());
        assertEquals(1, summary.getTestsStartedCount());
        assertEquals(0, summary.getTestsSucceededCount());
        assertEquals(1, summary.getTestsFailedCount());

        summary = executionListener.summaries.get(2);
        assertEquals(1, summary.getTestsFoundCount());
        assertEquals(1, summary.getTestsStartedCount());
        assertEquals(1, summary.getTestsSucceededCount());
        assertEquals(0, summary.getTestsFailedCount());
    }

    @Test
    public void runDisplayNameTest() throws Exception {
        ProviderParameters parameters = providerParametersMock();

        TestReportListener<TestOutputReportEntry> listener = mock(TestReportListener.class);
        ArgumentCaptor<ReportEntry> entryCaptor = ArgumentCaptor.forClass(ReportEntry.class);
        RunListenerAdapter adapter = new RunListenerAdapter(listener, Stoppable.NOOP);
        adapter.setRunMode(NORMAL_RUN);

        JUnitPlatformProvider provider =
                new JUnitPlatformProvider(parameters, createLauncherSessionWithListeners(adapter));

        invokeProvider(provider, DisplayNameTest.class);

        verify(listener, times(1)).testStarting(entryCaptor.capture());
        List<ReportEntry> reportEntries = entryCaptor.getAllValues();

        assertEquals(1, reportEntries.size());

        assertEquals(DisplayNameTest.class.getName(), reportEntries.get(0).getSourceName());
        assertEquals("<< ✨ >>", reportEntries.get(0).getSourceText());
        assertEquals("test1", reportEntries.get(0).getName());
        assertEquals("73$71 ✔", reportEntries.get(0).getNameText());
    }

    @Test
    public void runNestingTest() throws Exception {
        ProviderParameters parameters = providerParametersMock();

        TestReportListener<TestOutputReportEntry> listener = mock(TestReportListener.class);
        ArgumentCaptor<ReportEntry> entryCaptor = ArgumentCaptor.forClass(ReportEntry.class);
        RunListenerAdapter adapter = new RunListenerAdapter(listener, Stoppable.NOOP);
        adapter.setRunMode(NORMAL_RUN);

        JUnitPlatformProvider provider =
                new JUnitPlatformProvider(parameters, createLauncherSessionWithListeners(adapter));

        invokeProvider(provider, NestingTest.class);

        verify(listener, times(2)).testStarting(entryCaptor.capture());
        List<ReportEntry> reportEntries = entryCaptor.getAllValues();

        assertEquals(2, reportEntries.size());

        assertEquals(NestingTest.class.getName(), reportEntries.get(0).getSourceName());
        assertEquals(
                NestingTest.Level1NestedTest.class.getName(),
                reportEntries.get(0).getSourceText());
        assertEquals("level1test", reportEntries.get(0).getName());
        assertNull(reportEntries.get(0).getNameText());

        assertEquals(NestingTest.class.getName(), reportEntries.get(1).getSourceName());
        assertEquals(
                NestingTest.Level1NestedTest.Level2NestedTest.class.getName(),
                reportEntries.get(1).getSourceText());
        assertEquals("level2test", reportEntries.get(1).getName());
        assertNull(reportEntries.get(1).getNameText());
    }

    @Test
    public void runsDirectlySelectedNestedClass() throws Exception {
        assertDirectNestedClassSelection(NestingTest.Level1NestedTest.Level2NestedTest.class.getName());
    }

    @Test
    public void runsDirectlySelectedNestedClassWithRegexInclude() throws Exception {
        String className = NestingTest.Level1NestedTest.Level2NestedTest.class.getName();
        assertDirectNestedClassSelection("%regex[" + Pattern.quote(className) + "]");
    }

    @Test
    public void doesNotTreatDollarAsNestedClassSeparator() {
        TestListResolver testListResolver = new TestListResolver(LegalDollarClass$Test.class.getName());
        ProviderParameters parameters = providerParametersMock(testListResolver, LegalDollarClass$Test.class);
        when(parameters.getProviderProperties())
                .thenReturn(singletonMap(INCLUDES_SCAN_LIST, LegalDollarClass$Test.class.getName()));

        JUnitPlatformProvider provider = new JUnitPlatformProvider(parameters);

        assertThat(provider.getFilters()).hasSize(1);
        ClassNameFilter includeFilter = (ClassNameFilter) provider.getFilters()[0];
        assertTrue(includeFilter.apply(LegalDollarClass$Test.class.getName()).included());
        assertFalse(includeFilter.apply(LegalDollarClass.class.getName()).included());
    }

    @Test
    public void includesClassMatchedByIncludePatternWithPackageDirectory() {
        ClassNameFilter filter = scanListFilter(
                singletonMap(INCLUDES_SCAN_LIST, "org/apache/maven/surefire/junitplatform/**/*AlphaTestClass.java"));

        assertTrue(filter.apply(AlphaTestClass.class.getName()).included());
        assertFalse(filter.apply(BetaTestClass.class.getName()).included());
    }

    @Test
    public void includesClassMatchedByIncludePatternWithMultipleWildcardDirectories() {
        ClassNameFilter filter = scanListFilter(singletonMap(INCLUDES_SCAN_LIST, "**/junitplatform/**/*.java"));

        assertTrue(filter.apply(AlphaTestClass.class.getName()).included());
        assertFalse(filter.apply(TestListResolver.class.getName()).included());
    }

    @Test
    public void evaluatesRegexIncludeAgainstTheClassFilePath() {
        ClassNameFilter filter = scanListFilter(singletonMap(INCLUDES_SCAN_LIST, "%regex[.*AlphaTestClass\\.class]"));

        assertTrue(filter.apply(AlphaTestClass.class.getName()).included());
        assertFalse(filter.apply(BetaTestClass.class.getName()).included());

        // a regex written for the dot separated class name does not fully match "<path>/AlphaTestClass.class"
        ClassNameFilter classNameRegexFilter =
                scanListFilter(singletonMap(INCLUDES_SCAN_LIST, "%regex[.*AlphaTestClass]"));

        assertFalse(classNameRegexFilter.apply(AlphaTestClass.class.getName()).included());
    }

    @Test
    public void excludesClassMatchedByExcludePatternWithPackageDirectory() {
        ClassNameFilter filter =
                scanListFilter(singletonMap(EXCLUDES_SCAN_LIST, "org/apache/maven/surefire/**/*BetaTestClass.java"));

        assertFalse(filter.apply(BetaTestClass.class.getName()).included());
        assertTrue(filter.apply(AlphaTestClass.class.getName()).included());
    }

    @Test
    public void excludesClassWhoseNameContainsDollarByTheDefaultExcludePattern() {
        ClassNameFilter filter = scanListFilter(singletonMap(EXCLUDES_SCAN_LIST, "**/*$*"));

        assertFalse(filter.apply(LegalDollarClass$Test.class.getName()).included());
        assertTrue(filter.apply(LegalDollarClass.class.getName()).included());
    }

    @Test
    public void includesClassSelectedByFullyQualifiedOrSimpleClassName() {
        String fullyQualifiedName = AlphaTestClass.class.getName();

        for (String pattern : Arrays.asList(fullyQualifiedName, AlphaTestClass.class.getSimpleName())) {
            ClassNameFilter filter = scanListFilter(singletonMap(INCLUDES_SCAN_LIST, pattern));

            assertTrue(filter.apply(fullyQualifiedName).included(), pattern);
            assertFalse(filter.apply(BetaTestClass.class.getName()).included(), pattern);
        }
    }

    @Test
    public void includesClassSelectedTogetherWithItsTestMethods() {
        String fullyQualifiedName = AlphaTestClass.class.getName();

        for (String pattern : Arrays.asList(fullyQualifiedName + "#someMethod", fullyQualifiedName + "#m1+m2")) {
            ClassNameFilter filter = scanListFilter(singletonMap(INCLUDES_SCAN_LIST, pattern));

            assertTrue(filter.apply(fullyQualifiedName).included(), pattern);
            assertFalse(filter.apply(BetaTestClass.class.getName()).included(), pattern);
        }
    }

    @Test
    public void includesEveryClassOfACommaSeparatedSelection() {
        ClassNameFilter filter = scanListFilter(singletonMap(
                INCLUDES_SCAN_LIST, AlphaTestClass.class.getName() + "," + GammaTestClass.class.getSimpleName()));

        assertTrue(filter.apply(AlphaTestClass.class.getName()).included());
        assertTrue(filter.apply(GammaTestClass.class.getName()).included());
        assertFalse(filter.apply(BetaTestClass.class.getName()).included());
    }

    @Test
    public void excludesClassSelectedWithALeadingExclamationMark() {
        ClassNameFilter filter = scanListFilter(singletonMap(INCLUDES_SCAN_LIST, "!" + BetaTestClass.class.getName()));

        assertFalse(filter.apply(BetaTestClass.class.getName()).included());
        assertTrue(filter.apply(AlphaTestClass.class.getName()).included());
    }

    @Test
    public void includesEveryClassWhenOnlyATestMethodIsSelected() {
        ClassNameFilter filter = scanListFilter(singletonMap(INCLUDES_SCAN_LIST, "#someMethod"));

        assertTrue(filter.apply(AlphaTestClass.class.getName()).included());
        assertTrue(filter.apply(BetaTestClass.class.getName()).included());
    }

    @Test
    public void includesEnclosingClassOfAScannedNestedClassRejectedByAnExcludePattern() {
        ClassNameFilter filter =
                scanListFilter(singletonMap(EXCLUDES_SCAN_LIST, "**/*$*"), NestingTest.Level1NestedTest.class);

        assertTrue(filter.apply(NestingTest.class.getName()).included());
        assertFalse(filter.apply(LegalDollarClass$Test.class.getName()).included());
    }

    @Test
    public void looksUpEnclosingClassesOnlyWhenAClassIsRejectedByThePatterns() {
        String nestedClassName = NestingTest.Level1NestedTest.class.getName();
        List<String> loadedClassNames = new ArrayList<>();
        ClassLoader recordingClassLoader = new ClassLoader(JUnitPlatformProviderTest.class.getClassLoader()) {
            @Override
            public Class<?> loadClass(String name) throws ClassNotFoundException {
                loadedClassNames.add(name);
                return super.loadClass(name);
            }
        };

        ClassNameFilter filter = scanListFilter(
                singletonMap(INCLUDES_SCAN_LIST, nestedClassName),
                recordingClassLoader,
                NestingTest.Level1NestedTest.class);

        assertTrue(filter.apply(nestedClassName).included());
        assertThat(loadedClassNames).doesNotContain(nestedClassName);

        assertTrue(filter.apply(NestingTest.class.getName()).included());
        assertThat(loadedClassNames).contains(nestedClassName);
    }

    @Test
    public void includesEnclosingClassWhenTheScannedClassCannotBeInspected() {
        String nestedClassName = NestingTest.Level1NestedTest.class.getName();
        ClassLoader failingClassLoader = new ClassLoader(JUnitPlatformProviderTest.class.getClassLoader()) {
            @Override
            public Class<?> loadClass(String name) throws ClassNotFoundException {
                if (name.equals(nestedClassName)) {
                    throw new IllegalAccessError("failed to access a class from " + name);
                }
                return super.loadClass(name);
            }
        };

        ClassNameFilter filter = scanListFilter(
                singletonMap(INCLUDES_SCAN_LIST, nestedClassName),
                failingClassLoader,
                NestingTest.Level1NestedTest.class);

        assertTrue(filter.apply(NestingTest.class.getName()).included());
        assertFalse(filter.apply(LegalDollarClass.class.getName()).included());
    }

    /**
     * On Java 8 and 11, {@code getEnclosingClass()} fails for some of these member classes, because their outer
     * class lists a class in its {@code InnerClasses} that it is not allowed to access (#3511).
     */
    @Test
    public void includesEnclosingClassWhenItsInnerClassesListAnInaccessibleClass() {
        String includes = String.join(
                ",",
                OuterWithInaccessibleReference.First.class.getName(),
                OuterWithInaccessibleReference.Second.class.getName(),
                OuterWithInaccessibleReference.Third.class.getName());

        ClassNameFilter filter = scanListFilter(
                singletonMap(INCLUDES_SCAN_LIST, includes),
                OuterWithInaccessibleReference.First.class,
                OuterWithInaccessibleReference.Second.class,
                OuterWithInaccessibleReference.Third.class);

        assertTrue(filter.apply(OuterWithInaccessibleReference.class.getName()).included());
    }

    @Test
    public void appliesExcludePatternsOnTopOfIncludePatterns() {
        Map<String, String> scanList = new HashMap<>();
        scanList.put(INCLUDES_SCAN_LIST, "**/AlphaTestClass.java,**/BetaTestClass.java");
        scanList.put(EXCLUDES_SCAN_LIST, "**/BetaTestClass.java,**/GammaTestClass.java");

        ClassNameFilter filter = scanListFilter(scanList);

        assertTrue(filter.apply(AlphaTestClass.class.getName()).included());
        assertFalse(filter.apply(BetaTestClass.class.getName()).included());
        assertFalse(filter.apply(GammaTestClass.class.getName()).included());
    }

    @Test
    public void evaluatesAntAndRegexIncludePatternsAsAlternatives() {
        ClassNameFilter filter = scanListFilter(
                singletonMap(INCLUDES_SCAN_LIST, "**/AlphaTestClass.java,%regex[.*BetaTestClass\\.class]"));

        assertTrue(filter.apply(AlphaTestClass.class.getName()).included());
        assertTrue(filter.apply(BetaTestClass.class.getName()).included());
        assertFalse(filter.apply(GammaTestClass.class.getName()).included());
    }

    @Test
    public void includesClassWhenOnlyOneOfItsTestMethodsIsExcluded() {
        ClassNameFilter filter = scanListFilter(
                singletonMap(INCLUDES_SCAN_LIST, "!" + AlphaTestClass.class.getSimpleName() + "#someMethod"));

        assertTrue(filter.apply(AlphaTestClass.class.getName()).included());
        assertTrue(filter.apply(BetaTestClass.class.getName()).included());
    }

    private static ClassNameFilter scanListFilter(Map<String, String> scanListProperties) {
        return scanListFilter(scanListProperties, new Class<?>[0]);
    }

    /**
     * Creates the provider for the given {@code junit.includes.scan.list} and {@code junit.excludes.scan.list}
     * provider properties and returns the single class name filter it derives from them.
     *
     * @param scanListProperties    the provider properties holding the include and exclude patterns
     * @param scannedClasses        the classes the plugin has scanned, used only to compute the enclosing
     *                              classes which are included regardless of the patterns
     * @return the class name filter of the provider
     */
    private static ClassNameFilter scanListFilter(Map<String, String> scanListProperties, Class<?>... scannedClasses) {
        return scanListFilter(scanListProperties, JUnitPlatformProviderTest.class.getClassLoader(), scannedClasses);
    }

    private static ClassNameFilter scanListFilter(
            Map<String, String> scanListProperties, ClassLoader testClassLoader, Class<?>... scannedClasses) {
        ProviderParameters parameters = providerParametersMock(new TestListResolver(""), scannedClasses);
        when(parameters.getProviderProperties()).thenReturn(scanListProperties);
        when(parameters.getTestClassLoader()).thenReturn(testClassLoader);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(parameters);

        assertThat(provider.getFilters()).hasSize(1);
        return (ClassNameFilter) provider.getFilters()[0];
    }

    private static void assertDirectNestedClassSelection(String includeScanPattern) throws Exception {
        Class<?> selectedClass = NestingTest.Level1NestedTest.Level2NestedTest.class;
        TestListResolver testListResolver = new TestListResolver(selectedClass.getName());
        ProviderParameters parameters = providerParametersMock(testListResolver, selectedClass);
        when(parameters.getProviderProperties()).thenReturn(singletonMap(INCLUDES_SCAN_LIST, includeScanPattern));

        TestPlanSummaryListener executionListener = new TestPlanSummaryListener();
        JUnitPlatformProvider provider =
                new JUnitPlatformProvider(parameters, createLauncherSessionWithListeners(executionListener));

        invokeProvider(provider, null);

        assertThat(executionListener.summaries).hasSize(1);
        TestExecutionSummary summary = executionListener.summaries.get(0);
        assertEquals(1, summary.getTestsFoundCount());
        assertEquals(1, summary.getTestsSucceededCount());
        assertEquals(0, summary.getTestsFailedCount());
    }

    @Test
    public void detectSkippedParameterized() throws Exception {
        ProviderParameters parameters = providerParametersMock();

        TestPlanSummaryListener executionListener = new TestPlanSummaryListener();

        TestReportListener<TestOutputReportEntry> listener = mock(TestReportListener.class);
        ArgumentCaptor<ReportEntry> entryCaptor = ArgumentCaptor.forClass(ReportEntry.class);
        RunListenerAdapter adapter = new RunListenerAdapter(listener, Stoppable.NOOP);
        adapter.setRunMode(NORMAL_RUN);

        JUnitPlatformProvider provider =
                new JUnitPlatformProvider(parameters, createLauncherSessionWithListeners(executionListener, adapter));

        invokeProvider(provider, DisabledParameterizedTest.class);

        assertThat(executionListener.summaries).hasSize(1);

        verify(listener, times(1)).testSetCompleted(any());
        verify(listener, times(1)).testSkipped(entryCaptor.capture());
        List<ReportEntry> reportEntries = entryCaptor.getAllValues();

        assertEquals(
                DisabledParameterizedTest.class.getName(), reportEntries.get(0).getSourceName());
        assertNull(reportEntries.get(0).getSourceText());
        assertEquals("disabledParameterized(String)", reportEntries.get(0).getName());
        assertNull(reportEntries.get(0).getNameText());

        TestExecutionSummary summary = executionListener.summaries.get(0);
        assertEquals(0, summary.getTestsFoundCount());
        assertEquals(0, summary.getTestsStartedCount());
        assertEquals(0, summary.getTestsSucceededCount());
        assertEquals(0, summary.getTestsFailedCount());
        assertEquals(0, summary.getTestsSkippedCount());
        assertEquals(3, summary.getContainersFoundCount());
        assertEquals(2, summary.getContainersStartedCount());
        assertEquals(2, summary.getContainersSucceededCount());
        assertEquals(0, summary.getContainersFailedCount());
        assertEquals(1, summary.getContainersSkippedCount());
    }

    @Test
    public void detectErroredParameterized() throws Exception {
        ProviderParameters parameters = providerParametersMock();

        TestPlanSummaryListener executionListener = new TestPlanSummaryListener();

        TestReportListener<TestOutputReportEntry> listener = mock(TestReportListener.class);
        ArgumentCaptor<ReportEntry> entryCaptor = ArgumentCaptor.forClass(ReportEntry.class);
        RunListenerAdapter adapter = new RunListenerAdapter(listener, Stoppable.NOOP);
        adapter.setRunMode(NORMAL_RUN);

        JUnitPlatformProvider provider =
                new JUnitPlatformProvider(parameters, createLauncherSessionWithListeners(executionListener, adapter));

        invokeProvider(provider, TestClass8.class);

        assertThat(executionListener.summaries).hasSize(1);

        verify(listener, times(1)).testSetCompleted(any());
        verify(listener, times(1)).testError(entryCaptor.capture());
        List<ReportEntry> reportEntries = entryCaptor.getAllValues();

        assertEquals(TestClass8.class.getName(), reportEntries.get(0).getSourceName());
        assertNull(reportEntries.get(0).getSourceText());
        assertEquals("testParameterizedTestCases", reportEntries.get(0).getName());
        assertNull(reportEntries.get(0).getNameText());

        TestExecutionSummary summary = executionListener.summaries.get(0);
        assertEquals(0, summary.getTestsFoundCount());
        assertEquals(1, summary.getContainersFailedCount());
        assertEquals(0, summary.getTestsStartedCount());
        assertEquals(0, summary.getTestsSucceededCount());
        assertEquals(0, summary.getTestsFailedCount());
    }

    @Test
    public void detectFailedParameterized() throws Exception {
        ProviderParameters parameters = providerParametersMock();

        TestPlanSummaryListener executionListener = new TestPlanSummaryListener();

        TestReportListener<TestOutputReportEntry> listener = mock(TestReportListener.class);
        ArgumentCaptor<ReportEntry> entryCaptor = ArgumentCaptor.forClass(ReportEntry.class);
        RunListenerAdapter adapter = new RunListenerAdapter(listener, Stoppable.NOOP);
        adapter.setRunMode(NORMAL_RUN);

        JUnitPlatformProvider provider =
                new JUnitPlatformProvider(parameters, createLauncherSessionWithListeners(executionListener, adapter));

        invokeProvider(provider, TestClass9.class);

        assertThat(executionListener.summaries).hasSize(1);

        verify(listener, times(1)).testSetCompleted(any());
        verify(listener, times(1)).testFailed(entryCaptor.capture());
        List<ReportEntry> reportEntries = entryCaptor.getAllValues();

        assertEquals(TestClass9.class.getName(), reportEntries.get(0).getSourceName());
        assertNull(reportEntries.get(0).getSourceText());
        assertEquals("testParameterizedTestCases", reportEntries.get(0).getName());
        assertNull(reportEntries.get(0).getNameText());

        TestExecutionSummary summary = executionListener.summaries.get(0);
        assertEquals(0, summary.getTestsFoundCount());
        assertEquals(1, summary.getContainersFailedCount());
        assertEquals(0, summary.getTestsStartedCount());
        assertEquals(0, summary.getTestsSucceededCount());
        assertEquals(0, summary.getTestsFailedCount());
    }

    @Test
    public void rerunParameterized() throws Exception {
        ProviderParameters parameters = providerParametersMock();
        // Mock the rerun variable
        when(parameters.getTestRequest().getRerunFailingTestsCount()).thenReturn(2);
        when(parameters.getProviderProperties())
                .thenReturn(singletonMap(
                        JUnitPlatformProvider.CONFIGURATION_PARAMETERS, "forkCount = 1\nreuseForks = true"));

        TestPlanSummaryListener executionListener = new TestPlanSummaryListener();

        TestReportListener<TestOutputReportEntry> listener = mock(TestReportListener.class);
        ArgumentCaptor<ReportEntry> entryCaptor = ArgumentCaptor.forClass(ReportEntry.class);
        RunListenerAdapter adapter = new RunListenerAdapter(listener, Stoppable.NOOP);
        adapter.setRunMode(NORMAL_RUN);

        JUnitPlatformProvider provider =
                new JUnitPlatformProvider(parameters, createLauncherSessionWithListeners(executionListener, adapter));

        invokeProvider(provider, TestClass7.class);

        assertThat(executionListener.summaries).hasSize(3);

        verify(listener, times(4)).testStarting(entryCaptor.capture());
        List<ReportEntry> reportEntries = entryCaptor.getAllValues();

        assertEquals(TestClass7.class.getName(), reportEntries.get(0).getSourceName());
        assertEquals(
                "org.apache.maven.surefire.junitplatform.JUnitPlatformProviderTest$TestClass7",
                reportEntries.get(0).getSourceText());
        assertEquals(
                "testParameterizedTestCases(String, boolean)[1]",
                reportEntries.get(0).getName());
        assertEquals(
                "testParameterizedTestCases(String, boolean)[1] Always pass, true",
                reportEntries.get(0).getNameText());

        assertEquals(TestClass7.class.getName(), reportEntries.get(1).getSourceName());
        assertEquals(
                "org.apache.maven.surefire.junitplatform.JUnitPlatformProviderTest$TestClass7",
                reportEntries.get(1).getSourceText());
        assertEquals(
                "testParameterizedTestCases(String, boolean)[2]",
                reportEntries.get(1).getName());
        assertEquals(
                "testParameterizedTestCases(String, boolean)[2] Always fail, false",
                reportEntries.get(1).getNameText());

        assertEquals(TestClass7.class.getName(), reportEntries.get(2).getSourceName());
        assertEquals(
                "org.apache.maven.surefire.junitplatform.JUnitPlatformProviderTest$TestClass7",
                reportEntries.get(2).getSourceText());
        assertEquals(
                "testParameterizedTestCases(String, boolean)[2]",
                reportEntries.get(2).getName());
        assertEquals(
                "testParameterizedTestCases(String, boolean)[2] Always fail, false",
                reportEntries.get(2).getNameText());

        assertEquals(TestClass7.class.getName(), reportEntries.get(3).getSourceName());
        assertEquals(
                "org.apache.maven.surefire.junitplatform.JUnitPlatformProviderTest$TestClass7",
                reportEntries.get(3).getSourceText());
        assertEquals(
                "testParameterizedTestCases(String, boolean)[2]",
                reportEntries.get(3).getName());
        assertEquals(
                "testParameterizedTestCases(String, boolean)[2] Always fail, false",
                reportEntries.get(3).getNameText());

        TestExecutionSummary summary = executionListener.summaries.get(0);
        assertEquals(2, summary.getTestsFoundCount());
        assertEquals(2, summary.getTestsStartedCount());
        assertEquals(1, summary.getTestsSucceededCount());
        assertEquals(1, summary.getTestsFailedCount());

        summary = executionListener.summaries.get(1);
        assertEquals(1, summary.getTestsFoundCount());
        assertEquals(1, summary.getTestsStartedCount());
        assertEquals(0, summary.getTestsSucceededCount());
        assertEquals(1, summary.getTestsFailedCount());

        summary = executionListener.summaries.get(2);
        assertEquals(1, summary.getTestsFoundCount());
        assertEquals(1, summary.getTestsStartedCount());
        assertEquals(0, summary.getTestsSucceededCount());
        assertEquals(1, summary.getTestsFailedCount());
    }

    @Test
    public void allDiscoveredTestsAreInvokedForNullArgument() throws Exception {
        TestReportListener<TestOutputReportEntry> runListener = runListenerMock();
        ProviderParameters providerParameters = providerParametersMock(runListener, TestClass1.class, TestClass2.class);

        TestPlanSummaryListener executionListener = new TestPlanSummaryListener();

        JUnitPlatformProvider provider =
                new JUnitPlatformProvider(providerParameters, createLauncherSessionWithListeners(executionListener));

        invokeProvider(provider, null);

        InOrder inOrder = inOrder(runListener);

        ArgumentCaptor<SimpleReportEntry> report = ArgumentCaptor.forClass(SimpleReportEntry.class);
        inOrder.verify(runListener).testSetStarting(report.capture());
        assertThat(report.getValue().getSourceName()).isEqualTo(TestClass1.class.getName());
        assertThat(report.getValue().getName()).isNull();

        report = ArgumentCaptor.forClass(SimpleReportEntry.class);
        inOrder.verify(runListener).testSetCompleted(report.capture());
        assertThat(report.getValue().getSourceName()).isEqualTo(TestClass1.class.getName());
        assertThat(report.getValue().getName()).isNull();

        report = ArgumentCaptor.forClass(SimpleReportEntry.class);
        inOrder.verify(runListener).testSetStarting(report.capture());
        assertThat(report.getValue().getSourceName()).isEqualTo(TestClass2.class.getName());
        assertThat(report.getValue().getName()).isNull();

        report = ArgumentCaptor.forClass(SimpleReportEntry.class);
        inOrder.verify(runListener).testSetCompleted(report.capture());
        assertThat(report.getValue().getSourceName()).isEqualTo(TestClass2.class.getName());
        assertThat(report.getValue().getName()).isNull();

        assertThat(executionListener.summaries).hasSize(1);
        TestExecutionSummary summary = executionListener.summaries.get(0);
        assertEquals(TestClass1.TESTS_FOUND + TestClass2.TESTS_FOUND, summary.getTestsFoundCount());
        assertEquals(TestClass1.TESTS_STARTED + TestClass2.TESTS_STARTED, summary.getTestsStartedCount());
        assertEquals(TestClass1.TESTS_SKIPPED + TestClass2.TESTS_SKIPPED, summary.getTestsSkippedCount());
        assertEquals(TestClass1.TESTS_SUCCEEDED + TestClass2.TESTS_SUCCEEDED, summary.getTestsSucceededCount());
        assertEquals(TestClass1.TESTS_ABORTED + TestClass2.TESTS_ABORTED, summary.getTestsAbortedCount());
        assertEquals(TestClass1.TESTS_FAILED + TestClass2.TESTS_FAILED, summary.getTestsFailedCount());
    }

    @Test
    public void outputIsCaptured() throws Exception {
        TestReportListener<TestOutputReportEntry> runListener = runListenerMock();

        LauncherSessionFactory launcherSessionFactory = launcherSessionConfig(
                config -> config.addLauncherSessionListeners(new VerboseLauncherSessionListener()));
        JUnitPlatformProvider provider =
                new JUnitPlatformProvider(providerParametersMock(runListener), launcherSessionFactory);

        invokeProvider(provider, VerboseTestClass.class);

        ArgumentCaptor<TestOutputReportEntry> captor = ArgumentCaptor.forClass(TestOutputReportEntry.class);
        verify(runListener, times(6)).writeTestOutput(captor.capture());
        assertThat(captor.getAllValues())
                .extracting(TestOutputReportEntry::getLog)
                .containsExactly(
                        "stdout from launcherSessionOpened",
                        "stderr from launcherSessionOpened",
                        "stdout",
                        "stderr",
                        "stdout from launcherSessionClosed",
                        "stderr from launcherSessionClosed");
    }

    @Test
    public void testExecutionListenerIsConfiguredViaListenerProperty() throws Exception {
        RecordingTestExecutionListener.EVENTS.clear();

        // whitespace and empty entries are ignored
        Map<String, String> providerProperties =
                singletonMap("listener", " " + RecordingTestExecutionListener.class.getName() + " ,");
        ProviderParameters providerParameters = providerParametersMock(VerboseTestClass.class);
        when(providerParameters.getProviderProperties()).thenReturn(providerProperties);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

        invokeProvider(provider, newTestsToRun(VerboseTestClass.class));

        assertThat(RecordingTestExecutionListener.EVENTS)
                .contains("executionStarted:test()", "executionFinished:test()");
    }

    @Test
    public void onlyGroupsIsDeclared() {
        Map<String, String> properties = singletonMap(GROUPS_PROP, "groupOne, groupTwo");

        ProviderParameters providerParameters = providerParametersMock(TestClass1.class);
        when(providerParameters.getProviderProperties()).thenReturn(properties);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

        assertEquals(1, provider.getFilters().length);
    }

    @Test
    public void onlyExcludeTagsIsDeclared() {
        Map<String, String> properties = singletonMap(EXCLUDEDGROUPS_PROP, "tagOne, tagTwo");

        ProviderParameters providerParameters = providerParametersMock(TestClass1.class);
        when(providerParameters.getProviderProperties()).thenReturn(properties);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

        assertEquals(2, provider.getFilters().length);
    }

    @Test
    public void noFiltersAreCreatedIfTagsAreEmpty() {
        Map<String, String> properties = singletonMap(GROUPS_PROP, "");

        ProviderParameters providerParameters = providerParametersMock(TestClass1.class);
        when(providerParameters.getProviderProperties()).thenReturn(properties);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);
        assertEquals(0, provider.getFilters().length);
    }

    @Test
    public void filtersWithEmptyTagsAreNotRegistered() {
        // Here only tagOne is registered as a valid tag and other tags are ignored as they are empty
        Map<String, String> properties = singletonMap(EXCLUDEDGROUPS_PROP, "tagOne,");

        ProviderParameters providerParameters = providerParametersMock(TestClass1.class);
        when(providerParameters.getProviderProperties()).thenReturn(properties);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);
        assertEquals(2, provider.getFilters().length);
    }

    @Test
    public void bothIncludeAndExcludeAreAllowed() {
        Map<String, String> properties = new HashMap<>();
        properties.put(GROUPS_PROP, "tagOne, tagTwo");
        properties.put(EXCLUDEDGROUPS_PROP, "tagThree, tagFour");

        ProviderParameters providerParameters = providerParametersMock(TestClass1.class);
        when(providerParameters.getProviderProperties()).thenReturn(properties);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

        assertEquals(3, provider.getFilters().length);
    }

    @Test
    public void tagExpressionsAreSupportedForIncludeTagsContainingVerticalBar() {
        Map<String, String> properties = new HashMap<>();
        properties.put(GROUPS_PROP, "tagOne | tagTwo");
        properties.put(EXCLUDEDGROUPS_PROP, "tagThree | tagFour");

        ProviderParameters providerParameters = providerParametersMock(TestClass1.class);
        when(providerParameters.getProviderProperties()).thenReturn(properties);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

        assertEquals(3, provider.getFilters().length);
    }

    @Test
    public void tagExpressionsAreSupportedForIncludeTagsContainingAmpersand() {
        Map<String, String> properties = new HashMap<>();
        properties.put(GROUPS_PROP, "tagOne & !tagTwo");
        properties.put(EXCLUDEDGROUPS_PROP, "tagThree & !tagFour");

        ProviderParameters providerParameters = providerParametersMock(TestClass1.class);
        when(providerParameters.getProviderProperties()).thenReturn(properties);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

        assertEquals(3, provider.getFilters().length);
    }

    @Test
    public void onlyIncludeJunit5EnginesIsDeclared() {
        Map<String, String> properties = singletonMap(INCLUDE_JUNIT5_ENGINES_PROP, "engine-one, engine-two");

        ProviderParameters providerParameters = providerParametersMock(TestClass1.class);
        when(providerParameters.getProviderProperties()).thenReturn(properties);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

        assertThat(provider.getFilters()).hasSize(1);
        assertThat(provider.getFilters()[0]).isInstanceOf(EngineFilter.class);
    }

    @Test
    public void onlyExcludeJunit5EnginesIsDeclared() {
        Map<String, String> properties = singletonMap(EXCLUDE_JUNIT5_ENGINES_PROP, "engine-one, engine-two");

        ProviderParameters providerParameters = providerParametersMock(TestClass1.class);
        when(providerParameters.getProviderProperties()).thenReturn(properties);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

        assertThat(provider.getFilters()).hasSize(1);
        assertThat(provider.getFilters()[0]).isInstanceOf(EngineFilter.class);
    }

    @Test
    public void noFiltersAreCreatedIfIncludeJunit5EnginesIsEmpty() {
        Map<String, String> properties = singletonMap(INCLUDE_JUNIT5_ENGINES_PROP, "");

        ProviderParameters providerParameters = providerParametersMock(TestClass1.class);
        when(providerParameters.getProviderProperties()).thenReturn(properties);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);
        assertEquals(0, provider.getFilters().length);

        assertThat(provider.getFilters()).hasSize(0);
    }

    @Test
    public void filtersWithEmptyJunitEngineAreNotRegistered() {
        // Here only tagOne is registered as a valid tag and other tags are ignored as they are empty
        Map<String, String> properties = singletonMap(EXCLUDE_JUNIT5_ENGINES_PROP, "engine-one,");

        ProviderParameters providerParameters = providerParametersMock(TestClass1.class);
        when(providerParameters.getProviderProperties()).thenReturn(properties);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

        assertThat(provider.getFilters()).hasSize(1);
        assertThat(provider.getFilters()[0]).isInstanceOf(EngineFilter.class);
    }

    @Test
    public void bothIncludeAndExcludeJunit5EnginesAreAllowed() {
        Map<String, String> properties = new HashMap<>();
        properties.put(INCLUDE_JUNIT5_ENGINES_PROP, "engine-one, engine-two");
        properties.put(EXCLUDE_JUNIT5_ENGINES_PROP, "engine-three, engine-four");

        ProviderParameters providerParameters = providerParametersMock(TestClass1.class);
        when(providerParameters.getProviderProperties()).thenReturn(properties);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

        assertThat(provider.getFilters()).hasSize(2);
        assertThat(provider.getFilters()[0]).isInstanceOf(EngineFilter.class);
        assertThat(provider.getFilters()[1]).isInstanceOf(EngineFilter.class);
    }

    @Test
    public void noFiltersAreCreatedIfNoPropertiesAreDeclared() {
        ProviderParameters providerParameters = providerParametersMock(TestClass1.class);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

        assertEquals(0, provider.getFilters().length);
    }

    @Test
    public void defaultConfigurationParametersAreEmpty() {
        ProviderParameters providerParameters = providerParametersMock(TestClass1.class);
        when(providerParameters.getProviderProperties()).thenReturn(emptyMap());

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

        assertTrue(provider.getConfigurationParameters().isEmpty());
    }

    @Test
    public void parsesConfigurationParameters() {
        ProviderParameters providerParameters = providerParametersMock(TestClass1.class);
        when(providerParameters.getProviderProperties())
                .thenReturn(singletonMap(
                        JUnitPlatformProvider.CONFIGURATION_PARAMETERS, "foo = true\nbar 42\rbaz: *\r\nqux: EOF"));

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

        assertEquals(4, provider.getConfigurationParameters().size());
        assertEquals("true", provider.getConfigurationParameters().get("foo"));
        assertEquals("42", provider.getConfigurationParameters().get("bar"));
        assertEquals("*", provider.getConfigurationParameters().get("baz"));
        assertEquals("EOF", provider.getConfigurationParameters().get("qux"));
    }

    @Test
    public void shouldFilterTestMethod() throws Exception {
        ProviderParameters providerParameters = providerParametersMock();
        TestListResolver testListResolver = new TestListResolver("**/*Test#test*");
        assertFalse(testListResolver.isEmpty());
        assertFalse(testListResolver.isWildcard());
        TestRequest request = new TestRequest(null, testListResolver, 0);
        when(providerParameters.getTestRequest()).thenReturn(request);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

        assertThat(provider.getFilters()).hasSize(1);

        assertThat(provider.getFilters()[0]).isInstanceOf(TestMethodFilter.class);

        Object expectedTestListResolver = getInternalState(provider.getFilters()[0], "testListResolver");

        assertThat(expectedTestListResolver).isInstanceOf(TestListResolver.class);

        assertThat(expectedTestListResolver).isSameAs(testListResolver);
    }

    @Test
    public void shouldNotFilterEmpty() {
        ProviderParameters providerParameters = providerParametersMock();
        TestListResolver testListResolver = new TestListResolver("");
        assertTrue(testListResolver.isEmpty());
        assertFalse(testListResolver.isWildcard());
        TestRequest request = new TestRequest(null, testListResolver, 0);
        when(providerParameters.getTestRequest()).thenReturn(request);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

        assertThat(provider.getFilters()).isEmpty();
    }

    @Test
    public void shouldNotFilterWildcard() {
        ProviderParameters providerParameters = providerParametersMock();
        TestListResolver testListResolver = new TestListResolver("*.java");
        assertTrue(testListResolver.isWildcard());
        assertFalse(testListResolver.isEmpty());
        TestRequest request = new TestRequest(null, testListResolver, 0);
        when(providerParameters.getTestRequest()).thenReturn(request);
        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters);

        assertThat(provider.getFilters()).isEmpty();
    }

    @Test
    public void executesSingleTestIncludedByName() throws Exception {
        // following is equivalent of adding '-Dtest=TestClass3#prefix1Suffix1'
        // '*' needed because it's a nested class and thus has name prefixed with '$'
        String pattern = "*TestClass3#prefix1Suffix1";

        testExecutionOfMatchingTestMethods(TestClass3.class, pattern, "prefix1Suffix1()");
    }

    @Test
    public void executesMultipleTestsIncludedByName() throws Exception {
        // following is equivalent of adding '-Dtest=TestClass3#prefix1Suffix1+prefix2Suffix1'
        // '*' needed because it's a nested class and thus has name prefixed with '$'
        String pattern = "*TestClass3#prefix1Suffix1+prefix2Suffix1";

        testExecutionOfMatchingTestMethods(TestClass3.class, pattern, "prefix1Suffix1()", "prefix2Suffix1()");
    }

    @Test
    public void executesMultipleTestsIncludedByNamePattern() throws Exception {
        // following is equivalent of adding '-Dtest=TestClass3#prefix1*'
        // '*' needed because it's a nested class and thus has name prefixed with '$'
        String pattern = "*TestClass3#prefix1*";

        testExecutionOfMatchingTestMethods(TestClass3.class, pattern, "prefix1Suffix1()", "prefix1Suffix2()");
    }

    @Test
    public void executesMultipleTestsIncludedByNamePatternWithQuestionMark() throws Exception {
        // following is equivalent of adding '-Dtest=TestClass3#prefix?Suffix2'
        // '*' needed because it's a nested class and thus has name prefixed with '$'
        String pattern = "*TestClass3#prefix?Suffix2";

        testExecutionOfMatchingTestMethods(TestClass3.class, pattern, "prefix1Suffix2()", "prefix2Suffix2()");
    }

    @Test
    public void doesNotExecuteTestsExcludedByName() throws Exception {
        // following is equivalent of adding '-Dtest=!TestClass3#prefix1Suffix2'
        // '*' needed because it's a nested class and thus has name prefixed with '$'
        String pattern = "!*TestClass3#prefix1Suffix2";

        testExecutionOfMatchingTestMethods(
                TestClass3.class, pattern, "prefix1Suffix1()", "prefix2Suffix1()", "prefix2Suffix2()");
    }

    @Test
    public void doesNotExecuteTestsExcludedByNamePattern() throws Exception {
        // following is equivalent of adding '-Dtest=!TestClass3#prefix2*'
        // '*' needed because it's a nested class and thus has name prefixed with '$'
        String pattern = "!*TestClass3#prefix2*";

        testExecutionOfMatchingTestMethods(TestClass3.class, pattern, "prefix1Suffix1()", "prefix1Suffix2()");
    }

    @Test
    public void executesNestedTestsOfClassNamedWithoutMethodNextToClassNamedWithMethod() throws Exception {
        // following is equivalent of adding '-Dtest=NestingTest,TestClass3#prefix1Suffix1'
        TestExecutionSummary summary =
                execute("*NestingTest,*TestClass3#prefix1Suffix1", NestingTest.class, TestClass3.class);

        // level1test and level2test sit in nested classes of NestingTest, and pass
        assertEquals(3, summary.getTestsFoundCount());
        assertEquals(2, summary.getTestsSucceededCount());
        assertThat(failedTestDisplayNames(summary)).containsOnly("prefix1Suffix1()");
    }

    @Test
    public void doesNotExecuteNestedTestsOfClassNamedWithMethod() throws Exception {
        TestExecutionSummary summary =
                execute("*NestingTest#level1test,*TestClass3#prefix1Suffix1", NestingTest.class, TestClass3.class);

        assertEquals(1, summary.getTestsFoundCount());
        assertThat(failedTestDisplayNames(summary)).containsOnly("prefix1Suffix1()");
    }

    @Test
    public void doesNotExecuteNestedTestsOfExcludedClassNextToClassNamedWithMethod() throws Exception {
        TestExecutionSummary summary = execute(
                "*NestingTest,!*NestingTest$Level1NestedTest,*TestClass3#prefix1Suffix1",
                NestingTest.class,
                TestClass3.class);

        // Level2NestedTest sits in the excluded Level1NestedTest
        assertEquals(1, summary.getTestsFoundCount());

        summary = execute(
                "*NestingTest,!*NestingTest$Level1NestedTest$Level2NestedTest,*TestClass3#prefix1Suffix1",
                NestingTest.class,
                TestClass3.class);

        assertEquals(2, summary.getTestsFoundCount());
    }

    @Test
    public void executesNestedTestsOfClassNamedWithoutMethodWhenOnlyAMethodIsExcluded() throws Exception {
        // following is equivalent of adding '-Dtest=NestingTest,!NestingTest$Level1NestedTest#level1test'
        TestExecutionSummary summary =
                execute("*NestingTest,!*NestingTest$Level1NestedTest#level1test", NestingTest.class);

        // level2test sits in a nested class of Level1NestedTest, it is not the excluded method
        assertEquals(1, summary.getTestsFoundCount());
        assertEquals(1, summary.getTestsSucceededCount());
    }

    private static TestExecutionSummary execute(String pattern, Class<?>... testClasses) throws Exception {
        ProviderParameters providerParameters = providerParametersMock(new TestListResolver(pattern), testClasses);
        TestPlanSummaryListener executionListener = new TestPlanSummaryListener();
        List<LauncherSession> createdSessions = new ArrayList<>();
        JUnitPlatformProvider provider = new JUnitPlatformProvider(
                providerParameters, spyingLauncherSessionFactory(createdSessions, executionListener));

        invokeProvider(provider, null);

        assertEquals(1, executionListener.summaries.size());
        return executionListener.summaries.get(0);
    }

    private static void testExecutionOfMatchingTestMethods(
            Class<?> testClass, String pattern, String... expectedTestNames) throws Exception {
        TestListResolver testListResolver = new TestListResolver(pattern);
        ProviderParameters providerParameters = providerParametersMock(testListResolver, testClass);

        TestPlanSummaryListener executionListener = new TestPlanSummaryListener();

        List<LauncherSession> createdSessions = new ArrayList<>();
        LauncherSessionFactory launcherSessionFactory =
                spyingLauncherSessionFactory(createdSessions, executionListener);

        JUnitPlatformProvider provider = new JUnitPlatformProvider(providerParameters, launcherSessionFactory);

        invokeProvider(provider, null);

        assertEquals(1, executionListener.summaries.size());
        TestExecutionSummary summary = executionListener.summaries.get(0);
        int expectedCount = expectedTestNames.length;
        assertEquals(expectedCount, summary.getTestsFoundCount());
        assertEquals(expectedCount, summary.getTestsFailedCount());
        assertEquals(expectedCount, summary.getFailures().size());

        assertThat(failedTestDisplayNames(summary)).contains(expectedTestNames);

        assertThat(createdSessions).hasSize(1);
        verify(createdSessions.get(0)).close();
    }

    private static ProviderParameters providerParametersMock(Class<?>... testClasses) {
        return providerParametersMock(runListenerMock(), testClasses);
    }

    private static ProviderParameters providerParametersMock(
            TestReportListener<TestOutputReportEntry> runListener, Class<?>... testClasses) {
        TestListResolver testListResolver = new TestListResolver("");
        return providerParametersMock(runListener, testListResolver, testClasses);
    }

    private static ProviderParameters providerParametersMock(
            TestListResolver testListResolver, Class<?>... testClasses) {
        return providerParametersMock(runListenerMock(), testListResolver, testClasses);
    }

    private static ProviderParameters providerParametersMock(
            TestReportListener<TestOutputReportEntry> runListener,
            TestListResolver testListResolver,
            Class<?>... testClasses) {
        TestsToRun testsToRun = newTestsToRun(testClasses);

        ScanResult scanResult = mock(ScanResult.class);
        when(scanResult.applyFilter(any(), any())).thenReturn(testsToRun);
        when(scanResult.size()).thenReturn(testClasses.length);
        for (int i = 0; i < testClasses.length; i++) {
            when(scanResult.getClassName(i)).thenReturn(testClasses[i].getName());
        }

        RunOrderCalculator runOrderCalculator = mock(RunOrderCalculator.class);
        when(runOrderCalculator.orderTestClasses(any())).thenReturn(testsToRun);

        ReporterFactory reporterFactory = mock(ReporterFactory.class);
        when(reporterFactory.createTestReportListener()).thenReturn(runListener);

        TestRequest testRequest = mock(TestRequest.class);
        when(testRequest.getTestListResolver()).thenReturn(testListResolver);

        ProviderParameters providerParameters = mock(ProviderParameters.class);
        when(providerParameters.getScanResult()).thenReturn(scanResult);
        when(providerParameters.getRunOrderCalculator()).thenReturn(runOrderCalculator);
        when(providerParameters.getReporterFactory()).thenReturn(reporterFactory);
        when(providerParameters.getTestRequest()).thenReturn(testRequest);
        when(providerParameters.getTestClassLoader()).thenReturn(JUnitPlatformProviderTest.class.getClassLoader());

        return providerParameters;
    }

    private static TestReportListener<TestOutputReportEntry> runListenerMock() {
        return mock(TestReportListener.class, withSettings().extraInterfaces(TestOutputReceiver.class));
    }

    private static Set<String> failedTestDisplayNames(TestExecutionSummary summary) {
        // @formatter:off
        return summary.getFailures().stream()
                .map(Failure::getTestIdentifier)
                .map(TestIdentifier::getDisplayName)
                .collect(toSet());
        // @formatter:on
    }

    private static TestsToRun newTestsToRun(Class<?>... testClasses) {
        List<Class<?>> classesList = Arrays.asList(testClasses);
        return new TestsToRun(new LinkedHashSet<>(classesList));
    }

    private static TestsToRun newTestsToRunLazily(Class<?>... testClasses) {
        class LazyTestsToRunFake extends TestsToRun {
            LazyTestsToRunFake(Set<Class<?>> locatedClasses) {
                super(locatedClasses);
            }

            @Override
            public boolean allowEagerReading() {
                return false;
            }
        }
        List<Class<?>> classesList = Arrays.asList(testClasses);
        return new LazyTestsToRunFake(new LinkedHashSet<>(classesList));
    }

    private static class TestPlanSummaryListener extends SummaryGeneratingListener {
        private final List<TestExecutionSummary> summaries = new ArrayList<>();

        @Override
        public void testPlanExecutionFinished(TestPlan testPlan) {
            super.testPlanExecutionFinished(testPlan);
            summaries.add(getSummary());
        }
    }

    /**
     * Invokes the provider, then restores system out and system error.
     *
     * @see <a href="https://github.com/junit-team/junit5/issues/986">#986</a>
     */
    private static void invokeProvider(JUnitPlatformProvider provider, Object forkTestSet)
            throws TestSetFailedException {
        PrintStream systemOut = System.out;
        PrintStream systemErr = System.err;
        try {
            provider.invoke(forkTestSet);
        } finally {
            System.setOut(systemOut);
            System.setErr(systemErr);
        }
    }

    private static LauncherSessionFactory spyingLauncherSessionFactory(
            List<LauncherSession> createdSessions, TestExecutionListener... listeners) {
        LauncherConfig launcherConfig =
                jupiterOnly().addTestExecutionListeners(listeners).build();
        return cancellationToken -> {
            LauncherSession session = spy(LauncherFactory.openSession(launcherConfig));
            createdSessions.add(session);
            return createLauncherSessionAdapter(session, cancellationToken);
        };
    }

    private static LauncherSessionFactory createLauncherSessionWithListeners(TestExecutionListener... listeners) {
        return launcherSessionConfig(config -> config.addTestExecutionListeners(listeners));
    }

    private static LauncherSessionFactory launcherSessionConfig(UnaryOperator<LauncherConfig.Builder> configurer) {
        LauncherConfig launcherConfig = configurer.apply(jupiterOnly()).build();
        return cancellationToken ->
                createLauncherSessionAdapter(LauncherFactory.openSession(launcherConfig), cancellationToken);
    }

    // The Surefire running this build adds the vintage engine because junit:junit is a test dependency.
    // Only register Jupiter so that extra engine doesn't change the counts.
    private static LauncherConfig.Builder jupiterOnly() {
        return LauncherConfig.builder().enableTestEngineAutoRegistration(false).addTestEngines(new JupiterTestEngine());
    }

    private static LauncherSessionAdapter createLauncherSessionAdapter(
            LauncherSession session, CancellationTokenAdapter cancellationToken) {
        return new LauncherSessionAdapter(session, session.getLauncher(), cancellationToken);
    }

    static class TestClass1 {

        static final int TESTS_FOUND = 4;

        static final int TESTS_STARTED = 3;

        static final int TESTS_SKIPPED = 1;

        static final int TESTS_SUCCEEDED = 2;

        static final int TESTS_ABORTED = 0;

        static final int TESTS_FAILED = 1;

        @org.junit.jupiter.api.Test
        void test1() {}

        @org.junit.jupiter.api.Test
        void test2() {}

        @Disabled
        @org.junit.jupiter.api.Test
        void test3() {}

        @org.junit.jupiter.api.Test
        void test4() {
            throw new RuntimeException();
        }
    }

    static class TestClass2 {

        static final int TESTS_FOUND = 3;

        static final int TESTS_STARTED = 3;

        static final int TESTS_SKIPPED = 0;

        static final int TESTS_SUCCEEDED = 1;

        static final int TESTS_ABORTED = 1;

        static final int TESTS_FAILED = 1;

        @org.junit.jupiter.api.Test
        void test1() {}

        @org.junit.jupiter.api.Test
        void test2() {
            throw new RuntimeException();
        }

        @org.junit.jupiter.api.Test
        void test3() {
            assumeTrue(false);
        }
    }

    static class VerboseTestClass {
        @org.junit.jupiter.api.Test
        void test() {
            System.out.println("stdout");
            System.err.println("stderr");
        }
    }

    public static class RecordingTestExecutionListener implements TestExecutionListener {
        static final List<String> EVENTS = new ArrayList<>();

        @Override
        public void executionStarted(TestIdentifier testIdentifier) {
            EVENTS.add("executionStarted:" + testIdentifier.getDisplayName());
        }

        @Override
        public void executionFinished(TestIdentifier testIdentifier, TestExecutionResult testExecutionResult) {
            EVENTS.add("executionFinished:" + testIdentifier.getDisplayName());
        }
    }

    static class VerboseLauncherSessionListener implements LauncherSessionListener {

        @Override
        public void launcherSessionOpened(LauncherSession session) {
            System.out.println("stdout from launcherSessionOpened");
            System.err.println("stderr from launcherSessionOpened");
        }

        @Override
        public void launcherSessionClosed(LauncherSession session) {
            System.out.println("stdout from launcherSessionClosed");
            System.out.println("stderr from launcherSessionClosed");
        }
    }

    @Test
    public void usesClassNamesForXmlReport() throws TestSetFailedException {
        String[] classNames = {Sub1Tests.class.getName(), Sub2Tests.class.getName()};
        ProviderParameters providerParameters = providerParametersMock(Sub1Tests.class, Sub2Tests.class);

        JUnitPlatformProvider jUnitPlatformProvider = new JUnitPlatformProvider(providerParameters);
        TestsToRun testsToRun = newTestsToRun(Sub1Tests.class, Sub2Tests.class);

        invokeProvider(jUnitPlatformProvider, testsToRun);
        RunListener reporter = providerParameters.getReporterFactory().createTestReportListener();

        ArgumentCaptor<ReportEntry> reportEntryArgumentCaptor = ArgumentCaptor.forClass(ReportEntry.class);
        verify(reporter, times(2)).testSucceeded(reportEntryArgumentCaptor.capture());

        List<ReportEntry> allValues = reportEntryArgumentCaptor.getAllValues();
        assertThat(allValues).extracting(ReportEntry::getSourceName).containsExactly(classNames);
    }

    static class AbstractTestClass {
        @org.junit.jupiter.api.Test
        void test() {}
    }

    static class Sub1Tests extends AbstractTestClass {}

    static class Sub2Tests extends AbstractTestClass {}

    static class TestClass3 {
        @org.junit.jupiter.api.Test
        void prefix1Suffix1() {
            throw new RuntimeException();
        }

        @org.junit.jupiter.api.Test
        void prefix2Suffix1() {
            throw new RuntimeException();
        }

        @org.junit.jupiter.api.Test
        void prefix1Suffix2() {
            throw new RuntimeException();
        }

        @org.junit.jupiter.api.Test
        void prefix2Suffix2() {
            throw new RuntimeException();
        }
    }

    static class TestClass4 {
        static int count;

        @org.junit.jupiter.api.DisplayName("Always passes")
        @org.junit.jupiter.api.Test
        void testPass() {}

        @org.junit.jupiter.api.Test
        void testAborted() {
            assumeFalse(true);
            throw new IllegalStateException("this exception should never happen");
        }

        @org.junit.jupiter.api.Test
        void testAlwaysError() {
            throw new Error("some error");
        }

        @org.junit.jupiter.api.Test
        void testAlwaysFail() {
            assertTrue(false);
        }

        @org.junit.jupiter.api.Test
        @org.junit.jupiter.api.Disabled
        void testAlwaysSkipped() {
            throw new IllegalStateException("this test should be never called");
        }

        @org.junit.jupiter.api.DisplayName("Fails twice")
        @org.junit.jupiter.api.Test
        void testFailTwice() {
            count += 1;
            assertTrue(count >= 3);
        }
    }

    static class TestClass5 {
        static int count;

        @org.junit.jupiter.api.Test
        void testFailTwice1() {
            count += 1;
            assertTrue(count >= 3);
        }
    }

    static class TestClass7 {
        static List<Object[]> params() {
            return Arrays.asList(new Object[] {"Always pass", true}, new Object[] {"Always fail", false});
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.MethodSource("params")
        void testParameterizedTestCases(String testName, boolean value) {
            assertTrue(value);
        }
    }

    static class TestClass8 {
        static List<Object[]> params() {
            throw new RuntimeException();
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.MethodSource("params")
        void testParameterizedTestCases() {}
    }

    static class TestClass9 {
        static List<Object[]> params() {
            assertTrue(false);
            return new ArrayList<>();
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.MethodSource("params")
        void testParameterizedTestCases() {}
    }

    @DisplayName("<< ✨ >>")
    static class DisplayNameTest {
        @org.junit.jupiter.api.Test
        @DisplayName("73$71 ✔")
        void test1() {}
    }

    static class NestingTest {
        @Nested
        class Level1NestedTest {
            @org.junit.jupiter.api.Test
            void level1test() {}

            @Nested
            class Level2NestedTest {
                @org.junit.jupiter.api.Test
                void level2test() {}
            }
        }
    }

    static class DisabledParameterizedTest {
        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.ValueSource(strings = {"1", "2"})
        @Disabled
        void disabledParameterized(String param) {}
    }

    static class FailingBeforeAllJupiterTest {

        @BeforeAll
        static void oneTimeSetUp() {
            fail("oneTimeSetUp() failed");
        }

        @org.junit.jupiter.api.Test
        void test() {}
    }

    static class FailingWithErrorBeforeAllJupiterTest {

        @BeforeAll
        static void oneTimeSetUp() {
            throw new RuntimeException("oneTimeSetUp() threw an exception");
        }

        @org.junit.jupiter.api.Test
        void test() {}
    }

    static class FailingWithErrorAfterAllJupiterTest {

        @AfterAll
        static void oneTimeTearDown() {
            throw new RuntimeException("oneTimeTearDown() threw an exception");
        }

        @org.junit.jupiter.api.Test
        void test() {}
    }

    @SuppressWarnings("unchecked")
    private static <T> T getInternalState(Object target, String fieldName) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        return (T) field.get(target);
    }
}

class LegalDollarClass {}

@SuppressWarnings("checkstyle:typename")
class LegalDollarClass$Test {}

class AlphaTestClass {}

class BetaTestClass {}

class GammaTestClass {}
