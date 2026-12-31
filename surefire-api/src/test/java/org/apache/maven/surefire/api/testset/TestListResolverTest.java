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
package org.apache.maven.surefire.api.testset;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import static java.util.Arrays.asList;
import static java.util.Collections.addAll;
import static java.util.Collections.emptySet;
import static java.util.Collections.singleton;
import static java.util.Collections.singletonList;
import static org.apache.maven.surefire.api.testset.ResolvedTest.Type.CLASS;
import static org.apache.maven.surefire.api.testset.TestListResolver.newTestListResolver;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 *
 */
public class TestListResolverTest {
    private static final String DEFAULT_SUREFIRE_INCLUDED_TEST_PATTERNS =
            "**/Test*.java, **/*Test.java, **/*TestCase.java";

    private static final String DEFAULT_SUREFIRE_EXCLUDED_TEST_PATTERNS = "**/*$*";

    @Test
    public void testRegexSanity1() {
        assertThrows(IllegalArgumentException.class, () -> TestListResolver.isRegexPrefixedPattern("#%regex[]"));
    }

    @Test
    public void testRegexSanity2() {
        assertThrows(IllegalArgumentException.class, () -> TestListResolver.isRegexPrefixedPattern("%regex[]#"));
    }

    @Test
    public void testRegexSanity3() {
        assertThrows(IllegalArgumentException.class, () -> TestListResolver.isRegexPrefixedPattern("%regex[]%regex[]"));
    }

    @Test
    public void testMinRegexLength() {
        assertFalse(TestListResolver.isRegexMinLength("%regex[]"));
        assertFalse(TestListResolver.isRegexMinLength("%regex[ ]"));
        assertTrue(TestListResolver.isRegexMinLength("%regex[*Test]"));
    }

    @Test
    public void testRemoveExclamationMark() {
        String pattern = TestListResolver.removeExclamationMark("!%regex[]");
        assertEquals("%regex[]", pattern);
        pattern = TestListResolver.removeExclamationMark("%regex[]");
        assertEquals("%regex[]", pattern);
    }

    @Test
    public void testUnwrapped() {
        String[] classAndMethod = TestListResolver.unwrap(" MyTest ");
        assertEquals("MyTest", classAndMethod[0]);
        assertEquals("", classAndMethod[1]);
        classAndMethod = TestListResolver.unwrap(" # test ");
        assertEquals("", classAndMethod[0]);
        assertEquals("test", classAndMethod[1]);
        classAndMethod = TestListResolver.unwrap(" MyTest # test ");
        assertEquals("MyTest", classAndMethod[0]);
        assertEquals("test", classAndMethod[1]);
    }

    @Test
    public void testUnwrappedRegex() {
        String[] classAndMethod = TestListResolver.unwrapRegex("%regex[ .*.MyTest.class ]");
        assertEquals(".*.MyTest.class", classAndMethod[0]);
        assertEquals("", classAndMethod[1]);
        classAndMethod = TestListResolver.unwrapRegex("%regex[ # myMethod|secondTest ]");
        assertEquals("", classAndMethod[0]);
        assertEquals("myMethod|secondTest", classAndMethod[1]);
        classAndMethod = TestListResolver.unwrapRegex("%regex[ .*.MyTest.class # myMethod|secondTest ]");
        assertEquals(".*.MyTest.class", classAndMethod[0]);
        assertEquals("myMethod|secondTest", classAndMethod[1]);
    }

    @Test
    public void testMakeRegex() {
        String regex = ResolvedTest.wrapRegex(".*.MyTest.class");
        assertEquals("%regex[.*.MyTest.class]", regex);
    }

    @Test
    public void testNonRegexClassAndMethod() {
        Collection<ResolvedTest> includedFilters = new ArrayList<>();
        Collection<ResolvedTest> excludedFilters = new ArrayList<>();
        IncludedExcludedPatterns includedExcludedPatterns = new IncludedExcludedPatterns();
        TestListResolver.nonRegexClassAndMethods(
                "MyTest", "myTest", false, includedExcludedPatterns, includedFilters, excludedFilters);
        assertTrue(includedExcludedPatterns.hasIncludedMethodPatterns);
        assertFalse(includedExcludedPatterns.hasExcludedMethodPatterns);
        assertFalse(includedFilters.isEmpty());
        assertTrue(excludedFilters.isEmpty());
        assertEquals(1, includedFilters.size());
        ResolvedTest test = includedFilters.iterator().next();
        assertFalse(test.isEmpty());
        assertFalse(test.isRegexTestClassPattern());
        assertFalse(test.isRegexTestMethodPattern());
        assertTrue(test.hasTestClassPattern());
        assertTrue(test.hasTestMethodPattern());
        assertEquals("**/MyTest", test.getTestClassPattern());
        assertEquals("myTest", test.getTestMethodPattern());
        assertTrue(test.matchAsInclusive("MyTest", "myTest"));
        assertFalse(test.matchAsInclusive("MyTest", "otherTest"));
    }

    @Test
    public void testNonRegexClassAndMethods() {
        Collection<ResolvedTest> includedFilters = new ArrayList<>();
        Collection<ResolvedTest> excludedFilters = new ArrayList<>();
        IncludedExcludedPatterns includedExcludedPatterns = new IncludedExcludedPatterns();
        TestListResolver.nonRegexClassAndMethods(
                "MyTest.class", "first*+second*", false, includedExcludedPatterns, includedFilters, excludedFilters);
        assertTrue(includedExcludedPatterns.hasIncludedMethodPatterns);
        assertFalse(includedExcludedPatterns.hasExcludedMethodPatterns);
        assertFalse(includedFilters.isEmpty());
        assertTrue(excludedFilters.isEmpty());
        assertEquals(2, includedFilters.size());
        Iterator<ResolvedTest> tests = includedFilters.iterator();
        ResolvedTest first = tests.next();
        assertFalse(first.isEmpty());
        assertFalse(first.isRegexTestClassPattern());
        assertFalse(first.isRegexTestMethodPattern());
        assertTrue(first.hasTestClassPattern());
        assertTrue(first.hasTestMethodPattern());
        assertEquals("**/MyTest.class", first.getTestClassPattern());
        assertEquals("first*", first.getTestMethodPattern());
        assertTrue(first.matchAsInclusive("your/pkg/MyTest.class", "firstTest"));
        ResolvedTest second = tests.next();
        assertFalse(second.isEmpty());
        assertFalse(second.isRegexTestClassPattern());
        assertFalse(second.isRegexTestMethodPattern());
        assertTrue(second.hasTestClassPattern());
        assertTrue(second.hasTestMethodPattern());
        assertEquals("**/MyTest.class", second.getTestClassPattern());
        assertEquals("second*", second.getTestMethodPattern());
        assertTrue(second.matchAsInclusive("your/pkg/MyTest.class", "secondTest"));
        assertFalse(second.matchAsInclusive("your/pkg/MyTest.class", "thirdTest"));
    }

    @Test
    public void testNegativeNonRegexClassAndMethod() {
        Collection<ResolvedTest> includedFilters = new ArrayList<>();
        Collection<ResolvedTest> excludedFilters = new ArrayList<>();
        IncludedExcludedPatterns includedExcludedPatterns = new IncludedExcludedPatterns();
        TestListResolver.nonRegexClassAndMethods(
                "MyTest", "myTest", true, includedExcludedPatterns, includedFilters, excludedFilters);
        assertFalse(includedExcludedPatterns.hasIncludedMethodPatterns);
        assertTrue(includedExcludedPatterns.hasExcludedMethodPatterns);
        assertTrue(includedFilters.isEmpty());
        assertEquals(1, excludedFilters.size());
        ResolvedTest test = excludedFilters.iterator().next();
        assertFalse(test.isEmpty());
        assertFalse(test.isRegexTestClassPattern());
        assertFalse(test.isRegexTestMethodPattern());
        assertTrue(test.hasTestClassPattern());
        assertTrue(test.hasTestMethodPattern());
        assertEquals("**/MyTest", test.getTestClassPattern());
        assertEquals("myTest", test.getTestMethodPattern());
        // ResolvedTest should not care about isExcluded. This attribute is handled by TestListResolver.
        assertTrue(test.matchAsInclusive("MyTest", "myTest"));
        assertFalse(test.matchAsInclusive("MyTest", "otherTest"));
        assertFalse(test.matchAsInclusive("pkg/OtherTest.class", "myTest"));
    }

    @Test
    public void testResolveTestRequest() {
        Collection<ResolvedTest> includedFilters = new ArrayList<>();
        Collection<ResolvedTest> excludedFilters = new ArrayList<>();
        IncludedExcludedPatterns includedExcludedPatterns = new IncludedExcludedPatterns();
        TestListResolver.resolveTestRequest(
                "!%regex[.*.MyTest.class#myTest]", includedExcludedPatterns, includedFilters, excludedFilters);
        assertFalse(includedExcludedPatterns.hasIncludedMethodPatterns);
        assertTrue(includedExcludedPatterns.hasExcludedMethodPatterns);
        assertTrue(includedFilters.isEmpty());
        assertFalse(excludedFilters.isEmpty());
        assertEquals(1, excludedFilters.size());
        ResolvedTest test = excludedFilters.iterator().next();
        // ResolvedTest should not care about isExcluded. This attribute is handled by TestListResolver.
        assertTrue(test.matchAsInclusive("pkg/MyTest.class", "myTest"));
        assertFalse(test.matchAsInclusive("pkg/MyTest.class", "otherTest"));
        assertFalse(test.matchAsInclusive("pkg/OtherTest.class", "myTest"));
    }

    @Test
    public void testShouldRunTestWithoutMethod() {
        new TestListResolver("**/*Test.class, !%regex[.*.MyTest.class#myTest]").shouldRun("pkg/MyTest.class", null);
    }

    @Test
    public void testShouldNotRunExcludedMethods() {
        TestListResolver resolver = new TestListResolver("!#*Fail*, !%regex[#.*One], !#testSuccessThree");
        assertTrue(resolver.shouldRun("pkg/MyTest.class", null));
    }

    @Test
    public void testShouldRunSuiteWithIncludedMethods() {
        TestListResolver resolver = new TestListResolver("#*Fail*, %regex[#.*One], #testSuccessThree");
        assertTrue(resolver.shouldRun("pkg/MyTest.class", null));
    }

    @Test
    public void testShouldRunAny() {
        TestListResolver resolver = TestListResolver.getEmptyTestListResolver();
        assertTrue(resolver.shouldRun("pkg/MyTest.class", null));

        resolver = new TestListResolver(Collections.<String>emptySet());
        assertTrue(resolver.shouldRun("pkg/MyTest.class", null));
    }

    @Test
    public void testClassFilter() {
        TestListResolver resolver = new TestListResolver("#test");
        assertTrue(resolver.shouldRun("pkg/MyTest.class", null));

        resolver = new TestListResolver("!#test");
        assertTrue(resolver.shouldRun("pkg/MyTest.class", null));

        resolver = new TestListResolver("SomeOtherClass");
        assertFalse(resolver.shouldRun("pkg/MyTest.class", null));
    }

    @Test
    public void testDottedPackageWildcard() {
        // -Dtest=dev.aspectj.* must behave like the documented another.package.* example and
        // match every class directly in that package, the same as the slash form dev/aspectj/*.
        TestListResolver resolver = new TestListResolver("dev.aspectj.*");
        assertTrue(resolver.shouldRun("dev/aspectj/MyTest.class", null));
        assertTrue(resolver.shouldRun("dev/aspectj/OtherTest.class", null));
        assertFalse(resolver.shouldRun("dev/aspectjx/MyTest.class", null));
        assertFalse(resolver.shouldRun("other/MyTest.class", null));
    }

    @Test
    public void testDottedPackageWildcardAsExclude() {
        TestListResolver resolver = new TestListResolver("!dev.aspectj.*");
        assertFalse(resolver.shouldRun("dev/aspectj/MyTest.class", null));
        assertFalse(resolver.shouldRun("org/dev/aspectj/MyTest.class", null));
        assertFalse(resolver.shouldRun("dev/aspectj.class", null));
        assertTrue(resolver.shouldRun("dev/aspectj/sub/MyTest.class", null));
        assertTrue(resolver.shouldRun("other/MyTest.class", null));
    }

    @Test
    public void testDottedPackageWildcardWithSubPackages() {
        TestListResolver included = new TestListResolver("dev.aspectj.**.*");
        TestListResolver excluded = new TestListResolver("!dev.aspectj.**.*");
        for (String cls : new String[] {
            "dev/aspectj/MyTest.class", "dev/aspectj/sub/MyTest.class", "dev/aspectj/sub/deep/MyTest.class"
        }) {
            assertTrue(included.shouldRun(cls, null), cls);
            assertFalse(excluded.shouldRun(cls, null), cls);
        }
        assertFalse(included.shouldRun("dev/aspectjx/MyTest.class", null));
        assertTrue(excluded.shouldRun("dev/aspectjx/MyTest.class", null));
    }

    @Test
    public void testDottedAndSlashPackageWildcardsInAnyOrder() {
        assertTrue(new TestListResolver("dev/aspectj/*,dev.aspectj.*").shouldRun("dev/aspectj.class", null));
        assertTrue(new TestListResolver("dev.aspectj.*,dev/aspectj/*").shouldRun("dev/aspectj.class", null));
        assertFalse(new TestListResolver("!dev/aspectj/*,!dev.aspectj.*").shouldRun("dev/aspectj.class", null));
        assertFalse(new TestListResolver("!dev.aspectj.*,!dev/aspectj/*").shouldRun("dev/aspectj.class", null));
    }

    @Test
    public void testBrokenPatternThrowsException() {
        Collection<String> included = emptySet();
        Collection<String> excluded = asList("BasicTest, !**/TestTwo, **/TestThree.java");
        IllegalArgumentException e =
                assertThrows(IllegalArgumentException.class, () -> new TestListResolver(included, excluded));
        assertEquals(
                "Exclamation mark not expected in 'exclusion': BasicTest, !**/TestTwo, **/TestThree.java",
                e.getLocalizedMessage());
    }

    @Test
    public void testMultipleExcludedClassesOnly() {
        Collection<String> included = emptySet();
        Collection<String> excluded = asList("BasicTest, **/TestTwo, **/TestThree.java");
        TestListResolver resolver = new TestListResolver(included, excluded);
        assertFalse(resolver.shouldRun("jiras/surefire745/BasicTest.class", null));
        assertFalse(resolver.shouldRun("jiras/surefire745/TestTwo.class", null));
        assertFalse(resolver.shouldRun("jiras/surefire745/TestThree.class", null));
        assertTrue(resolver.shouldRun("jiras/surefire745/TestFour.class", null));
    }

    @Test
    public void testMultipleExcludedClasses() {
        Collection<String> included = singleton(DEFAULT_SUREFIRE_INCLUDED_TEST_PATTERNS);
        Collection<String> excluded = asList("BasicTest, **/TestTwo, **/TestThree.java");
        TestListResolver resolver = new TestListResolver(included, excluded);
        assertFalse(resolver.shouldRun("jiras/surefire745/BasicTest.class", null));
        assertFalse(resolver.shouldRun("jiras/surefire745/TestTwo.class", null));
        assertFalse(resolver.shouldRun("jiras/surefire745/TestThree.class", null));
        assertTrue(resolver.shouldRun("jiras/surefire745/TestFour.class", null));
    }

    @Test
    public void testAndFilters() {
        TestListResolver firstFilter = new TestListResolver("BasicTest, **/TestTwo, **/TestThree.java");
        TestListResolver secondFilter = new TestListResolver("*icTest, Test???*");
        TestFilter<String, String> filter = firstFilter.and(secondFilter);

        assertTrue(filter.shouldRun("jiras/surefire745/BasicTest.class", null));
        assertTrue(filter.shouldRun("jiras/surefire745/TestTwo.class", null));
        assertTrue(filter.shouldRun("jiras/surefire745/TestThree.class", null));
        assertFalse(filter.shouldRun("jiras/surefire745/TestFour.class", null));
    }

    @Test
    public void testTestListResolverWithoutMethods() {
        ResolvedTest inc1 = new ResolvedTest("A?Test.java", null, false);
        ResolvedTest inc2 = new ResolvedTest("**/?Test", null, false);
        ResolvedTest exc1 = new ResolvedTest("AATest", null, false);
        ResolvedTest exc2 = new ResolvedTest("**/BTest.java", null, false);
        TestListResolver resolver = newTestListResolver(toSet(inc1, inc2), toSet(exc1, exc2));
        assertThat(resolver.getPluginParameterTest(), is("A?Test.java, **/?Test, !AATest, !**/BTest.java"));
        assertFalse(resolver.isEmpty());
        assertFalse(resolver.hasIncludedMethodPatterns());
        assertFalse(resolver.hasExcludedMethodPatterns());
        assertFalse(resolver.hasMethodPatterns());
        assertTrue(resolver.shouldRun("ATest.class", null));
        assertFalse(resolver.shouldRun("AATest.class", null));
        assertTrue(resolver.shouldRun("ABTest.class", null));
        assertFalse(resolver.shouldRun("BTest.class", null));
        assertTrue(resolver.shouldRun("CTest.class", null));
        assertFalse(resolver.hasMethodPatterns());
    }

    @Test
    public void testTestListResolverWithMethods() {
        ResolvedTest inc1 = new ResolvedTest("A?Test.java", null, false);
        ResolvedTest inc2 = new ResolvedTest("*?Test", null, false);
        ResolvedTest exc1 = new ResolvedTest("AATest", null, false);
        ResolvedTest exc2 = new ResolvedTest("*BTest.java", "failedTest", false);
        TestListResolver resolver = newTestListResolver(toSet(inc1, inc2), toSet(exc1, exc2));
        assertThat(resolver.getPluginParameterTest(), is("A?Test.java, *?Test, !AATest, !*BTest.java#failedTest"));
        assertFalse(resolver.isEmpty());
        assertFalse(resolver.hasIncludedMethodPatterns());
        assertTrue(resolver.hasExcludedMethodPatterns());
        assertTrue(resolver.hasMethodPatterns());
        assertTrue(resolver.shouldRun("ATest.class", null));
        assertFalse(resolver.shouldRun("AATest.class", null));
        assertTrue(resolver.shouldRun("ABTest.class", null));
        assertTrue(resolver.shouldRun("BTest.class", null));
        assertFalse(resolver.shouldRun("BTest.class", "failedTest"));
        assertTrue(resolver.shouldRun("CTest.class", null));
        assertFalse(TestListResolver.optionallyWildcardFilter(resolver).isEmpty());
    }

    private static Set<ResolvedTest> toSet(ResolvedTest... patterns) {
        Set<ResolvedTest> set = new LinkedHashSet<>();
        addAll(set, patterns);
        return set;
    }

    @Test
    public void testDefaultPatternsMatching() {
        Set<ResolvedTest> inclusions = resolveClass(DEFAULT_SUREFIRE_INCLUDED_TEST_PATTERNS);
        Set<ResolvedTest> exclusions = resolveClass(DEFAULT_SUREFIRE_EXCLUDED_TEST_PATTERNS);
        TestListResolver tlr = newTestListResolver(inclusions, exclusions);
        boolean shouldRun = tlr.shouldRun("org/apache/maven/surefire/SomeTest.class", null);
        assertTrue(shouldRun);
    }

    @Test
    public void testDefaultPatternsNotMatching() {
        Set<ResolvedTest> inclusions = resolveClass(DEFAULT_SUREFIRE_INCLUDED_TEST_PATTERNS);
        Set<ResolvedTest> exclusions = resolveClass(DEFAULT_SUREFIRE_EXCLUDED_TEST_PATTERNS);
        TestListResolver tlr = newTestListResolver(inclusions, exclusions);
        boolean shouldRun = tlr.shouldRun("org/apache/maven/surefire/SomeTestNotRunning.class", null);
        assertFalse(shouldRun);
    }

    @Test
    public void testInclusiveWithDefaultExclusivePattern() {
        Set<ResolvedTest> defaultExclusions = resolveClass(DEFAULT_SUREFIRE_EXCLUDED_TEST_PATTERNS);
        boolean runnable = newTestListResolver(resolveClass("A*Test"), defaultExclusions)
                .shouldRun("org/apache/maven/surefire/ARunnableTest.class", null);
        assertTrue(runnable);
    }

    @Test
    public void testWildcard() {
        TestListResolver tlr = TestListResolver.optionallyWildcardFilter(new TestListResolver((String) null));
        assertThat(tlr, is(new TestListResolver("**/*.class")));
        assertThat(tlr.isWildcard(), is(true));
        assertThat(tlr.isEmpty(), is(false));

        tlr = TestListResolver.optionallyWildcardFilter(new TestListResolver("**/**/MethodLessPattern.class"));
        assertThat(tlr, is(new TestListResolver("**/*.class")));
        assertThat(tlr.isWildcard(), is(true));
        assertThat(tlr.isEmpty(), is(false));
    }

    @Test
    public void testRegexRuleViolationQuotedHashMark() {
        assertThrows(IllegalArgumentException.class, () -> new TestListResolver("%regex[.\\Q#\\E.]"));
    }

    @Test
    public void testRegexRuleViolationEnclosedMethodSeparator() {
        assertThrows(IllegalArgumentException.class, () -> new TestListResolver("%regex[(.|.#.)]"));
    }

    @Test
    public void testRegexRuleViolationMultipleHashmarkWithClassConstraint() {
        assertThrows(IllegalArgumentException.class, () -> new TestListResolver("%regex[.*#.|#.]"));
    }

    @Test
    public void testRegexRuleViolationMultipleHashmarkForMethods() {
        assertThrows(IllegalArgumentException.class, () -> new TestListResolver("%regex[#.|#.]"));
    }

    @Test
    public void testRegexRuleViolationInvalidClassPattern() {
        assertThrows(IllegalArgumentException.class, () -> new TestListResolver("%regex[.(.]").shouldRun("x", "x"));
    }

    @Test
    public void testRegexRuleViolationInvalidMethodPattern() {
        assertThrows(IllegalArgumentException.class, () -> new TestListResolver("%regex[#.(.]"));
    }

    @Test
    public void testIndexOfParameterizedTest() {
        TestListResolver resolver = new TestListResolver("MyTest#test[1]");
        assertTrue(resolver.shouldRun("pkg/MyTest.class", "test", "test[1]"));
        assertFalse(resolver.shouldRun("pkg/MyTest.class", "test", "test[0]"));
        assertFalse(resolver.shouldRun("pkg/MyTest.class", "test", "test[10]"));
        assertFalse(resolver.shouldRun("pkg/MyTest.class", "anotherTest", "anotherTest[1]"));
    }

    @Test
    public void testAnyIndexOfParameterizedTest() {
        TestListResolver resolver = new TestListResolver("MyTest#test[*]");
        assertTrue(resolver.shouldRun("pkg/MyTest.class", "test", "test[0]"));
        assertTrue(resolver.shouldRun("pkg/MyTest.class", "test", "test[1]"));
        assertFalse(resolver.shouldRun("pkg/MyTest.class", "anotherTest", "anotherTest[1]"));
    }

    @Test
    public void testIndexOfParameterizedTestWithCustomName() {
        TestListResolver resolver = new TestListResolver("MyTest#test[5:*]");
        assertTrue(resolver.shouldRun("pkg/MyTest.class", "test", "test[5: fib(5)=5]"));
        assertFalse(resolver.shouldRun("pkg/MyTest.class", "test", "test[6: fib(6)=8]"));
    }

    @Test
    public void testMethodNameSelectsEveryIndexOfParameterizedTest() {
        TestListResolver resolver = new TestListResolver("MyTest#test");
        assertTrue(resolver.shouldRun("pkg/MyTest.class", "test", "test[0]"));
        assertTrue(resolver.shouldRun("pkg/MyTest.class", "test", "test[1]"));
    }

    @Test
    public void testExcludedIndexOfParameterizedTest() {
        TestListResolver resolver = new TestListResolver("MyTest, !MyTest#test[1]");
        assertTrue(resolver.shouldRun("pkg/MyTest.class", "test", "test[0]"));
        assertFalse(resolver.shouldRun("pkg/MyTest.class", "test", "test[1]"));
        assertTrue(resolver.shouldRun("pkg/MyTest.class", "anotherTest", "anotherTest[1]"));
    }

    @Test
    public void testExcludedMethodNameExcludesEveryIndexOfParameterizedTest() {
        TestListResolver resolver = new TestListResolver("!MyTest#test");
        assertFalse(resolver.shouldRun("pkg/MyTest.class", "test", "test[0]"));
        assertFalse(resolver.shouldRun("pkg/MyTest.class", "test", "test[1]"));
        assertTrue(resolver.shouldRun("pkg/MyTest.class", "anotherTest", "anotherTest[1]"));
    }

    private static final String OUTER = "pkg/MyTest.class";

    private static final String INNER = "pkg/MyTest$Inner.class";

    private static final String DEEP = "pkg/MyTest$Inner$Deep.class";

    private static final List<String> IN_OUTER = singletonList(OUTER);

    private static final List<String> IN_INNER = asList(OUTER, INNER);

    @Test
    public void testNestedClassOfEntryWithoutMethodRunsNextToEntryWithMethod() {
        TestListResolver resolver = new TestListResolver("MyTest,OtherTest#one");
        assertFalse(resolver.shouldRun(INNER, "nested"));
        assertTrue(resolver.shouldRun(INNER, "nested", null, IN_OUTER));
        assertTrue(resolver.shouldRun(DEEP, "deep", null, IN_INNER));
        assertTrue(resolver.shouldRun(OUTER, "plain", null, Collections.<String>emptyList()));
        assertTrue(resolver.shouldRun("pkg/OtherTest.class", "one", null, Collections.<String>emptyList()));
        assertFalse(resolver.shouldRun("pkg/OtherTest.class", "two", null, Collections.<String>emptyList()));
    }

    @Test
    public void testNestedClassOfEntryWithoutMethodDoesNotMatchSimilarName() {
        TestListResolver resolver = new TestListResolver("MyTest,OtherTest#one");
        assertFalse(resolver.shouldRun("pkg/MyTestX$Inner.class", "nested", null, singletonList("pkg/MyTestX.class")));
        assertFalse(resolver.shouldRun("pkg/Other$Inner.class", "nested", null, singletonList("pkg/Other.class")));
    }

    @Test
    public void testNestedClassOfEntryWithMethodDoesNotRun() {
        TestListResolver resolver = new TestListResolver("MyTest#plain");
        assertTrue(resolver.shouldRun(OUTER, "plain", null, Collections.<String>emptyList()));
        assertFalse(resolver.shouldRun(INNER, "nested", null, IN_OUTER));
        assertFalse(resolver.shouldRun(INNER, "plain", null, IN_OUTER));
        // an entry with a method only has no class that could take in a nested class
        TestListResolver methodOnly = new TestListResolver("#nested*");
        assertTrue(methodOnly.shouldRun(INNER, "nested", null, IN_OUTER));
        assertFalse(methodOnly.shouldRun(INNER, "plain", null, IN_OUTER));
        assertFalse(new TestListResolver("MyTest#plain,OtherTest#one").shouldRun(INNER, "nested", null, IN_OUTER));
    }

    @Test
    public void testNestedClassOfIncludedClassAlongsideOtherEntryWithMethod() {
        TestListResolver resolver = new TestListResolver("MyTest#plain,MyTest$Inner");
        assertTrue(resolver.shouldRun(INNER, "nested", null, IN_OUTER));
        assertTrue(resolver.shouldRun(DEEP, "deep", null, IN_INNER));
        assertFalse(resolver.shouldRun(OUTER, "other", null, Collections.<String>emptyList()));
    }

    @Test
    public void testExcludeOfNestedClassWinsOverIncludeOfEnclosingClass() {
        TestListResolver resolver = new TestListResolver("MyTest,!MyTest$Inner,OtherTest#one");
        assertTrue(resolver.shouldRun(OUTER, "plain", null, Collections.<String>emptyList()));
        assertFalse(resolver.shouldRun(INNER, "nested", null, IN_OUTER));
        assertFalse(resolver.shouldRun(DEEP, "deep", null, IN_INNER));

        resolver = new TestListResolver("MyTest,!MyTest$Inner$Deep,OtherTest#one");
        assertTrue(resolver.shouldRun(INNER, "nested", null, IN_OUTER));
        assertFalse(resolver.shouldRun(DEEP, "deep", null, IN_INNER));
    }

    @Test
    public void testExcludedMethodOfEnclosingClassDoesNotLeaveOutNestedClass() {
        TestListResolver resolver = new TestListResolver("MyTest,!MyTest#plain");
        assertFalse(resolver.shouldRun(OUTER, "plain", null, Collections.<String>emptyList()));
        assertTrue(resolver.shouldRun(INNER, "nested", null, IN_OUTER));
        // the method name of the exclude is not looked for in the nested class
        resolver = new TestListResolver("MyTest,!MyTest#nested");
        assertTrue(resolver.shouldRun(INNER, "nested", null, IN_OUTER));
        // but an exclude of the nested class method is
        resolver = new TestListResolver("MyTest,!MyTest$Inner#nested");
        assertFalse(resolver.shouldRun(INNER, "nested", null, IN_OUTER));
        assertTrue(resolver.shouldRun(DEEP, "deep", null, IN_INNER));
    }

    @Test
    public void testExplicitNestedEntryRunsAlthoughEnclosingClassIsExcluded() {
        TestListResolver resolver = new TestListResolver("!MyTest,MyTest$Inner#nested");
        assertTrue(resolver.shouldRun(INNER, "nested", null, IN_OUTER));
        assertFalse(resolver.shouldRun(INNER, "other", null, IN_OUTER));

        resolver = new TestListResolver("MyTest$Inner,!MyTest,OtherTest#one");
        assertTrue(resolver.shouldRun(INNER, "nested", null, IN_OUTER));
        assertTrue(resolver.shouldRun(DEEP, "deep", null, IN_INNER));
    }

    @Test
    public void testNestedClassWithRegexAndWildcardEntries() {
        TestListResolver resolver = new TestListResolver("%regex[.*MyTest.class],OtherTest#one");
        assertTrue(resolver.shouldRun(INNER, "nested", null, IN_OUTER));
        resolver = new TestListResolver("My*,OtherTest#one");
        assertTrue(resolver.shouldRun(INNER, "nested", null, IN_OUTER));
    }

    @Test
    public void testNestedClassWithIndexOfParameterizedTest() {
        TestListResolver resolver = new TestListResolver("MyTest,!MyTest$Inner#test[1],OtherTest#one");
        assertTrue(resolver.shouldRun(INNER, "test", "test[0]", IN_OUTER));
        assertFalse(resolver.shouldRun(INNER, "test", "test[1]", IN_OUTER));
    }

    @Test
    public void testNestedClassWithEmptyResolver() {
        assertTrue(TestListResolver.getEmptyTestListResolver().shouldRun(INNER, "nested", null, IN_OUTER));
    }

    private static Set<ResolvedTest> resolveClass(String patterns) {
        Set<ResolvedTest> resolved = new HashSet<>();
        for (String pattern : patterns.split(",")) {
            resolved.add(new ResolvedTest(CLASS, pattern, false));
        }
        return resolved;
    }
}
