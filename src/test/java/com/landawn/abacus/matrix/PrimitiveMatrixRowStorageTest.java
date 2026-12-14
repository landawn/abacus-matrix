package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

@Tag("base-test")
class PrimitiveMatrixRowStorageTest extends MatrixTestSupport {
    @Test
    void emptyConversionsPreserveLogicalWidthAndGiveEachRowIndependentStorage() {
        final int max = Integer.MAX_VALUE;
        final DoubleMatrix doubles = DoubleMatrix.empty().resize(0, max);
        final FloatMatrix floats = FloatMatrix.empty().resize(0, max);
        final BooleanMatrix flags = BooleanMatrix.empty().resize(0, max);
        for (final AbstractMatrix<?, ?, ?, ?, ?> result : List.of(doubles.toFloatMatrix(), doubles.toIntMatrix(), doubles.toLongMatrix(), floats.toIntMatrix(),
                floats.toLongMatrix(), flags.toIntMatrix(), flags.not())) {
            assertEquals(0, result.rowCount());
            assertEquals(max, result.columnCount());
        }

        final DoubleMatrix emptyRows = DoubleMatrix.empty().resize(2, 0);
        final FloatMatrix floatRows = emptyRows.toFloatMatrix();
        final BooleanMatrix flagRows = BooleanMatrix.empty().resize(2, 0);
        for (final AbstractMatrix<?, ?, ?, ?, ?> result : List.of(floatRows, emptyRows.toIntMatrix(), emptyRows.toLongMatrix(), floatRows.toIntMatrix(),
                floatRows.toLongMatrix(), flagRows.toIntMatrix(), flagRows.not())) {
            assertEquals(2, result.rowCount());
            assertEquals(0, result.columnCount());
            assertNotSame(result.rowView(0), result.rowView(1));
        }
    }

    @Test
    void diagonalsHonorAbsentInputsAndKeepTheMainValueAtTheCenter() {
        final double[] main = { 1, -0.0d, 3 };
        final DoubleMatrix doubles = DoubleMatrix.ofDiagonals(main, new double[] { 4, Double.NaN, 6 });
        main[0] = 0;
        assertArrayEquals(new double[] { 1, 0, 4 }, doubles.rowView(0));
        assertArrayEquals(new double[] { 0, -0.0d, 0 }, doubles.rowView(1));
        assertArrayEquals(new double[] { 6, 0, 3 }, doubles.rowView(2));

        final FloatMatrix floats = FloatMatrix.ofDiagonals(new float[0], new float[] { -0.0f, 2 });
        assertArrayEquals(new float[] { 0, -0.0f }, floats.rowView(0));
        assertArrayEquals(new float[] { 2, 0 }, floats.rowView(1));
        assertEquals(Character.MAX_VALUE, CharMatrix.ofDiagonals(new char[] { Character.MAX_VALUE }, null).get(0, 0));
        assertFalse(BooleanMatrix.ofDiagonals(new boolean[] { false }, new boolean[] { true }).get(0, 0));
        assertThrows(IllegalArgumentException.class, () -> FloatMatrix.ofDiagonals(new float[2], new float[1]));
    }

    @ParameterizedTest
    @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
    void narrowingPreservesJavaCastsAlongBothAxes(final ParallelMode mode) {
        Matrices.setParallelMode(mode);
        final DoubleMatrix row = DoubleMatrix.wrap(new double[] { -0.0d, 1.99, -2.99, Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY,
                Double.MIN_VALUE, -Double.MIN_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, 16_777_217, 0x1.0p31, 0x1.0p63 });
        final DoubleMatrix wide = row.repeatMatrix(1, 321);
        for (final DoubleMatrix source : List.of(wide, wide.transpose())) {
            final IntMatrix ints = source.toIntMatrix();
            final LongMatrix longs = source.toLongMatrix();
            final FloatMatrix floats = source.toFloatMatrix();
            final IntMatrix floatInts = floats.toIntMatrix();
            final LongMatrix floatLongs = floats.toLongMatrix();
            for (int i = 0; i < source.rowCount(); i++) {
                for (int j = 0; j < source.columnCount(); j++) {
                    final double value = source.get(i, j);
                    assertEquals((int) value, ints.get(i, j));
                    assertEquals((long) value, longs.get(i, j));
                    assertEquals((float) value, floats.get(i, j));
                    assertEquals((int) (float) value, floatInts.get(i, j));
                    assertEquals((long) (float) value, floatLongs.get(i, j));
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
    void booleanResultsHaveIndependentRowsAcrossColumnBands(final ParallelMode mode) {
        Matrices.setParallelMode(mode);
        final BooleanMatrix flags = BooleanMatrix.wrap(new boolean[] { false, false, true, true }, new boolean[] { true, false, true, false })
                .repeatMatrix(1, 1025);
        for (final BooleanMatrix a : List.of(flags, flags.transpose(), flags.reshape((int) flags.elementCount(), 1))) {
            final BooleanMatrix b = a.rotate180();
            final BooleanMatrix and = a.and(b);
            final BooleanMatrix or = a.or(b);
            final BooleanMatrix xor = a.xor(b);
            final BooleanMatrix not = a.not();
            final IntMatrix ints = a.toIntMatrix();
            for (final BooleanMatrix result : List.of(and, or, xor, not)) {
                assertNotSame(a.rowView(0), result.rowView(0));
                assertNotSame(result.rowView(0), result.rowView(1));
            }
            for (int i = 0; i < a.rowCount(); i++) {
                for (int j = 0; j < a.columnCount(); j++) {
                    final boolean x = a.get(i, j);
                    final boolean y = b.get(i, j);
                    assertEquals(x && y, and.get(i, j));
                    assertEquals(x || y, or.get(i, j));
                    assertEquals(x ^ y, xor.get(i, j));
                    assertEquals(!x, not.get(i, j));
                    assertEquals(x ? 1 : 0, ints.get(i, j));
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
    void exactCharProductsResetScratchAfterZeroRowsAndAtPartialChunks(final ParallelMode mode) {
        Matrices.setParallelMode(mode);
        final CharMatrix left = CharMatrix.wrap(new char[][] { { 3, 0, 1 }, { 0, 0, 0 }, { 0, 0, 2 }, { 0, 5, 1 } });
        for (final int width : new int[] { 17, Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH + 3 }) {
            final char[][] right = new char[3][width];
            for (int j = 0; j < width; j++) {
                right[0][j] = (char) (j % 19);
                right[1][j] = (char) (j % 37);
                right[2][j] = (char) (j % 59);
            }

            final CharMatrix product = left.matrixMultiplyExact(CharMatrix.wrap(right));
            for (int j = 0; j < width; j++) {
                assertEquals(3 * right[0][j] + right[2][j], product.get(0, j));
                assertEquals(0, product.get(1, j));
                assertEquals(2 * right[2][j], product.get(2, j));
                assertEquals(5 * right[1][j] + right[2][j], product.get(3, j));
            }
        }

        final char max = Character.MAX_VALUE;
        final CharMatrix factor = CharMatrix.wrap(new char[] { 0, max, max });
        final CharMatrix other = CharMatrix.wrap(new char[][] { { 0, 0 }, { 0, max }, { 0, 1 } });
        assertEquals("char overflow: 4294901760", assertThrows(ArithmeticException.class, () -> factor.matrixMultiplyExact(other)).getMessage());
    }

    @Test
    void exactArithmeticCanBeCancelledBetweenTheFirstCellAndRowAllocation() {
        for (final boolean subtract : new boolean[] { true, false }) {
            final AtomicBoolean failed = new AtomicBoolean();
            final byte[][] bytes = new byte[1][];
            final char[][] chars = new char[1][];
            final short[][] shorts = new short[1][];
            final int[][] ints = new int[1][];

            // Simulate another worker failing immediately after the cancellation check returned false.
            final java.util.function.BooleanSupplier cancel = () -> failed.getAndSet(true);
            ByteMatrix.addOrSubtractExactBlock(new byte[][] { { 3, 4 } }, new byte[][] { { 1, 2 } }, subtract, bytes, 2, 0, 1, 0, 2, failed, cancel);
            assertTrue(failed.getAndSet(false));
            assertNull(bytes[0]);
            CharMatrix.addOrSubtractExactBlock(new char[][] { { 3, 4 } }, new char[][] { { 1, 2 } }, subtract, chars, 2, 0, 1, 0, 2, failed, cancel);
            assertTrue(failed.getAndSet(false));
            assertNull(chars[0]);
            ShortMatrix.addOrSubtractExactBlock(new short[][] { { 3, 4 } }, new short[][] { { 1, 2 } }, subtract, shorts, 2, 0, 1, 0, 2, failed, cancel);
            assertTrue(failed.getAndSet(false));
            assertNull(shorts[0]);
            IntMatrix.addOrSubtractExactBlock(new int[][] { { 3, 4 } }, new int[][] { { 1, 2 } }, subtract, ints, 2, 0, 1, 0, 2, failed, cancel);
            assertTrue(failed.get());
            assertNull(ints[0]);
        }
    }

    @Test
    void widenedFloatProductPreservesRowsWhenOnlyTheResultWidthIsZero() {
        final FloatMatrix left = FloatMatrix.wrap(new float[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
        final DoubleMatrix result = left.matrixMultiplyWidened(FloatMatrix.wrap(new float[2][0]));
        assertEquals(3, result.rowCount());
        assertEquals(0, result.columnCount());
        assertNotSame(result.rowView(0), result.rowView(1));
    }

    @Test
    void floatProductsKeepAccumulationOrderOnBothSidesOfTheUnrollLimits() {
        final float[][] left = { { 16_777_216, 1, -16_777_216 }, { 1, 2, 3 }, { 0, -0.0f, 1 }, { 1, Float.MAX_VALUE, -1 }, { -1, 0, 2 } };
        final FloatMatrix a = FloatMatrix.wrap(left);
        // Four rows can run together up to 8,192 float columns or 4,096 double columns. The fifth is a tail row.
        for (final int width : new int[] { 4096, 4097, 8192, 8193 }) {
            final float[][] right = new float[3][width];
            for (int j = 0; j < width; j++) {
                right[0][j] = j % 5 == 0 ? 1 : j - 100;
                right[1][j] = j % 5 == 0 ? 1 : -2.5f;
                right[2][j] = j % 5 == 0 ? 1 : j * 0.25f;
            }
            right[0][width - 1] = Float.POSITIVE_INFINITY;
            right[1][width - 2] = Float.NaN;

            final FloatMatrix b = FloatMatrix.wrap(right);
            final FloatMatrix product = a.matrixMultiply(b);
            final DoubleMatrix widened = a.matrixMultiplyWidened(b);
            for (int i = 0; i < left.length; i++) {
                for (int j = 0; j < width; j++) {
                    float sum = 0;
                    double wideSum = 0;
                    for (int k = 0; k < right.length; k++) {
                        sum += left[i][k] * right[k][j];
                        wideSum += (double) left[i][k] * right[k][j];
                    }
                    assertEquals(sum, product.get(i, j));
                    assertEquals(wideSum, widened.get(i, j));
                }
            }
        }
    }

    @Test
    void zeroLeftRowsSkipTheExactAccumulator() {
        final int width = Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH;
        final ByteMatrix bytes = ByteMatrix.newBlankResult(3, 2);
        final ByteMatrix byteRight = ByteMatrix.newBlankResult(2, width);
        final ShortMatrix shorts = ShortMatrix.newBlankResult(3, 2);
        final ShortMatrix shortRight = ShortMatrix.newBlankResult(2, width);
        final CharMatrix chars = CharMatrix.newBlankResult(3, 2);
        final CharMatrix charRight = CharMatrix.newBlankResult(2, width);

        checkZeroProduct(ByteMatrix.newBlankResult(3, width), () -> bytes.matrixMultiplyExact(byteRight));
        checkZeroProduct(ShortMatrix.newBlankResult(3, width), () -> shorts.matrixMultiplyExact(shortRight));
        checkZeroProduct(CharMatrix.newBlankResult(3, width), () -> chars.matrixMultiplyExact(charRight));

        // Leading zero rows must not prevent a later row from initializing and reusing the accumulator.
        bytes.set(1, 1, (byte) -2);
        bytes.set(2, 0, (byte) 3);
        byteRight.set(1, width - 1, (byte) 4);
        byteRight.set(0, 0, (byte) 5);
        assertEquals(bytes.matrixMultiply(byteRight), bytes.matrixMultiplyExact(byteRight));
        shorts.set(1, 1, (short) -2);
        shorts.set(2, 0, (short) 3);
        shortRight.set(1, width - 1, (short) 4);
        shortRight.set(0, 0, (short) 5);
        assertEquals(shorts.matrixMultiply(shortRight), shorts.matrixMultiplyExact(shortRight));
    }

    private static <M extends AbstractMatrix<?, ?, ?, ?, ?>> void checkZeroProduct(final M expected, final Supplier<M> product) {
        final Runnable check = () -> {
            final M actual = product.get();
            assertNotSame(actual.rowView(0), actual.rowView(1));
            assertEquals(expected, actual);
        };
        check.run();
        final long[] allocated = allocatedBy(check);
        if (allocated != null) {
            // Allow three result rows and overhead, but no additional long[width] for the sums.
            final long limit = (3L * expected.elementBytes() + 4) * expected.columnCount();
            assertTrue(allocated[0] - allocated[1] < limit, () -> expected.getClass().getSimpleName() + " allocated " + (allocated[0] - allocated[1]));
        }
    }
}
