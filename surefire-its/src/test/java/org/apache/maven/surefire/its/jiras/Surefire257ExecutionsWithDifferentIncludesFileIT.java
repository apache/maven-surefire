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
package org.apache.maven.surefire.its.jiras;

import org.apache.maven.surefire.its.fixture.OutputValidator;
import org.apache.maven.surefire.its.fixture.SurefireJUnit4IntegrationTestCase;
import org.apache.maven.surefire.its.fixture.VerificationException;
import org.junit.jupiter.api.Test;

/**
 * Two {@code test} executions that differ only in {@code includesFile} both run their tests.
 * The second one must not be skipped as "already run for this configuration".
 */
public class Surefire257ExecutionsWithDifferentIncludesFileIT extends SurefireJUnit4IntegrationTestCase {
    @Test
    public void shouldRunBothExecutions() throws VerificationException {
        OutputValidator validator = unpack("/surefire-257-different-includes-file")
                .executeTest()
                .verifyTextNotInLog("Skipping execution of surefire because it has already been run")
                .assertTestSuiteResults(2, 0, 0, 0);
        validator.getSurefireReportsXmlFile("TEST-differentincludes.ATest.xml").assertFileExists();
        validator.getSurefireReportsXmlFile("TEST-differentincludes.BTest.xml").assertFileExists();
    }
}
