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
import org.junit.jupiter.api.Test;

/**
 * A JUnit 4 only project turns on Vintage parallel classes in junit-platform.properties. ATest and BTest wait
 * for each other, so they only pass when both classes really run at the same time.
 */
public class JUnit4VintageParallelFromPropertiesIT extends SurefireJUnit4IntegrationTestCase {
    @Test
    void runsClassesInParallel() {
        unpack("junit4-vintage-parallel-from-properties").executeTest().verifyErrorFree(2);
    }
}
