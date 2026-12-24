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
package closedperclass;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Test;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;

public class BTest {
    private static final Path A_OUTPUT = Paths.get("target", "surefire-reports", "closedperclass.ATest-output.txt");

    @Test
    public void seesTheOutputOfATestOnDisk() {
        // ATest is done, so its output file should be complete on disk by now
        await("output of ATest in " + A_OUTPUT.toAbsolutePath())
                .atMost(30, SECONDS)
                .until(BTest::readOutputOfA, containsString("hello from A"));
        System.out.println("hello from B");
    }

    private static String readOutputOfA() throws IOException {
        return Files.exists(A_OUTPUT) ? new String(Files.readAllBytes(A_OUTPUT), UTF_8) : "";
    }
}
