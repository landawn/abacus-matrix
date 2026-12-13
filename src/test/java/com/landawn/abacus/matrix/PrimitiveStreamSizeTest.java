package com.landawn.abacus.matrix;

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

    // The checked operations consult only the shape. Sharing one row avoids allocating billions of cells.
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
