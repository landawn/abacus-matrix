package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("base-test")
class MatrixColumnCopyTest extends MatrixTestSupport {
    @Test
    void aPartialColumnRangeCanMoveCellsBothLeftAndRightInAnyBackingRow() {
        final Integer[][] rows = new Integer[4][19];
        for (int i = 0; i < rows.length; i++) {
            for (int j = 0; j < rows[i].length; j++) {
                rows[i][j] = 100 * i + j;
            }
        }
        final Matrix<Integer> matrix = Matrix.wrap(Integer.class, rows);
        for (final Integer[] target : rows) {
            for (int skipped = 0; skipped < rows.length; skipped++) {
                final Integer[] expected = target.clone();
                final int len = 4 * rows.length - skipped;
                for (int k = 0; k < len; k++) {
                    expected[k] = rows[(k + skipped) % rows.length][2 + (k + skipped) / rows.length];
                }
                expected[len] = null;
                try (var stream = matrix.columnMajorStream(2, 6)) {
                    final var it = matrixIterator(stream);
                    it.advance(skipped);
                    assertSame(target, it.toArray(target));
                    assertArrayEquals(expected, target);
                    assertFalse(it.hasNext());
                }
            }
        }
    }

    @Test
    @SuppressWarnings("deprecation")
    void aNarrowDestinationCommitsOnlyThePrefixAndLeavesTheRejectedValueAvailable() {
        for (int rejected = 0; rejected < 12; rejected++) {
            final int destination = (rejected + 1) % 3;
            final Number[][] rows = new Number[3][12];
            rows[destination] = new Integer[12];
            for (int i = 0; i < rows.length; i++) {
                for (int j = 0; j < rows[i].length; j++) {
                    rows[i][j] = 100 * i + j;
                }
            }
            rows[0][0] = null; // A null is compatible even with the narrower Integer[] destination.
            rows[rejected % 3][rejected / 3] = 2.5;
            final Matrix<Number> matrix = Matrix.wrap(rows);
            final Number[] expected = rows[destination].clone();
            for (int k = 0; k < rejected; k++) {
                expected[k] = rows[k % 3][k / 3];
            }

            try (var stream = matrix.columnMajorStream(0, 4)) {
                final var it = matrixIterator(stream);
                assertThrows(ArrayStoreException.class, () -> it.toArray(rows[destination]));
                assertArrayEquals(expected, rows[destination]);
                // A retry sees live cells, including writes to the aliased row.
                for (int k = rejected; k < 12; k++) {
                    assertEquals(rows[k % 3][k / 3], it.next());
                }
                assertFalse(it.hasNext());
            }
        }
    }

    @Test
    @SuppressWarnings("deprecation")
    void wideAliasedCopiesDoNotAllocateATemporaryRow() {
        final int columns = 1 << 18;
        final Number[] first = new Number[columns];
        final Integer[] second = new Integer[columns];
        final Matrix<Number> matrix = Matrix.wrap(new Number[][] { first, second });
        final Runnable check = () -> {
            Arrays.fill(first, 1);
            Arrays.fill(second, 2);
            try (var stream = matrix.columnMajorStream(0, columns / 2)) {
                assertSame(second, matrixIterator(stream).toArray(second));
                assertEquals(1, second[columns - 2]);
                assertEquals(2, second[columns - 1]);
            }
            first[0] = 0.25;
            try (var stream = matrix.columnMajorStream(0, columns / 2)) {
                final var it = matrixIterator(stream);
                assertThrows(ArrayStoreException.class, () -> it.toArray(second));
                assertEquals(0.25, it.next());
            }
        };
        check.run();
        final long[] bytes = allocatedBy(check);
        if (bytes != null) {
            // A snapshot of just the selected columns would take at least 512 KiB per copy.
            final long caller = bytes[0] - bytes[1];
            assertTrue(caller < 128 * 1024, () -> "Allocated " + caller + " bytes for aliased copies");
        }
    }
}
