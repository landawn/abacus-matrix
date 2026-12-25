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

import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;

import com.landawn.abacus.util.InternalUtil;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

/**
 * Lazily creates one value per index in a validated range. The iterator's
 * {@link #count()} and {@link #advance(long)} run in constant time without invoking the
 * factory. Downstream stream operations may still call {@link #next()} for skipped values.
 * The factory must not capture the matrix or its rows, so clearing the source on exhaustion
 * releases the iterator's only reference to the data. A successful bulk read consumes the
 * remaining range. If creating or storing an element fails, the preceding elements are
 * consumed and the failing index remains available for retry.
 *
 * @param <R> the source or dimensions used to create each value, omitted for index-only factories
 * @param <S> the value type
 */
abstract class IndexedStreamIterator<R, S> extends ObjIteratorEx<S> {
    /**
     * Creates a value on demand, using only the supplied source and immutable metadata.
     * The same index can be requested again after a failed bulk read.
     */
    @FunctionalInterface
    interface Factory<R, S> {
        S create(R source, int index);
    }

    private R source;
    private int cursor;
    private final int end;

    private IndexedStreamIterator(final R source, final int from, final int to) {
        this.source = source;
        cursor = from;
        end = to;
    }

    /** Returns a lazy stream over the validated range {@code [from, to)}, passing absolute indexes to the factory. */
    static <R, S> Stream<S> stream(final R source, final int from, final int to, final Factory<R, S> factory) {
        return from == to ? Stream.empty() : Stream.of(new IndexedStreamIterator<R, S>(source, from, to) {
            @Override
            S valueAt(final R data, final int index) {
                return factory.create(data, index);
            }
        });
    }

    // Direct row readers need no per-iterator factory field. Only the base class retains the
    // physical row, so exhausting an inner stream releases it even after a matrix row swap.
    static Stream<Boolean> row(final boolean[] row) {
        return row.length == 0 ? Stream.empty() : Stream.of(new IndexedStreamIterator<boolean[], Boolean>(row, 0, row.length) {
            @Override
            Boolean valueAt(final boolean[] values, final int index) {
                return values[index];
            }

            @Override
            List<Boolean> readList(final boolean[] values, final int from, final int to) {
                final List<Boolean> list = new ArrayList<>(to - from);
                for (int i = from; i < to; i++) {
                    list.add(values[i]);
                }
                return list;
            }
        });
    }

    static <T> Stream<T> row(final T[] row) {
        return row(row, 0, row.length);
    }

    /** Reads a validated slice of a physical row, releasing the array on exhaustion. */
    static <T> Stream<T> row(final T[] row, final int start, final int end) {
        return start == end ? Stream.empty() : Stream.of(new IndexedStreamIterator<T[], T>(row, start, end) {
            @Override
            T valueAt(final T[] values, final int index) {
                return values[index];
            }

            @Override
            <A> A[] readArray(final T[] values, final int from, final int to, final A[] target) {
                final int length = to - from;
                // A narrower destination may reject a value partway through the copy. Use
                // individual stores then so the cursor stops exactly at the rejected value.
                if (length < Matrix.MIN_ROW_ARRAYCOPY_LENGTH || !target.getClass().isInstance(values)) {
                    return super.readArray(values, from, to, target);
                }

                final A[] result = target.length < length ? AbstractMatrix.newDestinationArray(target, length) : target;
                System.arraycopy(values, from, result, 0, length);
                return result;
            }

            @Override
            List<T> readList(final T[] values, final int from, final int to) {
                if (from == 0 && to == values.length) {
                    return Matrix.copyRowToList(values);
                }

                final List<T> list = new ArrayList<>(to - from);
                for (int i = from; i < to; i++) {
                    list.add(values[i]);
                }
                return list;
            }
        });
    }

    abstract S valueAt(R data, int index);

    @Override
    public boolean hasNext() {
        return cursor < end;
    }

    @Override
    public S next() {
        if (cursor >= end) {
            throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
        }

        final S value = valueAt(source, cursor);
        if (++cursor == end) {
            source = null;
        }

        return value;
    }

    @Override
    public void advance(final long n) {
        advanceReportingEnd(n);
    }

    @Override
    protected boolean advanceReportingEnd(final long n) {
        if (n <= 0) {
            return false;
        }

        final int remaining = end - cursor;
        if (n < remaining) {
            cursor += (int) n;
            return false;
        }

        finish();
        // Reaching the end exactly satisfies the skip. Only an unsatisfied skip reports EOF.
        return n > remaining;
    }

    @Override
    public long count() {
        final int remaining = end - cursor;
        finish();
        return remaining;
    }

    @Override
    public List<S> toList() {
        if (cursor == end) {
            return new ArrayList<>(0);
        }

        final List<S> list = readList(source, cursor, end);
        finish();
        return list;
    }

    // A factory can fail partway through the read, so only direct row readers can
    // use a local index and commit the whole range at once.
    List<S> readList(final R data, final int from, final int to) {
        // A failing factory must be able to report its error even when the range is huge.
        final S first = valueAt(data, from);
        final List<S> list = new ArrayList<>(to - from);
        list.add(first);
        cursor++;
        for (; cursor < to; cursor++) {
            list.add(valueAt(data, cursor));
        }

        return list;
    }

    /**
     * {@inheritDoc}
     *
     * @throws NullPointerException if the target is null, before any values are created
     * @throws ArrayStoreException if a value cannot be stored in the target's runtime component type.
     *         Previously stored values are consumed. The rejected index remains available for retry.
     */
    @Override
    public <A> A[] toArray(final A[] target) {
        final int len = end - cursor;
        final A[] result = readArray(source, cursor, end, target);
        finish();
        if (result.length > len) {
            result[len] = null;
        }

        return result;
    }

    @SuppressWarnings("unchecked")
    <A> A[] readArray(final R data, final int from, final int to, final A[] target) {
        final int len = to - from;
        A[] result = target;
        int offset = 0;

        if (target.length < len) {
            // Probe the actual value before allocating. A reference row may start with null.
            final S first = valueAt(data, cursor);
            ResultRows.checkElementType(target.getClass().getComponentType(), first);

            result = AbstractMatrix.newDestinationArray(target, len);
            result[0] = (A) first;
            cursor++;
            offset = 1;
        }

        // Advance only after a successful store, so a rejected destination can be retried.
        for (int i = offset; i < len; i++, cursor++) {
            result[i] = (A) valueAt(data, cursor);
        }

        return result;
    }

    private void finish() {
        cursor = end;
        source = null;
    }
}
