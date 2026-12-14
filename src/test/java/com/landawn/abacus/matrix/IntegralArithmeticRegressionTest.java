package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntUnaryOperator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class IntegralArithmeticRegressionTest extends MatrixTestSupport {
    @Test
    void emptyColumnBandsDoNotReadTheFirstCellOrAllocateRows() {
        final AtomicBoolean failed = new AtomicBoolean();
        final byte[][] bytes = { { 1 } };
        final short[][] shorts = { { 1 } };
        final char[][] chars = { { 1 } };
        final int[][] ints = { { 1 } };
        final long[][] longs = { { 1 } };

        for (final boolean subtract : new boolean[] { false, true }) {
            // A zero-width slice can start at a valid column or at the exclusive end.
            for (int col = 0; col <= 1; col++) {
                final byte[][] byteRows = new byte[1][];
                final short[][] shortRows = new short[1][];
                final char[][] charRows = new char[1][];
                final int[][] intRows = new int[1][];
                final long[][] longRows = new long[1][];

                ByteMatrix.addOrSubtractExactBlock(bytes, bytes, subtract, byteRows, 1, 0, 1, col, col, failed);
                ShortMatrix.addOrSubtractExactBlock(shorts, shorts, subtract, shortRows, 1, 0, 1, col, col, failed);
                CharMatrix.addOrSubtractExactBlock(chars, chars, subtract, charRows, 1, 0, 1, col, col, failed);
                IntMatrix.addOrSubtractExactBlock(ints, ints, subtract, intRows, 1, 0, 1, col, col, failed);
                LongMatrix.addOrSubtractExactBlock(longs, longs, subtract, longRows, 1, 0, 1, col, col, failed);

                assertNull(byteRows[0]);
                assertNull(shortRows[0]);
                assertNull(charRows[0]);
                assertNull(intRows[0]);
                assertNull(longRows[0]);
            }
        }
    }

    @Test
    void firstOverflowInTallExactArithmeticSkipsTheOuterResultTable() {
        final int rows = 1 << 16;
        final ByteMatrix bytes = ByteMatrix.empty().resize(rows, 1);
        final ShortMatrix shorts = ShortMatrix.empty().resize(rows, 1);
        final CharMatrix chars = CharMatrix.empty().resize(rows, 1);
        final LongMatrix longs = LongMatrix.empty().resize(rows, 1);
        bytes.set(0, 0, Byte.MAX_VALUE);
        shorts.set(0, 0, Short.MAX_VALUE);
        chars.set(0, 0, Character.MAX_VALUE);
        longs.set(0, 0, Long.MAX_VALUE);
        final IntMatrix left = IntMatrix.empty().resize(rows, 1);
        final IntMatrix right = IntMatrix.empty().resize(rows, 1);
        left.set(0, 0, Integer.MAX_VALUE);
        right.set(0, 0, -1);
        final ByteMatrix negativeBytes = ByteMatrix.wrap(new byte[] { -1 }).resize(rows, 1);
        final ShortMatrix negativeShorts = ShortMatrix.wrap(new short[] { -1 }).resize(rows, 1);
        final LongMatrix negativeLongs = LongMatrix.wrap(new long[] { -1 }).resize(rows, 1);
        final CharMatrix zeros = CharMatrix.empty().resize(rows, 1);
        final Runnable check = () -> {
            assertThrows(ArithmeticException.class, () -> bytes.addExact(bytes));
            assertThrows(ArithmeticException.class, () -> shorts.addExact(shorts));
            assertThrows(ArithmeticException.class, () -> chars.addExact(chars));
            assertThrows(ArithmeticException.class, () -> longs.addExact(longs));
            assertThrows(ArithmeticException.class, () -> left.addExact(left));
            assertThrows(ArithmeticException.class, () -> bytes.subtractExact(negativeBytes));
            assertThrows(ArithmeticException.class, () -> shorts.subtractExact(negativeShorts));
            assertThrows(ArithmeticException.class, () -> zeros.subtractExact(chars));
            assertThrows(ArithmeticException.class, () -> longs.subtractExact(negativeLongs));
            assertThrows(ArithmeticException.class, () -> left.subtractExact(right));
        };

        for (final ParallelMode mode : ParallelMode.values()) {
            Matrices.setParallelMode(mode);
            check.run();
            final long[] allocated = allocatedBy(check);
            if (allocated != null) {
                // One outer table alone needs at least four bytes per row.
                assertTrue(allocated[0] < rows * 4L, () -> mode + " allocated " + allocated[0] + " bytes");
            }
        }
        assertEquals(Integer.MAX_VALUE, left.get(0, 0));
        assertEquals(-1, right.get(0, 0));
    }

    @Test
    void emptyOuterProductDoesNotReadEitherOperand() {
        final IntUnaryOperator unexpected = index -> {
            throw new AssertionError("Read operand at index " + index);
        };
        assertFalse(ByteMatrix.empty().checkOuterProduct(unexpected, unexpected, 1, Byte.MIN_VALUE, Byte.MAX_VALUE));
        assertFalse(ByteMatrix.wrap(new byte[] { 1 }).checkOuterProduct(unexpected, unexpected, 0, Byte.MIN_VALUE, Byte.MAX_VALUE));
    }

    @Test
    void zeroOuterProductPreservesTheShapeForEitherZeroOperand() {
        for (final ParallelMode mode : ParallelMode.values()) {
            Matrices.setParallelMode(mode);
            for (final boolean zeroLeft : new boolean[] { false, true }) {
                final byte x = (byte) (zeroLeft ? 0 : 127);
                final byte y = (byte) (zeroLeft ? 127 : 0);
                final ByteMatrix left = ByteMatrix.wrap(new byte[][] { { x }, { 0 }, { x } });
                final ByteMatrix right = ByteMatrix.wrap(new byte[] { y, y });
                final ShortMatrix shortLeft = ShortMatrix.wrap(new short[][] { { x }, { 0 }, { x } });
                final ShortMatrix shortRight = ShortMatrix.wrap(new short[] { y, y });
                final CharMatrix charLeft = CharMatrix.wrap(new char[][] { { (char) x }, { 0 }, { (char) x } });
                final CharMatrix charRight = CharMatrix.wrap(new char[] { (char) y, (char) y });

                assertEquals(ByteMatrix.empty().resize(3, 2), left.matrixMultiplyExact(right));
                assertEquals(ShortMatrix.empty().resize(3, 2), shortLeft.matrixMultiplyExact(shortRight));
                assertEquals(CharMatrix.empty().resize(3, 2), charLeft.matrixMultiplyExact(charRight));
                assertEquals(IntMatrix.empty().resize(3, 2), left.toIntMatrix().matrixMultiplyExact(right.toIntMatrix()));
                assertEquals(LongMatrix.empty().resize(3, 2), left.toLongMatrix().matrixMultiplyExact(right.toLongMatrix()));
            }
        }
    }

    @Test
    void zeroRowsAndGapsSurviveWideProductBlocksAndTheirLastPartialBlock() {
        // Cross the widest column block by one and use different values in the last column.
        final int width = 16_385;
        final ByteMatrix bytes = ByteMatrix.wrap(new byte[][] { { 1, 0, 2 }, { 0, 0, 0 }, { 0, 3, 0 } });
        final ShortMatrix shorts = ShortMatrix.wrap(new short[][] { { 1, 0, 2 }, { 0, 0, 0 }, { 0, 3, 0 } });
        final CharMatrix chars = CharMatrix.wrap(new char[][] { { 1, 0, 2 }, { 0, 0, 0 }, { 0, 3, 0 } });
        final ByteMatrix byteRight = ByteMatrix.empty().resize(3, width);
        final ShortMatrix shortRight = ShortMatrix.empty().resize(3, width);
        final CharMatrix charRight = CharMatrix.empty().resize(3, width);
        final LongMatrix expected = LongMatrix.empty().resize(3, width);
        for (int j = 0; j < width; j++) {
            for (int i = 0; i < 3; i++) {
                final int value = i * 7 + j % 5;
                byteRight.set(i, j, (byte) value);
                shortRight.set(i, j, (short) value);
                charRight.set(i, j, (char) value);
            }
            expected.set(0, j, 28 + 3 * (j % 5));
            expected.set(2, j, 21 + 3 * (j % 5));
        }

        assertEquals(expected, bytes.matrixMultiply(byteRight).toLongMatrix());
        assertEquals(expected, bytes.matrixMultiplyWidened(byteRight));
        assertEquals(expected, shorts.matrixMultiply(shortRight).toLongMatrix());
        assertEquals(expected, shorts.matrixMultiplyWidened(shortRight));
        assertEquals(expected, chars.matrixMultiply(charRight).toLongMatrix());
        assertEquals(expected, chars.matrixMultiplyWidened(charRight));
        assertEquals(expected, bytes.toLongMatrix().matrixMultiply(byteRight.toLongMatrix()));
    }

    @Test
    void exactProductsDoNotCarryAccumulatorValuesAcrossAZeroRow() {
        final CharMatrix chars = CharMatrix.wrap(new char[][] { { 1, 0 }, { 0, 0 }, { 0, 2 } });
        final CharMatrix factors = CharMatrix.wrap(new char[][] { { 5, 6 }, { 7, 8 } });
        assertEquals(CharMatrix.wrap(new char[][] { { 5, 6 }, { 0, 0 }, { 14, 16 } }), chars.matrixMultiplyExact(factors));

        // Both products may exceed int before cancellation, so this uses a long accumulator.
        final IntMatrix ints = IntMatrix.wrap(new int[][] { { 50_000, 50_000 }, { 0, 0 }, { 0, 2 } });
        final IntMatrix right = IntMatrix.wrap(new int[][] { { 50_000, 3 }, { -49_999, 4 } });
        assertEquals(IntMatrix.wrap(new int[][] { { 50_000, 350_000 }, { 0, 0 }, { -99_998, 8 } }), ints.matrixMultiplyExact(right));
    }

    @Test
    void repeatedRunsOfZerosKeepTheFollowingValuesInPosition() {
        final byte[] values = { 0, 7, 0, 0, -3, 0 };
        final ByteMatrix source = ByteMatrix.wrap(values);
        final ShortMatrix shorts = ShortMatrix.wrap(new short[] { 0, 7, 0, 0, -3, 0 });
        for (final int repeats : new int[] { 1, 8, 9, 32 }) {
            final byte[][] expected = new byte[3][values.length * repeats];
            for (final byte[] row : expected) {
                for (int i = 0; i < row.length; i++) {
                    row[i] = values[i / repeats];
                }
            }
            final ByteMatrix bytes = ByteMatrix.wrap(expected);
            assertEquals(bytes, source.repeatElements(3, repeats));
            assertEquals(bytes.toIntMatrix(), shorts.repeatElements(3, repeats).toIntMatrix());
            assertEquals(bytes.toLongMatrix(), source.toLongMatrix().repeatElements(3, repeats));
        }
    }

    @Test
    void singleCellProductsAgreeWithArbitraryPrecisionAcrossWrappingAndWidening() {
        final Random random = new Random(0x1511);
        // After skipping the leading zero third, test a full block and one term on either side.
        final int boundary = 3 * Matrices.DENSE_DOT_PRODUCT_CHUNK / 2;
        final int sparse = 3 * Matrices.SPARSE_DOT_PRODUCT_CHUNK / 2;
        for (final int width : new int[] { 1, 2, 3, 4, 5, 9, 129, sparse - 2, sparse, sparse + 1, boundary - 2, boundary, boundary + 1, 4097 }) {
            final byte[] bytes = new byte[width];
            final byte[][] byteColumn = new byte[width][1];
            final short[] shorts = new short[width];
            final short[][] shortColumn = new short[width][1];
            final int[] ints = new int[width];
            final int[][] intColumn = new int[width][1];
            long byteSum = 0;
            long shortSum = 0;
            BigInteger intSum = BigInteger.ZERO;

            for (int k = width / 3; k < width; k++) {
                bytes[k] = (byte) random.nextInt();
                byteColumn[k][0] = (byte) random.nextInt();
                shorts[k] = (short) random.nextInt();
                shortColumn[k][0] = (short) random.nextInt();
                ints[k] = random.nextInt();
                intColumn[k][0] = random.nextInt();
                byteSum += bytes[k] * byteColumn[k][0];
                shortSum += shorts[k] * shortColumn[k][0];
                intSum = intSum.add(BigInteger.valueOf((long) ints[k] * intColumn[k][0]));
            }

            final ByteMatrix byteLeft = ByteMatrix.wrap(bytes);
            final ByteMatrix byteRight = ByteMatrix.wrap(byteColumn);
            final ShortMatrix shortLeft = ShortMatrix.wrap(shorts);
            final ShortMatrix shortRight = ShortMatrix.wrap(shortColumn);
            final IntMatrix intLeft = IntMatrix.wrap(ints);
            final IntMatrix intRight = IntMatrix.wrap(intColumn);

            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.setParallelMode(mode);
                assertEquals((byte) byteSum, byteLeft.matrixMultiply(byteRight).get(0, 0));
                assertEquals(byteSum, byteLeft.matrixMultiplyWidened(byteRight).get(0, 0));
                assertEquals((short) shortSum, shortLeft.matrixMultiply(shortRight).get(0, 0));
                assertEquals(shortSum, shortLeft.matrixMultiplyWidened(shortRight).get(0, 0));
                assertEquals(intSum.intValue(), intLeft.matrixMultiply(intRight).get(0, 0));
                assertEquals(intSum.longValue(), intLeft.matrixMultiplyWidened(intRight).get(0, 0));
            }
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 1, 4, 64 })
    void sparseDotProductsSkipRightRowsAfterShortRunsOfNonzeroFactors(final int runLength) {
        final int width = 8193; // Beyond the packed-column limit for all three narrow types.
        final byte[] bytes = new byte[width];
        final short[] shorts = new short[width];
        final char[] chars = new char[width];
        final int[] ints = new int[width];
        final byte[][] byteColumn = new byte[width][];
        final short[][] shortColumn = new short[width][];
        final char[][] charColumn = new char[width][];
        final int[][] intColumn = new int[width][];

        // Synthetic internal columns leave the unused rows null so even a single
        // unnecessary dereference is observable without a timing assertion.
        for (final int k : new int[] { 0, width - 1 }) {
            final byte value = (byte) (k == 0 ? 3 : 5);
            bytes[k] = value;
            shorts[k] = value;
            chars[k] = (char) value;
            ints[k] = Integer.MAX_VALUE;
            byteColumn[k] = new byte[] { value };
            shortColumn[k] = new short[] { value };
            charColumn[k] = new char[] { (char) value };
            intColumn[k] = new int[] { value };
        }

        // Keep the two-entry case. For longer runs, add a pair at the start and middle of
        // one block and another pair at the ends of the next. Both blocks are still sparse.
        final int block = Matrices.DENSE_DOT_PRODUCT_CHUNK;
        final int[] spikes = runLength == 1 ? new int[0] : new int[] { block, block + block / 2, 2 * block, 3 * block - 1 };
        final int extraTerms = runLength - 1 + spikes.length;
        for (int term = 1; term <= extraTerms; term++) {
            final int k = term < runLength ? term : spikes[term - runLength];
            bytes[k] = 1;
            shorts[k] = 1;
            chars[k] = 1;
            ints[k] = 1;
            byteColumn[k] = new byte[] { 1 };
            shortColumn[k] = new short[] { 1 };
            charColumn[k] = new char[] { 1 };
            intColumn[k] = new int[] { 1 };
        }

        final int sum = 34 + extraTerms;
        assertEquals(sum, ByteMatrix.wrap(bytes, bytes.clone()).matrixMultiplyExact(ByteMatrix.wrapResult(byteColumn, 1)).get(1, 0));
        assertEquals(sum, ShortMatrix.wrap(shorts, shorts.clone()).matrixMultiplyExact(ShortMatrix.wrapResult(shortColumn, 1)).get(1, 0));
        assertEquals(sum, CharMatrix.wrap(chars, chars.clone()).matrixMultiplyExact(CharMatrix.wrapResult(charColumn, 1)).get(1, 0));
        final IntMatrix left = IntMatrix.wrap(ints);
        final IntMatrix right = IntMatrix.wrapResult(intColumn, 1);
        final long wideSum = 8L * Integer.MAX_VALUE + extraTerms;
        assertEquals((int) wideSum, left.matrixMultiply(right).get(0, 0));
        assertEquals(wideSum, left.matrixMultiplyWidened(right).get(0, 0));

        // A fully dense first block must still allow a sparse suffix.
        for (int k = runLength; k < block; k++) {
            intColumn[k] = new int[] { 1 };
        }
        java.util.Arrays.fill(ints, 1, block, 1);
        final long expected = wideSum + block - runLength;
        assertEquals((int) expected, left.matrixMultiply(right).get(0, 0));
        assertEquals(expected, left.matrixMultiplyWidened(right).get(0, 0));
    }

    @ParameterizedTest
    @CsvSource({ "0, 1024", "17, 1024", "0, 64", "7, 128", "31, 256", "0, 4096" })
    void periodicSparseDotsSkipZerosBetweenNonzeroEndpoints(final int leadingZeros, final int period) {
        final int width = leadingZeros + 8 * period;
        final byte[] bytes = new byte[width];
        final short[] shorts = new short[width];
        final char[] chars = new char[width];
        final int[] ints = new int[width];
        final byte[][] byteColumn = new byte[width][];
        final short[][] shortColumn = new short[width][];
        final char[][] charColumn = new char[width][];
        final int[][] intColumn = new int[width][];

        // Periods dividing 1,024 hit the old start, middle and end probes in each
        // 2,048-term block. A null row in the trusted column exposes a read in any gap.
        for (int first = leadingZeros; first < width; first += period) {
            for (final int k : new int[] { first, first + period - 1 }) {
                bytes[k] = 1;
                shorts[k] = 1;
                chars[k] = 1;
                ints[k] = 1;
                byteColumn[k] = new byte[] { 3 };
                shortColumn[k] = new short[] { 3 };
                charColumn[k] = new char[] { 3 };
                intColumn[k] = new int[] { Integer.MAX_VALUE };
            }
        }

        final ByteMatrix byteRight = ByteMatrix.wrapResult(byteColumn, 1);
        final ShortMatrix shortRight = ShortMatrix.wrapResult(shortColumn, 1);
        final CharMatrix charRight = CharMatrix.wrapResult(charColumn, 1);
        assertEquals(48, ByteMatrix.wrap(bytes, bytes.clone()).matrixMultiplyExact(byteRight).get(1, 0));
        assertEquals(48, ShortMatrix.wrap(shorts, shorts.clone()).matrixMultiplyExact(shortRight).get(1, 0));
        assertEquals(48, CharMatrix.wrap(chars, chars.clone()).matrixMultiplyExact(charRight).get(1, 0));
        assertEquals(48, ByteMatrix.wrap(bytes).matrixMultiply(byteRight).get(0, 0));
        assertEquals(48, ShortMatrix.wrap(shorts).matrixMultiply(shortRight).get(0, 0));
        assertEquals(48, CharMatrix.wrap(chars).matrixMultiply(charRight).get(0, 0));
        assertEquals(48, ByteMatrix.wrap(bytes).matrixMultiplyWidened(byteRight).get(0, 0));
        assertEquals(48, ShortMatrix.wrap(shorts).matrixMultiplyWidened(shortRight).get(0, 0));
        assertEquals(48, CharMatrix.wrap(chars).matrixMultiplyWidened(charRight).get(0, 0));
        final IntMatrix left = IntMatrix.wrap(ints);
        final IntMatrix right = IntMatrix.wrapResult(intColumn, 1);
        assertEquals(-16, left.matrixMultiply(right).get(0, 0));
        assertEquals(16L * Integer.MAX_VALUE, left.matrixMultiplyWidened(right).get(0, 0));
    }

    @ParameterizedTest
    @ValueSource(ints = { 7, 15, 31 })
    void aDenseRunLeavesThePartialGroupForTheSparseLoop(final int tailLength) {
        final int block = Matrices.DENSE_DOT_PRODUCT_CHUNK;
        final int tail = 3 * block;
        final int[] row = new int[tail + tailLength];
        final int[][] column = new int[row.length][];
        long expected = 0;
        for (int k = 0; k < row.length; k++) {
            // An interior gap breaks the dense run. The remaining full groups are dense,
            // but only the ends and midpoint of the last partial group have right rows.
            if ((k >= block + 256 && k < block + 512) || (k > tail && k != tail + tailLength / 2 && k != row.length - 1)) {
                continue;
            }
            row[k] = k + 1;
            column[k] = new int[] { k + 1 };
            expected += (long) row[k] * column[k][0];
        }

        final IntMatrix left = IntMatrix.wrap(row);
        final IntMatrix right = IntMatrix.wrapResult(column, 1);
        assertEquals((int) expected, left.matrixMultiply(right).get(0, 0));
        assertEquals(expected, left.matrixMultiplyWidened(right).get(0, 0));
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 1 })
    void denseDotProductsResumeAfterAnInteriorGap(final int extraTerms) {
        final int block = Matrices.DENSE_DOT_PRODUCT_CHUNK;
        final int width = 4 * block + 1;
        final byte[] bytes = new byte[width];
        final short[] shorts = new short[width];
        final char[] chars = new char[width];
        final int[] ints = new int[width];
        final byte[][] byteColumn = new byte[width][];
        final short[][] shortColumn = new short[width][];
        final char[][] charColumn = new char[width][];
        final int[][] intColumn = new int[width][];

        // Start the gap exactly at the third block or one term later. A dense block
        // and one final term follow. Leave the gap's rows null to detect any reads.
        for (int k = 0; k < width; k++) {
            if (k >= 2 * block + extraTerms && k < 3 * block) {
                continue;
            }

            bytes[k] = 1;
            shorts[k] = 1;
            chars[k] = 1;
            ints[k] = 1;
            final byte sign = (byte) ((k & 1) == 0 ? 1 : -1);
            byteColumn[k] = new byte[] { sign };
            shortColumn[k] = new short[] { sign };
            charColumn[k] = new char[] { 1 };
            intColumn[k] = new int[] { sign };
        }

        // Each full signed block cancels. The extra terms have even indices.
        final int expected = 1 + extraTerms;
        assertEquals(expected, ByteMatrix.wrap(bytes).matrixMultiplyExact(ByteMatrix.wrapResult(byteColumn, 1)).get(0, 0));
        assertEquals(expected, ShortMatrix.wrap(shorts).matrixMultiplyExact(ShortMatrix.wrapResult(shortColumn, 1)).get(0, 0));
        assertEquals(3 * block + expected, CharMatrix.wrap(chars).matrixMultiplyExact(CharMatrix.wrapResult(charColumn, 1)).get(0, 0));
        final IntMatrix left = IntMatrix.wrap(ints);
        final IntMatrix right = IntMatrix.wrapResult(intColumn, 1);
        assertEquals(expected, left.matrixMultiply(right).get(0, 0));
        assertEquals(expected, left.matrixMultiplyWidened(right).get(0, 0));
    }

    @Test
    void exactVectorsCancelLargeTermsWithOrWithoutAReusableColumn() {
        // Two rows leave one direct dot product after the first. Three can reuse a packed column.
        for (final int rows : new int[] { 2, 3 }) {
            for (final int width : new int[] { 2048, 2049, 4096, 4097 }) {
                final byte[][] bytes = new byte[rows][width];
                final short[][] shorts = new short[rows][width];
                final byte[][] byteColumn = new byte[width][1];
                final short[][] shortColumn = new short[width][1];
                for (int i = 0; i < rows; i++) {
                    bytes[i][0] = bytes[i][width - 2] = Byte.MAX_VALUE;
                    shorts[i][0] = shorts[i][width - 2] = Short.MAX_VALUE;
                    bytes[i][width - 1] = (byte) (i - 1);
                    shorts[i][width - 1] = (short) (i - 1);
                }

                byteColumn[0][0] = Byte.MAX_VALUE;
                byteColumn[width - 2][0] = -Byte.MAX_VALUE;
                byteColumn[width - 1][0] = 1;
                shortColumn[0][0] = Short.MAX_VALUE;
                shortColumn[width - 2][0] = -Short.MAX_VALUE;
                shortColumn[width - 1][0] = 1;

                final ByteMatrix byteResult = ByteMatrix.wrap(bytes).matrixMultiplyExact(ByteMatrix.wrap(byteColumn));
                final ShortMatrix shortResult = ShortMatrix.wrap(shorts).matrixMultiplyExact(ShortMatrix.wrap(shortColumn));
                for (int i = 0; i < rows; i++) {
                    assertEquals(i - 1, byteResult.get(i, 0));
                    assertEquals(i - 1, shortResult.get(i, 0));
                }
            }
        }
    }

    @Test
    void exactRowsSkipLeadingZerosAndRetainCarriesUntilTheLastTerm() {
        final int[][] ints = new int[3][23];
        final long[][] longs = new long[3][23];
        final int[][] intRight = new int[23][5];
        final long[][] longRight = new long[23][5];

        // Two MIN * MIN terms exceed the signed double-width range. Two MIN * MAX terms and MIN * 2 cancel them.
        for (int k = 17; k < 22; k++) {
            ints[0][k] = ints[2][k] = Integer.MIN_VALUE;
            longs[0][k] = longs[2][k] = Long.MIN_VALUE;
            java.util.Arrays.fill(intRight[k], k < 19 ? Integer.MIN_VALUE : k < 21 ? Integer.MAX_VALUE : 2);
            java.util.Arrays.fill(longRight[k], k < 19 ? Long.MIN_VALUE : k < 21 ? Long.MAX_VALUE : 2);
        }
        ints[0][22] = 1;
        ints[2][22] = -1;
        longs[0][22] = 1;
        longs[2][22] = -1;
        intRight[22] = new int[] { -5, -1, 0, 2, 9 };
        longRight[22] = new long[] { -5, -1, 0, 2, 9 };

        final IntMatrix expected = IntMatrix.wrap(new int[][] { { -5, -1, 0, 2, 9 }, new int[5], { 5, 1, 0, -2, -9 } });
        for (final ParallelMode mode : ParallelMode.values()) {
            Matrices.setParallelMode(mode);
            assertEquals(expected, IntMatrix.wrap(ints).matrixMultiplyExact(IntMatrix.wrap(intRight)));
            assertEquals(expected.toLongMatrix(), IntMatrix.wrap(ints).matrixMultiplyWidenedExact(IntMatrix.wrap(intRight)));
            assertEquals(expected.toLongMatrix(), LongMatrix.wrap(longs).matrixMultiplyExact(LongMatrix.wrap(longRight)));
        }
    }
}
