package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.lang.reflect.Array;
import java.util.AbstractList;
import java.util.List;

import org.junit.jupiter.api.Test;

class MatricesTypeAndPolicyTest extends MatrixTestSupport {

    @Test
    void autoOuterProductSkipsSamplingWhenEvenDenseInputsCannotReachTheThreshold() {
        final ByteMatrix empty = ByteMatrix.empty().resize(0, 1);
        final ByteMatrix column = ByteMatrix.wrap(new byte[][] { { 1 }, { 2 } });

        Matrices.runWithParallelMode(ParallelMode.AUTO, () -> {
            assertFalse(Matrices.shouldRunOuterProductInParallel(empty, Integer.MAX_VALUE, i -> fail()));
            assertFalse(Matrices.shouldRunOuterProductInParallel(column, 0, i -> fail()));
            final int atThreshold = Matrices.MIN_COUNT_FOR_PARALLEL / 2;
            assertFalse(Matrices.shouldRunOuterProductInParallel(column, atThreshold - 1, i -> fail()));
            assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, Matrices.shouldRunOuterProductInParallel(column, atThreshold, i -> true));
            assertFalse(Matrices.shouldRunOuterProductInParallel(column, atThreshold, i -> i == 0));
            assertThrows(IllegalArgumentException.class, () -> Matrices.shouldRunOuterProductInParallel(column, -1, i -> true));
        });
    }

    @Test
    @SuppressWarnings("unchecked")
    void zipValidatesResultRankBeforeSnapshotAndAllowsOneMoreDimensionForTheCallback() {
        final Class<Object> rank254 = (Class<Object>) Array.newInstance(Integer.class, new int[254]).getClass();
        final List<Matrix<Object>> empty = List.of(Matrix.empty(Object.class));

        assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(withoutSnapshot(ByteMatrix.empty()), values -> null, rank254));
        assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(withoutSnapshot(IntMatrix.empty()), values -> null, rank254));
        assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(withoutSnapshot(LongMatrix.empty()), values -> null, rank254));
        assertThrows(IllegalArgumentException.class, () -> Matrices.zipToObj(withoutSnapshot(DoubleMatrix.empty()), values -> null, rank254));
        final Class<Object> rank255 = (Class<Object>) rank254.arrayType();
        final IllegalArgumentException invalidRank = assertThrows(IllegalArgumentException.class,
                () -> Matrices.zip(withoutSnapshot(empty.get(0)), values -> null, rank255, String.class));
        assertTrue(invalidRank.getMessage().contains(rank255.getTypeName()));
        final Class<Object> rank253 = (Class<Object>) rank254.getComponentType();
        for (final int count : new int[] { 1, 9 }) {
            final Matrix<Object> result = Matrices.zipToObj(List.of(IntMatrix.wrap(new int[count][1])), values -> null, rank253);
            assertSame(rank253, result.elementType());
            assertSame(rank254, result.rowView(0).getClass());
        }
        assertThrows(IllegalArgumentException.class, () -> Matrices.zip(withoutSnapshot(empty.get(0)), values -> null, Object.class, rank254));
        assertThrows(IllegalArgumentException.class, () -> Matrices.zip(withoutSnapshot(empty.get(0)), (a, b) -> a, rank254));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(empty, rank254)).getMessage().contains("255"));
        assertSame(String.class, Matrices.zip(empty, values -> fail(), rank254, String.class).elementType());
    }

    private static <T> List<T> withoutSnapshot(final T item) {
        return new AbstractList<>() {
            @Override
            public T get(final int index) {
                return item;
            }

            @Override
            public int size() {
                return 1;
            }

            @Override
            public <A> A[] toArray(final A[] array) {
                return fail("Invalid result types must be rejected before allocating the collection snapshot");
            }
        };
    }

    @Test
    void singletonFoldCopiesRowsAndPreservesArrayValuedElements() {
        final int[] item = { 3 };
        final Matrix<int[]> input = Matrix.wrap(int[].class, new int[][][] { { item } });
        final Matrix<int[]> copy = Matrices.zip(List.of(input), (a, b) -> fail(), int[].class);
        final Matrix<Object> widened = Matrices.zip(List.of(input), (a, b) -> fail(), Object.class);

        assertNotSame(input.rowView(0), copy.rowView(0));
        assertSame(int[][].class, copy.rowView(0).getClass());
        assertSame(item, copy.get(0, 0));
        assertSame(item, widened.get(0, 0));
        widened.set(0, 0, "changed");
        assertSame(item, input.get(0, 0));
    }
}
