package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Random;
import java.util.function.Function;
import java.util.stream.Stream;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

class MatrixConversionContractTest extends MatrixTestSupport {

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

    private static void assertShape(final AbstractMatrix<?, ?, ?, ?, ?> matrix, final int rows, final int columns) {
        assertEquals(rows, matrix.rowCount(), "rows");
        assertEquals(columns, matrix.columnCount(), "columns");
    }

    @Nested
    class BoxingAndUnboxing {

        @ParameterizedTest
        @EnumSource(ParallelMode.class)
        void boxingAndUnboxingPreserveSingleColumnsAndEmptyShapes(final ParallelMode mode) {
            Matrices.setParallelMode(mode);
            checkSingleColumnAndEmptyBoxing(Boolean.class, true, false, false, BooleanMatrix::unbox, BooleanMatrix::boxed);
            checkSingleColumnAndEmptyBoxing(Byte.class, Byte.MIN_VALUE, Byte.MAX_VALUE, (byte) 0, ByteMatrix::unbox, ByteMatrix::boxed);
            checkSingleColumnAndEmptyBoxing(Character.class, 'A', Character.MAX_VALUE, '\0', CharMatrix::unbox, CharMatrix::boxed);
            checkSingleColumnAndEmptyBoxing(Short.class, Short.MIN_VALUE, Short.MAX_VALUE, (short) 0, ShortMatrix::unbox, ShortMatrix::boxed);
            checkSingleColumnAndEmptyBoxing(Integer.class, Integer.MIN_VALUE, Integer.MAX_VALUE, 0, IntMatrix::unbox, IntMatrix::boxed);
            checkSingleColumnAndEmptyBoxing(Long.class, Long.MIN_VALUE, Long.MAX_VALUE, 0L, LongMatrix::unbox, LongMatrix::boxed);
            checkSingleColumnAndEmptyBoxing(Float.class, -0.0f, Float.NaN, 0.0f, FloatMatrix::unbox, FloatMatrix::boxed);
            checkSingleColumnAndEmptyBoxing(Double.class, -0.0d, Double.NaN, 0.0d, DoubleMatrix::unbox, DoubleMatrix::boxed);
        }

        private static <T, M> void checkSingleColumnAndEmptyBoxing(final Class<T> type, final T first, final T last, final T zero,
                final Function<Matrix<T>, M> unbox, final Function<M, Matrix<T>> box) {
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

        @ParameterizedTest
        @EnumSource(ParallelMode.class)
        void boxingPreservesShapeTypeAndRowOwnership(final ParallelMode mode) {
            Matrices.setParallelMode(mode);
            checkShapeTypeAndRowOwnership(BooleanMatrix.empty(), true, BooleanMatrix::boxed, BooleanMatrix::unbox);
            checkShapeTypeAndRowOwnership(CharMatrix.empty(), Character.MAX_VALUE, CharMatrix::boxed, CharMatrix::unbox);
            checkShapeTypeAndRowOwnership(ByteMatrix.empty(), Byte.MIN_VALUE, ByteMatrix::boxed, ByteMatrix::unbox);
            checkShapeTypeAndRowOwnership(ShortMatrix.empty(), Short.MIN_VALUE, ShortMatrix::boxed, ShortMatrix::unbox);
            checkShapeTypeAndRowOwnership(IntMatrix.empty(), Integer.MAX_VALUE, IntMatrix::boxed, IntMatrix::unbox);
            checkShapeTypeAndRowOwnership(LongMatrix.empty(), Long.MIN_VALUE, LongMatrix::boxed, LongMatrix::unbox);
            checkShapeTypeAndRowOwnership(FloatMatrix.empty(), -0.0f, FloatMatrix::boxed, FloatMatrix::unbox);
            checkShapeTypeAndRowOwnership(DoubleMatrix.empty(), Double.NaN, DoubleMatrix::boxed, DoubleMatrix::unbox);
        }

        private static <T, M extends AbstractMatrix<?, ?, ?, ?, M>> void checkShapeTypeAndRowOwnership(final M empty, final T sample,
                final Function<M, Matrix<T>> box, final Function<Matrix<T>, M> unbox) {
            final Class<?> type = sample.getClass();
            for (final int[] shape : new int[][] { { 0, 0 }, { 0, Integer.MAX_VALUE }, { 9, 0 }, { 4097, 1 }, { 1, 65537 }, { 3, 5 } }) {
                final int rows = shape[0];
                final int columns = shape[1];
                final M source = empty.resize(rows, columns);
                if (!source.isEmpty()) {
                    Array.set(source.rowView(rows - 1), columns - 1, sample);
                }

                final Matrix<T> boxed = box.apply(source);
                assertSame(type, boxed.elementType());
                assertEquals(rows, boxed.rowCount());
                assertEquals(columns, boxed.columnCount());

                final M roundTrip = unbox.apply(boxed);
                assertEquals(source, roundTrip);
                final var seen = Collections.newSetFromMap(new IdentityHashMap<>());
                for (int i = 0; i < rows; i++) {
                    assertSame(type.arrayType(), boxed.rowView(i).getClass());
                    assertTrue(seen.add(boxed.rowView(i)));
                    assertTrue(seen.add(roundTrip.rowView(i)));
                    assertNotSame(source.rowView(i), roundTrip.rowView(i));
                }

                if (rows == 0 && columns == 0) {
                    assertSame(empty, roundTrip);
                    assertNotSame(boxed, box.apply(source));
                } else if (!boxed.isEmpty()) {
                    assertEquals(sample, boxed.get(rows - 1, columns - 1));
                    boxed.set(rows - 1, columns - 1, null);
                    assertEquals(empty.resize(rows, columns), unbox.apply(boxed));
                    assertEquals(sample, Array.get(source.rowView(rows - 1), columns - 1));
                    assertEquals(source, roundTrip);
                }
            }

            // A wider backing type can contain a valid mixture of nulls and boxed values.
            @SuppressWarnings("unchecked")
            final Matrix<T> erased = (Matrix<T>) Matrix.wrap(Object.class, new Object[] { null, sample });
            final M converted = unbox.apply(erased);
            assertEquals(Array.get(empty.resize(1, 1).rowView(0), 0), Array.get(converted.rowView(0), 0));
            assertEquals(sample, Array.get(converted.rowView(0), 1));

            // Check the individual values. A raw cast can hide an incompatible cell in Object[][] storage.
            @SuppressWarnings("unchecked")
            final Matrix<T> invalid = (Matrix<T>) Matrix.wrap(Object.class, new Object[] { null, "wrong type" });
            assertThrows(ClassCastException.class, () -> unbox.apply(invalid));

            if (Matrices.getParallelMode() == ParallelMode.FORCE_OFF && ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean
                    && bean.isThreadAllocatedMemorySupported() && bean.isThreadAllocatedMemoryEnabled()) {
                @SuppressWarnings("unchecked")
                final Matrix<T> large = (Matrix<T>) Matrix.empty(Object.class).resize(512, 1024);
                Array.set(large.rowView(0), 0, "wrong type");
                final long start = bean.getCurrentThreadAllocatedBytes();
                assertThrows(ClassCastException.class, () -> unbox.apply(large));
                final long allocated = bean.getCurrentThreadAllocatedBytes() - start;
                // Even a byte per cell would need 512 KiB if all rows were allocated up front.
                assertTrue(allocated < 256 * 1024, type + " allocated " + allocated + " bytes before failing");
            }
        }

        @Test
        @SuppressWarnings("unchecked")
        void parallelUnboxingChecksErasedValuesAcrossBatchBoundaries() {
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            final int columns = Matrices.MAX_CALLBACK_BATCH_CELLS + 1;
            final int rows = Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT + 1;
            final Matrix<Object> erased = Matrix.empty(Object.class).resize(rows, columns);
            final Matrix<Integer> input = (Matrix<Integer>) (Matrix<?>) erased;
            erased.set(0, 0, "wrong type");
            assertThrows(ClassCastException.class, () -> IntMatrix.unbox(input));
            erased.set(0, 0, 3);
            erased.set(rows - 1, columns - 1, 7);
            final IntMatrix result = IntMatrix.unbox(input);
            assertEquals(3, result.get(0, 0));
            assertEquals(7, result.get(rows - 1, columns - 1));
            assertEquals(0, result.get(0, columns - 1));
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        void directUnboxHandlesErasedObjectArraysNullsAndParallelConversionsAcrossAllEightTypes() {
            final Matrix<Boolean> erasedBool = (Matrix) Matrix.wrap(Object.class, new Object[][] { { Boolean.TRUE, null }, { Boolean.FALSE, Boolean.TRUE } });
            final Matrix<Byte> erasedByte = (Matrix) Matrix.wrap(Object.class, new Object[][] { { (byte) 1, null }, { (byte) -2, (byte) 3 } });
            final Matrix<Character> erasedChar = (Matrix) Matrix.wrap(Object.class, new Object[][] { { 'a', null }, { 'z', '\n' } });
            final Matrix<Short> erasedShort = (Matrix) Matrix.wrap(Object.class, new Object[][] { { (short) 1, null }, { (short) -2, (short) 3 } });
            final Matrix<Integer> erasedInt = (Matrix) Matrix.wrap(Object.class, new Object[][] { { 1, null }, { -2, 3 } });
            final Matrix<Long> erasedLong = (Matrix) Matrix.wrap(Object.class, new Object[][] { { 1L, null }, { -2L, 3L } });
            final Matrix<Float> erasedFloat = (Matrix) Matrix.wrap(Object.class, new Object[][] { { 1.5f, null }, { -0.0f, Float.NaN } });
            final Matrix<Double> erasedDouble = (Matrix) Matrix.wrap(Object.class, new Object[][] { { 1.5d, null }, { -0.0d, Double.NaN } });

            for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
                assertEquals(BooleanMatrix.wrap(new boolean[][] { { true, false }, { false, true } }),
                        Matrices.callWithParallelMode(mode, () -> BooleanMatrix.unbox(erasedBool)));
                assertEquals(ByteMatrix.wrap(new byte[][] { { 1, 0 }, { -2, 3 } }), Matrices.callWithParallelMode(mode, () -> ByteMatrix.unbox(erasedByte)));
                assertEquals(CharMatrix.wrap(new char[][] { { 'a', '\0' }, { 'z', '\n' } }),
                        Matrices.callWithParallelMode(mode, () -> CharMatrix.unbox(erasedChar)));
                assertEquals(ShortMatrix.wrap(new short[][] { { 1, 0 }, { -2, 3 } }),
                        Matrices.callWithParallelMode(mode, () -> ShortMatrix.unbox(erasedShort)));
                assertEquals(IntMatrix.wrap(new int[][] { { 1, 0 }, { -2, 3 } }), Matrices.callWithParallelMode(mode, () -> IntMatrix.unbox(erasedInt)));
                assertEquals(LongMatrix.wrap(new long[][] { { 1L, 0L }, { -2L, 3L } }),
                        Matrices.callWithParallelMode(mode, () -> LongMatrix.unbox(erasedLong)));
                assertEquals(FloatMatrix.wrap(new float[][] { { 1.5f, 0f }, { -0.0f, Float.NaN } }),
                        Matrices.callWithParallelMode(mode, () -> FloatMatrix.unbox(erasedFloat)));
                assertEquals(DoubleMatrix.wrap(new double[][] { { 1.5d, 0d }, { -0.0d, Double.NaN } }),
                        Matrices.callWithParallelMode(mode, () -> DoubleMatrix.unbox(erasedDouble)));

                assertSame(BooleanMatrix.empty(), Matrices.callWithParallelMode(mode, () -> BooleanMatrix.unbox(Matrix.empty(Boolean.class))));
                assertSame(ByteMatrix.empty(), Matrices.callWithParallelMode(mode, () -> ByteMatrix.unbox(Matrix.empty(Byte.class))));
                assertSame(CharMatrix.empty(), Matrices.callWithParallelMode(mode, () -> CharMatrix.unbox(Matrix.empty(Character.class))));
                assertSame(ShortMatrix.empty(), Matrices.callWithParallelMode(mode, () -> ShortMatrix.unbox(Matrix.empty(Short.class))));
                assertSame(IntMatrix.empty(), Matrices.callWithParallelMode(mode, () -> IntMatrix.unbox(Matrix.empty(Integer.class))));
                assertSame(LongMatrix.empty(), Matrices.callWithParallelMode(mode, () -> LongMatrix.unbox(Matrix.empty(Long.class))));
                assertSame(FloatMatrix.empty(), Matrices.callWithParallelMode(mode, () -> FloatMatrix.unbox(Matrix.empty(Float.class))));
                assertSame(DoubleMatrix.empty(), Matrices.callWithParallelMode(mode, () -> DoubleMatrix.unbox(Matrix.empty(Double.class))));
            }

            // Parallel boxed() and numeric conversions match sequential exactly.
            final IntMatrix im = IntMatrix.random(20, 40, new Random(11));
            assertEquals(Matrices.callWithParallelMode(ParallelMode.FORCE_OFF, im::boxed), Matrices.callWithParallelMode(ParallelMode.FORCE_ON, im::boxed));
            assertEquals(Matrices.callWithParallelMode(ParallelMode.FORCE_OFF, im::toLongMatrix),
                    Matrices.callWithParallelMode(ParallelMode.FORCE_ON, im::toLongMatrix));
            assertEquals(Matrices.callWithParallelMode(ParallelMode.FORCE_OFF, im::toFloatMatrix),
                    Matrices.callWithParallelMode(ParallelMode.FORCE_ON, im::toFloatMatrix));
            assertEquals(Matrices.callWithParallelMode(ParallelMode.FORCE_OFF, im::toDoubleMatrix),
                    Matrices.callWithParallelMode(ParallelMode.FORCE_ON, im::toDoubleMatrix));
        }
    }

    @Nested
    class WideningFactories {

        private static final Class<?>[] MATRIX_TYPES = { IntMatrix.class, LongMatrix.class, FloatMatrix.class, DoubleMatrix.class };

        /** Empty, narrow, and wide enough to be split among workers when parallel execution is forced. */
        private static final int[] SINGLE_ROW_WIDTHS = { 0, 1, 2, 33, 5000 };

        @ParameterizedTest(name = "{0}: rectangular rows are widened and copied under either execution policy")
        @MethodSource("com.landawn.abacus.matrix.MatrixConversionContractTest#wideningFactories")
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
        @MethodSource("com.landawn.abacus.matrix.MatrixConversionContractTest#wideningFactories")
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
        @EnumSource(ParallelMode.class)
        void factoriesAcceptRepeatedRowsAndWidenLikeDirectMatrixConversions(final ParallelMode mode) {
            Matrices.setParallelMode(mode);
            checkRepeatedRowConversions(true);
            checkRepeatedRowConversions(false);
        }

        @ParameterizedTest
        @EnumSource(ParallelMode.class)
        void singleRowFactoriesPreserveZeroWidthAndRejectMissingRows(final ParallelMode mode) {
            Matrices.setParallelMode(mode);
            for (final DoubleMatrix result : List.of(DoubleMatrix.from(new byte[0]), DoubleMatrix.from(new short[0]), DoubleMatrix.from(new char[0]),
                    DoubleMatrix.from(new int[0]), DoubleMatrix.from(new long[0]), DoubleMatrix.from(new float[0]))) {
                assertEquals(1, result.rowCount());
                assertEquals(0, result.columnCount());
            }

            assertThrows(IllegalArgumentException.class, () -> DoubleMatrix.from((byte[]) null));
            assertThrows(IllegalArgumentException.class, () -> DoubleMatrix.from((short[]) null));
            assertThrows(IllegalArgumentException.class, () -> DoubleMatrix.from((char[]) null));
        }

        @ParameterizedTest
        @EnumSource(ParallelMode.class)
        void singleWideRowUsesEveryColumnAndEmptyMatrixRetainsWidth(final ParallelMode mode) {
            Matrices.setParallelMode(mode);
            final char[] row = new char[16 * Matrices.MIN_COUNT_FOR_PARALLEL + 1];

            for (int j = 0; j < row.length; j++) {
                row[j] = (char) (j * 31);
            }

            final CharMatrix matrix = CharMatrix.wrap(row);
            assertEquals(matrix.toIntMatrix(), IntMatrix.from(row));
            assertEquals(matrix.toLongMatrix(), LongMatrix.from(row));
            assertEquals(matrix.toFloatMatrix(), FloatMatrix.from(row));
            assertEquals(matrix.toDoubleMatrix(), DoubleMatrix.from(row));

            final byte[] bytes = new byte[row.length];
            bytes[0] = Byte.MIN_VALUE;
            bytes[bytes.length - 1] = Byte.MAX_VALUE;
            assertEquals(ByteMatrix.wrap(bytes).toDoubleMatrix(), DoubleMatrix.from(bytes));

            final CharMatrix noRows = CharMatrix.empty().resize(0, Integer.MAX_VALUE);
            final List<AbstractMatrix<?, ?, ?, ?, ?>> conversions = List.of(noRows.toIntMatrix(), noRows.toLongMatrix(), noRows.toFloatMatrix(),
                    noRows.toDoubleMatrix());
            for (final AbstractMatrix<?, ?, ?, ?, ?> result : conversions) {
                assertEquals(0, result.rowCount());
                assertEquals(Integer.MAX_VALUE, result.columnCount());
            }
        }

        @ParameterizedTest
        @EnumSource(ParallelMode.class)
        void singleRowFactoriesPreserveShapeAndValuesInEveryMode(final ParallelMode mode) throws Throwable {
            Matrices.setParallelMode(mode);
            for (final Method factory : allWideningFactories()) {
                final Class<?> rowType = factory.getParameterTypes()[0].getComponentType();

                for (final int width : SINGLE_ROW_WIDTHS) {
                    final Object rows = Array.newInstance(rowType, 1);
                    final Object row = Array.newInstance(rowType.getComponentType(), width);
                    Array.set(rows, 0, row);

                    for (int j = 0; j < width; j++) {
                        setCell(row, j);
                    }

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

        @Test
        void nullFirstRowIsRejectedWithConsistentMessage() {
            for (final Method factory : allWideningFactories()) {
                for (final int rowCount : new int[] { 1, 2 }) {
                    final Object rows = Array.newInstance(factory.getParameterTypes()[0].getComponentType(), rowCount);
                    final IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> invoke(factory, rows), factory.toString());
                    assertEquals("Row 0 cannot be null", e.getMessage(), factory.toString());
                }
            }
        }

        private static void assertNumericRow(final AbstractMatrix<?, ?, ?, ?, ?> matrix, final int row, final double first, final double second) {
            final Object values = matrix.rowView(row);
            assertEquals(first, ((Number) Array.get(values, 0)).doubleValue(), "first cell of row " + row);
            assertEquals(second, ((Number) Array.get(values, 1)).doubleValue(), "second cell of row " + row);
        }

        private static void checkRepeatedRowConversions(final boolean singleColumn) {
            final byte[] bytes = singleColumn ? new byte[] { Byte.MIN_VALUE } : new byte[] { Byte.MIN_VALUE, -1, 0, Byte.MAX_VALUE };
            final ByteMatrix byteMatrix = ByteMatrix.copyOf(bytes, bytes);
            checkAgainstDirectConversion(bytes, IntMatrix.from(bytes, bytes), byteMatrix.toIntMatrix());
            checkAgainstDirectConversion(bytes, LongMatrix.from(bytes, bytes), byteMatrix.toLongMatrix());
            checkAgainstDirectConversion(bytes, FloatMatrix.from(bytes, bytes), byteMatrix.toFloatMatrix());
            checkAgainstDirectConversion(bytes, DoubleMatrix.from(bytes, bytes), byteMatrix.toDoubleMatrix());

            final short[] shorts = singleColumn ? new short[] { Short.MIN_VALUE } : new short[] { Short.MIN_VALUE, -1, 0, Short.MAX_VALUE };
            final ShortMatrix shortMatrix = ShortMatrix.copyOf(shorts, shorts);
            checkAgainstDirectConversion(shorts, IntMatrix.from(shorts, shorts), shortMatrix.toIntMatrix());
            checkAgainstDirectConversion(shorts, LongMatrix.from(shorts, shorts), shortMatrix.toLongMatrix());
            checkAgainstDirectConversion(shorts, FloatMatrix.from(shorts, shorts), shortMatrix.toFloatMatrix());
            checkAgainstDirectConversion(shorts, DoubleMatrix.from(shorts, shorts), shortMatrix.toDoubleMatrix());

            final char[] chars = singleColumn ? new char[] { Character.MAX_VALUE } : new char[] { 0, 0x7fff, 0x8000, Character.MAX_VALUE };
            final CharMatrix charMatrix = CharMatrix.copyOf(chars, chars);
            checkAgainstDirectConversion(chars, IntMatrix.from(chars, chars), charMatrix.toIntMatrix());
            checkAgainstDirectConversion(chars, LongMatrix.from(chars, chars), charMatrix.toLongMatrix());
            checkAgainstDirectConversion(chars, FloatMatrix.from(chars, chars), charMatrix.toFloatMatrix());
            checkAgainstDirectConversion(chars, DoubleMatrix.from(chars, chars), charMatrix.toDoubleMatrix());

            final int[] ints = singleColumn ? new int[] { Integer.MAX_VALUE }
                    : new int[] { Integer.MIN_VALUE, (1 << 24) - 1, (1 << 24) + 1, Integer.MAX_VALUE };
            final IntMatrix intMatrix = IntMatrix.copyOf(ints, ints);
            checkAgainstDirectConversion(ints, LongMatrix.from(ints, ints), intMatrix.toLongMatrix());
            checkAgainstDirectConversion(ints, FloatMatrix.from(ints, ints), intMatrix.toFloatMatrix());
            checkAgainstDirectConversion(ints, DoubleMatrix.from(ints, ints), intMatrix.toDoubleMatrix());

            // Converting this value to double first would round it down to the float midpoint.
            final long aboveHalfway = (1L << 62) + (1L << 38) + 1;
            final long[] longs = singleColumn ? new long[] { aboveHalfway }
                    : new long[] { Long.MIN_VALUE, -aboveHalfway, (1L << 53) + 1, aboveHalfway, Long.MAX_VALUE };
            final LongMatrix longMatrix = LongMatrix.copyOf(longs, longs);
            assertEquals(aboveHalfway, FloatMatrix.from(longs).get(0, singleColumn ? 0 : 3));
            checkAgainstDirectConversion(longs, FloatMatrix.from(longs, longs), longMatrix.toFloatMatrix());
            checkAgainstDirectConversion(longs, DoubleMatrix.from(longs, longs), longMatrix.toDoubleMatrix());

            final float[] floats = singleColumn ? new float[] { -0.0f }
                    : new float[] { -0.0f, Float.NaN, Float.NEGATIVE_INFINITY, Float.MIN_VALUE, Float.MAX_VALUE };
            checkAgainstDirectConversion(floats, DoubleMatrix.from(floats, floats), FloatMatrix.copyOf(floats, floats).toDoubleMatrix());
        }

        private static void checkAgainstDirectConversion(final Object source, final AbstractMatrix<?, ?, ?, ?, ?> fromArray,
                final AbstractMatrix<?, ?, ?, ?, ?> converted) {
            assertEquals(2, fromArray.rowCount());
            assertEquals(Array.getLength(source), fromArray.columnCount());
            assertEquals(fromArray, converted);

            // Array.set performs Java's primitive widening independently of the conversion kernels.
            final Object expected = Array.newInstance(fromArray.rowView(0).getClass().getComponentType(), fromArray.columnCount());
            for (int j = 0; j < fromArray.columnCount(); j++) {
                Array.set(expected, j, Array.get(source, j));
                assertEquals(Array.get(expected, j), Array.get(fromArray.rowView(0), j));
                assertEquals(Array.get(expected, j), Array.get(fromArray.rowView(1), j));
            }

            assertNotSame(fromArray.rowView(0), fromArray.rowView(1));
            assertNotSame(converted.rowView(0), converted.rowView(1));
            assertNotSame(fromArray.rowView(0), converted.rowView(0));
        }

        /** Every public static {@code from(primitive[]...)} of the four classes. */
        private static List<Method> allWideningFactories() {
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
    }

    @Nested
    class DirectMatrixConversions {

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

        @Test
        void mapToObjNormalisesPrimitiveElementTypeTokens() {
            // int.class has static type Class<Integer>, so this compiles; the backing array really holds
            // Integers, and storing the unwrapped token made every copy-producing method fail.
            final Matrix<Integer> viaPrimitiveToken = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }).mapToObj(i -> i, int.class);
            assertEquals(Integer.class, viaPrimitiveToken.elementType());
            assertShape(viaPrimitiveToken.copy(), 2, 2);
            assertShape(viaPrimitiveToken.transpose(), 2, 2);
            assertShape(viaPrimitiveToken.rotate90(), 2, 2);
            assertShape(viaPrimitiveToken.rotate180(), 2, 2);
            assertShape(viaPrimitiveToken.resize(3, 3), 3, 3);
            assertEquals(1, viaPrimitiveToken.copy().get(0, 0));

            // Every variant takes the same path.
            assertEquals(Long.class, LongMatrix.wrap(new long[][] { { 1L } }).mapToObj(v -> v, long.class).elementType());
            assertEquals(Double.class, DoubleMatrix.wrap(new double[][] { { 1.0 } }).mapToObj(v -> v, double.class).elementType());
            assertEquals(Boolean.class, BooleanMatrix.wrap(new boolean[][] { { true } }).mapToObj(v -> v, boolean.class).elementType());
            assertEquals(Character.class, CharMatrix.wrap(new char[][] { { 'a' } }).mapToObj(v -> v, char.class).elementType());
            assertEquals(Byte.class, ByteMatrix.wrap(new byte[][] { { 1 } }).mapToObj(v -> v, byte.class).elementType());
            assertEquals(Short.class, ShortMatrix.wrap(new short[][] { { 1 } }).mapToObj(v -> v, short.class).elementType());
            assertEquals(Float.class, FloatMatrix.wrap(new float[][] { { 1f } }).mapToObj(v -> v, float.class).elementType());

            // The wrapper token still behaves the same.
            assertEquals(Integer.class, IntMatrix.wrap(new int[][] { { 1 } }).mapToObj(i -> i, Integer.class).elementType());
        }

        @Test
        void conversionsCanonicaliseOnlyGenuinelyEmptyResults() {
            // Every toXxxMatrix conversion, from every source type, agrees.
            assertSame(IntMatrix.empty(), ByteMatrix.empty().toIntMatrix());
            assertSame(IntMatrix.empty(), CharMatrix.empty().toIntMatrix());
            assertSame(IntMatrix.empty(), ShortMatrix.empty().toIntMatrix());
            assertSame(IntMatrix.empty(), LongMatrix.empty().toIntMatrix());
            assertSame(IntMatrix.empty(), FloatMatrix.empty().toIntMatrix());
            assertSame(IntMatrix.empty(), DoubleMatrix.empty().toIntMatrix());
            assertSame(LongMatrix.empty(), ByteMatrix.empty().toLongMatrix());
            assertSame(LongMatrix.empty(), IntMatrix.empty().toLongMatrix());
            assertSame(FloatMatrix.empty(), IntMatrix.empty().toFloatMatrix());
            assertSame(DoubleMatrix.empty(), IntMatrix.empty().toDoubleMatrix());
            assertSame(DoubleMatrix.empty(), LongMatrix.empty().toDoubleMatrix());
            assertSame(DoubleMatrix.empty(), FloatMatrix.empty().toDoubleMatrix());
            assertSame(DoubleMatrix.empty(), ShortMatrix.empty().toDoubleMatrix());

            // ...but a degenerate-yet-shaped source keeps its shape and is NOT the singleton.
            assertShape(IntMatrix.random(0, 4).toLongMatrix(), 0, 4);
            assertShape(IntMatrix.random(0, 4).toDoubleMatrix(), 0, 4);
            assertShape(ByteMatrix.wrap(new byte[3][0]).toIntMatrix(), 3, 0);
            assertShape(ShortMatrix.wrap(new short[3][0]).toDoubleMatrix(), 3, 0);
            assertNotSame(IntMatrix.empty(), ByteMatrix.random(0, 4).toIntMatrix());
        }

        private static void assertIntegralConversions(final IntMatrix ints, final LongMatrix longs, final FloatMatrix floats, final DoubleMatrix doubles,
                final int first, final int second) {
            assertEquals(IntMatrix.wrap(new int[][] { { first, second }, { 1, 0 } }), ints);
            assertEquals(LongMatrix.wrap(new long[][] { { first, second }, { 1, 0 } }), longs);
            assertEquals(FloatMatrix.wrap(new float[][] { { first, second }, { 1, 0 } }), floats);
            assertEquals(DoubleMatrix.wrap(new double[][] { { first, second }, { 1, 0 } }), doubles);
        }
    }
}
