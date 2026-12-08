package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

/**
 * Review pass 31 (Matrices, second half: the Int/Long/Double/generic zip families and the shared zip helpers).
 * Each test pins a contract that the pass documented or changed.
 */
class MatricesReviewPass31BTest extends MatrixTestSupport {

    private static <T> T under(final ParallelMode mode, final Supplier<T> supplier) {
        final List<T> holder = new ArrayList<>(1);
        Matrices.runWithParallelMode(mode, () -> holder.add(supplier.get()));
        return holder.get(0);
    }

    private static Matrix<Integer> integers(final int rows, final int cols, final int seed) {
        final Integer[][] a = new Integer[rows][cols];

        for (int i = 0; i < rows; i++) {
            for (int j = 0; j < cols; j++) {
                a[i][j] = seed * 1000 + i * cols + j;
            }
        }

        return Matrix.wrap(Integer.class, a);
    }

    // ---- zip(Collection, Function, Class, Class): the paragraph and @param clause added to its Javadoc ----

    /** The callback array is newly allocated per cell, has the exact normalized input type, and is filled in iteration order. */
    @Test
    void typedArrayZipPassesAFreshExactlyTypedArrayPerCellInIterationOrder() {
        final Matrix<Integer> m1 = integers(3, 4, 1);
        final Matrix<Integer> m2 = integers(3, 4, 2);
        final Matrix<Integer> m3 = integers(3, 4, 3);
        final Map<Object, Boolean> seen = Collections.synchronizedMap(new IdentityHashMap<>());

        for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
            seen.clear();
            final Matrix<String> joined = under(mode, () -> Matrices.<Number, String, RuntimeException> zip(List.of(m1, m2, m3), arr -> {
                assertEquals(Number[].class, arr.getClass());
                seen.put(arr, Boolean.TRUE);
                return arr[0] + "-" + arr[1] + "-" + arr[2];
            }, Number.class, String.class));

            assertEquals(12, seen.size(), mode + ": one distinct callback array per cell");
            assertEquals(String.class, joined.elementType());
            assertEquals("1000-2000-3000", joined.get(0, 0));
            assertEquals("1011-2011-3011", joined.get(2, 3));
        }
    }

    /** Empty-shape inputs never invoke the callback and keep their shape; one non-empty input gets one-element arrays. */
    @Test
    void typedArrayZipSkipsEmptyShapesAndPassesOneElementArraysForASingleMatrix() {
        final AtomicInteger calls = new AtomicInteger();

        for (final Matrix<Integer> empty : List.of(Matrix.empty(Integer.class, 3), integers(3, 0, 0))) {
            final Matrix<String> result = Matrices.<Integer, String, RuntimeException> zip(List.of(empty, empty), arr -> {
                calls.incrementAndGet();
                return "x";
            }, Integer.class, String.class);

            assertEquals(empty.rowCount(), result.rowCount());
            assertEquals(empty.columnCount(), result.columnCount());
        }

        assertEquals(0, calls.get());

        final Matrix<Integer> single = integers(2, 2, 4);
        final Matrix<Integer> lengths = Matrices.<Integer, Integer, RuntimeException> zip(List.of(single), arr -> arr.length * 100 + arr[0] % 10, Integer.class,
                Integer.class);
        assertArrayEquals(new Integer[] { 100, 101 }, lengths.rowCopy(0));
        assertArrayEquals(new Integer[] { 102, 103 }, lengths.rowCopy(1));
    }

    /** {@code inputElementType} must be assignable from every NON-EMPTY input's element type; empty inputs do not constrain it. */
    @Test
    void typedArrayZipChecksInputTypeOnlyAgainstNonEmptyInputs() {
        final Matrix<String> strings = Matrix.wrap(String.class, new String[][] { { "a" } });
        final Matrix<Integer> ints = integers(1, 1, 5);
        @SuppressWarnings({ "rawtypes", "unchecked" })
        final List<Matrix<? extends Integer>> mixed = (List) List.of(ints, strings);

        final IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> Matrices.<Integer, String, RuntimeException> zip(mixed, arr -> "x", Integer.class, String.class));
        assertTrue(e.getMessage().contains("coll[1]"), e.getMessage());

        @SuppressWarnings({ "rawtypes", "unchecked" })
        final List<Matrix<? extends Integer>> emptyMixed = (List) List.of(Matrix.empty(Integer.class, 2), Matrix.empty(String.class, 2));
        final Matrix<String> empty = Matrices.<Integer, String, RuntimeException> zip(emptyMixed, arr -> "x", Integer.class, String.class);
        assertEquals(0, empty.rowCount());
        assertEquals(2, empty.columnCount());
    }

    // ---- deprecated zip(Collection, BinaryOperator): the parallelism paragraph and the single-matrix bullet ----

    /** A single matrix is copied without invoking the operator; the copy owns its rows. */
    @Test
    @SuppressWarnings("deprecation")
    void inferredTypeFoldCopiesASingleMatrixWithoutInvokingTheOperator() {
        final Matrix<Integer> m = integers(2, 3, 6);
        final AtomicInteger calls = new AtomicInteger();

        final Matrix<Integer> copy = Matrices.<Integer, RuntimeException> zip(List.of(m), (a, b) -> {
            calls.incrementAndGet();
            return a;
        });

        assertEquals(0, calls.get());
        assertArrayEquals(m.rowCopy(1), copy.rowCopy(1));
        assertNotSame(m.a[0], copy.a[0]);
        copy.set(0, 0, -1);
        assertEquals(6000, m.get(0, 0));
    }

    /** Each cell is folded left to right in iteration order, sequentially or in parallel. */
    @Test
    @SuppressWarnings("deprecation")
    void inferredTypeFoldFoldsEachCellInIterationOrderInBothModes() {
        final List<Matrix<String>> parts = new ArrayList<>();

        for (int k = 0; k < 5; k++) {
            final String[][] a = new String[40][30];

            for (int i = 0; i < 40; i++) {
                for (int j = 0; j < 30; j++) {
                    a[i][j] = Integer.toString(k);
                }
            }

            parts.add(Matrix.wrap(String.class, a));
        }

        for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
            final Matrix<String> folded = under(mode, () -> Matrices.<String, RuntimeException> zip(parts, (a, b) -> "(" + a + b + ")"));
            assertEquals("((((01)2)3)4)", folded.get(0, 0), mode.toString());
            assertEquals("((((01)2)3)4)", folded.get(39, 29), mode.toString());
            assertEquals(String.class, folded.elementType());
        }
    }

    // ---- deprecated zip(Collection, Function, [boolean,] Class): the parallelism / empty / single-matrix paragraph ----

    @Test
    @SuppressWarnings("deprecation")
    void inferredTypeArrayZipsSkipEmptyShapesAndPassOneElementArraysForASingleMatrix() {
        final AtomicInteger calls = new AtomicInteger();
        final Matrix<Integer> empty = integers(4, 0, 0);

        final Matrix<String> r1 = Matrices.<Integer, String, RuntimeException> zip(List.of(empty, empty, empty), arr -> {
            calls.incrementAndGet();
            return "x";
        }, String.class);
        final Matrix<String> r2 = Matrices.<Integer, String, RuntimeException> zip(List.of(empty), arr -> {
            calls.incrementAndGet();
            return "x";
        }, true, String.class);

        assertEquals(0, calls.get());
        assertEquals(4, r1.rowCount());
        assertEquals(0, r1.columnCount());
        assertEquals(4, r2.rowCount());

        final Matrix<Integer> single = integers(1, 3, 7);

        for (final boolean share : new boolean[] { false, true }) {
            final Matrix<Integer> lengths = Matrices.<Integer, Integer, RuntimeException> zip(List.of(single), arr -> {
                assertEquals(Integer[].class, arr.getClass());
                return arr.length;
            }, share, Integer.class);
            assertArrayEquals(new Integer[] { 1, 1, 1 }, lengths.rowCopy(0));
        }

        final Matrix<Integer> viaConvenience = Matrices.<Integer, Integer, RuntimeException> zip(List.of(single), arr -> arr.length, Integer.class);
        assertArrayEquals(new Integer[] { 1, 1, 1 }, viaConvenience.rowCopy(0));
        assertSame(Integer.class, viaConvenience.elementType());
    }
}
