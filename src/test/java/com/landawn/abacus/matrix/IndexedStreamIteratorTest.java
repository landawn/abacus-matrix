package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

class IndexedStreamIteratorTest extends MatrixTestSupport {
    @Test
    void rowReadersHandleEmptyRowsAndMaterializeOnlyTheRemainingValues() {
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
    void nullableValuesCanStartAResizedDestinationArray() {
        final String[] values = { null, "two", null };
        try (Stream<String> stream = IndexedStreamIterator.stream(values, 0, values.length, (row, col) -> row[col])) {
            final ObjIteratorEx<String> iterator = matrixIterator(stream);
            assertArrayEquals(values, iterator.toArray(new String[0]));
            assertFalse(iterator.hasNext());
        }
    }

    @Test
    void referenceRowsRetryRejectedStoresAndAllowAnAliasedDestination() {
        for (final int width : new int[] { 3, 15, 16, 32 }) {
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
    }

    @Test
    void booleanRowsReleaseAtTheEndAndNullTerminateALargerArray() {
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

    @Test
    void listCreatesFirstValueBeforeRequestingHugeCapacityAndCanRetry() {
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

    @Test
    void failedBulkReadsRetryOnlyTheRejectedIndex() {
        for (final int size : new int[] { 0, 3, 4 }) {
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
    }
}
