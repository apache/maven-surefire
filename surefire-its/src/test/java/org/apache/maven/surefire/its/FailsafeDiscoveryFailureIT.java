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

import org.apache.maven.surefire.its.fixture.SurefireJUnit4IntegrationTestCase;
import org.apache.maven.surefire.its.fixture.SurefireLauncher;
import org.junit.jupiter.api.Test;

/**
 * With several forks, or a new fork for each test class, Maven lists the tests in its own JVM. If that fails,
 * {@code post-integration-test} must still run and {@code verify} must fail the build.
 */
public class FailsafeDiscoveryFailureIT extends SurefireJUnit4IntegrationTestCase {

    @Test
    public void severalForks() {
        assertPostIntegrationTestRuns(unpack("/failsafe-discovery-failure").forkPerThread(2));
    }

    @Test
    public void newForkForEachTestClass() {
        assertPostIntegrationTestRuns(unpack("/failsafe-discovery-failure").forkAlways());
    }

    private static void assertPostIntegrationTestRuns(SurefireLauncher launcher) {
        launcher.maven()
                .withFailure()
                .executeVerify()
                .verifyTextInLog("(stop-server)")
                .verifyTextInLog("Unable to list the tests to run")
                .verifyTextInLog("no database configured")
                .getTargetFile("failsafe-reports/failsafe-summary.xml")
                .assertContainsText("no database configured");
    }
}
