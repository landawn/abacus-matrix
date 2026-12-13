package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Array;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.function.Function;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class PrimitiveBoxingTest extends MatrixTestSupport {
    @ParameterizedTest
    @EnumSource(ParallelMode.class)
    void boxingPreservesShapeTypeAndRowOwnership(final ParallelMode mode) {
        Matrices.setParallelMode(mode);
        checkBoxing(BooleanMatrix.empty(), true, BooleanMatrix::boxed, BooleanMatrix::unbox);
        checkBoxing(CharMatrix.empty(), Character.MAX_VALUE, CharMatrix::boxed, CharMatrix::unbox);
        checkBoxing(ByteMatrix.empty(), Byte.MIN_VALUE, ByteMatrix::boxed, ByteMatrix::unbox);
        checkBoxing(ShortMatrix.empty(), Short.MIN_VALUE, ShortMatrix::boxed, ShortMatrix::unbox);
        checkBoxing(IntMatrix.empty(), Integer.MAX_VALUE, IntMatrix::boxed, IntMatrix::unbox);
        checkBoxing(LongMatrix.empty(), Long.MIN_VALUE, LongMatrix::boxed, LongMatrix::unbox);
        checkBoxing(FloatMatrix.empty(), -0.0f, FloatMatrix::boxed, FloatMatrix::unbox);
        checkBoxing(DoubleMatrix.empty(), Double.NaN, DoubleMatrix::boxed, DoubleMatrix::unbox);
    }

    private static <T, M extends AbstractMatrix<?, ?, ?, ?, M>> void checkBoxing(final M empty, final T sample, final Function<M, Matrix<T>> box,
            final Function<Matrix<T>, M> unbox) {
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
}
