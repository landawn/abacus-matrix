package com.landawn.abacus.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;

import org.junit.jupiter.api.Test;

/** Regression tests for the review-pass-31 changes to {@link Matrix}. */
class MatrixReviewPass31Test extends MatrixTestSupport {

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

    // ---- Matrix(Class, T[][]) documents the 255-dimension limit like every other element-type entry point ----

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void typedConstructorRejectsElementTypeTooDeepForMatrixStorage() {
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

    // ---- setColumn: an aliased backing row is read as it was when the call started ----

    @Test
    void setColumnReadsAnAliasedBackingRowAsOfTheCall() {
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

    // ---- deprecated ofDiagonals now shares ofDiagonalsInternal; observable behavior is unchanged ----

    @Test
    @SuppressWarnings("deprecation")
    void deprecatedOfDiagonalsInfersTheCommonTypeAndLetsTheMainDiagonalWin() {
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
    void deprecatedSingleDiagonalFactoriesKeepTheDiagonalRuntimeType() {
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
    void deprecatedOfDiagonalsValidatesBeforeInferringTheType() {
        assertThrows(IllegalArgumentException.class, () -> Matrix.ofDiagonals((Integer[]) null, (Integer[]) null));
        assertThrows(IllegalArgumentException.class, () -> Matrix.ofDiagonals(new Integer[] { 1, 2 }, new Integer[] { 1, 2, 3 }));

        // A diagonal whose components already have 254 dimensions cannot be placed in a two-dimensional matrix array.
        final Object[] tooDeep = (Object[]) Array.newInstance(arrayTypeWithDimensions(Object.class, 254), 1);
        final IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Matrix.ofDiagonals(tooDeep, null));
        assertTrue(e.getMessage().contains("too many array dimensions"), e.getMessage());
    }

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void typedOfDiagonalsStillFailsFastOnAnUnstorableValue() {
        // Raw calls pass arrays whose runtime component type is wider than the requested element type.
        assertThrows(ArrayStoreException.class, () -> Matrix.ofDiagonals((Class) Integer.class, new Number[] { 1, 2.5 }, null));
        assertThrows(ArrayStoreException.class, () -> Matrix.ofDiagonals((Class) Integer.class, null, new Number[] { 1, 2.5 }));

        // The anti-diagonal center is skipped when the main diagonal wins there, so an unstorable center value is ignored.
        final Matrix<Integer> matrix = Matrix.ofDiagonals((Class) Integer.class, new Integer[] { 1, 2, 3 }, new Object[] { 7, "not an integer", 9 });
        assertEquals("[[1, null, 7], [null, 2, null], [9, null, 3]]", matrix.toString());
        assertExactRows(matrix);
    }

    // ---- wrap(Class, T[]...) now uses the trusted two-argument constructor ----

    @Test
    void typedWrapSnapshotsTheOuterArrayAndSharesRows() {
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

    // ---- the test-only package-private constructor is gone; newResult keeps the element-type validation ----

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void newResultIsTheOnlyNonPublicFactoryAndStillValidatesTheElementType() {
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

    // ---- mutateViaFlatArray examples (the example block was reformatted) ----

    @Test
    void mutateViaFlatArrayExamplesHold() {
        final Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] { { 3, 1, 2 }, { 6, 4, 5 } });
        matrix.mutateViaFlatArray(arr -> java.util.Arrays.sort(arr));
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
}
