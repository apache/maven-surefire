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
import org.junit.jupiter.api.Test;

/**
 * Integration Test for #3702: an entry of {@code -Dtest} without a method runs the same tests, the {@code @Nested}
 * classes included, whether or not another entry names a method.
 */
public class Surefire3702NestedWithMethodEntriesIT extends SurefireJUnit4IntegrationTestCase {
    @Test
    void shouldRunNestedTestsOfClassNamedWithoutMethod() {
        OutputValidator validator = run("ATest,CTest#m1").verifyErrorFree(4);

        validator
                .getSurefireReportsXmlFile("TEST-issue3702.ATest.xml")
                .assertContainsText("name=\"plain\"")
                .assertContainsText("name=\"nested\"")
                .assertContainsText("name=\"deep\"");
        validator
                .getSurefireReportsXmlFile("TEST-issue3702.CTest.xml")
                .assertContainsText("name=\"m1\"")
                .assertNotContainsText("name=\"m2\"");
    }

    @Test
    void shouldRunNestedTestsWhenAMethodOfTheClassIsExcluded() {
        OutputValidator validator = run("ATest,!ATest#plain").verifyErrorFree(2);

        validator
                .getSurefireReportsXmlFile("TEST-issue3702.ATest.xml")
                .assertNotContainsText("name=\"plain\"")
                .assertContainsText("name=\"nested\"")
                .assertContainsText("name=\"deep\"");
    }

    @Test
    void shouldNotRunNestedTestsOfExcludedNestedClass() {
        OutputValidator validator = run("ATest,!ATest$Inner,CTest#m1").verifyErrorFree(2);

        validator
                .getSurefireReportsXmlFile("TEST-issue3702.ATest.xml")
                .assertContainsText("name=\"plain\"")
                .assertNotContainsText("name=\"nested\"")
                .assertNotContainsText("name=\"deep\"");
    }

    @Test
    void shouldNotRunNestedTestsOfClassNamedWithMethod() {
        run("ATest#plain,CTest#m1").verifyErrorFree(2);
    }

    @Test
    void shouldRunExplicitNestedClassMethodWhenItsEnclosingClassIsExcluded() {
        run("!ATest,ATest$Inner#nested").verifyErrorFree(1);
    }

    private OutputValidator run(String test) {
        return unpack("surefire-3702-nested-with-method-entries")
                .setTestToRun(test)
                .executeTest();
    }
}
