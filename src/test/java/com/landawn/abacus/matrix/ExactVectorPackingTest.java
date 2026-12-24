package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Regression tests for the temporary storage used by exact products with one result column. */
class ExactVectorPackingTest extends MatrixTestSupport {

    // Keep the expected limit independent of the implementation so raising it cannot mask a regression.
    private static final int PACK_BYTES = 256 * 1024;

    /** A full copy would allocate at least 256 KiB. Allow for scheduling and exception objects on either path. */
    private static void checkDirectReads(final Runnable check) {
        for (final ParallelMode mode : ParallelMode.values()) {
            Matrices.setParallelMode(mode);
            check.run(); // Initialize the workers and load the classes before measuring.
            final long[] allocated = allocatedBy(check);
            if (allocated != null) {
                assertTrue(allocated[0] < PACK_BYTES, mode + " allocated " + allocated[0] + " bytes");
            }
        }
    }

    @Test
    void longByteColumnIsReadDirectly() {
        final int last = PACK_BYTES / Byte.BYTES;
        final ByteMatrix left = ByteMatrix.empty().resize(16, last + 1);
        final ByteMatrix right = ByteMatrix.empty().resize(last + 1, 1);
        left.set(15, last, (byte) -64);
        right.set(last, 0, (byte) 2);
        checkDirectReads(() -> assertEquals(Byte.MIN_VALUE, left.matrixMultiplyExact(right).get(15, 0)));

        left.set(15, last, (byte) 64);
        checkDirectReads(() -> assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right)));
    }

    @Test
    void longShortColumnIsReadDirectly() {
        final int last = PACK_BYTES / Short.BYTES;
        final ShortMatrix left = ShortMatrix.empty().resize(16, last + 1);
        final ShortMatrix right = ShortMatrix.empty().resize(last + 1, 1);
        left.set(15, last, (short) -16384);
        right.set(last, 0, (short) 2);
        checkDirectReads(() -> assertEquals(Short.MIN_VALUE, left.matrixMultiplyExact(right).get(15, 0)));

        left.set(15, last, (short) 16384);
        checkDirectReads(() -> assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right)));
    }

    @Test
    void longCharColumnIsReadDirectly() {
        final int last = PACK_BYTES / Character.BYTES;
        final CharMatrix left = CharMatrix.empty().resize(16, last + 1);
        final CharMatrix right = CharMatrix.empty().resize(last + 1, 1);
        left.set(15, last, Character.MAX_VALUE);
        right.set(last, 0, (char) 1);
        checkDirectReads(() -> assertEquals(Character.MAX_VALUE, left.matrixMultiplyExact(right).get(15, 0)));

        right.set(last, 0, (char) 2);
        checkDirectReads(() -> assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right)));
    }

    @Test
    void twoIntRowsNeedNoPackedColumnEvenWhenTheSumMayExceedLong() {
        final int last = PACK_BYTES / Integer.BYTES - 1;
        final IntMatrix left = IntMatrix.empty().resize(2, last + 1);
        final IntMatrix right = IntMatrix.empty().resize(last + 1, 1);
        // The largest factors are in different positions. Their magnitudes require the checked accumulator.
        left.set(0, last, Integer.MIN_VALUE);
        right.set(0, 0, Integer.MIN_VALUE);
        right.set(last, 0, 1);
        checkDirectReads(() -> assertEquals(Integer.MIN_VALUE, left.matrixMultiplyExact(right).get(0, 0)));
        checkDirectReads(() -> assertEquals(Integer.MIN_VALUE, left.matrixMultiplyWidenedExact(right).get(0, 0)));

        // The first completed sum is now 2^63.
        left.set(0, 0, Integer.MIN_VALUE);
        right.set(last, 0, Integer.MIN_VALUE);
        checkDirectReads(() -> assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right)).getMessage()));
        checkDirectReads(
                () -> assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> left.matrixMultiplyWidenedExact(right)).getMessage()));
    }

    @Test
    void twoIntRowsCancelIndependentlyAndCheckBothLongSumsBeforeNarrowing() {
        final int min = Integer.MIN_VALUE;
        final int max = Integer.MAX_VALUE;
        // Both partial sums reach 2^63, then cancel to the opposite ends of the int range.
        final IntMatrix left = IntMatrix.wrap(new int[][] { { min, min, max, max, 2, min }, { min, min, max, max, 1, -1 } });
        final IntMatrix right = IntMatrix.wrap(new int[][] { { min }, { min }, { min }, { min }, { min }, { 1 } });
        final IntMatrix expected = IntMatrix.wrap(new int[][] { { min }, { max } });
        final IntMatrix overflow = IntMatrix.wrap(new int[][] { { -1, 0 }, { min, min } });
        final IntMatrix factors = IntMatrix.wrap(new int[][] { { min }, { min } });

        for (final ParallelMode mode : ParallelMode.values()) {
            Matrices.setParallelMode(mode);
            assertEquals(expected, left.matrixMultiplyExact(right));
            assertEquals(expected.toLongMatrix(), left.matrixMultiplyWidenedExact(right));
            // The first result exceeds only int, but the second exceeds long.
            assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> overflow.matrixMultiplyExact(factors)).getMessage());
        }
    }

    @Test
    void shortProductFitsAlongsideItsOperandsInASmallHeap() throws IOException, InterruptedException {
        // The operands fit, but there is no room for a second copy of the column in the old generation.
        final List<String> lines = ExactProductAndRenderingFixesTest.runInChildJvm(ShortProduct.class,
                List.of("-Xmx128m", "-XX:+UseSerialGC", "-Xmn4m", "-XX:ActiveProcessorCount=4"));
        assertEquals(List.of("6"), lines);
    }

    public static final class ShortProduct {
        public static void main(final String[] args) {
            final int inner = 2_070_000;
            final ShortMatrix left = ShortMatrix.empty().resize(16, inner);
            final ShortMatrix right = ShortMatrix.empty().resize(inner, 1);
            left.set(15, inner - 1, (short) 2);
            right.set(inner - 1, 0, (short) 3);
            System.out.println(left.matrixMultiplyExact(right).get(15, 0));
        }
    }
}
