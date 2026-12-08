package com.landawn.abacus.matrix;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import com.landawn.abacus.TestBase;

/** Starts each test with the public default policy and restores the caller's thread-local state. */
abstract class MatrixTestSupport extends TestBase {

    private ParallelMode previousParallelMode;

    @BeforeEach
    final void preserveParallelMode() {
        previousParallelMode = Matrices.getParallelMode();
        Matrices.setParallelMode(ParallelMode.FORCE_OFF);
    }

    @AfterEach
    final void restoreParallelMode() {
        Matrices.setParallelMode(previousParallelMode);
    }

    /**
     * Whether a parallel path really runs on worker threads: parallel streams are available and there is more than one
     * processor. Otherwise the parallel paths run their blocks on the calling thread.
     */
    static boolean parallelWorkersAvailable() {
        return Matrices.IS_PARALLEL_STREAM_SUPPORTED && Runtime.getRuntime().availableProcessors() > 1;
    }

    /**
     * Runs {@code action} and returns the bytes that every thread, and every thread but the caller, allocated meanwhile.
     * The action runs whether or not the JVM can measure that; if it cannot, the result is {@code null}.
     */
    static long[] allocatedBy(final Runnable action) {
        final java.lang.management.ThreadMXBean bean = java.lang.management.ManagementFactory.getThreadMXBean();

        if (!(bean instanceof final com.sun.management.ThreadMXBean threads) || !threads.isThreadAllocatedMemorySupported()
                || !threads.isThreadAllocatedMemoryEnabled()) {
            action.run();
            return null;
        }

        final long caller = Thread.currentThread().threadId();
        final long[] idsBefore = threads.getAllThreadIds();
        final long[] bytesBefore = threads.getThreadAllocatedBytes(idsBefore);
        action.run();
        final long[] idsAfter = threads.getAllThreadIds();
        final long[] bytesAfter = threads.getThreadAllocatedBytes(idsAfter);
        final long[] allocated = new long[2];

        for (int i = 0; i < idsAfter.length; i++) {
            long before = 0;

            for (int k = 0; k < idsBefore.length; k++) {
                if (idsBefore[k] == idsAfter[i]) {
                    before = Math.max(0, bytesBefore[k]);
                    break;
                }
            }

            final long delta = Math.max(0, bytesAfter[i] - before);
            allocated[0] += delta;

            if (idsAfter[i] != caller) {
                allocated[1] += delta;
            }
        }

        return allocated;
    }
}
