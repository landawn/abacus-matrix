package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.Random;
import java.util.function.BinaryOperator;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.TestBase;

/**
 * Checks the exact operations of {@link LongMatrix} against {@link BigInteger}: both accumulator widths of
 * {@link LongMatrix#matrixMultiplyExact(LongMatrix)}, concentrating on operands around the limit between them, and the
 * overflow checks of single sums, differences and products, including their message in frequently failing code.
 */
public class LongMatrixReviewPass32Test extends TestBase {

    /** One column (packed or not), narrow rows, and rows wider than one accumulator chunk. */
    private static final int[] RESULT_COLUMNS = { 1, 2, 9, Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH + 3 };

    /** Enough failing calls for the JIT compiler to replace a hot {@code Math.xxxExact} exception with a shared one. */
    private static final int HOT_CALLS = 40_000;

    /** The number of cells that addExact and subtractExact compute between two overflow checks. */
    private static final int ELEMENTWISE_CHUNK = 16384;

    private static final long[] BOUNDARY_VALUES = { Long.MIN_VALUE, Long.MIN_VALUE + 1, Long.MIN_VALUE / 2 - 1, Long.MIN_VALUE / 2, -2L, -1L, 0L, 1L, 2L,
            Long.MAX_VALUE / 2, Long.MAX_VALUE / 2 + 1, Long.MAX_VALUE - 1, Long.MAX_VALUE };

    @Test
    public void addExactAndSubtractExact_hotOverflow_keepsItsMessage() {
        for (final int columnCount : new int[] { 1, 147 }) {
            final LongMatrix max = rowWithLast(columnCount, Long.MAX_VALUE);
            final LongMatrix min = rowWithLast(columnCount, Long.MIN_VALUE);
            final LongMatrix one = rowWithLast(columnCount, 1L);

            for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
                // Parallel calls are slow, and the sequential ones have already made the overflow check hot.
                final int calls = mode == ParallelMode.FORCE_ON ? HOT_CALLS / 8 : HOT_CALLS;

                Matrices.runWithParallelMode(mode, () -> {
                    assertMessageStaysWhenHot(calls, () -> max.addExact(one));
                    assertMessageStaysWhenHot(calls, () -> min.subtractExact(one));
                });
            }
        }
    }

    @Test
    public void matrixMultiplyExact_hotOneByOneOverflow_keepsItsMessage() {
        final LongMatrix left = rowWithLast(1, Long.MIN_VALUE);
        final LongMatrix right = rowWithLast(1, -1L);

        assertMessageStaysWhenHot(HOT_CALLS, () -> left.matrixMultiplyExact(right));
    }

    /** Checks every pair of boundary values, at the first cell and at a later one. */
    @Test
    public void exactOperations_atTheLongLimits_matchBigInteger() {
        for (final long x : BOUNDARY_VALUES) {
            for (final long y : BOUNDARY_VALUES) {
                final BigInteger bigX = BigInteger.valueOf(x);
                final BigInteger bigY = BigInteger.valueOf(y);

                for (final int columnCount : new int[] { 1, 2, 40 }) {
                    assertLastCell(bigX.add(bigY), columnCount, LongMatrix::addExact, x, y);
                    assertLastCell(bigX.subtract(bigY), columnCount, LongMatrix::subtractExact, x, y);
                }

                assertLastCell(bigX.multiply(bigY), 1, LongMatrix::matrixMultiplyExact, x, y);
            }
        }
    }

    @Test
    public void addExactAndSubtractExact_singleOverflowOnEitherSideOfAChunkBoundary_isFound() {
        final int columnCount = 2 * ELEMENTWISE_CHUNK + 3;

        for (final int column : new int[] { 0, 1, ELEMENTWISE_CHUNK - 1, ELEMENTWISE_CHUNK, ELEMENTWISE_CHUNK + 1, 2 * ELEMENTWISE_CHUNK,
                2 * ELEMENTWISE_CHUNK + 1, columnCount - 1 }) {
            final long[][] left = new long[2][columnCount];
            final long[][] right = new long[2][columnCount];
            final LongMatrix a = LongMatrix.wrap(left);
            final LongMatrix b = LongMatrix.wrap(right);
            right[1][column] = 1L;

            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.runWithParallelMode(mode, () -> {
                    left[1][column] = Long.MAX_VALUE;
                    assertThrows(ArithmeticException.class, () -> a.addExact(b), () -> column + " " + mode);
                    assertEquals(Long.MAX_VALUE - 1, a.subtractExact(b).get(1, column));

                    left[1][column] = Long.MIN_VALUE;
                    assertThrows(ArithmeticException.class, () -> a.subtractExact(b), () -> column + " " + mode);
                    assertEquals(Long.MIN_VALUE + 1, a.addExact(b).get(1, column));
                });
            }
        }
    }

    @Test
    public void matrixMultiplyExact_sumThatIsZeroModulo128Bits_overflows() {
        // Four terms of 2^126 make 2^128, whose low 128 bits are all zero.
        for (final int columns : RESULT_COLUMNS) {
            for (final int rows : new int[] { 1, 2, 5 }) {
                final LongMatrix left = filled(rows, 4, Long.MIN_VALUE);
                final LongMatrix right = filled(4, columns, Long.MIN_VALUE);

                for (final ParallelMode mode : ParallelMode.values()) {
                    Matrices.runWithParallelMode(mode, () -> assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right),
                            () -> rows + " x 4 x " + columns + " " + mode));
                }
            }
        }
    }

    /** Each cell is exactly 2^128. Reduced to 128 bits it would look like zero, so the 128-bit path must not take this product. */
    @Test
    public void matrixMultiplyExact_sumJustBeyondTheAccumulatorBound_overflows() {
        final long max = Long.MAX_VALUE;
        final long factor = (1L << 32) + 1;
        final LongMatrix left = LongMatrix.wrap(new long[][] { { max, max, max, max, 4 * ((1L << 32) - 1) } });
        final LongMatrix right = LongMatrix.wrap(new long[][] { { max, max }, { max, max }, { max, max }, { max, max }, { factor, factor } });

        assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right)).getMessage());
    }

    @Test
    public void matrixMultiplyExact_partialSumsNearTheAccumulatorLimit_matchBigInteger() {
        final Random random = new Random(32);

        // Magnitudes of about 2^leftBits and 2^rightBits put the partial sums on both sides of 2^127.
        for (int leftBits = 58; leftBits <= 63; leftBits++) {
            for (int rightBits = 58; rightBits <= 63; rightBits++) {
                for (final int pairs : new int[] { 1, 3, 8 }) {
                    for (final int columns : new int[] { 1, 4 }) {
                        for (final int rows : new int[] { 1, 2, 5 }) {
                            assertMatchesBigInteger(cancelling(rows, pairs, columns, leftBits, rightBits, random));
                        }
                    }
                }
            }
        }

        assertMatchesBigInteger(cancelling(2, 2, Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH + 3, 40, 40, random));
        assertMatchesBigInteger(cancelling(2, 2, Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH + 3, 63, 63, random));
    }

    /** Every column has its own right-hand cells, so a chunk that read the cells of another column would show. */
    @Test
    public void matrixMultiplyExact_secondChunkOfAWideResult_readsItsOwnColumns() {
        final int columnCount = Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH + 3;
        final long[][] right = new long[2][columnCount];
        final long[] expected = new long[columnCount];

        for (int j = 0; j < columnCount; j++) {
            // (2^40 * j) + (j - 2^40 * j) = j
            right[0][j] = j;
            right[1][j] = j - ((long) j << 40);
            expected[j] = j;
        }

        final LongMatrix left = LongMatrix.wrap(new long[][] { { 1L << 40, 1L } });

        for (final ParallelMode mode : ParallelMode.values()) {
            Matrices.runWithParallelMode(mode,
                    () -> assertArrayEquals(expected, left.matrixMultiplyExact(LongMatrix.wrap(right)).rowView(0), mode.toString()));
        }
    }

    private static void assertMessageStaysWhenHot(final int calls, final Supplier<LongMatrix> operation) {
        for (int i = 0; i < calls; i++) {
            String message = "no exception";

            try {
                operation.get();
            } catch (final ArithmeticException e) {
                message = e.getMessage();
            }

            // Not assertEquals on every call: the loop has to be hot.
            if (!"long overflow".equals(message)) {
                assertEquals("long overflow", message, "call " + i);
            }
        }
    }

    private static void assertLastCell(final BigInteger exact, final int columnCount, final BinaryOperator<LongMatrix> operation, final long x, final long y) {
        final LongMatrix left = rowWithLast(columnCount, x);
        final LongMatrix right = rowWithLast(columnCount, y);

        for (final ParallelMode mode : ParallelMode.values()) {
            Matrices.runWithParallelMode(mode, () -> {
                final Supplier<String> operands = () -> x + ", " + y + " in column " + (columnCount - 1) + " " + mode;

                if (exact.bitLength() > 63) {
                    assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> operation.apply(left, right), operands).getMessage());
                } else {
                    assertEquals(exact.longValue(), operation.apply(left, right).get(0, columnCount - 1), operands);
                }
            });
        }
    }

    private static LongMatrix rowWithLast(final int columnCount, final long last) {
        final long[][] rows = new long[1][columnCount];
        rows[0][columnCount - 1] = last;
        return LongMatrix.wrap(rows);
    }

    private static LongMatrix filled(final int rows, final int columns, final long value) {
        final LongMatrix matrix = LongMatrix.empty().resize(rows, columns);
        matrix.fill(value);
        return matrix;
    }

    /**
     * Returns operands whose inner terms come in pairs that cancel, after the first half has built up a large sum, plus
     * one last term that leaves each cell at or near the limits of {@code long}, on either side.
     */
    private static long[][][] cancelling(final int rows, final int pairs, final int columns, final int leftBits, final int rightBits, final Random random) {
        final long[][] left = new long[rows][2 * pairs + 1];
        final long[][] right = new long[2 * pairs + 1][columns];

        for (int k = 0; k < pairs; k++) {
            for (final long[] row : left) {
                row[k] = (random.nextInt(4) == 0 ? -1L : 1L) * (Long.MAX_VALUE >> (63 - leftBits));
                row[k + pairs] = -row[k];
            }

            for (int j = 0; j < columns; j++) {
                right[k][j] = Long.MIN_VALUE >> (63 - rightBits);
                right[k + pairs][j] = right[k][j];
            }
        }

        final boolean overflow = random.nextInt(4) == 0;

        for (final long[] row : left) {
            row[2 * pairs] = -1L;
        }

        for (int j = 0; j < columns; j++) {
            right[2 * pairs][j] = overflow && j == columns - 1 ? Long.MIN_VALUE : random.nextBoolean() ? Long.MAX_VALUE : -Long.MAX_VALUE;
        }

        return new long[][][] { left, right };
    }

    private static void assertMatchesBigInteger(final long[][][] operands) {
        final long[][] left = operands[0];
        final long[][] right = operands[1];
        final long[][] expected = new long[left.length][right[0].length];
        boolean overflow = false;

        for (int i = 0; i < left.length; i++) {
            for (int j = 0; j < right[0].length; j++) {
                BigInteger sum = BigInteger.ZERO;

                for (int k = 0; k < right.length; k++) {
                    sum = sum.add(BigInteger.valueOf(left[i][k]).multiply(BigInteger.valueOf(right[k][j])));
                }

                expected[i][j] = sum.longValue();
                overflow |= sum.bitLength() > 63;
            }
        }

        final boolean expectOverflow = overflow;
        final String shape = left.length + " x " + right.length + " x " + right[0].length + " from " + Arrays.toString(left[0]);
        final LongMatrix a = LongMatrix.wrap(left);
        final LongMatrix b = LongMatrix.wrap(right);

        for (final ParallelMode mode : ParallelMode.values()) {
            Matrices.runWithParallelMode(mode, () -> {
                if (expectOverflow) {
                    assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> a.matrixMultiplyExact(b), shape).getMessage());
                } else {
                    final LongMatrix product = a.matrixMultiplyExact(b);

                    for (int i = 0; i < expected.length; i++) {
                        assertArrayEquals(expected[i], product.rowView(i), shape);
                    }
                }
            });
        }
    }
}
