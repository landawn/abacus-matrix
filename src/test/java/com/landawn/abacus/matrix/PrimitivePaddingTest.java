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

class PrimitivePaddingTest extends MatrixTestSupport {
    @Test
    void resizeCanCropOneDimensionAndFillTheOther() {
        final Random random = new Random(13);
        final int rows = 4;
        final int cols = 5;
        final BooleanMatrix bools = BooleanMatrix.random(rows, cols, random);
        final ByteMatrix bytes = ByteMatrix.random(rows, cols, random);
        final CharMatrix chars = CharMatrix.random(rows, cols, random);
        final ShortMatrix shorts = ShortMatrix.random(rows, cols, random);
        final IntMatrix ints = IntMatrix.random(rows, cols, random);
        final LongMatrix longs = LongMatrix.random(rows, cols, random);
        final FloatMatrix floats = FloatMatrix.random(rows, cols, random);
        final DoubleMatrix doubles = DoubleMatrix.random(rows, cols, random);

        for (final int[] shape : new int[][] { { 1, 9 }, { 8, 2 }, { 8, 9 }, { 0, 10 }, { 7, 0 } }) {
            final int r = shape[0];
            final int c = shape[1];
            check(bools, bools.resize(r, c, true), r, c, 0, 0, true);
            check(bytes, bytes.resize(r, c, (byte) -1), r, c, 0, 0, (byte) -1);
            check(chars, chars.resize(r, c, 'Z'), r, c, 0, 0, 'Z');
            check(shorts, shorts.resize(r, c, (short) -2), r, c, 0, 0, (short) -2);
            check(ints, ints.resize(r, c, -3), r, c, 0, 0, -3);
            check(longs, longs.resize(r, c, -4L), r, c, 0, 0, -4L);
            check(floats, floats.resize(r, c, -0.0f), r, c, 0, 0, -0.0f);
            check(doubles, doubles.resize(r, c, -0.0), r, c, 0, 0, -0.0);
        }
    }

    @Test
    void asymmetricPaddingPreservesValuesAndCreatesIndependentBorderRows() {
        final Random random = new Random(17);
        for (final int[] shape : new int[][] { { 2, 3 }, { 0, 3 }, { 2, 0 }, { 0, 0 } }) {
            final int r = shape[0];
            final int c = shape[1];
            final BooleanMatrix bools = BooleanMatrix.random(r, c, random);
            final ByteMatrix bytes = ByteMatrix.random(r, c, random);
            final CharMatrix chars = CharMatrix.random(r, c, random);
            final ShortMatrix shorts = ShortMatrix.random(r, c, random);
            final IntMatrix ints = IntMatrix.random(r, c, random);
            final LongMatrix longs = LongMatrix.random(r, c, random);
            final FloatMatrix floats = FloatMatrix.random(r, c, random);
            final DoubleMatrix doubles = DoubleMatrix.random(r, c, random);
            final float f = Float.intBitsToFloat(0xffc12345);
            final double d = Double.longBitsToDouble(0x7ff8123456789abcL);

            check(bools, bools.pad(2, 3, 4, 2, true), r + 5, c + 6, 2, 4, true);
            check(bytes, bytes.pad(2, 3, 4, 2, (byte) 5), r + 5, c + 6, 2, 4, (byte) 5);
            check(chars, chars.pad(2, 3, 4, 2, 'A'), r + 5, c + 6, 2, 4, 'A');
            check(shorts, shorts.pad(2, 3, 4, 2, (short) 6), r + 5, c + 6, 2, 4, (short) 6);
            check(ints, ints.pad(2, 3, 4, 2, 7), r + 5, c + 6, 2, 4, 7);
            check(longs, longs.pad(2, 3, 4, 2, 8L), r + 5, c + 6, 2, 4, 8L);
            check(floats, floats.pad(2, 3, 4, 2, f), r + 5, c + 6, 2, 4, f);
            check(doubles, doubles.pad(2, 3, 4, 2, d), r + 5, c + 6, 2, 4, d);

            for (final AbstractMatrix<?, ?, ?, ?, ?> source : List.of(bools, bytes, chars, shorts, ints, longs, floats, doubles)) {
                final Object zero = Array.get(Array.newInstance(source.elementType(), 1), 0);
                check(source, source.pad(0, 0, 3, 1), r, c + 4, 0, 3, zero);
                check(source, source.pad(1, 2, 0, 0), r + 3, c, 1, 0, zero);
            }
        }
    }

    private static void check(final AbstractMatrix<?, ?, ?, ?, ?> source, final AbstractMatrix<?, ?, ?, ?, ?> result, final int rows, final int cols,
            final int top, final int left, final Object fill) {
        assertSame(source.elementType(), result.elementType());
        assertEquals(rows, result.rowCount());
        assertEquals(cols, result.columnCount());
        final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int i = 0; i < source.rowCount(); i++) {
            seen.add(source.rowView(i));
        }

        for (int i = 0; i < rows; i++) {
            final Object row = result.rowView(i);
            assertTrue(seen.add(row));
            assertEquals(cols, Array.getLength(row));
            for (int j = 0; j < cols; j++) {
                final boolean retained = i >= top && i - top < source.rowCount() && j >= left && j - left < source.columnCount();
                final Object expected = retained ? Array.get(source.rowView(i - top), j - left) : fill;
                final Object actual = Array.get(row, j);
                if (expected instanceof Float f) {
                    assertEquals(Float.floatToRawIntBits(f), Float.floatToRawIntBits((float) actual));
                } else if (expected instanceof Double d) {
                    assertEquals(Double.doubleToRawLongBits(d), Double.doubleToRawLongBits((double) actual));
                } else {
                    assertEquals(expected, actual);
                }
            }
        }
    }
}
