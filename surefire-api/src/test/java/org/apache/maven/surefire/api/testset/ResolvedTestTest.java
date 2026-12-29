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

import org.junit.jupiter.api.Test;

import static org.apache.maven.surefire.api.testset.ResolvedTest.Type.CLASS;
import static org.apache.maven.surefire.api.testset.ResolvedTest.Type.METHOD;
import static org.apache.maven.surefire.api.testset.ResolvedTest.fromFullyQualifiedClass;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 *
 */
public class ResolvedTestTest {
    @Test
    public void testEmptyClassRegex() {
        ResolvedTest test = new ResolvedTest(CLASS, "  ", true);
        assertNull(test.getTestClassPattern());
        assertNull(test.getTestMethodPattern());
        assertFalse(test.hasTestClassPattern());
        assertFalse(test.hasTestMethodPattern());
        assertTrue(test.isRegexTestClassPattern());
        assertFalse(test.isRegexTestMethodPattern());
        assertTrue(test.isEmpty());
    }

    @Test
    public void testEmptyMethodRegex() {
        ResolvedTest test = new ResolvedTest(METHOD, "  ", true);
        assertNull(test.getTestClassPattern());
        assertNull(test.getTestMethodPattern());
        assertFalse(test.hasTestClassPattern());
        assertFalse(test.hasTestMethodPattern());
        assertFalse(test.isRegexTestClassPattern());
        assertTrue(test.isRegexTestMethodPattern());
        assertTrue(test.isEmpty());
    }

    @Test
    public void testFromFullyQualifiedClass() {
        String classFileName = fromFullyQualifiedClass("my.package.MyTest");
        assertEquals("my/package/MyTest", classFileName);

        classFileName = fromFullyQualifiedClass("my.package.MyTest.class");
        assertEquals("my/package/MyTest.class", classFileName);

        classFileName = fromFullyQualifiedClass("my/package/MyTest.class");
        assertEquals("my/package/MyTest.class", classFileName);

        classFileName = fromFullyQualifiedClass("my/package/MyTest.*");
        assertEquals("my/package/MyTest.*", classFileName);

        classFileName = fromFullyQualifiedClass("my.package.MyTest.*");
        assertEquals("my/package/MyTest.*", classFileName);

        classFileName = fromFullyQualifiedClass("dev.aspectj.*");
        assertEquals("dev/aspectj/*", classFileName);

        classFileName = fromFullyQualifiedClass("dev.*");
        assertEquals("dev/*", classFileName);

        classFileName = fromFullyQualifiedClass("dev.aspectj.**.*");
        assertEquals("dev/aspectj/**/*", classFileName);

        classFileName = fromFullyQualifiedClass("**.*");
        assertEquals("**.*", classFileName);
    }

    @Test
    public void testPackageWildcardMatchesAllClassesInPackage() {
        ResolvedTest test = new ResolvedTest(CLASS, "dev.aspectj.*", false);
        assertTrue(test.matchAsInclusive("dev/aspectj/MyTest.class", null));
        assertTrue(test.matchAsInclusive("dev/aspectj/OtherTest.class", null));
        assertFalse(test.matchAsInclusive("dev/aspectj/sub/NestedTest.class", null));
        assertFalse(test.matchAsInclusive("dev/aspectjx/MyTest.class", null));
        assertFalse(test.matchAsInclusive("other/MyTest.class", null));
    }

    @Test
    public void testSingleSegmentPackageWildcardMatchesClassesInThatPackage() {
        ResolvedTest test = new ResolvedTest(CLASS, "dev.*", false);
        assertTrue(test.matchAsInclusive("dev/MyTest.class", null));
        assertFalse(test.matchAsInclusive("dev/sub/NestedTest.class", null));
        assertFalse(test.matchAsInclusive("devx/MyTest.class", null));
        assertFalse(test.matchAsInclusive("other/MyTest.class", null));
    }

    @Test
    public void testSlashAuthoredPackageWildcardDoesNotGetLegacyClassFallback() {
        // A pattern the caller already wrote with a slash, e.g. "dev/aspectj/*", is unambiguous: there is
        // no dot-notation to disambiguate, so it must not also match the legacy single-class-file
        // interpretation that only applies to a dotted wildcard like "dev.aspectj.*".
        ResolvedTest test = new ResolvedTest(CLASS, "dev/aspectj/*", false);
        assertTrue(test.matchAsInclusive("dev/aspectj/MyTest.class", null));
        assertFalse(test.matchAsInclusive("dev/aspectj.class", null));
    }

    @Test
    public void testDottedAndSlashPackageWildcardsAreNotEqual() {
        ResolvedTest dotted = new ResolvedTest(CLASS, "dev.aspectj.*", false);
        ResolvedTest slash = new ResolvedTest(CLASS, "dev/aspectj/*", false);
        assertNotEquals(dotted, slash);
        assertNotEquals(slash, dotted);
        assertEquals(dotted, new ResolvedTest(CLASS, "dev.aspectj.*", false));
        assertEquals(dotted.hashCode(), new ResolvedTest(CLASS, "dev.aspectj.*", false).hashCode());
    }

    @Test
    public void testFileNamePatternIsNotPackageWildcard() {
        assertEquals("test*.*", fromFullyQualifiedClass("test*.*"));
        assertEquals("tes?.*", fromFullyQualifiedClass("tes?.*"));
        assertEquals("com\\foo\\*.*", fromFullyQualifiedClass("com\\foo\\*.*"));
        assertEquals(".*", fromFullyQualifiedClass(".*"));

        ResolvedTest test = new ResolvedTest(CLASS, "test*.*", false);
        assertTrue(test.matchAsExclusive("org/acme/testLowerTest.class", null));
        assertFalse(test.matchAsExclusive("org/acme/testing/AlphaTest.class", null));
    }

    @Test
    public void testPackageWildcardWithCaselessName() {
        assertEquals("com/example/_123name/*", fromFullyQualifiedClass("com.example._123name.*"));
        // Georgian letters, lowercase only since JDK 11
        assertEquals("com/example/\u10e2\u10d4/*", fromFullyQualifiedClass("com.example.\u10e2\u10d4.*"));
    }

    @Test
    public void testLowercaseClassWildcardWithMethodStillMatchesTheClassItself() {
        ResolvedTest test = new ResolvedTest("org.example.lowerTest.*", "testOk", false);
        assertTrue(test.matchAsInclusive("org/example/lowerTest.class", "testOk"));
        assertFalse(test.matchAsInclusive("org/example/lowerTest.class", "testOther"));
    }

    @Test
    public void testClassWildcardWithLowercaseNameStillMatchesTheClassItself() {
        // "org.example.lowerTest.*" looks like a package wildcard by the naming convention used to
        // resolve the dot-notation ambiguity, but a pre-existing class named "lowerTest" must still
        // match itself: the package interpretation is additional, not a replacement.
        ResolvedTest test = new ResolvedTest(CLASS, "org.example.lowerTest.*", false);
        assertTrue(test.matchAsInclusive("org/example/lowerTest.class", null));
        assertTrue(test.matchAsInclusive("org/example/lowerTest/NestedInPackage.class", null));
        assertFalse(test.matchAsInclusive("org/example/other.class", null));
    }

    @Test
    public void testRegexPatternUsesForwardSlashesLikeTestClassFile() {
        // Per inclusion-exclusion.md.vm: "Regex matches are done over paths using slashes ("/") ...
        // Slashes here are forward, even on Windows." testClassFile (built by FileScanner) is always
        // forward-slash too, so neither side of this match should ever be converted to the platform's
        // separator - %regex[it/.*] must keep matching "it/ExampleIntegrationTest.class" everywhere.
        ResolvedTest test = new ResolvedTest(CLASS, "it/.*", true);
        assertTrue(test.matchAsInclusive("it/ExampleIntegrationTest.class", null));
        assertFalse(test.matchAsInclusive("other/ExampleIntegrationTest.class", null));
    }
}
