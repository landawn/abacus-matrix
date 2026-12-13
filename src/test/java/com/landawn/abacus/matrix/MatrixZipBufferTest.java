package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;

class MatrixZipBufferTest extends MatrixTestSupport {
    @Test
    void defaultZipAllowsKeepingEachTypedInputBufferEvenForArrayValuedCells() {
        final int size = 65;
        final int[][][] cells = new int[size][size][1];
        final Matrix<int[]> input = Matrix.wrap(int[].class, cells);
        for (final ParallelMode mode : ParallelMode.values()) {
            Matrices.setParallelMode(mode);
            final Matrix<int[][]> result = Matrices.zip(List.of(input, input), values -> values, int[].class, int[][].class);

            for (int i = 0; i < size; i++) {
                for (int j = 0; j < size; j++) {
                    final int[][] values = result.get(i, j);
                    assertSame(int[][].class, values.getClass());
                    assertEquals(2, values.length);
                    assertSame(cells[i][j], values[0]);
                    assertSame(cells[i][j], values[1]);
                    values[0] = null;
                    assertSame(cells[i][j], input.get(i, j));
                    if (j > 0) {
                        assertNotSame(result.get(i, j - 1), values);
                    }
                }
            }
        }
    }

    @Test
    void oneCellZipRequiresOnlyOneTypedInputBuffer() {
        final Matrix<String> input = Matrix.wrap(String.class, new String[][] { { "value" } });
        final List<Matrix<String>> many = Collections.nCopies(131072, input);
        assertEquals("value", firstValue(List.of(input), true));
        assertEquals("value", firstValue(List.of(input), false));

        if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean threads && threads.isThreadAllocatedMemorySupported()
                && threads.isThreadAllocatedMemoryEnabled()) {
            final long before = threads.getCurrentThreadAllocatedBytes();
            final String shared = firstValue(many, true);
            final long middle = threads.getCurrentThreadAllocatedBytes();
            final String separate = firstValue(many, false);
            final long end = threads.getCurrentThreadAllocatedBytes();
            assertEquals("value", shared);
            assertEquals(shared, separate);
            // A redundant empty template would add at least 512 KiB, regardless of the VM's reference size.
            assertTrue(end - middle < middle - before + 131072, "Extra bytes allocated: " + ((end - middle) - (middle - before)));
        } else {
            assertEquals("value", firstValue(many, false));
        }
    }

    private static String firstValue(final List<Matrix<String>> inputs, final boolean reuse) {
        return Matrices.zip(inputs, values -> values[0], reuse, String.class, String.class).get(0, 0);
    }
}
