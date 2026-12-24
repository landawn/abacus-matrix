package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * Exact matrix-vector products of {@link ShortMatrix} on both sides of the sizes at which the right-hand column is packed
 * as a whole: 16 rows, and 256 (parallel) or 2,049 (sequential) inner cells.
 */
class ShortMatrixReviewPass32Test extends MatrixTestSupport {

    private static final int[] ROWS = { 1, 2, 15, 16, 17, 100 };
    private static final int[] INNER = { 255, 256, 257, 2048, 2049, 9000 };

    private static ShortMatrix multiplyExact(final ParallelMode mode, final ShortMatrix left, final ShortMatrix right) {
        return Matrices.callWithParallelMode(mode, () -> left.matrixMultiplyExact(right));
    }

    /** The final sum of a row; the first and last rows reach the ends of the {@code short} range. */
    private static int target(final int row, final int rows) {
        return row == 0 ? Short.MIN_VALUE : row == rows - 1 ? Short.MAX_VALUE : row * 300 - 15000;
    }

    @Test
    void exactVectorProductsMatchTheirTargetsAroundThePackingThresholds() {
        final Random rnd = new Random(32);

        for (final int rows : ROWS) {
            for (final int inner : INNER) {
                // Equal pairs of right-hand cells let each left row cancel its own large products.
                final short[][] right = new short[inner][1];

                for (int k = 0; k < inner; k++) {
                    right[k][0] = (k & 1) == 0 ? (short) rnd.nextInt(1 << 16) : right[k - 1][0];
                }

                right[inner - 1][0] = 1;

                final short[][] left = new short[rows][inner];

                for (int i = 0; i < rows; i++) {
                    for (int k = 0; k + 1 < inner - 1; k += 2) {
                        left[i][k] = (short) (rnd.nextInt((1 << 16) - 1) - Short.MAX_VALUE);
                        left[i][k + 1] = (short) -left[i][k];
                    }

                    left[i][inner - 1] = (short) target(i, rows);
                }

                for (final ParallelMode mode : ParallelMode.values()) {
                    final ShortMatrix product = multiplyExact(mode, ShortMatrix.wrap(left), ShortMatrix.wrap(right));
                    final String label = mode + " " + rows + " x " + inner;

                    assertEquals(rows, product.rowCount(), label);
                    assertEquals(1, product.columnCount(), label);

                    for (int i = 0; i < rows; i++) {
                        assertEquals(target(i, rows), product.get(i, 0), label + " row " + i);
                    }

                    if (rows > 1) {
                        assertNotSame(product.rowView(0), product.rowView(1), label);
                    }
                }
            }
        }
    }

    @Test
    void exactVectorProductsReportAnOverflowInAnyRow() {
        for (final int rows : ROWS) {
            for (final int inner : INNER) {
                final short[][] right = new short[inner][1];
                right[inner - 1][0] = 2;

                for (final int badRow : new int[] { 0, rows / 2, rows - 1 }) {
                    final short[][] left = new short[rows][inner];
                    left[badRow][inner - 1] = 1 << 14;

                    for (final ParallelMode mode : ParallelMode.values()) {
                        final String label = mode + " " + rows + " x " + inner + " bad row " + badRow;
                        final ArithmeticException e = assertThrows(ArithmeticException.class,
                                () -> multiplyExact(mode, ShortMatrix.wrap(left), ShortMatrix.wrap(right)), label);

                        // A parallel stream may rethrow a copy that carries the original as its cause.
                        final Throwable original = e.getCause() instanceof ArithmeticException ? e.getCause() : e;
                        assertEquals("short overflow: 32768", original.getMessage(), label);
                    }
                }
            }
        }
    }

    /** A sum of 2^32 is zero in an {@code int}, so only a {@code long} sum reveals the overflow. */
    @Test
    void exactVectorProductsReportASumThatIsZeroAsAnInt() {
        final short[][] left = new short[16][2049];
        final short[][] right = new short[2049][1];

        for (int k = 0; k < 4; k++) {
            left[15][k] = Short.MIN_VALUE;
            right[k][0] = Short.MIN_VALUE;
        }

        for (final ParallelMode mode : ParallelMode.values()) {
            final ArithmeticException e = assertThrows(ArithmeticException.class,
                    () -> multiplyExact(mode, ShortMatrix.wrap(left), ShortMatrix.wrap(right)), mode.toString());

            // A parallel stream may rethrow a copy that carries the original as its cause.
            final Throwable original = e.getCause() instanceof ArithmeticException ? e.getCause() : e;
            assertEquals("short overflow: 4294967296", original.getMessage(), mode.toString());
        }
    }
}
