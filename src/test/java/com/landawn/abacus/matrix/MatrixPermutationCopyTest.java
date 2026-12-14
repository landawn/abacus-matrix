package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MatrixPermutationCopyTest extends MatrixTestSupport {
    @Test
    void shuffledRowWindowsUseOriginalValuesAndKeepRowIdentity() {
        final Random random = new Random(572);
        for (final int count : new int[] { 3, 4, 16, 17, 32, 53 }) {
            for (final int offset : new int[] { 0, 3 }) {
                for (final int column : new int[] { 0, 1, 13, 16 }) {
                    final int width = 32;
                    final IntMatrix matrix = IntMatrix.range(0, (count + offset + 1) * width).reshape(count + offset + 1, width);
                    final int[][] original = matrix.unsafeBackingArray();
                    final int[][] shuffled = Arrays.copyOfRange(original, offset, offset + count);
                    Collections.shuffle(Arrays.asList(shuffled), random);

                    final IntMatrix expected = matrix.copy();
                    for (int i = 0; i < count; i++) {
                        System.arraycopy(shuffled[i], 0, expected.rowView(offset + i), column, width - column);
                    }
                    matrix.copyFrom(offset, column, shuffled);

                    assertEquals(expected, matrix);
                    for (int i = 0; i < original.length; i++) {
                        assertSame(original[i], matrix.rowView(i));
                    }
                }
            }
        }
    }

    @Test
    void partialCyclesAndRepeatedRowsUseTheOrderedSnapshot() {
        final IntMatrix matrix = IntMatrix.range(0, 192).reshape(6, 32);
        final int[][] rows = matrix.unsafeBackingArray();
        final int[][] source = { rows[1], rows[0], null, rows[0], new int[] { 77 }, rows[4] };
        final IntMatrix expected = matrix.copy();

        // The first pair looks like a permutation. Later rows still need the original values
        // of both row 0 and the partially overwritten row 4.
        for (int i = 0; i < source.length; i++) {
            if (source[i] != null) {
                System.arraycopy(source[i], 0, expected.rowView(i), 1, Math.min(31, source[i].length));
            }
        }
        matrix.copyFrom(0, 1, source);
        assertEquals(expected, matrix);
    }

    @Test
    void sparseSwapWithARepeatedFixedRowFallsBackBeforeShiftingAnyRows() {
        final IntMatrix matrix = IntMatrix.range(0, 32 * 32).reshape(32, 32);
        final int[][] source = matrix.unsafeBackingArray();
        Collections.swap(Arrays.asList(source), 0, 1);
        source[30] = source[2]; // Row 2 is also shifted in place before this repeated read.
        final IntMatrix expected = matrix.copy();
        for (int i = 0; i < source.length; i++) {
            System.arraycopy(source[i], 0, expected.rowView(i), 1, 31);
        }

        matrix.copyFrom(0, 1, source);
        assertEquals(expected, matrix);
    }

    @Test
    void repeatedFullWidthRowsRejectTheIndexedPermutationBeforeAnyWrite() {
        final int count = AbstractMatrix.SMALL_ROW_IDENTITY_SCAN_LIMIT + 1;
        final IntMatrix matrix = IntMatrix.range(0, count * 32).reshape(count, 32);
        final int[][] source = matrix.unsafeBackingArray();
        Collections.rotate(Arrays.asList(source), 1);
        source[count - 1] = source[1]; // Repeat row zero after it would have been overwritten.
        final IntMatrix expected = matrix.copy();
        for (int i = 0; i < count; i++) {
            System.arraycopy(source[i], 0, expected.rowView(i), 1, 31);
        }

        matrix.copyFrom(0, 1, source);
        assertEquals(expected, matrix);
    }

    @Test
    void aPermutationTableCanItselfBeOneOfTheDestinationRows() {
        checkAliasedPermutationTable(0, false);
        checkAliasedPermutationTable(1, true);
    }

    @SuppressWarnings("deprecation")
    private static void checkAliasedPermutationTable(final int column, final boolean sparse) {
        final Object[][] table = new Object[24][];
        final Object[][] rows = new Object[24][];
        for (int i = 0; i < rows.length; i++) {
            rows[i] = i == 0 ? table : new Object[rows.length][];
            if (i != 0) {
                for (int j = 0; j < rows.length; j++) {
                    rows[i][j] = new Object[] { i, j };
                }
            }
        }
        System.arraycopy(rows, 0, table, 0, rows.length);
        if (sparse) {
            Collections.swap(Arrays.asList(table), 0, 11);
        } else {
            Collections.rotate(Arrays.asList(table), -1);
        }
        final Matrix<Object> matrix = new Matrix<>(rows);
        final Object[][] expected = new Object[table.length][];
        for (int i = 0; i < table.length; i++) {
            expected[i] = rows[i].clone();
            System.arraycopy(table[i], 0, expected[i], column, rows.length - column);
        }

        matrix.copyFrom(0, column, table);

        // Deep equality would follow cycles. The required shallow copy preserves the cell references.
        for (int i = 0; i < table.length; i++) {
            for (int j = 0; j < table.length; j++) {
                assertSame(expected[i][j], matrix.get(i, j));
            }
        }
    }

    @ParameterizedTest
    @CsvSource({ "32768, 1024, 64", "48000, 3, 400" })
    void scatteredPermutationsIndexOnlyMovedRows(final int rows, final int stride, final int limitKiB) {
        // A single full reference table for the sparse case would need 128 KiB. For the denser
        // case, allow a full int[] of cycle positions plus 128 KiB to index the 16,000 moved
        // rows. Indexing all 48,000 rows would take 512 KiB for the index alone.
        for (final int column : new int[] { 0, 1 }) {
            final IntMatrix matrix = IntMatrix.wrap(new int[rows][17]);
            final int[][] source = matrix.unsafeBackingArray();
            for (int i = 0; i < rows; i++) {
                matrix.set(i, 0, i);
                matrix.set(i, 1, ~i);
                if (i % stride == 0) {
                    source[i] = matrix.rowView((i + stride) % rows);
                }
            }

            checkCopyAllocation(() -> matrix.copyFrom(0, column, source), limitKiB * 1024);
            for (int i = 0; i < rows; i++) {
                final int original = i % stride == 0 ? (i + stride) % rows : i;
                assertEquals(original, matrix.get(i, column));
                assertEquals(~original, matrix.get(i, column + 1));
                if (column > 0) {
                    assertEquals(i, matrix.get(i, 0));
                }
            }
        }
    }

    @Test
    void swappedRowsFollowedByRaggedRowsSkipThePermutationIndex() {
        final int rows = 48_000;
        final ByteMatrix matrix = ByteMatrix.wrap(new byte[rows][17]);
        final byte[][] source = new byte[rows][];
        source[0] = matrix.rowView(1);
        source[1] = matrix.rowView(0);

        for (final byte[] tail : new byte[][] { null, new byte[1], new byte[18] }) {
            Arrays.fill(source, 2, rows, tail);
            for (final int column : new int[] { 0, 1 }) {
                matrix.set(0, 0, (byte) 1);
                matrix.set(1, 0, (byte) 2);
                matrix.set(rows - 1, column, (byte) 3);
                // Allow the ordered copy's outer snapshot even with 8-byte references.
                // A permutation index for this many rows alone would need 512 KiB.
                checkCopyAllocation(() -> matrix.copyFrom(0, column, source), 448 * 1024);
                assertEquals(2, matrix.get(0, column));
                assertEquals(1, matrix.get(1, column));
                assertEquals(tail == null ? 3 : 0, matrix.get(rows - 1, column));
            }
        }
    }

    @Test
    void mixedFullWidthRowsNeedOnlyTheOrderedCopyIndex() {
        final int rows = 32_768;
        for (final int column : new int[] { 0, 1 }) {
            final ByteMatrix matrix = ByteMatrix.empty().resize(rows, 17);
            final byte[][] source = new byte[rows][17];
            source[0] = matrix.rowView(1);
            source[1] = matrix.rowView(0);
            matrix.set(0, 0, (byte) 1);
            matrix.set(1, 0, (byte) 2);
            source[rows - 1][0] = 3;

            // All rows have the right length, but only the first pair are backing rows.
            // Allow one 256 KiB identity index and an outer snapshot with 8-byte references.
            checkCopyAllocation(() -> matrix.copyFrom(0, column, source), 544 * 1024);
            assertEquals(2, matrix.get(0, column));
            assertEquals(1, matrix.get(1, column));
            assertEquals(3, matrix.get(rows - 1, column));
        }
    }

    @Test
    void aReplacementInsideARotationFallsBackBeforeAllocatingCyclePositions() {
        final int rows = 32_768;
        final ByteMatrix matrix = ByteMatrix.empty().resize(rows, 16);
        final byte[][] source = matrix.unsafeBackingArray();
        for (int i = 0; i < rows; i++) {
            matrix.set(i, 0, (byte) i);
        }
        Collections.rotate(Arrays.asList(source), -1);
        source[rows / 2] = new byte[16];
        source[rows / 2][0] = 42;

        // Only row zero needs saving. Both ends still look like a complete rotation.
        checkCopyAllocation(() -> matrix.copyFrom(source), 544 * 1024);
        for (int i = 0; i < rows; i++) {
            assertEquals(i == rows / 2 ? 42 : (byte) (i + 1), matrix.get(i, 0));
        }
    }

    @Test
    void selfCopiesWithAColumnOffsetUseEachOriginalPrefix() {
        final IntMatrix matrix = IntMatrix.range(0, 128).reshape(4, 32);
        final IntMatrix original = matrix.copy();
        matrix.copyFrom(matrix.unsafeBackingArray());
        assertEquals(original, matrix);
        matrix.copyFrom(0, 5, matrix.unsafeBackingArray());
        for (int i = 0; i < matrix.rowCount(); i++) {
            for (int j = 0; j < matrix.columnCount(); j++) {
                assertEquals(original.get(i, j < 5 ? j : j - 5), matrix.get(i, j));
            }
        }
    }

    @Test
    void rotatingWideRowsDoesNotRequireASecondCopyOfEveryRow() {
        final int height = 512;
        final int width = 512;
        final IntMatrix matrix = IntMatrix.range(0, height * width).reshape(height, width);
        final int[][] rotated = matrix.unsafeBackingArray();
        Collections.rotate(Arrays.asList(rotated), 1);
        final IntMatrix warmup = IntMatrix.wrap(new int[5][width]);
        final int[][] warmupRows = warmup.unsafeBackingArray();
        Collections.rotate(Arrays.asList(warmupRows), 1);
        warmup.copyFrom(warmupRows);

        // The old saved prefixes alone occupied about 1 MiB.
        checkCopyAllocation(() -> matrix.copyFrom(rotated), 128 * 1024);

        for (int i = 0; i < height; i++) {
            final int source = (i + height - 1) % height;
            assertEquals(source * width, matrix.get(i, 0));
            assertEquals((source + 1) * width - 1, matrix.get(i, width - 1));
        }
    }

    private static void checkCopyAllocation(final Runnable copy, final int limit) {
        final long[] allocated = allocatedBy(copy);
        if (allocated != null) {
            final long caller = allocated[0] - allocated[1];
            assertTrue(caller < limit, () -> "Allocated " + caller + " bytes for a limit of " + limit);
        }
    }

    @Test
    @SuppressWarnings("deprecation")
    void cyclesInDifferentRuntimeRowTypesCanUseTheSameScratchSpace() {
        final Number[][] rows = { new Integer[32], new Integer[32], new Double[32], new Double[32], new Double[32] };
        for (int i = 0; i < rows.length; i++) {
            Arrays.fill(rows[i], i < 2 ? (Number) Integer.valueOf(i) : Double.valueOf(i + 0.25));
        }
        final Matrix<Number> matrix = new Matrix<>(rows);
        matrix.copyFrom(0, 1, new Number[][] { rows[1], rows[0], rows[3], rows[2], rows[4] });
        assertArrayEquals(new Number[] { 1, 0, 3.25, 2.25, 4.25 }, matrix.columnCopy(1));
        assertArrayEquals(new Number[] { 0, 1, 2.25, 3.25, 4.25 }, matrix.columnCopy(0));
    }

    @Test
    @SuppressWarnings("deprecation")
    void covariantRowsThatCanRejectAWriteStillFailInRowMajorOrder() {
        final Number[][] rows = { new Number[32], new Integer[32], new Number[32], new Double[32] };
        rows[0][0] = 10;
        rows[1][0] = 20;
        rows[2][0] = 30;
        rows[2][1] = 31.5;
        rows[3][0] = 40.5;
        final Matrix<Number> matrix = new Matrix<>(rows);
        assertThrows(ArrayStoreException.class, () -> matrix.copyFrom(new Number[][] { rows[3], rows[2], rows[0], rows[1] }));
        assertArrayEquals(new Number[] { 40.5, 30, 30, 40.5 }, matrix.columnCopy(0));
        assertArrayEquals(new Number[] { null, null, 31.5, null }, matrix.columnCopy(1));
    }
}
