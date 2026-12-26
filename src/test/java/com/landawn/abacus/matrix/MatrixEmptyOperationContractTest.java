package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.Random;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class MatrixEmptyOperationContractTest extends MatrixTestSupport {

    @Test
    void primitiveRowCopiesKeepEmptyDimensionsAndIndependentStorage() {
        checkEmptyRowCopies(BooleanMatrix.empty());
        checkEmptyRowCopies(ByteMatrix.empty());
        checkEmptyRowCopies(CharMatrix.empty());
        checkEmptyRowCopies(ShortMatrix.empty());
        checkEmptyRowCopies(IntMatrix.empty());
        checkEmptyRowCopies(LongMatrix.empty());
        checkEmptyRowCopies(FloatMatrix.empty());
        checkEmptyRowCopies(DoubleMatrix.empty());
    }

    private static <M extends AbstractMatrix<?, ?, ?, ?, M>> void checkEmptyRowCopies(final M empty) {
        final M tall = empty.resize(2, 0);
        assertSame(empty, tall.copyRows(1, 1));
        assertSame(empty, empty.flipVertically());
        assertSame(empty, empty.stackVertically(empty));
        for (final M output : java.util.List.of(tall.copyRows(1, 2), tall.flipVertically(), tall.stackVertically(tall))) {
            assertEquals(0, output.columnCount());
            for (int i = 0; i < output.rowCount(); i++) {
                assertNotSame(tall.rowView(0), output.rowView(i));
                assertNotSame(tall.rowView(1), output.rowView(i));
                for (int j = 0; j < i; j++) {
                    assertNotSame(output.rowView(j), output.rowView(i));
                }
            }
        }
        assertEquals(1, tall.copyRows(1, 2).rowCount());
        assertEquals(2, tall.flipVertically().rowCount());
        assertEquals(4, tall.stackVertically(tall).rowCount());

        final M wide = empty.resize(0, Integer.MAX_VALUE);
        assertEquals(wide, wide.copyRows(0, 0));
        assertEquals(wide, wide.flipVertically());
        assertEquals(wide, wide.stackVertically(wide));
    }

    @Nested
    class InPlaceAndVisitorOperationsOnEmptyShapes {

        @Test
        void emptyBooleanOperationsKeepTheirShape() {
            final var empty = BooleanMatrix.empty();
            final var tall = empty.resize(2, 0);
            final var wide = empty.resize(0, 2);
            tall.setRow(1, new boolean[0]);
            wide.setColumn(1, new boolean[0]);
            wide.setAntiDiagonal(new boolean[0]);
            wide.replaceIf(value -> fail("predicate on empty matrix"), true);
            tall.fill(true);
            tall.notInPlace();
            assertEquals(empty.resize(2, 0), tall);
            assertEquals(empty.resize(0, 2), wide);
        }

        @Test
        void emptySmallIntegralOperationsKeepTheirShape() {
            final var bytes = ByteMatrix.empty().resize(2, 0);
            bytes.setRow(1, new byte[0]);
            bytes.updateAll((row, column) -> fail("update on empty byte matrix"));
            bytes.replaceIf(value -> fail("value predicate on empty byte matrix"), (byte) 1);
            bytes.replaceIf((row, column) -> fail("index predicate on empty byte matrix"), (byte) 1);
            bytes.fill((byte) 3);
            bytes.forEach(0, 2, 0, 0, value -> fail("visit on empty byte matrix"));
            assertEquals(ByteMatrix.empty().resize(2, 0), bytes);

            final var shorts = ShortMatrix.empty().resize(2, 0);
            shorts.setRow(1, new short[0]);
            shorts.updateAll((row, column) -> fail("update on empty short matrix"));
            shorts.replaceIf(value -> fail("value predicate on empty short matrix"), (short) 1);
            shorts.replaceIf((row, column) -> fail("index predicate on empty short matrix"), (short) 1);
            shorts.fill((short) 3);
            assertEquals(ShortMatrix.empty().resize(2, 0), shorts);

            final var chars = CharMatrix.empty().resize(0, 2);
            final var tallChars = chars.resize(2, 0);
            tallChars.setRow(1, new char[0]);
            chars.updateAll((row, column) -> fail("update on empty char matrix"));
            chars.replaceIf(value -> fail("value predicate on empty char matrix"), 'x');
            chars.replaceIf((row, column) -> fail("index predicate on empty char matrix"), 'x');
            tallChars.fill('x');
            chars.forEach(0, 0, 0, 2, value -> fail("visit on empty char matrix"));
            assertEquals(CharMatrix.empty().resize(2, 0), tallChars);
            assertEquals(CharMatrix.empty().resize(0, 2), chars);
        }

        @Test
        void emptyIntAndLongOperationsKeepTheirShape() {
            final var ints = IntMatrix.empty().resize(2, 0);
            ints.setRow(1, new int[0]);
            ints.replaceIf(value -> fail("predicate on empty int matrix"), 1);
            ints.fill(3);
            ints.flipHorizontallyInPlace();
            assertEquals(IntMatrix.empty().resize(2, 0), ints);

            final var longs = LongMatrix.empty().resize(2, 0);
            longs.setRow(1, new long[0]);
            longs.replaceIf(value -> fail("value predicate on empty long matrix"), 1);
            longs.replaceIf((row, column) -> fail("index predicate on empty long matrix"), 1);
            longs.fill(3);
            longs.forEach(0, 2, 0, 0, value -> fail("visit on empty long matrix"));
            assertEquals(LongMatrix.empty().resize(2, 0), longs);
        }

        @Test
        void emptyFloatingPointAndObjectOperationsKeepTheirShape() {
            final var floats = FloatMatrix.empty().resize(2, 0);
            floats.setRow(1, new float[0]);
            floats.replaceIf(value -> fail("value predicate on empty float matrix"), 1);
            floats.replaceIf((row, column) -> fail("index predicate on empty float matrix"), 1);
            floats.fill(3);
            floats.forEach(0, 2, 0, 0, value -> fail("visit on empty float matrix"));
            assertEquals(FloatMatrix.empty().resize(2, 0), floats);

            final var doubles = DoubleMatrix.empty().resize(2, 0);
            doubles.setRow(1, new double[0]);
            doubles.replaceIf(value -> fail("predicate on empty double matrix"), 1);
            doubles.fill(3);
            doubles.flipHorizontallyInPlace();
            doubles.forEach(0, 2, 0, 0, value -> fail("visit on empty double matrix"));
            assertEquals(DoubleMatrix.empty().resize(2, 0), doubles);

            final var objects = Matrix.empty(String.class).resize(2, 0);
            objects.replaceIf(value -> fail("predicate on empty object matrix"), "new");
            objects.fill("new");
            assertEquals(Matrix.empty(String.class).resize(2, 0), objects);
        }

        @Test
        void randomFactoriesForEmptyShapesConsumeNoRandomValues() {
            final var rng = new Random(42);
            assertEquals(ShortMatrix.empty(), ShortMatrix.random(0, 0));
            assertEquals(ShortMatrix.empty(), ShortMatrix.random(0, 0, rng));
            assertEquals(CharMatrix.empty(), CharMatrix.random(0, 0, rng));
            assertEquals(FloatMatrix.empty(), FloatMatrix.random(0, 0, rng));
            assertEquals(DoubleMatrix.empty(), DoubleMatrix.random(0, 0, rng));
            assertEquals(new Random(42).nextLong(), rng.nextLong());
        }
    }

    @Nested
    class EmptyRangesAndRowWrites {

        @ParameterizedTest
        @EnumSource(ParallelMode.class)
        void emptyRangesInNonemptyMatricesValidateArgumentsAndSkipCallbacks(final ParallelMode mode) {
            Matrices.setParallelMode(mode);
            final var ints = IntMatrix.range(1, 7).reshape(2, 3);
            final var objects = ints.boxed();
            final var flags = BooleanMatrix.empty().resize(2, 3);
            final var chars = CharMatrix.empty().resize(2, 3);
            final var bytes = ByteMatrix.empty().resize(2, 3);
            final var shorts = ShortMatrix.empty().resize(2, 3);
            final var longs = ints.toLongMatrix();
            final var floats = ints.toFloatMatrix();
            final var doubles = ints.toDoubleMatrix();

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
    }

    @Nested
    class EmptyMatrixProductsAndConversions {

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
                checkConversions(doubles, chars.toDoubleMatrix(), bytes.toDoubleMatrix(), shorts.toDoubleMatrix(), ints.toDoubleMatrix(),
                        longs.toDoubleMatrix(), floats.toDoubleMatrix());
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
    }
}
