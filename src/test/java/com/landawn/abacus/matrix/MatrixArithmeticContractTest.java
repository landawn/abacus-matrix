package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class MatrixArithmeticContractTest extends MatrixTestSupport {

    @ParameterizedTest
    @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
    void widenedSubtractionKeepsDifferencesOutsideTheInputType(final ParallelMode mode) {
        Matrices.runWithParallelMode(mode, () -> {
            final var bytes = ByteMatrix.wrap(new byte[][] { { Byte.MIN_VALUE, Byte.MAX_VALUE }, { 3, 7 } });
            final var byteRight = ByteMatrix.wrap(new byte[][] { { Byte.MAX_VALUE, Byte.MIN_VALUE }, { 4, 7 } });
            assertEquals(IntMatrix.wrap(new int[][] { { -255, 255 }, { -1, 0 } }), bytes.subtractWidened(byteRight));

            final var shorts = ShortMatrix.wrap(new short[][] { { Short.MIN_VALUE, Short.MAX_VALUE }, { 3, 7 } });
            final var shortRight = ShortMatrix.wrap(new short[][] { { Short.MAX_VALUE, Short.MIN_VALUE }, { 4, 7 } });
            assertEquals(IntMatrix.wrap(new int[][] { { -65535, 65535 }, { -1, 0 } }), shorts.subtractWidened(shortRight));

            final var ints = IntMatrix.wrap(new int[][] { { Integer.MIN_VALUE, Integer.MAX_VALUE }, { 3, 7 } });
            final var intRight = IntMatrix.wrap(new int[][] { { Integer.MAX_VALUE, Integer.MIN_VALUE }, { 4, 7 } });
            assertEquals(LongMatrix.wrap(new long[][] { { -4294967295L, 4294967295L }, { -1, 0 } }), ints.subtractWidened(intRight));
        });
    }

    @Test
    void arithmeticOnEmptyMatricesKeepsShapeAndResultType() {
        final var emptyBytes = ByteMatrix.empty();
        assertEquals(emptyBytes, emptyBytes.add(emptyBytes));
        assertEquals(IntMatrix.empty(), emptyBytes.addWidened(emptyBytes));
        assertEquals(IntMatrix.empty(), emptyBytes.subtractWidened(emptyBytes));

        final var emptyChars = CharMatrix.empty();
        final var zeroWidthChars = emptyChars.resize(2, 0);
        assertEquals(IntMatrix.empty(), emptyChars.subtractWidened(emptyChars));
        assertEquals(IntMatrix.empty().resize(2, 0), zeroWidthChars.addWidened(zeroWidthChars));

        final var emptyShorts = ShortMatrix.empty();
        assertEquals(emptyShorts, emptyShorts.matrixMultiplyExact(emptyShorts));

        final var emptyInts = IntMatrix.empty();
        final var otherEmptyInts = new IntMatrix(new int[0][0]);
        assertEquals(emptyInts, emptyInts.add(emptyInts));
        assertEquals(emptyInts, emptyInts.addExact(emptyInts));
        assertEquals(emptyInts, emptyInts.subtract(otherEmptyInts));
        assertEquals(emptyInts, emptyInts.subtractExact(otherEmptyInts));
        assertEquals(LongMatrix.empty(), emptyInts.addWidened(emptyInts));
        assertEquals(LongMatrix.empty(), emptyInts.subtractWidened(otherEmptyInts));
        final var wideInts = emptyInts.resize(0, 3);
        assertEquals(wideInts, wideInts.add(wideInts));
        assertEquals(wideInts, wideInts.addExact(wideInts));
        assertEquals(wideInts, wideInts.subtract(wideInts.copy()));
        assertEquals(wideInts, wideInts.subtractExact(wideInts.copy()));
        assertEquals(LongMatrix.empty().resize(0, 3), wideInts.addWidened(wideInts));
        assertEquals(LongMatrix.empty().resize(0, 3), wideInts.subtractWidened(wideInts.copy()));

        final var emptyLongs = LongMatrix.empty();
        assertEquals(emptyLongs, emptyLongs.add(emptyLongs));
        assertEquals(emptyLongs, emptyLongs.subtract(emptyLongs));
        assertEquals(emptyLongs, emptyLongs.subtractExact(emptyLongs));
        final var wideLongs = emptyLongs.resize(0, 3);
        assertEquals(wideLongs, wideLongs.add(wideLongs));

        final var emptyFloats = FloatMatrix.empty();
        final var tallFloats = emptyFloats.resize(3, 0);
        assertEquals(emptyFloats, emptyFloats.add(emptyFloats));
        assertEquals(emptyFloats, emptyFloats.subtract(emptyFloats));
        assertEquals(tallFloats, tallFloats.add(tallFloats));
        assertEquals(tallFloats, tallFloats.subtract(tallFloats));

        final var emptyDoubles = DoubleMatrix.empty();
        final var tallDoubles = emptyDoubles.resize(3, 0);
        assertEquals(emptyDoubles, emptyDoubles.add(emptyDoubles));
        assertEquals(emptyDoubles, emptyDoubles.subtract(emptyDoubles));
        assertEquals(tallDoubles, tallDoubles.add(tallDoubles));
        assertEquals(tallDoubles, tallDoubles.subtract(tallDoubles));
    }

    @Test
    void charProductsKeepDegenerateDimensions() {
        final var empty = CharMatrix.empty();
        final var wide = empty.resize(0, 3);
        final var tall = empty.resize(2, 0);
        assertEquals(wide, empty.matrixMultiplyExact(wide));
        assertEquals(empty.resize(2, 3), tall.matrixMultiplyExact(wide));
        assertEquals(LongMatrix.empty().resize(0, 3), empty.matrixMultiplyWidened(wide));
        assertEquals(LongMatrix.empty().resize(2, 3), tall.matrixMultiplyWidened(wide));
    }

    @Test
    void wideCharProductsIgnoreZeroFactorsAcrossColumnTiles() {
        final int columns = 8193;
        final char[][] rightRows = new char[2][columns];
        Arrays.fill(rightRows[0], (char) 40000);
        Arrays.fill(rightRows[1], (char) 30000);
        final var left = CharMatrix.wrap(new char[][] { { 0, 3 }, { 2, 0 } });
        final var right = CharMatrix.wrap(rightRows);
        final var narrow = left.matrixMultiply(right);
        final var wide = left.matrixMultiplyWidened(right);

        final char[][] expectedNarrow = new char[2][columns];
        Arrays.fill(expectedNarrow[0], (char) 90000);
        Arrays.fill(expectedNarrow[1], (char) 80000);
        assertEquals(CharMatrix.wrap(expectedNarrow), narrow);

        final long[][] expectedWide = new long[2][columns];
        Arrays.fill(expectedWide[0], 90000);
        Arrays.fill(expectedWide[1], 80000);
        assertEquals(LongMatrix.wrap(expectedWide), wide);
    }

    @Test
    void longExactVectorProductsWithAZeroOperandProduceIndependentZeroRows() {
        final var zeroRows = LongMatrix.empty().resize(2, 2);
        final var zeroColumn = LongMatrix.empty().resize(2, 1);
        final var extreme = LongMatrix.wrap(new long[][] { { Long.MIN_VALUE, Long.MAX_VALUE }, { Long.MAX_VALUE, Long.MIN_VALUE } });
        final var extremeColumn = LongMatrix.wrap(new long[][] { { Long.MIN_VALUE }, { Long.MAX_VALUE } });
        final var fromZeroRows = zeroRows.matrixMultiplyExact(extremeColumn);
        final var fromZeroColumn = extreme.matrixMultiplyExact(zeroColumn);
        assertEquals(zeroColumn, fromZeroRows);
        assertEquals(zeroColumn, fromZeroColumn);
        fromZeroRows.set(0, 0, 3);
        fromZeroColumn.set(0, 0, 4);
        assertEquals(0, fromZeroRows.get(1, 0));
        assertEquals(0, fromZeroColumn.get(1, 0));
    }

    @Test
    void exactIntProductReportsNarrowingOverflowAfterAllCellsFitInLongs() {
        final int min = Integer.MIN_VALUE;
        final var left = IntMatrix.wrap(new int[][] { { min, min } });
        final var right = IntMatrix.wrap(new int[][] { { min, 0 }, { 0, min } });
        assertEquals(LongMatrix.wrap(new long[][] { { 1L << 62, 1L << 62 } }), left.matrixMultiplyWidenedExact(right));
        assertEquals("integer overflow", assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right)).getMessage());
    }
}
