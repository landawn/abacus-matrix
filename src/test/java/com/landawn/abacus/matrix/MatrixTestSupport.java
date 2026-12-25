package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import com.landawn.abacus.TestBase;
import com.landawn.abacus.util.stream.BaseStream;
import com.landawn.abacus.util.stream.IteratorEx;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

/** Starts each test with the public default policy and restores the caller's thread-local state. */
abstract class MatrixTestSupport extends TestBase {

    private ParallelMode previousParallelMode;

    /**
     * Iterator tests must exercise retries, partial reads and exhaustion on the original cursor.
     * The stream library deprecates iterator() to warn about ownership. Callers use try-with-resources
     * because pulling from the cursor does not close the stream.
     */
    @SuppressWarnings("deprecation")
    static <T> ObjIteratorEx<T> matrixIterator(final Stream<T> stream) {
        return (ObjIteratorEx<T>) stream.iterator();
    }

    /** Same ownership rules for primitive streams and tests over all matrix types. */
    @SuppressWarnings("deprecation")
    static IteratorEx<?> matrixIterator(final BaseStream<?, ?, ?, ?, ?, ?, ?, ?> stream) {
        return (IteratorEx<?>) stream.iterator();
    }

    @BeforeEach
    final void preserveParallelMode() {
        previousParallelMode = Matrices.getParallelMode();
        Matrices.setParallelMode(ParallelMode.FORCE_OFF);
    }

    @AfterEach
    final void restoreParallelMode() {
        Matrices.setParallelMode(previousParallelMode);
    }

    /**
     * Whether a parallel path really runs on worker threads: parallel streams are available and there is more than one
     * processor. Otherwise the parallel paths run their blocks on the calling thread.
     */
    static boolean parallelWorkersAvailable() {
        return Matrices.IS_PARALLEL_STREAM_SUPPORTED && Runtime.getRuntime().availableProcessors() > 1;
    }

    /** Whether {@link #workerNamePrefix} has been looked for. */
    private static boolean workerNamePrefixFound;

    /** The name prefix of the library's parallel-stream threads, or {@code null}; see {@link #workerNamePrefix()}. */
    private static String workerNamePrefix;

    /**
     * Returns the name prefix of the threads the library's parallel streams run on (such as {@code "abacus-stream-"}),
     * found by running one, or {@code null} if there are none. It is looked for on first use, not while this class is
     * initialized: the stream's workers would wait for that initialization to call its lambda, while it waited for them.
     */
    private static synchronized String workerNamePrefix() {
        if (!workerNamePrefixFound) {
            workerNamePrefix = findWorkerNamePrefix();
            workerNamePrefixFound = true;
        }

        return workerNamePrefix;
    }

    private static String findWorkerNamePrefix() {
        if (!Matrices.IS_PARALLEL_STREAM_SUPPORTED) {
            return null;
        }

        final Thread caller = Thread.currentThread();
        final java.util.Set<String> names = java.util.concurrent.ConcurrentHashMap.newKeySet();
        com.landawn.abacus.util.stream.IntStream.range(0, 4096).parallel().forEach(i -> {
            if (Thread.currentThread() != caller) {
                names.add(Thread.currentThread().getName());
            }
        });

        for (final String name : names) {
            final String prefix = name.replaceAll("\\d+$", "");

            if (!prefix.isEmpty() && !prefix.equals(name)) {
                return prefix;
            }
        }

        return null;
    }

    /**
     * Runs {@code action} and returns the bytes that the calling thread and the library's parallel-stream workers together,
     * and the workers alone, allocated meanwhile. Other threads of the JVM are left out: they may allocate at any time, and
     * counting them failed budget checks with background threads that allocated a few MB. The action runs whether or not
     * the JVM can measure that; if it cannot, the result is {@code null}.
     */
    static long[] allocatedBy(final Runnable action) {
        final java.lang.management.ThreadMXBean bean = java.lang.management.ManagementFactory.getThreadMXBean();

        if (!(bean instanceof final com.sun.management.ThreadMXBean threads) || !threads.isThreadAllocatedMemorySupported()
                || !threads.isThreadAllocatedMemoryEnabled()) {
            action.run();
            return null;
        }

        final String workerPrefix = workerNamePrefix();
        final long caller = Thread.currentThread().threadId();
        final long[] idsBefore = threads.getAllThreadIds();
        final long[] bytesBefore = threads.getThreadAllocatedBytes(idsBefore);
        action.run();
        final long[] idsAfter = threads.getAllThreadIds();
        final long[] bytesAfter = threads.getThreadAllocatedBytes(idsAfter);
        final java.lang.management.ThreadInfo[] infos = threads.getThreadInfo(idsAfter);
        final long[] allocated = new long[2];

        for (int i = 0; i < idsAfter.length; i++) {
            final boolean isCaller = idsAfter[i] == caller;
            final boolean isWorker = !isCaller && workerPrefix != null && infos[i] != null && infos[i].getThreadName().startsWith(workerPrefix);

            if (!isCaller && !isWorker) {
                continue;
            }

            long before = 0;

            for (int k = 0; k < idsBefore.length; k++) {
                if (idsBefore[k] == idsAfter[i]) {
                    before = Math.max(0, bytesBefore[k]);
                    break;
                }
            }

            final long delta = Math.max(0, bytesAfter[i] - before);
            allocated[0] += delta;

            if (isWorker) {
                allocated[1] += delta;
            }
        }

        return allocated;
    }

    /**
     * Returns the class path {@code mainClass} was loaded from: {@code java.class.path}, plus the URLs of any class
     * loader that loaded it instead (a test launcher may load test classes through its own, leaving
     * {@code java.class.path} with the launcher alone).
     */
    private static String classPathOf(final Class<?> mainClass) {
        final Set<String> entries = new LinkedHashSet<>(Arrays.asList(System.getProperty("java.class.path").split(File.pathSeparator)));

        for (ClassLoader loader = mainClass.getClassLoader(); loader != null; loader = loader.getParent()) {
            if (loader instanceof URLClassLoader urlLoader) {
                for (final URL url : urlLoader.getURLs()) {
                    try {
                        entries.add(Path.of(url.toURI()).toString());
                    } catch (final URISyntaxException | IllegalArgumentException e) {
                        // Not a file: the child JVM could not use it either.
                    }
                }
            }
        }

        return String.join(File.pathSeparator, entries);
    }

    /**
     * Runs {@code mainClass} in a child JVM on the class path it was loaded from, and returns its standard output lines
     * once it has exited normally. Its standard error (logging, for one) goes to a file, quoted only on failure.
     */
    static List<String> runInChildJvm(final Class<?> mainClass, final List<String> jvmOptions, final String... arguments)
            throws IOException, InterruptedException {
        // The class path goes in an argument file, which a long one does not overflow as a Windows command line can.
        // Inside its quotes a backslash escapes the next character, so a Windows path's backslashes are doubled.
        final Path argumentFile = Files.createTempFile("abacus-matrix-child-jvm", ".args");
        final Path errorFile = Files.createTempFile("abacus-matrix-child-jvm", ".err");

        try {
            Files.writeString(argumentFile, "-cp \"" + classPathOf(mainClass).replace("\\", "\\\\") + "\"", StandardCharsets.UTF_8);
            final List<String> command = new ArrayList<>();
            command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
            command.addAll(jvmOptions);
            command.add("@" + argumentFile);
            command.add(mainClass.getName());
            command.addAll(Arrays.asList(arguments));
            final Process process = new ProcessBuilder(command).redirectError(errorFile.toFile()).start();

            // The output is a few short lines, far below what fills the pipe, so the child cannot block on it meanwhile.
            if (!process.waitFor(3, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                fail(mainClass.getSimpleName() + " did not finish within 3 minutes");
            }

            final String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            final String errors = Files.readString(errorFile, StandardCharsets.UTF_8);
            assertEquals(0, process.exitValue(), output + errors);
            return output.lines().toList();
        } finally {
            Files.deleteIfExists(argumentFile);
            Files.deleteIfExists(errorFile);
        }
    }
}
