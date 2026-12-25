package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

class BasePerformanceRegressionTest extends MatrixTestSupport {
    @Test
    void reversedWindowsKeepPhysicalRowsAndCopyOverlappingChunksFromTheRight() {
        for (final int height : new int[] { 6, 17 }) {
            final int width = 16_397;
            final IntMatrix matrix = IntMatrix.range(0, (height + 2) * width).reshape(height + 2, width);
            final int[][] rows = matrix.unsafeBackingArray();
            final int[][] reversed = Arrays.copyOfRange(rows, 1, height + 1);
            Collections.reverse(Arrays.asList(reversed));
            matrix.copyFrom(1, 3, reversed);

            for (int i = 0; i < rows.length; i++) {
                assertSame(rows[i], matrix.rowView(i));
                for (int j = 0; j < width; j++) {
                    final boolean copied = i > 0 && i <= height && j >= 3;
                    assertEquals(copied ? (height + 1 - i) * width + j - 3 : i * width + j, rows[i][j]);
                }
            }
        }
    }

    @Test
    @SuppressWarnings("deprecation")
    void reversingNarrowerRowsPreservesFailureOrder() {
        final Number[][] rows = { new Number[20], new Integer[20], new Number[20], new Number[20] };
        rows[0][0] = 0;
        rows[1][0] = 1;
        rows[2][0] = 2;
        rows[2][1] = 2.5;
        rows[3][0] = 3;
        final Matrix<Number> matrix = new Matrix<>(rows);
        final Number[][] reversed = { rows[3], rows[2], rows[1], rows[0] };
        assertThrows(ArrayStoreException.class, () -> matrix.copyFrom(reversed));
        assertArrayEquals(new Number[] { 3, 2, 2, 3 }, matrix.columnCopy(0));
        assertArrayEquals(new Number[] { null, null, 2.5, null }, matrix.columnCopy(1));
    }

    @Test
    void singleRowSlicesPreserveBoundsLivenessAndRetryableStores() {
        final Number[] row = new Number[64];
        Arrays.setAll(row, i -> i);
        final Matrix<Number> matrix = Matrix.wrap(Number.class, row);
        final List<Number> flat = matrix.flatten();
        flat.set(0, -1);
        flat.add(-2);
        assertEquals(0, row[0]);
        assertEquals(Arrays.asList(row).subList(0, 32), matrix.columnMajorStream(0, 32).toList());
        try (Stream<Number> stream = matrix.columnMajorStream(2, 60)) {
            final ObjIteratorEx<Number> iterator = matrixIterator(stream);
            iterator.advance(2);
            row[8] = 1.5;
            final Integer[] narrow = new Integer[64];
            assertThrows(ArrayStoreException.class, () -> iterator.toArray(narrow));
            assertEquals(7, narrow[3]);
            assertEquals(1.5, iterator.next());
            final Number[] expected = row.clone();
            System.arraycopy(expected, 9, expected, 0, 51);
            expected[51] = null;
            assertSame(row, iterator.toArray(row));
            assertArrayEquals(expected, row);
            assertFalse(iterator.hasNext());
        }
    }

    @Test
    void collectionAndArrayCellsReuseStateWithoutSharingPathsOrPartialWrites() {
        final List<Object> cycle = new ArrayList<>();
        cycle.add(new Object[] { cycle, 2 });
        final Object[] row = { cycle, new Object[] { 3 }, List.of(4, 5), cycle };
        final Matrix<Object> matrix = Matrix.wrap(Object.class, row);
        final String expected = "[[[[...], 2]], [3], [4, 5], [[[...], 2]]]";
        assertEquals(expected, matrix.toMultilineString());
        for (final Appendable output : List.of(new StringWriter(), new StringBuilder())) {
            matrix.appendTo(output);
            assertEquals(expected, output.toString());
        }

        row[0] = new Object[] { row };
        row[3] = new Object[] { matrix.a };
        assertEquals("[[[[...]], [3], [4, 5], [[...]]]]", matrix.toString());
    }

    @Test
    void completedCollectionsWithNestedContainersAreNotMistakenForCycles() {
        // Each repeated value holds another container, so it was itself an active parent before it completed.
        final List<Object> list = List.of(List.of(1));
        final List<Object> arrayHolder = List.of((Object) new Object[] { 2 });
        final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[] { List.of(list, list), list, List.of(arrayHolder, arrayHolder), arrayHolder });
        final String expected = "[[[[1]], [[1]]], [[1]], [[[2]], [[2]]], [[2]]]";
        assertEquals(expected, matrix.toMultilineString());
        for (final Appendable output : List.of(new StringWriter(), new StringBuilder())) {
            matrix.appendTo(output);
            assertEquals(expected, output.toString());
        }
    }

    @Test
    void writerSubclassesStillReceiveImmutableChunks() {
        final IntMatrix matrix = IntMatrix.range(0, 9000);
        final String expected = matrix.toMultilineString();
        final List<CharSequence> chunks = new ArrayList<>();
        final StringWriter custom = new StringWriter() {
            @Override
            public StringWriter append(final CharSequence s) {
                chunks.add(s);
                return super.append(s);
            }
        };
        for (final Appendable output : List.of(new StringBuffer(), new StringWriter(), custom)) {
            matrix.appendTo(output);
            assertEquals(expected, output.toString());
        }
        assertTrue(chunks.size() > 1);
        assertEquals(expected, String.join("", chunks));
    }
}
