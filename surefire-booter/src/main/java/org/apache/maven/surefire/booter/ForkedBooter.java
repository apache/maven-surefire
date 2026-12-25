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
package org.apache.maven.surefire.booter;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.security.AccessControlException;
import java.security.AccessController;
import java.security.PrivilegedAction;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.maven.plugin.surefire.log.api.ConsoleLogger;
import org.apache.maven.surefire.api.booter.BaseProviderFactory;
import org.apache.maven.surefire.api.booter.Command;
import org.apache.maven.surefire.api.booter.DumpErrorSingleton;
import org.apache.maven.surefire.api.booter.ForkingReporterFactory;
import org.apache.maven.surefire.api.booter.MasterProcessChannelDecoder;
import org.apache.maven.surefire.api.booter.MasterProcessChannelEncoder;
import org.apache.maven.surefire.api.booter.ProviderParameterNames;
import org.apache.maven.surefire.api.booter.Shutdown;
import org.apache.maven.surefire.api.fork.ForkNodeArguments;
import org.apache.maven.surefire.api.provider.CommandListener;
import org.apache.maven.surefire.api.provider.ProviderParameters;
import org.apache.maven.surefire.api.provider.SurefireProvider;
import org.apache.maven.surefire.api.report.SafeThrowable;
import org.apache.maven.surefire.api.report.StackTraceProvider;
import org.apache.maven.surefire.api.testset.TestSetFailedException;
import org.apache.maven.surefire.api.util.internal.ShutdownHookUtils;
import org.apache.maven.surefire.booter.spi.LegacyMasterProcessChannelProcessorFactory;
import org.apache.maven.surefire.booter.spi.SurefireMasterProcessChannelProcessorFactory;
import org.apache.maven.surefire.spi.MasterProcessChannelProcessorFactory;

import static java.lang.Thread.currentThread;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.ServiceLoader.load;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.apache.maven.surefire.api.cli.CommandLineOption.LOGGING_LEVEL_DEBUG;
import static org.apache.maven.surefire.api.report.StackTraceProvider.DEFAULT_MAX_FRAMES;
import static org.apache.maven.surefire.api.util.ReflectionUtils.instantiateOneArg;
import static org.apache.maven.surefire.api.util.internal.DaemonThreadFactory.newDaemonThreadFactory;
import static org.apache.maven.surefire.api.util.internal.StringUtils.NL;
import static org.apache.maven.surefire.booter.ProcessCheckerType.ALL;
import static org.apache.maven.surefire.booter.ProcessCheckerType.NATIVE;
import static org.apache.maven.surefire.booter.ProcessCheckerType.PING;
import static org.apache.maven.surefire.booter.SystemPropertyManager.setSystemProperties;

/**
 * The part of the booter that is unique to a forked vm.
 * <br>
 * Deals with deserialization of the booter wire-level protocol
 * <br>
 *
 * @author Jason van Zyl
 * @author Emmanuel Venisse
 * @author Kristian Rosenvold
 */
public final class ForkedBooter {
    private static final long DEFAULT_SYSTEM_EXIT_TIMEOUT_IN_SECONDS = 30L;
    private static final long PING_TIMEOUT_IN_SECONDS = 30L;
    private static final String LAST_DITCH_SHUTDOWN_THREAD = "surefire-forkedjvm-last-ditch-daemon-shutdown-thread-";
    private static final String PING_THREAD = "surefire-forkedjvm-ping-";
    private static final String PROCESS_CHECKER_THREAD = "surefire-process-checker";
    private static final String PROCESS_PIPES_ERROR =
            "The channel (std/out or TCP/IP) failed to send a stream from this subprocess.";

    private final Semaphore exitBarrier = new Semaphore(0);

    private volatile MasterProcessChannelEncoder eventChannel;
    private volatile ConsoleLogger logger;
    private volatile MasterProcessChannelProcessorFactory channelProcessorFactory;
    private volatile CommandReader commandReader;
    private volatile long systemExitTimeoutInSeconds = DEFAULT_SYSTEM_EXIT_TIMEOUT_IN_SECONDS;
    // true once System.exit has been called
    private volatile boolean systemExitCalled;
    private volatile PingScheduler pingScheduler;

    private ScheduledThreadPoolExecutor jvmTerminator;
    private ProviderConfiguration providerConfiguration;
    private ForkingReporterFactory forkingReporterFactory;
    private StartupConfiguration startupConfiguration;
    private Object testSet;
    private String discoverTestsOutputFile;

    private void setupBooter(
            String tmpDir, String dumpFileName, String surefirePropsFileName, String effectiveSystemPropertiesFileName)
            throws IOException {
        // The user's system properties must be applied before anything else in this JVM touches a subsystem which
        // reads them only once, at initialization time. The JDK networking layer is such a subsystem: loading the
        // native "net" library snapshots java.net.preferIPv4Stack (and java.net.preferIPv6Addresses), so a fork which
        // has already initialized it silently ignores these properties. Keep this the very first statement here, and
        // keep everything it transitively calls free of java.nio, which loads that library. See GitHub issue #3456.
        setSystemProperties(new File(tmpDir, effectiveSystemPropertiesFileName));

        BooterDeserializer booterDeserializer =
                new BooterDeserializer(createSurefirePropertiesIfFileExists(tmpDir, surefirePropsFileName));

        providerConfiguration = booterDeserializer.deserialize();
        discoverTestsOutputFile = booterDeserializer.getDiscoverTestsOutputFile();

        // Configure StackTraceProvider with additional filter prefixes and max frames
        String stackTraceFilterPrefixes =
                providerConfiguration.getProviderProperties().get(ProviderParameterNames.STACK_TRACE_FILTER_PREFIXES);
        String stackTraceMaxFramesStr =
                providerConfiguration.getProviderProperties().get(ProviderParameterNames.STACK_TRACE_MAX_FRAMES);
        int stackTraceMaxFrames =
                stackTraceMaxFramesStr != null ? Integer.parseInt(stackTraceMaxFramesStr) : DEFAULT_MAX_FRAMES;
        StackTraceProvider.configure(stackTraceFilterPrefixes, stackTraceMaxFrames);

        DumpErrorSingleton.getSingleton()
                .init(providerConfiguration.getReporterConfiguration().getReportsDirectory(), dumpFileName);

        int forkNumber = booterDeserializer.getForkNumber();

        if (isDebugging()) {
            DumpErrorSingleton.getSingleton()
                    .dumpText("Found Maven process ID " + booterDeserializer.getPluginPid() + " for the fork "
                            + forkNumber + ".");
        }

        startupConfiguration = booterDeserializer.getStartupConfiguration();

        String channelConfig = booterDeserializer.getConnectionString();
        channelProcessorFactory = lookupDecoderFactory(channelConfig);
        channelProcessorFactory.connect(channelConfig);
        boolean isDebugging = isDebugging();
        boolean debug = isDebugging || providerConfiguration.getMainCliOptions().contains(LOGGING_LEVEL_DEBUG);
        ForkNodeArguments args = new ForkedNodeArg(forkNumber, debug);
        eventChannel = channelProcessorFactory.createEncoder(args);
        MasterProcessChannelDecoder decoder = channelProcessorFactory.createDecoder(args);

        flushEventChannelOnExit();

        forkingReporterFactory = createForkingReporterFactory();
        logger = forkingReporterFactory.createTestReportListener();
        commandReader = new CommandReader(decoder, providerConfiguration.getShutdown(), logger);

        pingScheduler = isDebugging ? null : listenToShutdownCommands(booterDeserializer.getPluginPid());

        systemExitTimeoutInSeconds = providerConfiguration.systemExitTimeout(DEFAULT_SYSTEM_EXIT_TIMEOUT_IN_SECONDS);

        AbstractPathConfiguration classpathConfiguration = startupConfiguration.getClasspathConfiguration();

        if (classpathConfiguration.isClassPathConfig()) {
            if (startupConfiguration.isManifestOnlyJarRequestedAndUsable()) {
                classpathConfiguration
                        .toRealPath(ClasspathConfiguration.class)
                        .trickClassPathWhenManifestOnlyClasspath();
            }
            startupConfiguration.writeSurefireTestClasspathProperty();
        }

        ClassLoader classLoader = currentThread().getContextClassLoader();
        classLoader.setDefaultAssertionStatus(classpathConfiguration.isEnableAssertions());
        if (discoverTestsOutputFile == null) {
            boolean readTestsFromCommandReader = providerConfiguration.isReadTestsFromInStream();
            testSet = createTestSet(providerConfiguration.getTestForFork(), readTestsFromCommandReader, classLoader);
        }
    }

    private void execute() {
        try {
            runSuitesInProcess();
        } catch (Throwable t) {
            Throwable e =
                    t instanceof InvocationTargetException ? ((InvocationTargetException) t).getTargetException() : t;
            logFailure(logger, e);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            Thread.interrupted();

            if (eventChannel.checkError()) {
                DumpErrorSingleton.getSingleton().dumpText(PROCESS_PIPES_ERROR);
                logger.error(PROCESS_PIPES_ERROR);
            }

            // process pipes are closed far here
            acknowledgedExit();
        }
    }

    /**
     * Tells Maven why the fork failed. This must always send something: if nothing arrives, the build passes with no
     * tests run.
     */
    static void logFailure(ConsoleLogger logger, Throwable failure) {
        String message = failure.getClass().getName();
        try {
            message = messageWithCauses(failure);
            DumpErrorSingleton.getSingleton().dumpException(failure);
            logger.error(message, failure);
        } catch (Throwable t) {
            // the exception can't be printed, for example because its own getMessage() throws
            logger.error(message, new IllegalStateException(message));
        }
    }

    /**
     * The message of the failure followed by its causes, as the console shows no stack trace by default.
     */
    private static String messageWithCauses(Throwable failure) {
        String localizedMessage = new SafeThrowable(failure).getLocalizedMessage();
        StringBuilder message = new StringBuilder(localizedMessage == null ? describe(failure) : localizedMessage);
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        seen.add(failure);
        for (Throwable cause = failure.getCause(); cause != null && seen.add(cause); cause = cause.getCause()) {
            String description = describe(cause);
            // a wrapper often repeats its cause already
            if (message.indexOf(description) < 0) {
                message.append(": ").append(description);
            }
        }
        return message.toString();
    }

    private static String describe(Throwable t) {
        try {
            return String.valueOf(t);
        } catch (Throwable broken) {
            return t.getClass().getName();
        }
    }

    private Object createTestSet(TypeEncodedValue forkedTestSet, boolean readTestsFromCommandReader, ClassLoader cl) {
        if (forkedTestSet != null) {
            return forkedTestSet.getDecodedValue(cl);
        } else if (readTestsFromCommandReader) {
            return new LazyTestsToRun(eventChannel, commandReader);
        }
        return null;
    }

    private void cancelPingScheduler() {
        if (pingScheduler != null) {
            try {
                AccessController.doPrivileged((PrivilegedAction<Object>) () -> {
                    pingScheduler.shutdown();
                    return null;
                });
            } catch (AccessControlException e) {
                // ignore
            }
        }
    }

    private void closeForkChannel() {
        if (channelProcessorFactory != null) {
            try {
                channelProcessorFactory.close();
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
    }

    private PingScheduler listenToShutdownCommands(String ppid) {
        ProcessChecker ppidChecker = ProcessChecker.of(ppid);
        commandReader.addShutdownListener(createExitHandler(ppidChecker));
        AtomicBoolean pingDone = new AtomicBoolean(true);
        commandReader.addNoopListener(createPingHandler(pingDone));
        PingScheduler pingMechanisms = new PingScheduler(
                createScheduler(PING_THREAD + PING_TIMEOUT_IN_SECONDS + "s"),
                createScheduler(PROCESS_CHECKER_THREAD),
                ppidChecker);

        ProcessCheckerType checkerType = startupConfiguration.getProcessChecker();

        if ((checkerType == ALL || checkerType == NATIVE) && pingMechanisms.processChecker != null) {
            logger.debug("pingMechanisms.processChecker:" + pingMechanisms.processChecker);
            if (pingMechanisms.processChecker.canUse()) {
                Runnable checkerJob = processCheckerJob(pingMechanisms);
                pingMechanisms.processCheckerScheduler.scheduleWithFixedDelay(checkerJob, 0L, 1L, SECONDS);
            } else if (!pingMechanisms.processChecker.isStopped()) {
                logger.warning(
                        "Cannot use process checker with configuration " + checkerType + ". Platform not supported.");
            }
        }

        if (checkerType == ALL || checkerType == PING) {
            Runnable pingJob = createPingJob(pingDone, pingMechanisms.processChecker);
            pingMechanisms.pingScheduler.scheduleWithFixedDelay(pingJob, 0L, PING_TIMEOUT_IN_SECONDS, SECONDS);
        }

        return pingMechanisms;
    }

    private Runnable processCheckerJob(final PingScheduler pingMechanism) {
        return new Runnable() {
            @Override
            public void run() {
                try {
                    if (pingMechanism.processChecker.canUse()
                            && !pingMechanism.processChecker.isProcessAlive()
                            && !pingMechanism.pingScheduler.isShutdown()) {
                        logger.error("Surefire is going to kill self fork JVM. Maven process died.");
                        DumpErrorSingleton.getSingleton()
                                .dumpText("Killing self fork JVM. Maven process died."
                                        + NL
                                        + "Thread dump before killing the process (" + getProcessName() + "):"
                                        + NL
                                        + generateThreadDump());

                        kill();
                    }
                } catch (RuntimeException e) {
                    DumpErrorSingleton.getSingleton()
                            .dumpException(e, "System.exit() or native command error interrupted process checker.");
                }
            }
        };
    }

    private CommandListener createPingHandler(final AtomicBoolean pingDone) {
        return command -> pingDone.set(true);
    }

    private CommandListener createExitHandler(final ProcessChecker ppidChecker) {
        return new CommandListener() {
            @Override
            public void update(Command command) {
                Shutdown shutdown = command.toShutdownData();
                if (shutdown.isKill()) {
                    if (ppidChecker != null) {
                        ppidChecker.stop();
                    }

                    logger.error("Surefire is going to kill self fork JVM. " + "Received SHUTDOWN {" + shutdown
                            + "} command from Maven shutdown hook.");
                    DumpErrorSingleton.getSingleton()
                            .dumpText("Killing self fork JVM. Received SHUTDOWN command from Maven shutdown hook."
                                    + NL
                                    + "Thread dump before killing the process (" + getProcessName() + "):"
                                    + NL
                                    + generateThreadDump());

                    kill();
                } else if (shutdown.isExit()) {
                    if (ppidChecker != null) {
                        ppidChecker.stop();
                    }
                    cancelPingScheduler();
                    logger.error("Surefire is going to exit self fork JVM. " + "Received SHUTDOWN {" + shutdown
                            + "} command from Maven shutdown hook.");
                    DumpErrorSingleton.getSingleton()
                            .dumpText("Exiting self fork JVM. Received SHUTDOWN command from Maven shutdown hook."
                                    + NL
                                    + "Thread dump before exiting the process (" + getProcessName() + "):"
                                    + NL
                                    + generateThreadDump());
                    exitBarrier.release();
                    exit1();
                } else {
                    // else refers to shutdown=testset, but not used now, keeping reader open
                    DumpErrorSingleton.getSingleton()
                            .dumpText(
                                    "Thread dump for process (" + getProcessName() + "):" + NL + generateThreadDump());
                }
            }
        };
    }

    private Runnable createPingJob(final AtomicBoolean pingDone, final ProcessChecker pluginProcessChecker) {
        return new Runnable() {
            @Override
            public void run() {
                if (!canUseNewPingMechanism(pluginProcessChecker)) {
                    boolean hasPing = pingDone.getAndSet(false);
                    if (!hasPing) {
                        logger.error("Killing self fork JVM. PING timeout elapsed.");
                        DumpErrorSingleton.getSingleton()
                                .dumpText("Killing self fork JVM. PING timeout elapsed."
                                        + NL
                                        + "Thread dump before killing the process (" + getProcessName() + "):"
                                        + NL
                                        + generateThreadDump());

                        kill();
                    }
                }
            }
        };
    }

    private void kill() {
        kill(1);
    }

    private void kill(int returnCode) {
        try {
            commandReader.stop();
            closeForkChannel();
        } finally {
            // always halt, even if the cleanup above fails
            Runtime.getRuntime().halt(returnCode);
        }
    }

    private void exit1() {
        launchLastDitchDaemonShutdownThread(1);
        systemExitCalled = true;
        System.exit(1);
    }

    private void acknowledgedExit() {
        commandReader.addByeAckListener(command -> exitBarrier.release());
        eventChannel.bye();
        launchLastDitchDaemonShutdownThread(0);
        boolean byeAckReceived = acquireOnePermit(exitBarrier);
        if (!byeAckReceived && !eventChannel.checkError()) {
            eventChannel.sendExitError(null, false);
        }
        cancelPingScheduler();
        commandReader.stop();
        closeForkChannel();
        systemExitCalled = true;
        System.exit(0);
    }

    private void runSuitesInProcess() throws TestSetFailedException, InvocationTargetException {
        if (discoverTestsOutputFile != null) {
            discoverTestsInProcess();
        } else {
            createProviderInCurrentClassloader().invoke(testSet);
        }
    }

    /**
     * Lists the test classes to run using the provider (which runs here, in the fork's JVM matching the toolchain),
     * writes their names to {@link #discoverTestsOutputFile} (one per line, UTF-8) and returns without running any
     * test. See <a href="https://github.com/apache/maven-surefire/issues/2151">Issue 2151</a>.
     */
    private void discoverTestsInProcess() throws TestSetFailedException {
        SurefireProvider provider = createProviderInCurrentClassloader();
        List<String> testClassNames = new ArrayList<>();
        for (Class<?> testClass : provider.getSuites()) {
            testClassNames.add(testClass.getName());
        }
        try {
            Files.write(new File(discoverTestsOutputFile).toPath(), testClassNames, UTF_8);
        } catch (IOException e) {
            throw new TestSetFailedException("Cannot write discovered tests to " + discoverTestsOutputFile, e);
        }
    }

    private ForkingReporterFactory createForkingReporterFactory() {
        final boolean trimStackTrace =
                providerConfiguration.getReporterConfiguration().isTrimStackTrace();
        return new ForkingReporterFactory(trimStackTrace, eventChannel);
    }

    private synchronized ScheduledThreadPoolExecutor getJvmTerminator() {
        if (jvmTerminator == null) {
            ThreadFactory threadFactory =
                    newDaemonThreadFactory(LAST_DITCH_SHUTDOWN_THREAD + systemExitTimeoutInSeconds + "s");
            jvmTerminator = new ScheduledThreadPoolExecutor(1, threadFactory);
            jvmTerminator.setMaximumPoolSize(1);
        }
        return jvmTerminator;
    }

    @SuppressWarnings("checkstyle:emptyblock")
    private void launchLastDitchDaemonShutdownThread(final int returnCode) {
        getJvmTerminator()
                .schedule(
                        new Runnable() {
                            @Override
                            public void run() {
                                // the executor hides exceptions, so kill the JVM even if logging fails
                                try {
                                    String reason = systemExitCalled
                                            ? "The exit has elapsed " + systemExitTimeoutInSeconds
                                                    + " seconds after System.exit(" + returnCode + ")."
                                            : "Maven did not acknowledge the end of the fork (BYE_ACK) within "
                                                    + systemExitTimeoutInSeconds + " seconds.";
                                    if (logger != null) {
                                        logger.error("Surefire is going to kill self fork JVM. " + reason);
                                    }

                                    DumpErrorSingleton.getSingleton()
                                            .dumpText("Thread dump for process (" + getProcessName() + "). " + reason
                                                    + NL
                                                    + generateThreadDump());
                                } finally {
                                    kill(returnCode);
                                }
                            }
                        },
                        systemExitTimeoutInSeconds,
                        SECONDS);
    }

    private SurefireProvider createProviderInCurrentClassloader() {
        BaseProviderFactory bpf = new BaseProviderFactory(true);
        bpf.setReporterFactory(forkingReporterFactory);
        bpf.setCommandReader(commandReader);
        bpf.setTestRequest(providerConfiguration.getTestSuiteDefinition());
        bpf.setReporterConfiguration(providerConfiguration.getReporterConfiguration());
        ClassLoader classLoader = currentThread().getContextClassLoader();
        bpf.setClassLoaders(classLoader);
        bpf.setTestArtifactInfo(providerConfiguration.getTestArtifact());
        bpf.setProviderProperties(providerConfiguration.getProviderProperties());
        bpf.setRunOrderParameters(providerConfiguration.getRunOrderParameters());
        bpf.setDirectoryScannerParameters(providerConfiguration.getDirScannerParams());
        bpf.setMainCliOptions(providerConfiguration.getMainCliOptions());
        bpf.setSkipAfterFailureCount(providerConfiguration.getSkipAfterFailureCount());
        bpf.setSystemExitTimeout(providerConfiguration.getSystemExitTimeout());
        String providerClass = startupConfiguration.getActualClassName();
        return instantiateOneArg(classLoader, providerClass, ProviderParameters.class, bpf);
    }

    /**
     * Necessary for the Surefire817SystemExitIT.
     */
    private void flushEventChannelOnExit() {
        Runnable target = () -> eventChannel.onJvmExit();
        Thread t = new Thread(target);
        t.setDaemon(true);
        ShutdownHookUtils.addShutDownHook(t);
    }

    private static MasterProcessChannelProcessorFactory lookupDecoderFactory(String channelConfig) {
        MasterProcessChannelProcessorFactory defaultFactory = null;
        MasterProcessChannelProcessorFactory customFactory = null;
        for (MasterProcessChannelProcessorFactory factory : load(MasterProcessChannelProcessorFactory.class)) {
            Class<?> cls = factory.getClass();

            boolean isSurefireFactory = cls == LegacyMasterProcessChannelProcessorFactory.class
                    || cls == SurefireMasterProcessChannelProcessorFactory.class;

            if (isSurefireFactory) {
                if (factory.canUse(channelConfig)) {
                    defaultFactory = factory;
                }
            } else {
                customFactory = factory;
            }
        }
        return customFactory != null ? customFactory : defaultFactory;
    }

    /**
     * This method is invoked when Surefire is forked - this method parses and organizes the arguments passed to it and
     * then calls the Surefire class' run method. <br> The system exit code will be 1 if an exception is thrown.
     *
     * @param args commandline arguments
     */
    public static void main(String[] args) {
        ForkedBooter booter = new ForkedBooter();
        run(booter, args);
    }

    /**
     * Created for testing purposes.
     *
     * @param booter booter in JVM
     * @param args arguments passed to JVM
     */
    private static void run(ForkedBooter booter, String[] args) {
        try {
            booter.setupBooter(args[0], args[1], args[2], args.length > 3 ? args[3] : null);
            booter.execute();
        } catch (Throwable t) {
            DumpErrorSingleton.getSingleton().dumpException(t);
            if (booter.logger != null) {
                booter.logger.error(t.getLocalizedMessage(), t);
            }
            booter.cancelPingScheduler();
            booter.exit1();
        }
    }

    private static boolean canUseNewPingMechanism(ProcessChecker pluginProcessChecker) {
        return pluginProcessChecker != null && pluginProcessChecker.canUse();
    }

    private static boolean acquireOnePermit(Semaphore barrier) {
        try {
            return barrier.tryAcquire(Integer.MAX_VALUE, SECONDS);
        } catch (InterruptedException e) {
            // cancel schedulers, stop the command reader and exit 0
            return false;
        }
    }

    private static ScheduledExecutorService createScheduler(String threadName) {
        ThreadFactory threadFactory = newDaemonThreadFactory(threadName);
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, threadFactory);
        executor.setMaximumPoolSize(executor.getCorePoolSize());
        return executor;
    }

    /**
     * Deliberately uses {@link FileInputStream} instead of {@link java.nio.file.Files#newInputStream}: the latter
     * initializes {@code sun.nio.ch.IOUtil}, which loads the native "net" library and therefore freezes
     * {@code java.net.preferIPv4Stack} before the user's {@code systemPropertyVariables} could ever be applied.
     * See GitHub issue #3456.
     */
    private static InputStream createSurefirePropertiesIfFileExists(String tmpDir, String propFileName)
            throws IOException {
        File surefirePropertiesFile = new File(tmpDir, propFileName);
        return surefirePropertiesFile.exists() ? new FileInputStream(surefirePropertiesFile) : null;
    }

    private static boolean isDebugging() {
        for (String argument : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            if ("-Xdebug".equals(argument) || argument.startsWith("-agentlib:jdwp")) {
                return true;
            }
        }
        return false;
    }

    private static class PingScheduler {
        private final ScheduledExecutorService pingScheduler;
        private final ScheduledExecutorService processCheckerScheduler;
        private final ProcessChecker processChecker;

        PingScheduler(
                ScheduledExecutorService pingScheduler,
                ScheduledExecutorService processCheckerScheduler,
                ProcessChecker processChecker) {
            this.pingScheduler = pingScheduler;
            this.processCheckerScheduler = processCheckerScheduler;
            this.processChecker = processChecker;
        }

        void shutdown() {
            pingScheduler.shutdown();
            processCheckerScheduler.shutdown();
            if (processChecker != null) {
                processChecker.destroyActiveCommands();
            }
        }
    }

    private static String generateThreadDump() {
        ThreadMXBean threadMXBean = ManagementFactory.getThreadMXBean();
        return generateThreadDump(threadMXBean.getThreadInfo(threadMXBean.getAllThreadIds(), 100));
    }

    private static String generateThreadDump(ThreadInfo[] threadInfos) {
        StringBuilder dump = new StringBuilder();
        for (ThreadInfo threadInfo : threadInfos) {
            // null means the thread ended in the meantime
            if (threadInfo == null) {
                continue;
            }
            dump.append('"');
            dump.append(threadInfo.getThreadName());
            dump.append("\" ");
            Thread.State state = threadInfo.getThreadState();
            dump.append("\n   java.lang.Thread.State: ");
            dump.append(state);
            StackTraceElement[] stackTraceElements = threadInfo.getStackTrace();
            for (StackTraceElement stackTraceElement : stackTraceElements) {
                dump.append("\n        at ");
                dump.append(stackTraceElement);
            }
            dump.append("\n\n");
        }
        return dump.toString();
    }

    private static String getProcessName() {
        return ManagementFactory.getRuntimeMXBean().getName();
    }
}
