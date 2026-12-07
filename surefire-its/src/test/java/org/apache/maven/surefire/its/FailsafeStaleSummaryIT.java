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
 * Builds a project twice without {@code clean}. The second build must not pick up a failsafe summary the first one
 * left behind, unless {@code runLastFailed} had nothing to rerun for that execution. The main project has two
 * {@code integration-test} executions, FooIT and BarIT, each with its own summary file, and BarIT fails with
 * {@code -DfailIt=true}.
 */
public class FailsafeStaleSummaryIT extends SurefireJUnit4IntegrationTestCase {

    @Test
    public void secondExecutionDoesNotMergeThePreviousBuild() {
        SurefireLauncher launcher = unpack("/failsafe-stale-summary");
        failBarIT(launcher);

        launcher.reset();
        launcher.setLogFileName("log-second.txt")
                .maven()
                .skipClean()
                .executeVerify()
                .assertIntegrationTestSuiteResults(2, 0, 0, 0)
                .getTargetFile("failsafe-reports/failsafe-summary-bar.xml")
                .assertContainsText("<completed>1</completed>")
                .assertContainsText("<failures>0</failures>");
    }

    @Test
    public void noTestsSelected() {
        SurefireLauncher launcher = unpack("/failsafe-stale-summary");
        failBarIT(launcher);

        launcher.reset();
        launcher.setLogFileName("log-no-tests.txt")
                .addGoal("-Dit.test=NoSuchIT")
                .addGoal("-Dfailsafe.failIfNoSpecifiedTests=false")
                .maven()
                .skipClean()
                .executeVerify()
                .verifyTextInLog("No tests to run.")
                .getTargetFile("failsafe-reports/failsafe-summary-bar.xml")
                .assertFileNotExists();
    }

    /**
     * The same test in two executions with different system properties, sharing the reports directory. With
     * {@code runLastFailed}, the first execution reruns the failed test and passes, so the second one finds nothing
     * to run. Its summary still holds the failure and must fail the build.
     */
    @Test
    public void runLastFailedKeepsTheSummaryOfAnExecutionWithNothingToRun() {
        SurefireLauncher launcher = unpack("/failsafe-run-last-failed-shared-reports");
        launcher.setLogFileName("log-first.txt")
                .addGoal("-Dmaven.test.failure.ignore=true")
                .executeVerify()
                .getTargetFile("failsafe-reports/failsafe-summary-no-bevels.xml")
                .assertContainsText("<failures>1</failures>");

        launcher.reset();
        launcher.setLogFileName("log-last-failed.txt")
                .addGoal("-Dfailsafe.runLastFailed=true")
                .maven()
                .skipClean()
                .withFailure()
                .executeVerify()
                .verifyTextInLog("Running only what went wrong last time: 1 failed test(s).")
                .verifyTextInLog("No failed or unfinished tests found in")
                .verifyTextInLog("There are test failures.")
                .getTargetFile("failsafe-reports/failsafe-summary-no-bevels.xml")
                .assertContainsText("<failures>1</failures>");
    }

    @Test
    public void deletedSummaryFailsVerification() {
        unpack("/failsafe-stale-summary")
                .addGoal("-DfailIt=true")
                .addGoal("-DdeleteSummary=true")
                .maven()
                .withFailure()
                .executeVerify()
                .verifyTextInLog("Failsafe summary file written in this build is missing");
    }

    private static void failBarIT(SurefireLauncher launcher) {
        launcher.setLogFileName("log-first.txt")
                .addGoal("-DfailIt=true")
                .addGoal("-Dmaven.test.failure.ignore=true")
                .executeVerify()
                .assertIntegrationTestSuiteResults(2, 0, 1, 0)
                .getTargetFile("failsafe-reports/failsafe-summary-bar.xml")
                .assertContainsText("<failures>1</failures>");
    }
}
