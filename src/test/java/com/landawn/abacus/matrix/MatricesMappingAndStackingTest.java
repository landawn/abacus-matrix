package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.UndeclaredThrowableException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutionException;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.util.stream.IntIteratorEx;

class MatricesMappingAndStackingTest extends MatrixTestSupport {

    @Test
    void indexMappersPreserveRuntimeWrappersAndConsumeOnlyThroughTheFailedPosition() {
        final UndeclaredThrowableException failure = new UndeclaredThrowableException(new IllegalStateException("cause"));

        for (final boolean parallel : new boolean[] { false, true }) {
            try (var stream = Matrices.mapIndices(1, 4, (i, j) -> {
                if (j != 3) {
                    throw failure;
                }
                return j;
            }, parallel)) {
                final var it = matrixIterator(stream);
                assertSame(failure, assertThrows(RuntimeException.class, it::next));
                assertSame(failure, assertThrows(RuntimeException.class, it::toList));
                assertSame(failure, assertThrows(RuntimeException.class, () -> it.toArray(new Integer[0])));
                assertEquals(3, it.next());
            }

            try (var stream = Matrices.mapIndicesToInt(1, 5, (i, j) -> {
                if (j == 0 || j == 1 || j == 3) {
                    throw failure;
                }
                return j;
            }, parallel)) {
                final var it = (IntIteratorEx) matrixIterator(stream);
                assertSame(failure, assertThrows(RuntimeException.class, it::nextInt));
                assertSame(failure, assertThrows(RuntimeException.class, it::toArray));
                assertSame(failure, assertThrows(RuntimeException.class, it::toArray));
                assertArrayEquals(new int[] { 4 }, it.toArray());
            }
        }
    }

    @Test
    void indexMappersKeepCheckedWrappersAsTheDirectCause() {
        final IllegalStateException cause = new IllegalStateException("cause");
        for (final Exception failure : List.of(new InvocationTargetException(cause), new ExecutionException(cause))) {
            try (var stream = Matrices.mapIndices(1, 1, (i, j) -> {
                throw failure;
            }, false)) {
                assertSame(failure, assertThrows(RuntimeException.class, stream::toList).getCause());
            }
            try (var stream = Matrices.mapIndicesToInt(1, 1, (i, j) -> {
                throw failure;
            }, false)) {
                assertSame(failure, assertThrows(RuntimeException.class, stream::toArray).getCause());
            }
        }
    }

    @Test
    void onlyDirectMapperInterruptionSetsTheConsumingThreadsInterruptFlag() {
        final InterruptedException interrupted = new InterruptedException("mapper");
        final boolean alreadyInterrupted = Thread.interrupted();
        try {
            for (final Exception failure : List.of(interrupted, new InvocationTargetException(interrupted), new ExecutionException(interrupted))) {
                try (var stream = Matrices.mapIndices(1, 1, (i, j) -> {
                    throw failure;
                }, false)) {
                    assertSame(failure, assertThrows(RuntimeException.class, stream::toList).getCause());
                    assertEquals(failure == interrupted, Thread.interrupted());
                }
                try (var stream = Matrices.mapIndicesToInt(1, 1, (i, j) -> {
                    throw failure;
                }, false)) {
                    assertSame(failure, assertThrows(RuntimeException.class, stream::toArray).getCause());
                    assertEquals(failure == interrupted, Thread.interrupted());
                }
            }
        } finally {
            Thread.interrupted();
            if (alreadyInterrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Test
    @SuppressWarnings("deprecation")
    void horizontalStackSkipsZeroWidthInputsOnlyAfterTypeResolutionAndLeavesTheCollectionIntact() {
        final Matrix<Number> empty = Matrix.wrap(Number.class, new Number[10][0]);
        // Only the empty input contributes the wider type to the inferred stack.
        final Matrix<Number> a = new Matrix<>(new Integer[10][1]);
        final Matrix<Number> b = new Matrix<>(new Integer[10][2]);
        a.set(9, 0, 11);
        b.set(9, 0, 22);
        b.set(9, 1, 33);
        final List<Matrix<Number>> inputs = Arrays.asList(empty, a, empty, b, empty, a, empty);

        for (final Matrix<Number> result : List.of(Matrices.stackHorizontally(inputs), Matrices.stackHorizontally(inputs, Number.class))) {
            assertSame(Number.class, result.elementType());
            assertArrayEquals(new Number[] { 11, 22, 33, 11 }, result.rowView(9));
            result.set(9, 0, 1.25);
            assertEquals(11, a.get(9, 0));
            assertEquals(11, result.get(9, 3));
            assertNotSame(result.rowView(8), result.rowView(9));
        }

        assertSame(empty, inputs.get(0));
        assertSame(a, inputs.get(1));
        assertSame(b, inputs.get(3));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> Matrices.stackHorizontally(List.of(a, Matrix.wrap(Number.class, new Number[9][0])), Number.class)).getMessage()
                        .contains("Row count mismatch"));
    }

    @Test
    void twoInputFoldUsesTheRequestedTypeForResultsAndPreservesEmptyShapes() {
        final Matrix<Integer> left = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 } });
        final Matrix<Double> right = Matrix.wrap(Double.class, new Double[][] { { 0.5, 1.5 } });
        for (final ParallelMode mode : ParallelMode.values()) {
            final Matrix<Number> result = Matrices.callWithParallelMode(mode,
                    () -> Matrices.zip(List.of(left, right), (a, b) -> a.doubleValue() - b.doubleValue(), Number.class));
            assertSame(Number[].class, result.rowView(0).getClass());
            assertArrayEquals(new Number[] { 0.5, 0.5 }, result.rowView(0));
        }

        final Matrix<Number> empty = Matrices.zip(List.of(Matrix.empty(Integer.class, 5), Matrix.empty(Double.class, 5)), (a, b) -> a, Number.class);
        assertEquals(5, empty.columnCount());
        assertSame(Number.class, empty.elementType());
    }

    @Test
    void primitiveStacksSkipRepeatedEmptyColumnsAndOwnDistinctZeroWidthRows() {
        final IntMatrix empty = IntMatrix.wrap(new int[10][0]);
        final IntMatrix nonEmpty = IntMatrix.wrap(new int[10][1]);
        nonEmpty.set(9, 0, 42);
        final IntMatrix result = Matrices.stackHorizontally(List.of(empty, nonEmpty, empty, nonEmpty, empty));
        assertArrayEquals(new int[] { 42, 42 }, result.rowView(9));
        result.set(9, 0, 0);
        assertEquals(42, nonEmpty.get(9, 0));
        assertEquals(42, result.get(9, 1));

        final IntMatrix vertical = Matrices.stackVertically(List.of(empty, empty));
        assertEquals(20, vertical.rowCount());
        assertEquals(0, vertical.columnCount());
        assertNotSame(empty.rowView(0), vertical.rowView(0));
        assertNotSame(vertical.rowView(0), vertical.rowView(10));
    }

    @Test
    void anInferredStackTypeCanRejectAValueThatTheStaticTypeAllows() {
        final Number[][] integers = new Integer[][] { { 1 } };
        final List<Matrix<Number>> inputs = List.of(Matrix.wrap(integers), Matrix.wrap(integers));

        for (final Matrix<Number> inferred : List.of(Matrices.stackVertically(inputs), Matrices.stackHorizontally(inputs))) {
            assertEquals(Integer.class, inferred.elementType());
            assertThrows(ArrayStoreException.class, () -> inferred.set(0, 0, 2.5d));
        }

        for (final Matrix<Number> typed : List.of(Matrices.stackVertically(inputs, Number.class), Matrices.stackHorizontally(inputs, Number.class))) {
            assertEquals(Number.class, typed.elementType());
            typed.set(0, 0, 2.5d);
            assertEquals(2.5d, typed.get(0, 0));
        }
    }
}
