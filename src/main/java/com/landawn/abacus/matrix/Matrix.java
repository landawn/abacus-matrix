/*
 * Copyright (C) 2016 HaiYang Li
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License. You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License
 * is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express
 * or implied. See the License for the specific language governing permissions and limitations under
 * the License.
 */

package com.landawn.abacus.matrix;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.NoSuchElementException;

import com.landawn.abacus.annotation.MayReturnNull;
import com.landawn.abacus.util.Arrays;
import com.landawn.abacus.util.ClassUtil;
import com.landawn.abacus.util.Dataset;
import com.landawn.abacus.util.InternalUtil;
import com.landawn.abacus.util.N;
import com.landawn.abacus.util.Objectory;
import com.landawn.abacus.util.RowDataset;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.u.Nullable;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

/**
 * Object matrix backed by a rectangular {@code T[][]}.
 *
 * <p>This type provides the same shape, traversal, and transformation operations as the primitive
 * matrix variants ({@link IntMatrix}, {@link LongMatrix}, {@link DoubleMatrix}, etc.) while
 * preserving reference semantics. Wrapping operations retain the supplied row arrays but take a
 * shallow snapshot of the outer array; callers can mutate cells through a retained row, but cannot
 * replace or reorder this matrix's logical rows.</p>
 *
 * <p>Every logical row must have independent storage. Construction rejects repeated row-array
 * identities because one physical row cannot implement two independently addressable logical rows.</p>
 *
 * <p>{@code null} elements are permitted. {@link #equals(Object)} and {@link #hashCode()} use
 * value equality on elements via {@code N.deepEquals}/{@code N.deepHashCode} semantics
 * ({@code null} equal only to {@code null}; array-typed elements are compared and hashed deeply
 * by content), not reference identity.</p>
 *
 * <p>This class does not unbox elements or require them to be non-null: {@link #toString()},
 * {@code println()}, {@code appendTo(Appendable)}, {@link #flatten()}, the streams and the
 * {@code Dataset} conversions all accept {@code null} elements. Caller-supplied functions (mappers,
 * operators, predicates, actions and zip functions) receive {@code null} elements unchanged, so a
 * function that dereferences or unboxes its argument must handle {@code null} itself; any exception
 * it throws, including {@link NullPointerException}, propagates to the caller. A {@code null}
 * returned by an object-valued function (for example in {@code map}, {@code updateAll} or
 * {@code zipWith}) is stored as a {@code null} element; it is never unboxed. Formatting, hashing,
 * and equality may invoke methods on non-null element objects, and exceptions thrown by those
 * methods propagate to the caller.</p>
 *
 * <p>Prefer the overloads that take an explicit {@link Class} token. They establish an exact,
 * uniform runtime component type for every row. The older token-free construction methods are
 * retained for migration, but their writable element type is constrained by the supplied arrays'
 * runtime component types and may be narrower than the static {@code T} because Java arrays are
 * covariant.</p>
 *
 * <p>Primitive scalar class tokens, such as {@code int.class}, are normalized to their wrapper
 * classes. Array-valued element types, including primitive array types such as {@code int[].class},
 * retain their exact runtime type. {@code void.class} is not a valid element type: every method that
 * accepts an element-type token rejects it with {@link IllegalArgumentException}.</p>
 *
 * @param <T> the element type stored in the matrix
 * @see IntMatrix
 * @see LongMatrix
 * @see DoubleMatrix
 * @see FloatMatrix
 * @see ShortMatrix
 * @see ByteMatrix
 * @see CharMatrix
 * @see BooleanMatrix
 * @see AbstractMatrix
 * @see Matrices
 */
public final class Matrix<T> extends AbstractMatrix<T[], List<T>, Stream<T>, Stream<Stream<T>>, Matrix<T>> {

    /** The shared {@code Object}-typed {@code 0 x 0} matrix returned by {@link #empty()}. */
    @SuppressWarnings("deprecation")
    private static final Matrix<Object> EMPTY_MATRIX = new Matrix<>(new Object[0][0]);

    /**
     * Minimum row length for which whole rows are bulk-copied rather than copied element by element: by the row-major
     * stream iterator's {@code toArray(A[])} (with {@link System#arraycopy}) and {@code toList()}, and by
     * {@link #flatten()} (with {@code addAll(Arrays.asList(row))}, up to {@link #MAX_BULK_ADD_ROW_LENGTH}). Narrower matrices (and a shorter partially consumed
     * first row) use an element loop, which is cheaper than the per-row type check and copy setup.
     */
    private static final int MIN_ROW_ARRAYCOPY_LENGTH = 16;

    /**
     * Longest row that {@link #flatten()} and the row-major iterator's {@code toList()} add with
     * {@code addAll(Arrays.asList(row))}. {@code ArrayList.addAll} first copies the whole row into a temporary array,
     * so a wider row is added element by element instead: one 8,000,000-element row otherwise needed a second 32 MB
     * copy and ran out of an 80 MB heap that the element loop fits in. Up to this length the copy is at most 32 KB.
     */
    private static final int MAX_BULK_ADD_ROW_LENGTH = 8192;

    /** The outer array's runtime component type, used for type-compatible result allocation. */
    final Class<T[]> arrayType;

    /** The runtime element type used for result rows; legacy backing rows may have narrower types. */
    final Class<T> elementType;

    /**
     * Constructs a {@code Matrix} using the supplied arrays' runtime component type.
     *
     * <p>The outer array is shallow-copied; its row arrays remain live. Cell changes are visible
     * in both directions, while replacing an entry in the caller's outer array is not.</p>
     *
     * <p><b>Runtime-type constraint:</b> Java's covariant arrays permit the static {@code T} to be
     * broader than the rows' runtime component type. Such a matrix may reject an otherwise legal
     * {@code T} value with {@link ArrayStoreException}. Prefer
     * {@link #Matrix(Class, Object[][])} when the matrix is writable.</p>
     *
     * <p>The array must be rectangular (all rows must have the same length). Empty arrays are allowed
     * (for example {@code new String[0][0]} or {@code new String[5][0]}). Call {@link #copy()} if
     * you need an independently owned matrix.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * String[][] data = {{"A", "B"}, {"C", "D"}};
     * Matrix<String> matrix = new Matrix<>(data);
     * matrix.get(0, 0);                            // returns "A"
     * data[0][0] = "X";
     * matrix.get(0, 0);                            // returns "X" (row storage shared)
     *
     * new Matrix<>(new String[0][0]).rowCount();   // returns 0 (empty allowed)
     * new Matrix<>((String[][]) null);             // throws IllegalArgumentException
     * new Matrix<>(new Integer[][] {{1, 2}, {3}}); // throws IllegalArgumentException (not rectangular)
     * }</pre>
     *
     * @param a the two-dimensional array of elements (must not be {@code null})
     * @throws IllegalArgumentException if the array is {@code null}, if any row is {@code null}, if rows have different lengths, or if two
     *         entries are the same row array
     * @deprecated Prefer {@link #Matrix(Class, Object[][])} so the writable runtime element type is explicit.
     */
    @Deprecated
    @SuppressWarnings("unchecked")
    public Matrix(final T[][] a) throws IllegalArgumentException {
        // The element type is the outer array's runtime row component type, so arrayType.getComponentType() == elementType holds
        // by construction, the same invariant the explicit-type constructors enforce.
        super(N.checkArgNotNull(a, "Matrix array cannot be null"), a.getClass().getComponentType().getComponentType());
        arrayType = (Class<T[]>) this.a.getClass().getComponentType();
        this.elementType = (Class<T>) super.elementType;
    }

    /**
     * Constructs a writable matrix whose outer array and every row have exactly the runtime
     * component type represented by {@code elementType}. The outer array is shallow-copied and
     * the row arrays remain live.
     *
     * <p>This zero-copy row contract intentionally rejects covariant or heterogeneous row
     * storage. Use {@link #copyOf(Class, Object[][])} to widen and copy such input.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * String[][] data = {{"A", "B"}, {"C", "D"}};
     * Matrix<String> matrix = new Matrix<>(String.class, data);
     * matrix.get(0, 0);                            // returns "A"
     * data[0][0] = "X";
     * matrix.get(0, 0);                            // returns "X" (row storage shared)
     *
     * new Matrix<>(String.class, new String[0][0]).rowCount(); // returns 0
     * new Matrix<>(Number.class, new Integer[][] {{1}});       // throws IllegalArgumentException (covariant array)
     * }</pre>
     *
     * @param elementType the exact runtime element type; primitive scalar classes are normalized to
     *        their wrapper classes
     * @param a the rectangular rows to wrap
     * @throws IllegalArgumentException if {@code elementType} is {@code null} or {@code void.class}, if {@code a} is {@code null}, if the
     *         runtime element type of {@code a} is not exactly {@code elementType} (after primitive scalar normalization), if any row is
     *         {@code null} or its runtime component type is not exactly {@code elementType}, if rows have different lengths, or if two entries
     *         are the same row array
     */
    public Matrix(final Class<T> elementType, final T[][] a) throws IllegalArgumentException {
        // requireExactStorage normalizes elementType and returns a freshly allocated outer array whose
        // non-null, rectangular, identity-distinct rows all have that exact normalized component type.
        this(requireExactStorage(elementType, a, false), true);
    }

    /**
     * Adopts a freshly allocated, exact-storage outer array already validated by {@link #requireExactStorage}.
     *
     * @param validated the non-{@code null}, rectangular, identity-distinct outer array
     * @param exactStorageTrusted marker selecting this trusted constructor
     */
    private Matrix(final T[][] validated, final boolean exactStorageTrusted) {
        this(validated, null, validated.length == 0 ? 0 : validated[0].length, exactStorageTrusted);
    }

    /**
     * Builds a result over rows this library allocated itself, skipping outer-array cloning, per-row
     * validation, and the duplicate-row scan.
     *
     * <p>Every caller passes a freshly allocated outer array whose non-{@code null}, rectangular rows
     * were allocated by this library -- {@code newIndependentRow(Class, int)}, a per-row {@code clone()},
     * {@link Matrices#newMatrixArray(int, int, Class)},
     * {@code java.lang.reflect.Array.newInstance(type, rows, columns)}, or a two-dimensional array
     * creation expression such as the primitive {@code boxed()} methods'
     * {@code new Integer[rowCount][columnCount]} -- so ownership, rectangularity, and distinct row
     * identities are guaranteed by construction. Unlike the primitive variants' {@code wrapResult},
     * this does <b>not</b> canonicalise a {@code 0 x 0} result to {@link #empty()}, because that
     * singleton is {@code Object}-typed and would discard the result's element type.</p>
     *
     * @param <T> the element type
     * @param a the freshly allocated backing rows of the result; must be non-{@code null}, rectangular, and identity-distinct
     * @param elementType the result's element type, or {@code null} to infer it from {@code a}'s runtime array type
     * @param columnCount the result's non-negative logical column count matching every row
     * @return the new matrix
     * @throws IllegalArgumentException if {@code a} is {@code null}, {@code columnCount} is negative, or {@code elementType} is
     *         {@code void.class} or does not match the runtime row component type of {@code a}
     */
    static <T> Matrix<T> newResult(final T[][] a, final Class<T> elementType, final int columnCount) throws IllegalArgumentException {
        return new Matrix<>(a, elementType, columnCount, true);
    }

    /**
     * Constructs a matrix while retaining an explicit column count for zero-row storage.
     *
     * @param a the rectangular, identity-distinct backing rows
     * @param explicitElementType the element type, or {@code null} to infer it from {@code a}
     * @param columnCount the logical column count
     * @throws IllegalArgumentException if {@code a} is null, contains null or repeated rows, is not rectangular, or disagrees with {@code
     *         columnCount}; if {@code columnCount} is negative; or if {@code explicitElementType} is {@code void.class} or does not match the
     *         outer array's row component type
     */
    Matrix(final T[][] a, final Class<T> explicitElementType, final int columnCount) throws IllegalArgumentException {
        this(a, explicitElementType, columnCount, false);
    }

    /**
     * Constructs a matrix, optionally trusting caller-owned, non-{@code null}, rectangular, identity-distinct rows.
     *
     * @param a the backing rows; when {@code rowsAreKnownDistinct} is {@code true}, must be freshly allocated by this library with
     *        non-{@code null}, rectangular, identity-distinct rows
     * @param explicitElementType the element type, or {@code null} to infer it from {@code a}
     * @param columnCount the logical column count
     * @param rowsAreKnownDistinct {@code true} only when {@code a} and its rows are freshly allocated and guaranteed valid
     * @throws IllegalArgumentException if {@code a} is {@code null}, {@code columnCount} is negative, {@code explicitElementType} is
     *         {@code void.class} or does not match {@code a}'s row component type, or, when {@code rowsAreKnownDistinct} is {@code false},
     *         if {@code a} contains {@code null} rows, non-rectangular rows, rows disagreeing with {@code columnCount}, or repeated row arrays
     */
    @SuppressWarnings("unchecked")
    private Matrix(final T[][] a, final Class<T> explicitElementType, final int columnCount, final boolean rowsAreKnownDistinct)
            throws IllegalArgumentException {
        // Normalise here rather than at each call site: `int.class` has static type Class<Integer>, so
        // mapToObj(fn, int.class) compiles, and the backing array really holds Integers. Storing the
        // unwrapped type would make elementType disagree with arrayType and every method that allocates
        // a row from elementType would fail with ClassCastException deep inside copy()/transpose()/...
        super(N.checkArgNotNull(a, "Matrix array cannot be null"),
                explicitElementType == null ? (Class<T>) a.getClass().getComponentType().getComponentType() : normalizeElementType(explicitElementType),
                columnCount, rowsAreKnownDistinct);
        arrayType = (Class<T[]>) this.a.getClass().getComponentType();
        this.elementType = (Class<T>) super.elementType;

        // elementType and arrayType are used independently (rows are allocated from the first, outer
        // arrays from the second), so any disagreement in either direction would corrupt copy-producing
        // methods, rowView, or toArray. Check assignability first to preserve the narrower-storage message.
        if (!arrayType.getComponentType().isAssignableFrom(elementType)) {
            throw new IllegalArgumentException(
                    formatMsg("Element type {} is not storable in backing rows of type {}", elementType.getTypeName(), arrayType.getTypeName()));
        }

        if (arrayType.getComponentType() != elementType) {
            throw new IllegalArgumentException(
                    formatMsg("Outer array row type {} does not match element type {}", arrayType.getTypeName(), elementType.getTypeName()));
        }
    }

    /**
     * Validates an element token, rejects array types that would exceed the JVM 255-dimension array limit
     * once placed inside a two-dimensional matrix array, and boxes primitive scalar types.
     *
     * @param <T> the element type
     * @param elementType the requested element type
     * @return the normalized type
     * @throws IllegalArgumentException if {@code elementType} is {@code null}, {@code void.class}, or an array type with more than 253 dimensions
     */
    @SuppressWarnings("unchecked")
    private static <T> Class<T> normalizeElementType(final Class<T> elementType) throws IllegalArgumentException {
        N.checkArgNotNull(elementType, cs.elementType);
        // void.class is primitive but ClassUtil.wrap leaves it unchanged and no array of it can exist, so
        // without this check it fails deep inside array allocation with a message-less exception.
        N.checkArgument(elementType != void.class, "Element type cannot be void.class");

        if (elementType.isArray()) {
            int dims = 0;

            for (Class<?> type = elementType; type.isArray(); type = type.getComponentType()) {
                dims++;
            }

            // Matrix storage adds two array dimensions (T[][]), so any element type above 253 dimensions
            // cannot be represented by the JVM; reject upfront before inspecting data arguments.
            if (dims > 253) {
                throw new IllegalArgumentException(
                        "Element type " + elementType.getTypeName() + " has too many array dimensions for a matrix array (the JVM limit is 255)");
            }

            return elementType;
        }

        // Only a primitive SCALAR has a wrapper here. ClassUtil.wrap also rewrites primitive array
        // types (int[] -> Integer[]), which would break Matrix<int[]>: its rows really are int[][],
        // so a wrapped element type would no longer match the backing storage.
        return elementType.isPrimitive() ? (Class<T>) ClassUtil.wrap(elementType) : elementType;
    }

    /**
     * Checks that the outer array and each row have the requested exact runtime element type.
     *
     * <p>With {@code acceptErasedHolder}, an outer array whose element type is a proper supertype of
     * {@code elementType} is also accepted: a generic varargs call creates its array from the erasure of
     * the static row type (for example an {@code Object[][]} holding {@code String[]} rows), so that
     * array's runtime type says nothing about the rows. The rows must still be exact, and they are
     * returned in a new, exactly typed outer array.</p>
     *
     * @param <T> the element type
     * @param elementType the requested type, with primitive scalar normalization
     * @param rows the backing rows
     * @param acceptErasedHolder whether an outer array with a wider element type may be re-homed
     * @return a new, exactly typed outer array holding the validated rows
     * @throws IllegalArgumentException if the type is null or {@code void.class}, the rows are null, any row is null, a row has a different
     *         runtime component type, or the outer array has a different runtime element type (a proper supertype is accepted only with
     *         {@code acceptErasedHolder}); or if adding two array dimensions to {@code elementType} would exceed the JVM limit of 255
     */
    @SuppressWarnings("unchecked")
    private static <T> T[][] requireExactStorage(final Class<T> elementType, final T[][] rows, final boolean acceptErasedHolder)
            throws IllegalArgumentException {
        final Class<T> normalizedType = normalizeElementType(elementType);
        N.checkArgNotNull(rows, "Matrix array cannot be null");

        final Class<?> actualElementType = rows.getClass().getComponentType().getComponentType();
        final boolean rehome = acceptErasedHolder && actualElementType != normalizedType && actualElementType.isAssignableFrom(normalizedType);

        if (actualElementType != normalizedType && !rehome) {
            throw new IllegalArgumentException(
                    formatMsg("Matrix outer array must have exact element type {} but has {}. Use copyOf(Class, Object[][]) to widen covariant input",
                            normalizedType.getTypeName(), actualElementType.getTypeName()));
        }

        // normalizeElementType guarantees at most 253 dimensions on normalizedType, so arrayType() is at most 254.
        final Class<?> expectedRowType = rehome ? normalizedType.arrayType() : rows.getClass().getComponentType();
        // Never validate the caller's live array: result is passed directly to the trusted constructor, so a
        // concurrent write between validation and storage could otherwise slip a null, mismatched, or covariant
        // row into this matrix. An exact holder is snapshotted with clone() and its snapshot validated; a
        // re-homed holder is copied into the exactly typed array, reading each caller row only once.
        final int len = rows.length;
        final T[][] result = rehome ? (T[][]) java.lang.reflect.Array.newInstance(expectedRowType, len) : rows.clone();

        if (len > 0) {
            // Validate nullness, exact runtime row type, rectangularity, and distinct row identities in a single
            // row-index-ordered pass so row i is validated completely before row i + 1 is inspected.
            RowIdentityIndex seenRows = null;
            int expectedColumns = 0;

            for (int i = 0; i < len; i++) {
                final T[] row = rehome ? rows[i] : result[i];
                N.checkArgument(row != null, "Row {} cannot be null", i);

                if (row.getClass() != expectedRowType) {
                    throw new IllegalArgumentException(
                            formatMsg("Row {} must have exact runtime type {} but has {}. Use copyOf(Class, Object[][]) to canonicalize covariant rows", i,
                                    expectedRowType.getTypeName(), row.getClass().getTypeName()));
                }

                if (rehome) {
                    result[i] = row;
                }

                if (i == 0) {
                    expectedColumns = row.length;

                    if (len > SMALL_ROW_IDENTITY_SCAN_LIMIT) {
                        seenRows = new RowIdentityIndex(result, len);
                        seenRows.add(0);
                    }
                } else {
                    if (row.length != expectedColumns) {
                        throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, expectedColumns, i, row.length));
                    }

                    if (seenRows != null) {
                        final int firstIndex = seenRows.add(i);

                        if (firstIndex >= 0) {
                            throw new IllegalArgumentException(formatMsg(MSG_DUPLICATE_ROW, i, firstIndex));
                        }
                    } else {
                        for (int j = 0; j < i; j++) {
                            if (result[j] == row) {
                                throw new IllegalArgumentException(formatMsg(MSG_DUPLICATE_ROW, i, j));
                            }
                        }
                    }
                }
            }
        }

        return result;
    }

    /**
     * Allocates a fresh row, including when its length is zero. Callers supply a validated,
     * normalized reference type that can be represented in a matrix's two-dimensional storage.
     *
     * @param <T> the element type
     * @param elementType the non-null, normalized runtime component type for the row
     * @param length the validated non-negative row length
     * @return a fresh row with the requested component type and length
     */
    @SuppressWarnings("unchecked")
    private static <T> T[] newIndependentRow(final Class<T> elementType, final int length) {
        if (elementType == Object.class) {
            return (T[]) new Object[length];
        }

        // N.newArray may reuse a cached zero-length array. Reflection always allocates a fresh
        // row, preserving the invariant that every logical row has independent storage.
        return length == 0 ? (T[]) java.lang.reflect.Array.newInstance(elementType, 0) : N.newArray(elementType, length);
    }

    /**
     * Allocates {@code rowCount} independent rows of {@code columnCount} elements of this matrix's
     * {@code elementType}, for a result whose shape is not degenerate.
     *
     * <p>{@code transpose}, the rotations and {@code reshapeAndPad} fill the rows right after this call.
     * Allocating them here with {@code N.newArray} kept those fill loops as fast as before, while
     * {@link Matrices#newMatrixArray(int, int, Class)} made {@code transpose} of a {@code 2 x 500000}
     * matrix about 1.25x slower (and its multi-dimensional native call, before it allocated per row, 4-5x).</p>
     *
     * @param rowCount the number of rows; positive
     * @param columnCount the number of columns; positive
     * @return the new rows
     */
    private T[][] newRows(final int rowCount, final int columnCount) {
        final T[][] c = N.newArray(arrayType, rowCount);

        for (int i = 0; i < rowCount; i++) {
            c[i] = newIndependentRow(elementType, columnCount);
        }

        return c;
    }

    /**
     * Returns whether this object is the shared {@code Object}-typed empty instance.
     *
     * @return {@code true} only for the instance returned by {@link #empty()}
     */
    boolean isSharedEmptyMatrix() {
        return (Object) this == EMPTY_MATRIX;
    }

    /**
     * Returns the shared {@code Object}-typed matrix with zero rows and zero columns.
     *
     * <p>Returns a shared instance; since an empty matrix has no cells, sharing is safe.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Object> matrix = Matrix.empty();
     * matrix.rowCount();      // returns 0
     * matrix.columnCount();   // returns 0
     * matrix.isEmpty();       // returns true
     * matrix.flatten();       // returns an empty list []
     * }</pre>
     *
     * @return the shared {@code Object}-typed empty matrix
     * @see #empty(Class)
     */
    public static Matrix<Object> empty() {
        return EMPTY_MATRIX;
    }

    /**
     * Returns a typed {@code 0 x 0} matrix. For {@code Object.class} this is the shared instance
     * returned by {@link #empty()}; for any other type a new matrix is created.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> empty = Matrix.empty(String.class);
     * empty.rowCount();      // returns 0
     * empty.columnCount();   // returns 0
     * empty.elementType();   // returns String.class
     * }</pre>
     *
     * @param <T> the element type
     * @param elementType the exact runtime element type; primitive scalar classes are normalized to
     *        their wrapper classes
     * @return an empty matrix whose future allocations use {@code elementType}
     * @throws IllegalArgumentException if {@code elementType} is {@code null} or {@code void.class}, or if adding two array dimensions to
     *         {@code elementType} would exceed the JVM limit of 255
     */
    public static <T> Matrix<T> empty(final Class<T> elementType) throws IllegalArgumentException {
        return empty(elementType, 0);
    }

    /**
     * Returns a typed matrix with zero rows and the specified logical column count. The column
     * count is stored explicitly because a zero-length outer array cannot encode it. For
     * {@code Object.class} with {@code columnCount == 0} this is the shared instance returned by
     * {@link #empty()}; every other combination creates a new matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> empty = Matrix.empty(Integer.class, 3);
     * empty.rowCount();      // returns 0
     * empty.columnCount();   // returns 3
     * empty.elementType();   // returns Integer.class
     * }</pre>
     *
     * @param <T> the element type
     * @param elementType the exact runtime element type; primitive scalar classes are normalized to
     *        their wrapper classes
     * @param columnCount the logical column count; must be non-negative
     * @return a typed {@code 0 x columnCount} matrix
     * @throws IllegalArgumentException if {@code elementType} is {@code null} or {@code void.class}, if {@code columnCount} is negative, or if
     *         adding two array dimensions to {@code elementType} would exceed the JVM limit of 255
     */
    @SuppressWarnings("unchecked")
    public static <T> Matrix<T> empty(final Class<T> elementType, final int columnCount) throws IllegalArgumentException {
        final Class<T> normalizedType = normalizeElementType(elementType);
        N.checkArgument(columnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.columnCount, columnCount);

        if (columnCount == 0 && normalizedType == Object.class) {
            return (Matrix<T>) EMPTY_MATRIX;
        }

        return newResult(Matrices.newMatrixArray(0, 0, normalizedType), normalizedType, columnCount);
    }

    /**
     * Wraps the supplied two-dimensional array as a {@code Matrix}.
     *
     * <p>The matrix retains the provided row arrays but snapshots the outer array. Cell mutations
     * remain visible in both directions; replacing or reordering entries in the caller's outer
     * array does not affect the matrix.</p>
     *
     * <p><b>Runtime-type constraint:</b> the writable type is the supplied arrays' runtime
     * component type, which Java array covariance may make narrower than {@code T}. Prefer
     * {@link #wrap(Class, Object[][])} for writable matrices.</p>
     *
     * <p>Conversely, when this method is called through a generic varargs parameter, the compiler
     * creates the outer array from the erasure of {@code T} (for example an {@code Object[][]}), and
     * that erasure becomes this matrix's element type. Arrays the matrix later allocates and returns as
     * {@code T[]} (for example from {@link #columnCopy(int)} or {@code copy().rowView(int)}) are then
     * {@code Object[]}, so assigning one to, say, a {@code String[]} throws {@link ClassCastException}
     * at the call site. {@link #wrap(Class, Object[][])} re-homes such rows into exactly typed storage.</p>
     *
     * <p>All rows must have the same length as the first row (rectangular array required).
     * The array must not be {@code null}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * String[][] data = {{"a", "b"}, {"c", "d"}};
     * Matrix<String> matrix = Matrix.wrap(data);
     * matrix.get(1, 0);                            // returns "c"
     * data[0][0] = "x";
     * matrix.get(0, 0);                            // returns "x" (row storage shared)
     *
     * // Create a matrix with varargs
     * Matrix<Integer> numbers = Matrix.wrap(new Integer[] {1, 2, 3}, new Integer[] {4, 5, 6});
     * numbers.rowCount();                          // returns 2
     * numbers.columnCount();                       // returns 3
     *
     * Matrix.wrap((Integer[][]) null);                      // throws IllegalArgumentException
     * Matrix.wrap(new Integer[] {1, 2}, new Integer[] {3}); // throws IllegalArgumentException (not rectangular)
     * }</pre>
     *
     * @param <T> the type of elements in the matrix
     * @param a the two-dimensional array to wrap (must not be {@code null})
     * @return a new {@code Matrix} backed by the provided row arrays
     * @throws IllegalArgumentException if the array is {@code null}, if any row is {@code null}, if rows have different lengths, or if two
     *         entries are the same row array
     * @deprecated Prefer {@link #wrap(Class, Object[][])} so the writable runtime element type is explicit.
     */
    @Deprecated
    // Deliberately not @SafeVarargs: the varargs array's runtime type becomes the element type (see the
    // note above), so a generic caller should see the compiler's heap-pollution warning.
    @SuppressWarnings("unchecked")
    public static <T> Matrix<T> wrap(final T[]... a) throws IllegalArgumentException {
        return new Matrix<>(a);
    }

    /**
     * Wraps rows whose runtime component type is exactly {@code elementType}. The outer array is
     * shallow-copied; the rows remain live.
     *
     * <p>Only the rows must be exact. An outer array whose element type is a proper supertype of
     * {@code elementType}, such as the {@code Object[][]} a generic varargs call creates for
     * {@code String[]} rows, is accepted and copied into exactly typed storage. A narrower outer array
     * (for example an {@code Integer[][]} for {@code Number.class}) is rejected.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * String[][] data = {{"a", "b"}, {"c", "d"}};
     * Matrix<String> matrix = Matrix.wrap(String.class, data);
     * matrix.get(1, 0);                            // returns "c"
     * data[0][0] = "x";
     * matrix.get(0, 0);                            // returns "x" (row storage shared)
     *
     * Matrix<Integer> numbers = Matrix.wrap(Integer.class, new Integer[] {1, 2}, new Integer[] {3, 4});
     * numbers.rowCount();                          // returns 2
     * }</pre>
     *
     * @param <T> the element type
     * @param elementType the exact runtime element type; primitive scalar classes are normalized to
     *        their wrapper classes
     * @param a the rectangular, identity-distinct rows to wrap
     * @return a matrix with uniform exact row storage
     * @throws IllegalArgumentException if {@code elementType} is {@code null} or {@code void.class}, if {@code a} is {@code null}, if the
     *         runtime element type of {@code a} is not {@code elementType} or a supertype of it, if the runtime component type of any row differs
     *         from {@code elementType} after primitive scalar normalization, if any row is {@code null}, if rows have different lengths, if two
     *         entries are the same row array, or if adding two array dimensions to {@code elementType} would exceed the JVM limit of 255
     * @see #copyOf(Class, Object[][])
     */
    @SafeVarargs
    public static <T> Matrix<T> wrap(final Class<T> elementType, final T[]... a) throws IllegalArgumentException {
        final T[][] validated = requireExactStorage(elementType, a, true);
        return new Matrix<>(validated, null, validated.length == 0 ? 0 : validated[0].length, true);
    }

    /**
     * Creates a {@code Matrix} that owns a defensive copy of the supplied two-dimensional array structure.
     *
     * <p>Unlike {@link #wrap(Object[][])}, which retains the caller's row arrays, this factory copies
     * every row into freshly allocated, uniform row storage. Subsequent modifications to {@code a} (or its rows)
     * are therefore <b>not</b> visible through the returned matrix, and vice versa. The element references
     * themselves are not cloned (each row is shallow-copied, like {@link #copy()}). The result row type is
     * the input outer array's runtime element type; array covariance can make that narrower than static
     * {@code T}, which is why the explicit-token overload is preferred. When this method is called through a
     * generic varargs parameter, that type is instead the erasure of {@code T} (for example {@code Object}),
     * so every result row, and every {@code T[]} the matrix later returns, is an {@code Object[]}; assigning
     * one to, say, a {@code String[]} throws {@link ClassCastException} at the call site.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * String[][] data = {{"a", "b"}, {"c", "d"}};
     * Matrix<String> matrix = Matrix.copyOf(data);
     * data[0][0] = "x";
     * matrix.get(0, 0);                            // returns "a" (copy is independent)
     *
     * Matrix.copyOf((String[][]) null);                           // throws IllegalArgumentException
     * Matrix.copyOf(new String[] {"a"}, new String[] {"b", "c"}); // throws IllegalArgumentException (not rectangular)
     * }</pre>
     *
     * <p>Because every row is copied independently, an input that repeats the same row array is accepted here,
     * while {@code wrap(...)} would reject it.</p>
     *
     * @param <T> the type of elements in the matrix
     * @param a the two-dimensional array to copy (must not be {@code null})
     * @return a new {@code Matrix} with independent, uniform row storage and shared element references
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row is {@code null}, or if rows have different lengths
     *         (non-rectangular array)
     * @see #wrap(Object[][])
     * @see #copy()
     * @deprecated Prefer {@link #copyOf(Class, Object[][])} so result row arrays have an explicit,
     *             uniform runtime component type.
     */
    @Deprecated
    // Deliberately not @SafeVarargs: the varargs array's runtime type becomes the result row type (see
    // the note above), so a generic caller should see the compiler's heap-pollution warning.
    @SuppressWarnings("unchecked")
    public static <T> Matrix<T> copyOf(final T[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, "Matrix array cannot be null");
        final Class<T> runtimeElementType = (Class<T>) a.getClass().getComponentType().getComponentType();
        return copyOf(runtimeElementType, a);
    }

    /**
     * Copies the supplied rectangular data into newly allocated rows whose runtime component type
     * is exactly {@code elementType}. Covariant and heterogeneous source rows are widened safely;
     * repeated source-row identities become independent result rows.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Number[][] data = {new Integer[] {1, 2}, new Double[] {3.5, 4.5}};
     * Matrix<Number> matrix = Matrix.copyOf(Number.class, data);
     * matrix.set(0, 0, 1.5);                       // valid: every row is Number[]
     * Number first = data[0][0];                   // still 1 (copy is independent)
     * }</pre>
     *
     * @param <T> the element type
     * @param elementType the exact runtime element type for every result row; primitive scalar classes
     *        are normalized to their wrapper classes
     * @param a the rectangular source rows
     * @return an independently stored matrix with uniform exact row storage
     * @throws IllegalArgumentException if {@code elementType} is {@code null} or {@code void.class}, if {@code a} is {@code null}, if any row of
     *         {@code a} is {@code null}, if rows have different lengths, or if adding two array dimensions to {@code elementType} would exceed
     *         the JVM limit of 255
     * @throws ArrayStoreException if a source value is not assignable to {@code elementType}
     */
    @SafeVarargs
    @SuppressWarnings("unchecked")
    public static <T> Matrix<T> copyOf(final Class<T> elementType, final T[]... a) throws IllegalArgumentException, ArrayStoreException {
        final Class<T> normalizedType = normalizeElementType(elementType);
        N.checkArgNotNull(a, "Matrix array cannot be null");

        if (a.length == 0) {
            return newResult(Matrices.newMatrixArray(0, 0, normalizedType), null, 0);
        }

        // Snapshot the outer array once so concurrent mutations to the caller's array cannot cause a
        // null or mismatched-length row to slip past validation into the copy loop.
        final T[][] rows = a.clone();
        final int rowCount = rows.length;
        N.checkArgument(rows[0] != null, "Row 0 cannot be null");
        final int columnCount = rows[0].length;

        // Validate every remaining row before copying any of them, so a malformed row is always reported as
        // IllegalArgumentException rather than being preempted by an ArrayStoreException from an earlier row.
        for (int i = 1; i < rowCount; i++) {
            final T[] row = rows[i];
            N.checkArgument(row != null, "Row {} cannot be null", i);

            if (row.length != columnCount) {
                throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, columnCount, i, row.length));
            }
        }

        if (columnCount == 0) {
            return newResult(Matrices.newMatrixArray(rowCount, 0, normalizedType), null, 0);
        }

        // Reuse the private outer snapshot when its component type already matches expectedRowType,
        // replacing each slot in place with an independent clone or widened row copy.
        final Class<T[]> expectedRowType = (Class<T[]>) normalizedType.arrayType();
        final T[][] copy = rows.getClass().getComponentType() == expectedRowType ? rows : N.newArray(expectedRowType, rowCount);

        for (int i = 0; i < rowCount; i++) {
            final T[] src = rows[i];

            if (src.getClass() == expectedRowType) {
                copy[i] = src.clone();
            } else {
                final T[] dst = newIndependentRow(normalizedType, columnCount);
                System.arraycopy(src, 0, dst, 0, columnCount);
                copy[i] = dst;
            }
        }

        return newResult(copy, null, columnCount);
    }

    /**
     * Creates a square diagonal matrix with the given values on the main diagonal (upper-left to lower-right).
     * All other elements are {@code null}. The resulting matrix is always square with size {@code n×n},
     * where {@code n} is the length of the diagonal array.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * // Create a 3×3 diagonal matrix
     * Matrix<Integer> diag = Matrix.ofMainDiagonal(new Integer[] {1, 2, 3});
     * // Creates: [[1, null, null],
     * //           [null, 2, null],
     * //           [null, null, 3]]
     * diag.get(0, 0);   // returns 1
     * diag.get(1, 1);   // returns 2
     * diag.get(0, 1);   // returns null (off-diagonal)
     *
     * // Create a 2×2 diagonal matrix with strings
     * Matrix<String> strDiag = Matrix.ofMainDiagonal(new String[] {"A", "B"});
     * strDiag.get(0, 0);   // returns "A"
     * strDiag.get(0, 1);   // returns null (off-diagonal)
     *
     * Matrix.ofMainDiagonal((Integer[]) null);   // throws IllegalArgumentException
     * }</pre>
     *
     * @param <T> the type of elements in the matrix
     * @param mainDiagonal the diagonal values (must not be {@code null})
     * @return a square matrix with the given diagonal values on the main diagonal
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null}, or if adding two dimensions to the inferred element type exceeds
     *         the JVM limit of 255
     * @see #ofDiagonals(Object[], Object[])
     * @see #ofAntiDiagonal(Object[])
     * @deprecated Prefer {@link #ofMainDiagonal(Class, Object[])} to make the writable runtime
     *             element type explicit.
     */
    @Deprecated
    public static <T> Matrix<T> ofMainDiagonal(final T[] mainDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(mainDiagonal, cs.mainDiagonal);

        return ofDiagonals(mainDiagonal, null);
    }

    /**
     * Creates a square matrix with the supplied main diagonal and exact runtime element type.
     * All off-diagonal cells are {@code null}; an empty diagonal produces a typed {@code 0 x 0} matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> diag = Matrix.ofMainDiagonal(Integer.class, new Integer[] {1, 2, 3});
     * diag.get(0, 0);   // returns 1
     * diag.get(1, 1);   // returns 2
     * diag.get(0, 1);   // returns null (off-diagonal)
     * }</pre>
     *
     * @param <T> the element type
     * @param elementType the exact runtime element type; primitive scalar classes are normalized to
     *        their wrapper classes
     * @param mainDiagonal the diagonal values; must not be {@code null}
     * @return the new square diagonal matrix
     * @throws IllegalArgumentException if {@code elementType} is {@code null} or {@code void.class}, if {@code mainDiagonal} is {@code null}, or
     *         if adding two array dimensions to {@code elementType} would exceed the JVM limit of 255
     * @throws ArrayStoreException if a value is not assignable to {@code elementType}
     */
    public static <T> Matrix<T> ofMainDiagonal(final Class<T> elementType, final T[] mainDiagonal) throws IllegalArgumentException, ArrayStoreException {
        final Class<T> normalizedType = normalizeElementType(elementType);
        N.checkArgNotNull(mainDiagonal, cs.mainDiagonal);
        return ofDiagonalsInternal(normalizedType, mainDiagonal, null);
    }

    /**
     * Creates a square diagonal matrix with the given values on the anti-diagonal (upper-right to lower-left).
     * All other elements are {@code null}. The resulting matrix is always square with size {@code n×n},
     * where {@code n} is the length of the diagonal array. The first element in the array goes to the
     * top-right corner, and subsequent elements move diagonally down-left.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * // Create a 3×3 anti-diagonal matrix
     * Matrix<Integer> diag = Matrix.ofAntiDiagonal(new Integer[] {1, 2, 3});
     * // Creates: [[null, null, 1],
     * //           [null, 2, null],
     * //           [3, null, null]]
     * diag.get(0, 2);   // returns 1
     * diag.get(2, 0);   // returns 3
     * diag.get(0, 0);   // returns null (off anti-diagonal)
     *
     * // Create a 2×2 anti-diagonal matrix with strings
     * Matrix<String> strDiag = Matrix.ofAntiDiagonal(new String[] {"X", "Y"});
     * strDiag.get(0, 1);   // returns "X"
     * strDiag.get(1, 0);   // returns "Y"
     *
     * Matrix.ofAntiDiagonal((Integer[]) null);   // throws IllegalArgumentException
     * }</pre>
     *
     * @param <T> the type of elements in the matrix
     * @param antiDiagonal the anti-diagonal values (must not be {@code null})
     * @return a square matrix with the given anti-diagonal values
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null}, or if adding two dimensions to the inferred element type exceeds
     *         the JVM limit of 255
     * @see #ofDiagonals(Object[], Object[])
     * @see #ofMainDiagonal(Object[])
     * @deprecated Prefer {@link #ofAntiDiagonal(Class, Object[])} to make the writable runtime
     *             element type explicit.
     */
    @Deprecated
    public static <T> Matrix<T> ofAntiDiagonal(final T[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);

        return ofDiagonals(null, antiDiagonal);
    }

    /**
     * Creates a square matrix with the supplied anti-diagonal and exact runtime element type.
     * Values run from the upper-right corner down and left. All other cells are {@code null}; an
     * empty diagonal produces a typed {@code 0 x 0} matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> diag = Matrix.ofAntiDiagonal(Integer.class, new Integer[] {1, 2, 3});
     * diag.get(0, 2);   // returns 1
     * diag.get(2, 0);   // returns 3
     * diag.get(0, 0);   // returns null (off anti-diagonal)
     * }</pre>
     *
     * @param <T> the element type
     * @param elementType the exact runtime element type; primitive scalar classes are normalized to
     *        their wrapper classes
     * @param antiDiagonal the diagonal values; must not be {@code null}
     * @return the new square diagonal matrix
     * @throws IllegalArgumentException if {@code elementType} is {@code null} or {@code void.class}, if {@code antiDiagonal} is {@code null}, or
     *         if adding two array dimensions to {@code elementType} would exceed the JVM limit of 255
     * @throws ArrayStoreException if a value is not assignable to {@code elementType}
     */
    public static <T> Matrix<T> ofAntiDiagonal(final Class<T> elementType, final T[] antiDiagonal) throws IllegalArgumentException, ArrayStoreException {
        final Class<T> normalizedType = normalizeElementType(elementType);
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);
        return ofDiagonalsInternal(normalizedType, null, antiDiagonal);
    }

    /**
     * Creates a square matrix with values on both diagonals.
     * The main diagonal runs from upper-left to lower-right, and the anti-diagonal
     * runs from upper-right to lower-left. If diagonals intersect (odd dimension),
     * the main diagonal value takes precedence. At least one diagonal must be non-{@code null},
     * and two non-empty diagonals must have the same length.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> diag = Matrix.ofDiagonals(new String[] {"A", "B", "C"}, new String[] {"X", "Y", "Z"});
     * // Creates: [["A", null, "X"],
     * //           [null, "B", null],
     * //           ["Z", null, "C"]]
     * diag.get(0, 0);   // returns "A"
     * diag.get(0, 2);   // returns "X"
     * diag.get(1, 1);   // returns "B" (main diagonal wins at the center)
     * diag.get(2, 0);   // returns "Z"
     *
     * // With intersection (odd dimension): main diagonal takes precedence
     * Matrix<Integer> numbers = Matrix.ofDiagonals(new Integer[] {1, 2, 3}, new Integer[] {7, 8, 9});
     * numbers.get(1, 1);   // returns 2 (main diagonal wins over anti-diagonal 8)
     * numbers.get(0, 2);   // returns 7
     *
     * Matrix.ofDiagonals((Integer[]) null, (Integer[]) null);            // throws IllegalArgumentException (both null)
     * Matrix.ofDiagonals(new Integer[] {1, 2}, new Integer[] {1, 2, 3}); // throws IllegalArgumentException (length mismatch)
     * }</pre>
     *
     * @param <T> the type of elements in the matrix
     * @param mainDiagonal the values for the main diagonal (upper-left to lower-right); may be {@code null} if
     *                     {@code antiDiagonal} is non-{@code null}; may be empty
     * @param antiDiagonal the values for the anti-diagonal (upper-right to lower-left); may be {@code null} if
     *                     {@code mainDiagonal} is non-{@code null}; may be empty
     * @return a square matrix with the given diagonal values, or an empty matrix when both supplied diagonals
     *         are empty or one is {@code null} and the other is empty
     * @throws IllegalArgumentException if both arrays are {@code null}, or if both diagonals are non-empty and have different lengths, or if
     *         adding two dimensions to the inferred element type exceeds the JVM limit of 255
     * @throws SecurityException if a security manager denies access to type metadata while inferring the common runtime element type
     * @see #ofMainDiagonal(Object[])
     * @see #ofAntiDiagonal(Object[])
     * @deprecated Prefer {@link #ofDiagonals(Class, Object[], Object[])} to make the writable
     *             runtime element type explicit.
     */
    @Deprecated
    @SuppressWarnings("null")
    public static <T> Matrix<T> ofDiagonals(final T[] mainDiagonal, final T[] antiDiagonal) throws IllegalArgumentException, SecurityException {
        N.checkArgument(mainDiagonal != null || antiDiagonal != null, "Both 'mainDiagonal' and 'antiDiagonal' can't be null");

        N.checkArgument(N.isEmpty(mainDiagonal) || N.isEmpty(antiDiagonal) || mainDiagonal.length == antiDiagonal.length,
                "The lengths of 'mainDiagonal' and 'antiDiagonal' must be the same: mainDiagonal length={}, antiDiagonal length={}", N.len(mainDiagonal),
                N.len(antiDiagonal));

        final int len = N.max(N.len(mainDiagonal), N.len(antiDiagonal));
        final Class<?> leftComponentClass = mainDiagonal == null ? null : mainDiagonal.getClass().getComponentType();
        final Class<?> rightComponentClass = antiDiagonal == null ? null : antiDiagonal.getClass().getComponentType();

        final Class<?> commonType = Matrices.resolveCommonAssignableType(leftComponentClass, rightComponentClass);

        @SuppressWarnings("unchecked")
        final T[][] result = Matrices.newMatrixArray(len, len, (Class<T>) commonType);

        if (N.notEmpty(antiDiagonal)) {
            for (int i = 0, j = len - 1; i < len; i++, j--) {
                result[i][j] = antiDiagonal[i];
            }
        }

        // Written after the anti-diagonal so that, for an odd-sized matrix, the main-diagonal value wins
        // at the single cell the two diagonals share (the center).
        if (N.notEmpty(mainDiagonal)) {
            for (int i = 0; i < len; i++) {
                result[i][i] = mainDiagonal[i]; // NOSONAR
            }
        }

        return newResult(result, null, len);
    }

    /**
     * Creates a square matrix with values on one or both diagonals and exact, uniform runtime
     * element storage. The main diagonal runs from upper-left to lower-right, and the anti-diagonal
     * runs from upper-right to lower-left. All off-diagonal cells are {@code null}. If the diagonals
     * intersect (odd dimension), the main-diagonal value takes precedence at the center cell. At
     * least one diagonal must be non-{@code null}, and two non-empty diagonals must have the same
     * length; supplying empty diagonals (or one {@code null} and one empty diagonal) produces a typed
     * {@code 0 x 0} matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> diag = Matrix.ofDiagonals(String.class, new String[] {"A", "B", "C"}, new String[] {"X", "Y", "Z"});
     * diag.get(0, 0);   // returns "A"
     * diag.get(0, 2);   // returns "X"
     * diag.get(1, 1);   // returns "B" (main diagonal wins at the center)
     * diag.get(0, 1);   // returns null (off-diagonal)
     * }</pre>
     *
     * @param <T> the element type
     * @param elementType the exact runtime element type; primitive scalar classes are normalized to
     *        their wrapper classes
     * @param mainDiagonal main-diagonal values (upper-left to lower-right), or {@code null} when
     *        {@code antiDiagonal} is supplied; may be empty
     * @param antiDiagonal anti-diagonal values (upper-right to lower-left), or {@code null} when
     *        {@code mainDiagonal} is supplied; may be empty
     * @return a square matrix with the given diagonal values, or a typed {@code 0 x 0} matrix when
     *         no non-empty diagonal is supplied
     * @throws IllegalArgumentException if {@code elementType} is {@code null} or {@code void.class}, if both diagonals are {@code null}, if two
     *         non-empty diagonals have different lengths, or if adding two array dimensions to {@code elementType} would exceed the JVM limit of
     *         255
     * @throws ArrayStoreException if a stored diagonal value is not assignable to {@code elementType}
     *         after primitive scalar normalization
     * @see #ofMainDiagonal(Class, Object[])
     * @see #ofAntiDiagonal(Class, Object[])
     */
    public static <T> Matrix<T> ofDiagonals(final Class<T> elementType, final T[] mainDiagonal, final T[] antiDiagonal)
            throws IllegalArgumentException, ArrayStoreException {
        return ofDiagonalsInternal(normalizeElementType(elementType), mainDiagonal, antiDiagonal);
    }

    /**
     * Builds a diagonal matrix after the caller has validated and normalized {@code normalizedType}.
     *
     * @param <T> the element type
     * @param normalizedType the validated, normalized runtime element type
     * @param mainDiagonal main-diagonal values, or {@code null} when {@code antiDiagonal} is supplied
     * @param antiDiagonal anti-diagonal values, or {@code null} when {@code mainDiagonal} is supplied
     * @return the new square matrix
     * @throws IllegalArgumentException if both diagonals are {@code null}, two non-empty diagonals have different lengths, or adding two array
     *         dimensions to {@code normalizedType} would exceed the JVM limit of 255
     * @throws ArrayStoreException if a stored diagonal value is not assignable to {@code normalizedType}
     */
    private static <T> Matrix<T> ofDiagonalsInternal(final Class<T> normalizedType, final T[] mainDiagonal, final T[] antiDiagonal)
            throws IllegalArgumentException, ArrayStoreException {
        N.checkArgument(mainDiagonal != null || antiDiagonal != null, "Both 'mainDiagonal' and 'antiDiagonal' can't be null");
        N.checkArgument(N.isEmpty(mainDiagonal) || N.isEmpty(antiDiagonal) || mainDiagonal.length == antiDiagonal.length,
                "The lengths of 'mainDiagonal' and 'antiDiagonal' must be the same: mainDiagonal length={}, antiDiagonal length={}", N.len(mainDiagonal),
                N.len(antiDiagonal));

        final boolean hasMain = N.notEmpty(mainDiagonal);
        final boolean hasAnti = N.notEmpty(antiDiagonal);
        final int len = N.max(N.len(mainDiagonal), N.len(antiDiagonal));
        final int overwrittenAntiCenter = hasMain && hasAnti && (len & 1) != 0 ? len >>> 1 : -1;

        // Fail fast before allocating the O(len^2) backing array when a diagonal array has a wider runtime
        // component type; skip the center cell of antiDiagonal when mainDiagonal takes precedence there.
        if (hasAnti && !normalizedType.isAssignableFrom(antiDiagonal.getClass().getComponentType())) {
            for (int i = 0; i < len; i++) {
                if (i == overwrittenAntiCenter) {
                    continue;
                }

                final T value = antiDiagonal[i];

                if (value != null && !normalizedType.isInstance(value)) {
                    throw new ArrayStoreException(value.getClass().getName());
                }
            }
        }

        if (hasMain && !normalizedType.isAssignableFrom(mainDiagonal.getClass().getComponentType())) {
            for (int i = 0; i < len; i++) {
                final T value = mainDiagonal[i];

                if (value != null && !normalizedType.isInstance(value)) {
                    throw new ArrayStoreException(value.getClass().getName());
                }
            }
        }

        final T[][] result = Matrices.newMatrixArray(len, len, normalizedType);

        if (hasAnti) {
            for (int i = 0, j = len - 1; i < len; i++, j--) {
                if (i != overwrittenAntiCenter) {
                    result[i][j] = antiDiagonal[i];
                }
            }
        }

        if (hasMain) {
            for (int i = 0; i < len; i++) {
                result[i][i] = mainDiagonal[i]; // NOSONAR: main diagonal intentionally wins at the center.
            }
        }

        return newResult(result, null, len);
    }

    /**
     * Returns the element at the specified row and column indices.
     * Row and column indices are 0-based.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"A", "B"}, {"C", "D"}});
     * matrix.get(1, 0);    // returns "C"
     * matrix.get(1, 1);    // returns "D"
     * matrix.get(5, 0);    // throws ArrayIndexOutOfBoundsException
     *
     * Matrix<String> withNull = Matrix.wrap(String.class, new String[][] {{"A", null}});
     * withNull.get(0, 1);  // returns null (null elements are permitted)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return the element at position ({@code rowIndex}, {@code columnIndex}); may be {@code null}
     *         since {@code null} elements are permitted
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex < 0 || rowIndex >= rowCount}, or {@code columnIndex < 0 || columnIndex >=
     *         columnCount}
     */
    @MayReturnNull
    public T get(final int rowIndex, final int columnIndex) throws ArrayIndexOutOfBoundsException {
        return a[rowIndex][columnIndex];
    }

    /**
     * Returns the element at the specified point.
     * This is a convenience method that accepts a Point object instead of separate row and column indices.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"a", "b", "c"}, {"d", "e", "f"}});
     * matrix.get(Point.of(1, 2));   // returns "f" (same as matrix.get(1, 2))
     * matrix.get(Point.of(0, 0));   // returns "a"
     * matrix.get((Point) null);     // throws IllegalArgumentException
     * matrix.get(Point.of(5, 0));   // throws ArrayIndexOutOfBoundsException
     * }</pre>
     *
     * @param point the point containing row and column indices (must not be {@code null})
     * @return the element at the specified point; may be {@code null} since {@code null} elements
     *         are permitted
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if the point's row index is outside {@code [0, rowCount)} or its column index is outside {@code [0,
     *         columnCount)}
     * @see #get(int, int)
     */
    @MayReturnNull
    public T get(final Point point) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        return a[point.rowIndex()][point.columnIndex()];
    }

    /**
     * Sets the element at the specified row and column indices.
     * Row and column indices are 0-based.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"a", "b", "c"}, {"d", "e", "f"}});
     * matrix.set(1, 2, "newValue");
     * matrix.get(1, 2);            // returns "newValue"
     * matrix.set(0, 0, null);
     * matrix.get(0, 0);            // returns null (null elements are permitted)
     * matrix.set(5, 0, "x");       // throws ArrayIndexOutOfBoundsException
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @param value the value to set; may be {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex < 0 || rowIndex >= rowCount}, or {@code columnIndex < 0 || columnIndex >=
     *         columnCount}
     * @throws ArrayStoreException if {@code value} is non-{@code null} and not assignable to the row's runtime storage component type
     */
    public void set(final int rowIndex, final int columnIndex, final T value) throws ArrayIndexOutOfBoundsException, ArrayStoreException {
        a[rowIndex][columnIndex] = value;
    }

    /**
     * Sets the element at the specified point.
     * This is a convenience method that takes a Point object instead of separate indices.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"a", "b"}, {"c", "d"}});
     * matrix.set(Point.of(0, 1), "X");   // same as matrix.set(0, 1, "X")
     * matrix.get(0, 1);                  // returns "X"
     * matrix.set((Point) null, "x");     // throws IllegalArgumentException
     * matrix.set(Point.of(5, 0), "x");   // throws ArrayIndexOutOfBoundsException
     * }</pre>
     *
     * @param point the point containing row and column indices (must not be {@code null})
     * @param value the value to set; may be {@code null}
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if the point's row index is outside {@code [0, rowCount)} or its column index is outside {@code [0,
     *         columnCount)}
     * @throws ArrayStoreException if {@code value} is non-{@code null} and not assignable to the row's runtime storage component type
     * @see #set(int, int, Object)
     */
    public void set(final Point point, final T value) throws IllegalArgumentException, ArrayIndexOutOfBoundsException, ArrayStoreException {
        N.checkArgNotNull(point, cs.point);

        a[point.rowIndex()][point.columnIndex()] = value;
    }

    /**
     * Returns the element directly above the specified position, if it exists.
     * This method provides safe access without throwing an exception when at the top edge of the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"A", "B"}, {"C", "D"}});
     * matrix.valueAbove(1, 0).get();        // returns "A"
     * matrix.valueAbove(1, 1).get();        // returns "B"
     * matrix.valueAbove(0, 0).isEmpty();    // returns true (no row above the top edge)
     * matrix.valueAbove(5, 0);              // throws IndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return a {@link Nullable} containing the element at position {@code (rowIndex - 1, columnIndex)},
     *         or {@link Nullable#empty()} if {@code rowIndex == 0}. Note that a non-empty {@code Nullable}
     *         may itself contain {@code null} since {@code null} elements are permitted in the matrix.
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0 || rowIndex >= rowCount}, or {@code columnIndex < 0 || columnIndex >=
     *         columnCount}
     */
    public Nullable<T> valueAbove(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == 0 ? Nullable.empty() : Nullable.of(a[rowIndex - 1][columnIndex]);
    }

    /**
     * Returns the element directly below the specified position, if it exists.
     * This method provides safe access without throwing an exception when at the bottom edge of the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"A", "B"}, {"C", "D"}});
     * matrix.valueBelow(0, 0).get();        // returns "C"
     * matrix.valueBelow(0, 1).get();        // returns "D"
     * matrix.valueBelow(1, 0).isEmpty();    // returns true (no row below the bottom edge)
     * matrix.valueBelow(0, 5);              // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return a {@link Nullable} containing the element at position {@code (rowIndex + 1, columnIndex)},
     *         or {@link Nullable#empty()} if {@code rowIndex == rowCount - 1}. Note that a non-empty
     *         {@code Nullable} may itself contain {@code null} since {@code null} elements are permitted
     *         in the matrix.
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0 || rowIndex >= rowCount}, or {@code columnIndex < 0 || columnIndex >=
     *         columnCount}
     */
    public Nullable<T> valueBelow(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == rowCount - 1 ? Nullable.empty() : Nullable.of(a[rowIndex + 1][columnIndex]);
    }

    /**
     * Returns the element directly to the left of the specified position, if it exists.
     * This method provides safe access without throwing an exception when at the leftmost edge of the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"A", "B"}, {"C", "D"}});
     * matrix.valueLeft(0, 1).get();        // returns "A"
     * matrix.valueLeft(1, 1).get();        // returns "C"
     * matrix.valueLeft(0, 0).isEmpty();    // returns true (no column to the left of the leftmost edge)
     * matrix.valueLeft(5, 0);              // throws IndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return a {@link Nullable} containing the element at position {@code (rowIndex, columnIndex - 1)},
     *         or {@link Nullable#empty()} if {@code columnIndex == 0}. Note that a non-empty
     *         {@code Nullable} may itself contain {@code null} since {@code null} elements are permitted
     *         in the matrix.
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0 || rowIndex >= rowCount}, or {@code columnIndex < 0 || columnIndex >=
     *         columnCount}
     */
    public Nullable<T> valueLeft(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == 0 ? Nullable.empty() : Nullable.of(a[rowIndex][columnIndex - 1]);
    }

    /**
     * Returns the element directly to the right of the specified position, if it exists.
     * This method provides safe access without throwing an exception when at the rightmost edge of the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"A", "B"}, {"C", "D"}});
     * matrix.valueRight(0, 0).get();        // returns "B"
     * matrix.valueRight(1, 0).get();        // returns "D"
     * matrix.valueRight(0, 1).isEmpty();    // returns true (no column to the right of the rightmost edge)
     * matrix.valueRight(0, 5);              // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return a {@link Nullable} containing the element at position {@code (rowIndex, columnIndex + 1)},
     *         or {@link Nullable#empty()} if {@code columnIndex == columnCount - 1}. Note that a non-empty
     *         {@code Nullable} may itself contain {@code null} since {@code null} elements are permitted
     *         in the matrix.
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0 || rowIndex >= rowCount}, or {@code columnIndex < 0 || columnIndex >=
     *         columnCount}
     */
    public Nullable<T> valueRight(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == columnCount - 1 ? Nullable.empty() : Nullable.of(a[rowIndex][columnIndex + 1]);
    }

    /**
     * Returns the specified row as an array.
     *
     * <p><b>&#9888;&#65039; Live view:</b> The returned array is the live internal row, so subsequent modifications
     * are mirrored in the matrix. If you need an independent copy, use {@link #rowCopy(int)}
     * or call {@code .clone()} on the returned array.</p>
     *
     * <p><b>&#9888;&#65039; Runtime component type:</b> the returned array is the row exactly as it is
     * stored internally, with no conversion performed. For matrices created through explicit-type
     * constructors or factories such as {@link #ofDiagonals(Class, Object[], Object[])}, every row has
     * the normalized runtime component type {@link #elementType()} (which may be more specific than
     * {@code Object[]}). For matrices created through legacy wrapping overloads, an individual backing
     * row may have an even narrower runtime component type than {@link #elementType()}, so writing an
     * otherwise valid {@code T} into it can throw {@link ArrayStoreException}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"A", "B"}, {"C", "D"}});
     * String[] rowData = matrix.rowView(0);
     * rowData[0] = "X";          // modifies the matrix directly (live view)
     * matrix.get(0, 0);          // returns "X"
     *
     * // Use clone() if you need an independent copy
     * String[] rowCopy = matrix.rowView(1).clone();
     * rowCopy[0] = "Y";          // does NOT affect the matrix
     * matrix.get(1, 0);          // returns "C"
     *
     * matrix.rowView(5);         // throws IndexOutOfBoundsException (row index out of bounds)
     * matrix.rowView(-1);        // throws IndexOutOfBoundsException (negative index)
     * }</pre>
     *
     * @param rowIndex the index of the row to retrieve (0-based)
     * @return the live internal row array
     * @throws IndexOutOfBoundsException if {@code rowIndex} is negative or greater than or equal to {@code rowCount}
     * @see #rowCopy(int)
     */
    @Override
    public T[] rowView(final int rowIndex) throws IndexOutOfBoundsException {
        checkRowIndex(rowIndex);

        return a[rowIndex];
    }

    /**
     * Returns a defensive (shallow) copy of the specified row.
     * The returned array is a new array, so replacing its slots does not affect this matrix;
     * however, the element references themselves are shared with the matrix. Contrast with
     * {@link #rowView(int)}, which returns the live internal row array.
     * The copy retains that row's runtime component type, which may be narrower than this matrix's
     * element type when it was constructed through a legacy wrapping overload.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"A", "B"}, {"C", "D"}});
     * String[] rowCopy = matrix.rowCopy(1);   // returns ["C", "D"]
     * rowCopy[0] = "X";                       // does NOT affect the matrix
     * matrix.get(1, 0);                       // returns "C"
     *
     * matrix.rowCopy(5);    // throws IndexOutOfBoundsException (row index out of bounds)
     * matrix.rowCopy(-1);   // throws IndexOutOfBoundsException (negative index)
     * }</pre>
     *
     * @param rowIndex the index of the row to retrieve (0-based)
     * @return a new array containing the values from the specified row
     * @throws IndexOutOfBoundsException if {@code rowIndex} is negative or greater than or equal to {@code rowCount}
     * @see #rowView(int)
     * @see #columnCopy(int)
     */
    @Override
    public T[] rowCopy(final int rowIndex) throws IndexOutOfBoundsException {
        checkRowIndex(rowIndex);

        return a[rowIndex].clone();
    }

    /**
     * Returns a defensive (shallow) copy of the specified column as a new array.
     *
     * <p>Unlike {@link #rowView(int)}, this method always returns a new array because columns are not
     * stored contiguously. Replacing slots in the returned array does not affect this matrix;
     * however, the element references themselves are shared with the matrix (same shallow-copy
     * semantics as {@link #rowCopy(int)}).</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"A", "B"}, {"C", "D"}});
     * String[] colData = matrix.columnCopy(1);   // returns ["B", "D"]
     * colData[0] = "X";                          // does NOT affect the matrix (it's a copy)
     * matrix.get(0, 1);                          // returns "B"
     *
     * matrix.columnCopy(5);    // throws IndexOutOfBoundsException (column index out of bounds)
     * matrix.columnCopy(-1);   // throws IndexOutOfBoundsException (negative index)
     * }</pre>
     *
     * @param columnIndex the index of the column to retrieve (0-based)
     * @return a new array containing the values from the specified column, including a fresh empty array when there are no rows
     * @throws IndexOutOfBoundsException if {@code columnIndex} is negative or greater than or equal to {@code columnCount}
     * @see #rowCopy(int)
     * @see #rowView(int)
     */
    @Override
    public T[] columnCopy(final int columnIndex) throws IndexOutOfBoundsException {
        checkColumnIndex(columnIndex);

        final T[] res = newIndependentRow(elementType, rowCount);

        for (int i = 0; i < rowCount; i++) {
            res[i] = a[i][columnIndex];
        }

        return res;
    }

    /**
     * Replaces an entire row with values from the given array.
     * The array must have the same length as the number of columns in this matrix.
     * The values are copied from the provided array, so subsequent modifications to
     * the input array will not affect the matrix.
     *
     * <p>This method modifies the matrix in-place.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"A", "B"}, {"C", "D"}});
     * matrix.setRow(0, new String[] {"X", "Y"});
     * matrix.get(0, 0);                              // returns "X"
     * matrix.get(0, 1);                              // returns "Y"
     *
     * matrix.setRow(0, (String[]) null);            // throws IllegalArgumentException (null row)
     * matrix.setRow(0, new String[] {"X"});         // throws IllegalArgumentException (length != columnCount)
     * matrix.setRow(5, new String[] {"X", "Y"});    // throws IndexOutOfBoundsException (row index out of bounds)
     * }</pre>
     *
     * @param rowIndex the row index to replace (0-based)
     * @param row the new row data (must have exactly {@code columnCount} elements)
     * @throws IndexOutOfBoundsException if {@code rowIndex} is negative or greater than or equal to {@code rowCount}
     * @throws IllegalArgumentException if {@code row} is {@code null} or if {@code row.length} does not equal {@code columnCount}
     * @throws ArrayStoreException if any element of {@code row} is not assignable to the row's runtime storage component type. If this is
     *         thrown, the matrix may be left partially modified: writes performed before the offending element are not rolled back.
     */
    public void setRow(final int rowIndex, final T[] row) throws IndexOutOfBoundsException, IllegalArgumentException, ArrayStoreException {
        checkRowIndex(rowIndex);
        N.checkArgNotNull(row, cs.row);
        N.checkArgument(row.length == columnCount, MSG_ROW_LENGTH_MISMATCH, columnCount, row.length);

        final T[] target = a[rowIndex];

        if (columnCount > 0 && row != target) {
            System.arraycopy(row, 0, target, 0, columnCount);
        }
    }

    /**
     * Replaces an entire column with values from the given array.
     * The array must have the same length as the number of rows in this matrix.
     * Each element is copied to the corresponding row in the specified column.
     *
     * <p>This method modifies the matrix in-place.</p>
     *
     * <p>If the supplied array is one of this matrix's live backing rows (for example a value returned
     * by {@link #rowView(int)}), it is snapshotted first, so the values read are the ones in place when
     * this method was called.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"A", "B"}, {"C", "D"}});
     * matrix.setColumn(1, new String[] {"X", "Y"});
     * matrix.get(0, 1);                                 // returns "X"
     * matrix.get(1, 1);                                 // returns "Y"
     *
     * matrix.setColumn(1, (String[]) null);            // throws IllegalArgumentException (null column)
     * matrix.setColumn(1, new String[] {"X"});         // throws IllegalArgumentException (length != rowCount)
     * matrix.setColumn(5, new String[] {"X", "Y"});    // throws IndexOutOfBoundsException (column index out of bounds)
     * }</pre>
     *
     * @param columnIndex the column index to replace (0-based)
     * @param column the new column data (must have exactly {@code rowCount} elements)
     * @throws IndexOutOfBoundsException if {@code columnIndex} is negative or greater than or equal to {@code columnCount}
     * @throws IllegalArgumentException if {@code column} is {@code null} or if {@code column.length} does not equal {@code rowCount}
     * @throws ArrayStoreException if any element of {@code column} is not assignable to the corresponding row's runtime storage component type.
     *         If this is thrown, the matrix may be left partially modified: writes performed before the offending element are not rolled back.
     */
    public void setColumn(final int columnIndex, final T[] column) throws IndexOutOfBoundsException, IllegalArgumentException, ArrayStoreException {
        checkColumnIndex(columnIndex);
        N.checkArgNotNull(column, cs.column);
        N.checkArgument(column.length == rowCount, MSG_COLUMN_LENGTH_MISMATCH, rowCount, column.length);

        if (rowCount == columnCount) {
            // column can alias a backing row only on a square matrix, and only column[columnIndex] can be
            // overwritten before step i = columnIndex reads it; saving that single cell avoids an O(rowCount) scan and copy.
            final T saved = column[columnIndex];

            for (int i = 0; i < rowCount; i++) {
                a[i][columnIndex] = i == columnIndex ? saved : column[i];
            }
        } else {
            for (int i = 0; i < rowCount; i++) {
                a[i][columnIndex] = column[i];
            }
        }
    }

    /**
     * Updates all elements in the specified row by applying the given operator.
     * The operator is applied to each element in the row, and the result
     * replaces the original value. The matrix is modified in-place.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"a", "b"}, {"c", "d"}});
     * matrix.updateRow(0, String::toUpperCase);
     * matrix.rowCopy(0);                            // returns ["A", "B"]
     *
     * Matrix<Integer> numMatrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * numMatrix.updateRow(0, x -> x * 2);
     * numMatrix.rowCopy(0);                         // returns [2, 4]
     *
     * matrix.updateRow(5, String::toUpperCase);     // throws IndexOutOfBoundsException
     * matrix.updateRow(0, null);                    // throws IllegalArgumentException (null operator)
     * }</pre>
     *
     * @param <E> the type of exception that might be thrown by the operator
     * @param rowIndex the row index to update (0-based)
     * @param operator the operator to apply to each element (must not be {@code null})
     * @throws IndexOutOfBoundsException if {@code rowIndex} is negative or greater than or equal to {@code rowCount}
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while processing an element of the specified row. If this is thrown, the matrix may be left partially
     *         modified: writes performed before the failing element are not rolled back.
     * @throws ArrayStoreException if the operator returns a value that is not assignable to the row's runtime storage component type. If this is
     *         thrown, the matrix may be left partially modified: writes performed before the offending element are not rolled back.
     */
    public <E extends Exception> void updateRow(final int rowIndex, final Throwables.UnaryOperator<T, E> operator)
            throws IndexOutOfBoundsException, IllegalArgumentException, E, ArrayStoreException {
        checkRowIndex(rowIndex);
        N.checkArgNotNull(operator, cs.operator);

        final T[] row = a[rowIndex];

        for (int i = 0, len = row.length; i < len; i++) {
            row[i] = operator.apply(row[i]);
        }
    }

    /**
     * Updates all elements in the specified column by applying the given operator.
     * The operator is applied to each element in the column, and the result
     * replaces the original value. The matrix is modified in-place.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"a", "b"}, {"c", "d"}});
     * matrix.updateColumn(1, s -> s + "_suffix");
     * matrix.columnCopy(1);                         // returns ["b_suffix", "d_suffix"]
     *
     * Matrix<Integer> numMatrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * numMatrix.updateColumn(0, n -> n * n);
     * numMatrix.columnCopy(0);                      // returns [1, 9]
     *
     * matrix.updateColumn(5, s -> s);               // throws IndexOutOfBoundsException
     * matrix.updateColumn(0, null);                 // throws IllegalArgumentException (null operator)
     * }</pre>
     *
     * @param <E> the type of exception that might be thrown by the operator
     * @param columnIndex the column index to update (0-based)
     * @param operator the operator to apply to each element (must not be {@code null})
     * @throws IndexOutOfBoundsException if {@code columnIndex} is negative or greater than or equal to {@code columnCount}
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while processing an element of the specified column. If this is thrown, the matrix may be left partially
     *         modified: writes performed before the failing element are not rolled back.
     * @throws ArrayStoreException if the operator returns a value that is not assignable to the corresponding row's runtime storage component
     *         type. If this is thrown, the matrix may be left partially modified: writes performed before the offending element are not rolled
     *         back.
     */
    public <E extends Exception> void updateColumn(final int columnIndex, final Throwables.UnaryOperator<T, E> operator)
            throws IndexOutOfBoundsException, IllegalArgumentException, E, ArrayStoreException {
        checkColumnIndex(columnIndex);
        N.checkArgNotNull(operator, cs.operator);

        for (final T[] row : a) {
            row[columnIndex] = operator.apply(row[columnIndex]);
        }
    }

    /**
     * Returns a defensive (shallow) copy of the main diagonal elements (upper-left to lower-right).
     * A rectangular matrix contributes {@code min(rowCount, columnCount)} elements.
     * The returned array is new, so replacing its slots does not affect this matrix; element
     * references themselves are shared with the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * m.mainDiagonalCopy();   // returns [1, 5, 9]
     *
     * Matrix<Integer> single = Matrix.wrap(Integer.class, new Integer[][] {{42}});
     * single.mainDiagonalCopy();   // returns [42]
     *
     * Matrix<Integer> rectangular = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.mainDiagonalCopy();   // returns [1, 5]
     * }</pre>
     *
     * @return a new array containing the diagonal elements from top-left to bottom-right, including a fresh empty array when either dimension is zero
     */
    @Override
    public T[] mainDiagonalCopy() {
        final int len = diagonalLength();
        final T[] res = newIndependentRow(elementType, len);

        for (int i = 0; i < len; i++) {
            res[i] = a[i][i]; // NOSONAR
        }

        return res;
    }

    /**
     * Sets the elements on the main diagonal (upper-left to lower-right). The diagonal array must
     * have exactly {@code min(rowCount, columnCount)} elements.
     *
     * <p>This method sets the main diagonal elements at positions (0,0), (1,1), (2,2), etc.</p>
     *
     * <p>The supplied array may be one of this matrix's live backing rows (for example a value returned
     * by {@link #rowView(int)}); the values read are still the ones in place when this method was called.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * m.setMainDiagonal(new Integer[] {10, 20, 30});
     * m.mainDiagonalCopy();   // returns [10, 20, 30]
     * m.get(0, 1);            // returns 2 (off-diagonal unchanged)
     *
     * Matrix<Integer> rectangular = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.setMainDiagonal(new Integer[] {7, 8}); // supported
     * m.setMainDiagonal(new Integer[] {1, 2});            // throws IllegalArgumentException (wrong length)
     * }</pre>
     *
     * @param mainDiagonal the new values; length must equal {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null} or its length differs from {@code Math.min(rowCount,
     *         columnCount)}
     * @throws ArrayStoreException if any element is not assignable to the row's runtime storage component type. If this is thrown, the matrix
     *         may be left partially modified: writes performed before the offending element are not rolled back.
     */
    @Override
    public void setMainDiagonal(final T[] mainDiagonal) throws IllegalArgumentException, ArrayStoreException {
        N.checkArgNotNull(mainDiagonal, cs.mainDiagonal);
        final int len = diagonalLength();
        N.checkArgument(N.len(mainDiagonal) == len, MSG_DIAGONAL_LENGTH_MISMATCH, len, N.len(mainDiagonal));

        for (int i = 0; i < len; i++) {
            a[i][i] = mainDiagonal[i];
        }
    }

    /**
     * Updates the {@code min(rowCount, columnCount)} main-diagonal elements by applying the given operator.
     * Each diagonal element is replaced by the result of the operator.
     * The matrix is modified in-place.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.updateMainDiagonal(x -> x * 2);
     * matrix.mainDiagonalCopy();   // returns [2, 10, 18]
     *
     * matrix.updateMainDiagonal(x -> 0);
     * matrix.mainDiagonalCopy();   // returns [0, 0, 0]
     *
     * Matrix<Integer> rectangular = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.updateMainDiagonal(x -> x + 1); // updates 1 and 5
     * matrix.updateMainDiagonal(null);        // throws IllegalArgumentException (null operator)
     * }</pre>
     *
     * @param <E> the type of exception that might be thrown by the operator
     * @param operator the operator to apply to each diagonal element (must not be {@code null})
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while processing a main-diagonal element. If this is thrown, the matrix may be left partially modified:
     *         writes performed before the failing element are not rolled back.
     * @throws ArrayStoreException if the operator returns a value that is not assignable to the corresponding row's runtime storage component
     *         type. If this is thrown, the matrix may be left partially modified: writes performed before the offending element are not rolled
     *         back.
     */
    public <E extends Exception> void updateMainDiagonal(final Throwables.UnaryOperator<T, E> operator)
            throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(operator, cs.operator);

        final int len = diagonalLength();

        for (int i = 0; i < len; i++) {
            final T updated = operator.apply(a[i][i]);
            a[i][i] = updated;
        }
    }

    /**
     * Returns a defensive (shallow) copy of the anti-diagonal elements (upper-right to lower-left).
     * A rectangular matrix contributes {@code min(rowCount, columnCount)} elements.
     * The first element is from the top-right corner; subsequent elements move one row down and
     * one column left until either edge is reached.
     * The returned array is new, so replacing its slots does not affect this matrix; element
     * references themselves are shared with the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * m.antiDiagonalCopy();   // returns [3, 5, 7]
     *
     * Matrix<Integer> single = Matrix.wrap(Integer.class, new Integer[][] {{42}});
     * single.antiDiagonalCopy();   // returns [42]
     *
     * Matrix<Integer> rectangular = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.antiDiagonalCopy();   // returns [3, 5]
     * }</pre>
     *
     * @return a new array containing the anti-diagonal elements from top-right to bottom-left, including a fresh empty array when either dimension is zero
     */
    @Override
    public T[] antiDiagonalCopy() {
        final int len = diagonalLength();
        final T[] res = newIndependentRow(elementType, len);

        for (int i = 0; i < len; i++) {
            res[i] = a[i][columnCount - i - 1];
        }

        return res;
    }

    /**
     * Sets the elements on the anti-diagonal (upper-right to lower-left). The diagonal array must
     * have exactly {@code min(rowCount, columnCount)} elements.
     *
     * <p>This method sets the anti-diagonal (secondary diagonal) elements from
     * the top-right corner down and left, at positions {@code (0, columnCount - 1)},
     * {@code (1, columnCount - 2)}, and so on until either edge is reached.</p>
     *
     * <p>The supplied array may be one of this matrix's live backing rows (for example a value returned
     * by {@link #rowView(int)}); the values read are still the ones in place when this method was called.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> m = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * m.setAntiDiagonal(new Integer[] {10, 20, 30});
     * m.antiDiagonalCopy();   // returns [10, 20, 30]
     * m.get(0, 2);            // returns 10
     * m.get(2, 0);            // returns 30
     *
     * Matrix<Integer> rectangular = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.setAntiDiagonal(new Integer[] {7, 8}); // supported
     * m.setAntiDiagonal(new Integer[] {1, 2});            // throws IllegalArgumentException (wrong length)
     * }</pre>
     *
     * @param antiDiagonal the new values; length must equal {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null} or its length differs from {@code Math.min(rowCount,
     *         columnCount)}
     * @throws ArrayStoreException if any element is not assignable to the row's runtime storage component type. If this is thrown, the matrix
     *         may be left partially modified: writes performed before the offending element are not rolled back.
     */
    @Override
    public void setAntiDiagonal(final T[] antiDiagonal) throws IllegalArgumentException, ArrayStoreException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);
        final int len = diagonalLength();
        N.checkArgument(N.len(antiDiagonal) == len, MSG_DIAGONAL_LENGTH_MISMATCH, len, N.len(antiDiagonal));
        final T[] values = snapshotIfBackingRow(antiDiagonal, len);

        for (int i = 0; i < len; i++) {
            a[i][columnCount - i - 1] = values[i];
        }
    }

    /**
     * Updates the {@code min(rowCount, columnCount)} anti-diagonal elements by applying the given operator.
     * Each anti-diagonal element is replaced by the result of the operator.
     * The matrix is modified in-place.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.updateAntiDiagonal(x -> -x);
     * matrix.antiDiagonalCopy();   // returns [-3, -5, -7]
     *
     * Matrix<String> strMatrix = Matrix.wrap(String.class, new String[][] {{"A", "B"}, {"C", "D"}});
     * strMatrix.updateAntiDiagonal(String::toLowerCase);
     * strMatrix.antiDiagonalCopy();   // returns ["b", "c"]
     *
     * Matrix<Integer> rectangular = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.updateAntiDiagonal(x -> x + 1); // updates 3 and 5
     * matrix.updateAntiDiagonal(null);        // throws IllegalArgumentException (null operator)
     * }</pre>
     *
     * @param <E> the type of exception that might be thrown by the operator
     * @param operator the operator to apply to each anti-diagonal element (must not be {@code null})
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while processing an anti-diagonal element. If this is thrown, the matrix may be left partially modified:
     *         writes performed before the failing element are not rolled back.
     * @throws ArrayStoreException if the operator returns a value that is not assignable to the corresponding row's runtime storage component
     *         type. If this is thrown, the matrix may be left partially modified: writes performed before the offending element are not rolled
     *         back.
     */
    public <E extends Exception> void updateAntiDiagonal(final Throwables.UnaryOperator<T, E> operator)
            throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(operator, cs.operator);

        final int len = diagonalLength();

        for (int i = 0; i < len; i++) {
            final T updated = operator.apply(a[i][columnCount - i - 1]);
            a[i][columnCount - i - 1] = updated;
        }
    }

    /**
     * Updates all elements in the matrix by applying the given operator.
     * Each element is replaced by the result of applying the operator.
     * The matrix is modified in-place.
     *
     * <p>The operation may be performed in parallel for large matrices. If parallelized, the supplied
     * function must be thread-safe. When this operation is not parallelized, elements are processed in
     * row-major order; when it is parallelized, the encounter order is unspecified. On successful completion,
     * every logical cell is visited exactly once. If the operator throws, some cells may not be visited and
     * earlier writes are not rolled back.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> strMatrix = Matrix.wrap(String.class, new String[][] {{"a", "b"}, {"c", "d"}});
     * strMatrix.updateAll(s -> s.toUpperCase());
     * strMatrix.get(0, 0);   // returns "A"
     * strMatrix.get(1, 1);   // returns "D"
     *
     * Matrix<Integer> numMatrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * numMatrix.updateAll(x -> x * x);
     * numMatrix.get(0, 0);   // returns 1
     * numMatrix.get(1, 1);   // returns 16
     *
     * numMatrix.updateAll((Throwables.UnaryOperator<Integer, RuntimeException>) null);   // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception that might be thrown by the operator
     * @param operator the operator to apply to each element (must not be {@code null})
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while processing a visited cell
     * @throws ArrayStoreException if the operator returns a value that is not assignable to the corresponding row's runtime storage component
     *         type. If this is thrown, the matrix may be left partially modified: writes performed before the offending element are not rolled
     *         back, and when the operation is parallelized it is unspecified which elements were written.
     */
    public <E extends Exception> void updateAll(final Throwables.UnaryOperator<T, E> operator) throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(operator, cs.operator);

        if (isEmpty()) {
            return;
        }

        final T[][] rows = a;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] currentRow = rows[i];

                    for (int j = fromCol; j < toCol; j++) {
                        currentRow[j] = operator.apply(currentRow[j]);
                    }
                }
            });
        } else {
            for (final T[] currentRow : rows) {
                for (int j = 0, cols = currentRow.length; j < cols; j++) {
                    currentRow[j] = operator.apply(currentRow[j]);
                }
            }
        }
    }

    /**
     * Updates all elements in the matrix based on their position.
     * The mapper receives the row and column indices (both 0-based) and returns the new value.
     * This is useful for position-dependent transformations. The matrix is modified in-place.
     *
     * <p>The operation may be performed in parallel for large matrices. If parallelized, the supplied
     * function must be thread-safe. When this operation is not parallelized, elements are processed in
     * row-major order; when it is parallelized, the encounter order is unspecified. On successful completion,
     * every logical coordinate is visited exactly once. If the function throws, some coordinates may not be
     * visited and earlier writes are not rolled back.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"a", "b"}, {"c", "d"}});
     * // Create a checkerboard pattern
     * matrix.updateAll((i, j) -> (i + j) % 2 == 0 ? "black" : "white");
     * matrix.get(0, 0);   // returns "black"
     * matrix.get(0, 1);   // returns "white"
     *
     * Matrix<Integer> numMatrix = Matrix.wrap(Integer.class, new Integer[][] {{0, 0}, {0, 0}});
     * numMatrix.updateAll((i, j) -> i * 10 + j);
     * numMatrix.get(1, 0);   // returns 10
     * numMatrix.get(1, 1);   // returns 11
     *
     * numMatrix.updateAll((Throwables.IntBiFunction<Integer, RuntimeException>) null);   // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception that might be thrown by the mapper
     * @param mapper the function that takes row and column indices and returns the new value (must not be {@code null})
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while processing a visited cell
     * @throws ArrayStoreException if the mapper returns a value that is not assignable to the corresponding row's runtime storage component
     *         type. If this is thrown, the matrix may be left partially modified: writes performed before the offending element are not rolled
     *         back, and when the operation is parallelized it is unspecified which elements were written.
     */
    public <E extends Exception> void updateAll(final Throwables.IntBiFunction<? extends T, E> mapper) throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return;
        }

        final T[][] rows = a;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] currentRow = rows[i];

                    for (int j = fromCol; j < toCol; j++) {
                        currentRow[j] = mapper.apply(i, j);
                    }
                }
            });
        } else {
            for (int i = 0, rowLen = rows.length; i < rowLen; i++) {
                final T[] currentRow = rows[i];

                for (int j = 0, cols = currentRow.length; j < cols; j++) {
                    currentRow[j] = mapper.apply(i, j);
                }
            }
        }
    }

    /**
     * Replaces all elements that match the predicate with the new value.
     * The predicate is tested against each element's value, not its position.
     * The matrix is modified in-place.
     *
     * <p>The operation may be performed in parallel for large matrices. If parallelized, the supplied
     * function must be thread-safe. When this operation is not parallelized, elements are processed in
     * row-major order; when it is parallelized, the encounter order is unspecified. On successful completion,
     * the predicate is evaluated once per logical cell. If the predicate throws, some cells may not be tested
     * and earlier replacements are not rolled back.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"a", "", null}, {"b", "c", ""}});
     * matrix.replaceIf(x -> x == null, "");     // replace all null values with empty string
     * matrix.get(0, 2);                         // returns "" (was null)
     * matrix.replaceIf(String::isEmpty, "N/A"); // replace empty strings with placeholder
     * matrix.get(0, 1);                         // returns "N/A"
     *
     * Matrix<Integer> numMatrix = Matrix.wrap(Integer.class, new Integer[][] {{-1, 2}, {3, -4}});
     * numMatrix.replaceIf(x -> x < 0, 0);      // replace negative numbers with zero
     * numMatrix.get(0, 0);                     // returns 0 (was -1)
     * numMatrix.get(0, 1);                     // returns 2 (unchanged)
     *
     * numMatrix.replaceIf((Throwables.Predicate<Integer, RuntimeException>) null, 0);   // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception that might be thrown by the predicate
     * @param predicate the condition to test each element (must not be {@code null})
     * @param newValue the value to use as replacement (may be {@code null})
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while processing a visited cell
     * @throws ArrayStoreException if the predicate selects a cell and {@code newValue} is non-{@code null} and not assignable to that row's
     *         runtime storage component type. If this is thrown, the matrix may be left partially modified: writes performed before the
     *         offending element are not rolled back, and when the operation is parallelized it is unspecified which elements were written.
     */
    public <E extends Exception> void replaceIf(final Throwables.Predicate<? super T, E> predicate, final T newValue)
            throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        final T[][] rows = a;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] currentRow = rows[i];

                    for (int j = fromCol; j < toCol; j++) {
                        if (predicate.test(currentRow[j])) {
                            currentRow[j] = newValue;
                        }
                    }
                }
            });
        } else {
            for (final T[] currentRow : rows) {
                for (int j = 0, cols = currentRow.length; j < cols; j++) {
                    if (predicate.test(currentRow[j])) {
                        currentRow[j] = newValue;
                    }
                }
            }
        }
    }

    /**
     * Replaces elements based on their position using a predicate.
     * The predicate receives row and column indices (both 0-based), not the element value.
     * This is useful for position-based replacements. The matrix is modified in-place.
     *
     * <p>The operation may be performed in parallel for large matrices. If parallelized, the supplied
     * function must be thread-safe. When this operation is not parallelized, elements are processed in
     * row-major order; when it is parallelized, the encounter order is unspecified. On successful completion,
     * every logical coordinate is tested exactly once. If the predicate throws, some coordinates may not be
     * tested and earlier replacements are not rolled back.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.replaceIf((i, j) -> i == j, 0);   // replace diagonal elements with zero
     * matrix.mainDiagonalCopy();               // returns [0, 0, 0]
     *
     * matrix.replaceIf((i, j) -> i < j, null); // replace upper triangle with null
     * matrix.get(0, 1);                        // returns null
     * matrix.get(1, 0);                        // returns 4 (lower triangle unchanged)
     *
     * matrix.replaceIf((Throwables.IntBiPredicate<RuntimeException>) null, 0);   // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception that might be thrown by the predicate
     * @param predicate the condition based on position (must not be {@code null})
     * @param newValue the value to use as replacement (may be {@code null})
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while processing a visited cell
     * @throws ArrayStoreException if the predicate selects a cell and {@code newValue} is non-{@code null} and not assignable to that row's
     *         runtime storage component type. If this is thrown, the matrix may be left partially modified: writes performed before the
     *         offending element are not rolled back, and when the operation is parallelized it is unspecified which elements were written.
     */
    public <E extends Exception> void replaceIf(final Throwables.IntBiPredicate<E> predicate, final T newValue)
            throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        final T[][] rows = a;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] currentRow = rows[i];

                    for (int j = fromCol; j < toCol; j++) {
                        if (predicate.test(i, j)) {
                            currentRow[j] = newValue;
                        }
                    }
                }
            });
        } else {
            for (int i = 0, rowLen = rows.length; i < rowLen; i++) {
                final T[] currentRow = rows[i];

                for (int j = 0, cols = currentRow.length; j < cols; j++) {
                    if (predicate.test(i, j)) {
                        currentRow[j] = newValue;
                    }
                }
            }
        }
    }

    /**
     * Creates a new matrix by applying a transformation function to each element.
     * The result matrix has the same element type as the original.
     * This is a convenience method that uses the same element type for input and output.
     * The operation may be performed in parallel for large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     *
     * <p><b>&#9888;&#65039; Runtime element type:</b> because the result reuses this matrix's runtime element type, an {@link ArrayStoreException}
     * is thrown if {@code mapper} returns a value that is not assignable to that type. Use
     * {@link #map(Throwables.Function, Class)} with an explicit target type to map to a wider or different type.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> strMatrix = Matrix.wrap(String.class, new String[][] {{"a", "b"}, {"c", "d"}});
     * Matrix<String> upper = strMatrix.map(String::toUpperCase);
     * upper.get(0, 0);   // returns "A"
     * upper.get(1, 1);   // returns "D"
     *
     * Matrix<Integer> numMatrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * Matrix<Integer> doubled = numMatrix.map(x -> x * 2);
     * doubled.get(0, 0);   // returns 2
     * doubled.get(1, 1);   // returns 8
     *
     * numMatrix.map((Throwables.UnaryOperator<Integer, RuntimeException>) null);   // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception that might be thrown
     * @param mapper the transformation function (must not be {@code null})
     * @return a new matrix with transformed elements
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while processing a visited cell
     * @throws ArrayStoreException if {@code mapper} returns a value that is not assignable to this matrix's runtime element type
     */
    public <E extends Exception> Matrix<T> map(final Throwables.UnaryOperator<T, E> mapper) throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(mapper, cs.mapper);

        return mapInternal(mapper, elementType);
    }

    /**
     * Creates a new matrix by applying a transformation function to each element.
     * The result matrix can have a different element type than the original.
     * The target element type must be explicitly specified.
     * The operation may be performed in parallel for large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> numMatrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * // Convert Integer matrix to String matrix
     * Matrix<String> strings = numMatrix.map(Object::toString, String.class);
     * strings.get(0, 0);   // returns "1"
     *
     * Matrix<String> strMatrix = Matrix.wrap(String.class, new String[][] {{"1.5", "2.5"}, {"3.5", "4.5"}});
     * // Convert String matrix to Double matrix
     * Matrix<Double> doubles = strMatrix.map(Double::parseDouble, Double.class);
     * doubles.get(0, 0);   // returns 1.5
     *
     * Matrix<Boolean> booleans = numMatrix.map(x -> x != null && x > 0, Boolean.class);
     * booleans.get(0, 0);  // returns true
     *
     * numMatrix.map(Object::toString, null);   // throws IllegalArgumentException (null target type)
     * }</pre>
     *
     * @param <R> the type of elements in the result matrix
     * @param <E> the type of exception that might be thrown
     * @param mapper the transformation function (must not be {@code null})
     * @param targetElementType the class of the result element type (must not be {@code null}); primitive scalar classes are normalized to their
     *        wrapper classes
     * @return a new matrix with transformed elements
     * @throws IllegalArgumentException if {@code mapper} is {@code null}, if {@code targetElementType} is {@code null} or {@code void.class}, or
     *         if adding two array dimensions to {@code targetElementType} would exceed the JVM limit of 255
     * @throws E if {@code mapper} throws while processing a visited cell
     * @throws ArrayStoreException if the {@code mapper} result for a visited cell is not assignable to {@code targetElementType} after primitive
     *         scalar normalization
     */
    public <R, E extends Exception> Matrix<R> map(final Throwables.Function<? super T, ? extends R, E> mapper, final Class<R> targetElementType)
            throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(mapper, cs.mapper);
        N.checkArgNotNull(targetElementType, cs.targetElementType);

        return mapInternal(mapper, normalizeElementType(targetElementType));
    }

    /**
     * Maps all elements into a new matrix whose element type has already been validated and normalized.
     *
     * @param <R> the type of elements in the result matrix
     * @param <E> the type of exception that might be thrown
     * @param mapper the non-null transformation function
     * @param resultElementType the validated, normalized result element type
     * @return a new matrix with transformed elements
     * @throws IllegalArgumentException if adding two array dimensions to {@code resultElementType} would exceed the JVM limit of 255
     * @throws E if {@code mapper} throws while processing a visited cell
     * @throws ArrayStoreException if the {@code mapper} result is not assignable to {@code resultElementType}
     */
    private <R, E extends Exception> Matrix<R> mapInternal(final Throwables.Function<? super T, ? extends R, E> mapper, final Class<R> resultElementType)
            throws IllegalArgumentException, E, ArrayStoreException {
        final R[][] result = Matrices.newMatrixArray(rowCount, columnCount, resultElementType);

        if (isEmpty()) {
            return newResult(result, null, columnCount);
        }

        final T[][] rows = a;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final R[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.apply(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0, rowLen = rows.length; i < rowLen; i++) {
                final T[] row = rows[i];
                final R[] resultRow = result[i];

                for (int j = 0, cols = row.length; j < cols; j++) {
                    resultRow[j] = mapper.apply(row[j]);
                }
            }
        }

        return newResult(result, null, columnCount);
    }

    /**
     * Creates a {@link BooleanMatrix} by applying a boolean-valued function to each element.
     * This is useful for creating masks or performing element-wise comparisons.
     * The operation may be performed in parallel for large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"a", null}, {null, "b"}});
     * BooleanMatrix nullMask = matrix.mapToBoolean(x -> x == null);
     * nullMask.get(0, 0);   // returns false
     * nullMask.get(0, 1);   // returns true
     *
     * Matrix<Integer> numMatrix = Matrix.wrap(Integer.class, new Integer[][] {{1, -2}, {3, -4}});
     * BooleanMatrix positive = numMatrix.mapToBoolean(x -> x > 0);
     * positive.get(0, 0);   // returns true
     * positive.get(0, 1);   // returns false
     *
     * numMatrix.mapToBoolean(null);   // throws IllegalArgumentException (null mapper)
     * }</pre>
     *
     * @param <E> the type of exception that might be thrown
     * @param mapper the function that returns a boolean for each element (must not be {@code null})
     * @return a new {@link BooleanMatrix} with the same dimensions as this matrix (for a {@code 0 x 0} matrix, the shared
     *         {@link BooleanMatrix#empty()} instance)
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while processing a visited cell
     */
    public <E extends Exception> BooleanMatrix mapToBoolean(final Throwables.ToBooleanFunction<? super T, E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (rowCount == 0 && columnCount == 0) {
            return BooleanMatrix.empty();
        }

        final boolean[][] result = new boolean[rowCount][columnCount];

        if (isEmpty()) {
            return BooleanMatrix.wrapResult(result, columnCount);
        }

        final T[][] rows = a;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final boolean[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsBoolean(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0, rowLen = rows.length; i < rowLen; i++) {
                final T[] row = rows[i];
                final boolean[] resultRow = result[i];

                for (int j = 0, cols = row.length; j < cols; j++) {
                    resultRow[j] = mapper.applyAsBoolean(row[j]);
                }
            }
        }

        return BooleanMatrix.wrapResult(result, columnCount);
    }

    /**
     * Creates a byte matrix by applying a byte-valued function to each element.
     * Any narrowing conversion behavior depends on the mapper implementation.
     * The operation may be performed in parallel for large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * ByteMatrix bytes = matrix.mapToByte(x -> x.byteValue());
     * bytes.get(0, 0);   // returns (byte) 1
     *
     * Matrix<String> strMatrix = Matrix.wrap(String.class, new String[][] {{"A", "B"}, {"C", "D"}});
     * ByteMatrix firstChars = strMatrix.mapToByte(s -> (byte) s.charAt(0));
     * firstChars.get(0, 0);   // returns (byte) 'A' (65)
     *
     * matrix.mapToByte(null);   // throws IllegalArgumentException (null mapper)
     * }</pre>
     *
     * @param <E> the type of exception that might be thrown
     * @param mapper the function that returns a byte for each element (must not be {@code null})
     * @return a new {@link ByteMatrix} with the same dimensions as this matrix (for a {@code 0 x 0} matrix, the shared
     *         {@link ByteMatrix#empty()} instance)
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while processing a visited cell
     */
    public <E extends Exception> ByteMatrix mapToByte(final Throwables.ToByteFunction<? super T, E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (rowCount == 0 && columnCount == 0) {
            return ByteMatrix.empty();
        }

        final byte[][] result = new byte[rowCount][columnCount];

        if (isEmpty()) {
            return ByteMatrix.wrapResult(result, columnCount);
        }

        final T[][] rows = a;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final byte[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsByte(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0, rowLen = rows.length; i < rowLen; i++) {
                final T[] row = rows[i];
                final byte[] resultRow = result[i];

                for (int j = 0, cols = row.length; j < cols; j++) {
                    resultRow[j] = mapper.applyAsByte(row[j]);
                }
            }
        }

        return ByteMatrix.wrapResult(result, columnCount);
    }

    /**
     * Creates a char matrix by applying a char-valued function to each element.
     * This is useful for character-based transformations.
     * The operation may be performed in parallel for large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> strMatrix = Matrix.wrap(String.class, new String[][] {{"abc", "def"}, {"ghi", "jkl"}});
     * CharMatrix firstChars = strMatrix.mapToChar(s -> s.charAt(0));
     * firstChars.get(0, 0);   // returns 'a'
     * firstChars.get(1, 1);   // returns 'j'
     *
     * Matrix<Integer> scores = Matrix.wrap(Integer.class, new Integer[][] {{95, 85}, {78, 92}});
     * CharMatrix grades = scores.mapToChar(score -> score >= 90 ? 'A' : score >= 80 ? 'B' : 'C');
     * grades.get(0, 0);   // returns 'A'
     * grades.get(1, 0);   // returns 'C'
     *
     * scores.mapToChar(null);   // throws IllegalArgumentException (null mapper)
     * }</pre>
     *
     * @param <E> the type of exception that might be thrown
     * @param mapper the function that returns a char for each element (must not be {@code null})
     * @return a new {@link CharMatrix} with the same dimensions as this matrix (for a {@code 0 x 0} matrix, the shared
     *         {@link CharMatrix#empty()} instance)
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while processing a visited cell
     */
    public <E extends Exception> CharMatrix mapToChar(final Throwables.ToCharFunction<? super T, E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (rowCount == 0 && columnCount == 0) {
            return CharMatrix.empty();
        }

        final char[][] result = new char[rowCount][columnCount];

        if (isEmpty()) {
            return CharMatrix.wrapResult(result, columnCount);
        }

        final T[][] rows = a;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Character.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final char[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsChar(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0, rowLen = rows.length; i < rowLen; i++) {
                final T[] row = rows[i];
                final char[] resultRow = result[i];

                for (int j = 0, cols = row.length; j < cols; j++) {
                    resultRow[j] = mapper.applyAsChar(row[j]);
                }
            }
        }

        return CharMatrix.wrapResult(result, columnCount);
    }

    /**
     * Creates a short matrix by applying a short-valued function to each element.
     * Any narrowing conversion behavior depends on the mapper implementation.
     * The operation may be performed in parallel for large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * ShortMatrix shorts = matrix.mapToShort(x -> x.shortValue());
     * shorts.get(0, 0);   // returns (short) 1
     * shorts.get(1, 1);   // returns (short) 4
     *
     * // Calculate hash codes as shorts
     * ShortMatrix hashes = matrix.mapToShort(x -> (short) x.hashCode());
     *
     * matrix.mapToShort(null);   // throws IllegalArgumentException (null mapper)
     * }</pre>
     *
     * @param <E> the type of exception that might be thrown
     * @param mapper the function that returns a short for each element (must not be {@code null})
     * @return a new {@link ShortMatrix} with the same dimensions as this matrix (for a {@code 0 x 0} matrix, the shared
     *         {@link ShortMatrix#empty()} instance)
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while processing a visited cell
     */
    public <E extends Exception> ShortMatrix mapToShort(final Throwables.ToShortFunction<? super T, E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (rowCount == 0 && columnCount == 0) {
            return ShortMatrix.empty();
        }

        final short[][] result = new short[rowCount][columnCount];

        if (isEmpty()) {
            return ShortMatrix.wrapResult(result, columnCount);
        }

        final T[][] rows = a;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Short.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final short[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsShort(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0, rowLen = rows.length; i < rowLen; i++) {
                final T[] row = rows[i];
                final short[] resultRow = result[i];

                for (int j = 0, cols = row.length; j < cols; j++) {
                    resultRow[j] = mapper.applyAsShort(row[j]);
                }
            }
        }

        return ShortMatrix.wrapResult(result, columnCount);
    }

    /**
     * Creates an int matrix by applying an int-valued function to each element.
     * This is one of the most commonly used primitive type conversions.
     * The operation may be performed in parallel for large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> strMatrix = Matrix.wrap(String.class, new String[][] {{"abc", "de"}, {"f", "ghij"}});
     * IntMatrix lengths = strMatrix.mapToInt(String::length);
     * lengths.get(0, 0);   // returns 3
     * lengths.get(1, 1);   // returns 4
     *
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * IntMatrix ints = matrix.mapToInt(x -> x.intValue());
     * ints.get(0, 0);   // returns 1
     *
     * matrix.mapToInt(null);   // throws IllegalArgumentException (null mapper)
     * }</pre>
     *
     * @param <E> the type of exception that might be thrown
     * @param mapper the function that returns an int for each element (must not be {@code null})
     * @return a new {@link IntMatrix} with the same dimensions as this matrix (for a {@code 0 x 0} matrix, the shared
     *         {@link IntMatrix#empty()} instance)
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while processing a visited cell
     */
    public <E extends Exception> IntMatrix mapToInt(final Throwables.ToIntFunction<? super T, E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (rowCount == 0 && columnCount == 0) {
            return IntMatrix.empty();
        }

        final int[][] result = new int[rowCount][columnCount];

        if (isEmpty()) {
            return IntMatrix.wrapResult(result, columnCount);
        }

        final T[][] rows = a;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final int[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsInt(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0, rowLen = rows.length; i < rowLen; i++) {
                final T[] row = rows[i];
                final int[] resultRow = result[i];

                for (int j = 0, cols = row.length; j < cols; j++) {
                    resultRow[j] = mapper.applyAsInt(row[j]);
                }
            }
        }

        return IntMatrix.wrapResult(result, columnCount);
    }

    /**
     * Creates a long matrix by applying a long-valued function to each element.
     * Useful for operations that require 64-bit integer precision.
     * The operation may be performed in parallel for large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * LongMatrix longs = matrix.mapToLong(x -> x.longValue());
     * longs.get(0, 0);   // returns 1L
     *
     * // Calculate large values
     * LongMatrix big = matrix.mapToLong(x -> (long) x * 1_000_000_000L);
     * big.get(0, 0);   // returns 1_000_000_000L
     *
     * matrix.mapToLong(null);   // throws IllegalArgumentException (null mapper)
     * }</pre>
     *
     * @param <E> the type of exception that might be thrown
     * @param mapper the function that returns a long for each element (must not be {@code null})
     * @return a new {@link LongMatrix} with the same dimensions as this matrix (for a {@code 0 x 0} matrix, the shared
     *         {@link LongMatrix#empty()} instance)
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while processing a visited cell
     */
    public <E extends Exception> LongMatrix mapToLong(final Throwables.ToLongFunction<? super T, E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (rowCount == 0 && columnCount == 0) {
            return LongMatrix.empty();
        }

        final long[][] result = new long[rowCount][columnCount];

        if (isEmpty()) {
            return LongMatrix.wrapResult(result, columnCount);
        }

        final T[][] rows = a;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final long[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsLong(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0, rowLen = rows.length; i < rowLen; i++) {
                final T[] row = rows[i];
                final long[] resultRow = result[i];

                for (int j = 0, cols = row.length; j < cols; j++) {
                    resultRow[j] = mapper.applyAsLong(row[j]);
                }
            }
        }

        return LongMatrix.wrapResult(result, columnCount);
    }

    /**
     * Creates a float matrix by applying a float-valued function to each element.
     * Useful for single-precision floating-point operations.
     * The operation may be performed in parallel for large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * FloatMatrix floats = matrix.mapToFloat(x -> x.floatValue());
     * floats.get(0, 0);   // returns 1.0f
     *
     * // Calculate percentages
     * FloatMatrix percents = matrix.mapToFloat(x -> x / 100.0f);
     * percents.get(0, 0);   // returns 0.01f
     *
     * matrix.mapToFloat(null);   // throws IllegalArgumentException (null mapper)
     * }</pre>
     *
     * @param <E> the type of exception that might be thrown
     * @param mapper the function that returns a float for each element (must not be {@code null})
     * @return a new {@link FloatMatrix} with the same dimensions as this matrix (for a {@code 0 x 0} matrix, the shared
     *         {@link FloatMatrix#empty()} instance)
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while processing a visited cell
     */
    public <E extends Exception> FloatMatrix mapToFloat(final Throwables.ToFloatFunction<? super T, E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (rowCount == 0 && columnCount == 0) {
            return FloatMatrix.empty();
        }

        final float[][] result = new float[rowCount][columnCount];

        if (isEmpty()) {
            return FloatMatrix.wrapResult(result, columnCount);
        }

        final T[][] rows = a;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final float[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsFloat(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0, rowLen = rows.length; i < rowLen; i++) {
                final T[] row = rows[i];
                final float[] resultRow = result[i];

                for (int j = 0, cols = row.length; j < cols; j++) {
                    resultRow[j] = mapper.applyAsFloat(row[j]);
                }
            }
        }

        return FloatMatrix.wrapResult(result, columnCount);
    }

    /**
     * Creates a double matrix by applying a double-valued function to each element.
     * Useful for double-precision floating-point operations.
     * The operation may be performed in parallel for large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 4}, {9, 16}});
     * DoubleMatrix doubles = matrix.mapToDouble(x -> x.doubleValue());
     * doubles.get(0, 0);   // returns 1.0
     *
     * // Calculate square roots
     * DoubleMatrix results = matrix.mapToDouble(x -> Math.sqrt(x));
     * results.get(0, 1);   // returns 2.0
     * results.get(1, 1);   // returns 4.0
     *
     * matrix.mapToDouble(null);   // throws IllegalArgumentException (null mapper)
     * }</pre>
     *
     * @param <E> the type of exception that might be thrown
     * @param mapper the function that returns a double for each element (must not be {@code null})
     * @return a new {@link DoubleMatrix} with the same dimensions as this matrix (for a {@code 0 x 0} matrix, the shared
     *         {@link DoubleMatrix#empty()} instance)
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while processing a visited cell
     */
    public <E extends Exception> DoubleMatrix mapToDouble(final Throwables.ToDoubleFunction<? super T, E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (rowCount == 0 && columnCount == 0) {
            return DoubleMatrix.empty();
        }

        final double[][] result = new double[rowCount][columnCount];

        if (isEmpty()) {
            return DoubleMatrix.wrapResult(result, columnCount);
        }

        final T[][] rows = a;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final double[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsDouble(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0, rowLen = rows.length; i < rowLen; i++) {
                final T[] row = rows[i];
                final double[] resultRow = result[i];

                for (int j = 0, cols = row.length; j < cols; j++) {
                    resultRow[j] = mapper.applyAsDouble(row[j]);
                }
            }
        }

        return DoubleMatrix.wrapResult(result, columnCount);
    }

    /**
     * Fills all elements in the matrix with the specified value.
     * This replaces every element with the same value.
     *
     * <p>This method modifies the matrix in-place.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"a", "b"}, {"c", "d"}});
     * matrix.fill("");
     * matrix.get(0, 0);          // returns ""
     * matrix.fill("default");
     * matrix.get(1, 1);          // returns "default"
     * matrix.fill(null);
     * matrix.get(0, 0);          // returns null (null values are permitted)
     * }</pre>
     *
     * @param value the value to fill the matrix with (may be {@code null})
     * @throws ArrayStoreException if a cell is visited and {@code value} is non-{@code null} and not assignable to the corresponding row's
     *         runtime storage component type. If this is thrown, the matrix may be left partially modified: writes performed before the
     *         offending element are not rolled back.
     */
    public void fill(final T value) throws ArrayStoreException {
        if (columnCount == 0) {
            return;
        }

        for (int i = 0; i < rowCount; i++) {
            java.util.Arrays.fill(a[i], value);
        }
    }

    /**
     * Copies values into the matrix from another two-dimensional array.
     * Copies as much data as will fit, starting from the top-left corner (position 0,0).
     * If the source array is larger than this matrix, extra data is ignored.
     * If the source array is smaller than this matrix, the remaining cells are unchanged.
     * Source rows that are {@code null} are skipped (the corresponding destination row is left untouched).
     * Source rows may be this matrix's own backing rows (for example arrays returned by {@link #rowView(int)});
     * overlapping copies still read every source value as it was when this method was called.
     *
     * <p>This method modifies the matrix in-place.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"a", "b"}, {"c", "d"}});
     * matrix.copyFrom(new String[][] {{"A", "B"}, {"C", "D"}});   // copy from top-left
     * matrix.get(0, 0);                                       // returns "A"
     * matrix.get(1, 1);                                       // returns "D"
     *
     * Matrix<String> partial = Matrix.wrap(String.class, new String[][] {{"a", "b"}, {"c", "d"}});
     * partial.copyFrom(new String[][] {{"Z"}});   // smaller source: only (0,0) overwritten
     * partial.get(0, 0);                      // returns "Z"
     * partial.get(0, 1);                      // returns "b" (unchanged)
     *
     * matrix.copyFrom((String[][]) null);   // throws IllegalArgumentException
     * }</pre>
     *
     * @param source the source two-dimensional array to copy values from (must not be {@code null})
     * @throws IllegalArgumentException if {@code source} is {@code null}
     * @throws ArrayStoreException if any copied element of {@code source} is not assignable to the corresponding row's runtime storage component
     *         type. If this is thrown, the matrix may be left partially modified: writes performed before the offending element are not rolled
     *         back.
     * @see #copyFrom(int, int, Object[][])
     */
    public void copyFrom(final T[][] source) throws IllegalArgumentException, ArrayStoreException {
        copyFrom(0, 0, source);
    }

    /**
     * Copies values into the matrix from another two-dimensional array starting at the specified position.
     * Copies as much data as will fit from the starting position.
     * If the source data extends beyond the matrix bounds, it is truncated.
     * Source rows that are {@code null} are skipped, leaving the corresponding destination row unchanged.
     * Source rows may be this matrix's own backing rows (for example arrays returned by {@link #rowView(int)});
     * overlapping copies still read every source value as it was when this method was called.
     *
     * <p>This method modifies the matrix in-place.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"A", "B", "C"}, {"D", "E", "F"}, {"G", "H", "I"}});
     * matrix.copyFrom(1, 2, new String[][] {{"X", "Y"}, {"Z", "W"}});   // start at row 1, column 2 (truncated at edges)
     * matrix.get(1, 2);                                             // returns "X"
     * matrix.get(2, 2);                                             // returns "Z"
     * matrix.get(1, 1);                                             // returns "E" (unchanged)
     *
     * matrix.copyFrom(0, 0, (String[][]) null);            // throws IllegalArgumentException (null source)
     * matrix.copyFrom(5, 0, new String[][] {{"X"}});       // throws IndexOutOfBoundsException (destRowIndex out of range)
     * }</pre>
     *
     * @param destRowIndex the target row index (0-based, must be between 0 and rowCount inclusive)
     * @param destColumnIndex the target column index (0-based, must be between 0 and columnCount inclusive)
     * @param source the source two-dimensional array to copy values from (must not be {@code null})
     * @throws IndexOutOfBoundsException if {@code destRowIndex < 0} or {@code destRowIndex > rowCount}, or if {@code destColumnIndex < 0} or
     *         {@code destColumnIndex > columnCount}
     * @throws IllegalArgumentException if {@code source} is {@code null}
     * @throws ArrayStoreException if any copied element of {@code source} is not assignable to the corresponding row's runtime storage component
     *         type. If this is thrown, the matrix may be left partially modified: writes performed before the offending element are not rolled
     *         back.
     */
    public void copyFrom(final int destRowIndex, final int destColumnIndex, final T[][] source)
            throws IndexOutOfBoundsException, IllegalArgumentException, ArrayStoreException {
        if (destRowIndex < 0 || destRowIndex > rowCount) {
            throw new IndexOutOfBoundsException(formatMsg("destRowIndex({}) must be in [0, rowCount({})]", destRowIndex, rowCount));
        }
        if (destColumnIndex < 0 || destColumnIndex > columnCount) {
            throw new IndexOutOfBoundsException(formatMsg("destColumnIndex({}) must be in [0, columnCount({})]", destColumnIndex, columnCount));
        }
        N.checkArgNotNull(source, cs.source);

        if (destRowIndex == rowCount || destColumnIndex == columnCount || source.length == 0) {
            return;
        }

        final T[][] sourceSnapshot = snapshotRowsIfBackingRows(source, destRowIndex, destColumnIndex);

        for (int i = 0, minLen = N.min(rowCount - destRowIndex, sourceSnapshot.length); i < minLen; i++) {
            final T[] srcRow = sourceSnapshot[i];

            if (srcRow != null && srcRow.length > 0) {
                final int copyLen = N.min(srcRow.length, columnCount - destColumnIndex);
                System.arraycopy(srcRow, 0, a[i + destRowIndex], destColumnIndex, copyLen);
            }
        }
    }

    /**
     * Returns a structural copy of this matrix.
     * The returned matrix has independent row storage, so replacing elements in one matrix
     * does not affect the other. Element object references are copied, not cloned; mutable
     * element objects remain shared.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> original = Matrix.wrap(String.class, new String[][] {{"A", "B"}, {"C", "D"}});
     * Matrix<String> copy = original.copy();
     * copy.set(0, 0, "X");
     * original.get(0, 0);    // returns "A" (original unchanged)
     * copy.get(0, 0);        // returns "X"
     * copy.equals(original); // returns false (after the edit)
     * }</pre>
     *
     * @return a new matrix with independent row storage and the same element references
     */
    @Override
    public Matrix<T> copy() {
        if (isEmpty()) {
            return newResult(Matrices.newMatrixArray(rowCount, columnCount, elementType), elementType, columnCount);
        }

        final T[][] c = N.newArray(arrayType, rowCount);
        final Class<T[]> rowType = arrayType;

        for (int i = 0; i < rowCount; i++) {
            final T[] row = a[i];

            if (row.getClass() == rowType) {
                // clone() allocates a fresh independent row without reflective overhead.
                c[i] = row.clone();
            } else {
                final T[] dst = newIndependentRow(elementType, columnCount);
                System.arraycopy(row, 0, dst, 0, columnCount);
                c[i] = dst;
            }
        }

        return newResult(c, elementType, columnCount);
    }

    /**
     * Creates a structural copy of a row range from this matrix.
     * The returned matrix contains only the specified rows and has independent row storage.
     * Element object references are copied, not cloned; mutable element objects remain shared
     * with the original matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}, {5, 6}});
     * Matrix<Integer> subset = matrix.copyRows(1, 3);   // copies rows 1 and 2 (exclusive end)
     * subset.rowCount();                            // returns 2
     * subset.get(0, 0);                             // returns 3
     * subset.get(1, 1);                             // returns 6
     *
     * matrix.copyRows(1, 5);    // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * matrix.copyRows(2, 1);    // throws IndexOutOfBoundsException (fromRowIndex > toRowIndex)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @return a new Matrix containing the specified rows
     * @throws IndexOutOfBoundsException if {@code fromRowIndex} or {@code toRowIndex} is out of range ({@code fromRowIndex < 0 || toRowIndex >
     *         rowCount || fromRowIndex > toRowIndex})
     */
    @Override
    public Matrix<T> copyRows(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        final int resultRowCount = toRowIndex - fromRowIndex;

        if (resultRowCount == 0 || columnCount == 0) {
            return newResult(Matrices.newMatrixArray(resultRowCount, columnCount, elementType), elementType, columnCount);
        }

        final T[][] c = N.newArray(arrayType, resultRowCount);
        final Class<T[]> rowType = arrayType;

        for (int i = fromRowIndex; i < toRowIndex; i++) {
            final T[] row = a[i];

            if (row.getClass() == rowType) {
                c[i - fromRowIndex] = row.clone();
            } else {
                final T[] dst = newIndependentRow(elementType, columnCount);
                System.arraycopy(row, 0, dst, 0, columnCount);
                c[i - fromRowIndex] = dst;
            }
        }

        return newResult(c, elementType, columnCount);
    }

    /**
     * Creates a structural copy of a submatrix defined by row and column ranges.
     * The returned matrix has independent row storage. Element object references are copied,
     * not cloned; mutable element objects remain shared with the original matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * Matrix<Integer> submatrix = matrix.copyRegion(0, 2, 1, 3);   // rows 0-1, columns 1-2
     * submatrix.get(0, 0);                                   // returns 2
     * submatrix.get(0, 1);                                   // returns 3
     * submatrix.get(1, 1);                                   // returns 6
     *
     * matrix.copyRegion(0, 2, 1, 5);   // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * matrix.copyRegion(0, 5, 0, 2);   // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a new Matrix containing the specified submatrix
     * @throws IndexOutOfBoundsException if any range is invalid ({@code fromRowIndex < 0 || toRowIndex > rowCount || fromRowIndex > toRowIndex},
     *         or the analogous conditions for the column range)
     */
    @Override
    public Matrix<T> copyRegion(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex)
            throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        final int resultRowCount = toRowIndex - fromRowIndex;
        final int resultColumnCount = toColumnIndex - fromColumnIndex;

        if (resultRowCount == 0 || resultColumnCount == 0) {
            return newResult(Matrices.newMatrixArray(resultRowCount, resultColumnCount, elementType), elementType, resultColumnCount);
        }

        final T[][] c = N.newArray(arrayType, resultRowCount);
        final Class<T[]> rowType = arrayType;

        for (int i = fromRowIndex; i < toRowIndex; i++) {
            final T[] row = a[i];

            if (row.getClass() == rowType) {
                c[i - fromRowIndex] = java.util.Arrays.copyOfRange(row, fromColumnIndex, toColumnIndex);
            } else {
                c[i - fromRowIndex] = java.util.Arrays.copyOfRange(row, fromColumnIndex, toColumnIndex, rowType);
            }
        }

        return newResult(c, elementType, resultColumnCount);
    }

    /**
     * Returns a new matrix whose dimensions are exactly {@code newRowCount × newColumnCount},
     * anchored at the top-left corner of this matrix. New cells are filled with {@code null}.
     *
     * <ul>
     *   <li><b>If a dimension shrinks</b> — elements beyond the new boundary are discarded
     *       (excess rows removed from the bottom, excess columns removed from the right).</li>
     *   <li><b>If a dimension grows</b> — new cells are filled with {@code null}.</li>
     *   <li><b>Mixed case</b> — each dimension is treated independently, so it is valid
     *       to grow rows while truncating columns, or vice versa.</li>
     * </ul>
     *
     * <p>The original matrix is never modified; a new matrix is always returned.</p>
     *
     * <p><b>Comparison with {@link #pad(int, int, int, int)}:</b>
     * {@code resize} takes <em>absolute</em> target dimensions and may truncate existing content.
     * {@code pad} takes <em>relative</em> padding amounts per edge and <em>never truncates</em>.
     * Use {@code pad} when the entire original content must be preserved.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"a", "b", "c"}, {"d", "e", "f"}, {"g", "h", "i"}});
     *
     * // Grow: both dimensions larger — new cells filled with null
     * Matrix<String> grown = matrix.resize(4, 4);
     * grown.get(0, 0);   // returns "a"
     * grown.get(0, 3);   // returns null (new cell)
     * grown.get(3, 3);   // returns null (new cell)
     *
     * // Truncate: both dimensions smaller — bottom rows and right columns discarded
     * Matrix<String> truncated = matrix.resize(2, 2);
     * truncated.rowCount();   // returns 2
     * truncated.get(1, 1);    // returns "e"
     *
     * // Mixed: grow rows, truncate columns
     * Matrix<String> mixed = matrix.resize(4, 2);
     * mixed.get(2, 0);   // returns "g"
     * mixed.get(3, 0);   // returns null (new row)
     *
     * matrix.resize(-1, 2);   // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the row count of the returned matrix; must be {@code >= 0}
     * @param newColumnCount the column count of the returned matrix; must be {@code >= 0}
     * @return a new Matrix with the specified dimensions
     * @throws IllegalArgumentException if {@code newRowCount} or {@code newColumnCount} is negative
     * @see #resize(int, int, Object)
     * @see #pad(int, int, int, int)
     */
    @Override
    public Matrix<T> resize(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        return resize(newRowCount, newColumnCount, null);
    }

    /**
     * Returns a new matrix whose dimensions are exactly {@code newRowCount × newColumnCount},
     * anchored at the top-left corner of this matrix. New cells are filled with {@code defaultValue}.
     *
     * <ul>
     *   <li><b>If a dimension shrinks</b> — elements beyond the new boundary are discarded
     *       (excess rows removed from the bottom, excess columns removed from the right).</li>
     *   <li><b>If a dimension grows</b> — new cells are filled with {@code defaultValue}.</li>
     *   <li><b>Mixed case</b> — each dimension is treated independently, so it is valid
     *       to grow rows while truncating columns, or vice versa.</li>
     * </ul>
     *
     * <p>The original matrix is never modified; a new matrix is always returned.</p>
     *
     * <p><b>Comparison with {@link #pad(int, int, int, int, Object)}:</b>
     * {@code resize} takes <em>absolute</em> target dimensions and may truncate existing content.
     * {@code pad} takes <em>relative</em> padding amounts per edge and <em>never truncates</em>.
     * Use {@code pad} when the entire original content must be preserved.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"a", "b", "c"}, {"d", "e", "f"}, {"g", "h", "i"}});
     *
     * // Grow: both dimensions larger — new cells filled with "x"
     * Matrix<String> grown = matrix.resize(4, 4, "x");
     * grown.get(0, 0);   // returns "a"
     * grown.get(0, 3);   // returns "x" (new cell)
     * grown.get(3, 3);   // returns "x" (new cell)
     *
     * // Truncate: both dimensions smaller — bottom rows and right columns discarded
     * Matrix<String> truncated = matrix.resize(2, 2, "x");
     * truncated.get(1, 1);   // returns "e"
     *
     * // Mixed: grow rows, truncate columns
     * Matrix<String> mixed = matrix.resize(4, 2, "x");
     * mixed.get(2, 0);   // returns "g"
     * mixed.get(3, 0);   // returns "x" (new row)
     *
     * matrix.resize(-1, 2, "x");   // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the row count of the returned matrix; must be {@code >= 0}
     * @param newColumnCount the column count of the returned matrix; must be {@code >= 0}
     * @param defaultValue the value used to fill any newly created cells; may be {@code null}
     * @return a new Matrix with the specified dimensions
     * @throws IllegalArgumentException if {@code newRowCount} or {@code newColumnCount} is negative
     * @throws ArrayStoreException if the operation adds one or more cells and {@code defaultValue} is non-{@code null} and not assignable to
     *         this matrix's runtime element type
     * @see #resize(int, int)
     * @see #pad(int, int, int, int, Object)
     */
    public Matrix<T> resize(final int newRowCount, final int newColumnCount, final T defaultValue) throws IllegalArgumentException, ArrayStoreException {
        N.checkArgument(newRowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newRowCount, newRowCount);
        N.checkArgument(newColumnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newColumnCount, newColumnCount);

        if (newRowCount <= rowCount && newColumnCount <= columnCount) {
            return copyRegion(0, newRowCount, 0, newColumnCount);
        }

        if (newRowCount == 0 || newColumnCount == 0) {
            return newResult(Matrices.newMatrixArray(newRowCount, newColumnCount, elementType), elementType, newColumnCount);
        }

        // Fail fast before allocating the enlarged matrix if at least one newly added cell will receive defaultValue.
        if (defaultValue != null && !elementType.isInstance(defaultValue)) {
            throw new ArrayStoreException(defaultValue.getClass().getName());
        }

        final boolean fillDefaultValue = defaultValue != null;
        final int existingRows = N.min(rowCount, newRowCount);

        if (existingRows == 0 && !fillDefaultValue) {
            return newResult(Matrices.newMatrixArray(newRowCount, newColumnCount, elementType), elementType, newColumnCount);
        }

        final T[][] b = N.newArray(arrayType, newRowCount);
        final int columnCountToCopy = N.min(columnCount, newColumnCount);
        final boolean fillRight = fillDefaultValue && columnCount < newColumnCount;
        final Class<T[]> rowType = arrayType;

        for (int i = 0; i < existingRows; i++) {
            final T[] dst;

            if (columnCountToCopy > 0) {
                final T[] row = a[i];
                dst = row.getClass() == rowType ? java.util.Arrays.copyOf(row, newColumnCount) : java.util.Arrays.copyOf(row, newColumnCount, rowType);
            } else {
                dst = newIndependentRow(elementType, newColumnCount);
            }

            if (fillRight) {
                java.util.Arrays.fill(dst, columnCount, newColumnCount, defaultValue);
            }

            b[i] = dst;
        }

        if (existingRows < newRowCount) {
            if (fillDefaultValue) {
                // Fill one template row and clone it for remaining newly added rows so Arrays.fill runs once.
                final T[] template = newIndependentRow(elementType, newColumnCount);
                java.util.Arrays.fill(template, defaultValue);
                b[existingRows] = template;

                for (int i = existingRows + 1; i < newRowCount; i++) {
                    b[i] = template.clone();
                }
            } else {
                for (int i = existingRows; i < newRowCount; i++) {
                    b[i] = newIndependentRow(elementType, newColumnCount);
                }
            }
        }

        return newResult(b, elementType, newColumnCount);
    }

    /**
     * Returns a new matrix formed by adding {@code null}-filled padding around every edge of this matrix.
     * The original content is preserved in its entirety at the interior of the result.
     *
     * <p>The result dimensions are:
     * <ul>
     *   <li>Rows: {@code padTop + this.rowCount + padBottom}</li>
     *   <li>Columns: {@code padLeft + this.columnCount + padRight}</li>
     * </ul>
     *
     * <p><b>Unlike {@link #resize(int, int)}, this method never truncates existing content.</b>
     * All elements of the original matrix appear unchanged in the result.</p>
     *
     * <p><b>Comparison with {@link #resize(int, int)}:</b>
     * {@code pad} takes <em>relative</em> padding amounts per edge and never truncates.
     * {@code resize} takes <em>absolute</em> target dimensions and may discard content.
     * Use {@code resize} when you need exact output dimensions regardless of the original size.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"a", "b"}});
     *
     * // Uniform border of 1 cell on every side
     * Matrix<String> bordered = matrix.pad(1, 1, 1, 1);
     * // Result: [[null, null, null, null],
     * //          [null, "a",  "b",  null],
     * //          [null, null, null, null]]
     * bordered.rowCount();      // returns 3
     * bordered.columnCount();   // returns 4
     * bordered.get(1, 1);       // returns "a" (original content preserved)
     * bordered.get(0, 0);       // returns null (padding cell)
     * bordered.get(2, 3);       // returns null (padding cell)
     *
     * matrix.pad(-1, 0, 0, 0);   // throws IllegalArgumentException (negative padding)
     * }</pre>
     *
     * @param padTop number of rows to add above; must be {@code >= 0}
     * @param padBottom number of rows to add below; must be {@code >= 0}
     * @param padLeft number of columns to add to the left; must be {@code >= 0}
     * @param padRight number of columns to add to the right; must be {@code >= 0}
     * @return a new Matrix with dimensions {@code (padTop+rowCount+padBottom) × (padLeft+columnCount+padRight)}
     * @throws IllegalArgumentException if any padding parameter is negative or if either resulting dimension would overflow {@code
     *         Integer.MAX_VALUE}
     * @see #pad(int, int, int, int, Object)
     * @see #resize(int, int)
     */
    @Override
    public Matrix<T> pad(final int padTop, final int padBottom, final int padLeft, final int padRight) throws IllegalArgumentException {
        return pad(padTop, padBottom, padLeft, padRight, null);
    }

    /**
     * Returns a new matrix formed by adding {@code defaultValue}-filled padding around every edge
     * of this matrix. The original content is preserved in its entirety at the interior of the result.
     *
     * <p>The result dimensions are:
     * <ul>
     *   <li>Rows: {@code padTop + this.rowCount + padBottom}</li>
     *   <li>Columns: {@code padLeft + this.columnCount + padRight}</li>
     * </ul>
     *
     * <p><b>Unlike {@link #resize(int, int, Object)}, this method never truncates existing content.</b>
     * All elements of the original matrix appear unchanged in the result.</p>
     *
     * <p><b>Typical uses:</b> adding sentinel borders, creating asymmetric margins, or embedding a smaller
     * matrix into a larger frame (e.g. more padding on one side than another).</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"a", "b"}});
     *
     * // Asymmetric padding: 2 columns on the left, 1 on the right
     * Matrix<String> padded = matrix.pad(1, 1, 2, 1, "x");
     * // Result: [["x", "x", "x", "x", "x"],
     * //          ["x", "x", "a", "b", "x"],
     * //          ["x", "x", "x", "x", "x"]]
     * padded.rowCount();      // returns 3
     * padded.columnCount();   // returns 5
     * padded.get(1, 2);       // returns "a" (original content preserved)
     * padded.get(0, 0);       // returns "x" (padding cell)
     * padded.get(1, 0);       // returns "x" (padding cell)
     *
     * // Uniform border of 1 cell on every side, filled with null
     * Matrix<String> bordered = matrix.pad(1, 1, 1, 1, null);
     * bordered.get(0, 0);   // returns null
     * bordered.get(1, 1);   // returns "a"
     *
     * matrix.pad(-1, 0, 0, 0, "x");   // throws IllegalArgumentException (negative padding)
     * }</pre>
     *
     * @param padTop number of rows to add above; must be {@code >= 0}
     * @param padBottom number of rows to add below; must be {@code >= 0}
     * @param padLeft number of columns to add to the left; must be {@code >= 0}
     * @param padRight number of columns to add to the right; must be {@code >= 0}
     * @param defaultValue the value used to fill all newly added cells; may be {@code null}
     * @return a new Matrix with dimensions {@code (padTop+rowCount+padBottom) × (padLeft+columnCount+padRight)}
     * @throws IllegalArgumentException if any padding parameter is negative or if either resulting dimension would overflow {@code
     *         Integer.MAX_VALUE}
     * @throws ArrayStoreException if the operation adds one or more cells and {@code defaultValue} is non-{@code null} and not assignable to
     *         this matrix's runtime element type
     * @see #pad(int, int, int, int)
     * @see #resize(int, int, Object)
     */
    public Matrix<T> pad(final int padTop, final int padBottom, final int padLeft, final int padRight, final T defaultValue)
            throws IllegalArgumentException, ArrayStoreException {
        N.checkArgument(padTop >= 0, MSG_NEGATIVE_DIMENSION, cs.padTop, padTop);
        N.checkArgument(padBottom >= 0, MSG_NEGATIVE_DIMENSION, cs.padBottom, padBottom);
        N.checkArgument(padLeft >= 0, MSG_NEGATIVE_DIMENSION, cs.padLeft, padLeft);
        N.checkArgument(padRight >= 0, MSG_NEGATIVE_DIMENSION, cs.padRight, padRight);

        if ((long) padTop + rowCount + padBottom > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Result row count overflow: " + padTop + " + " + rowCount + " + " + padBottom + " exceeds Integer.MAX_VALUE");
        }

        if ((long) padLeft + columnCount + padRight > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "Result column count overflow: " + padLeft + " + " + columnCount + " + " + padRight + " exceeds Integer.MAX_VALUE");
        }

        if (padTop == 0 && padBottom == 0 && padLeft == 0 && padRight == 0) {
            return copy();
        }

        final int newRowCount = padTop + rowCount + padBottom;
        final int newColumnCount = padLeft + columnCount + padRight;
        final boolean fillDefaultValue = defaultValue != null && newColumnCount > 0;

        // Fail fast before allocating the padded matrix if at least one newly added cell will receive defaultValue.
        if (fillDefaultValue && (long) newRowCount * newColumnCount > elementCount && !elementType.isInstance(defaultValue)) {
            throw new ArrayStoreException(defaultValue.getClass().getName());
        }

        if (newRowCount == 0 || newColumnCount == 0 || (rowCount == 0 && !fillDefaultValue)) {
            return newResult(Matrices.newMatrixArray(newRowCount, newColumnCount, elementType), elementType, newColumnCount);
        }

        final T[][] b = N.newArray(arrayType, newRowCount);
        T[] filledRowTemplate = null;

        if (fillDefaultValue && padTop + padBottom > 0) {
            // Fill one template row and clone it for remaining top/bottom padding rows so Arrays.fill runs once.
            filledRowTemplate = newIndependentRow(elementType, newColumnCount);
            java.util.Arrays.fill(filledRowTemplate, defaultValue);
        }

        boolean templateUsed = false;

        if (padTop > 0) {
            if (filledRowTemplate != null) {
                b[0] = filledRowTemplate;
                templateUsed = true;

                for (int i = 1; i < padTop; i++) {
                    b[i] = filledRowTemplate.clone();
                }
            } else {
                for (int i = 0; i < padTop; i++) {
                    b[i] = newIndependentRow(elementType, newColumnCount);
                }
            }
        }

        final int rightStart = padLeft + columnCount;
        final boolean fillLeft = fillDefaultValue && padLeft > 0;
        final boolean fillRight = fillDefaultValue && padRight > 0;
        final boolean horizontalCopyOnly = padLeft == 0 && padRight == 0;
        final Class<T[]> rowType = arrayType;

        for (int i = 0; i < rowCount; i++) {
            final T[] src = a[i];

            if (horizontalCopyOnly && src.getClass() == rowType) {
                b[padTop + i] = src.clone();
            } else {
                final T[] dst = newIndependentRow(elementType, newColumnCount);

                if (columnCount > 0) {
                    System.arraycopy(src, 0, dst, padLeft, columnCount);
                }

                if (fillLeft) {
                    java.util.Arrays.fill(dst, 0, padLeft, defaultValue);
                }

                if (fillRight) {
                    java.util.Arrays.fill(dst, rightStart, newColumnCount, defaultValue);
                }

                b[padTop + i] = dst;
            }
        }

        if (padBottom > 0) {
            final int bottomStart = padTop + rowCount;

            if (filledRowTemplate != null) {
                int i = bottomStart;

                if (!templateUsed) {
                    b[i++] = filledRowTemplate;
                }

                for (; i < newRowCount; i++) {
                    b[i] = filledRowTemplate.clone();
                }
            } else {
                for (int i = bottomStart; i < newRowCount; i++) {
                    b[i] = newIndependentRow(elementType, newColumnCount);
                }
            }
        }

        return newResult(b, elementType, newColumnCount);
    }

    /**
     * Reverses the order of elements in each row (horizontal flip).
     *
     * <p>This method modifies the matrix in-place and reverses each logical row once.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.flipHorizontallyInPlace();
     * matrix.rowCopy(0);   // returns [3, 2, 1]
     * matrix.rowCopy(1);   // returns [6, 5, 4]
     *
     * Matrix<Integer> single = Matrix.wrap(Integer.class, new Integer[][] {{7}});
     * single.flipHorizontallyInPlace();
     * single.get(0, 0);    // returns 7 (single column unchanged)
     * }</pre>
     *
     * @see #flipHorizontally()
     * @see #flipVerticallyInPlace()
     */
    @Override
    public void flipHorizontallyInPlace() {
        if (columnCount < 2) {
            return;
        }

        for (final T[] row : a) {
            N.reverse(row);
        }
    }

    /**
     * Reverses the order of rows in the matrix (vertical flip).
     *
     * <p>This method modifies the matrix in-place. It swaps row references rather than
     * individual elements, so it remains correct even when rows have different runtime
     * component types.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}, {5, 6}});
     * matrix.flipVerticallyInPlace();
     * matrix.rowCopy(0);   // returns [5, 6]
     * matrix.rowCopy(2);   // returns [1, 2]
     *
     * Matrix<Integer> single = Matrix.wrap(Integer.class, new Integer[][] {{7, 8}});
     * single.flipVerticallyInPlace();
     * single.rowCopy(0);   // returns [7, 8] (single row unchanged)
     * }</pre>
     *
     * @see #flipVertically()
     * @see #flipHorizontallyInPlace()
     */
    @Override
    public void flipVerticallyInPlace() {
        // Swap row references rather than individual elements. This is correct even when
        // rows have different runtime component types (which is permitted by the constructor),
        // and avoids ArrayStoreException when assigning a value into an incompatibly-typed row.
        for (int l = 0, h = rowCount - 1; l < h; l++, h--) {
            final T[] tmp = a[l];
            a[l] = a[h];
            a[h] = tmp;
        }
    }

    /**
     * Creates a horizontally flipped copy of this matrix.
     * Each row is reversed left-to-right (the leftmost element becomes rightmost).
     * Creates a new matrix; the original matrix is not modified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}});
     * Matrix<Integer> flipped = matrix.flipHorizontally();
     * flipped.rowCopy(0);   // returns [3, 2, 1]
     * matrix.get(0, 0);     // returns 1 (original unchanged)
     *
     * Matrix<Integer> empty = Matrix.empty(Integer.class);
     * empty.flipHorizontally().isEmpty();   // returns true
     * }</pre>
     *
     * @return a new horizontally flipped matrix
     * @see #flipHorizontallyInPlace()
     * @see #flipVertically()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public Matrix<T> flipHorizontally() {
        if (columnCount < 2) {
            return copy();
        }

        final T[][] c = N.newArray(arrayType, rowCount);

        for (int i = 0; i < rowCount; i++) {
            final T[] src = a[i];
            final T[] dst = newIndependentRow(elementType, columnCount);

            for (int j = 0, k = columnCount - 1; j < columnCount; j++, k--) {
                dst[j] = src[k];
            }

            c[i] = dst;
        }

        return newResult(c, elementType, columnCount);
    }

    /**
     * Creates a vertically flipped copy of this matrix.
     * The rows are reversed top-to-bottom (the topmost row becomes bottommost).
     * Creates a new matrix; the original matrix is not modified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}, {5, 6}});
     * Matrix<Integer> flipped = matrix.flipVertically();
     * flipped.rowCopy(0);   // returns [5, 6]
     * matrix.get(0, 0);     // returns 1 (original unchanged)
     *
     * Matrix<Integer> empty = Matrix.empty(Integer.class);
     * empty.flipVertically().isEmpty();   // returns true
     * }</pre>
     *
     * @return a new vertically flipped matrix
     * @see #flipVerticallyInPlace()
     * @see #flipHorizontally()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public Matrix<T> flipVertically() {
        if (isEmpty()) {
            return newResult(Matrices.newMatrixArray(rowCount, columnCount, elementType), elementType, columnCount);
        }

        final T[][] c = N.newArray(arrayType, rowCount);
        final Class<T[]> rowType = arrayType;

        for (int i = 0; i < rowCount; i++) {
            final T[] row = a[rowCount - i - 1];

            if (row.getClass() == rowType) {
                c[i] = row.clone();
            } else {
                final T[] dst = newIndependentRow(elementType, columnCount);
                System.arraycopy(row, 0, dst, 0, columnCount);
                c[i] = dst;
            }
        }

        return newResult(c, elementType, columnCount);
    }

    /**
     * Returns a new matrix that is this matrix rotated 90 degrees clockwise.
     * The resulting matrix has dimensions swapped (rows become columns), with the first
     * column of the result being the last row of the original, read from left to right.
     * The original matrix is not modified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * // Original:    Rotated 90° clockwise:
     * // 1 2 3        7 4 1
     * // 4 5 6   =>   8 5 2
     * // 7 8 9        9 6 3
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * Matrix<Integer> rotated = matrix.rotate90();
     * rotated.rowCopy(0);   // returns [7, 4, 1]
     * rotated.rowCopy(2);   // returns [9, 6, 3]
     *
     * Matrix<Integer> empty = Matrix.empty(Integer.class);
     * empty.rotate90().isEmpty();   // returns true
     * }</pre>
     *
     * @return a new matrix that is this matrix rotated 90 degrees clockwise, with dimensions
     *         {@code columnCount × rowCount}; an {@code N x 0} matrix becomes {@code 0 x N}
     *         (retaining {@code N} as the column count), and a {@code 0 x N} matrix becomes {@code N x 0}
     * @see #rotate180()
     * @see #rotate270()
     * @see #transpose()
     */
    @Override
    public Matrix<T> rotate90() {
        if (columnCount == 0 || rowCount == 0) {
            return newResult(Matrices.newMatrixArray(columnCount, rowCount, elementType), elementType, rowCount);
        }

        final T[][] c = newRows(columnCount, rowCount);

        if (shouldTileTranspose(rowCount, columnCount)) {
            // Put whichever matrix has more rows on the outer tile loop so its row headers are swept once,
            // while keeping destination row i outer inside each tile for sequential stores and coalesced GC card marking.
            if (rowCount <= columnCount) {
                for (int bi = 0; bi < columnCount;) {
                    final int iEnd = columnCount - bi > TRANSPOSE_TILE_SIZE ? bi + TRANSPOSE_TILE_SIZE : columnCount;

                    for (int bj = 0; bj < rowCount;) {
                        final int jEnd = rowCount - bj > TRANSPOSE_TILE_SIZE ? bj + TRANSPOSE_TILE_SIZE : rowCount;

                        for (int i = bi; i < iEnd; i++) {
                            final T[] dstRow = c[i];

                            for (int j = bj; j < jEnd; j++) {
                                dstRow[j] = a[rowCount - j - 1][i];
                            }
                        }

                        bj = jEnd;
                    }

                    bi = iEnd;
                }
            } else {
                for (int bj = 0; bj < rowCount;) {
                    final int jEnd = rowCount - bj > TRANSPOSE_TILE_SIZE ? bj + TRANSPOSE_TILE_SIZE : rowCount;

                    for (int bi = 0; bi < columnCount;) {
                        final int iEnd = columnCount - bi > TRANSPOSE_TILE_SIZE ? bi + TRANSPOSE_TILE_SIZE : columnCount;

                        for (int i = bi; i < iEnd; i++) {
                            final T[] dstRow = c[i];

                            for (int j = bj; j < jEnd; j++) {
                                dstRow[j] = a[rowCount - j - 1][i];
                            }
                        }

                        bi = iEnd;
                    }

                    bj = jEnd;
                }
            }
        } else if (rowCount <= columnCount) {
            // Untiled (an axis below TRANSPOSE_TILE_MIN_SIDE, or both below TRANSPOSE_TILE_THRESHOLD): keep the longer axis
            // inner. Keeping the shorter one inner measured 1.6-2.5x slower on 2 x 500000 and 500000 x 2 sources.
            for (int j = 0; j < rowCount; j++) {
                final T[] srcRow = a[rowCount - j - 1];

                for (int i = 0; i < columnCount; i++) {
                    c[i][j] = srcRow[i];
                }
            }
        } else {
            for (int i = 0; i < columnCount; i++) {
                final T[] dstRow = c[i];

                for (int j = 0; j < rowCount; j++) {
                    dstRow[j] = a[rowCount - j - 1][i];
                }
            }
        }

        return newResult(c, elementType, rowCount);
    }

    /**
     * Returns a new matrix that is this matrix rotated 180 degrees.
     * This is equivalent to flipping both horizontally and vertically, reversing the
     * order of all elements. The resulting matrix has the same dimensions as the original.
     * The original matrix is not modified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * // Original:    Rotated 180°:
     * // 1 2 3        6 5 4
     * // 4 5 6   =>   3 2 1
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}});
     * Matrix<Integer> rotated = matrix.rotate180();
     * rotated.rowCopy(0);   // returns [6, 5, 4]
     * rotated.rowCopy(1);   // returns [3, 2, 1]
     *
     * Matrix<Integer> empty = Matrix.empty(Integer.class);
     * empty.rotate180().isEmpty();   // returns true
     * }</pre>
     *
     * @return a new matrix that is this matrix rotated 180 degrees
     * @see #rotate90()
     * @see #rotate270()
     */
    @Override
    public Matrix<T> rotate180() {
        if (columnCount < 2) {
            return flipVertically();
        }

        final T[][] c = N.newArray(arrayType, rowCount);

        for (int i = 0; i < rowCount; i++) {
            // Allocate from elementType rather than cloning the source row: a covariantly typed row
            // (for example a Long[] row in a Matrix<Number>) would otherwise be carried into the
            // result, which would then reject a write that copy()/transpose()/rotate90() all accept.
            final T[] src = a[rowCount - i - 1];
            final T[] dst = newIndependentRow(elementType, columnCount);

            for (int j = 0, k = columnCount - 1; j < columnCount; j++, k--) {
                dst[j] = src[k];
            }

            c[i] = dst;
        }

        return newResult(c, elementType, columnCount);
    }

    /**
     * Returns a new matrix that is this matrix rotated 270 degrees clockwise.
     * This is equivalent to rotating 90 degrees counter-clockwise.
     * The resulting matrix has dimensions swapped (rows become columns), with the first
     * column of the result being the first row of the original, read from right to left.
     * The original matrix is not modified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * // Original:    Rotated 270° clockwise:
     * // 1 2 3        3 6 9
     * // 4 5 6   =>   2 5 8
     * // 7 8 9        1 4 7
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * Matrix<Integer> rotated = matrix.rotate270();
     * rotated.rowCopy(0);   // returns [3, 6, 9]
     * rotated.rowCopy(2);   // returns [1, 4, 7]
     *
     * Matrix<Integer> empty = Matrix.empty(Integer.class);
     * empty.rotate270().isEmpty();   // returns true
     * }</pre>
     *
     * @return a new matrix that is this matrix rotated 270 degrees clockwise, with dimensions
     *         {@code columnCount × rowCount}; an {@code N x 0} matrix becomes {@code 0 x N}
     *         (retaining {@code N} as the column count), and a {@code 0 x N} matrix becomes {@code N x 0}
     * @see #rotate90()
     * @see #rotate180()
     * @see #transpose()
     */
    @Override
    public Matrix<T> rotate270() {
        if (columnCount == 0 || rowCount == 0) {
            return newResult(Matrices.newMatrixArray(columnCount, rowCount, elementType), elementType, rowCount);
        }

        final T[][] c = newRows(columnCount, rowCount);

        if (shouldTileTranspose(rowCount, columnCount)) {
            // Put whichever matrix has more rows on the outer tile loop so its row headers are swept once,
            // while keeping destination row i outer inside each tile for sequential stores and coalesced GC card marking.
            if (rowCount <= columnCount) {
                for (int bi = 0; bi < columnCount;) {
                    final int iEnd = columnCount - bi > TRANSPOSE_TILE_SIZE ? bi + TRANSPOSE_TILE_SIZE : columnCount;

                    for (int bj = 0; bj < rowCount;) {
                        final int jEnd = rowCount - bj > TRANSPOSE_TILE_SIZE ? bj + TRANSPOSE_TILE_SIZE : rowCount;

                        for (int i = bi; i < iEnd; i++) {
                            final T[] dstRow = c[i];
                            final int srcCol = columnCount - i - 1;

                            for (int j = bj; j < jEnd; j++) {
                                dstRow[j] = a[j][srcCol];
                            }
                        }

                        bj = jEnd;
                    }

                    bi = iEnd;
                }
            } else {
                for (int bj = 0; bj < rowCount;) {
                    final int jEnd = rowCount - bj > TRANSPOSE_TILE_SIZE ? bj + TRANSPOSE_TILE_SIZE : rowCount;

                    for (int bi = 0; bi < columnCount;) {
                        final int iEnd = columnCount - bi > TRANSPOSE_TILE_SIZE ? bi + TRANSPOSE_TILE_SIZE : columnCount;

                        for (int i = bi; i < iEnd; i++) {
                            final T[] dstRow = c[i];
                            final int srcCol = columnCount - i - 1;

                            for (int j = bj; j < jEnd; j++) {
                                dstRow[j] = a[j][srcCol];
                            }
                        }

                        bi = iEnd;
                    }

                    bj = jEnd;
                }
            }
        } else if (rowCount <= columnCount) {
            // Untiled (an axis below TRANSPOSE_TILE_MIN_SIDE, or both below TRANSPOSE_TILE_THRESHOLD): keep the longer axis
            // inner. Keeping the shorter one inner measured 1.6-2.5x slower on 2 x 500000 and 500000 x 2 sources.
            for (int j = 0; j < rowCount; j++) {
                final T[] srcRow = a[j];

                for (int i = 0; i < columnCount; i++) {
                    c[i][j] = srcRow[columnCount - i - 1];
                }
            }
        } else {
            for (int i = 0; i < columnCount; i++) {
                final T[] dstRow = c[i];
                final int srcCol = columnCount - i - 1;

                for (int j = 0; j < rowCount; j++) {
                    dstRow[j] = a[j][srcCol];
                }
            }
        }

        return newResult(c, elementType, rowCount);
    }

    /**
     * Returns a new matrix that is the transpose of this matrix.
     * The element at position {@code (i, j)} in this matrix appears at position {@code (j, i)}
     * in the result. The resulting matrix has dimensions swapped: {@code columnCount x rowCount}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * // Original:    Transposed:
     * // 1 2 3        1 4
     * // 4 5 6   =>   2 5
     * //              3 6
     * Matrix<Integer> original = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}});
     * Matrix<Integer> transposed = original.transpose();   // 2×3 becomes 3×2
     * transposed.rowCount();                               // returns 3
     * transposed.columnCount();                            // returns 2
     * transposed.rowCopy(0);                               // returns [1, 4]
     * transposed.rowCopy(2);                               // returns [3, 6]
     *
     * Matrix<Integer> empty = Matrix.empty(Integer.class);
     * empty.transpose().isEmpty();   // returns true
     * }</pre>
     *
     * @return a new matrix that is the transpose of this matrix, with dimensions
     *         {@code columnCount × rowCount}; an {@code N x 0} matrix becomes {@code 0 x N}
     *         (retaining {@code N} as the column count), and a {@code 0 x N} matrix becomes {@code N x 0}
     */
    @Override
    public Matrix<T> transpose() {
        if (columnCount == 0 || rowCount == 0) {
            return newResult(Matrices.newMatrixArray(columnCount, rowCount, elementType), elementType, rowCount);
        }

        final T[][] c = newRows(columnCount, rowCount);

        if (shouldTileTranspose(rowCount, columnCount)) {
            // Put whichever matrix has more rows on the outer tile loop so its row headers are swept once,
            // while keeping destination row i outer inside each tile for sequential stores and coalesced GC card marking.
            if (rowCount <= columnCount) {
                for (int bi = 0; bi < columnCount;) {
                    final int iEnd = columnCount - bi > TRANSPOSE_TILE_SIZE ? bi + TRANSPOSE_TILE_SIZE : columnCount;

                    for (int bj = 0; bj < rowCount;) {
                        final int jEnd = rowCount - bj > TRANSPOSE_TILE_SIZE ? bj + TRANSPOSE_TILE_SIZE : rowCount;

                        for (int i = bi; i < iEnd; i++) {
                            final T[] dstRow = c[i];

                            for (int j = bj; j < jEnd; j++) {
                                dstRow[j] = a[j][i];
                            }
                        }

                        bj = jEnd;
                    }

                    bi = iEnd;
                }
            } else {
                for (int bj = 0; bj < rowCount;) {
                    final int jEnd = rowCount - bj > TRANSPOSE_TILE_SIZE ? bj + TRANSPOSE_TILE_SIZE : rowCount;

                    for (int bi = 0; bi < columnCount;) {
                        final int iEnd = columnCount - bi > TRANSPOSE_TILE_SIZE ? bi + TRANSPOSE_TILE_SIZE : columnCount;

                        for (int i = bi; i < iEnd; i++) {
                            final T[] dstRow = c[i];

                            for (int j = bj; j < jEnd; j++) {
                                dstRow[j] = a[j][i];
                            }
                        }

                        bi = iEnd;
                    }

                    bj = jEnd;
                }
            }
        } else if (rowCount <= columnCount) {
            // Untiled (an axis below TRANSPOSE_TILE_MIN_SIDE, or both below TRANSPOSE_TILE_THRESHOLD): keep the longer axis
            // inner. Keeping the shorter one inner measured 1.6-2.5x slower on 2 x 500000 and 500000 x 2 sources.
            for (int j = 0; j < rowCount; j++) {
                final T[] srcRow = a[j];

                for (int i = 0; i < columnCount; i++) {
                    c[i][j] = srcRow[i];
                }
            }
        } else {
            for (int i = 0; i < columnCount; i++) {
                final T[] dstRow = c[i];

                for (int j = 0; j < rowCount; j++) {
                    dstRow[j] = a[j][i];
                }
            }
        }

        return newResult(c, elementType, rowCount);
    }

    /**
     * Reshapes this matrix to the specified dimensions and pads any extra trailing cells.
     * Elements are taken in row-major order from the original matrix and placed into the
     * new shape. The new shape must have at least as many total elements as the original
     * ({@code (long) newRowCount * newColumnCount >= elementCount()}).
     * If the new shape has more elements, the extra positions are filled with
     * {@code null}. Creates a new matrix; the original matrix is not modified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}});
     * Matrix<Integer> reshaped = matrix.reshapeAndPad(3, 2);
     * reshaped.rowCopy(0);   // returns [1, 2]
     * reshaped.rowCopy(2);   // returns [5, 6]
     *
     * Matrix<Integer> extended = matrix.reshapeAndPad(2, 4);   // extra cells filled with null
     * extended.rowCopy(0);                               // returns [1, 2, 3, 4]
     * extended.rowCopy(1);                               // returns [5, 6, null, null]
     *
     * matrix.reshapeAndPad(1, 2);   // throws IllegalArgumentException (new shape too small for 6 elements)
     * }</pre>
     *
     * @param newRowCount the number of rows in the reshaped matrix (must be non-negative)
     * @param newColumnCount the number of columns in the reshaped matrix (must be non-negative)
     * @return a new Matrix with the specified dimensions
     * @throws IllegalArgumentException if a dimension is negative or the new shape is too small to hold every existing element
     */
    @Override
    public Matrix<T> reshapeAndPad(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        N.checkArgument(newRowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newRowCount, newRowCount);
        N.checkArgument(newColumnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newColumnCount, newColumnCount);
        N.checkArgument((long) newRowCount * newColumnCount >= elementCount(), "New shape [{}x{}={}] is too small to hold all {} elements", newRowCount,
                newColumnCount, (long) newRowCount * newColumnCount, elementCount());

        if (newRowCount == rowCount && newColumnCount == columnCount) {
            return copy();
        }

        if (newRowCount == 0 || newColumnCount == 0 || isEmpty()) {
            return newResult(Matrices.newMatrixArray(newRowCount, newColumnCount, elementType), elementType, newColumnCount);
        }

        if (newColumnCount == columnCount) {
            final T[][] c = N.newArray(arrayType, newRowCount);
            final Class<T[]> rowType = arrayType;

            for (int i = 0; i < rowCount; i++) {
                final T[] row = a[i];

                if (row.getClass() == rowType) {
                    c[i] = row.clone();
                } else {
                    final T[] dst = newIndependentRow(elementType, columnCount);
                    System.arraycopy(row, 0, dst, 0, columnCount);
                    c[i] = dst;
                }
            }

            for (int i = rowCount; i < newRowCount; i++) {
                c[i] = newIndependentRow(elementType, columnCount);
            }

            return newResult(c, elementType, columnCount);
        }

        final T[][] c = newRows(newRowCount, newColumnCount);
        final int rowLen = (int) N.min(newRowCount, ceilDiv(elementCount, newColumnCount));

        if (a.length == 1) {
            for (int i = 0; i < rowLen; i++) {
                System.arraycopy(a[0], i * newColumnCount, c[i], 0, (int) N.min(newColumnCount, elementCount - (long) i * newColumnCount));
            }
        } else {
            // Both sides advance in row-major order, so the relayout is a sequence of
            // contiguous-run copies tracked by a (srcRow, srcColumn) cursor.
            int srcRow = 0;
            int srcColumn = 0;
            T[] src = a[0];

            for (int i = 0; i < rowLen; i++) {
                final T[] dst = c[i];
                final int rowLength = (int) N.min(newColumnCount, elementCount - (long) i * newColumnCount);
                int copied = 0;

                while (copied < rowLength) {
                    final int chunk = N.min(columnCount - srcColumn, rowLength - copied);
                    // N.copy, not System.arraycopy: runs are as short as the source rows, and for 2-element runs
                    // System.arraycopy's call overhead made the relayout about 2x slower.
                    N.copy(src, srcColumn, dst, copied, chunk);
                    copied += chunk;
                    srcColumn += chunk;

                    if (srcColumn == columnCount) {
                        srcColumn = 0;
                        src = ++srcRow < rowCount ? a[srcRow] : null;
                    }
                }
            }
        }

        return newResult(c, elementType, newColumnCount);
    }

    /**
     * Repeats each element in the matrix by the specified number of times in both directions.
     * Each element is expanded into a block of rowRepeats×columnRepeats identical elements.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * Matrix<Integer> repeated = matrix.repeatElements(2, 3);
     * // Result: {{1,1,1,2,2,2}, {1,1,1,2,2,2}, {3,3,3,4,4,4}, {3,3,3,4,4,4}}
     * repeated.rowCount();      // returns 4
     * repeated.columnCount();   // returns 6
     * repeated.rowCopy(0);      // returns [1, 1, 1, 2, 2, 2]
     * repeated.rowCopy(3);      // returns [3, 3, 3, 4, 4, 4]
     *
     * matrix.repeatElements(0, 1);   // throws IllegalArgumentException (rowRepeats < 1)
     * matrix.repeatElements(1, 0);   // throws IllegalArgumentException (columnRepeats < 1)
     * }</pre>
     *
     * @param rowRepeats number of times to repeat each element in the row direction (must be {@code >= 1})
     * @param columnRepeats number of times to repeat each element in the column direction (must be {@code >= 1})
     * @return a new matrix with repeated elements, with dimensions {@code (rowCount * rowRepeats) × (columnCount * columnRepeats)}
     * @throws IllegalArgumentException if {@code rowRepeats < 1} or {@code columnRepeats < 1}, or if the resulting dimensions would overflow
     *         {@code Integer.MAX_VALUE}
     * @see #repeatMatrix(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repelem.html">MATLAB repelem function</a>
     */
    @Override
    public Matrix<T> repeatElements(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
        N.checkArgument(rowRepeats > 0 && columnRepeats > 0, MSG_REPEATS_NOT_POSITIVE, rowRepeats, columnRepeats);

        if ((long) rowCount * rowRepeats > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Result row count overflow: " + rowCount + " * " + rowRepeats + " exceeds Integer.MAX_VALUE");
        }

        if ((long) columnCount * columnRepeats > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Result column count overflow: " + columnCount + " * " + columnRepeats + " exceeds Integer.MAX_VALUE");
        }

        if (rowRepeats == 1 && columnRepeats == 1) {
            return copy();
        }

        final int newRowCount = rowCount * rowRepeats;
        final int newColumnCount = columnCount * columnRepeats;

        if (isEmpty()) {
            return newResult(Matrices.newMatrixArray(newRowCount, newColumnCount, elementType), elementType, newColumnCount);
        }

        // Build each source row once and immediately clone it into its duplicate row slots while hot in
        // L1 cache, avoiding an upfront allocation and zero-fill pass over all newRowCount rows.
        final T[][] c = N.newArray(arrayType, newRowCount);
        final Class<T[]> rowType = arrayType;

        for (int i = 0; i < rowCount; i++) {
            final T[] aa = a[i];
            final int baseRowIndex = i * rowRepeats;
            final T[] baseRow;

            if (columnRepeats == 1) {
                if (aa.getClass() == rowType) {
                    baseRow = aa.clone();
                } else {
                    baseRow = newIndependentRow(elementType, columnCount);
                    System.arraycopy(aa, 0, baseRow, 0, columnCount);
                }
            } else {
                baseRow = newIndependentRow(elementType, newColumnCount);

                for (int j = 0, offset = 0; j < columnCount; j++, offset += columnRepeats) {
                    java.util.Arrays.fill(baseRow, offset, offset + columnRepeats, aa[j]);
                }
            }

            c[baseRowIndex] = baseRow;

            for (int k = 1; k < rowRepeats; k++) {
                c[baseRowIndex + k] = baseRow.clone();
            }
        }

        return newResult(c, elementType, newColumnCount);
    }

    /**
     * Repeats the entire matrix as a repeated pattern by the specified number of times.
     * The matrix is repeated as a whole block rowRepeats times vertically and columnRepeats times horizontally.
     * An empty dimension remains zero, while the other dimension is multiplied by its repeat count.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * Matrix<Integer> repeated = matrix.repeatMatrix(2, 3);
     * // Result: {{1,2,1,2,1,2}, {3,4,3,4,3,4}, {1,2,1,2,1,2}, {3,4,3,4,3,4}}
     * repeated.rowCount();      // returns 4
     * repeated.columnCount();   // returns 6
     * repeated.rowCopy(0);      // returns [1, 2, 1, 2, 1, 2]
     * repeated.rowCopy(3);      // returns [3, 4, 3, 4, 3, 4]
     *
     * matrix.repeatMatrix(0, 1);   // throws IllegalArgumentException (rowRepeats < 1)
     * matrix.repeatMatrix(1, 0);   // throws IllegalArgumentException (columnRepeats < 1)
     * }</pre>
     *
     * @param rowRepeats number of times to repeat the matrix in the row direction (must be {@code >= 1})
     * @param columnRepeats number of times to repeat the matrix in the column direction (must be {@code >= 1})
     * @return a new matrix with the original matrix repeated, with dimensions {@code (rowCount * rowRepeats) × (columnCount * columnRepeats)}
     * @throws IllegalArgumentException if {@code rowRepeats < 1} or {@code columnRepeats < 1}, or if the resulting dimensions would overflow
     *         {@code Integer.MAX_VALUE}
     * @see #repeatElements(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repmat.html">MATLAB repmat function</a>
     */
    @Override
    public Matrix<T> repeatMatrix(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
        N.checkArgument(rowRepeats > 0 && columnRepeats > 0, MSG_REPEATS_NOT_POSITIVE, rowRepeats, columnRepeats);

        if ((long) rowCount * rowRepeats > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Result row count overflow: " + rowCount + " * " + rowRepeats + " exceeds Integer.MAX_VALUE");
        }

        if ((long) columnCount * columnRepeats > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Result column count overflow: " + columnCount + " * " + columnRepeats + " exceeds Integer.MAX_VALUE");
        }

        if (rowRepeats == 1 && columnRepeats == 1) {
            return copy();
        }

        final int newRowCount = rowCount * rowRepeats;
        final int newColumnCount = columnCount * columnRepeats;

        if (isEmpty()) {
            return newResult(Matrices.newMatrixArray(newRowCount, newColumnCount, elementType), elementType, newColumnCount);
        }

        // Build each tiled base row once and immediately clone it into all row-repeat copies while hot in
        // L1 cache, avoiding an upfront allocation and zero-fill pass over all newRowCount rows.
        final T[][] c = N.newArray(arrayType, newRowCount);
        final Class<T[]> rowType = arrayType;

        for (int i = 0; i < rowCount; i++) {
            final T[] src = a[i];
            final T[] baseRow;

            if (columnRepeats == 1) {
                if (src.getClass() == rowType) {
                    baseRow = src.clone();
                } else {
                    baseRow = newIndependentRow(elementType, columnCount);
                    System.arraycopy(src, 0, baseRow, 0, columnCount);
                }
            } else {
                baseRow = newIndependentRow(elementType, newColumnCount);
                tileRow(src, baseRow, columnCount, columnRepeats);
            }

            c[i] = baseRow;

            for (int r = 1; r < rowRepeats; r++) {
                c[r * rowCount + i] = baseRow.clone();
            }
        }

        return newResult(c, elementType, newColumnCount);
    }

    /**
     * Returns a list containing all matrix elements in row-major order.
     * The list is independent of this matrix's row storage (replacing a list slot or a matrix cell
     * does not affect the other), but element object references are shared; mutating a mutable
     * element object is visible through both.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.flatten();   // returns [1, 2, 3, 4, 5, 6]
     *
     * Matrix<String> empty = Matrix.empty(String.class);
     * empty.flatten();           // returns [] (empty list)
     * empty.flatten().isEmpty(); // returns true
     * }</pre>
     *
     * @return a list of all elements in row-major order, with size equal to {@code rowCount * columnCount}
     * @throws IllegalStateException if the matrix is too large to flatten ({@code rowCount * columnCount > Integer.MAX_VALUE})
     * @see #rowMajorStream()
     */
    @Override
    public List<T> flatten() throws IllegalStateException {
        // Check for overflow before allocation
        if (elementCount > Integer.MAX_VALUE) {
            throw new IllegalStateException("Matrix too large to flatten: " + rowCount + " x " + columnCount);
        }

        if (rowCount == 1 && columnCount <= MAX_BULK_ADD_ROW_LENGTH) {
            return new ArrayList<>(java.util.Arrays.asList(a[0]));
        }

        final List<T> result = new ArrayList<>((int) elementCount);

        if (columnCount >= MIN_ROW_ARRAYCOPY_LENGTH && columnCount <= MAX_BULK_ADD_ROW_LENGTH) {
            for (final T[] row : a) {
                result.addAll(java.util.Arrays.asList(row));
            }
        } else if (columnCount > 0) {
            for (final T[] row : a) {
                for (final T value : row) {
                    result.add(value);
                }
            }
        }

        return result;
    }

    /**
     * Applies an operation to a temporary flattened (row-major order) representation of this matrix.
     * The operation receives a single one-dimensional array containing all elements in row-major order. If the
     * operation returns normally, the array is copied back into the matrix in row-major order; if the operation
     * throws, copy-back is not started.
     *
     * <p><b>&#9888;&#65039; Unsafe API boundary:</b> the supplied action can replace matrix state through the temporary
     * array. Prefer {@link #copy()} or other defensive APIs unless in-place mutation is intentional.</p>
     *
     * <p>A zero-row matrix does not invoke {@code action}. A matrix with one or more rows but zero columns invokes
     * {@code action} once with a zero-length array. Copy-back can also be partial if an earlier row is stored
     * successfully before a later row throws {@link ArrayStoreException} because it has a narrower runtime component
     * type.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{3, 1, 2}, {6, 4, 5}});
     * matrix.mutateViaFlatArray(arr -> java.util.Arrays.sort(arr));   // sort across the whole matrix
     * matrix.rowCopy(0);                                           // returns [1, 2, 3]
     * matrix.rowCopy(1);                                           // returns [4, 5, 6]
     *
     * Matrix<Integer> reversible = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * reversible.mutateViaFlatArray(arr -> { for (int i = 0; i < arr.length / 2; i++) { Integer t = arr[i]; arr[i] = arr[arr.length - 1 - i]; arr[arr.length - 1 - i] = t; } });
     * reversible.rowCopy(0);   // returns [4, 3]
     *
     * }</pre>
     *
     * @param <E> the type of exception that the operation may throw
     * @param action the operation to apply to the flattened array
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws IllegalStateException if {@code elementCount()} exceeds {@code Integer.MAX_VALUE} and therefore cannot be represented by one Java
     *         array
     * @throws E if {@code action} throws while modifying the temporary flat array
     * @throws ArrayStoreException if {@code action} stores a value incompatible with the temporary array, or a modified value cannot be stored
     *         in the corresponding backing row's runtime component type; rows copied before the failing row remain modified, as do the elements
     *         stored before the offending element inside that row
     * @see Arrays.ff#mutateViaFlatArray(Object[][], Throwables.Consumer)
     */
    @Override
    public <E extends Exception> void mutateViaFlatArray(final Throwables.Consumer<? super T[], E> action)
            throws IllegalArgumentException, IllegalStateException, E, ArrayStoreException {
        N.checkArgNotNull(action, cs.action);

        if (rowCount == 0) {
            return;
        }

        if (elementCount > Integer.MAX_VALUE) {
            throw new IllegalStateException("Matrix too large to flatten: " + rowCount + " x " + columnCount);
        }

        if (columnCount == 0) {
            action.accept(newIndependentRow(elementType, 0));
            return;
        }

        final int len = (int) elementCount;
        final T[] flat = newIndependentRow(elementType, len);

        for (int i = 0, offset = 0; i < rowCount; i++, offset += columnCount) {
            System.arraycopy(a[i], 0, flat, offset, columnCount);
        }

        action.accept(flat);

        for (int i = 0, offset = 0; i < rowCount; i++, offset += columnCount) {
            System.arraycopy(flat, offset, a[i], 0, columnCount);
        }
    }

    /**
     * Vertically stacks this matrix with another matrix, inferring the result's runtime element
     * type from the two operands. The matrices must have the same number of columns. The result
     * has rows from this matrix followed by rows from the other matrix. A new matrix is always
     * created; neither input matrix is modified.
     *
     * <p><b>Runtime-type constraint:</b> inference deterministically ranks types assignable from both
     * operands' runtime element types; it need not select the most specific possible type. With legacy
     * covariant construction, the selected type can be
     * narrower than the static {@code T}, so a later, statically valid write can throw
     * {@link ArrayStoreException}. Use {@link #stackVertically(Matrix, Class)} to choose the
     * writable result type explicitly:</p>
     * <pre>{@code
     * Number[][] integers = new Integer[][] {{1, 2}};
     * Matrix<Number> legacy = Matrix.wrap(integers);
     * Matrix<Number> safe = legacy.stackVertically(legacy, Number.class);
     * safe.set(0, 0, 2.5d); // valid: every result row is exactly Number[]
     * }</pre>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] {{5, 6}, {7, 8}});
     * Matrix<Integer> stacked = m1.stackVertically(m2);
     * stacked.rowCount();    // returns 4
     * stacked.rowCopy(2);    // returns [5, 6]
     *
     * Matrix<Integer> mismatched = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}});
     * m1.stackVertically(mismatched);               // throws IllegalArgumentException (different column counts)
     * m1.stackVertically((Matrix<Integer>) null);   // throws IllegalArgumentException (null other)
     * }</pre>
     *
     * @param other the matrix to stack below this matrix (must not be {@code null})
     * @return a new vertically stacked matrix with dimensions (this.rowCount + other.rowCount) × columnCount
     * @throws IllegalArgumentException if {@code other} is {@code null}, the matrices have different column counts, or the merged row count
     *         would overflow {@code Integer.MAX_VALUE}
     * @throws SecurityException if a security manager denies access to type metadata while inferring the common runtime element type
     * @deprecated Use {@link #stackVertically(Matrix, Class)} to make the writable runtime element
     *             type explicit.
     * @see #stackHorizontally(Matrix, Class)
     * @see Matrices#stackVertically(Collection, Class)
     */
    @Override
    @Deprecated
    public Matrix<T> stackVertically(final Matrix<T> other) throws IllegalArgumentException, SecurityException {
        N.checkArgNotNull(other, cs.other);
        final int mergedRowCount = checkVerticalStackShape(other);

        @SuppressWarnings("unchecked")
        final Class<T> mergedElementType = (Class<T>) Matrices.resolveCommonAssignableType(elementType, other.elementType);

        return stackVerticallyInternal(this, other, mergedRowCount, mergedElementType);
    }

    /**
     * Vertically stacks this matrix with another matrix into rows whose runtime component type is
     * exactly {@code targetElementType}. The matrices must have the same number of columns. Empty
     * operands retain their explicit type constraints and are validated like non-empty operands.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * Matrix<Double> m2 = Matrix.wrap(Double.class, new Double[][] {{5.5, 6.5}});
     * Matrix<Number> stacked = m1.stackVertically(m2, Number.class);
     * stacked.rowCount();    // returns 3
     * stacked.rowCopy(2);    // returns [5.5, 6.5]
     * }</pre>
     *
     * @param <R> the element type of the stacked result matrix
     * @param other the matrix to stack below this matrix
     * @param targetElementType the exact runtime element type for every result row; primitive scalar
     *        classes are normalized to their wrapper classes
     * @return a new vertically stacked matrix with dimensions (this.rowCount + other.rowCount) × columnCount
     * @throws IllegalArgumentException if {@code other} is {@code null}, has a different column count, or would make the merged row count
     *         overflow {@code int}, or if {@code targetElementType} is {@code null}, {@code void.class}, has more than 253 array dimensions, or
     *         cannot safely store either operand's runtime element type
     * @see #stackHorizontally(Matrix, Class)
     * @see Matrices#stackVertically(Collection, Class)
     */
    public <R> Matrix<R> stackVertically(final Matrix<? extends R> other, final Class<R> targetElementType) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        final int mergedRowCount = checkVerticalStackShape(other);
        N.checkArgNotNull(targetElementType, cs.targetElementType);
        final Class<R> resultElementType = normalizeElementType(targetElementType);
        checkStackElementType(resultElementType, other);

        return stackVerticallyInternal(this, other, mergedRowCount, resultElementType);
    }

    /**
     * Copies a vertical stack after the caller has validated {@code other}, {@code mergedRowCount},
     * and {@code resultElementType}.
     *
     * @param <R> the result element type
     * @param first the non-null top matrix
     * @param other the non-null matrix to append
     * @param mergedRowCount the validated merged row count
     * @param resultElementType the validated, normalized result element type assignable from both operands
     * @return the stacked matrix
     */
    @SuppressWarnings("unchecked")
    private static <R> Matrix<R> stackVerticallyInternal(final Matrix<?> first, final Matrix<?> other, final int mergedRowCount,
            final Class<R> resultElementType) {
        final int columnCount = first.columnCount;

        if (mergedRowCount == 0 || columnCount == 0) {
            return newResult(Matrices.newMatrixArray(mergedRowCount, columnCount, resultElementType), null, columnCount);
        }

        // resultElementType is assignable from first.elementType (whose 2D array already exists), so it has at most
        // 253 array dimensions and resultElementType.arrayType() cannot exceed the JVM 255-dimension limit.
        final Class<R[]> resultArrayType = resultElementType == first.elementType ? (Class<R[]>) (Class<?>) first.arrayType
                : (Class<R[]>) resultElementType.arrayType();
        final R[][] c = N.newArray(resultArrayType, mergedRowCount);
        int j = 0;

        for (int i = 0; i < first.rowCount; i++) {
            final Object[] row = first.a[i];

            if (row.getClass() == resultArrayType) {
                c[j] = (R[]) row.clone();
            } else {
                final R[] dst = newIndependentRow(resultElementType, columnCount);
                System.arraycopy(row, 0, dst, 0, columnCount);
                c[j] = dst;
            }

            j++;
        }

        for (int i = 0; i < other.rowCount; i++) {
            final Object[] row = other.a[i];

            if (row.getClass() == resultArrayType) {
                c[j] = (R[]) row.clone();
            } else {
                final R[] dst = newIndependentRow(resultElementType, columnCount);
                System.arraycopy(row, 0, dst, 0, columnCount);
                c[j] = dst;
            }

            j++;
        }

        return newResult(c, null, columnCount);
    }

    /**
     * Horizontally stacks this matrix with another matrix, inferring the result's runtime element
     * type from the two operands. The matrices must have the same number of rows. The result has
     * columns from this matrix followed by columns from the other matrix. A new matrix is always
     * created; neither input matrix is modified.
     *
     * <p><b>Runtime-type constraint:</b> inference deterministically ranks types assignable from both
     * operands' runtime element types; it need not select the most specific possible type. With legacy
     * covariant construction, the selected type can be
     * narrower than the static {@code T}, so a later, statically valid write can throw
     * {@link ArrayStoreException}. Use {@link #stackHorizontally(Matrix, Class)} to choose the
     * writable result type explicitly.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] {{5}, {6}});
     * Matrix<Integer> stacked = m1.stackHorizontally(m2);
     * stacked.columnCount();   // returns 3
     * stacked.rowCopy(0);      // returns [1, 2, 5]
     * stacked.rowCopy(1);      // returns [3, 4, 6]
     *
     * Matrix<Integer> mismatched = Matrix.wrap(Integer.class, new Integer[][] {{5}});
     * m1.stackHorizontally(mismatched);               // throws IllegalArgumentException (different row counts)
     * m1.stackHorizontally((Matrix<Integer>) null);   // throws IllegalArgumentException (null other)
     * }</pre>
     *
     * @param other the matrix to stack to the right of this matrix (must not be {@code null})
     * @return a new horizontally stacked matrix with dimensions rowCount × (this.columnCount + other.columnCount)
     * @throws IllegalArgumentException if {@code other} is {@code null}, the matrices have different row counts, or the merged column count
     *         would overflow {@code Integer.MAX_VALUE}
     * @throws SecurityException if a security manager denies access to type metadata while inferring the common runtime element type
     * @deprecated Use {@link #stackHorizontally(Matrix, Class)} to make the writable runtime element
     *             type explicit.
     * @see #stackVertically(Matrix, Class)
     * @see Matrices#stackHorizontally(Collection, Class)
     */
    @Override
    @Deprecated
    public Matrix<T> stackHorizontally(final Matrix<T> other) throws IllegalArgumentException, SecurityException {
        N.checkArgNotNull(other, cs.other);
        final int mergedColumnCount = checkHorizontalStackShape(other);

        @SuppressWarnings("unchecked")
        final Class<T> mergedElementType = (Class<T>) Matrices.resolveCommonAssignableType(elementType, other.elementType);

        return stackHorizontallyInternal(this, other, mergedColumnCount, mergedElementType);
    }

    /**
     * Horizontally stacks this matrix with another matrix into rows whose runtime component type
     * is exactly {@code targetElementType}. The matrices must have the same number of rows. Empty
     * operands retain their explicit type constraints and are validated like non-empty operands.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * Matrix<Double> m2 = Matrix.wrap(Double.class, new Double[][] {{5.5}, {6.5}});
     * Matrix<Number> stacked = m1.stackHorizontally(m2, Number.class);
     * stacked.columnCount();   // returns 3
     * stacked.rowCopy(0);      // returns [1, 2, 5.5]
     * }</pre>
     *
     * @param <R> the element type of the stacked result matrix
     * @param other the matrix to stack to the right of this matrix
     * @param targetElementType the exact runtime element type for every result row; primitive scalar
     *        classes are normalized to their wrapper classes
     * @return a new horizontally stacked matrix with dimensions rowCount × (this.columnCount + other.columnCount)
     * @throws IllegalArgumentException if {@code other} is {@code null}, has a different row count, or would make the merged column count
     *         overflow {@code int}, or if {@code targetElementType} is {@code null}, {@code void.class}, has more than 253 array dimensions, or
     *         cannot safely store either operand's runtime element type
     * @see #stackVertically(Matrix, Class)
     * @see Matrices#stackHorizontally(Collection, Class)
     */
    public <R> Matrix<R> stackHorizontally(final Matrix<? extends R> other, final Class<R> targetElementType) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        final int mergedColumnCount = checkHorizontalStackShape(other);
        N.checkArgNotNull(targetElementType, cs.targetElementType);
        final Class<R> resultElementType = normalizeElementType(targetElementType);
        checkStackElementType(resultElementType, other);

        return stackHorizontallyInternal(this, other, mergedColumnCount, resultElementType);
    }

    /**
     * Copies a horizontal stack after the caller has validated {@code other}, {@code mergedColumnCount},
     * and {@code resultElementType}.
     *
     * @param <R> the result element type
     * @param first the non-null left matrix
     * @param other the non-null matrix to append
     * @param mergedColumnCount the validated merged column count
     * @param resultElementType the validated, normalized result element type assignable from both operands
     * @return the stacked matrix
     */
    @SuppressWarnings("unchecked")
    private static <R> Matrix<R> stackHorizontallyInternal(final Matrix<?> first, final Matrix<?> other, final int mergedColumnCount,
            final Class<R> resultElementType) {
        final int rowCount = first.rowCount;
        final int leftCols = first.columnCount;

        if (rowCount == 0 || mergedColumnCount == 0) {
            return newResult(Matrices.newMatrixArray(rowCount, mergedColumnCount, resultElementType), null, mergedColumnCount);
        }

        // resultElementType is assignable from first.elementType (whose 2D array already exists), so it has at most
        // 253 array dimensions and resultElementType.arrayType() cannot exceed the JVM 255-dimension limit.
        final Class<R[]> resultArrayType = resultElementType == first.elementType ? (Class<R[]>) (Class<?>) first.arrayType
                : (Class<R[]>) resultElementType.arrayType();
        final R[][] c = N.newArray(resultArrayType, rowCount);

        if (other.columnCount == 0) {
            for (int i = 0; i < rowCount; i++) {
                final Object[] row = first.a[i];

                if (row.getClass() == resultArrayType) {
                    c[i] = (R[]) row.clone();
                } else {
                    final R[] dst = newIndependentRow(resultElementType, mergedColumnCount);
                    System.arraycopy(row, 0, dst, 0, leftCols);
                    c[i] = dst;
                }
            }
        } else if (leftCols == 0) {
            for (int i = 0; i < rowCount; i++) {
                final Object[] row = other.a[i];

                if (row.getClass() == resultArrayType) {
                    c[i] = (R[]) row.clone();
                } else {
                    final R[] dst = newIndependentRow(resultElementType, mergedColumnCount);
                    System.arraycopy(row, 0, dst, 0, other.columnCount);
                    c[i] = dst;
                }
            }
        } else {
            for (int i = 0; i < rowCount; i++) {
                final R[] dst = newIndependentRow(resultElementType, mergedColumnCount);
                System.arraycopy(first.a[i], 0, dst, 0, leftCols);
                System.arraycopy(other.a[i], 0, dst, leftCols, other.columnCount);
                c[i] = dst;
            }
        }

        return newResult(c, null, mergedColumnCount);
    }

    /**
     * Validates vertical-stack dimensions before result-type inference or allocation.
     *
     * @param other the non-null second matrix
     * @return the merged row count
     * @throws IllegalArgumentException if column counts differ or the merged row count exceeds {@code Integer.MAX_VALUE}
     */
    private int checkVerticalStackShape(final Matrix<?> other) throws IllegalArgumentException {
        N.checkArgument(columnCount == other.columnCount, MSG_VSTACK_COLUMN_MISMATCH, columnCount, other.columnCount);
        final long mergedRowCount = (long) rowCount + other.rowCount;
        N.checkArgument(mergedRowCount <= Integer.MAX_VALUE, "Merged row count overflow: {} + {} = {}", rowCount, other.rowCount, mergedRowCount);
        return (int) mergedRowCount;
    }

    /**
     * Validates horizontal-stack dimensions before result-type inference or allocation.
     *
     * @param other the non-null second matrix
     * @return the merged column count
     * @throws IllegalArgumentException if row counts differ or the merged column count exceeds {@code Integer.MAX_VALUE}
     */
    private int checkHorizontalStackShape(final Matrix<?> other) throws IllegalArgumentException {
        N.checkArgument(rowCount == other.rowCount, MSG_HSTACK_ROW_MISMATCH, rowCount, other.rowCount);
        final long mergedColumnCount = (long) columnCount + other.columnCount;
        N.checkArgument(mergedColumnCount <= Integer.MAX_VALUE, "Merged column count overflow: {} + {} = {}", columnCount, other.columnCount,
                mergedColumnCount);
        return (int) mergedColumnCount;
    }

    /**
     * Checks whether a normalized result type can safely hold both matrices' declared elements.
     *
     * @param resultElementType the non-null normalized result type
     * @param other the non-null second matrix
     * @throws IllegalArgumentException if either matrix's runtime element type is not assignable to {@code resultElementType}
     */
    private void checkStackElementType(final Class<?> resultElementType, final Matrix<?> other) throws IllegalArgumentException {
        if (!resultElementType.isAssignableFrom(elementType)) {
            throw new IllegalArgumentException(formatMsg("Target element type {} cannot safely store this matrix's runtime element type {}",
                    resultElementType.getTypeName(), elementType.getTypeName()));
        }

        if (!resultElementType.isAssignableFrom(other.elementType)) {
            throw new IllegalArgumentException(formatMsg("Target element type {} cannot safely store the other matrix's runtime element type {}",
                    resultElementType.getTypeName(), other.elementType.getTypeName()));
        }
    }

    /**
     * Combines this matrix with another matrix element-wise using the specified function.
     * The function is applied to corresponding elements at the same positions (i, j) in both matrices.
     * Both matrices must have the same dimensions. The result matrix has the same element type as this matrix.
     * The operation may be performed in parallel for large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     *
     * <p><b>&#9888;&#65039; Runtime element type:</b> because the result reuses this matrix's runtime element type, an {@link ArrayStoreException}
     * is thrown if {@code zipFunction} returns a value that is not assignable to that type. Use
     * {@link #zipWith(Matrix, Throwables.BiFunction, Class)} with an explicit target type to produce a wider or different type.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] {{5, 6}, {7, 8}});
     * Matrix<Integer> sum = m1.zipWith(m2, (a, b) -> a + b);
     * sum.rowCopy(0);   // returns [6, 8]
     * sum.rowCopy(1);   // returns [10, 12]
     *
     * Matrix<Integer> mismatched = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}});
     * m1.zipWith(mismatched, (a, b) -> a + b);   // throws IllegalArgumentException (different shapes)
     * }</pre>
     *
     * @param <B> the element type of the other matrix
     * @param <E> the type of exception that the zip function may throw
     * @param other the other matrix to zip with (must have the same dimensions, must not be {@code null})
     * @param zipFunction the binary function to apply to corresponding elements (must not be {@code null})
     * @return a new matrix with the results of the zip function
     * @throws IllegalArgumentException if {@code other} is {@code null} or its shape differs from this matrix's shape, or if {@code zipFunction}
     *         is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if {@code zipFunction} returns a value that is not assignable to this matrix's runtime element type
     */
    public <B, E extends Exception> Matrix<T> zipWith(final Matrix<B> other, final Throwables.BiFunction<? super T, ? super B, ? extends T, E> zipFunction)
            throws IllegalArgumentException, E, ArrayStoreException {
        checkZipShape(other);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        return zipWithInternal(other, zipFunction, elementType);
    }

    /**
     * Combines this matrix with another matrix element-wise using the specified function.
     * The function can return elements of a different type than the input matrices.
     * The matrices must have the same dimensions. The operation may be performed
     * in parallel for large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * Matrix<Double> m2 = Matrix.wrap(Double.class, new Double[][] {{0.5, 1.0}, {1.5, 2.0}});
     * Matrix<String> result = m1.zipWith(m2, (a, b) -> a + ":" + b, String.class);
     * result.get(0, 0);   // returns "1:0.5"
     * result.get(1, 1);   // returns "4:2.0"
     *
     * Matrix<Double> mismatched = Matrix.wrap(Double.class, new Double[][] {{0.5, 1.0, 1.5}});
     * m1.zipWith(mismatched, (a, b) -> a + ":" + b, String.class);   // throws IllegalArgumentException (different shapes)
     * }</pre>
     *
     * @param <B> the element type of the other matrix
     * @param <R> the element type of the result matrix
     * @param <E> the type of exception that the zip function may throw
     * @param other the other matrix to zip with (must have the same dimensions, must not be {@code null})
     * @param zipFunction the function to apply to corresponding elements (must not be {@code null})
     * @param targetElementType the class of the result element type (must not be {@code null}); primitive scalar classes are normalized to their
     *        wrapper classes
     * @return a new matrix with the results of the zip function
     * @throws IllegalArgumentException if {@code other} is {@code null} or its shape differs from this matrix's shape, if {@code zipFunction} is
     *         {@code null}, if {@code targetElementType} is {@code null} or {@code void.class}, or if adding two array dimensions to
     *         {@code targetElementType} would exceed the JVM limit of 255
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if the {@code zipFunction} result for a visited cell is not assignable to {@code targetElementType} after
     *         primitive scalar normalization
     */
    public <B, R, E extends Exception> Matrix<R> zipWith(final Matrix<B> other, final Throwables.BiFunction<? super T, ? super B, ? extends R, E> zipFunction,
            final Class<R> targetElementType) throws IllegalArgumentException, E, ArrayStoreException {
        checkZipShape(other);
        N.checkArgNotNull(zipFunction, cs.zipFunction);
        N.checkArgNotNull(targetElementType, cs.targetElementType);

        return zipWithInternal(other, zipFunction, normalizeElementType(targetElementType));
    }

    /**
     * Zips two matrices after shape, callback, and result element type have been validated.
     *
     * @param <B> the element type of {@code other}
     * @param <R> the element type of the result matrix
     * @param <E> the exception type thrown by {@code zipFunction}
     * @param other the validated non-{@code null} right-hand matrix of identical shape
     * @param zipFunction the validated non-{@code null} combining function
     * @param resultElementType the validated, normalized result element type
     * @return a newly allocated result matrix
     * @throws IllegalArgumentException if allocating result storage exceeds 255 array dimensions
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if {@code zipFunction} returns a value not assignable to {@code resultElementType}
     */
    private <B, R, E extends Exception> Matrix<R> zipWithInternal(final Matrix<B> other,
            final Throwables.BiFunction<? super T, ? super B, ? extends R, E> zipFunction, final Class<R> resultElementType)
            throws IllegalArgumentException, E, ArrayStoreException {
        final B[][] b = other.a;
        final R[][] result = Matrices.newMatrixArray(rowCount, columnCount, resultElementType);

        if (isEmpty()) {
            return newResult(result, null, columnCount);
        }

        final T[][] rows = a;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final B[] otherRow = b[i];
                    final R[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = zipFunction.apply(row[j], otherRow[j]);
                    }
                }
            });
        } else {
            for (int i = 0, rowLen = rows.length; i < rowLen; i++) {
                final T[] row = rows[i];
                final B[] otherRow = b[i];
                final R[] resultRow = result[i];

                for (int j = 0, cols = row.length; j < cols; j++) {
                    resultRow[j] = zipFunction.apply(row[j], otherRow[j]);
                }
            }
        }

        return newResult(result, null, columnCount);
    }

    /**
     * Combines three matrices element-wise using the specified ternary function.
     * The function is applied to corresponding elements from all three matrices.
     * All matrices must have the same dimensions. The operation may be performed
     * in parallel for large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     *
     * <p><b>&#9888;&#65039; Runtime element type:</b> because the result reuses this matrix's runtime element type, an {@link ArrayStoreException}
     * is thrown if {@code zipFunction} returns a value that is not assignable to that type. Use
     * {@link #zipWith(Matrix, Matrix, Throwables.TriFunction, Class)} with an explicit target type to produce a wider or different type.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] {{5, 6}, {7, 8}});
     * Matrix<Integer> m3 = Matrix.wrap(Integer.class, new Integer[][] {{9, 10}, {11, 12}});
     * Matrix<Integer> result = m1.zipWith(m2, m3, (a, b, c) -> a + b + c);
     * result.rowCopy(0);   // returns [15, 18]
     * result.rowCopy(1);   // returns [21, 24]
     *
     * Matrix<Integer> mismatched = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}});
     * m1.zipWith(m2, mismatched, (a, b, c) -> a + b + c);   // throws IllegalArgumentException (different shapes)
     * }</pre>
     *
     * @param <B> the element type of the second matrix
     * @param <C> the element type of the third matrix
     * @param <E> the type of exception that the zip function may throw
     * @param other the second matrix to zip with (must have the same dimensions, must not be {@code null})
     * @param third the third matrix to zip with (must have the same dimensions, must not be {@code null})
     * @param zipFunction the function to apply to corresponding elements (must not be {@code null})
     * @return a new matrix with the results of the zip function
     * @throws IllegalArgumentException if {@code other} is {@code null} or its shape differs from this matrix's shape, if {@code third} is
     *         {@code null} or its shape differs from this matrix's shape, or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if {@code zipFunction} returns a value that is not assignable to this matrix's runtime element type (use
     *         {@link #zipWith(Matrix, Matrix, Throwables.TriFunction, Class)} with an explicit target type to avoid this)
     */
    public <B, C, E extends Exception> Matrix<T> zipWith(final Matrix<B> other, final Matrix<C> third,
            final Throwables.TriFunction<? super T, ? super B, ? super C, ? extends T, E> zipFunction) throws IllegalArgumentException, E, ArrayStoreException {
        checkZipShape(other, third);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        return zipWithInternal(other, third, zipFunction, elementType);
    }

    /**
     * Combines three matrices element-wise using the specified ternary function.
     * The function can return elements of a different type than the input matrices.
     * All matrices must have the same dimensions. The operation may be performed
     * in parallel for large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * Matrix<String> m2 = Matrix.wrap(String.class, new String[][] {{"a", "b"}, {"c", "d"}});
     * Matrix<Double> m3 = Matrix.wrap(Double.class, new Double[][] {{0.1, 0.2}, {0.3, 0.4}});
     * Matrix<String> result = m1.zipWith(m2, m3, (i, s, d) -> i + s + String.format(java.util.Locale.ROOT, "%.1f", d), String.class);
     * result.get(0, 0);   // returns "1a0.1"
     * result.get(1, 1);   // returns "4d0.4"
     *
     * Matrix<Double> mismatched = Matrix.wrap(Double.class, new Double[][] {{0.1, 0.2, 0.3}});
     * m1.zipWith(m2, mismatched, (i, s, d) -> i + s + d, String.class);   // throws IllegalArgumentException (different shapes)
     * }</pre>
     *
     * @param <B> the element type of the second matrix
     * @param <C> the element type of the third matrix
     * @param <R> the element type of the result matrix
     * @param <E> the type of exception that the zip function may throw
     * @param other the second matrix to zip with (must have the same dimensions, must not be {@code null})
     * @param third the third matrix to zip with (must have the same dimensions, must not be {@code null})
     * @param zipFunction the function to apply to corresponding elements (must not be {@code null})
     * @param targetElementType the class of the result element type (must not be {@code null}); primitive scalar classes are normalized to their
     *        wrapper classes
     * @return a new matrix with the results of the zip function
     * @throws IllegalArgumentException if {@code other} is {@code null} or its shape differs from this matrix's shape, if {@code third} is
     *         {@code null} or its shape differs from this matrix's shape, if {@code zipFunction} is {@code null}, if {@code targetElementType} is
     *         {@code null} or {@code void.class}, or if adding two array dimensions to {@code targetElementType} would exceed the JVM limit of 255
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if the {@code zipFunction} result for a visited cell is not assignable to {@code targetElementType} after
     *         primitive scalar normalization
     */
    public <B, C, R, E extends Exception> Matrix<R> zipWith(final Matrix<B> other, final Matrix<C> third,
            final Throwables.TriFunction<? super T, ? super B, ? super C, ? extends R, E> zipFunction, final Class<R> targetElementType)
            throws IllegalArgumentException, E, ArrayStoreException {
        checkZipShape(other, third);
        N.checkArgNotNull(zipFunction, cs.zipFunction);
        N.checkArgNotNull(targetElementType, cs.targetElementType);

        return zipWithInternal(other, third, zipFunction, normalizeElementType(targetElementType));
    }

    /**
     * Zips three matrices after shape, callback, and result element type have been validated.
     *
     * @param <B> the element type of {@code other}
     * @param <C> the element type of {@code third}
     * @param <R> the element type of the result matrix
     * @param <E> the exception type thrown by {@code zipFunction}
     * @param other the validated non-{@code null} second matrix of identical shape
     * @param third the validated non-{@code null} third matrix of identical shape
     * @param zipFunction the validated non-{@code null} combining function
     * @param resultElementType the validated, normalized result element type
     * @return a newly allocated result matrix
     * @throws IllegalArgumentException if allocating result storage exceeds 255 array dimensions
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if {@code zipFunction} returns a value not assignable to {@code resultElementType}
     */
    private <B, C, R, E extends Exception> Matrix<R> zipWithInternal(final Matrix<B> other, final Matrix<C> third,
            final Throwables.TriFunction<? super T, ? super B, ? super C, ? extends R, E> zipFunction, final Class<R> resultElementType)
            throws IllegalArgumentException, E, ArrayStoreException {
        final B[][] b = other.a;
        final C[][] c = third.a;
        final R[][] result = Matrices.newMatrixArray(rowCount, columnCount, resultElementType);

        if (isEmpty()) {
            return newResult(result, null, columnCount);
        }

        final T[][] rows = a;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final B[] otherRow = b[i];
                    final C[] thirdRow = c[i];
                    final R[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = zipFunction.apply(row[j], otherRow[j], thirdRow[j]);
                    }
                }
            });
        } else {
            for (int i = 0, rowLen = rows.length; i < rowLen; i++) {
                final T[] row = rows[i];
                final B[] otherRow = b[i];
                final C[] thirdRow = c[i];
                final R[] resultRow = result[i];

                for (int j = 0, cols = row.length; j < cols; j++) {
                    resultRow[j] = zipFunction.apply(row[j], otherRow[j], thirdRow[j]);
                }
            }
        }

        return newResult(result, null, columnCount);
    }

    /**
     * Validates one operand before a zip callback is invoked.
     *
     * @param other the second matrix
     * @throws IllegalArgumentException if {@code other} is null or its shape differs from this matrix
     */
    private void checkZipShape(final Matrix<?> other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(Matrices.isSameShape(this, other), "Cannot zip matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);
    }

    /**
     * Validates each zip operand fully before checking the following operand.
     *
     * @param other the second matrix
     * @param third the third matrix
     * @throws IllegalArgumentException if {@code other} or {@code third} is null or has a shape different from this matrix, checking {@code
     *         other} first
     */
    private void checkZipShape(final Matrix<?> other, final Matrix<?> third) throws IllegalArgumentException {
        checkZipShape(other);
        N.checkArgNotNull(third, cs.third);
        N.checkArgument(Matrices.isSameShape(this, third), "Cannot zip matrices with different shapes: this is {}x{} but third is {}x{}", rowCount, columnCount,
                third.rowCount, third.columnCount);
    }

    /**
     * Returns the {@code min(rowCount, columnCount)} elements on the main diagonal.
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does
     * not snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.mainDiagonalStream().toArray();   // returns [1, 5, 9]
     *
     * Matrix<Integer> empty = Matrix.empty(Integer.class);
     * empty.mainDiagonalStream().count();      // returns 0 (empty stream)
     *
     * Matrix<Integer> rectangular = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.mainDiagonalStream().toList(); // returns [1, 5]
     * }</pre>
     *
     * @return a {@link Stream} of diagonal elements from top-left to bottom-right, or an empty stream if the matrix is empty
     */
    @Override
    public Stream<T> mainDiagonalStream() {
        if (isEmpty()) {
            return Stream.empty();
        }

        return mainDiagonalStream(a, diagonalLength(), elementType);
    }

    /**
     * Static helper for {@link #mainDiagonalStream()} so the returned iterator never captures {@code Matrix.this}
     * and clears its backing-row reference once exhausted.
     */
    private static <T> Stream<T> mainDiagonalStream(final T[][] backingRows, final int toIndex, final Class<T> elementType) {
        return Stream.of(new RowsBackedObjIterator<T, T>(backingRows) {
            private int cursor = 0;

            @Override
            public boolean hasNext() {
                return cursor < toIndex;
            }

            /**
             * {@inheritDoc}
             * @throws NoSuchElementException if no elements remain in this iterator
             */
            @Override
            public T next() throws NoSuchElementException {
                if (cursor >= toIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final T result = rows[cursor][cursor];

                if (++cursor >= toIndex) {
                    rows = null;
                }

                return result;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0) {
                    return;
                }

                if (n < toIndex - cursor) {
                    cursor += (int) n;
                } else {
                    cursor = toIndex;
                    rows = null;
                }
            }

            @Override
            protected boolean advanceReportingEnd(final long n) {
                if (n <= 0) {
                    return false;
                }

                final int remaining = toIndex - cursor;
                final boolean pastEnd = n > remaining;

                if (n < remaining) {
                    cursor += (int) n;
                } else {
                    cursor = toIndex;
                    rows = null;
                }

                return pastEnd;
            }

            @Override
            public long count() {
                final long remaining = toIndex - cursor;
                cursor = toIndex;
                rows = null;
                return remaining;
            }

            @Override
            public List<T> toList() {
                final int len = toIndex - cursor;
                final List<T> list = new ArrayList<>(len);
                final T[][] localRows = rows;

                while (cursor < toIndex) {
                    list.add(localRows[cursor][cursor]);
                    cursor++;
                }

                rows = null;
                return list;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <A> A[] toArray(A[] c) throws NullPointerException, ArrayStoreException {
                if (c == null) {
                    throw new NullPointerException();
                }

                final int len = toIndex - cursor;
                final T[][] localRows = rows;

                if (c.length < len) {
                    checkDestinationElementAssignable(c, elementType, localRows[cursor][cursor]);
                    c = newDestinationArray(c, len);
                }

                // If c aliases backing row localRows[r] (r >= startCursor), step k = r - startCursor <= r writes c[0..k - 1]
                // before reading localRows[r][r] == c[r], so no unread diagonal element can be overwritten and no snapshot is needed.
                for (int k = 0; k < len; k++) {
                    c[k] = (A) localRows[cursor][cursor];
                    cursor++;
                }

                rows = null;

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }
        });
    }

    /**
     * Returns the {@code min(rowCount, columnCount)} elements on the anti-diagonal,
     * starting at the upper-right corner.
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does
     * not snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.antiDiagonalStream().toArray();   // returns [3, 5, 7]
     *
     * Matrix<Integer> empty = Matrix.empty(Integer.class);
     * empty.antiDiagonalStream().count();      // returns 0 (empty stream)
     *
     * Matrix<Integer> rectangular = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.antiDiagonalStream().toList(); // returns [3, 5]
     * }</pre>
     *
     * @return a {@link Stream} of anti-diagonal elements from top-right to bottom-left, or an empty stream if the matrix is empty
     */
    @Override
    public Stream<T> antiDiagonalStream() {
        if (isEmpty()) {
            return Stream.empty();
        }

        return antiDiagonalStream(a, diagonalLength(), columnCount, elementType, arrayType);
    }

    /**
     * Static helper for {@link #antiDiagonalStream()} so the returned iterator never captures {@code Matrix.this}
     * and clears its backing-row reference once exhausted.
     */
    private static <T> Stream<T> antiDiagonalStream(final T[][] backingRows, final int toIndex, final int cols, final Class<T> elementType,
            final Class<T[]> rowType) {
        return Stream.of(new RowsBackedObjIterator<T, T>(backingRows) {
            private int cursor = 0;

            @Override
            public boolean hasNext() {
                return cursor < toIndex;
            }

            /**
             * {@inheritDoc}
             * @throws NoSuchElementException if no elements remain in this iterator
             */
            @Override
            public T next() throws NoSuchElementException {
                if (cursor >= toIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final T result = rows[cursor][cols - cursor - 1];

                if (++cursor >= toIndex) {
                    rows = null;
                }

                return result;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0) {
                    return;
                }

                if (n < toIndex - cursor) {
                    cursor += (int) n;
                } else {
                    cursor = toIndex;
                    rows = null;
                }
            }

            @Override
            protected boolean advanceReportingEnd(final long n) {
                if (n <= 0) {
                    return false;
                }

                final int remaining = toIndex - cursor;
                final boolean pastEnd = n > remaining;

                if (n < remaining) {
                    cursor += (int) n;
                } else {
                    cursor = toIndex;
                    rows = null;
                }

                return pastEnd;
            }

            @Override
            public long count() {
                final long remaining = toIndex - cursor;
                cursor = toIndex;
                rows = null;
                return remaining;
            }

            @Override
            public List<T> toList() {
                final int len = toIndex - cursor;
                final List<T> list = new ArrayList<>(len);
                final T[][] localRows = rows;

                while (cursor < toIndex) {
                    list.add(localRows[cursor][cols - cursor - 1]);
                    cursor++;
                }

                rows = null;
                return list;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <A> A[] toArray(A[] c) throws NullPointerException, ArrayStoreException {
                if (c == null) {
                    throw new NullPointerException();
                }

                final int len = toIndex - cursor;
                final T[][] localRows = rows;

                if (c.length < len) {
                    checkDestinationElementAssignable(c, elementType, localRows[cursor][cols - cursor - 1]);
                    c = newDestinationArray(c, len);
                } else if (len > 0 && c.length == cols && rowType.isInstance(c)) {
                    // Rows have distinct identities and each is read at most once along the anti-diagonal, so c can
                    // alias at most one remaining row localRows[r] and read at most one cell from it (at step r - cursor).
                    // Save that single cell and split the copy around that step instead of allocating an O(len)
                    // snapshot, advancing cursor after each store so ArrayStoreException leaves cursor exact.
                    final int startCursor = cursor;

                    for (int r = startCursor; r < toIndex; r++) {
                        if (localRows[r] == c) {
                            final int aliasStep = r - startCursor;
                            final T saved = localRows[r][cols - r - 1];

                            for (int k = 0; k < aliasStep; k++) {
                                c[k] = (A) localRows[cursor][cols - cursor - 1];
                                cursor++;
                            }

                            c[aliasStep] = (A) saved;
                            cursor++;

                            for (int k = aliasStep + 1; k < len; k++) {
                                c[k] = (A) localRows[cursor][cols - cursor - 1];
                                cursor++;
                            }

                            rows = null;

                            if (c.length > len) {
                                c[len] = null;
                            }

                            return c;
                        }
                    }
                }

                for (int k = 0; k < len; k++) {
                    c[k] = (A) localRows[cursor][cols - cursor - 1];
                    cursor++;
                }

                rows = null;

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }
        });
    }

    /**
     * Returns a stream of all elements in row-major order.
     * Elements are streamed row by row from left to right, starting from the
     * top-left corner and proceeding to the bottom-right corner.
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does
     * not snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * matrix.rowMajorStream().toArray();   // returns [1, 2, 3, 4]
     *
     * Matrix<Integer> empty = Matrix.empty(Integer.class);
     * empty.rowMajorStream().count();      // returns 0 (empty stream)
     * }</pre>
     *
     * @return a {@link Stream} of all elements in row-major order, or an empty stream if the matrix is empty
     */
    @Override
    public Stream<T> rowMajorStream() {
        return rowMajorStream(0, rowCount);
    }

    /**
     * Returns a stream of elements from a range of rows in row-major order.
     * Elements are streamed row by row from left to right within the specified row range.
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does
     * not snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}, {5, 6}});
     * matrix.rowMajorStream(1, 3).toArray();   // returns [3, 4, 5, 6]
     * matrix.rowMajorStream(0, 2).toArray();   // returns [1, 2, 3, 4]
     * matrix.rowMajorStream(0, 5);             // throws IndexOutOfBoundsException
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @return a {@link Stream} of elements from the specified row range, or an empty stream if the matrix is empty or the range is empty
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount}, or {@code fromRowIndex > toRowIndex}
     */
    @Override
    public Stream<T> rowMajorStream(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (isEmpty() || fromRowIndex == toRowIndex) {
            return Stream.empty();
        }

        return rowMajorStream(a, fromRowIndex, toRowIndex, columnCount, elementType);
    }

    /**
     * Static helper for {@link #rowMajorStream(int, int)} so the returned iterator never captures {@code Matrix.this}
     * and clears its backing-row reference once exhausted.
     */
    private static <T> Stream<T> rowMajorStream(final T[][] backingRows, final int fromRowIndex, final int toRowIndex, final int cols,
            final Class<T> elementType) {
        return Stream.of(new RowsBackedObjIterator<T, T>(backingRows) {
            private int i = fromRowIndex;
            private int j = 0;

            private long remaining() {
                return (long) (toRowIndex - i) * cols - j;
            }

            @Override
            public boolean hasNext() {
                return i < toRowIndex;
            }

            /**
             * {@inheritDoc}
             * @throws NoSuchElementException if no elements remain in this iterator
             */
            @Override
            public T next() throws NoSuchElementException {
                if (i >= toRowIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final T result = rows[i][j++];

                if (j >= cols) {
                    j = 0;

                    if (++i >= toRowIndex) {
                        rows = null;
                    }
                }

                return result;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0) {
                    return;
                }

                if (n >= (long) (toRowIndex - i) * cols - j) {
                    i = toRowIndex;
                    j = 0;
                    rows = null;
                } else {
                    final long offset = n + j;
                    i += (int) (offset / cols);
                    j = (int) (offset % cols);
                }
            }

            @Override
            protected boolean advanceReportingEnd(final long n) {
                if (n <= 0) {
                    return false;
                }

                final long rem = remaining();
                final boolean pastEnd = n > rem;

                if (n >= rem) {
                    i = toRowIndex;
                    j = 0;
                    rows = null;
                } else {
                    final long offset = n + j;
                    i += (int) (offset / cols);
                    j = (int) (offset % cols);
                }

                return pastEnd;
            }

            @Override
            public long count() {
                final long remaining = remaining();
                i = toRowIndex;
                j = 0;
                rows = null;
                return remaining;
            }

            /**
             * {@inheritDoc}
             *
             * @throws IllegalStateException if the number of remaining elements exceeds {@link Integer#MAX_VALUE};
             *         no elements are consumed
             */
            @Override
            public List<T> toList() throws IllegalStateException {
                final int len = toArrayLength(remaining());
                final List<T> list = new ArrayList<>(len);
                final T[][] localRows = rows;

                if (cols >= MIN_ROW_ARRAYCOPY_LENGTH && cols <= MAX_BULK_ADD_ROW_LENGTH) {
                    if (i < toRowIndex && j > 0) {
                        final T[] row = localRows[i];

                        for (int col = j; col < cols; col++) {
                            list.add(row[col]);
                        }

                        i++;
                        j = 0;
                    }

                    while (i < toRowIndex) {
                        list.addAll(java.util.Arrays.asList(localRows[i]));
                        i++;
                    }
                } else {
                    while (i < toRowIndex) {
                        final T[] row = localRows[i];

                        for (int col = j; col < cols; col++) {
                            list.add(row[col]);
                        }

                        i++;
                        j = 0;
                    }
                }

                rows = null;
                return list;
            }

            /**
             * {@inheritDoc}
             *
             * @throws IllegalStateException if more than {@code Integer.MAX_VALUE} elements remain; no elements are consumed
             * @throws NullPointerException if {@code c} is {@code null}; no elements are consumed
             * @throws ArrayStoreException if a remaining element cannot be stored in {@code c}; elements copied before the failure remain
             *         consumed
             */
            @Override
            @SuppressWarnings("unchecked")
            public <A> A[] toArray(A[] c) throws IllegalStateException, NullPointerException, ArrayStoreException {
                // count() is terminal for ObjIteratorEx, so computing the destination size must
                // not call it before the remaining elements are copied.
                final int len = toArrayLength(remaining());

                // State before argument, as the throws clause orders them: a too-large remainder throws
                // IllegalStateException even for a null array.
                if (c == null) {
                    throw new NullPointerException();
                }

                final T[][] localRows = rows;

                if (c.length < len) {
                    checkDestinationElementAssignable(c, elementType, localRows[i][j]);
                    c = newDestinationArray(c, len);
                }

                // If c aliases a backing row, c.length == cols >= len forces at most one row to remain
                // (since 0 <= j < cols implies >= 2 remaining rows have > cols elements), so both
                // System.arraycopy and the forward element loop (k <= j) are alias-safe without snapshotting.
                // Narrow matrices: a flat element loop. A per-row isAssignableFrom + arraycopy measured ~7x slower
                // on 2_000_000 x 1, and even a per-row element loop is ~1.5x slower there, because the per-row
                // overhead is paid for every one or two elements. The local cursor advances only after each
                // successful store and is written back in finally, so an ArrayStoreException leaves the failing
                // element unconsumed.
                if (cols < MIN_ROW_ARRAYCOPY_LENGTH) {
                    int rowIndex = i;
                    int columnIndex = j;

                    try {
                        for (int k = 0; k < len; k++) {
                            c[k] = (A) localRows[rowIndex][columnIndex];

                            if (++columnIndex >= cols) {
                                rowIndex++;
                                columnIndex = 0;
                            }
                        }
                    } finally {
                        i = rowIndex;
                        j = columnIndex;

                        if (rowIndex >= toRowIndex) {
                            rows = null;
                        }
                    }

                    if (c.length > len) {
                        c[len] = null;
                    }

                    return c;
                }

                final Class<?> destComponentType = c.getClass().getComponentType();
                Class<?> lastRowType = null;
                boolean lastRowTypeStorable = false;
                int k = 0;

                while (i < toRowIndex) {
                    final T[] row = localRows[i];
                    final int count = cols - j;

                    // Bulk-copy rows long enough to amortize the type check and arraycopy setup. The storability
                    // verdict is cached per row class, since rows normally share one runtime type.
                    if (count >= MIN_ROW_ARRAYCOPY_LENGTH) {
                        final Class<?> rowType = row.getClass();

                        if (rowType != lastRowType) {
                            lastRowType = rowType;
                            lastRowTypeStorable = destComponentType.isAssignableFrom(rowType.getComponentType());
                        }

                        if (lastRowTypeStorable) {
                            System.arraycopy(row, j, c, k, count);
                            k += count;
                            i++;
                            j = 0;
                            continue;
                        }
                    }

                    // Element loop: the cursor advances only after each successful store, so an
                    // ArrayStoreException leaves the failing element unconsumed.
                    while (j < cols) {
                        c[k] = (A) row[j];
                        k++;
                        j++;
                    }

                    i++;
                    j = 0;
                }

                rows = null;

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }
        });
    }

    /**
     * Returns a stream of all elements in column-major order.
     * Elements are streamed column by column from top to bottom, starting from
     * the leftmost column and proceeding to the rightmost column.
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does
     * not snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * matrix.columnMajorStream().toArray();   // returns [1, 3, 2, 4]
     *
     * Matrix<Integer> empty = Matrix.empty(Integer.class);
     * empty.columnMajorStream().count();      // returns 0 (empty stream)
     * }</pre>
     *
     * @return a {@link Stream} of all elements in column-major order, or an empty stream if the matrix is empty
     */
    @Override
    public Stream<T> columnMajorStream() {
        return columnMajorStream(0, columnCount);
    }

    /**
     * Returns a stream of elements from a range of columns in column-major order.
     * Elements are streamed column by column from top to bottom within the specified column range.
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does
     * not snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.columnMajorStream(1, 3).toArray();   // returns [2, 5, 3, 6]
     * matrix.columnMajorStream(0, 2).toArray();   // returns [1, 4, 2, 5]
     * matrix.columnMajorStream(0, 5);             // throws IndexOutOfBoundsException
     * }</pre>
     *
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a {@link Stream} of elements from the specified column range, or an empty stream if the matrix is empty or the range is empty
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount}, or {@code fromColumnIndex >
     *         toColumnIndex}
     */
    @Override
    public Stream<T> columnMajorStream(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (isEmpty() || fromColumnIndex == toColumnIndex) {
            return Stream.empty();
        }

        return columnMajorStream(a, rowCount, columnCount, fromColumnIndex, toColumnIndex, elementType, arrayType);
    }

    /**
     * Static helper for {@link #columnMajorStream(int, int)} so the returned iterator never captures {@code Matrix.this}
     * and clears its backing-row reference once exhausted.
     */
    private static <T> Stream<T> columnMajorStream(final T[][] backingRows, final int rowsLen, final int cols, final int fromColumnIndex,
            final int toColumnIndex, final Class<T> elementType, final Class<T[]> rowType) {
        return Stream.of(new RowsBackedObjIterator<T, T>(backingRows) {
            private int i = 0;
            private int j = fromColumnIndex;

            private long remaining() {
                return (long) (toColumnIndex - j) * rowsLen - i;
            }

            @Override
            public boolean hasNext() {
                return j < toColumnIndex;
            }

            /**
             * {@inheritDoc}
             * @throws NoSuchElementException if no elements remain in this iterator
             */
            @Override
            public T next() throws NoSuchElementException {
                if (j >= toColumnIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final T result = rows[i++][j];

                if (i >= rowsLen) {
                    i = 0;

                    if (++j >= toColumnIndex) {
                        rows = null;
                    }
                }

                return result;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0) {
                    return;
                }

                if (n >= (long) (toColumnIndex - j) * rowsLen - i) {
                    i = 0;
                    j = toColumnIndex;
                    rows = null;
                } else {
                    final long offset = n + i;
                    i = (int) (offset % rowsLen);
                    j += (int) (offset / rowsLen);
                }
            }

            @Override
            protected boolean advanceReportingEnd(final long n) {
                if (n <= 0) {
                    return false;
                }

                final long rem = remaining();
                final boolean pastEnd = n > rem;

                if (n >= rem) {
                    i = 0;
                    j = toColumnIndex;
                    rows = null;
                } else {
                    final long offset = n + i;
                    i = (int) (offset % rowsLen);
                    j += (int) (offset / rowsLen);
                }

                return pastEnd;
            }

            @Override
            public long count() {
                final long remaining = remaining();
                i = 0;
                j = toColumnIndex;
                rows = null;
                return remaining;
            }

            /**
             * {@inheritDoc}
             *
             * @throws IllegalStateException if the number of remaining elements exceeds {@link Integer#MAX_VALUE};
             *         no elements are consumed
             */
            @Override
            public List<T> toList() throws IllegalStateException {
                final int len = toArrayLength(remaining());
                final List<T> list = new ArrayList<>(len);
                final T[][] localRows = rows;
                int rowIndex = i;
                int colIndex = j;

                try {
                    while (colIndex < toColumnIndex) {
                        for (int row = rowIndex; row < rowsLen; row++) {
                            list.add(localRows[row][colIndex]);
                        }

                        rowIndex = 0;
                        colIndex++;
                    }
                } finally {
                    i = rowIndex;
                    j = colIndex;

                    if (colIndex >= toColumnIndex) {
                        rows = null;
                    }
                }

                return list;
            }

            /**
             * {@inheritDoc}
             *
             * <p>If the destination is a live backing row, all remaining values are collected before
             * writing to it so that an earlier write cannot change a later source value.</p>
             *
             * @throws IllegalStateException if more than {@code Integer.MAX_VALUE} elements remain; no elements are consumed
             * @throws NullPointerException if {@code c} is {@code null}; no elements are consumed
             * @throws ArrayStoreException if a remaining element cannot be stored in {@code c}; elements copied before the failure remain
             *         consumed
             */
            @Override
            @SuppressWarnings("unchecked")
            public <A> A[] toArray(A[] c) throws IllegalStateException, NullPointerException, ArrayStoreException {
                // count() is terminal for ObjIteratorEx, so computing the destination size must
                // not call it before the remaining elements are copied.
                final int len = toArrayLength(remaining());

                // State before argument, as the throws clause orders them: a too-large remainder throws
                // IllegalStateException even for a null array.
                if (c == null) {
                    throw new NullPointerException();
                }

                final T[][] localRows = rows;

                if (c.length < len) {
                    checkDestinationElementAssignable(c, elementType, localRows[i][j]);
                    c = newDestinationArray(c, len);
                } else if (len > 0 && c.length == cols && rowType.isInstance(c)) {
                    // When len < rowsLen, traversal is necessarily in the final column (rows [i, rowsLen));
                    // otherwise every row in [0, rowsLen) is visited. Scan only the visited row range.
                    final int aliasScanStart = len < rowsLen ? i : 0;

                    for (int r = aliasScanStart; r < rowsLen; r++) {
                        if (localRows[r] == c) {
                            final Object[] tmp = new Object[len];
                            int srcRow = i;
                            int srcCol = j;

                            for (int k = 0; k < len; k++) {
                                tmp[k] = localRows[srcRow][srcCol];

                                if (++srcRow >= rowsLen) {
                                    srcRow = 0;
                                    srcCol++;
                                }
                            }

                            int rowIndex = i;
                            int colIndex = j;

                            try {
                                for (int k = 0; k < len; k++) {
                                    c[k] = (A) tmp[k];

                                    if (++rowIndex >= rowsLen) {
                                        rowIndex = 0;
                                        colIndex++;
                                    }
                                }
                            } finally {
                                i = rowIndex;
                                j = colIndex;

                                if (colIndex >= toColumnIndex) {
                                    rows = null;
                                }
                            }

                            if (c.length > len) {
                                c[len] = null;
                            }

                            return c;
                        }
                    }
                }

                if (len > 0 && c.getClass().getComponentType().isAssignableFrom(elementType)) {
                    // Every cell is an instance of elementType (or null), so ArrayStoreException cannot occur here.
                    int k = 0;
                    int colStart = j;

                    if (i > 0) {
                        for (int row = i; row < rowsLen; row++) {
                            c[k++] = (A) localRows[row][colStart];
                        }

                        colStart++;
                    }

                    final int fullCols = toColumnIndex - colStart;

                    if (rowsLen == 1) {
                        if (fullCols > 0) {
                            System.arraycopy(localRows[0], colStart, c, k, fullCols);
                        }
                    } else if (shouldTileTranspose(rowsLen, fullCols)) {
                        // Strip-mine columns outer and rows inner in 32x32 tiles so source row slices and the 32
                        // active write cache lines in c stay L1-resident across wide or tall matrices.
                        for (int col0 = colStart; col0 < toColumnIndex;) {
                            final int colEnd = toColumnIndex - col0 > TRANSPOSE_TILE_SIZE ? col0 + TRANSPOSE_TILE_SIZE : toColumnIndex;

                            for (int row0 = 0; row0 < rowsLen;) {
                                final int rowEnd = rowsLen - row0 > TRANSPOSE_TILE_SIZE ? row0 + TRANSPOSE_TILE_SIZE : rowsLen;

                                for (int row = row0; row < rowEnd; row++) {
                                    final T[] srcRow = localRows[row];
                                    int dstIdx = k + row;

                                    for (int col = col0; col < colEnd; col++, dstIdx += rowsLen) {
                                        c[dstIdx] = (A) srcRow[col];
                                    }
                                }

                                row0 = rowEnd;
                            }

                            k += (colEnd - col0) * rowsLen;
                            col0 = colEnd;
                        }
                    } else {
                        for (int col = colStart; col < toColumnIndex; col++) {
                            for (int row = 0; row < rowsLen; row++) {
                                c[k++] = (A) localRows[row][col];
                            }
                        }
                    }

                    i = 0;
                    j = toColumnIndex;
                    rows = null;
                } else {
                    int rowIndex = i;
                    int colIndex = j;

                    try {
                        for (int k = 0; k < len; k++) {
                            c[k] = (A) localRows[rowIndex][colIndex];

                            if (++rowIndex >= rowsLen) {
                                rowIndex = 0;
                                colIndex++;
                            }
                        }
                    } finally {
                        i = rowIndex;
                        j = colIndex;

                        if (colIndex >= toColumnIndex) {
                            rows = null;
                        }
                    }
                }

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }
        });
    }

    /**
     * Returns a stream of streams, where each inner stream represents a row.
     * The outer stream iterates over rows from top to bottom, and each inner stream
     * provides the elements of that row from left to right.
     *
     * <p>This yields one stream per row. To instead stream the elements of a single row as one
     * flat stream, use {@link #rowMajorStream(int, int) rowMajorStream(rowIndex, rowIndex + 1)}.</p>
     *
     * <p>Each inner stream binds to the backing row selected when that inner stream is produced.
     * Later row swaps do not retarget an already produced row stream; cell changes in its backing
     * row remain visible until the corresponding elements are consumed.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}, {5, 6}});
     * matrix.rowStreams().count();                              // returns 3 (one inner stream per row)
     * matrix.rowStreams().map(Stream::toList).toList().get(0);  // returns [1, 2]
     *
     * Matrix<Integer> empty = Matrix.empty(Integer.class);
     * empty.rowStreams().count();                              // returns 0
     * }</pre>
     *
     * @return one inner stream per logical row; an {@code N x 0} matrix therefore returns
     *         {@code N} empty inner streams
     * @see #rowMajorStream(int, int)
     */
    @Override
    public Stream<Stream<T>> rowStreams() {
        return rowStreams(0, rowCount);
    }

    /**
     * Returns a stream of streams for a range of rows.
     * The outer stream iterates over rows in the specified range, and each inner stream
     * provides the elements of that row from left to right.
     *
     * <p>Each inner stream binds to the backing row selected when that inner stream is produced.
     * Later row swaps do not retarget an already produced row stream; cell changes in its backing
     * row remain visible until the corresponding elements are consumed.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}, {5, 6}});
     * matrix.rowStreams(1, 3).count();                              // returns 2 (rows 1 and 2)
     * matrix.rowStreams(1, 3).map(Stream::toList).toList().get(0);  // returns [3, 4]
     * matrix.rowStreams(0, 5);                                      // throws IndexOutOfBoundsException
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @return a {@link Stream} of row streams for the specified range, with one inner stream per row
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount}, or {@code fromRowIndex > toRowIndex}
     */
    @Override
    public Stream<Stream<T>> rowStreams(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex) {
            return Stream.empty();
        }

        if (columnCount == 0) {
            @SuppressWarnings({ "rawtypes", "unchecked" })
            final Class<Stream<T>> streamClass = (Class) Stream.class;
            return emptyInnerStreams(toRowIndex - fromRowIndex, streamClass, Stream::empty);
        }

        return rowStreams(a, fromRowIndex, toRowIndex);
    }

    /**
     * Static helper for {@link #rowStreams(int, int)} on positive-column matrices so the returned iterator
     * never captures {@code Matrix.this} and clears its backing-row reference once exhausted.
     */
    private static <T> Stream<Stream<T>> rowStreams(final T[][] backingRows, final int fromRowIndex, final int toRowIndex) {
        return Stream.of(new RowsBackedObjIterator<T, Stream<T>>(backingRows) {
            private int cursor = fromRowIndex;

            @Override
            public boolean hasNext() {
                return cursor < toRowIndex;
            }

            /**
             * {@inheritDoc}
             * @throws NoSuchElementException if no elements remain in this iterator
             */
            @Override
            public Stream<T> next() throws NoSuchElementException {
                if (cursor >= toRowIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final Stream<T> result = Stream.of(rows[cursor++]);

                if (cursor >= toRowIndex) {
                    rows = null;
                }

                return result;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0) {
                    return;
                }

                if (n < toRowIndex - cursor) {
                    cursor += (int) n;
                } else {
                    cursor = toRowIndex;
                    rows = null;
                }
            }

            @Override
            protected boolean advanceReportingEnd(final long n) {
                if (n <= 0) {
                    return false;
                }

                final int remaining = toRowIndex - cursor;
                final boolean pastEnd = n > remaining;

                if (n < remaining) {
                    cursor += (int) n;
                } else {
                    cursor = toRowIndex;
                    rows = null;
                }

                return pastEnd;
            }

            @Override
            public long count() {
                final long remaining = toRowIndex - cursor;
                cursor = toRowIndex;
                rows = null;
                return remaining;
            }

            @Override
            public List<Stream<T>> toList() {
                final int len = toRowIndex - cursor;
                final List<Stream<T>> list = new ArrayList<>(len);
                final T[][] localRows = rows;

                while (cursor < toRowIndex) {
                    list.add(Stream.of(localRows[cursor++]));
                }

                rows = null;
                return list;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <A> A[] toArray(A[] c) throws NullPointerException, ArrayStoreException {
                final int len = toRowIndex - cursor;
                final T[][] localRows = rows;
                c = prepareStreamArray(c, len, Stream.class, () -> Stream.of(localRows[cursor]));

                for (int k = 0; k < len; k++) {
                    c[k] = (A) Stream.of(localRows[cursor++]);
                }

                rows = null;

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }
        });
    }

    /**
     * Returns a stream of streams, where each inner stream represents a column.
     * The outer stream iterates over columns from left to right, and each inner stream
     * provides the elements of that column from top to bottom.
     *
     * <p>This yields one stream per column. To instead stream the elements of a single column as one
     * flat stream, use {@link #columnMajorStream(int, int) columnMajorStream(columnIndex, columnIndex + 1)}.</p>
     *
     * <p>Each inner stream reads its column from this matrix as it is consumed, so cell changes
     * and row swaps made before an element is read are visible. No cell values are snapshotted.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.columnStreams().count();                              // returns 3 (one inner stream per column)
     * matrix.columnStreams().map(Stream::toList).toList().get(0);  // returns [1, 4]
     *
     * Matrix<Integer> zeroByThree = Matrix.empty(Integer.class, 3);
     * zeroByThree.columnStreams().count();                        // returns 3 (three empty inner streams)
     * }</pre>
     *
     * @return one inner stream per logical column; a {@code 0 x N} matrix therefore returns
     *         {@code N} empty inner streams
     * @see #columnMajorStream(int, int)
     */
    @Override
    public Stream<Stream<T>> columnStreams() {
        return columnStreams(0, columnCount);
    }

    /**
     * Returns a stream of streams for a range of columns.
     * The outer stream iterates over columns in the specified range, and each inner stream
     * provides the elements of that column from top to bottom.
     *
     * <p>Each inner stream reads its column from this matrix as it is consumed, so cell changes
     * and row swaps made before an element is read are visible. No cell values are snapshotted.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.columnStreams(1, 3).count();                              // returns 2 (columns 1 and 2)
     * matrix.columnStreams(1, 3).map(Stream::toList).toList().get(0);  // returns [2, 5]
     * matrix.columnStreams(0, 5);                                      // throws IndexOutOfBoundsException
     * }</pre>
     *
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @return one inner stream per column in the specified range, including empty inner streams
     *         when this matrix has zero rows
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount}, or {@code fromColumnIndex >
     *         toColumnIndex}
     */
    @Override
    public Stream<Stream<T>> columnStreams(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex) {
            return Stream.empty();
        }

        if (rowCount == 0) {
            @SuppressWarnings({ "rawtypes", "unchecked" })
            final Class<Stream<T>> streamClass = (Class) Stream.class;
            return emptyInnerStreams(toColumnIndex - fromColumnIndex, streamClass, Stream::empty);
        }

        return columnStreams(a, rowCount, columnCount, fromColumnIndex, toColumnIndex, elementType, arrayType);
    }

    /**
     * Static helper for {@link #columnStreams(int, int)} on positive-row matrices so the returned iterator
     * never captures {@code Matrix.this} and clears its backing-row reference once exhausted.
     */
    private static <T> Stream<Stream<T>> columnStreams(final T[][] backingRows, final int rowsLen, final int cols, final int fromColumnIndex,
            final int toColumnIndex, final Class<T> elementType, final Class<T[]> rowType) {
        return Stream.of(new RowsBackedObjIterator<T, Stream<T>>(backingRows) {
            private int cursor = fromColumnIndex;

            @Override
            public boolean hasNext() {
                return cursor < toColumnIndex;
            }

            /**
             * {@inheritDoc}
             * @throws NoSuchElementException if no elements remain in this iterator
             */
            @Override
            public Stream<T> next() throws NoSuchElementException {
                if (cursor >= toColumnIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final Stream<T> result = columnStream(rows, rowsLen, cols, cursor++, elementType, rowType);

                if (cursor >= toColumnIndex) {
                    rows = null;
                }

                return result;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0) {
                    return;
                }

                if (n < toColumnIndex - cursor) {
                    cursor += (int) n;
                } else {
                    cursor = toColumnIndex;
                    rows = null;
                }
            }

            @Override
            protected boolean advanceReportingEnd(final long n) {
                if (n <= 0) {
                    return false;
                }

                final int remaining = toColumnIndex - cursor;
                final boolean pastEnd = n > remaining;

                if (n < remaining) {
                    cursor += (int) n;
                } else {
                    cursor = toColumnIndex;
                    rows = null;
                }

                return pastEnd;
            }

            @Override
            public long count() {
                final long remaining = toColumnIndex - cursor;
                cursor = toColumnIndex;
                rows = null;
                return remaining;
            }

            @Override
            public List<Stream<T>> toList() {
                final int len = toColumnIndex - cursor;
                final List<Stream<T>> list = new ArrayList<>(len);
                final T[][] localRows = rows;

                while (cursor < toColumnIndex) {
                    list.add(columnStream(localRows, rowsLen, cols, cursor++, elementType, rowType));
                }

                rows = null;
                return list;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <A> A[] toArray(A[] c) throws NullPointerException, ArrayStoreException {
                final int len = toColumnIndex - cursor;
                final T[][] localRows = rows;
                c = prepareStreamArray(c, len, Stream.class, () -> columnStream(localRows, rowsLen, cols, cursor, elementType, rowType));

                for (int k = 0; k < len; k++) {
                    c[k] = (A) columnStream(localRows, rowsLen, cols, cursor++, elementType, rowType);
                }

                rows = null;

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }
        });
    }

    /**
     * Returns a live stream of the elements in a single non-empty column without capturing {@code Matrix.this},
     * clearing its backing-row reference once exhausted.
     */
    private static <T> Stream<T> columnStream(final T[][] backingRows, final int toIndex2, final int cols, final int columnIndex, final Class<T> elementType,
            final Class<T[]> rowType) {
        return Stream.of(new RowsBackedObjIterator<T, T>(backingRows) {
            private int cursor2 = 0;

            @Override
            public boolean hasNext() {
                return cursor2 < toIndex2;
            }

            /**
             * {@inheritDoc}
             * @throws NoSuchElementException if no elements remain in this iterator
             */
            @Override
            public T next() throws NoSuchElementException {
                if (cursor2 >= toIndex2) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final T result = rows[cursor2++][columnIndex];

                if (cursor2 >= toIndex2) {
                    rows = null;
                }

                return result;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0) {
                    return;
                }

                if (n < toIndex2 - cursor2) {
                    cursor2 += (int) n;
                } else {
                    cursor2 = toIndex2;
                    rows = null;
                }
            }

            @Override
            protected boolean advanceReportingEnd(final long n) {
                if (n <= 0) {
                    return false;
                }

                final int remaining = toIndex2 - cursor2;
                final boolean pastEnd = n > remaining;

                if (n < remaining) {
                    cursor2 += (int) n;
                } else {
                    cursor2 = toIndex2;
                    rows = null;
                }

                return pastEnd;
            }

            @Override
            public long count() {
                final long remaining = toIndex2 - cursor2;
                cursor2 = toIndex2;
                rows = null;
                return remaining;
            }

            @Override
            public List<T> toList() {
                final int len = toIndex2 - cursor2;
                final List<T> list = new ArrayList<>(len);
                final T[][] localRows = rows;

                while (cursor2 < toIndex2) {
                    list.add(localRows[cursor2++][columnIndex]);
                }

                rows = null;
                return list;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <A> A[] toArray(A[] c) throws NullPointerException, ArrayStoreException {
                if (c == null) {
                    throw new NullPointerException();
                }

                final int len = toIndex2 - cursor2;
                final T[][] localRows = rows;

                if (c.length < len) {
                    checkDestinationElementAssignable(c, elementType, localRows[cursor2][columnIndex]);
                    c = newDestinationArray(c, len);
                } else if (len > 0 && c.length == cols && rowType.isInstance(c)) {
                    // Rows have distinct identities and each is read at most once along a single column, so c can
                    // alias at most one remaining row localRows[r] and read at most one cell from it (at step r - cursor2).
                    // Save that single cell and split the copy around that step instead of allocating an O(len)
                    // snapshot, advancing cursor2 after each store so ArrayStoreException leaves cursor2 exact.
                    final int startCursor = cursor2;

                    for (int r = startCursor; r < toIndex2; r++) {
                        if (localRows[r] == c) {
                            final int aliasStep = r - startCursor;
                            final T saved = localRows[r][columnIndex];

                            for (int k = 0; k < aliasStep; k++) {
                                c[k] = (A) localRows[cursor2][columnIndex];
                                cursor2++;
                            }

                            c[aliasStep] = (A) saved;
                            cursor2++;

                            for (int k = aliasStep + 1; k < len; k++) {
                                c[k] = (A) localRows[cursor2][columnIndex];
                                cursor2++;
                            }

                            rows = null;

                            if (c.length > len) {
                                c[len] = null;
                            }

                            return c;
                        }
                    }
                }

                for (int k = 0; k < len; k++) {
                    c[k] = (A) localRows[cursor2][columnIndex];
                    cursor2++;
                }

                rows = null;

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }
        });
    }

    /**
     * Probes the first remaining element before allocating a resized destination array in {@code toArray(A[])}
     * so an incompatible target array fails immediately without a large throwaway allocation or element consumption.
     */
    private static void checkDestinationElementAssignable(final Object[] target, final Class<?> elementType, final Object firstElement)
            throws ArrayStoreException {
        final Class<?> destComponentType = target.getClass().getComponentType();

        if (!destComponentType.isAssignableFrom(elementType) && firstElement != null && !destComponentType.isInstance(firstElement)) {
            throw new ArrayStoreException(firstElement.getClass().getName());
        }
    }

    /**
     * Returns the length of the given array.
     *
     * <p>Treats a {@code null} row as length {@code 0}.</p>
     *
     * @param row the array to check (may be {@code null})
     * @return the length of {@code row}, or {@code 0} if {@code row} is {@code null}
     */
    @Override
    protected int length(final T[] row) {
        return row == null ? 0 : row.length;
    }

    @Override
    int elementBytes() {
        return Integer.BYTES;
    }

    /**
     * Applies the given action to each element in the matrix.
     * Elements are processed in row-major order (row by row, left to right) when executed sequentially.
     *
     * <p>The operation may be parallelized internally for large matrices to improve performance,
     * based on internal heuristics. If parallelized, the order of execution is not guaranteed and
     * {@code action} must be thread-safe. On successful completion, all elements are processed exactly once.
     * If the action throws, some elements may not be visited.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     *
     * // Sum all elements
     * java.util.concurrent.atomic.AtomicInteger sum = new java.util.concurrent.atomic.AtomicInteger();
     * matrix.forEach(sum::addAndGet);
     * // sum.get() is now 10
     *
     * java.util.concurrent.atomic.AtomicInteger count = new java.util.concurrent.atomic.AtomicInteger();
     * matrix.forEach(value -> count.incrementAndGet());
     * // count.get() is now 4
     *
     * matrix.forEach(null);   // throws IllegalArgumentException (null action)
     * }</pre>
     *
     * @param <E> the type of exception that the action may throw
     * @param action the action to be performed for each element; receives each element value
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a visited cell
     * @see #forEach(int, int, int, int, Throwables.Consumer)
     */
    public <E extends Exception> void forEach(final Throwables.Consumer<? super T, E> action) throws IllegalArgumentException, E {
        N.checkArgNotNull(action, cs.action);

        forEach(0, rowCount, 0, columnCount, action);
    }

    /**
     * Applies the given action to each element in the specified sub-matrix region.
     * Elements are processed in row-major order within the specified bounds when executed sequentially.
     *
     * <p>This method allows for processing a rectangular subset of the matrix.
     * The operation may be parallelized internally if the sub-matrix is large enough
     * to benefit from parallel processing; if parallelized, the order in which elements are
     * visited is unspecified and the action must be thread-safe. On successful completion, every element
     * in the region is visited exactly once. If the action throws, some elements may not be visited.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     *
     * // Process only the center element
     * List<Integer> center = java.util.Collections.synchronizedList(new ArrayList<>());
     * matrix.forEach(1, 2, 1, 2, value -> center.add(value));
     * // center is now [5]
     *
     * // Process a 2x2 sub-matrix
     * List<Integer> subMatrix = java.util.Collections.synchronizedList(new ArrayList<>());
     * matrix.forEach(0, 2, 1, 3, value -> subMatrix.add(value));
     * subMatrix.containsAll(List.of(2, 3, 5, 6));              // returns true (order is unspecified if parallelized)
     * subMatrix.size();                                        // returns 4
     *
     * matrix.forEach(0, 5, 0, 2, value -> {});   // throws IndexOutOfBoundsException (toRowIndex out of range)
     * }</pre>
     *
     * @param <E> the type of exception that the action may throw
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @param action the action to be performed for each element; receives each element value
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount}, or {@code fromRowIndex > toRowIndex}; if
     *         {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a visited cell
     */
    public <E extends Exception> void forEach(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex,
            final Throwables.Consumer<? super T, E> action) throws IndexOutOfBoundsException, IllegalArgumentException, E {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);
        N.checkArgNotNull(action, cs.action);

        if (fromRowIndex == toRowIndex || fromColumnIndex == toColumnIndex) {
            return;
        }

        final T[][] rows = a;

        if (Matrices.shouldRunInParallel(this, ((long) (toRowIndex - fromRowIndex)) * (toColumnIndex - fromColumnIndex))) {
            Matrices.forEachBlockInParallel(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] aa = rows[i];

                    for (int j = fromCol; j < toCol; j++) {
                        action.accept(aa[j]);
                    }
                }
            });
        } else {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final T[] aa = rows[i];

                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    action.accept(aa[j]);
                }
            }
        }
    }

    /**
     * Converts this matrix to a Dataset with horizontally organized data.
     * Each row in the matrix becomes a record in the Dataset, and each column
     * is assigned the corresponding name from the provided collection.
     *
     * <p>The column names are used in the order they appear in the collection,
     * and must match the number of columns in the matrix exactly.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}});
     * Dataset dataset = matrix.toDataset(N.asList("A", "B", "C"));
     * // Dataset with:
     * // A  B  C
     * // -------
     * // 1  2  3
     * // 4  5  6
     * dataset.getColumn("A");   // returns [1, 4]
     * dataset.size();           // returns 2 (one row per matrix row)
     *
     * Dataset emptyDataset = Matrix.empty().toDataset(List.of());
     * emptyDataset.size();      // returns 0
     *
     * matrix.toDataset(null);                  // throws IllegalArgumentException (null names)
     * matrix.toDataset(N.asList("A", "B"));    // throws IllegalArgumentException (size != columnCount)
     * }</pre>
     *
     * @param columnNames the collection of names to assign to the resulting Dataset columns; the collection must be
     *        non-{@code null}, each name must be non-{@code null}, non-empty, and unique, and the collection size must equal
     *        {@code columnCount}. An empty collection is valid only for a {@code 0x0} matrix; a matrix with rows but
     *        zero columns cannot be converted at all
     * @return a Dataset containing the matrix data with the specified column names
     *         (one row per matrix row)
     * @throws IllegalArgumentException if {@code columnNames} is {@code null}, contains a {@code null}, empty, or duplicate name, if its size
     *         does not equal {@code columnCount}, or if this matrix has rows but no columns
     * @see Dataset
     * @see #toTransposedDataset(Collection)
     */
    public Dataset toDataset(final Collection<String> columnNames) throws IllegalArgumentException {
        N.checkArgNotNull(columnNames, cs.columnNames);
        final int size = columnNames.size();
        N.checkArgument(size == columnCount, "The size({}) of specified columnNames and column count({}) of this Matrix are not equal", size, columnCount);
        N.checkArgument(rowCount == 0 || columnCount > 0, "Cannot convert a matrix with rows but zero columns to a row dataset");

        final List<String> newColumnNameList = new ArrayList<>(columnNames);
        // Re-check after snapshotting so concurrent mutation of columnNames cannot pass a mismatched list to RowDataset.
        N.checkArgument(newColumnNameList.size() == columnCount, "The size({}) of specified columnNames and column count({}) of this Matrix are not equal",
                newColumnNameList.size(), columnCount);
        checkDatasetColumnNames(newColumnNameList);

        final List<List<Object>> newColumnList = new ArrayList<>(columnCount);

        if (rowCount == 0) {
            for (int j = 0; j < columnCount; j++) {
                newColumnList.add(new ArrayList<>(0));
            }
        } else {
            @SuppressWarnings("unchecked")
            final ArrayList<Object>[] columns = new ArrayList[columnCount];

            for (int j = 0; j < columnCount; j++) {
                final ArrayList<Object> col = new ArrayList<>(rowCount);
                columns[j] = col;
                newColumnList.add(col);
            }

            // Indexing the local ArrayList[] avoids interface dispatch and List.get(j) indirection per cell. One pass
            // over the rows: strip-mining the columns in TRANSPOSE_TILE_SIZE blocks re-walked every row once per block
            // and made a 1000 x 1000 conversion about 1.8x slower.
            for (int i = 0; i < rowCount; i++) {
                final T[] row = a[i];

                for (int j = 0; j < columnCount; j++) {
                    columns[j].add(row[j]);
                }
            }
        }

        // fromOwnedColumns (@Internal in abacus-common) adopts these lists instead of copying them, so they
        // must stay private to this call: every list was allocated above and none is touched after this line.
        return RowDataset.fromOwnedColumns(newColumnNameList, newColumnList);
    }

    /**
     * Converts this matrix to a Dataset with vertically organized data.
     * Each row in this matrix becomes a column in the resulting Dataset, so the supplied
     * names are assigned to the Dataset's columns in the order they appear in the collection
     * and must match this matrix's {@code rowCount} exactly.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}, {4, 5, 6}});
     * Dataset dataset = matrix.toTransposedDataset(N.asList("Row1", "Row2"));
     * // Dataset with:
     * // Row1  Row2
     * // ----------
     * // 1     4
     * // 2     5
     * // 3     6
     * dataset.getColumn("Row1");   // returns [1, 2, 3]
     * dataset.getColumn("Row2");   // returns [4, 5, 6]
     *
     * Dataset emptyDataset = Matrix.empty().toTransposedDataset(List.of());
     * emptyDataset.size();          // returns 0
     *
     * matrix.toTransposedDataset(null);                // throws IllegalArgumentException (null names)
     * matrix.toTransposedDataset(N.asList("Row1"));    // throws IllegalArgumentException (size != rowCount)
     * }</pre>
     *
     * <p>A matrix with columns but no rows cannot be converted at all: a dataset with no columns cannot
     * encode a non-zero column count, so such a shape is rejected rather than silently flattened. This
     * mirrors {@link #toDataset(Collection)}, which rejects the transposed case for the same reason.</p>
     *
     * @param columnNames the resulting Dataset column names; the collection must be non-{@code null}, each name must be
     *        non-{@code null}, non-empty, and unique, and the collection size must equal {@code rowCount}. An empty collection
     *        is valid only for a {@code 0 x 0} matrix
     * @return a Dataset containing the matrix data organized vertically (one column per matrix row)
     * @throws IllegalArgumentException if {@code columnNames} is {@code null}, contains a {@code null}, empty, or duplicate name, if its size
     *         does not equal {@code rowCount}, or if this matrix has columns but no rows
     * @see Dataset
     * @see #toDataset(Collection)
     */
    public Dataset toTransposedDataset(final Collection<String> columnNames) throws IllegalArgumentException {
        N.checkArgNotNull(columnNames, cs.columnNames);
        final int size = columnNames.size();
        N.checkArgument(size == rowCount, "The size({}) of specified columnNames and row count({}) of this Matrix are not equal", size, rowCount);
        // Mirror of the guard in toDataset: a dataset with no columns cannot encode a non-zero
        // column count, so reject the shape rather than silently dropping it.
        N.checkArgument(columnCount == 0 || rowCount > 0, "Cannot convert a matrix with columns but zero rows to a transposed dataset");

        final List<String> newColumnNameList = new ArrayList<>(columnNames);
        // Re-check after snapshotting so concurrent mutation of columnNames cannot pass a mismatched list to RowDataset.
        N.checkArgument(newColumnNameList.size() == rowCount, "The size({}) of specified columnNames and row count({}) of this Matrix are not equal",
                newColumnNameList.size(), rowCount);
        checkDatasetColumnNames(newColumnNameList);
        final List<List<Object>> newColumnList = new ArrayList<>(rowCount);

        if (columnCount == 0) {
            for (int i = 0; i < rowCount; i++) {
                newColumnList.add(new ArrayList<>(0));
            }
        } else {
            // Each matrix row becomes one column. Arrays.asList(row).toArray() returns a fresh Object[] copy, as the
            // Collection.toArray() contract requires, so the column never shares storage with the matrix whichever
            // ArrayList(Collection) implementation runs. That costs a second bulk copy, but a per-element add() loop
            // measured about 4.5x slower (1000 x 2000: 1.9 ms -> 8.6 ms).
            for (final T[] row : a) {
                newColumnList.add(new ArrayList<>(java.util.Arrays.asList(row)));
            }
        }

        // fromOwnedColumns (@Internal in abacus-common) adopts these lists instead of copying them, so they
        // must stay private to this call: every list was allocated above and none is touched after this line.
        return RowDataset.fromOwnedColumns(newColumnNameList, newColumnList);
    }

    /**
     * Validates a snapshot of the requested dataset column names before copying cell values.
     *
     * @param columnNames the non-null name snapshot
     * @throws IllegalArgumentException if a name is null or empty, or if names are duplicated
     */
    private static void checkDatasetColumnNames(final List<String> columnNames) throws IllegalArgumentException {
        N.checkArgument(!N.anyEmpty(columnNames), "Empty column name found in: {}", columnNames);
        N.checkArgument(!N.containsDuplicates(columnNames), "Duplicated column names found in: {}", columnNames);
    }

    /**
     * Returns whether an array of {@code type} can hold a nested array object as an element.
     * In the Java type system, every array type extends only {@code Object} and implements only
     * {@link Cloneable} and {@link java.io.Serializable}.
     */
    private static boolean canHoldArrayElement(final Class<?> type) {
        return type.isArray() || type == Object.class || type == Cloneable.class || type == java.io.Serializable.class;
    }

    /**
     * Renders this matrix as a multi-line string (one row per line, e.g. {@code "[1, 2]\n[3, 4]"}); a
     * zero-row matrix renders {@code "[]"}. Supplies the rendering for {@link #println()}.
     *
     * @return the formatted multi-line representation of this matrix
     * @throws RuntimeException if an element's {@code toString()} implementation throws during deep formatting
     */
    @Override
    String toMultilineString() throws RuntimeException {
        if (a.length == 0) {
            return "[]";
        } else {
            // The rendering is at least minRenderedRowsLength() + rowCount - 1 characters long: see renderingCapacity.
            final StringBuilder sb = Objectory.createStringBuilder(renderingCapacity(minRenderedRowsLength() + rowCount - 1));
            final int len = a.length;
            final boolean flatElements = !canHoldArrayElement(elementType);
            final String str;

            try {
                for (int i = 0; i < len; i++) {
                    if (i > 0) {
                        sb.append(ARRAY_PRINT_SEPARATOR);
                    }

                    final T[] row = a[i];
                    sb.append('[');

                    if (flatElements) {
                        // No cell can be an array, so the Object[] check in formatCellValue is skipped. N.toString,
                        // not String.valueOf, keeps the rendering appendTo produces (a collection renders its elements).
                        for (int j = 0, rowLen = row.length; j < rowLen; j++) {
                            if (j > 0) {
                                sb.append(", ");
                            }

                            sb.append(N.toString(row[j]));
                        }
                    } else {
                        for (int j = 0, rowLen = row.length; j < rowLen; j++) {
                            if (j > 0) {
                                sb.append(", ");
                            }

                            sb.append(formatCellValue(row[j]));
                        }
                    }

                    sb.append(']');
                }

                str = sb.toString();
            } finally {
                Objectory.recycle(sb);
            }

            return str;
        }
    }

    /**
     * Returns a hash code value for this matrix.
     * The hash code is computed via {@link N#deepHashCode(Object[])} over the internal
     * two-dimensional array ({@link java.util.Arrays#deepHashCode(Object[])} semantics): a non-array
     * element contributes its own {@code hashCode()} (with {@code null} contributing {@code 0}), while an
     * array-typed element (for example a {@code Matrix<int[]>}) is hashed deeply by content. A matrix with
     * no rows but some columns has no contents to hash, so its column count participates instead, keeping
     * {@code 0 x 3} and {@code 0 x 5} -- which {@link #equals(Object)} distinguishes -- apart. Matrices that
     * compare equal via {@link #equals(Object)} are guaranteed to produce the same hash code.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * boolean equalHashes = m1.hashCode() == m2.hashCode();   // true  (equal matrices, same hash)
     * int m1Hash = m1.hashCode();                             // 32833
     *
     * Matrix<Integer> m3 = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 5}});
     * boolean sameHashForDifferentContent = m1.hashCode() == m3.hashCode(); // false for these values
     *
     * Matrix.empty().hashCode();                              // returns 1     (empty matrix)
     * Matrix.wrap(String.class, new String[][] {{null}}).hashCode();          // returns 62    (null element contributes 0 per element)
     * }</pre>
     *
     * @return a hash code value for this matrix
     * @throws RuntimeException if an element's {@code hashCode()} implementation throws during deep hashing
     */
    @Override
    public int hashCode() throws RuntimeException {
        // A zero-row matrix carries its column count outside the backing array, and equals() compares
        // it, so it must take part in the hash; every other shape is already distinguished by the data.
        if (rowCount == 0 && columnCount > 0) {
            return 961 + columnCount;
        }

        // N x 0: the same value as deep-hashing N empty rows, computed in O(log N) like the primitive matrices do.
        if (columnCount == 0 && rowCount > 0) {
            return emptyRowsHashCode(rowCount);
        }

        if (!canHoldArrayElement(elementType)) {
            int result = 1;

            for (final T[] row : a) {
                result = 31 * result + java.util.Arrays.hashCode(row);
            }

            return result;
        }

        return N.deepHashCode(a);
    }

    /**
     * Compares this matrix to the specified object for equality.
     * Returns {@code true} if the given object is also a {@code Matrix} with the same
     * dimensions and equal contents. Element comparison uses
     * {@link N#deepEquals(Object[], Object[])} semantics, which means each pair of
     * corresponding elements is compared with {@code Objects.equals(a, b)}
     * (i.e. value equality, with {@code null} equal only to {@code null}); element arrays,
     * if any, are compared deeply.
     *
     * <p>Because of generic-type erasure, the runtime check is {@code instanceof Matrix},
     * not {@code instanceof Matrix<T>}. Two matrices with different declared element types
     * may compare equal if their concrete elements are pairwise {@code equals}-equal.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * m1.equals(m2);                                          // returns true
     * m1.equals(Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 5}})); // returns false (different content)
     * m1.equals(null);                                        // returns false
     * m1.equals("not a matrix");                              // returns false (not a Matrix)
     * }</pre>
     *
     * @param obj the object to compare with (may be {@code null})
     * @return {@code true} if the given object is a {@code Matrix} with the same dimensions
     *         and pairwise-equal elements; {@code false} otherwise (including when {@code obj}
     *         is {@code null} or is not a {@code Matrix})
     * @throws RuntimeException if an element's {@code equals(Object)} implementation throws during deep comparison
     */
    @Override
    public boolean equals(final Object obj) throws RuntimeException {
        if (this == obj) {
            return true;
        }

        if (obj instanceof Matrix<?> another) {
            if (columnCount != another.columnCount || rowCount != another.rowCount) {
                return false;
            }

            if (elementCount == 0) {
                return true;
            }

            if (!canHoldArrayElement(elementType) || !canHoldArrayElement(another.elementType)) {
                for (int i = 0; i < rowCount; i++) {
                    if (!java.util.Arrays.equals(a[i], another.a[i])) {
                        return false;
                    }
                }

                return true;
            }

            return N.deepEquals(a, another.a);
        }

        return false;
    }

    /**
     * Returns a string representation of this matrix via {@link N#deepToString(Object[])}.
     * The format consists of matrix elements in a two-dimensional array format with rows enclosed in brackets.
     * Array-typed elements (for example in a {@code Matrix<int[]>}) are formatted deeply by content, and
     * {@code null} elements render as {@code "null"}. Any zero-row matrix ({@code 0 x N}) renders as
     * {@code "[]"}, whereas an {@code N x 0} matrix renders its {@code N} empty rows (for example
     * {@code "[[], []]"} for {@code 2 x 0}).
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> matrix = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * matrix.toString();                                  // returns "[[1, 2], [3, 4]]"
     *
     * Matrix.wrap(String.class, new String[][] {{"a", null}}).toString(); // returns "[[a, null]]"
     * Matrix.empty().toString();                          // returns "[]"
     * }</pre>
     *
     * @return a string representation of this matrix
     * @throws RuntimeException if an element's {@code toString()} implementation throws during deep formatting
     * @see #println()
     */
    @Override
    public String toString() throws RuntimeException {
        if (rowCount == 0) {
            return "[]";
        }

        if (!canHoldArrayElement(elementType) || columnCount == 0) {
            // The rendering is at least minRenderedRowsLength() + 2 * rowCount characters long: see renderingCapacity.
            final StringBuilder sb = Objectory.createStringBuilder(renderingCapacity(minRenderedRowsLength() + 2L * rowCount));
            final String str;

            try {
                sb.append('[');

                for (int i = 0; i < rowCount; i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }

                    final T[] row = a[i];
                    sb.append('[');

                    for (int j = 0; j < columnCount; j++) {
                        if (j > 0) {
                            sb.append(", ");
                        }

                        sb.append(String.valueOf(row[j]));
                    }

                    sb.append(']');
                }

                sb.append(']');
                str = sb.toString();
            } finally {
                Objectory.recycle(sb);
            }

            return str;
        }

        return N.deepToString(a);
    }

    /**
     * Returns the initial builder capacity for {@link #toString()} or {@link #toMultilineString()}, given a lower bound on
     * the rendered length, capped at 16 Mi characters like {@code estimateStringCapacity}. A generic element may render as
     * nothing ({@code ""}), so the bounds count only separators and brackets: the rows themselves (see
     * {@link #minRenderedRowsLength()}), and between rows {@code ", "} in {@code toString()} (which also adds its outer
     * brackets) or one line break in {@code toMultilineString()}. Any per-cell guess can reserve several times the final
     * length: eight characters per cell reserved 16,000,000 characters for a row of 2,000,000 empty strings, which
     * renders as 4,000,002.
     *
     * @param minRenderedLength a lower bound on the rendered length
     * @return the initial capacity, no larger than the rendered length
     */
    private static int renderingCapacity(final long minRenderedLength) {
        return (int) Math.min(1 << 24, minRenderedLength);
    }

    /**
     * Returns the fewest characters the rows of this matrix render as, with every cell rendered as nothing: each row
     * has its two brackets and two characters ({@code ", "}) between neighboring cells, so {@code 2 * columnCount}
     * characters, or just its brackets ({@code "[]"}) when it has no cells.
     *
     * @return the length of the rendered rows when every cell renders as {@code ""}
     */
    private long minRenderedRowsLength() {
        return rowCount * Math.max(2L, 2L * columnCount);
    }

    /**
     * Base iterator over a matrix's row array that holds {@code rows} in a mutable superclass field rather than
     * capturing {@code backingRows} in a synthetic {@code val$} field, allowing the backing array to be released
     * for garbage collection as soon as the iterator is exhausted.
     *
     * @param <T> the matrix cell type
     * @param <E> the iterator element type
     */
    private abstract static class RowsBackedObjIterator<T, E> extends ObjIteratorEx<E> {
        /** The backing rows, or {@code null} once the iterator no longer needs them. */
        T[][] rows;

        RowsBackedObjIterator(final T[][] rows) {
            this.rows = rows;
        }
    }
}
