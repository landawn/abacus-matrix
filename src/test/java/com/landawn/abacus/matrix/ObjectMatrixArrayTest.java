package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

class ObjectMatrixArrayTest extends MatrixTestSupport {
    private static final int NESTING = 20_000;

    private static final class Leaf {
        int comparisons;
        int hashes;

        @Override
        public boolean equals(final Object obj) {
            comparisons++;
            return obj instanceof Leaf;
        }

        @Override
        public int hashCode() {
            hashes++;
            return 7;
        }
    }

    @Test
    void arrayMarkerInterfacesStillRequireDeepEqualityHashingAndRendering() {
        final Matrix<Cloneable> cloneable = Matrix.wrap(Cloneable.class, new Cloneable[] { new int[] { 7, 8 }, new Object[] { new char[] { 'x' } } });
        final Matrix<java.io.Serializable> serializable = Matrix.wrap(java.io.Serializable.class,
                new java.io.Serializable[] { new int[] { 7, 8 }, new Object[] { new char[] { 'x' } } });
        assertEquals(cloneable, serializable);
        assertEquals(serializable, cloneable);
        assertEquals(cloneable.hashCode(), serializable.hashCode());
        assertEquals("[[[7, 8], [[x]]]]", cloneable.toString());
        assertEquals(cloneable.toString(), serializable.toString());
        assertEquals("[[7, 8], [[x]]]", serializable.toMultilineString());
        ((int[]) cloneable.get(0, 0))[0] = 0;
        assertNotEquals(cloneable, serializable);
    }

    @Test
    void deepArrayEqualityChecksTheLeafAndTheExactCycleTarget() {
        final Object[] leftLeaf = { 1 };
        final Object[] rightLeaf = { 1 };
        final Object[] leftRoot = nestedCell(leftLeaf);
        final Object[] rightRoot = nestedCell(rightLeaf);
        final Matrix<Object> left = Matrix.wrap(Object.class, new Object[] { leftRoot });
        final Matrix<Object> right = Matrix.wrap(Object.class, new Object[] { rightRoot });

        assertTrue(left.equals(right));
        rightLeaf[0] = 2;
        assertFalse(left.equals(right));
        leftLeaf[0] = leftRoot;
        rightLeaf[0] = rightRoot;
        assertTrue(left.equals(right));
        rightLeaf[0] = rightRoot[0];
        assertFalse(left.equals(right));
        assertFalse(right.equals(left));
    }

    @Test
    void deepArrayHashUsesCellRelativeDepthAndHandlesRepeatedCalls() {
        final Object[] leaf = { 17 };
        final Object[] root = nestedCell(leaf);
        final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[] { root });
        // A singleton array contributes 31 plus the hash of its only element.
        final int base = 31 * (NESTING + 3); // wrappers, leaf, row and outer array
        assertEquals(base + 17, matrix.hashCode());
        leaf[0] = root;
        assertEquals(base, matrix.hashCode());
        leaf[0] = root[0];
        assertEquals(base + 1, matrix.hashCode());
    }

    private static Object[] nestedCell(final Object[] leaf) {
        Object[] cell = leaf;
        for (int i = 0; i < NESTING; i++) {
            cell = new Object[] { cell };
        }
        return cell;
    }

    @Test
    void repeatedChildrenContributeAtEveryPositionWithoutExpandingTheWholeTree() {
        final Leaf leaf = new Leaf();
        Object[] left = { leaf };
        Object[] right = { new Leaf() };
        int hash = 31 + 7;
        // A traversal that expands every occurrence would visit the same leaf 4096 times.
        for (int i = 0; i < 12; i++) {
            left = new Object[] { left, left };
            right = new Object[] { right, right };
            hash = 31 * (31 + hash) + hash;
        }
        final Matrix<Object> first = Matrix.wrap(Object.class, new Object[] { left });
        final Matrix<Object> second = Matrix.wrap(Object.class, new Object[] { right });
        assertTrue(first.equals(second));
        assertEquals(62 + hash, first.hashCode());
        assertEquals(62 + hash, second.hashCode());
        assertEquals(1, leaf.comparisons);
        assertEquals(1, leaf.hashes);
    }

    @Test
    void alternatingSharedBranchesDoNotExpandIntoAnExponentialTree() {
        final Leaf leaf = new Leaf();
        Object[] a = { leaf };
        Object[] b = { 11 };
        Object[] x = { new Leaf() };
        Object[] y = { 11 };
        // Each level adds two arrays. Expanding every path would visit the leaf 2,048 times.
        for (int i = 0; i < 12; i++) {
            final Object[] nextA = { a, b };
            final Object[] nextX = { x, y };
            b = new Object[] { b, a };
            y = new Object[] { y, x };
            a = nextA;
            x = nextX;
        }
        final Matrix<Object> first = Matrix.wrap(Object.class, new Object[] { a });
        final Matrix<Object> second = Matrix.wrap(Object.class, new Object[] { x });
        assertEquals(first, second);
        assertEquals(Arrays.deepHashCode(new Object[][] { { x } }), first.hashCode());
        assertTrue(leaf.comparisons <= 12, "Leaf comparisons: " + leaf.comparisons);
        assertTrue(leaf.hashes <= 12, "Leaf hashes: " + leaf.hashes);
    }

    @Test
    void sharedBranchCanCompareEqualToOneCopyAndUnequalToAnother() {
        final Object[] shared = { new Object[] { 1 }, new Object[] { 2 } };
        final Object[] copy = { new Object[] { 1 }, new Object[] { 2 } };
        final Object[] changed = { new Object[] { 1 }, new Object[] { 3 } };
        final Matrix<Object> left = Matrix.wrap(Object.class, new Object[] { new Object[] { shared, shared } });
        final Matrix<Object> right = Matrix.wrap(Object.class, new Object[] { new Object[] { copy, changed } });
        assertNotEquals(left, right);
        assertNotEquals(right, left);
        changed[1] = new Object[] { 2 };
        assertEquals(left, right);
        assertEquals(left.hashCode(), right.hashCode());
    }

    @Test
    void aCycleInsideASharedBranchMustBeReevaluatedForEachPathWithinTheCell() {
        final Object[] first = new Object[1];
        final Object[] branch = { new Object[] { first }, new Object[0] };
        first[0] = branch;
        final Object[] second = { branch };
        final Matrix<Object> left = Matrix.wrap(Object.class, new Object[] { new Object[] { first, second } });
        final Object[] other = new Object[1];
        other[0] = new Object[] { new Object[] { other }, new Object[0] };
        final Matrix<Object> right = Matrix.wrap(Object.class, new Object[] { new Object[] { other, other } });

        // The first path closes at depth 1. The second passes through first and closes at depth 2.
        final int firstHash = 31 + (31 * (31 + (31 + 1)) + 1);
        final int secondHash = 31 + (31 * (31 + (31 + 31 + 2)) + 1);
        assertEquals(62 + 31 * (31 + firstHash) + secondHash, left.hashCode());
        assertNotEquals(left, right);
        assertNotEquals(right, left);
    }

    @Test
    void sharedBackingRowDoesNotHideDifferencesInLaterRows() {
        final Object[] shared = { new int[] { 1 } };
        final Matrix<Object> left = Matrix.wrap(Object.class, shared, new Object[] { 2 });
        final Matrix<Object> right = Matrix.wrap(Object.class, shared, new Object[] { 3 });
        assertNotEquals(left, right);
        right.set(1, 0, 2);
        assertEquals(left, right);
        assertEquals(left.hashCode(), right.hashCode());
    }

    @Test
    void mismatchedArrayLengthsTypesAndRepeatedChildrenCompareUnequalInBothDirections() {
        final Object[] child = { 1 };
        final Object[] repeated = { child, child };
        final Object[][] pairs = { { new int[] { 1 }, new int[] { 2 } }, { child, new int[] { 1 } }, { child, new Object[0] }, { child, null },
                { repeated, new Object[] { child, new Object[0] } }, { repeated, new Object[] { child, new Object[] { 2 } } },
                { repeated, new Object[] { child, "different" } } };
        for (final Object[] pair : pairs) {
            final Matrix<Object> left = Matrix.wrap(Object.class, new Object[] { pair[0] });
            final Matrix<Object> right = Matrix.wrap(Object.class, new Object[] { pair[1] });
            assertNotEquals(left, right);
            assertNotEquals(right, left);
        }
    }

    @Test
    void sharedChildIsReevaluatedUnderDifferentAncestors() {
        final Object[] first = new Object[1];
        final Object[] child = { first };
        first[0] = child;
        final Object[] second = { child };
        final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[] { first, second });
        // In the first cell the child points to depth 0. In the second, first points back to depth 1.
        assertEquals(31 + (31 * (31 + 62) + 94), matrix.hashCode());

        final Object[] other = new Object[1];
        final Object[] otherChild = { other };
        other[0] = otherChild;
        final Matrix<Object> different = Matrix.wrap(Object.class, new Object[] { other, other });
        assertNotEquals(matrix, different);
        assertNotEquals(different, matrix);
    }

    @Test
    void cyclicArraysCompareByContentsAndCycleDepth() {
        final Object[] first = { "head", null, new int[] { 1, 2 } };
        final Object[] second = { "head", null, new int[] { 1, 2 } };
        first[1] = first;
        second[1] = second;

        final Matrix<Object> left = Matrix.wrap(Object.class, new Object[] { first });
        final Matrix<Object[]> right = Matrix.wrap(Object[].class, new Object[][] { second });
        assertEquals(left, right);
        assertEquals(right, left);
        assertEquals(left.hashCode(), right.hashCode());

        // The second array now points to the first. The reference in the child
        // slot is identical on both sides, but only the left one closes a cycle.
        second[1] = first;
        assertNotEquals(left, right);
        assertNotEquals(right, left);

        second[1] = second;
        second[2] = new int[] { 1, 3 };
        assertNotEquals(left, right);
    }

    @Test
    void indirectCyclesAndRepeatedReferencesAreComparedPerCell() {
        final Object[] a = { null };
        final Object[] b = { null };
        a[0] = new Object[] { a };
        b[0] = new Object[] { b };

        final Matrix<Object> shared = Matrix.wrap(Object.class, new Object[] { a, a });
        final Matrix<Object> independent = Matrix.wrap(Object.class, new Object[] { a, b });
        assertEquals(shared, independent);
        assertEquals(shared.hashCode(), independent.hashCode());

        b[0] = b;
        assertNotEquals(shared, independent);

        final Object[] row = new Object[1];
        row[0] = row;
        final Matrix<Object> self = Matrix.wrap(Object.class, row);
        final Matrix<Object> copy = self.copy();
        assertNotSame(row, copy.rowView(0));
        assertEquals(self, copy);
        assertEquals(self.hashCode(), copy.hashCode());
    }

    @Test
    void acyclicArraysRetainJavaDeepEqualityAndHashCodes() {
        // The two sibling arrays must contribute distinct hashes even when their parent is shared.
        final Object[] repeated = { new double[] { -0d, Double.NaN }, null, new String[] { "a" }, new Integer[] { 1 } };
        final Object[][] rows = { { repeated, repeated }, { null, new boolean[] { false, true } } };
        final Matrix<Object> matrix = Matrix.wrap(Object.class, rows);
        final Matrix<Object> other = matrix.copy();
        other.set(0, 0, new Object[] { new double[] { -0d, Double.NaN }, null, new Object[] { "a" }, new Object[] { 1 } });

        assertEquals(Arrays.deepHashCode(rows), matrix.hashCode());
        assertEquals(matrix, other);
        assertEquals(matrix.hashCode(), other.hashCode());

        other.set(0, 0, new Object[] { new double[] { 0d, Double.NaN }, null, new Object[] { "a" }, new Object[] { 1 } });
        assertNotEquals(matrix, other);
    }

    @Test
    @SuppressWarnings("deprecation")
    void completeRowCopiesWidenCovariantStorageAndDetachRows() {
        final Number[][] mixed = { new Integer[] { 1 }, new Double[] { 2.5 } };
        final Matrix<Number> source = new Matrix<>(mixed);
        final Matrix<Number> zeroWidth = Matrix.empty(Number.class).resize(2, 0);

        for (final Matrix<Number> result : List.of(source.copy(), source.copyRows(0, 1), source.copyRegion(0, 2, 0, 1), source.flipVertically(),
                source.reshapeAndPad(3, 1), source.resize(3, 1), source.pad(1, 0, 0, 0), source.repeatElements(2, 1), source.repeatMatrix(2, 1),
                source.stackVertically(source, Number.class), source.stackHorizontally(zeroWidth, Number.class),
                zeroWidth.stackHorizontally(source, Number.class))) {
            for (int row = 0; row < result.rowCount(); row++) {
                assertSame(Number[].class, result.rowView(row).getClass());
                result.set(row, 0, 3L);
            }
            assertArrayEquals(new Number[] { 1, 2.5 }, source.columnCopy(0));
        }

        final Integer[] empty = new Integer[0];
        final Matrix<Number> widened = Matrix.copyOf(Number.class, empty, empty);
        assertSame(Number[].class, widened.rowView(0).getClass());
        assertNotSame(widened.rowView(0), widened.rowView(1));

        final Matrix<Number> detached = zeroWidth.copy();
        assertNotSame(zeroWidth.rowView(0), detached.rowView(0));
        assertNotSame(detached.rowView(0), detached.rowView(1));
        assertEquals(5, Matrix.empty(Number.class, 5).copy().columnCount());
    }

    @Test
    void rowStreamsBindWhenProducedAndColumnsFollowSubsequentSwaps() {
        final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[] { 1, 2 }, new Integer[] { 3, 4 });
        try (Stream<Stream<Integer>> rows = matrix.rowStreams();
             Stream<Stream<Integer>> columns = matrix.columnStreams()) {
            final var rowIterator = matrixIterator(rows);
            final Stream<Integer> firstRow = rowIterator.next();
            final Stream<Integer> firstColumn = matrixIterator(columns).next();

            matrix.flipVerticallyInPlace();
            matrix.set(1, 0, 10);
            assertEquals(List.of(10, 2), firstRow.toList());
            assertEquals(List.of(10, 2), rowIterator.next().toList());
            assertEquals(List.of(3, 10), firstColumn.toList());
        }
    }

    @Test
    void innerRowIteratorLeavesOnlyTheFailedAndFollowingValuesAfterARejectedStore() {
        final Matrix<Number> matrix = Matrix.wrap(Number.class, new Number[] { 1, 2.5, 3 });

        for (final int capacity : new int[] { 0, 3 }) {
            try (Stream<Stream<Number>> rows = matrix.rowStreams();
                 Stream<Number> firstRow = matrixIterator(rows).next()) {
                final ObjIteratorEx<Number> iterator = matrixIterator(firstRow);
                final Integer[] destination = new Integer[capacity];
                assertThrows(ArrayStoreException.class, () -> iterator.toArray(destination));
                if (capacity != 0) {
                    assertArrayEquals(new Integer[] { 1, null, null }, destination);
                }
                assertEquals(List.of(2.5, 3), iterator.toList());
                assertFalse(iterator.hasNext());
            }
        }
    }

    @Test
    void columnMajorCopyAcceptsLeadingNullAndResumesAtFirstRejectedStore() {
        final Matrix<Number> matrix = Matrix.wrap(Number.class, new Number[] { null, 3 }, new Number[] { 2.5, 4 });
        try (Stream<Number> stream = matrix.columnMajorStream(0, 2)) {
            final ObjIteratorEx<Number> iterator = matrixIterator(stream);
            // Null fits any reference array even when the next value fails after resizing.
            assertThrows(ArrayStoreException.class, () -> iterator.toArray(new Integer[0]));
            assertEquals(List.of(2.5, 3, 4), iterator.toList());
        }

        try (Stream<Number> stream = matrix.columnMajorStream(0, 1)) {
            final ObjIteratorEx<Number> iterator = matrixIterator(stream);
            // Same width as a row, but the wider runtime type rules out a backing-row alias.
            final Object[] destination = { "old", "values" };
            assertSame(destination, iterator.toArray(destination));
            assertArrayEquals(new Object[] { null, 2.5 }, destination);
        }
    }

    @Test
    void partialDiagonalAndColumnCopiesProtectOnlyTheUnconsumedValues() {
        final Integer[][] data = { { 1, 2, 3, 4 }, { 5, 6, 7, 8 }, { 9, 10, 11, 12 }, { null, 14, 15, 16 }, { 17, 18, 19, 20 } };
        for (int row = 0; row < data.length; row++) {
            final Matrix<Integer> matrix = Matrix.copyOf(Integer.class, data);
            checkLine(matrix.mainDiagonalStream(), matrix.rowView(row), new Integer[] { 6, 11, 16, null });
            matrix.setRow(row, data[row]);
            checkLine(matrix.antiDiagonalStream(), matrix.rowView(row), new Integer[] { 7, 10, null, null });
            matrix.setRow(row, data[row]);
            checkLine(matrix.columnStreams().first().get(), matrix.rowView(row), new Integer[] { 5, 9, null, 17 });
        }
    }

    private static void checkLine(final Stream<Integer> stream, final Integer[] target, final Integer[] expected) {
        try (stream) {
            final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
            iterator.advance(1);
            assertThrows(NullPointerException.class, () -> iterator.toArray((Integer[]) null));
            assertSame(target, iterator.toArray(target));
            assertArrayEquals(expected, target);
            assertFalse(iterator.hasNext());
        }
    }
}
