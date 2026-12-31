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
package org.apache.maven.plugin.surefire.lastfailed;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.apache.maven.plugin.surefire.booterclient.ForkStarter;
import org.apache.maven.plugin.surefire.lastfailed.LastFailedTests.Selection;
import org.apache.maven.plugin.surefire.log.api.NullConsoleLogger;
import org.apache.maven.surefire.api.testset.TestListResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Arrays.asList;
import static java.util.Collections.singletonList;
import static org.assertj.core.api.Assertions.assertThat;

class LastFailedTestsResolverTest {
    private static final TestListResolver NO_FILTER = TestListResolver.getEmptyTestListResolver();

    @TempDir
    Path tempDir;

    private File reportsDirectory;

    private RunInProgressMarker marker;

    @BeforeEach
    void setUp() {
        reportsDirectory = tempDir.resolve("surefire-reports").toFile();
        assertThat(reportsDirectory.mkdirs()).isTrue();
        marker = RunInProgressMarker.of(reportsDirectory);
    }

    @Test
    void runsAllWithoutPreviousReports() {
        LastFailedTests result = resolve(singletonList("pkg.FooTest"), NO_FILTER);

        assertThat(result.getSelection()).isEqualTo(Selection.RUN_ALL);
    }

    @Test
    void runsAllWhenTheReportsDirectoryIsMissing() {
        File missing = new File(reportsDirectory, "missing");
        LastFailedTests result = new LastFailedTestsResolver(
                        missing, RunInProgressMarker.of(missing), null, false, false, new NullConsoleLogger())
                .resolve(singletonList("pkg.FooTest"), NO_FILTER);

        assertThat(result.getSelection()).isEqualTo(Selection.RUN_ALL);
    }

    @Test
    void picksFailuresAndErrors() throws IOException {
        report("pkg.FooTest", passed("pkg.FooTest", "a"), failed("pkg.FooTest", "b"), error("pkg.FooTest", "c"));
        report("pkg.BarTest", passed("pkg.BarTest", "a"));

        LastFailedTests result = resolve(asList("pkg.FooTest", "pkg.BarTest"), NO_FILTER);

        assertThat(result.getSelection()).isEqualTo(Selection.SOME);
        assertThat(result.getTests()).isEqualTo("pkg.FooTest#b+c");
        assertThat(result.getFailedMethods()).isEqualTo(2);
        assertThat(result.getFailedClasses()).isZero();
        assertThat(result.getUnfinishedClasses()).isZero();

        TestListResolver filter = new TestListResolver(result.getTests());
        assertThat(filter.shouldRun("pkg/FooTest.class", "b")).isTrue();
        assertThat(filter.shouldRun("pkg/FooTest.class", "c")).isTrue();
        assertThat(filter.shouldRun("pkg/FooTest.class", "a")).isFalse();
        assertThat(filter.shouldRun("pkg/BarTest.class", null)).isFalse();
    }

    @Test
    void picksFailuresAndErrorsWithoutType() throws IOException {
        // Surefire leaves the type out when a test fails without an exception
        report(
                "pkg.FooTest",
                testCase("pkg.FooTest", "a", "<failure/>"),
                testCase("pkg.FooTest", "b", "<error/>"),
                passed("pkg.FooTest", "c"));

        LastFailedTests result = resolve(singletonList("pkg.FooTest"), NO_FILTER);

        assertThat(result.getTests()).isEqualTo("pkg.FooTest#a+b");
    }

    @Test
    void leavesOutFlakyAndSkippedTests() throws IOException {
        report("pkg.FooTest", flaky("pkg.FooTest", "a"), skipped("pkg.FooTest", "b"), passed("pkg.FooTest", "c"));

        LastFailedTests result = resolve(singletonList("pkg.FooTest"), NO_FILTER);

        assertThat(result.getSelection()).isEqualTo(Selection.NOTHING);
    }

    @Test
    void picksClassesSkippedAfterTooManyFailures() throws IOException {
        report("pkg.FooTest", failed("pkg.FooTest", "a"));
        report(
                "pkg.BarTest",
                testCase("pkg.BarTest", "pkg.BarTest", "<skipped message=\"" + ForkStarter.NOT_STARTED + "\"/>"));

        LastFailedTests result = resolve(asList("pkg.FooTest", "pkg.BarTest"), NO_FILTER);

        assertThat(result.getTests()).isEqualTo("pkg.BarTest,pkg.FooTest");
        assertThat(result.getUnfinishedClasses()).isEqualTo(1);
    }

    @Test
    void ignoresTheReportOfASkippedClassThatRanSince() throws IOException {
        report(
                "pkg.FooTest",
                testCase("pkg.FooTest", "pkg.FooTest", "<skipped message=\"" + ForkStarter.NOT_STARTED + "\"/>"));
        // usePhrasedFileName
        report("Orders", passed("pkg.FooTest", "a"));
        File skipped = new File(reportsDirectory, "TEST-pkg.FooTest.xml");
        assertThat(skipped.setLastModified(skipped.lastModified() - 60_000L)).isTrue();

        assertThat(resolve(singletonList("pkg.FooTest"), NO_FILTER).getSelection())
                .isEqualTo(Selection.NOTHING);
    }

    @Test
    void trimsParameterizedNames() throws IOException {
        report(
                "pkg.FooTest",
                failed("pkg.FooTest", "square(int, int)[1]"),
                failed("pkg.FooTest", "square(int, int)[2]"));
        report("pkg.BarTest", failed("pkg.BarTest", "test[0]"));

        LastFailedTests result = resolve(asList("pkg.FooTest", "pkg.BarTest"), NO_FILTER);

        assertThat(result.getTests()).isEqualTo("pkg.BarTest#test,pkg.FooTest#square");
        assertThat(result.getFailedMethods()).isEqualTo(2);
    }

    @Test
    void runsTheWholeClassWhenItFailedOutsideATest() throws IOException {
        report("pkg.FooTest", failed("pkg.FooTest", "b"), error("pkg.FooTest", "initializationError"));
        report("pkg.BarTest", error("pkg.BarTest", "executionError"));

        LastFailedTests result = resolve(asList("pkg.FooTest", "pkg.BarTest"), NO_FILTER);

        assertThat(result.getTests()).isEqualTo("pkg.BarTest,pkg.FooTest");
        assertThat(result.getFailedClasses()).isEqualTo(2);
        assertThat(result.getFailedMethods()).isZero();
    }

    @Test
    void runsTheWholeClassWhenTheNameIsNotAJavaMethod() throws IOException {
        report("pkg.FooTest", failed("pkg.FooTest", "should add a, b and c"));

        LastFailedTests result = resolve(singletonList("pkg.FooTest"), NO_FILTER);

        assertThat(result.getTests()).isEqualTo("pkg.FooTest");
        assertThat(result.getFailedClasses()).isEqualTo(1);
    }

    @Test
    void keepsTheBinaryNameOfNestedClasses() throws IOException {
        report("pkg.FooTest", failed("pkg.FooTest$Inner", "m"));

        LastFailedTests result = resolve(singletonList("pkg.FooTest"), NO_FILTER);

        assertThat(result.getTests()).isEqualTo("pkg.FooTest$Inner#m");
        assertThat(new TestListResolver(result.getTests()).shouldRun("pkg/FooTest$Inner.class", "m"))
                .isTrue();
    }

    @Test
    void keepsNestedFailuresInsideTheTestParameter() throws IOException {
        report("pkg.FooTest", failed("pkg.FooTest$Inner", "m"));
        report("pkg.BarTest", failed("pkg.BarTest$Inner", "m"));
        List<String> scannedClasses = asList("pkg.FooTest", "pkg.BarTest");

        // -Dtest=FooTest runs the nested classes of FooTest too
        LastFailedTests result = resolve(scannedClasses, new TestListResolver("FooTest"));
        assertThat(result.getTests()).isEqualTo("pkg.FooTest$Inner#m");

        result = resolve(scannedClasses, new TestListResolver("FooTest#other"));
        assertThat(result.getSelection()).isEqualTo(Selection.NOTHING);
    }

    @Test
    void runsTheWholeNestedClassWhenItFailedOutsideATest() throws IOException {
        report("pkg.FooTest", error("pkg.FooTest$Inner", "initializationError"));

        LastFailedTests result = resolve(singletonList("pkg.FooTest"), new TestListResolver("FooTest"));

        assertThat(result.getTests()).isEqualTo("pkg.FooTest$Inner");
        assertThat(result.getFailedClasses()).isEqualTo(1);
    }

    @Test
    void keepsNestedFailuresWhenTheTestParameterNamesMethodsOfOtherClasses() throws IOException {
        report("pkg.FooTest", failed("pkg.FooTest$Inner", "m"), error("pkg.FooTest$Other", "initializationError"));
        report("pkg.BarTest", failed("pkg.BarTest", "x"));
        List<String> scannedClasses = asList("pkg.FooTest", "pkg.BarTest");

        // the fork's method filter takes in the nested classes of FooTest, as -Dtest=FooTest does
        assertThat(resolve(scannedClasses, new TestListResolver("FooTest,BarTest#x"))
                        .getTests())
                .isEqualTo("pkg.FooTest$Other,pkg.BarTest#x,pkg.FooTest$Inner#m");
        // FooTest#m names a method of FooTest only, the nested classes are not part of it
        assertThat(resolve(scannedClasses, new TestListResolver("FooTest#m")).getSelection())
                .isEqualTo(Selection.NOTHING);
        // an exclude of the nested class wins
        assertThat(resolve(scannedClasses, new TestListResolver("FooTest,!FooTest$Inner,BarTest#x"))
                        .getTests())
                .isEqualTo("pkg.FooTest$Other,pkg.BarTest#x,!FooTest$Inner");
    }

    @Test
    void keepsTheExcludesOfNestedClasses() throws IOException {
        report("pkg.FooTest", failed("pkg.FooTest$Inner", "m"), failed("pkg.FooTest$Inner$Deep", "n"));

        LastFailedTests result = resolve(singletonList("pkg.FooTest"), new TestListResolver("FooTest,!FooTest$Inner"));

        // the exclude goes to the next run too, so FooTest$Inner#m would be left out there.
        // FooTest$Inner$Deep sits inside the excluded class, so it's left out as well.
        assertThat(result.getSelection()).isEqualTo(Selection.NOTHING);

        // also when a wildcard takes FooTest$Inner$Deep in, or when there are only excludes
        assertThat(resolve(singletonList("pkg.FooTest"), new TestListResolver("FooTest*,!FooTest$Inner"))
                        .getSelection())
                .isEqualTo(Selection.NOTHING);
        assertThat(resolve(singletonList("pkg.FooTest"), new TestListResolver("!FooTest$Inner"))
                        .getSelection())
                .isEqualTo(Selection.NOTHING);
    }

    @Test
    void picksTheSameTestsEveryTime() throws IOException {
        // FooTest$A is in two reports: in the one of FooTest, which runs whole, and in its own
        report("pkg.FooTest", error("pkg.FooTest", "executionError"), failed("pkg.FooTest$A", "m"));
        report("pkg.FooTest$A", failed("pkg.FooTest$A", "m"));

        Set<String> results = new HashSet<>();
        for (int i = 0; i < 20; i++) {
            results.add(resolve(singletonList("pkg.FooTest"), NO_FILTER).getTests());
        }

        assertThat(results).containsExactly("pkg.FooTest");
    }

    @Test
    void leavesOutNestedClassesWithTheirOwnReport() throws IOException {
        // a static nested class, or a class with a $ in its name, runs on its own and not with FooTest
        report("pkg.FooTest$SlowTest", failed("pkg.FooTest$SlowTest", "m"));

        LastFailedTests result = resolve(singletonList("pkg.FooTest"), new TestListResolver("FooTest"));

        assertThat(result.getSelection()).isEqualTo(Selection.NOTHING);
    }

    @Test
    void runsTheNestedClassesOfAWholeClass() throws IOException {
        report("pkg.FooTest", error("pkg.FooTest", "executionError"), failed("pkg.FooTest$Inner", "m"));

        // FooTest runs whole, FooTest$Inner with it. Naming FooTest$Inner#m would leave its other tests out.
        assertThat(resolve(singletonList("pkg.FooTest"), new TestListResolver("FooTest"))
                        .getTests())
                .isEqualTo("pkg.FooTest");
        assertThat(resolve(singletonList("pkg.FooTest"), NO_FILTER).getTests()).isEqualTo("pkg.FooTest");

        // naming BarTest#x would turn on the fork's method filter and leave out FooTest$Inner, so BarTest runs whole
        // too, BarTest$Inner with it
        report("pkg.BarTest", failed("pkg.BarTest", "x"), failed("pkg.BarTest$Inner", "y"));
        LastFailedTests result = resolve(asList("pkg.FooTest", "pkg.BarTest"), NO_FILTER);
        assertThat(result.getTests()).isEqualTo("pkg.FooTest,pkg.BarTest");
        assertThat(result.getFailedMethods()).isEqualTo(2);
    }

    @Test
    void runsWholeClassesWhenTheBeforeAllOfAClassFailed() throws IOException {
        // the @BeforeAll of FooTest failed, so its nested classes never ran and the report doesn't list them
        report("pkg.FooTest", error("pkg.FooTest", "initializationError"));
        report("pkg.BarTest", failed("pkg.BarTest", "x"), passed("pkg.BarTest", "z"));

        LastFailedTests result = resolve(asList("pkg.FooTest", "pkg.BarTest"), NO_FILTER);

        // naming BarTest#x would turn on the fork's method filter and leave out the nested tests of FooTest
        assertThat(result.getTests()).isEqualTo("pkg.FooTest,pkg.BarTest");
        assertThat(new TestListResolver(result.getTests()).hasMethodPatterns()).isFalse();
        assertThat(result.getFailedClasses()).isEqualTo(1);
        assertThat(result.getFailedMethods()).isEqualTo(1);
    }

    @Test
    void runsWholeClassesWhenTheBeforeAllOfANestedClassFailed() throws IOException {
        // the @BeforeAll of FooTest$Inner failed, so FooTest$Inner$Deeper never ran and the report doesn't list it
        report("pkg.FooTest", passed("pkg.FooTest", "a"), error("pkg.FooTest$Inner", "initializationError"));
        report("pkg.BarTest", failed("pkg.BarTest", "x"));

        LastFailedTests result = resolve(asList("pkg.FooTest", "pkg.BarTest"), NO_FILTER);

        assertThat(result.getTests()).isEqualTo("pkg.FooTest$Inner,pkg.BarTest");
        assertThat(new TestListResolver(result.getTests()).hasMethodPatterns()).isFalse();
    }

    @Test
    void runsAllNestedTestsOfAWholeClassNextToOtherFailures() throws IOException {
        report(
                "pkg.FooTest",
                passed("pkg.FooTest", "a"),
                error("pkg.FooTest", "executionError"),
                failed("pkg.FooTest$Inner", "m"),
                passed("pkg.FooTest$Inner", "other"),
                passed("pkg.FooTest$Other", "y"));
        report("pkg.BarTest", failed("pkg.BarTest", "x"), passed("pkg.BarTest", "z"));
        List<String> scannedClasses = asList("pkg.FooTest", "pkg.BarTest");

        LastFailedTests result = resolve(scannedClasses, new TestListResolver("FooTest,BarTest"));

        // no method named, so the fork's method filter stays off and FooTest runs with all its nested classes.
        // BarTest#z runs again too, that's the price.
        assertThat(result.getTests()).isEqualTo("pkg.FooTest,pkg.BarTest");
        assertThat(result.getFailedMethods()).isEqualTo(1);

        // the exclude goes to the next run too
        result = resolve(scannedClasses, new TestListResolver("FooTest,BarTest,!FooTest$Other"));
        assertThat(result.getTests()).isEqualTo("pkg.FooTest,pkg.BarTest,!FooTest$Other");
        TestListResolver filter = new TestListResolver(result.getTests());
        assertThat(filter.shouldRun("pkg/FooTest$Other.class", "y")).isFalse();

        // with a method in -Dtest for another class, FooTest still runs with its nested classes. Naming
        // FooTest$Inner#m as well is not needed then, but it does no harm.
        assertThat(resolve(scannedClasses, new TestListResolver("FooTest,BarTest#x"))
                        .getTests())
                .isEqualTo("pkg.FooTest,pkg.BarTest#x,pkg.FooTest$Inner#m");
    }

    @Test
    void runsAllNestedTestsOfAnUnfinishedClassNextToOtherFailures() throws IOException {
        marker.write(asList("pkg.FooTest", "pkg.BarTest"));
        long runStart = System.currentTimeMillis() - 60_000;
        assertThat(marker.getFile().setLastModified(runStart)).isTrue();
        // BarTest finished before the run stopped, FooTest never did and has no report
        setLastModified(report("pkg.BarTest", failed("pkg.BarTest", "x")), runStart + 10_000);
        List<String> scannedClasses = asList("pkg.FooTest", "pkg.BarTest");
        TestListResolver userFilter = new TestListResolver("FooTest,BarTest");

        LastFailedTests result = resolve(scannedClasses, userFilter);

        // FooTest$* would also pick a static FooTest$SlowTest, which -Dtest=FooTest,BarTest left out
        assertThat(result.getTests()).isEqualTo("pkg.FooTest,pkg.BarTest");
        assertThat(result.getUnfinishedClasses()).isEqualTo(1);
        assertThat(result.getFailedMethods()).isEqualTo(1);
        TestListResolver filter = new TestListResolver(result.getTests());
        assertThat(filter.hasMethodPatterns()).isFalse();
        assertThat(filter.shouldRun("pkg/FooTest$SlowTest.class", null)).isFalse();

        // a report from an earlier run, filtered on a method, doesn't list all the nested classes either
        setLastModified(report("pkg.FooTest", passed("pkg.FooTest$Inner", "m")), runStart - 10_000);
        assertThat(resolve(scannedClasses, userFilter).getTests()).isEqualTo("pkg.FooTest,pkg.BarTest");
    }

    @Test
    void removesTheReportNameSuffix() throws IOException {
        report("pkg.FooTest-jdk17", failed("pkg.FooTest(jdk17)", "b"));

        LastFailedTests result = new LastFailedTestsResolver(
                        reportsDirectory, marker, "jdk17", false, false, new NullConsoleLogger())
                .resolve(singletonList("pkg.FooTest"), NO_FILTER);

        assertThat(result.getTests()).isEqualTo("pkg.FooTest#b");
    }

    @Test
    void runsFailuresNestedInTheSelectedNestedClass() throws IOException {
        report("pkg.FooTest", failed("pkg.FooTest$Inner$Deep", "m"));

        // -Dtest=FooTest$Inner runs FooTest$Inner$Deep too
        LastFailedTests result = resolve(singletonList("pkg.FooTest$Inner"), new TestListResolver("FooTest$Inner"));

        assertThat(result.getTests()).isEqualTo("pkg.FooTest$Inner$Deep#m");
    }

    @Test
    void runsTheNestedClassesOfAWholeNestedClass() throws IOException {
        report("pkg.FooTest", error("pkg.FooTest$Inner", "executionError"), failed("pkg.FooTest$Inner$Deep", "m"));

        LastFailedTests result = resolve(singletonList("pkg.FooTest"), new TestListResolver("FooTest"));

        assertThat(result.getTests()).isEqualTo("pkg.FooTest$Inner");
    }

    @Test
    void leavesNestedFailuresOutWhenTheReportIsNamedOtherwise() throws IOException {
        // usePhrasedFileName: the report is named after a display name, so we can't tell how FooTest$Inner ran
        report("Orders", failed("pkg.FooTest$Inner", "m"));

        LastFailedTests result = resolve(singletonList("pkg.FooTest"), new TestListResolver("FooTest"));

        assertThat(result.getSelection()).isEqualTo(Selection.NOTHING);
    }

    @Test
    void keepsNestedFailuresWithAReportNameSuffix() throws IOException {
        report("pkg.FooTest-jdk17", failed("pkg.FooTest$Inner(jdk17)", "m"));

        LastFailedTests result = new LastFailedTestsResolver(
                        reportsDirectory, marker, "jdk17", false, false, new NullConsoleLogger())
                .resolve(singletonList("pkg.FooTest"), new TestListResolver("FooTest"));

        assertThat(result.getTests()).isEqualTo("pkg.FooTest$Inner#m");
    }

    @Test
    void keepsNestedFailuresWithASuffixThatIsNoValidFileName() throws IOException {
        // the report file name has the brackets of the suffix replaced, the class names in it don't
        report("pkg.FooTest-jdk_17_", failed("pkg.FooTest$Inner(jdk(17))", "m"));

        LastFailedTests result = new LastFailedTestsResolver(
                        reportsDirectory, marker, "jdk(17)", false, false, new NullConsoleLogger())
                .resolve(singletonList("pkg.FooTest"), new TestListResolver("FooTest"));

        assertThat(result.getTests()).isEqualTo("pkg.FooTest$Inner#m");
    }

    @Test
    void ignoresClassesThatAreNotPartOfThisRun() throws IOException {
        report("pkg.GoneTest", failed("pkg.GoneTest", "a"));
        report("pkg.FooTest", passed("pkg.FooTest", "a"));

        LastFailedTests result = resolve(singletonList("pkg.FooTest"), NO_FILTER);

        assertThat(result.getSelection()).isEqualTo(Selection.NOTHING);
    }

    @Test
    void staysInsideTheMethodsOfTheTestParameter() throws IOException {
        report("pkg.FooTest", failed("pkg.FooTest", "a"), failed("pkg.FooTest", "b"));

        LastFailedTests result = resolve(singletonList("pkg.FooTest"), new TestListResolver("FooTest#a"));

        assertThat(result.getTests()).isEqualTo("pkg.FooTest#a");
    }

    @Test
    void keepsTheExcludesOfTheTestParameter() throws IOException {
        report("pkg.FooTest", failed("pkg.FooTest", "a"), failed("pkg.FooTest", "slow"));

        LastFailedTests result =
                resolve(singletonList("pkg.FooTest"), new TestListResolver("Foo*, !FooTest#slow, !FooSlowTest"));

        assertThat(result.getTests()).isEqualTo("pkg.FooTest#a,!FooTest#slow,!FooSlowTest");
        TestListResolver filter = new TestListResolver(result.getTests());
        assertThat(filter.shouldRun("pkg/FooTest.class", "a")).isTrue();
        assertThat(filter.shouldRun("pkg/FooSlowTest.class", null)).isFalse();
    }

    @Test
    void runsClassesThatDidNotFinishWhenThePreviousRunStoppedEarly() throws IOException {
        marker.write(asList("pkg.ATest", "pkg.BTest", "pkg.CTest"));
        long runStart = System.currentTimeMillis() - 60_000;
        assertThat(marker.getFile().setLastModified(runStart)).isTrue();
        // ATest finished before the run stopped
        setLastModified(report("pkg.ATest", passed("pkg.ATest", "a")), runStart + 10_000);
        // BTest only has an older report, from an earlier run
        setLastModified(report("pkg.BTest", failed("pkg.BTest", "b")), runStart - 10_000);
        // CTest has no report at all

        LastFailedTests result = resolve(asList("pkg.ATest", "pkg.BTest", "pkg.CTest"), NO_FILTER);

        assertThat(result.getTests()).isEqualTo("pkg.BTest,pkg.CTest");
        assertThat(result.getUnfinishedClasses()).isEqualTo(2);
        assertThat(result.getFailedMethods()).isZero();
    }

    @Test
    void ignoresClassesWithoutReportsWhenThePreviousRunFinished() throws IOException {
        // e.g. an abstract base class named *Test never gets a report
        report("pkg.ATest", passed("pkg.ATest", "a"));

        LastFailedTests result = resolve(asList("pkg.ATest", "pkg.AbstractBaseTest"), NO_FILTER);

        assertThat(result.getSelection()).isEqualTo(Selection.NOTHING);
    }

    @Test
    void runsEverythingTheStoppedRunWantedWhenNoReportWasWritten() throws IOException {
        marker.write(asList("pkg.ATest", "pkg.BTest"));

        LastFailedTests result = resolve(asList("pkg.ATest", "pkg.BTest", "pkg.NewTest"), NO_FILTER);

        assertThat(result.getTests()).isEqualTo("pkg.ATest,pkg.BTest");
    }

    @Test
    void narrowsUnfinishedClassesToTheMethodsOfTheTestParameter() throws IOException {
        marker.write(singletonList("pkg.FooTest"));

        LastFailedTests result = resolve(singletonList("pkg.FooTest"), new TestListResolver("FooTest#a+b"));

        assertThat(result.getTests()).isEqualTo("pkg.FooTest#a,pkg.FooTest#b");
        TestListResolver filter = new TestListResolver(result.getTests());
        assertThat(filter.shouldRun("pkg/FooTest.class", "a")).isTrue();
        assertThat(filter.shouldRun("pkg/FooTest.class", "c")).isFalse();
    }

    @Test
    void leavesOutUnfinishedClassesOutsideTheTestParameter() throws IOException {
        // the stopped run wrote no report, so nothing says FooTest$SlowTest runs with FooTest
        marker.write(singletonList("pkg.FooTest$SlowTest"));

        LastFailedTests result = resolve(singletonList("pkg.FooTest"), new TestListResolver("FooTest"));

        assertThat(result.getSelection()).isEqualTo(Selection.NOTHING);
    }

    @Test
    void runsTheWholeUnfinishedClassWhenTheTestParameterUsesARegex() throws IOException {
        marker.write(singletonList("pkg.FooTest"));

        LastFailedTests result = resolve(singletonList("pkg.FooTest"), new TestListResolver("%regex[.*FooTest.*#a.*]"));

        assertThat(result.getTests()).isEqualTo("pkg.FooTest");
    }

    @Test
    void skipsReportsThatCantBeRead() throws IOException {
        Files.write(reportsDirectory.toPath().resolve("TEST-pkg.BrokenTest.xml"), "<testsuite".getBytes(UTF_8));
        report("pkg.FooTest", failed("pkg.FooTest", "b"));

        LastFailedTests result = resolve(asList("pkg.FooTest", "pkg.BrokenTest"), NO_FILTER);

        assertThat(result.getTests()).isEqualTo("pkg.FooTest#b");
    }

    @Test
    void runsAllWhenReportsUseDisplayNamesForClasses() throws IOException {
        report("pkg.FooTest", failed("Foo display name", "b"));

        LastFailedTests result = new LastFailedTestsResolver(
                        reportsDirectory, marker, null, true, false, new NullConsoleLogger())
                .resolve(singletonList("pkg.FooTest"), NO_FILTER);

        assertThat(result.getSelection()).isEqualTo(Selection.RUN_ALL);
    }

    @Test
    void runsWholeClassesWhenReportsUseDisplayNamesForMethods() throws IOException {
        report("pkg.FooTest", failed("pkg.FooTest", "adds two numbers"));

        LastFailedTests result = new LastFailedTestsResolver(
                        reportsDirectory, marker, null, false, true, new NullConsoleLogger())
                .resolve(singletonList("pkg.FooTest"), NO_FILTER);

        assertThat(result.getTests()).isEqualTo("pkg.FooTest");
    }

    @Test
    void readsTheMethodName() {
        assertThat(LastFailedTestsResolver.toMethodName("test", "pkg.FooTest")).isEqualTo("test");
        assertThat(LastFailedTestsResolver.toMethodName(" test(String)[1] ", "pkg.FooTest"))
                .isEqualTo("test");
        assertThat(LastFailedTestsResolver.toMethodName("test[0]", "pkg.FooTest"))
                .isEqualTo("test");
        assertThat(LastFailedTestsResolver.toMethodName("FooTest", "pkg.FooTest"))
                .isNull();
        assertThat(LastFailedTestsResolver.toMethodName("pkg.FooTest", "pkg.FooTest"))
                .isNull();
        assertThat(LastFailedTestsResolver.toMethodName("initializationError", "pkg.FooTest"))
                .isNull();
        assertThat(LastFailedTestsResolver.toMethodName("", "pkg.FooTest")).isNull();
        assertThat(LastFailedTestsResolver.toMethodName("1test", "pkg.FooTest")).isNull();
        assertThat(LastFailedTestsResolver.toMethodName("a+b", "pkg.FooTest")).isNull();
    }

    @Test
    void listsTheEnclosingClassesFromTheReportClass() {
        assertThat(LastFailedTestsResolver.enclosingClasses("pkg.A$B$C", "pkg.A"))
                .containsExactly("pkg.A", "pkg.A$B");
        assertThat(LastFailedTestsResolver.enclosingClasses("pkg.A$B", "pkg.A")).containsExactly("pkg.A");
        assertThat(LastFailedTestsResolver.enclosingClasses("pkg.A", "pkg.A")).isEmpty();
        assertThat(LastFailedTestsResolver.enclosingClasses("pkg.AB$C", "pkg.A"))
                .isEmpty();
        assertThat(LastFailedTestsResolver.enclosingClasses("pkg.A$B", "Orders"))
                .isEmpty();
    }

    @Test
    void readsTheTopLevelClass() {
        assertThat(LastFailedTestsResolver.topLevelClass("pkg.FooTest")).isEqualTo("pkg.FooTest");
        assertThat(LastFailedTestsResolver.topLevelClass("pkg.FooTest$A$B")).isEqualTo("pkg.FooTest");
    }

    private LastFailedTests resolve(List<String> scannedClasses, TestListResolver userFilter) {
        return new LastFailedTestsResolver(reportsDirectory, marker, null, false, false, new NullConsoleLogger())
                .resolve(scannedClasses, userFilter);
    }

    private File report(String fileName, String... testCases) throws IOException {
        StringBuilder xml = new StringBuilder();
        xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<testsuite name=\"")
                .append(fileName)
                .append("\" time=\"0.1\" tests=\"")
                .append(testCases.length)
                .append("\">\n");
        Arrays.stream(testCases).forEach(xml::append);
        xml.append("</testsuite>\n");
        File report = new File(reportsDirectory, "TEST-" + fileName + ".xml");
        Files.write(report.toPath(), xml.toString().getBytes(UTF_8));
        return report;
    }

    private static void setLastModified(File file, long time) {
        assertThat(file.setLastModified(time)).isTrue();
    }

    private static String passed(String className, String name) {
        return testCase(className, name, "");
    }

    private static String failed(String className, String name) {
        return testCase(className, name, "<failure message=\"boom\" type=\"java.lang.AssertionError\">trace</failure>");
    }

    private static String error(String className, String name) {
        return testCase(className, name, "<error message=\"boom\" type=\"java.lang.RuntimeException\">trace</error>");
    }

    private static String skipped(String className, String name) {
        return testCase(className, name, "<skipped message=\"disabled\"/>");
    }

    private static String flaky(String className, String name) {
        return testCase(
                className,
                name,
                "<flakyFailure message=\"boom\" type=\"java.lang.AssertionError\">"
                        + "<stackTrace>trace</stackTrace></flakyFailure>");
    }

    private static String testCase(String className, String name, String body) {
        return "  <testcase name=\"" + name + "\" classname=\"" + className + "\" time=\"0.01\">" + body
                + "</testcase>\n";
    }
}
