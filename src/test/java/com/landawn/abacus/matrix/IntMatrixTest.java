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

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BinaryOperator;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.landawn.abacus.util.IntList;
import com.landawn.abacus.util.Sheet;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.u.OptionalInt;
import com.landawn.abacus.util.stream.IntIteratorEx;
import com.landawn.abacus.util.stream.IntStream;
import com.landawn.abacus.util.stream.ObjIteratorEx;

class IntMatrixTest extends MatrixTestSupport {

    private static final ParallelMode[] EXPLICIT_MODES = { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON };

    /** Enough failing calls for the JIT compiler to replace a hot {@code Math.xxxExact} exception with a shared one. */
    private static final int HOT_CALLS = 40_000;

    /** The number of cells that addExact and subtractExact compute between two overflow checks. */
    private static final int ELEMENTWISE_CHUNK = 16384;

    /** The chunk length IntMatrix packs a right-hand column in. */
    private static final int VECTOR_CHUNK = 1 << 16;

    private static final BigInteger INT_MIN = BigInteger.valueOf(Integer.MIN_VALUE);
    private static final BigInteger INT_MAX = BigInteger.valueOf(Integer.MAX_VALUE);
    private static final BigInteger LONG_MIN = BigInteger.valueOf(Long.MIN_VALUE);
    private static final BigInteger LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE);

    private IntMatrix matrix;

    private IntMatrix emptyMatrix;

    @BeforeEach
    public void setUp() {
        matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
        emptyMatrix = IntMatrix.empty();
    }

    private static void assertShape(final AbstractMatrix<?, ?, ?, ?, ?> matrix, final int rows, final int columns) {
        assertEquals(rows, matrix.rowCount());
        assertEquals(columns, matrix.columnCount());
    }

    @SuppressWarnings("unchecked")
    private static <T> T under(final ParallelMode mode, final Supplier<T> supplier) {
        final Object[] result = new Object[1];
        Matrices.runWithParallelMode(mode, () -> result[0] = supplier.get());
        return (T) result[0];
    }

    private static IntMatrix rowWithLast(final int columnCount, final int last) {
        final int[][] rows = new int[1][columnCount];
        rows[0][columnCount - 1] = last;
        return IntMatrix.wrap(rows);
    }

    private static void assertMessageStaysWhenHot(final String expected, final Supplier<IntMatrix> operation) {
        for (int i = 0; i < HOT_CALLS; i++) {
            String message = "no exception";

            try {
                operation.get();
            } catch (final ArithmeticException e) {
                message = e.getMessage();
            }

            // Not assertEquals on every call: the loop has to be hot.
            if (!expected.equals(message)) {
                assertEquals(expected, message, "call " + i);
            }
        }
    }

    private static void assertExactElementwiseCell(final long exact, final int columnCount, final ParallelMode mode, final BinaryOperator<IntMatrix> operation,
            final IntMatrix left, final IntMatrix right) {
        if (exact == (int) exact) {
            assertEquals(exact, under(mode, () -> operation.apply(left, right)).get(0, columnCount - 1));
        } else {
            assertEquals("integer overflow", assertThrows(ArithmeticException.class, () -> under(mode, () -> operation.apply(left, right))).getMessage());
        }
    }

    /**
     * Left and right operands whose largest elements make {@code long} accumulation necessary (so the exact product takes
     * its {@code long} path) while every finished cell still fits in an {@code int}: the one large left element of each
     * row meets a small right element, and the one large right element meets small left elements.
     */
    private static IntMatrix[] fitsInLongOperands(final Random random, final int rowCount, final int innerCount) {
        final int[][] left = new int[rowCount][innerCount];
        final int[][] right = new int[innerCount][1];

        for (final int[] row : left) {
            for (int k = 0; k < innerCount; k++) {
                row[k] = random.nextInt(7) - 3;
            }

            row[innerCount - 1] = 50_000;
        }

        for (int k = 0; k < innerCount; k++) {
            right[k][0] = random.nextInt(7) - 3;
        }

        right[0][0] = -50_000;

        return new IntMatrix[] { IntMatrix.wrap(left), IntMatrix.wrap(right) };
    }

    /**
     * Checks both exact products in every explicit mode.
     *
     * @return 0 if every cell fits in an int, 1 if every cell fits in a long, otherwise 2
     */
    private static int assertExactMatrixVectorProducts(final int[][] left, final int[][] right) {
        final BigInteger[] expected = new BigInteger[left.length];
        int outcome = 0;

        for (int i = 0; i < left.length; i++) {
            BigInteger sum = BigInteger.ZERO;

            for (int k = 0; k < right.length; k++) {
                sum = sum.add(BigInteger.valueOf((long) left[i][k] * right[k][0]));
            }

            expected[i] = sum;

            if (sum.compareTo(LONG_MIN) < 0 || sum.compareTo(LONG_MAX) > 0) {
                outcome = 2;
            } else if (sum.compareTo(INT_MIN) < 0 || sum.compareTo(INT_MAX) > 0) {
                outcome = Math.max(outcome, 1);
            }
        }

        final IntMatrix a = IntMatrix.wrap(left);
        final IntMatrix b = IntMatrix.wrap(right);

        for (final ParallelMode mode : EXPLICIT_MODES) {
            if (outcome == 2) {
                assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> under(mode, () -> a.matrixMultiplyWidenedExact(b))).getMessage());
            } else {
                final LongMatrix product = under(mode, () -> a.matrixMultiplyWidenedExact(b));

                for (int i = 0; i < expected.length; i++) {
                    assertEquals(expected[i].longValueExact(), product.get(i, 0));
                }
            }

            if (outcome == 0) {
                final IntMatrix product = under(mode, () -> a.matrixMultiplyExact(b));

                for (int i = 0; i < expected.length; i++) {
                    assertEquals(expected[i].intValueExact(), product.get(i, 0));
                }
            } else {
                assertEquals(outcome == 2 ? "long overflow" : "integer overflow",
                        assertThrows(ArithmeticException.class, () -> under(mode, () -> a.matrixMultiplyExact(b))).getMessage());
            }
        }

        return outcome;
    }

    @Nested
    class ConstructorTests {

        @Test
        public void testConstructor_WithValidArray() {
            int[][] arr = { { 1, 2 }, { 3, 4 } };
            IntMatrix m = new IntMatrix(arr);
            assertEquals(2, m.rowCount());
            assertEquals(2, m.columnCount());
            assertEquals(1, m.get(0, 0));
            assertEquals(4, m.get(1, 1));
        }

        @Test
        public void testConstructor_WithLargeMatrix() {
            int[][] arr = new int[10][10];
            for (int i = 0; i < 10; i++) {
                for (int j = 0; j < 10; j++) {
                    arr[i][j] = i * 10 + j;
                }
            }
            IntMatrix m = new IntMatrix(arr);
            assertEquals(10, m.rowCount());
            assertEquals(10, m.columnCount());
            assertEquals(0, m.get(0, 0));
            assertEquals(99, m.get(9, 9));
            assertEquals(55, m.get(5, 5));
        }

        @Test
        public void testConstructor_WithNullArray() {
            assertThrows(IllegalArgumentException.class, () -> new IntMatrix(null));
        }

        @Test
        public void testConstructor_WithEmptyArray() {
            IntMatrix m = new IntMatrix(new int[0][0]);
            assertEquals(0, m.rowCount());
            assertEquals(0, m.columnCount());
            assertTrue(m.isEmpty());
        }

        @Test
        public void testConstructor_WithSingleElement() {
            IntMatrix m = new IntMatrix(new int[][] { { 42 } });
            assertEquals(1, m.rowCount());
            assertEquals(1, m.columnCount());
            assertEquals(42, m.get(0, 0));
        }

        @Test
        public void testDuplicateRowsAreRejected() {
            int[] sharedRow = { 1, 2, 3, 4 };
            assertThrows(IllegalArgumentException.class, () -> new IntMatrix(new int[][] { sharedRow, sharedRow }));
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(sharedRow, sharedRow));
        }
    }

    @Nested
    class EmptyTests {

        @Test
        public void testEmpty() {
            IntMatrix empty = IntMatrix.empty();
            assertEquals(0, empty.rowCount());
            assertEquals(0, empty.columnCount());
            assertTrue(empty.isEmpty());

            // Test singleton
            assertSame(IntMatrix.empty(), IntMatrix.empty());
        }

        @Test
        public void testEmptyMatrixOperations_EmptyMatrix() {
            IntMatrix empty = IntMatrix.empty();

            assertTrue(empty.flatten().isEmpty());
            assertEquals(0, empty.copy().rowCount);
            assertEquals(empty, empty.transpose());
            assertEquals(empty, empty.rotate90());

            IntMatrix extended = empty.resize(2, 2, 5);
            assertEquals(2, extended.rowCount());
            assertEquals(2, extended.columnCount());
            assertEquals(5, extended.get(0, 0));
        }
    }

    @Nested
    class WrapTests {

        @Test
        public void testWrap() {
            int[][] arr = { { 1, 2 }, { 3, 4 } };
            IntMatrix m = IntMatrix.wrap(arr);
            assertEquals(2, m.rowCount());
            assertEquals(2, m.columnCount());
            assertEquals(1, m.get(0, 0));

            assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap((int[][]) null));

            IntMatrix empty2 = IntMatrix.wrap(new int[0][0]);
            assertTrue(empty2.isEmpty());
        }

        @Test
        public void testLargeDimensions() {
            int[][] data = new int[100][50];
            for (int i = 0; i < 100; i++) {
                for (int j = 0; j < 50; j++) {
                    data[i][j] = i + j;
                }
            }
            IntMatrix m = IntMatrix.wrap(data);
            assertEquals(100, m.rowCount());
            assertEquals(50, m.columnCount());
            assertEquals(0, m.get(0, 0));
            assertEquals(148, m.get(99, 49));
        }

        @Test
        public void testWrapSnapshotsTheOuterArrayButSharesTheRows() {
            final int[] row0 = { 1, 2 };
            final int[] row1 = { 3, 4 };
            final int[][] outer = { row0, row1 };
            final IntMatrix m = IntMatrix.wrap(outer);

            assertNotSame(outer, m.unsafeBackingArray());
            assertSame(row0, m.unsafeBackingArray()[0]);
            assertSame(row1, m.unsafeBackingArray()[1]);

            // A cell write through the caller's row is visible; a row *replacement* is not.
            row0[0] = 99;
            assertEquals(99, m.get(0, 0));
            outer[0] = new int[] { -1, -1 };
            assertEquals(99, m.get(0, 0));

            // Duplicate row identities are rejected by wrap but accepted by copyOf, which clones.
            final int[] shared = { 1, 2 };
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(shared, shared));
            final IntMatrix copied = IntMatrix.copyOf(shared, shared);
            assertNotSame(copied.rowView(0), copied.rowView(1));
        }

        @Test
        public void testWrap_WithSingleColumn() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1 }, { 2 }, { 3 }, { 4 } });
            assertEquals(4, m.rowCount());
            assertEquals(1, m.columnCount());
        }

        @Test
        public void testWrap_WithSingleRow() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3, 4, 5 } });
            assertEquals(1, m.rowCount());
            assertEquals(5, m.columnCount());
        }
    }

    @Nested
    class CopyOfTests {

        @Test
        public void testCopyOf() {
            int[][] arr = { { 1, 2 }, { 3, 4 } };
            IntMatrix m = IntMatrix.copyOf(arr);
            assertEquals(2, m.rowCount());
            assertEquals(2, m.columnCount());
            assertEquals(1, m.get(0, 0));
            assertEquals(4, m.get(1, 1));

            // Mutating the source array must not affect the copy
            arr[0][0] = 99;
            assertEquals(1, m.get(0, 0));

            // Mutating the copy must not affect the source array
            m.set(1, 1, 88);
            assertEquals(4, arr[1][1]);

            // null -> rejected; empty -> shared empty matrix
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.copyOf((int[][]) null));
            assertTrue(IntMatrix.copyOf(new int[0][0]).isEmpty());

            // non-rectangular -> IllegalArgumentException
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.copyOf(new int[][] { { 1, 2 }, { 3 } }));
        }

        @Test
        public void testCopyOfSeparatesDuplicateSourceRows() {
            int[] sharedRow = { 1, 2 };
            IntMatrix matrix = IntMatrix.copyOf(sharedRow, sharedRow);
            matrix.set(0, 0, 9);
            assertEquals(1, matrix.get(1, 0));
        }

        @Test
        public void testCopyOfValidationOrderAndIndependentEmptyRows() {
            assertEquals("Row 0 cannot be null", assertThrows(IllegalArgumentException.class, () -> IntMatrix.copyOf(null, new int[] { 1 })).getMessage());
            assertEquals("Row 2 cannot be null",
                    assertThrows(IllegalArgumentException.class, () -> IntMatrix.copyOf(new int[] { 1 }, new int[] { 2 }, null)).getMessage());
            assertEquals("Matrix must be rectangular: expected 1 columns per row, but row 1 has 2 columns",
                    assertThrows(IllegalArgumentException.class, () -> IntMatrix.copyOf(new int[] { 1 }, new int[] { 2, 3 }, null)).getMessage());

            final int[] emptyRow = new int[0];
            final IntMatrix copied = IntMatrix.copyOf(emptyRow, emptyRow);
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
        public void testFromFromCharArray() {
            char[][] chars = { { 'A', 'B' }, { 'C', 'D' } };
            IntMatrix m = IntMatrix.from(chars);
            assertEquals(2, m.rowCount());
            assertEquals(2, m.columnCount());
            assertEquals(65, m.get(0, 0)); // 'A'
            assertEquals(66, m.get(0, 1)); // 'B'
            assertEquals(67, m.get(1, 0)); // 'C'
            assertEquals(68, m.get(1, 1)); // 'D'

            assertThrows(IllegalArgumentException.class, () -> IntMatrix.from((char[][]) null));
        }

        @Test
        public void testFromFromByteArray() {
            byte[][] bytes = { { 1, 2 }, { 3, 4 } };
            IntMatrix m = IntMatrix.from(bytes);
            assertEquals(2, m.rowCount());
            assertEquals(2, m.columnCount());
            assertEquals(1, m.get(0, 0));
            assertEquals(2, m.get(0, 1));
            assertEquals(3, m.get(1, 0));
            assertEquals(4, m.get(1, 1));

            assertThrows(IllegalArgumentException.class, () -> IntMatrix.from((byte[][]) null));
        }

        @Test
        public void testFromFromShortArray() {
            short[][] shorts = { { 1, 2 }, { 3, 4 } };
            IntMatrix m = IntMatrix.from(shorts);
            assertEquals(2, m.rowCount());
            assertEquals(2, m.columnCount());
            assertEquals(1, m.get(0, 0));
            assertEquals(2, m.get(0, 1));
            assertEquals(3, m.get(1, 0));
            assertEquals(4, m.get(1, 1));

            assertThrows(IllegalArgumentException.class, () -> IntMatrix.from((short[][]) null));
        }

        @Test
        public void testFrom_FromCharArray_DifferentRowLengths() {
            char[][] chars = { { 'A', 'B' }, { 'C' } };
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.from(chars));
        }

        @Test
        public void testFrom_FromByteArray_DifferentRowLengths() {
            byte[][] bytes = { { 1, 2 }, { 3 } };
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.from(bytes));
        }

        @Test
        public void testFrom_FromShortArray_DifferentRowLengths() {
            short[][] shorts = { { 1, 2 }, { 3 } };
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.from(shorts));
        }

        @Test
        public void testFromFromCharArray_WithEmpty() {
            IntMatrix m = IntMatrix.from(new char[0][0]);
            assertTrue(m.isEmpty());
        }

        @Test
        public void testFromFromCharArray_WithNullRow() {
            char[][] nullRow = { { 'A', 'B' }, null };
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.from(nullRow));
        }

        @Test
        public void testFromFromCharArray_WithNullFirstRow() {
            char[][] nullFirstRow = { null, { 'A', 'B' } };
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.from(nullFirstRow));
        }

        @Test
        public void testFromFromByteArray_WithNullRow() {
            byte[][] nullRow = { { 1, 2 }, null };
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.from(nullRow));
        }

        @Test
        public void testFromFromShortArray_WithNullRow() {
            short[][] nullRow = { { 1, 2 }, null };
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.from(nullRow));
        }

        @Test
        public void testFrom_FromByteArray_Empty() {
            IntMatrix m = IntMatrix.from(new byte[0][0]);
            assertTrue(m.isEmpty());
        }

        @Test
        public void testFrom_FromByteArray_NullFirstRow() {
            byte[][] bytes = { null, { 1, 2 } };
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.from(bytes));
        }

        @Test
        public void testFrom_FromShortArray_Empty() {
            IntMatrix m = IntMatrix.from(new short[0][0]);
            assertTrue(m.isEmpty());
        }

        @Test
        public void testFrom_FromShortArray_NullFirstRow() {
            short[][] shorts = { null, { 1, 2 } };
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.from(shorts));
        }

        @Test
        public void testFromCharArray_ZeroExtensionForHighChars() {
            // Verify that char -> int widening uses zero extension (chars are unsigned)
            char[][] src = { { '\uFFFF', '\0' }, { '\u8000', 'A' } };
            IntMatrix m = IntMatrix.from(src);
            assertEquals(0xFFFF, m.get(0, 0));
            assertEquals(0, m.get(0, 1));
            assertEquals(0x8000, m.get(1, 0));
            assertEquals(65, m.get(1, 1));
        }

        @Test
        public void testFromShortArray_SignExtensionForNegativeValues() {
            // Verify that short -> int widening uses sign extension (not zero extension)
            short[][] src = { { (short) -1, Short.MIN_VALUE }, { (short) 0, Short.MAX_VALUE } };
            IntMatrix m = IntMatrix.from(src);
            assertEquals(-1, m.get(0, 0));
            assertEquals(Short.MIN_VALUE, m.get(0, 1));
            assertEquals(0, m.get(1, 0));
            assertEquals(Short.MAX_VALUE, m.get(1, 1));
        }

        @Test
        public void testFromByteArray_SignExtensionForNegativeValues() {
            // Verify that byte -> int widening uses sign extension
            byte[][] src = { { (byte) -1, Byte.MIN_VALUE }, { (byte) 0, Byte.MAX_VALUE } };
            IntMatrix m = IntMatrix.from(src);
            assertEquals(-1, m.get(0, 0));
            assertEquals(Byte.MIN_VALUE, m.get(0, 1));
            assertEquals(0, m.get(1, 0));
            assertEquals(Byte.MAX_VALUE, m.get(1, 1));
        }

        @Test
        public void testFrom_CharByteShortSingleAndMultiRowAcrossModesAndDegenerateShapes() {
            final char[] wideCharRow = new char[200];
            final byte[] wideByteRow = new byte[200];
            final short[] wideShortRow = new short[200];
            for (int j = 0; j < 200; j++) {
                wideCharRow[j] = (char) (j * 200);
                wideByteRow[j] = (byte) (j - 100);
                wideShortRow[j] = (short) (j * 150 - 15_000);
            }
            final char[][] multiChar = new char[8][64];
            final byte[][] multiByte = new byte[8][64];
            final short[][] multiShort = new short[8][64];
            for (int i = 0; i < 8; i++) {
                for (int j = 0; j < 64; j++) {
                    multiChar[i][j] = (char) (i * 1000 + j);
                    multiByte[i][j] = (byte) (i * 10 + j - 60);
                    multiShort[i][j] = (short) (i * 1000 + j - 4000);
                }
            }
            for (final ParallelMode mode : EXPLICIT_MODES) {
                Matrices.runWithParallelMode(mode, () -> {
                    final IntMatrix ic = IntMatrix.from(new char[][] { wideCharRow });
                    final IntMatrix ib = IntMatrix.from(new byte[][] { wideByteRow });
                    final IntMatrix is = IntMatrix.from(new short[][] { wideShortRow });
                    assertEquals(Character.MAX_VALUE, IntMatrix.from(new char[][] { { Character.MAX_VALUE } }).get(0, 0));
                    assertEquals(Byte.MIN_VALUE, IntMatrix.from(new byte[][] { { Byte.MIN_VALUE } }).get(0, 0));
                    assertEquals(Short.MIN_VALUE, IntMatrix.from(new short[][] { { Short.MIN_VALUE } }).get(0, 0));
                    for (int j = 0; j < 200; j++) {
                        assertEquals(wideCharRow[j], ic.get(0, j));
                        assertEquals(wideByteRow[j], ib.get(0, j));
                        assertEquals(wideShortRow[j], is.get(0, j));
                    }

                    final IntMatrix icMulti = IntMatrix.from(multiChar);
                    final IntMatrix ibMulti = IntMatrix.from(multiByte);
                    final IntMatrix isMulti = IntMatrix.from(multiShort);
                    for (int i = 0; i < 8; i++) {
                        for (int j = 0; j < 64; j++) {
                            assertEquals(multiChar[i][j], icMulti.get(i, j));
                            assertEquals(multiByte[i][j], ibMulti.get(i, j));
                            assertEquals(multiShort[i][j], isMulti.get(i, j));
                        }
                    }
                });
            }

            assertThrows(IllegalArgumentException.class, () -> IntMatrix.from(new byte[][] { null }));
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.from(new short[][] { null }));
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.from(new char[][] { null }));
            assertEquals(1, IntMatrix.from(new byte[1][0]).rowCount());
            assertEquals(0, IntMatrix.from(new byte[1][0]).columnCount());
            assertEquals(1, IntMatrix.from(new short[1][0]).rowCount());
            assertEquals(0, IntMatrix.from(new short[1][0]).columnCount());
            assertEquals(1, IntMatrix.from(new char[1][0]).rowCount());
            assertEquals(0, IntMatrix.from(new char[1][0]).columnCount());
        }
    }

    @Nested
    class RandomRowTests {

        @Test
        public void testRandom() {
            IntMatrix m = IntMatrix.randomRow(5);
            assertEquals(1, m.rowCount());
            assertEquals(5, m.columnCount());
            for (int i = 0; i < 5; i++) {
                assertNotNull(m.get(0, i));
            }
        }

        @Test
        public void testRandom_ZeroLength() {
            IntMatrix m = IntMatrix.randomRow(0);
            assertEquals(1, m.rowCount());
            assertEquals(0, m.columnCount());
        }

        @Test
        public void testFactories_NegativeDimensions_ThrowIllegalArgumentException() {
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.randomRow(-1));
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.random(-1, 2));
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.random(2, -1));
        }
    }

    @Nested
    class RandomTests {

        @Test
        public void testRandomGeneratorOverloads_AreDeterministicAndPreserveZeroByN() {
            IntMatrix first = IntMatrix.random(2, 3, new java.util.Random(12345L));
            IntMatrix second = IntMatrix.random(2, 3, new java.util.Random(12345L));
            assertEquals(first, second);
            assertEquals(IntMatrix.randomRow(4, new java.util.Random(7L)), IntMatrix.randomRow(4, new java.util.Random(7L)));

            IntMatrix zeroByFive = IntMatrix.random(0, 5, new java.util.Random(1L));
            assertEquals(0, zeroByFive.rowCount());
            assertEquals(5, zeroByFive.columnCount());
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.random(1, 1, (java.util.random.RandomGenerator) null));
        }

        @Test
        public void testRandom_WithRowsCols() {
            IntMatrix m = IntMatrix.random(2, 3);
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
            // Array.range/rangeClosed return a shared empty-array constant for an empty range; each matrix must own
            // its row, or rows of independently created empty range matrices could not be wrapped together.
            final int[][] rows = { IntMatrix.range(5, 5).rowView(0), IntMatrix.range(5, 1, 1).rowView(0), IntMatrix.rangeClosed(9, 1).rowView(0),
                    IntMatrix.rangeClosed(1, 9, -1).rowView(0) };

            for (final int[] row : rows) {
                assertEquals(0, row.length);
                assertNotSame(com.landawn.abacus.util.N.EMPTY_INT_ARRAY, row);
            }

            final IntMatrix combined = IntMatrix.wrap(rows);
            assertEquals(4, combined.rowCount());
            assertEquals(0, combined.columnCount());
        }

        @Test
        public void testRange() {
            IntMatrix m = IntMatrix.range(0, 5);
            assertEquals(1, m.rowCount());
            assertEquals(5, m.columnCount());
            assertArrayEquals(new int[] { 0, 1, 2, 3, 4 }, m.rowView(0));
            assertEquals("[[0, 1, 2, 3, 4]]", m.toString());
        }

        @Test
        public void testRangeWithStep() {
            IntMatrix m = IntMatrix.range(0, 10, 2);
            assertEquals(1, m.rowCount());
            assertEquals(5, m.columnCount());
            assertArrayEquals(new int[] { 0, 2, 4, 6, 8 }, m.rowView(0));
            assertEquals("[[0, 2, 4, 6, 8]]", m.toString());
        }

        @Test
        public void testRange_IntegerBoundsAndExtremeSteps() {
            final int max = Integer.MAX_VALUE;
            final int min = Integer.MIN_VALUE;

            // Endpoints at the int bounds must not overflow the stepping loop.
            assertArrayEquals(new int[] { max - 2, max - 1 }, IntMatrix.range(max - 2, max).rowView(0));
            assertArrayEquals(new int[] { max - 1, max }, IntMatrix.rangeClosed(max - 1, max).rowView(0));
            assertArrayEquals(new int[] { min, min + 1 }, IntMatrix.rangeClosed(min, min + 1).rowView(0));
            assertArrayEquals(new int[] { max - 4, max - 2, max }, IntMatrix.rangeClosed(max - 4, max, 2).rowView(0));
            assertArrayEquals(new int[] { min + 4, min + 2, min }, IntMatrix.rangeClosed(min + 4, min, -2).rowView(0));
            assertArrayEquals(new int[] { max }, IntMatrix.rangeClosed(max, max, min).rowView(0));

            // Extreme steps: the next value would overflow int, so iteration stops.
            assertArrayEquals(new int[] { min, -1, max - 1 }, IntMatrix.range(min, max, max).rowView(0));
            assertArrayEquals(new int[] { min, -1, max - 1 }, IntMatrix.rangeClosed(min, max, max).rowView(0));
            assertArrayEquals(new int[] { max, -1 }, IntMatrix.range(max, min, min).rowView(0));
            assertArrayEquals(new int[] { max, -1 }, IntMatrix.rangeClosed(max, min, min).rowView(0));
            assertEquals(0, IntMatrix.range(0, 10, min).columnCount());
            assertEquals(1, IntMatrix.range(0, 10, min).rowCount());

            // More than Integer.MAX_VALUE elements is rejected with IllegalArgumentException, not wrapped.
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.range(min, max));
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.rangeClosed(0, max));
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.rangeClosed(min, max, 1));
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.range(max, min, -1));
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.rangeClosed(min, max, 2));
        }

        @Test
        public void testRange_Empty() {
            IntMatrix m = IntMatrix.range(5, 5);
            assertEquals(1, m.rowCount());
            assertEquals(0, m.columnCount());
        }

        @Test
        public void testIntMatrixRangeEmpty() {
            // range(5,0) wraps Array.range(5,0) which returns int[0], so result is 1 row with 0 columns
            IntMatrix empty = IntMatrix.range(5, 0);
            assertEquals(1, empty.rowCount());
            assertEquals(0, empty.columnCount());
        }

        @Test
        public void testRange_WithNegativeStep() {
            IntMatrix m = IntMatrix.range(10, 0, -2);
            assertEquals(1, m.rowCount());
            assertEquals(5, m.columnCount());
            assertArrayEquals(new int[] { 10, 8, 6, 4, 2 }, m.rowView(0));
            assertEquals("[[10, 8, 6, 4, 2]]", m.toString());
        }
    }

    @Nested
    class RangeClosedTests {

        @Test
        public void testRangeClosed() {
            IntMatrix m = IntMatrix.rangeClosed(0, 4);
            assertEquals(1, m.rowCount());
            assertEquals(5, m.columnCount());
            assertArrayEquals(new int[] { 0, 1, 2, 3, 4 }, m.rowView(0));
        }

        @Test
        public void testRangeClosedWithStep() {
            IntMatrix m = IntMatrix.rangeClosed(0, 10, 2);
            assertEquals(1, m.rowCount());
            assertEquals(6, m.columnCount());
            assertArrayEquals(new int[] { 0, 2, 4, 6, 8, 10 }, m.rowView(0));
            assertEquals("[[0, 2, 4, 6, 8, 10]]", m.toString());
        }

        @Test
        public void testIntMatrixRangeClosed() {
            IntMatrix matrix = IntMatrix.rangeClosed(1, 5);
            assertEquals("[[1, 2, 3, 4, 5]]", matrix.toString());
        }

        @Test
        public void testIntClosedRangeIncludesEqualEndpointsForEitherStepDirection() {
            for (int endpoint : new int[] { Integer.MIN_VALUE, 0, Integer.MAX_VALUE }) {
                for (int step : new int[] { Integer.MIN_VALUE, -1, 1, Integer.MAX_VALUE }) {
                    final IntMatrix result = IntMatrix.rangeClosed(endpoint, endpoint, step);
                    assertEquals(1, result.rowCount());
                    assertArrayEquals(new int[] { endpoint }, result.rowCopy(0));
                }
                assertThrows(IllegalArgumentException.class, () -> IntMatrix.rangeClosed(endpoint, endpoint, 0));
            }
            assertEquals(0, IntMatrix.rangeClosed(1, 2, -1).columnCount());
            assertEquals(0, IntMatrix.rangeClosed(2, 1, 1).columnCount());
        }

        @Test
        public void testRangeClosed_SingleValue() {
            IntMatrix m = IntMatrix.rangeClosed(5, 5);
            assertEquals(1, m.rowCount());
            assertEquals(1, m.columnCount());
            assertEquals(5, m.get(0, 0));
        }
    }

    @Nested
    class OfMainDiagonalTests {

        @Test
        public void testOfMainDiagonal() {
            int[] diag = { 1, 2, 3 };
            IntMatrix m = IntMatrix.ofMainDiagonal(diag);
            assertEquals(3, m.rowCount());
            assertEquals(3, m.columnCount());
            assertEquals(1, m.get(0, 0));
            assertEquals(2, m.get(1, 1));
            assertEquals(3, m.get(2, 2));
            assertEquals(0, m.get(0, 1));
            assertEquals(0, m.get(1, 0));
        }

        @Test
        public void testOfMainDiagonal_Null() {
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.ofMainDiagonal(null));
        }
    }

    @Nested
    class OfAntiDiagonalTests {

        @Test
        public void testOfAntiDiagonal() {
            int[] diag = { 1, 2, 3 };
            IntMatrix m = IntMatrix.ofAntiDiagonal(diag);
            assertEquals(3, m.rowCount());
            assertEquals(3, m.columnCount());
            assertEquals(1, m.get(0, 2));
            assertEquals(2, m.get(1, 1));
            assertEquals(3, m.get(2, 0));
            assertEquals(0, m.get(0, 0));
            assertEquals(0, m.get(2, 2));
        }

        @Test
        public void testOfAntiDiagonal_Null() {
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.ofAntiDiagonal(null));
        }
    }

    @Nested
    class OfDiagonalsTests {

        @Test
        public void testOfDiagonals() {
            // At the shared center, the main diagonal wins.
            IntMatrix matrix = IntMatrix.ofDiagonals(new int[] { 1, 2, 3 }, new int[] { 4, 5, 6 });
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 0, 4 }, { 0, 2, 0 }, { 6, 0, 3 } }), matrix);
        }

        @Test
        public void testDiagonal_WithOnlyMainDiagonal() {
            IntMatrix m = IntMatrix.ofDiagonals(new int[] { 1, 2, 3 }, null);
            assertEquals(3, m.rowCount());
            assertEquals(3, m.columnCount());
            assertEquals(1, m.get(0, 0));
            assertEquals(2, m.get(1, 1));
            assertEquals(3, m.get(2, 2));
        }

        @Test
        public void testDiagonal_WithOnlyAntiDiagonal() {
            IntMatrix m = IntMatrix.ofDiagonals(null, new int[] { 4, 5, 6 });
            assertEquals(3, m.rowCount());
            assertEquals(3, m.columnCount());
            assertEquals(4, m.get(0, 2));
            assertEquals(5, m.get(1, 1));
            assertEquals(6, m.get(2, 0));
        }

        @Test
        public void testDiagonal_WithDifferentLengths() {
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.ofDiagonals(new int[] { 1, 2 }, new int[] { 3, 4, 5 }));
        }

        @Test
        public void testDiagonal_WithBothNull() {
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.ofDiagonals(null, null));
        }

        @Test
        public void testOfDiagonals_EmptyAndNullSidesPreserveEmptyShape() {
            assertTrue(IntMatrix.ofDiagonals(new int[0], new int[0]).isEmpty());
            assertTrue(IntMatrix.ofDiagonals(new int[0], null).isEmpty());
            assertTrue(IntMatrix.ofDiagonals(null, new int[0]).isEmpty());
        }
    }

    @Nested
    class UnboxTests {

        @Test
        public void testUnbox() {
            Integer[][] boxed = { { 1, 2 }, { 3, 4 } };
            Matrix<Integer> boxedMatrix = Matrix.wrap(boxed);
            IntMatrix unboxed = IntMatrix.unbox(boxedMatrix);
            assertEquals(2, unboxed.rowCount());
            assertEquals(2, unboxed.columnCount());
            assertEquals(1, unboxed.get(0, 0));
            assertEquals(2, unboxed.get(0, 1));
            assertEquals(3, unboxed.get(1, 0));
            assertEquals(4, unboxed.get(1, 1));
        }

        @Test
        public void testUnboxSharedEmptyAndPreserveZeroColumnRows() {
            IntMatrix sharedEmpty = IntMatrix.unbox(Matrix.empty(Integer.class));
            assertEquals(IntMatrix.empty(), sharedEmpty);

            IntMatrix zeroColumns = IntMatrix.unbox(Matrix.wrap(new Integer[][] { {}, {} }));
            assertEquals(2, zeroColumns.rowCount());
            assertEquals(0, zeroColumns.columnCount());

            Matrix<Integer> typeNeutralZeroColumns = Matrix.empty(Integer.class).resize(2, 0);
            IntMatrix unboxedTypeNeutralZeroColumns = IntMatrix.unbox(typeNeutralZeroColumns);
            assertEquals(2, unboxedTypeNeutralZeroColumns.rowCount());
            assertEquals(0, unboxedTypeNeutralZeroColumns.columnCount());

            Matrix<Integer> typeNeutralValues = Matrix.empty(Integer.class).resize(2, 2);
            typeNeutralValues.set(0, 1, 7);
            IntMatrix unboxedTypeNeutralValues = IntMatrix.unbox(typeNeutralValues);
            assertArrayEquals(new int[] { 0, 7 }, unboxedTypeNeutralValues.rowCopy(0));
            assertArrayEquals(new int[] { 0, 0 }, unboxedTypeNeutralValues.rowCopy(1));
        }

        @Test
        public void testUnbox_WithNullValues() {
            Integer[][] boxed = { { 1, null }, { null, 4 } };
            Matrix<Integer> boxedMatrix = Matrix.wrap(boxed);
            IntMatrix unboxed = IntMatrix.unbox(boxedMatrix);
            assertEquals(2, unboxed.rowCount());
            assertEquals(2, unboxed.columnCount());
            assertEquals(1, unboxed.get(0, 0));
            assertEquals(0, unboxed.get(0, 1)); // null -> 0
            assertEquals(0, unboxed.get(1, 0)); // null -> 0
            assertEquals(4, unboxed.get(1, 1));
        }
    }

    @Nested
    class GetTests {

        @Test
        public void testGet() {
            assertEquals(1, matrix.get(0, 0));
            assertEquals(5, matrix.get(1, 1));
            assertEquals(9, matrix.get(2, 2));

            assertThrows(ArrayIndexOutOfBoundsException.class, () -> matrix.get(-1, 0));
            assertThrows(ArrayIndexOutOfBoundsException.class, () -> matrix.get(3, 0));
            assertThrows(ArrayIndexOutOfBoundsException.class, () -> matrix.get(0, -1));
            assertThrows(ArrayIndexOutOfBoundsException.class, () -> matrix.get(0, 3));
        }

        @Test
        public void testGetWithPoint() {
            assertEquals(1, matrix.get(Point.of(0, 0)));
            assertEquals(2, matrix.get(Point.of(0, 1)));
            assertEquals(4, matrix.get(Point.of(1, 0)));
            assertEquals(5, matrix.get(Point.of(1, 1)));
            assertEquals(9, matrix.get(Point.of(2, 2)));
        }

        @Test
        public void testGet_Shape2By3() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertEquals(1, m.get(0, 0));
            assertEquals(5, m.get(1, 1));
            assertEquals(6, m.get(1, 2));
        }
    }

    @Nested
    class SetTests {

        @Test
        public void testSet() {
            IntMatrix m = matrix.copy();
            m.set(0, 0, 10);
            assertEquals(10, m.get(0, 0));

            m.set(1, 1, 20);
            assertEquals(20, m.get(1, 1));

            assertThrows(ArrayIndexOutOfBoundsException.class, () -> m.set(-1, 0, 0));
            assertThrows(ArrayIndexOutOfBoundsException.class, () -> m.set(3, 0, 0));
            assertThrows(ArrayIndexOutOfBoundsException.class, () -> m.set(0, -1, 0));
            assertThrows(ArrayIndexOutOfBoundsException.class, () -> m.set(0, 3, 0));
        }

        @Test
        public void testSetWithPoint() {
            IntMatrix m = matrix.copy();
            Point p = Point.of(1, 0);
            m.set(p, 50);
            assertEquals(50, m.get(p));
            assertEquals(50, m.get(1, 0));
        }
    }

    @Nested
    class ValueAboveTests {

        @Test
        public void testValueAbove() {
            OptionalInt up = matrix.valueAbove(1, 1);
            assertTrue(up.isPresent());
            assertEquals(2, up.get());

            // Top row has no element above
            OptionalInt empty = matrix.valueAbove(0, 1);
            assertFalse(empty.isPresent());
        }
    }

    @Nested
    class ValueBelowTests {

        @Test
        public void testValueBelow() {
            OptionalInt down = matrix.valueBelow(1, 1);
            assertTrue(down.isPresent());
            assertEquals(8, down.get());

            // Bottom row has no element below
            OptionalInt empty = matrix.valueBelow(2, 1);
            assertFalse(empty.isPresent());
        }
    }

    @Nested
    class ValueLeftTests {

        @Test
        public void testValueLeft() {
            OptionalInt left = matrix.valueLeft(1, 1);
            assertTrue(left.isPresent());
            assertEquals(4, left.get());

            // Leftmost column has no element to the left
            OptionalInt empty = matrix.valueLeft(1, 0);
            assertFalse(empty.isPresent());
        }
    }

    @Nested
    class ValueRightTests {

        @Test
        public void testValueRight() {
            OptionalInt right = matrix.valueRight(1, 1);
            assertTrue(right.isPresent());
            assertEquals(6, right.get());

            // Rightmost column has no element to the right
            OptionalInt empty = matrix.valueRight(1, 2);
            assertFalse(empty.isPresent());
        }
    }

    @Nested
    class RowViewTests {

        @Test
        public void testRowView() {
            int[] row0 = matrix.rowView(0);
            assertArrayEquals(new int[] { 1, 2, 3 }, row0);
            assertEquals(3, row0.length);

            int[] row1 = matrix.rowView(1);
            assertArrayEquals(new int[] { 4, 5, 6 }, row1);

            assertThrows(IndexOutOfBoundsException.class, () -> matrix.rowView(-1));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.rowView(3));
        }

        @Test
        public void testRowView_NonSquare() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertArrayEquals(new int[] { 1, 2, 3 }, m.rowView(0));
            assertArrayEquals(new int[] { 4, 5, 6 }, m.rowView(1));
        }
    }

    @Nested
    class RowCopyTests {

        @Test
        public void testRowCopy() {
            int[] rowCopy = matrix.rowCopy(0);
            assertArrayEquals(new int[] { 1, 2, 3 }, rowCopy);

            rowCopy[0] = 99;
            assertArrayEquals(new int[] { 1, 2, 3 }, matrix.rowView(0));
        }
    }

    @Nested
    class ColumnCopyTests {

        @Test
        public void testColumnCopy() {
            int[] col0 = matrix.columnCopy(0);
            assertArrayEquals(new int[] { 1, 4, 7 }, col0);

            int[] col1 = matrix.columnCopy(1);
            assertArrayEquals(new int[] { 2, 5, 8 }, col1);

            assertThrows(IndexOutOfBoundsException.class, () -> matrix.columnCopy(-1));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.columnCopy(3));
        }

        @Test
        public void testColumnCopy_NonSquare() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertArrayEquals(new int[] { 1, 4 }, m.columnCopy(0));
            assertArrayEquals(new int[] { 2, 5 }, m.columnCopy(1));
            assertArrayEquals(new int[] { 3, 6 }, m.columnCopy(2));
        }
    }

    @Nested
    class SetRowTests {

        @Test
        public void testSetRow() {
            IntMatrix m = matrix.copy();
            m.setRow(0, new int[] { 10, 20, 30 });
            assertArrayEquals(new int[] { 10, 20, 30 }, m.rowView(0));
            assertArrayEquals(new int[] { 4, 5, 6 }, m.rowView(1));

            assertThrows(IllegalArgumentException.class, () -> m.setRow(0, new int[] { 1, 2 }));
            assertThrows(IllegalArgumentException.class, () -> m.setRow(0, new int[] { 1, 2, 3, 4 }));
            assertThrows(IllegalArgumentException.class, () -> m.setRow(0, (int[]) null));
        }

        @Test
        public void testSetRow_InvalidRowIndex() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.setRow(-1, new int[] { 1, 2 }));
            assertThrows(IndexOutOfBoundsException.class, () -> m.setRow(5, new int[] { 1, 2 }));
        }
    }

    @Nested
    class SetColumnTests {

        @Test
        public void testSetColumn() {
            IntMatrix m = matrix.copy();
            m.setColumn(0, new int[] { 10, 20, 30 });
            assertArrayEquals(new int[] { 10, 20, 30 }, m.columnCopy(0));
            assertArrayEquals(new int[] { 2, 5, 8 }, m.columnCopy(1));

            assertThrows(IllegalArgumentException.class, () -> m.setColumn(0, new int[] { 1, 2 }));
            assertThrows(IllegalArgumentException.class, () -> m.setColumn(0, (int[]) null));
        }

        @Test
        public void testSetColumn_NonSquarePreservesOtherColumns() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });

            m.setColumn(1, new int[] { 20, 50 });

            assertEquals(20, m.get(0, 1));
            assertEquals(50, m.get(1, 1));
            assertEquals(1, m.get(0, 0));
            assertEquals(3, m.get(0, 2));
            assertEquals(4, m.get(1, 0));
            assertEquals(6, m.get(1, 2));
        }

        @Test
        public void testAliasedArraySourcesAreSnapshotted() {
            IntMatrix columnMatrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            columnMatrix.setColumn(1, columnMatrix.rowView(0));
            assertArrayEquals(new int[] { 3, 2 }, columnMatrix.rowCopy(1));

            IntMatrix diagonalMatrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            diagonalMatrix.setAntiDiagonal(diagonalMatrix.rowView(0));
            assertArrayEquals(new int[] { 1, 2, 3 }, diagonalMatrix.antiDiagonalCopy());

            int[][] backing = { { 1, 2 }, { 3, 4 }, { 5, 6 } };
            IntMatrix fillMatrix = IntMatrix.wrap(backing);
            fillMatrix.copyFrom(1, 0, backing);
            assertArrayEquals(new int[] { 3, 4 }, fillMatrix.rowCopy(2));
        }

        @Test
        public void testSetColumn_ThrowsConsistentExceptions() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });

            // Out-of-bounds column index should throw IndexOutOfBoundsException
            assertThrows(IndexOutOfBoundsException.class, () -> m.setColumn(-1, new int[] { 10, 20 }));
            assertThrows(IndexOutOfBoundsException.class, () -> m.setColumn(3, new int[] { 10, 20 }));

            // Column length mismatch should throw IllegalArgumentException
            assertThrows(IllegalArgumentException.class, () -> m.setColumn(0, new int[] { 10, 20, 30 }));
            assertThrows(IllegalArgumentException.class, () -> m.setColumn(0, new int[] { 10 }));
        }
    }

    @Nested
    class UpdateRowTests {

        @Test
        public void testUpdateRow() {
            IntMatrix m = matrix.copy();
            m.updateRow(0, x -> x * 2);
            assertArrayEquals(new int[] { 2, 4, 6 }, m.rowView(0));
        }

        @Test
        public void testUpdateRow_DoublesFirstRowOnly() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            matrix.updateRow(0, x -> x * 2);
            assertArrayEquals(new int[] { 2, 4, 6 }, matrix.rowView(0));
            assertArrayEquals(new int[] { 4, 5, 6 }, matrix.rowView(1));
        }

        @Test
        public void testInPlaceCallbacksRetainCompletedUpdatesWhenTheyThrow() {
            final IllegalStateException failure = new IllegalStateException("stop at the second element");
            final Throwables.IntUnaryOperator<RuntimeException> operator = value -> {
                if (value == 2) {
                    throw failure;
                }
                return value * 10;
            };
            final List<Throwables.Consumer<IntMatrix, RuntimeException>> updates = List.of(m -> m.updateRow(0, operator), m -> m.updateColumn(0, operator),
                    m -> m.updateMainDiagonal(operator), m -> m.updateAntiDiagonal(operator), m -> m.updateAll(operator),
                    m -> m.updateAll((i, j) -> operator.applyAsInt(m.get(i, j))), m -> m.replaceIf(value -> operator.applyAsInt(value) > 0, 10),
                    m -> m.replaceIf((i, j) -> operator.applyAsInt(m.get(i, j)) > 0, 10));

            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> {
                for (int operation = 0; operation < updates.size(); operation++) {
                    final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 1 }, { 2, 2, 2 }, { 1, 2, 1 } });
                    final Throwables.Consumer<IntMatrix, RuntimeException> update = updates.get(operation);
                    assertSame(failure, assertThrows(IllegalStateException.class, () -> update.accept(m)));
                    final int[][] expected = { { 1, 2, 1 }, { 2, 2, 2 }, { 1, 2, 1 } };
                    expected[0][operation == 3 ? 2 : 0] = 10;
                    assertEquals(IntMatrix.wrap(expected), m, "operation " + operation);
                }
            });
        }

        @Test
        public void testUpdateRowAndUpdateColumnNullOperator() {
            IntMatrix m = matrix.copy();

            assertThrows(IllegalArgumentException.class, () -> m.updateRow(0, (Throwables.IntUnaryOperator<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> m.updateColumn(0, (Throwables.IntUnaryOperator<RuntimeException>) null));
        }

        @Test
        public void testUpdateRowAndUpdateColumnInvalidIndex() {
            IntMatrix m = matrix.copy();

            assertThrows(IndexOutOfBoundsException.class, () -> m.updateRow(-1, x -> x * 2));
            assertThrows(IndexOutOfBoundsException.class, () -> m.updateColumn(3, x -> x + 10));
        }
    }

    @Nested
    class UpdateColumnTests {

        @Test
        public void testUpdateColumn() {
            IntMatrix m = matrix.copy();
            m.updateColumn(0, x -> x + 10);
            assertArrayEquals(new int[] { 11, 14, 17 }, m.columnCopy(0));
        }

        @Test
        public void testUpdateColumn_AddsTenToFirstColumn() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            matrix.updateColumn(0, x -> x + 10);
            assertEquals(11, matrix.get(0, 0));
            assertEquals(2, matrix.get(0, 1));
            assertEquals(13, matrix.get(1, 0));
            assertEquals(4, matrix.get(1, 1));
            assertEquals(15, matrix.get(2, 0));
            assertEquals(6, matrix.get(2, 1));
        }
    }

    @Nested
    class MainDiagonalCopyTests {

        @Test
        public void testMainDiagonalCopy() {
            int[] diagonal = matrix.mainDiagonalCopy();
            assertArrayEquals(new int[] { 1, 5, 9 }, diagonal);

            // Wide non-square matrix
            IntMatrix wide = IntMatrix.wrap(new int[][] { { 1, 2 } });
            assertArrayEquals(new int[] { 1 }, wide.mainDiagonalCopy());
        }

        @Test
        public void testMainDiagonalCopy_TallNonSquare() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            assertArrayEquals(new int[] { 1, 4 }, m.mainDiagonalCopy());
        }
    }

    @Nested
    class SetMainDiagonalTests {

        @Test
        public void testSetMainDiagonal() {
            IntMatrix m = matrix.copy();
            m.setMainDiagonal(new int[] { 10, 20, 30 });
            assertEquals(10, m.get(0, 0));
            assertEquals(20, m.get(1, 1));
            assertEquals(30, m.get(2, 2));

            // Non-square matrix
            IntMatrix nonSquare = IntMatrix.wrap(new int[][] { { 1, 2 } });
            nonSquare.setMainDiagonal(new int[] { 9 });
            assertEquals(9, nonSquare.get(0, 0));

            // Array too short or too long
            assertThrows(IllegalArgumentException.class, () -> m.setMainDiagonal(new int[] { 1, 2 }));
            assertThrows(IllegalArgumentException.class, () -> m.setMainDiagonal(new int[] { 1, 2, 3, 4 }));
        }

        @Test
        public void testSetDiagonal_NullArraysOnEmptyMatrixThrow() {
            IntMatrix m = IntMatrix.empty();
            assertThrows(IllegalArgumentException.class, () -> m.setMainDiagonal(null));
            assertThrows(IllegalArgumentException.class, () -> m.setAntiDiagonal(null));
        }
    }

    @Nested
    class UpdateMainDiagonalTests {

        @Test
        public void testUpdateMainDiagonal() {
            IntMatrix m = matrix.copy();
            m.updateMainDiagonal(x -> x * 10);
            assertEquals(10, m.get(0, 0));
            assertEquals(50, m.get(1, 1));
            assertEquals(90, m.get(2, 2));
            assertEquals(2, m.get(0, 1));

            // Non-square matrix
            IntMatrix nonSquare = IntMatrix.wrap(new int[][] { { 1, 2 } });
            nonSquare.updateMainDiagonal(x -> x * 2);
            assertArrayEquals(new int[] { 2 }, nonSquare.mainDiagonalCopy());
        }

        @Test
        public void testUpdateMainDiagonal_SquaresOnlyDiagonalCells() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            matrix.updateMainDiagonal(x -> x * x);
            assertEquals(1, matrix.get(0, 0));
            assertEquals(2, matrix.get(0, 1));
            assertEquals(3, matrix.get(1, 0));
            assertEquals(16, matrix.get(1, 1));
        }
    }

    @Nested
    class AntiDiagonalCopyTests {

        @Test
        public void testAntiDiagonalCopy() {
            int[] antiDiagonal = matrix.antiDiagonalCopy();
            assertArrayEquals(new int[] { 3, 5, 7 }, antiDiagonal);

            // Non-square matrix
            IntMatrix nonSquare = IntMatrix.wrap(new int[][] { { 1, 2 } });
            assertArrayEquals(new int[] { 2 }, nonSquare.antiDiagonalCopy());
        }
    }

    @Nested
    class SetAntiDiagonalTests {

        @Test
        public void testSetAntiDiagonal() {
            IntMatrix m = matrix.copy();
            m.setAntiDiagonal(new int[] { 10, 20, 30 });
            assertEquals(10, m.get(0, 2));
            assertEquals(20, m.get(1, 1));
            assertEquals(30, m.get(2, 0));

            // Non-square matrix
            IntMatrix nonSquare = IntMatrix.wrap(new int[][] { { 1, 2 } });
            nonSquare.setAntiDiagonal(new int[] { 9 });
            assertEquals(9, nonSquare.get(0, 1));
        }

        @Test
        public void testSetAntiDiagonal_ArrayTooShort() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            assertThrows(IllegalArgumentException.class, () -> m.setAntiDiagonal(new int[] { 1, 2 }));
        }
    }

    @Nested
    class UpdateAntiDiagonalTests {

        @Test
        public void testUpdateAntiDiagonal() {
            IntMatrix m = matrix.copy();
            m.updateAntiDiagonal(x -> x * 10);
            assertEquals(30, m.get(0, 2));
            assertEquals(50, m.get(1, 1));
            assertEquals(70, m.get(2, 0));
            assertEquals(2, m.get(0, 1));

            // Non-square matrix
            IntMatrix nonSquare = IntMatrix.wrap(new int[][] { { 1, 2 } });
            nonSquare.updateAntiDiagonal(x -> x * 2);
            assertArrayEquals(new int[] { 4 }, nonSquare.antiDiagonalCopy());
        }

        @Test
        public void testUpdateAntiDiagonal_NegatesOnlyDiagonalCells() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            matrix.updateAntiDiagonal(x -> -x);
            assertEquals(1, matrix.get(0, 0));
            assertEquals(-2, matrix.get(0, 1));
            assertEquals(-3, matrix.get(1, 0));
            assertEquals(4, matrix.get(1, 1));
        }
    }

    @Nested
    class UpdateAllTests {

        @Test
        public void testUpdateAll() {
            IntMatrix m = matrix.copy();
            m.updateAll(x -> x * 2);
            assertEquals(2, m.get(0, 0));
            assertEquals(4, m.get(0, 1));
            assertEquals(18, m.get(2, 2));
        }

        @Test
        public void testUpdateAllUnarySequentialTallMatrixUsesRowMajorOrder() throws Exception {
            final IntMatrix m = IntMatrix.wrap(new int[3][2]);
            final AtomicInteger next = new AtomicInteger();

            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> m.updateAll(x -> next.incrementAndGet()));

            assertArrayEquals(new int[] { 1, 2 }, m.rowCopy(0));
            assertArrayEquals(new int[] { 3, 4 }, m.rowCopy(1));
            assertArrayEquals(new int[] { 5, 6 }, m.rowCopy(2));
        }

        @Test
        public void testUpdateAll_WithIndices() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 0, 0 }, { 0, 0 } });
            m.updateAll((i, j) -> i * 10 + j);
            assertEquals(0, m.get(0, 0));
            assertEquals(1, m.get(0, 1));
            assertEquals(10, m.get(1, 0));
            assertEquals(11, m.get(1, 1));
        }

        @Test
        public void testUpdateAllByIndex() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 0, 0, 0 }, { 0, 0, 0 } });
            matrix.updateAll((i, j) -> i + j);
            assertEquals(0, matrix.get(0, 0));
            assertEquals(1, matrix.get(0, 1));
            assertEquals(2, matrix.get(0, 2));
            assertEquals(1, matrix.get(1, 0));
            assertEquals(2, matrix.get(1, 1));
            assertEquals(3, matrix.get(1, 2));

            matrix.updateAll((i, j) -> i * 10 + j);
            assertEquals(0, matrix.get(0, 0));
            assertEquals(1, matrix.get(0, 1));
            assertEquals(2, matrix.get(0, 2));
            assertEquals(10, matrix.get(1, 0));
            assertEquals(11, matrix.get(1, 1));
            assertEquals(12, matrix.get(1, 2));
        }

        @ParameterizedTest
        @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
        public void testUpdateAll_ExplicitModesTransformEveryValue(final ParallelMode mode) {
            Matrices.runWithParallelMode(mode, () -> {
                final var matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
                matrix.updateAll(value -> value + 10);
                assertEquals(IntMatrix.wrap(new int[][] { { 11, 12, 13 }, { 14, 15, 16 } }), matrix);
            });
        }

        @Test
        public void testUpdateAllNullOperator() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix emptyLike = IntMatrix.wrap(new int[][] { {}, {} });

            assertThrows(IllegalArgumentException.class, () -> m.updateAll((Throwables.IntUnaryOperator<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> m.updateAll((Throwables.IntBiFunction<Integer, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> emptyLike.updateAll((Throwables.IntUnaryOperator<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> emptyLike.updateAll((Throwables.IntBiFunction<Integer, RuntimeException>) null));
        }

        @Test
        public void testUpdateAll_ZeroColumnsDoNotInvokeOperator() {
            final var matrix = IntMatrix.wrap(new int[2][0]);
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
            IntMatrix m = matrix.copy();
            m.replaceIf(x -> x > 5, 0);
            assertEquals(1, m.get(0, 0));
            assertEquals(5, m.get(1, 1));
            assertEquals(0, m.get(2, 2)); // was 9
        }

        @Test
        public void testReplaceIf_Shape2By3() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            m.replaceIf(x -> x > 3, 0);
            assertEquals(1, m.get(0, 0));
            assertEquals(2, m.get(0, 1));
            assertEquals(3, m.get(0, 2));
            assertEquals(0, m.get(1, 0)); // was 4
            assertEquals(0, m.get(1, 1)); // was 5
            assertEquals(0, m.get(1, 2)); // was 6
        }

        @Test
        public void testReplaceIf_Predicate() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            m.replaceIf(x -> x % 2 == 0, 99);
            assertEquals(1, m.get(0, 0));
            assertEquals(99, m.get(0, 1));
            assertEquals(3, m.get(0, 2));
            assertEquals(99, m.get(1, 0));
        }

        @Test
        public void testReplaceIfByIndex() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            matrix.replaceIf((i, j) -> i == j, 0);
            assertEquals(0, matrix.get(0, 0));
            assertEquals(2, matrix.get(0, 1));
            assertEquals(3, matrix.get(0, 2));
            assertEquals(4, matrix.get(1, 0));
            assertEquals(0, matrix.get(1, 1));
            assertEquals(6, matrix.get(1, 2));
            assertEquals(7, matrix.get(2, 0));
            assertEquals(8, matrix.get(2, 1));
            assertEquals(0, matrix.get(2, 2));

            matrix.replaceIf((i, j) -> i == 0 || j == 0, -1);
            assertEquals(-1, matrix.get(0, 0));
            assertEquals(-1, matrix.get(0, 1));
            assertEquals(-1, matrix.get(0, 2));
            assertEquals(-1, matrix.get(1, 0));
            assertEquals(0, matrix.get(1, 1));
            assertEquals(6, matrix.get(1, 2));
            assertEquals(-1, matrix.get(2, 0));
            assertEquals(8, matrix.get(2, 1));
            assertEquals(0, matrix.get(2, 2));
        }

        @ParameterizedTest
        @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
        public void testReplaceIf_ExplicitModesReplaceOnlyMatchingValues(final ParallelMode mode) {
            Matrices.runWithParallelMode(mode, () -> {
                final var matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
                matrix.replaceIf(value -> value % 2 == 0, 9);
                assertEquals(IntMatrix.wrap(new int[][] { { 1, 9, 3 }, { 9, 5, 9 } }), matrix);
            });
        }

        @Test
        public void testDiagonalAndReplaceIfNullCallbacks() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix emptyLike = IntMatrix.wrap(new int[][] { {}, {} });

            assertThrows(IllegalArgumentException.class, () -> m.updateMainDiagonal((Throwables.IntUnaryOperator<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> m.updateAntiDiagonal((Throwables.IntUnaryOperator<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> m.replaceIf((Throwables.IntPredicate<RuntimeException>) null, 0));
            assertThrows(IllegalArgumentException.class, () -> m.replaceIf((Throwables.IntBiPredicate<RuntimeException>) null, 0));

            assertThrows(IllegalArgumentException.class, () -> emptyLike.updateMainDiagonal((Throwables.IntUnaryOperator<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> emptyLike.updateAntiDiagonal((Throwables.IntUnaryOperator<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> emptyLike.replaceIf((Throwables.IntPredicate<RuntimeException>) null, 0));
            assertThrows(IllegalArgumentException.class, () -> emptyLike.replaceIf((Throwables.IntBiPredicate<RuntimeException>) null, 0));
        }

        @Test
        public void testReplaceIf_ZerosNegativeCells() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { -1, 2, -3 }, { 4, -5, 6 } });
            matrix.replaceIf(x -> x < 0, 0);
            assertEquals(0, matrix.get(0, 0));
            assertEquals(2, matrix.get(0, 1));
            assertEquals(0, matrix.get(0, 2));
            assertEquals(4, matrix.get(1, 0));
            assertEquals(0, matrix.get(1, 1));
            assertEquals(6, matrix.get(1, 2));
        }
    }

    @Nested
    class MapTests {

        @Test
        public void testMap() {
            IntMatrix result = matrix.map(x -> x * 2);
            assertEquals(2, result.get(0, 0));
            assertEquals(4, result.get(0, 1));
            assertEquals(18, result.get(2, 2));

            // Original should be unchanged
            assertEquals(1, matrix.get(0, 0));
        }

        @Test
        public void testScalarOperationsWithMap() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });

            IntMatrix addScalar = m.map(x -> x + 10);
            assertEquals(11, addScalar.get(0, 0));
            assertEquals(12, addScalar.get(0, 1));
            assertEquals(13, addScalar.get(1, 0));
            assertEquals(14, addScalar.get(1, 1));

            IntMatrix subtractScalar = m.map(x -> x - 1);
            assertEquals(0, subtractScalar.get(0, 0));
            assertEquals(1, subtractScalar.get(0, 1));
            assertEquals(2, subtractScalar.get(1, 0));
            assertEquals(3, subtractScalar.get(1, 1));

            IntMatrix multiplyScalar = m.map(x -> x * 3);
            assertEquals(3, multiplyScalar.get(0, 0));
            assertEquals(6, multiplyScalar.get(0, 1));
            assertEquals(9, multiplyScalar.get(1, 0));
            assertEquals(12, multiplyScalar.get(1, 1));

            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 10, 20 }, { 30, 40 } });
            IntMatrix divideScalar = m2.map(x -> x / 10);
            assertEquals(1, divideScalar.get(0, 0));
            assertEquals(2, divideScalar.get(0, 1));
            assertEquals(3, divideScalar.get(1, 0));
            assertEquals(4, divideScalar.get(1, 1));
        }

        @Test
        public void testChainedOperations() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix result = m.map(x -> x * 2).transpose().map(x -> x + 1);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(3, result.get(0, 0)); // (1*2)+1
            assertEquals(7, result.get(0, 1)); // (3*2)+1
            assertEquals(5, result.get(1, 0)); // (2*2)+1
            assertEquals(9, result.get(1, 1)); // (4*2)+1
        }

        @Test
        public void testMapNullMapper() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });

            assertThrows(IllegalArgumentException.class, () -> matrix.map((Throwables.IntUnaryOperator<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> matrix.mapToObj((Throwables.IntFunction<String, RuntimeException>) null, String.class));
        }

        @Test
        public void testNegativeValues() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { -1, -2 }, { -3, -4 } });

            assertEquals(-1, m.get(0, 0));
            assertEquals(-4, m.get(1, 1));

            IntMatrix doubled = m.map(x -> x * 2);
            assertEquals(-2, doubled.get(0, 0));
            assertEquals(-8, doubled.get(1, 1));
        }
    }

    @Nested
    class MapToLongTests {

        @Test
        public void testMapToLong() {
            LongMatrix result = matrix.mapToLong(x -> (long) x * 1000000);
            assertEquals(1000000L, result.get(0, 0));
            assertEquals(5000000L, result.get(1, 1));
        }

        @Test
        public void testMapToLong_Shape2By2_EveryLongValue() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            LongMatrix result = m.mapToLong(x -> (long) x);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(1L, result.get(0, 0));
            assertEquals(2L, result.get(0, 1));
            assertEquals(3L, result.get(1, 0));
            assertEquals(4L, result.get(1, 1));
        }
    }

    @Nested
    class MapToDoubleTests {

        @Test
        public void testMapToDouble() {
            DoubleMatrix result = matrix.mapToDouble(x -> x * 0.1);
            assertEquals(0.1, result.get(0, 0), 0.0001);
            assertEquals(0.5, result.get(1, 1), 0.0001);
        }

        @Test
        public void testMapToDouble_Shape2By2_ConvertsEveryCellToDouble() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            DoubleMatrix result = m.mapToDouble(x -> (double) x);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals(1.0, result.get(0, 0), 0.0);
            assertEquals(2.0, result.get(0, 1), 0.0);
            assertEquals(3.0, result.get(1, 0), 0.0);
            assertEquals(4.0, result.get(1, 1), 0.0);
        }
    }

    @Nested
    class MapToObjTests {

        @Test
        public void testMapToObj() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            Matrix<String> result = m.mapToObj(x -> "val:" + x, String.class);
            assertEquals("val:1", result.get(0, 0));
            assertEquals("val:4", result.get(1, 1));
        }

        @Test
        public void testMapToObj_Shape2By2_EveryStringValue() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            Matrix<String> result = m.mapToObj(x -> String.valueOf(x), String.class);
            assertEquals("1", result.get(0, 0));
            assertEquals("2", result.get(0, 1));
            assertEquals("3", result.get(1, 0));
            assertEquals("4", result.get(1, 1));
        }

        @Test
        @SuppressWarnings("unchecked")
        public void testMapToObjArrayRankBoundaryAndPrimitiveTypeNormalization() {
            // Two matrix dimensions leave room for at most 253 dimensions in each element's type.
            final Object highestRankValue = java.lang.reflect.Array.newInstance(Object.class, new int[253]);
            final Class<Object> highestRankType = (Class<Object>) highestRankValue.getClass();
            final Class<?> excessiveRankType = java.lang.reflect.Array.newInstance(Object.class, new int[254]).getClass();

            for (final IntMatrix source : List.of(IntMatrix.empty(), new IntMatrix(new int[0][], 2), IntMatrix.wrap(new int[2][0]),
                    IntMatrix.wrap(new int[] { 1 }))) {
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

            final IntMatrix source = IntMatrix.wrap(new int[] { 1 });
            final Matrix<Integer> scalars = source.mapToObj(value -> value, int.class);
            assertSame(Integer.class, scalars.elementType());
            assertEquals(1, scalars.get(0, 0).intValue());

            final int[] arrayValue = { 1, 2 };
            final Matrix<int[]> arrays = source.mapToObj(value -> arrayValue, int[].class);
            assertSame(int[].class, arrays.elementType());
            assertSame(arrayValue, arrays.get(0, 0));
        }
    }

    @Nested
    class FillTests {

        @Test
        public void testFillWithValue() {
            IntMatrix m = matrix.copy();
            m.fill(99);
            for (int i = 0; i < m.rowCount(); i++) {
                for (int j = 0; j < m.columnCount(); j++) {
                    assertEquals(99, m.get(i, j));
                }
            }
        }

        @Test
        public void testFillNonSquare() {
            IntMatrix matrix = IntMatrix.wrap(new int[2][3]);
            matrix.fill(7);
            for (int i = 0; i < 2; i++) {
                for (int j = 0; j < 3; j++) {
                    assertEquals(7, matrix.get(i, j));
                }
            }
        }
    }

    @Nested
    class CopyFromTests {

        @Test
        public void testCopyFrom() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 0, 0, 0 }, { 0, 0, 0 }, { 0, 0, 0 } });
            int[][] patch = { { 1, 2 }, { 3, 4 } };
            m.copyFrom(patch);
            assertEquals(1, m.get(0, 0));
            assertEquals(2, m.get(0, 1));
            assertEquals(3, m.get(1, 0));
            assertEquals(4, m.get(1, 1));
            assertEquals(0, m.get(2, 2)); // unchanged
        }

        @Test
        public void testCopyFrom_Shape2By2() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            m.copyFrom(new int[][] { { 10, 20 }, { 30, 40 } });
            assertEquals(10, m.get(0, 0));
            assertEquals(20, m.get(0, 1));
            assertEquals(30, m.get(1, 0));
            assertEquals(40, m.get(1, 1));
        }

        @Test
        public void testCopyFromWithOffset() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            m.copyFrom(1, 1, new int[][] { { 99, 88 } });
            assertEquals(1, m.get(0, 0));
            assertEquals(99, m.get(1, 1));
            assertEquals(88, m.get(1, 2));
        }

        @Test
        public void testCopyFrom_WithOffset_PartialFill() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 } });
            // When source array is larger than destination, only what fits is copied
            m.copyFrom(0, 0, new int[][] { { 9, 8, 7 } });
            assertEquals(9, m.get(0, 0));
            assertEquals(8, m.get(0, 1));
        }

        @Test
        public void testCopyFrom_PartialWidthPreservesTrailingZeros() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 0, 0, 0 }, { 0, 0, 0 } });
            matrix.copyFrom(new int[][] { { 1, 2 }, { 3, 4 } });
            assertEquals(1, matrix.get(0, 0));
            assertEquals(2, matrix.get(0, 1));
            assertEquals(0, matrix.get(0, 2));
            assertEquals(3, matrix.get(1, 0));
            assertEquals(4, matrix.get(1, 1));
            assertEquals(0, matrix.get(1, 2));
        }

        @Test
        public void testCopyFrom_OffsetCopyPreservesSurroundingZeros() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 0, 0, 0 }, { 0, 0, 0 }, { 0, 0, 0 } });
            matrix.copyFrom(1, 1, new int[][] { { 1, 2 }, { 3, 4 } });
            assertEquals(0, matrix.get(0, 0));
            assertEquals(0, matrix.get(0, 1));
            assertEquals(0, matrix.get(0, 2));
            assertEquals(0, matrix.get(1, 0));
            assertEquals(1, matrix.get(1, 1));
            assertEquals(2, matrix.get(1, 2));
            assertEquals(0, matrix.get(2, 0));
            assertEquals(3, matrix.get(2, 1));
            assertEquals(4, matrix.get(2, 2));
        }

        @ParameterizedTest
        @CsvSource({ "-1, 0", "3, 0", "0, -1", "0, 3" })
        public void testCopyFrom_RejectsOffsetsOutsideDestination(final int row, final int column) {
            final var matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.copyFrom(row, column, new int[][] { { 1 } }));
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), matrix);
        }
    }

    @Nested
    class CopyTests {

        @Test
        public void testCopy() {
            IntMatrix copy = matrix.copy();
            assertEquals(matrix.rowCount(), copy.rowCount());
            assertEquals(matrix.columnCount(), copy.columnCount());
            assertEquals(matrix.get(0, 0), copy.get(0, 0));

            // Modify copy shouldn't affect original
            copy.set(0, 0, 99);
            assertEquals(1, matrix.get(0, 0));
            assertEquals(99, copy.get(0, 0));
        }
    }

    @Nested
    class CopyRowsTests {

        @Test
        public void testCopyRows() {
            IntMatrix subset = matrix.copyRows(1, 3);
            assertEquals(2, subset.rowCount());
            assertEquals(3, subset.columnCount());
            assertEquals(4, subset.get(0, 0));
            assertEquals(7, subset.get(1, 0));
            assertEquals(9, subset.get(1, 2));

            assertThrows(IndexOutOfBoundsException.class, () -> matrix.copyRows(-1, 2));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.copyRows(0, 4));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.copyRows(2, 1));
        }

        @Test
        public void testCopyRows_Shape3By2() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            IntMatrix copy = m.copyRows(1, 3);
            assertEquals(2, copy.rowCount());
            assertEquals(2, copy.columnCount());
            assertEquals(3, copy.get(0, 0));
            assertEquals(6, copy.get(1, 1));
        }

        @Test
        public void testCopyRowsEmptyRange_ReturnsEmptyMatrix() {
            // Regression: copyRows(from, from) on a matrix with columns > 0 must not throw.
            IntMatrix empty = matrix.copyRows(0, 0);
            assertEquals(0, empty.rowCount());
            assertEquals(3, empty.columnCount());

            IntMatrix emptyAtEnd = matrix.copyRows(matrix.rowCount(), matrix.rowCount());
            assertEquals(0, emptyAtEnd.rowCount());
            assertEquals(3, emptyAtEnd.columnCount());
        }
    }

    @Nested
    class CopyRegionTests {

        @Test
        public void testCopyRegion() {
            IntMatrix submatrix = matrix.copyRegion(0, 2, 1, 3);
            assertEquals(2, submatrix.rowCount());
            assertEquals(2, submatrix.columnCount());
            assertEquals(2, submatrix.get(0, 0));
            assertEquals(3, submatrix.get(0, 1));
            assertEquals(5, submatrix.get(1, 0));
            assertEquals(6, submatrix.get(1, 1));

            assertThrows(IndexOutOfBoundsException.class, () -> matrix.copyRegion(0, 2, -1, 2));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.copyRegion(0, 2, 0, 4));
        }

        @Test
        public void testCopyRegion_Shape3By3_UpperRightRegion() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            IntMatrix copy = m.copyRegion(1, 2, 1, 3);
            assertEquals(1, copy.rowCount());
            assertEquals(2, copy.columnCount());
            assertEquals(5, copy.get(0, 0));
            assertEquals(6, copy.get(0, 1));
        }

        @Test
        public void testCopyRegion_BottomRightSubmatrix() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            IntMatrix copy = m.copyRegion(1, 3, 1, 3);
            assertEquals(2, copy.rowCount());
            assertEquals(2, copy.columnCount());
            assertEquals(5, copy.get(0, 0));
            assertEquals(9, copy.get(1, 1));
        }

        @Test
        public void testCopyRegion_IndependentOfOriginal() {
            IntMatrix src = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            IntMatrix region = src.copyRegion(0, 2, 1, 3);
            region.set(0, 0, 999);
            assertEquals(2, src.get(0, 1));
            src.set(0, 1, 888);
            assertEquals(999, region.get(0, 0));
        }

        @Test
        public void testCopyRegionEmpty_ReturnsEmptyMatrix() {
            // Regression: copy with an empty range in either dimension must not throw.
            IntMatrix emptyRows = matrix.copyRegion(1, 1, 0, 3);
            assertEquals(0, emptyRows.rowCount());
            assertEquals(3, emptyRows.columnCount());

            IntMatrix emptyCols = matrix.copyRegion(0, 3, 1, 1);
            assertEquals(3, emptyCols.rowCount());
            assertEquals(0, emptyCols.columnCount());

            IntMatrix bothEmpty = matrix.copyRegion(0, 0, 0, 0);
            assertEquals(0, bothEmpty.rowCount());
            assertEquals(0, bothEmpty.columnCount());
        }
    }

    @Nested
    class ResizeTests {

        @Test
        public void testResize() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix extended = matrix.resize(3, 3);
            assertEquals(3, extended.rowCount());
            assertEquals(3, extended.columnCount());
            assertEquals(1, extended.get(0, 0));
            assertEquals(2, extended.get(0, 1));
            assertEquals(0, extended.get(0, 2));
            assertEquals(3, extended.get(1, 0));
            assertEquals(4, extended.get(1, 1));
            assertEquals(0, extended.get(1, 2));
            assertEquals(0, extended.get(2, 0));
            assertEquals(0, extended.get(2, 1));
            assertEquals(0, extended.get(2, 2));
        }

        @Test
        public void testResizeWithFill() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix extended = matrix.resize(3, 4, 9);
            assertEquals(1, extended.get(0, 0));
            assertEquals(2, extended.get(0, 1));
            assertEquals(9, extended.get(0, 2));
            assertEquals(9, extended.get(0, 3));
            assertEquals(3, extended.get(1, 0));
            assertEquals(4, extended.get(1, 1));
            assertEquals(9, extended.get(2, 0));
            assertEquals(9, extended.get(2, 3));

            IntMatrix truncated = matrix.resize(1, 1, 0);
            assertEquals(1, truncated.rowCount());
            assertEquals(1, truncated.columnCount());
            assertEquals(1, truncated.get(0, 0));
        }

        @Test
        public void testResize_Fixture() {
            IntMatrix extended = matrix.resize(5, 5);
            assertEquals(5, extended.rowCount());
            assertEquals(5, extended.columnCount());
            assertEquals(1, extended.get(0, 0));
            assertEquals(0, extended.get(3, 3)); // new cells are 0

            IntMatrix truncated = matrix.resize(2, 2);
            assertEquals(2, truncated.rowCount());
            assertEquals(2, truncated.columnCount());
            assertEquals(1, truncated.get(0, 0));
            assertEquals(5, truncated.get(1, 1));
        }

        @Test
        public void testResizeWithDefaultValue() {
            IntMatrix extended = matrix.resize(4, 4, -1);
            assertEquals(4, extended.rowCount());
            assertEquals(4, extended.columnCount());
            assertEquals(1, extended.get(0, 0));
            assertEquals(-1, extended.get(3, 3));

            assertThrows(IllegalArgumentException.class, () -> matrix.resize(-1, 3, 0));
            assertThrows(IllegalArgumentException.class, () -> matrix.resize(3, -1, 0));
        }

        @Test
        public void testResize_WithDefaultValue_Shape1By2() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 } });
            IntMatrix extended = m.resize(2, 3, 99);
            assertEquals(2, extended.rowCount());
            assertEquals(3, extended.columnCount());
            assertEquals(1, extended.get(0, 0));
            assertEquals(99, extended.get(0, 2));
            assertEquals(99, extended.get(1, 0));
            assertEquals(99, extended.get(1, 1));
        }

        @Test
        public void testResize_Smaller_Shape2By3() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            IntMatrix result = m.resize(1, 2);
            assertEquals(1, result.rowCount());
            assertEquals(2, result.columnCount());
        }

        @Test
        public void testResize_GrowsRowsWhileTrimmingColumns() {
            final var matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertEquals(IntMatrix.wrap(new int[][] { { 1 }, { 3 }, { 9 } }), matrix.resize(3, 1, 9));
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), matrix);
        }
    }

    @Nested
    class PadTests {

        @Test
        public void testPadDirectional() {
            IntMatrix extended = matrix.pad(1, 1, 2, 2);
            assertEquals(5, extended.rowCount()); // 1 + 3 + 1
            assertEquals(7, extended.columnCount()); // 2 + 3 + 2
            assertEquals(1, extended.get(1, 2));
            assertEquals(5, extended.get(2, 3));
            assertEquals(0, extended.get(0, 0));
        }

        @Test
        public void testPadDirectionalWithDefaultValue() {
            IntMatrix extended = matrix.pad(1, 1, 1, 1, -1);
            assertEquals(5, extended.rowCount());
            assertEquals(5, extended.columnCount());
            assertEquals(1, extended.get(1, 1));
            assertEquals(-1, extended.get(0, 0));
            assertEquals(-1, extended.get(4, 4));

            assertThrows(IllegalArgumentException.class, () -> matrix.pad(-1, 1, 1, 1, 0));
        }

        @Test
        public void testPad_SingleCell() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 5 } });
            IntMatrix extended = m.pad(1, 1, 1, 1);
            assertEquals(3, extended.rowCount());
            assertEquals(3, extended.columnCount());
            assertEquals(5, extended.get(1, 1));
            assertEquals(0, extended.get(0, 0));

            IntMatrix withDefault = m.pad(1, 1, 1, 1, 9);
            assertEquals(3, withDefault.rowCount());
            assertEquals(3, withDefault.columnCount());
            assertEquals(5, withDefault.get(1, 1));
            assertEquals(9, withDefault.get(0, 0));
            assertEquals(9, withDefault.get(2, 2));
        }

        @Test
        public void testPad_Shape1By2() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2 } });
            IntMatrix extended = matrix.pad(1, 1, 1, 1);
            assertEquals(3, extended.rowCount());
            assertEquals(4, extended.columnCount());
            assertEquals(0, extended.get(0, 0));
            assertEquals(0, extended.get(0, 3));
            assertEquals(0, extended.get(1, 0));
            assertEquals(1, extended.get(1, 1));
            assertEquals(2, extended.get(1, 2));
            assertEquals(0, extended.get(1, 3));
            assertEquals(0, extended.get(2, 0));
        }

        @Test
        public void testPadWithFill() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2 } });
            IntMatrix padded = matrix.pad(1, 1, 2, 2, 9);
            assertEquals(3, padded.rowCount());
            assertEquals(6, padded.columnCount());
            assertEquals(9, padded.get(0, 0));
            assertEquals(9, padded.get(1, 0));
            assertEquals(9, padded.get(1, 1));
            assertEquals(1, padded.get(1, 2));
            assertEquals(2, padded.get(1, 3));
            assertEquals(9, padded.get(1, 4));
            assertEquals(9, padded.get(2, 5));
        }

        @Test
        public void testPadAsymmetricFill() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 } });
            IntMatrix e = m.pad(1, 1, 2, 1, 9);
            assertEquals(3, e.rowCount());
            assertEquals(5, e.columnCount());
            assertArrayEquals(new int[] { 9, 9, 9, 9, 9 }, e.rowCopy(0));
            assertArrayEquals(new int[] { 9, 9, 1, 2, 9 }, e.rowCopy(1));
            assertArrayEquals(new int[] { 9, 9, 9, 9, 9 }, e.rowCopy(2));
        }

        @Test
        public void testPadRepeatFlattenAndForEach_SubRangeEdgeCase() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix extended = matrix.pad(0, 1, 2, 0, 9);
            IntMatrix repeatedElements = matrix.repeatElements(1, 2);
            IntMatrix repeatedMatrix = matrix.repeatMatrix(2, 1);
            IntList flattened = matrix.flatten();
            List<Integer> visited = new ArrayList<>();

            matrix.forEach(0, 2, 1, 2, visited::add);

            assertEquals(9, extended.get(0, 0));
            assertEquals(9, extended.get(2, 1));
            assertArrayEquals(new int[] { 1, 1, 2, 2, 3, 3, 4, 4 }, repeatedElements.flatten().toArray());
            assertArrayEquals(new int[] { 1, 2, 3, 4, 1, 2, 3, 4 }, repeatedMatrix.flatten().toArray());
            assertArrayEquals(new int[] { 1, 2, 3, 4 }, flattened.toArray());
            assertEquals(List.of(2, 4), visited);
        }

        @Test
        public void testPad_EmptyMatrixWithPaddingFillsFully() {
            IntMatrix empty = IntMatrix.empty();
            IntMatrix padded = empty.pad(1, 1, 1, 1, 9);
            assertEquals(2, padded.rowCount());
            assertEquals(2, padded.columnCount());
            assertArrayEquals(new int[] { 9, 9 }, padded.rowCopy(0));
            assertArrayEquals(new int[] { 9, 9 }, padded.rowCopy(1));
        }

        @Test
        public void testPad_EmptyMatrixColumnOnlyPaddingPreservesZeroByNShape() {
            IntMatrix empty = IntMatrix.empty();
            assertEquals(1, empty.pad(0, 0, 1, 0).columnCount());
            assertEquals(2, empty.pad(0, 0, 0, 2, 9).columnCount());
            assertEquals(0, empty.pad(0, 0, 0, 0).rowCount());
        }

        @Test
        public void testPad_SingleAxisFillPreservesExistingValues() {
            final var matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2, 9 }, { 3, 4, 9 } }), matrix.pad(0, 0, 0, 1, 9));
            assertEquals(IntMatrix.wrap(new int[][] { { 9, 1, 2 }, { 9, 3, 4 } }), matrix.pad(0, 0, 1, 0, 9));
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 9, 9 } }), matrix.pad(0, 1, 0, 0, 9));
            final var copy = matrix.pad(0, 0, 0, 0, 9);
            assertEquals(matrix, copy);
            assertNotSame(matrix, copy);
        }

        @ParameterizedTest
        @CsvSource({ "-1, 0, 0, 0", "0, -1, 0, 0", "0, 0, -1, 0", "0, 0, 0, -1", "2147483647, 0, 0, 0", "0, 0, 0, 2147483647" })
        public void testPad_RejectsNegativeOrOverflowingDimensions(final int top, final int bottom, final int left, final int right) {
            final var matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertThrows(IllegalArgumentException.class, () -> matrix.pad(top, bottom, left, right));
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), matrix);
        }
    }

    @Nested
    class FlipHorizontallyInPlaceTests {

        @Test
        public void testFlipHorizontallyInPlace() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            matrix.flipHorizontallyInPlace();
            assertArrayEquals(new int[] { 3, 2, 1 }, matrix.rowView(0));
            assertArrayEquals(new int[] { 6, 5, 4 }, matrix.rowView(1));
        }
    }

    @Nested
    class FlipHorizontallyTests {

        @Test
        public void testFlipH() {
            IntMatrix flipped = matrix.flipHorizontally();
            assertEquals(3, flipped.get(0, 0));
            assertEquals(2, flipped.get(0, 1));
            assertEquals(1, flipped.get(0, 2));

            assertEquals(1, matrix.get(0, 0));
        }

        @Test
        public void testFlipHorizontally() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            IntMatrix flipped = m.flipHorizontally();
            assertEquals(3, flipped.get(0, 0));
            assertEquals(2, flipped.get(0, 1));
            assertEquals(1, flipped.get(0, 2));
            assertEquals(1, m.get(0, 0));
        }
    }

    @Nested
    class FlipVerticallyTests {

        @Test
        public void testFlipV() {
            IntMatrix flipped = matrix.flipVertically();
            assertEquals(7, flipped.get(0, 0));
            assertEquals(8, flipped.get(0, 1));
            assertEquals(9, flipped.get(0, 2));

            assertEquals(1, matrix.get(0, 0));
        }

        @Test
        public void testFlipVertically_Shape2By2() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix flipped = m.flipVertically();
            assertEquals(3, flipped.get(0, 0));
            assertEquals(1, flipped.get(1, 0));
            assertEquals(1, m.get(0, 0));
        }

        @Test
        public void testFlipVertically() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            IntMatrix flipped = m.flipVertically();
            assertEquals(5, flipped.get(0, 0));
            assertEquals(3, flipped.get(1, 0));
            assertEquals(1, flipped.get(2, 0));
            assertEquals(1, m.get(0, 0));
        }
    }

    @Nested
    class Rotate90Tests {

        @Test
        public void testRotate90() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix rotated = m.rotate90();
            assertEquals(2, rotated.rowCount());
            assertEquals(2, rotated.columnCount());
            assertEquals(3, rotated.get(0, 0));
            assertEquals(1, rotated.get(0, 1));
            assertEquals(4, rotated.get(1, 0));
            assertEquals(2, rotated.get(1, 1));
        }

        @Test
        public void testRotate90NonSquare() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            IntMatrix r = m.rotate90();
            assertEquals(3, r.rowCount());
            assertEquals(2, r.columnCount());
            assertArrayEquals(new int[] { 4, 1 }, r.rowCopy(0));
            assertArrayEquals(new int[] { 5, 2 }, r.rowCopy(1));
            assertArrayEquals(new int[] { 6, 3 }, r.rowCopy(2));
        }
    }

    @Nested
    class Rotate180Tests {

        @Test
        public void testRotate180() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix rotated = m.rotate180();
            assertEquals(2, rotated.rowCount());
            assertEquals(2, rotated.columnCount());
            assertEquals(4, rotated.get(0, 0));
            assertEquals(3, rotated.get(0, 1));
            assertEquals(2, rotated.get(1, 0));
            assertEquals(1, rotated.get(1, 1));
        }

        @Test
        public void testRotate_CompositionEqualsRotate180() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            // 90 + 90 = 180
            assertEquals(m.rotate180(), m.rotate90().rotate90());
            // 90 + 90 + 90 = 270
            assertEquals(m.rotate270(), m.rotate90().rotate90().rotate90());
            // 90 * 4 = identity
            assertEquals(m, m.rotate90().rotate90().rotate90().rotate90());
        }

        @Test
        public void testRotations_Nx0_PreserveMathematicalShape() {
            IntMatrix m = IntMatrix.wrap(new int[3][0]);

            IntMatrix via180 = m.rotate180();
            assertEquals(3, via180.rowCount());
            assertEquals(0, via180.columnCount());

            IntMatrix viaRotate90Twice = m.rotate90().rotate90();
            assertEquals(3, viaRotate90Twice.rowCount());
            assertEquals(0, viaRotate90Twice.columnCount());
        }
    }

    @Nested
    class Rotate270Tests {

        @Test
        public void testRotate270NonSquare() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            IntMatrix r = m.rotate270();
            assertEquals(3, r.rowCount());
            assertEquals(2, r.columnCount());
            assertArrayEquals(new int[] { 3, 6 }, r.rowCopy(0));
            assertArrayEquals(new int[] { 2, 5 }, r.rowCopy(1));
            assertArrayEquals(new int[] { 1, 4 }, r.rowCopy(2));
        }
    }

    @Nested
    class TransposeTests {

        @Test
        public void testTranspose() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            IntMatrix transposed = m.transpose();
            assertEquals(3, transposed.rowCount());
            assertEquals(2, transposed.columnCount());
            assertArrayEquals(new int[] { 1, 4 }, transposed.rowCopy(0));
            assertArrayEquals(new int[] { 2, 5 }, transposed.rowCopy(1));
            assertArrayEquals(new int[] { 3, 6 }, transposed.rowCopy(2));
        }

        @Test
        public void testTranspose_Square() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix transposed = m.transpose();
            assertEquals(2, transposed.rowCount());
            assertEquals(2, transposed.columnCount());
            assertEquals(1, transposed.get(0, 0));
            assertEquals(3, transposed.get(0, 1));
            assertEquals(2, transposed.get(1, 0));
            assertEquals(4, transposed.get(1, 1));
        }

        @Test
        public void testTranspose_InverseProperty() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3, 4 }, { 5, 6, 7, 8 } });
            IntMatrix t = m.transpose();
            assertEquals(4, t.rowCount());
            assertEquals(2, t.columnCount());
            for (int i = 0; i < m.rowCount(); i++) {
                for (int j = 0; j < m.columnCount(); j++) {
                    assertEquals(m.get(i, j), t.get(j, i));
                }
            }
            assertEquals(m, t.transpose());
        }

        @Test
        public void testTranspose_Nx0_PreservesSwappedShape() {
            IntMatrix t = IntMatrix.wrap(new int[3][0]).transpose();
            assertEquals(0, t.rowCount());
            assertEquals(3, t.columnCount());
            assertEquals(IntMatrix.wrap(new int[3][0]), t.transpose());
        }

        @Test
        public void testSingleRowOperations() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3, 4, 5 } });
            assertEquals(1, m.rowCount());
            assertEquals(5, m.columnCount());

            IntMatrix transposed = m.transpose();
            assertEquals(5, transposed.rowCount());
            assertEquals(1, transposed.columnCount());
        }

        @Test
        public void testSingleColumnOperations() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1 }, { 2 }, { 3 } });
            assertEquals(3, m.rowCount());
            assertEquals(1, m.columnCount());

            IntMatrix transposed = m.transpose();
            assertEquals(1, transposed.rowCount());
            assertEquals(3, transposed.columnCount());
        }
    }

    @Nested
    class ReshapeAndPadTests {

        @Test
        public void testReshape_ExpandWithDefaults() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix reshaped = m.reshapeAndPad(3, 3);
            assertEquals(3, reshaped.rowCount());
            assertEquals(3, reshaped.columnCount());
            assertEquals(1, reshaped.get(0, 0));
            assertEquals(2, reshaped.get(0, 1));
            assertEquals(3, reshaped.get(0, 2));
            assertEquals(4, reshaped.get(1, 0));
            assertEquals(0, reshaped.get(1, 1));
            assertEquals(0, reshaped.get(2, 2));
        }

        @Test
        public void testReshape_MultiRowSourceRowMajorOrder() {
            // Reshape exercises the cnt-based branch (a.length > 1).
            IntMatrix src = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            IntMatrix r = src.reshapeAndPad(2, 4);
            assertArrayEquals(new int[] { 1, 2, 3, 4 }, r.rowCopy(0));
            assertArrayEquals(new int[] { 5, 6, 0, 0 }, r.rowCopy(1));
        }

        @Test
        public void testReshape_Empty() {
            IntMatrix empty = IntMatrix.empty();
            IntMatrix reshaped = empty.reshapeAndPad(2, 3);
            assertEquals(2, reshaped.rowCount());
            assertEquals(3, reshaped.columnCount());
        }

        @Test
        public void testReshape_SingleRowSourceMultipleStrides() {
            // Reshape a 1xN matrix into multiple smaller rows; covers the a.length == 1 branch.
            IntMatrix src = IntMatrix.wrap(new int[][] { { 1, 2, 3, 4, 5, 6, 7 } });
            IntMatrix r = src.reshapeAndPad(3, 3);
            assertEquals(3, r.rowCount());
            assertEquals(3, r.columnCount());
            assertArrayEquals(new int[] { 1, 2, 3 }, r.rowCopy(0));
            assertArrayEquals(new int[] { 4, 5, 6 }, r.rowCopy(1));
            assertArrayEquals(new int[] { 7, 0, 0 }, r.rowCopy(2));
        }

        @Test
        public void testReshape_OvershootFillsTrailingRowsWithZeros() {
            IntMatrix src = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            IntMatrix r = src.reshapeAndPad(4, 2);
            assertArrayEquals(new int[] { 1, 2 }, r.rowCopy(0));
            assertArrayEquals(new int[] { 3, 4 }, r.rowCopy(1));
            assertArrayEquals(new int[] { 5, 6 }, r.rowCopy(2));
            assertArrayEquals(new int[] { 0, 0 }, r.rowCopy(3));
        }

        @Test
        public void testReshape_ZeroRowsPreservesLargeColumnDimension() {
            IntMatrix m = IntMatrix.empty().reshapeAndPad(0, 46_341);
            assertEquals(0, m.rowCount());
            assertEquals(46_341, m.columnCount());
        }

        @ParameterizedTest
        @CsvSource({ "-1, 2", "2, -1", "1, 1" })
        public void testReshapeAndPad_RejectsNegativeAndInsufficientShapes(final int rows, final int columns) {
            final var matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertThrows(IllegalArgumentException.class, () -> matrix.reshapeAndPad(rows, columns));
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), matrix);
        }
    }

    @Nested
    class RepeatElementsTests {

        @Test
        public void testRepeatElements() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 } });
            IntMatrix repeated = m.repeatElements(2, 3);
            assertEquals(2, repeated.rowCount());
            assertEquals(6, repeated.columnCount());
            assertArrayEquals(new int[] { 1, 1, 1, 2, 2, 2 }, repeated.rowView(0));
            assertArrayEquals(new int[] { 1, 1, 1, 2, 2, 2 }, repeated.rowView(1));

            assertThrows(IllegalArgumentException.class, () -> m.repeatElements(0, 1));
            assertThrows(IllegalArgumentException.class, () -> m.repeatElements(1, 0));
        }

        @Test
        public void testRepeatElements_Shape2By2() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix result = m.repeatElements(2, 2);
            assertEquals(4, result.rowCount());
            assertEquals(4, result.columnCount());
            assertEquals(1, result.get(0, 0));
            assertEquals(1, result.get(0, 1));
            assertEquals(1, result.get(1, 0));
            assertEquals(1, result.get(1, 1));
            assertEquals(2, result.get(0, 2));
            assertEquals(4, result.get(3, 3));
        }

        @Test
        public void testRepeatElements_UnitRepetitionReturnsIndependentMatrix() {
            final var matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final var result = matrix.repeatElements(1, 1);
            assertEquals(matrix, result);
            assertNotSame(matrix, result);
            result.set(0, 0, 0);
            assertEquals(1, matrix.get(0, 0));
        }

        @ParameterizedTest
        @CsvSource({ "2147483647, 1", "1, 2147483647" })
        public void testRepeatElements_RejectsOverflowBeforeAllocation(final int rows, final int columns) {
            final var matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertThrows(IllegalArgumentException.class, () -> matrix.repeatElements(rows, columns));
        }
    }

    @Nested
    class RepeatMatrixTests {

        @Test
        public void testRepeatMatrix() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix repeated = m.repeatMatrix(2, 3);
            assertEquals(4, repeated.rowCount());
            assertEquals(6, repeated.columnCount());
            assertArrayEquals(new int[] { 1, 2, 1, 2, 1, 2 }, repeated.rowView(0));
            assertArrayEquals(new int[] { 3, 4, 3, 4, 3, 4 }, repeated.rowView(1));
            assertArrayEquals(new int[] { 1, 2, 1, 2, 1, 2 }, repeated.rowView(2));
            assertArrayEquals(new int[] { 3, 4, 3, 4, 3, 4 }, repeated.rowView(3));

            assertThrows(IllegalArgumentException.class, () -> m.repeatMatrix(0, 1));
            assertThrows(IllegalArgumentException.class, () -> m.repeatMatrix(1, 0));
        }

        @Test
        public void testRepeatMatrix_Shape1By2() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 } });
            IntMatrix result = m.repeatMatrix(2, 2);
            assertEquals(2, result.rowCount());
            assertEquals(4, result.columnCount());
            assertEquals(1, result.get(0, 0));
            assertEquals(2, result.get(0, 1));
            assertEquals(1, result.get(0, 2));
            assertEquals(2, result.get(0, 3));
            assertEquals(1, result.get(1, 0));
        }

        @Test
        public void testRepeatMatrix_DegenerateShapesPreserveDimensionsAndValidation() {
            final IntMatrix noRows = new IntMatrix(new int[0][], 2);
            final IntMatrix noColumns = IntMatrix.wrap(new int[][] { {}, {} });

            final IntMatrix repeatedRows = noRows.repeatMatrix(100_000, 3);
            assertEquals(0, repeatedRows.rowCount());
            assertEquals(6, repeatedRows.columnCount());

            final IntMatrix repeatedColumns = noColumns.repeatMatrix(3, 100_000);
            assertEquals(6, repeatedColumns.rowCount());
            assertEquals(0, repeatedColumns.columnCount());
            for (int i = 0; i < repeatedColumns.rowCount(); i++) {
                assertEquals(0, repeatedColumns.rowView(i).length);
            }
            assertSame(IntMatrix.empty(), IntMatrix.empty().repeatMatrix(100_000, 100_000));

            assertThrows(IllegalArgumentException.class, () -> noRows.repeatMatrix(0, 1));
            assertThrows(IllegalArgumentException.class, () -> noColumns.repeatMatrix(1, -1));
            assertThrows(IllegalArgumentException.class, () -> noRows.repeatMatrix(1, Integer.MAX_VALUE));
            assertThrows(IllegalArgumentException.class, () -> noColumns.repeatMatrix(Integer.MAX_VALUE, 1));
        }

        @Test
        public void testRepeatMatrix_UnitRepetitionReturnsIndependentMatrix() {
            final var matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final var result = matrix.repeatMatrix(1, 1);
            assertEquals(matrix, result);
            assertNotSame(matrix, result);
            result.set(0, 0, 0);
            assertEquals(1, matrix.get(0, 0));
        }

        @ParameterizedTest
        @CsvSource({ "2147483647, 1", "1, 2147483647" })
        public void testRepeatMatrix_RejectsOverflowBeforeAllocation(final int rows, final int columns) {
            final var matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertThrows(IllegalArgumentException.class, () -> matrix.repeatMatrix(rows, columns));
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), matrix);
        }
    }

    @Nested
    class FlattenTests {

        @Test
        public void testFlatten() {
            IntList flat = matrix.flatten();
            assertEquals(9, flat.size());
            for (int i = 0; i < 9; i++) {
                assertEquals(i + 1, flat.get(i));
            }
        }

        @Test
        public void testFlatten_Shape2By3_ArrayValues() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            IntList flat = m.flatten();
            assertEquals(6, flat.size());
            assertArrayEquals(new int[] { 1, 2, 3, 4, 5, 6 }, flat.toArray());
        }

        @Test
        public void testFlatten_Shape2By2() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntList flattened = m.flatten();
            assertEquals(IntList.of(1, 2, 3, 4), flattened);
        }

        @Test
        public void testFlatten_Empty() {
            IntMatrix empty = IntMatrix.empty();
            IntList flat = empty.flatten();
            assertTrue(flat.isEmpty());
        }
    }

    @Nested
    class MutateViaFlatArrayTests {

        @Test
        public void testFlatOp() {
            List<Integer> sums = new ArrayList<>();
            matrix.mutateViaFlatArray(row -> {
                int sum = 0;
                for (int val : row) {
                    sum += val;
                }
                sums.add(sum);
            });
            assertEquals(1, sums.size());
            assertEquals(45, sums.get(0).intValue());
        }

        @Test
        public void testMutateViaFlatArrayWithMultipleRows() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            List<Integer> maxValues = new ArrayList<>();

            m.mutateViaFlatArray(flatArray -> {
                int max = Integer.MIN_VALUE;
                for (int val : flatArray) {
                    if (val > max) {
                        max = val;
                    }
                }
                maxValues.add(max);
            });

            assertEquals(1, maxValues.size());
            assertEquals(6, maxValues.get(0).intValue());
        }

        @Test
        public void testMutateViaFlatArray_Shape2By2() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final int[] count = { 0 };
            m.mutateViaFlatArray(row -> count[0] += row.length);
            assertEquals(4, count[0]);
        }

        @Test
        public void testMutateViaFlatArray_Shape2By2_CallbackSumsFlatValues() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final int[] sum = { 0 };
            m.mutateViaFlatArray(row -> {
                for (int val : row) {
                    sum[0] += val;
                }
            });
            assertEquals(10, sum[0]);
        }

        @Test
        public void testMutateViaFlatArray_SortsAllCellsInRowOrder() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 5, 3 }, { 4, 1 } });
            matrix.mutateViaFlatArray(arr -> java.util.Arrays.sort(arr));
            assertEquals(1, matrix.get(0, 0));
            assertEquals(3, matrix.get(0, 1));
            assertEquals(4, matrix.get(1, 0));
            assertEquals(5, matrix.get(1, 1));
        }
    }

    @Nested
    class StackVerticallyTests {

        @Test
        public void testStackVertically_Shape2By3() {
            final IntMatrix top = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final IntMatrix bottom = IntMatrix.wrap(new int[][] { { 7, 8, 9 }, { 10, 11, 12 } });
            final IntMatrix stacked = top.stackVertically(bottom);
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 }, { 10, 11, 12 } }), stacked);
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } }), top);
            assertEquals(IntMatrix.wrap(new int[][] { { 7, 8, 9 }, { 10, 11, 12 } }), bottom);
        }

        @Test
        public void testStackVertically_Shape2By2() {
            final IntMatrix top = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final IntMatrix bottom = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            final IntMatrix stacked = top.stackVertically(bottom);
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 }, { 7, 8 } }), stacked);
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), top);
            assertEquals(IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } }), bottom);
        }

        @Test
        public void testStackVertically_Shape1By2() {
            final IntMatrix top = IntMatrix.wrap(new int[][] { { 1, 2 } });
            final IntMatrix bottom = IntMatrix.wrap(new int[][] { { 3, 4 } });
            final IntMatrix stacked = top.stackVertically(bottom);
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), stacked);
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2 } }), top);
            assertEquals(IntMatrix.wrap(new int[][] { { 3, 4 } }), bottom);
        }

        @Test
        public void testStackVertically_DifferentColumnCounts() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 1, 2, 3 } });
            assertThrows(IllegalArgumentException.class, () -> m1.stackVertically(m2));
            assertThrows(IllegalArgumentException.class, () -> m1.stackVertically(IntMatrix.wrap(new int[][] { { 3 } })));
        }

        @Test
        public void testIntMatrixBinaryOpsRejectNullMatrix() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1 } });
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
        public void testStackHorizontally_Shape2By2() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix stacked = m1.stackHorizontally(m2);

            assertEquals(2, stacked.rowCount());
            assertEquals(4, stacked.columnCount());
            assertArrayEquals(new int[] { 1, 2, 5, 6 }, stacked.rowView(0));
            assertArrayEquals(new int[] { 3, 4, 7, 8 }, stacked.rowView(1));
        }

        @Test
        public void testStackHorizontally_Shape2By1() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1 }, { 3 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 2 }, { 4 } });
            IntMatrix stacked = m1.stackHorizontally(m2);
            assertEquals(2, stacked.rowCount());
            assertEquals(2, stacked.columnCount());
            assertEquals(1, stacked.get(0, 0));
            assertEquals(2, stacked.get(0, 1));
            assertEquals(3, stacked.get(1, 0));
            assertEquals(4, stacked.get(1, 1));
        }

        @Test
        public void testStackHorizontally_PreservesEveryAppendedColumn() {
            IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            IntMatrix b = IntMatrix.wrap(new int[][] { { 7, 8, 9 }, { 10, 11, 12 } });
            IntMatrix c = a.stackHorizontally(b);
            assertEquals(2, c.rowCount());
            assertEquals(6, c.columnCount());
            assertArrayEquals(new int[] { 1, 2, 3, 7, 8, 9 }, c.rowView(0));
            assertArrayEquals(new int[] { 4, 5, 6, 10, 11, 12 }, c.rowView(1));
        }

        @Test
        public void testStackHorizontally_DifferentRowCounts() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 } });
            assertThrows(IllegalArgumentException.class, () -> m1.stackHorizontally(m2));
            assertThrows(IllegalArgumentException.class, () -> m2.stackHorizontally(m1));
        }

        @Test
        public void testStackHorizontally_RejectsLogicalWidthOverflowWithoutAllocation() {
            final var huge = IntMatrix.wrap(new int[0][0]).resize(0, Integer.MAX_VALUE);
            final var extra = IntMatrix.wrap(new int[0][0]).resize(0, 1);
            assertThrows(IllegalArgumentException.class, () -> huge.stackHorizontally(extra));
            assertEquals(Integer.MAX_VALUE, huge.columnCount());
        }
    }

    @Nested
    class AddTests {

        @Test
        public void testAdd() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix sum = m1.add(m2);

            assertEquals(6, sum.get(0, 0));
            assertEquals(8, sum.get(0, 1));
            assertEquals(10, sum.get(1, 0));
            assertEquals(12, sum.get(1, 1));
        }

        @Test
        public void testLargeMatrixArithmetic() {
            int[][] arr1 = new int[10][10];
            int[][] arr2 = new int[10][10];

            for (int i = 0; i < 10; i++) {
                for (int j = 0; j < 10; j++) {
                    arr1[i][j] = i * 10 + j + 1;
                    arr2[i][j] = (i * 10 + j + 1) * 2;
                }
            }

            IntMatrix large1 = IntMatrix.wrap(arr1);
            IntMatrix large2 = IntMatrix.wrap(arr2);

            IntMatrix largeSum = large1.add(large2);
            assertEquals(3, largeSum.get(0, 0)); // 1 + 2 = 3
            assertEquals(300, largeSum.get(9, 9)); // 100 + 200 = 300

            long totalSum = largeSum.rowMajorStream().asLongStream().sum();
            assertEquals(15150, totalSum);
        }

        @Test
        public void testAdd_DifferentDimensions() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertThrows(IllegalArgumentException.class, () -> m1.add(IntMatrix.wrap(new int[][] { { 1, 2, 3 } })));
            assertThrows(IllegalArgumentException.class,
                    () -> IntMatrix.wrap(new int[][] { { 1, 2 } }).add(IntMatrix.wrap(new int[][] { { 3, 4 }, { 5, 6 } })));
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(new int[][] { { 1, 2 } }).add(IntMatrix.wrap(new int[][] { { 3 } })));
        }

        @Test
        public void testArithmeticEdgeCases() {
            IntMatrix zeros = IntMatrix.wrap(new int[][] { { 0, 0 }, { 0, 0 } });
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });

            assertEquals(m, m.add(zeros));
            assertEquals(m, m.subtract(zeros));
            assertEquals(zeros, m.matrixMultiply(zeros));

            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            assertEquals(m1.add(m2), m2.add(m1));

            IntMatrix diff1 = m1.subtract(m2);
            IntMatrix diff2 = m2.subtract(m1);
            assertEquals(diff1.get(0, 0), -diff2.get(0, 0));
            assertEquals(diff1.get(1, 1), -diff2.get(1, 1));
        }

        @ParameterizedTest
        @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
        public void testAdd_ExplicitModesPreserveBothOperands(final ParallelMode mode) {
            Matrices.runWithParallelMode(mode, () -> {
                final var left = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
                final var right = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
                assertEquals(IntMatrix.wrap(new int[][] { { 2, 4, 6 }, { 8, 10, 12 } }), left.add(right));
                assertEquals(IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } }), left);
                assertEquals(IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } }), right);
            });
        }

        @Test
        public void testIntegerOverflow() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { Integer.MAX_VALUE, 1 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 1, Integer.MAX_VALUE } });

            IntMatrix sum = m1.add(m2);
            assertTrue(sum.get(0, 0) < 0);

            IntMatrix extremes = IntMatrix.wrap(new int[][] { { Integer.MAX_VALUE, Integer.MIN_VALUE } });
            assertEquals(Integer.MAX_VALUE, extremes.get(0, 0));
            assertEquals(Integer.MIN_VALUE, extremes.get(0, 1));
        }
    }

    @Nested
    class AddWidenedTests {

        @Test
        public void testExactAndWidenedArithmetic() {
            IntMatrix max = IntMatrix.wrap(new int[][] { { Integer.MAX_VALUE } });
            IntMatrix one = IntMatrix.wrap(new int[][] { { 1 } });
            assertEquals(2_147_483_648L, max.addWidened(one).get(0, 0));
            assertThrows(ArithmeticException.class, () -> max.addExact(one));

            IntMatrix min = IntMatrix.wrap(new int[][] { { Integer.MIN_VALUE } });
            assertEquals(-2_147_483_649L, min.subtractWidened(one).get(0, 0));
            assertThrows(ArithmeticException.class, () -> min.subtractExact(one));
            assertEquals(IntMatrix.wrap(new int[][] { { 2 } }), one.addExact(one));

            IntMatrix fiftyThousand = IntMatrix.wrap(new int[][] { { 50_000 } });
            assertEquals(2_500_000_000L, fiftyThousand.matrixMultiplyWidened(fiftyThousand).get(0, 0));
            assertThrows(ArithmeticException.class, () -> fiftyThousand.matrixMultiplyExact(fiftyThousand));

            IntMatrix threeMax = IntMatrix.wrap(new int[][] { { Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE } });
            IntMatrix maxColumn = IntMatrix.wrap(new int[][] { { Integer.MAX_VALUE }, { Integer.MAX_VALUE }, { Integer.MAX_VALUE } });
            assertThrows(ArithmeticException.class, () -> threeMax.matrixMultiplyWidenedExact(maxColumn));
        }
    }

    @Nested
    class AddExactTests {

        @ParameterizedTest
        @ValueSource(ints = { 1, 2, 147 })
        public void testAddExactAndSubtractExact_KeepMessageInHotCode(final int columnCount) {
            final IntMatrix max = rowWithLast(columnCount, Integer.MAX_VALUE);
            final IntMatrix min = rowWithLast(columnCount, Integer.MIN_VALUE);
            final IntMatrix one = rowWithLast(columnCount, 1);

            assertMessageStaysWhenHot("integer overflow", () -> max.addExact(one));
            assertMessageStaysWhenHot("integer overflow", () -> min.subtractExact(one));
        }

        /** Checks every pair of boundary values, at the first cell and at a later one, against the exact result. */
        @Test
        public void testAddExactAndSubtractExact_AcceptExactlyTheIntRange() {
            final int[] values = { Integer.MIN_VALUE, Integer.MIN_VALUE + 1, -1, 0, 1, Integer.MAX_VALUE - 1, Integer.MAX_VALUE };

            for (final int x : values) {
                for (final int y : values) {
                    for (final int columnCount : new int[] { 1, 2, 16, 17, 18, 40 }) {
                        final IntMatrix left = rowWithLast(columnCount, x);
                        final IntMatrix right = rowWithLast(columnCount, y);

                        for (final ParallelMode mode : EXPLICIT_MODES) {
                            assertExactElementwiseCell((long) x + y, columnCount, mode, IntMatrix::addExact, left, right);
                            assertExactElementwiseCell((long) x - y, columnCount, mode, IntMatrix::subtractExact, left, right);
                        }
                    }
                }
            }
        }

        @Test
        public void testAddExactAndSubtractExact_FindSingleOverflowOnEitherSideOfChunkBoundary() {
            final int columnCount = 2 * ELEMENTWISE_CHUNK + 3;
            final int[] columns = { 0, 1, ELEMENTWISE_CHUNK - 1, ELEMENTWISE_CHUNK, ELEMENTWISE_CHUNK + 1, 2 * ELEMENTWISE_CHUNK, 2 * ELEMENTWISE_CHUNK + 1,
                    columnCount - 1 };

            for (final int column : columns) {
                final int[][] left = new int[2][columnCount];
                final int[][] right = new int[2][columnCount];
                right[1][column] = 1;

                for (final ParallelMode mode : EXPLICIT_MODES) {
                    left[1][column] = Integer.MAX_VALUE;
                    assertThrows(ArithmeticException.class, () -> under(mode, () -> IntMatrix.wrap(left).addExact(IntMatrix.wrap(right))));
                    assertEquals(Integer.MAX_VALUE - 1, under(mode, () -> IntMatrix.wrap(left).subtractExact(IntMatrix.wrap(right))).get(1, column));

                    left[1][column] = Integer.MIN_VALUE;
                    assertThrows(ArithmeticException.class, () -> under(mode, () -> IntMatrix.wrap(left).subtractExact(IntMatrix.wrap(right))));
                    assertEquals(Integer.MIN_VALUE + 1, under(mode, () -> IntMatrix.wrap(left).addExact(IntMatrix.wrap(right))).get(1, column));
                }
            }
        }

        @Test
        public void testAddExact_SequentialMultiRowValidAndLaterRowOverflow() {
            final IntMatrix addSeqA = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            final IntMatrix addSeqB = IntMatrix.wrap(new int[][] { { 10, 20, 30 }, { 40, 50, 60 }, { 70, 80, 90 } });
            assertEquals(IntMatrix.wrap(new int[][] { { 11, 22, 33 }, { 44, 55, 66 }, { 77, 88, 99 } }),
                    under(ParallelMode.FORCE_OFF, () -> addSeqA.addExact(addSeqB)));
            final IntMatrix addSeqOverflow = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, Integer.MAX_VALUE, 6 }, { 7, 8, 9 } });
            assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_OFF, () -> addSeqOverflow.addExact(addSeqB)));
        }
    }

    @Nested
    class SubtractTests {

        @Test
        public void testSubtract() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix diff = m1.subtract(m2);

            assertEquals(4, diff.get(0, 0));
            assertEquals(4, diff.get(0, 1));
            assertEquals(4, diff.get(1, 0));
            assertEquals(4, diff.get(1, 1));
        }

        @Test
        public void testSubtract_DifferentDimensions() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            assertThrows(IllegalArgumentException.class, () -> m1.subtract(IntMatrix.wrap(new int[][] { { 1, 2, 3 } })));
            assertThrows(IllegalArgumentException.class,
                    () -> IntMatrix.wrap(new int[][] { { 1, 2 } }).subtract(IntMatrix.wrap(new int[][] { { 3, 4 }, { 5, 6 } })));
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(new int[][] { { 1, 2 } }).subtract(IntMatrix.wrap(new int[][] { { 3 } })));
        }

        @ParameterizedTest
        @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
        public void testSubtract_ExplicitModesPreserveBothOperands(final ParallelMode mode) {
            Matrices.runWithParallelMode(mode, () -> {
                final var left = IntMatrix.wrap(new int[][] { { 7, 8, 9 }, { 10, 11, 12 } });
                final var right = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
                assertEquals(IntMatrix.wrap(new int[][] { { 6, 6, 6 }, { 6, 6, 6 } }), left.subtract(right));
                assertEquals(IntMatrix.wrap(new int[][] { { 7, 8, 9 }, { 10, 11, 12 } }), left);
                assertEquals(IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } }), right);
            });
        }
    }

    @Nested
    class SubtractExactTests {

        @Test
        public void testSubtractExact_ValidRectangularOperandsPreserveValues() {
            final var left = IntMatrix.wrap(new int[][] { { 7, 8, 9 }, { 10, 11, 12 } });
            final var right = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertEquals(IntMatrix.wrap(new int[][] { { 6, 6, 6 }, { 6, 6, 6 } }), left.subtractExact(right));
            assertEquals(IntMatrix.wrap(new int[][] { { 7, 8, 9 }, { 10, 11, 12 } }), left);
        }
    }

    @Nested
    class MatrixMultiplyTests {

        @Test
        public void testMultiply() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix product = m1.matrixMultiply(m2);

            assertArrayEquals(new int[] { 19, 22 }, product.rowCopy(0));
            assertArrayEquals(new int[] { 43, 50 }, product.rowCopy(1));
        }

        @Test
        public void testMatrixMultiply_RectangularMatrices() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2, 3 } }); // 1x3
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 4 }, { 5 }, { 6 } }); // 3x1
            IntMatrix product = m1.matrixMultiply(m2);

            assertEquals(1, product.rowCount());
            assertEquals(1, product.columnCount());
            assertEquals(32, product.get(0, 0));
        }

        @Test
        public void testMatrixMultiply_MathematicalCorrectness() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 2, 3 }, { 4, 5 } });
            IntMatrix id = IntMatrix.wrap(new int[][] { { 1, 0 }, { 0, 1 } });
            assertEquals(m, m.matrixMultiply(id));
            assertEquals(m, id.matrixMultiply(m));

            // Non-square shapes: 2x3 * 3x4 -> 2x4
            IntMatrix a = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            IntMatrix b = IntMatrix.wrap(new int[][] { { 1, 0, 1, 1 }, { 0, 1, 1, 1 }, { 1, 1, 0, 1 } });
            IntMatrix product = a.matrixMultiply(b);
            assertEquals(2, product.rowCount());
            assertEquals(4, product.columnCount());
            assertArrayEquals(new int[] { 4, 5, 3, 6 }, product.rowCopy(0));
            assertArrayEquals(new int[] { 10, 11, 9, 15 }, product.rowCopy(1));
        }

        @ParameterizedTest
        @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
        public void testMatrixMultiply_ExplicitModesComputeRectangularProduct(final ParallelMode mode) {
            Matrices.runWithParallelMode(mode, () -> {
                final var left = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
                final var right = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
                assertEquals(IntMatrix.wrap(new int[][] { { 9, 12, 15 }, { 19, 26, 33 }, { 29, 40, 51 } }), left.matrixMultiply(right));
                assertEquals(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } }), left);
                assertEquals(IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } }), right);
            });
        }

        @Test
        public void testMatrixMultiply_EmptyProductPreservesShape() {
            IntMatrix product = IntMatrix.empty().matrixMultiply(IntMatrix.empty());
            assertTrue(product.isEmpty());
            assertEquals(0, product.columnCount());
        }

        @Test
        public void testMatrixMultiplyWithOverflow() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { Integer.MAX_VALUE / 2 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 3 } });
            IntMatrix product = m1.matrixMultiply(m2);

            assertTrue(product.get(0, 0) != (Integer.MAX_VALUE / 2) * 3L);
        }

        @Test
        public void testMatrixMultiply_IncompatibleDimensions() {
            assertThrows(IllegalArgumentException.class,
                    () -> IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }).matrixMultiply(IntMatrix.wrap(new int[][] { { 1, 2, 3 } })));
            assertThrows(IllegalArgumentException.class,
                    () -> IntMatrix.wrap(new int[][] { { 1, 2, 3 } }).matrixMultiply(IntMatrix.wrap(new int[][] { { 1, 2 } })));
        }

        @Test
        public void testMatrixMultiply_PackageExampleWrapSharesCopyOfOwnsAndProductValues() {
            final int[][] source = { { 1, 2, 3 }, { 4, 5, 6 } };

            final IntMatrix wrapped = IntMatrix.wrap(source);
            final IntMatrix owned = IntMatrix.copyOf(source);
            source[0][0] = 10;

            assertEquals(10, wrapped.get(0, 0));
            assertEquals(1, owned.get(0, 0));

            final IntMatrix right = IntMatrix.wrap(new int[][] { { 7, 8 }, { 9, 10 }, { 11, 12 } });
            final IntMatrix product = owned.matrixMultiply(right);

            assertEquals(2, product.rowCount());
            assertEquals(2, product.columnCount());
            assertArrayEquals(new int[][] { { 58, 64 }, { 139, 154 } }, product.unsafeBackingArray());
            assertEquals("[[58, 64], [139, 154]]", product.toString());
        }

        @Test
        public void testMatrixMultiply_PackedVectorPastChunkBoundaryAcrossPlainWidenedAndExact() {
            final int inner = 70_000;
            final int[][] iLeft = new int[3][inner];
            final int[][] iRight = new int[inner][1];
            final Random rnd = new Random(53);
            final long[] expectedWidened = new long[3];
            for (int k = 0; k < inner; k++) {
                final int rv = rnd.nextInt(41) - 20;
                iRight[k][0] = rv;
                for (int i = 0; i < 3; i++) {
                    final int lv = rnd.nextInt(41) - 20;
                    iLeft[i][k] = lv;
                    expectedWidened[i] += (long) lv * rv;
                }
            }
            final IntMatrix il = IntMatrix.wrap(iLeft);
            final IntMatrix ir = IntMatrix.wrap(iRight);
            for (final ParallelMode mode : EXPLICIT_MODES) {
                final IntMatrix prod = under(mode, () -> il.matrixMultiply(ir));
                final LongMatrix wideProd = under(mode, () -> il.matrixMultiplyWidened(ir));
                final IntMatrix exactProd = under(mode, () -> il.matrixMultiplyExact(ir));
                final LongMatrix wideExactProd = under(mode, () -> il.matrixMultiplyWidenedExact(ir));
                for (int i = 0; i < 3; i++) {
                    assertEquals((int) expectedWidened[i], prod.get(i, 0));
                    assertEquals(expectedWidened[i], wideProd.get(i, 0));
                    assertEquals((int) expectedWidened[i], exactProd.get(i, 0));
                    assertEquals(expectedWidened[i], wideExactProd.get(i, 0));
                }
            }
        }

        @Test
        public void testMatrixMultiply_DirectTiledParallelFallbackAndHeapGuardedParallelTiledDispatch() {
            // Direct small-heap test of IntMatrix.multiplyTiled & multiplyWidenedTiled (< 500 KiB on any CPU count).
            final int directM = 70;
            final int directK = 140;
            final int directN = 300;
            final int[][] dLeft = new int[directM][directK];
            final int[][] dRight = new int[directK][directN];
            final Random dRng = new Random(91);
            for (int i = 0; i < directM; i++) {
                if (i % 9 == 0) {
                    continue; // zero row
                }
                for (int k = 0; k < directK; k++) {
                    dLeft[i][k] = (k % 5 == 0) ? 0 : dRng.nextInt(200) - 100;
                }
            }
            for (int k = 0; k < directK; k++) {
                for (int j = 0; j < directN; j++) {
                    dRight[k][j] = dRng.nextInt(200) - 100;
                }
            }
            final int[][] directTiledInt = IntMatrix.newRows(directM, directN);
            final long[][] directTiledLong = LongMatrix.newRows(directM, directN);
            IntMatrix.multiplyTiled(dLeft, dRight, directTiledInt, 0, directM, 0, directN, directK);
            IntMatrix.multiplyWidenedTiled(dLeft, dRight, directTiledLong, 0, directM, 0, directN, directK);
            final IntMatrix refDirectInt = under(ParallelMode.FORCE_OFF, () -> IntMatrix.wrap(dLeft).matrixMultiply(IntMatrix.wrap(dRight)));
            final LongMatrix refDirectLong = under(ParallelMode.FORCE_OFF, () -> IntMatrix.wrap(dLeft).matrixMultiplyWidened(IntMatrix.wrap(dRight)));
            assertEquals(refDirectInt, IntMatrix.wrap(directTiledInt));
            assertEquals(refDirectLong, LongMatrix.wrap(directTiledLong));

            // Parallel fallback branch: blockRows >= 32 && !shouldTileMatrixMultiply(...).
            final int tiledRows = 32 * Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT;
            final int[][] tallTinyLeft = new int[tiledRows][4];
            final int[][] tinyRight = { { 1, 2, 3, 4 }, { 5, 6, 7, 8 }, { 9, 10, 11, 12 }, { 13, 14, 15, 16 } };
            for (int i = 0; i < tiledRows; i++) {
                tallTinyLeft[i][0] = i % 7;
                tallTinyLeft[i][3] = 1;
            }
            final IntMatrix tallTinyL = IntMatrix.wrap(tallTinyLeft);
            final IntMatrix tinyR = IntMatrix.wrap(tinyRight);
            final IntMatrix fallbackIntProd = under(ParallelMode.FORCE_ON, () -> tallTinyL.matrixMultiply(tinyR));
            final LongMatrix fallbackWideProd = under(ParallelMode.FORCE_ON, () -> tallTinyL.matrixMultiplyWidened(tinyR));
            assertEquals((0 % 7) * 1 + 13, fallbackIntProd.get(0, 0));
            assertEquals(((tiledRows - 1) % 7) * 4L + 16L, fallbackWideProd.get(tiledRows - 1, 3));

            // End-to-end parallel tiled dispatch (blockRows >= 32 && right >= 8 MiB), gated on available heap.
            final int tiledInner = 2048;
            final int tiledCols = 1024;
            final long requiredIntHeap = ((long) tiledRows * tiledInner * Integer.BYTES) + ((long) tiledInner * tiledCols * Integer.BYTES)
                    + ((long) tiledRows * tiledCols * Long.BYTES);
            if (Runtime.getRuntime().maxMemory() >= requiredIntHeap * 3L) {
                final int[][] sparseIntLeft = new int[tiledRows][tiledInner];
                final int[][] intRightData = new int[tiledInner][tiledCols];
                for (int j = 0; j < tiledCols; j++) {
                    intRightData[0][j] = j + 1;
                    intRightData[100][j] = (j % 7) - 3;
                    intRightData[tiledInner - 1][j] = 100_000 + j;
                }
                for (int i = 0; i < tiledRows; i++) {
                    sparseIntLeft[i][0] = (i % 5) + 1;
                    sparseIntLeft[i][100] = -2;
                    sparseIntLeft[i][tiledInner - 1] = 3;
                }
                final IntMatrix tiledIntL = IntMatrix.wrap(sparseIntLeft);
                final IntMatrix tiledIntR = IntMatrix.wrap(intRightData);

                IntMatrix tiledIntProd = under(ParallelMode.FORCE_ON, () -> tiledIntL.matrixMultiply(tiledIntR));
                for (final int i : new int[] { 0, 31, 32, tiledRows / 2, tiledRows - 1 }) {
                    for (final int j : new int[] { 0, 127, 128, tiledCols - 1 }) {
                        final long expected = (long) sparseIntLeft[i][0] * intRightData[0][j] + (long) sparseIntLeft[i][100] * intRightData[100][j]
                                + (long) sparseIntLeft[i][tiledInner - 1] * intRightData[tiledInner - 1][j];
                        assertEquals((int) expected, tiledIntProd.get(i, j));
                    }
                }
                tiledIntProd = null;

                final LongMatrix tiledIntWideProd = under(ParallelMode.FORCE_ON, () -> tiledIntL.matrixMultiplyWidened(tiledIntR));
                for (final int i : new int[] { 0, 31, 32, tiledRows / 2, tiledRows - 1 }) {
                    for (final int j : new int[] { 0, 127, 128, tiledCols - 1 }) {
                        final long expected = (long) sparseIntLeft[i][0] * intRightData[0][j] + (long) sparseIntLeft[i][100] * intRightData[100][j]
                                + (long) sparseIntLeft[i][tiledInner - 1] * intRightData[tiledInner - 1][j];
                        assertEquals(expected, tiledIntWideProd.get(i, j));
                    }
                }
            }
        }
    }

    @Nested
    class MatrixMultiplyWidenedTests {

        @Test
        public void testMatrixMultiplyWidened_TwoMinValueTerms_WrapsLong() {
            // Documented: every single int*int product fits in a long, but two terms already overflow it.
            final IntMatrix mins = IntMatrix.wrap(new int[][] { { Integer.MIN_VALUE, Integer.MIN_VALUE } });
            final IntMatrix minsColumn = mins.transpose();

            assertEquals(Long.MIN_VALUE, mins.matrixMultiplyWidened(minsColumn).get(0, 0));
            assertThrows(ArithmeticException.class, () -> mins.matrixMultiplyWidenedExact(minsColumn));
            assertThrows(ArithmeticException.class, () -> mins.matrixMultiplyExact(minsColumn));

            // A single extreme product is representable in long (2^62) but not in int.
            final IntMatrix min = IntMatrix.wrap(new int[][] { { Integer.MIN_VALUE } });
            assertEquals(1L << 62, min.matrixMultiplyWidened(min).get(0, 0));
            assertEquals(1L << 62, min.matrixMultiplyWidenedExact(min).get(0, 0));
            assertThrows(ArithmeticException.class, () -> min.matrixMultiplyExact(min));
        }

        @Test
        public void testMatrixMultiplyWidened_RejectsIncompatibleInnerDimensions() {
            final var left = IntMatrix.wrap(new int[][] { { 1, 2 } });
            final var right = IntMatrix.wrap(new int[][] { { 3, 4 } });
            assertThrows(IllegalArgumentException.class, () -> left.matrixMultiplyWidened(right));
        }
    }

    @Nested
    class MatrixMultiplyWidenedExactTests {

        @Test
        public void testExactIntMultiplicationMatchesTheCheckedWidenedProductForRandomRectangularShapes() {
            final Random random = new Random(20261011L);
            int exactProducts = 0;
            int narrowingFailures = 0;
            int longOverflows = 0;

            for (int iteration = 0; iteration < 500; iteration++) {
                final int rows = 1 + random.nextInt(5);
                final int inner = 1 + random.nextInt(5);
                final int columns = 1 + random.nextInt(5);
                // Small values always fit; full-range values exercise both narrowing and long overflow.
                final boolean fullRange = iteration % 2 == 0;
                final int[][] leftCells = new int[rows][inner];
                final int[][] rightCells = new int[inner][columns];

                for (final int[] row : leftCells) {
                    for (int j = 0; j < inner; j++) {
                        row[j] = fullRange ? random.nextInt() : random.nextInt(2_001) - 1_000;
                    }
                }

                for (final int[] row : rightCells) {
                    for (int j = 0; j < columns; j++) {
                        row[j] = fullRange ? random.nextInt() : random.nextInt(2_001) - 1_000;
                    }
                }

                final IntMatrix left = IntMatrix.wrap(leftCells);
                final IntMatrix right = IntMatrix.wrap(rightCells);
                final LongMatrix widened;

                try {
                    widened = left.matrixMultiplyWidenedExact(right);
                } catch (final ArithmeticException longOverflow) {
                    // Long overflow must win over any int narrowing failure. Both messages come from explicit throws
                    // (not a Math.addExact intrinsic), so HotSpot cannot drop them in this hot loop.
                    assertEquals("long overflow", longOverflow.getMessage());
                    assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right)).getMessage());
                    longOverflows++;
                    continue;
                }

                final int[][] expected = new int[rows][columns];
                boolean fits = true;

                for (int i = 0; i < rows; i++) {
                    for (int j = 0; j < columns; j++) {
                        final long value = widened.get(i, j);
                        fits &= value == (int) value;
                        expected[i][j] = (int) value;
                    }
                }

                if (fits) {
                    assertEquals(IntMatrix.wrap(expected), left.matrixMultiplyExact(right));
                    exactProducts++;
                } else {
                    assertEquals("integer overflow", assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right)).getMessage());
                    narrowingFailures++;
                }
            }

            // The seed must keep every outcome covered.
            assertTrue(exactProducts > 0 && narrowingFailures > 0 && longOverflows > 0,
                    exactProducts + " exact, " + narrowingFailures + " narrowing, " + longOverflows + " long overflow");
        }

        @Test
        public void testExactIntMultiplicationPreservesLongOverflowPrecedenceAcrossRows() {
            final IntMatrix left = IntMatrix.wrap(new int[][] { { Integer.MAX_VALUE, 0, 0 }, { Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE } });
            final IntMatrix right = IntMatrix.wrap(new int[][] { { Integer.MIN_VALUE }, { Integer.MIN_VALUE }, { Integer.MIN_VALUE } });
            final ArithmeticException expected = assertThrows(ArithmeticException.class, () -> left.matrixMultiplyWidenedExact(right));
            final ArithmeticException actual = assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right));
            assertEquals(expected.getMessage(), actual.getMessage());
        }

        @Test
        public void testMatrixMultiplyWidenedExact_AcceptsPartialSumsBeyondLongThatCancel() {
            final int min = Integer.MIN_VALUE;
            final int max = Integer.MAX_VALUE;

            // Documented example: MIN*MIN + MIN*MIN is 2^63, but the third term brings the sum back into range.
            final IntMatrix mins = IntMatrix.wrap(new int[][] { { min, min, min } });
            assertEquals(4611686020574871552L, mins.matrixMultiplyWidenedExact(IntMatrix.wrap(new int[][] { { min }, { min }, { max } })).get(0, 0));

            // The exact value is 0 in every term order, including orders whose first two terms already pass Long.MAX_VALUE.
            final IntMatrix sixMins = IntMatrix.wrap(new int[][] { { min, min, min, min, min, min } });
            for (final int[] column : new int[][] { { min, min, max, max, 1, 1 }, { min, max, min, max, 1, 1 }, { max, max, min, min, 1, 1 } }) {
                final IntMatrix right = IntMatrix.wrap(column).transpose();
                assertEquals(LongMatrix.wrap(new long[][] { { 0L } }), sixMins.matrixMultiplyWidenedExact(right));
                assertEquals(IntMatrix.wrap(new int[][] { { 0 } }), sixMins.matrixMultiplyExact(right));
            }

            // Wraps past both ends and back: 2^63 after two terms, back near 2^62, below Long.MIN_VALUE after seven, back after eight.
            final IntMatrix left = IntMatrix.wrap(new int[][] { { min, min, min, -min - 1, -min - 1, -min - 1, -min - 1, min } });
            final IntMatrix right = IntMatrix.wrap(new int[][] { { min }, { min }, { max }, { min }, { min }, { min }, { min }, { min } });
            final BigInteger expected = java.util.stream.IntStream.range(0, 8)
                    .mapToObj(k -> BigInteger.valueOf((long) left.get(0, k) * right.get(k, 0)))
                    .reduce(BigInteger.ZERO, BigInteger::add);
            assertTrue(expected.bitLength() <= 63, expected::toString);
            assertEquals(expected.longValueExact(), left.matrixMultiplyWidenedExact(right).get(0, 0));
        }

        @Test
        public void testExactIntMultiplicationMatchesBigIntegerForExtremeValues() {
            final int[] extremes = { Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE + 1, Integer.MAX_VALUE - 1, 0, 1, -1, 46_341, -46_341 };
            final Random random = new Random(20261027L);
            int beyondLong = 0;
            int beyondIntOnly = 0;
            int fits = 0;

            for (int iteration = 0; iteration < 3_000; iteration++) {
                final int rows = 1 + random.nextInt(3);
                final int inner = 1 + random.nextInt(8);
                final int columns = 1 + random.nextInt(3);
                final int[][] leftCells = new int[rows][inner];
                final int[][] rightCells = new int[inner][columns];

                for (final int[][] cells : List.of(leftCells, rightCells)) {
                    for (final int[] row : cells) {
                        for (int j = 0; j < row.length; j++) {
                            row[j] = random.nextBoolean() ? extremes[random.nextInt(extremes.length)] : random.nextInt();
                        }
                    }
                }

                final long[][] expectedCells = new long[rows][columns];
                boolean anyBeyondLong = false;
                boolean anyBeyondInt = false;

                for (int i = 0; i < rows; i++) {
                    for (int j = 0; j < columns; j++) {
                        BigInteger sum = BigInteger.ZERO;

                        for (int k = 0; k < inner; k++) {
                            sum = sum.add(BigInteger.valueOf((long) leftCells[i][k] * rightCells[k][j]));
                        }

                        if (sum.bitLength() > 63) {
                            anyBeyondLong = true;
                        } else {
                            expectedCells[i][j] = sum.longValue();
                            anyBeyondInt |= sum.bitLength() > 31;
                        }
                    }
                }

                final IntMatrix left = IntMatrix.wrap(leftCells);
                final IntMatrix right = IntMatrix.wrap(rightCells);

                if (anyBeyondLong) {
                    assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> left.matrixMultiplyWidenedExact(right)).getMessage());
                    assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right)).getMessage());
                    beyondLong++;
                } else {
                    final LongMatrix widened = left.matrixMultiplyWidenedExact(right);
                    assertEquals(LongMatrix.wrap(expectedCells), widened);

                    if (anyBeyondInt) {
                        assertEquals("integer overflow", assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right)).getMessage());
                        beyondIntOnly++;
                    } else {
                        assertEquals(widened.toIntMatrix(), left.matrixMultiplyExact(right));
                        fits++;
                    }
                }
            }

            // The seed must keep every outcome covered.
            assertTrue(beyondLong > 0 && beyondIntOnly > 0 && fits > 0, beyondLong + " beyond long, " + beyondIntOnly + " beyond int, " + fits + " fit");
        }

        @Test
        public void testMatrixMultiplyWidenedExact_PreservesAllEmptyProductShapes() {
            final LongMatrix noInnerCells = IntMatrix.wrap(new int[][] { {}, {} }).matrixMultiplyWidenedExact(new IntMatrix(new int[0][], 3));
            assertShape(noInnerCells, 2, 3);
            assertArrayEquals(new long[3], noInnerCells.rowView(0));
            assertArrayEquals(new long[3], noInnerCells.rowView(1));
            assertNotSame(noInnerCells.rowView(0), noInnerCells.rowView(1));
            assertShape(new IntMatrix(new int[0][], 3).matrixMultiplyWidenedExact(IntMatrix.wrap(new int[3][4])), 0, 4);
            assertShape(IntMatrix.wrap(new int[2][3]).matrixMultiplyWidenedExact(IntMatrix.wrap(new int[3][0])), 2, 0);
            // A zero-row product must not allocate per-column work storage: here that would be an 8 GB int[].
            assertShape(IntMatrix.empty().matrixMultiplyWidenedExact(new IntMatrix(new int[0][], Integer.MAX_VALUE)), 0, Integer.MAX_VALUE);
            assertSame(LongMatrix.empty(), IntMatrix.empty().matrixMultiplyWidenedExact(IntMatrix.empty()));
        }

        @Test
        public void testMatrixMultiplyWidenedExact_RejectsIncompatibleInnerDimensions() {
            final var left = IntMatrix.wrap(new int[][] { { 1, 2 } });
            final var right = IntMatrix.wrap(new int[][] { { 3, 4 } });
            assertThrows(IllegalArgumentException.class, () -> left.matrixMultiplyWidenedExact(right));
        }
    }

    @Nested
    class MatrixMultiplyExactTests {

        @Test
        public void testMatrixMultiplyExact_CancellingIntermediateSumsAccepted() {
            // Documented example: the partial sum 4000000000 exceeds int, but the finished cell fits.
            final IntMatrix row = IntMatrix.wrap(new int[][] { { 2_000_000_000, 2_000_000_000, -2_000_000_000 } });
            final IntMatrix ones = IntMatrix.wrap(new int[][] { { 1 }, { 1 }, { 1 } });

            assertEquals(IntMatrix.wrap(new int[][] { { 2_000_000_000 } }), row.matrixMultiplyExact(ones));
            assertEquals(row.matrixMultiply(ones), row.matrixMultiplyExact(ones));
        }

        @Test
        public void testExactIntMultiplicationNarrowsFinishedCellsAndResetsEveryScratchRow() {
            final IntMatrix left = IntMatrix
                    .wrap(new int[][] { { 2_000_000_000, 2_000_000_000, -2_000_000_000 }, { -2_000_000_000, -2_000_000_000, 2_000_000_000 }, { 1, 2, 3 } });
            final IntMatrix right = IntMatrix.wrap(new int[][] { { 1, -1 }, { 1, -1 }, { 1, -1 } });
            final IntMatrix leftBefore = left.copy();
            final IntMatrix rightBefore = right.copy();

            final IntMatrix product = left.matrixMultiplyExact(right);

            assertEquals(IntMatrix.wrap(new int[][] { { 2_000_000_000, -2_000_000_000 }, { -2_000_000_000, 2_000_000_000 }, { 6, -6 } }), product);
            assertEquals(leftBefore, left);
            assertEquals(rightBefore, right);
            assertNotSame(product.rowView(0), product.rowView(1));
            assertEquals(0,
                    IntMatrix.wrap(new int[] { 100_000, 100_000 }).matrixMultiplyExact(IntMatrix.wrap(new int[][] { { 100_000 }, { -100_000 } })).get(0, 0));
        }

        @Test
        public void testExactIntMultiplicationPreservesAllEmptyProductShapes() {
            final IntMatrix noInnerCells = IntMatrix.wrap(new int[][] { {}, {} }).matrixMultiplyExact(new IntMatrix(new int[0][], 3));
            assertShape(noInnerCells, 2, 3);
            assertArrayEquals(new int[3], noInnerCells.rowView(0));
            assertArrayEquals(new int[3], noInnerCells.rowView(1));
            assertNotSame(noInnerCells.rowView(0), noInnerCells.rowView(1));
            assertShape(new IntMatrix(new int[0][], 3).matrixMultiplyExact(IntMatrix.wrap(new int[3][4])), 0, 4);
            assertShape(IntMatrix.wrap(new int[2][3]).matrixMultiplyExact(IntMatrix.wrap(new int[3][0])), 2, 0);
            assertShape(IntMatrix.empty().matrixMultiplyExact(new IntMatrix(new int[0][], Integer.MAX_VALUE)), 0, Integer.MAX_VALUE);
            assertSame(IntMatrix.empty(), IntMatrix.empty().matrixMultiplyExact(IntMatrix.empty()));
        }

        @Test
        public void testExactIntMultiplicationStillRejectsFinishedLongAndIntOverflow() {
            // [MIN, MIN] times its transpose is exactly 2^63, so the finished cell fits neither long nor int.
            final IntMatrix longOverflow = IntMatrix.wrap(new int[] { Integer.MIN_VALUE, Integer.MIN_VALUE });
            assertThrows(ArithmeticException.class, () -> longOverflow.matrixMultiplyExact(longOverflow.transpose()));
            assertThrows(ArithmeticException.class, () -> IntMatrix.wrap(new int[] { 50_000 }).matrixMultiplyExact(IntMatrix.wrap(new int[] { 50_000 })));
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.empty().matrixMultiplyExact(null));
            assertThrows(IllegalArgumentException.class, () -> new IntMatrix(new int[0][], 2).matrixMultiplyExact(new IntMatrix(new int[3][0])));
        }

        @Test
        public void testMatrixMultiplyExact_RejectsFinalIntOverflowAfterValidLongSum() {
            final var left = IntMatrix.wrap(new int[][] { { Integer.MAX_VALUE, 1 } });
            final var right = IntMatrix.wrap(new int[][] { { 1 }, { 1 } });
            assertEquals(2147483648L, left.matrixMultiplyWidenedExact(right).get(0, 0));
            assertThrows(ArithmeticException.class, () -> left.matrixMultiplyExact(right));
        }

        @Test
        public void testOneByOneMatrixMultiplyExact_KeepsMessageInHotCode() {
            final IntMatrix left = IntMatrix.wrap(new int[][] { { Integer.MIN_VALUE } });
            final IntMatrix right = IntMatrix.wrap(new int[][] { { -1 } });

            assertMessageStaysWhenHot("integer overflow", () -> left.matrixMultiplyExact(right));
            assertEquals(Integer.MIN_VALUE, left.matrixMultiplyExact(IntMatrix.wrap(new int[][] { { 1 } })).get(0, 0));
        }

        @Test
        public void testExactMatrixVectorProduct_MatchesWidenedProduct() {
            final Random random = new Random(31);
            final int[][] shapes = { { 2, 2 }, { 300, 300 }, { 9_000, 3 }, { 5, VECTOR_CHUNK - 1 }, { 5, VECTOR_CHUNK }, { 5, VECTOR_CHUNK + 1 },
                    { 3, 2 * VECTOR_CHUNK + 5 } };

            for (final int[] shape : shapes) {
                final IntMatrix[] operands = fitsInLongOperands(random, shape[0], shape[1]);
                final IntMatrix left = operands[0];
                final IntMatrix right = operands[1];
                final LongMatrix expected = left.matrixMultiplyWidened(right);

                for (final ParallelMode mode : EXPLICIT_MODES) {
                    final IntMatrix product = under(mode, () -> left.matrixMultiplyExact(right));

                    assertEquals(shape[0], product.rowCount());
                    assertEquals(1, product.columnCount());

                    for (int i = 0; i < shape[0]; i++) {
                        assertEquals(expected.get(i, 0), product.get(i, 0), mode + " " + shape[0] + "x" + shape[1] + " row " + i);
                    }

                    // Every result row is its own array.
                    if (shape[0] > 1) {
                        assertTrue(product.rowView(0) != product.rowView(1));
                    }
                }
            }
        }

        @Test
        public void testExactMatrixVectorProduct_KeepsPartialSumsOutsideIntRangeThatCancelAcrossChunks() {
            // Rows 0, 2, 3, 5 and 6 sum to +/-65536 * 2.5e9 in the first half and cancel exactly in the second.
            // Rows 1 and 4 alternate, finishing at 50_000. Sequentially row 0 reads the column directly and
            // the groups of 2 and 4 rows carry partial sums outside int from one packed chunk to the next.
            final int rowCount = 7;
            final int innerCount = 2 * VECTOR_CHUNK;
            final int[][] left = new int[rowCount][innerCount];
            final int[][] right = new int[innerCount][1];

            for (int k = 0; k < innerCount; k++) {
                right[k][0] = 50_000;

                for (int i = 0; i < rowCount; i++) {
                    left[i][k] = switch (i % 3) {
                        case 0 -> k < VECTOR_CHUNK ? 50_000 : -50_000;
                        case 1 -> k % 2 == 0 ? 50_000 : -50_000;
                        default -> k < VECTOR_CHUNK ? -50_000 : 50_000;
                    };
                }
            }

            left[1][0] = 50_001; // rows 1 and 4 finish at 50_000, inside int
            left[4][0] = 50_001;

            final IntMatrix a = IntMatrix.wrap(left);
            final IntMatrix b = IntMatrix.wrap(right);

            for (final ParallelMode mode : EXPLICIT_MODES) {
                final IntMatrix product = under(mode, () -> a.matrixMultiplyExact(b));

                assertArrayEquals(new int[] { 0, 50_000, 0, 0, 50_000, 0, 0 }, product.columnCopy(0), mode.toString());
            }
        }

        @Test
        public void testExactMatrixVectorProduct_ChecksLastSingleRowAfterPackedGroup() {
            // With one term beyond the first chunk, sequential groups have 1, 2 and 1 rows.
            // The last row must read the whole column even though a packed buffer is available.
            final int[][] left = new int[4][VECTOR_CHUNK + 1];
            final int[][] right = new int[VECTOR_CHUNK + 1][1];
            for (int i = 0; i < left.length; i++) {
                left[i][0] = left[i][VECTOR_CHUNK] = 50_000;
                left[i][1] = i;
            }
            right[0][0] = 50_000;
            right[1][0] = 1;
            right[VECTOR_CHUNK][0] = -50_000;

            final IntMatrix a = IntMatrix.wrap(left);
            final IntMatrix b = IntMatrix.wrap(right);
            assertArrayEquals(new int[] { 0, 1, 2, 3 }, under(ParallelMode.FORCE_OFF, () -> a.matrixMultiplyExact(b)).columnCopy(0));

            a.set(3, VECTOR_CHUNK, 0);
            assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_OFF, () -> a.matrixMultiplyExact(b)));
        }

        @Test
        public void testExactMatrixVectorProduct_PacksColumnInBoundedChunks() {
            // Packing this entire column would require 4 MiB. Both rows share a direct pass
            // over the column without allocating even one 256 KiB chunk.
            final int innerCount = 1 << 20;
            final int[][] left = new int[2][innerCount];
            final int[][] right = new int[innerCount][1];
            left[0][0] = 50_000;
            left[1][1] = 2;
            right[0][0] = 1;
            right[1][0] = 1;
            final IntMatrix a = IntMatrix.wrap(left);
            final IntMatrix b = IntMatrix.wrap(right);
            for (final ParallelMode mode : EXPLICIT_MODES) {
                // Warm up so that class loading and compilation are not counted.
                under(mode, () -> a.matrixMultiplyExact(b));

                final IntMatrix[] product = new IntMatrix[1];
                final long[] allocated = allocatedBy(() -> product[0] = under(mode, () -> a.matrixMultiplyExact(b)));

                assertArrayEquals(new int[] { 50_000, 2 }, product[0].columnCopy(0), mode.toString());

                if (allocated != null) {
                    final long budget = (long) VECTOR_CHUNK * Integer.BYTES / 2;
                    assertTrue(allocated[0] < budget, mode + ": allocated " + allocated[0] + " bytes, expected less than " + budget);
                }
            }
        }

        @Test
        public void testExactMatrixVectorProduct_ReportsIntegerOverflowInAnyRow() {
            final Random random = new Random(7);

            for (final int innerCount : new int[] { 2, 300, VECTOR_CHUNK + 3 }) {
                for (final boolean overflowInLastRow : new boolean[] { false, true }) {
                    final IntMatrix[] operands = fitsInLongOperands(random, 50, innerCount);
                    final IntMatrix left = operands[0];
                    final IntMatrix right = operands[1];
                    final int overflowingRow = overflowInLastRow ? 49 : 0;

                    // -50_000 * right[0][0] = -50_000 * -50_000 = 2.5e9 does not fit in an int, and no other term remains.
                    for (int k = 0; k < innerCount; k++) {
                        left.set(overflowingRow, k, 0);
                    }

                    left.set(overflowingRow, 0, -50_000);

                    assertEquals(2_500_000_000L, left.matrixMultiplyWidened(right).get(overflowingRow, 0));

                    for (final ParallelMode mode : EXPLICIT_MODES) {
                        final ArithmeticException e = assertThrows(ArithmeticException.class, () -> under(mode, () -> left.matrixMultiplyExact(right)),
                                mode + " k=" + innerCount);
                        assertEquals("integer overflow", e.getMessage());
                    }
                }
            }
        }

        @Test
        public void testExactMatrixVectorProduct_SeveralChunksMatchWidenedProductAndReportOverflowInAnyRow() {
            // Sequentially the first row is direct, then groups of 2, 4 and 4 rows share four packed chunks per group.
            final int rowCount = 11;
            final int innerCount = 3 * VECTOR_CHUNK + 3;
            final IntMatrix[] operands = fitsInLongOperands(new Random(3_131), rowCount, innerCount);
            final IntMatrix left = operands[0];
            final IntMatrix right = operands[1];
            final LongMatrix expected = left.matrixMultiplyWidened(right);

            for (final ParallelMode mode : EXPLICIT_MODES) {
                final IntMatrix product = under(mode, () -> left.matrixMultiplyExact(right));

                for (int i = 0; i < rowCount; i++) {
                    assertEquals(expected.get(i, 0), product.get(i, 0), mode + " row " + i);
                }
            }

            // The first row, the first row of the third sequential group, and the last row.
            for (final int overflowingRow : new int[] { 0, 3, rowCount - 1 }) {
                final int[] saved = left.rowCopy(overflowingRow);

                for (int k = 0; k < innerCount; k++) {
                    left.set(overflowingRow, k, 0);
                }

                left.set(overflowingRow, 0, -50_000);

                for (final ParallelMode mode : EXPLICIT_MODES) {
                    final ArithmeticException e = assertThrows(ArithmeticException.class, () -> under(mode, () -> left.matrixMultiplyExact(right)),
                            mode + " row " + overflowingRow);
                    assertEquals("integer overflow", e.getMessage());
                }

                for (int k = 0; k < innerCount; k++) {
                    left.set(overflowingRow, k, saved[k]);
                }
            }
        }

        @ParameterizedTest
        @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
        public void testExactMatrixVectorProduct_AtIntBoundariesMatchesWidenedProduct(final ParallelMode mode) {
            // Cells finishing exactly at Integer.MAX_VALUE and Integer.MIN_VALUE fit; one past either does not.
            // 32_767 * 65_536 + 65_535 * 1 == Integer.MAX_VALUE and -32_768 * 65_536 == Integer.MIN_VALUE.
            final IntMatrix b = IntMatrix.wrap(new int[][] { { 65_536 }, { 1 } });
            final IntMatrix fits = IntMatrix.wrap(new int[][] { { 32_767, 65_535 }, { -32_768, 0 }, { 1, -1 } });

            assertArrayEquals(new int[] { Integer.MAX_VALUE, Integer.MIN_VALUE, 65_535 }, under(mode, () -> fits.matrixMultiplyExact(b)).columnCopy(0));

            for (final int[] overflowingRow : new int[][] { { 32_767, 65_536 }, { -32_768, -1 } }) {
                final IntMatrix overflows = IntMatrix.wrap(new int[][] { { 1, 1 }, overflowingRow });

                assertEquals("integer overflow",
                        assertThrows(ArithmeticException.class, () -> under(mode, () -> overflows.matrixMultiplyExact(b))).getMessage());
            }
        }

        /**
         * Compares both exact matrix-vector products with {@link BigInteger}, with operands at the ends of the int range so
         * that partial sums leave the long range. Some rows cancel back into range and some do not.
         */
        @Test
        public void testExactMatrixVectorProducts_MatchBigInteger() {
            final Random random = new Random(32);
            final int[] extremes = { Integer.MIN_VALUE, Integer.MIN_VALUE + 1, Integer.MAX_VALUE, -1, 0, 1 };
            final int[] outcomes = new int[3];

            for (int round = 0; round < 1500; round++) {
                final int rowCount = 1 + random.nextInt(4);
                final int innerCount = 2 + random.nextInt(9);
                final int[][] left = new int[rowCount][innerCount];
                final int[][] right = new int[innerCount][1];

                for (final int[] row : right) {
                    row[0] = extremes[random.nextInt(extremes.length)];
                }

                for (final int[] row : left) {
                    for (int k = 0; k < innerCount; k++) {
                        row[k] = extremes[random.nextInt(extremes.length)];
                    }

                    // Half of the rows repeat a term with the opposite sign, so that large terms cancel.
                    if (random.nextBoolean()) {
                        for (int k = 0; k + 1 < innerCount; k += 2) {
                            right[k + 1][0] = right[k][0];
                            row[k + 1] = row[k] == Integer.MIN_VALUE ? Integer.MAX_VALUE : -row[k];
                        }
                    }
                }

                outcomes[assertExactMatrixVectorProducts(left, right)]++;
            }

            for (final int count : outcomes) {
                assertTrue(count > 50, "every outcome must be covered");
            }
        }

        /** Covers a right-hand column copied as a whole and one that is too long for that. */
        @ParameterizedTest
        @ValueSource(ints = { VECTOR_CHUNK - 1, VECTOR_CHUNK, VECTOR_CHUNK + 1 })
        public void testExactMatrixVectorProducts_CancelAroundVectorChunk(final int innerCount) {
            final int[][] left = new int[3][innerCount];
            final int[][] right = new int[innerCount][1];

            for (int k = 0; k < innerCount; k++) {
                right[k][0] = Integer.MIN_VALUE;
            }

            // The first half reaches 2^77 and the second half cancels it, up to the last few terms.
            for (int k = 0; k < innerCount / 2; k++) {
                left[0][k] = Integer.MIN_VALUE + 1;
                left[0][innerCount / 2 + k] = Integer.MAX_VALUE;
                left[2][k] = k % 2 == 0 ? 7 : -7;
            }

            left[1][innerCount - 1] = 1;
            assertExactMatrixVectorProducts(left, right);

            // Three terms of 2^62 leave the long range.
            left[2][innerCount - 3] = Integer.MIN_VALUE;
            left[2][innerCount - 2] = Integer.MIN_VALUE;
            left[2][innerCount - 1] = Integer.MIN_VALUE;
            assertEquals(2, assertExactMatrixVectorProducts(left, right));
        }

        /** A cell that exceeds {@code long} decides the message even if an earlier row only exceeds {@code int}. */
        @Test
        public void testExactMatrixVectorProducts_LongOverflowInLaterRowTakesPrecedence() {
            final int[][] right = { { Integer.MIN_VALUE }, { Integer.MIN_VALUE } };
            final int[][] left = { { 2, 0 }, { 0, 0 }, { 1, 0 }, { Integer.MIN_VALUE, Integer.MIN_VALUE } };

            assertEquals(2, assertExactMatrixVectorProducts(left, right));

            // The sum of the last row is 2^31, so it only exceeds int.
            assertEquals(1, assertExactMatrixVectorProducts(new int[][] { { 1, 0 }, { Integer.MIN_VALUE, Integer.MAX_VALUE } }, right));
        }

        @Test
        public void testMatrixMultiplyExact_OneByOneAndMultiRowLongOverflowPrecedence() {
            // 1x1 matrixMultiplyExact: "long overflow" must take priority over "integer overflow".
            final IntMatrix big1x5 = IntMatrix
                    .wrap(new int[][] { { Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE } });
            final IntMatrix big5x1 = IntMatrix
                    .wrap(new int[][] { { Integer.MAX_VALUE }, { Integer.MAX_VALUE }, { Integer.MAX_VALUE }, { Integer.MAX_VALUE }, { Integer.MAX_VALUE } });
            assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> big1x5.matrixMultiplyExact(big5x1)).getMessage());
            assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> big1x5.matrixMultiplyWidenedExact(big5x1)).getMessage());

            // 1x1 integer overflow (fits in long, overflows int).
            assertEquals("integer overflow", assertThrows(ArithmeticException.class,
                    () -> IntMatrix.wrap(new int[][] { { 100_000 } }).matrixMultiplyExact(IntMatrix.wrap(new int[][] { { 100_000 } }))).getMessage());

            // Multi-row exact multiply where row 0 has integer overflow and row 1 has long overflow -> "long overflow" wins.
            final IntMatrix mixedOverflowLeft = IntMatrix.wrap(
                    new int[][] { { 100_000, 0, 0, 0, 0 }, { Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE } });
            final IntMatrix mixedOverflowRight = IntMatrix.wrap(new int[][] { { Integer.MAX_VALUE, 100_000 }, { Integer.MAX_VALUE, 0 },
                    { Integer.MAX_VALUE, 0 }, { Integer.MAX_VALUE, 0 }, { Integer.MAX_VALUE, 0 } });
            assertEquals("long overflow",
                    assertThrows(ArithmeticException.class, () -> mixedOverflowLeft.matrixMultiplyExact(mixedOverflowRight)).getMessage());
        }

        @Test
        public void testMatrixMultiplyExact_VectorSingleRowSkipPackAndMultiRowPast4096() {
            final int[][] vLeft = new int[5][5000];
            final int[][] vRight = new int[5000][1];
            for (int k = 0; k < 5000; k++) {
                vLeft[0][k] = 1;
                vLeft[1][k] = 0; // zero row
                vLeft[2][k] = (k % 5) - 2;
                vLeft[3][k] = 3;
                vLeft[4][k] = -1;
                vRight[k][0] = 2;
            }
            final IntMatrix ivLeft = IntMatrix.wrap(vLeft);
            final IntMatrix ivRight = IntMatrix.wrap(vRight);
            assertEquals(ivLeft.matrixMultiplyExact(ivRight), under(ParallelMode.FORCE_ON, () -> ivLeft.matrixMultiplyExact(ivRight)));
            assertEquals(10_000, ivLeft.copyRows(0, 1).matrixMultiplyExact(ivRight).get(0, 0));
        }
    }

    @Nested
    class BoxedTests {

        @Test
        public void testBoxed() {
            Matrix<Integer> boxed = matrix.boxed();
            assertEquals(3, boxed.rowCount());
            assertEquals(3, boxed.columnCount());
            assertEquals(Integer.valueOf(1), boxed.get(0, 0));
            assertEquals(Integer.valueOf(5), boxed.get(1, 1));
        }

        @Test
        public void testBoxed_Shape2By3() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            Matrix<Integer> boxed = m.boxed();
            assertEquals(2, boxed.rowCount());
            assertEquals(3, boxed.columnCount());
            assertEquals(Integer.valueOf(1), boxed.get(0, 0));
            assertEquals(Integer.valueOf(6), boxed.get(1, 2));
        }

        @Test
        public void testBoxed_WithMoreRowsThanCols() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 }, { 7, 8 } });
            Matrix<Integer> boxed = m.boxed();
            assertEquals(4, boxed.rowCount());
            assertEquals(2, boxed.columnCount());
            assertEquals(Integer.valueOf(1), boxed.get(0, 0));
            assertEquals(Integer.valueOf(8), boxed.get(3, 1));
        }

        @Test
        public void testBoxed_Shape2By2() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            Matrix<Integer> boxed = m.boxed();
            assertEquals(2, boxed.rowCount());
            assertEquals(2, boxed.columnCount());
            assertEquals(Integer.valueOf(1), boxed.get(0, 0));
            assertEquals(Integer.valueOf(4), boxed.get(1, 1));
        }

        @Test
        public void testBoxed_Empty() {
            IntMatrix empty = IntMatrix.empty();
            Matrix<Integer> boxed = empty.boxed();
            assertEquals(0, boxed.rowCount());
            assertEquals(0, boxed.columnCount());
        }
    }

    @Nested
    class ToLongMatrixTests {

        @Test
        public void testToLongMatrix_SquareMatrixPreservesAllValues() {
            final LongMatrix converted = matrix.toLongMatrix();
            assertEquals(LongMatrix.wrap(new long[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } }), converted);
        }

        @Test
        public void testToLongMatrix_AllValuesAndIndependentStorage() {
            final IntMatrix source = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final LongMatrix converted = source.toLongMatrix();
            assertEquals(LongMatrix.wrap(new long[][] { { 1, 2 }, { 3, 4 } }), converted);
            source.set(0, 1, 9);
            assertEquals(2, converted.get(0, 1));
            converted.set(1, 0, 8);
            assertEquals(3, source.get(1, 0));
        }

        @Test
        public void testIntegerBoundaryValues() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { Integer.MAX_VALUE, Integer.MIN_VALUE }, { 0, -1 } });

            assertEquals(Integer.MAX_VALUE, m.get(0, 0));
            assertEquals(Integer.MIN_VALUE, m.get(0, 1));

            LongMatrix longM = m.toLongMatrix();
            assertEquals(Integer.MAX_VALUE, longM.get(0, 0));
            assertEquals(Integer.MIN_VALUE, longM.get(0, 1));
        }
    }

    @Nested
    class ToFloatMatrixTests {

        @Test
        public void testToFloatMatrix() {
            FloatMatrix floatMatrix = matrix.toFloatMatrix();
            assertEquals(3, floatMatrix.rowCount());
            assertEquals(3, floatMatrix.columnCount());
            assertEquals(1.0f, floatMatrix.get(0, 0), 0.0001f);
            assertEquals(5.0f, floatMatrix.get(1, 1), 0.0001f);
        }

        @Test
        public void testToFloatMatrix_AllValuesAndIndependentStorage() {
            final IntMatrix source = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final FloatMatrix converted = source.toFloatMatrix();
            assertEquals(FloatMatrix.wrap(new float[][] { { 1, 2 }, { 3, 4 } }), converted);
            source.set(0, 1, 9);
            assertEquals(2, converted.get(0, 1));
            converted.set(1, 0, 8);
            assertEquals(3, source.get(1, 0));
        }
    }

    @Nested
    class ToDoubleMatrixTests {

        @Test
        public void testToDoubleMatrix() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            DoubleMatrix doubleMatrix = m.toDoubleMatrix();
            assertEquals(2, doubleMatrix.rowCount());
            assertEquals(2, doubleMatrix.columnCount());
            assertEquals(1.0, doubleMatrix.get(0, 0), 0.0);
            assertEquals(4.0, doubleMatrix.get(1, 1), 0.0);
        }
    }

    @Nested
    class ZipWithTests {

        @Test
        public void testZipWith() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix result = m1.zipWith(m2, (a, b) -> a * b);

            assertEquals(5, result.get(0, 0));
            assertEquals(12, result.get(0, 1));
            assertEquals(21, result.get(1, 0));
            assertEquals(32, result.get(1, 1));
        }

        @Test
        public void testElementWiseMultiplyWithZipWith() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 2, 3 }, { 4, 5 } });

            IntMatrix elementWiseProduct = m1.zipWith(m2, (a, b) -> a * b);
            assertEquals(2, elementWiseProduct.get(0, 0));
            assertEquals(6, elementWiseProduct.get(0, 1));
            assertEquals(12, elementWiseProduct.get(1, 0));
            assertEquals(20, elementWiseProduct.get(1, 1));

            IntMatrix elementWiseDivision = m2.zipWith(m1, (a, b) -> a / b);
            assertEquals(2, elementWiseDivision.get(0, 0));
            assertEquals(1, elementWiseDivision.get(0, 1));
            assertEquals(1, elementWiseDivision.get(1, 0));
            assertEquals(1, elementWiseDivision.get(1, 1));
        }

        @Test
        public void testZipWith_TwoMatrices() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix result = m1.zipWith(m2, (a, b) -> a + b);
            assertEquals(6, result.get(0, 0));
            assertEquals(8, result.get(0, 1));
            assertEquals(10, result.get(1, 0));
            assertEquals(12, result.get(1, 1));
        }

        @Test
        public void testZipWith_DifferentShapes() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertThrows(IllegalArgumentException.class, () -> m1.zipWith(IntMatrix.wrap(new int[][] { { 1, 2, 3 } }), (a, b) -> a + b));
            assertThrows(IllegalArgumentException.class,
                    () -> IntMatrix.wrap(new int[][] { { 1, 2 } }).zipWith(IntMatrix.wrap(new int[][] { { 3, 4 }, { 5, 6 } }), (a, b) -> a + b));
        }

        @Test
        public void testZipWith_ThreeMatrices() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix m3 = IntMatrix.wrap(new int[][] { { 9, 10 }, { 11, 12 } });
            IntMatrix result = m1.zipWith(m2, m3, (a, b, c) -> a + b + c);
            assertEquals(15, result.get(0, 0));
            assertEquals(18, result.get(0, 1));
            assertEquals(21, result.get(1, 0));
            assertEquals(24, result.get(1, 1));
        }

        @Test
        public void testZipWith_ThreeMatrices_Shape1By2() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 10, 20 } });
            IntMatrix m3 = IntMatrix.wrap(new int[][] { { 100, 200 } });
            IntMatrix result = m1.zipWith(m2, m3, (a, b, c) -> a + b + c);
            assertEquals(111, result.get(0, 0));
            assertEquals(222, result.get(0, 1));
        }

        @Test
        public void testZipWith_ThreeMatrices_DifferentShapes() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix m3 = IntMatrix.wrap(new int[][] { { 9, 10, 11 } });
            assertThrows(IllegalArgumentException.class, () -> m1.zipWith(m2, m3, (a, b, c) -> a + b + c));
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(new int[][] { { 1, 2 } })
                    .zipWith(IntMatrix.wrap(new int[][] { { 3, 4 } }), IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } }), (a, b, c) -> a + b + c));
        }
    }

    @Nested
    class MainDiagonalStreamTests {

        @Test
        public void testMainDiagonalStream() {
            int[] diagonal = matrix.mainDiagonalStream().toArray();
            assertArrayEquals(new int[] { 1, 5, 9 }, diagonal);

            assertEquals(0, emptyMatrix.mainDiagonalStream().toArray().length);

            IntMatrix nonSquare = IntMatrix.wrap(new int[][] { { 1, 2 } });
            assertArrayEquals(new int[] { 1 }, nonSquare.mainDiagonalStream().toArray());
        }

        @Test
        public void testMainDiagonalStream_Sum() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            long sum = m.mainDiagonalStream().sum();
            assertEquals(5L, sum);
        }

        @Test
        public void testMainDiagonalStream_IteratesEachDiagonalElementOnce() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 11, 12, 13 }, { 21, 22, 23 }, { 31, 32, 33 } });
            int[] diag = m.mainDiagonalStream().toArray();
            assertArrayEquals(new int[] { 11, 22, 33 }, diag);
        }

        @Test
        public void testAllCustomIteratorCountsConsumeTheirIterators() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });

            IntIteratorEx diagonal = (IntIteratorEx) matrix.mainDiagonalStream().iterator();
            assertEquals(2L, diagonal.count());
            assertFalse(diagonal.hasNext());

            ObjIteratorEx<IntStream> rows = matrixIterator(matrix.rowStreams());
            assertEquals(2L, rows.count());
            assertFalse(rows.hasNext());

            ObjIteratorEx<IntStream> columns = matrixIterator(matrix.columnStreams());
            IntIteratorEx firstColumn = (IntIteratorEx) columns.next().iterator();
            assertEquals(2L, firstColumn.count());
            assertFalse(firstColumn.hasNext());
            assertEquals(1L, columns.count());
            assertFalse(columns.hasNext());
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 2, 3, 8, 9, Long.MAX_VALUE })
        public void testMainDiagonalStream_AdvanceClampsToRemainingValues(final long amount) {
            final var matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            final int[] expected = new int[] { 1, 5, 9 };
            final int skipped = (int) Math.max(0, Math.min(amount, expected.length));
            try (var stream = matrix.mainDiagonalStream()) {
                final var iterator = (IntIteratorEx) stream.iterator();
                iterator.advance(amount);
                assertArrayEquals(Arrays.copyOfRange(expected, skipped, expected.length), iterator.toArray());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::nextInt);
            }
        }

        @Test
        public void testMainDiagonalStream_CountConsumesOnlyRemainingValues() {
            final var matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            try (var stream = matrix.mainDiagonalStream()) {
                final var iterator = (IntIteratorEx) stream.iterator();
                assertTrue(iterator.hasNext());
                assertEquals(1, iterator.nextInt());
                assertEquals(2, iterator.count());
                assertEquals(0, iterator.count());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::nextInt);
            }
        }

        @Test
        public void testDiagonalStream_Nx0MatrixIsEmpty() {
            IntMatrix m = IntMatrix.wrap(new int[3][0]);
            assertEquals(3, m.rowCount());
            assertEquals(0, m.columnCount());
            assertEquals(0, m.mainDiagonalStream().count());
            assertEquals(0, m.antiDiagonalStream().count());

            IntMatrix empty = IntMatrix.empty();
            assertEquals(0, empty.mainDiagonalStream().count());
            assertEquals(0, empty.antiDiagonalStream().count());
        }
    }

    @Nested
    class AntiDiagonalStreamTests {

        @Test
        public void testAntiDiagonalStream() {
            int[] antiDiagonal = matrix.antiDiagonalStream().toArray();
            assertArrayEquals(new int[] { 3, 5, 7 }, antiDiagonal);

            assertEquals(0, emptyMatrix.antiDiagonalStream().toArray().length);

            IntMatrix nonSquare = IntMatrix.wrap(new int[][] { { 1, 2 } });
            assertArrayEquals(new int[] { 2 }, nonSquare.antiDiagonalStream().toArray());
        }

        @Test
        public void testAntiDiagonalStream_Sum() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            long sum = m.antiDiagonalStream().sum();
            assertEquals(5L, sum);
        }

        @Test
        public void testAntiDiagonalStream_IteratesEachAntiDiagonalElementOnce() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 11, 12, 13 }, { 21, 22, 23 }, { 31, 32, 33 } });
            int[] antiDiag = m.antiDiagonalStream().toArray();
            assertArrayEquals(new int[] { 13, 22, 31 }, antiDiag);
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 2, 3, 8, 9, Long.MAX_VALUE })
        public void testAntiDiagonalStream_AdvanceClampsToRemainingValues(final long amount) {
            final var matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            final int[] expected = new int[] { 3, 5, 7 };
            final int skipped = (int) Math.max(0, Math.min(amount, expected.length));
            try (var stream = matrix.antiDiagonalStream()) {
                final var iterator = (IntIteratorEx) stream.iterator();
                iterator.advance(amount);
                assertArrayEquals(Arrays.copyOfRange(expected, skipped, expected.length), iterator.toArray());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::nextInt);
            }
        }

        @Test
        public void testAntiDiagonalStream_CountConsumesOnlyRemainingValues() {
            final var matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            try (var stream = matrix.antiDiagonalStream()) {
                final var iterator = (IntIteratorEx) stream.iterator();
                assertTrue(iterator.hasNext());
                assertEquals(3, iterator.nextInt());
                assertEquals(2, iterator.count());
                assertEquals(0, iterator.count());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::nextInt);
            }
        }
    }

    @Nested
    class RowMajorStreamTests {

        @Test
        public void testRowMajorStream() {
            int[] all = matrix.rowMajorStream().toArray();
            assertArrayEquals(new int[] { 1, 2, 3, 4, 5, 6, 7, 8, 9 }, all);

            assertEquals(0, emptyMatrix.rowMajorStream().toArray().length);
        }

        @Test
        public void testRowMajorStreamRange() {
            int[] rows = matrix.rowMajorStream(1, 3).toArray();
            assertArrayEquals(new int[] { 4, 5, 6, 7, 8, 9 }, rows);

            assertThrows(IndexOutOfBoundsException.class, () -> matrix.rowMajorStream(-1, 2));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.rowMajorStream(0, 4));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.rowMajorStream(2, 1));
        }

        @Test
        public void testIteratorNoSuchElement() {
            IntStream stream = matrix.rowMajorStream(0, 1);
            stream.toArray(); // Consume all
            assertThrows(IllegalStateException.class, () -> stream.iterator().next());

            IntStream diagStream = matrix.mainDiagonalStream();
            diagStream.toArray(); // Consume all
            assertThrows(IllegalStateException.class, () -> diagStream.iterator().next());
        }

        @Test
        public void testStatisticalOperations() {
            assertEquals(45, matrix.rowMajorStream().sum());
            assertEquals(15, matrix.rowMajorStream(1, 2).sum());
            assertEquals(12, matrix.columnMajorStream(0, 1).sum());
            assertEquals(1, matrix.rowMajorStream().min().orElse(0));
            assertEquals(9, matrix.rowMajorStream().max().orElse(0));
            assertEquals(5.0, matrix.rowMajorStream().average().orElse(0.0), 0.0001);
            assertEquals(15, matrix.mainDiagonalStream().sum());
            assertEquals(15, matrix.antiDiagonalStream().sum());
        }

        @Test
        public void testRowMajorStream_Shape2By3_ArrayValues() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            int[] all = m.rowMajorStream().toArray();
            assertArrayEquals(new int[] { 1, 2, 3, 4, 5, 6 }, all);
        }

        @Test
        public void testRowMajorStream_RowRange() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            assertArrayEquals(new int[] { 3, 4, 5, 6 }, m.rowMajorStream(1, 3).toArray());
            assertEquals(18L, m.rowMajorStream(1, 3).sum());
        }

        @Test
        public void testHorizontalStreamSum() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertEquals(10, matrix.rowMajorStream().sum());
            assertArrayEquals(new int[] { 1, 2, 3, 4 }, matrix.rowMajorStream().toArray());
        }

        @Test
        public void testHorizontalStreamRange() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            int[] subset = matrix.rowMajorStream(0, 2).toArray();
            assertArrayEquals(new int[] { 1, 2, 3, 4 }, subset);
        }

        @Test
        public void testRowMajorStream_IteratorAdvanceAndExhaustion() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            var iterator = matrix.rowMajorStream(0, 2).iterator();

            assertTrue(iterator instanceof IntIteratorEx);

            IntIteratorEx ex = (IntIteratorEx) iterator;
            ex.advance(2);
            assertEquals(2L, ex.count());
            assertEquals(0L, ex.count());
            assertThrows(NoSuchElementException.class, ex::nextInt);
        }

        @Test
        public void testHorizontalAndVerticalStream_TraverseAllElementsExactlyOnce() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertArrayEquals(new int[] { 1, 2, 3, 4, 5, 6 }, m.rowMajorStream().toArray());
            assertArrayEquals(new int[] { 1, 4, 2, 5, 3, 6 }, m.columnMajorStream().toArray());
        }

        @Test
        public void testStreamIterators_MidStrideAdvanceThenToArray_EdgeCase() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });

            var rowMajorIterator = matrix.rowMajorStream(0, 2).iterator();
            assertTrue(rowMajorIterator instanceof IntIteratorEx);
            IntIteratorEx rowMajor = (IntIteratorEx) rowMajorIterator;
            rowMajor.advance(1); // mid-row cursor: the chunked toArray must start at column 1
            assertArrayEquals(new int[] { 2, 3, 4, 5, 6 }, rowMajor.toArray());

            IntIteratorEx rowCount = (IntIteratorEx) matrix.rowMajorStream(0, 2).iterator();
            rowCount.advance(1);
            assertEquals(5L, rowCount.count());
            assertFalse(rowCount.hasNext());

            var columnMajorIterator = matrix.columnMajorStream(0, 3).iterator();
            IntIteratorEx columnMajor = (IntIteratorEx) columnMajorIterator;
            columnMajor.advance(1); // mid-column cursor: row 1 of column 0
            assertArrayEquals(new int[] { 4, 2, 5, 3, 6 }, columnMajor.toArray());

            IntIteratorEx columnCount = (IntIteratorEx) matrix.columnMajorStream(0, 3).iterator();
            columnCount.advance(1);
            assertEquals(5L, columnCount.count());
            assertFalse(columnCount.hasNext());

            var crossingIterator = matrix.columnMajorStream(0, 3).iterator();
            IntIteratorEx crossing = (IntIteratorEx) crossingIterator;
            crossing.advance(3); // crosses a column boundary: lands on row 1 of column 1
            assertEquals(5, crossing.nextInt());
            assertEquals(2L, crossing.count());
            assertEquals(0L, crossing.count());
            assertThrows(NoSuchElementException.class, crossing::nextInt);
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 2, 3, 8, 9, Long.MAX_VALUE })
        public void testRowMajorStream_AdvanceClampsToRemainingValues(final long amount) {
            final var matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            final int[] expected = new int[] { 1, 2, 3, 4, 5, 6, 7, 8, 9 };
            final int skipped = (int) Math.max(0, Math.min(amount, expected.length));
            try (var stream = matrix.rowMajorStream()) {
                final var iterator = (IntIteratorEx) stream.iterator();
                iterator.advance(amount);
                assertArrayEquals(Arrays.copyOfRange(expected, skipped, expected.length), iterator.toArray());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::nextInt);
            }
        }

        @Test
        public void testRowMajorStream_CountConsumesOnlyRemainingValues() {
            final var matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            try (var stream = matrix.rowMajorStream()) {
                final var iterator = (IntIteratorEx) stream.iterator();
                assertTrue(iterator.hasNext());
                assertEquals(1, iterator.nextInt());
                assertEquals(8, iterator.count());
                assertEquals(0, iterator.count());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::nextInt);
            }
        }

        @Test
        public void testRowMajorStreamSingleRowRange() {
            int[] row1 = matrix.rowMajorStream(1, 2).toArray();
            assertArrayEquals(new int[] { 4, 5, 6 }, row1);

            assertThrows(IndexOutOfBoundsException.class, () -> matrix.rowMajorStream(-1, 0));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.rowMajorStream(3, 4));
        }

        @Test
        public void testHorizontalStreamSingleRowRange() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertEquals(15, matrix.rowMajorStream(1, 2).sum());
            assertArrayEquals(new int[] { 1, 2, 3 }, matrix.rowMajorStream(0, 1).toArray());
            assertArrayEquals(new int[] { 4, 5, 6 }, matrix.rowMajorStream(1, 2).toArray());
        }

        @Test
        public void testRowMajorStream_ZeroColumnsKeepLogicalRowRange() {
            final var matrix = IntMatrix.wrap(new int[3][0]);
            assertEquals(0, matrix.rowMajorStream(1, 3).count());
            assertEquals(2, matrix.rowStreams(1, 3).count());
        }
    }

    @Nested
    class ColumnMajorStreamTests {

        @Test
        public void testColumnMajorStream() {
            int[] all = matrix.columnMajorStream().toArray();
            assertArrayEquals(new int[] { 1, 4, 7, 2, 5, 8, 3, 6, 9 }, all);

            assertEquals(0, emptyMatrix.columnMajorStream().toArray().length);
        }

        @Test
        public void testColumnMajorStreamRange() {
            int[] columnCount = matrix.columnMajorStream(1, 3).toArray();
            assertArrayEquals(new int[] { 2, 5, 8, 3, 6, 9 }, columnCount);

            assertThrows(IndexOutOfBoundsException.class, () -> matrix.columnMajorStream(-1, 2));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.columnMajorStream(0, 4));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.columnMajorStream(2, 1));
        }

        @Test
        public void testColumnMajorStream_Shape2By3_ArrayValues() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertArrayEquals(new int[] { 1, 4, 2, 5, 3, 6 }, m.columnMajorStream().toArray());
            assertArrayEquals(new int[] { 1, 4, 2, 5 }, m.columnMajorStream(0, 2).toArray());
            assertEquals(16L, m.columnMajorStream(1, 3).sum());
        }

        @Test
        public void testColumnMajorStream_Square() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertArrayEquals(new int[] { 1, 3, 2, 4 }, matrix.columnMajorStream().toArray());
            assertEquals(10L, matrix.columnMajorStream().sum());
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 2, 3, 8, 9, Long.MAX_VALUE })
        public void testColumnMajorStream_AdvanceClampsToRemainingValues(final long amount) {
            final var matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            final int[] expected = new int[] { 1, 4, 7, 2, 5, 8, 3, 6, 9 };
            final int skipped = (int) Math.max(0, Math.min(amount, expected.length));
            try (var stream = matrix.columnMajorStream()) {
                final var iterator = (IntIteratorEx) stream.iterator();
                iterator.advance(amount);
                assertArrayEquals(Arrays.copyOfRange(expected, skipped, expected.length), iterator.toArray());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::nextInt);
            }
        }

        @Test
        public void testColumnMajorStream_CountConsumesOnlyRemainingValues() {
            final var matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            try (var stream = matrix.columnMajorStream()) {
                final var iterator = (IntIteratorEx) stream.iterator();
                assertTrue(iterator.hasNext());
                assertEquals(1, iterator.nextInt());
                assertEquals(8, iterator.count());
                assertEquals(0, iterator.count());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::nextInt);
            }
        }

        @Test
        public void testColumnMajorStreamSingleColumnRange() {
            int[] col1 = matrix.columnMajorStream(1, 2).toArray();
            assertArrayEquals(new int[] { 2, 5, 8 }, col1);

            assertThrows(IndexOutOfBoundsException.class, () -> matrix.columnMajorStream(-1, 0));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.columnMajorStream(3, 4));
        }

        @Test
        public void testVerticalStreamSingleColumnRange() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertEquals(5, matrix.columnMajorStream(0, 1).sum());
            assertArrayEquals(new int[] { 2, 5 }, matrix.columnMajorStream(1, 2).toArray());
        }

        @Test
        public void testColumnMajorStream_ZeroRowsKeepLogicalColumnRange() {
            final var matrix = IntMatrix.wrap(new int[0][0]).resize(0, 3);
            assertEquals(0, matrix.columnMajorStream(1, 3).count());
            assertEquals(2, matrix.columnStreams(1, 3).count());
        }
    }

    @Nested
    class RowStreamsTests {

        @Test
        public void testRowStreams() {
            List<int[]> rows = matrix.rowStreams().map(IntStream::toArray).toList();
            assertEquals(3, rows.size());
            assertArrayEquals(new int[] { 1, 2, 3 }, rows.get(0));
            assertArrayEquals(new int[] { 4, 5, 6 }, rows.get(1));
            assertArrayEquals(new int[] { 7, 8, 9 }, rows.get(2));

            assertEquals(0, emptyMatrix.rowStreams().count());
        }

        @Test
        public void testRowStreamsRange() {
            List<int[]> rows = matrix.rowStreams(1, 3).map(IntStream::toArray).toList();
            assertEquals(2, rows.size());
            assertArrayEquals(new int[] { 4, 5, 6 }, rows.get(0));
            assertArrayEquals(new int[] { 7, 8, 9 }, rows.get(1));

            assertThrows(IndexOutOfBoundsException.class, () -> matrix.rowStreams(-1, 2));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.rowStreams(0, 4));
        }

        @Test
        public void testRowStreams_Shape2By3_ArrayValues() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            List<int[]> rows = m.rowStreams().map(IntStream::toArray).toList();
            assertEquals(2, rows.size());
            assertArrayEquals(new int[] { 1, 2, 3 }, rows.get(0));
            assertArrayEquals(new int[] { 4, 5, 6 }, rows.get(1));
        }

        @Test
        public void testRowStreams_RowSumsAndStatistics() {
            List<Integer> rowSums = matrix.rowStreams().map(IntStream::sum).toList();
            assertEquals(List.of(6, 15, 24), rowSums);

            List<Integer> colSums = matrix.columnStreams().map(IntStream::sum).toList();
            assertEquals(List.of(12, 15, 18), colSums);

            List<Integer> rowMins = matrix.rowStreams().map(row -> row.min().orElse(0)).toList();
            assertEquals(List.of(1, 4, 7), rowMins);

            List<Integer> rowMaxs = matrix.rowStreams().map(row -> row.max().orElse(0)).toList();
            assertEquals(List.of(3, 6, 9), rowMaxs);
        }

        @Test
        public void testStreamsObserveLiveValuesAndRowStreamsKeepTheirSelectedBackingRow() {
            final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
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
                    assertArrayEquals(new int[] { 9, 2 }, selectedRow.toArray());
                    assertArrayEquals(new int[] { 3, 9 }, selectedColumn.toArray());
                    assertArrayEquals(new int[] { 3, 4, 9, 2 }, rowMajor.toArray());
                    assertArrayEquals(new int[] { 3, 9, 4, 2 }, columnMajor.toArray());
                    assertArrayEquals(new int[] { 3, 2 }, mainDiagonal.toArray());
                    assertArrayEquals(new int[] { 4, 9 }, antiDiagonal.toArray());
                }
                try (var nextRow = rows.next();
                     var nextColumn = columns.next()) {
                    assertArrayEquals(new int[] { 9, 2 }, nextRow.toArray());
                    assertArrayEquals(new int[] { 4, 2 }, nextColumn.toArray());
                }
            }
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 3, Long.MAX_VALUE })
        public void testRowStreams_OuterCursorAdvanceCountAndExhaustion(final long amount) {
            final var matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            final int[][] expected = { new int[] { 1, 2, 3 }, new int[] { 4, 5, 6 }, new int[] { 7, 8, 9 } };
            final int skipped = (int) Math.max(0, Math.min(amount, expected.length));
            try (var stream = matrix.rowStreams()) {
                final var iterator = matrixIterator(stream);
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
        public void testRowStreams_IteratorConsumesRowsAfterSkipAndAfterExhaustion() {
            final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });

            final List<IntStream> tail = m.rowStreams().skip(1).toList();
            assertEquals(2, tail.size());
            assertArrayEquals(new int[] { 3, 4 }, tail.get(0).toArray());
            assertArrayEquals(new int[] { 5, 6 }, tail.get(1).toArray());

            final IntStream[] array = m.rowStreams().skip(2).toArray(IntStream[]::new);
            assertEquals(1, array.length);
            assertArrayEquals(new int[] { 5, 6 }, array[0].toArray());

            assertTrue(m.rowStreams().skip(3).toList().isEmpty());
            assertEquals(0, m.rowStreams().skip(5).toArray(IntStream[]::new).length);
            assertEquals(2, m.rowStreams(1, 3).count());

            final ObjIteratorEx<IntStream> it = matrixIterator(m.rowStreams(1, 3));
            assertArrayEquals(new int[] { 3, 4 }, it.next().toArray());
            assertArrayEquals(new int[] { 5, 6 }, it.next().toArray());
            assertFalse(it.hasNext());
            assertThrows(NoSuchElementException.class, it::next);
            assertTrue(it.toList().isEmpty());
            assertEquals(0, it.toArray(new IntStream[0]).length);

            final ObjIteratorEx<IntStream> partial = matrixIterator(m.rowStreams());
            assertArrayEquals(new int[] { 1, 2 }, partial.next().toArray());
            final IntStream[] rest = partial.toArray(new IntStream[3]);
            assertArrayEquals(new int[] { 3, 4 }, rest[0].toArray());
            assertArrayEquals(new int[] { 5, 6 }, rest[1].toArray());
            assertNull(rest[2]);
            assertFalse(partial.hasNext());
            assertTrue(partial.toList().isEmpty());

            final ObjIteratorEx<IntStream> listed = matrixIterator(m.rowStreams());
            listed.advance(1);
            final List<IntStream> listedRest = listed.toList();
            assertEquals(2, listedRest.size());
            assertArrayEquals(new int[] { 5, 6 }, listedRest.get(1).toArray());
            assertThrows(NoSuchElementException.class, listed::next);
        }

        @Test
        public void testRowStreamsWithZeroColumnRows() {
            IntMatrix zeroColumnMatrix = IntMatrix.wrap(new int[][] { {}, {}, {} });

            assertEquals(3, zeroColumnMatrix.rowCount());
            assertEquals(0, zeroColumnMatrix.columnCount());
            assertTrue(zeroColumnMatrix.isEmpty());

            List<int[]> rows = zeroColumnMatrix.rowStreams().map(IntStream::toArray).toList();
            assertEquals(3, rows.size());
            assertArrayEquals(new int[0], rows.get(0));
            assertArrayEquals(new int[0], rows.get(1));
            assertArrayEquals(new int[0], rows.get(2));
        }
    }

    @Nested
    class ColumnStreamsTests {

        @Test
        public void testColumnStreams() {
            List<int[]> columns = matrix.columnStreams().map(IntStream::toArray).toList();
            assertEquals(3, columns.size());
            assertArrayEquals(new int[] { 1, 4, 7 }, columns.get(0));
            assertArrayEquals(new int[] { 2, 5, 8 }, columns.get(1));
            assertArrayEquals(new int[] { 3, 6, 9 }, columns.get(2));

            assertEquals(0, emptyMatrix.columnStreams().count());
        }

        @Test
        public void testColumnStreamsRange() {
            List<int[]> columns = matrix.columnStreams(1, 3).map(IntStream::toArray).toList();
            assertEquals(2, columns.size());
            assertArrayEquals(new int[] { 2, 5, 8 }, columns.get(0));
            assertArrayEquals(new int[] { 3, 6, 9 }, columns.get(1));

            assertThrows(IndexOutOfBoundsException.class, () -> matrix.columnStreams(-1, 2));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.columnStreams(0, 4));
        }

        @Test
        public void testColumnStreams_Shape2By3_ArrayValues() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            List<int[]> columns = m.columnStreams().map(IntStream::toArray).toList();
            assertEquals(3, columns.size());
            assertArrayEquals(new int[] { 1, 4 }, columns.get(0));
            assertArrayEquals(new int[] { 2, 5 }, columns.get(1));
            assertArrayEquals(new int[] { 3, 6 }, columns.get(2));
            assertArrayEquals(new int[] { 5, 7, 9 }, m.columnStreams().mapToInt(IntStream::sum).toArray());
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 3, Long.MAX_VALUE })
        public void testColumnStreams_OuterCursorAdvanceCountAndExhaustion(final long amount) {
            final var matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            final int[][] expected = { new int[] { 1, 4, 7 }, new int[] { 2, 5, 8 }, new int[] { 3, 6, 9 } };
            final int skipped = (int) Math.max(0, Math.min(amount, expected.length));
            try (var stream = matrix.columnStreams()) {
                final var iterator = matrixIterator(stream);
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
            final var matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            final int[] expected = new int[] { 2, 5, 8 };
            final int skipped = (int) Math.max(0, Math.min(amount, expected.length));
            try (var columns = matrix.columnStreams(1, 2);
                 var values = columns.iterator().next()) {
                final var iterator = (IntIteratorEx) values.iterator();
                iterator.advance(amount);
                assertArrayEquals(Arrays.copyOfRange(expected, skipped, expected.length), iterator.toArray());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::nextInt);
            }
        }

        @Test
        public void testColumnStreams_InnerCountConsumesOnlyRemainingValues() {
            final var matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            try (var columns = matrix.columnStreams(1, 2);
                 var values = columns.iterator().next()) {
                final var iterator = (IntIteratorEx) values.iterator();
                assertTrue(iterator.hasNext());
                assertEquals(2, iterator.nextInt());
                assertEquals(2, iterator.count());
                assertEquals(0, iterator.count());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::nextInt);
            }
        }

        @Test
        public void testColumnStreams_IteratorConsumesColumnsAfterSkipAndAfterExhaustion() {
            final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });

            final List<IntStream> tail = m.columnStreams().skip(1).toList();
            assertEquals(2, tail.size());
            assertArrayEquals(new int[] { 2, 5 }, tail.get(0).toArray());
            assertArrayEquals(new int[] { 3, 6 }, tail.get(1).toArray());

            final IntStream[] array = m.columnStreams().skip(2).toArray(IntStream[]::new);
            assertEquals(1, array.length);
            assertArrayEquals(new int[] { 3, 6 }, array[0].toArray());

            assertTrue(m.columnStreams().skip(3).toList().isEmpty());
            assertEquals(0, m.columnStreams().skip(5).toArray(IntStream[]::new).length);
            assertEquals(2, m.columnStreams(0, 2).count());

            final ObjIteratorEx<IntStream> it = matrixIterator(m.columnStreams(1, 3));
            assertArrayEquals(new int[] { 2, 5 }, it.next().toArray());
            assertArrayEquals(new int[] { 3, 6 }, it.next().toArray());
            assertFalse(it.hasNext());
            assertThrows(NoSuchElementException.class, it::next);
            assertTrue(it.toList().isEmpty());
            assertEquals(0, it.toArray(new IntStream[0]).length);

            final ObjIteratorEx<IntStream> partial = matrixIterator(m.columnStreams());
            assertArrayEquals(new int[] { 1, 4 }, partial.next().toArray());
            final IntStream[] rest = partial.toArray(new IntStream[3]);
            assertArrayEquals(new int[] { 2, 5 }, rest[0].toArray());
            assertArrayEquals(new int[] { 3, 6 }, rest[1].toArray());
            assertNull(rest[2]);
            assertFalse(partial.hasNext());

            final ObjIteratorEx<IntStream> listed = matrixIterator(m.columnStreams());
            listed.advance(1);
            final List<IntStream> listedRest = listed.toList();
            assertEquals(2, listedRest.size());
            assertArrayEquals(new int[] { 3, 6 }, listedRest.get(1).toArray());
            assertThrows(NoSuchElementException.class, listed::next);

            // Rowless and columnless shapes still produce one empty inner stream per column or row.
            assertEquals(3, IntMatrix.empty().resize(0, 3).columnStreams().toList().size());
            assertEquals(2, IntMatrix.wrap(new int[2][0]).rowStreams().toList().size());
        }

        @Test
        public void testZeroByNShapeFlowsThroughResultsAndColumnStreams() {
            IntMatrix zeroByThree = IntMatrix.random(0, 3, new Random(1L));
            assertEquals(3, zeroByThree.copy().columnCount());
            assertEquals(3, zeroByThree.copyRows(0, 0).columnCount());
            assertEquals(2, zeroByThree.copyRegion(0, 0, 1, 3).columnCount());
            assertEquals(5, zeroByThree.resize(0, 5).columnCount());
            assertEquals(6, zeroByThree.pad(0, 0, 1, 2).columnCount());
            assertEquals(3, zeroByThree.map(v -> v).columnCount());
            assertEquals(3, zeroByThree.boxed().columnCount());
            assertEquals(3, zeroByThree.toLongMatrix().columnCount());
            assertEquals(6, zeroByThree.repeatElements(2, 2).columnCount());

            List<IntStream> columns = zeroByThree.columnStreams().toList();
            assertEquals(3, columns.size());
            columns.forEach(column -> assertEquals(0L, column.count()));

            IntMatrix zeroProduct = IntMatrix.random(0, 2).matrixMultiply(IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } }));
            assertEquals(0, zeroProduct.rowCount());
            assertEquals(3, zeroProduct.columnCount());
            assertEquals(3, IntMatrix.random(0, 2).matrixMultiplyWidened(IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } })).columnCount());
        }
    }

    @Nested
    class ForEachTests {

        @Test
        public void testForEach() {
            List<Integer> values = new ArrayList<>();
            matrix.forEach(values::add);
            assertEquals(9, values.size());
            for (int i = 0; i < 9; i++) {
                assertEquals(i + 1, values.get(i).intValue());
            }
        }

        @Test
        public void testForEachWithBounds() {
            List<Integer> values = new ArrayList<>();
            matrix.forEach(1, 3, 1, 3, values::add);
            assertEquals(List.of(5, 6, 8, 9), values);

            assertThrows(IndexOutOfBoundsException.class, () -> matrix.forEach(-1, 2, 0, 2, v -> {
            }));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.forEach(0, 4, 0, 2, v -> {
            }));
        }

        @Test
        public void testForEachRange_SequentialRowMajor_AndParallelCompleteness() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> {
                final List<Integer> seq = new ArrayList<>();
                m.forEach(0, 3, 0, 2, seq::add);
                assertEquals(List.of(1, 2, 3, 4, 5, 6), seq);
            });

            // Parallel: order is unspecified, but every element is visited exactly once.
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> {
                final AtomicInteger count = new AtomicInteger();
                final java.util.concurrent.atomic.AtomicLong sum = new java.util.concurrent.atomic.AtomicLong();
                m.forEach(0, 3, 0, 2, v -> {
                    count.incrementAndGet();
                    sum.addAndGet(v);
                });
                assertEquals(6, count.get());
                assertEquals(21L, sum.get());
            });
        }

        @Test
        public void testForEachStopsAtTheFailingElementInSequentialMode() {
            final IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final IllegalStateException failure = new IllegalStateException("stop at the second element");
            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> {
                for (final boolean selectedRegion : new boolean[] { false, true }) {
                    final List<Integer> visited = new ArrayList<>();
                    final Throwables.IntConsumer<RuntimeException> action = value -> {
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
                    assertEquals(selectedRegion ? List.of(2, 3) : List.of(1, 2), visited);
                }
            });
        }

        @ParameterizedTest
        @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
        public void testForEach_ExplicitModesVisitSelectedRegionExactlyOnce(final ParallelMode mode) {
            Matrices.runWithParallelMode(mode, () -> {
                final var matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
                final var values = new ConcurrentLinkedQueue<Integer>();
                matrix.forEach(0, 2, 1, 3, values::add);
                assertEquals(List.of(2, 3, 5, 6), values.stream().sorted().toList());
                assertEquals(IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } }), matrix);
            });
        }

        @Test
        public void testForEachNullAction() {
            assertThrows(IllegalArgumentException.class, () -> matrix.forEach((Throwables.IntConsumer<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> matrix.forEach(0, matrix.rowCount(), 0, matrix.columnCount(), (Throwables.IntConsumer<RuntimeException>) null));
        }

        @Test
        public void testForEachWithEmptyMatrix() {
            IntMatrix empty = IntMatrix.empty();
            List<Integer> values = new ArrayList<>();
            empty.forEach(values::add);
            assertTrue(values.isEmpty());
        }

        @Test
        public void testForEachWithSingleElement() {
            IntMatrix single = IntMatrix.wrap(new int[][] { { 42 } });
            List<Integer> values = new ArrayList<>();
            single.forEach(values::add);
            assertEquals(List.of(42), values);
        }
    }

    @Nested
    class ToMultilineStringTests {

        @Test
        public void testToMultilineStringWithExtremeIntValues() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { Integer.MIN_VALUE, 0, Integer.MAX_VALUE } });
            String printed = m.toMultilineString();
            assertNotNull(printed);
            assertTrue(printed.contains(String.valueOf(Integer.MIN_VALUE)));
            assertTrue(printed.contains(String.valueOf(Integer.MAX_VALUE)));
        }

        @Test
        public void testToMultilineStringNonEmptyReturnsNonNullFormattedString() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            String printed = m.toMultilineString();
            assertNotNull(printed);
            assertTrue(printed.contains("1"));
            assertTrue(printed.contains("4"));
            assertFalse(printed.equals("null"));
        }

        @Test
        public void testToMultilineStringEmptyReturnsBracketsLiteral() {
            IntMatrix empty = IntMatrix.empty();
            String printed = empty.toMultilineString();
            assertEquals("[]", printed);
        }
    }

    @Nested
    class HashCodeTests {

        @Test
        public void testHashCode() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m3 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 4, 3 } });

            assertEquals(m1.hashCode(), m2.hashCode());
            assertNotEquals(m1.hashCode(), m3.hashCode());
        }
    }

    @Nested
    class EqualsTests {

        @Test
        public void testEquals() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m3 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 4, 3 } });
            IntMatrix m4 = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });

            assertTrue(m1.equals(m1));
            assertEquals(m1, m2);
            assertEquals(m1.hashCode(), m2.hashCode());
            assertNotEquals(m1, m3);
            assertNotEquals(m1, m4);
            assertFalse(m1.equals(null));
            assertFalse(m1.equals("not a matrix"));
        }

        @Test
        public void testEquals_DifferentRowCountsWithEqualColumnCounts() {
            final var longer = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final var shorter = IntMatrix.wrap(new int[][] { { 1, 2 } });
            assertFalse(longer.equals(shorter));
            assertFalse(shorter.equals(longer));
        }
    }

    @Nested
    class ToStringTests {

        @Test
        public void testToString_Shape2By2() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            String str = m.toString();
            assertNotNull(str);
            assertTrue(str.contains("1"));
            assertTrue(str.contains("2"));
            assertTrue(str.contains("3"));
            assertTrue(str.contains("4"));
        }

        @Test
        public void testIntMatrixToString() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertEquals("[[1, 2, 3], [4, 5, 6]]", matrix.toString());
        }
    }

    @Nested
    class ElementTypeTests {

        @Test
        public void testElementType() {
            assertEquals(int.class, matrix.elementType());
        }
    }

    @Nested
    class UnsafeBackingArrayTests {

        @Test
        public void testToArray() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            int[][] arr = m.unsafeBackingArray();
            assertEquals(2, arr.length);
            assertEquals(2, arr[0].length);
            assertArrayEquals(new int[] { 1, 2 }, arr[0]);
            assertArrayEquals(new int[] { 3, 4 }, arr[1]);
        }

        @Test
        public void testUnsafeBackingArray_RowsAreLiveOuterArrayIsNew() {
            final IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });

            final int[][] outer = matrix.unsafeBackingArray();
            assertNotSame(outer, matrix.unsafeBackingArray());
            assertSame(matrix.rowView(0), outer[0]);

            outer[0][0] = 10;
            assertEquals(10, matrix.get(0, 0));

            outer[1] = new int[] { 99, 99 };
            assertEquals(3, matrix.get(1, 0));
        }
    }

    @Nested
    class ElementCountTests {

        @Test
        public void testElementCount() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertEquals(6, m.elementCount());
        }

        @Test
        public void testElementCount_Empty() {
            IntMatrix m = IntMatrix.empty();
            assertEquals(0, m.elementCount());
        }
    }

    @Nested
    class IsEmptyTests {

        @Test
        public void testIsEmpty() {
            assertTrue(IntMatrix.empty().isEmpty());
            assertFalse(IntMatrix.wrap(new int[][] { { 1 } }).isEmpty());
        }
    }

    @Nested
    class IsSameShapeTests {

        @Test
        public void testIsSameShape() {
            IntMatrix m1 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            IntMatrix m2 = IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } });
            IntMatrix m3 = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });

            assertTrue(m1.isSameShape(m2));
            assertFalse(m1.isSameShape(m3));
        }

        @Test
        public void testIsSameShape_EmptyMatrices() {
            IntMatrix e1 = IntMatrix.empty();
            IntMatrix e2 = IntMatrix.empty();
            assertTrue(e1.isSameShape(e2));
        }

        @Test
        public void testIsSameShape_NullThrows() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1 } });
            assertThrows(IllegalArgumentException.class, () -> m.isSameShape(null));
        }
    }

    @Nested
    class ReshapeTests {

        @Test
        public void testReshape() {
            IntMatrix reshaped = matrix.reshape(1, 9);
            assertEquals(1, reshaped.rowCount());
            assertEquals(9, reshaped.columnCount());
            for (int i = 0; i < 9; i++) {
                assertEquals(i + 1, reshaped.get(0, i));
            }

            IntMatrix reshaped2 = reshaped.reshape(3, 3);
            assertEquals(matrix, reshaped2);

            IntMatrix emptyReshaped = emptyMatrix.reshapeAndPad(2, 3);
            assertEquals(2, emptyReshaped.rowCount());
            assertEquals(3, emptyReshaped.columnCount());

            assertThrows(IllegalArgumentException.class, () -> matrix.reshape(1, 4));
            assertThrows(IllegalArgumentException.class, () -> matrix.reshape(2, 2));
        }

        @Test
        public void testReshape_Shape2By3_DimensionsAndRowMajorValues() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            IntMatrix reshaped = m.reshape(3, 2);
            assertEquals(3, reshaped.rowCount());
            assertEquals(2, reshaped.columnCount());
            assertEquals(1, reshaped.get(0, 0));
            assertEquals(2, reshaped.get(0, 1));
            assertEquals(3, reshaped.get(1, 0));
            assertEquals(4, reshaped.get(1, 1));
            assertEquals(6, reshaped.get(2, 1));
        }

        @Test
        public void testReshapeToZeroColumnsFromEmpty() {
            IntMatrix reshaped = IntMatrix.empty().reshape(0, 0);
            assertEquals(0, reshaped.rowCount());
            assertEquals(0, reshaped.columnCount());
        }

        @Test
        public void testRejectUnrepresentableZeroRowNonZeroColumnShape() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertThrows(IllegalArgumentException.class, () -> matrix.reshape(0, 1));
        }
    }

    @Nested
    class FlipVerticallyInPlaceTests {

        @Test
        public void testFlipVerticallyInPlace() {
            IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            matrix.flipVerticallyInPlace();
            assertArrayEquals(new int[] { 5, 6 }, matrix.rowView(0));
            assertArrayEquals(new int[] { 3, 4 }, matrix.rowView(1));
            assertArrayEquals(new int[] { 1, 2 }, matrix.rowView(2));
        }
    }

    @Nested
    class ForEachIndicesTests {

        @Test
        public void testForEachIndex() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            List<String> indices = new ArrayList<>();
            m.forEachIndices((r, c) -> indices.add(r + "," + c));
            assertEquals(4, indices.size());
            assertTrue(indices.contains("0,0"));
            assertTrue(indices.contains("0,1"));
            assertTrue(indices.contains("1,0"));
            assertTrue(indices.contains("1,1"));
        }

        @Test
        public void testForEachIndices_SequentialRowMajor_AndParallelCompleteness() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> {
                final List<String> seq = new ArrayList<>();
                m.forEachIndices((i, j) -> seq.add(i + "," + j));
                assertEquals(List.of("0,0", "0,1", "1,0", "1,1", "2,0", "2,1"), seq);
            });

            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> {
                final AtomicInteger count = new AtomicInteger();
                final java.util.Set<String> visited = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
                m.forEachIndices((i, j) -> {
                    count.incrementAndGet();
                    visited.add(i + "," + j);
                });
                assertEquals(6, count.get());
                assertEquals(6, visited.size());
            });
        }
    }

    @Nested
    class MainDiagonalPointsTests {

        @Test
        public void testPointsMainDiagonal() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            List<Sheet.Point> points = m.mainDiagonalPoints().toList();
            assertEquals(3, points.size());
            assertEquals(0, points.get(0).rowIndex());
            assertEquals(0, points.get(0).columnIndex());
            assertEquals(2, points.get(2).rowIndex());
            assertEquals(2, points.get(2).columnIndex());
        }

        @Test
        public void testPointsMainDiagonal_NonSquare() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            List<Sheet.Point> points = m.mainDiagonalPoints().toList();
            assertEquals(2, points.size());
            assertEquals(1, points.get(1).rowIndex());
            assertEquals(1, points.get(1).columnIndex());
        }
    }

    @Nested
    class AntiDiagonalPointsTests {

        @Test
        public void testPointsAntiDiagonal() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
            List<Sheet.Point> points = m.antiDiagonalPoints().toList();
            assertEquals(3, points.size());
            assertEquals(0, points.get(0).rowIndex());
            assertEquals(2, points.get(0).columnIndex());
            assertEquals(2, points.get(2).rowIndex());
            assertEquals(0, points.get(2).columnIndex());
        }

        @Test
        public void testPointsAntiDiagonal_NonSquare() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            List<Sheet.Point> points = m.antiDiagonalPoints().toList();
            assertEquals(2, points.size());
            assertEquals(2, points.get(0).columnIndex());
            assertEquals(1, points.get(1).columnIndex());
        }
    }

    @Nested
    class RowMajorPointsTests {

        @Test
        public void testRowMajorPoints() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            List<Sheet.Point> points = m.rowMajorPoints().toList();
            assertEquals(4, points.size());
            assertEquals(0, points.get(0).rowIndex());
            assertEquals(0, points.get(0).columnIndex());
            assertEquals(1, points.get(3).rowIndex());
            assertEquals(1, points.get(3).columnIndex());
        }

        @Test
        public void testRowMajorPoints_Range() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            List<Sheet.Point> points = m.rowMajorPoints(1, 3).toList();
            assertEquals(4, points.size());
            assertEquals(1, points.get(0).rowIndex());
        }

        @Test
        public void testRowMajorPoints_SingleRow() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            List<Sheet.Point> points = m.rowMajorPoints(0, 1).toList();
            assertEquals(2, points.size());
            assertEquals(0, points.get(0).rowIndex());
            assertEquals(0, points.get(0).columnIndex());
        }
    }

    @Nested
    class ColumnMajorPointsTests {

        @Test
        public void testColumnMajorPoints() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            List<Sheet.Point> points = m.columnMajorPoints().toList();
            assertEquals(4, points.size());
            assertEquals(0, points.get(0).rowIndex());
            assertEquals(0, points.get(0).columnIndex());
        }

        @Test
        public void testColumnMajorPoints_Range() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            List<Sheet.Point> points = m.columnMajorPoints(0, 2).toList();
            assertEquals(4, points.size());
        }

        @Test
        public void testColumnMajorPoints_SingleColumn() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            List<Sheet.Point> points = m.columnMajorPoints(1, 2).toList();
            assertEquals(2, points.size());
            assertEquals(1, points.get(0).columnIndex());
        }
    }

    @Nested
    class RowPointsTests {

        @Test
        public void testRowPoints() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            List<List<Sheet.Point>> rows = m.rowPoints().map(s -> s.toList()).toList();
            assertEquals(3, rows.size());
            assertEquals(2, rows.get(0).size());
            assertEquals(0, rows.get(0).get(0).rowIndex());
            assertEquals(2, rows.get(2).get(0).rowIndex());
        }

        @Test
        public void testRowPoints_Range() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            List<List<Sheet.Point>> rows = m.rowPoints(1, 3).map(s -> s.toList()).toList();
            assertEquals(2, rows.size());
            assertEquals(1, rows.get(0).get(0).rowIndex());
        }
    }

    @Nested
    class ColumnPointsTests {

        @Test
        public void testColumnPoints() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            List<List<Sheet.Point>> cols = m.columnPoints().map(s -> s.toList()).toList();
            assertEquals(3, cols.size());
            assertEquals(2, cols.get(0).size());
            assertEquals(0, cols.get(0).get(0).columnIndex());
        }

        @Test
        public void testColumnPoints_Range() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            List<List<Sheet.Point>> cols = m.columnPoints(1, 3).map(s -> s.toList()).toList();
            assertEquals(2, cols.size());
            assertEquals(1, cols.get(0).get(0).columnIndex());
        }
    }

    @Nested
    class AcceptTests {

        @Test
        public void testAccept() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            int[] sum = { 0 };
            m.accept(matrix -> {
                IntList flat = matrix.flatten();
                for (int i = 0; i < flat.size(); i++) {
                    sum[0] += flat.get(i);
                }
            });
            assertEquals(10, sum[0]);
        }

        @Test
        public void testAccept_NullThrows() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1 } });
            assertThrows(IllegalArgumentException.class, () -> m.accept(null));
        }
    }

    @Nested
    class ApplyTests {

        @Test
        public void testApply() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            long count = m.apply(matrix -> matrix.elementCount());
            assertEquals(4, count);
        }

        @Test
        public void testApply_NullThrows() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1 } });
            assertThrows(IllegalArgumentException.class, () -> m.apply(null));
        }
    }

    @Nested
    class PrintlnTests {

        @Test
        public void testPrintln() {
            IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertFalse(m.isEmpty());
            assertDoesNotThrow(() -> m.println());

            IntMatrix empty = IntMatrix.empty();
            assertTrue(empty.isEmpty());
            assertDoesNotThrow(() -> empty.println());
        }
    }
}
