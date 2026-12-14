package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("base-test")
class MatricesZipAllocationTest extends MatrixTestSupport {
    private static final IllegalStateException FAILURE = new IllegalStateException("zip callback");

    @Test
    void sequentialZipsWaitForTheFirstCellBeforeAllocatingATallRowTable() {
        final IntMatrix ints = IntMatrix.wrap(new int[131_072][1]);
        final List<IntMatrix> inputs = List.of(ints, ints, ints);
        final Matrix<Integer> boxed = ints.boxed();
        final List<Matrix<Integer>> objects = List.of(boxed, boxed, boxed);

        checkFailure(IllegalStateException.class, () -> Matrices.zip(inputs, (x, y) -> abort()));
        checkFailure(IllegalStateException.class, () -> Matrices.zipToLong(ints, ints, (x, y) -> abort()));
        checkFailure(IllegalStateException.class, () -> Matrices.zipToDouble(ints, ints, ints, (x, y, z) -> abort()));
        checkFailure(IllegalStateException.class, () -> Matrices.zipToLong(inputs, values -> abort(), true));
        checkFailure(IllegalStateException.class, () -> Matrices.zipToObj(inputs, values -> abort(), false, int[].class));
        checkFailure(IllegalStateException.class, () -> Matrices.zip(objects, (x, y) -> abort(), Integer.class));
        checkFailure(IllegalStateException.class, () -> Matrices.zip(objects, values -> abort(), true, Integer.class, String.class));

        // A completed callback still has to pass unboxing or runtime component checks.
        checkFailure(NullPointerException.class, () -> Matrices.zipToLong(ints, ints, (x, y) -> null));
        checkFailure(ArrayStoreException.class, () -> zipIncompatible(inputs));
    }

    @Test
    void sequentialByteLongAndDoubleZipsDeferTallTablesUntilTheFirstValidCell() {
        final int rows = 1 << 17;
        final ByteMatrix bytes = ByteMatrix.newBlankResult(rows, 1);
        final List<ByteMatrix> byteInputs = List.of(bytes, bytes, bytes);
        checkFailure(IllegalStateException.class, () -> Matrices.zip(byteInputs, (x, y) -> abort()));
        checkFailure(IllegalStateException.class, () -> Matrices.zipToInt(bytes, bytes, (x, y) -> abort()));
        checkFailure(NullPointerException.class, () -> Matrices.zipToInt(bytes, bytes, bytes, (x, y, z) -> null));
        checkFailure(IllegalStateException.class, () -> Matrices.zipToInt(byteInputs, values -> abort(), false));
        checkFailure(IllegalStateException.class, () -> Matrices.zipToObj(byteInputs, values -> abort(), true, String.class));

        final LongMatrix longs = LongMatrix.newBlankResult(rows, 1);
        final List<LongMatrix> longInputs = List.of(longs, longs, longs);
        checkFailure(IllegalStateException.class, () -> Matrices.zip(longInputs, (x, y) -> abort()));
        checkFailure(NullPointerException.class, () -> Matrices.zipToDouble(longs, longs, (x, y) -> null));
        checkFailure(IllegalStateException.class, () -> Matrices.zipToDouble(longs, longs, longs, (x, y, z) -> abort()));
        checkFailure(IllegalStateException.class, () -> Matrices.zipToDouble(longInputs, values -> abort(), true));
        checkFailure(IllegalStateException.class, () -> Matrices.zipToObj(longInputs, values -> abort(), false, int[].class));

        final DoubleMatrix doubles = DoubleMatrix.newBlankResult(rows, 1);
        final List<DoubleMatrix> doubleInputs = List.of(doubles, doubles, doubles);
        checkFailure(IllegalStateException.class, () -> Matrices.zip(doubleInputs, (x, y) -> abort()));
        checkFailure(IllegalStateException.class, () -> Matrices.zipToObj(doubleInputs, values -> abort(), true, String.class));
    }

    @Test
    void oneBudgetedTaskDefersTheTableEvenWhenParallelExecutionWasRequested() {
        // Each callback array is just over 4 MiB. Only one fits the 8 MiB task budget.
        final int inputs = (1 << 19) + 1;
        final List<LongMatrix> small = Collections.nCopies(inputs, LongMatrix.newBlankResult(1, 1));
        final List<LongMatrix> tall = Collections.nCopies(inputs, LongMatrix.newBlankResult(1 << 17, 1));

        for (final ParallelMode mode : List.of(ParallelMode.AUTO, ParallelMode.FORCE_ON)) {
            Matrices.setParallelMode(mode);
            // The input snapshot and callback array cost the same for either height.
            // An eagerly allocated result table would add at least 512 KiB.
            final long baseline = failedAllocation(IllegalStateException.class, () -> Matrices.zipToDouble(small, values -> abort(), true));
            final long failed = failedAllocation(IllegalStateException.class, () -> Matrices.zipToDouble(tall, values -> abort(), true));
            final long unboxed = failedAllocation(NullPointerException.class, () -> Matrices.zipToDouble(tall, values -> null, false));
            final long incompatible = failedAllocation(ArrayStoreException.class, () -> zipIncompatibleLongs(tall));

            assertTrue(failed - baseline < 256 * 1024, mode + " allocated a table before the callback");
            assertTrue(unboxed - baseline < 256 * 1024, mode + " allocated a table before unboxing");
            assertTrue(incompatible - baseline < 256 * 1024, mode + " allocated a table before checking the result type");
        }
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static void zipIncompatibleLongs(final List<LongMatrix> inputs) {
        Matrices.zipToObj(inputs, values -> 1, true, (Class) String.class);
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static void zipIncompatible(final List<IntMatrix> inputs) {
        Matrices.zipToObj(inputs, values -> 1, true, (Class) String.class);
    }

    private static <T> T abort() {
        throw FAILURE;
    }

    private static void checkFailure(final Class<? extends RuntimeException> type, final Runnable operation) {
        final long caller = failedAllocation(type, operation);
        // The outer array alone would take at least 512 KiB with compressed references.
        assertTrue(caller < 256 * 1024, () -> "Allocated " + caller + " bytes for a failed first cell");
    }

    private static long failedAllocation(final Class<? extends RuntimeException> type, final Runnable operation) {
        final Runnable check = () -> {
            final RuntimeException actual = assertThrows(type, operation::run);
            if (type == IllegalStateException.class) {
                assertSame(FAILURE, actual);
            }
        };
        check.run();
        final long[] bytes = allocatedBy(check);
        return bytes == null ? 0 : bytes[0] - bytes[1];
    }

    @Test
    void emptyZipsKeepBothDimensionsAndTheExactRowTypeWithoutCallingTheFunction() {
        for (final ParallelMode mode : ParallelMode.values()) {
            Matrices.setParallelMode(mode);
            for (final IntMatrix ints : List.of(IntMatrix.empty(), IntMatrix.random(0, Integer.MAX_VALUE), IntMatrix.random(3, 0))) {
                final List<IntMatrix> inputs = List.of(ints, ints, ints);
                final Matrix<Integer> boxed = ints.boxed();
                final List<Matrix<Integer>> objects = List.of(boxed, boxed, boxed);

                final Matrix<int[]> arrays = Matrices.zipToObj(inputs, values -> abort(), true, int[].class);
                final Matrix<Integer> scalars = Matrices.zip(objects, values -> abort(), false, Integer.class, int.class);
                assertSame(int[][][].class, arrays.unsafeBackingArray().getClass());
                assertSame(Integer[][].class, scalars.unsafeBackingArray().getClass());

                for (final AbstractMatrix<?, ?, ?, ?, ?> result : List.of(arrays, scalars, Matrices.zip(inputs, (x, y) -> abort()),
                        Matrices.zipToDouble(ints, ints, (x, y) -> abort()), Matrices.zipToLong(ints, ints, ints, (x, y, z) -> abort()),
                        Matrices.zipToDouble(inputs, values -> abort(), true), Matrices.zip(objects, (x, y) -> abort(), int.class))) {
                    assertEquals(ints.rowCount(), result.rowCount());
                    assertEquals(ints.columnCount(), result.columnCount());
                    if (ints.rowCount() > 0) {
                        assertNotSame(result.rowView(0), result.rowView(1));
                    }
                }
            }
        }
    }

    @Test
    void wideningZipsPropagateFailuresAfterAFullCallbackBatch() {
        Matrices.setParallelMode(ParallelMode.FORCE_ON);
        // Each band handles its first cell separately. Fail just after the first full batch
        // so the first band must poll for cancellation again before reaching the marker.
        final int marker = 1 + Matrices.MAX_CALLBACK_BATCH_CELLS;
        // Exercise batching on up to 32 processors and bound memory use on larger hosts.
        final int width = (marker + 1) * Math.min(128, Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT);
        final ByteMatrix b = ByteMatrix.wrap(new byte[1][width]);
        final IntMatrix i = IntMatrix.wrap(new int[1][width]);
        final LongMatrix l = LongMatrix.wrap(new long[1][width]);
        b.set(0, marker, (byte) 1);
        i.set(0, marker, 1);
        l.set(0, marker, 1L);

        checkLateFailure(() -> Matrices.zipToInt(b, b, (x, y) -> checkMarker(x + y)));
        checkLateFailure(() -> Matrices.zipToInt(b, b, b, (x, y, z) -> checkMarker(x + y + z)));
        checkLateFailure(() -> Matrices.zipToLong(i, i, (x, y) -> (long) checkMarker(x + y)));
        checkLateFailure(() -> Matrices.zipToLong(i, i, i, (x, y, z) -> (long) checkMarker(x + y + z)));
        checkLateFailure(() -> Matrices.zipToDouble(i, i, (x, y) -> (double) checkMarker(x + y)));
        checkLateFailure(() -> Matrices.zipToDouble(i, i, i, (x, y, z) -> (double) checkMarker(x + y + z)));
        checkLateFailure(() -> Matrices.zipToDouble(l, l, (x, y) -> (double) checkMarker(x + y)));
        checkLateFailure(() -> Matrices.zipToDouble(l, l, l, (x, y, z) -> (double) checkMarker(x + y + z)));
    }

    private static int checkMarker(final long value) {
        if (value != 0) {
            throw FAILURE;
        }
        return 0;
    }

    private static void checkLateFailure(final Runnable zip) {
        assertSame(FAILURE, assertThrows(IllegalStateException.class, zip::run));
    }

    @Test
    void allColumnBandsShareTheSameTypedTable() {
        final IntMatrix input = IntMatrix.range(0, 65_537);
        for (final ParallelMode mode : ParallelMode.values()) {
            Matrices.setParallelMode(mode);
            assertEquals(LongMatrix.range(1, 65_538), Matrices.zipToLong(input, input, (x, y) -> y + 1L));
            final Matrix<int[]> pairs = Matrices.zipToObj(List.of(input, input), values -> values, false, int[].class);
            assertSame(int[][][].class, pairs.unsafeBackingArray().getClass());
            for (int j = 0; j < input.columnCount(); j++) {
                assertArrayEquals(new int[] { j, j }, pairs.get(0, j));
            }
        }
    }
}
