package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.StringWriter;
import java.util.AbstractCollection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;

import org.junit.jupiter.api.Test;

class MatrixNestedRenderingTest extends MatrixTestSupport {

    @Test
    void multilineTraversesCollectionsInsideArraysAndRevisitsSiblings() {
        final List<Object> child = new ArrayList<>();
        final Object[] cell = { child, child };
        child.add(new int[] { 1, 2 });
        child.add(cell);
        child.add(null);
        final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[] { cell });

        final String renderedChild = "[[1, 2], [...], null]";
        assertMultiline(matrix, "[[" + renderedChild + ", " + renderedChild + "]]");
        assertEquals(Arrays.deepToString(new Object[][] { { cell } }), matrix.toString());
    }

    @Test
    void deepCollectionChainUnderAnArrayCellUsesTheExplicitStack() {
        final int depth = 20_000;
        Object nested = "leaf";
        for (int i = 0; i < depth; i++) {
            nested = List.of(nested);
        }

        final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[] { new Object[] { nested } });
        assertMultiline(matrix, "[".repeat(depth + 2) + "leaf" + "]".repeat(depth + 2));
    }

    @Test
    void customWriterReceivesStableCellsWhenTheScratchBufferIsReused() {
        final List<CharSequence> retained = new ArrayList<>();
        final StringWriter writer = new StringWriter() {
            @Override
            public StringWriter append(final CharSequence value) {
                retained.add(value);
                return super.append(value);
            }
        };
        final Object[] row = { new int[] { 1, 2 }, List.of(3), new Object[] { List.of(4) }, new long[] { 5 } };
        final Matrix<Object> matrix = Matrix.wrap(Object.class, row);
        matrix.appendTo(writer);
        assertEquals(List.of("[1, 2]", ", ", "[3]", ", ", "[[4]]", ", ", "[5]"), retained);
        assertEquals("[[1, 2], [3], [[4]], [5]]", writer.toString());
        assertMultiline(matrix, writer.toString());
    }

    @Test
    void iteratorFailureInsideAnArrayCellCommitsOnlyPreviousCells() {
        final IllegalStateException failure = new IllegalStateException("iterator");
        final AbstractCollection<String> invalid = new AbstractCollection<>() {
            @Override
            public Iterator<String> iterator() {
                throw failure;
            }

            @Override
            public int size() {
                return 1;
            }

            @Override
            public String toString() {
                return "single-line";
            }
        };
        final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[] { 1, new Object[] { "partial", invalid } });
        assertEquals("[[1, [partial, single-line]]]", matrix.toString());
        for (final Appendable output : List.of(new StringBuilder(), new StringWriter())) {
            assertSame(failure, assertThrows(IllegalStateException.class, () -> matrix.appendTo(output)));
            assertEquals("[1, ", output.toString());
        }
    }

    private static void assertMultiline(final Matrix<?> matrix, final String expected) {
        assertEquals(expected, matrix.toMultilineString());
        for (final Appendable output : List.of(new StringBuilder(), new StringWriter(), new StringBuffer())) {
            matrix.appendTo(output);
            assertEquals(expected, output.toString());
        }
    }
}
