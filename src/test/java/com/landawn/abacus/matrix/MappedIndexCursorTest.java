package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.util.stream.IntIteratorEx;

class MappedIndexCursorTest extends MatrixTestSupport {
    @Test
    void skippingFromTheMiddleOfAWideRowUsesLongOffsetsAndPreservesTheOrigin() {
        final int end = Integer.MAX_VALUE;
        final int start = 12;
        final long width = end - start;
        try (var objects = Matrices.mapIndices(1, end, start, end, (i, j) -> List.of(i, j), false);
             var ints = Matrices.mapIndicesToInt(1, end, start, end, (i, j) -> i ^ j, false)) {
            final var obj = matrixIterator(objects);
            final var primitive = (IntIteratorEx) matrixIterator(ints);
            obj.advance(width - 2);
            primitive.advance(width - 2);
            assertEquals(List.of(1, end - 2), obj.next());
            assertEquals(1 ^ (end - 2), primitive.nextInt());

            final long skip = (end - 3L) * width + 2;
            obj.advance(skip);
            primitive.advance(skip);
            assertEquals(List.of(end - 1, start + 1), obj.next());
            assertEquals((end - 1) ^ (start + 1), primitive.nextInt());
            assertEquals(width - 2, obj.count());
            primitive.advance(Long.MAX_VALUE);
            assertEquals(0, primitive.count());
            assertThrows(NoSuchElementException.class, obj::next);
            assertThrows(NoSuchElementException.class, primitive::nextInt);
        }
    }

    @Test
    void primitiveBulkFailureCommitsOnlyThePositionsObservedByTheMapper() {
        for (final int width : new int[] { 1, 2, 3, 33 }) {
            final int limit = width * 4;
            for (int failAt = 1; failAt < limit; failAt++) {
                final int rejected = failAt;
                final AtomicReference<IntIteratorEx> owner = new AtomicReference<>();
                final AssertionError failure = new AssertionError("stop");
                try (var stream = Matrices.mapIndicesToInt(7, 11, 5, 5 + width, (i, j) -> {
                    final int pos = (i - 7) * width + j - 5;
                    assertEquals(pos + 1 < limit, owner.get().hasNext());
                    if (pos == rejected) {
                        throw failure;
                    }
                    return pos;
                }, false)) {
                    final var iterator = (IntIteratorEx) matrixIterator(stream);
                    owner.set(iterator);
                    assertEquals(0, iterator.nextInt());
                    assertSame(failure, assertThrows(AssertionError.class, iterator::toArray));
                    assertArrayEquals(java.util.stream.IntStream.range(rejected + 1, limit).toArray(), iterator.toArray());
                    assertFalse(iterator.hasNext());
                }
            }
        }
    }

    @Test
    void rejectedArrayStoresConsumeTheOffendingValueAndKeepTheRemainingRow() {
        for (final int capacity : new int[] { 0, 1, 4, 9 }) {
            final List<Integer> visited = new ArrayList<>();
            try (var stream = Matrices.<Number> mapIndices(3, 5, 5, 7, (i, j) -> {
                final int pos = (i - 3) * 2 + j - 5;
                visited.add(pos);
                if (pos == 0) {
                    return null;
                }
                if (pos == 1) {
                    return 1.5;
                }
                return pos;
            }, false)) {
                final var iterator = matrixIterator(stream);
                assertThrows(NullPointerException.class, () -> iterator.toArray((Integer[]) null));
                assertTrue(visited.isEmpty());
                assertThrows(ArrayStoreException.class, () -> iterator.toArray(new Integer[capacity]));
                assertEquals(List.of(0, 1), visited);
                final Integer[] target = { -1, -1, -1, -1 };
                assertSame(target, iterator.toArray(target));
                assertEquals(Arrays.asList(2, 3, null, -1), Arrays.asList(target));
                assertEquals(List.of(0, 1, 2, 3), visited);
                assertTrue(iterator.toList().isEmpty());
            }
        }
    }

    @Test
    void checkedFailureNeedsNeitherFormattingNorUnwrapping() {
        final Exception failure = new Exception() {
            @Override
            public String toString() {
                throw new AssertionError("must not format user exceptions");
            }
        };
        for (final boolean parallel : new boolean[] { false, true }) {
            try (var objects = Matrices.mapIndices(2, 2, (i, j) -> {
                throw failure;
            }, parallel);
                 var ints = Matrices.mapIndicesToInt(2, 2, (i, j) -> {
                     throw failure;
                 }, parallel)) {
                assertSame(failure, assertThrows(RuntimeException.class, objects::toList).getCause());
                assertSame(failure, assertThrows(RuntimeException.class, ints::toIntList).getCause());
            }
        }
    }
}
