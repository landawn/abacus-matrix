package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

import org.junit.jupiter.api.Test;

class CollectionZipScratchTest extends MatrixTestSupport {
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
        final Matrix<String> shared = Matrices.callWithParallelMode(ParallelMode.AUTO,
                () -> Matrices.zip(matrices, values -> {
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
