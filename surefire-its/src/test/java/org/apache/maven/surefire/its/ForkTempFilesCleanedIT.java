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

import java.io.File;

import org.apache.maven.surefire.its.fixture.OutputValidator;
import org.apache.maven.surefire.its.fixture.SurefireJUnit4IntegrationTestCase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.arrayWithSize;

/**
 * With {@code reuseForks=false} each test class gets its own fork. Each fork's booter properties, system properties
 * and booter jar must be deleted when the fork ends, so they don't pile up in the fork temp dir.
 * ATest, BTest and CTest run one after the other and fail when they find files of an earlier fork.
 */
public class ForkTempFilesCleanedIT extends SurefireJUnit4IntegrationTestCase {

    @Test
    public void deletesTheFilesOfEachFinishedFork() {
        unpack("/fork-temp-files-cleaned").executeTest().assertTestSuiteResults(3, 0, 0, 0);
    }

    // with -X the fork files are kept for debugging; on Windows the temp dir is not under target
    @Test
    @DisabledOnOs(OS.WINDOWS)
    public void keepsTheFilesWithDebugLogging() {
        OutputValidator validator = unpack("/fork-temp-files-cleaned", "-debug")
                .debugLogging()
                .addGoal("-DcheckForkFiles=false")
                .executeTest()
                .assertTestSuiteResults(3, 0, 0, 0);
        File tempDir = validator.getSubFile("target/surefire");
        String[] booterJars = tempDir.list((dir, name) -> name.startsWith("surefirebooter") && name.endsWith(".jar"));
        assertThat(booterJars, arrayWithSize(3));
    }
}
