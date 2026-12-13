package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.util.Arrays;

import org.junit.jupiter.api.Test;

class WideExactProductTest extends MatrixTestSupport {
    private static final int WIDTH = 2 * Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH + 3;

    @Test
    void exactProductsKeepCancellationAcrossFullChunksAndPartialTail() {
        final int min = Integer.MIN_VALUE;
        final int[][] rhs = new int[6][WIDTH];
        final long[][] longRhs = new long[3][WIDTH];
        final int[] expected = new int[WIDTH];
        final long[] expectedLong = new long[WIDTH];

        for (int j = 0; j < WIDTH; j++) {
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
        rhs[2][WIDTH - 1] = rhs[3][WIDTH - 1] = rhs[4][WIDTH - 1] = 0;
        assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right)).getMessage());
    }

    @Test
    void carryFreeKernelChecksTheLastChunk() {
        final int[][] ints = new int[2][WIDTH];
        Arrays.fill(ints[0], Integer.MAX_VALUE);
        Arrays.fill(ints[1], -Integer.MAX_VALUE);
        final IntMatrix left = IntMatrix.wrap(new int[] { 2, 2 });
        final IntMatrix right = IntMatrix.wrap(ints);
        assertArrayEquals(new int[WIDTH], left.matrixMultiplyExact(right).rowView(0));
        ints[1][WIDTH - 1] = 0;
        assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right));
    }

    @Test
    void wideUnsignedOuterProductChecksTheLastColumn() {
        final char[] row = new char[WIDTH];
        Arrays.fill(row, (char) 3);
        final CharMatrix chars = CharMatrix.wrap(row);
        final CharMatrix factor = CharMatrix.wrap(new char[] { 2 });
        assertEquals(6, factor.matrixMultiplyExact(chars).get(0, WIDTH - 1));
        row[WIDTH - 1] = Character.MAX_VALUE;
        assertThrows(ArithmeticException.class, () -> factor.matrixMultiplyExact(chars));
    }

    @Test
    void wideSmallIntegralProductsCheckCompletedSumsInTheLastPartialChunk() {
        // An inner dimension of one would take the outer-product shortcut and never use a chunk.
        final ByteMatrix bytes = ByteMatrix.wrap(new byte[] { 2, 2 }, new byte[] { 0, 0 });
        final ShortMatrix shorts = ShortMatrix.wrap(new short[] { 2, 2 }, new short[] { 0, 0 });
        final CharMatrix chars = CharMatrix.wrap(new char[] { 2, 1 }, new char[] { 0, 0 });
        final ByteMatrix byteRows = ByteMatrix.wrap(new byte[2][WIDTH]);
        final ShortMatrix shortRows = ShortMatrix.wrap(new short[2][WIDTH]);
        final CharMatrix charRows = CharMatrix.wrap(new char[2][WIDTH]);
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
                        WIDTH - 1 }) {
                    assertEquals(-2, byteResult.get(0, j));
                    assertEquals(-2, shortResult.get(0, j));
                    assertEquals(Character.MAX_VALUE, charResult.get(0, j));
                    assertEquals(0, byteResult.get(1, j));
                    assertEquals(0, shortResult.get(1, j));
                    assertEquals(0, charResult.get(1, j));
                }

                byteRows.set(1, WIDTH - 1, (byte) 0);
                shortRows.set(1, WIDTH - 1, (short) 0);
                charRows.set(1, WIDTH - 1, (char) 2);
                assertEquals("byte overflow: 254", assertThrows(ArithmeticException.class, () -> bytes.matrixMultiplyExact(byteRows)).getMessage());
                assertEquals("short overflow: 65534", assertThrows(ArithmeticException.class, () -> shorts.matrixMultiplyExact(shortRows)).getMessage());
                assertEquals("char overflow: 65536", assertThrows(ArithmeticException.class, () -> chars.matrixMultiplyExact(charRows)).getMessage());
            });
        }
    }

    @Test
    void firstChunkOverflowDoesNotAllocateFullWidthScratchOrResultRows() {
        if (!(ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean threads) || !threads.isThreadAllocatedMemorySupported()
                || !threads.isThreadAllocatedMemoryEnabled()) {
            return;
        }

        final int width = 1 << 18;
        final long[][] data = new long[2][width];
        data[0][0] = 2;
        final LongMatrix left = LongMatrix.wrap(new long[] { Long.MAX_VALUE, 0 });
        final LongMatrix right = LongMatrix.wrap(data);
        final org.junit.jupiter.api.function.Executable multiply = () -> left.matrixMultiplyExact(right);
        assertThrows(ArithmeticException.class, multiply);
        final long before = threads.getCurrentThreadAllocatedBytes();
        assertThrows(ArithmeticException.class, multiply);
        final long allocated = threads.getCurrentThreadAllocatedBytes() - before;
        // The first chunk needs 320 KiB for the accumulators. Copying the right-hand
        // row slice before a nonzero column offset is encountered would add 128 KiB.
        assertTrue(allocated < (400L << 10), "Allocated " + allocated + " bytes");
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
            Matrices.matrixMultiplyExactInBands(parallel, 0, WIDTH, Long.BYTES, scratch, kernel);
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
        for (final int width : new int[] { 1, limit, limit + 1, WIDTH }) {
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
                () -> Matrices.matrixMultiplyExactInBands(false, 1, WIDTH, Long.BYTES, long[]::new, (buffer, r0, r1, c0, c1) -> {
                    throw failure;
                })));
    }

    @Test
    void exactWorkerCountRespectsScratchBudgetEvenAtMinimumChunkWidth() {
        final long bytesPerWorker = 28L * Matrices.MATRIX_MULTIPLY_EXACT_CHUNK_WIDTH;
        assertTrue(Matrices.MATRIX_MULTIPLY_EXACT_MAX_WORKERS > 0);
        assertTrue(Matrices.MATRIX_MULTIPLY_EXACT_MAX_WORKERS * bytesPerWorker <= Matrices.MATRIX_MULTIPLY_EXACT_SCRATCH_BYTES);
    }
}
