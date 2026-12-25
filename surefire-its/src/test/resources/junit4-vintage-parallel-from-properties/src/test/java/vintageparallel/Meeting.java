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
package vintageparallel;

import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;

/**
 * ATest and BTest both wait here, so they only get through when the two classes run at the same time.
 */
public final class Meeting {
    private static final CyclicBarrier BARRIER = new CyclicBarrier(2);

    private Meeting() {}

    public static void meet(String who) throws Exception {
        System.out.println(who + " waiting on thread " + Thread.currentThread().getName());
        BARRIER.await(30, TimeUnit.SECONDS);
    }
}
