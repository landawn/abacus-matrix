package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
 * Review pass 31, second and third follow-ups: the parallel exact products' row-band kernels allocate nothing once another
 * worker has failed (between chunks, for rows of zero left values, and after waiting for a shared row's lock), and skip
 * rows of zero left values without touching their scratch; AUTO sizes a byte or short outer product by its non-zero left
 * values, which only AUTO counts, and only up to the parallel threshold; and the exact scheduler makes each worker's
 * scratch once even when the factory returns {@code null}.
 */
class ExactProductFollowUpPass31Test extends MatrixTestSupport {

    private static <T> T under(final ParallelMode mode, final Supplier<T> supplier) {
        return Matrices.callWithParallelMode(mode, supplier::get);
    }

    // ---- row-band kernels: stopping after a failure, and rows of zero left values ----

    private static Method kernel(final Class<?> owner, final String name, final int parameterCount) {
        for (final Method method : owner.getDeclaredMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == parameterCount) {
                method.setAccessible(true);
                return method;
            }
        }

        throw new AssertionError("no " + owner.getSimpleName() + "." + name + " with " + parameterCount + " parameters");
    }

    /** The seven row-band kernels of the parallel exact products. */
    private static Method[] bands() {
        return new Method[] { kernel(ByteMatrix.class, "multiplyExactRowBand", 10), kernel(ShortMatrix.class, "multiplyExactRowBand", 10),
                kernel(CharMatrix.class, "multiplyExactRowBand", 10), kernel(IntMatrix.class, "multiplyExactFromLongRowBand", 10),
                kernel(IntMatrix.class, "multiplyWidenedExactRowBand", 10), kernel(IntMatrix.class, "multiplyExactRowBand", 11),
                kernel(LongMatrix.class, "multiplyExactRowBand", 10) };
    }

    private static String labelOf(final Method band) {
        return band.getDeclaringClass().getSimpleName() + "." + band.getName();
    }

    /** Whether a kernel skips rows of zero left values: the four whose scratch is a plain {@code long[]} of sums. */
    private static boolean skipsZeroRows(final Method band) {
        return band.getParameterTypes()[2] == long[].class;
    }

    /** An array of {@code length} copies of {@code value} of the given primitive component type. */
    private static Object filledArray(final Class<?> componentType, final int length, final int value) {
        final Object array = Array.newInstance(componentType, length);

        for (int i = 0; i < length; i++) {
            if (componentType == byte.class) {
                Array.setByte(array, i, (byte) value);
            } else if (componentType == short.class) {
                Array.setShort(array, i, (short) value);
            } else if (componentType == char.class) {
                Array.setChar(array, i, (char) value);
            } else if (componentType == int.class) {
                Array.setInt(array, i, value);
            } else {
                Array.setLong(array, i, value);
            }
        }

        return array;
    }

    /** The cell of a result row as a {@code long}, whatever the row's primitive type. */
    private static long cell(final Object row, final int j) {
        return row instanceof final char[] chars ? chars[j] : ((Number) Array.get(row, j)).longValue();
    }

    /**
     * One call of a row-band kernel, {@code (leftRow, rightRows, scratch, innerCount, result, rowIndex, resultColumnCount,
     * fromColumn, toColumn, failed[, narrowingOverflow])}, for row 0 of a {@code 1 x 2} by {@code 2 x columns} product whose
     * left values are {@code leftValue} and whose right values are ones, so that every cell is {@code 2 * leftValue}. The
     * scratch is a quarter of a row wide, so a whole row takes four chunks.
     */
    private static final class BandCall {
        final Method band;
        final Object result;
        final Object scratch;
        final AtomicBoolean failed;
        private final Object[] args;

        BandCall(final Method band, final int columns, final int leftValue, final int fromColumn, final int toColumn, final boolean failedAlready)
                throws ReflectiveOperationException {
            this.band = band;
            final Class<?>[] types = band.getParameterTypes();
            final Class<?> elementType = types[0].getComponentType();
            final Object rightRows = Array.newInstance(types[0], 2);
            Array.set(rightRows, 0, filledArray(elementType, columns, 1));
            Array.set(rightRows, 1, filledArray(elementType, columns, 1));
            final int chunkWidth = columns / 4;

            if (types[2] == long[].class) {
                scratch = new long[chunkWidth];
            } else {
                final Constructor<?> constructor = types[2].getDeclaredConstructor(int.class);
                constructor.setAccessible(true);
                scratch = constructor.newInstance(chunkWidth);
            }

            result = Array.newInstance(types[4].getComponentType(), 1);
            failed = new AtomicBoolean(failedAlready);
            args = new Object[types.length];
            args[0] = filledArray(elementType, 2, leftValue);
            args[1] = rightRows;
            args[2] = scratch;
            args[3] = 2;
            args[4] = result;
            args[5] = 0;
            args[6] = columns;
            args[7] = fromColumn;
            args[8] = toColumn;
            args[9] = failed;

            for (int p = 10; p < types.length; p++) {
                args[p] = new AtomicBoolean();
            }
        }

        /** Runs the kernel and returns the result row it left, or {@code null}. */
        Object run() throws ReflectiveOperationException {
            band.invoke(null, args);
            return Array.get(result, 0);
        }
    }

    @Test
    void exactProductRowBandsAllocateNothingOnceAnotherWorkerHasFailed() throws ReflectiveOperationException {
        // A band checked the failure flag only before it started, so one that had started went on computing its chunks, and
        // allocated its result row, after another worker had already failed; and the kernels that skip rows of zero left
        // values allocated such a row before checking the flag at all. Called with the flag already set, each kernel now
        // allocates nothing, for a zero row as for any other; with it clear, it computes the row.
        final int columns = 4096;

        for (final Method band : bands()) {
            final String label = labelOf(band);

            for (final int leftValue : new int[] { 1, 0 }) {
                assertNull(new BandCall(band, columns, leftValue, 0, columns, true).run(),
                        label + ", left " + leftValue + ", with the failure flag set");

                final Object row = new BandCall(band, columns, leftValue, 0, columns, false).run();
                assertNotNull(row, label + ", left " + leftValue);
                assertEquals(columns, Array.getLength(row), label);

                for (int j = 0; j < columns; j += 1023) {
                    assertEquals(2L * leftValue, cell(row, j), label + ", left " + leftValue + ", at " + j);
                }
            }
        }
    }

    @Test
    void aBandThatWaitedForTheSharedRowLockAllocatesNothingAfterAFailure() throws Exception {
        // A band of a row shared with other bands allocates the row under a lock once its first chunk fits. If another worker
        // failed while it waited for that lock, it used to allocate the row and write the chunk anyway. Here the test holds
        // the lock until the band waits for it, sets the failure flag, and releases it: the band must allocate nothing.
        final int columns = 4096;

        for (final Method band : bands()) {
            final String label = labelOf(band);
            // Warm up the reflective call, so that the band blocks on nothing but the row's lock.
            new BandCall(band, columns, 1, 0, columns, false).run();

            final BandCall call = new BandCall(band, columns, 1, 0, columns / 2, false);
            final Throwable[] thrown = new Throwable[1];
            final Thread worker = new Thread(() -> {
                try {
                    call.run();
                } catch (final Throwable e) {
                    thrown[0] = e;
                }
            }, "band " + label);

            synchronized (call.result) {
                worker.start();
                final long deadline = System.nanoTime() + 10_000_000_000L;

                while (worker.getState() != Thread.State.BLOCKED) {
                    assertTrue(worker.isAlive() && System.nanoTime() < deadline,
                            label + ": the band never waited for the row's lock (" + worker.getState() + ")");
                    Thread.onSpinWait();
                }

                call.failed.set(true);
            }

            worker.join(10_000);
            assertNull(thrown[0], label);
            assertNull(Array.get(call.result, 0), label + ": allocated its row after another worker had failed");
        }
    }

    @Test
    void aRowOfZeroLeftValuesLeavesTheScratchUntouched() throws ReflectiveOperationException {
        // The product's cells are the same whether or not a kernel skips a row of zero left values, so check the skip itself:
        // a skipped row neither clears nor fills the scratch, while a row with a non-zero left value does.
        final int columns = 4096;

        for (final Method band : bands()) {
            if (!skipsZeroRows(band)) {
                continue;
            }

            final String label = labelOf(band);
            final BandCall zero = new BandCall(band, columns, 0, 0, columns, false);
            Arrays.fill((long[]) zero.scratch, 7L);
            final Object zeroRow = zero.run();

            assertNotNull(zeroRow, label);

            for (int j = 0; j < columns; j++) {
                assertEquals(0L, cell(zeroRow, j), label + " at " + j);
            }

            for (final long value : (long[]) zero.scratch) {
                assertEquals(7L, value, label + ": the scratch was used for a row of zero left values");
            }

            final BandCall nonZero = new BandCall(band, columns, 1, 0, columns, false);
            Arrays.fill((long[]) nonZero.scratch, 7L);
            nonZero.run();
            assertTrue(Arrays.stream((long[]) nonZero.scratch).anyMatch(value -> value != 7L), label + ": a non-zero row must use the scratch");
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
        // would allocate the whole result on the workers; other threads of the JVM may allocate meanwhile too (a few
        // hundred KB were seen), so the check is against half of the result, far above that and far below a parallel run.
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
            assertTrue(shortAllocated[1] < (long) rows * columns * Short.BYTES / 2, "short: the workers allocated " + shortAllocated[1] + " bytes");
            assertTrue(byteAllocated[1] < (long) rows * columns / 2, "byte: the workers allocated " + byteAllocated[1] + " bytes");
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

    @Test
    void outerProductsCountTheirNonZeroLeftValuesOnlyUnderAutoAndOnlyUpToTheThreshold() {
        // Every mode used to count all the non-zero left values before deciding, so a sequential product that overflowed in
        // its first row of 2,000,000 still scanned them all (2.6-2.9 ms instead of 0.2-0.3). Only AUTO counts now, and only a
        // bounded sample.
        final IntMatrix left = IntMatrix.wrap(new int[100_000][1]);
        final AtomicInteger tests = new AtomicInteger();
        final boolean parallel = Matrices.IS_PARALLEL_STREAM_SUPPORTED;

        for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
            tests.set(0);
            final boolean decision = under(mode, () -> Matrices.shouldRunOuterProductInParallel(left, 4, i -> {
                tests.incrementAndGet();
                return true;
            }));
            assertEquals(mode == ParallelMode.FORCE_ON && parallel, decision, mode.toString());
            assertEquals(0, tests.get(), mode + " must not count");
        }

        // AUTO: 4 result columns reach the threshold after ceil(8192 / 4) = 2048 non-zero left values, and the count stops.
        final int needed = (Matrices.MIN_COUNT_FOR_PARALLEL - 1) / 4 + 1;
        tests.set(0);
        assertEquals(parallel, (boolean) under(ParallelMode.AUTO, () -> Matrices.shouldRunOuterProductInParallel(left, 4, i -> {
            tests.incrementAndGet();
            return true;
        })));
        assertEquals(parallel ? needed : 0, tests.get());

        // AUTO counts only a sample of the leading rows, four times the threshold (and at least 1,024), and extrapolates it:
        // a sample one value short of the threshold, in a column of 100,000 rows, extrapolates to about 12 times it.
        final int sample = Math.max(1024, 4 * needed);
        tests.set(0);
        assertEquals(parallel, (boolean) under(ParallelMode.AUTO, () -> Matrices.shouldRunOuterProductInParallel(left, 4, i -> {
            tests.incrementAndGet();
            return i < needed - 1;
        })));
        assertEquals(parallel ? sample : 0, tests.get());

        // A column that is zero but for its first row stays sequential after the sample, however many rows follow: the
        // reviewer's 2,000,000 x 1 product that overflows in row 0.
        final IntMatrix tall = IntMatrix.wrap(new int[2_000_000][1]);
        tests.set(0);
        assertFalse(under(ParallelMode.AUTO, () -> Matrices.shouldRunOuterProductInParallel(tall, 1, i -> {
            tests.incrementAndGet();
            return i == 0;
        })));
        assertEquals(parallel ? Math.max(1024, 4 * Matrices.MIN_COUNT_FOR_PARALLEL) : 0, tests.get());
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
