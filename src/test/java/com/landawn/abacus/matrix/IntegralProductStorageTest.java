package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("base-test")
class IntegralProductStorageTest extends MatrixTestSupport {
    @Test
    void firstDotProductOverflowDoesNotAllocateATallResultTable() {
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
                    assertEquals("short overflow: 65534", assertThrows(ArithmeticException.class, () -> shorts.matrixMultiplyExact(shortRight)).getMessage());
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
    void tallProductsAcceptFirstCellCancellationAndKeepTheLastRow() {
        // Make the outer table alone large enough to detect even with compressed references.
        final int last = (1 << 17) - 1;
        final ByteMatrix bytes = ByteMatrix.newBlankResult(last + 1, 3);
        final ShortMatrix shorts = ShortMatrix.newBlankResult(last + 1, 3);
        final IntMatrix ints = IntMatrix.newBlankResult(last + 1, 3);
        final LongMatrix longs = LongMatrix.newBlankResult(last + 1, 3);
        // The first nonzero term exceeds the destination range. Only the complete cell fits.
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

    private static void checkNarrowingFailure(final IntMatrix left, final IntMatrix right, final String message) {
        // The first cell fits in long but not int. Scan the remaining bands for long overflow
        // without allocating a result table that can never be returned.
        final Runnable check = () -> assertEquals(message, assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right)).getMessage());
        check.run();
        final long[] bytes = allocatedBy(check);
        if (bytes != null) {
            // The calling thread would allocate the table. Worker scratch space depends on parallelism.
            assertTrue(bytes[0] - bytes[1] < 4L * left.rowCount(), () -> message + " allocated " + (bytes[0] - bytes[1]) + " caller bytes");
        }
    }

    @Test
    void tallFirstCellAcceptsCancellationAcrossLongOverflow() {
        final int min = Integer.MIN_VALUE;
        final int max = Integer.MAX_VALUE;
        final int rows = Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH + 1;
        final IntMatrix left = IntMatrix.newBlankResult(rows, 5);
        final IntMatrix right = IntMatrix.wrap(new int[][] { { min }, { min }, { max }, { max }, { 2 } });
        java.util.Arrays.fill(left.rowView(0), min);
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
        java.util.Arrays.fill(longLeft.rowView(0), 0, 5, Long.MIN_VALUE);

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
    void narrowingLongRowsKeepsLowBitsAndDegenerateShapes() {
        final LongMatrix column = LongMatrix.wrap(new long[][] { { Long.MIN_VALUE }, { Long.MAX_VALUE }, { 1L << 32 }, { 1L << 31 } });

        for (final ParallelMode mode : ParallelMode.values()) {
            Matrices.runWithParallelMode(mode, () -> {
                final int[] expected = { 0, -1, 0, Integer.MIN_VALUE };
                assertArrayEquals(expected, column.toIntMatrix().columnCopy(0));
                assertArrayEquals(expected, column.transpose().toIntMatrix().rowCopy(0));
                assertEquals(17, LongMatrix.newBlankResult(0, 17).toIntMatrix().columnCount());
                final IntMatrix rows = LongMatrix.newBlankResult(2, 0).toIntMatrix();
                assertEquals(2, rows.rowCount());
                assertNotSame(rows.rowView(0), rows.rowView(1));
            });
        }
    }

    @Test
    void packedRandomBytesCrossNewAndExistingRowBoundaries() {
        final byte[] first = new byte[3];
        final byte[] last = new byte[3];
        final byte[][] rows = { first, null, last };
        final int[] draws = { 0 };
        ByteMatrix.fillWithRandomBytes(rows, () -> ++draws[0] == 1 ? 0x0807060504030201L : 0x100f0e0d0c0b0a09L);

        assertEquals(2, draws[0]);
        assertSame(first, rows[0]);
        assertSame(last, rows[2]);
        assertArrayEquals(new byte[] { 1, 2, 3 }, first);
        assertArrayEquals(new byte[] { 4, 5, 6 }, rows[1]);
        assertArrayEquals(new byte[] { 7, 8, 9 }, last);
    }
}
