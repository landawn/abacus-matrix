package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Random;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.landawn.abacus.util.DoubleIterator;
import com.landawn.abacus.util.FloatIterator;
import com.landawn.abacus.util.IntIterator;
import com.landawn.abacus.util.LongIterator;
import com.landawn.abacus.util.ObjIterator;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.stream.DoubleIteratorEx;
import com.landawn.abacus.util.stream.DoubleStream;
import com.landawn.abacus.util.stream.FloatIteratorEx;
import com.landawn.abacus.util.stream.FloatStream;
import com.landawn.abacus.util.stream.IntIteratorEx;
import com.landawn.abacus.util.stream.IntStream;
import com.landawn.abacus.util.stream.LongIteratorEx;
import com.landawn.abacus.util.stream.LongStream;
import com.landawn.abacus.util.stream.Stream;

/** Shared traversal and execution contracts intentionally exercised across matrix implementations. */
class MatrixTraversalContractTest extends MatrixTestSupport {

    @Nested
    class NumericCursors {

        private static List<AbstractMatrix<?, ?, ?, ?, ?>> matrices(final int rows, final int columns) {
            final IntMatrix ints = new IntMatrix(new int[rows][columns], columns);
            for (int i = 0; i < rows; i++) {
                for (int j = 0; j < columns; j++) {
                    ints.set(i, j, i * columns + j + 1);
                }
            }
            return List.of(ints, ints.toLongMatrix(), ints.toFloatMatrix(), ints.toDoubleMatrix());
        }

        private static void setCell(final AbstractMatrix<?, ?, ?, ?, ?> matrix, final int row, final int column, final int value) {
            Array.setInt(matrix.rowView(row), column, value);
        }

        private static Object iterator(final Object stream) {
            if (stream instanceof IntStream s) {
                return s.iterator();
            }
            if (stream instanceof LongStream s) {
                return s.iterator();
            }
            if (stream instanceof FloatStream s) {
                return s.iterator();
            }
            if (stream instanceof DoubleStream s) {
                return s.iterator();
            }
            throw new AssertionError(stream.getClass());
        }

        private static double next(final Object iterator) {
            return ((Number) ((Iterator<?>) iterator).next()).doubleValue();
        }

        private static void advance(final Object iterator, final long count) {
            if (iterator instanceof IntIteratorEx i) {
                i.advance(count);
            } else if (iterator instanceof LongIteratorEx i) {
                i.advance(count);
            } else if (iterator instanceof FloatIteratorEx i) {
                i.advance(count);
            } else if (iterator instanceof DoubleIteratorEx i) {
                i.advance(count);
            } else {
                throw new AssertionError(iterator.getClass());
            }
        }

        private static Object toArray(final Object iterator) {
            if (iterator instanceof IntIterator i) {
                return i.toArray();
            }
            if (iterator instanceof LongIterator i) {
                return i.toArray();
            }
            if (iterator instanceof FloatIterator i) {
                return i.toArray();
            }
            if (iterator instanceof DoubleIterator i) {
                return i.toArray();
            }
            throw new AssertionError(iterator.getClass());
        }

        private static Object toListArray(final Object iterator) {
            if (iterator instanceof IntIterator i) {
                return i.toList().toArray();
            }
            if (iterator instanceof LongIterator i) {
                return i.toList().toArray();
            }
            if (iterator instanceof FloatIterator i) {
                return i.toList().toArray();
            }
            if (iterator instanceof DoubleIterator i) {
                return i.toList().toArray();
            }
            throw new AssertionError(iterator.getClass());
        }

        private static void assertValues(final double[] expected, final Object actual) {
            assertEquals(expected.length, Array.getLength(actual));
            for (int i = 0; i < expected.length; i++) {
                assertEquals(expected[i], ((Number) Array.get(actual, i)).doubleValue(), "element " + i);
            }
        }

        private static void assertExhausted(final Object iterator) {
            assertFalse(((Iterator<?>) iterator).hasNext());
            assertValues(new double[0], toArray(iterator));
            assertValues(new double[0], toListArray(iterator));
            assertThrows(NoSuchElementException.class, () -> ((Iterator<?>) iterator).next());
        }

        private static void assertCountExhausts(final LongIterator iterator, final long expected) {
            assertEquals(expected, iterator.count());
            assertFalse(iterator.hasNext());
        }

        private static void assertCountExhausts(final ObjIterator<?> iterator, final long expected) {
            assertEquals(expected, iterator.count());
            assertFalse(iterator.hasNext());
        }

        @Test
        public void testIteratorCountConsumesTheRemainingElementsAndToArrayStillWorks() {
            final LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertCountExhausts(matrix.mainDiagonalStream().iterator(), 2);
            assertCountExhausts(matrix.antiDiagonalStream().iterator(), 2);
            assertCountExhausts(matrix.rowMajorStream().iterator(), 6);
            assertCountExhausts(matrix.columnMajorStream().iterator(), 6);
            assertCountExhausts(matrix.rowStreams().iterator(), 2);
            assertCountExhausts(matrix.columnStreams().iterator(), 3);

            final LongIterator remaining = matrix.rowMajorStream().iterator();
            assertEquals(1L, remaining.nextLong());
            assertArrayEquals(new long[] { 2, 3, 4, 5, 6 }, remaining.toArray());

            final FloatIterator floatIterator = FloatMatrix.wrap(new float[][] { { 1, 2 } }).rowMajorStream().iterator();
            assertEquals(2L, floatIterator.count());
            assertFalse(floatIterator.hasNext());

            final DoubleIterator doubleIterator = DoubleMatrix.wrap(new double[][] { { 1, 2 } }).rowMajorStream().iterator();
            assertEquals(2L, doubleIterator.count());
            assertFalse(doubleIterator.hasNext());
        }

        @Test
        public void testDiagonalMaterializationUsesOnlyRemainingLiveCellsAndExhaustsIterators() {
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : matrices(4, 3)) {
                final Object main = iterator(matrix.mainDiagonalStream());
                assertEquals(1d, next(main));
                advance(main, 1);
                setCell(matrix, 2, 2, 19);
                assertValues(new double[] { 19 }, toArray(main));
                assertExhausted(main);

                final Object anti = iterator(matrix.antiDiagonalStream());
                assertEquals(3d, next(anti));
                advance(anti, 1);
                setCell(matrix, 2, 0, 17);
                assertValues(new double[] { 17 }, toListArray(anti));
                assertExhausted(anti);
            }
        }

        @Test
        public void testColumnMaterializationObservesLaterRowReorderingAndCellChanges() {
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : matrices(4, 3)) {
                final Object column = iterator(((Stream<?>) matrix.columnStreams(1, 2)).iterator().next());
                assertEquals(2d, next(column));
                advance(column, 1);
                setCell(matrix, 1, 1, 15);
                matrix.flipVerticallyInPlace();
                assertValues(new double[] { 15, 2 }, toArray(column));
                assertExhausted(column);

                final Object remainingColumn = iterator(((Stream<?>) matrix.columnStreams(2, 3)).iterator().next());
                advance(remainingColumn, 2);
                assertValues(new double[] { 6, 3 }, toListArray(remainingColumn));
                assertExhausted(remainingColumn);
            }
        }

        @Test
        public void testRowAndColumnMajorListsRespectPartiallyConsumedCursors() {
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : matrices(4, 3)) {
                final Object rows = iterator(matrix.rowMajorStream(1, 4));
                advance(rows, 0);
                advance(rows, -1);
                assertEquals(4d, next(rows));
                advance(rows, 3);
                setCell(matrix, 2, 1, 18);
                assertValues(new double[] { 18, 9, 10, 11, 12 }, toListArray(rows));
                assertExhausted(rows);

                final Object columns = iterator(matrix.columnMajorStream(1, 3));
                assertEquals(2d, next(columns));
                advance(columns, 4);
                setCell(matrix, 1, 2, 16);
                assertValues(new double[] { 16, 9, 12 }, toListArray(columns));
                assertExhausted(columns);

                final Object skipped = iterator(matrix.mainDiagonalStream());
                advance(skipped, Long.MAX_VALUE);
                assertExhausted(skipped);
            }
        }

        @Test
        public void testEmptyRangesValidateBoundsAndPreserveStreamsOfEmptyRowsOrColumns() {
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : matrices(4, 3)) {
                assertExhausted(iterator(matrix.rowMajorStream(1, 1)));
                assertExhausted(iterator(matrix.columnMajorStream(2, 2)));
                assertEquals(0L, ((Stream<?>) matrix.rowStreams(4, 4)).count());
                assertEquals(0L, ((Stream<?>) matrix.columnStreams(3, 3)).count());
                assertThrows(IndexOutOfBoundsException.class, () -> matrix.rowMajorStream(-1, -1));
                assertThrows(IndexOutOfBoundsException.class, () -> matrix.columnMajorStream(4, 4));
                assertThrows(IndexOutOfBoundsException.class, () -> matrix.rowStreams(5, 5));
                assertThrows(IndexOutOfBoundsException.class, () -> matrix.columnStreams(-1, -1));
            }
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : matrices(3, 0)) {
                final List<?> rows = ((Stream<?>) matrix.rowStreams()).toList();
                assertEquals(3, rows.size());
                for (final Object row : rows) {
                    assertExhausted(iterator(row));
                }
                assertExhausted(iterator(matrix.mainDiagonalStream()));
                assertExhausted(iterator(matrix.antiDiagonalStream()));
            }
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : matrices(0, 3)) {
                final List<?> columns = ((Stream<?>) matrix.columnStreams()).toList();
                assertEquals(3, columns.size());
                for (final Object column : columns) {
                    assertExhausted(iterator(column));
                }
                assertExhausted(iterator(matrix.mainDiagonalStream()));
                assertExhausted(iterator(matrix.antiDiagonalStream()));
            }
        }
    }

    @Nested
    class AdjacencyTraversal {

        @Test
        void singleRowAndColumnHaveNoDiagonalNeighbors() {
            final IntMatrix row = IntMatrix.wrap(new int[3]);
            final IntMatrix column = row.transpose();
            final List<Point> horizontal = List.of(Point.of(0, 2), Point.of(0, 0));
            final List<Point> vertical = List.of(Point.of(0, 0), Point.of(2, 0));
            assertEquals(horizontal, row.adjacent8Points(0, 1).toList());
            assertEquals(horizontal, row.adjacent4Points(0, 1).toList());
            assertEquals(vertical, column.adjacent8Points(1, 0).toList());
            assertEquals(vertical, column.adjacent4Points(1, 0).toList());
            assertEquals(List.of(Point.of(0, 1)), row.adjacent8Points(0, 0).toList());
            assertEquals(List.of(Point.of(1, 0)), column.adjacent8Points(2, 0).toList());
            assertTrue(IntMatrix.wrap(new int[1]).adjacent8Points(0, 0).toList().isEmpty());
            assertThrows(IndexOutOfBoundsException.class, () -> IntMatrix.empty().adjacent8Points(0, 0));
        }
    }

    @Nested
    class SequentialVsParallelExecution {

        private static final int[][] SHAPES = { { 0, 0 }, { 0, 3 }, { 3, 0 }, { 1, 1 }, { 1, 4 }, { 4, 1 }, { 3, 5 }, { 5, 3 } };

        @SuppressWarnings("unchecked")
        private static <T> T under(final ParallelMode mode, final Supplier<T> supplier) {
            final Object[] result = new Object[1];
            Matrices.runWithParallelMode(mode, () -> result[0] = supplier.get());
            return (T) result[0];
        }

        private static void assertSequentialMatchesParallel(final String label, final Supplier<?> operation) {
            assertEquals(under(ParallelMode.FORCE_ON, operation), under(ParallelMode.FORCE_OFF, operation), label);
        }

        @Test
        void elementwiseOperationsMatchParallelResultsForEveryVariantAndShape() {
            for (final int[] shape : SHAPES) {
                final int r = shape[0];
                final int c = shape[1];
                final String s = r + "x" + c;
                final IntMatrix im = IntMatrix.random(r, c, new Random(r * 31L + c));
                final IntMatrix im2 = IntMatrix.random(r, c, new Random(r * 37L + c));
                final IntMatrix im3 = IntMatrix.random(r, c, new Random(r * 41L + c));
                final LongMatrix lm = im.toLongMatrix();
                final FloatMatrix fm = im.toFloatMatrix();
                final DoubleMatrix dm = im.toDoubleMatrix();
                final ShortMatrix sm = im.mapToObj(x -> (short) x, Short.class).mapToShort(x -> x);
                final ByteMatrix bm = im.mapToObj(x -> (byte) x, Byte.class).mapToByte(x -> x);
                final CharMatrix cm = im.mapToObj(x -> (char) x, Character.class).mapToChar(x -> x);
                final BooleanMatrix zm = im.mapToObj(x -> (x & 1) == 0, Boolean.class).mapToBoolean(x -> x);
                final Matrix<String> om = im.mapToObj(x -> "s" + (x & 15), String.class);

                assertSequentialMatchesParallel(s + " int map", () -> im.map(x -> x ^ 0x5a5a));
                assertSequentialMatchesParallel(s + " int mapToLong", () -> im.mapToLong(x -> (long) x * 3));
                assertSequentialMatchesParallel(s + " int mapToDouble", () -> im.mapToDouble(x -> x / 7.0));
                assertSequentialMatchesParallel(s + " int mapToObj", () -> im.mapToObj(x -> "v" + (x & 7), String.class));
                assertSequentialMatchesParallel(s + " int zipWith", () -> im.zipWith(im2, (x, y) -> x - y));
                assertSequentialMatchesParallel(s + " int zipWith3", () -> im.zipWith(im2, im3, (x, y, z) -> x + y * z));
                assertSequentialMatchesParallel(s + " long",
                        () -> List.of(lm.map(x -> x * 7), lm.zipWith(lm, (x, y) -> x ^ y), lm.zipWith(lm, lm, (x, y, z) -> x + y - z),
                                lm.mapToInt(x -> (int) (x >> 3)), lm.mapToDouble(x -> x * 0.5), lm.mapToObj(x -> x % 3, Long.class)));
                assertSequentialMatchesParallel(s + " float",
                        () -> List.of(fm.map(x -> x / 3), fm.zipWith(fm, (x, y) -> x * y), fm.zipWith(fm, fm, (x, y, z) -> x - y + z),
                                fm.mapToInt(x -> (int) x >> 2), fm.mapToLong(x -> (long) x), fm.mapToDouble(x -> x * 2.0),
                                fm.mapToObj(x -> x > 0, Boolean.class)));
                assertSequentialMatchesParallel(s + " double",
                        () -> List.of(dm.map(x -> x / 3), dm.zipWith(dm, (x, y) -> x * y), dm.zipWith(dm, dm, (x, y, z) -> x - y + z),
                                dm.mapToInt(x -> (int) x >> 2), dm.mapToLong(x -> (long) x), dm.mapToObj(x -> x > 0, Boolean.class)));
                assertSequentialMatchesParallel(s + " short", () -> List.of(sm.map(x -> (short) (x * 3)), sm.zipWith(sm, (x, y) -> (short) (x - y)),
                        sm.zipWith(sm, sm, (x, y, z) -> (short) (x ^ y ^ z)), sm.mapToObj(x -> x, Short.class)));
                assertSequentialMatchesParallel(s + " byte", () -> List.of(bm.map(x -> (byte) (x * 3)), bm.zipWith(bm, (x, y) -> (byte) (x - y)),
                        bm.zipWith(bm, bm, (x, y, z) -> (byte) (x ^ y ^ z)), bm.mapToObj(x -> x, Byte.class)));
                assertSequentialMatchesParallel(s + " char", () -> List.of(cm.map(x -> (char) (x + 1)), cm.zipWith(cm, (x, y) -> (char) (x ^ y)),
                        cm.zipWith(cm, cm, (x, y, z) -> (char) (x + y + z)), cm.mapToObj(x -> (int) x, Integer.class)));
                assertSequentialMatchesParallel(s + " boolean", () -> List.of(zm.map(x -> !x), zm.zipWith(zm, (x, y) -> x ^ y),
                        zm.zipWith(zm, zm, (x, y, z) -> x && y || z), zm.mapToObj(x -> x ? 1 : 0, Integer.class)));
                assertSequentialMatchesParallel(s + " object",
                        () -> List.of(om.map(x -> x + "!", String.class), om.zipWith(om, (x, y) -> x + y, String.class),
                                om.zipWith(om, om, (x, y, z) -> x + y + z, String.class), om.mapToInt(String::length), om.mapToLong(String::hashCode),
                                om.mapToDouble(x -> x.length() / 2.0), om.mapToFloat(x -> x.length()), om.mapToBoolean(x -> x.endsWith("1")),
                                om.mapToByte(x -> (byte) x.length()), om.mapToShort(x -> (short) x.charAt(1)), om.mapToChar(x -> x.charAt(1))));
                assertSequentialMatchesParallel(s + " Matrices zips",
                        () -> List.of(Matrices.zip(List.of(im, im2, im3, im), (x, y) -> x * 31 + y), Matrices.zip(List.of(lm, lm, lm), (x, y) -> x * 3 - y),
                                Matrices.zip(List.of(dm, dm, dm), (x, y) -> x * 0.5 + y), Matrices.zip(List.of(bm, bm, bm), (x, y) -> (byte) (x * 3 + y)),
                                Matrices.zip(List.of(om, om, om), (x, y) -> x + y, String.class), Matrices.zipToInt(bm, bm, (x, y) -> x * y),
                                Matrices.zipToInt(bm, bm, bm, (x, y, z) -> x * y + z), Matrices.zipToLong(im, im2, (x, y) -> (long) x * y),
                                Matrices.zipToLong(im, im2, im3, (x, y, z) -> (long) x * y - z), Matrices.zipToDouble(im, im2, (x, y) -> x * 1.5 + y),
                                Matrices.zipToDouble(im, im2, im3, (x, y, z) -> x + y + (double) z), Matrices.zipToDouble(lm, lm, (x, y) -> x / 2.0 + y),
                                Matrices.zipToDouble(lm, lm, lm, (x, y, z) -> x + y * 0.5 + z)));
                assertSequentialMatchesParallel(s + " index updates", () -> {
                    final IntMatrix u = im.copy();
                    u.updateAll((i, j) -> i * 100 + j);
                    u.replaceIf((i, j) -> j == 1, -5);
                    final Matrix<String> uo = om.copy();
                    uo.updateAll((i, j) -> i + ":" + j);
                    uo.replaceIf((i, j) -> i == j, "d");
                    final BooleanMatrix uz = zm.copy();
                    uz.updateAll((i, j) -> (i ^ j) == 1);
                    uz.replaceIf((i, j) -> j == 0, true);
                    final DoubleMatrix ud = dm.copy();
                    ud.updateAll((i, j) -> i / (j + 1.0));
                    ud.replaceIf((i, j) -> i == 0, -0.0);
                    return List.of(u, uo, uz, ud);
                });
            }
        }

        @Test
        void sequentialCallbacksRunInRowMajorOrder() {
            final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final IntMatrix other = IntMatrix.wrap(new int[][] { { 10, 20, 30 }, { 40, 50, 60 } });
            final List<String> expectedPositions = List.of("0,0", "0,1", "0,2", "1,0", "1,1", "1,2");
            final List<Integer> expectedValues = List.of(1, 2, 3, 4, 5, 6);

            final List<String> positions = new ArrayList<>();
            m.copy().updateAll((i, j) -> {
                positions.add(i + "," + j);
                return 0;
            });
            assertEquals(expectedPositions, positions);

            positions.clear();
            m.copy().replaceIf((i, j) -> positions.add(i + "," + j), 0);
            assertEquals(expectedPositions, positions);

            final List<Integer> values = new ArrayList<>();
            m.map(x -> {
                values.add(x);
                return x;
            });
            assertEquals(expectedValues, values);

            values.clear();
            m.zipWith(other, (x, y) -> {
                values.add(x);
                return y;
            });
            assertEquals(expectedValues, values);

            values.clear();
            m.boxed().mapToLong(x -> {
                values.add(x);
                return x;
            });
            assertEquals(expectedValues, values);

            // The collection zip folds each cell's inputs in collection order before moving to the next cell.
            final List<String> folds = new ArrayList<>();
            final IntMatrix zipped = Matrices.zip(List.of(m, other, m), (x, y) -> {
                folds.add(x + "+" + y);
                return x + y;
            });
            assertEquals(List.of("1+10", "11+1", "2+20", "22+2", "3+30", "33+3", "4+40", "44+4", "5+50", "55+5", "6+60", "66+6"), folds);
            assertEquals(IntMatrix.wrap(new int[][] { { 12, 24, 36 }, { 48, 60, 72 } }), zipped);
        }

        @Test
        void sequentialIndexUpdatesKeepRowMajorPrefixWhenCallbackFails() {
            final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            final IllegalStateException failure = assertThrows(IllegalStateException.class, () -> m.updateAll((i, j) -> {
                if (i == 1 && j == 1) {
                    throw new IllegalStateException("stop");
                }
                return 0;
            }));
            assertEquals("stop", failure.getMessage());
            assertEquals(IntMatrix.wrap(new int[][] { { 0, 0, 0 }, { 0, 5, 6 }, { 7, 8, 9 } }), m);

            final Matrix<String> om = Matrix.wrap(String.class, new String[][] { { "a", "b" }, { "c", "d" } });
            assertThrows(IllegalStateException.class, () -> om.replaceIf((i, j) -> {
                if (i == 1) {
                    throw new IllegalStateException();
                }
                return true;
            }, "x"));
            assertEquals(Matrix.wrap(String.class, new String[][] { { "x", "x" }, { "c", "d" } }), om);
        }

        @Test
        void sequentialMapRethrowsCheckedCallbackExceptionsUnwrapped() {
            final DoubleMatrix m = DoubleMatrix.wrap(new double[][] { { 1, 2 }, { 3, 4 } });
            final IOException failure = new IOException("io");
            assertSame(failure, assertThrows(IOException.class, () -> m.map(x -> {
                if (x == 3) {
                    throw failure;
                }
                return x;
            })));
            assertSame(failure, assertThrows(IOException.class, () -> m.zipWith(m, (x, y) -> {
                throw failure;
            })));
        }

        @Test
        @SuppressWarnings({ "deprecation", "unchecked", "rawtypes" })
        void sequentialObjectCollectionZipAcceptsInputsWithDifferentRuntimeRowTypes() {
            // The deprecated overload infers a common element type (Number here), so the inputs keep Integer[] and Long[]
            // rows; the sequential fold buffers them side by side, which a buffer typed by the first input would reject.
            final Matrix<Number> ints = (Matrix) Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Number> longs = (Matrix) Matrix.wrap(Long.class, new Long[][] { { 10L, 20L }, { 30L, 40L } });
            final Supplier<Matrix<Number>> zip = () -> Matrices.zip(List.of(ints, longs, ints), (x, y) -> x.longValue() + y.longValue());

            final Matrix<Number> sequential = under(ParallelMode.FORCE_OFF, zip);
            assertEquals(under(ParallelMode.FORCE_ON, zip), sequential);
            assertEquals(12L, sequential.get(0, 0));
            assertEquals(48L, sequential.get(1, 1));
        }
    }

    @Nested
    class PartialUpdateFailures {

        @Test
        void rectangularDiagonalUpdatesStopAtFailingCellEvenWithParallelModeEnabled() {
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            final IOException failure = new IOException("second diagonal cell");
            final CharMatrix letters = CharMatrix.range('a', 'm').reshape(3, 4);
            assertSame(failure, assertThrows(IOException.class, () -> letters.updateAntiDiagonal(value -> {
                if (value == 'g') {
                    throw failure;
                }
                return Character.toUpperCase(value);
            })));
            assertEquals(CharMatrix.wrap(new char[][] { "abcD".toCharArray(), "efgh".toCharArray(), "ijkl".toCharArray() }), letters);

            final FloatMatrix numbers = FloatMatrix.wrap(new float[][] { { -0.0f, 1, 2 }, { 3, 4, 5 }, { 6, 7, 8 }, { 9, 10, 11 } });
            assertSame(failure, assertThrows(IOException.class, () -> numbers.updateMainDiagonal(value -> {
                if (value == 4) {
                    throw failure;
                }
                return -value;
            })));
            assertEquals(FloatMatrix.wrap(new float[][] { { 0.0f, 1, 2 }, { 3, 4, 5 }, { 6, 7, 8 }, { 9, 10, 11 } }), numbers);
        }

        @Test
        void nullCoordinateResultRetainsOnlyCompletedRowMajorUpdates() {
            final BooleanMatrix flags = BooleanMatrix.wrap(new boolean[2][3]);
            assertThrows(NullPointerException.class, () -> flags.updateAll((i, j) -> i == 1 && j == 1 ? null : Boolean.TRUE));
            assertEquals(BooleanMatrix.wrap(new boolean[][] { { true, true, true }, { true, false, false } }), flags);

            final CharMatrix letters = CharMatrix.range('a', 'g').reshape(2, 3);
            assertThrows(NullPointerException.class, () -> letters.updateAll((i, j) -> i == 1 && j == 0 ? null : Character.valueOf('X')));
            assertEquals(CharMatrix.wrap(new char[][] { "XXX".toCharArray(), "def".toCharArray() }), letters);
        }
    }

    @Nested
    class PrimitiveRandomGeneration {

        @FunctionalInterface
        private interface Factory {
            AbstractMatrix<?, ?, ?, ?, ?> generate(int rows, int columns, RandomGenerator source);
        }

        private static final List<Factory> FACTORIES = List.of(BooleanMatrix::random, ByteMatrix::random, CharMatrix::random, ShortMatrix::random,
                IntMatrix::random, LongMatrix::random, FloatMatrix::random, DoubleMatrix::random);

        @Test
        void consecutiveRowsMatchSeparateCallsOnSameGenerator() {
            for (final Factory factory : FACTORIES) {
                final Random rows = new Random(529L);
                final Random cells = new Random(529L);
                final AbstractMatrix<?, ?, ?, ?, ?> matrix = factory.generate(5, 11, rows);

                for (int i = 0; i < matrix.rowCount(); i++) {
                    final AbstractMatrix<?, ?, ?, ?, ?> single = factory.generate(1, 11, cells);
                    assertTrue(Objects.deepEquals(single.rowView(0), matrix.rowView(i)), matrix.getClass().getSimpleName());
                }

                assertEquals(cells.nextLong(), rows.nextLong(), "Generators must advance by the same amount");
            }
        }

        @Test
        void emptyShapesDoNotDrawAndEmptyRowsAreIndependent() {
            final RandomGenerator source = () -> {
                throw new AssertionError("Unexpected random draw");
            };

            for (final Factory factory : FACTORIES) {
                assertEquals(Integer.MAX_VALUE, factory.generate(0, Integer.MAX_VALUE, source).columnCount());
                final AbstractMatrix<?, ?, ?, ?, ?> matrix = factory.generate(3, 0, source);
                assertEquals(3, matrix.rowCount());
                assertEquals(0, matrix.columnCount());
                assertNotSame(matrix.rowView(0), matrix.rowView(1));
                assertNotSame(matrix.rowView(1), matrix.rowView(2));
            }
        }

        @Test
        void firstDrawFailurePropagatesBeforeAllocatingLaterRows() {
            final IllegalStateException failure = new IllegalStateException("draw failed");
            final RandomGenerator source = () -> {
                throw failure;
            };

            for (final Factory factory : FACTORIES) {
                final Runnable generate = () -> assertSame(failure, assertThrows(IllegalStateException.class, () -> factory.generate(1024, 1024, source)));
                generate.run();

                if (ManagementFactory.getThreadMXBean() instanceof final com.sun.management.ThreadMXBean bean && bean.isThreadAllocatedMemorySupported()
                        && bean.isThreadAllocatedMemoryEnabled()) {
                    final long before = bean.getCurrentThreadAllocatedBytes();
                    generate.run();
                    final long allocated = bean.getCurrentThreadAllocatedBytes() - before;

                    // The row table and first draw need only a few KiB. A full result takes at least one MiB.
                    assertTrue(allocated < 256 * 1024, () -> "Allocated " + allocated + " bytes before the first failed draw");
                }
            }
        }
    }
}
