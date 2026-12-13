package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.util.Random;

import org.junit.jupiter.api.Test;

/** Regression tests for review pass 31 of {@link CharMatrix}. */
class CharMatrixReviewPass31Test extends MatrixTestSupport {

    private static final ParallelMode[] MODES = { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON };

    // ---------------------------------------------------------------------------------------------
    // Shape-mismatch messages of the widened/exact element-wise operations name the operation, like
    // add/subtract here and every widened/exact sibling (they used the generic "Matrix shape mismatch").
    // ---------------------------------------------------------------------------------------------

    @Test
    public void widenedAndExactShapeMismatchMessagesNameTheOperation() {
        final CharMatrix row = CharMatrix.wrap(new char[][] { { 'a', 'b' } });
        final CharMatrix column = CharMatrix.wrap(new char[][] { { 'a' }, { 'b' } });
        final String addMessage = "Cannot add matrices with different shapes: this is 1x2 but other is 2x1";
        final String subtractMessage = "Cannot subtract matrices with different shapes: this is 1x2 but other is 2x1";

        assertEquals(addMessage, assertThrows(IllegalArgumentException.class, () -> row.add(column)).getMessage());
        assertEquals(addMessage, assertThrows(IllegalArgumentException.class, () -> row.addWidened(column)).getMessage());
        assertEquals(addMessage, assertThrows(IllegalArgumentException.class, () -> row.addExact(column)).getMessage());
        assertEquals(subtractMessage, assertThrows(IllegalArgumentException.class, () -> row.subtract(column)).getMessage());
        assertEquals(subtractMessage, assertThrows(IllegalArgumentException.class, () -> row.subtractWidened(column)).getMessage());
        assertEquals(subtractMessage, assertThrows(IllegalArgumentException.class, () -> row.subtractExact(column)).getMessage());
    }

    @Test
    public void widenedAndExactStillRejectNullBeforeShape() {
        final CharMatrix matrix = CharMatrix.wrap(new char[][] { { 'a' } });

        assertThrows(IllegalArgumentException.class, () -> matrix.addWidened(null));
        assertThrows(IllegalArgumentException.class, () -> matrix.addExact(null));
        assertThrows(IllegalArgumentException.class, () -> matrix.subtractWidened(null));
        assertThrows(IllegalArgumentException.class, () -> matrix.subtractExact(null));
    }

    @Test
    public void widenedAndExactAcceptEqualShapesIncludingEmptyOnes() {
        for (final ParallelMode mode : MODES) {
            Matrices.setParallelMode(mode);

            assertEquals(IntMatrix.empty(), CharMatrix.empty().addWidened(CharMatrix.empty()));
            assertEquals(CharMatrix.empty(), CharMatrix.empty().subtractExact(CharMatrix.empty()));
            assertEquals(3, CharMatrix.wrap(new char[0][0]).copy().resize(0, 3).addExact(CharMatrix.empty().resize(0, 3)).columnCount());
            assertEquals(2, CharMatrix.wrap(new char[2][0]).subtractWidened(CharMatrix.wrap(new char[2][0])).rowCount());

            final CharMatrix a = CharMatrix.wrap(new char[][] { { 'd', 'e' } });
            final CharMatrix b = CharMatrix.wrap(new char[][] { { 1, 2 } });
            assertArrayEquals(new int[] { 'e', 'g' }, a.addWidened(b).rowCopy(0));
            assertArrayEquals(new char[] { 'e', 'g' }, a.addExact(b).rowCopy(0));
            assertArrayEquals(new int[] { 'c', 'c' }, a.subtractWidened(b).rowCopy(0));
            assertArrayEquals(new char[] { 'c', 'c' }, a.subtractExact(b).rowCopy(0));
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Rendering: the dead appendEscapedChar(Appendable, char) overload was removed. The remaining
    // escapers (the StringBuilder one used by toString/println/appendTo(StringBuilder) and the
    // Appendable one used by appendTo(Writer) and appendElementForOutput) must stay identical for
    // every UTF-16 code unit and match the documented Java-style escapes.
    // ---------------------------------------------------------------------------------------------

    @Test
    public void everyCodeUnitRendersIdenticallyThroughEveryOutputPath() throws IOException {
        final char[][] cells = new char[256][256];

        for (int i = 0; i < 65536; i++) {
            cells[i >>> 8][i & 0xFF] = (char) i;
        }

        final CharMatrix matrix = CharMatrix.wrap(cells);
        final StringBuilder expectedMultiline = new StringBuilder();
        final StringBuilder expectedCompact = new StringBuilder("[");

        for (int i = 0; i < 256; i++) {
            final StringBuilder row = new StringBuilder("[");

            for (int j = 0; j < 256; j++) {
                if (j > 0) {
                    row.append(", ");
                }

                row.append(referenceEscape(cells[i][j]));
            }

            row.append(']');

            if (i > 0) {
                expectedMultiline.append(AbstractMatrix.ARRAY_PRINT_SEPARATOR);
                expectedCompact.append(", ");
            }

            expectedMultiline.append(row);
            expectedCompact.append(row);
        }

        expectedCompact.append(']');

        assertEquals(expectedCompact.toString(), matrix.toString());
        assertEquals(expectedMultiline.toString(), matrix.toMultilineString());

        final StringBuilder viaBuilder = new StringBuilder();
        matrix.appendTo(viaBuilder);
        assertEquals(expectedMultiline.toString(), viaBuilder.toString());

        final StringWriter viaWriter = new StringWriter();
        matrix.appendTo(viaWriter);
        assertEquals(expectedMultiline.toString(), viaWriter.toString());

        // Through a plain Appendable that is neither a StringBuilder nor a Writer.
        final StringBuilder sink = new StringBuilder();
        final Appendable plain = new Appendable() {
            @Override
            public Appendable append(final CharSequence csq) {
                sink.append(csq);
                return this;
            }

            @Override
            public Appendable append(final CharSequence csq, final int start, final int end) {
                sink.append(csq, start, end);
                return this;
            }

            @Override
            public Appendable append(final char c) {
                sink.append(c);
                return this;
            }
        };
        matrix.appendTo(plain);
        assertEquals(expectedMultiline.toString(), sink.toString());

        for (int i = 0; i < 65536; i += 97) {
            final Writer cell = new StringWriter();
            CharMatrix.wrap(new char[][] { { (char) i } }).appendTo(cell);
            assertEquals("[" + referenceEscape((char) i) + "]", cell.toString());
        }

        for (final char control : new char[] { '\b', '\t', '\n', '\f', '\r' }) {
            final Writer cell = new StringWriter();
            CharMatrix.wrap(new char[][] { { control } }).appendTo(cell);
            assertEquals("[" + referenceEscape(control) + "]", cell.toString());
        }
    }

    private static String referenceEscape(final char value) {
        switch (value) {
            case '\b':
                return "'\\b'";
            case '\t':
                return "'\\t'";
            case '\n':
                return "'\\n'";
            case '\f':
                return "'\\f'";
            case '\r':
                return "'\\r'";
            case '\'':
                return "'\\''";
            case '\\':
                return "'\\\\'";
            default:
                return value >= 0x20 && value <= 0x7E ? "'" + value + "'" : String.format("'\\u%04X'", (int) value);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // matrixMultiply: the redundant six-argument multiplyBlock overload (whose last two int
    // parameters were in the opposite order from the kernel's) was removed; the sequential call now
    // passes the column range explicitly. Pin both the strip-mined (> 8192 columns) and plain paths.
    // ---------------------------------------------------------------------------------------------

    @Test
    public void matrixMultiplyMatchesReferenceOnPlainAndStripMinedPaths() {
        final Random random = new Random(31L);

        for (final ParallelMode mode : MODES) {
            Matrices.setParallelMode(mode);

            for (final int[] shape : new int[][] { { 3, 4, 5 }, { 2, 3, 8200 }, { 1, 1, 9000 }, { 5, 1, 3 }, { 2, 5, 4100 } }) {
                final CharMatrix left = randomMatrix(random, shape[0], shape[1], 65536);
                final CharMatrix right = randomMatrix(random, shape[1], shape[2], 65536);
                final long[][] expected = referenceProduct(left, right);

                final CharMatrix wrapped = left.matrixMultiply(right);
                final LongMatrix widened = left.matrixMultiplyWidened(right);

                for (int i = 0; i < shape[0]; i++) {
                    assertArrayEquals(expected[i], widened.rowView(i), "widened row " + i + " " + mode);

                    final char[] expectedWrapped = new char[shape[2]];

                    for (int j = 0; j < shape[2]; j++) {
                        expectedWrapped[j] = (char) expected[i][j];
                    }

                    assertArrayEquals(expectedWrapped, wrapped.rowView(i), "wrapped row " + i + " " + mode);
                }
            }
        }
    }

    @Test
    public void matrixMultiplyWrapsCorrectlyEvenWhenTheIntProductOverflows() {
        // The Javadoc's example: 46341 * 46341 overflows int, yet the char product still wraps modulo 65536.
        assertTrue((long) 46341 * 46341 > Integer.MAX_VALUE);

        final CharMatrix factor = CharMatrix.wrap(new char[][] { { (char) 46341 } });
        assertEquals((char) (46341L * 46341L), factor.matrixMultiply(factor).get(0, 0));
        assertEquals(46341L * 46341L, factor.matrixMultiplyWidened(factor).get(0, 0));
        assertThrows(ArithmeticException.class, () -> factor.matrixMultiplyExact(factor));
    }

    @Test
    public void matrixMultiplyExactAgreesWithWidenedOrThrows() {
        final Random random = new Random(3131L);

        for (final ParallelMode mode : MODES) {
            Matrices.setParallelMode(mode);

            for (int trial = 0; trial < 40; trial++) {
                final int rows = 1 + random.nextInt(6);
                final int inner = 1 + random.nextInt(5);
                final int columns = 1 + random.nextInt(trial % 4 == 0 ? 3000 : 40);
                final CharMatrix left = randomMatrix(random, rows, inner, 1 + random.nextInt(400));
                final CharMatrix right = randomMatrix(random, inner, columns, 1 + random.nextInt(400));
                final LongMatrix widened = left.matrixMultiplyWidened(right);
                boolean fits = true;

                for (int i = 0; i < rows && fits; i++) {
                    for (final long value : widened.rowView(i)) {
                        if (value > Character.MAX_VALUE) {
                            fits = false;
                            break;
                        }
                    }
                }

                if (fits) {
                    final CharMatrix exact = left.matrixMultiplyExact(right);

                    for (int i = 0; i < rows; i++) {
                        for (int j = 0; j < columns; j++) {
                            assertEquals(widened.get(i, j), exact.get(i, j), mode + " " + i + "," + j);
                        }
                    }
                } else {
                    final ArithmeticException failure = assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right));
                    assertTrue(failure.getMessage().startsWith("char overflow: "), failure.getMessage());
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // random(int, int) now links its sibling factories; pin the documented value range and shapes.
    // ---------------------------------------------------------------------------------------------

    @Test
    public void randomFactoriesKeepShapesAndFullRange() {
        assertEquals(CharMatrix.empty(), CharMatrix.random(0, 0));
        assertEquals(3, CharMatrix.random(0, 3).columnCount());
        assertEquals(3, CharMatrix.random(3, 0).rowCount());

        final CharMatrix narrow = CharMatrix.random(4096, 3);
        boolean sawHighCodeUnit = false;

        for (int i = 0; i < narrow.rowCount(); i++) {
            for (final char value : narrow.rowView(i)) {
                sawHighCodeUnit |= value >= 0x8000;
            }
        }

        assertTrue(sawHighCodeUnit, "12,288 uniform code units should include one in the upper half");

        final CharMatrix first = CharMatrix.random(3, 5, new Random(7L));
        final CharMatrix second = CharMatrix.random(3, 5, new Random(7L));
        assertEquals(first, second);
    }

    private static CharMatrix randomMatrix(final Random random, final int rows, final int columns, final int bound) {
        final char[][] cells = new char[rows][columns];

        for (final char[] row : cells) {
            for (int j = 0; j < columns; j++) {
                row[j] = (char) random.nextInt(bound);
            }
        }

        return CharMatrix.wrap(cells);
    }

    private static long[][] referenceProduct(final CharMatrix left, final CharMatrix right) {
        final int rows = left.rowCount();
        final int inner = left.columnCount();
        final int columns = right.columnCount();
        final long[][] product = new long[rows][columns];

        for (int i = 0; i < rows; i++) {
            for (int j = 0; j < columns; j++) {
                long sum = 0;

                for (int k = 0; k < inner; k++) {
                    sum += (long) left.get(i, k) * right.get(k, j);
                }

                product[i][j] = sum;
            }
        }

        return product;
    }
}
