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

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

public class ATest {
    @Test
    public void a() throws Exception {
        System.out.println("out-A-1");
        System.err.println("err-A-1");
        Steps.together();
        // BTest prints its first lines now
        Steps.together();
        System.out.println("out-A-2");
    }

    @AfterAll
    public static void finished() {
        Steps.aFinished();
    }
}
