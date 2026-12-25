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
package paralleloutput;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Lets ATest and BTest print in a fixed order while they run at the same time.
 * The timeouts make the tests fail instead of hanging when the classes don't run in parallel.
 */
final class Steps {
    private static final CyclicBarrier BOTH = new CyclicBarrier(2);

    private static final CountDownLatch A_FINISHED = new CountDownLatch(1);

    private Steps() {}

    static void together() throws Exception {
        BOTH.await(30, TimeUnit.SECONDS);
    }

    static void aFinished() {
        A_FINISHED.countDown();
    }

    static void awaitAFinished() throws Exception {
        if (!A_FINISHED.await(30, TimeUnit.SECONDS)) {
            throw new TimeoutException("ATest did not finish");
        }
    }
}
