package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("base-test")
class MatrixArrayBranchTest extends MatrixTestSupport {
    private static final class Value {
        int comparisons;
        int hashes;
        IllegalStateException failure;

        @Override
        public boolean equals(final Object other) {
            comparisons++;
            if (failure != null) {
                throw failure;
            }
            return other instanceof Value;
        }

        @Override
        public int hashCode() {
            hashes++;
            if (failure != null) {
                throw failure;
            }
            return 17;
        }
    }

    @Test
    void aReferenceChildDoesNotHideTheCostOfLargePrimitiveOrScalarSiblings() {
        for (int shape = 0; shape < 3; shape++) {
            final Value value = new Value();
            final Object[] left = branch(value, shape);
            final Object[] right = branch(new Value(), shape);
            final Matrix<Object> a = repeated(left);
            final Matrix<Object> b = repeated(right);

            assertEquals(a, b);
            assertEquals(a.hashCode(), b.hashCode());
            // Reuse the branch through distinct wrappers inside each cell, then re-evaluate it in the next cell.
            assertEquals(2, value.comparisons);
            assertEquals(2, value.hashes);

            value.failure = new IllegalStateException("user code");
            assertSame(value.failure, assertThrows(IllegalStateException.class, () -> a.equals(b)));
            assertSame(value.failure, assertThrows(IllegalStateException.class, a::hashCode));
            value.failure = null;
            right[1] = "changed";
            assertFalse(a.equals(b));
            assertEquals(Arrays.deepHashCode(b.unsafeBackingArray()), b.hashCode());
        }
    }

    @Test
    void singleChildArraysCannotEvictSharedBranches() {
        for (int ancestors = 0; ancestors <= 2; ancestors++) {
            final Value value = new Value();
            final Matrix<Object> a = nestedBranches(value, ancestors);
            final Matrix<Object> b = nestedBranches(new Value(), ancestors);

            assertEquals(a, b);
            assertEquals(a.hashCode(), b.hashCode());
            assertEquals(1, value.comparisons, "Active ancestors " + ancestors);
            assertEquals(1, value.hashes, "Active ancestors " + ancestors);
        }
    }

    private static Matrix<Object> nestedBranches(final Value value, final int ancestors) {
        final Object[] inner = new Object[1];
        final Object[] outer = { inner };
        final Object[] links = switch (ancestors) {
            case 0 -> new Object[0];
            case 1 -> new Object[] { inner };
            default -> new Object[] { outer, inner };
        };
        Object[] branch = { value, new Object[6], links };

        for (int level = 0; level < 5; level++) {
            // Fill a complete cache between visits. Losing the branch at each level doubles the work.
            final Object[] parent = new Object[1026];
            parent[0] = parent[parent.length - 1] = branch;
            for (int i = 1; i < parent.length - 1; i++) {
                parent[i] = new Object[] { new byte[62], links };
            }
            branch = parent;
        }

        inner[0] = branch;
        return Matrix.wrap(Object.class, new Object[] { new Object[] { outer, null } });
    }

    private static Object[] branch(final Value value, final int shape) {
        if (shape == 0) {
            return new Object[] { new long[1024], value, new Object[] { 1 } };
        } else if (shape == 1) {
            return new Object[] { new Object[] { 1 }, value, new long[1024] };
        }
        final Object[] values = new Object[64];
        values[0] = new Object[] { 1 };
        values[1] = value;
        return values;
    }

    private static Matrix<Object> repeated(final Object[] branch) {
        final Object[] cell = new Object[257];
        for (int i = 0; i < cell.length; i++) {
            cell[i] = new Object[] { branch };
        }
        return Matrix.wrap(Object.class, new Object[] { cell, cell });
    }

    @Test
    void expiredCyclesAreRemovedEvenWhenSeveralEntriesShareABucket() {
        final int count = 64;
        final Matrix<Object> a = cycles(count, false);
        final Matrix<Object> b = cycles(count, false);
        final Matrix<Object> different = cycles(count, true);

        // First each branch points at its parent at depth 1. On the next pass the
        // parent is a different wrapper, and its old parent points to the branch at depth 2.
        final int sixNulls = 31 * 31 * 31 * 31 * 31 * 31;
        final int first = 31 + 31 * (31 + 1) + sixNulls;
        final int second = 31 + 31 * (31 + (31 + 2)) + sixNulls;
        int hash = 1;
        for (int i = 0; i < 2 * count; i++) {
            hash = 31 * hash + (i < count ? first : second);
        }
        assertEquals(62 + hash, a.hashCode());
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertFalse(a.equals(different));
        assertFalse(different.equals(a));
    }

    private static Matrix<Object> cycles(final int count, final boolean repeatLastParent) {
        final Object[] cell = new Object[2 * count];
        for (int i = 0; i < count; i++) {
            final Object[] parent = new Object[1];
            final Object[] branch = { parent, new Object[6] };
            parent[0] = branch;
            cell[i] = parent;
            cell[i + count] = repeatLastParent && i == count - 1 ? parent : new Object[] { branch };
        }
        return Matrix.wrap(Object.class, new Object[] { cell });
    }

    @Test
    void arrayBranchStorageIsReusedAcrossCellsOfDifferentWidths() {
        final Matrix<Object> a = Matrix.empty(Object.class).resize(1, 4096);
        final Matrix<Object> b = a.copy();
        for (int i = 0; i < a.columnCount(); i++) {
            // Exercise linear searches, the optional hash index and clearing a wide index before a narrow cell.
            final int width = i % 2 == 0 ? 2 : 9;
            final Object[][][] x = new Object[width][2][3];
            final Object[][][] y = new Object[width][2][3];
            x[0][0][0] = y[0][0][0] = i;
            a.set(0, i, x);
            b.set(0, i, y);
        }
        final int expected = Arrays.deepHashCode(a.unsafeBackingArray());
        final Runnable check = () -> {
            assertEquals(a, b);
            assertEquals(expected, a.hashCode());
        };
        check.run();
        final long[] bytes = allocatedBy(check);
        if (bytes != null) {
            final long caller = bytes[0] - bytes[1];
            assertTrue(caller < 64 * 1024, () -> "Allocated " + caller + " bytes for nested arrays");
        }
    }
}
