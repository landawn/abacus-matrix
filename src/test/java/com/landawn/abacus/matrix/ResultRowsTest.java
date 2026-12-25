package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ResultRowsTest extends MatrixTestSupport {

    private static void awaitBlockedOnMonitor(final Thread worker, final Object monitor) {
        final ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        final int lockIdentity = System.identityHashCode(monitor);
        final long deadline = System.nanoTime() + 10_000_000_000L;

        while (true) {
            final ThreadInfo info = threads.getThreadInfo(worker.threadId());

            if (info != null && info.getThreadState() == Thread.State.BLOCKED && info.getLockInfo() != null
                    && info.getLockInfo().getIdentityHashCode() == lockIdentity) {
                return;
            }

            assertTrue(worker.isAlive() && System.nanoTime() < deadline, "Worker did not block on result monitor (" + worker.getState() + ")");
            Thread.onSpinWait();
        }
    }

    @Nested
    class NewTableTests {

        @ParameterizedTest
        @ValueSource(ints = { 0, 1, 5 })
        void objectTypeAllocatesObjectArrayOfNullRows(final int rowCount) {
            final Object[][] table = ResultRows.newTable(Object.class, rowCount);

            assertSame(Object[][].class, table.getClass());
            assertEquals(rowCount, table.length);
            for (final Object[] row : table) {
                assertNull(row);
            }
        }

        @ParameterizedTest
        @ValueSource(ints = { 0, 1, 4 })
        void typedClassAllocatesTypedArrayOfNullRows(final int rowCount) {
            final String[][] table = ResultRows.newTable(String.class, rowCount);

            assertSame(String[][].class, table.getClass());
            assertEquals(rowCount, table.length);
            for (final String[] row : table) {
                assertNull(row);
            }
        }

        @Test
        void negativeRowCountThrowsNegativeArraySizeException() {
            assertThrows(NegativeArraySizeException.class, () -> ResultRows.newTable(Object.class, -1));
            assertThrows(NegativeArraySizeException.class, () -> ResultRows.newTable(String.class, -1));
        }
    }

    @Nested
    class CheckElementTypeTests {

        @Test
        void acceptsNullAndAssignableInstances() {
            assertDoesNotThrow(() -> ResultRows.checkElementType(String.class, null));
            assertDoesNotThrow(() -> ResultRows.checkElementType(String.class, "ok"));
            assertDoesNotThrow(() -> ResultRows.checkElementType(Number.class, Integer.valueOf(7)));
            assertDoesNotThrow(() -> ResultRows.checkElementType(Object.class, new Object()));
        }

        @Test
        void rejectsIncompatibleValueWithValueClassName() {
            final ArrayStoreException error = assertThrows(ArrayStoreException.class, () -> ResultRows.checkElementType(String.class, Integer.valueOf(42)));
            assertEquals(Integer.class.getName(), error.getMessage());
        }
    }

    @Nested
    class AcquireReferenceRowTests {

        @Test
        void fullWidthAndDisjointBandsAllocateAndShareTypedRows() {
            final String[][] rows = ResultRows.newTable(String.class, 2);

            final String[] fullRow = ResultRows.acquire(rows, 0, 4, 0, 4, String.class);
            assertSame(String[].class, fullRow.getClass());
            assertEquals(4, fullRow.length);
            assertSame(fullRow, rows[0]);

            final String[] firstBand = ResultRows.acquire(rows, 1, 6, 0, 3, String.class);
            assertSame(String[].class, firstBand.getClass());
            assertEquals(6, firstBand.length);
            firstBand[1] = "left";

            final String[] secondBand = ResultRows.acquire(rows, 1, 6, 3, 6, String.class);
            assertSame(firstBand, secondBand);
            secondBand[4] = "right";

            assertSame(firstBand, rows[1]);
            assertNotSame(rows[0], rows[1]);
            assertArrayEquals(new String[] { null, "left", null, null, "right", null }, rows[1]);
        }

        @Test
        void cancelledReferenceAcquireReturnsNullWithoutInstallingRow() {
            final Object[][] rows = ResultRows.newTable(Object.class, 2);
            final AtomicBoolean failed = new AtomicBoolean(true);

            assertNull(ResultRows.acquire(rows, 0, 5, 0, 5, failed, Object.class));
            assertNull(ResultRows.acquire(rows, 1, 5, 0, 2, failed, Object.class));
            assertNull(rows[0]);
            assertNull(rows[1]);

            failed.set(false);
            final Object[] row = ResultRows.acquire(rows, 1, 5, 0, 2, failed, Object.class);
            assertNotNull(row);
            assertSame(Object[].class, row.getClass());
            assertSame(row, ResultRows.acquire(rows, 1, 5, 2, 5, failed, Object.class));
        }

        @Test
        void waitingBandReusesRowInstalledUnderLock() throws Exception {
            final String[][] rows = ResultRows.newTable(String.class, 1);
            final String[] preinstalled = new String[6];
            final AtomicReference<String[]> observed = new AtomicReference<>();

            final Thread worker = new Thread(() -> observed.set(ResultRows.acquire(rows, 0, 6, 3, 6, String.class)));
            synchronized (rows) {
                worker.start();
                awaitBlockedOnMonitor(worker, rows);
                rows[0] = preinstalled;
            }

            worker.join(10_000);
            assertFalse(worker.isAlive());
            assertSame(preinstalled, observed.get());
        }
    }

    @Nested
    class AcquireFactoryRowTests {

        @Test
        void disjointBandsReuseOneRowAndCancelledBandsDoNotAllocate() {
            final int[][] rows = new int[2][];
            final AtomicBoolean failed = new AtomicBoolean();
            final int[] first = ResultRows.acquire(rows, 0, 7, 3, 7, failed, int[]::new);
            first[5] = 42;

            assertSame(first, ResultRows.acquire(rows, 0, 7, 0, 3, failed, size -> {
                throw new AssertionError("Second band allocated a duplicate row");
            }));
            assertEquals(42, rows[0][5]);

            failed.set(true);
            assertNull(ResultRows.acquire(rows, 0, 7, 0, 3, failed, int[]::new));
            assertNull(ResultRows.acquire(rows, 1, 7, 0, 7, failed, int[]::new));
            assertNull(rows[1]);
            assertSame(ResultRows.acquire(rows, 1, 7, 0, 7, null, int[]::new), rows[1]);
            assertNotSame(rows[0], rows[1]);
        }

        @Test
        void overloadWithoutCancellationFlagAllocatesFullAndSplitRows() {
            final long[][] rows = new long[2][];
            final AtomicInteger allocations = new AtomicInteger();

            final long[] full = ResultRows.acquire(rows, 0, 4, 0, 4, len -> {
                allocations.incrementAndGet();
                return new long[len];
            });
            assertSame(full, rows[0]);
            assertEquals(4, full.length);

            final long[] split = ResultRows.acquire(rows, 1, 8, 0, 4, len -> {
                allocations.incrementAndGet();
                return new long[len];
            });
            assertSame(split, ResultRows.acquire(rows, 1, 8, 4, 8, len -> {
                allocations.incrementAndGet();
                return new long[len];
            }));
            assertEquals(2, allocations.get());
        }

        @Test
        void waitingBandDoesNotAllocateWhenCancelledWhileBlockedOnRowLock() throws Exception {
            final int[][] rows = new int[1][];
            final AtomicBoolean failed = new AtomicBoolean();
            final AtomicInteger allocations = new AtomicInteger();
            final AtomicReference<int[]> observed = new AtomicReference<>(new int[0]);

            final Thread worker = new Thread(() -> observed.set(ResultRows.acquire(rows, 0, 8, 0, 4, failed, len -> {
                allocations.incrementAndGet();
                return new int[len];
            })));

            synchronized (rows) {
                worker.start();
                awaitBlockedOnMonitor(worker, rows);
                failed.set(true);
            }

            worker.join(10_000);
            assertFalse(worker.isAlive());
            assertNull(observed.get());
            assertNull(rows[0]);
            assertEquals(0, allocations.get());
        }
    }

    @Nested
    class ConcurrentAcquireTests {

        @Test
        void contendedConcurrentAcquireSharesRowAndHonorsCancellation() throws Exception {
            // Cancelled before acquire returns null without allocating.
            final int[][] cancelled = new int[1][];
            final AtomicBoolean failed = new AtomicBoolean(true);
            assertNull(ResultRows.acquire(cancelled, 0, 128, 0, 64, failed, int[]::new));
            assertNull(cancelled[0]);

            final String[][] cancelledRef = new String[1][];
            assertNull(ResultRows.acquire(cancelledRef, 0, 128, 0, 64, failed, String.class));
            assertNull(cancelledRef[0]);

            // Contended concurrent acquisition of the same split row shares one exact row array safely.
            final int threads = 8;
            final int stripe = 32;
            final int cols = threads * stripe;
            final int[][] intRows = new int[1][];
            final String[][] refRows = new String[1][];
            final AtomicBoolean active = new AtomicBoolean(false);
            final CountDownLatch ready = new CountDownLatch(threads);
            final CountDownLatch go = new CountDownLatch(1);

            final ExecutorService pool = Executors.newFixedThreadPool(threads);
            try {
                final List<Future<int[]>> intFutures = new ArrayList<>();
                final List<Future<String[]>> refFutures = new ArrayList<>();

                for (int t = 0; t < threads; t++) {
                    final int fromCol = t * stripe;
                    final int toCol = fromCol + stripe;
                    intFutures.add(pool.submit((Callable<int[]>) () -> {
                        ready.countDown();
                        go.await();
                        final int[] row = ResultRows.acquire(intRows, 0, cols, fromCol, toCol, active, int[]::new);
                        for (int j = fromCol; j < toCol; j++) {
                            row[j] = j + 1;
                        }
                        return row;
                    }));
                    refFutures.add(pool.submit((Callable<String[]>) () -> {
                        final String[] row = ResultRows.acquire(refRows, 0, cols, fromCol, toCol, active, String.class);
                        for (int j = fromCol; j < toCol; j++) {
                            row[j] = "v" + j;
                        }
                        return row;
                    }));
                }

                ready.await();
                go.countDown();

                final int[] expectedIntRow = intFutures.get(0).get();
                for (final Future<int[]> f : intFutures) {
                    assertSame(expectedIntRow, f.get());
                }
                for (int j = 0; j < cols; j++) {
                    assertEquals(j + 1, expectedIntRow[j]);
                }

                final String[] expectedRefRow = refFutures.get(0).get();
                for (final Future<String[]> f : refFutures) {
                    assertSame(expectedRefRow, f.get());
                }
                for (int j = 0; j < cols; j++) {
                    assertEquals("v" + j, expectedRefRow[j]);
                }
            } finally {
                pool.shutdownNow();
            }
        }
    }
}
