package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Random;
import java.util.concurrent.atomic.AtomicIntegerArray;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.util.IntIterator;
import com.landawn.abacus.util.InternalUtil;

/**
 * Review pass 31, {@link Matrices} up to the zip helpers for {@link IntMatrix}: the parallel-mode, block and product
 * helpers, {@code newMatrixArray}, the index traversals and their iterators, n-ary stacking and the {@link ByteMatrix}
 * zips.
 */
class MatricesReviewPass31ATest extends MatrixTestSupport {

    // ---- mapIndices / mapIndicesToInt iterators ----

    @Test
    void exhaustedMapIndicesIteratorsReportTheFamilyNoSuchElementMessage() {
        // Every other iterator of the matrix family reports InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX; these two threw a
        // NoSuchElementException without a message.
        final Iterator<Integer> objects = Matrices.mapIndices(1, 2, (i, j) -> i + j, false).iterator();
        objects.next();
        objects.next();
        assertEquals(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX, assertThrows(NoSuchElementException.class, objects::next).getMessage());

        final IntIterator ints = Matrices.mapIndicesToInt(2, 1, (i, j) -> i + j, false).iterator();
        ints.nextInt();
        ints.nextInt();
        assertEquals(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX, assertThrows(NoSuchElementException.class, ints::nextInt).getMessage());

        // Also after a skip past the end, and for a sub-region.
        final Iterator<String> region = Matrices.mapIndices(1, 3, 2, 4, (i, j) -> i + "," + j, false).skip(4).iterator();
        assertEquals(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX, assertThrows(NoSuchElementException.class, region::next).getMessage());
    }

    // ---- static forEachIndices: block shapes ----

    /** Runs the block split of {@link Matrices#forEachBlockInParallel} and returns its blocks, sorted, as {fromRow, toRow, fromColumn, toColumn}. */
    private static List<int[]> blocksOf(final int fromRow, final int toRow, final int fromColumn, final int toColumn, final int elementBytes) {
        final List<int[]> blocks = Collections.synchronizedList(new ArrayList<>());
        Matrices.forEachBlockInParallel(fromRow, toRow, fromColumn, toColumn, elementBytes, (r0, r1, c0, c1) -> blocks.add(new int[] { r0, r1, c0, c1 }));
        final List<int[]> sorted = new ArrayList<>(blocks);
        sorted.sort(Comparator.<int[]> comparingInt(b -> b[0]).thenComparingInt(b -> b[2]));
        return sorted;
    }

    @Test
    void parallelStaticForEachIndicesMayCutARegionIntoTwoFullHeightColumnBands() {
        // The static forEachIndices uses the blocks of forEachBlockInParallel with 8-byte cells. Its documentation listed
        // only groups of whole rows and column bands of a single row, but a short region too small for two row groups that
        // each reach the minimum work is cut into two full-height column bands when that leaves the larger smaller half.
        final List<int[]> blocks = blocksOf(5, 8, 10, 810, Long.BYTES);

        if (Matrices.IS_PARALLEL_STREAM_SUPPORTED) {
            assertEquals(2, blocks.size());
            assertArrayEquals(new int[] { 5, 8, 10, 410 }, blocks.get(0));
            assertArrayEquals(new int[] { 5, 8, 410, 810 }, blocks.get(1));
        } else {
            // Without parallel streams, the whole region is one block on the calling thread.
            assertEquals(1, blocks.size());
            assertArrayEquals(new int[] { 5, 8, 10, 810 }, blocks.get(0));
        }

        // And forEachIndices visits every position of that region exactly once.
        final AtomicIntegerArray visits = new AtomicIntegerArray(3 * 800);
        Matrices.forEachIndices(5, 8, 10, 810, (i, j) -> visits.incrementAndGet((i - 5) * 800 + j - 10), true);

        for (int cell = 0; cell < visits.length(); cell++) {
            assertEquals(1, visits.get(cell), "cell " + cell);
        }
    }

    // ---- newMatrixArray ----

    @Test
    void newMatrixArrayAllocatesDistinctObjectRowsOnBothSidesOfTheEightRowSwitch() {
        // The Object path's condition "rowCount == 0 || rowCount <= 8" had a redundant first clause.
        for (final int rows : new int[] { 0, 1, 8, 9, 20 }) {
            final Object[][] array = Matrices.newMatrixArray(rows, 3, Object.class);
            assertEquals(Object[][].class, array.getClass());
            assertEquals(rows, array.length);

            for (int i = 0; i < rows; i++) {
                assertEquals(Object[].class, array[i].getClass());
                assertEquals(3, array[i].length);

                if (i > 0) {
                    assertNotSame(array[i - 1], array[i]);
                }
            }
        }

        assertNotSame(Matrices.newMatrixArray(0, 3, Object.class), Matrices.newMatrixArray(0, 3, Object.class));
    }

    // ---- n-ary stacking ----

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void naryStackOfIncompatibleStorageEitherRejectsMixedClassesOrResolvesTheGenericElementType() {
        // Incompatible storage is either mixed matrix classes (rejected) or Matrix inputs with differing element types
        // (resolved left to right); the pairwise-fold fallback after the class check was unreachable and is gone.
        final Matrix<Integer> ints = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 } });
        final Matrix<Long> longs = Matrix.wrap(Long.class, new Long[][] { { 3L, 4L } });
        final IntMatrix primitive = IntMatrix.wrap(new int[][] { { 5, 6 } });

        final IllegalArgumentException mixed = assertThrows(IllegalArgumentException.class,
                () -> Matrices.stackVertically((List) Arrays.asList(ints, longs, primitive)));
        assertEquals("Cannot stack matrices of different types: matrices[0] is " + Matrix.class.getName() + " but matrices[2] is " + IntMatrix.class.getName(),
                mixed.getMessage());
        assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally((List) Arrays.asList(primitive, ints)));

        // Dimension errors still come first.
        final IntMatrix wide = IntMatrix.wrap(new int[][] { { 1, 2, 3 } });
        assertTrue(assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically((List) Arrays.asList(ints, wide))).getMessage()
                .startsWith("Column count mismatch"));

        final Matrix<Number> vertical = (Matrix) Matrices.stackVertically((List) Arrays.asList(ints, longs));
        assertEquals(2, vertical.rowCount());
        assertEquals(Integer.valueOf(1), vertical.get(0, 0));
        assertEquals(Long.valueOf(4L), vertical.get(1, 1));
        assertTrue(Number.class.isAssignableFrom(vertical.elementType()), vertical.elementType().getName());

        final Matrix<Number> horizontal = (Matrix) Matrices.stackHorizontally((List) Arrays.asList(ints, longs, ints));
        assertEquals(6, horizontal.columnCount());
        assertEquals(Long.valueOf(3L), horizontal.get(0, 2));
        assertSame(vertical.elementType(), horizontal.elementType());
    }

    // ---- matrixMultiplyInParallel ----

    /** Runs the block split of {@link Matrices#matrixMultiplyInParallel} and returns its blocks, checking every cell is covered once. */
    private static List<int[]> productBlocksOf(final int rows, final int columns, final int elementBytes) {
        final List<int[]> blocks = Collections.synchronizedList(new ArrayList<>());
        final AtomicIntegerArray visits = new AtomicIntegerArray(rows * columns);

        Matrices.matrixMultiplyInParallel(rows, columns, elementBytes, (fromRow, toRow, fromColumn, toColumn) -> {
            blocks.add(new int[] { fromRow, toRow, fromColumn, toColumn });

            for (int i = fromRow; i < toRow; i++) {
                for (int j = fromColumn; j < toColumn; j++) {
                    visits.incrementAndGet(i * columns + j);
                }
            }
        });

        for (int cell = 0; cell < rows * columns; cell++) {
            assertEquals(1, visits.get(cell), rows + "x" + columns + " cell " + cell);
        }

        return blocks;
    }

    @Test
    void tallProductsRunAsAboutTheTargetNumberOfRowGroupsRatherThanOneTaskPerRow() {
        // One task per result row cost more per row than a narrow row's whole product, so a parallel 1000000 x 4 by 4 x 2
        // product ran slower than the sequential one. Tall products now get MATRIX_MULTIPLY_TARGET_TASK_COUNT groups of
        // consecutive full-width rows, whose sizes differ by at most one row.
        final int target = Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT;

        if (!Matrices.IS_PARALLEL_STREAM_SUPPORTED) {
            // Without parallel streams, every product is one block on the calling thread.
            for (final int[] shape : new int[][] { { target, 2 }, { 20_000, 2 }, { target - 1, 1000 } }) {
                final List<int[]> blocks = productBlocksOf(shape[0], shape[1], Double.BYTES);
                assertEquals(1, blocks.size(), shape[0] + " x " + shape[1]);
                assertArrayEquals(new int[] { 0, shape[0], 0, shape[1] }, blocks.get(0), shape[0] + " x " + shape[1]);
            }

            return;
        }

        for (final int rows : new int[] { target, target + 1, 3 * target + 5, 20_000 }) {
            final List<int[]> blocks = productBlocksOf(rows, 2, Double.BYTES);
            assertEquals(target, blocks.size(), rows + " rows");
            int fewest = Integer.MAX_VALUE;
            int most = 0;

            for (final int[] block : blocks) {
                assertEquals(0, block[2]);
                assertEquals(2, block[3]);
                fewest = Math.min(fewest, block[1] - block[0]);
                most = Math.max(most, block[1] - block[0]);
            }

            assertTrue(most - fewest <= 1, rows + " rows: groups of " + fewest + " to " + most + " rows");
        }

        // Fewer rows than the target are still split into column bands, one row each.
        for (final int[] block : productBlocksOf(target - 1, 1000, Double.BYTES)) {
            assertEquals(1, block[1] - block[0]);
        }
    }

    @Test
    void groupedTallProductsEqualTheSequentialProductBitForBit() {
        final Random random = new Random(31);
        final int rows = 3 * Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT + 7;
        final double[][] left = new double[rows][5];

        for (final double[] row : left) {
            for (int k = 0; k < row.length; k++) {
                row[k] = (random.nextDouble() - 0.5) * Math.pow(10, random.nextInt(21) - 10);
            }
        }

        final DoubleMatrix a = DoubleMatrix.wrap(left);
        final DoubleMatrix b = DoubleMatrix.random(5, 3, random);
        final IntMatrix ia = IntMatrix.random(rows, 4, random);
        final IntMatrix ib = IntMatrix.random(4, 2, random);

        final DoubleMatrix sequential = a.matrixMultiply(b);
        final IntMatrix intSequential = ia.matrixMultiply(ib);
        final DoubleMatrix[] parallel = new DoubleMatrix[1];
        final IntMatrix[] intParallel = new IntMatrix[1];
        Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> {
            parallel[0] = a.matrixMultiply(b);
            intParallel[0] = ia.matrixMultiply(ib);
        });

        assertEquals(sequential, parallel[0]);
        assertEquals(intSequential, intParallel[0]);
    }
}
