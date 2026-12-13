package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.random.RandomGenerator;

import org.junit.jupiter.api.Test;

class IntegralMatrixKernelTest extends MatrixTestSupport {
    @Test
    void byteGeneratorCannotRetainOrOverwriteBackingRows() {
        final class RecordingGenerator implements RandomGenerator {
            private byte[] retained;
            private byte next;

            @Override
            public long nextLong() {
                throw new AssertionError("Expected a single nextBytes call per row");
            }

            @Override
            public void nextBytes(final byte[] bytes) {
                if (retained != null) {
                    Arrays.fill(retained, (byte) -1);
                }

                retained = bytes;
                Arrays.fill(bytes, ++next);
            }
        }

        final RecordingGenerator source = new RecordingGenerator();
        final ByteMatrix first = ByteMatrix.random(2, 3, source);
        final ByteMatrix last = ByteMatrix.randomRow(2, source);
        Arrays.fill(source.retained, (byte) 0);

        assertArrayEquals(new byte[] { 1, 1, 1 }, first.rowView(0));
        assertArrayEquals(new byte[] { 2, 2, 2 }, first.rowView(1));
        assertArrayEquals(new byte[] { 3, 3 }, last.rowView(0));
        assertNotSame(first.rowView(0), first.rowView(1));
    }

    @Test
    void disjointBandsReuseOneRowAndCancelledBandsDoNotAllocate() {
        final int[][] rows = new int[2][];
        final AtomicBoolean failed = new AtomicBoolean();
        final int[] first = ResultRows.acquire(rows, 0, 7, 3, 7, failed, int[]::new);
        first[5] = 42;

        assertSame(first, ResultRows.acquire(rows, 0, 7, 0, 3, failed, size -> {
            throw new AssertionError("Second band allocated a duplicate row");
        }));
        assertEquals(42, rows[0][5]);

        failed.set(true);
        assertNull(ResultRows.acquire(rows, 0, 7, 0, 3, failed, int[]::new));
        assertNull(ResultRows.acquire(rows, 1, 7, 0, 7, failed, int[]::new));
        assertNull(rows[1]);
        assertSame(ResultRows.acquire(rows, 1, 7, 0, 7, null, int[]::new), rows[1]);
        assertNotSame(rows[0], rows[1]);
    }

    @Test
    void sparseOuterProductsIncludeRowsOutsideTheAutomaticSample() {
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
    void exactVectorProductsAccountForTheLastMagnitudeIncludingTheSignedMinimum() {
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
    void exactProductsRejectOverflowVisibleOnlyInTheTopCarryWord() {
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
            // One zero result row plus the 160-bit scratch per column. A right-hand slice
            // would add another eight bytes per column even though the first row needs no reads.
            final long expected = (long) width * Long.BYTES + 20L * chunk;
            assertTrue(allocated[0] < expected + 4L * chunk, () -> "Allocated " + allocated[0] + " bytes");
        }
    }
}
