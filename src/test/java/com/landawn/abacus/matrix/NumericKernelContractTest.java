package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Random;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class NumericKernelContractTest extends MatrixTestSupport {

    @ParameterizedTest
    @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
    void checkedLongArithmeticMatchesScalarOperationsAcrossChunks(final ParallelMode mode) {
        Matrices.setParallelMode(mode);
        final Random random = new Random(81);
        // After the separately checked first cell, leave a full chunk and a short tail.
        final long[] left = new long[1 + 16_384 + 7];
        final long[] right = new long[left.length];
        final long[] sum = new long[left.length];
        final long[] difference = new long[left.length];
        for (int i = 0; i < left.length; i++) {
            left[i] = random.nextLong() >> 1;
            right[i] = random.nextLong() >> 1;
            sum[i] = Math.addExact(left[i], right[i]);
            difference[i] = Math.subtractExact(left[i], right[i]);
        }

        final LongMatrix a = LongMatrix.wrap(left);
        final LongMatrix b = LongMatrix.wrap(right);
        assertArrayEquals(sum, a.addExact(b).rowView(0));
        assertArrayEquals(difference, a.subtractExact(b).rowView(0));

        for (final int index : new int[] { 0, 1, 16_384, 16_385, left.length - 1 }) {
            for (final long limit : new long[] { Long.MIN_VALUE, Long.MAX_VALUE }) {
                left[index] = limit;
                right[index] = limit < 0 ? -1 : 1;
                assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> a.addExact(b)).getMessage());
                right[index] = -right[index];
                assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> a.subtractExact(b)).getMessage());
            }
            left[index] = right[index] = 0L;
        }
    }

    @ParameterizedTest
    @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
    void widenedFloatProductPreservesTermOrderAcrossBlocksAndTail(final ParallelMode mode) {
        Matrices.setParallelMode(mode);
        checkWidenedFloatProduct(32);
        checkWidenedFloatProduct(8193);
    }

    private static void checkWidenedFloatProduct(final int width) {
        // Four groups of four terms and a three-term tail. The narrow block processes four rows together.
        final float[][] left = new float[5][19];
        final float[][] right = new float[19][width];
        final Random random = new Random(19);
        for (int k = 0; k < right.length; k++) {
            for (int i = 1; i < left.length; i++) {
                left[i][k] = random.nextFloat(-10, 10);
            }
            for (int j = 0; j < right[k].length; j++) {
                right[k][j] = random.nextFloat(-10, 10);
            }
        }
        // A zero left factor still participates. Cancellation crosses both block and tail boundaries.
        right[2][0] = Float.POSITIVE_INFINITY;
        right[18][1] = Float.NaN;
        left[1][7] = left[1][8] = left[1][9] = 1;
        right[7][2] = Float.MAX_VALUE;
        right[8][2] = 1;
        right[9][2] = -Float.MAX_VALUE;
        left[2][15] = left[2][16] = 1;
        right[15][3] = Float.MAX_VALUE;
        right[16][3] = -Float.MAX_VALUE;

        final DoubleMatrix product = FloatMatrix.wrap(left).matrixMultiplyWidened(FloatMatrix.wrap(right));
        for (int i = 0; i < left.length; i++) {
            final double[] expected = new double[right[0].length];
            for (int j = 0; j < expected.length; j++) {
                for (int k = 0; k < right.length; k++) {
                    expected[j] += (double) left[i][k] * right[k][j];
                }
            }
            assertArrayEquals(expected, product.rowView(i));
        }
    }
}
