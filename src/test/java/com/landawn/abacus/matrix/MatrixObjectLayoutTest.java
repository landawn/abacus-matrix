package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.util.Dataset;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

class MatrixObjectLayoutTest extends MatrixTestSupport {
    @Test
    @SuppressWarnings("unchecked")
    void erasedDiagonalsPermitNullsAndValidateOnlyTheValuesThatAreStored() {
        // An erased caller can have Object[] inputs even when it knows the stored cells fit String[].
        final Class<Object> strings = (Class<Object>) (Class<?>) String.class;
        final Object[] main = { "a", null, null };
        final Object[] anti = { null, 17, "b" };
        final Matrix<Object> matrix = Matrix.ofDiagonals(strings, main, anti);
        assertSame(String[].class, matrix.rowView(0).getClass());
        assertArrayEquals(main, matrix.mainDiagonalCopy());
        assertArrayEquals(new Object[] { null, null, "b" }, matrix.antiDiagonalCopy());

        assertThrows(ArrayStoreException.class, () -> Matrix.ofDiagonals(strings, null, anti));
        main[2] = 17;
        assertThrows(ArrayStoreException.class, () -> Matrix.ofDiagonals(strings, main, anti));
    }

    @Test
    void copyingAPartialFinalColumnPreservesAnUnreadAliasedCell() {
        for (final boolean liveRow : new boolean[] { true, false }) {
            final Matrix<Integer> source = Matrix.empty(Integer.class).resize(5, 3);
            source.updateAll((i, j) -> i * 10 + j);
            try (Stream<Integer> stream = source.columnMajorStream(0, 2)) {
                final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                iterator.advance(7);
                final Integer[] destination = liveRow ? source.rowView(4) : new Integer[3];
                // Writing 31 to index 1 must not replace 41 before it has been read.
                assertSame(destination, iterator.toArray(destination));
                assertArrayEquals(new Integer[] { 21, 31, 41 }, destination);
                assertFalse(iterator.hasNext());
            }
        }
    }

    @Test
    void datasetColumnsPreserveOrderAndNullsAcrossRowBlocks() {
        final List<String> names = List.of("first", "second", "third");
        for (final int height : new int[] { 0, 1, 255, 256, 257, 513 }) {
            final Matrix<Integer> matrix = Matrix.empty(Integer.class).resize(height, names.size());
            matrix.updateAll((i, j) -> (i + j) % 5 == 0 ? null : i * 10 + j);
            final Dataset dataset = matrix.toDataset(names);
            assertEquals(height, dataset.size());
            assertEquals(names.size(), dataset.columnCount());
            for (int i = 0; i < height; i++) {
                for (int j = 0; j < names.size(); j++) {
                    assertSame(matrix.get(i, j), dataset.get(i, j));
                }
            }
            dataset.addRow(new Object[] { 9, null, -1 });
            assertEquals(height + 1, dataset.size());
            assertEquals(height, matrix.rowCount());
        }
    }

    @Test
    void oversizedRenderingDoesNotAttemptToReserveABuilderForBillionsOfCells() {
        final IllegalStateException stop = new IllegalStateException("first cell");
        final Object[] first = new Object[1 << 15];
        first[0] = new Object() {
            @Override
            public String toString() {
                throw stop;
            }
        };
        // Only the shape and the first cell are read. Share a row to simulate 2^31 cells.
        final Object[][] rows = new Object[1 << 16][];
        Arrays.fill(rows, first);
        final Matrix<Object> huge = Matrix.newResult(rows, Object.class, first.length);
        final StringBuilder output = new StringBuilder();
        assertSame(stop, assertThrows(IllegalStateException.class, () -> huge.appendTo(output)));
        assertEquals("[", output.toString());
        assertEquals(1 << 24, huge.renderingCapacity(false));
    }

    @Test
    void nestedCellsAreCompleteAndStableForAnAppendableThatRetainsItsArguments() {
        final List<CharSequence> parts = new ArrayList<>();
        final Appendable output = new Appendable() {
            @Override
            public Appendable append(final CharSequence value) {
                parts.add(value);
                return this;
            }

            @Override
            public Appendable append(final CharSequence value, final int start, final int end) {
                return append(value.subSequence(start, end));
            }

            @Override
            public Appendable append(final char value) {
                return append(String.valueOf(value));
            }
        };
        final IllegalStateException stop = new IllegalStateException("nested element");
        final Object invalid = new Object() {
            @Override
            public String toString() {
                throw stop;
            }
        };
        final Object[] cycle = new Object[1];
        cycle[0] = cycle;
        final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[][] { { new Object[] { 1 }, cycle, new Object[] { 2, invalid } } });
        assertSame(stop, assertThrows(IllegalStateException.class, () -> matrix.appendTo(output)));
        assertEquals("[[1], [[...]], ", String.join("", parts));

        final StringBuilder builder = new StringBuilder();
        assertSame(stop, assertThrows(IllegalStateException.class, () -> matrix.appendTo(builder)));
        assertEquals(String.join("", parts), builder.toString());
    }

    @Test
    void aLargeArrayCellCanBeFollowedByNestedAndCyclicCells() {
        final String large = "x".repeat(70000);
        final Object[] cycle = new Object[1];
        cycle[0] = cycle;
        final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[][] { { new Object[] { large }, "", cycle, new Object[] { 7 } } });
        final StringBuilder destination = new StringBuilder("before ");
        matrix.appendTo(destination);
        final String row = "[[" + large + "], , [[...]], [7]]";
        assertEquals("before " + row, destination.toString());
        assertEquals(row, matrix.toMultilineString());
        assertEquals("[" + row + "]", matrix.toString());
    }

    @Test
    void rowListCopiesPreserveSuffixesAndDetachCellsAcrossBulkCopyThresholds() {
        for (final int width : new int[] { 0, 1, 15, 16, 17, 8192, 8193 }) {
            final Matrix<Integer> source = Matrix.empty(Integer.class).resize(3, width);
            source.updateAll((i, j) -> j == 1 ? null : i * width + j);
            final List<Integer> expected = new ArrayList<>();
            for (int row = 0; row < source.rowCount(); row++) {
                expected.addAll(Arrays.asList(source.rowView(row)));
            }
            final List<Integer> flattened = source.flatten();
            assertEquals(expected, flattened);
            flattened.clear();

            for (final int skip : new int[] { 0, width / 2, width * 2, width * 3 }) {
                try (Stream<Integer> stream = source.rowMajorStream()) {
                    final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                    iterator.advance(skip);
                    final List<Integer> rest = iterator.toList();
                    assertEquals(expected.subList(skip, expected.size()), rest);
                    rest.clear();
                    assertFalse(iterator.hasNext());
                    assertEquals(List.of(), iterator.toList());
                }
            }
            final Dataset dataset = source.toTransposedDataset(List.of("a", "b", "c"));
            assertEquals(expected, source.flatten());
            source.fill(-1);
            assertEquals(expected.subList(width, 2 * width), dataset.getColumn("b"));
        }
    }

    @Test
    void resizingAndPaddingCopyOnlyTheRetainedRectangleAndAllocateIndependentRows() {
        for (int height = 0; height <= 3; height++) {
            for (int width = 0; width <= 3; width++) {
                final Matrix<Object> source = Matrix.empty(Object.class).resize(height, width);
                source.updateAll((i, j) -> (i + j) % 2 == 0 ? new Object() : null);
                for (final Object fill : new Object[] { null, new Object() }) {
                    for (int rows = 0; rows <= 4; rows++) {
                        for (int cols = 0; cols <= 4; cols++) {
                            checkLayout(source, source.resize(rows, cols, fill), rows, cols, 0, 0, fill);
                        }
                    }
                    // Toggle each edge independently, using different amounts for opposite edges.
                    for (int mask = 0; mask < 16; mask++) {
                        final int top = mask & 1;
                        final int bottom = mask & 2;
                        final int left = (mask >>> 2) & 1;
                        final int right = (mask >>> 2) & 2;
                        checkLayout(source, source.pad(top, bottom, left, right, fill), height + top + bottom, width + left + right, top, left, fill);
                    }
                }
            }
        }
    }

    private static void checkLayout(final Matrix<Object> source, final Matrix<Object> result, final int rows, final int cols, final int top, final int left,
            final Object fill) {
        assertEquals(rows, result.rowCount());
        assertEquals(cols, result.columnCount());
        final IdentityHashMap<Object[], Boolean> seen = new IdentityHashMap<>();
        for (int i = 0; i < source.rowCount(); i++) {
            seen.put(source.rowView(i), true);
        }
        for (int i = 0; i < rows; i++) {
            assertNull(seen.put(result.rowView(i), true));
            for (int j = 0; j < cols; j++) {
                final boolean retained = i >= top && i - top < source.rowCount() && j >= left && j - left < source.columnCount();
                assertSame(retained ? source.get(i - top, j - left) : fill, result.get(i, j));
            }
        }
    }

    @Test
    @SuppressWarnings("deprecation")
    void anIncompatibleFillIsRejectedOnlyWhenTheResultNeedsIt() {
        final Matrix<Number> narrow = new Matrix<Number>(new Integer[2][0]);
        assertEquals(4, narrow.pad(1, 1, 0, 0, 2.5).rowCount());
        assertEquals(3, narrow.resize(0, 3, 2.5).columnCount());
        assertThrows(ArrayStoreException.class, () -> narrow.pad(0, 0, 1, 0, 2.5));
        assertThrows(ArrayStoreException.class, () -> narrow.resize(1, 1, 2.5));
    }

    @Test
    @SuppressWarnings("deprecation")
    void vectorReshapesKeepReferenceOrderAndPadTheLastPartialAndEmptyRows() {
        final Number[][] rows = { new Integer[] { 1_000, null, 3_000 }, new Double[] { 4.5, 5.5, 6.5 } };
        final Matrix<Number> source = new Matrix<>(rows);
        final Matrix<Number> column = source.reshapeAndPad(8, 1);
        assertArrayEquals(new Number[] { 1_000, null, 3_000, 4.5, 5.5, 6.5, null, null }, column.columnCopy(0));
        assertSame(rows[0][0], column.get(0, 0));
        assertSame(rows[1][2], column.get(5, 0));
        assertNotSame(column.rowView(6), column.rowView(7));
        column.set(0, 0, 7L);
        assertEquals(1_000, source.get(0, 0));
        final Matrix<Number> reshaped = column.reshapeAndPad(4, 3);
        assertArrayEquals(new Number[] { 7L, null, 3_000 }, reshaped.rowView(0));
        assertArrayEquals(rows[1], reshaped.rowView(1));
        assertSame(rows[1][2], reshaped.get(1, 2));
        assertArrayEquals(new Number[3], reshaped.rowView(2));
        assertArrayEquals(new Number[3], reshaped.rowView(3));
        reshaped.set(2, 0, 2.5);
        assertNull(reshaped.get(3, 0));
        assertNull(column.get(6, 0));
    }

    @Test
    @SuppressWarnings("deprecation")
    void quarterTurnsAndTransposesWidenLegacyRowsAndMoveReferencesWithoutCloningCells() {
        for (final int[] shape : new int[][] { { 1, 65 }, { 65, 1 }, { 3, 65 }, { 65, 3 }, { 4, 65 }, { 65, 4 }, { 67, 97 }, { 97, 67 } }) {
            final int height = shape[0];
            final int width = shape[1];
            final Number[][] rows = new Number[height][];
            for (int i = 0; i < height; i++) {
                rows[i] = i % 2 == 0 ? new Integer[width] : new Double[width];
                for (int j = 0; j < width; j++) {
                    if ((i + j) % 11 == 0) {
                        continue;
                    }
                    if (i % 2 == 0) {
                        rows[i][j] = i * 1000 + j;
                    } else {
                        rows[i][j] = i * 1000 + j + 0.5;
                    }
                }
            }

            final Matrix<Number> source = new Matrix<>(rows);
            final Matrix<Number> transpose = source.transpose();
            final Matrix<Number> clockwise = source.rotate90();
            final Matrix<Number> counterclockwise = source.rotate270();
            for (int j = 0; j < width; j++) {
                assertSame(Number[].class, transpose.rowView(j).getClass());
                assertSame(Number[].class, clockwise.rowView(j).getClass());
                assertSame(Number[].class, counterclockwise.rowView(j).getClass());
                for (int i = 0; i < height; i++) {
                    assertSame(rows[i][j], transpose.get(j, i));
                    assertSame(rows[i][j], clockwise.get(j, height - 1 - i));
                    assertSame(rows[i][j], counterclockwise.get(width - 1 - j, i));
                }
            }
            clockwise.set(0, height - 1, 42L);
            assertNull(source.get(0, 0));
            assertNull(transpose.get(0, 0));
            assertNull(counterclockwise.get(width - 1, 0));
        }
    }
}
