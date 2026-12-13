package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

class PrimitiveOuterProductTest extends MatrixTestSupport {
    @Test
    void signedProductsAcceptBothLimitsAndDetectReversedExtrema() {
        final ByteMatrix bytes = ByteMatrix.wrap(new byte[] { 0 }, new byte[] { -1 }, new byte[] { 1 });
        final ShortMatrix shorts = ShortMatrix.wrap(new short[] { 0 }, new short[] { -1 }, new short[] { 1 });
        final ByteMatrix byteBounds = ByteMatrix.wrap(new byte[] { Byte.MAX_VALUE, Byte.MIN_VALUE });
        final ShortMatrix shortBounds = ShortMatrix.wrap(new short[] { Short.MAX_VALUE, Short.MIN_VALUE });

        for (final ParallelMode mode : ParallelMode.values()) {
            Matrices.runWithParallelMode(mode, () -> {
                assertEquals(byteBounds, ByteMatrix.wrap(new byte[] { 1 }).matrixMultiplyExact(byteBounds));
                assertEquals(shortBounds, ShortMatrix.wrap(new short[] { 1 }).matrixMultiplyExact(shortBounds));
                assertOverflow("byte overflow: 128", () -> bytes.matrixMultiplyExact(byteBounds));
                assertOverflow("short overflow: 32768", () -> shorts.matrixMultiplyExact(shortBounds));
                assertOverflow("byte overflow: -130", () -> ByteMatrix.wrap(new byte[] { -2 }).matrixMultiplyExact(ByteMatrix.wrap(new byte[] { 65 })));
                assertOverflow("short overflow: -32770",
                        () -> ShortMatrix.wrap(new short[] { -2 }).matrixMultiplyExact(ShortMatrix.wrap(new short[] { 16385 })));
            });
        }
    }

    @Test
    void diagnosticsIdentifyFirstOverflowEvenWhenItIsNotAnExtremum() {
        final ByteMatrix bytes = ByteMatrix.wrap(new byte[] { 1 }, new byte[] { 2 }, new byte[] { -4 });
        final ShortMatrix shorts = ShortMatrix.wrap(new short[] { 1 }, new short[] { 2 }, new short[] { -4 });
        final CharMatrix chars = CharMatrix.wrap(new char[] { 1 }, new char[] { 2 }, new char[] { 4 });

        for (final ParallelMode mode : ParallelMode.values()) {
            Matrices.runWithParallelMode(mode, () -> {
                assertOverflow("byte overflow: 130", () -> bytes.matrixMultiplyExact(ByteMatrix.wrap(new byte[] { 1, 65, 100, -100 })));
                assertOverflow("short overflow: 40000", () -> shorts.matrixMultiplyExact(ShortMatrix.wrap(new short[] { 1, 20000, 30000, -30000 })));
                assertOverflow("char overflow: 80000", () -> chars.matrixMultiplyExact(CharMatrix.wrap(new char[] { 1, 40000, 50000 })));
            });
        }
    }

    @Test
    void automaticCharProductPreservesZeroRowsAndWrapsUnsignedOverflow() {
        final CharMatrix factors = CharMatrix.wrap(new char[] { 0 }, new char[] { 2 });
        final char[] row = new char[Matrices.MIN_COUNT_FOR_PARALLEL];
        row[0] = Character.MAX_VALUE;
        row[row.length - 1] = 3;
        Matrices.runWithParallelMode(ParallelMode.AUTO, () -> {
            // Sampling visits the zero row before finding enough work in the second row.
            final CharMatrix product = factors.matrixMultiply(CharMatrix.wrap(row));
            assertEquals(0, product.get(0, 0));
            assertEquals(0, product.get(0, row.length - 1));
            assertEquals(Character.MAX_VALUE - 1, product.get(1, 0));
            assertEquals(6, product.get(1, row.length - 1));
        });
    }

    @Test
    void unsignedProductsUseMoreThanThirtyTwoSignedBits() {
        final CharMatrix maximum = CharMatrix.wrap(new char[] { Character.MAX_VALUE });
        assertEquals(maximum, CharMatrix.wrap(new char[] { 1 }).matrixMultiplyExact(maximum));
        assertOverflow("char overflow: 4294836225", () -> maximum.matrixMultiplyExact(maximum));
    }

    @Test
    void overflowInLastCellDoesNotAllocateEarlierResultRows() {
        final int rows = 256;
        final int columns = 16384;
        final ByteMatrix bytes = ByteMatrix.wrap(new byte[rows][1]);
        final ByteMatrix byteRow = ByteMatrix.wrap(new byte[columns]);
        bytes.set(rows - 1, 0, (byte) 2);
        byteRow.set(0, columns - 1, Byte.MAX_VALUE);
        final ShortMatrix shorts = ShortMatrix.wrap(new short[rows][1]);
        final ShortMatrix shortRow = ShortMatrix.wrap(new short[columns]);
        shorts.set(rows - 1, 0, (short) 2);
        shortRow.set(0, columns - 1, Short.MAX_VALUE);
        final CharMatrix chars = CharMatrix.wrap(new char[rows][1]);
        final CharMatrix charRow = CharMatrix.wrap(new char[columns]);
        chars.set(rows - 1, 0, (char) 2);
        charRow.set(0, columns - 1, Character.MAX_VALUE);

        for (final ParallelMode mode : ParallelMode.values()) {
            Matrices.runWithParallelMode(mode, () -> {
                final Runnable check = () -> {
                    assertOverflow("byte overflow: 254", () -> bytes.matrixMultiplyExact(byteRow));
                    assertOverflow("short overflow: 65534", () -> shorts.matrixMultiplyExact(shortRow));
                    assertOverflow("char overflow: 131070", () -> chars.matrixMultiplyExact(charRow));
                };
                check.run(); // Exclude class loading from the measurement.
                final long[] allocated = allocatedBy(check);

                if (allocated != null) {
                    // Even the smallest full result would use 4 MiB.
                    assertTrue(allocated[0] < 1 << 20, () -> "Allocated " + allocated[0] + " bytes in " + mode);
                }
            });
        }
    }

    private static void assertOverflow(final String message, final Executable multiply) {
        assertEquals(message, assertThrows(ArithmeticException.class, multiply).getMessage());
    }
}
