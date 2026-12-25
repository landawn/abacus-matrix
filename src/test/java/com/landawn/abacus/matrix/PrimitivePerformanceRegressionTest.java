package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Array;
import java.util.List;

import org.junit.jupiter.api.Test;

class PrimitivePerformanceRegressionTest extends MatrixTestSupport {
    @Test
    void partialColumnCopiesAndReshapesKeepIndependentRowsAndPadding() {
        final IntMatrix ints = IntMatrix.range(1, 13);
        final List<AbstractMatrix<?, ?, ?, ?, ?>> vectors = List.of(ints, ints.toLongMatrix(), ByteMatrix.range((byte) 1, (byte) 13),
                ShortMatrix.range((short) 1, (short) 13), CharMatrix.range('a', 'm'),
                BooleanMatrix.wrap(new boolean[] { true, false, true, true, false, true, false, true, true, false, true, false }),
                DoubleMatrix.wrap(new double[] { -0.0, Double.NaN, Double.POSITIVE_INFINITY, 4, 5, 6, 7, 8, 9, 10, 11, 12 }),
                FloatMatrix.wrap(new float[] { -0.0f, Float.NaN, Float.NEGATIVE_INFINITY, 4, 5, 6, 7, 8, 9, 10, 11, 12 }));

        for (final var vector : vectors) {
            final Object values = vector.rowCopy(0);
            final Object zero = Array.get(Array.newInstance(vector.elementType(), 1), 0);
            final var source = vector.reshape(4, 3);
            final var slice = source.copyRegion(1, 4, 1, 2);

            for (int i = 0; i < 3; i++) {
                assertEquals(Array.get(values, (i + 1) * 3 + 1), Array.get(slice.rowView(i), 0));
            }
            assertNotSame(slice.rowView(0), slice.rowView(1));
            Array.set(slice.rowView(0), 0, zero);
            assertEquals(Array.get(values, 4), Array.get(source.rowView(1), 1));

            // Cover a partial last row, two fully padded rows and copies spanning source rows.
            for (final var result : List.of(vector.reshapeAndPad(5, 5), source.reshapeAndPad(5, 5), vector.reshape(12, 1).reshapeAndPad(5, 5))) {
                for (int i = 0; i < 25; i++) {
                    assertEquals(i < 12 ? Array.get(values, i) : zero, Array.get(result.rowView(i / 5), i % 5));
                }
                assertNotSame(result.rowView(3), result.rowView(4));
                Array.set(result.rowView(0), 0, zero);
                assertEquals(Array.get(values, 0), Array.get(vector.rowView(0), 0));
                assertEquals(Array.get(values, 0), Array.get(source.rowView(0), 0));
            }
        }
    }

    @Test
    void exactThreeRowProductsCheckCompletedSumsInRowOrder() {
        final ByteMatrix bytes = ByteMatrix.wrap(new byte[][] { { 2, 1 }, { -100, -100 }, { 0, 3 } });
        final ByteMatrix byteVector = ByteMatrix.wrap(new byte[][] { { 3 }, { -3 } });
        assertEquals(ByteMatrix.wrap(new byte[][] { { 3 }, { 0 }, { -9 } }), bytes.matrixMultiplyExact(byteVector));
        bytes.set(1, 1, (byte) 0);
        bytes.set(2, 0, (byte) 100);
        assertEquals("byte overflow: -300", assertThrows(ArithmeticException.class, () -> bytes.matrixMultiplyExact(byteVector)).getMessage());

        final ShortMatrix shorts = ShortMatrix.wrap(new short[][] { { 0, 1 }, { Short.MIN_VALUE, Short.MIN_VALUE }, { 1, 0 } });
        final ShortMatrix shortVector = ShortMatrix.wrap(new short[][] { { 100 }, { -100 } });
        assertEquals(ShortMatrix.wrap(new short[][] { { -100 }, { 0 }, { 100 } }), shorts.matrixMultiplyExact(shortVector));
        shorts.set(2, 0, Short.MAX_VALUE);
        assertThrows(ArithmeticException.class, () -> shorts.matrixMultiplyExact(shortVector));

        final CharMatrix chars = CharMatrix.wrap(new char[][] { { 1, 0 }, { 0, 2 }, { 0, 3 } });
        final CharMatrix charVector = CharMatrix.wrap(new char[][] { { Character.MAX_VALUE }, { 1 } });
        assertEquals(CharMatrix.wrap(new char[][] { { Character.MAX_VALUE }, { 2 }, { 3 } }), chars.matrixMultiplyExact(charVector));
        chars.set(2, 0, Character.MAX_VALUE);
        assertEquals("char overflow: 4294836228", assertThrows(ArithmeticException.class, () -> chars.matrixMultiplyExact(charVector)).getMessage());
    }

    @Test
    void threeRowVectorProductsRetainFullSumsAtThePackingLimit() {
        final byte[][] bytes = new byte[3][4096];
        final byte[][] byteColumn = new byte[4096][1];
        java.util.Arrays.fill(bytes[0], Byte.MIN_VALUE);
        java.util.Arrays.fill(bytes[1], Byte.MAX_VALUE);
        for (final byte[] row : byteColumn) {
            row[0] = Byte.MIN_VALUE;
        }
        assertEquals("byte overflow: 67108864",
                assertThrows(ArithmeticException.class, () -> ByteMatrix.wrap(bytes).matrixMultiplyExact(ByteMatrix.wrap(byteColumn))).getMessage());

        final short[][] shorts = new short[3][2048];
        final short[][] shortColumn = new short[2048][1];
        java.util.Arrays.fill(shorts[2], Short.MIN_VALUE);
        for (final short[] row : shortColumn) {
            row[0] = Short.MIN_VALUE;
        }
        assertEquals("short overflow: 2199023255552",
                assertThrows(ArithmeticException.class, () -> ShortMatrix.wrap(shorts).matrixMultiplyExact(ShortMatrix.wrap(shortColumn))).getMessage());
    }

    @Test
    void longColumnChecksTheLastRowAsWellAsTheFirst() {
        final int width = 4097;
        final ByteMatrix left = ByteMatrix.wrap(new byte[16][width]);
        final ByteMatrix right = ByteMatrix.wrap(new byte[width][1]);
        right.set(width - 1, 0, (byte) 2);
        left.set(15, width - 1, (byte) 63);
        assertEquals(126, left.matrixMultiplyExact(right).get(15, 0));
        left.set(15, width - 1, (byte) 64);
        assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right));
    }
}
