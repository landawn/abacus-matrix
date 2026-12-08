package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Random;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

/**
 * Review pass 31 of {@link ByteMatrix}: {@code addExact}, {@code subtractExact} and {@code matrixMultiplyExact} gained
 * parallel paths, as {@code ShortMatrix} did in the same pass (and as {@code CharMatrix}, {@code IntMatrix} and
 * {@code LongMatrix} already had); these tests pin that every parallel mode returns the sequential result, reports the
 * same overflow, and that a parallel exact product that overflows keeps its memory to the workers' scratch.
 */
class ByteMatrixParallelExactPass31Test extends MatrixTestSupport {

    private static final ParallelMode[] MODES = { ParallelMode.FORCE_OFF, ParallelMode.AUTO, ParallelMode.FORCE_ON };

    private static <T> T under(final ParallelMode mode, final Supplier<T> supplier) {
        return Matrices.callWithParallelMode(mode, supplier::get);
    }

    private static ByteMatrix randomMatrix(final Random rnd, final int rows, final int columns, final int bound) {
        final byte[][] data = new byte[rows][columns];

        for (final byte[] row : data) {
            for (int j = 0; j < columns; j++) {
                row[j] = (byte) (rnd.nextInt(2 * bound + 1) - bound);
            }
        }

        return rows == 0 ? new ByteMatrix(data, columns) : ByteMatrix.wrap(data);
    }

    private static ByteMatrix filled(final int rows, final int columns, final byte value) {
        final byte[][] data = new byte[rows][columns];

        for (final byte[] row : data) {
            Arrays.fill(row, value);
        }

        return ByteMatrix.wrap(data);
    }

    private static void assertSameCells(final String label, final IntMatrix expected, final ByteMatrix actual) {
        assertEquals(expected.rowCount(), actual.rowCount(), label);
        assertEquals(expected.columnCount(), actual.columnCount(), label);

        for (int i = 0; i < expected.rowCount(); i++) {
            for (int j = 0; j < expected.columnCount(); j++) {
                assertEquals(expected.get(i, j), actual.get(i, j), label + " at (" + i + ", " + j + ")");
            }
        }
    }

    private static void assertSameCells(final String label, final LongMatrix expected, final ByteMatrix actual) {
        assertEquals(expected.rowCount(), actual.rowCount(), label);
        assertEquals(expected.columnCount(), actual.columnCount(), label);

        for (int i = 0; i < expected.rowCount(); i++) {
            for (int j = 0; j < expected.columnCount(); j++) {
                assertEquals(expected.get(i, j), actual.get(i, j), label + " at (" + i + ", " + j + ")");
            }
        }
    }

    @Test
    void exactSumsAndDifferencesMatchTheWidenedResultInEveryParallelMode() {
        final Random rnd = new Random(31);
        final int[][] shapes = { { 1, 1 }, { 3, 700 }, { 700, 3 }, { 64, 64 }, { 257, 129 }, { 0, 5 }, { 5, 0 } };

        for (final int[] shape : shapes) {
            // |x| + |y| <= 126, so no sum or difference overflows.
            final ByteMatrix left = randomMatrix(rnd, shape[0], shape[1], 63);
            final ByteMatrix right = randomMatrix(rnd, shape[0], shape[1], 63);
            final IntMatrix sums = left.addWidened(right);
            final IntMatrix differences = left.subtractWidened(right);

            for (final ParallelMode mode : MODES) {
                final String label = shape[0] + " x " + shape[1] + " under " + mode;
                assertSameCells("addExact " + label, sums, under(mode, () -> left.addExact(right)));
                assertSameCells("subtractExact " + label, differences, under(mode, () -> left.subtractExact(right)));
                assertEquals(left.add(right), under(mode, () -> left.addExact(right)), label);
                assertEquals(left.subtract(right), under(mode, () -> left.subtractExact(right)), label);
            }
        }

        for (final ParallelMode mode : MODES) {
            assertSame(ByteMatrix.empty(), under(mode, () -> ByteMatrix.empty().addExact(ByteMatrix.empty())), mode.toString());
            assertSame(ByteMatrix.empty(), under(mode, () -> ByteMatrix.empty().subtractExact(ByteMatrix.empty())), mode.toString());
        }
    }

    @Test
    void exactSumsAndDifferencesReportTheirOnlyOverflowInEveryParallelMode() {
        final byte[][] maxData = new byte[300][300];
        final byte[][] minData = new byte[300][300];
        maxData[250][299] = Byte.MAX_VALUE;
        minData[250][299] = Byte.MIN_VALUE;
        final ByteMatrix max = ByteMatrix.wrap(maxData);
        final ByteMatrix min = ByteMatrix.wrap(minData);
        final ByteMatrix ones = filled(300, 300, (byte) 1);

        for (final ParallelMode mode : MODES) {
            final ArithmeticException sum = assertThrows(ArithmeticException.class, () -> under(mode, () -> max.addExact(ones)), mode.toString());
            assertEquals("byte overflow: 128", sum.getMessage(), mode.toString());
            final ArithmeticException difference = assertThrows(ArithmeticException.class, () -> under(mode, () -> min.subtractExact(ones)), mode.toString());
            assertEquals("byte overflow: -129", difference.getMessage(), mode.toString());
            // The inputs are untouched.
            assertEquals(Byte.MAX_VALUE, max.get(250, 299), mode.toString());
            assertEquals((byte) 0, max.get(0, 0), mode.toString());
        }
    }

    @Test
    void exactProductMatchesTheWidenedProductInEveryParallelMode() {
        final Random rnd = new Random(310);
        // Wide single rows split into column bands and several scratch chunks; inner dimension 1; many narrow rows;
        // and a few small products that AUTO runs sequentially or on a single worker.
        final int[][] shapes = { { 1, 1, 1 }, { 1, 7, 40_000 }, { 3, 1, 5_000 }, { 70, 3, 9 }, { 300, 2, 1 }, { 40, 50, 60 }, { 2, 1, 1 } };

        for (final int[] shape : shapes) {
            // |sum| <= 1 * 1 * 50 = 50, so every product fits in a byte.
            final ByteMatrix left = randomMatrix(rnd, shape[0], shape[1], 1);
            final ByteMatrix right = randomMatrix(rnd, shape[1], shape[2], 1);
            final LongMatrix expected = left.matrixMultiplyWidened(right);

            for (final ParallelMode mode : MODES) {
                final String label = shape[0] + " x " + shape[1] + " x " + shape[2] + " under " + mode;
                final ByteMatrix actual = under(mode, () -> left.matrixMultiplyExact(right));
                assertSameCells(label, expected, actual);
                assertEquals(left.matrixMultiply(right), actual, label);
            }
        }
    }

    @Test
    void exactProductAcceptsCancellingPartialSumsAcrossBandsInEveryParallelMode() {
        // Every cell is 100 * 2 + 100 * (-1) = 100: its partial sum 200 does not fit in a byte, but the finished dot
        // product does. The row is wide enough to be split into bands and scratch chunks.
        final int columns = 40_000;
        final ByteMatrix left = ByteMatrix.wrap(new byte[][] { { 100, 100 }, { 100, 100 } });
        final byte[][] rightData = new byte[2][columns];
        Arrays.fill(rightData[0], (byte) 2);
        Arrays.fill(rightData[1], (byte) -1);
        final ByteMatrix right = ByteMatrix.wrap(rightData);
        final byte[] expectedRow = new byte[columns];
        Arrays.fill(expectedRow, (byte) 100);

        for (final ParallelMode mode : MODES) {
            final ByteMatrix product = under(mode, () -> left.matrixMultiplyExact(right));
            assertEquals(2, product.rowCount(), mode.toString());
            assertTrue(Arrays.equals(expectedRow, product.rowView(0)), mode.toString());
            assertTrue(Arrays.equals(expectedRow, product.rowView(1)), mode.toString());
        }
    }

    @Test
    void exactProductReportsItsOnlyOverflowInEveryParallelMode() {
        // Only the last column of every row overflows (100 + 100), in the last band and chunk of the row.
        final int columns = 40_000;
        final byte[][] rightData = new byte[2][columns];
        rightData[0][columns - 1] = 100;
        rightData[1][columns - 1] = 100;
        final ByteMatrix left = filled(4, 2, (byte) 1);
        final ByteMatrix right = ByteMatrix.wrap(rightData);
        final ByteMatrix outerLeft = ByteMatrix.wrap(new byte[][] { { 1 }, { 100 } });
        final ByteMatrix outerRight = ByteMatrix.wrap(new byte[][] { { 1, 2 } });

        for (final ParallelMode mode : MODES) {
            final ArithmeticException wide = assertThrows(ArithmeticException.class, () -> under(mode, () -> left.matrixMultiplyExact(right)), mode.toString());
            assertEquals("byte overflow: 200", wide.getMessage(), mode.toString());
            // Inner dimension 1: only 100 * 2 overflows.
            final ArithmeticException outer = assertThrows(ArithmeticException.class, () -> under(mode, () -> outerLeft.matrixMultiplyExact(outerRight)),
                    mode.toString());
            assertEquals("byte overflow: 200", outer.getMessage(), mode.toString());
        }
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

    @Test
    void parallelExactProductThatOverflowsAllocatesOnlyWorkerScratch() {
        // Every cell is 100 * 2 + 100 * 2 = 400, so no chunk fits and no result row may be allocated. The
        // result would take 64 MB, whatever the processor count, while the workers' scratch stays within
        // MATRIX_MULTIPLY_EXACT_SCRATCH_BYTES unless there are so many workers that their 1,024-column chunks (at most 28
        // bytes a column) take more.
        final int rows = 64;
        final int columns = 1 << 20;
        final long budget = Math.max(Matrices.MATRIX_MULTIPLY_EXACT_SCRATCH_BYTES, Runtime.getRuntime().availableProcessors() * 1024L * 28) + (1 << 20);
        org.junit.jupiter.api.Assumptions.assumeTrue((long) rows * columns * 1 >= 4 * budget, "too many processors for the result to dwarf the scratch");
        final ByteMatrix left = filled(rows, 2, (byte) 100);
        final ByteMatrix right = filled(2, columns, (byte) 2);

        // Warm up so that class loading and compilation are not counted.
        assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_ON, () -> left.matrixMultiplyExact(right)));

        final ArithmeticException[] thrown = new ArithmeticException[1];
        final long[] allocated = allocatedBy(
                () -> thrown[0] = assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_ON, () -> left.matrixMultiplyExact(right))));

        assertEquals("byte overflow: 400", thrown[0].getMessage());

        if (allocated != null) {
            assertTrue(allocated[0] < budget, "allocated " + allocated[0] + " bytes; at most " + budget + " expected");

            // The sequential path stays within the budget too, so check that the workers ran: they make the scratch, and
            // the calling thread makes none (the parallel streams this library uses run tasks on their own threads).
            if (Runtime.getRuntime().availableProcessors() > 1) {
                assertTrue(allocated[1] >= 1024L * Long.BYTES, "the workers allocated " + allocated[1] + " bytes; their scratch expected");
            }
        }
    }

    @Test
    void sequentialExactProductOfAWideRowKeepsItsSumsToOneChunk() {
        // A row of long sums as wide as the result took 8 bytes a column, so [[1, 1]] by a 2 x 4000000 matrix allocated
        // 32 MB of sums beside its 4 MB result row (and ran out of a 48 MB heap); the sums are now one chunk of
        // MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH longs. The first and last cells are in different chunks, and the last one's
        // partial sum, 2 * 100, leaves the byte range before it cancels.
        final int columns = 4_000_000;
        final byte[][] rightData = new byte[2][columns];
        rightData[0][0] = 2;
        rightData[1][0] = 3;
        rightData[0][columns - 1] = (byte) 100;
        rightData[1][columns - 1] = (byte) -100;
        final ByteMatrix left = ByteMatrix.wrap(new byte[][] { { 2, 2 } });
        final ByteMatrix right = ByteMatrix.wrap(rightData);
        final long budget = (long) columns * 1 + Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH * 8L + (1 << 20);

        // Warm up so that class loading and compilation are not counted.
        under(ParallelMode.FORCE_OFF, () -> left.matrixMultiplyExact(right));

        final ByteMatrix[] product = new ByteMatrix[1];
        final long[] allocated = allocatedBy(() -> product[0] = under(ParallelMode.FORCE_OFF, () -> left.matrixMultiplyExact(right)));

        assertEquals(1, product[0].rowCount());
        assertEquals(columns, product[0].columnCount());
        assertEquals((byte) 10, product[0].get(0, 0));
        assertEquals((byte) 0, product[0].get(0, columns / 2));
        assertEquals((byte) 0, product[0].get(0, columns - 1));

        if (allocated != null) {
            assertTrue(allocated[0] < budget, "allocated " + allocated[0] + " bytes; at most " + budget + " expected");
        }
    }

    @Test
    void exactProductOfWideRowsMatchesTheWidenedProductAndReportsAnOverflowInTheLastChunk() {
        // Wider than MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH, so the sequential product goes a chunk at a time too.
        final int columns = 3 * Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH + 5;
        final ByteMatrix left = filled(3, 2, (byte) 2);
        final byte[][] rightData = new byte[2][columns];
        final Random rnd = new Random(3_100);

        for (int j = 0; j < columns; j++) {
            rightData[0][j] = (byte) (rnd.nextInt(41) - 20);
            rightData[1][j] = (byte) (rnd.nextInt(41) - 20);
        }

        // The last cell's partial sum, 2 * 100, leaves the byte range and its dot product does not.
        rightData[0][columns - 1] = (byte) 100;
        rightData[1][columns - 1] = (byte) -73;
        final ByteMatrix right = ByteMatrix.wrap(rightData);
        final LongMatrix expected = left.matrixMultiplyWidened(right);

        for (final ParallelMode mode : MODES) {
            assertSameCells("wide rows under " + mode, expected, under(mode, () -> left.matrixMultiplyExact(right)));
        }

        // Only the last cell of every row overflows (2 * 100 + 2 * 100), in the last chunk.
        final byte[][] overflowData = { new byte[columns], new byte[columns] };
        overflowData[0][columns - 1] = (byte) 100;
        overflowData[1][columns - 1] = (byte) 100;
        final ByteMatrix overflowRight = ByteMatrix.wrap(overflowData);

        for (final ParallelMode mode : MODES) {
            final ArithmeticException e = assertThrows(ArithmeticException.class, () -> under(mode, () -> left.matrixMultiplyExact(overflowRight)),
                    mode.toString());
            assertEquals("byte overflow: 400", e.getMessage(), mode.toString());
        }
    }
}
