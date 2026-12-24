package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.StringWriter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.util.N;

class MatrixCollectionRenderingTest extends MatrixTestSupport {
    @Test
    void collectionCellsDetectCyclesAndRevisitCompletedSiblings() {
        final List<Object> cell = new ArrayList<>();
        final Object[] shared = { cell, new int[] { 1, 2 } };
        cell.add(cell);
        cell.add(shared);
        cell.add(shared);
        assertMultiline(cell, "[[...], [[...], [1, 2]], [[...], [1, 2]]]");

        shared[0] = shared;
        cell.remove(0);
        assertMultiline(cell, "[[[...], [1, 2]], [[...], [1, 2]]]");
    }

    @Test
    void deepMixedContainersDoNotUseTheCallStack() {
        final int depth = 10_000;
        Object cell = 7;
        for (int i = 0; i < depth; i++) {
            cell = List.of((Object) new Object[] { cell });
        }
        assertMultiline(cell, "[".repeat(2 * depth) + "7" + "]".repeat(2 * depth));
    }

    @Test
    void ordinaryCollectionCellsKeepTheirFormattingAndCommitOnlyCompleteCells() {
        final LinkedHashSet<Object> cell = new LinkedHashSet<>();
        cell.add(null);
        cell.add(List.of());
        cell.add(new Object[] { new char[] { 'x', 'y' }, List.of(" z "), new double[] { -0d } });
        assertMultiline(cell, N.toString(cell));

        final IllegalStateException failure = new IllegalStateException();
        cell.add(new Object() {
            @Override
            public String toString() {
                throw failure;
            }
        });
        final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[] { "ok", cell });
        for (final Appendable out : List.of(new StringBuilder(), new StringWriter())) {
            assertSame(failure, assertThrows(IllegalStateException.class, () -> matrix.appendTo(out)));
            assertEquals("[ok, ", out.toString());
        }
    }

    private static void assertMultiline(final Object cell, final String expected) {
        final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[] { cell });
        assertEquals("[" + expected + "]", matrix.toMultilineString());
        for (final Appendable out : List.of(new StringBuilder(), new StringWriter())) {
            matrix.appendTo(out);
            assertEquals("[" + expected + "]", out.toString());
        }
    }
}
