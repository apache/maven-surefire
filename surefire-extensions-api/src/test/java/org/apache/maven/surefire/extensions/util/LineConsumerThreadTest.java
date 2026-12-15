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
package org.apache.maven.surefire.extensions.util;

import java.io.Closeable;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.ReadableByteChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.maven.surefire.extensions.EventHandler;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * Tests for {@link LineConsumerThread}.
 */
class LineConsumerThreadTest {

    @Test
    void shouldDispatchNormalEmptyAndEofLines() throws Exception {
        assertThat(consumeLines("first\n\nsecond\nthird", LineConsumerThread.DEFAULT_MAX_LINE_LENGTH, 1024))
                .containsExactly("first", "", "second", "third");
        assertThat(consumeLines("trailing-newline\n", LineConsumerThread.DEFAULT_MAX_LINE_LENGTH, 1024))
                .containsExactly("trailing-newline");
        assertThat(consumeLines("", LineConsumerThread.DEFAULT_MAX_LINE_LENGTH, 1024))
                .isEmpty();
        assertThat(consumeLines("\n\n", LineConsumerThread.DEFAULT_MAX_LINE_LENGTH, 1024))
                .containsExactly("", "");
    }

    @Test
    void shouldHandleLfCrAndCrLfAcrossChunkBoundaries() throws Exception {
        String input = "lf\ncrlf\r\ncr\rnext\r\r\r\nend";
        // Read 1 byte at a time so CRLF pairs are guaranteed to split across channel reads.
        assertThat(consumeLines(input, LineConsumerThread.DEFAULT_MAX_LINE_LENGTH, 1))
                .containsExactly("lf", "crlf", "cr", "next", "", "", "end");
    }

    @Test
    void shouldDeliverLineAtExactCapWithoutTruncation() throws Exception {
        assertThat(consumeLines("0123456789\nafter", 10, 1024)).containsExactly("0123456789", "after");
        assertThat(consumeLines("0123456789", 10, 3)).containsExactly("0123456789");
    }

    @Test
    void shouldTruncateOverlongLinesAndPreserveSubsequentLines() throws Exception {
        List<String> lines = consumeLines("0123456789X\n\n0123456789XYZ\r\nnormal", 10, 4);

        assertThat(lines)
                .containsExactly(
                        "0123456789... [truncated; 1 char omitted]",
                        "",
                        "0123456789... [truncated; 3 chars omitted]",
                        "normal");
    }

    @Test
    void shouldTruncateOverlongLineAtEofWithoutTrailingNewline() throws Exception {
        List<String> lines = consumeLines("abcdefghijkl", 5, 3);

        assertThat(lines).containsExactly("abcde... [truncated; 7 chars omitted]");
    }

    @Test
    void shouldCapMultiMegabyteNewlineFreeLineUnderBoundedHeap() throws Exception {
        int payloadBytes = 32 * 1024 * 1024;
        byte[] suffix = "\nafter-giant-line\n".getBytes(StandardCharsets.UTF_8);
        ReadableByteChannel channel = new RepeatingThenSuffixChannel((byte) 'a', payloadBytes, suffix);
        Closeable closer = mock(Closeable.class);
        CountdownCloseable countdown = new CountdownCloseable(closer, 1);
        List<String> lines = new ArrayList<>();

        LineConsumerThread consumer =
                new LineConsumerThread("giant-line-test", channel, lines::add, countdown, StandardCharsets.UTF_8);
        consumer.start();
        consumer.join(10_000L);

        assertThat(consumer.isAlive()).isFalse();
        verify(closer).close();
        assertThat(lines).hasSize(2);
        int omitted = payloadBytes - LineConsumerThread.DEFAULT_MAX_LINE_LENGTH;
        assertThat(lines.get(0))
                .hasSize(LineConsumerThread.DEFAULT_MAX_LINE_LENGTH
                        + ("... [truncated; " + omitted + " chars omitted]").length());
        assertThat(lines.get(0)).endsWith("... [truncated; " + omitted + " chars omitted]");
        assertThat(lines.get(1)).isEqualTo("after-giant-line");
    }

    @Test
    void shouldDecodeMultiByteUtf8AcrossReadAndCapBoundariesWithoutSplittingSurrogates() throws Exception {
        // 3-byte (€, 中) and 4-byte (😀 = \uD83D\uDE00) UTF-8 sequences split 1 byte per read.
        String multiByte = "€中😀";
        assertThat(consumeLines(multiByte + "\nsecond", 10, 1)).containsExactly(multiByte, "second");

        // Cap of 5 cuts right between the high and low surrogate of 😀 (at indices 4 and 5).
        assertThat(consumeLines("abcd😀\nafter", 5, 1))
                .containsExactly("abcd... [truncated; 2 chars omitted]", "after");

        // Cap of 1 with a 2-char surrogate pair still emits a truncation diagnostic.
        assertThat(consumeLines("😀", 1, 1)).containsExactly("... [truncated; 2 chars omitted]");

        // Malformed UTF-8 bytes are replaced rather than aborting the stream.
        byte[] malformed = new byte[] {'o', 'k', (byte) 0xFF, '\n', 'b', 'y', 'e'};
        assertThat(consumeBytes(malformed, 10, 2)).containsExactly("ok\uFFFD", "bye");
    }

    @Test
    void shouldNotDispatchWhenDisabledButStillDrainAndClose() throws Exception {
        byte[] data = "first\nsecond\nthird\n".getBytes(StandardCharsets.UTF_8);
        ChunkedByteChannel channel = new ChunkedByteChannel(data, 4);
        Closeable closer = mock(Closeable.class);
        CountdownCloseable countdown = new CountdownCloseable(closer, 1);
        List<String> lines = new ArrayList<>();

        LineConsumerThread[] ref = new LineConsumerThread[1];
        EventHandler<String> handler = line -> {
            lines.add(line);
            ref[0].disable();
        };
        LineConsumerThread consumer =
                new LineConsumerThread("disable-test", channel, handler, countdown, StandardCharsets.UTF_8, 64);
        ref[0] = consumer;

        consumer.start();
        consumer.join(5_000L);

        assertThat(consumer.isAlive()).isFalse();
        assertThat(lines).containsExactly("first");
        assertThat(channel.bytesRead()).isEqualTo(data.length);
        assertThat(channel.isOpen()).isFalse();
        verify(closer).close();
    }

    @Test
    void shouldCloseResourcesAndNotDispatchPartialLineOnIoException() throws Exception {
        byte[] initial = "complete\npartial".getBytes(StandardCharsets.UTF_8);
        AtomicBoolean closed = new AtomicBoolean(false);
        ReadableByteChannel failingChannel = new ReadableByteChannel() {
            private int step;

            @Override
            public int read(ByteBuffer dst) throws IOException {
                if (step == 0) {
                    step++;
                    dst.put(initial);
                    return initial.length;
                }
                throw new IOException("simulated read failure");
            }

            @Override
            public boolean isOpen() {
                return !closed.get();
            }

            @Override
            public void close() {
                closed.set(true);
            }
        };

        Closeable closer = mock(Closeable.class);
        CountdownCloseable countdown = new CountdownCloseable(closer, 1);
        List<String> lines = new ArrayList<>();

        LineConsumerThread consumer = new LineConsumerThread(
                "io-error-test", failingChannel, lines::add, countdown, StandardCharsets.UTF_8, 64);
        consumer.start();
        consumer.join(5_000L);

        assertThat(consumer.isAlive()).isFalse();
        assertThat(lines).containsExactly("complete");
        assertThat(closed).isTrue();
        verify(closer).close();
    }

    @Test
    void shouldHandlePreClosedChannelCleanly() throws Exception {
        ReadableByteChannel closedChannel = new ReadableByteChannel() {
            @Override
            public int read(ByteBuffer dst) throws IOException {
                throw new ClosedChannelException();
            }

            @Override
            public boolean isOpen() {
                return false;
            }

            @Override
            public void close() {}
        };
        Closeable closer = mock(Closeable.class);
        CountdownCloseable countdown = new CountdownCloseable(closer, 1);
        List<String> lines = new ArrayList<>();

        LineConsumerThread consumer = new LineConsumerThread(
                "closed-channel-test", closedChannel, lines::add, countdown, StandardCharsets.UTF_8, 64);
        consumer.start();
        consumer.join(5_000L);

        assertThat(consumer.isAlive()).isFalse();
        assertThat(lines).isEmpty();
        verify(closer).close();
    }

    @Test
    void shouldPreserveInterruptStatusOnInterruptedIoException() throws Exception {
        ReadableByteChannel interruptedChannel = new ReadableByteChannel() {
            @Override
            public int read(ByteBuffer dst) throws IOException {
                throw new InterruptedIOException("interrupted");
            }

            @Override
            public boolean isOpen() {
                return true;
            }

            @Override
            public void close() {}
        };
        Closeable closer = mock(Closeable.class);
        CountdownCloseable countdown = new CountdownCloseable(closer, 1);
        LineConsumerThread consumer = new LineConsumerThread(
                "interrupt-test", interruptedChannel, line -> {}, countdown, StandardCharsets.UTF_8, 64);

        AtomicBoolean interruptedAfterRun = new AtomicBoolean(false);
        Thread runner = new Thread(() -> {
            consumer.run();
            interruptedAfterRun.set(Thread.currentThread().isInterrupted());
        });
        runner.start();
        runner.join(5_000L);

        assertThat(runner.isAlive()).isFalse();
        assertThat(interruptedAfterRun).isTrue();
        verify(closer).close();
    }

    @Test
    void shouldRejectNonPositiveMaxLineLength() {
        ReadableByteChannel channel = new ChunkedByteChannel(new byte[0], 1);
        CountdownCloseable countdown = new CountdownCloseable(mock(Closeable.class), 1);

        assertThatThrownBy(
                        () -> new LineConsumerThread("zero", channel, line -> {}, countdown, StandardCharsets.UTF_8, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () -> new LineConsumerThread("neg", channel, line -> {}, countdown, StandardCharsets.UTF_8, -5))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static List<String> consumeLines(String text, int maxLineLength, int maxChunkSize) throws Exception {
        return consumeBytes(text.getBytes(StandardCharsets.UTF_8), maxLineLength, maxChunkSize);
    }

    private static List<String> consumeBytes(byte[] bytes, int maxLineLength, int maxChunkSize) throws Exception {
        ChunkedByteChannel channel = new ChunkedByteChannel(bytes, maxChunkSize);
        Closeable closer = mock(Closeable.class);
        CountdownCloseable countdown = new CountdownCloseable(closer, 1);
        List<String> lines = new ArrayList<>();

        LineConsumerThread consumer = new LineConsumerThread(
                "line-consumer-test", channel, lines::add, countdown, StandardCharsets.UTF_8, maxLineLength);
        consumer.start();
        consumer.join(5_000L);

        assertThat(consumer.isAlive()).isFalse();
        assertThat(channel.isOpen()).isFalse();
        verify(closer).close();
        return lines;
    }

    private static final class ChunkedByteChannel implements ReadableByteChannel {
        private final byte[] data;
        private final int maxChunkSize;
        private final AtomicInteger position = new AtomicInteger();
        private volatile boolean open = true;

        private ChunkedByteChannel(byte[] data, int maxChunkSize) {
            this.data = data;
            this.maxChunkSize = maxChunkSize;
        }

        private int bytesRead() {
            return position.get();
        }

        @Override
        public int read(ByteBuffer dst) throws IOException {
            if (!open) {
                throw new ClosedChannelException();
            }
            int pos = position.get();
            if (pos >= data.length) {
                return -1;
            }
            int len = Math.min(Math.min(dst.remaining(), maxChunkSize), data.length - pos);
            dst.put(data, pos, len);
            position.addAndGet(len);
            return len;
        }

        @Override
        public boolean isOpen() {
            return open;
        }

        @Override
        public void close() {
            open = false;
        }
    }

    private static final class RepeatingThenSuffixChannel implements ReadableByteChannel {
        private final byte fill;
        private long remainingFill;
        private final byte[] suffix;
        private int suffixPos;
        private volatile boolean open = true;

        private RepeatingThenSuffixChannel(byte fill, long fillCount, byte[] suffix) {
            this.fill = fill;
            this.remainingFill = fillCount;
            this.suffix = suffix;
        }

        @Override
        public int read(ByteBuffer dst) throws IOException {
            if (!open) {
                throw new ClosedChannelException();
            }
            if (remainingFill > 0) {
                int len = (int) Math.min(dst.remaining(), remainingFill);
                byte[] arr = dst.array();
                int off = dst.arrayOffset() + ((Buffer) dst).position();
                Arrays.fill(arr, off, off + len, fill);
                ((Buffer) dst).position(((Buffer) dst).position() + len);
                remainingFill -= len;
                return len;
            }
            if (suffixPos < suffix.length) {
                int len = Math.min(dst.remaining(), suffix.length - suffixPos);
                dst.put(suffix, suffixPos, len);
                suffixPos += len;
                return len;
            }
            return -1;
        }

        @Override
        public boolean isOpen() {
            return open;
        }

        @Override
        public void close() {
            open = false;
        }
    }
}
