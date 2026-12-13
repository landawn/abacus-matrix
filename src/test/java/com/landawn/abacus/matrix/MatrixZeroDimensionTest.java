package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;

import org.junit.jupiter.api.Test;

class MatrixZeroDimensionTest extends MatrixTestSupport {
    @Test
    void ordinaryAndExactProductsHandleEachZeroDimensionIndependently() {
        checkProduct(ByteMatrix.empty(), ByteMatrix.empty(), ByteMatrix::matrixMultiply);
        checkProduct(ByteMatrix.empty(), ByteMatrix.empty(), ByteMatrix::matrixMultiplyExact);
        checkProduct(CharMatrix.empty(), CharMatrix.empty(), CharMatrix::matrixMultiply);
        checkProduct(CharMatrix.empty(), CharMatrix.empty(), CharMatrix::matrixMultiplyExact);
        checkProduct(ShortMatrix.empty(), ShortMatrix.empty(), ShortMatrix::matrixMultiply);
        checkProduct(ShortMatrix.empty(), ShortMatrix.empty(), ShortMatrix::matrixMultiplyExact);
        checkProduct(IntMatrix.empty(), IntMatrix.empty(), IntMatrix::matrixMultiply);
        checkProduct(IntMatrix.empty(), IntMatrix.empty(), IntMatrix::matrixMultiplyExact);
        checkProduct(LongMatrix.empty(), LongMatrix.empty(), LongMatrix::matrixMultiply);
        checkProduct(LongMatrix.empty(), LongMatrix.empty(), LongMatrix::matrixMultiplyExact);
        checkProduct(FloatMatrix.empty(), FloatMatrix.empty(), FloatMatrix::matrixMultiply);
        checkProduct(DoubleMatrix.empty(), DoubleMatrix.empty(), DoubleMatrix::matrixMultiply);
    }

    @Test
    void widenedProductsUseTheResultTypeEvenWhenThereIsNothingToAccumulate() {
        checkProduct(ByteMatrix.empty(), LongMatrix.empty(), ByteMatrix::matrixMultiplyWidened);
        checkProduct(CharMatrix.empty(), LongMatrix.empty(), CharMatrix::matrixMultiplyWidened);
        checkProduct(ShortMatrix.empty(), LongMatrix.empty(), ShortMatrix::matrixMultiplyWidened);
        checkProduct(IntMatrix.empty(), LongMatrix.empty(), IntMatrix::matrixMultiplyWidened);
        checkProduct(IntMatrix.empty(), LongMatrix.empty(), IntMatrix::matrixMultiplyWidenedExact);
    }

    private static <M extends AbstractMatrix<?, ?, ?, ?, M>, R extends AbstractMatrix<?, ?, ?, ?, R>> void checkProduct(final M empty, final R result,
            final BiFunction<M, M, R> multiply) {
        final M noRows = empty.resize(0, 2);
        final M noColumns = empty.resize(2, 0);
        assertThrows(IllegalArgumentException.class, () -> multiply.apply(empty, null));
        assertThrows(IllegalArgumentException.class, () -> multiply.apply(noRows, empty));
        assertThrows(IllegalArgumentException.class, () -> multiply.apply(empty, noColumns));
        assertSame(result, multiply.apply(noRows, noColumns));
        assertSame(result, multiply.apply(empty, empty));
        assertEquals(result.resize(0, 3), multiply.apply(noRows, empty.resize(2, 3)));
        assertEquals(result.resize(3, 0), multiply.apply(empty.resize(3, 2), noColumns));

        // Zero inner dimension gives six empty sums, each zero, with separately mutable rows.
        final R zeros = multiply.apply(noColumns, empty.resize(0, 3));
        assertEquals(result.resize(2, 3), zeros);
        assertNotSame(zeros.rowView(0), zeros.rowView(1));

        // A zero-row matrix can represent this width without allocating any column storage.
        final R wide = multiply.apply(empty, empty.resize(0, Integer.MAX_VALUE));
        assertEquals(0, wide.rowCount());
        assertEquals(Integer.MAX_VALUE, wide.columnCount());
    }

    @Test
    void numericConversionsKeepEmptyShapesAndUseTheDestinationSingleton() {
        for (final int[] shape : new int[][] { { 0, 0 }, { 0, Integer.MAX_VALUE }, { 2, 0 } }) {
            final int rows = shape[0];
            final int columns = shape[1];
            final var flags = BooleanMatrix.empty().resize(rows, columns);
            final var chars = CharMatrix.empty().resize(rows, columns);
            final var bytes = ByteMatrix.empty().resize(rows, columns);
            final var shorts = ShortMatrix.empty().resize(rows, columns);
            final var ints = IntMatrix.empty().resize(rows, columns);
            final var longs = LongMatrix.empty().resize(rows, columns);
            final var floats = FloatMatrix.empty().resize(rows, columns);
            final var doubles = DoubleMatrix.empty().resize(rows, columns);

            checkConversions(ints, flags.toIntMatrix(), chars.toIntMatrix(), bytes.toIntMatrix(), shorts.toIntMatrix(), longs.toIntMatrix(),
                    floats.toIntMatrix(), doubles.toIntMatrix());
            checkConversions(longs, chars.toLongMatrix(), bytes.toLongMatrix(), shorts.toLongMatrix(), ints.toLongMatrix(), floats.toLongMatrix(),
                    doubles.toLongMatrix());
            checkConversions(floats, chars.toFloatMatrix(), bytes.toFloatMatrix(), shorts.toFloatMatrix(), ints.toFloatMatrix(), longs.toFloatMatrix(),
                    doubles.toFloatMatrix());
            checkConversions(doubles, chars.toDoubleMatrix(), bytes.toDoubleMatrix(), shorts.toDoubleMatrix(), ints.toDoubleMatrix(), longs.toDoubleMatrix(),
                    floats.toDoubleMatrix());
        }
    }

    private static void checkConversions(final AbstractMatrix<?, ?, ?, ?, ?> expected, final AbstractMatrix<?, ?, ?, ?, ?>... outputs) {
        for (final var result : outputs) {
            assertEquals(expected, result);
            if (expected.rowCount() == 0 && expected.columnCount() == 0) {
                assertSame(expected, result);
            } else if (expected.rowCount() > 1) {
                assertNotSame(result.rowView(0), result.rowView(1));
            }
        }
    }

    @Test
    void emptyRangesInNonemptyMatricesValidateArgumentsAndSkipCallbacks() {
        final var ints = IntMatrix.range(1, 7).reshape(2, 3);
        final var objects = ints.boxed();
        final var flags = BooleanMatrix.empty().resize(2, 3);
        final var chars = CharMatrix.empty().resize(2, 3);
        final var bytes = ByteMatrix.empty().resize(2, 3);
        final var shorts = ShortMatrix.empty().resize(2, 3);
        final var longs = ints.toLongMatrix();
        final var floats = ints.toFloatMatrix();
        final var doubles = ints.toDoubleMatrix();

        for (final ParallelMode mode : ParallelMode.values()) {
            Matrices.setParallelMode(mode);
            // Each bound may equal the corresponding dimension at the end of an empty range.
            for (final int[] range : new int[][] { { 2, 2, 1, 3 }, { 1, 2, 3, 3 } }) {
                final int r0 = range[0];
                final int r1 = range[1];
                final int c0 = range[2];
                final int c1 = range[3];
                ints.forEachIndices(r0, r1, c0, c1, (i, j) -> fail());
                ints.forEachIndices(r0, r1, c0, c1, (i, j, m) -> fail());
                ints.forEach(r0, r1, c0, c1, v -> fail());
                objects.forEach(r0, r1, c0, c1, v -> fail());
                flags.forEach(r0, r1, c0, c1, v -> fail());
                chars.forEach(r0, r1, c0, c1, v -> fail());
                bytes.forEach(r0, r1, c0, c1, v -> fail());
                shorts.forEach(r0, r1, c0, c1, v -> fail());
                longs.forEach(r0, r1, c0, c1, v -> fail());
                floats.forEach(r0, r1, c0, c1, v -> fail());
                doubles.forEach(r0, r1, c0, c1, v -> fail());
            }

            assertThrows(IllegalArgumentException.class, () -> ints.forEach(0, 0, 1, 3, null));
            assertThrows(IndexOutOfBoundsException.class, () -> objects.forEach(0, 0, 4, 4, v -> fail()));
            assertThrows(IndexOutOfBoundsException.class, () -> ints.forEachIndices(3, 3, 0, 0, (i, j) -> fail()));
        }
    }

    @Test
    void emptyRowWritesPreserveViewsAndValidateTheSourceLength() {
        checkRowWrites(BooleanMatrix.empty(), (m, row) -> m.setRow(0, row));
        checkRowWrites(ByteMatrix.empty(), (m, row) -> m.setRow(0, row));
        checkRowWrites(CharMatrix.empty(), (m, row) -> m.setRow(0, row));
        checkRowWrites(ShortMatrix.empty(), (m, row) -> m.setRow(0, row));
        checkRowWrites(IntMatrix.empty(), (m, row) -> m.setRow(0, row));
        checkRowWrites(LongMatrix.empty(), (m, row) -> m.setRow(0, row));
        checkRowWrites(FloatMatrix.empty(), (m, row) -> m.setRow(0, row));
        checkRowWrites(DoubleMatrix.empty(), (m, row) -> m.setRow(0, row));
        checkRowWrites(Matrix.empty(Integer.class), (m, row) -> m.setRow(0, row));
    }

    private static <A, M extends AbstractMatrix<A, ?, ?, ?, M>> void checkRowWrites(final M empty, final BiConsumer<M, A> write) {
        final M matrix = empty.resize(2, 0);
        final A first = matrix.rowView(0);
        final A second = matrix.rowView(1);
        write.accept(matrix, second);
        assertSame(first, matrix.rowView(0));
        assertNotSame(first, second);
        assertThrows(IllegalArgumentException.class, () -> write.accept(matrix, null));
        assertThrows(IllegalArgumentException.class, () -> write.accept(matrix, empty.resize(1, 1).rowView(0)));

        final M single = empty.resize(1, 1);
        final A own = single.rowView(0);
        write.accept(single, own);
        assertSame(own, single.rowView(0));
    }

    @Test
    void paddedReshapesAndRepeatsPreserveTheNonzeroDimension() {
        for (final var empty : List.<AbstractMatrix<?, ?, ?, ?, ?>> of(BooleanMatrix.empty(), ByteMatrix.empty(), CharMatrix.empty(), ShortMatrix.empty(),
                IntMatrix.empty(), LongMatrix.empty(), FloatMatrix.empty(), DoubleMatrix.empty(), Matrix.empty(Integer.class))) {
            final var noRows = empty.resize(0, 2);
            final var noColumns = empty.resize(2, 0);
            assertEquals(empty, noRows.reshapeAndPad(0, 0));
            assertEquals(noColumns, noRows.reshapeAndPad(2, 0));
            assertEquals(noRows, noColumns.reshapeAndPad(0, 2));
            assertEquals(empty.resize(2, 3), noColumns.reshapeAndPad(2, 3));
            assertEquals(empty.resize(0, 6), noRows.repeatElements(4, 3));
            assertEquals(empty.resize(0, 6), noRows.repeatMatrix(4, 3));
            assertEquals(empty.resize(8, 0), noColumns.repeatElements(4, 3));
            assertEquals(empty.resize(8, 0), noColumns.repeatMatrix(4, 3));
            assertEquals(empty, empty.repeatElements(4, 3));
            assertEquals(empty, empty.repeatMatrix(4, 3));
            assertThrows(IllegalArgumentException.class, () -> noRows.repeatMatrix(1, Integer.MAX_VALUE));
            assertThrows(IllegalArgumentException.class, () -> noColumns.repeatElements(Integer.MAX_VALUE, 1));
        }
    }
}
