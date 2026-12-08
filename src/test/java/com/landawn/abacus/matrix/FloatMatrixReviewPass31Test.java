package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

/**
 * Review pass 31 of {@link FloatMatrix}: pins the corrected Javadoc claims (the {@code char} widening example, the
 * exactness limit of the "no numeric ranges" workaround, the owned storage of {@code from(int[][])}) and the documented
 * IEEE-754 contract of {@link FloatMatrix#matrixMultiply(FloatMatrix)}.
 */
class FloatMatrixReviewPass31Test extends MatrixTestSupport {

    /** The corrected {@code from(char[][])} example: every 16-bit code unit widens exactly, up to {@code Character.MAX_VALUE}. */
    @Test
    void fromCharArrayExampleWidensCharacterMaxValueExactly() {
        final FloatMatrix matrix = FloatMatrix.from(new char[][] { { 'A', 'B' }, { '0', Character.MAX_VALUE } });

        assertEquals(65.0f, matrix.get(0, 0));
        assertEquals(48.0f, matrix.get(1, 0));
        assertEquals(65535.0f, matrix.get(1, 1));
    }

    /** The class Javadoc's "no numeric ranges" workaround is exact only up to 2^24, after which neighbors collide. */
    @Test
    void widenedIntRangeIsExactOnlyUpToTwoToThe24() {
        assertArrayEquals(new float[] { -16_777_216f, -16_777_215f, -1f, 0f, 16_777_215f, 16_777_216f },
                IntMatrix.wrap(new int[][] { { -16_777_216, -16_777_215, -1, 0, 16_777_215, 16_777_216 } }).toFloatMatrix().rowCopy(0));

        final float[] beyond = IntMatrix.range(16_777_216, 16_777_220).toFloatMatrix().rowCopy(0);

        assertArrayEquals(new float[] { 1.6777216E7f, 1.6777216E7f, 1.6777218E7f, 1.677722E7f }, beyond);
    }

    /** {@code from(int[][])} now documents, like the other {@code from} overloads, that the result owns fresh storage. */
    @Test
    void fromIntArrayOwnsFreshStorageForEveryShape() {
        final int[][] single = { { 1, 2, 3 } };
        final FloatMatrix fromSingle = FloatMatrix.from(single);
        single[0][0] = 9;
        assertEquals(1.0f, fromSingle.get(0, 0));

        final int[][] multi = { { 1, 2 }, { 3, 4 } };
        final FloatMatrix fromMulti = FloatMatrix.from(multi);
        multi[1][1] = 9;
        multi[1] = new int[] { 7, 7 };
        assertEquals(4.0f, fromMulti.get(1, 1));
        assertEquals(3.0f, fromMulti.get(1, 0));

        final FloatMatrix rowsOnly = FloatMatrix.from(new int[3][0]);
        assertEquals(3, rowsOnly.rowCount());
        assertEquals(0, rowsOnly.columnCount());
        assertNotSame(rowsOnly.rowView(0), rowsOnly.rowView(1));
    }

    private static float special(final Random random) {
        switch (random.nextInt(14)) {
            case 0:
                return 0.0f;
            case 1:
                return -0.0f;
            case 2:
                return Float.NaN;
            case 3:
                return Float.POSITIVE_INFINITY;
            case 4:
                return Float.NEGATIVE_INFINITY;
            case 5:
                return Float.MIN_VALUE;
            case 6:
                return Float.MAX_VALUE;
            default:
                return (float) ((random.nextDouble() - 0.5) * Math.pow(10, random.nextInt(16) - 8));
        }
    }

    private static FloatMatrix randomMatrix(final int rows, final int columns, final Random random) {
        final float[][] values = new float[rows][columns];

        for (final float[] row : values) {
            for (int j = 0; j < columns; j++) {
                row[j] = special(random);
            }
        }

        return FloatMatrix.wrap(values);
    }

    private static FloatMatrix under(final ParallelMode mode, final Supplier<FloatMatrix> supplier) {
        final FloatMatrix[] result = new FloatMatrix[1];
        Matrices.runWithParallelMode(mode, () -> result[0] = supplier.get());
        return result[0];
    }

    /**
     * Pins the documented {@code matrixMultiply} contract: every cell equals a plain {@code +0.0f}-seeded, ascending-k
     * float dot product without skipped zero terms (so {@code 0.0f * NaN} and {@code 0.0f * Infinity} still yield NaN),
     * in both modes, across the single-column, 4-row-unrolled, plain-row and wider-than-4096-column kernel paths.
     * NaN payloads are not part of the contract, so cells compare with {@link Float#floatToIntBits(float)}.
     */
    @Test
    void matrixMultiplyMatchesPlainAscendingDotProductWithSpecialValues() {
        final Random random = new Random(31);
        final int[][] shapes = { { 1, 40, 1 }, { 7, 30, 1 }, { 9, 17, 5 }, { 6, 3, 4100 }, { 3, 2, 5000 }, { 33, 12, 70 } };

        for (final int[] shape : shapes) {
            final FloatMatrix left = randomMatrix(shape[0], shape[1], random);
            final FloatMatrix right = randomMatrix(shape[1], shape[2], random);
            final FloatMatrix sequential = under(ParallelMode.FORCE_OFF, () -> left.matrixMultiply(right));
            final FloatMatrix parallel = under(ParallelMode.FORCE_ON, () -> left.matrixMultiply(right));

            for (int i = 0; i < shape[0]; i++) {
                for (int j = 0; j < shape[2]; j++) {
                    float sum = 0.0f;

                    for (int k = 0; k < shape[1]; k++) {
                        sum += left.get(i, k) * right.get(k, j);
                    }

                    final String cell = shape[0] + "x" + shape[1] + "x" + shape[2] + " cell " + i + ", " + j;
                    assertEquals(Float.floatToIntBits(sum), Float.floatToIntBits(sequential.get(i, j)), "sequential " + cell);
                    assertEquals(Float.floatToIntBits(sum), Float.floatToIntBits(parallel.get(i, j)), "parallel " + cell);
                }
            }
        }

        final FloatMatrix zeroTimesNaN = FloatMatrix.wrap(new float[][] { { 0.0f, 1.0f } })
                .matrixMultiply(FloatMatrix.wrap(new float[][] { { Float.NaN, Float.POSITIVE_INFINITY }, { 2.0f, 3.0f } }));
        assertTrue(Float.isNaN(zeroTimesNaN.get(0, 0)));
        assertTrue(Float.isNaN(zeroTimesNaN.get(0, 1)));
    }
}
