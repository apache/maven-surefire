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
package org.apache.maven.surefire.report;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

import org.apache.maven.surefire.api.util.internal.DaemonThreadFactory;
import org.junit.jupiter.api.Test;
import org.opentest4j.AssertionFailedError;

import static org.apache.maven.surefire.report.SmartStackTraceParser.findTopmostWithClass;
import static org.apache.maven.surefire.report.SmartStackTraceParser.focusInsideClass;
import static org.apache.maven.surefire.report.SmartStackTraceParser.stackTraceWithFocusOnClassAsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 *
 */
@SuppressWarnings("ThrowableResultOfMethodCallIgnored")
public class SmartStackTraceParserTest {
    @Test
    public void testGetString() {
        ATestClass aTestClass = new ATestClass();
        try {
            aTestClass.failInAssert();
        } catch (AssertionError e) {
            SmartStackTraceParser smartStackTraceParser =
                    new SmartStackTraceParser(ATestClass.class.getName(), e, null);
            String res = smartStackTraceParser.getString();
            assertEquals("ATestClass.failInAssert:30 X is not Z", res);
        }
    }

    @Test
    public void testGetStringFromNested() {
        OutermostClass aTestClass = new OutermostClass();
        try {
            aTestClass.junit();
        } catch (AssertionError e) {
            SmartStackTraceParser smartStackTraceParser =
                    new SmartStackTraceParser(ATestClass.class.getName(), e, null);
            String res = smartStackTraceParser.getString();
            assertEquals("ATestClass.failInAssert:30 X is not Z", res);
        }
    }

    @Test
    public void testGetStringWithMethod() {
        OutermostClass aTestClass = new OutermostClass();
        try {
            aTestClass.junit();
        } catch (AssertionError e) {
            SmartStackTraceParser smartStackTraceParser =
                    new SmartStackTraceParser(InnerATestClass.class.getName(), e, "myMethod");
            String res = smartStackTraceParser.getString();
            assertEquals("InnerATestClass.myMethod X is not Z", res);
        }
    }

    @Test
    public void testNestedFailure() {
        ATestClass aTestClass = new ATestClass();
        try {
            aTestClass.nestedFailInAssert();
        } catch (AssertionError e) {
            SmartStackTraceParser smartStackTraceParser =
                    new SmartStackTraceParser(ATestClass.class.getName(), e, null);
            String res = smartStackTraceParser.getString();
            assertEquals("ATestClass.nestedFailInAssert:34->failInAssert:30 X is not Z", res);
        }
    }

    @Test
    public void testNestedNpe() {
        ATestClass aTestClass = new ATestClass();
        try {
            aTestClass.nestedNpe();
        } catch (NullPointerException e) {
            SmartStackTraceParser smartStackTraceParser =
                    new SmartStackTraceParser(ATestClass.class.getName(), e, null);
            String res = smartStackTraceParser.getString();
            assertEquals("ATestClass.nestedNpe:42->npe:38 NullPointer It was null", res);
        }
    }

    @Test
    public void testNestedNpeOutsideTest() {
        ATestClass aTestClass = new ATestClass();
        try {
            aTestClass.nestedNpeOutsideTest();
        } catch (NullPointerException e) {
            SmartStackTraceParser smartStackTraceParser =
                    new SmartStackTraceParser(ATestClass.class.getName(), e, null);
            String res = smartStackTraceParser.getString();
            assertEquals("ATestClass.nestedNpeOutsideTest:50->npeOutsideTest:46 » NullPointer", res);
        }
    }

    @Test
    public void testLongMessageHandling() {
        ATestClass aTestClass = new ATestClass();
        try {
            aTestClass.aLongTestErrorMessage();
        } catch (RuntimeException e) {
            SmartStackTraceParser smartStackTraceParser =
                    new SmartStackTraceParser(ATestClass.class.getName(), e, null);
            String res = smartStackTraceParser.getString();
            assertEquals("ATestClass.aLongTestErrorMessage:54 Runtime " + e.getMessage(), res);
        }
    }

    @Test
    public void testFailureInBaseClass() {
        ASubClass aTestClass = new ASubClass();
        try {
            aTestClass.npe();
        } catch (NullPointerException e) {
            SmartStackTraceParser smartStackTraceParser = new SmartStackTraceParser(ASubClass.class.getName(), e, null);
            String res = smartStackTraceParser.getString();
            assertEquals("ASubClass>ABaseClass.npe:26 » NullPointer It was null", res);
        }
    }

    @Test
    public void testClassThatWillFail() {
        CaseThatWillFail aTestClass = new CaseThatWillFail();
        try {
            aTestClass.testThatWillFail();
        } catch (Throwable e) {
            SmartStackTraceParser smartStackTraceParser =
                    new SmartStackTraceParser(CaseThatWillFail.class.getName(), e, null);
            String res = smartStackTraceParser.getString();
            assertEquals("CaseThatWillFail.testThatWillFail:29 expected: <abc> but was: <def>", res);
        }
    }

    private static Throwable getAThrownException() {
        try {
            TestClass1.InnerBTestClass.throwSomething();
        } catch (Throwable t) {
            return t;
        }
        return null;
    }

    @Test
    public void testCollections() {
        Throwable aThrownException = getAThrownException();
        List<StackTraceElement> innerMost = focusInsideClass(
                aThrownException.getCause().getStackTrace(),
                new ClassNameStackTraceFilter(TestClass1.InnerBTestClass.class.getName()));
        assertEquals(2, innerMost.size());
        StackTraceElement inner = innerMost.get(0);
        assertEquals(TestClass1.InnerBTestClass.class.getName(), inner.getClassName());
        StackTraceElement outer = innerMost.get(1);
        assertEquals(TestClass1.InnerBTestClass.class.getName(), outer.getClassName());
    }

    @Test
    public void testAssertionWithNoMessage() {
        try {
            new AssertionNoMessage().testThrowSomething();
        } catch (Throwable e) {
            SmartStackTraceParser smartStackTraceParser =
                    new SmartStackTraceParser(AssertionNoMessage.class.getName(), e, null);
            String res = smartStackTraceParser.getString();
            assertEquals("AssertionNoMessage.testThrowSomething:28 expected: <abc> but was: <xyz>", res);
        }
    }

    @Test
    public void testFailWithFail() {
        try {
            new FailWithFail().testThatWillFail();
        } catch (AssertionFailedError e) {
            SmartStackTraceParser smartStackTraceParser =
                    new SmartStackTraceParser(FailWithFail.class.getName(), e, null);
            String res = smartStackTraceParser.getString();
            assertEquals("FailWithFail.testThatWillFail:28 abc", res);
        }
    }

    @Test
    public void testCollectorWithNested() {
        try {
            InnerATestClass.testFake();
        } catch (Throwable t) {
            List<StackTraceElement> stackTraceElements =
                    focusInsideClass(t.getStackTrace(), new ClassNameStackTraceFilter(InnerATestClass.class.getName()));
            assertNotNull(stackTraceElements);
            assertEquals(2, stackTraceElements.size());
            StackTraceElement innerMost = stackTraceElements.get(0);
            assertEquals(InnerATestClass.class.getName(), innerMost.getClassName());
            StackTraceElement outer = stackTraceElements.get(1);
            assertEquals(InnerATestClass.class.getName(), outer.getClassName());
        }
    }

    @Test
    public void testNonClassNameStacktrace() {
        SmartStackTraceParser smartStackTraceParser =
                new SmartStackTraceParser("Not a class name", new Throwable("my message"), null);
        assertEquals("my message", smartStackTraceParser.getString());
    }

    @Test
    public void testNullElementInStackTrace() throws Exception {
        ATestClass aTestClass = new ATestClass();
        try {
            aTestClass.failInAssert();
        } catch (AssertionError e) {
            SmartStackTraceParser smartStackTraceParser =
                    new SmartStackTraceParser(ATestClass.class.getName(), e, null);
            Field stackTrace = SmartStackTraceParser.class.getDeclaredField("stackTrace");
            stackTrace.setAccessible(true);
            stackTrace.set(smartStackTraceParser, new StackTraceElement[0]);
            String res = smartStackTraceParser.getString();
            assertEquals("ATestClass X is not Z", res);
        }
    }

    @Test
    public void testSingleNestedWithThread() {
        ExecutionException e = getSingleNested();
        String name = getClass().getName();
        Throwable focus = findTopmostWithClass(e, new ClassNameStackTraceFilter(name));
        assertSame(e, focus);
        List<StackTraceElement> stackTraceElements =
                focusInsideClass(focus.getStackTrace(), new ClassNameStackTraceFilter(name));
        assertEquals(stackTraceElements.get(stackTraceElements.size() - 1).getClassName(), name);
    }

    @Test
    public void testDoubleNestedWithThread() {
        ExecutionException e = getDoubleNestedException();

        String name = getClass().getName();
        Throwable focus = findTopmostWithClass(e, new ClassNameStackTraceFilter(name));
        assertSame(e, focus);
        List<StackTraceElement> stackTraceElements =
                focusInsideClass(focus.getStackTrace(), new ClassNameStackTraceFilter(name));
        assertEquals(stackTraceElements.get(stackTraceElements.size() - 1).getClassName(), name);

        name = RunnableTestClass1.class.getName();
        focus = findTopmostWithClass(e, new ClassNameStackTraceFilter(name));
        assertSame(e.getCause(), focus);
        stackTraceElements = focusInsideClass(focus.getStackTrace(), new ClassNameStackTraceFilter(name));
        assertEquals(stackTraceElements.get(stackTraceElements.size() - 1).getClassName(), name);
    }

    @Test
    public void testStackTraceWithFocusOnClassAsString() {
        try {
            new StackTraceFocusedOnClass.C().c();
            fail();
        } catch (Exception e) {
            String trace = stackTraceWithFocusOnClassAsString(e, StackTraceFocusedOnClass.B.class.getName());

            assertEquals(
                    "java.lang.RuntimeException: java.lang.IllegalStateException: java.io.IOException: I/O error\n"
                            + "\tat org.apache.maven.surefire.report.StackTraceFocusedOnClass$B.b(StackTraceFocusedOnClass.java:49)\n"
                            + "Caused by: java.lang.IllegalStateException: java.io.IOException: I/O error\n"
                            + "\tat org.apache.maven.surefire.report.StackTraceFocusedOnClass$B.b(StackTraceFocusedOnClass.java:47)\n"
                            + "Caused by: java.io.IOException: I/O error\n"
                            + "\tat org.apache.maven.surefire.report.StackTraceFocusedOnClass$B.abs(StackTraceFocusedOnClass.java:55)\n"
                            + "\tat org.apache.maven.surefire.report.StackTraceFocusedOnClass$B.b(StackTraceFocusedOnClass.java:47)\n",
                    trace);
        }
    }

    @Test
    public void testNullStackTrace() {
        try {
            new ATestClass().aMockedException();
        } catch (Exception e) {
            SmartStackTraceParser smartStackTraceParser =
                    new SmartStackTraceParser(ATestClass.class.getName(), e, null);
            String res = smartStackTraceParser.getString();
            assertEquals("ATestClass » SomeMocked", res);
        }
    }

    @Test
    public void testCyclicCause() {
        RuntimeException first = new RuntimeException("first");
        RuntimeException second = new RuntimeException("second", first);
        first.initCause(second);
        String name = getClass().getName();

        String trace = assertTimeoutPreemptively(
                Duration.ofSeconds(10), () -> stackTraceWithFocusOnClassAsString(first, name));
        assertTrue(trace.startsWith("java.lang.RuntimeException: first\n\tat " + name + ".testCyclicCause("), trace);
        assertEquals(1, trace.split("Caused by: ", -1).length - 1, trace);
        assertTrue(trace.contains("Caused by: java.lang.RuntimeException: second\n\tat " + name), trace);

        Throwable topmost = assertTimeoutPreemptively(
                Duration.ofSeconds(10),
                () -> findTopmostWithClass(first, new ClassNameStackTraceFilter("not.in.the.Trace")));
        assertSame(first, topmost);
    }

    @Test
    public void testCyclicCauseBackToTheHeader() {
        // only the cause has frames of the test class, and its own cause is the exception we start from
        IllegalArgumentException focused = new IllegalArgumentException("focused");
        IllegalStateException outer = new IllegalStateException("outer", focused);
        outer.setStackTrace(new StackTraceElement[] {new StackTraceElement("other.Place", "run", "Place.java", 1)});
        focused.initCause(outer);
        String name = getClass().getName();

        String trace = assertTimeoutPreemptively(
                Duration.ofSeconds(10), () -> stackTraceWithFocusOnClassAsString(outer, name));
        assertTrue(trace.startsWith("java.lang.IllegalStateException: outer\n\tat " + name), trace);
        assertEquals(1, trace.split("IllegalStateException", -1).length - 1, trace);
    }

    @Test
    public void testNullStackTraceWithFocusOnClass() {
        String trace = stackTraceWithFocusOnClassAsString(new SomeMockedException(), ATestClass.class.getName());
        assertEquals(SomeMockedException.class.getName() + "\n", trace);
    }

    @Test
    public void testThrowingMessageWithFocusOnClass() {
        RuntimeException e = new RuntimeException() {
            @Override
            public String getMessage() {
                throw new IllegalStateException("no message");
            }
        };
        String name = getClass().getName();
        String trace = stackTraceWithFocusOnClassAsString(e, name);
        // the message of the error getMessage() threw, as toString() and the XML report get it too
        assertTrue(trace.startsWith(e.getClass().getName() + ": no message\n\tat " + name), trace);
    }

    private ExecutionException getSingleNested() {
        FutureTask<Object> futureTask = new FutureTask<>(new RunnableTestClass2());
        DaemonThreadFactory.newDaemonThread(futureTask).start();
        try {
            futureTask.get();
        } catch (InterruptedException e) {
            fail();
        } catch (ExecutionException e) {
            return e;
        }
        fail();
        return null;
    }

    private ExecutionException getDoubleNestedException() {
        FutureTask<Object> futureTask = new FutureTask<>(new RunnableTestClass1());
        DaemonThreadFactory.newDaemonThread(futureTask).start();
        try {
            futureTask.get();
        } catch (InterruptedException e) {
            fail();
        } catch (ExecutionException e) {
            return e;
        }
        return null;
    }
}
