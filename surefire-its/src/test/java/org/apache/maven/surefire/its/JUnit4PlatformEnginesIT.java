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

import java.util.ArrayList;
import java.util.List;

import org.apache.maven.surefire.its.fixture.OutputValidator;
import org.apache.maven.surefire.its.fixture.SurefireJUnit4IntegrationTestCase;
import org.apache.maven.surefire.its.fixture.VerificationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.apache.maven.surefire.its.fixture.IsRegex.regex;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.util.Sets.set;
import static org.hamcrest.CoreMatchers.allOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.startsWith;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.matchesRegex;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/**
 *
 */
@SuppressWarnings("checkstyle:magicnumber")
public class JUnit4PlatformEnginesIT extends SurefireJUnit4IntegrationTestCase {
    // This must correspond to the Surefire version uses for testing
    private static final String XML_TESTSUITE_FRAGMENT =
            "<testsuite xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xsi:noNamespaceSchemaLocation="
                    + "\"https://maven.apache.org/surefire/maven-surefire-plugin/xsd/surefire-test-report.xsd\" "
                    + "version=\"3.0\" name=\"&lt;&lt; ✨ &gt;&gt;\"";

    static Iterable<Object[]> artifactVersions() {
        List<Object[]> args = new ArrayList<>();
        args.add(new Object[] {"1.8.2", "5.8.2", "1.2.0", "1.1.2"});
        args.add(new Object[] {"1.9.1", "5.9.1", "1.2.0", "1.1.2"});
        args.add(new Object[] {"1.10.2", "5.10.2", "1.3.0", "1.1.2"});
        args.add(new Object[] {"1.13.4", "5.13.4", "1.3.0", "1.1.2"});
        return args;
    }

    @Test
    void testToRegex() {
        String regex = toRegex(".[]()*");
        assertThat(regex).isEqualTo("\\.\\[\\]\\(\\).*");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("artifactVersions")
    void platform(String platform, String jupiter, String opentest, String apiguardian) throws VerificationException {
        OutputValidator validator = unpack("junit-platform", '-' + platform)
                .sysProp("jupiter.version", jupiter)
                .debugLogging()
                .executeTest()
                .verifyErrorFree(1);

        List<String> lines = validator.loadLogLines(startsWith("[DEBUG] test(compact) classpath"));

        assertThat(lines).hasSize(1);

        String line = lines.get(0);

        assertThat(
                set(line),
                allOf(
                        regex(toRegex("*[DEBUG] test(compact) classpath:*")),
                        regex(toRegex("*  test-classes*")),
                        regex(toRegex("*  classes*")),
                        regex(toRegex("*junit-jupiter-engine-" + jupiter + ".jar*")),
                        regex(toRegex("*apiguardian-api-" + apiguardian + ".jar*")),
                        regex(toRegex("*junit-platform-engine-" + platform + ".jar*")),
                        regex(toRegex("*junit-platform-commons-" + platform + ".jar*")),
                        regex(toRegex("*opentest4j-" + opentest + ".jar*")),
                        regex(toRegex("*junit-jupiter-api-" + jupiter + ".jar*"))));

        lines = validator.loadLogLines(startsWith("[DEBUG] provider(compact) classpath"));

        assertThat(lines).hasSize(1);

        line = lines.get(0);

        assertThat(
                set(line),
                allOf(
                        regex(toRegex("*[DEBUG] provider(compact) classpath:*")),
                        regex(toRegex("*surefire-junit-platform-*.jar*")),
                        regex(toRegex("*surefire-api-*.jar*")),
                        regex(toRegex("*surefire-logger-api-*.jar*")),
                        regex(toRegex("*common-java5-*.jar*")),
                        regex(toRegex("*junit-platform-launcher-" + platform + ".jar*"))));

        lines = validator.loadLogLines(startsWith("[DEBUG] boot(compact) classpath"));

        assertThat(lines).hasSize(1);

        line = lines.get(0);

        assertThat(
                set(line),
                allOf(
                        regex(toRegex("*[DEBUG] boot(compact) classpath:*")),
                        regex(toRegex("*surefire-booter-*.jar*")),
                        regex(toRegex("*surefire-api-*.jar*")),
                        regex(toRegex("*surefire-logger-api-*.jar*")),
                        regex(toRegex("*  test-classes*")),
                        regex(toRegex("*  classes*")),
                        regex(toRegex("*junit-jupiter-engine-" + jupiter + ".jar*")),
                        regex(toRegex("*apiguardian-api-" + apiguardian + ".jar*")),
                        regex(toRegex("*junit-platform-engine-" + platform + ".jar*")),
                        regex(toRegex("*junit-platform-commons-" + platform + ".jar*")),
                        regex(toRegex("*opentest4j-" + opentest + ".jar*")),
                        regex(toRegex("*junit-jupiter-api-" + jupiter + ".jar*")),
                        regex(toRegex("*surefire-junit-platform-*.jar*")),
                        regex(toRegex("*junit-platform-launcher-" + platform + ".jar*"))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("artifactVersions")
    void testJupiterEngine(String platform, String jupiter, String opentest, String apiguardian) {
        unpack("junit-platform-engine-jupiter", "-" + jupiter)
                .setTestToRun("Basic*Test")
                .sysProp("junit5.version", jupiter)
                .executeTest()
                .verifyErrorFree(5);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("artifactVersions")
    void failingBeforeAllMethod(String platform, String jupiter, String opentest, String apiguardian) {
        OutputValidator validator = unpack("surefire-1688", "-" + jupiter)
                .setTestToRun("FailingBeforeAllJupiterTest")
                .sysProp("junit5.version", jupiter)
                .maven()
                .withFailure()
                .executeTest()
                .verifyTextInLog("oneTimeSetUp() failed")
                .assertTestSuiteResults(1, 0, 1, 0);

        validator
                .getSurefireReportsFile("jira1688.FailingBeforeAllJupiterTest.txt", UTF_8)
                .assertContainsText("oneTimeSetUp() failed");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("artifactVersions")
    void errorInBeforeAllMethod(String platform, String jupiter, String opentest, String apiguardian) {
        OutputValidator validator = unpack("surefire-1741", "-" + jupiter)
                .setTestToRun("ErrorInBeforeAllJupiterTest")
                .sysProp("junit5.version", jupiter)
                .maven()
                .withFailure()
                .executeTest()
                .verifyTextInLog("oneTimeSetUp() encountered an error")
                .assertTestSuiteResults(1, 1, 0, 0);

        validator
                .getSurefireReportsFile("jira1741.ErrorInBeforeAllJupiterTest.txt", UTF_8)
                .assertContainsText("oneTimeSetUp() encountered an error");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("artifactVersions")
    void testJupiterEngineWithErrorInParameterizedSource(
            String platform, String jupiter, String opentest, String apiguardian) {
        OutputValidator validator = unpack("surefire-1741", "-" + jupiter)
                .setTestToRun("ErrorInParameterizedSourceJupiterTest")
                .sysProp("junit5.version", jupiter)
                .maven()
                .withFailure()
                .executeTest()
                .verifyTextInLog("args() method source encountered an error")
                .assertTestSuiteResults(1, 1, 0, 0);

        validator
                .getSurefireReportsFile("jira1741.ErrorInParameterizedSourceJupiterTest.txt", UTF_8)
                .assertContainsText("args() method source encountered an error");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("artifactVersions")
    void testJupiterEngineWithFailureInParameterizedSource(
            String platform, String jupiter, String opentest, String apiguardian) {
        OutputValidator validator = unpack("surefire-1741", "-" + jupiter)
                .setTestToRun("FailureInParameterizedSourceJupiterTest")
                .sysProp("junit5.version", jupiter)
                .maven()
                .withFailure()
                .executeTest()
                .verifyTextInLog("args() method source failed")
                .assertTestSuiteResults(1, 0, 1, 0);

        validator
                .getSurefireReportsFile("jira1741.FailureInParameterizedSourceJupiterTest.txt", UTF_8)
                .assertContainsText("args() method source failed");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("artifactVersions")
    void testJupiterEngineWithErrorInTestFactory(String platform, String jupiter, String opentest, String apiguardian) {
        OutputValidator validator = unpack("surefire-1727", "-" + jupiter)
                .setTestToRun("ErrorInTestFactoryJupiterTest")
                .sysProp("junit5.version", jupiter)
                .maven()
                .withFailure()
                .executeTest()
                .verifyTextInLog("Encountered error in TestFactory testFactory()")
                .assertTestSuiteResults(1, 1, 0, 0);

        validator
                .getSurefireReportsFile("jira1727.ErrorInTestFactoryJupiterTest.txt", UTF_8)
                .assertContainsText("Encountered error in TestFactory testFactory()");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("artifactVersions")
    void testJupiterEngineWithFailureInTestFactory(
            String platform, String jupiter, String opentest, String apiguardian) {
        OutputValidator validator = unpack("surefire-1727", "-" + jupiter)
                .setTestToRun("FailureInTestFactoryJupiterTest")
                .sysProp("junit5.version", jupiter)
                .maven()
                .withFailure()
                .executeTest()
                .verifyTextInLog("Encountered failure in TestFactory testFactory()")
                .assertTestSuiteResults(1, 0, 1, 0);

        validator
                .getSurefireReportsFile("jira1727.FailureInTestFactoryJupiterTest.txt", UTF_8)
                .assertContainsText("Encountered failure in TestFactory testFactory()");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("artifactVersions")
    void testJupiterEngineWithErrorInTestTemplateProvider(
            String platform, String jupiter, String opentest, String apiguardian) {
        OutputValidator validator = unpack("surefire-1727", "-" + jupiter)
                .setTestToRun("ErrorInTestTemplateProviderTest")
                .sysProp("junit5.version", jupiter)
                .maven()
                .withFailure()
                .executeTest()
                .verifyTextInLog("Encountered error in TestTemplate provideTestTemplateInvocationContexts()")
                .assertTestSuiteResults(1, 1, 0, 0);

        validator
                .getSurefireReportsFile("jira1727.ErrorInTestTemplateProviderTest.txt", UTF_8)
                .assertContainsText("Encountered error in TestTemplate provideTestTemplateInvocationContexts()");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("artifactVersions")
    void testJupiterEngineWithFailureInTestTemplateProvider(
            String platform, String jupiter, String opentest, String apiguardian) {
        OutputValidator validator = unpack("surefire-1727", "-" + jupiter)
                .setTestToRun("FailureInTestTemplateProviderTest")
                .sysProp("junit5.version", jupiter)
                .maven()
                .withFailure()
                .executeTest()
                .verifyTextInLog("Encountered failure in TestTemplate provideTestTemplateInvocationContexts()")
                .assertTestSuiteResults(1, 0, 1, 0);

        validator
                .getSurefireReportsFile("jira1727.FailureInTestTemplateProviderTest.txt", UTF_8)
                .assertContainsText("Encountered failure in TestTemplate provideTestTemplateInvocationContexts()");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("artifactVersions")
    void testJupiterEngineWithTestTemplateNotClassifiedAsFlake(
            String platform, String jupiter, String opentest, String apiguardian) {
        unpack("junit5-testtemplate-bug", "-" + jupiter)
                .setTestToRun("FieldSettingTest")
                .sysProp("junit5.version", jupiter)
                .maven()
                .withFailure()
                .executeTest()
                .verifyTextInLog("AssertionFailedError")
                .assertTestSuiteResults(2, 0, 1, 0, 0);

        unpack("junit5-testtemplate-bug", "-" + jupiter)
                .debugLogging()
                .setTestToRun("FieldSettingTest")
                .sysProp("junit5.version", jupiter)
                // The tests are failing deterministically, so rerunning them should not change the result
                .sysProp("surefire.rerunFailingTestsCount", "1")
                .maven()
                .withFailure()
                .executeTest()
                .verifyTextInLog("AssertionFailedError")
                .assertTestSuiteResults(2, 0, 1, 0, 0);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("artifactVersions")
    void testJupiterEngineWithParameterizedTestsNotClassifiedAsFlake(
            String platform, String jupiter, String opentest, String apiguardian) {
        unpack("junit5-testtemplate-bug", "-" + jupiter)
                .debugLogging()
                .setTestToRun("ParamsContextTest")
                .sysProp("junit5.version", jupiter)
                // The tests are failing deterministically, so rerunning them should not change the result
                .sysProp("surefire.rerunFailingTestsCount", "1")
                .maven()
                .withFailure()
                .executeTest()
                .verifyTextInLog("AssertionFailedError")
                .assertTestSuiteResults(2, 0, 1, 0, 0);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("artifactVersions")
    void testJupiterEngineWithAssertionsFailNoParameters(
            String platform, String jupiter, String opentest, String apiguardian) {
        // `Assertions.fail()` not supported until 5.2.0
        assumeFalse(jupiter.equals("5.0.3"));
        assumeFalse(jupiter.equals("5.1.1"));

        OutputValidator validator = unpack("surefire-1748-fail-no-parameters", "-" + jupiter)
                .setTestToRun("AssertionsFailNoParametersJupiterTest")
                .sysProp("junit5.version", jupiter)
                .maven()
                .withFailure()
                .executeTest()
                .verifyTextInLog("AssertionsFailNoParametersJupiterTest.doTest")
                .assertTestSuiteResults(1, 0, 1, 0);

        validator
                .getSurefireReportsFile("jira1748.AssertionsFailNoParametersJupiterTest.txt", UTF_8)
                .assertContainsText(
                        "jira1748.AssertionsFailNoParametersJupiterTest.doTest(AssertionsFailNoParametersJupiterTest.java");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("artifactVersions")
    void testJupiterEngineWithAssertionsFailEmptyStringParameters(
            String platform, String jupiter, String opentest, String apiguardian) {
        OutputValidator validator = unpack("surefire-1748", "-" + jupiter)
                .setTestToRun("AssertionsFailEmptyStringParameterJupiterTest")
                .sysProp("junit5.version", jupiter)
                .maven()
                .withFailure()
                .executeTest()
                .verifyTextInLog("AssertionsFailEmptyStringParameterJupiterTest.doTest")
                .assertTestSuiteResults(1, 0, 1, 0);

        validator
                .getSurefireReportsFile("jira1748.AssertionsFailEmptyStringParameterJupiterTest.txt", UTF_8)
                .assertContainsText(
                        "AssertionsFailEmptyStringParameterJupiterTest.doTest(AssertionsFailEmptyStringParameterJupiterTest");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("artifactVersions")
    void testJupiterEngineWithAssertionsFailMessage(
            String platform, String jupiter, String opentest, String apiguardian) {
        OutputValidator validator = unpack("surefire-1857-assertion-message", "-" + jupiter)
                .setTestToRun("AssertionFailureMessageTest")
                .sysProp("junit5.version", jupiter)
                .maven()
                .withFailure()
                .executeTest()
                .verifyTextInLog("AssertionFailureMessageTest.failedTest")
                .assertTestSuiteResults(1, 0, 1, 0);

        validator
                .getSurefireReportsFile("TEST-jira1857.AssertionFailureMessageTest.xml", UTF_8)
                .assertContainsText("message=\"fail_message\"");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("artifactVersions")
    void testJupiterEngineWithExceptionMessage(String platform, String jupiter, String opentest, String apiguardian) {
        OutputValidator validator = unpack("surefire-1857-exception-message", "-" + jupiter)
                .setTestToRun("ExceptionMessageTest")
                .sysProp("junit5.version", jupiter)
                .maven()
                .withFailure()
                .executeTest()
                .verifyTextInLog("ExceptionMessageTest.errorTest")
                .assertTestSuiteResults(1, 1, 0, 0);

        validator
                .getSurefireReportsFile("TEST-jira1857.ExceptionMessageTest.xml", UTF_8)
                .assertContainsText("message=\"error_message\"");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("artifactVersions")
    void testJupiterEngineWithDisplayNames(String platform, String jupiter, String opentest, String apiguardian)
            throws VerificationException {
        OutputValidator validator = unpack("junit-platform-engine-jupiter", "-" + jupiter)
                .sysProp("junit5.version", jupiter)
                .executeTest()
                .verifyErrorFree(7);

        validator
                .getSurefireReportsFile("junitplatformenginejupiter.DisplayNameTest.txt", UTF_8)
                .assertContainsText("<< ✨ >>");

        validator
                .getSurefireReportsFile("junitplatformenginejupiter.DisplayNameTest.txt", UTF_8)
                .assertContainsText("Test set: << ✨ >>");

        validator
                .getSurefireReportsFile("junitplatformenginejupiter.DisplayNameTest.txt", UTF_8)
                .assertContainsText(" -- in << ✨ >>");

        validator
                .getSurefireReportsFile("junitplatformenginejupiter.DisplayNameTest-output.txt", UTF_8)
                .assertContainsText("<< ✨ >>");

        validator
                .getSurefireReportsFile("junitplatformenginejupiter.DisplayNameTest-output.txt", UTF_8)
                .assertContainsText("73$71 ✔");

        validator
                .getSurefireReportsFile("junitplatformenginejupiter.DisplayNameTest-output.txt", UTF_8)
                .assertContainsText("73$72 ✔");

        validator
                .getSurefireReportsFile("TEST-junitplatformenginejupiter.DisplayNameTest.xml", UTF_8)
                .assertContainsText("testcase name=\"73$71 ✔\" classname=\"&lt;&lt; ✨ &gt;&gt;\"")
                .assertContainsText("testcase name=\"73$72 ✔\" classname=\"&lt;&lt; ✨ &gt;&gt;\"")
                .assertContainsText(XML_TESTSUITE_FRAGMENT);

        validator
                .getSurefireReportsFile("TEST-junitplatformenginejupiter.BasicJupiterTest.xml", UTF_8)
                .assertContainsText("<testcase name=\"test(TestInfo)\" "
                        + "classname=\"junitplatformenginejupiter.BasicJupiterTest\"")
                .assertContainsText("<testcase name=\"add(int, int, int) 0 + 1 = 1\" "
                        + "classname=\"junitplatformenginejupiter.BasicJupiterTest\"")
                .assertContainsText("<testcase name=\"add(int, int, int) 1 + 2 = 3\" "
                        + "classname=\"junitplatformenginejupiter.BasicJupiterTest\"")
                .assertContainsText("<testcase name=\"add(int, int, int) 49 + 51 = 100\" "
                        + "classname=\"junitplatformenginejupiter.BasicJupiterTest\"")
                .assertContainsText("<testcase name=\"add(int, int, int) 1 + 100 = 101\" "
                        + "classname=\"junitplatformenginejupiter.BasicJupiterTest\"");

        validator
                .assertThatLogLine(matchesRegex(".*Running junitplatformenginejupiter.BasicJupiterTest$"), is(1))
                .assertThatLogLine(matchesRegex(".*Tests run.* junitplatformenginejupiter.BasicJupiterTest$"), is(1))
                .assertThatLogLine(matchesRegex(".*Running << . >>$"), is(1))
                .assertThatLogLine(matchesRegex(".*Tests run.* << . >>$"), is(1));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("artifactVersions")
    void testTags(String platform, String jupiter, String opentest, String apiguardian) {
        // [don't & !forced] not supported in 5.0.3 as it seems
        // PreconditionViolationException: Tag name [don't & !forced] must be syntactically valid
        assumeFalse(jupiter.equals("5.0.3"));

        unpack("junit-platform-tags", "-" + jupiter)
                .sysProp("junit5.version", jupiter)
                .executeTest()
                .verifyErrorFree(2);
    }

    private static String toRegex(String text) {
        return text.replaceAll("\\.", "\\\\.")
                .replaceAll("\\[", "\\\\[")
                .replaceAll("]", "\\\\]")
                .replaceAll("\\(", "\\\\(")
                .replaceAll("\\)", "\\\\)")
                .replaceAll("\\*", ".*");
    }
}
