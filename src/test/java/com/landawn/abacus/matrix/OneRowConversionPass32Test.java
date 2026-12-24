package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/** The widening {@code from(...)} factories given a single row, which takes a shorter path than several rows. */
class OneRowConversionPass32Test extends MatrixTestSupport {

    private static final Class<?>[] MATRIX_TYPES = { IntMatrix.class, LongMatrix.class, FloatMatrix.class, DoubleMatrix.class };

    /** Empty, narrow, and wide enough to be split among workers when parallel execution is forced. */
    private static final int[] WIDTHS = { 0, 1, 2, 33, 5000 };

    /** Every public static {@code from(primitive[]...)} of the four classes. */
    private static List<Method> factories() {
        final List<Method> factories = new ArrayList<>();

        for (final Class<?> matrixType : MATRIX_TYPES) {
            for (final Method method : matrixType.getMethods()) {
                if (method.getName().equals("from") && method.getParameterCount() == 1 && method.getParameterTypes()[0].isArray()) {
                    factories.add(method);
                }
            }
        }

        assertEquals(18, factories.size());
        return factories;
    }

    private static Object invoke(final Method factory, final Object rows) throws Throwable {
        try {
            return factory.invoke(null, rows);
        } catch (final InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static double asDouble(final Object value) {
        return value instanceof final Character c ? c : ((Number) value).doubleValue();
    }

    /** A value that every element type can represent, except that {@code char} is unsigned. */
    private static void setCell(final Object row, final int j) {
        final int value = j % 120;

        if (row instanceof final char[] chars) {
            chars[j] = (char) (65_535 - value);
        } else if (row instanceof final byte[] bytes) {
            bytes[j] = (byte) (value - 128);
        } else if (row instanceof final short[] shorts) {
            shorts[j] = (short) (value - 32_768);
        } else if (row instanceof final int[] ints) {
            ints[j] = value - 60;
        } else if (row instanceof final long[] longs) {
            longs[j] = value - 60;
        } else {
            ((float[]) row)[j] = value - 60.5f;
        }
    }

    @Test
    void oneRowKeepsItsShapeAndValuesInEveryMode() throws Throwable {
        for (final Method factory : factories()) {
            final Class<?> rowType = factory.getParameterTypes()[0].getComponentType();

            for (final int width : WIDTHS) {
                final Object rows = Array.newInstance(rowType, 1);
                final Object row = Array.newInstance(rowType.getComponentType(), width);
                Array.set(rows, 0, row);

                for (int j = 0; j < width; j++) {
                    setCell(row, j);
                }

                for (final ParallelMode mode : ParallelMode.values()) {
                    Matrices.setParallelMode(mode);
                    final AbstractMatrix<?, ?, ?, ?, ?> matrix = (AbstractMatrix<?, ?, ?, ?, ?>) invoke(factory, rows);
                    final String label = factory + " width " + width + " " + mode;
                    final Method get = matrix.getClass().getMethod("get", int.class, int.class);

                    assertEquals(1, matrix.rowCount(), label);
                    assertEquals(width, matrix.columnCount(), label);

                    for (int j = 0; j < width; j++) {
                        assertEquals(asDouble(Array.get(row, j)), asDouble(get.invoke(matrix, 0, j)), label + " column " + j);
                    }
                }
            }
        }
    }

    @Test
    void aNullRowIsRejectedLikeOneAmongSeveral() {
        for (final Method factory : factories()) {
            for (final int rowCount : new int[] { 1, 2 }) {
                final Object rows = Array.newInstance(factory.getParameterTypes()[0].getComponentType(), rowCount);
                final IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> invoke(factory, rows), factory.toString());
                assertEquals("Row 0 cannot be null", e.getMessage(), factory.toString());
            }
        }
    }
}
