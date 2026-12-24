package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * Exact matrix-vector products of {@link ByteMatrix} on both sides of the sizes at which the right-hand column is packed
 * as a whole: 16 rows, and 256 (parallel) or 4,097 (sequential) inner cells.
 */
class ByteMatrixReviewPass32Test extends MatrixTestSupport {

    private static final int[] ROWS = { 2, 15, 16, 17, 100 };
    private static final int[] INNER = { 255, 256, 257, 4096, 4097, 9000 };

    private static ByteMatrix multiplyExact(final ParallelMode mode, final ByteMatrix left, final ByteMatrix right) {
        return Matrices.callWithParallelMode(mode, () -> left.matrixMultiplyExact(right));
    }

    private static byte[][] fullRangeColumn(final int length, final Random rnd) {
        final byte[][] column = new byte[length][1];

        for (final byte[] row : column) {
            row[0] = (byte) rnd.nextInt(256);
        }

        // Known values where the left rows below are made to reach their target.
        column[length - 1][0] = 1;
        return column;
    }

    /**
     * Fills a row so that its partial sums leave the byte range and return: each pair of equal factors is followed by its
     * negation against the same pair of right-hand cells, and the last cell sets the final sum.
     */
    private static void fillRow(final byte[] row, final byte[][] column, final int target, final Random rnd) {
        for (int k = 0; k + 1 < row.length - 1; k += 2) {
            column[k + 1][0] = column[k][0];
            row[k] = (byte) (rnd.nextInt(255) - 127);
            row[k + 1] = (byte) -row[k];
        }

        row[row.length - 1] = (byte) target;
    }

    @Test
    void exactVectorProductsMatchTheirTargetsAroundThePackingThresholds() {
        final Random rnd = new Random(32);

        for (final int rows : ROWS) {
            for (final int inner : INNER) {
                final byte[][] right = fullRangeColumn(inner, rnd);
                final byte[][] left = new byte[rows][inner];

                for (int i = 0; i < rows; i++) {
                    // Row 1 stays zero.
                    if (i != 1) {
                        fillRow(left[i], right, i % 256 - 128, rnd);
                    }
                }

                for (final ParallelMode mode : ParallelMode.values()) {
                    final ByteMatrix product = multiplyExact(mode, ByteMatrix.wrap(left), ByteMatrix.wrap(right));
                    final String label = mode + " " + rows + " x " + inner;

                    assertEquals(rows, product.rowCount(), label);
                    assertEquals(1, product.columnCount(), label);

                    for (int i = 0; i < rows; i++) {
                        assertEquals(i == 1 ? 0 : i % 256 - 128, product.get(i, 0), label + " row " + i);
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
                final byte[][] right = new byte[inner][1];
                right[inner - 1][0] = 2;

                for (final int badRow : new int[] { 0, rows / 2, rows - 1 }) {
                    final byte[][] left = new byte[rows][inner];
                    left[badRow][inner - 1] = 64;

                    for (final ParallelMode mode : ParallelMode.values()) {
                        final String label = mode + " " + rows + " x " + inner + " bad row " + badRow;
                        final ArithmeticException e = assertThrows(ArithmeticException.class,
                                () -> multiplyExact(mode, ByteMatrix.wrap(left), ByteMatrix.wrap(right)), label);

                        // A parallel stream may rethrow a copy that carries the original as its cause.
                        final Throwable original = e.getCause() instanceof ArithmeticException ? e.getCause() : e;
                        assertEquals("byte overflow: 128", original.getMessage(), label);
                    }
                }
            }
        }
    }

    /** A sum of 2^32 is zero in an {@code int}, so only a {@code long} sum reveals the overflow. */
    @Test
    void exactVectorProductsReportASumThatIsZeroAsAnInt() {
        final byte[][] left = new byte[16][1 << 18];
        final byte[][] right = new byte[1 << 18][1];

        for (int k = 0; k < 1 << 18; k++) {
            left[15][k] = Byte.MIN_VALUE;
            right[k][0] = Byte.MIN_VALUE;
        }

        for (final ParallelMode mode : ParallelMode.values()) {
            final ArithmeticException e = assertThrows(ArithmeticException.class,
                    () -> multiplyExact(mode, ByteMatrix.wrap(left), ByteMatrix.wrap(right)), mode.toString());

            // A parallel stream may rethrow a copy that carries the original as its cause.
            final Throwable original = e.getCause() instanceof ArithmeticException ? e.getCause() : e;
            assertEquals("byte overflow: 4294967296", original.getMessage(), mode.toString());
        }
    }
}
