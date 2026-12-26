/*
 * Copyright (C) 2016 HaiYang Li
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License. You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License
 * is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express
 * or implied. See the License for the specific language governing permissions and limitations under
 * the License.
 */

package com.landawn.abacus.matrix;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntFunction;

/**
 * Allocates result rows on demand for matrix maps, zips and arithmetic.
 * For each row, the scheduler must assign either a single full-width task or
 * multiple tasks with disjoint column ranges. A full-width task installs a fresh
 * array. Tasks handling parts of a row acquire the same array and write only their
 * own columns. Acquiring the row makes the array visible before its cells are
 * complete, so callers publish the matrix only after all tasks have finished.
 */
final class ResultRows {
    // Acquire/release element access lets split-row column bands reuse an already-published row
    // without acquiring the shared result monitor or allocating a capturing row factory.
    private static final VarHandle ROWS = MethodHandles.arrayElementVarHandle(Object[].class);

    private ResultRows() {
    }

    /** Creates a table of null row references for an already normalized reference element type. */
    @SuppressWarnings("unchecked")
    static <T> T[][] newTable(final Class<T> type, final int rowCount) {
        return type == Object.class ? (T[][]) new Object[rowCount][] : (T[][]) java.lang.reflect.Array.newInstance(type.arrayType(), rowCount);
    }

    /** Allocates a rectangular table for a validated shape and normalized reference type. Even empty rows have distinct identities. */
    static <T> T[][] newRectangular(final Class<T> type, final int rowCount, final int columnCount) {
        // Allocate each dimension separately to avoid a temporary int[] of dimensions and keep the Object fast path.
        final T[][] rows = newTable(type, rowCount);
        for (int i = 0; i < rowCount; i++) {
            rows[i] = Matrix.newIndependentRow(type, columnCount);
        }

        return rows;
    }

    /** Rejects an incompatible value before allocating a potentially large result array. */
    static void checkElementType(final Class<?> type, final Object value) {
        if (value != null && !type.isInstance(value)) {
            throw new ArrayStoreException(value.getClass().getName());
        }
    }

    /** Returns the destination reference row for one column band without creating a capturing row factory. */
    static <T> T[] acquire(final T[][] result, final int rowIndex, final int columnCount, final int fromColumnIndex, final int toColumnIndex,
            final Class<T> type) {
        return acquire(result, rowIndex, columnCount, fromColumnIndex, toColumnIndex, null, type);
    }

    /**
     * Returns the destination reference row for one column band, or {@code null} if cancellation
     * is observed, without allocating a capturing {@link IntFunction} lambda.
     */
    static <T> T[] acquire(final T[][] result, final int rowIndex, final int columnCount, final int fromColumnIndex, final int toColumnIndex,
            final AtomicBoolean failed, final Class<T> type) {
        return acquire(result, rowIndex, columnCount, fromColumnIndex, toColumnIndex, failed, type, Matrix::newIndependentRow);
    }

    static <R> R acquire(final R[] result, final int rowIndex, final int columnCount, final int fromColumnIndex, final int toColumnIndex,
            final IntFunction<R> newRow) {
        return acquire(result, rowIndex, columnCount, fromColumnIndex, toColumnIndex, null, newRow);
    }

    /**
     * Returns the destination of one column band, or {@code null} if cancellation is observed.
     * A worker that has already acquired a row may finish its band after another worker fails.
     *
     * @param <R> the array type of a row
     * @param result the array of result rows, initially all {@code null}
     * @param rowIndex index of the requested row
     * @param columnCount length of a complete row
     * @param fromColumnIndex first column in this band, inclusive
     * @param toColumnIndex exclusive upper bound of this band's column range
     * @param failed cancellation flag, or {@code null} when the scheduler alone handles failures
     * @param newRow constructor for a default-initialized row
     * @return the row shared by all bands at this index, or {@code null} on cancellation
     */
    static <R> R acquire(final R[] result, final int rowIndex, final int columnCount, final int fromColumnIndex, final int toColumnIndex,
            final AtomicBoolean failed, final IntFunction<R> newRow) {
        return acquire(result, rowIndex, columnCount, fromColumnIndex, toColumnIndex, failed, newRow, IntFunction::apply);
    }

    // Pass the factory or element type as a separate argument. The method references above
    // can then be shared by all calls without capturing a type token for every row.
    @FunctionalInterface
    private interface RowAllocator<F, R> {
        R allocate(F factory, int columnCount);
    }

    @SuppressWarnings("unchecked")
    private static <F, R> R acquire(final R[] result, final int rowIndex, final int columnCount, final int fromColumnIndex, final int toColumnIndex,
            final AtomicBoolean failed, final F factory, final RowAllocator<F, R> allocator) {
        if (failed != null && failed.get()) {
            return null;
        }

        if (fromColumnIndex == 0 && toColumnIndex == columnCount) {
            final R row = allocator.allocate(factory, columnCount);
            result[rowIndex] = row;
            return row;
        }

        final Object existing = ROWS.getAcquire(result, rowIndex);
        if (existing != null) {
            return (R) existing;
        }

        // A competing band may have installed the row or failed while we waited for the lock.
        // Recheck both conditions before allocating a potentially very wide row. Release
        // publication pairs with the unlocked acquire above.
        synchronized (result) {
            if (failed != null && failed.get()) {
                return null;
            }

            R row = result[rowIndex];
            if (row == null) {
                row = allocator.allocate(factory, columnCount);
                ROWS.setRelease(result, rowIndex, row);
            }

            return row;
        }
    }
}
