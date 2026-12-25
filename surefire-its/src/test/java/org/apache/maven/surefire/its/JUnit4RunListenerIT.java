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

import org.apache.maven.surefire.its.fixture.OutputValidator;
import org.apache.maven.surefire.its.fixture.SurefireJUnit4IntegrationTestCase;
import org.apache.maven.surefire.its.fixture.SurefireLauncher;
import org.junit.jupiter.api.Test;

/**
 * JUnit4 RunListener Integration Test.
 *
 * @author <a href="mailto:matthew.gilliard@gmail.com">Matthew Gilliard</a>
 */
public class JUnit4RunListenerIT extends SurefireJUnit4IntegrationTestCase {
    private SurefireLauncher unpack() {
        return unpack("/junit4-runlistener");
    }

    @Test
    public void testJUnit4RunListener() {
        final OutputValidator outputValidator =
                unpack().setJUnitVersion("4.12").executeTest().verifyErrorFreeLog();
        assertResults(outputValidator);
        outputValidator.verifyTextInLog("testRunStarted runListener.JUnit4RunListenerTest");
        outputValidator.verifyTextInLog("testFinished simpleTest(runListener.JUnit4RunListenerTest)");
        outputValidator.verifyTextInLog("testRunFinished");
    }

    @Test
    public void testRunlistenerJunitCoreProvider() {
        final OutputValidator outputValidator = unpack().setJUnitVersion("4.12")
                .addGoal("-DjunitVersion=4.12")
                .executeTest()
                .verifyErrorFreeLog();
        assertResults(outputValidator);
        outputValidator.verifyTextInLog("testRunStarted runListener.JUnit4RunListenerTest");
        outputValidator.verifyTextInLog("testFinished simpleTest(runListener.JUnit4RunListenerTest)");
        outputValidator.verifyTextInLog("testRunFinished");
    }

    private void assertResults(OutputValidator outputValidator) {
        outputValidator.assertTestSuiteResults(1, 0, 0, 0);
        outputValidator.getTargetFile("runlistener-output-1.txt").assertFileExists();
        outputValidator.getTargetFile("runlistener-output-2.txt").assertFileExists();
    }
}
