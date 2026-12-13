package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class MatricesZipBlockTest extends MatrixTestSupport {

    @Test
    void productSplitsRoundTheMinimumBandWidthUpToWholeElements() {
        // A 42-element band of 3-byte cells is two bytes short of the minimum.
        final int columns = 2 * (Matrices.MATRIX_MULTIPLY_MIN_BAND_BYTES / 3);
        final AtomicInteger ordinary = new AtomicInteger();
        final AtomicInteger exact = new AtomicInteger();
        Matrices.matrixMultiplyInParallel(1, columns, 3, (r0, r1, c0, c1) -> {
            assertEquals(columns, c1 - c0);
            ordinary.incrementAndGet();
        });
        Matrices.matrixMultiplyExactInParallel(1, columns, 3, width -> width, (width, r0, r1, c0, c1) -> {
            assertEquals(columns, c1 - c0);
            assertEquals(columns, width);
            exact.incrementAndGet();
        });
        assertEquals(1, ordinary.get());
        assertEquals(1, exact.get());
    }

    @Test
    void autoChoosesCallbackArrayOwnershipUsingTheWholeFoldCost() {
        final int threshold = Matrices.MIN_COUNT_FOR_PARALLEL / 2;
        final IntMatrix row = IntMatrix.wrap(new int[][] { { 0, 1 } });
        for (final int count : new int[] { threshold - 1, threshold }) {
            final int[][] observed = new int[2][];
            final LongMatrix result = Matrices.callWithParallelMode(ParallelMode.AUTO, () -> Matrices.zipToLong(Collections.nCopies(count, row), values -> {
                observed[values[0]] = values;
                return (long) values[values.length - 1];
            }, true));

            assertArrayEquals(new long[] { 0L, 1L }, result.rowView(0));
            if (count == threshold && Matrices.IS_PARALLEL_STREAM_SUPPORTED) {
                assertNotSame(observed[0], observed[1]);
            } else {
                assertSame(observed[0], observed[1]);
            }
        }
    }

    @Test
    void oneColumnObjectZipHonorsArraySharingAndOverwritesPreviousCallbackChanges() {
        final Matrix<Object> left = Matrix.wrap(Object.class, new Object[] { 0 }, new Object[] { 1 });
        final Matrix<Object> right = Matrix.wrap(Object.class, new Object[] { "first" }, new Object[] { "second" });
        for (final ParallelMode mode : ParallelMode.values()) {
            for (final boolean share : new boolean[] { false, true }) {
                final Object[][] received = new Object[2][];
                final Matrix<String> result = Matrices.callWithParallelMode(mode, () -> Matrices.zip(List.of(left, right), values -> {
                    received[(Integer) values[0]] = values;
                    final String value = (String) values[1];
                    values[1] = "modified";
                    return value;
                }, share, Object.class, String.class));
                assertArrayEquals(new String[] { "first", "second" }, result.columnCopy(0));
                assertArrayEquals(new Object[] { "first", "second" }, right.columnCopy(0));
                if (share && (mode != ParallelMode.FORCE_ON || !Matrices.IS_PARALLEL_STREAM_SUPPORTED)) {
                    assertSame(received[0], received[1]);
                } else {
                    assertNotSame(received[0], received[1]);
                }
            }
        }
    }

    @Test
    void callbackArraysKeepTheirComponentTypeAndCanBeReturnedWhenSharingIsOff() {
        final int[] first = { 1 };
        final int[] second = { 2 };
        final Matrix<int[]> left = Matrix.wrap(int[].class, new int[][][] { { first, null }, { null, second } });
        final Matrix<int[]> right = Matrix.wrap(int[].class, new int[][][] { { second, first }, { second, first } });

        for (final ParallelMode mode : ParallelMode.values()) {
            final Matrix<int[][]> pairs = Matrices.callWithParallelMode(mode,
                    () -> Matrices.zip(List.of(left, right), values -> values, false, int[].class, int[][].class));
            assertSame(first, pairs.get(0, 0)[0]);
            assertSame(second, pairs.get(0, 0)[1]);
            assertArrayEquals(new int[][] { null, first }, pairs.get(0, 1));
            assertArrayEquals(new int[][] { second, first }, pairs.get(1, 1));
            assertNotSame(pairs.get(0, 0), pairs.get(0, 1));
            assertNotSame(pairs.get(0, 0), pairs.get(1, 0));
        }
    }
}
