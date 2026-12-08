package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.File;
import java.io.IOException;
import java.math.BigInteger;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

/**
 * Regression tests for the exact matrix products (overflow reported before the result is allocated, also in a small heap
 * in parallel, and the parallel kernels checked against exact arithmetic) and for {@link Matrix} text rendering
 * ({@code println} matching {@code appendTo}, and builders presized no larger than the rendering).
 */
class ExactProductAndRenderingFixesTest extends MatrixTestSupport {

    private static final ParallelMode[] MODES = { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON };

    private static final BigInteger INT_MIN = BigInteger.valueOf(Integer.MIN_VALUE);
    private static final BigInteger INT_MAX = BigInteger.valueOf(Integer.MAX_VALUE);
    private static final BigInteger LONG_MIN = BigInteger.valueOf(Long.MIN_VALUE);
    private static final BigInteger LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE);

    @SuppressWarnings("unchecked")
    private static <T> T under(final ParallelMode mode, final Supplier<T> supplier) {
        final Object[] result = new Object[1];
        Matrices.runWithParallelMode(mode, () -> result[0] = supplier.get());
        return (T) result[0];
    }

    private static com.sun.management.ThreadMXBean allocationBeanOrNull() {
        final java.lang.management.ThreadMXBean bean = java.lang.management.ManagementFactory.getThreadMXBean();

        if (bean instanceof com.sun.management.ThreadMXBean sun && sun.isThreadAllocatedMemorySupported() && sun.isThreadAllocatedMemoryEnabled()) {
            return sun;
        }

        return null;
    }

    private static long allocatedByCurrentThread(final com.sun.management.ThreadMXBean threads, final Runnable action) {
        final long before = threads.getCurrentThreadAllocatedBytes();
        action.run();
        return threads.getCurrentThreadAllocatedBytes() - before;
    }

    /** Bytes allocated by every live thread while {@code action} runs, including threads started meanwhile. */
    private static long allocatedByAllThreads(final com.sun.management.ThreadMXBean threads, final Runnable action) {
        final long[] idsBefore = threads.getAllThreadIds();
        final long[] bytesBefore = threads.getThreadAllocatedBytes(idsBefore);
        action.run();
        final long[] idsAfter = threads.getAllThreadIds();
        final long[] bytesAfter = threads.getThreadAllocatedBytes(idsAfter);
        final Map<Long, Long> before = new HashMap<>();

        for (int i = 0; i < idsBefore.length; i++) {
            before.put(idsBefore[i], bytesBefore[i]);
        }

        long total = 0;

        for (int i = 0; i < idsAfter.length; i++) {
            if (bytesAfter[i] >= 0) {
                total += bytesAfter[i] - Math.max(0, before.getOrDefault(idsAfter[i], 0L));
            }
        }

        return total;
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Overflow is reported before the result is allocated
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * The most scratch the workers of a parallel exact product make in all: one chunk of at most 28 bytes a column each,
     * one worker per processor.
     */
    private static final long WORKER_SCRATCH_BUDGET = (long) Runtime.getRuntime().availableProcessors() * Matrices.MATRIX_MULTIPLY_EXACT_CHUNK_WIDTH * 28;

    /** A product whose every cell overflows, and the most it may allocate before reporting it. */
    private record OverflowCase(String label, String message, long maxBytes, Runnable call) {
    }

    private static int[][] intRows(final int rowCount, final int... rowValues) {
        final int[][] rows = new int[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            rows[i] = rowValues.clone();
        }

        return rows;
    }

    private static int[][] intColumns(final int columnCount, final int... columnValues) {
        final int[][] rows = new int[columnValues.length][columnCount];

        for (int k = 0; k < columnValues.length; k++) {
            Arrays.fill(rows[k], columnValues[k]);
        }

        return rows;
    }

    private static long[][] longRows(final int rowCount, final long... rowValues) {
        final long[][] rows = new long[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            rows[i] = rowValues.clone();
        }

        return rows;
    }

    private static long[][] longColumns(final int columnCount, final long... columnValues) {
        final long[][] rows = new long[columnValues.length][columnCount];

        for (int k = 0; k < columnValues.length; k++) {
            Arrays.fill(rows[k], columnValues[k]);
        }

        return rows;
    }

    private static char[][] charRows(final int rowCount, final char... rowValues) {
        final char[][] rows = new char[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            rows[i] = rowValues.clone();
        }

        return rows;
    }

    private static char[][] charColumns(final int columnCount, final char... columnValues) {
        final char[][] rows = new char[columnValues.length][columnCount];

        for (int k = 0; k < columnValues.length; k++) {
            Arrays.fill(rows[k], columnValues[k]);
        }

        return rows;
    }

    @Test
    void exactProductsReportOverflowWithoutFirstAllocatingTheResult() {
        // Every cell overflows, so a product that allocated its result before checking (as the parallel paths once did)
        // would allocate all of it: 1500 x 1500 cells. A fail-fast product allocates at most a few rows of scratch space.
        final int n = 1500;
        final int vectorRows = n * n / 4;
        final int min = Integer.MIN_VALUE;
        final int max = Integer.MAX_VALUE;
        final IntMatrix intOuterLeft = IntMatrix.wrap(intRows(n, 2));
        final IntMatrix intOuterRight = IntMatrix.wrap(intColumns(n, max));
        final IntMatrix intFitsLongLeft = IntMatrix.wrap(intRows(n, max, max));
        final IntMatrix intFitsLongRight = IntMatrix.wrap(intColumns(n, 1, 1));
        final IntMatrix intNarrowLeft = IntMatrix.wrap(intRows(n, min, 1));
        final IntMatrix intNarrowRight = IntMatrix.wrap(intColumns(n, min, 0));
        final IntMatrix intLongLeft = IntMatrix.wrap(intRows(n, min, min));
        final IntMatrix intLongRight = IntMatrix.wrap(intColumns(n, min, min));
        final LongMatrix longOuterLeft = LongMatrix.wrap(longRows(n, 2L));
        final LongMatrix longOuterRight = LongMatrix.wrap(longColumns(n, Long.MAX_VALUE));
        final LongMatrix longLeft = LongMatrix.wrap(longRows(n, Long.MAX_VALUE, Long.MAX_VALUE));
        final LongMatrix longRight = LongMatrix.wrap(longColumns(n, Long.MAX_VALUE, Long.MAX_VALUE));
        final LongMatrix longVectorLeft = LongMatrix.wrap(longRows(vectorRows, Long.MAX_VALUE, Long.MAX_VALUE));
        final LongMatrix longVectorRight = LongMatrix.wrap(longColumns(1, Long.MAX_VALUE, Long.MAX_VALUE));
        final CharMatrix charOuterLeft = CharMatrix.wrap(charRows(n, (char) 60_000));
        final CharMatrix charOuterRight = CharMatrix.wrap(charColumns(n, (char) 2));
        final CharMatrix charLeft = CharMatrix.wrap(charRows(n, (char) 60_000, (char) 60_000));
        final CharMatrix charRight = CharMatrix.wrap(charColumns(n, (char) 1, (char) 1));
        // An eighth of each full result: room for a few rows of scratch space, nowhere near the result itself.
        final long intResult = (long) n * n * Integer.BYTES / 8;
        final long longResult = (long) n * n * Long.BYTES / 8;
        final long charResult = (long) n * n * Character.BYTES / 8;

        final List<OverflowCase> cases = List.of(
                new OverflowCase("int, inner 1", "integer overflow", intResult, () -> intOuterLeft.matrixMultiplyExact(intOuterRight)),
                new OverflowCase("int, fits in long", "integer overflow", intResult, () -> intFitsLongLeft.matrixMultiplyExact(intFitsLongRight)),
                // Only int overflows: every dot product must still be finished to rule out a long overflow, which is reported
                // first, with each worker's scratch, made once.
                new OverflowCase("int, narrowing only", "integer overflow", WORKER_SCRATCH_BUDGET + intResult,
                        () -> intNarrowLeft.matrixMultiplyExact(intNarrowRight)),
                new OverflowCase("int, long overflow", "long overflow", intResult, () -> intLongLeft.matrixMultiplyExact(intLongRight)),
                new OverflowCase("int widened, long overflow", "long overflow", longResult, () -> intLongLeft.matrixMultiplyWidenedExact(intLongRight)),
                new OverflowCase("long, inner 1", "long overflow", longResult, () -> longOuterLeft.matrixMultiplyExact(longOuterRight)),
                new OverflowCase("long, inner 2", "long overflow", longResult, () -> longLeft.matrixMultiplyExact(longRight)),
                // A one-column result has one 24-byte row per cell. Its array of row references (at most 8 bytes each) is
                // allocated up front, as in the sequential path; the rows themselves must not be.
                new OverflowCase("long, one column", "long overflow", vectorRows * 8L + (1 << 20), () -> longVectorLeft.matrixMultiplyExact(longVectorRight)),
                new OverflowCase("char, inner 1", "char overflow", charResult, () -> charOuterLeft.matrixMultiplyExact(charOuterRight)),
                new OverflowCase("char, inner 2", "char overflow", charResult, () -> charLeft.matrixMultiplyExact(charRight)));

        final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

        for (final ParallelMode mode : MODES) {
            for (final OverflowCase c : cases) {
                final String label = c.label() + " under " + mode;
                final ArithmeticException e = assertThrows(ArithmeticException.class, () -> under(mode, () -> {
                    c.call().run();
                    return null;
                }), label);
                assertTrue(e.getMessage().startsWith(c.message()), label + ": " + e.getMessage());

                if (threads != null) {
                    final long bytes = allocatedByAllThreads(threads, () -> assertThrows(ArithmeticException.class, () -> under(mode, () -> {
                        c.call().run();
                        return null;
                    })));
                    assertTrue(bytes < c.maxBytes(), label + " allocated " + bytes + " bytes; at most " + c.maxBytes() + " expected");
                }
            }
        }
    }

    @Test
    void parallelExactProductsMakeScratchOncePerWorker() {
        // Without parallel streams, FORCE_ON products run sequentially, so there is no worker scratch to measure.
        org.junit.jupiter.api.Assumptions.assumeTrue(Matrices.IS_PARALLEL_STREAM_SUPPORTED, "needs parallel streams");
        // Rows 64 chunks wide, every cell overflowing. Scratch as wide as a row per running task, or fresh scratch per band,
        // allocated far more than the sequential product; each worker now makes one chunk of scratch and reuses it.
        final int rows = 64;
        final int columns = 64 * Matrices.MATRIX_MULTIPLY_EXACT_CHUNK_WIDTH;
        final int min = Integer.MIN_VALUE;
        final int max = Integer.MAX_VALUE;
        // No chunk fits, so no row is allocated: the scratch is all there is, besides the result's array of rows.
        final long budget = WORKER_SCRATCH_BUDGET + (1 << 20);
        final IntMatrix intLongLeft = IntMatrix.wrap(intRows(rows, min, min));
        final IntMatrix intLongRight = IntMatrix.wrap(intColumns(columns, min, min));
        final IntMatrix intFitsLongLeft = IntMatrix.wrap(intRows(rows, max, max));
        final IntMatrix intFitsLongRight = IntMatrix.wrap(intColumns(columns, 1, 1));
        final IntMatrix intNarrowLeft = IntMatrix.wrap(intRows(rows, min, 1));
        final IntMatrix intNarrowRight = IntMatrix.wrap(intColumns(columns, min, 0));
        final LongMatrix longLeft = LongMatrix.wrap(longRows(rows, Long.MAX_VALUE, Long.MAX_VALUE));
        final LongMatrix longRight = LongMatrix.wrap(longColumns(columns, Long.MAX_VALUE, Long.MAX_VALUE));
        final CharMatrix charLeft = CharMatrix.wrap(charRows(rows, (char) 60_000, (char) 60_000));
        final CharMatrix charRight = CharMatrix.wrap(charColumns(columns, (char) 1, (char) 1));

        final List<OverflowCase> cases = List.of(
                new OverflowCase("int, fits in long", "integer overflow", budget, () -> intFitsLongLeft.matrixMultiplyExact(intFitsLongRight)),
                // Every cell is still computed, to rule out a long overflow, which would be reported first.
                new OverflowCase("int, narrowing only", "integer overflow", budget, () -> intNarrowLeft.matrixMultiplyExact(intNarrowRight)),
                new OverflowCase("int, long overflow", "long overflow", budget, () -> intLongLeft.matrixMultiplyExact(intLongRight)),
                new OverflowCase("int widened, long overflow", "long overflow", budget, () -> intLongLeft.matrixMultiplyWidenedExact(intLongRight)),
                new OverflowCase("long, inner 2", "long overflow", budget, () -> longLeft.matrixMultiplyExact(longRight)),
                new OverflowCase("char, inner 2", "char overflow", budget, () -> charLeft.matrixMultiplyExact(charRight)));

        final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

        for (final OverflowCase c : cases) {
            final ArithmeticException e = assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_ON, () -> {
                c.call().run();
                return null;
            }), c.label());
            assertTrue(e.getMessage().startsWith(c.message()), c.label() + ": " + e.getMessage());

            if (threads != null) {
                final long bytes = allocatedByAllThreads(threads, () -> assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_ON, () -> {
                    c.call().run();
                    return null;
                })));
                assertTrue(bytes < c.maxBytes(), c.label() + " allocated " + bytes + " bytes; at most " + c.maxBytes() + " expected");
            }
        }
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
    private static List<String> runInChildJvm(final Class<?> mainClass, final List<String> jvmOptions, final String... arguments)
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

    /** Runs the given cases of {@link HeapLimitedExactProducts} in a child JVM and checks that each reports its overflow. */
    private static void assertOverflowsReportedInChildJvm(final String heap, final int processors, final int... caseIndexes)
            throws IOException, InterruptedException {
        final List<String> expected = new ArrayList<>();

        for (final int c : caseIndexes) {
            for (final ParallelMode mode : MODES) {
                expected.add(HeapLimitedExactProducts.CASES[c][0] + " under " + mode + ": " + ArithmeticException.class.getName() + ": "
                        + HeapLimitedExactProducts.CASES[c][1]);
            }
        }

        final List<String> lines = runInChildJvm(HeapLimitedExactProducts.class, List.of("-Xmx" + heap, "-XX:ActiveProcessorCount=" + processors),
                Arrays.stream(caseIndexes).mapToObj(String::valueOf).toArray(String[]::new));
        // A char overflow's message also gives the cell value, which is not compared.
        final List<String> outcomes = lines.stream().map(line -> line.replaceFirst("(char overflow): \\d+$", "$1")).toList();
        assertEquals(expected, outcomes, heap + " heap, " + processors + " processors:\n" + String.join("\n", lines));
    }

    @Test
    void parallelExactProductsReportOverflowInASmallHeap() throws IOException, InterruptedException {
        // In each heap, every product's sequential path reports its overflow. A parallel path whose memory grew with the
        // processor count ran out of memory instead: row-wide scratch per running task, a result row per running task
        // allocated before a later chunk of it overflowed, or rows in progress bounded by a task count. Only a heap limit
        // shows how much is held at once, so the products run in a child JVM.
        final int[] wide = { 0, 1, 2, 3, 4, 5 };
        assertOverflowsReportedInChildJvm("64m", 8, wide);
        assertOverflowsReportedInChildJvm("64m", 128, wide);
        assertOverflowsReportedInChildJvm("16m", 128, 6);
    }

    /** A block of an exact product that the scheduler handed out: rows {@code [fromRow, toRow)} by columns {@code [fromColumn, toColumn)}. */
    private record ExactBlock(int fromRow, int toRow, int fromColumn, int toColumn) {
    }

    @Test
    void parallelExactProductsComputeEveryCellOnceInFewBlocks() {
        // Checks the scheduling itself, with a kernel that records its blocks: they cover every cell exactly once (each
        // row's bands, sorted, must meet end to start from column 0 to the last, so an overlap cannot hide a gap); the rows
        // in progress at once stay within MATRIX_MULTIPLY_EXACT_WINDOW_CELLS (one row, for wider rows); scratch is made at
        // most once per processor; and narrow rows come in blocks of many rows: one block per one-column row cost each cell
        // two atomic updates and a lock, and ran ten times slower than the sequential product. (A heap limit cannot tell a
        // few rows in progress from the sequential path's scratch, which is about as large.)
        final int processors = Runtime.getRuntime().availableProcessors();
        final int[][] shapes = { { 64, 1_800_000 }, { 64, 20_000 }, { 1, 1_800_000 }, { 3_000, 100 }, { 300_000, 1 }, { 300_000, 8 } };

        for (final int[] shape : shapes) {
            final int rows = shape[0];
            final int columns = shape[1];
            final String at = rows + " x " + columns;
            final ConcurrentLinkedQueue<ExactBlock> blocks = new ConcurrentLinkedQueue<>();
            final AtomicLongArray coveredColumns = new AtomicLongArray(rows);
            final AtomicIntegerArray startedBlocks = new AtomicIntegerArray(rows);
            final AtomicInteger inProgress = new AtomicInteger();
            final AtomicInteger mostInProgress = new AtomicInteger();
            final AtomicInteger scratchMade = new AtomicInteger();
            final AtomicLong work = new AtomicLong();

            Matrices.matrixMultiplyExactInParallel(rows, columns, Integer.BYTES, chunkWidth -> {
                scratchMade.incrementAndGet();
                assertTrue(chunkWidth >= 1 && chunkWidth <= Math.min(Matrices.MATRIX_MULTIPLY_EXACT_CHUNK_WIDTH, columns), at + ": chunks of " + chunkWidth);
                return new long[1];
            }, (scratch, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> {
                blocks.add(new ExactBlock(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex));
                long sum = scratch[0];

                for (int i = fromRowIndex; i < toRowIndex; i++) {
                    if (startedBlocks.getAndIncrement(i) == 0) {
                        mostInProgress.accumulateAndGet(inProgress.incrementAndGet(), Math::max);
                    }

                    // Some work per cell, so that blocks overlap in time as a kernel's would.
                    for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                        sum += (long) j * i ^ j;
                    }

                    if (coveredColumns.addAndGet(i, toColumnIndex - fromColumnIndex) == columns) {
                        inProgress.decrementAndGet();
                    }
                }

                scratch[0] = sum;
                work.addAndGet(sum);
            });

            assertEveryCellOnce(at, rows, columns, blocks);

            final int windowRows = Math.min(rows, Math.max(1, Matrices.MATRIX_MULTIPLY_EXACT_WINDOW_CELLS / columns));
            assertTrue(mostInProgress.get() <= windowRows, at + ": " + mostInProgress.get() + " rows in progress at once; at most " + windowRows + " expected");
            assertTrue(scratchMade.get() <= processors, at + ": scratch made " + scratchMade.get() + " times");

            // A one-band row comes in blocks of rows holding about 4,096 cells, or as many as leave about four blocks per
            // processor in the window; only the last block may be shorter.
            if (blocks.stream().allMatch(b -> b.fromColumn() == 0 && b.toColumn() == columns)) {
                final int fewestRows = Math.min((4096 - 1) / columns + 1, Math.max(1, windowRows / (4 * processors)));

                for (final ExactBlock b : blocks) {
                    assertTrue(b.toRow() - b.fromRow() >= fewestRows || b.toRow() == rows, at + ": a block of " + (b.toRow() - b.fromRow()) + " rows");
                }
            }
        }
    }

    /** Checks that {@code blocks} cover each of the {@code rows x columns} cells exactly once. */
    private static void assertEveryCellOnce(final String at, final int rows, final int columns, final Collection<ExactBlock> blocks) {
        // Each block adds one band to each of its rows: row, first and end column, packed into 21 bits each and sorted.
        assertTrue(rows < 1 << 21 && columns < 1 << 21, at + ": too large to pack");
        final long[] bands = new long[blocks.stream().mapToInt(b -> b.toRow() - b.fromRow()).sum()];
        int count = 0;

        for (final ExactBlock b : blocks) {
            assertTrue(b.fromRow() < b.toRow() && b.fromColumn() < b.toColumn(), at + ": an empty block " + b);

            for (int row = b.fromRow(); row < b.toRow(); row++) {
                bands[count++] = (long) row << 42 | (long) b.fromColumn() << 21 | b.toColumn();
            }
        }

        Arrays.sort(bands);
        final int mask = (1 << 21) - 1;
        int row = 0;
        int coveredTo = 0;

        for (final long band : bands) {
            final int bandRow = (int) (band >>> 42);

            if (bandRow != row) {
                if (coveredTo != columns || bandRow != row + 1) {
                    fail(at + ": row " + row + " covered up to column " + coveredTo + ", then a band of row " + bandRow);
                }

                row = bandRow;
                coveredTo = 0;
            }

            if ((int) (band >>> 21 & mask) != coveredTo) {
                fail(at + ": row " + row + " has a band from column " + (band >>> 21 & mask) + " after column " + coveredTo + " (a gap or an overlap)");
            }

            coveredTo = (int) (band & mask);
        }

        assertEquals(rows - 1, row, at + ": rows after " + row + " not covered");
        assertEquals(columns, coveredTo, at + ": the last row not covered to the end");
    }

    @Test
    void parallelExactProductsStopEveryWorkerWhenOneFails() throws IOException, InterruptedException {
        // A block that never finishes keeps the window of rows from moving, so when one worker fails, making its scratch
        // (which can run out of memory) or in the kernel, the others must stop too, and the failure must reach the caller.
        // Workers are counted by the threads running scheduler code, which is exact only with no other product running,
        // so the failures run in a child JVM; eight processors make sure there are other workers to stop.
        final List<String> lines = runInChildJvm(FailingExactProducts.class, List.of("-XX:ActiveProcessorCount=8"));
        assertEquals(List.of("making scratch: reported, workers left 0", "in the kernel: reported, workers left 0"), lines);
    }

    @Test
    void singleTermExactLongProductNeedsNoWideAccumulators() {
        // Every cell of [[Long.MIN_VALUE]] x [1, 1, ...] is exactly Long.MIN_VALUE: a single term cannot need the 160-bit
        // accumulators, which alone took two and a half times the result's size.
        final int n = 200_000;
        final long[][] ones = new long[1][n];
        Arrays.fill(ones[0], 1L);
        final LongMatrix left = LongMatrix.wrap(new long[][] { { Long.MIN_VALUE } });
        final LongMatrix right = LongMatrix.wrap(ones);
        final long[] expected = new long[n];
        Arrays.fill(expected, Long.MIN_VALUE);

        for (final ParallelMode mode : MODES) {
            assertArrayEquals(expected, under(mode, () -> left.matrixMultiplyExact(right)).a[0], mode.toString());
        }

        final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

        if (threads != null) {
            final long resultBytes = (long) n * Long.BYTES;
            final long bytes = allocatedByCurrentThread(threads, () -> left.matrixMultiplyExact(right));
            assertTrue(bytes < resultBytes * 3 / 2, "allocated " + bytes + " bytes for a " + resultBytes + "-byte result");
        }
    }

    @Test
    void singleTermExactProductsCheckOverflowExactly() {
        // With an inner dimension of 1 the extreme products of the left column and the right row decide overflow.
        final int[] intValues = { 0, 1, -1, 2, -2, 46_340, -46_341, 65_536, -65_536, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE / 2,
                Integer.MIN_VALUE / 2 };
        final long[] longValues = { 0L, 1L, -1L, 2L, -2L, 3_037_000_499L, -3_037_000_500L, 1L << 32, -(1L << 32), Long.MAX_VALUE, Long.MIN_VALUE,
                Long.MAX_VALUE / 2, Long.MIN_VALUE / 2 };
        final Random random = new Random(20261207);

        for (int trial = 0; trial < 400; trial++) {
            final int rowCount = 1 + random.nextInt(4);
            final int columnCount = 1 + random.nextInt(4);

            if (rowCount == 1 && columnCount == 1) {
                continue;
            }

            final int[][] intLeft = new int[rowCount][1];
            final int[][] intRight = new int[1][columnCount];
            final long[][] longLeft = new long[rowCount][1];
            final long[][] longRight = new long[1][columnCount];

            for (int i = 0; i < rowCount; i++) {
                intLeft[i][0] = intValues[random.nextInt(intValues.length)];
                longLeft[i][0] = longValues[random.nextInt(longValues.length)];
            }

            for (int j = 0; j < columnCount; j++) {
                intRight[0][j] = intValues[random.nextInt(intValues.length)];
                longRight[0][j] = longValues[random.nextInt(longValues.length)];
            }

            assertIntExactProduct("inner-1 int trial " + trial, intLeft, intRight);
            assertLongExactProduct("inner-1 long trial " + trial, longLeft, longRight);
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Parallel exact kernels, in column bands and whole rows, against exact arithmetic
    // ---------------------------------------------------------------------------------------------------------------

    /** Fewer rows than parallel tasks, and wide enough for several column bands. */
    private static final int BANDED_ROWS = 3;
    private static final int BANDED_COLUMNS = 300;
    /** Enough rows for one task per whole row. */
    private static final int WHOLE_ROW_ROWS = Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT + 3;
    private static final int WHOLE_ROW_COLUMNS = 40;

    private static BigInteger[][] referenceProduct(final long[][] left, final long[][] right) {
        final int innerCount = right.length;
        final int columnCount = right[0].length;
        final BigInteger[][] result = new BigInteger[left.length][columnCount];

        for (int i = 0; i < left.length; i++) {
            for (int j = 0; j < columnCount; j++) {
                BigInteger sum = BigInteger.ZERO;

                for (int k = 0; k < innerCount; k++) {
                    sum = sum.add(BigInteger.valueOf(left[i][k]).multiply(BigInteger.valueOf(right[k][j])));
                }

                result[i][j] = sum;
            }
        }

        return result;
    }

    private static long[][] widen(final int[][] rows) {
        final long[][] result = new long[rows.length][];

        for (int i = 0; i < rows.length; i++) {
            result[i] = Arrays.stream(rows[i]).asLongStream().toArray();
        }

        return result;
    }

    private static boolean outside(final BigInteger value, final BigInteger min, final BigInteger max) {
        return value.compareTo(min) < 0 || value.compareTo(max) > 0;
    }

    /** Checks the documented contract: "long overflow" if any cell exceeds long, else "integer overflow" if any exceeds int. */
    private static void assertIntExactProduct(final String label, final int[][] left, final int[][] right) {
        final BigInteger[][] reference = referenceProduct(widen(left), widen(right));
        boolean longOverflow = false;
        boolean intOverflow = false;

        for (final BigInteger[] row : reference) {
            for (final BigInteger cell : row) {
                longOverflow |= outside(cell, LONG_MIN, LONG_MAX);
                intOverflow |= outside(cell, INT_MIN, INT_MAX);
            }
        }

        final String expectedFailure = longOverflow ? "long overflow" : intOverflow ? "integer overflow" : null;

        for (final ParallelMode mode : MODES) {
            final Supplier<IntMatrix> product = () -> IntMatrix.wrap(left).matrixMultiplyExact(IntMatrix.wrap(right));

            if (expectedFailure != null) {
                final ArithmeticException e = assertThrows(ArithmeticException.class, () -> under(mode, product), label + " under " + mode);
                assertEquals(expectedFailure, e.getMessage(), label + " under " + mode);
            } else {
                final IntMatrix actual = under(mode, product);

                for (int i = 0; i < reference.length; i++) {
                    for (int j = 0; j < reference[i].length; j++) {
                        assertEquals(reference[i][j].intValueExact(), actual.get(i, j), label + " under " + mode + " at " + i + ", " + j);
                    }
                }
            }
        }
    }

    /** Checks matrixMultiplyWidenedExact: the exact cells, or "long overflow" if any cell exceeds long. */
    private static void assertIntWidenedExactProduct(final String label, final int[][] left, final int[][] right) {
        final BigInteger[][] reference = referenceProduct(widen(left), widen(right));
        boolean overflow = false;

        for (final BigInteger[] row : reference) {
            for (final BigInteger cell : row) {
                overflow |= outside(cell, LONG_MIN, LONG_MAX);
            }
        }

        for (final ParallelMode mode : MODES) {
            final Supplier<LongMatrix> product = () -> IntMatrix.wrap(left).matrixMultiplyWidenedExact(IntMatrix.wrap(right));

            if (overflow) {
                final ArithmeticException e = assertThrows(ArithmeticException.class, () -> under(mode, product), label + " under " + mode);
                assertEquals("long overflow", e.getMessage(), label + " under " + mode);
            } else {
                final LongMatrix actual = under(mode, product);

                for (int i = 0; i < reference.length; i++) {
                    for (int j = 0; j < reference[i].length; j++) {
                        assertEquals(reference[i][j].longValueExact(), actual.get(i, j), label + " under " + mode + " at " + i + ", " + j);
                    }
                }
            }
        }
    }

    private static void assertLongExactProduct(final String label, final long[][] left, final long[][] right) {
        final BigInteger[][] reference = referenceProduct(left, right);
        boolean overflow = false;

        for (final BigInteger[] row : reference) {
            for (final BigInteger cell : row) {
                overflow |= outside(cell, LONG_MIN, LONG_MAX);
            }
        }

        for (final ParallelMode mode : MODES) {
            final Supplier<LongMatrix> product = () -> LongMatrix.wrap(left).matrixMultiplyExact(LongMatrix.wrap(right));

            if (overflow) {
                final ArithmeticException e = assertThrows(ArithmeticException.class, () -> under(mode, product), label + " under " + mode);
                assertEquals("long overflow", e.getMessage(), label + " under " + mode);
            } else {
                final LongMatrix actual = under(mode, product);

                for (int i = 0; i < reference.length; i++) {
                    for (int j = 0; j < reference[i].length; j++) {
                        assertEquals(reference[i][j].longValueExact(), actual.get(i, j), label + " under " + mode + " at " + i + ", " + j);
                    }
                }
            }
        }
    }

    /**
     * Builds int operands whose dot products cancel huge terms: with left row {@code [MIN, MIN, MIN, MIN, MIN, s]} and right
     * column {@code [MIN, MIN, MAX, MAX, 2, r]} the partial sums wrap past the long range, yet each cell is exactly
     * {@code s * r}. Column {@code narrowColumn} ends at 2^31 instead (an int overflow), and column {@code longColumn}
     * at 2^64 (a long overflow); a negative index leaves every column cancelling.
     */
    private static int[][][] cancellingIntOperands(final Random random, final int rowCount, final int columnCount, final int narrowColumn,
            final int longColumn) {
        final int min = Integer.MIN_VALUE;
        final int max = Integer.MAX_VALUE;
        final int[][] left = new int[rowCount][];
        final int[][] right = new int[6][columnCount];

        for (int i = 0; i < rowCount; i++) {
            left[i] = new int[] { min, min, min, min, min, random.nextInt(2001) - 1000 };
        }

        for (int j = 0; j < columnCount; j++) {
            final int[] column = j == longColumn ? new int[] { min, min, min, min, 0, 0 }
                    : j == narrowColumn ? new int[] { min, min, max, max, 1, 0 } : new int[] { min, min, max, max, 2, random.nextInt(2001) - 1000 };

            for (int k = 0; k < 6; k++) {
                right[k][j] = column[k];
            }
        }

        return new int[][][] { left, right };
    }

    /**
     * Builds int operands for the path that needs no carries (every dot product fits in a long): left row
     * {@code [B, B, s1, s2]} and right column {@code [B, -B, r1, r2]} with {@code B = 2^16}, so each cell is
     * {@code s1 * r1 + s2 * r2}. Column {@code narrowColumn} has {@code [B, B, ...]} instead, ending above 2^32.
     */
    private static int[][][] fitsInLongIntOperands(final Random random, final int rowCount, final int columnCount, final int narrowColumn) {
        final int b = 1 << 16;
        final int[][] left = new int[rowCount][];
        final int[][] right = new int[4][columnCount];

        for (int i = 0; i < rowCount; i++) {
            left[i] = new int[] { b, b, random.nextInt(2001) - 1000, random.nextInt(2001) - 1000 };
        }

        for (int j = 0; j < columnCount; j++) {
            right[0][j] = b;
            right[1][j] = j == narrowColumn ? b : -b;
            right[2][j] = random.nextInt(2001) - 1000;
            right[3][j] = random.nextInt(2001) - 1000;
        }

        return new int[][][] { left, right };
    }

    @Test
    void parallelExactIntKernelsMatchExactArithmetic() {
        final Random random = new Random(7);
        final int[][] shapes = { { BANDED_ROWS, BANDED_COLUMNS }, { 1, BANDED_COLUMNS }, { WHOLE_ROW_ROWS, WHOLE_ROW_COLUMNS } };

        for (final int[] shape : shapes) {
            final int rows = shape[0];
            final int columns = shape[1];
            final String at = rows + " x " + columns;
            final int lastColumn = columns - 1;

            // Huge terms that cancel: carries wrap and unwrap in every band.
            int[][][] ops = cancellingIntOperands(random, rows, columns, -1, -1);
            assertIntExactProduct("cancelling " + at, ops[0], ops[1]);
            assertIntWidenedExactProduct("widened, cancelling " + at, ops[0], ops[1]);

            // An int overflow only in the last band (which the widened product returns as 2^31).
            ops = cancellingIntOperands(random, rows, columns, lastColumn, -1);
            assertIntExactProduct("int overflow in last column " + at, ops[0], ops[1]);
            assertIntWidenedExactProduct("widened, 2^31 in last column " + at, ops[0], ops[1]);

            // A long overflow in the last band outranks an int overflow in the first.
            ops = cancellingIntOperands(random, rows, columns, 0, lastColumn);
            assertIntExactProduct("long overflow in last column " + at, ops[0], ops[1]);
            assertIntWidenedExactProduct("widened, long overflow in last column " + at, ops[0], ops[1]);

            // The carry-free path, with and without an int overflow in the last band.
            ops = fitsInLongIntOperands(random, rows, columns, -1);
            assertIntExactProduct("fits in long " + at, ops[0], ops[1]);

            ops = fitsInLongIntOperands(random, rows, columns, lastColumn);
            assertIntExactProduct("fits in long, int overflow in last column " + at, ops[0], ops[1]);
        }
    }

    /** A column in a band's second chunk, and so in every row's second chunk in the wide shapes tested. */
    private static final int SECOND_CHUNK_COLUMN = Matrices.MATRIX_MULTIPLY_EXACT_CHUNK_WIDTH + 5;

    /** The column {@link #SECOND_CHUNK_COLUMN}, or the last one of a narrower result. */
    private static int secondChunkColumn(final int columns) {
        return Math.min(SECOND_CHUNK_COLUMN, columns - 1);
    }

    /** The value of a product's cell, known from how its operands were built. */
    @FunctionalInterface
    private interface CellValue {
        long at(int row, int column);
    }

    /**
     * Checks every cell of {@code product}, sequentially and in parallel, against {@code expected}. The expected cells
     * come from how the operands were built rather than from a second product, so only one result is held at a time.
     */
    private static void assertProductCells(final String label, final Supplier<Object[]> product, final CellValue expected) {
        for (final ParallelMode mode : MODES) {
            final Object[] rows = under(mode, product);

            for (int i = 0; i < rows.length; i++) {
                final Object row = rows[i];
                final int columnCount = java.lang.reflect.Array.getLength(row);

                for (int j = 0; j < columnCount; j++) {
                    final long actual = row instanceof int[] ints ? ints[j] : row instanceof long[] longs ? longs[j] : ((char[]) row)[j];

                    if (actual != expected.at(i, j)) {
                        fail(label + " under " + mode + " at " + i + ", " + j + ": expected " + expected.at(i, j) + " but was " + actual);
                    }
                }
            }
        }
    }

    private static void assertProductFails(final String label, final String expectedFailure, final Supplier<Object[]> product) {
        for (final ParallelMode mode : MODES) {
            final ArithmeticException e = assertThrows(ArithmeticException.class, () -> under(mode, product), label + " under " + mode);
            assertTrue(e.getMessage().startsWith(expectedFailure), label + " under " + mode + ": " + e.getMessage());
        }
    }

    @Test
    void parallelExactKernelsComputeWideAndTallResults() {
        final Random random = new Random(17);
        // Rows wider than the window, one at a time in bands of two chunks or more (a one-row window has about four bands
        // per processor); rows several to a window; and tall results of one or a few columns, whose blocks span many rows.
        // Each has more rows than one window or block holds. Each kind of operand is checked in a method of its own, so
        // that only one product's operands and result are held at a time.
        final int twoChunkBands = 8 * Runtime.getRuntime().availableProcessors() * Matrices.MATRIX_MULTIPLY_EXACT_CHUNK_WIDTH;
        final int[][] shapes = { { 2, Math.max(Matrices.MATRIX_MULTIPLY_EXACT_WINDOW_CELLS, twoChunkBands) + 300 }, { 30, 20_000 }, { 100_000, 1 },
                { 20_000, 8 } };

        for (final int[] shape : shapes) {
            final int rows = shape[0];
            final int columns = shape[1];
            assertCancellingIntCells(random, rows, columns);
            assertNarrowingIntCells(random, rows, columns);
            assertLongOverflowIntCells(random, rows, columns);
            assertFitsInLongIntCells(random, rows, columns);
            assertLongCells(random, rows, columns);
            assertCharCells(random, rows, columns);
        }
    }

    private static void assertCancellingIntCells(final Random random, final int rows, final int columns) {
        final String at = rows + " x " + columns;
        // Each cell is s * r, the last elements of its left-hand row and right-hand column.
        final int[][][] ops = cancellingIntOperands(random, rows, columns, -1, -1);
        final CellValue cells = (i, j) -> (long) ops[0][i][5] * ops[1][5][j];
        assertProductCells("int, cancelling " + at, () -> IntMatrix.wrap(ops[0]).matrixMultiplyExact(IntMatrix.wrap(ops[1])).a, cells);
        assertProductCells("int widened, cancelling " + at, () -> IntMatrix.wrap(ops[0]).matrixMultiplyWidenedExact(IntMatrix.wrap(ops[1])).a, cells);
    }

    private static void assertNarrowingIntCells(final Random random, final int rows, final int columns) {
        final String at = rows + " x " + columns;
        // The narrow column, in the second chunk, is 2^31: an int overflow, which the widened product returns. The row's
        // first chunk has been stored by the time it is found.
        final int column = secondChunkColumn(columns);
        final int[][][] ops = cancellingIntOperands(random, rows, columns, column, -1);
        assertProductFails("int, int overflow in second chunk " + at, "integer overflow",
                () -> IntMatrix.wrap(ops[0]).matrixMultiplyExact(IntMatrix.wrap(ops[1])).a);
        assertProductCells("int widened, 2^31 in second chunk " + at, () -> IntMatrix.wrap(ops[0]).matrixMultiplyWidenedExact(IntMatrix.wrap(ops[1])).a,
                (i, j) -> j == column ? 1L << 31 : (long) ops[0][i][5] * ops[1][5][j]);
    }

    private static void assertLongOverflowIntCells(final Random random, final int rows, final int columns) {
        final String at = rows + " x " + columns;
        // A long overflow in the last band outranks an int overflow in the first.
        final int[][][] ops = cancellingIntOperands(random, rows, columns, 0, columns - 1);
        assertProductFails("int, long overflow in last band " + at, "long overflow",
                () -> IntMatrix.wrap(ops[0]).matrixMultiplyExact(IntMatrix.wrap(ops[1])).a);
        assertProductFails("int widened, long overflow in last band " + at, "long overflow",
                () -> IntMatrix.wrap(ops[0]).matrixMultiplyWidenedExact(IntMatrix.wrap(ops[1])).a);
    }

    private static void assertFitsInLongIntCells(final Random random, final int rows, final int columns) {
        final String at = rows + " x " + columns;
        // Each cell is s1 * r1 + s2 * r2.
        final int[][][] ops = fitsInLongIntOperands(random, rows, columns, -1);
        assertProductCells("int, fits in long " + at, () -> IntMatrix.wrap(ops[0]).matrixMultiplyExact(IntMatrix.wrap(ops[1])).a,
                (i, j) -> (long) ops[0][i][2] * ops[1][2][j] + (long) ops[0][i][3] * ops[1][3][j]);

        final int[][][] narrow = fitsInLongIntOperands(random, rows, columns, secondChunkColumn(columns));
        assertProductFails("int, fits in long, int overflow in second chunk " + at, "integer overflow",
                () -> IntMatrix.wrap(narrow[0]).matrixMultiplyExact(IntMatrix.wrap(narrow[1])).a);
    }

    private static void assertLongCells(final Random random, final int rows, final int columns) {
        final String at = rows + " x " + columns;
        // Each cell is s * r again.
        final long[][][] ops = cancellingLongOperands(random, rows, columns, -1);
        assertProductCells("long, cancelling " + at, () -> LongMatrix.wrap(ops[0]).matrixMultiplyExact(LongMatrix.wrap(ops[1])).a,
                (i, j) -> ops[0][i][2] * ops[1][2][j]);

        final long[][][] overflowing = cancellingLongOperands(random, rows, columns, secondChunkColumn(columns));
        assertProductFails("long, long overflow in second chunk " + at, "long overflow",
                () -> LongMatrix.wrap(overflowing[0]).matrixMultiplyExact(LongMatrix.wrap(overflowing[1])).a);
    }

    private static void assertCharCells(final Random random, final int rows, final int columns) {
        final String at = rows + " x " + columns;
        final char[][] left = new char[rows][3];
        final char[][] right = new char[3][columns];

        for (final char[] row : left) {
            for (int k = 0; k < 3; k++) {
                row[k] = (char) random.nextInt(100);
            }
        }

        for (final char[] row : right) {
            for (int j = 0; j < columns; j++) {
                row[j] = (char) random.nextInt(100);
            }
        }

        assertProductCells("char " + at, () -> CharMatrix.wrap(left).matrixMultiplyExact(CharMatrix.wrap(right)).a,
                (i, j) -> left[i][0] * right[0][j] + left[i][1] * right[1][j] + left[i][2] * right[2][j]);

        // Overflow only in the last column, of the last row at least.
        for (int k = 0; k < 3; k++) {
            right[k][columns - 1] = (char) 60_000;
        }

        left[rows - 1][0] = 2;
        assertProductFails("char, overflow in last band " + at, "char overflow", () -> CharMatrix.wrap(left).matrixMultiplyExact(CharMatrix.wrap(right)).a);
    }

    /**
     * Builds long operands whose 128-bit products cancel: left row {@code [MIN, MIN, s]} and right column
     * {@code [MAX, -MAX, r]} give exactly {@code s * r}; column {@code longColumn} has {@code [MAX, MAX, 0]} instead,
     * about {@code -2^127}.
     */
    private static long[][][] cancellingLongOperands(final Random random, final int rowCount, final int columnCount, final int longColumn) {
        final long[][] left = new long[rowCount][];
        final long[][] right = new long[3][columnCount];

        for (int i = 0; i < rowCount; i++) {
            left[i] = new long[] { Long.MIN_VALUE, Long.MIN_VALUE, random.nextInt(2_000_001) - 1_000_000 };
        }

        for (int j = 0; j < columnCount; j++) {
            right[0][j] = Long.MAX_VALUE;
            right[1][j] = j == longColumn ? Long.MAX_VALUE : -Long.MAX_VALUE;
            right[2][j] = j == longColumn ? 0 : random.nextInt(2_000_001) - 1_000_000;
        }

        return new long[][][] { left, right };
    }

    @Test
    void parallelExactLongKernelsMatchExactArithmetic() {
        final Random random = new Random(11);
        final int[][] shapes = { { BANDED_ROWS, BANDED_COLUMNS }, { 1, BANDED_COLUMNS }, { WHOLE_ROW_ROWS, WHOLE_ROW_COLUMNS } };

        for (final int[] shape : shapes) {
            final int rows = shape[0];
            final int columns = shape[1];
            final String at = rows + " x " + columns;

            long[][][] ops = cancellingLongOperands(random, rows, columns, -1);
            assertLongExactProduct("cancelling " + at, ops[0], ops[1]);

            ops = cancellingLongOperands(random, rows, columns, columns - 1);
            assertLongExactProduct("long overflow in last column " + at, ops[0], ops[1]);
        }
    }

    @Test
    void parallelExactCharKernelAndWideWidenedCharProductMatchExactArithmetic() {
        final Random random = new Random(13);
        final int[][] shapes = { { BANDED_ROWS, BANDED_COLUMNS }, { 1, BANDED_COLUMNS }, { WHOLE_ROW_ROWS, WHOLE_ROW_COLUMNS } };

        for (final int[] shape : shapes) {
            final int rows = shape[0];
            final int columns = shape[1];
            final char[][] left = new char[rows][3];
            final char[][] right = new char[3][columns];

            for (final char[] row : left) {
                for (int k = 0; k < 3; k++) {
                    row[k] = (char) random.nextInt(100);
                }
            }

            for (final char[] row : right) {
                for (int j = 0; j < columns; j++) {
                    row[j] = (char) random.nextInt(100);
                }
            }

            final long[][] reference = new long[rows][columns];

            for (int i = 0; i < rows; i++) {
                for (int j = 0; j < columns; j++) {
                    for (int k = 0; k < 3; k++) {
                        reference[i][j] += (long) left[i][k] * right[k][j];
                    }
                }
            }

            for (final ParallelMode mode : MODES) {
                final CharMatrix exact = under(mode, () -> CharMatrix.wrap(left).matrixMultiplyExact(CharMatrix.wrap(right)));

                for (int i = 0; i < rows; i++) {
                    for (int j = 0; j < columns; j++) {
                        assertEquals(reference[i][j], exact.get(i, j), rows + " x " + columns + " under " + mode);
                    }
                }

                // Overflow only in the last band.
                final char[][] overflowing = new char[3][];

                for (int k = 0; k < 3; k++) {
                    overflowing[k] = right[k].clone();
                    overflowing[k][columns - 1] = (char) 60_000;
                }

                final ArithmeticException e = assertThrows(ArithmeticException.class,
                        () -> under(mode, () -> CharMatrix.wrap(new char[][] { { 1, 1, 1 } }).matrixMultiplyExact(CharMatrix.wrap(overflowing))));
                assertTrue(e.getMessage().startsWith("char overflow"), e.getMessage());
            }
        }

        // Rows wider than the widened kernel's column strip take its strip-mined branch; checked against per-cell sums.
        final int wide = 4096 + 300;
        final char[][] left = new char[2][3];
        final char[][] right = new char[3][wide];

        for (final char[] row : left) {
            for (int k = 0; k < 3; k++) {
                row[k] = (char) (40_000 + random.nextInt(25_000));
            }
        }

        for (final char[] row : right) {
            for (int j = 0; j < wide; j++) {
                row[j] = (char) random.nextInt(65_536);
            }
        }

        for (final ParallelMode mode : MODES) {
            final LongMatrix widened = under(mode, () -> CharMatrix.wrap(left).matrixMultiplyWidened(CharMatrix.wrap(right)));

            for (int i = 0; i < 2; i++) {
                for (int j = 0; j < wide; j++) {
                    long expected = 0;

                    for (int k = 0; k < 3; k++) {
                        expected += (long) left[i][k] * right[k][j];
                    }

                    assertEquals(expected, widened.get(i, j), "widened under " + mode + " at " + i + ", " + j);
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Matrix rendering
    // ---------------------------------------------------------------------------------------------------------------

    /** A list whose own {@code toString()} differs from the element rendering used for matrix cells. */
    private static final class CustomList extends ArrayList<String> {
        private static final long serialVersionUID = 1L;

        CustomList(final String... elements) {
            super(Arrays.asList(elements));
        }

        @Override
        public String toString() {
            return "custom";
        }
    }

    private static final class CustomMap extends HashMap<String, Integer> {
        private static final long serialVersionUID = 1L;

        CustomMap() {
            put("key", 1);
        }

        @Override
        public String toString() {
            return "customMap";
        }
    }

    private static String appended(final Matrix<?> matrix) {
        final StringBuilder sb = new StringBuilder();
        matrix.appendTo(sb);
        return sb.toString();
    }

    @Test
    @SuppressWarnings("rawtypes")
    void printlnRendersCollectionCellsLikeAppendTo() {
        final CustomList list = new CustomList("entry");
        final List<Matrix<?>> matrices = List.of(Matrix.wrap(CustomList.class, new CustomList[][] { { list } }),
                Matrix.wrap(List.class, new List[][] { { list }, { new CustomList("a", "b") } }), Matrix.wrap(Object.class, new Object[][] { { list } }),
                Matrix.wrap(Map.class, new Map[][] { { new CustomMap(), null } }), Matrix.wrap(String.class, new String[][] { { "x", null } }));

        for (final Matrix<?> m : matrices) {
            assertEquals(appended(m), m.toMultilineString(), m.elementType().getSimpleName());
        }

        assertEquals("[[entry]]", matrices.get(0).toMultilineString());
    }

    @Test
    void genericRenderingPresizesNoLargerThanTheRendering() {
        final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

        // Empty strings render as nothing, so separators and brackets are the whole rendering. A builder presized by a
        // per-cell guess (eight characters each) reserved several times the result.
        final String[][] wide = new String[1][200_000];
        Arrays.fill(wide[0], "");
        final String[][] tall = new String[100_000][1];

        for (final String[] row : tall) {
            row[0] = "";
        }

        // Rows without cells still render their brackets: "[]" each.
        final String[][] noColumns = new String[200_000][0];

        // The bytes a builder takes per character: 1 with compact strings (Latin-1), 2 without (-XX:-CompactStrings).
        final double bytesPerChar = threads == null ? 0 : builderBytesPerChar(threads);

        for (final Matrix<String> m : List.of(Matrix.wrap(String.class, wide), Matrix.wrap(String.class, tall), Matrix.wrap(String.class, noColumns))) {
            final String shape = m.rowCount() + " x " + m.columnCount();
            final long rowLength = Math.max(2L, 2L * m.columnCount());
            final String text = m.toString();
            final String multiline = m.toMultilineString();
            assertEquals(m.rowCount() * rowLength + 2L * m.rowCount(), text.length(), shape);
            assertEquals(m.rowCount() * rowLength + m.rowCount() - 1, multiline.length(), shape);

            if (threads != null) {
                // An exactly presized builder plus the final copy take twice the length. A builder that had to grow (from at
                // least half the length, to at least all of it) takes at least 2.5 times it, and one presized a quarter
                // larger than the length 2.25 times.
                final long toStringBytes = allocatedByCurrentThread(threads, m::toString);
                assertTrue(toStringBytes < 2.25 * text.length() * bytesPerChar,
                        shape + " toString allocated " + toStringBytes + " bytes for " + text.length() + " chars of " + bytesPerChar + " bytes");
                final long multilineBytes = allocatedByCurrentThread(threads, m::toMultilineString);
                assertTrue(multilineBytes < 2.25 * multiline.length() * bytesPerChar,
                        shape + " toMultilineString allocated " + multilineBytes + " bytes for " + multiline.length() + " chars of " + bytesPerChar + " bytes");
            }
        }
    }

    /** Measures the bytes per character of a large {@link StringBuilder}, which depend on the JVM's string coding. */
    private static double builderBytesPerChar(final com.sun.management.ThreadMXBean threads) {
        final int capacity = 1 << 20;
        // Kept reachable, so the allocation cannot be optimized away.
        final StringBuilder[] kept = new StringBuilder[1];
        final long bytes = allocatedByCurrentThread(threads, () -> kept[0] = new StringBuilder(capacity));
        assertEquals(capacity, kept[0].capacity());
        return Math.round(bytes / (double) capacity);
    }
}
