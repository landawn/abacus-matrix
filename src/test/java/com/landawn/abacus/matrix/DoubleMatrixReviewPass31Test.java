package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;

/**
 * Review pass 31 of {@link DoubleMatrix}: pins the behavior behind the Javadoc corrections made in this pass.
 */
class DoubleMatrixReviewPass31Test extends MatrixTestSupport {

    /** {@code from(int[][])} now documents the widening as exact; every int, the extremes included, must round-trip. */
    @Test
    void fromIntArrayIsExactAtTheIntExtremes() {
        final int[] values = { Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE - 1, Integer.MIN_VALUE + 1, (1 << 30) + 1, -1 };
        final DoubleMatrix single = DoubleMatrix.from(values);
        final DoubleMatrix multi = DoubleMatrix.from(values, values.clone());

        for (int j = 0; j < values.length; j++) {
            assertEquals(values[j], (int) single.get(0, j), "single-row column " + j);
            assertEquals(values[j], (long) multi.get(1, j), "multi-row column " + j);
            assertEquals((double) values[j], multi.get(0, j), 0.0, "multi-row column " + j);
        }

        // The rendered values used in the Javadoc example.
        assertEquals("2.147483647E9", String.valueOf(single.get(0, 0)));
        assertEquals("-2.147483648E9", String.valueOf(single.get(0, 1)));
    }

    /**
     * The four-row unrolled multiply kernel now covers results up to 4096 columns (it stopped at 2048). Every cell must
     * still be the ascending-k sum from {@code +0.0}, NaN and signed zeros included, on both sides of both boundaries,
     * with unroll remainders (5 and 7 rows), sequentially and in parallel.
     */
    @Test
    void unrolledProductMatchesAscendingInnerSumAcrossTheWidthBoundaries() {
        final java.util.Random random = new java.util.Random(31);

        for (final int width : new int[] { 2048, 2049, 3000, 4096, 4097 }) {
            for (final int rows : new int[] { 5, 7 }) {
                final int inner = 3;
                final double[][] l = new double[rows][inner];
                final double[][] r = new double[inner][width];

                for (final double[] row : l) {
                    for (int k = 0; k < inner; k++) {
                        row[k] = random.nextInt(10) == 0 ? -0.0 : random.nextDouble() * 2 - 1;
                    }
                }

                for (final double[] row : r) {
                    for (int j = 0; j < width; j++) {
                        final int pick = random.nextInt(50);
                        row[j] = pick == 0 ? Double.NaN : pick == 1 ? Double.POSITIVE_INFINITY : pick == 2 ? -0.0 : random.nextDouble() * 1e3;
                    }
                }

                final DoubleMatrix left = DoubleMatrix.wrap(l);
                final DoubleMatrix right = DoubleMatrix.wrap(r);
                final DoubleMatrix sequential = left.matrixMultiply(right);
                final DoubleMatrix[] parallel = new DoubleMatrix[1];
                Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> parallel[0] = left.matrixMultiply(right));

                for (int i = 0; i < rows; i++) {
                    for (int j = 0; j < width; j++) {
                        double expected = 0.0;

                        for (int k = 0; k < inner; k++) {
                            expected += l[i][k] * r[k][j];
                        }

                        final String at = "width " + width + ", rows " + rows + " (" + i + "," + j + ")";
                        assertEquals(Double.doubleToLongBits(expected), Double.doubleToLongBits(sequential.get(i, j)), at);
                        assertEquals(Double.doubleToLongBits(expected), Double.doubleToLongBits(parallel[0].get(i, j)), at + " parallel");
                    }
                }
            }
        }
    }

    /** {@code hashCode()} now documents doubleToLongBits semantics: equal (per equals) matrices hash alike. */
    @Test
    void hashCodeFollowsDoubleToLongBitsLikeEquals() {
        final double otherNaN = Double.longBitsToDouble(0x7ff8_0000_0000_0001L);
        final double negativeNaN = Double.longBitsToDouble(0xfff8_0000_0000_0000L);
        final DoubleMatrix canonical = DoubleMatrix.wrap(new double[][] { { Double.NaN, 1.0 }, { 2.0, Double.NaN } });
        final DoubleMatrix payloads = DoubleMatrix.wrap(new double[][] { { otherNaN, 1.0 }, { 2.0, negativeNaN } });

        assertEquals(canonical, payloads);
        assertEquals(canonical.hashCode(), payloads.hashCode());

        final DoubleMatrix positiveZero = DoubleMatrix.wrap(new double[][] { { 0.0, 1.0 } });
        final DoubleMatrix negativeZero = DoubleMatrix.wrap(new double[][] { { -0.0, 1.0 } });

        assertNotEquals(positiveZero, negativeZero);
        assertEquals(java.util.Arrays.hashCode(new double[] { 0.0, 1.0 }) + 31, positiveZero.hashCode());
        assertEquals(java.util.Arrays.hashCode(new double[] { -0.0, 1.0 }) + 31, negativeZero.hashCode());
        assertNotEquals(positiveZero.hashCode(), negativeZero.hashCode());
    }
}
