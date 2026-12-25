package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BinaryOperator;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.landawn.abacus.util.LongList;
import com.landawn.abacus.util.Sheet;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.u.OptionalLong;
import com.landawn.abacus.util.stream.LongIteratorEx;
import com.landawn.abacus.util.stream.LongStream;
import com.landawn.abacus.util.stream.ObjIteratorEx;

class LongMatrixTest extends MatrixTestSupport {

    /** One column (packed or not), narrow rows, and rows wider than one accumulator chunk. */
    private static final int[] EXACT_MULTIPLY_RESULT_COLUMNS = { 1, 2, 9, Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH + 3 };

    /** Enough failing calls for the JIT compiler to replace a hot {@code Math.xxxExact} exception with a shared one. */
    private static final int HOT_CALLS = 40_000;

    /** The number of cells that addExact and subtractExact compute between two overflow checks. */
    private static final int ELEMENTWISE_CHUNK = 16384;

    private static final long[] LONG_BOUNDARY_VALUES = { Long.MIN_VALUE, Long.MIN_VALUE + 1, Long.MIN_VALUE / 2 - 1, Long.MIN_VALUE / 2, -2L, -1L, 0L, 1L, 2L,
            Long.MAX_VALUE / 2, Long.MAX_VALUE / 2 + 1, Long.MAX_VALUE - 1, Long.MAX_VALUE };

    private static final long[][] STREAM_DATA = { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L }, { 10L, 11L, 12L } };

    @SuppressWarnings("unchecked")
    private static <T> T under(final ParallelMode mode, final Supplier<T> supplier) {
        final Object[] result = new Object[1];
        Matrices.runWithParallelMode(mode, () -> result[0] = supplier.get());
        return (T) result[0];
    }

    private static com.sun.management.ThreadMXBean allocationBeanOrNull() {
        final java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();

        if (bean instanceof com.sun.management.ThreadMXBean sun && sun.isThreadAllocatedMemorySupported() && sun.isThreadAllocatedMemoryEnabled()) {
            return sun;
        }

        return null;
    }

    private static long allocatedBytes(final com.sun.management.ThreadMXBean threads, final Runnable action) {
        final long before = threads.getCurrentThreadAllocatedBytes();
        action.run();
        return threads.getCurrentThreadAllocatedBytes() - before;
    }

    private static BooleanSupplier cancelOnCheck(final AtomicBoolean flag, final int triggerCheck) {
        final AtomicInteger checks = new AtomicInteger();
        return () -> {
            if (checks.incrementAndGet() >= triggerCheck) {
                flag.set(true);
            }
            return flag.get();
        };
    }

    /** Exact reference: the mathematical dot product, or null if any finished cell leaves the long range. */
    private static long[][] referenceExactProduct(final long[][] left, final long[][] right, final int inner, final int columns) {
        final BigInteger min = BigInteger.valueOf(Long.MIN_VALUE);
        final BigInteger max = BigInteger.valueOf(Long.MAX_VALUE);
        final long[][] result = new long[left.length][columns];

        for (int i = 0; i < left.length; i++) {
            for (int j = 0; j < columns; j++) {
                BigInteger sum = BigInteger.ZERO;

                for (int k = 0; k < inner; k++) {
                    sum = sum.add(BigInteger.valueOf(left[i][k]).multiply(BigInteger.valueOf(right[k][j])));
                }

                if (sum.compareTo(min) < 0 || sum.compareTo(max) > 0) {
                    return null;
                }

                result[i][j] = sum.longValueExact();
            }
        }

        return result;
    }

    private static void assertExactProductMatchesReference(final String label, final long[][] left, final long[][] right, final int inner, final int columns) {
        final long[][] expected = referenceExactProduct(left, right, inner, columns);
        // wrap canonicalizes a rowless array to 0 x 0, while random keeps the 0 x N shape the product needs.
        final LongMatrix l = left.length == 0 ? LongMatrix.random(0, inner, new Random(0)) : LongMatrix.wrap(left);
        final LongMatrix r = inner == 0 ? LongMatrix.random(0, columns, new Random(0)) : LongMatrix.wrap(right);

        if (expected == null) {
            assertThrows(ArithmeticException.class, () -> l.matrixMultiplyExact(r), label);
        } else {
            final LongMatrix actual = l.matrixMultiplyExact(r);
            assertEquals(left.length, actual.rowCount(), label);
            assertEquals(columns, actual.columnCount(), label);

            for (int i = 0; i < expected.length; i++) {
                assertArrayEquals(expected[i], actual.rowView(i), label + " row " + i);
            }
        }
    }

    private static long[][] randomRows(final Random rnd, final int rowCount, final int columnCount) {
        final long[][] rows = new long[rowCount][columnCount];

        for (final long[] row : rows) {
            for (int j = 0; j < columnCount; j++) {
                row[j] = rnd.nextLong();
            }
        }

        return rows;
    }

    /** The product in wrapping {@code long} arithmetic, ascending inner index. */
    private static long[][] wrappingProduct(final long[][] left, final long[][] right) {
        final int innerCount = right.length;
        final int resultColumnCount = right[0].length;
        final long[][] result = new long[left.length][resultColumnCount];

        for (int i = 0; i < left.length; i++) {
            for (int j = 0; j < resultColumnCount; j++) {
                long sum = 0;

                for (int k = 0; k < innerCount; k++) {
                    sum += left[i][k] * right[k][j];
                }

                result[i][j] = sum;
            }
        }

        return result;
    }

    private static List<long[]> streamArrays(final List<LongStream> streams) {
        return streams.stream().map(LongStream::toArray).toList();
    }

    private static void assertStreamRows(final long[][] expected, final List<long[]> actual) {
        assertEquals(expected.length, actual.size());

        for (int i = 0; i < expected.length; i++) {
            assertArrayEquals(expected[i], actual.get(i));
        }
    }

    private static void assertMessageStaysWhenHot(final int calls, final Supplier<LongMatrix> operation) {
        for (int i = 0; i < calls; i++) {
            String message = "no exception";

            try {
                operation.get();
            } catch (final ArithmeticException e) {
                message = e.getMessage();
            }

            // Not assertEquals on every call: the loop has to be hot.
            if (!"long overflow".equals(message)) {
                assertEquals("long overflow", message, "call " + i);
            }
        }
    }

    private static void assertLastCell(final BigInteger exact, final int columnCount, final BinaryOperator<LongMatrix> operation, final long x, final long y) {
        final LongMatrix left = rowWithLast(columnCount, x);
        final LongMatrix right = rowWithLast(columnCount, y);

        for (final ParallelMode mode : ParallelMode.values()) {
            Matrices.runWithParallelMode(mode, () -> {
                final Supplier<String> operands = () -> x + ", " + y + " in column " + (columnCount - 1) + " " + mode;

                if (exact.bitLength() > 63) {
                    assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> operation.apply(left, right), operands).getMessage());
                } else {
                    assertEquals(exact.longValue(), operation.apply(left, right).get(0, columnCount - 1), operands);
                }
            });
        }
    }

    private static LongMatrix rowWithLast(final int columnCount, final long last) {
        final long[][] rows = new long[1][columnCount];
        rows[0][columnCount - 1] = last;
        return LongMatrix.wrap(rows);
    }

    private static LongMatrix filled(final int rows, final int columns, final long value) {
        final LongMatrix matrix = LongMatrix.empty().resize(rows, columns);
        matrix.fill(value);
        return matrix;
    }

    /**
     * Returns operands whose inner terms come in pairs that cancel, after the first half has built up a large sum, plus
     * one last term that leaves each cell at or near the limits of {@code long}, on either side.
     */
    private static long[][][] cancellingOperands(final int rows, final int pairs, final int columns, final int leftBits, final int rightBits,
            final Random random) {
        final long[][] left = new long[rows][2 * pairs + 1];
        final long[][] right = new long[2 * pairs + 1][columns];

        for (int k = 0; k < pairs; k++) {
            for (final long[] row : left) {
                row[k] = (random.nextInt(4) == 0 ? -1L : 1L) * (Long.MAX_VALUE >> (63 - leftBits));
                row[k + pairs] = -row[k];
            }

            for (int j = 0; j < columns; j++) {
                right[k][j] = Long.MIN_VALUE >> (63 - rightBits);
                right[k + pairs][j] = right[k][j];
            }
        }

        final boolean overflow = random.nextInt(4) == 0;

        for (final long[] row : left) {
            row[2 * pairs] = -1L;
        }

        for (int j = 0; j < columns; j++) {
            right[2 * pairs][j] = overflow && j == columns - 1 ? Long.MIN_VALUE : random.nextBoolean() ? Long.MAX_VALUE : -Long.MAX_VALUE;
        }

        return new long[][][] { left, right };
    }

    private static void assertExactProductMatchesBigInteger(final long[][][] operands) {
        final long[][] left = operands[0];
        final long[][] right = operands[1];
        final long[][] expected = new long[left.length][right[0].length];
        boolean overflow = false;

        for (int i = 0; i < left.length; i++) {
            for (int j = 0; j < right[0].length; j++) {
                BigInteger sum = BigInteger.ZERO;

                for (int k = 0; k < right.length; k++) {
                    sum = sum.add(BigInteger.valueOf(left[i][k]).multiply(BigInteger.valueOf(right[k][j])));
                }

                expected[i][j] = sum.longValue();
                overflow |= sum.bitLength() > 63;
            }
        }

        final boolean expectOverflow = overflow;
        final String shape = left.length + " x " + right.length + " x " + right[0].length + " from " + Arrays.toString(left[0]);
        final LongMatrix a = LongMatrix.wrap(left);
        final LongMatrix b = LongMatrix.wrap(right);

        for (final ParallelMode mode : ParallelMode.values()) {
            Matrices.runWithParallelMode(mode, () -> {
                if (expectOverflow) {
                    assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> a.matrixMultiplyExact(b), shape).getMessage());
                } else {
                    final LongMatrix product = a.matrixMultiplyExact(b);

                    for (int i = 0; i < expected.length; i++) {
                        assertArrayEquals(expected[i], product.rowView(i), shape);
                    }
                }
            });
        }
    }

    private static final class CountingAppendable implements Appendable {
        private final StringBuilder value = new StringBuilder();
        private final boolean fail;
        private int appendCalls;

        private CountingAppendable(final boolean fail) {
            this.fail = fail;
        }

        @Override
        public Appendable append(final CharSequence csq) throws IOException {
            beforeAppend();
            value.append(csq);
            return this;
        }

        @Override
        public Appendable append(final CharSequence csq, final int start, final int end) throws IOException {
            beforeAppend();
            value.append(csq, start, end);
            return this;
        }

        @Override
        public Appendable append(final char c) throws IOException {
            beforeAppend();
            value.append(c);
            return this;
        }

        private void beforeAppend() throws IOException {
            appendCalls++;

            if (fail) {
                throw new IOException("sink failed");
            }
        }

        @Override
        public String toString() {
            return value.toString();
        }
    }

    @Nested
    class ConstructorTests {

        @Test
        public void testConstructor_WithValidArray() {
            long[][] arr = { { 1L, 2L }, { 3L, 4L } };
            LongMatrix m = new LongMatrix(arr);
            assertEquals(2, m.rowCount());
            assertEquals(2, m.columnCount());
            assertEquals(1L, m.get(0, 0));
            assertEquals(4L, m.get(1, 1));
        }

        @Test
        public void testConstructor_WithLargeValues() {
            long[][] arr = { { Long.MAX_VALUE, Long.MIN_VALUE }, { 1000000000000L, -1000000000000L } };
            LongMatrix m = new LongMatrix(arr);
            assertEquals(Long.MAX_VALUE, m.get(0, 0));
            assertEquals(Long.MIN_VALUE, m.get(0, 1));
            assertEquals(1000000000000L, m.get(1, 0));
            assertEquals(-1000000000000L, m.get(1, 1));
        }

        @Test
        public void testConstructor_WithLargeMatrix() {
            long[][] arr = new long[10][10];
            for (int i = 0; i < 10; i++) {
                for (int j = 0; j < 10; j++) {
                    arr[i][j] = i * 10L + j;
                }
            }
            LongMatrix m = new LongMatrix(arr);
            assertEquals(10, m.rowCount());
            assertEquals(10, m.columnCount());
            assertEquals(0L, m.get(0, 0));
            assertEquals(99L, m.get(9, 9));
            assertEquals(55L, m.get(5, 5));
        }

        @Test
        public void testConstructor_WithNullArray() {
            assertThrows(IllegalArgumentException.class, () -> new LongMatrix(null));
        }

        @Test
        public void testConstructor_WithEmptyArray() {
            LongMatrix m = new LongMatrix(new long[0][0]);
            assertEquals(0, m.rowCount());
            assertEquals(0, m.columnCount());
            assertTrue(m.isEmpty());
        }

        @Test
        public void testConstructor_WithSingleElement() {
            LongMatrix m = new LongMatrix(new long[][] { { 42L } });
            assertEquals(1, m.rowCount());
            assertEquals(1, m.columnCount());
            assertEquals(42L, m.get(0, 0));
        }
    }

    @Nested
    class EmptyTests {

        @Test
        public void testEmpty() {
            LongMatrix empty = LongMatrix.empty();
            assertEquals(0, empty.rowCount());
            assertEquals(0, empty.columnCount());
            assertTrue(empty.isEmpty());
            assertSame(LongMatrix.empty(), LongMatrix.empty());
        }

        @Test
        public void testEmptyMatrixOperations() {
            LongMatrix empty = LongMatrix.empty();

            assertTrue(empty.flatten().isEmpty());
            assertEquals(0, empty.copy().rowCount);
            assertEquals(empty, empty.transpose());
            assertEquals(empty, empty.rotate90());

            LongMatrix extended = empty.resize(2, 2, 5L);
            assertEquals(2, extended.rowCount());
            assertEquals(2, extended.columnCount());
            assertEquals(5L, extended.get(0, 0));
        }
    }

    @Nested
    class WrapTests {

        @Test
        public void testWrap() {
            long[][] a = { { 1L, 2L }, { 3L, 4L } };
            LongMatrix matrix = LongMatrix.wrap(a);
            assertEquals(2, matrix.rowCount());
            assertEquals(2, matrix.columnCount());
            assertEquals(1L, matrix.get(0, 0));

            assertTrue(LongMatrix.wrap().isEmpty());
            assertTrue(LongMatrix.wrap(new long[0][0]).isEmpty());
            assertThrows(IllegalArgumentException.class, () -> LongMatrix.wrap((long[][]) null));
        }

        @Test
        public void testLargeDimensions() {
            long[][] data = new long[100][50];
            for (int i = 0; i < 100; i++) {
                for (int j = 0; j < 50; j++) {
                    data[i][j] = i + j;
                }
            }
            LongMatrix m = LongMatrix.wrap(data);
            assertEquals(100, m.rowCount());
            assertEquals(50, m.columnCount());
            assertEquals(0L, m.get(0, 0));
            assertEquals(148L, m.get(99, 49));
        }

        @Test
        public void testWrapAndConstructor_CopyOuterArrayButShareRows() {
            final long[][] wrapped = { { 1L, 2L }, { 3L, 4L } };
            final LongMatrix viaWrap = LongMatrix.wrap(wrapped);
            final long[][] constructed = { { 1L, 2L }, { 3L, 4L } };
            final LongMatrix viaConstructor = new LongMatrix(constructed);

            // A cell write through a caller-held row is visible through the matrix (rows are shared) ...
            wrapped[0][0] = 10L;
            constructed[0][0] = 10L;
            assertEquals(10L, viaWrap.get(0, 0));
            assertEquals(10L, viaConstructor.get(0, 0));
            assertSame(wrapped[1], viaWrap.rowView(1));
            assertSame(constructed[1], viaConstructor.rowView(1));

            // ... but replacing a slot of the caller's outer array is not (the outer array is copied).
            wrapped[1] = new long[] { 99L, 99L };
            constructed[1] = new long[] { 99L, 99L };
            assertEquals(3L, viaWrap.get(1, 0));
            assertEquals(3L, viaConstructor.get(1, 0));

            // copyOf shares neither the outer array nor the rows.
            final long[][] copied = { { 1L, 2L } };
            final LongMatrix viaCopyOf = LongMatrix.copyOf(copied);
            copied[0][0] = 10L;
            assertEquals(1L, viaCopyOf.get(0, 0));
        }

        @Test
        public void testWrap_WithSingleColumn() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L }, { 2L }, { 3L }, { 4L } });
            assertEquals(4, m.rowCount());
            assertEquals(1, m.columnCount());
        }

        @Test
        public void testWrap_WithSingleRow() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L, 4L, 5L } });
            assertEquals(1, m.rowCount());
            assertEquals(5, m.columnCount());
        }

        @Test
        public void testWrapRejectsDuplicateRowIdentities() {
            final long[] sharedRow = { 1L, 2L, 3L, 4L };
            final IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> LongMatrix.wrap(sharedRow, sharedRow));
            assertTrue(ex.getMessage().contains("independent storage"));

            final LongMatrix copied = LongMatrix.copyOf(sharedRow, sharedRow);
            assertEquals(2, copied.rowCount());
            assertEquals(4, copied.columnCount());
            assertNotSame(copied.rowView(0), copied.rowView(1));

            copied.updateRow(0, value -> value + 10L);
            assertArrayEquals(new long[] { 11L, 12L, 13L, 14L }, copied.rowCopy(0));
            assertArrayEquals(new long[] { 1L, 2L, 3L, 4L }, copied.rowCopy(1));
            assertArrayEquals(new long[] { 1L, 2L, 3L, 4L }, sharedRow);
        }
    }

    @Nested
    class CopyOfTests {

        @Test
        public void testCopyOf() {
            long[][] arr = { { 1L, 2L }, { 3L, 4L } };
            LongMatrix m = LongMatrix.copyOf(arr);
            assertEquals(2, m.rowCount());
            assertEquals(2, m.columnCount());
            assertEquals(1L, m.get(0, 0));
            assertEquals(4L, m.get(1, 1));

            arr[0][0] = 99L;
            assertEquals(1L, m.get(0, 0));

            m.set(1, 1, 88L);
            assertEquals(4L, arr[1][1]);

            assertThrows(IllegalArgumentException.class, () -> LongMatrix.copyOf((long[][]) null));
            assertTrue(LongMatrix.copyOf(new long[0][0]).isEmpty());
            assertThrows(IllegalArgumentException.class, () -> LongMatrix.copyOf(new long[][] { { 1L, 2L }, { 3L } }));
        }

        @Test
        public void testCopyOfValidationOrderAndIndependentEmptyRows() {
            assertEquals("Row 0 cannot be null", assertThrows(IllegalArgumentException.class, () -> LongMatrix.copyOf(null, new long[] { 1 })).getMessage());
            assertEquals("Row 2 cannot be null",
                    assertThrows(IllegalArgumentException.class, () -> LongMatrix.copyOf(new long[] { 1 }, new long[] { 2 }, null)).getMessage());
            assertEquals("Matrix must be rectangular: expected 1 columns per row, but row 1 has 2 columns",
                    assertThrows(IllegalArgumentException.class, () -> LongMatrix.copyOf(new long[] { 1 }, new long[] { 2, 3 }, null)).getMessage());

            final long[] emptyRow = new long[0];
            final LongMatrix copied = LongMatrix.copyOf(emptyRow, emptyRow);
            assertEquals(2, copied.rowCount());
            assertEquals(0, copied.columnCount());
            assertNotSame(emptyRow, copied.rowView(0));
            assertNotSame(emptyRow, copied.rowView(1));
            assertNotSame(copied.rowView(0), copied.rowView(1));
        }
    }

    @Nested
    class FromTests {

        @Test
        public void testFrom() {
            int[][] a = { { 1, 2 }, { 3, 4 } };
            LongMatrix matrix = LongMatrix.from(a);
            assertEquals(2, matrix.rowCount());
            assertEquals(2, matrix.columnCount());
            assertEquals(1L, matrix.get(0, 0));
            assertEquals(4L, matrix.get(1, 1));

            assertThrows(IllegalArgumentException.class, () -> LongMatrix.from((int[][]) null));
        }

        @Test
        public void testFromFromIntArray_WithEmpty() {
            LongMatrix m = LongMatrix.from(new int[0][0]);
            assertTrue(m.isEmpty());
        }

        @Test
        public void testFromFromIntArray_WithNullRow() {
            int[][] nullRow = { { 1, 2 }, null };
            assertThrows(IllegalArgumentException.class, () -> LongMatrix.from(nullRow));
        }

        @Test
        public void testFromFromIntArray_WithNullFirstRow() {
            int[][] nullFirstRow = { null, { 1, 2 } };
            assertThrows(IllegalArgumentException.class, () -> LongMatrix.from(nullFirstRow));
        }

        @Test
        public void testConversionFromIntWithMaxMin() {
            int[][] ints = { { Integer.MAX_VALUE, Integer.MIN_VALUE }, { 0, -1 } };
            LongMatrix m = LongMatrix.from(ints);

            assertEquals(Integer.MAX_VALUE, m.get(0, 0));
            assertEquals(Integer.MIN_VALUE, m.get(0, 1));
            assertEquals(0L, m.get(1, 0));
            assertEquals(-1L, m.get(1, 1));
            assertTrue(m.get(0, 0) < Long.MAX_VALUE);
            assertTrue(m.get(0, 1) > Long.MIN_VALUE);
        }

        @Test
        public void testFrom_FromIntArray_DifferentRowLengths() {
            int[][] ints = { { 1, 2 }, { 3 } };
            assertThrows(IllegalArgumentException.class, () -> LongMatrix.from(ints));
        }

        @Test
        public void testFrom_WideningByteShortCharIntAndEmptySingletonsAcrossModes() {
            assertEquals(LongMatrix.wrap(new long[][] { { -128L, 0L, 127L } }), LongMatrix.from(new byte[][] { { Byte.MIN_VALUE, 0, Byte.MAX_VALUE } }));
            assertEquals(LongMatrix.wrap(new long[][] { { -32_768L, 0L, 32_767L } }),
                    LongMatrix.from(new short[][] { { Short.MIN_VALUE, 0, Short.MAX_VALUE } }));
            assertEquals(LongMatrix.wrap(new long[][] { { 0L, 65L, 65_535L } }), LongMatrix.from(new char[][] { { '\0', 'A', '\uFFFF' } }));
            assertSame(LongMatrix.empty(), LongMatrix.from(new byte[0][0]));
            assertSame(LongMatrix.empty(), LongMatrix.from(new short[0][0]));
            assertSame(LongMatrix.empty(), LongMatrix.from(new char[0][0]));

            assertEquals(LongMatrix.wrap(new long[][] { { Integer.MIN_VALUE, Integer.MAX_VALUE } }),
                    under(ParallelMode.FORCE_ON, () -> LongMatrix.from(new int[][] { { Integer.MIN_VALUE, Integer.MAX_VALUE } })));
            assertEquals(LongMatrix.wrap(new long[][] { { 0L, 65535L } }),
                    under(ParallelMode.FORCE_ON, () -> LongMatrix.from(new char[][] { { 0, Character.MAX_VALUE } })));
            assertEquals(LongMatrix.wrap(new long[][] { { -128L, 127L } }),
                    under(ParallelMode.FORCE_ON, () -> LongMatrix.from(new byte[][] { { Byte.MIN_VALUE, Byte.MAX_VALUE } })));
            assertEquals(LongMatrix.wrap(new long[][] { { -32768L, 32767L } }),
                    under(ParallelMode.FORCE_ON, () -> LongMatrix.from(new short[][] { { Short.MIN_VALUE, Short.MAX_VALUE } })));
        }
    }

    @Nested
    class RandomRowTests {

        @Test
        public void testRandom() {
            LongMatrix m = LongMatrix.randomRow(5);
            assertEquals(1, m.rowCount());
            assertEquals(5, m.columnCount());
            assertNotNull(m.rowView(0));
            for (int i = 0; i < 5; i++) {
                assertNotNull(m.get(0, i));
            }
        }

        @Test
        public void testRandom_ZeroLength() {
            LongMatrix m = LongMatrix.randomRow(0);
            assertEquals(1, m.rowCount());
            assertEquals(0, m.columnCount());
        }

        @Test
        public void testFactories_NegativeDimensions_ThrowIllegalArgumentException() {
            assertThrows(IllegalArgumentException.class, () -> LongMatrix.randomRow(-1));
            assertThrows(IllegalArgumentException.class, () -> LongMatrix.random(-1, 2));
            assertThrows(IllegalArgumentException.class, () -> LongMatrix.random(2, -1));
        }
    }

    @Nested
    class RandomTests {

        @Test
        public void testRandom_WithRowsCols() {
            LongMatrix m = LongMatrix.random(2, 3);
            assertEquals(2, m.rowCount());
            assertEquals(3, m.columnCount());
            for (int i = 0; i < 2; i++) {
                for (int j = 0; j < 3; j++) {
                    assertNotNull(m.get(i, j));
                }
            }
        }
    }

    @Nested
    class RangeTests {

        @Test
        public void testEmptyRangesOwnTheirRow() {
            final long[][] rows = { LongMatrix.range(5L, 5L).rowView(0), LongMatrix.range(5L, 1L, 1L).rowView(0), LongMatrix.rangeClosed(9L, 1L).rowView(0),
                    LongMatrix.rangeClosed(1L, 9L, -1L).rowView(0) };

            for (final long[] row : rows) {
                assertEquals(0, row.length);
                assertNotSame(com.landawn.abacus.util.N.EMPTY_LONG_ARRAY, row);
            }

            final LongMatrix combined = LongMatrix.wrap(rows);
            assertEquals(4, combined.rowCount());
            assertEquals(0, combined.columnCount());
        }

        @Test
        public void testRange() {
            LongMatrix m = LongMatrix.range(0L, 5L);
            assertEquals(1, m.rowCount());
            assertEquals(5, m.columnCount());
            assertArrayEquals(new long[] { 0L, 1L, 2L, 3L, 4L }, m.rowView(0));
            assertEquals("[[0, 1, 2, 3, 4]]", m.toString());
        }

        @Test
        public void testRangeWithStep() {
            LongMatrix m = LongMatrix.range(0L, 10L, 2L);
            assertEquals(1, m.rowCount());
            assertEquals(5, m.columnCount());
            assertArrayEquals(new long[] { 0L, 2L, 4L, 6L, 8L }, m.rowView(0));
            assertEquals("[[0, 2, 4, 6, 8]]", m.toString());
        }

        @Test
        public void testRange_WithLargeValues() {
            LongMatrix m = LongMatrix.range(1000000000000L, 1000000000005L);
            assertEquals(1, m.rowCount());
            assertEquals(5, m.columnCount());
            assertArrayEquals(new long[] { 1000000000000L, 1000000000001L, 1000000000002L, 1000000000003L, 1000000000004L }, m.rowView(0));
        }

        @Test
        public void testRangeWithLargeStep() {
            LongMatrix m = LongMatrix.range(0L, 10000000000L, 2000000000L);
            assertEquals(1, m.rowCount());
            assertEquals(5, m.columnCount());
            assertArrayEquals(new long[] { 0L, 2000000000L, 4000000000L, 6000000000L, 8000000000L }, m.rowView(0));
        }

        @Test
        public void testRange_EmptyAndStepWrongDirection() {
            LongMatrix r = LongMatrix.range(0L, 0L);
            assertEquals(1, r.rowCount());
            assertEquals(0, r.columnCount());
            assertTrue(r.isEmpty());

            LongMatrix r2 = LongMatrix.range(5L, 0L);
            assertEquals(1, r2.rowCount());
            assertEquals(0, r2.columnCount());
            assertTrue(r2.isEmpty());

            LongMatrix r3 = LongMatrix.range(0L, 10L, -1L);
            assertEquals(1, r3.rowCount());
            assertEquals(0, r3.columnCount());
        }

        @Test
        public void testRange_LongBoundaryEdgeCases() {
            assertArrayEquals(new long[] { Long.MAX_VALUE - 1, Long.MAX_VALUE }, LongMatrix.rangeClosed(Long.MAX_VALUE - 1, Long.MAX_VALUE).rowView(0));
            assertArrayEquals(new long[] { Long.MAX_VALUE - 2 }, LongMatrix.range(Long.MAX_VALUE - 2, Long.MAX_VALUE, 5L).rowView(0));
            assertArrayEquals(new long[] { 0L, Long.MAX_VALUE }, LongMatrix.rangeClosed(0L, Long.MAX_VALUE, Long.MAX_VALUE).rowView(0));
            assertArrayEquals(new long[] { Long.MIN_VALUE, -1L, Long.MAX_VALUE - 1 },
                    LongMatrix.rangeClosed(Long.MIN_VALUE, Long.MAX_VALUE, Long.MAX_VALUE).rowView(0));
            assertArrayEquals(new long[] { Long.MAX_VALUE, -1L }, LongMatrix.range(Long.MAX_VALUE, Long.MIN_VALUE, Long.MIN_VALUE).rowView(0));
            assertArrayEquals(new long[] { Long.MIN_VALUE + 2, Long.MIN_VALUE + 1, Long.MIN_VALUE },
                    LongMatrix.rangeClosed(Long.MIN_VALUE + 2, Long.MIN_VALUE, -1L).rowView(0));

            final LongMatrix wrongDirection = LongMatrix.rangeClosed(Long.MIN_VALUE, Long.MAX_VALUE, -1L);
            assertEquals(1, wrongDirection.rowCount());
            assertEquals(0, wrongDirection.columnCount());

            assertThrows(IllegalArgumentException.class, () -> LongMatrix.range(Long.MIN_VALUE, Long.MAX_VALUE));
            assertThrows(IllegalArgumentException.class, () -> LongMatrix.rangeClosed(0L, Integer.MAX_VALUE));
            assertThrows(IllegalArgumentException.class, () -> LongMatrix.range(0L, Long.MAX_VALUE, 2L));
            assertThrows(IllegalArgumentException.class, () -> LongMatrix.rangeClosed(Long.MIN_VALUE, Long.MAX_VALUE, 1L));
        }

        @Test
        public void testRange_WithNegativeStep() {
            LongMatrix m = LongMatrix.range(10L, 0L, -2L);
            assertEquals(1, m.rowCount());
            assertEquals(5, m.columnCount());
            assertArrayEquals(new long[] { 10L, 8L, 6L, 4L, 2L }, m.rowView(0));
        }
    }

    @Nested
    class RangeClosedTests {

        @Test
        public void testRangeClosed() {
            LongMatrix m = LongMatrix.rangeClosed(0L, 4L);
            assertEquals(1, m.rowCount());
            assertEquals(5, m.columnCount());
            assertArrayEquals(new long[] { 0L, 1L, 2L, 3L, 4L }, m.rowView(0));
        }

        @Test
        public void testRangeClosedWithStep() {
            LongMatrix matrix = LongMatrix.rangeClosed(0L, 9L, 2L);
            assertEquals(1, matrix.rowCount());
            assertEquals(5, matrix.columnCount());
            assertArrayEquals(new long[] { 0L, 2L, 4L, 6L, 8L }, matrix.rowView(0));
        }

        @Test
        public void testRangeClosed_WithStepIncludingEnd() {
            LongMatrix m = LongMatrix.rangeClosed(0L, 10L, 2L);
            assertEquals(1, m.rowCount());
            assertEquals(6, m.columnCount());
            assertArrayEquals(new long[] { 0L, 2L, 4L, 6L, 8L, 10L }, m.rowView(0));
        }

        @Test
        public void testLongClosedRangeIncludesEqualEndpointsForEitherStepDirection() {
            for (long endpoint : new long[] { Long.MIN_VALUE, 0L, Long.MAX_VALUE }) {
                for (long step : new long[] { Long.MIN_VALUE, -1L, 1L, Long.MAX_VALUE }) {
                    final LongMatrix result = LongMatrix.rangeClosed(endpoint, endpoint, step);
                    assertEquals(1, result.rowCount());
                    assertArrayEquals(new long[] { endpoint }, result.rowCopy(0));
                }
                assertThrows(IllegalArgumentException.class, () -> LongMatrix.rangeClosed(endpoint, endpoint, 0L));
            }
            assertEquals(0, LongMatrix.rangeClosed(1L, 2L, -1L).columnCount());
            assertEquals(0, LongMatrix.rangeClosed(2L, 1L, 1L).columnCount());
        }

        @Test
        public void testRangeClosed_SingleValue() {
            LongMatrix m = LongMatrix.rangeClosed(5L, 5L);
            assertEquals(1, m.rowCount());
            assertEquals(1, m.columnCount());
            assertEquals(5L, m.get(0, 0));
        }
    }

    @Nested
    class OfMainDiagonalTests {

        @Test
        public void testOfMainDiagonal() {
            long[] diag = { 1L, 2L, 3L };
            LongMatrix m = LongMatrix.ofMainDiagonal(diag);
            assertEquals(3, m.rowCount());
            assertEquals(3, m.columnCount());
            assertEquals(1L, m.get(0, 0));
            assertEquals(2L, m.get(1, 1));
            assertEquals(3L, m.get(2, 2));
            assertEquals(0L, m.get(0, 1));
            assertEquals(0L, m.get(1, 0));
        }

        @Test
        public void testOfMainDiagonal_Null() {
            assertThrows(IllegalArgumentException.class, () -> LongMatrix.ofMainDiagonal(null));
        }
    }

    @Nested
    class OfAntiDiagonalTests {

        @Test
        public void testOfAntiDiagonal() {
            long[] diag = { 1L, 2L, 3L };
            LongMatrix m = LongMatrix.ofAntiDiagonal(diag);
            assertEquals(3, m.rowCount());
            assertEquals(3, m.columnCount());
            assertEquals(1L, m.get(0, 2));
            assertEquals(2L, m.get(1, 1));
            assertEquals(3L, m.get(2, 0));
            assertEquals(0L, m.get(0, 0));
            assertEquals(0L, m.get(2, 2));
        }

        @Test
        public void testOfAntiDiagonal_Null() {
            assertThrows(IllegalArgumentException.class, () -> LongMatrix.ofAntiDiagonal(null));
        }
    }

    @Nested
    class OfDiagonalsTests {

        @Test
        public void testOfDiagonals() {
            // At the shared center, the main diagonal wins.
            final LongMatrix matrix = LongMatrix.ofDiagonals(new long[] { 1, 2, 3 }, new long[] { 4, 5, 6 });
            assertEquals(LongMatrix.wrap(new long[][] { { 1, 0, 4 }, { 0, 2, 0 }, { 6, 0, 3 } }), matrix);
        }

        @Test
        public void testDiagonal_WithOnlyMainDiagonal() {
            LongMatrix m = LongMatrix.ofDiagonals(new long[] { 1L, 2L, 3L }, null);
            assertEquals(3, m.rowCount());
            assertEquals(3, m.columnCount());
            assertEquals(1L, m.get(0, 0));
            assertEquals(2L, m.get(1, 1));
            assertEquals(3L, m.get(2, 2));
        }

        @Test
        public void testDiagonal_WithOnlyAntiDiagonal() {
            LongMatrix m = LongMatrix.ofDiagonals(null, new long[] { 4L, 5L, 6L });
            assertEquals(3, m.rowCount());
            assertEquals(3, m.columnCount());
            assertEquals(4L, m.get(0, 2));
            assertEquals(5L, m.get(1, 1));
            assertEquals(6L, m.get(2, 0));
        }

        @Test
        public void testDiagonal_WithDifferentLengths() {
            assertThrows(IllegalArgumentException.class, () -> LongMatrix.ofDiagonals(new long[] { 1L, 2L }, new long[] { 3L, 4L, 5L }));
        }

        @Test
        public void testDiagonal_WithBothNull() {
            assertThrows(IllegalArgumentException.class, () -> LongMatrix.ofDiagonals(null, null));
        }

        @Test
        public void testOfDiagonals_EmptyAndNullSidesPreserveEmptyShape() {
            assertTrue(LongMatrix.ofDiagonals(new long[0], new long[0]).isEmpty());
            assertTrue(LongMatrix.ofDiagonals(new long[0], null).isEmpty());
            assertTrue(LongMatrix.ofDiagonals(null, new long[0]).isEmpty());
        }
    }

    @Nested
    class UnboxTests {

        @Test
        public void testUnbox() {
            Long[][] boxed = { { 1L, 2L }, { 3L, 4L } };
            Matrix<Long> boxedMatrix = Matrix.wrap(boxed);
            LongMatrix unboxed = LongMatrix.unbox(boxedMatrix);
            assertEquals(2, unboxed.rowCount());
            assertEquals(2, unboxed.columnCount());
            assertEquals(1L, unboxed.get(0, 0));
            assertEquals(2L, unboxed.get(0, 1));
            assertEquals(3L, unboxed.get(1, 0));
            assertEquals(4L, unboxed.get(1, 1));
        }

        @Test
        public void testUnbox_VerticalMatrix() {
            Matrix<Long> boxedMatrix = Matrix.wrap(new Long[][] { { 1L, 2L }, { 3L, 4L }, { 5L, 6L } });
            LongMatrix m = LongMatrix.unbox(boxedMatrix);
            assertEquals(3, m.rowCount());
            assertEquals(2, m.columnCount());
            assertEquals(1L, m.get(0, 0));
            assertEquals(6L, m.get(2, 1));
        }

        @Test
        public void testUnbox_WithNullValues() {
            Long[][] boxed = { { 1L, null }, { null, 4L } };
            Matrix<Long> boxedMatrix = Matrix.wrap(boxed);
            LongMatrix unboxed = LongMatrix.unbox(boxedMatrix);
            assertEquals(2, unboxed.rowCount());
            assertEquals(2, unboxed.columnCount());
            assertEquals(1L, unboxed.get(0, 0));
            assertEquals(0L, unboxed.get(0, 1)); // null -> 0
            assertEquals(0L, unboxed.get(1, 0)); // null -> 0
            assertEquals(4L, unboxed.get(1, 1));
        }

        @Test
        public void testUnbox_TypeNeutralEmptyReturnsPrimitiveEmptyAndTypedZeroColumnsPreserveRows() {
            LongMatrix sharedEmpty = LongMatrix.unbox(Matrix.empty(Long.class));
            LongMatrix copiedTypeNeutralEmpty = LongMatrix.unbox(Matrix.empty(Long.class).copy());

            assertSame(LongMatrix.empty(), sharedEmpty);
            assertSame(LongMatrix.empty(), copiedTypeNeutralEmpty);

            LongMatrix zeroColumns = LongMatrix.unbox(Matrix.wrap(new Long[][] { {}, {} }));
            assertEquals(2, zeroColumns.rowCount());
            assertEquals(0, zeroColumns.columnCount());

            LongMatrix typeNeutralZeroColumns = LongMatrix.unbox(Matrix.empty(Long.class).resize(2, 0));
            assertEquals(2, typeNeutralZeroColumns.rowCount());
            assertEquals(0, typeNeutralZeroColumns.columnCount());

            Matrix<Long> typeNeutralExpanded = Matrix.empty(Long.class).resize(2, 2);
            typeNeutralExpanded.set(0, 1, 7L);
            assertEquals(LongMatrix.wrap(new long[][] { { 0L, 7L }, { 0L, 0L } }), LongMatrix.unbox(typeNeutralExpanded));
        }
    }

    @Nested
    class GetTests {

        @Test
        public void testGet() {
            long[][] a = { { 1L, 2L }, { 3L, 4L } };
            LongMatrix matrix = LongMatrix.wrap(a);
            assertEquals(1L, matrix.get(0, 0));
            assertEquals(2L, matrix.get(0, 1));
            assertEquals(3L, matrix.get(1, 0));
            assertEquals(4L, matrix.get(1, 1));

            assertThrows(ArrayIndexOutOfBoundsException.class, () -> matrix.get(-1, 0));
            assertThrows(ArrayIndexOutOfBoundsException.class, () -> matrix.get(2, 0));
            assertThrows(ArrayIndexOutOfBoundsException.class, () -> matrix.get(0, -1));
            assertThrows(ArrayIndexOutOfBoundsException.class, () -> matrix.get(0, 2));
        }

        @Test
        public void testGetWithPoint() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertEquals(1L, matrix.get(Point.of(0, 0)));
            assertEquals(2L, matrix.get(Point.of(0, 1)));
            assertEquals(3L, matrix.get(Point.of(1, 0)));
            assertEquals(4L, matrix.get(Point.of(1, 1)));
        }

        @Test
        public void testGet_Shape2By3() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
            assertEquals(1L, m.get(0, 0));
            assertEquals(5L, m.get(1, 1));
            assertEquals(6L, m.get(1, 2));
        }
    }

    @Nested
    class SetTests {

        @Test
        public void testSet() {
            long[][] a = { { 1L, 2L }, { 3L, 4L } };
            LongMatrix matrix = LongMatrix.wrap(a);
            matrix.set(0, 0, 10L);
            assertEquals(10L, matrix.get(0, 0));

            matrix.set(1, 1, 20L);
            assertEquals(20L, matrix.get(1, 1));

            assertThrows(ArrayIndexOutOfBoundsException.class, () -> matrix.set(-1, 0, 0L));
            assertThrows(ArrayIndexOutOfBoundsException.class, () -> matrix.set(2, 0, 5L));
        }

        @Test
        public void testSetWithPoint() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            matrix.set(Point.of(1, 0), 99L);
            assertEquals(99L, matrix.get(1, 0));
            matrix.set(Point.of(1, 1), 10L);
            assertEquals(10L, matrix.get(Point.of(1, 1)));
        }

        @Test
        public void testSet_WithLargeValues() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            m.set(0, 0, Long.MAX_VALUE);
            m.set(1, 1, Long.MIN_VALUE);
            assertEquals(Long.MAX_VALUE, m.get(0, 0));
            assertEquals(Long.MIN_VALUE, m.get(1, 1));
        }
    }

    @Nested
    class ValueAboveTests {

        @Test
        public void testValueAbove() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            OptionalLong up = matrix.valueAbove(1, 0);
            assertTrue(up.isPresent());
            assertEquals(1L, up.getAsLong());

            OptionalLong empty = matrix.valueAbove(0, 0);
            assertFalse(empty.isPresent());
        }
    }

    @Nested
    class ValueBelowTests {

        @Test
        public void testValueBelow() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            OptionalLong down = matrix.valueBelow(0, 0);
            assertTrue(down.isPresent());
            assertEquals(3L, down.getAsLong());

            OptionalLong empty = matrix.valueBelow(1, 0);
            assertFalse(empty.isPresent());
        }
    }

    @Nested
    class ValueLeftTests {

        @Test
        public void testValueLeft() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            OptionalLong left = matrix.valueLeft(0, 1);
            assertTrue(left.isPresent());
            assertEquals(1L, left.getAsLong());

            OptionalLong empty = matrix.valueLeft(0, 0);
            assertFalse(empty.isPresent());
        }
    }

    @Nested
    class ValueRightTests {

        @Test
        public void testValueRight() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            OptionalLong right = matrix.valueRight(0, 0);
            assertTrue(right.isPresent());
            assertEquals(2L, right.getAsLong());

            OptionalLong empty = matrix.valueRight(0, 1);
            assertFalse(empty.isPresent());
        }
    }

    @Nested
    class RowViewTests {

        @Test
        public void testRowView() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });

            assertArrayEquals(new long[] { 1L, 2L, 3L }, matrix.rowView(0));
            assertArrayEquals(new long[] { 4L, 5L, 6L }, matrix.rowView(1));

            assertThrows(IndexOutOfBoundsException.class, () -> matrix.rowView(-1));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.rowView(2));
        }
    }

    @Nested
    class RowCopyTests {

        @Test
        public void testRowCopy() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });

            long[] rowCopy = matrix.rowCopy(0);
            assertArrayEquals(new long[] { 1L, 2L, 3L }, rowCopy);

            rowCopy[0] = 99L;
            assertArrayEquals(new long[] { 1L, 2L, 3L }, matrix.rowView(0));
        }

        @Test
        public void testRowCopy_InvalidIndex() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });

            assertThrows(IndexOutOfBoundsException.class, () -> matrix.rowCopy(-1));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.rowCopy(2));
        }
    }

    @Nested
    class ColumnCopyTests {

        @Test
        public void testColumnCopy() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });

            assertArrayEquals(new long[] { 1L, 4L }, matrix.columnCopy(0));
            assertArrayEquals(new long[] { 2L, 5L }, matrix.columnCopy(1));
            assertArrayEquals(new long[] { 3L, 6L }, matrix.columnCopy(2));

            assertThrows(IndexOutOfBoundsException.class, () -> matrix.columnCopy(-1));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.columnCopy(3));
        }
    }

    @Nested
    class SetRowTests {

        @Test
        public void testSetRow() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });

            matrix.setRow(0, new long[] { 10L, 20L, 30L });
            assertArrayEquals(new long[] { 10L, 20L, 30L }, matrix.rowView(0));
            assertArrayEquals(new long[] { 4L, 5L, 6L }, matrix.rowView(1));

            assertThrows(IllegalArgumentException.class, () -> matrix.setRow(0, new long[] { 1L, 2L }));
            assertThrows(IllegalArgumentException.class, () -> matrix.setRow(0, new long[] { 1L, 2L, 3L, 4L }));
            assertThrows(IllegalArgumentException.class, () -> matrix.setRow(0, (long[]) null));
        }

        @Test
        public void testSetRow_InvalidRowIndex() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.setRow(-1, new long[] { 1L, 2L }));
            assertThrows(IndexOutOfBoundsException.class, () -> m.setRow(5, new long[] { 1L, 2L }));
        }
    }

    @Nested
    class SetColumnTests {

        @Test
        public void testSetColumn() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });

            matrix.setColumn(0, new long[] { 10L, 20L });
            assertArrayEquals(new long[] { 10L, 20L }, matrix.columnCopy(0));
            assertArrayEquals(new long[] { 2L, 5L }, matrix.columnCopy(1));

            assertThrows(IllegalArgumentException.class, () -> matrix.setColumn(0, new long[] { 1L }));
            assertThrows(IllegalArgumentException.class, () -> matrix.setColumn(0, new long[] { 1L, 2L, 3L }));
            assertThrows(IllegalArgumentException.class, () -> matrix.setColumn(0, (long[]) null));
        }

        @Test
        public void testAliasedArraySourcesAreSnapshotted() {
            LongMatrix columnMatrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            columnMatrix.setColumn(1, columnMatrix.rowView(0));
            assertArrayEquals(new long[] { 3L, 2L }, columnMatrix.rowCopy(1));

            LongMatrix diagonalMatrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            diagonalMatrix.setAntiDiagonal(diagonalMatrix.rowView(0));
            assertArrayEquals(new long[] { 1L, 2L, 3L }, diagonalMatrix.antiDiagonalCopy());

            long[][] backing = { { 1L, 2L }, { 3L, 4L }, { 5L, 6L } };
            LongMatrix fillMatrix = LongMatrix.wrap(backing);
            fillMatrix.copyFrom(1, 0, backing);
            assertArrayEquals(new long[] { 3L, 4L }, fillMatrix.rowCopy(2));
        }

        @Test
        public void testSetColumn_InvalidColumnIndex() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.setColumn(-1, new long[] { 1L }));
            assertThrows(IndexOutOfBoundsException.class, () -> m.setColumn(5, new long[] { 1L }));
        }
    }

    @Nested
    class UpdateRowTests {

        @Test
        public void testUpdateRow_DoublesFirstRowOnly() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
            matrix.updateRow(0, x -> x * 2);
            assertArrayEquals(new long[] { 2L, 4L, 6L }, matrix.rowView(0));
            assertArrayEquals(new long[] { 4L, 5L, 6L }, matrix.rowView(1));
        }

        @Test
        public void testInPlaceCallbacksRetainCompletedUpdatesWhenTheyThrow() {
            final IllegalStateException failure = new IllegalStateException("stop at the second element");
            final Throwables.LongUnaryOperator<RuntimeException> operator = value -> {
                if (value == 2) {
                    throw failure;
                }
                return value * 10;
            };
            final List<Throwables.Consumer<LongMatrix, RuntimeException>> updates = List.of(m -> m.updateRow(0, operator), m -> m.updateColumn(0, operator),
                    m -> m.updateMainDiagonal(operator), m -> m.updateAntiDiagonal(operator), m -> m.updateAll(operator),
                    m -> m.updateAll((i, j) -> operator.applyAsLong(m.get(i, j))), m -> m.replaceIf(value -> operator.applyAsLong(value) > 0, 10),
                    m -> m.replaceIf((i, j) -> operator.applyAsLong(m.get(i, j)) > 0, 10));

            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> {
                for (int operation = 0; operation < updates.size(); operation++) {
                    final LongMatrix m = LongMatrix.wrap(new long[][] { { 1, 2, 1 }, { 2, 2, 2 }, { 1, 2, 1 } });
                    final Throwables.Consumer<LongMatrix, RuntimeException> update = updates.get(operation);
                    assertSame(failure, assertThrows(IllegalStateException.class, () -> update.accept(m)));
                    final long[][] expected = { { 1, 2, 1 }, { 2, 2, 2 }, { 1, 2, 1 } };
                    expected[0][operation == 3 ? 2 : 0] = 10;
                    assertEquals(LongMatrix.wrap(expected), m, "operation " + operation);
                }
            });
        }

        @Test
        public void testUpdateRowAndUpdateColumnNullOperator() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });

            assertThrows(IllegalArgumentException.class, () -> matrix.updateRow(0, (Throwables.LongUnaryOperator<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> matrix.updateColumn(0, (Throwables.LongUnaryOperator<RuntimeException>) null));
        }

        @Test
        public void testUpdateRowAndUpdateColumnInvalidIndex() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });

            assertThrows(IndexOutOfBoundsException.class, () -> matrix.updateRow(-1, x -> x * 2));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.updateColumn(3, x -> x + 10));
        }
    }

    @Nested
    class UpdateColumnTests {

        @Test
        public void testUpdateColumn() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });

            matrix.updateColumn(1, x -> x + 10);
            assertArrayEquals(new long[] { 12L, 15L }, matrix.columnCopy(1));
        }

        @Test
        public void testUpdateColumn_AddsTenToFirstColumn() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L }, { 5L, 6L } });
            matrix.updateColumn(0, x -> x + 10L);
            assertEquals(11L, matrix.get(0, 0));
            assertEquals(2L, matrix.get(0, 1));
            assertEquals(13L, matrix.get(1, 0));
            assertEquals(4L, matrix.get(1, 1));
            assertEquals(15L, matrix.get(2, 0));
            assertEquals(6L, matrix.get(2, 1));
        }

        @Test
        public void testUnaryUpdatesTouchEveryCellExactlyOnce() {
            final LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 1L, 2L } });

            matrix.updateColumn(0, value -> value + 1L);
            assertArrayEquals(new long[] { 2L, 2L }, matrix.rowCopy(0));
            assertArrayEquals(new long[] { 2L, 2L }, matrix.rowCopy(1));

            final AtomicInteger sequentialCalls = new AtomicInteger();
            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> matrix.updateAll(value -> {
                sequentialCalls.incrementAndGet();
                return value + 1L;
            }));
            assertEquals(4, sequentialCalls.get());

            final AtomicInteger parallelCalls = new AtomicInteger();
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> matrix.updateAll(value -> {
                parallelCalls.incrementAndGet();
                return value + 1L;
            }));
            assertEquals(4, parallelCalls.get());
            assertArrayEquals(new long[] { 4L, 4L }, matrix.rowCopy(0));
            assertArrayEquals(new long[] { 4L, 4L }, matrix.rowCopy(1));
        }
    }

    @Nested
    class MainDiagonalCopyTests {

        @Test
        public void testMainDiagonalCopy() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            assertArrayEquals(new long[] { 1L, 5L, 9L }, matrix.mainDiagonalCopy());

            LongMatrix wide = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            assertArrayEquals(new long[] { 1L }, wide.mainDiagonalCopy());
        }

        @Test
        public void testMainDiagonalCopy_TallNonSquare() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L }, { 5L, 6L } });
            assertArrayEquals(new long[] { 1L, 4L }, m.mainDiagonalCopy());
        }
    }

    @Nested
    class SetMainDiagonalTests {

        @Test
        public void testSetMainDiagonal() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });

            matrix.setMainDiagonal(new long[] { 10L, 20L, 30L });
            assertEquals(10L, matrix.get(0, 0));
            assertEquals(20L, matrix.get(1, 1));
            assertEquals(30L, matrix.get(2, 2));

            LongMatrix nonSquare = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            nonSquare.setMainDiagonal(new long[] { 9L });
            assertEquals(9L, nonSquare.get(0, 0));

            assertThrows(IllegalArgumentException.class, () -> matrix.setMainDiagonal(new long[] { 1L, 2L }));
            assertThrows(IllegalArgumentException.class, () -> matrix.setMainDiagonal(new long[] { 1L, 2L, 3L, 4L }));
        }

        @Test
        public void testSetDiagonal_NullArraysOnEmptyMatrixThrow() {
            LongMatrix m = LongMatrix.empty();
            assertThrows(IllegalArgumentException.class, () -> m.setMainDiagonal(null));
            assertThrows(IllegalArgumentException.class, () -> m.setAntiDiagonal(null));
        }
    }

    @Nested
    class UpdateMainDiagonalTests {

        @Test
        public void testUpdateMainDiagonal() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            m.updateMainDiagonal(x -> x * 10L);
            assertEquals(10L, m.get(0, 0));
            assertEquals(50L, m.get(1, 1));
            assertEquals(90L, m.get(2, 2));
            assertEquals(2L, m.get(0, 1));

            LongMatrix nonSquare = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            nonSquare.updateMainDiagonal(x -> x * 2L);
            assertArrayEquals(new long[] { 2L }, nonSquare.mainDiagonalCopy());
        }

        @Test
        public void testUpdateMainDiagonal_SquaresOnlyDiagonalCells() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            matrix.updateMainDiagonal(x -> x * x);
            assertEquals(1L, matrix.get(0, 0));
            assertEquals(2L, matrix.get(0, 1));
            assertEquals(3L, matrix.get(1, 0));
            assertEquals(16L, matrix.get(1, 1));
        }
    }

    @Nested
    class AntiDiagonalCopyTests {

        @Test
        public void testAntiDiagonalCopy() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            assertArrayEquals(new long[] { 3L, 5L, 7L }, matrix.antiDiagonalCopy());

            LongMatrix nonSquare = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            assertArrayEquals(new long[] { 2L }, nonSquare.antiDiagonalCopy());
        }
    }

    @Nested
    class SetAntiDiagonalTests {

        @Test
        public void testSetAntiDiagonal() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });

            matrix.setAntiDiagonal(new long[] { 10L, 20L, 30L });
            assertEquals(10L, matrix.get(0, 2));
            assertEquals(20L, matrix.get(1, 1));
            assertEquals(30L, matrix.get(2, 0));

            LongMatrix nonSquare = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            nonSquare.setAntiDiagonal(new long[] { 9L });
            assertEquals(9L, nonSquare.get(0, 1));
        }

        @Test
        public void testSetAntiDiagonal_ArrayTooShort() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            assertThrows(IllegalArgumentException.class, () -> m.setAntiDiagonal(new long[] { 1L, 2L }));
        }
    }

    @Nested
    class UpdateAntiDiagonalTests {

        @Test
        public void testUpdateAntiDiagonal() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            m.updateAntiDiagonal(x -> x * 10L);
            assertEquals(30L, m.get(0, 2));
            assertEquals(50L, m.get(1, 1));
            assertEquals(70L, m.get(2, 0));
            assertEquals(2L, m.get(0, 1));

            LongMatrix nonSquare = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            nonSquare.updateAntiDiagonal(x -> x * 2L);
            assertArrayEquals(new long[] { 4L }, nonSquare.antiDiagonalCopy());
        }

        @Test
        public void testUpdateAntiDiagonal_NegatesOnlyDiagonalCells() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            matrix.updateAntiDiagonal(x -> -x);
            assertEquals(1L, matrix.get(0, 0));
            assertEquals(-2L, matrix.get(0, 1));
            assertEquals(-3L, matrix.get(1, 0));
            assertEquals(4L, matrix.get(1, 1));
        }
    }

    @Nested
    class UpdateAllTests {

        @Test
        public void testUpdateAll() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            matrix.updateAll(x -> x * 2);
            assertEquals(2L, matrix.get(0, 0));
            assertEquals(4L, matrix.get(0, 1));
            assertEquals(6L, matrix.get(1, 0));
            assertEquals(8L, matrix.get(1, 1));
        }

        @Test
        public void testUpdateAllUnarySequentialTallMatrixUsesRowMajorOrder() throws Exception {
            final LongMatrix matrix = LongMatrix.wrap(new long[3][2]);
            final AtomicInteger next = new AtomicInteger();

            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> matrix.updateAll(x -> next.incrementAndGet()));

            assertArrayEquals(new long[] { 1L, 2L }, matrix.rowCopy(0));
            assertArrayEquals(new long[] { 3L, 4L }, matrix.rowCopy(1));
            assertArrayEquals(new long[] { 5L, 6L }, matrix.rowCopy(2));
        }

        @Test
        public void testUpdateAllWithIndices() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 0L, 0L }, { 0L, 0L } });

            matrix.updateAll((i, j) -> (long) (i + j));
            assertEquals(0L, matrix.get(0, 0));
            assertEquals(1L, matrix.get(0, 1));
            assertEquals(1L, matrix.get(1, 0));
            assertEquals(2L, matrix.get(1, 1));

            matrix.updateAll((i, j) -> i * 10L + j);
            assertEquals(0L, matrix.get(0, 0));
            assertEquals(1L, matrix.get(0, 1));
            assertEquals(10L, matrix.get(1, 0));
            assertEquals(11L, matrix.get(1, 1));
        }

        @ParameterizedTest
        @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
        public void testUpdateAll_ExplicitModesTransformEveryValue(final ParallelMode mode) {
            Matrices.runWithParallelMode(mode, () -> {
                final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
                matrix.updateAll(value -> value + 10);
                assertEquals(LongMatrix.wrap(new long[][] { { 11L, 12L, 13L }, { 14L, 15L, 16L } }), matrix);
            });
        }

        @Test
        public void testLongMatrixUpdateAllNullOperator() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1, 2 }, { 3, 4 } });
            LongMatrix emptyLike = LongMatrix.wrap(new long[][] { {}, {} });
            assertThrows(IllegalArgumentException.class, () -> matrix.updateAll((Throwables.LongUnaryOperator<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> matrix.updateAll((Throwables.IntBiFunction<Long, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> matrix.updateMainDiagonal((Throwables.LongUnaryOperator<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> matrix.updateAntiDiagonal((Throwables.LongUnaryOperator<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> matrix.replaceIf((Throwables.LongPredicate<RuntimeException>) null, 0L));
            assertThrows(IllegalArgumentException.class, () -> matrix.replaceIf((Throwables.IntBiPredicate<RuntimeException>) null, 0L));

            assertThrows(IllegalArgumentException.class, () -> emptyLike.updateMainDiagonal((Throwables.LongUnaryOperator<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> emptyLike.updateAntiDiagonal((Throwables.LongUnaryOperator<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> emptyLike.replaceIf((Throwables.LongPredicate<RuntimeException>) null, 0L));
            assertThrows(IllegalArgumentException.class, () -> emptyLike.replaceIf((Throwables.IntBiPredicate<RuntimeException>) null, 0L));
        }

        @Test
        public void testUpdateAll_ZeroColumnsDoNotInvokeOperator() {
            final var matrix = LongMatrix.wrap(new long[2][0]);
            matrix.updateAll(value -> {
                throw new AssertionError("No values should be visited");
            });
            assertEquals(2, matrix.rowCount());
            assertEquals(0, matrix.columnCount());
        }
    }

    @Nested
    class ReplaceIfTests {

        @Test
        public void testReplaceIf() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            matrix.replaceIf(x -> x < 3, 0L);
            assertEquals(0L, matrix.get(0, 0));
            assertEquals(0L, matrix.get(0, 1));
            assertEquals(3L, matrix.get(1, 0));
            assertEquals(4L, matrix.get(1, 1));
        }

        @Test
        public void testReplaceIf_Shape2By3() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
            m.replaceIf(x -> x > 3L, 0L);
            assertEquals(1L, m.get(0, 0));
            assertEquals(2L, m.get(0, 1));
            assertEquals(3L, m.get(0, 2));
            assertEquals(0L, m.get(1, 0));
            assertEquals(0L, m.get(1, 1));
            assertEquals(0L, m.get(1, 2));
        }

        @Test
        public void testReplaceIf_WithIndices() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            m.replaceIf((i, j) -> i == j, 0L);
            assertEquals(0L, m.get(0, 0));
            assertEquals(0L, m.get(1, 1));
            assertEquals(0L, m.get(2, 2));
            assertEquals(2L, m.get(0, 1));
        }

        @Test
        public void testReplaceIf_Predicate() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
            m.replaceIf(x -> x % 2 == 0, 99L);
            assertEquals(1L, m.get(0, 0));
            assertEquals(99L, m.get(0, 1));
            assertEquals(3L, m.get(0, 2));
            assertEquals(99L, m.get(1, 0));
        }

        @ParameterizedTest
        @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
        public void testReplaceIf_ExplicitModesReplaceOnlyMatchingValues(final ParallelMode mode) {
            Matrices.runWithParallelMode(mode, () -> {
                final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
                matrix.replaceIf(value -> value % 2 == 0, 9L);
                assertEquals(LongMatrix.wrap(new long[][] { { 1L, 9L, 3L }, { 9L, 5L, 9L } }), matrix);
            });
        }

        @Test
        public void testReplaceIf_ZerosNegativeCells() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { -1L, 2L, -3L }, { 4L, -5L, 6L } });
            matrix.replaceIf(x -> x < 0, 0L);
            assertEquals(0L, matrix.get(0, 0));
            assertEquals(2L, matrix.get(0, 1));
            assertEquals(0L, matrix.get(0, 2));
            assertEquals(4L, matrix.get(1, 0));
            assertEquals(0L, matrix.get(1, 1));
            assertEquals(6L, matrix.get(1, 2));
        }
    }

    @Nested
    class MapTests {

        @Test
        public void testMap() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            LongMatrix squared = matrix.map(x -> x * x);
            assertEquals(1L, squared.get(0, 0));
            assertEquals(4L, squared.get(0, 1));
            assertEquals(9L, squared.get(1, 0));
            assertEquals(16L, squared.get(1, 1));
            assertEquals(1L, matrix.get(0, 0));
        }

        @Test
        public void testScalarOperationsWithMap() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            LongMatrix addScalar = m.map(x -> x + 10L);
            assertEquals(11L, addScalar.get(0, 0));
            assertEquals(14L, addScalar.get(1, 1));

            LongMatrix multiplyScalar = m.map(x -> x * 3L);
            assertEquals(3L, multiplyScalar.get(0, 0));
            assertEquals(12L, multiplyScalar.get(1, 1));

            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 10L, 20L }, { 30L, 40L } });
            LongMatrix divideScalar = m2.map(x -> x / 10L);
            assertEquals(1L, divideScalar.get(0, 0));
            assertEquals(4L, divideScalar.get(1, 1));
        }

        @Test
        public void testVeryLargeValues() {
            long largeValue = 1_000_000_000_000L; // 1 trillion
            LongMatrix m = LongMatrix.wrap(new long[][] { { largeValue, largeValue * 2 }, { largeValue * 3, largeValue * 4 } });

            assertEquals(largeValue, m.get(0, 0));
            assertEquals(largeValue * 2, m.get(0, 1));
            assertEquals(largeValue * 3, m.get(1, 0));
            assertEquals(largeValue * 4, m.get(1, 1));

            LongMatrix doubled = m.map(x -> x * 2L);
            assertEquals(largeValue * 2, doubled.get(0, 0));
            assertEquals(largeValue * 8, doubled.get(1, 1));
        }

        @Test
        public void testChainedOperations() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix result = m.map(x -> x * 2).transpose().map(x -> x + 1);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(3L, result.get(0, 0)); // (1*2)+1
            assertEquals(7L, result.get(0, 1)); // (3*2)+1
            assertEquals(5L, result.get(1, 0)); // (2*2)+1
            assertEquals(9L, result.get(1, 1)); // (4*2)+1
        }

        @Test
        public void testMapNullMapper() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            assertThrows(IllegalArgumentException.class, () -> matrix.map((Throwables.LongUnaryOperator<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> matrix.mapToObj((Throwables.LongFunction<String, RuntimeException>) null, String.class));
        }

        @Test
        public void testNegativeValues() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { -1L, -2L }, { -3L, -4L } });

            assertEquals(-1L, m.get(0, 0));
            assertEquals(-4L, m.get(1, 1));

            LongMatrix doubled = m.map(x -> x * 2L);
            assertEquals(-2L, doubled.get(0, 0));
            assertEquals(-8L, doubled.get(1, 1));
        }
    }

    @Nested
    class MapToIntTests {

        @Test
        public void testMapToInt() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            IntMatrix intMatrix = matrix.mapToInt(x -> (int) (x * 10));
            assertEquals(2, intMatrix.rowCount());
            assertEquals(2, intMatrix.columnCount());
            assertEquals(10, intMatrix.get(0, 0));
            assertEquals(20, intMatrix.get(0, 1));
            assertEquals(30, intMatrix.get(1, 0));
            assertEquals(40, intMatrix.get(1, 1));
        }
    }

    @Nested
    class MapToDoubleTests {

        @Test
        public void testMapToDouble() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            DoubleMatrix doubleMatrix = matrix.mapToDouble(x -> Math.sqrt(x));
            assertEquals(2, doubleMatrix.rowCount());
            assertEquals(2, doubleMatrix.columnCount());
            assertEquals(1.0, doubleMatrix.get(0, 0));
            assertEquals(2.0, doubleMatrix.get(1, 1));

            DoubleMatrix identity = matrix.mapToDouble(x -> (double) x);
            assertEquals(1.0, identity.get(0, 0), 0.0);
            assertEquals(2.0, identity.get(0, 1), 0.0);
            assertEquals(3.0, identity.get(1, 0), 0.0);
            assertEquals(4.0, identity.get(1, 1), 0.0);
        }
    }

    @Nested
    class MapToObjTests {

        @Test
        public void testMapToObj() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            Matrix<String> stringMatrix = matrix.mapToObj(Long::toString, String.class);
            assertEquals("1", stringMatrix.get(0, 0));
            assertEquals("2", stringMatrix.get(0, 1));
            assertEquals("3", stringMatrix.get(1, 0));
            assertEquals("4", stringMatrix.get(1, 1));
        }

        @Test
        @SuppressWarnings("unchecked")
        public void testMapToObjArrayRankBoundaryAndPrimitiveTypeNormalization() {
            // Two matrix dimensions leave room for at most 253 dimensions in each element's type.
            final Object highestRankValue = java.lang.reflect.Array.newInstance(Object.class, new int[253]);
            final Class<Object> highestRankType = (Class<Object>) highestRankValue.getClass();
            final Class<?> excessiveRankType = java.lang.reflect.Array.newInstance(Object.class, new int[254]).getClass();

            for (final LongMatrix source : List.of(LongMatrix.empty(), new LongMatrix(new long[0][], 2), LongMatrix.wrap(new long[2][0]),
                    LongMatrix.wrap(new long[] { 1 }))) {
                final AtomicInteger calls = new AtomicInteger();
                for (final Class<?> invalidType : new Class<?>[] { void.class, excessiveRankType }) {
                    assertThrows(IllegalArgumentException.class, () -> source.mapToObj(value -> {
                        calls.incrementAndGet();
                        return null;
                    }, invalidType));
                }
                assertEquals(0, calls.get(), "invalid target types must be rejected before invoking the mapper");

                final Matrix<Object> mapped = source.mapToObj(value -> {
                    calls.incrementAndGet();
                    return highestRankValue;
                }, highestRankType);
                assertEquals(source.rowCount(), mapped.rowCount());
                assertEquals(source.columnCount(), mapped.columnCount());
                assertSame(highestRankType, mapped.elementType());
                assertEquals(source.rowCount() * source.columnCount(), calls.get());
                if (!source.isEmpty()) {
                    assertSame(highestRankValue, mapped.get(0, 0));
                }
            }

            final LongMatrix source = LongMatrix.wrap(new long[] { 1 });
            final Matrix<Long> scalars = source.mapToObj(value -> value, long.class);
            assertSame(Long.class, scalars.elementType());
            assertEquals(1, scalars.get(0, 0).longValue());

            final int[] arrayValue = { 1, 2 };
            final Matrix<int[]> arrays = source.mapToObj(value -> arrayValue, int[].class);
            assertSame(int[].class, arrays.elementType());
            assertSame(arrayValue, arrays.get(0, 0));
        }
    }

    @Nested
    class FillTests {

        @Test
        public void testFill() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            matrix.fill(99L);
            assertEquals(99L, matrix.get(0, 0));
            assertEquals(99L, matrix.get(0, 1));
            assertEquals(99L, matrix.get(1, 0));
            assertEquals(99L, matrix.get(1, 1));

            matrix.fill(0L);
            assertEquals(0L, matrix.get(0, 0));
            assertEquals(0L, matrix.get(1, 1));
        }
    }

    @Nested
    class CopyFromTests {

        @Test
        public void testCopyFrom() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 0L, 0L, 0L }, { 0L, 0L, 0L }, { 0L, 0L, 0L } });
            matrix.copyFrom(new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertEquals(1L, matrix.get(0, 0));
            assertEquals(2L, matrix.get(0, 1));
            assertEquals(3L, matrix.get(1, 0));
            assertEquals(4L, matrix.get(1, 1));
            assertEquals(0L, matrix.get(2, 2)); // unchanged
        }

        @Test
        public void testCopyFrom_Shape2By2() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            m.copyFrom(new long[][] { { 10L, 20L }, { 30L, 40L } });
            assertEquals(10L, m.get(0, 0));
            assertEquals(20L, m.get(0, 1));
            assertEquals(30L, m.get(1, 0));
            assertEquals(40L, m.get(1, 1));
        }

        @Test
        public void testCopyFromAtPosition() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 0L, 0L, 0L }, { 0L, 0L, 0L }, { 0L, 0L, 0L } });
            m.copyFrom(1, 1, new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertEquals(0L, m.get(0, 0)); // unchanged
            assertEquals(1L, m.get(1, 1));
            assertEquals(2L, m.get(1, 2));
            assertEquals(3L, m.get(2, 1));
            assertEquals(4L, m.get(2, 2));
        }

        @Test
        public void testCopyFromWithOffset() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            m.copyFrom(1, 1, new long[][] { { 99L, 88L } });
            assertEquals(1L, m.get(0, 0));
            assertEquals(99L, m.get(1, 1));
            assertEquals(88L, m.get(1, 2));
            assertEquals(9L, m.get(2, 2));
        }

        @Test
        public void testCopyFrom_WithOffset_ArrayLargerThanMatrix() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            m.copyFrom(0, 0, new long[][] { { 9L, 8L, 7L } });
            assertEquals(9L, m.get(0, 0));
            assertEquals(8L, m.get(0, 1));
        }

        @ParameterizedTest
        @CsvSource({ "-1, 0", "3, 0", "0, -1", "0, 3" })
        public void testCopyFrom_RejectsOffsetsOutsideDestination(final int row, final int column) {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.copyFrom(row, column, new long[][] { { 1L } }));
            assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } }), matrix);
        }
    }

    @Nested
    class CopyTests {

        @Test
        public void testCopy() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix copy = matrix.copy();

            assertEquals(matrix.rowCount(), copy.rowCount());
            assertEquals(matrix.columnCount(), copy.columnCount());
            assertEquals(1L, copy.get(0, 0));
            assertEquals(4L, copy.get(1, 1));

            copy.set(0, 0, 100L);
            assertEquals(1L, matrix.get(0, 0));
            assertEquals(100L, copy.get(0, 0));
        }
    }

    @Nested
    class CopyRowsTests {

        @Test
        public void testCopyRows() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L }, { 5L, 6L } });
            LongMatrix copy = matrix.copyRows(1, 3);

            assertEquals(2, copy.rowCount());
            assertEquals(2, copy.columnCount());
            assertEquals(3L, copy.get(0, 0));
            assertEquals(6L, copy.get(1, 1));

            assertThrows(IndexOutOfBoundsException.class, () -> matrix.copyRows(-1, 2));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.copyRows(0, 4));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.copyRows(2, 1));
        }

        @Test
        public void testCopyRows_Shape3By3() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            LongMatrix subset = m.copyRows(1, 3);
            assertEquals(2, subset.rowCount());
            assertEquals(3, subset.columnCount());
            assertEquals(4L, subset.get(0, 0));
            assertEquals(9L, subset.get(1, 2));
        }

        @Test
        public void testCopyRangesEmpty_ReturnsEmptyMatrix() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });

            LongMatrix empty = m.copyRows(0, 0);
            assertEquals(0, empty.rowCount());
            assertEquals(3, empty.columnCount());

            LongMatrix emptyRows = m.copyRegion(1, 1, 0, 3);
            assertEquals(0, emptyRows.rowCount());
            assertEquals(3, emptyRows.columnCount());

            LongMatrix emptyCols = m.copyRegion(0, 3, 1, 1);
            assertEquals(3, emptyCols.rowCount());
            assertEquals(0, emptyCols.columnCount());
        }
    }

    @Nested
    class CopyRegionTests {

        @Test
        public void testCopyRegion() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            LongMatrix copy = matrix.copyRegion(1, 3, 0, 2);

            assertEquals(2, copy.rowCount());
            assertEquals(2, copy.columnCount());
            assertEquals(4L, copy.get(0, 0));
            assertEquals(5L, copy.get(0, 1));
            assertEquals(7L, copy.get(1, 0));
            assertEquals(8L, copy.get(1, 1));
        }

        @Test
        public void testCopyRegion_UpperRightRegion() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            LongMatrix copy = m.copyRegion(1, 2, 1, 3);
            assertEquals(1, copy.rowCount());
            assertEquals(2, copy.columnCount());
            assertEquals(5L, copy.get(0, 0));
            assertEquals(6L, copy.get(0, 1));
        }

        @Test
        public void testCopyRegion_BottomRightSubmatrix() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            LongMatrix copy = m.copyRegion(1, 3, 1, 3);
            assertEquals(2, copy.rowCount());
            assertEquals(2, copy.columnCount());
            assertEquals(5L, copy.get(0, 0));
            assertEquals(9L, copy.get(1, 1));
        }

        @Test
        public void testCopyRegion_OutOfBounds() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.copyRegion(0, 2, -1, 2));
            assertThrows(IndexOutOfBoundsException.class, () -> m.copyRegion(0, 2, 0, 3));
        }
    }

    @Nested
    class ResizeTests {

        @Test
        public void testResize() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            LongMatrix extended = matrix.resize(3, 3);
            assertEquals(3, extended.rowCount());
            assertEquals(3, extended.columnCount());
            assertEquals(1L, extended.get(0, 0));
            assertEquals(2L, extended.get(0, 1));
            assertEquals(0L, extended.get(0, 2));
            assertEquals(4L, extended.get(1, 1));
            assertEquals(0L, extended.get(2, 2));

            LongMatrix truncated = matrix.resize(1, 1);
            assertEquals(1, truncated.rowCount());
            assertEquals(1, truncated.columnCount());
            assertEquals(1L, truncated.get(0, 0));
        }

        @Test
        public void testResizeWithFill() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1, 2 }, { 3, 4 } });
            LongMatrix extended = matrix.resize(3, 4, 9L);
            assertEquals(1L, extended.get(0, 0));
            assertEquals(9L, extended.get(0, 2));
            assertEquals(9L, extended.get(2, 0));

            LongMatrix truncated = matrix.resize(1, 1, 0L);
            assertEquals(1, truncated.rowCount());
            assertEquals(1, truncated.columnCount());
            assertEquals(1L, truncated.get(0, 0));
        }

        @Test
        public void testResizeWithDefaultValue() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            LongMatrix extended = matrix.resize(3, 3, -1L);
            assertEquals(1L, extended.get(0, 0));
            assertEquals(-1L, extended.get(2, 2));
            assertEquals(-1L, extended.get(0, 2));
            assertEquals(-1L, extended.get(2, 0));

            assertThrows(IllegalArgumentException.class, () -> matrix.resize(-1, 2, 0L));
            assertThrows(IllegalArgumentException.class, () -> matrix.resize(2, -1, 0L));
        }

        @Test
        public void testResize_WithDefaultValue_Shape1By2() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            LongMatrix extended = m.resize(2, 3, 99L);
            assertEquals(2, extended.rowCount());
            assertEquals(3, extended.columnCount());
            assertEquals(1L, extended.get(0, 0));
            assertEquals(99L, extended.get(0, 2));
            assertEquals(99L, extended.get(1, 0));
            assertEquals(99L, extended.get(1, 1));
        }

        @Test
        public void testResize_Smaller_Shape2By3() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
            LongMatrix result = m.resize(1, 2);
            assertEquals(1, result.rowCount());
            assertEquals(2, result.columnCount());
        }

        @Test
        public void testResize_GrowsRowsWhileTrimmingColumns() {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertEquals(LongMatrix.wrap(new long[][] { { 1L }, { 3L }, { 9L } }), matrix.resize(3, 1, 9L));
            assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } }), matrix);
        }
    }

    @Nested
    class PadTests {

        @Test
        public void testPadInAllDirections() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            LongMatrix extended = matrix.pad(1, 1, 1, 1);
            assertEquals(4, extended.rowCount());
            assertEquals(4, extended.columnCount());
            assertEquals(1L, extended.get(1, 1));
            assertEquals(4L, extended.get(2, 2));
            assertEquals(0L, extended.get(0, 0));
        }

        @Test
        public void testPadInAllDirectionsWithDefaultValue() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            LongMatrix extended = matrix.pad(1, 1, 1, 1, 99L);
            assertEquals(99L, extended.get(0, 0));
            assertEquals(99L, extended.get(0, 3));
            assertEquals(99L, extended.get(3, 0));
            assertEquals(99L, extended.get(3, 3));
            assertEquals(1L, extended.get(1, 1));

            assertThrows(IllegalArgumentException.class, () -> matrix.pad(-1, 0, 0, 0, 0L));
        }

        @Test
        public void testPad_Directional() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            LongMatrix extended = m.pad(1, 1, 2, 2);
            assertEquals(5, extended.rowCount()); // 1 + 3 + 1
            assertEquals(7, extended.columnCount()); // 2 + 3 + 2
            assertEquals(1L, extended.get(1, 2));
            assertEquals(5L, extended.get(2, 3));
            assertEquals(0L, extended.get(0, 0));
        }

        @Test
        public void testPad_SingleCell() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 5L } });
            LongMatrix extended = m.pad(1, 1, 1, 1);
            assertEquals(3, extended.rowCount());
            assertEquals(3, extended.columnCount());
            assertEquals(5L, extended.get(1, 1));
            assertEquals(0L, extended.get(0, 0));

            LongMatrix withDefault = m.pad(1, 1, 1, 1, 9L);
            assertEquals(3, withDefault.rowCount());
            assertEquals(3, withDefault.columnCount());
            assertEquals(5L, withDefault.get(1, 1));
            assertEquals(9L, withDefault.get(0, 0));
            assertEquals(9L, withDefault.get(2, 2));
        }

        @Test
        public void testPad_Directional_WithDefaultValue() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            LongMatrix extended = m.pad(1, 1, 1, 1, 99L);
            assertEquals(3, extended.rowCount());
            assertEquals(4, extended.columnCount());
            assertEquals(1L, extended.get(1, 1));
            assertEquals(99L, extended.get(0, 0));
        }

        @Test
        public void testPadRepeatFlattenAndForEach_SubRangeEdgeCase() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix extended = matrix.pad(1, 0, 1, 0, 8L);
            LongMatrix repeatedElements = matrix.repeatElements(1, 2);
            LongMatrix repeatedMatrix = matrix.repeatMatrix(2, 1);
            List<Long> visited = new ArrayList<>();

            matrix.forEach(0, 2, 1, 2, visited::add);

            assertEquals(8L, extended.get(0, 0));
            assertArrayEquals(new long[] { 1L, 1L, 2L, 2L, 3L, 3L, 4L, 4L }, repeatedElements.flatten().toArray());
            assertArrayEquals(new long[] { 1L, 2L, 3L, 4L, 1L, 2L, 3L, 4L }, repeatedMatrix.flatten().toArray());
            assertArrayEquals(new int[] { 1, 2, 3, 4 }, matrix.toIntMatrix().flatten().toArray());
            assertEquals(List.of(2L, 4L), visited);
        }

        @Test
        public void testPad_SingleAxisFillPreservesExistingValues() {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L, 9L }, { 3L, 4L, 9L } }), matrix.pad(0, 0, 0, 1, 9L));
            assertEquals(LongMatrix.wrap(new long[][] { { 9L, 1L, 2L }, { 9L, 3L, 4L } }), matrix.pad(0, 0, 1, 0, 9L));
            assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L }, { 9L, 9L } }), matrix.pad(0, 1, 0, 0, 9L));
            final var copy = matrix.pad(0, 0, 0, 0, 9L);
            assertEquals(matrix, copy);
            assertNotSame(matrix, copy);
        }

        @ParameterizedTest
        @CsvSource({ "-1, 0, 0, 0", "0, -1, 0, 0", "0, 0, -1, 0", "0, 0, 0, -1", "2147483647, 0, 0, 0", "0, 0, 0, 2147483647" })
        public void testPad_RejectsNegativeOrOverflowingDimensions(final int top, final int bottom, final int left, final int right) {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertThrows(IllegalArgumentException.class, () -> matrix.pad(top, bottom, left, right));
            assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } }), matrix);
        }
    }

    @Nested
    class FlipHorizontallyInPlaceTests {

        @Test
        public void testFlipHorizontallyInPlace() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            matrix.flipHorizontallyInPlace();
            assertArrayEquals(new long[] { 3, 2, 1 }, matrix.rowView(0));
            assertArrayEquals(new long[] { 6, 5, 4 }, matrix.rowView(1));
        }

        @Test
        public void testFlipHorizontallyInPlace_SingleColumn_IsNoOp() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L }, { 2L }, { 3L } });
            m.flipHorizontallyInPlace();
            assertEquals(1L, m.get(0, 0));
            assertEquals(2L, m.get(1, 0));
            assertEquals(3L, m.get(2, 0));
        }
    }

    @Nested
    class FlipHorizontallyTests {

        @Test
        public void testFlipHorizontally() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
            LongMatrix flipped = m.flipHorizontally();
            assertEquals(3L, flipped.get(0, 0));
            assertEquals(2L, flipped.get(0, 1));
            assertEquals(1L, flipped.get(0, 2));
            assertEquals(1L, m.get(0, 0));
        }
    }

    @Nested
    class FlipVerticallyTests {

        @Test
        public void testFlipVertically() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L }, { 5L, 6L } });
            LongMatrix flipped = m.flipVertically();
            assertEquals(5L, flipped.get(0, 0));
            assertEquals(3L, flipped.get(1, 0));
            assertEquals(1L, flipped.get(2, 0));
            assertEquals(1L, m.get(0, 0));
        }

        @Test
        public void testFlipVertically_Shape2By2() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix flipped = m.flipVertically();
            assertEquals(3L, flipped.get(0, 0));
            assertEquals(1L, flipped.get(1, 0));
            assertEquals(1L, m.get(0, 0));
        }
    }

    @Nested
    class Rotate90Tests {

        @Test
        public void testRotate90() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            LongMatrix rotated = matrix.rotate90();
            assertEquals(2, rotated.rowCount());
            assertEquals(2, rotated.columnCount());
            assertEquals(3L, rotated.get(0, 0));
            assertEquals(1L, rotated.get(0, 1));
            assertEquals(4L, rotated.get(1, 0));
            assertEquals(2L, rotated.get(1, 1));
        }

        @Test
        public void testRotate90_Shape2By3() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
            LongMatrix rotated = m.rotate90();
            assertEquals(3, rotated.rowCount());
            assertEquals(2, rotated.columnCount());
            assertEquals(4L, rotated.get(0, 0));
            assertEquals(1L, rotated.get(0, 1));
            assertEquals(6L, rotated.get(2, 0));
        }

        @Test
        public void testRotate90_NonSquare_3x2() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L }, { 5L, 6L } });
            LongMatrix rotated = m.rotate90();
            assertEquals(2, rotated.rowCount());
            assertEquals(3, rotated.columnCount());
            assertArrayEquals(new long[] { 5L, 3L, 1L }, rotated.rowCopy(0));
            assertArrayEquals(new long[] { 6L, 4L, 2L }, rotated.rowCopy(1));
        }
    }

    @Nested
    class Rotate180Tests {

        @Test
        public void testRotate180() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            LongMatrix rotated = matrix.rotate180();
            assertEquals(2, rotated.rowCount());
            assertEquals(2, rotated.columnCount());
            assertEquals(4L, rotated.get(0, 0));
            assertEquals(3L, rotated.get(0, 1));
            assertEquals(2L, rotated.get(1, 0));
            assertEquals(1L, rotated.get(1, 1));
        }

        @Test
        public void testRotate180_Nx0_AgreesWithRotate90Twice() {
            LongMatrix m = LongMatrix.wrap(new long[3][0]);

            LongMatrix via180 = m.rotate180();
            assertEquals(3, via180.rowCount());
            assertEquals(0, via180.columnCount());

            LongMatrix viaRotate90Twice = m.rotate90().rotate90();
            assertEquals(3, viaRotate90Twice.rowCount());
            assertEquals(0, viaRotate90Twice.columnCount());
        }
    }

    @Nested
    class Rotate270Tests {

        @Test
        public void testRotate270() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            LongMatrix rotated = matrix.rotate270();
            assertEquals(2, rotated.rowCount());
            assertEquals(2, rotated.columnCount());
            assertEquals(2L, rotated.get(0, 0));
            assertEquals(4L, rotated.get(0, 1));
            assertEquals(1L, rotated.get(1, 0));
            assertEquals(3L, rotated.get(1, 1));
        }

        @Test
        public void testRotate270_Shape2By3() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
            LongMatrix rotated = m.rotate270();
            assertEquals(3, rotated.rowCount());
            assertEquals(2, rotated.columnCount());
            assertEquals(3L, rotated.get(0, 0));
            assertEquals(6L, rotated.get(0, 1));
        }

        @Test
        public void testRotate270_NonSquare_3x2() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L }, { 5L, 6L } });
            LongMatrix rotated = m.rotate270();
            assertEquals(2, rotated.rowCount());
            assertEquals(3, rotated.columnCount());
            assertArrayEquals(new long[] { 2L, 4L, 6L }, rotated.rowCopy(0));
            assertArrayEquals(new long[] { 1L, 3L, 5L }, rotated.rowCopy(1));
        }
    }

    @Nested
    class TransposeTests {

        @Test
        public void testTranspose() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
            LongMatrix transposed = m.transpose();
            assertEquals(3, transposed.rowCount());
            assertEquals(2, transposed.columnCount());
            assertArrayEquals(new long[] { 1L, 4L }, transposed.rowCopy(0));
            assertArrayEquals(new long[] { 2L, 5L }, transposed.rowCopy(1));
            assertArrayEquals(new long[] { 3L, 6L }, transposed.rowCopy(2));
        }

        @Test
        public void testTranspose_Square() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix transposed = m.transpose();
            assertEquals(2, transposed.rowCount());
            assertEquals(2, transposed.columnCount());
            assertEquals(1L, transposed.get(0, 0));
            assertEquals(3L, transposed.get(0, 1));
            assertEquals(2L, transposed.get(1, 0));
            assertEquals(4L, transposed.get(1, 1));
        }

        @Test
        public void testTranspose_NonSquare_3x2() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L }, { 5L, 6L } });
            LongMatrix t = m.transpose();
            assertEquals(2, t.rowCount());
            assertEquals(3, t.columnCount());
            assertArrayEquals(new long[] { 1L, 3L, 5L }, t.rowCopy(0));
            assertArrayEquals(new long[] { 2L, 4L, 6L }, t.rowCopy(1));
        }

        @Test
        public void testTranspose_Nx0_PreservesTransposedShape() {
            LongMatrix t = LongMatrix.wrap(new long[3][0]).transpose();
            assertEquals(0, t.rowCount());
            assertEquals(3, t.columnCount());
        }

        @Test
        public void testSingleRowOperations() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L, 4L, 5L } });
            assertEquals(1, m.rowCount());
            assertEquals(5, m.columnCount());

            LongMatrix transposed = m.transpose();
            assertEquals(5, transposed.rowCount());
            assertEquals(1, transposed.columnCount());
        }

        @Test
        public void testSingleColumnOperations() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L }, { 2L }, { 3L } });
            assertEquals(3, m.rowCount());
            assertEquals(1, m.columnCount());

            LongMatrix transposed = m.transpose();
            assertEquals(1, transposed.rowCount());
            assertEquals(3, transposed.columnCount());
        }
    }

    @Nested
    class ReshapeAndPadTests {

        @Test
        public void testReshape_Empty() {
            LongMatrix empty = LongMatrix.empty();
            LongMatrix reshaped = empty.reshapeAndPad(2, 3);
            assertEquals(2, reshaped.rowCount());
            assertEquals(3, reshaped.columnCount());
        }

        @Test
        public void testReshape_ExpandWithZeroFill() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix reshaped = m.reshapeAndPad(3, 3);
            assertEquals(3, reshaped.rowCount());
            assertEquals(3, reshaped.columnCount());
            assertEquals(1L, reshaped.get(0, 0));
            assertEquals(2L, reshaped.get(0, 1));
            assertEquals(3L, reshaped.get(0, 2));
            assertEquals(4L, reshaped.get(1, 0));
            assertEquals(0L, reshaped.get(1, 1));
            assertEquals(0L, reshaped.get(1, 2));
            assertEquals(0L, reshaped.get(2, 0));
            assertEquals(0L, reshaped.get(2, 1));
            assertEquals(0L, reshaped.get(2, 2));
        }

        @Test
        public void testReshape_GrowLargerThanInput_PadsWithZeros() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
            LongMatrix reshaped = m.reshapeAndPad(2, 4);
            assertEquals(2, reshaped.rowCount());
            assertEquals(4, reshaped.columnCount());
            assertArrayEquals(new long[] { 1L, 2L, 3L, 4L }, reshaped.rowCopy(0));
            assertArrayEquals(new long[] { 5L, 6L, 0L, 0L }, reshaped.rowCopy(1));
        }

        @ParameterizedTest
        @CsvSource({ "-1, 2", "2, -1", "1, 1" })
        public void testReshapeAndPad_RejectsNegativeAndInsufficientShapes(final int rows, final int columns) {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertThrows(IllegalArgumentException.class, () -> matrix.reshapeAndPad(rows, columns));
            assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } }), matrix);
        }
    }

    @Nested
    class RepeatElementsTests {

        @Test
        public void testRepeatElements() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix repeated = matrix.repeatElements(2, 3);
            assertEquals(4, repeated.rowCount());
            assertEquals(6, repeated.columnCount());
            assertArrayEquals(new long[] { 1L, 1L, 1L, 2L, 2L, 2L }, repeated.rowView(0));
            assertArrayEquals(new long[] { 1L, 1L, 1L, 2L, 2L, 2L }, repeated.rowView(1));
            assertArrayEquals(new long[] { 3L, 3L, 3L, 4L, 4L, 4L }, repeated.rowView(2));
            assertArrayEquals(new long[] { 3L, 3L, 3L, 4L, 4L, 4L }, repeated.rowView(3));

            assertThrows(IllegalArgumentException.class, () -> matrix.repeatElements(0, 1));
            assertThrows(IllegalArgumentException.class, () -> matrix.repeatElements(1, 0));
        }

        @Test
        public void testRepeatElements_Shape1By2() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            LongMatrix repeated = m.repeatElements(2, 3);
            assertEquals(2, repeated.rowCount());
            assertEquals(6, repeated.columnCount());
            assertArrayEquals(new long[] { 1L, 1L, 1L, 2L, 2L, 2L }, repeated.rowView(0));
            assertArrayEquals(new long[] { 1L, 1L, 1L, 2L, 2L, 2L }, repeated.rowView(1));
        }

        @Test
        public void testRepeatElements_UnitRepetitionReturnsIndependentMatrix() {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            final var result = matrix.repeatElements(1, 1);
            assertEquals(matrix, result);
            assertNotSame(matrix, result);
            result.set(0, 0, 0L);
            assertEquals(1L, matrix.get(0, 0));
        }

        @ParameterizedTest
        @CsvSource({ "2147483647, 1", "1, 2147483647" })
        public void testRepeatElements_RejectsOverflowBeforeAllocation(final int rows, final int columns) {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertThrows(IllegalArgumentException.class, () -> matrix.repeatElements(rows, columns));
        }
    }

    @Nested
    class RepeatMatrixTests {

        @Test
        public void testRepeatMatrix() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix repeated = matrix.repeatMatrix(2, 3);
            assertEquals(4, repeated.rowCount());
            assertEquals(6, repeated.columnCount());
            assertArrayEquals(new long[] { 1L, 2L, 1L, 2L, 1L, 2L }, repeated.rowView(0));
            assertArrayEquals(new long[] { 3L, 4L, 3L, 4L, 3L, 4L }, repeated.rowView(1));
            assertArrayEquals(new long[] { 1L, 2L, 1L, 2L, 1L, 2L }, repeated.rowView(2));
            assertArrayEquals(new long[] { 3L, 4L, 3L, 4L, 3L, 4L }, repeated.rowView(3));

            assertThrows(IllegalArgumentException.class, () -> matrix.repeatMatrix(0, 1));
            assertThrows(IllegalArgumentException.class, () -> matrix.repeatMatrix(1, 0));
        }

        @Test
        public void testRepeatMatrix_Shape1By2() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            LongMatrix result = m.repeatMatrix(2, 2);
            assertEquals(2, result.rowCount());
            assertEquals(4, result.columnCount());
            assertArrayEquals(new long[] { 1L, 2L, 1L, 2L }, result.rowView(0));
            assertArrayEquals(new long[] { 1L, 2L, 1L, 2L }, result.rowView(1));
        }

        @Test
        public void testRepeatMatrix_DegenerateShapesPreserveDimensionsAndValidation() {
            final LongMatrix noRows = new LongMatrix(new long[0][], 2);
            final LongMatrix noColumns = LongMatrix.wrap(new long[][] { {}, {} });

            final LongMatrix repeatedRows = noRows.repeatMatrix(100_000, 3);
            assertEquals(0, repeatedRows.rowCount());
            assertEquals(6, repeatedRows.columnCount());

            final LongMatrix repeatedColumns = noColumns.repeatMatrix(3, 100_000);
            assertEquals(6, repeatedColumns.rowCount());
            assertEquals(0, repeatedColumns.columnCount());
            for (int i = 0; i < repeatedColumns.rowCount(); i++) {
                assertEquals(0, repeatedColumns.rowView(i).length);
            }
            assertSame(LongMatrix.empty(), LongMatrix.empty().repeatMatrix(100_000, 100_000));

            assertThrows(IllegalArgumentException.class, () -> noRows.repeatMatrix(0, 1));
            assertThrows(IllegalArgumentException.class, () -> noColumns.repeatMatrix(1, -1));
            assertThrows(IllegalArgumentException.class, () -> noRows.repeatMatrix(1, Integer.MAX_VALUE));
            assertThrows(IllegalArgumentException.class, () -> noColumns.repeatMatrix(Integer.MAX_VALUE, 1));
        }

        @Test
        public void testRepeatMatrix_UnitRepetitionReturnsIndependentMatrix() {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            final var result = matrix.repeatMatrix(1, 1);
            assertEquals(matrix, result);
            assertNotSame(matrix, result);
            result.set(0, 0, 0L);
            assertEquals(1L, matrix.get(0, 0));
        }

        @Test
        public void testRepeatMatrix_OnlyColumnsRepeated() {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            final var repeated = matrix.repeatMatrix(1, 2);
            assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L, 1L, 2L }, { 3L, 4L, 3L, 4L } }), repeated);
            repeated.set(0, 0, 3L);
            assertEquals(1L, matrix.get(0, 0));
        }

        @ParameterizedTest
        @CsvSource({ "2147483647, 1", "1, 2147483647" })
        public void testRepeatMatrix_RejectsOverflowBeforeAllocation(final int rows, final int columns) {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertThrows(IllegalArgumentException.class, () -> matrix.repeatMatrix(rows, columns));
            assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } }), matrix);
        }
    }

    @Nested
    class FlattenTests {

        @Test
        public void testFlatten() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
            LongList flat = matrix.flatten();
            assertArrayEquals(new long[] { 1L, 2L, 3L, 4L, 5L, 6L }, flat.toArray());
        }

        @Test
        public void testFlatten_SquareRowMajorList() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertEquals(LongList.of(1L, 2L, 3L, 4L), matrix.flatten());
        }

        @Test
        public void testFlatten_Empty() {
            LongList flat = LongMatrix.empty().flatten();
            assertTrue(flat.isEmpty());
        }
    }

    @Nested
    class MutateViaFlatArrayTests {

        @Test
        public void testFlatOp() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            List<Long> collected = new ArrayList<>();
            matrix.mutateViaFlatArray(row -> {
                for (long val : row) {
                    collected.add(val);
                }
            });

            assertEquals(List.of(1L, 2L, 3L, 4L), collected);
        }

        @Test
        public void testMutateViaFlatArray_SortsAllCellsInRowOrder() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 5, 3 }, { 4, 1 } });
            matrix.mutateViaFlatArray(Arrays::sort);
            assertEquals(1L, matrix.get(0, 0));
            assertEquals(3L, matrix.get(0, 1));
            assertEquals(4L, matrix.get(1, 0));
            assertEquals(5L, matrix.get(1, 1));
        }

        @Test
        public void testMutateViaFlatArray_Shape3By3() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            List<Long> sums = new ArrayList<>();
            m.mutateViaFlatArray(row -> {
                long sum = 0;
                for (long val : row) {
                    sum += val;
                }
                sums.add(sum);
            });
            assertEquals(List.of(45L), sums);
        }
    }

    @Nested
    class StackVerticallyTests {

        @Test
        public void testStackVertically() {
            LongMatrix matrix1 = LongMatrix.wrap(new long[][] { { 1, 2, 3 } });
            LongMatrix matrix2 = LongMatrix.wrap(new long[][] { { 4, 5, 6 }, { 7, 8, 9 } });
            LongMatrix stacked = matrix1.stackVertically(matrix2);
            assertEquals(3, stacked.rowCount());
            assertEquals(3, stacked.columnCount());
            assertArrayEquals(new long[] { 1, 2, 3 }, stacked.rowView(0));
            assertArrayEquals(new long[] { 4, 5, 6 }, stacked.rowView(1));
            assertArrayEquals(new long[] { 7, 8, 9 }, stacked.rowView(2));
        }

        @Test
        public void testStackVertically_Shape2By3() {
            final LongMatrix top = LongMatrix.wrap(new long[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final LongMatrix bottom = LongMatrix.wrap(new long[][] { { 7, 8, 9 }, { 10, 11, 12 } });
            final LongMatrix stacked = top.stackVertically(bottom);
            assertEquals(LongMatrix.wrap(new long[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 }, { 10, 11, 12 } }), stacked);
            assertEquals(LongMatrix.wrap(new long[][] { { 1, 2, 3 }, { 4, 5, 6 } }), top);
            assertEquals(LongMatrix.wrap(new long[][] { { 7, 8, 9 }, { 10, 11, 12 } }), bottom);
        }

        @Test
        public void testStackVertically_DifferentColumnCounts() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            assertThrows(IllegalArgumentException.class, () -> m1.stackVertically(LongMatrix.wrap(new long[][] { { 1L, 2L, 3L } })));
            assertThrows(IllegalArgumentException.class, () -> m1.stackVertically(LongMatrix.wrap(new long[][] { { 3L } })));
        }

        @Test
        public void testStackVertically_ClonesRows_Independent() {
            long[][] aData = { { 1L, 2L } };
            long[][] bData = { { 3L, 4L } };
            LongMatrix a = LongMatrix.wrap(aData);
            LongMatrix b = LongMatrix.wrap(bData);
            LongMatrix stacked = a.stackVertically(b);

            aData[0][0] = -1L;
            bData[0][1] = -1L;
            assertEquals(1L, stacked.get(0, 0));
            assertEquals(4L, stacked.get(1, 1));
        }

        @Test
        public void testLongMatrixBinaryOpsRejectNullMatrix() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L } });
            assertThrows(IllegalArgumentException.class, () -> matrix.stackVertically(null));
            assertThrows(IllegalArgumentException.class, () -> matrix.stackHorizontally(null));
            assertThrows(IllegalArgumentException.class, () -> matrix.add(null));
            assertThrows(IllegalArgumentException.class, () -> matrix.subtract(null));
            assertThrows(IllegalArgumentException.class, () -> matrix.matrixMultiply(null));
        }
    }

    @Nested
    class StackHorizontallyTests {

        @Test
        public void testStackHorizontally_PreservesEveryAppendedColumn() {
            LongMatrix matrix1 = LongMatrix.wrap(new long[][] { { 1, 2 }, { 3, 4 } });
            LongMatrix matrix2 = LongMatrix.wrap(new long[][] { { 5 }, { 6 } });
            LongMatrix stacked = matrix1.stackHorizontally(matrix2);
            assertEquals(2, stacked.rowCount());
            assertEquals(3, stacked.columnCount());
            assertArrayEquals(new long[] { 1, 2, 5 }, stacked.rowView(0));
            assertArrayEquals(new long[] { 3, 4, 6 }, stacked.rowView(1));
        }

        @Test
        public void testStackHorizontally_Shape2By2() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            LongMatrix stacked = m1.stackHorizontally(m2);

            assertEquals(2, stacked.rowCount());
            assertEquals(4, stacked.columnCount());
            assertArrayEquals(new long[] { 1L, 2L, 5L, 6L }, stacked.rowView(0));
            assertArrayEquals(new long[] { 3L, 4L, 7L, 8L }, stacked.rowView(1));
        }

        @Test
        public void testStackHorizontally_DifferentRowCounts() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 5L, 6L } });
            assertThrows(IllegalArgumentException.class, () -> m1.stackHorizontally(m2));
            assertThrows(IllegalArgumentException.class, () -> m2.stackHorizontally(m1));
        }

        @Test
        public void testStackHorizontally_RejectsLogicalWidthOverflowWithoutAllocation() {
            final var huge = LongMatrix.wrap(new long[0][0]).resize(0, Integer.MAX_VALUE);
            final var extra = LongMatrix.wrap(new long[0][0]).resize(0, 1);
            assertThrows(IllegalArgumentException.class, () -> huge.stackHorizontally(extra));
            assertEquals(Integer.MAX_VALUE, huge.columnCount());
        }
    }

    @Nested
    class AddTests {

        @Test
        public void testAdd() {
            LongMatrix matrixA = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix matrixB = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });

            LongMatrix sum = matrixA.add(matrixB);
            assertEquals(6L, sum.get(0, 0));
            assertEquals(8L, sum.get(0, 1));
            assertEquals(10L, sum.get(1, 0));
            assertEquals(12L, sum.get(1, 1));
        }

        @Test
        public void testAdd_DifferentDimensions() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertThrows(IllegalArgumentException.class, () -> m1.add(LongMatrix.wrap(new long[][] { { 1L, 2L, 3L } })));
            assertThrows(IllegalArgumentException.class,
                    () -> LongMatrix.wrap(new long[][] { { 1L, 2L } }).add(LongMatrix.wrap(new long[][] { { 3L, 4L }, { 5L, 6L } })));
            assertThrows(IllegalArgumentException.class, () -> LongMatrix.wrap(new long[][] { { 1L, 2L } }).add(LongMatrix.wrap(new long[][] { { 3L } })));
        }

        @Test
        public void testAdd_WithLargeValues() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1000000000000L, 2000000000000L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 3000000000000L, 4000000000000L } });
            LongMatrix sum = m1.add(m2);
            assertEquals(4000000000000L, sum.get(0, 0));
            assertEquals(6000000000000L, sum.get(0, 1));
        }

        @Test
        public void testArithmeticEdgeCases() {
            LongMatrix zeros = LongMatrix.wrap(new long[][] { { 0L, 0L }, { 0L, 0L } });
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            assertEquals(m, m.add(zeros));
            assertEquals(m, m.subtract(zeros));
            assertEquals(zeros, m.matrixMultiply(zeros));

            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            assertEquals(m1.add(m2), m2.add(m1));

            LongMatrix diff1 = m1.subtract(m2);
            LongMatrix diff2 = m2.subtract(m1);
            assertEquals(diff1.get(0, 0), -diff2.get(0, 0));
            assertEquals(diff1.get(1, 1), -diff2.get(1, 1));
        }

        @Test
        public void testLargeMatrixArithmetic() {
            long[][] arr1 = new long[10][10];
            long[][] arr2 = new long[10][10];

            for (int i = 0; i < 10; i++) {
                for (int j = 0; j < 10; j++) {
                    arr1[i][j] = i * 10 + j + 1;
                    arr2[i][j] = (i * 10 + j + 1) * 2;
                }
            }

            LongMatrix large1 = LongMatrix.wrap(arr1);
            LongMatrix large2 = LongMatrix.wrap(arr2);

            LongMatrix largeSum = large1.add(large2);
            assertEquals(3L, largeSum.get(0, 0));
            assertEquals(300L, largeSum.get(9, 9));

            long totalSum = largeSum.rowMajorStream().sum();
            assertEquals(15150L, totalSum);
        }

        @Test
        public void testLargeValueArithmetic() {
            long billion = 1_000_000_000L;
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { billion * 100, billion * 200 } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { billion * 300, billion * 400 } });

            LongMatrix sum = m1.add(m2);
            assertEquals(billion * 400, sum.get(0, 0));
            assertEquals(billion * 600, sum.get(0, 1));

            LongMatrix diff = m2.subtract(m1);
            assertEquals(billion * 200, diff.get(0, 0));
            assertEquals(billion * 200, diff.get(0, 1));
        }

        @ParameterizedTest
        @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
        public void testAdd_ExplicitModesPreserveBothOperands(final ParallelMode mode) {
            Matrices.runWithParallelMode(mode, () -> {
                final var left = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
                final var right = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
                assertEquals(LongMatrix.wrap(new long[][] { { 2L, 4L, 6L }, { 8L, 10L, 12L } }), left.add(right));
                assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } }), left);
                assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } }), right);
            });
        }

        @Test
        public void testLongOverflow() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { Long.MAX_VALUE, 1L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 1L, Long.MAX_VALUE } });

            LongMatrix sum = m1.add(m2);
            assertTrue(sum.get(0, 0) < 0);

            LongMatrix extremes = LongMatrix.wrap(new long[][] { { Long.MAX_VALUE, Long.MIN_VALUE } });
            assertEquals(Long.MAX_VALUE, extremes.get(0, 0));
            assertEquals(Long.MIN_VALUE, extremes.get(0, 1));
        }
    }

    @Nested
    class AddExactTests {

        @Test
        public void testAddExactSubtractExact_ShapeMismatchMessageMatchesAddAndSubtract() {
            final LongMatrix noRows = new LongMatrix(new long[0][], 3);
            final LongMatrix noColumns = LongMatrix.wrap(new long[][] { {}, {} });

            final IllegalArgumentException addExact = assertThrows(IllegalArgumentException.class, () -> noRows.addExact(noColumns));
            final IllegalArgumentException add = assertThrows(IllegalArgumentException.class, () -> noRows.add(noColumns));
            assertEquals(add.getMessage(), addExact.getMessage());
            assertTrue(addExact.getMessage().startsWith("Cannot add matrices with different shapes"), addExact.getMessage());

            final IllegalArgumentException subtractExact = assertThrows(IllegalArgumentException.class, () -> noRows.subtractExact(noColumns));
            final IllegalArgumentException subtract = assertThrows(IllegalArgumentException.class, () -> noRows.subtract(noColumns));
            assertEquals(subtract.getMessage(), subtractExact.getMessage());
            assertTrue(subtractExact.getMessage().startsWith("Cannot subtract matrices with different shapes"), subtractExact.getMessage());

            assertThrows(IllegalArgumentException.class, () -> noRows.addExact(null));
            assertThrows(IllegalArgumentException.class, () -> noRows.subtractExact(null));
        }

        @Test
        public void testAddExactSubtractExact_DegenerateShapesAndOverflow() {
            final LongMatrix noRows = new LongMatrix(new long[0][], 3);
            assertEquals(0, noRows.addExact(noRows).rowCount());
            assertEquals(3, noRows.addExact(noRows).columnCount());
            assertEquals(3, noRows.subtractExact(noRows).columnCount());

            final LongMatrix noColumns = LongMatrix.wrap(new long[][] { {}, {} });
            assertEquals(2, noColumns.addExact(noColumns).rowCount());
            assertEquals(0, noColumns.subtractExact(noColumns).columnCount());
            assertSame(LongMatrix.empty(), LongMatrix.empty().addExact(LongMatrix.empty()));

            final LongMatrix max = LongMatrix.wrap(new long[][] { { Long.MAX_VALUE, 0L } });
            final LongMatrix one = LongMatrix.wrap(new long[][] { { 1L, 1L } });
            assertThrows(ArithmeticException.class, () -> max.addExact(one));
            assertEquals(Long.MAX_VALUE - 1, max.subtractExact(one).get(0, 0));
            assertThrows(ArithmeticException.class, () -> LongMatrix.wrap(new long[][] { { Long.MIN_VALUE, 0L } }).subtractExact(one));
            // the inputs are never modified, even when an overflow is reported
            assertEquals(Long.MAX_VALUE, max.get(0, 0));
        }

        @Test
        public void testLongExactArithmeticReportsEveryOverflowSite() {
            LongMatrix one = LongMatrix.wrap(new long[][] { { 1 } });
            assertEquals(LongMatrix.wrap(new long[][] { { 3 } }), one.addExact(LongMatrix.wrap(new long[][] { { 2 } })));
            assertEquals(LongMatrix.wrap(new long[][] { { -1 } }), one.subtractExact(LongMatrix.wrap(new long[][] { { 2 } })));
            assertEquals(LongMatrix.wrap(new long[][] { { 11 } }),
                    LongMatrix.wrap(new long[][] { { 1, 2 } }).matrixMultiplyExact(LongMatrix.wrap(new long[][] { { 3 }, { 4 } })));

            assertThrows(ArithmeticException.class, () -> LongMatrix.wrap(new long[][] { { Long.MAX_VALUE } }).addExact(one));
            assertThrows(ArithmeticException.class, () -> LongMatrix.wrap(new long[][] { { Long.MIN_VALUE } }).subtractExact(one));
            assertThrows(ArithmeticException.class,
                    () -> LongMatrix.wrap(new long[][] { { Long.MAX_VALUE, 0 } }).matrixMultiplyExact(LongMatrix.wrap(new long[][] { { 2 }, { 0 } })));
            assertThrows(ArithmeticException.class,
                    () -> LongMatrix.wrap(new long[][] { { Long.MAX_VALUE, 1 } }).matrixMultiplyExact(LongMatrix.wrap(new long[][] { { 1 }, { 1 } })));
        }

        @ParameterizedTest
        @ValueSource(ints = { 1, 147 })
        public void testAddExactAndSubtractExact_HotOverflowKeepsMessage(final int columnCount) {
            final LongMatrix max = rowWithLast(columnCount, Long.MAX_VALUE);
            final LongMatrix min = rowWithLast(columnCount, Long.MIN_VALUE);
            final LongMatrix one = rowWithLast(columnCount, 1L);

            for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
                // Parallel calls are slow, and the sequential ones have already made the overflow check hot.
                final int calls = mode == ParallelMode.FORCE_ON ? HOT_CALLS / 8 : HOT_CALLS;

                Matrices.runWithParallelMode(mode, () -> {
                    assertMessageStaysWhenHot(calls, () -> max.addExact(one));
                    assertMessageStaysWhenHot(calls, () -> min.subtractExact(one));
                });
            }
        }

        /** Checks every pair of boundary values, at the first cell and at a later one. */
        @Test
        public void testExactOperations_AtLongLimitsMatchBigInteger() {
            for (final long x : LONG_BOUNDARY_VALUES) {
                for (final long y : LONG_BOUNDARY_VALUES) {
                    final BigInteger bigX = BigInteger.valueOf(x);
                    final BigInteger bigY = BigInteger.valueOf(y);

                    for (final int columnCount : new int[] { 1, 2, 40 }) {
                        assertLastCell(bigX.add(bigY), columnCount, LongMatrix::addExact, x, y);
                        assertLastCell(bigX.subtract(bigY), columnCount, LongMatrix::subtractExact, x, y);
                    }

                    assertLastCell(bigX.multiply(bigY), 1, LongMatrix::matrixMultiplyExact, x, y);
                }
            }
        }

        @Test
        public void testAddExactAndSubtractExact_SingleOverflowOnEitherSideOfChunkBoundaryIsFound() {
            final int columnCount = 2 * ELEMENTWISE_CHUNK + 3;

            for (final int column : new int[] { 0, 1, ELEMENTWISE_CHUNK - 1, ELEMENTWISE_CHUNK, ELEMENTWISE_CHUNK + 1, 2 * ELEMENTWISE_CHUNK,
                    2 * ELEMENTWISE_CHUNK + 1, columnCount - 1 }) {
                final long[][] left = new long[2][columnCount];
                final long[][] right = new long[2][columnCount];
                final LongMatrix a = LongMatrix.wrap(left);
                final LongMatrix b = LongMatrix.wrap(right);
                right[1][column] = 1L;

                for (final ParallelMode mode : ParallelMode.values()) {
                    Matrices.runWithParallelMode(mode, () -> {
                        left[1][column] = Long.MAX_VALUE;
                        assertThrows(ArithmeticException.class, () -> a.addExact(b), () -> column + " " + mode);
                        assertEquals(Long.MAX_VALUE - 1, a.subtractExact(b).get(1, column));

                        left[1][column] = Long.MIN_VALUE;
                        assertThrows(ArithmeticException.class, () -> a.subtractExact(b), () -> column + " " + mode);
                        assertEquals(Long.MIN_VALUE + 1, a.addExact(b).get(1, column));
                    });
                }
            }
        }

        @Test
        public void testAddExactAndSubtractExact_SequentialMultiRowValidAndLaterRowOverflow() {
            final LongMatrix lSeqA = LongMatrix.wrap(new long[][] { { 10L, 20L }, { 30L, 40L }, { 50L, 60L } });
            final LongMatrix lSeqB = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L }, { 5L, 6L } });
            assertEquals(LongMatrix.wrap(new long[][] { { 11L, 22L }, { 33L, 44L }, { 55L, 66L } }),
                    under(ParallelMode.FORCE_OFF, () -> lSeqA.addExact(lSeqB)));
            assertEquals(LongMatrix.wrap(new long[][] { { 9L, 18L }, { 27L, 36L }, { 45L, 54L } }),
                    under(ParallelMode.FORCE_OFF, () -> lSeqA.subtractExact(lSeqB)));
            final LongMatrix lAddOvf = LongMatrix.wrap(new long[][] { { 10L, 20L }, { 30L, Long.MAX_VALUE }, { 50L, 60L } });
            final LongMatrix lSubOvf = LongMatrix.wrap(new long[][] { { 10L, 20L }, { 30L, Long.MIN_VALUE }, { 50L, 60L } });
            assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_OFF, () -> lAddOvf.addExact(lSeqB)));
            assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_OFF, () -> lSubOvf.subtractExact(lSeqB)));
        }
    }

    @Nested
    class SubtractTests {

        @Test
        public void testSubtract() {
            LongMatrix matrixA = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            LongMatrix matrixB = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });

            LongMatrix diff = matrixA.subtract(matrixB);
            assertEquals(4L, diff.get(0, 0));
            assertEquals(4L, diff.get(0, 1));
            assertEquals(4L, diff.get(1, 0));
            assertEquals(4L, diff.get(1, 1));
        }

        @Test
        public void testSubtract_DifferentDimensions() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            assertThrows(IllegalArgumentException.class, () -> m1.subtract(LongMatrix.wrap(new long[][] { { 1L, 2L, 3L } })));
            assertThrows(IllegalArgumentException.class,
                    () -> LongMatrix.wrap(new long[][] { { 1L, 2L } }).subtract(LongMatrix.wrap(new long[][] { { 3L, 4L }, { 5L, 6L } })));
            assertThrows(IllegalArgumentException.class, () -> LongMatrix.wrap(new long[][] { { 1L, 2L } }).subtract(LongMatrix.wrap(new long[][] { { 3L } })));
        }

        @ParameterizedTest
        @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
        public void testSubtract_ExplicitModesPreserveBothOperands(final ParallelMode mode) {
            Matrices.runWithParallelMode(mode, () -> {
                final var left = LongMatrix.wrap(new long[][] { { 7L, 8L, 9L }, { 10L, 11L, 12L } });
                final var right = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
                assertEquals(LongMatrix.wrap(new long[][] { { 6L, 6L, 6L }, { 6L, 6L, 6L } }), left.subtract(right));
                assertEquals(LongMatrix.wrap(new long[][] { { 7L, 8L, 9L }, { 10L, 11L, 12L } }), left);
                assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } }), right);
            });
        }
    }

    @Nested
    class MatrixMultiplyTests {

        @Test
        public void testMultiply() {
            LongMatrix matrixA = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix matrixB = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });

            LongMatrix product = matrixA.matrixMultiply(matrixB);
            assertEquals(2, product.rowCount());
            assertEquals(2, product.columnCount());
            assertArrayEquals(new long[] { 19L, 22L }, product.rowCopy(0));
            assertArrayEquals(new long[] { 43L, 50L }, product.rowCopy(1));
        }

        @Test
        public void testMatrixMultiply_IncompatibleDimensions() {
            assertThrows(IllegalArgumentException.class,
                    () -> LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } }).matrixMultiply(LongMatrix.wrap(new long[][] { { 1L, 2L, 3L } })));
            assertThrows(IllegalArgumentException.class,
                    () -> LongMatrix.wrap(new long[][] { { 1L, 2L } }).matrixMultiply(LongMatrix.wrap(new long[][] { { 3L } })));
        }

        @Test
        public void testMatrixMultiply_RectangularMatrices() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L } }); // 1x3
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 4L }, { 5L }, { 6L } }); // 3x1
            LongMatrix product = m1.matrixMultiply(m2);

            assertEquals(1, product.rowCount());
            assertEquals(1, product.columnCount());
            assertEquals(32L, product.get(0, 0));
        }

        @Test
        public void testMatrixMultiply_WithLargeValues() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1000000L, 2000000L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 3000000L }, { 4000000L } });
            LongMatrix product = m1.matrixMultiply(m2);
            assertEquals(11000000000000L, product.get(0, 0));
        }

        @Test
        public void testMatrixMultiply_LargeLongValues_DoesNotTruncateToInt() {
            long large = 1_000_000_000L;
            LongMatrix a = LongMatrix.wrap(new long[][] { { large, large }, { 0L, 0L } });
            LongMatrix b = LongMatrix.wrap(new long[][] { { 2L, 0L }, { 3L, 0L } });
            LongMatrix product = a.matrixMultiply(b);
            assertEquals(5_000_000_000L, product.get(0, 0));
            assertEquals(0L, product.get(0, 1));
        }

        @ParameterizedTest
        @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
        public void testMatrixMultiply_ExplicitModesComputeRectangularProduct(final ParallelMode mode) {
            Matrices.runWithParallelMode(mode, () -> {
                final var left = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L }, { 5L, 6L } });
                final var right = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
                assertEquals(LongMatrix.wrap(new long[][] { { 9L, 12L, 15L }, { 19L, 26L, 33L }, { 29L, 40L, 51L } }), left.matrixMultiply(right));
                assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L }, { 5L, 6L } }), left);
                assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } }), right);
            });
        }

        @Test
        public void testMatrixMultiply_EmptyProductReturnsCanonicalEmpty() {
            LongMatrix product = LongMatrix.empty().matrixMultiply(LongMatrix.empty());
            assertSame(LongMatrix.empty(), product);
            assertTrue(product.isEmpty());
        }

        @Test
        public void testParallelMatrixVectorProduct_MatchesWrappingReferenceForEveryRowGrouping() {
            // Row counts below, at and far above the parallel task target (row groups vs. one task per row), inner
            // dimensions from 1 to above one packed chunk of the right-hand column (65,536), so later chunks accumulate
            // onto earlier ones in parallel too.
            final int[][] shapes = { { 2, 1 }, { 2, 3 }, { 5, 7 }, { 63, 4 }, { 64, 2 }, { 70, 1 }, { 129, 33 }, { 5000, 3 }, { 20000, 8 }, { 3, 70000 },
                    { 64, 65537 } };
            final Random rnd = new Random(31);

            for (final int[] shape : shapes) {
                final long[][] left = randomRows(rnd, shape[0], shape[1]);
                final long[][] right = randomRows(rnd, shape[1], 1);
                final long[][] expected = wrappingProduct(left, right);
                final LongMatrix a = LongMatrix.wrap(left);
                final LongMatrix b = LongMatrix.wrap(right);

                final LongMatrix sequential = under(ParallelMode.FORCE_OFF, () -> a.matrixMultiply(b));
                final LongMatrix parallel = under(ParallelMode.FORCE_ON, () -> a.matrixMultiply(b));

                assertEquals(shape[0], parallel.rowCount(), () -> "rows of " + shape[0] + "x" + shape[1]);
                assertEquals(1, parallel.columnCount());

                for (int i = 0; i < shape[0]; i++) {
                    final int row = i;
                    assertEquals(expected[i][0], sequential.get(i, 0), () -> "sequential " + shape[0] + "x" + shape[1] + " row " + row);
                    assertEquals(expected[i][0], parallel.get(i, 0), () -> "parallel " + shape[0] + "x" + shape[1] + " row " + row);
                }
            }
        }

        @Test
        public void testParallelMatrixVectorProduct_LeavesOperandsUntouchedAndOwnsItsRows() {
            final long[][] left = { { 1L, 2L }, { 3L, 4L }, { 5L, 6L } };
            final long[][] right = { { 7L }, { 8L } };
            final LongMatrix a = LongMatrix.copyOf(left);
            final LongMatrix b = LongMatrix.copyOf(right);

            final LongMatrix product = under(ParallelMode.FORCE_ON, () -> a.matrixMultiply(b));

            assertArrayEquals(new long[] { 23L, 53L, 83L }, product.columnCopy(0));
            assertEquals(LongMatrix.wrap(left), a);
            assertEquals(LongMatrix.wrap(right), b);

            product.set(0, 0, 0L);
            assertEquals(53L, product.get(1, 0));
        }

        @Test
        public void testMatrixMultiply_VectorProductsPackColumnInBoundedChunks() {
            final int inner = 150_000;
            final long[][] left = new long[3][inner];
            final long[][] right = new long[inner][1];
            final Random random = new Random(41);

            for (int k = 0; k < inner; k++) {
                for (int i = 0; i < 3; i++) {
                    left[i][k] = random.nextInt(2001) - 1000;
                }

                right[k][0] = random.nextInt(2001) - 1000;
            }

            final long[] expected = new long[3];

            for (int i = 0; i < 3; i++) {
                for (int k = 0; k < inner; k++) {
                    expected[i] += left[i][k] * right[k][0];
                }
            }

            final LongMatrix l = LongMatrix.wrap(left);
            final LongMatrix r = LongMatrix.wrap(right);

            for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
                final LongMatrix product = under(mode, () -> l.matrixMultiply(r));
                final LongMatrix exact = under(mode, () -> l.matrixMultiplyExact(r));

                for (int i = 0; i < 3; i++) {
                    assertEquals(expected[i], product.get(i, 0), mode + " multiply row " + i);
                    assertEquals(expected[i], exact.get(i, 0), mode + " exact row " + i);
                }
            }

            // The checked path (a product that may overflow) reads the column in place and still reports overflow.
            right[inner - 1][0] = Long.MAX_VALUE;
            left[2][inner - 1] = 2;
            assertThrows(ArithmeticException.class, () -> l.matrixMultiplyExact(LongMatrix.wrap(right)));

            // Temporary memory is one chunk, not a copy of the column.
            final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

            if (threads != null) {
                right[inner - 1][0] = 1;
                left[2][inner - 1] = 1;
                final LongMatrix r2 = LongMatrix.wrap(right);
                l.matrixMultiply(r2); // warm up
                final long column = allocatedBytes(threads, () -> new long[inner].hashCode());
                final long multiplyBytes = allocatedBytes(threads, () -> under(ParallelMode.FORCE_OFF, () -> l.matrixMultiply(r2)));
                final long exactBytes = allocatedBytes(threads, () -> l.matrixMultiplyExact(r2));
                assertTrue(multiplyBytes < column / 2, "matrixMultiply allocated " + multiplyBytes + " bytes; a column copy is " + column);
                assertTrue(exactBytes < column / 2, "matrixMultiplyExact allocated " + exactBytes + " bytes; a column copy is " + column);
            }
        }

        @Test
        public void testMatrixMultiply_DirectUncheckedTiledParallelFallbackAndHeapGuardedParallelTiled() {
            // Direct small-heap test of LongMatrix.multiplyUncheckedTiled (< 500 KiB on any CPU count).
            final int lDirectM = 70;
            final int lDirectK = 140;
            final int lDirectN = 200;
            final long[][] ldLeft = new long[lDirectM][lDirectK];
            final long[][] ldRight = new long[lDirectK][lDirectN];
            final Random ldRng = new Random(93);
            for (int i = 0; i < lDirectM; i++) {
                if (i % 7 == 0) {
                    continue;
                }
                for (int k = 0; k < lDirectK; k++) {
                    ldLeft[i][k] = (k % 4 == 0) ? 0L : ldRng.nextInt(500) - 250;
                }
            }
            for (int k = 0; k < lDirectK; k++) {
                for (int j = 0; j < lDirectN; j++) {
                    ldRight[k][j] = ldRng.nextInt(500) - 250;
                }
            }
            final long[][] ldTiledOut = LongMatrix.newRows(lDirectM, lDirectN);
            LongMatrix.multiplyUncheckedTiled(ldLeft, ldRight, ldTiledOut, 0, lDirectM, 0, lDirectN, lDirectK);
            assertEquals(under(ParallelMode.FORCE_OFF, () -> LongMatrix.wrap(ldLeft).matrixMultiply(LongMatrix.wrap(ldRight))), LongMatrix.wrap(ldTiledOut));

            // Parallel fallback branch: blockRows >= 32 && !shouldTileMatrixMultiply(...).
            final int lTiledRows = 32 * Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT;
            final long[][] lTallTinyLeft = new long[lTiledRows][4];
            final long[][] lTinyRight = { { 1L, 2L, 3L, 4L }, { 5L, 6L, 7L, 8L }, { 9L, 10L, 11L, 12L }, { 13L, 14L, 15L, 16L } };
            for (int i = 0; i < lTiledRows; i++) {
                lTallTinyLeft[i][0] = i % 5;
                lTallTinyLeft[i][3] = 1L;
            }
            final LongMatrix lFallbackProd = under(ParallelMode.FORCE_ON, () -> LongMatrix.wrap(lTallTinyLeft).matrixMultiply(LongMatrix.wrap(lTinyRight)));
            assertEquals(13L, lFallbackProd.get(0, 0));
            assertEquals(((lTiledRows - 1) % 5) * 4L + 16L, lFallbackProd.get(lTiledRows - 1, 3));

            // End-to-end parallel tiled LongMatrix.matrixMultiply (blockRows >= 32 && right >= 3 MiB), heap-guarded.
            final int lTiledInner = 768;
            final int lTiledCols = 512;
            final long requiredLongHeap = ((long) lTiledRows * lTiledInner * Long.BYTES) + ((long) lTiledInner * lTiledCols * Long.BYTES)
                    + ((long) lTiledRows * lTiledCols * Long.BYTES);
            if (Runtime.getRuntime().maxMemory() >= requiredLongHeap * 3L) {
                final long[][] sparseLongLeft = new long[lTiledRows][lTiledInner];
                final long[][] longRightData = new long[lTiledInner][lTiledCols];
                for (int j = 0; j < lTiledCols; j++) {
                    longRightData[0][j] = j + 1L;
                    longRightData[128][j] = (j % 5) - 2L;
                    longRightData[lTiledInner - 1][j] = 1_000_000L + j;
                }
                for (int i = 0; i < lTiledRows; i++) {
                    sparseLongLeft[i][0] = (i % 7) + 1L;
                    sparseLongLeft[i][128] = -3L;
                    sparseLongLeft[i][lTiledInner - 1] = 2L;
                }
                final LongMatrix tiledLongProd = under(ParallelMode.FORCE_ON,
                        () -> LongMatrix.wrap(sparseLongLeft).matrixMultiply(LongMatrix.wrap(longRightData)));
                for (final int i : new int[] { 0, 31, 32, lTiledRows - 1 }) {
                    for (final int j : new int[] { 0, 127, 128, lTiledCols - 1 }) {
                        final long expected = sparseLongLeft[i][0] * longRightData[0][j] + sparseLongLeft[i][128] * longRightData[128][j]
                                + sparseLongLeft[i][lTiledInner - 1] * longRightData[lTiledInner - 1][j];
                        assertEquals(expected, tiledLongProd.get(i, j));
                    }
                }
            }
        }
    }

    @Nested
    class MatrixMultiplyExactTests {

        @Test
        public void testMatrixMultiplyExact_AcceptsIntermediateOverflowWhenTermsCancel() {
            final LongMatrix column = LongMatrix.wrap(new long[][] { { 1L }, { 1L }, { 1L } });

            // Intermediate running sum MAX + 1 exceeds Long.MAX_VALUE, but the -1 term brings the exact dot product back into long range.
            final LongMatrix cancellingSum = LongMatrix.wrap(new long[][] { { Long.MAX_VALUE, 1L, -1L } });
            assertEquals(Long.MAX_VALUE, cancellingSum.matrixMultiplyExact(column).get(0, 0));
            assertEquals(Long.MAX_VALUE, cancellingSum.matrixMultiply(column).get(0, 0));

            // The same terms in any k order produce the identical exact result.
            final LongMatrix reordered = LongMatrix.wrap(new long[][] { { Long.MAX_VALUE, -1L, 1L } });
            assertEquals(Long.MAX_VALUE, reordered.matrixMultiplyExact(column).get(0, 0));

            // Individual 128-bit products (+2^64 and -2^64) that cancel to 0 succeed, whereas an uncancelled +2^63 overflows.
            final LongMatrix bigTerms = LongMatrix.wrap(new long[][] { { 1L << 62, -(1L << 62) } });
            final LongMatrix fours = LongMatrix.wrap(new long[][] { { 4L }, { 4L } });
            assertEquals(0L, bigTerms.matrixMultiplyExact(fours).get(0, 0));
            assertThrows(ArithmeticException.class, () -> bigTerms.matrixMultiplyExact(LongMatrix.wrap(new long[][] { { 4L }, { 2L } })));

            // Degenerate shapes keep the exact product's shape.
            final LongMatrix nx0 = LongMatrix.wrap(new long[][] { {}, {} });
            final LongMatrix zx3 = new LongMatrix(new long[0][], 3);
            final LongMatrix product = nx0.matrixMultiplyExact(zx3);
            assertEquals(2, product.rowCount());
            assertEquals(3, product.columnCount());
            assertEquals(nx0.matrixMultiply(zx3), product);
        }

        @Test
        public void testMatrixMultiplyExact_RejectsIncompatibleInnerDimensions() {
            final var left = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            final var right = LongMatrix.wrap(new long[][] { { 3L, 4L } });
            assertThrows(IllegalArgumentException.class, () -> left.matrixMultiplyExact(right));
        }

        @Test
        public void testMatrixMultiplyExact_MatchesWrappingProductWhenNothingOverflows() {
            final Random random = new Random(20261027L);

            for (int trial = 0; trial < 300; trial++) {
                final int rows = random.nextInt(6);
                final int inner = random.nextInt(6);
                final int cols = random.nextInt(6);
                final long[][] left = new long[rows][inner];
                final long[][] right = new long[inner][cols];

                for (final long[][] array : List.of(left, right)) {
                    for (final long[] row : array) {
                        for (int j = 0; j < row.length; j++) {
                            row[j] = random.nextInt(2001) - 1000;
                        }
                    }
                }

                final LongMatrix a = new LongMatrix(left, inner);
                final LongMatrix b = new LongMatrix(right, cols);
                final LongMatrix exact = a.matrixMultiplyExact(b);

                assertEquals(a.matrixMultiply(b), exact);
                assertEquals(rows, exact.rowCount());
                assertEquals(cols, exact.columnCount());
            }
        }

        @Test
        public void testMatrixMultiplyExact_DetectsOverflowInAnyCell() {
            final LongMatrix maxInLastColumn = LongMatrix.wrap(new long[][] { { 1L, Long.MAX_VALUE }, { 1L, 1L } });

            final LongMatrix lastRowOnly = LongMatrix.wrap(new long[][] { { 0L, 0L }, { 0L, 0L }, { 1L, 1L } });
            assertThrows(ArithmeticException.class, () -> lastRowOnly.matrixMultiplyExact(maxInLastColumn));

            final LongMatrix two = LongMatrix.wrap(new long[][] { { 2L } });
            assertThrows(ArithmeticException.class, () -> two.matrixMultiplyExact(LongMatrix.wrap(new long[][] { { 1L, Long.MAX_VALUE } })));

            final LongMatrix firstRowsOnly = LongMatrix.wrap(new long[][] { { 0L, 0L }, { 0L, 0L } });
            assertEquals(LongMatrix.wrap(new long[][] { { 0L, 0L }, { 0L, 0L } }), firstRowsOnly.matrixMultiplyExact(maxInLastColumn));
        }

        @Test
        public void testExactOneColumnProductThatCannotOverflow_UsesParallelMatrixVectorPath() {
            // matrixMultiplyExact delegates provably non-overflowing one-column products to matrixMultiply.
            final Random rnd = new Random(32);
            final long[][] left = new long[3000][5];
            final long[][] right = new long[5][1];

            for (final long[] row : left) {
                for (int j = 0; j < row.length; j++) {
                    row[j] = rnd.nextInt(2001) - 1000;
                }
            }

            for (final long[] row : right) {
                row[0] = rnd.nextInt(2001) - 1000;
            }

            final long[][] expected = wrappingProduct(left, right);
            final LongMatrix product = under(ParallelMode.FORCE_ON, () -> LongMatrix.wrap(left).matrixMultiplyExact(LongMatrix.wrap(right)));

            for (int i = 0; i < left.length; i++) {
                assertEquals(expected[i][0], product.get(i, 0));
            }
        }

        @Test
        public void testMatrixMultiplyExact_HotOneByOneOverflowKeepsMessage() {
            final LongMatrix left = rowWithLast(1, Long.MIN_VALUE);
            final LongMatrix right = rowWithLast(1, -1L);

            assertMessageStaysWhenHot(HOT_CALLS, () -> left.matrixMultiplyExact(right));
        }

        @Test
        public void testMatrixMultiplyExact_SumZeroModulo128BitsOverflows() {
            // Four terms of 2^126 make 2^128, whose low 128 bits are all zero.
            for (final int columns : EXACT_MULTIPLY_RESULT_COLUMNS) {
                for (final int rows : new int[] { 1, 2, 5 }) {
                    final LongMatrix left = filled(rows, 4, Long.MIN_VALUE);
                    final LongMatrix right = filled(4, columns, Long.MIN_VALUE);

                    for (final ParallelMode mode : ParallelMode.values()) {
                        Matrices.runWithParallelMode(mode, () -> assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right),
                                () -> rows + " x 4 x " + columns + " " + mode));
                    }
                }
            }
        }

        /** Each cell is exactly 2^128. Reduced to 128 bits it would look like zero, so the 128-bit path must not take this product. */
        @ParameterizedTest
        @EnumSource(ParallelMode.class)
        public void testMatrixMultiplyExact_SumJustBeyondAccumulatorBoundOverflows(final ParallelMode mode) {
            final long max = Long.MAX_VALUE;
            final long factor = (1L << 32) + 1;
            final LongMatrix left = LongMatrix.wrap(new long[][] { { max, max, max, max, 4 * ((1L << 32) - 1) } });
            final LongMatrix right = LongMatrix.wrap(new long[][] { { max, max }, { max, max }, { max, max }, { max, max }, { factor, factor } });

            Matrices.runWithParallelMode(mode,
                    () -> assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right)).getMessage()));
        }

        @Test
        public void testMatrixMultiplyExact_PartialSumsNearAccumulatorLimitMatchBigInteger() {
            final Random random = new Random(32);

            // Magnitudes of about 2^leftBits and 2^rightBits put the partial sums on both sides of 2^127.
            for (int leftBits = 58; leftBits <= 63; leftBits++) {
                for (int rightBits = 58; rightBits <= 63; rightBits++) {
                    for (final int pairs : new int[] { 1, 3, 8 }) {
                        for (final int columns : new int[] { 1, 4 }) {
                            for (final int rows : new int[] { 1, 2, 5 }) {
                                assertExactProductMatchesBigInteger(cancellingOperands(rows, pairs, columns, leftBits, rightBits, random));
                            }
                        }
                    }
                }
            }

            assertExactProductMatchesBigInteger(cancellingOperands(2, 2, Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH + 3, 40, 40, random));
            assertExactProductMatchesBigInteger(cancellingOperands(2, 2, Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH + 3, 63, 63, random));
        }

        /** Every column has its own right-hand cells, so a chunk that read the cells of another column would show. */
        @ParameterizedTest
        @EnumSource(ParallelMode.class)
        public void testMatrixMultiplyExact_SecondChunkOfWideResultReadsOwnColumns(final ParallelMode mode) {
            final int columnCount = Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH + 3;
            final long[][] right = new long[2][columnCount];
            final long[] expected = new long[columnCount];

            for (int j = 0; j < columnCount; j++) {
                // (2^40 * j) + (j - 2^40 * j) = j
                right[0][j] = j;
                right[1][j] = j - ((long) j << 40);
                expected[j] = j;
            }

            final LongMatrix left = LongMatrix.wrap(new long[][] { { 1L << 40, 1L } });

            Matrices.runWithParallelMode(mode, () -> assertArrayEquals(expected, left.matrixMultiplyExact(LongMatrix.wrap(right)).rowView(0), mode.toString()));
        }

        @Test
        public void testMatrixMultiplyExact_AgreesWithBigIntegerOnBothSidesOfNoOverflowBound() {
            final long boundFactor = Long.MAX_VALUE / 49; // 49 divides Long.MAX_VALUE, so 7 * 7 * boundFactor == Long.MAX_VALUE

            final long[][] sevens = { { 7, 7, 7, 7, 7, 7, 7 }, { -7, -7, -7, -7, -7, -7, -7 } };
            final long[][] onBound = new long[7][2];

            for (final long[] row : onBound) {
                row[0] = boundFactor;
                row[1] = -boundFactor;
            }

            assertExactProductMatchesReference("on the bound", sevens, onBound, 7, 2);
            assertEquals(Long.MAX_VALUE, LongMatrix.wrap(sevens).matrixMultiplyExact(LongMatrix.wrap(onBound)).get(0, 0));

            final long[][] pastBound = new long[7][2];

            for (final long[] row : pastBound) {
                row[0] = boundFactor + 1;
                row[1] = 1;
            }

            assertThrows(ArithmeticException.class, () -> LongMatrix.wrap(sevens).matrixMultiplyExact(LongMatrix.wrap(pastBound)));

            final long half = Long.MAX_VALUE / 2 + 1;
            assertThrows(ArithmeticException.class,
                    () -> LongMatrix.wrap(new long[][] { { half, half } }).matrixMultiplyExact(LongMatrix.wrap(new long[][] { { 1, 1 }, { 1, 1 } })));
            assertEquals(Long.MAX_VALUE,
                    LongMatrix.wrap(new long[][] { { Long.MAX_VALUE, 1, -1 } })
                            .matrixMultiplyExact(LongMatrix.wrap(new long[][] { { 1, 1 }, { 1, 1 }, { 1, 1 } }))
                            .get(0, 0));

            assertExactProductMatchesReference("MIN on the left", new long[][] { { Long.MIN_VALUE, 0 } }, new long[][] { { 1, 1 }, { 0, 0 } }, 2, 2);
            assertThrows(ArithmeticException.class,
                    () -> LongMatrix.wrap(new long[][] { { Long.MIN_VALUE, 0 } }).matrixMultiplyExact(LongMatrix.wrap(new long[][] { { -1, 1 }, { 0, 0 } })));
            assertThrows(ArithmeticException.class,
                    () -> LongMatrix.wrap(new long[][] { { -1, 0 } }).matrixMultiplyExact(LongMatrix.wrap(new long[][] { { 1, Long.MIN_VALUE }, { 0, 0 } })));
        }

        @Test
        public void testMatrixMultiplyExact_AgreesWithBigIntegerOnRandomMagnitudes() {
            final Random random = new Random(29);
            final long[] specials = { 0, 1, -1, Long.MAX_VALUE, Long.MIN_VALUE, Long.MAX_VALUE / 2, Long.MIN_VALUE / 2, 1L << 31, -(1L << 32), 3037000499L,
                    -3037000500L };

            for (int trial = 0; trial < 4000; trial++) {
                final int rows = random.nextInt(4);
                final int inner = random.nextInt(5);
                final int columns = random.nextInt(4);
                final int magnitude = random.nextInt(5);
                final long[][] left = new long[rows][inner];
                final long[][] right = new long[inner][columns];

                for (final long[][] side : new long[][][] { left, right }) {
                    for (final long[] row : side) {
                        for (int j = 0; j < row.length; j++) {
                            row[j] = switch (magnitude) {
                                case 0 -> random.nextInt(2001) - 1000;
                                case 1 -> random.nextInt();
                                case 2 -> random.nextLong() >> 20;
                                case 3 -> random.nextLong();
                                default -> specials[random.nextInt(specials.length)];
                            };
                        }
                    }
                }

                assertExactProductMatchesReference("trial " + trial, left, right, inner, columns);
            }
        }

        @Test
        public void testMatrixMultiplyExact_ExtremeValuesWithAllZeroOperand() {
            final LongMatrix extremeLeft = LongMatrix.wrap(new long[][] { { Long.MIN_VALUE, Long.MAX_VALUE }, { -1L, 42L } });
            final LongMatrix zeroRight = LongMatrix.wrap(new long[2][3]);
            assertEquals(LongMatrix.wrap(new long[2][3]), extremeLeft.matrixMultiplyExact(zeroRight));

            final LongMatrix zeroOuter = LongMatrix.wrap(new long[5][1])
                    .matrixMultiplyExact(LongMatrix.wrap(new long[][] { { Long.MAX_VALUE, Long.MIN_VALUE } }));
            assertEquals(LongMatrix.wrap(new long[5][2]), zeroOuter);
        }

        @Test
        public void testMatrixMultiplyExact_160BitSignedCarryAccumulationAcrossShapesAndModes() {
            final long[] row0 = new long[16];
            Arrays.fill(row0, 0, 5, Long.MIN_VALUE);
            Arrays.fill(row0, 5, 15, 1L << 62);
            row0[15] = 42L;
            final long[] row1 = new long[16];
            row1[0] = 1L;
            row1[1] = -1L;
            row1[15] = Long.MIN_VALUE;
            final long[][] rightRows = new long[16][2];
            for (int k = 0; k < 15; k++) {
                rightRows[k][0] = Long.MIN_VALUE;
                rightRows[k][1] = 1L;
            }
            rightRows[15][0] = 1L;
            rightRows[15][1] = 1L;
            final LongMatrix left160 = LongMatrix.wrap(new long[][] { row0, row1 });
            final LongMatrix right160 = LongMatrix.wrap(rightRows);

            for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
                final LongMatrix col0Only = right160.copyRegion(0, 16, 0, 1);
                final LongMatrix exactVec = under(mode, () -> left160.matrixMultiplyExact(col0Only));
                assertEquals(42L, exactVec.get(0, 0));
                assertEquals(Long.MIN_VALUE, exactVec.get(1, 0));

                final LongMatrix twoCols = col0Only.stackHorizontally(col0Only);
                final LongMatrix exactMat = under(mode, () -> left160.matrixMultiplyExact(twoCols));
                assertEquals(42L, exactMat.get(0, 0));
                assertEquals(42L, exactMat.get(0, 1));
                assertEquals(Long.MIN_VALUE, exactMat.get(1, 0));

                rightRows[0][1] = -1L;
                final LongMatrix overflowingRight = LongMatrix.wrap(rightRows);
                assertThrows(ArithmeticException.class, () -> under(mode, () -> left160.matrixMultiplyExact(overflowingRight)));
                rightRows[0][1] = 1L;
            }
        }

        @Test
        public void testMatrixMultiplyExact_160BitCarry2EdgeCasesAcrossAllFourKernels() {
            final long[] leftVec = { -1L, 1L, -(1L << 62), 1L << 62, Long.MIN_VALUE, Long.MIN_VALUE, Long.MAX_VALUE, -Long.MAX_VALUE, -3L, 3L, Long.MAX_VALUE };
            final long[] rightVec = { 1L, 1L, 1L << 62, 1L << 62, -2L, 2L, Long.MAX_VALUE, Long.MAX_VALUE, 1L, 1L, 1L };
            BigInteger exactSum = BigInteger.ZERO;
            for (int k = 0; k < leftVec.length; k++) {
                exactSum = exactSum.add(BigInteger.valueOf(leftVec[k]).multiply(BigInteger.valueOf(rightVec[k])));
            }
            assertEquals(BigInteger.valueOf(Long.MAX_VALUE), exactSum);

            // 1. 1xK * Kx1 (multiplyExactVectorCell)
            final long[][] rightCol = new long[rightVec.length][1];
            for (int k = 0; k < rightVec.length; k++) {
                rightCol[k][0] = rightVec[k];
            }
            final LongMatrix rColMat = LongMatrix.wrap(rightCol);
            assertEquals(Long.MAX_VALUE, LongMatrix.wrap(new long[][] { leftVec }).matrixMultiplyExact(rColMat).get(0, 0));

            // 2. 4xK * Kx1 (multiplyExactPackedVectorCell, sequential and parallel)
            final long[][] fourRows = new long[4][leftVec.length];
            fourRows[0] = leftVec.clone();
            fourRows[1] = new long[leftVec.length]; // zero row
            fourRows[2] = leftVec.clone();
            fourRows[2][leftVec.length - 1] = Long.MIN_VALUE;
            fourRows[3] = leftVec.clone();
            final LongMatrix mFour = LongMatrix.wrap(fourRows);
            for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
                final LongMatrix res = under(mode, () -> mFour.matrixMultiplyExact(rColMat));
                assertEquals(Long.MAX_VALUE, res.get(0, 0));
                assertEquals(0L, res.get(1, 0));
                assertEquals(Long.MIN_VALUE, res.get(2, 0));
                assertEquals(Long.MAX_VALUE, res.get(3, 0));
            }

            // 3. 4xK * Kx4 (accumulateExactRow) and 4. 32xK * Kx32 (accumulateExactRowBand in parallel)
            final long[][] right4 = new long[rightVec.length][4];
            for (int k = 0; k < rightVec.length; k++) {
                for (int j = 0; j < 4; j++) {
                    right4[k][j] = rightVec[k];
                }
            }
            final LongMatrix exact4x4 = mFour.matrixMultiplyExact(LongMatrix.wrap(right4));
            for (int j = 0; j < 4; j++) {
                assertEquals(Long.MAX_VALUE, exact4x4.get(0, j));
                assertEquals(0L, exact4x4.get(1, j));
                assertEquals(Long.MIN_VALUE, exact4x4.get(2, j));
            }

            final long[][] left32 = new long[32][leftVec.length];
            final long[][] right32 = new long[rightVec.length][32];
            for (int i = 0; i < 32; i++) {
                left32[i] = i % 2 == 0 ? leftVec.clone() : new long[leftVec.length];
            }
            for (int k = 0; k < rightVec.length; k++) {
                Arrays.fill(right32[k], rightVec[k]);
            }
            final LongMatrix exact32Par = under(ParallelMode.FORCE_ON, () -> LongMatrix.wrap(left32).matrixMultiplyExact(LongMatrix.wrap(right32)));
            for (int i = 0; i < 32; i++) {
                assertEquals(i % 2 == 0 ? Long.MAX_VALUE : 0L, exact32Par.get(i, 31));
            }

            // Pushing +1 over Long.MAX_VALUE overflows cleanly across all 4 exact kernels.
            final long[] overflowLeft = Arrays.copyOf(leftVec, leftVec.length + 1);
            final long[][] overflowRightCol = new long[rightVec.length + 1][1];
            overflowLeft[leftVec.length] = 1L;
            for (int k = 0; k < rightVec.length; k++) {
                overflowRightCol[k][0] = rightVec[k];
            }
            overflowRightCol[rightVec.length][0] = 1L;
            final LongMatrix ovfRCol = LongMatrix.wrap(overflowRightCol);

            assertThrows(ArithmeticException.class, () -> LongMatrix.wrap(new long[][] { overflowLeft }).matrixMultiplyExact(ovfRCol));

            final long[][] ovfFour = new long[4][overflowLeft.length];
            ovfFour[0] = Arrays.copyOf(leftVec, overflowLeft.length);
            ovfFour[1] = new long[overflowLeft.length];
            ovfFour[2] = overflowLeft.clone();
            ovfFour[3] = Arrays.copyOf(leftVec, overflowLeft.length);
            final LongMatrix ovfFourMat = LongMatrix.wrap(ovfFour);
            assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_OFF, () -> ovfFourMat.matrixMultiplyExact(ovfRCol)));
            assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_ON, () -> ovfFourMat.matrixMultiplyExact(ovfRCol)));

            final long[][] ovfRight4 = new long[overflowRightCol.length][4];
            for (int k = 0; k < overflowRightCol.length; k++) {
                Arrays.fill(ovfRight4[k], overflowRightCol[k][0]);
            }
            assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_OFF, () -> ovfFourMat.matrixMultiplyExact(LongMatrix.wrap(ovfRight4))));

            final long[][] ovfLeft32 = new long[32][overflowLeft.length];
            final long[][] ovfRight32 = new long[overflowRightCol.length][32];
            for (int i = 0; i < 32; i++) {
                ovfLeft32[i] = i == 17 ? overflowLeft.clone() : Arrays.copyOf(leftVec, overflowLeft.length);
            }
            for (int k = 0; k < overflowRightCol.length; k++) {
                Arrays.fill(ovfRight32[k], overflowRightCol[k][0]);
            }
            assertThrows(ArithmeticException.class,
                    () -> under(ParallelMode.FORCE_ON, () -> LongMatrix.wrap(ovfLeft32).matrixMultiplyExact(LongMatrix.wrap(ovfRight32))));
        }

        @Test
        public void testMatrixMultiplyExact_ParallelPackedAndLargeUnpackedVectorOverflow() {
            final int packedCancelRows = 4096;
            final int packedCancelK = 128;
            final long[][] packedCancelLeft = new long[packedCancelRows][packedCancelK];
            final long[][] packedCancelRight = new long[packedCancelK][1];
            for (int k = 0; k < packedCancelK; k++) {
                packedCancelRight[k][0] = 2L;
            }
            for (int i = 0; i < packedCancelRows; i++) {
                Arrays.fill(packedCancelLeft[i], 1L);
            }
            packedCancelLeft[packedCancelRows / 2][0] = Long.MAX_VALUE;
            assertThrows(ArithmeticException.class,
                    () -> under(ParallelMode.FORCE_ON, () -> LongMatrix.wrap(packedCancelLeft).matrixMultiplyExact(LongMatrix.wrap(packedCancelRight))));

            // Large-inner-dimension (> MATRIX_VECTOR_CHUNK = 65536) non-packed exact-vector fallback.
            final int largeK = 65_540;
            final int exactProcs = Math.min(Runtime.getRuntime().availableProcessors(), Matrices.MATRIX_MULTIPLY_EXACT_MAX_WORKERS);
            final int desiredUnpackedRows = Math.max(32, 12 * exactProcs + 4);
            final long unpackedBytes = (long) desiredUnpackedRows * largeK * Long.BYTES;
            final int unpackedCancelRows = Runtime.getRuntime().maxMemory() >= unpackedBytes * 4L ? desiredUnpackedRows : 32;
            final long[][] longBigLeft = new long[unpackedCancelRows][largeK];
            final long[][] longBigVec = new long[largeK][1];
            for (int k = 0; k < largeK; k++) {
                longBigVec[k][0] = 1L;
            }
            longBigLeft[0][0] = 7L;
            longBigLeft[0][largeK - 1] = 11L;
            longBigLeft[2][30_000] = -5L;
            longBigLeft[3][largeK - 1] = Long.MAX_VALUE;
            for (int i = 4; i < unpackedCancelRows; i++) {
                Arrays.fill(longBigLeft[i], 1L);
            }
            final LongMatrix lmBigSmallL = LongMatrix.wrap(Arrays.copyOf(longBigLeft, 4));
            final LongMatrix lmBigR = LongMatrix.wrap(longBigVec);
            final LongMatrix lmBigSeq = under(ParallelMode.FORCE_OFF, () -> lmBigSmallL.matrixMultiplyExact(lmBigR));
            final LongMatrix lmBigPar = under(ParallelMode.FORCE_ON, () -> lmBigSmallL.matrixMultiplyExact(lmBigR));
            assertEquals(LongMatrix.wrap(new long[][] { { 18L }, { 0L }, { -5L }, { Long.MAX_VALUE } }), lmBigSeq);
            assertEquals(lmBigSeq, lmBigPar);

            longBigLeft[1][0] = Long.MAX_VALUE;
            longBigLeft[1][1] = 1L;
            assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_OFF, () -> lmBigSmallL.matrixMultiplyExact(lmBigR)));

            longBigLeft[1][0] = 1L;
            longBigLeft[unpackedCancelRows / 2][0] = Long.MAX_VALUE;
            assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_ON, () -> LongMatrix.wrap(longBigLeft).matrixMultiplyExact(lmBigR)));
        }

        @ParameterizedTest
        @ValueSource(booleans = { true, false })
        public void testMatrixMultiplyExact_DeterministicVectorBlockCancellation(final boolean packed) {
            final long[][] detRows = new long[][] { { 0L, 0L }, { 1L, 2L }, { 2L, 3L }, { 3L, 4L }, { 4L, 5L }, { 5L, 6L }, { 6L, 7L } };
            final long[][] detOvfRows = new long[][] { { 0L, 0L }, { 1L, 2L }, { Long.MAX_VALUE, 1L }, { 3L, 4L } };
            final long[] detRhsPacked = new long[] { 2L, 3L };
            final long[][] detRhsCol = new long[][] { { 2L }, { 3L } };
            final long[] detExpected = new long[] { 0L, 8L, 13L, 18L, 23L, 28L, 33L };

            // 1. Cancellation before first row.
            final long[][] preOut7 = new long[7][];
            preOut7[0] = new long[] { 0L };
            if (packed) {
                LongMatrix.multiplyExactPackedVectorBlock(detRows, detRhsPacked, 2, preOut7, 0, 6, new AtomicBoolean(true));
            } else {
                LongMatrix.multiplyExactVectorBlock(detRows, detRhsCol, 2, preOut7, 0, 6, new AtomicBoolean(true));
            }
            for (int r = 1; r <= 6; r++) {
                assertNull(preOut7[r]);
            }

            // 2. Cancellation after 1 completed row.
            final long[][] afterOneOut = new long[7][];
            afterOneOut[0] = new long[] { 0L };
            final AtomicBoolean afterOneFlag = new AtomicBoolean(false);
            final BooleanSupplier cancelAfterOne = cancelOnCheck(afterOneFlag, 2);
            if (packed) {
                LongMatrix.multiplyExactPackedVectorBlock(detRows, detRhsPacked, 2, afterOneOut, 0, 4, afterOneFlag, cancelAfterOne);
            } else {
                LongMatrix.multiplyExactVectorBlock(detRows, detRhsCol, 2, afterOneOut, 0, 4, afterOneFlag, cancelAfterOne);
            }
            assertTrue(afterOneFlag.get());
            assertArrayEquals(new long[] { detExpected[1] }, afterOneOut[1]);
            for (int r = 2; r <= 6; r++) {
                assertNull(afterOneOut[r]);
            }

            // 3. Cancellation after 3 completed rows.
            final long[][] afterThreeOut = new long[7][];
            afterThreeOut[0] = new long[] { 0L };
            final AtomicBoolean afterThreeFlag = new AtomicBoolean(false);
            final BooleanSupplier cancelAfterThree = cancelOnCheck(afterThreeFlag, 4);
            if (packed) {
                LongMatrix.multiplyExactPackedVectorBlock(detRows, detRhsPacked, 2, afterThreeOut, 0, 6, afterThreeFlag, cancelAfterThree);
            } else {
                LongMatrix.multiplyExactVectorBlock(detRows, detRhsCol, 2, afterThreeOut, 0, 6, afterThreeFlag, cancelAfterThree);
            }
            assertTrue(afterThreeFlag.get());
            for (int r = 1; r <= 3; r++) {
                assertArrayEquals(new long[] { detExpected[r] }, afterThreeOut[r]);
            }
            for (int r = 4; r <= 6; r++) {
                assertNull(afterThreeOut[r]);
            }

            // 4. Cancellation by a sibling worker following overflow on the shared AtomicBoolean.
            final long[][] activeOut = new long[7][];
            activeOut[0] = new long[] { 0L };
            final long[][] siblingOut = new long[4][];
            siblingOut[0] = new long[] { 0L };
            final AtomicBoolean sharedFailed = new AtomicBoolean(false);
            final AtomicInteger activeChecks = new AtomicInteger();
            final BooleanSupplier triggerSiblingOverflowOnSecondRow = () -> {
                if (activeChecks.incrementAndGet() == 2) {
                    assertThrows(ArithmeticException.class, () -> {
                        if (packed) {
                            LongMatrix.multiplyExactPackedVectorBlock(detOvfRows, detRhsPacked, 2, siblingOut, 0, 3, sharedFailed);
                        } else {
                            LongMatrix.multiplyExactVectorBlock(detOvfRows, detRhsCol, 2, siblingOut, 0, 3, sharedFailed);
                        }
                    });
                    assertTrue(sharedFailed.get());
                }
                return sharedFailed.get();
            };
            if (packed) {
                LongMatrix.multiplyExactPackedVectorBlock(detRows, detRhsPacked, 2, activeOut, 0, 4, sharedFailed, triggerSiblingOverflowOnSecondRow);
            } else {
                LongMatrix.multiplyExactVectorBlock(detRows, detRhsCol, 2, activeOut, 0, 4, sharedFailed, triggerSiblingOverflowOnSecondRow);
            }
            assertTrue(sharedFailed.get());
            assertArrayEquals(new long[] { detExpected[1] }, activeOut[1]);
            assertNull(activeOut[2]);
            assertNull(activeOut[3]);
            assertNull(activeOut[4]);
            assertArrayEquals(new long[] { detExpected[1] }, siblingOut[1]);
            assertNull(siblingOut[2]);
            assertNull(siblingOut[3]);

            // 5. Cancellation with nonzero fromRowIndex leaves earlier rows untouched.
            final long[][] offsetOut = new long[7][];
            final long[] sentinel0 = new long[] { -1L };
            final long[] sentinel1 = new long[] { -2L };
            final long[] sentinel2 = new long[] { -3L };
            offsetOut[0] = sentinel0;
            offsetOut[1] = sentinel1;
            offsetOut[2] = sentinel2;
            final AtomicBoolean offsetFlag = new AtomicBoolean(false);
            final BooleanSupplier cancelOffsetAfterOne = cancelOnCheck(offsetFlag, 2);
            if (packed) {
                LongMatrix.multiplyExactPackedVectorBlock(detRows, detRhsPacked, 2, offsetOut, 2, 6, offsetFlag, cancelOffsetAfterOne);
            } else {
                LongMatrix.multiplyExactVectorBlock(detRows, detRhsCol, 2, offsetOut, 2, 6, offsetFlag, cancelOffsetAfterOne);
            }
            assertSame(sentinel0, offsetOut[0]);
            assertSame(sentinel1, offsetOut[1]);
            assertSame(sentinel2, offsetOut[2]);
            assertArrayEquals(new long[] { detExpected[3] }, offsetOut[3]);
            assertNull(offsetOut[4]);
            assertNull(offsetOut[5]);
            assertNull(offsetOut[6]);

            // 6. Normal completion populates every assigned row without setting failed.
            final long[][] okOut = new long[7][];
            okOut[0] = new long[] { 0L };
            final AtomicBoolean okFlag = new AtomicBoolean(false);
            if (packed) {
                LongMatrix.multiplyExactPackedVectorBlock(detRows, detRhsPacked, 2, okOut, 0, 6, okFlag);
            } else {
                LongMatrix.multiplyExactVectorBlock(detRows, detRhsCol, 2, okOut, 0, 6, okFlag);
            }
            assertFalse(okFlag.get());
            for (int r = 1; r <= 6; r++) {
                assertArrayEquals(new long[] { detExpected[r] }, okOut[r]);
            }

            // 7. Local overflow after valid row preserves prefix, sets failed=true, propagates exception, leaves trailing rows null.
            final long[][] ovfOut = new long[4][];
            ovfOut[0] = new long[] { 0L };
            final AtomicBoolean ovfFlag = new AtomicBoolean(false);
            assertThrows(ArithmeticException.class, () -> {
                if (packed) {
                    LongMatrix.multiplyExactPackedVectorBlock(detOvfRows, detRhsPacked, 2, ovfOut, 0, 3, ovfFlag);
                } else {
                    LongMatrix.multiplyExactVectorBlock(detOvfRows, detRhsCol, 2, ovfOut, 0, 3, ovfFlag);
                }
            });
            assertTrue(ovfFlag.get());
            assertArrayEquals(new long[] { detExpected[1] }, ovfOut[1]);
            assertNull(ovfOut[2]);
            assertNull(ovfOut[3]);
        }
    }

    @Nested
    class BoxedTests {

        @Test
        public void testBoxed() {
            long[][] a = { { 1L, 2L }, { 3L, 4L } };
            LongMatrix matrix = LongMatrix.wrap(a);

            Matrix<Long> boxed = matrix.boxed();
            assertEquals(2, boxed.rowCount());
            assertEquals(2, boxed.columnCount());
            assertEquals(Long.valueOf(1L), boxed.get(0, 0));
            assertEquals(Long.valueOf(4L), boxed.get(1, 1));
        }

        @Test
        public void testBoxed_Shape2By3() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
            Matrix<Long> boxed = m.boxed();
            assertEquals(2, boxed.rowCount());
            assertEquals(3, boxed.columnCount());
            assertEquals(Long.valueOf(1L), boxed.get(0, 0));
            assertEquals(Long.valueOf(6L), boxed.get(1, 2));
        }

        @Test
        public void testBoxed_VerticalMatrix() {
            // Test the rows > columnCount branch (3 rows, 2 columnCount)
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L }, { 5L, 6L } });
            Matrix<Long> boxed = m.boxed();
            assertEquals(3, boxed.rowCount());
            assertEquals(2, boxed.columnCount());
            assertEquals(Long.valueOf(1L), boxed.get(0, 0));
            assertEquals(Long.valueOf(4L), boxed.get(1, 1));
            assertEquals(Long.valueOf(6L), boxed.get(2, 1));
        }

        @Test
        public void testBoxed_ExtremeValues() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { Long.MAX_VALUE, Long.MIN_VALUE }, { 0L, -1L } });
            Matrix<Long> boxed = m.boxed();
            assertEquals(Long.valueOf(Long.MAX_VALUE), boxed.get(0, 0));
            assertEquals(Long.valueOf(Long.MIN_VALUE), boxed.get(0, 1));
            assertEquals(Long.valueOf(0L), boxed.get(1, 0));
            assertEquals(Long.valueOf(-1L), boxed.get(1, 1));
        }
    }

    @Nested
    class ToIntMatrixTests {

        @Test
        public void testToIntMatrix() {
            long[][] a = { { 1L, 2L }, { 3L, 4L } };
            LongMatrix matrix = LongMatrix.wrap(a);

            IntMatrix intMatrix = matrix.toIntMatrix();
            assertEquals(2, intMatrix.rowCount());
            assertEquals(2, intMatrix.columnCount());
            assertEquals(1, intMatrix.get(0, 0));
            assertEquals(4, intMatrix.get(1, 1));
        }

        @Test
        public void testToIntMatrix_ParallelParityOnLargeMatrix() {
            final LongMatrix bigLongs = LongMatrix.random(300, 300, new Random(19));
            assertEquals(under(ParallelMode.FORCE_OFF, bigLongs::toIntMatrix), under(ParallelMode.FORCE_ON, bigLongs::toIntMatrix));
        }

        @Test
        public void testToIntMatrix_NarrowingLongRowsKeepsLowBitsAndDegenerateShapes() {
            final LongMatrix column = LongMatrix.wrap(new long[][] { { Long.MIN_VALUE }, { Long.MAX_VALUE }, { 1L << 32 }, { 1L << 31 } });

            for (final ParallelMode mode : ParallelMode.values()) {
                Matrices.runWithParallelMode(mode, () -> {
                    final int[] expected = { 0, -1, 0, Integer.MIN_VALUE };
                    assertArrayEquals(expected, column.toIntMatrix().columnCopy(0));
                    assertArrayEquals(expected, column.transpose().toIntMatrix().rowCopy(0));
                    assertEquals(17, LongMatrix.newBlankResult(0, 17).toIntMatrix().columnCount());
                    final IntMatrix rows = LongMatrix.newBlankResult(2, 0).toIntMatrix();
                    assertEquals(2, rows.rowCount());
                    assertNotSame(rows.rowView(0), rows.rowView(1));
                });
            }
        }
    }

    @Nested
    class ToFloatMatrixTests {

        @Test
        public void testToFloatMatrix() {
            long[][] a = { { 1L, 2L }, { 3L, 4L } };
            LongMatrix matrix = LongMatrix.wrap(a);

            FloatMatrix floatMatrix = matrix.toFloatMatrix();
            assertEquals(2, floatMatrix.rowCount());
            assertEquals(2, floatMatrix.columnCount());
            assertEquals(1.0f, floatMatrix.get(0, 0));
            assertEquals(4.0f, floatMatrix.get(1, 1));
        }

        @Test
        public void testToFloatMatrix_VerticalMatrix() {
            // Test the rows > columnCount branch (4 rows, 2 columnCount)
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L }, { 5L, 6L }, { 7L, 8L } });
            FloatMatrix floatMatrix = m.toFloatMatrix();
            assertEquals(4, floatMatrix.rowCount());
            assertEquals(2, floatMatrix.columnCount());
            assertEquals(1.0f, floatMatrix.get(0, 0), 0.0001f);
            assertEquals(8.0f, floatMatrix.get(3, 1), 0.0001f);
        }

        @Test
        public void testToFloatMatrix_ExtremeValues() {
            // Test conversion with extreme long values - may lose precision
            LongMatrix m = LongMatrix.wrap(new long[][] { { Long.MAX_VALUE, Long.MIN_VALUE }, { 1000000000000L, -1000000000000L } });
            FloatMatrix floatMatrix = m.toFloatMatrix();
            // Verify conversion happened (exact values may lose precision)
            assertNotNull(floatMatrix);
            assertEquals(2, floatMatrix.rowCount());
            assertEquals(2, floatMatrix.columnCount());
        }

        @Test
        public void testToFloatMatrix_PreservesValuesWithinPrecision() {
            // Long values with absolute value <= 2^24 are exact in float.
            LongMatrix lm = LongMatrix.wrap(new long[][] { { 0L, 1L, 16777216L }, { -16777216L, 100L, -100L } });
            FloatMatrix fm = lm.toFloatMatrix();
            assertEquals(2, fm.rowCount());
            assertEquals(3, fm.columnCount());
            assertEquals(0.0f, fm.get(0, 0));
            assertEquals(1.0f, fm.get(0, 1));
            assertEquals(16777216.0f, fm.get(0, 2));
            assertEquals(-16777216.0f, fm.get(1, 0));
        }
    }

    @Nested
    class ToDoubleMatrixTests {

        @Test
        public void testToDoubleMatrix() {
            long[][] a = { { 1L, 2L }, { 3L, 4L } };
            LongMatrix matrix = LongMatrix.wrap(a);

            DoubleMatrix doubleMatrix = matrix.toDoubleMatrix();
            assertEquals(2, doubleMatrix.rowCount());
            assertEquals(2, doubleMatrix.columnCount());
            assertEquals(1.0, doubleMatrix.get(0, 0));
            assertEquals(4.0, doubleMatrix.get(1, 1));
        }

        @Test
        public void testToDoubleMatrix_VerticalMatrix() {
            // Test the rows > columnCount branch via create() (3 rows, 2 columnCount)
            LongMatrix m = LongMatrix.wrap(new long[][] { { 10L, 20L }, { 30L, 40L }, { 50L, 60L } });
            DoubleMatrix doubleMatrix = m.toDoubleMatrix();
            assertEquals(3, doubleMatrix.rowCount());
            assertEquals(2, doubleMatrix.columnCount());
            assertEquals(10.0, doubleMatrix.get(0, 0), 0.0001);
            assertEquals(60.0, doubleMatrix.get(2, 1), 0.0001);
        }

        @Test
        public void testToDoubleMatrix_ExtremeValues() {
            // Test with extreme long values - check precision
            LongMatrix m = LongMatrix.wrap(new long[][] { { Long.MAX_VALUE, Long.MIN_VALUE }, { 9007199254740992L, -9007199254740992L } });
            DoubleMatrix doubleMatrix = m.toDoubleMatrix();
            // Double has 53 bits of precision, so very large longs may lose precision
            assertNotNull(doubleMatrix);
            assertEquals(2, doubleMatrix.rowCount());
            assertEquals(2, doubleMatrix.columnCount());
            // Verify the values are present (may not be exact due to precision)
            assertTrue(doubleMatrix.get(0, 0) > 0);
            assertTrue(doubleMatrix.get(0, 1) < 0);
        }
    }

    @Nested
    class ZipWithTests {

        @Test
        public void testZipWith() {
            long[][] a = { { 1L, 2L }, { 3L, 4L } };
            long[][] b = { { 5L, 6L }, { 7L, 8L } };
            LongMatrix matrixA = LongMatrix.wrap(a);
            LongMatrix matrixB = LongMatrix.wrap(b);

            LongMatrix result = matrixA.zipWith(matrixB, Math::max);
            assertEquals(5L, result.get(0, 0));
            assertEquals(6L, result.get(0, 1));
            assertEquals(7L, result.get(1, 0));
            assertEquals(8L, result.get(1, 1));

            LongMatrix differentShape = LongMatrix.wrap(new long[][] { { 1L } });
            assertThrows(IllegalArgumentException.class, () -> matrixA.zipWith(differentShape, (x, y) -> x));
        }

        @Test
        public void testZipWith3() {
            long[][] a = { { 1L, 2L }, { 3L, 4L } };
            long[][] b = { { 5L, 6L }, { 7L, 8L } };
            long[][] c = { { 9L, 10L }, { 11L, 12L } };
            LongMatrix matrixA = LongMatrix.wrap(a);
            LongMatrix matrixB = LongMatrix.wrap(b);
            LongMatrix matrixC = LongMatrix.wrap(c);

            LongMatrix result = matrixA.zipWith(matrixB, matrixC, (x, y, z) -> (x + y + z) / 3);
            assertEquals(5L, result.get(0, 0));
            assertEquals(6L, result.get(0, 1));
            assertEquals(7L, result.get(1, 0));
            assertEquals(8L, result.get(1, 1));
        }

        @Test
        public void testZipWith_Shape2By2() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            LongMatrix result = m1.zipWith(m2, (a, b) -> a * b);

            assertEquals(5L, result.get(0, 0)); // 1*5
            assertEquals(12L, result.get(0, 1)); // 2*6
            assertEquals(21L, result.get(1, 0)); // 3*7
            assertEquals(32L, result.get(1, 1)); // 4*8
        }

        @Test
        public void testZipWith_DifferentShapes() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L } });
            assertThrows(IllegalArgumentException.class, () -> m1.zipWith(m2, (a, b) -> a + b));
        }

        @Test
        public void testZipWith_ThreeMatrices_DifferentShapes() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            LongMatrix m3 = LongMatrix.wrap(new long[][] { { 9L, 10L, 11L } });
            assertThrows(IllegalArgumentException.class, () -> m1.zipWith(m2, m3, (a, b, c) -> a + b + c));
        }

        @Test
        public void testElementWiseMultiplyWithZipWith() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 2L, 3L }, { 4L, 5L } });

            // Element-wise multiplication
            LongMatrix elementWiseProduct = m1.zipWith(m2, (a, b) -> a * b);
            assertEquals(2L, elementWiseProduct.get(0, 0)); // 1*2
            assertEquals(6L, elementWiseProduct.get(0, 1)); // 2*3
            assertEquals(12L, elementWiseProduct.get(1, 0)); // 3*4
            assertEquals(20L, elementWiseProduct.get(1, 1)); // 4*5

            // Element-wise division
            LongMatrix elementWiseDivision = m2.zipWith(m1, (a, b) -> a / b);
            assertEquals(2L, elementWiseDivision.get(0, 0)); // 2/1
            assertEquals(1L, elementWiseDivision.get(0, 1)); // 3/2 (integer division)
            assertEquals(1L, elementWiseDivision.get(1, 0)); // 4/3 (integer division)
            assertEquals(1L, elementWiseDivision.get(1, 1)); // 5/4 (integer division)
        }

        @Test
        public void testZipWith_TwoMatrices() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            LongMatrix result = m1.zipWith(m2, (a, b) -> a + b);
            assertEquals(6L, result.get(0, 0));
            assertEquals(8L, result.get(0, 1));
            assertEquals(10L, result.get(1, 0));
            assertEquals(12L, result.get(1, 1));
        }

        @Test
        public void testZipWith_TwoMatrices_DifferentDimensions() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 3L, 4L }, { 5L, 6L } });
            assertThrows(IllegalArgumentException.class, () -> m1.zipWith(m2, (a, b) -> a + b));
        }

        @Test
        public void testZipWith_ThreeMatrices() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            LongMatrix m3 = LongMatrix.wrap(new long[][] { { 9L, 10L }, { 11L, 12L } });
            LongMatrix result = m1.zipWith(m2, m3, (a, b, c) -> a + b + c);
            assertEquals(15L, result.get(0, 0)); // 1 + 5 + 9
            assertEquals(18L, result.get(0, 1)); // 2 + 6 + 10
            assertEquals(21L, result.get(1, 0)); // 3 + 7 + 11
            assertEquals(24L, result.get(1, 1)); // 4 + 8 + 12
        }

        @Test
        public void testZipWith_ThreeMatrices_DifferentDimensions() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 3L, 4L } });
            LongMatrix m3 = LongMatrix.wrap(new long[][] { { 5L, 6L }, { 7L, 8L } });
            assertThrows(IllegalArgumentException.class, () -> m1.zipWith(m2, m3, (a, b, c) -> a + b + c));
        }

        @Test
        public void testZipWith_ThreeMatrices_Shape1By2() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 10L, 20L } });
            LongMatrix m3 = LongMatrix.wrap(new long[][] { { 100L, 200L } });
            LongMatrix result = m1.zipWith(m2, m3, (a, b, c) -> a + b + c);
            assertEquals(111L, result.get(0, 0));
            assertEquals(222L, result.get(0, 1));
        }
    }

    @Nested
    class MainDiagonalStreamTests {

        @Test
        public void testStreamLU2RD() {
            long[][] a = { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } };
            LongMatrix matrix = LongMatrix.wrap(a);

            long[] diagonal = matrix.mainDiagonalStream().toArray();
            assertArrayEquals(new long[] { 1L, 5L, 9L }, diagonal);

            LongMatrix empty = LongMatrix.empty();
            assertTrue(empty.mainDiagonalStream().toList().isEmpty());

            LongMatrix nonSquare = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            assertArrayEquals(new long[] { 1L }, nonSquare.mainDiagonalStream().toArray());
        }

        @Test
        public void testMainDiagonalStream() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            long sum = m.mainDiagonalStream().sum();
            assertEquals(5L, sum);
        }

        @Test
        public void testMainDiagonalStream_IteratorAdvanceAndCount() {
            // Exercise advance() boundary around the `a[cursor][cursor++]` access pattern.
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 0L, 0L, 0L }, { 0L, 2L, 0L, 0L }, { 0L, 0L, 3L, 0L }, { 0L, 0L, 0L, 4L } });

            var it = (LongIteratorEx) m.mainDiagonalStream().iterator();
            assertEquals(1L, it.nextLong());
            it.advance(2);
            assertEquals(4L, it.nextLong());
            assertFalse(it.hasNext());

            // count() consumes what remains, so it is asserted on a fresh iterator.
            var counting = (LongIteratorEx) m.mainDiagonalStream().iterator();
            assertEquals(4L, counting.count());
            assertFalse(counting.hasNext());
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 2, 3, 8, 9, Long.MAX_VALUE })
        public void testMainDiagonalStream_AdvanceClampsToRemainingValues(final long amount) {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            final long[] expected = new long[] { 1L, 5L, 9L };
            final int skipped = (int) Math.max(0, Math.min(amount, expected.length));
            try (var stream = matrix.mainDiagonalStream()) {
                final var iterator = (LongIteratorEx) stream.iterator();
                iterator.advance(amount);
                assertArrayEquals(Arrays.copyOfRange(expected, skipped, expected.length), iterator.toArray());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::nextLong);
            }
        }

        @Test
        public void testMainDiagonalStream_CountConsumesOnlyRemainingValues() {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            try (var stream = matrix.mainDiagonalStream()) {
                final var iterator = (LongIteratorEx) stream.iterator();
                assertTrue(iterator.hasNext());
                assertEquals(1L, iterator.nextLong());
                assertEquals(2, iterator.count());
                assertEquals(0, iterator.count());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::nextLong);
            }
        }

        @Test
        public void testDiagonalStream_Nx0MatrixIsEmpty() {
            LongMatrix m = LongMatrix.wrap(new long[3][0]);
            assertEquals(3, m.rowCount());
            assertEquals(0, m.columnCount());
            assertEquals(0, m.mainDiagonalStream().toArray().length);
            assertEquals(0, m.antiDiagonalStream().toArray().length);

            LongMatrix empty = LongMatrix.empty();
            assertEquals(0, empty.mainDiagonalStream().count());
            assertEquals(0, empty.antiDiagonalStream().count());
        }
    }

    @Nested
    class AntiDiagonalStreamTests {

        @Test
        public void testStreamRU2LD() {
            long[][] a = { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } };
            LongMatrix matrix = LongMatrix.wrap(a);

            long[] diagonal = matrix.antiDiagonalStream().toArray();
            assertArrayEquals(new long[] { 3L, 5L, 7L }, diagonal);
        }

        @Test
        public void testAntiDiagonalStream_NonSquare_Shape1By2_ArrayValues() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            assertArrayEquals(new long[] { 2L }, m.antiDiagonalStream().toArray());
        }

        @Test
        public void testAntiDiagonalStream() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            long sum = m.antiDiagonalStream().sum();
            assertEquals(5L, sum);
        }

        @Test
        public void testAntiDiagonalStream_IteratorAdvanceAndCount() {
            // Anti-diagonal of 4x4: (0,3)=4, (1,2)=3, (2,1)=2, (3,0)=1.
            LongMatrix m = LongMatrix.wrap(new long[][] { { 0L, 0L, 0L, 4L }, { 0L, 0L, 3L, 0L }, { 0L, 2L, 0L, 0L }, { 1L, 0L, 0L, 0L } });

            long[] anti = m.antiDiagonalStream().toArray();
            assertArrayEquals(new long[] { 4L, 3L, 2L, 1L }, anti);

            var it = (LongIteratorEx) m.antiDiagonalStream().iterator();
            it.advance(1);
            assertEquals(3L, it.nextLong());

            // count() consumes the remaining 3, 2, 1 and exhausts the iterator.
            var counting = (LongIteratorEx) m.antiDiagonalStream().iterator();
            counting.advance(1);
            assertEquals(3L, counting.count());
            assertFalse(counting.hasNext());
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 2, 3, 8, 9, Long.MAX_VALUE })
        public void testAntiDiagonalStream_AdvanceClampsToRemainingValues(final long amount) {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            final long[] expected = new long[] { 3L, 5L, 7L };
            final int skipped = (int) Math.max(0, Math.min(amount, expected.length));
            try (var stream = matrix.antiDiagonalStream()) {
                final var iterator = (LongIteratorEx) stream.iterator();
                iterator.advance(amount);
                assertArrayEquals(Arrays.copyOfRange(expected, skipped, expected.length), iterator.toArray());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::nextLong);
            }
        }

        @Test
        public void testAntiDiagonalStream_CountConsumesOnlyRemainingValues() {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            try (var stream = matrix.antiDiagonalStream()) {
                final var iterator = (LongIteratorEx) stream.iterator();
                assertTrue(iterator.hasNext());
                assertEquals(3L, iterator.nextLong());
                assertEquals(2, iterator.count());
                assertEquals(0, iterator.count());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::nextLong);
            }
        }

        @Test
        public void testAntiDiagonalStream_Empty() {
            LongMatrix empty = LongMatrix.empty();
            assertEquals(0, empty.antiDiagonalStream().toArray().length);
        }
    }

    @Nested
    class RowMajorStreamTests {

        @Test
        public void testRowMajorStream() {
            long[][] a = { { 1L, 2L, 3L }, { 4L, 5L, 6L } };
            LongMatrix matrix = LongMatrix.wrap(a);

            long[] all = matrix.rowMajorStream().toArray();
            assertArrayEquals(new long[] { 1L, 2L, 3L, 4L, 5L, 6L }, all);

            LongMatrix empty = LongMatrix.empty();
            assertTrue(empty.rowMajorStream().toList().isEmpty());
        }

        @Test
        public void testRowMajorStreamRange() {
            long[][] a = { { 1L, 2L }, { 3L, 4L }, { 5L, 6L } };
            LongMatrix matrix = LongMatrix.wrap(a);

            long[] range = matrix.rowMajorStream(1, 3).toArray();
            assertArrayEquals(new long[] { 3L, 4L, 5L, 6L }, range);

            assertThrows(IndexOutOfBoundsException.class, () -> matrix.rowMajorStream(-1, 2));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.rowMajorStream(0, 4));
        }

        @Test
        public void testHorizontalStreamSum() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            long sum = matrix.rowMajorStream().sum();
            assertEquals(21L, sum);
        }

        @Test
        public void testHorizontalStreamRange() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            long[] subset = matrix.rowMajorStream(0, 2).toArray();
            assertArrayEquals(new long[] { 1, 2, 3, 4 }, subset);
        }

        @Test
        public void testStatisticalOperations() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });

            // Test sum
            long totalSum = m.rowMajorStream().sum();
            assertEquals(45L, totalSum); // 1+2+3+4+5+6+7+8+9 = 45

            // Test sum of specific row
            long row1Sum = m.rowMajorStream(1, 2).sum();
            assertEquals(15L, row1Sum); // 4+5+6 = 15

            // Test sum of specific column
            long col0Sum = m.columnMajorStream(0, 1).sum();
            assertEquals(12L, col0Sum); // 1+4+7 = 12

            // Test min/max
            long min = m.rowMajorStream().min().orElse(0L);
            assertEquals(1L, min);

            long max = m.rowMajorStream().max().orElse(0L);
            assertEquals(9L, max);

            // Test average
            double avg = m.rowMajorStream().average().orElse(0.0);
            assertEquals(5.0, avg, 0.0001);

            // Test diagonal operations
            long diagonalSum = m.mainDiagonalStream().sum();
            assertEquals(15L, diagonalSum); // 1+5+9 = 15

            long antiDiagonalSum = m.antiDiagonalStream().sum();
            assertEquals(15L, antiDiagonalSum); // 3+5+7 = 15
        }

        @Test
        public void testRowMajorStream_WithRange() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L }, { 5L, 6L } });
            long sum = m.rowMajorStream(1, 3).sum();
            assertEquals(18L, sum);
        }

        @Test
        public void testRowMajorStream_IteratorAdvanceAndExhaustion() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            var iterator = matrix.rowMajorStream(0, 2).iterator();

            assertTrue(iterator instanceof LongIteratorEx);

            LongIteratorEx ex = (LongIteratorEx) iterator;
            ex.advance(2);
            assertEquals(3L, ex.nextLong());
            ex.advance(10);
            assertFalse(ex.hasNext());
            assertThrows(NoSuchElementException.class, ex::nextLong);

            // IteratorEx.count() is terminal: it consumes the remaining elements and leaves the iterator
            // exhausted, so a remaining-size assertion needs its own iterator.
            var counting = (LongIteratorEx) matrix.rowMajorStream(0, 2).iterator();
            counting.advance(2);
            assertEquals(2L, counting.count());
            assertFalse(counting.hasNext());
        }

        @Test
        public void testStreamIterators_MidStrideAdvanceThenToArray_EdgeCase() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });

            var rowMajorIterator = matrix.rowMajorStream(0, 2).iterator();
            assertTrue(rowMajorIterator instanceof LongIteratorEx);
            LongIteratorEx rowMajor = (LongIteratorEx) rowMajorIterator;
            rowMajor.advance(1); // mid-row cursor: the chunked toArray must start at column 1
            assertArrayEquals(new long[] { 2L, 3L, 4L, 5L, 6L }, rowMajor.toArray());

            // IteratorEx.count() is terminal: it consumes the remainder and exhausts the iterator, so every
            // remaining-size assertion below uses its own freshly positioned iterator.
            var rowMajorCount = (LongIteratorEx) matrix.rowMajorStream(0, 2).iterator();
            rowMajorCount.advance(1);
            assertEquals(5L, rowMajorCount.count());

            var columnMajorIterator = matrix.columnMajorStream(0, 3).iterator();
            LongIteratorEx columnMajor = (LongIteratorEx) columnMajorIterator;
            columnMajor.advance(1); // mid-column cursor: row 1 of column 0
            assertArrayEquals(new long[] { 4L, 2L, 5L, 3L, 6L }, columnMajor.toArray());

            var columnMajorCount = (LongIteratorEx) matrix.columnMajorStream(0, 3).iterator();
            columnMajorCount.advance(1);
            assertEquals(5L, columnMajorCount.count());

            var crossingIterator = matrix.columnMajorStream(0, 3).iterator();
            LongIteratorEx crossing = (LongIteratorEx) crossingIterator;
            crossing.advance(3); // crosses a column boundary: lands on row 1 of column 1
            assertEquals(5L, crossing.nextLong());
            crossing.advance(10);
            assertEquals(0L, crossing.count());
            assertThrows(NoSuchElementException.class, crossing::nextLong);

            var crossingCount = (LongIteratorEx) matrix.columnMajorStream(0, 3).iterator();
            crossingCount.advance(3);
            assertEquals(3L, crossingCount.count()); // consumes 5L, 3L, 6L
            assertFalse(crossingCount.hasNext());
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 2, 3, 8, 9, Long.MAX_VALUE })
        public void testRowMajorStream_AdvanceClampsToRemainingValues(final long amount) {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            final long[] expected = new long[] { 1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L };
            final int skipped = (int) Math.max(0, Math.min(amount, expected.length));
            try (var stream = matrix.rowMajorStream()) {
                final var iterator = (LongIteratorEx) stream.iterator();
                iterator.advance(amount);
                assertArrayEquals(Arrays.copyOfRange(expected, skipped, expected.length), iterator.toArray());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::nextLong);
            }
        }

        @Test
        public void testRowMajorStream_CountConsumesOnlyRemainingValues() {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            try (var stream = matrix.rowMajorStream()) {
                final var iterator = (LongIteratorEx) stream.iterator();
                assertTrue(iterator.hasNext());
                assertEquals(1L, iterator.nextLong());
                assertEquals(8, iterator.count());
                assertEquals(0, iterator.count());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::nextLong);
            }
        }

        @Test
        public void testRowMajorStreamSingleRowRange() {
            long[][] a = { { 1L, 2L, 3L }, { 4L, 5L, 6L } };
            LongMatrix matrix = LongMatrix.wrap(a);

            long[] row1 = matrix.rowMajorStream(1, 2).toArray();
            assertArrayEquals(new long[] { 4L, 5L, 6L }, row1);
        }

        @Test
        public void testHorizontalStreamSingleRowRange() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            long rowSum = matrix.rowMajorStream(1, 2).sum();
            assertEquals(15L, rowSum);
        }

        @Test
        public void testRowMajorStream_WithSingleRowRangeRange() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            long[] rows = m.rowMajorStream(1, 3).toArray();
            assertArrayEquals(new long[] { 4L, 5L, 6L, 7L, 8L, 9L }, rows);
        }

        @Test
        public void testRowMajorStream_BySingleRowRange() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            long sum = m.rowMajorStream(0, 1).sum();
            assertEquals(3L, sum);
        }

        @Test
        public void testRowMajorStream_ZeroColumnsKeepLogicalRowRange() {
            final var matrix = LongMatrix.wrap(new long[3][0]);
            assertEquals(0, matrix.rowMajorStream(1, 3).count());
            assertEquals(2, matrix.rowStreams(1, 3).count());
        }

        @Test
        public void testRowMajorStream_WithSingleRowRange_OutOfBounds() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.rowMajorStream(-1, 0));
            assertThrows(IndexOutOfBoundsException.class, () -> m.rowMajorStream(2, 3));
        }

        @Test
        public void testRowMajorStream_WithRange_OutOfBounds() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.rowMajorStream(-1, 2));
            assertThrows(IndexOutOfBoundsException.class, () -> m.rowMajorStream(0, 3));
            assertThrows(IndexOutOfBoundsException.class, () -> m.rowMajorStream(2, 1));
        }

        @Test
        public void testRowMajorStream_OutOfBounds() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.rowMajorStream(-1, 1));
            assertThrows(IndexOutOfBoundsException.class, () -> m.rowMajorStream(0, 2));
        }
    }

    @Nested
    class ColumnMajorStreamTests {

        @Test
        public void testColumnMajorStream() {
            long[][] a = { { 1L, 2L, 3L }, { 4L, 5L, 6L } };
            LongMatrix matrix = LongMatrix.wrap(a);

            long[] all = matrix.columnMajorStream().toArray();
            assertArrayEquals(new long[] { 1L, 4L, 2L, 5L, 3L, 6L }, all);
        }

        @Test
        public void testColumnMajorStreamRange() {
            long[][] a = { { 1L, 2L, 3L }, { 4L, 5L, 6L } };
            LongMatrix matrix = LongMatrix.wrap(a);

            long[] range = matrix.columnMajorStream(1, 3).toArray();
            assertArrayEquals(new long[] { 2L, 5L, 3L, 6L }, range);
        }

        @Test
        public void testColumnMajorStream_WithRange() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            long[] columnCount = m.columnMajorStream(1, 3).toArray();
            assertArrayEquals(new long[] { 2L, 5L, 8L, 3L, 6L, 9L }, columnCount);
        }

        @Test
        public void testColumnMajorStream_ColumnRange() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
            long[] columnCount = m.columnMajorStream(0, 2).toArray();
            assertArrayEquals(new long[] { 1L, 4L, 2L, 5L }, columnCount);
        }

        @Test
        public void testVerticalStream() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            long sum = m.columnMajorStream().sum();
            assertEquals(10L, sum);
        }

        @Test
        public void testColumnMajorStream_WithRange_Shape2By3() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
            long sum = m.columnMajorStream(1, 3).sum();
            assertEquals(16L, sum);
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 2, 3, 8, 9, Long.MAX_VALUE })
        public void testColumnMajorStream_AdvanceClampsToRemainingValues(final long amount) {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            final long[] expected = new long[] { 1L, 4L, 7L, 2L, 5L, 8L, 3L, 6L, 9L };
            final int skipped = (int) Math.max(0, Math.min(amount, expected.length));
            try (var stream = matrix.columnMajorStream()) {
                final var iterator = (LongIteratorEx) stream.iterator();
                iterator.advance(amount);
                assertArrayEquals(Arrays.copyOfRange(expected, skipped, expected.length), iterator.toArray());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::nextLong);
            }
        }

        @Test
        public void testColumnMajorStream_CountConsumesOnlyRemainingValues() {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            try (var stream = matrix.columnMajorStream()) {
                final var iterator = (LongIteratorEx) stream.iterator();
                assertTrue(iterator.hasNext());
                assertEquals(1L, iterator.nextLong());
                assertEquals(8, iterator.count());
                assertEquals(0, iterator.count());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::nextLong);
            }
        }

        @Test
        public void testColumnMajorStreamSingleColumnRange() {
            long[][] a = { { 1L, 2L, 3L }, { 4L, 5L, 6L } };
            LongMatrix matrix = LongMatrix.wrap(a);

            long[] col1 = matrix.columnMajorStream(1, 2).toArray();
            assertArrayEquals(new long[] { 2L, 5L }, col1);
        }

        @Test
        public void testColumnMajorStream_Empty() {
            LongMatrix empty = LongMatrix.empty();
            assertEquals(0, empty.columnMajorStream().toArray().length);
        }

        @Test
        public void testColumnMajorStream_BySingleColumnRange() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            long sum = m.columnMajorStream(0, 1).sum();
            assertEquals(4L, sum);
        }

        @Test
        public void testVerticalStream_AdvanceCrossesColumnBoundary() {
            // Verify advance crosses column boundaries for columnMajorStream.
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 4L, 7L }, { 2L, 5L, 8L }, { 3L, 6L, 9L } });

            var it = (LongIteratorEx) m.columnMajorStream().iterator();
            // columnMajorStream() -> 1,2,3 (col 0) | 4,5,6 (col 1) | 7,8,9 (col 2)
            it.advance(4);
            // After advancing 4 elements we have skipped 1,2,3,4; next should be 5.
            assertEquals(5L, it.nextLong());
            it.advance(2);
            // After advancing 2 more (6, 7) the next element is 8.
            assertEquals(8L, it.nextLong());

            // count() is terminal, so each remaining-size assertion uses a fresh iterator.
            assertEquals(9L, ((LongIteratorEx) m.columnMajorStream().iterator()).count());
            var afterFour = (LongIteratorEx) m.columnMajorStream().iterator();
            afterFour.advance(4);
            assertEquals(5L, afterFour.count());
            assertFalse(afterFour.hasNext());
        }

        @Test
        public void testColumnMajorStream_ZeroRowsKeepLogicalColumnRange() {
            final var matrix = LongMatrix.wrap(new long[0][0]).resize(0, 3);
            assertEquals(0, matrix.columnMajorStream(1, 3).count());
            assertEquals(2, matrix.columnStreams(1, 3).count());
        }

        @Test
        public void testColumnMajorStream_WithSingleColumnRange_OutOfBounds() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.columnMajorStream(-1, 0));
            assertThrows(IndexOutOfBoundsException.class, () -> m.columnMajorStream(2, 3));
        }

        @Test
        public void testColumnMajorStream_WithRange_OutOfBounds() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.columnMajorStream(-1, 2));
            assertThrows(IndexOutOfBoundsException.class, () -> m.columnMajorStream(0, 3));
            assertThrows(IndexOutOfBoundsException.class, () -> m.columnMajorStream(2, 1));
        }

        @Test
        public void testColumnMajorStream_OutOfBounds() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.columnMajorStream(-1, 1));
            assertThrows(IndexOutOfBoundsException.class, () -> m.columnMajorStream(0, 3));
        }
    }

    @Nested
    class RowStreamsTests {

        @Test
        public void testStreamR() {
            long[][] a = { { 1L, 2L }, { 3L, 4L } };
            LongMatrix matrix = LongMatrix.wrap(a);

            List<LongStream> rows = matrix.rowStreams().toList();
            assertEquals(2, rows.size());
            assertArrayEquals(new long[] { 1L, 2L }, rows.get(0).toArray());
            assertArrayEquals(new long[] { 3L, 4L }, rows.get(1).toArray());
        }

        @Test
        public void testRowStreamsRange() {
            long[][] a = { { 1L, 2L }, { 3L, 4L }, { 5L, 6L } };
            LongMatrix matrix = LongMatrix.wrap(a);

            List<LongStream> rows = matrix.rowStreams(1, 3).toList();
            assertEquals(2, rows.size());
            assertArrayEquals(new long[] { 3L, 4L }, rows.get(0).toArray());
            assertArrayEquals(new long[] { 5L, 6L }, rows.get(1).toArray());
        }

        @Test
        public void testRowStreams_Shape2By3_ArrayValues() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
            List<long[]> rows = m.rowStreams().map(LongStream::toArray).toList();
            assertEquals(2, rows.size());
            assertArrayEquals(new long[] { 1L, 2L, 3L }, rows.get(0));
            assertArrayEquals(new long[] { 4L, 5L, 6L }, rows.get(1));
        }

        @Test
        public void testRowStreams_WithRange() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            List<long[]> rows = m.rowStreams(1, 3).map(LongStream::toArray).toList();
            assertEquals(2, rows.size());
            assertArrayEquals(new long[] { 4L, 5L, 6L }, rows.get(0));
            assertArrayEquals(new long[] { 7L, 8L, 9L }, rows.get(1));
        }

        @Test
        public void testRowStreams() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            long count = m.rowStreams().count();
            assertEquals(2, count);
        }

        @Test
        public void testRowStreams_WithRange_Shape3By2() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L }, { 5L, 6L } });
            long count = m.rowStreams(1, 3).count();
            assertEquals(2, count);
        }

        @Test
        public void testRowStreams_ZeroColumnMatrix() {
            final LongMatrix matrix = LongMatrix.wrap(new long[][] { {}, {}, {} });
            final List<long[]> rows = matrix.rowStreams().map(LongStream::toArray).toList();

            assertEquals(3, rows.size());
            assertArrayEquals(new long[0], rows.get(0));
            assertArrayEquals(new long[0], rows.get(1));
            assertArrayEquals(new long[0], rows.get(2));
        }

        @Test
        public void testStreamsObserveLiveValuesAndRowStreamsKeepTheirSelectedBackingRow() {
            final LongMatrix m = LongMatrix.wrap(new long[][] { { 1, 2 }, { 3, 4 } });
            try (var rowStreams = m.rowStreams(0, 2);
                 var columnStreams = m.columnStreams(0, 2);
                 var rowMajor = m.rowMajorStream(0, 2);
                 var columnMajor = m.columnMajorStream(0, 2);
                 var mainDiagonal = m.mainDiagonalStream();
                 var antiDiagonal = m.antiDiagonalStream()) {
                final var rows = rowStreams.iterator();
                final var columns = columnStreams.iterator();
                try (var selectedRow = rows.next();
                     var selectedColumn = columns.next()) {
                    m.flipVerticallyInPlace();
                    m.set(1, 0, 9);
                    assertArrayEquals(new long[] { 9, 2 }, selectedRow.toArray());
                    assertArrayEquals(new long[] { 3, 9 }, selectedColumn.toArray());
                    assertArrayEquals(new long[] { 3, 4, 9, 2 }, rowMajor.toArray());
                    assertArrayEquals(new long[] { 3, 9, 4, 2 }, columnMajor.toArray());
                    assertArrayEquals(new long[] { 3, 2 }, mainDiagonal.toArray());
                    assertArrayEquals(new long[] { 4, 9 }, antiDiagonal.toArray());
                }
                try (var nextRow = rows.next();
                     var nextColumn = columns.next()) {
                    assertArrayEquals(new long[] { 9, 2 }, nextRow.toArray());
                    assertArrayEquals(new long[] { 4, 2 }, nextColumn.toArray());
                }
            }
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 3, Long.MAX_VALUE })
        public void testRowStreams_OuterCursorAdvanceCountAndExhaustion(final long amount) {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            final long[][] expected = { new long[] { 1L, 2L, 3L }, new long[] { 4L, 5L, 6L }, new long[] { 7L, 8L, 9L } };
            final int skipped = (int) Math.max(0, Math.min(amount, expected.length));
            try (var stream = matrix.rowStreams()) {
                final var iterator = (ObjIteratorEx<LongStream>) stream.iterator();
                iterator.advance(amount);
                if (skipped < expected.length) {
                    assertTrue(iterator.hasNext());
                    try (var values = iterator.next()) {
                        assertArrayEquals(expected[skipped], values.toArray());
                    }
                }
                assertEquals(Math.max(0, expected.length - skipped - 1), iterator.count());
                assertEquals(0, iterator.count());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::next);
            }
        }

        @Test
        public void testRowStreams_Empty() {
            LongMatrix empty = LongMatrix.empty();
            assertEquals(0, empty.rowStreams().count());
        }

        @Test
        public void testRowStreams_WithRange_OutOfBounds() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.rowStreams(-1, 2));
            assertThrows(IndexOutOfBoundsException.class, () -> m.rowStreams(0, 3));
        }

        @Test
        public void testRowStreams_IteratorWalksRowsAndReportsExhaustion() {
            final LongMatrix m = LongMatrix.wrap(STREAM_DATA);
            try (var stream = m.rowStreams(1, 3)) {
                final Iterator<LongStream> it = matrixIterator(stream);

                assertTrue(it.hasNext());
                assertArrayEquals(new long[] { 4L, 5L, 6L }, it.next().toArray());
                assertArrayEquals(new long[] { 7L, 8L, 9L }, it.next().toArray());
                assertFalse(it.hasNext());
                assertThrows(NoSuchElementException.class, it::next);
            }
        }

        @Test
        public void testRowStreams_BulkTerminalsCoverRemainingRows() {
            final LongMatrix m = LongMatrix.wrap(STREAM_DATA);

            assertStreamRows(new long[][] { { 4L, 5L, 6L }, { 7L, 8L, 9L }, { 10L, 11L, 12L } }, streamArrays(m.rowStreams().skip(1).toList()));
            assertStreamRows(new long[][] { { 10L, 11L, 12L } }, streamArrays(m.rowStreams(0, 4).skip(3).toList()));
            assertEquals(0, m.rowStreams().skip(4).toList().size());
            assertEquals(0, m.rowStreams().skip(9).toList().size());
            assertEquals(2, m.rowStreams(1, 4).skip(1).count());

            final LongStream[] array = m.rowStreams(1, 4).skip(1).toArray(LongStream[]::new);
            assertEquals(2, array.length);
            assertArrayEquals(new long[] { 7L, 8L, 9L }, array[0].toArray());
            assertArrayEquals(new long[] { 10L, 11L, 12L }, array[1].toArray());
            assertEquals(0, m.rowStreams().skip(4).toArray(LongStream[]::new).length);
        }

        @Test
        public void testRowStreams_IteratorToArrayFillsSuppliedArrays() {
            final LongMatrix m = LongMatrix.wrap(STREAM_DATA);

            // Larger than needed: the slot after the last stream is set to null.
            final Object[] larger = { "a", "b", "c", "d" };
            try (var stream = m.rowStreams(2, 4)) {
                final Object[] filled = matrixIterator(stream).toArray(larger);
                assertSame(larger, filled);
                assertArrayEquals(new long[] { 7L, 8L, 9L }, ((LongStream) filled[0]).toArray());
                assertArrayEquals(new long[] { 10L, 11L, 12L }, ((LongStream) filled[1]).toArray());
                assertNull(filled[2]);
                assertEquals("d", filled[3]);
            }

            // Too small: a new array of the same component type.
            try (var stream = m.rowStreams(0, 4)) {
                final LongStream[] grown = matrixIterator(stream).toArray(new LongStream[1]);
                assertEquals(4, grown.length);
                assertStreamRows(STREAM_DATA, streamArrays(List.of(grown)));
            }

            // Exhausted: nothing to copy; a non-empty target gets a null terminator at index 0.
            try (var stream = m.rowStreams(3, 4)) {
                final ObjIteratorEx<LongStream> exhausted = matrixIterator(stream);
                exhausted.next().close();
                final Object[] target = { "x" };
                assertSame(target, exhausted.toArray(target));
                assertNull(target[0]);
            }

            // An incompatible component type is still rejected.
            try (var stream = m.rowStreams(0, 4)) {
                assertThrows(ArrayStoreException.class, () -> matrixIterator(stream).toArray(new String[4]));
            }
        }

        @Test
        public void testStreamIterators_ToListAdvanceAndCountAfterPartialConsumption() {
            final LongMatrix m = LongMatrix.wrap(STREAM_DATA);

            try (var stream = m.rowStreams(0, 4)) {
                final ObjIteratorEx<LongStream> rows = matrixIterator(stream);
                rows.next().close();
                assertStreamRows(new long[][] { { 4L, 5L, 6L }, { 7L, 8L, 9L }, { 10L, 11L, 12L } }, streamArrays(rows.toList()));
                assertFalse(rows.hasNext());
                assertEquals(0, rows.toList().size());
                assertEquals(0, rows.count());
            }

            try (var stream = m.rowStreams(0, 4)) {
                final ObjIteratorEx<LongStream> advancedRows = matrixIterator(stream);
                advancedRows.advance(2);
                assertArrayEquals(new long[] { 7L, 8L, 9L }, advancedRows.next().toArray());
                assertEquals(1, advancedRows.count());
                assertThrows(NoSuchElementException.class, advancedRows::next);
            }

            try (var stream = m.columnStreams(0, 3)) {
                final ObjIteratorEx<LongStream> columns = matrixIterator(stream);
                columns.next().close();
                assertStreamRows(new long[][] { { 2L, 5L, 8L, 11L }, { 3L, 6L, 9L, 12L } }, streamArrays(columns.toList()));
                assertFalse(columns.hasNext());
                assertEquals(0, columns.toList().size());
            }

            try (var stream = m.columnStreams(0, 3)) {
                final ObjIteratorEx<LongStream> advancedColumns = matrixIterator(stream);
                advancedColumns.advance(5);
                assertFalse(advancedColumns.hasNext());
                assertEquals(0, advancedColumns.count());
                assertThrows(NoSuchElementException.class, advancedColumns::next);
            }
        }

        @Test
        public void testDegenerateShapes_YieldOneEmptyInnerStreamPerRowOrColumn() {
            final LongMatrix noColumns = LongMatrix.wrap(new long[3][0]);
            final List<LongStream> rows = noColumns.rowStreams().toList();
            assertEquals(3, rows.size());
            rows.forEach(s -> assertEquals(0, s.count()));

            final LongMatrix noRows = LongMatrix.empty().resize(0, 2);
            final List<LongStream> columns = noRows.columnStreams().toList();
            assertEquals(2, columns.size());
            columns.forEach(s -> assertEquals(0, s.count()));
        }
    }

    @Nested
    class ColumnStreamsTests {

        @Test
        public void testStreamC() {
            long[][] a = { { 1L, 2L, 3L }, { 4L, 5L, 6L } };
            LongMatrix matrix = LongMatrix.wrap(a);

            List<LongStream> columnCount = matrix.columnStreams().toList();
            assertEquals(3, columnCount.size());
            assertArrayEquals(new long[] { 1L, 4L }, columnCount.get(0).toArray());
            assertArrayEquals(new long[] { 2L, 5L }, columnCount.get(1).toArray());
            assertArrayEquals(new long[] { 3L, 6L }, columnCount.get(2).toArray());
        }

        @Test
        public void testColumnStreamsRange() {
            long[][] a = { { 1L, 2L, 3L }, { 4L, 5L, 6L } };
            LongMatrix matrix = LongMatrix.wrap(a);

            List<LongStream> columnCount = matrix.columnStreams(1, 3).toList();
            assertEquals(2, columnCount.size());
            assertArrayEquals(new long[] { 2L, 5L }, columnCount.get(0).toArray());
            assertArrayEquals(new long[] { 3L, 6L }, columnCount.get(1).toArray());
        }

        @Test
        public void testColumnStreams_WithRange() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            List<long[]> columnCount = m.columnStreams(1, 3).map(LongStream::toArray).toList();
            assertEquals(2, columnCount.size());
            assertArrayEquals(new long[] { 2L, 5L, 8L }, columnCount.get(0));
            assertArrayEquals(new long[] { 3L, 6L, 9L }, columnCount.get(1));
        }

        @Test
        public void testColumnStreams_Shape2By2_ArrayValues() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            List<long[]> columnCount = m.columnStreams().map(LongStream::toArray).toList();
            assertEquals(2, columnCount.size());
            assertArrayEquals(new long[] { 1L, 3L }, columnCount.get(0));
            assertArrayEquals(new long[] { 2L, 4L }, columnCount.get(1));
        }

        @Test
        public void testColumnStreams() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            long count = m.columnStreams().count();
            assertEquals(2, count);
        }

        @Test
        public void testColumnStreams_WithRange_Shape1By3() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L } });
            long count = m.columnStreams(1, 3).count();
            assertEquals(2, count);
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 3, Long.MAX_VALUE })
        public void testColumnStreams_OuterCursorAdvanceCountAndExhaustion(final long amount) {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            final long[][] expected = { new long[] { 1L, 4L, 7L }, new long[] { 2L, 5L, 8L }, new long[] { 3L, 6L, 9L } };
            final int skipped = (int) Math.max(0, Math.min(amount, expected.length));
            try (var stream = matrix.columnStreams()) {
                final var iterator = (ObjIteratorEx<LongStream>) stream.iterator();
                iterator.advance(amount);
                if (skipped < expected.length) {
                    assertTrue(iterator.hasNext());
                    try (var values = iterator.next()) {
                        assertArrayEquals(expected[skipped], values.toArray());
                    }
                }
                assertEquals(Math.max(0, expected.length - skipped - 1), iterator.count());
                assertEquals(0, iterator.count());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::next);
            }
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 3, Long.MAX_VALUE })
        public void testColumnStreams_InnerCursorAdvanceClampsToRemainingValues(final long amount) {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            final long[] expected = new long[] { 2L, 5L, 8L };
            final int skipped = (int) Math.max(0, Math.min(amount, expected.length));
            try (var columns = matrix.columnStreams(1, 2);
                 var values = columns.iterator().next()) {
                final var iterator = (LongIteratorEx) values.iterator();
                iterator.advance(amount);
                assertArrayEquals(Arrays.copyOfRange(expected, skipped, expected.length), iterator.toArray());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::nextLong);
            }
        }

        @Test
        public void testColumnStreams_InnerCountConsumesOnlyRemainingValues() {
            final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            try (var columns = matrix.columnStreams(1, 2);
                 var values = columns.iterator().next()) {
                final var iterator = (LongIteratorEx) values.iterator();
                assertTrue(iterator.hasNext());
                assertEquals(2L, iterator.nextLong());
                assertEquals(2, iterator.count());
                assertEquals(0, iterator.count());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::nextLong);
            }
        }

        @Test
        public void testColumnStreams_Empty() {
            LongMatrix empty = LongMatrix.empty();
            assertEquals(0, empty.columnStreams().count());
        }

        @Test
        public void testColumnStreams_WithRange_OutOfBounds() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.columnStreams(-1, 2));
            assertThrows(IndexOutOfBoundsException.class, () -> m.columnStreams(0, 3));
        }

        @Test
        public void testColumnStreams_IteratorWalksColumnsAndReportsExhaustion() {
            final LongMatrix m = LongMatrix.wrap(STREAM_DATA);
            try (var stream = m.columnStreams(1, 3)) {
                final Iterator<LongStream> it = matrixIterator(stream);

                assertTrue(it.hasNext());
                assertArrayEquals(new long[] { 2L, 5L, 8L, 11L }, it.next().toArray());
                assertArrayEquals(new long[] { 3L, 6L, 9L, 12L }, it.next().toArray());
                assertFalse(it.hasNext());
                assertThrows(NoSuchElementException.class, it::next);
            }
        }

        @Test
        public void testColumnStreams_BulkTerminalsCoverRemainingColumns() {
            final LongMatrix m = LongMatrix.wrap(STREAM_DATA);

            assertStreamRows(new long[][] { { 2L, 5L, 8L, 11L }, { 3L, 6L, 9L, 12L } }, streamArrays(m.columnStreams().skip(1).toList()));
            assertEquals(0, m.columnStreams().skip(3).toList().size());
            assertEquals(0, m.columnStreams().skip(7).toList().size());
            assertEquals(1, m.columnStreams(0, 3).skip(2).count());

            final LongStream[] array = m.columnStreams().skip(1).toArray(LongStream[]::new);
            assertEquals(2, array.length);
            assertArrayEquals(new long[] { 2L, 5L, 8L, 11L }, array[0].toArray());
            assertArrayEquals(new long[] { 3L, 6L, 9L, 12L }, array[1].toArray());
            assertEquals(0, m.columnStreams().skip(3).toArray(LongStream[]::new).length);
        }

        @Test
        public void testColumnStreams_IteratorToArrayFillsSuppliedArrays() {
            final LongMatrix m = LongMatrix.wrap(STREAM_DATA);

            final Object[] larger = { "a", "b", "c" };
            try (var stream = m.columnStreams(1, 3)) {
                final Object[] filled = matrixIterator(stream).toArray(larger);
                assertSame(larger, filled);
                assertArrayEquals(new long[] { 2L, 5L, 8L, 11L }, ((LongStream) filled[0]).toArray());
                assertArrayEquals(new long[] { 3L, 6L, 9L, 12L }, ((LongStream) filled[1]).toArray());
                assertNull(filled[2]);
            }

            try (var stream = m.columnStreams(0, 3)) {
                final LongStream[] grown = matrixIterator(stream).toArray(new LongStream[0]);
                assertEquals(3, grown.length);
                assertStreamRows(new long[][] { { 1L, 4L, 7L, 10L }, { 2L, 5L, 8L, 11L }, { 3L, 6L, 9L, 12L } }, streamArrays(List.of(grown)));
            }

            try (var stream = m.columnStreams(2, 3)) {
                final ObjIteratorEx<LongStream> exhausted = matrixIterator(stream);
                exhausted.next().close();
                final Object[] target = { "x", "y" };
                assertSame(target, exhausted.toArray(target));
                assertNull(target[0]);
                assertEquals("y", target[1]);
            }

            try (var stream = m.columnStreams(0, 3)) {
                assertThrows(ArrayStoreException.class, () -> matrixIterator(stream).toArray(new String[3]));
            }
        }
    }

    @Nested
    class ForEachTests {

        @Test
        public void testForEach() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            List<Long> values = new ArrayList<>();
            matrix.forEach(values::add);
            assertEquals(List.of(1L, 2L, 3L, 4L), values);
        }

        @Test
        public void testForEachWithRange() {
            long[][] a = { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } };
            LongMatrix matrix = LongMatrix.wrap(a);

            List<Long> collected = new ArrayList<>();
            matrix.forEach(1, 3, 1, 3, collected::add);
            assertEquals(List.of(5L, 6L, 8L, 9L), collected);

            assertThrows(IndexOutOfBoundsException.class, () -> matrix.forEach(0, 4, 0, 3, val -> {
            }));
        }

        @Test
        public void testForEach_Shape3By3() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            List<Long> values = new ArrayList<>();
            m.forEach(values::add);
            assertEquals(9, values.size());
            for (int i = 0; i < 9; i++) {
                assertEquals(i + 1L, values.get(i).longValue());
            }
        }

        @Test
        public void testForEachStopsAtTheFailingElementInSequentialMode() {
            final LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final IllegalStateException failure = new IllegalStateException("stop at the second element");
            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> {
                for (final boolean selectedRegion : new boolean[] { false, true }) {
                    final List<Long> visited = new ArrayList<>();
                    final Throwables.LongConsumer<RuntimeException> action = value -> {
                        visited.add(value);
                        if (visited.size() == 2) {
                            throw failure;
                        }
                    };
                    assertSame(failure, assertThrows(IllegalStateException.class, () -> {
                        if (selectedRegion) {
                            matrix.forEach(0, 2, 1, 3, action);
                        } else {
                            matrix.forEach(action);
                        }
                    }));
                    assertEquals(selectedRegion ? List.of(2L, 3L) : List.of(1L, 2L), visited);
                }
            });
        }

        @ParameterizedTest
        @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
        public void testForEach_ExplicitModesVisitSelectedRegionExactlyOnce(final ParallelMode mode) {
            final ParallelMode previous = Matrices.getParallelMode();
            Matrices.setParallelMode(mode);
            try {
                final var matrix = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
                final var values = new ConcurrentLinkedQueue<Long>();
                matrix.forEach(0, 2, 1, 3, values::add);
                assertEquals(List.of(2L, 3L, 5L, 6L).stream().sorted().toList(), values.stream().sorted().toList());
                assertEquals(LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } }), matrix);
            } finally {
                Matrices.setParallelMode(previous);
            }
        }

        @Test
        public void testForEachNullAction() {
            long[][] a = { { 1L, 2 }, { 3L, 4L } };
            LongMatrix matrix = LongMatrix.wrap(a);

            assertThrows(IllegalArgumentException.class, () -> matrix.forEach((Throwables.LongConsumer<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> matrix.forEach(0, 1, 0, 2, (Throwables.LongConsumer<RuntimeException>) null));
        }

        @Test
        public void testForEach_WithBounds_OutOfBounds() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.forEach(-1, 2, 0, 2, v -> {
            }));
            assertThrows(IndexOutOfBoundsException.class, () -> m.forEach(0, 3, 0, 2, v -> {
            }));
        }
    }

    @Nested
    class ToMultilineStringTests {

        @Test
        public void testToMultilineStringWithExtremeLongValues() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { Long.MIN_VALUE, 0L, Long.MAX_VALUE } });
            String printed = m.toMultilineString();
            assertNotNull(printed);
            assertTrue(printed.contains(String.valueOf(Long.MIN_VALUE)));
            assertTrue(printed.contains(String.valueOf(Long.MAX_VALUE)));
        }

        @Test
        public void testToMultilineStringNonEmptyReturnsNonNullFormattedString() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            String printed = m.toMultilineString();
            assertNotNull(printed);
            assertTrue(printed.contains("1"));
            assertTrue(printed.contains("4"));
            assertFalse(printed.equals("null"));
        }

        @Test
        public void testToMultilineStringEmptyReturnsBracketsLiteral() {
            LongMatrix empty = LongMatrix.empty();
            String printed = empty.toMultilineString();
            assertEquals("[]", printed);
        }
    }

    @Nested
    class HashCodeTests {

        @Test
        public void testHashCode() {
            long[][] a = { { 1L, 2L }, { 3L, 4L } };
            LongMatrix matrix1 = LongMatrix.wrap(a);
            LongMatrix matrix2 = LongMatrix.wrap(a.clone());

            // Same content should have same hash code
            assertEquals(matrix1.hashCode(), matrix2.hashCode());
        }

        @Test
        public void testHashCode_Shape2By2() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m3 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 4L, 3L } });

            assertEquals(m1.hashCode(), m2.hashCode());
            assertNotEquals(m1.hashCode(), m3.hashCode()); // Usually different
        }
    }

    @Nested
    class EqualsTests {

        @Test
        public void testEquals() {
            long[][] a = { { 1L, 2L }, { 3L, 4L } };
            LongMatrix matrix1 = LongMatrix.wrap(a);
            LongMatrix matrix2 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix matrix3 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 5L } });
            LongMatrix matrix4 = LongMatrix.wrap(new long[][] { { 1L, 2L } });

            assertTrue(matrix1.equals(matrix1)); // same instance
            assertEquals(matrix1, matrix2); // same content
            assertNotEquals(matrix1, matrix3); // different content
            assertNotEquals(matrix1, matrix4); // different dimensions
            assertNotEquals(matrix1, null);
            assertNotEquals(matrix1, "not a matrix");
        }

        @Test
        public void testEquals_DifferentRowCountsWithEqualColumnCounts() {
            final var longer = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            final var shorter = LongMatrix.wrap(new long[][] { { 1L, 2L } });
            assertFalse(longer.equals(shorter));
            assertFalse(shorter.equals(longer));
        }

        @Test
        public void testEquals_DifferentColumnCountAndValues() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            LongMatrix m3 = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 4L, 3L } });
            LongMatrix m4 = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });

            assertTrue(m1.equals(m1));
            assertTrue(m1.equals(m2));
            assertFalse(m1.equals(m3));
            assertFalse(m1.equals(m4));
            assertFalse(m1.equals(null));
            assertFalse(m1.equals("not a matrix"));
        }
    }

    @Nested
    class ToStringTests {

        @Test
        public void testLongMatrixToString() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertEquals("[[1, 2, 3], [4, 5, 6]]", matrix.toString());
        }

        @Test
        public void testToString_Shape2By2() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            String str = m.toString();
            assertNotNull(str);
            assertTrue(str.contains("1"));
            assertTrue(str.contains("2"));
            assertTrue(str.contains("3"));
            assertTrue(str.contains("4"));
        }
    }

    @Nested
    class ElementTypeTests {

        @Test
        public void testElementType() {
            assertEquals(long.class, LongMatrix.empty().elementType());
            assertEquals(long.class, LongMatrix.wrap(new long[][] { { 1L } }).elementType());
        }
    }

    @Nested
    class UnsafeBackingArrayTests {

        @Test
        public void testToArray() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            long[][] arr = m.unsafeBackingArray();
            assertEquals(2, arr.length);
            assertEquals(2, arr[0].length);
            assertArrayEquals(new long[] { 1L, 2L }, arr[0]);
            assertArrayEquals(new long[] { 3L, 4L }, arr[1]);
        }
    }

    @Nested
    class ColumnCountTests {

        @Test
        public void testColumnCount() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertEquals(2, matrix.columnCount());
        }
    }

    @Nested
    class ElementCountTests {

        @Test
        public void testElementCount() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L } });
            assertEquals(6, m.elementCount());
        }

        @Test
        public void testElementCount_Empty() {
            LongMatrix m = LongMatrix.empty();
            assertEquals(0, m.elementCount());
        }
    }

    @Nested
    class IsEmptyTests {

        @Test
        public void testIsEmpty() {
            assertTrue(LongMatrix.empty().isEmpty());
            assertFalse(LongMatrix.wrap(new long[][] { { 1L } }).isEmpty());
        }
    }

    @Nested
    class IsSameShapeTests {

        @Test
        public void testIsSameShape() {
            LongMatrix m1 = LongMatrix.wrap(new long[][] { { 1, 2 }, { 3, 4 } });
            LongMatrix m2 = LongMatrix.wrap(new long[][] { { 5, 6 }, { 7, 8 } });
            LongMatrix m3 = LongMatrix.wrap(new long[][] { { 1, 2, 3 }, { 4, 5, 6 } });

            assertTrue(m1.isSameShape(m2));
            assertFalse(m1.isSameShape(m3));
        }

        @Test
        public void testIsSameShape_NullThrows() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L } });
            assertThrows(IllegalArgumentException.class, () -> m.isSameShape(null));
        }
    }

    @Nested
    class ReshapeTests {

        @Test
        public void testReshape() {
            long[][] a = { { 1L, 2L, 3L }, { 4L, 5L, 6L } };
            LongMatrix matrix = LongMatrix.wrap(a);

            LongMatrix reshaped = matrix.reshape(3, 2);
            assertEquals(3, reshaped.rowCount());
            assertEquals(2, reshaped.columnCount());
            assertEquals(1L, reshaped.get(0, 0));
            assertEquals(2L, reshaped.get(0, 1));
            assertEquals(3L, reshaped.get(1, 0));
            assertEquals(4L, reshaped.get(1, 1));
            assertEquals(6L, reshaped.get(2, 1));

            LongMatrix empty = LongMatrix.empty().reshapeAndPad(2, 3);
            assertEquals(2, empty.rowCount());
            assertEquals(3, empty.columnCount());

            assertThrows(IllegalArgumentException.class, () -> matrix.reshape(1, 4));
            assertThrows(IllegalArgumentException.class, () -> matrix.reshape(2, 2));
        }

        @Test
        public void testReshape_Shape3By3() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            LongMatrix reshaped = m.reshape(1, 9);
            assertEquals(1, reshaped.rowCount());
            assertEquals(9, reshaped.columnCount());
            for (int i = 0; i < 9; i++) {
                assertEquals(i + 1L, reshaped.get(0, i));
            }
        }

        @Test
        public void testReshape_Back() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L }, { 4L, 5L, 6L }, { 7L, 8L, 9L } });
            LongMatrix reshaped = m.reshape(1, 9);
            LongMatrix reshapedBack = reshaped.reshape(3, 3);
            assertEquals(m, reshapedBack);
        }

        @Test
        public void testReshape_SingleRowToMultiRow_PreservesOrder() {
            // Exercise the `a.length == 1` branch of reshape.
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L, 4L, 5L, 6L } });
            LongMatrix reshaped = m.reshape(3, 2);
            assertEquals(3, reshaped.rowCount());
            assertEquals(2, reshaped.columnCount());
            assertArrayEquals(new long[] { 1L, 2L }, reshaped.rowCopy(0));
            assertArrayEquals(new long[] { 3L, 4L }, reshaped.rowCopy(1));
            assertArrayEquals(new long[] { 5L, 6L }, reshaped.rowCopy(2));
        }

        @Test
        public void testReshape_OversizedShapeThrowsIllegalArgumentException() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L } });
            assertThrows(IllegalArgumentException.class, () -> m.reshape(46341, 46341));
        }
    }

    @Nested
    class ReshapeAndPadToColumnCountTests {

        @ParameterizedTest(name = "pad into {0} columns")
        @ValueSource(ints = { 1, 3, 7 })
        public void testReshapeAndPadToColumnCount_PreservesOrderAndPadsTrailingCells(final int columns) {
            final LongMatrix matrix = LongMatrix.wrap(new long[] { 1, 2, 3, 4, 5 });
            final LongMatrix result = matrix.reshapeAndPadToColumnCount(columns);
            final int rows = (5 + columns - 1) / columns;
            assertEquals(rows, result.rowCount());
            assertEquals(columns, result.columnCount());
            for (int index = 0; index < rows * columns; index++) {
                assertEquals(index < 5 ? index + 1 : 0, result.get(index / columns, index % columns));
            }
            result.set(0, 0, 99);
            assertArrayEquals(new long[] { 1, 2, 3, 4, 5 }, matrix.rowCopy(0));
        }

        @ParameterizedTest
        @ValueSource(ints = { 0, -1 })
        public void testReshapeAndPadToColumnCount_InvalidColumnCount(final int columns) {
            assertThrows(IllegalArgumentException.class, () -> LongMatrix.wrap(new long[] { 1 }).reshapeAndPadToColumnCount(columns));
        }
    }

    @Nested
    class FlipVerticallyInPlaceTests {

        @Test
        public void testFlipVerticallyInPlace_Shape3By2() {
            long[][] a = { { 1L, 2L }, { 3L, 4L }, { 5L, 6L } };
            LongMatrix matrix = LongMatrix.wrap(a);

            matrix.flipVerticallyInPlace();
            assertEquals(5L, matrix.get(0, 0));
            assertEquals(6L, matrix.get(0, 1));
            assertEquals(3L, matrix.get(1, 0));
            assertEquals(1L, matrix.get(2, 0));
        }

        @Test
        public void testFlipVerticallyInPlace() {
            LongMatrix matrix = LongMatrix.wrap(new long[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            matrix.flipVerticallyInPlace();
            assertArrayEquals(new long[] { 7, 8, 9 }, matrix.rowView(0));
            assertArrayEquals(new long[] { 4, 5, 6 }, matrix.rowView(1));
            assertArrayEquals(new long[] { 1, 2, 3 }, matrix.rowView(2));
        }

        @Test
        public void testFlipVerticallyInPlace_SingleRow_IsNoOp() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L, 3L } });
            m.flipVerticallyInPlace();
            assertArrayEquals(new long[] { 1L, 2L, 3L }, m.rowCopy(0));
        }
    }

    @Nested
    class ForEachIndicesTests {

        @Test
        public void testForEachIndex() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1, 2 }, { 3, 4 } });
            List<String> indices = new ArrayList<>();
            m.forEachIndices((r, c) -> indices.add(r + "," + c));
            assertEquals(4, indices.size());
            assertTrue(indices.contains("0,0"));
            assertTrue(indices.contains("1,1"));
        }
    }

    @Nested
    class Adjacent4PointsTests {

        @Test
        public void testAdjacent4Points() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });

            List<Sheet.Point> center = m.adjacent4Points(1, 1).toList();
            assertEquals(4, center.size());

            List<Sheet.Point> corner = m.adjacent4Points(0, 0).toList();
            assertEquals(2, corner.size());

            List<Sheet.Point> edge = m.adjacent4Points(0, 1).toList();
            assertEquals(3, edge.size());
        }
    }

    @Nested
    class Adjacent8PointsTests {

        @Test
        public void testAdjacent8Points() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });

            List<Sheet.Point> center = m.adjacent8Points(1, 1).toList();
            assertEquals(8, center.size());

            List<Sheet.Point> corner = m.adjacent8Points(0, 0).toList();
            assertEquals(3, corner.size());
        }
    }

    @Nested
    class MainDiagonalPointsTests {

        @Test
        public void testPointsMainDiagonal() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            List<Sheet.Point> points = m.mainDiagonalPoints().toList();
            assertEquals(3, points.size());
            assertEquals(0, points.get(0).rowIndex());
            assertEquals(0, points.get(0).columnIndex());
        }

        @Test
        public void testPointsMainDiagonal_NonSquare() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertEquals(List.of(Point.of(0, 0), Point.of(1, 1)), m.mainDiagonalPoints().toList());
        }
    }

    @Nested
    class AntiDiagonalPointsTests {

        @Test
        public void testPointsAntiDiagonal() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            List<Sheet.Point> points = m.antiDiagonalPoints().toList();
            assertEquals(3, points.size());
            assertEquals(0, points.get(0).rowIndex());
            assertEquals(2, points.get(0).columnIndex());
        }
    }

    @Nested
    class RowMajorPointsTests {

        @Test
        public void testRowMajorPoints() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            List<Point> points = m.rowMajorPoints().toList();
            assertEquals(4, points.size());
            assertEquals(Point.of(0, 0), points.get(0));
            assertEquals(Point.of(0, 1), points.get(1));
            assertEquals(Point.of(1, 0), points.get(2));
            assertEquals(Point.of(1, 1), points.get(3));
        }

        @Test
        public void testRowMajorPoints_SingleRow() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1, 2 }, { 3, 4 } });
            List<Sheet.Point> points = m.rowMajorPoints(0, 0 + 1).toList();
            assertEquals(2, points.size());
        }
    }

    @Nested
    class ColumnMajorPointsTests {

        @Test
        public void testColumnMajorPoints() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            List<Point> points = m.columnMajorPoints().toList();
            assertEquals(4, points.size());
            assertEquals(Point.of(0, 0), points.get(0));
            assertEquals(Point.of(1, 0), points.get(1));
            assertEquals(Point.of(0, 1), points.get(2));
            assertEquals(Point.of(1, 1), points.get(3));
        }

        @Test
        public void testColumnMajorPoints_SingleColumn() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1, 2 }, { 3, 4 } });
            List<Sheet.Point> points = m.columnMajorPoints(1, 1 + 1).toList();
            assertEquals(2, points.size());
        }
    }

    @Nested
    class RowPointsTests {

        @Test
        public void testRowPoints() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            List<List<Sheet.Point>> rows = m.rowPoints().map(s -> s.toList()).toList();
            assertEquals(3, rows.size());
            assertEquals(2, rows.get(0).size());
        }
    }

    @Nested
    class ColumnPointsTests {

        @Test
        public void testColumnPoints() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            List<List<Sheet.Point>> cols = m.columnPoints().map(s -> s.toList()).toList();
            assertEquals(3, cols.size());
            assertEquals(2, cols.get(0).size());
        }
    }

    @Nested
    class AcceptTests {

        @Test
        public void testAccept() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1, 2 }, { 3, 4 } });
            long[] sum = { 0 };
            m.accept(matrix -> {
                LongList flat = matrix.flatten();
                for (int i = 0; i < flat.size(); i++) {
                    sum[0] += flat.get(i);
                }
            });
            assertEquals(10L, sum[0]);
        }

        @Test
        public void testAccept_NullThrows() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L } });
            assertThrows(IllegalArgumentException.class, () -> m.accept(null));
        }
    }

    @Nested
    class ApplyTests {

        @Test
        public void testApply() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1, 2 }, { 3, 4 } });
            long count = m.apply(matrix -> matrix.elementCount());
            assertEquals(4, count);
        }

        @Test
        public void testApply_NullThrows() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L } });
            assertThrows(IllegalArgumentException.class, () -> m.apply(null));
        }
    }

    @Nested
    class AppendToTests {

        @Test
        public void testAppendToWritesIncrementallyAndWrapsSinkFailures() {
            CountingAppendable output = new CountingAppendable(false);
            LongMatrix.wrap(new long[][] { { 1, 2 }, { 3, 4 } }).appendTo(output);
            assertEquals("[1, 2]\n[3, 4]", output.toString());

            // A rendering larger than one staged chunk reaches the sink in several appends, not built whole first.
            LongMatrix large = LongMatrix.wrap(new long[300][300]);
            CountingAppendable largeOutput = new CountingAppendable(false);
            large.appendTo(largeOutput);
            assertEquals(large.toMultilineString(), largeOutput.toString());
            assertTrue(largeOutput.appendCalls > 1);

            assertThrows(UncheckedIOException.class, () -> LongMatrix.wrap(new long[][] { { 1 } }).appendTo(new CountingAppendable(true)));
        }
    }

    @Nested
    class PrintlnTests {

        @Test
        public void testPrintln() {
            LongMatrix m = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L } });
            assertFalse(m.isEmpty());
            assertDoesNotThrow(() -> m.println());

            LongMatrix empty = LongMatrix.empty();
            assertTrue(empty.isEmpty());
            assertDoesNotThrow(() -> empty.println());
        }
    }
}
