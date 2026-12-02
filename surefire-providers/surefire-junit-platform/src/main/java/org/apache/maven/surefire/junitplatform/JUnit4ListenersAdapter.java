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
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.maven.surefire.api.util.SurefireReflectionException;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.TestExecutionResult.Status;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.opentest4j.MultipleFailuresError;
import org.opentest4j.TestAbortedException;

import static java.util.Arrays.asList;
import static java.util.Collections.singletonList;
import static org.apache.maven.surefire.api.util.ReflectionUtils.getConstructor;
import static org.apache.maven.surefire.api.util.ReflectionUtils.getMethod;
import static org.apache.maven.surefire.api.util.ReflectionUtils.invokeMethodWithArray;
import static org.apache.maven.surefire.api.util.ReflectionUtils.invokeMethodWithArray2;
import static org.apache.maven.surefire.api.util.ReflectionUtils.loadClass;
import static org.apache.maven.surefire.api.util.ReflectionUtils.newInstance;
import static org.apache.maven.surefire.api.util.ReflectionUtils.tryGetMethod;
import static org.apache.maven.surefire.api.util.ReflectionUtils.tryLoadClass;
import static org.junit.platform.engine.TestExecutionResult.Status.ABORTED;
import static org.junit.platform.engine.TestExecutionResult.Status.FAILED;
import static org.junit.platform.engine.TestExecutionResult.Status.SUCCESSFUL;

/**
 * Calls JUnit 4 {@code RunListener}s the way JUnit 4 does: start and finish of each test, its failure,
 * assumption failure or ignore. JUnit 4 is only on the test classpath, so it all goes through reflection.
 */
public class JUnit4ListenersAdapter implements TestExecutionListener {

    private static final Annotation[] NO_ANNOTATIONS = new Annotation[0];

    private final List<Object> listeners;

    // the loader the listeners come from, events can arrive on other threads
    private final ClassLoader classLoader = Thread.currentThread().getContextClassLoader();

    // the JUnit 4 API, looked up once
    private final Method createTestDescription;

    private final Method createClassDescription;

    private final Method createSuiteDescription;

    private final Constructor<?> newFailure;

    private final Constructor<?> newResult;

    private final Object testMechanism;

    // RunListener methods by name, testSuiteStarted and testSuiteFinished only came with JUnit 4.13
    private final Map<String, Method> listenerMethods = new HashMap<>();

    // null before JUnit 4.12, no listener is thread safe then
    private final Class<? extends Annotation> threadSafe;

    // like JUnit 4, listeners not marked thread safe are called one at a time
    private final Object lock = new Object();

    public JUnit4ListenersAdapter(List<Object> runListener) {
        this.listeners = runListener;
        Class<?> description = loadClass(classLoader, "org.junit.runner.Description");
        Class<?> failure = loadClass(classLoader, "org.junit.runner.notification.Failure");
        Class<?> result = loadClass(classLoader, "org.junit.runner.Result");
        Class<?> listener = loadClass(classLoader, "org.junit.runner.notification.RunListener");
        createTestDescription =
                getMethod(description, "createTestDescription", String.class, String.class, Annotation[].class);
        createClassDescription = getMethod(description, "createSuiteDescription", Class.class);
        createSuiteDescription = getMethod(description, "createSuiteDescription", String.class, Annotation[].class);
        newFailure = getConstructor(failure, description, Throwable.class);
        newResult = getConstructor(result);
        try {
            testMechanism = description.getField("TEST_MECHANISM").get(null);
        } catch (ReflectiveOperationException e) {
            throw new SurefireReflectionException(e);
        }
        for (String name : asList(
                "testRunStarted",
                "testSuiteStarted",
                "testStarted",
                "testFinished",
                "testIgnored",
                "testSuiteFinished")) {
            addListenerMethod(listener, name, description);
        }
        addListenerMethod(listener, "testFailure", failure);
        addListenerMethod(listener, "testAssumptionFailure", failure);
        addListenerMethod(listener, "testRunFinished", result);
        Class<?> threadSafeClass = tryLoadClass(classLoader, "org.junit.runner.notification.RunListener$ThreadSafe");
        threadSafe = threadSafeClass == null ? null : threadSafeClass.asSubclass(Annotation.class);
    }

    private void addListenerMethod(Class<?> listener, String name, Class<?> argument) {
        Method method = tryGetMethod(listener, name, argument);
        if (method != null) {
            listenerMethods.put(name, method);
        }
    }

    @Override
    public void executionStarted(TestIdentifier testIdentifier) {
        if (testIdentifier.isTest()) {
            notifyListeners("testStarted", describe(testIdentifier));
        }
    }

    @Override
    public void executionFinished(TestIdentifier testIdentifier, TestExecutionResult testExecutionResult) {
        Status status = testExecutionResult.getStatus();
        // like in JUnit 4, a class only shows up when it fails, for example in @BeforeClass
        if (!testIdentifier.isTest() && status == SUCCESSFUL) {
            return;
        }
        Object description = describe(testIdentifier);
        List<Runnable> calls = new ArrayList<>();
        if (status == FAILED) {
            for (Throwable failure : failuresOf(testIdentifier, testExecutionResult)) {
                calls.add(() -> notifyListeners("testFailure", newFailure(description, failure)));
            }
        } else if (status == ABORTED) {
            Throwable error = testExecutionResult
                    .getThrowable()
                    .orElseGet(() -> new TestAbortedException("Test aborted with no cause"));
            calls.add(() -> notifyListeners("testAssumptionFailure", newFailure(description, error)));
        }
        if (testIdentifier.isTest()) {
            calls.add(() -> notifyListeners("testFinished", description));
        }
        callAll(calls);
    }

    @Override
    public void executionSkipped(TestIdentifier testIdentifier, String reason) {
        notifyListeners("testIgnored", describe(testIdentifier));
    }

    @Override
    public void testPlanExecutionStarted(TestPlan testPlan) {
        Object suite = describeMainClass(testPlan);
        if (suite != null) {
            callAll(asList(
                    () -> notifyListeners("testRunStarted", suite), () -> notifyListeners("testSuiteStarted", suite)));
        }
    }

    @Override
    public void testPlanExecutionFinished(TestPlan testPlan) {
        Object suite = describeMainClass(testPlan);
        if (suite != null) {
            callAll(asList(
                    () -> notifyListeners("testSuiteFinished", suite),
                    () -> notifyListeners("testRunFinished", newInstance(newResult))));
        }
    }

    private static List<Throwable> failuresOf(TestIdentifier testIdentifier, TestExecutionResult result) {
        // listeners call Failure.getMessage(), which needs an exception
        Throwable error = result.getThrowable().orElseGet(() -> new AssertionError("Test failed with no cause"));
        // Vintage wraps all failures of a test, say in its body and @After, in one error. JUnit 4 reports each.
        // Only this exact class: AssertJ soft assertions subclass it and are one failure, like assertAll.
        // Vintage can run inside another engine too, like the suite engine.
        if (error.getClass() == MultipleFailuresError.class
                && testIdentifier.getUniqueId().contains("[engine:junit-vintage]")
                && madeByVintage((MultipleFailuresError) error, testClassesOf(testIdentifier))) {
            return ((MultipleFailuresError) error).getFailures();
        }
        return singletonList(error);
    }

    // Vintage wraps two or more failures in an error of its own, once the test returned. So unlike one the test
    // threw itself, like assertAll, it has no frame of the test classes. Frames of a runner, Mockito's say, can stay.
    private static boolean madeByVintage(MultipleFailuresError error, List<String> testClasses) {
        return error.getFailures().size() > 1
                && !testClasses.isEmpty()
                && Arrays.stream(error.getStackTrace())
                        .map(StackTraceElement::getClassName)
                        .noneMatch(frame -> testClasses.stream()
                                .anyMatch(testClass -> frame.equals(testClass) || frame.startsWith(testClass + '$')));
    }

    // Vintage names the concrete class, but the test method, its @Before or its @After can be in a superclass
    private static List<String> testClassesOf(TestIdentifier testIdentifier) {
        TestSource source = testIdentifier.getSource().orElse(null);
        List<String> testClasses = new ArrayList<>();
        try {
            Class<?> testClass = source instanceof MethodSource
                    ? ((MethodSource) source).getJavaClass()
                    : source instanceof ClassSource ? ((ClassSource) source).getJavaClass() : null;
            for (Class<?> c = testClass; c != null && c != Object.class; c = c.getSuperclass()) {
                testClasses.add(c.getName());
            }
        } catch (RuntimeException | LinkageError e) {
            // the class doesn't load, so only its name is known
            testClasses.add(
                    source instanceof MethodSource
                            ? ((MethodSource) source).getClassName()
                            : ((ClassSource) source).getClassName());
        }
        return testClasses;
    }

    private Object describe(TestIdentifier testIdentifier) {
        TestSource source = testIdentifier.getSource().orElse(null);
        String name = testIdentifier.getLegacyReportingName();
        if (source instanceof MethodSource) {
            MethodSource method = (MethodSource) source;
            return testDescription(method.getClassName(), name, annotationsOf(method));
        }
        if (source instanceof ClassSource) {
            String className = ((ClassSource) source).getClassName();
            // Vintage gives some tests a ClassSource, Parameterized ones for instance
            return testIdentifier.isTest()
                    ? testDescription(className, name, NO_ANNOTATIONS)
                    : classDescription((ClassSource) source);
        }
        return suiteDescription(name);
    }

    private static Annotation[] annotationsOf(MethodSource source) {
        try {
            return source.getJavaMethod().getAnnotations();
        } catch (RuntimeException e) {
            // not always real code, a Spock feature name is not a Java method
            return NO_ANNOTATIONS;
        }
    }

    private Object describeMainClass(TestPlan testPlan) {
        String mainTestClass = extractMainClassName(testPlan);
        return mainTestClass == null
                ? null
                : invokeMethodWithArray(null, createClassDescription, loadClass(classLoader, mainTestClass));
    }

    private Object testDescription(String className, String name, Annotation[] annotations) {
        return invokeMethodWithArray(null, createTestDescription, className, name, annotations);
    }

    // like JUnit 4, a class description carries the class annotations, @Category for one
    private Object classDescription(ClassSource source) {
        try {
            return invokeMethodWithArray(null, createClassDescription, source.getJavaClass());
        } catch (RuntimeException | LinkageError e) {
            return suiteDescription(source.getClassName());
        }
    }

    private Object suiteDescription(String name) {
        return invokeMethodWithArray(null, createSuiteDescription, name, NO_ANNOTATIONS);
    }

    private Object newFailure(Object description, Throwable error) {
        return newInstance(newFailure, description, error);
    }

    private void notifyListeners(String methodName, Object argument) {
        notifyListeners(listeners, methodName, argument);
    }

    // like JUnit 4, a listener that throws doesn't stop the others, they get its exception as a failure.
    // It's thrown at the end as well, so the platform logs it: the others may not look at failures.
    private void notifyListeners(List<Object> targets, String methodName, Object argument) {
        Method method = listenerMethods.get(methodName);
        if (method == null) {
            // older JUnit 4, testSuiteStarted and testSuiteFinished only came with 4.13
            return;
        }
        List<Object> safeListeners = new ArrayList<>();
        List<Throwable> errors = new ArrayList<>();
        for (Object listener : targets) {
            try {
                call(listener, method, argument);
                safeListeners.add(listener);
            } catch (InvocationTargetException e) {
                // JUnit 4 only catches exceptions. An Error goes up as it is, so the platform still sees an OOM.
                if (e.getCause() instanceof Error) {
                    throw (Error) e.getCause();
                }
                errors.add(e.getCause());
            }
        }
        if (errors.isEmpty()) {
            return;
        }
        RuntimeException thrown = new RuntimeException(errors.get(0));
        errors.subList(1, errors.size()).forEach(thrown::addSuppressed);
        for (Throwable error : errors) {
            try {
                notifyListeners(safeListeners, "testFailure", newFailure(testMechanism, error));
            } catch (RuntimeException e) {
                // a listener told about the error threw too
                thrown.addSuppressed(e);
            }
        }
        throw thrown;
    }

    // like JUnit 4, each call is made even when one before it throws.
    // The first error is thrown at the end, the later ones are added to it as suppressed.
    private static void callAll(List<Runnable> calls) {
        RuntimeException thrown = null;
        for (Runnable call : calls) {
            try {
                call.run();
            } catch (RuntimeException e) {
                if (thrown == null) {
                    thrown = e;
                } else {
                    thrown.addSuppressed(e);
                }
            }
        }
        if (thrown != null) {
            throw thrown;
        }
    }

    private void call(Object listener, Method method, Object argument) throws InvocationTargetException {
        if (threadSafe != null && listener.getClass().isAnnotationPresent(threadSafe)) {
            invokeMethodWithArray2(listener, method, argument);
        } else {
            synchronized (lock) {
                invokeMethodWithArray2(listener, method, argument);
            }
        }
    }

    private String extractMainClassName(TestPlan testPlan) {
        for (Object identifier : testPlan.getRoots().toArray()) {
            for (TestIdentifier child : testPlan.getChildren((TestIdentifier) identifier)) {
                if (child.getType().isContainer()) {
                    if (child.getSource().isPresent() && child.getSource().get() instanceof ClassSource) {
                        return ((ClassSource) child.getSource().get()).getClassName();
                    }
                }
            }
        }
        return null;
    }
}
