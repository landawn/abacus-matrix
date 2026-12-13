package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Array;
import java.util.List;

import org.junit.jupiter.api.Test;

class PrimitiveVectorReshapeTest extends MatrixTestSupport {
    @Test
    void columnVectorsKeepRowMajorOrderAndLeavePartialAndExtraRowsPadded() {
        final IntMatrix ints = IntMatrix.range(1, 7);
        final List<AbstractMatrix<?, ?, ?, ?, ?>> rows = List.of(ints, ints.toLongMatrix(), ByteMatrix.range((byte) 1, (byte) 7),
                ShortMatrix.range((short) 1, (short) 7), CharMatrix.range('a', 'g'), BooleanMatrix.wrap(new boolean[] { true, true, false, true, false, true }),
                DoubleMatrix.wrap(new double[] { -0.0, Double.NaN, Double.POSITIVE_INFINITY, -1, Double.MIN_VALUE, 1 }),
                FloatMatrix.wrap(new float[] { -0.0f, Float.NaN, Float.NEGATIVE_INFINITY, 1, Float.MIN_VALUE, -1 }));

        for (final var row : rows) {
            final Object values = row.rowCopy(0);
            final Object zero = Array.get(row.resize(1, 7).rowView(0), 6);
            final var column = row.reshape(6, 1);
            final var wide = column.reshapeAndPad(3, 4);
            final var paddedColumn = row.reshape(2, 3).reshapeAndPad(8, 1);

            assertEquals(row, column.reshape(1, 6));
            assertEquals(3, wide.rowCount());
            assertEquals(4, wide.columnCount());
            assertEquals(8, paddedColumn.rowCount());
            assertEquals(1, paddedColumn.columnCount());

            for (int i = 0; i < 12; i++) {
                final Object expected = i < 6 ? Array.get(values, i) : zero;
                assertEquals(expected, Array.get(wide.rowView(i / 4), i % 4));
                if (i < 8) {
                    assertEquals(expected, Array.get(paddedColumn.rowView(i), 0));
                }
            }

            assertNotSame(paddedColumn.rowView(6), paddedColumn.rowView(7));
            Array.set(column.rowView(0), 0, zero);
            assertEquals(Array.get(values, 0), Array.get(row.rowView(0), 0));
            assertEquals(Array.get(values, 0), Array.get(wide.rowView(0), 0));
            assertThrows(IllegalArgumentException.class, () -> row.reshapeAndPad(5, 1));
            assertThrows(IllegalArgumentException.class, () -> column.reshapeAndPad(1, 5));
        }
    }
}
