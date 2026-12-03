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
package listenerfailure;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;

import org.junit.runner.Description;
import org.junit.runner.Result;
import org.junit.runner.notification.Failure;
import org.junit.runner.notification.RunListener;

/**
 * Writes every call it gets to target/runlistener-calls.txt, one line per call.
 */
public class RecordingListener extends RunListener {

    @Override
    public void testRunStarted(Description description) {
        record("testRunStarted " + description);
    }

    @Override
    public void testRunFinished(Result result) {
        record("testRunFinished");
    }

    @Override
    public void testStarted(Description description) {
        record("testStarted " + description);
    }

    @Override
    public void testFinished(Description description) {
        record("testFinished " + description);
    }

    @Override
    public void testFailure(Failure failure) {
        record("testFailure " + failure.getDescription() + " " + failure.getMessage());
    }

    @Override
    public void testAssumptionFailure(Failure failure) {
        record("testAssumptionFailure " + failure.getDescription());
    }

    @Override
    public void testIgnored(Description description) {
        record("testIgnored " + description);
    }

    private static synchronized void record(String line) {
        File file = new File("target", "runlistener-calls.txt").getAbsoluteFile();
        try (Writer out = new OutputStreamWriter(new FileOutputStream(file, true), StandardCharsets.UTF_8)) {
            out.write(line + System.lineSeparator());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
