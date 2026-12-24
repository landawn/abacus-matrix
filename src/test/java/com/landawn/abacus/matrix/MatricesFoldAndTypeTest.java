package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class MatricesFoldAndTypeTest extends MatrixTestSupport {
    @Test
    void threeInputsFoldLeftToRightForEveryResultType() {
        final ByteMatrix bytes = ByteMatrix.wrap(new byte[][] { { 1, 2, 3, 4 } });
        final LongMatrix longs = LongMatrix.wrap(new long[][] { { 1, 2, 3, 4 } });
        final DoubleMatrix doubles = DoubleMatrix.wrap(new double[][] { { 1, 2, 3, 4 } });
        assertEquals(-4, Matrices.zip(List.of(bytes, bytes, bytes), (x, y) -> (byte) (x - y)).get(0, 3));
        assertEquals(-4L, Matrices.zip(List.of(longs, longs, longs), (x, y) -> x - y).get(0, 3));
        assertEquals(-4d, Matrices.zip(List.of(doubles, doubles, doubles), (x, y) -> x - y).get(0, 3));

        final IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2, 3, 4 } });
        final IntMatrix b = IntMatrix.wrap(new int[][] { { 10, 20, 30, 40 } });
        final List<Integer> rightOperands = new ArrayList<>();
        final IntMatrix result = Matrices.zip(List.of(a, b, a), (x, y) -> {
            rightOperands.add(y);
            return x - y;
        });
        assertEquals(List.of(10, 1, 20, 2, 30, 3, 40, 4), rightOperands);
        assertEquals(IntMatrix.wrap(new int[][] { { -10, -20, -30, -40 } }), result);

        final Matrix<Integer> integers = Matrix.wrap(Integer.class, new Integer[][] { { 10, 20, 30, 40 } });
        final Matrix<Double> fractions = Matrix.wrap(Double.class, new Double[][] { { 0.5, 2.5, 3.5, 4.5 } });
        final Matrix<Number> numbers = Matrices.zip(List.of(integers, fractions, integers), (x, y) -> x.doubleValue() - y.doubleValue(), Number.class);
        assertSame(Number.class, numbers.elementType());
        assertEquals(-2.5d, numbers.get(0, 1).doubleValue());
        numbers.set(0, 1, 3L);
        assertEquals(20, integers.get(0, 1));
    }

    @Test
    void failureDuringSecondApplicationStopsTheSequentialFold() {
        final IntMatrix input = IntMatrix.wrap(new int[][] { { 1, 2, 3, 4 } });
        final IOException failure = new IOException();
        final List<Integer> seen = new ArrayList<>();
        assertSame(failure, assertThrows(IOException.class, () -> Matrices.zip(List.of(input, input, input), (x, y) -> {
            seen.add(x);
            if (seen.size() == 2) {
                throw failure;
            }
            return x + y;
        })));
        assertEquals(List.of(1, 2), seen);
    }

    private interface Marker {
    }

    private static class Parent {
    }

    private static class First extends Parent implements Marker {
    }

    private static class Second extends Parent implements Marker {
    }

    private static class Third extends Parent implements Marker {
    }

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void directParentWinsOverInterfaceAtEqualDistanceEvenForRepeatedArrayTypes() {
        final Matrix<?> a = Matrix.empty(First[][].class);
        final Matrix<?> b = Matrix.empty(Second[][].class);
        final Matrix<?> c = Matrix.empty(Third[][].class);
        assertSame(Parent[][].class, Matrices.resolveCommonElementType(new Matrix[] { a, b, a, b }));
        assertSame(Parent[][].class, Matrices.resolveCommonElementType(new Matrix[] { c, a, b, c }));
        assertSame(Marker[][].class, Matrices.resolveCommonElementType(new Matrix[] { a, b, Matrix.empty(Marker[][].class), c }));
        assertThrows(IllegalArgumentException.class, () -> Matrices.resolveCommonElementType(new Matrix[] { a, b, a, null }));
    }

    private interface Base {
        int value();
    }

    private interface Sub extends Base {
    }

    private abstract static class Left implements Marker, Base, Sub {
    }

    private abstract static class Right implements Sub, Base, Marker {
    }

    @Test
    void interfaceRankingFiltersByMethodCountThenSpecificityInEitherOrder() {
        assertSame(Sub.class, Matrices.resolveCommonAssignableType(Left.class, Right.class));
        assertSame(Sub.class, Matrices.resolveCommonAssignableType(Right.class, Left.class));
    }
}
