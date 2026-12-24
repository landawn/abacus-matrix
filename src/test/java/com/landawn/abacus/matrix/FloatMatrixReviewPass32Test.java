package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Random;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Products of {@link FloatMatrix} must add their terms in ascending inner-index order, however the kernels split the work. */
class FloatMatrixReviewPass32Test extends MatrixTestSupport {

    /**
     * Result widths on both sides of the switch between the two kernels, one to three leftover rows, inner lengths that are not
     * a multiple of four, and inner lengths that need several blocks of right-hand rows (504 rows at width 130, 652 at
     * width 100, 8 at width 9000).
     */
    private static final int[][] SHAPES = { { 1, 13, 300 }, { 2, 3, 2 }, { 3, 11, 9 }, { 5, 4, 31 }, { 5, 4, 32 }, { 6, 7, 33 }, { 7, 3, 40 }, { 70, 9, 129 },
            { 6, 1030, 130 }, { 7, 1400, 100 }, { 5, 6, 8192 }, { 2, 21, 9000 } };

    @ParameterizedTest
    @EnumSource(ParallelMode.class)
    void productsMatchAnAscendingDotProductAcrossInnerBlocks(final ParallelMode mode) {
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
        final float[][] right = new float[8][40];
        right[1][5] = Float.NaN;
        right[6][7] = Float.POSITIVE_INFINITY;

        for (final ParallelMode mode : ParallelMode.values()) {
            check(new float[2][8], right, mode);
            assertEquals(Float.NaN, FloatMatrix.wrap(new float[2][8]).matrixMultiply(FloatMatrix.wrap(right)).get(1, 7));
        }
    }

    private static void check(final float[][] left, final float[][] right, final ParallelMode mode) {
        Matrices.setParallelMode(mode);
        final FloatMatrix leftMatrix = FloatMatrix.wrap(left);
        final FloatMatrix rightMatrix = FloatMatrix.wrap(right);
        final FloatMatrix product = leftMatrix.matrixMultiply(rightMatrix);
        final DoubleMatrix widened = leftMatrix.matrixMultiplyWidened(rightMatrix);
        final int columns = right[0].length;

        for (int i = 0; i < left.length; i++) {
            for (int j = 0; j < columns; j++) {
                float sum = 0.0f;
                double widenedSum = 0.0;

                for (int k = 0; k < right.length; k++) {
                    sum += left[i][k] * right[k][j];
                    widenedSum += (double) left[i][k] * right[k][j];
                }

                if (Float.floatToIntBits(sum) != Float.floatToIntBits(product.get(i, j))
                        || Double.doubleToLongBits(widenedSum) != Double.doubleToLongBits(widened.get(i, j))) {
                    final String cell = left.length + "x" + right.length + "x" + columns + " cell " + i + ", " + j;
                    assertEquals(sum, product.get(i, j), cell);
                    assertEquals(widenedSum, widened.get(i, j), "widened " + cell);
                }
            }
        }
    }

    private static float[][] randomRows(final int rowCount, final int columnCount, final Random random, final boolean withSpecialValues) {
        final float[][] rows = new float[rowCount][columnCount];

        for (final float[] row : rows) {
            for (int j = 0; j < columnCount; j++) {
                // Widely spread magnitudes make the rounded sum depend on the order of the terms.
                row[j] = (float) ((random.nextDouble() - 0.5) * Math.pow(10, random.nextInt(8) - 4));

                if (withSpecialValues) {
                    switch (random.nextInt(2000)) {
                        case 0 -> row[j] = Float.NaN;
                        case 1 -> row[j] = Float.POSITIVE_INFINITY;
                        case 2 -> row[j] = Float.NEGATIVE_INFINITY;
                        case 3, 4, 5, 6, 7, 8, 9, 10 -> row[j] = -0.0f;
                        case 11, 12, 13, 14, 15, 16, 17, 18 -> row[j] = 0.0f;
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
