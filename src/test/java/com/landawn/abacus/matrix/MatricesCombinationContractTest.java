package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Vector;
import java.util.function.Consumer;
import java.util.function.Function;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MatricesCombinationContractTest extends MatrixTestSupport {

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void sequentialPrimitiveZipsRespectCallbackArrayOwnership(final boolean share) {
        final var bytes = List.of(ByteMatrix.wrap(new byte[][] { { 2 }, { 4 }, { 6 }, { 8 } }), ByteMatrix.wrap(new byte[][] { { 1 }, { 3 }, { 5 }, { 7 } }));
        final var ints = List.of(bytes.get(0).toIntMatrix(), bytes.get(1).toIntMatrix());
        final var longs = List.of(bytes.get(0).toLongMatrix(), bytes.get(1).toLongMatrix());
        final var doubles = List.of(bytes.get(0).toDoubleMatrix(), bytes.get(1).toDoubleMatrix());
        final var sums = IntMatrix.wrap(new int[][] { { 3 }, { 7 }, { 11 }, { 15 } });
        final var strings = Matrix.wrap(new String[][] { { "[2, 1]" }, { "[4, 3]" }, { "[6, 5]" }, { "[8, 7]" } });

        assertZip(sums, share, capture -> Matrices.zipToInt(bytes, v -> {
            capture.accept(v);
            return v[0] + v[1];
        }, share));
        assertZip(sums.toLongMatrix(), share, capture -> Matrices.zipToLong(ints, v -> {
            capture.accept(v);
            return (long) v[0] + v[1];
        }, share));
        assertZip(sums.toDoubleMatrix(), share, capture -> Matrices.zipToDouble(ints, v -> {
            capture.accept(v);
            return (double) v[0] + v[1];
        }, share));
        assertZip(sums.toDoubleMatrix(), share, capture -> Matrices.zipToDouble(longs, v -> {
            capture.accept(v);
            return (double) v[0] + v[1];
        }, share));
        assertZip(strings, share, capture -> Matrices.zipToObj(bytes, v -> {
            capture.accept(v);
            return Arrays.toString(v);
        }, share, String.class));
        assertZip(strings, share, capture -> Matrices.zipToObj(ints, v -> {
            capture.accept(v);
            return Arrays.toString(v);
        }, share, String.class));
        assertZip(strings, share, capture -> Matrices.zipToObj(longs, v -> {
            capture.accept(v);
            return Arrays.toString(v);
        }, share, String.class));
        assertZip(Matrix.wrap(new String[][] { { "[2.0, 1.0]" }, { "[4.0, 3.0]" }, { "[6.0, 5.0]" }, { "[8.0, 7.0]" } }), share,
                capture -> Matrices.zipToObj(doubles, v -> {
                    capture.accept(v);
                    return Arrays.toString(v);
                }, share, String.class));
    }

    private static void assertZip(final Object expected, final boolean share, final Function<Consumer<Object>, ?> zip) {
        final List<Object> captured = new ArrayList<>();
        assertEquals(expected, zip.apply(captured::add));
        assertEquals(4, captured.size());
        final var identities = Collections.newSetFromMap(new IdentityHashMap<>());
        identities.addAll(captured);
        assertEquals(share ? 1 : 4, identities.size());
    }

    @Test
    void emptyPrimitiveZipsNeverInvokeTheCallback() {
        assertEquals(IntMatrix.empty(), Matrices.zipToInt(List.of(ByteMatrix.empty()), v -> fail("empty byte zip")));
        assertEquals(LongMatrix.empty(), Matrices.zipToLong(List.of(IntMatrix.empty()), v -> fail("empty int zip")));
        assertEquals(DoubleMatrix.empty(), Matrices.zipToDouble(List.of(IntMatrix.empty()), v -> fail("empty int zip")));
        assertEquals(DoubleMatrix.empty(), Matrices.zipToDouble(List.of(LongMatrix.empty()), v -> fail("empty long zip")));
    }

    @Test
    void objectZipCombinesTwoInputsInParallelAndCopiesASingleInput() {
        final var left = Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } });
        final var right = Matrix.wrap(new Integer[][] { { 10, 20 }, { 30, 40 } });
        final var combined = Matrices.callWithParallelMode(ParallelMode.FORCE_ON, () -> Matrices.zip(List.of(left, right), Integer::sum, Integer.class));
        assertEquals(Matrix.wrap(new Integer[][] { { 11, 22 }, { 33, 44 } }), combined);

        final var single = Matrix.wrap(new String[][][] { { { "value" } } });
        final var copy = Matrices.zip(List.of(single), (a, b) -> fail("binary operator for one input"), CharSequence[].class);
        assertEquals(CharSequence[][].class, copy.rowView(0).getClass());
        assertEquals("value", copy.get(0, 0)[0]);
        assertNotSame(single.rowView(0), copy.rowView(0));
    }

    @Test
    void zipRevalidatesTheShapeOfTheSnapshot() {
        final var present = ByteMatrix.wrap(new byte[][] { { 1 } });
        final var wrongShape = ByteMatrix.wrap(new byte[][] { { 1, 2 } });
        for (final var snapshot : List.of(Collections.<ByteMatrix> singletonList(null), Arrays.asList(present, null), List.of(present, wrongShape))) {
            final List<ByteMatrix> changing = changingOnSnapshot(List.of(present), snapshot);
            assertThrows(IllegalArgumentException.class, () -> Matrices.zipToInt(changing, cells -> fail("zip should reject snapshot")));
        }
    }

    @Test
    void typedStackRevalidatesTheShapeAndElementTypeOfTheSnapshot() {
        final var ints = Matrix.wrap(new Integer[][] { { 1 }, { 2 } });
        for (final var snapshot : List.of(Collections.<Matrix<Integer>> emptyList(), Collections.<Matrix<Integer>> singletonList(null),
                Arrays.asList(ints, null))) {
            final List<Matrix<Integer>> changing = changingOnSnapshot(List.of(ints), snapshot);
            assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(changing, Integer.class));
        }

        // Simulate a caller using an erased collection type to store a matrix of the wrong element type.
        final var strings = Matrix.wrap(new String[][] { { "a" }, { "b" } });
        @SuppressWarnings({ "rawtypes", "unchecked" })
        final List<Matrix<Integer>> wrongType = (List) List.of(strings);
        assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(changingOnSnapshot(List.of(ints), wrongType), Integer.class));
        assertThrows(IllegalArgumentException.class, () -> Matrices.zip(changingOnSnapshot(List.of(ints), wrongType), Integer::sum, Integer.class));
    }

    @Test
    void typedOperationsRevalidateCollectionsThatChangeBetweenChecks() {
        final var matrix = Matrix.wrap(new Integer[][] { { 1 } });
        final List<Matrix<Integer>> emptiedAfterSizeCheck = new ArrayList<>(List.of(matrix)) {
            @Override
            public boolean isEmpty() {
                final boolean empty = super.isEmpty();
                clear();
                return empty;
            }
        };
        assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(emptiedAfterSizeCheck, Integer.class));
        assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(Collections.singletonList(null), Integer.class));
        assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(nullOnSecondTraversal(matrix), Integer.class));
        assertThrows(IllegalArgumentException.class, () -> Matrices.zip(nullOnSecondTraversal(matrix), Integer::sum, Integer.class));
    }

    private static <T> List<T> nullOnSecondTraversal(final T matrix) {
        return new ArrayList<>(List.of(matrix)) {
            private int accesses;

            @Override
            public Iterator<T> iterator() {
                if (++accesses == 2) {
                    set(0, null);
                }
                return super.iterator();
            }

            @Override
            public <A> A[] toArray(final A[] a) {
                if (++accesses == 2) {
                    set(0, null);
                }
                return super.toArray(a);
            }
        };
    }

    @Test
    void stackRejectsDimensionOverflowEvenWhenThereAreNoCells() {
        final var wide = Matrix.empty(String.class, Integer.MAX_VALUE);
        final var narrow = Matrix.empty(String.class, 1);
        final var horizontal = List.of(wide, narrow);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(horizontal, String.class)).getMessage()
                .contains("Merged column count overflow"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> Matrices.stackHorizontally(changingOnSnapshot(List.of(narrow), horizontal), String.class))
                .getMessage()
                .contains("Merged column count overflow"));

        final var tall = Matrix.empty(String.class).resize(1 << 15, 0);
        final var vertical = Collections.nCopies(1 << 16, tall);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(vertical, String.class)).getMessage()
                .contains("Merged row count overflow"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(changingOnSnapshot(List.of(tall), vertical), String.class))
                .getMessage()
                .contains("Merged row count overflow"));
    }

    @Test
    void typedVerticalStackCopiesRowsAlreadyOfTheRequestedType() {
        final var top = Matrix.wrap(new Number[][] { { 1, 2.5 } });
        final var bottom = Matrix.wrap(new Integer[][] { { 3, 4 } });
        final var stacked = Matrices.stackVertically(List.of(top, bottom), Number.class);
        assertEquals(Matrix.wrap(new Number[][] { { 1, 2.5 }, { 3, 4 } }), stacked);
        assertNotSame(top.rowView(0), stacked.rowView(0));
        stacked.set(1, 0, 5.5);
        assertEquals(3, bottom.get(0, 0));
    }

    @Test
    void horizontalStackOfTallMatricesOwnsEveryResultRow() {
        final var column = IntMatrix.empty().resize(9, 1);
        final var other = IntMatrix.empty().resize(9, 2);
        column.set(8, 0, 3);
        other.set(8, 1, 5);
        final var result = Matrices.stackHorizontally(List.of(column, other, column));
        assertEquals(9, result.rowCount());
        assertEquals(4, result.columnCount());
        assertArrayEquals(new int[] { 0, 0, 0, 0 }, result.rowCopy(0));
        assertArrayEquals(new int[] { 3, 0, 5, 3 }, result.rowCopy(8));
        result.set(8, 0, 42);
        assertEquals(3, column.get(8, 0));
        assertEquals(3, result.get(8, 3));
    }

    @Test
    void commonElementTypeReportsNullMatricesByIndex() {
        @SuppressWarnings("unchecked")
        final Matrix<Integer>[] inputs = (Matrix<Integer>[]) new Matrix<?>[2];
        assertTrue(assertThrows(IllegalArgumentException.class, () -> Matrices.resolveCommonElementType(inputs)).getMessage().contains("[0]"));
        inputs[0] = Matrix.empty(Integer.class);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> Matrices.resolveCommonElementType(inputs)).getMessage().contains("[1]"));
    }

    @Test
    void commonElementTypePrefersTheNearestSharedSuperclass() {
        assertEquals(AbstractList.class, Matrices.resolveCommonAssignableType(ArrayList.class, Vector.class));
        assertEquals(AbstractList.class, Matrices.resolveCommonAssignableType(Vector.class, ArrayList.class));
    }

    @Test
    void indexedMappersKeepTheirPositionWhenAnIndividualReadFails() {
        final IOException checked = new IOException("mapper failed");
        try (var stream = Matrices.mapIndices(2, 2, (row, column) -> {
            if (row == 0 && column == 0) {
                throw checked;
            }
            return row * 2 + column;
        }, false)) {
            final var it = stream.iterator();
            assertSame(checked, assertThrows(RuntimeException.class, it::next).getCause());
            assertArrayEquals(new Integer[] { 1, 2, 3 }, it.toArray(new Integer[0]));
            final Integer[] empty = {};
            assertSame(empty, it.toArray(empty));
        }

        try (var stream = Matrices.mapIndicesToInt(2, 2, (row, column) -> {
            if (row == 0 && column == 0) {
                throw checked;
            }
            return row * 2 + column;
        }, false)) {
            final var it = stream.iterator();
            assertSame(checked, assertThrows(RuntimeException.class, it::nextInt).getCause());
            assertArrayEquals(new int[] { 1, 2, 3 }, it.toList().toArray());
            assertArrayEquals(new int[0], it.toArray());
        }
    }

    @Test
    void gappedIndexWindowsAvoidInvokingTheMapperOnDiscardedCells() {
        final List<Integer> mapped = new ArrayList<>();
        final List<List<Integer>> windows = new ArrayList<>();
        Matrices.mapIndices(2, 3, (row, column) -> {
            final int index = row * 3 + column;
            mapped.add(index);
            return index;
        }, false).forEachPair(3, (first, second) -> windows.add(List.of(first, second)));
        assertEquals(List.of(List.of(0, 1), List.of(3, 4)), windows);
        assertEquals(List.of(0, 1, 3, 4), mapped);
    }

    @Test
    void emptyKernelRangesCreateNoScratchAndInvokeNoActions() {
        Matrices.matrixMultiplyExactInParallel(2, 0, Integer.BYTES, width -> fail("scratch for empty product"),
                (scratch, fromRow, toRow, fromColumn, toColumn) -> fail("empty product reached kernel"));
        Matrices.forEachBlockInParallel(2, 2, 1, 3, Integer.BYTES, (fromRow, toRow, fromColumn, toColumn) -> fail("empty region reached block action"));
    }

    private static <T> List<T> changingOnSnapshot(final List<T> before, final List<T> after) {
        return new ArrayList<>(before) {
            @Override
            public <A> A[] toArray(final A[] destination) {
                clear();
                addAll(after);
                return super.toArray(destination);
            }
        };
    }
}
