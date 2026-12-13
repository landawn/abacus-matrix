package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class MatrixCopyOverlapTest extends MatrixTestSupport {

    @Test
    @SuppressWarnings("deprecation") // Only the inferred-type constructor accepts a covariant row.
    void outerSourceCanBeADestinationRowEvenWhenNoSourceRowHasFullWidth() {
        for (final Object[] second : new Object[][] { null, { "original" } }) {
            final Object[] replacement = { "replacement" };
            final Object[][] source = { { replacement }, second };
            final Object[][] rows = { new Object[2], source, { "left", "right" } };
            final Matrix<Object> matrix = new Matrix<>(rows);

            matrix.copyFrom(1, 1, source);

            assertSame(replacement, source[1]);
            assertEquals("left", matrix.get(2, 0));
            assertEquals(second == null ? "right" : "original", matrix.get(2, 1));
        }
    }

    @Test
    @SuppressWarnings("deprecation")
    void outerAliasNeedsNoSnapshotWhenTheWriteCannotReachAnUnreadRow() {
        final Object[] replacement = { "replacement" };
        for (final Object[] first : new Object[][] { null, {}, { replacement } }) {
            final Object[][] source = { first, { "original" } };
            final Object[][] rows = { source, new Object[2] };
            final Matrix<Object> matrix = new Matrix<>(rows);

            // The first write can only replace the reference just read from source[0].
            assertSame(source, matrix.snapshotRowsIfBackingRows(source, 0, 0));
            matrix.copyFrom(source);
            assertSame(first != null && first.length > 0 ? replacement : first, source[0]);
            assertEquals("original", matrix.get(1, 0));
        }
    }

    @Test
    @SuppressWarnings("deprecation")
    void outerAndInnerSourceAliasesAreProtectedTogether() {
        for (final int size : new int[] { 3, 17, 256 }) {
            final Object[][] source = new Object[size][];
            final Object[][] rows = new Object[size][size];
            rows[0] = source;
            rows[1][0] = "old";
            source[0] = new Object[] { null, new Object[] { "replacement" } };
            source[1] = new Object[] { "new" };
            source[2] = rows[1];
            final Matrix<Object> matrix = new Matrix<>(rows);

            matrix.copyFrom(source);

            assertEquals("new", matrix.get(1, 0));
            assertEquals("old", matrix.get(2, 0));
        }
    }

    @Test
    void alignedOverlappingRowsRequireNoExtraArray() {
        for (final int size : new int[] { 2, 16, 17, 256 }) {
            final int[][] data = new int[size][4];
            for (int i = 0; i < size; i++) {
                data[i] = new int[] { i, 20, 30, 40 };
            }

            final IntMatrix matrix = IntMatrix.wrap(data);
            assertSame(data, matrix.snapshotRowsIfBackingRows(data, 0, 1));
            matrix.copyFrom(0, 1, data);

            for (int i = 0; i < size; i++) {
                assertArrayEquals(new int[] { i, i, 20, 30 }, data[i]);
            }
        }
    }

    @Test
    void mixedInputsOnlySavePrefixesForReadsAfterAnOverlappingWrite() {
        for (final int size : new int[] { 5, 16, 17, 256 }) {
            final int[][] rows = new int[size + 1][4];
            for (int i = 0; i < rows.length; i++) {
                rows[i] = new int[] { i, 20, 30, 40 };
            }
            final IntMatrix matrix = IntMatrix.wrap(rows);
            final int[][] source = java.util.Arrays.copyOfRange(rows, 1, rows.length);
            source[1] = new int[] { 5, 6, 7, 8 };
            assertSame(source, matrix.snapshotRowsIfBackingRows(source, 1, 1));

            source[size - 2] = source[size - 1] = rows[1];
            // At column zero the aligned first copy is a no-op. At column two the ranges only touch.
            assertSame(source, matrix.snapshotRowsIfBackingRows(source, 1, 0));
            assertSame(source, matrix.snapshotRowsIfBackingRows(source, 1, 2));
            final int[][] protectedRows = matrix.snapshotRowsIfBackingRows(source, 1, 1);
            for (int i = 0; i < size - 2; i++) {
                assertSame(source[i], protectedRows[i]);
            }
            assertSame(protectedRows[size - 2], protectedRows[size - 1]);
            assertArrayEquals(new int[] { 1, 20, 30 }, protectedRows[size - 1]);

            matrix.copyFrom(1, 1, source);
            assertArrayEquals(new int[] { 2, 5, 6, 7 }, rows[2]);
            assertArrayEquals(new int[] { size - 1, 1, 20, 30 }, rows[size - 1]);
            assertArrayEquals(new int[] { size, 1, 20, 30 }, rows[size]);
        }
    }

    @Test
    void identityProbesTerminateEvenIfTheNumberOfWritesWasUnderestimated() {
        final Object[] rows = { new Object(), new Object(), new Object(), new Object(), new Object() };
        final AbstractMatrix.RowIdentityIndex index = new AbstractMatrix.RowIdentityIndex(rows, 2);

        for (int i = 0; i < 4; i++) {
            assertEquals(-1, index.add(i));
        }

        assertEquals(-1, index.indexOf(rows[4]));
        assertThrows(IllegalStateException.class, () -> index.add(4));
        for (int i = 0; i < 4; i++) {
            assertEquals(i, index.indexOf(rows[i]));
            assertEquals(i, index.add(i));
        }
    }
}
