package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

/**
 * Review pass 31, follow-up: the parallel {@code addExact} and {@code subtractExact} of the five integer matrix types used to
 * allocate the whole result before computing a cell, so a sum whose first cell overflowed ran out of a heap in which the
 * sequential path reported the overflow (a {@code 5200 x 4096} byte sum in a 40 MB heap). They now run on the exact
 * products' windowed scheduler and allocate each result row as its first block starts; these tests pin that an early
 * overflow allocates about a window of rows, at any processor count, and that every split of the rows (multi-row blocks,
 * one-row blocks, rows shared by several column bands) still gives the sequential result.
 */
class ExactElementwiseParallelPass31Test extends MatrixTestSupport {

    private static final ParallelMode[] PARALLEL_MODES = { ParallelMode.AUTO, ParallelMode.FORCE_ON };

    /** Wide enough that the window holds only four rows. */
    private static final int COLUMNS = 1 << 16;

    private static <T> T under(final ParallelMode mode, final Supplier<T> supplier) {
        return Matrices.callWithParallelMode(mode, supplier::get);
    }

    /**
     * The bytes that every thread, and every thread but the caller, allocated while {@code action} ran, or {@code null}
     * if the JVM cannot tell.
     */
    private static long[] allocatedBy(final Runnable action) {
        final java.lang.management.ThreadMXBean bean = java.lang.management.ManagementFactory.getThreadMXBean();

        if (!(bean instanceof final com.sun.management.ThreadMXBean threads) || !threads.isThreadAllocatedMemorySupported()
                || !threads.isThreadAllocatedMemoryEnabled()) {
            return null;
        }

        final long caller = Thread.currentThread().threadId();
        final long[] idsBefore = threads.getAllThreadIds();
        final long[] bytesBefore = threads.getThreadAllocatedBytes(idsBefore);
        action.run();
        final long[] idsAfter = threads.getAllThreadIds();
        final long[] bytesAfter = threads.getThreadAllocatedBytes(idsAfter);
        final long[] allocated = new long[2];

        for (int i = 0; i < idsAfter.length; i++) {
            long before = 0;

            for (int k = 0; k < idsBefore.length; k++) {
                if (idsBefore[k] == idsAfter[i]) {
                    before = Math.max(0, bytesBefore[k]);
                    break;
                }
            }

            final long delta = Math.max(0, bytesAfter[i] - before);
            allocated[0] += delta;

            if (idsAfter[i] != caller) {
                allocated[1] += delta;
            }
        }

        return allocated;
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

    /** The most an early overflow may allocate: the scheduler's window of result rows, one more row, and 1 MB of slack. */
    private static long budget(final int elementBytes) {
        return (long) (Matrices.MATRIX_MULTIPLY_EXACT_WINDOW_CELLS + COLUMNS) * elementBytes + (1 << 20);
    }

    /** Enough rows of {@link #COLUMNS} cells that the result is at least eight times {@link #budget(int)}. */
    private static int rowsDwarfingTheBudget(final int elementBytes) {
        return (int) (8 * budget(elementBytes) / ((long) COLUMNS * elementBytes)) + 1;
    }

    /**
     * Runs {@code operation}, which must throw {@code expectedMessage}'s overflow, under each parallel mode, and checks that it
     * allocated at most {@link #budget(int)}, a small part of the {@code resultBytes} result.
     */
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

                // The sequential path stays within the budget too, so check that the workers ran: the one that took the first
                // block allocated its row, and the calling thread computes no block (the parallel streams this library uses
                // run tasks on their own threads).
                if (mode == ParallelMode.FORCE_ON && Runtime.getRuntime().availableProcessors() > 1) {
                    assertTrue(allocated[1] >= (long) COLUMNS * elementBytes,
                            label + ": the workers allocated " + allocated[1] + " bytes; at least the first row expected");
                }
            }
        }
    }

    @Test
    void earlyOverflowInAnExactByteSumOrDifferenceAllocatesAboutAWindowOfRows() {
        final int rows = rowsDwarfingTheBudget(Byte.BYTES);
        final byte[][] data = new byte[rows][COLUMNS];
        final byte[][] otherData = data.clone();
        otherData[0] = new byte[COLUMNS];
        otherData[0][0] = 1;
        final ByteMatrix left = ByteMatrix.wrap(data);
        // Shares every row but the first with left, so the test needs one matrix's memory.
        final ByteMatrix right = ByteMatrix.wrap(otherData);
        final long resultBytes = (long) rows * COLUMNS;

        data[0][0] = Byte.MAX_VALUE;
        assertEarlyOverflowAllocatesAboutAWindow("byte addExact", Byte.BYTES, resultBytes, "byte overflow: 128", () -> left.addExact(right));
        data[0][0] = Byte.MIN_VALUE;
        assertEarlyOverflowAllocatesAboutAWindow("byte subtractExact", Byte.BYTES, resultBytes, "byte overflow: -129", () -> left.subtractExact(right));
    }

    @Test
    void earlyOverflowInAnExactShortSumOrDifferenceAllocatesAboutAWindowOfRows() {
        final int rows = rowsDwarfingTheBudget(Short.BYTES);
        final short[][] data = new short[rows][COLUMNS];
        final short[][] otherData = data.clone();
        otherData[0] = new short[COLUMNS];
        otherData[0][0] = 1;
        final ShortMatrix left = ShortMatrix.wrap(data);
        final ShortMatrix right = ShortMatrix.wrap(otherData);
        final long resultBytes = (long) rows * COLUMNS * Short.BYTES;

        data[0][0] = Short.MAX_VALUE;
        assertEarlyOverflowAllocatesAboutAWindow("short addExact", Short.BYTES, resultBytes, "short overflow: 32768", () -> left.addExact(right));
        data[0][0] = Short.MIN_VALUE;
        assertEarlyOverflowAllocatesAboutAWindow("short subtractExact", Short.BYTES, resultBytes, "short overflow: -32769", () -> left.subtractExact(right));
    }

    @Test
    void earlyOverflowInAnExactCharSumOrDifferenceAllocatesAboutAWindowOfRows() {
        final int rows = rowsDwarfingTheBudget(Character.BYTES);
        final char[][] data = new char[rows][COLUMNS];
        final char[][] otherData = data.clone();
        otherData[0] = new char[COLUMNS];
        otherData[0][0] = 1;
        final CharMatrix left = CharMatrix.wrap(data);
        final CharMatrix right = CharMatrix.wrap(otherData);
        final long resultBytes = (long) rows * COLUMNS * Character.BYTES;

        data[0][0] = Character.MAX_VALUE;
        assertEarlyOverflowAllocatesAboutAWindow("char addExact", Character.BYTES, resultBytes, "char overflow: 65535 + 1 = 65536", () -> left.addExact(right));
        data[0][0] = 0;
        assertEarlyOverflowAllocatesAboutAWindow("char subtractExact", Character.BYTES, resultBytes, "char underflow: 0 - 1 = -1",
                () -> left.subtractExact(right));
    }

    @Test
    void earlyOverflowInAnExactIntSumOrDifferenceAllocatesAboutAWindowOfRows() {
        final int rows = rowsDwarfingTheBudget(Integer.BYTES);
        final int[][] data = new int[rows][COLUMNS];
        final int[][] otherData = data.clone();
        otherData[0] = new int[COLUMNS];
        otherData[0][0] = 1;
        final IntMatrix left = IntMatrix.wrap(data);
        final IntMatrix right = IntMatrix.wrap(otherData);
        final long resultBytes = (long) rows * COLUMNS * Integer.BYTES;

        data[0][0] = Integer.MAX_VALUE;
        assertEarlyOverflowAllocatesAboutAWindow("int addExact", Integer.BYTES, resultBytes, "integer overflow", () -> left.addExact(right));
        data[0][0] = Integer.MIN_VALUE;
        assertEarlyOverflowAllocatesAboutAWindow("int subtractExact", Integer.BYTES, resultBytes, "integer overflow", () -> left.subtractExact(right));
    }

    @Test
    void earlyOverflowInAnExactLongSumOrDifferenceAllocatesAboutAWindowOfRows() {
        final int rows = rowsDwarfingTheBudget(Long.BYTES);
        final long[][] data = new long[rows][COLUMNS];
        final long[][] otherData = data.clone();
        otherData[0] = new long[COLUMNS];
        otherData[0][0] = 1;
        final LongMatrix left = LongMatrix.wrap(data);
        final LongMatrix right = LongMatrix.wrap(otherData);
        final long resultBytes = (long) rows * COLUMNS * Long.BYTES;

        data[0][0] = Long.MAX_VALUE;
        assertEarlyOverflowAllocatesAboutAWindow("long addExact", Long.BYTES, resultBytes, "long overflow", () -> left.addExact(right));
        data[0][0] = Long.MIN_VALUE;
        assertEarlyOverflowAllocatesAboutAWindow("long subtractExact", Long.BYTES, resultBytes, "long overflow", () -> left.subtractExact(right));
    }

    /**
     * Shapes that the scheduler splits each of its three ways: blocks of several narrow rows, one-row blocks, and rows wide
     * enough to be split into column bands that share the row.
     */
    private static final int[][] SHAPES = { { 50_000, 3 }, { 600, 700 }, { 200, 5_000 }, { 3, 200_000 }, { 1, 1 } };

    @Test
    void parallelExactSumsAndDifferencesMatchTheSequentialResultForEverySplit() {
        final Random rnd = new Random(3131);

        for (final int[] shape : SHAPES) {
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
    void parallelExactSumReportsAnOverflowInARowSharedByColumnBands() {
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
}
