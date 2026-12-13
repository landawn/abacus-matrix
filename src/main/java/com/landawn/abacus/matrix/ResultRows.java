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

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntFunction;

/** Allocates result rows on demand for matrix maps, zips and arithmetic. */
final class ResultRows {
    private ResultRows() {
    }

    /** Creates the outer array for a validated, normalized reference type. The caller supplies the rows. */
    @SuppressWarnings("unchecked")
    static <T> T[][] newTable(final Class<T> type, final int rowCount) {
        return type == Object.class ? (T[][]) new Object[rowCount][] : (T[][]) java.lang.reflect.Array.newInstance(type.arrayType(), rowCount);
    }

    /** Avoid creating a capturing row factory for each full-width result row. */
    static <T> T[] acquire(final T[][] result, final int rowIndex, final int columnCount, final int fromColumn, final int toColumn, final Class<T> type) {
        if (fromColumn == 0 && toColumn == columnCount) {
            final T[] row = Matrix.newIndependentRow(type, columnCount);
            result[rowIndex] = row;
            return row;
        }
        return acquire(result, rowIndex, columnCount, fromColumn, toColumn, null, n -> Matrix.newIndependentRow(type, n));
    }

    static <R> R acquire(final R[] result, final int rowIndex, final int columnCount, final int fromColumn, final int toColumn, final IntFunction<R> newRow) {
        return acquire(result, rowIndex, columnCount, fromColumn, toColumn, null, newRow);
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
        if (failed != null && failed.get()) {
            return null;
        }

        if (fromColumnIndex == 0 && toColumnIndex == columnCount) {
            final R row = newRow.apply(columnCount);
            result[rowIndex] = row;
            return row;
        }

        // Publish a shared row under the same lock used to look it up. Other bands may fail
        // while we wait, so check again before allocating a potentially very wide row.
        synchronized (result) {
            if (failed != null && failed.get()) {
                return null;
            }

            R row = result[rowIndex];
            if (row == null) {
                row = newRow.apply(columnCount);
                result[rowIndex] = row;
            }

            return row;
        }
    }
}
