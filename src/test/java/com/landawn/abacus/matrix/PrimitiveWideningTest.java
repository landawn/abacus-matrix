package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Array;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class PrimitiveWideningTest extends MatrixTestSupport {

    @ParameterizedTest
    @EnumSource(ParallelMode.class)
    void factoriesAcceptRepeatedRowsAndWidenLikeDirectMatrixConversions(final ParallelMode mode) {
        Matrices.setParallelMode(mode);
        checkConversions(true);
        checkConversions(false);
    }

    private static void checkConversions(final boolean singleColumn) {
        final byte[] bytes = singleColumn ? new byte[] { Byte.MIN_VALUE } : new byte[] { Byte.MIN_VALUE, -1, 0, Byte.MAX_VALUE };
        final ByteMatrix byteMatrix = ByteMatrix.copyOf(bytes, bytes);
        check(bytes, IntMatrix.from(bytes, bytes), byteMatrix.toIntMatrix());
        check(bytes, LongMatrix.from(bytes, bytes), byteMatrix.toLongMatrix());
        check(bytes, FloatMatrix.from(bytes, bytes), byteMatrix.toFloatMatrix());
        check(bytes, DoubleMatrix.from(bytes, bytes), byteMatrix.toDoubleMatrix());

        final short[] shorts = singleColumn ? new short[] { Short.MIN_VALUE } : new short[] { Short.MIN_VALUE, -1, 0, Short.MAX_VALUE };
        final ShortMatrix shortMatrix = ShortMatrix.copyOf(shorts, shorts);
        check(shorts, IntMatrix.from(shorts, shorts), shortMatrix.toIntMatrix());
        check(shorts, LongMatrix.from(shorts, shorts), shortMatrix.toLongMatrix());
        check(shorts, FloatMatrix.from(shorts, shorts), shortMatrix.toFloatMatrix());
        check(shorts, DoubleMatrix.from(shorts, shorts), shortMatrix.toDoubleMatrix());

        final char[] chars = singleColumn ? new char[] { Character.MAX_VALUE } : new char[] { 0, 0x7fff, 0x8000, Character.MAX_VALUE };
        final CharMatrix charMatrix = CharMatrix.copyOf(chars, chars);
        check(chars, IntMatrix.from(chars, chars), charMatrix.toIntMatrix());
        check(chars, LongMatrix.from(chars, chars), charMatrix.toLongMatrix());
        check(chars, FloatMatrix.from(chars, chars), charMatrix.toFloatMatrix());
        check(chars, DoubleMatrix.from(chars, chars), charMatrix.toDoubleMatrix());

        final int[] ints = singleColumn ? new int[] { Integer.MAX_VALUE }
                : new int[] { Integer.MIN_VALUE, (1 << 24) - 1, (1 << 24) + 1, Integer.MAX_VALUE };
        final IntMatrix intMatrix = IntMatrix.copyOf(ints, ints);
        check(ints, LongMatrix.from(ints, ints), intMatrix.toLongMatrix());
        check(ints, FloatMatrix.from(ints, ints), intMatrix.toFloatMatrix());
        check(ints, DoubleMatrix.from(ints, ints), intMatrix.toDoubleMatrix());

        // Converting this value to double first would round it down to the float midpoint.
        final long aboveHalfway = (1L << 62) + (1L << 38) + 1;
        final long[] longs = singleColumn ? new long[] { aboveHalfway }
                : new long[] { Long.MIN_VALUE, -aboveHalfway, (1L << 53) + 1, aboveHalfway, Long.MAX_VALUE };
        final LongMatrix longMatrix = LongMatrix.copyOf(longs, longs);
        assertEquals((float) aboveHalfway, FloatMatrix.from(longs).get(0, singleColumn ? 0 : 3));
        check(longs, FloatMatrix.from(longs, longs), longMatrix.toFloatMatrix());
        check(longs, DoubleMatrix.from(longs, longs), longMatrix.toDoubleMatrix());

        final float[] floats = singleColumn ? new float[] { -0.0f }
                : new float[] { -0.0f, Float.NaN, Float.NEGATIVE_INFINITY, Float.MIN_VALUE, Float.MAX_VALUE };
        check(floats, DoubleMatrix.from(floats, floats), FloatMatrix.copyOf(floats, floats).toDoubleMatrix());
    }

    private static void check(final Object source, final AbstractMatrix<?, ?, ?, ?, ?> fromArray, final AbstractMatrix<?, ?, ?, ?, ?> converted) {
        assertEquals(2, fromArray.rowCount());
        assertEquals(Array.getLength(source), fromArray.columnCount());
        assertEquals(fromArray, converted);

        // Array.set performs Java's primitive widening independently of the conversion kernels.
        final Object expected = Array.newInstance(fromArray.rowView(0).getClass().getComponentType(), fromArray.columnCount());
        for (int j = 0; j < fromArray.columnCount(); j++) {
            Array.set(expected, j, Array.get(source, j));
            assertEquals(Array.get(expected, j), Array.get(fromArray.rowView(0), j));
            assertEquals(Array.get(expected, j), Array.get(fromArray.rowView(1), j));
        }

        assertNotSame(fromArray.rowView(0), fromArray.rowView(1));
        assertNotSame(converted.rowView(0), converted.rowView(1));
        assertNotSame(fromArray.rowView(0), converted.rowView(0));
    }

    @ParameterizedTest
    @EnumSource(ParallelMode.class)
    void singleRowFactoriesPreserveZeroWidthAndRejectMissingRows(final ParallelMode mode) {
        Matrices.setParallelMode(mode);
        for (final DoubleMatrix result : List.of(DoubleMatrix.from(new byte[0]), DoubleMatrix.from(new short[0]), DoubleMatrix.from(new char[0]),
                DoubleMatrix.from(new int[0]), DoubleMatrix.from(new long[0]), DoubleMatrix.from(new float[0]))) {
            assertEquals(1, result.rowCount());
            assertEquals(0, result.columnCount());
        }

        assertThrows(IllegalArgumentException.class, () -> DoubleMatrix.from((byte[]) null));
        assertThrows(IllegalArgumentException.class, () -> DoubleMatrix.from((short[]) null));
        assertThrows(IllegalArgumentException.class, () -> DoubleMatrix.from((char[]) null));
    }

    @ParameterizedTest
    @EnumSource(ParallelMode.class)
    void aSingleWideRowUsesEveryColumnAndAnEmptyMatrixRetainsItsWidth(final ParallelMode mode) {
        Matrices.setParallelMode(mode);
        final char[] row = new char[16 * Matrices.MIN_COUNT_FOR_PARALLEL + 1];

        for (int j = 0; j < row.length; j++) {
            row[j] = (char) (j * 31);
        }

        final CharMatrix matrix = CharMatrix.wrap(row);
        assertEquals(matrix.toIntMatrix(), IntMatrix.from(row));
        assertEquals(matrix.toLongMatrix(), LongMatrix.from(row));
        assertEquals(matrix.toFloatMatrix(), FloatMatrix.from(row));
        assertEquals(matrix.toDoubleMatrix(), DoubleMatrix.from(row));

        final byte[] bytes = new byte[row.length];
        bytes[0] = Byte.MIN_VALUE;
        bytes[bytes.length - 1] = Byte.MAX_VALUE;
        assertEquals(ByteMatrix.wrap(bytes).toDoubleMatrix(), DoubleMatrix.from(bytes));

        final CharMatrix noRows = CharMatrix.empty().resize(0, Integer.MAX_VALUE);
        final List<AbstractMatrix<?, ?, ?, ?, ?>> conversions = List.of(noRows.toIntMatrix(),
                noRows.toLongMatrix(), noRows.toFloatMatrix(), noRows.toDoubleMatrix());
        for (final AbstractMatrix<?, ?, ?, ?, ?> result : conversions) {
            assertEquals(0, result.rowCount());
            assertEquals(Integer.MAX_VALUE, result.columnCount());
        }
    }
}
