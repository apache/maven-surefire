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

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The exception of a test can throw while we print it (SUREFIRE-818). We still need a trace, otherwise the
 * test error is never reported.
 */
public class DefaultStackTraceWriterTest {
    @Test
    public void traceWhenMessageThrows() {
        String name = getClass().getName();
        DefaultStackTraceWriter writer =
                new DefaultStackTraceWriter(name, "traceWhenMessageThrows", new BrokenMessageError());

        String className = BrokenMessageError.class.getName();
        String frame = "\n\tat " + name + ".traceWhenMessageThrows(";
        String trace = writer.writeTraceToString();
        assertTrue(trace.startsWith(className + ": unexpected call to getMessage()" + frame), trace);
        String trimmed = writer.writeTrimmedTraceToString();
        assertTrue(trimmed.startsWith(className + ": unexpected call to getMessage()" + frame), trimmed);
        String smart = writer.smartTrimmedStackTrace();
        assertTrue(smart.startsWith("DefaultStackTraceWriterTest.traceWhenMessageThrows"), smart);
    }

    @Test
    public void traceWhenStackTraceThrowsToo() {
        String name = getClass().getName();
        DefaultStackTraceWriter writer =
                new DefaultStackTraceWriter(name, "traceWhenStackTraceThrowsToo", new MockedThroughError());

        String className = MockedThroughError.class.getName();
        assertEquals(className + ": unexpected call to getMessage()\n", writer.writeTraceToString());
        assertEquals(className + ": unexpected call to getMessage()\n", writer.writeTrimmedTraceToString());
        String smart = writer.smartTrimmedStackTrace();
        assertTrue(smart.startsWith("DefaultStackTraceWriterTest.traceWhenStackTraceThrowsToo"), smart);
    }

    @Test
    public void traceWhenOnlyTheLocalizedMessageThrows() {
        String name = getClass().getName();
        DefaultStackTraceWriter writer =
                new DefaultStackTraceWriter(name, "traceWhenOnlyTheLocalizedMessageThrows", new NoLocaleError());

        // the same message as the one the XML report gets, so it reads the right error type
        assertEquals("no locale", writer.getThrowable().getLocalizedMessage());
        String trace = writer.writeTraceToString();
        assertTrue(trace.startsWith(NoLocaleError.class.getName() + ": no locale\n\tat "), trace);
        String trimmed = writer.writeTrimmedTraceToString();
        assertTrue(trimmed.startsWith(NoLocaleError.class.getName() + ": no locale\n\tat "), trimmed);
    }

    @Test
    public void traceWhenTheErrorOfGetMessageThrowsToo() {
        String name = getClass().getName();
        DefaultStackTraceWriter writer =
                new DefaultStackTraceWriter(name, "traceWhenTheErrorOfGetMessageThrowsToo", new SelfThrowingError());

        assertNull(writer.getThrowable().getMessage());
        assertNull(writer.getThrowable().getLocalizedMessage());
        String trace = writer.writeTraceToString();
        assertTrue(trace.startsWith(SelfThrowingError.class.getName() + "\n\tat "), trace);
        String trimmed = writer.writeTrimmedTraceToString();
        assertTrue(trimmed.startsWith(SelfThrowingError.class.getName() + "\n\tat "), trimmed);
    }

    @Test
    public void traceWhenAFrameIsNull() {
        String name = getClass().getName();
        DefaultStackTraceWriter writer =
                new DefaultStackTraceWriter(name, "traceWhenAFrameIsNull", new NullFrameException());

        String smart = writer.smartTrimmedStackTrace();
        assertTrue(smart.endsWith("NullFrame null frame"), smart);
        String trimmed = writer.writeTrimmedTraceToString();
        assertTrue(trimmed.startsWith(NullFrameException.class.getName() + ": null frame"), trimmed);
    }

    /**
     * Like jMock 1, which throws an AssertionError for any call it doesn't expect.
     */
    static class BrokenMessageError extends AssertionError {
        @Override
        public String getMessage() {
            throw new AssertionError("unexpected call to getMessage()");
        }
    }

    static class NoLocaleError extends AssertionError {
        @Override
        public String getLocalizedMessage() {
            throw new AssertionError("no locale");
        }
    }

    static class SelfThrowingError extends AssertionError {
        @Override
        public String getMessage() {
            throw this;
        }
    }

    // not an AssertionError, so the smart trace looks at the first frame
    static class NullFrameException extends RuntimeException {
        NullFrameException() {
            super("null frame");
        }

        @Override
        public StackTraceElement[] getStackTrace() {
            return new StackTraceElement[] {null};
        }
    }

    /**
     * A mock with no expectations at all: getStackTrace() throws as well.
     */
    static class MockedThroughError extends BrokenMessageError {
        @Override
        public StackTraceElement[] getStackTrace() {
            throw new AssertionError("unexpected call to getStackTrace()");
        }
    }
}
