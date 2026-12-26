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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Custom excludes replace the default one, so {@code @Nested} classes are scanned too. They must run only with their
 * outer class: another fork running them again would overwrite the report of the outer class. A static member class
 * isn't run by its outer class, so it must still run.
 */
public class NestedClassesWithCustomExcludesIT extends SurefireJUnit4IntegrationTestCase {

    @Test
    void oneForkForAllClasses() throws Exception {
        runsEachTestOnce(unpack("junit5-nested-custom-excludes").forkOnce());
    }

    @Test
    void oneForkPerClass() throws Exception {
        runsEachTestOnce(unpack("junit5-nested-custom-excludes").forkAlways());
    }

    @Test
    void twoReusedForks() throws Exception {
        runsEachTestOnce(unpack("junit5-nested-custom-excludes").forkPerThread(2));
    }

    private static void runsEachTestOnce(SurefireLauncher launcher) throws Exception {
        OutputValidator validator = launcher.executeTest();
        validator.verifyErrorFree(5);
        // the reports can look complete although the tests ran twice
        assertThat(validator.loadLogLines())
                .filteredOn(line -> line.contains("Tests run: 5, Failures: 0, Errors: 0, Skipped: 0"))
                .hasSize(1);
    }
}
