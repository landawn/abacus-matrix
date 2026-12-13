package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import org.junit.jupiter.api.Test;

class ExactBandSchedulerTest extends MatrixTestSupport {
    @Test
    void anInterruptedWorkerKeepsItsClaimAndRestoresItsInterrupt() throws InterruptedException {
        checkWindow(null, false);
    }

    @Test
    void aFailedBandWakesWorkersEvenThoughItsRowCanNeverFinish() throws InterruptedException {
        checkWindow(new ArithmeticException("overflow"), false);
    }

    @Test
    void anUndeclaredScratchFailureAlsoWakesWaitingWorkers() throws InterruptedException {
        checkWindow(new IOException("scratch failure"), true);
    }

    // Simulate a callback from a language that does not enforce Java's checked exceptions.
    @SuppressWarnings("unchecked")
    private static <E extends Throwable> void raise(final Throwable failure) throws E {
        throw (E) failure;
    }

    private static void checkWindow(final Throwable failure, final boolean failInScratch) throws InterruptedException {
        // Only one row fits. Hold its first band until the second worker has claimed a band of the next row.
        final int columns = Matrices.MATRIX_MULTIPLY_EXACT_WINDOW_CELLS;
        final CountDownLatch firstEntered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicIntegerArray visited = new AtomicIntegerArray(2);
        final Runnable holdFirstBand = () -> {
            firstEntered.countDown();
            try {
                release.await();
            } catch (final InterruptedException e) {
                throw new AssertionError(e);
            }
            if (failure != null) {
                raise(failure);
            }
        };
        final var scheduler = new Matrices.ExactBandScheduler<>(2, columns, Integer.BYTES, 2, width -> {
            // The second worker starts only after the first has entered the callback.
            if (failInScratch && firstEntered.getCount() != 0) {
                holdFirstBand.run();
            }
            return null;
        }, (scratch, r0, r1, c0, c1) -> {
            if (r0 == 0 && c0 == 0) {
                holdFirstBand.run();
            }
            visited.addAndGet(r0, c1 - c0);
        });

        final AtomicReference<Throwable> firstFailure = new AtomicReference<>();
        final AtomicReference<Throwable> secondFailure = new AtomicReference<>();
        final AtomicBoolean interrupted = new AtomicBoolean();
        final Thread first = Thread.ofPlatform().daemon(true).uncaughtExceptionHandler((t, e) -> firstFailure.set(e)).start(scheduler::work);
        final Thread second = Thread.ofPlatform().daemon(true).uncaughtExceptionHandler((t, e) -> secondFailure.set(e)).unstarted(() -> {
            scheduler.work();
            interrupted.set(Thread.currentThread().isInterrupted());
        });
        try {
            assertTrue(firstEntered.await(5, TimeUnit.SECONDS));
            second.start();
            awaitParked(second);
            assertTrue(visited.get(0) > 0);
            assertEquals(0, visited.get(1));
            if (failure == null) {
                second.interrupt();
                awaitParked(second);
            }
        } finally {
            release.countDown();
            first.join(5000);
            second.join(5000);
        }

        assertFalse(first.isAlive());
        assertFalse(second.isAlive());
        assertSame(failure, firstFailure.get());
        assertNull(secondFailure.get());
        assertEquals(failure == null, interrupted.get());
        if (failure == null) {
            assertEquals(columns, visited.get(0));
        }
        assertEquals(failure == null ? columns : 0, visited.get(1));
    }

    private static void awaitParked(final Thread worker) {
        final long start = System.nanoTime();
        while (worker.isAlive() && (worker.isInterrupted() || worker.getState() != Thread.State.WAITING)
                && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5)) {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
        assertEquals(Thread.State.WAITING, worker.getState());
        assertFalse(worker.isInterrupted());
    }
}
