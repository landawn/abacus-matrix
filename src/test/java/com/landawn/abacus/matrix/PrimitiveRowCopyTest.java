package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Array;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.util.stream.BaseStream;
import com.landawn.abacus.util.stream.DoubleIteratorEx;
import com.landawn.abacus.util.stream.FloatIteratorEx;

class PrimitiveRowCopyTest extends MatrixTestSupport {
    @Test
    void singleColumnAndSingleRowCopiesAreDetachedAndWriteBackOnlyOnSuccess() {
        final IntMatrix ints = IntMatrix.range(1, 10);
        final List<AbstractMatrix<?, ?, ?, ?, ?>> matrices = List.of(ints, ints.toLongMatrix(), ints.toFloatMatrix(), ints.toDoubleMatrix(),
                ByteMatrix.range((byte) 1, (byte) 10), ShortMatrix.range((short) 1, (short) 10), CharMatrix.range('a', 'j'),
                BooleanMatrix.wrap(new boolean[] { true, false, true, true, false, true, false, false, false }));

        for (final var original : matrices) {
            for (final var matrix : List.of(original.copy(), original.reshape(9, 1), original.reshape(3, 3))) {
                final Object expected = original.rowView(0);
                assertEquals(original.flatten(), matrix.flatten());
                try (var stream = (BaseStream<?, ?, ?, ?, ?, ?, ?, ?>) matrix.rowMajorStream()) {
                    final Object copy = stream.toArray();
                    assertNotSame(matrix.rowView(0), copy);
                    for (int i = 0; i < 9; i++) {
                        assertEquals(Array.get(expected, i), Array.get(copy, i));
                    }
                }

                assertThrows(IllegalStateException.class, () -> matrix.mutateViaFlatArray(flat -> {
                    assertNotSame(matrix.rowView(0), flat);
                    Array.set(flat, 0, Array.get(flat, 8));
                    throw new IllegalStateException();
                }));
                assertEquals(original.flatten(), matrix.flatten());

                matrix.mutateViaFlatArray(flat -> {
                    final Object first = Array.get(flat, 0);
                    Array.set(flat, 0, Array.get(flat, 8));
                    Array.set(flat, 8, first);
                });
                assertEquals(Array.get(expected, 8), Array.get(matrix.rowView(0), 0));
                assertEquals(Array.get(expected, 0), Array.get(matrix.rowView(matrix.rowCount() - 1), matrix.columnCount() - 1));
            }
        }
    }

    @Test
    void shortSourceRowsAndSingleAvailableColumnsClipIndependently() {
        final CharMatrix matrix = CharMatrix.wrap(new char[] { 'a', 'b', 'c' }, new char[] { 'd', 'e', 'f' });
        matrix.copyFrom(0, 1, new char[][] { { 'x' }, {} });
        matrix.copyFrom(1, 2, new char[][] { { 'y', 'z' } });
        assertArrayEquals(new char[] { 'a', 'x', 'c' }, matrix.rowView(0));
        assertArrayEquals(new char[] { 'd', 'e', 'y' }, matrix.rowView(1));
    }

    @Test
    void partialRowThenCompleteRowsRespectTheRangeAndIeeeValues() {
        final FloatMatrix matrix = FloatMatrix.wrap(new float[3], new float[] { 2, -0f, Float.NaN }, new float[] { Float.POSITIVE_INFINITY, 6, 7 },
                new float[3]);
        try (var stream = matrix.rowMajorStream(1, 3)) {
            final FloatIteratorEx iterator = (FloatIteratorEx) matrixIterator(stream);
            iterator.advance(1);
            assertArrayEquals(new float[] { -0f, Float.NaN, Float.POSITIVE_INFINITY, 6, 7 }, iterator.toArray());
            assertFalse(iterator.hasNext());
            assertEquals(0, iterator.toArray().length);
        }

        final DoubleMatrix column = matrix.toDoubleMatrix().reshape(12, 1);
        try (var stream = column.rowMajorStream(3, 9)) {
            final DoubleIteratorEx iterator = (DoubleIteratorEx) matrixIterator(stream);
            iterator.advance(2);
            assertArrayEquals(new double[] { Double.NaN, Double.POSITIVE_INFINITY, 6, 7 }, iterator.toArray());
            assertFalse(iterator.hasNext());
        }
    }
}
