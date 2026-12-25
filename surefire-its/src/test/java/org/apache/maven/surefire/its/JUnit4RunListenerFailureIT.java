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
package org.apache.maven.surefire.its;

import java.util.Arrays;
import java.util.List;

import org.apache.maven.surefire.its.fixture.OutputValidator;
import org.apache.maven.surefire.its.fixture.SurefireJUnit4IntegrationTestCase;
import org.apache.maven.surefire.its.fixture.TestFile;
import org.junit.jupiter.api.Test;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A JUnit 4 RunListener set with the {@code listener} property gets the same calls JUnit 4 would make:
 * start and finish of each test method, the failures, assumption failures and ignored tests.
 */
public class JUnit4RunListenerFailureIT extends SurefireJUnit4IntegrationTestCase {

    @Test
    public void listenerSeesEachTestAndItsFailure() {
        OutputValidator validator = unpack("/junit4-runlistener-failure")
                .mavenTestFailureIgnore(true)
                .executeTest()
                .assertTestSuiteResults(5, 0, 2, 2);

        TestFile calls = validator.getTargetFile("runlistener-calls.txt");
        calls.assertFileExists();
        List<String> expected = Arrays.asList(
                "testRunStarted listenerfailure.SomeTest",
                "testStarted assumptionFails(listenerfailure.SomeTest)",
                "testAssumptionFailure assumptionFails(listenerfailure.SomeTest)",
                "testFinished assumptionFails(listenerfailure.SomeTest)",
                "testStarted fails(listenerfailure.SomeTest)",
                "testFailure fails(listenerfailure.SomeTest) boom",
                "testFinished fails(listenerfailure.SomeTest)",
                "testStarted failsInBodyAndAfter(listenerfailure.SomeTest)",
                "testFailure failsInBodyAndAfter(listenerfailure.SomeTest) body failed",
                "testFailure failsInBodyAndAfter(listenerfailure.SomeTest) after failed",
                "testFinished failsInBodyAndAfter(listenerfailure.SomeTest)",
                "testIgnored ignored(listenerfailure.SomeTest)",
                "testStarted passes(listenerfailure.SomeTest)",
                "testFinished passes(listenerfailure.SomeTest)",
                "testRunFinished");
        assertEquals(expected, validator.loadFile(calls.getFile(), UTF_8));
    }
}
