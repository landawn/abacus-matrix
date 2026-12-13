package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class PrimitiveArithmeticRowsTest extends MatrixTestSupport {
    @ParameterizedTest
    @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
    void eachBandKeepsWrappingAndWidenedSumsAndDifferences(final ParallelMode mode) {
        Matrices.setParallelMode(mode);
        final Random random = new Random(423);
        // Full rows, a shared single row, and a split that crosses multiple rows.
        for (final int[] shape : new int[][] { { 4097, 1 }, { 1, 8193 }, { 3, 800 } }) {
            final int height = shape[0];
            final int width = shape[1];
            final ByteMatrix bytes = ByteMatrix.random(height, width, random);
            final ByteMatrix otherBytes = ByteMatrix.random(height, width, random);
            final ShortMatrix shorts = ShortMatrix.random(height, width, random);
            final ShortMatrix otherShorts = ShortMatrix.random(height, width, random);
            final CharMatrix chars = CharMatrix.random(height, width, random);
            final CharMatrix otherChars = CharMatrix.random(height, width, random);
            final IntMatrix ints = IntMatrix.random(height, width, random);
            final IntMatrix otherInts = IntMatrix.random(height, width, random);
            final LongMatrix longs = LongMatrix.random(height, width, random);
            final LongMatrix otherLongs = LongMatrix.random(height, width, random);

            final ByteMatrix byteSum = bytes.add(otherBytes);
            final ByteMatrix byteDiff = bytes.subtract(otherBytes);
            final IntMatrix byteSumWide = bytes.addWidened(otherBytes);
            final IntMatrix byteDiffWide = bytes.subtractWidened(otherBytes);
            final ShortMatrix shortSum = shorts.add(otherShorts);
            final ShortMatrix shortDiff = shorts.subtract(otherShorts);
            final IntMatrix shortSumWide = shorts.addWidened(otherShorts);
            final IntMatrix shortDiffWide = shorts.subtractWidened(otherShorts);
            final CharMatrix charSum = chars.add(otherChars);
            final CharMatrix charDiff = chars.subtract(otherChars);
            final IntMatrix charSumWide = chars.addWidened(otherChars);
            final IntMatrix charDiffWide = chars.subtractWidened(otherChars);
            final IntMatrix intSum = ints.add(otherInts);
            final IntMatrix intDiff = ints.subtract(otherInts);
            final LongMatrix intSumWide = ints.addWidened(otherInts);
            final LongMatrix intDiffWide = ints.subtractWidened(otherInts);
            final LongMatrix longSum = longs.add(otherLongs);
            final LongMatrix longDiff = longs.subtract(otherLongs);

            for (int i = 0; i < height; i++) {
                for (int j = 0; j < width; j++) {
                    final int a = bytes.get(i, j);
                    final int b = otherBytes.get(i, j);
                    assertEquals((byte) (a + b), byteSum.get(i, j));
                    assertEquals((byte) (a - b), byteDiff.get(i, j));
                    assertEquals(a + b, byteSumWide.get(i, j));
                    assertEquals(a - b, byteDiffWide.get(i, j));

                    final int c = shorts.get(i, j);
                    final int d = otherShorts.get(i, j);
                    assertEquals((short) (c + d), shortSum.get(i, j));
                    assertEquals((short) (c - d), shortDiff.get(i, j));
                    assertEquals(c + d, shortSumWide.get(i, j));
                    assertEquals(c - d, shortDiffWide.get(i, j));

                    final int e = chars.get(i, j);
                    final int f = otherChars.get(i, j);
                    assertEquals((char) (e + f), charSum.get(i, j));
                    assertEquals((char) (e - f), charDiff.get(i, j));
                    assertEquals(e + f, charSumWide.get(i, j));
                    assertEquals(e - f, charDiffWide.get(i, j));

                    final int x = ints.get(i, j);
                    final int y = otherInts.get(i, j);
                    assertEquals(x + y, intSum.get(i, j));
                    assertEquals(x - y, intDiff.get(i, j));
                    assertEquals((long) x + y, intSumWide.get(i, j));
                    assertEquals((long) x - y, intDiffWide.get(i, j));
                    assertEquals(longs.get(i, j) + otherLongs.get(i, j), longSum.get(i, j));
                    assertEquals(longs.get(i, j) - otherLongs.get(i, j), longDiff.get(i, j));
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
    void selfSubtractionStillEvaluatesNonFiniteOperands(final ParallelMode mode) {
        Matrices.setParallelMode(mode);
        final FloatMatrix floats = FloatMatrix.wrap(new float[] { Float.NaN, Float.POSITIVE_INFINITY, -0.0f, -1 }).repeatMatrix(1, 1025);
        final DoubleMatrix doubles = floats.toDoubleMatrix();
        final FloatMatrix floatSum = floats.add(floats);
        final FloatMatrix floatDiff = floats.subtract(floats);
        final DoubleMatrix doubleSum = doubles.add(doubles);
        final DoubleMatrix doubleDiff = doubles.subtract(doubles);
        assertNotSame(floats.rowView(0), floatDiff.rowView(0));
        assertNotSame(doubles.rowView(0), doubleDiff.rowView(0));
        for (int j = 0; j < floats.columnCount(); j++) {
            final float value = floats.get(0, j);
            assertEquals(value + value, floatSum.get(0, j));
            assertEquals(value - value, floatDiff.get(0, j));
            assertEquals((double) value + value, doubleSum.get(0, j));
            assertEquals((double) value - value, doubleDiff.get(0, j));
        }
    }

    @Test
    void subtractingUnsignedCharactersFromThemselvesProducesIndependentZeroRows() {
        final CharMatrix input = CharMatrix.wrap(new char[] { 0, Character.MAX_VALUE }, new char[] { 1, Character.MIN_SURROGATE });
        final CharMatrix exact = input.subtractExact(input);
        final IntMatrix widened = input.subtractWidened(input);
        assertEquals(CharMatrix.wrap(new char[2][2]), exact);
        assertEquals(IntMatrix.wrap(new int[2][2]), widened);
        exact.set(0, 1, 'a');
        widened.set(0, 1, -1);
        assertEquals(Character.MAX_VALUE, input.get(0, 1));
        assertEquals(0, exact.get(1, 1));
        assertEquals(0, widened.get(1, 1));
    }

    @Test
    void tallEmptyResultsHaveIndependentRowsOfTheRequestedType() {
        final IntMatrix ints = IntMatrix.empty().resize(4097, 0);
        final ByteMatrix bytes = ByteMatrix.empty().resize(4097, 0);
        final CharMatrix chars = CharMatrix.empty().resize(4097, 0);
        final ShortMatrix shorts = ShortMatrix.empty().resize(4097, 0);
        final BooleanMatrix booleans = BooleanMatrix.empty().resize(4097, 0);
        final var seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (final AbstractMatrix<?, ?, ?, ?, ?> result : List.of(bytes.subtract(bytes), ints.subtract(ints), shorts.subtract(shorts), chars.subtract(chars),
                chars.subtractExact(chars), chars.subtractWidened(chars), booleans.xor(booleans), ints.toLongMatrix(), ints.toFloatMatrix(),
                ints.toDoubleMatrix())) {
            assertEquals(4097, result.rowCount());
            assertEquals(0, result.columnCount());
            for (int i = 0; i < result.rowCount(); i++) {
                final Object row = result.rowView(i);
                assertSame(result.elementType().arrayType(), row.getClass());
                assertEquals(0, java.lang.reflect.Array.getLength(row));
                assertTrue(seen.add(row));
            }
        }
    }
}
