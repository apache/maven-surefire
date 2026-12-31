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
package org.apache.maven.surefire.api.runorder;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Scanner;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.maven.plugin.surefire.log.api.ConsoleLogger;
import org.apache.maven.plugin.surefire.log.api.NullConsoleLogger;
import org.apache.maven.surefire.api.report.ReportEntry;
import org.apache.maven.surefire.api.util.internal.ClassMethod;

import static java.lang.Integer.parseInt;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static org.apache.maven.surefire.api.util.internal.StringUtils.NL;

/**
 * @author Kristian Rosenvold
 */
public final class RunEntryStatisticsMap {
    /**
     * Malformed lines get a warning each up to this many, the rest are only counted.
     */
    private static final int MAX_MALFORMED_LINE_WARNINGS = 10;

    private final Map<ClassMethod, RunEntryStatistics> runEntryStatistics;

    private RunEntryStatisticsMap(Map<ClassMethod, RunEntryStatistics> runEntryStatistics) {
        this.runEntryStatistics = new ConcurrentHashMap<>(runEntryStatistics);
    }

    public RunEntryStatisticsMap() {
        runEntryStatistics = new ConcurrentHashMap<>();
    }

    /**
     * Same as {@link #fromFile(File, ConsoleLogger)}, but nothing is reported.
     *
     * @param file the run order statistics file
     * @return the statistics read from the file, empty if the file is missing or cannot be read
     */
    public static RunEntryStatisticsMap fromFile(File file) {
        return fromFile(file, new NullConsoleLogger());
    }

    /**
     * Reads the run order statistics file. Malformed lines are skipped: the first ten get a warning each, the
     * rest are counted in one more warning. A missing file gives
     * empty statistics. An I/O error while opening or reading the file does not throw: it logs a warning and
     * gives empty statistics.
     *
     * @param file the run order statistics file
     * @param logger receives the warnings
     * @return the statistics read from the file, empty if the file is missing or cannot be read
     */
    public static RunEntryStatisticsMap fromFile(File file, ConsoleLogger logger) {
        String source = "the run order statistics file " + file;
        // open the file straight away, checking whether it exists first races with whoever replaces it
        try (InputStream is = Files.newInputStream(file.toPath())) {
            return fromStream(is, source, logger);
        } catch (NoSuchFileException e) {
            return new RunEntryStatisticsMap();
        } catch (IOException e) {
            // the file only helps runOrder=balanced/failedfirst, not worth failing the build
            logger.warning("Could not read " + source + ": " + e.getMessage());
            return new RunEntryStatisticsMap();
        }
    }

    /**
     * Reads run order statistics from a stream. Malformed lines are skipped and an I/O error while reading
     * gives empty statistics instead of throwing. Nothing is reported.
     *
     * @param fileReader the statistics, in the format written by {@link #serialize(File)}
     * @return the statistics read from the stream, empty if it cannot be read
     */
    public static RunEntryStatisticsMap fromStream(InputStream fileReader) {
        return fromStream(fileReader, "the run order statistics", new NullConsoleLogger());
    }

    private static RunEntryStatisticsMap fromStream(InputStream fileReader, String source, ConsoleLogger logger) {
        Map<ClassMethod, RunEntryStatistics> result = new HashMap<>();
        try (Scanner scanner = new Scanner(fileReader, "UTF-8")) {
            RunEntryStatistics previous = null;
            int malformedLines = 0;
            for (int lineNumber = 1; scanner.hasNextLine(); lineNumber++) {
                String line = scanner.nextLine();
                boolean continuation = line.startsWith(" ");

                if (continuation && previous != null) {
                    previous = new RunEntryStatistics(
                            previous.getRunTime(),
                            previous.getSuccessfulBuilds(),
                            previous.getClassMethod().getClazz(),
                            previous.getClassMethod().getMethod() + NL + line.substring(1));
                } else {
                    if (previous != null) {
                        result.put(previous.getClassMethod(), previous);
                    }

                    // a continuation line with nothing to continue belongs to a line that was skipped
                    previous = continuation ? null : parseEntry(line);
                    if (previous == null && ++malformedLines <= MAX_MALFORMED_LINE_WARNINGS) {
                        logger.warning("Skipping malformed line " + lineNumber + " of " + source);
                    }
                }
            }
            if (malformedLines > MAX_MALFORMED_LINE_WARNINGS) {
                logger.warning("Skipped " + (malformedLines - MAX_MALFORMED_LINE_WARNINGS) + " more malformed lines of "
                        + source);
            }
            // Scanner stops at a read error as if the file ended there
            IOException readError = scanner.ioException();
            if (readError != null) {
                logger.warning("Could not read " + source + ": " + readError.getMessage());
                return new RunEntryStatisticsMap();
            }
            if (previous != null) {
                result.put(previous.getClassMethod(), previous);
            }
        }
        return new RunEntryStatisticsMap(result);
    }

    /**
     * Parses {@code successfulBuilds,runTime,className[,methodName]}.
     *
     * @return the entry, or {@code null} if the line does not have that shape
     */
    private static RunEntryStatistics parseEntry(String line) {
        int afterSuccessfulBuilds = line.indexOf(',');
        int afterRunTime = line.indexOf(',', afterSuccessfulBuilds + 1);
        if (afterRunTime == -1) {
            return null;
        }

        int successfulBuilds;
        int runTime;
        try {
            successfulBuilds = parseInt(line.substring(0, afterSuccessfulBuilds));
            runTime = parseInt(line.substring(afterSuccessfulBuilds + 1, afterRunTime));
        } catch (NumberFormatException e) {
            return null;
        }

        int afterClassName = line.indexOf(',', afterRunTime + 1);
        String className = afterClassName == -1
                ? line.substring(afterRunTime + 1)
                : line.substring(afterRunTime + 1, afterClassName);
        String methodName = afterClassName == -1 ? null : line.substring(afterClassName + 1);

        return new RunEntryStatistics(runTime, successfulBuilds, new ClassMethod(className, methodName));
    }

    public void serialize(File statsFile) throws IOException {
        // write a temp file next to the stats file and move it in place, so a killed build can't leave half a file
        Path target = statsFile.getAbsoluteFile().toPath();
        Path tmp = Files.createTempFile(target.getParent(), statsFile.getName(), ".tmp");
        try {
            write(tmp);
            try {
                Files.move(tmp, target, REPLACE_EXISTING, ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private void write(Path file) throws IOException {
        OutputStream os = Files.newOutputStream(file);
        try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(os, UTF_8), 64 * 1024)) {
            List<RunEntryStatistics> items = new ArrayList<>(runEntryStatistics.values());
            items.sort(new RunCountComparator());
            for (Iterator<RunEntryStatistics> it = items.iterator(); it.hasNext(); ) {
                RunEntryStatistics item = it.next();
                ClassMethod test = item.getClassMethod();
                String line = item.getSuccessfulBuilds() + "," + item.getRunTime() + "," + test.getClazz() + ",";
                writer.write(line);
                boolean wasFirstLine = false;
                String method = test.getMethod();
                if (method != null) {
                    for (Scanner scanner = new Scanner(method); scanner.hasNextLine(); wasFirstLine = true) {
                        String methodLine = scanner.nextLine();
                        if (wasFirstLine) {
                            writer.write(' ');
                        }
                        writer.write(methodLine);
                        if (scanner.hasNextLine()) {
                            writer.newLine();
                        }
                    }
                }

                if (it.hasNext()) {
                    writer.newLine();
                }
            }
        }
    }

    private RunEntryStatistics findOrCreate(ReportEntry reportEntry) {
        ClassMethod classMethod = new ClassMethod(reportEntry.getSourceName(), reportEntry.getName());
        RunEntryStatistics item = runEntryStatistics.get(classMethod);
        return item != null ? item : new RunEntryStatistics(reportEntry.getElapsed(0), 0, classMethod);
    }

    public RunEntryStatistics createNextGeneration(ReportEntry reportEntry) {
        RunEntryStatistics newItem = findOrCreate(reportEntry);
        return newItem.nextGeneration(reportEntry.getElapsed(0));
    }

    public RunEntryStatistics createNextGenerationFailure(ReportEntry reportEntry) {
        RunEntryStatistics newItem = findOrCreate(reportEntry);
        return newItem.nextGenerationFailure(reportEntry.getElapsed(0));
    }

    public void add(RunEntryStatistics item) {
        runEntryStatistics.put(item.getClassMethod(), item);
    }

    /**
     * Copies what another map knows about the tests of these classes. Tests already in this map are left alone.
     */
    public void copyClasses(RunEntryStatisticsMap other, Set<String> classNames) {
        other.runEntryStatistics.values().stream()
                .filter(item -> classNames.contains(item.getClassMethod().getClazz()))
                .forEach(item -> runEntryStatistics.putIfAbsent(item.getClassMethod(), item));
    }

    static final class RunCountComparator implements Comparator<RunEntryStatistics> {
        @Override
        public int compare(RunEntryStatistics o, RunEntryStatistics o1) {
            int runtime = o.getSuccessfulBuilds() - o1.getSuccessfulBuilds();
            return runtime == 0 ? o.getRunTime() - o1.getRunTime() : runtime;
        }
    }

    public List<Class<?>> getPrioritizedTestsClassRunTime(List<Class<?>> testsToRun, int threadCount) {
        List<PrioritizedTest> prioritizedTests = getPrioritizedTests(testsToRun, new TestRuntimeComparator());
        ThreadedExecutionScheduler threadedExecutionScheduler = new ThreadedExecutionScheduler(threadCount);
        for (Object prioritizedTest1 : prioritizedTests) {
            threadedExecutionScheduler.addTest((PrioritizedTest) prioritizedTest1);
        }

        return threadedExecutionScheduler.getResult();
    }

    public List<Class<?>> getPrioritizedTestsByFailureFirst(List<Class<?>> testsToRun) {
        List<PrioritizedTest> prioritizedTests = getPrioritizedTests(testsToRun, new LeastFailureComparator());
        return transformToClasses(prioritizedTests);
    }

    private List<PrioritizedTest> getPrioritizedTests(
            List<Class<?>> testsToRun, Comparator<Priority> priorityComparator) {
        Map<String, Priority> classPriorities = getPriorities(priorityComparator);

        List<PrioritizedTest> tests = new ArrayList<>();
        for (Class<?> clazz : testsToRun) {
            Priority pri = classPriorities.get(clazz.getName());
            if (pri == null) {
                pri = Priority.newTestClassPriority(clazz.getName());
            }
            PrioritizedTest prioritizedTest = new PrioritizedTest(clazz, pri);
            tests.add(prioritizedTest);
        }
        tests.sort(new PrioritizedTestComparator());
        return tests;
    }

    private static List<Class<?>> transformToClasses(List<PrioritizedTest> tests) {
        List<Class<?>> result = new ArrayList<>();
        for (PrioritizedTest test : tests) {
            result.add(test.getClazz());
        }
        return result;
    }

    private Map<String, Priority> getPriorities(Comparator<Priority> priorityComparator) {
        Map<String, Priority> priorities = new HashMap<>();
        for (Entry<ClassMethod, RunEntryStatistics> testNames : runEntryStatistics.entrySet()) {
            String clazzName = testNames.getKey().getClazz();
            Priority priority = priorities.get(clazzName);
            if (priority == null) {
                priority = new Priority(clazzName);
                priorities.put(clazzName, priority);
            }
            priority.addItem(testNames.getValue());
        }

        List<Priority> items = new ArrayList<>(priorities.values());
        items.sort(priorityComparator);
        Map<String, Priority> result = new HashMap<>();
        int i = 0;
        for (Priority pri : items) {
            pri.setPriority(i++);
            result.put(pri.getClassName(), pri);
        }
        return result;
    }

    static final class PrioritizedTestComparator implements Comparator<PrioritizedTest> {
        @Override
        public int compare(PrioritizedTest o, PrioritizedTest o1) {
            return o.getPriority() - o1.getPriority();
        }
    }

    static final class TestRuntimeComparator implements Comparator<Priority> {
        @Override
        public int compare(Priority o, Priority o1) {
            return o1.getTotalRuntime() - o.getTotalRuntime();
        }
    }

    static final class LeastFailureComparator implements Comparator<Priority> {
        @Override
        public int compare(Priority o, Priority o1) {
            return o.getMinSuccessRate() - o1.getMinSuccessRate();
        }
    }
}
