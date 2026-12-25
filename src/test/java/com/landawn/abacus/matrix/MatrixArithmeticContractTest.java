package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.function.Supplier;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class MatrixArithmeticContractTest extends MatrixTestSupport {

    private static <T> T under(final ParallelMode mode, final Supplier<T> supplier) {
        return Matrices.callWithParallelMode(mode, supplier::get);
    }

    @Nested
    class ElementwiseArithmetic {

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
        void selfSubtractionFastPathsHandleMinValuesAndDegenerateShapes() {
            final ByteMatrix by = ByteMatrix.wrap(new byte[][] { { Byte.MIN_VALUE, Byte.MAX_VALUE } });
            assertEquals(ByteMatrix.wrap(new byte[][] { { 0, 0 } }), by.subtract(by));
            assertEquals(IntMatrix.wrap(new int[][] { { 0, 0 } }), by.subtractWidened(by));
            assertEquals(ByteMatrix.wrap(new byte[][] { { 0, 0 } }), by.subtractExact(by));
            assertSame(ByteMatrix.empty(), ByteMatrix.empty().subtract(ByteMatrix.empty()));

            final CharMatrix cm = CharMatrix.wrap(new char[][] { { Character.MIN_VALUE, Character.MAX_VALUE } });
            assertEquals(CharMatrix.wrap(new char[][] { { 0, 0 } }), cm.subtract(cm));

            final ShortMatrix sm = ShortMatrix.wrap(new short[][] { { Short.MIN_VALUE, Short.MAX_VALUE } });
            assertEquals(ShortMatrix.wrap(new short[][] { { 0, 0 } }), sm.subtract(sm));
            assertEquals(IntMatrix.wrap(new int[][] { { 0, 0 } }), sm.subtractWidened(sm));
            assertEquals(ShortMatrix.wrap(new short[][] { { 0, 0 } }), sm.subtractExact(sm));

            final IntMatrix im = IntMatrix.wrap(new int[][] { { Integer.MIN_VALUE, Integer.MAX_VALUE } });
            assertEquals(IntMatrix.wrap(new int[][] { { 0, 0 } }), im.subtract(im));
            assertEquals(LongMatrix.wrap(new long[][] { { 0, 0 } }), im.subtractWidened(im));
            assertEquals(IntMatrix.wrap(new int[][] { { 0, 0 } }), im.subtractExact(im));

            final LongMatrix lm = LongMatrix.wrap(new long[][] { { Long.MIN_VALUE, Long.MAX_VALUE } });
            assertEquals(LongMatrix.wrap(new long[][] { { 0, 0 } }), lm.subtract(lm));
            assertEquals(LongMatrix.wrap(new long[][] { { 0, 0 } }), lm.subtractExact(lm));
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
        void tallEmptyResultsHaveIndependentRowsOfTheRequestedType() {
            final IntMatrix ints = IntMatrix.empty().resize(4097, 0);
            final ByteMatrix bytes = ByteMatrix.empty().resize(4097, 0);
            final CharMatrix chars = CharMatrix.empty().resize(4097, 0);
            final ShortMatrix shorts = ShortMatrix.empty().resize(4097, 0);
            final BooleanMatrix booleans = BooleanMatrix.empty().resize(4097, 0);
            final var seen = Collections.newSetFromMap(new IdentityHashMap<>());
            for (final AbstractMatrix<?, ?, ?, ?, ?> result : List.of(bytes.subtract(bytes), ints.subtract(ints), shorts.subtract(shorts),
                    chars.subtract(chars), chars.subtractExact(chars), chars.subtractWidened(chars), booleans.xor(booleans), ints.toLongMatrix(),
                    ints.toFloatMatrix(), ints.toDoubleMatrix())) {
                assertEquals(4097, result.rowCount());
                assertEquals(0, result.columnCount());
                for (int i = 0; i < result.rowCount(); i++) {
                    final Object row = result.rowView(i);
                    assertSame(result.elementType().arrayType(), row.getClass());
                    assertEquals(0, Array.getLength(row));
                    assertTrue(seen.add(row));
                }
            }
        }
    }

    @Nested
    class ExactAndWidenedProducts {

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

        @Test
        void exactProductAcceptsCancellingIntermediateTerms() {
            final IntMatrix a = IntMatrix.wrap(new int[][] { { 2_000_000_000, 2_000_000_000, -2_000_000_000 } });
            final IntMatrix b = IntMatrix.wrap(new int[][] { { 1 }, { 1 }, { 1 } });
            assertEquals(2_000_000_000, a.matrixMultiplyExact(b).get(0, 0));

            final IntMatrix c = IntMatrix.wrap(new int[][] { { 100_000, 100_000 } });
            final IntMatrix d = IntMatrix.wrap(new int[][] { { 100_000 }, { -100_000 } });
            assertEquals(0, c.matrixMultiplyExact(d).get(0, 0));

            // A genuinely unrepresentable cell still throws.
            final IntMatrix big = IntMatrix.wrap(new int[][] { { 50_000, 50_000 } });
            final IntMatrix big2 = IntMatrix.wrap(new int[][] { { 50_000 }, { 50_000 } });
            assertThrows(ArithmeticException.class, () -> big.matrixMultiplyExact(big2));

            // Byte and Short already behaved this way; they must keep doing so.
            assertEquals((byte) 0,
                    ByteMatrix.wrap(new byte[][] { { 100, 100 } }).matrixMultiplyExact(ByteMatrix.wrap(new byte[][] { { 1 }, { -1 } })).get(0, 0));
            assertEquals((short) 0,
                    ShortMatrix.wrap(new short[][] { { 30_000, 30_000 } }).matrixMultiplyExact(ShortMatrix.wrap(new short[][] { { 1 }, { -1 } })).get(0, 0));
        }

        @Test
        void exactThreeRowProductsCheckCompletedSumsInRowOrder() {
            final ByteMatrix bytes = ByteMatrix.wrap(new byte[][] { { 2, 1 }, { -100, -100 }, { 0, 3 } });
            final ByteMatrix byteVector = ByteMatrix.wrap(new byte[][] { { 3 }, { -3 } });
            assertEquals(ByteMatrix.wrap(new byte[][] { { 3 }, { 0 }, { -9 } }), bytes.matrixMultiplyExact(byteVector));
            bytes.set(1, 1, (byte) 0);
            bytes.set(2, 0, (byte) 100);
            assertEquals("byte overflow: -300", assertThrows(ArithmeticException.class, () -> bytes.matrixMultiplyExact(byteVector)).getMessage());

            final ShortMatrix shorts = ShortMatrix.wrap(new short[][] { { 0, 1 }, { Short.MIN_VALUE, Short.MIN_VALUE }, { 1, 0 } });
            final ShortMatrix shortVector = ShortMatrix.wrap(new short[][] { { 100 }, { -100 } });
            assertEquals(ShortMatrix.wrap(new short[][] { { -100 }, { 0 }, { 100 } }), shorts.matrixMultiplyExact(shortVector));
            shorts.set(2, 0, Short.MAX_VALUE);
            assertThrows(ArithmeticException.class, () -> shorts.matrixMultiplyExact(shortVector));

            final CharMatrix chars = CharMatrix.wrap(new char[][] { { 1, 0 }, { 0, 2 }, { 0, 3 } });
            final CharMatrix charVector = CharMatrix.wrap(new char[][] { { Character.MAX_VALUE }, { 1 } });
            assertEquals(CharMatrix.wrap(new char[][] { { Character.MAX_VALUE }, { 2 }, { 3 } }), chars.matrixMultiplyExact(charVector));
            chars.set(2, 0, Character.MAX_VALUE);
            assertEquals("char overflow: 4294836228", assertThrows(ArithmeticException.class, () -> chars.matrixMultiplyExact(charVector)).getMessage());
        }

        @Test
        void threeRowVectorProductsRetainFullSumsAtThePackingLimit() {
            final byte[][] bytes = new byte[3][4096];
            final byte[][] byteColumn = new byte[4096][1];
            Arrays.fill(bytes[0], Byte.MIN_VALUE);
            Arrays.fill(bytes[1], Byte.MAX_VALUE);
            for (final byte[] row : byteColumn) {
                row[0] = Byte.MIN_VALUE;
            }
            assertEquals("byte overflow: 67108864",
                    assertThrows(ArithmeticException.class, () -> ByteMatrix.wrap(bytes).matrixMultiplyExact(ByteMatrix.wrap(byteColumn))).getMessage());

            final short[][] shorts = new short[3][2048];
            final short[][] shortColumn = new short[2048][1];
            Arrays.fill(shorts[2], Short.MIN_VALUE);
            for (final short[] row : shortColumn) {
                row[0] = Short.MIN_VALUE;
            }
            assertEquals("short overflow: 2199023255552",
                    assertThrows(ArithmeticException.class, () -> ShortMatrix.wrap(shorts).matrixMultiplyExact(ShortMatrix.wrap(shortColumn))).getMessage());
        }

        @Test
        void longColumnChecksTheLastRowAsWellAsTheFirst() {
            final int width = 4097;
            final ByteMatrix left = ByteMatrix.wrap(new byte[16][width]);
            final ByteMatrix right = ByteMatrix.wrap(new byte[width][1]);
            right.set(width - 1, 0, (byte) 2);
            left.set(15, width - 1, (byte) 63);
            assertEquals(126, left.matrixMultiplyExact(right).get(15, 0));
            left.set(15, width - 1, (byte) 64);
            assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right));
        }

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

    @Nested
    class OuterProductExactAndUnsigned {

        private static void assertOverflow(final String message, final Executable multiply) {
            assertEquals(message, assertThrows(ArithmeticException.class, multiply).getMessage());
        }

        @ParameterizedTest
        @EnumSource(ParallelMode.class)
        void signedOuterProductsAcceptBothLimitsAndDetectReversedExtrema(final ParallelMode mode) {
            Matrices.setParallelMode(mode);
            final ByteMatrix bytes = ByteMatrix.wrap(new byte[] { 0 }, new byte[] { -1 }, new byte[] { 1 });
            final ShortMatrix shorts = ShortMatrix.wrap(new short[] { 0 }, new short[] { -1 }, new short[] { 1 });
            final ByteMatrix byteBounds = ByteMatrix.wrap(new byte[] { Byte.MAX_VALUE, Byte.MIN_VALUE });
            final ShortMatrix shortBounds = ShortMatrix.wrap(new short[] { Short.MAX_VALUE, Short.MIN_VALUE });

            assertEquals(byteBounds, ByteMatrix.wrap(new byte[] { 1 }).matrixMultiplyExact(byteBounds));
            assertEquals(shortBounds, ShortMatrix.wrap(new short[] { 1 }).matrixMultiplyExact(shortBounds));
            assertOverflow("byte overflow: 128", () -> bytes.matrixMultiplyExact(byteBounds));
            assertOverflow("short overflow: 32768", () -> shorts.matrixMultiplyExact(shortBounds));
            assertOverflow("byte overflow: -130", () -> ByteMatrix.wrap(new byte[] { -2 }).matrixMultiplyExact(ByteMatrix.wrap(new byte[] { 65 })));
            assertOverflow("short overflow: -32770", () -> ShortMatrix.wrap(new short[] { -2 }).matrixMultiplyExact(ShortMatrix.wrap(new short[] { 16385 })));
        }

        @ParameterizedTest
        @EnumSource(ParallelMode.class)
        void outerProductDiagnosticsIdentifyFirstOverflowEvenWhenNotAnExtremum(final ParallelMode mode) {
            Matrices.setParallelMode(mode);
            final ByteMatrix bytes = ByteMatrix.wrap(new byte[] { 1 }, new byte[] { 2 }, new byte[] { -4 });
            final ShortMatrix shorts = ShortMatrix.wrap(new short[] { 1 }, new short[] { 2 }, new short[] { -4 });
            final CharMatrix chars = CharMatrix.wrap(new char[] { 1 }, new char[] { 2 }, new char[] { 4 });

            assertOverflow("byte overflow: 130", () -> bytes.matrixMultiplyExact(ByteMatrix.wrap(new byte[] { 1, 65, 100, -100 })));
            assertOverflow("short overflow: 40000", () -> shorts.matrixMultiplyExact(ShortMatrix.wrap(new short[] { 1, 20000, 30000, -30000 })));
            assertOverflow("char overflow: 80000", () -> chars.matrixMultiplyExact(CharMatrix.wrap(new char[] { 1, 40000, 50000 })));
        }

        @Test
        void automaticCharOuterProductPreservesZeroRowsAndWrapsUnsignedOverflow() {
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
        void unsignedCharOuterProductsUseMoreThanThirtyTwoSignedBits() {
            final CharMatrix maximum = CharMatrix.wrap(new char[] { Character.MAX_VALUE });
            assertEquals(maximum, CharMatrix.wrap(new char[] { 1 }).matrixMultiplyExact(maximum));
            assertOverflow("char overflow: 4294836225", () -> maximum.matrixMultiplyExact(maximum));
        }

        @ParameterizedTest
        @EnumSource(ParallelMode.class)
        void outerProductOverflowInLastCellDoesNotAllocateEarlierResultRows(final ParallelMode mode) {
            Matrices.setParallelMode(mode);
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
        }
    }

    @Nested
    class FloatingPointVectorProducts {

        @ParameterizedTest
        @ValueSource(ints = { 2048, 4096 })
        void tallBlocksReuseEvenASinglePackedChunk(final int chunkSize) {
            assertEquals(0, Matrices.floatingPointVectorPackSize(4, chunkSize + 1, chunkSize));
            assertEquals(0, Matrices.floatingPointVectorPackSize(8, chunkSize, chunkSize));
            assertEquals(0, Matrices.floatingPointVectorPackSize(31, chunkSize, chunkSize));
            assertEquals(chunkSize, Matrices.floatingPointVectorPackSize(8, chunkSize + 1, chunkSize));
            for (final int rows : new int[] { 32, 128, 2048 }) {
                assertEquals(chunkSize - 1, Matrices.floatingPointVectorPackSize(rows, chunkSize - 1, chunkSize));
                assertEquals(chunkSize, Matrices.floatingPointVectorPackSize(rows, chunkSize, chunkSize));
                assertEquals(chunkSize, Matrices.floatingPointVectorPackSize(rows, chunkSize + 1, chunkSize));
            }
        }

        @ParameterizedTest
        @EnumSource(ParallelMode.class)
        void packedAndDirectProductsUseTheSameLeftToRightArithmetic(final ParallelMode mode) {
            Matrices.setParallelMode(mode);
            final Random random = new Random(8119);
            // Exercise partial groups, long direct reads, and both sides of the double and float packing limits.
            final int[][] shapes = { { 1, 2049 }, { 2, 16 }, { 3, 8193 }, { 4, 2048 }, { 4, 8193 }, { 4, 65537 }, { 5, 2049 }, { 6, 4096 }, { 6, 4097 },
                    { 7, 8193 }, { 9, 4097 }, { 11, 8193 }, { 31, 2048 }, { 32, 2048 }, { 33, 1 },
                    // Many groups reuse a scattered right column, even when the whole column fits in one chunk.
                    { 128, 2047 }, { 129, 2048 }, { 130, 2049 }, { 128, 4095 }, { 129, 4096 }, { 130, 4097 } };

            for (final int[] shape : shapes) {
                final int rows = shape[0];
                final int width = shape[1];
                final float[][] left = new float[rows][width];
                final float[][] column = new float[width][1];
                final double[][] doubleLeft = new double[rows][width];
                final double[][] doubleColumn = new double[width][1];

                // Scatter the physical rows without changing the logical order of the values below.
                Collections.shuffle(Arrays.asList(column), random);
                Collections.shuffle(Arrays.asList(doubleColumn), random);

                for (int k = 0; k < width; k++) {
                    doubleColumn[k][0] = random.nextDouble() - 0.5;
                    column[k][0] = (float) doubleColumn[k][0];

                    for (int i = 0; i < rows; i++) {
                        doubleLeft[i][k] = random.nextDouble() - 0.5;
                        left[i][k] = (float) doubleLeft[i][k];
                    }
                }

                // An intermediate float multiplication here would overflow even though the widened result is finite.
                left[rows - 1][width - 1] = Float.MAX_VALUE;
                column[width - 1][0] = 2.0f;

                final FloatMatrix matrix = FloatMatrix.wrap(left);
                final FloatMatrix vector = FloatMatrix.wrap(column);
                final FloatMatrix product = matrix.matrixMultiply(vector);
                final DoubleMatrix widened = matrix.matrixMultiplyWidened(vector);
                final DoubleMatrix doubleProduct = DoubleMatrix.wrap(doubleLeft).matrixMultiply(DoubleMatrix.wrap(doubleColumn));

                for (int i = 0; i < rows; i++) {
                    float sum = 0;
                    double wideSum = 0;
                    double doubleSum = 0;
                    for (int k = 0; k < width; k++) {
                        sum += left[i][k] * column[k][0];
                        wideSum += (double) left[i][k] * column[k][0];
                        doubleSum += doubleLeft[i][k] * doubleColumn[k][0];
                    }

                    assertEquals(sum, product.get(i, 0));
                    assertEquals(wideSum, widened.get(i, 0));
                    assertEquals(doubleSum, doubleProduct.get(i, 0));
                }
            }
        }

        @ParameterizedTest
        @EnumSource(ParallelMode.class)
        void zeroFactorStillMultipliesInfiniteOrNaNValue(final ParallelMode mode) {
            Matrices.setParallelMode(mode);
            final int width = 8193;

            for (final int rows : new int[] { 2, 3, 4, 6, 7, 9 }) {
                final FloatMatrix left = FloatMatrix.empty().resize(rows, width);
                final FloatMatrix right = FloatMatrix.empty().resize(width, 1);
                left.set(0, 2048, -0.0f);
                right.set(2048, 0, Float.POSITIVE_INFINITY);

                final FloatMatrix product = left.matrixMultiply(right);
                final DoubleMatrix widened = left.matrixMultiplyWidened(right);
                final DoubleMatrix doubles = left.toDoubleMatrix().matrixMultiply(right.toDoubleMatrix());

                for (int i = 0; i < rows; i++) {
                    assertTrue(Float.isNaN(product.get(i, 0)));
                    assertTrue(Double.isNaN(widened.get(i, 0)));
                    assertTrue(Double.isNaN(doubles.get(i, 0)));
                }

                right.set(2048, 0, 0.0f);
                left.set(rows - 1, 4096, Float.NaN);
                assertTrue(Float.isNaN(left.matrixMultiply(right).get(rows - 1, 0)));
                assertTrue(Double.isNaN(left.matrixMultiplyWidened(right).get(rows - 1, 0)));
                assertTrue(Double.isNaN(left.toDoubleMatrix().matrixMultiply(right.toDoubleMatrix()).get(rows - 1, 0)));
            }
        }

        @ParameterizedTest
        @ValueSource(ints = { 2, 3, 4, 5, 6, 7 })
        void partialGroupsKeepPositiveZeroAndCarryPreviousSumAcrossChunks(final int rows) {
            final int width = 8193;
            final float[][] left = new float[rows][width];
            final float[][] right = new float[width][1];
            for (final float[] row : right) {
                row[0] = 1;
            }
            Arrays.fill(left[0], -0.0f);
            for (int i = 1; i < rows; i++) {
                // Summing the last two terms separately would round away i in both precisions.
                left[i][4095] = Float.MAX_VALUE;
                left[i][4096] = -Float.MAX_VALUE;
                left[i][4097] = i;
            }
            final FloatMatrix matrix = FloatMatrix.wrap(left);
            final FloatMatrix column = FloatMatrix.wrap(right);
            final FloatMatrix product = matrix.matrixMultiply(column);
            final DoubleMatrix widened = matrix.matrixMultiplyWidened(column);
            final DoubleMatrix doubles = matrix.toDoubleMatrix().matrixMultiply(column.toDoubleMatrix());
            for (int i = 0; i < rows; i++) {
                assertEquals(i, product.get(i, 0));
                assertEquals(i, widened.get(i, 0));
                assertEquals(i, doubles.get(i, 0));
            }
        }

        @ParameterizedTest
        @CsvSource({ "2, 8193", "3, 8193", "4, 8193", "4, 65537", "5, 65537" })
        void onlyMultipleRowGroupsNeedColumnScratch(final int rows, final int width) {
            final FloatMatrix left = FloatMatrix.empty().resize(rows, width);
            final FloatMatrix right = FloatMatrix.empty().resize(width, 1);
            left.set(rows - 1, width - 1, 7);
            right.set(width - 1, 0, 3);
            final DoubleMatrix doubleLeft = left.toDoubleMatrix();
            final DoubleMatrix doubleRight = right.toDoubleMatrix();

            final Runnable products = () -> {
                assertEquals(21.0f, left.matrixMultiply(right).get(rows - 1, 0));
                assertEquals(21.0, left.matrixMultiplyWidened(right).get(rows - 1, 0));
                assertEquals(21.0, doubleLeft.matrixMultiply(doubleRight).get(rows - 1, 0));
            };

            products.run();
            final int iterations = 16;
            final long[] bytes = allocatedBy(() -> {
                for (int i = 0; i < iterations; i++) {
                    products.run();
                }
            });

            if (bytes != null) {
                // Allow one 16 KiB chunk per method when there is a second group of rows.
                // Copying the entire long column would need over 256 KiB per call.
                final long scratch = rows > 4 ? iterations * 3L * 16 * 1024 : 0;
                assertTrue(bytes[0] < scratch + 128 * 1024, () -> "Allocated " + bytes[0] + " bytes for " + rows + " x " + width + " products");
            }
        }
    }

    @Nested
    class FloatingPointMatrixMultiply {

        private static double pickSpecialDouble(final Random random) {
            return switch (random.nextInt(14)) {
                case 0 -> 0.0;
                case 1 -> -0.0;
                case 2 -> Double.NaN;
                case 3 -> Double.POSITIVE_INFINITY;
                case 4 -> Double.NEGATIVE_INFINITY;
                default -> (random.nextDouble() - 0.5) * Math.pow(10, random.nextInt(20) - 10);
            };
        }

        @Test
        void wideFloatAndDoubleMatrixMultiplyPreserveIeee754BitExactness() {
            final Random random = new Random(99L);
            final int rows = 5;
            final int inner = 17;
            final int doubleCols = 300;
            final int floatCols = 600;

            final double[][] dLeft = new double[rows][inner];
            final double[][] dRight = new double[inner][doubleCols];

            for (int i = 0; i < rows; i++) {
                for (int k = 0; k < inner; k++) {
                    dLeft[i][k] = pickSpecialDouble(random);
                }
            }

            for (int k = 0; k < inner; k++) {
                for (int j = 0; j < doubleCols; j++) {
                    dRight[k][j] = pickSpecialDouble(random);
                }
            }

            final DoubleMatrix dmLeft = DoubleMatrix.wrap(dLeft);
            final DoubleMatrix dmRight = DoubleMatrix.wrap(dRight);
            final DoubleMatrix dmSeq = under(ParallelMode.FORCE_OFF, () -> dmLeft.matrixMultiply(dmRight));
            final DoubleMatrix dmPar = under(ParallelMode.FORCE_ON, () -> dmLeft.matrixMultiply(dmRight));
            assertEquals(dmSeq, dmPar);

            for (int i = 0; i < rows; i++) {
                for (int j = 0; j < doubleCols; j++) {
                    double expected = 0.0;

                    for (int k = 0; k < inner; k++) {
                        expected += dLeft[i][k] * dRight[k][j];
                    }

                    assertEquals(Double.doubleToLongBits(expected), Double.doubleToLongBits(dmSeq.get(i, j)), "double (" + i + "," + j + ")");
                }
            }

            final float[][] fLeft = new float[rows][inner];
            final float[][] fRight = new float[inner][floatCols];

            for (int i = 0; i < rows; i++) {
                for (int k = 0; k < inner; k++) {
                    fLeft[i][k] = (float) pickSpecialDouble(random);
                }
            }

            for (int k = 0; k < inner; k++) {
                for (int j = 0; j < floatCols; j++) {
                    fRight[k][j] = (float) pickSpecialDouble(random);
                }
            }

            final FloatMatrix fmLeft = FloatMatrix.wrap(fLeft);
            final FloatMatrix fmRight = FloatMatrix.wrap(fRight);
            final FloatMatrix fmSeq = under(ParallelMode.FORCE_OFF, () -> fmLeft.matrixMultiply(fmRight));
            final FloatMatrix fmPar = under(ParallelMode.FORCE_ON, () -> fmLeft.matrixMultiply(fmRight));
            assertEquals(fmSeq, fmPar);

            for (int i = 0; i < rows; i++) {
                for (int j = 0; j < floatCols; j++) {
                    float expected = 0.0f;

                    for (int k = 0; k < inner; k++) {
                        expected += fLeft[i][k] * fRight[k][j];
                    }

                    assertEquals(Float.floatToIntBits(expected), Float.floatToIntBits(fmSeq.get(i, j)), "float (" + i + "," + j + ")");
                }
            }
        }

        /**
         * The Float/Double multiply kernel must stay bit-exact for wide results both when each parallel task owns full-width rows
         * (row count at or above the task target) and when few rows are split into column bands. A column-tiled kernel was removed
         * because it measured ~2x slower on results wider than the tile; this pins the semantics of the plain kernel in both splits.
         */
        @Test
        void floatAndDoubleMatrixMultiplyAreBitExactForFullWidthRowTasksAndColumnBands() {
            final Random random = new Random(20261125L);
            final int inner = 9;
            final int cols = 700;

            for (final int rows : new int[] { 3, 300 }) {
                final double[][] dLeft = new double[rows][inner];
                final double[][] dRight = new double[inner][cols];
                final float[][] fLeft = new float[rows][inner];
                final float[][] fRight = new float[inner][cols];

                for (int i = 0; i < rows; i++) {
                    for (int k = 0; k < inner; k++) {
                        dLeft[i][k] = pickSpecialDouble(random);
                        fLeft[i][k] = (float) pickSpecialDouble(random);
                    }
                }

                for (int k = 0; k < inner; k++) {
                    for (int j = 0; j < cols; j++) {
                        dRight[k][j] = pickSpecialDouble(random);
                        fRight[k][j] = (float) pickSpecialDouble(random);
                    }
                }

                final DoubleMatrix dmLeft = DoubleMatrix.wrap(dLeft);
                final DoubleMatrix dmRight = DoubleMatrix.wrap(dRight);
                final FloatMatrix fmLeft = FloatMatrix.wrap(fLeft);
                final FloatMatrix fmRight = FloatMatrix.wrap(fRight);

                for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
                    final DoubleMatrix dProduct = under(mode, () -> dmLeft.matrixMultiply(dmRight));
                    final FloatMatrix fProduct = under(mode, () -> fmLeft.matrixMultiply(fmRight));

                    for (int i = 0; i < rows; i++) {
                        for (int j = 0; j < cols; j++) {
                            double dExpected = 0.0;
                            float fExpected = 0.0f;

                            for (int k = 0; k < inner; k++) {
                                dExpected += dLeft[i][k] * dRight[k][j];
                                fExpected += fLeft[i][k] * fRight[k][j];
                            }

                            if (Double.isNaN(dExpected)) {
                                assertTrue(Double.isNaN(dProduct.get(i, j)), mode + " double NaN (" + i + "," + j + ")");
                            } else {
                                assertEquals(Double.doubleToRawLongBits(dExpected), Double.doubleToRawLongBits(dProduct.get(i, j)),
                                        mode + " double " + rows + " rows (" + i + "," + j + ")");
                            }

                            if (Float.isNaN(fExpected)) {
                                assertTrue(Float.isNaN(fProduct.get(i, j)), mode + " float NaN (" + i + "," + j + ")");
                            } else {
                                assertEquals(Float.floatToRawIntBits(fExpected), Float.floatToRawIntBits(fProduct.get(i, j)),
                                        mode + " float " + rows + " rows (" + i + "," + j + ")");
                            }
                        }
                    }
                }
            }
        }

        /**
         * The kernels must round exactly like the naive k-ascending loop. Values are compared with {@code floatToIntBits} /
         * {@code doubleToLongBits}, which keep {@code -0.0} distinct but treat every NaN alike: the sign and payload of a NaN that
         * two NaN operands produce depend on the JIT, so a raw-bit comparison could fail once either loop got compiled.
         */
        @Test
        void floatAndDoubleMultiplySingleColumnAndFourRowUnrolledPreserveBitExactIeee754() {
            final float[][] fLeftData = new float[9][5];
            final float[][] fRightData = new float[5][10];
            final float[][] fVecData = new float[5][1];
            final float[] fSpecials = { 0.0f, -0.0f, 1.25f, -3.5f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 1e-20f, 1e20f };
            for (int i = 0; i < 9; i++) {
                for (int k = 0; k < 5; k++) {
                    fLeftData[i][k] = fSpecials[(i * 5 + k) % fSpecials.length];
                }
            }
            for (int k = 0; k < 5; k++) {
                fVecData[k][0] = fSpecials[(k * 3 + 1) % fSpecials.length];
                for (int j = 0; j < 10; j++) {
                    fRightData[k][j] = fSpecials[(k * 10 + j + 2) % fSpecials.length];
                }
            }
            final FloatMatrix fLeft = FloatMatrix.wrap(fLeftData);
            final FloatMatrix fRight = FloatMatrix.wrap(fRightData);
            final FloatMatrix fVec = FloatMatrix.wrap(fVecData);

            final FloatMatrix fProd = fLeft.matrixMultiply(fRight);
            for (int i = 0; i < 9; i++) {
                for (int j = 0; j < 10; j++) {
                    float ref = 0.0f;
                    for (int k = 0; k < 5; k++) {
                        ref += fLeftData[i][k] * fRightData[k][j];
                    }
                    assertEquals(Float.floatToIntBits(ref), Float.floatToIntBits(fProd.get(i, j)), "float (" + i + "," + j + ")");
                }
            }
            final FloatMatrix fVecProd = fLeft.matrixMultiply(fVec);
            for (int i = 0; i < 9; i++) {
                float ref = 0.0f;
                for (int k = 0; k < 5; k++) {
                    ref += fLeftData[i][k] * fVecData[k][0];
                }
                assertEquals(Float.floatToIntBits(ref), Float.floatToIntBits(fVecProd.get(i, 0)), "float vec " + i);
            }

            final double[][] dLeftData = new double[9][5];
            final double[][] dRightData = new double[5][10];
            final double[][] dVecData = new double[5][1];
            final double[] dSpecials = { 0.0, -0.0, 1.25, -3.5, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 1e-100, 1e100 };
            for (int i = 0; i < 9; i++) {
                for (int k = 0; k < 5; k++) {
                    dLeftData[i][k] = dSpecials[(i * 5 + k) % dSpecials.length];
                }
            }
            for (int k = 0; k < 5; k++) {
                dVecData[k][0] = dSpecials[(k * 3 + 1) % dSpecials.length];
                for (int j = 0; j < 10; j++) {
                    dRightData[k][j] = dSpecials[(k * 10 + j + 2) % dSpecials.length];
                }
            }
            final DoubleMatrix dLeft = DoubleMatrix.wrap(dLeftData);
            final DoubleMatrix dRight = DoubleMatrix.wrap(dRightData);
            final DoubleMatrix dVec = DoubleMatrix.wrap(dVecData);

            final DoubleMatrix dProd = dLeft.matrixMultiply(dRight);
            for (int i = 0; i < 9; i++) {
                for (int j = 0; j < 10; j++) {
                    double ref = 0.0;
                    for (int k = 0; k < 5; k++) {
                        ref += dLeftData[i][k] * dRightData[k][j];
                    }
                    assertEquals(Double.doubleToLongBits(ref), Double.doubleToLongBits(dProd.get(i, j)), "double (" + i + "," + j + ")");
                }
            }
            final DoubleMatrix dVecProd = dLeft.matrixMultiply(dVec);
            for (int i = 0; i < 9; i++) {
                double ref = 0.0;
                for (int k = 0; k < 5; k++) {
                    ref += dLeftData[i][k] * dVecData[k][0];
                }
                assertEquals(Double.doubleToLongBits(ref), Double.doubleToLongBits(dVecProd.get(i, 0)), "double vec " + i);
            }

            // Past 4096 result columns (float and double) the four-row unroll falls back to the plain row loop; 5 rows also leave
            // an unroll remainder on the narrower side of each boundary. Doubles also keep the former 2048-column boundary.
            final Random fr = new Random(29);
            for (final int width : new int[] { 4096, 4097 }) {
                final float[][] l = new float[5][3];
                final float[][] r = new float[3][width];
                for (final float[] row : l) {
                    for (int j = 0; j < row.length; j++) {
                        row[j] = fr.nextFloat() * 2 - 1;
                    }
                }
                for (final float[] row : r) {
                    for (int j = 0; j < row.length; j++) {
                        row[j] = fr.nextFloat() * 1e3f;
                    }
                }
                final FloatMatrix p = under(ParallelMode.FORCE_OFF, () -> FloatMatrix.wrap(l).matrixMultiply(FloatMatrix.wrap(r)));
                for (int i = 0; i < 5; i++) {
                    for (int j = 0; j < width; j++) {
                        float ref = 0.0f;
                        for (int k = 0; k < 3; k++) {
                            ref += l[i][k] * r[k][j];
                        }
                        assertEquals(Float.floatToIntBits(ref), Float.floatToIntBits(p.get(i, j)), "float width " + width + " (" + i + "," + j + ")");
                    }
                }
            }
            for (final int width : new int[] { 2048, 2049, 4096, 4097 }) {
                final double[][] l = new double[5][3];
                final double[][] r = new double[3][width];
                for (final double[] row : l) {
                    for (int j = 0; j < row.length; j++) {
                        row[j] = fr.nextDouble() * 2 - 1;
                    }
                }
                for (final double[] row : r) {
                    for (int j = 0; j < row.length; j++) {
                        row[j] = fr.nextDouble() * 1e3;
                    }
                }
                final DoubleMatrix p = under(ParallelMode.FORCE_OFF, () -> DoubleMatrix.wrap(l).matrixMultiply(DoubleMatrix.wrap(r)));
                for (int i = 0; i < 5; i++) {
                    for (int j = 0; j < width; j++) {
                        double ref = 0.0;
                        for (int k = 0; k < 3; k++) {
                            ref += l[i][k] * r[k][j];
                        }
                        assertEquals(Double.doubleToLongBits(ref), Double.doubleToLongBits(p.get(i, j)), "double width " + width + " (" + i + "," + j + ")");
                    }
                }
            }
        }
    }

    /**
     * The parallel matrixMultiply path runs a per-class block kernel over disjoint row or column bands
     * ({@link Matrices#matrixMultiplyInParallel}) instead of one lambda call per multiply-add. These tests pin that
     * every result cell is computed exactly once and that the parallel result is identical to the sequential one, bit
     * for bit for floating point, on tall, wide, square and degenerate shapes.
     */
    @Nested
    class ParallelMatrixMultiply {

        /** {rows, inner, columns}: tall, wide (more and fewer than one 64-column band), square, and degenerate products. */
        private static final int[][] SHAPES = { { 0, 3, 4 }, { 3, 0, 4 }, { 3, 4, 0 }, { 1, 1, 1 }, { 1, 300, 1 }, { 5, 7, 3 }, { 3, 7, 5 }, { 2, 10, 200 },
                { 7, 3, 130 }, { 130, 3, 7 }, { 64, 5, 64 }, { 65, 9, 129 }, { 40, 50, 40 }, { 1, 20, 1000 } };

        private static void assertParallelMatchesSequential(final String label, final Supplier<?> product) {
            assertEquals(under(ParallelMode.FORCE_OFF, product), under(ParallelMode.FORCE_ON, product), label);
        }

        /** Doubles spanning many magnitudes (and some -0.0), so a different accumulation order would change the rounding. */
        private static DoubleMatrix mixedMagnitudes(final int rows, final int columns, final Random random) {
            if (rows == 0) {
                return DoubleMatrix.random(0, columns, random); // wrap would canonicalize a rowless array to 0 x 0
            }

            final double[][] values = new double[rows][columns];

            for (int i = 0; i < rows; i++) {
                for (int j = 0; j < columns; j++) {
                    final int pick = random.nextInt(10);
                    values[i][j] = pick == 0 ? -0.0 : (random.nextDouble() - 0.5) * Math.pow(10, random.nextInt(33) - 16);
                }
            }

            return DoubleMatrix.wrap(values);
        }

        /** Runs the block split and returns the blocks it handed out, as {fromRow, toRow, fromColumn, toColumn}. */
        private static List<int[]> blocksOf(final int rows, final int columns, final int elementBytes) {
            final List<int[]> blocks = Collections.synchronizedList(new ArrayList<>());
            final AtomicIntegerArray visits = new AtomicIntegerArray(rows * columns);

            Matrices.matrixMultiplyInParallel(rows, columns, elementBytes, (fromRow, toRow, fromColumn, toColumn) -> {
                blocks.add(new int[] { fromRow, toRow, fromColumn, toColumn });

                for (int i = fromRow; i < toRow; i++) {
                    for (int j = fromColumn; j < toColumn; j++) {
                        visits.incrementAndGet(i * columns + j);
                    }
                }
            });

            for (int cell = 0; cell < rows * columns; cell++) {
                assertEquals(1, visits.get(cell), rows + "x" + columns + " (" + elementBytes + "-byte elements) cell " + cell);
            }

            return blocks;
        }

        @Test
        void parallelProductEqualsSequentialProductForEveryNumericVariant() {
            final Random random = new Random(27);

            for (final int[] shape : SHAPES) {
                final String label = shape[0] + "x" + shape[1] + " * " + shape[1] + "x" + shape[2];
                final IntMatrix left = IntMatrix.random(shape[0], shape[1], random);
                final IntMatrix right = IntMatrix.random(shape[1], shape[2], random);
                final DoubleMatrix leftDouble = mixedMagnitudes(shape[0], shape[1], random);
                final DoubleMatrix rightDouble = mixedMagnitudes(shape[1], shape[2], random);
                final FloatMatrix leftFloat = leftDouble.toFloatMatrix();
                final FloatMatrix rightFloat = rightDouble.toFloatMatrix();
                final ShortMatrix leftShort = left.mapToObj(x -> (short) x, Short.class).mapToShort(x -> x);
                final ShortMatrix rightShort = right.mapToObj(x -> (short) x, Short.class).mapToShort(x -> x);
                final ByteMatrix leftByte = left.mapToObj(x -> (byte) x, Byte.class).mapToByte(x -> x);
                final ByteMatrix rightByte = right.mapToObj(x -> (byte) x, Byte.class).mapToByte(x -> x);
                final CharMatrix leftChar = left.mapToObj(x -> (char) x, Character.class).mapToChar(x -> x);
                final CharMatrix rightChar = right.mapToObj(x -> (char) x, Character.class).mapToChar(x -> x);
                final LongMatrix leftLong = left.toLongMatrix().map(x -> x * 4_000_000_003L);
                final LongMatrix rightLong = right.toLongMatrix();

                assertParallelMatchesSequential("int " + label, () -> left.matrixMultiply(right));
                assertParallelMatchesSequential("long " + label, () -> leftLong.matrixMultiply(rightLong));
                assertParallelMatchesSequential("double " + label, () -> leftDouble.matrixMultiply(rightDouble));
                assertParallelMatchesSequential("float " + label, () -> leftFloat.matrixMultiply(rightFloat));
                assertParallelMatchesSequential("short " + label, () -> leftShort.matrixMultiply(rightShort));
                assertParallelMatchesSequential("byte " + label, () -> leftByte.matrixMultiply(rightByte));
                assertParallelMatchesSequential("char " + label, () -> leftChar.matrixMultiply(rightChar));
            }
        }

        @Test
        void parallelProductMatchesAscendingKDotProduct() {
            final Random random = new Random(28);
            final DoubleMatrix left = mixedMagnitudes(9, 31, random);
            final DoubleMatrix right = mixedMagnitudes(31, 150, random);
            final DoubleMatrix product = under(ParallelMode.FORCE_ON, () -> left.matrixMultiply(right));

            for (int i = 0; i < left.rowCount(); i++) {
                for (int j = 0; j < right.columnCount(); j++) {
                    double sum = 0;

                    for (int k = 0; k < left.columnCount(); k++) {
                        sum += left.get(i, k) * right.get(k, j);
                    }

                    assertEquals(Double.doubleToLongBits(sum), Double.doubleToLongBits(product.get(i, j)), "cell " + i + ", " + j);
                }
            }
        }

        @Test
        void blockSplitCoversEveryResultCellExactlyOnceWithBandsNoNarrowerThanTwoCacheLines() {
            for (final int elementBytes : new int[] { 1, 2, 4, 8 }) {
                final int minBandWidth = Matrices.MATRIX_MULTIPLY_MIN_BAND_BYTES / elementBytes;

                for (final int[] shape : new int[][] { { 0, 5 }, { 5, 0 }, { 1, 1 }, { 100, 3 }, { 3, 100 }, { 2, 63 }, { 2, 64 }, { 2, 65 }, { 1, 129 },
                        { 7, 1000 }, { 64, 64 }, { 1, 100_000 }, { 63, 300 }, { 200, 7 } }) {
                    for (final int[] block : blocksOf(shape[0], shape[1], elementBytes)) {
                        final int width = block[3] - block[2];
                        assertTrue(block[1] - block[0] == 1 || width == shape[1], "a block of several rows spans the full width");
                        assertTrue(width >= Math.min(minBandWidth, shape[1]),
                                shape[0] + "x" + shape[1] + " band of " + width + " " + elementBytes + "-byte cells");
                    }
                }
            }
        }

        @Test
        void productsWithFewResultRowsStillSplitIntoSeveralTasks() {
            // Without parallel streams, every product is one block on the calling thread: there is no split to check.
            Assumptions.assumeTrue(Matrices.IS_PARALLEL_STREAM_SUPPORTED, "needs parallel streams");
            final int target = Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT;

            // A single result row of 64 doubles used to be one 64-column block, so all of a 1 x 100000 * 100000 x 64
            // product ran on one worker. It now gets 64 / 16 bands, the most that keep every band two cache lines wide.
            assertEquals(4, blocksOf(1, 64, Double.BYTES).size());
            assertEquals(2, blocksOf(1, 64, Integer.BYTES).size());
            assertEquals(1, blocksOf(1, 64, Byte.BYTES).size(), "a narrower band would share result cache lines with its neighbour");
            assertEquals(target, blocksOf(1, 100_000, Integer.BYTES).size());
            assertEquals(8 * Math.min((target - 1) / 8 + 1, 600 / 16), blocksOf(8, 600, Double.BYTES).size(), "8 rows, each split toward the target");
            assertEquals(8 * 4, blocksOf(8, 600, Byte.BYTES).size(), "600 bytes hold four 128-byte bands per row");
            assertEquals(2, blocksOf(2, 200, Byte.BYTES).size(), "200 bytes hold only one 128-byte band per row");

            // Products with at least the target number of rows get the target number of full-width row groups.
            assertEquals(target, blocksOf(target, 5, Double.BYTES).size());
            assertEquals(target, blocksOf(target + 1, 1000, Double.BYTES).size());

            // A single block runs on the calling thread instead of a one-task parallel stream.
            final Thread caller = Thread.currentThread();
            final Thread[] runner = new Thread[1];
            Matrices.matrixMultiplyInParallel(1, 64, Byte.BYTES, (fromRow, toRow, fromColumn, toColumn) -> runner[0] = Thread.currentThread());
            assertSame(caller, runner[0]);
        }
    }
}
