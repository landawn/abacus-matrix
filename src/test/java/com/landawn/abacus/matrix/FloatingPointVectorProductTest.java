package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.Random;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class FloatingPointVectorProductTest extends MatrixTestSupport {

    @ParameterizedTest
    @ValueSource(ints = { 2048, 4096 })
    void tallBlocksReuseEvenASinglePackedChunk(final int chunkSize) {
        assertEquals(0, Matrices.floatingPointVectorPackSize(4, chunkSize + 1, chunkSize));
        assertEquals(0, Matrices.floatingPointVectorPackSize(8, chunkSize, chunkSize));
        assertEquals(0, Matrices.floatingPointVectorPackSize(31, chunkSize, chunkSize));
        assertEquals(chunkSize, Matrices.floatingPointVectorPackSize(8, chunkSize + 1, chunkSize));
        for (final int rows : new int[] { 32, 128, 2048 }) {
            assertEquals(chunkSize - 1, Matrices.floatingPointVectorPackSize(rows, chunkSize - 1, chunkSize));
            assertEquals(chunkSize, Matrices.floatingPointVectorPackSize(rows, chunkSize, chunkSize));
            assertEquals(chunkSize, Matrices.floatingPointVectorPackSize(rows, chunkSize + 1, chunkSize));
        }
    }

    @ParameterizedTest
    @EnumSource(ParallelMode.class)
    void packedAndDirectProductsUseTheSameLeftToRightArithmetic(final ParallelMode mode) {
        Matrices.setParallelMode(mode);
        final Random random = new Random(8119);
        // Exercise partial groups, long direct reads, and both sides of the double and float packing limits.
        final int[][] shapes = { { 1, 2049 }, { 2, 16 }, { 3, 8193 }, { 4, 2048 }, { 4, 8193 }, { 4, 65537 }, { 5, 2049 }, { 6, 4096 }, { 6, 4097 },
                { 7, 8193 }, { 9, 4097 }, { 11, 8193 }, { 31, 2048 }, { 32, 2048 }, { 33, 1 },
                // Many groups reuse a scattered right column, even when the whole column fits in one chunk.
                { 128, 2047 }, { 129, 2048 }, { 130, 2049 }, { 128, 4095 }, { 129, 4096 }, { 130, 4097 } };

        for (final int[] shape : shapes) {
            final int rows = shape[0];
            final int width = shape[1];
            final float[][] left = new float[rows][width];
            final float[][] column = new float[width][1];
            final double[][] doubleLeft = new double[rows][width];
            final double[][] doubleColumn = new double[width][1];

            // Scatter the physical rows without changing the logical order of the values below.
            Collections.shuffle(Arrays.asList(column), random);
            Collections.shuffle(Arrays.asList(doubleColumn), random);

            for (int k = 0; k < width; k++) {
                doubleColumn[k][0] = random.nextDouble() - 0.5;
                column[k][0] = (float) doubleColumn[k][0];

                for (int i = 0; i < rows; i++) {
                    doubleLeft[i][k] = random.nextDouble() - 0.5;
                    left[i][k] = (float) doubleLeft[i][k];
                }
            }

            // An intermediate float multiplication here would overflow even though the widened result is finite.
            left[rows - 1][width - 1] = Float.MAX_VALUE;
            column[width - 1][0] = 2.0f;

            final FloatMatrix matrix = FloatMatrix.wrap(left);
            final FloatMatrix vector = FloatMatrix.wrap(column);
            final FloatMatrix product = matrix.matrixMultiply(vector);
            final DoubleMatrix widened = matrix.matrixMultiplyWidened(vector);
            final DoubleMatrix doubleProduct = DoubleMatrix.wrap(doubleLeft).matrixMultiply(DoubleMatrix.wrap(doubleColumn));

            for (int i = 0; i < rows; i++) {
                float sum = 0;
                double wideSum = 0;
                double doubleSum = 0;
                for (int k = 0; k < width; k++) {
                    sum += left[i][k] * column[k][0];
                    wideSum += (double) left[i][k] * column[k][0];
                    doubleSum += doubleLeft[i][k] * doubleColumn[k][0];
                }

                assertEquals(sum, product.get(i, 0));
                assertEquals(wideSum, widened.get(i, 0));
                assertEquals(doubleSum, doubleProduct.get(i, 0));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ParallelMode.class)
    void aZeroFactorMustStillMultiplyAnInfiniteOrNaNValue(final ParallelMode mode) {
        Matrices.setParallelMode(mode);
        final int width = 8193;

        for (final int rows : new int[] { 2, 3, 4, 6, 7, 9 }) {
            final FloatMatrix left = FloatMatrix.empty().resize(rows, width);
            final FloatMatrix right = FloatMatrix.empty().resize(width, 1);
            left.set(0, 2048, -0.0f);
            right.set(2048, 0, Float.POSITIVE_INFINITY);

            final FloatMatrix product = left.matrixMultiply(right);
            final DoubleMatrix widened = left.matrixMultiplyWidened(right);
            final DoubleMatrix doubles = left.toDoubleMatrix().matrixMultiply(right.toDoubleMatrix());

            for (int i = 0; i < rows; i++) {
                assertTrue(Float.isNaN(product.get(i, 0)));
                assertTrue(Double.isNaN(widened.get(i, 0)));
                assertTrue(Double.isNaN(doubles.get(i, 0)));
            }

            right.set(2048, 0, 0.0f);
            left.set(rows - 1, 4096, Float.NaN);
            assertTrue(Float.isNaN(left.matrixMultiply(right).get(rows - 1, 0)));
            assertTrue(Double.isNaN(left.matrixMultiplyWidened(right).get(rows - 1, 0)));
            assertTrue(Double.isNaN(left.toDoubleMatrix().matrixMultiply(right.toDoubleMatrix()).get(rows - 1, 0)));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 2, 3, 4, 5, 6, 7 })
    void partialGroupsKeepPositiveZeroAndCarryThePreviousSumAcrossChunks(final int rows) {
        final int width = 8193;
        final float[][] left = new float[rows][width];
        final float[][] right = new float[width][1];
        for (final float[] row : right) {
            row[0] = 1;
        }
        Arrays.fill(left[0], -0.0f);
        for (int i = 1; i < rows; i++) {
            // Summing the last two terms separately would round away i in both precisions.
            left[i][4095] = Float.MAX_VALUE;
            left[i][4096] = -Float.MAX_VALUE;
            left[i][4097] = i;
        }
        final FloatMatrix matrix = FloatMatrix.wrap(left);
        final FloatMatrix column = FloatMatrix.wrap(right);
        final FloatMatrix product = matrix.matrixMultiply(column);
        final DoubleMatrix widened = matrix.matrixMultiplyWidened(column);
        final DoubleMatrix doubles = matrix.toDoubleMatrix().matrixMultiply(column.toDoubleMatrix());
        for (int i = 0; i < rows; i++) {
            assertEquals((float) i, product.get(i, 0));
            assertEquals((double) i, widened.get(i, 0));
            assertEquals((double) i, doubles.get(i, 0));
        }
    }

    @ParameterizedTest
    @CsvSource({ "2, 8193", "3, 8193", "4, 8193", "4, 65537", "5, 65537" })
    void onlyMultipleRowGroupsNeedColumnScratch(final int rows, final int width) {
        final FloatMatrix left = FloatMatrix.empty().resize(rows, width);
        final FloatMatrix right = FloatMatrix.empty().resize(width, 1);
        left.set(rows - 1, width - 1, 7);
        right.set(width - 1, 0, 3);
        final DoubleMatrix doubleLeft = left.toDoubleMatrix();
        final DoubleMatrix doubleRight = right.toDoubleMatrix();

        final Runnable products = () -> {
            assertEquals(21.0f, left.matrixMultiply(right).get(rows - 1, 0));
            assertEquals(21.0, left.matrixMultiplyWidened(right).get(rows - 1, 0));
            assertEquals(21.0, doubleLeft.matrixMultiply(doubleRight).get(rows - 1, 0));
        };

        products.run();
        final int iterations = 16;
        final long[] bytes = allocatedBy(() -> {
            for (int i = 0; i < iterations; i++) {
                products.run();
            }
        });

        if (bytes != null) {
            // Allow one 16 KiB chunk per method when there is a second group of rows.
            // Copying the entire long column would need over 256 KiB per call.
            final long scratch = rows > 4 ? iterations * 3L * 16 * 1024 : 0;
            assertTrue(bytes[0] < scratch + 128 * 1024, () -> "Allocated " + bytes[0] + " bytes for " + rows + " x " + width + " products");
        }
    }
}
