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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.experimental.categories.Category;
import org.junit.jupiter.api.Test;
import org.junit.platform.engine.TestDescriptor.Type;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.runner.Description;
import org.junit.runner.Result;
import org.junit.runner.notification.Failure;
import org.junit.runner.notification.RunListener;
import org.opentest4j.MultipleFailuresError;
import org.opentest4j.TestAbortedException;

import static java.util.Arrays.asList;
import static java.util.Collections.singleton;
import static java.util.Collections.singletonList;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.platform.engine.TestDescriptor.Type.CONTAINER;
import static org.junit.platform.engine.TestDescriptor.Type.TEST;
import static org.junit.platform.engine.TestExecutionResult.aborted;
import static org.junit.platform.engine.TestExecutionResult.failed;
import static org.junit.platform.engine.TestExecutionResult.successful;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class JUnit4ListenersAdapterTest {

    private static final String SAMPLE = Sample.class.getName();

    private final RecordingListener listener = new RecordingListener();

    private final JUnit4ListenersAdapter adapter = new JUnit4ListenersAdapter(singletonList(listener));

    @Test
    void callsTheListenerForEachTestLikeJUnit4() {
        TestIdentifier testClass = identifier("class", ClassSource.from(Sample.class), CONTAINER);
        TestIdentifier passes = method("passes");
        TestIdentifier fails = method("fails");
        TestIdentifier assumptionFails = method("assumptionFails");

        adapter.executionStarted(testClass);
        adapter.executionStarted(passes);
        adapter.executionFinished(passes, successful());
        adapter.executionStarted(fails);
        adapter.executionFinished(fails, failed(new AssertionError("boom")));
        adapter.executionStarted(assumptionFails);
        adapter.executionFinished(assumptionFails, aborted(new TestAbortedException("not now")));
        adapter.executionSkipped(method("ignored"), "ignored");
        adapter.executionFinished(testClass, successful());

        assertThat(listener.calls)
                .containsExactly(
                        "testStarted passes(" + SAMPLE + ")",
                        "testFinished passes(" + SAMPLE + ")",
                        "testStarted fails(" + SAMPLE + ")",
                        "testFailure fails(" + SAMPLE + ") boom",
                        "testFinished fails(" + SAMPLE + ")",
                        "testStarted assumptionFails(" + SAMPLE + ")",
                        "testAssumptionFailure assumptionFails(" + SAMPLE + ") not now",
                        "testFinished assumptionFails(" + SAMPLE + ")",
                        "testIgnored ignored(" + SAMPLE + ")");
    }

    @Test
    void givesTheTestMethodAnnotations() {
        adapter.executionStarted(method("passes"));

        assertThat(listener.lastStarted.getAnnotation(org.junit.Test.class)).isNotNull();
    }

    @Test
    void reportsAClassLevelFailureAgainstTheClass() {
        TestIdentifier testClass = identifier("class", ClassSource.from(Sample.class), CONTAINER);

        adapter.executionStarted(testClass);
        adapter.executionFinished(testClass, failed(new IllegalStateException("no setup")));

        assertThat(listener.calls).containsExactly("testFailure " + SAMPLE + " no setup");
    }

    @Test
    void givesAClassLevelEventTheClassAnnotations() {
        // a class failing in @BeforeClass or ignored: JUnit 4 gives listeners its annotations, @Category for one
        TestIdentifier testClass = identifier("class", ClassSource.from(Sample.class), CONTAINER);

        adapter.executionFinished(testClass, failed(new IllegalStateException("no setup")));
        adapter.executionSkipped(testClass, "ignored");

        Category category = Sample.class.getAnnotation(Category.class);
        assertThat(listener.descriptions)
                .extracting(description -> description.getAnnotation(Category.class))
                .containsExactly(category, category);
    }

    @Test
    void namesATestWithAClassSourceAfterItsClass() {
        // Vintage gives a Parameterized test a ClassSource
        TestIdentifier parameterized = identifier("[0]", ClassSource.from(Sample.class), TEST);

        adapter.executionStarted(parameterized);
        adapter.executionFinished(parameterized, successful());

        assertThat(listener.calls)
                .containsExactly("testStarted [0](" + SAMPLE + ")", "testFinished [0](" + SAMPLE + ")");
    }

    @Test
    void reportsEachFailureVintagePutsInOneError() {
        // a test failing in its body and in @After: Vintage wraps both failures, JUnit 4 reports each
        TestIdentifier fails = method("fails");

        adapter.executionStarted(fails);
        adapter.executionFinished(fails, failed(vintageWrapper()));

        assertThat(listener.calls)
                .containsExactly(
                        "testStarted fails(" + SAMPLE + ")",
                        "testFailure fails(" + SAMPLE + ") body failed",
                        "testFailure fails(" + SAMPLE + ") after failed",
                        "testFinished fails(" + SAMPLE + ")");
    }

    @Test
    void reportsEachFailureVintagePutsInOneErrorWithPruningOff() {
        // with junit.platform.stacktrace.pruning.enabled=false the wrapper keeps its stack, which starts in Vintage
        TestIdentifier fails = method("fails");
        StackTraceElement inVintage = new StackTraceElement(
                "org.junit.vintage.engine.execution.TestRun", "getStoredResultOrSuccessful", "TestRun.java", 200);

        adapter.executionFinished(fails, failed(vintageWrapper(inVintage)));

        assertThat(listener.calls)
                .containsExactly(
                        "testFailure fails(" + SAMPLE + ") body failed",
                        "testFailure fails(" + SAMPLE + ") after failed",
                        "testFinished fails(" + SAMPLE + ")");
    }

    @Test
    void reportsEachFailureVintagePutsInOneErrorUnderACustomRunner() {
        // pruning keeps the frames of a runner like Mockito's, and of the pool Vintage runs classes on in parallel
        TestIdentifier fails = method("fails");
        StackTraceElement inMockito = new StackTraceElement(
                "org.mockito.internal.runners.DefaultInternalRunner$1", "run", "DefaultInternalRunner.java", 90);
        StackTraceElement inPool = new StackTraceElement(
                "java.util.concurrent.CompletableFuture$AsyncRun", "run", "CompletableFuture.java", 1800);

        adapter.executionFinished(fails, failed(vintageWrapper(inMockito, inPool)));

        assertThat(listener.calls)
                .containsExactly(
                        "testFailure fails(" + SAMPLE + ") body failed",
                        "testFailure fails(" + SAMPLE + ") after failed",
                        "testFinished fails(" + SAMPLE + ")");
    }

    @Test
    void reportsEachFailureVintagePutsInOneErrorForATestRunThroughASuite() {
        UniqueId id = UniqueId.forEngine("junit-platform-suite")
                .append("suite", "AllTests")
                .append("engine", "junit-vintage")
                .append("test", "fails");
        TestIdentifier fails =
                TestIdentifier.from(new AbstractTestDescriptor(id, "fails", MethodSource.from(SAMPLE, "fails")) {
                    @Override
                    public Type getType() {
                        return TEST;
                    }
                });

        adapter.executionFinished(fails, failed(vintageWrapper()));

        assertThat(listener.calls)
                .containsExactly(
                        "testFailure fails(" + SAMPLE + ") body failed",
                        "testFailure fails(" + SAMPLE + ") after failed",
                        "testFinished fails(" + SAMPLE + ")");
    }

    @Test
    void throwsAnErrorOfAListenerAsItIs() {
        // so the platform still sees an OutOfMemoryError, and stops
        RunListener outOfMemory = new RunListener() {
            @Override
            public void testStarted(Description description) {
                throw new OutOfMemoryError("listener");
            }
        };
        JUnit4ListenersAdapter outOfMemoryAdapter = new JUnit4ListenersAdapter(singletonList(outOfMemory));

        OutOfMemoryError thrown =
                assertThrows(OutOfMemoryError.class, () -> outOfMemoryAdapter.executionStarted(method("passes")));
        assertEquals("listener", thrown.getMessage());
    }

    @Test
    void keepsAMultipleFailuresErrorThrownByAJUnit4TestAsOneFailure() {
        // a JUnit 4 test can build and throw its own, Vintage passes it on as it is
        MultipleFailuresError own =
                new MultipleFailuresError("own heading", asList(new AssertionError("a"), new AssertionError("b")));
        // thrown in the test, so the test class is on its stack
        own.setStackTrace(new StackTraceElement[] {new StackTraceElement(SAMPLE, "fails", "Sample.java", 10)});
        TestIdentifier fails = method("fails");

        adapter.executionFinished(fails, failed(own));

        assertThat(listener.calls)
                .containsExactly(
                        "testFailure fails(" + SAMPLE + ") " + own.getMessage(), "testFinished fails(" + SAMPLE + ")");
    }

    @Test
    void keepsAMultipleFailuresErrorOfAnInheritedTestAsOneFailure() {
        // Vintage names the concrete class, but an inherited test method runs in the class declaring it
        String subclass = InheritingSample.class.getName();
        MultipleFailuresError own =
                new MultipleFailuresError("own heading", asList(new AssertionError("a"), new AssertionError("b")));
        own.setStackTrace(new StackTraceElement[] {new StackTraceElement(SAMPLE, "passes", "Sample.java", 10)});
        TestIdentifier inherited = identifier("passes", MethodSource.from(subclass, "passes"), TEST);

        adapter.executionFinished(inherited, failed(own));

        assertThat(listener.calls)
                .containsExactly(
                        "testFailure passes(" + subclass + ") " + own.getMessage(),
                        "testFinished passes(" + subclass + ")");
    }

    @Test
    void keepsAMultipleFailuresErrorOfAnInheritedFixtureAsOneFailure() {
        // the test is declared in the subclass, but an inherited @After calls assertAll in the superclass
        String subclass = ChildSample.class.getName();
        MultipleFailuresError own =
                new MultipleFailuresError("own heading", asList(new AssertionError("a"), new AssertionError("b")));
        own.setStackTrace(new StackTraceElement[] {new StackTraceElement(SAMPLE, "after", "Sample.java", 20)});
        TestIdentifier test = identifier("own", MethodSource.from(subclass, "own"), TEST);

        adapter.executionFinished(test, failed(own));

        assertThat(listener.calls)
                .containsExactly(
                        "testFailure own(" + subclass + ") " + own.getMessage(), "testFinished own(" + subclass + ")");
    }

    @Test
    void keepsOtherMultipleFailuresAsOneFailure() {
        // Jupiter's assertAll, or a subclass such as AssertJ soft assertions, is one failure
        TestIdentifier jupiter = identifier("junit-jupiter", "fails", MethodSource.from(SAMPLE, "fails"), TEST);
        MultipleFailuresError assertAll =
                new MultipleFailuresError("all", asList(new AssertionError("a"), new AssertionError("b")));
        MultipleFailuresError softly =
                new MultipleFailuresError("softly", asList(new AssertionError("a"), new AssertionError("b"))) {};

        adapter.executionFinished(jupiter, failed(assertAll));
        adapter.executionFinished(method("fails"), failed(softly));

        assertThat(listener.calls)
                .filteredOn(call -> call.startsWith("testFailure"))
                .hasSize(2);
    }

    @Test
    void keepsAnAssertAllInAJUnit4TestAsOneFailure() {
        // a JUnit 4 test can call Jupiter's assertAll, Vintage passes its error on as it is
        MultipleFailuresError person = assertThrows(
                MultipleFailuresError.class,
                () -> assertAll("person", () -> assertEquals(1, 2, "first"), () -> assertEquals(3, 4, "second")));
        // assertAll runs here, so this class plays the JUnit 4 test
        String testClass = JUnit4ListenersAdapterTest.class.getName();
        TestIdentifier fails = identifier("fails", MethodSource.from(testClass, "fails"), TEST);

        adapter.executionFinished(fails, failed(person));

        assertThat(listener.calls)
                .containsExactly(
                        "testFailure fails(" + testClass + ") " + person.getMessage(),
                        "testFinished fails(" + testClass + ")");
    }

    @Test
    void givesAFailureWithoutCauseAnException() {
        // listeners call Failure.getMessage(), which needs an exception
        TestIdentifier fails = method("fails");
        TestIdentifier assumptionFails = method("assumptionFails");

        adapter.executionFinished(fails, failed(null));
        adapter.executionFinished(assumptionFails, aborted(null));

        assertThat(listener.calls)
                .containsExactly(
                        "testFailure fails(" + SAMPLE + ") Test failed with no cause",
                        "testFinished fails(" + SAMPLE + ")",
                        "testAssumptionFailure assumptionFails(" + SAMPLE + ") Test aborted with no cause",
                        "testFinished assumptionFails(" + SAMPLE + ")");
    }

    @Test
    void callsAListenerOneThreadAtATime() throws Exception {
        ConcurrencyListener listener = new ConcurrencyListener();

        startTestsAtOnce(new JUnit4ListenersAdapter(singletonList(listener)));

        assertThat(listener.maxInFlight).hasValue(1);
    }

    @Test
    void callsAThreadSafeListenerConcurrently() throws Exception {
        ThreadSafeListener listener = new ThreadSafeListener();

        startTestsAtOnce(new JUnit4ListenersAdapter(singletonList(listener)));

        assertThat(listener.maxInFlight).hasValue(4);
    }

    @Test
    void reportsAThrowingListenerToTheOthersAndCarriesOn() {
        JUnit4ListenersAdapter adapter =
                new JUnit4ListenersAdapter(asList(throwingOnStart("listener broke"), listener));
        TestIdentifier passes = method("passes");

        // still thrown, so the platform logs it: a listener told about it may not look at failures
        RuntimeException thrown = assertThrows(RuntimeException.class, () -> adapter.executionStarted(passes));
        adapter.executionFinished(passes, successful());

        assertThat(thrown.getCause()).hasMessage("listener broke");
        assertThat(listener.calls)
                .containsExactly(
                        "testStarted passes(" + SAMPLE + ")",
                        "testFailure Test mechanism listener broke",
                        "testFinished passes(" + SAMPLE + ")");
    }

    @Test
    void throwsWhenNoListenerIsLeftToTell() {
        // the platform logs what a TestExecutionListener throws, so the error isn't lost
        JUnit4ListenersAdapter adapter = new JUnit4ListenersAdapter(singletonList(throwingOnStart("listener broke")));

        RuntimeException thrown =
                assertThrows(RuntimeException.class, () -> adapter.executionStarted(method("passes")));

        assertThat(thrown.getCause()).isInstanceOf(IllegalStateException.class).hasMessage("listener broke");
    }

    @Test
    void keepsTheOtherListenerErrorsAsSuppressed() {
        JUnit4ListenersAdapter adapter =
                new JUnit4ListenersAdapter(asList(throwingOnStart("first broke"), throwingOnStart("second broke")));

        RuntimeException thrown =
                assertThrows(RuntimeException.class, () -> adapter.executionStarted(method("passes")));

        assertThat(thrown.getCause()).hasMessage("first broke");
        assertThat(thrown.getSuppressed()).extracting(Throwable::getMessage).containsExactly("second broke");
    }

    @Test
    void finishesTheTestEvenWhenTheOnlyListenerThrowsOnItsFailure() {
        // JUnit 4 always sends testFinished
        RecordingListener listener = new RecordingListener() {
            @Override
            public void testFailure(Failure failure) {
                super.testFailure(failure);
                throw new IllegalStateException("listener broke");
            }
        };
        JUnit4ListenersAdapter adapter = new JUnit4ListenersAdapter(singletonList(listener));
        TestIdentifier fails = method("fails");

        RuntimeException thrown = assertThrows(
                RuntimeException.class, () -> adapter.executionFinished(fails, failed(new AssertionError("boom"))));

        assertThat(thrown.getCause()).hasMessage("listener broke");
        assertThat(listener.calls)
                .containsExactly("testFailure fails(" + SAMPLE + ") boom", "testFinished fails(" + SAMPLE + ")");
    }

    @Test
    void startsTheSuiteEvenWhenTheOnlyListenerThrowsOnRunStarted() {
        RecordingListener listener = new RecordingListener() {
            @Override
            public void testRunStarted(Description description) {
                super.testRunStarted(description);
                throw new IllegalStateException("listener broke");
            }
        };
        JUnit4ListenersAdapter adapter = new JUnit4ListenersAdapter(singletonList(listener));

        RuntimeException thrown =
                assertThrows(RuntimeException.class, () -> adapter.testPlanExecutionStarted(planOfSample()));

        assertThat(thrown.getCause()).hasMessage("listener broke");
        assertThat(listener.calls).containsExactly("testRunStarted " + SAMPLE, "testSuiteStarted " + SAMPLE);
    }

    @Test
    void finishesTheRunEvenWhenTheOnlyListenerThrowsOnSuiteFinished() {
        RecordingListener listener = new RecordingListener() {
            @Override
            public void testSuiteFinished(Description description) {
                super.testSuiteFinished(description);
                throw new IllegalStateException("listener broke");
            }
        };
        JUnit4ListenersAdapter adapter = new JUnit4ListenersAdapter(singletonList(listener));

        RuntimeException thrown =
                assertThrows(RuntimeException.class, () -> adapter.testPlanExecutionFinished(planOfSample()));

        assertThat(thrown.getCause()).hasMessage("listener broke");
        assertThat(listener.calls).containsExactly("testSuiteFinished " + SAMPLE, "testRunFinished");
    }

    @Test
    void keepsTheFirstErrorWhenTheListenerToldAboutItThrowsToo() {
        // the second listener is told about the first one's error, and throws as well
        RunListener throwingOnFailure = new RunListener() {
            @Override
            public void testFailure(Failure failure) {
                throw new IllegalStateException("second broke");
            }
        };
        JUnit4ListenersAdapter adapter =
                new JUnit4ListenersAdapter(asList(throwingOnStart("first broke"), throwingOnFailure));

        RuntimeException thrown =
                assertThrows(RuntimeException.class, () -> adapter.executionStarted(method("passes")));

        assertThat(thrown.getCause()).hasMessage("first broke");
        assertThat(thrown.getSuppressed()).hasSize(1);
        assertThat(thrown.getSuppressed()[0].getCause()).hasMessage("second broke");
    }

    private static RunListener throwingOnStart(String message) {
        return new RunListener() {
            @Override
            public void testStarted(Description description) {
                throw new IllegalStateException(message);
            }
        };
    }

    // what Vintage throws for a test with two failures, its stack is empty once the platform has pruned it
    private static MultipleFailuresError vintageWrapper(StackTraceElement... stack) {
        MultipleFailuresError both = new MultipleFailuresError(
                "", asList(new AssertionError("body failed"), new IllegalStateException("after failed")));
        both.setStackTrace(stack);
        return both;
    }

    private static void startTestsAtOnce(JUnit4ListenersAdapter adapter) throws Exception {
        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<?>> calls = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                TestIdentifier test = method("test" + i);
                calls.add(pool.submit(() -> {
                    go.await();
                    adapter.executionStarted(test);
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> call : calls) {
                call.get(10, SECONDS);
            }
        } finally {
            pool.shutdown();
        }
    }

    // a plan whose first class is Sample, the adapter names the run after it
    private static TestPlan planOfSample() {
        TestIdentifier engine = identifier("engine", null, CONTAINER);
        TestIdentifier testClass = identifier("class", ClassSource.from(Sample.class), CONTAINER);
        TestPlan plan = mock(TestPlan.class);
        when(plan.getRoots()).thenReturn(singleton(engine));
        when(plan.getChildren(engine)).thenReturn(singleton(testClass));
        return plan;
    }

    private static TestIdentifier method(String name) {
        return identifier(name, MethodSource.from(SAMPLE, name), TEST);
    }

    private static TestIdentifier identifier(String name, TestSource source, Type type) {
        return identifier("junit-vintage", name, source, type);
    }

    private static TestIdentifier identifier(String engine, String name, TestSource source, Type type) {
        UniqueId id = UniqueId.forEngine(engine).append(type.name(), name);
        return TestIdentifier.from(new AbstractTestDescriptor(id, name, source) {
            @Override
            public Type getType() {
                return type;
            }
        });
    }

    interface Slow {}

    @Category(Slow.class)
    static class Sample {
        @org.junit.Test
        public void passes() {}
    }

    static class InheritingSample extends Sample {}

    static class ChildSample extends Sample {
        @org.junit.Test
        public void own() {}
    }

    static class RecordingListener extends RunListener {
        final List<String> calls = new ArrayList<>();

        Description lastStarted;

        // the descriptions of failures and ignored tests
        final List<Description> descriptions = new ArrayList<>();

        @Override
        public void testStarted(Description description) {
            lastStarted = description;
            calls.add("testStarted " + description);
        }

        @Override
        public void testFinished(Description description) {
            calls.add("testFinished " + description);
        }

        @Override
        public void testFailure(Failure failure) {
            descriptions.add(failure.getDescription());
            calls.add("testFailure " + failure.getDescription() + " " + failure.getMessage());
        }

        @Override
        public void testAssumptionFailure(Failure failure) {
            calls.add("testAssumptionFailure " + failure.getDescription() + " " + failure.getMessage());
        }

        @Override
        public void testIgnored(Description description) {
            descriptions.add(description);
            calls.add("testIgnored " + description);
        }

        @Override
        public void testRunStarted(Description description) {
            calls.add("testRunStarted " + description);
        }

        @Override
        public void testSuiteStarted(Description description) {
            calls.add("testSuiteStarted " + description);
        }

        @Override
        public void testSuiteFinished(Description description) {
            calls.add("testSuiteFinished " + description);
        }

        @Override
        public void testRunFinished(Result result) {
            calls.add("testRunFinished");
        }
    }

    static class ConcurrencyListener extends RunListener {
        final AtomicInteger inFlight = new AtomicInteger();

        final AtomicInteger maxInFlight = new AtomicInteger();

        @Override
        public void testStarted(Description description) throws InterruptedException {
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            Thread.sleep(50);
            inFlight.decrementAndGet();
        }
    }

    @RunListener.ThreadSafe
    static class ThreadSafeListener extends RunListener {
        // the four calls only get past when they are all inside at the same time
        private final CyclicBarrier allInside = new CyclicBarrier(4);

        final AtomicInteger inFlight = new AtomicInteger();

        final AtomicInteger maxInFlight = new AtomicInteger();

        @Override
        public void testStarted(Description description) throws Exception {
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            allInside.await(10, SECONDS);
            inFlight.decrementAndGet();
        }
    }
}
