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
import org.junit.jupiter.api.Test;

/**
 * Two JUnit 5 classes run at the same time in one fork and print in turns.
 * Each XML report must hold only the output of its own test.
 */
public class JUnit5ParallelOutputIT extends SurefireJUnit4IntegrationTestCase {

    @Test
    public void eachTestKeepsItsOwnOutput() {
        OutputValidator validator =
                unpack("/junit5-parallel-output").executeTest().assertTestSuiteResults(2, 0, 0, 0);

        validator
                .getSurefireReportsXmlFile("TEST-paralleloutput.ATest.xml")
                .assertContainsText("out-A-1")
                .assertContainsText("err-A-1")
                .assertContainsText("out-A-2")
                .assertNotContainsText("out-B-")
                .assertNotContainsText("err-B-");

        validator
                .getSurefireReportsXmlFile("TEST-paralleloutput.BTest.xml")
                .assertContainsText("out-B-1")
                .assertContainsText("err-B-1")
                .assertContainsText("out-B-2")
                .assertNotContainsText("out-A-")
                .assertNotContainsText("err-A-");
    }
}
