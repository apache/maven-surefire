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

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.apache.maven.surefire.api.report.ReportEntry;
import org.apache.maven.surefire.api.report.SimpleReportEntry;
import org.apache.maven.surefire.api.report.StackTraceWriter;
import org.apache.maven.surefire.api.report.Stoppable;
import org.apache.maven.surefire.api.report.TestOutputReportEntry;
import org.apache.maven.surefire.api.report.TestReportListener;
import org.apache.maven.surefire.api.report.TestSetReportEntry;
import org.apache.maven.surefire.api.util.internal.ClassMethod;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.engine.config.DefaultJupiterConfiguration;
import org.junit.jupiter.engine.config.JupiterConfiguration;
import org.junit.jupiter.engine.descriptor.ClassTestDescriptor;
import org.junit.jupiter.engine.descriptor.TestMethodTestDescriptor;
import org.junit.jupiter.engine.descriptor.TestTemplateTestDescriptor;
import org.junit.platform.engine.ConfigurationParameters;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.reporting.OutputDirectoryProvider;
import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.ClasspathResourceSource;
import org.junit.platform.engine.support.descriptor.EngineDescriptor;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.opentest4j.TestAbortedException;
import org.opentest4j.TestSkippedException;

import static java.util.Collections.emptyList;
import static java.util.Collections.singleton;
import static java.util.Collections.singletonList;
import static java.util.stream.Collectors.toList;
import static org.apache.maven.surefire.api.report.RunMode.NORMAL_RUN;
import static org.apache.maven.surefire.api.report.RunMode.RERUN_TEST_AFTER_FAILURE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.platform.engine.TestDescriptor.Type.CONTAINER;
import static org.junit.platform.engine.TestDescriptor.Type.TEST;
import static org.junit.platform.engine.TestExecutionResult.aborted;
import static org.junit.platform.engine.TestExecutionResult.failed;
import static org.junit.platform.engine.TestExecutionResult.successful;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link RunListenerAdapter}.
 *
 * @since 2.22.0
 */
@SuppressWarnings("checkstyle:magicnumber")
public class RunListenerAdapterTest {
    private static final ConfigurationParameters CONFIG_PARAMS = mock(ConfigurationParameters.class);

    private static final OutputDirectoryProvider OUTPUT_DIRECTORY = mock(OutputDirectoryProvider.class);

    private TestReportListener<TestOutputReportEntry> listener;

    private RunListenerAdapter adapter;

    @BeforeEach
    public void setUp() {
        listener = mock(TestReportListener.class);
        adapter = new RunListenerAdapter(listener, Stoppable.NOOP);
        adapter.testPlanExecutionStarted(TestPlan.from(false, emptyList(), CONFIG_PARAMS, OUTPUT_DIRECTORY));
        adapter.setRunMode(NORMAL_RUN);
    }

    @Test
    public void ignoresNonTargetTestsExecutedByRunnerDuringRerun() throws Exception {
        UniqueId parentId = UniqueId.forEngine("junit-vintage").append("runner", MyTestClass.class.getName());
        UniqueId failedId = parentId.append("test", "failed");
        TestIdentifier failed = TestIdentifier.from(new TestMethodTestDescriptorWithDisplayName(
                failedId, MyTestClass.class, MyTestClass.class.getDeclaredMethod("myTestMethod"), "failed"));
        TestIdentifier passing = TestIdentifier.from(new TestMethodTestDescriptorWithDisplayName(
                parentId.append("test", "passing"),
                MyTestClass.class,
                MyTestClass.class.getDeclaredMethod("myNamedTestMethod"),
                "passing"));

        adapter.setRunMode(RERUN_TEST_AFTER_FAILURE);
        adapter.setRerunTestIds(singleton(failedId));
        adapter.executionStarted(passing);
        adapter.executionFinished(passing, successful());
        adapter.executionStarted(failed);
        adapter.executionFinished(failed, successful());

        verify(listener).testStarting(any());
        verify(listener).testSucceeded(any());
        verifyNoMoreInteractions(listener);
    }

    @Test
    public void forgetsTheRunIdOfATestThatPassed() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor testClass = newClassDescriptor(engine.getUniqueId());
        TestDescriptor test =
                newMethodDescriptor(testClass.getUniqueId().append("method", MY_TEST_METHOD_NAME), MY_TEST_METHOD_NAME);
        engine.addChild(testClass);
        testClass.addChild(test);
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        adapter.executionStarted(TestIdentifier.from(testClass));
        adapter.executionStarted(TestIdentifier.from(test));
        adapter.executionFinished(TestIdentifier.from(test), successful());
        adapter.executionFinished(TestIdentifier.from(testClass), successful());

        assertThat(indexedTestIds()).doesNotContain(test.getUniqueId().toString());
        assertThat((Set<?>) getInternalState(adapter, "classContainersWithStartedTests"))
                .isEmpty();
    }

    @Test
    public void rerunOfAFailedTestReportsUnderTheSameRunId() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor testClass = newClassDescriptor(engine.getUniqueId());
        TestDescriptor test =
                newMethodDescriptor(testClass.getUniqueId().append("method", MY_TEST_METHOD_NAME), MY_TEST_METHOD_NAME);
        engine.addChild(testClass);
        testClass.addChild(test);
        TestPlan plan = TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY);

        adapter.testPlanExecutionStarted(plan);
        adapter.executionStarted(TestIdentifier.from(testClass));
        adapter.executionStarted(TestIdentifier.from(test));
        adapter.executionFinished(TestIdentifier.from(test), failed(new AssertionError("fails the first time")));
        adapter.executionFinished(TestIdentifier.from(testClass), successful());

        adapter.setRunMode(RERUN_TEST_AFTER_FAILURE);
        adapter.setRerunTestIds(singleton(test.getUniqueId()));
        adapter.reset();
        adapter.testPlanExecutionStarted(plan);
        adapter.executionStarted(TestIdentifier.from(testClass));
        adapter.executionStarted(TestIdentifier.from(test));
        adapter.executionFinished(TestIdentifier.from(test), successful());
        adapter.executionFinished(TestIdentifier.from(testClass), successful());

        ArgumentCaptor<ReportEntry> failedRun = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener).testFailed(failedRun.capture());
        ArgumentCaptor<ReportEntry> rerun = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener).testSucceeded(rerun.capture());
        assertThat(rerun.getValue().getTestRunId())
                .isEqualTo(failedRun.getValue().getTestRunId());
        assertThat(indexedTestIds()).doesNotContain(test.getUniqueId().toString());
    }

    @Test
    public void keepsTheRunIdOfASkippedMethodContainer() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        TestDescriptor template = newTemplateDescriptor(outer.getUniqueId().append("test-template", "p"), String.class);
        outer.addChild(template);
        TestDescriptor nested = newNestedClassDescriptor(outer);
        TestDescriptor nestedTemplate =
                newTemplateDescriptor(nested.getUniqueId().append("test-template", "p"), String.class);
        nested.addChild(nestedTemplate);
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(outer));
        adapter.executionSkipped(TestIdentifier.from(template), "disabled");
        adapter.executionSkipped(TestIdentifier.from(nested), "disabled");
        adapter.executionFinished(TestIdentifier.from(outer), successful());

        verify(listener, times(2)).testSkipped(any());
        // there's one per method, and a rerun of the class must report them under the same id
        assertThat(indexedTestIds())
                .contains(
                        template.getUniqueId().toString(),
                        nestedTemplate.getUniqueId().toString());
    }

    @Test
    public void keepsTheRunIdOfAnAbortedMethodContainer() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        TestDescriptor template = newTemplateDescriptor(outer.getUniqueId().append("test-template", "p"), String.class);
        outer.addChild(template);
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(outer));
        adapter.executionStarted(TestIdentifier.from(template));
        adapter.executionFinished(TestIdentifier.from(template), aborted(new TestAbortedException("no data")));
        adapter.executionFinished(TestIdentifier.from(outer), successful());

        verify(listener).testAssumptionFailure(any());
        assertThat(indexedTestIds()).contains(template.getUniqueId().toString());
    }

    @Test
    public void rerunOfAFailedMethodContainerReportsUnderTheSameRunId() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        TestDescriptor template = newTemplateDescriptor(outer.getUniqueId().append("test-template", "p"), String.class);
        outer.addChild(template);
        TestPlan plan = TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY);

        adapter.testPlanExecutionStarted(plan);
        adapter.executionStarted(TestIdentifier.from(outer));
        adapter.executionStarted(TestIdentifier.from(template));
        adapter.executionFinished(TestIdentifier.from(template), failed(new IllegalStateException("no arguments")));
        adapter.executionFinished(TestIdentifier.from(outer), successful());
        assertThat(indexedTestIds()).contains(template.getUniqueId().toString());

        adapter.setRunMode(RERUN_TEST_AFTER_FAILURE);
        adapter.setRerunTestIds(singleton(template.getUniqueId()));
        adapter.reset();
        adapter.testPlanExecutionStarted(plan);
        adapter.executionStarted(TestIdentifier.from(outer));
        adapter.executionStarted(TestIdentifier.from(template));
        adapter.executionFinished(TestIdentifier.from(template), failed(new IllegalStateException("still none")));
        adapter.executionFinished(TestIdentifier.from(outer), successful());

        ArgumentCaptor<ReportEntry> errors = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener, times(2)).testError(errors.capture());
        assertThat(errors.getAllValues().get(1).getTestRunId())
                .isEqualTo(errors.getAllValues().get(0).getTestRunId());
    }

    @Test
    public void notifiedWithCorrectNamesWhenMethodExecutionStarted() throws Exception {
        ArgumentCaptor<ReportEntry> entryCaptor = ArgumentCaptor.forClass(ReportEntry.class);

        TestPlan testPlan = TestPlan.from(
                false, singletonList(new EngineDescriptor(newId(), "Luke's Plan")), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(testPlan);

        TestIdentifier methodIdentifier =
                identifiersAsParentOnTestPlan(testPlan, newClassDescriptor(), newMethodDescriptor());

        adapter.executionStarted(methodIdentifier);
        verify(listener).testStarting(entryCaptor.capture());

        ReportEntry entry = entryCaptor.getValue();
        assertEquals(MY_TEST_METHOD_NAME, entry.getName());
        assertEquals(MyTestClass.class.getName(), entry.getSourceName());
        assertNull(entry.getStackTraceWriter());
    }

    @Test
    public void uniqueIdsDistinguishTestsWithIdenticalReportedNames() {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor testClass = newClassDescriptor();
        engine.addChild(testClass);

        TestDescriptor first =
                new AbstractTestDescriptor(testClass.getUniqueId().append("scenario", "1"), "identical name") {
                    @Override
                    public Type getType() {
                        return TEST;
                    }
                };
        TestDescriptor second =
                new AbstractTestDescriptor(testClass.getUniqueId().append("scenario", "2"), "identical name") {
                    @Override
                    public Type getType() {
                        return TEST;
                    }
                };
        testClass.addChild(first);
        testClass.addChild(second);

        TestPlan plan = TestPlan.from(false, singletonList(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(plan);

        adapter.executionStarted(TestIdentifier.from(first));
        adapter.executionStarted(TestIdentifier.from(second));

        ArgumentCaptor<ReportEntry> started = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener, times(2)).testStarting(started.capture());
        ReportEntry firstStart = started.getAllValues().get(0);
        ReportEntry secondStart = started.getAllValues().get(1);
        assertEquals("identical name", firstStart.getName());
        assertEquals("identical name", secondStart.getName());
        assertThat(firstStart.getTestRunId()).isNotEqualTo(secondStart.getTestRunId());

        adapter.executionFinished(TestIdentifier.from(first), successful());
        ArgumentCaptor<ReportEntry> finished = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener).testSucceeded(finished.capture());
        assertEquals(firstStart.getTestRunId(), finished.getValue().getTestRunId());
    }

    @Test
    public void containerNamedLikeTheUniqueIdOfATestGetsItsOwnRunId() {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor testClass = newOuterClassDescriptor(engine);
        TestDescriptor test = newResourceTest(testClass, "cases.json");
        // a dynamic container with a classpath: source goes by its display name, which can be anything
        TestDescriptor container =
                new AbstractTestDescriptor(
                        testClass.getUniqueId().append("dynamic-container", "#1"),
                        test.getUniqueId().toString(),
                        ClasspathResourceSource.from("cases")) {
                    @Override
                    public Type getType() {
                        return CONTAINER;
                    }
                };
        testClass.addChild(container);
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        adapter.executionStarted(TestIdentifier.from(test));
        adapter.executionFinished(TestIdentifier.from(test), failed(new AssertionError()));
        adapter.executionFinished(TestIdentifier.from(container), failed(new RuntimeException()));

        ArgumentCaptor<ReportEntry> failure = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener).testFailed(failure.capture());
        ArgumentCaptor<ReportEntry> error = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener).testError(error.capture());
        assertThat(error.getValue().getName()).isEqualTo(test.getUniqueId().toString());
        assertThat(error.getValue().getTestRunId())
                .isNotEqualTo(failure.getValue().getTestRunId());
    }

    @Test
    public void testIdentifierWithClassSourceHasTestName() {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor testClass = newClassDescriptor();
        engine.addChild(testClass);

        TestDescriptor parameterizedTest =
                new AbstractTestDescriptor(
                        testClass.getUniqueId().append("test", "parameterized-1"),
                        "parameterized [1]",
                        ClassSource.from(MyTestClass.class)) {
                    @Override
                    public Type getType() {
                        return TEST;
                    }
                };
        testClass.addChild(parameterizedTest);

        TestPlan plan = TestPlan.from(false, singletonList(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(plan);
        adapter.executionStarted(TestIdentifier.from(parameterizedTest));

        ArgumentCaptor<ReportEntry> started = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener).testStarting(started.capture());
        assertEquals(MyTestClass.class.getName(), started.getValue().getSourceName());
        assertEquals("parameterized [1]", started.getValue().getName());
    }

    @Test
    public void notifiedWithCompatibleNameForMethodWithArguments() throws Exception {
        ArgumentCaptor<ReportEntry> entryCaptor = ArgumentCaptor.forClass(ReportEntry.class);

        TestPlan testPlan = TestPlan.from(
                false, singletonList(new EngineDescriptor(newId(), "Luke's Plan")), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(testPlan);

        TestIdentifier methodIdentifier =
                identifiersAsParentOnTestPlan(testPlan, newClassDescriptor(), newMethodDescriptor(String.class));

        adapter.executionStarted(methodIdentifier);
        verify(listener).testStarting(entryCaptor.capture());

        ReportEntry entry = entryCaptor.getValue();
        assertEquals(MY_TEST_METHOD_NAME + "(String)", entry.getName());
        assertNull(entry.getNameText());
        assertEquals(MyTestClass.class.getName(), entry.getSourceName());
        assertEquals(
                "org.apache.maven.surefire.junitplatform.RunListenerAdapterTest$MyTestClass", entry.getSourceText());
        assertNull(entry.getStackTraceWriter());
    }

    @Test
    public void distinguishedJUnit6ParameterizedClassInvocationsByIndex() throws Exception {
        // JUnit 6 @ParameterizedClass uses [class-template-invocation:#N] parents with a ClassSource.
        // The method's own legacy name has no [N] suffix (unlike JUnit 5.14 / @ParameterizedTest),
        // so invocations must still be reported under distinct names or rerunFailingTestsCount
        // aggregates a pass+fail pair as a flake (#3303).
        EngineDescriptor engine = new EngineDescriptor(UniqueId.forEngine("junit-jupiter"), "JUnit Jupiter");
        TestDescriptor classTemplate = newParameterizedClassTemplateDescriptor(engine.getUniqueId());
        engine.addChild(classTemplate);

        TestDescriptor invocation1 = newParameterizedClassInvocationDescriptor(classTemplate.getUniqueId(), 1);
        TestDescriptor method1 = newUnparameterizedMethodDescriptor(invocation1.getUniqueId());
        classTemplate.addChild(invocation1);
        invocation1.addChild(method1);

        TestDescriptor invocation2 = newParameterizedClassInvocationDescriptor(classTemplate.getUniqueId(), 2);
        TestDescriptor method2 = newUnparameterizedMethodDescriptor(invocation2.getUniqueId());
        classTemplate.addChild(invocation2);
        invocation2.addChild(method2);

        TestPlan plan = TestPlan.from(false, singletonList(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(plan);

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(classTemplate));
        adapter.executionStarted(TestIdentifier.from(invocation1));
        adapter.executionStarted(TestIdentifier.from(method1));
        adapter.executionFinished(TestIdentifier.from(method1), successful());
        adapter.executionFinished(TestIdentifier.from(invocation1), successful());
        adapter.executionStarted(TestIdentifier.from(invocation2));
        adapter.executionStarted(TestIdentifier.from(method2));
        adapter.executionFinished(TestIdentifier.from(method2), failed(new AssertionError("fail")));

        ArgumentCaptor<ReportEntry> started = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener, times(2)).testStarting(started.capture());
        assertEquals(
                MY_TEST_METHOD_NAME + "()[1]", started.getAllValues().get(0).getName());
        assertEquals(
                MY_TEST_METHOD_NAME + "()[2]", started.getAllValues().get(1).getName());

        ArgumentCaptor<ReportEntry> failed = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener).testFailed(failed.capture());
        assertEquals(MY_TEST_METHOD_NAME + "()[2]", failed.getValue().getName());
        assertThat(failed.getValue().getName())
                .isNotEqualTo(started.getAllValues().get(0).getName());
    }

    @Test
    public void completesParameterizedClassReportOnceAfterAllInvocations() throws Exception {
        EngineDescriptor engine = new EngineDescriptor(UniqueId.forEngine("junit-jupiter"), "JUnit Jupiter");
        TestDescriptor classTemplate = newParameterizedClassTemplateDescriptor(engine.getUniqueId());
        engine.addChild(classTemplate);

        TestDescriptor invocation1 = newParameterizedClassInvocationDescriptor(classTemplate.getUniqueId(), 1);
        TestDescriptor method1 = newUnparameterizedMethodDescriptor(invocation1.getUniqueId());
        classTemplate.addChild(invocation1);
        invocation1.addChild(method1);

        TestDescriptor invocation2 = newParameterizedClassInvocationDescriptor(classTemplate.getUniqueId(), 2);
        TestDescriptor method2 = newUnparameterizedMethodDescriptor(invocation2.getUniqueId());
        classTemplate.addChild(invocation2);
        invocation2.addChild(method2);

        TestPlan plan = TestPlan.from(false, singletonList(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(plan);

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(classTemplate));
        adapter.executionStarted(TestIdentifier.from(invocation1));
        adapter.executionStarted(TestIdentifier.from(method1));
        adapter.executionFinished(TestIdentifier.from(method1), successful());
        adapter.executionFinished(TestIdentifier.from(invocation1), successful());
        adapter.executionStarted(TestIdentifier.from(invocation2));
        adapter.executionStarted(TestIdentifier.from(method2));
        adapter.executionFinished(TestIdentifier.from(method2), successful());
        adapter.executionFinished(TestIdentifier.from(invocation2), successful());

        verify(listener, times(1)).testSetStarting(any());
        verify(listener, never()).testSetCompleted(any());

        adapter.executionFinished(TestIdentifier.from(classTemplate), successful());

        verify(listener, times(1)).testSetCompleted(any());
    }

    @Test
    public void distinguishedNestedJUnit6ParameterizedClassInvocations() throws Exception {
        EngineDescriptor engine = new EngineDescriptor(UniqueId.forEngine("junit-jupiter"), "JUnit Jupiter");
        TestDescriptor outerTemplate = newParameterizedClassTemplateDescriptor(engine.getUniqueId());
        engine.addChild(outerTemplate);

        TestDescriptor outer1 = newParameterizedClassInvocationDescriptor(outerTemplate.getUniqueId(), 1);
        TestDescriptor innerTemplate1 = newParameterizedClassTemplateDescriptor(outer1.getUniqueId());
        TestDescriptor inner1 = newParameterizedClassInvocationDescriptor(innerTemplate1.getUniqueId(), 1);
        TestDescriptor method11 = newUnparameterizedMethodDescriptor(inner1.getUniqueId());
        outerTemplate.addChild(outer1);
        outer1.addChild(innerTemplate1);
        innerTemplate1.addChild(inner1);
        inner1.addChild(method11);

        TestDescriptor outer2 = newParameterizedClassInvocationDescriptor(outerTemplate.getUniqueId(), 2);
        TestDescriptor innerTemplate2 = newParameterizedClassTemplateDescriptor(outer2.getUniqueId());
        TestDescriptor inner2 = newParameterizedClassInvocationDescriptor(innerTemplate2.getUniqueId(), 1);
        TestDescriptor method21 = newUnparameterizedMethodDescriptor(inner2.getUniqueId());
        outerTemplate.addChild(outer2);
        outer2.addChild(innerTemplate2);
        innerTemplate2.addChild(inner2);
        inner2.addChild(method21);

        TestPlan plan = TestPlan.from(false, singletonList(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(plan);

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(outerTemplate));
        adapter.executionStarted(TestIdentifier.from(outer1));
        adapter.executionStarted(TestIdentifier.from(innerTemplate1));
        adapter.executionStarted(TestIdentifier.from(inner1));
        adapter.executionStarted(TestIdentifier.from(method11));
        adapter.executionFinished(TestIdentifier.from(method11), successful());
        adapter.executionStarted(TestIdentifier.from(outer2));
        adapter.executionStarted(TestIdentifier.from(innerTemplate2));
        adapter.executionStarted(TestIdentifier.from(inner2));
        adapter.executionStarted(TestIdentifier.from(method21));
        adapter.executionFinished(TestIdentifier.from(method21), failed(new AssertionError("fail")));

        ArgumentCaptor<ReportEntry> started = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener, times(2)).testStarting(started.capture());
        assertEquals(
                MY_TEST_METHOD_NAME + "()[1][1]", started.getAllValues().get(0).getName());
        assertEquals(
                MY_TEST_METHOD_NAME + "()[2][1]", started.getAllValues().get(1).getName());
    }

    @Test
    public void doesNotReappendClassIndexWhenLegacyNameAlreadyHasIt() throws Exception {
        // JUnit 6.1+ parameterized methods already report method()[class][method].
        EngineDescriptor engine = new EngineDescriptor(UniqueId.forEngine("junit-jupiter"), "JUnit Jupiter");
        TestDescriptor classTemplate = newParameterizedClassTemplateDescriptor(engine.getUniqueId());
        engine.addChild(classTemplate);

        TestDescriptor invocation = newParameterizedClassInvocationDescriptor(classTemplate.getUniqueId(), 1);
        TestDescriptor method = newLegacyIndexedMethodDescriptor(invocation.getUniqueId(), "()[1][2]", 2);
        classTemplate.addChild(invocation);
        invocation.addChild(method);

        TestPlan plan = TestPlan.from(false, singletonList(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(plan);

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(classTemplate));
        adapter.executionStarted(TestIdentifier.from(invocation));
        adapter.executionStarted(TestIdentifier.from(method));
        adapter.executionFinished(TestIdentifier.from(method), successful());

        ArgumentCaptor<ReportEntry> started = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener).testStarting(started.capture());
        assertEquals(MY_TEST_METHOD_NAME + "()[1][2]", started.getValue().getName());
    }

    @Test
    public void classIndexGoesBeforeMethodIndexWhenLegacyNameOnlyHasMethodIndex() throws Exception {
        // JUnit 6.0 @ParameterizedTest under @ParameterizedClass: legacy is foo()[m] only.
        EngineDescriptor engine = new EngineDescriptor(UniqueId.forEngine("junit-jupiter"), "JUnit Jupiter");
        TestDescriptor classTemplate = newParameterizedClassTemplateDescriptor(engine.getUniqueId());
        engine.addChild(classTemplate);

        TestDescriptor invocation = newParameterizedClassInvocationDescriptor(classTemplate.getUniqueId(), 2);
        TestDescriptor method = newLegacyIndexedMethodDescriptor(invocation.getUniqueId(), "()[1]", 1);
        classTemplate.addChild(invocation);
        invocation.addChild(method);

        TestPlan plan = TestPlan.from(false, singletonList(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(plan);

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(classTemplate));
        adapter.executionStarted(TestIdentifier.from(invocation));
        adapter.executionStarted(TestIdentifier.from(method));
        adapter.executionFinished(TestIdentifier.from(method), successful());

        ArgumentCaptor<ReportEntry> started = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener).testStarting(started.capture());
        assertEquals(MY_TEST_METHOD_NAME + "()[2][1]", started.getValue().getName());
    }

    @Test
    public void classAndMethodIndexOnTheDiagonalStayDistinct() throws Exception {
        EngineDescriptor engine = new EngineDescriptor(UniqueId.forEngine("junit-jupiter"), "JUnit Jupiter");
        TestDescriptor classTemplate = newParameterizedClassTemplateDescriptor(engine.getUniqueId());
        engine.addChild(classTemplate);

        TestDescriptor invocation = newParameterizedClassInvocationDescriptor(classTemplate.getUniqueId(), 2);
        TestDescriptor method = newLegacyIndexedMethodDescriptor(invocation.getUniqueId(), "()[2]", 2);
        classTemplate.addChild(invocation);
        invocation.addChild(method);

        TestPlan plan = TestPlan.from(false, singletonList(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(plan);

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(classTemplate));
        adapter.executionStarted(TestIdentifier.from(invocation));
        adapter.executionStarted(TestIdentifier.from(method));
        adapter.executionFinished(TestIdentifier.from(method), successful());

        ArgumentCaptor<ReportEntry> started = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener).testStarting(started.capture());
        assertEquals(MY_TEST_METHOD_NAME + "()[2][2]", started.getValue().getName());
    }

    @Test
    public void notifiedEagerlyForTestSetWhenClassExecutionStarted() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor parent = newClassDescriptor();
        engine.addChild(parent);
        TestDescriptor child = newMethodDescriptor();
        parent.addChild(child);
        TestPlan plan = TestPlan.from(false, singletonList(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY);

        String className = MyTestClass.class.getName();

        adapter.testPlanExecutionStarted(plan);
        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(parent));
        verify(listener)
                .testSetStarting(new SimpleReportEntry(NORMAL_RUN, 0x0000000100000000L, className, null, null, null));
        verifyNoMoreInteractions(listener);

        adapter.executionStarted(TestIdentifier.from(child));
        verify(listener)
                .testStarting(new SimpleReportEntry(
                        NORMAL_RUN, 0x0000000100000001L, className, className, MY_TEST_METHOD_NAME, null));
        verifyNoMoreInteractions(listener);

        adapter.executionFinished(TestIdentifier.from(child), successful());
        ArgumentCaptor<SimpleReportEntry> report = ArgumentCaptor.forClass(SimpleReportEntry.class);
        verify(listener).testSucceeded(report.capture());
        assertThat(report.getValue().getRunMode()).isEqualTo(NORMAL_RUN);
        assertThat(report.getValue().getTestRunId()).isEqualTo(0x0000000100000001L);
        assertThat(report.getValue().getSourceName()).isEqualTo(className);
        assertThat(report.getValue().getSourceText()).isEqualTo(className);
        assertThat(report.getValue().getName()).isEqualTo(MY_TEST_METHOD_NAME);
        assertThat(report.getValue().getNameText()).isNull();
        assertThat(report.getValue().getElapsed()).isNotNull();
        assertThat(report.getValue().getSystemProperties()).isEmpty();
        verifyNoMoreInteractions(listener);

        adapter.executionFinished(TestIdentifier.from(parent), successful());
        report = ArgumentCaptor.forClass(SimpleReportEntry.class);
        verify(listener).testSetCompleted(report.capture());
        assertThat(report.getValue().getSourceName()).isEqualTo(className);
        assertThat(report.getValue().getName()).isNull();
        assertThat(report.getValue().getElapsed()).isNotNull();
        assertThat(report.getValue().getSystemProperties()).isNotEmpty();
        verifyNoMoreInteractions(listener);

        adapter.executionFinished(TestIdentifier.from(engine), successful());
        verifyNoMoreInteractions(listener);
    }

    @Test
    public void displayNamesInClassAndMethods() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor parent = newClassDescriptor("parent");
        engine.addChild(parent);

        UniqueId id1 = parent.getUniqueId().append(MyTestClass.class.getName(), MY_NAMED_TEST_METHOD_NAME);
        Method m1 = MyTestClass.class.getDeclaredMethod(MY_NAMED_TEST_METHOD_NAME);
        TestDescriptor child1 = new TestMethodTestDescriptorWithDisplayName(id1, MyTestClass.class, m1, "dn1");
        parent.addChild(child1);

        UniqueId id2 = parent.getUniqueId().append(MyTestClass.class.getName(), MY_TEST_METHOD_NAME);
        Method m2 = MyTestClass.class.getDeclaredMethod(MY_TEST_METHOD_NAME, String.class);
        TestDescriptor child2 = new TestMethodTestDescriptor(
                id2,
                MyTestClass.class,
                m2,
                Collections::emptyList,
                new DefaultJupiterConfiguration(CONFIG_PARAMS, OUTPUT_DIRECTORY));
        parent.addChild(child2);

        TestPlan plan = TestPlan.from(false, singletonList(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY);

        InOrder inOrder = inOrder(listener);

        adapter.testPlanExecutionStarted(plan);

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(parent));
        ArgumentCaptor<SimpleReportEntry> report = ArgumentCaptor.forClass(SimpleReportEntry.class);
        inOrder.verify(listener).testSetStarting(report.capture());
        assertThat(report.getValue().getTestRunId()).isEqualTo(0x0000000100000000L);
        assertThat(report.getValue().getSourceName()).isEqualTo(MyTestClass.class.getName());
        assertThat(report.getValue().getSourceText()).isNull();
        assertThat(report.getValue().getName()).isNull();
        assertThat(report.getValue().getSystemProperties()).isEmpty();
        verifyNoMoreInteractions(listener);

        adapter.executionStarted(TestIdentifier.from(child1));
        report = ArgumentCaptor.forClass(SimpleReportEntry.class);
        inOrder.verify(listener).testStarting(report.capture());
        assertThat(report.getValue().getTestRunId()).isEqualTo(0x0000000100000001L);
        assertThat(report.getValue().getSourceName()).isEqualTo(MyTestClass.class.getName());
        assertThat(report.getValue().getSourceText()).isEqualTo(MyTestClass.class.getName());
        assertThat(report.getValue().getName()).isEqualTo(MY_NAMED_TEST_METHOD_NAME);
        assertThat(report.getValue().getNameText()).isEqualTo("dn1");
        inOrder.verifyNoMoreInteractions();

        adapter.executionFinished(TestIdentifier.from(child1), successful());
        report = ArgumentCaptor.forClass(SimpleReportEntry.class);
        inOrder.verify(listener).testSucceeded(report.capture());
        assertThat(report.getValue().getRunMode()).isEqualTo(NORMAL_RUN);
        assertThat(report.getValue().getTestRunId()).isEqualTo(0x0000000100000001L);
        assertThat(report.getValue().getSourceName()).isEqualTo(MyTestClass.class.getName());
        assertThat(report.getValue().getSourceText()).isEqualTo(MyTestClass.class.getName());
        assertThat(report.getValue().getName()).isEqualTo(MY_NAMED_TEST_METHOD_NAME);
        assertThat(report.getValue().getNameText()).isEqualTo("dn1");
        assertThat(report.getValue().getElapsed()).isNotNull();
        assertThat(report.getValue().getSystemProperties()).isEmpty();
        inOrder.verifyNoMoreInteractions();

        adapter.executionStarted(TestIdentifier.from(child2));
        inOrder.verify(listener)
                .testStarting(new SimpleReportEntry(
                        NORMAL_RUN,
                        0x0000000100000002L,
                        MyTestClass.class.getName(),
                        MyTestClass.class.getName(),
                        MY_TEST_METHOD_NAME + "(String)",
                        null));
        inOrder.verifyNoMoreInteractions();

        Exception assumptionFailure = new Exception();
        adapter.executionFinished(TestIdentifier.from(child2), aborted(assumptionFailure));
        report = ArgumentCaptor.forClass(SimpleReportEntry.class);
        inOrder.verify(listener).testAssumptionFailure(report.capture());
        assertThat(report.getValue().getRunMode()).isEqualTo(NORMAL_RUN);
        assertThat(report.getValue().getTestRunId()).isEqualTo(0x0000000100000002L);
        assertThat(report.getValue().getSourceName()).isEqualTo(MyTestClass.class.getName());
        assertThat(report.getValue().getSourceText()).isEqualTo(MyTestClass.class.getName());
        assertThat(report.getValue().getName()).isEqualTo(MY_TEST_METHOD_NAME + "(String)");
        assertThat(report.getValue().getNameText()).isNull();
        assertThat(report.getValue().getElapsed()).isNotNull();
        assertThat(report.getValue().getSystemProperties()).isEmpty();
        assertThat(report.getValue().getStackTraceWriter()).isNotNull();
        assertThat(report.getValue().getStackTraceWriter().getThrowable().getTarget())
                .isSameAs(assumptionFailure);
        inOrder.verifyNoMoreInteractions();

        adapter.executionFinished(TestIdentifier.from(parent), successful());
        inOrder.verify(listener).testSetCompleted(report.capture());
        assertThat(report.getValue().getSourceName()).isEqualTo(MyTestClass.class.getName());
        assertThat(report.getValue().getSourceText()).isNull();
        assertThat(report.getValue().getName()).isNull();
        assertThat(report.getValue().getNameText()).isNull();
        assertThat(report.getValue().getElapsed()).isNotNull();
        assertThat(report.getValue().getSystemProperties()).isNotEmpty();
        assertThat(report.getValue().getStackTraceWriter()).isNull();
        inOrder.verifyNoMoreInteractions();

        adapter.executionFinished(TestIdentifier.from(engine), successful());
        inOrder.verifyNoMoreInteractions();
    }

    @Test
    public void notifiedForUnclassifiedTestIdentifier() throws Exception {
        EngineDescriptor engine = new EngineDescriptor(UniqueId.forEngine("engine"), "engine") {
            @Override
            public Type getType() {
                return TEST;
            }
        };
        TestPlan plan = TestPlan.from(false, singletonList(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY);

        adapter.testPlanExecutionStarted(plan);
        assertThat((TestPlan) getInternalState(adapter, "testPlan")).isSameAs(plan);
        assertThat((Map) getInternalState(adapter, "testStartTime")).isEmpty();

        adapter.executionStarted(TestIdentifier.from(engine));
        verify(listener)
                .testStarting(
                        new SimpleReportEntry(NORMAL_RUN, 0x0000000100000001L, "engine", "engine", "engine", null));
        verifyNoMoreInteractions(listener);

        adapter.executionFinished(TestIdentifier.from(engine), successful());
        ArgumentCaptor<SimpleReportEntry> report = ArgumentCaptor.forClass(SimpleReportEntry.class);
        verify(listener).testSucceeded(report.capture());
        assertThat(report.getValue().getRunMode()).isEqualTo(NORMAL_RUN);
        assertThat(report.getValue().getTestRunId()).isEqualTo(0x0000000100000001L);
        assertThat(report.getValue().getSourceName()).isEqualTo("engine");
        assertThat(report.getValue().getSourceText()).isEqualTo("engine");
        assertThat(report.getValue().getName()).isEqualTo("engine");
        assertThat(report.getValue().getNameText()).isNull();
        assertThat(report.getValue().getElapsed()).isNotNull();
        assertThat(report.getValue().getStackTraceWriter()).isNull();
        assertThat(report.getValue().getSystemProperties()).isEmpty();

        adapter.testPlanExecutionFinished(plan);
        assertThat((TestPlan) getInternalState(adapter, "testPlan")).isNull();
        assertThat((Map) getInternalState(adapter, "testStartTime")).isEmpty();

        verifyNoMoreInteractions(listener);
    }

    @Test
    public void notNotifiedWhenEngineExecutionStarted() {
        adapter.executionStarted(newEngineIdentifier());
        verify(listener, never()).testStarting(any());
    }

    @Test
    public void notifiedWhenMethodExecutionSkipped() throws Exception {
        adapter.executionSkipped(newMethodIdentifier(), "test");
        verify(listener).testSkipped(any());
    }

    @Test
    public void saysWhyTestsAreSkippedAfterTooManyFailures() throws Exception {
        CancellationTokenAdapter token = mock(CancellationTokenAdapter.class);
        adapter.setCancellationToken(token);
        adapter.executionSkipped(newMethodIdentifier(), "disabled");
        when(token.isCancelled()).thenReturn(true);
        adapter.executionSkipped(newMethodIdentifier(), "from JUnit");
        // what TestNG does
        TestIdentifier stopped = newMethodIdentifier();
        adapter.executionStarted(stopped);
        adapter.executionFinished(stopped, aborted(new TestSkippedException("from TestNG")));
        // reruns are not stopped
        adapter.setRunMode(RERUN_TEST_AFTER_FAILURE);
        adapter.executionSkipped(newMethodIdentifier(), "disabled");

        ArgumentCaptor<ReportEntry> skipped = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener, times(3)).testSkipped(skipped.capture());
        verify(listener).testAssumptionFailure(skipped.capture());
        assertThat(skipped.getAllValues())
                .extracting(ReportEntry::getMessage)
                .containsExactly("disabled", Stoppable.SKIP_MESSAGE, "disabled", Stoppable.SKIP_MESSAGE);
    }

    @Test
    public void notifiedWithCorrectNamesWhenClassExecutionSkipped() throws Exception {
        EngineDescriptor engineDescriptor = new EngineDescriptor(newId(), "Luke's Plan");
        TestDescriptor classTestDescriptor = newClassDescriptor();
        TestDescriptor method1 = newMethodDescriptor();
        classTestDescriptor.addChild(method1);
        TestDescriptor method2 = newMethodDescriptor();
        classTestDescriptor.addChild(method2);
        engineDescriptor.addChild(classTestDescriptor);
        TestPlan testPlan = TestPlan.from(false, singletonList(engineDescriptor), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(testPlan);

        TestIdentifier classIdentifier =
                identifiersAsParentOnTestPlan(testPlan, newEngineDescriptor(), newClassDescriptor());

        ArgumentCaptor<TestSetReportEntry> entryCaptor1 = ArgumentCaptor.forClass(TestSetReportEntry.class);
        ArgumentCaptor<ReportEntry> entryCaptor2 = ArgumentCaptor.forClass(ReportEntry.class);
        ArgumentCaptor<ReportEntry> entryCaptor3 = ArgumentCaptor.forClass(ReportEntry.class);
        ArgumentCaptor<TestSetReportEntry> entryCaptor4 = ArgumentCaptor.forClass(TestSetReportEntry.class);

        adapter.executionSkipped(classIdentifier, "test");
        verify(listener).testSetStarting(entryCaptor1.capture());
        verify(listener).testSkipped(entryCaptor2.capture());
        verify(listener).testSkipped(entryCaptor3.capture());
        verify(listener).testSetCompleted(entryCaptor4.capture());

        ReportEntry entry1 = entryCaptor1.getValue();
        assertNull(entry1.getName());
        assertEquals(MyTestClass.class.getTypeName(), entry1.getSourceName());

        ReportEntry entry4 = entryCaptor1.getValue();
        assertNull(entry4.getName());
        assertEquals(MyTestClass.class.getTypeName(), entry4.getSourceName());
    }

    @Test
    public void notifiedWhenMethodExecutionAborted() throws Exception {
        adapter.executionFinished(newMethodIdentifier(), aborted(null));
        verify(listener).testAssumptionFailure(any());
    }

    @Test
    public void notifiedForAllDescendantTestsWhenClassExecutionAborted() throws Exception {
        TestDescriptor classDescriptor = newClassDescriptor();
        UniqueId classId = classDescriptor.getUniqueId();
        TestDescriptor directMethod =
                newMethodDescriptor(classId.append("method", MY_TEST_METHOD_NAME), MY_TEST_METHOD_NAME);
        TestDescriptor nestedContainer =
                new EngineDescriptor(classId.append("nested", "container"), "nested container");
        TestDescriptor nestedMethod = newMethodDescriptor(
                nestedContainer.getUniqueId().append("method", MY_NAMED_TEST_METHOD_NAME), MY_NAMED_TEST_METHOD_NAME);
        classDescriptor.addChild(directMethod);
        classDescriptor.addChild(nestedContainer);
        nestedContainer.addChild(nestedMethod);

        TestPlan testPlan = TestPlan.from(false, singletonList(classDescriptor), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(testPlan);

        TestIdentifier classIdentifier = TestIdentifier.from(classDescriptor);
        TestSkippedException assumption = new TestSkippedException("skipped");
        adapter.executionStarted(classIdentifier);
        adapter.executionFinished(classIdentifier, aborted(assumption));

        ArgumentCaptor<ReportEntry> skippedTests = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener, times(2)).testAssumptionFailure(skippedTests.capture());
        verify(listener).testSetStarting(any());
        verify(listener).testSetCompleted(any());

        assertThat(skippedTests.getAllValues())
                .extracting(ReportEntry::getName)
                .containsExactlyInAnyOrder(MY_TEST_METHOD_NAME, MY_NAMED_TEST_METHOD_NAME);
        assertThat(skippedTests.getAllValues()).allSatisfy(report -> {
            assertThat(report.getSourceName()).isEqualTo(MyTestClass.class.getName());
            assertThat(report.getStackTraceWriter()).isNotNull();
            assertThat(report.getStackTraceWriter().getThrowable().getTarget()).isSameAs(assumption);
        });
    }

    @Test
    public void notifiedWithSyntheticSkipWhenAbortedClassHasNoDescendantTests() {
        TestDescriptor classDescriptor = newClassDescriptor();
        TestPlan testPlan = TestPlan.from(false, singletonList(classDescriptor), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(testPlan);

        TestSkippedException t = new TestSkippedException("skipped");
        adapter.executionFinished(TestIdentifier.from(classDescriptor), aborted(t));
        String source = MyTestClass.class.getName();
        StackTraceWriter stw = new DefaultStackTraceWriter(source, "initializationError", t);
        ArgumentCaptor<SimpleReportEntry> report = ArgumentCaptor.forClass(SimpleReportEntry.class);
        verify(listener).testAssumptionFailure(report.capture());
        assertThat(report.getValue().getSourceName()).isEqualTo(source);
        assertThat(report.getValue().getName()).isEqualTo("initializationError");
        assertThat(report.getValue().getStackTraceWriter()).isEqualTo(stw);

        report = ArgumentCaptor.forClass(SimpleReportEntry.class);
        verify(listener).testSetCompleted(report.capture());
        assertThat(report.getValue().getSourceName()).isEqualTo(source);
        assertThat(report.getValue().getName()).isNull();
        assertThat(report.getValue().getStackTraceWriter()).isNull();
    }

    @Test
    public void doesNotSkipDescendantsWhenClassAbortsAfterTestStarted() throws Exception {
        TestDescriptor classDescriptor = newClassDescriptor();
        TestDescriptor nestedContainer =
                new EngineDescriptor(classDescriptor.getUniqueId().append("nested-class", "Nested"), "Nested");
        TestDescriptor methodDescriptor = newMethodDescriptor(
                nestedContainer.getUniqueId().append("method", MY_TEST_METHOD_NAME), MY_TEST_METHOD_NAME);
        classDescriptor.addChild(nestedContainer);
        nestedContainer.addChild(methodDescriptor);
        TestPlan testPlan = TestPlan.from(false, singletonList(classDescriptor), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(testPlan);

        TestIdentifier classIdentifier = TestIdentifier.from(classDescriptor);
        TestIdentifier methodIdentifier = TestIdentifier.from(methodDescriptor);
        TestSkippedException assumption = new TestSkippedException("after all skipped");
        adapter.executionStarted(classIdentifier);
        adapter.executionStarted(methodIdentifier);
        adapter.executionFinished(methodIdentifier, successful());
        adapter.executionFinished(classIdentifier, aborted(assumption));

        verify(listener).testSucceeded(any());
        verify(listener, never()).testAssumptionFailure(any());
        ArgumentCaptor<SimpleReportEntry> report = ArgumentCaptor.forClass(SimpleReportEntry.class);
        verify(listener).testSetCompleted(report.capture());
        assertThat(report.getValue().getStackTraceWriter().getThrowable().getTarget())
                .isSameAs(assumption);
    }

    @Test
    public void notifiedOfContainerFailureWhenErrored() throws Exception {
        adapter.executionFinished(newContainerIdentifier(), failed(new RuntimeException()));
        verify(listener).testError(any());
    }

    @Test
    public void notifiedOfContainerFailureWhenFailed() throws Exception {
        adapter.executionFinished(newContainerIdentifier(), failed(new AssertionError()));
        verify(listener).testFailed(any());
    }

    @Test
    public void notifiedWhenMethodExecutionFailed() throws Exception {
        adapter.executionFinished(newMethodIdentifier(), failed(new AssertionError()));
        verify(listener).testFailed(any());
    }

    @Test
    public void notifiedWhenMethodExecutionFailedWithError() throws Exception {
        adapter.executionFinished(newMethodIdentifier(), failed(new RuntimeException()));
        verify(listener).testError(any());
    }

    @Test
    public void notifiedWithCorrectNamesWhenClassExecutionFailed() {
        ArgumentCaptor<ReportEntry> entryCaptor = ArgumentCaptor.forClass(ReportEntry.class);
        TestPlan testPlan = TestPlan.from(
                false, singletonList(new EngineDescriptor(newId(), "Luke's Plan")), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(testPlan);

        adapter.executionFinished(
                identifiersAsParentOnTestPlan(testPlan, newClassDescriptor()), failed(new AssertionError()));
        verify(listener).testFailed(entryCaptor.capture());

        ReportEntry entry = entryCaptor.getValue();
        assertEquals(MyTestClass.class.getTypeName(), entry.getSourceName());
        assertEquals("initializationError", entry.getName());
        assertNotNull(entry.getStackTraceWriter());
        assertNotNull(entry.getStackTraceWriter().getThrowable());
        assertThat(entry.getStackTraceWriter().getThrowable().getTarget()).isInstanceOf(AssertionError.class);
    }

    @Test
    public void notifiedWithCorrectNamesWhenClassExecutionErrored() {
        ArgumentCaptor<ReportEntry> entryCaptor = ArgumentCaptor.forClass(ReportEntry.class);
        TestPlan testPlan = TestPlan.from(
                false, singletonList(new EngineDescriptor(newId(), "Luke's Plan")), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(testPlan);

        adapter.executionFinished(
                identifiersAsParentOnTestPlan(testPlan, newClassDescriptor()), failed(new RuntimeException()));
        verify(listener).testError(entryCaptor.capture());

        ReportEntry entry = entryCaptor.getValue();
        assertEquals(MyTestClass.class.getTypeName(), entry.getSourceName());
        assertEquals("initializationError", entry.getName());
        assertNotNull(entry.getStackTraceWriter());
        assertNotNull(entry.getStackTraceWriter().getThrowable());
        assertThat(entry.getStackTraceWriter().getThrowable().getTarget()).isInstanceOf(RuntimeException.class);
    }

    @Test
    public void notifiedWithExecutionErrorWhenClassFailsAfterSuccessfulTest() throws Exception {
        // Simulates @AfterAll: a test method already succeeded, then the class container fails.
        ArgumentCaptor<ReportEntry> entryCaptor = ArgumentCaptor.forClass(ReportEntry.class);
        EngineDescriptor engineDescriptor = newEngineDescriptor();
        TestDescriptor classDescriptor = newClassDescriptor();
        TestDescriptor methodDescriptor = newMethodDescriptor();
        engineDescriptor.addChild(classDescriptor);
        classDescriptor.addChild(methodDescriptor);

        TestPlan testPlan = TestPlan.from(false, singleton(engineDescriptor), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(testPlan);

        TestIdentifier classIdentifier = TestIdentifier.from(classDescriptor);
        TestIdentifier methodIdentifier = TestIdentifier.from(methodDescriptor);

        adapter.executionStarted(classIdentifier);
        adapter.executionStarted(methodIdentifier);
        adapter.executionFinished(methodIdentifier, successful());
        adapter.executionFinished(classIdentifier, failed(new RuntimeException("AfterAll always fails")));

        verify(listener).testSucceeded(any());
        verify(listener).testError(entryCaptor.capture());

        ReportEntry entry = entryCaptor.getValue();
        assertEquals(MyTestClass.class.getTypeName(), entry.getSourceName());
        assertEquals("executionError", entry.getName());
        // AfterAll must not be queued for rerun of already-passing tests (#3412)
        assertThat(adapter.hasFailingTests()).isFalse();
    }

    @Test
    public void classFailingAfterItsOnlyTestFailedIsAnInitializationError() throws Exception {
        // like an @AfterAll that fails because the failed test left a mess behind
        EngineDescriptor engineDescriptor = newEngineDescriptor();
        TestDescriptor classDescriptor = newClassDescriptor();
        TestDescriptor methodDescriptor = newMethodDescriptor();
        engineDescriptor.addChild(classDescriptor);
        classDescriptor.addChild(methodDescriptor);
        adapter.testPlanExecutionStarted(
                TestPlan.from(false, singleton(engineDescriptor), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        TestIdentifier classIdentifier = TestIdentifier.from(classDescriptor);
        TestIdentifier methodIdentifier = TestIdentifier.from(methodDescriptor);
        adapter.executionStarted(classIdentifier);
        adapter.executionStarted(methodIdentifier);
        adapter.executionFinished(methodIdentifier, failed(new RuntimeException("test failed")));
        adapter.executionFinished(classIdentifier, failed(new RuntimeException("AfterAll failed")));

        ArgumentCaptor<ReportEntry> errors = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener, times(2)).testError(errors.capture());
        assertEquals("initializationError", errors.getAllValues().get(1).getName());
        // no test passed, so the class is rerun, and its @AfterAll can still turn out to be a flake
        assertThat(adapter.getFailures().keySet()).contains(classIdentifier);
    }

    @Test
    public void notifiedWithCorrectNamesWhenContainerFailed() throws Exception {
        ArgumentCaptor<ReportEntry> entryCaptor = ArgumentCaptor.forClass(ReportEntry.class);
        TestPlan testPlan = TestPlan.from(
                false, singletonList(new EngineDescriptor(newId(), "Luke's Plan")), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(testPlan);

        adapter.executionFinished(newContainerIdentifier(), failed(new RuntimeException()));
        verify(listener).testError(entryCaptor.capture());

        ReportEntry entry = entryCaptor.getValue();
        assertEquals(MyTestClass.class.getTypeName(), entry.getSourceName());
        assertEquals(MY_TEST_METHOD_NAME, entry.getName());
        assertNotNull(entry.getStackTraceWriter());
        assertNotNull(entry.getStackTraceWriter().getThrowable());
        assertThat(entry.getStackTraceWriter().getThrowable().getTarget()).isInstanceOf(RuntimeException.class);
    }

    @Test
    public void notifiedWhenMethodExecutionSucceeded() throws Exception {
        adapter.executionFinished(newMethodIdentifier(), successful());
        verify(listener).testSucceeded(any());
    }

    @Test
    public void notifiedForTestSetWhenClassExecutionSucceeded() {
        EngineDescriptor engineDescriptor = newEngineDescriptor();
        TestDescriptor classDescriptor = newClassDescriptor();
        engineDescriptor.addChild(classDescriptor);
        adapter.testPlanExecutionStarted(
                TestPlan.from(false, singleton(engineDescriptor), CONFIG_PARAMS, OUTPUT_DIRECTORY));
        adapter.executionStarted(TestIdentifier.from(classDescriptor));

        adapter.executionFinished(TestIdentifier.from(classDescriptor), successful());

        String className = MyTestClass.class.getName();

        verify(listener)
                .testSetStarting(new SimpleReportEntry(NORMAL_RUN, 0x0000000100000000L, className, null, null, null));

        ArgumentCaptor<SimpleReportEntry> report = ArgumentCaptor.forClass(SimpleReportEntry.class);
        verify(listener).testSetCompleted(report.capture());
        assertThat(report.getValue().getRunMode()).isEqualTo(NORMAL_RUN);
        assertThat(report.getValue().getTestRunId()).isEqualTo(0x0000000100000000L);
        assertThat(report.getValue().getSourceName()).isEqualTo(className);
        assertThat(report.getValue().getSourceText()).isNull();
        assertThat(report.getValue().getName()).isNull();
        assertThat(report.getValue().getNameText()).isNull();
        assertThat(report.getValue().getStackTraceWriter()).isNull();
        assertThat(report.getValue().getElapsed()).isNotNull();
        assertThat(report.getValue().getSystemProperties()).isNotEmpty();

        verify(listener, never()).testSucceeded(any());

        verifyNoMoreInteractions(listener);
    }

    @Test
    public void nestedClassSharesTheTestSetOfItsOuterClass() throws Exception {
        EngineDescriptor engine = new EngineDescriptor(UniqueId.forEngine("junit-jupiter"), "JUnit Jupiter");
        TestDescriptor outer = newOuterClassDescriptor(engine);
        TestDescriptor nested = newNestedClassDescriptor(outer);
        outer.addChild(newMethodDescriptor(outer.getUniqueId().append("method", "outer"), MY_TEST_METHOD_NAME));
        nested.addChild(newMethodDescriptor(nested.getUniqueId().append("method", "inner"), MY_TEST_METHOD_NAME));
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        executeSuccessfully(engine);

        assertOneTestSetFor(MyTestClass.class, 2);
    }

    @Test
    public void nestedJUnit3SuitesShareTheTestSetOfTheirOuterClass() throws Exception {
        // Like Guava's testlib: suite() nests a TestSuite per tester class, again for every feature set.
        // Vintage gives each of those suites a ClassSource (#3511).
        EngineDescriptor engine = new EngineDescriptor(UniqueId.forEngine("junit-vintage"), "JUnit Vintage");
        TestDescriptor runner = newClassContainer(
                engine.getUniqueId().append("runner", MyTestClass.class.getName()), MyTestClass.class);
        engine.addChild(runner);
        for (String size : new String[] {"one", "several"}) {
            TestDescriptor features = newContainer(runner.getUniqueId().append("test", size), "[size: " + size + "]");
            TestDescriptor tester = newClassContainer(
                    features.getUniqueId().append("test", MyNestedTestClass.class.getName()), MyNestedTestClass.class);
            tester.addChild(newMethodDescriptor(tester.getUniqueId().append("test", "test"), MY_TEST_METHOD_NAME));
            features.addChild(tester);
            runner.addChild(features);
        }
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        executeSuccessfully(engine);

        assertOneTestSetFor(MyTestClass.class, 2);
    }

    @Test
    public void classesInsideASuiteKeepTheirOwnTestSet() throws Exception {
        EngineDescriptor suiteEngine =
                new EngineDescriptor(UniqueId.forEngine("junit-platform-suite"), "JUnit Platform Suite");
        TestDescriptor suiteClass = newClassContainer(
                suiteEngine.getUniqueId().append("suite", MySuiteClass.class.getName()), MySuiteClass.class);
        TestDescriptor jupiterEngine =
                newContainer(suiteClass.getUniqueId().append("engine", "junit-jupiter"), "JUnit Jupiter");
        TestDescriptor testClass = newClassContainer(
                jupiterEngine.getUniqueId().append("class", MyTestClass.class.getName()), MyTestClass.class);
        testClass.addChild(newMethodDescriptor(testClass.getUniqueId().append("method", "m"), MY_TEST_METHOD_NAME));
        jupiterEngine.addChild(testClass);
        suiteClass.addChild(jupiterEngine);
        suiteEngine.addChild(suiteClass);
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(suiteEngine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        executeSuccessfully(suiteEngine);

        ArgumentCaptor<TestSetReportEntry> started = ArgumentCaptor.forClass(TestSetReportEntry.class);
        verify(listener, times(2)).testSetStarting(started.capture());
        assertThat(started.getAllValues())
                .extracting(ReportEntry::getSourceName)
                .containsExactly(MySuiteClass.class.getName(), MyTestClass.class.getName());
        verify(listener, times(2)).testSetCompleted(any());
    }

    @Test
    public void classUnderAContainerWithoutClassKeepsItsOwnTestSet() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor group = newContainer(engine.getUniqueId().append("group", "g"), "group");
        TestDescriptor testClass = newClassContainer(group.getUniqueId().append("class", "c"), MyTestClass.class);
        testClass.addChild(newMethodDescriptor(testClass.getUniqueId().append("method", "m"), MY_TEST_METHOD_NAME));
        group.addChild(testClass);
        engine.addChild(group);
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        executeSuccessfully(engine);

        assertOneTestSetFor(MyTestClass.class, 1);
    }

    @Test
    public void failingNestedClassIsReportedInTheTestSetOfItsOuterClass() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        TestDescriptor nested = newNestedClassDescriptor(outer);
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(outer));
        adapter.executionStarted(TestIdentifier.from(nested));
        adapter.executionFinished(TestIdentifier.from(nested), failed(new RuntimeException("BeforeAll failed")));
        adapter.executionFinished(TestIdentifier.from(outer), successful());

        InOrder inOrder = inOrder(listener);
        inOrder.verify(listener).testSetStarting(any());
        ArgumentCaptor<ReportEntry> error = ArgumentCaptor.forClass(ReportEntry.class);
        inOrder.verify(listener).testError(error.capture());
        inOrder.verify(listener).testSetCompleted(any());
        inOrder.verifyNoMoreInteractions();
        assertThat(error.getValue().getSourceName()).isEqualTo(MyTestClass.class.getName());
        assertThat(error.getValue().getName()).isEqualTo("initializationError");
    }

    @Test
    public void nestedClassFailingAfterAPassingOuterTestIsAnInitializationError() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        TestDescriptor outerTest =
                newMethodDescriptor(outer.getUniqueId().append("method", "outer"), MY_TEST_METHOD_NAME);
        outer.addChild(outerTest);
        TestDescriptor nested = newNestedClassDescriptor(outer);
        nested.addChild(newMethodDescriptor(nested.getUniqueId().append("method", "inner"), MY_TEST_METHOD_NAME));
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(outer));
        adapter.executionStarted(TestIdentifier.from(outerTest));
        adapter.executionFinished(TestIdentifier.from(outerTest), successful());
        adapter.executionStarted(TestIdentifier.from(nested));
        adapter.executionFinished(TestIdentifier.from(nested), failed(new RuntimeException("BeforeAll failed")));
        adapter.executionFinished(TestIdentifier.from(outer), successful());

        ArgumentCaptor<ReportEntry> error = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener).testError(error.capture());
        assertThat(error.getValue().getName()).isEqualTo("initializationError");
        // the outer test passed, but the nested class never ran its tests, so it must be rerun
        assertThat(adapter.getFailures().keySet())
                .extracting(TestIdentifier::getUniqueId)
                .containsExactly(nested.getUniqueId().toString());
    }

    @Test
    public void testWithNoClassOfItsOwnInsideANestedClassNamesThatClass() throws Exception {
        // like dynamic tests with a classpath: source, from a @TestFactory
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        TestDescriptor outerCase = newResourceTest(outer, "outer.json");
        TestDescriptor nested = newNestedClassDescriptor(outer);
        TestDescriptor nestedCase = newResourceTest(nested, "nested.json");
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(outer));
        adapter.executionStarted(TestIdentifier.from(outerCase));
        adapter.executionFinished(TestIdentifier.from(outerCase), successful());
        adapter.executionStarted(TestIdentifier.from(nested));
        adapter.executionStarted(TestIdentifier.from(nestedCase));
        adapter.executionFinished(TestIdentifier.from(nestedCase), successful());

        ArgumentCaptor<ReportEntry> passed = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener, times(2)).testSucceeded(passed.capture());
        // a top-level class keeps its report as it was
        assertThat(passed.getAllValues().get(0).getSourceQualifiedName()).isNull();
        // a passing test of the nested class shows that its @BeforeAll passed
        assertThat(passed.getAllValues().get(1).getSourceName()).isEqualTo(MyTestClass.class.getName());
        assertThat(passed.getAllValues().get(1).getSourceQualifiedName()).isEqualTo(MyNestedTestClass.class.getName());
    }

    @Test
    public void skippedNestedClassIsReportedInTheTestSetOfItsOuterClass() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        TestDescriptor nested = newNestedClassDescriptor(outer);
        nested.addChild(newMethodDescriptor(nested.getUniqueId().append("method", "m"), MY_NAMED_TEST_METHOD_NAME));
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(outer));
        adapter.executionSkipped(TestIdentifier.from(nested), "disabled");
        adapter.executionFinished(TestIdentifier.from(outer), successful());

        InOrder inOrder = inOrder(listener);
        inOrder.verify(listener).testSetStarting(any());
        ArgumentCaptor<ReportEntry> skipped = ArgumentCaptor.forClass(ReportEntry.class);
        inOrder.verify(listener).testSkipped(skipped.capture());
        inOrder.verify(listener).testSetCompleted(any());
        inOrder.verifyNoMoreInteractions();
        assertThat(skipped.getValue().getSourceName()).isEqualTo(MyTestClass.class.getName());
        assertThat(skipped.getValue().getName()).isEqualTo(MY_NAMED_TEST_METHOD_NAME);
    }

    @Test
    public void abortedNestedClassIsReportedInTheTestSetOfItsOuterClass() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        TestDescriptor nested = newNestedClassDescriptor(outer);
        nested.addChild(newMethodDescriptor(nested.getUniqueId().append("method", "m"), MY_NAMED_TEST_METHOD_NAME));
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(outer));
        adapter.executionStarted(TestIdentifier.from(nested));
        adapter.executionFinished(TestIdentifier.from(nested), aborted(new TestSkippedException("assumption")));
        adapter.executionFinished(TestIdentifier.from(outer), successful());

        InOrder inOrder = inOrder(listener);
        inOrder.verify(listener).testSetStarting(any());
        ArgumentCaptor<ReportEntry> skipped = ArgumentCaptor.forClass(ReportEntry.class);
        inOrder.verify(listener).testAssumptionFailure(skipped.capture());
        inOrder.verify(listener).testSetCompleted(any());
        inOrder.verifyNoMoreInteractions();
        assertThat(skipped.getValue().getSourceName()).isEqualTo(MyTestClass.class.getName());
        assertThat(skipped.getValue().getName()).isEqualTo(MY_NAMED_TEST_METHOD_NAME);
    }

    @Test
    public void skippedClassReportsTheTestsOfNestedClassesAtAnyDepth() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        outer.addChild(newMethodDescriptor(outer.getUniqueId().append("method", "a"), MY_TEST_METHOD_NAME));
        TestDescriptor nested = newNestedClassDescriptor(outer);
        nested.addChild(newMethodDescriptor(nested.getUniqueId().append("method", "b"), MY_NAMED_TEST_METHOD_NAME));
        TestDescriptor deeper = newNestedClassDescriptor(nested);
        deeper.addChild(newTemplateDescriptor(deeper.getUniqueId().append("test-template", "c"), String.class));
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionSkipped(TestIdentifier.from(outer), "disabled");

        InOrder inOrder = inOrder(listener);
        inOrder.verify(listener).testSetStarting(any());
        ArgumentCaptor<ReportEntry> skipped = ArgumentCaptor.forClass(ReportEntry.class);
        inOrder.verify(listener, times(3)).testSkipped(skipped.capture());
        inOrder.verify(listener).testSetCompleted(any());
        inOrder.verifyNoMoreInteractions();
        assertThat(skipped.getAllValues())
                .extracting(ReportEntry::getName)
                .containsExactlyInAnyOrder(
                        MY_TEST_METHOD_NAME, MY_NAMED_TEST_METHOD_NAME, MY_TEST_METHOD_NAME + "(String)");
        assertThat(skipped.getAllValues())
                .extracting(ReportEntry::getSourceName)
                .containsOnly(MyTestClass.class.getName());
        assertThat(skipped.getAllValues()).extracting(ReportEntry::getMessage).containsOnly("disabled");
    }

    @Test
    public void abortedMethodContainerWithoutInvocationsIsReportedAsSkipped() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        TestDescriptor template = newTemplateDescriptor(outer.getUniqueId().append("test-template", "p"), String.class);
        outer.addChild(template);
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        TestAbortedException assumption = new TestAbortedException("no data");
        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(outer));
        adapter.executionStarted(TestIdentifier.from(template));
        adapter.executionFinished(TestIdentifier.from(template), aborted(assumption));
        adapter.executionFinished(TestIdentifier.from(outer), successful());

        InOrder inOrder = inOrder(listener);
        inOrder.verify(listener).testSetStarting(any());
        ArgumentCaptor<ReportEntry> skipped = ArgumentCaptor.forClass(ReportEntry.class);
        inOrder.verify(listener).testAssumptionFailure(skipped.capture());
        inOrder.verify(listener).testSetCompleted(any());
        inOrder.verifyNoMoreInteractions();
        assertThat(skipped.getValue().getSourceName()).isEqualTo(MyTestClass.class.getName());
        assertThat(skipped.getValue().getName()).isEqualTo(MY_TEST_METHOD_NAME + "(String)");
        assertThat(skipped.getValue().getStackTraceWriter().getThrowable().getTarget())
                .isSameAs(assumption);
    }

    @Test
    public void abortedMethodContainerDoesNotCountTheInvocationsThatRanAgain() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        TestDescriptor template = newTemplateDescriptor(outer.getUniqueId().append("test-template", "p"), String.class);
        outer.addChild(template);
        TestDescriptor invocation = newMethodDescriptor(
                template.getUniqueId().append("test-template-invocation", "#1"), MY_TEST_METHOD_NAME);
        template.addChild(invocation);
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(outer));
        adapter.executionStarted(TestIdentifier.from(template));
        adapter.executionStarted(TestIdentifier.from(invocation));
        adapter.executionFinished(TestIdentifier.from(invocation), successful());
        adapter.executionFinished(TestIdentifier.from(template), aborted(new TestAbortedException("no more data")));
        adapter.executionFinished(TestIdentifier.from(outer), successful());

        verify(listener).testSucceeded(any());
        verify(listener, never()).testAssumptionFailure(any());
        verify(listener, never()).testSkipped(any());
    }

    @Test
    public void abortedMethodContainerInAbortedClassIsSkippedOnlyOnce() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        TestDescriptor template = newTemplateDescriptor(outer.getUniqueId().append("test-template", "p"), String.class);
        outer.addChild(template);
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(outer));
        adapter.executionStarted(TestIdentifier.from(template));
        adapter.executionFinished(TestIdentifier.from(template), aborted(new TestAbortedException("no data")));
        adapter.executionFinished(TestIdentifier.from(outer), aborted(new TestAbortedException("after all")));

        // the aborted @AfterAll must not add a synthetic initializationError skip
        ArgumentCaptor<ReportEntry> skipped = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener).testAssumptionFailure(skipped.capture());
        assertThat(skipped.getValue().getName()).isEqualTo(MY_TEST_METHOD_NAME + "(String)");
        verify(listener, never()).testSkipped(any());
        verify(listener).testSetCompleted(any());
    }

    @Test
    public void abortedMethodContainersWithTheSameSignatureInOuterAndNestedClassAreCountedApart() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        TestDescriptor outerTemplate =
                newTemplateDescriptor(outer.getUniqueId().append("test-template", "p"), String.class);
        outer.addChild(outerTemplate);
        TestDescriptor nested = newNestedClassDescriptor(outer);
        TestDescriptor nestedTemplate =
                newTemplateDescriptor(nested.getUniqueId().append("test-template", "p"), String.class);
        nested.addChild(nestedTemplate);
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(outer));
        adapter.executionStarted(TestIdentifier.from(outerTemplate));
        adapter.executionFinished(TestIdentifier.from(outerTemplate), aborted(new TestAbortedException("no data")));
        adapter.executionStarted(TestIdentifier.from(nested));
        adapter.executionStarted(TestIdentifier.from(nestedTemplate));
        adapter.executionFinished(TestIdentifier.from(nestedTemplate), aborted(new TestAbortedException("no data")));
        adapter.executionFinished(TestIdentifier.from(nested), successful());
        adapter.executionFinished(TestIdentifier.from(outer), successful());

        ArgumentCaptor<ReportEntry> skipped = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener, times(2)).testAssumptionFailure(skipped.capture());
        assertThat(skipped.getAllValues())
                .extracting(ReportEntry::getName)
                .containsOnly(MY_TEST_METHOD_NAME + "(String)");
        // same class and name, so only the run id keeps them apart on the Maven side
        assertThat(skipped.getAllValues()).extracting(ReportEntry::getTestRunId).doesNotHaveDuplicates();
    }

    @Test
    public void skippedClassCountsMethodContainersWithTheSameSignatureInNestedClassesApart() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        outer.addChild(newTemplateDescriptor(outer.getUniqueId().append("test-template", "p"), String.class));
        TestDescriptor nested = newNestedClassDescriptor(outer);
        nested.addChild(newTemplateDescriptor(nested.getUniqueId().append("test-template", "p"), String.class));
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionSkipped(TestIdentifier.from(outer), "disabled");

        ArgumentCaptor<ReportEntry> skipped = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener, times(2)).testSkipped(skipped.capture());
        assertThat(skipped.getAllValues())
                .extracting(ReportEntry::getName)
                .containsOnly(MY_TEST_METHOD_NAME + "(String)");
        assertThat(skipped.getAllValues()).extracting(ReportEntry::getTestRunId).doesNotHaveDuplicates();
    }

    @Test
    public void rerunOfAClassReportsItsSkippedMethodContainerUnderTheSameRunId() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        TestDescriptor template = newTemplateDescriptor(outer.getUniqueId().append("test-template", "p"), String.class);
        outer.addChild(template);
        TestPlan plan = TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY);

        adapter.testPlanExecutionStarted(plan);
        adapter.executionStarted(TestIdentifier.from(outer));
        adapter.executionSkipped(TestIdentifier.from(template), "disabled");
        // like an @AfterAll that fails, so the whole class is rerun
        adapter.executionFinished(TestIdentifier.from(outer), failed(new RuntimeException("AfterAll failed")));

        adapter.setRunMode(RERUN_TEST_AFTER_FAILURE);
        adapter.setRerunTestIds(singleton(outer.getUniqueId()));
        adapter.reset();
        adapter.testPlanExecutionStarted(plan);
        adapter.executionStarted(TestIdentifier.from(outer));
        adapter.executionSkipped(TestIdentifier.from(template), "disabled");
        adapter.executionFinished(TestIdentifier.from(outer), successful());

        ArgumentCaptor<ReportEntry> skipped = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener, times(2)).testSkipped(skipped.capture());
        assertThat(skipped.getAllValues().get(1).getTestRunId())
                .isEqualTo(skipped.getAllValues().get(0).getTestRunId());
    }

    @Test
    public void skippedClassCountsANestedParameterizedClassAsOneTest() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        // JUnit drops the children of a @ParameterizedClass from the plan, they are only known once it runs
        outer.addChild(
                newClassContainer(outer.getUniqueId().append("class-template", "Inner"), MyNestedTestClass.class));
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionSkipped(TestIdentifier.from(outer), "disabled");

        ArgumentCaptor<ReportEntry> skipped = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener).testSkipped(skipped.capture());
        assertThat(skipped.getValue().getSourceName()).isEqualTo(MyTestClass.class.getName());
        assertThat(skipped.getValue().getName()).isEqualTo(MyNestedTestClass.class.getSimpleName());
    }

    @Test
    public void skippedParameterizedClassCountsAsOneTest() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        // a @Disabled @Nested @ParameterizedClass: JUnit drops its children from the plan
        outer.addChild(
                newClassContainer(outer.getUniqueId().append("class-template", "Inner"), MyNestedTestClass.class));
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(outer));
        adapter.executionSkipped(
                TestIdentifier.from(outer.getChildren().iterator().next()), "disabled");
        // like an @AfterAll that hits an assumption
        adapter.executionFinished(TestIdentifier.from(outer), aborted(new TestAbortedException("no cleanup")));

        ArgumentCaptor<ReportEntry> skipped = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener).testSkipped(skipped.capture());
        assertThat(skipped.getValue().getName()).isEqualTo(MyNestedTestClass.class.getSimpleName());
        verify(listener, never()).testAssumptionFailure(any());
    }

    @Test
    public void skippedParameterizedClassInEachOuterInvocationIsCountedApart() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newParameterizedClassTemplateDescriptor(engine.getUniqueId());
        engine.addChild(outer);
        List<TestDescriptor> skippedInners = new ArrayList<>();
        for (int i = 1; i <= 2; i++) {
            TestDescriptor invocation = newParameterizedClassInvocationDescriptor(outer.getUniqueId(), i);
            outer.addChild(invocation);
            TestDescriptor inner = newClassContainer(
                    invocation.getUniqueId().append("class-template", "Inner"), MyNestedTestClass.class);
            invocation.addChild(inner);
            skippedInners.add(inner);
        }
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(outer));
        for (TestDescriptor inner : skippedInners) {
            TestIdentifier invocation = TestIdentifier.from(inner.getParent().get());
            adapter.executionStarted(invocation);
            adapter.executionSkipped(TestIdentifier.from(inner), "disabled");
            adapter.executionFinished(invocation, successful());
        }
        adapter.executionFinished(TestIdentifier.from(outer), successful());

        // same class and same name in both invocations, so only the run id tells them apart
        ArgumentCaptor<ReportEntry> skipped = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener, times(2)).testSkipped(skipped.capture());
        assertThat(skipped.getAllValues().get(1).getTestRunId())
                .isNotEqualTo(skipped.getAllValues().get(0).getTestRunId());
    }

    @Test
    public void rerunOfOneInvocationDoesNotCountItsAbortedContainer() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        TestDescriptor template = newTemplateDescriptor(outer.getUniqueId().append("test-template", "p"), String.class);
        outer.addChild(template);
        TestDescriptor invocation = newMethodDescriptor(
                template.getUniqueId().append("test-template-invocation", "#1"), MY_TEST_METHOD_NAME);
        template.addChild(invocation);
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));
        adapter.executionStarted(TestIdentifier.from(outer));
        adapter.executionStarted(TestIdentifier.from(template));
        adapter.executionStarted(TestIdentifier.from(invocation));
        adapter.executionFinished(TestIdentifier.from(invocation), failed(new RuntimeException("#1 failed")));
        adapter.executionFinished(TestIdentifier.from(template), successful());
        adapter.executionFinished(TestIdentifier.from(outer), successful());

        // only #1 is rerun, and this time the arguments source hits an assumption before giving any invocation
        EngineDescriptor rerunEngine = newEngineDescriptor();
        TestDescriptor rerunOuter = newOuterClassDescriptor(rerunEngine);
        TestDescriptor rerunTemplate = newTemplateDescriptor(template.getUniqueId(), String.class);
        rerunOuter.addChild(rerunTemplate);
        adapter.setRunMode(RERUN_TEST_AFTER_FAILURE);
        adapter.setRerunTestIds(singleton(invocation.getUniqueId()));
        adapter.reset();
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(rerunEngine), CONFIG_PARAMS, OUTPUT_DIRECTORY));
        adapter.executionStarted(TestIdentifier.from(rerunOuter));
        adapter.executionStarted(TestIdentifier.from(rerunTemplate));
        adapter.executionFinished(TestIdentifier.from(rerunTemplate), aborted(new TestAbortedException("down")));
        adapter.executionFinished(TestIdentifier.from(rerunOuter), successful());

        // the first run didn't count the container, so the rerun doesn't either
        verify(listener, never()).testAssumptionFailure(any());
    }

    @Test
    public void rerunOfAClassCountsItsAbortedMethodContainer() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        TestDescriptor template = newTemplateDescriptor(outer.getUniqueId().append("test-template", "p"), String.class);
        outer.addChild(template);
        TestPlan plan = TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY);

        adapter.testPlanExecutionStarted(plan);
        adapter.executionStarted(TestIdentifier.from(outer));
        // like a failing @BeforeAll: nothing in the class ran
        adapter.executionFinished(TestIdentifier.from(outer), failed(new RuntimeException("BeforeAll failed")));

        adapter.setRunMode(RERUN_TEST_AFTER_FAILURE);
        adapter.setRerunTestIds(singleton(outer.getUniqueId()));
        adapter.reset();
        adapter.testPlanExecutionStarted(plan);
        adapter.executionStarted(TestIdentifier.from(outer));
        adapter.executionStarted(TestIdentifier.from(template));
        adapter.executionFinished(TestIdentifier.from(template), aborted(new TestAbortedException("no data")));
        adapter.executionFinished(TestIdentifier.from(outer), successful());

        verify(listener).testAssumptionFailure(any());
    }

    @Test
    public void abortedFactoryIsNotCountedAgainAfterItsAbortedDynamicContainer() throws Exception {
        runFactoryAbortedAfterItsDynamicContainer(aborted(new TestAbortedException("A")));

        verify(listener).testAssumptionFailure(any());
    }

    @Test
    public void abortedFactoryIsNotCountedAfterItsFailedDynamicContainer() throws Exception {
        runFactoryAbortedAfterItsDynamicContainer(failed(new IllegalStateException("A")));

        verify(listener).testError(any());
        verify(listener, never()).testAssumptionFailure(any());
    }

    private void runFactoryAbortedAfterItsDynamicContainer(TestExecutionResult containerResult) throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        TestDescriptor factory = newTemplateDescriptor(outer.getUniqueId().append("test-factory", "p"), String.class);
        outer.addChild(factory);
        // a dynamic container without a URI gets the MethodSource of its factory
        TestDescriptor container =
                new AbstractTestDescriptor(
                        factory.getUniqueId().append("dynamic-container", "#1"),
                        "A",
                        MethodSource.from(MyTestClass.class.getDeclaredMethod(MY_TEST_METHOD_NAME, String.class))) {
                    @Override
                    public Type getType() {
                        return CONTAINER;
                    }
                };
        factory.addChild(container);
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(outer));
        adapter.executionStarted(TestIdentifier.from(factory));
        adapter.executionStarted(TestIdentifier.from(container));
        adapter.executionFinished(TestIdentifier.from(container), containerResult);
        adapter.executionFinished(TestIdentifier.from(factory), aborted(new TestAbortedException("factory")));
        adapter.executionFinished(TestIdentifier.from(outer), successful());
    }

    @Test
    public void skippedTestIsNotCountedAgainWhenItsClassIsAborted() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        TestDescriptor test = newMethodDescriptor(outer.getUniqueId().append("method", "a"), MY_TEST_METHOD_NAME);
        outer.addChild(test);
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(outer));
        adapter.executionSkipped(TestIdentifier.from(test), "disabled");
        // like an @AfterAll that hits an assumption
        adapter.executionFinished(TestIdentifier.from(outer), aborted(new TestAbortedException("no cleanup")));

        verify(listener).testSkipped(any());
        verify(listener, never()).testAssumptionFailure(any());
    }

    @Test
    public void failedMethodContainerIsNotCountedAgainWhenItsClassIsAborted() throws Exception {
        EngineDescriptor engine = newEngineDescriptor();
        TestDescriptor outer = newOuterClassDescriptor(engine);
        TestDescriptor template = newTemplateDescriptor(outer.getUniqueId().append("test-template", "p"), String.class);
        outer.addChild(template);
        adapter.testPlanExecutionStarted(TestPlan.from(false, singleton(engine), CONFIG_PARAMS, OUTPUT_DIRECTORY));

        adapter.executionStarted(TestIdentifier.from(engine));
        adapter.executionStarted(TestIdentifier.from(outer));
        adapter.executionStarted(TestIdentifier.from(template));
        adapter.executionFinished(TestIdentifier.from(template), failed(new IllegalStateException("no arguments")));
        adapter.executionFinished(TestIdentifier.from(outer), aborted(new TestAbortedException("no cleanup")));

        verify(listener).testError(any());
        verify(listener, never()).testAssumptionFailure(any());
    }

    @Test
    public void notifiedWithParentDisplayNameWhenTestClassUnknown() {
        // Set up a test plan
        TestPlan plan = TestPlan.from(
                false, singletonList(new EngineDescriptor(newId(), "Luke's Plan")), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(plan);

        // Use the test plan to set up child with parent.
        final String parentDisplay = "I am your father";
        TestIdentifier child = newSourcelessChildIdentifierWithParent(plan, parentDisplay, null);
        adapter.executionStarted(child);

        // Check that the adapter has informed Surefire that the test has been invoked,
        // with the parent name as source (since the test case itself had no source).
        ArgumentCaptor<ReportEntry> entryCaptor = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener).testStarting(entryCaptor.capture());
        assertEquals(parentDisplay, entryCaptor.getValue().getSourceName());
        assertEquals("I am your father", entryCaptor.getValue().getSourceText());
        assertNull(entryCaptor.getValue().getName());
        assertNull(entryCaptor.getValue().getNameText());
    }

    @Test
    public void stackTraceWriterPresentWhenParentHasSource() {
        TestPlan plan = TestPlan.from(
                false, singletonList(new EngineDescriptor(newId(), "Some Plan")), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(plan);

        TestIdentifier child =
                newSourcelessChildIdentifierWithParent(plan, "Parent", ClassSource.from(MyTestClass.class));
        adapter.executionFinished(child, failed(new RuntimeException()));
        ArgumentCaptor<ReportEntry> entryCaptor = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener).testError(entryCaptor.capture());
        assertNotNull(entryCaptor.getValue().getStackTraceWriter());
    }

    @Test
    public void stackTraceWriterDefaultsToTestClass() {
        TestPlan plan = TestPlan.from(
                false, singletonList(new EngineDescriptor(newId(), "Some Plan")), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(plan);

        TestIdentifier child = newSourcelessChildIdentifierWithParent(plan, "Parent", null);
        adapter.executionFinished(child, failed(new RuntimeException("message")));
        ArgumentCaptor<ReportEntry> entryCaptor = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener).testError(entryCaptor.capture());
        assertNotNull(entryCaptor.getValue().getStackTraceWriter());
        assertNotNull(entryCaptor.getValue().getStackTraceWriter().smartTrimmedStackTrace());
        assertNotNull(entryCaptor.getValue().getStackTraceWriter().writeTraceToString());
        assertNotNull(entryCaptor.getValue().getStackTraceWriter().writeTrimmedTraceToString());
    }

    @Test
    public void stackTraceWriterPresentEvenWithoutException() throws Exception {
        adapter.executionFinished(newMethodIdentifier(), failed(null));
        ArgumentCaptor<ReportEntry> entryCaptor = ArgumentCaptor.forClass(ReportEntry.class);
        verify(listener).testError(entryCaptor.capture());
        assertNotNull(entryCaptor.getValue().getStackTraceWriter());
    }

    @Test
    public void displayNamesIgnoredInReport() throws NoSuchMethodException {
        TestMethodTestDescriptorWithDisplayName descriptor = new TestMethodTestDescriptorWithDisplayName(
                newId(),
                MyTestClass.class,
                MyTestClass.class.getDeclaredMethod("myNamedTestMethod"),
                "some display name");

        TestIdentifier factoryIdentifier = TestIdentifier.from(descriptor);
        ArgumentCaptor<ReportEntry> entryCaptor = ArgumentCaptor.forClass(ReportEntry.class);

        adapter.executionSkipped(factoryIdentifier, "");
        verify(listener).testSkipped(entryCaptor.capture());

        ReportEntry value = entryCaptor.getValue();

        assertEquals(MyTestClass.class.getName(), value.getSourceName());
        assertEquals("some display name", value.getSourceText());
        assertEquals("myNamedTestMethod", value.getName());
        assertEquals("some display name", value.getNameText());
    }

    @Test
    public void notifiedWithActualTestClassNameWhenRunInsideSuite() throws Exception {
        // Build a Suite hierarchy: SuiteEngine -> SuiteClass -> JupiterEngine -> TestClass -> method
        // This simulates @Suite @SelectPackages("...") running tests from another class.
        EngineDescriptor suiteEngine =
                new EngineDescriptor(UniqueId.forEngine("junit-platform-suite"), "JUnit Platform Suite");

        TestDescriptor suiteClass = new ClassTestDescriptor(
                suiteEngine.getUniqueId().append("suite", MySuiteClass.class.getName()),
                MySuiteClass.class,
                new DefaultJupiterConfiguration(CONFIG_PARAMS, OUTPUT_DIRECTORY));
        suiteEngine.addChild(suiteClass);

        TestDescriptor jupiterEngine =
                new AbstractTestDescriptor(
                        suiteClass.getUniqueId().append("engine", "junit-jupiter"), "JUnit Jupiter") {
                    @Override
                    public Type getType() {
                        return Type.CONTAINER;
                    }
                };
        suiteClass.addChild(jupiterEngine);

        TestDescriptor testClass = new ClassTestDescriptor(
                jupiterEngine.getUniqueId().append("class", MyTestClass.class.getName()),
                MyTestClass.class,
                new DefaultJupiterConfiguration(CONFIG_PARAMS, OUTPUT_DIRECTORY));
        jupiterEngine.addChild(testClass);

        TestDescriptor method = new TestMethodTestDescriptor(
                testClass.getUniqueId().append("method", MY_TEST_METHOD_NAME),
                MyTestClass.class,
                MyTestClass.class.getDeclaredMethod(MY_TEST_METHOD_NAME),
                Collections::emptyList,
                new DefaultJupiterConfiguration(CONFIG_PARAMS, OUTPUT_DIRECTORY));
        testClass.addChild(method);

        TestPlan plan = TestPlan.from(false, singletonList(suiteEngine), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(plan);

        adapter.executionStarted(TestIdentifier.from(suiteEngine));
        adapter.executionStarted(TestIdentifier.from(suiteClass));
        adapter.executionStarted(TestIdentifier.from(jupiterEngine));
        adapter.executionStarted(TestIdentifier.from(testClass));
        adapter.executionStarted(TestIdentifier.from(method));

        ArgumentCaptor<ReportEntry> entryCaptor = ArgumentCaptor.forClass(ReportEntry.class);
        adapter.executionFinished(TestIdentifier.from(method), failed(new AssertionError("fail")));
        verify(listener).testFailed(entryCaptor.capture());

        ReportEntry entry = entryCaptor.getValue();
        // The source name must be the actual test class, not the Suite class
        assertEquals(MyTestClass.class.getName(), entry.getSourceName());
        assertEquals(MY_TEST_METHOD_NAME, entry.getName());
    }

    @Test
    public void notifiedWithSuiteClassNameWhenEngineHasNoTestClass() {
        // Build a Suite hierarchy whose nested engine exposes no test class right below it, as
        // Cucumber does: SuiteEngine -> SuiteClass -> CucumberEngine -> feature -> scenario.
        // The feature/scenario nodes carry no ClassSource, so the test must be attributed to the
        // enclosing Suite class instead of being dropped (see issue #3264 follow-up / Cucumber IT).
        // Parent walks must use TestPlan#getParent (Platform 1.0+), not getParentIdObject (1.8+),
        // otherwise pre-1.8 launchers report Tests run: 0 (issue #3428).
        EngineDescriptor suiteEngine =
                new EngineDescriptor(UniqueId.forEngine("junit-platform-suite"), "JUnit Platform Suite");

        TestDescriptor suiteClass = new ClassTestDescriptor(
                suiteEngine.getUniqueId().append("suite", MySuiteClass.class.getName()),
                MySuiteClass.class,
                new DefaultJupiterConfiguration(CONFIG_PARAMS, OUTPUT_DIRECTORY));
        suiteEngine.addChild(suiteClass);

        TestDescriptor cucumberEngine =
                new AbstractTestDescriptor(suiteClass.getUniqueId().append("engine", "cucumber"), "Cucumber") {
                    @Override
                    public Type getType() {
                        return Type.CONTAINER;
                    }
                };
        suiteClass.addChild(cucumberEngine);

        TestDescriptor feature =
                new AbstractTestDescriptor(cucumberEngine.getUniqueId().append("feature", "sum.feature"), "Sum test") {
                    @Override
                    public Type getType() {
                        return Type.CONTAINER;
                    }
                };
        cucumberEngine.addChild(feature);

        TestDescriptor scenario =
                new AbstractTestDescriptor(feature.getUniqueId().append("scenario", "1"), "Invalid test") {
                    @Override
                    public Type getType() {
                        return Type.TEST;
                    }
                };
        feature.addChild(scenario);

        TestPlan plan = TestPlan.from(false, singletonList(suiteEngine), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(plan);

        adapter.executionStarted(TestIdentifier.from(suiteEngine));
        adapter.executionStarted(TestIdentifier.from(suiteClass));
        adapter.executionStarted(TestIdentifier.from(cucumberEngine));
        adapter.executionStarted(TestIdentifier.from(feature));
        adapter.executionStarted(TestIdentifier.from(scenario));

        ArgumentCaptor<ReportEntry> entryCaptor = ArgumentCaptor.forClass(ReportEntry.class);
        adapter.executionFinished(TestIdentifier.from(scenario), failed(new AssertionError("fail")));
        verify(listener).testFailed(entryCaptor.capture());

        ReportEntry entry = entryCaptor.getValue();
        // No test class exists below the Cucumber engine, so the Suite class is the attribution.
        assertEquals(MySuiteClass.class.getName(), entry.getSourceName());
        assertEquals("Invalid test", entry.getName());
    }

    @Test
    public void notifiedWithRunnerClassWhenCucumberScenarioHasNoClassSource() {
        // Cucumber-via-JUnit hierarchy without Suite: Engine -> runner class -> feature -> scenario.
        // Scenario nodes have no ClassSource; class-level source must still resolve to the runner
        // class via TestPlan#getParent so stats buckets match testSetCompleted (issue #3428).
        EngineDescriptor cucumberEngine = new EngineDescriptor(UniqueId.forEngine("cucumber"), "Cucumber");

        TestDescriptor runnerClass = new ClassTestDescriptor(
                cucumberEngine.getUniqueId().append("class", MyTestClass.class.getName()),
                MyTestClass.class,
                new DefaultJupiterConfiguration(CONFIG_PARAMS, OUTPUT_DIRECTORY));
        cucumberEngine.addChild(runnerClass);

        TestDescriptor feature =
                new AbstractTestDescriptor(runnerClass.getUniqueId().append("feature", "dummy.feature"), "dummy") {
                    @Override
                    public Type getType() {
                        return Type.CONTAINER;
                    }
                };
        runnerClass.addChild(feature);

        TestDescriptor scenario =
                new AbstractTestDescriptor(feature.getUniqueId().append("scenario", "1"), "Run a dummy cucumber test") {
                    @Override
                    public Type getType() {
                        return Type.TEST;
                    }
                };
        feature.addChild(scenario);

        TestPlan plan = TestPlan.from(false, singletonList(cucumberEngine), CONFIG_PARAMS, OUTPUT_DIRECTORY);
        adapter.testPlanExecutionStarted(plan);

        adapter.executionStarted(TestIdentifier.from(cucumberEngine));
        adapter.executionStarted(TestIdentifier.from(runnerClass));
        adapter.executionStarted(TestIdentifier.from(feature));
        adapter.executionStarted(TestIdentifier.from(scenario));

        ArgumentCaptor<ReportEntry> entryCaptor = ArgumentCaptor.forClass(ReportEntry.class);
        adapter.executionFinished(TestIdentifier.from(scenario), successful());
        verify(listener).testSucceeded(entryCaptor.capture());

        ReportEntry entry = entryCaptor.getValue();
        assertEquals(MyTestClass.class.getName(), entry.getSourceName());
        assertEquals("Run a dummy cucumber test", entry.getName());
    }

    private void executeSuccessfully(TestDescriptor descriptor) {
        TestIdentifier identifier = TestIdentifier.from(descriptor);
        adapter.executionStarted(identifier);
        for (TestDescriptor child : descriptor.getChildren()) {
            executeSuccessfully(child);
        }
        adapter.executionFinished(identifier, successful());
    }

    private void assertOneTestSetFor(Class<?> testClass, int testCount) {
        InOrder inOrder = inOrder(listener);
        ArgumentCaptor<TestSetReportEntry> started = ArgumentCaptor.forClass(TestSetReportEntry.class);
        inOrder.verify(listener).testSetStarting(started.capture());
        ArgumentCaptor<ReportEntry> succeeded = ArgumentCaptor.forClass(ReportEntry.class);
        inOrder.verify(listener, times(testCount)).testSucceeded(succeeded.capture());
        ArgumentCaptor<TestSetReportEntry> completed = ArgumentCaptor.forClass(TestSetReportEntry.class);
        inOrder.verify(listener).testSetCompleted(completed.capture());
        verify(listener).testSetStarting(any());
        verify(listener).testSetCompleted(any());

        assertThat(started.getValue().getSourceName()).isEqualTo(testClass.getName());
        assertThat(completed.getValue().getSourceName()).isEqualTo(testClass.getName());
        assertThat(succeeded.getAllValues())
                .extracting(ReportEntry::getSourceName)
                .containsOnly(testClass.getName());
    }

    private static TestDescriptor newOuterClassDescriptor(EngineDescriptor engine) {
        TestDescriptor outer =
                newClassContainer(engine.getUniqueId().append("class", MyTestClass.class.getName()), MyTestClass.class);
        engine.addChild(outer);
        return outer;
    }

    private static TestDescriptor newNestedClassDescriptor(TestDescriptor outer) {
        TestDescriptor nested = newClassContainer(
                outer.getUniqueId().append("nested-class", MyNestedTestClass.class.getSimpleName()),
                MyNestedTestClass.class);
        outer.addChild(nested);
        return nested;
    }

    private static TestDescriptor newResourceTest(TestDescriptor parent, String resource) {
        TestDescriptor test =
                new AbstractTestDescriptor(
                        parent.getUniqueId().append("dynamic-test", resource),
                        resource,
                        ClasspathResourceSource.from(resource)) {
                    @Override
                    public Type getType() {
                        return Type.TEST;
                    }
                };
        parent.addChild(test);
        return test;
    }

    private static TestDescriptor newClassContainer(UniqueId uniqueId, Class<?> testClass) {
        return new AbstractTestDescriptor(uniqueId, testClass.getSimpleName(), ClassSource.from(testClass)) {
            @Override
            public Type getType() {
                return CONTAINER;
            }
        };
    }

    private static TestDescriptor newContainer(UniqueId uniqueId, String displayName) {
        return new AbstractTestDescriptor(uniqueId, displayName) {
            @Override
            public Type getType() {
                return CONTAINER;
            }
        };
    }

    private static TestDescriptor newParameterizedClassTemplateDescriptor(UniqueId engineId) {
        return new ClassTestDescriptor(
                engineId.append("class-template", MyTestClass.class.getName()),
                MyTestClass.class,
                new DefaultJupiterConfiguration(CONFIG_PARAMS, OUTPUT_DIRECTORY));
    }

    private static TestDescriptor newParameterizedClassInvocationDescriptor(UniqueId classTemplateId, int index) {
        return new AbstractTestDescriptor(
                classTemplateId.append("class-template-invocation", "#" + index),
                "Parameterization with index: [" + index + "]",
                ClassSource.from(MyTestClass.class)) {
            @Override
            public Type getType() {
                return CONTAINER;
            }

            @Override
            public String getLegacyReportingName() {
                return MyTestClass.class.getSimpleName() + "[" + index + "]";
            }
        };
    }

    private static TestDescriptor newUnparameterizedMethodDescriptor(UniqueId parentId) throws Exception {
        return newLegacyIndexedMethodDescriptor(parentId, "()");
    }

    private static TestDescriptor newLegacyIndexedMethodDescriptor(UniqueId parentId, String legacySuffix)
            throws Exception {
        return newLegacyIndexedMethodDescriptor(parentId, legacySuffix, 0);
    }

    private static TestDescriptor newLegacyIndexedMethodDescriptor(
            UniqueId parentId, String legacySuffix, int testTemplateInvocationIndex) throws Exception {
        Method method = MyTestClass.class.getDeclaredMethod(MY_TEST_METHOD_NAME);
        UniqueId methodId = parentId.append("method", method.getName() + "()");
        if (testTemplateInvocationIndex > 0) {
            methodId = methodId.append("test-template-invocation", "#" + testTemplateInvocationIndex);
        }
        return new AbstractTestDescriptor(
                methodId, method.getName() + "()", MethodSource.from(MyTestClass.class, method)) {
            @Override
            public Type getType() {
                return TEST;
            }

            @Override
            public String getLegacyReportingName() {
                return method.getName() + legacySuffix;
            }
        };
    }

    private static TestIdentifier newMethodIdentifier() throws Exception {
        return TestIdentifier.from(newMethodDescriptor());
    }

    private static TestDescriptor newMethodDescriptor(Class<?>... parameterTypes) throws Exception {
        return newMethodDescriptor(UniqueId.forEngine("method"), MY_TEST_METHOD_NAME, parameterTypes);
    }

    private static TestDescriptor newMethodDescriptor(UniqueId uniqueId, String methodName, Class<?>... parameterTypes)
            throws Exception {
        return new TestMethodTestDescriptor(
                uniqueId,
                MyTestClass.class,
                MyTestClass.class.getDeclaredMethod(methodName, parameterTypes),
                Collections::emptyList,
                new DefaultJupiterConfiguration(CONFIG_PARAMS, OUTPUT_DIRECTORY));
    }

    private static TestDescriptor newTemplateDescriptor(UniqueId uniqueId, Class<?>... parameterTypes)
            throws Exception {
        return new TestTemplateTestDescriptor(
                uniqueId,
                MyTestClass.class,
                MyTestClass.class.getDeclaredMethod(MY_TEST_METHOD_NAME, parameterTypes),
                Collections::emptyList,
                new DefaultJupiterConfiguration(CONFIG_PARAMS, OUTPUT_DIRECTORY));
    }

    private static TestIdentifier newClassIdentifier() {
        return TestIdentifier.from(newClassDescriptor());
    }

    private static TestDescriptor newClassDescriptor(String displayName) {
        JupiterConfiguration jupiterConfiguration = mock(JupiterConfiguration.class);
        DisplayNameGenerator displayNameGenerator = mock(DisplayNameGenerator.class);
        when(displayNameGenerator.generateDisplayNameForClass(MyTestClass.class))
                .thenReturn(displayName);
        when(jupiterConfiguration.getDefaultDisplayNameGenerator()).thenReturn(displayNameGenerator);
        return new ClassTestDescriptor(
                UniqueId.root("class", MyTestClass.class.getName()), MyTestClass.class, jupiterConfiguration) {};
    }

    private static TestDescriptor newClassDescriptor() {
        return new ClassTestDescriptor(
                UniqueId.root("class", MyTestClass.class.getName()),
                MyTestClass.class,
                new DefaultJupiterConfiguration(CONFIG_PARAMS, OUTPUT_DIRECTORY));
    }

    private static TestDescriptor newClassDescriptor(UniqueId parentId) {
        return new ClassTestDescriptor(
                parentId.append("class", MyTestClass.class.getName()),
                MyTestClass.class,
                new DefaultJupiterConfiguration(CONFIG_PARAMS, OUTPUT_DIRECTORY));
    }

    private static TestIdentifier newSourcelessChildIdentifierWithParent(
            TestPlan testPlan, String parentDisplay, TestSource parentTestSource) {
        // A parent test identifier with a name.
        TestDescriptor parent = mock(TestDescriptor.class);
        when(parent.getUniqueId()).thenReturn(newId());
        when(parent.getDisplayName()).thenReturn(parentDisplay);
        when(parent.getLegacyReportingName()).thenReturn(parentDisplay);
        when(parent.getSource()).thenReturn(Optional.ofNullable(parentTestSource));
        when(parent.getType()).thenReturn(CONTAINER);
        TestIdentifier parentId = TestIdentifier.from(parent);

        // The (child) test case that is to be executed as part of a test plan.
        TestDescriptor child = mock(TestDescriptor.class);
        when(child.getUniqueId()).thenReturn(newId());
        when(child.getType()).thenReturn(TEST);
        when(child.getLegacyReportingName()).thenReturn("child");

        // Ensure the child source is null yet that there is a parent -- the special case to be tested.
        when(child.getSource()).thenReturn(Optional.empty());
        when(child.getParent()).thenReturn(Optional.of(parent));
        TestIdentifier childId = TestIdentifier.from(child);

        testPlan.addInternal(childId);
        testPlan.addInternal(parentId);

        return childId;
    }

    private static TestIdentifier newContainerIdentifier() throws Exception {
        return TestIdentifier.from(new TestTemplateTestDescriptor(
                UniqueId.forEngine("method"),
                MyTestClass.class,
                MyTestClass.class.getDeclaredMethod(MY_TEST_METHOD_NAME),
                Collections::emptyList,
                new DefaultJupiterConfiguration(CONFIG_PARAMS, OUTPUT_DIRECTORY)));
    }

    private static TestIdentifier newEngineIdentifier() {
        TestDescriptor testDescriptor = newEngineDescriptor();
        return TestIdentifier.from(testDescriptor);
    }

    private static EngineDescriptor newEngineDescriptor() {
        return new EngineDescriptor(UniqueId.forEngine("engine"), "engine");
    }

    private static TestIdentifier identifiersAsParentOnTestPlan(
            TestPlan plan, TestDescriptor parent, TestDescriptor child) {
        child.setParent(parent);

        TestIdentifier parentIdentifier = TestIdentifier.from(parent);
        TestIdentifier childIdentifier = TestIdentifier.from(child);

        plan.addInternal(parentIdentifier);
        plan.addInternal(childIdentifier);

        return childIdentifier;
    }

    private static TestIdentifier identifiersAsParentOnTestPlan(TestPlan plan, TestDescriptor root) {
        TestIdentifier rootIdentifier = TestIdentifier.from(root);
        plan.addInternal(rootIdentifier);
        return rootIdentifier;
    }

    private static UniqueId newId() {
        return UniqueId.forEngine("engine");
    }

    private static final String MY_TEST_METHOD_NAME = "myTestMethod";
    private static final String MY_NAMED_TEST_METHOD_NAME = "myNamedTestMethod";

    private static class MyTestClass {
        @org.junit.jupiter.api.Test
        void myTestMethod() {}

        @org.junit.jupiter.api.Test
        void myTestMethod(String foo) {}

        @DisplayName("name")
        @org.junit.jupiter.api.Test
        void myNamedTestMethod() {}
    }

    private static class MySuiteClass {}

    private static class MyNestedTestClass {}

    static class TestMethodTestDescriptorWithDisplayName extends AbstractTestDescriptor {
        private TestMethodTestDescriptorWithDisplayName(
                UniqueId uniqueId, Class<?> testClass, Method testMethod, String displayName) {
            super(uniqueId, displayName, MethodSource.from(testClass, testMethod));
        }

        @Override
        public Type getType() {
            return Type.TEST;
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T getInternalState(Object target, String fieldName) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        return (T) field.get(target);
    }

    private List<String> indexedTestIds() throws Exception {
        Map<ClassMethod, Long> indexes =
                getInternalState(getInternalState(adapter, "classMethodIndexer"), "testIdMapping");
        return indexes.keySet().stream().map(ClassMethod::getMethod).collect(toList());
    }
}
