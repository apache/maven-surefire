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
import org.junit.jupiter.api.Test;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * With {@code redirectTestOutputToFile}, the output file of a test class must be closed when the class is done,
 * not only at the end of the run. BTest runs after ATest in the same fork and waits for ATest's output on disk.
 */
public class ConsoleOutputFileClosedPerClassIT extends SurefireJUnit4IntegrationTestCase {

    @Test
    public void outputFileIsOnDiskWhenTheClassIsDone() {
        OutputValidator validator =
                unpack("/console-output-file-closed-per-class").executeTest().assertTestSuiteResults(2, 0, 0, 0);

        validator
                .getSurefireReportsFile("closedperclass.ATest-output.txt", UTF_8)
                .assertContainsText("hello from A")
                .assertNotContainsText("hello from B");
        validator
                .getSurefireReportsFile("closedperclass.BTest-output.txt", UTF_8)
                .assertContainsText("hello from B")
                .assertNotContainsText("hello from A");
    }
}
