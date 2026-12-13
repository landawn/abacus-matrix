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
 * Lazily creates one non-null value per index in a validated range. The iterator's
 * {@link #count()} and {@link #advance(long)} run in constant time without invoking the
 * factory. Downstream stream operations may still call {@link #next()} for skipped values.
 * The factory must not capture the matrix or its rows, so clearing the source on exhaustion
 * releases the iterator's only reference to the data.
 *
 * @param <R> the source or dimensions used to create each value, omitted for index-only factories
 * @param <S> the value type
 */
final class IndexedStreamIterator<R, S> extends ObjIteratorEx<S> {
    /**
     * Creates a non-null value on demand, using only the supplied source and immutable metadata.
     * A failed array store or factory call leaves the current index available for another attempt.
     */
    @FunctionalInterface
    interface Factory<R, S> {
        S create(R source, int index);
    }

    private R source;
    private int cursor;
    private final int end;
    private final Factory<R, S> factory;

    private IndexedStreamIterator(final R source, final int from, final int to, final Factory<R, S> factory) {
        this.source = source;
        cursor = from;
        end = to;
        this.factory = factory;
    }

    /** Returns a lazy stream over the already validated index range {@code [from, to)}. */
    static <R, S> Stream<S> stream(final R source, final int from, final int to, final Factory<R, S> factory) {
        return from == to ? Stream.empty() : Stream.of(new IndexedStreamIterator<>(source, from, to, factory));
    }

    @Override
    public boolean hasNext() {
        return cursor < end;
    }

    @Override
    public S next() {
        if (cursor >= end) {
            throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
        }

        final S value = factory.create(source, cursor);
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

        // A failing factory must be able to report its error even when the range is huge.
        final S first = factory.create(source, cursor);
        final List<S> list = new ArrayList<>(end - cursor);
        list.add(first);
        cursor++;
        for (; cursor < end; cursor++) {
            list.add(factory.create(source, cursor));
        }

        finish();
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
    @SuppressWarnings("unchecked")
    public <A> A[] toArray(final A[] target) {
        final int len = end - cursor;
        A[] result = target;
        int offset = 0;

        if (target.length < len) {
            // Check the actual value before allocating a potentially huge array. A caller
            // may supply an array of a concrete stream subtype.
            final S first = factory.create(source, cursor);
            if (!target.getClass().getComponentType().isInstance(first)) {
                throw new ArrayStoreException(first.getClass().getName());
            }

            result = AbstractMatrix.newDestinationArray(target, len);
            result[0] = (A) first;
            cursor++;
            offset = 1;
        }

        // Advance only after a successful store, so a rejected destination can be retried.
        for (int i = offset; i < len; i++, cursor++) {
            result[i] = (A) factory.create(source, cursor);
        }

        finish();
        if (result.length > len) {
            result[len] = null;
        }

        return result;
    }

    private void finish() {
        cursor = end;
        source = null;
    }
}
