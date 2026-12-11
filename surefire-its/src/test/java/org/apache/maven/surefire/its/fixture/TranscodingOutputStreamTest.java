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
package org.apache.maven.surefire.its.fixture;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.Charset;

import org.apache.maven.surefire.its.fixture.Verifier.TranscodingOutputStream;
import org.junit.jupiter.api.Test;

import static java.nio.charset.StandardCharsets.UTF_16BE;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;

class TranscodingOutputStreamTest {
    private static final String TEXT = "Klassendateien führen, zukünftigen Release äöüß €\n";

    @Test
    void reEncodesWindows1252AsUtf8() throws IOException {
        Charset cp1252 = Charset.forName("windows-1252");
        ByteArrayOutputStream target = new ByteArrayOutputStream();
        try (PrintStream out =
                new PrintStream(new TranscodingOutputStream(target, cp1252, UTF_8), true, "windows-1252")) {
            out.print(TEXT);
        }
        assertThat(new String(target.toByteArray(), UTF_8), is(TEXT));
    }

    @Test
    void keepsMultiByteSequenceSplitAcrossWrites() throws IOException {
        byte[] bytes = TEXT.getBytes(UTF_16BE);
        ByteArrayOutputStream target = new ByteArrayOutputStream();
        try (TranscodingOutputStream out = new TranscodingOutputStream(target, UTF_16BE, UTF_8)) {
            for (byte b : bytes) {
                out.write(b);
            }
        }
        assertThat(new String(target.toByteArray(), UTF_8), is(TEXT));
    }

    @Test
    void replacesMalformedInput() throws IOException {
        ByteArrayOutputStream target = new ByteArrayOutputStream();
        try (TranscodingOutputStream out = new TranscodingOutputStream(target, UTF_8, UTF_8)) {
            out.write(new byte[] {'a', (byte) 0xFC, 'b'});
        }
        assertThat(new String(target.toByteArray(), UTF_8), is("a�b"));
    }
}
