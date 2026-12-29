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

import javax.annotation.Nonnull;

import java.time.Instant;
import java.util.Optional;

/**
 * Checks if a process is alive using the ProcessHandle API.
 * <p>
 * The checker detects two scenarios indicating the process is no longer available:
 * <ol>
 *   <li>The process has terminated ({@code ProcessHandle.isAlive()} returns {@code false})</li>
 *   <li>The PID has been reused by the OS for a new process (start time differs from initial)</li>
 * </ol>
 *
 * @since 3.5.5
 */
final class ProcessHandleChecker implements ProcessChecker {

    private final long pid;
    private final ProcessHandle processHandle;
    private volatile Instant initialStartInstant;
    private volatile boolean stopped;

    /**
     * Creates a new checker for the given process ID.
     *
     * @param pid the process ID as a string
     * @throws NumberFormatException if pid is not a valid long
     */
    ProcessHandleChecker(@Nonnull String pid) {
        this.pid = Long.parseLong(pid);
        try {
            processHandle = ProcessHandle.of(this.pid).orElse(null);
            initialStartInstant = getInitialStartInstant();
        } catch (UnsupportedOperationException e) {
            throw new IllegalStateException("Failed to initialize ProcessHandleChecker for PID " + pid, e);
        }
    }

    @Override
    public boolean canUse() {
        return !stopped;
    }

    /**
     * {@inheritDoc}
     * <p>
     * This implementation checks both that the process is alive and that it's the same process
     * that was originally identified (by comparing start times to detect PID reuse).
     */
    @Override
    public boolean isProcessAlive() {
        if (!canUse()) {
            throw new IllegalStateException("irrelevant to call isProcessAlive()");
        }
        if (processHandle == null) {
            return false;
        }

        // Check if process is still running
        boolean isAlive = processHandle.isAlive();
        if (!isAlive) {
            return false;
        }

        // Verify it's the same process (not a reused PID)
        if (initialStartInstant != null) {
            Optional<Instant> optionalInstant = processHandle.info().startInstant();

            if (optionalInstant.isPresent()) {
                Instant currentStartInstant = optionalInstant.get();
                // PID was reused for a different process
                return currentStartInstant.equals(initialStartInstant);
            }
        }

        return true;
    }

    private Instant getInitialStartInstant() {
        if (processHandle == null) {
            return null;
        }
        return processHandle.info().startInstant().orElse(null);
    }

    @Override
    public void destroyActiveCommands() {
        stopped = true;
        // No subprocess to destroy - ProcessHandle doesn't spawn processes
    }

    @Override
    public boolean isStopped() {
        return stopped;
    }

    @Override
    public void stop() {
        stopped = true;
    }

    @Override
    public ProcessInfo processInfo() {
        Instant startInstant = getInitialStartInstant();
        if (startInstant == null) {
            return null;
        }
        long startTimeMillis = startInstant.toEpochMilli();
        return ProcessInfo.processHandleInfo(String.valueOf(pid), startTimeMillis);
    }

    @Override
    public String toString() {
        String args = "pid=" + pid + ", stopped=" + stopped + ", hasHandle=" + (processHandle != null);
        if (initialStartInstant != null) {
            args += ", startInstant=" + initialStartInstant;
        }
        return "ProcessHandleChecker{" + args + "}";
    }
}
