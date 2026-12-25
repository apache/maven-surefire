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
import org.apache.maven.surefire.its.fixture.SurefireLauncher;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assumptions.assumeFalse;

/**
 * SUREFIRE-569 Add support for scanning Dependencies for TestClasses
 *
 * @author Aslak Knutsen
 */
public class Surefire569RunTestFromDependencyJarsIT extends SurefireJUnit4IntegrationTestCase {

    @Test
    public void shouldScanAndRunTestsInDependencyJars() throws Exception {
        // rc-7 can't build the consumer POM when it-parent is only reachable through relativePath,
        // see https://github.com/apache/maven/issues/14385
        assumeFalse("4.0.0-rc-7".equals(System.getProperty("maven.version")), "broken on Maven 4.0.0-rc-7");
        SurefireLauncher launcher = unpack("surefire-569-RunTestFromDependencyJars");
        launcher.addGoal("test").addGoal("install");
        launcher.executeCurrentGoals();

        OutputValidator module1 = launcher.getSubProjectValidator("module1");
        module1.assertTestSuiteResults(1, 0, 0, 0);
    }
}
