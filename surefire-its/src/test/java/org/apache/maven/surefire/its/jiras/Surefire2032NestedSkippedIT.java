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

import javax.xml.transform.Source;

import org.apache.maven.surefire.its.fixture.OutputValidator;
import org.apache.maven.surefire.its.fixture.SurefireJUnit4IntegrationTestCase;
import org.apache.maven.surefire.its.fixture.TestFile;
import org.hamcrest.MatcherAssert;
import org.hamcrest.collection.IsIterableWithSize;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Node;
import org.xmlunit.builder.Input;
import org.xmlunit.xpath.JAXPXPathEngine;

import static org.hamcrest.MatcherAssert.assertThat;

/**
 * Integration Test for SUREFIRE-2032
 */
@SuppressWarnings("checkstyle:magicnumber")
public class Surefire2032NestedSkippedIT extends SurefireJUnit4IntegrationTestCase {
    @Test
    public void testXmlReport() {
        OutputValidator validator =
                unpack("surefire-2032-nested-test-class-skipped").executeTest().assertTestSuiteResults(4, 0, 0, 2);

        TestFile xmlReportFile = validator.getSurefireReportsXmlFile("TEST-jira2032.DisabledNestedTest.xml");
        xmlReportFile.assertFileExists();

        Source source = Input.fromFile(xmlReportFile.getFile()).build();

        Iterable<Node> ite = new JAXPXPathEngine().selectNodes("//testcase", source);
        MatcherAssert.assertThat(ite, IsIterableWithSize.iterableWithSize(4));

        ite = new JAXPXPathEngine()
                .selectNodes(
                        "//testcase[@name='test1' and @classname='jira2032.DisabledNestedTest$OrangeTaggedDisabledTest']",
                        source);
        assertThat(ite, IsIterableWithSize.iterableWithSize(1));

        ite = new JAXPXPathEngine()
                .selectNodes(
                        "//testcase[@name='test2' and @classname='jira2032.DisabledNestedTest$OrangeTaggedDisabledTest']",
                        source);
        assertThat(ite, IsIterableWithSize.iterableWithSize(1));

        ite = new JAXPXPathEngine()
                .selectNodes(
                        "//testcase[@name='test1' and @classname='jira2032.DisabledNestedTest$OrangeTaggedDisabledTest']/skipped[@message='class jira2032.DisabledNestedTest$OrangeTaggedDisabledTest is @Disabled']",
                        source);
        assertThat(ite, IsIterableWithSize.iterableWithSize(1));

        ite = new JAXPXPathEngine()
                .selectNodes(
                        "//testcase[@name='test2' and @classname='jira2032.DisabledNestedTest$OrangeTaggedDisabledTest']/skipped[@message='class jira2032.DisabledNestedTest$OrangeTaggedDisabledTest is @Disabled']",
                        source);
        assertThat(ite, IsIterableWithSize.iterableWithSize(1));

        ite = new JAXPXPathEngine()
                .selectNodes(
                        "//testcase[@name='test1' and @classname='jira2032.DisabledNestedTest$RedTaggedEnabledTest']",
                        source);
        assertThat(ite, IsIterableWithSize.iterableWithSize(1));

        ite = new JAXPXPathEngine()
                .selectNodes(
                        "//testcase[@name='test2' and @classname='jira2032.DisabledNestedTest$RedTaggedEnabledTest']",
                        source);
        assertThat(ite, IsIterableWithSize.iterableWithSize(1));
    }

    /**
     * A disabled class reports the tests of its nested classes one by one, and a parameterized test whose
     * arguments source hits an assumption counts as skipped, once, even when the class's {@code @AfterAll}
     * hits an assumption too. A method of a nested class with the same signature as one in the outer class
     * counts on its own.
     */
    @Test
    public void testDeeperNestingAndAbortedArgumentsSource() {
        OutputValidator validator =
                unpack("junit5-skipped-nested-and-aborted").executeTest().assertTestSuiteResults(10, 0, 0, 10);
        validator.verifyTextInLog("Tests run: 10, Failures: 0, Errors: 0, Skipped: 10");

        TestFile disabledReport = validator.getSurefireReportsXmlFile("TEST-skippedcount.DisabledOuterTest.xml");
        disabledReport.assertFileExists();
        Source source = Input.fromFile(disabledReport.getFile()).build();
        JAXPXPathEngine xpath = new JAXPXPathEngine();

        assertThat(xpath.selectNodes("//testcase", source), IsIterableWithSize.iterableWithSize(3));
        assertThat(xpath.selectNodes("//testcase[@name='']", source), IsIterableWithSize.iterableWithSize(0));
        assertThat(
                xpath.selectNodes(
                        "//testcase[@name='a' and @classname='skippedcount.DisabledOuterTest']/skipped", source),
                IsIterableWithSize.iterableWithSize(1));
        assertThat(
                xpath.selectNodes(
                        "//testcase[@name='b1' and @classname='skippedcount.DisabledOuterTest$Inner']/skipped", source),
                IsIterableWithSize.iterableWithSize(1));
        assertThat(
                xpath.selectNodes(
                        "//testcase[@name='b2' and @classname='skippedcount.DisabledOuterTest$Inner']/skipped", source),
                IsIterableWithSize.iterableWithSize(1));

        TestFile abortedReport = validator.getSurefireReportsXmlFile("TEST-skippedcount.AbortedSourceTest.xml");
        abortedReport.assertFileExists();
        abortedReport.assertContainsText("Assumption failed: no data");
        source = Input.fromFile(abortedReport.getFile()).build();
        assertThat(
                xpath.selectNodes("//testcase[@name='p(int)']/skipped", source),
                IsIterableWithSize.iterableWithSize(1));

        assertOnlyParameterizedTestSkipped(validator, "skippedcount.AbortedSourceAndAfterAllTest", "");
        assertOnlyParameterizedTestSkipped(validator, "skippedcount.NestedAbortedSourceAndAfterAllTest", "$Inner");
        assertOnlyParameterizedTestSkipped(validator, "skippedcount.AbortedSameSignatureTest", "", "$Inner");
        assertOnlyParameterizedTestSkipped(validator, "skippedcount.DisabledSameSignatureTest", "", "$Inner");
    }

    private static void assertOnlyParameterizedTestSkipped(
            OutputValidator validator, String testClass, String... nestedSuffixes) {
        TestFile report = validator.getSurefireReportsXmlFile("TEST-" + testClass + ".xml");
        report.assertFileExists();
        Source source = Input.fromFile(report.getFile()).build();
        JAXPXPathEngine xpath = new JAXPXPathEngine();
        int expected = nestedSuffixes.length;
        assertThat(
                xpath.selectNodes("//testsuite[@tests='" + expected + "' and @skipped='" + expected + "']", source),
                IsIterableWithSize.iterableWithSize(1));
        assertThat(xpath.selectNodes("//testcase", source), IsIterableWithSize.iterableWithSize(expected));
        for (String nestedSuffix : nestedSuffixes) {
            assertThat(
                    xpath.selectNodes(
                            "//testcase[@name='p(int)' and @classname='" + testClass + nestedSuffix + "']/skipped",
                            source),
                    IsIterableWithSize.iterableWithSize(1));
        }
    }
}
