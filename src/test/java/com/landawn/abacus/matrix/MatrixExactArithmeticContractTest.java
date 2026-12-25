package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Cross-type contract suite for exact integer matrix arithmetic, exact matrix multiplication, vector packing,
 * parallel exact band scheduling, failure propagation, and bounded-memory / heap-limited execution.
 */
class MatrixExactArithmeticContractTest extends MatrixTestSupport {

    private static final ParallelMode[] EXPLICIT_MODES = { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON };
    private static final ParallelMode[] PARALLEL_MODES = { ParallelMode.AUTO, ParallelMode.FORCE_ON };

    private static final BigInteger INT_MIN = BigInteger.valueOf(Integer.MIN_VALUE);
    private static final BigInteger INT_MAX = BigInteger.valueOf(Integer.MAX_VALUE);
    private static final BigInteger LONG_MIN = BigInteger.valueOf(Long.MIN_VALUE);
    private static final BigInteger LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE);

    /**
     * The most scratch the workers of a parallel exact product make in all: one chunk of at most 28 bytes a column each,
     * one worker per processor.
     */
    private static final long WORKER_SCRATCH_BUDGET = (long) Runtime.getRuntime().availableProcessors() * Matrices.MATRIX_MULTIPLY_EXACT_CHUNK_WIDTH * 28;

    private static final int WIDE_WIDTH = 2 * Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH + 3;

    private static <T> T under(final ParallelMode mode, final Supplier<T> supplier) {
        return Matrices.callWithParallelMode(mode, supplier::get);
    }

    private static com.sun.management.ThreadMXBean allocationBeanOrNull() {
        final java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();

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

    public static final class ShortProduct {
        public static void main(final String[] args) {
            final int inner = 2_070_000;
            final ShortMatrix left = ShortMatrix.empty().resize(16, inner);
            final ShortMatrix right = ShortMatrix.empty().resize(inner, 1);
            left.set(15, inner - 1, (short) 2);
            right.set(inner - 1, 0, (short) 3);
            System.out.println(left.matrixMultiplyExact(right).get(15, 0));
        }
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

        for (final ParallelMode mode : EXPLICIT_MODES) {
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

        for (final ParallelMode mode : EXPLICIT_MODES) {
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

        for (final ParallelMode mode : EXPLICIT_MODES) {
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
     * Checks an overflow's message. The int and long types overflow through the JDK's {@code Math.addExact} and
     * {@code Math.subtractExact} ("integer overflow", "long overflow"), and once compiled code has thrown from them often,
     * HotSpot throws its preallocated exception, which has no message ({@code -XX:+OmitStackTraceInFastThrow}, the
     * default), so for those a missing message is accepted.
     */
    private static void assertOverflowMessage(final String expected, final ArithmeticException actual, final String label) {
        if (actual.getMessage() == null && ("integer overflow".equals(expected) || "long overflow".equals(expected))) {
            return;
        }

        assertEquals(expected, actual.getMessage(), label);
    }

    @Nested
    class ElementwiseExactOperationsTests {

        /** Wide enough that the window holds only four rows. */
        private static final int WINDOW_TEST_COLUMNS = 1 << 16;

        /**
         * Shapes that the scheduler splits each of its three ways: blocks of several narrow rows, one-row blocks, and rows wide
         * enough to be split into column bands that share the row.
         */
        private static final int[][] SPLIT_SHAPES = { { 50_000, 3 }, { 600, 700 }, { 200, 5_000 }, { 3, 200_000 }, { 1, 1 } };

        private static void checkFailure(final Object[] result, final BiConsumer<Integer, AtomicBoolean> block) {
            final AtomicBoolean failed = new AtomicBoolean();
            assertThrows(ArithmeticException.class, () -> block.accept(0, failed));
            assertTrue(failed.get(), result.getClass().getTypeName());
            block.accept(1, failed);
            assertNull(result[1]);
        }

        private static long budget(final int elementBytes) {
            return (long) (Matrices.MATRIX_MULTIPLY_EXACT_WINDOW_CELLS + WINDOW_TEST_COLUMNS) * elementBytes + (1 << 20);
        }

        private static int rowsDwarfingTheBudget(final int elementBytes) {
            return (int) (8 * budget(elementBytes) / ((long) WINDOW_TEST_COLUMNS * elementBytes)) + 1;
        }

        private static void assertEarlyOverflowAllocatesAboutAWindow(final String label, final int elementBytes, final long resultBytes,
                final String expectedMessage, final Supplier<?> operation) {
            final long budget = budget(elementBytes);
            assertTrue(resultBytes >= 8 * budget, label + ": the result must dwarf the budget for the test to mean anything");

            for (final ParallelMode mode : PARALLEL_MODES) {
                // Warm up so that class loading and compilation are not counted.
                assertThrows(ArithmeticException.class, () -> under(mode, operation), label);

                final ArithmeticException[] thrown = new ArithmeticException[1];
                final long[] allocated = allocatedBy(() -> thrown[0] = assertThrows(ArithmeticException.class, () -> under(mode, operation), label));

                assertOverflowMessage(expectedMessage, thrown[0], label + " under " + mode);

                if (allocated != null) {
                    assertTrue(allocated[0] < budget, label + " under " + mode + " allocated " + allocated[0] + " bytes; at most " + budget + " expected");

                    // Cell (0, 0) is checked before allocating the result table. Overflow at (0, 1) instead
                    // so that the allocation checks below still exercise the parallel workers.
                    if (mode == ParallelMode.FORCE_ON && parallelWorkersAvailable()) {
                        assertTrue(allocated[1] > 0, label + ": expected positive worker allocations confirming parallel execution");
                    }
                }
            }
        }

        @ParameterizedTest
        @ValueSource(booleans = { false, true })
        void overflowStopsSubsequentBlocks(final boolean subtract) {
            // Subtraction fails on the first cell, addition after the row has been allocated.
            final byte[][] bytes = { { Byte.MIN_VALUE, Byte.MAX_VALUE }, { 1, 1 } };
            final byte[][] byteResult = new byte[2][];
            checkFailure(byteResult, (i, failed) -> ByteMatrix.addOrSubtractExactBlock(bytes, new byte[][] { { 1, 1 }, { 1, 1 } }, subtract, byteResult, 2, i,
                    i + 1, 0, 2, failed));

            final char[][] chars = { { Character.MIN_VALUE, Character.MAX_VALUE }, { 1, 1 } };
            final char[][] charResult = new char[2][];
            checkFailure(charResult, (i, failed) -> CharMatrix.addOrSubtractExactBlock(chars, new char[][] { { 1, 1 }, { 1, 1 } }, subtract, charResult, 2, i,
                    i + 1, 0, 2, failed));

            final short[][] shorts = { { Short.MIN_VALUE, Short.MAX_VALUE }, { 1, 1 } };
            final short[][] shortResult = new short[2][];
            checkFailure(shortResult, (i, failed) -> ShortMatrix.addOrSubtractExactBlock(shorts, new short[][] { { 1, 1 }, { 1, 1 } }, subtract, shortResult, 2,
                    i, i + 1, 0, 2, failed));

            final int[][] ints = { { Integer.MIN_VALUE, Integer.MAX_VALUE }, { 1, 1 } };
            final int[][] intResult = new int[2][];
            checkFailure(intResult,
                    (i, failed) -> IntMatrix.addOrSubtractExactBlock(ints, new int[][] { { 1, 1 }, { 1, 1 } }, subtract, intResult, 2, i, i + 1, 0, 2, failed));

            final long[][] longs = { { Long.MIN_VALUE, Long.MAX_VALUE }, { 1, 1 } };
            final long[][] longResult = new long[2][];
            checkFailure(longResult, (i, failed) -> LongMatrix.addOrSubtractExactBlock(longs, new long[][] { { 1, 1 }, { 1, 1 } }, subtract, longResult, 2, i,
                    i + 1, 0, 2, failed));
        }

        @Test
        void failedCancellationCheckSignalsFailureAndPreservesCause() {
            final AtomicBoolean failed = new AtomicBoolean();
            final IllegalStateException cause = new IllegalStateException();
            final int[][] input = { { 1 } };
            final int[][] result = new int[1][];

            assertSame(cause, assertThrows(IllegalStateException.class,
                    () -> IntMatrix.addOrSubtractExactBlock(input, input, false, result, 1, 0, 1, 0, 1, failed, () -> {
                        throw cause;
                    })));
            assertTrue(failed.get());
            assertNull(result[0]);
        }

        @Test
        void emptyColumnBandsDoNotReadFirstCellOrAllocateRows() {
            final AtomicBoolean failed = new AtomicBoolean();
            final byte[][] bytes = { { 1 } };
            final short[][] shorts = { { 1 } };
            final char[][] chars = { { 1 } };
            final int[][] ints = { { 1 } };
            final long[][] longs = { { 1 } };

            for (final boolean subtract : new boolean[] { false, true }) {
                // A zero-width slice can start at a valid column or at the exclusive end.
                for (int col = 0; col <= 1; col++) {
                    final byte[][] byteRows = new byte[1][];
                    final short[][] shortRows = new short[1][];
                    final char[][] charRows = new char[1][];
                    final int[][] intRows = new int[1][];
                    final long[][] longRows = new long[1][];

                    ByteMatrix.addOrSubtractExactBlock(bytes, bytes, subtract, byteRows, 1, 0, 1, col, col, failed);
                    ShortMatrix.addOrSubtractExactBlock(shorts, shorts, subtract, shortRows, 1, 0, 1, col, col, failed);
                    CharMatrix.addOrSubtractExactBlock(chars, chars, subtract, charRows, 1, 0, 1, col, col, failed);
                    IntMatrix.addOrSubtractExactBlock(ints, ints, subtract, intRows, 1, 0, 1, col, col, failed);
                    LongMatrix.addOrSubtractExactBlock(longs, longs, subtract, longRows, 1, 0, 1, col, col, failed);

                    assertNull(byteRows[0]);
                    assertNull(shortRows[0]);
                    assertNull(charRows[0]);
                    assertNull(intRows[0]);
                    assertNull(longRows[0]);
                }
            }
        }

        @Test
        void firstOverflowInTallExactArithmeticSkipsOuterResultTable() {
            final int rows = 1 << 16;
            final ByteMatrix bytes = ByteMatrix.empty().resize(rows, 1);
            final ShortMatrix shorts = ShortMatrix.empty().resize(rows, 1);
            final CharMatrix chars = CharMatrix.empty().resize(rows, 1);
            final LongMatrix longs = LongMatrix.empty().resize(rows, 1);
            bytes.set(0, 0, Byte.MAX_VALUE);
            shorts.set(0, 0, Short.MAX_VALUE);
            chars.set(0, 0, Character.MAX_VALUE);
            longs.set(0, 0, Long.MAX_VALUE);
            final IntMatrix left = IntMatrix.empty().resize(rows, 1);
            final IntMatrix right = IntMatrix.empty().resize(rows, 1);
            left.set(0, 0, Integer.MAX_VALUE);
            right.set(0, 0, -1);
            final ByteMatrix negativeBytes = ByteMatrix.wrap(new byte[] { -1 }).resize(rows, 1);
            final ShortMatrix negativeShorts = ShortMatrix.wrap(new short[] { -1 }).resize(rows, 1);
            final LongMatrix negativeLongs = LongMatrix.wrap(new long[] { -1 }).resize(rows, 1);
            final CharMatrix zeros = CharMatrix.empty().resize(rows, 1);
            final Runnable check = () -> {
                assertThrows(ArithmeticException.class, () -> bytes.addExact(bytes));
                assertThrows(ArithmeticException.class, () -> shorts.addExact(shorts));
                assertThrows(ArithmeticException.class, () -> chars.addExact(chars));
                assertThrows(ArithmeticException.class, () -> longs.addExact(longs));
                assertThrows(ArithmeticException.class, () -> left.addExact(left));
                assertThrows(ArithmeticException.class, () -> bytes.subtractExact(negativeBytes));
                assertThrows(ArithmeticException.class, () -> shorts.subtractExact(negativeShorts));
                assertThrows(ArithmeticException.class, () -> zeros.subtractExact(chars));
                assertThrows(ArithmeticException.class, () -> longs.subtractExact(negativeLongs));
                assertThrows(ArithmeticException.class, () -> left.subtractExact(right));
            };

            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.setParallelMode(mode);
                check.run();
                final long[] allocated = allocatedBy(check);
                if (allocated != null) {
                    // One outer table alone needs at least four bytes per row.
                    assertTrue(allocated[0] < rows * 4L, () -> mode + " allocated " + allocated[0] + " bytes");
                }
            }
            assertEquals(Integer.MAX_VALUE, left.get(0, 0));
            assertEquals(-1, right.get(0, 0));
        }

        @Test
        void earlyOverflowInExactByteSumOrDifferenceAllocatesAboutAWindowOfRows() {
            final int rows = rowsDwarfingTheBudget(Byte.BYTES);
            final byte[][] data = new byte[rows][WINDOW_TEST_COLUMNS];
            final byte[][] otherData = data.clone();
            otherData[0] = new byte[WINDOW_TEST_COLUMNS];
            otherData[0][1] = 1;
            final ByteMatrix left = ByteMatrix.wrap(data);
            final ByteMatrix right = ByteMatrix.wrap(otherData);
            final long resultBytes = (long) rows * WINDOW_TEST_COLUMNS;

            data[0][1] = Byte.MAX_VALUE;
            assertEarlyOverflowAllocatesAboutAWindow("byte addExact", Byte.BYTES, resultBytes, "byte overflow: 128", () -> left.addExact(right));
            data[0][1] = Byte.MIN_VALUE;
            assertEarlyOverflowAllocatesAboutAWindow("byte subtractExact", Byte.BYTES, resultBytes, "byte overflow: -129", () -> left.subtractExact(right));
        }

        @Test
        void earlyOverflowInExactShortSumOrDifferenceAllocatesAboutAWindowOfRows() {
            final int rows = rowsDwarfingTheBudget(Short.BYTES);
            final short[][] data = new short[rows][WINDOW_TEST_COLUMNS];
            final short[][] otherData = data.clone();
            otherData[0] = new short[WINDOW_TEST_COLUMNS];
            otherData[0][1] = 1;
            final ShortMatrix left = ShortMatrix.wrap(data);
            final ShortMatrix right = ShortMatrix.wrap(otherData);
            final long resultBytes = (long) rows * WINDOW_TEST_COLUMNS * Short.BYTES;

            data[0][1] = Short.MAX_VALUE;
            assertEarlyOverflowAllocatesAboutAWindow("short addExact", Short.BYTES, resultBytes, "short overflow: 32768", () -> left.addExact(right));
            data[0][1] = Short.MIN_VALUE;
            assertEarlyOverflowAllocatesAboutAWindow("short subtractExact", Short.BYTES, resultBytes, "short overflow: -32769",
                    () -> left.subtractExact(right));
        }

        @Test
        void earlyOverflowInExactCharSumOrDifferenceAllocatesAboutAWindowOfRows() {
            final int rows = rowsDwarfingTheBudget(Character.BYTES);
            final char[][] data = new char[rows][WINDOW_TEST_COLUMNS];
            final char[][] otherData = data.clone();
            otherData[0] = new char[WINDOW_TEST_COLUMNS];
            otherData[0][1] = 1;
            final CharMatrix left = CharMatrix.wrap(data);
            final CharMatrix right = CharMatrix.wrap(otherData);
            final long resultBytes = (long) rows * WINDOW_TEST_COLUMNS * Character.BYTES;

            data[0][1] = Character.MAX_VALUE;
            assertEarlyOverflowAllocatesAboutAWindow("char addExact", Character.BYTES, resultBytes, "char overflow: 65535 + 1 = 65536",
                    () -> left.addExact(right));
            data[0][1] = 0;
            assertEarlyOverflowAllocatesAboutAWindow("char subtractExact", Character.BYTES, resultBytes, "char underflow: 0 - 1 = -1",
                    () -> left.subtractExact(right));
        }

        @Test
        void earlyOverflowInExactIntSumOrDifferenceAllocatesAboutAWindowOfRows() {
            final int rows = rowsDwarfingTheBudget(Integer.BYTES);
            final int[][] data = new int[rows][WINDOW_TEST_COLUMNS];
            final int[][] otherData = data.clone();
            otherData[0] = new int[WINDOW_TEST_COLUMNS];
            otherData[0][1] = 1;
            final IntMatrix left = IntMatrix.wrap(data);
            final IntMatrix right = IntMatrix.wrap(otherData);
            final long resultBytes = (long) rows * WINDOW_TEST_COLUMNS * Integer.BYTES;

            data[0][1] = Integer.MAX_VALUE;
            assertEarlyOverflowAllocatesAboutAWindow("int addExact", Integer.BYTES, resultBytes, "integer overflow", () -> left.addExact(right));
            data[0][1] = Integer.MIN_VALUE;
            assertEarlyOverflowAllocatesAboutAWindow("int subtractExact", Integer.BYTES, resultBytes, "integer overflow", () -> left.subtractExact(right));
        }

        @Test
        void earlyOverflowInExactLongSumOrDifferenceAllocatesAboutAWindowOfRows() {
            final int rows = rowsDwarfingTheBudget(Long.BYTES);
            final long[][] data = new long[rows][WINDOW_TEST_COLUMNS];
            final long[][] otherData = data.clone();
            otherData[0] = new long[WINDOW_TEST_COLUMNS];
            otherData[0][1] = 1;
            final LongMatrix left = LongMatrix.wrap(data);
            final LongMatrix right = LongMatrix.wrap(otherData);
            final long resultBytes = (long) rows * WINDOW_TEST_COLUMNS * Long.BYTES;

            data[0][1] = Long.MAX_VALUE;
            assertEarlyOverflowAllocatesAboutAWindow("long addExact", Long.BYTES, resultBytes, "long overflow", () -> left.addExact(right));
            data[0][1] = Long.MIN_VALUE;
            assertEarlyOverflowAllocatesAboutAWindow("long subtractExact", Long.BYTES, resultBytes, "long overflow", () -> left.subtractExact(right));
        }

        @Test
        void parallelExactSumsAndDifferencesMatchSequentialResultForEverySplit() {
            final Random rnd = new Random(3131);

            for (final int[] shape : SPLIT_SHAPES) {
                final int rows = shape[0];
                final int columns = shape[1];
                final byte[][] b1 = new byte[rows][columns];
                final byte[][] b2 = new byte[rows][columns];
                final short[][] s1 = new short[rows][columns];
                final short[][] s2 = new short[rows][columns];
                final char[][] c1 = new char[rows][columns];
                final char[][] c2 = new char[rows][columns];
                final int[][] i1 = new int[rows][columns];
                final int[][] i2 = new int[rows][columns];
                final long[][] l1 = new long[rows][columns];
                final long[][] l2 = new long[rows][columns];

                for (int i = 0; i < rows; i++) {
                    for (int j = 0; j < columns; j++) {
                        b1[i][j] = (byte) (rnd.nextInt(127) - 63);
                        b2[i][j] = (byte) (rnd.nextInt(127) - 63);
                        s1[i][j] = (short) (rnd.nextInt(32_767) - 16_383);
                        s2[i][j] = (short) (rnd.nextInt(32_767) - 16_383);
                        // c1 >= c2 and c1 + c2 < 65536, so neither the sum nor the difference leaves the char range.
                        c2[i][j] = (char) rnd.nextInt(16_000);
                        c1[i][j] = (char) (c2[i][j] + rnd.nextInt(16_000));
                        i1[i][j] = rnd.nextInt() >> 1;
                        i2[i][j] = rnd.nextInt() >> 1;
                        l1[i][j] = rnd.nextLong() >> 1;
                        l2[i][j] = rnd.nextLong() >> 1;
                    }
                }

                final ByteMatrix bl = ByteMatrix.wrap(b1), br = ByteMatrix.wrap(b2);
                final ShortMatrix sl = ShortMatrix.wrap(s1), sr = ShortMatrix.wrap(s2);
                final CharMatrix cl = CharMatrix.wrap(c1), cr = CharMatrix.wrap(c2);
                final IntMatrix il = IntMatrix.wrap(i1), ir = IntMatrix.wrap(i2);
                final LongMatrix ll = LongMatrix.wrap(l1), lr = LongMatrix.wrap(l2);
                final String shapeLabel = rows + " x " + columns;

                for (final ParallelMode mode : PARALLEL_MODES) {
                    final String label = shapeLabel + " under " + mode;
                    assertEquals(bl.add(br), under(mode, () -> bl.addExact(br)), "byte addExact " + label);
                    assertEquals(bl.subtract(br), under(mode, () -> bl.subtractExact(br)), "byte subtractExact " + label);
                    assertEquals(sl.add(sr), under(mode, () -> sl.addExact(sr)), "short addExact " + label);
                    assertEquals(sl.subtract(sr), under(mode, () -> sl.subtractExact(sr)), "short subtractExact " + label);
                    assertEquals(cl.add(cr), under(mode, () -> cl.addExact(cr)), "char addExact " + label);
                    assertEquals(cl.subtract(cr), under(mode, () -> cl.subtractExact(cr)), "char subtractExact " + label);
                    assertEquals(il.add(ir), under(mode, () -> il.addExact(ir)), "int addExact " + label);
                    assertEquals(il.subtract(ir), under(mode, () -> il.subtractExact(ir)), "int subtractExact " + label);
                    assertEquals(ll.add(lr), under(mode, () -> ll.addExact(lr)), "long addExact " + label);
                    assertEquals(ll.subtract(lr), under(mode, () -> ll.subtractExact(lr)), "long subtractExact " + label);
                }
            }
        }

        @Test
        void parallelExactSumReportsOverflowInRowSharedByColumnBands() {
            // A 3 x 200000 sum splits each row into column bands; only the last cell of the last row overflows.
            final int columns = 200_000;
            final long[][] data = new long[3][columns];
            data[2][columns - 1] = Long.MAX_VALUE;
            final LongMatrix left = LongMatrix.wrap(data);
            final LongMatrix right = LongMatrix.wrap(new long[][] { new long[columns], new long[columns], new long[columns] });
            right.set(2, columns - 1, 1L);

            for (final ParallelMode mode : PARALLEL_MODES) {
                final ArithmeticException e = assertThrows(ArithmeticException.class, () -> under(mode, () -> left.addExact(right)), mode.toString());
                assertOverflowMessage("long overflow", e, mode.toString());
            }
        }

        private static BooleanSupplier cancelOnCheck(final AtomicBoolean flag, final int triggerCheck) {
            final AtomicInteger checks = new AtomicInteger();
            return () -> {
                if (checks.incrementAndGet() >= triggerCheck) {
                    flag.set(true);
                }
                return flag.get();
            };
        }

        @Test
        void exactAddSubMultiChunkCancellationAndNearMaxValueBoundaryArithmetic() throws Exception {
            // 1. Multi-chunk execution (> 2 * 16,384 cols within a single band) for BOTH add and subtract across all 5 integral classes.
            final int cols = 40_000;
            final AtomicBoolean active = new AtomicBoolean(false);

            final byte[][] bL = new byte[1][cols];
            final byte[][] bR = new byte[1][cols];
            Arrays.fill(bL[0], (byte) 5);
            Arrays.fill(bR[0], (byte) 2);
            final byte[][] bAddOut = new byte[1][];
            final byte[][] bSubOut = new byte[1][];
            ByteMatrix.addOrSubtractExactBlock(bL, bR, false, bAddOut, cols, 0, 1, 0, cols, active);
            ByteMatrix.addOrSubtractExactBlock(bL, bR, true, bSubOut, cols, 0, 1, 0, cols, active);
            assertEquals((byte) 7, bAddOut[0][cols - 1]);
            assertEquals((byte) 3, bSubOut[0][cols - 1]);

            final char[][] cL = new char[1][cols];
            final char[][] cR = new char[1][cols];
            Arrays.fill(cL[0], (char) 10);
            Arrays.fill(cR[0], (char) 3);
            final char[][] cAddOut = new char[1][];
            final char[][] cSubOut = new char[1][];
            CharMatrix.addOrSubtractExactBlock(cL, cR, false, cAddOut, cols, 0, 1, 0, cols, active);
            CharMatrix.addOrSubtractExactBlock(cL, cR, true, cSubOut, cols, 0, 1, 0, cols, active);
            assertEquals((char) 13, cAddOut[0][cols - 1]);
            assertEquals((char) 7, cSubOut[0][cols - 1]);

            final short[][] sL = new short[1][cols];
            final short[][] sR = new short[1][cols];
            Arrays.fill(sL[0], (short) 20);
            Arrays.fill(sR[0], (short) 6);
            final short[][] sAddOut = new short[1][];
            final short[][] sSubOut = new short[1][];
            ShortMatrix.addOrSubtractExactBlock(sL, sR, false, sAddOut, cols, 0, 1, 0, cols, active);
            ShortMatrix.addOrSubtractExactBlock(sL, sR, true, sSubOut, cols, 0, 1, 0, cols, active);
            assertEquals((short) 26, sAddOut[0][cols - 1]);
            assertEquals((short) 14, sSubOut[0][cols - 1]);

            final int[][] iL = new int[1][cols];
            final int[][] iR = new int[1][cols];
            Arrays.fill(iL[0], 30);
            Arrays.fill(iR[0], 11);
            final int[][] iAddOut = new int[1][];
            final int[][] iSubOut = new int[1][];
            IntMatrix.addOrSubtractExactBlock(iL, iR, false, iAddOut, cols, 0, 1, 0, cols, active);
            IntMatrix.addOrSubtractExactBlock(iL, iR, true, iSubOut, cols, 0, 1, 0, cols, active);
            assertEquals(41, iAddOut[0][cols - 1]);
            assertEquals(19, iSubOut[0][cols - 1]);

            final long[][] lL = new long[1][cols];
            final long[][] lR = new long[1][cols];
            Arrays.fill(lL[0], 50L);
            Arrays.fill(lR[0], 17L);
            final long[][] lAddOut = new long[1][];
            final long[][] lSubOut = new long[1][];
            LongMatrix.addOrSubtractExactBlock(lL, lR, false, lAddOut, cols, 0, 1, 0, cols, active);
            LongMatrix.addOrSubtractExactBlock(lL, lR, true, lSubOut, cols, 0, 1, 0, cols, active);
            assertEquals(67L, lAddOut[0][cols - 1]);
            assertEquals(33L, lSubOut[0][cols - 1]);

            // 2. Deterministic (timing-independent, race-free) cancellation verification across all 5 integral matrix
            // classes and both add/subtract paths. Exercises: pre-entry cancellation, cancellation after 1 chunk,
            // after 2 chunks, before the final partial chunk (after 3 chunks), nonzero fromColumnIndex, exact preservation
            // of every computed cell before the boundary, zero writes after the boundary, and normal completion.
            final int cancelChunk = 16_384;
            final int bandSpan = 60_000; // 1 initial cell + 3 full chunks (49,152) + 1 partial chunk (10,847)
            final int totalCols = 65_000;
            final int offsetFromCol = 3_000;
            final int offsetToCol = offsetFromCol + bandSpan;

            final AtomicBoolean preCancelled = new AtomicBoolean(true);
            for (final boolean subtract : new boolean[] { false, true }) {
                final byte[][] bPreOut = new byte[1][];
                ByteMatrix.addOrSubtractExactBlock(bL, bR, subtract, bPreOut, cols, 0, 1, 0, cols, preCancelled);
                assertNull(bPreOut[0]);

                final char[][] cPreOut = new char[1][];
                CharMatrix.addOrSubtractExactBlock(cL, cR, subtract, cPreOut, cols, 0, 1, 0, cols, preCancelled);
                assertNull(cPreOut[0]);

                final short[][] sPreOut = new short[1][];
                ShortMatrix.addOrSubtractExactBlock(sL, sR, subtract, sPreOut, cols, 0, 1, 0, cols, preCancelled);
                assertNull(sPreOut[0]);

                final int[][] iPreOut = new int[1][];
                IntMatrix.addOrSubtractExactBlock(iL, iR, subtract, iPreOut, cols, 0, 1, 0, cols, preCancelled);
                assertNull(iPreOut[0]);

                final long[][] lPreOut = new long[1][];
                LongMatrix.addOrSubtractExactBlock(lL, lR, subtract, lPreOut, cols, 0, 1, 0, cols, preCancelled);
                assertNull(lPreOut[0]);
            }

            // ByteMatrix deterministic chunk cancellation (add & subtract)
            {
                final byte[][] left = new byte[1][totalCols];
                final byte[][] right = new byte[1][totalCols];
                for (int j = 0; j < totalCols; j++) {
                    left[0][j] = (byte) ((j % 7) + 10);
                    right[0][j] = (byte) ((j % 5) + 1);
                }
                for (final boolean subtract : new boolean[] { false, true }) {
                    for (final int completedChunks : new int[] { 0, 1, 2, 3, -1 }) {
                        final byte[][] out = new byte[1][];
                        final AtomicBoolean flag = new AtomicBoolean(false);
                        final BooleanSupplier supplier = completedChunks < 0 ? flag::get : cancelOnCheck(flag, completedChunks + 1);
                        ByteMatrix.addOrSubtractExactBlock(left, right, subtract, out, bandSpan, 0, 1, 0, bandSpan, flag, supplier);
                        if (completedChunks == 0) {
                            assertNull(out[0]);
                        } else {
                            final int writtenEnd = completedChunks < 0 ? bandSpan : 1 + completedChunks * cancelChunk;
                            for (int j = 0; j < writtenEnd; j++) {
                                final byte expected = (byte) (subtract ? left[0][j] - right[0][j] : left[0][j] + right[0][j]);
                                assertEquals(expected, out[0][j]);
                            }
                            for (int j = writtenEnd; j < bandSpan; j++) {
                                assertEquals((byte) 0, out[0][j]);
                            }
                        }
                    }
                    // Nonzero starting column with cancellation after 1 completed chunk
                    final byte[][] offOut = new byte[1][];
                    final AtomicBoolean offFlag = new AtomicBoolean(false);
                    ByteMatrix.addOrSubtractExactBlock(left, right, subtract, offOut, totalCols, 0, 1, offsetFromCol, offsetToCol, offFlag,
                            cancelOnCheck(offFlag, 2));
                    final int writtenEnd = offsetFromCol + 1 + cancelChunk;
                    for (int j = 0; j < offsetFromCol; j++) {
                        assertEquals((byte) 0, offOut[0][j]);
                    }
                    for (int j = offsetFromCol; j < writtenEnd; j++) {
                        final byte expected = (byte) (subtract ? left[0][j] - right[0][j] : left[0][j] + right[0][j]);
                        assertEquals(expected, offOut[0][j]);
                    }
                    for (int j = writtenEnd; j < totalCols; j++) {
                        assertEquals((byte) 0, offOut[0][j]);
                    }
                }
            }

            // CharMatrix deterministic chunk cancellation (add & subtract)
            {
                final char[][] left = new char[1][totalCols];
                final char[][] right = new char[1][totalCols];
                for (int j = 0; j < totalCols; j++) {
                    left[0][j] = (char) ((j % 7) + 20);
                    right[0][j] = (char) ((j % 5) + 1);
                }
                for (final boolean subtract : new boolean[] { false, true }) {
                    for (final int completedChunks : new int[] { 0, 1, 2, 3, -1 }) {
                        final char[][] out = new char[1][];
                        final AtomicBoolean flag = new AtomicBoolean(false);
                        final BooleanSupplier supplier = completedChunks < 0 ? flag::get : cancelOnCheck(flag, completedChunks + 1);
                        CharMatrix.addOrSubtractExactBlock(left, right, subtract, out, bandSpan, 0, 1, 0, bandSpan, flag, supplier);
                        if (completedChunks == 0) {
                            assertNull(out[0]);
                        } else {
                            final int writtenEnd = completedChunks < 0 ? bandSpan : 1 + completedChunks * cancelChunk;
                            for (int j = 0; j < writtenEnd; j++) {
                                final char expected = (char) (subtract ? left[0][j] - right[0][j] : left[0][j] + right[0][j]);
                                assertEquals(expected, out[0][j]);
                            }
                            for (int j = writtenEnd; j < bandSpan; j++) {
                                assertEquals((char) 0, out[0][j]);
                            }
                        }
                    }
                    final char[][] offOut = new char[1][];
                    final AtomicBoolean offFlag = new AtomicBoolean(false);
                    CharMatrix.addOrSubtractExactBlock(left, right, subtract, offOut, totalCols, 0, 1, offsetFromCol, offsetToCol, offFlag,
                            cancelOnCheck(offFlag, 2));
                    final int writtenEnd = offsetFromCol + 1 + cancelChunk;
                    for (int j = 0; j < offsetFromCol; j++) {
                        assertEquals((char) 0, offOut[0][j]);
                    }
                    for (int j = offsetFromCol; j < writtenEnd; j++) {
                        final char expected = (char) (subtract ? left[0][j] - right[0][j] : left[0][j] + right[0][j]);
                        assertEquals(expected, offOut[0][j]);
                    }
                    for (int j = writtenEnd; j < totalCols; j++) {
                        assertEquals((char) 0, offOut[0][j]);
                    }
                }
            }

            // ShortMatrix deterministic chunk cancellation (add & subtract)
            {
                final short[][] left = new short[1][totalCols];
                final short[][] right = new short[1][totalCols];
                for (int j = 0; j < totalCols; j++) {
                    left[0][j] = (short) ((j % 7) + 30);
                    right[0][j] = (short) ((j % 5) + 1);
                }
                for (final boolean subtract : new boolean[] { false, true }) {
                    for (final int completedChunks : new int[] { 0, 1, 2, 3, -1 }) {
                        final short[][] out = new short[1][];
                        final AtomicBoolean flag = new AtomicBoolean(false);
                        final BooleanSupplier supplier = completedChunks < 0 ? flag::get : cancelOnCheck(flag, completedChunks + 1);
                        ShortMatrix.addOrSubtractExactBlock(left, right, subtract, out, bandSpan, 0, 1, 0, bandSpan, flag, supplier);
                        if (completedChunks == 0) {
                            assertNull(out[0]);
                        } else {
                            final int writtenEnd = completedChunks < 0 ? bandSpan : 1 + completedChunks * cancelChunk;
                            for (int j = 0; j < writtenEnd; j++) {
                                final short expected = (short) (subtract ? left[0][j] - right[0][j] : left[0][j] + right[0][j]);
                                assertEquals(expected, out[0][j]);
                            }
                            for (int j = writtenEnd; j < bandSpan; j++) {
                                assertEquals((short) 0, out[0][j]);
                            }
                        }
                    }
                    final short[][] offOut = new short[1][];
                    final AtomicBoolean offFlag = new AtomicBoolean(false);
                    ShortMatrix.addOrSubtractExactBlock(left, right, subtract, offOut, totalCols, 0, 1, offsetFromCol, offsetToCol, offFlag,
                            cancelOnCheck(offFlag, 2));
                    final int writtenEnd = offsetFromCol + 1 + cancelChunk;
                    for (int j = 0; j < offsetFromCol; j++) {
                        assertEquals((short) 0, offOut[0][j]);
                    }
                    for (int j = offsetFromCol; j < writtenEnd; j++) {
                        final short expected = (short) (subtract ? left[0][j] - right[0][j] : left[0][j] + right[0][j]);
                        assertEquals(expected, offOut[0][j]);
                    }
                    for (int j = writtenEnd; j < totalCols; j++) {
                        assertEquals((short) 0, offOut[0][j]);
                    }
                }
            }

            // IntMatrix deterministic chunk cancellation (add & subtract)
            {
                final int[][] left = new int[1][totalCols];
                final int[][] right = new int[1][totalCols];
                for (int j = 0; j < totalCols; j++) {
                    left[0][j] = (j % 7) + 40;
                    right[0][j] = (j % 5) + 1;
                }
                for (final boolean subtract : new boolean[] { false, true }) {
                    for (final int completedChunks : new int[] { 0, 1, 2, 3, -1 }) {
                        final int[][] out = new int[1][];
                        final AtomicBoolean flag = new AtomicBoolean(false);
                        final BooleanSupplier supplier = completedChunks < 0 ? flag::get : cancelOnCheck(flag, completedChunks + 1);
                        IntMatrix.addOrSubtractExactBlock(left, right, subtract, out, bandSpan, 0, 1, 0, bandSpan, flag, supplier);
                        if (completedChunks == 0) {
                            assertNull(out[0]);
                        } else {
                            final int writtenEnd = completedChunks < 0 ? bandSpan : 1 + completedChunks * cancelChunk;
                            for (int j = 0; j < writtenEnd; j++) {
                                final int expected = subtract ? left[0][j] - right[0][j] : left[0][j] + right[0][j];
                                assertEquals(expected, out[0][j]);
                            }
                            for (int j = writtenEnd; j < bandSpan; j++) {
                                assertEquals(0, out[0][j]);
                            }
                        }
                    }
                    final int[][] offOut = new int[1][];
                    final AtomicBoolean offFlag = new AtomicBoolean(false);
                    IntMatrix.addOrSubtractExactBlock(left, right, subtract, offOut, totalCols, 0, 1, offsetFromCol, offsetToCol, offFlag,
                            cancelOnCheck(offFlag, 2));
                    final int writtenEnd = offsetFromCol + 1 + cancelChunk;
                    for (int j = 0; j < offsetFromCol; j++) {
                        assertEquals(0, offOut[0][j]);
                    }
                    for (int j = offsetFromCol; j < writtenEnd; j++) {
                        final int expected = subtract ? left[0][j] - right[0][j] : left[0][j] + right[0][j];
                        assertEquals(expected, offOut[0][j]);
                    }
                    for (int j = writtenEnd; j < totalCols; j++) {
                        assertEquals(0, offOut[0][j]);
                    }
                }
            }

            // LongMatrix deterministic chunk cancellation (add & subtract)
            {
                final long[][] left = new long[1][totalCols];
                final long[][] right = new long[1][totalCols];
                for (int j = 0; j < totalCols; j++) {
                    left[0][j] = (j % 7) + 50L;
                    right[0][j] = (j % 5) + 1L;
                }
                for (final boolean subtract : new boolean[] { false, true }) {
                    for (final int completedChunks : new int[] { 0, 1, 2, 3, -1 }) {
                        final long[][] out = new long[1][];
                        final AtomicBoolean flag = new AtomicBoolean(false);
                        final BooleanSupplier supplier = completedChunks < 0 ? flag::get : cancelOnCheck(flag, completedChunks + 1);
                        LongMatrix.addOrSubtractExactBlock(left, right, subtract, out, bandSpan, 0, 1, 0, bandSpan, flag, supplier);
                        if (completedChunks == 0) {
                            assertNull(out[0]);
                        } else {
                            final int writtenEnd = completedChunks < 0 ? bandSpan : 1 + completedChunks * cancelChunk;
                            for (int j = 0; j < writtenEnd; j++) {
                                final long expected = subtract ? left[0][j] - right[0][j] : left[0][j] + right[0][j];
                                assertEquals(expected, out[0][j]);
                            }
                            for (int j = writtenEnd; j < bandSpan; j++) {
                                assertEquals(0L, out[0][j]);
                            }
                        }
                    }
                    final long[][] offOut = new long[1][];
                    final AtomicBoolean offFlag = new AtomicBoolean(false);
                    LongMatrix.addOrSubtractExactBlock(left, right, subtract, offOut, totalCols, 0, 1, offsetFromCol, offsetToCol, offFlag,
                            cancelOnCheck(offFlag, 2));
                    final int writtenEnd = offsetFromCol + 1 + cancelChunk;
                    for (int j = 0; j < offsetFromCol; j++) {
                        assertEquals(0L, offOut[0][j]);
                    }
                    for (int j = offsetFromCol; j < writtenEnd; j++) {
                        final long expected = subtract ? left[0][j] - right[0][j] : left[0][j] + right[0][j];
                        assertEquals(expected, offOut[0][j]);
                    }
                    for (int j = writtenEnd; j < totalCols; j++) {
                        assertEquals(0L, offOut[0][j]);
                    }
                }
            }

            // 3. Direct boundary checks on production Matrices.nextChunkEnd (shared by all 6 checkChunk/cancelChunk loops
            // and all 6 packed matrix-vector loops) near Integer.MAX_VALUE, plus end-to-end verification through
            // Matrices.forEachBlockInParallel(1, Integer.MAX_VALUE - 8, ...).
            assertEquals(4096, Matrices.nextChunkEnd(0, Integer.MAX_VALUE, 4096));
            assertEquals(Integer.MAX_VALUE - 1, Matrices.nextChunkEnd(Integer.MAX_VALUE - 4097, Integer.MAX_VALUE, 4096));
            assertEquals(Integer.MAX_VALUE, Matrices.nextChunkEnd(Integer.MAX_VALUE - 4096, Integer.MAX_VALUE, 4096));
            assertEquals(Integer.MAX_VALUE, Matrices.nextChunkEnd(Integer.MAX_VALUE - 4095, Integer.MAX_VALUE, 4096));
            assertEquals(Integer.MAX_VALUE, Matrices.nextChunkEnd(Integer.MAX_VALUE - 1, Integer.MAX_VALUE, 16384));

            final int nearMaxCols = Integer.MAX_VALUE - 8;
            for (final int chunk : new int[] { 4096, 16384 }) {
                final AtomicLong totalCovered = new AtomicLong();
                Matrices.forEachBlockInParallel(1, nearMaxCols, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    assertEquals(0, fromRow);
                    assertEquals(1, toRow);
                    long bandSum = 0L;
                    for (int j0 = fromCol; j0 < toCol;) {
                        final int jEnd = Matrices.nextChunkEnd(j0, toCol, chunk);
                        assertTrue(j0 >= 0 && jEnd > j0 && jEnd <= toCol, "Overflow in chunk bounds: j0=" + j0 + ", jEnd=" + jEnd);
                        bandSum += (long) jEnd - j0;
                        j0 = jEnd;
                    }
                    totalCovered.addAndGet(bandSum);
                });
                assertEquals(nearMaxCols, totalCovered.get());
            }

            // 4. Packed matrix-vector chunk progression using production Matrices.nextChunkEnd near Integer.MAX_VALUE:
            // verifies the tail iterations terminate cleanly at k0 == innerCount with zero int wraparound.
            for (final int packSize : new int[] { 2048, 4096 }) {
                for (final int innerCount : new int[] { Integer.MAX_VALUE, Integer.MAX_VALUE - 1, Integer.MAX_VALUE - 100 }) {
                    final int start = innerCount - 3 * packSize - 7;
                    long processed = 0L;
                    int k0 = start;
                    while (k0 < innerCount) {
                        final int kEnd = Matrices.nextChunkEnd(k0, innerCount, packSize);
                        final int len = kEnd - k0;
                        assertTrue(len > 0 && len <= packSize);
                        assertTrue(k0 >= 0 && kEnd > k0 && kEnd <= innerCount);
                        processed += len;
                        k0 = kEnd;
                    }
                    assertEquals(innerCount, k0);
                    assertEquals((long) innerCount - start, processed);
                }
            }
        }
    }

    @Nested
    class MatrixMultiplyExactOverflowAndCancellationTests {

        private static final int BANDED_ROWS = 3;
        private static final int BANDED_COLUMNS = 300;
        private static final int WHOLE_ROW_ROWS = Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT + 3;
        private static final int WHOLE_ROW_COLUMNS = 40;
        private static final int SECOND_CHUNK_COLUMN = Matrices.MATRIX_MULTIPLY_EXACT_CHUNK_WIDTH + 5;

        @FunctionalInterface
        private interface CellValue {
            long at(int row, int column);
        }

        private static int secondChunkColumn(final int columns) {
            return Math.min(SECOND_CHUNK_COLUMN, columns - 1);
        }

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

        private static void assertProductCells(final String label, final Supplier<Object[]> product, final CellValue expected) {
            for (final ParallelMode mode : EXPLICIT_MODES) {
                final Object[] rows = under(mode, product);

                for (int i = 0; i < rows.length; i++) {
                    final Object row = rows[i];
                    final int columnCount = Array.getLength(row);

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
            for (final ParallelMode mode : EXPLICIT_MODES) {
                final ArithmeticException e = assertThrows(ArithmeticException.class, () -> under(mode, product), label + " under " + mode);
                assertTrue(e.getMessage().startsWith(expectedFailure), label + " under " + mode + ": " + e.getMessage());
            }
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

        @Test
        void parallelExactKernelsComputeWideAndTallResults() {
            final Random random = new Random(17);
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

        private void assertCancellingIntCells(final Random random, final int rows, final int columns) {
            final String at = rows + " x " + columns;
            final int[][][] ops = cancellingIntOperands(random, rows, columns, -1, -1);
            final CellValue cells = (i, j) -> (long) ops[0][i][5] * ops[1][5][j];
            assertProductCells("int, cancelling " + at, () -> IntMatrix.wrap(ops[0]).matrixMultiplyExact(IntMatrix.wrap(ops[1])).a, cells);
            assertProductCells("int widened, cancelling " + at, () -> IntMatrix.wrap(ops[0]).matrixMultiplyWidenedExact(IntMatrix.wrap(ops[1])).a, cells);
        }

        private void assertNarrowingIntCells(final Random random, final int rows, final int columns) {
            final String at = rows + " x " + columns;
            final int column = secondChunkColumn(columns);
            final int[][][] ops = cancellingIntOperands(random, rows, columns, column, -1);
            assertProductFails("int, int overflow in second chunk " + at, "integer overflow",
                    () -> IntMatrix.wrap(ops[0]).matrixMultiplyExact(IntMatrix.wrap(ops[1])).a);
            assertProductCells("int widened, 2^31 in second chunk " + at, () -> IntMatrix.wrap(ops[0]).matrixMultiplyWidenedExact(IntMatrix.wrap(ops[1])).a,
                    (i, j) -> j == column ? 1L << 31 : (long) ops[0][i][5] * ops[1][5][j]);
        }

        private void assertLongOverflowIntCells(final Random random, final int rows, final int columns) {
            final String at = rows + " x " + columns;
            final int[][][] ops = cancellingIntOperands(random, rows, columns, 0, columns - 1);
            assertProductFails("int, long overflow in last band " + at, "long overflow",
                    () -> IntMatrix.wrap(ops[0]).matrixMultiplyExact(IntMatrix.wrap(ops[1])).a);
            assertProductFails("int widened, long overflow in last band " + at, "long overflow",
                    () -> IntMatrix.wrap(ops[0]).matrixMultiplyWidenedExact(IntMatrix.wrap(ops[1])).a);
        }

        private void assertFitsInLongIntCells(final Random random, final int rows, final int columns) {
            final String at = rows + " x " + columns;
            final int[][][] ops = fitsInLongIntOperands(random, rows, columns, -1);
            assertProductCells("int, fits in long " + at, () -> IntMatrix.wrap(ops[0]).matrixMultiplyExact(IntMatrix.wrap(ops[1])).a,
                    (i, j) -> (long) ops[0][i][2] * ops[1][2][j] + (long) ops[0][i][3] * ops[1][3][j]);

            final int[][][] narrow = fitsInLongIntOperands(random, rows, columns, secondChunkColumn(columns));
            assertProductFails("int, fits in long, int overflow in second chunk " + at, "integer overflow",
                    () -> IntMatrix.wrap(narrow[0]).matrixMultiplyExact(IntMatrix.wrap(narrow[1])).a);
        }

        private void assertLongCells(final Random random, final int rows, final int columns) {
            final String at = rows + " x " + columns;
            final long[][][] ops = cancellingLongOperands(random, rows, columns, -1);
            assertProductCells("long, cancelling " + at, () -> LongMatrix.wrap(ops[0]).matrixMultiplyExact(LongMatrix.wrap(ops[1])).a,
                    (i, j) -> ops[0][i][2] * ops[1][2][j]);

            final long[][][] overflowing = cancellingLongOperands(random, rows, columns, secondChunkColumn(columns));
            assertProductFails("long, long overflow in second chunk " + at, "long overflow",
                    () -> LongMatrix.wrap(overflowing[0]).matrixMultiplyExact(LongMatrix.wrap(overflowing[1])).a);
        }

        private void assertCharCells(final Random random, final int rows, final int columns) {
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

            for (int k = 0; k < 3; k++) {
                right[k][columns - 1] = (char) 60_000;
            }

            left[rows - 1][0] = 2;
            assertProductFails("char, overflow in last band " + at, "char overflow", () -> CharMatrix.wrap(left).matrixMultiplyExact(CharMatrix.wrap(right)).a);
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

                for (final ParallelMode mode : EXPLICIT_MODES) {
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

            for (final ParallelMode mode : EXPLICIT_MODES) {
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

        @Test
        void parallelExactProductsWithRowsOfZeroLeftValuesMatchSequentialProduct() {
            // Rows 1 and 4 have only zero left values, so the band kernels skip them; the rows are wide enough to be split into
            // column bands that share their result row.
            final Random rnd = new Random(3_132);
            final int rows = 6;
            final int inner = 3;
            final int columns = 40_000;
            final byte[][] bl = new byte[rows][inner];
            final short[][] sl = new short[rows][inner];
            final char[][] cl = new char[rows][inner];
            final int[][] il = new int[rows][inner];
            final byte[][] br = new byte[inner][columns];
            final short[][] sr = new short[inner][columns];
            final char[][] cr = new char[inner][columns];
            final int[][] ir = new int[inner][columns];

            for (int i = 0; i < rows; i++) {
                if (i == 1 || i == 4) {
                    continue;
                }

                for (int k = 0; k < inner; k++) {
                    bl[i][k] = (byte) (rnd.nextInt(5) - 2);
                    sl[i][k] = (short) (rnd.nextInt(201) - 100);
                    cl[i][k] = (char) rnd.nextInt(10);
                    il[i][k] = rnd.nextInt(7) - 3;
                }

                il[i][inner - 1] = 50_000;
            }

            for (int k = 0; k < inner; k++) {
                for (int j = 0; j < columns; j++) {
                    br[k][j] = (byte) (rnd.nextInt(21) - 10);
                    sr[k][j] = (short) (rnd.nextInt(201) - 100);
                    cr[k][j] = (char) rnd.nextInt(100);
                    ir[k][j] = k == 0 ? -50_000 : rnd.nextInt(7) - 3;
                }
            }

            final ByteMatrix byteLeft = ByteMatrix.wrap(bl), byteRight = ByteMatrix.wrap(br);
            final ShortMatrix shortLeft = ShortMatrix.wrap(sl), shortRight = ShortMatrix.wrap(sr);
            final CharMatrix charLeft = CharMatrix.wrap(cl), charRight = CharMatrix.wrap(cr);
            final IntMatrix intLeft = IntMatrix.wrap(il), intRight = IntMatrix.wrap(ir);

            final ByteMatrix byteExpected = under(ParallelMode.FORCE_OFF, () -> byteLeft.matrixMultiplyExact(byteRight));
            final ShortMatrix shortExpected = under(ParallelMode.FORCE_OFF, () -> shortLeft.matrixMultiplyExact(shortRight));
            final CharMatrix charExpected = under(ParallelMode.FORCE_OFF, () -> charLeft.matrixMultiplyExact(charRight));
            final IntMatrix intExpected = under(ParallelMode.FORCE_OFF, () -> intLeft.matrixMultiplyExact(intRight));

            assertEquals(byteLeft.matrixMultiplyWidened(byteRight), byteExpected.toLongMatrix());
            assertEquals(intLeft.matrixMultiplyWidened(intRight), intExpected.toLongMatrix());

            for (final ParallelMode mode : PARALLEL_MODES) {
                assertEquals(byteExpected, under(mode, () -> byteLeft.matrixMultiplyExact(byteRight)), "byte under " + mode);
                assertEquals(shortExpected, under(mode, () -> shortLeft.matrixMultiplyExact(shortRight)), "short under " + mode);
                assertEquals(charExpected, under(mode, () -> charLeft.matrixMultiplyExact(charRight)), "char under " + mode);
                assertEquals(intExpected, under(mode, () -> intLeft.matrixMultiplyExact(intRight)), "int under " + mode);
            }

            for (final int zeroRow : new int[] { 1, 4 }) {
                assertTrue(Arrays.equals(new byte[columns], byteExpected.rowView(zeroRow)));
                assertTrue(Arrays.equals(new int[columns], intExpected.rowView(zeroRow)));
            }
        }

        @Test
        void zeroRowsAndGapsSurviveWideProductBlocksAndLastPartialBlock() {
            // Cross the widest column block by one and use different values in the last column.
            final int width = 16_385;
            final ByteMatrix bytes = ByteMatrix.wrap(new byte[][] { { 1, 0, 2 }, { 0, 0, 0 }, { 0, 3, 0 } });
            final ShortMatrix shorts = ShortMatrix.wrap(new short[][] { { 1, 0, 2 }, { 0, 0, 0 }, { 0, 3, 0 } });
            final CharMatrix chars = CharMatrix.wrap(new char[][] { { 1, 0, 2 }, { 0, 0, 0 }, { 0, 3, 0 } });
            final ByteMatrix byteRight = ByteMatrix.empty().resize(3, width);
            final ShortMatrix shortRight = ShortMatrix.empty().resize(3, width);
            final CharMatrix charRight = CharMatrix.empty().resize(3, width);
            final LongMatrix expected = LongMatrix.empty().resize(3, width);
            for (int j = 0; j < width; j++) {
                for (int i = 0; i < 3; i++) {
                    final int value = i * 7 + j % 5;
                    byteRight.set(i, j, (byte) value);
                    shortRight.set(i, j, (short) value);
                    charRight.set(i, j, (char) value);
                }
                expected.set(0, j, 28 + 3 * (j % 5));
                expected.set(2, j, 21 + 3 * (j % 5));
            }

            assertEquals(expected, bytes.matrixMultiply(byteRight).toLongMatrix());
            assertEquals(expected, bytes.matrixMultiplyWidened(byteRight));
            assertEquals(expected, shorts.matrixMultiply(shortRight).toLongMatrix());
            assertEquals(expected, shorts.matrixMultiplyWidened(shortRight));
            assertEquals(expected, chars.matrixMultiply(charRight).toLongMatrix());
            assertEquals(expected, chars.matrixMultiplyWidened(charRight));
            assertEquals(expected, bytes.toLongMatrix().matrixMultiply(byteRight.toLongMatrix()));
        }

        @Test
        void exactProductsDoNotCarryAccumulatorValuesAcrossZeroRow() {
            final CharMatrix chars = CharMatrix.wrap(new char[][] { { 1, 0 }, { 0, 0 }, { 0, 2 } });
            final CharMatrix factors = CharMatrix.wrap(new char[][] { { 5, 6 }, { 7, 8 } });
            assertEquals(CharMatrix.wrap(new char[][] { { 5, 6 }, { 0, 0 }, { 14, 16 } }), chars.matrixMultiplyExact(factors));

            // Both products may exceed int before cancellation, so this uses a long accumulator.
            final IntMatrix ints = IntMatrix.wrap(new int[][] { { 50_000, 50_000 }, { 0, 0 }, { 0, 2 } });
            final IntMatrix right = IntMatrix.wrap(new int[][] { { 50_000, 3 }, { -49_999, 4 } });
            assertEquals(IntMatrix.wrap(new int[][] { { 50_000, 350_000 }, { 0, 0 }, { -99_998, 8 } }), ints.matrixMultiplyExact(right));
        }

        @Test
        void exactRowsSkipLeadingZerosAndRetainCarriesUntilLastTerm() {
            final int[][] ints = new int[3][23];
            final long[][] longs = new long[3][23];
            final int[][] intRight = new int[23][5];
            final long[][] longRight = new long[23][5];

            // Two MIN * MIN terms exceed the signed double-width range. Two MIN * MAX terms and MIN * 2 cancel them.
            for (int k = 17; k < 22; k++) {
                ints[0][k] = ints[2][k] = Integer.MIN_VALUE;
                longs[0][k] = longs[2][k] = Long.MIN_VALUE;
                Arrays.fill(intRight[k], k < 19 ? Integer.MIN_VALUE : k < 21 ? Integer.MAX_VALUE : 2);
                Arrays.fill(longRight[k], k < 19 ? Long.MIN_VALUE : k < 21 ? Long.MAX_VALUE : 2);
            }
            ints[0][22] = 1;
            ints[2][22] = -1;
            longs[0][22] = 1;
            longs[2][22] = -1;
            intRight[22] = new int[] { -5, -1, 0, 2, 9 };
            longRight[22] = new long[] { -5, -1, 0, 2, 9 };

            final IntMatrix expected = IntMatrix.wrap(new int[][] { { -5, -1, 0, 2, 9 }, new int[5], { 5, 1, 0, -2, -9 } });
            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.setParallelMode(mode);
                assertEquals(expected, IntMatrix.wrap(ints).matrixMultiplyExact(IntMatrix.wrap(intRight)));
                assertEquals(expected.toLongMatrix(), IntMatrix.wrap(ints).matrixMultiplyWidenedExact(IntMatrix.wrap(intRight)));
                assertEquals(expected.toLongMatrix(), LongMatrix.wrap(longs).matrixMultiplyExact(LongMatrix.wrap(longRight)));
            }
        }

        @Test
        void exactProductsCheckBothOperandsEvenWhenOneMagnitudeIsExtreme() {
            final IntMatrix square = IntMatrix.wrap(new int[] { 0, Integer.MIN_VALUE }, new int[] { 0, 0 });
            final IntMatrix zeros = IntMatrix.wrap(new int[2][2]);
            final LongMatrix wideZeros = LongMatrix.wrap(new long[2][2]);
            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.runWithParallelMode(mode, () -> {
                    // Both operands can be the same array. A large bound does not imply an overflowing dot product.
                    assertEquals(zeros, square.matrixMultiplyExact(square));
                    assertEquals(wideZeros, square.matrixMultiplyWidenedExact(square));
                    assertEquals(zeros, square.matrixMultiplyExact(zeros));
                    assertEquals(wideZeros, square.matrixMultiplyWidenedExact(zeros));
                });
            }
        }

        @Test
        void exactProductsRejectOverflowVisibleOnlyInTopCarryWord() {
            final long min = Long.MIN_VALUE;
            final LongMatrix left = LongMatrix.wrap(new long[] { min, min, min, min, min, 1 });

            // Exercise the scalar, full-row and banded kernels, including a final one-cell chunk.
            for (final int width : new int[] { 1, 2, Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH + 1 }) {
                final long[][] rows = new long[6][width];
                final LongMatrix right = LongMatrix.wrap(rows);
                final int last = width - 1;
                for (final boolean negative : new boolean[] { false, true }) {
                    // Four MIN * MIN terms give 2^128. Four MIN * MAX terms plus MIN * 4
                    // give -2^128. Subtracting one leaves all lower 128 bits set.
                    for (int k = 0; k < 4; k++) {
                        rows[k][last] = negative ? Long.MAX_VALUE : min;
                    }
                    rows[4][last] = negative ? 4 : 0;
                    rows[5][last] = negative ? -1 : 0;

                    assertEquals(negative ? -1L : 0L, left.matrixMultiply(right).get(0, last));
                    for (final ParallelMode mode : ParallelMode.values()) {
                        Matrices.runWithParallelMode(mode, () -> {
                            assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right));
                        });
                    }
                }
            }
        }

        @Test
        void zeroRowsAndLeadingZerosDoNotDisturbWideCarryAccumulation() {
            final int width = Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH + 3;
            final int[][] rhs = new int[4][width];
            Arrays.fill(rhs[0], Integer.MIN_VALUE);
            Arrays.fill(rhs[1], Integer.MAX_VALUE);
            Arrays.fill(rhs[2], -Integer.MAX_VALUE);
            Arrays.fill(rhs[3], 19);
            final IntMatrix ints = IntMatrix.wrap(new int[4], new int[] { 0, Integer.MIN_VALUE, Integer.MIN_VALUE, 1 }, new int[4]);
            final LongMatrix longs = LongMatrix.wrap(new long[4], new long[] { 0, Long.MIN_VALUE, Long.MIN_VALUE, 1 }, new long[4]);
            final IntMatrix right = IntMatrix.wrap(rhs);
            final LongMatrix expected = LongMatrix.wrap(new long[3][width]);
            Arrays.fill(expected.rowView(1), 19);

            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.runWithParallelMode(mode, () -> {
                    assertEquals(expected.toIntMatrix(), ints.matrixMultiplyExact(right));
                    assertEquals(expected, ints.matrixMultiplyWidenedExact(right));
                    assertEquals(expected, longs.matrixMultiplyExact(right.toLongMatrix()));
                });
            }
        }

        @Test
        void tallProductsAcceptFirstCellCancellationAndKeepLastRow() {
            final int last = (1 << 17) - 1;
            final ByteMatrix bytes = ByteMatrix.newBlankResult(last + 1, 3);
            final ShortMatrix shorts = ShortMatrix.newBlankResult(last + 1, 3);
            final IntMatrix ints = IntMatrix.newBlankResult(last + 1, 3);
            final LongMatrix longs = LongMatrix.newBlankResult(last + 1, 3);
            bytes.set(0, 1, Byte.MAX_VALUE);
            bytes.set(0, 2, (byte) -Byte.MAX_VALUE);
            shorts.set(0, 1, Short.MAX_VALUE);
            shorts.set(0, 2, (short) -Short.MAX_VALUE);
            ints.set(0, 1, Integer.MAX_VALUE);
            ints.set(0, 2, -Integer.MAX_VALUE);
            longs.set(0, 1, Long.MAX_VALUE);
            longs.set(0, 2, -Long.MAX_VALUE);
            bytes.set(last, 0, (byte) -5);
            shorts.set(last, 0, (short) -5);
            ints.set(last, 0, -5);
            longs.set(last, 0, -5L);
            final ByteMatrix byteRight = ByteMatrix.wrap(new byte[][] { { 1, -1 }, { 2, 1 }, { 2, 0 } });
            final ShortMatrix shortRight = ShortMatrix.wrap(new short[][] { { 1, -1 }, { 2, 1 }, { 2, 0 } });
            final IntMatrix intRight = byteRight.toIntMatrix();
            final LongMatrix longRight = byteRight.toLongMatrix();

            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.runWithParallelMode(mode, () -> {
                    final ByteMatrix byteProduct = bytes.matrixMultiplyExact(byteRight);
                    final ShortMatrix shortProduct = shorts.matrixMultiplyExact(shortRight);
                    final IntMatrix intProduct = ints.matrixMultiplyExact(intRight);
                    final LongMatrix longProduct = longs.matrixMultiplyExact(longRight);
                    assertArrayEquals(new byte[] { 0, Byte.MAX_VALUE }, byteProduct.rowView(0));
                    assertArrayEquals(new short[] { 0, Short.MAX_VALUE }, shortProduct.rowView(0));
                    assertArrayEquals(new int[] { 0, Integer.MAX_VALUE }, intProduct.rowView(0));
                    assertArrayEquals(new long[] { 0, Long.MAX_VALUE }, longProduct.rowView(0));
                    assertArrayEquals(new byte[] { -5, 5 }, byteProduct.rowView(last));
                    assertArrayEquals(new short[] { -5, 5 }, shortProduct.rowView(last));
                    assertArrayEquals(new int[] { -5, 5 }, intProduct.rowView(last));
                    assertArrayEquals(new long[] { -5, 5 }, longProduct.rowView(last));
                });
            }
        }

        @Test
        void tallFirstCellAcceptsCancellationAcrossLongOverflow() {
            final int min = Integer.MIN_VALUE;
            final int max = Integer.MAX_VALUE;
            final int rows = Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH + 1;
            final IntMatrix left = IntMatrix.newBlankResult(rows, 5);
            final IntMatrix right = IntMatrix.wrap(new int[][] { { min }, { min }, { max }, { max }, { 2 } });
            Arrays.fill(left.rowView(0), min);
            left.set(rows - 1, 4, 7);

            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.runWithParallelMode(mode, () -> {
                    // The first two terms sum to 2^63. The other three terms cancel that sum.
                    final IntMatrix exact = left.matrixMultiplyExact(right);
                    final LongMatrix widened = left.matrixMultiplyWidenedExact(right);
                    assertEquals(0, exact.get(0, 0));
                    assertEquals(0L, widened.get(0, 0));
                    assertEquals(14, exact.get(rows - 1, 0));
                    assertEquals(14L, widened.get(rows - 1, 0));
                });
            }
        }

        @Test
        void exactSumsAreIndependentAcrossSparseRowsAndPartialColumnChunks() {
            final int width = Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH + 13;
            final ByteMatrix left = ByteMatrix.wrap(new byte[][] { { 1, 0, 0 }, { 0, 0, 0 }, { 0, -1, 0 }, { 0, 0, 1 }, { 2, 1, -1 } });
            final ByteMatrix right = ByteMatrix.newBlankResult(3, width);

            for (int j = 0; j < width; j++) {
                right.set(0, j, (byte) (j % 23));
                right.set(1, j, (byte) (j % 17 - 11));
                right.set(2, j, (byte) (j % 37 - 19));
            }

            final IntMatrix expected = left.toIntMatrix().matrixMultiply(right.toIntMatrix());
            final ShortMatrix shorts = ShortMatrix.wrap(new short[][] { { 1, 0, 0 }, { 0, 0, 0 }, { 0, -1, 0 }, { 0, 0, 1 }, { 2, 1, -1 } });
            final ShortMatrix shortRight = ShortMatrix.newBlankResult(3, width);

            for (int i = 0; i < 3; i++) {
                for (int j = 0; j < width; j++) {
                    shortRight.set(i, j, right.get(i, j));
                }
            }

            final IntMatrix ints = left.toIntMatrix();
            final IntMatrix intRight = right.toIntMatrix();
            // A large negative value on each side forces the checked long accumulator, in distinct inner positions.
            ints.set(0, 0, -50_000);
            intRight.set(2, width - 1, -50_000);
            final IntMatrix intExpected = ints.matrixMultiply(intRight);

            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.runWithParallelMode(mode, () -> {
                    assertEquals(expected, left.matrixMultiplyExact(right).toIntMatrix());
                    assertEquals(expected, shorts.matrixMultiplyExact(shortRight).toIntMatrix());
                    assertEquals(intExpected, ints.matrixMultiplyExact(intRight));
                });
            }
        }

        @Test
        void exactCarryBuffersHandleCancellationThenNegativeZeroAndPositiveRows() {
            final int min = Integer.MIN_VALUE;
            final int max = Integer.MAX_VALUE;
            final IntMatrix left = IntMatrix
                    .wrap(new int[][] { { min, min, min, min, min, 0 }, { 0, 0, 0, 0, 0, -1 }, { 0, 0, 0, 0, 0, 0 }, { 0, 0, 0, 0, 0, 1 } });
            final LongMatrix longLeft = left.toLongMatrix();
            Arrays.fill(longLeft.rowView(0), 0, 5, Long.MIN_VALUE);

            for (final int width : new int[] { 7, Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH + 3 }) {
                final IntMatrix right = IntMatrix.newBlankResult(6, width);
                final IntMatrix expected = IntMatrix.newBlankResult(4, width);
                for (int j = 0; j < width; j++) {
                    if (j % 2 == 0) {
                        right.set(0, j, min);
                        right.set(1, j, min);
                        right.set(2, j, max);
                        right.set(3, j, max);
                        right.set(4, j, 2);
                    }
                    right.set(5, j, j);
                    expected.set(1, j, -j);
                    expected.set(3, j, j);
                }

                final LongMatrix longRight = right.toLongMatrix();
                for (int j = 0; j < width; j += 2) {
                    // The first two products in row zero now sum to 2^127, then cancel exactly.
                    longRight.set(0, j, Long.MIN_VALUE);
                    longRight.set(1, j, Long.MIN_VALUE);
                    longRight.set(2, j, Long.MAX_VALUE);
                    longRight.set(3, j, Long.MAX_VALUE);
                }

                final LongMatrix longExpected = expected.toLongMatrix();
                for (final ParallelMode mode : ParallelMode.values()) {
                    Matrices.runWithParallelMode(mode, () -> {
                        assertEquals(expected, left.matrixMultiplyExact(right));
                        assertEquals(longExpected, left.matrixMultiplyWidenedExact(right));
                        assertEquals(longExpected, longLeft.matrixMultiplyExact(longRight));
                    });
                }
            }
        }

        @Test
        void exactProductsKeepCancellationAcrossFullChunksAndPartialTail() {
            final int min = Integer.MIN_VALUE;
            final int[][] rhs = new int[6][WIDE_WIDTH];
            final long[][] longRhs = new long[3][WIDE_WIDTH];
            final int[] expected = new int[WIDE_WIDTH];
            final long[] expectedLong = new long[WIDE_WIDTH];

            for (int j = 0; j < WIDE_WIDTH; j++) {
                // The first two products total 2^63. The next three cancel that total exactly.
                rhs[0][j] = rhs[1][j] = min;
                rhs[2][j] = rhs[3][j] = Integer.MAX_VALUE;
                rhs[4][j] = 2;
                rhs[5][j] = expected[j] = j - 5;
                longRhs[0][j] = j + 2;
                longRhs[1][j] = -longRhs[0][j];
                longRhs[2][j] = expectedLong[j] = j - 5;
            }

            final IntMatrix left = IntMatrix.wrap(new int[] { min, min, min, min, min, 1 }, new int[] { 0, 0, 0, 0, 0, 1 });
            final IntMatrix right = IntMatrix.wrap(rhs);
            final IntMatrix product = left.matrixMultiplyExact(right);
            final LongMatrix widened = left.matrixMultiplyWidenedExact(right);
            final LongMatrix longs = LongMatrix.wrap(new long[] { Long.MAX_VALUE, Long.MAX_VALUE, 1 }, new long[] { 0, 0, 1 })
                    .matrixMultiplyExact(LongMatrix.wrap(longRhs));
            for (int i = 0; i < 2; i++) {
                assertArrayEquals(expected, product.rowView(i));
                assertArrayEquals(expectedLong, widened.rowView(i));
                assertArrayEquals(expectedLong, longs.rowView(i));
            }

            rhs[4][0] = 0; // The first cell now overflows int.
            rhs[2][WIDE_WIDTH - 1] = rhs[3][WIDE_WIDTH - 1] = rhs[4][WIDE_WIDTH - 1] = 0;
            assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right)).getMessage());
        }

        @Test
        void carryFreeKernelChecksLastChunk() {
            final int[][] ints = new int[2][WIDE_WIDTH];
            Arrays.fill(ints[0], Integer.MAX_VALUE);
            Arrays.fill(ints[1], -Integer.MAX_VALUE);
            final IntMatrix left = IntMatrix.wrap(new int[] { 2, 2 });
            final IntMatrix right = IntMatrix.wrap(ints);
            assertArrayEquals(new int[WIDE_WIDTH], left.matrixMultiplyExact(right).rowView(0));
            ints[1][WIDE_WIDTH - 1] = 0;
            assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right));
        }

        @Test
        void wideSmallIntegralProductsCheckCompletedSumsInLastPartialChunk() {
            // An inner dimension of one would take the outer-product shortcut and never use a chunk.
            final ByteMatrix bytes = ByteMatrix.wrap(new byte[] { 2, 2 }, new byte[] { 0, 0 });
            final ShortMatrix shorts = ShortMatrix.wrap(new short[] { 2, 2 }, new short[] { 0, 0 });
            final CharMatrix chars = CharMatrix.wrap(new char[] { 2, 1 }, new char[] { 0, 0 });
            final ByteMatrix byteRows = ByteMatrix.wrap(new byte[2][WIDE_WIDTH]);
            final ShortMatrix shortRows = ShortMatrix.wrap(new short[2][WIDE_WIDTH]);
            final CharMatrix charRows = CharMatrix.wrap(new char[2][WIDE_WIDTH]);
            Arrays.fill(byteRows.rowView(0), Byte.MAX_VALUE);
            Arrays.fill(shortRows.rowView(0), Short.MAX_VALUE);
            Arrays.fill(charRows.rowView(0), (char) 32767);
            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.runWithParallelMode(mode, () -> {
                    Arrays.fill(byteRows.rowView(1), Byte.MIN_VALUE);
                    Arrays.fill(shortRows.rowView(1), Short.MIN_VALUE);
                    Arrays.fill(charRows.rowView(1), (char) 1);
                    final ByteMatrix byteResult = bytes.matrixMultiplyExact(byteRows);
                    final ShortMatrix shortResult = shorts.matrixMultiplyExact(shortRows);
                    final CharMatrix charResult = chars.matrixMultiplyExact(charRows);
                    for (final int j : new int[] { 0, Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH - 1, Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH,
                            WIDE_WIDTH - 1 }) {
                        assertEquals(-2, byteResult.get(0, j));
                        assertEquals(-2, shortResult.get(0, j));
                        assertEquals(Character.MAX_VALUE, charResult.get(0, j));
                        assertEquals(0, byteResult.get(1, j));
                        assertEquals(0, shortResult.get(1, j));
                        assertEquals(0, charResult.get(1, j));
                    }

                    byteRows.set(1, WIDE_WIDTH - 1, (byte) 0);
                    shortRows.set(1, WIDE_WIDTH - 1, (short) 0);
                    charRows.set(1, WIDE_WIDTH - 1, (char) 2);
                    assertEquals("byte overflow: 254", assertThrows(ArithmeticException.class, () -> bytes.matrixMultiplyExact(byteRows)).getMessage());
                    assertEquals("short overflow: 65534", assertThrows(ArithmeticException.class, () -> shorts.matrixMultiplyExact(shortRows)).getMessage());
                    assertEquals("char overflow: 65536", assertThrows(ArithmeticException.class, () -> chars.matrixMultiplyExact(charRows)).getMessage());
                });
            }
        }

        @Test
        void integerWidenedExactAndZeroInnerMultiplyPathsMatchReferenceInBothModes() {
            final ByteMatrix b1 = ByteMatrix.wrap(new byte[][] { { 120, 0, -120 }, { 0, 50, 0 } });
            final ByteMatrix b2 = ByteMatrix.wrap(new byte[][] { { 10, 0 }, { 0, 20 }, { -10, 5 } });
            assertEquals(under(ParallelMode.FORCE_OFF, () -> b1.addWidened(b1)), under(ParallelMode.FORCE_ON, () -> b1.addWidened(b1)));
            assertEquals(under(ParallelMode.FORCE_OFF, () -> b1.subtractWidened(b1)), under(ParallelMode.FORCE_ON, () -> b1.subtractWidened(b1)));
            assertEquals(under(ParallelMode.FORCE_OFF, () -> b1.matrixMultiplyWidened(b2)), under(ParallelMode.FORCE_ON, () -> b1.matrixMultiplyWidened(b2)));
            assertThrows(ArithmeticException.class,
                    () -> ByteMatrix.wrap(new byte[][] { { Byte.MAX_VALUE } }).addExact(ByteMatrix.wrap(new byte[][] { { 1 } })));
            assertThrows(ArithmeticException.class,
                    () -> ByteMatrix.wrap(new byte[][] { { Byte.MIN_VALUE } }).subtractExact(ByteMatrix.wrap(new byte[][] { { 1 } })));
            assertEquals(ByteMatrix.wrap(new byte[][] { { 0, 100 }, { 0, 0 } }),
                    ByteMatrix.wrap(new byte[][] { { 100, -100 }, { 0, 0 } }).matrixMultiplyExact(ByteMatrix.wrap(new byte[][] { { 1, 1 }, { 1, 0 } })));

            final ShortMatrix s1 = ShortMatrix.wrap(new short[][] { { 30000, 0 }, { 0, -30000 } });
            assertEquals(under(ParallelMode.FORCE_OFF, () -> s1.addWidened(s1)), under(ParallelMode.FORCE_ON, () -> s1.addWidened(s1)));
            assertEquals(under(ParallelMode.FORCE_OFF, () -> s1.subtractWidened(s1)), under(ParallelMode.FORCE_ON, () -> s1.subtractWidened(s1)));
            assertEquals(under(ParallelMode.FORCE_OFF, () -> s1.matrixMultiplyWidened(s1)), under(ParallelMode.FORCE_ON, () -> s1.matrixMultiplyWidened(s1)));
            assertThrows(ArithmeticException.class,
                    () -> ShortMatrix.wrap(new short[][] { { Short.MAX_VALUE } }).addExact(ShortMatrix.wrap(new short[][] { { 1 } })));
            assertThrows(ArithmeticException.class,
                    () -> ShortMatrix.wrap(new short[][] { { Short.MIN_VALUE } }).subtractExact(ShortMatrix.wrap(new short[][] { { 1 } })));

            final IntMatrix i1 = IntMatrix.wrap(new int[][] { { 1_000_000_000, 0 }, { 0, -1_000_000_000 } });
            assertEquals(under(ParallelMode.FORCE_OFF, () -> i1.addWidened(i1)), under(ParallelMode.FORCE_ON, () -> i1.addWidened(i1)));
            assertEquals(under(ParallelMode.FORCE_OFF, () -> i1.subtractWidened(i1)), under(ParallelMode.FORCE_ON, () -> i1.subtractWidened(i1)));
            assertEquals(under(ParallelMode.FORCE_OFF, () -> i1.matrixMultiplyWidened(i1)), under(ParallelMode.FORCE_ON, () -> i1.matrixMultiplyWidened(i1)));

            // LongMatrix.matrixMultiplyExact all-zero shortcut & self-squaring shortcut.
            final LongMatrix zeros = LongMatrix.wrap(new long[4][5]);
            final LongMatrix extreme = LongMatrix.wrap(new long[][] { { Long.MIN_VALUE, Long.MAX_VALUE }, { 1, -1 }, { 0, 0 }, { 2, 3 }, { -4, 5 } });
            assertEquals(LongMatrix.wrap(new long[4][2]), zeros.matrixMultiplyExact(extreme));
            assertEquals(LongMatrix.wrap(new long[5][4]), LongMatrix.wrap(new long[5][5]).matrixMultiplyExact(LongMatrix.wrap(new long[5][4])));

            final LongMatrix selfSquare = LongMatrix.wrap(new long[][] { { 2, -3 }, { 4, 5 } });
            assertEquals(selfSquare.matrixMultiply(selfSquare), selfSquare.matrixMultiplyExact(selfSquare));

            // M x 0 * 0 x N under FORCE_ON produces M x N zeros across all numeric types.
            final IntMatrix mBy0 = IntMatrix.wrap(new int[3][0]);
            final IntMatrix zeroByN = IntMatrix.empty().resize(0, 4);
            assertEquals(IntMatrix.wrap(new int[3][4]), under(ParallelMode.FORCE_ON, () -> mBy0.matrixMultiply(zeroByN)));
            assertEquals(LongMatrix.wrap(new long[3][4]), under(ParallelMode.FORCE_ON, () -> mBy0.matrixMultiplyWidened(zeroByN)));
        }
    }

    @Nested
    class ExactVectorPackingAndOuterProductTests {

        // Keep the expected limit independent of the implementation so raising it cannot mask a regression.
        private static final int PACK_BYTES = 256 * 1024;

        /** A full copy would allocate at least 256 KiB. Allow for scheduling and exception objects on either path. */
        private static void checkDirectReads(final Runnable check) {
            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.setParallelMode(mode);
                check.run(); // Initialize the workers and load the classes before measuring.
                final long[] allocated = allocatedBy(check);
                if (allocated != null) {
                    assertTrue(allocated[0] < PACK_BYTES, mode + " allocated " + allocated[0] + " bytes");
                }
            }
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

            for (final ParallelMode mode : EXPLICIT_MODES) {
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

        @Test
        void autoRunsOuterProductOfZeroLeftValuesOnCallingThread() {
            final int rows = 128;
            final int columns = 1 << 16;
            final short[] rightRow = new short[columns];
            Arrays.fill(rightRow, (short) 7);
            final ShortMatrix shortLeft = ShortMatrix.wrap(new short[rows][1]);
            final ShortMatrix shortRight = ShortMatrix.wrap(new short[][] { rightRow });
            final byte[] byteRightRow = new byte[columns];
            Arrays.fill(byteRightRow, (byte) 7);
            final ByteMatrix byteLeft = ByteMatrix.wrap(new byte[rows][1]);
            final ByteMatrix byteRight = ByteMatrix.wrap(new byte[][] { byteRightRow });

            // Warm up so that class loading and compilation are not counted.
            under(ParallelMode.AUTO, () -> shortLeft.matrixMultiplyExact(shortRight));
            under(ParallelMode.AUTO, () -> byteLeft.matrixMultiplyExact(byteRight));

            final ShortMatrix[] shortProduct = new ShortMatrix[1];
            final long[] shortAllocated = allocatedBy(() -> shortProduct[0] = under(ParallelMode.AUTO, () -> shortLeft.matrixMultiplyExact(shortRight)));
            final ByteMatrix[] byteProduct = new ByteMatrix[1];
            final long[] byteAllocated = allocatedBy(() -> byteProduct[0] = under(ParallelMode.AUTO, () -> byteLeft.matrixMultiplyExact(byteRight)));

            for (int i = 0; i < rows; i++) {
                assertArrayEquals(new short[columns], shortProduct[0].rowView(i), "short row " + i);
                assertArrayEquals(new byte[columns], byteProduct[0].rowView(i), "byte row " + i);
            }

            if (shortAllocated != null) {
                // A sequential run allocates the whole result on the calling thread; a parallel one, on the workers.
                assertTrue(shortAllocated[1] < (long) rows * columns * Short.BYTES / 2, "short: the workers allocated " + shortAllocated[1] + " bytes");
                assertTrue(byteAllocated[1] < (long) rows * columns / 2, "byte: the workers allocated " + byteAllocated[1] + " bytes");
                assertTrue(shortAllocated[0] - shortAllocated[1] >= (long) rows * columns * Short.BYTES,
                        "short: the calling thread allocated " + (shortAllocated[0] - shortAllocated[1]) + " bytes");
                assertTrue(byteAllocated[0] - byteAllocated[1] >= (long) rows * columns,
                        "byte: the calling thread allocated " + (byteAllocated[0] - byteAllocated[1]) + " bytes");
            }

            // With non-zero left values, the same product still runs, and gives every cell.
            shortLeft.set(5, 0, (short) 3);
            byteLeft.set(5, 0, (byte) 3);

            for (final ParallelMode mode : PARALLEL_MODES) {
                final ShortMatrix product = under(mode, () -> shortLeft.matrixMultiplyExact(shortRight));
                assertEquals((short) 21, product.get(5, columns - 1), mode.toString());
                assertEquals((short) 0, product.get(4, columns - 1), mode.toString());
                assertEquals((byte) 21, under(mode, () -> byteLeft.matrixMultiplyExact(byteRight)).get(5, 0), mode.toString());
            }
        }

        @Test
        void outerProductsCountNonZeroLeftValuesOnlyUnderAutoAndUpToThreshold() {
            final IntMatrix left = IntMatrix.wrap(new int[100_000][1]);
            final AtomicInteger tests = new AtomicInteger();
            final boolean parallel = Matrices.IS_PARALLEL_STREAM_SUPPORTED;

            for (final ParallelMode mode : EXPLICIT_MODES) {
                tests.set(0);
                final boolean decision = under(mode, () -> Matrices.shouldRunOuterProductInParallel(left, 4, i -> {
                    tests.incrementAndGet();
                    return true;
                }));
                assertEquals(mode == ParallelMode.FORCE_ON && parallel, decision, mode.toString());
                assertEquals(0, tests.get(), mode + " must not count");
            }

            // AUTO: 4 result columns reach the threshold after ceil(8192 / 4) = 2048 non-zero left values, and the count stops.
            final int needed = (Matrices.MIN_COUNT_FOR_PARALLEL - 1) / 4 + 1;
            tests.set(0);
            assertEquals(parallel, (boolean) under(ParallelMode.AUTO, () -> Matrices.shouldRunOuterProductInParallel(left, 4, i -> {
                tests.incrementAndGet();
                return true;
            })));
            assertEquals(parallel ? needed : 0, tests.get());

            // AUTO counts only a sample of the leading rows, four times the threshold (and at least 1,024), and extrapolates it.
            final int sample = Math.max(1024, 4 * needed);
            tests.set(0);
            assertEquals(parallel, (boolean) under(ParallelMode.AUTO, () -> Matrices.shouldRunOuterProductInParallel(left, 4, i -> {
                tests.incrementAndGet();
                return i < needed - 1;
            })));
            assertEquals(parallel ? sample : 0, tests.get());

            // A column that is zero but for its first row stays sequential after the sample, however many rows follow.
            final IntMatrix tall = IntMatrix.wrap(new int[2_000_000][1]);
            tests.set(0);
            assertFalse(under(ParallelMode.AUTO, () -> Matrices.shouldRunOuterProductInParallel(tall, 1, i -> {
                tests.incrementAndGet();
                return i == 0;
            })));
            assertEquals(parallel ? Math.max(1024, 4 * Matrices.MIN_COUNT_FOR_PARALLEL) : 0, tests.get());
        }

        @Test
        void longByteColumnIsReadDirectly() {
            final int last = PACK_BYTES / Byte.BYTES;
            final ByteMatrix left = ByteMatrix.empty().resize(16, last + 1);
            final ByteMatrix right = ByteMatrix.empty().resize(last + 1, 1);
            left.set(15, last, (byte) -64);
            right.set(last, 0, (byte) 2);
            checkDirectReads(() -> assertEquals(Byte.MIN_VALUE, left.matrixMultiplyExact(right).get(15, 0)));

            left.set(15, last, (byte) 64);
            checkDirectReads(() -> assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right)));
        }

        @Test
        void longShortColumnIsReadDirectly() {
            final int last = PACK_BYTES / Short.BYTES;
            final ShortMatrix left = ShortMatrix.empty().resize(16, last + 1);
            final ShortMatrix right = ShortMatrix.empty().resize(last + 1, 1);
            left.set(15, last, (short) -16384);
            right.set(last, 0, (short) 2);
            checkDirectReads(() -> assertEquals(Short.MIN_VALUE, left.matrixMultiplyExact(right).get(15, 0)));

            left.set(15, last, (short) 16384);
            checkDirectReads(() -> assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right)));
        }

        @Test
        void longCharColumnIsReadDirectly() {
            final int last = PACK_BYTES / Character.BYTES;
            final CharMatrix left = CharMatrix.empty().resize(16, last + 1);
            final CharMatrix right = CharMatrix.empty().resize(last + 1, 1);
            left.set(15, last, Character.MAX_VALUE);
            right.set(last, 0, (char) 1);
            checkDirectReads(() -> assertEquals(Character.MAX_VALUE, left.matrixMultiplyExact(right).get(15, 0)));

            right.set(last, 0, (char) 2);
            checkDirectReads(() -> assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right)));
        }

        @Test
        void twoIntRowsNeedNoPackedColumnEvenWhenSumMayExceedLong() {
            final int last = PACK_BYTES / Integer.BYTES - 1;
            final IntMatrix left = IntMatrix.empty().resize(2, last + 1);
            final IntMatrix right = IntMatrix.empty().resize(last + 1, 1);
            // The largest factors are in different positions. Their magnitudes require the checked accumulator.
            left.set(0, last, Integer.MIN_VALUE);
            right.set(0, 0, Integer.MIN_VALUE);
            right.set(last, 0, 1);
            checkDirectReads(() -> assertEquals(Integer.MIN_VALUE, left.matrixMultiplyExact(right).get(0, 0)));
            checkDirectReads(() -> assertEquals(Integer.MIN_VALUE, left.matrixMultiplyWidenedExact(right).get(0, 0)));

            // The first completed sum is now 2^63.
            left.set(0, 0, Integer.MIN_VALUE);
            right.set(last, 0, Integer.MIN_VALUE);
            checkDirectReads(() -> assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right)).getMessage()));
            checkDirectReads(
                    () -> assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> left.matrixMultiplyWidenedExact(right)).getMessage()));
        }

        @Test
        void twoIntRowsCancelIndependentlyAndCheckBothLongSumsBeforeNarrowing() {
            final int min = Integer.MIN_VALUE;
            final int max = Integer.MAX_VALUE;
            // Both partial sums reach 2^63, then cancel to the opposite ends of the int range.
            final IntMatrix left = IntMatrix.wrap(new int[][] { { min, min, max, max, 2, min }, { min, min, max, max, 1, -1 } });
            final IntMatrix right = IntMatrix.wrap(new int[][] { { min }, { min }, { min }, { min }, { min }, { 1 } });
            final IntMatrix expected = IntMatrix.wrap(new int[][] { { min }, { max } });
            final IntMatrix overflow = IntMatrix.wrap(new int[][] { { -1, 0 }, { min, min } });
            final IntMatrix factors = IntMatrix.wrap(new int[][] { { min }, { min } });

            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.setParallelMode(mode);
                assertEquals(expected, left.matrixMultiplyExact(right));
                assertEquals(expected.toLongMatrix(), left.matrixMultiplyWidenedExact(right));
                // The first result exceeds only int, but the second exceeds long.
                assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> overflow.matrixMultiplyExact(factors)).getMessage());
            }
        }

        @Test
        void emptyOuterProductDoesNotReadEitherOperand() {
            final IntUnaryOperator unexpected = index -> {
                throw new AssertionError("Read operand at index " + index);
            };
            assertFalse(ByteMatrix.empty().checkOuterProduct(unexpected, unexpected, 1, Byte.MIN_VALUE, Byte.MAX_VALUE));
            assertFalse(ByteMatrix.wrap(new byte[] { 1 }).checkOuterProduct(unexpected, unexpected, 0, Byte.MIN_VALUE, Byte.MAX_VALUE));
        }

        @Test
        void zeroOuterProductPreservesShapeForEitherZeroOperand() {
            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.setParallelMode(mode);
                for (final boolean zeroLeft : new boolean[] { false, true }) {
                    final byte x = (byte) (zeroLeft ? 0 : 127);
                    final byte y = (byte) (zeroLeft ? 127 : 0);
                    final ByteMatrix left = ByteMatrix.wrap(new byte[][] { { x }, { 0 }, { x } });
                    final ByteMatrix right = ByteMatrix.wrap(new byte[] { y, y });
                    final ShortMatrix shortLeft = ShortMatrix.wrap(new short[][] { { x }, { 0 }, { x } });
                    final ShortMatrix shortRight = ShortMatrix.wrap(new short[] { y, y });
                    final CharMatrix charLeft = CharMatrix.wrap(new char[][] { { (char) x }, { 0 }, { (char) x } });
                    final CharMatrix charRight = CharMatrix.wrap(new char[] { (char) y, (char) y });

                    assertEquals(ByteMatrix.empty().resize(3, 2), left.matrixMultiplyExact(right));
                    assertEquals(ShortMatrix.empty().resize(3, 2), shortLeft.matrixMultiplyExact(shortRight));
                    assertEquals(CharMatrix.empty().resize(3, 2), charLeft.matrixMultiplyExact(charRight));
                    assertEquals(IntMatrix.empty().resize(3, 2), left.toIntMatrix().matrixMultiplyExact(right.toIntMatrix()));
                    assertEquals(LongMatrix.empty().resize(3, 2), left.toLongMatrix().matrixMultiplyExact(right.toLongMatrix()));
                }
            }
        }

        @Test
        void singleCellProductsAgreeWithArbitraryPrecisionAcrossWrappingAndWidening() {
            final Random random = new Random(0x1511);
            // After skipping the leading zero third, test a full block and one term on either side.
            final int boundary = 3 * Matrices.DENSE_DOT_PRODUCT_CHUNK / 2;
            final int sparse = 3 * Matrices.SPARSE_DOT_PRODUCT_CHUNK / 2;
            for (final int width : new int[] { 1, 2, 3, 4, 5, 9, 129, sparse - 2, sparse, sparse + 1, boundary - 2, boundary, boundary + 1, 4097 }) {
                final byte[] bytes = new byte[width];
                final byte[][] byteColumn = new byte[width][1];
                final short[] shorts = new short[width];
                final short[][] shortColumn = new short[width][1];
                final int[] ints = new int[width];
                final int[][] intColumn = new int[width][1];
                long byteSum = 0;
                long shortSum = 0;
                BigInteger intSum = BigInteger.ZERO;

                for (int k = width / 3; k < width; k++) {
                    bytes[k] = (byte) random.nextInt();
                    byteColumn[k][0] = (byte) random.nextInt();
                    shorts[k] = (short) random.nextInt();
                    shortColumn[k][0] = (short) random.nextInt();
                    ints[k] = random.nextInt();
                    intColumn[k][0] = random.nextInt();
                    byteSum += bytes[k] * byteColumn[k][0];
                    shortSum += shorts[k] * shortColumn[k][0];
                    intSum = intSum.add(BigInteger.valueOf((long) ints[k] * intColumn[k][0]));
                }

                final ByteMatrix byteLeft = ByteMatrix.wrap(bytes);
                final ByteMatrix byteRight = ByteMatrix.wrap(byteColumn);
                final ShortMatrix shortLeft = ShortMatrix.wrap(shorts);
                final ShortMatrix shortRight = ShortMatrix.wrap(shortColumn);
                final IntMatrix intLeft = IntMatrix.wrap(ints);
                final IntMatrix intRight = IntMatrix.wrap(intColumn);

                for (final ParallelMode mode : ParallelMode.values()) {
                    Matrices.setParallelMode(mode);
                    assertEquals((byte) byteSum, byteLeft.matrixMultiply(byteRight).get(0, 0));
                    assertEquals(byteSum, byteLeft.matrixMultiplyWidened(byteRight).get(0, 0));
                    assertEquals((short) shortSum, shortLeft.matrixMultiply(shortRight).get(0, 0));
                    assertEquals(shortSum, shortLeft.matrixMultiplyWidened(shortRight).get(0, 0));
                    assertEquals(intSum.intValue(), intLeft.matrixMultiply(intRight).get(0, 0));
                    assertEquals(intSum.longValue(), intLeft.matrixMultiplyWidened(intRight).get(0, 0));
                }
            }
        }

        @ParameterizedTest
        @ValueSource(ints = { 1, 4, 64 })
        void sparseDotProductsSkipRightRowsAfterShortRunsOfNonzeroFactors(final int runLength) {
            final int width = 8193; // Beyond the packed-column limit for all three narrow types.
            final byte[] bytes = new byte[width];
            final short[] shorts = new short[width];
            final char[] chars = new char[width];
            final int[] ints = new int[width];
            final byte[][] byteColumn = new byte[width][];
            final short[][] shortColumn = new short[width][];
            final char[][] charColumn = new char[width][];
            final int[][] intColumn = new int[width][];

            // Synthetic internal columns leave the unused rows null so even a single
            // unnecessary dereference is observable without a timing assertion.
            for (final int k : new int[] { 0, width - 1 }) {
                final byte value = (byte) (k == 0 ? 3 : 5);
                bytes[k] = value;
                shorts[k] = value;
                chars[k] = (char) value;
                ints[k] = Integer.MAX_VALUE;
                byteColumn[k] = new byte[] { value };
                shortColumn[k] = new short[] { value };
                charColumn[k] = new char[] { (char) value };
                intColumn[k] = new int[] { value };
            }

            final int block = Matrices.DENSE_DOT_PRODUCT_CHUNK;
            final int[] spikes = runLength == 1 ? new int[0] : new int[] { block, block + block / 2, 2 * block, 3 * block - 1 };
            final int extraTerms = runLength - 1 + spikes.length;
            for (int term = 1; term <= extraTerms; term++) {
                final int k = term < runLength ? term : spikes[term - runLength];
                bytes[k] = 1;
                shorts[k] = 1;
                chars[k] = 1;
                ints[k] = 1;
                byteColumn[k] = new byte[] { 1 };
                shortColumn[k] = new short[] { 1 };
                charColumn[k] = new char[] { 1 };
                intColumn[k] = new int[] { 1 };
            }

            final int sum = 34 + extraTerms;
            assertEquals(sum, ByteMatrix.wrap(bytes, bytes.clone()).matrixMultiplyExact(ByteMatrix.wrapResult(byteColumn, 1)).get(1, 0));
            assertEquals(sum, ShortMatrix.wrap(shorts, shorts.clone()).matrixMultiplyExact(ShortMatrix.wrapResult(shortColumn, 1)).get(1, 0));
            assertEquals(sum, CharMatrix.wrap(chars, chars.clone()).matrixMultiplyExact(CharMatrix.wrapResult(charColumn, 1)).get(1, 0));
            final IntMatrix left = IntMatrix.wrap(ints);
            final IntMatrix right = IntMatrix.wrapResult(intColumn, 1);
            final long wideSum = 8L * Integer.MAX_VALUE + extraTerms;
            assertEquals((int) wideSum, left.matrixMultiply(right).get(0, 0));
            assertEquals(wideSum, left.matrixMultiplyWidened(right).get(0, 0));

            // A fully dense first block must still allow a sparse suffix.
            for (int k = runLength; k < block; k++) {
                intColumn[k] = new int[] { 1 };
            }
            Arrays.fill(ints, 1, block, 1);
            final long expected = wideSum + block - runLength;
            assertEquals((int) expected, left.matrixMultiply(right).get(0, 0));
            assertEquals(expected, left.matrixMultiplyWidened(right).get(0, 0));
        }

        @ParameterizedTest
        @CsvSource({ "0, 1024", "17, 1024", "0, 64", "7, 128", "31, 256", "0, 4096" })
        void periodicSparseDotsSkipZerosBetweenNonzeroEndpoints(final int leadingZeros, final int period) {
            final int width = leadingZeros + 8 * period;
            final byte[] bytes = new byte[width];
            final short[] shorts = new short[width];
            final char[] chars = new char[width];
            final int[] ints = new int[width];
            final byte[][] byteColumn = new byte[width][];
            final short[][] shortColumn = new short[width][];
            final char[][] charColumn = new char[width][];
            final int[][] intColumn = new int[width][];

            for (int first = leadingZeros; first < width; first += period) {
                for (final int k : new int[] { first, first + period - 1 }) {
                    bytes[k] = 1;
                    shorts[k] = 1;
                    chars[k] = 1;
                    ints[k] = 1;
                    byteColumn[k] = new byte[] { 3 };
                    shortColumn[k] = new short[] { 3 };
                    charColumn[k] = new char[] { 3 };
                    intColumn[k] = new int[] { Integer.MAX_VALUE };
                }
            }

            final ByteMatrix byteRight = ByteMatrix.wrapResult(byteColumn, 1);
            final ShortMatrix shortRight = ShortMatrix.wrapResult(shortColumn, 1);
            final CharMatrix charRight = CharMatrix.wrapResult(charColumn, 1);
            assertEquals(48, ByteMatrix.wrap(bytes, bytes.clone()).matrixMultiplyExact(byteRight).get(1, 0));
            assertEquals(48, ShortMatrix.wrap(shorts, shorts.clone()).matrixMultiplyExact(shortRight).get(1, 0));
            assertEquals(48, CharMatrix.wrap(chars, chars.clone()).matrixMultiplyExact(charRight).get(1, 0));
            assertEquals(48, ByteMatrix.wrap(bytes).matrixMultiply(byteRight).get(0, 0));
            assertEquals(48, ShortMatrix.wrap(shorts).matrixMultiply(shortRight).get(0, 0));
            assertEquals(48, CharMatrix.wrap(chars).matrixMultiply(charRight).get(0, 0));
            assertEquals(48, ByteMatrix.wrap(bytes).matrixMultiplyWidened(byteRight).get(0, 0));
            assertEquals(48, ShortMatrix.wrap(shorts).matrixMultiplyWidened(shortRight).get(0, 0));
            assertEquals(48, CharMatrix.wrap(chars).matrixMultiplyWidened(charRight).get(0, 0));
            final IntMatrix left = IntMatrix.wrap(ints);
            final IntMatrix right = IntMatrix.wrapResult(intColumn, 1);
            assertEquals(-16, left.matrixMultiply(right).get(0, 0));
            assertEquals(16L * Integer.MAX_VALUE, left.matrixMultiplyWidened(right).get(0, 0));
        }

        @ParameterizedTest
        @ValueSource(ints = { 7, 15, 31 })
        void denseRunLeavesPartialGroupForSparseLoop(final int tailLength) {
            final int block = Matrices.DENSE_DOT_PRODUCT_CHUNK;
            final int tail = 3 * block;
            final int[] row = new int[tail + tailLength];
            final int[][] column = new int[row.length][];
            long expected = 0;
            for (int k = 0; k < row.length; k++) {
                // An interior gap breaks the dense run. The remaining full groups are dense,
                // but only the ends and midpoint of the last partial group have right rows.
                if ((k >= block + 256 && k < block + 512) || (k > tail && k != tail + tailLength / 2 && k != row.length - 1)) {
                    continue;
                }
                row[k] = k + 1;
                column[k] = new int[] { k + 1 };
                expected += (long) row[k] * column[k][0];
            }

            final IntMatrix left = IntMatrix.wrap(row);
            final IntMatrix right = IntMatrix.wrapResult(column, 1);
            assertEquals((int) expected, left.matrixMultiply(right).get(0, 0));
            assertEquals(expected, left.matrixMultiplyWidened(right).get(0, 0));
        }

        @ParameterizedTest
        @ValueSource(ints = { 0, 1 })
        void denseDotProductsResumeAfterInteriorGap(final int extraTerms) {
            final int block = Matrices.DENSE_DOT_PRODUCT_CHUNK;
            final int width = 4 * block + 1;
            final byte[] bytes = new byte[width];
            final short[] shorts = new short[width];
            final char[] chars = new char[width];
            final int[] ints = new int[width];
            final byte[][] byteColumn = new byte[width][];
            final short[][] shortColumn = new short[width][];
            final char[][] charColumn = new char[width][];
            final int[][] intColumn = new int[width][];

            // Start the gap exactly at the third block or one term later. A dense block
            // and one final term follow. Leave the gap's rows null to detect any reads.
            for (int k = 0; k < width; k++) {
                if (k >= 2 * block + extraTerms && k < 3 * block) {
                    continue;
                }

                bytes[k] = 1;
                shorts[k] = 1;
                chars[k] = 1;
                ints[k] = 1;
                final byte sign = (byte) ((k & 1) == 0 ? 1 : -1);
                byteColumn[k] = new byte[] { sign };
                shortColumn[k] = new short[] { sign };
                charColumn[k] = new char[] { 1 };
                intColumn[k] = new int[] { sign };
            }

            // Each full signed block cancels. The extra terms have even indices.
            final int expected = 1 + extraTerms;
            assertEquals(expected, ByteMatrix.wrap(bytes).matrixMultiplyExact(ByteMatrix.wrapResult(byteColumn, 1)).get(0, 0));
            assertEquals(expected, ShortMatrix.wrap(shorts).matrixMultiplyExact(ShortMatrix.wrapResult(shortColumn, 1)).get(0, 0));
            assertEquals(3 * block + expected, CharMatrix.wrap(chars).matrixMultiplyExact(CharMatrix.wrapResult(charColumn, 1)).get(0, 0));
            final IntMatrix left = IntMatrix.wrap(ints);
            final IntMatrix right = IntMatrix.wrapResult(intColumn, 1);
            assertEquals(expected, left.matrixMultiply(right).get(0, 0));
            assertEquals(expected, left.matrixMultiplyWidened(right).get(0, 0));
        }

        @Test
        void exactVectorsCancelLargeTermsWithOrWithoutReusableColumn() {
            // Two rows leave one direct dot product after the first. Three can reuse a packed column.
            for (final int rows : new int[] { 2, 3 }) {
                for (final int width : new int[] { 2048, 2049, 4096, 4097 }) {
                    final byte[][] bytes = new byte[rows][width];
                    final short[][] shorts = new short[rows][width];
                    final byte[][] byteColumn = new byte[width][1];
                    final short[][] shortColumn = new short[width][1];
                    for (int i = 0; i < rows; i++) {
                        bytes[i][0] = bytes[i][width - 2] = Byte.MAX_VALUE;
                        shorts[i][0] = shorts[i][width - 2] = Short.MAX_VALUE;
                        bytes[i][width - 1] = (byte) (i - 1);
                        shorts[i][width - 1] = (short) (i - 1);
                    }

                    byteColumn[0][0] = Byte.MAX_VALUE;
                    byteColumn[width - 2][0] = -Byte.MAX_VALUE;
                    byteColumn[width - 1][0] = 1;
                    shortColumn[0][0] = Short.MAX_VALUE;
                    shortColumn[width - 2][0] = -Short.MAX_VALUE;
                    shortColumn[width - 1][0] = 1;

                    final ByteMatrix byteResult = ByteMatrix.wrap(bytes).matrixMultiplyExact(ByteMatrix.wrap(byteColumn));
                    final ShortMatrix shortResult = ShortMatrix.wrap(shorts).matrixMultiplyExact(ShortMatrix.wrap(shortColumn));
                    for (int i = 0; i < rows; i++) {
                        assertEquals(i - 1, byteResult.get(i, 0));
                        assertEquals(i - 1, shortResult.get(i, 0));
                    }
                }
            }
        }

        @Test
        void sparseOuterProductsIncludeRowsOutsideAutomaticSample() {
            final int height = 1025;
            // At 32 columns the current AUTO policy samples the first 1,024 rows.
            final int width = 32;
            final ByteMatrix bytes = ByteMatrix.wrap(new byte[height][1]);
            bytes.set(height - 1, 0, (byte) 2);
            final byte[] row = new byte[width];
            row[width - 1] = 3;
            final ByteMatrix right = ByteMatrix.wrap(row);

            Matrices.runWithParallelMode(ParallelMode.AUTO, () -> {
                final LongMatrix result = bytes.matrixMultiplyWidened(right);
                assertEquals(0, result.get(0, width - 1));
                assertEquals(6, result.get(height - 1, width - 1));
            });
        }

        @Test
        void automaticOuterProductsSampleZeroAndNonzeroFactorsForEachIntegralType() {
            final int width = Matrices.MIN_COUNT_FOR_PARALLEL;
            final IntMatrix left = IntMatrix.wrap(new int[] { 0 }, new int[] { 2 });
            final IntMatrix right = IntMatrix.wrap(new int[width]);
            right.set(0, 0, -7);
            right.set(0, width - 1, 9);
            final LongMatrix expected = LongMatrix.wrap(new long[2][width]);
            expected.set(1, 0, -14L);
            expected.set(1, width - 1, 18L);

            // The first factor contributes no work. The second alone meets the AUTO threshold.
            Matrices.runWithParallelMode(ParallelMode.AUTO, () -> {
                assertEquals(expected.toIntMatrix(), left.matrixMultiply(right));
                assertEquals(expected, left.matrixMultiplyWidened(right));
                assertEquals(expected, left.toLongMatrix().matrixMultiply(right.toLongMatrix()));
                final ByteMatrix bytes = ByteMatrix.wrap(new byte[width]);
                bytes.set(0, 0, (byte) -7);
                bytes.set(0, width - 1, (byte) 9);
                assertEquals(expected, ByteMatrix.wrap(new byte[] { 0 }, new byte[] { 2 }).matrixMultiplyWidened(bytes));
                final ShortMatrix shorts = ShortMatrix.wrap(new short[width]);
                shorts.set(0, 0, (short) -7);
                shorts.set(0, width - 1, (short) 9);
                assertEquals(expected, ShortMatrix.wrap(new short[] { 0 }, new short[] { 2 }).matrixMultiplyWidened(shorts));
                final CharMatrix chars = CharMatrix.wrap(new char[width]);
                chars.set(0, 0, Character.MAX_VALUE);
                chars.set(0, width - 1, (char) 9);
                expected.set(1, 0, 2L * Character.MAX_VALUE);
                assertEquals(expected, CharMatrix.wrap(new char[] { 0 }, new char[] { 2 }).matrixMultiplyWidened(chars));
            });
        }

        @Test
        void exactVectorProductsAccountForLastMagnitudeIncludingSignedMinimum() {
            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.runWithParallelMode(mode, () -> {
                    final IntMatrix left = IntMatrix.wrap(new int[] { 1, 2, 0 }, new int[] { 0, 0, 1 });
                    final IntMatrix vector = IntMatrix.wrap(new int[] { 3 }, new int[] { -4 }, new int[] { Integer.MIN_VALUE });
                    final LongMatrix wideLeft = left.toLongMatrix();
                    final LongMatrix wideVector = vector.toLongMatrix();
                    wideVector.set(2, 0, Long.MIN_VALUE);

                    assertArrayEquals(new int[] { -5, Integer.MIN_VALUE }, left.matrixMultiplyExact(vector).columnCopy(0));
                    assertArrayEquals(new long[] { -5, Integer.MIN_VALUE }, left.matrixMultiplyWidenedExact(vector).columnCopy(0));
                    assertArrayEquals(new long[] { -5, Long.MIN_VALUE }, wideLeft.matrixMultiplyExact(wideVector).columnCopy(0));

                    // Negating the last term overflows the narrow result only in the second output row.
                    left.set(1, 2, -1);
                    wideLeft.set(1, 2, -1L);
                    assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(vector));
                    assertArrayEquals(new long[] { -5, 1L << 31 }, left.matrixMultiplyWidenedExact(vector).columnCopy(0));
                    assertThrows(ArithmeticException.class, () -> wideLeft.matrixMultiplyExact(wideVector));

                    vector.fill(0);
                    wideVector.fill(0L);
                    assertArrayEquals(new int[2], left.matrixMultiplyExact(vector).columnCopy(0));
                    assertArrayEquals(new long[2], wideLeft.matrixMultiplyExact(wideVector).columnCopy(0));
                });
            }
        }

        @Test
        void singleFactorOuterProductsPreserveSignedAndUnsignedWidening() {
            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.runWithParallelMode(mode, () -> {
                    final IntMatrix ints = IntMatrix.wrap(new int[] { 0 }, new int[] { Integer.MIN_VALUE });
                    final IntMatrix minusOne = IntMatrix.wrap(new int[] { -1 });
                    assertEquals(ints, ints.matrixMultiply(minusOne));
                    assertArrayEquals(new long[] { 0, 1L << 31 }, ints.matrixMultiplyWidenedExact(minusOne).columnCopy(0));
                    assertThrows(ArithmeticException.class, () -> ints.matrixMultiplyExact(minusOne));

                    final LongMatrix longs = LongMatrix.wrap(new long[] { 0 }, new long[] { Long.MIN_VALUE });
                    assertEquals(longs, longs.matrixMultiply(minusOne.toLongMatrix()));
                    assertThrows(ArithmeticException.class, () -> longs.matrixMultiplyExact(minusOne.toLongMatrix()));

                    final ShortMatrix shorts = ShortMatrix.wrap(new short[] { 0 }, new short[] { Short.MIN_VALUE });
                    assertArrayEquals(new long[] { 0, 32768 }, shorts.matrixMultiplyWidened(ShortMatrix.wrap(new short[] { -1 })).columnCopy(0));
                    final CharMatrix chars = CharMatrix.wrap(new char[] { 0 }, new char[] { Character.MAX_VALUE });
                    assertArrayEquals(new long[] { 0, 4294836225L },
                            chars.matrixMultiplyWidened(CharMatrix.wrap(new char[] { Character.MAX_VALUE })).columnCopy(0));
                });
            }
        }

        @Test
        void intOuterProductsPreserveLowBitsAndUseIndependentRows() {
            final int[] factors = { 0, 1, -1, Integer.MIN_VALUE, Integer.MAX_VALUE };
            final IntMatrix left = IntMatrix.wrap(factors).transpose();
            final int[] values = new int[8193];

            for (int j = 0; j < values.length; j++) {
                values[j] = factors[j % factors.length];
            }

            final IntMatrix right = IntMatrix.wrap(values);
            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.runWithParallelMode(mode, () -> {
                    final IntMatrix product = left.matrixMultiply(right);
                    final LongMatrix widened = left.matrixMultiplyWidened(right);
                    assertNotSame(values, product.rowView(1));

                    for (int i = 0; i < factors.length; i++) {
                        for (int j = 0; j < values.length; j++) {
                            final long expected = (long) factors[i] * values[j];
                            assertEquals((int) expected, product.get(i, j));
                            assertEquals(expected, widened.get(i, j));
                        }
                    }
                });
            }
        }

        @Test
        void wideUnsignedOuterProductChecksLastColumn() {
            final char[] row = new char[WIDE_WIDTH];
            Arrays.fill(row, (char) 3);
            final CharMatrix chars = CharMatrix.wrap(row);
            final CharMatrix factor = CharMatrix.wrap(new char[] { 2 });
            assertEquals(6, factor.matrixMultiplyExact(chars).get(0, WIDE_WIDTH - 1));
            row[WIDE_WIDTH - 1] = Character.MAX_VALUE;
            assertThrows(ArithmeticException.class, () -> factor.matrixMultiplyExact(chars));
        }
    }

    @Nested
    class ParallelExactSchedulingAndFailureTests {

        private record ExactBlock(int fromRow, int toRow, int fromColumn, int toColumn) {
        }

        @FunctionalInterface
        private interface BandRun {
            void run() throws Exception;
        }

        private record RaceOutcome(Object row, Throwable thrown) {
        }

        private static Method kernel(final Class<?> owner, final String name, final int parameterCount) {
            for (final Method method : owner.getDeclaredMethods()) {
                if (method.getName().equals(name) && method.getParameterCount() == parameterCount) {
                    method.setAccessible(true);
                    return method;
                }
            }

            throw new AssertionError("no " + owner.getSimpleName() + "." + name + " with " + parameterCount + " parameters");
        }

        /** The seven row-band kernels of the parallel exact products. */
        private static Method[] bands() {
            return new Method[] { kernel(ByteMatrix.class, "multiplyExactRowBand", 10), kernel(ShortMatrix.class, "multiplyExactRowBand", 10),
                    kernel(CharMatrix.class, "multiplyExactRowBand", 10), kernel(IntMatrix.class, "multiplyExactFromLongRowBand", 10),
                    kernel(IntMatrix.class, "multiplyWidenedExactRowBand", 10), kernel(IntMatrix.class, "multiplyExactRowBand", 11),
                    kernel(LongMatrix.class, "multiplyExactRowBand", 10) };
        }

        private static String labelOf(final Method band) {
            return band.getDeclaringClass().getSimpleName() + "." + band.getName();
        }

        private static boolean skipsZeroRows(final Method band) {
            return band.getParameterTypes()[2] == long[].class;
        }

        private static Object newChunkScratch(final Class<?> type, final int chunkWidth) throws ReflectiveOperationException {
            final boolean takesPackedColumn = type.getDeclaringClass() == IntMatrix.class;
            final Constructor<?> constructor = takesPackedColumn ? type.getDeclaredConstructor(int.class, int[].class) : type.getDeclaredConstructor(int.class);
            constructor.setAccessible(true);
            return takesPackedColumn ? constructor.newInstance(chunkWidth, null) : constructor.newInstance(chunkWidth);
        }

        private static Object filledArray(final Class<?> componentType, final int length, final int value) {
            final Object array = Array.newInstance(componentType, length);

            for (int i = 0; i < length; i++) {
                if (componentType == byte.class) {
                    Array.setByte(array, i, (byte) value);
                } else if (componentType == short.class) {
                    Array.setShort(array, i, (short) value);
                } else if (componentType == char.class) {
                    Array.setChar(array, i, (char) value);
                } else if (componentType == int.class) {
                    Array.setInt(array, i, value);
                } else {
                    Array.setLong(array, i, value);
                }
            }

            return array;
        }

        private static long cell(final Object row, final int j) {
            return row instanceof final char[] chars ? chars[j] : ((Number) Array.get(row, j)).longValue();
        }

        private static final class BandCall {
            final Method band;
            final Object result;
            final Object scratch;
            final AtomicBoolean failed;
            final AtomicBoolean narrowingOverflow;
            private final Object[] args;

            BandCall(final Method band, final int columns, final int leftValue, final int fromColumn, final int toColumn, final boolean failedAlready)
                    throws ReflectiveOperationException {
                this.band = band;
                final Class<?>[] types = band.getParameterTypes();
                final Class<?> elementType = types[0].getComponentType();
                final Object rightRows = Array.newInstance(types[0], 2);
                Array.set(rightRows, 0, filledArray(elementType, columns, 1));
                Array.set(rightRows, 1, filledArray(elementType, columns, 1));
                final int chunkWidth = columns / 4;

                if (types[2] == long[].class) {
                    scratch = new long[chunkWidth];
                } else {
                    scratch = newChunkScratch(types[2], chunkWidth);
                }

                result = Array.newInstance(types[4].getComponentType(), 1);
                failed = new AtomicBoolean(failedAlready);
                args = new Object[types.length];
                args[0] = filledArray(elementType, 2, leftValue);
                args[1] = rightRows;
                args[2] = scratch;
                args[3] = 2;
                args[4] = result;
                args[5] = 0;
                args[6] = columns;
                args[7] = fromColumn;
                args[8] = toColumn;
                args[9] = failed;
                narrowingOverflow = types.length > 10 ? new AtomicBoolean() : null;

                if (narrowingOverflow != null) {
                    args[10] = narrowingOverflow;
                }
            }

            void fail() {
                if (narrowingOverflow != null) {
                    narrowingOverflow.set(true);
                }

                failed.set(true);
            }

            Object run() throws ReflectiveOperationException {
                band.invoke(null, args);
                return Array.get(result, 0);
            }
        }

        private static RaceOutcome raceForTheRowLock(final Object result, final BandRun band, final Runnable failure, final String label)
                throws InterruptedException {
            final Throwable[] thrown = new Throwable[1];
            final Thread worker = new Thread(() -> {
                try {
                    band.run();
                } catch (final Throwable e) {
                    thrown[0] = e instanceof java.lang.reflect.InvocationTargetException ? e.getCause() : e;
                }
            }, "band " + label);
            final java.lang.management.ThreadMXBean threads = ManagementFactory.getThreadMXBean();
            final int lockIdentity = System.identityHashCode(result);

            synchronized (result) {
                worker.start();
                final long deadline = System.nanoTime() + 10_000_000_000L;

                while (true) {
                    final java.lang.management.ThreadInfo info = threads.getThreadInfo(worker.threadId());

                    if (info != null && info.getThreadState() == Thread.State.BLOCKED && info.getLockInfo() != null
                            && info.getLockInfo().getIdentityHashCode() == lockIdentity) {
                        break;
                    }

                    assertTrue(worker.isAlive() && System.nanoTime() < deadline, label + ": the band never waited for the row's lock (" + worker.getState()
                            + (info == null ? "" : ", lock " + info.getLockInfo()) + ")");
                    Thread.onSpinWait();
                }

                failure.run();
            }

            worker.join(10_000);
            assertFalse(worker.isAlive(), label + ": the band did not finish once the lock was released");
            return new RaceOutcome(Array.get(result, 0), thrown[0]);
        }

        private static void assertEveryCellOnce(final String at, final int rows, final int columns, final Collection<ExactBlock> blocks) {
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
        void parallelExactProductsComputeEveryCellOnceInFewBlocks() {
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
                    assertTrue(chunkWidth >= 1 && chunkWidth <= Math.min(Matrices.MATRIX_MULTIPLY_EXACT_CHUNK_WIDTH, columns),
                            at + ": chunks of " + chunkWidth);
                    return new long[1];
                }, (scratch, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> {
                    blocks.add(new ExactBlock(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex));
                    long sum = scratch[0];

                    for (int i = fromRowIndex; i < toRowIndex; i++) {
                        if (startedBlocks.getAndIncrement(i) == 0) {
                            mostInProgress.accumulateAndGet(inProgress.incrementAndGet(), Math::max);
                        }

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
                assertTrue(mostInProgress.get() <= windowRows,
                        at + ": " + mostInProgress.get() + " rows in progress at once; at most " + windowRows + " expected");
                assertTrue(scratchMade.get() <= processors, at + ": scratch made " + scratchMade.get() + " times");

                if (blocks.stream().allMatch(b -> b.fromColumn() == 0 && b.toColumn() == columns)) {
                    final int fewestRows = Math.min((4096 - 1) / columns + 1, Math.max(1, windowRows / (4 * processors)));

                    for (final ExactBlock b : blocks) {
                        assertTrue(b.toRow() - b.fromRow() >= fewestRows || b.toRow() == rows, at + ": a block of " + (b.toRow() - b.fromRow()) + " rows");
                    }
                }
            }
        }

        @Test
        void parallelExactProductsStopEveryWorkerWhenOneFails() throws IOException, InterruptedException {
            // Workers are counted by the threads running scheduler code, which is exact only with no other product running,
            // so the failures run in a child JVM; eight processors make sure there are other workers to stop.
            final List<String> lines = runInChildJvm(FailingExactProducts.class, List.of("-XX:ActiveProcessorCount=8"));
            assertEquals(List.of("making scratch: reported, workers left 0", "in the kernel: reported, workers left 0"), lines);
        }

        @Test
        void exactProductRowBandsAllocateNothingOnceAnotherWorkerHasFailed() throws ReflectiveOperationException {
            final int columns = 4096;

            for (final Method band : bands()) {
                final String label = labelOf(band);

                for (final int leftValue : new int[] { 1, 0 }) {
                    assertNull(new BandCall(band, columns, leftValue, 0, columns, true).run(), label + ", left " + leftValue + ", with the failure flag set");

                    final Object row = new BandCall(band, columns, leftValue, 0, columns, false).run();
                    assertNotNull(row, label + ", left " + leftValue);
                    assertEquals(columns, Array.getLength(row), label);

                    for (int j = 0; j < columns; j += 1023) {
                        assertEquals(2L * leftValue, cell(row, j), label + ", left " + leftValue + ", at " + j);
                    }
                }
            }
        }

        @Test
        void bandThatWaitedForSharedRowLockAllocatesNothingAfterFailure() throws Exception {
            final int columns = 4096;

            for (final Method band : bands()) {
                final String label = labelOf(band);
                new BandCall(band, columns, 1, 0, columns, false).run();

                final BandCall call = new BandCall(band, columns, 1, 0, columns / 2, false);
                final RaceOutcome failed = raceForTheRowLock(call.result, call::run, call::fail, label);
                assertNull(failed.thrown(), label);
                assertNull(failed.row(), label + ": allocated its row after another worker had failed");

                if (call.narrowingOverflow != null) {
                    final BandCall narrowing = new BandCall(band, columns, 1, 0, columns / 2, false);
                    final RaceOutcome outcome = raceForTheRowLock(narrowing.result, narrowing::run, () -> narrowing.narrowingOverflow.set(true),
                            label + " (narrowing)");
                    assertNull(outcome.thrown(), label);
                    assertNull(outcome.row(), label + ": allocated its row after another band's cell did not fit in an int");
                }
            }
        }

        @Test
        void intBandThatLosesRowToNarrowingOverflowStillReportsLaterLongOverflow() throws Exception {
            final Method band = kernel(IntMatrix.class, "multiplyExactRowBand", 11);
            final int chunk = 1024;
            final int[] leftRow = { Integer.MIN_VALUE, Integer.MIN_VALUE };
            final int[][] rightRows = new int[2][4 * chunk];

            for (final int[] row : rightRows) {
                Arrays.fill(row, chunk, 2 * chunk, Integer.MIN_VALUE);
            }

            final Object scratch = newChunkScratch(band.getParameterTypes()[2], chunk);
            final int[][] result = new int[1][];
            final AtomicBoolean longOverflow = new AtomicBoolean();
            final AtomicBoolean narrowingOverflow = new AtomicBoolean();

            final RaceOutcome outcome = raceForTheRowLock(result,
                    () -> band.invoke(null, leftRow, rightRows, scratch, 2, result, 0, 4 * chunk, 0, 2 * chunk, longOverflow, narrowingOverflow),
                    () -> narrowingOverflow.set(true), "IntMatrix.multiplyExactRowBand (long after narrowing)");

            assertNull(outcome.row(), "allocated its row after another band's cell did not fit in an int");
            assertTrue(outcome.thrown() instanceof ArithmeticException, String.valueOf(outcome.thrown()));
            assertEquals("long overflow", outcome.thrown().getMessage());
            assertTrue(longOverflow.get());
        }

        @Test
        void rowOfZeroLeftValuesLeavesScratchUntouched() throws ReflectiveOperationException {
            final int columns = 4096;

            for (final Method band : bands()) {
                if (!skipsZeroRows(band)) {
                    continue;
                }

                final String label = labelOf(band);
                final BandCall zero = new BandCall(band, columns, 0, 0, columns, false);
                Arrays.fill((long[]) zero.scratch, 7L);
                final Object zeroRow = zero.run();

                assertNotNull(zeroRow, label);

                for (int j = 0; j < columns; j++) {
                    assertEquals(0L, cell(zeroRow, j), label + " at " + j);
                }

                for (final long value : (long[]) zero.scratch) {
                    assertEquals(7L, value, label + ": the scratch was used for a row of zero left values");
                }

                final BandCall nonZero = new BandCall(band, columns, 1, 0, columns, false);
                Arrays.fill((long[]) nonZero.scratch, 7L);
                nonZero.run();
                assertTrue(Arrays.stream((long[]) nonZero.scratch).anyMatch(value -> value != 7L), label + ": a non-zero row must use the scratch");
            }
        }

        @Test
        void exactSchedulerMakesEachWorkersScratchOnceEvenWhenFactoryReturnsNull() {
            final AtomicInteger factoryCalls = new AtomicInteger();
            final AtomicInteger blocks = new AtomicInteger();

            Matrices.matrixMultiplyExactInParallel(1 << 16, 64, Long.BYTES, chunkWidth -> {
                factoryCalls.incrementAndGet();
                return null;
            }, (scratch, fromRow, toRow, fromColumn, toColumn) -> {
                assertNull(scratch);
                blocks.incrementAndGet();
            });

            final int workers = Matrices.IS_PARALLEL_STREAM_SUPPORTED ? Runtime.getRuntime().availableProcessors() : 1;
            assertTrue(blocks.get() > workers, blocks.get() + " blocks for " + workers + " workers");
            assertTrue(factoryCalls.get() >= 1 && factoryCalls.get() <= workers, factoryCalls.get() + " factory calls for " + workers + " workers");
        }

        @Test
        void exactBandsValidateBeforeAllocatingInBothModes() {
            final java.util.function.IntFunction<long[]> scratch = width -> {
                throw new AssertionError("Unexpected scratch allocation");
            };
            final Matrices.ExactBandKernel<long[]> kernel = (buffer, r0, r1, c0, c1) -> {
                throw new AssertionError("Unexpected kernel call");
            };
            for (final boolean parallel : new boolean[] { false, true }) {
                Matrices.matrixMultiplyExactInBands(parallel, 0, WIDE_WIDTH, Long.BYTES, scratch, kernel);
                Matrices.matrixMultiplyExactInBands(parallel, 3, 0, Long.BYTES, scratch, kernel);
                assertThrows(IllegalArgumentException.class, () -> Matrices.matrixMultiplyExactInBands(parallel, -1, 1, Long.BYTES, scratch, kernel));
                assertThrows(IllegalArgumentException.class, () -> Matrices.matrixMultiplyExactInBands(parallel, 1, -1, Long.BYTES, scratch, kernel));
                assertThrows(IllegalArgumentException.class, () -> Matrices.matrixMultiplyExactInBands(parallel, 1, 1, 0, scratch, kernel));
                assertThrows(IllegalArgumentException.class, () -> Matrices.matrixMultiplyExactInBands(parallel, 0, 0, Long.BYTES, null, kernel));
                assertThrows(IllegalArgumentException.class, () -> Matrices.matrixMultiplyExactInBands(parallel, 0, 0, Long.BYTES, scratch, null));
            }
        }

        @Test
        void sequentialBandsUseOneBoundedBufferAndPreserveExceptions() {
            final Thread caller = Thread.currentThread();
            final int limit = Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH;
            for (final int width : new int[] { 1, limit, limit + 1, WIDE_WIDTH }) {
                final int[] calls = new int[2];
                Matrices.matrixMultiplyExactInBands(false, 3, width, Long.BYTES, columns -> {
                    calls[0]++;
                    return new long[columns];
                }, (buffer, r0, r1, c0, c1) -> {
                    calls[1]++;
                    assertSame(caller, Thread.currentThread());
                    assertEquals(Math.min(width, limit), buffer.length);
                    assertArrayEquals(new int[] { 0, 3, 0, width }, new int[] { r0, r1, c0, c1 });
                });
                assertArrayEquals(new int[] { 1, 1 }, calls);
            }

            final ArithmeticException failure = new ArithmeticException();
            assertSame(failure, assertThrows(ArithmeticException.class,
                    () -> Matrices.matrixMultiplyExactInBands(false, 1, WIDE_WIDTH, Long.BYTES, long[]::new, (buffer, r0, r1, c0, c1) -> {
                        throw failure;
                    })));
        }
    }

    @Nested
    class BoundedMemoryAndHeapLimitedExactProductsTests {

        private record OverflowCase(String label, String message, long maxBytes, Runnable call) {
        }

        private static void assertOverflowsReportedInChildJvm(final String heap, final int processors, final int... caseIndexes)
                throws IOException, InterruptedException {
            final List<String> expected = new ArrayList<>();

            for (final int c : caseIndexes) {
                for (final ParallelMode mode : EXPLICIT_MODES) {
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

        private static void checkNarrowingFailure(final IntMatrix left, final IntMatrix right, final String message) {
            final Runnable check = () -> assertEquals(message, assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right)).getMessage());
            check.run();
            final long[] bytes = allocatedBy(check);
            if (bytes != null) {
                assertTrue(bytes[0] - bytes[1] < 4L * left.rowCount(), () -> message + " allocated " + (bytes[0] - bytes[1]) + " caller bytes");
            }
        }

        @Test
        void exactProductsReportOverflowWithoutFirstAllocatingResult() {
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
            final long intResult = (long) n * n * Integer.BYTES / 8;
            final long longResult = (long) n * n * Long.BYTES / 8;
            final long charResult = (long) n * n * Character.BYTES / 8;

            final List<OverflowCase> cases = List.of(
                    new OverflowCase("int, inner 1", "integer overflow", intResult, () -> intOuterLeft.matrixMultiplyExact(intOuterRight)),
                    new OverflowCase("int, fits in long", "integer overflow", intResult, () -> intFitsLongLeft.matrixMultiplyExact(intFitsLongRight)),
                    new OverflowCase("int, narrowing only", "integer overflow", WORKER_SCRATCH_BUDGET + intResult,
                            () -> intNarrowLeft.matrixMultiplyExact(intNarrowRight)),
                    new OverflowCase("int, long overflow", "long overflow", intResult, () -> intLongLeft.matrixMultiplyExact(intLongRight)),
                    new OverflowCase("int widened, long overflow", "long overflow", longResult, () -> intLongLeft.matrixMultiplyWidenedExact(intLongRight)),
                    new OverflowCase("long, inner 1", "long overflow", longResult, () -> longOuterLeft.matrixMultiplyExact(longOuterRight)),
                    new OverflowCase("long, inner 2", "long overflow", longResult, () -> longLeft.matrixMultiplyExact(longRight)),
                    new OverflowCase("long, one column", "long overflow", vectorRows * 8L + (1 << 20),
                            () -> longVectorLeft.matrixMultiplyExact(longVectorRight)),
                    new OverflowCase("char, inner 1", "char overflow", charResult, () -> charOuterLeft.matrixMultiplyExact(charOuterRight)),
                    new OverflowCase("char, inner 2", "char overflow", charResult, () -> charLeft.matrixMultiplyExact(charRight)));

            final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

            for (final ParallelMode mode : EXPLICIT_MODES) {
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
            Assumptions.assumeTrue(Matrices.IS_PARALLEL_STREAM_SUPPORTED, "needs parallel streams");
            final int rows = 64;
            final int columns = 64 * Matrices.MATRIX_MULTIPLY_EXACT_CHUNK_WIDTH;
            final int min = Integer.MIN_VALUE;
            final int max = Integer.MAX_VALUE;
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

        @Test
        void parallelExactProductsReportOverflowInSmallHeap() throws IOException, InterruptedException {
            final int[] wide = { 0, 1, 2, 3, 4, 5 };
            assertOverflowsReportedInChildJvm("64m", 8, wide);
            assertOverflowsReportedInChildJvm("64m", 128, wide);
            assertOverflowsReportedInChildJvm("16m", 128, 6);
        }

        @Test
        void shortProductFitsAlongsideOperandsInSmallHeap() throws IOException, InterruptedException {
            // The operands fit, but there is no room for a second copy of the column in the old generation.
            final List<String> lines = runInChildJvm(ShortProduct.class, List.of("-Xmx128m", "-XX:+UseSerialGC", "-Xmn4m", "-XX:ActiveProcessorCount=4"));
            assertEquals(List.of("6"), lines);
        }

        @Test
        void zeroRowsDoNotAllocateRightHandSlicesBeforeFirstChunkOverflow() {
            final int chunk = Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH;
            final int width = 2 * chunk;
            final long[][] rhs = new long[2][width];
            rhs[0][0] = -1;
            final LongMatrix left = LongMatrix.wrap(new long[2], new long[] { Long.MIN_VALUE, 0 });
            final LongMatrix right = LongMatrix.wrap(rhs);
            final Runnable check = () -> assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right));
            check.run();

            final long[] allocated = allocatedBy(check);
            if (allocated != null) {
                final long expected = (long) width * Long.BYTES + 20L * chunk;
                assertTrue(allocated[0] < expected + 4L * chunk, () -> "Allocated " + allocated[0] + " bytes");
            }
        }

        @Test
        void firstDotProductOverflowDoesNotAllocateTallResultTable() {
            final int rows = 1 << 17;
            final ByteMatrix bytes = ByteMatrix.newBlankResult(rows, 2);
            final CharMatrix chars = CharMatrix.newBlankResult(rows, 2);
            final ShortMatrix shorts = ShortMatrix.newBlankResult(rows, 2);
            final IntMatrix ints = IntMatrix.newBlankResult(rows, 2);
            final LongMatrix longs = LongMatrix.newBlankResult(rows, 2);
            bytes.set(0, 0, Byte.MAX_VALUE);
            chars.set(0, 0, Character.MAX_VALUE);
            shorts.set(0, 0, Short.MAX_VALUE);
            ints.set(0, 0, Integer.MIN_VALUE);
            ints.set(0, 1, Integer.MIN_VALUE);
            longs.set(0, 0, Long.MAX_VALUE);
            longs.set(0, 1, 1L);

            final ByteMatrix byteRight = ByteMatrix.wrap(new byte[][] { { 2, 0 }, { 1, 0 } });
            final CharMatrix charRight = CharMatrix.wrap(new char[][] { { 2, 0 }, { 1, 0 } });
            final ShortMatrix shortRight = ShortMatrix.wrap(new short[][] { { 2 }, { 1 } });
            final IntMatrix intRight = IntMatrix.wrap(new int[][] { { 1 }, { 1 } });
            final IntMatrix wideRight = IntMatrix.wrap(new int[][] { { Integer.MIN_VALUE, 0 }, { Integer.MIN_VALUE, 0 } });
            final LongMatrix longRight = LongMatrix.wrap(new long[][] { { 1, 0 }, { 1, 0 } });

            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.runWithParallelMode(mode, () -> {
                    final Runnable check = () -> {
                        assertEquals("byte overflow: 254", assertThrows(ArithmeticException.class, () -> bytes.matrixMultiplyExact(byteRight)).getMessage());
                        assertEquals("char overflow: 131070", assertThrows(ArithmeticException.class, () -> chars.matrixMultiplyExact(charRight)).getMessage());
                        assertEquals("short overflow: 65534",
                                assertThrows(ArithmeticException.class, () -> shorts.matrixMultiplyExact(shortRight)).getMessage());
                        assertThrows(ArithmeticException.class, () -> ints.matrixMultiplyExact(intRight));
                        assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> ints.matrixMultiplyExact(wideRight)).getMessage());
                        assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> ints.matrixMultiplyWidenedExact(wideRight)).getMessage());
                        assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> longs.matrixMultiplyExact(longRight)).getMessage());
                    };
                    check.run(); // Exclude class loading from the allocation measurement.
                    final long[] allocated = allocatedBy(check);

                    if (allocated != null) {
                        // Even one table of compressed row references would use at least four bytes per row.
                        assertTrue(allocated[0] < 4L * rows, () -> mode + " allocated " + allocated[0] + " bytes");
                    }
                });
            }
        }

        @Test
        void firstNarrowingFailureStillChecksLaterRowsForLongOverflow() {
            final int min = Integer.MIN_VALUE;
            final int last = Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH;
            final IntMatrix left = IntMatrix.newBlankResult(last + 1, 2);
            final IntMatrix right = IntMatrix.wrap(new int[][] { { min, 0 }, { min, 1 } });
            left.set(0, 0, min);

            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.runWithParallelMode(mode, () -> {
                    left.set(last, 0, min);
                    left.set(last, 1, 0);
                    checkNarrowingFailure(left, right, "integer overflow");
                    left.set(last, 1, min);
                    checkNarrowingFailure(left, right, "long overflow");
                });
            }
        }

        @Test
        void firstChunkOverflowDoesNotAllocateFullWidthScratchOrResultRows() {
            final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();
            if (threads == null) {
                return;
            }

            final int width = 1 << 18;
            final long[][] data = new long[2][width];
            data[0][0] = 2;
            final LongMatrix left = LongMatrix.wrap(new long[] { Long.MAX_VALUE, 0 });
            final LongMatrix right = LongMatrix.wrap(data);
            final Executable multiply = () -> left.matrixMultiplyExact(right);
            assertThrows(ArithmeticException.class, multiply);
            final long before = threads.getCurrentThreadAllocatedBytes();
            assertThrows(ArithmeticException.class, multiply);
            final long allocated = threads.getCurrentThreadAllocatedBytes() - before;
            // The first chunk needs 320 KiB for the accumulators. Copying the right-hand
            // row slice before a nonzero column offset is encountered would add 128 KiB.
            assertTrue(allocated < (400L << 10), "Allocated " + allocated + " bytes");
        }

        @Test
        void exactWorkerCountRespectsScratchBudgetEvenAtMinimumChunkWidth() {
            final long bytesPerWorker = 28L * Matrices.MATRIX_MULTIPLY_EXACT_CHUNK_WIDTH;
            assertTrue(Matrices.MATRIX_MULTIPLY_EXACT_MAX_WORKERS > 0);
            assertTrue(Matrices.MATRIX_MULTIPLY_EXACT_MAX_WORKERS * bytesPerWorker <= Matrices.MATRIX_MULTIPLY_EXACT_SCRATCH_BYTES);
        }

        private static void fillRandom(final Random random, final int[][] rows) {
            for (final int[] row : rows) {
                for (int j = 0; j < row.length; j++) {
                    row[j] = random.nextInt();
                }
            }
        }

        @Test
        void boundedMemoryStripMinedAndExactMatrixMultiplicationsWorkCorrectly() {
            final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

            // 1. ByteMatrix: widened product on a result wider than the old 2048-column strips & exact columnCount==1 / wide results.
            final ByteMatrix bLeft = ByteMatrix.random(6, 12, new Random(1));
            final ByteMatrix bRight = ByteMatrix.random(12, 2500, new Random(2));
            final LongMatrix bWidenedSeq = under(ParallelMode.FORCE_OFF, () -> bLeft.matrixMultiplyWidened(bRight));
            final LongMatrix bWidenedPar = under(ParallelMode.FORCE_ON, () -> bLeft.matrixMultiplyWidened(bRight));
            assertEquals(bWidenedSeq, bWidenedPar);
            for (int i = 0; i < 6; i++) {
                for (final int j : new int[] { 0, 1, 2047, 2048, 2499 }) {
                    long sum = 0;
                    for (int k = 0; k < 12; k++) {
                        sum += (long) bLeft.get(i, k) * bRight.get(k, j);
                    }
                    assertEquals(sum, bWidenedSeq.get(i, j));
                }
            }

            // ByteMatrix.matrixMultiplyExact: columnCount==1 fast path & bounded memory on 1 x 50_000 result.
            assertEquals(ByteMatrix.wrap(new byte[][] { { 12 } }),
                    ByteMatrix.wrap(new byte[][] { { 3 } }).matrixMultiplyExact(ByteMatrix.wrap(new byte[][] { { 4 } })));
            assertThrows(ArithmeticException.class,
                    () -> ByteMatrix.wrap(new byte[][] { { -128 } }).matrixMultiplyExact(ByteMatrix.wrap(new byte[][] { { -1 } })));
            final ByteMatrix bWideL = ByteMatrix.wrap(new byte[][] { { 1, 1 } });
            final ByteMatrix bWideR = ByteMatrix.empty().resize(2, 50_000, (byte) 1);
            final ByteMatrix bWideProd = bWideL.matrixMultiplyExact(bWideR);
            assertEquals((byte) 2, bWideProd.get(0, 49_999));

            // ByteMatrix worst case around 131,071 terms, where a former int accumulator ran out (131,071 terms of (-128) * (-128) = 16,384
            // still fit in an int; one more did not). Every dot product now accumulates in a long. Widened results are exact on both sides
            // of that boundary; Exact rejects them, and accepts a cancelling dot product of the same length.
            for (final int k : new int[] { 131_071, 131_072 }) {
                final byte[][] minLeft = new byte[1][k];
                final byte[][] minRight = new byte[k][1];
                final byte[][] alternating = new byte[k][1];
                Arrays.fill(minLeft[0], Byte.MIN_VALUE);

                for (int t = 0; t < k; t++) {
                    minRight[t][0] = Byte.MIN_VALUE;
                    alternating[t][0] = (byte) (t % 2 == 0 ? 1 : -1);
                }

                final ByteMatrix l = ByteMatrix.wrap(minLeft);
                assertEquals(16_384L * k, l.matrixMultiplyWidened(ByteMatrix.wrap(minRight)).get(0, 0), "widened k=" + k);
                assertThrows(ArithmeticException.class, () -> l.matrixMultiplyExact(ByteMatrix.wrap(minRight)), "exact k=" + k);
                // -128 * (+1 - 1 + 1 ...): 0 for an even k, -128 for an odd one, both in range.
                assertEquals(k % 2 == 0 ? 0 : -128, l.matrixMultiplyExact(ByteMatrix.wrap(alternating)).get(0, 0), "cancelling exact k=" + k);
            }

            // 2. ShortMatrix: 32-bit int product with Short.MIN_VALUE * Short.MIN_VALUE = 2^30, columnCount==1.
            final ShortMatrix sMin = ShortMatrix.wrap(new short[][] { { Short.MIN_VALUE, Short.MIN_VALUE } });
            final ShortMatrix sMinR = ShortMatrix.wrap(new short[][] { { Short.MIN_VALUE }, { Short.MIN_VALUE } });
            assertEquals(LongMatrix.wrap(new long[][] { { 2L * (1L << 30) } }), sMin.matrixMultiplyWidened(sMinR));
            assertEquals(ShortMatrix.wrap(new short[][] { { -32768 } }),
                    ShortMatrix.wrap(new short[][] { { Short.MIN_VALUE } }).matrixMultiplyExact(ShortMatrix.wrap(new short[][] { { 1 } })));
            assertThrows(ArithmeticException.class,
                    () -> ShortMatrix.wrap(new short[][] { { Short.MIN_VALUE } }).matrixMultiplyExact(ShortMatrix.wrap(new short[][] { { -1 } })));

            // ShortMatrix plain multiply strip-mines result columns past MATRIX_MULTIPLY_SHORT_TILE_J (8192) when k >= 2; widened and
            // exact products of the same wide shape run the full-width kernels. All three must match a naive reference.
            final ShortMatrix sWideL = ShortMatrix.random(2, 3, new Random(3));
            final ShortMatrix sWideR = ShortMatrix.random(3, 9000, new Random(4));
            final ShortMatrix sSmallR = ShortMatrix.wrap(new short[3][9000]);

            for (int t = 0; t < 3; t++) {
                for (int j = 0; j < 9000; j++) {
                    sSmallR.set(t, j, (short) (j % 7 - 3));
                }
            }

            final ShortMatrix sWideProd = under(ParallelMode.FORCE_OFF, () -> sWideL.matrixMultiply(sWideR));
            final LongMatrix sWidened = under(ParallelMode.FORCE_OFF, () -> sWideL.matrixMultiplyWidened(sWideR));
            final ShortMatrix sSmallL = ShortMatrix.wrap(new short[][] { { 1, -2, 3 }, { -4, 5, -6 } });
            final ShortMatrix sExact = sSmallL.matrixMultiplyExact(sSmallR);

            for (int i = 0; i < 2; i++) {
                for (int j = 0; j < 9000; j++) {
                    long dot = 0;
                    long smallDot = 0;

                    for (int t = 0; t < 3; t++) {
                        dot += (long) sWideL.get(i, t) * sWideR.get(t, j);
                        smallDot += (long) sSmallL.get(i, t) * sSmallR.get(t, j);
                    }

                    assertEquals((short) dot, sWideProd.get(i, j), "short multiply (" + i + "," + j + ")");
                    assertEquals(dot, sWidened.get(i, j), "short widened (" + i + "," + j + ")");
                    assertEquals((short) smallDot, sExact.get(i, j), "short exact (" + i + "," + j + ")");
                }
            }

            // 3. IntMatrix: 96-bit exact accumulation over full-width rows, columnCount==1, long-overflow precedence.
            assertEquals(LongMatrix.wrap(new long[][] { { (long) Integer.MIN_VALUE * Integer.MIN_VALUE } }),
                    IntMatrix.wrap(new int[][] { { Integer.MIN_VALUE } }).matrixMultiplyWidenedExact(IntMatrix.wrap(new int[][] { { Integer.MIN_VALUE } })));
            assertThrows(ArithmeticException.class,
                    () -> IntMatrix.wrap(new int[][] { { Integer.MIN_VALUE } }).matrixMultiplyExact(IntMatrix.wrap(new int[][] { { -1 } })));

            // An int narrowing overflow in an early column still reports "long overflow" when a later column overflows 64 bits,
            // in the same row and in a later row.
            final int[] leftRow = new int[5];
            Arrays.fill(leftRow, Integer.MAX_VALUE);
            final int[][] rightLongOverflow = new int[5][600];
            rightLongOverflow[0][0] = 2; // col 0: integer overflow only
            for (int k = 0; k < 5; k++) {
                rightLongOverflow[k][550] = Integer.MAX_VALUE; // col 550: 5 * (2^31-1)^2 > Long.MAX_VALUE -> long overflow
            }
            final ArithmeticException longPrec = assertThrows(ArithmeticException.class,
                    () -> IntMatrix.wrap(new int[][] { leftRow }).matrixMultiplyExact(IntMatrix.wrap(rightLongOverflow)));
            assertEquals("long overflow", longPrec.getMessage());
            final int[] smallRow = new int[5];
            smallRow[0] = Integer.MAX_VALUE; // row 0: only col 0 overflows int (2 * MAX); row 1 overflows long at col 550
            final ArithmeticException laterRowLongPrec = assertThrows(ArithmeticException.class,
                    () -> IntMatrix.wrap(new int[][] { smallRow, leftRow }).matrixMultiplyExact(IntMatrix.wrap(rightLongOverflow)));
            assertEquals("long overflow", laterRowLongPrec.getMessage());
            final ArithmeticException intOnly = assertThrows(ArithmeticException.class,
                    () -> IntMatrix.wrap(new int[][] { smallRow, new int[5] }).matrixMultiplyExact(IntMatrix.wrap(rightLongOverflow)));
            assertEquals("integer overflow", intOnly.getMessage());

            // Non-overflowing exact products equal the widened product value by value, on several rows and across the widths
            // where the column tiles used to split (512 columns): full-width rows must not drop or shift a column.
            for (final int width : new int[] { 1, 2, 511, 512, 513, 1025 }) {
                final IntMatrix eL = IntMatrix.random(5, 7, new Random(width));
                final IntMatrix eR = IntMatrix.random(7, width, new Random(width + 1)).map(v -> v >> 20);
                final IntMatrix eLs = eL.map(v -> v >> 20);
                final LongMatrix widened = eLs.matrixMultiplyWidened(eR);
                final IntMatrix exact = eLs.matrixMultiplyExact(eR);
                final LongMatrix widenedExact = eL.matrixMultiplyWidenedExact(eR);
                assertEquals(widened, exact.toLongMatrix(), "exact width " + width);
                assertEquals(eL.matrixMultiplyWidened(eR), widenedExact, "widened exact width " + width);
            }

            // 4. LongMatrix: matrix-vector N==1 fast path (including 0 * Long.MIN_VALUE == 0) & lazy row allocation on row-0 overflow.
            final LongMatrix mvL = LongMatrix.wrap(new long[][] { { 0L, 5L }, { 2L, 3L }, { -1L, 4L } });
            final LongMatrix mvR = LongMatrix.wrap(new long[][] { { Long.MIN_VALUE }, { 10L } });
            assertEquals(LongMatrix.wrap(new long[][] { { 50L }, { 2L * Long.MIN_VALUE + 30L }, { -Long.MIN_VALUE + 40L } }), mvL.matrixMultiply(mvR));
            assertThrows(ArithmeticException.class, () -> mvL.matrixMultiplyExact(mvR));
            final LongMatrix mvSafeL = LongMatrix.wrap(new long[][] { { 0L, 5L }, { 0L, -3L } });
            assertEquals(LongMatrix.wrap(new long[][] { { 50L }, { -30L } }), mvSafeL.matrixMultiplyExact(mvR));

            // Lazy row allocation on row-0 overflow in LongMatrix.matrixMultiplyExact: 2000x2 * 2x2000 would be 32 MB if allocated upfront.
            final long[][] bigL = new long[2000][2];
            bigL[0][0] = Long.MAX_VALUE;
            bigL[0][1] = 1L;
            final long[][] bigR = new long[2][2000];
            bigR[0][0] = 2L;
            final LongMatrix lmBigL = LongMatrix.wrap(bigL);
            final LongMatrix lmBigR = LongMatrix.wrap(bigR);
            assertThrows(ArithmeticException.class, () -> lmBigL.matrixMultiplyExact(lmBigR)); // warm up
            if (threads != null) {
                final long alloc = allocatedByCurrentThread(threads, () -> assertThrows(ArithmeticException.class, () -> lmBigL.matrixMultiplyExact(lmBigR)));
                assertTrue(alloc < 2_000_000, "LongMatrix.matrixMultiplyExact allocated full O(M*N) result before row-0 overflow: " + alloc);
            }

            // 5. CharMatrix & IntMatrix & LongMatrix tiled sequential multiply (70 x 70) matches reference.
            final CharMatrix cA = CharMatrix.random(70, 70, new Random(21));
            final CharMatrix cB = CharMatrix.random(70, 70, new Random(22));
            assertEquals(under(ParallelMode.FORCE_OFF, () -> cA.matrixMultiply(cB)), under(ParallelMode.FORCE_ON, () -> cA.matrixMultiply(cB)));

            final IntMatrix iA = IntMatrix.random(70, 70, new Random(23));
            final IntMatrix iB = IntMatrix.random(70, 70, new Random(24));
            assertEquals(under(ParallelMode.FORCE_OFF, () -> iA.matrixMultiply(iB)), under(ParallelMode.FORCE_ON, () -> iA.matrixMultiply(iB)));
            assertEquals(under(ParallelMode.FORCE_OFF, () -> iA.matrixMultiplyWidened(iB)), under(ParallelMode.FORCE_ON, () -> iA.matrixMultiplyWidened(iB)));

            final LongMatrix lA = LongMatrix.random(70, 70, new Random(25));
            final LongMatrix lB = LongMatrix.random(70, 70, new Random(26));
            assertEquals(under(ParallelMode.FORCE_OFF, () -> lA.matrixMultiply(lB)), under(ParallelMode.FORCE_ON, () -> lA.matrixMultiply(lB)));

            // Small bounded LongMatrix exact tiled path (PRODUCT_CANNOT_OVERFLOW with dims >= 64).
            final long[][] smallL = new long[66][66];
            final long[][] smallR = new long[66][66];
            final Random sr = new Random(27);
            for (int i = 0; i < 66; i++) {
                for (int j = 0; j < 66; j++) {
                    smallL[i][j] = sr.nextInt(100) - 50;
                    smallR[i][j] = sr.nextInt(100) - 50;
                }
            }
            final LongMatrix lsA = LongMatrix.wrap(smallL);
            final LongMatrix lsB = LongMatrix.wrap(smallR);
            assertEquals(lsA.matrixMultiply(lsB), lsA.matrixMultiplyExact(lsB));

            // 6. The cache-blocked sequential kernels only run once the right-hand operand outgrows the cache (3 MiB for long,
            // 8 MiB for int; CharMatrix has no tiled kernel any more): below that the plain i-k-j loop measured up to 3x faster.
            // Gate both ways, then check the tiled kernels against a naive product on shapes that cross every tile edge.
            final long longTileBytes = 3L << 20;
            final long intTileBytes = 8L << 20;
            assertFalse(AbstractMatrix.shouldTileMatrixMultiply(300, 300, 300, 64, Integer.BYTES, intTileBytes));
            assertFalse(AbstractMatrix.shouldTileMatrixMultiply(64, 512, 2048, 64, Integer.BYTES, intTileBytes)); // 4 MiB: still slower
            assertFalse(AbstractMatrix.shouldTileMatrixMultiply(1000, 64, 1000, 64, Long.BYTES, longTileBytes));
            assertFalse(AbstractMatrix.shouldTileMatrixMultiply(63, 2048, 2048, 64, Long.BYTES, longTileBytes)); // too few rows for a tile
            assertTrue(AbstractMatrix.shouldTileMatrixMultiply(64, 512, 768, 64, Long.BYTES, longTileBytes));
            assertTrue(AbstractMatrix.shouldTileMatrixMultiply(128, 1024, 2048, 64, Integer.BYTES, intTileBytes));

            final Random tr = new Random(28);
            final int[][] tiL = new int[70][1030];
            final int[][] tiR = new int[1030][2050];
            fillRandom(tr, tiL);
            fillRandom(tr, tiR);
            tiL[0][63] = 0;
            tiL[69][1029] = 0;
            assertTrue(AbstractMatrix.shouldTileMatrixMultiply(70, 1030, 2050, 64, Integer.BYTES, intTileBytes));
            final IntMatrix tiledInt = under(ParallelMode.FORCE_OFF, () -> IntMatrix.wrap(tiL).matrixMultiply(IntMatrix.wrap(tiR)));
            final LongMatrix tiledIntWidened = under(ParallelMode.FORCE_OFF, () -> IntMatrix.wrap(tiL).matrixMultiplyWidened(IntMatrix.wrap(tiR)));

            for (int i = 0; i < 70; i++) {
                final long[] ref = new long[2050];

                for (int k = 0; k < 1030; k++) {
                    for (int j = 0; j < 2050; j++) {
                        ref[j] += (long) tiL[i][k] * tiR[k][j];
                    }
                }

                for (int j = 0; j < 2050; j++) {
                    assertEquals((int) ref[j], tiledInt.get(i, j), "tiled int (" + i + "," + j + ")");
                    assertEquals(ref[j], tiledIntWidened.get(i, j), "tiled int widened (" + i + "," + j + ")");
                }
            }

            final char[][] tcL = new char[66][1030];
            final char[][] tcR = new char[1030][1540];
            for (final char[] row : tcL) {
                for (int j = 0; j < row.length; j++) {
                    row[j] = (char) tr.nextInt(1 << 16);
                }
            }
            for (final char[] row : tcR) {
                for (int j = 0; j < row.length; j++) {
                    row[j] = (char) tr.nextInt(1 << 16);
                }
            }
            // CharMatrix: the plain loop, now used at every size, on a shape that the removed tiled kernel used to take.
            final CharMatrix tiledChar = under(ParallelMode.FORCE_OFF, () -> CharMatrix.wrap(tcL).matrixMultiply(CharMatrix.wrap(tcR)));

            for (int i = 0; i < 66; i++) {
                final int[] ref = new int[1540];

                for (int k = 0; k < 1030; k++) {
                    for (int j = 0; j < 1540; j++) {
                        ref[j] += tcL[i][k] * tcR[k][j];
                    }
                }

                for (int j = 0; j < 1540; j++) {
                    assertEquals((char) ref[j], tiledChar.get(i, j), "char (" + i + "," + j + ")");
                }
            }

            final long[][] tlL = new long[66][520];
            final long[][] tlR = new long[520][770];
            for (final long[] row : tlL) {
                for (int j = 0; j < row.length; j++) {
                    row[j] = tr.nextInt(2001) - 1000;
                }
            }
            for (final long[] row : tlR) {
                for (int j = 0; j < row.length; j++) {
                    row[j] = tr.nextInt(2001) - 1000;
                }
            }
            assertTrue(AbstractMatrix.shouldTileMatrixMultiply(66, 520, 770, 64, Long.BYTES, longTileBytes));
            final LongMatrix tiledLong = under(ParallelMode.FORCE_OFF, () -> LongMatrix.wrap(tlL).matrixMultiply(LongMatrix.wrap(tlR)));
            // Small magnitudes: the exact product takes the same tiled kernel (no checked operation could overflow).
            final LongMatrix tiledLongExact = LongMatrix.wrap(tlL).matrixMultiplyExact(LongMatrix.wrap(tlR));

            for (int i = 0; i < 66; i++) {
                final long[] ref = new long[770];

                for (int k = 0; k < 520; k++) {
                    for (int j = 0; j < 770; j++) {
                        ref[j] += tlL[i][k] * tlR[k][j];
                    }
                }

                for (int j = 0; j < 770; j++) {
                    assertEquals(ref[j], tiledLong.get(i, j), "tiled long (" + i + "," + j + ")");
                    assertEquals(ref[j], tiledLongExact.get(i, j), "tiled long exact (" + i + "," + j + ")");
                }
            }
        }
    }

    @Nested
    class IntegralStorageAndConversionTests {

        @Test
        void repeatedRunsOfZerosKeepFollowingValuesInPosition() {
            final byte[] values = { 0, 7, 0, 0, -3, 0 };
            final ByteMatrix source = ByteMatrix.wrap(values);
            final ShortMatrix shorts = ShortMatrix.wrap(new short[] { 0, 7, 0, 0, -3, 0 });
            for (final int repeats : new int[] { 1, 8, 9, 32 }) {
                final byte[][] expected = new byte[3][values.length * repeats];
                for (final byte[] row : expected) {
                    for (int i = 0; i < row.length; i++) {
                        row[i] = values[i / repeats];
                    }
                }
                final ByteMatrix bytes = ByteMatrix.wrap(expected);
                assertEquals(bytes, source.repeatElements(3, repeats));
                assertEquals(bytes.toIntMatrix(), shorts.repeatElements(3, repeats).toIntMatrix());
                assertEquals(bytes.toLongMatrix(), source.toLongMatrix().repeatElements(3, repeats));
            }
        }
    }
}
