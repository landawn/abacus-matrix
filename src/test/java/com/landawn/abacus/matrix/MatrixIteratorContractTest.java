package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.stream.BaseStream;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

class MatrixIteratorContractTest extends MatrixTestSupport {

    private static java.util.stream.Stream<Arguments> matrices() {
        final var ints = IntMatrix.wrap(new int[][] { { 1, 2, 3, 4, 5, 6 }, { 7, 8, 9, 10, 11, 12 }, { 13, 14, 15, 16, 17, 18 }, { 19, 20, 21, 22, 23, 24 },
                { 25, 26, 27, 28, 29, 30 } });
        final var bytes = ByteMatrix.wrap(new byte[][] { { 1, 2, 3, 4, 5, 6 }, { 7, 8, 9, 10, 11, 12 }, { 13, 14, 15, 16, 17, 18 }, { 19, 20, 21, 22, 23, 24 },
                { 25, 26, 27, 28, 29, 30 } });
        final var chars = CharMatrix
                .wrap(new char[][] { "abcdef".toCharArray(), "ghijkl".toCharArray(), "mnopqr".toCharArray(), "stuvwx".toCharArray(), "yzABCD".toCharArray() });
        final var shorts = ShortMatrix.wrap(new short[][] { { 1, 2, 3, 4, 5, 6 }, { 7, 8, 9, 10, 11, 12 }, { 13, 14, 15, 16, 17, 18 },
                { 19, 20, 21, 22, 23, 24 }, { 25, 26, 27, 28, 29, 30 } });
        final var booleans = BooleanMatrix.wrap(new boolean[][] { { true, true, false, false, true, false }, { false, false, false, true, true, false },
                { false, false, false, false, true, true }, { false, true, true, false, true, true }, { true, false, false, true, false, true } });
        return java.util.stream.Stream.of(Arguments.of("byte", bytes), Arguments.of("short", shorts), Arguments.of("char", chars), Arguments.of("int", ints),
                Arguments.of("long", ints.toLongMatrix()), Arguments.of("float", ints.toFloatMatrix()), Arguments.of("double", ints.toDoubleMatrix()),
                Arguments.of("boolean", booleans), Arguments.of("object", ints.boxed()));
    }

    @ParameterizedTest(name = "{0}: grouped streams retain encounter order across gaps")
    @MethodSource("matrices")
    void gappedWindowsOnGroupedStreams(final String kind, final AbstractMatrix<?, ?, ?, ?, ?> matrix) {
        final List<List<?>> rows = new ArrayList<>();
        final List<List<?>> columns = new ArrayList<>();
        for (int row = 0; row < matrix.rowCount(); row++) {
            rows.add(boxedRow(matrix.rowCopy(row)));
        }
        for (int column = 0; column < matrix.columnCount(); column++) {
            columns.add(boxedRow(matrix.columnCopy(column)));
        }

        assertGroupedWindows(() -> (Stream<?>) matrix.rowStreams(), rows);
        assertGroupedWindows(() -> (Stream<?>) matrix.columnStreams(), columns);
    }

    @Test
    void gappedWindowsOnPointStreamsAndEmptyInnerStreams() {
        final var matrix = IntMatrix.empty().resize(5, 6);
        final List<List<Point>> rows = new ArrayList<>();
        final List<List<Point>> columns = new ArrayList<>();
        for (int row = 0; row < 5; row++) {
            final List<Point> points = new ArrayList<>();
            for (int column = 0; column < 6; column++) {
                points.add(Point.of(row, column));
            }
            rows.add(points);
        }
        for (int column = 0; column < 6; column++) {
            final List<Point> points = new ArrayList<>();
            for (int row = 0; row < 5; row++) {
                points.add(Point.of(row, column));
            }
            columns.add(points);
        }

        assertGroupedWindows(matrix::rowPoints, rows);
        assertGroupedWindows(matrix::columnPoints, columns);
        assertGroupedWindows(() -> matrix.resize(5, 0).rowPoints(), java.util.Collections.nCopies(5, List.of()));
        assertGroupedWindows(() -> matrix.resize(0, 6).columnPoints(), java.util.Collections.nCopies(6, List.of()));
        assertWindows(matrix::rowMajorPoints, rows.stream().flatMap(List::stream).toList());
        assertWindows(matrix::columnMajorPoints, columns.stream().flatMap(List::stream).toList());
        assertWindows(matrix::mainDiagonalPoints, List.of(Point.of(0, 0), Point.of(1, 1), Point.of(2, 2), Point.of(3, 3), Point.of(4, 4)));
        assertWindows(matrix::antiDiagonalPoints, List.of(Point.of(0, 5), Point.of(1, 4), Point.of(2, 3), Point.of(3, 2), Point.of(4, 1)));
        assertZeroGap(() -> Matrices.mapIndices(5, 6, Point::of, false), 30);
    }

    @Test
    void gappedWindowsOnObjectAndBooleanCellStreams() {
        final var numbers = Matrix
                .wrap(new Integer[][] { { 0, 1, 2, 3, 4 }, { 5, 6, 7, 8, 9 }, { 10, 11, 12, 13, 14 }, { 15, 16, 17, 18, 19 }, { 20, 21, 22, 23, 24 } });
        assertWindows(numbers::mainDiagonalStream, List.of(0, 6, 12, 18, 24));
        assertWindows(numbers::antiDiagonalStream, List.of(4, 8, 12, 16, 20));
        assertWindows(numbers::rowMajorStream, java.util.stream.IntStream.range(0, 25).boxed().toList());
        assertWindows(numbers::columnMajorStream, java.util.stream.IntStream.range(0, 25).map(i -> 5 * (i % 5) + i / 5).boxed().toList());
        assertWindows(() -> numbers.columnStreams(1, 2).first().get(), List.of(1, 6, 11, 16, 21));

        final var booleans = BooleanMatrix.wrap(new boolean[][] { { true, false, false, false, false }, { false, true, false, false, false },
                { false, false, true, false, false }, { false, false, false, true, false }, { false, false, false, false, true } });
        final List<Boolean> identity = java.util.stream.IntStream.range(0, 25).mapToObj(i -> i % 6 == 0).toList();
        assertWindows(booleans::mainDiagonalStream, List.of(true, true, true, true, true));
        assertWindows(booleans::antiDiagonalStream, List.of(false, false, true, false, false));
        assertWindows(booleans::rowMajorStream, identity);
        assertWindows(booleans::columnMajorStream, identity);
        assertWindows(() -> booleans.columnStreams(1, 2).first().get(), List.of(false, true, false, false, false));
    }

    @Test
    void pointIteratorsMaterializeRemainingPointsIntoTypedArrays() {
        final var matrix = IntMatrix.empty().resize(3, 4);
        assertPointArray(matrix::mainDiagonalPoints, Point.of(1, 1), Point.of(2, 2));
        assertPointArray(matrix::antiDiagonalPoints, Point.of(1, 2), Point.of(2, 1));
        assertPointArray(() -> matrix.rowMajorPoints(1, 2), Point.of(1, 1), Point.of(1, 2), Point.of(1, 3));
        assertPointArray(() -> matrix.columnMajorPoints(1, 2), Point.of(1, 1), Point.of(2, 1));
    }

    @Test
    void outerPointIteratorsAdvanceAndMaterializeTheRemainingGroups() {
        final var matrix = IntMatrix.empty().resize(3, 3);
        assertPointGroupArray(matrix::rowPoints, List.of(Point.of(2, 0), Point.of(2, 1), Point.of(2, 2)));
        assertPointGroupArray(matrix::columnPoints, List.of(Point.of(0, 2), Point.of(1, 2), Point.of(2, 2)));
        assertPointGroupArray(() -> matrix.resize(3, 0).rowPoints(), List.of());
        assertPointGroupArray(() -> matrix.resize(0, 3).columnPoints(), List.of());
    }

    @Test
    void diagonalAndColumnIteratorsHonorTypedDestinationArrayContracts() {
        final var booleans = BooleanMatrix.wrap(new boolean[][] { { true, false }, { false, true } });
        assertDestination(booleans::mainDiagonalStream, true, true);
        assertDestination(booleans::antiDiagonalStream, false, false);
        assertDestination(() -> booleans.columnStreams(0, 1).first().get(), true, false);

        final var objects = Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } });
        assertDestination(objects::mainDiagonalStream, 1, 4);
        assertDestination(objects::antiDiagonalStream, 2, 3);
        assertDestination(() -> objects.columnStreams(0, 1).first().get(), 1, 3);
    }

    @Test
    void bulkObjectTraversalRetainsTheRestOfAPartlyConsumedRow() {
        final Integer[][] values = new Integer[2][16];
        final List<Integer> expected = new ArrayList<>();
        for (int i = 0; i < 32; i++) {
            values[i / 16][i % 16] = i;
            expected.add(i);
        }
        final var objects = Matrix.wrap(values);
        assertEquals(expected, objects.flatten());
        try (var stream = objects.rowMajorStream()) {
            final var it = stream.iterator();
            assertEquals(0, it.next());
            assertEquals(expected.subList(1, 32), it.toList());
            assertFalse(it.hasNext());
        }
    }

    @Test
    void shortIteratorsReachTheEndThroughIndividualReads() {
        final var shorts = ShortMatrix.wrap(new short[][] { { 1, 2 }, { 3, 4 } });
        assertShortReads(shorts.mainDiagonalStream(), List.of((short) 1, (short) 4));
        assertShortReads(shorts.antiDiagonalStream(), List.of((short) 2, (short) 3));
        assertShortReads(shorts.columnMajorStream(), List.of((short) 1, (short) 3, (short) 2, (short) 4));
    }

    private static void assertShortReads(final com.landawn.abacus.util.stream.ShortStream source, final List<Short> expected) {
        try (source) {
            final var it = source.iterator();
            for (final short value : expected) {
                assertEquals(value, it.nextShort());
            }
            assertFalse(it.hasNext());
            assertThrows(NoSuchElementException.class, it::nextShort);
        }
    }

    private static List<?> boxedRow(final Object array) {
        final List<Object> values = new ArrayList<>(Array.getLength(array));
        for (int i = 0; i < Array.getLength(array); i++) {
            values.add(Array.get(array, i));
        }
        return values;
    }

    private static List<?> readGroup(final Object group) {
        try (var stream = (BaseStream<?, ?, ?, ?, ?, ?, ?, ?>) group) {
            final List<Object> values = new ArrayList<>();
            stream.iterator().forEachRemaining(values::add);
            return values;
        }
    }

    private static void assertGroupedWindows(final Supplier<? extends Stream<?>> source, final List<? extends List<?>> values) {
        assertZeroGap(source, values.size());
        final List<List<?>> actual = new ArrayList<>();
        source.get().forEachPair(3, (first, second) -> {
            actual.add(readGroup(first));
            actual.add(readGroup(second));
        });
        assertEquals(List.of(values.get(0), values.get(1), values.get(3), values.get(4)), actual);
        actual.clear();
        source.get().forEachPair(8, (first, second) -> {
            actual.add(readGroup(first));
            actual.add(readGroup(second));
        });
        assertEquals(values.subList(0, 2), actual);
    }

    private static <T> void assertWindows(final Supplier<? extends Stream<T>> source, final List<T> expected) {
        assertZeroGap(source, expected.size());
        for (final int increment : new int[] { 3, expected.size() + 1 }) {
            final List<List<T>> windows = new ArrayList<>();
            for (int i = 0; i < expected.size(); i += increment) {
                windows.add(Arrays.asList(expected.get(i), i + 1 < expected.size() ? expected.get(i + 1) : null));
            }
            final List<List<T>> actual = new ArrayList<>();
            source.get().forEachPair(increment, (first, second) -> actual.add(Arrays.asList(first, second)));
            assertEquals(windows, actual, "increment " + increment);
        }
    }

    private static void assertZeroGap(final Supplier<? extends Stream<?>> source, final long size) {
        // The dependency exposes this cursor hook to stream stages. A zero gap should neither report EOF nor consume an item.
        try (var stream = source.get()) {
            final var it = stream.iterator();
            final var advanceReportingEnd = ObjIteratorEx.class.getDeclaredMethod("advanceReportingEnd", long.class);
            advanceReportingEnd.setAccessible(true);
            assertEquals(false, advanceReportingEnd.invoke(it, 0L));
            assertEquals(size, it.count());
        } catch (final ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static void assertPointArray(final Supplier<Stream<Point>> source, final Point... expected) {
        try (var stream = source.get()) {
            final var it = (ObjIteratorEx<Point>) stream.iterator();
            it.advance(0);
            it.advance(1);
            assertThrows(NullPointerException.class, () -> it.toArray((Point[]) null));
            assertArrayEquals(expected, it.toArray(new Point[0]));
            assertFalse(it.hasNext());
            assertThrows(NoSuchElementException.class, it::next);
        }
        try (var stream = source.get()) {
            final var it = (ObjIteratorEx<Point>) stream.iterator();
            it.advance(1);
            final Point[] destination = new Point[expected.length + 2];
            final Point sentinel = Point.of(20, 20);
            Arrays.fill(destination, sentinel);
            assertSame(destination, it.toArray(destination));
            final Point[] result = Arrays.copyOf(expected, destination.length);
            result[result.length - 1] = sentinel;
            assertArrayEquals(result, destination);
        }
    }

    private static void assertPointGroupArray(final Supplier<Stream<Stream<Point>>> source, final List<Point> expected) {
        try (var stream = source.get()) {
            final var it = (ObjIteratorEx<Stream<Point>>) stream.iterator();
            it.advance(0);
            it.advance(2);
            final Object[] destination = { "sentinel", "sentinel", "sentinel" };
            assertSame(destination, it.toArray(destination));
            assertEquals(expected, readGroup(destination[0]));
            assertArrayEquals(new Object[] { destination[0], null, "sentinel" }, destination);
            assertThrows(NoSuchElementException.class, it::next);
        }
        try (var stream = source.get()) {
            final var it = (ObjIteratorEx<Stream<Point>>) stream.iterator();
            it.advance(Long.MAX_VALUE);
            it.advance(1);
            assertFalse(it.hasNext());
        }
    }

    private static void assertDestination(final Supplier<? extends Stream<?>> source, final Object first, final Object second) {
        try (var stream = source.get()) {
            final var it = stream.iterator();
            assertThrows(NullPointerException.class, () -> it.toArray((Object[]) null));
            assertThrows(ArrayStoreException.class, () -> it.toArray(new String[2]));
            final Object[] destination = { "sentinel", "sentinel", "sentinel", "sentinel" };
            assertSame(destination, it.toArray(destination));
            assertArrayEquals(new Object[] { first, second, null, "sentinel" }, destination);
            assertFalse(it.hasNext());
        }
    }
}
