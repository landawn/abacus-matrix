package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Shared allocation contracts intentionally exercised across matrix implementations. */
class MatrixAllocationContractTest extends MatrixTestSupport {
    private static final IllegalStateException FAILURE = new IllegalStateException("first callback");

    private static <T> T abort() {
        throw FAILURE;
    }

    private static void checkAllocation(final Runnable operation) {
        final Runnable check = () -> assertSame(FAILURE, assertThrows(IllegalStateException.class, operation::run));
        check.run(); // Link the callback and initialize result classes outside the measured invocation.
        final long[] bytes = allocatedBy(check);

        if (bytes != null) {
            // Even the narrowest primitive takes 512 KiB for the entire matrix. The row table and one row need under 16 KiB.
            final long callerBytes = bytes[0] - bytes[1];
            assertTrue(callerBytes < 256 * 1024, () -> "Allocated " + callerBytes + " bytes before the first failed callback");
        }
    }

    private static void checkParallelFailure(final Runnable operation) {
        final Runnable check = () -> assertSame(FAILURE, assertThrows(IllegalStateException.class, operation::run));
        check.run();
        final long[] bytes = allocatedBy(check);
        if (bytes != null) {
            // Include workers in the budget. Eager storage alone would use over 4 MiB.
            assertTrue(bytes[0] < 2 * 1024 * 1024, () -> "Allocated " + bytes[0] + " bytes before the failed workers stopped");
        }
    }

    @Nested
    class LazyAllocationOnFailure {

        @Test
        void failedFirstCellAvoidsOuterTableForTallMatrices() {
            final IntMatrix tall = IntMatrix.wrap(new int[131072][1]);
            final Matrix<Integer> references = tall.boxed();
            // Even with compressed references an eager outer table alone would exceed 512 KiB.
            checkAllocation(() -> tall.map(x -> abort()));
            checkAllocation(() -> tall.mapToObj(x -> abort(), String.class));
            checkAllocation(() -> tall.zipWith(tall, (x, y) -> abort()));
            checkAllocation(() -> references.mapToInt(x -> abort()));
            checkAllocation(() -> references.zipWith(references, references, (x, y, z) -> abort(), String.class));
        }

        @Test
        void sequentialPrimitiveMapsAndZipsFailBeforeAllocatingUnvisitedRows() {
            final BooleanMatrix booleans = BooleanMatrix.wrap(new boolean[512][1024]);
            checkAllocation(() -> booleans.map(x -> abort()));
            checkAllocation(() -> booleans.mapToObj(x -> abort(), String.class));
            checkAllocation(() -> booleans.zipWith(booleans, (x, y) -> abort()));
            checkAllocation(() -> booleans.zipWith(booleans, booleans, (x, y, z) -> abort()));

            final ByteMatrix bytes = ByteMatrix.wrap(new byte[512][1024]);
            checkAllocation(() -> bytes.map(x -> abort()));
            checkAllocation(() -> bytes.mapToObj(x -> abort(), String.class));
            checkAllocation(() -> bytes.zipWith(bytes, (x, y) -> abort()));
            checkAllocation(() -> bytes.zipWith(bytes, bytes, (x, y, z) -> abort()));

            final CharMatrix chars = CharMatrix.wrap(new char[512][1024]);
            checkAllocation(() -> chars.map(x -> abort()));
            checkAllocation(() -> chars.mapToObj(x -> abort(), String.class));
            checkAllocation(() -> chars.zipWith(chars, (x, y) -> abort()));
            checkAllocation(() -> chars.zipWith(chars, chars, (x, y, z) -> abort()));

            final ShortMatrix shorts = ShortMatrix.wrap(new short[512][1024]);
            checkAllocation(() -> shorts.map(x -> abort()));
            checkAllocation(() -> shorts.mapToObj(x -> abort(), String.class));
            checkAllocation(() -> shorts.zipWith(shorts, (x, y) -> abort()));
            checkAllocation(() -> shorts.zipWith(shorts, shorts, (x, y, z) -> abort()));

            final IntMatrix ints = IntMatrix.wrap(new int[512][1024]);
            checkAllocation(() -> ints.map(x -> abort()));
            checkAllocation(() -> ints.mapToLong(x -> abort()));
            checkAllocation(() -> ints.mapToDouble(x -> abort()));
            checkAllocation(() -> ints.mapToObj(x -> abort(), String.class));
            checkAllocation(() -> ints.zipWith(ints, (x, y) -> abort()));
            checkAllocation(() -> ints.zipWith(ints, ints, (x, y, z) -> abort()));

            final LongMatrix longs = LongMatrix.wrap(new long[512][1024]);
            checkAllocation(() -> longs.map(x -> abort()));
            checkAllocation(() -> longs.mapToInt(x -> abort()));
            checkAllocation(() -> longs.mapToDouble(x -> abort()));
            checkAllocation(() -> longs.mapToObj(x -> abort(), String.class));
            checkAllocation(() -> longs.zipWith(longs, (x, y) -> abort()));
            checkAllocation(() -> longs.zipWith(longs, longs, (x, y, z) -> abort()));

            final FloatMatrix floats = FloatMatrix.wrap(new float[512][1024]);
            checkAllocation(() -> floats.map(x -> abort()));
            checkAllocation(() -> floats.mapToInt(x -> abort()));
            checkAllocation(() -> floats.mapToLong(x -> abort()));
            checkAllocation(() -> floats.mapToDouble(x -> abort()));
            checkAllocation(() -> floats.mapToObj(x -> abort(), String.class));
            checkAllocation(() -> floats.zipWith(floats, (x, y) -> abort()));
            checkAllocation(() -> floats.zipWith(floats, floats, (x, y, z) -> abort()));

            final DoubleMatrix doubles = DoubleMatrix.wrap(new double[512][1024]);
            checkAllocation(() -> doubles.map(x -> abort()));
            checkAllocation(() -> doubles.mapToInt(x -> abort()));
            checkAllocation(() -> doubles.mapToLong(x -> abort()));
            checkAllocation(() -> doubles.mapToObj(x -> abort(), String.class));
            checkAllocation(() -> doubles.zipWith(doubles, (x, y) -> abort()));
            checkAllocation(() -> doubles.zipWith(doubles, doubles, (x, y, z) -> abort()));
        }

        @Test
        void sequentialObjectMapsAndZipsFailBeforeAllocatingUnvisitedRows() {
            final Matrix<String> source = Matrix.wrap(String.class, new String[512][1024]);
            checkAllocation(() -> source.map(x -> abort()));
            checkAllocation(() -> source.map(x -> abort(), Object.class));
            checkAllocation(() -> source.mapToBoolean(x -> abort()));
            checkAllocation(() -> source.mapToByte(x -> abort()));
            checkAllocation(() -> source.mapToChar(x -> abort()));
            checkAllocation(() -> source.mapToShort(x -> abort()));
            checkAllocation(() -> source.mapToInt(x -> abort()));
            checkAllocation(() -> source.mapToLong(x -> abort()));
            checkAllocation(() -> source.mapToFloat(x -> abort()));
            checkAllocation(() -> source.mapToDouble(x -> abort()));
            checkAllocation(() -> source.zipWith(source, (x, y) -> abort()));
            checkAllocation(() -> source.zipWith(source, (x, y) -> abort(), int[].class));
            checkAllocation(() -> source.zipWith(source, source, (x, y, z) -> abort()));
            checkAllocation(() -> source.zipWith(source, source, (x, y, z) -> abort(), int.class));
        }

        @Test
        void staticZipsDeferUnvisitedResultRowsForEveryOutputType() {
            final ByteMatrix bytes = ByteMatrix.wrap(new byte[512][1024]);
            final List<ByteMatrix> byteInputs = List.of(bytes, bytes, bytes);
            checkAllocation(() -> Matrices.zip(byteInputs, (x, y) -> abort()));
            checkAllocation(() -> Matrices.zipToInt(bytes, bytes, (x, y) -> abort()));
            checkAllocation(() -> Matrices.zipToInt(bytes, bytes, bytes, (x, y, z) -> abort()));
            checkAllocation(() -> Matrices.zipToInt(byteInputs, values -> abort(), true));
            checkAllocation(() -> Matrices.zipToObj(byteInputs, values -> abort(), true, Object.class));

            final IntMatrix ints = IntMatrix.wrap(new int[512][1024]);
            final List<IntMatrix> intInputs = List.of(ints, ints, ints);
            checkAllocation(() -> Matrices.zip(intInputs, (x, y) -> abort()));
            checkAllocation(() -> Matrices.zipToLong(ints, ints, (x, y) -> abort()));
            checkAllocation(() -> Matrices.zipToLong(ints, ints, ints, (x, y, z) -> abort()));
            checkAllocation(() -> Matrices.zipToLong(intInputs, values -> abort(), false));
            checkAllocation(() -> Matrices.zipToDouble(ints, ints, (x, y) -> abort()));
            checkAllocation(() -> Matrices.zipToDouble(ints, ints, ints, (x, y, z) -> abort()));
            checkAllocation(() -> Matrices.zipToDouble(intInputs, values -> abort(), true));
            checkAllocation(() -> Matrices.zipToObj(intInputs, values -> abort(), false, int[].class));

            final LongMatrix longs = LongMatrix.wrap(new long[512][1024]);
            final List<LongMatrix> longInputs = List.of(longs, longs, longs);
            checkAllocation(() -> Matrices.zip(longInputs, (x, y) -> abort()));
            checkAllocation(() -> Matrices.zipToDouble(longs, longs, (x, y) -> abort()));
            checkAllocation(() -> Matrices.zipToDouble(longs, longs, longs, (x, y, z) -> abort()));
            checkAllocation(() -> Matrices.zipToDouble(longInputs, values -> abort(), false));
            checkAllocation(() -> Matrices.zipToObj(longInputs, values -> abort(), true, int.class));

            final DoubleMatrix doubles = DoubleMatrix.wrap(new double[512][1024]);
            final List<DoubleMatrix> doubleInputs = List.of(doubles, doubles, doubles);
            checkAllocation(() -> Matrices.zip(doubleInputs, (x, y) -> abort()));
            checkAllocation(() -> Matrices.zipToObj(doubleInputs, values -> abort(), false, String.class));

            final Matrix<String> strings = Matrix.wrap(String.class, new String[512][1024]);
            final List<Matrix<String>> objects = List.of(strings, strings, strings);
            checkAllocation(() -> Matrices.zip(objects, (x, y) -> abort(), String.class));
            checkAllocation(() -> Matrices.zip(objects, values -> abort(), true, String.class, String.class));
        }

        @Test
        void parallelMapsAndFoldsAvoidAllocatingAllRowsBeforeFirstFailure() {
            final IntMatrix ints = IntMatrix.wrap(new int[16384][64]);
            final Matrix<Integer> boxed = ints.boxed();
            Matrices.setParallelMode(ParallelMode.FORCE_ON);
            checkParallelFailure(() -> ints.map(x -> abort()));
            checkParallelFailure(() -> boxed.mapToLong(x -> abort()));
            checkParallelFailure(() -> boxed.zipWith(boxed, (x, y) -> abort()));
            checkParallelFailure(() -> Matrices.zip(List.of(ints, ints, ints), (x, y) -> abort()));
            checkParallelFailure(() -> Matrices.zipToObj(List.of(ints, ints), values -> abort(), true, String.class));
        }
    }

    @Nested
    class PartialAndBoundaryExecution {

        @Test
        void checkedFailureInSecondRowStopsAtFailingCell() {
            final IntMatrix matrix = IntMatrix.wrap(new int[] { 2, 3, 5 }, new int[] { 7, 11, 13 });
            final List<Integer> visited = new ArrayList<>();
            final IOException failure = new IOException("stop at 11");

            assertSame(failure, assertThrows(IOException.class, () -> matrix.mapToObj(value -> {
                visited.add(value);
                if (value == 11) {
                    throw failure;
                }
                return new int[] { value };
            }, int[].class)));
            assertEquals(List.of(2, 3, 5, 7, 11), visited);
            assertArrayEquals(new int[] { 7, 11, 13 }, matrix.rowView(1));
        }

        @ParameterizedTest
        @EnumSource(ParallelMode.class)
        void emptyMatricesPreserveShapeAndTypedRowsWithoutInvokingCallbacks(final ParallelMode mode) {
            Matrices.setParallelMode(mode);
            for (final IntMatrix source : List.of(IntMatrix.empty(), IntMatrix.random(0, Integer.MAX_VALUE), IntMatrix.random(3, 0))) {
                final Matrix<Integer> boxed = source.mapToObj(x -> abort(), int.class);
                final Matrix<int[]> arrays = source.mapToObj(x -> abort(), int[].class);
                assertSame(Integer[][].class, boxed.unsafeBackingArray().getClass());
                assertSame(int[][][].class, arrays.unsafeBackingArray().getClass());

                for (final AbstractMatrix<?, ?, ?, ?, ?> result : List.of(source.map(x -> abort()), source.mapToLong(x -> abort()), boxed, arrays,
                        source.zipWith(source, (x, y) -> abort()), source.zipWith(source, source, (x, y, z) -> abort()), boxed.mapToInt(x -> abort()),
                        boxed.map(x -> abort(), Object.class), boxed.zipWith(boxed, (x, y) -> abort()),
                        boxed.zipWith(boxed, boxed, (x, y, z) -> abort(), int[].class))) {
                    assertEquals(source.rowCount(), result.rowCount());
                    assertEquals(source.columnCount(), result.columnCount());
                    if (result.rowCount() > 0) {
                        assertNotSame(result.rowView(0), result.rowView(1));
                        assertNotSame(source.rowView(0), result.rowView(0));
                    }
                }
            }
        }

        @ParameterizedTest
        @EnumSource(ParallelMode.class)
        void wideRowsPreserveEveryColumnAndBoxPrimitiveTokens(final ParallelMode mode) {
            Matrices.setParallelMode(mode);
            final IntMatrix source = IntMatrix.range(0, 65_537);
            final IntMatrix expected = IntMatrix.range(1, 65_538);
            assertEquals(expected, source.map(x -> x + 1));
            assertEquals(expected, source.zipWith(expected, (x, y) -> y));
            assertEquals(expected, source.zipWith(expected, source, (x, y, z) -> x + y - z));
            assertEquals(LongMatrix.range(1, 65_538), source.mapToLong(x -> x + 1L));

            final Matrix<Integer> boxed = source.mapToObj(x -> x + 1, int.class);
            assertSame(Integer.class, boxed.elementType());
            assertEquals(expected, boxed.mapToInt(x -> x));
            assertEquals(boxed, boxed.map(x -> x, int.class));
            assertEquals(boxed, boxed.zipWith(boxed, (x, y) -> x));
            assertEquals(boxed, boxed.zipWith(boxed, boxed, (x, y, z) -> x + y - z, int.class));
            assertEquals(boxed, Matrices.zipToObj(List.of(source, source), values -> values[1] + 1, true, Integer.class));
            assertEquals(expected, Matrices.zip(List.of(source, source, expected), (x, y) -> y));
            final Integer[] row = boxed.rowView(0);
            for (int j = 0; j < row.length; j++) {
                assertEquals(j + 1, row[j].intValue());
            }
        }
    }
}
