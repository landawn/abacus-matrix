package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.landawn.abacus.util.Dataset;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.stream.BaseStream;
import com.landawn.abacus.util.stream.Stream;

/** Shared storage, snapshot, overlap, and row-copy contracts intentionally exercised across matrix implementations. */
class MatrixStorageContractTest extends MatrixTestSupport {

    @Nested
    class NumericStorage {

        private static List<AbstractMatrix<?, ?, ?, ?, ?>> matrices(final int rows, final int columns) {
            final IntMatrix ints = new IntMatrix(new int[rows][columns], columns);
            for (int i = 0; i < rows; i++) {
                for (int j = 0; j < columns; j++) {
                    ints.set(i, j, i * columns + j + 1);
                }
            }
            return List.of(ints, ints.toLongMatrix(), ints.toFloatMatrix(), ints.toDoubleMatrix());
        }

        private static void assertShape(final AbstractMatrix<?, ?, ?, ?, ?> matrix, final int rows, final int columns) {
            assertEquals(rows, matrix.rowCount());
            assertEquals(columns, matrix.columnCount());
        }

        private static double cell(final AbstractMatrix<?, ?, ?, ?, ?> matrix, final int row, final int column) {
            return ((Number) Array.get(matrix.rowView(row), column)).doubleValue();
        }

        private static void setCell(final AbstractMatrix<?, ?, ?, ?, ?> matrix, final int row, final int column, final int value) {
            Array.setInt(matrix.rowView(row), column, value);
        }

        private static Object backingRows(final AbstractMatrix<?, ?, ?, ?, ?> matrix, final int... indices) {
            final Object result = Array.newInstance(matrix.rowView(0).getClass(), indices.length);
            for (int i = 0; i < indices.length; i++) {
                Array.set(result, i, matrix.rowView(indices[i]));
            }
            return result;
        }

        private static void copyFrom(final AbstractMatrix<?, ?, ?, ?, ?> matrix, final int row, final int column, final Object source) {
            if (matrix instanceof IntMatrix m) {
                m.copyFrom(row, column, (int[][]) source);
            } else if (matrix instanceof LongMatrix m) {
                m.copyFrom(row, column, (long[][]) source);
            } else if (matrix instanceof FloatMatrix m) {
                m.copyFrom(row, column, (float[][]) source);
            } else if (matrix instanceof DoubleMatrix m) {
                m.copyFrom(row, column, (double[][]) source);
            } else {
                throw new AssertionError(matrix.getClass());
            }
        }

        private static void setAntiDiagonal(final AbstractMatrix<?, ?, ?, ?, ?> matrix, final Object values) {
            if (matrix instanceof IntMatrix m) {
                m.setAntiDiagonal((int[]) values);
            } else if (matrix instanceof LongMatrix m) {
                m.setAntiDiagonal((long[]) values);
            } else if (matrix instanceof FloatMatrix m) {
                m.setAntiDiagonal((float[]) values);
            } else if (matrix instanceof DoubleMatrix m) {
                m.setAntiDiagonal((double[]) values);
            } else {
                throw new AssertionError(matrix.getClass());
            }
        }

        private static Matrix<?> boxed(final AbstractMatrix<?, ?, ?, ?, ?> matrix) {
            if (matrix instanceof IntMatrix m) {
                return m.boxed();
            }
            if (matrix instanceof LongMatrix m) {
                return m.boxed();
            }
            if (matrix instanceof FloatMatrix m) {
                return m.boxed();
            }
            if (matrix instanceof DoubleMatrix m) {
                return m.boxed();
            }
            throw new AssertionError(matrix.getClass());
        }

        private static Matrix<?> mapped(final AbstractMatrix<?, ?, ?, ?, ?> matrix) {
            if (matrix instanceof IntMatrix m) {
                return m.mapToObj(value -> value + 1, int.class);
            }
            if (matrix instanceof LongMatrix m) {
                return m.mapToObj(value -> value + 1, long.class);
            }
            if (matrix instanceof FloatMatrix m) {
                return m.mapToObj(value -> value + 1, float.class);
            }
            if (matrix instanceof DoubleMatrix m) {
                return m.mapToObj(value -> value + 1, double.class);
            }
            throw new AssertionError(matrix.getClass());
        }

        private static void assertValues(final double[] expected, final Object actual) {
            assertEquals(expected.length, Array.getLength(actual));
            for (int i = 0; i < expected.length; i++) {
                assertEquals(expected[i], ((Number) Array.get(actual, i)).doubleValue(), "element " + i);
            }
        }

        @Test
        public void testTrustedCopyAndWideningFactoriesStillOwnIndependentRows() {
            final int[] ints = { 7, 8 };
            final long[] longs = { 7, 8 };
            final float[] floats = { 7, 8 };
            final double[] doubles = { 7, 8 };
            final List<AbstractMatrix<?, ?, ?, ?, ?>> copies = List.of(IntMatrix.copyOf(ints, ints), LongMatrix.copyOf(longs, longs),
                    FloatMatrix.copyOf(floats, floats), DoubleMatrix.copyOf(doubles, doubles));
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : copies) {
                assertNotSame(matrix.rowView(0), matrix.rowView(1));
                setCell(matrix, 0, 0, 99);
                assertEquals(7d, cell(matrix, 1, 0));
            }
            assertEquals(7, ints[0]);
            assertEquals(7L, longs[0]);
            assertEquals(7f, floats[0]);
            assertEquals(7d, doubles[0]);

            final char[] chars = { 1, 2 };
            final byte[] bytes = { 1, 2 };
            final short[] shorts = { 1, 2 };
            final int[] smallInts = { 1, 2 };
            final long[] smallLongs = { 1, 2 };
            final float[] smallFloats = { 1, 2 };
            final List<AbstractMatrix<?, ?, ?, ?, ?>> widened = List.of(IntMatrix.from(chars, chars), IntMatrix.from(bytes, bytes),
                    IntMatrix.from(shorts, shorts), LongMatrix.from(smallInts, smallInts), FloatMatrix.from(smallInts, smallInts),
                    DoubleMatrix.from(smallInts, smallInts), DoubleMatrix.from(smallLongs, smallLongs), DoubleMatrix.from(smallFloats, smallFloats));
            chars[0] = 9;
            bytes[0] = 9;
            shorts[0] = 9;
            smallInts[0] = 9;
            smallLongs[0] = 9;
            smallFloats[0] = 9;
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : widened) {
                assertEquals(1d, cell(matrix, 0, 0));
                assertNotSame(matrix.rowView(0), matrix.rowView(1));
                setCell(matrix, 0, 0, 99);
                assertEquals(1d, cell(matrix, 1, 0));
            }
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(ints, ints));
            assertThrows(IllegalArgumentException.class, () -> LongMatrix.wrap(longs, longs));
            assertThrows(IllegalArgumentException.class, () -> FloatMatrix.wrap(floats, floats));
            assertThrows(IllegalArgumentException.class, () -> DoubleMatrix.wrap(doubles, doubles));
        }

        @Test
        public void testTrustedDiagonalFactoriesRetainPrecedenceAndIndependentStorage() {
            final int[] ints = { 1, 2, 3 };
            final long[] longs = { 1, 2, 3 };
            final float[] floats = { 1, 2, 3 };
            final double[] doubles = { 1, 2, 3 };
            final List<AbstractMatrix<?, ?, ?, ?, ?>> matrices = List.of(IntMatrix.ofDiagonals(ints, new int[] { 4, 5, 6 }),
                    LongMatrix.ofDiagonals(longs, new long[] { 4, 5, 6 }), FloatMatrix.ofDiagonals(floats, new float[] { 4, 5, 6 }),
                    DoubleMatrix.ofDiagonals(doubles, new double[] { 4, 5, 6 }));
            ints[0] = 99;
            longs[0] = 99;
            floats[0] = 99;
            doubles[0] = 99;
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : matrices) {
                assertEquals(1d, cell(matrix, 0, 0));
                assertEquals(2d, cell(matrix, 1, 1));
                assertEquals(4d, cell(matrix, 0, 2));
                assertEquals(6d, cell(matrix, 2, 0));
                assertNotSame(matrix.rowView(0), matrix.rowView(1));
            }
        }

        @Test
        public void testTrustedBoxedAndMappedResultsKeepTypesShapesAndIndependentRows() {
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : matrices(4, 3)) {
                final Matrix<?> boxed = boxed(matrix);
                final Matrix<?> mapped = mapped(matrix);
                assertShape(boxed, 4, 3);
                assertShape(mapped, 4, 3);
                assertEquals(boxed.get(0, 0).getClass(), boxed.elementType());
                assertEquals(boxed.elementType(), mapped.elementType());
                assertNotSame(boxed.rowView(0), boxed.rowView(1));
                assertNotSame(mapped.rowView(0), mapped.rowView(1));
                Array.set(boxed.rowView(0), 0, null);
                Array.set(mapped.rowView(0), 0, null);
                assertEquals(1d, cell(matrix, 0, 0));
                assertEquals(4d, ((Number) boxed.get(1, 0)).doubleValue());
                assertEquals(5d, ((Number) mapped.get(1, 0)).doubleValue());
            }
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : matrices(0, 7)) {
                final Matrix<?> boxed = boxed(matrix);
                final Matrix<?> mapped = mapped(matrix);
                assertShape(boxed, 0, 7);
                assertShape(mapped, 0, 7);
                assertEquals(boxed.elementType(), mapped.elementType());
                assertNotSame(Object.class, boxed.elementType());
            }
        }

        @Test
        public void testBoundedCopyFromKeepsOverlappingSourceValuesAndNoOpValidation() {
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : matrices(4, 3)) {
                final Object source = backingRows(matrix, 1, 0);
                copyFrom(matrix, 0, 1, source);
                assertValues(new double[] { 1, 4, 5 }, matrix.rowView(0));
                assertValues(new double[] { 4, 1, 2 }, matrix.rowView(1));
                copyFrom(matrix, matrix.rowCount(), 0, source);
                copyFrom(matrix, 0, matrix.columnCount(), source);
                assertValues(new double[] { 1, 4, 5 }, matrix.rowView(0));
                assertThrows(IllegalArgumentException.class, () -> copyFrom(matrix, matrix.rowCount(), 0, null));
            }
        }

        @Test
        public void testBoundedAntiDiagonalSnapshotProtectsAliasedRowsInsideTheWriteRegion() {
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : matrices(4, 3)) {
                setAntiDiagonal(matrix, matrix.rowView(0));
                assertValues(new double[] { 1, 2, 3 }, matrix.antiDiagonalCopy());
                setAntiDiagonal(matrix, matrix.rowView(3));
                assertValues(new double[] { 10, 11, 12 }, matrix.antiDiagonalCopy());
            }
        }
    }

    @Nested
    class PrimitiveStorage {

        @Test
        public void testTrustedFactoriesKeepCopiedAndConvertedRowsIndependent() {
            final boolean[] booleanRow = { true };
            final byte[] byteRow = { 1 };
            final char[] charRow = { 'a' };
            final short[] shortRow = { 1 };
            final BooleanMatrix booleans = BooleanMatrix.copyOf(booleanRow, booleanRow);
            final ByteMatrix bytes = ByteMatrix.copyOf(byteRow, byteRow);
            final CharMatrix chars = CharMatrix.copyOf(charRow, charRow);
            final ShortMatrix shorts = ShortMatrix.copyOf(shortRow, shortRow);

            assertNotSame(booleans.rowView(0), booleans.rowView(1));
            assertNotSame(bytes.rowView(0), bytes.rowView(1));
            assertNotSame(chars.rowView(0), chars.rowView(1));
            assertNotSame(shorts.rowView(0), shorts.rowView(1));
            booleans.set(0, 0, false);
            bytes.set(0, 0, (byte) 9);
            chars.set(0, 0, 'z');
            shorts.set(0, 0, (short) 9);
            assertEquals(true, booleanRow[0]);
            assertEquals((byte) 1, byteRow[0]);
            assertEquals('a', charRow[0]);
            assertEquals((short) 1, shortRow[0]);
            assertEquals(true, booleans.get(1, 0));
            assertEquals((byte) 1, bytes.get(1, 0));
            assertEquals('a', chars.get(1, 0));
            assertEquals((short) 1, shorts.get(1, 0));

            final BooleanMatrix emptyBooleans = BooleanMatrix.copyOf(new boolean[0], new boolean[0]);
            final ByteMatrix emptyBytes = ByteMatrix.copyOf(new byte[0], new byte[0]);
            final CharMatrix emptyChars = CharMatrix.copyOf(new char[0], new char[0]);
            final ShortMatrix emptyShorts = ShortMatrix.copyOf(new short[0], new short[0]);
            assertNotSame(emptyBooleans.rowView(0), emptyBooleans.rowView(1));
            assertNotSame(emptyBytes.rowView(0), emptyBytes.rowView(1));
            assertNotSame(emptyChars.rowView(0), emptyChars.rowView(1));
            assertNotSame(emptyShorts.rowView(0), emptyShorts.rowView(1));

            final List<Matrix<?>> converted = List.of(booleans.boxed(), booleans.mapToObj(value -> value, boolean.class), bytes.boxed(),
                    bytes.mapToObj(value -> value, byte.class), chars.boxed(), chars.mapToObj(value -> value, char.class), shorts.boxed(),
                    shorts.mapToObj(value -> value, short.class), emptyBooleans.boxed(), emptyBooleans.mapToObj(value -> value, boolean.class),
                    emptyBytes.boxed(), emptyBytes.mapToObj(value -> value, byte.class), emptyChars.boxed(), emptyChars.mapToObj(value -> value, char.class),
                    emptyShorts.boxed(), emptyShorts.mapToObj(value -> value, short.class));

            for (final Matrix<?> matrix : converted) {
                assertNotSame(matrix.rowView(0), matrix.rowView(1));

                if (matrix.columnCount() > 0) {
                    final Object untouched = matrix.get(1, 0);
                    matrix.rowView(0)[0] = null;
                    assertEquals(untouched, matrix.get(1, 0));
                }
            }

            assertEquals(false, booleans.get(0, 0));
            assertEquals((byte) 9, bytes.get(0, 0));
            assertEquals('z', chars.get(0, 0));
            assertEquals((short) 9, shorts.get(0, 0));

            final ShortMatrix diagonal = ShortMatrix.ofDiagonals(new short[] { 1, 2, 3 }, new short[] { 4, 5, 6 });
            assertArrayEquals(new short[] { 1, 0, 4 }, diagonal.rowCopy(0));
            assertArrayEquals(new short[] { 0, 2, 0 }, diagonal.rowCopy(1));
            assertArrayEquals(new short[] { 6, 0, 3 }, diagonal.rowCopy(2));
            assertNotSame(diagonal.rowView(0), diagonal.rowView(1));
        }

        @Test
        public void testBoundedCopiesAndAntiDiagonalsKeepOriginalAliasedValues() {
            final BooleanMatrix booleans = BooleanMatrix.wrap(new boolean[][] { { false, false, true }, { true, true, false }, { false, false, false } });
            final ByteMatrix bytes = ByteMatrix.wrap(new byte[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            final CharMatrix chars = CharMatrix.wrap(new char[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            final ShortMatrix shorts = ShortMatrix.wrap(new short[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });

            booleans.copyFrom(1, 1, new boolean[][] { booleans.rowView(0), booleans.rowView(1), booleans.rowView(0) });
            bytes.copyFrom(1, 1, new byte[][] { bytes.rowView(0), bytes.rowView(1), bytes.rowView(0) });
            chars.copyFrom(1, 1, new char[][] { chars.rowView(0), chars.rowView(1), chars.rowView(0) });
            shorts.copyFrom(1, 1, new short[][] { shorts.rowView(0), shorts.rowView(1), shorts.rowView(0) });
            assertArrayEquals(new boolean[] { false, true, true }, booleans.rowCopy(2));
            assertArrayEquals(new byte[] { 7, 4, 5 }, bytes.rowCopy(2));
            assertArrayEquals(new char[] { 7, 4, 5 }, chars.rowCopy(2));
            assertArrayEquals(new short[] { 7, 4, 5 }, shorts.rowCopy(2));

            booleans.setAntiDiagonal(booleans.rowView(0));
            bytes.setAntiDiagonal(bytes.rowView(0));
            chars.setAntiDiagonal(chars.rowView(0));
            shorts.setAntiDiagonal(shorts.rowView(0));
            assertArrayEquals(new boolean[] { false, false, true }, booleans.antiDiagonalCopy());
            assertArrayEquals(new byte[] { 1, 2, 3 }, bytes.antiDiagonalCopy());
            assertArrayEquals(new char[] { 1, 2, 3 }, chars.antiDiagonalCopy());
            assertArrayEquals(new short[] { 1, 2, 3 }, shorts.antiDiagonalCopy());

            final ByteMatrix before = bytes.copy();
            bytes.copyFrom(bytes.rowCount(), 0, new byte[][] { bytes.rowView(0) });
            bytes.copyFrom(0, bytes.columnCount(), new byte[][] { bytes.rowView(0) });
            bytes.copyFrom(0, 0, new byte[0][]);
            assertEquals(before, bytes);
            assertThrows(IllegalArgumentException.class, () -> bytes.copyFrom(bytes.rowCount(), 0, null));
            assertThrows(IndexOutOfBoundsException.class, () -> bytes.copyFrom(-1, 0, null));
        }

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
        void copyingFactoriesAcceptRepeatedEmptyRowsAndReportMalformedRow() {
            final char[] empty = {};
            final byte[] bytes = {};
            final short[] shorts = {};
            final List<AbstractMatrix<?, ?, ?, ?, ?>> copies = List.of(CharMatrix.copyOf(empty, empty), IntMatrix.from(empty, empty),
                    IntMatrix.from(bytes, bytes), IntMatrix.from(shorts, shorts), LongMatrix.from(empty, empty), FloatMatrix.from(empty, empty));
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : copies) {
                assertEquals(2, matrix.rowCount());
                assertEquals(0, matrix.columnCount());
                assertNotSame(empty, matrix.rowView(0));
                assertNotSame(matrix.rowView(0), matrix.rowView(1));
            }

            final char[][] malformed = { empty, empty, { 'x' } };
            final String message = "Matrix must be rectangular: expected 0 columns per row, but row 2 has 1 columns";
            assertEquals(message, assertThrows(IllegalArgumentException.class, () -> CharMatrix.copyOf(malformed)).getMessage());
            assertEquals(message, assertThrows(IllegalArgumentException.class, () -> FloatMatrix.from(malformed)).getMessage());
            malformed[2] = null;
            assertEquals("Row 2 cannot be null", assertThrows(IllegalArgumentException.class, () -> IntMatrix.from(malformed)).getMessage());
        }

        @Test
        @SuppressWarnings("deprecation")
        void singletonOutputRowsAreIndependentAndWidenLegacyStorage() {
            final Matrix<Number> source = new Matrix<>(new Number[][] { new Integer[] { 1, null, 3 } });
            for (final Matrix<Number> result : List.of(source.transpose(), source.rotate90(), source.rotate270())) {
                assertEquals(3, result.rowCount());
                assertEquals(1, result.columnCount());
                assertEquals(Number[].class, result.rowView(0).getClass());
                assertNotSame(result.rowView(0), result.rowView(1));
                result.set(0, 0, 0.5d);
                assertEquals(0.5d, result.get(0, 0));
            }
            assertEquals(Arrays.asList(1, null, 3), source.transpose().flatten());
            assertEquals(Arrays.asList(1, null, 3), source.rotate90().flatten());
            assertEquals(Arrays.asList(3, null, 1), source.rotate270().flatten());
        }

        @Test
        void transposedDatasetOwnsWideColumnsAndSharesCellObjects() {
            for (final int width : new int[] { 8192, 8193 }) {
                final Object[] row = new Object[width];
                final Object marker = new Object();
                row[width - 1] = marker;
                final Dataset dataset = Matrix.wrap(Object.class, row).toTransposedDataset(List.of("values"));

                row[width - 1] = null;
                assertEquals(width, dataset.size());
                assertSame(marker, dataset.getColumn("values").get(width - 1));
                dataset.set(0, 0, marker);
                assertNull(row[0]);
            }
        }

        @Test
        void primitiveSetColumnAndSetAntiDiagonalO1AliasingMatchesDeepCopyAcrossAllEightTypes() {
            final Random rng = new Random(42);

            for (final int[] shape : new int[][] { { 1, 1 }, { 2, 2 }, { 3, 3 }, { 4, 4 }, { 5, 5 }, { 7, 4 }, { 4, 7 } }) {
                final int r = shape[0];
                final int c = shape[1];

                // BooleanMatrix
                for (int srcRow = 0; srcRow < r; srcRow++) {
                    final BooleanMatrix m = BooleanMatrix.random(r, c, rng);
                    if (r == c) {
                        for (int col = 0; col < c; col++) {
                            final BooleanMatrix ref = m.copy();
                            final BooleanMatrix act = m.copy();
                            ref.setColumn(col, ref.rowCopy(srcRow));
                            act.setColumn(col, act.rowView(srcRow));
                            assertEquals(ref, act);
                        }
                    }
                    if (c == Math.min(r, c)) {
                        final BooleanMatrix ref = m.copy();
                        final BooleanMatrix act = m.copy();
                        ref.setAntiDiagonal(ref.rowCopy(srcRow));
                        act.setAntiDiagonal(act.rowView(srcRow));
                        assertEquals(ref, act);
                    }
                }

                // ByteMatrix
                for (int srcRow = 0; srcRow < r; srcRow++) {
                    final ByteMatrix m = ByteMatrix.random(r, c, rng);
                    if (r == c) {
                        for (int col = 0; col < c; col++) {
                            final ByteMatrix ref = m.copy();
                            final ByteMatrix act = m.copy();
                            ref.setColumn(col, ref.rowCopy(srcRow));
                            act.setColumn(col, act.rowView(srcRow));
                            assertEquals(ref, act);
                        }
                    }
                    if (c == Math.min(r, c)) {
                        final ByteMatrix ref = m.copy();
                        final ByteMatrix act = m.copy();
                        ref.setAntiDiagonal(ref.rowCopy(srcRow));
                        act.setAntiDiagonal(act.rowView(srcRow));
                        assertEquals(ref, act);
                    }
                }

                // CharMatrix
                for (int srcRow = 0; srcRow < r; srcRow++) {
                    final CharMatrix m = CharMatrix.random(r, c, rng);
                    if (r == c) {
                        for (int col = 0; col < c; col++) {
                            final CharMatrix ref = m.copy();
                            final CharMatrix act = m.copy();
                            ref.setColumn(col, ref.rowCopy(srcRow));
                            act.setColumn(col, act.rowView(srcRow));
                            assertEquals(ref, act);
                        }
                    }
                    if (c == Math.min(r, c)) {
                        final CharMatrix ref = m.copy();
                        final CharMatrix act = m.copy();
                        ref.setAntiDiagonal(ref.rowCopy(srcRow));
                        act.setAntiDiagonal(act.rowView(srcRow));
                        assertEquals(ref, act);
                    }
                }

                // ShortMatrix
                for (int srcRow = 0; srcRow < r; srcRow++) {
                    final ShortMatrix m = ShortMatrix.random(r, c, rng);
                    if (r == c) {
                        for (int col = 0; col < c; col++) {
                            final ShortMatrix ref = m.copy();
                            final ShortMatrix act = m.copy();
                            ref.setColumn(col, ref.rowCopy(srcRow));
                            act.setColumn(col, act.rowView(srcRow));
                            assertEquals(ref, act);
                        }
                    }
                    if (c == Math.min(r, c)) {
                        final ShortMatrix ref = m.copy();
                        final ShortMatrix act = m.copy();
                        ref.setAntiDiagonal(ref.rowCopy(srcRow));
                        act.setAntiDiagonal(act.rowView(srcRow));
                        assertEquals(ref, act);
                    }
                }

                // IntMatrix
                for (int srcRow = 0; srcRow < r; srcRow++) {
                    final IntMatrix m = IntMatrix.random(r, c, rng);
                    if (r == c) {
                        for (int col = 0; col < c; col++) {
                            final IntMatrix ref = m.copy();
                            final IntMatrix act = m.copy();
                            ref.setColumn(col, ref.rowCopy(srcRow));
                            act.setColumn(col, act.rowView(srcRow));
                            assertEquals(ref, act);
                        }
                    }
                    if (c == Math.min(r, c)) {
                        final IntMatrix ref = m.copy();
                        final IntMatrix act = m.copy();
                        ref.setAntiDiagonal(ref.rowCopy(srcRow));
                        act.setAntiDiagonal(act.rowView(srcRow));
                        assertEquals(ref, act);
                    }
                }

                // LongMatrix
                for (int srcRow = 0; srcRow < r; srcRow++) {
                    final LongMatrix m = LongMatrix.random(r, c, rng);
                    if (r == c) {
                        for (int col = 0; col < c; col++) {
                            final LongMatrix ref = m.copy();
                            final LongMatrix act = m.copy();
                            ref.setColumn(col, ref.rowCopy(srcRow));
                            act.setColumn(col, act.rowView(srcRow));
                            assertEquals(ref, act);
                        }
                    }
                    if (c == Math.min(r, c)) {
                        final LongMatrix ref = m.copy();
                        final LongMatrix act = m.copy();
                        ref.setAntiDiagonal(ref.rowCopy(srcRow));
                        act.setAntiDiagonal(act.rowView(srcRow));
                        assertEquals(ref, act);
                    }
                }

                // FloatMatrix
                for (int srcRow = 0; srcRow < r; srcRow++) {
                    final FloatMatrix m = FloatMatrix.random(r, c, rng);
                    if (r == c) {
                        for (int col = 0; col < c; col++) {
                            final FloatMatrix ref = m.copy();
                            final FloatMatrix act = m.copy();
                            ref.setColumn(col, ref.rowCopy(srcRow));
                            act.setColumn(col, act.rowView(srcRow));
                            assertEquals(ref, act);
                        }
                    }
                    if (c == Math.min(r, c)) {
                        final FloatMatrix ref = m.copy();
                        final FloatMatrix act = m.copy();
                        ref.setAntiDiagonal(ref.rowCopy(srcRow));
                        act.setAntiDiagonal(act.rowView(srcRow));
                        assertEquals(ref, act);
                    }
                }

                // DoubleMatrix
                for (int srcRow = 0; srcRow < r; srcRow++) {
                    final DoubleMatrix m = DoubleMatrix.random(r, c, rng);
                    if (r == c) {
                        for (int col = 0; col < c; col++) {
                            final DoubleMatrix ref = m.copy();
                            final DoubleMatrix act = m.copy();
                            ref.setColumn(col, ref.rowCopy(srcRow));
                            act.setColumn(col, act.rowView(srcRow));
                            assertEquals(ref, act);
                        }
                    }
                    if (c == Math.min(r, c)) {
                        final DoubleMatrix ref = m.copy();
                        final DoubleMatrix act = m.copy();
                        ref.setAntiDiagonal(ref.rowCopy(srcRow));
                        act.setAntiDiagonal(act.rowView(srcRow));
                        assertEquals(ref, act);
                    }
                }
            }
        }
    }

    @Nested
    class PrimitiveResultStorageAndArithmetic {

        private static <M extends AbstractMatrix<?, ?, ?, ?, ?>> void checkZeroProduct(final M expected, final Supplier<M> product) {
            final Runnable check = () -> {
                final M actual = product.get();
                assertNotSame(actual.rowView(0), actual.rowView(1));
                assertEquals(expected, actual);
            };
            check.run();
            final long[] allocated = allocatedBy(check);
            if (allocated != null) {
                // Allow three result rows and overhead, but no additional long[width] for the sums.
                final long limit = (3L * expected.elementBytes() + 4) * expected.columnCount();
                assertTrue(allocated[0] - allocated[1] < limit, () -> expected.getClass().getSimpleName() + " allocated " + (allocated[0] - allocated[1]));
            }
        }

        @Test
        void emptyConversionsPreserveLogicalWidthAndGiveEachRowIndependentStorage() {
            final int max = Integer.MAX_VALUE;
            final DoubleMatrix doubles = DoubleMatrix.empty().resize(0, max);
            final FloatMatrix floats = FloatMatrix.empty().resize(0, max);
            final BooleanMatrix flags = BooleanMatrix.empty().resize(0, max);
            for (final AbstractMatrix<?, ?, ?, ?, ?> result : List.of(doubles.toFloatMatrix(), doubles.toIntMatrix(), doubles.toLongMatrix(),
                    floats.toIntMatrix(), floats.toLongMatrix(), flags.toIntMatrix(), flags.not())) {
                assertEquals(0, result.rowCount());
                assertEquals(max, result.columnCount());
            }

            final DoubleMatrix emptyRows = DoubleMatrix.empty().resize(2, 0);
            final FloatMatrix floatRows = emptyRows.toFloatMatrix();
            final BooleanMatrix flagRows = BooleanMatrix.empty().resize(2, 0);
            for (final AbstractMatrix<?, ?, ?, ?, ?> result : List.of(floatRows, emptyRows.toIntMatrix(), emptyRows.toLongMatrix(), floatRows.toIntMatrix(),
                    floatRows.toLongMatrix(), flagRows.toIntMatrix(), flagRows.not())) {
                assertEquals(2, result.rowCount());
                assertEquals(0, result.columnCount());
                assertNotSame(result.rowView(0), result.rowView(1));
            }
        }

        @Test
        void diagonalsHonorAbsentInputsAndKeepMainValueAtCenter() {
            final double[] main = { 1, -0.0d, 3 };
            final DoubleMatrix doubles = DoubleMatrix.ofDiagonals(main, new double[] { 4, Double.NaN, 6 });
            main[0] = 0;
            assertArrayEquals(new double[] { 1, 0, 4 }, doubles.rowView(0));
            assertArrayEquals(new double[] { 0, -0.0d, 0 }, doubles.rowView(1));
            assertArrayEquals(new double[] { 6, 0, 3 }, doubles.rowView(2));

            final FloatMatrix floats = FloatMatrix.ofDiagonals(new float[0], new float[] { -0.0f, 2 });
            assertArrayEquals(new float[] { 0, -0.0f }, floats.rowView(0));
            assertArrayEquals(new float[] { 2, 0 }, floats.rowView(1));
            assertEquals(Character.MAX_VALUE, CharMatrix.ofDiagonals(new char[] { Character.MAX_VALUE }, null).get(0, 0));
            assertFalse(BooleanMatrix.ofDiagonals(new boolean[] { false }, new boolean[] { true }).get(0, 0));
            assertThrows(IllegalArgumentException.class, () -> FloatMatrix.ofDiagonals(new float[2], new float[1]));
        }

        @ParameterizedTest
        @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
        void narrowingPreservesJavaCastsAlongBothAxes(final ParallelMode mode) {
            Matrices.setParallelMode(mode);
            final DoubleMatrix row = DoubleMatrix.wrap(new double[] { -0.0d, 1.99, -2.99, Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY,
                    Double.MIN_VALUE, -Double.MIN_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, 16_777_217, 0x1.0p31, 0x1.0p63 });
            final DoubleMatrix wide = row.repeatMatrix(1, 321);
            for (final DoubleMatrix source : List.of(wide, wide.transpose())) {
                final IntMatrix ints = source.toIntMatrix();
                final LongMatrix longs = source.toLongMatrix();
                final FloatMatrix floats = source.toFloatMatrix();
                final IntMatrix floatInts = floats.toIntMatrix();
                final LongMatrix floatLongs = floats.toLongMatrix();
                for (int i = 0; i < source.rowCount(); i++) {
                    for (int j = 0; j < source.columnCount(); j++) {
                        final double value = source.get(i, j);
                        assertEquals((int) value, ints.get(i, j));
                        assertEquals((long) value, longs.get(i, j));
                        assertEquals((float) value, floats.get(i, j));
                        assertEquals((int) (float) value, floatInts.get(i, j));
                        assertEquals((long) (float) value, floatLongs.get(i, j));
                    }
                }
            }
        }

        @ParameterizedTest
        @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
        void booleanResultsHaveIndependentRowsAcrossColumnBands(final ParallelMode mode) {
            Matrices.setParallelMode(mode);
            final BooleanMatrix flags = BooleanMatrix.wrap(new boolean[] { false, false, true, true }, new boolean[] { true, false, true, false })
                    .repeatMatrix(1, 1025);
            for (final BooleanMatrix a : List.of(flags, flags.transpose(), flags.reshape((int) flags.elementCount(), 1))) {
                final BooleanMatrix b = a.rotate180();
                final BooleanMatrix and = a.and(b);
                final BooleanMatrix or = a.or(b);
                final BooleanMatrix xor = a.xor(b);
                final BooleanMatrix not = a.not();
                final IntMatrix ints = a.toIntMatrix();
                for (final BooleanMatrix result : List.of(and, or, xor, not)) {
                    assertNotSame(a.rowView(0), result.rowView(0));
                    assertNotSame(result.rowView(0), result.rowView(1));
                }
                for (int i = 0; i < a.rowCount(); i++) {
                    for (int j = 0; j < a.columnCount(); j++) {
                        final boolean x = a.get(i, j);
                        final boolean y = b.get(i, j);
                        assertEquals(x && y, and.get(i, j));
                        assertEquals(x || y, or.get(i, j));
                        assertEquals(x ^ y, xor.get(i, j));
                        assertEquals(!x, not.get(i, j));
                        assertEquals(x ? 1 : 0, ints.get(i, j));
                    }
                }
            }
        }

        @ParameterizedTest
        @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
        void exactCharProductsResetScratchAfterZeroRowsAndAtPartialChunks(final ParallelMode mode) {
            Matrices.setParallelMode(mode);
            final CharMatrix left = CharMatrix.wrap(new char[][] { { 3, 0, 1 }, { 0, 0, 0 }, { 0, 0, 2 }, { 0, 5, 1 } });
            for (final int width : new int[] { 17, Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH + 3 }) {
                final char[][] right = new char[3][width];
                for (int j = 0; j < width; j++) {
                    right[0][j] = (char) (j % 19);
                    right[1][j] = (char) (j % 37);
                    right[2][j] = (char) (j % 59);
                }

                final CharMatrix product = left.matrixMultiplyExact(CharMatrix.wrap(right));
                for (int j = 0; j < width; j++) {
                    assertEquals(3 * right[0][j] + right[2][j], product.get(0, j));
                    assertEquals(0, product.get(1, j));
                    assertEquals(2 * right[2][j], product.get(2, j));
                    assertEquals(5 * right[1][j] + right[2][j], product.get(3, j));
                }
            }

            final char max = Character.MAX_VALUE;
            final CharMatrix factor = CharMatrix.wrap(new char[] { 0, max, max });
            final CharMatrix other = CharMatrix.wrap(new char[][] { { 0, 0 }, { 0, max }, { 0, 1 } });
            assertEquals("char overflow: 4294901760", assertThrows(ArithmeticException.class, () -> factor.matrixMultiplyExact(other)).getMessage());
        }

        @Test
        void exactArithmeticCanBeCancelledBetweenFirstCellAndRowAllocation() {
            for (final boolean subtract : new boolean[] { true, false }) {
                final AtomicBoolean failed = new AtomicBoolean();
                final byte[][] bytes = new byte[1][];
                final char[][] chars = new char[1][];
                final short[][] shorts = new short[1][];
                final int[][] ints = new int[1][];

                // Simulate another worker failing immediately after the cancellation check returned false.
                final BooleanSupplier cancel = () -> failed.getAndSet(true);
                ByteMatrix.addOrSubtractExactBlock(new byte[][] { { 3, 4 } }, new byte[][] { { 1, 2 } }, subtract, bytes, 2, 0, 1, 0, 2, failed, cancel);
                assertTrue(failed.getAndSet(false));
                assertNull(bytes[0]);
                CharMatrix.addOrSubtractExactBlock(new char[][] { { 3, 4 } }, new char[][] { { 1, 2 } }, subtract, chars, 2, 0, 1, 0, 2, failed, cancel);
                assertTrue(failed.getAndSet(false));
                assertNull(chars[0]);
                ShortMatrix.addOrSubtractExactBlock(new short[][] { { 3, 4 } }, new short[][] { { 1, 2 } }, subtract, shorts, 2, 0, 1, 0, 2, failed, cancel);
                assertTrue(failed.getAndSet(false));
                assertNull(shorts[0]);
                IntMatrix.addOrSubtractExactBlock(new int[][] { { 3, 4 } }, new int[][] { { 1, 2 } }, subtract, ints, 2, 0, 1, 0, 2, failed, cancel);
                assertTrue(failed.get());
                assertNull(ints[0]);
            }
        }

        @Test
        void widenedFloatProductPreservesRowsWhenOnlyResultWidthIsZero() {
            final FloatMatrix left = FloatMatrix.wrap(new float[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            final DoubleMatrix result = left.matrixMultiplyWidened(FloatMatrix.wrap(new float[2][0]));
            assertEquals(3, result.rowCount());
            assertEquals(0, result.columnCount());
            assertNotSame(result.rowView(0), result.rowView(1));
        }

        @Test
        void floatProductsKeepAccumulationOrderOnBothSidesOfUnrollLimits() {
            final float[][] left = { { 16_777_216, 1, -16_777_216 }, { 1, 2, 3 }, { 0, -0.0f, 1 }, { 1, Float.MAX_VALUE, -1 }, { -1, 0, 2 } };
            final FloatMatrix a = FloatMatrix.wrap(left);
            // Four rows can run together up to 8,192 float columns or 4,096 double columns. The fifth is a tail row.
            for (final int width : new int[] { 4096, 4097, 8192, 8193 }) {
                final float[][] right = new float[3][width];
                for (int j = 0; j < width; j++) {
                    right[0][j] = j % 5 == 0 ? 1 : j - 100;
                    right[1][j] = j % 5 == 0 ? 1 : -2.5f;
                    right[2][j] = j % 5 == 0 ? 1 : j * 0.25f;
                }
                right[0][width - 1] = Float.POSITIVE_INFINITY;
                right[1][width - 2] = Float.NaN;

                final FloatMatrix b = FloatMatrix.wrap(right);
                final FloatMatrix product = a.matrixMultiply(b);
                final DoubleMatrix widened = a.matrixMultiplyWidened(b);
                for (int i = 0; i < left.length; i++) {
                    for (int j = 0; j < width; j++) {
                        float sum = 0;
                        double wideSum = 0;
                        for (int k = 0; k < right.length; k++) {
                            sum += left[i][k] * right[k][j];
                            wideSum += (double) left[i][k] * right[k][j];
                        }
                        assertEquals(sum, product.get(i, j));
                        assertEquals(wideSum, widened.get(i, j));
                    }
                }
            }
        }

        @Test
        void zeroLeftRowsSkipExactAccumulator() {
            final int width = Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH;
            final ByteMatrix bytes = ByteMatrix.newBlankResult(3, 2);
            final ByteMatrix byteRight = ByteMatrix.newBlankResult(2, width);
            final ShortMatrix shorts = ShortMatrix.newBlankResult(3, 2);
            final ShortMatrix shortRight = ShortMatrix.newBlankResult(2, width);
            final CharMatrix chars = CharMatrix.newBlankResult(3, 2);
            final CharMatrix charRight = CharMatrix.newBlankResult(2, width);

            checkZeroProduct(ByteMatrix.newBlankResult(3, width), () -> bytes.matrixMultiplyExact(byteRight));
            checkZeroProduct(ShortMatrix.newBlankResult(3, width), () -> shorts.matrixMultiplyExact(shortRight));
            checkZeroProduct(CharMatrix.newBlankResult(3, width), () -> chars.matrixMultiplyExact(charRight));

            // Leading zero rows must not prevent a later row from initializing and reusing the accumulator.
            bytes.set(1, 1, (byte) -2);
            bytes.set(2, 0, (byte) 3);
            byteRight.set(1, width - 1, (byte) 4);
            byteRight.set(0, 0, (byte) 5);
            assertEquals(bytes.matrixMultiply(byteRight), bytes.matrixMultiplyExact(byteRight));
            shorts.set(1, 1, (short) -2);
            shorts.set(2, 0, (short) 3);
            shortRight.set(1, width - 1, (short) 4);
            shortRight.set(0, 0, (short) 5);
            assertEquals(shorts.matrixMultiply(shortRight), shorts.matrixMultiplyExact(shortRight));
        }
    }

    @Nested
    class SharedStorageAndRetention {

        private static AbstractMatrix<?, ?, ?, ?, ?> matrix(final int type, final int rows, final int columns) {
            return switch (type) {
                case 0 -> BooleanMatrix.empty().resize(rows, columns);
                case 1 -> ByteMatrix.empty().resize(rows, columns);
                case 2 -> CharMatrix.empty().resize(rows, columns);
                case 3 -> ShortMatrix.empty().resize(rows, columns);
                case 4 -> IntMatrix.empty().resize(rows, columns);
                case 5 -> LongMatrix.empty().resize(rows, columns);
                case 6 -> FloatMatrix.empty().resize(rows, columns);
                case 7 -> DoubleMatrix.empty().resize(rows, columns);
                default -> Matrix.empty(String.class).resize(rows, columns);
            };
        }

        private static Object value(final int type, final int value) {
            return switch (type) {
                case 0 -> (value & 1) == 0;
                case 1 -> (byte) value;
                case 2 -> (char) (256 + value);
                case 3 -> (short) value;
                case 4 -> value;
                case 5 -> (long) value;
                case 6 -> value / 2.0f;
                case 7 -> value / 2.0;
                default -> "value-" + value;
            };
        }

        private static Object[] cloneRows(final Object[] rows) {
            final Object[] result = rows.clone();
            for (int i = 0; i < rows.length; i++) {
                if (rows[i] != null) {
                    final int length = Array.getLength(rows[i]);
                    result[i] = Array.newInstance(rows[i].getClass().getComponentType(), length);
                    System.arraycopy(rows[i], 0, result[i], 0, length);
                }
            }
            return result;
        }

        private static boolean retains(final Object root, final Object target) throws IllegalAccessException {
            final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            final ArrayDeque<Object> pending = new ArrayDeque<>();
            pending.add(root);
            while (!pending.isEmpty()) {
                final Object value = pending.removeFirst();
                if (value == target) {
                    return true;
                }
                if (!seen.add(value) || !value.getClass().getName().startsWith("com.landawn.")) {
                    continue;
                }
                for (Class<?> type = value.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
                    for (final Field field : type.getDeclaredFields()) {
                        if (!Modifier.isStatic(field.getModifiers()) && !field.getType().isPrimitive() && field.trySetAccessible()) {
                            final Object child = field.get(value);
                            if (child != null) {
                                pending.add(child);
                            }
                        }
                    }
                }
            }
            return false;
        }

        @Test
        public void testOverlappingCopiesMatchAnIndependentSourceSnapshotForEveryMatrixType() throws Exception {
            final Random random = new Random(0x5A17L);

            for (int type = 0; type < 9; type++) {
                for (int trial = 0; trial < 100; trial++) {
                    final int rowCount = random.nextInt(6);
                    final int columnCount = random.nextInt(6);
                    final AbstractMatrix<?, ?, ?, ?, ?> matrix = matrix(type, rowCount, columnCount);
                    final Object[] rows = matrix.unsafeBackingArray();
                    final Class<?> elementType = rows.getClass().getComponentType().getComponentType();

                    for (int i = 0; i < rowCount; i++) {
                        for (int j = 0; j < columnCount; j++) {
                            Array.set(rows[i], j, value(type, i * 10 + j));
                        }
                    }

                    final Object[] source = Arrays.copyOf(rows, random.nextInt(9));
                    for (int i = 0; i < source.length; i++) {
                        final int choice = random.nextInt(4);
                        if (choice == 0) {
                            source[i] = null;
                        } else if (choice <= 2 && rowCount > 0) {
                            source[i] = rows[random.nextInt(rowCount)];
                        } else {
                            source[i] = Array.newInstance(elementType, random.nextInt(8));
                            for (int j = 0; j < Array.getLength(source[i]); j++) {
                                Array.set(source[i], j, value(type, 50 + j));
                            }
                        }
                    }

                    final Object[] expected = cloneRows(rows);
                    final Object[] sourceSnapshot = cloneRows(source);
                    final int destinationRow = random.nextInt(rowCount + 1);
                    final int destinationColumn = random.nextInt(columnCount + 1);
                    for (int i = 0; i < Math.min(source.length, rowCount - destinationRow); i++) {
                        if (sourceSnapshot[i] != null) {
                            System.arraycopy(sourceSnapshot[i], 0, expected[destinationRow + i], destinationColumn,
                                    Math.min(Array.getLength(sourceSnapshot[i]), columnCount - destinationColumn));
                        }
                    }

                    final Class<?> sourceType = matrix instanceof Matrix<?> ? Object[][].class : source.getClass();
                    matrix.getClass().getMethod("copyFrom", int.class, int.class, sourceType).invoke(matrix, destinationRow, destinationColumn, source);
                    assertTrue(Arrays.deepEquals(expected, matrix.unsafeBackingArray()), "type=" + type + ", trial=" + trial);
                }
            }
        }

        @Test
        public void testBoundedSnapshotsIgnoreUnusedRowsAndShareOnlyNeededPrefixes() {
            final IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3, 4 }, { 5, 6, 7, 8 }, { 9, 10, 11, 12 }, { 13, 14, 15, 16 } });
            final int[] shared = matrix.rowView(2);
            final int[][] source = { shared, shared, matrix.rowView(0), matrix.rowView(3) };
            // Neither write can touch the first column, the only column being read.
            assertSame(source, matrix.snapshotRowsIfBackingRows(source, 2, 3));
            matrix.copyFrom(2, 3, source);
            assertEquals(9, matrix.get(2, 3));
            assertEquals(9, matrix.get(3, 3));
            assertEquals(1, matrix.get(0, 0));

            final int[][] repeated = { shared, shared, shared, matrix.rowView(0) };
            final int[][] snapshot = matrix.snapshotRowsIfBackingRows(repeated, 1, 1);
            assertEquals(3, snapshot.length);
            assertSame(shared, snapshot[0]);
            assertSame(shared, snapshot[1]);
            assertNotSame(shared, snapshot[2]);
            assertArrayEquals(new int[] { 9, 10, 11 }, snapshot[2]);
            matrix.copyFrom(1, 1, repeated);
            assertArrayEquals(new int[] { 13, 9, 10, 11 }, matrix.rowCopy(3));

            assertSame(source, matrix.snapshotRowsIfBackingRows(source, matrix.rowCount(), 0));
            assertSame(source, matrix.snapshotRowsIfBackingRows(source, 0, matrix.columnCount()));
            final int[][] oneRow = { matrix.rowView(0) };
            assertSame(oneRow, matrix.snapshotRowsIfBackingRows(oneRow, 0, 1));
            matrix.copyFrom(0, 1, oneRow);
            assertArrayEquals(new int[] { 1, 1, 2, 3 }, matrix.rowCopy(0));
        }

        @Test
        public void testMultiRowSnapshotsReturnTheSourceWhenNoWrittenRowIsRead() {
            final IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 }, { 10, 11, 12 } });

            // Rows narrower or wider than the matrix, and null rows, can never be backing rows.
            final int[][] misfits = { { 0, 0 }, null, { 0, 0, 0, 0 } };
            assertSame(misfits, matrix.snapshotRowsIfBackingRows(misfits, 0, 0));

            // Full-width rows that belong to another array.
            final int[][] foreign = { { 0, 0, 0 }, null, { 0, 0, 0 } };
            assertSame(foreign, matrix.snapshotRowsIfBackingRows(foreign, 1, 0));

            // Backing rows that this copy reads but never writes.
            final int[][] untouched = { matrix.rowView(0), matrix.rowView(1) };
            assertSame(untouched, matrix.snapshotRowsIfBackingRows(untouched, 2, 0));
            matrix.copyFrom(2, 0, untouched);
            assertArrayEquals(new int[] { 1, 2, 3 }, matrix.rowCopy(2));
            assertArrayEquals(new int[] { 4, 5, 6 }, matrix.rowCopy(3));

            // Row 0 is the destination of a null source row, so reading it elsewhere in the block is safe.
            final int[][] skipped = { null, matrix.rowView(0), new int[0] };
            assertSame(skipped, matrix.snapshotRowsIfBackingRows(skipped, 0, 0));
            matrix.copyFrom(0, 0, skipped);
            assertArrayEquals(new int[] { 1, 2, 3 }, matrix.rowCopy(0));
            assertArrayEquals(new int[] { 1, 2, 3 }, matrix.rowCopy(1));
            assertArrayEquals(new int[] { 1, 2, 3 }, matrix.rowCopy(2));
        }

        @Test
        public void testAntiDiagonalAcceptsRowsInsideAndOutsideTheAffectedRange() {
            final IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 }, { 7, 8 } });
            matrix.setAntiDiagonal(matrix.rowView(3));
            assertArrayEquals(new int[] { 7, 8 }, matrix.antiDiagonalCopy());
            assertArrayEquals(new int[] { 7, 8 }, matrix.rowView(3));

            matrix.setColumn(1, new int[] { 2, 4, 6, 8 });
            matrix.setAntiDiagonal(matrix.rowView(0));
            assertArrayEquals(new int[] { 1, 1 }, matrix.rowCopy(0));
            assertArrayEquals(new int[] { 2, 4 }, matrix.rowCopy(1));
        }

        @Test
        void antiDiagonalCanReadAnyBackingRowEvenWhenSavedCellIsNull() {
            final Integer[][] data = { { 1, 2, 3, null }, { 4, 5, 6, 7 }, { 8, 9, 10, 11 }, { 12, 13, 14, 15 }, { 16, 17, 18, 19 } };

            for (int r = 0; r < data.length; r++) {
                final Matrix<Integer> matrix = Matrix.copyOf(Integer.class, data);
                matrix.setAntiDiagonal(matrix.rowView(r));
                assertArrayEquals(data[r], matrix.antiDiagonalCopy());
            }
        }

        @Test
        @SuppressWarnings("deprecation")
        void antiDiagonalKeepsTopToBottomWriteOrderForNarrowBackingRows() {
            final Number[][] data = { { 1, 2.5, 3, 4 }, new Integer[] { 5, 6, 7, 8 }, { 9, 10, 11, 12 }, { 13, 14, 15, 16 } };
            final Matrix<Number> matrix = new Matrix<>(data);

            assertThrows(ArrayStoreException.class, () -> matrix.setAntiDiagonal(matrix.rowView(0)));
            assertArrayEquals(new Number[] { 1, 7, 10, 13 }, matrix.antiDiagonalCopy());
        }

        @Test
        public void testCoordinateStreamsKeepOrderWithoutRetainingMatrixStorage() throws Exception {
            final IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            try (Stream<Point> rowMajor = matrix.rowMajorPoints();
                 Stream<Point> columnMajor = matrix.columnMajorPoints();
                 Stream<Point> antiDiagonal = matrix.antiDiagonalPoints();
                 Stream<Stream<Point>> rows = matrix.rowPoints();
                 Stream<Stream<Point>> columns = matrix.columnPoints()) {
                for (final Object stream : List.of(rowMajor, columnMajor, antiDiagonal, rows, columns)) {
                    assertFalse(retains(stream, matrix), "Coordinate-only stream must not retain backing storage");
                }
                assertEquals(List.of(Point.of(0, 0), Point.of(0, 1), Point.of(0, 2), Point.of(1, 0), Point.of(1, 1), Point.of(1, 2)), rowMajor.toList());
                assertEquals(List.of(Point.of(0, 0), Point.of(1, 0), Point.of(0, 1), Point.of(1, 1), Point.of(0, 2), Point.of(1, 2)), columnMajor.toList());
                assertEquals(List.of(Point.of(0, 2), Point.of(1, 1)), antiDiagonal.toList());
                assertEquals(List.of(List.of(Point.of(0, 0), Point.of(0, 1), Point.of(0, 2)), List.of(Point.of(1, 0), Point.of(1, 1), Point.of(1, 2))),
                        rows.map(Stream::toList).toList());
                assertEquals(List.of(List.of(Point.of(0, 0), Point.of(1, 0)), List.of(Point.of(0, 1), Point.of(1, 1)), List.of(Point.of(0, 2), Point.of(1, 2))),
                        columns.map(Stream::toList).toList());
            }
        }

        @Test
        public void testEmptyRangeStreamsRetainNoSourceAndStillValidateBounds() throws Exception {
            for (int type = 0; type < 9; type++) {
                final AbstractMatrix<?, ?, ?, ?, ?> matrix = matrix(type, 3, 4);
                for (final String method : List.of("rowMajorStream", "columnMajorStream", "rowStreams", "columnStreams")) {
                    final Object stream = matrix.getClass().getMethod(method, int.class, int.class).invoke(matrix, 1, 1);
                    try {
                        assertFalse(retains(stream, matrix), "type=" + type + ", method=" + method);
                    } finally {
                        ((AutoCloseable) stream).close();
                    }
                }
            }
            assertThrows(IndexOutOfBoundsException.class, () -> IntMatrix.empty().rowMajorStream(1, 1));
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.empty().copyFrom(0, 0, null));
            assertThrows(IndexOutOfBoundsException.class, () -> IntMatrix.empty().copyFrom(-1, 0, null));
            assertEquals(3, IntMatrix.empty().resize(3, 0).rowStreams().count());
            assertEquals(4, IntMatrix.empty().resize(0, 4).columnStreams().count());
        }

        @Test
        public void testEmptyDiagonalStreamsRetainNoSource() throws Exception {
            for (int type = 0; type < 9; type++) {
                for (final int[] shape : new int[][] { { 3, 0 }, { 0, 3 } }) {
                    final AbstractMatrix<?, ?, ?, ?, ?> matrix = matrix(type, shape[0], shape[1]);
                    final String label = "type=" + type + ", shape=" + shape[0] + "x" + shape[1];
                    try (AutoCloseable mainDiagonal = (AutoCloseable) matrix.mainDiagonalStream();
                         AutoCloseable antiDiagonal = (AutoCloseable) matrix.antiDiagonalStream()) {
                        assertFalse(retains(mainDiagonal, matrix), label + ", main diagonal");
                        assertFalse(retains(antiDiagonal, matrix), label + ", anti-diagonal");
                    }
                }
            }
        }
    }

    @Nested
    class RepeatedSourceRows {

        @ParameterizedTest
        @ValueSource(ints = { 1, 2, 3, 4 })
        void shiftedRowRemainsReadableAtEveryPosition(final int position) {
            final int[][] rows = new int[5][7];
            final int[] repeated = rows[position];
            Arrays.setAll(repeated, i -> i + 1);
            final IntMatrix matrix = IntMatrix.wrap(rows);
            matrix.copyFrom(1, 2, new int[][] { repeated, repeated, repeated, repeated, null });

            assertArrayEquals(new int[7], rows[0]);
            for (int i = 1; i < rows.length; i++) {
                assertArrayEquals(i == position ? new int[] { 1, 2, 1, 2, 3, 4, 5 } : new int[] { 0, 0, 1, 2, 3, 4, 5 }, rows[i]);
            }
        }

        @Test
        @SuppressWarnings("deprecation") // The inferred-type constructor permits the narrower Integer[].
        void shiftedSourceStillRejectsInvalidStoresInRowOrder() {
            final Number[] repeated = { 1, 2.5, 3, 4 };
            final Number[][] rows = { new Number[4], repeated, new Integer[4], new Number[4] };
            final Matrix<Number> matrix = new Matrix<>(rows);
            final Number[][] source = { repeated, repeated, repeated, repeated };

            assertThrows(ArrayStoreException.class, () -> matrix.copyFrom(0, 1, source));
            assertArrayEquals(new Number[] { null, 1, 2.5, 3 }, rows[0]);
            assertArrayEquals(new Number[] { 1, 1, 2.5, 3 }, repeated);
            assertArrayEquals(new Integer[] { null, 1, null, null }, rows[2]);
            assertArrayEquals(new Number[4], rows[3]);
        }

        @ParameterizedTest
        @ValueSource(ints = { 0, 1, 3, 4, 5, 6, 8 })
        void repeatedForeignRowCopiesOnlyTheColumnsItHasThatFit(final int length) {
            // Four columns fit at column 2. Only a row as wide as the matrix may use the repeated-row
            // copy, which always reads all four. A shorter row must copy just the cells it has.
            final int[] repeated = new int[length];
            Arrays.setAll(repeated, i -> i + 1);
            final int[][] rows = new int[4][6];
            for (final int[] row : rows) {
                Arrays.fill(row, -1);
            }
            IntMatrix.wrap(rows).copyFrom(1, 2, new int[][] { repeated, repeated, repeated });

            final Integer[] repeatedObjects = Arrays.stream(repeated).boxed().toArray(Integer[]::new);
            final Integer[][] objectRows = new Integer[4][6];
            Matrix.wrap(Integer.class, objectRows).copyFrom(1, 2, new Integer[][] { repeatedObjects, repeatedObjects, repeatedObjects });

            for (int i = 0; i < rows.length; i++) {
                for (int j = 0; j < 6; j++) {
                    final boolean copied = i > 0 && j >= 2 && j - 2 < length;
                    assertEquals(copied ? j - 1 : -1, rows[i][j], "row=" + i + ", column=" + j);
                    assertEquals(copied ? Integer.valueOf(j - 1) : null, objectRows[i][j], "row=" + i + ", column=" + j);
                }
            }
        }

        @Test
        void repeatedNullRowLeavesTheDestinationUnchanged() {
            final int[][] rows = { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } };
            IntMatrix.wrap(rows).copyFrom(0, 1, new int[3][]);
            assertArrayEquals(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } }, rows);
        }

        @Test
        void repeatingOneLiveRowDoesNotRequireAnIndexOrRowTable() {
            final byte[][] rows = new byte[65_536][4];
            final ByteMatrix matrix = ByteMatrix.wrap(rows);
            final byte[][] source = new byte[rows.length][];
            Arrays.fill(source, rows[0]);
            rows[0][0] = 1;
            rows[0][1] = 2;
            rows[0][2] = 3;

            final long[] allocated = allocatedBy(() -> matrix.copyFrom(0, 1, source));
            assertArrayEquals(new byte[] { 0, 1, 2, 3 }, rows[rows.length - 1]);
            if (allocated != null) {
                assertTrue(allocated[0] - allocated[1] < 131_072, "Unexpected per-row allocation");
            }
        }
    }

    @Nested
    class RowSnapshotsAndOverlap {

        @Test
        @SuppressWarnings("deprecation") // Only the inferred-type constructor accepts a covariant row.
        void outerSourceCanBeDestinationRowEvenWhenNoSourceRowHasFullWidth() {
            for (final Object[] second : new Object[][] { null, { "original" } }) {
                final Object[] replacement = { "replacement" };
                final Object[][] source = { { replacement }, second };
                final Object[][] rows = { new Object[2], source, { "left", "right" } };
                final Matrix<Object> matrix = new Matrix<>(rows);

                matrix.copyFrom(1, 1, source);

                assertSame(replacement, source[1]);
                assertEquals("left", matrix.get(2, 0));
                assertEquals(second == null ? "right" : "original", matrix.get(2, 1));
            }
        }

        @Test
        @SuppressWarnings("deprecation")
        void outerAliasNeedsNoSnapshotWhenWriteCannotReachUnreadRow() {
            final Object[] replacement = { "replacement" };
            for (final Object[] first : new Object[][] { null, {}, { replacement } }) {
                final Object[][] source = { first, { "original" } };
                final Object[][] rows = { source, new Object[2] };
                final Matrix<Object> matrix = new Matrix<>(rows);

                // The first write can only replace the reference just read from source[0].
                assertSame(source, matrix.snapshotRowsIfBackingRows(source, 0, 0));
                matrix.copyFrom(source);
                assertSame(first != null && first.length > 0 ? replacement : first, source[0]);
                assertEquals("original", matrix.get(1, 0));
            }
        }

        @ParameterizedTest
        @ValueSource(ints = { 3, 17, 256 })
        @SuppressWarnings("deprecation")
        void outerAndInnerSourceAliasesAreProtectedTogether(final int size) {
            final Object[][] source = new Object[size][];
            final Object[][] rows = new Object[size][size];
            rows[0] = source;
            rows[1][0] = "old";
            rows[1][size - 1] = "tail";
            source[0] = new Object[] { null, new Object[] { "replacement" } };
            source[1] = new Object[] { "new" };
            source[2] = rows[1];
            final Matrix<Object> matrix = new Matrix<>(rows);

            matrix.copyFrom(source);

            assertEquals("new", matrix.get(1, 0));
            assertEquals("old", matrix.get(2, 0));
            assertEquals("tail", matrix.get(2, size - 1));
        }

        @ParameterizedTest
        @ValueSource(ints = { 0, 3 })
        void shortWritesToWideRowsSaveOnlyThroughLastWrittenColumn(final int column) {
            final int[][] rows = new int[5][100_000];
            Arrays.setAll(rows[0], j -> j + 1);
            Arrays.setAll(rows[1], j -> -j - 1);
            final IntMatrix matrix = IntMatrix.wrap(rows);
            final int[][] source = { { 99 }, rows[0], null, rows[1], rows[0] };
            final IntMatrix expected = matrix.copy();
            expected.copyFrom(0, column, source);

            // The two later reads share a short prefix. Row 1 is overwritten in full from the offset.
            final int[][] prepared = matrix.snapshotRowsIfBackingRows(source, 0, column);
            assertEquals(column + 1, prepared[1].length);
            assertSame(prepared[1], prepared[4]);
            assertEquals(matrix.columnCount() - column, prepared[3].length);
            matrix.copyFrom(0, column, source);
            assertEquals(expected, matrix);
        }

        @ParameterizedTest
        @ValueSource(ints = { 1, 3 })
        @SuppressWarnings("deprecation") // The narrower destination must be able to reject a Number.
        void rejectedStoreInEitherPartOfSavedRowLeavesOnlyEarlierWrites(final int rejected) {
            final Number[][] rows = { { 1, 2, 3, 4, 5 }, new Integer[] { 0, 0, 0, 0, 0 }, { 0, 0, 0, 0, 0 } };
            rows[0][rejected] = 2.5;
            final Matrix<Number> matrix = new Matrix<>(rows);
            final Number[][] source = { { 8, 9 }, rows[0], { 10 } };

            assertThrows(ArrayStoreException.class, () -> matrix.copyFrom(source));
            assertEquals(8, rows[0][0]);
            assertEquals(9, rows[0][1]);
            for (int j = 0; j < rows[1].length; j++) {
                assertEquals(j < rejected ? j + 1 : 0, rows[1][j]);
            }
            assertEquals(0, rows[2][0]);
        }

        @Test
        @SuppressWarnings("deprecation") // The outer source array is also a covariant destination row.
        void replacingCurrentSourceEntryDoesNotTurnShortRowIntoSavedPrefix() {
            final Object[][] source = new Object[4][];
            final Object[][] rows = { { 1, 2, 3, 4 }, new Object[4], source, new Object[4] };
            source[0] = new Object[] { 9 };
            source[1] = source[3] = rows[0];
            source[2] = new Object[] { null, null, new Object[] { 8 } };
            final Matrix<Object> matrix = new Matrix<>(rows);

            matrix.copyFrom(source);

            assertArrayEquals(new Object[] { 1, 2, 3, 4 }, rows[1]);
            assertArrayEquals(new Object[] { 8 }, source[2]);
            assertArrayEquals(new Object[] { 1, 2, 3, 4 }, rows[3]);
        }

        @ParameterizedTest
        @ValueSource(ints = { 2, 16, 17, 256 })
        void alignedOverlappingRowsRequireNoExtraArray(final int size) {
            final int[][] data = new int[size][4];
            for (int i = 0; i < size; i++) {
                data[i] = new int[] { i, 20, 30, 40 };
            }

            final IntMatrix matrix = IntMatrix.wrap(data);
            assertSame(data, matrix.snapshotRowsIfBackingRows(data, 0, 1));
            matrix.copyFrom(0, 1, data);

            for (int i = 0; i < size; i++) {
                assertArrayEquals(new int[] { i, i, 20, 30 }, data[i]);
            }
        }

        @ParameterizedTest
        @ValueSource(ints = { 5, 16, 17, 256 })
        void mixedInputsOnlySavePrefixesForReadsAfterOverlappingWrite(final int size) {
            final int[][] rows = new int[size + 1][4];
            for (int i = 0; i < rows.length; i++) {
                rows[i] = new int[] { i, 20, 30, 40 };
            }
            final IntMatrix matrix = IntMatrix.wrap(rows);
            final int[][] source = Arrays.copyOfRange(rows, 1, rows.length);
            source[1] = new int[] { 5, 6, 7, 8 };
            assertSame(source, matrix.snapshotRowsIfBackingRows(source, 1, 1));

            source[size - 2] = source[size - 1] = rows[1];
            // At column zero the aligned first copy is a no-op. At column two the ranges only touch.
            assertSame(source, matrix.snapshotRowsIfBackingRows(source, 1, 0));
            assertSame(source, matrix.snapshotRowsIfBackingRows(source, 1, 2));
            final int[][] protectedRows = matrix.snapshotRowsIfBackingRows(source, 1, 1);
            for (int i = 0; i < size - 2; i++) {
                assertSame(source[i], protectedRows[i]);
            }
            assertSame(protectedRows[size - 2], protectedRows[size - 1]);
            assertArrayEquals(new int[] { 1, 20, 30 }, protectedRows[size - 1]);

            matrix.copyFrom(1, 1, source);
            assertArrayEquals(new int[] { 2, 5, 6, 7 }, rows[2]);
            assertArrayEquals(new int[] { size - 1, 1, 20, 30 }, rows[size - 1]);
            assertArrayEquals(new int[] { size, 1, 20, 30 }, rows[size]);
        }

        @Test
        void shortRowsAfterLastAliasDoNotNeedIdentityTable() {
            final int height = 65536;
            final IntMatrix matrix = IntMatrix.wrap(new int[height][3]);
            final int[][] source = new int[height][];
            Arrays.fill(source, new int[] { 7 });
            matrix.set(0, 0, 42);
            source[1] = source[2] = matrix.rowView(0);

            final int[][] snapshot = matrix.snapshotRowsIfBackingRows(source, 0, 0);
            assertNotSame(source[1], snapshot[1]);
            assertSame(snapshot[1], snapshot[2]);
            assertSame(source[height - 1], snapshot[height - 1]);

            if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean && bean.isThreadAllocatedMemorySupported()
                    && bean.isThreadAllocatedMemoryEnabled()) {
                final long before = bean.getCurrentThreadAllocatedBytes();
                final int[][] repeated = matrix.snapshotRowsIfBackingRows(source, 0, 0);
                final long allocated = bean.getCurrentThreadAllocatedBytes() - before;
                // One outer array of 4- or 8-byte references, plus the one saved row and fixed overhead.
                assertTrue(allocated < 8L * height + 32768, "Allocated " + allocated + " bytes");
                assertSame(repeated[1], repeated[2]);
            }

            matrix.copyFrom(source);
            assertEquals(7, matrix.get(0, 0));
            assertEquals(42, matrix.get(1, 0));
            assertEquals(42, matrix.get(2, 0));
            assertEquals(7, matrix.get(height - 1, 0));
        }

        @Test
        void sparseLateReadsNeedOnlyOneOuterCopyAndOnePrefix() {
            final int height = 65_536;
            final int[][] rows = new int[height][3];
            final IntMatrix matrix = IntMatrix.wrap(rows);
            final int[][] source = new int[height][];
            Arrays.fill(source, new int[] { 7 });
            rows[0][1] = 42;
            source[height - 2] = source[height - 1] = rows[0];

            final int[][] snapshot = matrix.snapshotRowsIfBackingRows(source, 0, 1);
            assertSame(source[0], snapshot[0]);
            assertSame(snapshot[height - 2], snapshot[height - 1]);
            assertArrayEquals(new int[] { 0, 42 }, snapshot[height - 1]);

            if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean && bean.isThreadAllocatedMemorySupported()
                    && bean.isThreadAllocatedMemoryEnabled()) {
                final long before = bean.getCurrentThreadAllocatedBytes();
                final int[][] repeated = matrix.snapshotRowsIfBackingRows(source, 0, 1);
                final long allocated = bean.getCurrentThreadAllocatedBytes() - before;
                // Allow 8 bytes per outer reference plus room for the two-entry index and the prefix.
                assertTrue(allocated < 8L * height + 32_768, "Allocated " + allocated + " bytes");
                assertSame(repeated[height - 2], repeated[height - 1]);
            }

            matrix.copyFrom(0, 1, source);
            assertEquals(7, rows[0][1]);
            assertEquals(42, rows[height - 2][2]);
            assertEquals(42, rows[height - 1][2]);
        }

        @ParameterizedTest
        @ValueSource(ints = { 1, 15, 16, 17, 65 })
        void sparseOverlapsWithOffsetAgreeWithIndependentCopy(final int last) {
            final int[][] rows = new int[100][5];
            for (int i = 0; i < rows.length; i++) {
                Arrays.fill(rows[i], i);
            }
            final IntMatrix matrix = IntMatrix.wrap(rows);
            final IntMatrix expected = matrix.copy();
            final int[][] source = new int[rows.length][];
            Arrays.fill(source, new int[] { 22, 33 });
            source[1] = rows[3];
            source[last] = rows[last + 2];
            source[last + 1] = null;
            source[last + 2] = new int[0];

            // The control copy owns all its rows. Only the wrapped destination overlaps source.
            expected.copyFrom(3, 1, source);
            matrix.copyFrom(3, 1, source);
            assertEquals(expected, matrix);
        }

        @ParameterizedTest
        @ValueSource(ints = { 7, 16, 17, 18, 128 })
        void onlyReadsAfterWriteUseSavedPrefix(final int count) {
            final Integer[][] rows = new Integer[count + 1][3];
            final Integer[] repeated = rows[4];
            repeated[0] = 42;
            repeated[1] = 43;
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, rows);
            final Integer[][] source = new Integer[count][];
            Arrays.fill(source, repeated);
            source[0] = new Integer[] { 10 };
            source[1] = rows[1];

            final Integer[][] snapshot = matrix.snapshotRowsIfBackingRows(source, 1, 1);
            assertSame(repeated, snapshot[2]);
            assertSame(repeated, snapshot[3]); // The aligned write starts after its own read.
            assertNotSame(repeated, snapshot[4]);
            assertArrayEquals(new Integer[] { 42, 43 }, snapshot[4]);
            for (int i = 5; i < count; i++) {
                assertSame(snapshot[4], snapshot[i]);
            }

            matrix.copyFrom(1, 1, source);
            for (int i = 3; i < rows.length; i++) {
                assertEquals(42, rows[i][1]);
                assertEquals(43, rows[i][2]);
            }
        }

        @Test
        void mixedAliasedRowsMatchIndependentCopyAcrossBothIndexStrategies() {
            final Random random = new Random(971);
            for (final int height : new int[] { 2, 15, 16, 17, 18, 50, 100 }) {
                for (int trial = 0; trial < 50; trial++) {
                    final int[][] rows = new int[height][7];
                    for (int i = 0; i < rows.length; i++) {
                        for (int j = 0; j < rows[i].length; j++) {
                            rows[i][j] = 10 * i + j;
                        }
                    }
                    final IntMatrix matrix = IntMatrix.wrap(rows);
                    final IntMatrix expected = matrix.copy();
                    final int destRow = random.nextInt(height / 2 + 1);
                    final int destColumn = random.nextInt(5);
                    final int[][] source = new int[height][];
                    for (int i = 0; i < source.length; i++) {
                        source[i] = switch (random.nextInt(8)) {
                            case 0 -> null;
                            case 1 -> new int[0];
                            case 2 -> new int[] { -1, -2 };
                            case 3 -> rows[(destRow + i) % height];
                            case 4 -> rows[destRow];
                            default -> rows[random.nextInt(height)];
                        };
                    }

                    expected.copyFrom(destRow, destColumn, source);
                    matrix.copyFrom(destRow, destColumn, source);
                    assertEquals(expected, matrix, "height=" + height + ", trial=" + trial);
                }
            }
        }

        @Test
        void identityProbesTerminateEvenIfNumberOfWritesWasUnderestimated() {
            final Object[] rows = { new Object(), new Object(), new Object(), new Object(), new Object() };
            final AbstractMatrix.RowIdentityIndex index = new AbstractMatrix.RowIdentityIndex(rows, 2);

            for (int i = 0; i < 4; i++) {
                assertEquals(-1, index.add(i));
            }

            assertEquals(-1, index.indexOf(rows[4]));
            assertThrows(IllegalStateException.class, () -> index.add(4));
            for (int i = 0; i < 4; i++) {
                assertEquals(i, index.indexOf(rows[i]));
                assertEquals(i, index.add(i));
            }
        }

        @ParameterizedTest
        @ValueSource(ints = { 32768, 65535, 65536, 65537 })
        void sparseRowIndexUsesLargestPossiblePositionWhenChoosingSlotWidth(final int length) {
            final Object[] rows = new Object[length];
            final int last = length - 1;
            rows[0] = new int[0];
            rows[1] = new int[0];
            rows[last] = rows[0];

            // Only two slots are needed, but the last row's one-based position can overflow a char.
            final AbstractMatrix.RowIdentityIndex index = new AbstractMatrix.RowIdentityIndex(rows, 2);
            assertEquals(-1, index.add(last));
            assertEquals(-1, index.add(1));
            assertEquals(last, index.add(0));
            assertEquals(last, index.indexOf(rows[0]));
            assertEquals(1, index.indexOf(rows[1]));
            assertEquals(-1, index.indexOf(new int[0]));
        }
    }

    @Nested
    class RowMovesAndFlips {

        @Test
        @SuppressWarnings("deprecation") // The first row is an Object[][] stored in an Object[][] matrix.
        void copyingOverOuterSourcePreservesUnreadRowsOnEveryFastPath() {
            // The first destination row contains the source row references. Preserve them even
            // when the cell ranges do not overlap, the rows are short, or the move is upward.
            final int size = AbstractMatrix.SMALL_ROW_IDENTITY_SCAN_LIMIT + 2;
            for (final boolean movingUp : new boolean[] { false, true }) {
                for (final boolean repeated : new boolean[] { false, true }) {
                    for (final int start : new int[] { 0, size / 2 }) {
                        final Object[][] source = new Object[size][];
                        final Object[][] rows = new Object[size + 1][size];
                        rows[0] = source;
                        for (int i = 0; i < size; i++) {
                            final Object[] row = movingUp ? rows[i + 1] : new Object[2];
                            for (int j = 0; j < row.length; j++) {
                                row[j] = new Object[] { i, j };
                            }
                            source[i] = repeated && i > 0 ? source[0] : row;
                        }
                        final Object[][] expected = Arrays.stream(source).map(Object[]::clone).toArray(Object[][]::new);
                        final Matrix<Object> matrix = new Matrix<>(rows);
                        matrix.copyFrom(0, start, source);

                        for (int i = 0; i < size; i++) {
                            for (int j = 0; j < Math.min(size - start, expected[i].length); j++) {
                                assertSame(expected[i][j], matrix.get(i, start + j));
                            }
                        }
                    }
                }
            }
        }

        @Test
        void nullAndEmptyBooleanRowsLeaveOwnDestinationsUntouched() {
            final BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] { { true, true }, { true, false }, { false, false } });
            matrix.copyFrom(new boolean[][] { null, {}, { true } });
            assertArrayEquals(new boolean[] { true, true }, matrix.rowView(0));
            assertArrayEquals(new boolean[] { true, false }, matrix.rowView(1));
            assertArrayEquals(new boolean[] { true, false }, matrix.rowView(2));
        }

        @Test
        void overlappingMovesReadOriginalRectangleAndKeepSameRowArrays() {
            for (final int start : new int[] { 0, 3, 11 }) {
                for (final int destination : new int[] { 0, 1, 5, 18, 28 }) {
                    for (final int column : new int[] { 0, 2, 3, 5 }) {
                        final int[][] rows = new int[29][5];
                        for (int i = 0; i < rows.length; i++) {
                            for (int j = 0; j < rows[i].length; j++) {
                                rows[i][j] = 10 * i + j;
                            }
                        }

                        final IntMatrix matrix = IntMatrix.wrap(rows);
                        final int[][] source = Arrays.copyOfRange(rows, start, Math.min(start + 23, rows.length));
                        matrix.copyFrom(destination, column, source);

                        for (int i = 0; i < rows.length; i++) {
                            assertSame(rows[i], matrix.rowView(i));
                            for (int j = 0; j < rows[i].length; j++) {
                                final boolean copied = i >= destination && i - destination < source.length && j >= column;
                                assertEquals(copied ? 10 * (start + i - destination) + j - column : 10 * i + j, matrix.get(i, j));
                            }
                        }
                    }
                }
            }
        }

        @Test
        void movingManyRowsDownDoesNotAllocateSecondMatrix() {
            final int[][] rows = new int[1024][256];
            rows[0][0] = 11;
            rows[1022][0] = 42;
            final IntMatrix matrix = IntMatrix.wrap(rows);
            final int[][] warmup = new int[4][2];
            IntMatrix.wrap(warmup).copyFrom(1, 0, warmup);
            if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean threads && threads.isThreadAllocatedMemorySupported()
                    && threads.isThreadAllocatedMemoryEnabled()) {
                final long before = threads.getCurrentThreadAllocatedBytes();
                matrix.copyFrom(1, 0, rows);
                final long allocated = threads.getCurrentThreadAllocatedBytes() - before;
                // The overlapping prefixes alone would take about 1 MiB. Allow for JVM bookkeeping.
                assertTrue(allocated < 131072, "Allocated " + allocated + " bytes");
            } else {
                matrix.copyFrom(1, 0, rows);
            }
            assertEquals(11, rows[1][0]);
            assertEquals(42, rows[1023][0]);
        }

        @Test
        @SuppressWarnings("deprecation")
        void downwardCopyFailsInRowMajorOrderWhenStoreCanBeRejected() {
            final Number[][] rows = { { 11, 12 }, { 20, 21.5 }, new Integer[] { 30, 31 }, { 40, 41 } };
            final Matrix<Number> matrix = new Matrix<>(rows);
            assertThrows(ArrayStoreException.class, () -> matrix.copyFrom(1, 0, rows));
            assertArrayEquals(new Number[] { 11, 12 }, rows[1]);
            assertArrayEquals(new Number[] { 20, 31 }, rows[2]);
            assertArrayEquals(new Number[] { 40, 41 }, rows[3]);
        }

        @Test
        @SuppressWarnings("deprecation")
        void writingOuterSourceArrayFirstCannotReplaceRemainingRows() {
            // Each cell is itself an array. The last destination row also holds the three source row references.
            final Object[][] source = new Object[3][];
            for (int i = 0; i < source.length; i++) {
                source[i] = new Object[][] { { i, 0 }, { i, 1 }, { i, 2 } };
            }
            final Object[][] rows = { source[0], source[1], source[2], source };
            final Matrix<Object> matrix = new Matrix<>(rows);
            final Object[] firstColumn = { rows[0][0], rows[1][0], rows[2][0] };

            matrix.copyFrom(1, 0, source);

            for (int i = 0; i < source.length; i++) {
                assertSame(firstColumn[i], matrix.get(i + 1, 0));
            }
        }

        @Test
        void verticalFlipsMoveZeroLengthRowsWithoutReplacingThem() {
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : List.of(BooleanMatrix.wrap(new boolean[3][0]), ByteMatrix.wrap(new byte[3][0]),
                    CharMatrix.wrap(new char[3][0]), ShortMatrix.wrap(new short[3][0]), IntMatrix.wrap(new int[3][0]), LongMatrix.wrap(new long[3][0]),
                    FloatMatrix.wrap(new float[3][0]), DoubleMatrix.wrap(new double[3][0]), Matrix.wrap(Object.class, new Object[3][0]))) {
                final Object[] rows = matrix.unsafeBackingArray();
                matrix.flipVerticallyInPlace();
                for (int i = 0; i < rows.length; i++) {
                    assertSame(rows[rows.length - 1 - i], matrix.rowView(i));
                }
            }
        }
    }

    @Nested
    class PermutationCopies {

        private static void checkCopyAllocation(final Runnable copy, final int limit) {
            final long[] allocated = allocatedBy(copy);
            if (allocated != null) {
                final long caller = allocated[0] - allocated[1];
                assertTrue(caller < limit, () -> "Allocated " + caller + " bytes for a limit of " + limit);
            }
        }

        @SuppressWarnings("deprecation")
        private static void checkAliasedPermutationTable(final int column, final boolean sparse) {
            final Object[][] table = new Object[24][];
            final Object[][] rows = new Object[24][];
            for (int i = 0; i < rows.length; i++) {
                rows[i] = i == 0 ? table : new Object[rows.length][];
                if (i != 0) {
                    for (int j = 0; j < rows.length; j++) {
                        rows[i][j] = new Object[] { i, j };
                    }
                }
            }
            System.arraycopy(rows, 0, table, 0, rows.length);
            if (sparse) {
                Collections.swap(Arrays.asList(table), 0, 11);
            } else {
                Collections.rotate(Arrays.asList(table), -1);
            }
            final Matrix<Object> matrix = new Matrix<>(rows);
            final Object[][] expected = new Object[table.length][];
            for (int i = 0; i < table.length; i++) {
                expected[i] = rows[i].clone();
                System.arraycopy(table[i], 0, expected[i], column, rows.length - column);
            }

            matrix.copyFrom(0, column, table);

            // Deep equality would follow cycles. The required shallow copy preserves the cell references.
            for (int i = 0; i < table.length; i++) {
                for (int j = 0; j < table.length; j++) {
                    assertSame(expected[i][j], matrix.get(i, j));
                }
            }
        }

        @Test
        void shuffledRowWindowsUseOriginalValuesAndKeepRowIdentity() {
            final Random random = new Random(572);
            for (final int count : new int[] { 3, 4, 16, 17, 32, 53 }) {
                for (final int offset : new int[] { 0, 3 }) {
                    for (final int column : new int[] { 0, 1, 13, 16 }) {
                        final int width = 32;
                        final IntMatrix matrix = IntMatrix.range(0, (count + offset + 1) * width).reshape(count + offset + 1, width);
                        final int[][] original = matrix.unsafeBackingArray();
                        final int[][] shuffled = Arrays.copyOfRange(original, offset, offset + count);
                        Collections.shuffle(Arrays.asList(shuffled), random);

                        final IntMatrix expected = matrix.copy();
                        for (int i = 0; i < count; i++) {
                            System.arraycopy(shuffled[i], 0, expected.rowView(offset + i), column, width - column);
                        }
                        matrix.copyFrom(offset, column, shuffled);

                        assertEquals(expected, matrix);
                        for (int i = 0; i < original.length; i++) {
                            assertSame(original[i], matrix.rowView(i));
                        }
                    }
                }
            }
        }

        @ParameterizedTest
        @CsvSource({ "1, 0", "7, 0", "7, 2" })
        void tallNarrowPermutationsPreserveFixedRowsAndShiftOriginalPrefixes(final int width, final int column) {
            final int height = 64;
            final int offset = 2;
            for (final boolean sparse : new boolean[] { true, false }) {
                final IntMatrix matrix = IntMatrix.range(0, (height + offset + 1) * width).reshape(height + offset + 1, width);
                final int[][] original = matrix.unsafeBackingArray();
                final int[][] source = Arrays.copyOfRange(original, offset, offset + height);
                // A fixed first row rules out a rotation. Exercise both the compact and full permutation indexes.
                if (sparse) {
                    Collections.swap(Arrays.asList(source), 1, height - 1);
                    Collections.rotate(Arrays.asList(source).subList(5, 8), 1);
                } else {
                    Collections.shuffle(Arrays.asList(source).subList(1, height), new Random(572));
                }

                final IntMatrix expected = matrix.copy();
                for (int i = 0; i < height; i++) {
                    System.arraycopy(source[i], 0, expected.rowView(offset + i), column, width - column);
                }
                matrix.copyFrom(offset, column, source);
                assertEquals(expected, matrix);
                for (int i = 0; i < original.length; i++) {
                    assertSame(original[i], matrix.rowView(i));
                }
            }
        }

        @Test
        void partialCyclesAndRepeatedRowsUseOrderedSnapshot() {
            final IntMatrix matrix = IntMatrix.range(0, 192).reshape(6, 32);
            final int[][] rows = matrix.unsafeBackingArray();
            final int[][] source = { rows[1], rows[0], null, rows[0], new int[] { 77 }, rows[4] };
            final IntMatrix expected = matrix.copy();

            // The first pair looks like a permutation. Later rows still need the original values
            // of both row 0 and the partially overwritten row 4.
            for (int i = 0; i < source.length; i++) {
                if (source[i] != null) {
                    System.arraycopy(source[i], 0, expected.rowView(i), 1, Math.min(31, source[i].length));
                }
            }
            matrix.copyFrom(0, 1, source);
            assertEquals(expected, matrix);
        }

        @Test
        void sparseSwapWithRepeatedFixedRowFallsBackBeforeShiftingAnyRows() {
            final IntMatrix matrix = IntMatrix.range(0, 32 * 32).reshape(32, 32);
            final int[][] source = matrix.unsafeBackingArray();
            Collections.swap(Arrays.asList(source), 0, 1);
            source[30] = source[2]; // Row 2 is also shifted in place before this repeated read.
            final IntMatrix expected = matrix.copy();
            for (int i = 0; i < source.length; i++) {
                System.arraycopy(source[i], 0, expected.rowView(i), 1, 31);
            }

            matrix.copyFrom(0, 1, source);
            assertEquals(expected, matrix);
        }

        @Test
        void repeatedFullWidthRowsRejectIndexedPermutationBeforeAnyWrite() {
            final int count = AbstractMatrix.SMALL_ROW_IDENTITY_SCAN_LIMIT + 1;
            final IntMatrix matrix = IntMatrix.range(0, count * 32).reshape(count, 32);
            final int[][] source = matrix.unsafeBackingArray();
            Collections.rotate(Arrays.asList(source), 1);
            source[count - 1] = source[1]; // Repeat row zero after it would have been overwritten.
            final IntMatrix expected = matrix.copy();
            for (int i = 0; i < count; i++) {
                System.arraycopy(source[i], 0, expected.rowView(i), 1, 31);
            }

            matrix.copyFrom(0, 1, source);
            assertEquals(expected, matrix);
        }

        @ParameterizedTest
        @CsvSource({ "2, 3", "3, 2", "17, 18", "17, 64", "18, 17" })
        void changedPermutationCountsFallBackBeforeWriting(final int counted, final int actual) {
            // Supply the first pass's count directly to avoid racing another thread. At 64 rows
            // the compact path handles up to 16 moves, and 17 moves size a 32-slot index.
            final IntMatrix matrix = IntMatrix.range(0, 66 * 17).reshape(66, 17);
            final IntMatrix before = matrix.copy();
            final int[][] source = Arrays.copyOfRange(matrix.unsafeBackingArray(), 2, 66);
            Collections.rotate(Arrays.asList(source).subList(0, actual), 1);

            assertFalse(matrix.copyMovedRows(source, 2, 1, source.length, 0, counted));
            assertEquals(before, matrix);
        }

        @ParameterizedTest
        @ValueSource(ints = { 3, 32 })
        void duplicateReplacingMovedRowRejectsPermutationBeforeWriting(final int moved) {
            final IntMatrix matrix = IntMatrix.range(0, 32 * 17).reshape(32, 17);
            final IntMatrix before = matrix.copy();
            final int[][] source = matrix.unsafeBackingArray();
            Collections.rotate(Arrays.asList(source).subList(0, moved), 1);
            source[moved - 1] = source[1]; // The count is unchanged, but row zero now appears twice.

            assertFalse(matrix.copyMovedRows(source, 0, 1, source.length, 0, moved));
            assertEquals(before, matrix);
        }

        /**
         * Runs the ordered copy with a stale read count, which makes it retry on a private row table.
         * {@code copyFrom} prepares and copies the rows in one call. In the other mode, clear the source
         * before the copy to check that the prepared rows no longer depend on it.
         */
        private static <A> A[] copyWithStaleCount(final AbstractMatrix<A, ?, ?, ?, ?> matrix, final A[] source, final int destRowIndex,
                final int destColumnIndex, final int counted, final boolean allowShortPrefixes, final boolean copy) {
            final A[] prepared = matrix.snapshotRowReads(source, destRowIndex, destColumnIndex, 0, source.length - 1, counted, allowShortPrefixes, copy);
            if (copy) {
                assertNull(prepared);
            } else {
                Arrays.fill(source, null);
                matrix.copyRowsForward(prepared, destRowIndex, destColumnIndex, source.length, matrix.columnCount() - destColumnIndex);
            }
            return prepared;
        }

        @ParameterizedTest
        @CsvSource({ "2, 63, false", "63, 2, false", "2, 63, true", "63, 2, true" })
        void orderedCopyRecountsChangedReadsOnStableRowTable(final int counted, final int actual, final boolean copy) {
            final IntMatrix matrix = IntMatrix.range(0, 66 * 17).reshape(66, 17);
            final int[][] source = Arrays.copyOfRange(matrix.unsafeBackingArray(), 2, 66);
            // After the first write, only the suffix reads different backing rows.
            source[0] = matrix.rowView(65);
            for (int i = source.length - actual; i < source.length; i++) {
                source[i] = matrix.rowView(2 + i - 1);
            }
            final IntMatrix expected = matrix.copy();
            expected.copyFrom(2, 1, source);

            copyWithStaleCount(matrix, source, 2, 1, counted, true, copy);
            assertEquals(expected, matrix);
        }

        @ParameterizedTest
        @CsvSource({ "2, false", "19, false", "2, true", "19, true" })
        @SuppressWarnings("deprecation")
        void recountKeepsSavedReferencesWhenSourceIsDestinationRow(final int replaced, final boolean copy) {
            final Object[][] rows = new Object[20][20];
            final Object[][] source = rows.clone();
            rows[0] = source;
            final Object[] first = { 1 };
            final Object[] second = { 2 };
            rows[1][0] = first;
            rows[2][0] = second;
            source[0] = rows[1];
            source[1] = rows[2];
            source[19] = rows[1];
            final Matrix<Object> matrix = new Matrix<>(rows);

            // Overwriting row zero destroys the source table, so copyFrom reads only from a private
            // copy of its references. Replace a live reference after that copy: the change at row 2
            // adds a possible read, while the change at row 19 keeps their number. Neither can matter.
            // The private copy has two possible reads, so a count of three forces the retry.
            final Object[][] saved = source.clone();
            source[replaced] = rows[3];
            copyWithStaleCount(matrix, saved, 0, 0, 3, copy, copy);
            assertSame(first, matrix.get(0, 0));
            assertSame(second, matrix.get(1, 0));
            assertSame(second, matrix.get(2, 0));
            assertSame(first, matrix.get(19, 0));
        }

        @ParameterizedTest
        @CsvSource({ "2, false", "19, false", "2, true", "19, true" })
        @SuppressWarnings("deprecation")
        void recountWithShortWriteKeepsFullPrefixWhenSourceIsDestinationRow(final int replaced, final boolean copy) {
            final Object[][] rows = new Object[20][20];
            final Object[][] source = rows.clone();
            rows[0] = source;
            final Object[] first = { 1 };
            final Object[] tail = { 2 };
            final Object[] second = { 3 };
            rows[1][0] = first;
            rows[1][1] = tail;
            source[0] = rows[1];
            source[1] = new Object[] { second };
            source[5] = rows[1];
            source[19] = rows[1];
            final Matrix<Object> matrix = new Matrix<>(rows);

            // Overwriting row zero destroys the live source table, and row one performs a short write
            // to rows[1] before repeated reads at rows 5 and 19. A retry that only prepares the rows must
            // keep full-width snapshots for both reads. One that copies them can read the suffixes from
            // its private table. Neither may change the saved table backing RowIdentityIndex. As above,
            // neither replacement in the live table can matter once its references are saved.
            final Object[][] saved = source.clone();
            source[replaced] = rows[3];
            final Object[][] prepared = copyWithStaleCount(matrix, saved, 0, 0, 3, copy, copy);
            if (copy) {
                assertSame(rows[1], saved[19]);
            } else {
                assertEquals(20, prepared[5].length);
                assertEquals(20, prepared[19].length);
            }

            assertSame(first, matrix.get(0, 0));
            assertSame(tail, matrix.get(0, 1));
            assertSame(second, matrix.get(1, 0));
            assertSame(tail, matrix.get(1, 1));
            assertSame(first, matrix.get(5, 0));
            assertSame(tail, matrix.get(5, 1));
            assertSame(first, matrix.get(19, 0));
            assertSame(tail, matrix.get(19, 1));
        }

        @ParameterizedTest
        @ValueSource(booleans = { false, true })
        void orderedCopyRecountsChangedReadsWithShortWriteAsFullPrefix(final boolean copy) {
            final IntMatrix matrix = IntMatrix.range(0, 66 * 17).reshape(66, 17);
            final int[][] source = Arrays.copyOfRange(matrix.unsafeBackingArray(), 2, 66);
            // Row 0 performs a 1-element short write to row 2, which is later read at rows 40 and 63.
            source[0] = new int[] { 999 };
            source[40] = matrix.rowView(2);
            source[62] = matrix.rowView(63);
            source[63] = matrix.rowView(2);

            final IntMatrix expected = matrix.copy();
            expected.copyFrom(2, 1, source);

            // Supply a stale candidate count so snapshotRowReads retries on a private copy of source.
            // Because live source is already mutating, prepared rows must be full-width and independent of source.
            final int[][] prepared = copyWithStaleCount(matrix, source, 2, 1, 2, true, copy);
            if (!copy) {
                assertEquals(16, prepared[40].length);
                assertEquals(16, prepared[63].length);
            }
            assertEquals(expected, matrix);
        }

        @ParameterizedTest
        @ValueSource(booleans = { false, true })
        @SuppressWarnings("deprecation")
        void copyFromWithOverwrittenOuterSourceAndShortWritePreservesFullSuffix(final boolean prepareOnly) {
            final Object[][] rows = new Object[20][20];
            final Object[][] source = rows.clone();
            rows[0] = source;
            final Object[] first = { 1 };
            final Object[] tail = { 2 };
            final Object[] shortWrite = { 3 };
            final Object[] normalShort = { 4 };
            rows[1][0] = first;
            rows[1][1] = tail;
            source[0] = rows[1];
            source[1] = new Object[] { shortWrite };
            source[4] = new Object[] { normalShort };
            source[5] = rows[1];
            source[19] = rows[1];
            final Matrix<Object> matrix = new Matrix<>(rows);

            if (prepareOnly) {
                // The private row table is not returned, so the prepared rows must include the suffixes.
                matrix.copyRowsForward(matrix.snapshotRowsIfBackingRows(source, 0, 0), 0, 0, 20, 20);
            } else {
                matrix.copyFrom(0, 0, source);
            }

            assertSame(first, matrix.get(0, 0));
            assertSame(tail, matrix.get(0, 1));
            assertSame(shortWrite, matrix.get(1, 0));
            assertSame(tail, matrix.get(1, 1));
            assertSame(normalShort, matrix.get(4, 0));
            assertSame(first, matrix.get(5, 0));
            assertSame(tail, matrix.get(5, 1));
            assertSame(first, matrix.get(19, 0));
            assertSame(tail, matrix.get(19, 1));
        }

        @ParameterizedTest
        @ValueSource(booleans = { false, true })
        @SuppressWarnings("deprecation")
        void copyFromPrivateRowTableSavesOnlyWrittenPrefixes(final boolean recount) {
            final int size = 1000;
            final int half = size / 2;
            final Object[][] rows = new Object[size][size];
            for (int i = 0; i < size; i++) {
                Arrays.fill(rows[i], i);
            }
            // Rows 1 to 499 each receive one cell. Rows 501 to 999 then read their original values.
            final Object[][] source = new Object[size][];
            source[0] = new Object[size];
            for (int i = 1; i < half; i++) {
                source[i] = new Object[] { -i };
                source[half + i] = rows[i];
            }
            if (!recount) {
                rows[0] = source; // The first write now overwrites the whole source table.
            }
            final Matrix<Object> matrix = new Matrix<>(rows);

            // Saving full-width rows would take about 2 MB, although only one cell of each is at risk.
            checkCopyAllocation(() -> {
                if (recount) {
                    assertNull(matrix.snapshotRowReads(source, 0, 0, 0, size - 1, 2, true, true));
                } else {
                    matrix.copyFrom(0, 0, source);
                }
            }, 128 * 1024);
            for (int i = 1; i < half; i++) {
                assertEquals(-i, matrix.get(i, 0));
                assertEquals(i, matrix.get(i, size - 1));
                assertEquals(i, matrix.get(half + i, 0));
                assertEquals(i, matrix.get(half + i, size - 1));
            }
        }

        @Test
        void copyFromHandlesRepeatedShortPrefixReadsWithNormalShortRows() {
            final IntMatrix matrix = IntMatrix.range(0, 20 * 10).reshape(20, 10);
            final int[][] source = matrix.unsafeBackingArray();
            // Row 0 writes a 1-element prefix into row 0; rows 5 and 19 both read row 0, lowering
            // firstShortPrefix from 19 to 5. Normal short rows before (row 3) and after (row 7)
            // firstShortPrefix must keep their short writes without reading a live suffix.
            source[0] = new int[] { 777 };
            source[3] = new int[] { 333, 334 };
            source[5] = matrix.rowView(0);
            source[7] = new int[] { 701, 702, 703 };
            source[19] = matrix.rowView(0);

            final int[] expectedRow0Before = matrix.rowCopy(0);
            final IntMatrix expected = matrix.copy();
            final int[][] detached = new int[20][];
            for (int i = 0; i < 20; i++) {
                detached[i] = source[i].clone();
            }
            expected.copyFrom(0, 0, detached);

            matrix.copyFrom(0, 0, source);

            assertEquals(expected, matrix);
            assertArrayEquals(expectedRow0Before, matrix.rowCopy(5));
            assertArrayEquals(expectedRow0Before, matrix.rowCopy(19));
            assertEquals(333, matrix.get(3, 0));
            assertEquals(334, matrix.get(3, 1));
            assertEquals(701, matrix.get(7, 0));
            assertEquals(703, matrix.get(7, 2));
        }

        @Test
        void permutationTableCanItselfBeDestinationRow() {
            checkAliasedPermutationTable(0, false);
            checkAliasedPermutationTable(1, true);
        }

        @ParameterizedTest
        @CsvSource({ "32768, 1024, 64", "48000, 3, 400" })
        void scatteredPermutationsIndexOnlyMovedRows(final int rows, final int stride, final int limitKiB) {
            // A single full reference table for the sparse case would need 128 KiB. For the denser
            // case, allow a full int[] of cycle positions plus 128 KiB to index the 16,000 moved
            // rows. Indexing all 48,000 rows would take 512 KiB for the index alone.
            for (final int column : new int[] { 0, 1 }) {
                final IntMatrix matrix = IntMatrix.wrap(new int[rows][17]);
                final int[][] source = matrix.unsafeBackingArray();
                for (int i = 0; i < rows; i++) {
                    matrix.set(i, 0, i);
                    matrix.set(i, 1, ~i);
                    if (i % stride == 0) {
                        source[i] = matrix.rowView((i + stride) % rows);
                    }
                }

                checkCopyAllocation(() -> matrix.copyFrom(0, column, source), limitKiB * 1024);
                for (int i = 0; i < rows; i++) {
                    final int original = i % stride == 0 ? (i + stride) % rows : i;
                    assertEquals(original, matrix.get(i, column));
                    assertEquals(~original, matrix.get(i, column + 1));
                    if (column > 0) {
                        assertEquals(i, matrix.get(i, 0));
                    }
                }
            }
        }

        @Test
        void swappedRowsFollowedByRaggedRowsSkipPermutationIndex() {
            final int rows = 48_000;
            final ByteMatrix matrix = ByteMatrix.wrap(new byte[rows][17]);
            final byte[][] source = new byte[rows][];
            source[0] = matrix.rowView(1);
            source[1] = matrix.rowView(0);

            for (final byte[] tail : new byte[][] { null, new byte[1], new byte[18] }) {
                Arrays.fill(source, 2, rows, tail);
                for (final int column : new int[] { 0, 1 }) {
                    matrix.set(0, 0, (byte) 1);
                    matrix.set(1, 0, (byte) 2);
                    matrix.set(rows - 1, column, (byte) 3);
                    // Allow the ordered copy's outer snapshot even with 8-byte references.
                    // A permutation index for this many rows alone would need 512 KiB.
                    checkCopyAllocation(() -> matrix.copyFrom(0, column, source), 448 * 1024);
                    assertEquals(2, matrix.get(0, column));
                    assertEquals(1, matrix.get(1, column));
                    assertEquals(tail == null ? 3 : 0, matrix.get(rows - 1, column));
                }
            }
        }

        @ParameterizedTest
        @ValueSource(ints = { 0, 1 })
        void mixedFullWidthRowsNeedOnlyOrderedCopyIndex(final int column) {
            final int rows = 32_768;
            final ByteMatrix matrix = ByteMatrix.empty().resize(rows, 17);
            final byte[][] source = new byte[rows][17];
            source[0] = matrix.rowView(1);
            source[1] = matrix.rowView(0);
            matrix.set(0, 0, (byte) 1);
            matrix.set(1, 0, (byte) 2);
            source[rows - 1][0] = 3;

            // All rows have the right length, but only the first pair are backing rows.
            // Allow one 256 KiB identity index and an outer snapshot with 8-byte references.
            checkCopyAllocation(() -> matrix.copyFrom(0, column, source), 544 * 1024);
            assertEquals(2, matrix.get(0, column));
            assertEquals(1, matrix.get(1, column));
            assertEquals(3, matrix.get(rows - 1, column));
        }

        @Test
        void replacementInsideRotationFallsBackBeforeAllocatingCyclePositions() {
            final int rows = 32_768;
            final ByteMatrix matrix = ByteMatrix.empty().resize(rows, 16);
            final byte[][] source = matrix.unsafeBackingArray();
            for (int i = 0; i < rows; i++) {
                matrix.set(i, 0, (byte) i);
            }
            Collections.rotate(Arrays.asList(source), -1);
            source[rows / 2] = new byte[16];
            source[rows / 2][0] = 42;

            // Only row zero needs saving. Both ends still look like a complete rotation.
            checkCopyAllocation(() -> matrix.copyFrom(source), 544 * 1024);
            for (int i = 0; i < rows; i++) {
                assertEquals(i == rows / 2 ? 42 : (byte) (i + 1), matrix.get(i, 0));
            }
        }

        @Test
        void selfCopiesWithColumnOffsetUseEachOriginalPrefix() {
            final IntMatrix matrix = IntMatrix.range(0, 128).reshape(4, 32);
            final IntMatrix original = matrix.copy();
            matrix.copyFrom(matrix.unsafeBackingArray());
            assertEquals(original, matrix);
            matrix.copyFrom(0, 5, matrix.unsafeBackingArray());
            for (int i = 0; i < matrix.rowCount(); i++) {
                for (int j = 0; j < matrix.columnCount(); j++) {
                    assertEquals(original.get(i, j < 5 ? j : j - 5), matrix.get(i, j));
                }
            }
        }

        @Test
        void rotatingWideRowsDoesNotRequireSecondCopyOfEveryRow() {
            final int height = 512;
            final int width = 512;
            final IntMatrix matrix = IntMatrix.range(0, height * width).reshape(height, width);
            final int[][] rotated = matrix.unsafeBackingArray();
            Collections.rotate(Arrays.asList(rotated), 1);
            final IntMatrix warmup = IntMatrix.wrap(new int[5][width]);
            final int[][] warmupRows = warmup.unsafeBackingArray();
            Collections.rotate(Arrays.asList(warmupRows), 1);
            warmup.copyFrom(warmupRows);

            // The old saved prefixes alone occupied about 1 MiB.
            checkCopyAllocation(() -> matrix.copyFrom(rotated), 128 * 1024);

            for (int i = 0; i < height; i++) {
                final int source = (i + height - 1) % height;
                assertEquals(source * width, matrix.get(i, 0));
                assertEquals((source + 1) * width - 1, matrix.get(i, width - 1));
            }
        }

        @ParameterizedTest
        @CsvSource({ "32768, 1, 1, 0", "32768, 7, -3, 2", "32768, 17, 8192, 1", "12, 16391, -8, 3" })
        void rotationsUseBoundedSpaceEvenWithSeveralCycles(final int height, final int width, final int distance, final int column) {
            final int offset = 2;
            final IntMatrix matrix = IntMatrix.range(0, (height + offset) * width).reshape(height + offset, width);
            final int[][] rows = matrix.unsafeBackingArray();
            final int[][] rotated = Arrays.copyOfRange(rows, offset, rows.length);
            Collections.rotate(Arrays.asList(rotated), distance);

            // Both an index of all 32K rows and a scratch row for 16K columns exceed this budget.
            checkCopyAllocation(() -> matrix.copyFrom(offset, column, rotated), 56 * 1024);

            for (int i = 0; i < rows.length; i++) {
                assertSame(rows[i], matrix.rowView(i));
                final int originalRow = offset + Math.floorMod(i - offset - distance, height);
                for (int j = 0; j < width; j++) {
                    final int expected = i < offset || j < column ? i * width + j : originalRow * width + j - column;
                    assertEquals(expected, matrix.get(i, j));
                }
            }
        }

        @Test
        @SuppressWarnings("deprecation")
        void rotationWithNarrowDestinationFailsInEncounterOrder() {
            final Number[][] rows = { new Number[17], new Integer[17], new Number[17] };
            rows[0][0] = 1;
            rows[1][0] = 2;
            rows[2][0] = 3;
            rows[2][1] = 4.5;
            final Matrix<Number> matrix = new Matrix<>(rows);
            final Number[][] rotated = { rows[1], rows[2], rows[0] };

            assertThrows(ArrayStoreException.class, () -> matrix.copyFrom(rotated));
            assertArrayEquals(new Number[] { 2, 3, 3 }, matrix.columnCopy(0));
            assertArrayEquals(new Number[] { null, null, 4.5 }, matrix.columnCopy(1));
        }

        @ParameterizedTest
        @CsvSource({ "2, 0", "2, 3", "5, 8193", "19, 1", "19, 32768" })
        void wideCyclesUseBoundedScratchAndPreserveUnreadPrefixes(final int height, final int column) {
            final int width = 131_101;
            final IntMatrix matrix = IntMatrix.empty().resize(height + 1, width);
            final int[][] rows = matrix.unsafeBackingArray();
            final int[][] sources = Arrays.copyOfRange(rows, 1, rows.length);
            for (int i = 0; i < height; i++) {
                final int[] row = sources[i];
                for (int j = 0; j < width; j++) {
                    row[j] = i * width + j;
                }
            }

            // Two rows form a swap. Longer windows have a separate cycle and a fixed row.
            Collections.swap(Arrays.asList(sources), 0, 1);
            if (height > 2) {
                Collections.rotate(Arrays.asList(sources).subList(2, height - 1), 1);
            }

            final int[][] expected = Arrays.stream(rows).map(int[]::clone).toArray(int[][]::new);
            for (int i = 0; i < height; i++) {
                System.arraycopy(sources[i], 0, expected[i + 1], column, width - column);
            }

            // Load the identity index before measuring the copy, including under coverage instrumentation.
            IntMatrix.wrap(new int[height][1]);

            // Even the shortest copied prefix takes over 384 KiB. The scratch space should
            // stay bounded no matter how wide the matrix or how far right the rows shift.
            checkCopyAllocation(() -> matrix.copyFrom(1, column, sources), 128 * 1024);

            for (int i = 0; i < rows.length; i++) {
                assertArrayEquals(expected[i], matrix.rowView(i));
                assertSame(rows[i], matrix.rowView(i));
            }
        }

        @Test
        @SuppressWarnings("deprecation")
        void wideReferenceSwapsKeepRuntimeTypesAndOriginalCellReferences() {
            final int width = 80_003;
            final int column = 7;
            final Number[][] rows = { new Integer[width], new Integer[width], new Double[width], new Double[width] };
            for (int i = 0; i < width; i++) {
                rows[0][i] = i;
                rows[1][i] = -i;
                rows[2][i] = i + 0.5;
                rows[3][i] = -i - 0.5;
            }
            final Number[][] original = Arrays.stream(rows).map(Number[]::clone).toArray(Number[][]::new);
            final Matrix<Number> matrix = new Matrix<>(rows);
            final Number[][] source = { rows[1], rows[0], rows[3], rows[2] };
            checkCopyAllocation(() -> matrix.copyFrom(0, column, source), 128 * 1024);

            for (int i = 0; i < rows.length; i++) {
                assertSame(rows[i], matrix.rowView(i));
                for (int j = 0; j < width; j++) {
                    assertSame(j < column ? original[i][j] : original[i ^ 1][j - column], matrix.get(i, j));
                }
            }
        }

        @Test
        @SuppressWarnings("deprecation")
        void cyclesInDifferentRuntimeRowTypesCanUseSameScratchSpace() {
            final Number[][] rows = { new Integer[32], new Integer[32], new Double[32], new Double[32], new Double[32] };
            for (int i = 0; i < rows.length; i++) {
                Arrays.fill(rows[i], i < 2 ? (Number) Integer.valueOf(i) : Double.valueOf(i + 0.25));
            }
            final Matrix<Number> matrix = new Matrix<>(rows);
            matrix.copyFrom(0, 1, new Number[][] { rows[1], rows[0], rows[3], rows[2], rows[4] });
            assertArrayEquals(new Number[] { 1, 0, 3.25, 2.25, 4.25 }, matrix.columnCopy(1));
            assertArrayEquals(new Number[] { 0, 1, 2.25, 3.25, 4.25 }, matrix.columnCopy(0));
        }

        @Test
        @SuppressWarnings("deprecation")
        void covariantRowsThatCanRejectWriteStillFailInRowMajorOrder() {
            final Number[][] rows = { new Number[32], new Integer[32], new Number[32], new Double[32] };
            rows[0][0] = 10;
            rows[1][0] = 20;
            rows[2][0] = 30;
            rows[2][1] = 31.5;
            rows[3][0] = 40.5;
            final Matrix<Number> matrix = new Matrix<>(rows);
            assertThrows(ArrayStoreException.class, () -> matrix.copyFrom(new Number[][] { rows[3], rows[2], rows[0], rows[1] }));
            assertArrayEquals(new Number[] { 40.5, 30, 30, 40.5 }, matrix.columnCopy(0));
            assertArrayEquals(new Number[] { null, null, 31.5, null }, matrix.columnCopy(1));
        }
    }
}
