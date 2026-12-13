package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

import org.junit.jupiter.api.Test;

class ParallelIndexTraversalTest extends MatrixTestSupport {
    @Test
    void emptyBlocksStillValidateBothRangesAndExecutionArguments() {
        final Matrices.BlockAction<RuntimeException> unexpected = (r0, r1, c0, c1) -> {
            throw new AssertionError("Empty block");
        };
        Matrices.forEachBlockInParallel(1, 1, 2, Integer.MAX_VALUE, 1, 1, unexpected);
        Matrices.forEachBlockInParallel(1, Integer.MAX_VALUE, 2, 2, 1, 1, unexpected);
        assertThrows(IndexOutOfBoundsException.class, () -> Matrices.forEachBlockInParallel(1, 1, 3, 2, 1, 1, unexpected));
        assertThrows(IndexOutOfBoundsException.class, () -> Matrices.forEachBlockInParallel(2, 1, 3, 3, 1, 1, unexpected));
        assertThrows(IllegalArgumentException.class, () -> Matrices.forEachBlockInParallel(0, 0, 0, 0, 0, 1, unexpected));
        assertThrows(IllegalArgumentException.class, () -> Matrices.forEachBlockInParallel(0, 0, 0, 0, 1, 0, unexpected));
        assertThrows(IllegalArgumentException.class, () -> Matrices.forEachBlockInParallel(0, 0, 0, 0, 1, 1, null));
    }

    @Test
    void aFailingCallbackCancelsBothRowGroupsAndWideColumnBands() {
        final int end = Integer.MAX_VALUE;
        final int limit = Matrices.MAX_CALLBACK_BATCH_CELLS;
        for (final int width : new int[] { 1, 17, limit, limit + 1 }) {
            final var traversal = new Matrices.ParallelIndexTraversal();
            final IOException failure = new IOException("callback");
            final AtomicInteger batches = new AtomicInteger();
            traversal.visitCallbackBlock(end - limit - 1, end, end - width, end, (r0, r1, c0, c1) -> {
                assertEquals(1, batches.incrementAndGet());
                assertTrue((long) (r1 - r0) * (c1 - c0) <= limit);
                // Simulate another worker failing while this worker is inside the first batch.
                assertSame(failure, assertThrows(IOException.class, () -> traversal.visitCallbackBlock(0, 1, 0, 1, (a, b, c, d) -> {
                    throw failure;
                })));
            });
            assertEquals(1, batches.get());
        }
    }

    @Test
    void callbackBatchesCoverEveryCellOnceIncludingTheLastPartialRowOrColumn() {
        final int limit = Matrices.MAX_CALLBACK_BATCH_CELLS;
        for (final int width : new int[] { 7, limit, limit + 3 }) {
            final int height = width == 7 ? limit : 3;
            final int r = Integer.MAX_VALUE - height;
            final int c = Integer.MAX_VALUE - width;
            final AtomicInteger next = new AtomicInteger();
            new Matrices.ParallelIndexTraversal().visitCallbackBlock(r, r + height, c, c + width, (r0, r1, c0, c1) -> {
                assertTrue((long) (r1 - r0) * (c1 - c0) <= limit);
                for (int i = r0; i < r1; i++) {
                    for (int j = c0; j < c1; j++) {
                        assertEquals(next.getAndIncrement(), (i - r) * width + (j - c));
                    }
                }
            });
            assertEquals(height * width, next.get());
        }
    }

    @Test
    void dispatcherSplitsAGroupJustAboveTheBatchingThresholdOnAnyProcessorCount() {
        // The scheduler has one more full-width row than tasks. Its largest group
        // therefore needs two batches, regardless of the machine's processor count.
        final int rows = Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT + 1;
        final int columns = Matrices.MAX_CALLBACK_BATCH_CELLS;
        final AtomicIntegerArray visits = new AtomicIntegerArray(rows);
        Matrices.forEachCallbackBlock(rows, columns, Integer.BYTES, (r0, r1, c0, c1) -> {
            assertEquals(r0 + 1, r1);
            assertEquals(0, c0);
            assertEquals(columns, c1);
            visits.incrementAndGet(r0);
        });
        for (int i = 0; i < rows; i++) {
            assertEquals(1, visits.get(i));
        }
    }

    @Test
    void largeMapsUpdatesAndZipsCanReuseRowsAcrossBatches() {
        Matrices.setParallelMode(ParallelMode.FORCE_ON);
        final int width = (1 << 20) + 97;
        final IntMatrix values = IntMatrix.range(0, width);
        final IntMatrix mapped = values.map(x -> x + 2);
        values.updateAll(x -> x + 1);
        final IntMatrix combined = Matrices.zip(List.of(values, mapped), Integer::sum);
        final IntMatrix restored = combined.zipWith(values, (left, right) -> left - right);
        assertEquals(mapped, restored);
        for (int i = 0; i < width; i++) {
            assertEquals(2 * i + 3, combined.get(0, i));
        }
    }

    @Test
    void callbackFailureStopsAnAlreadyRunningBlockAtTheNextBatch() {
        final var traversal = new Matrices.ParallelIndexTraversal();
        final IOException failure = new IOException("stop");
        final AtomicInteger calls = new AtomicInteger();
        final int end = Integer.MAX_VALUE;
        traversal.visitBlock(0, 2, end - 100000, end, (i, j) -> {
            if (calls.incrementAndGet() == 1) {
                // Interleave two blocks deterministically, independent of pool size or scheduling.
                assertSame(failure, assertThrows(IOException.class, () -> traversal.visitBlock(2, 4, 0, 1, (x, y) -> {
                    throw failure;
                })));
            }
        });
        assertTrue(calls.get() > 0 && calls.get() <= 1024);
        traversal.visitBlock(4, 6, 0, 1, (i, j) -> {
            throw new AssertionError("started a block after cancellation");
        });
    }

    @Test
    void errorsAlsoCancelTheInnerAndOuterLoopsOfAProduct() {
        final var traversal = new Matrices.ParallelIndexTraversal();
        final AssertionError failure = new AssertionError("stop");
        final AtomicInteger calls = new AtomicInteger();
        traversal.visitProduct(1, 3, 4, 100000, Matrices.ProductOrder.IJK, (x, y, z) -> {
            if (calls.incrementAndGet() == 1) {
                assertSame(failure, assertThrows(AssertionError.class, () -> traversal.visitProduct(0, 1, 5, 8, Matrices.ProductOrder.JIK, (i, j, k) -> {
                    throw failure;
                })));
            }
        });
        assertTrue(calls.get() > 0 && calls.get() <= 1024);
    }

    @Test
    void aFailureOutsideTheJavaExceptionHierarchyAlsoStopsOtherBatches() {
        final Throwable failure = new Throwable("callback");
        final var indices = new Matrices.ParallelIndexTraversal();
        final var product = new Matrices.ParallelIndexTraversal();
        final var blocks = new Matrices.ParallelIndexTraversal();

        assertSame(failure, assertThrows(Throwable.class, () -> indices.visitBlock(0, 1, 0, 1, (i, j) -> throwUnchecked(failure))));
        assertSame(failure,
                assertThrows(Throwable.class, () -> product.visitProduct(0, 1, 1, 1, Matrices.ProductOrder.IJK, (i, j, k) -> throwUnchecked(failure))));
        assertSame(failure, assertThrows(Throwable.class, () -> blocks.visitCallbackBlock(0, 1, 0, 1, (r0, r1, c0, c1) -> throwUnchecked(failure))));

        // Run the next batch explicitly so the check is independent of thread scheduling.
        final AtomicInteger calls = new AtomicInteger();
        indices.visitBlock(1, 2, 0, 1, (i, j) -> calls.incrementAndGet());
        product.visitProduct(1, 2, 1, 1, Matrices.ProductOrder.IJK, (i, j, k) -> calls.incrementAndGet());
        blocks.visitCallbackBlock(1, 2, 0, 1, (r0, r1, c0, c1) -> calls.incrementAndGet());
        assertEquals(0, calls.get());
    }

    // JVM callbacks written in languages without checked exceptions can throw Throwable directly.
    @SuppressWarnings("unchecked")
    private static <E extends Throwable> void throwUnchecked(final Throwable failure) throws E {
        throw (E) failure;
    }

    @Test
    void aBatchNearTheLargestIndexIncludesEveryPositionExactlyOnce() {
        final int end = Integer.MAX_VALUE;
        final int start = end - 2051;
        final AtomicIntegerArray visits = new AtomicIntegerArray(end - start);
        Matrices.forEachIndices(end - 1, end, start, end, (i, j) -> {
            assertEquals(end - 1, i);
            visits.incrementAndGet(j - start);
        }, true);
        for (int j = 0; j < visits.length(); j++) {
            assertEquals(1, visits.get(j));
        }
    }

    @Test
    void productLoopsPreserveSequentialDimensionOrderAndAscendingKPerOutputCell() {
        for (int rows = 1; rows <= 3; rows++) {
            for (int common = 1; common <= 3; common++) {
                for (int columns = 1; columns <= 3; columns++) {
                    checkProduct(rows, common, columns);
                }
            }
        }
        checkProduct(2, 2051, 3);
        checkProduct(3, 2, 2051);
        checkProduct(2051, 3, 2);
    }

    private static void checkProduct(final int rows, final int common, final int columns) {
        final IntMatrix a = IntMatrix.wrap(new int[rows][common]);
        final IntMatrix b = IntMatrix.wrap(new int[common][columns]);
        final List<List<Integer>> actual = new ArrayList<>();
        Matrices.forEachCartesianIndices(a, b, (i, j, k) -> actual.add(List.of(i, k, j)), false);

        // Stable sort gives the tie order i, k, j. Build the expected sequence independently.
        final int[] sizes = { rows, common, columns };
        final List<Integer> order = new ArrayList<>(List.of(0, 1, 2));
        order.sort(Comparator.comparingInt(axis -> sizes[axis]));
        final List<List<Integer>> expected = new ArrayList<>();
        final int[] index = new int[3];
        for (int p = 0; p < rows * common * columns; p++) {
            int rest = p;
            for (int axis = 2; axis >= 0; axis--) {
                final int d = order.get(axis);
                index[d] = rest % sizes[d];
                rest /= sizes[d];
            }
            expected.add(List.of(index[0], index[1], index[2]));
        }
        assertEquals(expected, actual);

        final AtomicIntegerArray counts = new AtomicIntegerArray(rows * columns);
        Matrices.forEachCartesianIndices(a, b, (i, j, k) -> assertEquals(k, counts.getAndIncrement(i * columns + j)), true);
        for (int p = 0; p < counts.length(); p++) {
            assertEquals(common, counts.get(p));
        }
    }
}
