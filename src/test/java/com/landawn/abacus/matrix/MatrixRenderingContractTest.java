package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

/** Shared rendering and output contracts intentionally exercised across matrix implementations. */
class MatrixRenderingContractTest extends MatrixTestSupport {

    @Nested
    class CapacityAndAllocation {

        @Test
        void capacityEstimatesTooLargeForOneStringDoNotWrapIntoSmallerReservations() {
            final StringBuilder builder = new StringBuilder("prefix");
            final int capacity = builder.capacity();
            // A narrowing cast before the range check would reserve another 4,096 characters.
            AbstractMatrix.reserveAdditional(builder, (1L << 32) + 4096);
            AbstractMatrix.reserveAdditional(builder, Long.MAX_VALUE);
            assertEquals(capacity, builder.capacity());
            assertEquals("prefix", builder.toString());
        }

        @Test
        void zeroRowRenderingReservesOnlyBracketsEvenAtMaximumWidth() {
            final Matrix<Object> matrix = Matrix.empty(Object.class, Integer.MAX_VALUE);
            assertEquals(2, matrix.renderingCapacity(true));
            assertEquals(2, matrix.renderingCapacity(false));
            assertEquals("[]", matrix.toString());
            final StringBuilder builder = new StringBuilder(2);
            matrix.appendTo(builder);
            assertEquals("[]", builder.toString());
            assertEquals(2, builder.capacity());
        }

        @Test
        void firstCellFailurePrecedesLargeOutputReservations() {
            final IllegalStateException failure = new IllegalStateException("first cell");
            final class FailingValue {
                @Override
                public String toString() {
                    throw failure;
                }
            }
            final FailingValue failing = new FailingValue();
            final int columns = 1 << 18;
            final Matrix<FailingValue> flat = Matrix.wrap(FailingValue.class, new FailingValue[columns]);
            flat.set(0, 0, failing);
            final Matrix<Object> objects = Matrix.wrap(Object.class, new Object[columns]);
            for (final Object first : new Object[] { failing, new Object[] { "partial", failing } }) {
                objects.set(0, 0, first);
                checkFirstCellFailure(objects, failure);
            }
            checkFirstCellFailure(flat, failure);
        }

        private static void checkFirstCellFailure(final Matrix<?> matrix, final IllegalStateException failure) {
            final StringBuilder out = new StringBuilder("prefix ");
            final int capacity = out.capacity();
            assertSame(failure, assertThrows(IllegalStateException.class, () -> matrix.appendTo(out)));
            assertEquals("prefix [", out.toString());
            assertEquals(capacity, out.capacity());

            // Exercise both private builders before measuring to keep class loading out of the check.
            final Runnable render = () -> {
                assertSame(failure, assertThrows(IllegalStateException.class, matrix::toString));
                assertSame(failure, assertThrows(IllegalStateException.class, matrix::toMultilineString));
            };
            render.run();
            if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean && bean.isThreadAllocatedMemorySupported()
                    && bean.isThreadAllocatedMemoryEnabled()) {
                final long start = bean.getCurrentThreadAllocatedBytes();
                render.run();
                final long bytes = bean.getCurrentThreadAllocatedBytes() - start;
                assertTrue(bytes < 65536, "Allocated " + bytes + " bytes before reporting the first cell failure");
            }
        }

        @Test
        void firstCellIsRenderedOnceAndCountsTowardsCompletedRowCapacity() {
            final AtomicInteger calls = new AtomicInteger();
            final Object first = new Object() {
                @Override
                public String toString() {
                    calls.incrementAndGet();
                    return "first";
                }
            };
            final int width = 50000;
            final Matrix<Object> matrix = Matrix.empty(Object.class).resize(2, width, "");
            matrix.set(0, 0, new Object[] { first });
            final StringBuilder out = new StringBuilder("before ");
            matrix.appendTo(out);
            final String suffix = ", ".repeat(width - 1) + "]";
            assertEquals("before [[first]" + suffix + "\n[" + suffix, out.toString());
            assertEquals(out.length(), out.capacity());
            assertEquals(1, calls.get());
            assertEquals("[[[first]" + suffix + ", [" + suffix + "]", matrix.toString());
            assertEquals(2, calls.get());
            assertEquals(out.substring("before ".length()), matrix.toMultilineString());
            assertEquals(3, calls.get());
        }

        @Test
        void finalFloatingPointValuesDoNotDoubleLargePreSizedBuilders() {
            final int columns = 100000;
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : List.of(FloatMatrix.wrap(new float[columns]), DoubleMatrix.wrap(new double[columns]))) {
                // A single row of zeros needs "0.0" plus two separator or bracket characters per cell.
                final int size = columns * 5;
                final StringBuilder output = new StringBuilder(size);
                matrix.appendTo(output);
                assertEquals(size, output.length());
                assertEquals(size, output.capacity());
                assertEquals(output.toString(), matrix.toMultilineString());
            }
        }

        @Test
        void primitiveArraysRenderIntoPreSizedBuilderWithoutPerCellStrings() {
            final Object values = new int[] { 1, -2, 3 };
            for (final Object cell : new Object[] { values, new Object[] { values } }) {
                final Matrix<Object> matrix = Matrix.empty(Object.class).resize(1, 8192, cell);
                final String expected = Arrays.deepToString(matrix.rowView(0));
                final StringBuilder output = new StringBuilder(expected.length());
                matrix.appendTo(output);
                assertEquals(expected, output.toString());
                output.setLength(0);
                if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean && bean.isThreadAllocatedMemorySupported()
                        && bean.isThreadAllocatedMemoryEnabled()) {
                    final long start = bean.getCurrentThreadAllocatedBytes();
                    matrix.appendTo(output);
                    final long bytes = bean.getCurrentThreadAllocatedBytes() - start;
                    assertTrue(bytes < 65536, "Allocated " + bytes + " bytes for primitive array cells");
                    assertEquals(expected, output.toString());
                    assertEquals(expected.length(), output.capacity());
                }
            }
        }

        @Test
        void preSizedBuilderAvoidsStringAllocationPerBoxedNumber() {
            final Matrix<Integer> numbers = Matrix.empty(Integer.class).resize(1, 8192, 12345678);
            final String expected = Arrays.toString(numbers.rowView(0));
            final StringBuilder output = new StringBuilder(expected.length());
            numbers.appendTo(output);
            assertEquals(expected, output.toString());
            output.setLength(0);

            if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean && bean.isThreadAllocatedMemorySupported()
                    && bean.isThreadAllocatedMemoryEnabled()) {
                final long before = bean.getCurrentThreadAllocatedBytes();
                numbers.appendTo(output);
                final long allocated = bean.getCurrentThreadAllocatedBytes() - before;
                assertTrue(allocated < 65536, "Allocated " + allocated + " bytes rendering boxed integers");
                assertEquals(expected, output.toString());
            }
        }

        @Test
        void appendToNeverGrowsABuilderSizedForTheExactRendering() {
            // Every element renders as one character, so the rendering is exactly 3 * elementCount + rowCount - 1 characters:
            // a builder with that capacity must not grow.
            final Object[][] cases = { { IntMatrix.wrap(new int[1][100_000]), 300_000 }, { IntMatrix.wrap(new int[3][2]), 20 },
                    { LongMatrix.wrap(new long[2][5]), 31 }, { ShortMatrix.wrap(new short[4][3]), 39 }, { ByteMatrix.wrap(new byte[2][2]), 13 },
                    // N x 0: every row renders as "[]", so 3 * rowCount - 1 characters.
                    { IntMatrix.wrap(new int[2][0]), 5 }, { DoubleMatrix.wrap(new double[1000][0]), 2999 } };

            for (final Object[] c : cases) {
                final AbstractMatrix<?, ?, ?, ?, ?> m = (AbstractMatrix<?, ?, ?, ?, ?>) c[0];
                final int length = (Integer) c[1];
                final StringBuilder sb = new StringBuilder(length);
                m.appendTo(sb);
                assertEquals(length, sb.length(), m.rowCount() + " x " + m.columnCount());
                assertEquals(length, sb.capacity(), m.rowCount() + " x " + m.columnCount() + " grew the builder");
            }

            // A generic element can render as "", so only brackets, separators and line breaks are certain:
            // 2 * elementCount + rowCount - 1 characters, exactly, for empty strings.
            final String[][] wideEmpty = new String[1][100_000];
            final String[][] smallEmpty = new String[3][4];
            Arrays.fill(wideEmpty[0], "");
            for (final String[] row : smallEmpty) {
                Arrays.fill(row, "");
            }

            for (final Object[] c : new Object[][] { { Matrix.wrap(String.class, wideEmpty), 200_000 }, { Matrix.wrap(String.class, smallEmpty), 26 },
                    { Matrix.wrap(String.class, new String[1000][0]), 2999 } }) {
                final Matrix<?> m = (Matrix<?>) c[0];
                final int length = (Integer) c[1];
                final StringBuilder sb = new StringBuilder(length);
                m.appendTo(sb);
                assertEquals(length, sb.length(), "String " + m.rowCount() + " x " + m.columnCount());
                assertEquals(length, sb.capacity(), "String " + m.rowCount() + " x " + m.columnCount() + " grew the builder");
            }

            // The bound is the exact minimum, not merely a safe one: rendering a minimum-width matrix into an empty builder
            // reserves exactly the final length in one step (ensureCapacity grants exactly what is asked above 34 characters), so
            // an undercount anywhere, such as ignoring the "[]" of zero-column rows, shows up as growth.
            final String[][] tallEmpty = new String[40][3];
            for (final String[] row : tallEmpty) {
                Arrays.fill(row, "");
            }

            for (final AbstractMatrix<?, ?, ?, ?, ?> m : new AbstractMatrix<?, ?, ?, ?, ?>[] { IntMatrix.wrap(new int[1][100_000]),
                    IntMatrix.wrap(new int[1000][0]), LongMatrix.wrap(new long[20][5]), CharMatrix.wrap(new char[1000][0]),
                    Matrix.wrap(String.class, new String[1000][0]), Matrix.wrap(String.class, wideEmpty), Matrix.wrap(String.class, tallEmpty) }) {
                final StringBuilder sb = new StringBuilder();
                m.appendTo(sb);
                assertTrue(sb.length() > 34, "case too small to pin the bound");
                assertEquals(sb.length(), sb.capacity(), m.rowCount() + " x " + m.columnCount() + " (" + m.getClass().getSimpleName() + ")");
            }
        }
    }

    @Nested
    class PrimitiveAndBoxedFormatting {

        @Test
        void primitiveRenderingPreservesSpecialValuesAndRowSeparators() {
            final List<AbstractMatrix<?, ?, ?, ?, ?>> matrices = List.of(BooleanMatrix.wrap(new boolean[] { true }, new boolean[] { false }),
                    ByteMatrix.wrap(new byte[] { Byte.MIN_VALUE }, new byte[] { Byte.MAX_VALUE }), CharMatrix.wrap(new char[] { '\n' }, new char[] { '\'' }),
                    ShortMatrix.wrap(new short[] { Short.MIN_VALUE }, new short[] { Short.MAX_VALUE }),
                    IntMatrix.wrap(new int[] { 0 }, new int[] { Integer.MIN_VALUE }), LongMatrix.wrap(new long[] { 0 }, new long[] { Long.MAX_VALUE }),
                    FloatMatrix.wrap(new float[] { -0.0f }, new float[] { Float.NaN }),
                    DoubleMatrix.wrap(new double[] { Double.NEGATIVE_INFINITY }, new double[] { Double.POSITIVE_INFINITY }));
            final String[] rows = { "[true]\n[false]", "[-128]\n[127]", "['\\n']\n['\\'']", "[-32768]\n[32767]", "[0]\n[-2147483648]",
                    "[0]\n[9223372036854775807]", "[-0.0]\n[NaN]", "[-Infinity]\n[Infinity]" };

            for (int i = 0; i < matrices.size(); i++) {
                final AbstractMatrix<?, ?, ?, ?, ?> matrix = matrices.get(i);
                assertEquals(rows[i], matrix.toMultilineString());
                assertEquals("[" + rows[i].replace("\n", ", ") + "]", matrix.toString());
                final StringBuilder output = new StringBuilder(rows[i].length() + 1).append('#');
                matrix.appendTo(output);
                assertEquals("#" + rows[i], output.toString());
                assertEquals(output.length(), output.capacity());
            }
        }

        @Test
        void appendToRendersSameTextAsToMultilineStringAcrossMatrixTypes() {
            final List<AbstractMatrix<?, ?, ?, ?, ?>> matrices = List.of(
                    DoubleMatrix.wrap(new double[][] { { Double.NaN, -0.0, 1e10, Double.MIN_VALUE }, { Double.NEGATIVE_INFINITY, 1e-7, 100.0, 0.1 } }),
                    FloatMatrix.wrap(new float[][] { { Float.NaN, -0.0f, 1e10f, Float.MIN_VALUE, 1.1f, 16777217f } }),
                    LongMatrix.wrap(new long[][] { { Long.MIN_VALUE, Long.MAX_VALUE }, { 0, -1 } }),
                    IntMatrix.wrap(new int[][] { { Integer.MIN_VALUE, Integer.MAX_VALUE, 0 } }), ShortMatrix.wrap(new short[][] { { -32768, 32767 } }),
                    ByteMatrix.wrap(new byte[][] { { -128, 127 } }), BooleanMatrix.wrap(new boolean[][] { { true, false }, { false, true } }),
                    CharMatrix.wrap(new char[][] { { '\n', 'a', (char) 39, (char) 0 } }),
                    Matrix.wrap(Object.class, new Object[][] { { null, new int[] { 1, 2 }, "x", 1.5f } }), IntMatrix.wrap(new int[3][0]), IntMatrix.empty());

            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : matrices) {
                final StringBuilder sb = new StringBuilder();
                matrix.appendTo(sb);
                assertEquals(matrix.toMultilineString(), sb.toString());
            }

            final StringBuilder sb = new StringBuilder();
            DoubleMatrix.wrap(new double[][] { { 1, -0.0 }, { Double.NaN, 2.5 } }).appendTo(sb);
            assertEquals("[1.0, -0.0]\n[NaN, 2.5]", sb.toString());
        }

        @Test
        void emptyRowsEndingAtChunkBoundaryHaveNoExtraSeparator() {
            // 2,731 pairs of brackets and 2,730 newlines fill exactly 8,192 characters.
            final IntMatrix matrix = IntMatrix.wrap(new int[2731][0]);
            final StringWriter output = new StringWriter();
            matrix.appendTo(output);
            assertEquals("[]\n".repeat(2730) + "[]", output.toString());
        }

        @Test
        void boxedCellsPreserveJavaFormattingAndExactBuilderCapacity() {
            final Object[] values = { null, "value", true, false, '\u03c0', Byte.MIN_VALUE, Short.MAX_VALUE, Integer.MIN_VALUE, Long.MAX_VALUE, Double.NaN,
                    Float.NEGATIVE_INFINITY, -0.0f, -0.0d };
            for (final Object[] row : new Object[][] { values, { values }, { 0.1f }, { 1.25d } }) {
                final Matrix<Object> matrix = Matrix.wrap(Object.class, row);
                final String expected = Arrays.deepToString(row);
                assertEquals("[" + expected + "]", matrix.toString());
                assertEquals(expected, matrix.toMultilineString());

                final StringBuilder builder = new StringBuilder(expected.length());
                matrix.appendTo(builder);
                assertEquals(expected, builder.toString());
                assertEquals(expected.length(), builder.capacity());

                final StringWriter writer = new StringWriter();
                matrix.appendTo(writer);
                assertEquals(expected, writer.toString());
            }
        }

        /** Records every append as one token, so the exact call sequence (and therefore partial output) can be compared. */
        private static final class RecordingAppendable implements Appendable {
            final List<String> tokens = new ArrayList<>();
            int remainingBeforeFailure;

            RecordingAppendable(final int failAfter) {
                remainingBeforeFailure = failAfter;
            }

            private Appendable record(final String token) throws IOException {
                if (remainingBeforeFailure-- == 0) {
                    throw new IOException("append " + tokens.size());
                }

                tokens.add(token);
                return this;
            }

            @Override
            public Appendable append(final CharSequence csq) throws IOException {
                return record("s:" + csq);
            }

            @Override
            public Appendable append(final CharSequence csq, final int start, final int end) throws IOException {
                return record("s:" + csq.subSequence(start, end));
            }

            @Override
            public Appendable append(final char c) throws IOException {
                return record("c:" + c);
            }
        }

        private static String joined(final List<String> tokens) {
            final StringBuilder sb = new StringBuilder();
            tokens.forEach(token -> sb.append(token, 2, token.length()));
            return sb.toString();
        }

        @Test
        void charAndObjectRowsRenderLikeTheElementByElementPath() {
            final char[][] everyCodeUnit = new char[256][256];

            for (int c = 0; c <= Character.MAX_VALUE; c++) {
                everyCodeUnit[c >>> 8][c & 0xff] = (char) c;
            }

            final CharMatrix chars = CharMatrix.wrap(everyCodeUnit);
            final StringBuilder rendered = new StringBuilder();
            chars.appendTo(rendered);
            assertEquals(chars.toMultilineString(), rendered.toString());

            final CharMatrix smallChars = CharMatrix.wrap(new char[][] { { 'a', '\n', (char) 0 }, { '\'', '\\', (char) 0xd800 } });
            final Matrix<Object> objects = Matrix.wrap(Object.class, new Object[][] { { 1, null, "x" }, { new int[] { 2 }, 3.5, 'c' } });

            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : List.<AbstractMatrix<?, ?, ?, ?, ?>> of(smallChars, objects, CharMatrix.empty(),
                    CharMatrix.wrap(new char[2][0]))) {
                final String expected = matrix.toMultilineString();

                final StringBuilder sb = new StringBuilder();
                matrix.appendTo(sb);
                assertEquals(expected, sb.toString());

                final RecordingAppendable actual = new RecordingAppendable(-1);
                matrix.appendTo(actual);
                assertEquals(expected, joined(actual.tokens));

                if (matrix instanceof CharMatrix && matrix.rowCount() > 0) {
                    // Primitive rows reach an Appendable other than a StringBuilder in staged chunks (a single append for a
                    // rendering this small), so the text and the wrapped failure are compared rather than the call sequence.
                    assertEquals(1, actual.tokens.size());

                    final UncheckedIOException failure = assertThrows(UncheckedIOException.class, () -> matrix.appendTo(new RecordingAppendable(0)));
                    assertEquals("append 0", failure.getCause().getMessage());
                    continue;
                }

                final List<String> expectedTokens = actual.tokens;
                for (int failAfter = 0; failAfter <= expectedTokens.size(); failAfter++) {
                    final RecordingAppendable failing = new RecordingAppendable(failAfter);

                    if (failAfter == expectedTokens.size()) {
                        matrix.appendTo(failing);
                        assertEquals(expectedTokens, failing.tokens);
                    } else {
                        final UncheckedIOException failure = assertThrows(UncheckedIOException.class, () -> matrix.appendTo(failing));
                        assertEquals("append " + failAfter, failure.getCause().getMessage());
                        assertEquals(expectedTokens.subList(0, failAfter), failing.tokens, "partial output before append " + failAfter);
                    }
                }
            }
        }

        @Test
        void directEqualsHashCodeToStringAndAppendToMatchDeepArraysContracts() {
            final List<AbstractMatrix<?, ?, ?, ?, ?>> nonCharPrimitives = List.of(BooleanMatrix.wrap(new boolean[][] { { true, false }, { false, true } }),
                    BooleanMatrix.empty(), BooleanMatrix.wrap(new boolean[2][0]), BooleanMatrix.empty().resize(0, 3),
                    ByteMatrix.wrap(new byte[][] { { Byte.MIN_VALUE, 0, Byte.MAX_VALUE } }),
                    ShortMatrix.wrap(new short[][] { { Short.MIN_VALUE, 0, Short.MAX_VALUE } }),
                    IntMatrix.wrap(new int[][] { { Integer.MIN_VALUE, 0, Integer.MAX_VALUE } }),
                    LongMatrix.wrap(new long[][] { { Long.MIN_VALUE, 0L, Long.MAX_VALUE } }),
                    FloatMatrix.wrap(new float[][] { { Float.NaN, -0.0f, Float.POSITIVE_INFINITY, 1.5f } }),
                    DoubleMatrix.wrap(new double[][] { { Double.NaN, -0.0d, Double.NEGATIVE_INFINITY, 2.5d } }));

            for (final AbstractMatrix<?, ?, ?, ?, ?> m : nonCharPrimitives) {
                final Object[] backing = m.unsafeBackingArray();

                if (m.rowCount() > 0 || m.columnCount() == 0) {
                    assertEquals(Arrays.deepHashCode(backing), m.hashCode(), m.getClass().getSimpleName());
                } else {
                    assertEquals(961 + m.columnCount(), m.hashCode(), m.getClass().getSimpleName());
                }

                assertEquals(Arrays.deepToString(backing), m.toString(), m.getClass().getSimpleName());
                assertEquals(m, m.copy(), m.getClass().getSimpleName());

                final StringBuilder sb = new StringBuilder();
                final StringWriter writer = new StringWriter();
                m.appendTo(sb);
                m.appendTo(writer);
                assertEquals(m.toMultilineString(), sb.toString(), m.getClass().getSimpleName());
                assertEquals(m.toMultilineString(), writer.toString(), m.getClass().getSimpleName());
            }

            // CharMatrix escapedString & appendTo consistency.
            final CharMatrix cm = CharMatrix.wrap(new char[][] { { 'a', '\'', '\\', '\n', '\0', '\uD800' } });
            final StringBuilder csb = new StringBuilder();
            final StringWriter cwriter = new StringWriter();
            cm.appendTo(csb);
            cm.appendTo(cwriter);
            assertEquals(cm.toMultilineString(), csb.toString());
            assertEquals(cm.toMultilineString(), cwriter.toString());
            assertEquals(Arrays.deepHashCode(cm.unsafeBackingArray()), cm.hashCode());
        }
    }

    @Nested
    class NestedArraysAndCycles {

        private static void assertRendering(final Matrix<Object> matrix, final String cell) {
            final String row = "[" + cell + "]";
            assertEquals("[" + row + "]", matrix.toString());
            assertEquals(row, matrix.toMultilineString());
            final StringBuilder out = new StringBuilder();
            matrix.appendTo(out);
            assertEquals(row, out.toString());
        }

        @Test
        void deepChainsAndCyclesRenderAtSameDepthAsEqualityAndHashing() {
            final int depth = 20_000;
            final Object[] leaf = { 17 };
            Object[] cell = leaf;
            for (int i = 1; i < depth; i++) {
                cell = new Object[] { cell };
            }

            final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[] { cell });
            assertRendering(matrix, "[".repeat(depth) + "17" + "]".repeat(depth));
            leaf[0] = cell;
            assertRendering(matrix, "[".repeat(depth) + "[...]" + "]".repeat(depth));
        }

        @Test
        void siblingReferencesAndAllPrimitiveArrayTypesFormatLikeArraysDeepToString() {
            final Object[] child = { null, new Object[0], new boolean[] { true }, new byte[] { -1 }, new char[] { 'x', '\n' }, new short[] { 2 },
                    new int[] { 3 }, new long[] { 4 }, new float[] { -0f }, new double[] { Double.NaN } };
            final Object[] cell = { child, null, child, new Object[] { child, "tail" } };
            cell[1] = cell;
            assertRendering(Matrix.wrap(Object.class, new Object[] { cell }), Arrays.deepToString(cell));
        }

        @Test
        void directAndNestedPrimitiveArrayCellsMatchJavaFormattingOnAllDestinations() {
            final Object[] row = { new boolean[] { false, true }, new byte[] { Byte.MIN_VALUE, Byte.MAX_VALUE }, new char[] { 'a', '\n', '\'', '\u03c0' },
                    new short[] { Short.MIN_VALUE, Short.MAX_VALUE }, new int[] { Integer.MIN_VALUE, Integer.MAX_VALUE },
                    new long[] { Long.MIN_VALUE, Long.MAX_VALUE }, new float[] { -0f, Float.NaN, Float.NEGATIVE_INFINITY },
                    new double[] { -0d, Double.NaN, Double.POSITIVE_INFINITY }, new int[0] };
            final Object[] nested = { row };
            final Matrix<Object> matrix = Matrix.wrap(Object.class, row);
            final String expected = Arrays.deepToString(row);
            assertEquals("[" + expected + "]", matrix.toString());
            assertEquals(expected, matrix.toMultilineString());
            assertRendering(Matrix.wrap(Object.class, nested), expected);

            final StringWriter output = new StringWriter();
            matrix.appendTo(output);
            assertEquals(expected, output.toString());
            final StringBuilder builder = new StringBuilder(expected.length());
            matrix.appendTo(builder);
            assertEquals(expected, builder.toString());
            assertEquals(expected.length(), builder.capacity());
            // CharMatrix alone quotes each character and escapes control characters.
            assertEquals("[['a', '\\n', '\\'', '\\u03C0']]", CharMatrix.wrap((char[]) row[2]).toString());
        }

        @Test
        void rowCyclesAreDistinguishedFromCellCycles() {
            final Object[] row = { null };
            row[0] = row;
            final Matrix<Object> matrix = Matrix.wrap(Object.class, row);
            assertEquals("[[[...]]]", matrix.toString());
            assertEquals("[[[...]]]", matrix.toMultilineString());
            assertEquals("[[[[...]]]]", matrix.copy().toString());
        }

        @Test
        void onlyMultilineOutputFormatsArraysInsideCollections() {
            final Object cell = Collections.singletonList(new int[] { 1, 2 });
            final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[][] { { cell, new int[] { 3 } } });

            assertEquals("[[" + cell + ", [3]]]", matrix.toString());
            final StringBuilder output = new StringBuilder();
            matrix.appendTo(output);
            assertEquals("[[[1, 2]], [3]]", output.toString());
        }
    }

    @Nested
    class ConsolePrinting {

        @Test
        @ResourceLock(Resources.SYSTEM_OUT)
        void printingLargePrimitiveMatricesPreservesSeparatorsAndFailureBehavior() {
            final CharMatrix matrix = CharMatrix.wrap(new char[3][4000]);
            matrix.set(1, 0, '\n');
            matrix.set(2, 3999, '\u03c0');
            final String expected = matrix.toMultilineString() + System.lineSeparator();
            final PrintStream original = System.out;
            final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (PrintStream output = new PrintStream(bytes, false, StandardCharsets.UTF_8)) {
                System.setOut(output);
                matrix.println();
                final Object bad = new Object() {
                    @Override
                    public String toString() {
                        throw new IllegalStateException();
                    }
                };
                final Matrix<Object> objects = Matrix.wrap(Object.class, new Object[][] { { "before", bad } });
                assertThrows(IllegalStateException.class, objects::println);
            } finally {
                System.setOut(original);
            }
            assertEquals(expected, bytes.toString(StandardCharsets.UTF_8));
        }

        @Test
        @ResourceLock(Resources.SYSTEM_OUT)
        void concurrentPrintlnCannotSplitChunkedMatrixOrTrailingNewline() throws InterruptedException {
            final IntMatrix matrix = IntMatrix.wrap(new int[1][100_000]);
            final String expected = matrix.toMultilineString() + System.lineSeparator() + "marker" + System.lineSeparator();
            final CountDownLatch firstWrite = new CountDownLatch(1);
            final CountDownLatch printing = new CountDownLatch(1);
            final ByteArrayOutputStream bytes = new ByteArrayOutputStream() {
                @Override
                public void write(final byte[] b, final int off, final int len) {
                    super.write(b, off, len);
                    if (firstWrite.getCount() != 0) {
                        // Start the competing println while the first chunk still owns the stream lock.
                        firstWrite.countDown();
                        try {
                            assertTrue(printing.await(10, TimeUnit.SECONDS));
                        } catch (final InterruptedException e) {
                            throw new AssertionError(e);
                        }
                    }
                }
            };
            final PrintStream original = System.out;
            try (PrintStream output = new PrintStream(bytes, false, StandardCharsets.UTF_8)) {
                System.setOut(output);
                final Thread other = Thread.ofPlatform().daemon().start(() -> {
                    try {
                        if (firstWrite.await(10, TimeUnit.SECONDS)) {
                            printing.countDown();
                            output.println("marker");
                        }
                    } catch (final InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
                matrix.println();
                other.join();
            } finally {
                System.setOut(original);
            }
            assertEquals(expected, bytes.toString(StandardCharsets.UTF_8));
        }

        @Test
        @ResourceLock(Resources.SYSTEM_OUT)
        void printStreamSubclassReceivesCompleteRendering() {
            final IntMatrix matrix = IntMatrix.wrap(new int[2][4096]);
            final PrintStream original = System.out;
            final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (PrintStream output = new PrintStream(bytes, false, StandardCharsets.UTF_8) {
                @Override
                public void println(final String text) {
                    super.println("captured " + text);
                }
            }) {
                System.setOut(output);
                matrix.println();
            } finally {
                System.setOut(original);
            }
            assertEquals("captured " + matrix.toMultilineString() + System.lineSeparator(), bytes.toString(StandardCharsets.UTF_8));
        }
    }
}
