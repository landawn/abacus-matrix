package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Random;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.util.stream.LongStream;
import com.landawn.abacus.util.stream.ObjIteratorEx;

/**
 * Review pass 31 of {@link LongMatrix}: the parallel matrix-vector product (rows handed out in groups sized by their work
 * rather than one task per row) and the stream-of-streams iterators (dead {@code null}-row branches removed).
 */
class LongMatrixReviewPass31Test extends MatrixTestSupport {

    @SuppressWarnings("unchecked")
    private static <T> T under(final ParallelMode mode, final Supplier<T> supplier) {
        final Object[] result = new Object[1];
        Matrices.runWithParallelMode(mode, () -> result[0] = supplier.get());
        return (T) result[0];
    }

    private static long[][] randomRows(final Random rnd, final int rowCount, final int columnCount) {
        final long[][] rows = new long[rowCount][columnCount];

        for (final long[] row : rows) {
            for (int j = 0; j < columnCount; j++) {
                row[j] = rnd.nextLong();
            }
        }

        return rows;
    }

    /** The product in wrapping {@code long} arithmetic, ascending inner index. */
    private static long[][] wrappingProduct(final long[][] left, final long[][] right) {
        final int innerCount = right.length;
        final int resultColumnCount = right[0].length;
        final long[][] result = new long[left.length][resultColumnCount];

        for (int i = 0; i < left.length; i++) {
            for (int j = 0; j < resultColumnCount; j++) {
                long sum = 0;

                for (int k = 0; k < innerCount; k++) {
                    sum += left[i][k] * right[k][j];
                }

                result[i][j] = sum;
            }
        }

        return result;
    }

    // ---------------------------------------------------------------------------------------------
    // matrixMultiply: parallel matrix-vector product
    // ---------------------------------------------------------------------------------------------

    @Test
    void parallelMatrixVectorProductMatchesWrappingReferenceForEveryRowGrouping() {
        // Row counts below, at and far above the parallel task target (row groups vs. one task per row), inner
        // dimensions from 1 to above one packed chunk of the right-hand column (65,536), so later chunks accumulate
        // onto earlier ones in parallel too.
        final int[][] shapes = { { 2, 1 }, { 2, 3 }, { 5, 7 }, { 63, 4 }, { 64, 2 }, { 70, 1 }, { 129, 33 }, { 5000, 3 }, { 20000, 8 }, { 3, 70000 },
                { 64, 65537 } };
        final Random rnd = new Random(31);

        for (final int[] shape : shapes) {
            final long[][] left = randomRows(rnd, shape[0], shape[1]);
            final long[][] right = randomRows(rnd, shape[1], 1);
            final long[][] expected = wrappingProduct(left, right);
            final LongMatrix a = LongMatrix.wrap(left);
            final LongMatrix b = LongMatrix.wrap(right);

            final LongMatrix sequential = under(ParallelMode.FORCE_OFF, () -> a.matrixMultiply(b));
            final LongMatrix parallel = under(ParallelMode.FORCE_ON, () -> a.matrixMultiply(b));

            assertEquals(shape[0], parallel.rowCount(), () -> "rows of " + shape[0] + "x" + shape[1]);
            assertEquals(1, parallel.columnCount());

            for (int i = 0; i < shape[0]; i++) {
                final int row = i;
                assertEquals(expected[i][0], sequential.get(i, 0), () -> "sequential " + shape[0] + "x" + shape[1] + " row " + row);
                assertEquals(expected[i][0], parallel.get(i, 0), () -> "parallel " + shape[0] + "x" + shape[1] + " row " + row);
            }
        }
    }

    @Test
    void parallelMatrixVectorProductLeavesOperandsUntouchedAndOwnsItsRows() {
        final long[][] left = { { 1L, 2L }, { 3L, 4L }, { 5L, 6L } };
        final long[][] right = { { 7L }, { 8L } };
        final LongMatrix a = LongMatrix.copyOf(left);
        final LongMatrix b = LongMatrix.copyOf(right);

        final LongMatrix product = under(ParallelMode.FORCE_ON, () -> a.matrixMultiply(b));

        assertArrayEquals(new long[] { 23L, 53L, 83L }, product.columnCopy(0));
        assertEquals(LongMatrix.wrap(left), a);
        assertEquals(LongMatrix.wrap(right), b);

        product.set(0, 0, 0L);
        assertEquals(53L, product.get(1, 0));
    }

    @Test
    void exactOneColumnProductThatCannotOverflowUsesTheSameParallelMatrixVectorPath() {
        // matrixMultiplyExact delegates provably non-overflowing one-column products to matrixMultiply.
        final Random rnd = new Random(32);
        final long[][] left = new long[3000][5];
        final long[][] right = new long[5][1];

        for (final long[] row : left) {
            for (int j = 0; j < row.length; j++) {
                row[j] = rnd.nextInt(2001) - 1000;
            }
        }

        for (final long[] row : right) {
            row[0] = rnd.nextInt(2001) - 1000;
        }

        final long[][] expected = wrappingProduct(left, right);
        final LongMatrix product = under(ParallelMode.FORCE_ON, () -> LongMatrix.wrap(left).matrixMultiplyExact(LongMatrix.wrap(right)));

        for (int i = 0; i < left.length; i++) {
            assertEquals(expected[i][0], product.get(i, 0));
        }
    }

    // ---------------------------------------------------------------------------------------------
    // rowStreams / columnStreams: iterator bulk operations
    // ---------------------------------------------------------------------------------------------

    private static final long[][] DATA = { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L }, { 10L, 11L, 12L } };

    private static List<long[]> arrays(final List<LongStream> streams) {
        return streams.stream().map(LongStream::toArray).toList();
    }

    private static void assertRows(final long[][] expected, final List<long[]> actual) {
        assertEquals(expected.length, actual.size());

        for (int i = 0; i < expected.length; i++) {
            assertArrayEquals(expected[i], actual.get(i));
        }
    }

    @Test
    void rowStreamsIteratorWalksRowsAndThenReportsExhaustion() {
        final LongMatrix m = LongMatrix.wrap(DATA);
        try (var stream = m.rowStreams(1, 3)) {
            final Iterator<LongStream> it = matrixIterator(stream);

            assertTrue(it.hasNext());
            assertArrayEquals(new long[] { 4L, 5L, 6L }, it.next().toArray());
            assertArrayEquals(new long[] { 7L, 8L, 9L }, it.next().toArray());
            assertFalse(it.hasNext());
            assertThrows(NoSuchElementException.class, it::next);
        }
    }

    @Test
    void rowStreamsBulkTerminalsCoverTheRemainingRows() {
        final LongMatrix m = LongMatrix.wrap(DATA);

        assertRows(new long[][] { { 4L, 5L, 6L }, { 7L, 8L, 9L }, { 10L, 11L, 12L } }, arrays(m.rowStreams().skip(1).toList()));
        assertRows(new long[][] { { 10L, 11L, 12L } }, arrays(m.rowStreams(0, 4).skip(3).toList()));
        assertEquals(0, m.rowStreams().skip(4).toList().size());
        assertEquals(0, m.rowStreams().skip(9).toList().size());
        assertEquals(2, m.rowStreams(1, 4).skip(1).count());

        final LongStream[] array = m.rowStreams(1, 4).skip(1).toArray(LongStream[]::new);
        assertEquals(2, array.length);
        assertArrayEquals(new long[] { 7L, 8L, 9L }, array[0].toArray());
        assertArrayEquals(new long[] { 10L, 11L, 12L }, array[1].toArray());
        assertEquals(0, m.rowStreams().skip(4).toArray(LongStream[]::new).length);
    }

    @Test
    void rowStreamsIteratorToArrayFillsSuppliedArrays() {
        final LongMatrix m = LongMatrix.wrap(DATA);

        // Larger than needed: the slot after the last stream is set to null.
        final Object[] larger = { "a", "b", "c", "d" };
        try (var stream = m.rowStreams(2, 4)) {
            final Object[] filled = matrixIterator(stream).toArray(larger);
            assertSame(larger, filled);
            assertArrayEquals(new long[] { 7L, 8L, 9L }, ((LongStream) filled[0]).toArray());
            assertArrayEquals(new long[] { 10L, 11L, 12L }, ((LongStream) filled[1]).toArray());
            assertNull(filled[2]);
            assertEquals("d", filled[3]);
        }

        // Too small: a new array of the same component type.
        try (var stream = m.rowStreams(0, 4)) {
            final LongStream[] grown = matrixIterator(stream).toArray(new LongStream[1]);
            assertEquals(4, grown.length);
            assertRows(DATA, arrays(List.of(grown)));
        }

        // Exhausted: nothing to copy; a non-empty target gets a null terminator at index 0.
        try (var stream = m.rowStreams(3, 4)) {
            final ObjIteratorEx<LongStream> exhausted = matrixIterator(stream);
            exhausted.next().close();
            final Object[] target = { "x" };
            assertSame(target, exhausted.toArray(target));
            assertNull(target[0]);
        }

        // An incompatible component type is still rejected.
        try (var stream = m.rowStreams(0, 4)) {
            assertThrows(ArrayStoreException.class, () -> matrixIterator(stream).toArray(new String[4]));
        }
    }

    @Test
    void columnStreamsIteratorWalksColumnsAndThenReportsExhaustion() {
        final LongMatrix m = LongMatrix.wrap(DATA);
        try (var stream = m.columnStreams(1, 3)) {
            final Iterator<LongStream> it = matrixIterator(stream);

            assertTrue(it.hasNext());
            assertArrayEquals(new long[] { 2L, 5L, 8L, 11L }, it.next().toArray());
            assertArrayEquals(new long[] { 3L, 6L, 9L, 12L }, it.next().toArray());
            assertFalse(it.hasNext());
            assertThrows(NoSuchElementException.class, it::next);
        }
    }

    @Test
    void columnStreamsBulkTerminalsCoverTheRemainingColumns() {
        final LongMatrix m = LongMatrix.wrap(DATA);

        assertRows(new long[][] { { 2L, 5L, 8L, 11L }, { 3L, 6L, 9L, 12L } }, arrays(m.columnStreams().skip(1).toList()));
        assertEquals(0, m.columnStreams().skip(3).toList().size());
        assertEquals(0, m.columnStreams().skip(7).toList().size());
        assertEquals(1, m.columnStreams(0, 3).skip(2).count());

        final LongStream[] array = m.columnStreams().skip(1).toArray(LongStream[]::new);
        assertEquals(2, array.length);
        assertArrayEquals(new long[] { 2L, 5L, 8L, 11L }, array[0].toArray());
        assertArrayEquals(new long[] { 3L, 6L, 9L, 12L }, array[1].toArray());
        assertEquals(0, m.columnStreams().skip(3).toArray(LongStream[]::new).length);
    }

    @Test
    void columnStreamsIteratorToArrayFillsSuppliedArrays() {
        final LongMatrix m = LongMatrix.wrap(DATA);

        final Object[] larger = { "a", "b", "c" };
        try (var stream = m.columnStreams(1, 3)) {
            final Object[] filled = matrixIterator(stream).toArray(larger);
            assertSame(larger, filled);
            assertArrayEquals(new long[] { 2L, 5L, 8L, 11L }, ((LongStream) filled[0]).toArray());
            assertArrayEquals(new long[] { 3L, 6L, 9L, 12L }, ((LongStream) filled[1]).toArray());
            assertNull(filled[2]);
        }

        try (var stream = m.columnStreams(0, 3)) {
            final LongStream[] grown = matrixIterator(stream).toArray(new LongStream[0]);
            assertEquals(3, grown.length);
            assertRows(new long[][] { { 1L, 4L, 7L, 10L }, { 2L, 5L, 8L, 11L }, { 3L, 6L, 9L, 12L } }, arrays(List.of(grown)));
        }

        try (var stream = m.columnStreams(2, 3)) {
            final ObjIteratorEx<LongStream> exhausted = matrixIterator(stream);
            exhausted.next().close();
            final Object[] target = { "x", "y" };
            assertSame(target, exhausted.toArray(target));
            assertNull(target[0]);
            assertEquals("y", target[1]);
        }

        try (var stream = m.columnStreams(0, 3)) {
            assertThrows(ArrayStoreException.class, () -> matrixIterator(stream).toArray(new String[3]));
        }
    }

    @Test
    void streamIteratorsToListAdvanceAndCountAfterPartialConsumption() {
        final LongMatrix m = LongMatrix.wrap(DATA);

        try (var stream = m.rowStreams(0, 4)) {
            final ObjIteratorEx<LongStream> rows = matrixIterator(stream);
            rows.next().close();
            assertRows(new long[][] { { 4L, 5L, 6L }, { 7L, 8L, 9L }, { 10L, 11L, 12L } }, arrays(rows.toList()));
            assertFalse(rows.hasNext());
            assertEquals(0, rows.toList().size());
            assertEquals(0, rows.count());
        }

        try (var stream = m.rowStreams(0, 4)) {
            final ObjIteratorEx<LongStream> advancedRows = matrixIterator(stream);
            advancedRows.advance(2);
            assertArrayEquals(new long[] { 7L, 8L, 9L }, advancedRows.next().toArray());
            assertEquals(1, advancedRows.count());
            assertThrows(NoSuchElementException.class, advancedRows::next);
        }

        try (var stream = m.columnStreams(0, 3)) {
            final ObjIteratorEx<LongStream> columns = matrixIterator(stream);
            columns.next().close();
            assertRows(new long[][] { { 2L, 5L, 8L, 11L }, { 3L, 6L, 9L, 12L } }, arrays(columns.toList()));
            assertFalse(columns.hasNext());
            assertEquals(0, columns.toList().size());
        }

        try (var stream = m.columnStreams(0, 3)) {
            final ObjIteratorEx<LongStream> advancedColumns = matrixIterator(stream);
            advancedColumns.advance(5);
            assertFalse(advancedColumns.hasNext());
            assertEquals(0, advancedColumns.count());
            assertThrows(NoSuchElementException.class, advancedColumns::next);
        }
    }

    @Test
    void degenerateShapesStillYieldOneEmptyInnerStreamPerRowOrColumn() {
        final LongMatrix noColumns = LongMatrix.wrap(new long[3][0]);
        final List<LongStream> rows = noColumns.rowStreams().toList();
        assertEquals(3, rows.size());
        rows.forEach(s -> assertEquals(0, s.count()));

        final LongMatrix noRows = LongMatrix.empty().resize(0, 2);
        final List<LongStream> columns = noRows.columnStreams().toList();
        assertEquals(2, columns.size());
        columns.forEach(s -> assertEquals(0, s.count()));
    }
}
