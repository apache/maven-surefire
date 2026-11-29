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
package org.apache.maven.plugin.failsafe;

import java.io.File;
import java.io.IOException;
import java.util.Date;
import java.util.HashMap;

import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.DefaultArtifact;
import org.apache.maven.artifact.versioning.InvalidVersionSpecificationException;
import org.apache.maven.execution.DefaultMavenExecutionRequest;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.project.MavenProject;
import org.apache.maven.surefire.api.suite.RunResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.apache.maven.artifact.versioning.VersionRange.createFromVersionSpec;
import static org.apache.maven.plugin.failsafe.util.FailsafeSummaryXmlUtils.toRunResult;
import static org.apache.maven.plugin.failsafe.util.FailsafeSummaryXmlUtils.writeSummary;
import static org.apache.maven.surefire.api.suite.RunResult.noTestsRun;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @since 2.20
 */
class IntegrationTestMojoTest {
    private IntegrationTestMojo mojo;

    @BeforeEach
    void init() throws InvalidVersionSpecificationException, IOException {
        Artifact artifact = new DefaultArtifact("g", "a", createFromVersionSpec("1.0"), "compile", "jar", "", null);
        artifact.setFile(new File("./target/tmp/a-1.0.jar"));
        new File("./target/tmp").mkdir();
        artifact.getFile().createNewFile();
        mojo = new IntegrationTestMojo();
        MavenProject project = mock(MavenProject.class);
        when(project.getArtifact()).thenReturn(artifact);
        mojo.setProject(project);
    }

    @Test
    void shouldBeJar() {
        mojo.setDefaultClassesDirectory(new File("./target/classes"));
        File binaries = mojo.getMainBuildPath();
        assertThat(binaries.getName()).isEqualTo("a-1.0.jar");
    }

    @Test
    void shouldBeAnotherJar() {
        mojo.setMainBuildPath(new File("./target/another-1.0.jar"));
        mojo.setDefaultClassesDirectory(new File("./target/classes"));
        File binaries = mojo.getMainBuildPath();
        assertThat(binaries.getName()).isEqualTo("another-1.0.jar");
    }

    @Test
    void shouldBeClasses() {
        mojo.setMainBuildPath(new File("./target/classes"));
        mojo.setDefaultClassesDirectory(new File("./target/classes"));
        File binaries = mojo.getMainBuildPath();
        assertThat(binaries.getName()).isEqualTo("classes");
    }

    @Test
    void shouldGetNullEnv() {
        assertThat(mojo.getExcludedEnvironmentVariables()).hasSize(0);
    }

    @Test
    void shouldGetEnv() {
        mojo.setExcludedEnvironmentVariables(new String[] {"ABC", "KLM"});
        assertThat(mojo.getExcludedEnvironmentVariables()).hasSize(2).contains("ABC", "KLM");
    }

    @Test
    void testShouldGetPropertyFile() {
        mojo.setSystemPropertiesFile(new File("testShouldGetPropertyFile"));
        assertThat(mojo.getSystemPropertiesFile()).isEqualTo(new File("testShouldGetPropertyFile"));
    }

    @Test
    void firstWriteToEachSummaryFileReplacesThePreviousBuild(@TempDir File dir) throws Exception {
        File foo = new File(dir, "failsafe-summary-foo.xml");
        File bar = new File(dir, "failsafe-summary-bar.xml");
        // left behind by the previous build
        writeSummary(new RunResult(1, 0, 1, 0), foo, false);
        writeSummary(new RunResult(1, 0, 1, 0), bar, false);
        mojo.setPluginContext(new HashMap<>());

        mojo.setSummaryFile(foo);
        mojo.handleSummary(new RunResult(1, 0, 0, 0), null);
        mojo.setSummaryFile(bar);
        mojo.handleSummary(new RunResult(1, 0, 0, 0), null);
        // a later execution on the same file in this build adds up
        mojo.handleSummary(new RunResult(2, 0, 0, 0), null);

        assertThat(toRunResult(foo)).isEqualTo(new RunResult(1, 0, 0, 0));
        assertThat(toRunResult(bar)).isEqualTo(new RunResult(3, 0, 0, 0));
    }

    @Test
    void noTestsRunDropsThePreviousBuildSummaryOnly(@TempDir File dir) throws Exception {
        File summary = new File(dir, "failsafe-summary.xml");
        writeSummary(new RunResult(1, 0, 1, 0), summary, false);
        mojo.setPluginContext(new HashMap<>());
        mojo.setSummaryFile(summary);

        mojo.handleSummary(noTestsRun(), null);
        assertThat(summary).doesNotExist();

        // an execution without tests keeps what an earlier one wrote in this build
        mojo.handleSummary(new RunResult(1, 0, 0, 0), null);
        mojo.handleSummary(noTestsRun(), null);
        assertThat(toRunResult(summary)).isEqualTo(new RunResult(1, 0, 0, 0));
    }

    @Test
    void noTestsRunKeepsASummaryWrittenEarlierInThisBuild(@TempDir File dir) throws Exception {
        File summary = new File(dir, "failsafe-summary.xml");
        MavenSession session = mock(MavenSession.class);
        when(session.getRequest())
                .thenReturn(new DefaultMavenExecutionRequest()
                        .setStartTime(new Date(System.currentTimeMillis() - 60_000L)));
        mojo.setSession(session);
        mojo.setSummaryFile(summary);
        // another module wrote it, and that module has its own plugin context
        writeSummary(new RunResult(1, 0, 1, 0), summary, false);
        mojo.setPluginContext(new HashMap<>());

        mojo.handleSummary(noTestsRun(), null);
        assertThat(toRunResult(summary)).isEqualTo(new RunResult(1, 0, 1, 0));

        // the same file from before the build started is dropped
        assertThat(summary.setLastModified(System.currentTimeMillis() - 120_000L))
                .isTrue();
        mojo.setPluginContext(new HashMap<>());
        mojo.handleSummary(noTestsRun(), null);
        assertThat(summary).doesNotExist();
    }

    @Test
    void noTestsRunDoesNotCreateASummary(@TempDir File dir) throws Exception {
        File summary = new File(dir, "failsafe-summary.xml");
        mojo.setPluginContext(new HashMap<>());
        mojo.setSummaryFile(summary);

        mojo.handleSummary(noTestsRun(), null);

        assertThat(summary).doesNotExist();
    }

    @Test
    void shouldHaveJUnit5EnginesFilter() {
        mojo.setIncludeJUnit5Engines(new String[] {"e1", "e2"});
        assertThat(mojo.getIncludeJUnit5Engines()).isEqualTo(new String[] {"e1", "e2"});

        mojo.setExcludeJUnit5Engines(new String[] {"e1", "e2"});
        assertThat(mojo.getExcludeJUnit5Engines()).isEqualTo(new String[] {"e1", "e2"});
    }
}
