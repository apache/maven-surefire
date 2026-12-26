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
package org.apache.maven.surefire.api.suite;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Kristian Rosenvold
 */
public class RunResultTest {

    @Test
    public void testEmptySummaryShouldBeErrorFree() {
        RunResult summary = RunResult.noTestsRun();
        assertTrue(summary.isErrorFree());
    }

    @SuppressWarnings("checkstyle:magicnumber")
    @Test
    public void testFailuresInFirstRun() {
        RunResult resultOne = new RunResult(10, 1, 3, 2);
        RunResult resultTwo = new RunResult(20, 0, 0, 0);
        assertFalse(resultOne.aggregate(resultTwo).isErrorFree());
    }

    @SuppressWarnings("checkstyle:magicnumber")
    @Test
    public void testFlakesArePreservedOnTimeoutAndFailure() {
        RunResult result = new RunResult(5, 0, 1, 2, 3);

        assertEquals(3, RunResult.timeout(result).getFlakes());
        assertEquals(3, RunResult.failure(result, new Exception("boom")).getFlakes());
    }
}
