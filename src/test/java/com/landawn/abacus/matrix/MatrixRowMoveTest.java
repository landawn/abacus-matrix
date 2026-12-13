package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

class MatrixRowMoveTest extends MatrixTestSupport {
    @Test
    @SuppressWarnings("deprecation") // The first row is an Object[][] stored in an Object[][] matrix.
    void copyingOverTheOuterSourcePreservesUnreadRowsOnEveryFastPath() {
        // The first destination row contains the source row references. Preserve them even
        // when the cell ranges do not overlap, the rows are short, or the move is upward.
        final int size = AbstractMatrix.SMALL_ROW_IDENTITY_SCAN_LIMIT + 2;
        for (final boolean movingUp : new boolean[] { false, true }) {
            for (final boolean repeated : new boolean[] { false, true }) {
                for (final int start : new int[] { 0, size / 2 }) {
                    final Object[][] source = new Object[size][];
                    final Object[][] rows = new Object[size + 1][size];
                    rows[0] = source;
                    for (int i = 0; i < size; i++) {
                        final Object[] row = movingUp ? rows[i + 1] : new Object[2];
                        for (int j = 0; j < row.length; j++) {
                            row[j] = new Object[] { i, j };
                        }
                        source[i] = repeated && i > 0 ? source[0] : row;
                    }
                    final Object[][] expected = Arrays.stream(source).map(Object[]::clone).toArray(Object[][]::new);
                    final Matrix<Object> matrix = new Matrix<>(rows);
                    matrix.copyFrom(0, start, source);

                    for (int i = 0; i < size; i++) {
                        for (int j = 0; j < Math.min(size - start, expected[i].length); j++) {
                            assertSame(expected[i][j], matrix.get(i, start + j));
                        }
                    }
                }
            }
        }
    }

    @Test
    void nullAndEmptyBooleanRowsLeaveTheirOwnDestinationsUntouched() {
        final BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] { { true, true }, { true, false }, { false, false } });
        matrix.copyFrom(new boolean[][] { null, {}, { true } });
        assertArrayEquals(new boolean[] { true, true }, matrix.rowView(0));
        assertArrayEquals(new boolean[] { true, false }, matrix.rowView(1));
        assertArrayEquals(new boolean[] { true, false }, matrix.rowView(2));
    }

    @Test
    void overlappingMovesReadTheOriginalRectangleAndKeepTheSameRowArrays() {
        for (final int start : new int[] { 0, 3, 11 }) {
            for (final int destination : new int[] { 0, 1, 5, 18, 28 }) {
                for (final int column : new int[] { 0, 2, 3, 5 }) {
                    final int[][] rows = new int[29][5];
                    for (int i = 0; i < rows.length; i++) {
                        for (int j = 0; j < rows[i].length; j++) {
                            rows[i][j] = 10 * i + j;
                        }
                    }

                    final IntMatrix matrix = IntMatrix.wrap(rows);
                    final int[][] source = Arrays.copyOfRange(rows, start, Math.min(start + 23, rows.length));
                    matrix.copyFrom(destination, column, source);

                    for (int i = 0; i < rows.length; i++) {
                        assertSame(rows[i], matrix.rowView(i));
                        for (int j = 0; j < rows[i].length; j++) {
                            final boolean copied = i >= destination && i - destination < source.length && j >= column;
                            assertEquals(copied ? 10 * (start + i - destination) + j - column : 10 * i + j, matrix.get(i, j));
                        }
                    }
                }
            }
        }
    }

    @Test
    void movingManyRowsDownDoesNotAllocateASecondMatrix() {
        final int[][] rows = new int[1024][256];
        rows[0][0] = 11;
        rows[1022][0] = 42;
        final IntMatrix matrix = IntMatrix.wrap(rows);
        final int[][] warmup = new int[4][2];
        IntMatrix.wrap(warmup).copyFrom(1, 0, warmup);
        if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean threads && threads.isThreadAllocatedMemorySupported()
                && threads.isThreadAllocatedMemoryEnabled()) {
            final long before = threads.getCurrentThreadAllocatedBytes();
            matrix.copyFrom(1, 0, rows);
            final long allocated = threads.getCurrentThreadAllocatedBytes() - before;
            // The overlapping prefixes alone would take about 1 MiB. Allow for JVM bookkeeping.
            assertTrue(allocated < 131072, "Allocated " + allocated + " bytes");
        } else {
            matrix.copyFrom(1, 0, rows);
        }
        assertEquals(11, rows[1][0]);
        assertEquals(42, rows[1023][0]);
    }

    @Test
    @SuppressWarnings("deprecation")
    void downwardCopyStillFailsInRowMajorOrderWhenAStoreCanBeRejected() {
        final Number[][] rows = { { 11, 12 }, { 20, 21.5 }, new Integer[] { 30, 31 }, { 40, 41 } };
        final Matrix<Number> matrix = new Matrix<>(rows);
        assertThrows(ArrayStoreException.class, () -> matrix.copyFrom(1, 0, rows));
        assertArrayEquals(new Number[] { 11, 12 }, rows[1]);
        assertArrayEquals(new Number[] { 20, 31 }, rows[2]);
        assertArrayEquals(new Number[] { 40, 41 }, rows[3]);
    }

    @Test
    @SuppressWarnings("deprecation")
    void writingTheOuterSourceArrayFirstCannotReplaceTheRemainingRows() {
        // Each cell is itself an array. The last destination row also holds the three source row references.
        final Object[][] source = new Object[3][];
        for (int i = 0; i < source.length; i++) {
            source[i] = new Object[][] { { i, 0 }, { i, 1 }, { i, 2 } };
        }
        final Object[][] rows = { source[0], source[1], source[2], source };
        final Matrix<Object> matrix = new Matrix<>(rows);
        final Object[] firstColumn = { rows[0][0], rows[1][0], rows[2][0] };

        matrix.copyFrom(1, 0, source);

        for (int i = 0; i < source.length; i++) {
            assertSame(firstColumn[i], matrix.get(i + 1, 0));
        }
    }

    @Test
    void verticalFlipsMoveEvenZeroLengthRowsWithoutReplacingThem() {
        for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : List.of(BooleanMatrix.wrap(new boolean[3][0]), ByteMatrix.wrap(new byte[3][0]),
                CharMatrix.wrap(new char[3][0]), ShortMatrix.wrap(new short[3][0]), IntMatrix.wrap(new int[3][0]), LongMatrix.wrap(new long[3][0]),
                FloatMatrix.wrap(new float[3][0]), DoubleMatrix.wrap(new double[3][0]), Matrix.wrap(Object.class, new Object[3][0]))) {
            final Object[] rows = matrix.unsafeBackingArray();
            matrix.flipVerticallyInPlace();
            for (int i = 0; i < rows.length; i++) {
                assertSame(rows[rows.length - 1 - i], matrix.rowView(i));
            }
        }
    }
}
