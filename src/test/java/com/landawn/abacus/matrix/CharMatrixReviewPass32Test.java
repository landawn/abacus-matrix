package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * Exact matrix-vector products of {@link CharMatrix} on both sides of the sizes at which the right-hand column is packed
 * as a whole: 16 rows, and 256 (parallel) or 2,049 (sequential) inner cells.
 */
class CharMatrixReviewPass32Test extends MatrixTestSupport {

    private static final int[] ROWS = { 2, 15, 16, 17, 100 };
    private static final int[] INNER = { 255, 256, 257, 2048, 2049, 9000 };

    private static CharMatrix multiplyExact(final ParallelMode mode, final CharMatrix left, final CharMatrix right) {
        return Matrices.callWithParallelMode(mode, () -> left.matrixMultiplyExact(right));
    }

    private static void assertOverflow(final long sum, final ParallelMode mode, final char[][] left, final char[][] right, final String label) {
        final ArithmeticException e = assertThrows(ArithmeticException.class, () -> multiplyExact(mode, CharMatrix.wrap(left), CharMatrix.wrap(right)), label);

        // A parallel stream may rethrow a copy that carries the original as its cause.
        final Throwable original = e.getCause() instanceof ArithmeticException ? e.getCause() : e;
        assertEquals("char overflow: " + sum, original.getMessage(), label);
    }

    @Test
    void exactVectorProductsMatchTheirReferenceAroundThePackingThresholds() {
        final Random rnd = new Random(32);

        for (final int rows : ROWS) {
            for (final int inner : INNER) {
                // Every right-hand value takes part in a sum that stays within the char range.
                final char[][] right = new char[inner][1];
                for (final char[] row : right) {
                    row[0] = (char) rnd.nextInt(4);
                }
                right[inner - 1][0] = 1;

                final char[][] left = new char[rows][inner];
                final int[] expected = new int[rows];
                for (int i = 0; i < rows; i++) {
                    // Row 1 stays zero. The last cell brings the other sums to at least 32,768.
                    if (i != 1) {
                        for (int k = 0; k < inner - 1; k++) {
                            left[i][k] = (char) rnd.nextInt(3);
                            expected[i] += left[i][k] * right[k][0];
                        }

                        final int target = i == 0 ? Character.MAX_VALUE : Math.max(expected[i], 32768 + i);
                        left[i][inner - 1] = (char) (target - expected[i]);
                        expected[i] = target;
                    }
                }

                for (final ParallelMode mode : ParallelMode.values()) {
                    final CharMatrix product = multiplyExact(mode, CharMatrix.wrap(left), CharMatrix.wrap(right));
                    final String label = mode + " " + rows + " x " + inner;

                    assertEquals(rows, product.rowCount(), label);
                    assertEquals(1, product.columnCount(), label);

                    for (int i = 0; i < rows; i++) {
                        assertEquals(expected[i], product.get(i, 0), label + " row " + i);
                    }

                    assertNotSame(product.rowView(0), product.rowView(1), label);
                }
            }
        }
    }

    @Test
    void exactVectorProductsReportAnOverflowInAnyRow() {
        for (final int rows : ROWS) {
            for (final int inner : INNER) {
                final char[][] right = new char[inner][1];
                right[0][0] = Character.MAX_VALUE;
                right[inner - 1][0] = Character.MAX_VALUE;

                for (final int badRow : new int[] { 0, rows / 2, rows - 1 }) {
                    final char[][] left = new char[rows][inner];

                    for (final ParallelMode mode : ParallelMode.values()) {
                        final String label = mode + " " + rows + " x " + inner + " bad row " + badRow;

                        left[badRow][0] = 0;
                        left[badRow][inner - 1] = 2;
                        assertOverflow(131070L, mode, left, right, label);

                        // Each product exceeds the int range.
                        left[badRow][0] = Character.MAX_VALUE;
                        left[badRow][inner - 1] = Character.MAX_VALUE;
                        assertOverflow(2 * 65535L * 65535L, mode, left, right, label);
                    }
                }
            }
        }
    }

    @Test
    void sequentialVectorProductsReportTheFirstOverflow() {
        for (final int inner : INNER) {
            final char[][] left = new char[20][inner];
            final char[][] right = new char[inner][1];
            right[inner - 1][0] = 2;
            left[7][inner - 1] = 40000;
            left[8][inner - 1] = 50000;

            assertOverflow(80000L, ParallelMode.FORCE_OFF, left, right, "20 x " + inner);
        }
    }
}
