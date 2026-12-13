package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Array;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

class PrimitiveTransposeTest extends MatrixTestSupport {
    @Test
    void everyPrimitiveCopiesTheCorrectCoordinatesAcrossTileBoundaries() {
        // Include a final partial tile in both directions and narrow inputs that skip tiling.
        for (final int[] shape : new int[][] { { 1, 65 }, { 65, 1 }, { 2, 4097 }, { 3, 67 }, { 67, 3 }, { 63, 63 }, { 64, 64 }, { 35, 69 }, { 69, 35 } }) {
            for (final AbstractMatrix<?, ?, ?, ?, ?> source : matrices(shape[0], shape[1])) {
                checkCopies(source);
            }
        }
    }

    @Test
    void floatingPointCopiesPreserveNaNPayloadsAndNegativeZero() {
        final int floatBits = 0x7fc12345;
        final long doubleBits = 0xfff8123456789abcL;
        final FloatMatrix floats = FloatMatrix.wrap(new float[65][67]);
        final DoubleMatrix doubles = DoubleMatrix.wrap(new double[65][67]);
        floats.set(0, 66, Float.intBitsToFloat(floatBits));
        doubles.set(0, 66, Double.longBitsToDouble(doubleBits));
        floats.set(64, 0, -0.0f);
        doubles.set(64, 0, -0.0);

        assertEquals(floatBits, Float.floatToRawIntBits(floats.rotate90().get(66, 64)));
        assertEquals(doubleBits, Double.doubleToRawLongBits(doubles.rotate270().get(0, 0)));
        assertEquals(floatBits, Float.floatToRawIntBits(floats.transpose().get(66, 0)));
        assertEquals(doubleBits, Double.doubleToRawLongBits(doubles.rotate180().get(64, 0)));
        assertEquals(Integer.MIN_VALUE, Float.floatToRawIntBits(floats.rotate270().get(66, 64)));
        assertEquals(Long.MIN_VALUE, Double.doubleToRawLongBits(doubles.flipVertically().get(0, 0)));
    }

    @Test
    void emptyShapesRetainTheOtherDimensionAndOwnDistinctEmptyRows() {
        for (final AbstractMatrix<?, ?, ?, ?, ?> source : matrices(0, 0)) {
            assertSame(source, source.transpose());
            assertSame(source, source.rotate90());
            assertSame(source, source.rotate270());
        }

        for (final AbstractMatrix<?, ?, ?, ?, ?> source : matrices(0, 65)) {
            checkCopies(source);
        }

        for (final AbstractMatrix<?, ?, ?, ?, ?> source : matrices(65, 0)) {
            checkCopies(source);
        }
    }

    private static List<AbstractMatrix<?, ?, ?, ?, ?>> matrices(final int rows, final int columns) {
        final Random random = new Random(237L);
        return List.of(BooleanMatrix.random(rows, columns, random), ByteMatrix.random(rows, columns, random), CharMatrix.random(rows, columns, random),
                ShortMatrix.random(rows, columns, random), IntMatrix.random(rows, columns, random), LongMatrix.random(rows, columns, random),
                FloatMatrix.random(rows, columns, random), DoubleMatrix.random(rows, columns, random));
    }

    private static void checkCopies(final AbstractMatrix<?, ?, ?, ?, ?> source) {
        final AbstractMatrix<?, ?, ?, ?, ?> original = source.copy();
        final AbstractMatrix<?, ?, ?, ?, ?> transpose = source.transpose();
        final AbstractMatrix<?, ?, ?, ?, ?> clockwise = source.rotate90();
        final AbstractMatrix<?, ?, ?, ?, ?> counterclockwise = source.rotate270();
        final AbstractMatrix<?, ?, ?, ?, ?> horizontal = source.flipHorizontally();
        final AbstractMatrix<?, ?, ?, ?, ?> vertical = source.flipVertically();
        final AbstractMatrix<?, ?, ?, ?, ?> halfTurn = source.rotate180();
        final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Collections.addAll(seen, source.unsafeBackingArray());

        assertEquals(original, source);
        for (final AbstractMatrix<?, ?, ?, ?, ?> copy : List.of(transpose, clockwise, counterclockwise, horizontal, vertical, halfTurn)) {
            final boolean swapsAxes = copy != horizontal && copy != vertical && copy != halfTurn;
            assertEquals(swapsAxes ? source.columnCount() : source.rowCount(), copy.rowCount());
            assertEquals(swapsAxes ? source.rowCount() : source.columnCount(), copy.columnCount());

            for (int i = 0; i < copy.rowCount(); i++) {
                assertTrue(seen.add(copy.rowView(i)), "A result reused an existing row");
            }
        }

        for (int i = 0; i < original.rowCount(); i++) {
            for (int j = 0; j < original.columnCount(); j++) {
                final Object value = Array.get(original.rowView(i), j);
                assertEquals(value, Array.get(transpose.rowView(j), i));
                assertEquals(value, Array.get(clockwise.rowView(j), original.rowCount() - i - 1));
                assertEquals(value, Array.get(counterclockwise.rowView(original.columnCount() - j - 1), i));
                assertEquals(value, Array.get(horizontal.rowView(i), original.columnCount() - j - 1));
                assertEquals(value, Array.get(vertical.rowView(original.rowCount() - i - 1), j));
                assertEquals(value, Array.get(halfTurn.rowView(original.rowCount() - i - 1), original.columnCount() - j - 1));
            }
        }
    }
}
