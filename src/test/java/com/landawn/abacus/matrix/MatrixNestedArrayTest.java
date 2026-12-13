package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.util.IdentityHashMap;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MatrixNestedArrayTest extends MatrixTestSupport {
    private static final int LEVELS = 12;

    private static final class Leaf {
        int comparisons;
        int hashes;

        @Override
        public boolean equals(final Object other) {
            comparisons++;
            return other instanceof Leaf;
        }

        @Override
        public int hashCode() {
            hashes++;
            return 7;
        }
    }

    @Test
    void sharedBranchesWithInternalCyclesHaveDepthSensitiveHashesWithoutExpandingEveryPath() {
        final Leaf leaf = new Leaf();
        final Matrix<Object> left = alternatingBranches(leaf);
        final Matrix<Object> right = alternatingBranches(new Leaf());

        assertTrue(left.equals(right));
        // The same branch occurs at depth 1 and, inside a singleton wrapper, at depth 2.
        final int expected = 62 + 31 * (31 + branchHash(1)) + (31 + branchHash(2));
        assertEquals(expected, left.hashCode());
        assertEquals(expected, right.hashCode());
        // Even reusing adjacent siblings, expanding the 24 branch arrays visits this leaf 4,096 times.
        assertTrue(leaf.comparisons <= 4, "Leaf comparisons: " + leaf.comparisons);
        assertTrue(leaf.hashes <= 4, "Leaf hashes: " + leaf.hashes);
    }

    private static Matrix<Object> alternatingBranches(final Leaf leaf) {
        Object[] a = { leaf, null };
        a[1] = a;
        Object[] b = new Object[1];
        b[0] = new Object[] { b };
        for (int level = 0; level < LEVELS; level++) {
            final Object[] next = { a, b };
            // Vary the arity so the coefficient of the nesting depth stays nonzero after int overflow.
            b = new Object[] { b, a, a };
            a = next;
        }
        return matrix(new Object[] { a, new Object[] { a } });
    }

    private static int branchHash(final int depth) {
        int a = 31 * (31 + 7) + depth + LEVELS;
        int b = 31 + 31 + depth + LEVELS;
        for (int level = 0; level < LEVELS; level++) {
            final int next = 31 * (31 + a) + b;
            b = 31 * (31 * (31 + b) + a) + a;
            a = next;
        }
        return a;
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 2 })
    void branchesReturningToASharedAncestorKeepItsDepth(final int wrappers) {
        final Leaf leaf = new Leaf();
        final Matrix<Object> left = rootCycle(leaf, wrappers);
        final Matrix<Object> right = rootCycle(new Leaf(), wrappers);
        assertEquals(left, right);

        // Every path goes through the same initial chain, regardless of the branch depth.
        int hash = 31 * (31 + 7) + wrappers;
        for (int level = 0; level < LEVELS; level++) {
            // Three children keep the coefficient of the back reference odd through int overflow.
            hash = 31 * (31 * (31 + hash) + (31 + hash)) + hash;
        }
        final int expected = 62 + 31 * (wrappers + 1) + hash; // One row, one cell and the initial chain.
        assertEquals(expected, left.hashCode());
        assertEquals(expected, right.hashCode());
        // Expanding each path separately visits the leaf 3^LEVELS times.
        assertTrue(leaf.comparisons <= 4, "Leaf comparisons: " + leaf.comparisons);
        assertTrue(leaf.hashes <= 4, "Leaf hashes: " + leaf.hashes);
    }

    private static Matrix<Object> rootCycle(final Leaf leaf, final int wrappers) {
        return matrix(rootCycleCell(leaf, wrappers));
    }

    private static Object[] rootCycleCell(final Leaf leaf, final int wrappers) {
        final Object[] root = new Object[1];
        Object[] branch = { leaf, root };
        for (int level = 0; level < LEVELS; level++) {
            branch = new Object[] { branch, new Object[] { branch }, branch };
        }
        root[0] = branch;
        Object[] cell = root;
        for (int i = 0; i < wrappers; i++) {
            cell = new Object[] { cell };
        }
        return cell;
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void unrelatedSiblingsDoNotExpandASharedCycle(final boolean referenceSibling) {
        final Leaf leaf = new Leaf();
        final Object[] left = { 17, rootCycleCell(leaf, 0), referenceSibling ? new Object[] { 5 } : new int[] { 5 } };
        final Object[] right = { 17, rootCycleCell(new Leaf(), 0), referenceSibling ? new Object[] { 5 } : new int[] { 5 } };
        final Matrix<Object> a = matrix(left);
        final Matrix<Object> b = matrix(right);

        // The middle child's root stays at depth 1 throughout its traversal.
        int branch = 31 * (31 + 7) + 1;
        for (int level = 0; level < LEVELS; level++) {
            branch = 31 * (31 * (31 + branch) + (31 + branch)) + branch;
        }
        final int expected = 62 + 31 * (31 * (31 + 17) + (31 + branch)) + java.util.Arrays.hashCode(new int[] { 5 });
        assertEquals(a, b);
        assertEquals(expected, a.hashCode());
        assertEquals(expected, b.hashCode());
        assertTrue(leaf.comparisons <= 4, "Leaf comparisons: " + leaf.comparisons);
        assertTrue(leaf.hashes <= 4, "Leaf hashes: " + leaf.hashes);
    }

    @Test
    void cachedBranchesExpireWhenAFrameIsReusedForADifferentAncestor() {
        final Object[] first = new Object[1];
        final Object[] branch = { first, new Object[6] };
        first[0] = branch;
        final Object[] second = { branch };
        final Matrix<Object> left = matrix(new Object[] { first, second });

        final Object[] x = new Object[1];
        final Object[] y = { x, new Object[6] };
        x[0] = y;
        final Matrix<Object> right = matrix(new Object[] { x, x });

        // The second path enters through the same branch at the same depth, but the
        // first path's ancestor has gone. The cycle now closes at the branch itself.
        final int firstHash = 31 + pairHash(1);
        final int secondHash = 31 + pairHash(31 + 2);
        assertEquals(62 + 31 * (31 + firstHash) + secondHash, left.hashCode());
        assertEquals(62 + 31 * (31 + firstHash) + firstHash, right.hashCode());
        assertFalse(left.equals(right));
        assertFalse(right.equals(left));
    }

    @Test
    void cachedBranchesKeepRootReferencesFixedWhileTheirInternalCyclesMove() {
        final Object[] root = new Object[2];
        // Include enough entries to exercise cache reuse even for this small graph.
        final Object[] shared = { root, null, null, null, null, null, null, null };
        shared[1] = shared;
        root[0] = shared;
        root[1] = new Object[] { shared };

        // The first reference contributes zero in both places. The self-cycle contributes 1, then 2.
        final int trailingNulls = 31 * 31 * 31 * 31 * 31 * 31;
        final int atOne = (31 * 31 + 1) * trailingNulls;
        final int atTwo = (31 * 31 + 2) * trailingNulls;
        assertEquals(62 + 31 * (31 + atOne) + (31 + atTwo), matrix(root).hashCode());
    }

    @ParameterizedTest
    @ValueSource(ints = { -1, 0, 2 })
    void movingAnEnclosingBranchShiftsOnlyTheCyclesInsideIt(final int outerReferenceIndex) {
        final Object[] left = movingBranch(outerReferenceIndex);
        final Object[] right = movingBranch(outerReferenceIndex);
        final int expected = 62 + uncachedHash(left, new IdentityHashMap<>());
        assertEquals(expected, matrix(left).hashCode());
        assertEquals(expected, matrix(right).hashCode());
        assertEquals(matrix(left), matrix(right));
        assertFalse(matrix(left).equals(matrix(movingBranch(outerReferenceIndex == 0 ? 2 : 0))));
    }

    private static Object[] movingBranch(final int outerReferenceIndex) {
        final Object[] outer = new Object[2];
        final Object[] inner = new Object[2];
        final Object[] shared = { inner, null, inner, new Object[5] };
        // Try a single ancestor and both discovery orders for two different ancestors.
        if (outerReferenceIndex >= 0) {
            shared[outerReferenceIndex] = outer;
        }
        shared[1] = shared;
        inner[0] = shared;
        inner[1] = new Object[] { shared };
        outer[0] = inner;
        outer[1] = new Object[0];
        // Visit the whole graph at two depths, and its shared branch at two depths within each visit.
        return new Object[] { outer, new Object[] { outer } };
    }

    // Small test graphs can afford an independent traversal of every path.
    private static int uncachedHash(final Object[] array, final IdentityHashMap<Object[], Integer> path) {
        final Integer depth = path.get(array);
        if (depth != null) {
            return depth;
        }
        path.put(array, path.size());
        int hash = 1;
        for (final Object value : array) {
            hash = 31 * hash + (value instanceof Object[] child ? uncachedHash(child, path) : java.util.Objects.hashCode(value));
        }
        path.remove(array);
        return hash;
    }

    @Test
    void enteringTheSameCycleThroughAnotherMemberChangesWhereTheTraversalStops() {
        // Use a large enough second child to exercise the decision to cache this pair.
        final Object[] a = { null, new Object[6] };
        final Object[] b = { a, new Object[6] };
        a[0] = b;
        final Matrix<Object> left = matrix(new Object[] { a, b });

        final Object[] x = { null, new Object[6] };
        final Object[] y = { x, new Object[6] };
        x[0] = y;
        final Object[] copyOfY = { x, new Object[6] };
        final Matrix<Object> right = matrix(new Object[] { x, copyOfY });

        // The pair (a, x) matches under the first child. Under the second, only b is an ancestor.
        assertFalse(left.equals(right));
        assertFalse(right.equals(left));
        final int cycleHash = pairHash(pairHash(1));
        assertEquals(62 + 31 * (31 + cycleHash) + cycleHash, left.hashCode());
        assertEquals(62 + 31 * (31 + cycleHash) + pairHash(pairHash(pairHash(2))), right.hashCode());
    }

    private static int pairHash(final int first) {
        return 31 * (31 + first) + java.util.Arrays.hashCode(new Object[6]);
    }

    private static Matrix<Object> matrix(final Object[] cell) {
        return Matrix.wrap(Object.class, new Object[] { cell });
    }

    @Test
    void aShortSharedBranchWithAnExpensiveLeafIsStillWorthCaching() {
        final Leaf leaf = new Leaf();
        final Matrix<Object> left = sharedWideLeaf(leaf);
        final Matrix<Object> right = sharedWideLeaf(new Leaf());
        assertEquals(left, right);
        assertEquals(left.hashCode(), right.hashCode());
        assertEquals(1024, leaf.comparisons);
        assertEquals(1024, leaf.hashes);
    }

    private static Matrix<Object> sharedWideLeaf(final Leaf leaf) {
        final Object[] values = new Object[1024];
        java.util.Arrays.fill(values, leaf);
        return repeatedBranch(new Object[] { values, new Object[0] });
    }

    @Test
    void sharedBranchesAlsoCountTheCostOfPrimitiveArrayLeaves() {
        final Leaf leaf = new Leaf();
        final Matrix<Object> left = repeatedBranch(new Object[] { new int[1024], new Object[0], new Object[0], leaf });
        final Matrix<Object> right = repeatedBranch(new Object[] { new int[1024], new Object[0], new Object[0], new Leaf() });
        assertEquals(left, right);
        assertEquals(left.hashCode(), right.hashCode());
        // The counter follows the costly leaf. Only one of the 512 paths should scan it.
        assertEquals(1, leaf.comparisons);
        assertEquals(1, leaf.hashes);
    }

    private static Matrix<Object> repeatedBranch(final Object[] branch) {
        final Object[] cell = new Object[512];
        for (int i = 0; i < cell.length; i++) {
            cell[i] = new Object[] { branch };
        }
        return matrix(cell);
    }

    @Test
    void shortParentsInheritTheWeightOfAlreadyCachedChildren() {
        final Leaf leaf = new Leaf();
        final Matrix<Object> left = cachedChildren(leaf);
        final Matrix<Object> right = cachedChildren(new Leaf());
        assertEquals(left, right);
        assertEquals(left.hashCode(), right.hashCode());
        assertEquals(1, leaf.comparisons);
        assertEquals(1, leaf.hashes);
    }

    private static Matrix<Object> cachedChildren(final Leaf leaf) {
        final Object[] shared = { new Object[3], new Object[3] };
        final Object[] parent = { shared, shared, leaf };
        final Object[] cell = new Object[513];
        cell[0] = shared; // Both children of parent will be cache hits on its very first visit.
        for (int i = 1; i < cell.length; i++) {
            cell[i] = new Object[] { parent };
        }
        return matrix(cell);
    }

    @ParameterizedTest
    @ValueSource(ints = { 1, 80 })
    void sharedIndirectCyclesReuseCompletedBranchesAtDifferentDepths(final int wrappers) {
        final int levels = 20;
        final Leaf leaf = new Leaf();
        final Object[] graph = indirectCycles(leaf, levels, wrappers);
        final Matrix<Object> left = matrix(graph);
        final Matrix<Object> right = matrix(indirectCycles(new Leaf(), levels, wrappers));
        assertEquals(left, right);
        assertEquals(matrix(new Object[] { graph }), matrix(new Object[] { graph }));

        // At depth d a wrapped back reference contributes 31 * wrappers + d. Use the
        // previous level at depths d + 1 and d + 2. Track the constant and the
        // coefficient of d separately so the oracle doesn't expand 2^20 paths.
        int hash = 31 + 7;
        int weight = 0;
        for (int level = 0; level < levels; level++) {
            hash = 31 * (31 * 31 * (wrappers + 1) + hash + weight) + 31 + hash + 2 * weight;
            weight = 31 * (31 + weight) + weight;
        }
        assertEquals(62 + hash, left.hashCode());
        assertEquals(62 + hash, right.hashCode());
        assertTrue(leaf.comparisons <= 4, "Leaf comparisons: " + leaf.comparisons);
        assertTrue(leaf.hashes <= 4, "Leaf hashes: " + leaf.hashes);
    }

    private static Object[] indirectCycles(final Leaf leaf, final int levels, final int wrappers) {
        Object[] branch = { leaf };
        for (int level = 0; level < levels; level++) {
            final Object[] node = { null, branch, new Object[] { branch } };
            node[0] = node;
            for (int i = 0; i < wrappers; i++) {
                node[0] = new Object[] { node[0] };
            }
            branch = node;
        }
        return branch;
    }

    @ParameterizedTest
    @ValueSource(ints = { 1, 3, 80 })
    void enteringAnIndirectCycleThroughAnIntermediateMemberRechecksBothPaths(final int length) {
        final Object[] a = { null, new Object[6] };
        final Object[] b = { a };
        final Object[] x = { null, new Object[6] };
        final Object[] y = { x };
        a[0] = b;
        x[0] = y;
        for (int i = 1; i < length; i++) {
            a[0] = new Object[] { a[0] };
            x[0] = new Object[] { x[0] };
        }
        final Object[] left = { a, b };
        final Object[] right = { x, new Object[] { x } };
        assertEquals(62 + uncachedHash(left, new IdentityHashMap<>()), matrix(left).hashCode());
        assertEquals(62 + uncachedHash(right, new IdentityHashMap<>()), matrix(right).hashCode());
        assertFalse(matrix(left).equals(matrix(right)));
        assertFalse(matrix(right).equals(matrix(left)));
    }

    @Test
    void aCycleWithManyReturnPathsStillChecksTheLastBackReference() {
        final Object[] hub = new Object[80];
        for (int i = 0; i < hub.length; i++) {
            hub[i] = new Object[] { hub };
        }
        // On the second visit only the left path contains the last source of a
        // back reference. Reusing a partially guarded result would hide the difference.
        final Object[] left = { hub, hub[hub.length - 1] };
        final Object[] right = { hub, new Object[] { hub } };
        assertEquals(62 + uncachedHash(left, new IdentityHashMap<>()), matrix(left).hashCode());
        assertEquals(62 + uncachedHash(right, new IdentityHashMap<>()), matrix(right).hashCode());
        assertFalse(matrix(left).equals(matrix(right)));
        assertFalse(matrix(right).equals(matrix(left)));
    }

    @Test
    void wideUnsharedTreesFitInABoundedHeap() throws IOException, InterruptedException {
        // Measuring total allocations cannot distinguish short-lived entries from retained ones.
        ExactProductAndRenderingFixesTest.runInChildJvm(WideTree.class, List.of("-Xmx72m"));
    }

    static final class WideTree {
        public static void main(final String[] args) {
            final Object[][][] tree = new Object[500_000][2][3];
            final Matrix<Object> values = matrix(tree);
            assertEquals(62 + java.util.Arrays.deepHashCode(tree), values.hashCode());
            // Distinct roots force deep equality without doubling the heap needed for the input.
            assertEquals(values, matrix(tree.clone()));
        }
    }

    @Test
    void shallowTreesDoNotAllocateAPerCellCache() {
        final Matrix<Object> left = Matrix.empty(Object.class).resize(1, 8192);
        final Matrix<Object> right = left.copy();
        for (int i = 0; i < left.columnCount(); i++) {
            left.set(0, i, new Object[] { new Object[] { new Object[] { i }, new Object[] { i + 1 } } });
            right.set(0, i, new Object[] { new Object[] { new Object[] { i }, new Object[] { i + 1 } } });
        }
        assertEquals(left, right);
        final int expected = right.hashCode();
        assertEquals(expected, left.hashCode());

        if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean && bean.isThreadAllocatedMemorySupported()
                && bean.isThreadAllocatedMemoryEnabled()) {
            final long start = bean.getCurrentThreadAllocatedBytes();
            final boolean equal = left.equals(right);
            final int hash = left.hashCode();
            final long allocated = bean.getCurrentThreadAllocatedBytes() - start;
            assertTrue(equal);
            assertEquals(expected, hash);
            // The stack and active path tables are shared across cells of the same operation.
            assertTrue(allocated < 65536, "Allocated " + allocated + " bytes for shallow trees");
        }
    }

    @Test
    void appendedArraysUseFreshPathsAndCommitOnlyCompleteCells() {
        final Object[] repeated = { "first", null };
        repeated[1] = repeated;
        final Object failing = new Object() {
            @Override
            public String toString() {
                throw new IllegalStateException();
            }
        };
        final Object[] last = { "unfinished", failing };
        final Matrix<Object> values = Matrix.wrap(Object.class, new Object[] { repeated, 1 }, new Object[] { repeated, last });
        final StringBuilder output = new StringBuilder("prefix ");
        assertThrows(IllegalStateException.class, () -> values.appendTo(output));
        assertEquals("prefix [[first, [...]], 1]\n[[first, [...]], ", output.toString());

        last[1] = new Object[] { repeated };
        output.setLength(0);
        values.appendTo(output);
        assertEquals("[[first, [...]], 1]\n[[first, [...]], [unfinished, [[first, [...]]]]]", output.toString());
        assertEquals(output.toString(), values.toMultilineString());
    }

    @Test
    void appendingManyArrayCellsReusesTraversalStorage() {
        final Object[] cell = { "x", null };
        cell[1] = cell;
        final Matrix<Object> values = Matrix.empty(Object.class).resize(8, 1024, cell);
        final StringBuilder output = new StringBuilder(120_000);
        values.appendTo(output);
        final String expected = output.toString();
        output.setLength(0);

        if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean && bean.isThreadAllocatedMemorySupported()
                && bean.isThreadAllocatedMemoryEnabled()) {
            final long start = bean.getCurrentThreadAllocatedBytes();
            values.appendTo(output);
            final long allocated = bean.getCurrentThreadAllocatedBytes() - start;
            // The output already fits. A new path table or rendered string per cell would exceed this by an order of magnitude.
            assertTrue(allocated < 65_536, "Allocated " + allocated + " bytes");
            assertEquals(expected, output.toString());
        }
    }
}
