package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.AbstractList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;

class MatrixSnapshotValidationTest extends MatrixTestSupport {
    @Test
    void changedZipSnapshotIsValidatedBeforeAnyCallbackAndNullTakesPriority() {
        final IntMatrix a = IntMatrix.wrap(new int[2][2]);
        final IntMatrix wrongRows = IntMatrix.wrap(new int[1][2]);
        final IntMatrix wrongColumns = IntMatrix.wrap(new int[2][3]);
        final List<IntMatrix> visible = List.of(a, a);

        for (final IntMatrix mismatch : List.of(wrongRows, wrongColumns)) {
            final var changed = snapshotOf(visible, List.of(a, mismatch));
            final var shape = assertThrows(IllegalArgumentException.class, () -> Matrices.zip(changed, (x, y) -> unexpected()));
            assertTrue(shape.getMessage().contains("coll[1]"));
            final var withNull = snapshotOf(visible, Arrays.asList(a, mismatch, null));
            final var missing = assertThrows(IllegalArgumentException.class, () -> Matrices.zipToLong(withNull, values -> unexpected()));
            assertEquals("coll[2] is null", missing.getMessage());
        }
        assertThrows(IllegalArgumentException.class, () -> Matrices.zip(snapshotOf(visible, List.of()), (x, y) -> unexpected()));
    }

    @Test
    void zipChecksAllShapesBeforeTheFirstCallbackAndReportsTheFirstMismatch() {
        final IntMatrix a = IntMatrix.wrap(new int[2][2]);
        final IntMatrix taller = IntMatrix.wrap(new int[3][2]);
        final IntMatrix wider = IntMatrix.wrap(new int[2][3]);
        for (final IntMatrix mismatch : List.of(taller, wider)) {
            final var third = assertThrows(IllegalArgumentException.class, () -> Matrices.zip(a, a, mismatch, (x, y, z) -> unexpected()));
            assertTrue(third.getMessage().contains("third"));
            final var first = assertThrows(IllegalArgumentException.class, () -> Matrices.zip(List.of(a, mismatch, a, wider), (x, y) -> unexpected()));
            assertTrue(first.getMessage().contains("coll[1]"));
        }
    }

    @Test
    void changedStackSnapshotKeepsNullAndShapeErrorOrder() {
        final Matrix<String> a = Matrix.wrap(String.class, new String[2][2]);
        final Matrix<String> wider = Matrix.wrap(String.class, new String[2][3]);
        final Matrix<String> taller = Matrix.wrap(String.class, new String[3][2]);
        final List<Matrix<String>> visible = List.of(a, a);

        final var oneWider = snapshotOf(visible, List.of(a, wider));
        final var oneTaller = snapshotOf(visible, List.of(a, taller));
        assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(oneWider, String.class));
        assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(oneTaller, String.class));
        final var withNull = snapshotOf(visible, Arrays.asList(a, wider, taller, null));
        assertEquals("matrices[3] is null", assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(withNull, String.class)).getMessage());
        assertEquals("matrices[3] is null",
                assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(withNull, String.class)).getMessage());
        assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(snapshotOf(visible, List.of()), String.class));
        assertEquals(5, Matrices.stackHorizontally(oneWider, String.class).columnCount());
        assertEquals(5, Matrices.stackVertically(oneTaller, String.class).rowCount());
    }

    @Test
    void zeroCellStacksStillCheckTheSumOfTheOtherDimension() {
        final IntMatrix columns = IntMatrix.empty().resize(0, Integer.MAX_VALUE);
        final IntMatrix extra = IntMatrix.empty().resize(0, 1);
        final var wide = assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(List.of(columns, extra)));
        assertTrue(wide.getMessage().contains("2147483648"));

        final IntMatrix rows = IntMatrix.wrap(new int[1 << 16][0]);
        final var tall = assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(Collections.nCopies(1 << 15, rows)));
        assertTrue(tall.getMessage().contains("2147483648"));
    }

    @Test
    void crossTypeZipsPreserveBothKindsOfEmptyRectangleInEveryMode() {
        for (final ParallelMode mode : ParallelMode.values()) {
            Matrices.setParallelMode(mode);
            for (final int[] shape : new int[][] { { 0, 0 }, { 0, Integer.MAX_VALUE }, { 3, 0 } }) {
                final ByteMatrix bytes = ByteMatrix.empty().resize(shape[0], shape[1]);
                final IntMatrix ints = IntMatrix.empty().resize(shape[0], shape[1]);
                final LongMatrix longs = LongMatrix.empty().resize(shape[0], shape[1]);
                for (final AbstractMatrix<?, ?, ?, ?, ?> result : List.of(Matrices.zipToInt(List.of(bytes, bytes), values -> unexpected(), true),
                        Matrices.zipToLong(List.of(ints, ints), values -> unexpected(), true),
                        Matrices.zipToDouble(List.of(ints, ints), values -> unexpected(), true),
                        Matrices.zipToDouble(List.of(longs, longs), values -> unexpected(), false),
                        Matrices.zipToObj(List.of(ints, ints), values -> unexpected(), true, int[].class))) {
                    assertEquals(shape[0], result.rowCount());
                    assertEquals(shape[1], result.columnCount());
                    if (shape[0] > 0) {
                        assertNotSame(result.rowView(0), result.rowView(1));
                    }
                }
            }
        }
    }

    private static <T> T unexpected() {
        throw new AssertionError("Callback should not be invoked");
    }

    // The first iteration validates method arguments. Simulate a different collection
    // at the instant toArray takes the snapshot without relying on thread timing.
    private static <T> List<T> snapshotOf(final List<T> visible, final List<T> snapshot) {
        return new AbstractList<>() {
            @Override
            public T get(final int index) {
                return visible.get(index);
            }

            @Override
            public int size() {
                return visible.size();
            }

            @Override
            public <A> A[] toArray(final A[] target) {
                return snapshot.toArray(target);
            }
        };
    }
}
