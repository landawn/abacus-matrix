package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringWriter;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.List;
import java.util.NoSuchElementException;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

class MatrixSharedOperationsTest extends MatrixTestSupport {
    @Test
    void shortRowsAfterTheLastAliasDoNotNeedAnIdentityTable() {
        final int height = 65536;
        final IntMatrix matrix = IntMatrix.wrap(new int[height][3]);
        final int[][] source = new int[height][];
        Arrays.fill(source, new int[] { 7 });
        matrix.set(0, 0, 42);
        source[1] = source[2] = matrix.rowView(0);

        final int[][] snapshot = matrix.snapshotRowsIfBackingRows(source, 0, 0);
        assertNotSame(source[1], snapshot[1]);
        assertSame(snapshot[1], snapshot[2]);
        assertSame(source[height - 1], snapshot[height - 1]);

        if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean && bean.isThreadAllocatedMemorySupported()
                && bean.isThreadAllocatedMemoryEnabled()) {
            final long before = bean.getCurrentThreadAllocatedBytes();
            final int[][] repeated = matrix.snapshotRowsIfBackingRows(source, 0, 0);
            final long allocated = bean.getCurrentThreadAllocatedBytes() - before;
            // One outer array of 4- or 8-byte references, plus the one saved row and fixed overhead.
            assertTrue(allocated < 8L * height + 32768, "Allocated " + allocated + " bytes");
            assertSame(repeated[1], repeated[2]);
        }

        matrix.copyFrom(source);
        assertEquals(7, matrix.get(0, 0));
        assertEquals(42, matrix.get(1, 0));
        assertEquals(42, matrix.get(2, 0));
        assertEquals(7, matrix.get(height - 1, 0));
    }

    @Test
    void sparseOverlapsWithOffsetAgreeWithAnIndependentCopy() {
        for (final int last : new int[] { 1, 15, 16, 17, 65 }) {
            final int[][] rows = new int[100][5];
            for (int i = 0; i < rows.length; i++) {
                Arrays.fill(rows[i], i);
            }
            final IntMatrix matrix = IntMatrix.wrap(rows);
            final IntMatrix expected = matrix.copy();
            final int[][] source = new int[rows.length][];
            Arrays.fill(source, new int[] { 22, 33 });
            source[1] = rows[3];
            source[last] = rows[last + 2];
            source[last + 1] = null;
            source[last + 2] = new int[0];

            // The control copy owns all its rows. Only the wrapped destination overlaps source.
            expected.copyFrom(3, 1, source);
            matrix.copyFrom(3, 1, source);
            assertEquals(expected, matrix);
        }
    }

    @Test
    void copyingFactoriesAcceptRepeatedEmptyRowsAndReportTheMalformedRow() {
        final char[] empty = {};
        final byte[] bytes = {};
        final short[] shorts = {};
        final List<AbstractMatrix<?, ?, ?, ?, ?>> copies = List.of(CharMatrix.copyOf(empty, empty), IntMatrix.from(empty, empty), IntMatrix.from(bytes, bytes),
                IntMatrix.from(shorts, shorts), LongMatrix.from(empty, empty), FloatMatrix.from(empty, empty));
        for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : copies) {
            assertEquals(2, matrix.rowCount());
            assertEquals(0, matrix.columnCount());
            assertNotSame(empty, matrix.rowView(0));
            assertNotSame(matrix.rowView(0), matrix.rowView(1));
        }

        final char[][] malformed = { empty, empty, { 'x' } };
        final String message = "Matrix must be rectangular: expected 0 columns per row, but row 2 has 1 columns";
        assertEquals(message, assertThrows(IllegalArgumentException.class, () -> CharMatrix.copyOf(malformed)).getMessage());
        assertEquals(message, assertThrows(IllegalArgumentException.class, () -> FloatMatrix.from(malformed)).getMessage());
        malformed[2] = null;
        assertEquals("Row 2 cannot be null", assertThrows(IllegalArgumentException.class, () -> IntMatrix.from(malformed)).getMessage());
    }

    @Test
    void singleRowAndColumnHaveNoDiagonalNeighbors() {
        final IntMatrix row = IntMatrix.wrap(new int[3]);
        final IntMatrix column = row.transpose();
        final List<Point> horizontal = List.of(Point.of(0, 2), Point.of(0, 0));
        final List<Point> vertical = List.of(Point.of(0, 0), Point.of(2, 0));
        assertEquals(horizontal, row.adjacent8Points(0, 1).toList());
        assertEquals(horizontal, row.adjacent4Points(0, 1).toList());
        assertEquals(vertical, column.adjacent8Points(1, 0).toList());
        assertEquals(vertical, column.adjacent4Points(1, 0).toList());
        assertEquals(List.of(Point.of(0, 1)), row.adjacent8Points(0, 0).toList());
        assertEquals(List.of(Point.of(1, 0)), column.adjacent8Points(2, 0).toList());
        assertTrue(IntMatrix.wrap(new int[1]).adjacent8Points(0, 0).toList().isEmpty());
        assertThrows(IndexOutOfBoundsException.class, () -> IntMatrix.empty().adjacent8Points(0, 0));
    }

    @Test
    void pointRangesSupportMixedReadsSkipsAndFailedArrayStores() {
        final IntMatrix matrix = IntMatrix.wrap(new int[4][5]);
        checkPoints(matrix.rowMajorPoints(1, 4), 5, Point.of(2, 1), Point.of(3, 4), 8);
        checkPoints(matrix.columnMajorPoints(1, 5), 4, Point.of(1, 2), Point.of(3, 4), 10);
        checkPoints(matrix.mainDiagonalPoints(), 1, Point.of(2, 2), Point.of(3, 3), 1);
        checkPoints(matrix.antiDiagonalPoints(), 1, Point.of(2, 2), Point.of(3, 1), 1);

        try (var stream = matrix.columnMajorPoints(2, 4)) {
            final ObjIteratorEx<Point> iterator = matrixIterator(stream);
            iterator.advance(5);
            assertEquals(List.of(Point.of(1, 3), Point.of(2, 3), Point.of(3, 3)), iterator.toList());
            assertEquals(0L, iterator.count());
        }
    }

    private static void checkPoints(final Stream<Point> stream, final int skip, final Point next, final Point last, final int tail) {
        try (stream) {
            final ObjIteratorEx<Point> iterator = matrixIterator(stream);
            iterator.next();
            iterator.advance(skip);
            assertThrows(ArrayStoreException.class, () -> iterator.toArray(new String[0]));
            assertEquals(next, iterator.next());
            final Point[] rest = iterator.toArray(new Point[0]);
            assertEquals(tail, rest.length);
            assertEquals(last, rest[tail - 1]);
            iterator.advance(Long.MAX_VALUE);
            assertFalse(iterator.hasNext());
            // No points remain to reject, so even a String[] can receive the null terminator.
            final String[] empty = { "old", "untouched" };
            assertSame(empty, iterator.toArray(empty));
            assertNull(empty[0]);
            assertEquals("untouched", empty[1]);
            assertThrows(NoSuchElementException.class, iterator::next);
        }
    }

    @Test
    void zeroRowRenderingReservesOnlyTheBracketsEvenAtMaximumWidth() {
        final Matrix<Object> matrix = Matrix.empty(Object.class, Integer.MAX_VALUE);
        assertEquals(2, matrix.renderingCapacity(true));
        assertEquals(2, matrix.renderingCapacity(false));
        assertEquals("[]", matrix.toString());
        final StringBuilder builder = new StringBuilder(2);
        matrix.appendTo(builder);
        assertEquals("[]", builder.toString());
        assertEquals(2, builder.capacity());
    }

    @Test
    void emptyRowsEndingExactlyAtAChunkBoundaryHaveNoExtraSeparator() {
        // 2,731 pairs of brackets and 2,730 newlines fill exactly 8,192 characters.
        final IntMatrix matrix = IntMatrix.wrap(new int[2731][0]);
        final StringWriter output = new StringWriter();
        matrix.appendTo(output);
        assertEquals("[]\n".repeat(2730) + "[]", output.toString());
    }

    @Test
    void finalFloatingPointValuesDoNotDoubleLargePreSizedBuilders() {
        final int columns = 100000;
        for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : List.of(FloatMatrix.wrap(new float[columns]), DoubleMatrix.wrap(new double[columns]))) {
            // A single row of zeros needs "0.0" plus two separator or bracket characters per cell.
            final int size = columns * 5;
            final StringBuilder output = new StringBuilder(size);
            matrix.appendTo(output);
            assertEquals(size, output.length());
            assertEquals(size, output.capacity());
            assertEquals(output.toString(), matrix.toMultilineString());
        }
    }

    @Test
    void primitiveRenderingPreservesSpecialValuesAndIndependentRowSeparators() {
        final List<AbstractMatrix<?, ?, ?, ?, ?>> matrices = List.of(BooleanMatrix.wrap(new boolean[] { true }, new boolean[] { false }),
                ByteMatrix.wrap(new byte[] { Byte.MIN_VALUE }, new byte[] { Byte.MAX_VALUE }), CharMatrix.wrap(new char[] { '\n' }, new char[] { '\'' }),
                ShortMatrix.wrap(new short[] { Short.MIN_VALUE }, new short[] { Short.MAX_VALUE }),
                IntMatrix.wrap(new int[] { 0 }, new int[] { Integer.MIN_VALUE }), LongMatrix.wrap(new long[] { 0 }, new long[] { Long.MAX_VALUE }),
                FloatMatrix.wrap(new float[] { -0.0f }, new float[] { Float.NaN }),
                DoubleMatrix.wrap(new double[] { Double.NEGATIVE_INFINITY }, new double[] { Double.POSITIVE_INFINITY }));
        final String[] rows = { "[true]\n[false]", "[-128]\n[127]", "['\\n']\n['\\'']", "[-32768]\n[32767]", "[0]\n[-2147483648]", "[0]\n[9223372036854775807]",
                "[-0.0]\n[NaN]", "[-Infinity]\n[Infinity]" };

        for (int i = 0; i < matrices.size(); i++) {
            final AbstractMatrix<?, ?, ?, ?, ?> matrix = matrices.get(i);
            assertEquals(rows[i], matrix.toMultilineString());
            assertEquals("[" + rows[i].replace("\n", ", ") + "]", matrix.toString());
            final StringBuilder output = new StringBuilder(rows[i].length() + 1).append('#');
            matrix.appendTo(output);
            assertEquals("#" + rows[i], output.toString());
            assertEquals(output.length(), output.capacity());
        }
    }
}
