package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class MatricesUtilityContractTest extends MatrixTestSupport {

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void typedStacksDiagnosePrimitiveMatricesInRawCollectionsByIndex() {
        final List mixed = List.of(Matrix.wrap(Integer.class, new Integer[][] { { 1 } }), IntMatrix.wrap(new int[][] { { 2 } }));
        final var vertical = assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(mixed, Object.class));
        final var horizontal = assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(mixed, Object.class));
        assertEquals(vertical.getMessage(), horizontal.getMessage());
        assertTrue(vertical.getMessage().contains("matrices[1]"));
        assertTrue(vertical.getMessage().contains("IntMatrix"));
    }

    @Test
    void blankReferenceTablesPreserveArrayValuedTypesAndOwnTheirEmptyRows() {
        final int[][][][] backing = Matrices.newMatrixArray(2, 0, int[][].class);
        assertEquals(int[][][][].class, backing.getClass());
        assertNotSame(backing[0], backing[1]);

        final Matrix<int[][]> blank = Matrix.newBlankResult(int[][].class, 2, 0);
        assertEquals(int[][][].class, blank.rowView(0).getClass());
        assertNotSame(blank.rowView(0), blank.rowView(1));
        assertNotSame(backing[0], blank.rowView(0));
    }

    @ParameterizedTest
    @EnumSource(ParallelMode.class)
    void narrowTriplesAndWiderCachedFoldsKeepTheirEncounterOrder(final ParallelMode mode) {
        Matrices.setParallelMode(mode);
        final var narrow = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
        final var triple = Matrices.zip(List.of(narrow, narrow, narrow), (left, right) -> 10 * left + right);
        assertArrayEquals(new int[] { 111, 222 }, triple.rowView(0));
        assertArrayEquals(new int[] { 333, 444 }, triple.rowView(1));

        final var wide = IntMatrix.wrap(new int[][] { { 1, 2, 3, 4 } }).boxed();
        final var folded = Matrices.zip(Collections.nCopies(4, wide), (left, right) -> 10 * left + right, Integer.class);
        assertArrayEquals(new Integer[] { 1111, 2222, 3333, 4444 }, folded.rowView(0));
    }

    @Test
    void veryLargeSequentialFoldsDoNotAllocateASecondSnapshotSizedBuffer() {
        final int count = (1 << 20) + 1;
        final var narrow = Collections.nCopies(count, IntMatrix.wrap(new int[][] { { 1 } }));
        final var wide = Collections.nCopies(count, IntMatrix.wrap(new int[][] { { 1, 2, 3, 4 } }));
        final Runnable check = () -> assertArrayEquals(new int[] { count, count * 2, count * 3, count * 4 },
                Matrices.zip(wide, Integer::sum).rowView(0));
        check.run();
        // Compare with a single column so this also works when object references occupy eight bytes.
        final long[] baseline = allocatedBy(() -> assertEquals(count, Matrices.zip(narrow, Integer::sum).get(0, 0)));
        final long[] measured = allocatedBy(check);
        if (baseline != null && measured != null) {
            final long extra = (measured[0] - measured[1]) - (baseline[0] - baseline[1]);
            assertTrue(extra < (1 << 20), () -> "A wider fold allocated " + extra + " additional bytes");
        }
    }
}
