package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.lang.reflect.Array;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.function.Function;
import java.util.random.RandomGenerator;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.stream.IntIteratorEx;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

/** Shared shape, copy, padding, tiling, and geometric contracts exercised across matrix implementations. */
class MatrixShapeContractTest extends MatrixTestSupport {

    private static java.util.stream.Stream<Arguments> emptyMatrices() {
        return java.util.stream.Stream.of(Arguments.of("boolean", BooleanMatrix.wrap(new boolean[0][0])), Arguments.of("byte", ByteMatrix.wrap(new byte[0][0])),
                Arguments.of("char", CharMatrix.wrap(new char[0][0])), Arguments.of("short", ShortMatrix.wrap(new short[0][0])),
                Arguments.of("int", IntMatrix.wrap(new int[0][0])), Arguments.of("long", LongMatrix.wrap(new long[0][0])),
                Arguments.of("float", FloatMatrix.wrap(new float[0][0])), Arguments.of("double", DoubleMatrix.wrap(new double[0][0])),
                Arguments.of("object", Matrix.wrap(new Integer[0][0])));
    }

    private static java.util.stream.Stream<Arguments> oversizedMatrices() {
        final int columns = 1 << 15;
        return java.util.stream.Stream.of(Arguments.of("boolean", BooleanMatrix.wrapResult(repeatRow(new boolean[columns]), columns)),
                Arguments.of("byte", ByteMatrix.wrapResult(repeatRow(new byte[columns]), columns)),
                Arguments.of("char", CharMatrix.wrapResult(repeatRow(new char[columns]), columns)),
                Arguments.of("short", ShortMatrix.wrapResult(repeatRow(new short[columns]), columns)),
                Arguments.of("int", IntMatrix.wrapResult(repeatRow(new int[columns]), columns)),
                Arguments.of("long", LongMatrix.wrapResult(repeatRow(new long[columns]), columns)),
                Arguments.of("float", FloatMatrix.wrapResult(repeatRow(new float[columns]), columns)),
                Arguments.of("double", DoubleMatrix.wrapResult(repeatRow(new double[columns]), columns)),
                Arguments.of("object", Matrix.newResult(repeatRow(new Integer[columns]), Integer.class, columns)));
    }

    private static <R> R[] repeatRow(final R row) {
        // Share one row in these synthetic fixtures. The overflow checks must run before accessing the backing rows.
        @SuppressWarnings("unchecked")
        final R[] rows = (R[]) Array.newInstance(row.getClass(), 1 << 16);
        Arrays.fill(rows, row);
        return rows;
    }

    private static void assertShape(final AbstractMatrix<?, ?, ?, ?, ?> matrix, final int rows, final int columns) {
        assertEquals(rows, matrix.rowCount());
        assertEquals(columns, matrix.columnCount());
    }

    @Nested
    class ShapeIdentityAndDegenerateShapes {

        @ParameterizedTest(name = "{0}: equality and hashing retain degenerate dimensions")
        @MethodSource("com.landawn.abacus.matrix.MatrixShapeContractTest#emptyMatrices")
        void degenerateShapesPreserveEqualityAndHashing(final String kind, final AbstractMatrix<?, ?, ?, ?, ?> empty) {
            final var narrow = empty.resize(0, 4);
            final var equal = empty.resize(0, 4);
            final var wide = empty.resize(0, 5);
            final var threeColumns = empty.resize(0, 3);
            final var threeRows = empty.resize(3, 0);

            assertEquals(1, empty.hashCode());
            assertEquals(narrow, equal);
            assertEquals(narrow.hashCode(), equal.hashCode());
            assertNotEquals(narrow, wide);
            assertNotEquals(narrow.hashCode(), wide.hashCode());
            assertNotEquals(narrow.hashCode(), empty.hashCode());
            assertNotEquals(threeColumns, wide);
            assertNotEquals(threeColumns, empty);
            assertNotEquals(threeColumns.hashCode(), wide.hashCode());
            assertNotEquals(threeColumns.hashCode(), empty.hashCode());
            assertEquals(threeRows, empty.resize(3, 0));
            assertEquals(threeRows.hashCode(), empty.resize(3, 0).hashCode());
            assertNotEquals(threeRows.hashCode(), empty.hashCode());
        }

        @ParameterizedTest(name = "{0}: flatten rejects more than Integer.MAX_VALUE logical cells")
        @MethodSource("com.landawn.abacus.matrix.MatrixShapeContractTest#oversizedMatrices")
        void oversizedFlatOperationsFailBeforeVisitingCells(final String kind, final AbstractMatrix<?, ?, ?, ?, ?> matrix) {
            assertEquals(1L << 31, (long) matrix.rowCount() * matrix.columnCount());
            assertThrows(IllegalStateException.class, matrix::flatten);
            assertThrows(IllegalStateException.class, () -> matrix.mutateViaFlatArray(array -> fail("callback on oversized matrix")));
        }

        @ParameterizedTest(name = "{0}: empty and zero-width matrices preserve their shape")
        @MethodSource("com.landawn.abacus.matrix.MatrixShapeContractTest#emptyMatrices")
        void emptyShapeOperations(final String kind, final AbstractMatrix<?, ?, ?, ?, ?> empty) {
            assertEquals("[]", empty.toString());
            assertEquals(empty, empty.flipHorizontally());
            assertEquals(empty, empty.flipVertically());
            assertEquals(empty, empty.rotate180());
            assertEquals(empty, empty.rotate270());
            assertEquals(empty, empty.reshapeAndPad(0, 0));
            assertEquals(empty, empty.repeatElements(2, 2));
            assertEquals(empty, empty.repeatMatrix(2, 2));
            empty.mutateViaFlatArray(array -> fail("callback on matrix with no rows"));
            assertEmptyStacks(empty);

            final var zeroWidth = empty.resize(2, 0);
            assertEquals(empty, zeroWidth.reshapeAndPad(0, 0));
            assertEquals(0, Array.getLength(zeroWidth.rowView(0)));
            assertEquals(2L, ((Stream<?>) empty.resize(0, 2).columnStreams()).count());
            final AtomicInteger calls = new AtomicInteger();
            zeroWidth.mutateViaFlatArray(array -> {
                assertEquals(0, Array.getLength(array));
                calls.incrementAndGet();
            });
            assertEquals(1, calls.get());
        }

        private static <M extends AbstractMatrix<?, ?, ?, ?, M>> void assertEmptyStacks(final AbstractMatrix<?, ?, ?, ?, M> empty) {
            final M anotherEmpty = empty.copy();
            assertEquals(empty, empty.stackVertically(anotherEmpty));
            assertEquals(empty, empty.stackHorizontally(anotherEmpty));
            final M rows = empty.resize(2, 0);
            final M cells = empty.resize(2, 3);
            assertEquals(cells, rows.stackHorizontally(cells));
            assertEquals(cells, cells.stackHorizontally(rows));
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

        @Test
        void zeroByNShapeSurvivesNumericOperations() {
            final LongMatrix longs = LongMatrix.empty().resize(0, 4);
            assertShape(longs, 0, 4);
            assertShape(longs.copy(), 0, 4);
            assertShape(longs.rotate180(), 0, 4);
            assertShape(longs.transpose(), 4, 0);
            assertShape(longs.rotate90(), 4, 0);
            assertShape(longs.map(v -> v + 1), 0, 4);
            assertShape(longs.toDoubleMatrix(), 0, 4);
            assertEquals(4L, longs.columnStreams().count());

            final FloatMatrix floats = FloatMatrix.empty().resize(0, 3);
            assertShape(floats, 0, 3);
            assertShape(floats.transpose(), 3, 0);
            assertShape(floats.toLongMatrix(), 0, 3);
            assertEquals(3L, floats.columnStreams().count());

            final DoubleMatrix doubles = DoubleMatrix.empty().resize(0, 2);
            assertShape(doubles, 0, 2);
            assertShape(doubles.transpose(), 2, 0);
            assertShape(doubles.toFloatMatrix(), 0, 2);
            assertEquals(2L, doubles.columnStreams().count());
        }

        @Test
        void zeroByNShapeSurvivesConversionsAndMapToObj() {
            assertShape(LongMatrix.random(0, 5).toDoubleMatrix(), 0, 5);
            assertShape(LongMatrix.random(0, 5).toIntMatrix(), 0, 5);
            assertShape(LongMatrix.random(0, 5).toFloatMatrix(), 0, 5);
            assertShape(FloatMatrix.random(0, 5).toDoubleMatrix(), 0, 5);
            assertShape(IntMatrix.random(0, 5).toDoubleMatrix(), 0, 5);
            assertShape(ByteMatrix.random(0, 5).toIntMatrix(), 0, 5);
            assertShape(CharMatrix.random(0, 5).toIntMatrix(), 0, 5);

            assertShape(LongMatrix.random(0, 5).mapToObj(v -> "" + v, String.class), 0, 5);
            assertShape(FloatMatrix.random(0, 5).mapToObj(v -> "" + v, String.class), 0, 5);
            assertShape(DoubleMatrix.random(0, 5).mapToObj(v -> "" + v, String.class), 0, 5);
            assertShape(IntMatrix.random(0, 5).mapToObj(v -> "" + v, String.class), 0, 5);
        }

        @Test
        void nByZeroTransposeAndRotationPreserveTheColumnCountInEveryVariant() {
            assertShape(BooleanMatrix.wrap(new boolean[2][0]).transpose(), 0, 2);
            assertShape(ByteMatrix.wrap(new byte[2][0]).transpose(), 0, 2);
            assertShape(CharMatrix.wrap(new char[2][0]).transpose(), 0, 2);
            assertShape(ShortMatrix.wrap(new short[2][0]).transpose(), 0, 2);
            assertShape(IntMatrix.wrap(new int[2][0]).transpose(), 0, 2);
            assertShape(LongMatrix.wrap(new long[2][0]).transpose(), 0, 2);
            assertShape(FloatMatrix.wrap(new float[2][0]).transpose(), 0, 2);
            assertShape(DoubleMatrix.wrap(new double[2][0]).transpose(), 0, 2);
            assertShape(Matrix.wrap(new String[2][0]).transpose(), 0, 2);

            for (final AbstractMatrix<?, ?, ?, ?, ?> m : List.of(LongMatrix.wrap(new long[3][0]), FloatMatrix.wrap(new float[3][0]),
                    DoubleMatrix.wrap(new double[3][0]), IntMatrix.wrap(new int[3][0]), ByteMatrix.wrap(new byte[3][0]))) {
                assertShape(m.rotate90(), 0, 3);
                assertShape(m.rotate270(), 0, 3);
                assertShape(m.rotate180(), 3, 0);
                // Two 90-degree rotations must agree with one 180-degree rotation.
                assertShape(m.rotate90().rotate90(), 3, 0);
            }
        }

        @Test
        void columnStreamsOfZeroRowMatrixYieldOneEmptyStreamPerColumn() {
            assertEquals(3L, CharMatrix.random(0, 3).columnStreams().count());
            assertEquals(3L, BooleanMatrix.random(0, 3).columnStreams().count());
            assertEquals(3L, ByteMatrix.random(0, 3).columnStreams().count());
            assertEquals(3L, ShortMatrix.random(0, 3).columnStreams().count());
            assertEquals(3L, IntMatrix.random(0, 3).columnStreams().count());
            assertEquals(3L, LongMatrix.random(0, 3).columnStreams().count());
            assertEquals(3L, FloatMatrix.random(0, 3).columnStreams().count());
            assertEquals(3L, DoubleMatrix.random(0, 3).columnStreams().count());

            // The mirror image: an N x 0 matrix still yields one empty stream per row.
            assertEquals(3L, CharMatrix.wrap(new char[3][0]).rowStreams().count());
            assertEquals(3L, ByteMatrix.wrap(new byte[3][0]).rowStreams().count());
        }

        @Test
        void zipResultsKeepTheColumnCountOfZeroRowInputs() {
            final IntMatrix ints = IntMatrix.wrap(new int[][] { { 1, 2, 3, 4, 5 } }).copyRows(0, 0);
            assertShape(ints, 0, 5);
            assertEquals(5, Matrices.zipToLong(ints, ints, (p, q) -> (long) p + q).columnCount());
            assertEquals(5, Matrices.zipToDouble(ints, ints, (p, q) -> (double) p + q).columnCount());
            assertEquals(5, Matrices.zip(ints, ints, (p, q) -> p + q).columnCount());
            // The 2-input and 3-input forms must not disagree on the same data.
            assertEquals(5, Matrices.zip(List.of(ints, ints), (p, q) -> p + q).columnCount());
            assertEquals(5, Matrices.zip(List.of(ints, ints, ints), (p, q) -> p + q).columnCount());

            final ByteMatrix bytes = ByteMatrix.wrap(new byte[][] { { 1, 2, 3 } }).copyRows(0, 0);
            assertEquals(3, Matrices.zipToInt(bytes, bytes, (p, q) -> p + q).columnCount());
            assertEquals(3, bytes.zipWith(bytes, (p, q) -> (byte) (p + q)).columnCount());

            final Matrix<String> strings = Matrix.wrap(new String[][] { { "a", "b", "c" } }).copyRows(0, 0);
            assertEquals(3, Matrices.zip(List.of(strings, strings, strings), (p, q) -> p + q).columnCount());
        }

        @Test
        void emptyResultsAreTheSharedSingletonInEveryVariant() {
            assertSame(ByteMatrix.empty(), ByteMatrix.unbox(Matrix.empty(Byte.class)));
            assertSame(ShortMatrix.empty(), ShortMatrix.unbox(Matrix.empty(Short.class)));
            assertSame(IntMatrix.empty(), IntMatrix.unbox(Matrix.empty(Integer.class)));
            assertSame(LongMatrix.empty(), LongMatrix.unbox(Matrix.empty(Long.class)));
            assertSame(FloatMatrix.empty(), FloatMatrix.unbox(Matrix.empty(Float.class)));
            assertSame(DoubleMatrix.empty(), DoubleMatrix.unbox(Matrix.empty(Double.class)));
            assertSame(BooleanMatrix.empty(), BooleanMatrix.unbox(Matrix.empty(Boolean.class)));

            assertSame(LongMatrix.empty(), LongMatrix.empty().matrixMultiply(LongMatrix.empty()));
            assertSame(ByteMatrix.empty(), ByteMatrix.empty().matrixMultiply(ByteMatrix.empty()));
            assertSame(IntMatrix.empty(), IntMatrix.empty().copy());
            assertSame(DoubleMatrix.empty(), DoubleMatrix.wrap(new double[][] { { 1.0, 2.0 } }).copyRegion(1, 1, 1, 1));

            // Canonicalisation must never swallow a degenerate-but-shaped result.
            assertShape(IntMatrix.random(0, 3).copy(), 0, 3);
            assertShape(IntMatrix.wrap(new int[3][0]).copy(), 3, 0);
        }

        @Test
        void everyEmptyProducingPathReturnsTheSharedSingleton() {
            assertSame(IntMatrix.empty(), Matrices.stackVertically(List.of(IntMatrix.empty(), IntMatrix.empty())));
            assertSame(IntMatrix.empty(), Matrices.stackHorizontally(List.of(IntMatrix.empty(), IntMatrix.empty())));
            assertSame(DoubleMatrix.empty(), Matrices.stackVertically(List.of(DoubleMatrix.empty(), DoubleMatrix.empty())));
            assertSame(IntMatrix.empty(), IntMatrix.empty().stackVertically(IntMatrix.empty()));

            assertSame(LongMatrix.empty(), IntMatrix.empty().matrixMultiplyWidened(IntMatrix.empty()));
            assertSame(LongMatrix.empty(), IntMatrix.empty().matrixMultiplyWidenedExact(IntMatrix.empty()));
            assertSame(LongMatrix.empty(), ByteMatrix.empty().matrixMultiplyWidened(ByteMatrix.empty()));
            assertSame(LongMatrix.empty(), ShortMatrix.empty().matrixMultiplyWidened(ShortMatrix.empty()));

            // Canonicalisation must not swallow a degenerate-but-shaped result.
            assertShape(Matrices.stackVertically(List.of(IntMatrix.random(0, 3), IntMatrix.random(0, 3))), 0, 3);
            assertShape(Matrices.stackHorizontally(List.of(IntMatrix.wrap(new int[3][0]), IntMatrix.wrap(new int[3][0]))), 3, 0);

            // The zero-row hash must separate shapes that equals() separates, including 0 x 1 vs 1 x 0.
            assertNotEquals(IntMatrix.random(0, 1).hashCode(), IntMatrix.wrap(new int[1][0]).hashCode());
            assertEquals(1, IntMatrix.empty().hashCode());
        }

        @Test
        void emptyRowsHashCodeMatchesArraysDeepHashCodeAcrossAllEightPrimitiveMatrices() {
            for (final int rows : new int[] { 0, 1, 2, 3, 7, 15, 16, 31, 32, 100, 1024, 50_000 }) {
                final int expected = Arrays.deepHashCode(new int[rows][0]);
                assertEquals(expected, AbstractMatrix.emptyRowsHashCode(rows), "rows=" + rows);
            }

            for (final int rows : new int[] { 0, 1, 2, 5, 33, 257 }) {
                final int expected = Arrays.deepHashCode(new int[rows][0]);
                assertEquals(expected, BooleanMatrix.wrap(new boolean[rows][0]).hashCode());
                assertEquals(expected, ByteMatrix.wrap(new byte[rows][0]).hashCode());
                assertEquals(expected, CharMatrix.wrap(new char[rows][0]).hashCode());
                assertEquals(expected, ShortMatrix.wrap(new short[rows][0]).hashCode());
                assertEquals(expected, IntMatrix.wrap(new int[rows][0]).hashCode());
                assertEquals(expected, LongMatrix.wrap(new long[rows][0]).hashCode());
                assertEquals(expected, FloatMatrix.wrap(new float[rows][0]).hashCode());
                assertEquals(expected, DoubleMatrix.wrap(new double[rows][0]).hashCode());
            }
        }
    }

    @Nested
    class ReshapeCopyAndRowOwnership {

        @ParameterizedTest(name = "{0}: preserving width while adding rows makes independent copies")
        @MethodSource("com.landawn.abacus.matrix.MatrixShapeContractTest#emptyMatrices")
        void reshapeWithUnchangedWidthCopiesRows(final String kind, final AbstractMatrix<?, ?, ?, ?, ?> empty) {
            final var original = empty.resize(2, 3);
            final var grown = original.reshapeAndPad(4, 3);
            assertEquals(original, grown.copyRows(0, 2));
            assertEquals(empty.resize(2, 3), grown.copyRows(2, 4));
            assertEquals(original, original.reshapeAndPad(2, 3));
            assertEquals(original.copyRows(1, 2), original.copyRegion(1, 2, 0, 3));
            assertNotSame(original.rowView(0), grown.rowView(0));
            assertNotSame(grown.rowView(2), grown.rowView(3));
        }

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
        void columnVectorsKeepRowMajorOrderAndLeavePartialAndExtraRowsPadded() {
            final IntMatrix ints = IntMatrix.range(1, 7);
            final List<AbstractMatrix<?, ?, ?, ?, ?>> rows = List.of(ints, ints.toLongMatrix(), ByteMatrix.range((byte) 1, (byte) 7),
                    ShortMatrix.range((short) 1, (short) 7), CharMatrix.range('a', 'g'),
                    BooleanMatrix.wrap(new boolean[] { true, true, false, true, false, true }),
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

        @Test
        void objectStacksWithZeroWidthRowsUseTheRequestedWritableType() {
            final var source = Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } });
            final var expected = Matrix.wrap(new Number[][] { { 1, 2 }, { 3, 4 } });
            final var empty = Matrix.empty(Number.class).resize(2, 0);
            final var sameType = Matrix.empty(Integer.class).resize(2, 0);
            final List<Matrix<Number>> copies = List.of(source.stackHorizontally(empty, Number.class), empty.stackHorizontally(source, Number.class),
                    expected.stackHorizontally(empty, Number.class), empty.stackHorizontally(expected, Number.class));
            for (final var copy : copies) {
                assertEquals(expected, copy);
                assertEquals(Number[].class, copy.rowView(0).getClass());
                copy.set(0, 0, 9.5);
                assertEquals(1, source.get(0, 0));
                assertEquals(1, expected.get(0, 0));
            }
            assertEquals(source, sameType.stackHorizontally(source, Integer.class));
            assertEquals(List.of(1, 2, 3, 4), expected.flatten());
        }

        @Test
        void defensiveCopiesNormalizeNarrowerBackingRows() {
            // Public factories enforce exact row types. Use the trusted constructor to exercise the copy kernels' defensive paths.
            final var source = Matrix.newResult(new Number[][] { new Integer[] { 1, 2 }, new Number[] { 3, 4 } }, Number.class, 2);
            final var copied = source.copyRows(0, 2);
            final var grown = source.reshapeAndPad(3, 2);
            final var repeatedRows = source.repeatElements(2, 1);
            final var repeatedMatrix = source.repeatMatrix(2, 1);
            assertEquals(Matrix.wrap(new Number[][] { { 1, 2 }, { 3, 4 } }), copied);
            assertEquals(Matrix.wrap(new Number[][] { { 1, 2 }, { 3, 4 }, { null, null } }), grown);
            assertEquals(Matrix.wrap(new Number[][] { { 1, 2 }, { 1, 2 }, { 3, 4 }, { 3, 4 } }), repeatedRows);
            assertEquals(Matrix.wrap(new Number[][] { { 1, 2 }, { 3, 4 }, { 1, 2 }, { 3, 4 } }), repeatedMatrix);

            for (final var result : List.of(copied, grown, repeatedRows, repeatedMatrix)) {
                assertEquals(Number[].class, result.rowView(0).getClass());
                result.set(0, 0, 2.5);
                assertEquals(1, source.get(0, 0));
            }
            assertEquals(1, repeatedRows.get(1, 0));
            assertEquals(1, repeatedMatrix.get(2, 0));
        }

        @Test
        void setColumnOnRectangularMatricesCopiesEachInputValue() {
            final var shorts = ShortMatrix.empty().resize(3, 2);
            final var floats = FloatMatrix.empty().resize(3, 2);
            final var doubles = DoubleMatrix.empty().resize(3, 2);
            shorts.setColumn(1, new short[] { 1, 2, 3 });
            floats.setColumn(1, new float[] { -0.0f, 2, Float.NaN });
            doubles.setColumn(1, new double[] { -0.0, 2, Double.NaN });
            assertEquals(ShortMatrix.wrap(new short[][] { { 0, 1 }, { 0, 2 }, { 0, 3 } }), shorts);
            assertEquals(FloatMatrix.wrap(new float[][] { { 0, -0.0f }, { 0, 2 }, { 0, Float.NaN } }), floats);
            assertEquals(DoubleMatrix.wrap(new double[][] { { 0, -0.0 }, { 0, 2 }, { 0, Double.NaN } }), doubles);
        }

        @Test
        void singleRowCopiesOwnTheirRowsAndPreserveZeroWidth() {
            final boolean[] booleans = { true, false };
            final char[] chars = { 'a', 'b' };
            final double[] doubles = { -0.0, 1 };
            final var boolCopy = BooleanMatrix.copyOf(booleans);
            final var charCopy = CharMatrix.copyOf(chars);
            final var doubleCopy = DoubleMatrix.copyOf(doubles);
            booleans[0] = false;
            chars[0] = 'x';
            doubles[0] = 2;
            assertEquals(true, boolCopy.get(0, 0));
            assertArrayEquals(new boolean[] { true, false }, boolCopy.flatten().toArray());
            assertEquals('a', charCopy.get(0, 0));
            assertEquals(-0.0, doubleCopy.get(0, 0));
            assertEquals(BooleanMatrix.empty().resize(1, 0), BooleanMatrix.copyOf(new boolean[0]));
            assertEquals(CharMatrix.empty().resize(1, 0), CharMatrix.copyOf(new char[0]));
            assertEquals(DoubleMatrix.empty().resize(1, 0), DoubleMatrix.copyOf(new double[0]));
            assertThrows(IllegalArgumentException.class, () -> DoubleMatrix.copyOf((double[]) null));
            assertThrows(IllegalArgumentException.class, () -> CharMatrix.copyOf(new char[][] { null, chars }));
            assertThrows(IllegalArgumentException.class, () -> FloatMatrix.copyOf((float[]) null));
        }
    }

    @Nested
    class ResizeAndPadding {

        @Test
        void paddingFillsNewCellsAndKeepsRowsIndependent() {
            final var paddedBytes = ByteMatrix.empty().resize(2, 0).pad(1, 1, 1, 2, (byte) 7);
            assertEquals(ByteMatrix.wrap(new byte[][] { { 7, 7, 7 }, { 7, 7, 7 }, { 7, 7, 7 }, { 7, 7, 7 } }), paddedBytes);
            paddedBytes.set(0, 0, (byte) 3);
            assertEquals((byte) 7, paddedBytes.get(1, 0));
            assertEquals(ByteMatrix.wrap(new byte[][] { { 0, 0 }, { 1, 2 }, { 0, 0 } }), ByteMatrix.wrap(new byte[][] { { 1, 2 } }).pad(1, 1, 0, 0, (byte) 0));
            assertEquals(ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 7, 7 }, { 7, 7 } }), ByteMatrix.wrap(new byte[][] { { 1, 2 } }).pad(0, 2, 0, 0, (byte) 7));
            assertEquals(ByteMatrix.wrap(new byte[][] { { 7, 7 }, { 7, 7 }, { 1, 2 } }), ByteMatrix.wrap(new byte[][] { { 1, 2 } }).pad(2, 0, 0, 0, (byte) 7));

            final var paddedShorts = ShortMatrix.empty().resize(0, 2).pad(1, 2, 0, 0, (short) 9);
            assertEquals(ShortMatrix.wrap(new short[][] { { 9, 9 }, { 9, 9 }, { 9, 9 } }), paddedShorts);
            paddedShorts.set(0, 0, (short) 1);
            assertEquals((short) 9, paddedShorts.get(1, 0));
            assertEquals(ShortMatrix.wrap(new short[][] { { 0, 0 }, { 1, 2 }, { 0, 0 } }),
                    ShortMatrix.wrap(new short[][] { { 1, 2 } }).pad(1, 1, 0, 0, (short) 0));
            assertEquals(ShortMatrix.wrap(new short[][] { { 1, 2 }, { 9, 9 }, { 9, 9 } }),
                    ShortMatrix.wrap(new short[][] { { 1, 2 } }).pad(0, 2, 0, 0, (short) 9));
            assertEquals(ShortMatrix.wrap(new short[][] { { 9, 9 }, { 9, 9 }, { 1, 2 } }),
                    ShortMatrix.wrap(new short[][] { { 1, 2 } }).pad(2, 0, 0, 0, (short) 9));

            final var paddedFloats = FloatMatrix.empty().pad(2, 1, 1, 1, -0.0f);
            assertEquals(FloatMatrix.wrap(new float[][] { { -0.0f, -0.0f }, { -0.0f, -0.0f }, { -0.0f, -0.0f } }), paddedFloats);
            paddedFloats.set(0, 0, 1);
            assertEquals(-0.0f, paddedFloats.get(1, 0));
            final var paddedNonempty = FloatMatrix.wrap(new float[][] { { 1, 2 } }).pad(2, 0, 1, 1, -0.0f);
            assertArrayEquals(new float[] { -0.0f, 1, 2, -0.0f }, paddedNonempty.rowCopy(2));
            assertArrayEquals(new float[] { -0.0f, -0.0f, -0.0f, -0.0f }, paddedNonempty.rowCopy(1));
        }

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
                checkPaddedResult(bools, bools.resize(r, c, true), r, c, 0, 0, true);
                checkPaddedResult(bytes, bytes.resize(r, c, (byte) -1), r, c, 0, 0, (byte) -1);
                checkPaddedResult(chars, chars.resize(r, c, 'Z'), r, c, 0, 0, 'Z');
                checkPaddedResult(shorts, shorts.resize(r, c, (short) -2), r, c, 0, 0, (short) -2);
                checkPaddedResult(ints, ints.resize(r, c, -3), r, c, 0, 0, -3);
                checkPaddedResult(longs, longs.resize(r, c, -4L), r, c, 0, 0, -4L);
                checkPaddedResult(floats, floats.resize(r, c, -0.0f), r, c, 0, 0, -0.0f);
                checkPaddedResult(doubles, doubles.resize(r, c, -0.0), r, c, 0, 0, -0.0);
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

                checkPaddedResult(bools, bools.pad(2, 3, 4, 2, true), r + 5, c + 6, 2, 4, true);
                checkPaddedResult(bytes, bytes.pad(2, 3, 4, 2, (byte) 5), r + 5, c + 6, 2, 4, (byte) 5);
                checkPaddedResult(chars, chars.pad(2, 3, 4, 2, 'A'), r + 5, c + 6, 2, 4, 'A');
                checkPaddedResult(shorts, shorts.pad(2, 3, 4, 2, (short) 6), r + 5, c + 6, 2, 4, (short) 6);
                checkPaddedResult(ints, ints.pad(2, 3, 4, 2, 7), r + 5, c + 6, 2, 4, 7);
                checkPaddedResult(longs, longs.pad(2, 3, 4, 2, 8L), r + 5, c + 6, 2, 4, 8L);
                checkPaddedResult(floats, floats.pad(2, 3, 4, 2, f), r + 5, c + 6, 2, 4, f);
                checkPaddedResult(doubles, doubles.pad(2, 3, 4, 2, d), r + 5, c + 6, 2, 4, d);

                for (final AbstractMatrix<?, ?, ?, ?, ?> source : List.of(bools, bytes, chars, shorts, ints, longs, floats, doubles)) {
                    final Object zero = Array.get(Array.newInstance(source.elementType(), 1), 0);
                    checkPaddedResult(source, source.pad(0, 0, 3, 1), r, c + 4, 0, 3, zero);
                    checkPaddedResult(source, source.pad(1, 2, 0, 0), r + 3, c, 1, 0, zero);
                }
            }
        }

        private static void checkPaddedResult(final AbstractMatrix<?, ?, ?, ?, ?> source, final AbstractMatrix<?, ?, ?, ?, ?> result, final int rows,
                final int cols, final int top, final int left, final Object fill) {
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

    /**
     * Pins the bulk-copy paths of {@code repeatElements(rowRepeats, 1)} (one row copy instead of a one-cell fill per
     * element) and {@code repeatMatrix} (rows shorter than 64 elements are tiled by doubling the filled prefix) against
     * a cell-by-cell reference, for every variant and across the narrow/wide tiling threshold.
     */
    @Nested
    class RepeatAndTiling {

        private static final int[][] SHAPES = { { 0, 0 }, { 0, 3 }, { 3, 0 }, { 1, 1 }, { 2, 3 }, { 1, 62 }, { 3, 63 }, { 2, 64 }, { 4, 65 }, { 5, 1 } };

        private static final int[][] REPEATS = { { 1, 1 }, { 2, 1 }, { 3, 1 }, { 1, 2 }, { 2, 3 }, { 1, 7 }, { 1, 64 }, { 2, 100 } };

        /** wrap canonicalizes a rowless array to 0 x 0, while random keeps the 0 x N shape the operations preserve. */
        private static IntMatrix shaped(final int[][] c, final int columnCount) {
            return c.length == 0 ? IntMatrix.random(0, columnCount, new Random(0)) : IntMatrix.wrap(c);
        }

        private static IntMatrix referenceRepeatElements(final IntMatrix m, final int rowRepeats, final int columnRepeats) {
            final int[][] c = new int[m.rowCount() * rowRepeats][m.columnCount() * columnRepeats];

            for (int i = 0; i < c.length; i++) {
                for (int j = 0; j < c[i].length; j++) {
                    c[i][j] = m.get(i / rowRepeats, j / columnRepeats);
                }
            }

            return shaped(c, m.columnCount() * columnRepeats);
        }

        private static IntMatrix referenceRepeatMatrix(final IntMatrix m, final int rowRepeats, final int columnRepeats) {
            final int[][] c = new int[m.rowCount() * rowRepeats][m.columnCount() * columnRepeats];

            for (int i = 0; i < c.length; i++) {
                for (int j = 0; j < c[i].length; j++) {
                    c[i][j] = m.get(i % m.rowCount(), j % m.columnCount());
                }
            }

            return shaped(c, m.columnCount() * columnRepeats);
        }

        private static ShortMatrix toShort(final IntMatrix m) {
            return m.mapToObj(x -> (short) x, Short.class).mapToShort(x -> x);
        }

        private static ByteMatrix toByte(final IntMatrix m) {
            return m.mapToObj(x -> (byte) x, Byte.class).mapToByte(x -> x);
        }

        private static CharMatrix toChar(final IntMatrix m) {
            return m.mapToObj(x -> (char) x, Character.class).mapToChar(x -> x);
        }

        private static BooleanMatrix toBoolean(final IntMatrix m) {
            return m.mapToObj(x -> (x & 1) == 0, Boolean.class).mapToBoolean(x -> x);
        }

        private static Matrix<String> toStrings(final IntMatrix m) {
            return m.mapToObj(x -> "s" + (x & 15), String.class);
        }

        @Test
        void repeatElementsAndRepeatMatrixMatchCellByCellReferenceForEveryVariant() {
            for (final int[] shape : SHAPES) {
                final IntMatrix m = IntMatrix.random(shape[0], shape[1], new Random(shape[0] * 131L + shape[1]));

                for (final int[] repeats : REPEATS) {
                    final int rr = repeats[0];
                    final int cr = repeats[1];
                    final String label = shape[0] + "x" + shape[1] + " repeated (" + rr + ", " + cr + ")";
                    final IntMatrix elements = referenceRepeatElements(m, rr, cr);
                    final IntMatrix tiled = referenceRepeatMatrix(m, rr, cr);

                    assertEquals(elements, m.repeatElements(rr, cr), "int repeatElements " + label);
                    assertEquals(tiled, m.repeatMatrix(rr, cr), "int repeatMatrix " + label);
                    assertEquals(elements.toLongMatrix(), m.toLongMatrix().repeatElements(rr, cr), "long repeatElements " + label);
                    assertEquals(tiled.toLongMatrix(), m.toLongMatrix().repeatMatrix(rr, cr), "long repeatMatrix " + label);
                    assertEquals(elements.toFloatMatrix(), m.toFloatMatrix().repeatElements(rr, cr), "float repeatElements " + label);
                    assertEquals(tiled.toFloatMatrix(), m.toFloatMatrix().repeatMatrix(rr, cr), "float repeatMatrix " + label);
                    assertEquals(elements.toDoubleMatrix(), m.toDoubleMatrix().repeatElements(rr, cr), "double repeatElements " + label);
                    assertEquals(tiled.toDoubleMatrix(), m.toDoubleMatrix().repeatMatrix(rr, cr), "double repeatMatrix " + label);
                    assertEquals(toShort(elements), toShort(m).repeatElements(rr, cr), "short repeatElements " + label);
                    assertEquals(toShort(tiled), toShort(m).repeatMatrix(rr, cr), "short repeatMatrix " + label);
                    assertEquals(toByte(elements), toByte(m).repeatElements(rr, cr), "byte repeatElements " + label);
                    assertEquals(toByte(tiled), toByte(m).repeatMatrix(rr, cr), "byte repeatMatrix " + label);
                    assertEquals(toChar(elements), toChar(m).repeatElements(rr, cr), "char repeatElements " + label);
                    assertEquals(toChar(tiled), toChar(m).repeatMatrix(rr, cr), "char repeatMatrix " + label);
                    assertEquals(toBoolean(elements), toBoolean(m).repeatElements(rr, cr), "boolean repeatElements " + label);
                    assertEquals(toBoolean(tiled), toBoolean(m).repeatMatrix(rr, cr), "boolean repeatMatrix " + label);
                    assertEquals(toStrings(elements), toStrings(m).repeatElements(rr, cr), "Matrix repeatElements " + label);
                    assertEquals(toStrings(tiled), toStrings(m).repeatMatrix(rr, cr), "Matrix repeatMatrix " + label);
                }
            }
        }

        @Test
        void rowsRepeatedByRepeatElementsAreIndependentCopies() {
            final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final IntMatrix repeated = m.repeatElements(3, 1);

            repeated.set(0, 0, 100);
            repeated.set(4, 2, 600);

            assertEquals(IntMatrix.wrap(new int[][] { { 100, 2, 3 }, { 1, 2, 3 }, { 1, 2, 3 }, { 4, 5, 6 }, { 4, 5, 600 }, { 4, 5, 6 } }), repeated);
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } }), m, "the source is untouched");

            final Matrix<String> strings = Matrix.wrap(String.class, new String[][] { { "a", "b" } });
            final Matrix<String> repeatedStrings = strings.repeatElements(2, 1);
            repeatedStrings.set(1, 1, "z");
            assertEquals("b", repeatedStrings.get(0, 1));
            assertEquals("b", strings.get(0, 1));
        }

        @Test
        void tileRowWritesExactlyTheRequestedTilesForNarrowAndWideRows() {
            final Random random = new Random(27);

            for (int length = 0; length <= 70; length++) {
                for (final int repeats : new int[] { 1, 2, 3, 5, 8, 17, 64, 65 }) {
                    final int[] source = random.ints(length).toArray();
                    final int[] target = new int[length * repeats + 3];
                    Arrays.fill(target, -7);

                    AbstractMatrix.tileRow(source, target, length, repeats);

                    for (int p = 0; p < length * repeats; p++) {
                        assertEquals(source[p % length], target[p], "length " + length + ", repeats " + repeats + ", position " + p);
                    }

                    assertArrayEquals(new int[] { -7, -7, -7 }, Arrays.copyOfRange(target, length * repeats, target.length),
                            "no write past the tiles for length " + length + ", repeats " + repeats);
                }
            }

            final String[] words = { "x", null, "z" };
            final String[] tiledWords = new String[7];
            AbstractMatrix.tileRow(words, tiledWords, 2, 3);
            assertArrayEquals(new String[] { "x", null, "x", null, "x", null, null }, tiledWords);
        }

        @Test
        void repeatMatrixOfColumnVectorAcrossManyColumns() {
            final IntMatrix column = IntMatrix.range(0, 1000).reshape(1000, 1);
            final IntMatrix tiled = column.repeatMatrix(1, 1000);

            assertEquals(1000, tiled.rowCount());
            assertEquals(1000, tiled.columnCount());

            for (int i = 0; i < 1000; i += 37) {
                final int[] row = tiled.rowView(i);

                for (int j = 0; j < 1000; j++) {
                    assertEquals(i, row[j]);
                }
            }

            assertNotSame(tiled.rowView(0), tiled.rowView(1));
        }

        @Test
        void repeatReshapeStackAndZeroByZeroZipFastPathsMatchContracts() {
            // repeatElements across inline (<= 8) and Arrays.fill (> 8) thresholds & repeatMatrix across row/col repeats.
            final IntMatrix m2x3 = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            for (final int rr : new int[] { 1, 3 }) {
                for (final int cr : new int[] { 1, 2, 8, 9, 17 }) {
                    final IntMatrix repElem = m2x3.repeatElements(rr, cr);
                    assertEquals(2 * rr, repElem.rowCount());
                    assertEquals(3 * cr, repElem.columnCount());
                    for (int i = 0; i < 2 * rr; i++) {
                        for (int j = 0; j < 3 * cr; j++) {
                            assertEquals(m2x3.get(i / rr, j / cr), repElem.get(i, j));
                        }
                    }
                    final IntMatrix repMat = m2x3.repeatMatrix(rr, cr);
                    assertEquals(2 * rr, repMat.rowCount());
                    assertEquals(3 * cr, repMat.columnCount());
                    for (int i = 0; i < 2 * rr; i++) {
                        for (int j = 0; j < 3 * cr; j++) {
                            assertEquals(m2x3.get(i % 2, j % 3), repMat.get(i, j));
                        }
                    }
                }
            }

            // reshapeAndPad same-shape & same-column-count fast paths (LongMatrix & DoubleMatrix & Matrix).
            final LongMatrix lm = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            final LongMatrix lmSame = lm.reshapeAndPad(2, 2);
            assertEquals(lm, lmSame);
            assertNotSame(lm.rowView(0), lmSame.rowView(0));
            assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L }, { 0L, 0L } }), lm.reshapeAndPad(3, 2));

            final DoubleMatrix dm = DoubleMatrix.from(new float[][] { { 1.5f, -2.5f } });
            assertEquals(DoubleMatrix.wrap(new double[][] { { 1.5, -2.5 } }), dm);
            assertEquals(DoubleMatrix.wrap(new double[][] { { 1.5, -2.5 }, { 0.0, 0.0 } }), dm.reshapeAndPad(2, 2));

            // Matrix<T>: the same-shape fast path returns an independent copy with the element type kept, and relayouts copy
            // runs that straddle source rows (2-element source rows into 3-column rows, padded with null).
            final Matrix<String> om = Matrix.wrap(String.class, new String[][] { { "a", "b" }, { "c", "d" } });
            final Matrix<String> omSame = om.reshapeAndPad(2, 2);
            assertEquals(om, omSame);
            assertNotSame(om.rowView(0), omSame.rowView(0));
            assertEquals(String.class, omSame.elementType());
            assertEquals(Matrix.wrap(String.class, new String[][] { { "a", "b", "c" }, { "d", null, null } }), om.reshapeAndPad(2, 3));
            final Matrix<Integer> omTall = Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            assertEquals(Matrix.wrap(new Integer[][] { { 1, 2, 3, 4, 5, 6 } }), omTall.reshapeAndPad(1, 6));

            // stackHorizontally with zero-column operands & Matrices.stackCompatibleStorage on R x 0 shapes.
            final IntMatrix r3x0 = IntMatrix.wrap(new int[3][0]);
            final IntMatrix r3x2 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            assertEquals(r3x2, r3x0.stackHorizontally(r3x2));
            assertEquals(r3x2, r3x2.stackHorizontally(r3x0));
            final IntMatrix hStacked0 = Matrices.stackHorizontally(List.of(r3x0, r3x0));
            assertEquals(3, hStacked0.rowCount());
            assertEquals(0, hStacked0.columnCount());
            assertNotSame(hStacked0.rowView(0), hStacked0.rowView(1));
            final IntMatrix vStacked0 = Matrices.stackVertically(List.of(r3x0, r3x0));
            assertEquals(6, vStacked0.rowCount());
            assertEquals(0, vStacked0.columnCount());
            assertNotSame(vStacked0.rowView(0), vStacked0.rowView(5));

            // 0 x 0 primitive zip short-circuits return shared empty singletons.
            assertSame(ByteMatrix.empty(), Matrices.zip(List.of(ByteMatrix.empty(), ByteMatrix.empty()), (x, y) -> x));
            assertSame(IntMatrix.empty(), Matrices.zipToInt(ByteMatrix.empty(), ByteMatrix.empty(), (x, y) -> x + y));
            assertSame(IntMatrix.empty(), Matrices.zip(List.of(IntMatrix.empty(), IntMatrix.empty()), Integer::sum));
            assertSame(LongMatrix.empty(), Matrices.zipToLong(IntMatrix.empty(), IntMatrix.empty(), (x, y) -> (long) x + y));
            assertSame(LongMatrix.empty(), Matrices.zip(List.of(LongMatrix.empty(), LongMatrix.empty()), Long::sum));
            assertSame(DoubleMatrix.empty(), Matrices.zipToDouble(LongMatrix.empty(), LongMatrix.empty(), (x, y) -> (double) x + y));
            assertSame(DoubleMatrix.empty(), Matrices.zip(List.of(DoubleMatrix.empty(), DoubleMatrix.empty()), Double::sum));
        }
    }

    @Nested
    class TransposeAndRotation {

        @Test
        void everyPrimitiveCopiesCorrectCoordinatesAcrossTileBoundaries() {
            // Include a final partial tile in both directions and narrow inputs that skip tiling.
            for (final int[] shape : new int[][] { { 1, 65 }, { 65, 1 }, { 2, 4097 }, { 3, 67 }, { 67, 3 }, { 63, 63 }, { 64, 64 }, { 35, 69 }, { 69, 35 } }) {
                for (final AbstractMatrix<?, ?, ?, ?, ?> source : primitiveMatrices(shape[0], shape[1])) {
                    checkGeometricCopies(source);
                }
            }
        }

        @Test
        void floatingPointCopiesPreserveNaNPayloadsAndNegativeZero() {
            final int floatBits = 0x7fc12345;
            final long doubleBits = 0xfff8123456789abcL;
            final FloatMatrix floats = FloatMatrix.wrap(new float[65][67]);
            final DoubleMatrix doubles = DoubleMatrix.wrap(new double[65][67]);
            floats.set(0, 66, Float.intBitsToFloat(floatBits));
            doubles.set(0, 66, Double.longBitsToDouble(doubleBits));
            floats.set(64, 0, -0.0f);
            doubles.set(64, 0, -0.0);

            assertEquals(floatBits, Float.floatToRawIntBits(floats.rotate90().get(66, 64)));
            assertEquals(doubleBits, Double.doubleToRawLongBits(doubles.rotate270().get(0, 0)));
            assertEquals(floatBits, Float.floatToRawIntBits(floats.transpose().get(66, 0)));
            assertEquals(doubleBits, Double.doubleToRawLongBits(doubles.rotate180().get(64, 0)));
            assertEquals(Integer.MIN_VALUE, Float.floatToRawIntBits(floats.rotate270().get(66, 64)));
            assertEquals(Long.MIN_VALUE, Double.doubleToRawLongBits(doubles.flipVertically().get(0, 0)));
        }

        @Test
        void emptyShapesRetainOtherDimensionAndOwnDistinctEmptyRows() {
            for (final AbstractMatrix<?, ?, ?, ?, ?> source : primitiveMatrices(0, 0)) {
                assertSame(source, source.transpose());
                assertSame(source, source.rotate90());
                assertSame(source, source.rotate270());
            }

            for (final AbstractMatrix<?, ?, ?, ?, ?> source : primitiveMatrices(0, 65)) {
                checkGeometricCopies(source);
            }

            for (final AbstractMatrix<?, ?, ?, ?, ?> source : primitiveMatrices(65, 0)) {
                checkGeometricCopies(source);
            }
        }

        private static List<AbstractMatrix<?, ?, ?, ?, ?>> primitiveMatrices(final int rows, final int columns) {
            final Random random = new Random(237L);
            return List.of(BooleanMatrix.random(rows, columns, random), ByteMatrix.random(rows, columns, random), CharMatrix.random(rows, columns, random),
                    ShortMatrix.random(rows, columns, random), IntMatrix.random(rows, columns, random), LongMatrix.random(rows, columns, random),
                    FloatMatrix.random(rows, columns, random), DoubleMatrix.random(rows, columns, random));
        }

        private static void checkGeometricCopies(final AbstractMatrix<?, ?, ?, ?, ?> source) {
            final AbstractMatrix<?, ?, ?, ?, ?> original = source.copy();
            final AbstractMatrix<?, ?, ?, ?, ?> transpose = source.transpose();
            final AbstractMatrix<?, ?, ?, ?, ?> clockwise = source.rotate90();
            final AbstractMatrix<?, ?, ?, ?, ?> counterclockwise = source.rotate270();
            final AbstractMatrix<?, ?, ?, ?, ?> horizontal = source.flipHorizontally();
            final AbstractMatrix<?, ?, ?, ?, ?> vertical = source.flipVertically();
            final AbstractMatrix<?, ?, ?, ?, ?> halfTurn = source.rotate180();
            final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            Collections.addAll(seen, source.unsafeBackingArray());

            assertEquals(original, source);
            for (final AbstractMatrix<?, ?, ?, ?, ?> copy : List.of(transpose, clockwise, counterclockwise, horizontal, vertical, halfTurn)) {
                final boolean swapsAxes = copy != horizontal && copy != vertical && copy != halfTurn;
                assertEquals(swapsAxes ? source.columnCount() : source.rowCount(), copy.rowCount());
                assertEquals(swapsAxes ? source.rowCount() : source.columnCount(), copy.columnCount());

                for (int i = 0; i < copy.rowCount(); i++) {
                    assertTrue(seen.add(copy.rowView(i)), "A result reused an existing row");
                }
            }

            for (int i = 0; i < original.rowCount(); i++) {
                for (int j = 0; j < original.columnCount(); j++) {
                    final Object value = Array.get(original.rowView(i), j);
                    assertEquals(value, Array.get(transpose.rowView(j), i));
                    assertEquals(value, Array.get(clockwise.rowView(j), original.rowCount() - i - 1));
                    assertEquals(value, Array.get(counterclockwise.rowView(original.columnCount() - j - 1), i));
                    assertEquals(value, Array.get(horizontal.rowView(i), original.columnCount() - j - 1));
                    assertEquals(value, Array.get(vertical.rowView(original.rowCount() - i - 1), j));
                    assertEquals(value, Array.get(halfTurn.rowView(original.rowCount() - i - 1), original.columnCount() - j - 1));
                }
            }
        }

        @Test
        void tiledTransposeRotationsAndSinglePassFlipsMatchReferenceAcrossAllVariants() {
            final Random random = new Random(20261121L);

            for (final int[] shape : new int[][] { { 63, 65 }, { 64, 64 }, { 65, 70 }, { 70, 65 }, { 100, 73 } }) {
                final int r = shape[0];
                final int c = shape[1];
                final IntMatrix im = IntMatrix.random(r, c, random);
                final List<AbstractMatrix<?, ?, ?, ?, ?>> variants = List.of(im, im.toLongMatrix(), im.toFloatMatrix(), im.toDoubleMatrix(),
                        im.mapToObj(x -> (short) x, Short.class).mapToShort(x -> x), im.mapToObj(x -> (byte) x, Byte.class).mapToByte(x -> x),
                        im.mapToObj(x -> (char) x, Character.class).mapToChar(x -> x), im.mapToObj(x -> (x & 1) == 0, Boolean.class).mapToBoolean(x -> x),
                        im.mapToObj(x -> "v" + (x & 31), String.class));

                for (final AbstractMatrix<?, ?, ?, ?, ?> m : variants) {
                    final String label = m.getClass().getSimpleName() + " " + r + "x" + c;
                    final AbstractMatrix<?, ?, ?, ?, ?> transposed = m.transpose();
                    assertEquals(c, transposed.rowCount(), label);
                    assertEquals(r, transposed.columnCount(), label);
                    assertEquals(m, transposed.transpose(), label + " transpose^2");

                    final AbstractMatrix<?, ?, ?, ?, ?> r90 = m.rotate90();
                    final AbstractMatrix<?, ?, ?, ?, ?> r180 = m.rotate180();
                    final AbstractMatrix<?, ?, ?, ?, ?> r270 = m.rotate270();
                    assertEquals(r180, r90.rotate90(), label + " r90^2 == r180");
                    assertEquals(r270, r180.rotate90(), label + " r90^3 == r270");
                    assertEquals(m, r90.rotate270(), label + " r90*r270 == id");
                    assertEquals(m, r180.rotate180(), label + " r180^2 == id");

                    final AbstractMatrix<?, ?, ?, ?, ?> fh = m.flipHorizontally();
                    final AbstractMatrix<?, ?, ?, ?, ?> fv = m.flipVertically();
                    assertEquals(m, fh.flipHorizontally(), label + " fh^2 == id");
                    assertEquals(m, fv.flipVertically(), label + " fv^2 == id");
                    assertEquals(r180, fh.flipVertically(), label + " fh*fv == r180");
                }

                // Exact coordinate check of every cell for tiled transpose/rotate90/rotate270 and the single-pass ops.
                final IntMatrix t = im.transpose();
                final IntMatrix r90 = im.rotate90();
                final IntMatrix r180 = im.rotate180();
                final IntMatrix r270 = im.rotate270();
                final IntMatrix fh = im.flipHorizontally();
                final IntMatrix fv = im.flipVertically();

                for (int i = 0; i < r; i++) {
                    for (int j = 0; j < c; j++) {
                        final int v = im.get(i, j);
                        assertEquals(v, t.get(j, i));
                        assertEquals(v, r90.get(j, r - 1 - i));
                        assertEquals(v, r180.get(r - 1 - i, c - 1 - j));
                        assertEquals(v, r270.get(c - 1 - j, i));
                        assertEquals(v, fh.get(i, c - 1 - j));
                        assertEquals(v, fv.get(r - 1 - i, j));
                    }
                }

                // Every other variant must place each cell exactly where IntMatrix does: the element-wise conversion
                // commutes with any permutation of cells, so f(op(im)) == op(f(im)) pins the coordinates exactly
                // (a self-inverse coordinate bug would survive the round-trip identities above).
                final List<Function<IntMatrix, AbstractMatrix<?, ?, ?, ?, ?>>> conversions = List.of(IntMatrix::toLongMatrix, IntMatrix::toFloatMatrix,
                        IntMatrix::toDoubleMatrix, x -> x.mapToObj(v -> (short) v, Short.class).mapToShort(v -> v),
                        x -> x.mapToObj(v -> (byte) v, Byte.class).mapToByte(v -> v), x -> x.mapToObj(v -> (char) v, Character.class).mapToChar(v -> v),
                        x -> x.mapToObj(v -> (v & 1) == 0, Boolean.class).mapToBoolean(v -> v), x -> x.mapToObj(v -> "v" + v, String.class));

                for (final Function<IntMatrix, AbstractMatrix<?, ?, ?, ?, ?>> f : conversions) {
                    final AbstractMatrix<?, ?, ?, ?, ?> m = f.apply(im);
                    final String label = m.getClass().getSimpleName() + " " + r + "x" + c;
                    assertEquals(f.apply(t), m.transpose(), label + " transpose coordinates");
                    assertEquals(f.apply(r90), m.rotate90(), label + " rotate90 coordinates");
                    assertEquals(f.apply(r180), m.rotate180(), label + " rotate180 coordinates");
                    assertEquals(f.apply(r270), m.rotate270(), label + " rotate270 coordinates");
                    assertEquals(f.apply(fh), m.flipHorizontally(), label + " flipHorizontally coordinates");
                    assertEquals(f.apply(fv), m.flipVertically(), label + " flipVertically coordinates");
                }
            }
        }

        @Test
        void skinnyAndTiledRotationsTransposeAndColumnMajorToArrayMatchReferenceAcrossAllNineTypes() {
            final Random rng = new Random(99);

            for (final int[] shape : new int[][] { { 1, 100 }, { 100, 1 }, { 2, 100 }, { 100, 2 }, { 17, 90 }, { 90, 17 }, { 70, 70 } }) {
                final int rows = shape[0];
                final int cols = shape[1];

                final IntMatrix im = IntMatrix.random(rows, cols, rng);
                verifyShapeOpsAndColumnMajor(im, rows, cols);

                final BooleanMatrix bm = BooleanMatrix.random(rows, cols, rng);
                assertEquals(bm, bm.transpose().transpose());
                assertEquals(bm, bm.rotate90().rotate270());
                assertEquals(bm.rotate180(), bm.rotate90().rotate90());
                final Boolean[] bmExpected = new Boolean[rows * cols];
                for (int j = 0, k = 0; j < cols; j++) {
                    for (int i = 0; i < rows; i++) {
                        bmExpected[k++] = bm.get(i, j);
                    }
                }
                assertArrayEquals(bmExpected, bm.columnMajorStream().toArray(Boolean[]::new));
                final ObjIteratorEx<Boolean> bmIt = matrixIterator(bm.columnMajorStream());
                bmIt.advance(Math.min(rows + 1, rows * cols));
                assertArrayEquals(Arrays.copyOfRange(bmExpected, Math.min(rows + 1, rows * cols), bmExpected.length), bmIt.toArray(new Boolean[0]));

                final ByteMatrix by = ByteMatrix.random(rows, cols, rng);
                assertEquals(by, by.transpose().transpose());
                assertEquals(by, by.rotate90().rotate270());
                assertEquals(by.transpose().flatten(), by.columnMajorStream().toByteList());

                final CharMatrix cm = CharMatrix.random(rows, cols, rng);
                assertEquals(cm, cm.transpose().transpose());
                assertEquals(cm, cm.rotate90().rotate270());
                assertEquals(cm.transpose().flatten(), cm.columnMajorStream().toCharList());

                final ShortMatrix sm = ShortMatrix.random(rows, cols, rng);
                assertEquals(sm, sm.transpose().transpose());
                assertEquals(sm, sm.rotate90().rotate270());
                assertEquals(sm.transpose().flatten(), sm.columnMajorStream().toShortList());

                final LongMatrix lm = LongMatrix.random(rows, cols, rng);
                assertEquals(lm, lm.transpose().transpose());
                assertEquals(lm, lm.rotate90().rotate270());
                assertEquals(lm.transpose().flatten(), lm.columnMajorStream().toLongList());

                final FloatMatrix fm = FloatMatrix.random(rows, cols, rng);
                assertEquals(fm, fm.transpose().transpose());
                assertEquals(fm, fm.rotate90().rotate270());
                assertEquals(fm.transpose().flatten(), fm.columnMajorStream().toFloatList());

                final DoubleMatrix dm = DoubleMatrix.random(rows, cols, rng);
                assertEquals(dm, dm.transpose().transpose());
                assertEquals(dm, dm.rotate90().rotate270());
                assertEquals(dm.transpose().flatten(), dm.columnMajorStream().toDoubleList());

                final Matrix<Integer> gm = im.boxed();
                assertEquals(gm, gm.transpose().transpose());
                assertEquals(gm, gm.rotate90().rotate270());
                assertEquals(gm.rotate180(), gm.rotate90().rotate90());
            }
        }

        private static void verifyShapeOpsAndColumnMajor(final IntMatrix m, final int rows, final int cols) {
            final IntMatrix t = m.transpose();
            final IntMatrix r90 = m.rotate90();
            final IntMatrix r270 = m.rotate270();
            assertEquals(cols, t.rowCount());
            assertEquals(rows, t.columnCount());

            for (int i = 0; i < rows; i++) {
                for (int j = 0; j < cols; j++) {
                    final int v = m.get(i, j);
                    assertEquals(v, t.get(j, i));
                    assertEquals(v, r90.get(j, rows - 1 - i));
                    assertEquals(v, r270.get(cols - 1 - j, i));
                }
            }

            // Partial column advance before tiled toArray().
            final int[] expected = t.flatten().toArray();
            final int skip = Math.min(rows > 1 ? rows / 2 : 1, expected.length);
            final IntIteratorEx it = (IntIteratorEx) matrixIterator(m.columnMajorStream());
            it.advance(skip);
            assertArrayEquals(Arrays.copyOfRange(expected, skip, expected.length), it.toArray());
        }

        @Test
        void allNineMatrixClassesTransposeRotationsAndColumnMajorTiledParity() {
            // Shapes exercise TRANSPOSE_TILE_MIN_SIDE=2, tall-wide (65x64, 100x65), narrow (100x3, 3x100), and power-of-2 heights (64x64, 128x65).
            final int[][] shapes = { { 2, 70 }, { 70, 2 }, { 3, 70 }, { 70, 3 }, { 64, 64 }, { 65, 64 }, { 100, 65 }, { 128, 65 } };

            for (final int[] shape : shapes) {
                final int rows = shape[0];
                final int cols = shape[1];
                final boolean[][] bools = new boolean[rows][cols];
                final byte[][] bytes = new byte[rows][cols];
                final char[][] chars = new char[rows][cols];
                final short[][] shorts = new short[rows][cols];
                final int[][] ints = new int[rows][cols];
                final long[][] longs = new long[rows][cols];
                final float[][] floats = new float[rows][cols];
                final double[][] doubles = new double[rows][cols];
                final Integer[][] objs = new Integer[rows][cols];

                for (int i = 0; i < rows; i++) {
                    for (int j = 0; j < cols; j++) {
                        final int v = i * 131 + j * 17 + 1;
                        bools[i][j] = (v & 3) == 0;
                        bytes[i][j] = (byte) v;
                        chars[i][j] = (char) (32 + (v % 95));
                        shorts[i][j] = (short) v;
                        ints[i][j] = v;
                        longs[i][j] = v * 1_000_003L;
                        floats[i][j] = v * 0.25f;
                        doubles[i][j] = v * 0.125d;
                        objs[i][j] = v;
                    }
                }

                final BooleanMatrix bm = BooleanMatrix.wrap(bools);
                final ByteMatrix bym = ByteMatrix.wrap(bytes);
                final CharMatrix cm = CharMatrix.wrap(chars);
                final ShortMatrix sm = ShortMatrix.wrap(shorts);
                final IntMatrix im = IntMatrix.wrap(ints);
                final LongMatrix lm = LongMatrix.wrap(longs);
                final FloatMatrix fm = FloatMatrix.wrap(floats);
                final DoubleMatrix dm = DoubleMatrix.wrap(doubles);
                final Matrix<Integer> om = Matrix.wrap(Integer.class, objs);

                // Transpose / rotate90 / rotate270 spot-check against exact coordinate formulas.
                final BooleanMatrix bt = bm.transpose();
                final ByteMatrix byt = bym.transpose();
                final CharMatrix ct = cm.transpose();
                final ShortMatrix st = sm.transpose();
                final IntMatrix it = im.transpose();
                final IntMatrix ir90 = im.rotate90();
                final IntMatrix ir270 = im.rotate270();
                final LongMatrix lt = lm.transpose();
                final FloatMatrix ft = fm.transpose();
                final DoubleMatrix dt = dm.transpose();
                final Matrix<Integer> ot = om.transpose();

                for (int i = 0; i < rows; i++) {
                    for (int j = 0; j < cols; j++) {
                        assertEquals(bools[i][j], bt.get(j, i));
                        assertEquals(bytes[i][j], byt.get(j, i));
                        assertEquals(chars[i][j], ct.get(j, i));
                        assertEquals(shorts[i][j], st.get(j, i));
                        assertEquals(ints[i][j], it.get(j, i));
                        assertEquals(ints[rows - 1 - i][j], ir90.get(j, i));
                        assertEquals(ints[i][cols - 1 - j], ir270.get(j, i));
                        assertEquals(longs[i][j], lt.get(j, i));
                        assertEquals(floats[i][j], ft.get(j, i));
                        assertEquals(doubles[i][j], dt.get(j, i));
                        assertEquals(objs[i][j], ot.get(j, i));
                    }
                }

                // Column-major toArray() and partial-advance toArray() parity.
                final int total = rows * cols;
                final int skip = 7;
                final int[] expectedIntColMajor = new int[total];
                int idx = 0;
                for (int j = 0; j < cols; j++) {
                    for (int i = 0; i < rows; i++) {
                        expectedIntColMajor[idx++] = ints[i][j];
                    }
                }

                assertArrayEquals(expectedIntColMajor, im.columnMajorStream().toArray());
                assertArrayEquals(Arrays.copyOfRange(expectedIntColMajor, skip, total), im.columnMajorStream().skip(skip).toArray());

                final Boolean[] bCol = bm.columnMajorStream().toArray(Boolean[]::new);
                final List<Boolean> bColList = bm.columnMajorStream().toList();
                final byte[] byCol = bym.columnMajorStream().toArray();
                final char[] cCol = cm.columnMajorStream().toArray();
                final short[] sCol = sm.columnMajorStream().toArray();
                final long[] lCol = lm.columnMajorStream().toArray();
                final float[] fCol = fm.columnMajorStream().toArray();
                final double[] dCol = dm.columnMajorStream().toArray();
                final Object[] oCol = om.columnMajorStream().toArray();
                final double[] dColPartial = dm.columnMajorStream().skip(skip).toArray();

                assertEquals(total, bCol.length);
                assertEquals(total, bColList.size());
                assertEquals(total - skip, dColPartial.length);
                for (int k = 0; k < total; k++) {
                    final int j = k / rows;
                    final int i = k % rows;
                    assertEquals(bools[i][j], bCol[k]);
                    assertEquals(bools[i][j], bColList.get(k));
                    assertEquals(bytes[i][j], byCol[k]);
                    assertEquals(chars[i][j], cCol[k]);
                    assertEquals(shorts[i][j], sCol[k]);
                    assertEquals(longs[i][j], lCol[k]);
                    assertEquals(floats[i][j], fCol[k]);
                    assertEquals(doubles[i][j], dCol[k]);
                    assertEquals(objs[i][j], oCol[k]);
                    if (k >= skip) {
                        assertEquals(doubles[i][j], dColPartial[k - skip]);
                    }
                }
            }
        }
    }

    @Nested
    class DiagonalsTraversalAndFactories {

        @Test
        void rectangularDiagonalsUseTheShorterDimension() {
            final LongMatrix wide = LongMatrix.wrap(new long[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertArrayEquals(new long[] { 1, 5 }, wide.mainDiagonalCopy());
            assertArrayEquals(new long[] { 3, 5 }, wide.antiDiagonalCopy());
            assertEquals(List.of(Point.of(0, 0), Point.of(1, 1)), wide.mainDiagonalPoints().toList());
            assertEquals(List.of(Point.of(0, 2), Point.of(1, 1)), wide.antiDiagonalPoints().toList());
            wide.setMainDiagonal(new long[] { 10, 20 });
            wide.setAntiDiagonal(new long[] { 30, 40 });
            assertArrayEquals(new long[] { 10, 40 }, wide.mainDiagonalStream().toArray());
            assertArrayEquals(new long[] { 30, 40 }, wide.antiDiagonalStream().toArray());

            final LongMatrix tall = LongMatrix.wrap(new long[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            assertArrayEquals(new long[] { 1, 4 }, tall.mainDiagonalCopy());
            assertArrayEquals(new long[] { 2, 3 }, tall.antiDiagonalCopy());

            final FloatMatrix floatWide = FloatMatrix.wrap(new float[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertArrayEquals(new float[] { 1, 5 }, floatWide.mainDiagonalCopy());
            assertArrayEquals(new float[] { 3, 5 }, floatWide.antiDiagonalCopy());

            final DoubleMatrix doubleTall = DoubleMatrix.wrap(new double[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            assertArrayEquals(new double[] { 1, 4 }, doubleTall.mainDiagonalCopy());
            assertArrayEquals(new double[] { 2, 3 }, doubleTall.antiDiagonalCopy());
        }

        @ParameterizedTest(name = "{0}: parallel index traversal visits each cell exactly once")
        @MethodSource("com.landawn.abacus.matrix.MatrixShapeContractTest#emptyMatrices")
        void parallelIndexTraversal(final String kind, final AbstractMatrix<?, ?, ?, ?, ?> empty) {
            final var visits = new AtomicIntegerArray(32 * 64);
            final var matrix = empty.resize(32, 64);
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> matrix.forEachIndices((row, column) -> visits.incrementAndGet(row * 64 + column)));
            for (int cell = 0; cell < visits.length(); cell++) {
                assertEquals(1, visits.get(cell), "cell " + cell);
            }
        }

        @Test
        void randomFactoriesAcceptReproducibleGeneratorsAndPreserveZeroByN() {
            assertEquals(LongMatrix.random(3, 4, new Random(17)), LongMatrix.random(3, 4, new Random(17)));
            assertEquals(FloatMatrix.random(3, 4, new Random(17)), FloatMatrix.random(3, 4, new Random(17)));
            assertEquals(DoubleMatrix.random(3, 4, new Random(17)), DoubleMatrix.random(3, 4, new Random(17)));

            assertShape(LongMatrix.random(0, 5, new Random(1)), 0, 5);
            assertShape(FloatMatrix.random(0, 5, new Random(1)), 0, 5);
            assertShape(DoubleMatrix.random(0, 5, new Random(1)), 0, 5);

            assertThrows(IllegalArgumentException.class, () -> LongMatrix.randomRow(1, (RandomGenerator) null));
            assertThrows(IllegalArgumentException.class, () -> FloatMatrix.random(1, 1, null));
            assertThrows(IllegalArgumentException.class, () -> DoubleMatrix.random(1, 1, null));
        }
    }
}
