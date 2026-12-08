package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

/**
 * Review pass 31, second follow-up: the parallel exact products' row-band kernels stop between chunks once another worker
 * has failed, and skip rows of zero left values; AUTO sizes a byte or short outer product by its non-zero left values; and
 * the exact scheduler makes each worker's scratch once even when the factory returns {@code null}.
 */
class ExactProductFollowUpPass31Test extends MatrixTestSupport {

    private static <T> T under(final ParallelMode mode, final Supplier<T> supplier) {
        return Matrices.callWithParallelMode(mode, supplier::get);
    }

    // ---- row-band kernels stop between chunks ----

    private static Method kernel(final Class<?> owner, final String name, final int parameterCount) {
        for (final Method method : owner.getDeclaredMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == parameterCount) {
                method.setAccessible(true);
                return method;
            }
        }

        throw new AssertionError("no " + owner.getSimpleName() + "." + name + " with " + parameterCount + " parameters");
    }

    /** An array of {@code length} ones of the given primitive component type. */
    private static Object ones(final Class<?> componentType, final int length) {
        final Object array = Array.newInstance(componentType, length);

        for (int i = 0; i < length; i++) {
            if (componentType == byte.class) {
                Array.setByte(array, i, (byte) 1);
            } else if (componentType == short.class) {
                Array.setShort(array, i, (short) 1);
            } else if (componentType == char.class) {
                Array.setChar(array, i, (char) 1);
            } else if (componentType == int.class) {
                Array.setInt(array, i, 1);
            } else {
                Array.setLong(array, i, 1L);
            }
        }

        return array;
    }

    /**
     * Runs a row-band kernel, {@code (leftRow, rightRows, scratch, innerCount, result, rowIndex, resultColumnCount, from, to,
     * failed[, narrowingOverflow])}, for row 0 of a 1 x 2 by 2 x {@code columns} product of ones, four chunks wide, with its
     * first failure flag set to {@code failedAlready}, and returns the result row it left.
     */
    private static Object runBand(final Method band, final int columns, final boolean failedAlready) throws ReflectiveOperationException {
        final Class<?>[] types = band.getParameterTypes();
        final Class<?> elementType = types[0].getComponentType();
        final Object rightRows = Array.newInstance(types[0], 2);
        Array.set(rightRows, 0, ones(elementType, columns));
        Array.set(rightRows, 1, ones(elementType, columns));
        final int chunkWidth = columns / 4;
        final Object scratch;

        if (types[2] == long[].class) {
            scratch = new long[chunkWidth];
        } else {
            final Constructor<?> constructor = types[2].getDeclaredConstructor(int.class);
            constructor.setAccessible(true);
            scratch = constructor.newInstance(chunkWidth);
        }

        final Object result = Array.newInstance(types[4].getComponentType(), 1);
        final Object[] args = new Object[types.length];
        args[0] = ones(elementType, 2);
        args[1] = rightRows;
        args[2] = scratch;
        args[3] = 2;
        args[4] = result;
        args[5] = 0;
        args[6] = columns;
        args[7] = 0;
        args[8] = columns;
        args[9] = new AtomicBoolean(failedAlready);

        for (int p = 10; p < types.length; p++) {
            args[p] = new AtomicBoolean();
        }

        band.invoke(null, args);
        return Array.get(result, 0);
    }

    @Test
    void exactProductRowBandsStopBetweenChunksOnceAnotherWorkerHasFailed() throws ReflectiveOperationException {
        // A band checked the failure flag only before it started, so one that had started went on computing its chunks, and
        // allocated its result row, after another worker had already failed. Called with the flag already set, each kernel
        // now computes and allocates nothing; with it clear, it computes the row (every cell is 1 * 1 + 1 * 1 = 2).
        final int columns = 4096;
        final Method[] bands = { kernel(ByteMatrix.class, "multiplyExactRowBand", 10), kernel(ShortMatrix.class, "multiplyExactRowBand", 10),
                kernel(CharMatrix.class, "multiplyExactRowBand", 10), kernel(IntMatrix.class, "multiplyExactFromLongRowBand", 10),
                kernel(IntMatrix.class, "multiplyWidenedExactRowBand", 10), kernel(IntMatrix.class, "multiplyExactRowBand", 11),
                kernel(LongMatrix.class, "multiplyExactRowBand", 10) };

        for (final Method band : bands) {
            final String label = band.getDeclaringClass().getSimpleName() + "." + band.getName();
            assertNull(runBand(band, columns, true), label + " with the failure flag set");

            final Object row = runBand(band, columns, false);
            assertNotNull(row, label);
            assertEquals(columns, Array.getLength(row), label);

            for (int j = 0; j < columns; j += 1023) {
                assertEquals(2L, ((Number) (row instanceof char[] chars ? (Object) (int) chars[j] : Array.get(row, j))).longValue(), label + " at " + j);
            }
        }
    }

    // ---- rows of zero left values ----

    @Test
    void parallelExactProductsWithRowsOfZeroLeftValuesMatchTheSequentialProduct() {
        // Rows 1 and 4 have only zero left values, so the band kernels skip them; the rows are wide enough to be split into
        // column bands that share their result row.
        final Random rnd = new Random(3_132);
        final int rows = 6;
        final int inner = 3;
        final int columns = 40_000;
        final byte[][] bl = new byte[rows][inner];
        final short[][] sl = new short[rows][inner];
        final char[][] cl = new char[rows][inner];
        final int[][] il = new int[rows][inner];
        final byte[][] br = new byte[inner][columns];
        final short[][] sr = new short[inner][columns];
        final char[][] cr = new char[inner][columns];
        final int[][] ir = new int[inner][columns];

        for (int i = 0; i < rows; i++) {
            if (i == 1 || i == 4) {
                continue;
            }

            for (int k = 0; k < inner; k++) {
                bl[i][k] = (byte) (rnd.nextInt(5) - 2);
                sl[i][k] = (short) (rnd.nextInt(201) - 100);
                cl[i][k] = (char) rnd.nextInt(10);
                il[i][k] = rnd.nextInt(7) - 3;
            }

            // The large left value meets only small right values, and the large right values (-50_000 in right row 0) meet
            // only small left values, so the int product needs long accumulation and yet every cell fits.
            il[i][inner - 1] = 50_000;
        }

        for (int k = 0; k < inner; k++) {
            for (int j = 0; j < columns; j++) {
                br[k][j] = (byte) (rnd.nextInt(21) - 10);
                sr[k][j] = (short) (rnd.nextInt(201) - 100);
                cr[k][j] = (char) rnd.nextInt(100);
                ir[k][j] = k == 0 ? -50_000 : rnd.nextInt(7) - 3;
            }
        }

        final ByteMatrix byteLeft = ByteMatrix.wrap(bl), byteRight = ByteMatrix.wrap(br);
        final ShortMatrix shortLeft = ShortMatrix.wrap(sl), shortRight = ShortMatrix.wrap(sr);
        final CharMatrix charLeft = CharMatrix.wrap(cl), charRight = CharMatrix.wrap(cr);
        final IntMatrix intLeft = IntMatrix.wrap(il), intRight = IntMatrix.wrap(ir);

        final ByteMatrix byteExpected = under(ParallelMode.FORCE_OFF, () -> byteLeft.matrixMultiplyExact(byteRight));
        final ShortMatrix shortExpected = under(ParallelMode.FORCE_OFF, () -> shortLeft.matrixMultiplyExact(shortRight));
        final CharMatrix charExpected = under(ParallelMode.FORCE_OFF, () -> charLeft.matrixMultiplyExact(charRight));
        final IntMatrix intExpected = under(ParallelMode.FORCE_OFF, () -> intLeft.matrixMultiplyExact(intRight));

        assertEquals(byteLeft.matrixMultiplyWidened(byteRight), byteExpected.toLongMatrix());
        assertEquals(intLeft.matrixMultiplyWidened(intRight), intExpected.toLongMatrix());

        for (final ParallelMode mode : new ParallelMode[] { ParallelMode.AUTO, ParallelMode.FORCE_ON }) {
            assertEquals(byteExpected, under(mode, () -> byteLeft.matrixMultiplyExact(byteRight)), "byte under " + mode);
            assertEquals(shortExpected, under(mode, () -> shortLeft.matrixMultiplyExact(shortRight)), "short under " + mode);
            assertEquals(charExpected, under(mode, () -> charLeft.matrixMultiplyExact(charRight)), "char under " + mode);
            assertEquals(intExpected, under(mode, () -> intLeft.matrixMultiplyExact(intRight)), "int under " + mode);
        }

        for (final int zeroRow : new int[] { 1, 4 }) {
            assertTrue(Arrays.equals(new byte[columns], byteExpected.rowView(zeroRow)));
            assertTrue(Arrays.equals(new int[columns], intExpected.rowView(zeroRow)));
        }
    }

    @Test
    void autoRunsAnOuterProductOfZeroLeftValuesOnTheCallingThread() {
        // A 128 x 1 by 1 x 65536 product of zero left values only allocates zero rows, which the sequential loop did twice
        // as fast as the parallel scheduler, so AUTO now sizes an outer product by its non-zero left values. A parallel run
        // would allocate the result rows on the workers.
        final int rows = 128;
        final int columns = 1 << 16;
        final short[] rightRow = new short[columns];
        Arrays.fill(rightRow, (short) 7);
        final ShortMatrix shortLeft = ShortMatrix.wrap(new short[rows][1]);
        final ShortMatrix shortRight = ShortMatrix.wrap(new short[][] { rightRow });
        final byte[] byteRightRow = new byte[columns];
        Arrays.fill(byteRightRow, (byte) 7);
        final ByteMatrix byteLeft = ByteMatrix.wrap(new byte[rows][1]);
        final ByteMatrix byteRight = ByteMatrix.wrap(new byte[][] { byteRightRow });

        // Warm up so that class loading and compilation are not counted.
        under(ParallelMode.AUTO, () -> shortLeft.matrixMultiplyExact(shortRight));
        under(ParallelMode.AUTO, () -> byteLeft.matrixMultiplyExact(byteRight));

        final ShortMatrix[] shortProduct = new ShortMatrix[1];
        final long[] shortAllocated = allocatedBy(() -> shortProduct[0] = under(ParallelMode.AUTO, () -> shortLeft.matrixMultiplyExact(shortRight)));
        final ByteMatrix[] byteProduct = new ByteMatrix[1];
        final long[] byteAllocated = allocatedBy(() -> byteProduct[0] = under(ParallelMode.AUTO, () -> byteLeft.matrixMultiplyExact(byteRight)));

        for (int i = 0; i < rows; i++) {
            assertArrayEquals(new short[columns], shortProduct[0].rowView(i), "short row " + i);
            assertArrayEquals(new byte[columns], byteProduct[0].rowView(i), "byte row " + i);
        }

        if (shortAllocated != null) {
            assertTrue(shortAllocated[1] < (long) columns * Short.BYTES, "short: the workers allocated " + shortAllocated[1] + " bytes");
            assertTrue(byteAllocated[1] < columns, "byte: the workers allocated " + byteAllocated[1] + " bytes");
        }

        // With non-zero left values, the same product still runs, and gives every cell.
        shortLeft.set(5, 0, (short) 3);
        byteLeft.set(5, 0, (byte) 3);

        for (final ParallelMode mode : new ParallelMode[] { ParallelMode.AUTO, ParallelMode.FORCE_ON }) {
            final ShortMatrix product = under(mode, () -> shortLeft.matrixMultiplyExact(shortRight));
            assertEquals((short) 21, product.get(5, columns - 1), mode.toString());
            assertEquals((short) 0, product.get(4, columns - 1), mode.toString());
            assertEquals((byte) 21, under(mode, () -> byteLeft.matrixMultiplyExact(byteRight)).get(5, 0), mode.toString());
        }
    }

    // ---- the exact scheduler's scratch ----

    @Test
    void exactSchedulerMakesEachWorkersScratchOnceEvenWhenTheFactoryReturnsNull() {
        // The scheduler took a null scratch for one not made yet, so a factory returning null, as the kernels that need no
        // scratch pass, ran once per block rather than once per worker.
        final AtomicInteger factoryCalls = new AtomicInteger();
        final AtomicInteger blocks = new AtomicInteger();

        Matrices.matrixMultiplyExactInParallel(1 << 16, 64, Long.BYTES, chunkWidth -> {
            factoryCalls.incrementAndGet();
            return null;
        }, (scratch, fromRow, toRow, fromColumn, toColumn) -> {
            assertNull(scratch);
            blocks.incrementAndGet();
        });

        final int workers = Matrices.IS_PARALLEL_STREAM_SUPPORTED ? Runtime.getRuntime().availableProcessors() : 1;
        assertTrue(blocks.get() > workers, blocks.get() + " blocks for " + workers + " workers");
        assertTrue(factoryCalls.get() >= 1 && factoryCalls.get() <= workers, factoryCalls.get() + " factory calls for " + workers + " workers");
    }
}
