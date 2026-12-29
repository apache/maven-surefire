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
package org.apache.maven.plugin.surefire.extensions;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.Pipe;
import java.nio.channels.ReadableByteChannel;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;

import org.apache.maven.plugin.surefire.log.api.NullConsoleLogger;
import org.apache.maven.surefire.api.fork.ForkNodeArguments;
import org.apache.maven.surefire.extensions.CommandReader;
import org.apache.maven.surefire.extensions.ForkChannel;
import org.apache.maven.surefire.extensions.ForkNodeFactory;
import org.apache.maven.surefire.extensions.util.CountdownCloseable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.Isolated;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests for {@link SurefireForkChannel}.
 * <br>
 * Isolated because one test counts the live threads of the JVM.
 */
@Isolated
public class SurefireForkChannelTest {
    private final ForkNodeFactory factory = new SurefireForkNodeFactory();

    @Test
    public void shouldNotLeakThreads() throws Exception {
        // the first channel may start the JVM-wide NIO threads, so leave it out of the count
        factory.createForkChannel(arguments()).close();

        int threadsBefore = liveThreads();
        for (int i = 0; i < 50; i++) {
            factory.createForkChannel(arguments()).close();
        }

        assertThat(liveThreads() - threadsBefore).isLessThan(10);
    }

    @Test
    @Timeout(value = 30, threadMode = SEPARATE_THREAD)
    public void shouldFailWhenTheForkExitsBeforeConnecting() throws Exception {
        Pipe stdOut = Pipe.open();
        try (ForkChannel channel = factory.createForkChannel(arguments());
                Pipe.SinkChannel stdOutWriter = stdOut.sink()) {
            channel.tryConnectToClient();
            channel.bindCommandReader(mock(CommandReader.class), null);
            channel.setForkedProcess(process(false, 1));

            // stdout stays open, only the process tells that the fork is gone
            CountdownCloseable countdown = new CountdownCloseable(() -> {}, 1);

            assertThatThrownBy(() -> channel.bindEventHandler(event -> {}, countdown, stdOut.source()))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("The forked VM exited with code 1 before connecting to Maven");
        }
    }

    @Test
    @Timeout(value = 30, threadMode = SEPARATE_THREAD)
    public void shouldWaitForARunningForkWhichClosedItsStdOut() throws Exception {
        // like a jvm wrapper script sending the output to a file: stdout ends but the fork keeps running
        assertConnectsLate(process(true, 0));
    }

    @Test
    @Timeout(value = 30, threadMode = SEPARATE_THREAD)
    public void shouldWaitForAForkStartedInTheBackground() throws Exception {
        // a jvm wrapper script can start java in the background and exit 0 right away
        assertConnectsLate(process(false, 0));
    }

    @Test
    @Timeout(value = 15, threadMode = SEPARATE_THREAD)
    public void shouldFailWhenTheForkExits0AndNothingConnects() throws Exception {
        // like argLine=-version: the JVM ends fine but never runs the tests
        try (ForkChannel channel = new SurefireForkChannel(arguments(), 2, 60)) {
            channel.tryConnectToClient();
            channel.bindCommandReader(mock(CommandReader.class), null);
            channel.setForkedProcess(process(false, 0));

            ReadableByteChannel stdOut = mock(ReadableByteChannel.class);
            when(stdOut.read(any(ByteBuffer.class))).thenReturn(-1);
            CountdownCloseable countdown = new CountdownCloseable(() -> {}, 1);

            assertThatThrownBy(() -> channel.bindEventHandler(event -> {}, countdown, stdOut))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("The forked VM exited with code 0 before connecting to Maven");
        }
    }

    @Test
    @Timeout(value = 15, threadMode = SEPARATE_THREAD)
    public void shouldSkipAClientWhichDoesNotSendTheSessionId() throws Exception {
        assertForkConnectsAfter(client -> {});
    }

    @Test
    @Timeout(value = 15, threadMode = SEPARATE_THREAD)
    public void shouldSkipAClientWhichDisconnects() throws Exception {
        assertForkConnectsAfter(Socket::close);
    }

    @Test
    @Timeout(value = 15, threadMode = SEPARATE_THREAD)
    public void shouldFailWhenOnlyOtherClientsConnect() throws Exception {
        ForkNodeArguments arguments = arguments();
        when(arguments.getSessionId()).thenReturn(UUID.randomUUID().toString());
        when(arguments.getConsoleLogger()).thenReturn(new NullConsoleLogger());
        try (ForkChannel channel = new SurefireForkChannel(arguments, 60, 1)) {
            channel.tryConnectToClient();
            channel.bindCommandReader(mock(CommandReader.class), null);
            channel.setForkedProcess(process(true, 0));

            URI uri = new URI(channel.getForkNodeConnectionString());
            for (int i = 0; i < 10; i++) {
                new Socket(uri.getHost(), uri.getPort()).close();
            }

            ReadableByteChannel stdOut = mock(ReadableByteChannel.class);
            when(stdOut.read(any(ByteBuffer.class))).thenReturn(-1);
            CountdownCloseable countdown = new CountdownCloseable(() -> {}, 1);

            assertThatThrownBy(() -> channel.bindEventHandler(event -> {}, countdown, stdOut))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("did not send the session id");
        }
    }

    private void assertForkConnectsAfter(ClientAction action) throws Exception {
        String sessionId = UUID.randomUUID().toString();
        ForkNodeArguments arguments = arguments();
        when(arguments.getSessionId()).thenReturn(sessionId);
        when(arguments.getConsoleLogger()).thenReturn(new NullConsoleLogger());
        CountDownLatch bye = new CountDownLatch(1);
        CommandReader commands = mock(CommandReader.class);
        // the end of the commands closes the connection, so don't end them before the event arrives
        when(commands.readNextCommand()).thenAnswer(invocation -> {
            bye.await(10, SECONDS);
            return null;
        });
        try (ForkChannel channel = new SurefireForkChannel(arguments, 60, 1)) {
            channel.tryConnectToClient();
            channel.bindCommandReader(commands, null);
            channel.setForkedProcess(process(true, 0));

            ReadableByteChannel stdOut = mock(ReadableByteChannel.class);
            when(stdOut.read(any(ByteBuffer.class))).thenReturn(-1);
            CountdownCloseable countdown = new CountdownCloseable(() -> {}, 1);

            URI uri = new URI(channel.getForkNodeConnectionString());
            try (Socket other = new Socket(uri.getHost(), uri.getPort())) {
                action.accept(other);
                try (Socket fork = new Socket(uri.getHost(), uri.getPort())) {
                    fork.getOutputStream().write(sessionId.getBytes(US_ASCII));

                    channel.bindEventHandler(event -> bye.countDown(), countdown, stdOut);
                    fork.getOutputStream().write(":maven-surefire-event:\u0003:bye:".getBytes(US_ASCII));

                    assertThat(bye.await(10, SECONDS)).isTrue();
                }
            }
        }
    }

    private interface ClientAction {
        void accept(Socket client) throws IOException;
    }

    private void assertConnectsLate(Process process) throws Exception {
        try (ForkChannel channel = factory.createForkChannel(arguments())) {
            channel.tryConnectToClient();
            channel.bindCommandReader(mock(CommandReader.class), null);
            channel.setForkedProcess(process);

            ReadableByteChannel stdOut = mock(ReadableByteChannel.class);
            when(stdOut.read(any(ByteBuffer.class))).thenReturn(-1);
            CountdownCloseable countdown = new CountdownCloseable(() -> {}, 1);

            URI uri = new URI(channel.getForkNodeConnectionString());
            try (Socket fork = new Socket()) {
                Thread connectLate = new Thread(() -> {
                    try {
                        Thread.sleep(3_000L);
                        fork.connect(new InetSocketAddress(uri.getHost(), uri.getPort()));
                    } catch (IOException | InterruptedException e) {
                        // the assert below fails
                    }
                });
                connectLate.start();

                channel.bindEventHandler(event -> {}, countdown, stdOut);
                connectLate.join();

                assertThat(fork.isConnected()).isTrue();
            }
        }
    }

    private static Process process(boolean alive, int exitCode) {
        Process process = mock(Process.class);
        when(process.isAlive()).thenReturn(alive);
        when(process.exitValue()).thenReturn(exitCode);
        return process;
    }

    private static int liveThreads() {
        return Thread.getAllStackTraces().size();
    }

    private static ForkNodeArguments arguments() {
        ForkNodeArguments arguments = mock(ForkNodeArguments.class);
        when(arguments.getConsoleLock()).thenReturn(new Object());
        return arguments;
    }
}
