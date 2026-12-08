package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Review pass 31 of {@link ByteMatrix}: pins the bit-packed {@code random(int, int)} fast path (eight bytes unpacked per
 * {@code nextLong()}, leftover bytes carried across rows) and the corrected Javadoc examples.
 */
class ByteMatrixReviewPass31Test extends MatrixTestSupport {

    /** Bounds that a uniform byte count stays inside with overwhelming probability (about 10 standard deviations). */
    private static void assertRoughlyUniform(final long[] counts, final long total, final String label) {
        final double expected = (double) total / counts.length;
        final double tolerance = 10 * Math.sqrt(expected);

        for (int v = 0; v < counts.length; v++) {
            assertTrue(Math.abs(counts[v] - expected) <= tolerance, label + ": value " + (v - 128) + " drawn " + counts[v] + " times, expected ~" + expected);
        }
    }

    @Test
    void randomDrawsEveryByteLaneUniformlyAcrossTheFullRange() {
        // 64 columns = eight full nextLong() words per row; each of the eight byte lanes of a word must be uniform on its own.
        final int rows = 4096;
        final int columns = 64;
        final ByteMatrix m = ByteMatrix.random(rows, columns);

        assertEquals(rows, m.rowCount());
        assertEquals(columns, m.columnCount());

        final long[][] laneCounts = new long[8][256];
        final long[] counts = new long[256];
        long equalNeighbours = 0;

        for (int i = 0; i < rows; i++) {
            final byte[] row = m.rowView(i);

            for (int j = 0; j < columns; j++) {
                laneCounts[j & 7][row[j] + 128]++;
                counts[row[j] + 128]++;

                if (j > 0 && row[j] == row[j - 1]) {
                    equalNeighbours++;
                }
            }
        }

        assertRoughlyUniform(counts, (long) rows * columns, "all cells");

        for (int lane = 0; lane < 8; lane++) {
            assertRoughlyUniform(laneCounts[lane], (long) rows * columns / 8, "lane " + lane);
        }

        // Independent neighbours are equal with probability 1/256; a lane that repeated its neighbour's bits would not be.
        final double expectedEqual = (double) rows * (columns - 1) / 256;
        assertTrue(Math.abs(equalNeighbours - expectedEqual) <= 10 * Math.sqrt(expectedEqual), "equal neighbours: " + equalNeighbours);
    }

    @Test
    void randomCarriesLeftoverBytesAcrossNarrowRowsWithoutRepeatingThem() {
        for (final int columns : new int[] { 1, 3, 7, 9, 15 }) {
            final int rows = 256 * 1024 / columns + 1;
            final ByteMatrix m = ByteMatrix.random(rows, columns);
            final long[] counts = new long[256];
            long equalToPrevious = 0;
            byte previous = 0;
            boolean first = true;

            for (int i = 0; i < rows; i++) {
                for (final byte b : m.rowView(i)) {
                    counts[b + 128]++;

                    if (!first && b == previous) {
                        equalToPrevious++;
                    }

                    previous = b;
                    first = false;
                }
            }

            final long total = (long) rows * columns;
            assertRoughlyUniform(counts, total, rows + "x" + columns);

            final double expectedEqual = (total - 1) / 256.0;
            assertTrue(Math.abs(equalToPrevious - expectedEqual) <= 10 * Math.sqrt(expectedEqual),
                    rows + "x" + columns + ": consecutive equal cells " + equalToPrevious);
        }
    }

    /**
     * Returns, from its {@code n}-th {@code nextLong()} (counting from 0), the bytes {@code 8n} to {@code 8n + 7} (mod 256),
     * lowest byte first, so that bytes used in draw order read 0, 1, 2, ...
     */
    private static final class SequentialBytes implements java.util.random.RandomGenerator {
        private int calls;

        @Override
        public long nextLong() {
            long bits = 0;

            for (int b = 7; b >= 0; b--) {
                bits = bits << 8 | ((8L * calls + b) & 0xFF);
            }

            calls++;
            return bits;
        }
    }

    @Test
    void randomUsesEveryDrawnByteOnceInRowMajorOrder() {
        // The statistical tests above cannot tell a byte that was dropped from one that was used: here every byte of every
        // draw is numbered, so the cells must read 0, 1, 2, ... in row-major order, and there must be ceil(cells / 8) draws.
        for (final int columns : new int[] { 1, 3, 7, 8, 9, 15, 16, 17 }) {
            for (final int rows : new int[] { 1, 2, 5, 37 }) {
                final byte[][] a = new byte[rows][columns];
                final SequentialBytes rnd = new SequentialBytes();

                ByteMatrix.fillWithRandomBytes(a, rnd);

                final String label = rows + " x " + columns;
                assertEquals((rows * columns + 7) / 8, rnd.calls, label + ": draws");

                for (int i = 0; i < rows; i++) {
                    for (int j = 0; j < columns; j++) {
                        assertEquals((byte) (i * columns + j), a[i][j], label + " at (" + i + ", " + j + ")");
                    }
                }
            }
        }
    }

    @Test
    void randomAndRandomRowKeepTheirShapesAndValidation() {
        assertSame(ByteMatrix.empty(), ByteMatrix.random(0, 0));
        assertEquals(0, ByteMatrix.random(0, 5).rowCount());
        assertEquals(5, ByteMatrix.random(0, 5).columnCount());
        assertEquals(5, ByteMatrix.random(5, 0).rowCount());
        assertEquals(0, ByteMatrix.random(5, 0).columnCount());

        assertEquals(1, ByteMatrix.randomRow(9).rowCount());
        assertEquals(9, ByteMatrix.randomRow(9).columnCount());
        assertEquals(1, ByteMatrix.randomRow(0).rowCount());
        assertEquals(0, ByteMatrix.randomRow(0).columnCount());

        assertThrows(IllegalArgumentException.class, () -> ByteMatrix.random(-1, 3));
        assertThrows(IllegalArgumentException.class, () -> ByteMatrix.random(3, -1));
        assertThrows(IllegalArgumentException.class, () -> ByteMatrix.randomRow(-1));

        // Every row of a fresh matrix is its own array.
        final ByteMatrix m = ByteMatrix.random(3, 4);
        assertNotSame(m.rowView(0), m.rowView(1));
        assertNotSame(m.rowView(1), m.rowView(2));
    }

    @Test
    void matrixMultiplyExactMatchesTheWidenedProductAndRejectsEveryOutOfRangeCell() {
        final java.util.Random rnd = new java.util.Random(31);
        // Inner dimensions on both sides of the former int-accumulator limit (131,071) and the single-column outer product.
        final int[][] shapes = { { 1, 1, 1 }, { 3, 1, 5 }, { 4, 2, 3 }, { 7, 17, 9 }, { 30, 40, 50 }, { 2, 131_071, 2 }, { 2, 131_073, 2 } };

        for (final int[] s : shapes) {
            for (final int bound : new int[] { 1, 4, 128 }) {
                final byte[][] x = new byte[s[0]][s[1]];
                final byte[][] y = new byte[s[1]][s[2]];

                for (final byte[] row : x) {
                    for (int j = 0; j < row.length; j++) {
                        row[j] = (byte) (rnd.nextInt(2 * bound) - bound);
                    }
                }

                for (final byte[] row : y) {
                    for (int j = 0; j < row.length; j++) {
                        row[j] = (byte) (rnd.nextInt(2 * bound) - bound);
                    }
                }

                final ByteMatrix left = ByteMatrix.wrap(x);
                final ByteMatrix right = ByteMatrix.wrap(y);
                final LongMatrix widened = left.matrixMultiplyWidened(right);
                boolean inRange = true;

                for (int i = 0; i < s[0]; i++) {
                    for (int j = 0; j < s[2]; j++) {
                        inRange &= widened.get(i, j) == (byte) widened.get(i, j);
                    }
                }

                final String label = java.util.Arrays.toString(s) + " bound " + bound;

                if (inRange) {
                    final ByteMatrix exact = left.matrixMultiplyExact(right);

                    for (int i = 0; i < s[0]; i++) {
                        for (int j = 0; j < s[2]; j++) {
                            assertEquals(widened.get(i, j), exact.get(i, j), label);
                        }
                    }
                } else {
                    assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right), label);
                }
            }
        }
    }

    @Test
    void matrixMultiplyExactRejectsADotProductThatAnIntAccumulatorWouldWrapBackIntoRange() {
        // 262,144 products of (-128) * (-128) = 2^32, plus 1 * 5: the true dot product is 2^32 + 5, which an int
        // accumulator would wrap to the in-range value 5.
        final int n = 262_145;
        final byte[] leftRow = new byte[n];
        final byte[][] right = new byte[n][1];
        java.util.Arrays.fill(leftRow, (byte) -128);

        for (final byte[] row : right) {
            row[0] = (byte) -128;
        }

        leftRow[n - 1] = 1;
        right[n - 1][0] = 5;

        final ByteMatrix a = ByteMatrix.wrap(new byte[][] { leftRow });
        final ByteMatrix b = ByteMatrix.wrap(right);

        assertEquals((1L << 32) + 5, a.matrixMultiplyWidened(b).get(0, 0));
        final ArithmeticException e = assertThrows(ArithmeticException.class, () -> a.matrixMultiplyExact(b));
        assertEquals("byte overflow: " + ((1L << 32) + 5), e.getMessage());

        // Partial sums far outside the int range that cancel to an in-range result are accepted.
        final int h1 = 127 * 1100;
        final int h2 = 128 * 1100;
        final byte[] cancellingLeft = new byte[h1 + h2];
        final byte[][] cancellingRight = new byte[h1 + h2][1];
        java.util.Arrays.fill(cancellingLeft, (byte) -128);

        for (int k = 0; k < h1 + h2; k++) {
            cancellingRight[k][0] = k < h1 ? (byte) -128 : (byte) 127;
        }

        assertEquals((byte) 0, ByteMatrix.wrap(new byte[][] { cancellingLeft }).matrixMultiplyExact(ByteMatrix.wrap(cancellingRight)).get(0, 0));
    }

    @Test
    void matrixMultiplyExactJavadocExamples() {
        final ByteMatrix a = ByteMatrix.wrap(new byte[][] { { 1, 2 }, { 3, 4 } });
        final ByteMatrix b = ByteMatrix.wrap(new byte[][] { { 5, 6 }, { 7, 8 } });
        final ByteMatrix product = a.matrixMultiplyExact(b);
        assertEquals((byte) 19, product.get(0, 0));
        assertEquals((byte) 50, product.get(1, 1));

        final ByteMatrix c = ByteMatrix.wrap(new byte[][] { { 100, -100 } });
        final ByteMatrix d = ByteMatrix.wrap(new byte[][] { { 2 }, { 2 } });
        assertEquals((byte) 0, c.matrixMultiplyExact(d).get(0, 0));

        final ByteMatrix big = ByteMatrix.wrap(new byte[][] { { 20 } });
        assertThrows(ArithmeticException.class, () -> big.matrixMultiplyExact(ByteMatrix.wrap(new byte[][] { { 10 } })));

        // Degenerate shapes.
        assertSame(ByteMatrix.empty(), ByteMatrix.random(0, 3).matrixMultiplyExact(ByteMatrix.random(3, 0)));
        assertEquals(0, ByteMatrix.random(0, 3).matrixMultiplyExact(ByteMatrix.random(3, 4)).rowCount());
        assertEquals(4, ByteMatrix.random(0, 3).matrixMultiplyExact(ByteMatrix.random(3, 4)).columnCount());
        final ByteMatrix zeros = ByteMatrix.random(2, 0).matrixMultiplyExact(ByteMatrix.random(0, 3));
        assertEquals(2, zeros.rowCount());
        assertEquals(3, zeros.columnCount());
        assertEquals(0, zeros.rowMajorStream().filter(v -> v != 0).count());
    }

    @Test
    void copyOfJavadocExampleReturnsTheOriginalByte() {
        final byte[][] data = { { 1, 2 }, { 3, 4 } };
        final ByteMatrix matrix = ByteMatrix.copyOf(data);
        data[0][0] = 10;
        assertEquals((byte) 1, matrix.get(0, 0));
    }
}
