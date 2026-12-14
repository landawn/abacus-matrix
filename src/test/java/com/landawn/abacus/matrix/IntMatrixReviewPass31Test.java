package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Random;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.util.stream.IntStream;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

/**
 * Review pass 31 tests for {@link IntMatrix}: the direct and packed matrix-vector paths of
 * {@link IntMatrix#matrixMultiplyExact(IntMatrix)} (values, cancellation across chunks of partial sums outside the
 * int range, overflow reporting, and the bounded column copy, sequential and parallel, including columns of several
 * chunks that rows go through in groups), and the per-row and per-column stream iterators after their dead
 * {@code null}-backing branches were removed.
 */
class IntMatrixReviewPass31Test extends MatrixTestSupport {

    private static final ParallelMode[] MODES = { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON };

    /**
     * The chunk length IntMatrix packs a right-hand column in; inner dimensions around it cross a chunk boundary, and a
     * column of several chunks is gone through by rows in groups (sequentially of 1, 2, 4, ... rows).
     */
    private static final int CHUNK = 1 << 16;

    @SuppressWarnings("unchecked")
    private static <T> T under(final ParallelMode mode, final Supplier<T> supplier) {
        final Object[] result = new Object[1];
        Matrices.runWithParallelMode(mode, () -> result[0] = supplier.get());
        return (T) result[0];
    }

    /**
     * Left and right operands whose largest elements make {@code long} accumulation necessary (so the exact product takes
     * its {@code long} path) while every finished cell still fits in an {@code int}: the one large left element of each
     * row meets a small right element, and the one large right element meets small left elements.
     */
    private static IntMatrix[] fitsInLongOperands(final Random random, final int rowCount, final int innerCount) {
        final int[][] left = new int[rowCount][innerCount];
        final int[][] right = new int[innerCount][1];

        for (final int[] row : left) {
            for (int k = 0; k < innerCount; k++) {
                row[k] = random.nextInt(7) - 3;
            }

            row[innerCount - 1] = 50_000;
        }

        for (int k = 0; k < innerCount; k++) {
            right[k][0] = random.nextInt(7) - 3;
        }

        right[0][0] = -50_000;

        return new IntMatrix[] { IntMatrix.wrap(left), IntMatrix.wrap(right) };
    }

    @Test
    public void exactMatrixVectorProductMatchesWidenedProduct() {
        final Random random = new Random(31);
        final int[][] shapes = { { 2, 2 }, { 300, 300 }, { 9_000, 3 }, { 5, CHUNK - 1 }, { 5, CHUNK }, { 5, CHUNK + 1 }, { 3, 2 * CHUNK + 5 } };

        for (final int[] shape : shapes) {
            final IntMatrix[] operands = fitsInLongOperands(random, shape[0], shape[1]);
            final IntMatrix left = operands[0];
            final IntMatrix right = operands[1];
            final LongMatrix expected = left.matrixMultiplyWidened(right);

            for (final ParallelMode mode : MODES) {
                final IntMatrix product = under(mode, () -> left.matrixMultiplyExact(right));

                assertEquals(shape[0], product.rowCount());
                assertEquals(1, product.columnCount());

                for (int i = 0; i < shape[0]; i++) {
                    assertEquals(expected.get(i, 0), product.get(i, 0), mode + " " + shape[0] + "x" + shape[1] + " row " + i);
                }

                // Every result row is its own array.
                if (shape[0] > 1) {
                    assertTrue(product.rowView(0) != product.rowView(1));
                }
            }
        }
    }

    @Test
    public void exactMatrixVectorProductKeepsPartialSumsOutsideIntRangeThatCancelAcrossChunks() {
        // Rows 0, 2, 3, 5 and 6 sum to +/-65536 * 2.5e9 in the first half and cancel exactly in the second.
        // Rows 1 and 4 alternate, finishing at 50_000. Sequentially row 0 reads the column directly and
        // the groups of 2 and 4 rows carry partial sums outside int from one packed chunk to the next.
        final int rowCount = 7;
        final int innerCount = 2 * CHUNK;
        final int[][] left = new int[rowCount][innerCount];
        final int[][] right = new int[innerCount][1];

        for (int k = 0; k < innerCount; k++) {
            right[k][0] = 50_000;

            for (int i = 0; i < rowCount; i++) {
                left[i][k] = switch (i % 3) {
                    case 0 -> k < CHUNK ? 50_000 : -50_000;
                    case 1 -> k % 2 == 0 ? 50_000 : -50_000;
                    default -> k < CHUNK ? -50_000 : 50_000;
                };
            }
        }

        left[1][0] = 50_001; // rows 1 and 4 finish at 50_000, inside int
        left[4][0] = 50_001;

        final IntMatrix a = IntMatrix.wrap(left);
        final IntMatrix b = IntMatrix.wrap(right);

        for (final ParallelMode mode : MODES) {
            final IntMatrix product = under(mode, () -> a.matrixMultiplyExact(b));

            assertArrayEquals(new int[] { 0, 50_000, 0, 0, 50_000, 0, 0 }, product.columnCopy(0), mode.toString());
        }
    }

    @Test
    public void exactVectorChecksTheLastSingleRowAfterAPackedGroup() {
        // With one term beyond the first chunk, sequential groups have 1, 2 and 1 rows.
        // The last row must read the whole column even though a packed buffer is available.
        final int[][] left = new int[4][CHUNK + 1];
        final int[][] right = new int[CHUNK + 1][1];
        for (int i = 0; i < left.length; i++) {
            left[i][0] = left[i][CHUNK] = 50_000;
            left[i][1] = i;
        }
        right[0][0] = 50_000;
        right[1][0] = 1;
        right[CHUNK][0] = -50_000;

        final IntMatrix a = IntMatrix.wrap(left);
        final IntMatrix b = IntMatrix.wrap(right);
        assertArrayEquals(new int[] { 0, 1, 2, 3 }, under(ParallelMode.FORCE_OFF, () -> a.matrixMultiplyExact(b)).columnCopy(0));

        a.set(3, CHUNK, 0);
        assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_OFF, () -> a.matrixMultiplyExact(b)));
    }

    @Test
    public void exactMatrixVectorProductPacksTheColumnInBoundedChunks() {
        // Packing this entire column would require 4 MiB. Sequentially both groups have one
        // row and need no buffer. In parallel the two rows can share a 256 KiB chunk.
        final int innerCount = 1 << 20;
        final int[][] left = new int[2][innerCount];
        final int[][] right = new int[innerCount][1];
        left[0][0] = 50_000;
        left[1][1] = 2;
        right[0][0] = 1;
        right[1][0] = 1;
        final IntMatrix a = IntMatrix.wrap(left);
        final IntMatrix b = IntMatrix.wrap(right);
        for (final ParallelMode mode : MODES) {
            // Warm up so that class loading and compilation are not counted.
            under(mode, () -> a.matrixMultiplyExact(b));

            final IntMatrix[] product = new IntMatrix[1];
            final long[] allocated = allocatedBy(() -> product[0] = under(mode, () -> a.matrixMultiplyExact(b)));

            assertArrayEquals(new int[] { 50_000, 2 }, product[0].columnCopy(0), mode.toString());

            if (allocated != null) {
                // Leave room for worker scheduling in parallel, but detect even one packed chunk for direct reads.
                final long budget = mode == ParallelMode.FORCE_OFF ? (long) CHUNK * Integer.BYTES / 2 : (long) CHUNK * Integer.BYTES + (2 << 20);
                assertTrue(allocated[0] < budget, mode + ": allocated " + allocated[0] + " bytes, expected less than " + budget);
            }
        }
    }

    @Test
    public void exactMatrixVectorProductReportsIntegerOverflowInAnyRow() {
        final Random random = new Random(7);

        for (final int innerCount : new int[] { 2, 300, CHUNK + 3 }) {
            for (final boolean overflowInLastRow : new boolean[] { false, true }) {
                final IntMatrix[] operands = fitsInLongOperands(random, 50, innerCount);
                final IntMatrix left = operands[0];
                final IntMatrix right = operands[1];
                final int overflowingRow = overflowInLastRow ? 49 : 0;

                // -50_000 * right[0][0] = -50_000 * -50_000 = 2.5e9 does not fit in an int, and no other term remains.
                for (int k = 0; k < innerCount; k++) {
                    left.set(overflowingRow, k, 0);
                }

                left.set(overflowingRow, 0, -50_000);

                assertEquals(2_500_000_000L, left.matrixMultiplyWidened(right).get(overflowingRow, 0));

                for (final ParallelMode mode : MODES) {
                    final ArithmeticException e = assertThrows(ArithmeticException.class, () -> under(mode, () -> left.matrixMultiplyExact(right)),
                            mode + " k=" + innerCount);
                    assertEquals("integer overflow", e.getMessage());
                }
            }
        }
    }

    @Test
    public void exactMatrixVectorProductOfSeveralChunksMatchesWidenedProductAndReportsOverflowInAnyRow() {
        // Sequentially the first row is direct, then groups of 2, 4 and 4 rows share four packed chunks per group.
        final int rowCount = 11;
        final int innerCount = 3 * CHUNK + 3;
        final IntMatrix[] operands = fitsInLongOperands(new Random(3_131), rowCount, innerCount);
        final IntMatrix left = operands[0];
        final IntMatrix right = operands[1];
        final LongMatrix expected = left.matrixMultiplyWidened(right);

        for (final ParallelMode mode : MODES) {
            final IntMatrix product = under(mode, () -> left.matrixMultiplyExact(right));

            for (int i = 0; i < rowCount; i++) {
                assertEquals(expected.get(i, 0), product.get(i, 0), mode + " row " + i);
            }
        }

        // The first row, the first row of the third sequential group, and the last row.
        for (final int overflowingRow : new int[] { 0, 3, rowCount - 1 }) {
            final int[] saved = left.rowCopy(overflowingRow);

            // -50_000 * right[0][0] = -50_000 * -50_000 = 2.5e9 does not fit in an int, and no other term remains.
            for (int k = 0; k < innerCount; k++) {
                left.set(overflowingRow, k, 0);
            }

            left.set(overflowingRow, 0, -50_000);

            for (final ParallelMode mode : MODES) {
                final ArithmeticException e = assertThrows(ArithmeticException.class, () -> under(mode, () -> left.matrixMultiplyExact(right)),
                        mode + " row " + overflowingRow);
                assertEquals("integer overflow", e.getMessage());
            }

            for (int k = 0; k < innerCount; k++) {
                left.set(overflowingRow, k, saved[k]);
            }
        }
    }

    @Test
    public void exactMatrixVectorProductAtIntBoundariesMatchesWidenedProduct() {
        // Cells finishing exactly at Integer.MAX_VALUE and Integer.MIN_VALUE fit; one past either does not.
        // 32_767 * 65_536 + 65_535 * 1 == Integer.MAX_VALUE and -32_768 * 65_536 == Integer.MIN_VALUE.
        final IntMatrix b = IntMatrix.wrap(new int[][] { { 65_536 }, { 1 } });
        final IntMatrix fits = IntMatrix.wrap(new int[][] { { 32_767, 65_535 }, { -32_768, 0 }, { 1, -1 } });

        for (final ParallelMode mode : MODES) {
            assertArrayEquals(new int[] { Integer.MAX_VALUE, Integer.MIN_VALUE, 65_535 }, under(mode, () -> fits.matrixMultiplyExact(b)).columnCopy(0));
        }

        for (final int[] overflowingRow : new int[][] { { 32_767, 65_536 }, { -32_768, -1 } }) {
            final IntMatrix overflows = IntMatrix.wrap(new int[][] { { 1, 1 }, overflowingRow });

            for (final ParallelMode mode : MODES) {
                assertEquals("integer overflow",
                        assertThrows(ArithmeticException.class, () -> under(mode, () -> overflows.matrixMultiplyExact(b))).getMessage());
            }
        }
    }

    @Test
    public void rowStreamsIteratorConsumesRowsAfterSkipAndAfterExhaustion() {
        final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });

        final List<IntStream> tail = m.rowStreams().skip(1).toList();
        assertEquals(2, tail.size());
        assertArrayEquals(new int[] { 3, 4 }, tail.get(0).toArray());
        assertArrayEquals(new int[] { 5, 6 }, tail.get(1).toArray());

        final IntStream[] array = m.rowStreams().skip(2).toArray(IntStream[]::new);
        assertEquals(1, array.length);
        assertArrayEquals(new int[] { 5, 6 }, array[0].toArray());

        assertTrue(m.rowStreams().skip(3).toList().isEmpty());
        assertEquals(0, m.rowStreams().skip(5).toArray(IntStream[]::new).length);
        assertEquals(2, m.rowStreams(1, 3).count());

        final ObjIteratorEx<IntStream> it = iterator(m.rowStreams(1, 3));
        assertArrayEquals(new int[] { 3, 4 }, it.next().toArray());
        assertArrayEquals(new int[] { 5, 6 }, it.next().toArray());
        assertFalse(it.hasNext());
        assertThrows(NoSuchElementException.class, it::next);
        assertTrue(it.toList().isEmpty());
        assertEquals(0, it.toArray(new IntStream[0]).length);

        final ObjIteratorEx<IntStream> partial = iterator(m.rowStreams());
        assertArrayEquals(new int[] { 1, 2 }, partial.next().toArray());
        final IntStream[] rest = partial.toArray(new IntStream[3]);
        assertArrayEquals(new int[] { 3, 4 }, rest[0].toArray());
        assertArrayEquals(new int[] { 5, 6 }, rest[1].toArray());
        assertEquals(null, rest[2]);
        assertFalse(partial.hasNext());
        assertTrue(partial.toList().isEmpty());

        final ObjIteratorEx<IntStream> listed = iterator(m.rowStreams());
        listed.advance(1);
        final List<IntStream> listedRest = listed.toList();
        assertEquals(2, listedRest.size());
        assertArrayEquals(new int[] { 5, 6 }, listedRest.get(1).toArray());
        assertThrows(NoSuchElementException.class, listed::next);
    }

    @SuppressWarnings({ "deprecation", "unchecked" })
    private static ObjIteratorEx<IntStream> iterator(final Stream<IntStream> streams) {
        // A matrix's stream of streams iterates the matrix's own iterator.
        return (ObjIteratorEx<IntStream>) streams.iterator();
    }

    @Test
    public void columnStreamsIteratorConsumesColumnsAfterSkipAndAfterExhaustion() {
        final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });

        final List<IntStream> tail = m.columnStreams().skip(1).toList();
        assertEquals(2, tail.size());
        assertArrayEquals(new int[] { 2, 5 }, tail.get(0).toArray());
        assertArrayEquals(new int[] { 3, 6 }, tail.get(1).toArray());

        final IntStream[] array = m.columnStreams().skip(2).toArray(IntStream[]::new);
        assertEquals(1, array.length);
        assertArrayEquals(new int[] { 3, 6 }, array[0].toArray());

        assertTrue(m.columnStreams().skip(3).toList().isEmpty());
        assertEquals(0, m.columnStreams().skip(5).toArray(IntStream[]::new).length);
        assertEquals(2, m.columnStreams(0, 2).count());

        final ObjIteratorEx<IntStream> it = iterator(m.columnStreams(1, 3));
        assertArrayEquals(new int[] { 2, 5 }, it.next().toArray());
        assertArrayEquals(new int[] { 3, 6 }, it.next().toArray());
        assertFalse(it.hasNext());
        assertThrows(NoSuchElementException.class, it::next);
        assertTrue(it.toList().isEmpty());
        assertEquals(0, it.toArray(new IntStream[0]).length);

        final ObjIteratorEx<IntStream> partial = iterator(m.columnStreams());
        assertArrayEquals(new int[] { 1, 4 }, partial.next().toArray());
        final IntStream[] rest = partial.toArray(new IntStream[3]);
        assertArrayEquals(new int[] { 2, 5 }, rest[0].toArray());
        assertArrayEquals(new int[] { 3, 6 }, rest[1].toArray());
        assertEquals(null, rest[2]);
        assertFalse(partial.hasNext());

        final ObjIteratorEx<IntStream> listed = iterator(m.columnStreams());
        listed.advance(1);
        final List<IntStream> listedRest = listed.toList();
        assertEquals(2, listedRest.size());
        assertArrayEquals(new int[] { 3, 6 }, listedRest.get(1).toArray());
        assertThrows(NoSuchElementException.class, listed::next);

        // Rowless and columnless shapes still produce one empty inner stream per column or row.
        assertEquals(3, IntMatrix.empty().resize(0, 3).columnStreams().toList().size());
        assertEquals(2, IntMatrix.wrap(new int[2][0]).rowStreams().toList().size());
    }
}
