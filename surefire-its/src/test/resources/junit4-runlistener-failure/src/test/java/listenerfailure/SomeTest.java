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
package listenerfailure;

import org.junit.After;
import org.junit.FixMethodOrder;
import org.junit.Ignore;
import org.junit.Test;
import org.junit.runners.MethodSorters;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class SomeTest {

    private boolean failInAfter;

    @Test
    public void assumptionFails() {
        assumeTrue("not this time", false);
    }

    @Test
    public void fails() {
        fail("boom");
    }

    @Test
    public void failsInBodyAndAfter() {
        failInAfter = true;
        fail("body failed");
    }

    @After
    public void tearDown() {
        if (failInAfter) {
            throw new IllegalStateException("after failed");
        }
    }

    @Ignore
    @Test
    public void ignored() {}

    @Test
    public void passes() {
        assertEquals(2, 1 + 1);
    }
}
