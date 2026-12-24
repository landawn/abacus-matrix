package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringWriter;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

class MatrixStorageAndRenderingTest extends MatrixTestSupport {
    @Test
    void sparseRowIndexUsesTheLargestPossiblePositionWhenChoosingSlotWidth() {
        for (final int length : new int[] { 32768, 65535, 65536, 65537 }) {
            final Object[] rows = new Object[length];
            final int last = length - 1;
            rows[0] = new int[0];
            rows[1] = new int[0];
            rows[last] = rows[0];

            // Only two slots are needed, but the last row's one-based position can overflow a char.
            final AbstractMatrix.RowIdentityIndex index = new AbstractMatrix.RowIdentityIndex(rows, 2);
            assertEquals(-1, index.add(last));
            assertEquals(-1, index.add(1));
            assertEquals(last, index.add(0));
            assertEquals(last, index.indexOf(rows[0]));
            assertEquals(1, index.indexOf(rows[1]));
            assertEquals(-1, index.indexOf(new int[0]));
        }
    }

    @Test
    void boxedCellsPreserveJavaFormattingAndAnExactlySizedDestination() {
        final Object[] values = { null, "value", true, false, '\u03c0', Byte.MIN_VALUE, Short.MAX_VALUE, Integer.MIN_VALUE, Long.MAX_VALUE, Double.NaN,
                Float.NEGATIVE_INFINITY, -0.0f, -0.0d };
        for (final Object[] row : new Object[][] { values, { values }, { 0.1f }, { 1.25d } }) {
            final Matrix<Object> matrix = Matrix.wrap(Object.class, row);
            final String expected = Arrays.deepToString(row);
            assertEquals("[" + expected + "]", matrix.toString());
            assertEquals(expected, matrix.toMultilineString());

            final StringBuilder builder = new StringBuilder(expected.length());
            matrix.appendTo(builder);
            assertEquals(expected, builder.toString());
            assertEquals(expected.length(), builder.capacity());

            final StringWriter writer = new StringWriter();
            matrix.appendTo(writer);
            assertEquals(expected, writer.toString());
        }
    }

    @Test
    void preSizedBuilderAvoidsAStringPerBoxedNumber() {
        final Matrix<Integer> numbers = Matrix.empty(Integer.class).resize(1, 8192, 12345678);
        final String expected = Arrays.toString(numbers.rowView(0));
        final StringBuilder output = new StringBuilder(expected.length());
        numbers.appendTo(output);
        assertEquals(expected, output.toString());
        output.setLength(0);

        if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean && bean.isThreadAllocatedMemorySupported()
                && bean.isThreadAllocatedMemoryEnabled()) {
            final long before = bean.getCurrentThreadAllocatedBytes();
            numbers.appendTo(output);
            final long allocated = bean.getCurrentThreadAllocatedBytes() - before;
            assertTrue(allocated < 65536, "Allocated " + allocated + " bytes rendering boxed integers");
            assertEquals(expected, output.toString());
        }
    }

    @Test
    @SuppressWarnings("deprecation")
    void singletonOutputRowsAreIndependentAndWidenLegacyStorage() {
        final Matrix<Number> source = new Matrix<>(new Number[][] { new Integer[] { 1, null, 3 } });
        for (final Matrix<Number> result : List.of(source.transpose(), source.rotate90(), source.rotate270())) {
            assertEquals(3, result.rowCount());
            assertEquals(1, result.columnCount());
            assertEquals(Number[].class, result.rowView(0).getClass());
            assertNotSame(result.rowView(0), result.rowView(1));
            result.set(0, 0, 0.5d);
            assertEquals(0.5d, result.get(0, 0));
        }
        assertEquals(Arrays.asList(1, null, 3), source.transpose().flatten());
        assertEquals(Arrays.asList(1, null, 3), source.rotate90().flatten());
        assertEquals(Arrays.asList(3, null, 1), source.rotate270().flatten());
    }

    @Test
    void narrowRowListsRemainDetachedAndGrowableAfterPartialIteration() {
        for (final int width : new int[] { 16, 23, 24, 25 }) {
            final Matrix<Integer> matrix = Matrix.empty(Integer.class).resize(4, width);
            matrix.updateAll((i, j) -> j == 3 ? null : i * width + j);
            final List<Integer> full = matrix.flatten();
            try (Stream<Integer> stream = matrix.rowMajorStream()) {
                final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                iterator.advance(2);
                final List<Integer> suffix = iterator.toList();
                assertEquals(full.subList(2, full.size()), suffix);
                suffix.add(-1);
                full.add(-2);
                matrix.fill(0);
                assertEquals(2, suffix.get(0));
                assertEquals(2, full.get(2));
            }
        }
    }
}
