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
package org.apache.maven.plugin.surefire.booterclient;

import javax.annotation.Nonnull;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.maven.plugin.surefire.CommonReflector;
import org.apache.maven.plugin.surefire.JdkAttributes;
import org.apache.maven.plugin.surefire.StartupReportConfiguration;
import org.apache.maven.plugin.surefire.SurefireProperties;
import org.apache.maven.plugin.surefire.booterclient.lazytestprovider.AbstractCommandReader;
import org.apache.maven.plugin.surefire.booterclient.lazytestprovider.Commandline;
import org.apache.maven.plugin.surefire.booterclient.lazytestprovider.NotifiableTestStream;
import org.apache.maven.plugin.surefire.booterclient.lazytestprovider.TestLessInputStream;
import org.apache.maven.plugin.surefire.booterclient.lazytestprovider.TestProvidingInputStream;
import org.apache.maven.plugin.surefire.booterclient.output.ForkClient;
import org.apache.maven.plugin.surefire.booterclient.output.InPluginProcessDumpSingleton;
import org.apache.maven.plugin.surefire.booterclient.output.NativeStdErrStreamConsumer;
import org.apache.maven.plugin.surefire.booterclient.output.ThreadedStreamConsumer;
import org.apache.maven.plugin.surefire.extensions.timeout.DefaultForkedProcessTimeoutContext;
import org.apache.maven.plugin.surefire.extensions.timeout.TimeoutExtensionDispatcher;
import org.apache.maven.plugin.surefire.log.api.ConsoleLogger;
import org.apache.maven.plugin.surefire.report.DefaultReporterFactory;
import org.apache.maven.plugin.surefire.report.ReportsMerger;
import org.apache.maven.surefire.api.booter.Shutdown;
import org.apache.maven.surefire.api.fork.ForkNodeArguments;
import org.apache.maven.surefire.api.provider.SurefireProvider;
import org.apache.maven.surefire.api.report.RunListener;
import org.apache.maven.surefire.api.report.SimpleReportEntry;
import org.apache.maven.surefire.api.report.StackTraceWriter;
import org.apache.maven.surefire.api.suite.RunResult;
import org.apache.maven.surefire.api.util.DefaultScanResult;
import org.apache.maven.surefire.api.util.SurefireReflectionException;
import org.apache.maven.surefire.api.util.TempFileManager;
import org.apache.maven.surefire.booter.AbstractPathConfiguration;
import org.apache.maven.surefire.booter.PropertiesWrapper;
import org.apache.maven.surefire.booter.ProviderConfiguration;
import org.apache.maven.surefire.booter.ProviderFactory;
import org.apache.maven.surefire.booter.StartupConfiguration;
import org.apache.maven.surefire.booter.SurefireBooterForkException;
import org.apache.maven.surefire.booter.SurefireExecutionException;
import org.apache.maven.surefire.booter.TypeEncodedValue;
import org.apache.maven.surefire.extensions.EventHandler;
import org.apache.maven.surefire.extensions.ForkChannel;
import org.apache.maven.surefire.extensions.ForkNodeFactory;
import org.apache.maven.surefire.extensions.ForkedProcessTimeoutContext;
import org.apache.maven.surefire.extensions.Stoppable;
import org.apache.maven.surefire.extensions.util.CommandlineExecutor;
import org.apache.maven.surefire.extensions.util.CommandlineStreams;
import org.apache.maven.surefire.extensions.util.CountdownCloseable;
import org.apache.maven.surefire.extensions.util.LineConsumerThread;

import static java.lang.StrictMath.min;
import static java.lang.System.currentTimeMillis;
import static java.lang.Thread.currentThread;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Collections.addAll;
import static java.util.UUID.randomUUID;
import static java.util.concurrent.Executors.newCachedThreadPool;
import static java.util.concurrent.Executors.newScheduledThreadPool;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static java.util.stream.Collectors.toList;
import static java.util.stream.StreamSupport.stream;
import static org.apache.maven.plugin.surefire.AbstractSurefireMojo.createCopyAndReplaceForkNumPlaceholder;
import static org.apache.maven.plugin.surefire.SurefireHelper.DUMP_FILE_PREFIX;
import static org.apache.maven.plugin.surefire.SurefireHelper.replaceForkThreadsInPath;
import static org.apache.maven.plugin.surefire.booterclient.ForkNumberBucket.drawNumber;
import static org.apache.maven.plugin.surefire.booterclient.ForkNumberBucket.returnNumber;
import static org.apache.maven.plugin.surefire.booterclient.lazytestprovider.TestLessInputStream.TestLessInputStreamBuilder;
import static org.apache.maven.surefire.api.cli.CommandLineOption.SHOW_ERRORS;
import static org.apache.maven.surefire.api.report.RunMode.NORMAL_RUN;
import static org.apache.maven.surefire.api.suite.RunResult.SUCCESS;
import static org.apache.maven.surefire.api.suite.RunResult.failure;
import static org.apache.maven.surefire.api.suite.RunResult.timeout;
import static org.apache.maven.surefire.api.util.internal.ConcurrencyUtils.runIfZeroCountDown;
import static org.apache.maven.surefire.api.util.internal.DaemonThreadFactory.newDaemonThread;
import static org.apache.maven.surefire.api.util.internal.DaemonThreadFactory.newDaemonThreadFactory;
import static org.apache.maven.surefire.api.util.internal.ShutdownHookUtils.addShutDownHook;
import static org.apache.maven.surefire.api.util.internal.ShutdownHookUtils.removeShutdownHook;
import static org.apache.maven.surefire.api.util.internal.StringUtils.NL;
import static org.apache.maven.surefire.booter.SystemPropertyManager.writePropertiesFile;
import static org.apache.maven.surefire.booter.SystemUtils.forkedJvmPidOf;
import static org.apache.maven.surefire.booter.SystemUtils.toJdkHomeFromJre;

/**
 * Starts the fork or runs in-process.
 * <br>
 * Lives only on the plugin-side (not present in remote vms)
 * <br>
 * Knows how to fork new vms and also how to delegate non-forking invocation to SurefireStarter directly.
 *
 * @author Jason van Zyl
 * @author Emmanuel Venisse
 * @author Brett Porter
 * @author Dan Fabulich
 * @author Carlos Sanchez
 * @author Kristian Rosenvold
 */
public class ForkStarter {
    /**
     * The skip message of a test class whose JVM we didn't start. {@code runLastFailed} looks for it in the reports,
     * and the run order statistics keep what they know about such a class.
     */
    public static final String NOT_STARTED = "skipAfterFailureCount has been reached";

    private static final String EXECUTION_EXCEPTION = "ExecutionException";

    private static final long PING_IN_SECONDS = 10;

    private static final int TIMEOUT_CHECK_PERIOD_MILLIS = 100;

    private static final ThreadFactory FORKED_JVM_DAEMON_THREAD_FACTORY =
            newDaemonThreadFactory("surefire-fork-starter");

    private static final ThreadFactory SHUTDOWN_HOOK_THREAD_FACTORY =
            newDaemonThreadFactory("surefire-jvm-killer-shutdownhook");

    private static final AtomicInteger SYSTEM_PROPERTIES_FILE_COUNTER = new AtomicInteger();

    private final Set<String> logsAtEnd = new ConcurrentSkipListSet<>();

    private final ScheduledExecutorService pingThreadScheduler = createPingScheduler();

    private final ScheduledExecutorService timeoutCheckScheduler;

    private final ExecutorService timeoutHandlerExecutor;

    private final Queue<ForkClient> currentForkClients;

    private final int forkedProcessTimeoutInSeconds;

    private final TimeoutExtensionDispatcher timeoutExtensionDispatcher;

    private final Map<String, String> forkedProcessTimeoutExtensionContext;

    private final ProviderConfiguration providerConfiguration;

    private final StartupConfiguration startupConfiguration;

    private final ForkConfiguration forkConfiguration;

    private final StartupReportConfiguration startupReportConfiguration;

    private final ConsoleLogger log;

    private final ReportsMerger reportMerger;

    private final Collection<DefaultReporterFactory> defaultReporterFactories;

    /**
     * Closes stuff, with a shutdown hook to make sure things really get closed.
     */
    private final class CloseableCloser implements Runnable, Closeable {
        private final int jvmRun;

        private final Queue<Closeable> testProvidingInputStream;

        private final Thread inputStreamCloserHook;

        CloseableCloser(int jvmRun, Closeable... testProvidingInputStream) {
            this.jvmRun = jvmRun;
            this.testProvidingInputStream = new ConcurrentLinkedQueue<>();
            addAll(this.testProvidingInputStream, testProvidingInputStream);
            if (this.testProvidingInputStream.isEmpty()) {
                inputStreamCloserHook = null;
            } else {
                inputStreamCloserHook = newDaemonThread(this, "closer-shutdown-hook");
                addShutDownHook(inputStreamCloserHook);
            }
        }

        @Override
        @SuppressWarnings("checkstyle:innerassignment")
        public void run() {
            for (Closeable closeable; (closeable = testProvidingInputStream.poll()) != null; ) {
                try {
                    closeable.close();
                } catch (IOException | RuntimeException e) {
                    // This error does not fail a test and does not necessarily mean that the forked JVM std/out stream
                    // was not closed, see ThreadedStreamConsumer. This error means that JVM wrote messages to a native
                    // stream which could not be parsed or report failed. The tests may still correctly run nevertheless
                    // this exception happened => warning on console. The user would see hint to check dump file only
                    // if tests failed, but if this does not happen then printing warning to console is the only way to
                    // inform the users.
                    String msg = "ForkStarter IOException: " + e.getLocalizedMessage() + ".";
                    File reportsDir = reportMerger.getReportsDirectory();
                    File dump =
                            InPluginProcessDumpSingleton.getSingleton().dumpStreamException(e, msg, reportsDir, jvmRun);
                    log.warning(msg + " See the dump file " + dump.getAbsolutePath());
                }
            }
        }

        @Override
        public void close() {
            try {
                run();
            } finally {
                testProvidingInputStream.clear();
                if (inputStreamCloserHook != null) {
                    removeShutdownHook(inputStreamCloserHook);
                }
            }
        }

        void addCloseable(Closeable closeable) {
            testProvidingInputStream.add(closeable);
        }
    }

    public ForkStarter(
            ProviderConfiguration providerConfiguration,
            StartupConfiguration startupConfiguration,
            ForkConfiguration forkConfiguration,
            int forkedProcessTimeoutInSeconds,
            StartupReportConfiguration startupReportConfiguration,
            ConsoleLogger log) {
        this(
                providerConfiguration,
                startupConfiguration,
                forkConfiguration,
                forkedProcessTimeoutInSeconds,
                startupReportConfiguration,
                log,
                null);
    }

    public ForkStarter(
            ProviderConfiguration providerConfiguration,
            StartupConfiguration startupConfiguration,
            ForkConfiguration forkConfiguration,
            int forkedProcessTimeoutInSeconds,
            StartupReportConfiguration startupReportConfiguration,
            ConsoleLogger log,
            Map<String, String> forkedProcessTimeoutExtensionContext) {
        this.forkConfiguration = forkConfiguration;
        this.providerConfiguration = providerConfiguration;
        this.forkedProcessTimeoutInSeconds = forkedProcessTimeoutInSeconds;
        this.startupConfiguration = startupConfiguration;
        this.startupReportConfiguration = startupReportConfiguration;
        this.log = log;
        this.forkedProcessTimeoutExtensionContext = forkedProcessTimeoutExtensionContext == null
                ? Collections.<String, String>emptyMap()
                : Collections.unmodifiableMap(new HashMap<>(forkedProcessTimeoutExtensionContext));
        reportMerger = new DefaultReporterFactory(startupReportConfiguration, log);
        reportMerger.runStarting();
        defaultReporterFactories = new ConcurrentLinkedQueue<>();
        currentForkClients = new ConcurrentLinkedQueue<>();
        timeoutCheckScheduler = createTimeoutCheckScheduler();
        timeoutHandlerExecutor = createTimeoutHandlerExecutor();
        timeoutExtensionDispatcher = new TimeoutExtensionDispatcher(log);
        triggerTimeoutCheck();
    }

    public RunResult run(@Nonnull SurefireProperties effectiveSystemProperties, @Nonnull DefaultScanResult scanResult)
            throws SurefireBooterForkException {
        try {
            Map<String, String> providerProperties = providerConfiguration.getProviderProperties();
            scanResult.writeTo(providerProperties);
            return isForkOnce() ? run(effectiveSystemProperties, providerProperties) : run(effectiveSystemProperties);
        } finally {
            reportMerger.mergeFromOtherFactories(defaultReporterFactories);
            reportMerger.close();
            pingThreadScheduler.shutdownNow();
            timeoutCheckScheduler.shutdownNow();
            timeoutHandlerExecutor.shutdownNow();
            timeoutExtensionDispatcher.close();
            for (String line : logsAtEnd) {
                log.warning(line);
            }
        }
    }

    public void killOrphanForks() {
        for (ForkClient fork : currentForkClients) {
            fork.kill();
        }
    }

    private RunResult run(SurefireProperties effectiveSystemProps, Map<String, String> providerProperties)
            throws SurefireBooterForkException {
        TestLessInputStreamBuilder builder = new TestLessInputStreamBuilder();
        TestLessInputStream stream = builder.build();
        Thread shutdown = createImmediateShutdownHookThread(builder, providerConfiguration.getShutdown());
        ScheduledFuture<?> ping = triggerPingTimerForShutdown(builder);
        int forkNumber = drawNumber();
        PropertiesWrapper props = new PropertiesWrapper(providerProperties);
        try {
            addShutDownHook(shutdown);
            DefaultReporterFactory forkedReporterFactory =
                    new DefaultReporterFactory(startupReportConfiguration, log, forkNumber);
            defaultReporterFactories.add(forkedReporterFactory);
            ForkClient forkClient = new ForkClient(forkedReporterFactory, stream, forkNumber);
            ForkNodeFactory node = forkConfiguration.getForkNodeFactory();
            return forkConfiguration.getPluginPlatform().isShutdown()
                    ? new RunResult(0, 0, 0, 0)
                    : fork(null, props, forkClient, effectiveSystemProps, forkNumber, stream, node, false);
        } finally {
            returnNumber(forkNumber);
            removeShutdownHook(shutdown);
            ping.cancel(true);
            builder.removeStream(stream);
        }
    }

    private RunResult run(SurefireProperties effectiveSystemProperties) throws SurefireBooterForkException {
        return forkConfiguration.isReuseForks()
                ? runSuitesForkOnceMultiple(effectiveSystemProperties, forkConfiguration.getForkCount())
                : runSuitesForkPerTestSet(effectiveSystemProperties, forkConfiguration.getForkCount());
    }

    private boolean isForkOnce() {
        return forkConfiguration.isReuseForks() && forkConfiguration.getForkCount() == 1;
    }

    @SuppressWarnings("checkstyle:magicnumber")
    private RunResult runSuitesForkOnceMultiple(SurefireProperties effectiveSystemProps, int forkCount)
            throws SurefireBooterForkException {
        ThreadPoolExecutor executor =
                new ThreadPoolExecutor(forkCount, forkCount, 60L, SECONDS, new ArrayBlockingQueue<>(forkCount));
        executor.setThreadFactory(FORKED_JVM_DAEMON_THREAD_FACTORY);

        Queue<String> tests = new ConcurrentLinkedQueue<>();

        for (String testClassName : getTestClassNames(effectiveSystemProps)) {
            tests.add(testClassName);
        }

        Queue<TestProvidingInputStream> forks = new ConcurrentLinkedQueue<>();

        for (int forkNum = 0, total = min(forkCount, tests.size()); forkNum < total; forkNum++) {
            forks.add(new TestProvidingInputStream(tests));
        }

        Thread shutdown = createShutdownHookThread(forks, providerConfiguration.getShutdown());
        addShutDownHook(shutdown);
        ScheduledFuture<?> ping = triggerPingTimerForShutdown(forks);

        try {
            int failFastCount = providerConfiguration.getSkipAfterFailureCount();
            AtomicInteger remainingFailures = new AtomicInteger(failFastCount);
            Collection<Future<RunResult>> results = forks.stream()
                    .filter(fork -> !forkConfiguration.getPluginPlatform().isShutdown())
                    .map(fork -> (Callable<RunResult>) () -> {
                        int forkNumber = drawNumber();
                        DefaultReporterFactory reporter =
                                new DefaultReporterFactory(startupReportConfiguration, log, forkNumber);
                        defaultReporterFactories.add(reporter);
                        ForkClient client = new ForkClient(reporter, fork, forkNumber);
                        client.setStopOnNextTestListener(
                                () -> runIfZeroCountDown(() -> notifyStreamsToSkipTests(forks), remainingFailures));
                        Map<String, String> providerProperties = providerConfiguration.getProviderProperties();
                        PropertiesWrapper keyValues = new PropertiesWrapper(providerProperties);
                        ForkNodeFactory node = forkConfiguration.getForkNodeFactory();
                        try {
                            return fork(null, keyValues, client, effectiveSystemProps, forkNumber, fork, node, true);
                        } finally {
                            returnNumber(forkNumber);
                        }
                    })
                    .map(executor::submit)
                    .collect(toList());

            return awaitResultsDone(results, executor);
        } finally {
            removeShutdownHook(shutdown);
            ping.cancel(true);
            closeExecutor(executor);
        }
    }

    private static void notifyStreamsToSkipTests(Collection<? extends NotifiableTestStream> notifiableTestStreams) {
        for (NotifiableTestStream notifiableTestStream : notifiableTestStreams) {
            notifiableTestStream.skipSinceNextTest();
        }
    }

    @SuppressWarnings("checkstyle:magicnumber")
    private RunResult runSuitesForkPerTestSet(SurefireProperties effectiveSystemProps, int forkCount)
            throws SurefireBooterForkException {
        TestLessInputStreamBuilder builder = new TestLessInputStreamBuilder();
        Thread shutdown = createCachableShutdownHookThread(builder, providerConfiguration.getShutdown());
        ThreadPoolExecutor executor =
                new ThreadPoolExecutor(forkCount, forkCount, 60, SECONDS, new LinkedBlockingQueue<>());
        executor.setThreadFactory(FORKED_JVM_DAEMON_THREAD_FACTORY);
        ScheduledFuture<?> ping = triggerPingTimerForShutdown(builder);
        try {
            addShutDownHook(shutdown);
            int failFastCount = providerConfiguration.getSkipAfterFailureCount();
            AtomicInteger remainingFailures = new AtomicInteger(failFastCount);
            Collection<Future<RunResult>> results = stream(
                            getForkPerTestSetTestSets(effectiveSystemProps).spliterator(), false)
                    .filter(fork -> !forkConfiguration.getPluginPlatform().isShutdown())
                    .map(testSet -> (Callable<RunResult>) () -> {
                        int forkNumber = drawNumber();
                        DefaultReporterFactory forkedReporterFactory =
                                new DefaultReporterFactory(startupReportConfiguration, log, forkNumber);
                        defaultReporterFactories.add(forkedReporterFactory);
                        TestLessInputStream stream = builder.build();
                        ForkClient forkClient = new ForkClient(forkedReporterFactory, stream, forkNumber);
                        NotifiableTestStream notifiable = builder.getCachableCommands();
                        forkClient.setStopOnNextTestListener(
                                () -> runIfZeroCountDown(notifiable::skipSinceNextTest, remainingFailures));
                        Map<String, String> providerProperties = providerConfiguration.getProviderProperties();
                        PropertiesWrapper keyValues = new PropertiesWrapper(providerProperties);
                        ForkNodeFactory node = forkConfiguration.getForkNodeFactory();
                        try {
                            // after builder.build(), so that a JVM started just before still gets the skip command
                            if (failFastCount > 0 && remainingFailures.get() == 0) {
                                return reportSkipped(testSet, forkedReporterFactory);
                            }
                            return fork(
                                    testSet,
                                    keyValues,
                                    forkClient,
                                    effectiveSystemProps,
                                    forkNumber,
                                    stream,
                                    node,
                                    false);
                        } finally {
                            returnNumber(forkNumber);
                            builder.removeStream(stream);
                        }
                    })
                    .map(executor::submit)
                    .collect(toList());

            return awaitResultsDone(results, executor);
        } finally {
            removeShutdownHook(shutdown);
            ping.cancel(true);
            closeExecutor(executor);
        }
    }

    /**
     * Reports a test class as one skipped test. Only the JVM we don't start could tell which tests it has.
     */
    private static RunResult reportSkipped(Object testSet, DefaultReporterFactory reporterFactory) {
        String className = testSet instanceof TypeEncodedValue
                ? ((TypeEncodedValue) testSet).getValue()
                : ((Class<?>) testSet).getName();
        RunListener listener = reporterFactory.createTestReportListener();
        SimpleReportEntry skipped =
                SimpleReportEntry.ignored(NORMAL_RUN, 1L, className, null, className, null, NOT_STARTED);
        listener.testSetStarting(skipped);
        listener.testSkipped(skipped);
        listener.testSetCompleted(skipped);
        return reporterFactory.getGlobalRunStatistics().getRunResult();
    }

    private static RunResult awaitResultsDone(Collection<Future<RunResult>> results, ExecutorService executorService)
            throws SurefireBooterForkException {
        RunResult globalResult = new RunResult(0, 0, 0, 0);
        SurefireBooterForkException exception = null;
        for (Future<RunResult> result : results) {
            try {
                RunResult cur = result.get();
                if (cur != null) {
                    globalResult = globalResult.aggregate(cur);
                } else {
                    throw new SurefireBooterForkException("No results for " + result.toString());
                }
            } catch (InterruptedException e) {
                executorService.shutdownNow();
                currentThread().interrupt();
                throw new SurefireBooterForkException("Interrupted", e);
            } catch (ExecutionException e) {
                Throwable realException = e.getCause();
                if (realException == null) {
                    if (exception == null) {
                        exception = new SurefireBooterForkException(EXECUTION_EXCEPTION);
                    }
                } else {
                    String previousError = "";
                    if (exception != null
                            && !EXECUTION_EXCEPTION.equals(
                                    exception.getLocalizedMessage().trim())) {
                        previousError = exception.getLocalizedMessage() + "\n";
                    }
                    String error = previousError + EXECUTION_EXCEPTION + " " + realException.getLocalizedMessage();
                    exception = new SurefireBooterForkException(error, realException);
                }
            }
        }

        if (exception != null) {
            throw exception;
        }

        return globalResult;
    }

    @SuppressWarnings("checkstyle:magicnumber")
    private void closeExecutor(ExecutorService executorService) throws SurefireBooterForkException {
        executorService.shutdown();
        try {
            // Should stop immediately, as we got all the results if we are here
            executorService.awaitTermination(60 * 60, SECONDS);
        } catch (InterruptedException e) {
            currentThread().interrupt();
            throw new SurefireBooterForkException("Interrupted", e);
        }
    }

    private RunResult fork(
            Object testSet,
            PropertiesWrapper providerProperties,
            ForkClient forkClient,
            SurefireProperties effectiveSystemProperties,
            int forkNumber,
            AbstractCommandReader commandReader,
            ForkNodeFactory forkNodeFactory,
            boolean readTestsFromInStream)
            throws SurefireBooterForkException {
        return fork(
                testSet,
                providerProperties,
                forkClient,
                effectiveSystemProperties,
                forkNumber,
                commandReader,
                forkNodeFactory,
                readTestsFromInStream,
                null);
    }

    private RunResult fork(
            Object testSet,
            PropertiesWrapper providerProperties,
            ForkClient forkClient,
            SurefireProperties effectiveSystemProperties,
            int forkNumber,
            AbstractCommandReader commandReader,
            ForkNodeFactory forkNodeFactory,
            boolean readTestsFromInStream,
            String discoverTestsOutputFile)
            throws SurefireBooterForkException {
        CloseableCloser closer = new CloseableCloser(forkNumber, commandReader);
        final String tempDir;
        final File surefireProperties;
        final File systPropsFile;
        final ForkChannel forkChannel;
        File dumpLogDir = replaceForkThreadsInPath(startupReportConfiguration.getReportsDirectory(), forkNumber);
        // the files written for this fork, deleted when it ends, or right away if it can't start
        List<File> forkFiles = new ArrayList<>();
        try {
            ForkNodeArguments forkNodeArguments = new ForkedNodeArg(
                    forkConfiguration.isDebug(),
                    forkNumber,
                    dumpLogDir,
                    randomUUID().toString());
            forkChannel = forkNodeFactory.createForkChannel(forkNodeArguments);
            closer.addCloseable(forkChannel);
            tempDir = forkConfiguration.getTempDirectory().getCanonicalPath();
            BooterSerializer booterSerializer = new BooterSerializer(forkConfiguration);
            Long pluginPid = forkConfiguration.getPluginPlatform().getPluginPid();
            log.debug("Determined Maven Process ID " + pluginPid);
            String connectionString = forkChannel.getForkNodeConnectionString();
            logForkChannelConnectionString(log, forkNumber, connectionString, forkChannel);
            surefireProperties = booterSerializer.serialize(
                    providerProperties,
                    providerConfiguration,
                    startupConfiguration,
                    testSet,
                    readTestsFromInStream,
                    pluginPid,
                    forkNumber,
                    connectionString,
                    discoverTestsOutputFile);
            forkFiles.add(surefireProperties);

            if (effectiveSystemProperties != null) {
                SurefireProperties filteredProperties =
                        createCopyAndReplaceForkNumPlaceholder(effectiveSystemProperties, forkNumber);

                systPropsFile = writePropertiesFile(
                        filteredProperties,
                        forkConfiguration.getTempDirectory(),
                        "surefire_" + SYSTEM_PROPERTIES_FILE_COUNTER.getAndIncrement(),
                        forkConfiguration.isDebug());
                forkFiles.add(systPropsFile);
            } else {
                systPropsFile = null;
            }
        } catch (IOException e) {
            deleteForkFiles(forkFiles);
            throw new SurefireBooterForkException("Error creating properties files for forking", e);
        }

        Commandline cli;
        try {
            cli = forkConfiguration.createCommandLine(startupConfiguration, forkNumber, dumpLogDir);
        } catch (SurefireBooterForkException | RuntimeException e) {
            deleteForkFiles(forkFiles);
            throw e;
        }
        forkFiles.forEach(cli::addTempFile);

        cli.createArg().setValue(tempDir);
        cli.createArg().setValue(DUMP_FILE_PREFIX + forkNumber);
        cli.createArg().setValue(surefireProperties.getName());
        if (systPropsFile != null) {
            cli.createArg().setValue(systPropsFile.getName());
        }

        ThreadedStreamConsumer eventConsumer = new ThreadedStreamConsumer(forkClient);
        closer.addCloseable(eventConsumer);

        log.debug("Forking command line: " + cli);

        Integer result = null;
        RunResult runResult = null;
        SurefireBooterForkException booterForkException = null;
        Stoppable err = null;
        DefaultReporterFactory reporter = forkClient.getDefaultReporterFactory();
        currentForkClients.add(forkClient);
        CountdownCloseable countdownCloseable =
                new CountdownCloseable(eventConsumer, forkChannel.getCountdownCloseablePermits());
        final AtomicReference<ForkedProcessTimeoutContext> timeoutContext = new AtomicReference<>();
        try (CommandlineExecutor exec = new CommandlineExecutor(cli, countdownCloseable)) {
            forkChannel.tryConnectToClient();
            CommandlineStreams streams = exec.execute();
            closer.addCloseable(streams);
            forkChannel.setForkedProcess(exec.getProcess());

            // set before the channel binds, which can block until the fork connects, so a hang there gets dumped too
            if (timeoutExtensionDispatcher.hasExtensions() && forkedProcessTimeoutInSeconds > 0) {
                Process process = exec.getProcess();
                JdkAttributes jdk = forkConfiguration.getJdkForTests();
                File javaExecutable = jdk == null ? null : jdk.getJvmExecutable();
                forkClient.setTimeoutDetectedListener(() -> {
                    // Find the PID now, the JVM may be a child of the shell Surefire started
                    Long pid = forkedJvmPidOf(process, javaExecutable == null ? null : javaExecutable.getName());
                    ForkedProcessTimeoutContext context = new DefaultForkedProcessTimeoutContext(
                            pid == null ? -1L : pid,
                            forkNumber,
                            javaExecutable,
                            startupReportConfiguration.getReportsDirectory(),
                            forkedProcessTimeoutInSeconds,
                            log,
                            forkedProcessTimeoutExtensionContext);
                    timeoutContext.set(context);
                    timeoutExtensionDispatcher.fireTimeoutDetected(context);
                });
            }

            if (forkedProcessTimeoutInSeconds > 0 && !waitsForDebugger(cli)) {
                forkClient.forkStarted(currentTimeMillis());
            }

            err = bindErrorStream(forkNumber, countdownCloseable, streams, forkClient.getConsoleOutputReceiver());

            forkChannel.bindCommandReader(commandReader, streams.getStdInChannel());

            forkChannel.bindEventHandler(eventConsumer, countdownCloseable, streams.getStdOutChannel());

            log.debug("Fork Channel [" + forkNumber + "] connected to the client.");

            result = exec.awaitExit();

            if (forkClient.hadTimeout()) {
                runResult = timeout(reporter.getGlobalRunStatistics().getRunResult());
            } else if (result != SUCCESS) {
                booterForkException =
                        new SurefireBooterForkException("Error occurred in starting fork, check output in log");
            }
        } catch (InterruptedException e) {
            log.error("Closing the streams after (InterruptedException) '" + e.getLocalizedMessage() + "'");
            // maybe implement it in the Future.cancel() of the extension or similar
            forkChannel.disable();
            if (err != null) {
                err.disable();
            }
        } catch (Exception e) {
            // IOException from the process start, the pipes or the sockets
            runResult = failure(reporter.getGlobalRunStatistics().getRunResult(), e);
            String cliErr = e.getLocalizedMessage();
            Throwable cause = e.getCause();
            booterForkException =
                    new SurefireBooterForkException("Error while executing forked tests.", cliErr, cause, runResult);
        } finally {
            log.debug("Closing the fork " + forkNumber + " after "
                    + (forkClient.isSaidGoodBye() ? "saying GoodBye." : "not saying Good Bye."));
            currentForkClients.remove(forkClient);
            closer.close();
            deleteForkFiles(cli.getTempFiles());

            if (runResult == null) {
                runResult = reporter.getGlobalRunStatistics().getRunResult();
            }

            ForkedProcessTimeoutContext context = timeoutContext.get();
            if (runResult.isTimeout() && context != null) {
                timeoutExtensionDispatcher.fireForkExited(context, runResult);
            }

            if (!runResult.isTimeout()) {
                Throwable cause = booterForkException == null ? null : booterForkException.getCause();
                String detail = booterForkException == null ? "" : "\n" + booterForkException.getMessage();

                if (forkClient.isErrorInFork()) {
                    StackTraceWriter errorInFork = forkClient.getErrorInFork();
                    String errorInForkMessage = errorInFork == null
                            ? null
                            : errorInFork.getThrowable().getLocalizedMessage();
                    boolean showStackTrace =
                            providerConfiguration.getMainCliOptions().contains(SHOW_ERRORS);
                    String stackTrace = errorInForkMessage;
                    if (showStackTrace) {
                        if (errorInFork != null) {
                            if (stackTrace == null) {
                                stackTrace = "";
                            } else {
                                stackTrace += NL;
                            }
                            stackTrace += errorInFork.writeTrimmedTraceToString();
                        }
                    }
                    //noinspection ThrowFromFinallyBlock
                    throw new SurefireBooterForkException(
                            "There was an error in the forked process"
                                    + detail
                                    + (stackTrace == null ? "" : "\n" + stackTrace),
                            cause);
                }
                if (!forkClient.isSaidGoodBye()) {
                    String errorCode = result == null ? "" : "\nProcess Exit Code: " + result;
                    String testsInProgress = forkClient.hasTestsInProgress() ? "\nCrashed tests:" : "";
                    for (String test : forkClient.testsInProgress()) {
                        testsInProgress += "\n" + test;
                    }
                    // noinspection ThrowFromFinallyBlock
                    throw new SurefireBooterForkException(
                            "The forked VM terminated without properly saying goodbye. VM crash or System.exit called?"
                                    + "\nCommand was " + cli.toString() + detail + errorCode + testsInProgress,
                            cause);
                }
            }

            if (booterForkException != null) {
                throw booterForkException;
            }
        }

        return runResult;
    }

    /**
     * Deletes the files written for this fork now that it has ended. With {@code reuseForks=false} every test class
     * gets its own fork, so they would pile up until the end of the run. With {@code -X} they are kept, like the
     * rest of the temp dir.
     */
    private void deleteForkFiles(List<File> files) {
        if (forkConfiguration.isDebug()) {
            return;
        }
        TempFileManager tempFiles = TempFileManager.instance(forkConfiguration.getTempDirectory());
        for (File file : files) {
            if (!tempFiles.delete(file)) {
                log.debug("Could not delete the fork file " + file);
            }
        }
    }

    /**
     * A fork started with a debugger may wait for the IDE to attach, which can take any time, so its timeout only
     * starts with its first test set. The JVM also picks up options from an {@code @argfile} and from the
     * {@code JAVA_TOOL_OPTIONS} and {@code JDK_JAVA_OPTIONS} variables, so look there too.
     */
    static boolean waitsForDebugger(Commandline cli) {
        for (String argument : cli.getArguments()) {
            if (startsDebugger(argument)
                    || argument.startsWith("@") && startsDebugger(readArgFile(cli, argument.substring(1)))) {
                return true;
            }
        }
        Map<String, String> env = cli.toProcessBuilder().environment();
        return startsDebugger(env.get("JAVA_TOOL_OPTIONS")) || startsDebugger(env.get("JDK_JAVA_OPTIONS"));
    }

    static String redactSessionId(String connectionString) {
        return connectionString.replaceAll("([?&]sessionId=)[^&]*", "$1<redacted>");
    }

    static void logForkChannelConnectionString(
            ConsoleLogger log, int forkNumber, String connectionString, ForkChannel forkChannel) {
        log.debug("Fork Channel [" + forkNumber + "] connection string '" + redactSessionId(connectionString)
                + "' for the implementation " + forkChannel.getClass());
    }

    private static boolean startsDebugger(String options) {
        return options != null
                && (options.contains("-Xdebug") || options.contains("-agentlib:jdwp") || options.contains("-Xrunjdwp"));
    }

    private static String readArgFile(Commandline cli, String path) {
        File file = new File(path);
        if (!file.isAbsolute() && cli.getWorkingDirectory() != null) {
            file = new File(cli.getWorkingDirectory(), path);
        }
        if (cli.getTempFiles().contains(file)) {
            // surefire's own argfile only holds paths, never argLine
            return "";
        }
        try {
            // the JVM reads argfiles in the platform encoding
            return new String(Files.readAllBytes(file.toPath()), Charset.defaultCharset());
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }

    private static Stoppable bindErrorStream(
            int forkNumber, CountdownCloseable countdownCloseable, CommandlineStreams streams, Object errorStreamLock) {
        EventHandler<String> errConsumer = new NativeStdErrStreamConsumer(errorStreamLock);
        LineConsumerThread stdErr = new LineConsumerThread(
                "fork-" + forkNumber + "-err-thread", streams.getStdErrChannel(), errConsumer, countdownCloseable);
        stdErr.start();
        return stdErr;
    }

    private Iterable<Class<?>> getSuitesIterator() throws SurefireBooterForkException {
        try {
            AbstractPathConfiguration classpathConfiguration = startupConfiguration.getClasspathConfiguration();
            ClassLoader unifiedClassLoader = classpathConfiguration.createMergedClassLoader();

            CommonReflector commonReflector = new CommonReflector(unifiedClassLoader);
            Object reporterFactory = commonReflector.createReportingReporterFactory(startupReportConfiguration, log);

            ProviderFactory providerFactory = new ProviderFactory(
                    startupConfiguration, providerConfiguration, unifiedClassLoader, reporterFactory);
            SurefireProvider surefireProvider = providerFactory.createProvider(false);
            return surefireProvider.getSuites();
        } catch (SurefireExecutionException e) {
            throw new SurefireBooterForkException("Unable to create classloader to find test suites", e);
        } catch (SurefireReflectionException e) {
            // errors thrown inside the provider arrive wrapped
            throw cannotListTests(e.getCause());
        } catch (UnsupportedClassVersionError e) {
            throw cannotListTests(e);
        }
    }

    /**
     * An unchecked exception would stop the build before Failsafe gets to post-integration-test, so use the one the
     * mojos know how to report.
     */
    static SurefireBooterForkException cannotListTests(Throwable cause) {
        String message = cause instanceof UnsupportedClassVersionError
                ? "Could not load the test classes to figure out which tests to run. This usually means the tests "
                        + "were compiled with a newer JDK than the one running Maven, and forking (forkCount greater "
                        + "than 1 or reuseForks=false) needs to list the tests using Maven's own JVM. Point the "
                        + "'jvm' parameter or a 'jdk' toolchain at a JDK that is at least as new as the one used to "
                        + "compile the tests."
                : "Unable to list the tests to run: " + cause;
        return new SurefireBooterForkException(message, cause);
    }

    /**
     * Gives back the names of the test classes to run. If the tests run in a different JVM than Maven itself
     * (because a {@code jdk} toolchain or the {@code jvm} parameter is set), we ask a short-lived fork to list
     * them, so Maven never has to load test classes that may be compiled for a newer JDK. Otherwise we just
     * list them here, like before.
     *
     * @see <a href="https://github.com/apache/maven-surefire/issues/2151">Issue 2151</a>
     */
    private List<String> getTestClassNames(SurefireProperties effectiveSystemProperties)
            throws SurefireBooterForkException {
        if (isForkJvmDifferentFromBuildJvm()) {
            return discoverTestClassNames(effectiveSystemProperties);
        }
        List<String> testClassNames = new ArrayList<>();
        for (Class<?> clazz : getSuitesIterator()) {
            testClassNames.add(clazz.getName());
        }
        return testClassNames;
    }

    /**
     * Gives back the test sets for {@code fork-per-test-set} runs. When the tests run in a different JVM than Maven,
     * we discover the class names in a fork (see {@link #getTestClassNames}) and wrap each one as a
     * {@link TypeEncodedValue} of type {@link Class}, so every fork loads the class with its own JVM. Otherwise we
     * reuse the already-loaded {@link Class} instances, like before.
     */
    private Iterable<?> getForkPerTestSetTestSets(SurefireProperties effectiveSystemProperties)
            throws SurefireBooterForkException {
        if (isForkJvmDifferentFromBuildJvm()) {
            return discoverTestClassNames(effectiveSystemProperties).stream()
                    .map(testClassName -> new TypeEncodedValue(Class.class.getName(), testClassName))
                    .collect(toList());
        }
        return getSuitesIterator();
    }

    /**
     * @return {@code true} when the tests run in a different JDK than Maven (set through a {@code jdk} toolchain or the
     *     {@code jvm} parameter), in which case we need a fork to list the test classes.
     */
    private boolean isForkJvmDifferentFromBuildJvm() {
        File testsJdkHome = forkConfiguration.getJdkForTests().getJdkHome();
        return testsJdkHome != null && !testsJdkHome.equals(toJdkHomeFromJre());
    }

    /**
     * Starts one short-lived fork with the configured test JVM that lists the test classes to run and writes their
     * names to a temporary file, then reads them back. The candidate class names already travel to the fork through
     * the provider properties (from the directory scan Maven did earlier), so no test class is loaded in Maven's JVM.
     */
    private List<String> discoverTestClassNames(SurefireProperties effectiveSystemProperties)
            throws SurefireBooterForkException {
        File discoveryFile;
        try {
            discoveryFile =
                    File.createTempFile("surefire-discovered-tests", ".txt", forkConfiguration.getTempDirectory());
        } catch (IOException e) {
            throw new SurefireBooterForkException("Cannot create temporary file for test discovery", e);
        }

        TestLessInputStreamBuilder builder = new TestLessInputStreamBuilder();
        TestLessInputStream stream = builder.build();
        Thread shutdown = createImmediateShutdownHookThread(builder, providerConfiguration.getShutdown());
        ScheduledFuture<?> ping = triggerPingTimerForShutdown(builder);
        int forkNumber = drawNumber();
        PropertiesWrapper props = new PropertiesWrapper(providerConfiguration.getProviderProperties());
        try {
            addShutDownHook(shutdown);
            DefaultReporterFactory forkedReporterFactory =
                    new DefaultReporterFactory(startupReportConfiguration, log, forkNumber);
            defaultReporterFactories.add(forkedReporterFactory);
            ForkClient forkClient = new ForkClient(forkedReporterFactory, stream, forkNumber);
            ForkNodeFactory node = forkConfiguration.getForkNodeFactory();
            if (!forkConfiguration.getPluginPlatform().isShutdown()) {
                RunResult result = fork(
                        null,
                        props,
                        forkClient,
                        effectiveSystemProperties,
                        forkNumber,
                        stream,
                        node,
                        false,
                        discoveryFile.getAbsolutePath());
                if (result.isTimeout()) {
                    // the list of test classes is incomplete, so running it could pass a build that ran no tests
                    throw new SurefireBooterForkException("The test-listing fork was killed after "
                            + forkedProcessTimeoutInSeconds
                            + " seconds (forkedProcessTimeoutInSeconds) before it listed the test classes.");
                }
            }
            List<String> testClassNames = readTestClassNames(discoveryFile);
            if (testClassNames.isEmpty()) {
                log.warning("The test-listing fork did not discover any test class (see " + discoveryFile
                        + "). No tests will run.");
            }
            return testClassNames;
        } finally {
            returnNumber(forkNumber);
            removeShutdownHook(shutdown);
            ping.cancel(true);
            builder.removeStream(stream);
            if (!forkConfiguration.isDebug() && !discoveryFile.delete()) {
                discoveryFile.deleteOnExit();
            }
        }
    }

    private static List<String> readTestClassNames(File discoveryFile) throws SurefireBooterForkException {
        if (!discoveryFile.isFile()) {
            return Collections.emptyList();
        }
        try {
            return Files.readAllLines(discoveryFile.toPath(), UTF_8).stream()
                    .map(String::trim)
                    .filter(line -> !line.isEmpty())
                    .collect(toList());
        } catch (IOException e) {
            throw new SurefireBooterForkException("Cannot read discovered tests from " + discoveryFile, e);
        }
    }

    private static Thread createImmediateShutdownHookThread(
            final TestLessInputStreamBuilder builder, final Shutdown shutdownType) {
        return SHUTDOWN_HOOK_THREAD_FACTORY.newThread(new Runnable() {
            @Override
            public void run() {
                builder.getImmediateCommands().shutdown(shutdownType);
            }
        });
    }

    private static Thread createCachableShutdownHookThread(
            final TestLessInputStreamBuilder builder, final Shutdown shutdownType) {
        return SHUTDOWN_HOOK_THREAD_FACTORY.newThread(new Runnable() {
            @Override
            public void run() {
                builder.getCachableCommands().shutdown(shutdownType);
            }
        });
    }

    private static Thread createShutdownHookThread(
            final Iterable<TestProvidingInputStream> streams, final Shutdown shutdownType) {
        return SHUTDOWN_HOOK_THREAD_FACTORY.newThread(new Runnable() {
            @Override
            public void run() {
                for (TestProvidingInputStream stream : streams) {
                    stream.shutdown(shutdownType);
                }
            }
        });
    }

    private static ScheduledExecutorService createPingScheduler() {
        ThreadFactory threadFactory = newDaemonThreadFactory("ping-timer-" + PING_IN_SECONDS + "s");
        return newScheduledThreadPool(1, threadFactory);
    }

    private static ScheduledExecutorService createTimeoutCheckScheduler() {
        ThreadFactory threadFactory = newDaemonThreadFactory("timeout-check-timer");
        return newScheduledThreadPool(1, threadFactory);
    }

    /**
     * One thread per timed-out fork, so a slow thread dump of one fork doesn't delay killing the others.
     */
    private static ExecutorService createTimeoutHandlerExecutor() {
        ThreadFactory threadFactory = newDaemonThreadFactory("fork-timeout-handler");
        return newCachedThreadPool(threadFactory);
    }

    private ScheduledFuture<?> triggerPingTimerForShutdown(final TestLessInputStreamBuilder builder) {
        return pingThreadScheduler.scheduleWithFixedDelay(
                new Runnable() {
                    @Override
                    public void run() {
                        builder.getImmediateCommands().noop();
                    }
                },
                0,
                PING_IN_SECONDS,
                SECONDS);
    }

    private ScheduledFuture<?> triggerPingTimerForShutdown(final Iterable<TestProvidingInputStream> streams) {
        return pingThreadScheduler.scheduleWithFixedDelay(
                new Runnable() {
                    @Override
                    public void run() {
                        for (TestProvidingInputStream stream : streams) {
                            stream.noop();
                        }
                    }
                },
                0,
                PING_IN_SECONDS,
                SECONDS);
    }

    private ScheduledFuture<?> triggerTimeoutCheck() {
        return timeoutCheckScheduler.scheduleWithFixedDelay(
                new Runnable() {
                    @Override
                    public void run() {
                        long systemTime = currentTimeMillis();
                        for (ForkClient forkClient : currentForkClients) {
                            forkClient.tryToTimeout(systemTime, forkedProcessTimeoutInSeconds, timeoutHandlerExecutor);
                        }
                    }
                },
                0,
                TIMEOUT_CHECK_PERIOD_MILLIS,
                MILLISECONDS);
    }

    private final class ForkedNodeArg implements ForkNodeArguments {
        private final int forkChannelId;
        private final File dumpLogDir;
        private final String sessionId;
        private final boolean debug;

        ForkedNodeArg(boolean debug, int forkChannelId, File dumpLogDir, String sessionId) {
            this.debug = debug;
            this.forkChannelId = forkChannelId;
            this.dumpLogDir = dumpLogDir;
            this.sessionId = sessionId;
        }

        @Nonnull
        @Override
        public String getSessionId() {
            return sessionId;
        }

        @Override
        public int getForkChannelId() {
            return forkChannelId;
        }

        @Override
        @Nonnull
        public File dumpStreamText(@Nonnull String text) {
            return InPluginProcessDumpSingleton.getSingleton().dumpStreamText(text, dumpLogDir, forkChannelId);
        }

        @Nonnull
        @Override
        public File dumpStreamException(@Nonnull Throwable t) {
            return InPluginProcessDumpSingleton.getSingleton()
                    .dumpStreamException(t, t.getLocalizedMessage(), dumpLogDir, forkChannelId);
        }

        @Override
        public void logWarningAtEnd(@Nonnull String text) {
            logsAtEnd.add(text);
        }

        @Nonnull
        @Override
        public ConsoleLogger getConsoleLogger() {
            return log;
        }

        @Nonnull
        @Override
        public Object getConsoleLock() {
            return log;
        }

        @Override
        public File getEventStreamBinaryFile() {
            return debug
                    ? InPluginProcessDumpSingleton.getSingleton().getEventStreamBinaryFile(dumpLogDir, forkChannelId)
                    : null;
        }

        @Override
        public File getCommandStreamBinaryFile() {
            return null;
        }
    }
}
