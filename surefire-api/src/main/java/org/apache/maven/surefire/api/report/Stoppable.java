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
package org.apache.maven.surefire.api.report;

/**
 * Covers configuration parameter {@code skipAfterFailureCount}.
 *
 * @author <a href="mailto:tibordigana@apache.org">Tibor Digana (tibor17)</a>
 * @since 2.19
 */
@FunctionalInterface
public interface Stoppable {
    /**
     * The skip message of the tests we don't run once {@code skipAfterFailureCount} is reached. {@code runLastFailed}
     * looks for it in the reports, and the run order statistics keep what they know about such tests.
     */
    String SKIP_MESSAGE = "skipAfterFailureCount has been reached";

    /**
     * Null object for use when fail-fast behavior is disabled.
     */
    Stoppable NOOP = () -> {
        // do nothing
    };

    /**
     * Delegates this call to {@link RunListener#testExecutionSkippedByUser()}.
     */
    void fireStopEvent();
}
