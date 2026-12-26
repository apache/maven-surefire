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
package org.apache.maven.plugins.surefire.report;

import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;

import org.apache.maven.doxia.module.xhtml5.Xhtml5Sink;
import org.apache.maven.doxia.tools.SiteTool;
import org.apache.maven.plugin.surefire.log.api.NullConsoleLogger;
import org.codehaus.plexus.i18n.DefaultI18N;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Collections.singletonList;
import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.MatcherAssert.assertThat;

/**
 * The report shows each test as a failure or an error, whatever the exception was, and even without one.
 */
class SurefireReportStatusTest {
    @TempDir
    private Path reportsDirectory;

    @Test
    void showsAssertionErrorAsFailure() throws Exception {
        String html = render("<failure message='boom' type='java.lang.AssertionError'>trace</failure>");

        assertThat(html, containsString("<a href=\"#pkg.FooTest.a\">failure</a>"));
        assertThat(html, containsString("java.lang.AssertionError: boom"));
    }

    @Test
    void showsFailureWithoutType() throws Exception {
        String html = render("<failure message='boom'>trace</failure>");

        assertThat(html, containsString("<a href=\"#pkg.FooTest.a\">failure</a>"));
        assertThat(html, containsString("<td>boom</td>"));
    }

    @Test
    void showsErrorWithoutTypeAndMessage() throws Exception {
        String html = render("<error/>");

        assertThat(html, containsString("<a href=\"#pkg.FooTest.a\">error</a>"));
    }

    private String render(String result) throws Exception {
        String xml = "<testsuite name='pkg.FooTest' time='0.1'><testcase name='a' classname='pkg.FooTest' time='0.1'>"
                + result + "</testcase></testsuite>";
        Files.write(reportsDirectory.resolve("TEST-pkg.FooTest.xml"), xml.getBytes(UTF_8));

        StringWriter html = new StringWriter();
        DefaultI18N i18n = new DefaultI18N();
        i18n.initialize();
        new SurefireReportRenderer(
                        new Xhtml5Sink(html) {},
                        i18n,
                        "surefire",
                        SiteTool.DEFAULT_LOCALE,
                        new NullConsoleLogger(),
                        singletonList(reportsDirectory.toFile()),
                        null,
                        true)
                .render();
        return html.toString();
    }
}
