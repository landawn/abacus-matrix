package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.Serializable;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.landawn.abacus.util.DoubleList;
import com.landawn.abacus.util.IntList;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

class AbstractMatrixTest extends MatrixTestSupport {

    private static final String[] PRIMITIVE_TYPES = { "boolean", "byte", "char", "short", "int", "long", "float", "double" };

    private IntMatrix createTestMatrix() {
        return IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
    }

    private IntMatrix createTestMatrix2x3() {
        return IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
    }

    private static List<AbstractMatrix<?, ?, ?, ?, ?>> allNineTypes(final int rowCount, final int columnCount) {
        // copyRows(0, rowCount) keeps the logical column count even when rowCount == 0.
        final int backingRows = Math.max(rowCount, 1);
        final List<AbstractMatrix<?, ?, ?, ?, ?>> result = new ArrayList<>();
        result.add(BooleanMatrix.wrap(new boolean[backingRows][columnCount]).copyRows(0, rowCount));
        result.add(ByteMatrix.wrap(new byte[backingRows][columnCount]).copyRows(0, rowCount));
        result.add(CharMatrix.wrap(new char[backingRows][columnCount]).copyRows(0, rowCount));
        result.add(ShortMatrix.wrap(new short[backingRows][columnCount]).copyRows(0, rowCount));
        result.add(IntMatrix.wrap(new int[backingRows][columnCount]).copyRows(0, rowCount));
        result.add(LongMatrix.wrap(new long[backingRows][columnCount]).copyRows(0, rowCount));
        result.add(FloatMatrix.wrap(new float[backingRows][columnCount]).copyRows(0, rowCount));
        result.add(DoubleMatrix.wrap(new double[backingRows][columnCount]).copyRows(0, rowCount));
        result.add(Matrix.wrap(Integer.class, new Integer[backingRows][columnCount]).copyRows(0, rowCount));
        return result;
    }

    private static void assertShape(final String context, final AbstractMatrix<?, ?, ?, ?, ?> matrix, final int rowCount, final int columnCount) {
        assertEquals(rowCount + "x" + columnCount, matrix.rowCount() + "x" + matrix.columnCount(), context);
    }

    private static java.util.stream.Stream<Arguments> matrixDimensions() {
        return java.util.stream.Stream.of(Arguments.of("square", IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), 2, 2, 4L),
                Arguments.of("rectangle", IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } }), 2, 3, 6L),
                Arguments.of("large rectangle", IntMatrix.wrap(new int[100][50]), 100, 50, 5000L),
                Arguments.of("large square", IntMatrix.wrap(new int[100][100]), 100, 100, 10_000L),
                Arguments.of("single element", IntMatrix.wrap(new int[][] { { 42 } }), 1, 1, 1L), Arguments.of("empty", IntMatrix.empty(), 0, 0, 0L),
                Arguments.of("empty zero-length 2D array", IntMatrix.wrap(new int[][] {}), 0, 0, 0L),
                Arguments.of("empty zero-row array with ignored width", IntMatrix.wrap(new int[0][5]), 0, 0, 0L),
                Arguments.of("single row", IntMatrix.wrap(new int[][] { { 1, 2, 3, 4, 5 } }), 1, 5, 5L),
                Arguments.of("single column", IntMatrix.wrap(new int[][] { { 1 }, { 2 }, { 3 }, { 4 } }), 4, 1, 4L),
                Arguments.of("zero rows with columns", IntMatrix.empty().resize(0, 4), 0, 4, 0L),
                Arguments.of("rows with zero columns", IntMatrix.wrap(new int[3][0]), 3, 0, 0L),
                Arguments.of("five rows with zero columns", IntMatrix.wrap(new int[5][0]), 5, 0, 0L));
    }

    private static com.sun.management.ThreadMXBean allocationBeanOrNull() {
        final java.lang.management.ThreadMXBean bean = java.lang.management.ManagementFactory.getThreadMXBean();

        if (bean instanceof com.sun.management.ThreadMXBean sun && sun.isThreadAllocatedMemorySupported() && sun.isThreadAllocatedMemoryEnabled()) {
            return sun;
        }

        return null;
    }

    private static long allocatedByCurrentThread(final com.sun.management.ThreadMXBean threads, final Runnable action) {
        final long before = threads.getCurrentThreadAllocatedBytes();
        action.run();
        return threads.getCurrentThreadAllocatedBytes() - before;
    }

    private static boolean retains(final Object root, final Object target) throws IllegalAccessException {
        final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        final ArrayDeque<Object> pending = new ArrayDeque<>();
        pending.add(root);

        while (!pending.isEmpty()) {
            final Object value = pending.removeFirst();

            if (value == target) {
                return true;
            }

            if (!seen.add(value)) {
                continue;
            }

            if (value instanceof Object[] arr) {
                for (final Object element : arr) {
                    if (element != null) {
                        pending.add(element);
                    }
                }
                continue;
            }

            if (!value.getClass().getName().startsWith("com.landawn.")) {
                continue;
            }

            for (Class<?> type = value.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
                for (final Field field : type.getDeclaredFields()) {
                    if (!Modifier.isStatic(field.getModifiers()) && !field.getType().isPrimitive() && field.trySetAccessible()) {
                        final Object child = field.get(value);

                        if (child != null) {
                            pending.add(child);
                        }
                    }
                }
            }
        }

        return false;
    }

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

    private static AbstractMatrix<?, ?, ?, ?, ?> randomPrimitiveMatrix(final String type, final int rows, final int columns, final Random rnd) {
        final AbstractMatrix<?, ?, ?, ?, ?> m = switch (type) {
            case "boolean" -> {
                final boolean[][] a = new boolean[rows][columns];
                for (final boolean[] row : a) {
                    for (int j = 0; j < columns; j++) {
                        row[j] = rnd.nextBoolean();
                    }
                }
                yield BooleanMatrix.wrap(a);
            }
            case "byte" -> {
                final byte[][] a = new byte[rows][columns];
                for (final byte[] row : a) {
                    rnd.nextBytes(row);
                }
                yield ByteMatrix.wrap(a);
            }
            case "char" -> {
                final char[][] a = new char[rows][columns];
                final char[] specials = { 'a', 'Z', '\n', '\t', '\'', '\\', (char) 0, (char) 0x7f, (char) 0xd800, (char) 0xffff };
                for (final char[] row : a) {
                    for (int j = 0; j < columns; j++) {
                        row[j] = rnd.nextInt(4) == 0 ? specials[rnd.nextInt(specials.length)] : (char) rnd.nextInt(0x10000);
                    }
                }
                yield CharMatrix.wrap(a);
            }
            case "short" -> {
                final short[][] a = new short[rows][columns];
                for (final short[] row : a) {
                    for (int j = 0; j < columns; j++) {
                        row[j] = (short) rnd.nextInt();
                    }
                }
                yield ShortMatrix.wrap(a);
            }
            case "int" -> {
                final int[][] a = new int[rows][columns];
                for (final int[] row : a) {
                    for (int j = 0; j < columns; j++) {
                        row[j] = rnd.nextInt(8) == 0 ? Integer.MIN_VALUE : rnd.nextInt();
                    }
                }
                yield IntMatrix.wrap(a);
            }
            case "long" -> {
                final long[][] a = new long[rows][columns];
                for (final long[] row : a) {
                    for (int j = 0; j < columns; j++) {
                        row[j] = rnd.nextInt(8) == 0 ? Long.MIN_VALUE : rnd.nextLong();
                    }
                }
                yield LongMatrix.wrap(a);
            }
            case "float" -> {
                final float[][] a = new float[rows][columns];
                final float[] specials = { Float.NaN, Float.NEGATIVE_INFINITY, -0.0f, Float.MIN_VALUE, -Float.MAX_VALUE };
                for (final float[] row : a) {
                    for (int j = 0; j < columns; j++) {
                        row[j] = rnd.nextInt(4) == 0 ? specials[rnd.nextInt(specials.length)] : (float) rnd.nextGaussian();
                    }
                }
                yield FloatMatrix.wrap(a);
            }
            default -> {
                final double[][] a = new double[rows][columns];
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

    @Nested
    class ConstructorTests {

        static java.util.stream.Stream<Arguments> jaggedArrays() {
            return java.util.stream.Stream.of(Arguments.of("second row longer", new int[][] { { 1, 2 }, { 3, 4, 5 } }),
                    Arguments.of("middle row shorter", new int[][] { { 1, 2, 3 }, { 4, 5 }, { 7, 8, 9 } }),
                    Arguments.of("third row longer", new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6, 7 } }));
        }

        @Test
        public void constructorPreservesRectangularDimensions() {
            final IntMatrix square = createTestMatrix();
            assertEquals(3, square.rowCount());
            assertEquals(3, square.columnCount());
            assertEquals(9, square.elementCount());

            final IntMatrix singleRow = IntMatrix.wrap(new int[][] { { 1, 2, 3 } });
            assertEquals(1, singleRow.rowCount());
            assertEquals(3, singleRow.columnCount());

            final IntMatrix emptyRows = IntMatrix.wrap(new int[][] { {}, {} });
            assertEquals(2, emptyRows.rowCount());
            assertEquals(0, emptyRows.columnCount());
            assertEquals(0, emptyRows.elementCount());
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("jaggedArrays")
        public void constructorRejectsInconsistentRowLengths(final String scenario, final int[][] jagged) {
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(jagged));
        }

        @Test
        public void rectangularValidationMessageInterpolatesValues() {
            final IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> Matrix.wrap(new Integer[][] { { 1, 2 }, { 3 } }));

            assertFalse(ex.getMessage().contains("{}"));
            // The message names the expected width and the offending row, and must not attribute the
            // expected width to a row: on the explicit-columnCount path it does not come from row 0.
            assertTrue(ex.getMessage().contains("expected 2 columns per row"), ex.getMessage());
            assertTrue(ex.getMessage().contains("row 1"), ex.getMessage());
        }

        @Test
        public void wrapRejectsDuplicateRows() {
            final int[] sharedRow = { 1 };
            final int[][] backingArray = { sharedRow, sharedRow };

            assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(backingArray));
            assertThrows(IllegalArgumentException.class, () -> new IntMatrix(backingArray));
        }

        @Test
        public void constructorRejectsNegativeExplicitColumnCount() {
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrapResult(new int[0][], -1));
        }

        @Test
        public void constructorReportsLaterAndFirstIndexOfDuplicateRowInTallInputs() {
            final int n = 70_000;
            final int[][] rows = new int[n][];

            for (int i = 0; i < n; i++) {
                rows[i] = new int[] { i, -i };
            }

            assertEquals(n, IntMatrix.wrap(rows).rowCount());

            for (final int[] pair : new int[][] { { 0, 1 }, { 0, n - 1 }, { n / 2, n - 1 }, { n - 2, n - 1 }, { 128, 129 } }) {
                final int[][] withDuplicate = rows.clone();
                withDuplicate[pair[1]] = withDuplicate[pair[0]];
                final IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(withDuplicate));
                assertEquals("Rows must have independent storage: row " + pair[1] + " is the same array as row " + pair[0], e.getMessage());
            }

            final int[][] empties = new int[n][];

            for (int i = 0; i < n; i++) {
                empties[i] = new int[0];
            }

            assertEquals(n, IntMatrix.wrap(empties).rowCount());
            empties[n - 1] = empties[3];
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(empties));
        }

        @Test
        public void constructorReportsWhicheverRowProblemComesFirst() {
            final int[] shared = { 1 };
            final IllegalArgumentException duplicateFirst = assertThrows(IllegalArgumentException.class,
                    () -> IntMatrix.wrap(new int[][] { shared, shared, null }));
            assertEquals("Rows must have independent storage: row 1 is the same array as row 0", duplicateFirst.getMessage());

            final IllegalArgumentException nullFirst = assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(new int[][] { shared, null, shared }));
            assertEquals("Row 1 cannot be null", nullFirst.getMessage());
        }

        @Test
        void wrappingIndexesAlreadyCheckedRowsAndStopsAtFirstDuplicate() {
            final int limit = AbstractMatrix.SMALL_ROW_IDENTITY_SCAN_LIMIT;
            for (final int duplicate : new int[] { limit - 1, limit, limit + 1 }) {
                final char[][] chars = new char[limit + 3][1];
                final String[][] strings = new String[limit + 3][1];
                chars[duplicate] = chars[2];
                strings[duplicate] = strings[2];
                chars[duplicate + 1] = null;
                strings[duplicate + 1] = null;
                final String expected = "Rows must have independent storage: row " + duplicate + " is the same array as row 2";
                assertEquals(expected, assertThrows(IllegalArgumentException.class, () -> CharMatrix.wrap(chars)).getMessage());
                assertEquals(expected, assertThrows(IllegalArgumentException.class, () -> Matrix.wrap(String.class, strings)).getMessage());
            }
        }

        @Test
        void earlyInvalidRowNeedsOnlyTheOuterSnapshot() {
            final int[][] rows = new int[200_000][];
            rows[0] = rows[1] = new int[1];
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(rows[0], rows[1]));
            final long[] allocated = allocatedBy(() -> assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(rows)));
            if (allocated != null) {
                // Allow either compressed or uncompressed references and incidental exception costs.
                assertTrue(allocated[0] - allocated[1] < 8L * rows.length + 131_072);
            }
        }

        @Test
        public void constructorValidatesNullRowZeroImmediatelyOnTallInputs() {
            // Row 0 null is validated immediately before allocating RowIdentityIndex even on tall inputs.
            final int[][] tallNullRow0 = new int[10_000][];
            assertEquals("Row 0 cannot be null", assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(tallNullRow0)).getMessage());
        }
    }

    @Nested
    class CopyRowsFromTests {

        @Test
        public void copyFromWithAliasedSourceRowsMatchesIndependentSnapshot() {
            final Random random = new Random(26);

            for (int trial = 0; trial < 3000; trial++) {
                // Exercise both the direct scan and the identity index, including sparse writes.
                final int rowCount = 1 + random.nextInt(trial % 2 == 0 ? 6 : 64);
                final int columnCount = 1 + random.nextInt(trial % 3 == 0 ? 48 : 5);
                final IntMatrix matrix = IntMatrix.random(rowCount, columnCount, random);
                final int[][] source = new int[1 + random.nextInt(rowCount + 2)][];

                for (int i = 0; i < source.length; i++) {
                    final int pick = random.nextInt(5);
                    source[i] = pick == 0 ? null : pick == 1 ? new int[random.nextInt(columnCount + 2)] : matrix.rowView(random.nextInt(rowCount));
                }

                final int destRow = random.nextInt(rowCount);
                final int destColumn = random.nextInt(columnCount);

                // Reference: the same copy into a deep copy, reading from deep copies of the source rows.
                final IntMatrix expected = matrix.copy();
                final int[][] independentSource = new int[source.length][];

                for (int i = 0; i < source.length; i++) {
                    independentSource[i] = source[i] == null ? null : source[i].clone();
                }

                expected.copyFrom(destRow, destColumn, independentSource);
                matrix.copyFrom(destRow, destColumn, source);
                assertEquals(expected, matrix, "trial " + trial);
            }
        }

        @Test
        public void copyFromShiftingTallMatrixOntoItselfUsesOriginalRows() {
            final int n = 5000;
            final IntMatrix matrix = IntMatrix.range(0, n).reshape(n, 1);
            final int[][] ownRows = new int[n][];

            for (int i = 0; i < n; i++) {
                ownRows[i] = matrix.rowView(i);
            }

            // Shift every row down by one and repeat row 0 as the last source row: each written row is also read later.
            final int[][] source = new int[n][];
            source[0] = ownRows[n - 1];
            System.arraycopy(ownRows, 0, source, 1, n - 1);
            matrix.copyFrom(source);

            assertEquals(n - 1, matrix.get(0, 0));

            for (int i = 1; i < n; i++) {
                assertEquals(i - 1, matrix.get(i, 0));
            }
        }

        @ParameterizedTest
        @ValueSource(ints = { 6, 17 })
        public void reversedWindowsKeepPhysicalRowsAndCopyOverlappingChunksFromRight(final int height) {
            final int width = 16_397;
            final IntMatrix matrix = IntMatrix.range(0, (height + 2) * width).reshape(height + 2, width);
            final int[][] rows = matrix.unsafeBackingArray();
            final int[][] reversed = Arrays.copyOfRange(rows, 1, height + 1);
            Collections.reverse(Arrays.asList(reversed));
            matrix.copyFrom(1, 3, reversed);

            for (int i = 0; i < rows.length; i++) {
                assertSame(rows[i], matrix.rowView(i));
                for (int j = 0; j < width; j++) {
                    final boolean copied = i > 0 && i <= height && j >= 3;
                    assertEquals(copied ? (height + 1 - i) * width + j - 3 : i * width + j, rows[i][j]);
                }
            }
        }

        @Test
        @SuppressWarnings("deprecation")
        public void reversingNarrowerRowsPreservesFailureOrder() {
            final Number[][] rows = { new Number[20], new Integer[20], new Number[20], new Number[20] };
            rows[0][0] = 0;
            rows[1][0] = 1;
            rows[2][0] = 2;
            rows[2][1] = 2.5;
            rows[3][0] = 3;
            final Matrix<Number> matrix = new Matrix<>(rows);
            final Number[][] reversed = { rows[3], rows[2], rows[1], rows[0] };
            assertThrows(ArrayStoreException.class, () -> matrix.copyFrom(reversed));
            assertArrayEquals(new Number[] { 3, 2, 2, 3 }, matrix.columnCopy(0));
            assertArrayEquals(new Number[] { null, null, 2.5, null }, matrix.columnCopy(1));
        }
    }

    @Nested
    class SnapshotRowsIfBackingRowsTests {

        @Test
        public void rowSnapshotRejectsNullOnlyWhenThereAreBackingRows() {
            assertNull(IntMatrix.empty().snapshotRowsIfBackingRows(null, 0, 0));
            assertNull(IntMatrix.empty().resize(0, 3).snapshotRowsIfBackingRows(null, 0, 0));

            final IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> IntMatrix.wrap(new int[] { 1 }).snapshotRowsIfBackingRows(null, 0, 0));
            assertTrue(failure.getMessage().contains(cs.source));
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(new int[0]).snapshotRowsIfBackingRows(null, 0, 0));

            // Two destination rows, so the multi-row path (not the single-row shortcut) must hand back the
            // original array when its null and foreign rows alias nothing.
            final IntMatrix matrix = IntMatrix.wrap(new int[] { 1 }, new int[] { 3 });
            final int[][] rows = { null, new int[] { 2 } };
            assertSame(rows, matrix.snapshotRowsIfBackingRows(rows, 0, 0));
            assertThrows(IllegalArgumentException.class, () -> matrix.setAntiDiagonal(null));
        }

        @Test
        public void smallAndLargePathsMatchAndPreservePrefixSharing() {
            for (final int rowCount : new int[] { 2, 4, 16, 17, 32 }) {
                final int[][] data = new int[rowCount][3];
                for (int i = 0; i < rowCount; i++) {
                    data[i][0] = i * 10;
                    data[i][1] = i * 10 + 1;
                    data[i][2] = i * 10 + 2;
                }
                final IntMatrix matrix = IntMatrix.wrap(data);
                final int[] shared = matrix.rowView(1);
                final int[][] source = new int[rowCount][];
                for (int i = 0; i < rowCount; i++) {
                    source[i] = i % 3 == 0 ? shared : (i % 3 == 1 ? new int[] { 99, 98, 97 } : null);
                }
                final int[][] snapshot = matrix.snapshotRowsIfBackingRows(source, 0, 1);
                // The first read precedes the write to row 1. Only later reads need its original prefix.
                assertSame(shared, snapshot[0]);
                if (rowCount == 2) {
                    assertSame(source, snapshot);
                    continue;
                }
                assertNotSame(source, snapshot);
                assertNotSame(shared, snapshot[3]);
                assertArrayEquals(new int[] { 10, 11 }, snapshot[3]);
                for (int i = 6; i < rowCount; i += 3) {
                    assertSame(snapshot[3], snapshot[i]);
                }
                assertSame(source[1], snapshot[1]);
                assertNull(snapshot[2]);
            }
        }
    }

    @Nested
    class ToArrayLengthTests {

        @Test
        public void reportsNegativeAndOversizedCountsPrecisely() {
            final IllegalStateException negative = assertThrows(IllegalStateException.class, () -> AbstractMatrix.toArrayLength(-1));
            final IllegalStateException oversized = assertThrows(IllegalStateException.class, () -> AbstractMatrix.toArrayLength((long) Integer.MAX_VALUE + 1));

            assertEquals("Matrix stream element count cannot be negative: -1", negative.getMessage());
            assertEquals("Matrix stream too large to convert to array: 2147483648 elements", oversized.getMessage());
        }
    }

    @Nested
    class CheckNonNegativeShapeTests {

        @Test
        public void rejectsNegativeDimensions() {
            assertThrows(IllegalArgumentException.class, () -> AbstractMatrix.checkNonNegativeShape(-1, 0));
            assertThrows(IllegalArgumentException.class, () -> AbstractMatrix.checkNonNegativeShape(1, -1));
        }
    }

    @Nested
    class FormatMsgTests {

        @Test
        public void rendersOnlyArgumentsWithMatchingPlaceholders() {
            final IllegalStateException failure = new IllegalStateException("argument rendering failed");
            final Object failingArgument = new Object() {
                @Override
                public String toString() {
                    throw failure;
                }
            };

            // A diagnostic must not render surplus arguments or arguments of a null template.
            assertNull(AbstractMatrix.formatMsg(null, failingArgument));
            assertEquals("literal", AbstractMatrix.formatMsg("literal", failingArgument));
            assertEquals("value: 7", AbstractMatrix.formatMsg("value: {}", 7, failingArgument));
            assertEquals("null / {}", AbstractMatrix.formatMsg("{} / {}", (Object) null));
            assertSame(failure, assertThrows(IllegalStateException.class, () -> AbstractMatrix.formatMsg("value: {}", failingArgument)));
        }

        @Test
        public void leavesNullTemplateOrMissingArgumentsUnchanged() {
            assertNull(AbstractMatrix.formatMsg(null, "unused"));
            assertEquals("value {}", AbstractMatrix.formatMsg("value {}", (Object[]) null));
            assertEquals("value {}", AbstractMatrix.formatMsg("value {}"));
        }
    }

    @Nested
    class ElementTypeTests {

        static java.util.stream.Stream<Arguments> elementTypes() {
            return java.util.stream.Stream.of(Arguments.of(BooleanMatrix.wrap(new boolean[][] { { true, false } }), boolean.class),
                    Arguments.of(ByteMatrix.wrap(new byte[][] { { 1, 2 } }), byte.class),
                    Arguments.of(CharMatrix.wrap(new char[][] { { 'A', 'B' } }), char.class),
                    Arguments.of(ShortMatrix.wrap(new short[][] { { 1, 2 } }), short.class),
                    Arguments.of(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }), int.class),
                    Arguments.of(LongMatrix.wrap(new long[][] { { 1L, 2L } }), long.class),
                    Arguments.of(FloatMatrix.wrap(new float[][] { { 1.0f, 2.0f } }), float.class),
                    Arguments.of(DoubleMatrix.wrap(new double[][] { { 1.0, 2.0 } }), double.class),
                    Arguments.of(Matrix.wrap(new String[][] { { "a", "b" } }), String.class));
        }

        @ParameterizedTest
        @MethodSource("elementTypes")
        public void returnsMatchingElementTypeForEveryMatrixFamily(final AbstractMatrix<?, ?, ?, ?, ?> matrix, final Class<?> expectedType) {
            assertEquals(expectedType, matrix.elementType());
        }
    }

    @Nested
    class UnsafeBackingArrayTests {

        @Test
        public void returnsContentsForPrimitiveAndObjectMatrices() {
            final int[][] intArray = createTestMatrix().unsafeBackingArray();
            assertEquals(3, intArray.length);
            assertEquals(3, intArray[0].length);
            assertEquals(1, intArray[0][0]);

            final DoubleMatrix doubleMatrix = DoubleMatrix.wrap(new double[][] { { 1.5, 2.5 }, { 3.5, 4.5 } });
            final double[][] doubleArray = doubleMatrix.unsafeBackingArray();
            assertNotNull(doubleArray);
            assertEquals(2, doubleArray.length);
            assertArrayEquals(new double[] { 1.5, 2.5 }, doubleArray[0]);
            assertArrayEquals(new double[] { 3.5, 4.5 }, doubleArray[1]);

            final Matrix<String> objectMatrix = Matrix.wrap(new String[][] { { "A", "B" }, { "C", "D" } });
            final String[][] objectArray = objectMatrix.unsafeBackingArray();
            assertNotNull(objectArray);
            assertEquals(2, objectArray.length);
            assertArrayEquals(new String[] { "A", "B" }, objectArray[0]);
            assertArrayEquals(new String[] { "C", "D" }, objectArray[1]);
        }

        @Test
        public void sharesRowsButNotOuterStructure() {
            final int[][] data = { { 1, 2 }, { 3, 4 } };
            final IntMatrix matrix = IntMatrix.wrap(data);
            final int[][] exposed = matrix.unsafeBackingArray();

            assertNotSame(data, exposed);
            assertSame(data[0], exposed[0]);

            exposed[0][0] = 999;
            assertEquals(999, matrix.get(0, 0));

            data[0][1] = 888;
            assertEquals(888, matrix.get(0, 1));

            exposed[1] = exposed[0];
            assertArrayEquals(new int[] { 3, 4 }, matrix.rowView(1));
        }
    }

    @Nested
    class RowViewTests {

        @Test
        public void wrapTakesStructuralSnapshotOfOuterArray() {
            final int[][] backingArray = { { 1 }, { 10 } };
            final IntMatrix matrix = IntMatrix.wrap(backingArray);

            backingArray[1] = backingArray[0];
            final AtomicInteger calls = new AtomicInteger();
            matrix.updateAll(value -> {
                calls.incrementAndGet();
                return value + 1;
            });

            assertEquals(2, calls.get());
            assertArrayEquals(new int[] { 2 }, backingArray[0]);
            assertArrayEquals(new int[] { 2 }, backingArray[1]);
            assertArrayEquals(new int[] { 11 }, matrix.rowView(1));
        }

        @Test
        public void outerArrayMutationDuringTraversalDoesNotChangeStructure() {
            final int[][] backingArray = { { 1 }, { 10 } };
            final IntMatrix matrix = IntMatrix.wrap(backingArray);
            final AtomicInteger calls = new AtomicInteger();

            matrix.updateAll(value -> {
                calls.incrementAndGet();

                if (value == 1) {
                    backingArray[1] = backingArray[0];
                }

                return value + 1;
            });

            assertEquals(2, calls.get());
            assertArrayEquals(new int[] { 2 }, backingArray[0]);
            assertArrayEquals(new int[] { 2 }, backingArray[1]);
            assertArrayEquals(new int[] { 11 }, matrix.rowView(1));
        }

        @Test
        public void rowViewReturnsLiveRowArray() {
            final IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final int[] row0 = matrix.rowView(0);
            assertArrayEquals(new int[] { 1, 2, 3 }, row0);
            row0[0] = 99;
            assertEquals(99, matrix.get(0, 0));
        }

        @Test
        public void setSupportsCovariantRows() {
            final Number[][] backing = new Number[][] { new Long[] { 1L, 2L } };
            final Matrix<Number> matrix = Matrix.wrap(backing);

            matrix.set(0, 1, 2L);

            assertEquals(2L, matrix.get(0, 1));
            assertEquals(Long.class, matrix.rowView(0).getClass().getComponentType());
        }

        @Test
        public void rowViewRowCopyAndColumnCopyThrowIndexOutOfBoundsAcrossAllTypes() {
            for (final AbstractMatrix<?, ?, ?, ?, ?> m : allNineTypes(2, 2)) {
                assertThrows(IndexOutOfBoundsException.class, () -> m.rowView(-1));
                assertThrows(IndexOutOfBoundsException.class, () -> m.rowView(2));
                assertThrows(IndexOutOfBoundsException.class, () -> m.rowCopy(-1));
                assertThrows(IndexOutOfBoundsException.class, () -> m.rowCopy(2));
                assertThrows(IndexOutOfBoundsException.class, () -> m.columnCopy(-1));
                assertThrows(IndexOutOfBoundsException.class, () -> m.columnCopy(2));
            }
        }
    }

    @Nested
    class RowCopyTests {

        @Test
        public void rowCopyReturnsIndependentCopy() {
            final IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final int[] rowCopy = matrix.rowCopy(0);
            assertArrayEquals(new int[] { 1, 2, 3 }, rowCopy);
            rowCopy[0] = 99;
            assertEquals(1, matrix.get(0, 0));
        }
    }

    @Nested
    class ColumnCopyTests {

        @Test
        public void columnCopyReturnsIndependentCopy() {
            final IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final int[] colCopy = matrix.columnCopy(1);
            assertArrayEquals(new int[] { 2, 5 }, colCopy);
            colCopy[0] = 99;
            assertEquals(2, matrix.get(0, 1));
        }

        @Test
        public void columnCopyAndDiagonalReadsAreTypeSafeForObjectBackedMatrices() {
            final Matrix<String> repeated = Matrix.wrap(new String[][] { { "a", "a" }, { "a", "a" } });
            final String[] col = repeated.columnCopy(0);
            assertEquals(String.class, col.getClass().getComponentType());
            assertEquals("a", col[0]);

            final Matrix<String> diagonal = Matrix.ofMainDiagonal(new String[] { "x", "y" });
            final String[] main = diagonal.mainDiagonalCopy();
            final String[] anti = diagonal.antiDiagonalCopy();
            assertEquals(String.class, main.getClass().getComponentType());
            assertEquals(String.class, anti.getClass().getComponentType());
            assertEquals("x", main[0]);
            assertNull(anti[0]);
        }
    }

    @Nested
    class ElementCountTests {

        @ParameterizedTest(name = "{0}: dimensions and element count")
        @MethodSource("com.landawn.abacus.matrix.AbstractMatrixTest#matrixDimensions")
        public void shapeMetadataMatchesDimensions(final String scenario, final IntMatrix matrix, final int rows, final int columns, final long elements) {
            assertEquals(rows, matrix.rowCount());
            assertEquals(columns, matrix.columnCount());
            assertEquals(elements, matrix.elementCount());
            assertEquals(elements == 0, matrix.isEmpty());
        }

        @Test
        public void largeSquareMatrixSupportsTransposeAndSubregionCopy() {
            final int size = 100;
            final int[][] data = new int[size][size];
            for (int i = 0; i < size; i++) {
                for (int j = 0; j < size; j++) {
                    data[i][j] = i * size + j;
                }
            }

            final IntMatrix matrix = IntMatrix.wrap(data);
            assertEquals(size, matrix.rowCount());
            assertEquals(size, matrix.columnCount());
            assertEquals(size * size, matrix.elementCount());
            assertEquals(5050, matrix.get(50, 50));

            final IntMatrix transposed = matrix.transpose();
            assertEquals(matrix.get(10, 20), transposed.get(20, 10));

            final IntMatrix copy = matrix.copyRegion(0, 10, 0, 10);
            assertEquals(10, copy.rowCount());
            assertEquals(10, copy.columnCount());
        }

        @Test
        public void millionElementMatrixReportsExactCount() {
            final IntMatrix m = IntMatrix.wrap(new int[1000][1000]);
            assertEquals(1000, m.rowCount());
            assertEquals(1000, m.columnCount());
            assertEquals(1_000_000L, m.elementCount());
        }

        @Test
        public void emptyMatrixMetadataFlattenAndStreams() {
            final IntMatrix empty = IntMatrix.wrap(new int[0][0]);

            assertEquals(0, empty.rowCount());
            assertEquals(0, empty.columnCount());
            assertEquals(0, empty.elementCount());
            assertTrue(empty.isEmpty());
            assertTrue(empty.flatten().isEmpty());
            assertTrue(empty.rowMajorStream().boxed().collect(Collectors.toList()).isEmpty());
            assertEquals(0, empty.columnMajorStream().count());
            assertEquals(0, empty.rowStreams().count());
            assertEquals(0, empty.columnStreams().count());
        }

        @Test
        public void singleElementMatrixMetadataAndDiagonal() {
            final IntMatrix single = IntMatrix.wrap(new int[][] { { 42 } });

            assertEquals(1, single.rowCount());
            assertEquals(1, single.columnCount());
            assertEquals(1, single.elementCount());
            assertFalse(single.isEmpty());
            assertEquals(42, single.get(0, 0));
            assertEquals(1, single.flatten().size());
            assertEquals(42, single.rowMajorStream().findFirst().orElse(0));

            final List<Integer> diagonal = single.mainDiagonalStream().boxed().collect(Collectors.toList());
            assertEquals(List.of(42), diagonal);
        }

        @Test
        public void randomPreservesZeroRowNonZeroColumnShape() {
            assertEquals(1, BooleanMatrix.random(0, 1).columnCount());
            assertEquals(1, ByteMatrix.random(0, 1).columnCount());
            assertEquals(1, CharMatrix.random(0, 1).columnCount());
            assertEquals(1, ShortMatrix.random(0, 1).columnCount());
            assertEquals(1, IntMatrix.random(0, 1).columnCount());
            assertEquals(1, LongMatrix.random(0, 1).columnCount());
            assertEquals(1, FloatMatrix.random(0, 1).columnCount());
            assertEquals(1, DoubleMatrix.random(0, 1).columnCount());
        }
    }

    @Nested
    class CopyTests {

        @Test
        public void copyIntMatrixProducesIndependentStorage() {
            final IntMatrix matrix = createTestMatrix();
            final IntMatrix copy = matrix.copy();

            assertEquals(matrix.rowCount(), copy.rowCount());
            assertEquals(matrix.columnCount(), copy.columnCount());
            assertEquals(matrix.get(0, 0), copy.get(0, 0));
            assertEquals(matrix.get(2, 2), copy.get(2, 2));

            copy.set(0, 0, 100);
            assertNotEquals(matrix.get(0, 0), copy.get(0, 0));
            assertEquals(1, matrix.get(0, 0));
            assertEquals(100, copy.get(0, 0));
        }

        @Test
        public void copyDoubleMatrixProducesIndependentStorage() {
            final DoubleMatrix original = DoubleMatrix.wrap(new double[][] { { 1.5, 2.5 }, { 3.5, 4.5 } });
            final DoubleMatrix copy = original.copy();

            assertEquals(original.rowCount(), copy.rowCount());
            assertEquals(original.columnCount(), copy.columnCount());
            assertEquals(1.5, copy.get(0, 0), 0.0001);
            assertEquals(4.5, copy.get(1, 1), 0.0001);

            copy.set(0, 0, 99.5);
            assertEquals(1.5, original.get(0, 0), 0.0001);
            assertEquals(99.5, copy.get(0, 0), 0.0001);
        }

        @Test
        public void copyObjectMatrixProducesIndependentStorage() {
            final Matrix<String> original = Matrix.wrap(new String[][] { { "a", "b" }, { "c", "d" } });
            final Matrix<String> copy = original.copy();

            assertEquals(original.rowCount(), copy.rowCount());
            assertEquals(original.columnCount(), copy.columnCount());
            assertEquals("a", copy.get(0, 0));
            assertEquals("d", copy.get(1, 1));

            copy.set(0, 0, "X");
            assertEquals("a", original.get(0, 0));
            assertEquals("X", copy.get(0, 0));
        }

        @Test
        public void copyEmptyAndSingleElementMatrices() {
            assertTrue(IntMatrix.empty().copy().isEmpty());

            final IntMatrix single = IntMatrix.wrap(new int[][] { { 42 } }).copy();
            assertEquals(1, single.rowCount());
            assertEquals(1, single.columnCount());
            assertEquals(42, single.get(0, 0));
        }
    }

    @Nested
    class CopyRowsTests {

        @Test
        public void copyRowsExtractsRequestedRowRange() {
            final IntMatrix matrix = createTestMatrix();
            final IntMatrix copy = matrix.copyRows(0, 2);

            assertEquals(2, copy.rowCount());
            assertEquals(3, copy.columnCount());
            assertEquals(1, copy.get(0, 0));
            assertEquals(6, copy.get(1, 2));

            final IntMatrix middle = matrix.copyRows(1, 2);
            assertEquals(1, middle.rowCount());
            assertEquals(3, middle.columnCount());
            assertArrayEquals(new int[] { 4, 5, 6 }, middle.rowView(0));

            final IntMatrix lastRow = matrix.copyRows(2, 3);
            assertEquals(1, lastRow.rowCount());
            assertArrayEquals(new int[] { 7, 8, 9 }, lastRow.rowView(0));
        }

        @Test
        public void copyRowsAllRowsMatchesOriginal() {
            final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final IntMatrix copy = m.copyRows(0, 2);

            assertEquals(m, copy);
            assertNotSame(m, copy);
        }

        @Test
        public void copyEmptyRangesPreserveRemainingDimensionAcrossAllTypes() {
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : allNineTypes(1, 2)) {
                final String name = matrix.getClass().getSimpleName();
                assertShape(name + " copyRows(0, 0)", matrix.copyRows(0, 0), 0, 2);
                assertShape(name + " copyRegion(0, 0, 0, 1)", matrix.copyRegion(0, 0, 0, 1), 0, 1);
                assertShape(name + " copyColumns(1, 1)", matrix.copyColumns(1, 1), 1, 0);
            }

            final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            assertShape("copyRows(1, 1)", m.copyRows(1, 1), 0, 2);
        }

        @ParameterizedTest
        @CsvSource({ "-1, 2", "0, 4", "2, 1" })
        public void copyRowsRejectsInvalidIndices(final int fromRow, final int toRow) {
            final IntMatrix matrix = createTestMatrix();
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.copyRows(fromRow, toRow));
        }
    }

    @Nested
    class CopyColumnsTests {

        @Test
        public void copyColumnsExtractsIndependentRange() {
            final IntMatrix matrix = createTestMatrix();
            final IntMatrix copy = matrix.copyColumns(1, 3);

            assertEquals(3, copy.rowCount());
            assertEquals(2, copy.columnCount());
            assertArrayEquals(new int[] { 2, 3 }, copy.rowView(0));
            assertArrayEquals(new int[] { 5, 6 }, copy.rowView(1));
            assertArrayEquals(new int[] { 8, 9 }, copy.rowView(2));

            copy.set(0, 0, 100);
            assertEquals(2, matrix.get(0, 1));
        }

        @Test
        public void copyColumnsEmptyRangePreservesRowCount() {
            final IntMatrix copy = createTestMatrix().copyColumns(1, 1);
            assertEquals(3, copy.rowCount());
            assertEquals(0, copy.columnCount());
        }

        @ParameterizedTest
        @CsvSource({ "-1, 2", "0, 4", "2, 1" })
        public void copyColumnsRejectsInvalidIndices(final int fromCol, final int toCol) {
            final IntMatrix matrix = createTestMatrix();
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.copyColumns(fromCol, toCol));
        }
    }

    @Nested
    class CopyRegionTests {

        @Test
        public void copyRegionExtractsSubmatricesAndEntireMatrix() {
            final IntMatrix matrix = createTestMatrix();

            final IntMatrix lowerRight = matrix.copyRegion(1, 3, 1, 3);
            assertEquals(IntMatrix.wrap(new int[][] { { 5, 6 }, { 8, 9 } }), lowerRight);

            final IntMatrix upperRight = matrix.copyRegion(0, 2, 1, 3);
            assertEquals(IntMatrix.wrap(new int[][] { { 2, 3 }, { 5, 6 } }), upperRight);

            final IntMatrix center = matrix.copyRegion(1, 2, 1, 2);
            assertEquals(IntMatrix.wrap(new int[][] { { 5 } }), center);

            final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertEquals(m, m.copyRegion(0, 2, 0, 2));
        }

        @Test
        public void copyRegionEmptyRowRangePreservesColumnWidth() {
            final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final IntMatrix empty = m.copyRegion(1, 1, 0, 2);
            assertEquals(0, empty.rowCount());
            assertEquals(2, empty.columnCount());
        }

        @ParameterizedTest
        @CsvSource({ "0, 2, -1, 2", "0, 2, 0, 3", "-1, 2, 0, 2", "0, 3, 0, 2", "2, 1, 0, 2", "0, 2, 2, 1" })
        public void copyRegionRejectsOutOfBoundsIndices(final int fromRow, final int toRow, final int fromCol, final int toCol) {
            final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.copyRegion(fromRow, toRow, fromCol, toCol));
        }
    }

    @Nested
    class Rotate90Tests {

        @Test
        public void rotate90TransformsRectangularSquareSingleElementAndSingleRow() {
            final IntMatrix rect = createTestMatrix2x3().rotate90();
            assertEquals(IntMatrix.wrap(new int[][] { { 4, 1 }, { 5, 2 }, { 6, 3 } }), rect);

            final IntMatrix square = createTestMatrix().rotate90();
            assertEquals(IntMatrix.wrap(new int[][] { { 7, 4, 1 }, { 8, 5, 2 }, { 9, 6, 3 } }), square);

            final IntMatrix single = IntMatrix.wrap(new int[][] { { 42 } }).rotate90();
            assertEquals(IntMatrix.wrap(new int[][] { { 42 } }), single);

            final IntMatrix row = IntMatrix.wrap(new int[][] { { 1, 2, 3 } }).rotate90();
            assertEquals(IntMatrix.wrap(new int[][] { { 1 }, { 2 }, { 3 } }), row);
        }
    }

    @Nested
    class Rotate180Tests {

        @Test
        public void rotate180TransformsRectangularSquareAndSingleElement() {
            assertEquals(IntMatrix.wrap(new int[][] { { 6, 5, 4 }, { 3, 2, 1 } }), createTestMatrix2x3().rotate180());
            assertEquals(IntMatrix.wrap(new int[][] { { 4, 3 }, { 2, 1 } }), IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }).rotate180());
            assertEquals(IntMatrix.wrap(new int[][] { { 9, 8, 7 }, { 6, 5, 4 }, { 3, 2, 1 } }), createTestMatrix().rotate180());
            assertEquals(IntMatrix.wrap(new int[][] { { 42 } }), IntMatrix.wrap(new int[][] { { 42 } }).rotate180());
        }
    }

    @Nested
    class Rotate270Tests {

        @Test
        public void rotate270TransformsRectangularSquareAndSingleElement() {
            assertEquals(IntMatrix.wrap(new int[][] { { 3, 6 }, { 2, 5 }, { 1, 4 } }), createTestMatrix2x3().rotate270());
            assertEquals(IntMatrix.wrap(new int[][] { { 2, 4 }, { 1, 3 } }), IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }).rotate270());
            assertEquals(IntMatrix.wrap(new int[][] { { 3, 6, 9 }, { 2, 5, 8 }, { 1, 4, 7 } }), createTestMatrix().rotate270());
            assertEquals(IntMatrix.wrap(new int[][] { { 42 } }), IntMatrix.wrap(new int[][] { { 42 } }).rotate270());
        }
    }

    @Nested
    class TransposeTests {

        @Test
        public void transposeTransformsRectangularSingleElementRowAndColumn() {
            final IntMatrix rect = createTestMatrix2x3();
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 4 }, { 2, 5 }, { 3, 6 } }), rect.transpose());
            assertEquals(rect, rect.transpose().transpose());

            assertEquals(IntMatrix.wrap(new int[][] { { 42 } }), IntMatrix.wrap(new int[][] { { 42 } }).transpose());
            assertEquals(IntMatrix.wrap(new int[][] { { 1 }, { 2 }, { 3 } }), IntMatrix.wrap(new int[][] { { 1, 2, 3 } }).transpose());
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2, 3 } }), IntMatrix.wrap(new int[][] { { 1 }, { 2 }, { 3 } }).transpose());
        }

        @Test
        public void failedSetDoesNotCorruptElementTypeForLaterAllocations() {
            final Serializable[][] backing = new String[][] { { "a" } };
            final Matrix<Serializable> matrix = new Matrix<>(backing);

            assertThrows(ArrayStoreException.class, () -> matrix.set(0, 0, 1));

            final Matrix<Serializable> transposed = matrix.transpose();
            assertEquals("a", transposed.get(0, 0));
        }

        @Test
        public void rotateAndTransposeOnTwoByZeroMatricesPreserveTransformedShape() {
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : allNineTypes(2, 0)) {
                final String name = matrix.getClass().getSimpleName();
                assertShape(name + " transpose", matrix.transpose(), 0, 2);
                assertShape(name + " rotate90", matrix.rotate90(), 0, 2);
                assertShape(name + " rotate270", matrix.rotate270(), 0, 2);
            }
        }
    }

    @Nested
    class IsSameShapeTests {

        static java.util.stream.Stream<Arguments> shapeComparisons() {
            final IntMatrix m2x2 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            return java.util.stream.Stream.of(Arguments.of("identical instance", m2x2, m2x2, true),
                    Arguments.of("same 2x2 shape", m2x2, IntMatrix.wrap(new int[][] { { 5, 6 }, { 7, 8 } }), true),
                    Arguments.of("same 3x3 shape", IntMatrix.wrap(new int[3][3]), IntMatrix.wrap(new int[3][3]), true),
                    Arguments.of("both empty 0x0", IntMatrix.empty(), IntMatrix.empty(), true),
                    Arguments.of("different rows 2x2 vs 3x2", m2x2, IntMatrix.wrap(new int[3][2]), false),
                    Arguments.of("different rows 1x2 vs 2x2", IntMatrix.wrap(new int[1][2]), m2x2, false),
                    Arguments.of("different rows 2x2 vs 1x2", m2x2, IntMatrix.wrap(new int[1][2]), false),
                    Arguments.of("different cols 2x2 vs 2x3", m2x2, IntMatrix.wrap(new int[2][3]), false),
                    Arguments.of("different cols 2x3 vs 2x2", IntMatrix.wrap(new int[2][3]), m2x2, false),
                    Arguments.of("different rows and cols 2x2 vs 1x3", m2x2, IntMatrix.wrap(new int[1][3]), false),
                    Arguments.of("different rows and cols 3x3 vs 2x3", IntMatrix.wrap(new int[3][3]), IntMatrix.wrap(new int[2][3]), false));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("shapeComparisons")
        public void comparesDimensionsIgnoringValues(final String scenario, final IntMatrix left, final IntMatrix right, final boolean expected) {
            assertEquals(expected, left.isSameShape(right));
        }

        @Test
        public void nullOtherThrowsIllegalArgumentException() {
            final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertThrows(IllegalArgumentException.class, () -> m.isSameShape(null));
        }

        @Test
        public void comparesShapesAcrossDifferentMatrixTypes() {
            final IntMatrix ints = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final DoubleMatrix doubles = DoubleMatrix.wrap(new double[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final Matrix<String> strings = Matrix.wrap(String.class, new String[][] { { "a", "b", "c" }, { "d", "e", "f" } });
            final Matrix<Integer> zeroByFour = Matrix.empty(Integer.class, 4);
            final LongMatrix longZeroByFour = LongMatrix.random(0, 4, new Random(1));

            assertTrue(ints.isSameShape(doubles));
            assertTrue(doubles.isSameShape(strings));
            assertTrue(zeroByFour.isSameShape(longZeroByFour));
            assertFalse(ints.isSameShape(zeroByFour));
            assertThrows(IllegalArgumentException.class, () -> ints.isSameShape(null));
        }
    }

    @Nested
    class ReshapeTests {

        @Test
        public void reshapePreservesRowMajorOrderAcrossCompatibleShapes() {
            final IntMatrix rect = createTestMatrix2x3();
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } }), rect.reshape(3, 2));

            final IntMatrix square = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertEquals(square, square.reshape(2, 2));
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2, 3, 4 } }), square.reshape(1, 4));
            assertEquals(IntMatrix.wrap(new int[][] { { 1 }, { 2 }, { 3 }, { 4 } }), square.reshape(4, 1));
        }

        @ParameterizedTest
        @CsvSource({ "2, 4", "1, 4", "1, 3", "2, 2", "1, 2" })
        public void reshapeRequiresExactElementCount(final int newRows, final int newColumns) {
            final IntMatrix matrix = createTestMatrix2x3();
            final IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> matrix.reshape(newRows, newColumns));
            assertFalse(ex.getMessage().contains("{}"));
        }

        @Test
        public void reshapeRejectsNegativeDimensionsAcrossAllTypes() {
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : allNineTypes(1, 1)) {
                final String name = matrix.getClass().getSimpleName();
                assertThrows(IllegalArgumentException.class, () -> matrix.reshape(-1, 1), name + " negative rows");
                assertThrows(IllegalArgumentException.class, () -> matrix.reshape(1, -1), name + " negative cols");
            }
        }
    }

    @Nested
    class ReshapeAndPadTests {

        @Test
        public void reshapeAndPadFillsTrailingCellsWithDefaultValues() {
            final IntMatrix rect = createTestMatrix2x3();
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2, 3, 4 }, { 5, 6, 0, 0 } }), rect.reshapeAndPad(2, 4));

            final IntMatrix square = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final IntMatrix padded = square.reshapeAndPad(3, 3);
            assertEquals(3, padded.rowCount());
            assertEquals(3, padded.columnCount());
            assertEquals(0, padded.get(2, 2));
        }
    }

    @Nested
    class ReshapeAndPadToColumnCountTests {

        @Test
        public void reshapesToRequestedWidthWithOptionalPadding() {
            final IntMatrix rect = createTestMatrix2x3();
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } }), rect.reshapeAndPadToColumnCount(2));
            assertEquals(rect, rect.reshapeAndPadToColumnCount(3));
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2, 3, 4 }, { 5, 6, 0, 0 } }), rect.reshapeAndPadToColumnCount(4));

            final IntMatrix m2x4 = IntMatrix.wrap(new int[][] { { 1, 2, 3, 4 }, { 5, 6, 7, 8 } });
            assertShape("2x4 -> width 2", m2x4.reshapeAndPadToColumnCount(2), 4, 2);
        }

        @Test
        public void padsWithEachTypesDefaultValue() {
            assertEquals(CharMatrix.wrap(new char[][] { { 'a', 'b' }, { 'c', (char) 0 } }),
                    CharMatrix.wrap(new char[][] { { 'a', 'b', 'c' } }).reshapeAndPadToColumnCount(2));
            assertEquals(BooleanMatrix.wrap(new boolean[][] { { true, true }, { true, false } }),
                    BooleanMatrix.wrap(new boolean[][] { { true, true, true } }).reshapeAndPadToColumnCount(2));
            assertEquals(Matrix.wrap(String.class, new String[][] { { "a", "b" }, { "c", null } }),
                    Matrix.wrap(String.class, new String[][] { { "a", "b", "c" } }).reshapeAndPadToColumnCount(2));
        }

        @ParameterizedTest
        @ValueSource(ints = { 0, -1 })
        public void rejectsNonPositiveColumnCount(final int columnCount) {
            final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertThrows(IllegalArgumentException.class, () -> m.reshapeAndPadToColumnCount(columnCount));
        }
    }

    @Nested
    class ResizeTests {

        @Test
        public void resizePreservesZeroRowNonZeroColumnShapeAcrossAllTypes() {
            for (final AbstractMatrix<?, ?, ?, ?, ?> matrix : allNineTypes(2, 2)) {
                assertEquals(1, matrix.resize(0, 1).columnCount(), matrix.getClass().getSimpleName());
            }
        }
    }

    @Nested
    class RepeatElementsTests {

        @Test
        public void repeatElementsExpandsEachCellIntoBlock() {
            final IntMatrix m2x2 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 1, 2, 2 }, { 1, 1, 2, 2 }, { 3, 3, 4, 4 }, { 3, 3, 4, 4 } }), m2x2.repeatElements(2, 2));

            final IntMatrix rep2x3 = m2x2.repeatElements(2, 3);
            assertShape("2x2 repeated 2x3", rep2x3, 4, 6);
            assertEquals(1, rep2x3.get(0, 0));
            assertEquals(1, rep2x3.get(0, 2));
            assertEquals(1, rep2x3.get(1, 0));
            assertEquals(2, rep2x3.get(0, 3));

            final IntMatrix m1x2 = IntMatrix.wrap(new int[][] { { 1, 2 } });
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 1, 1, 2, 2, 2 }, { 1, 1, 1, 2, 2, 2 } }), m1x2.repeatElements(2, 3));
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 1, 2, 2 }, { 1, 1, 2, 2 }, { 1, 1, 2, 2 } }), m1x2.repeatElements(3, 2));
        }

        @ParameterizedTest
        @CsvSource({ "0, 1", "1, 0", "-1, 1", "1, -1" })
        public void repeatElementsRejectsNonPositiveRepeats(final int rowRepeats, final int columnRepeats) {
            final IntMatrix matrix = createTestMatrix();
            assertThrows(IllegalArgumentException.class, () -> matrix.repeatElements(rowRepeats, columnRepeats));
        }
    }

    @Nested
    class RepeatMatrixTests {

        @Test
        public void repeatMatrixTilesEntireMatrix() {
            final IntMatrix m2x2 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2, 1, 2 }, { 3, 4, 3, 4 }, { 1, 2, 1, 2 }, { 3, 4, 3, 4 } }), m2x2.repeatMatrix(2, 2));

            final IntMatrix rep2x3 = m2x2.repeatMatrix(2, 3);
            assertShape("2x2 tiled 2x3", rep2x3, 4, 6);
            assertEquals(1, rep2x3.get(0, 0));
            assertEquals(2, rep2x3.get(0, 1));
            assertEquals(1, rep2x3.get(0, 2));
            assertEquals(3, rep2x3.get(1, 0));
            assertEquals(1, rep2x3.get(2, 0));

            final IntMatrix m1x2 = IntMatrix.wrap(new int[][] { { 1, 2 } });
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2, 1, 2 }, { 1, 2, 1, 2 }, { 1, 2, 1, 2 } }), m1x2.repeatMatrix(3, 2));
        }

        @ParameterizedTest
        @CsvSource({ "0, 1", "1, 0", "-1, 1", "1, -1" })
        public void repeatMatrixRejectsNonPositiveRepeats(final int rowRepeats, final int columnRepeats) {
            final IntMatrix matrix = createTestMatrix();
            assertThrows(IllegalArgumentException.class, () -> matrix.repeatMatrix(rowRepeats, columnRepeats));
        }
    }

    @Nested
    class PadTests {

        @Test
        public void directionalPadPreservesZeroRowNonZeroColumnShapeOnEmptyMatrix() {
            for (final AbstractMatrix<?, ?, ?, ?, ?> empty : allNineTypes(0, 0)) {
                assertEquals(1, empty.pad(0, 0, 0, 1).columnCount(), empty.getClass().getSimpleName());
            }
        }
    }

    @Nested
    class FlattenTests {

        @Test
        public void flattenReturnsRowMajorListAcrossTypes() {
            final IntList rectFlat = createTestMatrix2x3().flatten();
            assertEquals("[1, 2, 3, 4, 5, 6]", rectFlat.toString());

            final IntList squareFlat = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }).flatten();
            assertEquals("[1, 2, 3, 4]", squareFlat.toString());

            final DoubleList doubleFlat = DoubleMatrix.wrap(new double[][] { { 1.5, 2.5 }, { 3.5, 4.5 } }).flatten();
            assertEquals(4, doubleFlat.size());
            assertEquals(1.5, doubleFlat.get(0), 0.001);
            assertEquals(2.5, doubleFlat.get(1), 0.001);
            assertEquals(3.5, doubleFlat.get(2), 0.001);
            assertEquals(4.5, doubleFlat.get(3), 0.001);

            final List<String> objectFlat = Matrix.wrap(new String[][] { { "A", "B" }, { "C", "D" } }).flatten();
            assertEquals(List.of("A", "B", "C", "D"), objectFlat);

            assertEquals(List.of(42), IntMatrix.wrap(new int[][] { { 42 } }).flatten().boxed());
        }
    }

    @Nested
    class MutateViaFlatArrayTests {

        @Test
        public void mutatesAndReadsFlatArrayAcrossTypes() {
            final IntMatrix matrix = IntMatrix.wrap(new int[][] { { 3, 1, 4 }, { 1, 5, 9 } });
            matrix.mutateViaFlatArray(Arrays::sort);
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 1, 3 }, { 4, 5, 9 } }), matrix);

            final List<Integer> values = new ArrayList<>();
            createTestMatrix2x3().mutateViaFlatArray(arr -> {
                for (final int val : arr) {
                    values.add(val);
                }
            });
            assertEquals(List.of(1, 2, 3, 4, 5, 6), values);

            final double[] doubleSum = { 0.0 };
            DoubleMatrix.wrap(new double[][] { { 1.5, 2.5 }, { 3.5, 4.5 } }).mutateViaFlatArray(arr -> {
                for (final double val : arr) {
                    doubleSum[0] += val;
                }
            });
            assertEquals(12.0, doubleSum[0], 0.001);

            final StringBuilder sb = new StringBuilder();
            Matrix.wrap(new String[][] { { "A", "B" }, { "C", "D" } }).mutateViaFlatArray(arr -> {
                for (final String val : arr) {
                    sb.append(val);
                }
            });
            assertEquals("ABCD", sb.toString());
        }

        @Test
        public void copiesBackOnlyAfterNormalCompletionAndHandlesDegenerateShapes() {
            final IntMatrix temporary = IntMatrix.wrap(new int[][] { { 1, 2 } });
            temporary.mutateViaFlatArray(flattened -> {
                flattened[0] = 9;
                assertEquals(1, temporary.get(0, 0));
            });
            assertArrayEquals(new int[] { 9, 2 }, temporary.rowCopy(0));

            assertThrows(IllegalStateException.class, () -> temporary.mutateViaFlatArray(flattened -> {
                flattened[1] = 8;
                throw new IllegalStateException("abort");
            }));
            assertArrayEquals(new int[] { 9, 2 }, temporary.rowCopy(0));

            final AtomicInteger zeroRowCalls = new AtomicInteger();
            IntMatrix.empty().mutateViaFlatArray(flattened -> zeroRowCalls.incrementAndGet());
            assertEquals(0, zeroRowCalls.get());

            final AtomicInteger zeroColumnCalls = new AtomicInteger();
            IntMatrix.wrap(new int[2][0]).mutateViaFlatArray(flattened -> {
                zeroColumnCalls.incrementAndGet();
                assertEquals(0, flattened.length);
            });
            assertEquals(1, zeroColumnCalls.get());
        }

        @Test
        public void failureSkipsCopyBackWithoutRollingBackOtherReferences() {
            final IOException failure = new IOException("do not copy back");
            final IntMatrix integers = IntMatrix.wrap(new int[][] { { 1, 2 } });
            assertSame(failure, assertThrows(IOException.class, () -> integers.mutateViaFlatArray(flat -> {
                flat[0] = 99;
                integers.set(0, 1, 7);
                throw failure;
            })));
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 7 } }), integers);

            final StringBuilder first = new StringBuilder("first");
            final StringBuilder second = new StringBuilder("second");
            final Matrix<StringBuilder> objects = Matrix.wrap(StringBuilder.class, new StringBuilder[][] { { first, second } });
            assertSame(failure, assertThrows(IOException.class, () -> objects.mutateViaFlatArray(flat -> {
                flat[0].append(" changed");
                flat[1] = new StringBuilder("replacement");
                throw failure;
            })));
            assertSame(first, objects.get(0, 0));
            assertEquals("first changed", objects.get(0, 0).toString());
            assertSame(second, objects.get(0, 1));
        }

        @Test
        public void declaresIllegalStateExceptionAndHandlesDegenerateShapesInConstantSpace() throws NoSuchMethodException {
            for (final Class<?> type : List.of(AbstractMatrix.class, BooleanMatrix.class, ByteMatrix.class, CharMatrix.class, ShortMatrix.class,
                    IntMatrix.class, LongMatrix.class, FloatMatrix.class, DoubleMatrix.class, Matrix.class)) {
                final Method method = type.getDeclaredMethod("mutateViaFlatArray", Throwables.Consumer.class);
                final List<Class<?>> thrown = Arrays.asList(method.getExceptionTypes());
                assertTrue(thrown.contains(IllegalStateException.class), type.getSimpleName());
                assertFalse(thrown.contains(ArithmeticException.class), type.getSimpleName());
            }

            final AtomicInteger calls = new AtomicInteger();
            BooleanMatrix.wrap(new boolean[5][0]).mutateViaFlatArray(arr -> {
                assertEquals(0, arr.length);
                calls.incrementAndGet();
            });
            ByteMatrix.wrap(new byte[5][0]).mutateViaFlatArray(arr -> {
                assertEquals(0, arr.length);
                calls.incrementAndGet();
            });
            CharMatrix.wrap(new char[5][0]).mutateViaFlatArray(arr -> {
                assertEquals(0, arr.length);
                calls.incrementAndGet();
            });
            ShortMatrix.wrap(new short[5][0]).mutateViaFlatArray(arr -> {
                assertEquals(0, arr.length);
                calls.incrementAndGet();
            });
            IntMatrix.wrap(new int[5][0]).mutateViaFlatArray(arr -> {
                assertEquals(0, arr.length);
                calls.incrementAndGet();
            });
            LongMatrix.wrap(new long[5][0]).mutateViaFlatArray(arr -> {
                assertEquals(0, arr.length);
                calls.incrementAndGet();
            });
            FloatMatrix.wrap(new float[5][0]).mutateViaFlatArray(arr -> {
                assertEquals(0, arr.length);
                calls.incrementAndGet();
            });
            DoubleMatrix.wrap(new double[5][0]).mutateViaFlatArray(arr -> {
                assertEquals(0, arr.length);
                calls.incrementAndGet();
            });
            Matrix.wrap(String.class, new String[5][0]).mutateViaFlatArray(arr -> {
                assertEquals(0, arr.length);
                calls.incrementAndGet();
            });
            assertEquals(9, calls.get());

            // Zero-row 0 x N matrices must not invoke action.
            Matrix.empty(String.class, 5).mutateViaFlatArray(arr -> calls.incrementAndGet());
            assertEquals(9, calls.get());
        }
    }

    @Nested
    class ForEachIndicesTests {

        @Test
        public void visitsAllCellsAndSubregionsSequentially() {
            final IntMatrix m2x2 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final List<String> positions = new ArrayList<>();
            m2x2.forEachIndices((i, j) -> positions.add(i + "," + j));
            assertEquals(List.of("0,0", "0,1", "1,0", "1,1"), positions);

            final AtomicInteger sum = new AtomicInteger();
            m2x2.forEachIndices((i, j) -> sum.addAndGet(m2x2.get(i, j)));
            assertEquals(10, sum.get());

            final IntMatrix m3x3 = createTestMatrix();
            final List<String> regionPositions = new ArrayList<>();
            m3x3.forEachIndices(1, 3, 1, 3, (i, j) -> regionPositions.add(i + "," + j));
            assertEquals(List.of("1,1", "1,2", "2,1", "2,2"), regionPositions);

            final AtomicInteger topLeftSum = new AtomicInteger();
            m3x3.forEachIndices(0, 2, 0, 2, (i, j) -> topLeftSum.addAndGet(m3x3.get(i, j)));
            assertEquals(12, topLeftSum.get());
        }

        @Test
        public void visitsCellsWithMatrixArgumentForFullMatrixAndSubregions() {
            final List<Integer> allValues = new ArrayList<>();
            createTestMatrix2x3().forEachIndices((i, j, m) -> allValues.add(m.get(i, j)));
            assertEquals(List.of(1, 2, 3, 4, 5, 6), allValues);

            final List<Integer> upperLeft = new ArrayList<>();
            createTestMatrix().forEachIndices(0, 2, 0, 2, (i, j, m) -> upperLeft.add(m.get(i, j)));
            assertEquals(List.of(1, 2, 4, 5), upperLeft);

            final List<Integer> lowerRight = new ArrayList<>();
            createTestMatrix().forEachIndices(1, 3, 1, 3, (i, j, m) -> lowerRight.add(m.get(i, j)));
            assertEquals(List.of(5, 6, 8, 9), lowerRight);
        }

        @Test
        public void usesRowMajorOrderWhenParallelIsForcedOff() {
            final IntMatrix matrix = IntMatrix.wrap(new int[][] { { 0, 0 }, { 0, 0 }, { 0, 0 } });
            final List<Integer> expectedFull = List.of(0, 1, 2, 3, 4, 5);

            final List<Integer> visits = new ArrayList<>();
            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> matrix.forEachIndices((i, j) -> {
                visits.add(i * matrix.columnCount() + j);
                matrix.set(i, j, i);
            }));
            assertEquals(expectedFull, visits);
            assertArrayEquals(new int[][] { { 0, 0 }, { 1, 1 }, { 2, 2 } }, matrix.unsafeBackingArray());

            visits.clear();
            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> matrix.forEachIndices((i, j, m) -> {
                visits.add(i * m.columnCount() + j);
                m.set(i, j, i + 100);
            }));
            assertEquals(expectedFull, visits);
            assertArrayEquals(new int[][] { { 100, 100 }, { 101, 101 }, { 102, 102 } }, matrix.unsafeBackingArray());

            final List<Integer> expectedRegion = List.of(2, 3, 4, 5);
            visits.clear();
            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> matrix.forEachIndices(1, 3, 0, matrix.columnCount(), (i, j) -> {
                visits.add(i * matrix.columnCount() + j);
                matrix.set(i, j, i + 200);
            }));
            assertEquals(expectedRegion, visits);
            assertArrayEquals(new int[][] { { 100, 100 }, { 201, 201 }, { 202, 202 } }, matrix.unsafeBackingArray());

            visits.clear();
            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> matrix.forEachIndices(1, 3, 0, matrix.columnCount(), (i, j, m) -> {
                visits.add(i * m.columnCount() + j);
                m.set(i, j, i + 300);
            }));
            assertEquals(expectedRegion, visits);
            assertArrayEquals(new int[][] { { 100, 100 }, { 301, 301 }, { 302, 302 } }, matrix.unsafeBackingArray());
        }

        @Test
        public void sequentialFailureStopsTraversalAndPreservesCompletedWrites() {
            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> {
                for (int variant = 0; variant < 4; variant++) {
                    final IntMatrix matrix = IntMatrix.wrap(new int[3][3]);
                    final List<Point> visited = new ArrayList<>();
                    final IOException failure = new IOException("stop after two positions");
                    final Throwables.IntBiConsumer<IOException> action = (row, column) -> {
                        visited.add(Point.of(row, column));
                        matrix.set(row, column, 9);
                        if (visited.size() == 2) {
                            throw failure;
                        }
                    };
                    final int selectedVariant = variant;

                    assertSame(failure, assertThrows(IOException.class, () -> {
                        switch (selectedVariant) {
                            case 0 -> matrix.forEachIndices(action);
                            case 1 -> matrix.forEachIndices(1, 3, 1, 3, action);
                            case 2 -> matrix.forEachIndices((row, column, suppliedMatrix) -> {
                                assertSame(matrix, suppliedMatrix);
                                action.accept(row, column);
                            });
                            case 3 -> matrix.forEachIndices(1, 3, 1, 3, (row, column, suppliedMatrix) -> {
                                assertSame(matrix, suppliedMatrix);
                                action.accept(row, column);
                            });
                            default -> throw new AssertionError("unexpected variant");
                        }
                    }));

                    if (variant % 2 == 0) {
                        assertEquals(List.of(Point.of(0, 0), Point.of(0, 1)), visited);
                        assertEquals(IntMatrix.wrap(new int[][] { { 9, 9, 0 }, { 0, 0, 0 }, { 0, 0, 0 } }), matrix);
                    } else {
                        assertEquals(List.of(Point.of(1, 1), Point.of(1, 2)), visited);
                        assertEquals(IntMatrix.wrap(new int[][] { { 0, 0, 0 }, { 0, 9, 9 }, { 0, 0, 0 } }), matrix);
                    }
                }
            });
        }

        @ParameterizedTest
        @EnumSource(value = ParallelMode.class, names = { "FORCE_OFF", "FORCE_ON" })
        public void visitsAllOverloadsExactlyOnceInExplicitModes(final ParallelMode mode) {
            final IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            Matrices.runWithParallelMode(mode, () -> {
                final Set<String> regionVisits = ConcurrentHashMap.newKeySet();
                matrix.forEachIndices(0, 2, 1, 3, (i, j) -> assertTrue(regionVisits.add(i + "," + j)));
                assertEquals(Set.of("0,1", "0,2", "1,1", "1,2"), regionVisits);

                final Set<String> fullWithMatrixVisits = ConcurrentHashMap.newKeySet();
                matrix.forEachIndices((i, j, original) -> {
                    assertSame(matrix, original);
                    assertTrue(fullWithMatrixVisits.add(i + "," + j));
                });
                assertEquals(Set.of("0,0", "0,1", "0,2", "1,0", "1,1", "1,2"), fullWithMatrixVisits);

                final Set<String> regionWithMatrixVisits = ConcurrentHashMap.newKeySet();
                matrix.forEachIndices(0, 2, 1, 3, (i, j, original) -> {
                    assertSame(matrix, original);
                    assertTrue(regionWithMatrixVisits.add(i + "," + j));
                });
                assertEquals(Set.of("0,1", "0,2", "1,1", "1,2"), regionWithMatrixVisits);
            });
        }

        @Test
        public void rejectsNullActions() {
            final IntMatrix matrix = createTestMatrix();

            assertThrows(IllegalArgumentException.class, () -> matrix.forEachIndices((Throwables.IntBiConsumer<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> matrix.forEachIndices(0, matrix.rowCount(), 0, matrix.columnCount(), (Throwables.IntBiConsumer<RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> matrix.forEachIndices((Throwables.BiIntObjConsumer<IntMatrix, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> matrix.forEachIndices(0, matrix.rowCount(), 0, matrix.columnCount(),
                    (Throwables.BiIntObjConsumer<IntMatrix, RuntimeException>) null));
        }

        @Test
        public void skipsEmptyMatrixAndEmptyRanges() {
            final IntMatrix empty = IntMatrix.empty();
            final List<String> positions = new ArrayList<>();
            empty.forEachIndices((i, j) -> positions.add(i + "," + j));
            empty.forEachIndices((i, j, m) -> positions.add(i + "," + j));
            assertTrue(positions.isEmpty());

            final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            m.forEachIndices(1, 1, 0, 2, (i, j) -> positions.add(i + "," + j));
            m.forEachIndices(0, 0, 1, 1, (i, j, matrix) -> positions.add(i + "," + j));
            assertTrue(positions.isEmpty());
        }

        @ParameterizedTest
        @CsvSource({ "-1, 2, 0, 2", "0, 3, 0, 2", "0, 2, -1, 2", "0, 2, 0, 3" })
        public void rejectsOutOfBoundsRanges(final int fromRow, final int toRow, final int fromCol, final int toCol) {
            final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.forEachIndices(fromRow, toRow, fromCol, toCol, (i, j) -> {
            }));
            assertThrows(IndexOutOfBoundsException.class, () -> m.forEachIndices(fromRow, toRow, fromCol, toCol, (i, j, matrix) -> {
            }));
        }

        @Test
        public void blockParallelCoversAllShapesExactlyOnceAcrossAllFourOverloads() {
            for (final int[] shape : new int[][] { { 2_000, 3 }, { 3, 2_000 }, { 40, 40 }, { 1, 500 }, { 500, 1 } }) {
                final int rows = shape[0];
                final int cols = shape[1];
                final IntMatrix matrix = IntMatrix.empty().resize(rows, cols);

                final AtomicIntegerArray counts1 = new AtomicIntegerArray(rows * cols);
                final AtomicIntegerArray counts2 = new AtomicIntegerArray(rows * cols);
                final AtomicIntegerArray counts3 = new AtomicIntegerArray(rows * cols);
                final AtomicIntegerArray counts4 = new AtomicIntegerArray(rows * cols);

                Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> {
                    matrix.forEachIndices((i, j) -> counts1.incrementAndGet(i * cols + j));
                    matrix.forEachIndices(0, rows, 0, cols, (i, j) -> counts2.incrementAndGet(i * cols + j));
                    matrix.forEachIndices((i, j, m) -> {
                        assertSame(matrix, m);
                        counts3.incrementAndGet(i * cols + j);
                    });
                    matrix.forEachIndices(0, rows, 0, cols, (i, j, m) -> {
                        assertSame(matrix, m);
                        counts4.incrementAndGet(i * cols + j);
                    });
                });

                for (int idx = 0; idx < rows * cols; idx++) {
                    assertEquals(1, counts1.get(idx));
                    assertEquals(1, counts2.get(idx));
                    assertEquals(1, counts3.get(idx));
                    assertEquals(1, counts4.get(idx));
                }
            }
        }

        @Test
        public void acceptsContravariantMatrixConsumersInSequentialAndParallelModes() throws Exception {
            final IntMatrix ints = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final Matrix<String> strings = Matrix.wrap(String.class, new String[][] { { "a", "b", "c" }, { "d", "e", "f" } });

            // Contravariant BiIntObjConsumer<? super M, E> on full and bounded forEachIndices in sequential and parallel modes.
            for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
                final AtomicInteger fullSum = new AtomicInteger();
                final Throwables.BiIntObjConsumer<AbstractMatrix<?, ?, ?, ?, ?>, IOException> baseConsumer = (r, c, m) -> fullSum
                        .addAndGet(m.rowCount() * 10 + r + c);
                Matrices.runWithParallelMode(mode, () -> ints.forEachIndices(baseConsumer));
                assertEquals(6 * 20 + (0 + 1 + 2 + 1 + 2 + 3), fullSum.get());

                final AtomicInteger subSum = new AtomicInteger();
                final Throwables.BiIntObjConsumer<Object, IOException> objectConsumer = (r, c, obj) -> {
                    assertSame(strings, obj);
                    subSum.addAndGet(r * 10 + c);
                };
                Matrices.runWithParallelMode(mode, () -> strings.forEachIndices(0, 2, 1, 3, objectConsumer));
                assertEquals(1 + 2 + 11 + 12, subSum.get());
            }
        }
    }

    @Nested
    class Adjacent4PointsTests {

        @Test
        public void visitsCardinalNeighborsClockwiseSkippingOutOfBounds() {
            final BooleanMatrix m = BooleanMatrix.wrap(new boolean[3][3]);
            assertEquals(List.of(Point.of(0, 1), Point.of(1, 2), Point.of(2, 1), Point.of(1, 0)), m.adjacent4Points(1, 1).toList());
            assertEquals(List.of(Point.of(0, 1), Point.of(1, 0)), m.adjacent4Points(0, 0).toList());
            assertEquals(List.of(Point.of(1, 2), Point.of(2, 1)), m.adjacent4Points(2, 2).toList());

            final IntMatrix m2x2 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertEquals(List.of(Point.of(0, 1), Point.of(1, 0)), m2x2.adjacent4Points(1, 1).toList());
            assertTrue(IntMatrix.wrap(new int[][] { { 1 } }).adjacent4Points(0, 0).toList().isEmpty());
        }

        @Test
        public void handlesOneByOneCornersEdgesAndInteriorWithoutListOverhead() {
            final IntMatrix oneByOne = IntMatrix.wrap(new int[][] { { 1 } });
            assertEquals(List.of(), oneByOne.adjacent4Points(0, 0).toList());
            assertEquals(List.of(), oneByOne.adjacent8Points(0, 0).toList());

            final Matrix<String> single = Matrix.wrap(String.class, new String[][] { { "only" } });
            assertEquals(0L, single.adjacent4Points(0, 0).count());
            assertEquals(0L, single.adjacent8Points(0, 0).count());

            final IntMatrix threeByThree = IntMatrix.wrap(new int[3][3]);
            assertEquals(List.of(Point.of(0, 1), Point.of(1, 0)), threeByThree.adjacent4Points(0, 0).toList());
            assertEquals(List.of(Point.of(0, 1), Point.of(1, 1), Point.of(1, 0)), threeByThree.adjacent8Points(0, 0).toList());
            assertEquals(List.of(Point.of(0, 1), Point.of(1, 2), Point.of(2, 1), Point.of(1, 0)), threeByThree.adjacent4Points(1, 1).toList());
            assertEquals(8, threeByThree.adjacent8Points(1, 1).count());
        }
    }

    @ParameterizedTest
    @CsvSource({ "1, 1", "1, 3", "3, 1", "2, 2", "4, 5" })
    void neighborStreamsSkipMissingDirectionsAndResumeAtTheCorrectPoint(final int height, final int width) {
        final IntMatrix matrix = IntMatrix.wrap(new int[height][width]);
        final int[][] clockwise = { { -1, -1 }, { -1, 0 }, { -1, 1 }, { 0, 1 }, { 1, 1 }, { 1, 0 }, { 1, -1 }, { 0, -1 } };
        for (int row = 0; row < height; row++) {
            for (int col = 0; col < width; col++) {
                for (final boolean diagonals : new boolean[] { false, true }) {
                    final List<Point> expected = new ArrayList<>();
                    for (final int[] offset : clockwise) {
                        final int r = row + offset[0];
                        final int c = col + offset[1];
                        if ((diagonals || r == row || c == col) && r >= 0 && r < height && c >= 0 && c < width) {
                            expected.add(Point.of(r, c));
                        }
                    }

                    for (int skip = 0; skip <= expected.size(); skip++) {
                        try (Stream<Point> points = diagonals ? matrix.adjacent8Points(row, col) : matrix.adjacent4Points(row, col)) {
                            final ObjIteratorEx<Point> it = matrixIterator(points);
                            it.advance(skip);
                            assertEquals(expected.subList(skip, expected.size()), it.toList());
                            assertFalse(it.hasNext());
                        }
                    }
                }
            }
        }
    }

    @Nested
    class Adjacent8PointsTests {

        @Test
        public void visitsAllEightNeighborsClockwiseSkippingOutOfBounds() {
            final BooleanMatrix m = BooleanMatrix.wrap(new boolean[3][3]);
            assertEquals(
                    List.of(Point.of(0, 0), Point.of(0, 1), Point.of(0, 2), Point.of(1, 2), Point.of(2, 2), Point.of(2, 1), Point.of(2, 0), Point.of(1, 0)),
                    m.adjacent8Points(1, 1).toList());
            assertEquals(List.of(Point.of(0, 1), Point.of(1, 1), Point.of(1, 0)), m.adjacent8Points(0, 0).toList());

            final IntMatrix m2x2 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertEquals(List.of(Point.of(0, 0), Point.of(0, 1), Point.of(1, 0)), m2x2.adjacent8Points(1, 1).toList());
            assertTrue(IntMatrix.wrap(new int[][] { { 1 } }).adjacent8Points(0, 0).toList().isEmpty());
        }

        @Test
        public void edgeMidpointsExcludeOutsideCoordinates() {
            final IntMatrix matrix = IntMatrix.wrap(new int[3][3]);
            assertEquals(List.of(Point.of(0, 0), Point.of(0, 1), Point.of(1, 1), Point.of(2, 1), Point.of(2, 0)), matrix.adjacent8Points(1, 0).toList());
            assertEquals(List.of(Point.of(0, 1), Point.of(0, 2), Point.of(2, 2), Point.of(2, 1), Point.of(1, 1)), matrix.adjacent8Points(1, 2).toList());
        }
    }

    @Nested
    class MainDiagonalPointsTests {

        static java.util.stream.Stream<Arguments> mainDiagonalCases() {
            return java.util.stream.Stream.of(
                    Arguments.of("3x3 square", IntMatrix.wrap(new int[3][3]), List.of(Point.of(0, 0), Point.of(1, 1), Point.of(2, 2))),
                    Arguments.of("2x3 wide", IntMatrix.wrap(new int[2][3]), List.of(Point.of(0, 0), Point.of(1, 1))),
                    Arguments.of("3x2 tall", IntMatrix.wrap(new int[3][2]), List.of(Point.of(0, 0), Point.of(1, 1))),
                    Arguments.of("1x2 single row", IntMatrix.wrap(new int[1][2]), List.of(Point.of(0, 0))),
                    Arguments.of("0x0 empty", IntMatrix.empty(), List.of()));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("mainDiagonalCases")
        public void yieldsMainDiagonalCoordinates(final String scenario, final IntMatrix matrix, final List<Point> expected) {
            assertEquals(expected, matrix.mainDiagonalPoints().toList());
        }
    }

    @Nested
    class AntiDiagonalPointsTests {

        static java.util.stream.Stream<Arguments> antiDiagonalCases() {
            return java.util.stream.Stream.of(
                    Arguments.of("3x3 square", IntMatrix.wrap(new int[3][3]), List.of(Point.of(0, 2), Point.of(1, 1), Point.of(2, 0))),
                    Arguments.of("3x2 tall", IntMatrix.wrap(new int[3][2]), List.of(Point.of(0, 1), Point.of(1, 0))),
                    Arguments.of("1x2 single row", IntMatrix.wrap(new int[1][2]), List.of(Point.of(0, 1))),
                    Arguments.of("0x0 empty", IntMatrix.empty(), List.of()));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("antiDiagonalCases")
        public void yieldsAntiDiagonalCoordinates(final String scenario, final IntMatrix matrix, final List<Point> expected) {
            assertEquals(expected, matrix.antiDiagonalPoints().toList());
        }

        @Test
        public void emptyAndDegenerateShapesYieldEmptyAntiDiagonalPoints() {
            assertEquals(0L, IntMatrix.empty().antiDiagonalPoints().count());
            assertEquals(0L, IntMatrix.empty().resize(0, 5).antiDiagonalPoints().count());
            assertEquals(0L, IntMatrix.empty().resize(5, 0).antiDiagonalPoints().count());
        }
    }

    @Nested
    class DiagonalMutatorTests {

        @Test
        public void diagonalLengthMismatchMessageNamesShorterSide() {
            final String expected = "Diagonal array length must equal min(rowCount, columnCount): expected 2 but got 3";

            assertEquals(expected, assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(new int[2][3]).setMainDiagonal(new int[3])).getMessage());
            assertEquals(expected,
                    assertThrows(IllegalArgumentException.class, () -> BooleanMatrix.wrap(new boolean[3][2]).setAntiDiagonal(new boolean[3])).getMessage());
            assertEquals(expected,
                    assertThrows(IllegalArgumentException.class, () -> Matrix.wrap(String.class, new String[2][3]).setAntiDiagonal(new String[3]))
                            .getMessage());
        }
    }

    @Nested
    class RowMajorPointsTests {

        @Test
        public void yieldsRowMajorCoordinatesForFullMatrixAndRanges() {
            final IntMatrix m2x2 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertEquals(List.of(Point.of(0, 0), Point.of(0, 1), Point.of(1, 0), Point.of(1, 1)), m2x2.rowMajorPoints().toList());
            assertEquals(List.of(Point.of(1, 0), Point.of(1, 1)), m2x2.rowMajorPoints(1, 2).toList());

            assertEquals(List.of(Point.of(1, 0), Point.of(1, 1), Point.of(1, 2)), createTestMatrix2x3().rowMajorPoints(1, 2).toList());
            assertEquals(List.of(Point.of(1, 0), Point.of(1, 1), Point.of(1, 2), Point.of(2, 0), Point.of(2, 1), Point.of(2, 2)),
                    createTestMatrix().rowMajorPoints(1, 3).toList());

            final IntMatrix m3x2 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            assertEquals(List.of(Point.of(1, 0), Point.of(1, 1), Point.of(2, 0), Point.of(2, 1)), m3x2.rowMajorPoints(1, 3).toList());
            assertEquals(0, IntMatrix.empty().rowMajorPoints().count());
        }

        @Test
        public void rejectsOutOfBoundsRowRanges() {
            final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.rowMajorPoints(-1, 2));
            assertThrows(IndexOutOfBoundsException.class, () -> m.rowMajorPoints(0, 3));
        }

        @Test
        public void emptyPointStreamsSkipNonEmptyAxis() {
            // This logical width requires no row arrays or element storage.
            final IntMatrix zeroRows = IntMatrix.empty().reshape(0, Integer.MAX_VALUE);
            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
                assertEquals(0L, zeroRows.columnMajorPoints().count());
                assertEquals(0L, zeroRows.columnMajorPoints(1, Integer.MAX_VALUE).count());
            });
            assertThrows(IndexOutOfBoundsException.class, () -> zeroRows.columnMajorPoints(-1, 0));
            assertThrows(IndexOutOfBoundsException.class, () -> zeroRows.columnMajorPoints(2, 1));

            final IntMatrix zeroColumns = IntMatrix.wrap(new int[3][0]);
            assertEquals(0L, zeroColumns.rowMajorPoints().count());
            assertEquals(0L, zeroColumns.rowMajorPoints(1, 3).count());
            assertThrows(IndexOutOfBoundsException.class, () -> zeroColumns.rowMajorPoints(0, 4));
            assertThrows(IndexOutOfBoundsException.class, () -> zeroColumns.rowMajorPoints(2, 1));

            // Streams of rows/columns still expose their empty inner streams.
            assertEquals(3L, zeroColumns.rowPoints().count());
            assertEquals(4L, zeroRows.columnPoints(0, 4).count());
        }

        @Test
        public void pointStreamsSupportAdvanceCountExhaustionAndDoNotRetainMatrix() throws Exception {
            final IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });

            try (Stream<Point> rowMajor = matrix.rowMajorPoints(1, 3);
                 Stream<Point> colMajor = matrix.columnMajorPoints(1, 3)) {
                assertFalse(retains(rowMajor, matrix));
                assertFalse(retains(colMajor, matrix));

                final ObjIteratorEx<Point> rIt = (ObjIteratorEx<Point>) rowMajor.iterator();
                rIt.advance(0);
                rIt.advance(-5);
                assertEquals(Point.of(1, 0), rIt.next());
                rIt.advance(2); // skip (1,1), (1,2)
                assertEquals(Point.of(2, 0), rIt.next());
                assertEquals(2L, rIt.count());
                assertFalse(rIt.hasNext());
                assertThrows(NoSuchElementException.class, rIt::next);

                final ObjIteratorEx<Point> cIt = (ObjIteratorEx<Point>) colMajor.iterator();
                assertEquals(Point.of(0, 1), cIt.next());
                cIt.advance(3); // skip (1,1), (2,1), (0,2)
                assertEquals(Point.of(1, 2), cIt.next());
                cIt.advance(Long.MAX_VALUE);
                assertFalse(cIt.hasNext());
                assertEquals(0L, cIt.count());
                assertThrows(NoSuchElementException.class, cIt::next);
            }

            assertEquals(0L, matrix.rowMajorPoints(1, 1).count());
            assertEquals(0L, matrix.columnMajorPoints(2, 2).count());
            assertEquals(3L, IntMatrix.wrap(new int[3][0]).rowPoints().count());
            assertEquals(0L, IntMatrix.wrap(new int[3][0]).rowPoints().flatMap(s -> s).count());
            assertEquals(4L, IntMatrix.empty().resize(0, 4).columnPoints().count());
            assertEquals(0L, IntMatrix.empty().resize(0, 4).columnPoints().flatMap(s -> s).count());
        }

        @Test
        public void pointStreamsToArrayValidatesNullIncompatibleTargetAndProvidesExhaustionMessage() {
            final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertEquals(List.of(Point.of(0, 0), Point.of(0, 1), Point.of(1, 0), Point.of(1, 1)), m.rowMajorPoints().toList());
            assertEquals(List.of(Point.of(0, 0), Point.of(1, 0), Point.of(0, 1), Point.of(1, 1)), m.columnMajorPoints().toList());

            final ObjIteratorEx<Point> ptIt = (ObjIteratorEx<Point>) m.rowMajorPoints().iterator();
            assertThrows(NullPointerException.class, () -> ptIt.toArray((Point[]) null));
            assertThrows(ArrayStoreException.class, () -> ptIt.toArray(new String[2]));
            assertEquals(Point.of(0, 0), ptIt.next());
            final Point[] ptBuf = { Point.of(9, 9), Point.of(9, 9), Point.of(9, 9), Point.of(9, 9), Point.of(9, 9) };
            assertSame(ptBuf, ptIt.toArray(ptBuf));
            assertEquals(Point.of(0, 1), ptBuf[0]);
            assertEquals(Point.of(1, 0), ptBuf[1]);
            assertEquals(Point.of(1, 1), ptBuf[2]);
            assertNull(ptBuf[3]);
            final NoSuchElementException nsee = assertThrows(NoSuchElementException.class, ptIt::next);
            assertNotNull(nsee.getMessage());

            final ObjIteratorEx<Point> colPtIt = (ObjIteratorEx<Point>) m.columnMajorPoints().iterator();
            assertThrows(ArrayStoreException.class, () -> colPtIt.toArray(new String[2]));
            assertEquals(Point.of(0, 0), colPtIt.next());
            assertArrayEquals(new Point[] { Point.of(1, 0), Point.of(0, 1), Point.of(1, 1) }, colPtIt.toArray(new Point[0]));
        }

        @Test
        @SuppressWarnings("unchecked")
        public void pointStreamsCheckOverflowBeforeNullAndRejectIncompatibleTargetBeforeAllocating() throws Exception {
            final Method rowMajorPointStream = AbstractMatrix.class.getDeclaredMethod("rowMajorPointStream", int.class, int.class, int.class);
            rowMajorPointStream.setAccessible(true);
            final Method columnMajorPointStream = AbstractMatrix.class.getDeclaredMethod("columnMajorPointStream", int.class, int.class, int.class);
            columnMajorPointStream.setAccessible(true);

            // 50_000 * 50_000 = 2_500_000_000 > Integer.MAX_VALUE with zero backing storage.
            final ObjIteratorEx<Point> hugeRowMajor = (ObjIteratorEx<Point>) ((Stream<Point>) rowMajorPointStream.invoke(null, 0, 50_000, 50_000)).iterator();
            final ObjIteratorEx<Point> hugeColMajor = (ObjIteratorEx<Point>) ((Stream<Point>) columnMajorPointStream.invoke(null, 0, 50_000, 50_000))
                    .iterator();

            // State before argument, as the throws clauses order them (and as Matrices.mapIndices does): a remainder too large
            // for an array is reported even for a null destination.
            assertThrows(IllegalStateException.class, () -> hugeRowMajor.toArray((Point[]) null));
            assertThrows(IllegalStateException.class, () -> hugeColMajor.toArray((Point[]) null));
            assertThrows(IllegalStateException.class, () -> hugeRowMajor.toArray(new Point[0]));
            assertThrows(IllegalStateException.class, () -> hugeColMajor.toArray(new Point[0]));

            // A null destination for a representable remainder is still a NullPointerException, consuming nothing.
            final ObjIteratorEx<Point> tiny = (ObjIteratorEx<Point>) ((Stream<Point>) rowMajorPointStream.invoke(null, 0, 2, 2)).iterator();
            assertThrows(NullPointerException.class, () -> tiny.toArray((Point[]) null));
            assertEquals(Point.of(0, 0), tiny.next());

            // Matrices.mapIndices, the other lazy object stream that can exceed an array without backing storage, agrees.
            assertThrows(IllegalStateException.class, () -> Matrices.mapIndices(50_000, 50_000, (i, j) -> i, false).iterator().toArray((Integer[]) null));

            // Incompatible component type must throw ArrayStoreException without consuming elements or allocating len elements.
            final ObjIteratorEx<Point> rowMajor = (ObjIteratorEx<Point>) ((Stream<Point>) rowMajorPointStream.invoke(null, 0, 1000, 1000)).iterator();
            final ObjIteratorEx<Point> colMajor = (ObjIteratorEx<Point>) ((Stream<Point>) columnMajorPointStream.invoke(null, 0, 1000, 1000)).iterator();
            final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

            if (threads != null) {
                // Warm up exception path.
                final ObjIteratorEx<Point> warmup = (ObjIteratorEx<Point>) ((Stream<Point>) rowMajorPointStream.invoke(null, 0, 2, 2)).iterator();
                assertThrows(ArrayStoreException.class, () -> warmup.toArray(new String[0]));
                final long rowAlloc = allocatedByCurrentThread(threads, () -> assertThrows(ArrayStoreException.class, () -> rowMajor.toArray(new String[0])));
                final long colAlloc = allocatedByCurrentThread(threads, () -> assertThrows(ArrayStoreException.class, () -> colMajor.toArray(new String[0])));
                assertTrue(rowAlloc < 65_536, "rowMajorPointStream allocated too much before ArrayStoreException: " + rowAlloc);
                assertTrue(colAlloc < 65_536, "columnMajorPointStream allocated too much before ArrayStoreException: " + colAlloc);
            } else {
                assertThrows(ArrayStoreException.class, () -> rowMajor.toArray(new String[0]));
                assertThrows(ArrayStoreException.class, () -> colMajor.toArray(new String[0]));
            }

            // Iterators remain unconsumed after ArrayStoreException.
            assertEquals(Point.of(0, 0), rowMajor.next());
            assertEquals(Point.of(0, 0), colMajor.next());
            assertEquals(1_000_000L - 1, rowMajor.count());
            assertEquals(1_000_000L - 1, colMajor.count());

            // Normal toArray(Point[]) after partial advance and exact exhaustion.
            final ObjIteratorEx<Point> small = (ObjIteratorEx<Point>) ((Stream<Point>) rowMajorPointStream.invoke(null, 1, 3, 2)).iterator();
            small.advance(1);
            final Point[] oversized = new Point[5];
            Arrays.fill(oversized, Point.of(9, 9));
            assertSame(oversized, small.toArray(oversized));
            assertEquals(Point.of(1, 1), oversized[0]);
            assertEquals(Point.of(2, 0), oversized[1]);
            assertEquals(Point.of(2, 1), oversized[2]);
            assertNull(oversized[3]);
            assertEquals(Point.of(9, 9), oversized[4]);
            assertFalse(small.hasNext());
        }

        @Test
        @SuppressWarnings("unchecked")
        public void pointStreamsProvideFastBulkIteratorsFreshEmptyInnerStreamsAndFailFastToArray() throws IllegalAccessException {
            final IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 } });

            final ObjIteratorEx<Point> mainIt = (ObjIteratorEx<Point>) matrix.mainDiagonalPoints().iterator();
            assertEquals(List.of(Point.of(0, 0), Point.of(1, 1)), mainIt.toList());
            assertFalse(mainIt.hasNext());

            final ObjIteratorEx<Point> antiIt = (ObjIteratorEx<Point>) matrix.antiDiagonalPoints().iterator();
            antiIt.advance(1);
            assertEquals(1L, antiIt.count());

            // Incompatible destination array fails fast without consuming elements or allocating huge destination storage.
            final IntMatrix tall = IntMatrix.wrap(new int[1000][2]);
            final ObjIteratorEx<Point> diagFailIt = (ObjIteratorEx<Point>) tall.mainDiagonalPoints().iterator();
            assertThrows(ArrayStoreException.class, () -> diagFailIt.toArray(new String[0]));
            assertEquals(Point.of(0, 0), diagFailIt.next());

            // rowPoints and columnPoints ranges validate bounds and yield independent closeable inner streams on degenerate shapes.
            assertEquals(List.of(List.of(Point.of(1, 0), Point.of(1, 1), Point.of(1, 2))), matrix.rowPoints(1, 2).map(Stream::toList).toList());
            assertEquals(List.of(List.of(Point.of(0, 1), Point.of(1, 1)), List.of(Point.of(0, 2), Point.of(1, 2))),
                    matrix.columnPoints(1, 3).map(Stream::toList).toList());

            final IntMatrix nx0 = IntMatrix.wrap(new int[3][0]);
            final Stream<Stream<Point>> emptyRowPointStreams = nx0.rowPoints(0, 3);
            assertFalse(retains(emptyRowPointStreams, nx0));
            final List<Stream<Point>> rowStreamList = emptyRowPointStreams.toList();
            assertEquals(3, rowStreamList.size());
            for (final Stream<Point> inner : rowStreamList) {
                assertEquals(0L, inner.count());
            }

            final Matrix<String> zx3 = Matrix.empty(String.class, 3);
            final Stream<Stream<Point>> emptyColPointStreams = zx3.columnPoints(0, 3);
            assertFalse(retains(emptyColPointStreams, zx3));
            final Stream<Point>[] colStreamArr = emptyColPointStreams.iterator().toArray(new Stream[0]);
            assertEquals(3, colStreamArr.length);
            for (final Stream<Point> inner : colStreamArr) {
                assertEquals(0L, inner.count());
            }
        }
    }

    @Nested
    class ColumnMajorPointsTests {

        @Test
        public void yieldsColumnMajorCoordinatesForFullMatrixAndRanges() {
            final IntMatrix m2x2 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertEquals(List.of(Point.of(0, 0), Point.of(1, 0), Point.of(0, 1), Point.of(1, 1)), m2x2.columnMajorPoints().toList());
            assertEquals(List.of(Point.of(0, 0), Point.of(1, 0)), m2x2.columnMajorPoints(0, 1).toList());
            assertEquals(List.of(Point.of(0, 1), Point.of(1, 1)), m2x2.columnMajorPoints(1, 2).toList());

            final IntMatrix m2x3 = createTestMatrix2x3();
            assertEquals(List.of(Point.of(0, 1), Point.of(1, 1)), m2x3.columnMajorPoints(1, 2).toList());
            assertEquals(List.of(Point.of(0, 1), Point.of(1, 1), Point.of(0, 2), Point.of(1, 2)), m2x3.columnMajorPoints(1, 3).toList());
            assertEquals(0, IntMatrix.empty().columnMajorPoints().count());
        }

        @Test
        public void rejectsOutOfBoundsColumnRanges() {
            final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.columnMajorPoints(-1, 2));
            assertThrows(IndexOutOfBoundsException.class, () -> m.columnMajorPoints(0, 3));
        }
    }

    @Nested
    class RowPointsTests {

        @Test
        public void yieldsPerRowPointStreamsForFullMatrixAndRanges() {
            final List<List<Point>> rows2x3 = createTestMatrix2x3().rowPoints().map(Stream::toList).toList();
            assertEquals(List.of(List.of(Point.of(0, 0), Point.of(0, 1), Point.of(0, 2)), List.of(Point.of(1, 0), Point.of(1, 1), Point.of(1, 2))), rows2x3);

            final List<List<Point>> range3x3 = createTestMatrix().rowPoints(1, 3).map(Stream::toList).toList();
            assertEquals(List.of(List.of(Point.of(1, 0), Point.of(1, 1), Point.of(1, 2)), List.of(Point.of(2, 0), Point.of(2, 1), Point.of(2, 2))), range3x3);

            final IntMatrix m3x2 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            assertEquals(List.of(List.of(Point.of(1, 0), Point.of(1, 1)), List.of(Point.of(2, 0), Point.of(2, 1))),
                    m3x2.rowPoints(1, 3).map(Stream::toList).toList());

            assertEquals(0, IntMatrix.empty().rowPoints().count());
        }

        @Test
        public void rejectsOutOfBoundsRowRanges() {
            final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.rowPoints(-1, 2));
            assertThrows(IndexOutOfBoundsException.class, () -> m.rowPoints(0, 3));
        }
    }

    @Nested
    class ColumnPointsTests {

        @Test
        public void yieldsPerColumnPointStreamsForFullMatrixAndRanges() {
            final IntMatrix m2x3 = createTestMatrix2x3();
            assertEquals(List.of(List.of(Point.of(0, 0), Point.of(1, 0)), List.of(Point.of(0, 1), Point.of(1, 1)), List.of(Point.of(0, 2), Point.of(1, 2))),
                    m2x3.columnPoints().map(Stream::toList).toList());
            assertEquals(List.of(List.of(Point.of(0, 1), Point.of(1, 1)), List.of(Point.of(0, 2), Point.of(1, 2))),
                    m2x3.columnPoints(1, 3).map(Stream::toList).toList());
            assertEquals(List.of(List.of(Point.of(0, 0), Point.of(1, 0)), List.of(Point.of(0, 1), Point.of(1, 1))),
                    m2x3.columnPoints(0, 2).map(Stream::toList).toList());
            assertEquals(0, IntMatrix.empty().columnPoints().count());
        }

        @Test
        public void rejectsOutOfBoundsColumnRanges() {
            final IntMatrix m = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.columnPoints(-1, 2));
            assertThrows(IndexOutOfBoundsException.class, () -> m.columnPoints(0, 3));
        }
    }

    @Nested
    class MainDiagonalStreamTests {

        @Test
        public void yieldsMainDiagonalElements() {
            assertArrayEquals(new int[] { 1, 5, 9 }, createTestMatrix().mainDiagonalStream().toArray());
        }
    }

    @Nested
    class AntiDiagonalStreamTests {

        @Test
        public void yieldsAntiDiagonalElements() {
            assertArrayEquals(new int[] { 3, 5, 7 }, createTestMatrix().antiDiagonalStream().toArray());
        }
    }

    @Nested
    class RowMajorStreamTests {

        @Test
        public void yieldsRowMajorElementsForFullMatrixAndRanges() {
            assertArrayEquals(new int[] { 1, 2, 3, 4, 5, 6 }, createTestMatrix2x3().rowMajorStream().toArray());
            assertArrayEquals(new int[] { 4, 5, 6, 7, 8, 9 }, createTestMatrix().rowMajorStream(1, 3).toArray());
            assertArrayEquals(new int[] { 4, 5, 6 }, createTestMatrix().rowMajorStream(1, 2).toArray());
            assertArrayEquals(new int[] { 4, 5, 6 }, createTestMatrix2x3().rowMajorStream(1, 2).toArray());
            assertArrayEquals(new int[] { 3, 4, 5, 6 }, IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } }).rowMajorStream(1, 3).toArray());
            assertEquals(0, IntMatrix.empty().rowMajorStream().count());
        }
    }

    @Nested
    class ColumnMajorStreamTests {

        @Test
        public void yieldsColumnMajorElementsForFullMatrixAndRanges() {
            assertArrayEquals(new int[] { 1, 4, 2, 5, 3, 6 }, createTestMatrix2x3().columnMajorStream().toArray());
            assertArrayEquals(new int[] { 2, 5, 3, 6 }, createTestMatrix2x3().columnMajorStream(1, 3).toArray());
            assertArrayEquals(new int[] { 2, 5 }, createTestMatrix2x3().columnMajorStream(1, 2).toArray());
            assertArrayEquals(new int[] { 2, 5, 8, 3, 6, 9 }, createTestMatrix().columnMajorStream(1, 3).toArray());
            assertArrayEquals(new int[] { 2, 5, 8 }, createTestMatrix().columnMajorStream(1, 2).toArray());
            assertEquals(0, IntMatrix.empty().columnMajorStream().count());
        }

        @Test
        public void singleRowSlicesPreserveBoundsLivenessAndRetryableStores() {
            final Number[] row = new Number[64];
            Arrays.setAll(row, i -> i);
            final Matrix<Number> matrix = Matrix.wrap(Number.class, row);
            final List<Number> flat = matrix.flatten();
            flat.set(0, -1);
            flat.add(-2);
            assertEquals(0, row[0]);
            assertEquals(Arrays.asList(row).subList(0, 32), matrix.columnMajorStream(0, 32).toList());
            try (Stream<Number> stream = matrix.columnMajorStream(2, 60)) {
                final ObjIteratorEx<Number> iterator = matrixIterator(stream);
                iterator.advance(2);
                row[8] = 1.5;
                final Integer[] narrow = new Integer[64];
                assertThrows(ArrayStoreException.class, () -> iterator.toArray(narrow));
                assertEquals(7, narrow[3]);
                assertEquals(1.5, iterator.next());
                final Number[] expected = row.clone();
                System.arraycopy(expected, 9, expected, 0, 51);
                expected[51] = null;
                assertSame(row, iterator.toArray(row));
                assertArrayEquals(expected, row);
                assertFalse(iterator.hasNext());
            }
        }
    }

    @Nested
    class RowStreamsTests {

        @Test
        public void yieldsPerRowStreamsForFullMatrixAndRanges() {
            final List<int[]> rows2x3 = createTestMatrix2x3().rowStreams().map(s -> s.toArray()).toList();
            assertEquals(2, rows2x3.size());
            assertArrayEquals(new int[] { 1, 2, 3 }, rows2x3.get(0));
            assertArrayEquals(new int[] { 4, 5, 6 }, rows2x3.get(1));

            final List<int[]> range3x3 = createTestMatrix().rowStreams(1, 3).map(s -> s.toArray()).toList();
            assertEquals(2, range3x3.size());
            assertArrayEquals(new int[] { 4, 5, 6 }, range3x3.get(0));
            assertArrayEquals(new int[] { 7, 8, 9 }, range3x3.get(1));

            final List<Integer> rowSums = createTestMatrix2x3().rowStreams().map(s -> s.sum()).toList();
            assertEquals(List.of(6, 15), rowSums);
            assertEquals(0, IntMatrix.empty().rowStreams().count());
        }
    }

    @Nested
    class ColumnStreamsTests {

        @Test
        public void yieldsPerColumnStreamsForFullMatrixAndRanges() {
            final List<int[]> cols2x3 = createTestMatrix2x3().columnStreams().map(s -> s.toArray()).toList();
            assertEquals(3, cols2x3.size());
            assertArrayEquals(new int[] { 1, 4 }, cols2x3.get(0));
            assertArrayEquals(new int[] { 2, 5 }, cols2x3.get(1));
            assertArrayEquals(new int[] { 3, 6 }, cols2x3.get(2));

            final List<int[]> range2x3 = createTestMatrix2x3().columnStreams(1, 3).map(s -> s.toArray()).toList();
            assertEquals(2, range2x3.size());
            assertArrayEquals(new int[] { 2, 5 }, range2x3.get(0));
            assertArrayEquals(new int[] { 3, 6 }, range2x3.get(1));

            final List<int[]> range3x3 = createTestMatrix().columnStreams(1, 3).map(s -> s.toArray()).toList();
            assertEquals(2, range3x3.size());
            assertArrayEquals(new int[] { 2, 5, 8 }, range3x3.get(0));
            assertArrayEquals(new int[] { 3, 6, 9 }, range3x3.get(1));

            final List<Double> colAvgs = DoubleMatrix.wrap(new double[][] { { 1.0, 2.0 }, { 3.0, 4.0 } })
                    .columnStreams()
                    .map(s -> s.average().orElse(0))
                    .toList();
            assertEquals(2, colAvgs.size());
            assertEquals(2.0, colAvgs.get(0), 0.001);
            assertEquals(3.0, colAvgs.get(1), 0.001);
            assertEquals(0, IntMatrix.empty().columnStreams().count());
        }
    }

    @Nested
    class AcceptTests {

        @Test
        public void passesMatrixInstanceToConsumer() {
            final IntMatrix matrix = createTestMatrix();
            final List<Integer> values = new ArrayList<>();
            matrix.accept(m -> {
                values.add(m.get(0, 0));
                values.add(m.get(2, 2));
            });
            assertEquals(List.of(1, 9), values);

            final IntMatrix m2x2 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            final AtomicInteger sum = new AtomicInteger();
            m2x2.accept(m -> {
                for (int i = 0; i < m.rowCount(); i++) {
                    for (int j = 0; j < m.columnCount(); j++) {
                        sum.addAndGet(m.get(i, j));
                    }
                }
            });
            assertEquals(10, sum.get());
        }

        @Test
        public void rejectsNullActionAndPropagatesConsumerException() {
            final IntMatrix matrix = createTestMatrix();
            assertThrows(IllegalArgumentException.class, () -> matrix.accept((Throwables.Consumer<IntMatrix, RuntimeException>) null));
            assertThrows(RuntimeException.class, () -> matrix.accept(m -> {
                throw new RuntimeException("Test exception");
            }));
        }
    }

    @Nested
    class ApplyTests {

        @Test
        public void appliesMapperAndReturnsResult() {
            final IntMatrix matrix = createTestMatrix();
            assertEquals("Matrix 3x3", matrix.apply(m -> "Matrix " + m.rowCount() + "x" + m.columnCount()));
            assertEquals(Integer.valueOf(45), matrix.apply(m -> m.rowMajorStream().sum()));

            final IntMatrix m2x2 = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            assertEquals(Integer.valueOf(4), m2x2.apply(m -> m.rowCount() * m.columnCount()));
            assertEquals(Integer.valueOf(10), m2x2.apply(m -> m.rowMajorStream().sum()));
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 3 }, { 2, 4 } }), m2x2.apply(IntMatrix::transpose));
        }

        @Test
        public void rejectsNullMapperAndPropagatesFunctionException() {
            final IntMatrix matrix = createTestMatrix();
            assertThrows(IllegalArgumentException.class, () -> matrix.apply((Throwables.Function<IntMatrix, String, RuntimeException>) null));
            assertThrows(RuntimeException.class, () -> matrix.apply(m -> {
                throw new RuntimeException("Test exception");
            }));
        }

        @Test
        public void permitsNullReturnValue() {
            final Matrix<String> single = Matrix.wrap(String.class, new String[][] { { "only" } });
            assertNull(single.apply(m -> null));
        }
    }

    @Nested
    class AppendToTests {

        @Test
        public void matchesPrintlnRenderingForEveryTypeAndEmptyMatrix() {
            final List<AbstractMatrix<?, ?, ?, ?, ?>> matrices = List.of(BooleanMatrix.wrap(new boolean[][] { { true, false } }),
                    ByteMatrix.wrap(new byte[][] { { Byte.MIN_VALUE, Byte.MAX_VALUE } }), CharMatrix.wrap(new char[][] { { 'a', '\n', '\'', (char) 0 } }),
                    ShortMatrix.wrap(new short[][] { { Short.MIN_VALUE } }), IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }),
                    LongMatrix.wrap(new long[][] { { Long.MIN_VALUE, Long.MAX_VALUE } }), FloatMatrix.wrap(new float[][] { { Float.NaN, -0.0f, 0.1f, 1e10f } }),
                    DoubleMatrix.wrap(new double[][] { { Double.NaN, -0.0, 1e-10, Double.NEGATIVE_INFINITY } }),
                    Matrix.wrap(Object.class, new Object[][] { { null, "x", new int[] { 1, 2 } } }));

            for (final AbstractMatrix<?, ?, ?, ?, ?> m : matrices) {
                final StringBuilder sb = new StringBuilder();
                m.appendTo(sb);
                assertEquals(m.toMultilineString(), sb.toString(), m.getClass().getSimpleName());
            }

            assertEquals("['a', '\\n', '\\'']", CharMatrix.wrap(new char[][] { { 'a', '\n', '\'' } }).toMultilineString());
            assertEquals("[null, x]", Matrix.wrap(String.class, new String[][] { { null, "x" } }).toMultilineString());

            final StringBuilder empty = new StringBuilder();
            IntMatrix.empty().appendTo(empty);
            assertEquals("[]", empty.toString());
        }

        @Test
        public void appendToEveryDestinationMatchesRenderingForEveryPrimitiveType() {
            final Random rnd = new Random(31);
            final int[][] shapes = { { 0, 0 }, { 0, 7 }, { 1, 1 }, { 2, 3 }, { 6000, 0 }, { 1, 6000 }, { 300, 40 }, { 3, 2500 } };

            for (final String type : PRIMITIVE_TYPES) {
                for (final int[] shape : shapes) {
                    final AbstractMatrix<?, ?, ?, ?, ?> m = randomPrimitiveMatrix(type, shape[0], shape[1], rnd);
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
        public void stagesPrimitiveCellsInBoundedImmutableChunks() {
            final Random rnd = new Random(7);

            for (final String type : PRIMITIVE_TYPES) {
                final AbstractMatrix<?, ?, ?, ?, ?> m = randomPrimitiveMatrix(type, 200, 300, rnd);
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
        public void stagesZeroColumnRowsInChunks() {
            final IntMatrix m = IntMatrix.wrap(new int[20000][0]);
            final String expected = String.join("\n", Collections.nCopies(20000, "[]"));
            final RecordingAppendable recorder = new RecordingAppendable();

            m.appendTo(recorder);

            assertEquals(expected, recorder.joined());
            assertEquals(expected, m.toMultilineString());
            assertTrue(recorder.parts.size() <= expected.length() / 8192 + 1, recorder.parts.size() + " append calls");
        }

        @Test
        public void writerSubclassesStillReceiveImmutableChunks() {
            final IntMatrix matrix = IntMatrix.range(0, 9000);
            final String expected = matrix.toMultilineString();
            final List<CharSequence> chunks = new ArrayList<>();
            final StringWriter custom = new StringWriter() {
                @Override
                public StringWriter append(final CharSequence s) {
                    chunks.add(s);
                    return super.append(s);
                }
            };
            for (final Appendable output : List.of(new StringBuffer(), new StringWriter(), custom)) {
                matrix.appendTo(output);
                assertEquals(expected, output.toString());
            }
            assertTrue(chunks.size() > 1);
            assertEquals(expected, String.join("", chunks));
        }

        @Test
        public void wrapsIOExceptionFromSmallAndChunkedAppends() {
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
        public void validatesDestinationBeforeRenderingAndPreservesNullableValues() {
            final NullPointerException renderingFailure = new NullPointerException("element rendering failed");
            final Object value = new Object() {
                @Override
                public String toString() {
                    throw renderingFailure;
                }
            };
            final Matrix<Object> failingMatrix = Matrix.wrap(Object.class, new Object[][] { { value } });

            final IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> failingMatrix.appendTo(null));
            assertTrue(failure.getMessage().contains(cs.output));
            assertSame(renderingFailure, assertThrows(NullPointerException.class, () -> failingMatrix.appendTo(new StringBuilder())));

            final StringBuilder output = new StringBuilder();
            Matrix.wrap(Object.class, new Object[][] { { null } }).appendTo(output);
            assertEquals("[null]", output.toString());
        }

        @Test
        public void outputImplementationNullPointerExceptionIsNotTranslated() {
            final NullPointerException failure = new NullPointerException("output implementation failed");
            final Appendable output = new Appendable() {
                @Override
                public Appendable append(final CharSequence value) {
                    throw failure;
                }

                @Override
                public Appendable append(final CharSequence value, final int start, final int end) {
                    throw failure;
                }

                @Override
                public Appendable append(final char value) {
                    throw failure;
                }
            };

            assertSame(failure, assertThrows(NullPointerException.class, () -> Matrix.wrap(Object.class, new Object[][] { { null } }).appendTo(output)));
            assertSame(failure, assertThrows(NullPointerException.class, () -> IntMatrix.empty().appendTo(output)));
        }

        @Test
        public void propagatesElementFailureWithoutWrappingOrDiscardingWrittenPrefix() {
            final IllegalStateException failure = new IllegalStateException("element rendering failed");
            final Object failingElement = new Object() {
                @Override
                public String toString() {
                    throw failure;
                }
            };
            final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[][] { { "first", failingElement } });
            final StringBuilder output = new StringBuilder();

            // appendTo writes incrementally; println renders first and propagates the same element failure.
            assertSame(failure, assertThrows(IllegalStateException.class, () -> matrix.appendTo(output)));
            assertEquals("[first, ", output.toString());
            assertSame(failure, assertThrows(IllegalStateException.class, matrix::toMultilineString));
            assertSame(failure, assertThrows(IllegalStateException.class, matrix::println));
        }

        @Test
        public void objectCellsRenderCyclicArraysSafelyAndStreamCellByCell() {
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
        public void collectionAndArrayCellsReuseStateWithoutSharingPathsOrPartialWrites() {
            final List<Object> cycle = new ArrayList<>();
            cycle.add(new Object[] { cycle, 2 });
            final Object[] row = { cycle, new Object[] { 3 }, List.of(4, 5), cycle };
            final Matrix<Object> matrix = Matrix.wrap(Object.class, row);
            final String expected = "[[[[...], 2]], [3], [4, 5], [[[...], 2]]]";
            assertEquals(expected, matrix.toMultilineString());
            for (final Appendable output : List.of(new StringWriter(), new StringBuilder())) {
                matrix.appendTo(output);
                assertEquals(expected, output.toString());
            }

            row[0] = new Object[] { row };
            row[3] = new Object[] { matrix.a };
            assertEquals("[[[[...]], [3], [4, 5], [[...]]]]", matrix.toString());
        }

        @Test
        public void completedCollectionsWithNestedContainersAreNotMistakenForCycles() {
            // Each repeated value holds another container, so it was itself an active parent before it completed.
            final List<Object> list = List.of(List.of(1));
            final List<Object> arrayHolder = List.of((Object) new Object[] { 2 });
            final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[] { List.of(list, list), list, List.of(arrayHolder, arrayHolder), arrayHolder });
            final String expected = "[[[[1]], [[1]]], [[1]], [[[2]], [[2]]], [[2]]]";
            assertEquals(expected, matrix.toMultilineString());
            for (final Appendable output : List.of(new StringWriter(), new StringBuilder())) {
                matrix.appendTo(output);
                assertEquals(expected, output.toString());
            }
        }

        @Test
        public void genericRenderingPresizesNoLargerThanTheRendering() {
            final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

            // Empty strings render as nothing, so separators and brackets are the whole rendering. A builder presized by a
            // per-cell guess (eight characters each) reserved several times the result.
            final String[][] wide = new String[1][200_000];
            Arrays.fill(wide[0], "");
            final String[][] tall = new String[100_000][1];

            for (final String[] row : tall) {
                row[0] = "";
            }

            // Rows without cells still render their brackets: "[]" each.
            final String[][] noColumns = new String[200_000][0];

            // The bytes a builder takes per character: 1 with compact strings (Latin-1), 2 without (-XX:-CompactStrings).
            final double bytesPerChar = threads == null ? 0 : builderBytesPerChar(threads);

            for (final Matrix<String> m : List.of(Matrix.wrap(String.class, wide), Matrix.wrap(String.class, tall), Matrix.wrap(String.class, noColumns))) {
                final String shape = m.rowCount() + " x " + m.columnCount();
                final long rowLength = Math.max(2L, 2L * m.columnCount());
                final String text = m.toString();
                final String multiline = m.toMultilineString();
                assertEquals(m.rowCount() * rowLength + 2L * m.rowCount(), text.length(), shape);
                assertEquals(m.rowCount() * rowLength + m.rowCount() - 1, multiline.length(), shape);

                if (threads != null) {
                    // An exactly presized builder plus the final copy take twice the length. A builder that had to grow (from at
                    // least half the length, to at least all of it) takes at least 2.5 times it, and one presized a quarter
                    // larger than the length 2.25 times.
                    final long toStringBytes = allocatedByCurrentThread(threads, m::toString);
                    assertTrue(toStringBytes < 2.25 * text.length() * bytesPerChar,
                            shape + " toString allocated " + toStringBytes + " bytes for " + text.length() + " chars of " + bytesPerChar + " bytes");
                    final long multilineBytes = allocatedByCurrentThread(threads, m::toMultilineString);
                    assertTrue(multilineBytes < 2.25 * multiline.length() * bytesPerChar, shape + " toMultilineString allocated " + multilineBytes
                            + " bytes for " + multiline.length() + " chars of " + bytesPerChar + " bytes");
                }
            }
        }

        private static double builderBytesPerChar(final com.sun.management.ThreadMXBean threads) {
            final int capacity = 1 << 20;
            // Kept reachable, so the allocation cannot be optimized away.
            final StringBuilder[] kept = new StringBuilder[1];
            final long bytes = allocatedByCurrentThread(threads, () -> kept[0] = new StringBuilder(capacity));
            assertEquals(capacity, kept[0].capacity());
            return Math.round(bytes / (double) capacity);
        }

        @Test
        public void estimateStringCapacityCapsAtMaxWithoutLongOverflow() {
            assertEquals(1 << 24, AbstractMatrix.estimateStringCapacity(Integer.MAX_VALUE, (long) Integer.MAX_VALUE * Integer.MAX_VALUE, 10));
            assertEquals(1 << 24, AbstractMatrix.estimateStringCapacity(10, Long.MAX_VALUE / 2, 10));
            assertEquals(2, AbstractMatrix.estimateStringCapacity(0, 0, 10));
            assertEquals(16, AbstractMatrix.estimateStringCapacity(3, 0, 8));
        }

        @Test
        public void appendToExposesImmutableCharSequencesAndHandlesZeroColumnMatrix() {
            // Matrix.appendTo(Appendable) exposes immutable CharSequences even when Appendable retains raw references.
            final List<CharSequence> retained = new ArrayList<>();
            final Appendable retaining = new Appendable() {
                @Override
                public Appendable append(final CharSequence csq) {
                    retained.add(csq);
                    return this;
                }

                @Override
                public Appendable append(final CharSequence csq, final int start, final int end) {
                    retained.add(csq.subSequence(start, end));
                    return this;
                }

                @Override
                public Appendable append(final char c) {
                    retained.add(String.valueOf(c));
                    return this;
                }
            };

            final Object[] cyclic = new Object[2];
            cyclic[0] = "cyc";
            cyclic[1] = cyclic;
            final Matrix<Object> rich = Matrix.wrap(Object.class, new Object[][] { { new Object[] { "a", "b" }, new int[] { 10, 20 }, List.of("x", "y") },
                    { new Object[] { "c", "d" }, new long[] { 30L, 40L }, cyclic } });
            rich.appendTo(retaining);

            final StringBuilder rebuilt = new StringBuilder();
            for (final CharSequence seq : retained) {
                rebuilt.append(seq);
            }
            assertEquals(rich.toMultilineString(), rebuilt.toString());

            // N x 0 Matrix appendTo(Appendable).
            final StringBuilder nx0Out = new StringBuilder();
            Matrix.empty(String.class).resize(3, 0).appendTo(nx0Out);
            assertEquals("[]\n[]\n[]", nx0Out.toString());

            final StringWriter nx0Writer = new StringWriter();
            Matrix.empty(String.class).resize(3, 0).appendTo(nx0Writer);
            assertEquals("[]\n[]\n[]", nx0Writer.toString());
        }
    }

    @Nested
    class PrintlnTests {

        private static final class CustomList extends ArrayList<String> {
            private static final long serialVersionUID = 1L;

            CustomList(final String... elements) {
                super(Arrays.asList(elements));
            }

            @Override
            public String toString() {
                return "custom";
            }
        }

        private static final class CustomMap extends HashMap<String, Integer> {
            private static final long serialVersionUID = 1L;

            CustomMap() {
                put("key", 1);
            }

            @Override
            public String toString() {
                return "customMap";
            }
        }

        @Test
        public void printlnSucceedsOnPopulatedMatrix() {
            final IntMatrix matrix = createTestMatrix();
            assertFalse(matrix.isEmpty());
            assertDoesNotThrow(matrix::println);
        }

        @Test
        @SuppressWarnings("rawtypes")
        public void printlnRendersCollectionCellsLikeAppendTo() {
            final CustomList list = new CustomList("entry");
            final List<Matrix<?>> matrices = List.of(Matrix.wrap(CustomList.class, new CustomList[][] { { list } }),
                    Matrix.wrap(List.class, new List[][] { { list }, { new CustomList("a", "b") } }), Matrix.wrap(Object.class, new Object[][] { { list } }),
                    Matrix.wrap(Map.class, new Map[][] { { new CustomMap(), null } }), Matrix.wrap(String.class, new String[][] { { "x", null } }));

            for (final Matrix<?> m : matrices) {
                final StringBuilder sb = new StringBuilder();
                m.appendTo(sb);
                assertEquals(sb.toString(), m.toMultilineString(), m.elementType().getSimpleName());
            }

            assertEquals("[[entry]]", matrices.get(0).toMultilineString());
        }

        @Test
        public void printlnWritesMultilineRenderingAndLineSeparatorToSystemOut() {
            final PrintStream originalOut = System.out;
            final ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try {
                System.setOut(new PrintStream(baos, true, StandardCharsets.UTF_8));
                IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }).println();
            } finally {
                System.setOut(originalOut);
            }
            assertEquals("[1, 2]\n[3, 4]" + System.lineSeparator(), baos.toString(StandardCharsets.UTF_8));
        }
    }

    @Nested
    class ToMultilineStringTests {

        @Test
        public void formatsPrimitiveObjectUnicodeAndEmptyMatrices() {
            final String intOutput = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }).toMultilineString();
            assertNotNull(intOutput);
            assertTrue(intOutput.contains("1"));
            assertTrue(intOutput.contains("2"));
            assertTrue(intOutput.contains("4"));

            final String doubleOutput = DoubleMatrix.wrap(new double[][] { { 1.5, 2.5 }, { 3.5, 4.5 } }).toMultilineString();
            assertNotNull(doubleOutput);
            assertTrue(doubleOutput.contains("1.5"));

            final String unicodeOutput = Matrix.wrap(new String[][] { { "Bob海😀洋", "B" }, { "C", "Bob海😀洋" } }).toMultilineString();
            assertNotNull(unicodeOutput);
            assertTrue(unicodeOutput.contains("😀"));

            assertEquals("[]", IntMatrix.empty().toMultilineString());
        }
    }

    @Nested
    class RowIdentityIndexTests {

        @Test
        public void indexFindsEveryAddedRowByIdentityOnly() {
            for (final int n : new int[] { 1, 2, 3, 5, 6, 7, 21, 22, 42, 43, 64, 85, 86, 170, 171, 1000 }) {
                final Object[] rows = new Object[n];

                for (int i = 0; i < n; i++) {
                    rows[i] = new int[] { i };
                }

                final AbstractMatrix.RowIdentityIndex index = new AbstractMatrix.RowIdentityIndex(rows, n);

                for (int i = 0; i < n; i++) {
                    assertEquals(-1, index.indexOf(rows[i]));
                    assertEquals(-1, index.add(i));
                    assertEquals(i, index.add(i), "re-adding a position reports the indexed one");
                }

                for (int i = 0; i < n; i++) {
                    assertEquals(i, index.indexOf(rows[i]));
                    assertEquals(-1, index.indexOf(new int[] { i }), "an equal but distinct array is not found");
                }

                assertEquals(-1, index.indexOf(null));
            }
        }

        @Test
        public void indexReportsFirstPositionOfRepeatedRow() {
            final int[] shared = { 1 };
            final Object[] rows = { new int[] { 0 }, shared, new int[] { 2 }, shared, shared };
            final AbstractMatrix.RowIdentityIndex index = new AbstractMatrix.RowIdentityIndex(rows, rows.length);

            assertEquals(-1, index.add(0));
            assertEquals(-1, index.add(1));
            assertEquals(-1, index.add(2));
            assertEquals(1, index.add(3));
            assertEquals(1, index.add(4));
            assertEquals(1, index.indexOf(shared));
        }

        @Test
        public void chainedLayoutForInputsAboveTableCapacityKeepsSameContract() {
            // Above MAX_TABLE_CAPACITY the index uses bucket chaining instead of open addressing.
            // Tiny bucket counts force long chains and collisions in every bucket.
            assertEquals(1 << 30, AbstractMatrix.RowIdentityIndex.MAX_CHAINED_BUCKET_COUNT);
            assertTrue(AbstractMatrix.RowIdentityIndex.MAX_CHAINED_BUCKET_COUNT >= 2 * AbstractMatrix.RowIdentityIndex.MAX_TABLE_CAPACITY);

            final Random random = new Random(27);

            for (final int bucketCount : new int[] { 2, 4, 8, 1024 }) {
                for (int trial = 0; trial < 200; trial++) {
                    final int n = 1 + random.nextInt(300);
                    final Object[] rows = new Object[n];
                    final IdentityHashMap<Object, Integer> expected = new IdentityHashMap<>();

                    for (int i = 0; i < n; i++) {
                        rows[i] = i > 0 && random.nextInt(4) == 0 ? rows[random.nextInt(i)] : new int[] { i };
                    }

                    final AbstractMatrix.RowIdentityIndex index = new AbstractMatrix.RowIdentityIndex(rows, n, bucketCount);

                    for (int i = 0; i < n; i++) {
                        final Integer previous = expected.putIfAbsent(rows[i], i);
                        assertEquals(previous == null ? -1 : previous, index.add(i), "buckets " + bucketCount + ", trial " + trial + ", add " + i);
                    }

                    for (int i = 0; i < n; i++) {
                        assertEquals(expected.get(rows[i]), index.indexOf(rows[i]));
                    }

                    assertEquals(-1, index.indexOf(new int[] { 0 }), "an equal but distinct array is not found");
                    assertEquals(-1, index.indexOf(null));
                }
            }
        }

        @Test
        public void chainedLayoutIndexesNullAndPositionsAddedOutOfOrder() {
            final int[] shared = { 1 };
            final Object[] rows = { null, shared, new int[] { 2 }, shared, null, new int[0] };
            final AbstractMatrix.RowIdentityIndex index = new AbstractMatrix.RowIdentityIndex(rows, rows.length, 2);

            // copyFrom adds destination positions that need not start at 0.
            assertEquals(-1, index.add(5));
            assertEquals(-1, index.add(3));
            assertEquals(-1, index.add(2));
            assertEquals(3, index.add(1));
            assertEquals(-1, index.indexOf(null));
            assertEquals(-1, index.add(0));
            assertEquals(0, index.add(4));
            assertEquals(0, index.indexOf(null));
            assertEquals(5, index.indexOf(rows[5]));
        }

        @Test
        public void duplicateRowValidationAcrossSmallPairwiseAndHashIndexThresholdsAndIndexGuards() {
            for (final int rowCount : new int[] { 2, 3, 15, 16, 17, 18, 64 }) {
                final int[][] rows = new int[rowCount][];

                for (int i = 0; i < rowCount; i++) {
                    rows[i] = new int[] { i };
                }

                assertEquals(rowCount, IntMatrix.wrap(rows).rowCount());

                final int firstIndex = rowCount == 2 ? 0 : 1;
                final int[][] dup = rows.clone();
                dup[rowCount - 1] = dup[firstIndex];
                final IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(dup));
                assertEquals("Rows must have independent storage: row " + (rowCount - 1) + " is the same array as row " + firstIndex, ex.getMessage());
            }

            final Object[] sample = { new int[0], new int[0] };
            assertThrows(IllegalArgumentException.class, () -> new AbstractMatrix.RowIdentityIndex(sample, 2, -2));
            assertThrows(IllegalArgumentException.class, () -> new AbstractMatrix.RowIdentityIndex(sample, 2, 1));
            assertThrows(IllegalArgumentException.class, () -> new AbstractMatrix.RowIdentityIndex(sample, 2, 3));
            assertThrows(IllegalArgumentException.class, () -> new AbstractMatrix.RowIdentityIndex(sample, 2, 6));
            assertThrows(IllegalArgumentException.class, () -> new AbstractMatrix.RowIdentityIndex(null, 2, 0));
            assertThrows(IllegalArgumentException.class, () -> new AbstractMatrix.RowIdentityIndex(new Object[] { new int[0] }, 0, 0));
            assertThrows(IllegalArgumentException.class, () -> new AbstractMatrix.RowIdentityIndex(new Object[] { new int[0] }, -5, 2));
        }
    }

    @Nested
    class ContractsTests {

        private static Set<String> conversionMethodNames(final Class<?> type) {
            final Set<String> names = new TreeSet<>();

            for (final Method method : type.getDeclaredMethods()) {
                if (Modifier.isPublic(method.getModifiers()) && method.getParameterCount() == 0
                        && method.getName().matches("to(Boolean|Byte|Char|Short|Int|Long|Float|Double)Matrix")) {
                    names.add(method.getName());
                }
            }

            return names;
        }

        @Test
        public void indexErrorMessagesInterpolateValues() {
            final Matrix<Integer> matrix = Matrix.wrap(new Integer[][] { { 1, 2 }, { 3, 4 } });

            final IndexOutOfBoundsException ex = assertThrows(IndexOutOfBoundsException.class, () -> matrix.updateRow(5, value -> value));

            assertFalse(ex.getMessage().contains("{}"));
            assertTrue(ex.getMessage().contains("5"));
            assertTrue(ex.getMessage().contains("2"));
        }

        @Test
        public void mapValidatesTargetElementType() {
            final Matrix<String> matrix = Matrix.wrap(new String[][] { { "x" } });
            assertThrows(IllegalArgumentException.class, () -> matrix.map(v -> v, null));
        }

        @Test
        public void staticZipCounterpartsCoverOnlyByteIntLongDoubleAndMatrix() {
            final Set<Class<?>> zipOperandTypes = new HashSet<>();

            for (final Method method : Matrices.class.getMethods()) {
                if (!method.getName().startsWith("zip")) {
                    continue;
                }

                for (final java.lang.reflect.Type type : method.getGenericParameterTypes()) {
                    java.lang.reflect.Type operand = type;

                    if (type instanceof java.lang.reflect.ParameterizedType p && p.getRawType() == java.util.Collection.class) {
                        operand = p.getActualTypeArguments()[0];
                    }

                    if (operand instanceof java.lang.reflect.ParameterizedType p) {
                        operand = p.getRawType();
                    }

                    if (operand instanceof Class<?> cls && AbstractMatrix.class.isAssignableFrom(cls)) {
                        zipOperandTypes.add(cls);
                    }
                }
            }

            assertEquals(Set.of(ByteMatrix.class, IntMatrix.class, LongMatrix.class, DoubleMatrix.class, Matrix.class), zipOperandTypes);

            for (final Class<?> cls : List.of(BooleanMatrix.class, CharMatrix.class, ShortMatrix.class, FloatMatrix.class)) {
                assertTrue(Arrays.stream(cls.getMethods()).filter(m -> m.getName().equals("zipWith")).count() >= 2, cls.getSimpleName());
            }
        }

        @Test
        public void primitiveConversionTableMatchesClassJavadoc() throws Exception {
            assertEquals(Set.of("toIntMatrix"), conversionMethodNames(BooleanMatrix.class));
            assertEquals(Set.of("toIntMatrix", "toLongMatrix", "toFloatMatrix", "toDoubleMatrix"), conversionMethodNames(ByteMatrix.class));
            assertEquals(Set.of("toIntMatrix", "toLongMatrix", "toFloatMatrix", "toDoubleMatrix"), conversionMethodNames(CharMatrix.class));
            assertEquals(Set.of("toIntMatrix", "toLongMatrix", "toFloatMatrix", "toDoubleMatrix"), conversionMethodNames(ShortMatrix.class));
            assertEquals(Set.of("toLongMatrix", "toFloatMatrix", "toDoubleMatrix"), conversionMethodNames(IntMatrix.class));
            assertEquals(Set.of("toIntMatrix", "toFloatMatrix", "toDoubleMatrix"), conversionMethodNames(LongMatrix.class));
            assertEquals(Set.of("toIntMatrix", "toLongMatrix", "toDoubleMatrix"), conversionMethodNames(FloatMatrix.class));
            assertEquals(Set.of("toIntMatrix", "toLongMatrix", "toFloatMatrix"), conversionMethodNames(DoubleMatrix.class));
            assertEquals(Set.of(), conversionMethodNames(Matrix.class));

            final List<Class<?>> nonBoolean = List.of(ByteMatrix.class, CharMatrix.class, ShortMatrix.class, IntMatrix.class, LongMatrix.class,
                    FloatMatrix.class, DoubleMatrix.class);
            final List<Class<?>> provided = List.of(IntMatrix.class, LongMatrix.class, FloatMatrix.class, DoubleMatrix.class);
            final List<String> omitted = List.of("toByteMatrix", "toCharMatrix", "toShortMatrix", "toBooleanMatrix");

            for (final Class<?> source : nonBoolean) {
                for (final Class<?> target : provided) {
                    final String name = "to" + target.getSimpleName();

                    if (target == source) {
                        assertThrows(NoSuchMethodException.class, () -> source.getMethod(name), source.getSimpleName() + "." + name);
                    } else {
                        assertEquals(target, source.getMethod(name).getReturnType(), source.getSimpleName() + "." + name);
                    }
                }
            }

            assertEquals(IntMatrix.class, BooleanMatrix.class.getMethod("toIntMatrix").getReturnType(), "BooleanMatrix.toIntMatrix");

            for (final Class<?> source : List.of(BooleanMatrix.class, ByteMatrix.class, CharMatrix.class, ShortMatrix.class, IntMatrix.class, LongMatrix.class,
                    FloatMatrix.class, DoubleMatrix.class, Matrix.class)) {
                for (final Method method : source.getMethods()) {
                    assertFalse(omitted.contains(method.getName()), source.getSimpleName() + "." + method.getName());

                    if (source == BooleanMatrix.class && method.getName().matches("to[A-Z][a-z]+Matrix")) {
                        assertEquals("toIntMatrix", method.getName(), "BooleanMatrix." + method.getName());
                    }
                }
            }

            final IntMatrix indicators = BooleanMatrix.wrap(new boolean[][] { { true, false }, { false, true } }).toIntMatrix();
            assertArrayEquals(new int[][] { { 1, 0 }, { 0, 1 } }, indicators.unsafeBackingArray());

            // The provided conversions are plain Java casts, so narrowing ones may lose information.
            assertEquals(-1, LongMatrix.wrap(new long[][] { { Long.MAX_VALUE } }).toIntMatrix().get(0, 0));
            assertEquals(-2L, DoubleMatrix.wrap(new double[][] { { -2.9 } }).toLongMatrix().get(0, 0));

            // The documented route to an omitted target type.
            final ByteMatrix bytes = IntMatrix.wrap(new int[][] { { 1, 300 } }).boxed().mapToByte(Integer::byteValue);
            assertEquals(ByteMatrix.wrap(new byte[][] { { 1, 44 } }), bytes);
        }

        @Test
        public void factoryStorageOwnershipAcrossTypes() {
            final boolean[] z = new boolean[2];
            final byte[] y = new byte[2];
            final char[] ch = new char[2];
            final short[] s = new short[2];
            final int[] i = new int[2];
            final long[] l = new long[2];
            final float[] f = new float[2];
            final double[] d = new double[2];
            final String[] o = new String[2];

            assertThrows(IllegalArgumentException.class, () -> BooleanMatrix.wrap(z, z));
            assertThrows(IllegalArgumentException.class, () -> ByteMatrix.wrap(y, y));
            assertThrows(IllegalArgumentException.class, () -> CharMatrix.wrap(ch, ch));
            assertThrows(IllegalArgumentException.class, () -> ShortMatrix.wrap(s, s));
            assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(i, i));
            assertThrows(IllegalArgumentException.class, () -> LongMatrix.wrap(l, l));
            assertThrows(IllegalArgumentException.class, () -> FloatMatrix.wrap(f, f));
            assertThrows(IllegalArgumentException.class, () -> DoubleMatrix.wrap(d, d));
            assertThrows(IllegalArgumentException.class, () -> Matrix.wrap(String.class, o, o));

            assertEquals(2, BooleanMatrix.copyOf(z, z).rowCount());
            assertEquals(2, ByteMatrix.copyOf(y, y).rowCount());
            assertEquals(2, CharMatrix.copyOf(ch, ch).rowCount());
            assertEquals(2, ShortMatrix.copyOf(s, s).rowCount());
            assertEquals(2, IntMatrix.copyOf(i, i).rowCount());
            assertEquals(2, LongMatrix.copyOf(l, l).rowCount());
            assertEquals(2, FloatMatrix.copyOf(f, f).rowCount());
            assertEquals(2, DoubleMatrix.copyOf(d, d).rowCount());
            assertEquals(2, Matrix.copyOf(String.class, o, o).rowCount());

            assertSame(IntMatrix.empty(), IntMatrix.wrap(new int[0][]));
            assertSame(IntMatrix.empty(), IntMatrix.copyOf(new int[0][]));
            assertSame(CharMatrix.empty(), CharMatrix.wrap(new char[0][]));
            assertSame(BooleanMatrix.empty(), BooleanMatrix.copyOf(new boolean[0][]));

            final String[][] zeroRows = new String[0][];
            final Matrix<String> copied = Matrix.copyOf(String.class, zeroRows);
            assertNotSame(Matrix.empty(), copied);
            assertShape("Matrix.copyOf zero rows", copied, 0, 0);

            final String[][] source = { { "a" }, { "b" } };
            final Matrix<String> wrapped = Matrix.wrap(String.class, source);
            source[0][0] = "z";
            source[1] = new String[] { "q" };
            assertEquals("z", wrapped.get(0, 0)); // row storage shared
            assertEquals("b", wrapped.get(1, 0)); // outer array snapshotted

            final IntMatrix target = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });
            target.copyFrom(new int[][] { null, { 7, 8 } });
            assertEquals(IntMatrix.wrap(new int[][] { { 1, 2 }, { 7, 8 } }), target);
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        public void degenerateShapesPreservedAcrossAllNineTypes() throws Exception {
            for (final int[] shape : new int[][] { { 0, 3 }, { 3, 0 } }) {
                final int r = shape[0];
                final int c = shape[1];

                for (final AbstractMatrix m : allNineTypes(r, c)) {
                    final String ctx = m.getClass().getSimpleName() + " " + r + "x" + c;
                    assertShape(ctx, m, r, c);

                    final List<AbstractMatrix> results = new ArrayList<>();
                    results.add(m.transpose());
                    results.add(m.rotate90());
                    results.add(m.rotate270());
                    assertShape(ctx + " transpose", results.get(0), c, r);
                    assertShape(ctx + " rotate90", results.get(1), c, r);
                    assertShape(ctx + " rotate270", results.get(2), c, r);

                    final AbstractMatrix[] sameShape = { m.rotate180(), m.flipHorizontally(), m.flipVertically(), m.copy(), m.copyRows(0, r),
                            m.copyColumns(0, c), m.copyRegion(0, r, 0, c), m.resize(r, c), m.pad(0, 0, 0, 0), m.repeatElements(1, 1), m.repeatMatrix(1, 1),
                            m.reshape(r, c) };

                    for (final AbstractMatrix x : sameShape) {
                        assertShape(ctx, x, r, c);
                        results.add(x);
                    }

                    for (final AbstractMatrix x : results) {
                        assertNotSame(m, x, ctx + ": a non-0x0 result must be a separate matrix");
                    }

                    assertShape(ctx + " copyRows(0, 0)", m.copyRows(0, 0), 0, c);
                    assertShape(ctx + " copyColumns(0, 0)", m.copyColumns(0, 0), r, 0);
                    assertShape(ctx + " resize(2, 4)", m.resize(2, 4), 2, 4);
                    assertShape(ctx + " pad", m.pad(1, 2, 3, 4), r + 3, c + 7);
                    assertShape(ctx + " repeatElements", m.repeatElements(2, 3), 2 * r, 3 * c);
                    assertShape(ctx + " repeatMatrix", m.repeatMatrix(2, 3), 2 * r, 3 * c);
                    assertShape(ctx + " stackVertically", m.stackVertically(m), 2 * r, c);
                    assertShape(ctx + " stackHorizontally", m.stackHorizontally(m), r, 2 * c);
                    assertShape(ctx + " reshapeAndPad", m.reshapeAndPad(0, 2), 0, 2);
                    assertShape(ctx + " reshapeAndPadToColumnCount", m.reshapeAndPadToColumnCount(2), 0, 2);

                    assertEquals(r, ((Stream) m.rowStreams()).count(), ctx + " rowStreams");
                    assertEquals(c, ((Stream) m.columnStreams()).count(), ctx + " columnStreams");

                    // A zero-row matrix does not invoke the action; N x 0 invokes it once with an empty array.
                    final AtomicInteger calls = new AtomicInteger();
                    final int[] lastLength = { -1 };
                    m.mutateViaFlatArray(flat -> {
                        calls.incrementAndGet();
                        lastLength[0] = java.lang.reflect.Array.getLength(flat);
                    });
                    assertEquals(r == 0 ? 0 : 1, calls.get(), ctx + " mutateViaFlatArray calls");
                    if (r > 0) {
                        assertEquals(0, lastLength[0], ctx + " mutateViaFlatArray length");
                    }

                    // appendTo and println share one rendering: "[]" for zero rows, one "[]" per row for N x 0.
                    final StringBuilder sb = new StringBuilder();
                    m.appendTo(sb);
                    assertEquals(r == 0 ? "[]" : "[]\n[]\n[]", sb.toString(), ctx + " appendTo");
                    assertEquals(m.toMultilineString(), sb.toString(), ctx + " appendTo vs toMultilineString");
                }
            }
        }

        @Test
        public void adjacencyChecksRejectInvalidColumnIndices() {
            final IntMatrix matrix = IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } });

            assertThrows(IndexOutOfBoundsException.class, () -> matrix.valueAbove(0, 2));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.valueBelow(1, -1));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.valueLeft(0, 2));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.valueRight(1, -1));
        }

        @Test
        public void shouldTileMatrixMultiplyAvoidsSigned64BitOverflowOnHugeDimensions() {
            // Previously innerCount * resultColumnCount * elementBytes overflowed signed 64-bit long to a negative value.
            assertTrue(AbstractMatrix.shouldTileMatrixMultiply(2_000_000_000, 2_000_000_000, 2_000_000_000, 64, Long.BYTES, 256L * 1024));
            assertTrue(AbstractMatrix.shouldTileMatrixMultiply(64, 64, 512, 64, Long.BYTES, 256L * 1024));
            assertFalse(AbstractMatrix.shouldTileMatrixMultiply(64, 64, 511, 64, Long.BYTES, 256L * 1024));
            assertFalse(AbstractMatrix.shouldTileMatrixMultiply(63, 2_000_000_000, 2_000_000_000, 64, Long.BYTES, 256L * 1024));
            assertTrue(AbstractMatrix.shouldTileMatrixMultiply(64, 64, 64, 64, Long.BYTES, 0L));
        }

        @Test
        public void outerProductShortCircuitsOnZeroRightColumns() {
            final IntMatrix left3x1 = IntMatrix.wrap(new int[][] { { 1 }, { 0 }, { 2 } });
            final IntMatrix right1x0 = IntMatrix.empty().resize(1, 0);
            final IntMatrix outerEmpty = left3x1.matrixMultiply(right1x0);
            assertEquals(3, outerEmpty.rowCount());
            assertEquals(0, outerEmpty.columnCount());
        }
    }
}
