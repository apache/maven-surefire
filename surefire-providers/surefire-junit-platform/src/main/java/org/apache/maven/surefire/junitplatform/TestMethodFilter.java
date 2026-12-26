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
package org.apache.maven.surefire.junitplatform;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.apache.maven.surefire.api.testset.TestListResolver;
import org.junit.platform.engine.FilterResult;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.PostDiscoveryFilter;

/**
 * @since 2.22.0
 */
class TestMethodFilter implements PostDiscoveryFilter {

    private final TestListResolver testListResolver;

    TestMethodFilter(TestListResolver testListResolver) {
        this.testListResolver = testListResolver;
    }

    @Override
    public FilterResult apply(TestDescriptor descriptor) {
        boolean shouldRun = descriptor
                .getSource()
                .filter(MethodSource.class::isInstance)
                .map(MethodSource.class::cast)
                .map(source -> shouldRun(source, descriptor))
                .orElse(true);

        return FilterResult.includedIf(shouldRun);
    }

    private boolean shouldRun(MethodSource source, TestDescriptor descriptor) {
        String testClass = TestListResolver.toClassFileName(source.getClassName());
        String testMethod = source.getMethodName();
        String reportingName = descriptor.getLegacyReportingName();
        return testListResolver.shouldRun(
                testClass,
                testMethod,
                isIndexedName(testMethod, reportingName) ? reportingName : null,
                getEnclosingClassFiles(descriptor, source.getClassName()));
    }

    /**
     * The classes above the test in the descriptor tree, the outermost first. They are the classes it is nested in,
     * a class that runs it as a suite or a JUnit 4 {@code Enclosed} class, but not the class of the test itself.
     */
    private static List<String> getEnclosingClassFiles(TestDescriptor descriptor, String testClassName) {
        List<String> classFiles = new ArrayList<>();
        for (Optional<? extends TestDescriptor> parent = descriptor.getParent();
                parent.isPresent();
                parent = parent.get().getParent()) {
            parent.get()
                    .getSource()
                    .filter(ClassSource.class::isInstance)
                    .map(ClassSource.class::cast)
                    .map(ClassSource::getClassName)
                    .filter(className -> !className.equals(testClassName))
                    .ifPresent(className -> classFiles.add(0, TestListResolver.toClassFileName(className)));
        }
        return classFiles;
    }

    /**
     * A JUnit 4 parameterized test run by the Vintage engine is reported as {@code test[1]}, or with the name
     * given in {@code @Parameters}, while its method source only says {@code test}. Matching both names lets
     * {@code -Dtest=MyTest#test[1]} pick one run, and {@code -Dtest=MyTest#test} still picks all of them.
     */
    private static boolean isIndexedName(String methodName, String reportingName) {
        return reportingName != null && reportingName.startsWith(methodName + '[') && reportingName.endsWith("]");
    }
}
