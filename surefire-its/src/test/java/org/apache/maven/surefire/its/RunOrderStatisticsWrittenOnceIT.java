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

import java.io.File;
import java.nio.file.Files;
import java.util.List;

import org.apache.maven.surefire.its.fixture.OutputValidator;
import org.apache.maven.surefire.its.fixture.SurefireJUnit4IntegrationTestCase;
import org.apache.maven.surefire.its.fixture.SurefireLauncher;
import org.junit.jupiter.api.Test;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * With {@code runOrder=balanced} the run order statistics file is written once, after all tests ran,
 * not after each test class. Each test of the fixture fails if it sees the file while it runs.
 */
public class RunOrderStatisticsWrittenOnceIT extends SurefireJUnit4IntegrationTestCase {

    @Test
    public void writesStatisticsOnceAfterAllTests() throws Exception {
        SurefireLauncher launcher = unpack("/run-order-statistics-file");
        // the unpack dir is reused between builds, so remove a file an earlier build left there
        for (File old : statisticsFiles(launcher.getUnpackedAt())) {
            Files.delete(old.toPath());
        }

        OutputValidator validator = launcher.executeTest().verifyErrorFree(2);

        File[] statisticsFiles = statisticsFiles(validator.getBaseDir());
        assertThat(statisticsFiles).hasSize(1);

        // one record per line, one line per test
        List<String> lines = Files.readAllLines(statisticsFiles[0].toPath(), UTF_8);
        assertThat(lines)
                .hasSize(2)
                .allMatch(line -> line.matches("1,\\d+,runorder\\.statistics\\.[AB]Test,statisticsFileNotWrittenYet"))
                .anyMatch(line -> line.contains(".ATest,"))
                .anyMatch(line -> line.contains(".BTest,"));
    }

    private static File[] statisticsFiles(File basedir) {
        return basedir.listFiles((dir, name) -> name.startsWith(".surefire-"));
    }
}
