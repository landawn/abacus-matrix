package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.landawn.abacus.exception.UncheckedInterruptedException;

class MatricesReviewPass32ATest extends MatrixTestSupport {

    /** Far longer than a loaded machine takes to start a worker. Only a failing test waits this long. */
    private static final int TIMEOUT_SECONDS = 30;

    /** Records the threads that run it, and holds each callback until three have joined or one wait has timed out. */
    private static final class ThreadGate {
        private final Set<Thread> threads = ConcurrentHashMap.newKeySet();
        private final CountDownLatch joined = new CountDownLatch(3);
        private final AtomicBoolean gaveUp = new AtomicBoolean();

        double pass(final double value) {
            if (threads.add(Thread.currentThread())) {
                joined.countDown();
            }

            if (joined.getCount() > 0 && !gaveUp.get()) {
                try {
                    if (!joined.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                        gaveUp.set(true);
                    }
                } catch (final InterruptedException e) {
                    throw new AssertionError(e);
                }
            }

            return value;
        }
    }

    @Test
    void aSmallForcedParallelRegionIsNotLimitedToTwoThreads() {
        // The cost of a callback is unknown. Sizing the tasks for a cheap one left a 16 x 16 region with two of them.
        assumeTrue(Matrices.IS_PARALLEL_STREAM_SUPPORTED && Runtime.getRuntime().availableProcessors() > 2, "needs three parallel workers");
        final DoubleMatrix m = DoubleMatrix.random(16, 16, new Random(32));
        final DoubleMatrix copy = m.copy();
        final DoubleMatrix sum = Matrices.zip(List.of(m, m, m), (x, y) -> x + y);
        Matrices.setParallelMode(ParallelMode.FORCE_ON);

        final ThreadGate map = new ThreadGate();
        assertEquals(copy, m.map(map::pass));
        assertTrue(map.threads.size() >= 3, "map: " + map.threads.size());

        final ThreadGate zip = new ThreadGate();
        assertEquals(sum, Matrices.zip(List.of(m, m, m), (x, y) -> zip.pass(x + y)));
        assertTrue(zip.threads.size() >= 3, "zip: " + zip.threads.size());

        final ThreadGate instance = new ThreadGate();
        m.forEachIndices((i, j) -> instance.pass(0));
        assertTrue(instance.threads.size() >= 3, "instance forEachIndices: " + instance.threads.size());

        final ThreadGate explicit = new ThreadGate();
        Matrices.forEachIndices(16, 16, (i, j) -> explicit.pass(0), true);
        assertTrue(explicit.threads.size() >= 3, "static forEachIndices: " + explicit.threads.size());
    }

    @Test
    void callbackBlocksOfSmallRegionsCoverEveryCellOnceAndStayCoarseForLargeOnes() {
        assumeTrue(Matrices.IS_PARALLEL_STREAM_SUPPORTED, "needs parallel streams");
        final int target = Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT;

        for (final int[] shape : new int[][] { { 1, 1 }, { 1, 31 }, { 1, 32 }, { 1, 900 }, { 2, 3 }, { 3, 5 }, { 3, 683 }, { 16, 16 }, { 31, 1 }, { 33, 2 },
                { 900, 1 }, { 300, 300 } }) {
            for (final int cellCost : new int[] { 1, 3, 2000 }) {
                final int rows = shape[0];
                final int columns = shape[1];
                final String label = rows + "x" + columns + " cost " + cellCost;
                final AtomicInteger blocks = new AtomicInteger();
                final java.util.concurrent.atomic.AtomicIntegerArray visits = new java.util.concurrent.atomic.AtomicIntegerArray(rows * columns);

                Matrices.forEachCallbackBlock(5, 5 + rows, 7, 7 + columns, Double.BYTES, cellCost, (r0, r1, c0, c1) -> {
                    blocks.incrementAndGet();
                    for (int i = r0; i < r1; i++) {
                        for (int j = c0; j < c1; j++) {
                            visits.incrementAndGet((i - 5) * columns + j - 7);
                        }
                    }
                });

                for (int cell = 0; cell < visits.length(); cell++) {
                    assertEquals(1, visits.get(cell), label + " cell " + cell);
                }
                if ((long) rows * columns * cellCost <= (long) Matrices.MAX_CALLBACK_BATCH_CELLS * target) {
                    // Larger work is also split into batches, so its actions outnumber its tasks.
                    assertTrue(blocks.get() <= target, label + ": " + blocks.get() + " tasks");
                }
            }
        }

        final AtomicInteger square = new AtomicInteger();
        Matrices.forEachCallbackBlock(16, 16, Double.BYTES, (r0, r1, c0, c1) -> square.incrementAndGet());
        assertEquals(16, square.get());
    }

    /** Too few tasks leave processors idle, and too many cost more to schedule than a cheap callback takes to run. */
    @Test
    void aSmallCallbackRegionGetsAboutOneTaskPerProcessorWhateverItsCellCost() {
        assumeTrue(Matrices.IS_PARALLEL_STREAM_SUPPORTED, "needs parallel streams");
        final int processors = Runtime.getRuntime().availableProcessors();
        final int aim = Math.min(64, Math.max(16, processors));

        // At cost 3, rounding 1,600 * 3 / 24 units up to 67 cells allowed only 23 tasks. The second
        // width leaves a remainder for every processor count, even where 1,600 divides evenly.
        for (final int columns : new int[] { 1600, 33 * aim - 1 }) {
            for (final int cellCost : new int[] { 1, 3 }) {
                final AtomicInteger blocks = new AtomicInteger();
                Matrices.forEachCallbackBlock(0, 1, 0, columns, Double.BYTES, cellCost, (r0, r1, c0, c1) -> blocks.incrementAndGet());

                final String label = blocks.get() + " tasks for " + processors + " processors, " + columns + " columns, cost " + cellCost;
                assertTrue(blocks.get() >= aim && blocks.get() <= 2 * aim, label);
            }
        }
    }

    @Test
    void interruptingTheCallerFailsAParallelOperationButNotASequentialOne() {
        final IntMatrix m = IntMatrix.random(200, 200, new Random(33));
        final IntMatrix expected = m.map(v -> ~v);

        Thread.currentThread().interrupt();
        try {
            assertEquals(expected, m.map(v -> ~v));
        } finally {
            assertTrue(Thread.interrupted());
        }

        assumeTrue(parallelWorkersAvailable(), "needs parallel workers");
        Matrices.setParallelMode(ParallelMode.FORCE_ON);
        final Thread caller = Thread.currentThread();
        final AtomicBoolean first = new AtomicBoolean(true);
        try {
            assertThrows(UncheckedInterruptedException.class, () -> m.map(v -> {
                interruptOnce(caller, first);
                return ~v;
            }));
        } finally {
            assertTrue(Thread.interrupted(), "the interrupt status must be restored");
        }

        assertEquals(expected, m.map(v -> ~v));
    }

    @ParameterizedTest
    @EnumSource(ParallelMode.class)
    void explicitlySequentialTraversalsPreserveTheInterruptUnderAnyPolicy(final ParallelMode mode) {
        Matrices.setParallelMode(mode);
        final IntMatrix m = IntMatrix.wrap(new int[64][64]);
        final AtomicInteger visits = new AtomicInteger();

        Thread.currentThread().interrupt();
        try {
            Matrices.forEachIndices(0, 64, 0, 64, (i, j) -> visits.incrementAndGet(), false);
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(64 * 64, visits.getAndSet(0));
            Matrices.forEachCartesianIndices(m, m, (i, j, k) -> visits.incrementAndGet(), false);
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(64 * 64 * 64, visits.get());
        } finally {
            Thread.interrupted();
        }
    }

    @ParameterizedTest
    @EnumSource(ParallelMode.class)
    void interruptingTheCallerFailsAnExplicitlyParallelTraversalUnderAnyPolicy(final ParallelMode mode) {
        assumeTrue(parallelWorkersAvailable(), "needs parallel workers");
        Matrices.setParallelMode(mode);
        final IntMatrix m = IntMatrix.wrap(new int[64][64]);
        final Thread caller = Thread.currentThread();
        final AtomicBoolean firstPair = new AtomicBoolean(true);
        final AtomicBoolean firstTriple = new AtomicBoolean(true);
        final List<Runnable> traversals = List.of(() -> Matrices.forEachIndices(0, 64, 0, 64, (i, j) -> interruptOnce(caller, firstPair), true),
                () -> Matrices.forEachCartesianIndices(m, m, (i, j, k) -> interruptOnce(caller, firstTriple), true));

        for (final Runnable traversal : traversals) {
            try {
                assertThrows(UncheckedInterruptedException.class, traversal::run);
                assertTrue(caller.isInterrupted(), "the interrupt status must be restored");
            } finally {
                Thread.interrupted();
            }
        }
    }

    /** Interrupts the caller from the first task, and keeps that task running until the waiting caller has noticed. */
    private static void interruptOnce(final Thread caller, final AtomicBoolean first) {
        if (first.compareAndSet(true, false)) {
            caller.interrupt();
            // The wait for this task clears the flag when it notices the interrupt.
            final long start = System.nanoTime();
            while (caller.isInterrupted() && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS)) {
                Thread.onSpinWait();
            }
        }
    }
}
