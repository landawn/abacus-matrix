package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.util.Dataset;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

class MatrixTransferTest extends MatrixTestSupport {

    @Test
    void antiDiagonalCanReadAnyBackingRowEvenWhenTheSavedCellIsNull() {
        final Integer[][] data = { { 1, 2, 3, null }, { 4, 5, 6, 7 }, { 8, 9, 10, 11 }, { 12, 13, 14, 15 }, { 16, 17, 18, 19 } };

        for (int r = 0; r < data.length; r++) {
            final Matrix<Integer> matrix = Matrix.copyOf(Integer.class, data);
            matrix.setAntiDiagonal(matrix.rowView(r));
            assertArrayEquals(data[r], matrix.antiDiagonalCopy());
        }
    }

    @Test
    @SuppressWarnings("deprecation")
    void antiDiagonalKeepsTopToBottomWriteOrderForNarrowBackingRows() {
        final Number[][] data = { { 1, 2.5, 3, 4 }, new Integer[] { 5, 6, 7, 8 }, { 9, 10, 11, 12 }, { 13, 14, 15, 16 } };
        final Matrix<Number> matrix = new Matrix<>(data);

        assertThrows(ArrayStoreException.class, () -> matrix.setAntiDiagonal(matrix.rowView(0)));
        assertArrayEquals(new Number[] { 1, 7, 10, 13 }, matrix.antiDiagonalCopy());
    }

    @Test
    void columnMajorArrayCanReuseAnyLiveRowAfterPartialReads() {
        for (final int rows : new int[] { 1, 2, 3 }) {
            final int columns = 9;
            final Integer[][] data = new Integer[rows][columns];
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < columns; c++) {
                    data[r][c] = 10 * r + c;
                }
            }

            for (int from = 0; from <= columns - 3; from++) {
                for (int r = 0; r < rows; r++) {
                    for (int skip = 0; skip <= rows * 3; skip++) {
                        final Matrix<Integer> matrix = Matrix.copyOf(Integer.class, data);
                        final Integer[] expected = data[r].clone();
                        final int length = rows * 3 - skip;
                        for (int k = 0; k < length; k++) {
                            expected[k] = data[(skip + k) % rows][from + (skip + k) / rows];
                        }
                        if (length < columns) {
                            expected[length] = null;
                        }

                        try (var stream = matrix.columnMajorStream(from, from + 3)) {
                            final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                            iterator.advance(skip);
                            final Integer[] destination = matrix.rowView(r);
                            assertSame(destination, iterator.toArray(destination));
                            assertArrayEquals(expected, destination);
                            assertFalse(iterator.hasNext());
                        }
                    }
                }
            }
        }
    }

    @Test
    void groupedIteratorCommitsOnlySuccessfulStoresAndCanRetryAfterFailure() {
        // A heterogeneous factory makes the second store fail even after the first has passed
        // the runtime type probe. Cover both a newly allocated array and a supplied array.
        final Number[] data = { 0, 1, 2.5, 3 };
        for (final int capacity : new int[] { 0, 4 }) {
            try (Stream<Number> groups = IndexedStreamIterator.stream(data, 1, data.length, (values, index) -> values[index])) {
                final ObjIteratorEx<Number> iterator = matrixIterator(groups);
                final Integer[] target = new Integer[capacity];
                assertThrows(NullPointerException.class, () -> iterator.toArray((Number[]) null));
                assertThrows(ArrayStoreException.class, () -> iterator.toArray(target));
                if (capacity > 0) {
                    assertArrayEquals(new Integer[] { 1, null, null, null }, target);
                }
                assertArrayEquals(new Number[] { 2.5, 3 }, iterator.toArray(new Number[0]));
                assertFalse(iterator.hasNext());
            }
        }
    }

    @Test
    void groupedSkipReportsOnlyUnsatisfiedRequestsWithoutCreatingGroups() {
        try (Stream<Integer> groups = IndexedStreamIterator.stream(1, 3, 6, (source, index) -> {
            throw new AssertionError("Skipping must not create groups");
        })) {
            final IndexedStreamIterator<?, ?> iterator = (IndexedStreamIterator<?, ?>) matrixIterator(groups);
            assertFalse(iterator.advanceReportingEnd(-1));
            assertFalse(iterator.advanceReportingEnd(0));
            assertFalse(iterator.advanceReportingEnd(1));
            assertTrue(iterator.hasNext());
            assertFalse(iterator.advanceReportingEnd(2));
            assertFalse(iterator.hasNext());
            assertFalse(iterator.advanceReportingEnd(0));
            assertTrue(iterator.advanceReportingEnd(Long.MAX_VALUE));
        }
    }

    @Test
    void columnMajorOverlapOnlyBuffersTheVisitedPartOfOneRow() {
        if (!(ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean threads) || !threads.isThreadAllocatedMemorySupported()
                || !threads.isThreadAllocatedMemoryEnabled()) {
            return;
        }

        final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[8][65536]);
        final Integer[] row = matrix.rowView(0);
        try (var warmup = matrix.columnMajorStream(0, 8192)) {
            matrixIterator(warmup).toArray(row);
        }
        try (var stream = matrix.columnMajorStream(0, 8192)) {
            final ObjIteratorEx<Integer> iterator = matrixIterator(stream);

            // With either 4- or 8-byte references, one row slice fits comfortably within 128 KiB.
            // Buffering the whole 65536-cell result would require at least 256 KiB.
            final long before = threads.getCurrentThreadAllocatedBytes();
            iterator.toArray(row);
            final long allocated = threads.getCurrentThreadAllocatedBytes() - before;
            assertTrue(allocated < 131072, "Allocated " + allocated + " bytes");
        }
    }

    @Test
    @SuppressWarnings("deprecation")
    void failedColumnMajorStoreLeavesTheRejectedValueAtTheCursor() {
        final Number[][] data = { new Integer[] { 1, 2, 3, 4 }, { 5, 6.5, 7, 8 } };
        final Matrix<Number> matrix = new Matrix<>(data);
        try (var stream = matrix.columnMajorStream(0, 2)) {
            final ObjIteratorEx<Number> iterator = matrixIterator(stream);

            assertThrows(ArrayStoreException.class, () -> iterator.toArray(matrix.rowView(0)));
            assertArrayEquals(new Integer[] { 1, 5, 2, 4 }, data[0]);
            assertEquals(6.5, iterator.next());
            assertFalse(iterator.hasNext());
        }
    }

    @Test
    @SuppressWarnings("deprecation") // Covariant backing rows can reject individual stores.
    void resumingAfterAFailedAliasedCopyReadsTheLiveRow() {
        final Number[][] data = { { 1, 2.5, 3, 4 }, new Integer[] { 5, 6, 7, 8 } };
        final Matrix<Number> matrix = new Matrix<>(data);
        try (Stream<Number> stream = matrix.columnMajorStream(0, 2)) {
            final ObjIteratorEx<Number> iterator = matrixIterator(stream);
            assertThrows(ArrayStoreException.class, () -> iterator.toArray(matrix.rowView(1)));
            assertArrayEquals(new Integer[] { 1, 5, 7, 8 }, data[1]);
            // Resume at the failed store. The temporary copy protects only that call,
            // so the next value comes from column 1 as changed by the successful prefix.
            assertEquals(List.of(2.5, 5), iterator.toList());
        }
    }

    @Test
    void transposedDatasetOwnsWideColumnsAndSharesCellObjects() {
        for (final int width : new int[] { 8192, 8193 }) {
            final Object[] row = new Object[width];
            final Object marker = new Object();
            row[width - 1] = marker;
            final Dataset dataset = Matrix.wrap(Object.class, row).toTransposedDataset(List.of("values"));

            row[width - 1] = null;
            assertEquals(width, dataset.size());
            assertSame(marker, dataset.getColumn("values").get(width - 1));
            dataset.set(0, 0, marker);
            assertNull(row[0]);
        }
    }

    @Test
    void booleanIteratorsValidateBeforeConsumptionAndAllowEmptyNarrowDestinations() {
        final BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] { { true, false }, { false, true } });
        final List<Supplier<Stream<Boolean>>> streams = List.of(matrix::mainDiagonalStream, matrix::antiDiagonalStream, matrix::rowMajorStream,
                matrix::columnMajorStream, () -> matrix.columnStreams().findFirst().orElseThrow());
        final Boolean[][] expected = { { true }, { false }, { false, false, true }, { false, false, true }, { false } };

        for (int i = 0; i < streams.size(); i++) {
            try (Stream<Boolean> stream = streams.get(i).get()) {
                final ObjIteratorEx<Boolean> iterator = matrixIterator(stream);
                assertThrows(NullPointerException.class, () -> iterator.toArray((Boolean[]) null));
                assertThrows(ArrayStoreException.class, () -> iterator.toArray(new String[0]));
                iterator.advance(1);
                final Boolean[] remaining = iterator.toArray(new Boolean[0]);
                assertArrayEquals(expected[i], remaining);
                assertFalse(iterator.hasNext());
                final String[] empty = { "before", "tail" };
                assertSame(empty, iterator.toArray(empty));
                assertArrayEquals(new String[] { null, "tail" }, empty);
                assertEquals(List.of(), iterator.toList());
            }
        }
    }
}
