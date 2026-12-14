package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

class CollectionZipScratchTest extends MatrixTestSupport {
    // With 2^19 inputs the 8 MiB budget allows 16 byte[], 4 int[] or 2 double[] buffers.
    // Give each zip one more cell than its limit so an uncapped dispatcher would exceed it.
    private static final int INPUTS = 1 << 19;

    @Test
    void byteInputsKeepTheirFullTaskBudgetForWiderResults() {
        final var bytes = Collections.nCopies(INPUTS, ByteMatrix.range((byte) 0, (byte) 17));
        final IntMatrix expected = IntMatrix.range(0, 17);

        checkSharedBuffers(16, expected, buffers -> Matrices.zipToInt(bytes, values -> {
            buffers.add(values);
            return (int) values[INPUTS - 1];
        }, true));
        checkSharedBuffers(16, expected.boxed(), buffers -> Matrices.zipToObj(bytes, values -> {
            buffers.add(values);
            return (int) values[INPUTS - 1];
        }, true, Integer.class));
    }

    @Test
    void intInputsUseTheSameTaskBudgetForAllResultTypes() {
        final IntMatrix data = IntMatrix.range(0, 5);
        final var ints = Collections.nCopies(INPUTS, data);

        checkSharedBuffers(4, data.toLongMatrix(), buffers -> Matrices.zipToLong(ints, values -> {
            buffers.add(values);
            return (long) values[INPUTS - 1];
        }, true));
        checkSharedBuffers(4, data.toDoubleMatrix(), buffers -> Matrices.zipToDouble(ints, values -> {
            buffers.add(values);
            return (double) values[INPUTS - 1];
        }, true));
        checkSharedBuffers(4, data.boxed(), buffers -> Matrices.zipToObj(ints, values -> {
            buffers.add(values);
            return values[INPUTS - 1];
        }, true, Integer.class));
    }

    @Test
    void doubleInputsLimitTasksEvenForSmallerResultCells() {
        final DoubleMatrix data = DoubleMatrix.wrap(new double[] { 0, 1, 2 });
        final var doubles = Collections.nCopies(INPUTS, data);

        checkSharedBuffers(2, data.boxed(), buffers -> Matrices.zipToObj(doubles, values -> {
            buffers.add(values);
            return values[INPUTS - 1];
        }, true, Double.class));
    }

    private static void checkSharedBuffers(final int tasks, final Object expected, final Function<Set<Object>, ?> zip) {
        // One buffer per scheduled block, even when the same worker runs multiple blocks.
        final Set<Object> buffers = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
        assertEquals(expected, Matrices.callWithParallelMode(ParallelMode.FORCE_ON, () -> zip.apply(buffers)));
        assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED ? tasks : 1, buffers.size());
    }

    @Test
    void arrayZipCreatesASharedTableOnlyWhenTwoTasksFit() {
        // Exactly two long[] buffers fit at the boundary. One more input forces a single task.
        final LongMatrix first = LongMatrix.newBlankResult(3, 4);
        final AtomicInteger tables = new AtomicInteger();
        final double[][] shared = new double[3][];
        final double[][] local = new double[3][];
        for (final int inputs : new int[] { INPUTS, INPUTS + 1 }) {
            final double[][] result = Matrices.zipArrayBlocks(first, Double.BYTES, inputs, rows -> {
                assertEquals(first.rowCount(), rows);
                tables.incrementAndGet();
                return shared;
            }, (table, r0, r1, c0, c1, traversal, batch) -> {
                if (inputs == INPUTS) {
                    assertSame(shared, table);
                    return table;
                }
                assertNull(table);
                assertEquals(0, r0);
                assertEquals(first.rowCount(), r1);
                assertEquals(0, c0);
                assertEquals(first.columnCount(), c1);
                return local;
            });
            assertSame(inputs == INPUTS ? shared : local, result);
            assertEquals(1, tables.get());
        }
    }

    @Test
    void cancellationBatchingUsesTheReducedTaskLimit() {
        // At 32,768 long inputs the budget permits 32 tasks. Sixteen cells are exactly
        // at the polling threshold. A seventeenth exceeds it only with the reduced limit.
        final int inputs = 1 << 15;
        final AtomicInteger cells = new AtomicInteger();
        final double[][] shared = new double[1][];
        final var result = Matrices.zipArrayBlocks(LongMatrix.range(0, 16), Double.BYTES, inputs, rows -> shared, (table, r0, r1, c0, c1, traversal, batch) -> {
            assertSame(shared, table);
            assertNull(traversal);
            assertEquals(0, batch);
            cells.addAndGet((r1 - r0) * (c1 - c0));
            return table;
        });
        assertSame(shared, result);
        assertEquals(16, cells.get());

        final var failed = new AtomicReference<Matrices.ParallelIndexTraversal>();
        final IllegalStateException failure = new IllegalStateException("stop");
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> Matrices.zipArrayBlocks(LongMatrix.range(0, 17), Double.BYTES, inputs, rows -> shared, (table, r0, r1, c0, c1, traversal, batch) -> {
                    assertSame(shared, table);
                    assertNotNull(traversal);
                    assertEquals(1, batch);
                    if (failed.compareAndSet(null, traversal)) {
                        throw failure;
                    }
                    assertSame(failed.get(), traversal);
                    return table;
                })));

        // Check the next batch explicitly so the test is independent of worker scheduling.
        failed.get().visitCallbackBlock(0, 1, 0, 1, 1, (r0, r1, c0, c1) -> fail("Started another batch after zip failure"));
    }

    @Test
    void wideInputArraysLimitParallelTasksWithoutLosingCells() {
        // Each callback array takes 1 MiB. Track identities only, since a task may
        // overwrite its own buffer as soon as a callback returns.
        final int inputs = 1 << 17;
        final LongMatrix matrix = LongMatrix.range(0, 24).reshape(3, 8);
        final Set<long[]> buffers = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));

        final DoubleMatrix result = Matrices.callWithParallelMode(ParallelMode.FORCE_ON,
                () -> Matrices.zipToDouble(Collections.nCopies(inputs, matrix), values -> {
                    buffers.add(values);
                    assertEquals(inputs, values.length);
                    assertEquals(values[0], values[inputs - 1]);
                    values[0] = -1;
                    return (double) values[inputs - 1];
                }, true));

        assertEquals(matrix.toDoubleMatrix(), result);
        assertTrue(buffers.size() <= 8, () -> "Allocated " + buffers.size() + " buffers of 1 MiB each");
    }

    @Test
    void longInputWidthSetsTheBudgetEvenWhenTheOutputUsesSmallerCells() {
        // Two long[] buffers would exceed the budget. Sizing them as result references would allow three.
        final int inputs = (1 << 19) + 1;
        final LongMatrix matrix = LongMatrix.wrap(new long[] { 1, 2 }, new long[] { 3, 4 });
        final Set<long[]> buffers = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));

        final Matrix<Integer> result = Matrices.callWithParallelMode(ParallelMode.FORCE_ON,
                () -> Matrices.zipToObj(Collections.nCopies(inputs, matrix), values -> {
                    buffers.add(values);
                    return Math.toIntExact(values[inputs - 1]);
                }, true, Integer.class));

        assertEquals(1, buffers.size());
        assertEquals(Matrix.wrap(Integer.class, new Integer[] { 1, 2 }, new Integer[] { 3, 4 }), result);
    }

    @Test
    void oneVeryLargeBufferStillAllowsProgressAndUnsharedInputsStayIndependent() {
        final int inputs = (1 << 19) + 1;
        final Matrix<String> data = Matrix.wrap(String.class, new String[] { "a", "b" });
        final var matrices = Collections.nCopies(inputs, data);

        final Set<String[]> buffers = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
        final Matrix<String> shared = Matrices.callWithParallelMode(ParallelMode.AUTO, () -> Matrices.zip(matrices, values -> {
            buffers.add(values);
            return values[0] + values[inputs - 1];
        }, true, String.class, String.class));
        assertEquals(1, buffers.size());
        assertArrayEquals(new String[] { "aa", "bb" }, shared.rowView(0));

        final Matrix<String[]> separate = Matrices.callWithParallelMode(ParallelMode.FORCE_ON,
                () -> Matrices.zip(matrices, values -> values, false, String.class, String[].class));
        assertNotSame(separate.get(0, 0), separate.get(0, 1));
        assertEquals("a", separate.get(0, 0)[inputs - 1]);
        assertEquals("b", separate.get(0, 1)[inputs - 1]);
    }
}
