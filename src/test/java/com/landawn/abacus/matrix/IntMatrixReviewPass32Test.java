package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.util.Random;
import java.util.function.BinaryOperator;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.TestBase;

/**
 * Tests for the exact operations of {@link IntMatrix}: overflow detection and messages of
 * {@link IntMatrix#addExact(IntMatrix)} and {@link IntMatrix#subtractExact(IntMatrix)}, and exact matrix-vector
 * products whose sums may exceed {@code long}.
 */
class IntMatrixReviewPass32Test extends TestBase {

    private static final ParallelMode[] MODES = { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON };

    /** Enough failing calls for the JIT compiler to replace a hot {@code Math.xxxExact} exception with a shared one. */
    private static final int HOT_CALLS = 40_000;

    /** The number of cells that addExact and subtractExact compute between two overflow checks. */
    private static final int ELEMENTWISE_CHUNK = 16384;

    /** The longest right-hand column that is copied as a whole. */
    private static final int VECTOR_CHUNK = 1 << 16;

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

    private static void assertMessageStaysWhenHot(final String expected, final Supplier<IntMatrix> operation) {
        for (int i = 0; i < HOT_CALLS; i++) {
            String message = "no exception";

            try {
                operation.get();
            } catch (final ArithmeticException e) {
                message = e.getMessage();
            }

            // Not assertEquals on every call: the loop has to be hot.
            if (!expected.equals(message)) {
                assertEquals(expected, message, "call " + i);
            }
        }
    }

    private static IntMatrix rowWithLast(final int columnCount, final int last) {
        final int[][] rows = new int[1][columnCount];
        rows[0][columnCount - 1] = last;
        return IntMatrix.wrap(rows);
    }

    @Test
    public void addExactAndSubtractExactKeepTheirMessageInHotCode() {
        for (final int columnCount : new int[] { 1, 2, 147 }) {
            final IntMatrix max = rowWithLast(columnCount, Integer.MAX_VALUE);
            final IntMatrix min = rowWithLast(columnCount, Integer.MIN_VALUE);
            final IntMatrix one = rowWithLast(columnCount, 1);

            assertMessageStaysWhenHot("integer overflow", () -> max.addExact(one));
            assertMessageStaysWhenHot("integer overflow", () -> min.subtractExact(one));
        }
    }

    @Test
    public void oneByOneMatrixMultiplyExactKeepsItsMessageInHotCode() {
        final IntMatrix left = IntMatrix.wrap(new int[][] { { Integer.MIN_VALUE } });
        final IntMatrix right = IntMatrix.wrap(new int[][] { { -1 } });

        assertMessageStaysWhenHot("integer overflow", () -> left.matrixMultiplyExact(right));
        assertEquals(Integer.MIN_VALUE, left.matrixMultiplyExact(IntMatrix.wrap(new int[][] { { 1 } })).get(0, 0));
    }

    /** Checks every pair of boundary values, at the first cell and at a later one, against the exact result. */
    @Test
    public void addExactAndSubtractExactAcceptExactlyTheIntRange() {
        final int[] values = { Integer.MIN_VALUE, Integer.MIN_VALUE + 1, -1, 0, 1, Integer.MAX_VALUE - 1, Integer.MAX_VALUE };

        for (final int x : values) {
            for (final int y : values) {
                for (final int columnCount : new int[] { 1, 2, 16, 17, 18, 40 }) {
                    final IntMatrix left = rowWithLast(columnCount, x);
                    final IntMatrix right = rowWithLast(columnCount, y);

                    for (final ParallelMode mode : MODES) {
                        assertCell((long) x + y, columnCount, mode, IntMatrix::addExact, left, right);
                        assertCell((long) x - y, columnCount, mode, IntMatrix::subtractExact, left, right);
                    }
                }
            }
        }
    }

    private static void assertCell(final long exact, final int columnCount, final ParallelMode mode, final BinaryOperator<IntMatrix> operation,
            final IntMatrix left, final IntMatrix right) {
        if (exact == (int) exact) {
            assertEquals(exact, under(mode, () -> operation.apply(left, right)).get(0, columnCount - 1));
        } else {
            assertEquals("integer overflow", assertThrows(ArithmeticException.class, () -> under(mode, () -> operation.apply(left, right))).getMessage());
        }
    }

    @Test
    public void addExactAndSubtractExactFindASingleOverflowOnEitherSideOfAChunkBoundary() {
        final int columnCount = 2 * ELEMENTWISE_CHUNK + 3;
        final int[] columns = { 0, 1, ELEMENTWISE_CHUNK - 1, ELEMENTWISE_CHUNK, ELEMENTWISE_CHUNK + 1, 2 * ELEMENTWISE_CHUNK, 2 * ELEMENTWISE_CHUNK + 1,
                columnCount - 1 };

        for (final int column : columns) {
            final int[][] left = new int[2][columnCount];
            final int[][] right = new int[2][columnCount];
            right[1][column] = 1;

            for (final ParallelMode mode : MODES) {
                left[1][column] = Integer.MAX_VALUE;
                assertThrows(ArithmeticException.class, () -> under(mode, () -> IntMatrix.wrap(left).addExact(IntMatrix.wrap(right))));
                assertEquals(Integer.MAX_VALUE - 1, under(mode, () -> IntMatrix.wrap(left).subtractExact(IntMatrix.wrap(right))).get(1, column));

                left[1][column] = Integer.MIN_VALUE;
                assertThrows(ArithmeticException.class, () -> under(mode, () -> IntMatrix.wrap(left).subtractExact(IntMatrix.wrap(right))));
                assertEquals(Integer.MIN_VALUE + 1, under(mode, () -> IntMatrix.wrap(left).addExact(IntMatrix.wrap(right))).get(1, column));
            }
        }
    }

    /**
     * Compares both exact matrix-vector products with {@link BigInteger}, with operands at the ends of the int range so
     * that partial sums leave the long range. Some rows cancel back into range and some do not.
     */
    @Test
    public void exactMatrixVectorProductsMatchBigInteger() {
        final Random random = new Random(32);
        final int[] extremes = { Integer.MIN_VALUE, Integer.MIN_VALUE + 1, Integer.MAX_VALUE, -1, 0, 1 };
        final int[] outcomes = new int[3];

        for (int round = 0; round < 1500; round++) {
            final int rowCount = 1 + random.nextInt(4);
            final int innerCount = 2 + random.nextInt(9);
            final int[][] left = new int[rowCount][innerCount];
            final int[][] right = new int[innerCount][1];

            for (final int[] row : right) {
                row[0] = extremes[random.nextInt(extremes.length)];
            }

            for (final int[] row : left) {
                for (int k = 0; k < innerCount; k++) {
                    row[k] = extremes[random.nextInt(extremes.length)];
                }

                // Half of the rows repeat a term with the opposite sign, so that large terms cancel.
                if (random.nextBoolean()) {
                    for (int k = 0; k + 1 < innerCount; k += 2) {
                        right[k + 1][0] = right[k][0];
                        row[k + 1] = row[k] == Integer.MIN_VALUE ? Integer.MAX_VALUE : -row[k];
                    }
                }
            }

            outcomes[assertExactProducts(left, right)]++;
        }

        for (final int count : outcomes) {
            assertTrue(count > 50, "every outcome must be covered");
        }
    }

    /** Covers a right-hand column copied as a whole and one that is too long for that. */
    @Test
    public void exactMatrixVectorProductsCancelAroundTheVectorChunk() {
        for (final int innerCount : new int[] { VECTOR_CHUNK - 1, VECTOR_CHUNK, VECTOR_CHUNK + 1 }) {
            final int[][] left = new int[3][innerCount];
            final int[][] right = new int[innerCount][1];

            for (int k = 0; k < innerCount; k++) {
                right[k][0] = Integer.MIN_VALUE;
            }

            // The first half reaches 2^77 and the second half cancels it, up to the last few terms.
            for (int k = 0; k < innerCount / 2; k++) {
                left[0][k] = Integer.MIN_VALUE + 1;
                left[0][innerCount / 2 + k] = Integer.MAX_VALUE;
                left[2][k] = k % 2 == 0 ? 7 : -7;
            }

            left[1][innerCount - 1] = 1;
            assertExactProducts(left, right);

            // Three terms of 2^62 leave the long range.
            left[2][innerCount - 3] = Integer.MIN_VALUE;
            left[2][innerCount - 2] = Integer.MIN_VALUE;
            left[2][innerCount - 1] = Integer.MIN_VALUE;
            assertEquals(2, assertExactProducts(left, right));
        }
    }

    /** A cell that exceeds {@code long} decides the message even if an earlier row only exceeds {@code int}. */
    @Test
    public void longOverflowInALaterRowTakesPrecedence() {
        final int[][] right = { { Integer.MIN_VALUE }, { Integer.MIN_VALUE } };
        final int[][] left = { { 2, 0 }, { 0, 0 }, { 1, 0 }, { Integer.MIN_VALUE, Integer.MIN_VALUE } };

        assertEquals(2, assertExactProducts(left, right));

        // The sum of the last row is 2^31, so it only exceeds int.
        assertEquals(1, assertExactProducts(new int[][] { { 1, 0 }, { Integer.MIN_VALUE, Integer.MAX_VALUE } }, right));
    }

    /**
     * Checks both exact products in every mode.
     *
     * @return 0 if every cell fits in an int, 1 if every cell fits in a long, otherwise 2
     */
    private static int assertExactProducts(final int[][] left, final int[][] right) {
        final BigInteger[] expected = new BigInteger[left.length];
        int outcome = 0;

        for (int i = 0; i < left.length; i++) {
            BigInteger sum = BigInteger.ZERO;

            for (int k = 0; k < right.length; k++) {
                sum = sum.add(BigInteger.valueOf((long) left[i][k] * right[k][0]));
            }

            expected[i] = sum;

            if (sum.compareTo(LONG_MIN) < 0 || sum.compareTo(LONG_MAX) > 0) {
                outcome = 2;
            } else if (sum.compareTo(INT_MIN) < 0 || sum.compareTo(INT_MAX) > 0) {
                outcome = Math.max(outcome, 1);
            }
        }

        final IntMatrix a = IntMatrix.wrap(left);
        final IntMatrix b = IntMatrix.wrap(right);

        for (final ParallelMode mode : MODES) {
            if (outcome == 2) {
                assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> under(mode, () -> a.matrixMultiplyWidenedExact(b))).getMessage());
            } else {
                final LongMatrix product = under(mode, () -> a.matrixMultiplyWidenedExact(b));

                for (int i = 0; i < expected.length; i++) {
                    assertEquals(expected[i].longValueExact(), product.get(i, 0));
                }
            }

            if (outcome == 0) {
                final IntMatrix product = under(mode, () -> a.matrixMultiplyExact(b));

                for (int i = 0; i < expected.length; i++) {
                    assertEquals(expected[i].intValueExact(), product.get(i, 0));
                }
            } else {
                assertEquals(outcome == 2 ? "long overflow" : "integer overflow",
                        assertThrows(ArithmeticException.class, () -> under(mode, () -> a.matrixMultiplyExact(b))).getMessage());
            }
        }

        return outcome;
    }
}
