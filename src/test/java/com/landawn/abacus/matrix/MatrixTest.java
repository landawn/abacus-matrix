package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertAll;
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
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.Serializable;
import java.io.StringWriter;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.AbstractCollection;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.landawn.abacus.util.Dataset;
import com.landawn.abacus.util.N;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.u.Nullable;
import com.landawn.abacus.util.stream.IntStream;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

class MatrixTest extends MatrixTestSupport {

    static final class WideTree {
        public static void main(final String[] args) {
            final Object[][][] tree = new Object[500_000][2][3];
            final Matrix<Object> values = singleCellMatrix(tree);
            assertEquals(62 + Arrays.deepHashCode(tree), values.hashCode());
            // Distinct roots force deep equality without doubling the heap needed for the input.
            assertEquals(values, singleCellMatrix(tree.clone()));
        }
    }

    private static Matrix<Object> singleCellMatrix(final Object value) {
        return Matrix.wrap(Object.class, new Object[][] { { value } });
    }

    private static Class<?> arrayTypeWithDimensions(final Class<?> component, final int dimensions) {
        Class<?> type = component;

        for (int i = 0; i < dimensions; i++) {
            type = type.arrayType();
        }

        return type;
    }

    private static Integer[][] square3() {
        return new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } };
    }

    private static void assertExactRows(final Matrix<?> matrix) {
        final Class<?> rowType = matrix.elementType().arrayType();

        for (int i = 0; i < matrix.rowCount(); i++) {
            assertSame(rowType, matrix.rowView(i).getClass(), "row " + i);
        }
    }

    @SuppressWarnings("deprecation")
    private static void assertCountConsumes(final Stream<?> stream, final long expectedCount) {
        final Iterator<?> rawIterator = stream.iterator();
        assertTrue(rawIterator instanceof ObjIteratorEx);
        final ObjIteratorEx<?> iterator = (ObjIteratorEx<?>) rawIterator;
        assertEquals(expectedCount, iterator.count());
        assertFalse(iterator.hasNext());
        assertThrows(NoSuchElementException.class, iterator::next);
    }

    private static int[] toIntArray(final List<Integer> list) {
        final int[] a = new int[list.size()];

        for (int i = 0; i < list.size(); i++) {
            a[i] = list.get(i);
        }

        return a;
    }

    private static void assertTransformParity(final Supplier<IntMatrix> intTransform, final Supplier<Matrix<Integer>> genericTransform) {
        try {
            final IntMatrix intResult = intTransform.get();
            final Matrix<Integer> genericResult = genericTransform.get();
            assertMatrixEquals(intResult, genericResult);
        } catch (final IllegalArgumentException e) {
            try {
                genericTransform.get();
            } catch (final IllegalArgumentException expected) {
                return;
            }

            throw e;
        }
    }

    private static void assertMatrixEquals(final IntMatrix intMatrix, final Matrix<Integer> genericMatrix) {
        assertEquals(intMatrix.rowCount(), genericMatrix.rowCount());
        assertEquals(intMatrix.columnCount(), genericMatrix.columnCount());

        for (int i = 0; i < intMatrix.rowCount(); i++) {
            for (int j = 0; j < intMatrix.columnCount(); j++) {
                assertEquals(intMatrix.get(i, j), genericMatrix.get(i, j).intValue());
            }
        }
    }

    private static void assertShape(final AbstractMatrix<?, ?, ?, ?, ?> matrix, final int rows, final int columns) {
        assertEquals(rows, matrix.rowCount());
        assertEquals(columns, matrix.columnCount());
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

    @Nested
    class ConstructorTests {

        @Test
        @SuppressWarnings("deprecation")
        public void testConstructor_WithValidIntegerArray() {
            final Integer[][] data = { { 1, 2, 3 }, { 4, 5, 6 } };
            final Matrix<Integer> matrix = new Matrix<>(data);

            assertEquals(2, matrix.rowCount());
            assertEquals(3, matrix.columnCount());
            assertEquals(6, matrix.elementCount());
            assertEquals(1, matrix.get(0, 0));
            assertEquals(6, matrix.get(1, 2));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testConstructor_WithValidStringArray() {
            final String[][] arr = { { "A", "B" }, { "C", "D" } };
            final Matrix<String> m = new Matrix<>(arr);
            assertEquals(2, m.rowCount());
            assertEquals(2, m.columnCount());
            assertEquals("A", m.get(0, 0));
            assertEquals("D", m.get(1, 1));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testConstructor_WithBigDecimal() {
            final BigDecimal[][] arr = { { BigDecimal.ONE, BigDecimal.TEN }, { BigDecimal.ZERO, new BigDecimal("3.14") } };
            final Matrix<BigDecimal> m = new Matrix<>(arr);
            assertEquals(2, m.rowCount());
            assertEquals(2, m.columnCount());
            assertEquals(BigDecimal.ONE, m.get(0, 0));
            assertEquals(new BigDecimal("3.14"), m.get(1, 1));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testConstructor_WithSingleElement() {
            final Matrix<String> m = new Matrix<>(new String[][] { { "X" } });
            assertEquals(1, m.rowCount());
            assertEquals(1, m.columnCount());
            assertEquals("X", m.get(0, 0));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testConstructor_WithNullElements() {
            final Matrix<String> trailingNull = new Matrix<>(new String[][] { { "A", null }, { null, "D" } });
            assertEquals("A", trailingNull.get(0, 0));
            assertNull(trailingNull.get(0, 1));
            assertNull(trailingNull.get(1, 0));
            assertEquals("D", trailingNull.get(1, 1));

            final Matrix<String> leadingNull = new Matrix<>(new String[][] { { null, "B" }, { "C", null } });
            assertEquals(2, leadingNull.rowCount());
            assertEquals(2, leadingNull.columnCount());
            assertNull(leadingNull.get(0, 0));
            assertEquals("B", leadingNull.get(0, 1));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testConstructor_WithEmptyArray() {
            final Matrix<Integer> ints = new Matrix<>(new Integer[0][0]);
            assertEquals(0, ints.rowCount());
            assertEquals(0, ints.columnCount());
            assertEquals(0, ints.elementCount());
            assertTrue(ints.isEmpty());

            final Matrix<String> strings = new Matrix<>(new String[0][0]);
            assertEquals(0, strings.rowCount());
            assertEquals(0, strings.columnCount());
            assertTrue(strings.isEmpty());
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testConstructor_WithNullArray() {
            assertThrows(IllegalArgumentException.class, () -> new Matrix<>((String[][]) null));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testConstructor_WithNonRectangularArray() {
            final Integer[][] data = { { 1, 2 }, { 3, 4, 5 } };
            assertThrows(IllegalArgumentException.class, () -> new Matrix<>(data));
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        public void testTypedConstructorRejectsElementTypeTooDeepForMatrixStorage() {
            final Class tooDeep = arrayTypeWithDimensions(Object.class, 254);
            final IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> new Matrix(tooDeep, null));
            assertTrue(e.getMessage().contains("too many array dimensions"), e.getMessage());

            // 253 dimensions plus the two matrix dimensions is exactly the JVM limit of 255.
            final Class deepest = arrayTypeWithDimensions(Object.class, 253);
            final Matrix<?> matrix = new Matrix(deepest, (Object[][]) Array.newInstance(deepest, 2, 0));
            assertEquals(2, matrix.rowCount());
            assertEquals(0, matrix.columnCount());
            assertSame(deepest, matrix.elementType());
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        public void testNewResultIsTheOnlyNonPublicFactoryAndStillValidatesTheElementType() {
            for (final Constructor<?> constructor : Matrix.class.getDeclaredConstructors()) {
                final int modifiers = constructor.getModifiers();
                assertTrue(Modifier.isPublic(modifiers) || Modifier.isPrivate(modifiers), constructor.toString());
            }

            assertEquals("Element type java.lang.Integer is not storable in backing rows of type java.lang.String[]",
                    assertThrows(IllegalArgumentException.class, () -> Matrix.newResult(new String[0][], (Class) Integer.class, 0)).getMessage());
            assertEquals("Outer array row type java.lang.Object[] does not match element type java.lang.String",
                    assertThrows(IllegalArgumentException.class, () -> Matrix.newResult(new Object[][] { { "a" } }, (Class) String.class, 1)).getMessage());
            assertThrows(IllegalArgumentException.class, () -> Matrix.newResult(null, String.class, 0));
            assertThrows(IllegalArgumentException.class, () -> Matrix.newResult(new String[0][], String.class, -1));
            assertThrows(IllegalArgumentException.class, () -> Matrix.newResult(new Object[0][], (Class) void.class, 0));

            // int.class is normalized to Integer.class, matching Integer[] rows.
            final Matrix<Integer> normalized = Matrix.newResult(new Integer[][] { { 1 } }, int.class, 1);
            assertSame(Integer.class, normalized.elementType());
        }

        @Test
        public void testExactStorageValidationKeepsMessagesAndValidationOrder() {
            final IllegalArgumentException outerFailure = assertThrows(IllegalArgumentException.class,
                    () -> Matrix.wrap(Number.class, new Integer[][] { { 1 } }));
            assertEquals("Matrix outer array must have element type java.lang.Number or a supertype, but has java.lang.Integer. "
                    + "Use copyOf(Class, Object[][]) to widen covariant input", outerFailure.getMessage());

            final Number[][] covariantRows = { new Integer[] { 1 }, null };
            final IllegalArgumentException rowFailure = assertThrows(IllegalArgumentException.class, () -> Matrix.wrap(Number.class, covariantRows));
            assertEquals("Row 0 must have exact runtime type java.lang.Number[] but has java.lang.Integer[]. "
                    + "Use copyOf(Class, Object[][]) to canonicalize covariant rows", rowFailure.getMessage());
            assertEquals("Row 0 cannot be null",
                    assertThrows(IllegalArgumentException.class, () -> Matrix.wrap(Number.class, new Number[][] { null, new Integer[] { 1 } })).getMessage());

            final Matrix<Integer> normalized = Matrix.wrap(int.class, new Integer[][] { { 1 } });
            assertSame(Integer.class, normalized.elementType());
            final int[] element = { 1, 2 };
            final Matrix<int[]> arrays = Matrix.wrap(int[].class, new int[][][] { { element } });
            assertSame(int[].class, arrays.elementType());
            assertSame(element, arrays.get(0, 0));
        }

        @Test
        public void testExactStorageKeepsTheRowsItValidatedWhileTheCallerReplacesThem() throws InterruptedException {
            // A writer keeps swapping row 0 of the caller's outer array between an exact Object[] row and a covariant
            // String[] row. Every matrix built meanwhile must be rejected or hold the exact row: validating the caller's
            // array but storing a later snapshot of it let the String[] row in, so set(0, 0, 42) threw ArrayStoreException.
            final Object[] exactRow = { "e" };
            final Object[] covariantRow = new String[] { "c" };
            final Object[][] holder = { exactRow, new Object[] { "x" } };
            final AtomicBoolean running = new AtomicBoolean(true);
            final Thread writer = new Thread(() -> {
                for (int n = 0; running.get(); n++) {
                    holder[0] = (n & 1) == 0 ? covariantRow : exactRow;
                }
            });
            writer.setDaemon(true);
            writer.start();
            int built = 0;

            try {
                for (int i = 0; i < 200_000; i++) {
                    try {
                        final Matrix<Object> matrix = (i & 1) == 0 ? Matrix.wrap(Object.class, holder) : new Matrix<>(Object.class, holder);
                        assertSame(Object[].class, matrix.rowView(0).getClass());
                        built++;
                    } catch (final IllegalArgumentException covariantRowSeen) {
                        // The String[] row was the one read, and it was rejected.
                    }
                }
            } finally {
                running.set(false);
                writer.join();
            }

            assertTrue(built > 0);
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        public void newResultRejectsWiderOuterArray() {
            assertThrows(IllegalArgumentException.class, () -> Matrix.newResult(new Object[0][0], (Class) String.class, 0));
            assertThrows(IllegalArgumentException.class, () -> Matrix.newResult(new Object[][] { { "a" } }, (Class) String.class, 1));
        }

        @Test
        public void classFactoriesValidateNullRaggedAndDuplicateRowsAboveSmallScanLimitInOrder() {
            final int rows = AbstractMatrix.SMALL_ROW_IDENTITY_SCAN_LIMIT + 4;
            final Supplier<Integer[][]> distinct = () -> {
                final Integer[][] d = new Integer[rows][];

                for (int i = 0; i < rows; i++) {
                    d[i] = new Integer[] { i, i };
                }

                return d;
            };

            final Integer[][] duplicate = distinct.get();
            duplicate[rows - 2] = duplicate[3];
            final String duplicateMessage = "Rows must have independent storage: row " + (rows - 2) + " is the same array as row 3";
            assertEquals(duplicateMessage, assertThrows(IllegalArgumentException.class, () -> Matrix.wrap(Integer.class, duplicate)).getMessage());
            assertEquals(duplicateMessage, assertThrows(IllegalArgumentException.class, () -> new Matrix<>(Integer.class, duplicate)).getMessage());

            // Rectangularity is checked before duplicates, and null rows before both.
            final Integer[][] raggedAndDuplicate = duplicate.clone();
            raggedAndDuplicate[rows - 3] = new Integer[] { 1 };
            assertEquals("Matrix must be rectangular: expected 2 columns per row, but row " + (rows - 3) + " has 1 columns",
                    assertThrows(IllegalArgumentException.class, () -> Matrix.wrap(Integer.class, raggedAndDuplicate)).getMessage());

            final Integer[][] nullRaggedAndDuplicate = raggedAndDuplicate.clone();
            nullRaggedAndDuplicate[5] = null;
            assertEquals("Row 5 cannot be null",
                    assertThrows(IllegalArgumentException.class, () -> Matrix.wrap(Integer.class, nullRaggedAndDuplicate)).getMessage());

            // Distinct rows above the limit are accepted and wrapped without copying.
            final Integer[][] ok = distinct.get();
            assertSame(ok[rows - 1], Matrix.wrap(Integer.class, ok).unsafeBackingArray()[rows - 1]);
        }

        @Test
        @SuppressWarnings({ "unchecked", "rawtypes" })
        public void overDeepElementTypesAndSinglePassRowValidationOrder() {
            final Class dims254 = Array.newInstance(Integer.class, new int[254]).getClass();
            assertThrows(IllegalArgumentException.class, () -> Matrix.empty(dims254));
            assertThrows(IllegalArgumentException.class, () -> Matrix.ofMainDiagonal(dims254, new Object[] { "x" }));
            assertThrows(IllegalArgumentException.class, () -> Matrix.ofAntiDiagonal(dims254, new Object[] { "x" }));
            // normalizeElementType rejects >253-D elementType before checking null diagonals.
            final IllegalArgumentException overDeepDiag = assertThrows(IllegalArgumentException.class, () -> Matrix.ofDiagonals(dims254, null, null));
            assertTrue(overDeepDiag.getMessage().contains("255"), overDeepDiag.getMessage());
            assertThrows(IllegalArgumentException.class, () -> Matrix.wrap(dims254, new Object[0][0]));
            assertThrows(IllegalArgumentException.class, () -> Matrix.copyOf(dims254, new Object[0][0]));

            // Single-pass row validation reports row 1 rectangularity failure before row 2 type mismatch.
            final Object[][] rows = { new String[] { "a", "b" }, new String[] { "short" }, new Integer[] { 1, 2 } };
            final IllegalArgumentException rowOrderEx = assertThrows(IllegalArgumentException.class, () -> Matrix.wrap((Class) String.class, rows));
            assertTrue(rowOrderEx.getMessage().contains("row 1"), rowOrderEx.getMessage());
        }
    }

    @Nested
    class EmptyTests {

        @Test
        public void testEmpty() {
            final Matrix<String> empty = Matrix.empty(String.class);
            assertTrue(empty.isEmpty());
            assertEquals(0, empty.rowCount());
            assertEquals(0, empty.columnCount());
            assertEquals(String.class, empty.elementType());
            assertEquals(Object.class, Matrix.empty().elementType());
        }

        @Test
        public void testEmptyWithClassToken_SharedInstanceOnlyForObjectZeroColumns() {
            assertSame(Matrix.empty(), Matrix.empty(Object.class));
            assertSame(Matrix.empty(), Matrix.empty(Object.class, 0));

            final Matrix<Object> objectZeroByTwo = Matrix.empty(Object.class, 2);
            assertNotSame(Matrix.empty(), objectZeroByTwo);
            assertEquals(2, objectZeroByTwo.columnCount());

            final Matrix<String> strings = Matrix.empty(String.class);
            assertNotSame(Matrix.empty(), strings);
            assertNotSame(strings, Matrix.empty(String.class));
            assertEquals(String.class, strings.elementType());
        }

        @Test
        public void testEmpty_RejectsNegativeLogicalWidth() {
            assertThrows(IllegalArgumentException.class, () -> Matrix.empty(String.class, -1));
        }

        @Test
        public void testEmptyColumnAndDiagonalCopiesHaveIndependentArrayIdentities() {
            final Matrix<String> noRows = Matrix.empty(String.class, 3);
            final Matrix<String> noColumns = Matrix.copyOf(String.class, new String[3][0]);

            assertAll(() -> assertNotSame(noRows.columnCopy(1), noRows.columnCopy(1), "columnCopy must return a new empty array"),
                    () -> assertNotSame(noRows.mainDiagonalCopy(), noRows.mainDiagonalCopy(), "mainDiagonalCopy must return a new empty array"),
                    () -> assertNotSame(noRows.antiDiagonalCopy(), noRows.antiDiagonalCopy(), "antiDiagonalCopy must return a new empty array"),
                    () -> assertNotSame(noColumns.mainDiagonalCopy(), noColumns.mainDiagonalCopy(), "Nx0 main-diagonal copies must be distinct"),
                    () -> assertNotSame(noColumns.antiDiagonalCopy(), noColumns.antiDiagonalCopy(), "Nx0 anti-diagonal copies must be distinct"));

            for (final String[] copy : List.of(noRows.columnCopy(1), noRows.mainDiagonalCopy(), noRows.antiDiagonalCopy(), noColumns.mainDiagonalCopy(),
                    noColumns.antiDiagonalCopy())) {
                assertEquals(0, copy.length);
                assertEquals(String[].class, copy.getClass());
            }

            final Matrix<Object> objectElements = Matrix.empty(Object.class, 1);
            final Matrix<String[]> arrayElements = Matrix.empty(String[].class, 1);
            assertEquals(Object[].class, objectElements.columnCopy(0).getClass());
            assertNotSame(objectElements.columnCopy(0), objectElements.columnCopy(0));
            assertEquals(0, arrayElements.columnCopy(0).length);
            assertEquals(String[][].class, arrayElements.columnCopy(0).getClass());
            assertNotSame(arrayElements.columnCopy(0), arrayElements.columnCopy(0));
        }

        @Test
        public void testEmptyStreamRangesValidateIndexesAndPreserveLogicalRowColumnStreams() {
            final Matrix<String> matrix = Matrix.wrap(String.class, new String[2][3]);
            assertEquals(0, matrix.rowMajorStream(1, 1).count());
            assertEquals(0, matrix.columnMajorStream(2, 2).count());
            assertEquals(0, matrix.rowStreams(1, 1).count());
            assertEquals(0, matrix.columnStreams(2, 2).count());
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.rowMajorStream(-1, -1));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.columnMajorStream(4, 4));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.rowStreams(3, 3));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.columnStreams(-1, -1));

            final Matrix<String> noColumns = Matrix.wrap(String.class, new String[3][0]);
            final Matrix<String> noRows = Matrix.empty(String.class, 3);
            assertEquals(0, noColumns.mainDiagonalStream().count());
            assertEquals(0, noRows.mainDiagonalStream().count());
            final List<Stream<String>> rowStreams = noColumns.rowStreams().toList();
            final List<Stream<String>> columnStreams = noRows.columnStreams().toList();
            assertEquals(3, rowStreams.size());
            assertEquals(3, columnStreams.size());
            for (final Stream<String> stream : rowStreams) {
                assertEquals(0, stream.count());
            }
            for (final Stream<String> stream : columnStreams) {
                assertEquals(0, stream.count());
            }
        }

        @Test
        public void testTypedEmptyPreservesZeroByNShapeAcrossResults() {
            final Matrix<String> empty = Matrix.empty(String.class, 3);

            assertEquals(0, empty.rowCount());
            assertEquals(3, empty.columnCount());
            assertEquals(String.class, empty.elementType());
            assertEquals(3, empty.copy().columnCount());
            assertEquals(2, empty.copyRegion(0, 0, 1, 3).columnCount());
            assertEquals(3, empty.map(String::toUpperCase).columnCount());
            assertEquals(3, empty.mapToBoolean(value -> true).columnCount());
            assertEquals(3, empty.mapToByte(value -> (byte) 1).columnCount());
            assertEquals(3, empty.mapToChar(value -> 'x').columnCount());
            assertEquals(3, empty.mapToShort(value -> (short) 1).columnCount());
            assertEquals(3, empty.mapToInt(String::length).columnCount());
            assertEquals(3, empty.mapToLong(String::length).columnCount());
            assertEquals(3, empty.mapToFloat(value -> 1f).columnCount());
            assertEquals(3, empty.mapToDouble(value -> 1d).columnCount());
            assertEquals(3, empty.flipHorizontally().columnCount());
            assertEquals(3, empty.flipVertically().columnCount());
            assertEquals(3, empty.rotate180().columnCount());
            assertEquals(6, empty.repeatMatrix(2, 2).columnCount());
            assertEquals(6, empty.stackHorizontally(Matrix.empty(String.class, 3), String.class).columnCount());
            assertEquals(3, empty.zipWith(Matrix.empty(String.class, 3), (left, right) -> left).columnCount());

            final Matrix<String> transposed = empty.transpose();
            assertEquals(3, transposed.rowCount());
            assertEquals(0, transposed.columnCount());
            assertEquals(3, empty.columnStreams().count());

            final Matrix<String> roundTrip = transposed.transpose();
            assertEquals(0, roundTrip.rowCount());
            assertEquals(3, roundTrip.columnCount());
        }

        @Test
        public void zeroRowArrayWrapsAsZeroByZeroWhileEmptyWithColumnCountKeepsIt() {
            final String[][] zeroRows = Matrices.newMatrixArray(0, 3, String.class);

            final Matrix<String> wrapped = Matrix.wrap(String.class, zeroRows);
            assertEquals(0, wrapped.rowCount());
            assertEquals(0, wrapped.columnCount());

            final Matrix<String> zeroByThree = Matrix.empty(String.class, 3);
            assertEquals(0, zeroByThree.rowCount());
            assertEquals(3, zeroByThree.columnCount());
            assertEquals(String.class, zeroByThree.elementType());
            assertEquals(3, zeroByThree.columnStreams().count());
        }
    }

    @Nested
    class WrapTests {

        @Test
        public void testWrappingSnapshotsOuterArrayButKeepsRowsLive() {
            final Integer[] first = { 1, 2 };
            final Integer[] second = { 3, 4 };
            final Integer[][] source = { first, second };
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, source);

            source[0] = new Integer[] { 9, 9 };
            assertEquals(1, matrix.get(0, 0));

            final Integer[][] snapshot = matrix.unsafeBackingArray();
            snapshot[1] = new Integer[] { 8, 8 };
            assertEquals(3, matrix.get(1, 0));

            first[0] = 7;
            assertEquals(7, matrix.get(0, 0));
            snapshot[0][1] = 6;
            assertEquals(6, matrix.get(0, 1));
        }

        @Test
        public void testTypedWrapSnapshotsTheOuterArrayAndSharesRows() {
            final String[] first = { "a", "b" };
            final String[] second = { "c", "d" };
            final String[][] data = { first, second };
            final Matrix<String> matrix = Matrix.wrap(String.class, data);

            assertSame(first, matrix.rowView(0));
            data[0] = new String[] { "x", "y" };
            assertEquals("a", matrix.get(0, 0));
            first[1] = "z";
            assertEquals("z", matrix.get(0, 1));

            // A generic-varargs Object[][] holder of exact String[] rows is re-homed into String[][] storage.
            final Object[][] erasedHolder = { first, second };
            @SuppressWarnings({ "unchecked", "rawtypes" })
            final Matrix<String> rehomed = Matrix.wrap((Class) String.class, erasedHolder);
            assertSame(first, rehomed.rowView(0));
            assertExactRows(rehomed);

            final Matrix<String> noRows = Matrix.wrap(String.class);
            assertEquals(0, noRows.rowCount());
            assertEquals(0, noRows.columnCount());
            assertSame(String.class, noRows.elementType());
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        public void testWrapWithElementType_AcceptsTheErasedHolderOfAGenericVarargsCall() {
            // Called from generic code, wrap(Class, T[]...) receives an Object[][] holder even though both rows are exactly String[].
            final String[] first = { "a", "b" };
            final String[] second = { "c", "d" };
            final Matrix<String> matrix = wrapTwoRowsGenerically(String.class, first, second);

            assertSame(String.class, matrix.elementType());
            assertEquals("c", matrix.get(1, 0));
            first[0] = "x";
            assertEquals("x", matrix.get(0, 0));
            matrix.set(0, 1, "y");
            assertEquals("y", first[1]);
            assertEquals(Matrix.wrap(String.class, new String[][] { { "x", "c" }, { "y", "d" } }), matrix.transpose());

            final Matrix<String> noRows = wrapNoRowsGenerically(String.class);
            assertEquals(0, noRows.rowCount());
            assertSame(String.class, noRows.elementType());

            // The rows themselves must still be exact.
            assertEquals(
                    "Row 0 must have exact runtime type java.lang.Number[] but has java.lang.Integer[]. "
                            + "Use copyOf(Class, Object[][]) to canonicalize covariant rows",
                    assertThrows(IllegalArgumentException.class, () -> wrapTwoRowsGenerically(Number.class, new Integer[] { 1 }, new Number[] { 2 }))
                            .getMessage());
            assertEquals("Row 1 cannot be null",
                    assertThrows(IllegalArgumentException.class, () -> wrapTwoRowsGenerically(String.class, first, null)).getMessage());
            assertThrows(IllegalArgumentException.class, () -> wrapTwoRowsGenerically(String.class, first, first));

            // The non-varargs constructor keeps requiring an exactly typed outer array.
            assertEquals(
                    "Matrix outer array must have exact element type java.lang.String but has java.lang.Object. "
                            + "Use copyOf(Class, Object[][]) to widen covariant input",
                    assertThrows(IllegalArgumentException.class, () -> new Matrix(String.class, new Object[][] { second })).getMessage());
        }

        private static <X> Matrix<X> wrapTwoRowsGenerically(final Class<X> elementType, final X[] first, final X[] second) {
            return Matrix.wrap(elementType, first, second);
        }

        private static <X> Matrix<X> wrapNoRowsGenerically(final Class<X> elementType) {
            return Matrix.wrap(elementType);
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testRuntimeTypedVarargsFactoriesAreNotSafeVarargs() throws NoSuchMethodException {
            // Both factories take the element type from the varargs array's runtime type, so a generic caller's erased
            // Object[][] gives a Matrix<String> whose returned T[] arrays are Object[]; the compiler must keep warning there.
            assertFalse(Matrix.class.getMethod("wrap", Object[][].class).isAnnotationPresent(SafeVarargs.class));
            assertFalse(Matrix.class.getMethod("copyOf", Object[][].class).isAnnotationPresent(SafeVarargs.class));
            assertSame(Object.class, wrapGenericallyWithoutElementType(new String[] { "a" }).elementType());

            // The explicit-type overloads re-home or copy into exactly typed storage, so they stay @SafeVarargs.
            assertTrue(Matrix.class.getMethod("wrap", Class.class, Object[][].class).isAnnotationPresent(SafeVarargs.class));
            assertTrue(Matrix.class.getMethod("copyOf", Class.class, Object[][].class).isAnnotationPresent(SafeVarargs.class));
        }

        @SuppressWarnings({ "deprecation", "unchecked" })
        private static <X> Matrix<X> wrapGenericallyWithoutElementType(final X[] row) {
            return Matrix.wrap(row);
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testWrap() {
            final Integer[][] data = { { 1, 2 }, { 3, 4 } };
            final Matrix<Integer> matrix = Matrix.wrap(data);

            assertEquals(2, matrix.rowCount());
            assertEquals(2, matrix.columnCount());
            assertEquals(1, matrix.get(0, 0));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testWrapVarargs() {
            final Matrix<String> matrix = Matrix.wrap(new String[] { "a", "b" }, new String[] { "c", "d" });

            assertEquals(2, matrix.rowCount());
            assertEquals(2, matrix.columnCount());
            assertEquals("a", matrix.get(0, 0));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testWrap_WithVarargsIntegers() {
            final Matrix<Integer> m = Matrix.wrap(new Integer[] { 1, 2, 3 }, new Integer[] { 4, 5, 6 });
            assertEquals(2, m.rowCount());
            assertEquals(3, m.columnCount());
            assertEquals(Integer.valueOf(1), m.get(0, 0));
            assertEquals(Integer.valueOf(6), m.get(1, 2));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testMatrixWrapGet() {
            final Matrix<Integer> matrix = Matrix.wrap(new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertEquals(2, matrix.rowCount());
            assertEquals(3, matrix.columnCount());
            assertEquals(Integer.valueOf(1), matrix.get(0, 0));
            assertEquals(Integer.valueOf(6), matrix.get(1, 2));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testWrap_WithValidStringArray() {
            final String[][] arr = { { "A", "B" }, { "C", "D" } };
            final Matrix<String> m = Matrix.wrap(arr);
            assertEquals(2, m.rowCount());
            assertEquals(2, m.columnCount());
            assertEquals("A", m.get(0, 0));
            assertEquals("C", m.get(1, 0));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testWrap_WithValidDoubleArray() {
            final Double[][] arr = { { 1.5, 2.5 }, { 3.5, 4.5 } };
            final Matrix<Double> m = Matrix.wrap(arr);
            assertEquals(2, m.rowCount());
            assertEquals(2, m.columnCount());
            assertEquals(1.5, m.get(0, 0));
            assertEquals(4.5, m.get(1, 1));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testLargeMatrix() {
            final Integer[][] data = new Integer[100][100];
            for (int i = 0; i < 100; i++) {
                for (int j = 0; j < 100; j++) {
                    data[i][j] = i * 100 + j;
                }
            }
            final Matrix<Integer> m = Matrix.wrap(data);

            assertEquals(100, m.rowCount());
            assertEquals(100, m.columnCount());
            assertEquals(Integer.valueOf(9999), m.get(99, 99));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testGenericTypeWithCustomObject() {
            class CustomObject {
                final String value;

                CustomObject(final String value) {
                    this.value = value;
                }

                @Override
                public String toString() {
                    return value;
                }
            }

            final CustomObject[][] data = { { new CustomObject("A"), new CustomObject("B") }, { new CustomObject("C"), new CustomObject("D") } };
            final Matrix<CustomObject> m = Matrix.wrap(data);

            assertEquals("A", m.get(0, 0).value);
            assertEquals("D", m.get(1, 1).value);
        }

        @Test
        @SuppressWarnings({ "deprecation", "unchecked" })
        public void testGenericTypeWithList() {
            final List<String> list1 = Arrays.asList("a", "b");
            final List<String> list2 = Arrays.asList("c", "d");
            final List<String> list3 = Arrays.asList("e", "f");
            final List<String> list4 = Arrays.asList("g", "h");

            final Matrix<List<String>> m = Matrix.wrap(new List[] { list1, list2 }, new List[] { list3, list4 });

            assertEquals(list1, m.get(0, 0));
            assertEquals(list4, m.get(1, 1));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testWrap_WithNullAndEmptyArray() {
            final Matrix<String> m = Matrix.wrap(new String[][] {});
            assertTrue(m.isEmpty());

            assertThrows(IllegalArgumentException.class, () -> Matrix.wrap((String[][]) null));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testWrap_WithSingleRow() {
            final Matrix<String> m = Matrix.wrap(new String[][] { { "one", "two", "three" } });
            assertEquals(1, m.rowCount());
            assertEquals(3, m.columnCount());
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testWrap_WithSingleColumn() {
            final Matrix<String> m = Matrix.wrap(new String[][] { { "a" }, { "b" }, { "c" } });
            assertEquals(3, m.rowCount());
            assertEquals(1, m.columnCount());
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testWrapRejectsAliasedLogicalRows() {
            final Integer[] sharedRow = { 1, 2 };
            assertThrows(IllegalArgumentException.class, () -> Matrix.wrap(Integer.class, sharedRow, sharedRow));
            assertThrows(IllegalArgumentException.class, () -> new Matrix<>(new Integer[][] { sharedRow, sharedRow }));
        }
    }

    @Nested
    class CopyOfTests {

        @Test
        @SuppressWarnings("deprecation")
        public void testCopyOf() {
            final String[][] arr = { { "a", "b" }, { "c", "d" } };
            final Matrix<String> m = Matrix.copyOf(arr);
            assertEquals(2, m.rowCount());
            assertEquals(2, m.columnCount());
            assertEquals("a", m.get(0, 0));
            assertEquals("d", m.get(1, 1));

            // Mutating the source array must not affect the copy
            arr[0][0] = "x";
            assertEquals("a", m.get(0, 0));

            // Mutating the copy must not affect the source array
            m.set(1, 1, "z");
            assertEquals("d", arr[1][1]);

            // A zero-row input is copied too, including its outer array and runtime type.
            final Integer[][] emptySource = new Integer[0][0];
            final Matrix<Integer> emptyCopy = Matrix.copyOf(emptySource);
            assertTrue(emptyCopy.isEmpty());
            assertNotSame(emptySource, emptyCopy.unsafeBackingArray());
            assertEquals(Integer[][].class, emptyCopy.unsafeBackingArray().getClass());
            assertEquals(Integer.class, emptyCopy.elementType());

            // null -> IllegalArgumentException (consistent with Matrix.wrap(null))
            assertThrows(IllegalArgumentException.class, () -> Matrix.copyOf((String[][]) null));

            // non-rectangular -> IllegalArgumentException
            assertThrows(IllegalArgumentException.class, () -> Matrix.copyOf(new String[] { "a" }, new String[] { "b", "c" }));
        }

        @Test
        public void testCopyOfDetachesAliasedSourceRows() {
            final Integer[] sharedRow = { 1, 2 };
            final Matrix<Integer> m = Matrix.copyOf(Integer.class, sharedRow, sharedRow);
            final int[] calls = { 0 };

            m.updateAll(value -> {
                calls[0]++;
                return value + 10;
            });

            assertEquals(4, calls[0]);
            assertEquals(List.of(11, 12, 11, 12), m.flatten());
            assertArrayEquals(new Integer[] { 1, 2 }, sharedRow);
        }

        @Test
        public void testCopyOf_ExplicitTypeRejectsNullFirstRow() {
            assertThrows(IllegalArgumentException.class, () -> Matrix.copyOf(String.class, new String[][] { null }));
        }
    }

    @Nested
    class OfMainDiagonalTests {

        @Test
        @SuppressWarnings("deprecation")
        public void testOfMainDiagonal_CreatesMainDiagonal() {
            final String[] diag = { "A", "B", "C" };
            final Matrix<String> m = Matrix.ofMainDiagonal(diag);
            assertEquals(3, m.rowCount());
            assertEquals(3, m.columnCount());
            assertEquals("A", m.get(0, 0));
            assertEquals("B", m.get(1, 1));
            assertEquals("C", m.get(2, 2));
            assertNull(m.get(0, 1));
            assertNull(m.get(1, 0));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testOfMainDiagonal_Integers() {
            final Integer[] diagonal = { 1, 2, 3 };
            final Matrix<Integer> matrix = Matrix.ofMainDiagonal(diagonal);

            assertEquals(3, matrix.rowCount());
            assertEquals(3, matrix.columnCount());
            assertEquals(1, matrix.get(0, 0));
            assertEquals(2, matrix.get(1, 1));
            assertEquals(3, matrix.get(2, 2));
            assertNull(matrix.get(0, 1));
            assertNull(matrix.get(1, 0));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testOfMainDiagonal_EmptyArray() {
            final Matrix<String> m = Matrix.ofMainDiagonal(new String[0]);
            assertEquals(0, m.rowCount());
            assertEquals(0, m.columnCount());
        }

        @Test
        public void testDiagonalTypeIsFullyValidatedBeforeTheLaterArrayArgument() {
            assertEquals("Element type cannot be void.class",
                    assertThrows(IllegalArgumentException.class, () -> Matrix.ofMainDiagonal(void.class, null)).getMessage());
            assertEquals("Element type cannot be void.class",
                    assertThrows(IllegalArgumentException.class, () -> Matrix.ofAntiDiagonal(void.class, null)).getMessage());
        }
    }

    @Nested
    class OfAntiDiagonalTests {

        @Test
        @SuppressWarnings("deprecation")
        public void testOfAntiDiagonal_Integers() {
            final Integer[] diagonal = { 1, 2, 3 };
            final Matrix<Integer> matrix = Matrix.ofAntiDiagonal(diagonal);

            assertEquals(3, matrix.rowCount());
            assertEquals(3, matrix.columnCount());
            assertEquals(1, matrix.get(0, 2));
            assertEquals(2, matrix.get(1, 1));
            assertEquals(3, matrix.get(2, 0));
            assertNull(matrix.get(0, 0));
            assertNull(matrix.get(2, 2));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testOfAntiDiagonal_EmptyArray() {
            final Matrix<String> m = Matrix.ofAntiDiagonal(new String[0]);
            assertEquals(0, m.rowCount());
            assertEquals(0, m.columnCount());
        }
    }

    @Nested
    class OfDiagonalsTests {

        @Test
        @SuppressWarnings("deprecation")
        public void testOfDiagonalsPreservesRuntimeDimensionForArrayValuedElements() {
            final Object[][] mainDiagonal = new String[][] { { "main-0" }, { "main-1" } };
            final Object[][] antiDiagonal = new Integer[][] { { 10 }, { 20 } };

            final Matrix<Object[]> matrix = Matrix.ofDiagonals(mainDiagonal, antiDiagonal);

            final Object[][] firstRow = matrix.rowCopy(0);
            final Object[][] secondRow = matrix.rowCopy(1);
            assertArrayEquals(new Object[] { "main-0" }, firstRow[0]);
            assertArrayEquals(new Object[] { 10 }, firstRow[1]);
            assertArrayEquals(new Object[] { 20 }, secondRow[0]);
            assertArrayEquals(new Object[] { "main-1" }, secondRow[1]);
            assertTrue(matrix.elementType().isArray());
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testOfDiagonals_BothDiagonalsIntegers() {
            final Integer[] mainDiag = { 1, 2, 3 };
            final Integer[] antiDiag = { 7, 8, 9 };
            final Matrix<Integer> matrix = Matrix.ofDiagonals(mainDiag, antiDiag);

            assertEquals(3, matrix.rowCount());
            assertEquals(3, matrix.columnCount());
            assertEquals(1, matrix.get(0, 0));
            assertEquals(2, matrix.get(1, 1));
            assertEquals(3, matrix.get(2, 2));
            assertEquals(7, matrix.get(0, 2));
            assertEquals(9, matrix.get(2, 0));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testOfDiagonals_MainDiagonalWinsAtSharedCenter() {
            final Matrix<Integer> matrix = Matrix.ofDiagonals(new Integer[] { 1, 2, 3 }, new Integer[] { 7, 8, 9 });
            // At the shared center, the main diagonal wins; other cells remain null.
            assertEquals(Matrix.wrap(new Integer[][] { { 1, null, 7 }, { null, 2, null }, { 9, null, 3 } }), matrix);
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testOfDiagonals_BothDiagonalsStrings() {
            final Matrix<String> odd = Matrix.ofDiagonals(new String[] { "A", "B", "C" }, new String[] { "X", "Y", "Z" });
            assertEquals(3, odd.rowCount());
            assertEquals(3, odd.columnCount());
            assertEquals("A", odd.get(0, 0));
            assertEquals("B", odd.get(1, 1));
            assertEquals("C", odd.get(2, 2));
            assertEquals("X", odd.get(0, 2));
            assertEquals("Z", odd.get(2, 0));

            final Matrix<String> even = Matrix.ofDiagonals(new String[] { "A", "B" }, new String[] { "X", "Y" });
            assertEquals(2, even.rowCount());
            assertEquals(2, even.columnCount());
            assertEquals("A", even.get(0, 0));
            assertEquals("B", even.get(1, 1));
            assertEquals("X", even.get(0, 1));
            assertEquals("Y", even.get(1, 0));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testOfDiagonals_OnlyMainDiagonal() {
            final Matrix<String> m = Matrix.ofDiagonals(new String[] { "A", "B", "C" }, null);
            assertEquals(3, m.rowCount());
            assertEquals(3, m.columnCount());
            assertEquals("A", m.get(0, 0));
            assertEquals("B", m.get(1, 1));
            assertEquals("C", m.get(2, 2));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testOfDiagonals_OnlyAntiDiagonal() {
            final Matrix<String> m = Matrix.ofDiagonals(null, new String[] { "X", "Y", "Z" });
            assertEquals(3, m.rowCount());
            assertEquals(3, m.columnCount());
            assertEquals("X", m.get(0, 2));
            assertEquals("Y", m.get(1, 1));
            assertEquals("Z", m.get(2, 0));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testOfDiagonals_IncompatibleRuntimeTypes() {
            final Number[] mainDiag = new Integer[] { 1, 2 };
            final Number[] antiDiag = new Double[] { 3.0, 4.0 };

            final Matrix<Number> matrix = Matrix.ofDiagonals(mainDiag, antiDiag);
            assertEquals(Number.class, matrix.elementType());
            assertEquals(1, matrix.get(0, 0));
            assertEquals(2, matrix.get(1, 1));
            assertEquals(3.0d, matrix.get(0, 1).doubleValue());
            assertEquals(4.0d, matrix.get(1, 0).doubleValue());
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testOfDiagonals_EmptyMainDiagonalWithDifferentRuntimeType() {
            final Number[] mainDiag = new Integer[0];
            final Number[] antiDiag = new Double[] { 1.5, 2.5 };

            final Matrix<Number> matrix = Matrix.ofDiagonals(mainDiag, antiDiag);

            assertEquals(2, matrix.rowCount());
            assertEquals(2, matrix.columnCount());
            assertEquals(1.5d, matrix.get(0, 1).doubleValue());
            assertEquals(2.5d, matrix.get(1, 0).doubleValue());
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testOfDiagonals_EmptyAndNullSides() {
            assertTrue(Matrix.ofDiagonals(new String[] {}, new String[] {}).isEmpty());
            assertTrue(Matrix.ofDiagonals(new String[] {}, null).isEmpty());
            assertTrue(Matrix.ofDiagonals(null, new String[] {}).isEmpty());
            assertThrows(IllegalArgumentException.class, () -> Matrix.ofDiagonals(null, null));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testOfDiagonals_DifferentLengths() {
            assertThrows(IllegalArgumentException.class, () -> Matrix.ofDiagonals(new Integer[] { 1, 2, 3 }, new Integer[] { 7, 8 }));
            assertThrows(IllegalArgumentException.class, () -> Matrix.ofDiagonals(new String[] { "A", "B" }, new String[] { "X", "Y", "Z" }));
        }

        @Test
        public void testOfDiagonals_ExplicitTypeValidatesBothSources() {
            assertThrows(IllegalArgumentException.class, () -> Matrix.ofDiagonals(String.class, null, null));
            assertThrows(IllegalArgumentException.class, () -> Matrix.ofDiagonals(String.class, new String[] { "a" }, new String[] { "b", "c" }));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testDeprecatedOfDiagonalsInfersTheCommonTypeAndLetsTheMainDiagonalWin() {
            final Matrix<Number> mixed = Matrix.ofDiagonals(new Integer[] { 1, 2, 3 }, new Double[] { 7.5, 8.5, 9.5 });

            assertSame(Number.class, mixed.elementType());
            assertExactRows(mixed);
            assertEquals(1, mixed.get(0, 0));
            assertEquals(7.5, mixed.get(0, 2));
            assertEquals(2, mixed.get(1, 1)); // main diagonal wins at the shared center cell
            assertEquals(9.5, mixed.get(2, 0));
            assertNull(mixed.get(0, 1));

            // Every result row is exactly Number[], so a value of the other diagonal's type can be stored anywhere.
            for (int i = 0; i < 3; i++) {
                mixed.set(i, 1, 0.25);
            }

            final Matrix<String> strings = Matrix.ofDiagonals(new String[] { "A", "B" }, new String[] { "X", "Y" });
            assertSame(String.class, strings.elementType());
            assertEquals("[[A, X], [Y, B]]", strings.toString());
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testDeprecatedSingleDiagonalFactoriesKeepTheDiagonalRuntimeType() {
            final Matrix<Integer> main = Matrix.ofMainDiagonal(new Integer[] { 4, 5 });
            assertSame(Integer.class, main.elementType());
            assertExactRows(main);
            assertEquals("[[4, null], [null, 5]]", main.toString());

            final Matrix<Integer> anti = Matrix.ofAntiDiagonal(new Integer[] { 4, 5 });
            assertSame(Integer.class, anti.elementType());
            assertExactRows(anti);
            assertEquals("[[null, 4], [5, null]]", anti.toString());

            // One null and one empty diagonal: a typed 0 x 0 matrix of the non-null diagonal's component type.
            final Matrix<String> empty = Matrix.ofDiagonals(null, new String[0]);
            assertEquals(0, empty.rowCount());
            assertEquals(0, empty.columnCount());
            assertSame(String.class, empty.elementType());

            // A non-empty diagonal may be paired with an empty one.
            assertEquals("[[1, null], [null, 2]]", Matrix.ofDiagonals(new Integer[] { 1, 2 }, new Integer[0]).toString());
        }

        @Test
        @SuppressWarnings({ "deprecation", "rawtypes", "unchecked" })
        public void testDeprecatedOfDiagonalsValidatesBeforeInferringTheType() {
            assertThrows(IllegalArgumentException.class, () -> Matrix.ofDiagonals((Integer[]) null, (Integer[]) null));
            assertThrows(IllegalArgumentException.class, () -> Matrix.ofDiagonals(new Integer[] { 1, 2 }, new Integer[] { 1, 2, 3 }));

            // A diagonal whose components already have 254 dimensions cannot be placed in a two-dimensional matrix array.
            final Object[] tooDeep = (Object[]) Array.newInstance(arrayTypeWithDimensions(Object.class, 254), 1);
            final IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Matrix.ofDiagonals(tooDeep, null));
            assertTrue(e.getMessage().contains("too many array dimensions"), e.getMessage());
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        public void testTypedOfDiagonalsStillFailsFastOnAnUnstorableValue() {
            // Raw calls pass arrays whose runtime component type is wider than the requested element type.
            assertThrows(ArrayStoreException.class, () -> Matrix.ofDiagonals((Class) Integer.class, new Number[] { 1, 2.5 }, null));
            assertThrows(ArrayStoreException.class, () -> Matrix.ofDiagonals((Class) Integer.class, null, new Number[] { 1, 2.5 }));

            // The anti-diagonal center is skipped when the main diagonal wins there, so an unstorable center value is ignored.
            final Matrix<Integer> matrix = Matrix.ofDiagonals((Class) Integer.class, new Integer[] { 1, 2, 3 }, new Object[] { 7, "not an integer", 9 });
            assertEquals("[[1, null, 7], [null, 2, null], [9, null, 3]]", matrix.toString());
            assertExactRows(matrix);
        }

        @Test
        @SuppressWarnings("unchecked")
        public void testErasedDiagonalsPermitNullsAndValidateOnlyTheValuesThatAreStored() {
            // An erased caller can have Object[] inputs even when it knows the stored cells fit String[].
            final Class<Object> strings = (Class<Object>) (Class<?>) String.class;
            final Object[] main = { "a", null, null };
            final Object[] anti = { null, 17, "b" };
            final Matrix<Object> matrix = Matrix.ofDiagonals(strings, main, anti);
            assertSame(String[].class, matrix.rowView(0).getClass());
            assertArrayEquals(main, matrix.mainDiagonalCopy());
            assertArrayEquals(new Object[] { null, null, "b" }, matrix.antiDiagonalCopy());

            assertThrows(ArrayStoreException.class, () -> Matrix.ofDiagonals(strings, null, anti));
            main[2] = 17;
            assertThrows(ArrayStoreException.class, () -> Matrix.ofDiagonals(strings, main, anti));
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked", "deprecation" })
        public void ofDiagonalsFailsFastBeforeHugeAllocationsAndReturnsFreshEmptyArray() {
            final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

            // ofDiagonals(Class, T[], T[]): center cell of antiDiagonal overwritten by mainDiagonal must NOT falsely reject.
            final Object[] mainOk = new Object[] { "a", "center", "c" };
            final Object[] antiBadCenterOnly = new Object[] { "x", 999, "z" };
            final Matrix<String> diag = Matrix.ofDiagonals((Class) String.class, mainOk, antiBadCenterOnly);
            assertEquals("center", diag.get(1, 1));
            assertEquals("x", diag.get(0, 2));
            assertEquals("z", diag.get(2, 0));

            // Non-overwritten incompatible element in antiDiagonal must throw ArrayStoreException before O(n^2) allocation.
            final Object[] largeMain = new Object[2000];
            final Object[] largeAnti = new Object[2000];
            largeAnti[0] = 12345;
            if (threads != null) {
                assertThrows(ArrayStoreException.class, () -> Matrix.ofDiagonals((Class) String.class, new Object[] { "a", "b" }, new Object[] { 1, "y" }));
                final long diagAlloc = allocatedBytes(threads,
                        () -> assertThrows(ArrayStoreException.class, () -> Matrix.ofDiagonals((Class) String.class, largeMain, largeAnti)));
                assertTrue(diagAlloc < 65_536, "Matrix.ofDiagonals allocated too much before ArrayStoreException: " + diagAlloc);
            } else {
                assertThrows(ArrayStoreException.class, () -> Matrix.ofDiagonals((Class) String.class, largeMain, largeAnti));
            }

            // Deprecated ofDiagonals(T[], T[]) returns fresh 0x0 outer array.
            final Matrix<String> e1 = Matrix.ofDiagonals(new String[0], new String[0]);
            final Matrix<String> e2 = Matrix.ofDiagonals(new String[0], new String[0]);
            // Compare the real backing arrays: unsafeBackingArray() returns a fresh clone on every call.
            assertNotSame(e1.a, e2.a);
            assertEquals(String.class, e1.elementType());
        }

        @Test
        @SuppressWarnings("deprecation")
        public void ofDiagonalsFusedSinglePassHandlesMainAntiAndOddCenter() {
            assertEquals(Matrix.wrap(Integer.class, new Integer[][] { { 1, null }, { null, 2 } }), Matrix.ofDiagonals(new Integer[] { 1, 2 }, null));
            assertEquals(Matrix.wrap(Integer.class, new Integer[][] { { null, 3 }, { 4, null } }), Matrix.ofDiagonals(null, new Integer[] { 3, 4 }));
            final Matrix<Integer> oddDiag = Matrix.ofDiagonals(new Integer[] { 1, 2, 3 }, new Integer[] { 7, 8, 9 });
            assertEquals(2, oddDiag.get(1, 1));
            assertEquals(7, oddDiag.get(0, 2));
            assertEquals(9, oddDiag.get(2, 0));
        }
    }

    @Nested
    class GetTests {

        @Test
        public void testGet() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });

            assertEquals(1, matrix.get(0, 0));
            assertEquals(5, matrix.get(1, 1));
            assertEquals(6, matrix.get(1, 2));
        }

        @Test
        public void testGet_Shape2By3() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" } });
            assertEquals("A", m.get(0, 0));
            assertEquals("E", m.get(1, 1));
            assertEquals("F", m.get(1, 2));
        }

        @Test
        public void testGet_ValidIndices() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertEquals("A", m.get(0, 0));
            assertEquals("B", m.get(0, 1));
            assertEquals("C", m.get(1, 0));
            assertEquals("D", m.get(1, 1));
        }

        @Test
        public void testGetWithPoint() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            assertEquals(4, matrix.get(Point.of(1, 1)));
        }

        @Test
        public void testGetWithPoint_Shape2By2() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertEquals("A", m.get(Point.of(0, 0)));
            assertEquals("D", m.get(Point.of(1, 1)));
            assertEquals("B", m.get(Point.of(0, 1)));
        }

        @Test
        public void testGet_CanReturnNull() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "a", null }, { null, "d" } });
            assertNull(m.get(0, 1));
            assertNull(m.get(1, 0));
        }

        @ParameterizedTest
        @CsvSource({ "-1, 0", "2, 0", "0, -1", "0, 2" })
        public void testGet_OutOfBounds(final int row, final int col) {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertThrows(ArrayIndexOutOfBoundsException.class, () -> m.get(row, col));
        }
    }

    @Nested
    class SetTests {

        @Test
        public void testSet() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            matrix.set(0, 1, 10);
            assertEquals(10, matrix.get(0, 1));
        }

        @Test
        public void testSet_Shape2By2() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            m.set(0, 0, "X");
            assertEquals("X", m.get(0, 0));

            m.set(1, 1, "Y");
            assertEquals("Y", m.get(1, 1));
        }

        @Test
        public void testSetWithPoint() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            matrix.set(Point.of(1, 0), 20);
            assertEquals(20, matrix.get(1, 0));
        }

        @Test
        public void testAdjacentPoints_WithPoint() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" }, { "G", "H", "I" } });
            final Point p = Point.of(1, 1);
            assertEquals("E", m.get(p));

            m.set(p, "X");
            assertEquals("X", m.get(1, 1));
        }

        @Test
        public void testSetAndSetRow_UseCanonicalObjectStorageForMixedTypes() {
            final Matrix<Object> matrix = Matrix.copyOf(Object.class, new Object[] { 1, 2 }, new Integer[] { 3, 4 });

            matrix.set(0, 0, 1.5d);
            assertDoesNotThrow(() -> matrix.setRow(1, new Number[] { BigDecimal.TEN, 4.5d }));
            assertEquals(List.of(1.5d, 2, BigDecimal.TEN, 4.5d), matrix.flatten());
        }

        @Test
        public void testNullHandling() {
            final Matrix<String> matrix = Matrix.wrap(String.class, new String[][] { { null, "a" }, { "b", null } });

            assertNull(matrix.get(0, 0));
            assertEquals("a", matrix.get(0, 1));
            assertEquals("b", matrix.get(1, 0));
            assertNull(matrix.get(1, 1));

            matrix.set(0, 0, "x");
            assertEquals("x", matrix.get(0, 0));
        }

        @Test
        public void testSet_NullValue() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            m.set(0, 0, null);
            assertNull(m.get(0, 0));
        }

        @Test
        @SuppressWarnings("unchecked")
        public void testIncompatibleWriteOnNarrowBackingArrayThrowsArrayStoreException() {
            final Matrix<Integer> intMatrix = Matrix.wrap(Integer.class, new Integer[][] { { 1 } });
            final Matrix<Number> numberView = (Matrix<Number>) (Matrix<?>) intMatrix;

            assertThrows(ArrayStoreException.class, () -> numberView.set(0, 0, 2.5d));
        }

        @ParameterizedTest
        @CsvSource({ "-1, 0", "2, 0", "0, -1", "0, 2" })
        public void testSet_OutOfBounds(final int row, final int col) {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertThrows(ArrayIndexOutOfBoundsException.class, () -> m.set(row, col, "X"));
        }
    }

    @Nested
    class ValueAboveTests {

        @Test
        public void testValueAbove() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            assertEquals(1, matrix.valueAbove(1, 0).orElse(null));
            assertFalse(matrix.valueAbove(0, 0).isPresent());
        }

        @Test
        public void testValueAbove_Shape2By2() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });

            final Nullable<String> up = m.valueAbove(1, 0);
            assertTrue(up.isPresent());
            assertEquals("A", up.get());

            assertFalse(m.valueAbove(0, 0).isPresent());
        }

        @Test
        public void testAdjacentMethods_WithIntegers() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, square3());
            assertEquals(5, m.valueAbove(2, 1).get());
            assertEquals(5, m.valueBelow(0, 1).get());
            assertEquals(5, m.valueLeft(1, 2).get());
            assertEquals(5, m.valueRight(1, 0).get());
        }
    }

    @Nested
    class ValueBelowTests {

        @Test
        public void testValueBelow() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            assertEquals(3, matrix.valueBelow(0, 0).orElse(null));
            assertFalse(matrix.valueBelow(1, 0).isPresent());
        }

        @Test
        public void testValueBelow_Shape2By2() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });

            final Nullable<String> down = m.valueBelow(0, 0);
            assertTrue(down.isPresent());
            assertEquals("C", down.get());

            assertFalse(m.valueBelow(1, 0).isPresent());
        }
    }

    @Nested
    class ValueLeftTests {

        @Test
        public void testValueLeft() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            assertEquals(1, matrix.valueLeft(0, 1).orElse(null));
            assertFalse(matrix.valueLeft(0, 0).isPresent());
        }

        @Test
        public void testValueLeft_Shape2By2() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });

            final Nullable<String> left = m.valueLeft(0, 1);
            assertTrue(left.isPresent());
            assertEquals("A", left.get());

            assertFalse(m.valueLeft(0, 0).isPresent());
        }
    }

    @Nested
    class ValueRightTests {

        @Test
        public void testValueRight() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            assertEquals(2, matrix.valueRight(0, 0).orElse(null));
            assertFalse(matrix.valueRight(0, 1).isPresent());
        }

        @Test
        public void testValueRight_Shape2By2() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });

            final Nullable<String> right = m.valueRight(0, 0);
            assertTrue(right.isPresent());
            assertEquals("B", right.get());

            assertFalse(m.valueRight(0, 1).isPresent());
        }
    }

    @Nested
    class RowViewTests {

        @Test
        @SuppressWarnings("deprecation")
        public void testExplicitElementTypeFactoriesProvideUniformWritableRows() {
            final Number[][] covariant = new Integer[][] { { 1, 2 } };
            assertThrows(IllegalArgumentException.class, () -> Matrix.wrap(Number.class, covariant));
            assertThrows(IllegalArgumentException.class, () -> new Matrix<>(Number.class, covariant));

            final Matrix<Number> copied = Matrix.copyOf(Number.class, covariant);
            assertEquals(Number.class, copied.rowView(0).getClass().getComponentType());
            assertDoesNotThrow(() -> copied.set(0, 0, 2.5d));
            assertEquals(2.5d, copied.get(0, 0).doubleValue());

            final Matrix<Number> diagonal = Matrix.ofDiagonals(Number.class, new Integer[] { 1, 2 }, new Double[] { 3d, 4d });
            assertDoesNotThrow(() -> diagonal.set(0, 0, BigDecimal.TEN));
            assertEquals(Number.class, diagonal.rowView(0).getClass().getComponentType());

            final Number[][] otherCovariant = new Integer[][] { { 3, 4 } };
            final Matrix<Number> legacyFirst = Matrix.wrap(covariant);
            final Matrix<Number> legacySecond = Matrix.wrap(otherCovariant);
            final Matrix<Number> vertical = legacyFirst.stackVertically(legacySecond, Number.class);
            final Matrix<Number> horizontal = legacyFirst.stackHorizontally(legacySecond, Number.class);
            assertEquals(Number.class, vertical.rowView(0).getClass().getComponentType());
            assertEquals(Number.class, vertical.rowView(1).getClass().getComponentType());
            assertEquals(Number.class, horizontal.rowView(0).getClass().getComponentType());
            assertDoesNotThrow(() -> vertical.set(0, 0, 2.5d));
            assertDoesNotThrow(() -> vertical.set(1, 0, 3.5d));
            assertDoesNotThrow(() -> horizontal.set(0, 2, 4.5d));
        }

        @Test
        public void testRowView() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });

            final Integer[] row = matrix.rowView(0);
            assertArrayEquals(new Integer[] { 1, 2, 3 }, row);

            row[0] = 10; // This modifies the matrix
            assertEquals(10, matrix.get(0, 0));
        }

        @Test
        public void testRowView_Shape2By3_ArrayValues() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" } });
            assertArrayEquals(new String[] { "A", "B", "C" }, m.rowView(0));
            assertArrayEquals(new String[] { "D", "E", "F" }, m.rowView(1));
        }

        @Test
        public void testRowViewOnObjectMatrixDoesNotNarrowInternalStorage() {
            final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[][] { { "a" } });
            final Object[] row = matrix.rowView(0);

            assertEquals(Object.class, row.getClass().getComponentType());

            matrix.set(0, 0, 1);
            assertEquals(1, matrix.get(0, 0));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testDiagonalSupportsWiderGenericTypeAfterRowView() {
            final Number[] mainDiag = new Number[] { 1 };
            final Matrix<Number> matrix = Matrix.ofMainDiagonal(mainDiag);

            final Number[] row = matrix.rowView(0);
            assertEquals(Number.class, row.getClass().getComponentType());

            matrix.set(0, 0, 2.5d);
            assertEquals(2.5d, matrix.get(0, 0).doubleValue(), 0.000001d);
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testTransformsStillWorkAfterWideningElementTypeAtRuntime() {
            final Matrix<Number> matrix = Matrix.<Number> wrap(new Double[][] { { 1D, 1D } });
            matrix.rowView(0);
            matrix.set(0, 1, 2.5d);

            final Matrix<Number> transposed = matrix.transpose();
            assertEquals(2.5d, transposed.get(1, 0).doubleValue(), 0.000001d);

            final Matrix<Number> reshaped = matrix.reshape(2, 1);
            assertEquals(2.5d, reshaped.get(1, 0).doubleValue(), 0.000001d);
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testRowViewAndColumnCopyResolveSpecificArrayTypeFromObjectStorage() {
            final Matrix<Integer> matrix = Matrix.ofDiagonals(new Integer[] { 1, 2 }, new Integer[] { 3, 4 });

            final Object[] row = matrix.rowCopy(0);
            final Object[] column = matrix.columnCopy(0);
            final Object[] rowView = matrix.rowView(0);

            assertTrue(row.getClass().getComponentType().isAssignableFrom(Integer.class));
            assertTrue(column.getClass().getComponentType().isAssignableFrom(Integer.class));
            assertTrue(rowView.getClass().getComponentType().isAssignableFrom(Integer.class));
            assertEquals(1, row[0]);
            assertEquals(3, row[1]);
            assertEquals(1, column[0]);
            assertEquals(4, column[1]);
        }

        @Test
        public void testTokenFactoriesRejectOrCanonicalizeHeterogeneousRowTypes() {
            final Object[][] data = new Object[][] { new Integer[] { 1, 2 }, new String[] { "a", "b" } };
            assertThrows(IllegalArgumentException.class, () -> Matrix.wrap(Object.class, data));

            final Matrix<Object> matrix = Matrix.copyOf(Object.class, data);
            assertEquals(Object.class, matrix.rowView(0).getClass().getComponentType());
            assertEquals(Object.class, matrix.rowView(1).getClass().getComponentType());

            matrix.flipVerticallyInPlace();

            assertEquals("a", matrix.get(0, 0));
            assertEquals("b", matrix.get(0, 1));
            assertEquals(1, matrix.get(1, 0));
            assertEquals(2, matrix.get(1, 1));
        }

        @ParameterizedTest
        @ValueSource(ints = { -1, 2, 5 })
        public void testRowView_OutOfBounds(final int rowIndex) {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.rowView(rowIndex));
        }
    }

    @Nested
    class RowCopyTests {

        @Test
        public void testRowCopy() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final Integer[] copy = matrix.rowCopy(0);
            assertArrayEquals(new Integer[] { 1, 2, 3 }, copy);
            copy[0] = 99;
            assertEquals(1, matrix.get(0, 0));
        }

        @Test
        public void testRowCopy_OutOfBounds() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 } });
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.rowCopy(-1));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.rowCopy(1));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void rowCopyNormalizesCovariantBackingStorageToExactElementType() {
            final Number[][] covariantRows = new Number[][] { new Integer[] { 1, 2 } };
            final Matrix<Number> cov = new Matrix<>(covariantRows);
            final Number[] rowCopy = cov.rowCopy(0);
            assertEquals(Number[].class, rowCopy.getClass());
            rowCopy[0] = 3.5d;
            assertEquals(3.5d, rowCopy[0]);
        }
    }

    @Nested
    class ColumnCopyTests {

        @Test
        public void testColumnCopy() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });

            final Integer[] column = matrix.columnCopy(1);
            assertArrayEquals(new Integer[] { 2, 4, 6 }, column);

            column[0] = 10; // This does not modify the matrix
            assertEquals(2, matrix.get(0, 1));
        }

        @Test
        public void testColumnCopy_Shape2By3_ArrayValues() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" } });
            assertArrayEquals(new String[] { "A", "D" }, m.columnCopy(0));
            assertArrayEquals(new String[] { "B", "E" }, m.columnCopy(1));
            assertArrayEquals(new String[] { "C", "F" }, m.columnCopy(2));
        }

        @ParameterizedTest
        @ValueSource(ints = { -1, 2, 5 })
        public void testColumnCopy_OutOfBounds(final int colIndex) {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.columnCopy(colIndex));
        }
    }

    @Nested
    class SetRowTests {

        @SuppressWarnings({ "deprecation", "rawtypes", "unchecked" })
        @Test
        public void testSetRowWithObjectArrayWidening() {
            final Matrix<Number> matrix = Matrix.ofDiagonals(new Integer[] { 1, 2 }, new Double[] { 3.0, 4.0 });
            final Matrix raw = matrix;

            raw.setRow(0, new Object[] { 1L, 2.5d });

            final Number[] row = matrix.rowView(0);
            assertEquals(Number.class, row.getClass().getComponentType());
            assertEquals(1L, row[0]);
            assertEquals(2.5d, row[1].doubleValue());
        }

        @SuppressWarnings({ "deprecation", "rawtypes", "unchecked" })
        @Test
        public void testSetRowSupportsObjectArrayWhenMatrixStorageIsObject() {
            final Matrix<Object> matrix = Matrix.ofDiagonals(new Object[] { 1, 2 }, new Double[] { 3.0, 4.0 });
            final Matrix raw = matrix;

            raw.setRow(0, new Object[] { "x", 2 });

            final Object[] row = matrix.rowView(0);
            assertTrue(row.getClass().getComponentType().isAssignableFrom(String.class));
            assertTrue(row.getClass().getComponentType().isAssignableFrom(Integer.class));
            assertEquals("x", row[0]);
            assertEquals(2, row[1]);
        }

        @Test
        public void testSetRow() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });

            matrix.setRow(0, new Integer[] { 7, 8, 9 });
            assertArrayEquals(new Integer[] { 7, 8, 9 }, matrix.rowView(0));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testSetRowAndSetColumnWidenStorageWhenNeeded() {
            final Matrix<Number> matrix = Matrix.<Number> wrap(new Double[][] { { 1D, 1D }, { 1D, 1D } });
            matrix.rowView(0);
            matrix.rowView(1);

            matrix.setRow(0, new Number[] { 1.5d, 2.5d });
            matrix.setColumn(1, new Number[] { 3.5d, 4.5d });

            assertEquals(1.5d, matrix.get(0, 0).doubleValue(), 0.000001d);
            assertEquals(3.5d, matrix.get(0, 1).doubleValue(), 0.000001d);
            assertEquals(4.5d, matrix.get(1, 1).doubleValue(), 0.000001d);
        }

        @Test
        public void testSetRow_Shape2By2_ArrayValues() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            m.setRow(0, new String[] { "X", "Y" });
            assertArrayEquals(new String[] { "X", "Y" }, m.rowView(0));
            assertArrayEquals(new String[] { "C", "D" }, m.rowView(1)); // unchanged
        }

        @Test
        public void testSetRow_WrongLength() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertThrows(IllegalArgumentException.class, () -> m.setRow(0, new String[] { "X" }));
            assertThrows(IllegalArgumentException.class, () -> m.setRow(0, new String[] { "X", "Y", "Z" }));
        }

        @Test
        public void testSetRowColumnAndAntiDiagonalRejectNullArguments() {
            final Matrix<String> matrix = Matrix.wrap(String.class, new String[][] { { "a", "b" }, { "c", "d" } });

            assertThrows(IllegalArgumentException.class, () -> matrix.setRow(0, null));
            assertThrows(IllegalArgumentException.class, () -> matrix.setColumn(0, null));
            assertThrows(IllegalArgumentException.class, () -> matrix.setAntiDiagonal(null));
        }
    }

    @Nested
    class SetColumnTests {

        @Test
        public void testSetColumn() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });

            matrix.setColumn(1, new Integer[] { 7, 8, 9 });
            assertArrayEquals(new Integer[] { 7, 8, 9 }, matrix.columnCopy(1));
        }

        @Test
        public void testSetColumn_Shape2By2_ArrayValues() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            m.setColumn(0, new String[] { "X", "Y" });
            assertArrayEquals(new String[] { "X", "Y" }, m.columnCopy(0));
            assertArrayEquals(new String[] { "B", "D" }, m.columnCopy(1)); // unchanged
        }

        @Test
        public void testSetColumn_WrongLength() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertThrows(IllegalArgumentException.class, () -> m.setColumn(0, new String[] { "X" }));
            assertThrows(IllegalArgumentException.class, () -> m.setColumn(0, new String[] { "X", "Y", "Z" }));
        }

        @Test
        public void testAliasedArraySourcesAreSnapshotted() {
            final Matrix<Integer> columnMatrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            columnMatrix.setColumn(1, columnMatrix.rowView(0));
            assertArrayEquals(new Integer[] { 3, 2 }, columnMatrix.rowCopy(1));

            final Matrix<Integer> diagonalMatrix = Matrix.wrap(Integer.class, square3());
            diagonalMatrix.setAntiDiagonal(diagonalMatrix.rowView(0));
            assertArrayEquals(new Integer[] { 1, 2, 3 }, diagonalMatrix.antiDiagonalCopy());

            final Integer[][] backing = { { 1, 2 }, { 3, 4 }, { 5, 6 } };
            final Matrix<Integer> fillMatrix = Matrix.wrap(Integer.class, backing);
            fillMatrix.copyFrom(1, 0, new Integer[][] { backing[0], backing[1] });
            assertArrayEquals(new Integer[] { 3, 4 }, fillMatrix.rowCopy(2));
        }

        @Test
        public void testSetColumnReadsAnAliasedBackingRowAsOfTheCall() {
            for (int sourceRow = 0; sourceRow < 3; sourceRow++) {
                for (int columnIndex = 0; columnIndex < 3; columnIndex++) {
                    final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());
                    final Integer[] expectedColumn = matrix.rowCopy(sourceRow);

                    matrix.setColumn(columnIndex, matrix.rowView(sourceRow));

                    assertArrayEquals(expectedColumn, matrix.columnCopy(columnIndex), "row " + sourceRow + " -> column " + columnIndex);

                    for (int i = 0; i < 3; i++) {
                        for (int j = 0; j < 3; j++) {
                            if (j != columnIndex) {
                                assertEquals(square3()[i][j], matrix.get(i, j));
                            }
                        }
                    }
                }
            }
        }
    }

    @Nested
    class UpdateRowTests {

        @Test
        public void testUpdateRow() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });

            matrix.updateRow(0, x -> x * 2);
            assertArrayEquals(new Integer[] { 2, 4, 6 }, matrix.rowView(0));
            assertArrayEquals(new Integer[] { 4, 5, 6 }, matrix.rowView(1));
        }

        @Test
        public void testUpdateRow_Shape2By2_ArrayValues() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            m.updateRow(0, x -> x + "1");
            assertArrayEquals(new String[] { "A1", "B1" }, m.rowView(0));
            assertArrayEquals(new String[] { "C", "D" }, m.rowView(1)); // unchanged
        }

        @Test
        public void testUpdateRowNullOperator() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertThrows(IllegalArgumentException.class, () -> matrix.updateRow(0, (Throwables.UnaryOperator<Integer, RuntimeException>) null));
        }

        @Test
        public void testUpdateRow_WithNullFunction() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            m.updateRow(0, x -> null);
            assertNull(m.get(0, 0));
            assertNull(m.get(0, 1));
            assertEquals("C", m.get(1, 0));
        }

        @ParameterizedTest
        @ValueSource(ints = { -1, 2 })
        public void testUpdateRowInvalidIndex(final int rowIndex) {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.updateRow(rowIndex, x -> x * 2));
        }
    }

    @Nested
    class UpdateColumnTests {

        @Test
        public void testUpdateColumn() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });

            matrix.updateColumn(1, x -> x + 10);
            assertArrayEquals(new Integer[] { 12, 14, 16 }, matrix.columnCopy(1));
            assertArrayEquals(new Integer[] { 1, 3, 5 }, matrix.columnCopy(0));
        }

        @Test
        public void testUpdateColumn_Shape2By2_ArrayValues() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            m.updateColumn(0, x -> x + "2");
            assertArrayEquals(new String[] { "A2", "C2" }, m.columnCopy(0));
            assertArrayEquals(new String[] { "B", "D" }, m.columnCopy(1)); // unchanged
        }

        @Test
        public void testUpdateColumnNullOperator() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            assertThrows(IllegalArgumentException.class, () -> matrix.updateColumn(0, (Throwables.UnaryOperator<Integer, RuntimeException>) null));
        }

        @Test
        public void testUpdateColumn_WithNullFunction() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            m.updateColumn(0, x -> null);
            assertNull(m.get(0, 0));
            assertNull(m.get(1, 0));
            assertEquals("B", m.get(0, 1));
        }

        @ParameterizedTest
        @ValueSource(ints = { -1, 2 })
        public void testUpdateColumnInvalidIndex(final int colIndex) {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.updateColumn(colIndex, x -> x + 10));
        }
    }

    @Nested
    class MainDiagonalCopyTests {

        @Test
        public void testMainDiagonalCopy() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());
            assertArrayEquals(new Integer[] { 1, 5, 9 }, matrix.mainDiagonalCopy());
        }

        @Test
        public void testMainDiagonalCopy_Shape3By3_ArrayValues() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" }, { "G", "H", "I" } });
            assertArrayEquals(new String[] { "A", "E", "I" }, m.mainDiagonalCopy());
        }

        @Test
        public void testMainDiagonalCopyRectangular() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertArrayEquals(new Integer[] { 1, 5 }, matrix.mainDiagonalCopy());
        }

        @Test
        public void testMainDiagonalCopy_SingleRowRectangular() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" } });
            assertArrayEquals(new String[] { "A" }, m.mainDiagonalCopy());
        }

        @Test
        public void testMainDiagonalCopy_Rectangular_Shape3By2_ArrayValues() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            assertArrayEquals(new Integer[] { 1, 4 }, m.mainDiagonalCopy());
        }
    }

    @Nested
    class SetMainDiagonalTests {

        @Test
        public void testSetMainDiagonal() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());

            matrix.setMainDiagonal(new Integer[] { 10, 20, 30 });
            assertEquals(10, matrix.get(0, 0));
            assertEquals(20, matrix.get(1, 1));
            assertEquals(30, matrix.get(2, 2));
        }

        @Test
        public void testSetMainDiagonal_Shape3By3() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" }, { "G", "H", "I" } });
            m.setMainDiagonal(new String[] { "X", "Y", "Z" });
            assertEquals("X", m.get(0, 0));
            assertEquals("Y", m.get(1, 1));
            assertEquals("Z", m.get(2, 2));
        }

        @Test
        public void testSetMainDiagonal_Rectangular() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" } });
            m.setMainDiagonal(new String[] { "X" });
            assertArrayEquals(new String[] { "X", "B" }, m.rowCopy(0));
        }

        @Test
        public void testSetMainDiagonal_Rectangular_Shape3By2_ArrayValues() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            m.setMainDiagonal(new Integer[] { 10, 20 });
            assertArrayEquals(new Integer[] { 10, 20 }, m.mainDiagonalCopy());
        }

        @Test
        public void testSetMainDiagonal_WrongLengthThrows() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            assertThrows(IllegalArgumentException.class, () -> matrix.setMainDiagonal(new Integer[] { 10 }));
            assertThrows(IllegalArgumentException.class, () -> matrix.setMainDiagonal(new Integer[] { 1, 2, 3 }));
        }

        @Test
        public void testSetDiagonal_NullArraysOnEmptyMatrixThrow() {
            final Matrix<Object> m = Matrix.empty();
            assertThrows(IllegalArgumentException.class, () -> m.setMainDiagonal(null));
            assertThrows(IllegalArgumentException.class, () -> m.setAntiDiagonal(null));
        }
    }

    @Nested
    class UpdateMainDiagonalTests {

        @Test
        public void testUpdateMainDiagonal() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());

            matrix.updateMainDiagonal(x -> x * 10);
            assertEquals(10, matrix.get(0, 0));
            assertEquals(50, matrix.get(1, 1));
            assertEquals(90, matrix.get(2, 2));
            assertEquals(2, matrix.get(0, 1)); // unchanged
        }

        @Test
        public void testUpdateMainDiagonal_Shape3By3() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" }, { "G", "H", "I" } });
            m.updateMainDiagonal(x -> x + "1");
            assertEquals("A1", m.get(0, 0));
            assertEquals("E1", m.get(1, 1));
            assertEquals("I1", m.get(2, 2));
            assertEquals("B", m.get(0, 1)); // unchanged
        }

        @Test
        public void testUpdateMainDiagonal_Rectangular() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" } });
            m.updateMainDiagonal(x -> x + "1");
            assertArrayEquals(new String[] { "A1" }, m.mainDiagonalCopy());
        }

        @Test
        public void testUpdateMainDiagonal_Rectangular_Shape3By2_ArrayValues() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            m.updateMainDiagonal(x -> x * 2);
            assertArrayEquals(new Integer[] { 2, 8 }, m.mainDiagonalCopy());
        }
    }

    @Nested
    class AntiDiagonalCopyTests {

        @Test
        public void testAntiDiagonalCopy() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());
            assertArrayEquals(new Integer[] { 3, 5, 7 }, matrix.antiDiagonalCopy());
        }

        @Test
        public void testAntiDiagonalCopy_Shape3By3_ArrayValues() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" }, { "G", "H", "I" } });
            assertArrayEquals(new String[] { "C", "E", "G" }, m.antiDiagonalCopy());
        }

        @Test
        public void testAntiDiagonalCopy_Rectangular() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" } });
            assertArrayEquals(new String[] { "B" }, m.antiDiagonalCopy());
        }

        @Test
        public void testAntiDiagonalCopy_Rectangular_Shape3By2_ArrayValues() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            assertArrayEquals(new Integer[] { 2, 3 }, m.antiDiagonalCopy());
        }
    }

    @Nested
    class SetAntiDiagonalTests {

        @Test
        public void testSetAntiDiagonal() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());

            matrix.setAntiDiagonal(new Integer[] { 10, 20, 30 });
            assertEquals(10, matrix.get(0, 2));
            assertEquals(20, matrix.get(1, 1));
            assertEquals(30, matrix.get(2, 0));
        }

        @Test
        public void testSetAntiDiagonal_Shape3By3() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" }, { "G", "H", "I" } });
            m.setAntiDiagonal(new String[] { "X", "Y", "Z" });
            assertEquals("X", m.get(0, 2));
            assertEquals("Y", m.get(1, 1));
            assertEquals("Z", m.get(2, 0));
        }

        @Test
        public void testSetAntiDiagonal_Rectangular() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" } });
            m.setAntiDiagonal(new String[] { "X" });
            assertArrayEquals(new String[] { "A", "X" }, m.rowCopy(0));
        }

        @Test
        public void testSetAntiDiagonal_Rectangular_Shape3By2_ArrayValues() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            m.setAntiDiagonal(new Integer[] { 10, 20 });
            assertArrayEquals(new Integer[] { 10, 20 }, m.antiDiagonalCopy());
        }

        @Test
        public void testSetAntiDiagonal_WrongLengthThrows() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" }, { "G", "H", "I" } });
            assertThrows(IllegalArgumentException.class, () -> m.setAntiDiagonal(new String[] { "X", "Y" }));
            assertThrows(IllegalArgumentException.class, () -> m.setAntiDiagonal(new String[] { "W", "X", "Y", "Z" }));
        }
    }

    @Nested
    class UpdateAntiDiagonalTests {

        @Test
        public void testUpdateAntiDiagonal() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());

            matrix.updateAntiDiagonal(x -> x * -1);
            assertEquals(-3, matrix.get(0, 2));
            assertEquals(-5, matrix.get(1, 1));
            assertEquals(-7, matrix.get(2, 0));
            assertEquals(1, matrix.get(0, 0)); // unchanged
        }

        @Test
        public void testUpdateAntiDiagonal_Shape3By3() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" }, { "G", "H", "I" } });
            m.updateAntiDiagonal(x -> x + "2");
            assertEquals("C2", m.get(0, 2));
            assertEquals("E2", m.get(1, 1));
            assertEquals("G2", m.get(2, 0));
            assertEquals("B", m.get(0, 1)); // unchanged
        }

        @Test
        public void testUpdateAntiDiagonal_Rectangular() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" } });
            m.updateAntiDiagonal(x -> x + "2");
            assertArrayEquals(new String[] { "B2" }, m.antiDiagonalCopy());
        }

        @Test
        public void testUpdateAntiDiagonal_Rectangular_Shape3By2_ArrayValues() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            m.updateAntiDiagonal(x -> x * 2);
            assertArrayEquals(new Integer[] { 4, 6 }, m.antiDiagonalCopy());
        }
    }

    @Nested
    class UpdateAllTests {

        @Test
        public void testIndexedUpdateStopsAtFailingCallbackWithoutRollingBackEarlierWrites() {
            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> {
                final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 } });
                final IllegalStateException failure = new IllegalStateException("stop");
                final List<Integer> visitedColumns = new ArrayList<>();

                assertSame(failure, assertThrows(IllegalStateException.class, () -> matrix.updateAll((i, j) -> {
                    visitedColumns.add(j);
                    if (j == 1) {
                        throw failure;
                    }
                    return 10;
                })));

                assertEquals(List.of(0, 1), visitedColumns);
                assertArrayEquals(new Integer[] { 10, 2, 3 }, matrix.rowCopy(0));
            });
        }

        @Test
        public void testUpdateAll() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            matrix.updateAll(x -> x * x);
            assertEquals(1, matrix.get(0, 0));
            assertEquals(4, matrix.get(0, 1));
            assertEquals(9, matrix.get(1, 0));
            assertEquals(16, matrix.get(1, 1));
        }

        @Test
        public void testUpdateAllWithIndices() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            matrix.updateAll((i, j) -> i * 10 + j);
            assertEquals(0, matrix.get(0, 0));
            assertEquals(1, matrix.get(0, 1));
            assertEquals(10, matrix.get(1, 0));
            assertEquals(11, matrix.get(1, 1));
        }

        @Test
        public void testUpdateAll_Shape2By2() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            m.updateAll(x -> x + "1");
            assertEquals("A1", m.get(0, 0));
            assertEquals("B1", m.get(0, 1));
            assertEquals("C1", m.get(1, 0));
            assertEquals("D1", m.get(1, 1));
        }

        @Test
        public void testUpdateAll_BiFunction_Strings() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "a", "b" }, { "c", "d" } });
            m.updateAll((i, j) -> i + ":" + j);
            assertEquals("0:0", m.get(0, 0));
            assertEquals("0:1", m.get(0, 1));
            assertEquals("1:0", m.get(1, 0));
            assertEquals("1:1", m.get(1, 1));
        }

        @Test
        public void testUpdateAll_WithIndicesReadingExistingCells() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            m.updateAll((i, j) -> m.get(i, j) + i + j);
            assertEquals("A00", m.get(0, 0));
            assertEquals("B01", m.get(0, 1));
            assertEquals("C10", m.get(1, 0));
            assertEquals("D11", m.get(1, 1));
        }

        @Test
        public void testUpdateAllUnary_TallMatrixTraversesRowMajor() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 0, 0 }, { 0, 0 }, { 0, 0 } });
            final int[] counter = { 0 };

            m.updateAll(value -> ++counter[0]);

            assertEquals(List.of(1, 2, 3, 4, 5, 6), m.flatten());
        }

        @Test
        public void testUpdateAllIndexed_TallMatrixTraversesRowMajor() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 0, 0 }, { 0, 0 }, { 0, 0 } });
            final int[] counter = { 0 };

            m.updateAll((i, j) -> ++counter[0]);

            assertEquals(List.of(1, 2, 3, 4, 5, 6), m.flatten());
        }

        @Test
        public void testGenericMatrixInPlaceMutatorsHonourTheParallelPolicy() {
            final int side = 40;

            // FORCE_OFF (the default) keeps every one of them on the calling thread.
            final Matrix<Integer> sequential = Matrix.wrap(Integer.class, new Integer[side][side]);
            sequential.updateAll(v -> 0);
            final Set<Thread> offThreads = ConcurrentHashMap.newKeySet();
            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> sequential.updateAll((i, j) -> {
                offThreads.add(Thread.currentThread());
                return i * side + j;
            }));
            assertEquals(1, offThreads.size());
            assertEquals(Thread.currentThread(), offThreads.iterator().next());

            // FORCE_ON produces the same values, and may now use more than one thread.
            final Matrix<Integer> parallel = Matrix.wrap(Integer.class, new Integer[side][side]);
            final Set<Thread> onThreads = ConcurrentHashMap.newKeySet();
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> parallel.updateAll((i, j) -> {
                onThreads.add(Thread.currentThread());
                return i * side + j;
            }));
            assertEquals(sequential, parallel);
            assertEquals(side * side - 1, parallel.get(side - 1, side - 1));

            // All four mutators remain correct under forced parallelism.
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> {
                parallel.updateAll(v -> v + 1);
                parallel.replaceIf(v -> v == 1, -1);
                parallel.replaceIf((i, j) -> i == 0 && j == 1, -2);
            });
            assertEquals(-1, parallel.get(0, 0));
            assertEquals(-2, parallel.get(0, 1));
            assertEquals(side * side, parallel.get(side - 1, side - 1));

            // If the runtime really did run the callback on more than one thread, the sequential run
            // must still have been single-threaded -- that is the contract this test protects.
            if (onThreads.size() > 1) {
                assertEquals(1, offThreads.size());
            }
        }

        @Test
        public void testUpdateAllNullOperator() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Integer> emptyLike = Matrix.wrap(Integer.class, new Integer[][] { {}, {} });

            assertThrows(IllegalArgumentException.class, () -> matrix.updateAll((Throwables.UnaryOperator<Integer, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> matrix.updateAll((Throwables.IntBiFunction<Integer, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> emptyLike.updateAll((Throwables.UnaryOperator<Integer, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> emptyLike.updateAll((Throwables.IntBiFunction<Integer, RuntimeException>) null));
        }

        @Test
        public void testUpdateAll_UnaryOperator_WithNull() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { null, "b" }, { "c", null } });
            m.updateAll(x -> x == null ? "NULL" : x.toUpperCase());
            assertEquals("NULL", m.get(0, 0));
            assertEquals("B", m.get(0, 1));
            assertEquals("C", m.get(1, 0));
            assertEquals("NULL", m.get(1, 1));
        }

        @Test
        public void testUpdateAll_ZeroColumnsDoNotInvokeOperator() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[2][0]);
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
        public void testReplacementPredicatesMayStopBeforeVisitingEveryCell() {
            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> {
                final Matrix<Integer> byValue = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 } });
                final Matrix<Integer> byPosition = byValue.copy();
                final IllegalStateException failure = new IllegalStateException("stop");
                final List<Integer> visitedValues = new ArrayList<>();
                final List<Integer> visitedColumns = new ArrayList<>();

                assertSame(failure, assertThrows(IllegalStateException.class, () -> byValue.replaceIf(value -> {
                    visitedValues.add(value);
                    if (value == 2) {
                        throw failure;
                    }
                    return true;
                }, 10)));
                assertSame(failure, assertThrows(IllegalStateException.class, () -> byPosition.replaceIf((i, j) -> {
                    visitedColumns.add(j);
                    if (j == 1) {
                        throw failure;
                    }
                    return true;
                }, 10)));

                assertEquals(List.of(1, 2), visitedValues);
                assertEquals(List.of(0, 1), visitedColumns);
                assertArrayEquals(new Integer[] { 10, 2, 3 }, byValue.rowCopy(0));
                assertArrayEquals(new Integer[] { 10, 2, 3 }, byPosition.rowCopy(0));
            });
        }

        @Test
        public void testReplaceIf() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });

            matrix.replaceIf(x -> x % 2 == 0, 0);
            assertEquals(1, matrix.get(0, 0));
            assertEquals(0, matrix.get(0, 1));
            assertEquals(3, matrix.get(0, 2));
            assertEquals(0, matrix.get(1, 0));
            assertEquals(5, matrix.get(1, 1));
            assertEquals(0, matrix.get(1, 2));
        }

        @Test
        public void testReplaceIfWithIndices() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            matrix.replaceIf((i, j) -> i == j, 0);
            assertEquals(0, matrix.get(0, 0));
            assertEquals(2, matrix.get(0, 1));
            assertEquals(3, matrix.get(1, 0));
            assertEquals(0, matrix.get(1, 1));
        }

        @Test
        public void testReplaceIf_Shape2By3() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "A" }, { "C", "A", "D" } });
            m.replaceIf(x -> "A".equals(x), "X");
            assertEquals("X", m.get(0, 0));
            assertEquals("B", m.get(0, 1));
            assertEquals("X", m.get(0, 2));
            assertEquals("C", m.get(1, 0));
            assertEquals("X", m.get(1, 1));
            assertEquals("D", m.get(1, 2));
        }

        @Test
        public void testReplaceIf_WithIndices() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" }, { "G", "H", "I" } });
            m.replaceIf((i, j) -> i == j, "X");
            assertEquals("X", m.get(0, 0));
            assertEquals("X", m.get(1, 1));
            assertEquals("X", m.get(2, 2));
            assertEquals("B", m.get(0, 1));
        }

        @Test
        public void testReplaceIf_NoneMatch() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            m.replaceIf(x -> "Z".equals(x), "X");
            assertEquals("A", m.get(0, 0));
            assertEquals("D", m.get(1, 1));
        }

        @Test
        public void testReplaceIf_WithIndices_NoneMatch() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            m.replaceIf((i, j) -> i > 10, "X");
            assertEquals("A", m.get(0, 0));
            assertEquals("D", m.get(1, 1));
        }

        @Test
        public void testReplaceIf_PositionPredicate_UpperTriangle() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, square3());
            m.replaceIf((i, j) -> i < j, 0);
            assertEquals(1, m.get(0, 0));
            assertEquals(0, m.get(0, 1));
            assertEquals(0, m.get(0, 2));
            assertEquals(4, m.get(1, 0));
            assertEquals(5, m.get(1, 1));
            assertEquals(0, m.get(1, 2));
        }

        @Test
        public void testReplaceIfValue_TallMatrixTraversesRowMajor() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            final int[] counter = { 0 };

            m.replaceIf(value -> ++counter[0] <= 3, 9);

            assertEquals(List.of(9, 9, 9, 4, 5, 6), m.flatten());
        }

        @Test
        public void testReplaceIfIndexed_TallMatrixTraversesRowMajor() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            final int[] counter = { 0 };

            m.replaceIf((i, j) -> ++counter[0] <= 3, 9);

            assertEquals(List.of(9, 9, 9, 4, 5, 6), m.flatten());
        }

        @Test
        public void testReplaceIfVisitsDetachedRowsIndependently() {
            final Integer[] sharedRow = { 1, 2 };
            final Matrix<Integer> m = Matrix.copyOf(Integer.class, sharedRow, sharedRow);
            final int[] calls = { 0 };

            m.replaceIf(value -> {
                calls[0]++;
                return value > 0;
            }, 9);

            assertEquals(4, calls[0]);
            assertEquals(List.of(9, 9, 9, 9), m.flatten());
            assertArrayEquals(new Integer[] { 1, 2 }, sharedRow);
        }

        @Test
        public void testDiagonalAndReplaceIfNullCallbacks() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Integer> emptyLike = Matrix.wrap(Integer.class, new Integer[][] { {}, {} });

            assertThrows(IllegalArgumentException.class, () -> matrix.updateMainDiagonal((Throwables.UnaryOperator<Integer, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> matrix.updateAntiDiagonal((Throwables.UnaryOperator<Integer, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> matrix.replaceIf((Throwables.Predicate<Integer, RuntimeException>) null, 0));
            assertThrows(IllegalArgumentException.class, () -> matrix.replaceIf((Throwables.IntBiPredicate<RuntimeException>) null, 0));

            assertThrows(IllegalArgumentException.class, () -> emptyLike.updateMainDiagonal((Throwables.UnaryOperator<Integer, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> emptyLike.updateAntiDiagonal((Throwables.UnaryOperator<Integer, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> emptyLike.replaceIf((Throwables.Predicate<Integer, RuntimeException>) null, 0));
            assertThrows(IllegalArgumentException.class, () -> emptyLike.replaceIf((Throwables.IntBiPredicate<RuntimeException>) null, 0));
        }

        @Test
        public void testReplaceIf_ValuePredicate_Nulls() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "a", null, "c" }, { null, "e", null } });
            m.replaceIf(x -> x == null, "EMPTY");
            assertEquals("a", m.get(0, 0));
            assertEquals("EMPTY", m.get(0, 1));
            assertEquals("c", m.get(0, 2));
            assertEquals("EMPTY", m.get(1, 0));
        }
    }

    @Nested
    class MapTests {

        @Test
        public void testMap() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            final Matrix<Integer> result = matrix.map(x -> x * 2);
            assertEquals(2, result.get(0, 0));
            assertEquals(4, result.get(0, 1));
            assertEquals(6, result.get(1, 0));
            assertEquals(8, result.get(1, 1));
            assertEquals(1, matrix.get(0, 0)); // original unchanged
        }

        @Test
        public void testMapToDifferentType() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            final Matrix<String> result = matrix.map(Object::toString, String.class);
            assertEquals("1", result.get(0, 0));
            assertEquals("2", result.get(0, 1));
            assertEquals("3", result.get(1, 0));
            assertEquals("4", result.get(1, 1));
        }

        @Test
        public void testMap_Shape2By2() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> result = m.map(x -> x + "1");
            assertEquals("A1", result.get(0, 0));
            assertEquals("B1", result.get(0, 1));
            assertEquals("C1", result.get(1, 0));
            assertEquals("D1", result.get(1, 1));
            assertEquals("A", m.get(0, 0));
        }

        @Test
        public void testMap_WithTypeChange() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<Integer> result = m.map(x -> x.charAt(0) - 'A', Integer.class);
            assertEquals(Integer.valueOf(0), result.get(0, 0));
            assertEquals(Integer.valueOf(1), result.get(0, 1));
            assertEquals(Integer.valueOf(2), result.get(1, 0));
            assertEquals(Integer.valueOf(3), result.get(1, 1));
        }

        @Test
        public void testMap_DifferentType_IntegerToDouble() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Double> doubles = m.map(x -> x * 1.5, Double.class);
            assertEquals(1.5, doubles.get(0, 0));
            assertEquals(3.0, doubles.get(0, 1));
            assertEquals(4.5, doubles.get(1, 0));
            assertEquals(6.0, doubles.get(1, 1));
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        public void testMapNullMapper() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            assertThrows(IllegalArgumentException.class, () -> matrix.map((Throwables.UnaryOperator<Integer, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> matrix.mapToBoolean((Throwables.ToBooleanFunction<Integer, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> matrix.map((Throwables.Function) null, String.class));
        }

        @Test
        public void testMap_SingleArg_AcceptsAnyDeclaredTypeWithCanonicalStorage() {
            final Matrix<Object> m = Matrix.copyOf(Object.class, (Object[][]) new String[][] { { "x" } });
            assertSame(Object[].class, m.rowView(0).getClass());
            final Matrix<Object> widened = m.map(o -> Integer.valueOf(5));
            assertEquals(Integer.valueOf(5), widened.get(0, 0));

            final Matrix<Integer> ok = m.map(o -> Integer.valueOf(5), Integer.class);
            assertEquals(Integer.valueOf(5), ok.get(0, 0));
        }

        @Test
        public void unaryMapBinaryCompatibilityPecsCovariantBoundsAndFailFastAcrossModes() throws NoSuchMethodException {
            // Binary compatibility: 1-arg Matrix.map retains exact JVM descriptor (Throwables.UnaryOperator) -> Matrix.
            assertEquals(Matrix.class, Matrix.class.getMethod("map", Throwables.UnaryOperator.class).getReturnType());

            final Matrix<String> strings = Matrix.wrap(String.class, new String[][] { { "ab", "cde" }, { "", "f" } });
            final Matrix<String> mapped = strings.map(s -> "len=" + s.length());
            assertEquals(String.class, mapped.elementType());
            assertEquals(Matrix.wrap(String.class, new String[][] { { "len=2", "len=3" }, { "len=0", "len=1" } }), mapped);

            // 2-arg map accepts PECS Function<? super T, ? extends R, E>.
            final Throwables.Function<CharSequence, String, RuntimeException> lenLabel = cs -> "len=" + cs.length();
            assertEquals(mapped, strings.map(lenLabel, String.class));

            // Covariant map and zipWith return bounds.
            final Matrix<Integer> ints = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 } });
            final Matrix<Double> doubles = Matrix.wrap(Double.class, new Double[][] { { 3.5, 4.5 } });
            final Matrix<Number> mappedNums = ints.map(x -> Integer.valueOf(x + 10), Number.class);
            final Matrix<Number> zippedNums = mappedNums.zipWith(doubles, (a, b) -> Double.valueOf(a.doubleValue() + b));
            assertEquals(Double.valueOf(14.5), zippedNums.get(0, 0));

            // Fail-fast on throwing mapper and ArrayStoreException in both sequential and parallel modes.
            final Matrix<Integer> nums = IntMatrix.random(8, 8, new Random(7)).boxed();
            for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
                Matrices.runWithParallelMode(mode, () -> {
                    assertThrows(IllegalStateException.class, () -> nums.map(v -> {
                        throw new IllegalStateException("boom");
                    }));
                    assertThrows(IllegalStateException.class, () -> nums.mapToDouble(v -> {
                        throw new IllegalStateException("boom");
                    }));
                    @SuppressWarnings({ "rawtypes", "unchecked" })
                    final Throwables.Function rawBad = v -> "not-an-integer";
                    assertThrows(ArrayStoreException.class, () -> nums.map(rawBad, Integer.class));
                    assertThrows(IllegalStateException.class, () -> nums.zipWith(nums, (x, y) -> {
                        throw new IllegalStateException("zip boom");
                    }));
                });
            }
        }
    }

    @Nested
    class MapToBooleanTests {

        @Test
        public void testMapToBoolean() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            final BooleanMatrix result = matrix.mapToBoolean(x -> x % 2 == 0);
            assertFalse(result.get(0, 0));
            assertTrue(result.get(0, 1));
            assertFalse(result.get(1, 0));
            assertTrue(result.get(1, 1));
        }

        @Test
        public void testMapToBoolean_Strings() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "true", "false" }, { "false", "true" } });
            final BooleanMatrix result = m.mapToBoolean(Boolean::parseBoolean);
            assertTrue(result.get(0, 0));
            assertFalse(result.get(0, 1));
            assertFalse(result.get(1, 0));
            assertTrue(result.get(1, 1));
        }
    }

    @Nested
    class MapToByteTests {

        @Test
        public void testMapToByte() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            final ByteMatrix result = matrix.mapToByte(Integer::byteValue);
            assertEquals((byte) 1, result.get(0, 0));
            assertEquals((byte) 2, result.get(0, 1));
            assertEquals((byte) 3, result.get(1, 0));
            assertEquals((byte) 4, result.get(1, 1));
        }

        @Test
        public void testMapToByte_Strings() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "1", "2" }, { "3", "4" } });
            final ByteMatrix result = m.mapToByte(Byte::parseByte);
            assertEquals((byte) 1, result.get(0, 0));
            assertEquals((byte) 2, result.get(0, 1));
            assertEquals((byte) 3, result.get(1, 0));
            assertEquals((byte) 4, result.get(1, 1));
        }
    }

    @Nested
    class MapToCharTests {

        @Test
        public void testMapToChar() {
            final Matrix<String> matrix = Matrix.wrap(String.class, new String[][] { { "a", "b" }, { "c", "d" } });

            final CharMatrix result = matrix.mapToChar(s -> s.charAt(0));
            assertEquals('a', result.get(0, 0));
            assertEquals('b', result.get(0, 1));
            assertEquals('c', result.get(1, 0));
            assertEquals('d', result.get(1, 1));
        }

        @Test
        public void testMapToChar_Integers() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 65, 66 }, { 67, 68 } });
            final CharMatrix result = m.mapToChar(x -> (char) x.intValue());
            assertEquals('A', result.get(0, 0));
            assertEquals('B', result.get(0, 1));
            assertEquals('C', result.get(1, 0));
            assertEquals('D', result.get(1, 1));
        }
    }

    @Nested
    class MapToShortTests {

        @Test
        public void testMapToShort() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            final ShortMatrix result = matrix.mapToShort(Integer::shortValue);
            assertEquals((short) 1, result.get(0, 0));
            assertEquals((short) 2, result.get(0, 1));
            assertEquals((short) 3, result.get(1, 0));
            assertEquals((short) 4, result.get(1, 1));
        }

        @Test
        public void testMapToShort_Strings() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "10", "20" }, { "30", "40" } });
            final ShortMatrix result = m.mapToShort(Short::parseShort);
            assertEquals((short) 10, result.get(0, 0));
            assertEquals((short) 20, result.get(0, 1));
            assertEquals((short) 30, result.get(1, 0));
            assertEquals((short) 40, result.get(1, 1));
        }
    }

    @Nested
    class MapToIntTests {

        @Test
        public void testMapToInt() {
            final Matrix<String> matrix = Matrix.wrap(String.class, new String[][] { { "1", "12" }, { "123", "1234" } });

            final IntMatrix result = matrix.mapToInt(String::length);
            assertEquals(1, result.get(0, 0));
            assertEquals(2, result.get(0, 1));
            assertEquals(3, result.get(1, 0));
            assertEquals(4, result.get(1, 1));
        }

        @Test
        public void testMapToInt_Integers() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final IntMatrix result = m.mapToInt(x -> x * 10);
            assertEquals(10, result.get(0, 0));
            assertEquals(20, result.get(0, 1));
            assertEquals(30, result.get(1, 0));
            assertEquals(40, result.get(1, 1));
        }
    }

    @Nested
    class MapToLongTests {

        @Test
        public void testMapToLong() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            final LongMatrix result = matrix.mapToLong(Integer::longValue);
            assertEquals(1L, result.get(0, 0));
            assertEquals(2L, result.get(0, 1));
            assertEquals(3L, result.get(1, 0));
            assertEquals(4L, result.get(1, 1));
        }

        @Test
        public void testMapToLong_Strings() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "100", "200" }, { "300", "400" } });
            final LongMatrix result = m.mapToLong(Long::parseLong);
            assertEquals(100L, result.get(0, 0));
            assertEquals(200L, result.get(0, 1));
            assertEquals(300L, result.get(1, 0));
            assertEquals(400L, result.get(1, 1));
        }
    }

    @Nested
    class MapToFloatTests {

        @Test
        public void testMapToFloat() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            final FloatMatrix result = matrix.mapToFloat(Integer::floatValue);
            assertEquals(1.0f, result.get(0, 0));
            assertEquals(2.0f, result.get(0, 1));
            assertEquals(3.0f, result.get(1, 0));
            assertEquals(4.0f, result.get(1, 1));
        }

        @Test
        public void testMapToFloat_Strings() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "1.5", "2.5" }, { "3.5", "4.5" } });
            final FloatMatrix result = m.mapToFloat(Float::parseFloat);
            assertEquals(1.5f, result.get(0, 0), 0.001f);
            assertEquals(2.5f, result.get(0, 1), 0.001f);
            assertEquals(3.5f, result.get(1, 0), 0.001f);
            assertEquals(4.5f, result.get(1, 1), 0.001f);
        }
    }

    @Nested
    class MapToDoubleTests {

        @Test
        public void testMapToDouble() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            final DoubleMatrix result = matrix.mapToDouble(Integer::doubleValue);
            assertEquals(1.0, result.get(0, 0));
            assertEquals(2.0, result.get(0, 1));
            assertEquals(3.0, result.get(1, 0));
            assertEquals(4.0, result.get(1, 1));
        }

        @Test
        public void testMapToDouble_Strings() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "1.5", "2.5" }, { "3.5", "4.5" } });
            final DoubleMatrix result = m.mapToDouble(Double::parseDouble);
            assertEquals(1.5, result.get(0, 0), 0.001);
            assertEquals(2.5, result.get(0, 1), 0.001);
            assertEquals(3.5, result.get(1, 0), 0.001);
            assertEquals(4.5, result.get(1, 1), 0.001);
        }
    }

    @Nested
    class FillTests {

        @Test
        public void testFill() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            matrix.fill(0);
            assertEquals(0, matrix.get(0, 0));
            assertEquals(0, matrix.get(0, 1));
            assertEquals(0, matrix.get(1, 0));
            assertEquals(0, matrix.get(1, 1));
        }

        @Test
        public void testFill_WithValue() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            m.fill("X");
            for (int i = 0; i < m.rowCount(); i++) {
                for (int j = 0; j < m.columnCount(); j++) {
                    assertEquals("X", m.get(i, j));
                }
            }
        }

        @Test
        public void testFill_SingleValue_Null() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            m.fill(null);
            assertNull(m.get(0, 0));
            assertNull(m.get(0, 1));
            assertNull(m.get(1, 0));
            assertNull(m.get(1, 1));
        }
    }

    @Nested
    class CopyFromTests {

        @Test
        public void testCopyFrom() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });

            final Integer[][] patch = { { 7, 8 } };
            matrix.copyFrom(patch);
            assertEquals(7, matrix.get(0, 0));
            assertEquals(8, matrix.get(0, 1));
            assertEquals(3, matrix.get(0, 2)); // unchanged
            assertEquals(4, matrix.get(1, 0)); // unchanged
        }

        @Test
        public void testCopyFromWithPosition() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());

            final Integer[][] patch = { { 10, 11 }, { 12, 13 } };
            matrix.copyFrom(1, 1, patch);
            assertEquals(1, matrix.get(0, 0)); // unchanged
            assertEquals(10, matrix.get(1, 1));
            assertEquals(11, matrix.get(1, 2));
            assertEquals(12, matrix.get(2, 1));
            assertEquals(13, matrix.get(2, 2));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testCopyFromWidensStorageWhenNeeded() {
            final Matrix<Number> matrix = Matrix.<Number> wrap(new Double[][] { { 1D, 1D } });
            matrix.rowView(0);

            matrix.fill(2.5d);
            assertEquals(2.5d, matrix.get(0, 0).doubleValue(), 0.000001d);
            assertEquals(2.5d, matrix.get(0, 1).doubleValue(), 0.000001d);

            matrix.copyFrom(new Number[][] { { 3.5d, 4.5d } });
            assertEquals(3.5d, matrix.get(0, 0).doubleValue(), 0.000001d);
            assertEquals(4.5d, matrix.get(0, 1).doubleValue(), 0.000001d);
        }

        @Test
        public void testCopyFrom_LargerSource() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final String[][] largeSource = { { "X", "Y", "Z" }, { "W", "V", "U" }, { "T", "S", "R" } };
            m.copyFrom(largeSource);
            assertEquals("X", m.get(0, 0));
            assertEquals("Y", m.get(0, 1));
            assertEquals("W", m.get(1, 0));
            assertEquals("V", m.get(1, 1));
        }

        @Test
        public void testCopyFrom_AtEdgePosition() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final String[][] patch = { { "X", "Y" } };
            m.copyFrom(1, 0, patch);
            assertEquals("A", m.get(0, 0));
            assertEquals("X", m.get(1, 0));
            assertEquals("Y", m.get(1, 1));
        }

        @Test
        public void testCopyFrom_FullOverwrite() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "x", "x" }, { "x", "x" } });
            m.copyFrom(new String[][] { { "a", "b" }, { "c", "d" } });
            assertEquals("a", m.get(0, 0));
            assertEquals("b", m.get(0, 1));
            assertEquals("c", m.get(1, 0));
            assertEquals("d", m.get(1, 1));
        }

        @Test
        public void testCopyFrom_EmptySource() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            m.copyFrom(new String[0][0]);
            assertEquals("A", m.get(0, 0));
            assertEquals("D", m.get(1, 1));
        }

        @Test
        public void testCopyFrom_AtBoundary() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "A", "A" }, { "A", "A", "A" }, { "A", "A", "A" } });
            m.copyFrom(2, 2, new String[][] { { "X" } });
            assertEquals("A", m.get(0, 0));
            assertEquals("X", m.get(2, 2));
        }

        @Test
        public void testBoundedCopySnapshotsPreserveOverlappingSourceValuesAndNoOpValidation() {
            final Matrix<String> matrix = Matrix.wrap(String.class, new String[][] { { "a", "b", "c" }, { "d", "e", "f" }, { "g", "h", "i" } });
            matrix.copyFrom(1, 1, new String[][] { matrix.rowView(0), matrix.rowView(1), matrix.rowView(2) });
            assertArrayEquals(new String[] { "d", "a", "b" }, matrix.rowView(1));
            assertArrayEquals(new String[] { "g", "d", "e" }, matrix.rowView(2));

            final Matrix<String> beforeNoOps = matrix.copy();
            matrix.copyFrom(matrix.rowCount(), 0, new String[][] { matrix.rowView(0) });
            matrix.copyFrom(0, matrix.columnCount(), new String[][] { matrix.rowView(0) });
            matrix.copyFrom(0, 0, new String[0][]);
            assertEquals(beforeNoOps, matrix);
            assertThrows(IllegalArgumentException.class, () -> matrix.copyFrom(matrix.rowCount(), 0, null));
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.copyFrom(-1, 0, null));

            final Matrix<String> diagonal = Matrix.wrap(String.class, new String[][] { { "a", "b", "c" }, { "d", "e", "f" }, { "g", "h", "i" } });
            diagonal.setAntiDiagonal(diagonal.rowView(0));
            assertArrayEquals(new String[] { "a", "b", "c" }, diagonal.antiDiagonalCopy());
            final Matrix<String> tall = Matrix.wrap(String.class, new String[][] { { "a", "b" }, { "c", "d" }, { "e", "f" } });
            tall.setAntiDiagonal(tall.rowView(2));
            assertArrayEquals(new String[] { "e", "f" }, tall.antiDiagonalCopy());
            assertArrayEquals(new String[] { "e", "f" }, tall.rowView(2));
        }

        @ParameterizedTest
        @CsvSource({ "-1, 0", "3, 0", "0, -1", "0, 3" })
        public void testCopyFrom_RejectsOffsetsOutsideDestination(final int row, final int column) {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            assertThrows(IndexOutOfBoundsException.class, () -> matrix.copyFrom(row, column, new Integer[][] { { 1 } }));
            assertEquals(Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } }), matrix);
        }
    }

    @Nested
    class CopyTests {

        @Test
        public void testCopy() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            final Matrix<Integer> copy = matrix.copy();
            assertEquals(matrix.get(0, 0), copy.get(0, 0));
            assertEquals(matrix.get(1, 1), copy.get(1, 1));

            copy.set(0, 0, 10);
            assertEquals(1, matrix.get(0, 0)); // original unchanged
            assertEquals(10, copy.get(0, 0));
        }

        @Test
        public void testCopy_Shape2By2() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> copy = m.copy();
            assertEquals(m.rowCount(), copy.rowCount());
            assertEquals(m.columnCount(), copy.columnCount());
            assertEquals("A", copy.get(0, 0));

            copy.set(0, 0, "X");
            assertEquals("A", m.get(0, 0));
            assertEquals("X", copy.get(0, 0));
        }

        @Test
        public void testCopy_EmptyMatrix() {
            final Matrix<String> empty = Matrix.wrap(String.class, new String[0][0]);
            final Matrix<String> copy = empty.copy();
            assertTrue(copy.isEmpty());
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testCompleteRowCopiesWidenCovariantStorageAndDetachRows() {
            final Number[][] mixed = { new Integer[] { 1 }, new Double[] { 2.5 } };
            final Matrix<Number> source = new Matrix<>(mixed);
            final Matrix<Number> zeroWidth = Matrix.empty(Number.class).resize(2, 0);

            for (final Matrix<Number> result : List.of(source.copy(), source.copyRows(0, 1), source.copyRegion(0, 2, 0, 1), source.flipVertically(),
                    source.reshapeAndPad(3, 1), source.resize(3, 1), source.pad(1, 0, 0, 0), source.repeatElements(2, 1), source.repeatMatrix(2, 1),
                    source.stackVertically(source, Number.class), source.stackHorizontally(zeroWidth, Number.class),
                    zeroWidth.stackHorizontally(source, Number.class))) {
                for (int row = 0; row < result.rowCount(); row++) {
                    assertSame(Number[].class, result.rowView(row).getClass());
                    result.set(row, 0, 3L);
                }
                assertArrayEquals(new Number[] { 1, 2.5 }, source.columnCopy(0));
            }

            final Integer[] empty = new Integer[0];
            final Matrix<Number> widened = Matrix.copyOf(Number.class, empty, empty);
            assertSame(Number[].class, widened.rowView(0).getClass());
            assertNotSame(widened.rowView(0), widened.rowView(1));

            final Matrix<Number> detached = zeroWidth.copy();
            assertNotSame(zeroWidth.rowView(0), detached.rowView(0));
            assertNotSame(detached.rowView(0), detached.rowView(1));
            assertEquals(5, Matrix.empty(Number.class, 5).copy().columnCount());
        }
    }

    @Nested
    class CopyRowsTests {

        @Test
        public void testCopyRows() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });

            final Matrix<Integer> copy = matrix.copyRows(0, 2);
            assertEquals(2, copy.rowCount());
            assertEquals(2, copy.columnCount());
            assertEquals(1, copy.get(0, 0));
            assertEquals(4, copy.get(1, 1));
        }

        @Test
        public void testCopyRows_Shape3By3() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" }, { "G", "H", "I" } });
            final Matrix<String> subset = m.copyRows(1, 3);
            assertEquals(2, subset.rowCount());
            assertEquals(3, subset.columnCount());
            assertEquals("D", subset.get(0, 0));
            assertEquals("I", subset.get(1, 2));
        }

        @Test
        public void testCopyRangesWithZeroRowsPreserveRequestedColumns() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, square3());

            final Matrix<Integer> empty = m.copyRows(0, 0);
            assertEquals(0, empty.rowCount());
            assertEquals(3, empty.columnCount());

            final Matrix<Integer> emptyRows = m.copyRegion(1, 1, 0, 3);
            assertEquals(0, emptyRows.rowCount());
            assertEquals(3, emptyRows.columnCount());

            final Matrix<Integer> emptyCols = m.copyRegion(0, 3, 1, 1);
            assertEquals(3, emptyCols.rowCount());
            assertEquals(0, emptyCols.columnCount());
        }

        @Test
        public void testCopy_SingleRow() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" } });
            final Matrix<String> copy = m.copyRows(0, 1);
            assertEquals(1, copy.rowCount());
            assertEquals(3, copy.columnCount());
            assertEquals("A", copy.get(0, 0));
        }

        @Test
        public void testCopyRows_SingleRow() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" }, { "E", "F" } });
            final Matrix<String> subset = m.copyRows(1, 2);

            assertEquals(1, subset.rowCount());
            assertEquals(2, subset.columnCount());
            assertEquals("C", subset.get(0, 0));
        }

        @ParameterizedTest
        @CsvSource({ "-1, 2", "0, 3", "2, 1" })
        public void testCopyRows_OutOfBounds(final int from, final int to) {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.copyRows(from, to));
        }
    }

    @Nested
    class CopyRegionTests {

        @Test
        public void testCopyRegion() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());

            final Matrix<Integer> copy = matrix.copyRegion(1, 3, 1, 3);
            assertEquals(2, copy.rowCount());
            assertEquals(2, copy.columnCount());
            assertEquals(5, copy.get(0, 0));
            assertEquals(6, copy.get(0, 1));
            assertEquals(8, copy.get(1, 0));
            assertEquals(9, copy.get(1, 1));
        }

        @Test
        public void testCopyRegion_Strings() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" }, { "G", "H", "I" } });
            final Matrix<String> submatrix = m.copyRegion(0, 2, 1, 3);

            assertEquals(2, submatrix.rowCount());
            assertEquals(2, submatrix.columnCount());
            assertEquals("B", submatrix.get(0, 0));
            assertEquals("C", submatrix.get(0, 1));
            assertEquals("E", submatrix.get(1, 0));
            assertEquals("F", submatrix.get(1, 1));
        }

        @Test
        public void testCopy_SingleElement() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> copy = m.copyRegion(0, 1, 0, 1);
            assertEquals(1, copy.rowCount());
            assertEquals(1, copy.columnCount());
            assertEquals("A", copy.get(0, 0));
        }

        @Test
        public void testCopyRegion_SingleElement() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> single = m.copyRegion(1, 2, 1, 2);

            assertEquals(1, single.rowCount());
            assertEquals(1, single.columnCount());
            assertEquals("D", single.get(0, 0));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testCopyRegionAndStackHorizontally_ResultRowsIndependentAndExactlyTyped() {
            final Matrix<Number> legacy = Matrix.wrap(new Number[][] { new Integer[] { 1, 2 }, new Integer[] { 3, 4 }, new Integer[] { 5, 6 } });

            final Matrix<Number> zeroWidth = legacy.copyRegion(0, 3, 1, 1);
            assertEquals(3, zeroWidth.rowCount());
            assertEquals(0, zeroWidth.columnCount());
            assertNotSame(zeroWidth.rowView(0), zeroWidth.rowView(1));
            assertNotSame(zeroWidth.rowView(1), zeroWidth.rowView(2));

            final Matrix<Number> region = legacy.copyRegion(1, 3, 0, 2);
            assertEquals(Number[].class, region.rowView(0).getClass());
            region.set(0, 0, 2.5d);
            assertEquals(3, legacy.get(1, 0));

            final Matrix<Number> stacked = legacy.stackHorizontally(legacy, Number.class);
            assertEquals(4, stacked.columnCount());
            assertNotSame(stacked.rowView(0), stacked.rowView(1));
            assertEquals(Number[].class, stacked.rowView(2).getClass());
            stacked.set(2, 3, 7.5d);
            assertArrayEquals(new Number[] { 5, 6, 5, 7.5d }, stacked.rowCopy(2));
            assertArrayEquals(new Number[] { 5, 6 }, legacy.rowCopy(2));
        }

        @ParameterizedTest
        @CsvSource({ "0, 2, -1, 2", "0, 2, 0, 3" })
        public void testCopyRegion_OutOfBounds(final int fromRow, final int toRow, final int fromCol, final int toCol) {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.copyRegion(fromRow, toRow, fromCol, toCol));
        }
    }

    @Nested
    class ResizeTests {

        @Test
        public void testResize_Expand() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "a", "b" }, { "c", "d" } });
            final Matrix<String> resized = m.resize(3, 3);
            assertEquals(3, resized.rowCount());
            assertEquals(3, resized.columnCount());
            assertEquals("a", resized.get(0, 0));
            assertEquals("b", resized.get(0, 1));
            assertNull(resized.get(0, 2));
            assertEquals("c", resized.get(1, 0));
            assertNull(resized.get(2, 0));
            assertNull(resized.get(2, 2));
        }

        @Test
        public void testResize_Shrink() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "a", "b", "c" }, { "d", "e", "f" }, { "g", "h", "i" } });
            final Matrix<String> resized = m.resize(2, 2);
            assertEquals(2, resized.rowCount());
            assertEquals(2, resized.columnCount());
            assertEquals("a", resized.get(0, 0));
            assertEquals("b", resized.get(0, 1));
            assertEquals("d", resized.get(1, 0));
            assertEquals("e", resized.get(1, 1));
        }

        @Test
        public void testResize_WithDefaultValue() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1 } });
            final Matrix<Integer> resized = m.resize(2, 3, 0);
            assertEquals(2, resized.rowCount());
            assertEquals(3, resized.columnCount());
            assertEquals(1, resized.get(0, 0));
            assertEquals(0, resized.get(0, 1));
            assertEquals(0, resized.get(0, 2));
            assertEquals(0, resized.get(1, 0));
            assertEquals(0, resized.get(1, 1));
            assertEquals(0, resized.get(1, 2));
        }

        @Test
        public void testResize_SameSize() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Integer> resized = m.resize(2, 2);
            assertEquals(2, resized.rowCount());
            assertEquals(1, resized.get(0, 0));
            assertEquals(4, resized.get(1, 1));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testResizeWithDefaultValue_WidensHeterogeneousRowsBeforeFilling() {
            final Matrix<Object> m = Matrix.wrap(new Object[] { 1 }, new Integer[] { 2 });

            final Matrix<Object> resized = m.resize(2, 2, "x");

            assertEquals(1, resized.get(0, 0));
            assertEquals("x", resized.get(0, 1));
            assertEquals(2, resized.get(1, 0));
            assertEquals("x", resized.get(1, 1));
            assertEquals(Object.class, resized.rowView(0).getClass().getComponentType());
            assertEquals(Object.class, resized.rowView(1).getClass().getComponentType());
        }

        @Test
        public void testResize_Smaller_NonSquare() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" } });
            final Matrix<String> result = m.resize(1, 2);
            assertEquals(1, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals("A", result.get(0, 0));
            assertEquals("B", result.get(0, 1));
        }

        @Test
        public void testResize_LargerRows_SmallerCols() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> result = m.resize(3, 1, "X");
            assertEquals(3, result.rowCount());
            assertEquals(1, result.columnCount());
            assertEquals("A", result.get(0, 0));
            assertEquals("C", result.get(1, 0));
            assertEquals("X", result.get(2, 0));
        }

        @Test
        public void testResize_ToEmpty() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "a", "b" }, { "c", "d" } });
            final Matrix<String> resized = m.resize(0, 0);
            assertEquals(0, resized.rowCount());
            assertTrue(resized.isEmpty());
        }

        @Test
        public void testResize_GrowsRowsWhileTrimmingColumns() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            assertEquals(Matrix.wrap(Integer.class, new Integer[][] { { 1 }, { 3 }, { 9 } }), matrix.resize(3, 1, 9));
            assertEquals(Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } }), matrix);
        }

        @Test
        public void testResize_NegativeThrows() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "a" } });
            assertThrows(IllegalArgumentException.class, () -> m.resize(-1, 1));
            assertThrows(IllegalArgumentException.class, () -> m.resize(1, -1));
            assertThrows(IllegalArgumentException.class, () -> m.resize(-1, 3, "X"));
            assertThrows(IllegalArgumentException.class, () -> m.resize(3, -1, "X"));
        }

        @Test
        public void testResizingAndPaddingCopyOnlyTheRetainedRectangleAndAllocateIndependentRows() {
            for (int height = 0; height <= 3; height++) {
                for (int width = 0; width <= 3; width++) {
                    final Matrix<Object> source = Matrix.empty(Object.class).resize(height, width);
                    source.updateAll((i, j) -> (i + j) % 2 == 0 ? new Object() : null);
                    for (final Object fill : new Object[] { null, new Object() }) {
                        for (int rows = 0; rows <= 4; rows++) {
                            for (int cols = 0; cols <= 4; cols++) {
                                checkLayout(source, source.resize(rows, cols, fill), rows, cols, 0, 0, fill);
                            }
                        }
                        // Toggle each edge independently, using different amounts for opposite edges.
                        for (int mask = 0; mask < 16; mask++) {
                            final int top = mask & 1;
                            final int bottom = mask & 2;
                            final int left = (mask >>> 2) & 1;
                            final int right = (mask >>> 2) & 2;
                            checkLayout(source, source.pad(top, bottom, left, right, fill), height + top + bottom, width + left + right, top, left, fill);
                        }
                    }
                }
            }
        }

        private static void checkLayout(final Matrix<Object> source, final Matrix<Object> result, final int rows, final int cols, final int top, final int left,
                final Object fill) {
            assertEquals(rows, result.rowCount());
            assertEquals(cols, result.columnCount());
            final IdentityHashMap<Object[], Boolean> seen = new IdentityHashMap<>();
            for (int i = 0; i < source.rowCount(); i++) {
                seen.put(source.rowView(i), true);
            }
            for (int i = 0; i < rows; i++) {
                assertNull(seen.put(result.rowView(i), true));
                for (int j = 0; j < cols; j++) {
                    final boolean retained = i >= top && i - top < source.rowCount() && j >= left && j - left < source.columnCount();
                    assertSame(retained ? source.get(i - top, j - left) : fill, result.get(i, j));
                }
            }
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testAnIncompatibleFillIsRejectedOnlyWhenTheResultNeedsIt() {
            final Matrix<Number> narrow = new Matrix<>(new Integer[2][0]);
            assertEquals(4, narrow.pad(1, 1, 0, 0, 2.5).rowCount());
            assertEquals(3, narrow.resize(0, 3, 2.5).columnCount());
            assertThrows(ArrayStoreException.class, () -> narrow.pad(0, 0, 1, 0, 2.5));
            assertThrows(ArrayStoreException.class, () -> narrow.resize(1, 1, 2.5));
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        public void resizeFailsFastOnIncompatibleDefaultBeforeHugeAllocation() {
            final Matrix<Integer> base = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

            // Adding 0 cells with an incompatible defaultValue must succeed (documented contract).
            final Matrix<Integer> shrunk = ((Matrix) base).resize(2, 0, "not-an-int");
            assertEquals(2, shrunk.rowCount());
            assertEquals(0, shrunk.columnCount());

            // Adding cells with an incompatible defaultValue must throw ArrayStoreException immediately without huge allocation.
            if (threads != null) {
                assertThrows(ArrayStoreException.class, () -> ((Matrix) base).resize(3, 2, "bad"));
                final long resizeAlloc = allocatedBytes(threads,
                        () -> assertThrows(ArrayStoreException.class, () -> ((Matrix) base).resize(50_000, 100, "bad")));
                assertTrue(resizeAlloc < 65_536, "Matrix.resize allocated too much before ArrayStoreException: " + resizeAlloc);
            } else {
                assertThrows(ArrayStoreException.class, () -> ((Matrix) base).resize(100, 100, "bad"));
            }
        }
    }

    @Nested
    class PadTests {

        @Test
        public void testPadDirectional() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            final Matrix<Integer> extended = matrix.pad(1, 1, 1, 1, 0);
            assertEquals(4, extended.rowCount());
            assertEquals(4, extended.columnCount());
            assertEquals(0, extended.get(0, 0));
            assertEquals(1, extended.get(1, 1));
            assertEquals(4, extended.get(2, 2));
            assertEquals(0, extended.get(3, 3));
        }

        @Test
        public void testPad_Directional() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" }, { "G", "H", "I" } });
            final Matrix<String> extended = m.pad(1, 1, 2, 2);
            assertEquals(5, extended.rowCount());
            assertEquals(7, extended.columnCount());
            assertEquals("A", extended.get(1, 2));
            assertEquals("F", extended.get(2, 4));
            assertNull(extended.get(0, 0));
        }

        @Test
        public void testPad_DirectionalWithDefault() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" }, { "G", "H", "I" } });
            final Matrix<String> extended = m.pad(1, 1, 1, 1, "X");
            assertEquals(5, extended.rowCount());
            assertEquals(5, extended.columnCount());
            assertEquals("A", extended.get(1, 1));
            assertEquals("X", extended.get(0, 0));
            assertEquals("X", extended.get(4, 4));
        }

        @Test
        public void testPad_WithOnlyUp() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> extended = m.pad(2, 0, 0, 0, "X");
            assertEquals(4, extended.rowCount());
            assertEquals(2, extended.columnCount());
            assertEquals("X", extended.get(0, 0));
            assertEquals("X", extended.get(1, 0));
            assertEquals("A", extended.get(2, 0));
        }

        @Test
        public void testPad_WithOnlyLeft() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> extended = m.pad(0, 0, 2, 0, "X");
            assertEquals(2, extended.rowCount());
            assertEquals(4, extended.columnCount());
            assertEquals("X", extended.get(0, 0));
            assertEquals("X", extended.get(0, 1));
            assertEquals("A", extended.get(0, 2));
        }

        @Test
        public void testPad_AllZeros() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> result = m.pad(0, 0, 0, 0);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals("A", result.get(0, 0));
            assertEquals("D", result.get(1, 1));
        }

        @Test
        public void testPadRepeatAndFlatten_PreservesNulls() {
            final Matrix<String> matrix = Matrix.wrap(String.class, new String[][] { { "a", null } });

            final Matrix<String> extended = matrix.pad(0, 1, 1, 1, null);
            final Matrix<String> repeatedElements = matrix.repeatElements(1, 2);
            final Matrix<String> repeatedMatrix = matrix.repeatMatrix(2, 1);

            assertNull(extended.get(0, 0));
            assertNull(extended.get(0, 2));
            assertNull(extended.get(1, 1));
            assertNull(repeatedElements.get(0, 2));
            assertNull(repeatedElements.get(0, 3));
            assertNull(repeatedMatrix.get(1, 1));
            assertEquals(Arrays.asList("a", null), matrix.flatten());
        }

        @Test
        public void testPad_SingleAxisFillPreservesExistingValues() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            assertEquals(Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 9 }, { 3, 4, 9 } }), matrix.pad(0, 0, 0, 1, 9));
            assertEquals(Matrix.wrap(Integer.class, new Integer[][] { { 9, 1, 2 }, { 9, 3, 4 } }), matrix.pad(0, 0, 1, 0, 9));
            assertEquals(Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 9, 9 } }), matrix.pad(0, 1, 0, 0, 9));
            final Matrix<Integer> copy = matrix.pad(0, 0, 0, 0, 9);
            assertEquals(matrix, copy);
            assertNotSame(matrix, copy);
        }

        @Test
        public void testPad_DirectionalWithNegativeValues() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertThrows(IllegalArgumentException.class, () -> m.pad(-1, 1, 1, 1, "X"));
        }

        @ParameterizedTest
        @CsvSource({ "-1, 0, 0, 0", "0, -1, 0, 0", "0, 0, -1, 0", "0, 0, 0, -1", "2147483647, 0, 0, 0", "0, 0, 0, 2147483647" })
        public void testPad_RejectsNegativeOrOverflowingDimensions(final int top, final int bottom, final int left, final int right) {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            assertThrows(IllegalArgumentException.class, () -> matrix.pad(top, bottom, left, right));
            assertEquals(Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } }), matrix);
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        public void padFailsFastOnIncompatibleDefaultBeforeHugeAllocation() {
            final Matrix<Integer> base = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

            // Adding 0 cells with an incompatible defaultValue must succeed (documented contract).
            final Matrix<Integer> paddedEmpty = ((Matrix) Matrix.empty(Integer.class)).pad(0, 5, 0, 0, "not-an-int");
            assertEquals(5, paddedEmpty.rowCount());
            assertEquals(0, paddedEmpty.columnCount());

            // Adding cells with an incompatible defaultValue must throw ArrayStoreException immediately without huge allocation.
            if (threads != null) {
                assertThrows(ArrayStoreException.class, () -> ((Matrix) base).pad(0, 1, 0, 1, "bad"));
                final long padAlloc = allocatedBytes(threads,
                        () -> assertThrows(ArrayStoreException.class, () -> ((Matrix) base).pad(0, 50_000, 0, 100, "bad")));
                assertTrue(padAlloc < 65_536, "Matrix.pad allocated too much before ArrayStoreException: " + padAlloc);
            } else {
                assertThrows(ArrayStoreException.class, () -> ((Matrix) base).pad(0, 100, 0, 100, "bad"));
            }
        }
    }

    @Nested
    class FlipHorizontallyInPlaceTests {

        @Test
        public void testFlipHorizontallyInPlace() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });

            matrix.flipHorizontallyInPlace();
            assertEquals(3, matrix.get(0, 0));
            assertEquals(2, matrix.get(0, 1));
            assertEquals(1, matrix.get(0, 2));
            assertEquals(6, matrix.get(1, 0));
            assertEquals(5, matrix.get(1, 1));
            assertEquals(4, matrix.get(1, 2));
        }

        @Test
        public void testFlipHorizontallyInPlace_Strings() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" } });
            m.flipHorizontallyInPlace();
            assertEquals("C", m.get(0, 0));
            assertEquals("B", m.get(0, 1));
            assertEquals("A", m.get(0, 2));
            assertEquals("F", m.get(1, 0));
            assertEquals("E", m.get(1, 1));
            assertEquals("D", m.get(1, 2));
        }

        @Test
        public void testHorizontalInPlaceFlipOnDetachedRowsDoesNotMutateSource() {
            final Integer[] sharedRow = { 1, 2, 3 };
            final Matrix<Integer> m = Matrix.copyOf(Integer.class, sharedRow, sharedRow);

            m.flipHorizontallyInPlace();

            assertArrayEquals(new Integer[] { 3, 2, 1 }, m.rowCopy(0));
            assertArrayEquals(new Integer[] { 3, 2, 1 }, m.rowCopy(1));
            assertArrayEquals(new Integer[] { 1, 2, 3 }, sharedRow);
        }

        @Test
        public void testFlipHorizontallyInPlace_SingleColumn() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A" }, { "B" }, { "C" } });
            m.flipHorizontallyInPlace();
            assertEquals("A", m.get(0, 0));
            assertEquals("B", m.get(1, 0));
            assertEquals("C", m.get(2, 0));
        }
    }

    @Nested
    class FlipHorizontallyTests {

        @Test
        public void testFlipHorizontally() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });

            final Matrix<Integer> flipped = matrix.flipHorizontally();
            assertEquals(3, flipped.get(0, 0));
            assertEquals(2, flipped.get(0, 1));
            assertEquals(1, flipped.get(0, 2));
            assertEquals(6, flipped.get(1, 0));
            assertEquals(5, flipped.get(1, 1));
            assertEquals(4, flipped.get(1, 2));
            assertEquals(1, matrix.get(0, 0)); // Original unchanged
        }

        @Test
        public void testFlipHorizontally_Strings() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" } });
            final Matrix<String> flipped = m.flipHorizontally();

            assertEquals("C", flipped.get(0, 0));
            assertEquals("B", flipped.get(0, 1));
            assertEquals("A", flipped.get(0, 2));
            assertEquals("F", flipped.get(1, 0));
            assertEquals("A", m.get(0, 0)); // Original unchanged
        }
    }

    @Nested
    class FlipVerticallyTests {

        @Test
        public void testFlipVertically() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });

            final Matrix<Integer> flipped = matrix.flipVertically();
            assertEquals(5, flipped.get(0, 0));
            assertEquals(6, flipped.get(0, 1));
            assertEquals(3, flipped.get(1, 0));
            assertEquals(4, flipped.get(1, 1));
            assertEquals(1, flipped.get(2, 0));
            assertEquals(2, flipped.get(2, 1));
            assertEquals(1, matrix.get(0, 0)); // Original unchanged
        }

        @Test
        public void testFlipVertically_Strings() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" }, { "E", "F" } });
            final Matrix<String> flipped = m.flipVertically();

            assertEquals("E", flipped.get(0, 0));
            assertEquals("F", flipped.get(0, 1));
            assertEquals("C", flipped.get(1, 0));
            assertEquals("A", flipped.get(2, 0));
            assertEquals("A", m.get(0, 0)); // Original unchanged
        }
    }

    @Nested
    class Rotate90Tests {

        @Test
        public void testRotate90() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });

            final Matrix<Integer> rotated = matrix.rotate90();
            assertEquals(2, rotated.rowCount());
            assertEquals(3, rotated.columnCount());
            assertEquals(5, rotated.get(0, 0));
            assertEquals(3, rotated.get(0, 1));
            assertEquals(1, rotated.get(0, 2));
            assertEquals(6, rotated.get(1, 0));
        }

        @Test
        public void testRotate90_Shape2By2() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> rotated = m.rotate90();
            assertEquals(2, rotated.rowCount());
            assertEquals(2, rotated.columnCount());
            assertEquals("C", rotated.get(0, 0));
            assertEquals("A", rotated.get(0, 1));
            assertEquals("D", rotated.get(1, 0));
            assertEquals("B", rotated.get(1, 1));
        }

        @Test
        public void testChainedOperations() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            final Matrix<Integer> result = m.map(x -> x * 2).map(x -> x + 1).transpose().rotate90();

            assertNotNull(result);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
        }

        @Test
        public void testRotate90_NonSquare_RowsLessThanCols() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" } });
            final Matrix<String> rotated = m.rotate90();
            assertEquals(3, rotated.rowCount());
            assertEquals(1, rotated.columnCount());
            assertEquals("A", rotated.get(0, 0));
            assertEquals("B", rotated.get(1, 0));
            assertEquals("C", rotated.get(2, 0));
        }

        @Test
        public void testRotate90_Strings() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" } });
            final Matrix<String> rotated = m.rotate90();

            assertEquals(3, rotated.rowCount());
            assertEquals(2, rotated.columnCount());
            assertEquals("D", rotated.get(0, 0));
            assertEquals("A", rotated.get(0, 1));
            assertEquals("F", rotated.get(2, 0));
            assertEquals("C", rotated.get(2, 1));
        }
    }

    @Nested
    class Rotate180Tests {

        @Test
        public void testRotate180() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });

            final Matrix<Integer> rotated = matrix.rotate180();
            assertEquals(6, rotated.get(0, 0));
            assertEquals(5, rotated.get(0, 1));
            assertEquals(4, rotated.get(0, 2));
            assertEquals(3, rotated.get(1, 0));
            assertEquals(2, rotated.get(1, 1));
            assertEquals(1, rotated.get(1, 2));
        }

        @Test
        public void testRotate180_Shape2By2() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> rotated = m.rotate180();
            assertEquals(2, rotated.rowCount());
            assertEquals(2, rotated.columnCount());
            assertEquals("D", rotated.get(0, 0));
            assertEquals("C", rotated.get(0, 1));
            assertEquals("B", rotated.get(1, 0));
            assertEquals("A", rotated.get(1, 1));
        }
    }

    @Nested
    class Rotate270Tests {

        @Test
        public void testRotate270() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });

            final Matrix<Integer> rotated = matrix.rotate270();
            assertEquals(2, rotated.rowCount());
            assertEquals(3, rotated.columnCount());
            assertEquals(2, rotated.get(0, 0));
            assertEquals(4, rotated.get(0, 1));
            assertEquals(6, rotated.get(0, 2));
            assertEquals(1, rotated.get(1, 0));
        }

        @Test
        public void testRotate270_Shape2By2() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> rotated = m.rotate270();
            assertEquals(2, rotated.rowCount());
            assertEquals(2, rotated.columnCount());
            assertEquals("B", rotated.get(0, 0));
            assertEquals("D", rotated.get(0, 1));
            assertEquals("A", rotated.get(1, 0));
            assertEquals("C", rotated.get(1, 1));
        }

        @Test
        public void testRotate270_NonSquare_RowsLessThanCols() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" } });
            final Matrix<String> rotated = m.rotate270();
            assertEquals(3, rotated.rowCount());
            assertEquals(1, rotated.columnCount());
            assertEquals("C", rotated.get(0, 0));
            assertEquals("B", rotated.get(1, 0));
            assertEquals("A", rotated.get(2, 0));
        }

        @Test
        public void testRotate270_Strings() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" } });
            final Matrix<String> rotated = m.rotate270();

            assertEquals(3, rotated.rowCount());
            assertEquals(2, rotated.columnCount());
            assertEquals("C", rotated.get(0, 0));
            assertEquals("F", rotated.get(0, 1));
            assertEquals("A", rotated.get(2, 0));
            assertEquals("D", rotated.get(2, 1));
        }
    }

    @Nested
    class TransposeTests {

        @Test
        public void testTranspose() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });

            final Matrix<Integer> transposed = matrix.transpose();
            assertEquals(3, transposed.rowCount());
            assertEquals(2, transposed.columnCount());
            assertEquals(1, transposed.get(0, 0));
            assertEquals(4, transposed.get(0, 1));
            assertEquals(2, transposed.get(1, 0));
            assertEquals(5, transposed.get(1, 1));
            assertEquals(3, transposed.get(2, 0));
            assertEquals(6, transposed.get(2, 1));
        }

        @Test
        public void testImmutabilityOfDimensions() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final int originalRows = m.rowCount();
            final int originalCols = m.columnCount();

            m.transpose();
            m.rotate90();
            m.resize(5, 5);

            assertEquals(originalRows, m.rowCount());
            assertEquals(originalCols, m.columnCount());
        }

        @Test
        public void testTranspose_NonSquare_RowsLessThanCols() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" } });
            final Matrix<String> transposed = m.transpose();
            assertEquals(3, transposed.rowCount());
            assertEquals(1, transposed.columnCount());
            assertEquals("A", transposed.get(0, 0));
            assertEquals("B", transposed.get(1, 0));
            assertEquals("C", transposed.get(2, 0));
        }

        @Test
        public void testTranspose_SquareMatrix() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> transposed = m.transpose();

            assertEquals(2, transposed.rowCount());
            assertEquals(2, transposed.columnCount());
            assertEquals("A", transposed.get(0, 0));
            assertEquals("C", transposed.get(0, 1));
            assertEquals("B", transposed.get(1, 0));
            assertEquals("D", transposed.get(1, 1));
        }

        @Test
        public void testSingleElementMatrix() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "X" } });

            assertEquals("X", m.get(0, 0));
            assertEquals(1, m.rowCount());
            assertEquals(1, m.columnCount());

            final Matrix<String> transposed = m.transpose();
            assertEquals("X", transposed.get(0, 0));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testQuarterTurnsAndTransposesWidenLegacyRowsAndMoveReferencesWithoutCloningCells() {
            for (final int[] shape : new int[][] { { 1, 65 }, { 65, 1 }, { 3, 65 }, { 65, 3 }, { 4, 65 }, { 65, 4 }, { 67, 97 }, { 97, 67 } }) {
                final int height = shape[0];
                final int width = shape[1];
                final Number[][] rows = new Number[height][];
                for (int i = 0; i < height; i++) {
                    rows[i] = i % 2 == 0 ? new Integer[width] : new Double[width];
                    for (int j = 0; j < width; j++) {
                        if ((i + j) % 11 == 0) {
                            continue;
                        }
                        if (i % 2 == 0) {
                            rows[i][j] = i * 1000 + j;
                        } else {
                            rows[i][j] = i * 1000 + j + 0.5;
                        }
                    }
                }

                final Matrix<Number> source = new Matrix<>(rows);
                final Matrix<Number> transpose = source.transpose();
                final Matrix<Number> clockwise = source.rotate90();
                final Matrix<Number> counterclockwise = source.rotate270();
                for (int j = 0; j < width; j++) {
                    assertSame(Number[].class, transpose.rowView(j).getClass());
                    assertSame(Number[].class, clockwise.rowView(j).getClass());
                    assertSame(Number[].class, counterclockwise.rowView(j).getClass());
                    for (int i = 0; i < height; i++) {
                        assertSame(rows[i][j], transpose.get(j, i));
                        assertSame(rows[i][j], clockwise.get(j, height - 1 - i));
                        assertSame(rows[i][j], counterclockwise.get(width - 1 - j, i));
                    }
                }
                clockwise.set(0, height - 1, 42L);
                assertNull(source.get(0, 0));
                assertNull(transpose.get(0, 0));
                assertNull(counterclockwise.get(width - 1, 0));
            }
        }

        @Test
        @SuppressWarnings("deprecation")
        public void transposeAndRotationsMatchReferenceOnUntiledAndTiledShapes() {
            // Untiled: an axis below TRANSPOSE_TILE_MIN_SIDE (2), or both axes below TRANSPOSE_TILE_THRESHOLD (64).
            assertFalse(AbstractMatrix.shouldTileTranspose(100_000, 1));
            assertFalse(AbstractMatrix.shouldTileTranspose(1, 100_000));
            assertFalse(AbstractMatrix.shouldTileTranspose(63, 63));
            assertTrue(AbstractMatrix.shouldTileTranspose(2, 64));
            assertTrue(AbstractMatrix.shouldTileTranspose(64, 2));
            assertTrue(AbstractMatrix.shouldTileTranspose(4, 64));
            assertTrue(AbstractMatrix.shouldTileTranspose(64, 4));

            for (final int[] shape : new int[][] { { 2, 300 }, { 300, 2 }, { 3, 70 }, { 70, 3 }, { 4, 70 }, { 70, 4 }, { 5, 5 }, { 65, 66 } }) {
                final int rows = shape[0];
                final int cols = shape[1];
                final Integer[][] data = new Integer[rows][cols];

                for (int i = 0; i < rows; i++) {
                    for (int j = 0; j < cols; j++) {
                        data[i][j] = i * 1000 + j;
                    }
                }

                final Matrix<Integer> m = Matrix.wrap(data);
                final Matrix<Integer> t = m.transpose();
                final Matrix<Integer> r90 = m.rotate90();
                final Matrix<Integer> r270 = m.rotate270();
                final IntMatrix im = IntMatrix.wrap(unboxRows(data));
                final IntMatrix it = im.transpose();
                final IntMatrix ir90 = im.rotate90();
                final IntMatrix ir270 = im.rotate270();

                for (int i = 0; i < cols; i++) {
                    for (int j = 0; j < rows; j++) {
                        final String at = Arrays.toString(shape) + " (" + i + "," + j + ")";
                        assertEquals(data[j][i], t.get(i, j), "transpose " + at);
                        assertEquals(data[rows - 1 - j][i], r90.get(i, j), "rotate90 " + at);
                        assertEquals(data[j][cols - 1 - i], r270.get(i, j), "rotate270 " + at);
                        assertEquals((int) data[j][i], it.get(i, j), "int transpose " + at);
                        assertEquals((int) data[rows - 1 - j][i], ir90.get(i, j), "int rotate90 " + at);
                        assertEquals((int) data[j][cols - 1 - i], ir270.get(i, j), "int rotate270 " + at);
                    }
                }
            }
        }

        private static int[][] unboxRows(final Integer[][] data) {
            final int[][] result = new int[data.length][];

            for (int i = 0; i < data.length; i++) {
                result[i] = new int[data[i].length];

                for (int j = 0; j < data[i].length; j++) {
                    result[i][j] = data[i][j];
                }
            }

            return result;
        }
    }

    @Nested
    class ReshapeAndPadTests {

        @Test
        public void testReshapeAndPad_LargerSize() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> reshaped = m.reshapeAndPad(2, 3);
            assertEquals(2, reshaped.rowCount());
            assertEquals(3, reshaped.columnCount());
            assertEquals("A", reshaped.get(0, 0));
            assertEquals("D", reshaped.get(1, 0));
            assertNull(reshaped.get(1, 2));
        }

        @Test
        public void testReshapeAndPad_NeedsPadding() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final Matrix<Integer> reshaped = m.reshapeAndPad(2, 4);

            assertEquals(2, reshaped.rowCount());
            assertEquals(4, reshaped.columnCount());
            assertEquals(1, reshaped.get(0, 0));
            assertEquals(4, reshaped.get(0, 3));
            assertEquals(5, reshaped.get(1, 0));
            assertEquals(6, reshaped.get(1, 1));
            assertNull(reshaped.get(1, 2));
        }

        @Test
        public void testReshapeAndPad_Empty() {
            final Matrix<String> empty = Matrix.wrap(String.class, new String[0][0]);
            final Matrix<String> reshaped = empty.reshapeAndPad(2, 3);
            assertEquals(2, reshaped.rowCount());
            assertEquals(3, reshaped.columnCount());
        }

        @Test
        public void testReshapeAndPad_IncompatibleSize_FillsWithNull() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "a", "b", "c" } });
            final Matrix<String> reshaped = m.reshapeAndPad(2, 2);
            assertEquals(2, reshaped.rowCount());
            assertEquals(2, reshaped.columnCount());
            assertEquals("a", reshaped.get(0, 0));
            assertEquals("b", reshaped.get(0, 1));
            assertEquals("c", reshaped.get(1, 0));
            assertNull(reshaped.get(1, 1));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testVectorReshapesKeepReferenceOrderAndPadTheLastPartialAndEmptyRows() {
            final Number[][] rows = { new Integer[] { 1_000, null, 3_000 }, new Double[] { 4.5, 5.5, 6.5 } };
            final Matrix<Number> source = new Matrix<>(rows);
            final Matrix<Number> column = source.reshapeAndPad(8, 1);
            assertArrayEquals(new Number[] { 1_000, null, 3_000, 4.5, 5.5, 6.5, null, null }, column.columnCopy(0));
            assertSame(rows[0][0], column.get(0, 0));
            assertSame(rows[1][2], column.get(5, 0));
            assertNotSame(column.rowView(6), column.rowView(7));
            column.set(0, 0, 7L);
            assertEquals(1_000, source.get(0, 0));
            final Matrix<Number> reshaped = column.reshapeAndPad(4, 3);
            assertArrayEquals(new Number[] { 7L, null, 3_000 }, reshaped.rowView(0));
            assertArrayEquals(rows[1], reshaped.rowView(1));
            assertSame(rows[1][2], reshaped.get(1, 2));
            assertArrayEquals(new Number[3], reshaped.rowView(2));
            assertArrayEquals(new Number[3], reshaped.rowView(3));
            reshaped.set(2, 0, 2.5);
            assertNull(reshaped.get(3, 0));
            assertNull(column.get(6, 0));
        }

        @ParameterizedTest
        @CsvSource({ "-1, 2", "2, -1", "1, 1" })
        public void testReshapeAndPad_RejectsNegativeAndInsufficientShapes(final int rows, final int columns) {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            assertThrows(IllegalArgumentException.class, () -> matrix.reshapeAndPad(rows, columns));
            assertEquals(Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } }), matrix);
        }
    }

    @Nested
    class RepeatElementsTests {

        @Test
        public void testRepeatElements() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            final Matrix<Integer> repeated = matrix.repeatElements(2, 3);
            assertEquals(4, repeated.rowCount());
            assertEquals(6, repeated.columnCount());
            assertEquals(1, repeated.get(0, 0));
            assertEquals(1, repeated.get(0, 2));
            assertEquals(1, repeated.get(1, 0));
            assertEquals(2, repeated.get(0, 3));
            assertEquals(3, repeated.get(2, 0));
            assertEquals(4, repeated.get(3, 5));
        }

        @Test
        public void testRepeatElements_Shape1By2() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" } });
            final Matrix<String> repeated = m.repeatElements(2, 3);
            assertEquals(2, repeated.rowCount());
            assertEquals(6, repeated.columnCount());
            assertEquals("A", repeated.get(0, 0));
            assertEquals("A", repeated.get(0, 1));
            assertEquals("A", repeated.get(0, 2));
            assertEquals("B", repeated.get(0, 3));
            assertEquals("B", repeated.get(0, 4));
            assertEquals("B", repeated.get(0, 5));
            assertEquals("A", repeated.get(1, 0));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testRepeatByOne_UsesUniformElementTypeStorageForHeterogeneousRows() {
            final Matrix<Object> matrix = Matrix.wrap(new Object[][] { new Integer[] { 1 }, new String[] { "a" } });

            final Matrix<Object> repeatedElements = matrix.repeatElements(1, 1);
            final Matrix<Object> repeatedMatrix = matrix.repeatMatrix(1, 1);

            assertDoesNotThrow(() -> repeatedElements.set(0, 0, "x"));
            assertDoesNotThrow(() -> repeatedMatrix.set(0, 0, "x"));
        }

        @Test
        public void testRepeatElements_UnitRepetitionReturnsIndependentMatrix() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Integer> result = matrix.repeatElements(1, 1);
            assertEquals(matrix, result);
            assertNotSame(matrix, result);
            result.set(0, 0, 0);
            assertEquals(1, matrix.get(0, 0));
        }

        @ParameterizedTest
        @CsvSource({ "0, 1", "1, 0", "2147483647, 1", "1, 2147483647" })
        public void testRepeatElements_RejectsNonPositiveOrOverflowingCounts(final int rows, final int columns) {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            assertThrows(IllegalArgumentException.class, () -> matrix.repeatElements(rows, columns));
        }

        @Test
        public void repeatElementsPreservesNullsAcrossShortAndLongRepeats() {
            final Matrix<String> withNull = Matrix.wrap(String.class, new String[][] { { null, "x" } });
            final Matrix<String> repShort = withNull.repeatElements(2, 3);
            assertArrayEquals(new String[] { null, null, null, "x", "x", "x" }, repShort.rowCopy(1));
            final Matrix<String> repLong = withNull.repeatElements(2, 12);
            for (int j = 0; j < 12; j++) {
                assertNull(repLong.get(0, j));
                assertEquals("x", repLong.get(1, 12 + j));
            }
        }
    }

    @Nested
    class RepeatMatrixTests {

        @Test
        public void testRepeatMatrix() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            final Matrix<Integer> repeated = matrix.repeatMatrix(2, 3);
            assertEquals(4, repeated.rowCount());
            assertEquals(6, repeated.columnCount());
            assertEquals(1, repeated.get(0, 0));
            assertEquals(2, repeated.get(0, 1));
            assertEquals(1, repeated.get(0, 2));
            assertEquals(1, repeated.get(2, 0));
            assertEquals(4, repeated.get(3, 5));
        }

        @Test
        public void testRepeatMatrix_Shape2By2() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> repeated = m.repeatMatrix(2, 3);
            assertEquals(4, repeated.rowCount());
            assertEquals(6, repeated.columnCount());
            assertEquals("A", repeated.get(0, 0));
            assertEquals("B", repeated.get(0, 1));
            assertEquals("A", repeated.get(0, 2));
            assertEquals("B", repeated.get(0, 3));
            assertEquals("C", repeated.get(1, 0));
            assertEquals("D", repeated.get(1, 1));
            assertEquals("A", repeated.get(2, 0));
            assertEquals("B", repeated.get(2, 1));
        }

        @Test
        public void testRepeatMatrix_UnitRepetitionReturnsIndependentMatrix() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Integer> result = matrix.repeatMatrix(1, 1);
            assertEquals(matrix, result);
            assertNotSame(matrix, result);
            result.set(0, 0, 0);
            assertEquals(1, matrix.get(0, 0));
        }

        @Test
        public void testRepeatMatrixWithEmptyDimensionsSkipsUnusedRepeats() {
            final Matrix<Number> zeroRows = Matrix.empty(Number.class, 1);
            final Matrix<Number> zeroColumns = Matrix.wrap(Number.class, new Number[0], new Number[0]);

            assertTimeout(Duration.ofSeconds(5), () -> {
                final Matrix<Number> wide = zeroRows.repeatMatrix(Integer.MAX_VALUE, Integer.MAX_VALUE);
                assertEquals(0, wide.rowCount());
                assertEquals(Integer.MAX_VALUE, wide.columnCount());
                assertEquals(Number.class, wide.elementType);

                final Matrix<Number> narrow = zeroColumns.repeatMatrix(1, Integer.MAX_VALUE);
                assertEquals(2, narrow.rowCount());
                assertEquals(0, narrow.columnCount());
                assertEquals(Number.class, narrow.elementType);
                assertNotSame(narrow.rowView(0), narrow.rowView(1));
                assertNotSame(zeroColumns.rowView(0), narrow.rowView(0));
            });

            assertThrows(IllegalArgumentException.class, () -> zeroRows.repeatMatrix(0, 1));
            assertThrows(IllegalArgumentException.class, () -> zeroColumns.repeatMatrix(1, 0));
            assertThrows(IllegalArgumentException.class, () -> Matrix.empty(Number.class, 2).repeatMatrix(1, Integer.MAX_VALUE));
            assertThrows(IllegalArgumentException.class, () -> zeroColumns.repeatMatrix(Integer.MAX_VALUE, 1));
        }

        @ParameterizedTest
        @CsvSource({ "0, 1", "1, 0", "2147483647, 1", "1, 2147483647" })
        public void testRepeatMatrix_RejectsNonPositiveOrOverflowingCounts(final int rows, final int columns) {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            assertThrows(IllegalArgumentException.class, () -> matrix.repeatMatrix(rows, columns));
            assertEquals(Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } }), matrix);
        }
    }

    @Nested
    class FlattenTests {

        @Test
        public void testFlatten() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertEquals(Arrays.asList(1, 2, 3, 4, 5, 6), matrix.flatten());
        }

        @Test
        public void testFlatten_Shape3By3() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" }, { "G", "H", "I" } });
            assertEquals(Arrays.asList("A", "B", "C", "D", "E", "F", "G", "H", "I"), m.flatten());
        }

        @Test
        public void testFlattenIsGrowableAndOwnsSlotsWhileSharingElementObjects() {
            final StringBuilder value = new StringBuilder("shared");
            final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[][] { { value, null }, { "third", "fourth" } });
            final List<Object> flattened = matrix.flatten();

            assertEquals(Arrays.asList(value, null, "third", "fourth"), flattened);
            assertSame(value, flattened.get(0));
            flattened.set(1, "list-only");
            flattened.add("added");
            flattened.remove(3);
            assertNull(matrix.get(0, 1));
            assertEquals("fourth", matrix.get(1, 1));
            matrix.set(1, 0, "matrix-only");
            assertEquals("third", flattened.get(2));
            value.append("-changed");
            assertEquals("shared-changed", flattened.get(0).toString());

            for (final Matrix<Object> empty : List.of(Matrix.empty(), Matrix.empty(Object.class, 3), Matrix.wrap(Object.class, new Object[3][0]))) {
                final List<Object> emptyList = empty.flatten();
                emptyList.add("allowed");
                assertEquals(List.of("allowed"), emptyList);
                assertTrue(empty.isEmpty());
            }
        }

        @Test
        public void testEmptyMatrixOperations() {
            final Matrix<String> empty = Matrix.wrap(String.class, new String[0][0]);

            assertTrue(empty.flatten().isEmpty());
            assertEquals(0, empty.copy().rowCount);
            assertEquals(empty, empty.transpose());
            assertEquals(empty, empty.rotate90());

            final Matrix<String> extended = empty.resize(2, 2, "X");
            assertEquals(2, extended.rowCount());
            assertEquals(2, extended.columnCount());
            assertEquals("X", extended.get(0, 0));
        }

        @Test
        public void testRowListCopiesPreserveSuffixesAndDetachCellsAcrossBulkCopyThresholds() {
            for (final int width : new int[] { 0, 1, 15, 16, 17, 8192, 8193 }) {
                final Matrix<Integer> source = Matrix.empty(Integer.class).resize(3, width);
                source.updateAll((i, j) -> j == 1 ? null : i * width + j);
                final List<Integer> expected = new ArrayList<>();
                for (int row = 0; row < source.rowCount(); row++) {
                    expected.addAll(Arrays.asList(source.rowView(row)));
                }
                final List<Integer> flattened = source.flatten();
                assertEquals(expected, flattened);
                flattened.clear();

                for (final int skip : new int[] { 0, width / 2, width * 2, width * 3 }) {
                    try (Stream<Integer> stream = source.rowMajorStream()) {
                        final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                        iterator.advance(skip);
                        final List<Integer> rest = iterator.toList();
                        assertEquals(expected.subList(skip, expected.size()), rest);
                        rest.clear();
                        assertFalse(iterator.hasNext());
                        assertEquals(List.of(), iterator.toList());
                    }
                }
                final Dataset dataset = source.toTransposedDataset(List.of("a", "b", "c"));
                assertEquals(expected, source.flatten());
                source.fill(-1);
                assertEquals(expected.subList(width, 2 * width), dataset.getColumn("b"));
            }
        }

        @Test
        @SuppressWarnings({ "unchecked", "deprecation" })
        public void wideObjectRowsAreFlattenedWithoutATemporaryRowCopy() {
            final int width = 100_000;
            final Integer[][] row = new Integer[1][width];

            for (int j = 0; j < width; j++) {
                row[0][j] = j & 0x7f;
            }

            final Matrix<Integer> wide = Matrix.wrap(row);
            assertEquals(Arrays.asList(row[0]), wide.flatten());
            final ObjIteratorEx<Integer> it = (ObjIteratorEx<Integer>) wide.rowMajorStream().iterator();
            assertEquals(Arrays.asList(row[0]), it.toList());

            // Rows wider than MAX_BULK_ADD_ROW_LENGTH are added element by element: ArrayList.addAll would first copy the whole
            // row, so each call may allocate the result list (one reference array of the width) but not a second one.
            final com.sun.management.ThreadMXBean threads = allocationBeanOrNull();

            if (threads != null) {
                final long refs = allocatedBytes(threads, () -> new Object[width].hashCode());
                wide.flatten(); // warm up
                final long flattenBytes = allocatedBytes(threads, wide::flatten);
                final long toListBytes = allocatedBytes(threads, () -> wide.rowMajorStream().iterator().toList());
                assertTrue(flattenBytes < refs + refs / 2, "flatten allocated " + flattenBytes + " bytes for a " + refs + "-byte result");
                assertTrue(toListBytes < refs + refs / 2, "toList allocated " + toListBytes + " bytes for a " + refs + "-byte result");
            }
        }
    }

    @Nested
    class MutateViaFlatArrayTests {

        @Test
        public void testMutateViaFlatArray() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 3, 1, 4 }, { 1, 5, 9 } });

            matrix.mutateViaFlatArray(arr -> Arrays.sort(arr));

            assertEquals(1, matrix.get(0, 0));
            assertEquals(1, matrix.get(0, 1));
            assertEquals(3, matrix.get(0, 2));
        }

        @Test
        public void testMutateFlattenedWriteBackContract() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            matrix.mutateViaFlatArray(flat -> {
                flat[0] = 9;
                assertEquals(1, matrix.get(0, 0)); // temporary buffer is not live
            });
            assertArrayEquals(new Integer[] { 9, 2 }, matrix.rowCopy(0));

            assertThrows(IllegalStateException.class, () -> matrix.mutateViaFlatArray(flat -> {
                flat[1] = 8;
                throw new IllegalStateException("abort");
            }));
            assertArrayEquals(new Integer[] { 9, 2 }, matrix.rowCopy(0)); // no copy-back after callback failure

            final int[] zeroRowCalls = { 0 };
            Matrix.empty(Integer.class).mutateViaFlatArray(flat -> zeroRowCalls[0]++);
            assertEquals(0, zeroRowCalls[0]);

            final int[] zeroColumnCalls = { 0 };
            Matrix.wrap(Integer.class, new Integer[2][0]).mutateViaFlatArray(flat -> {
                zeroColumnCalls[0]++;
                assertEquals(0, flat.length);
            });
            assertEquals(1, zeroColumnCalls[0]);

            final Integer[] shared = { 1, 2 };
            assertThrows(IllegalArgumentException.class, () -> Matrix.wrap(Integer.class, shared, shared));

            final Matrix<Integer> detached = Matrix.copyOf(Integer.class, shared, shared);
            detached.mutateViaFlatArray(flat -> {
                flat[0] = 10;
                flat[1] = 20;
                flat[2] = 30;
                flat[3] = 40;
            });
            assertArrayEquals(new Integer[] { 10, 20 }, detached.rowCopy(0));
            assertArrayEquals(new Integer[] { 30, 40 }, detached.rowCopy(1));
            assertArrayEquals(new Integer[] { 1, 2 }, shared);

            final Number[][] narrowRows = new Number[2][];
            narrowRows[0] = new Number[] { 1 };
            narrowRows[1] = new Integer[] { 2 };
            final Matrix<Number> heterogeneous = Matrix.copyOf(Number.class, narrowRows);

            assertDoesNotThrow(() -> heterogeneous.mutateViaFlatArray(flat -> {
                flat[0] = 10.5;
                flat[1] = 20.5;
            }));
            assertEquals(Double.valueOf(10.5), heterogeneous.get(0, 0));
            assertEquals(Double.valueOf(20.5), heterogeneous.get(1, 0));
        }

        @Test
        public void testMutateViaFlatArray_Shape3By3() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" }, { "G", "H", "I" } });
            final List<Integer> lengths = new ArrayList<>();
            m.mutateViaFlatArray(row -> lengths.add(row.length));
            assertEquals(1, lengths.size());
            assertEquals(9, lengths.get(0).intValue());
        }

        @Test
        public void testMutateViaFlatArray_Strings() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final List<String> captured = new ArrayList<>();
            m.mutateViaFlatArray(arr -> Collections.addAll(captured, arr));
            assertEquals(List.of("A", "B", "C", "D"), captured);
        }

        @Test
        public void testMutateViaFlatArray_EmptyMatrix() {
            final Matrix<String> empty = Matrix.wrap(String.class, new String[0][0]);
            final List<Integer> lengths = new ArrayList<>();
            empty.mutateViaFlatArray(row -> lengths.add(row.length));
            assertEquals(0, lengths.size());
        }

        @Test
        public void testMutateViaFlatArrayExamplesHold() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 3, 1, 2 }, { 6, 4, 5 } });
            matrix.mutateViaFlatArray(arr -> Arrays.sort(arr));
            assertArrayEquals(new Integer[] { 1, 2, 3 }, matrix.rowCopy(0));
            assertArrayEquals(new Integer[] { 4, 5, 6 }, matrix.rowCopy(1));

            final Matrix<Integer> reversible = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            reversible.mutateViaFlatArray(arr -> {
                for (int i = 0; i < arr.length / 2; i++) {
                    final Integer t = arr[i];
                    arr[i] = arr[arr.length - 1 - i];
                    arr[arr.length - 1 - i] = t;
                }
            });
            assertArrayEquals(new Integer[] { 4, 3 }, reversible.rowCopy(0));
            assertArrayEquals(new Integer[] { 2, 1 }, reversible.rowCopy(1));
        }

        @Test
        public void mutateViaFlatArraySortsSingleColumnMatrix() {
            final Matrix<Integer> colVec = Matrix.wrap(Integer.class, new Integer[][] { { 3 }, { 1 }, { 2 } });
            colVec.mutateViaFlatArray(Arrays::sort);
            assertArrayEquals(new Integer[] { 1, 2, 3 }, colVec.columnCopy(0));
        }
    }

    @Nested
    class StackVerticallyTests {

        @Test
        public void testStackVertically() {
            final Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] { { 5, 6 }, { 7, 8 } });

            final Matrix<Integer> stacked = m1.stackVertically(m2);
            assertEquals(4, stacked.rowCount());
            assertEquals(2, stacked.columnCount());
            assertEquals(1, stacked.get(0, 0));
            assertEquals(5, stacked.get(2, 0));
            assertEquals(8, stacked.get(3, 1));
        }

        @Test
        public void testStackVertically_Shape2By3() {
            final Matrix<String> m1 = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" } });
            final Matrix<String> m2 = Matrix.wrap(String.class, new String[][] { { "G", "H", "I" }, { "J", "K", "L" } });
            final Matrix<String> stacked = m1.stackVertically(m2);

            assertEquals(4, stacked.rowCount());
            assertEquals(3, stacked.columnCount());
            assertEquals("A", stacked.get(0, 0));
            assertEquals("G", stacked.get(2, 0));
            assertEquals("L", stacked.get(3, 2));
        }

        @Test
        public void testStackVertically_WithSameMatrix() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" } });
            final Matrix<String> result = m.stackVertically(m);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals("A", result.get(0, 0));
            assertEquals("A", result.get(1, 0));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testStackPreservesRuntimeDimensionForArrayValuedElements() {
            final Object[][][] stringData = new String[][][] { { { "left" } } };
            final Object[][][] integerData = new Integer[][][] { { { 1 } } };
            final Matrix<Object[]> strings = Matrix.wrap(stringData);
            final Matrix<Object[]> integers = Matrix.wrap(integerData);

            final Matrix<Object[]> stacked = strings.stackVertically(integers);

            final Object[][] firstRow = stacked.rowCopy(0);
            final Object[][] secondRow = stacked.rowCopy(1);
            assertArrayEquals(new Object[] { "left" }, firstRow[0]);
            assertArrayEquals(new Object[] { 1 }, secondRow[0]);
            assertTrue(stacked.elementType().isArray());
        }

        @Test
        public void testVerticalStackTreatsZeroRowOperandAsRuntimeTypeNeutral() {
            final Matrix<String> empty = Matrix.empty(String.class);
            final Matrix<String> zeroWidthRows = Matrix.wrap(String.class, new String[][] { {}, {} });
            final Matrix<String> typedEmpty = Matrix.wrap(String.class, new String[0][0]);

            final Matrix<String> emptyFirst = empty.stackVertically(zeroWidthRows);
            final Matrix<String> emptyLast = zeroWidthRows.stackVertically(empty);
            final Matrix<String> zeroRowsEmptyFirst = empty.stackVertically(typedEmpty).resize(1, 0);
            final Matrix<String> zeroRowsEmptyLast = typedEmpty.stackVertically(empty).resize(1, 0);

            assertEquals(String.class, emptyFirst.rowView(0).getClass().getComponentType());
            assertEquals(String.class, emptyLast.rowView(0).getClass().getComponentType());
            assertEquals(String.class, zeroRowsEmptyFirst.rowView(0).getClass().getComponentType());
            assertEquals(String.class, zeroRowsEmptyLast.rowView(0).getClass().getComponentType());
        }

        @Test
        public void testStackVertically_DifferentColumnCounts() {
            final Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 } });
            final Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] { { 3, 4, 5 } });

            assertThrows(IllegalArgumentException.class, () -> m1.stackVertically(m2));
        }

        @Test
        public void testObjectMatrixStackRejectsNullMatrix() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1 } });
            assertThrows(IllegalArgumentException.class, () -> matrix.stackVertically(null));
            assertThrows(IllegalArgumentException.class, () -> matrix.stackHorizontally(null));
        }

        @Test
        public void heterogeneousStackingWithExplicitWiderTargetElementType() {
            final Matrix<Integer> ints = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 } });
            final Matrix<Double> doubles = Matrix.wrap(Double.class, new Double[][] { { 3.5, 4.5 } });
            final Matrix<Number> vStacked = ints.stackVertically(doubles, Number.class);
            assertSame(Number.class, vStacked.elementType());
            assertEquals(List.of(1, 2, 3.5, 4.5), vStacked.flatten());
            final Matrix<Number> hStacked = ints.stackHorizontally(doubles, Number.class);
            assertSame(Number.class, hStacked.elementType());
            assertEquals(List.of(1, 2, 3.5, 4.5), hStacked.flatten());
        }
    }

    @Nested
    class StackHorizontallyTests {

        @Test
        public void testStackHorizontally() {
            final Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] { { 5 }, { 6 } });

            final Matrix<Integer> stacked = m1.stackHorizontally(m2);
            assertEquals(2, stacked.rowCount());
            assertEquals(3, stacked.columnCount());
            assertEquals(1, stacked.get(0, 0));
            assertEquals(2, stacked.get(0, 1));
            assertEquals(5, stacked.get(0, 2));
            assertEquals(3, stacked.get(1, 0));
            assertEquals(6, stacked.get(1, 2));
        }

        @Test
        public void testStackHorizontally_Shape2By2() {
            final Matrix<String> m1 = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> m2 = Matrix.wrap(String.class, new String[][] { { "E", "F" }, { "G", "H" } });
            final Matrix<String> stacked = m1.stackHorizontally(m2);

            assertEquals(2, stacked.rowCount());
            assertEquals(4, stacked.columnCount());
            assertEquals("A", stacked.get(0, 0));
            assertEquals("E", stacked.get(0, 2));
            assertEquals("H", stacked.get(1, 3));
        }

        @Test
        public void testStackHorizontally_WithSameMatrix() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A" }, { "B" } });
            final Matrix<String> result = m.stackHorizontally(m);
            assertEquals(2, result.rowCount());
            assertEquals(2, result.columnCount());
            assertEquals("A", result.get(0, 0));
            assertEquals("A", result.get(0, 1));
        }

        @Test
        public void testHorizontalStackTreatsSharedEmptyAsRuntimeTypeNeutral() {
            final Matrix<String> empty = Matrix.empty(String.class);
            final Matrix<String> typedEmpty = Matrix.wrap(String.class, new String[0][0]);

            final Matrix<String> emptyFirst = empty.stackHorizontally(typedEmpty).resize(1, 0);
            final Matrix<String> emptyLast = typedEmpty.stackHorizontally(empty).resize(1, 0);

            assertEquals(String.class, emptyFirst.rowView(0).getClass().getComponentType());
            assertEquals(String.class, emptyLast.rowView(0).getClass().getComponentType());
        }

        @Test
        public void testRepeatedSharedEmptyStacksRemainRuntimeTypeNeutral() {
            final Matrix<String> typedEmpty = Matrix.wrap(String.class, new String[0][0]);

            final Matrix<String> vertical = Matrix.empty(String.class).stackVertically(Matrix.empty(String.class)).stackVertically(typedEmpty).resize(1, 1);
            final Matrix<String> horizontal = Matrix.empty(String.class)
                    .stackHorizontally(Matrix.empty(String.class))
                    .stackHorizontally(typedEmpty)
                    .resize(1, 1);

            assertEquals(String.class, vertical.rowView(0).getClass().getComponentType());
            assertEquals(String.class, horizontal.rowView(0).getClass().getComponentType());
        }

        @Test
        public void testStackHorizontally_DifferentRowCounts() {
            final Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 } });
            final Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] { { 3 }, { 4 } });

            assertThrows(IllegalArgumentException.class, () -> m1.stackHorizontally(m2));
        }

        @Test
        public void testStackHorizontally_RejectsLogicalWidthOverflowWithoutAllocation() {
            final Matrix<Integer> huge = Matrix.empty(Integer.class, Integer.MAX_VALUE);
            final Matrix<Integer> extra = Matrix.empty(Integer.class, 1);
            assertThrows(IllegalArgumentException.class, () -> huge.stackHorizontally(extra));
            assertEquals(Integer.MAX_VALUE, huge.columnCount());
        }
    }

    @Nested
    class ZipWithTests {

        @Test
        public void testZipWith() {
            final Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] { { 5, 6 }, { 7, 8 } });

            final Matrix<Integer> sum = m1.zipWith(m2, Integer::sum);
            assertEquals(6, sum.get(0, 0));
            assertEquals(8, sum.get(0, 1));
            assertEquals(10, sum.get(1, 0));
            assertEquals(12, sum.get(1, 1));
        }

        @Test
        public void testZipWith_TwoMatrices_SameType_Strings() {
            final Matrix<String> m1 = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> m2 = Matrix.wrap(String.class, new String[][] { { "1", "2" }, { "3", "4" } });
            final Matrix<String> result = m1.zipWith(m2, (a, b) -> a + b);

            assertEquals("A1", result.get(0, 0));
            assertEquals("B2", result.get(0, 1));
            assertEquals("C3", result.get(1, 0));
            assertEquals("D4", result.get(1, 1));
        }

        @Test
        public void testZipWithDifferentType() {
            final Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Double> m2 = Matrix.wrap(Double.class, new Double[][] { { 0.5, 1.0 }, { 1.5, 2.0 } });

            final Matrix<String> result = m1.zipWith(m2, (a, b) -> a + ":" + b, String.class);
            assertEquals("1:0.5", result.get(0, 0));
            assertEquals("2:1.0", result.get(0, 1));
            assertEquals("3:1.5", result.get(1, 0));
            assertEquals("4:2.0", result.get(1, 1));
        }

        @Test
        public void testZipWith_TwoMatrices_DifferentType() {
            final Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<String> m2 = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> result = m1.zipWith(m2, (a, b) -> a + b, String.class);

            assertEquals("1A", result.get(0, 0));
            assertEquals("2B", result.get(0, 1));
            assertEquals("3C", result.get(1, 0));
            assertEquals("4D", result.get(1, 1));
        }

        @Test
        public void testZipWithDifferentShape() {
            final Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 } });
            final Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] { { 3, 4, 5 } });

            assertThrows(IllegalArgumentException.class, () -> m1.zipWith(m2, Integer::sum));
        }

        @Test
        public void testZipWith3Matrices() {
            final Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] { { 5, 6 }, { 7, 8 } });
            final Matrix<Integer> m3 = Matrix.wrap(Integer.class, new Integer[][] { { 9, 10 }, { 11, 12 } });

            final Matrix<Integer> result = m1.zipWith(m2, m3, (a, b, c) -> a + b + c);
            assertEquals(15, result.get(0, 0));
            assertEquals(18, result.get(0, 1));
            assertEquals(21, result.get(1, 0));
            assertEquals(24, result.get(1, 1));
        }

        @Test
        public void testZipWith3_LocaleIndependentFormattingExample() {
            final Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<String> m2 = Matrix.wrap(String.class, new String[][] { { "a", "b" }, { "c", "d" } });
            final Matrix<Double> m3 = Matrix.wrap(Double.class, new Double[][] { { 0.1, 0.2 }, { 0.3, 0.4 } });

            final Matrix<String> result = m1.zipWith(m2, m3, (i, s, d) -> i + s + String.format(Locale.ROOT, "%.1f", d), String.class);

            assertEquals("1a0.1", result.get(0, 0));
            assertEquals("4d0.4", result.get(1, 1));
        }

        @Test
        public void testZipWith_ThreeMatrices_WithTypeChange() {
            final Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] { { 10, 20 }, { 30, 40 } });
            final Matrix<Integer> m3 = Matrix.wrap(Integer.class, new Integer[][] { { 100, 200 }, { 300, 400 } });
            final Matrix<String> result = m1.zipWith(m2, m3, (a, b, c) -> a + "+" + b + "+" + c, String.class);

            assertEquals("1+10+100", result.get(0, 0));
            assertEquals("2+20+200", result.get(0, 1));
            assertEquals("3+30+300", result.get(1, 0));
            assertEquals("4+40+400", result.get(1, 1));
        }

        @Test
        public void testZipWith_ThreeMatrices_DifferentShapes() {
            final Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] { { 10, 20 }, { 30, 40 } });
            final Matrix<Integer> m3 = Matrix.wrap(Integer.class, new Integer[][] { { 100, 200, 300 } });
            assertThrows(IllegalArgumentException.class, () -> m1.zipWith(m2, m3, (a, b, c) -> a + b + c));
        }

        @Test
        public void testZipWith_TwoArg_AcceptsDeclaredTypeWithCanonicalStorage() {
            final Matrix<Object> a = Matrix.copyOf(Object.class, (Object[][]) new String[][] { { "x" } });
            final Matrix<Object> b = Matrix.copyOf(Object.class, (Object[][]) new String[][] { { "y" } });
            final Matrix<Object> widened = a.zipWith(b, (x, y) -> Integer.valueOf(1));
            assertEquals(Integer.valueOf(1), widened.get(0, 0));

            final Matrix<Integer> ok = a.zipWith(b, (x, y) -> Integer.valueOf(1), Integer.class);
            assertEquals(Integer.valueOf(1), ok.get(0, 0));
        }

        @Test
        public void testZipWith_ThreeMatrix_AcceptsDeclaredTypeWithCanonicalStorage() {
            final Matrix<Object> a = Matrix.copyOf(Object.class, (Object[][]) new String[][] { { "x" } });
            final Matrix<Object> b = Matrix.copyOf(Object.class, (Object[][]) new String[][] { { "y" } });
            final Matrix<Object> c = Matrix.copyOf(Object.class, (Object[][]) new String[][] { { "z" } });
            final Matrix<Object> widened = a.zipWith(b, c, (x, y, z) -> Integer.valueOf(0));
            assertEquals(Integer.valueOf(0), widened.get(0, 0));
        }

        @Test
        public void testZipWithNullArguments() {
            final Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] { { 5, 6 }, { 7, 8 } });
            final Matrix<Integer> m3 = Matrix.wrap(Integer.class, new Integer[][] { { 9, 10 }, { 11, 12 } });

            assertThrows(IllegalArgumentException.class, () -> m1.zipWith(m2, (Throwables.BiFunction<Integer, Integer, Integer, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> m1.zipWith(m2, (Throwables.BiFunction<Integer, Integer, String, RuntimeException>) null, String.class));
            assertThrows(IllegalArgumentException.class, () -> m1.zipWith(m2, Integer::sum, (Class<Integer>) null));

            assertThrows(IllegalArgumentException.class,
                    () -> m1.zipWith(m2, m3, (Throwables.TriFunction<Integer, Integer, Integer, Integer, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class,
                    () -> m1.zipWith(m2, m3, (Throwables.TriFunction<Integer, Integer, Integer, String, RuntimeException>) null, String.class));
            assertThrows(IllegalArgumentException.class, () -> m1.zipWith(m2, m3, (a, b, c) -> a + b + c, (Class<Integer>) null));
        }
    }

    @Nested
    class MainDiagonalStreamTests {

        @Test
        public void testMainDiagonalStream() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());
            assertEquals(Arrays.asList(1, 5, 9), matrix.mainDiagonalStream().toList());
        }

        @Test
        public void testAllExtendedIteratorCountsConsumeRemainingElements() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            assertCountConsumes(matrix.mainDiagonalStream(), 2);
            assertCountConsumes(matrix.antiDiagonalStream(), 2);
            assertCountConsumes(matrix.rowMajorStream(), 4);
            assertCountConsumes(matrix.columnMajorStream(), 4);
            assertCountConsumes(matrix.rowStreams(), 2);

            try (Stream<Stream<Integer>> stream = matrix.columnStreams()) {
                final ObjIteratorEx<Stream<Integer>> columns = matrixIterator(stream);
                final Stream<Integer> firstColumn = columns.next();
                assertCountConsumes(firstColumn, 2);
                assertEquals(1L, columns.count());
                assertFalse(columns.hasNext());
            }
        }

        @Test
        public void testMainDiagonalStream_ThreeByThreeArrayValues() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());
            assertArrayEquals(new Object[] { 1, 5, 9 }, matrix.mainDiagonalStream().toArray());
        }

        @Test
        public void testMainDiagonalStream_Rectangular() {
            final Matrix<String> nonSquare = Matrix.wrap(String.class, new String[][] { { "A", "B" } });
            assertEquals(List.of("A"), nonSquare.mainDiagonalStream().toList());
        }

        @Test
        public void testMainDiagonalStream_Rectangular_Shape3By2() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            assertEquals(List.of(1, 4), m.mainDiagonalStream().toList());
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 2, 3, 8, 9, Long.MAX_VALUE })
        public void testMainDiagonalStream_AdvanceClampsToRemainingValues(final long amount) {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());
            final Integer[] expected = new Integer[] { 1, 5, 9 };
            final int skipped = (int) Math.max(0, Math.min(amount, expected.length));
            try (Stream<Integer> stream = matrix.mainDiagonalStream()) {
                final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                iterator.advance(amount);
                assertArrayEquals(Arrays.copyOfRange(expected, skipped, expected.length), iterator.toArray());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::next);
            }
        }

        @Test
        public void testMainDiagonalStream_CountConsumesOnlyRemainingValues() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());
            try (Stream<Integer> stream = matrix.mainDiagonalStream()) {
                final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                assertTrue(iterator.hasNext());
                assertEquals(1, iterator.next());
                assertEquals(2, iterator.count());
                assertEquals(0, iterator.count());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::next);
            }
        }

        @Test
        public void testMainDiagonalStreamEmpty() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[0][0]);
            assertTrue(matrix.mainDiagonalStream().toList().isEmpty());
        }

        @Test
        public void testDiagonalStream_Nx0MatrixIsEmpty() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[3][0]);
            assertEquals(3, m.rowCount());
            assertEquals(0, m.columnCount());
            assertEquals(0, m.mainDiagonalStream().count());
            assertEquals(0, m.antiDiagonalStream().count());

            final Matrix<Integer> empty = Matrix.empty(Integer.class);
            assertEquals(0, empty.mainDiagonalStream().count());
            assertEquals(0, empty.antiDiagonalStream().count());
        }

        @Test
        public void testPartialDiagonalAndColumnCopiesProtectOnlyTheUnconsumedValues() {
            final Integer[][] data = { { 1, 2, 3, 4 }, { 5, 6, 7, 8 }, { 9, 10, 11, 12 }, { null, 14, 15, 16 }, { 17, 18, 19, 20 } };
            for (int row = 0; row < data.length; row++) {
                final Matrix<Integer> matrix = Matrix.copyOf(Integer.class, data);
                checkLine(matrix.mainDiagonalStream(), matrix.rowView(row), new Integer[] { 6, 11, 16, null });
                matrix.setRow(row, data[row]);
                checkLine(matrix.antiDiagonalStream(), matrix.rowView(row), new Integer[] { 7, 10, null, null });
                matrix.setRow(row, data[row]);
                checkLine(matrix.columnStreams().first().get(), matrix.rowView(row), new Integer[] { 5, 9, null, 17 });
            }
        }

        private static void checkLine(final Stream<Integer> stream, final Integer[] target, final Integer[] expected) {
            try (stream) {
                final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                iterator.advance(1);
                assertThrows(NullPointerException.class, () -> iterator.toArray((Integer[]) null));
                assertSame(target, iterator.toArray(target));
                assertArrayEquals(expected, target);
                assertFalse(iterator.hasNext());
            }
        }
    }

    @Nested
    class AntiDiagonalStreamTests {

        @Test
        public void testAntiDiagonalStream() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());
            assertEquals(Arrays.asList(3, 5, 7), matrix.antiDiagonalStream().toList());
        }

        @Test
        public void testAntiDiagonalStream_ThreeByThreeArrayValues() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());
            assertArrayEquals(new Object[] { 3, 5, 7 }, matrix.antiDiagonalStream().toArray());
        }

        @Test
        public void testAntiDiagonalStream_Rectangular() {
            final Matrix<String> nonSquare = Matrix.wrap(String.class, new String[][] { { "A", "B" } });
            assertEquals(List.of("B"), nonSquare.antiDiagonalStream().toList());
        }

        @Test
        public void testAntiDiagonalStream_Rectangular_Shape3By2() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            assertEquals(List.of(2, 3), m.antiDiagonalStream().toList());
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 2, 3, 8, 9, Long.MAX_VALUE })
        public void testAntiDiagonalStream_AdvanceClampsToRemainingValues(final long amount) {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());
            final Integer[] expected = new Integer[] { 3, 5, 7 };
            final int skipped = (int) Math.max(0, Math.min(amount, expected.length));
            try (Stream<Integer> stream = matrix.antiDiagonalStream()) {
                final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                iterator.advance(amount);
                assertArrayEquals(Arrays.copyOfRange(expected, skipped, expected.length), iterator.toArray());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::next);
            }
        }

        @Test
        public void testAntiDiagonalStream_CountConsumesOnlyRemainingValues() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());
            try (Stream<Integer> stream = matrix.antiDiagonalStream()) {
                final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                assertTrue(iterator.hasNext());
                assertEquals(3, iterator.next());
                assertEquals(2, iterator.count());
                assertEquals(0, iterator.count());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::next);
            }
        }

        @Test
        public void testAntiDiagonalStream_Empty() {
            final Matrix<String> empty = Matrix.wrap(String.class, new String[0][0]);
            assertEquals(0, empty.antiDiagonalStream().count());
        }
    }

    @Nested
    class RowMajorStreamTests {

        @Test
        public void testRowMajorStream() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            assertEquals(Arrays.asList(1, 2, 3, 4), matrix.rowMajorStream().toList());
        }

        @Test
        public void testRowMajorStreamRange() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            assertEquals(Arrays.asList(3, 4, 5, 6), matrix.rowMajorStream(1, 3).toList());
        }

        @Test
        public void testStreamAdvance() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            try (Stream<Integer> stream = matrix.rowMajorStream()) {
                final ObjIteratorEx<Integer> ex = matrixIterator(stream);
                ex.advance(2);
                assertEquals(3, ex.next());
                assertEquals(3, ex.count());
                assertFalse(ex.hasNext());
                assertThrows(NoSuchElementException.class, ex::next);
            }
        }

        @Test
        public void testStreamToArray() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            try (Stream<Integer> stream = matrix.rowMajorStream(0, 2)) {
                final ObjIteratorEx<Integer> ex = matrixIterator(stream);
                assertArrayEquals(new Integer[] { 1, 2, 3, 4 }, ex.toArray(new Integer[0]));
            }
        }

        @Test
        public void testRowMajorIteratorArrayStoreFailureKeepsValidCursor() {
            final Matrix<Number> matrix = Matrix.wrap(Number.class, new Number[] { 1 }, new Number[] { 2.5d }, new Number[] { 3 });

            try (Stream<Number> stream = matrix.rowMajorStream()) {
                final ObjIteratorEx<Number> iterator = matrixIterator(stream);
                final Integer[] destination = new Integer[3];

                assertThrows(ArrayStoreException.class, () -> iterator.toArray(destination));
                assertEquals(1, destination[0]);
                assertTrue(iterator.hasNext());
                assertEquals(2.5d, iterator.next());
                assertEquals(3, iterator.next());
                assertFalse(iterator.hasNext());
            }
        }

        @Test
        public void testHorizontalStreamToArray() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            assertArrayEquals(new Object[] { 1, 2, 3, 4 }, matrix.rowMajorStream().toArray());

            final Matrix<Integer> threeRows = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });
            assertArrayEquals(new Object[] { 1, 2, 3, 4 }, threeRows.rowMajorStream(0, 2).toArray());
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 2, 3, 8, 9, Long.MAX_VALUE })
        public void testRowMajorStream_AdvanceClampsToRemainingValues(final long amount) {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());
            final Integer[] expected = new Integer[] { 1, 2, 3, 4, 5, 6, 7, 8, 9 };
            final int skipped = (int) Math.max(0, Math.min(amount, expected.length));
            try (Stream<Integer> stream = matrix.rowMajorStream()) {
                final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                iterator.advance(amount);
                assertArrayEquals(Arrays.copyOfRange(expected, skipped, expected.length), iterator.toArray());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::next);
            }
        }

        @Test
        public void testRowMajorStream_CountConsumesOnlyRemainingValues() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());
            try (Stream<Integer> stream = matrix.rowMajorStream()) {
                final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                assertTrue(iterator.hasNext());
                assertEquals(1, iterator.next());
                assertEquals(8, iterator.count());
                assertEquals(0, iterator.count());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::next);
            }
        }

        @Test
        public void testRowMajorStreamSingleRowRange() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());

            assertEquals(Arrays.asList(4, 5, 6), matrix.rowMajorStream(1, 2).toList());
            assertArrayEquals(new Object[] { 1, 2, 3 }, matrix.rowMajorStream(0, 1).toArray());
        }

        @Test
        public void testRowMajorStreamToArrayNullTerminatesOversizedArray() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            try (Stream<Integer> stream = matrix.rowMajorStream(0, 2)) {
                final ObjIteratorEx<Integer> ex = matrixIterator(stream);
                final Integer[] destination = new Integer[] { -1, -1, -1, -1, -1, -1 };
                final Integer[] array = ex.toArray(destination);

                assertSame(destination, array);
                assertArrayEquals(new Integer[] { 1, 2, 3, 4, null, -1 }, array);
            }
        }

        @Test
        public void testRowMajorIteratorNullArrayRetainsInheritedContract() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[] { 1, 2 }, new Integer[] { 3, 4 });

            try (Stream<Integer> stream = matrix.rowMajorStream()) {
                final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                assertEquals(1, iterator.next());

                assertThrows(NullPointerException.class, () -> iterator.toArray((Integer[]) null));
                assertArrayEquals(new Integer[] { 2, 3, 4 }, iterator.toArray(new Integer[0]));
                assertFalse(iterator.hasNext());
                assertThrows(NullPointerException.class, () -> iterator.toArray((Integer[]) null));
            }
        }

        @Test
        public void testRowMajorStream_Empty() {
            final Matrix<String> empty = Matrix.wrap(String.class, new String[0][0]);
            assertEquals(0, empty.rowMajorStream().count());
        }

        @Test
        public void testRowMajorStream_ZeroColumnsKeepLogicalRowRange() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[3][0]);
            assertEquals(0, matrix.rowMajorStream(1, 3).count());
            assertEquals(2, matrix.rowStreams(1, 3).count());
        }

        @ParameterizedTest
        @CsvSource({ "-1, 0", "2, 3", "-1, 2", "0, 3", "2, 1" })
        public void testRowMajorStream_WithRange_OutOfBounds(final int fromRow, final int toRow) {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.rowMajorStream(fromRow, toRow));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void rowMajorToArrayNarrowAndWidePathsMatchElementOrderAndPreserveCursorOnArrayStoreException() {
            for (final int cols : new int[] { 1, 2, 15, 16, 17, 40 }) {
                final int rows = 5;
                final Integer[][] data = new Integer[rows][cols];

                for (int i = 0; i < rows; i++) {
                    for (int j = 0; j < cols; j++) {
                        data[i][j] = i * 1000 + j;
                    }
                }

                final Matrix<Integer> m = Matrix.wrap(Integer.class, data);
                final Integer[] expected = new Integer[rows * cols];

                for (int i = 0; i < rows; i++) {
                    System.arraycopy(data[i], 0, expected, i * cols, cols);
                }

                final String label = rows + "x" + cols;
                assertArrayEquals(expected, m.rowMajorStream().toArray(), label);
                assertArrayEquals(expected, m.rowMajorStream().toArray(Integer[]::new), label);
                assertArrayEquals(Arrays.copyOfRange(expected, cols, 4 * cols), m.rowMajorStream(1, 4).toArray(Integer[]::new), label + " range");

                // Partially consumed iterator: first remaining row is a suffix (shorter than the bulk-copy threshold for most widths).
                final int consumed = cols / 2 + 1;
                final ObjIteratorEx<Integer> it = (ObjIteratorEx<Integer>) m.rowMajorStream().iterator();

                for (int n = 0; n < consumed; n++) {
                    assertEquals(expected[n], it.next(), label);
                }

                final Integer[] oversized = new Integer[expected.length - consumed + 2];
                Arrays.fill(oversized, -1);
                assertSame(oversized, it.toArray(oversized), label);
                assertArrayEquals(Arrays.copyOfRange(expected, consumed, expected.length), Arrays.copyOf(oversized, expected.length - consumed), label);
                assertNull(oversized[expected.length - consumed], label + " null terminator");
                assertEquals(-1, oversized[expected.length - consumed + 1], label);
                assertFalse(it.hasNext(), label);

                // Object-typed rows into a String[] destination: the element at (2, cols - 1) is an Integer and must stay unconsumed.
                final Object[][] mixed = new Object[rows][cols];

                for (int i = 0; i < rows; i++) {
                    for (int j = 0; j < cols; j++) {
                        mixed[i][j] = "s" + i + "_" + j;
                    }
                }

                mixed[2][cols - 1] = 42;
                final ObjIteratorEx<Object> mixedIt = (ObjIteratorEx<Object>) Matrix.wrap(Object.class, mixed).rowMajorStream().iterator();
                final String[] strings = new String[rows * cols];
                assertThrows(ArrayStoreException.class, () -> mixedIt.toArray(strings), label);
                assertEquals("s0_0", strings[0], label + " elements before the failure were copied");
                assertEquals(42, mixedIt.next(), label + " failing element must remain unconsumed");
                assertEquals(rows * cols - 2 * cols - cols, mixedIt.toList().size(), label + " remaining after the failure");
            }

            // Covariant rows (Integer[] then Long[]) into an Integer[] destination on the wide path: row 0 is bulk-copied, the
            // storability verdict is re-evaluated for the Long[] row class, and its first element fails unconsumed.
            final Integer[] intRow = new Integer[20];
            final Long[] longRow = new Long[20];

            for (int j = 0; j < 20; j++) {
                intRow[j] = j;
                longRow[j] = 100L + j;
            }

            final Matrix<Number> covariant = new Matrix<>(new Number[][] { intRow, longRow, intRow.clone() });
            final ObjIteratorEx<Number> covIt = (ObjIteratorEx<Number>) covariant.rowMajorStream().iterator();
            final Integer[] intTarget = new Integer[60];
            assertThrows(ArrayStoreException.class, () -> covIt.toArray(intTarget));
            assertArrayEquals(intRow, Arrays.copyOf(intTarget, 20));
            assertEquals(100L, covIt.next());

            // Alternating row classes into a Number[] destination are all bulk-copied correctly.
            final Number[] all = covariant.rowMajorStream().toArray(Number[]::new);
            assertEquals(60, all.length);
            assertEquals(19, all[19]);
            assertEquals(100L, all[20]);
            assertEquals(119L, all[39]);
            assertEquals(0, all[40]);
        }

        @Test
        public void zeroAllocSingleElementAliasingInAntiDiagonalAndColumnStreams() {
            for (final int n : new int[] { 1, 2, 3, 4, 5 }) {
                for (int targetRow = 0; targetRow < n; targetRow++) {
                    for (int skip = 0; skip <= n; skip++) {
                        final Integer[][] raw = new Integer[n][n];
                        for (int i = 0; i < n; i++) {
                            for (int j = 0; j < n; j++) {
                                raw[i][j] = i * 100 + j;
                            }
                        }

                        final Matrix<Integer> mAnti = Matrix.copyOf(Integer.class, raw);
                        final Integer[] expectedAnti = mAnti.antiDiagonalStream().skip(skip).toArray(Integer[]::new);
                        final ObjIteratorEx<Integer> antiIt = (ObjIteratorEx<Integer>) mAnti.antiDiagonalStream().iterator();
                        antiIt.advance(skip);
                        final Integer[] aliasedAnti = mAnti.rowView(targetRow);
                        assertSame(aliasedAnti, antiIt.toArray(aliasedAnti));
                        assertArrayEquals(expectedAnti, Arrays.copyOf(aliasedAnti, expectedAnti.length));

                        for (int col = 0; col < n; col++) {
                            final Matrix<Integer> mCol = Matrix.copyOf(Integer.class, raw);
                            final Integer[] expectedCol = mCol.columnStreams().skip(col).findFirst().orElseThrow().skip(skip).toArray(Integer[]::new);
                            final ObjIteratorEx<Integer> colIt = (ObjIteratorEx<Integer>) mCol.columnStreams().skip(col).findFirst().orElseThrow().iterator();
                            colIt.advance(skip);
                            final Integer[] aliasedCol = mCol.rowView(targetRow);
                            assertSame(aliasedCol, colIt.toArray(aliasedCol));
                            assertArrayEquals(expectedCol, Arrays.copyOf(aliasedCol, expectedCol.length));
                        }
                    }
                }
            }
        }
    }

    @Nested
    class ColumnMajorStreamTests {

        @Test
        public void testColumnMajorStream() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            assertEquals(Arrays.asList(1, 3, 2, 4), matrix.columnMajorStream().toList());
        }

        @Test
        public void testColumnMajorStreamRange() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertEquals(Arrays.asList(2, 5, 3, 6), matrix.columnMajorStream(1, 3).toList());
        }

        @Test
        public void testColumnMajorIteratorAdvanceAndExhaustion() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            try (Stream<Integer> stream = matrix.columnMajorStream(0, 2)) {
                final ObjIteratorEx<Integer> ex = matrixIterator(stream);
                ex.advance(0);
                assertEquals(4L, ex.count());
                assertFalse(ex.hasNext());
                assertThrows(NoSuchElementException.class, ex::next);
            }

            try (Stream<Integer> stream = matrix.columnMajorStream(0, 2)) {
                final ObjIteratorEx<Integer> advanced = matrixIterator(stream);
                advanced.advance(3);
                assertEquals(4, advanced.next());
                assertEquals(0L, advanced.count());
                assertFalse(advanced.hasNext());
            }
        }

        @Test
        public void testColumnMajorIteratorArrayStoreFailureKeepsValidCursor() {
            final Matrix<Number> matrix = Matrix.wrap(Number.class, new Number[] { 1, 2.5d, 3 });

            try (Stream<Number> stream = matrix.columnMajorStream()) {
                final ObjIteratorEx<Number> iterator = matrixIterator(stream);
                final Integer[] destination = new Integer[3];

                assertThrows(ArrayStoreException.class, () -> iterator.toArray(destination));
                assertEquals(1, destination[0]);
                assertTrue(iterator.hasNext());
                assertEquals(2.5d, iterator.next());
                assertEquals(3, iterator.next());
                assertFalse(iterator.hasNext());
            }
        }

        @Test
        public void testColumnMajorCopyAcceptsLeadingNullAndResumesAtFirstRejectedStore() {
            final Matrix<Number> matrix = Matrix.wrap(Number.class, new Number[] { null, 3 }, new Number[] { 2.5, 4 });
            try (Stream<Number> stream = matrix.columnMajorStream(0, 2)) {
                final ObjIteratorEx<Number> iterator = matrixIterator(stream);
                // Null fits any reference array even when the next value fails after resizing.
                assertThrows(ArrayStoreException.class, () -> iterator.toArray(new Integer[0]));
                assertEquals(List.of(2.5, 3, 4), iterator.toList());
            }

            try (Stream<Number> stream = matrix.columnMajorStream(0, 1)) {
                final ObjIteratorEx<Number> iterator = matrixIterator(stream);
                // Same width as a row, but the wider runtime type rules out a backing-row alias.
                final Object[] destination = { "old", "values" };
                assertSame(destination, iterator.toArray(destination));
                assertArrayEquals(new Object[] { null, 2.5 }, destination);
            }
        }

        @Test
        public void testColumnMajorIteratorToArraySnapshotsAliasedDestination() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[] { 1, 2, 3 }, new Integer[] { 4, 5, 6 });
            final Integer[] destination = matrix.rowView(1);

            try (Stream<Integer> stream = matrix.columnMajorStream(0, 1)) {
                final ObjIteratorEx<Integer> iterator = matrixIterator(stream);

                assertSame(destination, iterator.toArray(destination));
                assertArrayEquals(new Integer[] { 1, 4, null }, destination);
                assertFalse(iterator.hasNext());
            }
        }

        @Test
        public void testColumnMajorIteratorToArraySnapshotsAliasedDestinationAfterAdvance() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[] { 1, 2, 3, 4 }, new Integer[] { 5, 6, 7, 8 });
            final Integer[] destination = matrix.rowView(1);

            try (Stream<Integer> stream = matrix.columnMajorStream(0, 3)) {
                final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                iterator.advance(2);

                assertSame(destination, iterator.toArray(destination));
                assertArrayEquals(new Integer[] { 2, 6, 3, 7 }, destination);
                assertFalse(iterator.hasNext());
            }
        }

        @Test
        public void testPartialColumnRangeCanMoveCellsBothLeftAndRightInAnyBackingRow() {
            final Integer[][] rows = new Integer[4][19];
            for (int i = 0; i < rows.length; i++) {
                for (int j = 0; j < rows[i].length; j++) {
                    rows[i][j] = 100 * i + j;
                }
            }
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, rows);
            for (final Integer[] target : rows) {
                for (int skipped = 0; skipped < rows.length; skipped++) {
                    final Integer[] expected = target.clone();
                    final int len = 4 * rows.length - skipped;
                    for (int k = 0; k < len; k++) {
                        expected[k] = rows[(k + skipped) % rows.length][2 + (k + skipped) / rows.length];
                    }
                    expected[len] = null;
                    try (Stream<Integer> stream = matrix.columnMajorStream(2, 6)) {
                        final ObjIteratorEx<Integer> it = matrixIterator(stream);
                        it.advance(skipped);
                        assertSame(target, it.toArray(target));
                        assertArrayEquals(expected, target);
                        assertFalse(it.hasNext());
                    }
                }
            }
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testNarrowDestinationCommitsOnlyThePrefixAndLeavesTheRejectedValueAvailable() {
            for (int rejected = 0; rejected < 12; rejected++) {
                final int destination = (rejected + 1) % 3;
                final Number[][] rows = new Number[3][12];
                rows[destination] = new Integer[12];
                for (int i = 0; i < rows.length; i++) {
                    for (int j = 0; j < rows[i].length; j++) {
                        rows[i][j] = 100 * i + j;
                    }
                }
                rows[0][0] = null; // A null is compatible even with the narrower Integer[] destination.
                rows[rejected % 3][rejected / 3] = 2.5;
                final Matrix<Number> matrix = Matrix.wrap(rows);
                final Number[] expected = rows[destination].clone();
                for (int k = 0; k < rejected; k++) {
                    expected[k] = rows[k % 3][k / 3];
                }

                try (Stream<Number> stream = matrix.columnMajorStream(0, 4)) {
                    final ObjIteratorEx<Number> it = matrixIterator(stream);
                    assertThrows(ArrayStoreException.class, () -> it.toArray(rows[destination]));
                    assertArrayEquals(expected, rows[destination]);
                    // A retry sees live cells, including writes to the aliased row.
                    for (int k = rejected; k < 12; k++) {
                        assertEquals(rows[k % 3][k / 3], it.next());
                    }
                    assertFalse(it.hasNext());
                }
            }
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testWideAliasedCopiesDoNotAllocateATemporaryRow() {
            final int columns = 1 << 18;
            final Number[] first = new Number[columns];
            final Integer[] second = new Integer[columns];
            final Matrix<Number> matrix = Matrix.wrap(new Number[][] { first, second });
            final Runnable check = () -> {
                Arrays.fill(first, 1);
                Arrays.fill(second, 2);
                try (Stream<Number> stream = matrix.columnMajorStream(0, columns / 2)) {
                    assertSame(second, matrixIterator(stream).toArray(second));
                    assertEquals(1, second[columns - 2]);
                    assertEquals(2, second[columns - 1]);
                }
                first[0] = 0.25;
                try (Stream<Number> stream = matrix.columnMajorStream(0, columns / 2)) {
                    final ObjIteratorEx<Number> it = matrixIterator(stream);
                    assertThrows(ArrayStoreException.class, () -> it.toArray(second));
                    assertEquals(0.25, it.next());
                }
            };
            check.run();
            final long[] bytes = allocatedBy(check);
            if (bytes != null) {
                // A snapshot of just the selected columns would take at least 512 KiB per copy.
                final long caller = bytes[0] - bytes[1];
                assertTrue(caller < 128 * 1024, () -> "Allocated " + caller + " bytes for aliased copies");
            }
        }

        @Test
        public void testCopyingAPartialFinalColumnPreservesAnUnreadAliasedCell() {
            for (final boolean liveRow : new boolean[] { true, false }) {
                final Matrix<Integer> source = Matrix.empty(Integer.class).resize(5, 3);
                source.updateAll((i, j) -> i * 10 + j);
                try (Stream<Integer> stream = source.columnMajorStream(0, 2)) {
                    final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                    iterator.advance(7);
                    final Integer[] destination = liveRow ? source.rowView(4) : new Integer[3];
                    // Writing 31 to index 1 must not replace 41 before it has been read.
                    assertSame(destination, iterator.toArray(destination));
                    assertArrayEquals(new Integer[] { 21, 31, 41 }, destination);
                    assertFalse(iterator.hasNext());
                }
            }
        }

        @Test
        public void testVerticalStreamToArray() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            assertArrayEquals(new Object[] { 1, 3, 2, 4 }, matrix.columnMajorStream().toArray());

            final Matrix<Integer> wide = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            assertArrayEquals(new Object[] { 1, 4, 2, 5 }, wide.columnMajorStream(0, 2).toArray());
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 2, 3, 8, 9, Long.MAX_VALUE })
        public void testColumnMajorStream_AdvanceClampsToRemainingValues(final long amount) {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());
            final Integer[] expected = new Integer[] { 1, 4, 7, 2, 5, 8, 3, 6, 9 };
            final int skipped = (int) Math.max(0, Math.min(amount, expected.length));
            try (Stream<Integer> stream = matrix.columnMajorStream()) {
                final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                iterator.advance(amount);
                assertArrayEquals(Arrays.copyOfRange(expected, skipped, expected.length), iterator.toArray());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::next);
            }
        }

        @Test
        public void testColumnMajorStream_CountConsumesOnlyRemainingValues() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());
            try (Stream<Integer> stream = matrix.columnMajorStream()) {
                final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                assertTrue(iterator.hasNext());
                assertEquals(1, iterator.next());
                assertEquals(8, iterator.count());
                assertEquals(0, iterator.count());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::next);
            }
        }

        @Test
        public void testColumnMajorStreamSingleColumnRange() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());

            assertEquals(Arrays.asList(2, 5, 8), matrix.columnMajorStream(1, 2).toList());
            assertArrayEquals(new Object[] { 2, 5, 8 }, matrix.columnMajorStream(1, 2).toArray());
        }

        @Test
        public void testColumnMajorToArrayNullTerminatesOversizedArray() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            try (Stream<Integer> stream = matrix.columnMajorStream(0, 2)) {
                final ObjIteratorEx<Integer> ex = matrixIterator(stream);
                final Integer[] destination = new Integer[] { -1, -1, -1, -1, -1, -1 };
                final Integer[] array = ex.toArray(destination);

                assertSame(destination, array);
                assertArrayEquals(new Integer[] { 1, 3, 2, 4, null, -1 }, array);
            }
        }

        @Test
        public void testColumnMajorIteratorNullArrayRetainsInheritedContract() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[] { 1, 2 }, new Integer[] { 3, 4 });

            try (Stream<Integer> stream = matrix.columnMajorStream()) {
                final ObjIteratorEx<Integer> iterator = matrixIterator(stream);
                assertEquals(1, iterator.next());

                assertThrows(NullPointerException.class, () -> iterator.toArray((Integer[]) null));
                assertArrayEquals(new Integer[] { 3, 2, 4 }, iterator.toArray(new Integer[0]));
                assertFalse(iterator.hasNext());
                assertThrows(NullPointerException.class, () -> iterator.toArray((Integer[]) null));
            }
        }

        @Test
        public void testColumnMajorStream_Empty() {
            final Matrix<String> empty = Matrix.wrap(String.class, new String[0][0]);
            assertEquals(0, empty.columnMajorStream().count());
        }

        @Test
        public void testColumnMajorStream_ZeroRowsKeepLogicalColumnRange() {
            final Matrix<Integer> matrix = Matrix.empty(Integer.class, 3);
            assertEquals(0, matrix.columnMajorStream(1, 3).count());
            assertEquals(2, matrix.columnStreams(1, 3).count());
        }

        @ParameterizedTest
        @CsvSource({ "-1, 0", "2, 3", "-1, 2", "0, 3", "2, 1" })
        public void testColumnMajorStream_WithRange_OutOfBounds(final int fromCol, final int toCol) {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.columnMajorStream(fromCol, toCol));
        }

        @Test
        @SuppressWarnings("deprecation")
        public void aliasedToArrayPreservesPartiallyConsumedCursorOnCovariantArrayStoreExceptionAndShiftedCursor() {
            // Shifted cursor (after next()) with destination aliasing the last backing row.
            final Matrix<Object> m = Matrix.wrap(Object.class, new Object[][] { { "a", "b", "c" }, { "d", "e", "f" }, { "g", "h", "i" } });
            final ObjIteratorEx<Object> antiIt = (ObjIteratorEx<Object>) m.antiDiagonalStream().iterator();
            assertEquals("c", antiIt.next());
            final Object[] lastRow = m.rowView(2);
            final Object[] antiOut = antiIt.toArray(lastRow);
            assertSame(lastRow, antiOut);
            assertEquals("e", antiOut[0]);
            assertEquals("g", antiOut[1]);
            assertNull(antiOut[2]);

            // Covariant Matrix<Number> where row 0 is Integer[] and row 1 is Long[]: passing rowView(0) to toArray
            // stores index 0 (Integer) and fails at index 1 (Long -> Integer[]), leaving element 1 unconsumed.
            final Matrix<Number> cov1 = new Matrix<>(new Number[][] { new Integer[] { 1, 2 }, new Long[] { 3L, 4L } });
            final ObjIteratorEx<Number> mainDiagIt = (ObjIteratorEx<Number>) cov1.mainDiagonalStream().iterator();
            assertThrows(ArrayStoreException.class, () -> mainDiagIt.toArray(cov1.rowView(0)));
            assertTrue(mainDiagIt.hasNext());
            assertEquals(4L, mainDiagIt.next());
            assertFalse(mainDiagIt.hasNext());

            final Matrix<Number> cov2 = new Matrix<>(new Number[][] { new Integer[] { 1, 2 }, new Long[] { 3L, 4L } });
            final ObjIteratorEx<Number> antiDiagIt = (ObjIteratorEx<Number>) cov2.antiDiagonalStream().iterator();
            assertThrows(ArrayStoreException.class, () -> antiDiagIt.toArray(cov2.rowView(0)));
            assertTrue(antiDiagIt.hasNext());
            assertEquals(3L, antiDiagIt.next());
            assertFalse(antiDiagIt.hasNext());

            final Matrix<Number> cov3 = new Matrix<>(new Number[][] { new Integer[] { 1, 2 }, new Long[] { 3L, 4L } });
            final ObjIteratorEx<Number> colMajorIt = (ObjIteratorEx<Number>) cov3.columnMajorStream(0, 1).iterator();
            assertThrows(ArrayStoreException.class, () -> colMajorIt.toArray(cov3.rowView(0)));
            assertTrue(colMajorIt.hasNext());
            assertEquals(3L, colMajorIt.next());
            assertFalse(colMajorIt.hasNext());

            final Matrix<Number> cov4 = new Matrix<>(new Number[][] { new Integer[] { 1, 2 }, new Long[] { 3L, 4L } });
            final ObjIteratorEx<Number> colStreamIt = (ObjIteratorEx<Number>) cov4.columnStreams(1, 2).iterator().next().iterator();
            assertThrows(ArrayStoreException.class, () -> colStreamIt.toArray(cov4.rowView(0)));
            assertTrue(colStreamIt.hasNext());
            assertEquals(4L, colStreamIt.next());
            assertFalse(colStreamIt.hasNext());
        }

        @Test
        @SuppressWarnings("unchecked")
        public void matrixStreamsNeverCaptureOuterInstanceReleaseRowsOnExhaustionAndTileColumnMajorToArray() throws IllegalAccessException {
            final Integer[][] backing = new Integer[80][80];
            for (int i = 0; i < 80; i++) {
                for (int j = 0; j < 80; j++) {
                    backing[i][j] = i * 100 + j;
                }
            }
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, backing);
            // The real backing array: unsafeBackingArray() returns a fresh clone that no iterator could hold.
            final Object rawBacking = matrix.a;

            final List<Stream<?>> streams = List.of(matrix.mainDiagonalStream(), matrix.antiDiagonalStream(), matrix.rowMajorStream(),
                    matrix.columnMajorStream(), matrix.rowStreams(), matrix.columnStreams());

            for (final Stream<?> s : streams) {
                assertFalse(retains(s, matrix), "stream captured Matrix.this");
            }

            // Exhausting each iterator clears its rows reference.
            for (final Supplier<Stream<?>> factory : List.<Supplier<Stream<?>>> of(matrix::mainDiagonalStream, matrix::antiDiagonalStream,
                    matrix::rowMajorStream, matrix::columnMajorStream, matrix::rowStreams, matrix::columnStreams)) {
                final ObjIteratorEx<?> byCount = (ObjIteratorEx<?>) factory.get().iterator();
                assertTrue(byCount.count() > 0);
                assertFalse(retains(byCount, rawBacking));

                final ObjIteratorEx<?> byList = (ObjIteratorEx<?>) factory.get().iterator();
                assertFalse(byList.toList().isEmpty());
                assertFalse(retains(byList, rawBacking));

                final ObjIteratorEx<?> byArray = (ObjIteratorEx<?>) factory.get().iterator();
                assertTrue(byArray.toArray(new Object[0]).length > 0);
                assertFalse(retains(byArray, rawBacking));
            }

            // Tiled columnMajorStream.toArray matches element-by-element column-major order (both full and partially consumed).
            final ObjIteratorEx<Integer> colIt = (ObjIteratorEx<Integer>) matrix.columnMajorStream().iterator();
            assertEquals(Integer.valueOf(0), colIt.next());
            assertEquals(Integer.valueOf(100), colIt.next());
            final Integer[] remainingCols = colIt.toArray(new Integer[0]);
            assertFalse(retains(colIt, rawBacking));
            final List<Integer> expectedColMajor = matrix.columnMajorStream().skip(2).toList();
            assertArrayEquals(expectedColMajor.toArray(new Integer[0]), remainingCols);

            // Single-row columnMajorStream.toArray fast path and fail-fast ArrayStoreException before large allocation.
            final Matrix<Integer> oneRow = Matrix.copyOf(Integer.class, new Integer[][] { backing[0] });
            final ObjIteratorEx<Integer> oneRowColIt = (ObjIteratorEx<Integer>) oneRow.columnMajorStream().iterator();
            assertThrows(ArrayStoreException.class, () -> oneRowColIt.toArray(new String[0]));
            assertArrayEquals(backing[0], oneRowColIt.toArray(new Integer[0]));

            // Degenerate N x 0 rowStreams and 0 x N columnStreams across all 9 matrix classes retain neither matrix nor backing rows.
            final List<AbstractMatrix<?, ?, ?, ?, ?>> nx0All = List.of(BooleanMatrix.wrap(new boolean[3][0]), ByteMatrix.wrap(new byte[3][0]),
                    CharMatrix.wrap(new char[3][0]), ShortMatrix.wrap(new short[3][0]), IntMatrix.wrap(new int[3][0]), LongMatrix.wrap(new long[3][0]),
                    FloatMatrix.wrap(new float[3][0]), DoubleMatrix.wrap(new double[3][0]), Matrix.wrap(String.class, new String[3][0]));
            for (final AbstractMatrix<?, ?, ?, ?, ?> m : nx0All) {
                final Object rs = m.rowStreams();
                assertFalse(retains(rs, m), m.getClass().getSimpleName() + " rowStreams retained matrix");
                // Keep the transposed instance: each transpose() call returns a new matrix.
                final AbstractMatrix<?, ?, ?, ?, ?> transposed = m.transpose();
                final Object cs = transposed.columnStreams();
                assertFalse(retains(cs, transposed), m.getClass().getSimpleName() + " columnStreams retained matrix");
            }
        }
    }

    @Nested
    class RowStreamsTests {

        @Test
        public void testStreamsObserveLiveValuesWhileProducedRowStreamsKeepTheirBackingRow() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            try (Stream<Stream<Integer>> rowStreams = matrix.rowStreams(0, 2);
                 Stream<Stream<Integer>> columnStreams = matrix.columnStreams(0, 2);
                 Stream<Integer> rowMajor = matrix.rowMajorStream(0, 2);
                 Stream<Integer> columnMajor = matrix.columnMajorStream(0, 2);
                 Stream<Integer> mainDiagonal = matrix.mainDiagonalStream();
                 Stream<Integer> antiDiagonal = matrix.antiDiagonalStream()) {
                final ObjIteratorEx<Stream<Integer>> rows = matrixIterator(rowStreams);
                final ObjIteratorEx<Stream<Integer>> columns = matrixIterator(columnStreams);
                try (Stream<Integer> selectedRow = rows.next();
                     Stream<Integer> selectedColumn = columns.next()) {
                    matrix.flipVerticallyInPlace();
                    matrix.set(1, 0, 9);
                    assertEquals(List.of(9, 2), selectedRow.toList());
                    assertEquals(List.of(3, 9), selectedColumn.toList());
                    assertEquals(List.of(3, 4, 9, 2), rowMajor.toList());
                    assertEquals(List.of(3, 9, 4, 2), columnMajor.toList());
                    assertEquals(List.of(3, 2), mainDiagonal.toList());
                    assertEquals(List.of(4, 9), antiDiagonal.toList());
                }
                try (Stream<Integer> nextRow = rows.next();
                     Stream<Integer> nextColumn = columns.next()) {
                    assertEquals(List.of(9, 2), nextRow.toList());
                    assertEquals(List.of(4, 2), nextColumn.toList());
                }
            }
        }

        @Test
        public void testRowStreamsBindWhenProducedAndColumnsFollowSubsequentSwaps() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[] { 1, 2 }, new Integer[] { 3, 4 });
            try (Stream<Stream<Integer>> rows = matrix.rowStreams();
                 Stream<Stream<Integer>> columns = matrix.columnStreams()) {
                final ObjIteratorEx<Stream<Integer>> rowIterator = matrixIterator(rows);
                final Stream<Integer> firstRow = rowIterator.next();
                final Stream<Integer> firstColumn = matrixIterator(columns).next();

                matrix.flipVerticallyInPlace();
                matrix.set(1, 0, 10);
                assertEquals(List.of(10, 2), firstRow.toList());
                assertEquals(List.of(10, 2), rowIterator.next().toList());
                assertEquals(List.of(3, 10), firstColumn.toList());
            }
        }

        @Test
        public void testInnerRowIteratorLeavesOnlyTheFailedAndFollowingValuesAfterARejectedStore() {
            final Matrix<Number> matrix = Matrix.wrap(Number.class, new Number[] { 1, 2.5, 3 });

            for (final int capacity : new int[] { 0, 3 }) {
                try (Stream<Stream<Number>> rows = matrix.rowStreams();
                     Stream<Number> firstRow = matrixIterator(rows).next()) {
                    final ObjIteratorEx<Number> iterator = matrixIterator(firstRow);
                    final Integer[] destination = new Integer[capacity];
                    assertThrows(ArrayStoreException.class, () -> iterator.toArray(destination));
                    if (capacity != 0) {
                        assertArrayEquals(new Integer[] { 1, null, null }, destination);
                    }
                    assertEquals(List.of(2.5, 3), iterator.toList());
                    assertFalse(iterator.hasNext());
                }
            }
        }

        @Test
        public void testRowStreams() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });

            final List<List<Integer>> rows = matrix.rowStreams().map(Stream::toList).toList();

            assertEquals(3, rows.size());
            assertEquals(Arrays.asList(1, 2), rows.get(0));
            assertEquals(Arrays.asList(3, 4), rows.get(1));
            assertEquals(Arrays.asList(5, 6), rows.get(2));
        }

        @Test
        public void testRowStreamsRange() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });

            final List<List<Integer>> rows = matrix.rowStreams(1, 3).map(Stream::toList).toList();

            assertEquals(2, rows.size());
            assertEquals(Arrays.asList(3, 4), rows.get(0));
            assertEquals(Arrays.asList(5, 6), rows.get(1));
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 3, Long.MAX_VALUE })
        public void testRowStreams_OuterCursorAdvanceCountAndExhaustion(final long amount) {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());
            final Integer[][] expected = { new Integer[] { 1, 2, 3 }, new Integer[] { 4, 5, 6 }, new Integer[] { 7, 8, 9 } };
            final int skipped = (int) Math.max(0, Math.min(amount, expected.length));
            try (Stream<Stream<Integer>> stream = matrix.rowStreams()) {
                final ObjIteratorEx<Stream<Integer>> iterator = matrixIterator(stream);
                iterator.advance(amount);
                if (skipped < expected.length) {
                    assertTrue(iterator.hasNext());
                    try (Stream<Integer> values = iterator.next()) {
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
        public void testRowStreamsWithZeroColumnRows() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { {}, {}, {} });

            assertEquals(3, matrix.rowCount());
            assertEquals(0, matrix.columnCount());
            assertTrue(matrix.isEmpty());

            final List<List<Integer>> rows = matrix.rowStreams().map(Stream::toList).toList();

            assertEquals(3, rows.size());
            assertTrue(rows.get(0).isEmpty());
            assertTrue(rows.get(1).isEmpty());
            assertTrue(rows.get(2).isEmpty());
        }

        @Test
        public void testRowStreams_Empty() {
            final Matrix<String> empty = Matrix.wrap(String.class, new String[0][0]);
            assertEquals(0, empty.rowStreams().count());
        }

        @ParameterizedTest
        @CsvSource({ "-1, 2", "0, 3" })
        public void testRowStreams_WithRange_OutOfBounds(final int fromRow, final int toRow) {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.rowStreams(fromRow, toRow));
        }
    }

    @Nested
    class ColumnStreamsTests {

        @Test
        public void testColumnStreams() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });

            final List<List<Integer>> columns = matrix.columnStreams().map(Stream::toList).toList();

            assertEquals(3, columns.size());
            assertEquals(Arrays.asList(1, 4), columns.get(0));
            assertEquals(Arrays.asList(2, 5), columns.get(1));
            assertEquals(Arrays.asList(3, 6), columns.get(2));
        }

        @Test
        public void testColumnStreamsRange() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });

            final List<List<Integer>> columns = matrix.columnStreams(1, 3).map(Stream::toList).toList();

            assertEquals(2, columns.size());
            assertEquals(Arrays.asList(2, 5), columns.get(0));
            assertEquals(Arrays.asList(3, 6), columns.get(1));
        }

        @ParameterizedTest
        @ValueSource(longs = { -1, 0, 1, 3, Long.MAX_VALUE })
        public void testColumnStreams_OuterCursorAdvanceCountAndExhaustion(final long amount) {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());
            final Integer[][] expected = { new Integer[] { 1, 4, 7 }, new Integer[] { 2, 5, 8 }, new Integer[] { 3, 6, 9 } };
            final int skipped = (int) Math.max(0, Math.min(amount, expected.length));
            try (Stream<Stream<Integer>> stream = matrix.columnStreams()) {
                final ObjIteratorEx<Stream<Integer>> iterator = matrixIterator(stream);
                iterator.advance(amount);
                if (skipped < expected.length) {
                    assertTrue(iterator.hasNext());
                    try (Stream<Integer> values = iterator.next()) {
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
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());
            final Integer[] expected = new Integer[] { 2, 5, 8 };
            final int skipped = (int) Math.max(0, Math.min(amount, expected.length));
            try (Stream<Stream<Integer>> columns = matrix.columnStreams(1, 2);
                 Stream<Integer> values = matrixIterator(columns).next()) {
                final ObjIteratorEx<Integer> iterator = matrixIterator(values);
                iterator.advance(amount);
                assertArrayEquals(Arrays.copyOfRange(expected, skipped, expected.length), iterator.toArray());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::next);
            }
        }

        @Test
        public void testColumnStreams_InnerCountConsumesOnlyRemainingValues() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());
            try (Stream<Stream<Integer>> columns = matrix.columnStreams(1, 2);
                 Stream<Integer> values = matrixIterator(columns).next()) {
                final ObjIteratorEx<Integer> iterator = matrixIterator(values);
                assertTrue(iterator.hasNext());
                assertEquals(2, iterator.next());
                assertEquals(2, iterator.count());
                assertEquals(0, iterator.count());
                assertFalse(iterator.hasNext());
                assertThrows(NoSuchElementException.class, iterator::next);
            }
        }

        @Test
        public void testColumnStreams_Empty() {
            final Matrix<String> empty = Matrix.wrap(String.class, new String[0][0]);
            assertEquals(0, empty.columnStreams().count());
        }

        @ParameterizedTest
        @CsvSource({ "-1, 2", "0, 3" })
        public void testColumnStreams_WithRange_OutOfBounds(final int fromCol, final int toCol) {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertThrows(IndexOutOfBoundsException.class, () -> m.columnStreams(fromCol, toCol));
        }
    }

    @Nested
    class LengthTests {

        @Test
        public void testLength() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 } });
            assertEquals(3, matrix.length(matrix.a[0]));
            assertEquals(0, matrix.length(null));
        }
    }

    @Nested
    class ForEachTests {

        @Test
        public void testElementActionsMayStopBeforeVisitingEveryCell() {
            Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> {
                final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 } });
                final IllegalStateException failure = new IllegalStateException("stop");
                final List<Integer> visitedAll = new ArrayList<>();
                final List<Integer> visitedRegion = new ArrayList<>();

                assertSame(failure, assertThrows(IllegalStateException.class, () -> matrix.forEach(value -> {
                    visitedAll.add(value);
                    if (value == 2) {
                        throw failure;
                    }
                })));
                assertSame(failure, assertThrows(IllegalStateException.class, () -> matrix.forEach(0, 1, 0, 3, value -> {
                    visitedRegion.add(value);
                    if (value == 2) {
                        throw failure;
                    }
                })));

                assertEquals(List.of(1, 2), visitedAll);
                assertEquals(List.of(1, 2), visitedRegion);
            });
        }

        @Test
        public void testForEach() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final List<Integer> values = new ArrayList<>();

            matrix.forEach(values::add);

            assertEquals(Arrays.asList(1, 2, 3, 4), values);
        }

        @Test
        public void testForEachRegion() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());
            final List<Integer> values = new ArrayList<>();

            matrix.forEach(1, 3, 1, 3, values::add);

            assertEquals(Arrays.asList(5, 6, 8, 9), values);
        }

        @Test
        public void testForEachWithForcedParallelMode() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final List<Integer> values = Collections.synchronizedList(new ArrayList<>());
            final List<Integer> regionValues = Collections.synchronizedList(new ArrayList<>());

            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> matrix.forEach(values::add));
            Matrices.runWithParallelMode(ParallelMode.FORCE_ON, () -> matrix.forEach(0, 2, 1, 3, regionValues::add));

            assertEquals(6, values.size());
            assertTrue(values.containsAll(Arrays.asList(1, 2, 3, 4, 5, 6)));
            assertEquals(4, regionValues.size());
            assertTrue(regionValues.containsAll(Arrays.asList(2, 3, 5, 6)));
        }

        @Test
        public void testForEachNullAction() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });

            assertThrows(IllegalArgumentException.class, () -> matrix.forEach((Throwables.Consumer<Integer, RuntimeException>) null));
            assertThrows(IllegalArgumentException.class, () -> matrix.forEach(0, 2, 0, 2, (Throwables.Consumer<Integer, RuntimeException>) null));
        }

        @Test
        public void testForEach_EmptyRange() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final List<Integer> collected = new ArrayList<>();
            m.forEach(0, 0, 0, 0, (Throwables.Consumer<Integer, RuntimeException>) collected::add);
            assertEquals(0, collected.size());
        }
    }

    @Nested
    class ToDatasetTests {

        @Test
        public void testToDataset() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final List<String> columnNames = Arrays.asList("A", "B", "C");

            final Dataset dataset = matrix.toDataset(columnNames);

            assertEquals(2, dataset.size());
            assertEquals(3, dataset.columnCount());
            assertEquals(Arrays.asList(1, 4), dataset.getColumn("A"));
            assertEquals(Integer.valueOf(6), dataset.getColumn("C").get(1));
        }

        @Test
        public void testToDatasetWrongColumnCount() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 } });
            assertThrows(IllegalArgumentException.class, () -> matrix.toDataset(Arrays.asList("A", "B")));
        }

        @Test
        public void testDatasetConversionsOwnMutableNamesAndColumns() {
            for (final boolean transposed : new boolean[] { false, true }) {
                final Object shared = new StringBuilder("shared");
                final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[][] { { shared, null }, { "c", "d" } });
                final List<String> names = new ArrayList<>(List.of("first", "second"));
                final Dataset dataset = transposed ? matrix.toTransposedDataset(names) : matrix.toDataset(names);

                assertSame(shared, dataset.get(0, 0));
                assertNull(dataset.get(transposed ? 1 : 0, transposed ? 0 : 1));
                assertEquals(transposed ? "c" : null, dataset.get(0, 1));
                names.set(0, "caller-only");
                assertEquals("first", dataset.getColumnName(0));
                dataset.set(0, 0, "dataset-only");
                assertSame(shared, matrix.get(0, 0));
                matrix.set(1, 1, "matrix-only");
                assertEquals("d", dataset.get(1, 1));
                dataset.addRow(new Object[] { "new-first", "new-second" });
                assertEquals(3, dataset.size());
                assertEquals("new-first", dataset.get(2, 0));
                assertEquals("new-second", dataset.get(2, 1));
                assertEquals(2, matrix.rowCount());
            }
        }

        @Test
        public void testDatasetColumnsPreserveOrderAndNullsAcrossRowBlocks() {
            final List<String> names = List.of("first", "second", "third");
            for (final int height : new int[] { 0, 1, 255, 256, 257, 513 }) {
                final Matrix<Integer> matrix = Matrix.empty(Integer.class).resize(height, names.size());
                matrix.updateAll((i, j) -> (i + j) % 5 == 0 ? null : i * 10 + j);
                final Dataset dataset = matrix.toDataset(names);
                assertEquals(height, dataset.size());
                assertEquals(names.size(), dataset.columnCount());
                for (int i = 0; i < height; i++) {
                    for (int j = 0; j < names.size(); j++) {
                        assertSame(matrix.get(i, j), dataset.get(i, j));
                    }
                }
                dataset.addRow(new Object[] { 9, null, -1 });
                assertEquals(height + 1, dataset.size());
                assertEquals(height, matrix.rowCount());
            }
        }

        @Test
        public void testDatasetNameChecksPreserveConstructorDiagnostics() {
            final Matrix<String> matrix = Matrix.copyOf(String.class, new String[][] { { "a", "b" }, { "c", "d" } });
            assertEquals("Duplicated column names found in: [name, name]",
                    assertThrows(IllegalArgumentException.class, () -> matrix.toDataset(List.of("name", "name"))).getMessage());
            assertEquals("Empty column name found in: [name, ]",
                    assertThrows(IllegalArgumentException.class, () -> matrix.toTransposedDataset(List.of("name", ""))).getMessage());
        }

        @Test
        public void testEmptyMatrixDatasetConversions() {
            final Matrix<Integer> matrix = Matrix.copyOf(Integer.class, new Integer[0][0]);

            final Dataset rowDataset = matrix.toDataset(List.of());
            final Dataset transposedDataset = matrix.toTransposedDataset(List.of());

            assertEquals(0, rowDataset.columnCount());
            assertEquals(0, rowDataset.size());
            assertEquals(0, transposedDataset.columnCount());
            assertEquals(0, transposedDataset.size());
        }

        @Test
        public void testToDatasetNullColumnNames() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 } });
            assertThrows(IllegalArgumentException.class, () -> matrix.toDataset(null));
        }

        @Test
        public void testDatasetConversionsRetainHeaderValidationAndDegenerateShapes() {
            final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[2][2]);
            for (final List<String> names : Arrays.asList(null, List.of("one"), List.of("same", "same"), Arrays.asList("valid", null), List.of("valid", ""))) {
                assertThrows(IllegalArgumentException.class, () -> matrix.toDataset(names));
                assertThrows(IllegalArgumentException.class, () -> matrix.toTransposedDataset(names));
            }

            final Matrix<Object> zeroByTwo = Matrix.empty(Object.class, 2);
            final Matrix<Object> twoByZero = Matrix.wrap(Object.class, new Object[2][0]);
            assertEquals(0, zeroByTwo.toDataset(List.of("a", "b")).size());
            assertEquals(2, zeroByTwo.toDataset(List.of("a", "b")).columnCount());
            assertEquals(0, twoByZero.toTransposedDataset(List.of("a", "b")).size());
            assertEquals(2, twoByZero.toTransposedDataset(List.of("a", "b")).columnCount());
            assertThrows(IllegalArgumentException.class, () -> twoByZero.toDataset(List.of()));
            assertThrows(IllegalArgumentException.class, () -> zeroByTwo.toTransposedDataset(List.of()));
        }

        @Test
        public void testToDatasetRejectsRowsWithZeroColumns() {
            final Matrix<String> matrix = Matrix.wrap(String.class, new String[3][0]);
            assertThrows(IllegalArgumentException.class, () -> matrix.toDataset(List.of()));
        }

        @Test
        public void toDatasetAndToTransposedDatasetRejectConcurrentColumnNameSizeMismatchAndIsolateRows() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "a", "b", "c" }, { "d", null, "f" } });

            final Collection<String> driftingForDataset = new AbstractCollection<>() {
                @Override
                public int size() {
                    return 3; // matches columnCount
                }

                @Override
                public Iterator<String> iterator() {
                    return List.of("c0", "c1").iterator(); // only 2 elements on copy
                }
            };
            assertThrows(IllegalArgumentException.class, () -> m.toDataset(driftingForDataset));

            final Collection<String> driftingForTransposed = new AbstractCollection<>() {
                @Override
                public int size() {
                    return 2; // matches rowCount
                }

                @Override
                public Iterator<String> iterator() {
                    return List.of("r0", "r1", "r2").iterator(); // 3 elements on copy
                }
            };
            assertThrows(IllegalArgumentException.class, () -> m.toTransposedDataset(driftingForTransposed));

            final Dataset ds = m.toDataset(List.of("c0", "c1", "c2"));
            assertEquals(2, ds.size());
            assertEquals(List.of("a", "d"), ds.getColumn("c0"));
            assertEquals(Arrays.asList("b", null), ds.getColumn("c1"));

            final Dataset transposed = m.toTransposedDataset(List.of("r0", "r1"));
            assertEquals(3, transposed.size());
            assertEquals(List.of("a", "b", "c"), transposed.getColumn("r0"));
            assertEquals(Arrays.asList("d", null, "f"), transposed.getColumn("r1"));

            // Mutating matrix after toTransposedDataset must not mutate dataset columns.
            m.set(0, 0, "mutated");
            assertEquals("a", transposed.getColumn("r0").get(0));
        }

        @Test
        public void wideDatasetAndDegenerateDatasetFastPaths() {
            // Wide toDataset (columnCount > 32) and degenerate 0xN / Nx0 datasets.
            final int cols = 80;
            final int rows = 10;
            final Integer[][] data = new Integer[rows][cols];
            final List<String> colNames = new ArrayList<>(cols);
            for (int j = 0; j < cols; j++) {
                colNames.add("c" + j);
                for (int i = 0; i < rows; i++) {
                    data[i][j] = i * 1000 + j;
                }
            }
            final Matrix<Integer> wide = Matrix.wrap(Integer.class, data);
            final Dataset ds = wide.toDataset(colNames);
            assertEquals(rows, ds.size());
            for (int j = 0; j < cols; j++) {
                final List<Object> column = ds.getColumn("c" + j);
                assertEquals(rows, column.size());
                for (int i = 0; i < rows; i++) {
                    assertEquals(i * 1000 + j, column.get(i));
                }
            }

            final Dataset zeroRowDs = Matrix.empty(String.class, 4).toDataset(List.of("a", "b", "c", "d"));
            assertEquals(0, zeroRowDs.size());
            assertEquals(4, zeroRowDs.columnCount());

            final Dataset zeroColTransposed = Matrix.wrap(String.class, new String[3][0]).toTransposedDataset(List.of("r0", "r1", "r2"));
            assertEquals(0, zeroColTransposed.size());
            assertEquals(3, zeroColTransposed.columnCount());
        }
    }

    @Nested
    class ToTransposedDatasetTests {

        @Test
        public void testToTransposedDataset() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final List<String> columnNames = Arrays.asList("Row1", "Row2");

            final Dataset dataset = matrix.toTransposedDataset(columnNames);

            assertEquals(3, dataset.size());
            assertEquals(2, dataset.columnCount());
            assertEquals(Arrays.asList(1, 2, 3), dataset.getColumn("Row1"));
            assertEquals(Integer.valueOf(6), dataset.getColumn("Row2").get(2));
        }

        @Test
        public void testToTransposedDatasetWrongColumnCount() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 } });
            assertThrows(IllegalArgumentException.class, () -> matrix.toTransposedDataset(Arrays.asList("Row1", "Row2")));
        }

        @Test
        public void testToTransposedDatasetNullColumnNames() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 } });
            assertThrows(IllegalArgumentException.class, () -> matrix.toTransposedDataset(null));
        }

        @Test
        public void testTransposedDatasetBulkCopiesLongAndCovariantRowsIntoIndependentColumns() {
            final int width = 1_000;
            final Object[][] data = new Object[3][width];

            for (int i = 0; i < data.length; i++) {
                for (int j = 0; j < width; j++) {
                    data[i][j] = j % 7 == 0 ? null : i * width + j;
                }
            }

            final Matrix<Object> matrix = Matrix.wrap(Object.class, data);
            final Dataset dataset = matrix.toTransposedDataset(List.of("a", "b", "c"));

            assertEquals(3, dataset.columnCount());
            assertEquals(width, dataset.size());

            for (int i = 0; i < data.length; i++) {
                for (int j = 0; j < width; j++) {
                    assertEquals(data[i][j], dataset.get(j, i));
                }
            }

            // Each column owns its storage: writes reach neither the matrix nor a sibling column, and vice versa.
            dataset.set(1, 0, "dataset-only");
            assertEquals(1, matrix.get(0, 1));
            assertEquals(Integer.valueOf(width + 1), dataset.get(1, 1));
            matrix.set(0, 2, "matrix-only");
            assertEquals(Integer.valueOf(2), dataset.get(2, 0));
            dataset.addRow(new Object[] { "x", "y", "z" });
            assertEquals(width + 1, dataset.size());
            assertEquals(width, matrix.columnCount());

            // A legacy matrix may keep narrower String[] rows under an Object element type; the copied columns
            // must still accept any value rather than inherit the row's runtime array type.
            @SuppressWarnings("deprecation")
            final Matrix<Object> covariant = new Matrix<>(new Object[][] { new String[] { "p", "q" }, new String[] { "r", "s" } });
            final Dataset fromCovariant = covariant.toTransposedDataset(List.of("first", "second"));
            fromCovariant.set(0, 0, 42);
            assertEquals(Integer.valueOf(42), fromCovariant.get(0, 0));
            assertEquals("p", covariant.get(0, 0));
            assertEquals("s", fromCovariant.get(1, 1));
        }

        @Test
        public void testTransposedDatasetRejectsShapesItCannotRepresent() {
            final Matrix<String> zeroByThree = Matrix.empty(String.class, 3);
            assertShape(zeroByThree, 0, 3);
            assertThrows(IllegalArgumentException.class, () -> zeroByThree.toTransposedDataset(List.of()));

            // The mirror case was already guarded, and both 0 x 0 forms still work.
            assertThrows(IllegalArgumentException.class, () -> Matrix.wrap(String.class, new String[3][0]).toDataset(List.of()));
            assertEquals(0, Matrix.empty(String.class).toTransposedDataset(List.of()).size());
            assertEquals(0, Matrix.empty(String.class).toDataset(List.of()).size());
        }
    }

    @Nested
    class ToMultilineStringTests {

        @Test
        public void testToMultilineString_Integers() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final String output = m.toMultilineString();
            assertNotNull(output);
            assertTrue(output.contains("1"));
            assertTrue(output.contains("4"));
        }

        @Test
        public void testToMultilineString_Strings() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "a", "b" }, { "c", "d" } });
            final String result = m.toMultilineString();
            assertNotNull(result);
            assertTrue(result.length() > 0);
        }

        @Test
        public void testToMultilineString_Empty() {
            final Matrix<String> empty = Matrix.empty(String.class);
            assertEquals("[]", empty.toMultilineString());
        }
    }

    @Nested
    class AppendToTests {

        @Test
        public void testOversizedRenderingDoesNotAttemptToReserveABuilderForBillionsOfCells() {
            final IllegalStateException stop = new IllegalStateException("first cell");
            final Object[] first = new Object[1 << 15];
            first[0] = new Object() {
                @Override
                public String toString() {
                    throw stop;
                }
            };
            // Only the shape and the first cell are read. Share a row to simulate 2^31 cells.
            final Object[][] rows = new Object[1 << 16][];
            Arrays.fill(rows, first);
            final Matrix<Object> huge = Matrix.newResult(rows, Object.class, first.length);
            final StringBuilder output = new StringBuilder();
            assertSame(stop, assertThrows(IllegalStateException.class, () -> huge.appendTo(output)));
            assertEquals("[", output.toString());
            assertEquals(1 << 24, huge.renderingCapacity(false));
        }

        @Test
        public void testNestedCellsAreCompleteAndStableForAnAppendableThatRetainsItsArguments() {
            final List<CharSequence> parts = new ArrayList<>();
            final Appendable output = new Appendable() {
                @Override
                public Appendable append(final CharSequence value) {
                    parts.add(value);
                    return this;
                }

                @Override
                public Appendable append(final CharSequence value, final int start, final int end) {
                    return append(value.subSequence(start, end));
                }

                @Override
                public Appendable append(final char value) {
                    return append(String.valueOf(value));
                }
            };
            final IllegalStateException stop = new IllegalStateException("nested element");
            final Object invalid = new Object() {
                @Override
                public String toString() {
                    throw stop;
                }
            };
            final Object[] cycle = new Object[1];
            cycle[0] = cycle;
            final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[][] { { new Object[] { 1 }, cycle, new Object[] { 2, invalid } } });
            assertSame(stop, assertThrows(IllegalStateException.class, () -> matrix.appendTo(output)));
            assertEquals("[[1], [[...]], ", String.join("", parts));

            final StringBuilder builder = new StringBuilder();
            assertSame(stop, assertThrows(IllegalStateException.class, () -> matrix.appendTo(builder)));
            assertEquals(String.join("", parts), builder.toString());
        }

        @Test
        public void testLargeArrayCellCanBeFollowedByNestedAndCyclicCells() {
            final String large = "x".repeat(70000);
            final Object[] cycle = new Object[1];
            cycle[0] = cycle;
            final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[][] { { new Object[] { large }, "", cycle, new Object[] { 7 } } });
            final StringBuilder destination = new StringBuilder("before ");
            matrix.appendTo(destination);
            final String row = "[[" + large + "], , [[...]], [7]]";
            assertEquals("before " + row, destination.toString());
            assertEquals(row, matrix.toMultilineString());
            assertEquals("[" + row + "]", matrix.toString());
        }

        @Test
        public void testCollectionCellsDetectCyclesAndRevisitCompletedSiblings() {
            final List<Object> cell = new ArrayList<>();
            final Object[] shared = { cell, new int[] { 1, 2 } };
            cell.add(cell);
            cell.add(shared);
            cell.add(shared);
            assertMultiline(cell, "[[...], [[...], [1, 2]], [[...], [1, 2]]]");

            shared[0] = shared;
            cell.remove(0);
            assertMultiline(cell, "[[[...], [1, 2]], [[...], [1, 2]]]");
        }

        @Test
        public void testDeepMixedContainersDoNotUseTheCallStack() {
            final int depth = 10_000;
            Object cell = 7;
            for (int i = 0; i < depth; i++) {
                cell = List.of((Object) new Object[] { cell });
            }
            assertMultiline(cell, "[".repeat(2 * depth) + "7" + "]".repeat(2 * depth));
        }

        @Test
        public void testOrdinaryCollectionCellsKeepTheirFormattingAndCommitOnlyCompleteCells() {
            final LinkedHashSet<Object> cell = new LinkedHashSet<>();
            cell.add(null);
            cell.add(List.of());
            cell.add(new Object[] { new char[] { 'x', 'y' }, List.of(" z "), new double[] { -0d } });
            assertMultiline(cell, N.toString(cell));

            final IllegalStateException failure = new IllegalStateException();
            cell.add(new Object() {
                @Override
                public String toString() {
                    throw failure;
                }
            });
            final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[] { "ok", cell });
            for (final Appendable out : List.of(new StringBuilder(), new StringWriter())) {
                assertSame(failure, assertThrows(IllegalStateException.class, () -> matrix.appendTo(out)));
                assertEquals("[ok, ", out.toString());
            }
        }

        @Test
        public void testAppendedArraysUseFreshPathsAndCommitOnlyCompleteCells() {
            final Object[] repeated = { "first", null };
            repeated[1] = repeated;
            final Object failing = new Object() {
                @Override
                public String toString() {
                    throw new IllegalStateException();
                }
            };
            final Object[] last = { "unfinished", failing };
            final Matrix<Object> values = Matrix.wrap(Object.class, new Object[] { repeated, 1 }, new Object[] { repeated, last });
            final StringBuilder output = new StringBuilder("prefix ");
            assertThrows(IllegalStateException.class, () -> values.appendTo(output));
            assertEquals("prefix [[first, [...]], 1]\n[[first, [...]], ", output.toString());

            last[1] = new Object[] { repeated };
            output.setLength(0);
            values.appendTo(output);
            assertEquals("[[first, [...]], 1]\n[[first, [...]], [unfinished, [[first, [...]]]]]", output.toString());
            assertEquals(output.toString(), values.toMultilineString());
        }

        @Test
        public void testAppendingManyArrayCellsReusesTraversalStorage() {
            final Object[] cell = { "x", null };
            cell[1] = cell;
            final Matrix<Object> values = Matrix.empty(Object.class).resize(8, 1024, cell);
            final StringBuilder output = new StringBuilder(120_000);
            values.appendTo(output);
            final String expected = output.toString();
            output.setLength(0);

            if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean && bean.isThreadAllocatedMemorySupported()
                    && bean.isThreadAllocatedMemoryEnabled()) {
                final long start = bean.getCurrentThreadAllocatedBytes();
                values.appendTo(output);
                final long allocated = bean.getCurrentThreadAllocatedBytes() - start;
                // The output already fits. A new path table or rendered string per cell would exceed this by an order of magnitude.
                assertTrue(allocated < 65_536, "Allocated " + allocated + " bytes");
                assertEquals(expected, output.toString());
            }
        }

        private static void assertMultiline(final Object cell, final String expected) {
            final Matrix<Object> matrix = singleCellMatrix(cell);
            assertEquals("[" + expected + "]", matrix.toMultilineString());
            for (final Appendable out : List.of(new StringBuilder(), new StringWriter())) {
                matrix.appendTo(out);
                assertEquals("[" + expected + "]", out.toString());
            }
        }

        @Test
        public void cyclicObjectArrayCellsRenderSafelyWithoutStackOverflow() throws IOException {
            final Object[] cyclic = new Object[2];
            cyclic[0] = "self";
            cyclic[1] = cyclic;

            final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[][] { { cyclic, "tail" } });
            final String multiline = matrix.toMultilineString();
            assertEquals("[[self, [...]], tail]", multiline);

            final StringBuilder sb = new StringBuilder();
            matrix.appendTo(sb);
            assertEquals(multiline, sb.toString());

            final StringWriter writerOut = new StringWriter();
            matrix.appendTo(writerOut);
            assertEquals(multiline, writerOut.toString());
        }
    }

    @Nested
    class HashCodeTests {

        @Test
        public void testHashCode() {
            final Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Integer> m3 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 5 } });

            assertEquals(m1.hashCode(), m2.hashCode());
            assertNotEquals(m1.hashCode(), m3.hashCode());
        }

        @Test
        public void testHashCode_Shape2By2() {
            final Matrix<String> m1 = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> m2 = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> m3 = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "X", "D" } });

            assertEquals(m1.hashCode(), m2.hashCode());
            assertNotEquals(m1.hashCode(), m3.hashCode());
        }

        @Test
        public void testHashCode_ArrayTypedElements_AreContentBased() {
            final Matrix<int[]> m1 = Matrix.wrap(int[].class, new int[][][] { { { 1, 2 } } });
            final Matrix<int[]> m2 = Matrix.wrap(int[].class, new int[][][] { { { 1, 2 } } });
            assertNotSame(m1.get(0, 0), m2.get(0, 0));
            assertEquals(m1, m2);
            assertEquals(m1.hashCode(), m2.hashCode());
        }

        @Test
        public void testHashCode_NullFilledRectanglesHaveEqualHashes() {
            final Matrix<String> first = Matrix.wrap(String.class, new String[2][3]);
            final Matrix<String> equal = Matrix.wrap(String.class, new String[2][3]);
            assertEquals(first, equal);
            assertEquals(first.hashCode(), equal.hashCode());
        }

        @Test
        public void hashCodeOfZeroColumnShapesMatchesDeepHashAndEqualsContract() {
            for (final int rows : new int[] { 1, 2, 3, 31, 32, 1000, 123_457 }) {
                final Matrix<String> m = Matrix.wrap(String.class, new String[rows][0]);
                assertEquals(Arrays.deepHashCode(new String[rows][0]), m.hashCode(), "rows=" + rows);
                assertEquals(Matrix.wrap(Integer.class, new Integer[rows][0]).hashCode(), m.hashCode());
            }
        }
    }

    @Nested
    class EqualsTests {

        @Test
        public void testEquals() {
            final Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Integer> m3 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 5 } });
            final Matrix<Integer> m4 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 } });

            assertTrue(m1.equals(m1));
            assertEquals(m1, m2);
            assertNotEquals(m1, m3);
            assertNotEquals(m1, m4);
            assertNotEquals(m1, null);
            assertNotEquals(m1, "not a matrix");
        }

        @Test
        public void testEquals_Shape2By2_NullInput() {
            final Matrix<String> m1 = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> m2 = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> m3 = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "X", "D" } });
            final Matrix<String> m4 = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" } });

            assertTrue(m1.equals(m1));
            assertTrue(m1.equals(m2));
            assertFalse(m1.equals(m3));
            assertFalse(m1.equals(m4));
            assertFalse(m1.equals(null));
            assertFalse(m1.equals("not a matrix"));
        }

        @Test
        public void testEquals_DifferentRowCountsWithEqualColumnCounts() {
            final Matrix<Integer> longer = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Matrix<Integer> shorter = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 } });
            assertFalse(longer.equals(shorter));
            assertFalse(shorter.equals(longer));
        }

        @Test
        public void zeroColumnShapesEqualsFastPath() {
            assertEquals(Matrix.wrap(String.class, new String[5][0]), Matrix.wrap(String.class, new String[5][0]));
            assertFalse(Matrix.wrap(String.class, new String[5][0]).equals(Matrix.wrap(String.class, new String[4][0])));
        }

        @Test
        public void nonArrayFastObjectContractsAndArrayCapableInterfaces() {
            // Non-array element fast paths in hashCode, equals, and toString match deep array semantics.
            final String[][] strBacking = { { "alpha", null, "gamma" }, { "delta", "epsilon", null } };
            final Matrix<String> strMatrix = Matrix.wrap(String.class, strBacking);
            final Matrix<Object> objMatrix = Matrix.copyOf(Object.class, (Object[][]) strBacking);
            assertEquals(Arrays.deepHashCode(strBacking), strMatrix.hashCode());
            assertEquals(objMatrix.hashCode(), strMatrix.hashCode());
            assertEquals(strMatrix, objMatrix);
            assertEquals(objMatrix, strMatrix);
            assertEquals(Arrays.deepToString(strBacking), strMatrix.toString());
            assertEquals("[[], []]", Matrix.wrap(String.class, new String[2][0]).toString());

            // Array-capable interfaces (Cloneable, Serializable) still compare array elements deeply.
            final Matrix<Serializable> ser1 = Matrix.wrap(Serializable.class, new Serializable[][] { { new int[] { 1, 2 } } });
            final Matrix<Serializable> ser2 = Matrix.wrap(Serializable.class, new Serializable[][] { { new int[] { 1, 2 } } });
            assertEquals(ser1, ser2);
            assertEquals(ser1.hashCode(), ser2.hashCode());
            assertEquals("[[[1, 2]]]", ser1.toString());
        }
    }

    @Nested
    class NestedArrayEqualityAndHashingTests {

        private static final int LEVELS = 12;
        private static final int NESTING = 20_000;

        private static final class Leaf {
            int comparisons;
            int hashes;

            @Override
            public boolean equals(final Object other) {
                comparisons++;
                return other instanceof Leaf;
            }

            @Override
            public int hashCode() {
                hashes++;
                return 7;
            }
        }

        private static final class FailingValue {
            int comparisons;
            int hashes;
            IllegalStateException failure;

            @Override
            public boolean equals(final Object other) {
                comparisons++;
                if (failure != null) {
                    throw failure;
                }
                return other instanceof FailingValue;
            }

            @Override
            public int hashCode() {
                hashes++;
                if (failure != null) {
                    throw failure;
                }
                return 17;
            }
        }

        private static void assertCellsEqualAndHash(final Object left, final Object right) {
            assertTrue(singleCellMatrix(left).equals(singleCellMatrix(right)));
            assertTrue(singleCellMatrix(right).equals(singleCellMatrix(left)));
            assertEquals(singleCellMatrix(left).hashCode(), singleCellMatrix(right).hashCode());
            assertEquals(Arrays.deepHashCode(new Object[][] { { left } }), singleCellMatrix(left).hashCode());
        }

        private static void assertCellsDiffer(final Object left, final Object right) {
            assertFalse(singleCellMatrix(left).equals(singleCellMatrix(right)));
            assertFalse(singleCellMatrix(right).equals(singleCellMatrix(left)));
        }

        @Test
        public void testFlatArrayCellsCompareByContentAcrossRuntimeTypes() {
            assertCellsEqualAndHash(new String[] { "a", null }, new Object[] { "a", null });
            assertCellsEqualAndHash(new Integer[] { 1, 2 }, new Number[] { 1, 2 });
            assertCellsEqualAndHash(new String[0], new Object[0]);
            assertCellsEqualAndHash(new String[] { null }, new int[][] { null });
            assertCellsEqualAndHash(new Object[] { new String[] { "a" } }, new Object[] { new Object[] { "a" } });

            assertCellsDiffer(new String[] { "a" }, new String[] { "a", null });
            assertCellsDiffer(new String[] { "a" }, new Object[] { new String[] { "a" } });
            assertCellsDiffer(new Integer[] { 1 }, new int[] { 1 });
        }

        @Test
        public void testFlatArrayCellDiffersFromCyclicArray() {
            final Object[] cyclic = { null };
            cyclic[0] = cyclic;

            assertCellsDiffer(new String[] { "a" }, cyclic);
            assertCellsDiffer(new String[] { null }, cyclic);
        }

        @Test
        public void testFlatArrayCellsMixWithNestedCells() {
            final Object[] cyclic1 = { "x", null };
            cyclic1[1] = cyclic1;
            final Object[] cyclic2 = { "x", null };
            cyclic2[1] = cyclic2;

            final Matrix<Object> left = Matrix.wrap(Object.class,
                    new Object[][] { { new String[] { "a" }, cyclic1, 1 }, { cyclic1, new Integer[] { 2 }, null } });
            final Matrix<Object> right = Matrix.wrap(Object.class,
                    new Object[][] { { new Object[] { "a" }, cyclic2, 1 }, { cyclic2, new Number[] { 2 }, null } });

            assertTrue(left.equals(right));
            assertEquals(left.hashCode(), right.hashCode());

            right.set(1, 1, new Number[] { 2L });
            assertFalse(left.equals(right));
        }

        @Test
        public void testArrayMarkerInterfacesStillRequireDeepEqualityHashingAndRendering() {
            final Matrix<Cloneable> cloneable = Matrix.wrap(Cloneable.class, new Cloneable[] { new int[] { 7, 8 }, new Object[] { new char[] { 'x' } } });
            final Matrix<Serializable> serializable = Matrix.wrap(Serializable.class,
                    new Serializable[] { new int[] { 7, 8 }, new Object[] { new char[] { 'x' } } });
            assertEquals(cloneable, serializable);
            assertEquals(serializable, cloneable);
            assertEquals(cloneable.hashCode(), serializable.hashCode());
            assertEquals("[[[7, 8], [[x]]]]", cloneable.toString());
            assertEquals(cloneable.toString(), serializable.toString());
            assertEquals("[[7, 8], [[x]]]", serializable.toMultilineString());
            ((int[]) cloneable.get(0, 0))[0] = 0;
            assertNotEquals(cloneable, serializable);
        }

        @Test
        public void testDeepArrayEqualityChecksTheLeafAndTheExactCycleTarget() {
            final Object[] leftLeaf = { 1 };
            final Object[] rightLeaf = { 1 };
            final Object[] leftRoot = nestedCell(leftLeaf);
            final Object[] rightRoot = nestedCell(rightLeaf);
            final Matrix<Object> left = singleCellMatrix(leftRoot);
            final Matrix<Object> right = singleCellMatrix(rightRoot);

            assertTrue(left.equals(right));
            rightLeaf[0] = 2;
            assertFalse(left.equals(right));
            leftLeaf[0] = leftRoot;
            rightLeaf[0] = rightRoot;
            assertTrue(left.equals(right));
            rightLeaf[0] = rightRoot[0];
            assertFalse(left.equals(right));
            assertFalse(right.equals(left));
        }

        @Test
        public void testDeepArrayHashUsesCellRelativeDepthAndHandlesRepeatedCalls() {
            final Object[] leaf = { 17 };
            final Object[] root = nestedCell(leaf);
            final Matrix<Object> matrix = singleCellMatrix(root);
            // A singleton array contributes 31 plus the hash of its only element.
            final int base = 31 * (NESTING + 3); // wrappers, leaf, row and outer array
            assertEquals(base + 17, matrix.hashCode());
            leaf[0] = root;
            assertEquals(base, matrix.hashCode());
            leaf[0] = root[0];
            assertEquals(base + 1, matrix.hashCode());
        }

        private static Object[] nestedCell(final Object[] leaf) {
            Object[] cell = leaf;
            for (int i = 0; i < NESTING; i++) {
                cell = new Object[] { cell };
            }
            return cell;
        }

        @Test
        public void testRepeatedChildrenContributeAtEveryPositionWithoutExpandingTheWholeTree() {
            final Leaf leaf = new Leaf();
            Object[] left = { leaf };
            Object[] right = { new Leaf() };
            int hash = 31 + 7;
            // A traversal that expands every occurrence would visit the same leaf 4096 times.
            for (int i = 0; i < 12; i++) {
                left = new Object[] { left, left };
                right = new Object[] { right, right };
                hash = 31 * (31 + hash) + hash;
            }
            final Matrix<Object> first = singleCellMatrix(left);
            final Matrix<Object> second = singleCellMatrix(right);
            assertTrue(first.equals(second));
            assertEquals(62 + hash, first.hashCode());
            assertEquals(62 + hash, second.hashCode());
            assertEquals(1, leaf.comparisons);
            assertEquals(1, leaf.hashes);
        }

        @Test
        public void testAlternatingSharedBranchesDoNotExpandIntoAnExponentialTree() {
            final Leaf leaf = new Leaf();
            Object[] a = { leaf };
            Object[] b = { 11 };
            Object[] x = { new Leaf() };
            Object[] y = { 11 };
            // Each level adds two arrays. Expanding every path would visit the leaf 2,048 times.
            for (int i = 0; i < 12; i++) {
                final Object[] nextA = { a, b };
                final Object[] nextX = { x, y };
                b = new Object[] { b, a };
                y = new Object[] { y, x };
                a = nextA;
                x = nextX;
            }
            final Matrix<Object> first = singleCellMatrix(a);
            final Matrix<Object> second = singleCellMatrix(x);
            assertEquals(first, second);
            assertEquals(Arrays.deepHashCode(new Object[][] { { x } }), first.hashCode());
            assertTrue(leaf.comparisons <= 12, "Leaf comparisons: " + leaf.comparisons);
            assertTrue(leaf.hashes <= 12, "Leaf hashes: " + leaf.hashes);
        }

        @Test
        public void testSharedBranchCanCompareEqualToOneCopyAndUnequalToAnother() {
            final Object[] shared = { new Object[] { 1 }, new Object[] { 2 } };
            final Object[] copy = { new Object[] { 1 }, new Object[] { 2 } };
            final Object[] changed = { new Object[] { 1 }, new Object[] { 3 } };
            final Matrix<Object> left = singleCellMatrix(new Object[] { shared, shared });
            final Matrix<Object> right = singleCellMatrix(new Object[] { copy, changed });
            assertNotEquals(left, right);
            assertNotEquals(right, left);
            changed[1] = new Object[] { 2 };
            assertEquals(left, right);
            assertEquals(left.hashCode(), right.hashCode());
        }

        @Test
        public void testCycleInsideASharedBranchMustBeReevaluatedForEachPathWithinTheCell() {
            final Object[] first = new Object[1];
            final Object[] branch = { new Object[] { first }, new Object[0] };
            first[0] = branch;
            final Object[] second = { branch };
            final Matrix<Object> left = singleCellMatrix(new Object[] { first, second });
            final Object[] other = new Object[1];
            other[0] = new Object[] { new Object[] { other }, new Object[0] };
            final Matrix<Object> right = singleCellMatrix(new Object[] { other, other });

            // The first path closes at depth 1. The second passes through first and closes at depth 2.
            final int firstHash = 31 + (31 * (31 + (31 + 1)) + 1);
            final int secondHash = 31 + (31 * (31 + (31 + 31 + 2)) + 1);
            assertEquals(62 + 31 * (31 + firstHash) + secondHash, left.hashCode());
            assertNotEquals(left, right);
            assertNotEquals(right, left);
        }

        @Test
        public void testSharedBackingRowDoesNotHideDifferencesInLaterRows() {
            final Object[] shared = { new int[] { 1 } };
            final Matrix<Object> left = Matrix.wrap(Object.class, shared, new Object[] { 2 });
            final Matrix<Object> right = Matrix.wrap(Object.class, shared, new Object[] { 3 });
            assertNotEquals(left, right);
            right.set(1, 0, 2);
            assertEquals(left, right);
            assertEquals(left.hashCode(), right.hashCode());
        }

        @Test
        public void testMismatchedArrayLengthsTypesAndRepeatedChildrenCompareUnequalInBothDirections() {
            final Object[] child = { 1 };
            final Object[] repeated = { child, child };
            final Object[][] pairs = { { new int[] { 1 }, new int[] { 2 } }, { child, new int[] { 1 } }, { child, new Object[0] }, { child, null },
                    { repeated, new Object[] { child, new Object[0] } }, { repeated, new Object[] { child, new Object[] { 2 } } },
                    { repeated, new Object[] { child, "different" } } };
            for (final Object[] pair : pairs) {
                final Matrix<Object> left = singleCellMatrix(pair[0]);
                final Matrix<Object> right = singleCellMatrix(pair[1]);
                assertNotEquals(left, right);
                assertNotEquals(right, left);
            }
        }

        @Test
        public void testSharedChildIsReevaluatedUnderDifferentAncestors() {
            final Object[] first = new Object[1];
            final Object[] child = { first };
            first[0] = child;
            final Object[] second = { child };
            final Matrix<Object> matrix = Matrix.wrap(Object.class, new Object[] { first, second });
            // In the first cell the child points to depth 0. In the second, first points back to depth 1.
            assertEquals(31 + (31 * (31 + 62) + 94), matrix.hashCode());

            final Object[] other = new Object[1];
            final Object[] otherChild = { other };
            other[0] = otherChild;
            final Matrix<Object> different = Matrix.wrap(Object.class, new Object[] { other, other });
            assertNotEquals(matrix, different);
            assertNotEquals(different, matrix);
        }

        @Test
        public void testCyclicArraysCompareByContentsAndCycleDepth() {
            final Object[] first = { "head", null, new int[] { 1, 2 } };
            final Object[] second = { "head", null, new int[] { 1, 2 } };
            first[1] = first;
            second[1] = second;

            final Matrix<Object> left = singleCellMatrix(first);
            final Matrix<Object[]> right = Matrix.wrap(Object[].class, new Object[][] { second });
            assertEquals(left, right);
            assertEquals(right, left);
            assertEquals(left.hashCode(), right.hashCode());

            // The second array now points to the first. The reference in the child
            // slot is identical on both sides, but only the left one closes a cycle.
            second[1] = first;
            assertNotEquals(left, right);
            assertNotEquals(right, left);

            second[1] = second;
            second[2] = new int[] { 1, 3 };
            assertNotEquals(left, right);
        }

        @Test
        public void testIndirectCyclesAndRepeatedReferencesAreComparedPerCell() {
            final Object[] a = { null };
            final Object[] b = { null };
            a[0] = new Object[] { a };
            b[0] = new Object[] { b };

            final Matrix<Object> shared = Matrix.wrap(Object.class, new Object[] { a, a });
            final Matrix<Object> independent = Matrix.wrap(Object.class, new Object[] { a, b });
            assertEquals(shared, independent);
            assertEquals(shared.hashCode(), independent.hashCode());

            b[0] = b;
            assertNotEquals(shared, independent);

            final Object[] row = new Object[1];
            row[0] = row;
            final Matrix<Object> self = Matrix.wrap(Object.class, row);
            final Matrix<Object> copy = self.copy();
            assertNotSame(row, copy.rowView(0));
            assertEquals(self, copy);
            assertEquals(self.hashCode(), copy.hashCode());
        }

        @Test
        public void testAcyclicArraysRetainJavaDeepEqualityAndHashCodes() {
            // The two sibling arrays must contribute distinct hashes even when their parent is shared.
            final Object[] repeated = { new double[] { -0d, Double.NaN }, null, new String[] { "a" }, new Integer[] { 1 } };
            final Object[][] rows = { { repeated, repeated }, { null, new boolean[] { false, true } } };
            final Matrix<Object> matrix = Matrix.wrap(Object.class, rows);
            final Matrix<Object> other = matrix.copy();
            other.set(0, 0, new Object[] { new double[] { -0d, Double.NaN }, null, new Object[] { "a" }, new Object[] { 1 } });

            assertEquals(Arrays.deepHashCode(rows), matrix.hashCode());
            assertEquals(matrix, other);
            assertEquals(matrix.hashCode(), other.hashCode());

            other.set(0, 0, new Object[] { new double[] { 0d, Double.NaN }, null, new Object[] { "a" }, new Object[] { 1 } });
            assertNotEquals(matrix, other);
        }

        @Test
        public void testReferenceChildDoesNotHideTheCostOfLargePrimitiveOrScalarSiblings() {
            for (int shape = 0; shape < 3; shape++) {
                final FailingValue value = new FailingValue();
                final Object[] left = branch(value, shape);
                final Object[] right = branch(new FailingValue(), shape);
                final Matrix<Object> a = repeatedTwoCells(left);
                final Matrix<Object> b = repeatedTwoCells(right);

                assertEquals(a, b);
                assertEquals(a.hashCode(), b.hashCode());
                // Reuse the branch through distinct wrappers inside each cell, then re-evaluate it in the next cell.
                assertEquals(2, value.comparisons);
                assertEquals(2, value.hashes);

                value.failure = new IllegalStateException("user code");
                assertSame(value.failure, assertThrows(IllegalStateException.class, () -> a.equals(b)));
                assertSame(value.failure, assertThrows(IllegalStateException.class, a::hashCode));
                value.failure = null;
                right[1] = "changed";
                assertFalse(a.equals(b));
                assertEquals(Arrays.deepHashCode(b.unsafeBackingArray()), b.hashCode());
            }
        }

        private static Object[] branch(final FailingValue value, final int shape) {
            if (shape == 0) {
                return new Object[] { new long[1024], value, new Object[] { 1 } };
            } else if (shape == 1) {
                return new Object[] { new Object[] { 1 }, value, new long[1024] };
            }
            final Object[] values = new Object[64];
            values[0] = new Object[] { 1 };
            values[1] = value;
            return values;
        }

        private static Matrix<Object> repeatedTwoCells(final Object[] branch) {
            final Object[] cell = new Object[257];
            for (int i = 0; i < cell.length; i++) {
                cell[i] = new Object[] { branch };
            }
            return Matrix.wrap(Object.class, new Object[] { cell, cell });
        }

        @Test
        public void testSingleChildArraysCannotEvictSharedBranches() {
            for (int ancestors = 0; ancestors <= 2; ancestors++) {
                final FailingValue value = new FailingValue();
                final Matrix<Object> a = nestedBranches(value, ancestors);
                final Matrix<Object> b = nestedBranches(new FailingValue(), ancestors);

                assertEquals(a, b);
                assertEquals(a.hashCode(), b.hashCode());
                assertEquals(1, value.comparisons, "Active ancestors " + ancestors);
                assertEquals(1, value.hashes, "Active ancestors " + ancestors);
            }
        }

        private static Matrix<Object> nestedBranches(final FailingValue value, final int ancestors) {
            final Object[] inner = new Object[1];
            final Object[] outer = { inner };
            final Object[] links = switch (ancestors) {
                case 0 -> new Object[0];
                case 1 -> new Object[] { inner };
                default -> new Object[] { outer, inner };
            };
            Object[] branch = { value, new Object[6], links };

            for (int level = 0; level < 5; level++) {
                // Fill a complete cache between visits. Losing the branch at each level doubles the work.
                final Object[] parent = new Object[1026];
                parent[0] = parent[parent.length - 1] = branch;
                for (int i = 1; i < parent.length - 1; i++) {
                    parent[i] = new Object[] { new byte[62], links };
                }
                branch = parent;
            }

            inner[0] = branch;
            return singleCellMatrix(new Object[] { outer, null });
        }

        @Test
        public void testExpiredCyclesAreRemovedEvenWhenSeveralEntriesShareABucket() {
            final int count = 64;
            final Matrix<Object> a = cycles(count, false);
            final Matrix<Object> b = cycles(count, false);
            final Matrix<Object> different = cycles(count, true);

            // First each branch points at its parent at depth 1. On the next pass the
            // parent is a different wrapper, and its old parent points to the branch at depth 2.
            final int sixNulls = 31 * 31 * 31 * 31 * 31 * 31;
            final int first = 31 + 31 * (31 + 1) + sixNulls;
            final int second = 31 + 31 * (31 + (31 + 2)) + sixNulls;
            int hash = 1;
            for (int i = 0; i < 2 * count; i++) {
                hash = 31 * hash + (i < count ? first : second);
            }
            assertEquals(62 + hash, a.hashCode());
            assertEquals(a, b);
            assertEquals(a.hashCode(), b.hashCode());
            assertFalse(a.equals(different));
            assertFalse(different.equals(a));
        }

        private static Matrix<Object> cycles(final int count, final boolean repeatLastParent) {
            final Object[] cell = new Object[2 * count];
            for (int i = 0; i < count; i++) {
                final Object[] parent = new Object[1];
                final Object[] branch = { parent, new Object[6] };
                parent[0] = branch;
                cell[i] = parent;
                cell[i + count] = repeatLastParent && i == count - 1 ? parent : new Object[] { branch };
            }
            return singleCellMatrix(cell);
        }

        @Test
        public void testArrayBranchStorageIsReusedAcrossCellsOfDifferentWidths() {
            final Matrix<Object> a = Matrix.empty(Object.class).resize(1, 4096);
            final Matrix<Object> b = a.copy();
            for (int i = 0; i < a.columnCount(); i++) {
                // Exercise linear searches, the optional hash index and clearing a wide index before a narrow cell.
                final int width = i % 2 == 0 ? 2 : 9;
                final Object[][][] x = new Object[width][2][3];
                final Object[][][] y = new Object[width][2][3];
                x[0][0][0] = y[0][0][0] = i;
                a.set(0, i, x);
                b.set(0, i, y);
            }
            final int expected = Arrays.deepHashCode(a.unsafeBackingArray());
            final Runnable check = () -> {
                assertEquals(a, b);
                assertEquals(expected, a.hashCode());
            };
            check.run();
            final long[] bytes = allocatedBy(check);
            if (bytes != null) {
                final long caller = bytes[0] - bytes[1];
                assertTrue(caller < 64 * 1024, () -> "Allocated " + caller + " bytes for nested arrays");
            }
        }

        @Test
        public void testSharedBranchesWithInternalCyclesHaveDepthSensitiveHashesWithoutExpandingEveryPath() {
            final Leaf leaf = new Leaf();
            final Matrix<Object> left = alternatingBranches(leaf);
            final Matrix<Object> right = alternatingBranches(new Leaf());

            assertTrue(left.equals(right));
            // The same branch occurs at depth 1 and, inside a singleton wrapper, at depth 2.
            final int expected = 62 + 31 * (31 + branchHash(1)) + (31 + branchHash(2));
            assertEquals(expected, left.hashCode());
            assertEquals(expected, right.hashCode());
            // Even reusing adjacent siblings, expanding the 24 branch arrays visits this leaf 4,096 times.
            assertTrue(leaf.comparisons <= 4, "Leaf comparisons: " + leaf.comparisons);
            assertTrue(leaf.hashes <= 4, "Leaf hashes: " + leaf.hashes);
        }

        private static Matrix<Object> alternatingBranches(final Leaf leaf) {
            Object[] a = { leaf, null };
            a[1] = a;
            Object[] b = new Object[1];
            b[0] = new Object[] { b };
            for (int level = 0; level < LEVELS; level++) {
                final Object[] next = { a, b };
                // Vary the arity so the coefficient of the nesting depth stays nonzero after int overflow.
                b = new Object[] { b, a, a };
                a = next;
            }
            return singleCellMatrix(new Object[] { a, new Object[] { a } });
        }

        private static int branchHash(final int depth) {
            int a = 31 * (31 + 7) + depth + LEVELS;
            int b = 31 + 31 + depth + LEVELS;
            for (int level = 0; level < LEVELS; level++) {
                final int next = 31 * (31 + a) + b;
                b = 31 * (31 * (31 + b) + a) + a;
                a = next;
            }
            return a;
        }

        @ParameterizedTest
        @ValueSource(ints = { 0, 1, 2 })
        public void testBranchesReturningToASharedAncestorKeepItsDepth(final int wrappers) {
            final Leaf leaf = new Leaf();
            final Matrix<Object> left = rootCycle(leaf, wrappers);
            final Matrix<Object> right = rootCycle(new Leaf(), wrappers);
            assertEquals(left, right);

            // Every path goes through the same initial chain, regardless of the branch depth.
            int hash = 31 * (31 + 7) + wrappers;
            for (int level = 0; level < LEVELS; level++) {
                // Three children keep the coefficient of the back reference odd through int overflow.
                hash = 31 * (31 * (31 + hash) + (31 + hash)) + hash;
            }
            final int expected = 62 + 31 * (wrappers + 1) + hash; // One row, one cell and the initial chain.
            assertEquals(expected, left.hashCode());
            assertEquals(expected, right.hashCode());
            // Expanding each path separately visits the leaf 3^LEVELS times.
            assertTrue(leaf.comparisons <= 4, "Leaf comparisons: " + leaf.comparisons);
            assertTrue(leaf.hashes <= 4, "Leaf hashes: " + leaf.hashes);
        }

        private static Matrix<Object> rootCycle(final Leaf leaf, final int wrappers) {
            return singleCellMatrix(rootCycleCell(leaf, wrappers));
        }

        private static Object[] rootCycleCell(final Leaf leaf, final int wrappers) {
            final Object[] root = new Object[1];
            Object[] branch = { leaf, root };
            for (int level = 0; level < LEVELS; level++) {
                branch = new Object[] { branch, new Object[] { branch }, branch };
            }
            root[0] = branch;
            Object[] cell = root;
            for (int i = 0; i < wrappers; i++) {
                cell = new Object[] { cell };
            }
            return cell;
        }

        @ParameterizedTest
        @ValueSource(booleans = { false, true })
        public void testUnrelatedSiblingsDoNotExpandASharedCycle(final boolean referenceSibling) {
            final Leaf leaf = new Leaf();
            final Object[] left = { 17, rootCycleCell(leaf, 0), referenceSibling ? new Object[] { 5 } : new int[] { 5 } };
            final Object[] right = { 17, rootCycleCell(new Leaf(), 0), referenceSibling ? new Object[] { 5 } : new int[] { 5 } };
            final Matrix<Object> a = singleCellMatrix(left);
            final Matrix<Object> b = singleCellMatrix(right);

            // The middle child's root stays at depth 1 throughout its traversal.
            int branch = 31 * (31 + 7) + 1;
            for (int level = 0; level < LEVELS; level++) {
                branch = 31 * (31 * (31 + branch) + (31 + branch)) + branch;
            }
            final int expected = 62 + 31 * (31 * (31 + 17) + (31 + branch)) + Arrays.hashCode(new int[] { 5 });
            assertEquals(a, b);
            assertEquals(expected, a.hashCode());
            assertEquals(expected, b.hashCode());
            assertTrue(leaf.comparisons <= 4, "Leaf comparisons: " + leaf.comparisons);
            assertTrue(leaf.hashes <= 4, "Leaf hashes: " + leaf.hashes);
        }

        @Test
        public void testCachedBranchesExpireWhenAFrameIsReusedForADifferentAncestor() {
            final Object[] first = new Object[1];
            final Object[] branch = { first, new Object[6] };
            first[0] = branch;
            final Object[] second = { branch };
            final Matrix<Object> left = singleCellMatrix(new Object[] { first, second });

            final Object[] x = new Object[1];
            final Object[] y = { x, new Object[6] };
            x[0] = y;
            final Matrix<Object> right = singleCellMatrix(new Object[] { x, x });

            // The second path enters through the same branch at the same depth, but the
            // first path's ancestor has gone. The cycle now closes at the branch itself.
            final int firstHash = 31 + pairHash(1);
            final int secondHash = 31 + pairHash(31 + 2);
            assertEquals(62 + 31 * (31 + firstHash) + secondHash, left.hashCode());
            assertEquals(62 + 31 * (31 + firstHash) + firstHash, right.hashCode());
            assertFalse(left.equals(right));
            assertFalse(right.equals(left));
        }

        @Test
        public void testCachedBranchesKeepRootReferencesFixedWhileTheirInternalCyclesMove() {
            final Object[] root = new Object[2];
            // Include enough entries to exercise cache reuse even for this small graph.
            final Object[] shared = { root, null, null, null, null, null, null, null };
            shared[1] = shared;
            root[0] = shared;
            root[1] = new Object[] { shared };

            // The first reference contributes zero in both places. The self-cycle contributes 1, then 2.
            final int trailingNulls = 31 * 31 * 31 * 31 * 31 * 31;
            final int atOne = (31 * 31 + 1) * trailingNulls;
            final int atTwo = (31 * 31 + 2) * trailingNulls;
            assertEquals(62 + 31 * (31 + atOne) + (31 + atTwo), singleCellMatrix(root).hashCode());
        }

        @ParameterizedTest
        @ValueSource(ints = { -1, 0, 2 })
        public void testMovingAnEnclosingBranchShiftsOnlyTheCyclesInsideIt(final int outerReferenceIndex) {
            final Object[] left = movingBranch(outerReferenceIndex);
            final Object[] right = movingBranch(outerReferenceIndex);
            final int expected = 62 + uncachedHash(left, new IdentityHashMap<>());
            assertEquals(expected, singleCellMatrix(left).hashCode());
            assertEquals(expected, singleCellMatrix(right).hashCode());
            assertEquals(singleCellMatrix(left), singleCellMatrix(right));
            assertFalse(singleCellMatrix(left).equals(singleCellMatrix(movingBranch(outerReferenceIndex == 0 ? 2 : 0))));
        }

        private static Object[] movingBranch(final int outerReferenceIndex) {
            final Object[] outer = new Object[2];
            final Object[] inner = new Object[2];
            final Object[] shared = { inner, null, inner, new Object[5] };
            // Try a single ancestor and both discovery orders for two different ancestors.
            if (outerReferenceIndex >= 0) {
                shared[outerReferenceIndex] = outer;
            }
            shared[1] = shared;
            inner[0] = shared;
            inner[1] = new Object[] { shared };
            outer[0] = inner;
            outer[1] = new Object[0];
            // Visit the whole graph at two depths, and its shared branch at two depths within each visit.
            return new Object[] { outer, new Object[] { outer } };
        }

        // Small test graphs can afford an independent traversal of every path.
        private static int uncachedHash(final Object[] array, final IdentityHashMap<Object[], Integer> path) {
            final Integer depth = path.get(array);
            if (depth != null) {
                return depth;
            }
            path.put(array, path.size());
            int hash = 1;
            for (final Object value : array) {
                if (value instanceof Object[] child) {
                    hash = 31 * hash + uncachedHash(child, path);
                } else if (value instanceof long[] longs) {
                    hash = 31 * hash + Arrays.hashCode(longs);
                } else {
                    hash = 31 * hash + Objects.hashCode(value);
                }
            }
            path.remove(array);
            return hash;
        }

        @Test
        public void testEnteringTheSameCycleThroughAnotherMemberChangesWhereTheTraversalStops() {
            // Use a large enough second child to exercise the decision to cache this pair.
            final Object[] a = { null, new Object[6] };
            final Object[] b = { a, new Object[6] };
            a[0] = b;
            final Matrix<Object> left = singleCellMatrix(new Object[] { a, b });

            final Object[] x = { null, new Object[6] };
            final Object[] y = { x, new Object[6] };
            x[0] = y;
            final Object[] copyOfY = { x, new Object[6] };
            final Matrix<Object> right = singleCellMatrix(new Object[] { x, copyOfY });

            // The pair (a, x) matches under the first child. Under the second, only b is an ancestor.
            assertFalse(left.equals(right));
            assertFalse(right.equals(left));
            final int cycleHash = pairHash(pairHash(1));
            assertEquals(62 + 31 * (31 + cycleHash) + cycleHash, left.hashCode());
            assertEquals(62 + 31 * (31 + cycleHash) + pairHash(pairHash(pairHash(2))), right.hashCode());
        }

        private static int pairHash(final int first) {
            return 31 * (31 + first) + Arrays.hashCode(new Object[6]);
        }

        @Test
        public void testShortSharedBranchWithAnExpensiveLeafIsStillWorthCaching() {
            final Leaf leaf = new Leaf();
            final Matrix<Object> left = sharedWideLeaf(leaf);
            final Matrix<Object> right = sharedWideLeaf(new Leaf());
            assertEquals(left, right);
            assertEquals(left.hashCode(), right.hashCode());
            assertEquals(1024, leaf.comparisons);
            assertEquals(1024, leaf.hashes);
        }

        @Test
        public void testDistinctFlatLeavesDoNotEvictSharedBranches() {
            final Leaf leaf = new Leaf();
            final Matrix<Object> left = branchesSeparatedByFlatLeaves(leaf);
            final Matrix<Object> right = branchesSeparatedByFlatLeaves(new Leaf());

            assertEquals(left, right);
            assertEquals(left.hashCode(), right.hashCode());
            assertEquals(1, leaf.comparisons);
            assertEquals(1, leaf.hashes);
        }

        private static Matrix<Object> branchesSeparatedByFlatLeaves(final Leaf leaf) {
            Object[] branch = { leaf, new Object[3], new Object[3] };
            for (int level = 0; level < 11; level++) {
                // Fill the entire leaf cache between two visits to the same branch.
                final Object[] parent = new Object[1026];
                parent[0] = parent[parent.length - 1] = branch;
                for (int i = 1; i < parent.length - 1; i++) {
                    parent[i] = new Object[] { new byte[63] };
                }
                branch = parent;
            }
            // Fill the small table slots before forcing the leaf index to grow and evict entries.
            return singleCellMatrix(new Object[] { new int[1][64], new int[1][64], new int[1][64], new int[1][64], branch });
        }

        @ParameterizedTest
        @CsvSource({ "false, false", "true, false", "true, true" })
        public void testTemporaryCyclesDoNotEvictSharedBranches(final boolean twoAncestors, final boolean sharedCycle) {
            final Leaf leaf = new Leaf();
            final Matrix<Object> left = branchesSeparatedByCycles(leaf, twoAncestors, sharedCycle);
            final Matrix<Object> right = branchesSeparatedByCycles(new Leaf(), twoAncestors, sharedCycle);

            assertEquals(left, right);
            assertEquals(left.hashCode(), right.hashCode());
            assertEquals(1, leaf.comparisons);
            assertEquals(1, leaf.hashes);
        }

        private static Matrix<Object> branchesSeparatedByCycles(final Leaf leaf, final boolean twoAncestors, final boolean sharedCycle) {
            final Object[] enclosing = new Object[2];
            Object[] branch = { leaf, sharedCycle ? enclosing : new Object[3], new Object[6] };
            for (int level = 0; level < 10; level++) {
                final Object[] inner = new Object[1024];
                final Object[] outer = { inner, null };
                // Each entry depends on this occurrence of inner. All 1,024 expire before
                // the second visit to branch. Evicting branch doubles the work at each level.
                for (int i = 0; i < inner.length; i++) {
                    inner[i] = new Object[] { twoAncestors ? outer : inner, inner, null, null, null, null, null, null };
                }
                branch = new Object[] { branch, outer, branch };
            }
            // A reference to the enclosing array remains valid across all of the short-lived cycles.
            enclosing[0] = branch;
            return singleCellMatrix(new Object[] { enclosing, null });
        }

        @Test
        public void testSharedFlatLeavesAreReusedWithinOneTraversalOnly() {
            final Leaf leaf = new Leaf();
            final Object[] leftRow = new Object[1024];
            final Object[] rightRow = new Object[1024];
            Arrays.fill(leftRow, leaf);
            Arrays.fill(rightRow, new Leaf());
            final Matrix<Object> left = repeatedBranch(leftRow);
            final Matrix<Object> right = repeatedBranch(rightRow);

            assertEquals(left, right);
            assertEquals(left.hashCode(), right.hashCode());
            assertEquals(leftRow.length, leaf.comparisons);
            assertEquals(leftRow.length, leaf.hashes);

            // Arrays are mutable, so no cached value can survive the end of an operation.
            rightRow[0] = "changed";
            assertFalse(left.equals(right));
            assertEquals(62 + Arrays.deepHashCode((Object[]) right.get(0, 0)), right.hashCode());
        }

        @ParameterizedTest
        @ValueSource(booleans = { false, true })
        public void testAdditionalFlatLeavesReuseOnlyMatchingPairs(final boolean spill) {
            final Leaf first = new Leaf();
            final Leaf second = new Leaf();
            final Object[] a = { first, new byte[63] };
            final Object[] b = { second, new byte[63] };
            final Object[] x = { new Leaf(), new byte[63] };
            final Object[] y = { new Leaf(), new byte[63] };
            final int[][][] prefix = new int[spill ? 4 : 0][1][64];
            final Matrix<Object> left = singleCellMatrix(new Object[] { prefix, a, b, new Object[] { a }, new Object[] { b } });
            final Matrix<Object> right = singleCellMatrix(new Object[] { prefix, x, y, new Object[] { x }, new Object[] { y } });

            assertEquals(left, right);
            assertEquals(left.hashCode(), right.hashCode());
            assertEquals(1, first.comparisons);
            assertEquals(1, second.comparisons);
            assertEquals(1, first.hashes);
            assertEquals(1, second.hashes);

            // The last occurrence now has the same left-hand array but a different right-hand array.
            final Object[] different = { new Leaf(), new byte[62] };
            final Matrix<Object> changed = singleCellMatrix(new Object[] { prefix, x, y, new Object[] { x }, new Object[] { different } });
            assertFalse(left.equals(changed));
            assertFalse(changed.equals(left));
        }

        @Test
        public void testSingletonLeavesKeepTheirContentsAcrossTheCacheThreshold() {
            // Grow the flat table index before visiting nulls, scalars and
            // one-row tables just below and at the 64-slot threshold (including the wrapper).
            final byte[][] small = new byte[1][62];
            final byte[][] large = new byte[1][63];
            final Object[] left = { new int[5][1][64], new int[1][64], new Object[] { null }, new Object[] { 7 }, small, large, small, large };
            final Object[] right = { new int[5][1][64], new int[1][64], new Object[] { null }, new Object[] { 7 }, new byte[1][62], new byte[1][63],
                    new byte[1][62], new byte[1][63] };
            final Matrix<Object> a = singleCellMatrix(left);
            final Matrix<Object> b = singleCellMatrix(right);

            assertEquals(a, b);
            assertEquals(62 + Arrays.deepHashCode(left), a.hashCode());
            assertEquals(a.hashCode(), b.hashCode());
            for (int i = 6; i < right.length; i++) {
                final byte[] row = ((byte[][]) right[i])[0];
                row[row.length - 1] = 1;
                assertFalse(a.equals(b));
                assertFalse(b.equals(a));
                assertEquals(62 + Arrays.deepHashCode(right), b.hashCode());
                row[row.length - 1] = 0;
            }
        }

        @Test
        public void testSharedOneRowPrimitiveTableIsComparedWithEachDistinctCounterpart() {
            final int[][] table = new int[1][1024];
            final int[][] a = new int[1][1024];
            final int[][] b = new int[1][1024];
            final Matrix<Object> left = singleCellMatrix(new Object[] { new Object[] { table }, new Object[] { table }, new Object[] { table } });
            final Matrix<Object> right = singleCellMatrix(new Object[] { new Object[] { a }, new Object[] { a }, new Object[] { b } });

            assertEquals(left, right);
            assertEquals(62 + Arrays.deepHashCode((Object[]) left.get(0, 0)), left.hashCode());
            assertEquals(left.hashCode(), right.hashCode());

            // The repeated pair can be reused, but the third path reaches a different right-hand table.
            b[0][1023] = 1;
            assertFalse(left.equals(right));
            assertFalse(right.equals(left));
            assertEquals(62 + Arrays.deepHashCode((Object[]) right.get(0, 0)), right.hashCode());
        }

        @Test
        public void testFlatTableMustMatchBothIdentitiesEvenWhenPairsShareABucket() {
            final int[][][] prefix = new int[4][1][64];
            final int[][] table = new int[1][64];
            final Matrix<Object> left = singleCellMatrix(new Object[] { prefix, table, table, new Object[] { table } });

            // The fifth table creates an eight-bucket index. Among nine possible right-hand
            // tables at least two share a bucket for this left table, regardless of identity hashes.
            final int[][][] peers = new int[9][1][64];
            for (int i = 0; i < peers.length; i++) {
                for (int j = i + 1; j < peers.length; j++) {
                    final Matrix<Object> right = singleCellMatrix(new Object[] { prefix, peers[i], peers[j], new Object[] { peers[i] } });
                    assertEquals(left, right);
                    assertEquals(left.hashCode(), right.hashCode());

                    peers[j][0][63] = 1;
                    assertFalse(left.equals(right));
                    assertFalse(right.equals(left));
                    peers[j][0][63] = 0;
                }
            }
        }

        @ParameterizedTest
        @CsvSource({ "1, true", "2, false", "4, false", "5, false", "8, false", "33, false" })
        public void testFlatTablesReuseStorageAcrossCells(final int tables, final boolean shared) {
            final int columns = Math.min(8192, 32_768 / tables);
            final Matrix<Object> left = Matrix.empty(Object.class).resize(1, columns);
            final Matrix<Object> right = left.copy();
            for (int i = 0; i < columns; i++) {
                final int[][][] a = new int[tables][1][64];
                final int[][][] b = new int[tables][1][64];
                a[0][0][0] = b[0][0][0] = i;
                // Cover a repeated table behind a wrapper and cells with many distinct tables.
                left.set(0, i, shared ? new Object[] { a[0], new Object[] { a[0] } } : a);
                right.set(0, i, shared ? new Object[] { b[0], new Object[] { b[0] } } : b);
            }
            final int expected = Arrays.deepHashCode(left.unsafeBackingArray());
            final Runnable compare = () -> {
                assertEquals(left, right);
                assertEquals(expected, left.hashCode());
            };
            compare.run();
            final long[] bytes = allocatedBy(compare);
            if (bytes != null) {
                final long caller = bytes[0] - bytes[1];
                assertTrue(caller < 64 * 1024, () -> "Allocated " + caller + " bytes for flat tables");
            }
        }

        @Test
        public void testFlatTableResultsExpireBetweenCells() {
            final Leaf leaf = new Leaf();
            final Object[] a = { leaf, new byte[63] };
            final Object[] b = { new Leaf(), new byte[63] };
            final Object[] leftCell = { a, new Object[] { a } };
            final Object[] rightCell = { b, new Object[] { b } };
            final Matrix<Object> left = Matrix.wrap(Object.class, new Object[] { leftCell, leftCell });
            final Matrix<Object> right = Matrix.wrap(Object.class, new Object[] { rightCell, rightCell });

            assertEquals(left, right);
            assertEquals(left.hashCode(), right.hashCode());
            assertEquals(2, leaf.comparisons);
            assertEquals(2, leaf.hashes);
        }

        @Test
        public void testFrequentlyUsedFlatTableSurvivesEvictionAndExpiresInTheNextCell() {
            final Leaf leaf = new Leaf();
            final Object[] table = { leaf, new byte[63] };
            final Object[] other = { new Leaf(), new byte[63] };
            final Object[] leftCell = new Object[4097];
            final Object[] rightCell = new Object[leftCell.length];
            for (int i = 0; i < leftCell.length; i++) {
                // Fill and recycle the entire index several times, visiting the same pair throughout.
                leftCell[i] = i % 32 == 0 ? table : new byte[1][63];
                rightCell[i] = i % 32 == 0 ? other : new byte[1][63];
            }
            final Matrix<Object> left = Matrix.wrap(Object.class, new Object[] { leftCell, new Object[] { table, null } });
            final Matrix<Object> right = Matrix.wrap(Object.class, new Object[] { rightCell, new Object[] { other, null } });

            assertEquals(left, right);
            assertEquals(left.hashCode(), right.hashCode());
            assertEquals(2, leaf.comparisons);
            assertEquals(2, leaf.hashes);

            // The last reference on the left now has a different right-hand counterpart.
            rightCell[rightCell.length - 1] = new Object[] { new Leaf(), new byte[62] };
            assertFalse(left.equals(right));
            assertFalse(right.equals(left));
            assertEquals(Arrays.deepHashCode(right.unsafeBackingArray()), right.hashCode());
        }

        @Test
        public void testCacheLookupsReuseStorageForHitsAndMisses() {
            final Object[] leftCell = mixedLeaves();
            final Matrix<Object> left = singleCellMatrix(leftCell);
            final Matrix<Object> right = singleCellMatrix(mixedLeaves());
            final int expected = 62 + Arrays.deepHashCode(leftCell);
            final Runnable compare = () -> {
                assertEquals(left, right);
                assertEquals(expected, left.hashCode());
            };
            compare.run();

            final long[] bytes = allocatedBy(compare);
            if (bytes != null) {
                // Even one temporary pair per shared table visit would exceed this budget.
                final long caller = bytes[0] - bytes[1];
                assertTrue(caller < 64 * 1024, () -> "Allocated " + caller + " bytes for array lookups");
            }
        }

        private static Object[] mixedLeaves() {
            final Object[] cell = new Object[16_384];
            final int[][] table = new int[1][128];
            for (int i = 0; i < cell.length; i++) {
                cell[i] = switch (i % 4) {
                    case 0 -> new Object[] { table };
                    case 1 -> new Object[] { null };
                    case 2 -> new Object[] { new byte[1] };
                    default -> new Object[] { i, 0 };
                };
            }
            return cell;
        }

        @Test
        public void testSharedPrimitiveArrayAndItsNeighborAreScannedOnce() {
            final Leaf leaf = new Leaf();
            final Matrix<Object> left = repeatedBranch(new Object[] { new int[1024], leaf });
            final Matrix<Object> right = repeatedBranch(new Object[] { new int[1024], new Leaf() });
            assertEquals(left, right);
            assertEquals(left.hashCode(), right.hashCode());
            assertEquals(1, leaf.comparisons);
            assertEquals(1, leaf.hashes);
        }

        private static Matrix<Object> sharedWideLeaf(final Leaf leaf) {
            final Object[] values = new Object[1024];
            Arrays.fill(values, leaf);
            return repeatedBranch(new Object[] { values, new Object[0] });
        }

        @Test
        public void testSharedBranchesWithTwoActiveAncestorsAvoidExpandingEveryPath() {
            final Leaf leaf = new Leaf();
            final Object[] cell = twoAncestors(leaf, 9);
            final Matrix<Object> left = singleCellMatrix(cell);
            final Matrix<Object> right = singleCellMatrix(twoAncestors(new Leaf(), 9));
            assertEquals(left, right);
            assertEquals(left.hashCode(), right.hashCode());
            // Each level has three paths to its child. Without reuse these nine levels visit the leaf 19,683 times.
            assertTrue(leaf.comparisons < 10, () -> "Compared the leaf " + leaf.comparisons + " times");
            assertTrue(leaf.hashes < 10, () -> "Hashed the leaf " + leaf.hashes + " times");
            assertEquals(62 + uncachedHash(cell, new IdentityHashMap<>()), left.hashCode());
        }

        private static Object[] twoAncestors(final Leaf leaf, final int levels) {
            final Object[] outer = new Object[1];
            final Object[] inner = new Object[1];
            outer[0] = inner;
            Object[] branch = { leaf, outer, inner };
            for (int level = 0; level < levels; level++) {
                branch = new Object[] { branch, new Object[] { branch }, branch };
            }
            inner[0] = branch;
            return new Object[] { null, outer };
        }

        @Test
        public void testLeavingTheInnerAncestorExpiresTheSharedBranch() {
            final Object[] left = changingAncestor(false);
            final Object[] right = changingAncestor(true);
            // The outer dependency stays live, but the second visit on the left closes the
            // inner cycle at the branch itself. Reusing the first result would hide the difference.
            assertFalse(singleCellMatrix(left).equals(singleCellMatrix(right)));
            assertFalse(singleCellMatrix(right).equals(singleCellMatrix(left)));
            assertEquals(62 + uncachedHash(left, new IdentityHashMap<>()), singleCellMatrix(left).hashCode());
            assertEquals(62 + uncachedHash(right, new IdentityHashMap<>()), singleCellMatrix(right).hashCode());
        }

        private static Object[] changingAncestor(final boolean repeatInner) {
            final Object[] outer = new Object[2];
            final Object[] inner = new Object[1];
            final Object[] branch = { outer, inner, new Object[6] };
            inner[0] = branch;
            outer[0] = inner;
            outer[1] = repeatInner ? inner : new Object[] { branch };
            return new Object[] { null, outer };
        }

        @Test
        public void testSharedBranchesAlsoCountTheCostOfPrimitiveArrayLeaves() {
            final Leaf leaf = new Leaf();
            final Matrix<Object> left = repeatedBranch(new Object[] { new int[1024], new Object[0], new Object[0], leaf });
            final Matrix<Object> right = repeatedBranch(new Object[] { new int[1024], new Object[0], new Object[0], new Leaf() });
            assertEquals(left, right);
            assertEquals(left.hashCode(), right.hashCode());
            // The counter follows the costly leaf. Only one of the 512 paths should scan it.
            assertEquals(1, leaf.comparisons);
            assertEquals(1, leaf.hashes);
        }

        private static Matrix<Object> repeatedBranch(final Object[] branch) {
            final Object[] cell = new Object[512];
            for (int i = 0; i < cell.length; i++) {
                cell[i] = new Object[] { branch };
            }
            return singleCellMatrix(cell);
        }

        @Test
        public void testShortParentsInheritTheWeightOfAlreadyCachedChildren() {
            final Leaf leaf = new Leaf();
            final Matrix<Object> left = cachedChildren(leaf);
            final Matrix<Object> right = cachedChildren(new Leaf());
            assertEquals(left, right);
            assertEquals(left.hashCode(), right.hashCode());
            assertEquals(1, leaf.comparisons);
            assertEquals(1, leaf.hashes);
        }

        private static Matrix<Object> cachedChildren(final Leaf leaf) {
            final Object[] shared = { new Object[3], new Object[3] };
            final Object[] parent = { shared, shared, leaf };
            final Object[] cell = new Object[513];
            cell[0] = shared; // Both children of parent will be cache hits on its very first visit.
            for (int i = 1; i < cell.length; i++) {
                cell[i] = new Object[] { parent };
            }
            return singleCellMatrix(cell);
        }

        @ParameterizedTest
        @ValueSource(ints = { 1, 80 })
        public void testSharedIndirectCyclesReuseCompletedBranchesAtDifferentDepths(final int wrappers) {
            final int levels = 20;
            final Leaf leaf = new Leaf();
            final Object[] graph = indirectCycles(leaf, levels, wrappers);
            final Matrix<Object> left = singleCellMatrix(graph);
            final Matrix<Object> right = singleCellMatrix(indirectCycles(new Leaf(), levels, wrappers));
            assertEquals(left, right);
            assertEquals(singleCellMatrix(new Object[] { graph }), singleCellMatrix(new Object[] { graph }));

            // At depth d a wrapped back reference contributes 31 * wrappers + d. Use the
            // previous level at depths d + 1 and d + 2. Track the constant and the
            // coefficient of d separately so the oracle doesn't expand 2^20 paths.
            int hash = 31 + 7;
            int weight = 0;
            for (int level = 0; level < levels; level++) {
                hash = 31 * (31 * 31 * (wrappers + 1) + hash + weight) + 31 + hash + 2 * weight;
                weight = 31 * (31 + weight) + weight;
            }
            assertEquals(62 + hash, left.hashCode());
            assertEquals(62 + hash, right.hashCode());
            assertTrue(leaf.comparisons <= 4, "Leaf comparisons: " + leaf.comparisons);
            assertTrue(leaf.hashes <= 4, "Leaf hashes: " + leaf.hashes);
        }

        private static Object[] indirectCycles(final Leaf leaf, final int levels, final int wrappers) {
            Object[] branch = { leaf };
            for (int level = 0; level < levels; level++) {
                final Object[] node = { null, branch, new Object[] { branch } };
                node[0] = node;
                for (int i = 0; i < wrappers; i++) {
                    node[0] = new Object[] { node[0] };
                }
                branch = node;
            }
            return branch;
        }

        @Test
        public void testSingleChildSelfCycleReusesTheBranchAtDifferentDepths() {
            final Leaf leaf = new Leaf();
            final Object[] left = selfCycleAtTwoDepths(leaf);
            final Object[] right = selfCycleAtTwoDepths(new Leaf());
            final int expected = 62 + uncachedHash(right, new IdentityHashMap<>());

            assertEquals(singleCellMatrix(left), singleCellMatrix(right));
            assertEquals(expected, singleCellMatrix(left).hashCode());
            assertEquals(1, leaf.comparisons);
            assertEquals(1, leaf.hashes);
        }

        private static Object[] selfCycleAtTwoDepths(final Leaf leaf) {
            final Object[] node = { new long[1024], leaf, null };
            node[2] = node;
            // A cached self-reference must use the current depth on the second visit.
            return new Object[] { node, new Object[] { new Object[] { node } } };
        }

        @ParameterizedTest
        @CsvSource({ "1, false", "3, false", "80, false", "1, true", "3, true", "80, true" })
        public void testEnteringAnIndirectCycleThroughAnIntermediateMemberRechecksBothPaths(final int length, final boolean singleChild) {
            // A large primitive sibling makes the single-child cycle cacheable without adding another reference edge.
            final Object[] a = { null, singleChild ? new long[1024] : new Object[6] };
            final Object[] b = { a };
            final Object[] x = { null, singleChild ? new long[1024] : new Object[6] };
            final Object[] y = { x };
            a[0] = b;
            x[0] = y;
            for (int i = 1; i < length; i++) {
                a[0] = new Object[] { a[0] };
                x[0] = new Object[] { x[0] };
            }
            final Object[] left = { a, b };
            final Object[] right = { x, new Object[] { x } };
            assertEquals(62 + uncachedHash(left, new IdentityHashMap<>()), singleCellMatrix(left).hashCode());
            assertEquals(62 + uncachedHash(right, new IdentityHashMap<>()), singleCellMatrix(right).hashCode());
            assertFalse(singleCellMatrix(left).equals(singleCellMatrix(right)));
            assertFalse(singleCellMatrix(right).equals(singleCellMatrix(left)));
        }

        @Test
        public void testCycleWithManyReturnPathsStillChecksTheLastBackReference() {
            final Object[] hub = new Object[80];
            for (int i = 0; i < hub.length; i++) {
                hub[i] = new Object[] { hub };
            }
            // On the second visit only the left path contains the last source of a
            // back reference. Reusing a partially guarded result would hide the difference.
            final Object[] left = { hub, hub[hub.length - 1] };
            final Object[] right = { hub, new Object[] { hub } };
            assertEquals(62 + uncachedHash(left, new IdentityHashMap<>()), singleCellMatrix(left).hashCode());
            assertEquals(62 + uncachedHash(right, new IdentityHashMap<>()), singleCellMatrix(right).hashCode());
            assertFalse(singleCellMatrix(left).equals(singleCellMatrix(right)));
            assertFalse(singleCellMatrix(right).equals(singleCellMatrix(left)));
        }

        @Test
        public void testWideUnsharedTreesFitInABoundedHeap() throws IOException, InterruptedException {
            // Measuring total allocations cannot distinguish short-lived entries from retained ones.
            runInChildJvm(WideTree.class, List.of("-Xmx72m"));
        }

        @Test
        public void testShallowTreesDoNotAllocateAPerCellCache() {
            final Matrix<Object> left = Matrix.empty(Object.class).resize(1, 8192);
            final Matrix<Object> right = left.copy();
            for (int i = 0; i < left.columnCount(); i++) {
                left.set(0, i, new Object[] { new Object[] { new Object[] { i }, new Object[] { i + 1 } } });
                right.set(0, i, new Object[] { new Object[] { new Object[] { i }, new Object[] { i + 1 } } });
            }
            assertEquals(left, right);
            final int expected = right.hashCode();
            assertEquals(expected, left.hashCode());

            if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean && bean.isThreadAllocatedMemorySupported()
                    && bean.isThreadAllocatedMemoryEnabled()) {
                final long start = bean.getCurrentThreadAllocatedBytes();
                final boolean equal = left.equals(right);
                final int hash = left.hashCode();
                final long allocated = bean.getCurrentThreadAllocatedBytes() - start;
                assertTrue(equal);
                assertEquals(expected, hash);
                // The stack and active path tables are shared across cells of the same operation.
                assertTrue(allocated < 65536, "Allocated " + allocated + " bytes for shallow trees");
            }
        }

        @Test
        public void backEdgeDedupAndOverflowSentinelWithManyDuplicateAndDistinctSources() {
            // ArrayFrame.backReferenceTo: >64 duplicate back-edges from one source AND >64 distinct sources.
            final Object[] dupRoot1 = new Object[80];
            final Object[] dupChild1 = new Object[80];
            final Object[] dupRoot2 = new Object[80];
            final Object[] dupChild2 = new Object[80];
            for (int i = 0; i < 80; i++) {
                dupChild1[i] = dupRoot1;
                dupChild2[i] = dupRoot2;
            }
            dupRoot1[0] = dupChild1;
            dupRoot1[1] = dupChild1;
            dupRoot2[0] = dupChild2;
            dupRoot2[1] = dupChild2;
            final Matrix<Object> mDup1 = Matrix.wrap(Object.class, new Object[][] { { dupRoot1 } });
            final Matrix<Object> mDup2 = Matrix.wrap(Object.class, new Object[][] { { dupRoot2 } });
            assertEquals(mDup1, mDup2);
            assertEquals(mDup1.hashCode(), mDup2.hashCode());

            // >64 distinct back-edge sources hitting MAX_BACK_EDGES overflow sentinel.
            final Object[] manyRoot1 = new Object[70];
            final Object[] manyRoot2 = new Object[70];
            for (int i = 0; i < 70; i++) {
                manyRoot1[i] = new Object[] { manyRoot1, i };
                manyRoot2[i] = new Object[] { manyRoot2, i };
            }
            final Matrix<Object> mMany1 = Matrix.wrap(Object.class, new Object[][] { { manyRoot1 } });
            final Matrix<Object> mMany2 = Matrix.wrap(Object.class, new Object[][] { { manyRoot2 } });
            assertEquals(mMany1, mMany2);
            assertEquals(mMany1.hashCode(), mMany2.hashCode());
            ((Object[]) manyRoot2[69])[1] = 999;
            assertNotEquals(mMany1, mMany2);
        }
    }

    @Nested
    class ToStringTests {

        @Test
        public void testToString() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final String str = matrix.toString();

            assertTrue(str.contains("1"));
            assertTrue(str.contains("2"));
            assertTrue(str.contains("3"));
            assertTrue(str.contains("4"));
        }

        @Test
        public void testToString_Strings() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final String str = m.toString();
            assertNotNull(str);
            assertTrue(str.contains("A"));
            assertTrue(str.contains("D"));
        }
    }

    // ---- Inherited AbstractMatrix methods ----

    @Nested
    class ElementTypeTests {

        @Test
        public void testElementType() {
            final Matrix<String> matrix = Matrix.wrap(String.class, new String[][] { { "a", "b" } });
            assertEquals(String.class, matrix.elementType());

            final Matrix<Integer> intMatrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 } });
            assertEquals(Integer.class, intMatrix.elementType());

            final Matrix<String> repeated = Matrix.wrap(String.class, new String[][] { { "x", "x" } });
            assertEquals(String.class, repeated.elementType());
        }

        @Test
        public void testElementType_BigDecimal() {
            final Matrix<BigDecimal> m = Matrix.wrap(BigDecimal.class, new BigDecimal[][] { { BigDecimal.ONE, BigDecimal.TEN } });
            assertEquals(BigDecimal.class, m.elementType());
        }

        @Test
        public void testElementTypeVoid_RejectedWithDescriptiveMessage() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final List<Executable> calls = List.of( //
                    () -> Matrix.empty(void.class), //
                    () -> Matrix.empty(void.class, 2), //
                    () -> Matrix.wrap(void.class, new Void[0][0]), //
                    () -> new Matrix<>(void.class, new Void[0][0]), //
                    () -> Matrix.copyOf(void.class, new Void[][] { { null } }), //
                    () -> Matrix.ofMainDiagonal(void.class, new Void[] { null }), //
                    () -> Matrix.ofAntiDiagonal(void.class, new Void[] { null }), //
                    () -> Matrix.ofDiagonals(void.class, new Void[] { null }, null), //
                    () -> m.map(x -> null, void.class), //
                    () -> m.zipWith(m, (x, y) -> null, void.class), //
                    () -> m.zipWith(m, m, (x, y, z) -> null, void.class));

            for (final Executable call : calls) {
                final IllegalArgumentException e = assertThrows(IllegalArgumentException.class, call);
                assertNotNull(e.getMessage());
                assertTrue(e.getMessage().contains("void"), e.getMessage());
            }
        }

        @Test
        @SuppressWarnings({ "rawtypes", "unchecked" })
        public void testStorabilityAndStackElementTypeChecksKeepTheirMessages() {
            final IllegalArgumentException storability = assertThrows(IllegalArgumentException.class,
                    () -> Matrix.newResult(new String[0][], (Class) Integer.class, 0));
            assertEquals("Element type java.lang.Integer is not storable in backing rows of type java.lang.String[]", storability.getMessage());

            final Matrix numbers = Matrix.wrap(Number.class, new Number[][] { { 1 } });
            final String thisMessage = "Target element type java.lang.Integer cannot safely store this matrix's runtime element type java.lang.Number";
            assertEquals(thisMessage, assertThrows(IllegalArgumentException.class, () -> numbers.stackVertically(numbers, Integer.class)).getMessage());
            assertEquals(thisMessage, assertThrows(IllegalArgumentException.class, () -> numbers.stackHorizontally(numbers, Integer.class)).getMessage());

            final Matrix strings = Matrix.wrap(String.class, new String[][] { { "a" } });
            final Matrix objects = Matrix.wrap(Object.class, new Object[][] { { 1 } });
            final String otherMessage = "Target element type java.lang.String cannot safely store the other matrix's runtime element type java.lang.Object";
            assertEquals(otherMessage, assertThrows(IllegalArgumentException.class, () -> strings.stackVertically(objects, String.class)).getMessage());
            assertEquals(otherMessage, assertThrows(IllegalArgumentException.class, () -> strings.stackHorizontally(objects, String.class)).getMessage());

            final Matrix<Object> stacked = objects.stackVertically(strings, Object.class);
            assertSame(Object.class, stacked.elementType());
            assertEquals(Arrays.asList(1, "a"), stacked.flatten());
            assertEquals(Arrays.asList(1, "a"), objects.stackHorizontally(strings, Object.class).flatten());
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testTransformsProduceUniformlyWritableRowsForCovariantStorage() {
            final Number[][] backing = new Number[][] { new Long[] { 1L, 2L }, new Long[] { 3L, 4L } };
            final Matrix<Number> m = Matrix.wrap(backing);
            assertEquals(Number.class, m.elementType());

            // rotate180 used to clone the source row and so kept Long[], unlike every sibling transform.
            m.copy().set(0, 0, 2.5d);
            m.transpose().set(0, 0, 2.5d);
            m.rotate90().set(0, 0, 2.5d);
            m.rotate180().set(0, 0, 2.5d);
            m.rotate270().set(0, 0, 2.5d);
            m.flipHorizontally().set(0, 0, 2.5d);
            m.flipVertically().set(0, 0, 2.5d);
            assertEquals(Number[].class, m.rotate180().unsafeBackingArray()[0].getClass());
            assertArrayEquals(new Number[] { 4L, 3L }, m.rotate180().rowCopy(0));

            // The n-ary stack used to disagree with the pairwise one.
            final Matrix<Number> pairwise = m.stackVertically(m.copy());
            final Matrix<Number> nary = Matrices.stackVertically(List.of(m, m.copy()));
            pairwise.set(0, 0, 2.5d);
            nary.set(0, 0, 2.5d);
            assertEquals(Number[].class, nary.unsafeBackingArray()[0].getClass());
            assertShape(nary, 4, 2);
        }

        @Test
        @SuppressWarnings("deprecation")
        public void testArrayTypedElementsAreNotRewrittenByElementTypeNormalisation() {
            // ClassUtil.wrap maps int[] to Integer[] as readily as it maps int to Integer, but the backing
            // rows of a Matrix<int[]> really are int[][] -- wrapping would make elementType disagree with them.
            final Matrix<int[]> m = Matrix.wrap(new int[][][] { { { 1, 2 }, { 3 } }, { { 4 }, { 5, 6 } } });
            assertEquals(int[].class, m.elementType());
            assertShape(m, 2, 2);

            assertArrayEquals(new int[] { 1, 2 }, m.copy().get(0, 0));
            assertArrayEquals(new int[] { 5, 6 }, m.transpose().get(1, 1));
            assertArrayEquals(new int[] { 5, 6 }, m.rotate180().get(0, 0));
            assertArrayEquals(new int[] { 3 }, m.rotate90().get(1, 1));
            assertArrayEquals(new int[] { 1, 2 }, m.rotate90().get(0, 1));
            assertEquals(int[].class, m.copy().elementType());
            assertEquals(int[].class, m.resize(3, 3).elementType());

            // The explicit-token factory agrees.
            final Matrix<int[]> viaToken = Matrix.wrap(int[].class, new int[][][] { { { 7 } } });
            assertEquals(int[].class, viaToken.elementType());
            assertArrayEquals(new int[] { 7 }, viaToken.copy().get(0, 0));

            // A primitive SCALAR token is still normalised to its wrapper.
            assertEquals(Integer.class, IntMatrix.wrap(new int[][] { { 1 } }).mapToObj(i -> i, int.class).elementType());
        }

        @Test
        public void testArrayElementTypesSurviveEveryAllocationPath() {
            // newMatrixArray is the allocation path that copyOf / map / zipWith / mapToObj all go through;
            // wrapping int[] to Integer[] there produced storage that no longer matched the element type.
            final Object[][] raw = Matrices.newMatrixArray(2, 2, int[].class);
            assertEquals(int[][].class, raw.getClass().getComponentType());

            assertShape(IntMatrix.empty().mapToObj(x -> new int[] { x }, int[].class), 0, 0);
            assertShape(IntMatrix.random(0, 3).mapToObj(x -> new int[] { x }, int[].class), 0, 3);
            assertShape(LongMatrix.empty().mapToObj(x -> new int[] { (int) x }, int[].class), 0, 0);
            assertShape(Matrix.empty(String.class).map(v -> new int[0], int[].class), 0, 0);

            final Matrix<int[]> mapped = Matrix.wrap(String.class, new String[][] { { "a", "bb" } }).map(v -> new int[] { v.length() }, int[].class);
            assertEquals(int[].class, mapped.elementType());
            assertArrayEquals(new int[] { 2 }, mapped.get(0, 1));

            final Matrix<int[]> copied = Matrix.copyOf(int[].class, new int[][][] { { { 1 }, { 2 } } });
            assertEquals(int[].class, copied.elementType());
            assertArrayEquals(new int[] { 2 }, copied.get(0, 1));

            final Matrix<String> one = Matrix.wrap(String.class, new String[][] { { "a" } });
            assertArrayEquals(new int[] { 2 }, one.zipWith(one, (p, q) -> new int[] { p.length() + q.length() }, int[].class).get(0, 0));
            assertEquals(int[].class, Matrix.ofMainDiagonal(int[].class, new int[][] { { 1 }, { 2 } }).elementType());

            // A primitive SCALAR token must still be normalised to its wrapper.
            assertEquals(Integer.class, IntMatrix.wrap(new int[][] { { 1 } }).mapToObj(i -> i, int.class).elementType());
        }
    }

    @Nested
    class UnsafeBackingArrayTests {

        @Test
        public void testUnsafeBackingArray_Strings() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final String[][] array = m.unsafeBackingArray();
            assertArrayEquals(new String[] { "A", "B" }, array[0]);
            assertArrayEquals(new String[] { "C", "D" }, array[1]);
        }

        @Test
        public void testUnsafeBackingArray_Integers() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            final Integer[][] array = m.unsafeBackingArray();
            assertArrayEquals(new Integer[] { 1, 2 }, array[0]);
            assertArrayEquals(new Integer[] { 3, 4 }, array[1]);
        }
    }

    @Nested
    class ElementCountTests {

        @Test
        public void testLargeMatrix() {
            final int size = 100;
            final Integer[][] data = new Integer[size][size];
            for (int i = 0; i < size; i++) {
                for (int j = 0; j < size; j++) {
                    data[i][j] = i * size + j;
                }
            }

            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, data);
            assertEquals(size, matrix.rowCount());
            assertEquals(size, matrix.columnCount());
            assertEquals(size * size, matrix.elementCount());
            assertEquals(5050, matrix.get(50, 50));
        }

        @Test
        public void testIntAndGenericMatrixParity() {
            final Random random = new Random(123456789L);

            for (int n = 0; n < 400; n++) {
                final int rows = random.nextInt(5);
                final int cols = rows == 0 ? 0 : random.nextInt(5);
                final int[][] source = new int[rows][cols];
                final Integer[][] boxedSource = new Integer[rows][cols];

                for (int i = 0; i < rows; i++) {
                    for (int j = 0; j < cols; j++) {
                        final int v = random.nextInt(101) - 50;
                        source[i][j] = v;
                        boxedSource[i][j] = v;
                    }
                }

                final IntMatrix intMatrix = IntMatrix.wrap(source);
                final Matrix<Integer> genericMatrix = Matrix.wrap(Integer.class, boxedSource);

                assertEquals(intMatrix.rowCount(), genericMatrix.rowCount());
                assertEquals(intMatrix.columnCount(), genericMatrix.columnCount());
                assertEquals(intMatrix.elementCount(), genericMatrix.elementCount());
                assertEquals(intMatrix.isEmpty(), genericMatrix.isEmpty());

                assertArrayEquals(intMatrix.rowMajorStream().toArray(), toIntArray(genericMatrix.rowMajorStream().toList()));
                assertArrayEquals(intMatrix.columnMajorStream().toArray(), toIntArray(genericMatrix.columnMajorStream().toList()));

                final List<int[]> intRows = intMatrix.rowStreams().map(IntStream::toArray).toList();
                final List<int[]> genericRows = genericMatrix.rowStreams().map(row -> toIntArray(row.toList())).toList();
                assertEquals(intRows.size(), genericRows.size());
                for (int i = 0; i < intRows.size(); i++) {
                    assertArrayEquals(intRows.get(i), genericRows.get(i));
                }

                final List<int[]> intCols = intMatrix.columnStreams().map(IntStream::toArray).toList();
                final List<int[]> genericCols = genericMatrix.columnStreams().map(col -> toIntArray(col.toList())).toList();
                assertEquals(intCols.size(), genericCols.size());
                for (int i = 0; i < intCols.size(); i++) {
                    assertArrayEquals(intCols.get(i), genericCols.get(i));
                }

                assertTransformParity(intMatrix::transpose, genericMatrix::transpose);
                assertTransformParity(intMatrix::rotate90, genericMatrix::rotate90);
                assertMatrixEquals(intMatrix.rotate180(), genericMatrix.rotate180());
                assertTransformParity(intMatrix::rotate270, genericMatrix::rotate270);
                assertMatrixEquals(intMatrix.flipHorizontally(), genericMatrix.flipHorizontally());
                assertMatrixEquals(intMatrix.flipVertically(), genericMatrix.flipVertically());

                final int rowRepeats = random.nextInt(3) + 1;
                final int columnRepeats = random.nextInt(3) + 1;
                assertMatrixEquals(intMatrix.repeatElements(rowRepeats, columnRepeats), genericMatrix.repeatElements(rowRepeats, columnRepeats));
                assertMatrixEquals(intMatrix.repeatMatrix(rowRepeats, columnRepeats), genericMatrix.repeatMatrix(rowRepeats, columnRepeats));

                final int elements = (int) intMatrix.elementCount();
                int newRows = 0;
                int newCols = 0;

                if (elements == 0) {
                    newRows = random.nextInt(5);
                    newCols = newRows == 0 ? 0 : random.nextInt(5);
                } else {
                    int divisor;
                    do {
                        divisor = random.nextInt(elements) + 1;
                    } while (elements % divisor != 0);

                    newRows = divisor;
                    newCols = elements / divisor;
                }

                final IntMatrix reshapedInt = intMatrix.reshapeAndPad(newRows, newCols);
                final Matrix<Integer> reshapedGeneric = genericMatrix.reshapeAndPad(newRows, newCols);

                if (elements == 0) {
                    assertEquals(reshapedInt.rowCount(), reshapedGeneric.rowCount());
                    assertEquals(reshapedInt.columnCount(), reshapedGeneric.columnCount());
                } else {
                    assertMatrixEquals(reshapedInt, reshapedGeneric);
                }
            }
        }
    }

    @Nested
    class IsEmptyTests {

        @Test
        public void testIsEmpty() {
            final Matrix<String> empty = Matrix.wrap(String.class, new String[0][0]);
            assertTrue(empty.isEmpty());
            final Matrix<String> notEmpty = Matrix.wrap(String.class, new String[][] { { "A" } });
            assertFalse(notEmpty.isEmpty());
        }
    }

    @Nested
    class IsSameShapeTests {

        @Test
        public void testIsSameShape() {
            final Matrix<String> m1 = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final Matrix<String> m2 = Matrix.wrap(String.class, new String[][] { { "X", "Y" }, { "Z", "W" } });
            final Matrix<String> m3 = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" } });
            assertTrue(m1.isSameShape(m2));
            assertFalse(m1.isSameShape(m3));
        }
    }

    @Nested
    class ReshapeTests {

        @Test
        public void testReshape() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });

            final Matrix<Integer> reshaped = matrix.reshape(3, 2);
            assertEquals(3, reshaped.rowCount());
            assertEquals(2, reshaped.columnCount());
            assertEquals(1, reshaped.get(0, 0));
            assertEquals(2, reshaped.get(0, 1));
            assertEquals(3, reshaped.get(1, 0));
            assertEquals(4, reshaped.get(1, 1));
            assertEquals(6, reshaped.get(2, 1));

            assertThrows(IllegalArgumentException.class, () -> matrix.reshape(1, 4));
            assertThrows(IllegalArgumentException.class, () -> matrix.reshape(2, 2));
        }

        @Test
        public void testReshape_Shape3By3() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" }, { "G", "H", "I" } });
            final Matrix<String> reshaped = m.reshape(1, 9);
            assertEquals(1, reshaped.rowCount());
            assertEquals(9, reshaped.columnCount());
            final String[] expected = { "A", "B", "C", "D", "E", "F", "G", "H", "I" };
            for (int i = 0; i < 9; i++) {
                assertEquals(expected[i], reshaped.get(0, i));
            }
        }

        @Test
        public void testReshape_Back() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" }, { "G", "H", "I" } });
            final Matrix<String> reshaped = m.reshape(1, 9);
            final Matrix<String> reshapedBack = reshaped.reshape(3, 3);
            assertEquals(m, reshapedBack);
        }

        @Test
        public void testReshape_SameShapeStrings() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" } });
            final Matrix<String> reshaped = m.reshape(2, 3);

            assertEquals(2, reshaped.rowCount());
            assertEquals(3, reshaped.columnCount());
            assertEquals("A", reshaped.get(0, 0));
            assertEquals("F", reshaped.get(1, 2));
        }

        @Test
        public void testReshape_SingleRowToRectangle() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3, 4, 5, 6 } });
            final Matrix<Integer> reshaped = m.reshape(2, 3);
            assertEquals(2, reshaped.rowCount());
            assertEquals(3, reshaped.columnCount());
            assertEquals(1, reshaped.get(0, 0));
            assertEquals(6, reshaped.get(1, 2));
        }

        @Test
        public void testRepresentableZeroRowNonZeroColumnShape() {
            final Matrix<Integer> matrix = Matrix.empty(Integer.class).reshape(0, 3);

            assertEquals(0, matrix.rowCount());
            assertEquals(3, matrix.columnCount());
            assertEquals(3, matrix.copyRows(0, 0).columnCount());
            assertEquals(2, matrix.copyRegion(0, 0, 1, 3).columnCount());
        }

        @Test
        public void testReshape_SingleRow() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C", "D" } });
            final Matrix<String> reshaped = m.reshape(2, 2);
            assertEquals(2, reshaped.rowCount());
            assertEquals(2, reshaped.columnCount());
            assertEquals("A", reshaped.get(0, 0));
            assertEquals("B", reshaped.get(0, 1));
            assertEquals("C", reshaped.get(1, 0));
            assertEquals("D", reshaped.get(1, 1));
        }
    }

    @Nested
    class ReshapeAndPadToColumnCountTests {

        @Test
        public void testReshapeAndPadToColumnCount_Integers() {
            final Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });
            final Matrix<Integer> reshaped = m.reshapeAndPadToColumnCount(2);

            assertEquals(3, reshaped.rowCount());
            assertEquals(2, reshaped.columnCount());
            assertEquals(1, reshaped.get(0, 0));
            assertEquals(2, reshaped.get(0, 1));
            assertEquals(3, reshaped.get(1, 0));
            assertEquals(6, reshaped.get(2, 1));
        }

        @Test
        public void testReshapeAndPadToColumnCount_Strings() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" } });
            final Matrix<String> reshaped = m.reshapeAndPadToColumnCount(3);

            assertEquals(2, reshaped.rowCount());
            assertEquals(3, reshaped.columnCount());
            assertEquals("A", reshaped.get(0, 0));
            assertEquals("C", reshaped.get(0, 2));
            assertEquals("F", reshaped.get(1, 2));
        }
    }

    @Nested
    class FlipVerticallyInPlaceTests {

        @Test
        public void testFlipVerticallyInPlace() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 }, { 5, 6 } });

            matrix.flipVerticallyInPlace();
            assertEquals(5, matrix.get(0, 0));
            assertEquals(6, matrix.get(0, 1));
            assertEquals(3, matrix.get(1, 0));
            assertEquals(1, matrix.get(2, 0));
        }

        @Test
        public void testFlipVerticallyInPlace_Strings() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" }, { "E", "F" } });
            m.flipVerticallyInPlace();
            assertEquals("E", m.get(0, 0));
            assertEquals("F", m.get(0, 1));
            assertEquals("C", m.get(1, 0));
            assertEquals("D", m.get(1, 1));
            assertEquals("A", m.get(2, 0));
            assertEquals("B", m.get(2, 1));
        }

        @Test
        public void testFlipVerticallyInPlace_HomogeneousRows_StillCorrect() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, square3());

            matrix.flipVerticallyInPlace();

            assertArrayEquals(new Integer[] { 7, 8, 9 }, matrix.rowView(0));
            assertArrayEquals(new Integer[] { 4, 5, 6 }, matrix.rowView(1));
            assertArrayEquals(new Integer[] { 1, 2, 3 }, matrix.rowView(2));
        }

        @Test
        public void testFlipVerticallyInPlace_SingleRow() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" } });
            m.flipVerticallyInPlace();
            assertEquals("A", m.get(0, 0));
            assertEquals("B", m.get(0, 1));
            assertEquals("C", m.get(0, 2));
        }
    }

    @Nested
    class ForEachIndicesTests {

        @Test
        public void testForEachIndices_BiConsumer() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final int[] count = { 0 };
            m.forEachIndices((i, j) -> count[0]++);
            assertEquals(4, count[0]);
        }

        @Test
        public void testForEachIndices_BiObjConsumer() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final int[] count = { 0 };
            m.forEachIndices((i, j, matrix) -> count[0]++);
            assertEquals(4, count[0]);
        }
    }

    @Nested
    class MainDiagonalPointsTests {

        @Test
        public void testMainDiagonalPoints() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertEquals(2, m.mainDiagonalPoints().count());
        }
    }

    @Nested
    class AntiDiagonalPointsTests {

        @Test
        public void testAntiDiagonalPoints() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertEquals(2, m.antiDiagonalPoints().count());
        }
    }

    @Nested
    class RowMajorPointsTests {

        @Test
        public void testRowMajorPoints() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertEquals(4, m.rowMajorPoints().count());
        }

        @Test
        public void testRowMajorPoints_WithRow() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertEquals(2, m.rowMajorPoints(1, 2).count());
        }

        @Test
        public void testRowMajorPoints_WithRange() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" }, { "E", "F" } });
            assertEquals(4, m.rowMajorPoints(1, 3).count());
        }
    }

    @Nested
    class ColumnMajorPointsTests {

        @Test
        public void testColumnMajorPoints() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertEquals(4, m.columnMajorPoints().count());
        }

        @Test
        public void testColumnMajorPoints_WithColumn() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertEquals(2, m.columnMajorPoints(1, 2).count());
        }

        @Test
        public void testColumnMajorPoints_WithRange() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B", "C" }, { "D", "E", "F" } });
            assertEquals(4, m.columnMajorPoints(1, 3).count());
        }
    }

    @Nested
    class RowPointsTests {

        @Test
        public void testRowPoints() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertEquals(2, m.rowPoints().count());
        }
    }

    @Nested
    class ColumnPointsTests {

        @Test
        public void testColumnPoints() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            assertEquals(2, m.columnPoints().count());
        }
    }

    @Nested
    class AcceptTests {

        @Test
        public void testAccept() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final boolean[] called = { false };
            m.accept(matrix -> called[0] = true);
            assertTrue(called[0]);
        }
    }

    @Nested
    class ApplyTests {

        @Test
        public void testApply() {
            final Matrix<String> m = Matrix.wrap(String.class, new String[][] { { "A", "B" }, { "C", "D" } });
            final int result = m.apply(matrix -> matrix.rowCount() * matrix.columnCount());
            assertEquals(4, result);
        }
    }

    @Nested
    class PrintlnTests {

        @Test
        public void testPrintln() {
            final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
            assertFalse(matrix.isEmpty());
            assertDoesNotThrow(matrix::println);
        }
    }
}
