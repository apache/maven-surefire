<!--
Licensed to the Apache Software Foundation (ASF) under one
or more contributor license agreements.  See the NOTICE file
distributed with this work for additional information
regarding copyright ownership.  The ASF licenses this file
to you under the Apache License, Version 2.0 (the
"License"); you may not use this file except in compliance
with the License.  You may obtain a copy of the License at

  http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing,
software distributed under the License is distributed on an
"AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
KIND, either express or implied.  See the License for the
specific language governing permissions and limitations
under the License.
-->

# Apache Maven Surefire

Surefire is the test framework behind Maven's `test` and `verify` phases. It runs your unit
and integration tests, collects the results, and turns them into reports — whether you use
JUnit or TestNG.

The project ships three Maven plugins:

- **[Maven Surefire Plugin](maven-surefire-plugin/)** — runs your unit tests during the `test` phase.
- **[Maven Failsafe Plugin](maven-failsafe-plugin/)** — runs your integration tests during the `integration-test` and `verify` phases.
- **[Maven Surefire Report Plugin](maven-surefire-report-plugin/)** — turns test results into readable HTML reports.

New here? Start with the [Surefire Plugin guide](maven-surefire-plugin/), or grab the latest
version from the [download page](download.html).

## What's New

### 3.7.0

New features and enhancements:

- [`runLastFailed`](maven-surefire-plugin/examples/run-last-failed.html) runs only the tests that
  failed in the previous build. Handy when a big suite has a couple of failures you've just fixed.
- `excludes` [can now exclude test methods](maven-surefire-plugin/examples/inclusion-exclusion.html),
  using the same syntax as the `test` parameter.
- The forked JVM is now started directly with `ProcessBuilder` instead of through a shell
  (`/bin/sh` or `cmd.exe`). Shell quoting can't mangle the classpath or `argLine` any more.

Bug fixes include:

- Output of tests running in parallel stays apart, and each fork's temp files are deleted when it ends.
- Rerunning failed `@Nested` tests works when `-Dtest` names the outer class, or when a nested `@BeforeAll` fails.
- JUnit 4 `RunListener`s get called for every test, including failures.
- Failsafe no longer mixes the previous build's summary into the current one.

Heads up if you write Surefire extensions: `CommandlineExecutor` in `surefire-extensions-api` now
takes Surefire's own `Commandline` class, and the deprecated `ProviderParameters.getDirectoryScanner()`
has been removed.

See the [3.7.0 release notes](https://github.com/apache/maven-surefire/releases/tag/surefire-3.7.0)
for the full list.

### 3.6.1

A bug fix release for the new JUnit Platform provider:

- Fixed out of memory errors with big JUnit 4 suites, and `IllegalAccessError` in the forked JVM on
  Java 8 and 11 and when the main module requires JUnit.
- `groups` and `excludedGroups` work again when TestNG or JUnit 4 is on the classpath.
- `runOrder` no longer replaces JUnit orderers you configured elsewhere.
- The forked JVM no longer hangs forever when the exit timeout fires.
- `systemPropertyVariables` are applied before the fork sets up networking.
- You can turn off `StackWalker` stack capture with `-Dsurefire.stackTrace.disableStackWalker=true`
  in `argLine` (see [logging](maven-surefire-plugin/examples/logging.html)).

See the [3.6.1 release notes](https://github.com/apache/maven-surefire/releases/tag/surefire-3.6.1)
for the full list.

### 3.6.0

New features and enhancements:

- A new [extension point](https://github.com/apache/maven-surefire/pull/3372) runs diagnosis tools
  (such as a thread dump collector) automatically when a forked JVM times out.
- [Random test order is now reproducible](https://issues.apache.org/jira/browse/SUREFIRE-859): a given
  seed produces the same class and method ordering across machines.
- [`-DskipTests` no longer skips Failsafe](https://issues.apache.org/jira/browse/SUREFIRE-823), so unit and
  integration tests can be controlled independently.
- You can [configure JUnit Platform `TestExecutionListener`s](https://issues.apache.org/jira/browse/SUREFIRE-1639).
- Stack traces now use the [`StackWalker` API](https://github.com/apache/maven-surefire/pull/3374) on Java 9+, which is faster.
- Rerun tests keep their JUnit Platform identity, so reruns of the same test are reported correctly.

See the [3.6.0 release notes](https://github.com/apache/maven-surefire/releases/tag/surefire-3.6.0)
for the full list.

### 3.6.0-M1

The big one: every test framework now runs through a single, unified
[JUnit Platform provider](maven-surefire-plugin/whats-new-3-6-x.html). JUnit 5 runs natively,
and JUnit 4 and TestNG run through it too — giving you more consistent behaviour and far less
to configure. JUnit 5 tests can also run in parallel, and the JUnit 5 XML reports are tidier.

If you're upgrading, note that 3.6.0-M1 raises the minimum versions (JUnit 4.12+, TestNG
6.14.3+) and drops the old per-framework providers. The
[What's New in 3.6.x](maven-surefire-plugin/whats-new-3-6-x.html) guide walks you through it,
and the [3.6.0-M1 release notes](https://github.com/apache/maven-surefire/releases/tag/surefire-3.6.0-M1)
list everything.

### 3.5.6

- Test reports can now flag flaky tests and include timestamps for test sets and test cases.
- Debugging Failsafe tests with `maven.surefire.debug` shows the
  *"Listening for transport dt_socket…"* message [on time again](https://github.com/apache/maven-surefire/issues/2613).

See the [3.5.6 release notes](https://github.com/apache/maven-surefire/releases/tag/surefire-3.5.6)
for the full list.
