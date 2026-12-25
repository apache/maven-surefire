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
 * SUREFIRE-818: a test whose exception blows up when Surefire reads it (a throwing {@code getMessage()},
 * {@code getLocalizedMessage()} or {@code getStackTrace()}, a null stack frame, a cause chain that loops back on
 * itself) must still be reported as an error and fail the build.
 *
 * @author Kristian Rosenvold
 */
public class Surefire818NpeIgnoresTestsIT extends SurefireJUnit4IntegrationTestCase {
    private static final String JUNIT_VERSION = "5.9.1";

    @Test
    public void testBuildFailingWhenErrors() {
        unpack("surefire-818-ignored-tests-on-npe")
                .maven()
                .withFailure()
                .executeTest()
                .assertTestSuiteResults(2, 0, 1, 0);
    }

    @Test
    public void testErrorReportedWhenExceptionMessageThrows() {
        OutputValidator validator = unpack("surefire-818-exception-message-throws", "-full-trace")
                .setJUnitVersion(JUNIT_VERSION)
                .setTestToRun("PassingTest,MessageThrowsTest,StackTraceThrowsTest,LocalizedMessageThrowsTest,"
                        + "SelfThrowingTest,NullFrameTest")
                .maven()
                .withFailure()
                .executeTest()
                .assertTestSuiteResults(6, 5, 0, 0)
                .verifyTextInLog("Tests run: 6, Failures: 0, Errors: 5, Skipped: 0");
        // the report tools read the error type from here
        validator
                .getSurefireReportsXmlFile("TEST-jira818.MessageThrowsTest.xml")
                .assertContainsText("type=\"jira818.MessageThrowsTest$BrokenMessageException\"");
        validator
                .getSurefireReportsXmlFile("TEST-jira818.LocalizedMessageThrowsTest.xml")
                .assertContainsText("type=\"jira818.LocalizedMessageThrowsTest$NoLocaleException\"");
    }

    @Test
    public void testErrorsReportedWithTrimmedStackTrace() throws VerificationException {
        OutputValidator validator = unpack("surefire-818-exception-message-throws", "-trimmed-trace")
                .setJUnitVersion(JUNIT_VERSION)
                .sysProp("trimStackTrace", "true")
                .maven()
                .withFailure()
                .executeTest()
                .assertTestSuiteResults(7, 6, 0, 0)
                .verifyTextInLog("Tests run: 7, Failures: 0, Errors: 6, Skipped: 0")
                .verifyTextNotInLog("There was a timeout in the fork");
        // the trimmed trace starts like the full one, so the report tools read the same error type
        validator
                .getSurefireReportsXmlFile("TEST-jira818.LocalizedMessageThrowsTest.xml")
                .assertContainsText("type=\"jira818.LocalizedMessageThrowsTest$NoLocaleException\"");
        validator
                .getSurefireReportsXmlFile("TEST-jira818.SelfThrowingTest.xml")
                .assertContainsText("type=\"jira818.SelfThrowingTest$SelfThrowingException\"");
    }
}
