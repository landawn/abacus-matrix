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

import static com.landawn.abacus.matrix.Matrices.normalizeElementType;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;

import com.landawn.abacus.annotation.MayReturnNull;
import com.landawn.abacus.util.Arrays;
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
 * A mutable, rectangular matrix of reference values with {@code T[][]} storage.
 *
 * <h2>Storage and shape</h2>
 *
 * <p>Constructors and {@link #wrap(Class, Object[][])} require distinct, non-null rows of
 * equal length. They copy the outer array and share the rows. Cell changes are visible in
 * both directions. Replacing a row in the caller's outer array leaves the matrix unchanged.
 * {@link #copyOf(Class, Object[][])} copies each row separately, even when a row appears
 * more than once. Both {@code copyOf} and {@link #copy()} share the referenced objects.</p>
 *
 * <p>Row and column indexes start at zero. Row and column ranges include the start and
 * exclude the end. {@link #rowView(int)} shares a row with the matrix.
 * {@link #rowCopy(int)} and {@link #columnCopy(int)} return independent arrays.</p>
 *
 * <p>{@link #resize(int, int)} and {@link #reshapeAndPad(int, int)} fill new cells with
 * {@code null}. {@link #reshape(int, int)} preserves the cell count.</p>
 *
 * <p>Maps and conversions allocate independent rows and preserve both dimensions, including
 * {@code 0 x N} and {@code N x 0}. Use {@link #empty(Class, int)} to specify the width
 * of a matrix with no rows.</p>
 *
 * <h2>Element types and nulls</h2>
 *
 * <p>Prefer overloads that take a {@link Class} token. Each wrapped row must have the
 * requested runtime component type. {@code copyOf} can widen compatible rows to that type.
 * Without a token, Java array covariance can restrict writes to a subtype of {@code T}.
 * Primitive scalar tokens such as {@code int.class} select their wrapper classes.
 * Array tokens such as {@code int[].class} retain their exact type. Passing {@code void.class}
 * as an element type throws {@link IllegalArgumentException}.</p>
 *
 * <p>Cells may contain {@code null}. Rendering, {@link #flatten()}, streams and dataset
 * conversions accept null cells. Callbacks receive them unchanged, so handle them before
 * dereferencing or unboxing a value. Object-valued operations such as {@code map},
 * {@code updateAll} and {@code zipWith} store null results as null cells. Exceptions
 * from callbacks or element methods propagate to the caller.</p>
 *
 * <h2>Equality and conversions</h2>
 *
 * <p>{@link #equals(Object)} and {@link #hashCode()} use the contents of array-valued
 * cells. Corresponding cycles must refer back to the same nesting level within each cell.
 * Sharing a subarray between cells has no effect on equality. The matrix and its
 * nested values must remain stable during comparison or hashing. Mutating a cell or
 * a referenced object can change the hash code, so avoid such changes while using
 * the matrix as a key in a hash table.</p>
 *
 * <p>{@link #map(Throwables.Function, Class)} selects the result element type even for an
 * empty matrix. Use a primitive mapping method such as {@link #mapToInt(Throwables.ToIntFunction)}
 * to produce an {@link IntMatrix} directly.</p>
 *
 * <h2>Example</h2>
 *
 * <pre>{@code
 * Matrix<String> names = Matrix.wrap(String.class, new String[] { "Ada", null });
 * IntMatrix lengths = names.mapToInt(name -> name == null ? 0 : name.length());
 * assert lengths.get(0, 0) == 3;
 * assert lengths.get(0, 1) == 0;
 * }</pre>
 *
 * @param <T> the type of the values stored in the matrix
 * @see AbstractMatrix
 * @see Matrices
 * @see BooleanMatrix
 * @see ByteMatrix
 * @see CharMatrix
 * @see ShortMatrix
 * @see IntMatrix
 * @see LongMatrix
 * @see FloatMatrix
 * @see DoubleMatrix
 */
public final class Matrix<T> extends AbstractMatrix<T[], List<T>, Stream<T>, Stream<Stream<T>>, Matrix<T>> {

    /** The shared {@code Object}-typed {@code 0 x 0} matrix returned by {@link #empty()}. */
    private static final Matrix<Object> EMPTY_MATRIX = new Matrix<>(new Object[0][0], null, 0);

    /**
     * Minimum row length for a bulk copy into a row-major array or a standalone list.
     * For shorter rows an element loop avoids per-row type checks and temporary collections.
     */
    static final int MIN_ROW_ARRAYCOPY_LENGTH = 16;

    /** Appending to an existing list has the extra cost of a temporary array for each row. */
    private static final int MIN_BULK_ADD_ROW_LENGTH = 24;

    /**
     * Maximum row length for bulk additions to a multi-row list. The collection overloads of
     * {@code ArrayList} can allocate another entire row through {@code Collection.toArray()}.
     * Cap that temporary buffer at 8192 references and add wider rows element by element.
     */
    private static final int MAX_BULK_ADD_ROW_LENGTH = 8192;

    /** Number of input rows visited together when building the columns of a dataset. */
    private static final int DATASET_BLOCK_ROWS = 256;

    /** Limit the scratch storage retained after rendering a particularly large or deep array or collection cell. */
    private static final int MAX_REUSABLE_CELL_CHARS = 1 << 16;

    /** Bound each cache of completed arrays in a single cell. The indexes grow by powers of two. */
    private static final int ARRAY_CACHE_LIMIT = 1024;

    /** The outer array's runtime component type, used for type-compatible result allocation. */
    private final Class<T[]> arrayType;

    /**
     * Constructs a matrix that shares the supplied row arrays.
     * The outer array is copied. Replacing a row in {@code a} leaves the matrix unchanged.
     * Changes to a shared row are visible to both the caller and the matrix.
     *
     * <p>The outer array determines the runtime element type. Individual rows can have
     * a narrower component type, so a write allowed by {@code T} can throw
     * {@link ArrayStoreException}. Use {@link #Matrix(Class, Object[][])} to specify the
     * writable type or {@link #copyOf(Class, Object[][])} for independent rows.</p>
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
     * @param a the rectangular array of distinct rows to share
     * @throws IllegalArgumentException if {@code a} or any row is {@code null}, the rows have different lengths,
     *         or two positions reference the same row array
     * @deprecated Prefer {@link #Matrix(Class, Object[][])} so the writable runtime element type is explicit.
     */
    @Deprecated
    @SuppressWarnings("unchecked")
    public Matrix(final T[][] a) throws IllegalArgumentException {
        // The element type is the outer array's runtime row component type, so arrayType.getComponentType() == elementType holds
        // by construction, the same invariant the explicit-type constructors enforce.
        super(N.checkArgNotNull(a, cs.a), a.getClass().getComponentType().getComponentType());
        arrayType = (Class<T[]>) this.a.getClass().getComponentType();
    }

    /**
     * Constructs a matrix that shares the supplied row arrays.
     * The outer array is copied. Replacing a row in {@code a} leaves the matrix unchanged.
     * Changes to a shared row are visible to both the caller and the matrix.
     *
     * <p>The outer array and each row must have the exact normalized element type.
     * For example, {@code Number.class} requires a {@code Number[][]} containing only
     * {@code Number[]} rows. Use {@link #copyOf(Class, Object[][])} to copy compatible
     * values into wider rows.</p>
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
     * @param elementType the runtime element type, with primitive scalar types normalized to their wrapper classes
     * @param a the rectangular array of distinct rows to share
     * @throws IllegalArgumentException if {@code elementType} is {@code null}, {@code void.class} or an array type
     *         with at least 254 dimensions, if {@code a} or any row is {@code null}, if the rows have different lengths,
     *         if two positions reference the same row array, if any row has a component
     *         type other than the normalized element type, or if the outer array's element type
     *         differs from the normalized element type
     * @see #wrap(Class, Object[][])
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
    private Matrix(final T[][] validated, @SuppressWarnings("unused") final boolean exactStorageTrusted) {
        this(validated, null, validated.length == 0 ? 0 : validated[0].length);
    }

    /**
     * Builds a result over rows this library allocated itself, skipping outer-array cloning, per-row
     * validation, and the duplicate-row scan.
     *
     * <p>Every caller passes a freshly allocated outer array whose non-{@code null}, rectangular rows
     * were allocated by this library -- {@code newIndependentRow(Class, int)}, a per-row {@code clone()},
     * {@link Matrices#newMatrixArray(int, int, Class)},
     * {@code java.lang.reflect.Array.newInstance(type, rows, columns)}, or individual allocations
     * such as {@code new Integer[columnCount]} for each row in {@link IntMatrix#boxed()} --
     * so ownership, rectangularity, and distinct row identities are guaranteed by construction.
     * Unlike the primitive variants' {@code wrapResult},
     * this does <b>not</b> canonicalize a {@code 0 x 0} result to {@link #empty()}, because that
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
        return new Matrix<>(a, elementType, columnCount);
    }

    /**
     * Constructs a matrix that adopts {@code a} without cloning it or re-validating its rows. Every caller passes a freshly
     * allocated outer array of non-{@code null}, rectangular, identity-distinct rows. Its rows are either new rows of a
     * result (see {@link #newResult(Object[][], Class, int)}), or, from {@link #Matrix(Class, Object[][])} and
     * {@link #wrap(Class, Object[][])}, the caller's own rows, which {@link #requireExactStorage} validated in a new outer
     * array and which this matrix then shares with the caller, as those document.
     *
     * @param a the freshly allocated outer array of backing rows
     * @param explicitElementType the element type, or {@code null} to infer it from {@code a}
     * @param columnCount the logical column count, matching every row
     * @throws IllegalArgumentException if {@code a} is {@code null}, {@code columnCount} is negative, or {@code explicitElementType} is
     *         {@code void.class} or does not match {@code a}'s row component type
     */
    @SuppressWarnings("unchecked")
    private Matrix(final T[][] a, final Class<T> explicitElementType, final int columnCount) throws IllegalArgumentException {
        // Normalize here rather than at each call site: `int.class` has static type Class<Integer>, so
        // mapToObj(fn, int.class) compiles, and the backing array really holds Integers. Storing the
        // unwrapped type would make elementType disagree with arrayType and every method that allocates
        // a row from elementType would fail with ClassCastException deep inside copy()/transpose()/...
        super(N.checkArgNotNull(a, cs.a),
                explicitElementType == null ? (Class<T>) a.getClass().getComponentType().getComponentType() : normalizeElementType(explicitElementType),
                columnCount, true);
        arrayType = (Class<T[]>) this.a.getClass().getComponentType();

        // elementType and arrayType are used independently (rows are allocated from the first, outer
        // arrays from the second), so any disagreement in either direction would corrupt copy-producing
        // methods, rowView, or toArray. Check assignability first to preserve the narrower-storage message.
        if (explicitElementType != null) {
            if (!arrayType.getComponentType().isAssignableFrom(elementType)) {
                throw new IllegalArgumentException(
                        formatMsg("Element type {} is not storable in backing rows of type {}", elementType.getTypeName(), arrayType.getTypeName()));
            }

            if (arrayType.getComponentType() != elementType) {
                throw new IllegalArgumentException(
                        formatMsg("Outer array row type {} does not match element type {}", arrayType.getTypeName(), elementType.getTypeName()));
            }
        }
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
     * @throws IllegalArgumentException if the type is null or {@code void.class}, the rows are null, any row is null or repeated, the
     *         lengths differ, a row has a different runtime component type, the outer array has an incompatible runtime element type,
     *         or adding two array dimensions to {@code elementType} would exceed the JVM limit of 255
     */
    @SuppressWarnings("unchecked")
    private static <T> T[][] requireExactStorage(final Class<T> elementType, final T[][] rows, final boolean acceptErasedHolder)
            throws IllegalArgumentException {
        final Class<T> normalizedType = normalizeElementType(elementType);
        N.checkArgNotNull(rows, cs.a);

        final Class<?> actualElementType = rows.getClass().getComponentType().getComponentType();
        final boolean rehome = acceptErasedHolder && actualElementType != normalizedType && actualElementType.isAssignableFrom(normalizedType);

        if (actualElementType != normalizedType && !rehome) {
            final String expectedDesc = acceptErasedHolder ? "element type {} or a supertype," : "exact element type {}";
            throw new IllegalArgumentException(
                    formatMsg("Matrix outer array must have " + expectedDesc + " but has {}. Use copyOf(Class, Object[][]) to widen covariant input",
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
                if (row == null) {
                    throw new IllegalArgumentException("Row " + i + " cannot be null");
                }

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

                    checkRowIdentity(result, i, seenRows);
                }
            }
        }

        return result;
    }

    /**
     * Allocates a fresh row or zip callback array, including when its length is zero.
     * The caller validates the component type for the intended array rank.
     *
     * @param <T> the element type
     * @param elementType the non-null, normalized runtime component type for the row
     * @param length the validated non-negative row length
     * @return a fresh row with the requested component type and length
     */
    @SuppressWarnings("unchecked")
    static <T> T[] newIndependentRow(final Class<T> elementType, final int length) {
        if (elementType == Object.class) {
            return (T[]) new Object[length];
        }

        return (T[]) java.lang.reflect.Array.newInstance(elementType, length);
    }

    /**
     * Copies a complete row into independent storage of exactly the requested array type.
     * Cloning a legacy covariant row would retain its narrower write restrictions.
     */
    @SuppressWarnings("unchecked")
    private static <R> R[] copyRowAs(final Object[] source, final Class<R[]> rowType) {
        return source.getClass() == rowType ? (R[]) source.clone() : java.util.Arrays.copyOf(source, source.length, rowType);
    }

    /**
     * The superclass stores the normalized component type of the outer array. Legacy callers
     * may supply covariant arrays, so use this token for storage and keep it private.
     */
    @SuppressWarnings("unchecked")
    private Class<T> storageType() {
        return (Class<T>) elementType;
    }

    private T[] newRow(final int length) {
        return newIndependentRow(storageType(), length);
    }

    /** Adopt independent rows of this matrix's runtime type, preserving the width even with zero rows. */
    private Matrix<T> wrapResult(final T[][] rows, final int columns) {
        return newResult(rows, null, columns);
    }

    private Matrix<T> newBlankResult(final int rows, final int columns) {
        return wrapResult(newRows(rows, columns), columns);
    }

    /** Allocates an outer row table using the cached {@link #arrayType}, fast-pathing {@code Object.class}. */
    @SuppressWarnings("unchecked")
    private T[][] newTable(final int rowCount) {
        return elementType == Object.class ? (T[][]) new Object[rowCount][] : (T[][]) java.lang.reflect.Array.newInstance(arrayType, rowCount);
    }

    /** Allocate rows separately to avoid the cost of a reflective multi-dimensional allocation on tall matrices. */
    private T[][] newRows(final int rowCount, final int columnCount) {
        final T[][] rows = newTable(rowCount);

        for (int i = 0; i < rowCount; i++) {
            rows[i] = newRow(columnCount);
        }

        return rows;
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

        return newResult(ResultRows.newTable(normalizedType, 0), null, columnCount);
    }

    /**
     * Wraps the supplied rows in a matrix.
     * The outer array is copied. Replacing a row in {@code a} leaves the matrix unchanged.
     * Changes to a shared row are visible to both the caller and the matrix.
     *
     * <p>The outer array determines the runtime element type. Individual rows may have
     * narrower component types, so a write allowed by {@code T} can throw
     * {@link ArrayStoreException}.</p>
     *
     * <p>Generic varargs can produce an erased outer array such as {@code Object[][]}.
     * In that case, assigning a result of {@link #columnCopy(int)} to {@code String[]} can
     * throw {@link ClassCastException}. Use {@link #wrap(Class, Object[][])} to specify
     * the element type when each row already has that type.</p>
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
     * @param a the rectangular array of distinct rows to share
     * @return a matrix sharing the supplied rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null}, the rows have different lengths,
     *         or two positions reference the same row array
     * @deprecated Prefer {@link #wrap(Class, Object[][])} so the writable runtime element type is explicit.
     * @see #copyOf(Object[][])
     */
    @Deprecated
    // Deliberately not @SafeVarargs: the varargs array's runtime type becomes the element type (see the
    // note above), so a generic caller should see the compiler's heap-pollution warning.
    @SuppressWarnings("unchecked")
    public static <T> Matrix<T> wrap(final T[]... a) throws IllegalArgumentException {
        return new Matrix<>(a);
    }

    /**
     * Wraps the supplied rows in a matrix with the specified element type.
     * The outer array is copied. Replacing a row in {@code a} leaves the matrix unchanged.
     * Changes to a shared row are visible to both the caller and the matrix.
     *
     * <p>Each row must have the exact normalized element type. The outer array may have
     * a broader type. For example, a generic varargs call can supply an {@code Object[][]}
     * containing only {@code String[]} rows for {@code String.class}. A narrower outer array
     * such as {@code Integer[][]} for {@code Number.class} is rejected.</p>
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
     * @param elementType the runtime element type, with primitive scalar types normalized to their wrapper classes
     * @param a the rectangular array of distinct rows to share
     * @return a matrix sharing the supplied rows
     * @throws IllegalArgumentException if {@code elementType} is {@code null}, {@code void.class} or an array type
     *         with at least 254 dimensions, if {@code a} or any row is {@code null}, if the rows have different lengths,
     *         if two positions reference the same row array, if any row has a component
     *         type other than the normalized element type, or if the outer array's element type
     *         is neither that type nor a supertype of it
     * @see #copyOf(Class, Object[][])
     */
    @SafeVarargs
    @SuppressWarnings("varargs") // requireExactStorage reads the holder and returns a private outer array.
    public static <T> Matrix<T> wrap(final Class<T> elementType, final T[]... a) throws IllegalArgumentException {
        return new Matrix<>(requireExactStorage(elementType, a, true), true);
    }

    /**
     * Copies the supplied rows into a matrix with independent storage.
     * Each row is copied separately, so the same input array can appear in multiple positions.
     * The matrix shares the referenced objects with the input.
     *
     * <p>The outer array determines the runtime component type of every result row. This
     * type can be narrower than {@code T}. Generic varargs can also produce an erased
     * outer array such as {@code Object[][]}. In that case, assigning an array returned
     * by {@link #rowCopy(int)} to {@code String[]} can throw {@link ClassCastException}.</p>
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
        N.checkArgNotNull(a, cs.a);
        final Class<T> runtimeElementType = (Class<T>) a.getClass().getComponentType().getComponentType();
        return copyOf(runtimeElementType, a);
    }

    /**
     * Copies the supplied rows into a matrix with independent storage and the specified element type.
     * Each row is copied separately, so the same input array can appear in multiple positions.
     * The matrix shares the referenced objects with the input. Source rows can have different
     * component types if all values fit the normalized result element type.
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
     * @param elementType the runtime element type, with primitive scalar types normalized to their wrapper classes
     * @param a the rectangular array of rows to copy
     * @return a matrix with independent rows and shared element references
     * @throws IllegalArgumentException if {@code elementType} is {@code null}, {@code void.class} or an array type
     *         with at least 254 dimensions, if {@code a} or any row is {@code null}, or if the rows have different lengths
     * @throws ArrayStoreException if a value is incompatible with the normalized result element type
     * @see #wrap(Class, Object[][])
     * @see #copy()
     */
    @SafeVarargs
    @SuppressWarnings("unchecked")
    public static <T> Matrix<T> copyOf(final Class<T> elementType, final T[]... a) throws IllegalArgumentException, ArrayStoreException {
        final Class<T> normalizedType = normalizeElementType(elementType);
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return newResult(ResultRows.newTable(normalizedType, 0), null, 0);
        }

        // Finish shape validation first, so an incompatible value in an earlier row cannot hide a ragged row.
        @SuppressWarnings("varargs") // The helper validates and returns a private clone of the outer array.
        final T[][] rows = snapshotRectangularRows(a);
        final int rowCount = rows.length;
        final int columnCount = rows[0].length;

        // Reuse the private outer snapshot when its component type already matches expectedRowType,
        // replacing each slot in place with an independent clone or widened row copy.
        final Class<T[]> expectedRowType = normalizedType == Object.class ? (Class<T[]>) (Class<?>) Object[].class : (Class<T[]>) normalizedType.arrayType();
        final T[][] copy = rows.getClass().getComponentType() == expectedRowType ? rows : ResultRows.newTable(normalizedType, rowCount);

        for (int i = 0; i < rowCount; i++) {
            copy[i] = copyRowAs(rows[i], expectedRowType);
        }

        return newResult(copy, null, columnCount);
    }

    /**
     * Creates a square matrix by copying {@code mainDiagonal} onto the main diagonal.
     * The values run from top to bottom starting at the upper-left corner.
     * All other cells contain {@code null}.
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
     * Creates a square matrix by copying {@code mainDiagonal} onto the main diagonal.
     * The values run from top to bottom starting at the upper-left corner.
     * All other cells contain {@code null}. An empty diagonal produces a typed {@code 0 x 0} matrix.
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
     * @throws ArrayStoreException if a value is not assignable to {@code elementType} after primitive scalar normalization
     * @see #ofDiagonals(Class, Object[], Object[])
     * @see #ofAntiDiagonal(Class, Object[])
     */
    public static <T> Matrix<T> ofMainDiagonal(final Class<T> elementType, final T[] mainDiagonal) throws IllegalArgumentException, ArrayStoreException {
        final Class<T> normalizedType = normalizeElementType(elementType);
        N.checkArgNotNull(mainDiagonal, cs.mainDiagonal);
        return ofDiagonalsInternal(normalizedType, mainDiagonal, null);
    }

    /**
     * Creates a square matrix by copying {@code antiDiagonal} onto the anti-diagonal.
     * The values run from top to bottom starting at the upper-right corner.
     * All other cells contain {@code null}.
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
     * Creates a square matrix by copying {@code antiDiagonal} onto the anti-diagonal.
     * The values run from top to bottom starting at the upper-right corner.
     * All other cells contain {@code null}. An empty diagonal produces a typed {@code 0 x 0} matrix.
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
     * @throws ArrayStoreException if a value is not assignable to {@code elementType} after primitive scalar normalization
     * @see #ofDiagonals(Class, Object[], Object[])
     * @see #ofMainDiagonal(Class, Object[])
     */
    public static <T> Matrix<T> ofAntiDiagonal(final Class<T> elementType, final T[] antiDiagonal) throws IllegalArgumentException, ArrayStoreException {
        final Class<T> normalizedType = normalizeElementType(elementType);
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);
        return ofDiagonalsInternal(normalizedType, null, antiDiagonal);
    }

    /**
     * Creates a square matrix by copying each diagonal from top to bottom. The main diagonal
     * starts at the upper left and the anti-diagonal starts at the upper right. All other cells
     * contain {@code null}.
     *
     * <p>At least one array must be non-{@code null}. A {@code null} or empty array supplies
     * no values for that diagonal. If both arrays contain elements, they must have equal length
     * and the main diagonal takes precedence at the center of an odd-sized matrix, even
     * when its center value is {@code null}.</p>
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
    public static <T> Matrix<T> ofDiagonals(final T[] mainDiagonal, final T[] antiDiagonal) throws IllegalArgumentException, SecurityException {
        // A null type token makes ofDiagonalsInternal infer the element type from the diagonals' runtime component types.
        return ofDiagonalsInternal(null, mainDiagonal, antiDiagonal);
    }

    /**
     * Creates a square matrix by copying each diagonal from top to bottom. The main diagonal
     * starts at the upper left and the anti-diagonal starts at the upper right. All other cells
     * contain {@code null}.
     *
     * <p>At least one array must be non-{@code null}. A {@code null} or empty array supplies
     * no values for that diagonal. If both arrays contain elements, they must have equal length
     * and the main diagonal takes precedence at the center of an odd-sized matrix, even
     * when its center value is {@code null}.</p>
     *
     * <p>All rows have the specified runtime element type after normalization. If neither
     * array contains elements, the result is a typed {@code 0 x 0} matrix.</p>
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
     * Builds a diagonal matrix after the caller has validated and normalized {@code normalizedType}, or infers the
     * element type when {@code normalizedType} is {@code null}.
     *
     * @param <T> the element type
     * @param normalizedType the validated, normalized runtime element type, or {@code null} to use the common assignable type of the
     *        supplied diagonals' runtime component types (which can then store every diagonal value)
     * @param mainDiagonal main-diagonal values, or {@code null} when {@code antiDiagonal} is supplied
     * @param antiDiagonal anti-diagonal values, or {@code null} when {@code mainDiagonal} is supplied
     * @return the new square matrix
     * @throws IllegalArgumentException if both diagonals are {@code null}, two non-empty diagonals have different lengths, or adding two array
     *         dimensions to the element type would exceed the JVM limit of 255
     * @throws SecurityException if a security manager denies access to type metadata while inferring the common runtime element type
     * @throws ArrayStoreException if a stored diagonal value is not assignable to {@code normalizedType}
     */
    @SuppressWarnings("unchecked")
    private static <T> Matrix<T> ofDiagonalsInternal(final Class<T> normalizedType, final T[] mainDiagonal, final T[] antiDiagonal)
            throws IllegalArgumentException, SecurityException, ArrayStoreException {
        N.checkArgument(mainDiagonal != null || antiDiagonal != null, "Both '{}' and '{}' cannot be null", cs.mainDiagonal, cs.antiDiagonal);
        N.checkArgument(N.isEmpty(mainDiagonal) || N.isEmpty(antiDiagonal) || mainDiagonal.length == antiDiagonal.length,
                "The lengths of 'mainDiagonal' and 'antiDiagonal' must be the same: mainDiagonal length={}, antiDiagonal length={}", N.len(mainDiagonal),
                N.len(antiDiagonal));

        final Class<T> elementType = normalizedType != null ? normalizedType
                : normalizeElementType((Class<T>) Matrices.resolveCommonAssignableType(mainDiagonal == null ? null : mainDiagonal.getClass().getComponentType(),
                        antiDiagonal == null ? null : antiDiagonal.getClass().getComponentType()));
        final boolean hasMain = N.notEmpty(mainDiagonal);
        final boolean hasAnti = N.notEmpty(antiDiagonal);
        final int len = N.max(N.len(mainDiagonal), N.len(antiDiagonal));
        final int overwrittenAntiCenter = hasMain && hasAnti && (len & 1) != 0 ? len >>> 1 : -1;

        // Fail fast before allocating the O(len^2) backing array when a diagonal array has a wider runtime
        // component type; skip the center cell of antiDiagonal when mainDiagonal takes precedence there.
        if (hasAnti && !elementType.isAssignableFrom(antiDiagonal.getClass().getComponentType())) {
            for (int i = 0; i < len; i++) {
                if (i != overwrittenAntiCenter) {
                    ResultRows.checkElementType(elementType, antiDiagonal[i]);
                }
            }
        }

        if (hasMain && !elementType.isAssignableFrom(mainDiagonal.getClass().getComponentType())) {
            for (final T value : mainDiagonal) {
                ResultRows.checkElementType(elementType, value);
            }
        }

        // Allocate and populate each row in a single pass while the newly allocated row is hot in L1 cache.
        final T[][] result = ResultRows.newTable(elementType, len);

        if (hasMain && hasAnti) {
            for (int i = 0, j = len - 1; i < len; i++, j--) {
                final T[] row = newIndependentRow(elementType, len);
                if (i != overwrittenAntiCenter) {
                    row[j] = antiDiagonal[i];
                }
                row[i] = mainDiagonal[i]; // NOSONAR: main diagonal intentionally wins at the center.
                result[i] = row;
            }
        } else if (hasMain) {
            for (int i = 0; i < len; i++) {
                final T[] row = newIndependentRow(elementType, len);
                row[i] = mainDiagonal[i];
                result[i] = row;
            }
        } else if (hasAnti) {
            for (int i = 0, j = len - 1; i < len; i++, j--) {
                final T[] row = newIndependentRow(elementType, len);
                row[j] = antiDiagonal[i];
                result[i] = row;
            }
        }

        return newResult(result, null, len);
    }

    /**
     * Returns the element at {@code (rowIndex, columnIndex)}.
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
     * @return the element at {@code (rowIndex, columnIndex)}, which may be {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #get(Point)
     */
    @MayReturnNull
    public T get(final int rowIndex, final int columnIndex) throws ArrayIndexOutOfBoundsException {
        return a[rowIndex][columnIndex];
    }

    /**
     * Returns the element at the specified point.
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
     * @param point the zero-based row and column indexes
     * @return the element at the specified point, which may be {@code null}
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)}
     *         or {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #get(int, int)
     */
    @MayReturnNull
    public T get(final Point point) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        return a[point.rowIndex()][point.columnIndex()];
    }

    /**
     * Sets the element at {@code (rowIndex, columnIndex)} to {@code value}.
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
     * @param value the value to store, which may be {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @throws ArrayStoreException if {@code value} is incompatible with the row's runtime component type
     * @see #set(Point, Object)
     */
    public void set(final int rowIndex, final int columnIndex, final T value) throws ArrayIndexOutOfBoundsException, ArrayStoreException {
        a[rowIndex][columnIndex] = value;
    }

    /**
     * Sets the element at the specified point to {@code value}.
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
     * @param point the zero-based row and column indexes
     * @param value the value to store, which may be {@code null}
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)}
     *         or {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @throws ArrayStoreException if {@code value} is incompatible with the row's runtime component type
     * @see #set(int, int, Object)
     */
    public void set(final Point point, final T value) throws IllegalArgumentException, ArrayIndexOutOfBoundsException, ArrayStoreException {
        N.checkArgNotNull(point, cs.point);

        a[point.rowIndex()][point.columnIndex()] = value;
    }

    /**
     * Returns the element directly above the specified cell, if present.
     * The specified cell must be within the matrix.
     * A neighbor whose value is {@code null} produces a present {@link Nullable} containing {@code null}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"A", "B"}, {"C", "D"}});
     * matrix.valueAbove(1, 0).get();        // returns "A"
     * matrix.valueAbove(1, 1).get();        // returns "B"
     * matrix.valueAbove(0, 0).isPresent();  // returns false (no row above the top edge)
     * matrix.set(0, 0, null);
     * matrix.valueAbove(1, 0).isPresent();  // returns true (the cell exists and contains null)
     * matrix.valueAbove(5, 0);              // throws IndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return a {@link Nullable} containing the value at {@code (rowIndex - 1, columnIndex)},
     *         or an empty result if the specified cell is on the top edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public Nullable<T> valueAbove(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == 0 ? Nullable.empty() : Nullable.of(a[rowIndex - 1][columnIndex]);
    }

    /**
     * Returns the element directly below the specified cell, if present.
     * The specified cell must be within the matrix.
     * A neighbor whose value is {@code null} produces a present {@link Nullable} containing {@code null}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"A", "B"}, {"C", "D"}});
     * matrix.valueBelow(0, 0).get();        // returns "C"
     * matrix.valueBelow(0, 1).get();        // returns "D"
     * matrix.valueBelow(1, 0).isPresent();  // returns false (no row below the bottom edge)
     * matrix.valueBelow(0, 5);              // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return a {@link Nullable} containing the value at {@code (rowIndex + 1, columnIndex)},
     *         or an empty result if the specified cell is on the bottom edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public Nullable<T> valueBelow(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == rowCount - 1 ? Nullable.empty() : Nullable.of(a[rowIndex + 1][columnIndex]);
    }

    /**
     * Returns the element directly to the left of the specified cell, if present.
     * The specified cell must be within the matrix.
     * A neighbor whose value is {@code null} produces a present {@link Nullable} containing {@code null}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"A", "B"}, {"C", "D"}});
     * matrix.valueLeft(0, 1).get();        // returns "A"
     * matrix.valueLeft(1, 1).get();        // returns "C"
     * matrix.valueLeft(0, 0).isPresent();  // returns false (no column to the left of the leftmost edge)
     * matrix.valueLeft(5, 0);              // throws IndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return a {@link Nullable} containing the value at {@code (rowIndex, columnIndex - 1)},
     *         or an empty result if the specified cell is on the left edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public Nullable<T> valueLeft(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == 0 ? Nullable.empty() : Nullable.of(a[rowIndex][columnIndex - 1]);
    }

    /**
     * Returns the element directly to the right of the specified cell, if present.
     * The specified cell must be within the matrix.
     * A neighbor whose value is {@code null} produces a present {@link Nullable} containing {@code null}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> matrix = Matrix.wrap(String.class, new String[][] {{"A", "B"}, {"C", "D"}});
     * matrix.valueRight(0, 0).get();        // returns "B"
     * matrix.valueRight(1, 0).get();        // returns "D"
     * matrix.valueRight(0, 1).isPresent();  // returns false (no column to the right of the rightmost edge)
     * matrix.valueRight(0, 5);              // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return a {@link Nullable} containing the value at {@code (rowIndex, columnIndex + 1)},
     *         or an empty result if the specified cell is on the right edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public Nullable<T> valueRight(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == columnCount - 1 ? Nullable.empty() : Nullable.of(a[rowIndex][columnIndex + 1]);
    }

    /**
     * Returns the live array backing the specified row.
     * Changes to the array are visible through the matrix and vice versa. After
     * {@link #flipVerticallyInPlace()}, the array backs the row at the reflected index.
     * Use {@link #rowCopy(int)} for an independent array.
     *
     * <p>The array retains its runtime component type. For explicitly typed storage, this is
     * {@link #elementType()}. A row wrapped without a type token can have a narrower component
     * type, so storing a value of type {@code T} can throw {@link ArrayStoreException}.</p>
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
     * @param rowIndex the row index (0-based)
     * @return the live row array of length {@code columnCount}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @see #rowCopy(int)
     * @see #unsafeBackingArray()
     */
    @Override
    public T[] rowView(final int rowIndex) throws IndexOutOfBoundsException {
        checkRowIndex(rowIndex);

        return a[rowIndex];
    }

    /**
     * Returns a copy of the specified row in left-to-right order.
     * Replacing an entry in the returned array leaves the matrix unchanged.
     * The array has component type {@link #elementType()} and shares the referenced objects.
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
     * @param rowIndex the row index (0-based)
     * @return a new array of length {@code columnCount}, empty when there are no columns
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @see #rowView(int)
     * @see #columnCopy(int)
     */
    @Override
    public T[] rowCopy(final int rowIndex) throws IndexOutOfBoundsException {
        checkRowIndex(rowIndex);

        return copyRowAs(a[rowIndex], arrayType);
    }

    /**
     * Returns a copy of the specified column in top-to-bottom order.
     * Replacing an entry in the returned array leaves the matrix unchanged.
     * The array has component type {@link #elementType()} and shares the referenced objects.
     *
     * <p>Each row has its own array, so a column spans multiple arrays. To traverse a single
     * column without copying it, use
     * {@link #columnMajorStream(int, int) columnMajorStream(columnIndex, columnIndex + 1)}.</p>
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
     * @param columnIndex the column index (0-based)
     * @return a new array of length {@code rowCount}, empty when there are no rows
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @see #rowCopy(int)
     * @see #rowView(int)
     */
    @Override
    public T[] columnCopy(final int columnIndex) throws IndexOutOfBoundsException {
        checkColumnIndex(columnIndex);

        final T[] res = newRow(rowCount);

        for (int i = 0; i < rowCount; i++) {
            res[i] = a[i][columnIndex];
        }

        return res;
    }

    /**
     * Copies the values of {@code row} into the specified row.
     * The existing backing array stays in place, so a previously obtained {@link #rowView(int)}
     * reflects the new values.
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
     * @param rowIndex the row index (0-based)
     * @param row the values to copy, in an array of length {@code columnCount}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @throws IllegalArgumentException if {@code row} is {@code null} or {@code row.length != columnCount}
     * @throws ArrayStoreException if a value is incompatible with the destination row's runtime component type.
     *         Earlier writes remain in effect.
     * @see #rowCopy(int)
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
     * Copies {@code column} into the specified column from top to bottom.
     * If {@code column} is a {@link #rowView(int)} of this matrix, the operation uses the
     * original values even when a write changes an entry that will be read later.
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
     * @param columnIndex the column index (0-based)
     * @param column the values to copy, in an array of length {@code rowCount}
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @throws IllegalArgumentException if {@code column} is {@code null} or {@code column.length != rowCount}
     * @throws ArrayStoreException if a value is incompatible with the destination row's runtime component type.
     *         Earlier writes remain in effect.
     * @see #columnCopy(int)
     */
    public void setColumn(final int columnIndex, final T[] column) throws IndexOutOfBoundsException, IllegalArgumentException, ArrayStoreException {
        checkColumnIndex(columnIndex);
        N.checkArgNotNull(column, cs.column);
        N.checkArgument(column.length == rowCount, MSG_COLUMN_LENGTH_MISMATCH, rowCount, column.length);

        if (rowCount == columnCount) {
            // column can alias a backing row only on a square matrix, and only column[columnIndex] can be
            // overwritten before step i = columnIndex reads it; saving that single cell avoids an O(rowCount) scan and copy.
            final T saved = column[columnIndex];

            for (int i = 0; i < columnIndex; i++) {
                a[i][columnIndex] = column[i];
            }
            a[columnIndex][columnIndex] = saved;
            for (int i = columnIndex + 1; i < rowCount; i++) {
                a[i][columnIndex] = column[i];
            }
        } else {
            for (int i = 0; i < rowCount; i++) {
                a[i][columnIndex] = column[i];
            }
        }
    }

    /**
     * Updates the specified row in place by applying {@code operator} to each element.
     * The operator runs sequentially from left to right. If an update fails, earlier
     * updates remain in effect.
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
     * matrix.updateRow(5, String::toUpperCase);                                    // throws IndexOutOfBoundsException
     * matrix.updateRow(0, (Throwables.UnaryOperator<String, RuntimeException>) null);   // throws IllegalArgumentException (null operator)
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param rowIndex the row index (0-based)
     * @param operator the function that maps each current value to its replacement
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the row
     * @throws ArrayStoreException if a value is incompatible with the destination row's runtime component type.
     *         Earlier writes remain in effect.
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
     * Updates the specified column in place by applying {@code operator} to each element.
     * The operator runs sequentially from top to bottom. If an update fails, earlier
     * updates remain in effect.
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
     * matrix.updateColumn(5, s -> s);                                                    // throws IndexOutOfBoundsException
     * matrix.updateColumn(0, (Throwables.UnaryOperator<String, RuntimeException>) null); // throws IllegalArgumentException (null operator)
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param columnIndex the column index (0-based)
     * @param operator the function that maps each current value to its replacement
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the column
     * @throws ArrayStoreException if a value is incompatible with the destination row's runtime component type.
     *         Earlier writes remain in effect.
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
     * Returns a copy of the main diagonal in top-to-bottom order.
     * The diagonal starts at the upper-left corner and follows {@code (i, i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     * The array has component type {@link #elementType()} and shares the referenced objects.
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
     * @return a new array of length {@code min(rowCount, columnCount)}, empty if either dimension is zero
     * @see #mainDiagonalStream()
     * @see #mainDiagonalPoints()
     */
    @Override
    public T[] mainDiagonalCopy() {
        final int len = diagonalLength();
        final T[] res = newRow(len);

        for (int i = 0; i < len; i++) {
            res[i] = a[i][i]; // NOSONAR
        }

        return res;
    }

    /**
     * Copies {@code mainDiagonal} onto the main diagonal from top to bottom.
     * Entry {@code i} supplies the value at {@code (i, i)}.
     * If the input is a {@link #rowView(int)} of this matrix, the operation uses the
     * original values of that row.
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
     * @param mainDiagonal the values to copy, in an array of length {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
     * @throws ArrayStoreException if a value is incompatible with the destination row's
     *         runtime component type. Earlier writes remain in effect.
     * @see #mainDiagonalCopy()
     */
    @Override
    public void setMainDiagonal(final T[] mainDiagonal) throws IllegalArgumentException, ArrayStoreException {
        N.checkArgNotNull(mainDiagonal, cs.mainDiagonal);
        final int len = diagonalLength();
        N.checkArgument(mainDiagonal.length == len, MSG_DIAGONAL_LENGTH_MISMATCH, len, mainDiagonal.length);

        for (int i = 0; i < len; i++) {
            a[i][i] = mainDiagonal[i];
        }
    }

    /**
     * Updates the main diagonal in place by applying {@code operator} from top to bottom.
     * The diagonal starts at the upper-left corner and follows {@code (i, i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     * The operator runs sequentially. If an update fails, earlier updates remain in effect.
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
     * matrix.updateMainDiagonal((Throwables.UnaryOperator<Integer, RuntimeException>) null); // throws IllegalArgumentException (null operator)
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param operator the function that maps each current value to its replacement
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the main diagonal
     * @throws ArrayStoreException if a result is incompatible with the destination row's runtime component type
     * @see #mainDiagonalCopy()
     */
    public <E extends Exception> void updateMainDiagonal(final Throwables.UnaryOperator<T, E> operator)
            throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(operator, cs.operator);

        final int len = diagonalLength();

        for (int i = 0; i < len; i++) {
            final T[] row = a[i];
            row[i] = operator.apply(row[i]);
        }
    }

    /**
     * Returns a copy of the anti-diagonal in top-to-bottom order.
     * The diagonal starts at the upper-right corner and follows {@code (i, columnCount - 1 - i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     * The array has component type {@link #elementType()} and shares the referenced objects.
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
     * @return a new array of length {@code min(rowCount, columnCount)}, empty if either dimension is zero
     * @see #antiDiagonalStream()
     * @see #antiDiagonalPoints()
     */
    @Override
    public T[] antiDiagonalCopy() {
        final int len = diagonalLength();
        final T[] res = newRow(len);

        for (int i = 0; i < len; i++) {
            res[i] = a[i][columnCount - i - 1];
        }

        return res;
    }

    /**
     * Sets the anti-diagonal using values supplied in top-to-bottom order.
     * Entry {@code i} supplies the value at {@code (i, columnCount - 1 - i)}.
     * If the input is a {@link #rowView(int)} of this matrix, the operation uses the
     * original values of that row.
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
     * @param antiDiagonal the values to copy, in an array of length {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
     * @throws ArrayStoreException if a value is incompatible with the destination row's
     *         runtime component type. Earlier writes remain in effect.
     * @see #antiDiagonalCopy()
     */
    @Override
    public void setAntiDiagonal(final T[] antiDiagonal) throws IllegalArgumentException, ArrayStoreException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);
        final int len = diagonalLength();
        N.checkArgument(antiDiagonal.length == len, MSG_DIAGONAL_LENGTH_MISMATCH, len, antiDiagonal.length);

        if (columnCount == len) {
            // antiDiagonal can alias a backing row only when row length equals diagonal length.
            // Distinct backing rows mean at most one store can overwrite an unread input; save just that cell
            // and keep top-to-bottom write order for covariant rows that may reject a value.
            int savedIndex = -1;
            T saved = null;

            for (int i = 0, j = columnCount - 1; i < len; i++, j--) {
                if (i < j && a[i] == antiDiagonal) {
                    savedIndex = j;
                    saved = antiDiagonal[j];
                }

                a[i][j] = i == savedIndex ? saved : antiDiagonal[i];
            }
        } else {
            for (int i = 0, j = columnCount - 1; i < len; i++, j--) {
                a[i][j] = antiDiagonal[i];
            }
        }
    }

    /**
     * Updates the anti-diagonal in place by applying {@code operator} from top to bottom.
     * The diagonal starts at the upper-right corner and follows {@code (i, columnCount - 1 - i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     * The operator runs sequentially. If an update fails, earlier updates remain in effect.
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
     * matrix.updateAntiDiagonal((Throwables.UnaryOperator<Integer, RuntimeException>) null); // throws IllegalArgumentException (null operator)
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param operator the function that maps each current value to its replacement
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the anti-diagonal
     * @throws ArrayStoreException if a result is incompatible with the destination row's runtime component type
     * @see #antiDiagonalCopy()
     */
    public <E extends Exception> void updateAntiDiagonal(final Throwables.UnaryOperator<T, E> operator)
            throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(operator, cs.operator);

        final int len = diagonalLength();

        for (int i = 0, col = columnCount - 1; i < len; i++, col--) {
            final T[] row = a[i];
            row[col] = operator.apply(row[col]);
        }
    }

    /**
     * Updates every cell in place by applying {@code operator} to the current cell value, which may be {@code null}.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code operator} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If an update fails, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.
     * Completed updates remain in effect.</p>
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
     * @param <E> the type of exception the operator may throw
     * @param operator the function that supplies the replacement for each cell
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while computing a replacement
     * @throws ArrayStoreException if a replacement is incompatible with the destination row's runtime component type
     * @see #map(Throwables.UnaryOperator)
     */
    public <E extends Exception> void updateAll(final Throwables.UnaryOperator<T, E> operator) throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(operator, cs.operator);

        if (isEmpty()) {
            return;
        }

        final T[][] rows = a;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * Updates every cell in place by applying {@code mapper} to the zero-based row and column indexes.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code mapper} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If an update fails, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.
     * Completed updates remain in effect.</p>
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
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function that supplies the replacement for each cell
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while computing a replacement
     * @throws ArrayStoreException if a replacement is incompatible with the destination row's runtime component type
     */
    public <E extends Exception> void updateAll(final Throwables.IntBiFunction<? extends T, E> mapper) throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return;
        }

        final T[][] rows = a;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * Replaces each matching cell in place with {@code newValue}.
     * The predicate tests the current cell value, which may be {@code null}.
     * Nonmatching cells are left unchanged.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code predicate} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If an update fails, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.
     * Completed updates remain in effect.</p>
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
     * @param <E> the type of exception the predicate may throw
     * @param predicate the test that selects cells to replace
     * @param newValue the replacement value, which may be {@code null}
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a cell
     * @throws ArrayStoreException if a replacement is incompatible with the destination row's runtime component type
     */
    public <E extends Exception> void replaceIf(final Throwables.Predicate<? super T, E> predicate, final T newValue)
            throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        final T[][] rows = a;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * Replaces each matching cell in place with {@code newValue}.
     * The predicate tests the zero-based row and column indexes. Nonmatching cells are left unchanged.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code predicate} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If an update fails, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.
     * Completed updates remain in effect.</p>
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
     * @param <E> the type of exception the predicate may throw
     * @param predicate the test that selects cells to replace
     * @param newValue the replacement value, which may be {@code null}
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a cell
     * @throws ArrayStoreException if a replacement is incompatible with the destination row's runtime component type
     */
    public <E extends Exception> void replaceIf(final Throwables.IntBiPredicate<E> predicate, final T newValue)
            throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        final T[][] rows = a;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * Returns a matrix obtained by applying {@code mapper} to each cell value.
     * The result has the same shape as this matrix and independent rows.
     * The result uses this matrix's runtime element type. To choose another type, use
     * {@link #map(Throwables.Function, Class)}.
     * Each cell stores the reference returned by the mapper, including {@code null}.
     * If the mapper returns the same mutable object for two cells, both cells share it.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code mapper} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function to apply to each cell value (cell values may be {@code null})
     * @return a matrix of the mapped values with the same shape as this matrix
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping a cell
     * @throws ArrayStoreException if a mapped value is incompatible with this matrix's runtime element type
     * @see #updateAll(Throwables.UnaryOperator)
     */
    public <E extends Exception> Matrix<T> map(final Throwables.UnaryOperator<T, E> mapper) throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(mapper, cs.mapper);

        return mapInternal(mapper, storageType());
    }

    /**
     * Returns a {@link Matrix} obtained by applying {@code mapper} to each cell value.
     * The result has the same shape as this matrix and independent rows.
     * The result retains the normalized {@code targetElementType} even when empty.
     * Each cell stores the reference returned by the mapper, including {@code null}.
     * If the mapper returns the same mutable object for two cells, both cells share it.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code mapper} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * @param <R> the element type of the result
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function to apply to each cell value (cell values may be {@code null})
     * @param targetElementType the runtime element type for the result, with primitive scalar types
     *        normalized to their wrapper classes
     * @return a matrix of the mapped values with the same shape as this matrix
     * @throws IllegalArgumentException if {@code mapper} or {@code targetElementType} is {@code null},
     *         or if {@code targetElementType} is {@code void.class} or an array type with at least 254 dimensions
     * @throws E if {@code mapper} throws while mapping a cell
     * @throws ArrayStoreException if a mapped value is incompatible with the normalized result element type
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
     * @throws E if {@code mapper} throws while processing a visited cell
     * @throws ArrayStoreException if the {@code mapper} result is not assignable to {@code resultElementType}
     */
    private <R, E extends Exception> Matrix<R> mapInternal(final Throwables.Function<? super T, ? extends R, E> mapper, final Class<R> resultElementType)
            throws E, ArrayStoreException {
        if (isEmpty()) {
            return newBlankResult(resultElementType, rowCount, columnCount);
        }

        final T[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final R[][] result = ResultRows.newTable(resultElementType, rowCount);
            Matrices.forEachCallbackBlock(rowCount, cols, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final R first = mapper.apply(row[fromCol]);
                    ResultRows.checkElementType(resultElementType, first);

                    final R[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, resultElementType);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = mapper.apply(row[j]);
                    }
                }
            });
            return newResult(result, null, cols);
        }

        // A callback may fail at the first cell. Allocate the table and each row only after its first value succeeds.
        R[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final T[] row = rows[i];
            final R first = mapper.apply(row[0]);
            ResultRows.checkElementType(resultElementType, first);
            if (result == null) {
                result = ResultRows.newTable(resultElementType, rowCount);
            }

            final R[] resultRow = newIndependentRow(resultElementType, cols);
            resultRow[0] = first;
            for (int j = 1; j < cols; j++) {
                resultRow[j] = mapper.apply(row[j]);
            }

            result[i] = resultRow;
        }

        return newResult(result, null, cols);
    }

    /**
     * Returns a {@link BooleanMatrix} obtained by applying {@code mapper} to each cell value.
     * The result has the same shape as this matrix and independent rows.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code mapper} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * numMatrix.mapToBoolean((Throwables.ToBooleanFunction<Integer, RuntimeException>) null);   // throws IllegalArgumentException (null mapper)
     * }</pre>
     *
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function to apply to each cell value (cell values may be {@code null})
     * @return a matrix of the mapped values with the same shape as this matrix,
     *         or {@link BooleanMatrix#empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping a cell
     */
    public <E extends Exception> BooleanMatrix mapToBoolean(final Throwables.ToBooleanFunction<? super T, E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return BooleanMatrix.newBlankResult(rowCount, columnCount);
        }

        final T[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final boolean[][] result = new boolean[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final boolean first = mapper.applyAsBoolean(row[fromCol]);
                    final boolean[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, boolean[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsBoolean(row[j]);
                    }
                }
            });
            return BooleanMatrix.wrapResult(result, cols);
        }

        boolean[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final T[] row = rows[i];
            final boolean first = mapper.applyAsBoolean(row[0]);
            if (result == null) {
                result = new boolean[rowCount][];
            }

            final boolean[] resultRow = new boolean[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = mapper.applyAsBoolean(row[j]);
            }

            result[i] = resultRow;
        }

        return BooleanMatrix.wrapResult(result, cols);
    }

    /**
     * Returns a {@link ByteMatrix} obtained by applying {@code mapper} to each cell value.
     * The result has the same shape as this matrix and independent rows.
     * The mapper determines how to handle {@code null} cells and any loss of precision during conversion.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code mapper} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * matrix.mapToByte((Throwables.ToByteFunction<Integer, RuntimeException>) null);   // throws IllegalArgumentException (null mapper)
     * }</pre>
     *
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function to apply to each cell value (cell values may be {@code null})
     * @return a matrix of the mapped values with the same shape as this matrix,
     *         or {@link ByteMatrix#empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping a cell
     */
    public <E extends Exception> ByteMatrix mapToByte(final Throwables.ToByteFunction<? super T, E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return ByteMatrix.newBlankResult(rowCount, columnCount);
        }

        final T[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final byte[][] result = new byte[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final byte first = mapper.applyAsByte(row[fromCol]);
                    final byte[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, byte[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsByte(row[j]);
                    }
                }
            });
            return ByteMatrix.wrapResult(result, cols);
        }

        byte[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final T[] row = rows[i];
            final byte first = mapper.applyAsByte(row[0]);
            if (result == null) {
                result = new byte[rowCount][];
            }

            final byte[] resultRow = new byte[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = mapper.applyAsByte(row[j]);
            }

            result[i] = resultRow;
        }

        return ByteMatrix.wrapResult(result, cols);
    }

    /**
     * Returns a {@link CharMatrix} obtained by applying {@code mapper} to each cell value.
     * The result has the same shape as this matrix and independent rows.
     * The mapper determines how to handle {@code null} cells and any loss of precision during conversion.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code mapper} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * scores.mapToChar((Throwables.ToCharFunction<Integer, RuntimeException>) null);   // throws IllegalArgumentException (null mapper)
     * }</pre>
     *
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function to apply to each cell value (cell values may be {@code null})
     * @return a matrix of the mapped values with the same shape as this matrix,
     *         or {@link CharMatrix#empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping a cell
     */
    public <E extends Exception> CharMatrix mapToChar(final Throwables.ToCharFunction<? super T, E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return CharMatrix.newBlankResult(rowCount, columnCount);
        }

        final T[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final char[][] result = new char[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Character.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final char first = mapper.applyAsChar(row[fromCol]);
                    final char[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, char[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsChar(row[j]);
                    }
                }
            });
            return CharMatrix.wrapResult(result, cols);
        }

        char[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final T[] row = rows[i];
            final char first = mapper.applyAsChar(row[0]);
            if (result == null) {
                result = new char[rowCount][];
            }

            final char[] resultRow = new char[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = mapper.applyAsChar(row[j]);
            }

            result[i] = resultRow;
        }

        return CharMatrix.wrapResult(result, cols);
    }

    /**
     * Returns a {@link ShortMatrix} obtained by applying {@code mapper} to each cell value.
     * The result has the same shape as this matrix and independent rows.
     * The mapper determines how to handle {@code null} cells and any loss of precision during conversion.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code mapper} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * matrix.mapToShort((Throwables.ToShortFunction<Integer, RuntimeException>) null);   // throws IllegalArgumentException (null mapper)
     * }</pre>
     *
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function to apply to each cell value (cell values may be {@code null})
     * @return a matrix of the mapped values with the same shape as this matrix,
     *         or {@link ShortMatrix#empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping a cell
     */
    public <E extends Exception> ShortMatrix mapToShort(final Throwables.ToShortFunction<? super T, E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return ShortMatrix.newBlankResult(rowCount, columnCount);
        }

        final T[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final short[][] result = new short[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Short.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final short first = mapper.applyAsShort(row[fromCol]);
                    final short[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, short[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsShort(row[j]);
                    }
                }
            });
            return ShortMatrix.wrapResult(result, cols);
        }

        short[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final T[] row = rows[i];
            final short first = mapper.applyAsShort(row[0]);
            if (result == null) {
                result = new short[rowCount][];
            }

            final short[] resultRow = new short[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = mapper.applyAsShort(row[j]);
            }

            result[i] = resultRow;
        }

        return ShortMatrix.wrapResult(result, cols);
    }

    /**
     * Returns an {@link IntMatrix} obtained by applying {@code mapper} to each cell value.
     * The result has the same shape as this matrix and independent rows.
     * The mapper determines how to handle {@code null} cells and any loss of precision during conversion.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code mapper} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * matrix.mapToInt((Throwables.ToIntFunction<Integer, RuntimeException>) null);   // throws IllegalArgumentException (null mapper)
     * }</pre>
     *
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function to apply to each cell value (cell values may be {@code null})
     * @return a matrix of the mapped values with the same shape as this matrix,
     *         or {@link IntMatrix#empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping a cell
     */
    public <E extends Exception> IntMatrix mapToInt(final Throwables.ToIntFunction<? super T, E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return IntMatrix.newBlankResult(rowCount, columnCount);
        }

        final T[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final int[][] result = new int[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final int first = mapper.applyAsInt(row[fromCol]);
                    final int[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, int[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsInt(row[j]);
                    }
                }
            });
            return IntMatrix.wrapResult(result, cols);
        }

        int[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final T[] row = rows[i];
            final int first = mapper.applyAsInt(row[0]);
            if (result == null) {
                result = new int[rowCount][];
            }

            final int[] resultRow = new int[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = mapper.applyAsInt(row[j]);
            }

            result[i] = resultRow;
        }

        return IntMatrix.wrapResult(result, cols);
    }

    /**
     * Returns a {@link LongMatrix} obtained by applying {@code mapper} to each cell value.
     * The result has the same shape as this matrix and independent rows.
     * The mapper determines how to handle {@code null} cells and any loss of precision during conversion.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code mapper} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * matrix.mapToLong((Throwables.ToLongFunction<Integer, RuntimeException>) null);   // throws IllegalArgumentException (null mapper)
     * }</pre>
     *
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function to apply to each cell value (cell values may be {@code null})
     * @return a matrix of the mapped values with the same shape as this matrix,
     *         or {@link LongMatrix#empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping a cell
     */
    public <E extends Exception> LongMatrix mapToLong(final Throwables.ToLongFunction<? super T, E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return LongMatrix.newBlankResult(rowCount, columnCount);
        }

        final T[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final long[][] result = new long[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final long first = mapper.applyAsLong(row[fromCol]);
                    final long[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, long[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsLong(row[j]);
                    }
                }
            });
            return LongMatrix.wrapResult(result, cols);
        }

        long[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final T[] row = rows[i];
            final long first = mapper.applyAsLong(row[0]);
            if (result == null) {
                result = new long[rowCount][];
            }

            final long[] resultRow = new long[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = mapper.applyAsLong(row[j]);
            }

            result[i] = resultRow;
        }

        return LongMatrix.wrapResult(result, cols);
    }

    /**
     * Returns a {@link FloatMatrix} obtained by applying {@code mapper} to each cell value.
     * The result has the same shape as this matrix and independent rows.
     * The mapper determines how to handle {@code null} cells and any loss of precision during conversion.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code mapper} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * matrix.mapToFloat((Throwables.ToFloatFunction<Integer, RuntimeException>) null);   // throws IllegalArgumentException (null mapper)
     * }</pre>
     *
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function to apply to each cell value (cell values may be {@code null})
     * @return a matrix of the mapped values with the same shape as this matrix,
     *         or {@link FloatMatrix#empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping a cell
     */
    public <E extends Exception> FloatMatrix mapToFloat(final Throwables.ToFloatFunction<? super T, E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return FloatMatrix.newBlankResult(rowCount, columnCount);
        }

        final T[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final float[][] result = new float[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final float first = mapper.applyAsFloat(row[fromCol]);
                    final float[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, float[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsFloat(row[j]);
                    }
                }
            });
            return FloatMatrix.wrapResult(result, cols);
        }

        float[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final T[] row = rows[i];
            final float first = mapper.applyAsFloat(row[0]);
            if (result == null) {
                result = new float[rowCount][];
            }

            final float[] resultRow = new float[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = mapper.applyAsFloat(row[j]);
            }

            result[i] = resultRow;
        }

        return FloatMatrix.wrapResult(result, cols);
    }

    /**
     * Returns a {@link DoubleMatrix} obtained by applying {@code mapper} to each cell value.
     * The result has the same shape as this matrix and independent rows.
     * The mapper determines how to handle {@code null} cells and any loss of precision during conversion.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code mapper} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * matrix.mapToDouble((Throwables.ToDoubleFunction<Integer, RuntimeException>) null);   // throws IllegalArgumentException (null mapper)
     * }</pre>
     *
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function to apply to each cell value (cell values may be {@code null})
     * @return a matrix of the mapped values with the same shape as this matrix,
     *         or {@link DoubleMatrix#empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping a cell
     */
    public <E extends Exception> DoubleMatrix mapToDouble(final Throwables.ToDoubleFunction<? super T, E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return DoubleMatrix.newBlankResult(rowCount, columnCount);
        }

        final T[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final double[][] result = new double[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final double first = mapper.applyAsDouble(row[fromCol]);
                    final double[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, double[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsDouble(row[j]);
                    }
                }
            });
            return DoubleMatrix.wrapResult(result, cols);
        }

        double[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final T[] row = rows[i];
            final double first = mapper.applyAsDouble(row[0]);
            if (result == null) {
                result = new double[rowCount][];
            }

            final double[] resultRow = new double[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = mapper.applyAsDouble(row[j]);
            }

            result[i] = resultRow;
        }

        return DoubleMatrix.wrapResult(result, cols);
    }

    /**
     * Sets every cell of this matrix to {@code value} in place.
     * All cells receive the same reference.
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
     * @param value the value to store, which may be {@code null}
     * @throws ArrayStoreException if a row cannot store {@code value}. Earlier writes remain in effect.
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
     * Copies values from {@code source} into this matrix starting at {@code (0, 0)}.
     * Each source row can have a different length. Only cells that fit are copied.
     * A {@code null} row leaves the corresponding destination row unchanged.
     *
     * <p>Source rows may be live arrays returned by {@link #rowView(int)}. With covariant arrays,
     * the outer {@code source} array can itself be a backing row.
     * Overlapping copies use the row references and values in place when the call began.</p>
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
     * @param source the array of rows to copy
     * @throws IllegalArgumentException if {@code source} is {@code null}
     * @throws ArrayStoreException if a value is incompatible with its destination row's runtime component type.
     *         Earlier writes remain in effect.
     * @see #copyFrom(int, int, Object[][])
     */
    public void copyFrom(final T[][] source) throws IllegalArgumentException, ArrayStoreException {
        copyFrom(0, 0, source);
    }

    /**
     * Copies values from {@code source} into this matrix starting at {@code (destRowIndex, destColumnIndex)}.
     * Each source row can have a different length. Only cells that fit are copied.
     * A {@code null} row leaves the corresponding destination row unchanged.
     * Starting at {@code rowCount} or {@code columnCount} copies no cells.
     *
     * <p>Source rows may be live arrays returned by {@link #rowView(int)}. With covariant arrays,
     * the outer {@code source} array can itself be a backing row.
     * Overlapping copies use the row references and values in place when the call began.</p>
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
     * @param destRowIndex the starting row index in {@code [0, rowCount]}
     * @param destColumnIndex the starting column index in {@code [0, columnCount]}
     * @param source the array of rows to copy
     * @throws IndexOutOfBoundsException if {@code destRowIndex} is outside {@code [0, rowCount]}
     *         or {@code destColumnIndex} is outside {@code [0, columnCount]}
     * @throws IllegalArgumentException if {@code source} is {@code null}
     * @throws ArrayStoreException if a value is incompatible with its destination row's runtime component type.
     *         Earlier writes remain in effect.
     * @see #copyFrom(Object[][])
     */
    public void copyFrom(final int destRowIndex, final int destColumnIndex, final T[][] source)
            throws IndexOutOfBoundsException, IllegalArgumentException, ArrayStoreException {
        copyRowsFrom(destRowIndex, destColumnIndex, source);
    }

    @Override
    void copyRowsForward(final T[][] source, final int destRowIndex, final int destColumnIndex, final int rows, final int columns) {
        for (int i = 0; i < rows; i++) {
            final T[] row = source[i];
            if (row == null || row.length == 0) {
                continue;
            }

            final T[] destination = a[destRowIndex + i];
            if (columns == 1 || row.length == 1) {
                destination[destColumnIndex] = row[0];
            } else if (row != destination || destColumnIndex != 0) {
                System.arraycopy(row, 0, destination, destColumnIndex, Math.min(row.length, columns));
            }
        }
    }

    /**
     * Returns a copy of this matrix with independent rows.
     * Replacing a cell in one matrix leaves the other matrix unchanged.
     * The copy shares the referenced objects.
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
     * @return a matrix with the same shape and values as this matrix
     * @see #copyRows(int, int)
     * @see #copyColumns(int, int)
     * @see #copyRegion(int, int, int, int)
     */
    @Override
    public Matrix<T> copy() {
        return copyRows(0, rowCount);
    }

    /**
     * Returns a copy of the rows in {@code [fromRowIndex, toRowIndex)}.
     * The result has independent rows and retains the column count even when the range is empty.
     * The copy shares the referenced objects.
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
     * @return a matrix of shape {@code (toRowIndex - fromRowIndex) x columnCount}
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     * @see #copyColumns(int, int)
     * @see #copyRegion(int, int, int, int)
     */
    @Override
    public Matrix<T> copyRows(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        final int resultRowCount = toRowIndex - fromRowIndex;

        final T[][] c = newTable(resultRowCount);

        for (int i = fromRowIndex; i < toRowIndex; i++) {
            c[i - fromRowIndex] = copyRowAs(a[i], arrayType);
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Returns a copy of the rectangular region defined by the given row and column ranges.
     * The result has independent rows. An empty range sets only its own dimension to zero.
     * The copy shares the referenced objects.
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
     * @return a matrix of shape {@code (toRowIndex - fromRowIndex) x (toColumnIndex - fromColumnIndex)}
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         {@code fromRowIndex > toRowIndex}, {@code fromColumnIndex < 0},
     *         {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     * @see #copyRows(int, int)
     * @see #copyColumns(int, int)
     */
    @Override
    public Matrix<T> copyRegion(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex)
            throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        final int resultRowCount = toRowIndex - fromRowIndex;
        final int resultColumnCount = toColumnIndex - fromColumnIndex;

        if (resultColumnCount == columnCount) {
            return copyRows(fromRowIndex, toRowIndex);
        }

        if (resultRowCount == 0 || resultColumnCount == 0) {
            return newBlankResult(resultRowCount, resultColumnCount);
        }

        final T[][] c = newTable(resultRowCount);

        for (int i = fromRowIndex; i < toRowIndex; i++) {
            c[i - fromRowIndex] = java.util.Arrays.copyOfRange(a[i], fromColumnIndex, toColumnIndex, arrayType);
        }

        return wrapResult(c, resultColumnCount);
    }

    /**
     * Returns a matrix of the requested shape, keeping overlapping cells at their original coordinates.
     * Rows and columns can grow or shrink independently. Excess rows are removed from the bottom
     * and excess columns from the right. New cells are filled with {@code null}.
     *
     * <p>Use {@link #pad(int, int, int, int)} to add a border without discarding any cells.</p>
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
     * @param newRowCount the non-negative number of rows in the result
     * @param newColumnCount the non-negative number of columns in the result
     * @return a matrix of shape {@code newRowCount x newColumnCount} with independent rows
     * @throws IllegalArgumentException if either dimension is negative
     * @see #resize(int, int, Object)
     * @see #pad(int, int, int, int)
     * @see #reshape(int, int)
     */
    @Override
    public Matrix<T> resize(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        return resize(newRowCount, newColumnCount, null);
    }

    /**
     * Returns a matrix of the requested shape, keeping overlapping cells at their original coordinates.
     * Rows and columns can grow or shrink independently. Excess rows are removed from the bottom
     * and excess columns from the right. New cells are filled with {@code defaultValue}.
     *
     * <p>Use {@link #pad(int, int, int, int, Object)} to add a border without discarding any cells.</p>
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
     * @param newRowCount the non-negative number of rows in the result
     * @param newColumnCount the non-negative number of columns in the result
     * @param defaultValue the value for new cells, which may be {@code null}
     * @return a matrix of shape {@code newRowCount x newColumnCount} with independent rows
     * @throws IllegalArgumentException if either dimension is negative
     * @throws ArrayStoreException if the result adds cells and {@code defaultValue} is incompatible with
     *         this matrix's runtime element type
     * @see #resize(int, int)
     * @see #pad(int, int, int, int, Object)
     */
    public Matrix<T> resize(final int newRowCount, final int newColumnCount, final T defaultValue) throws IllegalArgumentException, ArrayStoreException {
        checkNewShape(newRowCount, newColumnCount);

        if (newRowCount <= rowCount && newColumnCount <= columnCount) {
            return copyRegion(0, newRowCount, 0, newColumnCount);
        }

        return copyWithPadding(newRowCount, newColumnCount, 0, 0, defaultValue);
    }

    /**
     * Returns a copy of this matrix with padding on the four edges.
     * The original cell at {@code (i, j)} appears at {@code (padTop + i, padLeft + j)}.
     * All original cells are preserved. New cells are filled with {@code null}.
     *
     * <p>Use {@link #resize(int, int)} to specify the dimensions of the result directly.</p>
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
     * @param padTop the non-negative number of rows to add above the matrix
     * @param padBottom the non-negative number of rows to add below the matrix
     * @param padLeft the non-negative number of columns to add on the left
     * @param padRight the non-negative number of columns to add on the right
     * @return a matrix of shape {@code (padTop + rowCount + padBottom) x (padLeft + columnCount + padRight)}
     *         with independent rows
     * @throws IllegalArgumentException if any padding width is negative or a resulting dimension exceeds
     *         {@code Integer.MAX_VALUE}
     * @see #pad(int, int, int, int, Object)
     * @see #resize(int, int)
     */
    @Override
    public Matrix<T> pad(final int padTop, final int padBottom, final int padLeft, final int padRight) throws IllegalArgumentException {
        return pad(padTop, padBottom, padLeft, padRight, null);
    }

    /**
     * Returns a copy of this matrix with padding on the four edges.
     * The original cell at {@code (i, j)} appears at {@code (padTop + i, padLeft + j)}.
     * All original cells are preserved. New cells are filled with {@code defaultValue}.
     *
     * <p>Use {@link #resize(int, int, Object)} to specify the dimensions of the result directly.</p>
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
     * @param padTop the non-negative number of rows to add above the matrix
     * @param padBottom the non-negative number of rows to add below the matrix
     * @param padLeft the non-negative number of columns to add on the left
     * @param padRight the non-negative number of columns to add on the right
     * @param defaultValue the value for new cells, which may be {@code null}
     * @return a matrix of shape {@code (padTop + rowCount + padBottom) x (padLeft + columnCount + padRight)}
     *         with independent rows
     * @throws IllegalArgumentException if any padding width is negative or a resulting dimension exceeds
     *         {@code Integer.MAX_VALUE}
     * @throws ArrayStoreException if the result adds cells and {@code defaultValue} is incompatible with
     *         this matrix's runtime element type
     * @see #pad(int, int, int, int)
     * @see #resize(int, int, Object)
     */
    public Matrix<T> pad(final int padTop, final int padBottom, final int padLeft, final int padRight, final T defaultValue)
            throws IllegalArgumentException, ArrayStoreException {
        checkPadding(padTop, padBottom, padLeft, padRight);

        if (padTop == 0 && padBottom == 0 && padLeft == 0 && padRight == 0) {
            return copy();
        }

        return copyWithPadding(padTop + rowCount + padBottom, padLeft + columnCount + padRight, padTop, padLeft, defaultValue);
    }

    /**
     * Copies the retained rectangle at the given offset. Both callers have checked
     * the dimensions and handled pure truncation, so a nonempty result adds cells.
     */
    private Matrix<T> copyWithPadding(final int newRowCount, final int newColumnCount, final int padTop, final int padLeft, final T defaultValue) {
        if (newRowCount == 0 || newColumnCount == 0 || (isEmpty() && defaultValue == null)) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        // A legacy matrix may have narrower storage than its static type. Reject an
        // incompatible fill before allocating an arbitrarily large result.
        ResultRows.checkElementType(elementType, defaultValue);

        final T[][] result = newTable(newRowCount);
        final int retainedRows = columnCount == 0 ? 0 : Math.min(rowCount, newRowCount - padTop);
        final int retainedColumns = Math.min(columnCount, newColumnCount - padLeft);
        final int rightStart = padLeft + retainedColumns;
        final boolean fillLeft = defaultValue != null && padLeft > 0;
        final boolean fillRight = defaultValue != null && rightStart < newColumnCount;

        for (int i = 0; i < retainedRows; i++) {
            final T[] dst;
            if (padLeft == 0) {
                dst = newColumnCount == columnCount ? copyRowAs(a[i], arrayType) : java.util.Arrays.copyOf(a[i], newColumnCount, arrayType);
            } else {
                dst = newRow(newColumnCount);
                System.arraycopy(a[i], 0, dst, padLeft, retainedColumns);
            }

            if (fillLeft) {
                java.util.Arrays.fill(dst, 0, padLeft, defaultValue);
            }
            if (fillRight) {
                java.util.Arrays.fill(dst, rightStart, newColumnCount, defaultValue);
            }
            result[padTop + i] = dst;
        }

        // Walk the top and bottom padding as one range, skipping the retained rows.
        // A non-null fill needs only one Arrays.fill. Clone that row for each later index.
        final int paddingRows = newRowCount - retainedRows;
        T[] template = null;
        for (int i = 0; i < paddingRows; i++) {
            final int index = i < padTop ? i : i + retainedRows;
            if (defaultValue == null) {
                result[index] = newRow(newColumnCount);
            } else if (template == null) {
                template = newRow(newColumnCount);
                java.util.Arrays.fill(template, defaultValue);
                result[index] = template;
            } else {
                result[index] = template.clone();
            }
        }

        return wrapResult(result, newColumnCount);
    }

    /**
     * Reverses the elements of each row in place.
     * The element at {@code (i, j)} moves to {@code (i, columnCount - 1 - j)}.
     * Existing {@linkplain #rowView(int) row views} reflect the reversed order.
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
     * Returns a copy of this matrix with the elements of each row in reverse order.
     * The element at {@code (i, j)} appears at {@code (i, columnCount - 1 - j)} in the result.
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
     * @return a matrix of shape {@code rowCount x columnCount} with independent rows
     * @see #flipHorizontallyInPlace()
     * @see #flipVertically()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public Matrix<T> flipHorizontally() {
        return reverseColumns(false);
    }

    /**
     * Returns a copy of this matrix with the rows in reverse order.
     * The element at {@code (i, j)} appears at {@code (rowCount - 1 - i, j)} in the result.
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
     * @return a matrix of shape {@code rowCount x columnCount} with independent rows
     * @see #flipVerticallyInPlace()
     * @see #flipHorizontally()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public Matrix<T> flipVertically() {
        final T[][] c = newTable(rowCount);

        for (int i = 0; i < rowCount; i++) {
            c[i] = copyRowAs(a[rowCount - i - 1], arrayType);
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Returns a copy of this matrix rotated 90 degrees clockwise.
     * The element at {@code (i, j)} appears at {@code (j, rowCount - 1 - i)} in the result.
     * The dimensions swap even for empty matrices, so {@code 0 x N} becomes {@code N x 0} and vice versa.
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
     * @return a matrix of shape {@code columnCount x rowCount} with independent rows
     * @see #rotate180()
     * @see #rotate270()
     * @see #transpose()
     */
    @Override
    public Matrix<T> rotate90() {
        return transposeCopy(TransposeOrder.CLOCKWISE);
    }

    /**
     * Returns a copy of this matrix rotated 180 degrees.
     * The element at {@code (i, j)} appears at {@code (rowCount - 1 - i, columnCount - 1 - j)} in the result.
     * This is equivalent to {@code rotate90().rotate90()}.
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
     * @return a matrix of shape {@code rowCount x columnCount} with independent rows
     * @see #rotate90()
     * @see #rotate270()
     */
    @Override
    public Matrix<T> rotate180() {
        return reverseColumns(true);
    }

    private Matrix<T> reverseColumns(final boolean reverseRowOrder) {
        if (columnCount < 2) {
            return reverseRowOrder ? flipVertically() : copy();
        }

        final T[][] result = newTable(rowCount);
        final int lastColumn = columnCount - 1;
        for (int i = 0; i < rowCount; i++) {
            final T[] srcRow = a[reverseRowOrder ? rowCount - i - 1 : i];
            // Legacy matrices may contain narrower rows. Allocate from the matrix type
            // so the result accepts the same writes as copy() and transpose().
            final T[] dstRow = newRow(columnCount);
            for (int j = 0; j < columnCount; j++) {
                dstRow[j] = srcRow[lastColumn - j];
            }
            result[i] = dstRow;
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Returns a copy of this matrix rotated 270 degrees clockwise (90 degrees counterclockwise).
     * The element at {@code (i, j)} appears at {@code (columnCount - 1 - j, i)} in the result.
     * The dimensions swap even for empty matrices, so {@code 0 x N} becomes {@code N x 0} and vice versa.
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
     * @return a matrix of shape {@code columnCount x rowCount} with independent rows
     * @see #rotate90()
     * @see #rotate180()
     * @see #transpose()
     */
    @Override
    public Matrix<T> rotate270() {
        return transposeCopy(TransposeOrder.COUNTERCLOCKWISE);
    }

    /**
     * Returns the transpose of this matrix.
     * The element at {@code (i, j)} appears at {@code (j, i)} in the result.
     * The dimensions swap even for empty matrices, so {@code 0 x N} becomes {@code N x 0} and vice versa.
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
     * @return a matrix of shape {@code columnCount x rowCount} with independent rows
     * @see #rotate90()
     * @see #rotate270()
     */
    @Override
    public Matrix<T> transpose() {
        return transposeCopy(TransposeOrder.PLAIN);
    }

    /**
     * Transpose once, reversing the source rows for a clockwise turn or the source
     * columns for a counterclockwise turn. Each output row keeps the matrix's element type.
     */
    private Matrix<T> transposeCopy(final TransposeOrder order) {
        if (columnCount == 0 || rowCount == 0) {
            return newBlankResult(columnCount, rowCount);
        }

        final boolean reverseRows = order == TransposeOrder.CLOCKWISE;
        final boolean reverseColumns = order == TransposeOrder.COUNTERCLOCKWISE;

        if (rowCount == 1) {
            // Populate each singleton row immediately, retaining the matrix's declared storage type.
            final T[][] result = newTable(columnCount);
            final T[] source = a[0];
            for (int i = 0; i < columnCount; i++) {
                final T[] row = newRow(1);
                row[0] = source[reverseColumns ? columnCount - 1 - i : i];
                result[i] = row;
            }
            return wrapResult(result, 1);
        }

        final T[][] result = newRows(columnCount, rowCount);
        final boolean tiled = shouldTileTranspose(rowCount, columnCount);
        if (!tiled && rowCount <= columnCount) {
            // Keep the long axis in the inner loop for wide vectors and small rectangles.
            for (int j = 0; j < rowCount; j++) {
                final T[] srcRow = a[reverseRows ? rowCount - 1 - j : j];

                if (reverseColumns) {
                    for (int i = 0; i < columnCount; i++) {
                        result[i][j] = srcRow[columnCount - 1 - i];
                    }
                } else {
                    for (int i = 0; i < columnCount; i++) {
                        result[i][j] = srcRow[i];
                    }
                }
            }

            return wrapResult(result, rowCount);
        }

        // Tile both dimensions whenever tiling is active. Leaving columnStep untiled on tall
        // matrices (rowCount > columnCount) lets one row tile touch columnCount distinct
        // destination rows at once, thrashing L1D/TLB once columnCount exceeds cache capacity.
        final int columnStep = tiled ? TRANSPOSE_TILE_SIZE : columnCount;
        final int rowStep = tiled ? TRANSPOSE_TILE_SIZE : rowCount;

        for (int col = 0; col < columnCount;) {
            final int colEnd = col + Math.min(columnStep, columnCount - col);

            for (int row = 0; row < rowCount;) {
                final int rowEnd = row + Math.min(rowStep, rowCount - row);
                transposeTile(a, result, row, rowEnd, col, colEnd, reverseRows, reverseColumns);
                row = rowEnd;
            }

            col = colEnd;
        }

        return wrapResult(result, rowCount);
    }

    private static <T> void transposeTile(final T[][] src, final T[][] dst, final int row, final int rowEnd, final int col, final int colEnd,
            final boolean reverseRows, final boolean reverseColumns) {
        if (reverseRows) {
            final int lastRow = src.length - 1;

            for (int i = col; i < colEnd; i++) {
                final T[] dstRow = dst[i];

                for (int j = row; j < rowEnd; j++) {
                    dstRow[j] = src[lastRow - j][i];
                }
            }
        } else {
            final int lastColumn = dst.length - 1;

            for (int i = col; i < colEnd; i++) {
                final T[] dstRow = dst[i];
                final int sourceColumn = reverseColumns ? lastColumn - i : i;

                for (int j = row; j < rowEnd; j++) {
                    dstRow[j] = src[j][sourceColumn];
                }
            }
        }
    }

    /**
     * Returns a matrix with the requested shape, preserving all elements in row-major order.
     * The requested shape must satisfy {@code (long) newRowCount * newColumnCount >= elementCount()}.
     * Trailing cells are filled with {@code null}.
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
     * @param newRowCount the non-negative number of rows in the result
     * @param newColumnCount the non-negative number of columns in the result
     * @return a matrix of shape {@code newRowCount x newColumnCount} with independent rows
     * @throws IllegalArgumentException if either dimension is negative or the requested shape is too small
     *         to hold all existing elements
     * @see #reshape(int, int)
     * @see #reshapeAndPadToColumnCount(int)
     * @see #resize(int, int)
     */
    @Override
    public Matrix<T> reshapeAndPad(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        checkReshapeAndPadShape(newRowCount, newColumnCount);

        if (newRowCount == rowCount && newColumnCount == columnCount) {
            return copy();
        }

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        if (newColumnCount == columnCount) {
            return resize(newRowCount, newColumnCount);
        }

        final T[][] c = newRows(newRowCount, newColumnCount);
        final int rowLen = (int) Math.ceilDiv(elementCount, newColumnCount);

        // A column vector on either side leaves only one reference per copy.
        // Direct stores preserve row-major order and leave trailing cells null.
        if (newColumnCount == 1) {
            int dest = 0;

            for (final T[] row : a) {
                for (final T value : row) {
                    c[dest++][0] = value;
                }
            }
        } else if (columnCount == 1) {
            int src = 0;

            for (int i = 0; i < rowLen; i++) {
                final T[] dst = c[i];
                final int limit = Math.min(newColumnCount, rowCount - src);

                for (int j = 0; j < limit; j++) {
                    dst[j] = a[src++][0];
                }
            }
        } else if (rowCount == 1) {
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

        return wrapResult(c, newColumnCount);
    }

    /**
     * Returns a matrix in which each element expands into a {@code rowRepeats x columnRepeats} block.
     * Each dimension scales independently, even when the other dimension is zero.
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
     * @param rowRepeats the positive number of rows in each block
     * @param columnRepeats the positive number of columns in each block
     * @return a matrix of shape {@code (rowCount * rowRepeats) x (columnCount * columnRepeats)} with independent rows
     * @throws IllegalArgumentException if either repeat count is less than one or a resulting dimension exceeds
     *         {@code Integer.MAX_VALUE}
     * @see #repeatMatrix(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repelem.html">MATLAB repelem function</a>
     */
    @Override
    public Matrix<T> repeatElements(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
        checkRepeatShape(rowRepeats, columnRepeats);

        if (rowRepeats == 1 && columnRepeats == 1) {
            return copy();
        }

        final int newRowCount = rowCount * rowRepeats;
        final int newColumnCount = columnCount * columnRepeats;

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        // Build each source row once and immediately clone it into its duplicate row slots while hot in
        // L1 cache, avoiding an upfront allocation and zero-fill pass over all newRowCount rows.
        final T[][] c = newTable(newRowCount);
        final Class<T[]> rowType = arrayType;

        for (int i = 0; i < rowCount; i++) {
            final T[] aa = a[i];
            final int baseRowIndex = i * rowRepeats;
            final T[] baseRow;

            if (columnRepeats == 1) {
                baseRow = copyRowAs(aa, rowType);
            } else {
                baseRow = newRow(newColumnCount);

                if (columnRepeats <= 8) {
                    for (int j = 0, offset = 0; j < columnCount; j++, offset += columnRepeats) {
                        final T value = aa[j];

                        if (value != null) {
                            for (int k = 0; k < columnRepeats; k++) {
                                baseRow[offset + k] = value;
                            }
                        }
                    }
                } else {
                    for (int j = 0, offset = 0; j < columnCount; j++, offset += columnRepeats) {
                        final T value = aa[j];

                        if (value != null) {
                            java.util.Arrays.fill(baseRow, offset, offset + columnRepeats, value);
                        }
                    }
                }
            }

            c[baseRowIndex] = baseRow;

            for (int k = 1; k < rowRepeats; k++) {
                c[baseRowIndex + k] = baseRow.clone();
            }
        }

        return wrapResult(c, newColumnCount);
    }

    /**
     * Returns a matrix formed by tiling this entire matrix {@code rowRepeats} times vertically
     * and {@code columnRepeats} times horizontally.
     * Each dimension scales independently, even when the other dimension is zero.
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
     * @param rowRepeats the positive number of times to repeat the matrix vertically
     * @param columnRepeats the positive number of times to repeat the matrix horizontally
     * @return a matrix of shape {@code (rowCount * rowRepeats) x (columnCount * columnRepeats)} with independent rows
     * @throws IllegalArgumentException if either repeat count is less than one or a resulting dimension exceeds
     *         {@code Integer.MAX_VALUE}
     * @see #repeatElements(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repmat.html">MATLAB repmat function</a>
     */
    @Override
    public Matrix<T> repeatMatrix(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
        checkRepeatShape(rowRepeats, columnRepeats);

        if (rowRepeats == 1 && columnRepeats == 1) {
            return copy();
        }

        final int newRowCount = rowCount * rowRepeats;
        final int newColumnCount = columnCount * columnRepeats;

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        // Build each tiled base row once and immediately clone it into all row-repeat copies while hot in
        // L1 cache, avoiding an upfront allocation and zero-fill pass over all newRowCount rows.
        final T[][] c = newTable(newRowCount);
        final Class<T[]> rowType = arrayType;

        for (int i = 0; i < rowCount; i++) {
            final T[] src = a[i];
            final T[] baseRow;

            if (columnRepeats == 1) {
                baseRow = copyRowAs(src, rowType);
            } else {
                baseRow = newRow(newColumnCount);
                tileRow(src, baseRow, columnCount, columnRepeats);
            }

            c[i] = baseRow;

            for (int r = 1; r < rowRepeats; r++) {
                c[r * rowCount + i] = baseRow.clone();
            }
        }

        return wrapResult(c, newColumnCount);
    }

    /**
     * Returns a list of all elements in row-major order.
     * The list has independent storage. Replacing an entry in the list leaves the matrix unchanged.
     * The list and the matrix share the referenced objects.
     *
     * <p>For a single pass over the elements, {@link #rowMajorStream()} avoids allocating
     * storage for the entire list.</p>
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
     * @return a list of {@link #elementCount()} elements in row-major order
     * @throws IllegalStateException if {@code elementCount()} exceeds {@link Integer#MAX_VALUE}
     * @see #rowMajorStream()
     * @see #mutateViaFlatArray(Throwables.Consumer)
     */
    @Override
    public List<T> flatten() throws IllegalStateException {
        return copyRowsToList(a, 0, 0, rowCount, flatArrayLength());
    }

    /** Copies a row-major suffix into an independently mutable list of exactly the requested size. */
    private static <T> List<T> copyRowsToList(final T[][] rows, final int firstRow, final int firstColumn, final int endRow, final int length) {
        if (length == 0) {
            return new ArrayList<>(0);
        }

        if (firstColumn == 0 && firstRow + 1 == endRow) {
            return copyRowToList(rows[firstRow]);
        }

        final List<T> result = new ArrayList<>(length);
        final int columns = rows[firstRow].length;
        int row = firstRow;
        if (firstColumn > 0) {
            final T[] partial = rows[row++];
            for (int j = firstColumn; j < columns; j++) {
                result.add(partial[j]);
            }
        }

        if (columns >= MIN_BULK_ADD_ROW_LENGTH && columns <= MAX_BULK_ADD_ROW_LENGTH) {
            for (; row < endRow; row++) {
                result.addAll(java.util.Arrays.asList(rows[row]));
            }
        } else {
            for (; row < endRow; row++) {
                for (final T value : rows[row]) {
                    result.add(value);
                }
            }
        }

        return result;
    }

    /** Copy a complete row into an independent, mutable list. */
    static <T> List<T> copyRowToList(final T[] row) {
        if (row.length >= MIN_ROW_ARRAYCOPY_LENGTH) {
            // N.toList copies directly into the mutable list's own storage. Constructing
            // an ArrayList from Arrays.asList(row) also creates an intermediate Object[].
            return N.toList(row);
        }

        final List<T> result = new ArrayList<>(row.length);
        for (final T value : row) {
            result.add(value);
        }
        return result;
    }

    /**
     * Passes a temporary array of all elements in row-major order to {@code action}.
     * If the action returns normally, the matrix copies the values back in the same order.
     * If the action throws, the matrix skips this step. Changes made directly through other
     * references to the matrix remain in effect.
     * The temporary array shares the referenced objects, so changes to
     * those objects remain visible even if the action throws.
     *
     * <p>A matrix with no rows skips the action. A matrix with at least one row and no columns
     * calls the action once with a zero-length array.</p>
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
     * }</pre>
     *
     * @param <E> the type of exception the action may throw
     * @param action the action to perform on the temporary array
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws IllegalStateException if {@code elementCount()} exceeds {@link Integer#MAX_VALUE}
     * @throws E if {@code action} throws while processing the array
     * @throws ArrayStoreException if a value is incompatible with the temporary array or
     *         its destination row. If copying back fails, cells already written remain updated.
     * @see #flatten()
     * @see Arrays.ff#mutateViaFlatArray(Object[][], Throwables.Consumer)
     */
    @Override
    public <E extends Exception> void mutateViaFlatArray(final Throwables.Consumer<? super T[], E> action)
            throws IllegalArgumentException, IllegalStateException, E, ArrayStoreException {
        N.checkArgNotNull(action, cs.action);

        if (rowCount == 0) {
            return;
        }

        if (columnCount == 0) {
            action.accept(newRow(0));
            return;
        }

        final int len = flatArrayLength();
        final T[] flat = newRow(len);

        if (columnCount == 1) {
            for (int i = 0; i < rowCount; i++) {
                flat[i] = a[i][0];
            }

            action.accept(flat);

            for (int i = 0; i < rowCount; i++) {
                a[i][0] = flat[i];
            }

            return;
        }

        for (int i = 0, offset = 0; i < rowCount; i++, offset += columnCount) {
            System.arraycopy(a[i], 0, flat, offset, columnCount);
        }

        action.accept(flat);

        for (int i = 0, offset = 0; i < rowCount; i++, offset += columnCount) {
            System.arraycopy(flat, offset, a[i], 0, columnCount);
        }
    }

    /**
     * Returns a matrix formed by placing {@code other} below this matrix.
     * The matrices must have the same column count. The result has independent rows.
     *
     * <p>The result's runtime element type is inferred from both operands. Inference ranks
     * the types that can store both operands' values and may select a type narrower than
     * {@code T}. A later write can then throw {@link ArrayStoreException}. Use
     * {@link #stackVertically(Matrix, Class)} to choose the writable type explicitly.</p>
     *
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
     * @param other the matrix to place below this matrix
     * @return a matrix of shape {@code (rowCount + other.rowCount) x columnCount}
     * @throws IllegalArgumentException if {@code other} is {@code null}, has a different column count,
     *         or the combined row count exceeds {@code Integer.MAX_VALUE}
     * @throws SecurityException if a security manager denies access to type metadata while inferring the common runtime element type
     * @deprecated Use {@link #stackVertically(Matrix, Class)} to make the writable runtime element
     *             type explicit.
     * @see #stackHorizontally(Matrix, Class)
     * @see Matrices#stackVertically(Collection, Class)
     */
    @Override
    @Deprecated
    public Matrix<T> stackVertically(final Matrix<T> other) throws IllegalArgumentException, SecurityException {
        final int mergedRowCount = checkVerticalStackShape(other);

        @SuppressWarnings("unchecked")
        final Class<T> mergedElementType = (Class<T>) Matrices.resolveCommonAssignableType(elementType, other.elementType);

        return stackVerticallyInternal(this, other, mergedRowCount, mergedElementType);
    }

    /**
     * Returns a matrix formed by placing {@code other} below this matrix.
     * The matrices must have the same column count. The result has independent rows.
     * Their runtime component type is {@code targetElementType} after normalization.
     * Both operands must have compatible element types, even when empty.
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
     * @return a matrix of shape {@code (rowCount + other.rowCount) x columnCount}
     * @throws IllegalArgumentException if {@code other} is {@code null}, has a different column count, or would make the merged row count
     *         overflow {@code int}, or if {@code targetElementType} is {@code null}, {@code void.class}, has more than 253 array dimensions, or
     *         cannot safely store either operand's runtime element type
     * @see #stackHorizontally(Matrix, Class)
     * @see Matrices#stackVertically(Collection, Class)
     */
    public <R> Matrix<R> stackVertically(final Matrix<? extends R> other, final Class<R> targetElementType) throws IllegalArgumentException {
        final int mergedRowCount = checkVerticalStackShape(other);
        N.checkArgNotNull(targetElementType, cs.targetElementType);
        final Class<R> resultElementType = normalizeElementType(targetElementType);
        checkStackElementType(resultElementType, other);

        return stackVerticallyInternal(this, other, mergedRowCount, resultElementType);
    }

    /** Allocates independent rows for an already validated shape and normalized element type. */
    static <R> Matrix<R> newBlankResult(final Class<R> resultElementType, final int rows, final int cols) {
        final R[][] table = ResultRows.newTable(resultElementType, rows);

        for (int i = 0; i < rows; i++) {
            table[i] = newIndependentRow(resultElementType, cols);
        }

        return newResult(table, null, cols);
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
            return newBlankResult(resultElementType, mergedRowCount, columnCount);
        }

        // resultElementType is assignable from first.elementType (whose 2D array already exists), so it has at most
        // 253 array dimensions and resultElementType.arrayType() cannot exceed the JVM 255-dimension limit.
        final Class<R[]> resultArrayType = resultElementType == first.elementType ? (Class<R[]>) (Class<?>) first.arrayType
                : (Class<R[]>) resultElementType.arrayType();
        final R[][] c = ResultRows.newTable(resultElementType, mergedRowCount);
        int j = 0;

        for (final Object[] row : first.a) {
            c[j++] = copyRowAs(row, resultArrayType);
        }

        for (final Object[] row : other.a) {
            c[j++] = copyRowAs(row, resultArrayType);
        }

        return newResult(c, null, columnCount);
    }

    /**
     * Returns a matrix formed by placing {@code other} to the right of this matrix.
     * The matrices must have the same row count. The result has independent rows.
     *
     * <p>The result's runtime element type is inferred from both operands. Inference ranks
     * the types that can store both operands' values and may select a type narrower than
     * {@code T}. A later write can then throw {@link ArrayStoreException}. Use
     * {@link #stackHorizontally(Matrix, Class)} to choose the writable type explicitly.</p>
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
     * @param other the matrix to place to the right of this matrix
     * @return a matrix of shape {@code rowCount x (columnCount + other.columnCount)}
     * @throws IllegalArgumentException if {@code other} is {@code null}, has a different row count,
     *         or the combined column count exceeds {@code Integer.MAX_VALUE}
     * @throws SecurityException if a security manager denies access to type metadata while inferring the common runtime element type
     * @deprecated Use {@link #stackHorizontally(Matrix, Class)} to make the writable runtime element
     *             type explicit.
     * @see #stackVertically(Matrix, Class)
     * @see Matrices#stackHorizontally(Collection, Class)
     */
    @Override
    @Deprecated
    public Matrix<T> stackHorizontally(final Matrix<T> other) throws IllegalArgumentException, SecurityException {
        final int mergedColumnCount = checkHorizontalStackShape(other);

        @SuppressWarnings("unchecked")
        final Class<T> mergedElementType = (Class<T>) Matrices.resolveCommonAssignableType(elementType, other.elementType);

        return stackHorizontallyInternal(this, other, mergedColumnCount, mergedElementType);
    }

    /**
     * Returns a matrix formed by placing {@code other} to the right of this matrix.
     * The matrices must have the same row count. The result has independent rows.
     * Their runtime component type is {@code targetElementType} after normalization.
     * Both operands must have compatible element types, even when empty.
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
     * @return a matrix of shape {@code rowCount x (columnCount + other.columnCount)}
     * @throws IllegalArgumentException if {@code other} is {@code null}, has a different row count, or would make the merged column count
     *         overflow {@code int}, or if {@code targetElementType} is {@code null}, {@code void.class}, has more than 253 array dimensions, or
     *         cannot safely store either operand's runtime element type
     * @see #stackVertically(Matrix, Class)
     * @see Matrices#stackHorizontally(Collection, Class)
     */
    public <R> Matrix<R> stackHorizontally(final Matrix<? extends R> other, final Class<R> targetElementType) throws IllegalArgumentException {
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
            return newBlankResult(resultElementType, rowCount, mergedColumnCount);
        }

        // resultElementType is assignable from first.elementType (whose 2D array already exists), so it has at most
        // 253 array dimensions and resultElementType.arrayType() cannot exceed the JVM 255-dimension limit.
        final Class<R[]> resultArrayType = resultElementType == first.elementType ? (Class<R[]>) (Class<?>) first.arrayType
                : (Class<R[]>) resultElementType.arrayType();
        final R[][] c = ResultRows.newTable(resultElementType, rowCount);

        if (other.columnCount == 0 || leftCols == 0) {
            final Object[][] source = leftCols == 0 ? other.a : first.a;

            for (int i = 0; i < rowCount; i++) {
                c[i] = copyRowAs(source[i], resultArrayType);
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
     * Combines corresponding cells of two matrices of the same shape.
     * At each position, {@code zipFunction} receives the values from
     * this matrix and {@code other}, in that order. The result has independent rows.
     * The result uses this matrix's runtime element type. To choose another type, use
     * {@link #zipWith(Matrix, Throwables.BiFunction, Class)}.
     * The function receives {@code null} cells unchanged and may return {@code null}.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code zipFunction} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * @param <B> the element type of the second matrix
     * @param <E> the type of exception the zip function may throw
     * @param other the second matrix
     * @param zipFunction the function to apply to corresponding values
     * @return a matrix of the combined values with the same shape as the inputs
     * @throws IllegalArgumentException if an input matrix or {@code zipFunction} is {@code null} or the shapes differ
     * @throws E if {@code zipFunction} throws while combining values
     * @throws ArrayStoreException if a combined value is incompatible with the result's runtime element type
     * @see #zipWith(Matrix, Throwables.BiFunction, Class)
     */
    public <B, E extends Exception> Matrix<T> zipWith(final Matrix<B> other, final Throwables.BiFunction<? super T, ? super B, ? extends T, E> zipFunction)
            throws IllegalArgumentException, E, ArrayStoreException {
        checkZipShape(other);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        return zipWithInternal(other, zipFunction, storageType());
    }

    /**
     * Combines corresponding cells of two matrices of the same shape.
     * At each position, {@code zipFunction} receives the values from
     * this matrix and {@code other}, in that order. The result has independent rows.
     * The result retains the normalized {@code targetElementType} even when empty.
     * The function receives {@code null} cells unchanged and may return {@code null}.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code zipFunction} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * @param <B> the element type of the second matrix
     * @param <R> the element type of the result
     * @param <E> the type of exception the zip function may throw
     * @param other the second matrix
     * @param zipFunction the function to apply to corresponding values
     * @param targetElementType the runtime element type for the result, with primitive scalar types
     *        normalized to their wrapper classes
     * @return a matrix of the combined values with the same shape as the inputs
     * @throws IllegalArgumentException if an input matrix or {@code zipFunction} is {@code null} or the shapes differ,
     *         or if {@code targetElementType} is {@code null}, {@code void.class} or an array type with at least 254 dimensions
     * @throws E if {@code zipFunction} throws while combining values
     * @throws ArrayStoreException if a combined value is incompatible with the result's runtime element type
     * @see #zipWith(Matrix, Throwables.BiFunction)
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
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if {@code zipFunction} returns a value not assignable to {@code resultElementType}
     */
    private <B, R, E extends Exception> Matrix<R> zipWithInternal(final Matrix<B> other,
            final Throwables.BiFunction<? super T, ? super B, ? extends R, E> zipFunction, final Class<R> resultElementType) throws E, ArrayStoreException {
        if (isEmpty()) {
            return newBlankResult(resultElementType, rowCount, columnCount);
        }

        final T[][] rows = a;
        final B[][] b = other.a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final R[][] result = ResultRows.newTable(resultElementType, rowCount);
            Matrices.forEachCallbackBlock(rowCount, cols, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final B[] otherRow = b[i];
                    final R first = zipFunction.apply(row[fromCol], otherRow[fromCol]);
                    ResultRows.checkElementType(resultElementType, first);

                    final R[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, resultElementType);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = zipFunction.apply(row[j], otherRow[j]);
                    }
                }
            });
            return newResult(result, null, cols);
        }

        R[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final T[] row = rows[i];
            final B[] otherRow = b[i];
            final R first = zipFunction.apply(row[0], otherRow[0]);
            ResultRows.checkElementType(resultElementType, first);
            if (result == null) {
                result = ResultRows.newTable(resultElementType, rowCount);
            }

            final R[] resultRow = newIndependentRow(resultElementType, cols);
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = zipFunction.apply(row[j], otherRow[j]);
            }

            result[i] = resultRow;
        }

        return newResult(result, null, cols);
    }

    /**
     * Combines corresponding cells of three matrices of the same shape.
     * At each position, {@code zipFunction} receives the values from
     * this matrix, {@code other} and {@code third}, in that order. The result has independent rows.
     * The result uses this matrix's runtime element type. To choose another type, use
     * {@link #zipWith(Matrix, Matrix, Throwables.TriFunction, Class)}.
     * The function receives {@code null} cells unchanged and may return {@code null}.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code zipFunction} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * @param <E> the type of exception the zip function may throw
     * @param other the second matrix
     * @param third the third matrix
     * @param zipFunction the function to apply to corresponding values
     * @return a matrix of the combined values with the same shape as the inputs
     * @throws IllegalArgumentException if an input matrix or {@code zipFunction} is {@code null} or the shapes differ
     * @throws E if {@code zipFunction} throws while combining values
     * @throws ArrayStoreException if a combined value is incompatible with the result's runtime element type
     * @see #zipWith(Matrix, Matrix, Throwables.TriFunction, Class)
     */
    public <B, C, E extends Exception> Matrix<T> zipWith(final Matrix<B> other, final Matrix<C> third,
            final Throwables.TriFunction<? super T, ? super B, ? super C, ? extends T, E> zipFunction) throws IllegalArgumentException, E, ArrayStoreException {
        checkZipShape(other, third);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        return zipWithInternal(other, third, zipFunction, storageType());
    }

    /**
     * Combines corresponding cells of three matrices of the same shape.
     * At each position, {@code zipFunction} receives the values from
     * this matrix, {@code other} and {@code third}, in that order. The result has independent rows.
     * The result retains the normalized {@code targetElementType} even when empty.
     * The function receives {@code null} cells unchanged and may return {@code null}.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code zipFunction} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * @param <R> the element type of the result
     * @param <E> the type of exception the zip function may throw
     * @param other the second matrix
     * @param third the third matrix
     * @param zipFunction the function to apply to corresponding values
     * @param targetElementType the runtime element type for the result, with primitive scalar types
     *        normalized to their wrapper classes
     * @return a matrix of the combined values with the same shape as the inputs
     * @throws IllegalArgumentException if an input matrix or {@code zipFunction} is {@code null} or the shapes differ,
     *         or if {@code targetElementType} is {@code null}, {@code void.class} or an array type with at least 254 dimensions
     * @throws E if {@code zipFunction} throws while combining values
     * @throws ArrayStoreException if a combined value is incompatible with the result's runtime element type
     * @see #zipWith(Matrix, Matrix, Throwables.TriFunction)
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
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if {@code zipFunction} returns a value not assignable to {@code resultElementType}
     */
    private <B, C, R, E extends Exception> Matrix<R> zipWithInternal(final Matrix<B> other, final Matrix<C> third,
            final Throwables.TriFunction<? super T, ? super B, ? super C, ? extends R, E> zipFunction, final Class<R> resultElementType)
            throws E, ArrayStoreException {
        if (isEmpty()) {
            return newBlankResult(resultElementType, rowCount, columnCount);
        }

        final T[][] rows = a;
        final B[][] b = other.a;
        final C[][] c = third.a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final R[][] result = ResultRows.newTable(resultElementType, rowCount);
            Matrices.forEachCallbackBlock(rowCount, cols, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final T[] row = rows[i];
                    final B[] otherRow = b[i];
                    final C[] thirdRow = c[i];
                    final R first = zipFunction.apply(row[fromCol], otherRow[fromCol], thirdRow[fromCol]);
                    ResultRows.checkElementType(resultElementType, first);

                    final R[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, resultElementType);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = zipFunction.apply(row[j], otherRow[j], thirdRow[j]);
                    }
                }
            });
            return newResult(result, null, cols);
        }

        R[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final T[] row = rows[i];
            final B[] otherRow = b[i];
            final C[] thirdRow = c[i];
            final R first = zipFunction.apply(row[0], otherRow[0], thirdRow[0]);
            ResultRows.checkElementType(resultElementType, first);
            if (result == null) {
                result = ResultRows.newTable(resultElementType, rowCount);
            }

            final R[] resultRow = newIndependentRow(resultElementType, cols);
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = zipFunction.apply(row[j], otherRow[j], thirdRow[j]);
            }

            result[i] = resultRow;
        }

        return newResult(result, null, cols);
    }

    /**
     * Returns a stream of the main diagonal elements in top-to-bottom order.
     * The diagonal starts at the upper-left corner and follows {@code (i, i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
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
     * @return a stream of {@code min(rowCount, columnCount)} elements, empty if either dimension is zero
     * @see #mainDiagonalCopy()
     * @see #mainDiagonalPoints()
     */
    @Override
    public Stream<T> mainDiagonalStream() {
        return isEmpty() ? Stream.empty() : lineStream(a, diagonalLength(), 0, 1);
    }

    /**
     * Returns a stream of the anti-diagonal elements in top-to-bottom order.
     * The diagonal starts at the upper-right corner and follows {@code (i, columnCount - 1 - i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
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
     * @return a stream of {@code min(rowCount, columnCount)} elements, empty if either dimension is zero
     * @see #antiDiagonalCopy()
     * @see #antiDiagonalPoints()
     */
    @Override
    public Stream<T> antiDiagonalStream() {
        return isEmpty() ? Stream.empty() : lineStream(a, diagonalLength(), columnCount - 1, -1);
    }

    /**
     * Traverses one cell per row, moving right on the main diagonal, left on the
     * anti-diagonal, or staying in a fixed column. The iterator owns the only
     * reference to the backing rows and releases it as soon as it reaches the end.
     */
    private static <T> Stream<T> lineStream(final T[][] backingRows, final int end, final int firstColumn, final int columnStep) {
        return Stream.of(new RowsBackedObjIterator<>(backingRows) {
            private int cursor;

            private int columnAt(final int row) {
                return firstColumn + row * columnStep;
            }

            @Override
            public boolean hasNext() {
                return cursor < end;
            }

            @Override
            public T next() {
                if (cursor >= end) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final T result = rows[cursor][columnAt(cursor)];

                if (++cursor == end) {
                    rows = null;
                }

                return result;
            }

            @Override
            protected boolean advanceReportingEnd(final long n) {
                if (n <= 0) {
                    return false;
                }

                final int remaining = end - cursor;
                if (n < remaining) {
                    cursor += (int) n;
                    return false;
                }

                cursor = end;
                rows = null;
                return n > remaining;
            }

            @Override
            public long count() {
                final int remaining = end - cursor;
                cursor = end;
                rows = null;
                return remaining;
            }

            @Override
            public List<T> toList() {
                final List<T> list = new ArrayList<>(end - cursor);
                final T[][] localRows = rows;

                for (; cursor < end; cursor++) {
                    list.add(localRows[cursor][columnAt(cursor)]);
                }

                rows = null;
                return list;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <A> A[] toArray(A[] c) {
                final int start = cursor;
                final int len = end - start;
                final T[][] localRows = rows;
                int savedRow = -1;
                T saved = null;

                if (c.length < len) {
                    ResultRows.checkElementType(c.getClass().getComponentType(), localRows[start][columnAt(start)]);
                    c = newDestinationArray(c, len);
                } else if (columnStep <= 0 && len > 1 && c.length == localRows[0].length && localRows.getClass().getComponentType().isInstance(c)) {
                    // At row r we have already overwritten c[0..r-start). Only the suffix
                    // whose source column falls in that prefix can need protection. The
                    // main diagonal never overlaps it, and distinct rows mean at most
                    // one cell can be at risk on the other two traversals.
                    for (int r = end - 1; r > start && columnAt(r) < r - start; r--) {
                        if (localRows[r] == c) {
                            savedRow = r;
                            saved = localRows[r][columnAt(r)];
                            break;
                        }
                    }
                }

                // A rejected store leaves the offending element available for retry.
                for (; cursor < end; cursor++) {
                    c[cursor - start] = (A) (cursor == savedRow ? saved : localRows[cursor][columnAt(cursor)]);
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
     * The stream visits rows from top to bottom and reads each row from left to right.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     *
     * <p>Calling {@code toArray(...)} or {@code toList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.</p>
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
     * @return a stream of the elements, empty if the matrix is empty
     * @see #rowMajorStream(int, int)
     * @see #rowStreams()
     * @see #rowMajorPoints()
     */
    @Override
    public Stream<T> rowMajorStream() {
        return rowMajorStream(0, rowCount);
    }

    /**
     * Returns a stream of elements from the rows in {@code [fromRowIndex, toRowIndex)} in row-major order.
     * The stream visits rows from top to bottom and reads each row from left to right.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     *
     * <p>Calling {@code toArray(...)} or {@code toList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.</p>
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
     * @return a stream of the selected elements, empty if the range or the matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     * @see #rowMajorStream()
     * @see #rowStreams(int, int)
     * @see #rowMajorPoints(int, int)
     */
    @Override
    public Stream<T> rowMajorStream(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (isEmpty() || fromRowIndex == toRowIndex) {
            return Stream.empty();
        }

        // Only a one-row matrix has a stable physical row across vertical flips.
        return rowCount == 1 ? IndexedStreamIterator.row(a[0]) : rowMajorStream(a, fromRowIndex, toRowIndex, columnCount);
    }

    /**
     * Static helper for {@link #rowMajorStream(int, int)} so the returned iterator never captures {@code Matrix.this}
     * and clears its backing-row reference once exhausted.
     */
    private static <T> Stream<T> rowMajorStream(final T[][] backingRows, final int fromRowIndex, final int toRowIndex, final int cols) {
        return Stream.of(new RowsBackedObjIterator<>(backingRows) {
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
                final List<T> list = copyRowsToList(rows, i, j, toRowIndex, toArrayLength(remaining()));
                i = toRowIndex;
                j = 0;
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
                    ResultRows.checkElementType(c.getClass().getComponentType(), localRows[i][j]);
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
     * The stream visits columns from left to right and reads each column from top to bottom.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     *
     * <p>Calling {@code toArray(...)} or {@code toList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.</p>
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
     * @return a stream of the elements, empty if the matrix is empty
     * @see #columnMajorStream(int, int)
     * @see #columnStreams()
     * @see #columnMajorPoints()
     */
    @Override
    public Stream<T> columnMajorStream() {
        return columnMajorStream(0, columnCount);
    }

    /**
     * Returns a stream of elements from the columns in {@code [fromColumnIndex, toColumnIndex)} in column-major order.
     * The stream visits columns from left to right and reads each column from top to bottom.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     *
     * <p>Calling {@code toArray(...)} or {@code toList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.</p>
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
     * @return a stream of the selected elements, empty if the range or the matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
     * @see #columnMajorStream()
     * @see #columnStreams(int, int)
     * @see #columnMajorPoints(int, int)
     */
    @Override
    public Stream<T> columnMajorStream(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (isEmpty() || fromColumnIndex == toColumnIndex) {
            return Stream.empty();
        }

        if (rowCount == 1) {
            return IndexedStreamIterator.row(a[0], fromColumnIndex, toColumnIndex);
        }

        if (toColumnIndex - fromColumnIndex == 1) {
            // A single column can alias only one unread source cell in toArray(rowView).
            return lineStream(a, rowCount, fromColumnIndex, 0);
        }

        return columnMajorStream(a, rowCount, columnCount, fromColumnIndex, toColumnIndex, storageType(), arrayType);
    }

    /**
     * Static helper for {@link #columnMajorStream(int, int)} so the returned iterator never captures {@code Matrix.this}
     * and clears its backing-row reference once exhausted.
     */
    private static <T> Stream<T> columnMajorStream(final T[][] backingRows, final int rowsLen, final int cols, final int fromColumnIndex,
            final int toColumnIndex, final Class<T> elementType, final Class<T[]> rowType) {
        return Stream.of(new RowsBackedObjIterator<>(backingRows) {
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

                for (int colIndex = j; colIndex < toColumnIndex; colIndex++) {
                    for (int row = rowIndex; row < rowsLen; row++) {
                        list.add(localRows[row][colIndex]);
                    }

                    rowIndex = 0;
                }

                i = 0;
                j = toColumnIndex;
                rows = null;
                return list;
            }

            /**
             * Copies into a backing row without snapshotting the selected columns.
             * Only a covariant row from a legacy matrix can reject a value.
             */
            private void copyToAliasedRow(final Object[] target, final int len) {
                final T[][] source = rows;
                final Class<?> type = target.getClass().getComponentType();
                int endRow = 0;
                int endColumn = toColumnIndex;
                int count = len;
                Object rejected = null;

                if (!type.isAssignableFrom(elementType)) {
                    // Find the first rejection in encounter order before reordering stores. Only
                    // its predecessors may be written, and the rejected cell must remain unread.
                    int row = i;
                    int column = j;
                    for (int k = 0; k < len; k++) {
                        final T value = source[row][column];
                        if (value != null && !type.isInstance(value)) {
                            rejected = value;
                            endRow = row;
                            endColumn = column;
                            count = k;
                            break;
                        }
                        if (++row == rowsLen) {
                            row = 0;
                            column++;
                        }
                    }
                }

                // In column-major order the destination index minus the source column never
                // decreases. Copy the suffix that moves right backwards, then the remaining
                // prefix forwards. No store can overwrite a column that is still needed.
                int row = endRow == 0 ? rowsLen - 1 : endRow - 1;
                int column = endRow == 0 ? endColumn - 1 : endColumn;
                while (count - 1 > column) {
                    target[--count] = source[row][column];
                    if (--row < 0) {
                        row = rowsLen - 1;
                        column--;
                    }
                }
                row = i;
                column = j;
                for (int k = 0; k < count; k++) {
                    target[k] = source[row][column];
                    if (++row == rowsLen) {
                        row = 0;
                        column++;
                    }
                }

                i = endRow;
                j = endColumn;
                if (rejected != null) {
                    throw new ArrayStoreException(rejected.getClass().getName());
                }
            }

            /**
             * {@inheritDoc}
             *
             * <p>If the destination is a live backing row, preserve unread source cells during
             * this copy. A failed copy leaves successful stores in place. A subsequent traversal
             * resumes at the rejected position and reads the current contents of the matrix.</p>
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
                    ResultRows.checkElementType(c.getClass().getComponentType(), localRows[i][j]);
                    c = newDestinationArray(c, len);
                } else if (len > j && c.length == cols && rowType.isInstance(c)) {
                    // If len <= j, all writes precede the first unread column.
                    // When len < rowsLen, traversal is necessarily in the final column (rows [i, rowsLen));
                    // otherwise every row in [0, rowsLen) is visited. Scan only the visited row range.
                    final int aliasScanStart = len < rowsLen ? i : 0;

                    for (int r = aliasScanStart; r < rowsLen; r++) {
                        if (localRows[r] == c) {
                            copyToAliasedRow(c, len);
                            rows = null;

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

                    if (shouldTileTranspose(rowsLen, fullCols)) {
                        // Strip-mine columns outer and rows inner in 32x32 tiles with col outer / row inner
                        // inside each tile so writes to c are contiguous (stride 1, avoiding 4K L1D set-conflict
                        // thrashing on power-of-2 rowCounts) while the 32 active source row slices stay L1-resident.
                        for (int col0 = colStart; col0 < toColumnIndex;) {
                            final int colEnd = toColumnIndex - col0 > TRANSPOSE_TILE_SIZE ? col0 + TRANSPOSE_TILE_SIZE : toColumnIndex;

                            for (int row0 = 0; row0 < rowsLen;) {
                                final int rowEnd = rowsLen - row0 > TRANSPOSE_TILE_SIZE ? row0 + TRANSPOSE_TILE_SIZE : rowsLen;

                                for (int col = col0; col < colEnd; col++) {
                                    int dstIdx = k + (col - col0) * rowsLen + row0;

                                    for (int row = row0; row < rowEnd; row++) {
                                        c[dstIdx++] = (A) localRows[row][col];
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
     * Returns one stream per row, from top to bottom.
     * Each inner stream reads its row from left to right.
     *
     * <p>Each inner stream stays attached to the row array selected when the outer stream
     * produces it, even after {@link #flipVerticallyInPlace()}. Changes to unread cells
     * in that array remain visible.</p>
     *
     * <p>For a single row as a flat stream, use
     * {@link #rowMajorStream(int, int) rowMajorStream(rowIndex, rowIndex + 1)}.</p>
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
     * @return one stream per row, with empty inner streams when there are no columns
     * @see #rowMajorStream(int, int)
     * @see #rowStreams(int, int)
     * @see #rowPoints()
     */
    @Override
    public Stream<Stream<T>> rowStreams() {
        return rowStreams(0, rowCount);
    }

    /**
     * Returns one stream per row in {@code [fromRowIndex, toRowIndex)}, from top to bottom.
     * Each inner stream reads its row from left to right.
     *
     * <p>Each inner stream stays attached to the row array selected when the outer stream
     * produces it, even after {@link #flipVerticallyInPlace()}. Changes to unread cells
     * in that array remain visible.</p>
     *
     * <p>For a single row as a flat stream, use
     * {@link #rowMajorStream(int, int) rowMajorStream(rowIndex, rowIndex + 1)}.</p>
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
     * @return one stream per selected row, with empty inner streams when there are no columns
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     * @see #rowMajorStream(int, int)
     * @see #rowStreams()
     * @see #rowPoints(int, int)
     */
    @Override
    public Stream<Stream<T>> rowStreams(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex) {
            return Stream.empty();
        }

        if (columnCount == 0) {
            return emptyInnerStreams(toRowIndex - fromRowIndex, Stream::empty);
        }

        // Keep only the selected physical row. The direct reader also handles wide bulk copies.
        return IndexedStreamIterator.stream(a, fromRowIndex, toRowIndex, (rows, index) -> IndexedStreamIterator.row(rows[index]));
    }

    /**
     * Returns one stream per column, from left to right.
     * Each inner stream reads its column from top to bottom.
     *
     * <p>Each inner stream reads its column from the matrix as it goes. Changes to unread
     * cells and changes to row order, including {@link #flipVerticallyInPlace()}, remain visible.</p>
     *
     * <p>For a single column as a flat stream, use
     * {@link #columnMajorStream(int, int) columnMajorStream(columnIndex, columnIndex + 1)}.</p>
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
     * @return one stream per column, with empty inner streams when there are no rows
     * @see #columnMajorStream(int, int)
     * @see #columnStreams(int, int)
     * @see #columnPoints()
     */
    @Override
    public Stream<Stream<T>> columnStreams() {
        return columnStreams(0, columnCount);
    }

    /**
     * Returns one stream per column in {@code [fromColumnIndex, toColumnIndex)}, from left to right.
     * Each inner stream reads its column from top to bottom.
     *
     * <p>Each inner stream reads its column from the matrix as it goes. Changes to unread
     * cells and changes to row order, including {@link #flipVerticallyInPlace()}, remain visible.</p>
     *
     * <p>For a single column as a flat stream, use
     * {@link #columnMajorStream(int, int) columnMajorStream(columnIndex, columnIndex + 1)}.</p>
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
     * @return one stream per selected column, with empty inner streams when there are no rows
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
     * @see #columnMajorStream(int, int)
     * @see #columnStreams()
     * @see #columnPoints(int, int)
     */
    @Override
    public Stream<Stream<T>> columnStreams(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex) {
            return Stream.empty();
        }

        if (rowCount == 0) {
            return emptyInnerStreams(toColumnIndex - fromColumnIndex, Stream::empty);
        }

        return IndexedStreamIterator.stream(a, fromColumnIndex, toColumnIndex, (rows, index) -> lineStream(rows, rows.length, index, 0));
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
    int length(final T[] row) {
        return row == null ? 0 : row.length;
    }

    @Override
    int elementBytes() {
        return Integer.BYTES;
    }

    /**
     * Calls {@code action} with the value of each cell in this matrix, including {@code null}.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code action} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * matrix.forEach((Throwables.Consumer<Integer, RuntimeException>) null);   // throws IllegalArgumentException (null action)
     * }</pre>
     *
     * @param <E> the type of exception the action may throw
     * @param action the action to perform for each cell
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a cell
     * @see #forEach(int, int, int, int, Throwables.Consumer)
     * @see #map(Throwables.UnaryOperator)
     * @see #updateAll(Throwables.UnaryOperator)
     */
    public <E extends Exception> void forEach(final Throwables.Consumer<? super T, E> action) throws IllegalArgumentException, E {
        forEach(0, rowCount, 0, columnCount, action);
    }

    /**
     * Calls {@code action} with the value of each cell in the specified rectangular region,
     * including {@code null}.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code action} must be thread-safe.
     * On normal completion, each selected cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * @param <E> the type of exception the action may throw
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @param action the action to perform for each selected cell
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         {@code fromRowIndex > toRowIndex}, {@code fromColumnIndex < 0},
     *         {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a cell
     * @see #forEach(Throwables.Consumer)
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
            Matrices.forEachCallbackBlock(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, Integer.BYTES, 1, (fromRow, toRow, fromCol, toCol) -> {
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
     * The dataset owns its column lists and shares the cell objects with this matrix.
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
     *        {@code columnCount}. An empty collection is valid only for a {@code 0 x 0} matrix; a matrix with rows but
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
        for (int j = 0; j < columnCount; j++) {
            newColumnList.add(new ArrayList<>(rowCount));
        }

        // Write consecutive values to one column at a time. Limit each pass to a block of
        // rows so the next column can reuse the same input cache lines even on tall matrices.
        for (int start = 0; start < rowCount;) {
            final int end = start + Math.min(DATASET_BLOCK_ROWS, rowCount - start);
            for (int j = 0; j < columnCount; j++) {
                final List<Object> column = newColumnList.get(j);
                for (int i = start; i < end; i++) {
                    column.add(a[i][j]);
                }
            }
            start = end;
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
     * The dataset owns its column lists and shares the cell objects with this matrix.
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
     * <p>A matrix with columns but no rows would produce records with no dataset columns.
     * The dataset cannot represent those records, so the conversion rejects that shape.
     * {@link #toDataset(Collection)} rejects the transposed case for the same reason.</p>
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
        // No dataset columns means there is nowhere to retain the number of transposed records.
        N.checkArgument(columnCount == 0 || rowCount > 0, "Cannot convert a matrix with columns but zero rows to a transposed dataset");

        final List<String> newColumnNameList = new ArrayList<>(columnNames);
        // Re-check after snapshotting so concurrent mutation of columnNames cannot pass a mismatched list to RowDataset.
        N.checkArgument(newColumnNameList.size() == rowCount, "The size({}) of specified columnNames and row count({}) of this Matrix are not equal",
                newColumnNameList.size(), rowCount);
        checkDatasetColumnNames(newColumnNameList);
        final List<List<Object>> newColumnList = new ArrayList<>(rowCount);

        for (final T[] row : a) {
            newColumnList.add(copyRowToList(row));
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
        return render(true);
    }

    /** Appends one or more rows to a caller-owned builder, committing only complete cells. */
    void appendRows(final StringBuilder sb, final long punctuation) {
        appendRows(sb, true, true, punctuation);
    }

    private void appendRows(final StringBuilder sb, final boolean multiline, final boolean stageCells, final long punctuation) {
        // A user-defined toString() can fail even on the first cell. Reserving the whole
        // output first may exhaust the heap and hide that failure. Empty rows need no callback.
        if (columnCount == 0) {
            reserveAdditional(sb, punctuation);
        }

        if (!multiline) {
            sb.append('[');
        }
        final boolean mayContainArrays = canHoldArrayElement(elementType);
        CellRenderer renderer = null;

        for (int i = 0; i < rowCount; i++) {
            if (i > 0) {
                sb.append(multiline ? ARRAY_PRINT_SEPARATOR : ", ");
            }

            final T[] row = a[i];
            sb.append('[');
            for (int j = 0; j < row.length; j++) {
                if (j > 0) {
                    sb.append(", ");
                }

                final T value = row[j];
                if (mayContainArrays && value instanceof Object[] array) {
                    // In single-line output the matrix and its current row are also ancestors.
                    if (!multiline && (array == row || array == a)) {
                        sb.append("[...]");
                    } else {
                        if (renderer == null) {
                            renderer = new CellRenderer(stageCells ? null : sb);
                        }
                        final StringBuilder cell = renderer.renderArray(array, multiline ? null : a, multiline ? null : row);
                        if (stageCells) {
                            sb.append(cell);
                        }
                    }
                } else if (mayContainArrays && value != null && value.getClass().isArray()) {
                    // A primitive array has no user callbacks, so it can be written directly.
                    appendPrimitiveArray(sb, value);
                } else if (multiline && value instanceof Collection<?> collection && !(value instanceof CharSequence)) {
                    if (renderer == null) {
                        renderer = new CellRenderer(stageCells ? null : sb);
                    }
                    final StringBuilder cell = renderer.renderCollection(collection);
                    if (stageCells) {
                        sb.append(cell);
                    }
                } else {
                    appendScalar(sb, value, multiline);
                }

                if (j == 0 && i == 0) {
                    reserveAdditional(sb, punctuation - (multiline ? 1 : 2)); // Exclude opening brackets.
                }
            }
            sb.append(']');
        }
        if (!multiline) {
            sb.append(']');
        }
    }

    /** Appends one or more rows to a non-{@link StringBuilder} {@link Appendable}, committing only complete cells. */
    void appendRowsTo(final Appendable output) throws IOException {
        if (columnCount == 0) {
            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    output.append(ARRAY_PRINT_SEPARATOR);
                }

                output.append("[]");
            }
            return;
        }

        final boolean mayContainArrays = canHoldArrayElement(elementType);
        CellRenderer renderer = null;
        StringBuilder primitiveBuffer = null;

        for (int i = 0; i < rowCount; i++) {
            if (i > 0) {
                output.append(ARRAY_PRINT_SEPARATOR);
            }

            final T[] row = a[i];
            output.append('[');

            for (int j = 0; j < columnCount; j++) {
                if (j > 0) {
                    output.append(", ");
                }

                final T value = row[j];
                if (mayContainArrays && value instanceof Object[] array) {
                    if (renderer == null) {
                        renderer = new CellRenderer(null);
                    }
                    // An Appendable can retain the sequence, so expose only an immutable copy.
                    output.append(renderer.renderArray(array, null, null).toString());
                } else if (mayContainArrays && value != null && value.getClass().isArray()) {
                    if (primitiveBuffer == null) {
                        primitiveBuffer = new StringBuilder();
                    } else {
                        primitiveBuffer.setLength(0);
                    }
                    appendPrimitiveArray(primitiveBuffer, value);
                    output.append(primitiveBuffer.toString());
                    if (primitiveBuffer.length() > MAX_REUSABLE_CELL_CHARS) {
                        primitiveBuffer = null;
                    }
                } else if (value instanceof Collection<?> collection && !(value instanceof CharSequence)) {
                    if (renderer == null) {
                        renderer = new CellRenderer(null);
                    }
                    output.append(renderer.renderCollection(collection).toString());
                } else {
                    output.append(N.toString(value));
                }
            }

            output.append(']');
        }
    }

    /**
     * Reuses traversal state across cells of one matrix. An internal builder can be written
     * directly. Caller-owned output gets a complete cell only after every nested value rendered.
     */
    private static final class CellRenderer {
        private final StringBuilder direct;
        private StringBuilder buffer;
        private ArrayFrame root;
        private IdentityHashMap<Object[], ArrayFrame> path;
        private ArrayDeque<Object> containers;
        private IdentityHashMap<Object, Iterator<?>> parents;

        CellRenderer(final StringBuilder direct) {
            this.direct = direct;
        }

        private StringBuilder begin() {
            if (direct != null) {
                return direct;
            }
            if (buffer == null) {
                buffer = new StringBuilder();
            } else {
                buffer.setLength(0);
            }
            return buffer;
        }

        /** The returned buffer is valid only until the next cell. */
        private StringBuilder finish(final StringBuilder result, final int start) {
            // Clearing the length retains capacity. Release a large cell's scratch buffer and
            // deep traversal stack before rendering subsequent cells or growing the output.
            if (result.length() - start > MAX_REUSABLE_CELL_CHARS) {
                root = null;
                path = null;
                containers = null;
                parents = null;
                buffer = null;
            }
            return result;
        }

        StringBuilder renderArray(final Object[] array, final Object[] outer, final Object[] row) {
            if (root == null) {
                root = new ArrayFrame(null);
                path = new IdentityHashMap<>(4);
            }
            final StringBuilder result = begin();
            final int start = result.length();
            appendArray(result, array, root, path, outer, row);
            return finish(result, start);
        }

        // Collections can contain arrays and other collections. Keep the current iterator
        // in a local variable so a flat cell needs no traversal stack or identity map.
        StringBuilder renderCollection(final Collection<?> collection) {
            final StringBuilder result = begin();
            final int start = result.length();
            result.append('[');
            Object current = collection;
            Iterator<?> elements = collection.iterator();
            boolean first = true;

            while (true) {
                if (!elements.hasNext()) {
                    result.append(']');
                    if (current == collection) {
                        return finish(result, start);
                    }
                    current = containers.pop();
                    elements = parents.remove(current);
                    first = false;
                    continue;
                }

                if (!first) {
                    result.append(", ");
                }
                first = false;
                final Object element = elements.next();
                if (element instanceof Object[] || (element instanceof Collection<?> && !(element instanceof CharSequence))) {
                    if (element == current || (parents != null && parents.containsKey(element))) {
                        result.append("[...]");
                    } else {
                        if (parents == null) {
                            containers = new ArrayDeque<>(4);
                            parents = new IdentityHashMap<>(4);
                        }
                        containers.push(current);
                        parents.put(current, elements);
                        result.append('[');
                        current = element;
                        elements = element instanceof Object[] array ? java.util.Arrays.asList(array).iterator() : ((Collection<?>) element).iterator();
                        first = true;
                    }
                } else {
                    appendScalar(result, element, true);
                }
            }
        }
    }

    /**
     * Returns a content hash of the matrix. For ordinary arrays this matches
     * {@link java.util.Arrays#deepHashCode(Object[])} on the backing rows. A reference
     * back to an enclosing array within a cell contributes the zero-based nesting depth
     * of that array. Nested arrays are traversed without recursion, even for long cycles.
     * Shared subarrays contribute at every position. Each call reads the current contents
     * of nested arrays.
     * A matrix with zero rows and a positive column count incorporates
     * its column count because the outer array cannot encode the width.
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
        if (rowCount == 0) {
            return columnCount == 0 ? 1 : 961 + columnCount;
        }

        if (columnCount == 0) {
            return emptyRowsHashCode(rowCount);
        }

        // Track only arrays inside a cell. A cell can refer to its own backing row, which
        // must still hash the same after a shallow copy puts that cell in a different row.
        final boolean flat = !canHoldArrayElement(elementType);
        IdentityHashMap<Object[], ArrayFrame> path = null;
        ArrayFrame root = null;
        ArrayCache cache = null;
        int result = 1;

        for (final T[] row : a) {
            if (flat) {
                result = 31 * result + java.util.Arrays.hashCode(row);
            } else {
                int rowHash = 1;
                for (final Object value : row) {
                    if (value instanceof Object[] array && canHoldArrayElement(array.getClass().getComponentType())) {
                        // Object and Serializable matrices often contain only scalars. Allocate
                        // the traversal state on the first reference array and reuse it for later cells.
                        if (root == null) {
                            root = new ArrayFrame(null);
                            path = new IdentityHashMap<>(4);
                            cache = new ArrayCache();
                        }
                        rowHash = 31 * rowHash + arrayHashCode(array, root, path, cache);
                    } else {
                        // This also covers arrays such as String[], which cannot nest and need no cycle tracking.
                        rowHash = 31 * rowHash + N.deepHashCode(value);
                    }
                }
                result = 31 * result + rowHash;
            }
        }

        return result;
    }

    /**
     * A level of the active traversal of one cell. Keep the stack on the heap since a chain
     * of Object[] values can be arbitrarily deep, even if each array has just one dimension.
     * Equality registers the same frame for both arrays to match back references by depth.
     */
    private static final class ArrayFrame {
        // A cache lookup is more expensive than revisiting a handful of array slots.
        private static final byte MIN_CACHE_SLOTS = 8;
        // Flat leaves take fewer operations per slot than branches. Cache only substantial scans.
        private static final byte MIN_LEAF_CACHE_SLOTS = 64;
        // Bound both the cost of validating one cache hit and the storage retained by that entry.
        private static final int MAX_BACK_EDGES = 64;

        final ArrayFrame parent;
        final int depth;
        Object[] left;
        Object[] right;
        ArrayFrame child;
        boolean childComplete;
        boolean fixedDepth;
        ArrayFrame cycleTarget;
        ArrayFrame deepestTarget;
        ArrayScope scope;
        ArrayList<ArrayPair> backEdges;
        int childCount;
        byte slots; // Saturates at the larger cache threshold.
        int index;
        int hash;
        int depthWeight;
        int ancestorWeight;

        ArrayFrame(final ArrayFrame parent) {
            this.parent = parent;
            depth = parent == null ? 0 : parent.depth + 1;
        }

        void reset(final Object[] left, final Object[] right) {
            this.left = left;
            this.right = right;
            index = 0;
            hash = 1;
            depthWeight = 0;
            ancestorWeight = 0;
            childComplete = false;
            // The initial chain of singleton wrappers stays on every path within this cell.
            fixedDepth = parent == null || (parent.fixedDepth && parent.left.length == 1);
            cycleTarget = null;
            deepestTarget = null;
            backEdges = null;
            childCount = 0;
            slots = (byte) Math.min(left.length, MIN_LEAF_CACHE_SLOTS);
        }

        // Reuse one frame per depth. Within one parent the most recent child's result
        // is valid even for a cycle because all its ancestors are unchanged.
        ArrayFrame descend(final Object[] left, final Object[] right) {
            if (child == null) {
                child = new ArrayFrame(this);
            }
            child.reset(left, right);
            return child;
        }

        // The outermost target determines when all back references move with this branch.
        // The deepest target determines how long all their absolute depths stay fixed.
        void dependOn(final ArrayFrame target) {
            if (cycleTarget == null) {
                cycleTarget = target;
                deepestTarget = target;
            } else if (target.depth < cycleTarget.depth) {
                cycleTarget = target;
            } else if (target.depth > deepestTarget.depth) {
                deepestTarget = target;
            }
        }

        ArrayScope cacheScope() {
            if (cycleTarget == null) {
                return ArrayScope.INDEPENDENT;
            }
            if (cycleTarget == this) {
                return new ArrayScope(null, null, backEdges);
            }
            // The deepest active occurrence pins its entire chain of ancestors. A token
            // distinguishes that occurrence from a later reuse of the same stack frame.
            if (deepestTarget.scope == null) {
                deepestTarget.scope = new ArrayScope(deepestTarget, null, null);
            }
            return cycleTarget == deepestTarget ? deepestTarget.scope : new ArrayScope(cycleTarget, deepestTarget.scope, null);
        }

        boolean tryReuse(final ArrayScope cached) {
            if (cached.target != null) {
                final ArrayScope active = cached.deepest == null ? cached : cached.deepest;
                if (active.target.scope != active) {
                    return false;
                }
                dependOn(cached.target);
                if (cached.deepest != null) {
                    dependOn(active.target);
                }
            } else if (cached.backEdges != null) {
                // If any current ancestor belongs to this closed cycle, the path from it
                // through this parent back to the branch is part of the cycle too. Its
                // last edge must therefore have been a back reference on the first visit.
                for (final ArrayPair source : cached.backEdges) {
                    if (left == source.left || (right != null && right == source.right)) {
                        return false;
                    }
                }
            }
            // Every cached child meets the branch threshold. Count that work even
            // when all the children of a short shared parent are cache hits.
            countChildSlots(MIN_CACHE_SLOTS);
            return true;
        }

        void countChildSlots(final byte childSlots) {
            // Descendants only have to reach the branch threshold. Preserve the work
            // already counted for a wide parent or a large primitive array beside a child.
            if (slots < MIN_CACHE_SLOTS) {
                slots = (byte) Math.min(MIN_CACHE_SLOTS, slots + childSlots);
            }
        }

        void countLeafSlots(final Object value) {
            // A primitive array is processed without descending into another frame.
            if (slots < MIN_LEAF_CACHE_SLOTS && value != null && value.getClass().isArray()) {
                slots = (byte) (slots + Math.min(MIN_LEAF_CACHE_SLOTS - slots, java.lang.reflect.Array.getLength(value)));
            }
        }

        boolean cacheableBranch() {
            // One reference child can sit beside a costly primitive array or many scalars.
            // Use the higher threshold for that case so thin wrapper chains stay uncached.
            final int threshold = childCount == 1 ? MIN_LEAF_CACHE_SLOTS : MIN_CACHE_SLOTS;
            // Once one of several targets is inside this branch, moving only part of the
            // cycle would require separate hash weights for each target. Revisit it instead.
            return childCount > 0 && !fixedDepth && slots >= threshold && (cycleTarget == deepestTarget || deepestTarget.depth < depth)
                    && (backEdges == null || backEdges.size() < MAX_BACK_EDGES);
        }

        // Record only the source of each back reference, regardless of the cycle's
        // length. Deduplicate identical (left, right) pairs so repeated visits to the
        // same back edge do not exhaust MAX_BACK_EDGES and prematurely disable caching.
        // At MAX_BACK_EDGES distinct sources the full list acts as the overflow sentinel.
        void backReferenceTo(final ArrayFrame target) {
            dependOn(target);
            if (target.left.length < 2 || target.cycleTarget != target.deepestTarget) {
                return;
            }
            if (target.backEdges == null) {
                target.backEdges = new ArrayList<>(1);
            }
            final int size = target.backEdges.size();
            if (size >= MAX_BACK_EDGES) {
                return;
            }
            for (int k = 0; k < size; k++) {
                final ArrayPair existing = target.backEdges.get(k);
                if (existing.left == left && existing.right == right) {
                    return;
                }
            }
            target.backEdges.add(new ArrayPair(left, right));
        }

        void addHash(final int valueHash, final int weight, final int externalWeight) {
            hash = 31 * hash + valueHash;
            depthWeight = 31 * depthWeight + weight;
            ancestorWeight = 31 * ancestorWeight + externalWeight;
        }

        void complete(final ArrayCache cache) {
            scope = null; // Descendant results tied to this occurrence expire before the frame is reused.
            if (cycleTarget == this) {
                // Normalize before caching. Moving the cycle shifts its back references too.
                depthWeight += ancestorWeight;
                ancestorWeight = 0;
            } else if (cycleTarget != null) {
                parent.dependOn(cycleTarget);
                if (deepestTarget != cycleTarget) {
                    parent.dependOn(deepestTarget);
                }
            }
            if (childCount == 0 && !fixedDepth && slots >= MIN_LEAF_CACHE_SLOTS) {
                // A large primitive table can be shared through many different singleton wrappers.
                cache.leaves.add(this);
            } else if (cacheableBranch()) {
                cache.addBranch(this);
            }
            parent.countChildSlots(slots);
            parent.childComplete = true;
        }
    }

    // A single active target is its own scope. Several targets share the deepest one's
    // lifetime. A complete cycle instead records the paths that cannot reuse it.
    private record ArrayScope(ArrayFrame target, ArrayScope deepest, List<ArrayPair> backEdges) {
        static final ArrayScope INDEPENDENT = new ArrayScope(null, null, null);
    }

    // Reuse slots and their optional index across cells of one comparison or hash operation,
    // but never reuse a result across cells. Match both identities even when one side shares
    // a subarray and the other side contains separate copies.
    private static final class RecentArrays {
        private static final int LINEAR_LIMIT = 4;

        private CachedArray[] slots = new CachedArray[LINEAR_LIMIT];
        private CachedArray[] buckets;
        private int size;
        private int hand;

        void clear() {
            // Clear only the buckets used in this cell. A single wide cell can precede
            // many short ones, and scanning the full table for each would be costly.
            if (buckets != null) {
                for (int i = 0; i < size; i++) {
                    buckets[slots[i].bucket] = null;
                }
            }
            size = 0;
            hand = 0;
        }

        CachedArray get(final Object[] left, final Object[] right) {
            if (size <= LINEAR_LIMIT) {
                for (int i = 0; i < size; i++) {
                    final CachedArray slot = slots[i];
                    if (slot.left == left && slot.right == right) {
                        slot.reused = true;
                        return slot;
                    }
                }
            } else {
                for (CachedArray slot = buckets[bucket(left, right)]; slot != null; slot = slot.next) {
                    if (slot.left == left && slot.right == right) {
                        slot.reused = true;
                        return slot;
                    }
                }
            }
            return null;
        }

        void add(final ArrayFrame frame) {
            final CachedArray slot;
            if (size < ARRAY_CACHE_LIMIT) {
                if (size == slots.length) {
                    slots = java.util.Arrays.copyOf(slots, 2 * size);
                    buckets = new CachedArray[slots.length];
                    for (int i = 0; i < size; i++) {
                        link(slots[i]);
                    }
                }
                if (slots[size] == null) {
                    slots[size] = new CachedArray();
                }
                slot = slots[size];
                slot.index = size++;
            } else {
                // Clock replacement protects a frequently visited table during a long scan.
                // Clear the reference bit on the first pass and evict only an unused slot.
                while (slots[hand].reused) {
                    slots[hand].reused = false;
                    hand = (hand + 1) % ARRAY_CACHE_LIMIT;
                }
                slot = slots[hand];
                hand = (hand + 1) % ARRAY_CACHE_LIMIT;
                unlink(slot);
            }
            slot.left = frame.left;
            slot.right = frame.right;
            slot.hashAtZero = frame.hash - frame.depth * frame.depthWeight;
            slot.depthWeight = frame.depthWeight;
            slot.ancestorWeight = frame.ancestorWeight;
            slot.scope = frame.cacheScope();
            slot.reused = false;
            if (buckets != null) {
                link(slot);
            }
        }

        void remove(final CachedArray slot) {
            if (buckets != null) {
                unlink(slot);
            }
            // Keep active entries packed for small linear searches, even if an
            // expired entry is removed from the middle of a collision chain.
            final CachedArray last = slots[--size];
            last.index = slot.index;
            slots[last.index] = last;
            slot.index = size;
            slots[size] = slot;
        }

        private int bucket(final Object[] left, final Object[] right) {
            // When the two cells share a table, the pair hash is a multiple of 32.
            final int hash = 31 * System.identityHashCode(left) + System.identityHashCode(right);
            return (hash ^ (hash >>> 16)) & (buckets.length - 1);
        }

        private void link(final CachedArray slot) {
            slot.bucket = bucket(slot.left, slot.right);
            slot.previous = null;
            slot.next = buckets[slot.bucket];
            if (slot.next != null) {
                slot.next.previous = slot;
            }
            buckets[slot.bucket] = slot;
        }

        private void unlink(final CachedArray slot) {
            if (slot.previous == null) {
                buckets[slot.bucket] = slot.next;
            } else {
                slot.previous.next = slot.next;
            }
            if (slot.next != null) {
                slot.next.previous = slot.previous;
            }
        }
    }

    private static final class CachedArray {
        Object[] left;
        Object[] right;
        // Moving a branch shifts internal cycles. Active ancestors retain their absolute depths.
        int hashAtZero;
        int depthWeight;
        int ancestorWeight;
        ArrayScope scope;
        int index;
        int bucket;
        boolean reused;
        CachedArray previous;
        CachedArray next;

        int hashAtDepth(final int depth) {
            return hashAtZero + depth * depthWeight;
        }
    }

    // Keep flat tables and branches with different lifetimes separate. Short-lived cycles
    // can otherwise evict the same shared branch between visits, doubling the work at every level.
    private static final class ArrayCache {
        private static final int INDEPENDENT = 0;
        private static final int ONE_ANCESTOR = 1;
        private static final int SEVERAL_ANCESTORS = 2;
        private static final int SCOPE_COUNT = 3;

        private final RecentArrays leaves = new RecentArrays();
        private RecentArrays[] branches;

        void clear() {
            leaves.clear();
            if (branches != null) {
                for (final RecentArrays group : branches) {
                    if (group != null) {
                        group.clear();
                    }
                }
            }
        }

        void addBranch(final ArrayFrame frame) {
            final int scope;
            if (frame.cycleTarget == null || frame.cycleTarget == frame) {
                scope = INDEPENDENT;
            } else {
                scope = frame.cycleTarget == frame.deepestTarget ? ONE_ANCESTOR : SEVERAL_ANCESTORS;
            }

            // Within each scope, keep costly single-child arrays from evicting a shared branch.
            // Revisiting both sides of an evicted branch can double the traversal at every level.
            final int group = frame.childCount == 1 ? SCOPE_COUNT + scope : scope;
            if (branches == null) {
                branches = new RecentArrays[2 * SCOPE_COUNT];
            }
            if (branches[group] == null) {
                branches[group] = new RecentArrays();
            }
            branches[group].add(frame);
        }

        CachedArray findBranch(final ArrayFrame parent, final Object[] left, final Object[] right) {
            if (branches == null || left.length < 2) {
                return null;
            }
            for (final RecentArrays group : branches) {
                if (group != null) {
                    final CachedArray entry = group.get(left, right);
                    if (entry != null) {
                        if (parent.tryReuse(entry.scope)) {
                            return entry;
                        }
                        // Entering a cycle through another member can change its dependencies.
                        // Remove the old entry before the new traversal can store it in another group.
                        group.remove(entry);
                        return null;
                    }
                }
            }
            return null;
        }
    }

    private static int arrayHashCode(final Object[] array, final ArrayFrame root, final IdentityHashMap<Object[], ArrayFrame> path, final ArrayCache cache) {
        cache.clear();
        ArrayFrame frame = root;
        frame.reset(array, null);
        path.put(array, frame);

        while (true) {
            if (frame.index == frame.left.length) {
                path.remove(frame.left);
                if (frame.parent == null) {
                    return frame.hash;
                }

                frame.complete(cache);
                frame = frame.parent;
                frame.addHash(frame.child.hash, frame.child.depthWeight, frame.child.ancestorWeight);
                continue;
            }

            final Object value = frame.left[frame.index++];
            if (value instanceof Object[] child) {
                frame.childCount++;
                if (frame.childComplete && child == frame.child.left) {
                    frame.addHash(frame.child.hash, frame.child.depthWeight, frame.child.ancestorWeight);
                    continue;
                }
                final CachedArray leaf = cache.leaves.get(child, null);
                if (leaf != null) {
                    frame.countChildSlots(ArrayFrame.MIN_CACHE_SLOTS);
                    frame.addHash(leaf.hashAtZero, 0, 0);
                    continue;
                }
                final ArrayFrame ancestor = path.get(child);
                if (ancestor == null) {
                    final CachedArray branch = cache.findBranch(frame, child, null);
                    if (branch != null) {
                        frame.addHash(branch.hashAtDepth(frame.depth + 1), branch.depthWeight, branch.ancestorWeight);
                        continue;
                    }
                    frame = frame.descend(child, null);
                    path.put(child, frame);
                } else if (ancestor == frame || ancestor.fixedDepth) {
                    frame.addHash(ancestor.depth, ancestor.fixedDepth ? 0 : 1, 0);
                } else {
                    frame.backReferenceTo(ancestor);
                    frame.addHash(ancestor.depth, 0, 1);
                }
            } else {
                frame.countLeafSlots(value);
                frame.addHash(N.deepHashCode(value), 0, 0);
            }
        }
    }

    /**
     * Compares this matrix with another matrix by shape and cell values. Two matrices
     * with different runtime element types can be equal. Ordinary values use
     * {@link Objects#equals(Object, Object)}, and array-valued cells use deep content
     * equality. If an array refers back to an enclosing array, the corresponding
     * reference in the other cell must point back to the same nesting level. Traversal
     * uses an explicit stack so the call stack does not limit the nesting depth.
     * Sharing a subarray or storing independent copies gives the same result as long as
     * the copies preserve which enclosing arrays the cycles refer to.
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

            ArrayFrame root = null;
            ArrayCache cache = null;
            IdentityHashMap<Object[], ArrayFrame> leftPath = null;
            IdentityHashMap<Object[], ArrayFrame> rightPath = null;

            for (int i = 0; i < rowCount; i++) {
                final Object[] left = a[i];
                final Object[] right = another.a[i];

                if (left == right) {
                    continue;
                }

                for (int j = 0; j < columnCount; j++) {
                    final Object x = left[j];
                    final Object y = right[j];
                    if (x == y) {
                        continue;
                    }
                    if (x instanceof Object[] xs && y instanceof Object[] ys) {
                        // Arrays such as String[] cannot nest, so they need no cycle tracking.
                        if (!canHoldArrayElement(xs.getClass().getComponentType()) || !canHoldArrayElement(ys.getClass().getComponentType())) {
                            if (!java.util.Arrays.equals(xs, ys)) {
                                return false;
                            }
                            continue;
                        }
                        if (root == null) {
                            root = new ArrayFrame(null);
                            cache = new ArrayCache();
                            leftPath = new IdentityHashMap<>(4);
                            rightPath = new IdentityHashMap<>(4);
                        }
                        if (!arrayEquals(xs, ys, root, leftPath, rightPath, cache)) {
                            return false;
                        }
                    } else if (!Objects.deepEquals(x, y)) {
                        return false;
                    }
                }
            }

            return true;
        }

        return false;
    }

    // A back edge depends on the identity of both sources, even for arrays with equal contents.
    private record ArrayPair(Object[] left, Object[] right) {
    }

    private static boolean arrayEquals(final Object[] left, final Object[] right, final ArrayFrame root, final IdentityHashMap<Object[], ArrayFrame> leftPath,
            final IdentityHashMap<Object[], ArrayFrame> rightPath, final ArrayCache cache) {
        if (left.length != right.length) {
            return false;
        }

        cache.clear();
        ArrayFrame frame = root;
        frame.reset(left, right);
        leftPath.put(left, frame);
        rightPath.put(right, frame);

        while (true) {
            if (frame.index == frame.left.length) {
                leftPath.remove(frame.left);
                rightPath.remove(frame.right);
                if (frame.parent == null) {
                    return true;
                }
                frame.complete(cache);
                frame = frame.parent;
                continue;
            }

            // Even identical nested arrays can point to different ancestors in the two paths.
            final Object x = frame.left[frame.index];
            final Object y = frame.right[frame.index++];
            if (x instanceof Object[] xs && y instanceof Object[] ys) {
                frame.childCount++;
                if (frame.childComplete && xs == frame.child.left && ys == frame.child.right) {
                    continue;
                }
                if (cache.leaves.get(xs, ys) != null) {
                    frame.countChildSlots(ArrayFrame.MIN_CACHE_SLOTS);
                    continue;
                }
                final ArrayFrame ancestor = leftPath.get(xs);
                if (ancestor != rightPath.get(ys) || xs.length != ys.length) {
                    return false;
                }

                if (ancestor == null) {
                    if (cache.findBranch(frame, xs, ys) != null) {
                        continue;
                    }
                    frame = frame.descend(xs, ys);
                    leftPath.put(xs, frame);
                    rightPath.put(ys, frame);
                } else if (ancestor != frame && !ancestor.fixedDepth) {
                    frame.backReferenceTo(ancestor);
                }
            } else if (!Objects.deepEquals(x, y)) {
                return false;
            } else {
                frame.countLeafSlots(x);
            }
        }
    }

    /**
     * Returns this matrix in the format of {@link java.util.Arrays#deepToString(Object[])}.
     * The format consists of matrix elements in a two-dimensional array format with rows enclosed in brackets.
     * Array-typed elements (for example in a {@code Matrix<int[]>}) are formatted deeply by content, and
     * {@code null} elements render as {@code "null"}. Any zero-row matrix ({@code 0 x N}) renders as
     * {@code "[]"}, whereas an {@code N x 0} matrix renders its {@code N} empty rows (for example
     * {@code "[[], []]"} for {@code 2 x 0}).
     * Nested reference arrays are traversed without recursion. A reference to an enclosing array
     * renders as {@code [...]}, and a repeated array outside the current path renders in full.
     *
     * <p>Any other value, including a collection, is formatted by its own {@code toString()}.
     * In {@link #println()} and {@link #appendTo(Appendable)}, a collection stored directly
     * in a cell expands in iteration order, including any nested collections and arrays.
     * A reference back to an enclosing collection or array renders as {@code [...]}. A
     * value that also implements {@link CharSequence} renders as text.</p>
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
        return render(false);
    }

    private String render(final boolean multiline) {
        if (rowCount == 0) {
            return "[]";
        }

        // Small renderings can reuse a pooled buffer. When the separators alone require
        // a large buffer, avoid growing and then discarding a pooled one on every call.
        final int punctuation = renderingCapacity(multiline);
        final boolean usePool = punctuation <= 16 * 1024;
        final StringBuilder sb = usePool ? Objectory.createStringBuilder(punctuation) : new StringBuilder();

        try {
            appendRows(sb, multiline, false, punctuation);
            return sb.toString();
        } finally {
            if (usePool) {
                Objectory.recycle(sb);
            }
        }
    }

    private static void appendArray(final StringBuilder sb, final Object[] array, ArrayFrame frame, final IdentityHashMap<Object[], ArrayFrame> path,
            final Object[] outer, final Object[] row) {
        frame.reset(array, null);
        path.put(array, frame);
        sb.append('[');

        while (frame != null) {
            if (frame.index == frame.left.length) {
                sb.append(']');
                // Forget completed siblings. Only references to active ancestors form cycles.
                path.remove(frame.left);
                frame = frame.parent;
                continue;
            }

            if (frame.index > 0) {
                sb.append(", ");
            }

            final Object value = frame.left[frame.index++];
            if (value instanceof Object[] child) {
                if (child == outer || child == row || path.containsKey(child)) {
                    sb.append("[...]");
                } else {
                    sb.append('[');
                    frame = frame.descend(child, null);
                    path.put(child, frame);
                }
            } else if (value != null && value.getClass().isArray()) {
                appendPrimitiveArray(sb, value);
            } else {
                appendScalar(sb, value, false);
            }
        }
    }

    // Write boxed primitives directly to avoid allocating one temporary string per cell.
    private static void appendScalar(final StringBuilder sb, final Object value, final boolean multilineCell) {
        switch (value) {
            case null -> sb.append("null");
            case String s -> sb.append(s);
            case Integer n -> sb.append(n.intValue());
            case Long n -> sb.append(n.longValue());
            case Byte n -> sb.append(n.byteValue());
            case Short n -> sb.append(n.shortValue());
            case Character c -> sb.append(c.charValue());
            case Boolean b -> sb.append(b.booleanValue());
            case Float n -> appendFloat(sb, n);
            case Double n -> appendDouble(sb, n);
            default -> sb.append(multilineCell ? N.toString(value) : String.valueOf(value));
        }
    }

    /**
     * Base iterator over a matrix's row array that holds {@code rows} in a mutable superclass field rather than
     * capturing {@code backingRows} in a synthetic {@code val$} field, allowing the backing array to be released
     * for garbage collection as soon as the iterator is exhausted.
     *
     * @param <T> the matrix cell type
     */
    private abstract static class RowsBackedObjIterator<T> extends ObjIteratorEx<T> {
        /** The backing rows, or {@code null} once the iterator no longer needs them. */
        T[][] rows;

        RowsBackedObjIterator(final T[][] rows) {
            this.rows = rows;
        }

        @Override
        public final void advance(final long n) {
            advanceReportingEnd(n);
        }

        // Both skip entry points must release the backing rows at the same position.
        @Override
        protected abstract boolean advanceReportingEnd(long n);
    }
}
