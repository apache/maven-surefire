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

import java.util.List;
import java.util.stream.Stream;

import org.apache.maven.surefire.api.util.DefaultScanResult;
import org.apache.maven.surefire.api.util.TestsToRun;
import org.junit.Test;
import org.junit.experimental.categories.Categories;
import org.junit.experimental.categories.Category;
import org.junit.experimental.runners.Enclosed;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.platform.engine.Filter;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.runner.RunWith;
import org.junit.runners.Suite.SuiteClasses;

import static java.util.Collections.emptyList;
import static java.util.stream.Collectors.toList;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link TestPlanScannerFilter}.
 *
 * @since 2.22.0
 */
public class TestPlanScannerFilterTest {

    @org.junit.jupiter.api.Test
    public void emptyClassIsNotAccepted() {
        assertFalse(newFilter().accept(EmptyClass.class), "does not accept empty class");
    }

    @org.junit.jupiter.api.Test
    public void classWithNoTestMethodsIsNotAccepted() {
        assertFalse(newFilter().accept(ClassWithMethods.class), "does not accept class with no @Test methods");
    }

    @org.junit.jupiter.api.Test
    public void classWithTestMethodsIsAccepted() {
        assertTrue(newFilter().accept(ClassWithTestMethods.class));
    }

    @org.junit.jupiter.api.Test
    public void classWithNestedTestClassIsAccepted() {
        assertTrue(newFilter().accept(ClassWithNestedTestClass.class));
    }

    @org.junit.jupiter.api.Test
    public void classWithDeeplyNestedTestClassIsAccepted() {
        assertTrue(newFilter().accept(ClassWithDeeplyNestedTestClass.class));
    }

    @org.junit.jupiter.api.Test
    public void classWithTestFactoryIsAccepted() {
        assertTrue(newFilter().accept(ClassWithTestFactory.class));
    }

    @org.junit.jupiter.api.Test
    public void classWithNestedTestFactoryIsAccepted() {
        assertTrue(newFilter().accept(ClassWithNestedTestFactory.class));
    }

    /**
     * The tests of a nested {@code @ParameterizedClass} only show up when the outer class runs, so its
     * discovery has nothing named after the nested class. It must still be accepted (#3548).
     */
    @org.junit.jupiter.api.Test
    public void nestedParameterizedClassIsAccepted() {
        assertTrue(newFilter().accept(ParameterizedOuter.Inner.class));
    }

    @org.junit.jupiter.api.Test
    public void nestedClassesRunWithTheirOuterClass() {
        assertThat(classesToRun(
                        ClassWithDeeplyNestedTestClass.Level1.Level2.class,
                        ClassWithDeeplyNestedTestClass.class,
                        ClassWithDeeplyNestedTestClass.Level1.class))
                .containsExactly(ClassWithDeeplyNestedTestClass.class);
    }

    @org.junit.jupiter.api.Test
    public void nestedClassRunsOnItsOwnWithoutItsOuterClass() {
        assertThat(classesToRun(
                        ClassWithDeeplyNestedTestClass.Level1.class,
                        ClassWithDeeplyNestedTestClass.Level1.Level2.class))
                .containsExactly(ClassWithDeeplyNestedTestClass.Level1.class);
    }

    @org.junit.jupiter.api.Test
    public void staticMemberClassStillRunsOnItsOwn() {
        assertThat(classesToRun(ClassWithStaticMember.class, ClassWithStaticMember.Member.class))
                .containsExactly(ClassWithStaticMember.class, ClassWithStaticMember.Member.class);
    }

    /** The outer class only runs it as a part of {@code Inherits}, not of the class that declares it. */
    @org.junit.jupiter.api.Test
    public void inheritedNestedClassStillRunsOnItsOwn() {
        assertThat(classesToRun(ClassWithInheritedNestedClass.class, ClassWithInheritedNestedClass.Base.Inner.class))
                .containsExactly(ClassWithInheritedNestedClass.class, ClassWithInheritedNestedClass.Base.Inner.class);
    }

    /** The suite leaves out the test without the category, so the member class must still run on its own. */
    @org.junit.jupiter.api.Test
    public void memberOfJUnit4CategoriesSuiteStillRunsOnItsOwn() {
        assertThat(classesToRun(CategoriesSuite.class, CategoriesSuite.Member.class))
                .containsExactly(CategoriesSuite.class, CategoriesSuite.Member.class);
    }

    /** The JUnit 4 runner doesn't see the Jupiter test, so the member class must still run on its own. */
    @org.junit.jupiter.api.Test
    public void memberOfJUnit4EnclosedClassStillRunsOnItsOwn() {
        assertThat(classesToRun(EnclosedOuter.class, EnclosedOuter.Member.class))
                .containsExactly(EnclosedOuter.class, EnclosedOuter.Member.class);
    }

    /**
     * The nested classes of a {@code @ParameterizedClass} are not known before it runs, so they keep running on
     * their own.
     */
    @org.junit.jupiter.api.Test
    public void nestedClassMissingFromTheTestPlanOfItsOuterClassStillRuns() {
        assertThat(classesToRun(ParameterizedOuter.class, ParameterizedOuter.Inner.class))
                .containsExactly(ParameterizedOuter.class, ParameterizedOuter.Inner.class);
    }

    private static Class<?>[] classesToRun(Class<?>... scannedClasses) {
        TestPlanScannerFilter filter = newFilter();
        List<String> classNames = Stream.of(scannedClasses).map(Class::getName).collect(toList());
        TestsToRun acceptedClasses =
                new DefaultScanResult(classNames).applyFilter(filter, TestPlanScannerFilterTest.class.getClassLoader());
        return filter.withoutClassesRunByOuterClass(acceptedClasses).getLocatedClasses();
    }

    private static TestPlanScannerFilter newFilter() {
        return new TestPlanScannerFilter(new LauncherAdapter(LauncherFactory.create(), null), new Filter<?>[0]);
    }

    static class EmptyClass {}

    static class ClassWithMethods {

        void method1() {}

        void method2() {}
    }

    static class ClassWithTestMethods {

        @Test
        void test1() {}

        @org.junit.jupiter.api.Test
        public void test2() {}
    }

    static class ClassWithNestedTestClass {

        void method() {}

        @Nested
        class TestClass {

            @org.junit.jupiter.api.Test
            void test1() {}
        }
    }

    public interface Fast {}

    @RunWith(Categories.class)
    @Categories.IncludeCategory(Fast.class)
    @SuiteClasses(CategoriesSuite.Member.class)
    public static class CategoriesSuite {

        public static class Member {

            @Test
            @Category(Fast.class)
            public void fast() {}

            @Test
            public void slow() {}
        }
    }

    @RunWith(Enclosed.class)
    public static class EnclosedOuter {

        public static class Member {

            @Test
            public void junit4() {}

            @org.junit.jupiter.api.Test
            void jupiter() {}
        }
    }

    static class ClassWithInheritedNestedClass {

        static class Base {

            @Nested
            class Inner {

                @org.junit.jupiter.api.Test
                void test1() {}
            }
        }

        @Nested
        class Inherits extends Base {

            @org.junit.jupiter.api.Test
            void test2() {}
        }
    }

    static class ClassWithStaticMember {

        @org.junit.jupiter.api.Test
        void test1() {}

        static class Member {

            @org.junit.jupiter.api.Test
            void test2() {}
        }
    }

    static class ClassWithDeeplyNestedTestClass {

        @Nested
        class Level1 {

            @Nested
            class Level2 {

                @Nested
                class TestClass {

                    @org.junit.jupiter.api.Test
                    void test1() {}
                }
            }
        }
    }

    static class ClassWithTestFactory {

        @TestFactory
        Stream<DynamicTest> tests() {
            return Stream.empty();
        }
    }

    static class ClassWithNestedTestFactory {

        @Nested
        class TestClass {

            @TestFactory
            List<DynamicTest> tests() {
                return emptyList();
            }
        }
    }

    @ParameterizedClass
    @ValueSource(ints = {1, 2})
    static class ParameterizedOuter {

        @Parameter
        int i;

        @Nested
        @ParameterizedClass
        @ValueSource(ints = {1, 2})
        class Inner {

            final int j;

            Inner(int j) {
                this.j = j;
            }

            @org.junit.jupiter.api.Test
            void test() {}
        }
    }
}
