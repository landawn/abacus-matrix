package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Array;
import java.util.Arrays;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.util.stream.BaseStream;
import com.landawn.abacus.util.stream.ByteStream;
import com.landawn.abacus.util.stream.CharStream;
import com.landawn.abacus.util.stream.DoubleStream;
import com.landawn.abacus.util.stream.FloatStream;
import com.landawn.abacus.util.stream.IntStream;
import com.landawn.abacus.util.stream.LongStream;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.ShortStream;
import com.landawn.abacus.util.stream.Stream;

class PrimitiveStreamSizeTest extends MatrixTestSupport {
    @Test
    void bothOrdersCountMoreThanAnIntAndRejectOversizedArraysAndPrimitiveLists() {
        final int columns = 1 << 15;
        check(BooleanMatrix.wrapResult(repeat(new boolean[columns]), columns), Stream::toList);
        check(ByteMatrix.wrapResult(repeat(new byte[columns]), columns), ByteStream::toByteList);
        check(CharMatrix.wrapResult(repeat(new char[columns]), columns), CharStream::toCharList);
        check(ShortMatrix.wrapResult(repeat(new short[columns]), columns), ShortStream::toShortList);
        check(IntMatrix.wrapResult(repeat(new int[columns]), columns), IntStream::toIntList);
        check(LongMatrix.wrapResult(repeat(new long[columns]), columns), LongStream::toLongList);
        check(FloatMatrix.wrapResult(repeat(new float[columns]), columns), FloatStream::toFloatList);
        check(DoubleMatrix.wrapResult(repeat(new double[columns]), columns), DoubleStream::toDoubleList);
    }

    @Test
    void oversizedReferenceStreamsRejectArraysAndListsWithoutConsumingTheIterator() {
        final Integer[] row = new Integer[1 << 15];
        row[row.length - 2] = 7;
        row[row.length - 1] = 9;
        final Matrix<Integer> matrix = Matrix.newResult(repeat(row), Integer.class, row.length);
        check(matrix, Stream::toList);

        // After rejecting an oversized result, the cursor can still skip to the last two cells.
        try (Stream<Integer> rows = matrix.rowMajorStream();
             Stream<Integer> columns = matrix.columnMajorStream()) {
            checkReferenceTail(matrixIterator(rows), new Integer[] { 7, 9 });
            checkReferenceTail(matrixIterator(columns), new Integer[] { 9, 9 });
        }
    }

    private static void checkReferenceTail(final ObjIteratorEx<Integer> iterator, final Integer[] expected) {
        assertThrows(IllegalStateException.class, () -> iterator.toArray(new Integer[0]));
        assertThrows(IllegalStateException.class, iterator::toList);
        iterator.advance((1L << 31) - 2);
        assertArrayEquals(expected, iterator.toArray(new Integer[0]));
    }

    // Sharing one row simulates 2^31 cells without allocating billions of elements.
    @SuppressWarnings("unchecked")
    private static <R> R[] repeat(final R row) {
        final R[] rows = (R[]) Array.newInstance(row.getClass(), 1 << 16);
        Arrays.fill(rows, row);
        return rows;
    }

    private static <S extends BaseStream<?, ?, ?, ?, ?, ?, ?, ?>> void check(final AbstractMatrix<?, ?, S, ?, ?> matrix, final Consumer<S> collect) {
        assertEquals(1L << 31, matrix.rowMajorStream().count());
        assertEquals(1L << 31, matrix.columnMajorStream().count());
        assertThrows(IllegalStateException.class, () -> matrix.rowMajorStream().toArray());
        assertThrows(IllegalStateException.class, () -> matrix.columnMajorStream().toArray());
        assertThrows(IllegalStateException.class, () -> collect.accept(matrix.rowMajorStream()));
        assertThrows(IllegalStateException.class, () -> collect.accept(matrix.columnMajorStream()));
    }
}
