package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Array;
import java.util.Arrays;
import java.util.function.Function;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

class MatrixConversionContractTest extends MatrixTestSupport {

    @ParameterizedTest
    @EnumSource(ParallelMode.class)
    void boxingAndUnboxingPreserveSingleColumnsAndEmptyShapes(final ParallelMode mode) {
        Matrices.setParallelMode(mode);
        checkBoxing(Boolean.class, true, false, false, BooleanMatrix::unbox, BooleanMatrix::boxed);
        checkBoxing(Byte.class, Byte.MIN_VALUE, Byte.MAX_VALUE, (byte) 0, ByteMatrix::unbox, ByteMatrix::boxed);
        checkBoxing(Character.class, 'A', Character.MAX_VALUE, '\0', CharMatrix::unbox, CharMatrix::boxed);
        checkBoxing(Short.class, Short.MIN_VALUE, Short.MAX_VALUE, (short) 0, ShortMatrix::unbox, ShortMatrix::boxed);
        checkBoxing(Integer.class, Integer.MIN_VALUE, Integer.MAX_VALUE, 0, IntMatrix::unbox, IntMatrix::boxed);
        checkBoxing(Long.class, Long.MIN_VALUE, Long.MAX_VALUE, 0L, LongMatrix::unbox, LongMatrix::boxed);
        checkBoxing(Float.class, -0.0f, Float.NaN, 0.0f, FloatMatrix::unbox, FloatMatrix::boxed);
        checkBoxing(Double.class, -0.0d, Double.NaN, 0.0d, DoubleMatrix::unbox, DoubleMatrix::boxed);
    }

    private static <T, M> void checkBoxing(final Class<T> type, final T first, final T last, final T zero, final Function<Matrix<T>, M> unbox,
            final Function<M, Matrix<T>> box) {
        final Matrix<T> input = Matrix.empty(type).resize(3, 1);
        input.set(0, 0, first);
        input.set(2, 0, last);
        final M values = unbox.apply(input);
        input.set(0, 0, null);
        final Matrix<T> result = box.apply(values);
        assertSame(type, result.elementType());
        assertEquals(first, result.get(0, 0));
        assertEquals(zero, result.get(1, 0));
        assertEquals(last, result.get(2, 0));
        assertNotSame(result.rowView(0), result.rowView(1));

        final Matrix<T> empty = Matrix.empty(type);
        final Matrix<T> wide = box.apply(unbox.apply(empty.resize(0, Integer.MAX_VALUE)));
        assertSame(type, wide.elementType());
        assertShape(wide, 0, Integer.MAX_VALUE);
        final Matrix<T> tall = box.apply(unbox.apply(empty.resize(3, 0)));
        assertSame(type, tall.elementType());
        assertShape(tall, 3, 0);
        assertNotSame(tall.rowView(0), tall.rowView(1));
    }

    private record Widening<R>(R row, double first, double second, Function<R[], ? extends AbstractMatrix<?, ?, ?, ?, ?>> convert) {
        @SuppressWarnings("unchecked")
        R[] rows(final int length) {
            return (R[]) Array.newInstance(row.getClass(), length);
        }

        @SuppressWarnings("unchecked")
        R row(final int length) {
            return (R) Array.newInstance(row.getClass().getComponentType(), length);
        }
    }

    private static Stream<Arguments> wideningFactories() {
        final byte[] bytes = { -7, 4 };
        final short[] shorts = { -700, 42 };
        final char[] chars = { 65000, 42 };
        final int[] ints = { -100_000, 42 };
        final long[] longs = { -100_000_000_000L, 42 };
        // No float equals -100_000_000_000, so the expected cell is the nearest one, -99_999_997_952. This is a float literal
        // because widening(...) takes doubles: an IDE cleanup removes a (float) cast there as unnecessary, and the rounding with it.
        final float roundedLong = -100_000_000_000f;
        final float[] floats = { -1.25f, 4.5f };

        return Stream.of(widening("byte to long", bytes, -7, 4, LongMatrix::from), widening("short to long", shorts, -700, 42, LongMatrix::from),
                widening("char to long", chars, 65000, 42, LongMatrix::from), widening("int to long", ints, -100_000, 42, LongMatrix::from),
                widening("byte to float", bytes, -7, 4, FloatMatrix::from), widening("short to float", shorts, -700, 42, FloatMatrix::from),
                widening("char to float", chars, 65000, 42, FloatMatrix::from), widening("int to float", ints, -100_000, 42, FloatMatrix::from),
                widening("long to float", longs, roundedLong, 42, FloatMatrix::from), widening("int to double", ints, -100_000, 42, DoubleMatrix::from),
                widening("long to double", longs, -100_000_000_000L, 42, DoubleMatrix::from),
                widening("float to double", floats, -1.25, 4.5, DoubleMatrix::from));
    }

    private static <R> Arguments widening(final String name, final R row, final double first, final double second,
            final Function<R[], ? extends AbstractMatrix<?, ?, ?, ?, ?>> convert) {
        return Arguments.of(name, new Widening<>(row, first, second, convert));
    }

    @ParameterizedTest(name = "{0}: rectangular rows are widened and copied under either execution policy")
    @MethodSource("wideningFactories")
    <R> void wideningCopiesRows(final String name, final Widening<R> factory) {
        for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
            Matrices.runWithParallelMode(mode, () -> {
                final R[] input = factory.rows(2);
                input[0] = factory.row();
                final var single = factory.convert().apply(Arrays.copyOf(input, 1));
                assertShape(single, 1, 2);
                assertNumericRow(single, 0, factory.first(), factory.second());

                final R reversed = factory.row(2);
                Array.set(reversed, 0, Array.get(factory.row(), 1));
                Array.set(reversed, 1, Array.get(factory.row(), 0));
                input[1] = reversed;

                final var multiple = factory.convert().apply(input);
                assertShape(multiple, 2, 2);
                assertNumericRow(multiple, 0, factory.first(), factory.second());
                assertNumericRow(multiple, 1, factory.second(), factory.first());
                Array.set(reversed, 0, Array.get(factory.row(), 0));
                assertNumericRow(multiple, 1, factory.second(), factory.first());
            });
        }
    }

    @ParameterizedTest(name = "{0}: zero-width, null, and ragged rows")
    @MethodSource("wideningFactories")
    <R> void wideningPreservesShapeAndRejectsInvalidRows(final String name, final Widening<R> factory) {
        final R[] single = factory.rows(1);
        final R[] multiple = factory.rows(2);
        assertThrows(IllegalArgumentException.class, () -> factory.convert().apply(null));
        assertShape(factory.convert().apply(factory.rows(0)), 0, 0);
        assertThrows(IllegalArgumentException.class, () -> factory.convert().apply(single));
        assertThrows(IllegalArgumentException.class, () -> factory.convert().apply(multiple));

        multiple[0] = factory.row();
        assertThrows(IllegalArgumentException.class, () -> factory.convert().apply(multiple));

        final R emptyRow = factory.row(0);
        multiple[1] = emptyRow;
        assertThrows(IllegalArgumentException.class, () -> factory.convert().apply(multiple));

        single[0] = emptyRow;
        multiple[0] = emptyRow;
        assertShape(factory.convert().apply(single), 1, 0);
        assertShape(factory.convert().apply(multiple), 2, 0);
    }

    @ParameterizedTest
    @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
    void smallIntegralConversionsPreserveSignAndUnsignedChars(final ParallelMode mode) {
        Matrices.runWithParallelMode(mode, () -> {
            final var bytes = ByteMatrix.wrap(new byte[][] { { -128, 127 }, { 1, 0 } });
            assertEquals(Matrix.wrap(new Byte[][] { { -128, 127 }, { 1, 0 } }), bytes.boxed());
            assertIntegralConversions(bytes.toIntMatrix(), bytes.toLongMatrix(), bytes.toFloatMatrix(), bytes.toDoubleMatrix(), -128, 127);

            final var shorts = ShortMatrix.wrap(new short[][] { { -32768, 32767 }, { 1, 0 } });
            assertEquals(Matrix.wrap(new Short[][] { { -32768, 32767 }, { 1, 0 } }), shorts.boxed());
            assertIntegralConversions(shorts.toIntMatrix(), shorts.toLongMatrix(), shorts.toFloatMatrix(), shorts.toDoubleMatrix(), -32768, 32767);

            final var chars = CharMatrix.wrap(new char[][] { { 65535, 32768 }, { 1, 0 } });
            assertEquals(Matrix.wrap(new Character[][] { { 65535, 32768 }, { 1, 0 } }), chars.boxed());
            assertIntegralConversions(chars.toIntMatrix(), chars.toLongMatrix(), chars.toFloatMatrix(), chars.toDoubleMatrix(), 65535, 32768);
        });
    }

    @ParameterizedTest
    @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
    void wideNumericConversionsPreserveJavaCastingSemantics(final ParallelMode mode) {
        Matrices.runWithParallelMode(mode, () -> {
            final var longs = LongMatrix.wrap(new long[][] { { Long.MAX_VALUE, Long.MIN_VALUE }, { 1, 0 } });
            assertEquals(Matrix.wrap(new Long[][] { { Long.MAX_VALUE, Long.MIN_VALUE }, { 1L, 0L } }), longs.boxed());
            assertEquals(FloatMatrix.wrap(new float[][] { { Long.MAX_VALUE, Long.MIN_VALUE }, { 1, 0 } }), longs.toFloatMatrix());
            assertEquals(DoubleMatrix.wrap(new double[][] { { Long.MAX_VALUE, Long.MIN_VALUE }, { 1, 0 } }), longs.toDoubleMatrix());

            final var floats = FloatMatrix.wrap(new float[][] { { Float.NaN, -0.0f }, { Float.POSITIVE_INFINITY, -2.75f } });
            assertEquals(Matrix.wrap(new Float[][] { { Float.NaN, -0.0f }, { Float.POSITIVE_INFINITY, -2.75f } }), floats.boxed());
            assertEquals(IntMatrix.wrap(new int[][] { { 0, 0 }, { Integer.MAX_VALUE, -2 } }), floats.toIntMatrix());
            assertEquals(LongMatrix.wrap(new long[][] { { 0, 0 }, { Long.MAX_VALUE, -2 } }), floats.toLongMatrix());
            assertEquals(DoubleMatrix.wrap(new double[][] { { Double.NaN, -0.0 }, { Double.POSITIVE_INFINITY, -2.75 } }), floats.toDoubleMatrix());

            final var doubles = DoubleMatrix.wrap(new double[][] { { Double.NaN, -0.0 }, { Double.NEGATIVE_INFINITY, 2.75 } });
            assertEquals(Matrix.wrap(new Double[][] { { Double.NaN, -0.0 }, { Double.NEGATIVE_INFINITY, 2.75 } }), doubles.boxed());
            assertEquals(IntMatrix.wrap(new int[][] { { 0, 0 }, { Integer.MIN_VALUE, 2 } }), doubles.toIntMatrix());
            assertEquals(LongMatrix.wrap(new long[][] { { 0, 0 }, { Long.MIN_VALUE, 2 } }), doubles.toLongMatrix());
            assertEquals(FloatMatrix.wrap(new float[][] { { Float.NaN, -0.0f }, { Float.NEGATIVE_INFINITY, 2.75f } }), doubles.toFloatMatrix());
        });
    }

    private static void assertShape(final AbstractMatrix<?, ?, ?, ?, ?> matrix, final int rows, final int columns) {
        assertEquals(rows, matrix.rowCount(), "rows");
        assertEquals(columns, matrix.columnCount(), "columns");
    }

    private static void assertNumericRow(final AbstractMatrix<?, ?, ?, ?, ?> matrix, final int row, final double first, final double second) {
        final Object values = matrix.rowView(row);
        assertEquals(first, ((Number) Array.get(values, 0)).doubleValue(), "first cell of row " + row);
        assertEquals(second, ((Number) Array.get(values, 1)).doubleValue(), "second cell of row " + row);
    }

    private static void assertIntegralConversions(final IntMatrix ints, final LongMatrix longs, final FloatMatrix floats, final DoubleMatrix doubles,
            final int first, final int second) {
        assertEquals(IntMatrix.wrap(new int[][] { { first, second }, { 1, 0 } }), ints);
        assertEquals(LongMatrix.wrap(new long[][] { { first, second }, { 1, 0 } }), longs);
        assertEquals(FloatMatrix.wrap(new float[][] { { first, second }, { 1, 0 } }), floats);
        assertEquals(DoubleMatrix.wrap(new double[][] { { first, second }, { 1, 0 } }), doubles);
    }
}
