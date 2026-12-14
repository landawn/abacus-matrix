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
 * A task that owns a complete row can install it directly. Tasks that share a row
 * must acquire the same array before writing their disjoint ranges of columns.
 * Callers publish the completed matrix only after all tasks have finished.
 */
final class ResultRows {
    // Acquire/release element access lets split-row column bands reuse an already-published row
    // without acquiring the shared result monitor or allocating a capturing row factory.
    private static final VarHandle ROWS = MethodHandles.arrayElementVarHandle(Object[].class);

    private ResultRows() {
    }

    /** Creates a table of null row references with the requested runtime element type. */
    @SuppressWarnings("unchecked")
    static <T> T[][] newTable(final Class<T> type, final int rowCount) {
        return type == Object.class ? (T[][]) new Object[rowCount][] : (T[][]) java.lang.reflect.Array.newInstance(type.arrayType(), rowCount);
    }

    /** Reject an incompatible value before allocating a potentially large result array. */
    static void checkElementType(final Class<?> type, final Object value) {
        if (value != null && !type.isInstance(value)) {
            throw new ArrayStoreException(value.getClass().getName());
        }
    }

    /** Avoid creating a capturing row factory for reference rows on both full-width and split-row paths. */
    static <T> T[] acquire(final T[][] result, final int rowIndex, final int columnCount, final int fromColumnIndex, final int toColumnIndex,
            final Class<T> type) {
        return acquire(result, rowIndex, columnCount, fromColumnIndex, toColumnIndex, null, type);
    }

    /**
     * Returns the destination reference row for one column band, or {@code null} if another worker
     * has already failed, without allocating a capturing {@link IntFunction} lambda.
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
     * Returns the destination of one column band, or {@code null} if another worker has already failed.
     * The scheduler assigns a whole row to just one task, or splits it into disjoint column bands.
     *
     * @param <R> the array type of a row
     * @param result the array of result rows, initially all {@code null}
     * @param rowIndex index of the requested row
     * @param columnCount length of a complete row
     * @param fromColumnIndex first column in this band, inclusive
     * @param toColumnIndex last column in this band, exclusive
     * @param failed cancellation flag, or {@code null} when the scheduler alone handles failures
     * @param newRow constructor for a zero-filled row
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
