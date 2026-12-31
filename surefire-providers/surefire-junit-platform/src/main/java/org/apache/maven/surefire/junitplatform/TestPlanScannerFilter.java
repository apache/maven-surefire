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

import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;

import org.apache.maven.surefire.api.util.ScannerFilter;
import org.apache.maven.surefire.api.util.TestsToRun;
import org.junit.platform.engine.Filter;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;
import static org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder.request;

/**
 * Accepts the scanned classes the JUnit Platform has tests for.
 * <p>
 * Each class is discovered on its own and we only ask {@link TestPlan#containsTests()}, which also counts
 * containers that add their tests while running. Discovering all classes at once and matching the test plan
 * back to class names looks cheaper, but engines don't have to report a source named after the selected
 * class: a nested {@code @ParameterizedClass}, for example, only shows up under its outer class (#3548).
 *
 * @since 2.22.0
 */
final class TestPlanScannerFilter implements ScannerFilter {

    private final LauncherAdapter launcher;

    private final Filter<?>[] includeAndExcludeFilters;

    private final Set<String> classesRunByOuterClass = new HashSet<>();

    TestPlanScannerFilter(LauncherAdapter launcher, Filter<?>[] includeAndExcludeFilters) {
        this.launcher = launcher;
        this.includeAndExcludeFilters = includeAndExcludeFilters;
    }

    @Override
    @SuppressWarnings("rawtypes")
    public boolean accept(Class testClass) {
        LauncherDiscoveryRequest discoveryRequest = request()
                .selectors(selectClass(testClass.getName()))
                .filters(includeAndExcludeFilters)
                .build();

        TestPlan testPlan = launcher.discover(discoveryRequest);

        if (!testPlan.containsTests()) {
            return false;
        }
        addClassesRunBy(testClass.getName(), testPlan);
        return true;
    }

    /**
     * Leaves out the inner classes that already run as part of an accepted outer class, like {@code @Nested} ones.
     * Running them again in another fork would overwrite the report of the outer class. Static member classes always
     * stay: their outer class doesn't run them, or, if it is a JUnit 4 suite, may run only some of their tests.
     * The nested classes of a {@code @ParameterizedClass} stay too, because they are not known before it runs.
     *
     * @param acceptedClasses the classes this filter has accepted
     * @return the classes to run, in the same order
     */
    TestsToRun withoutClassesRunByOuterClass(TestsToRun acceptedClasses) {
        if (classesRunByOuterClass.isEmpty()) {
            return acceptedClasses;
        }
        Set<Class<?>> classes = new LinkedHashSet<>();
        for (Class<?> acceptedClass : acceptedClasses) {
            if (Modifier.isStatic(acceptedClass.getModifiers())
                    || !classesRunByOuterClass.contains(acceptedClass.getName())) {
                classes.add(acceptedClass);
            }
        }
        return new TestsToRun(classes);
    }

    private void addClassesRunBy(String outerClassName, TestPlan testPlan) {
        for (TestIdentifier root : testPlan.getRoots()) {
            for (TestIdentifier descendant : testPlan.getDescendants(root)) {
                if (outerClassName.equals(getClassName(descendant))) {
                    addMemberClasses(outerClassName, descendant, testPlan);
                }
            }
        }
    }

    /**
     * Only follows classes declared in their parent. A nested class inherited from another class also runs with that
     * class, and a suite can run just some tests of the classes it selects.
     */
    private void addMemberClasses(String outerClassName, TestIdentifier outerClass, TestPlan testPlan) {
        for (TestIdentifier child : testPlan.getChildren(outerClass)) {
            String className = getClassName(child);
            if (className != null && className.startsWith(outerClassName + "$")) {
                classesRunByOuterClass.add(className);
                addMemberClasses(className, child, testPlan);
            }
        }
    }

    private static String getClassName(TestIdentifier testIdentifier) {
        return testIdentifier
                .getSource()
                .filter(ClassSource.class::isInstance)
                .map(source -> ((ClassSource) source).getClassName())
                .orElse(null);
    }
}
