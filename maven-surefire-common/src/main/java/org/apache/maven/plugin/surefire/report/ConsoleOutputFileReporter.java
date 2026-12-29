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
package org.apache.maven.plugin.surefire.report;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.maven.plugin.surefire.booterclient.output.InPluginProcessDumpSingleton;
import org.apache.maven.surefire.api.report.TestOutputReportEntry;
import org.apache.maven.surefire.api.report.TestSetReportEntry;

import static org.apache.maven.plugin.surefire.report.FileReporter.getReportFile;
import static org.apache.maven.plugin.surefire.report.WrappedReportEntry.getReportSourceName;
import static org.apache.maven.surefire.api.util.internal.StringUtils.NL;

/**
 * Surefire output consumer proxy that writes test output to a {@link java.io.File} for each test suite.
 *
 * @author Kristian Rosenvold
 * @author Carlos Sanchez
 */
public class ConsoleOutputFileReporter implements TestcycleConsoleOutputReceiver {
    private static final int STREAM_BUFFER_SIZE = 64 * 1024;

    private static final int MAX_LATE_STREAMS = 64;

    private final File reportsDirectory;
    private final String reportNameSuffix;
    private final boolean usePhrasedFileName;
    private final Integer forkNumber;
    private final String encoding;

    private final Map<String, FilterOutputStream> outputStreams = new ConcurrentHashMap<>();

    // classes that started in this run, a later open of their file adds to it
    private final Set<String> startedClasses = new HashSet<>();

    // finished classes that still have a file open for output of threads they left running, oldest first.
    // All closed when the next class starts or ends.
    private final Set<String> lateClassNames = new LinkedHashSet<>();

    private boolean closed;

    private volatile String reportEntryName;

    public ConsoleOutputFileReporter(
            File reportsDirectory,
            String reportNameSuffix,
            boolean usePhrasedFileName,
            Integer forkNumber,
            String encoding) {
        this.reportsDirectory = reportsDirectory;
        this.reportNameSuffix = reportNameSuffix;
        this.usePhrasedFileName = usePhrasedFileName;
        this.forkNumber = forkNumber;
        this.encoding = encoding;
    }

    @Override
    public synchronized void testSetStarting(TestSetReportEntry reportEntry) {
        if (closed) {
            return;
        }
        String className = getClassName(reportEntry);
        reportEntryName = className;
        closeLateStreams();
        // a class can start again before it completed, don't leak its first file
        closeStream(className);
        // before the open, so if it fails, later output still adds to the file
        startedClasses.add(className);
        try {
            File file = getReportFile(reportsDirectory, className, reportNameSuffix, "-output.txt");
            if (!reportsDirectory.exists()) {
                Files.createDirectories(reportsDirectory.toPath());
            }
            // a rerun starts a new file. Not Files.newOutputStream, on JDK 8 it fails on an interrupted thread
            outputStreams.put(className, new BufferedOutputStream(new FileOutputStream(file), STREAM_BUFFER_SIZE));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public synchronized void testSetCompleted(TestSetReportEntry report) {
        if (closed) {
            return;
        }
        // don't keep one open file per class until the end of the run
        closeStream(getClassName(report));
        closeLateStreams();
    }

    @Override
    public synchronized void close() {
        // Close all output streams in the map
        for (FilterOutputStream stream : outputStreams.values()) {
            try {
                stream.close();
            } catch (IOException e) {
                dumpException(e);
            }
        }
        outputStreams.clear();
        lateClassNames.clear();
        closed = true;
    }

    @Override
    public synchronized void writeTestOutput(TestOutputReportEntry reportEntry) {
        if (closed) {
            // the run is over and nothing would close the file again
            return;
        }
        try {
            // Determine the target class name based on stack trace or reportEntryName
            String targetClassName = extractTestClassFromStack(reportEntry.getStack());
            if (targetClassName == null) {
                targetClassName = reportEntryName;
            }
            // If still null, use "null" as the file name (for output before any test starts)
            if (targetClassName == null) {
                targetClassName = "null";
            }

            if (startedClasses.contains(targetClassName) && !outputStreams.containsKey(targetClassName)) {
                // late output of a finished class, keep only a few such files open
                if (lateClassNames.add(targetClassName) && lateClassNames.size() > MAX_LATE_STREAMS) {
                    Iterator<String> oldest = lateClassNames.iterator();
                    closeStream(oldest.next());
                    oldest.remove();
                }
            }

            // Get or create output stream for this test class
            FilterOutputStream os = outputStreams.computeIfAbsent(targetClassName, className -> {
                try {
                    if (!reportsDirectory.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        reportsDirectory.mkdirs();
                    }
                    File file = getReportFile(reportsDirectory, className, reportNameSuffix, "-output.txt");
                    // late output for a class that is done goes after what its file already has
                    return new BufferedOutputStream(
                            new FileOutputStream(file, startedClasses.contains(className)), STREAM_BUFFER_SIZE);
                } catch (IOException e) {
                    // better lose this line than fail the test that printed it
                    dumpException(e);
                    return null;
                }
            });
            if (os == null) {
                return;
            }

            String output = reportEntry.getLog();
            if (output == null) {
                output = "null";
            }
            Charset charset = Charset.forName(encoding);
            os.write(output.getBytes(charset));
            if (reportEntry.isNewLine()) {
                os.write(NL.getBytes(charset));
            }
        } catch (IOException e) {
            dumpException(e);
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Extracts the test class name from the stack trace.
     * Stack format: className#method;className#method;...
     * Returns the first class name that looks like a test class.
     */
    private String extractTestClassFromStack(String stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        // The stack contains entries like "className#method;className#method;..."
        // We look for the test class which typically is the first entry or an entry with "Test" in the name
        String[] entries = stack.split(";");
        for (String entry : entries) {
            int hashIndex = entry.indexOf('#');
            if (hashIndex > 0) {
                String className = entry.substring(0, hashIndex);
                // a finished class has no open stream anymore, but output of threads it left running is still its own
                if (startedClasses.contains(className)) {
                    return className;
                }
            }
        }
        return null;
    }

    private String getClassName(TestSetReportEntry reportEntry) {
        return usePhrasedFileName ? getReportSourceName(reportEntry) : reportEntry.getSourceName();
    }

    private void closeLateStreams() {
        for (String className : lateClassNames) {
            closeStream(className);
        }
        lateClassNames.clear();
    }

    private void closeStream(String className) {
        FilterOutputStream stream = className == null ? null : outputStreams.remove(className);
        if (stream != null) {
            try {
                stream.close();
            } catch (IOException e) {
                dumpException(e);
            }
        }
    }

    private void dumpException(IOException e) {
        if (forkNumber == null) {
            InPluginProcessDumpSingleton.getSingleton().dumpException(e, e.getLocalizedMessage(), reportsDirectory);
        } else {
            InPluginProcessDumpSingleton.getSingleton()
                    .dumpException(e, e.getLocalizedMessage(), reportsDirectory, forkNumber);
        }
    }
}
