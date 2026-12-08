package com.landawn.abacus.matrix;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Makes one worker of a parallel exact product fail, first while making its scratch (which can run out of memory) and
 * then in the kernel, and prints whether the failure reached the caller and how many workers were left running.
 * {@code ExactProductAndRenderingFixesTest} runs it in a child JVM: the workers are counted by the threads running
 * {@code Matrices.ExactBandScheduler} code, which is exact only when no other product runs in the same JVM.
 *
 * <p>A block that never finishes keeps the window of rows from moving, so the other workers must stop too. The result
 * is wider than the window, so it keeps one row in progress, and the other workers soon wait for the failed block. Each
 * line of output reads {@code <where>: <outcome>, workers left <count>}.</p>
 */
public final class FailingExactProducts {

    private FailingExactProducts() {
    }

    /** Counts the live threads running {@code Matrices.ExactBandScheduler} code. */
    private static long schedulerThreadCount() {
        return Thread.getAllStackTraces()
                .values()
                .stream()
                .filter(stack -> Arrays.stream(stack).anyMatch(frame -> frame.getClassName().startsWith(Matrices.class.getName() + "$ExactBandScheduler")))
                .count();
    }

    /**
     * Runs both failures, then halts, so that workers left running cannot keep this JVM alive: exiting would run a
     * shutdown hook that waits for the stream threads, the very ones that may never finish.
     *
     * @param args ignored
     * @throws InterruptedException if interrupted while waiting
     */
    public static void main(final String[] args) throws InterruptedException {
        for (final boolean inScratch : new boolean[] { true, false }) {
            final String where = inScratch ? "making scratch" : "in the kernel";
            final OutOfMemoryError injected = new OutOfMemoryError("injected failure " + where);
            final AtomicBoolean failed = new AtomicBoolean();
            final AtomicReference<Throwable> thrown = new AtomicReference<>();

            final Thread caller = new Thread(() -> {
                try {
                    Matrices.matrixMultiplyExactInParallel(64, 1_800_000, Integer.BYTES, chunkWidth -> {
                        if (inScratch && !failed.getAndSet(true)) {
                            throw injected;
                        }

                        return new long[1];
                    }, (scratch, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> {
                        if (!inScratch && !failed.getAndSet(true)) {
                            throw injected;
                        }

                        long sum = scratch[0];

                        for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                            sum += (long) j * fromRowIndex ^ j;
                        }

                        scratch[0] = sum;
                    });
                } catch (final Throwable e) {
                    thrown.set(e);
                }
            });

            caller.setDaemon(true);
            caller.start();
            caller.join(TimeUnit.MINUTES.toMillis(1));

            String outcome;

            if (caller.isAlive()) {
                outcome = "still running after a minute";
            } else {
                boolean found = false;

                for (Throwable t = thrown.get(); t != null && !found; t = t.getCause()) {
                    found = t == injected;
                }

                outcome = found ? "reported" : "not reported: " + thrown.get();
            }

            // The workers have stopped once no thread runs scheduler code; give them a moment to get there.
            final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);

            while (schedulerThreadCount() > 0 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }

            System.out.println(where + ": " + outcome + ", workers left " + schedulerThreadCount());
        }

        System.out.flush();
        Runtime.getRuntime().halt(0);
    }
}
