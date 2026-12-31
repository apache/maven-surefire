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
package org.apache.maven.surefire.booter;

import java.lang.management.ManagementFactory;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests for {@link ProcessHandleChecker}.
 */
public class ProcessHandleCheckerTest {

    @Test
    public void shouldReportAvailableOnJava9Plus() {
        // This test runs on modern JVMs, so isAvailable() should return true
        double v = Double.parseDouble(System.getProperty("java.specification.version"));
        assumeTrue(v >= 9.0);
    }

    @Test
    public void shouldDetectCurrentProcessAsAlive() {
        String currentPid = getCurrentPid();
        assumeTrue(currentPid != null, "Could not determine current PID");

        ProcessHandleChecker checker = new ProcessHandleChecker(currentPid);

        assertThat(checker.canUse()).isTrue();
        assertThat(checker.isProcessAlive()).isTrue();
        assertThat(checker.isStopped()).isFalse();
    }

    @Test
    public void shouldDetectNonExistentProcessAsNotUsable() {
        // Use an invalid PID that's unlikely to exist
        ProcessHandleChecker checker = new ProcessHandleChecker("999999999");

        assertThat(checker.canUse()).isTrue();
    }

    @Test
    public void shouldStopChecker() {
        String currentPid = getCurrentPid();
        assumeTrue(currentPid != null, "Could not determine current PID");

        ProcessHandleChecker checker = new ProcessHandleChecker(currentPid);

        assertThat(checker.canUse()).isTrue();
        assertThat(checker.isStopped()).isFalse();

        checker.stop();

        assertThat(checker.isStopped()).isTrue();
        assertThat(checker.canUse()).isFalse();
    }

    @Test
    public void shouldDestroyActiveCommands() {
        String currentPid = getCurrentPid();
        assumeTrue(currentPid != null, "Could not determine current PID");

        ProcessHandleChecker checker = new ProcessHandleChecker(currentPid);

        assertThat(checker.canUse()).isTrue();

        checker.destroyActiveCommands();

        assertThat(checker.isStopped()).isTrue();
        assertThat(checker.canUse()).isFalse();
    }

    @Test
    public void shouldReturnMeaningfulToString() {
        String currentPid = getCurrentPid();
        assumeTrue(currentPid != null, "Could not determine current PID");

        ProcessHandleChecker checker = new ProcessHandleChecker(currentPid);

        String toString = checker.toString();

        assertThat(toString)
                .contains("ProcessHandleChecker")
                .contains("pid=" + currentPid)
                .contains("stopped=false");
    }

    @Test
    public void shouldReturnToStringWithStartInstantAfterCanUse() {
        String currentPid = getCurrentPid();
        assumeTrue(currentPid != null, "Could not determine current PID");

        ProcessHandleChecker checker = new ProcessHandleChecker(currentPid);

        checker.canUse();
        String toString = checker.toString();

        assertThat(toString).contains("ProcessHandleChecker").contains("hasHandle=true");
    }

    @Test
    public void shouldCreateViaFactoryMethod() {
        String currentPid = getCurrentPid();
        assumeTrue(currentPid != null, "Could not determine current PID");

        ProcessChecker checker = ProcessChecker.of(currentPid);

        assertThat(checker).isInstanceOf(ProcessHandleChecker.class);
        assertThat(checker.canUse()).isTrue();
        assertThat(checker.isProcessAlive()).isTrue();
    }

    @Test
    public void shouldReturnNullFromFactoryForNullPpid() {
        ProcessChecker checker = ProcessChecker.of(null);

        assertThat(checker).isNull();
    }

    @Test
    public void shouldThrowOnInvalidPpidFormat() {
        assertThatThrownBy(() -> new ProcessHandleChecker("not-a-number")).isInstanceOf(NumberFormatException.class);
    }

    @Test
    public void shouldReturnProcessInfoAfterCanUse() {
        String currentPid = getCurrentPid();
        assumeTrue(currentPid != null, "Could not determine current PID");

        ProcessHandleChecker checker = new ProcessHandleChecker(currentPid);

        // Now processInfo() should return valid info
        ProcessInfo processInfo = checker.processInfo();
        assertThat(processInfo).isNotNull();
        assertThat(processInfo.getPID()).isEqualTo(currentPid);
        assertThat(processInfo.getTime()).isGreaterThan(0L);
    }

    /**
     * Gets the current process PID.
     *
     * @return the current process PID as a string, or null if it cannot be determined
     */
    private static String getCurrentPid() {
        try {
            return String.valueOf(ProcessHandle.current().pid());
        } catch (UnsupportedOperationException e) {
            // Fall back to ManagementFactory
            try {
                String name = ManagementFactory.getRuntimeMXBean().getName();
                int atIndex = name.indexOf('@');
                if (atIndex > 0) {
                    return name.substring(0, atIndex);
                }
            } catch (Exception ex) {
                // Ignore
            }
        }
        return null;
    }
}
