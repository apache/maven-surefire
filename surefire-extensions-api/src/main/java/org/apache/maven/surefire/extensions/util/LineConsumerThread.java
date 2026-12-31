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

import javax.annotation.Nonnull;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.ReadableByteChannel;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;

import org.apache.maven.surefire.extensions.CloseableDaemonThread;
import org.apache.maven.surefire.extensions.EventHandler;

public final class LineConsumerThread extends CloseableDaemonThread {
    static final int DEFAULT_MAX_LINE_LENGTH = 64 * 1024;
    private static final int BUFFER_SIZE = 8 * 1024;
    private static final int INITIAL_LINE_CAPACITY = 256;

    private final Charset encoding;
    private final ReadableByteChannel channel;
    private final EventHandler<String> eventHandler;
    private final CountdownCloseable countdownCloseable;
    private final int maxLineLength;
    private volatile boolean disabled;

    public LineConsumerThread(
            @Nonnull String threadName,
            @Nonnull ReadableByteChannel channel,
            @Nonnull EventHandler<String> eventHandler,
            @Nonnull CountdownCloseable countdownCloseable) {
        this(threadName, channel, eventHandler, countdownCloseable, Charset.defaultCharset());
    }

    public LineConsumerThread(
            @Nonnull String threadName,
            @Nonnull ReadableByteChannel channel,
            @Nonnull EventHandler<String> eventHandler,
            @Nonnull CountdownCloseable countdownCloseable,
            @Nonnull Charset encoding) {
        this(threadName, channel, eventHandler, countdownCloseable, encoding, DEFAULT_MAX_LINE_LENGTH);
    }

    LineConsumerThread(
            @Nonnull String threadName,
            @Nonnull ReadableByteChannel channel,
            @Nonnull EventHandler<String> eventHandler,
            @Nonnull CountdownCloseable countdownCloseable,
            @Nonnull Charset encoding,
            int maxLineLength) {
        super(threadName);
        if (maxLineLength <= 0) {
            throw new IllegalArgumentException("maxLineLength must be positive: " + maxLineLength);
        }
        this.channel = channel;
        this.eventHandler = eventHandler;
        this.countdownCloseable = countdownCloseable;
        this.encoding = encoding;
        this.maxLineLength = maxLineLength;
    }

    @Override
    public void run() {
        try (ReadableByteChannel ch = channel;
                CountdownCloseable c = countdownCloseable) {
            // Heap buffers are required because Surefire's Channels.newBufferedChannel accesses ByteBuffer.array().
            ByteBuffer byteBuffer = ByteBuffer.allocate(BUFFER_SIZE);
            CharBuffer charBuffer = CharBuffer.allocate(BUFFER_SIZE);
            CharsetDecoder decoder = encoding.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE);
            LineBuffer lineBuffer = new LineBuffer(maxLineLength);

            while (true) {
                int read = ch.read(byteBuffer);
                if (read == -1) {
                    break;
                }
                if (read == 0) {
                    continue;
                }
                if (disabled) {
                    ((Buffer) byteBuffer).clear();
                    continue;
                }
                decodeAndConsume(decoder, byteBuffer, charBuffer, false, lineBuffer);
                byteBuffer.compact();
            }

            if (!disabled) {
                decodeAndConsume(decoder, byteBuffer, charBuffer, true, lineBuffer);
                flushAndConsume(decoder, charBuffer, lineBuffer);
                lineBuffer.finish();
            }
        } catch (IOException e) {
            if (e instanceof InterruptedIOException
                    || e instanceof ClosedByInterruptException
                    || e.getCause() instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        } catch (IllegalStateException e) {
            // not needed
        }
    }

    private void decodeAndConsume(
            CharsetDecoder decoder,
            ByteBuffer byteBuffer,
            CharBuffer charBuffer,
            boolean endOfInput,
            LineBuffer lineBuffer) {
        ((Buffer) byteBuffer).flip();
        while (true) {
            CoderResult result = decoder.decode(byteBuffer, charBuffer, endOfInput);
            ((Buffer) charBuffer).flip();
            if (charBuffer.hasRemaining()) {
                lineBuffer.consume(charBuffer);
            }
            ((Buffer) charBuffer).clear();
            if (!result.isOverflow()) {
                break;
            }
        }
    }

    private void flushAndConsume(CharsetDecoder decoder, CharBuffer charBuffer, LineBuffer lineBuffer) {
        while (true) {
            CoderResult result = decoder.flush(charBuffer);
            ((Buffer) charBuffer).flip();
            if (charBuffer.hasRemaining()) {
                lineBuffer.consume(charBuffer);
            }
            ((Buffer) charBuffer).clear();
            if (!result.isOverflow()) {
                break;
            }
        }
    }

    private void dispatchLine(StringBuilder chars, long discardedChars) {
        if (!disabled) {
            if (discardedChars > 0) {
                chars.append("... [truncated; ")
                        .append(discardedChars)
                        .append(discardedChars == 1 ? " char omitted]" : " chars omitted]");
            }
            eventHandler.handleEvent(chars.toString());
        }
    }

    public void disable() {
        disabled = true;
    }

    @Override
    public void close() throws IOException {
        channel.close();
    }

    private final class LineBuffer {
        private final StringBuilder chars;
        private final int maxLength;
        private long discardedChars;
        private boolean skipNextLf;

        private LineBuffer(int maxLength) {
            this.maxLength = maxLength;
            this.chars = new StringBuilder(Math.min(INITIAL_LINE_CAPACITY, maxLength));
        }

        private void consume(CharBuffer charBuffer) {
            char[] buf = charBuffer.array();
            int offset = charBuffer.arrayOffset();
            int i = offset + ((Buffer) charBuffer).position();
            int end = offset + ((Buffer) charBuffer).limit();

            while (i < end) {
                if (skipNextLf) {
                    skipNextLf = false;
                    if (buf[i] == '\n') {
                        i++;
                        continue;
                    }
                }

                int segmentStart = i;
                while (i < end && buf[i] != '\n' && buf[i] != '\r') {
                    i++;
                }

                int segmentLen = i - segmentStart;
                if (segmentLen > 0) {
                    appendSegment(buf, segmentStart, segmentLen);
                }

                if (i < end) {
                    if (buf[i++] == '\r') {
                        skipNextLf = true;
                    }
                    flushLine();
                }
            }
        }

        private void appendSegment(char[] buf, int start, int length) {
            if (discardedChars > 0) {
                discardedChars += length;
                return;
            }
            int remaining = maxLength - chars.length();
            if (length <= remaining) {
                chars.append(buf, start, length);
                return;
            }
            if (remaining > 0) {
                chars.append(buf, start, remaining);
            }
            char firstDiscarded = buf[start + remaining];
            if (chars.length() > 0
                    && Character.isHighSurrogate(chars.charAt(chars.length() - 1))
                    && Character.isLowSurrogate(firstDiscarded)) {
                chars.setLength(chars.length() - 1);
                discardedChars++;
            }
            discardedChars += length - remaining;
        }

        private void flushLine() {
            dispatchLine(chars, discardedChars);
            chars.setLength(0);
            discardedChars = 0;
        }

        private void finish() {
            if (chars.length() > 0 || discardedChars > 0) {
                flushLine();
            }
        }
    }
}
