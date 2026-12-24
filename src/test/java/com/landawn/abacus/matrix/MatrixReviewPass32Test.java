package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.TestBase;

/** Array cells whose component type cannot hold another array take a shorter path through equals and hashCode. */
public class MatrixReviewPass32Test extends TestBase {

    private static Matrix<Object> cell(final Object value) {
        return Matrix.wrap(Object.class, new Object[][] { { value } });
    }

    private static void assertSame(final Object left, final Object right) {
        assertTrue(cell(left).equals(cell(right)));
        assertTrue(cell(right).equals(cell(left)));
        assertEquals(cell(left).hashCode(), cell(right).hashCode());
        assertEquals(Arrays.deepHashCode(new Object[][] { { left } }), cell(left).hashCode());
    }

    private static void assertDifferent(final Object left, final Object right) {
        assertFalse(cell(left).equals(cell(right)));
        assertFalse(cell(right).equals(cell(left)));
    }

    @Test
    public void testFlatArrayCellsCompareByContentAcrossRuntimeTypes() {
        assertSame(new String[] { "a", null }, new Object[] { "a", null });
        assertSame(new Integer[] { 1, 2 }, new Number[] { 1, 2 });
        assertSame(new String[0], new Object[0]);
        assertSame(new String[] { null }, new int[][] { null });
        assertSame(new Object[] { new String[] { "a" } }, new Object[] { new Object[] { "a" } });

        assertDifferent(new String[] { "a" }, new String[] { "a", null });
        assertDifferent(new String[] { "a" }, new Object[] { new String[] { "a" } });
        assertDifferent(new Integer[] { 1 }, new int[] { 1 });
    }

    @Test
    public void testFlatArrayCellDiffersFromCyclicArray() {
        final Object[] cyclic = { null };
        cyclic[0] = cyclic;

        assertDifferent(new String[] { "a" }, cyclic);
        assertDifferent(new String[] { null }, cyclic);
    }

    @Test
    public void testFlatArrayCellsMixWithNestedCells() {
        final Object[] cyclic1 = { "x", null };
        cyclic1[1] = cyclic1;
        final Object[] cyclic2 = { "x", null };
        cyclic2[1] = cyclic2;

        final Matrix<Object> left = Matrix.wrap(Object.class, new Object[][] { { new String[] { "a" }, cyclic1, 1 }, { cyclic1, new Integer[] { 2 }, null } });
        final Matrix<Object> right = Matrix.wrap(Object.class, new Object[][] { { new Object[] { "a" }, cyclic2, 1 }, { cyclic2, new Number[] { 2 }, null } });

        assertTrue(left.equals(right));
        assertEquals(left.hashCode(), right.hashCode());

        right.set(1, 1, new Number[] { 2L });
        assertFalse(left.equals(right));
    }
}
