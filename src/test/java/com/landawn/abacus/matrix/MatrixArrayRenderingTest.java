package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringWriter;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class MatrixArrayRenderingTest extends MatrixTestSupport {
    @Test
    void capacityEstimatesTooLargeForOneStringDoNotWrapIntoSmallerReservations() {
        final StringBuilder builder = new StringBuilder("prefix");
        final int capacity = builder.capacity();
        // A narrowing cast before the range check would reserve another 4,096 characters.
        AbstractMatrix.reserveAdditional(builder, (1L << 32) + 4096);
        AbstractMatrix.reserveAdditional(builder, Long.MAX_VALUE);
        assertEquals(capacity, builder.capacity());
        assertEquals("prefix", builder.toString());
    }

    @Test
    void aFailureInTheFirstCellPrecedesLargeOutputReservations() {
        final IllegalStateException failure = new IllegalStateException("first cell");
        final class FailingValue {
            @Override
            public String toString() {
                throw failure;
            }
        }
        final FailingValue failing = new FailingValue();
        final int columns = 1 << 18;
        final Matrix<FailingValue> flat = Matrix.wrap(FailingValue.class, new FailingValue[columns]);
        flat.set(0, 0, failing);
        final Matrix<Object> objects = Matrix.wrap(Object.class, new Object[columns]);
        for (final Object first : new Object[] { failing, new Object[] { "partial", failing } }) {
            objects.set(0, 0, first);
            checkFirstCellFailure(objects, failure);
        }
        checkFirstCellFailure(flat, failure);
    }

    private static void checkFirstCellFailure(final Matrix<?> matrix, final IllegalStateException failure) {
        final StringBuilder out = new StringBuilder("prefix ");
        final int capacity = out.capacity();
        assertSame(failure, assertThrows(IllegalStateException.class, () -> matrix.appendTo(out)));
        assertEquals("prefix [", out.toString());
        assertEquals(capacity, out.capacity());

        // Exercise both private builders before measuring to keep class loading out of the check.
        final Runnable render = () -> {
            assertSame(failure, assertThrows(IllegalStateException.class, matrix::toString));
            assertSame(failure, assertThrows(IllegalStateException.class, matrix::toMultilineString));
        };
        render.run();
        if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean && bean.isThreadAllocatedMemorySupported()
                && bean.isThreadAllocatedMemoryEnabled()) {
            final long start = bean.getCurrentThreadAllocatedBytes();
            render.run();
            final long bytes = bean.getCurrentThreadAllocatedBytes() - start;
            assertTrue(bytes < 65536, "Allocated " + bytes + " bytes before reporting the first cell failure");
        }
    }

    @Test
    void firstCellIsRenderedOnceAndCountsTowardsTheCapacityOfTheCompletedRows() {
        final AtomicInteger calls = new AtomicInteger();
        final Object first = new Object() {
            @Override
            public String toString() {
                calls.incrementAndGet();
                return "first";
            }
        };
        final int width = 50000;
        final Matrix<Object> matrix = Matrix.empty(Object.class).resize(2, width, "");
        matrix.set(0, 0, new Object[] { first });
        final StringBuilder out = new StringBuilder("before ");
        matrix.appendTo(out);
        final String suffix = ", ".repeat(width - 1) + "]";
        assertEquals("before [[first]" + suffix + "\n[" + suffix, out.toString());
        assertEquals(out.length(), out.capacity());
        assertEquals(1, calls.get());
        assertEquals("[[[first]" + suffix + ", [" + suffix + "]", matrix.toString());
        assertEquals(2, calls.get());
        assertEquals(out.substring("before ".length()), matrix.toMultilineString());
        assertEquals(3, calls.get());
    }

    @Test
    void rendersDeepChainsAndCyclesAtTheSameDepthAsEqualityAndHashing() {
        final int depth = 20_000;
        final Object[] leaf = { 17 };
        Object[] cell = leaf;
        for (int i = 1; i < depth; i++) {
            cell = new Object[] { cell };
        }

        final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[] { cell });
        assertRendering(matrix, "[".repeat(depth) + "17" + "]".repeat(depth));
        leaf[0] = cell;
        assertRendering(matrix, "[".repeat(depth) + "[...]" + "]".repeat(depth));
    }

    @Test
    void revisitsSiblingsAndFormatsAllPrimitiveArrayTypes() {
        final Object[] child = { null, new Object[0], new boolean[] { true }, new byte[] { -1 }, new char[] { 'x', '\n' }, new short[] { 2 }, new int[] { 3 },
                new long[] { 4 }, new float[] { -0f }, new double[] { Double.NaN } };
        final Object[] cell = { child, null, child, new Object[] { child, "tail" } };
        cell[1] = cell;
        assertRendering(Matrix.wrap(Object.class, new Object[] { cell }), Arrays.deepToString(cell));
    }

    @Test
    void directAndNestedPrimitiveCellsMatchJavaArrayFormattingOnAllDestinations() {
        final Object[] row = { new boolean[] { false, true }, new byte[] { Byte.MIN_VALUE, Byte.MAX_VALUE }, new char[] { 'a', '\n', '\'', '\u03c0' },
                new short[] { Short.MIN_VALUE, Short.MAX_VALUE }, new int[] { Integer.MIN_VALUE, Integer.MAX_VALUE },
                new long[] { Long.MIN_VALUE, Long.MAX_VALUE }, new float[] { -0f, Float.NaN, Float.NEGATIVE_INFINITY },
                new double[] { -0d, Double.NaN, Double.POSITIVE_INFINITY }, new int[0] };
        final Object[] nested = { row };
        final Matrix<Object> matrix = Matrix.wrap(Object.class, row);
        final String expected = Arrays.deepToString(row);
        assertEquals("[" + expected + "]", matrix.toString());
        assertEquals(expected, matrix.toMultilineString());
        assertRendering(Matrix.wrap(Object.class, nested), expected);

        final StringWriter output = new StringWriter();
        matrix.appendTo(output);
        assertEquals(expected, output.toString());
        final StringBuilder builder = new StringBuilder(expected.length());
        matrix.appendTo(builder);
        assertEquals(expected, builder.toString());
        assertEquals(expected.length(), builder.capacity());
        // CharMatrix alone quotes each character and escapes control characters.
        assertEquals("[['a', '\\n', '\\'', '\\u03C0']]", CharMatrix.wrap((char[]) row[2]).toString());
    }

    @Test
    void primitiveArraysCanRenderIntoAPreSizedBuilderWithoutPerCellStrings() {
        final Object values = new int[] { 1, -2, 3 };
        for (final Object cell : new Object[] { values, new Object[] { values } }) {
            final Matrix<Object> matrix = Matrix.empty(Object.class).resize(1, 8192, cell);
            final String expected = Arrays.deepToString(matrix.rowView(0));
            final StringBuilder output = new StringBuilder(expected.length());
            matrix.appendTo(output);
            assertEquals(expected, output.toString());
            output.setLength(0);
            if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean && bean.isThreadAllocatedMemorySupported()
                    && bean.isThreadAllocatedMemoryEnabled()) {
                final long start = bean.getCurrentThreadAllocatedBytes();
                matrix.appendTo(output);
                final long bytes = bean.getCurrentThreadAllocatedBytes() - start;
                assertTrue(bytes < 65536, "Allocated " + bytes + " bytes for primitive array cells");
                assertEquals(expected, output.toString());
                assertEquals(expected.length(), output.capacity());
            }
        }
    }

    @Test
    void distinguishesCyclesThroughTheRowFromCyclesWithinOneCell() {
        final Object[] row = { null };
        row[0] = row;
        final Matrix<Object> matrix = Matrix.wrap(Object.class, row);
        assertEquals("[[[...]]]", matrix.toString());
        assertEquals("[[[...]]]", matrix.toMultilineString());
        assertEquals("[[[[...]]]]", matrix.copy().toString());
    }

    @Test
    void onlyMultilineOutputFormatsArraysHeldByACollection() {
        final Object cell = java.util.Collections.singletonList(new int[] { 1, 2 });
        final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[][] { { cell, new int[] { 3 } } });

        assertEquals("[[" + cell + ", [3]]]", matrix.toString());
        final StringBuilder output = new StringBuilder();
        matrix.appendTo(output);
        assertEquals("[[[1, 2]], [3]]", output.toString());
    }

    private static void assertRendering(final Matrix<Object> matrix, final String cell) {
        final String row = "[" + cell + "]";
        assertEquals("[" + row + "]", matrix.toString());
        assertEquals(row, matrix.toMultilineString());
        final StringBuilder out = new StringBuilder();
        matrix.appendTo(out);
        assertEquals(row, out.toString());
    }
}
