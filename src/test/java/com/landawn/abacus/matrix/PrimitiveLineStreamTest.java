package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Array;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.util.stream.BaseStream;
import com.landawn.abacus.util.stream.IteratorEx;
import com.landawn.abacus.util.stream.Stream;

class PrimitiveLineStreamTest extends MatrixTestSupport {
    @Test
    void diagonalAndColumnCursorsRespectRectangularBoundsAndBulkReads() {
        final IntMatrix ints = IntMatrix.range(1, 16).reshape(3, 5);
        final List<AbstractMatrix<?, ?, ?, ?, ?>> matrices = List.of(ints, ints.toLongMatrix(), ints.toFloatMatrix(), ints.toDoubleMatrix(),
                ByteMatrix.range((byte) 1, (byte) 16).reshape(3, 5), ShortMatrix.range((short) 1, (short) 16).reshape(3, 5),
                CharMatrix.range('a', 'p').reshape(3, 5), BooleanMatrix.wrap(new boolean[] { false, true, true, false, true },
                        new boolean[] { false, false, false, true, false }, new boolean[] { true, false, true, true, false }));

        for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : matrices) {
            checkLines(matrix);
            checkLines(matrix.transpose());
        }
    }

    private static void checkLines(final AbstractMatrix<?, ?, ?, ?, ?> matrix) {
        checkLine(matrix::mainDiagonalStream, matrix.mainDiagonalCopy());
        checkLine(matrix::antiDiagonalStream, matrix.antiDiagonalCopy());
        checkLine(() -> ((Stream<?>) matrix.columnStreams(1, 2)).first().get(), matrix.columnCopy(1));
    }

    private static void checkLine(final Supplier<?> source, final Object expected) {
        final int length = Array.getLength(expected);
        try (var stream = (BaseStream<?, ?, ?, ?, ?, ?, ?, ?>) source.get()) {
            final Object values = stream.toArray();
            assertEquals(length, Array.getLength(values));
            for (int i = 0; i < length; i++) {
                assertEquals(Array.get(expected, i), Array.get(values, i));
            }
        }
        try (var stream = (BaseStream<?, ?, ?, ?, ?, ?, ?, ?>) source.get()) {
            final IteratorEx<?> iterator = matrixIterator(stream);
            iterator.advance(-1);
            assertEquals(Array.get(expected, 0), iterator.next());
            iterator.advance(length - 2);
            assertEquals(Array.get(expected, length - 1), iterator.next());
            assertFalse(iterator.hasNext());
            assertEquals(0, iterator.count());
            assertThrows(NoSuchElementException.class, iterator::next);
        }
        try (var stream = (BaseStream<?, ?, ?, ?, ?, ?, ?, ?>) source.get()) {
            final IteratorEx<?> iterator = matrixIterator(stream);
            iterator.advance(1);
            assertEquals(length - 1, iterator.count());
            assertFalse(iterator.hasNext());
        }
        try (var stream = (BaseStream<?, ?, ?, ?, ?, ?, ?, ?>) source.get()) {
            final IteratorEx<?> iterator = matrixIterator(stream);
            iterator.advance(Long.MAX_VALUE);
            assertFalse(iterator.hasNext());
            assertThrows(NoSuchElementException.class, iterator::next);
        }
    }
}
