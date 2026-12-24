package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class PrimitiveProductScratchTest extends MatrixTestSupport {
    @ParameterizedTest
    @EnumSource(ParallelMode.class)
    void pairedDotProductsRetainWrappingAndWidenedArithmetic(final ParallelMode mode) {
        Matrices.setParallelMode(mode);
        final Random rng = new Random(91563);
        final int length = 4099;
        final ByteMatrix bytes = ByteMatrix.random(2, length, rng);
        final ByteMatrix byteColumn = ByteMatrix.random(length, 1, rng);
        final ShortMatrix shorts = ShortMatrix.random(2, length, rng);
        final ShortMatrix shortColumn = ShortMatrix.random(length, 1, rng);
        final CharMatrix chars = CharMatrix.random(2, length, rng);
        final CharMatrix charColumn = CharMatrix.random(length, 1, rng);
        final IntMatrix ints = IntMatrix.random(2, length, rng);
        final IntMatrix intColumn = IntMatrix.random(length, 1, rng);
        final LongMatrix longs = LongMatrix.random(2, length, rng);
        final LongMatrix longColumn = LongMatrix.random(length, 1, rng);

        final LongMatrix wideBytes = bytes.matrixMultiplyWidened(byteColumn);
        final LongMatrix wideShorts = shorts.matrixMultiplyWidened(shortColumn);
        final LongMatrix wideChars = chars.matrixMultiplyWidened(charColumn);
        final LongMatrix wideInts = ints.matrixMultiplyWidened(intColumn);
        final ByteMatrix byteResult = bytes.matrixMultiply(byteColumn);
        final ShortMatrix shortResult = shorts.matrixMultiply(shortColumn);
        final CharMatrix charResult = chars.matrixMultiply(charColumn);
        final IntMatrix intResult = ints.matrixMultiply(intColumn);
        final LongMatrix longResult = longs.matrixMultiply(longColumn);
        for (int i = 0; i < 2; i++) {
            long b = 0, s = 0, c = 0, x = 0, y = 0;
            for (int k = 0; k < length; k++) {
                b += (long) bytes.get(i, k) * byteColumn.get(k, 0);
                s += (long) shorts.get(i, k) * shortColumn.get(k, 0);
                c += (long) chars.get(i, k) * charColumn.get(k, 0);
                x += (long) ints.get(i, k) * intColumn.get(k, 0);
                y += longs.get(i, k) * longColumn.get(k, 0);
            }
            assertEquals(b, wideBytes.get(i, 0));
            assertEquals(s, wideShorts.get(i, 0));
            assertEquals(c, wideChars.get(i, 0));
            assertEquals(x, wideInts.get(i, 0));
            assertEquals((byte) b, byteResult.get(i, 0));
            assertEquals((short) s, shortResult.get(i, 0));
            assertEquals((char) c, charResult.get(i, 0));
            assertEquals((int) x, intResult.get(i, 0));
            assertEquals(y, longResult.get(i, 0));
        }
    }

    @Test
    void sequentialPairsAvoidPackingAColumn() {
        final int length = 65537;
        final IntMatrix left = IntMatrix.empty().resize(2, length);
        final IntMatrix column = IntMatrix.empty().resize(length, 1);
        left.set(0, length - 1, Integer.MAX_VALUE);
        left.set(1, length - 1, Integer.MIN_VALUE);
        column.set(length - 1, 0, 2);
        final LongMatrix longLeft = left.toLongMatrix();
        final LongMatrix longColumn = column.toLongMatrix();
        final Runnable check = () -> {
            assertEquals(-2, left.matrixMultiply(column).get(0, 0));
            assertEquals(2L * Integer.MAX_VALUE, left.matrixMultiplyWidened(column).get(0, 0));
            assertEquals(2L * Integer.MIN_VALUE, longLeft.matrixMultiply(longColumn).get(1, 0));
        };
        check.run();
        final long[] allocated = allocatedBy(check);
        if (allocated != null) {
            // Even one packed int column would need 256 KiB.
            assertTrue(allocated[0] < 64 * 1024, () -> "Allocated " + allocated[0] + " bytes");
        }
    }

    @ParameterizedTest
    @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
    void exactLongBandsReadTheCorrectOffsetsAndCheckThePartialTail(final ParallelMode mode) {
        Matrices.setParallelMode(mode);
        final int width = Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH + 3;
        // Force the 128-bit and 160-bit paths. Large intermediate products cancel separately at every column.
        for (final long p : new long[] { 1L << 35, Long.MAX_VALUE }) {
            final LongMatrix left = LongMatrix.wrap(new long[] { p, -p, 1 }, new long[] { -p, p, -1 });
            final LongMatrix right = LongMatrix.empty().resize(3, width);
            for (int j = 0; j < width; j++) {
                right.set(0, j, p - j);
                right.set(1, j, p - j);
                right.set(2, j, j - 32);
            }
            final LongMatrix result = left.matrixMultiplyExact(right);
            for (int j = 0; j < width; j++) {
                assertEquals(j - 32, result.get(0, j));
                assertEquals(32 - j, result.get(1, j));
            }
            right.set(1, width - 1, 0);
            assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right));
        }
    }

    @Test
    void threeTrailingColumnsDoNotAllocateAnotherFullChunk() {
        final int chunk = Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH;
        final int width = chunk + 3;
        final int p = Integer.MAX_VALUE;
        final IntMatrix left = IntMatrix.wrap(new int[] { p, p, -p, -p }, new int[] { -p, -p, p, p });
        final IntMatrix right = IntMatrix.empty().resize(4, width, p);
        right.set(3, width - 1, p - 1);
        final LongMatrix wideLeft = left.toLongMatrix();
        final LongMatrix wideRight = right.toLongMatrix();
        final Runnable check = () -> {
            assertEquals(p, left.matrixMultiplyExact(right).get(0, width - 1));
            assertEquals(-p, wideLeft.matrixMultiplyExact(wideRight).get(1, width - 1));
        };
        check.run();
        final long[] allocated = allocatedBy(check);
        if (allocated != null) {
            // Allow for both outputs, the int sums and carries, the two long words and object headers.
            final long output = 2L * width * (Integer.BYTES + Long.BYTES);
            final long accumulators = (long) chunk * (Integer.BYTES + 3 * Long.BYTES);
            assertTrue(allocated[0] < output + accumulators + 32 * 1024, () -> "Allocated " + allocated[0] + " bytes");
        }
    }
}
