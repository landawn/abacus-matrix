package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Random;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Products of {@link DoubleMatrix} must add their terms in ascending inner-index order, however the kernel splits the work. */
class DoubleMatrixReviewPass32Test extends MatrixTestSupport {

    /**
     * Result widths on both sides of the limit for combining four inner indexes (16) and of the limit for sharing one inner
     * index among four rows (4096), one to three leftover rows, inner lengths below four and not a multiple of four, and
     * inner lengths that need several blocks of right-hand rows (252 rows at width 130, 2048 at width 16, 8 at width 5000, and
     * 1924 at width 17, where the cells of a block hold 1927 rows and must be cut to whole groups of four).
     */
    private static final int[][] SHAPES = { { 1, 13, 300 }, { 2, 3, 2 }, { 3, 11, 9 }, { 5, 4, 15 }, { 5, 4, 16 }, { 6, 7, 17 }, { 7, 3, 40 }, { 70, 9, 129 },
            { 6, 517, 130 }, { 7, 2055, 16 }, { 2, 2055, 17 }, { 5, 6, 4096 }, { 2, 21, 5000 } };

    @ParameterizedTest
    @EnumSource(ParallelMode.class)
    void productMatchesAnAscendingDotProductAcrossInnerBlocks(final ParallelMode mode) {
        final Random random = new Random(32);

        for (final int[] shape : SHAPES) {
            check(randomRows(shape[0], shape[1], random, false), randomRows(shape[1], shape[2], random, false), mode);
            // Sprinkle in signed zeros, infinities and NaN.
            check(randomRows(shape[0], shape[1], random, true), randomRows(shape[1], shape[2], random, true), mode);
        }
    }

    /** Random rows hardly ever have four zeros in a row, so a kernel that skipped such a group would go unnoticed. */
    @Test
    void zeroLeftRowsStillPropagateNaNAndInfinity() {
        final double[][] right = new double[8][40];
        right[1][5] = Double.NaN;
        right[6][7] = Double.POSITIVE_INFINITY;

        for (final ParallelMode mode : ParallelMode.values()) {
            check(new double[2][8], right, mode);
            assertEquals(Double.NaN, DoubleMatrix.wrap(new double[2][8]).matrixMultiply(DoubleMatrix.wrap(right)).get(1, 7));
        }
    }

    private static void check(final double[][] left, final double[][] right, final ParallelMode mode) {
        Matrices.setParallelMode(mode);
        final DoubleMatrix product = DoubleMatrix.wrap(left).matrixMultiply(DoubleMatrix.wrap(right));
        final int columns = right[0].length;

        for (int i = 0; i < left.length; i++) {
            for (int j = 0; j < columns; j++) {
                double sum = 0.0;

                for (int k = 0; k < right.length; k++) {
                    sum += left[i][k] * right[k][j];
                }

                // assertEquals tells -0.0 from 0.0 and accepts any NaN for NaN.
                if (Double.doubleToLongBits(sum) != Double.doubleToLongBits(product.get(i, j))) {
                    assertEquals(sum, product.get(i, j), left.length + "x" + right.length + "x" + columns + " cell " + i + ", " + j);
                }
            }
        }
    }

    private static double[][] randomRows(final int rowCount, final int columnCount, final Random random, final boolean withSpecialValues) {
        final double[][] rows = new double[rowCount][columnCount];

        for (final double[] row : rows) {
            for (int j = 0; j < columnCount; j++) {
                // Widely spread magnitudes make the rounded sum depend on the order of the terms.
                row[j] = (random.nextDouble() - 0.5) * Math.pow(10, random.nextInt(8) - 4);

                if (withSpecialValues) {
                    switch (random.nextInt(2000)) {
                        case 0 -> row[j] = Double.NaN;
                        case 1 -> row[j] = Double.POSITIVE_INFINITY;
                        case 2 -> row[j] = Double.NEGATIVE_INFINITY;
                        case 3, 4, 5, 6, 7, 8, 9, 10 -> row[j] = -0.0;
                        case 11, 12, 13, 14, 15, 16, 17, 18 -> row[j] = 0.0;
                        default -> {
                            // Keep the random value.
                        }
                    }
                }
            }
        }

        return rows;
    }
}
