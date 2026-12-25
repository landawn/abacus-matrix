package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.stream.BaseStream;
import com.landawn.abacus.util.stream.ByteIteratorEx;
import com.landawn.abacus.util.stream.ByteStream;
import com.landawn.abacus.util.stream.CharIteratorEx;
import com.landawn.abacus.util.stream.CharStream;
import com.landawn.abacus.util.stream.DoubleIteratorEx;
import com.landawn.abacus.util.stream.DoubleStream;
import com.landawn.abacus.util.stream.FloatIteratorEx;
import com.landawn.abacus.util.stream.FloatStream;
import com.landawn.abacus.util.stream.IntIteratorEx;
import com.landawn.abacus.util.stream.IntStream;
import com.landawn.abacus.util.stream.IteratorEx;
import com.landawn.abacus.util.stream.LongIteratorEx;
import com.landawn.abacus.util.stream.LongStream;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.ShortIteratorEx;
import com.landawn.abacus.util.stream.ShortStream;
import com.landawn.abacus.util.stream.Stream;

/** Shared stream and iterator contracts intentionally exercised across matrix implementations. */
class MatrixIteratorContractTest extends MatrixTestSupport {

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

    private static com.sun.management.ThreadMXBean allocationBeanOrNull() {
        final java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();

        if (bean instanceof com.sun.management.ThreadMXBean sun && sun.isThreadAllocatedMemorySupported() && sun.isThreadAllocatedMemoryEnabled()) {
            return sun;
        }

        return null;
    }

    private static long allocatedBytes(final com.sun.management.ThreadMXBean threads, final Runnable action) {
        final long before = threads.getCurrentThreadAllocatedBytes();
        action.run();
        return threads.getCurrentThreadAllocatedBytes() - before;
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

            if (!seen.add(value)) {
                continue;
            }

            if (value instanceof Object[] arr) {
                for (final Object element : arr) {
                    if (element != null) {
                        pending.add(element);
                    }
                }
                continue;
            }

            if (!value.getClass().getName().startsWith("com.landawn.")) {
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

    @Nested
    class GappedWindows {

        static java.util.stream.Stream<Arguments> matrices() {
            final var ints = IntMatrix.wrap(new int[][] { { 1, 2, 3, 4, 5, 6 }, { 7, 8, 9, 10, 11, 12 }, { 13, 14, 15, 16, 17, 18 }, { 19, 20, 21, 22, 23, 24 },
                    { 25, 26, 27, 28, 29, 30 } });
            final var bytes = ByteMatrix.wrap(new byte[][] { { 1, 2, 3, 4, 5, 6 }, { 7, 8, 9, 10, 11, 12 }, { 13, 14, 15, 16, 17, 18 },
                    { 19, 20, 21, 22, 23, 24 }, { 25, 26, 27, 28, 29, 30 } });
            final var chars = CharMatrix.wrap(
                    new char[][] { "abcdef".toCharArray(), "ghijkl".toCharArray(), "mnopqr".toCharArray(), "stuvwx".toCharArray(), "yzABCD".toCharArray() });
            final var shorts = ShortMatrix.wrap(new short[][] { { 1, 2, 3, 4, 5, 6 }, { 7, 8, 9, 10, 11, 12 }, { 13, 14, 15, 16, 17, 18 },
                    { 19, 20, 21, 22, 23, 24 }, { 25, 26, 27, 28, 29, 30 } });
            final var booleans = BooleanMatrix.wrap(new boolean[][] { { true, true, false, false, true, false }, { false, false, false, true, true, false },
                    { false, false, false, false, true, true }, { false, true, true, false, true, true }, { true, false, false, true, false, true } });
            return java.util.stream.Stream.of(Arguments.of("byte", bytes), Arguments.of("short", shorts), Arguments.of("char", chars),
                    Arguments.of("int", ints), Arguments.of("long", ints.toLongMatrix()), Arguments.of("float", ints.toFloatMatrix()),
                    Arguments.of("double", ints.toDoubleMatrix()), Arguments.of("boolean", booleans), Arguments.of("object", ints.boxed()));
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
            assertGroupedWindows(() -> matrix.resize(5, 0).rowPoints(), Collections.nCopies(5, List.of()));
            assertGroupedWindows(() -> matrix.resize(0, 6).columnPoints(), Collections.nCopies(6, List.of()));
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
    }

    @Nested
    class PointIterators {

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

        private static void checkPoints(final Stream<Point> stream, final int skip, final Point next, final Point last, final int tail) {
            try (stream) {
                final ObjIteratorEx<Point> iterator = matrixIterator(stream);
                iterator.next();
                iterator.advance(skip);
                assertThrows(ArrayStoreException.class, () -> iterator.toArray(new String[0]));
                assertEquals(next, iterator.next());
                final Point[] rest = iterator.toArray(new Point[0]);
                assertEquals(tail, rest.length);
                assertEquals(last, rest[tail - 1]);
                iterator.advance(Long.MAX_VALUE);
                assertFalse(iterator.hasNext());
                // No points remain to reject, so even a String[] can receive the null terminator.
                final String[] empty = { "old", "untouched" };
                assertSame(empty, iterator.toArray(empty));
                assertNull(empty[0]);
                assertEquals("untouched", empty[1]);
                assertThrows(NoSuchElementException.class, iterator::next);
            }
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
        void outerPointIteratorsAdvanceAndMaterializeRemainingGroups() {
            final var matrix = IntMatrix.empty().resize(3, 3);
            assertPointGroupArray(matrix::rowPoints, List.of(Point.of(2, 0), Point.of(2, 1), Point.of(2, 2)));
            assertPointGroupArray(matrix::columnPoints, List.of(Point.of(0, 2), Point.of(1, 2), Point.of(2, 2)));
            assertPointGroupArray(() -> matrix.resize(3, 0).rowPoints(), List.of());
            assertPointGroupArray(() -> matrix.resize(0, 3).columnPoints(), List.of());
        }

        @Test
        void pointRangesSupportMixedReadsSkipsAndFailedArrayStores() {
            final IntMatrix matrix = IntMatrix.wrap(new int[4][5]);
            checkPoints(matrix.rowMajorPoints(1, 4), 5, Point.of(2, 1), Point.of(3, 4), 8);
            checkPoints(matrix.columnMajorPoints(1, 5), 4, Point.of(1, 2), Point.of(3, 4), 10);
            checkPoints(matrix.mainDiagonalPoints(), 1, Point.of(2, 2), Point.of(3, 3), 1);
            checkPoints(matrix.antiDiagonalPoints(), 1, Point.of(2, 2), Point.of(3, 1), 1);

            try (var stream = matrix.columnMajorPoints(2, 4)) {
                final ObjIteratorEx<Point> iterator = matrixIterator(stream);
                iterator.advance(5);
                assertEquals(List.of(Point.of(1, 3), Point.of(2, 3), Point.of(3, 3)), iterator.toList());
                assertEquals(0L, iterator.count());
            }
        }
    }

    @Nested
    class TypedDestinationAndAliasedReads {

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
        void booleanIteratorsValidateBeforeConsumptionAndAllowEmptyNarrowDestinations() {
            final BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] { { true, false }, { false, true } });
            final List<Supplier<Stream<Boolean>>> streams = List.of(matrix::mainDiagonalStream, matrix::antiDiagonalStream, matrix::rowMajorStream,
                    matrix::columnMajorStream, () -> matrix.columnStreams().findFirst().orElseThrow());
            final Boolean[][] expected = { { true }, { false }, { false, false, true }, { false, false, true }, { false } };

            for (int i = 0; i < streams.size(); i++) {
                try (Stream<Boolean> stream = streams.get(i).get()) {
                    final ObjIteratorEx<Boolean> iterator = matrixIterator(stream);
                    assertThrows(NullPointerException.class, () -> iterator.toArray((Boolean[]) null));
                    assertThrows(ArrayStoreException.class, () -> iterator.toArray(new String[0]));
                    iterator.advance(1);
                    final Boolean[] remaining = iterator.toArray(new Boolean[0]);
                    assertArrayEquals(expected[i], remaining);
                    assertFalse(iterator.hasNext());
                    final String[] empty = { "before", "tail" };
                    assertSame(empty, iterator.toArray(empty));
                    assertArrayEquals(new String[] { null, "tail" }, empty);
                    assertEquals(List.of(), iterator.toList());
                }
            }
        }

        @Test
        void columnMajorArrayCanReuseAnyLiveRowAfterPartialReads() {
            for (final int rows : new int[] { 1, 2, 3 }) {
                final int columns = 9;
                final Integer[][] data = new Integer[rows][columns];
                for (int r = 0; r < rows; r++) {
                    for (int c = 0; c < columns; c++) {
                        data[r][c] = 10 * r + c;
                    }
                }

                for (int from = 0; from <= columns - 3; from++) {
                    for (int r = 0; r < rows; r++) {
                        for (int skip = 0; skip <= rows * 3; skip++) {
                            final Matrix<Integer> matrix = Matrix.copyOf(Integer.class, data);
                            final Integer[] expected = data[r].clone();
                            final int length = rows * 3 - skip;
                            for (int k = 0; k < length; k++) {
                                expected[k] = data[(skip + k) % rows][from + (skip + k) / rows];
                            }
                            if (length < columns) {
                                expected[length] = null;
                            }

                            try (var stream = matrix.columnMajorStream(from, from + 3)) {
                                final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                                iterator.advance(skip);
                                final Integer[] destination = matrix.rowView(r);
                                assertSame(destination, iterator.toArray(destination));
                                assertArrayEquals(expected, destination);
                                assertFalse(iterator.hasNext());
                            }
                        }
                    }
                }
            }
        }

        @Test
        void columnMajorOverlapOnlyBuffersVisitedPartOfOneRow() {
            if (!(ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean threads) || !threads.isThreadAllocatedMemorySupported()
                    || !threads.isThreadAllocatedMemoryEnabled()) {
                return;
            }

            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[8][65536]);
            final Integer[] row = matrix.rowView(0);
            try (var warmup = matrix.columnMajorStream(0, 8192)) {
                matrixIterator(warmup).toArray(row);
            }
            try (var stream = matrix.columnMajorStream(0, 8192)) {
                final ObjIteratorEx<Integer> iterator = matrixIterator(stream);

                // With either 4- or 8-byte references, one row slice fits comfortably within 128 KiB.
                // Buffering the whole 65536-cell result would require at least 256 KiB.
                final long before = threads.getCurrentThreadAllocatedBytes();
                iterator.toArray(row);
                final long allocated = threads.getCurrentThreadAllocatedBytes() - before;
                assertTrue(allocated < 131072, "Allocated " + allocated + " bytes");
            }
        }

        @Test
        @SuppressWarnings("deprecation")
        void failedColumnMajorStoreLeavesRejectedValueAtCursor() {
            final Number[][] data = { new Integer[] { 1, 2, 3, 4 }, { 5, 6.5, 7, 8 } };
            final Matrix<Number> matrix = new Matrix<>(data);
            try (var stream = matrix.columnMajorStream(0, 2)) {
                final ObjIteratorEx<Number> iterator = matrixIterator(stream);

                assertThrows(ArrayStoreException.class, () -> iterator.toArray(matrix.rowView(0)));
                assertArrayEquals(new Integer[] { 1, 5, 2, 4 }, data[0]);
                assertEquals(6.5, iterator.next());
                assertFalse(iterator.hasNext());
            }
        }

        @Test
        @SuppressWarnings("deprecation") // Covariant backing rows can reject individual stores.
        void resumingAfterFailedAliasedColumnMajorCopyReadsLiveRow() {
            final Number[][] data = { { 1, 2.5, 3, 4 }, new Integer[] { 5, 6, 7, 8 } };
            final Matrix<Number> matrix = new Matrix<>(data);
            try (Stream<Number> stream = matrix.columnMajorStream(0, 2)) {
                final ObjIteratorEx<Number> iterator = matrixIterator(stream);
                assertThrows(ArrayStoreException.class, () -> iterator.toArray(matrix.rowView(1)));
                assertArrayEquals(new Integer[] { 1, 5, 7, 8 }, data[1]);
                // Resume at the failed store. The temporary copy protects only that call,
                // so the next value comes from column 1 as changed by the successful prefix.
                assertEquals(List.of(2.5, 5), iterator.toList());
            }
        }

        @Test
        void streamIteratorsToArrayAndToListHandleAliasingUndersizedTargetAndArrayStoreException() {
            final Matrix<Object> m = Matrix.wrap(Object.class, new Object[][] { { "a", "b", "c" }, { "d", "e", "f" }, { "g", "h", "i" } });

            // Destination array aliases a backing row in mainDiagonal / antiDiagonal / rowMajor / columnMajor / columnStreams.
            final Object[] diagTarget = m.rowView(0);
            final Object[] diagOut = m.mainDiagonalStream().iterator().toArray(diagTarget);
            assertSame(diagTarget, diagOut);
            assertArrayEquals(new Object[] { "a", "e", "i" }, diagOut);

            final Matrix<Object> m2 = Matrix.wrap(Object.class, new Object[][] { { "a", "b", "c" }, { "d", "e", "f" }, { "g", "h", "i" } });
            final Object[] antiTarget = m2.rowView(0);
            final Object[] antiOut = m2.antiDiagonalStream().iterator().toArray(antiTarget);
            assertSame(antiTarget, antiOut);
            assertArrayEquals(new Object[] { "c", "e", "g" }, antiOut);

            final Matrix<Object> m3 = Matrix.wrap(Object.class, new Object[][] { { "a", "b", "c" }, { "d", "e", "f" }, { "g", "h", "i" } });
            final Object[] colTarget = m3.rowView(0);
            final Object[] colOut = m3.columnStreams(1, 2).iterator().next().iterator().toArray(colTarget);
            assertSame(colTarget, colOut);
            assertArrayEquals(new Object[] { "b", "e", "h" }, colOut);

            // Partial consumption preserved on ArrayStoreException in rowMajorStream.toArray(String[]).
            final Matrix<Object> mixed = Matrix.wrap(Object.class, new Object[][] { { "a", "b" }, { 42, "d" } });
            final ObjIteratorEx<Object> it = (ObjIteratorEx<Object>) mixed.rowMajorStream().iterator();
            assertThrows(ArrayStoreException.class, () -> it.toArray(new String[0]));
            assertEquals(42, it.next());
            assertEquals("d", it.next());
            assertFalse(it.hasNext());

            // BooleanMatrix toArray with undersized target allocates exact component type without copying caller garbage.
            final BooleanMatrix bm = BooleanMatrix.wrap(new boolean[][] { { true, false }, { false, true } });
            assertArrayEquals(new Boolean[] { true, true }, bm.mainDiagonalStream().toArray(Boolean[]::new));
            assertArrayEquals(new Boolean[] { false, false }, bm.antiDiagonalStream().toArray(Boolean[]::new));
            assertEquals(2, bm.rowStreams().toList().size());
            assertEquals(2, bm.columnStreams().toList().size());
            assertEquals(3, BooleanMatrix.empty().resize(0, 3).columnStreams().toList().size());
            assertEquals(3, IntMatrix.empty().resize(0, 3).columnStreams().toList().size());
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        void rowStreamsAndColumnStreamsToArrayPreserveCursorOnArrayStoreExceptionAcrossAllNineMatrices() {
            final List<AbstractMatrix<?, ?, ?, ?, ?>> matrices = List.of(BooleanMatrix.wrap(new boolean[][] { { true, false }, { false, true } }),
                    ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } }), CharMatrix.wrap(new char[][] { { 'a', 'b' }, { 'c', 'd' } }),
                    ShortMatrix.wrap(new short[][] { { 10, 20 }, { 30, 40 } }), IntMatrix.wrap(new int[][] { { 100, 200 }, { 300, 400 } }),
                    LongMatrix.wrap(new long[][] { { 1000L, 2000L }, { 3000L, 4000L } }), FloatMatrix.wrap(new float[][] { { 1.5f, 2.5f }, { 3.5f, 4.5f } }),
                    DoubleMatrix.wrap(new double[][] { { 1.25, 2.25 }, { 3.25, 4.25 } }),
                    Matrix.wrap(String.class, new String[][] { { "p", "q" }, { "r", "s" } }));

            for (final AbstractMatrix<?, ?, ?, ?, ?> m : matrices) {
                final String name = m.getClass().getSimpleName();

                for (final Supplier<Stream<?>> streamSupplier : List.<Supplier<Stream<?>>> of(() -> (Stream) m.rowStreams(),
                        () -> (Stream) m.columnStreams())) {
                    final ObjIteratorEx<Object> it = (ObjIteratorEx<Object>) streamSupplier.get().iterator();

                    // Null target throws NullPointerException without consuming elements.
                    assertThrows(NullPointerException.class, () -> it.toArray((Object[]) null), name);
                    assertTrue(it.hasNext(), name);

                    // Incompatible target types (both undersized and sufficient) throw ArrayStoreException without advancing cursor.
                    assertThrows(ArrayStoreException.class, () -> it.toArray(new String[0]), name);
                    assertThrows(ArrayStoreException.class, () -> it.toArray(new String[3]), name);

                    // Both elements must still remain: consume one with next(), then materialize remaining 1 into an oversized Object[].
                    assertNotNull(it.next(), name);
                    final Object[] oversized = { "keep0", "sentinel1", "keep2" };
                    final Object[] out = it.toArray(oversized);
                    assertSame(oversized, out, name);
                    assertNotNull(out[0], name);
                    assertNull(out[1], name + " null terminator");
                    assertEquals("keep2", out[2], name);
                    assertFalse(it.hasNext(), name);

                    // Undersized non-empty target allocates fresh array without failing or losing elements.
                    final ObjIteratorEx<Object> it2 = (ObjIteratorEx<Object>) streamSupplier.get().iterator();
                    final Object[] undersized = { "garbage" };
                    final Object[] allocated = it2.toArray(undersized);
                    assertNotSame(undersized, allocated, name);
                    assertEquals(2, allocated.length, name);
                    assertNotNull(allocated[0], name);
                    assertNotNull(allocated[1], name);
                    assertFalse(it2.hasNext(), name);

                    // toList() after partial consumption materializes only the remaining element and exhausts the iterator.
                    final ObjIteratorEx<Object> it3 = (ObjIteratorEx<Object>) streamSupplier.get().iterator();
                    assertNotNull(it3.next(), name);
                    assertEquals(1, it3.toList().size(), name);
                    assertFalse(it3.hasNext(), name);
                }
            }
        }

        @Test
        @SuppressWarnings("unchecked")
        void rowAndColumnStreamToArrayFailFastBeforeAllocatingOnIncompatibleTargetAcrossAllNineTypes() {
            final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();
            final IntMatrix tall = IntMatrix.wrap(new int[50_000][1]);
            final ObjIteratorEx<IntStream> it = (ObjIteratorEx<IntStream>) tall.rowStreams().iterator();

            if (threads != null) {
                // Warm up exception and lambda paths before measuring.
                final ObjIteratorEx<IntStream> warmup = (ObjIteratorEx<IntStream>) IntMatrix.wrap(new int[2][1]).rowStreams().iterator();
                incompatibleArrayCheck(warmup).run();
                final long alloc = allocatedBytes(threads, incompatibleArrayCheck(it));
                assertTrue(alloc < 32_768, "rowStreams.toArray allocated too much before ArrayStoreException: " + alloc);
            } else {
                assertThrows(ArrayStoreException.class, () -> it.toArray(new String[0]));
            }
            assertEquals(50_000L, it.count());

            // The same fail-fast check for rowStreams (50,000 x 1) and columnStreams (1 x 50,000) of all nine matrix types: an
            // incompatible destination throws before a 50,000-element array is allocated, and consumes nothing.
            final Object[][] cases = { //
                    { "boolean", (Supplier<Stream<?>>) () -> BooleanMatrix.wrap(new boolean[50_000][1]).rowStreams(),
                            (Supplier<Stream<?>>) () -> BooleanMatrix.wrap(new boolean[1][50_000]).columnStreams() },
                    { "byte", (Supplier<Stream<?>>) () -> ByteMatrix.wrap(new byte[50_000][1]).rowStreams(),
                            (Supplier<Stream<?>>) () -> ByteMatrix.wrap(new byte[1][50_000]).columnStreams() },
                    { "char", (Supplier<Stream<?>>) () -> CharMatrix.wrap(new char[50_000][1]).rowStreams(),
                            (Supplier<Stream<?>>) () -> CharMatrix.wrap(new char[1][50_000]).columnStreams() },
                    { "short", (Supplier<Stream<?>>) () -> ShortMatrix.wrap(new short[50_000][1]).rowStreams(),
                            (Supplier<Stream<?>>) () -> ShortMatrix.wrap(new short[1][50_000]).columnStreams() },
                    { "int", (Supplier<Stream<?>>) () -> IntMatrix.wrap(new int[50_000][1]).rowStreams(),
                            (Supplier<Stream<?>>) () -> IntMatrix.wrap(new int[1][50_000]).columnStreams() },
                    { "long", (Supplier<Stream<?>>) () -> LongMatrix.wrap(new long[50_000][1]).rowStreams(),
                            (Supplier<Stream<?>>) () -> LongMatrix.wrap(new long[1][50_000]).columnStreams() },
                    { "float", (Supplier<Stream<?>>) () -> FloatMatrix.wrap(new float[50_000][1]).rowStreams(),
                            (Supplier<Stream<?>>) () -> FloatMatrix.wrap(new float[1][50_000]).columnStreams() },
                    { "double", (Supplier<Stream<?>>) () -> DoubleMatrix.wrap(new double[50_000][1]).rowStreams(),
                            (Supplier<Stream<?>>) () -> DoubleMatrix.wrap(new double[1][50_000]).columnStreams() },
                    { "Matrix", (Supplier<Stream<?>>) () -> Matrix.wrap(new Integer[50_000][1]).rowStreams(),
                            (Supplier<Stream<?>>) () -> Matrix.wrap(new Integer[1][50_000]).columnStreams() } };

            for (final Object[] c : cases) {
                for (int side = 1; side <= 2; side++) {
                    final String label = c[0] + (side == 1 ? " rowStreams" : " columnStreams");
                    final Supplier<Stream<?>> streams = (Supplier<Stream<?>>) c[side];
                    final ObjIteratorEx<?> warm = (ObjIteratorEx<?>) streams.get().iterator();
                    incompatibleArrayCheck(warm).run();
                    final ObjIteratorEx<?> target = (ObjIteratorEx<?>) streams.get().iterator();

                    if (threads != null) {
                        final long alloc = allocatedBytes(threads, incompatibleArrayCheck(target));
                        assertTrue(alloc < 32_768, label + ".toArray allocated too much before ArrayStoreException: " + alloc);
                    } else {
                        assertThrows(ArrayStoreException.class, () -> target.toArray(new String[0]), label);
                    }

                    assertEquals(50_000L, target.count(), label + " consumed elements before throwing");
                }
            }

            // Also verify concrete subclass array acceptance (probing first element rather than rejecting subclasses).
            final IntStream sample = IntMatrix.wrap(new int[][] { { 1 } }).rowStreams().findFirst().orElseThrow();
            final IntStream[] typedSubArray = (IntStream[]) Array.newInstance(sample.getClass(), 0);
            final IntStream[] out = IntMatrix.wrap(new int[][] { { 1 }, { 2 } }).rowStreams().iterator().toArray(typedSubArray);
            assertEquals(2, out.length);
            assertArrayEquals(new int[] { 1 }, out[0].toArray());
            assertArrayEquals(new int[] { 2 }, out[1].toArray());
        }

        // Warm the same lambda call site on a separate iterator. Linking a different assertion
        // lambda inside the measurement can itself exceed the allocation budget.
        private static Runnable incompatibleArrayCheck(final ObjIteratorEx<?> iterator) {
            return () -> assertThrows(ArrayStoreException.class, () -> iterator.toArray(new String[0]));
        }
    }

    @Nested
    class PrimitiveAndObjectLineReads {

        private static void assertShortReads(final ShortStream source, final List<Short> expected) {
            try (source) {
                final var it = source.iterator();
                for (final short value : expected) {
                    assertEquals(value, it.nextShort());
                }
                assertFalse(it.hasNext());
                assertThrows(NoSuchElementException.class, it::nextShort);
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

        @Test
        void bulkObjectTraversalRetainsRestOfPartlyConsumedRow() {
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

        @ParameterizedTest
        @ValueSource(ints = { 16, 23, 24, 25 })
        void narrowRowListsRemainDetachedAndGrowableAfterPartialIteration(final int width) {
            final Matrix<Integer> matrix = Matrix.empty(Integer.class).resize(4, width);
            matrix.updateAll((i, j) -> j == 3 ? null : i * width + j);
            final List<Integer> full = matrix.flatten();
            try (Stream<Integer> stream = matrix.rowMajorStream()) {
                final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                iterator.advance(2);
                final List<Integer> suffix = iterator.toList();
                assertEquals(full.subList(2, full.size()), suffix);
                suffix.add(-1);
                full.add(-2);
                matrix.fill(0);
                assertEquals(2, suffix.get(0));
                assertEquals(2, full.get(2));
            }
        }

        @Test
        void shortIteratorsReachEndThroughIndividualReads() {
            final var shorts = ShortMatrix.wrap(new short[][] { { 1, 2 }, { 3, 4 } });
            assertShortReads(shorts.mainDiagonalStream(), List.of((short) 1, (short) 4));
            assertShortReads(shorts.antiDiagonalStream(), List.of((short) 2, (short) 3));
            assertShortReads(shorts.columnMajorStream(), List.of((short) 1, (short) 3, (short) 2, (short) 4));
        }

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

        @Test
        void partialRowThenCompleteRowsRespectRangeAndIeeeValues() {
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

        @Test
        void exhaustedPrimitiveStreamIteratorsReleaseBackingStorageAndEmptyRowColStreamsDoNotRetainMatrix() throws Exception {
            final BooleanMatrix bm = BooleanMatrix.wrap(new boolean[][] { { true, false }, { false, true } });
            final ByteMatrix by = ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } });
            final CharMatrix cm = CharMatrix.wrap(new char[][] { { 'a', 'b' }, { 'c', 'd' } });
            final ShortMatrix sm = ShortMatrix.wrap(new short[][] { { 1, 2 }, { 3, 4 } });
            final IntMatrix im = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final LongMatrix lm = LongMatrix.wrap(new long[][] { { 1, 2 }, { 3, 4 } });
            final FloatMatrix fm = FloatMatrix.wrap(new float[][] { { 1, 2 }, { 3, 4 } });
            final DoubleMatrix dm = DoubleMatrix.wrap(new double[][] { { 1, 2 }, { 3, 4 } });

            // Exhaust via toArray / toList / next and verify that neither the matrix, nor its backing array (the real one, m.a:
            // unsafeBackingArray() returns a fresh clone that no iterator could hold), nor a backing row is retained. Each
            // iterator used to read its factory parameter in a field initializer, so javac kept the array in a hidden
            // val$backingRows field even after the iterator cleared its own reference.
            final ObjIteratorEx<Boolean> bmIt = (ObjIteratorEx<Boolean>) bm.rowMajorStream().iterator();
            bmIt.toList();
            assertFalse(retains(bmIt, bm));
            assertFalse(retains(bmIt, bm.a));
            assertFalse(retains(bmIt, bm.rowView(0)));

            final ByteIteratorEx byIt = (ByteIteratorEx) by.columnMajorStream().iterator();
            byIt.toArray();
            assertFalse(retains(byIt, by));
            assertFalse(retains(byIt, by.a));
            assertFalse(retains(byIt, by.rowView(0)));

            final CharIteratorEx cmIt = (CharIteratorEx) cm.mainDiagonalStream().iterator();
            cmIt.count();
            assertFalse(retains(cmIt, cm));
            assertFalse(retains(cmIt, cm.a));
            assertFalse(retains(cmIt, cm.rowView(0)));

            final ShortIteratorEx smIt = (ShortIteratorEx) sm.antiDiagonalStream().iterator();
            smIt.advance(10);
            assertFalse(retains(smIt, sm));
            assertFalse(retains(smIt, sm.a));
            assertFalse(retains(smIt, sm.rowView(0)));

            final IntIteratorEx imIt = (IntIteratorEx) im.rowMajorStream().iterator();
            while (imIt.hasNext()) {
                imIt.nextInt();
            }
            assertFalse(retains(imIt, im));
            assertFalse(retains(imIt, im.a));
            assertFalse(retains(imIt, im.rowView(0)));

            final LongIteratorEx lmIt = (LongIteratorEx) lm.columnMajorStream().iterator();
            lmIt.toArray();
            assertFalse(retains(lmIt, lm));
            assertFalse(retains(lmIt, lm.a));
            assertFalse(retains(lmIt, lm.rowView(0)));

            final FloatIteratorEx fmIt = (FloatIteratorEx) fm.rowMajorStream().iterator();
            fmIt.toArray();
            assertFalse(retains(fmIt, fm));
            assertFalse(retains(fmIt, fm.a));
            assertFalse(retains(fmIt, fm.rowView(0)));

            final DoubleIteratorEx dmIt = (DoubleIteratorEx) dm.columnMajorStream().iterator();
            dmIt.toArray();
            assertFalse(retains(dmIt, dm));
            assertFalse(retains(dmIt, dm.a));
            assertFalse(retains(dmIt, dm.rowView(0)));

            // Degenerate N x 0 rowStreams and 0 x N columnStreams must not retain the matrix even BEFORE consumption.
            final IntMatrix nx0 = IntMatrix.wrap(new int[10][0]);
            final IntMatrix zeroXn = IntMatrix.empty().resize(0, 10);
            final Stream<IntStream> nx0Rows = nx0.rowStreams();
            final Stream<IntStream> zeroXnCols = zeroXn.columnStreams();
            assertFalse(retains(nx0Rows, nx0));
            assertFalse(retains(nx0Rows, nx0.a));
            assertFalse(retains(zeroXnCols, zeroXn));
            assertFalse(retains(zeroXnCols, zeroXn.a));
            assertEquals(10L, nx0Rows.count());
            assertEquals(10L, zeroXnCols.count());
        }

        /**
         * Every stream iterator of the eight primitive classes must hold its backing rows only in the field it clears on
         * exhaustion. An anonymous iterator that reads a factory parameter anywhere in its body (even in a field initializer)
         * makes javac keep a hidden {@code final val$...} copy of it, which no later {@code rows = null} can release.
         */
        @Test
        void primitiveStreamIteratorClassesCaptureNoBackingArrayInASyntheticField() throws Exception {
            final IntMatrix ints = IntMatrix.empty().resize(2, 3);
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : List.<AbstractMatrix<?, ?, ?, ?, ?>> of(ints, ints.toLongMatrix(), ints.toFloatMatrix(),
                    ints.toDoubleMatrix(), BooleanMatrix.empty().resize(2, 3), ByteMatrix.empty().resize(2, 3), CharMatrix.empty().resize(2, 3),
                    ShortMatrix.empty().resize(2, 3))) {
                // Inspect the actual iterators. The two diagonals and individual columns now share the same implementation.
                for (final Object source : List.of(matrix.mainDiagonalStream(), matrix.antiDiagonalStream(), matrix.rowMajorStream(),
                        matrix.columnMajorStream(), ((Stream<?>) matrix.columnStreams()).first().get())) {
                    try (var stream = (BaseStream<?, ?, ?, ?, ?, ?, ?, ?>) source) {
                        final Iterator<?> iterator = matrixIterator(stream);
                        for (final Field field : iterator.getClass().getDeclaredFields()) {
                            assertFalse(field.isSynthetic() && field.getType().isArray() && field.getType().getComponentType().isArray(),
                                    iterator.getClass().getName() + " captures the backing rows in synthetic field " + field.getName());
                        }
                        assertTrue(retains(iterator, matrix.a));
                        iterator.forEachRemaining(value -> {
                        });
                        assertFalse(retains(iterator, matrix.a));
                        assertFalse(retains(iterator, matrix.rowView(0)));
                    }
                }
            }
        }

        @Test
        void resizingConcreteStreamArraysCreatesEachGroupOnlyOnce() {
            final AtomicInteger created = new AtomicInteger();
            final int[][] data = { { 1, 2 }, { 3, 4 } };
            try (Stream<IntStream> stream = IndexedStreamIterator.stream(data, 0, data.length, (rows, index) -> {
                created.incrementAndGet();
                return IntStream.of(rows[index]);
            });
                 IntStream sample = IntStream.of(data[0])) {
                final ObjIteratorEx<IntStream> iterator = matrixIterator(stream);
                final IntStream[] target = (IntStream[]) Array.newInstance(sample.getClass(), 0);
                final IntStream[] groups = iterator.toArray(target);
                assertEquals(data.length, created.get());
                assertSame(target.getClass(), groups.getClass());
                assertArrayEquals(data[0], groups[0].toArray());
                assertArrayEquals(data[1], groups[1].toArray());
            }
        }

        @Test
        void groupedStreamsReleaseBackingDataOnEveryExhaustionPath() throws Exception {
            final IntMatrix ints = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : List.<AbstractMatrix<?, ?, ?, ?, ?>> of(ints, ints.boxed(), ints.toLongMatrix(),
                    ints.toFloatMatrix(), ints.toDoubleMatrix(), BooleanMatrix.empty().resize(3, 3), ByteMatrix.empty().resize(3, 3),
                    CharMatrix.empty().resize(3, 3), ShortMatrix.empty().resize(3, 3))) {
                for (int path = 0; path < 5; path++) {
                    for (final Object group : List.of(matrix.rowStreams(1, 3), matrix.columnStreams(1, 3))) {
                        try (Stream<?> stream = (Stream<?>) group) {
                            final ObjIteratorEx<?> iterator = matrixIterator(stream);
                            assertFalse(retains(iterator, matrix));
                            iterator.next();
                            assertTrue(retains(iterator, matrix.a));
                            switch (path) {
                                case 0 -> iterator.next();
                                case 1 -> iterator.advance(Long.MAX_VALUE);
                                case 2 -> assertEquals(1, iterator.count());
                                case 3 -> assertEquals(1, iterator.toList().size());
                                case 4 -> {
                                    assertThrows(ArrayStoreException.class, () -> iterator.toArray(new String[0]));
                                    assertEquals(1, iterator.toArray(new Object[0]).length);
                                }
                            }
                            assertFalse(iterator.hasNext());
                            assertFalse(retains(iterator, matrix.a));
                            assertFalse(retains(iterator, matrix.rowView(0)));
                        }
                    }
                }
            }
        }
    }

    @Nested
    class OversizedStreams {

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

        @Test
        void bothOrdersCountMoreThanIntMaxAndRejectOversizedArraysAndPrimitiveLists() {
            final int columns = 1 << 15;
            final BooleanMatrix booleans = BooleanMatrix.wrapResult(repeat(new boolean[columns]), columns);
            check(booleans, Stream::toList);
            check(booleans, stream -> stream.toArray(Boolean[]::new));
            check(ByteMatrix.wrapResult(repeat(new byte[columns]), columns), ByteStream::toByteList);
            check(CharMatrix.wrapResult(repeat(new char[columns]), columns), CharStream::toCharList);
            check(ShortMatrix.wrapResult(repeat(new short[columns]), columns), ShortStream::toShortList);
            check(IntMatrix.wrapResult(repeat(new int[columns]), columns), IntStream::toIntList);
            check(LongMatrix.wrapResult(repeat(new long[columns]), columns), LongStream::toLongList);
            check(FloatMatrix.wrapResult(repeat(new float[columns]), columns), FloatStream::toFloatList);
            check(DoubleMatrix.wrapResult(repeat(new double[columns]), columns), DoubleStream::toDoubleList);
        }

        @Test
        void oversizedReferenceStreamsRejectArraysAndListsWithoutConsumingIterator() {
            final Integer[] row = new Integer[1 << 15];
            row[row.length - 2] = 7;
            row[row.length - 1] = 9;
            final Matrix<Integer> matrix = Matrix.newResult(repeat(row), Integer.class, row.length);
            check(matrix, Stream::toList);
            check(matrix, stream -> stream.toArray(Integer[]::new));

            // After rejecting an oversized result, the cursor can still skip to the last two cells.
            try (Stream<Integer> rows = matrix.rowMajorStream();
                 Stream<Integer> columns = matrix.columnMajorStream()) {
                checkReferenceTail(matrixIterator(rows), new Integer[] { 7, 9 });
                checkReferenceTail(matrixIterator(columns), new Integer[] { 9, 9 });
            }
        }

        @Test
        void oversizedPointStreamsRejectArraysAndLists() {
            final int columns = 1 << 15;
            final BooleanMatrix matrix = BooleanMatrix.wrapResult(repeat(new boolean[columns]), columns);
            final List<Supplier<Stream<Point>>> streams = List.of(matrix::rowMajorPoints, () -> matrix.rowMajorPoints(0, matrix.rowCount()),
                    matrix::columnMajorPoints, () -> matrix.columnMajorPoints(0, columns));

            for (final Supplier<Stream<Point>> points : streams) {
                assertEquals(1L << 31, points.get().count());
                assertThrows(IllegalStateException.class, () -> points.get().toArray());
                assertThrows(IllegalStateException.class, () -> points.get().toArray(Point[]::new));
                assertThrows(IllegalStateException.class, () -> points.get().toList());
            }
        }
    }
}
