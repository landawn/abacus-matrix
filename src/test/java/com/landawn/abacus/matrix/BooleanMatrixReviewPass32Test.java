package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.management.ManagementFactory;

import org.junit.jupiter.api.Test;

import com.sun.management.ThreadMXBean;

/** Covers the bulk row comparison behind {@code anyTrue}, {@code allTrue} and {@code noneTrue}. */
class BooleanMatrixReviewPass32Test extends MatrixTestSupport {

    /** Row lengths around the switch to the bulk comparison (32), the parallel probe (64) and the parallel chunk (4096). */
    private static final int[] LENGTHS = { 1, 2, 3, 31, 32, 33, 34, 63, 64, 65, 66, 4095, 4096, 4097, 4098, 8193 };

    @Test
    public void testSingleOutlierIsFoundAtEveryBoundaryPosition() throws Exception {
        for (final ParallelMode mode : ParallelMode.values()) {
            Matrices.runWithParallelMode(mode, () -> {
                for (final int columnCount : LENGTHS) {
                    for (final int rowCount : new int[] { 1, 3 }) {
                        checkOutliers(rowCount, columnCount, mode);
                    }
                }
            });
        }
    }

    /** The bulk comparison is about four times as fast as reading cell by cell, so it needs four times the cells to run in parallel. */
    @Test
    public void testAutoModeRunsInParallelFromTheThresholdOfEachScan() {
        assumeTrue(parallelWorkersAvailable(), "needs parallel workers");
        assumeTrue(ManagementFactory.getThreadMXBean() instanceof final ThreadMXBean threads && threads.isThreadAllocatedMemorySupported()
                && threads.isThreadAllocatedMemoryEnabled(), "needs allocation measurement");

        // Cell by cell: 524,288 cells. Bulk comparison: 2,097,152 cells.
        assertEquals(0, leastBytesOfFullScan(16_912, 31));
        assertTrue(leastBytesOfFullScan(16_913, 31) > 0);
        assertEquals(0, leastBytesOfFullScan(20_000, 32));
        assertEquals(0, leastBytesOfFullScan(1024, 2047));
        assertTrue(leastBytesOfFullScan(1024, 2048) > 0);
    }

    /**
     * Returns the bytes the calling thread allocates: none for a sequential scan, but a parallel one has tasks to set up. The
     * least of several runs leaves out one-time allocations. {@link #allocatedBy} would add its own arrays to the count.
     */
    private static long leastBytesOfFullScan(final int rowCount, final int columnCount) {
        final BooleanMatrix matrix = BooleanMatrix.wrap(BooleanMatrix.newRows(rowCount, columnCount));
        final ThreadMXBean threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        Matrices.setParallelMode(ParallelMode.AUTO);
        long least = Long.MAX_VALUE;

        for (int i = 0; i < 5; i++) {
            final long before = threads.getCurrentThreadAllocatedBytes();
            final boolean noneTrue = matrix.noneTrue();
            least = Math.min(least, threads.getCurrentThreadAllocatedBytes() - before);
            assertTrue(noneTrue);
        }

        return least;
    }

    private static void checkOutliers(final int rowCount, final int columnCount, final ParallelMode mode) {
        final BooleanMatrix matrix = BooleanMatrix.wrap(BooleanMatrix.newRows(rowCount, columnCount));

        for (final boolean outlier : new boolean[] { true, false }) {
            matrix.fill(!outlier);
            final String shape = rowCount + "x" + columnCount + " outlier=" + outlier + " " + mode;

            assertTrue(outlier ? matrix.noneTrue() : matrix.allTrue(), shape);
            assertFalse(outlier ? matrix.anyTrue() : !matrix.allTrue(), shape);

            for (int i = 0; i < rowCount; i++) {
                for (final int candidate : new int[] { 0, 1, 30, 31, 32, 63, 64, 4095, 4096, columnCount - 2, columnCount - 1 }) {
                    if (candidate < 0 || candidate >= columnCount) {
                        continue;
                    }

                    matrix.set(i, candidate, outlier);
                    final String position = shape + " at (" + i + ", " + candidate + ")";
                    assertTrue(outlier ? matrix.anyTrue() : !matrix.allTrue(), position);
                    assertFalse(outlier ? matrix.noneTrue() : matrix.allTrue(), position);
                    matrix.set(i, candidate, !outlier);
                }
            }
        }
    }
}
