package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

/**
 * Regression tests for review pass 31 of {@link AbstractMatrix}: chunked {@code appendTo} rendering for destinations other
 * than a {@link StringBuilder}, the object-cell rendering contract, the diagonal length message, and the primitive
 * conversion set described in the class Javadoc.
 */
class AbstractMatrixReviewPass31Test extends MatrixTestSupport {

    private static final String[] PRIMITIVE_TYPES = { "boolean", "byte", "char", "short", "int", "long", "float", "double" };

    /** Records every {@code append} call and keeps each appended {@code CharSequence} by reference. */
    private static final class RecordingAppendable implements Appendable {
        final List<CharSequence> parts = new ArrayList<>();

        @Override
        public Appendable append(final CharSequence csq) {
            parts.add(csq);
            return this;
        }

        @Override
        public Appendable append(final CharSequence csq, final int start, final int end) {
            parts.add(csq.subSequence(start, end).toString());
            return this;
        }

        @Override
        public Appendable append(final char c) {
            parts.add(String.valueOf(c));
            return this;
        }

        String joined() {
            final StringBuilder sb = new StringBuilder();
            parts.forEach(sb::append);
            return sb.toString();
        }
    }

    private static AbstractMatrix<?, ?, ?, ?, ?> randomMatrix(final String type, final int rows, final int columns, final Random rnd) {
        final int r = rows == 0 ? 0 : rows;
        final AbstractMatrix<?, ?, ?, ?, ?> m = switch (type) {
            case "boolean" -> {
                final boolean[][] a = new boolean[r][columns];
                for (final boolean[] row : a) {
                    for (int j = 0; j < columns; j++) {
                        row[j] = rnd.nextBoolean();
                    }
                }
                yield BooleanMatrix.wrap(a);
            }
            case "byte" -> {
                final byte[][] a = new byte[r][columns];
                for (final byte[] row : a) {
                    rnd.nextBytes(row);
                }
                yield ByteMatrix.wrap(a);
            }
            case "char" -> {
                final char[][] a = new char[r][columns];
                final char[] specials = { 'a', 'Z', '\n', '\t', '\'', '\\', (char) 0, (char) 0x7f, (char) 0xd800, (char) 0xffff };
                for (final char[] row : a) {
                    for (int j = 0; j < columns; j++) {
                        row[j] = rnd.nextInt(4) == 0 ? specials[rnd.nextInt(specials.length)] : (char) rnd.nextInt(0x10000);
                    }
                }
                yield CharMatrix.wrap(a);
            }
            case "short" -> {
                final short[][] a = new short[r][columns];
                for (final short[] row : a) {
                    for (int j = 0; j < columns; j++) {
                        row[j] = (short) rnd.nextInt();
                    }
                }
                yield ShortMatrix.wrap(a);
            }
            case "int" -> {
                final int[][] a = new int[r][columns];
                for (final int[] row : a) {
                    for (int j = 0; j < columns; j++) {
                        row[j] = rnd.nextInt(8) == 0 ? Integer.MIN_VALUE : rnd.nextInt();
                    }
                }
                yield IntMatrix.wrap(a);
            }
            case "long" -> {
                final long[][] a = new long[r][columns];
                for (final long[] row : a) {
                    for (int j = 0; j < columns; j++) {
                        row[j] = rnd.nextInt(8) == 0 ? Long.MIN_VALUE : rnd.nextLong();
                    }
                }
                yield LongMatrix.wrap(a);
            }
            case "float" -> {
                final float[][] a = new float[r][columns];
                final float[] specials = { Float.NaN, Float.NEGATIVE_INFINITY, -0.0f, Float.MIN_VALUE, -Float.MAX_VALUE };
                for (final float[] row : a) {
                    for (int j = 0; j < columns; j++) {
                        row[j] = rnd.nextInt(4) == 0 ? specials[rnd.nextInt(specials.length)] : (float) rnd.nextGaussian();
                    }
                }
                yield FloatMatrix.wrap(a);
            }
            default -> {
                final double[][] a = new double[r][columns];
                final double[] specials = { Double.NaN, Double.POSITIVE_INFINITY, -0.0, Double.MIN_NORMAL, -Double.MAX_VALUE };
                for (final double[] row : a) {
                    for (int j = 0; j < columns; j++) {
                        row[j] = rnd.nextInt(4) == 0 ? specials[rnd.nextInt(specials.length)] : rnd.nextGaussian();
                    }
                }
                yield DoubleMatrix.wrap(a);
            }
        };

        // A zero-length outer array cannot carry a column count, so 0 x N shapes come from resize.
        return rows == 0 && columns > 0 ? m.resize(0, columns) : m;
    }

    @Test
    public void testAppendToEveryDestinationMatchesTheRenderingForEveryPrimitiveType() {
        final Random rnd = new Random(31);
        final int[][] shapes = { { 0, 0 }, { 0, 7 }, { 1, 1 }, { 2, 3 }, { 6000, 0 }, { 1, 6000 }, { 300, 40 }, { 3, 2500 } };

        for (final String type : PRIMITIVE_TYPES) {
            for (final int[] shape : shapes) {
                final AbstractMatrix<?, ?, ?, ?, ?> m = randomMatrix(type, shape[0], shape[1], rnd);
                final String expected = m.toMultilineString();
                final String context = type + " " + shape[0] + " x " + shape[1];

                final StringBuilder sb = new StringBuilder("prefix|");
                m.appendTo(sb);
                assertEquals("prefix|" + expected, sb.toString(), context);

                final StringWriter writer = new StringWriter();
                m.appendTo(writer);
                assertEquals(expected, writer.toString(), context);

                final RecordingAppendable recorder = new RecordingAppendable();
                m.appendTo(recorder);
                // The recorder keeps every CharSequence by reference, so a reused staging buffer would corrupt this.
                assertEquals(expected, recorder.joined(), context);
            }
        }
    }

    @Test
    public void testAppendToStagesPrimitiveCellsInFewBoundedImmutableChunks() {
        final Random rnd = new Random(7);

        for (final String type : PRIMITIVE_TYPES) {
            final AbstractMatrix<?, ?, ?, ?, ?> m = randomMatrix(type, 200, 300, rnd);
            final String expected = m.toMultilineString();
            final RecordingAppendable recorder = new RecordingAppendable();

            m.appendTo(recorder);

            assertEquals(expected, recorder.joined(), type);
            // Appending each cell and separator separately made 2 calls per cell (about 120,000 here).
            assertTrue(recorder.parts.size() <= expected.length() / 8192 + 1, type + ": " + recorder.parts.size() + " append calls");

            for (final CharSequence part : recorder.parts) {
                assertInstanceOf(String.class, part, type);
                assertTrue(part.length() > 0 && part.length() < 8192 + 64, type + ": chunk of " + part.length());
            }
        }
    }

    @Test
    public void testAppendToStagesRowsWithoutCellsInChunks() {
        final IntMatrix m = IntMatrix.wrap(new int[20000][0]);
        final String expected = String.join("\n", java.util.Collections.nCopies(20000, "[]"));
        final RecordingAppendable recorder = new RecordingAppendable();

        m.appendTo(recorder);

        assertEquals(expected, recorder.joined());
        assertEquals(expected, m.toMultilineString());
        assertTrue(recorder.parts.size() <= expected.length() / 8192 + 1, recorder.parts.size() + " append calls");
    }

    @Test
    public void testAppendToWrapsTheIOExceptionOfAChunk() {
        final IOException failure = new IOException("disk full");
        final Appendable failing = new Appendable() {
            @Override
            public Appendable append(final CharSequence csq) throws IOException {
                throw failure;
            }

            @Override
            public Appendable append(final CharSequence csq, final int start, final int end) throws IOException {
                throw failure;
            }

            @Override
            public Appendable append(final char c) throws IOException {
                throw failure;
            }
        };

        final UncheckedIOException small = assertThrows(UncheckedIOException.class, () -> IntMatrix.wrap(new int[][] { { 1, 2 } }).appendTo(failing));
        assertSame(failure, small.getCause());

        final UncheckedIOException large = assertThrows(UncheckedIOException.class, () -> DoubleMatrix.wrap(new double[100][1000]).appendTo(failing));
        assertSame(failure, large.getCause());
    }

    @Test
    public void testObjectCellsRenderCyclicArraysSafelyAndStreamCellByCell() {
        final Object[] cyclic = new Object[1];
        cyclic[0] = cyclic;
        final Matrix<Object> m = Matrix.wrap(Object.class, new Object[][] { { cyclic, new int[] { 1, 2 }, null } });
        final String expected = "[[[...]], [1, 2], null]";

        assertEquals(expected, m.toMultilineString());

        final StringBuilder sb = new StringBuilder();
        m.appendTo(sb);
        assertEquals(expected, sb.toString());

        final StringWriter writer = new StringWriter();
        m.appendTo(writer);
        assertEquals(expected, writer.toString());

        // Object cells are not staged: what rendered before a failing toString() has already reached the output.
        final Object bomb = new Object() {
            @Override
            public String toString() {
                throw new IllegalStateException("boom");
            }
        };
        final StringWriter partial = new StringWriter();
        assertThrows(IllegalStateException.class, () -> Matrix.wrap(Object.class, new Object[][] { { "a", bomb, "c" } }).appendTo(partial));
        assertEquals("[a, ", partial.toString());
    }

    @Test
    public void testDiagonalLengthMismatchMessageNamesTheShorterSide() {
        final String expected = "Diagonal array length must equal min(rowCount, columnCount): expected 2 but got 3";

        assertEquals(expected, assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(new int[2][3]).setMainDiagonal(new int[3])).getMessage());
        assertEquals(expected,
                assertThrows(IllegalArgumentException.class, () -> BooleanMatrix.wrap(new boolean[3][2]).setAntiDiagonal(new boolean[3])).getMessage());
        assertEquals(expected,
                assertThrows(IllegalArgumentException.class, () -> Matrix.wrap(String.class, new String[2][3]).setAntiDiagonal(new String[3])).getMessage());
    }

    @Test
    public void testPrimitiveConversionsMatchTheClassJavadoc() {
        assertEquals(Set.of("toIntMatrix"), conversions(BooleanMatrix.class));
        assertEquals(Set.of("toIntMatrix", "toLongMatrix", "toFloatMatrix", "toDoubleMatrix"), conversions(ByteMatrix.class));
        assertEquals(Set.of("toIntMatrix", "toLongMatrix", "toFloatMatrix", "toDoubleMatrix"), conversions(CharMatrix.class));
        assertEquals(Set.of("toIntMatrix", "toLongMatrix", "toFloatMatrix", "toDoubleMatrix"), conversions(ShortMatrix.class));
        assertEquals(Set.of("toLongMatrix", "toFloatMatrix", "toDoubleMatrix"), conversions(IntMatrix.class));
        assertEquals(Set.of("toIntMatrix", "toFloatMatrix", "toDoubleMatrix"), conversions(LongMatrix.class));
        assertEquals(Set.of("toIntMatrix", "toLongMatrix", "toDoubleMatrix"), conversions(FloatMatrix.class));
        assertEquals(Set.of("toIntMatrix", "toLongMatrix", "toFloatMatrix"), conversions(DoubleMatrix.class));
        assertEquals(Set.of(), conversions(Matrix.class));

        final IntMatrix indicators = BooleanMatrix.wrap(new boolean[][] { { true, false }, { false, true } }).toIntMatrix();
        assertArrayEquals(new int[][] { { 1, 0 }, { 0, 1 } }, indicators.unsafeBackingArray());
    }

    private static Set<String> conversions(final Class<?> type) {
        final Set<String> names = new TreeSet<>();

        for (final Method method : type.getDeclaredMethods()) {
            if (Modifier.isPublic(method.getModifiers()) && method.getParameterCount() == 0
                    && method.getName().matches("to(Boolean|Byte|Char|Short|Int|Long|Float|Double)Matrix")) {
                names.add(method.getName());
            }
        }

        return names;
    }
}
