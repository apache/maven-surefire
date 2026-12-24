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
import org.junit.jupiter.api.Timeout;

import static java.util.concurrent.TimeUnit.MINUTES;
import static org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD;

/**
 * With the TCP fork channel, a fork JVM that dies before it connects back to Maven (here because of a bad
 * argLine) must fail the build. It used to hang forever.
 */
public class TcpForkChannelBadArgLineIT extends SurefireJUnit4IntegrationTestCase {

    // Maven runs in its own JVM so a hang ends in this timeout instead of blocking the whole IT run
    @Test
    @Timeout(value = 2, unit = MINUTES, threadMode = SEPARATE_THREAD)
    public void failsWhenTheForkDiesBeforeConnecting() {
        unpack("/tcp-fork-channel-bad-argline")
                .setForkJvm()
                .maven()
                .withFailure()
                .executeTest()
                .verifyTextInLog("Unrecognized VM option 'ThisOptionDoesNotExist'")
                .verifyTextInLog("The forked VM exited with code 1 before connecting to Maven");
    }
}
