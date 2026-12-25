package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.NoSuchElementException;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

class IndexedStreamIteratorTest extends MatrixTestSupport {

    @Nested
    class RowFactoryTests {

        @Test
        void rowReadersHandleEmptyRowsAndMaterializeOnlyRemainingValues() {
            assertEquals(0, IndexedStreamIterator.row(new boolean[0]).count());
            assertTrue(IndexedStreamIterator.row(new String[0]).toList().isEmpty());

            final String[] row = { "first", "second", "third" };
            try (Stream<String> stream = IndexedStreamIterator.row(row)) {
                final ObjIteratorEx<String> iterator = matrixIterator(stream);
                assertEquals("first", iterator.next());
                row[1] = "changed";
                assertEquals(List.of("changed", "third"), iterator.toList());
                assertFalse(iterator.hasNext());
            }

            try (Stream<Boolean> stream = IndexedStreamIterator.row(new boolean[] { true, false, true })) {
                final ObjIteratorEx<Boolean> iterator = matrixIterator(stream);
                iterator.advance(1);
                assertEquals(List.of(false, true), iterator.toList());
                assertFalse(iterator.hasNext());
            }
        }

        @Test
        void booleanRowsReleaseAtEndAndNullTerminateLargerArray() {
            final BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[] { true, false, true });
            try (Stream<Boolean> stream = matrix.rowStreams().first().get()) {
                final ObjIteratorEx<Boolean> iterator = matrixIterator(stream);
                iterator.advance(1);
                assertThrows(ArrayStoreException.class, () -> iterator.toArray(new String[2]));
                final Boolean[] destination = { true, false, true, false };
                assertSame(destination, iterator.toArray(destination));
                assertArrayEquals(new Boolean[] { false, true, null, false }, destination);
                iterator.advance(Long.MAX_VALUE);
                assertEquals(0, iterator.count());
                assertTrue(iterator.toList().isEmpty());
                assertThrows(NoSuchElementException.class, iterator::next);
            }
        }

        @ParameterizedTest
        @ValueSource(ints = { 3, 15, 16, 32 })
        void referenceRowsRetryRejectedStoresAndAllowAliasedDestination(final int width) {
            final Object[] row = new Object[width];
            row[1] = "two";
            row[2] = 3;
            final Matrix<Object> matrix = Matrix.wrap(Object.class, row, new Object[width]);
            try (Stream<Object> stream = matrix.rowStreams().first().get()) {
                final ObjIteratorEx<Object> iterator = matrixIterator(stream);
                matrix.flipVerticallyInPlace();
                assertSame(row, matrix.rowView(1));
                assertThrows(ArrayStoreException.class, () -> iterator.toArray(new String[0]));
                // Only the incompatible element and the following nulls remain. The destination
                // aliases the selected physical row, which is now the second row of the matrix.
                assertSame(row, iterator.toArray(row));
                assertEquals(3, row[0]);
                assertNull(row[width - 2]);
                assertFalse(iterator.hasNext());
                assertEquals(0, iterator.count());
                assertThrows(NoSuchElementException.class, iterator::next);
            }
        }

        @Test
        void nullDestinationLeavesEntireUnreadRowAvailable() {
            for (final int remaining : new int[] { Matrix.MIN_ROW_ARRAYCOPY_LENGTH - 1, Matrix.MIN_ROW_ARRAYCOPY_LENGTH,
                    Matrix.MIN_ROW_ARRAYCOPY_LENGTH + 1 }) {
                final String[] row = new String[remaining + 2];
                Arrays.setAll(row, i -> "cell" + i);
                try (Stream<String> stream = IndexedStreamIterator.row(row)) {
                    final ObjIteratorEx<String> iterator = matrixIterator(stream);
                    assertThrows(NullPointerException.class, () -> iterator.toArray((String[]) null));
                    assertEquals(row[0], iterator.next());
                    iterator.advance(1);
                    assertThrows(NullPointerException.class, () -> iterator.toArray((String[]) null));
                    assertArrayEquals(Arrays.copyOfRange(row, 2, row.length), iterator.toArray(new String[0]));
                    assertFalse(iterator.hasNext());
                }
            }
        }

        @Test
        void wideReferenceRowsCopyOnlyUnreadSuffixAndKeepDestinationType() {
            final String[] row = new String[8197];
            Arrays.setAll(row, i -> "item" + i);
            final Matrix<String> matrix = Matrix.wrap(String.class, row, new String[row.length]);
            try (Stream<String> stream = matrix.rowStreams().first().get()) {
                final ObjIteratorEx<String> iterator = matrixIterator(stream);
                iterator.advance(5);
                matrix.flipVerticallyInPlace();
                row[5] = null;
                row[6] = "changed";
                final CharSequence[] suffix = iterator.toArray(new CharSequence[0]);
                assertSame(CharSequence[].class, suffix.getClass());
                assertArrayEquals(Arrays.copyOfRange(row, 5, row.length), suffix);
                assertFalse(iterator.hasNext());
                assertArrayEquals(new String[] { null, "after" }, iterator.toArray(new String[] { "unused", "after" }));
            }

            try (Stream<String> stream = matrix.rowStreams(1, 2).first().get()) {
                final ObjIteratorEx<String> iterator = matrixIterator(stream);
                final String[] snapshot = row.clone();
                iterator.advance(3);
                assertSame(row, iterator.toArray(row));
                System.arraycopy(snapshot, 3, snapshot, 0, snapshot.length - 3);
                snapshot[snapshot.length - 3] = null;
                assertArrayEquals(snapshot, row);
                assertThrows(NoSuchElementException.class, iterator::next);
            }
        }

        @Test
        void narrowerDestinationWithLateRejectionPreservesFirstRejectedValue() {
            final Number[] row = new Number[64];
            Arrays.fill(row, 42);
            row[45] = 4.5;
            final Integer[] target = new Integer[row.length];
            try (Stream<Number> stream = Matrix.wrap(Number.class, row).rowStreams().first().get()) {
                final ObjIteratorEx<Number> iterator = matrixIterator(stream);
                iterator.advance(2);
                assertThrows(ArrayStoreException.class, () -> iterator.toArray(target));
                assertEquals(42, target[42]);
                assertNull(target[43]);
                assertEquals(4.5, iterator.next());
                assertArrayEquals(Arrays.copyOfRange(row, 46, row.length), iterator.toArray(new Number[0]));
            }
        }

        @ParameterizedTest
        @ValueSource(ints = { 15, 16, 8192, 8193 })
        void wholeRowListsShareCellObjectsWithIndependentStorage(final int width) {
            final Object[] row = new Object[width];
            final Object value = new Object();
            row[width - 1] = value;
            try (Stream<Object> stream = Matrix.wrap(Object.class, row).rowStreams().first().get()) {
                final ObjIteratorEx<Object> it = matrixIterator(stream);
                final List<Object> list = it.toList();
                assertFalse(it.hasNext());
                row[width - 1] = null;
                assertSame(value, list.get(width - 1));
                list.set(0, value);
                assertNull(row[0]);
                assertTrue(it.toList().isEmpty());
            }
        }
    }

    @Nested
    class AdvanceAndCountTests {

        @Test
        void advanceReportingEndReportsOnlyUnsatisfiedSkipsWithoutCreatingValues() {
            try (Stream<Integer> groups = IndexedStreamIterator.stream(1, 3, 6, (source, index) -> {
                throw new AssertionError("Skipping must not create groups");
            })) {
                final IndexedStreamIterator<?, ?> iterator = (IndexedStreamIterator<?, ?>) matrixIterator(groups);
                assertFalse(iterator.advanceReportingEnd(-1));
                assertFalse(iterator.advanceReportingEnd(0));
                assertFalse(iterator.advanceReportingEnd(1));
                assertTrue(iterator.hasNext());
                assertFalse(iterator.advanceReportingEnd(2));
                assertFalse(iterator.hasNext());
                assertFalse(iterator.advanceReportingEnd(0));
                assertTrue(iterator.advanceReportingEnd(Long.MAX_VALUE));
            }
        }

        @Test
        void largeAdvanceAndCountDoNotCreateSkippedValues() {
            final List<Integer> calls = new ArrayList<>();
            try (Stream<Integer> stream = IndexedStreamIterator.stream(null, 2, Integer.MAX_VALUE, (ignored, i) -> {
                calls.add(i);
                return i;
            })) {
                final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                iterator.advance(Integer.MAX_VALUE - 4L);
                assertTrue(calls.isEmpty());
                assertEquals(Integer.MAX_VALUE - 2, iterator.next());
                assertEquals(1, iterator.count());
                assertEquals(List.of(Integer.MAX_VALUE - 2), calls);
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::next);
            }
        }
    }

    @Nested
    class ToListTests {

        @Test
        void toListCreatesFirstValueBeforeRequestingHugeCapacityAndCanRetry() {
            final List<Integer> calls = new ArrayList<>();
            try (Stream<Integer> stream = IndexedStreamIterator.stream(null, 0, Integer.MAX_VALUE, (ignored, i) -> {
                calls.add(i);
                if (calls.size() == 1) {
                    throw new IllegalStateException("first value");
                }
                return i;
            })) {
                final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                assertEquals("first value", assertThrows(IllegalStateException.class, iterator::toList).getMessage());
                assertEquals(0, iterator.next());
                iterator.advance(Integer.MAX_VALUE - 2L);
                assertEquals(List.of(Integer.MAX_VALUE - 1), iterator.toList());
                assertTrue(iterator.toList().isEmpty());
                assertEquals(List.of(0, 0, Integer.MAX_VALUE - 1), calls);
            }
        }
    }

    @Nested
    class ToArrayTests {

        @Test
        void nullableValuesCanStartResizedDestinationArray() {
            final String[] values = { null, "two", null };
            try (Stream<String> stream = IndexedStreamIterator.stream(values, 0, values.length, (row, col) -> row[col])) {
                final ObjIteratorEx<String> iterator = matrixIterator(stream);
                assertArrayEquals(values, iterator.toArray(new String[0]));
                assertFalse(iterator.hasNext());
            }
        }

        @ParameterizedTest
        @ValueSource(ints = { 0, 3, 4 })
        void failedBulkReadsRetryOnlyRejectedIndex(final int size) {
            final Object[] values = { 0, "one", 2, "three" };
            final List<Integer> calls = new ArrayList<>();
            try (Stream<Object> stream = IndexedStreamIterator.stream(values, 1, 4, (source, i) -> {
                calls.add(i);
                if (i == 2 && calls.size() == 2) {
                    throw new IllegalStateException();
                }
                return source[i];
            })) {
                final ObjIteratorEx<Object> iterator = matrixIterator(stream);
                assertThrows(NullPointerException.class, () -> iterator.toArray((String[]) null));
                assertTrue(calls.isEmpty());
                assertThrows(IllegalStateException.class, iterator::toList);
                assertThrows(ArrayStoreException.class, () -> iterator.toArray(new String[size]));
                assertArrayEquals(new Object[] { 2, "three" }, iterator.toArray());
                assertEquals(List.of(1, 2, 2, 2, 3), calls);
                assertFalse(iterator.hasNext());
            }
        }

        @ParameterizedTest
        @ValueSource(ints = { 0, 4 })
        void heterogeneousFactoryCommitsSuccessfulStoresBeforeArrayStoreExceptionAndRetries(final int capacity) {
            // A heterogeneous factory makes the second store fail even after the first has passed
            // the runtime type probe. Cover both a newly allocated array and a supplied array.
            final Number[] data = { 0, 1, 2.5, 3 };
            try (Stream<Number> groups = IndexedStreamIterator.stream(data, 1, data.length, (values, index) -> values[index])) {
                final ObjIteratorEx<Number> iterator = matrixIterator(groups);
                final Integer[] target = new Integer[capacity];
                assertThrows(NullPointerException.class, () -> iterator.toArray((Number[]) null));
                assertThrows(ArrayStoreException.class, () -> iterator.toArray(target));
                if (capacity > 0) {
                    assertArrayEquals(new Integer[] { 1, null, null, null }, target);
                }
                assertArrayEquals(new Number[] { 2.5, 3 }, iterator.toArray(new Number[0]));
                assertFalse(iterator.hasNext());
            }
        }
    }
}
