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
package runorder.statistics;

import java.io.File;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Fails when the run order statistics file shows up while the tests still run.
 * With balanced order we don't know which class runs first, so both classes wait a while.
 */
final class StatisticsFileCheck {
    private StatisticsFileCheck() {}

    static void assertNotWrittenWithin(long millis) throws InterruptedException {
        File basedir = new File(System.getProperty("basedir"));
        long end = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < end) {
            String[] found = basedir.list((dir, name) -> name.startsWith(".surefire-"));
            if (found != null && found.length != 0) {
                fail("Statistics file written before the end of the run: " + found[0]);
            }
            Thread.sleep(100L);
        }
    }
}
