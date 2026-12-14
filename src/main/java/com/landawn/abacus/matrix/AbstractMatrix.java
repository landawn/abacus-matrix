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

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Formattable;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

import com.landawn.abacus.annotation.MayReturnNull;
import com.landawn.abacus.annotation.SuppressFBWarnings;
import com.landawn.abacus.util.IOUtil;
import com.landawn.abacus.util.InternalUtil;
import com.landawn.abacus.util.N;
import com.landawn.abacus.util.Numbers;
import com.landawn.abacus.util.Objectory;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

/**
 * Common base for mutable, rectangular matrices of primitive and reference values.
 *
 * <h2>Storage and shape</h2>
 *
 * <p>Row and column indexes start at zero. Each row is a distinct, non-null array of the
 * same length. The {@code View} suffix signals live storage, as in {@link #rowView(int)}.
 * {@link #unsafeBackingArray()} copies the outer array and shares the rows. Methods with
 * the {@code Copy} suffix, such as {@link #rowCopy(int)}, {@link #columnCopy(int)} and
 * {@link #mainDiagonalCopy()}, return independent arrays. {@link #flatten()} and {@link #copy()}
 * also provide independent cell storage. For a {@link Matrix} these copies still share the
 * referenced objects. A primitive {@code 0 x 0} result may reuse the type's empty instance.</p>
 *
 * <p>{@link #reshape(int, int)} preserves the cell count and row-major order.
 * {@link #reshapeAndPad(int, int)} can add cells. {@link #resize(int, int)} preserves
 * the overlapping rows and columns at their original coordinates. A matrix with zero
 * rows or columns is empty, and its other dimension still matters. For example,
 * transposing a {@code 0 x N} matrix produces an {@code N x 0} matrix.</p>
 *
 * <p>Both dimensions are {@code int} values. Their product, {@link #elementCount()}, is a
 * {@code long}. A matrix can therefore hold more cells than a single Java array or list can
 * represent. Use {@link #rowStreams()} or {@link #forEachIndices(Throwables.IntBiConsumer)}
 * to process such a matrix without flattening it.</p>
 *
 * <h2>Mutation and traversal</h2>
 *
 * <p>Methods such as {@code setRow} replace values, and methods such as {@code updateRow}
 * and {@code updateAll} transform them in place. {@link #mutateViaFlatArray(Throwables.Consumer)}
 * passes a temporary, flattened array to the action and copies the values back only if
 * the action returns normally.</p>
 *
 * <p>Use {@link #forEachIndices(Throwables.IntBiConsumer)} for coordinates and the concrete
 * type's {@code forEach} for values, such as {@link IntMatrix#forEach(Throwables.IntConsumer)}
 * or {@link Matrix#forEach(Throwables.Consumer)}. {@link #rowMajorStream()} and
 * {@link #columnMajorStream()} traverse cells. {@link #rowStreams()} and {@link #columnStreams()}
 * provide one stream per row or column. Operations that consult {@link ParallelMode} run
 * sequentially by default. Callbacks used in parallel must be thread-safe.</p>
 *
 * <h2>Combining and converting matrices</h2>
 *
 * <p>Each concrete type provides {@code zipWith} for combining corresponding cells of two
 * or three matrices of the same shape. {@link Matrix} also accepts a target element type.
 * {@link Matrices} provides static {@code zip} overloads for {@link ByteMatrix}, {@link IntMatrix},
 * {@link LongMatrix}, {@link DoubleMatrix} and {@link Matrix}, including collection overloads.
 * Its {@code zipToInt}, {@code zipToLong}, {@code zipToDouble} and {@code zipToObj} methods
 * support selected conversions during a zip.</p>
 *
 * <p>Each primitive matrix provides {@code boxed()} and {@code unbox(Matrix)}. Every non-boolean
 * primitive matrix, including {@link CharMatrix}, converts directly to each of {@link IntMatrix},
 * {@link LongMatrix}, {@link FloatMatrix} and {@link DoubleMatrix} except its own type.
 * Java's primitive conversions can lose precision or range.
 * {@link BooleanMatrix#toIntMatrix()} maps {@code false} to {@code 0} and {@code true}
 * to {@code 1}. For other target types, use a reference matrix's {@code mapToByte},
 * {@code mapToChar}, {@code mapToShort} or {@code mapToBoolean}.</p>
 *
 * <h2>Example</h2>
 *
 * <pre>{@code
 * int[][] rows = { { 1, 2 }, { 3, 4 } };
 * IntMatrix matrix = IntMatrix.wrap(rows);
 * int[] snapshot = matrix.rowCopy(0);
 * matrix.rowView(0)[1] = 9;
 * assert rows[0][1] == 9;
 * assert snapshot[1] == 2;
 * }</pre>
 *
 * @param <A> the row array type, such as {@code int[]} or {@code Object[]}
 * @param <PL> the list type returned by {@link #flatten()}
 * @param <ES> the element stream type returned by {@link #rowMajorStream()}
 * @param <RS> the stream of element streams returned by {@link #rowStreams()} and {@link #columnStreams()}
 * @param <M> the concrete matrix type returned by operations that preserve the matrix type
 * @see Matrices
 * @see Matrix
 * @see BooleanMatrix
 * @see ByteMatrix
 * @see CharMatrix
 * @see ShortMatrix
 * @see IntMatrix
 * @see LongMatrix
 * @see FloatMatrix
 * @see DoubleMatrix
 */
public abstract sealed class AbstractMatrix<A, PL, ES, RS, M extends AbstractMatrix<A, PL, ES, RS, M>>
        permits BooleanMatrix, CharMatrix, ByteMatrix, ShortMatrix, DoubleMatrix, FloatMatrix, IntMatrix, LongMatrix, Matrix {

    /**
     * Row separator inserted between rows when a matrix is rendered as text, for example by
     * {@link #println()} and {@link #appendTo(Appendable)}.
     * Fixed to the Unix line separator ({@code "\n"}) so that printed output is consistent
     * across platforms.
     */
    static final String ARRAY_PRINT_SEPARATOR = IOUtil.LINE_SEPARATOR_UNIX;

    /**
     * Returns the current thread's non-cryptographic default generator for convenience random factories.
     * Callers that need reproducibility or stronger randomness should use an overload accepting a
     * {@link RandomGenerator}.
     *
     * @return {@link ThreadLocalRandom#current()}, the calling thread's generator
     */
    static RandomGenerator defaultRandomGenerator() {
        return ThreadLocalRandom.current();
    }

    /** The {@code char} default value ({@code '\0'}), used to fill newly introduced cells. */
    static final char CHAR_0 = (char) 0;

    /** The {@code byte} default value ({@code 0}), used to fill newly introduced cells. */
    static final byte BYTE_0 = (byte) 0;

    /** The {@code short} default value ({@code 0}), used to fill newly introduced cells. */
    static final short SHORT_0 = (short) 0;

    // ==================== Standardized Exception Message Constants ====================
    // These constants ensure consistent exception messages across all matrix classes.

    /** Exception message format for row index out of bounds. Arguments: rowIndex, rowCount */
    static final String MSG_ROW_INDEX_OUT_OF_BOUNDS = "Row index {} is out of bounds. Valid range is [0, {})";

    /** Exception message format for column index out of bounds. Arguments: columnIndex, columnCount */
    static final String MSG_COLUMN_INDEX_OUT_OF_BOUNDS = "Column index {} is out of bounds. Valid range is [0, {})";

    /** Exception message format for row length mismatch. Arguments: expected, actual */
    static final String MSG_ROW_LENGTH_MISMATCH = "Row length mismatch: expected {} columns but got {}";

    /** Exception message format for column length mismatch. Arguments: expected, actual */
    static final String MSG_COLUMN_LENGTH_MISMATCH = "Column length mismatch: expected {} rows but got {}";

    /** Exception message format for diagonal array length mismatch. Arguments: expected, actual */
    static final String MSG_DIAGONAL_LENGTH_MISMATCH = "Diagonal array length must equal min(rowCount, columnCount): expected {} but got {}";

    /** Exception message format for non-rectangular input. Arguments: expectedColumnCount, rowIndex, actualColumnCount */
    static final String MSG_NOT_RECTANGULAR = "Matrix must be rectangular: expected {} columns per row, but row {} has {} columns";

    /** Exception message format for stackVertically column count mismatch. Arguments: thisColumnCount, otherColumnCount */
    static final String MSG_VSTACK_COLUMN_MISMATCH = "Column count mismatch for stackVertically: this matrix has {} columns but other has {}";

    /** Exception message format for stackHorizontally row count mismatch. Arguments: thisRowCount, otherRowCount */
    static final String MSG_HSTACK_ROW_MISMATCH = "Row count mismatch for stackHorizontally: this matrix has {} rows but other has {}";

    /** Exception message format for negative dimension. Arguments: paramName, value */
    static final String MSG_NEGATIVE_DIMENSION = "{} cannot be negative: {}";

    /** Exception message format for non-positive repeats. Arguments: rowRepeats, columnRepeats */
    static final String MSG_REPEATS_NOT_POSITIVE = "rowRepeats and columnRepeats must be positive: rowRepeats={}, columnRepeats={}";

    /** Exception message format for duplicate row storage. Arguments: currentRowIndex, firstRowIndex */
    static final String MSG_DUPLICATE_ROW = "Rows must have independent storage: row {} is the same array as row {}";

    // ==================== End Exception Message Constants ====================

    /**
     * The number of rows in this matrix.
     * This value is immutable after matrix creation.
     */
    final int rowCount;

    /**
     * The number of columns in this matrix.
     * This value is immutable after matrix creation.
     */
    final int columnCount;

    /**
     * The total number of elements in this matrix (rows × columns).
     * Fixed at construction for the lifetime of the instance.
     */
    final long elementCount;

    /**
     * The private outer array. A wrapped matrix shares its rows with the caller, while a copy
     * owns independent rows.
     */
    final A[] a;

    /**
     * The element type tracked for this matrix. For primitive matrices this is the matching
     * primitive class (e.g. {@code int.class}); for {@link Matrix} it is the normalized backing row
     * component type (primitive scalar tokens are normalized to their wrapper classes).
     * Read via {@link #elementType()}.
     */
    final Class<?> elementType;

    /**
     * Constructs a new {@code AbstractMatrix} with the specified two-dimensional array and element type.
     * The constructor validates that all rows are non-{@code null} and have the same length.
     * The supplied outer array is shallow-copied so callers cannot replace or reorder this
     * matrix's rows after construction. Individual rows remain shared.
     *
     * @param a the two-dimensional array containing matrix data; must not be {@code null}
     * @param elementType the element type of the matrix (e.g. {@code int.class});
     *        must not be {@code null}
     * @throws IllegalArgumentException if {@code a} or {@code elementType} is {@code null},
     *         if any row of {@code a} is {@code null}, if rows have different lengths, or if two
     *         logical rows are the same array object
     */
    @SuppressFBWarnings("CT_CONSTRUCTOR_THROW")
    AbstractMatrix(final A[] a, final Class<?> elementType) throws IllegalArgumentException {
        this(a, elementType, 0, true, false);
    }

    /**
     * Constructs a matrix with an explicit logical column count. The explicit form is required
     * for a {@code 0 x N} matrix because a zero-length outer array cannot encode {@code N}.
     *
     * @param a the row arrays; must be non-{@code null}, rectangular, and identity-distinct
     * @param elementType the matrix element type; must be non-{@code null}
     * @param explicitColumnCount the logical column count; must be non-negative and, when rows
     *        are present, equal to every row's length
     * @throws IllegalArgumentException if {@code a} or {@code elementType} is {@code null}, if
     *         {@code explicitColumnCount} is negative, if any row of {@code a} is {@code null} or its length
     *         differs from {@code explicitColumnCount}, or if two logical rows are the same array object
     */
    @SuppressFBWarnings("CT_CONSTRUCTOR_THROW")
    AbstractMatrix(final A[] a, final Class<?> elementType, final int explicitColumnCount) throws IllegalArgumentException {
        this(a, elementType, explicitColumnCount, false);
    }

    /**
     * Maximum row count for which duplicate-row validation uses an inline pairwise identity scan
     * instead of allocating a {@link RowIdentityIndex}.
     */
    static final int SMALL_ROW_IDENTITY_SCAN_LIMIT = 16;

    /** Keep permutation scratch bounded even when a single row spans many megabytes. */
    private static final int MAX_ROW_COPY_CHUNK = 8192;

    /** Tile edge size for cache-blocked transpose and 90/270-degree rotations on large matrices. */
    static final int TRANSPOSE_TILE_SIZE = 32;

    /**
     * The dimension that at least one axis must reach before transpose, 90/270-degree rotations and the column-major
     * {@code toArray} copy switch to cache-blocked loops; see {@link #shouldTileTranspose(int, int)}.
     */
    static final int TRANSPOSE_TILE_THRESHOLD = 64;

    /**
     * Minimum length along both axes for cache-blocked transposes. Keeping this at {@code 2} ensures
     * {@code 2 x N}, {@code 3 x N}, {@code N x 2}, and {@code N x 3} matrices read each row once in
     * cache-sized strips instead of re-streaming DRAM multiple times, while {@code 1 x N} and {@code N x 1}
     * vectors stay on their single-pass fast paths.
     */
    static final int TRANSPOSE_TILE_MIN_SIDE = 2;

    /** A quarter turn transposes the axes and reverses one of them. */
    enum TransposeOrder {
        PLAIN, CLOCKWISE, COUNTERCLOCKWISE
    }

    /**
     * Cells per unit of work estimate passed to {@link Matrices#shouldRunInParallel(AbstractMatrix, long)} for
     * non-callback primitive array kernels (element-wise arithmetic/logical ops and primitive-to-primitive conversions),
     * keeping L1-resident inputs (e.g. {@code 91 x 91}) sequential under {@link ParallelMode#AUTO} while parallelizing
     * from {@code 16 * 8192 = 131,072} cells (and at any non-empty size under {@link ParallelMode#FORCE_ON}).
     */
    static final int PRIMITIVE_OP_CELLS_PER_WORK_UNIT = 16;

    /**
     * Cells per unit of work estimate passed to {@link Matrices#shouldRunInParallel(AbstractMatrix, long)} for
     * {@code boxed()} and {@code unbox(Matrix)} on exact boxed storage, keeping small inputs sequential
     * under {@link ParallelMode#AUTO} while parallelizing from {@code 8 * 8192 = 65,536} cells.
     * Unboxing erased storage uses the corresponding map operation's scheduling and cancellation policy.
     */
    static final int BOXED_CELLS_PER_WORK_UNIT = 8;

    /**
     * Returns whether a transpose-like copy of a {@code rowCount x columnCount} source should use cache-blocked tiles:
     * when both axes have at least {@link #TRANSPOSE_TILE_MIN_SIDE} elements and at least one reaches
     * {@link #TRANSPOSE_TILE_THRESHOLD}.
     *
     * @param rowCount the source row count
     * @param columnCount the source column count
     * @return {@code true} to tile
     */
    static boolean shouldTileTranspose(final int rowCount, final int columnCount) {
        return rowCount >= TRANSPOSE_TILE_MIN_SIDE && columnCount >= TRANSPOSE_TILE_MIN_SIDE
                && (rowCount >= TRANSPOSE_TILE_THRESHOLD || columnCount >= TRANSPOSE_TILE_THRESHOLD);
    }

    /**
     * Returns whether a sequential integral matrix product should use the cache-blocked kernel: when every dimension
     * reaches {@code minDimension} and the right-hand operand ({@code innerCount x resultColumnCount} elements of
     * {@code elementBytes} bytes) is at least {@code minRightBytes}.
     *
     * <p>While the right-hand matrix stays cache-resident, the plain i-k-j loop, with its longer vectorized {@code j}
     * runs, is faster; tiling only wins once it outgrows the cache, at a size each kernel measures for itself.</p>
     *
     * @param rowCount the left-hand row count
     * @param innerCount the shared inner dimension
     * @param resultColumnCount the result column count
     * @param minDimension the least size every dimension needs for the kernel's tiles to fill
     * @param elementBytes the size in bytes of one right-hand element
     * @param minRightBytes the smallest right-hand operand, in bytes, for which the kernel pays off
     * @return {@code true} to use the cache-blocked kernel
     */
    static boolean shouldTileMatrixMultiply(final int rowCount, final int innerCount, final int resultColumnCount, final int minDimension,
            final int elementBytes, final long minRightBytes) {
        // Divide minRightBytes by elementBytes instead of multiplying innerCount * resultColumnCount * elementBytes,
        // which would overflow signed 64-bit long when innerCount and resultColumnCount approach Integer.MAX_VALUE.
        return rowCount >= minDimension && innerCount >= minDimension && resultColumnCount >= minDimension
                && (minRightBytes <= 0 || (elementBytes > 0 && (long) innerCount * resultColumnCount >= Math.ceilDiv(minRightBytes, elementBytes)));
    }

    /**
     * Checks an outer product of byte, short or char values before allocating any result rows.
     * The work is linear in the combined lengths of the operands, even if the first overflow
     * occurs in the last cell. Products of two unsigned chars require a long.
     *
     * @param left value at the supplied index in this matrix's single column
     * @param right value at the supplied index in the other matrix's single row
     * @param resultColumnCount length of that row
     * @param minValue smallest representable result
     * @param maxValue largest representable result
     * @return whether at least one product is nonzero and the result needs to be populated
     * @throws ArithmeticException if a product is out of range
     */
    final boolean checkOuterProduct(final IntUnaryOperator left, final IntUnaryOperator right, final int resultColumnCount, final int minValue,
            final int maxValue) throws ArithmeticException {
        if (rowCount == 0 || resultColumnCount == 0) {
            return false;
        }

        int minRight = 0;
        int maxRight = 0;

        for (int j = 0; j < resultColumnCount; j++) {
            final int value = right.applyAsInt(j);
            minRight = Math.min(minRight, value);
            maxRight = Math.max(maxRight, value);
        }

        if (minRight == 0 && maxRight == 0 && minValue <= 0 && maxValue >= 0) {
            return false;
        }

        boolean nonzero = false;
        for (int i = 0; i < rowCount; i++) {
            final long factor = left.applyAsInt(i);
            nonzero |= factor != 0;
            final long first = factor * minRight;
            final long second = factor * maxRight;

            // A negative factor reverses the extrema. Only rescan the first failing row so
            // the diagnostic identifies the first overflowing product in row-major order.
            if (Math.min(first, second) < minValue || Math.max(first, second) > maxValue) {
                for (int j = 0; j < resultColumnCount; j++) {
                    final long product = factor * right.applyAsInt(j);

                    if (product < minValue || product > maxValue) {
                        throw new ArithmeticException(elementType.getName() + " overflow: " + product);
                    }
                }
            }
        }

        return nonzero;
    }

    /**
     * Constructs a matrix, optionally trusting library-allocated storage.
     *
     * <p>Pass {@code true} for {@code rowsAreKnownDistinct} only when the library owns the outer array
     * and guarantees non-null, identity-distinct rows of length {@code explicitColumnCount}. Freshly
     * allocated result rows meet these conditions by construction. {@link Matrix#wrap(Class, Object[][])}
     * also qualifies because it validates the shared rows while building a private outer array.
     * This avoids another outer-array clone, row scan and identity table.</p>
     *
     * @param a the row arrays; must be non-{@code null} and rectangular
     * @param elementType the matrix element type; must be non-{@code null}
     * @param explicitColumnCount the logical column count; must be non-negative and, when rows
     *        are present, equal to every row's length
     * @param rowsAreKnownDistinct whether the library owns the outer array and guarantees all row invariants
     * @throws IllegalArgumentException if {@code a} or {@code elementType} is {@code null}, if
     *         {@code explicitColumnCount} is negative, or, when {@code rowsAreKnownDistinct} is {@code false},
     *         if any row of {@code a} is {@code null}, its length differs from {@code explicitColumnCount},
     *         or two logical rows are the same array object
     */
    @SuppressFBWarnings("CT_CONSTRUCTOR_THROW")
    AbstractMatrix(final A[] a, final Class<?> elementType, final int explicitColumnCount, final boolean rowsAreKnownDistinct) throws IllegalArgumentException {
        this(a, elementType, explicitColumnCount, false, rowsAreKnownDistinct);
    }

    /**
     * Adopts trusted rows with an explicit width. For caller-owned arrays, infer or verify
     * the width against the private outer snapshot so replacing a row cannot bypass validation.
     */
    @SuppressFBWarnings("CT_CONSTRUCTOR_THROW")
    private AbstractMatrix(final A[] a, final Class<?> elementType, final int explicitColumnCount, final boolean inferColumns,
            final boolean rowsAreKnownDistinct) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(elementType, cs.elementType);

        if (!inferColumns && explicitColumnCount < 0) {
            throw new IllegalArgumentException(formatMsg(MSG_NEGATIVE_DIMENSION, cs.columnCount, explicitColumnCount));
        }

        final A[] validatedRows;
        final int resolvedColumnCount;

        if (rowsAreKnownDistinct) {
            validatedRows = a;
            resolvedColumnCount = explicitColumnCount;
        } else {
            // The logical shape is cached, so retaining the caller's outer array would let a row
            // replacement silently invalidate every bounds and traversal invariant in this class.
            validatedRows = a.clone();

            final int len = validatedRows.length;

            if (len == 0) {
                resolvedColumnCount = inferColumns ? 0 : explicitColumnCount;
            } else {
                // Validate row 0 before allocating RowIdentityIndex so a null or mismatched first
                // row fails fast without allocating a potentially multi-megabyte hash table.
                final A firstRow = validatedRows[0];
                if (firstRow == null) {
                    throw new IllegalArgumentException("Row 0 cannot be null");
                }

                final int firstRowLength = length(firstRow);
                if (inferColumns) {
                    resolvedColumnCount = firstRowLength;
                } else {
                    resolvedColumnCount = explicitColumnCount;
                    if (firstRowLength != resolvedColumnCount) {
                        throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, resolvedColumnCount, 0, firstRowLength));
                    }
                }

                if (len > 1) {
                    final RowIdentityIndex seenRows = len > SMALL_ROW_IDENTITY_SCAN_LIMIT ? new RowIdentityIndex(validatedRows, len) : null;
                    if (seenRows != null) {
                        seenRows.add(0);
                    }

                    // Validate the snapshot, not the caller's array: a concurrent write to `a` between the
                    // clone above and this loop would otherwise let an invalid row reach `this.a` unchecked.
                    for (int i = 1; i < len; i++) {
                        final A row = validatedRows[i];
                        if (row == null) {
                            throw new IllegalArgumentException("Row " + i + " cannot be null");
                        }

                        final int rowLength = length(row);

                        if (rowLength != resolvedColumnCount) {
                            throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, resolvedColumnCount, i, rowLength));
                        }

                        checkRowIdentity(validatedRows, i, seenRows);
                    }
                }
            }
        }

        this.a = validatedRows;
        this.elementType = elementType;
        rowCount = validatedRows.length;
        columnCount = resolvedColumnCount;
        elementCount = (long) resolvedColumnCount * rowCount;
    }

    /** Each physical row can represent only one independently writable logical row. */
    static void checkRowIdentity(final Object[] rows, final int index, final RowIdentityIndex seenRows) {
        // The preceding rows are already distinct. A short scan avoids a table and identity hashes for small inputs.
        final int firstIndex = seenRows == null ? lastIndexOfRow(rows, rows[index], 0, index) : seenRows.add(index);
        if (firstIndex >= 0) {
            throw new IllegalArgumentException(formatMsg(MSG_DUPLICATE_ROW, index, firstIndex));
        }
    }

    /**
     * Takes a private outer snapshot for a copying or converting factory. The caller has
     * already excluded null and empty inputs. Validate every row before allocating the result data
     * so even a malformed last row is diagnosed before a large conversion starts.
     *
     * <p>Repeated rows are valid here because each occurrence is copied separately. Only wrapping
     * factories need to check row identity.</p>
     */
    static <R> R[] snapshotRectangularRows(final R[] source) {
        // Validate the same row references the factory will read, even if the caller replaces a row.
        final R[] rows = source.clone();
        if (rows[0] == null) {
            throw new IllegalArgumentException("Row 0 cannot be null");
        }

        final int columns = java.lang.reflect.Array.getLength(rows[0]);
        for (int i = 1; i < rows.length; i++) {
            final R row = rows[i];
            if (row == null) {
                throw new IllegalArgumentException("Row " + i + " cannot be null");
            }

            final int length = java.lang.reflect.Array.getLength(row);
            if (length != columns) {
                throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, columns, i, length));
            }
        }

        return rows;
    }

    /**
     * Copies the part of a possibly ragged source that fits at the destination. Validate the
     * indices and source even for a zero-area copy. The endpoints themselves are valid.
     */
    final void copyRowsFrom(final int destRowIndex, final int destColumnIndex, final A[] source) {
        if (destRowIndex < 0 || destRowIndex > rowCount) {
            throw new IndexOutOfBoundsException(formatMsg("destRowIndex({}) must be in [0, rowCount({})]", destRowIndex, rowCount));
        }
        if (destColumnIndex < 0 || destColumnIndex > columnCount) {
            throw new IndexOutOfBoundsException(formatMsg("destColumnIndex({}) must be in [0, columnCount({})]", destColumnIndex, columnCount));
        }
        N.checkArgNotNull(source, cs.source);

        final int rows = Math.min(rowCount - destRowIndex, source.length);
        final int columns = columnCount - destColumnIndex;
        if (rows == 0 || columns == 0) {
            return;
        }

        if (destRowIndex > 0 && rows > 1 && destColumnIndex < columns) {
            // In a downward move the first destination row is also a later source row.
            // Find its offset only within the part that could overlap.
            final int shift = lastIndexOfRow(source, a[destRowIndex], 1, Math.min(destRowIndex + 1, rows));
            if (shift > 0 && canCopyRowRun(source, 0, destRowIndex - shift, destRowIndex, rows)) {
                // Read from our private row table. With covariant arrays, writing a row
                // can even overwrite entries of the caller's outer source array.
                for (int i = destRowIndex + rows - 1; i >= destRowIndex; i--) {
                    System.arraycopy(a[i - shift], 0, a[i], destColumnIndex, columns);
                }
                return;
            }
        }

        // Even a one-column rotation can otherwise require a saved array for nearly every row.
        // Avoid the extra permutation check for small rectangles.
        if (rows > 1 && (columns >= 16 || rows > SMALL_ROW_IDENTITY_SCAN_LIMIT) && destColumnIndex < columns
                && copyRowPermutation(source, destRowIndex, destColumnIndex, rows, columns)) {
            return;
        }

        copyRowsForward(snapshotRowsIfBackingRows(source, destRowIndex, destColumnIndex), destRowIndex, destColumnIndex, rows, columns);
    }

    /**
     * Copies a permutation of the destination rows in cycles, using a bounded buffer. A shift
     * with wraparound would otherwise save almost the whole rectangle before the first write.
     * Return false without writing if the general, ordered copy is needed.
     */
    private boolean copyRowPermutation(final A[] source, final int start, final int column, final int rows, final int columns) {
        int first = 0;
        while (first < rows && source[first] == a[start + first]) {
            first++;
        }

        if (first == rows) {
            if (column != 0) {
                for (int i = start; i < start + rows; i++) {
                    System.arraycopy(a[i], 0, a[i], column, columns);
                }
            }
            return true;
        }

        // The first moved row must appear later on both sides. Reject unrelated arrays
        // and contiguous upward moves without building an index.
        final A firstRow = source[first];
        if (length(firstRow) != columnCount) {
            return false;
        }
        final int pivot = lastIndexOfRow(a, firstRow, start + first + 1, start + rows);
        if (pivot < 0) {
            return false;
        }

        // A rotation consists of two contiguous runs. Validate both before writing, then
        // derive the next row from the shift, without a row index or a visited array.
        final int shift = pivot - start;
        final int split = rows - shift;
        if (first == 0 && source[split] == a[start] && canCopyRowRun(source, 0, pivot, start, split)
                && canCopyRowRun(source, split, start, start + split, shift)) {
            rotateRowCycles(a, start, column, rows, null, shift);
            return true;
        }
        if (lastIndexOfRow(source, a[start + first], first + 1, rows) < 0) {
            return false;
        }

        // A swap can be followed by unrelated full-width rows. Every permutation preserves
        // the sum of the row identity hashes, so a mismatch rules it out before we allocate
        // a second index and a cycle table. A match still requires the exact identity checks below.
        long balance = 0;
        int moved = 0;
        for (int i = first; i < rows; i++) {
            final A row = source[i];
            final A target = a[start + i];
            if (row != target) {
                if (length(row) != columnCount) {
                    return false; // Null and ragged rows always need the ordered copy.
                }
                if (rows > SMALL_ROW_IDENTITY_SCAN_LIMIT) {
                    balance += (long) System.identityHashCode(row) - System.identityHashCode(target);
                }
                moved++;
            }
        }
        return balance == 0 && copyMovedRows(source, start, column, rows, first, moved);
    }

    /**
     * Tries the permutation using the first changed position and moved-row count from the scan.
     *
     * @param source source rows, which can include this matrix's backing rows
     * @param start first destination row
     * @param column first destination column
     * @param rows number of rows to copy
     * @param first first source position that differed from its destination
     * @param moved number of positions that differed during the scan
     * @return {@code true} if the copy completed, or {@code false} with no writes if an ordered copy is needed
     */
    final boolean copyMovedRows(final A[] source, final int start, final int column, final int rows, final int first, final int moved) {
        // Only moved rows participate in cycles, even when a column offset also shifts
        // every fixed row. An index for all rows can exhaust the heap for a single swap.
        if (moved <= rows / 4) {
            final Object[] from = new Object[moved];
            final Object[] to = new Object[moved];
            int count = 0;
            for (int i = first; i < rows; i++) {
                final Object row = source[i];
                if (row != a[start + i]) {
                    if (count == moved) {
                        return false; // The caller replaced a row between passes.
                    }
                    from[count] = row;
                    to[count++] = a[start + i];
                }
            }
            if (count != moved || !copyRowCycles(from, to, 0, column, moved, moved)) {
                return false;
            }

            if (column != 0) {
                // The cycles may have overwritten the caller's outer source array. Walk
                // the saved destinations in order to shift only the remaining rows.
                final int columns = columnCount - column;
                int next = 0;
                for (int i = start; i < start + rows; i++) {
                    if (next < moved && a[i] == to[next]) {
                        next++;
                    } else {
                        System.arraycopy(a[i], 0, a[i], column, columns);
                    }
                }
            }
            return true;
        }

        return copyRowCycles(source, a, start, column, rows, moved);
    }

    private boolean copyRowCycles(final Object[] source, final Object[] target, final int start, final int column, final int rows, final int moved) {
        // Fixed rows already have a known position. Indexing them can more than double the
        // table size when a partial permutation falls just above the compact-copy threshold.
        final RowIdentityIndex positions = rows <= SMALL_ROW_IDENTITY_SCAN_LIMIT ? null : new RowIdentityIndex(source, moved);
        if (positions != null) {
            // The caller can replace rows between the count and this pass. Reject a stale
            // count before exceeding the index capacity or writing any destination row.
            int count = 0;
            for (int i = 0; i < rows; i++) {
                if (source[i] != target[start + i]) {
                    if (count == moved || positions.add(i) >= 0) {
                        return false;
                    }
                    count++;
                }
            }
            if (count != moved) {
                return false;
            }
        }

        // Read the entire mapping before writing. A covariant destination can itself be
        // the caller's outer array. A possible ArrayStoreException also requires row order.
        // Store indices plus one so a source modified during validation cannot produce a
        // partial mapping with two rows pointing to the same destination.
        final int[] origin = new int[rows];
        for (int i = 0; i < rows; i++) {
            final Object row = target[start + i];
            int destination = i;
            if (row != source[i]) {
                destination = positions == null ? lastIndexOfRow(source, row, 0, rows) : positions.indexOf(row);
            }
            if (destination < 0 || origin[destination] != 0
                    || (!elementType.isPrimitive() && !target[start + destination].getClass().isAssignableFrom(row.getClass()))) {
                return false;
            }
            origin[destination] = i + 1;
        }

        rotateRowCycles(target, start, column, rows, origin, 0);
        return true;
    }

    /** An explicit permutation uses one-based origins. A rotation needs only its positive shift. */
    private void rotateRowCycles(final Object[] target, final int start, final int column, final int rows, final int[] origin, final int shift) {
        // Adding shift modulo rows visits exactly one residue class modulo gcd(rows, shift).
        // Its smallest index starts the cycle. Other permutations mark visited rows in origin.
        final int starts = origin == null ? Numbers.gcd(rows, shift) : rows;
        final int split = rows - shift;
        // Allocate from the matrix type since different cycles may contain different row subtypes.
        final int columns = columnCount - column;
        final int chunkSize = Math.min(columns, MAX_ROW_COPY_CHUNK);
        final Object scratch = java.lang.reflect.Array.newInstance(elementType, chunkSize);
        for (int i = 0; i < starts; i++) {
            if (origin != null && origin[i] == 0) {
                continue;
            }

            if (origin != null && origin[i] == i + 1) {
                if (column != 0) {
                    System.arraycopy(target[start + i], 0, target[start + i], column, columns);
                }
                continue;
            }

            // A positive column offset shifts every row to the right. Rotate the rightmost
            // chunk first so no write can reach a chunk we still need to read. Keep the
            // cycle intact until its final chunk, then mark all its rows as visited.
            for (int end = columns; end > 0;) {
                final int count = Math.min(end, chunkSize);
                final int from = end - count;
                System.arraycopy(target[start + i], from, scratch, 0, count);

                int current = i;
                do {
                    final int next;
                    if (origin == null) {
                        // Compute (current + shift) % rows without overflowing int.
                        next = current < split ? current + shift : current - split;
                    } else {
                        next = origin[current] - 1;
                        if (from == 0) {
                            origin[current] = 0;
                        }
                    }
                    System.arraycopy(next == i ? scratch : target[start + next], next == i ? 0 : from, target[start + current], column + from, count);
                    current = next;
                } while (current != i);
                end = from;
            }
        }
    }

    /**
     * Copies the prepared rows in encounter order. Keep the row type visible to the JVM at
     * the arraycopy site, especially for short rows where the type check can dominate the copy.
     */
    abstract void copyRowsForward(A[] source, int destRowIndex, int destColumnIndex, int rows, int columns);

    /** A contiguous run of backing rows can be copied out of order only if no store can fail. */
    private boolean canCopyRowRun(final A[] source, final int offset, final int from, final int to, final int count) {
        for (int i = 0; i < count; i++) {
            final A row = a[from + i];
            if (source[offset + i] != row || (!elementType.isPrimitive() && !a[to + i].getClass().isAssignableFrom(row.getClass()))) {
                return false;
            }
        }
        return true;
    }

    /** Finds the last use of a physical row within a validated half-open range. */
    private static int lastIndexOfRow(final Object[] rows, final Object row, final int fromRowIndex, final int toRowIndex) {
        for (int i = toRowIndex - 1; i >= fromRowIndex; i--) {
            if (rows[i] == row) {
                return i;
            }
        }

        return -1;
    }

    /**
     * Prepares the source rows used by a bounded, top-to-bottom {@code copyFrom} operation.
     * Only a read after a potentially overlapping write needs a saved prefix. Repeated reads
     * after that write share one prefix. Rows outside the copied range are ignored.
     *
     * <p>The caller validates the destination indices before invoking this helper. When all aliases
     * are at their own destination positions, {@link System#arraycopy} handles any overlap within
     * a row. The outer source array can itself be a destination row in a reference matrix. In that
     * case the row references may still need a snapshot.</p>
     *
     * @param source source rows, possibly containing {@code null}; may itself be {@code null} only
     *        when this matrix has no rows
     * @param destRowIndex validated destination row index, inclusive
     * @param destColumnIndex validated destination column index, inclusive
     * @return the original source when no snapshot is needed, otherwise a new outer array holding
     *         only the source rows that will be copied, with at-risk reads replaced by saved prefixes
     * @throws IllegalArgumentException if source is {@code null} and this matrix has backing rows
     */
    final A[] snapshotRowsIfBackingRows(final A[] source, final int destRowIndex, final int destColumnIndex) throws IllegalArgumentException {
        if (a.length == 0) {
            return source;
        }

        N.checkArgNotNull(source, cs.source);
        final int copiedRows = Math.min(rowCount - destRowIndex, source.length);
        final int copiedColumns = columnCount - destColumnIndex;

        if (copiedRows <= 1 || copiedColumns == 0) {
            return source;
        }

        A[] snapshot = null;
        // Array covariance allows a T[][] to occupy a row of a Matrix<Object>. Writing that row
        // can change which arrays later iterations read, even when none of source[i] are aliases.
        if (source instanceof Object[][] && source.length == columnCount && destColumnIndex < copiedRows) {
            final int position = lastIndexOfRow(a, source, destRowIndex, destRowIndex + copiedRows - 1);

            if (position >= 0) {
                final int index = position - destRowIndex;
                final int count = Math.min(copiedColumns, length(source[index]));
                // The current row reference has already been read when its write starts.
                if (count > 0 && destColumnIndex + count > index + 1) {
                    snapshot = java.util.Arrays.copyOf(source, copiedRows);
                }
            }
        }

        // The source prefix [0, copiedColumns) is disjoint from every row write in this case.
        // The outer array above is different: its unread references can extend beyond that prefix.
        if (destColumnIndex >= copiedColumns) {
            return snapshot == null ? source : snapshot;
        }

        if (copiedRows > SMALL_ROW_IDENTITY_SCAN_LIMIT && destRowIndex + copiedRows < rowCount) {
            // A contiguous slice moved up never overwrites an unread physical row. Row arrays
            // compare by identity, so this shallow range comparison needs no identity table.
            final int start = lastIndexOfRow(a, source[0], destRowIndex + 1, Math.min(destRowIndex + copiedRows, rowCount - copiedRows + 1));
            if (start >= 0 && java.util.Arrays.equals(a, start, start + copiedRows, source, 0, copiedRows)) {
                return snapshot == null ? source : snapshot;
            }
        }

        if (destColumnIndex == 0 && source[0] == source[copiedRows - 1]) {
            // Repeating a single row cannot change that row when its copy starts at column zero.
            int i = 1;
            while (i < copiedRows && source[i] == source[0]) {
                i++;
            }
            if (i == copiedRows) {
                return snapshot == null ? source : snapshot;
            }
        }

        int firstWrite = -1;
        int candidates = 0;
        int lastCandidate = 0;

        for (int i = 0; i < copiedRows; i++) {
            final A row = source[i];
            if (writesRow(row, destRowIndex + i, destColumnIndex)) {
                if (firstWrite < 0) {
                    firstWrite = i;
                } else if (row != a[destRowIndex + i] && length(row) == columnCount) {
                    candidates++;
                    lastCandidate = i;
                }
            }
        }

        if (candidates == 0) {
            return snapshot == null ? source : snapshot;
        }

        return snapshotRowReads(source, destRowIndex, destColumnIndex, firstWrite, lastCandidate, candidates, snapshot);
    }

    /**
     * Saves the prefixes at risk between the first write and the last possible aliased read.
     *
     * @param source source rows for the ordered copy
     * @param destRowIndex first destination row
     * @param destColumnIndex first destination column
     * @param firstWrite first source position that could change a destination row
     * @param lastCandidate last source position that could read an overwritten row
     * @param candidates number of such positions after the first write, including repeated reads
     * @param outerSnapshot saved references if the source itself is a destination row, otherwise {@code null}
     * @return the source or a snapshot that protects unread values during a forward copy
     */
    final A[] snapshotRowReads(final A[] source, final int destRowIndex, final int destColumnIndex, final int firstWrite, final int lastCandidate,
            final int candidates, final A[] outerSnapshot) {
        final int copiedRows = Math.min(rowCount - destRowIndex, source.length);
        final int copiedColumns = columnCount - destColumnIndex;

        // A short source row can overwrite a live row, but cannot itself be one. Index only
        // possible reads, so even a long run of short writes before a late alias costs no space.
        // Reverse insertion leaves the last use of each source row in the identity table.
        final int scanStart = candidates == 1 ? lastCandidate : firstWrite + 1;
        final RowIdentityIndex reads = lastCandidate - scanStart < SMALL_ROW_IDENTITY_SCAN_LIMIT ? null : new RowIdentityIndex(source, candidates);
        boolean repeatedReads = reads == null && candidates > 1;

        if (reads != null) {
            int count = 0;
            for (int i = lastCandidate; i >= scanStart; i--) {
                final A row = source[i];
                if (row != a[destRowIndex + i] && length(row) == columnCount) {
                    if (++count > candidates) {
                        break;
                    }
                    if (reads.add(i) >= 0) {
                        repeatedReads = true;
                    }
                }
            }
            if (count != candidates) {
                // A changed source invalidates the read index. Recount once on a private
                // row table so the retry cannot outgrow its index, even if replacements continue.
                final A[] stable = outerSnapshot == null ? java.util.Arrays.copyOf(source, copiedRows) : outerSnapshot;
                return snapshotRowsIfBackingRows(stable, destRowIndex, destColumnIndex);
            }
        }

        A[] snapshot = outerSnapshot;
        for (int i = firstWrite; i < lastCandidate; i++) {
            final A row = source[i];
            final int destination = destRowIndex + i;
            if (!writesRow(row, destination, destColumnIndex)) {
                continue;
            }

            // The last read's slot doubles as the cache for its saved prefix. It still holds
            // the original reference until the first (and only) write to that physical row.
            if (snapshot != null && repeatedReads && row != a[destination] && length(row) == columnCount) {
                final int lastRead = reads == null ? lastIndexOfRow(source, row, scanStart, lastCandidate + 1) : reads.indexOf(row);
                if (lastRead > i) {
                    snapshot[i] = snapshot[lastRead];
                }
            }

            final A target = a[destination];
            final int lastRead = reads == null ? lastIndexOfRow(source, target, scanStart, lastCandidate + 1) : reads.indexOf(target);
            if (lastRead > i) {
                if (snapshot == null) {
                    snapshot = java.util.Arrays.copyOf(source, copiedRows);
                }
                snapshot[lastRead] = copyArrayPrefix(target, copiedColumns);
            }
        }

        return snapshot == null ? source : snapshot;
    }

    /** Empty inputs and aligned copies at column zero leave the destination unchanged. */
    private boolean writesRow(final A row, final int destination, final int destColumnIndex) {
        return (destColumnIndex != 0 || row != a[destination]) && length(row) > 0;
    }

    /**
     * Returns a new array of the same runtime type as {@code source} holding its first {@code length}
     * primitive values or element references. The supplied array is not modified.
     *
     * @param <R> the array type
     * @param source the non-{@code null} array to copy from
     * @param length the number of leading elements to copy; between zero and the length of {@code source}
     * @return an independent array of length {@code length} containing the leading elements of {@code source}
     * @throws NullPointerException if {@code source} is {@code null} or is not an array
     * @throws NegativeArraySizeException if {@code length} is negative
     * @throws IndexOutOfBoundsException if {@code length} exceeds the length of {@code source}
     */
    @SuppressWarnings("unchecked")
    private static <R> R copyArrayPrefix(final R source, final int length) throws NullPointerException, NegativeArraySizeException, IndexOutOfBoundsException {
        final Object copy = java.lang.reflect.Array.newInstance(source.getClass().getComponentType(), length);
        System.arraycopy(source, 0, copy, 0, length);
        return (R) copy;
    }

    /** Rows of at most this length are tiled by doubling in {@link #tileRow(Object, Object, int, int)}. */
    private static final int TILE_BY_DOUBLING_MAX_LENGTH = 63;

    /**
     * Writes {@code repeats} consecutive copies of the first {@code length} elements of {@code source}
     * into the start of {@code target}: the horizontal step of {@code repeatMatrix}.
     *
     * <p>A short row is tiled by repeatedly copying the already filled prefix of {@code target} onto
     * the space after it, so the number of copies grows with {@code log2(repeats)} instead of
     * {@code repeats}: repeating a {@code 1000 x 1} column 1000 times across is about 11x faster than
     * one copy per block. A longer row keeps one copy per block from {@code source}, which measured as
     * fast or faster once each block is a few cache lines long.</p>
     *
     * @param source the row to repeat; an array holding at least {@code length} elements
     * @param target an array of the same component type holding at least {@code length * repeats} elements
     * @param length the number of elements to repeat; must not be negative
     * @param repeats the number of copies to write; must be positive, with {@code length * repeats} not overflowing
     */
    static void tileRow(final Object source, final Object target, final int length, final int repeats) {
        if (length == 0) {
            return;
        }

        if (length <= TILE_BY_DOUBLING_MAX_LENGTH) {
            final int tiledLength = length * repeats;
            System.arraycopy(source, 0, target, 0, length);

            for (int filled = length; filled < tiledLength;) {
                final int copied = Math.min(filled, tiledLength - filled);
                System.arraycopy(target, 0, target, filled, copied);
                filled += copied;
            }
        } else {
            for (int k = 0; k < repeats; k++) {
                System.arraycopy(source, 0, target, k * length, length);
            }
        }
    }

    /**
     * Converts a non-negative element count to an {@code int} array length with overflow protection.
     * This utility method ensures that the element count fits within an {@code int} range before
     * converting it, guarding against overflow when materializing streams or arrays from large matrices.
     *
     * @param count the element count to convert (must be non-negative and at most {@code Integer.MAX_VALUE})
     * @return the count cast to an {@code int} array length
     * @throws IllegalStateException if {@code count} is negative or exceeds {@code Integer.MAX_VALUE}
     */
    static int toArrayLength(final long count) throws IllegalStateException {
        if (count < 0) {
            throw new IllegalStateException("Matrix stream element count cannot be negative: " + count);
        }

        if (count > Integer.MAX_VALUE) {
            throw new IllegalStateException("Matrix stream too large to convert to array: " + count + " elements");
        }

        return (int) count;
    }

    /** Checks the logical size before narrowing it to a flat array or list length. */
    final int flatArrayLength() {
        if (elementCount > Integer.MAX_VALUE) {
            throw new IllegalStateException("Matrix too large to flatten: " + rowCount + " x " + columnCount);
        }

        return (int) elementCount;
    }

    /**
     * Allocates a destination array of length {@code len} with the same runtime component type as
     * {@code prototype}, without copying existing elements of {@code prototype}.
     *
     * @param <A> the destination array element type
     * @param prototype the non-{@code null} prototype array whose component type is used
     * @param len the non-negative length of the newly allocated array
     * @return a newly allocated array of length {@code len} with the same runtime type as {@code prototype}
     */
    @SuppressWarnings("unchecked")
    static <A> A[] newDestinationArray(final A[] prototype, final int len) {
        return prototype.getClass() == Object[].class ? (A[]) new Object[len]
                : (A[]) java.lang.reflect.Array.newInstance(prototype.getClass().getComponentType(), len);
    }

    /**
     * Creates a lazy outer stream yielding {@code streamCount} empty inner streams without capturing any
     * matrix instance or backing row storage (used by {@code rowStreams} on {@code N x 0} matrices and
     * {@code columnStreams} on {@code 0 x N} matrices).
     *
     * @param <S> the inner stream type
     * @param streamCount the positive number of empty inner streams to emit
     * @param emptyStreamSupplier supplier returning an empty inner stream instance
     * @return a lazy stream of {@code streamCount} empty inner streams
     */
    static <S> Stream<S> emptyInnerStreams(final int streamCount, final Supplier<S> emptyStreamSupplier) {
        // Empty streams are single-use too, so each position must receive a fresh instance.
        return IndexedStreamIterator.stream(emptyStreamSupplier, 0, streamCount, (supplier, index) -> supplier.get());
    }

    /**
     * Computes the hash code of a {@code rowCount x 0} matrix matching {@code Arrays.deepHashCode}
     * without dereferencing every empty backing row.
     *
     * <p>Each empty row hashes to {@code 1}, so hashing {@code rowCount} empty rows applies the
     * affine recurrence {@code r -> 31 * r + 1} starting from {@code 1}, {@code rowCount} times.
     * Composing {@code f(x) = mul * x + add} by binary exponentiation in 32-bit wrap-around
     * arithmetic produces the exact same value in {@code O(log rowCount)} time.</p>
     *
     * @param rowCount the non-negative number of empty rows
     * @return the exact hash code matching {@code rowCount} iterations of {@code r = 31 * r + 1} from {@code 1}
     */
    static int emptyRowsHashCode(final int rowCount) {
        int result = 1;
        int mul = 31;
        int add = 1;
        int remaining = rowCount;

        // Binary exponentiation of the affine map f(x) = 31 * x + 1 in Z / 2^32 Z:
        // f^(2k)(x) = (mul * mul) * x + (mul * add + add).
        while (remaining > 0) {
            if ((remaining & 1) != 0) {
                result = mul * result + add;
            }

            remaining >>>= 1;

            if (remaining != 0) {
                add = mul * add + add;
                mul *= mul;
            }
        }

        return result;
    }

    /**
     * Rejects a negative row or column count.
     *
     * <p>This checks only the sign of each dimension; it does not validate that their product is
     * allocatable. Callers that need that (for example {@code flatten()}) check it themselves.</p>
     *
     * @param rowCount the row count; must be non-negative
     * @param columnCount the column count; must be non-negative
     * @throws IllegalArgumentException if {@code rowCount} or {@code columnCount} is negative
     */
    static void checkNonNegativeShape(final int rowCount, final int columnCount) throws IllegalArgumentException {
        if (rowCount < 0) {
            throw new IllegalArgumentException(formatMsg(MSG_NEGATIVE_DIMENSION, cs.rowCount, rowCount));
        }

        if (columnCount < 0) {
            throw new IllegalArgumentException(formatMsg(MSG_NEGATIVE_DIMENSION, cs.columnCount, columnCount));
        }
    }

    /** Validates both dimensions before allocating any part of a repeated matrix. */
    final void checkRepeatShape(final int rowRepeats, final int columnRepeats) {
        if (rowRepeats <= 0 || columnRepeats <= 0) {
            throw new IllegalArgumentException(formatMsg(MSG_REPEATS_NOT_POSITIVE, rowRepeats, columnRepeats));
        }

        if ((long) rowCount * rowRepeats > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Result row count overflow: " + rowCount + " * " + rowRepeats + " exceeds Integer.MAX_VALUE");
        }

        if ((long) columnCount * columnRepeats > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Result column count overflow: " + columnCount + " * " + columnRepeats + " exceeds Integer.MAX_VALUE");
        }
    }

    /** Checks all four arguments before adding them to the dimensions in long arithmetic. */
    final void checkPadding(final int padTop, final int padBottom, final int padLeft, final int padRight) {
        if (padTop < 0) {
            throw new IllegalArgumentException(formatMsg(MSG_NEGATIVE_DIMENSION, cs.padTop, padTop));
        }

        if (padBottom < 0) {
            throw new IllegalArgumentException(formatMsg(MSG_NEGATIVE_DIMENSION, cs.padBottom, padBottom));
        }

        if (padLeft < 0) {
            throw new IllegalArgumentException(formatMsg(MSG_NEGATIVE_DIMENSION, cs.padLeft, padLeft));
        }

        if (padRight < 0) {
            throw new IllegalArgumentException(formatMsg(MSG_NEGATIVE_DIMENSION, cs.padRight, padRight));
        }

        if ((long) padTop + rowCount + padBottom > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Result row count overflow: " + padTop + " + " + rowCount + " + " + padBottom + " exceeds Integer.MAX_VALUE");
        }

        if ((long) padLeft + columnCount + padRight > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "Result column count overflow: " + padLeft + " + " + columnCount + " + " + padRight + " exceeds Integer.MAX_VALUE");
        }
    }

    /** Rejects invalid resize or reshape dimensions before any allocation. */
    static void checkNewShape(final int newRowCount, final int newColumnCount) {
        if (newRowCount < 0) {
            throw new IllegalArgumentException(formatMsg(MSG_NEGATIVE_DIMENSION, cs.newRowCount, newRowCount));
        }

        if (newColumnCount < 0) {
            throw new IllegalArgumentException(formatMsg(MSG_NEGATIVE_DIMENSION, cs.newColumnCount, newColumnCount));
        }
    }

    /**
     * Checks that a padded reshape can hold all source cells. For a nonempty source
     * both new dimensions are then positive and the required rows fit in an int.
     */
    final void checkReshapeAndPadShape(final int newRowCount, final int newColumnCount) {
        checkNewShape(newRowCount, newColumnCount);
        final long newElementCount = (long) newRowCount * newColumnCount;
        if (newElementCount < elementCount) {
            throw new IllegalArgumentException(
                    formatMsg("New shape [{}x{}={}] is too small to hold all {} elements", newRowCount, newColumnCount, newElementCount, elementCount));
        }
    }

    /** Format dimension diagnostics only on failure to avoid boxing on the normal path. */
    final void checkSameShape(final AbstractMatrix<?, ?, ?, ?, ?> other, final String operation) {
        checkSameShape(other, cs.other, operation);
    }

    final void checkZipShape(final AbstractMatrix<?, ?, ?, ?, ?> other) {
        checkSameShape(other, cs.other, "zip");
    }

    /** Validate each operand in call order so an invalid second operand takes precedence over a missing third one. */
    final void checkZipShape(final AbstractMatrix<?, ?, ?, ?, ?> other, final AbstractMatrix<?, ?, ?, ?, ?> third) {
        checkZipShape(other);
        checkSameShape(third, cs.third, "zip");
    }

    private void checkSameShape(final AbstractMatrix<?, ?, ?, ?, ?> operand, final String name, final String operation) {
        N.checkArgNotNull(operand, name);
        if (rowCount != operand.rowCount || columnCount != operand.columnCount) {
            throw new IllegalArgumentException(formatMsg("Cannot {} matrices with different shapes: this is {}x{} but {} is {}x{}", operation, rowCount,
                    columnCount, name, operand.rowCount, operand.columnCount));
        }
    }

    /**
     * Validates the inner dimensions before any empty-result shortcut. When the inner
     * dimension is zero, every dot product is zero even if the result has a nonempty shape.
     *
     * @param other the right operand
     * @return the column count of the result
     * @throws IllegalArgumentException if the operand is null or the inner dimensions differ
     */
    final int checkProductShape(final AbstractMatrix<?, ?, ?, ?, ?> other) {
        N.checkArgNotNull(other, cs.other);
        if (columnCount != other.rowCount) {
            throw new IllegalArgumentException(
                    formatMsg("Matrix dimensions incompatible for multiplication: this is {}x{}, other is {}x{} (this.columnCount must equal other.rowCount)",
                            rowCount, columnCount, other.rowCount, other.columnCount));
        }
        return other.columnCount;
    }

    /**
     * Validates vertical-stack dimensions before result-type inference or allocation.
     *
     * @param other the second matrix
     * @return the merged row count
     * @throws IllegalArgumentException if the other matrix is null, column counts differ or the merged row count exceeds {@code Integer.MAX_VALUE}
     */
    final int checkVerticalStackShape(final AbstractMatrix<?, ?, ?, ?, ?> other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        if (columnCount != other.columnCount) {
            throw new IllegalArgumentException(formatMsg(MSG_VSTACK_COLUMN_MISMATCH, columnCount, other.columnCount));
        }

        final long mergedRowCount = (long) rowCount + other.rowCount;
        if (mergedRowCount > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    formatMsg("Merged row count overflow: {} + {} = {} exceeds Integer.MAX_VALUE", rowCount, other.rowCount, mergedRowCount));
        }

        return (int) mergedRowCount;
    }

    /**
     * Validates horizontal-stack dimensions before result-type inference or allocation.
     *
     * @param other the second matrix
     * @return the merged column count
     * @throws IllegalArgumentException if the other matrix is null, row counts differ or the merged column count exceeds {@code Integer.MAX_VALUE}
     */
    final int checkHorizontalStackShape(final AbstractMatrix<?, ?, ?, ?, ?> other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        if (rowCount != other.rowCount) {
            throw new IllegalArgumentException(formatMsg(MSG_HSTACK_ROW_MISMATCH, rowCount, other.rowCount));
        }

        final long mergedColumnCount = (long) columnCount + other.columnCount;
        if (mergedColumnCount > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    formatMsg("Merged column count overflow: {} + {} = {} exceeds Integer.MAX_VALUE", columnCount, other.columnCount, mergedColumnCount));
        }

        return (int) mergedColumnCount;
    }

    /**
     * Formats matrix error message templates that use {@code "{}"} placeholders.
     * Each {@code "{}"} occurrence is replaced by the next argument's {@code String} representation,
     * processing arguments in order until either runs out.
     *
     * @param template the message template containing {@code "{}"} placeholders
     * @param args the arguments to substitute into the placeholders
     * @return the formatted message string; the {@code template} is returned unchanged if it is
     *         {@code null}, or if {@code args} is {@code null} or empty. Surplus placeholders that
     *         have no corresponding argument are left in the result as-is, and surplus arguments
     *         beyond the placeholder count are ignored.
     * @throws RuntimeException if an argument's {@code toString()} method throws while replacing a placeholder
     */
    static String formatMsg(final String template, final Object... args) throws RuntimeException {
        if (template == null || args == null || args.length == 0) {
            return template;
        }

        int placeholderIndex = template.indexOf("{}");

        if (placeholderIndex < 0) {
            return template;
        }

        final int maxSubstitutions = Math.min(args.length, template.length() >>> 1);
        final int initialCapacity = (int) Math.min(Integer.MAX_VALUE, template.length() + maxSubstitutions * 8L);
        final StringBuilder sb = new StringBuilder(initialCapacity);
        int fromIndex = 0;
        int argIndex = 0;

        do {
            sb.append(template, fromIndex, placeholderIndex);
            sb.append(args[argIndex++]);
            fromIndex = placeholderIndex + 2;
        } while (argIndex < args.length && (placeholderIndex = template.indexOf("{}", fromIndex)) >= 0);

        sb.append(template, fromIndex, template.length());

        return sb.toString();
    }

    /**
     * Returns the element type of this matrix.
     * For primitive matrices, this returns the corresponding primitive class (e.g., {@code int.class} for {@link IntMatrix}).
     * For object matrices, this returns the normalized backing row component type (primitive scalar tokens
     * passed to typed factories are normalized to their wrapper classes); it may be a supertype of individual stored values.
     *
     * <p>This method is useful for reflection-based operations and type checking at runtime.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix intMatrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * intMatrix.elementType();                                  // returns int.class
     *
     * DoubleMatrix dblMatrix = DoubleMatrix.wrap(new double[][] {{1.0}});
     * dblMatrix.elementType();                                  // returns double.class
     *
     * Matrix<String> strMatrix = Matrix.wrap(String.class, new String[][] {{"a", "b"}, {"c", "d"}});
     * strMatrix.elementType();                                  // returns String.class
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.elementType();                                      // returns int.class (independent of size)
     * }</pre>
     *
     * @return the {@link Class} object representing the element type of this matrix
     */
    public Class<?> elementType() {
        return elementType;
    }

    /**
     * Returns a shallow snapshot of this matrix's rows. Reassigning or reordering entries in the
     * returned outer array does not affect this matrix; mutating an element in one of its row arrays does.
     *
     * <p><b>&#9888;&#65039; Live element storage:</b> rows are intentionally not copied, so element
     * mutations are reflected in this matrix.
     * If you need an independent matrix instance, use {@link #copy()}.
     * If you only need the data as a flat list in row-major order, use {@link #flatten()}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * int[][] array = matrix.unsafeBackingArray();
     * int rowArrayCount = array.length;                         // 2 (one entry per row)
     * array[0][0] = 10;                                         // WILL modify the matrix
     * matrix.get(0, 0);                                         // returns 10 (mutation visible through the matrix)
     * array[0] = new int[] {99, 99};                             // does NOT replace matrix row 0
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * int emptyRowArrayCount = empty.unsafeBackingArray().length;   // 0 (zero-row matrix yields zero-length array)
     *
     * IntMatrix rowsNoCols = IntMatrix.wrap(new int[3][0]);
     * int zeroColumnRowCount = rowsNoCols.unsafeBackingArray().length; // 3 (3 x 0 matrix keeps 3 empty rows)
     * }</pre>
     *
     * @return a new outer array containing the live backing rows; its length equals {@code rowCount}
     *         (so a {@code 0}-row matrix yields a zero-length array, but a {@code rowCount × 0} matrix
     *         yields a {@code rowCount}-length array of zero-length rows)
     */
    public A[] unsafeBackingArray() {
        return a.clone();
    }

    /**
     * Returns the specified row as a direct view backed by internal storage.
     * Changes to the returned array will modify this matrix.
     * The view refers to the row array, not permanently to its index: after
     * {@link #flipVerticallyInPlace()}, the same array occupies the reflected row index.
     *
     * <p><b>&#9888;&#65039; Unsafe API boundary:</b> the returned row is a mutable alias to internal storage. Prefer
     * {@link #rowCopy(int)} unless you intentionally need to mutate the matrix through the row view.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * int[] row0 = matrix.rowView(0);                          // returns [1, 2, 3] (live reference)
     * row0[0] = 99;                                            // also changes matrix element at (0, 0)
     * matrix.get(0, 0);                                        // returns 99 (mutation visible through the matrix)
     * int[] row1 = matrix.rowView(1);                          // returns [4, 5, 6]
     *
     * matrix.rowView(-1);                                      // throws IndexOutOfBoundsException (negative index)
     * matrix.rowView(2);                                       // throws IndexOutOfBoundsException (index >= rowCount)
     * }</pre>
     *
     * @param rowIndex the index of the row to retrieve (0-based)
     * @return the specified row array (direct reference to internal storage)
     * @throws IndexOutOfBoundsException if {@code rowIndex} is negative or {@code >= rowCount()}
     */
    public abstract A rowView(int rowIndex) throws IndexOutOfBoundsException;

    /**
     * Returns a defensive copy of the specified row.
     * Changes to the returned array do not affect this matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * int[] rowCopy = matrix.rowCopy(0);                       // returns [1, 2, 3] (independent copy)
     * rowCopy[0] = 99;                                         // does NOT affect the original matrix
     * matrix.get(0, 0);                                        // returns 1 (original unchanged)
     * int[] last = matrix.rowCopy(1);                          // returns [4, 5, 6]
     *
     * matrix.rowCopy(-1);                                      // throws IndexOutOfBoundsException (negative index)
     * matrix.rowCopy(2);                                       // throws IndexOutOfBoundsException (index >= rowCount)
     * }</pre>
     *
     * @param rowIndex the index of the row to retrieve (0-based)
     * @return a new array containing the values from the specified row
     * @throws IndexOutOfBoundsException if {@code rowIndex} is negative or {@code >= rowCount()}
     */
    public abstract A rowCopy(int rowIndex) throws IndexOutOfBoundsException;

    /**
     * Returns a defensive copy of the specified column.
     * Changes to the returned array do not affect this matrix.
     *
     * <p><b>Note on the rowView/columnView asymmetry:</b> this class exposes
     * {@link #rowView(int)} but no {@code columnView(int)} counterpart. Matrices store
     * elements as one array per row, so a row is exactly one backing array and can be
     * aliased directly. A column is interleaved across rows
     * and cannot be returned as a live, single-array view without either copying or
     * synthesizing a wrapper. {@code columnCopy} is the supported accessor; for
     * element-by-element iteration over a column use {@link #columnMajorStream(int, int) columnMajorStream(columnIndex, columnIndex + 1)}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * int[] colCopy = matrix.columnCopy(1);                    // returns [2, 5] (independent copy)
     * colCopy[0] = 99;                                         // does NOT affect the original matrix
     * matrix.get(0, 1);                                        // returns 2 (original unchanged)
     * int[] col0 = matrix.columnCopy(0);                       // returns [1, 4]
     *
     * matrix.columnCopy(-1);                                   // throws IndexOutOfBoundsException (negative index)
     * matrix.columnCopy(3);                                    // throws IndexOutOfBoundsException (index >= columnCount)
     * }</pre>
     *
     * @param columnIndex the index of the column to retrieve (0-based)
     * @return a new array containing the values from the specified column
     * @throws IndexOutOfBoundsException if {@code columnIndex} is negative or {@code >= columnCount()}
     */
    public abstract A columnCopy(int columnIndex) throws IndexOutOfBoundsException;

    /**
     * Returns the number of rows in this matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.rowCount();                                       // returns 2
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{7, 8, 9}});
     * single.rowCount();                                       // returns 1
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.rowCount();                                        // returns 0
     *
     * IntMatrix rowsNoCols = IntMatrix.wrap(new int[3][0]);
     * rowsNoCols.rowCount();                                   // returns 3 (rows can exist with zero columns)
     * }</pre>
     *
     * @return the number of rows
     */
    public int rowCount() {
        return rowCount;
    }

    /**
     * Returns the number of columns in this matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.columnCount();                                    // returns 3
     *
     * IntMatrix tall = IntMatrix.wrap(new int[][] {{1}, {2}, {3}});
     * tall.columnCount();                                      // returns 1
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.columnCount();                                     // returns 0
     *
     * IntMatrix rowsNoCols = IntMatrix.wrap(new int[3][0]);
     * rowsNoCols.columnCount();                                // returns 0 (3 x 0 matrix)
     * }</pre>
     *
     * @return the number of columns
     */
    public int columnCount() {
        return columnCount;
    }

    /**
     * Returns the total number of elements in this matrix (rows × columns).
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.elementCount();                                   // returns 6
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{42}});
     * single.elementCount();                                   // returns 1
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.elementCount();                                    // returns 0
     *
     * IntMatrix rowsNoCols = IntMatrix.wrap(new int[3][0]);
     * rowsNoCols.elementCount();                               // returns 0 (3 rows x 0 columns)
     * }</pre>
     *
     * @return the total number of elements
     */
    public long elementCount() {
        return elementCount;
    }

    /**
     * Returns {@code true} if this matrix is empty (contains no elements).
     * A matrix is considered empty if either the number of rows or columns is zero,
     * resulting in a total count of zero elements.
     *
     * <p>Note: An empty matrix has zero elements. This includes shapes such as {@code 0 × 0},
     * {@code rowCount × 0}, and {@code 0 × columnCount}, so an empty matrix does not necessarily have zero rows.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.isEmpty();                                         // returns true (0 x 0)
     *
     * IntMatrix rowsNoCols = IntMatrix.wrap(new int[3][0]);
     * rowsNoCols.isEmpty();                                    // returns true (3 x 0 still has 0 elements)
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{1}});
     * single.isEmpty();                                        // returns false (1 x 1)
     *
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.isEmpty();                                        // returns false (2 x 2)
     * }</pre>
     *
     * @return {@code true} if the matrix has no elements ({@code elementCount == 0}), {@code false} otherwise
     */
    public boolean isEmpty() {
        return elementCount == 0;
    }

    /**
     * Returns a structural copy of this matrix.
     * The returned matrix has its own row arrays, so replacing elements or mutating primitive
     * cells through one matrix does not modify the other's storage. A primitive {@code 0 x 0}
     * matrix has no cells to copy, so its copy is its type's shared empty instance.
     *
     * <p>For object matrices, element references are copied, not the referenced objects
     * themselves; mutating a shared mutable element can still be observed through both matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix original = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix copy = original.copy();
     * copy.equals(original);                                   // returns true (same shape and values)
     * copy.set(0, 0, 10);                                      // original matrix remains unchanged
     * copy.get(0, 0);                                          // returns 10
     * original.get(0, 0);                                      // returns 1 (independent storage)
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.copy().isEmpty();                                  // returns true (empty copy stays empty)
     * }</pre>
     *
     * @return a copy of this matrix with the same dimensions and values
     */
    public abstract M copy();

    /**
     * Returns a copy of a row range from this matrix.
     * The returned matrix contains only the specified rows (with all columns) and has its own row arrays.
     * For object matrices, element references are copied, not the referenced objects themselves.
     * A primitive {@code 0 x 0} result is canonicalized to its type's shared empty instance.
     *
     * <p>This is equivalent to calling {@code copyRegion(fromRowIndex, toRowIndex, 0, columnCount)}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}, {5, 6}});
     * IntMatrix sub = matrix.copyRows(0, 2);                       // returns {{1, 2}, {3, 4}}
     * sub.rowCount();                                          // returns 2
     *
     * IntMatrix lastRow = matrix.copyRows(2, 3);                   // returns {{5, 6}}
     *
     * IntMatrix none = matrix.copyRows(1, 1);                      // returns an empty 0 x 2 matrix
     * none.rowCount();                                         // returns 0
     * none.columnCount();                                      // returns 2 (the column count is preserved)
     *
     * matrix.copyRows(0, 4);                                       // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * matrix.copyRows(2, 1);                                       // throws IndexOutOfBoundsException (fromRowIndex > toRowIndex)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @return a new matrix containing the specified rows with dimensions
     *         {@code (toRowIndex - fromRowIndex) × columnCount}; when the row range is empty
     *         ({@code fromRowIndex == toRowIndex}) the result is a {@code 0 x columnCount} matrix,
     *         so the column count is preserved
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     * @see #copyColumns(int, int)
     * @see #copyRegion(int, int, int, int)
     */
    public abstract M copyRows(int fromRowIndex, int toRowIndex) throws IndexOutOfBoundsException;

    /**
     * Returns a copy of a column range from this matrix.
     * The returned matrix contains all rows and only the specified columns, with independent row arrays.
     * For object matrices, element references are copied, not the referenced objects themselves.
     * A primitive {@code 0 x 0} result is canonicalized to its type's shared empty instance.
     *
     * <p>This is equivalent to calling {@code copyRegion(0, rowCount, fromColumnIndex, toColumnIndex)}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * IntMatrix sub = matrix.copyColumns(1, 3);                // returns {{2, 3}, {5, 6}}
     * sub.rowCount();                                         // returns 2
     * sub.columnCount();                                      // returns 2
     *
     * IntMatrix lastColumn = matrix.copyColumns(2, 3);        // returns {{3}, {6}}
     *
     * IntMatrix noColumns = matrix.copyColumns(1, 1);         // returns a 2 x 0 matrix
     * noColumns.rowCount();                                   // returns 2
     * noColumns.columnCount();                                // returns 0
     *
     * matrix.copyColumns(0, 4);                               // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * matrix.copyColumns(2, 1);                               // throws IndexOutOfBoundsException (fromColumnIndex > toColumnIndex)
     * }</pre>
     *
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a new matrix containing the specified columns with dimensions
     *         {@code rowCount × (toColumnIndex - fromColumnIndex)}; an empty column range preserves
     *         the row count and yields a {@code rowCount x 0} matrix
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
     * @see #copyRows(int, int)
     * @see #copyRegion(int, int, int, int)
     */
    public M copyColumns(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        return copyRegion(0, rowCount, fromColumnIndex, toColumnIndex);
    }

    /**
     * Returns a copy of a rectangular region from this matrix.
     * The returned matrix contains only the specified rows and columns and has its own row arrays.
     * For object matrices, element references are copied, not the referenced objects themselves.
     * A primitive {@code 0 x 0} result is canonicalized to its type's shared empty instance.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * IntMatrix sub = matrix.copyRegion(0, 2, 1, 3);                 // returns {{2, 3}, {5, 6}} (rows 0-1, cols 1-2)
     * IntMatrix center = matrix.copyRegion(1, 2, 1, 2);              // returns {{5}} (just the center element)
     *
     * IntMatrix emptyCols = matrix.copyRegion(0, 2, 1, 1);           // returns a 2 x 0 matrix (empty column range)
     * emptyCols.rowCount();                                    // returns 2
     * emptyCols.columnCount();                                 // returns 0
     *
     * matrix.copyRegion(0, 2, 0, 4);                                 // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * matrix.copyRegion(2, 0, 0, 2);                                 // throws IndexOutOfBoundsException (fromRowIndex > toRowIndex)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a new matrix containing the specified region with dimensions
     *         {@code (toRowIndex - fromRowIndex) × (toColumnIndex - fromColumnIndex)}, including exact
     *         zero-row or zero-column dimensions for degenerate regions
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         {@code fromRowIndex > toRowIndex}, {@code fromColumnIndex < 0},
     *         {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     * @see #copyRows(int, int)
     * @see #copyColumns(int, int)
     */
    public abstract M copyRegion(int fromRowIndex, int toRowIndex, int fromColumnIndex, int toColumnIndex) throws IndexOutOfBoundsException;

    /**
     * Returns a new matrix that is this matrix rotated 90 degrees clockwise.
     * The resulting matrix has dimensions swapped (rows become columns), with the first
     * row of the result being the first column of the original matrix read from bottom to top.
     * The original matrix is not modified. A primitive {@code 0 x 0} result is canonicalized
     * to its type's shared empty instance.
     *
     * <p>Rotation formula: element at position {@code (i, j)} in the original matrix
     * moves to position {@code (j, rowCount - 1 - i)} in the rotated matrix.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix original = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * IntMatrix rotated = original.rotate90();                 // returns {{4, 1}, {5, 2}, {6, 3}}
     * rotated.rowCount();                                      // returns 3 (2 x 3 becomes 3 x 2)
     * rotated.columnCount();                                   // returns 2
     * rotated.get(0, 0);                                       // returns 4
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{42}});
     * single.rotate90().get(0, 0);                             // returns 42 (1 x 1 unchanged)
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.rotate90().isEmpty();                              // returns true (empty rotates to empty)
     * }</pre>
     *
     * @return a new matrix that is this matrix rotated 90 degrees clockwise, with dimensions
     *         {@code columnCount × rowCount}, including degenerate {@code 0 x N} and {@code N x 0} shapes
     */
    public abstract M rotate90();

    /**
     * Returns a new matrix that is this matrix rotated 180 degrees.
     * This is equivalent to flipping both horizontally and vertically, reversing the
     * order of all elements. The resulting matrix has the same dimensions as the original.
     * The original matrix is not modified. A primitive {@code 0 x 0} result is canonicalized
     * to its type's shared empty instance.
     *
     * <p>Rotation formula: element at position {@code (i, j)} in the original matrix
     * moves to position {@code (rowCount - 1 - i, columnCount - 1 - j)} in the rotated matrix.</p>
     *
     * <p>This operation is equivalent to calling {@code rotate90().rotate90()}, including for degenerate shapes.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix original = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * IntMatrix rotated = original.rotate180();                // returns {{6, 5, 4}, {3, 2, 1}}
     * rotated.rowCount();                                      // returns 2 (dimensions unchanged)
     * rotated.get(0, 0);                                       // returns 6
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{42}});
     * single.rotate180().get(0, 0);                            // returns 42 (1 x 1 unchanged)
     *
     * IntMatrix rowsNoCols = IntMatrix.wrap(new int[3][0]);
     * rowsNoCols.rotate180().rowCount();                       // returns 3 (3 x 0 shape preserved)
     * }</pre>
     *
     * @return a new matrix that is this matrix rotated 180 degrees, with the same dimensions ({@code rowCount × columnCount})
     */
    public abstract M rotate180();

    /**
     * Returns a new matrix that is this matrix rotated 270 degrees clockwise (or equivalently, 90 degrees counter-clockwise).
     * The resulting matrix has dimensions swapped (rows become columns), with the first
     * column of the result being the first row of the original matrix in reverse order.
     * The original matrix is not modified. A primitive {@code 0 x 0} result is canonicalized
     * to its type's shared empty instance.
     *
     * <p>Rotation formula: element at position {@code (i, j)} in the original matrix
     * moves to position {@code (columnCount - 1 - j, i)} in the rotated matrix.</p>
     *
     * <p>This operation is equivalent to calling {@code rotate90().rotate90().rotate90()}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix original = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * IntMatrix rotated = original.rotate270();                // returns {{3, 6}, {2, 5}, {1, 4}}
     * rotated.rowCount();                                      // returns 3 (2 x 3 becomes 3 x 2)
     * rotated.columnCount();                                   // returns 2
     * rotated.get(0, 0);                                       // returns 3
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{42}});
     * single.rotate270().get(0, 0);                            // returns 42 (1 x 1 unchanged)
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.rotate270().isEmpty();                             // returns true (empty rotates to empty)
     * }</pre>
     *
     * @return a new matrix that is this matrix rotated 270 degrees clockwise, with dimensions
     *         {@code columnCount × rowCount}, including degenerate {@code 0 x N} and {@code N x 0} shapes
     */
    public abstract M rotate270();

    /**
     * Returns a transpose with independent cell storage. Each element at {@code (i, j)}
     * appears at {@code (j, i)} in the result. This also swaps the dimensions of empty
     * matrices, so the transpose of a {@code 0 x 3} matrix has three empty rows.
     * A primitive {@code 0 x 0} result uses its type's shared empty instance.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix original = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * IntMatrix transposed = original.transpose();            // returns {{1, 4}, {2, 5}, {3, 6}}
     * transposed.rowCount();                                  // returns 3 (2 x 3 becomes 3 x 2)
     * transposed.columnCount();                               // returns 2
     * transposed.get(2, 1);                                   // returns 6
     *
     * IntMatrix square = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * square.transpose().get(0, 1);                          // returns 3
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.transpose().isEmpty();                           // returns true (empty transposes to empty)
     * }</pre>
     *
     * @return a new matrix that is the transpose of this matrix, with dimensions {@code columnCount × rowCount},
     *         including degenerate {@code 0 x N} and {@code N x 0} shapes
     */
    public abstract M transpose();

    /**
     * Returns {@code true} if this matrix has the same shape (dimensions) as the specified matrix.
     * Two matrices have the same shape if they have the same number of rows and columns.
     * The element values are not compared, only the dimensions.
     *
     * <p>This method is useful for validating matrix compatibility before operations
     * that require same-shaped matrices (e.g., element-wise addition or subtraction).</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix m1 = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix m2 = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});
     * m1.isSameShape(m2);                                      // returns true (both 2 x 2, values ignored)
     *
     * IntMatrix m3 = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * m1.isSameShape(m3);                                      // returns false (2 x 2 vs 2 x 3)
     *
     * IntMatrix e1 = IntMatrix.wrap(new int[0][0]);
     * IntMatrix e2 = IntMatrix.wrap(new int[0][0]);
     * e1.isSameShape(e2);                                      // returns true (both 0 x 0)
     *
     * m1.isSameShape((IntMatrix) null);                       // throws IllegalArgumentException (null argument)
     * }</pre>
     *
     * @param other the matrix to compare with
     * @return {@code true} if both matrices have the same dimensions, {@code false} otherwise
     * @throws IllegalArgumentException if {@code other} is {@code null}
     */
    public boolean isSameShape(final AbstractMatrix<?, ?, ?, ?, ?> other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        return rowCount == other.rowCount && columnCount == other.columnCount;
    }

    /**
     * Returns a new matrix with the same elements rearranged into the specified dimensions.
     * Elements are read and written in row-major order. The requested shape must contain
     * exactly the same number of cells as this matrix:
     * {@code (long) newRowCount * newColumnCount == elementCount()}.
     * The original matrix is not modified. A primitive {@code 0 x 0} result is canonicalized to its
     * type's shared empty instance.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * IntMatrix reshaped = matrix.reshape(3, 2);              // returns {{1, 2}, {3, 4}, {5, 6}}
     * reshaped.get(2, 1);                                     // returns 6
     *
     * matrix.reshape(-1, 6);                                 // throws IllegalArgumentException (negative dimension)
     * matrix.reshape(2, 4);                                  // throws IllegalArgumentException (8 cells != 6 elements)
     * matrix.reshape(1, 4);                                  // throws IllegalArgumentException (4 cells != 6 elements)
     * }</pre>
     *
     * @param newRowCount the number of rows in the reshaped matrix; must be non-negative
     * @param newColumnCount the number of columns in the reshaped matrix; must be non-negative
     * @return a new matrix with the specified dimensions ({@code newRowCount × newColumnCount})
     * @throws IllegalArgumentException if either dimension is negative or if
     *         {@code (long) newRowCount * newColumnCount} is not exactly equal to {@code elementCount()}
     * @see #reshapeAndPad(int, int)
     * @see #reshapeAndPadToColumnCount(int)
     */
    public M reshape(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        checkNewShape(newRowCount, newColumnCount);
        final long newElementCount = (long) newRowCount * newColumnCount;
        if (newElementCount != elementCount) {
            throw new IllegalArgumentException(formatMsg("New shape [{}x{}={}] must contain exactly the existing {} elements", newRowCount, newColumnCount,
                    newElementCount, elementCount));
        }

        return reshapeAndPad(newRowCount, newColumnCount);
    }

    /**
     * Returns a new matrix with the elements of this matrix rearranged into the specified dimensions,
     * padding any additional cells with the element type's default value.
     * Elements are taken in row-major order from the original matrix and placed into the new shape.
     * The new shape must have at least as many cells as this matrix:
     * {@code (long) newRowCount * newColumnCount >= elementCount()}.
     * Additional cells are filled with {@code 0} for numeric types, {@code false} for boolean,
     * {@code '\0'} for char, or {@code null} for object matrices. The original matrix is not modified.
     * A primitive {@code 0 x 0} result is canonicalized to its type's shared empty instance.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * IntMatrix sameSize = matrix.reshapeAndPad(3, 2);        // returns {{1, 2}, {3, 4}, {5, 6}}
     * IntMatrix padded = matrix.reshapeAndPad(2, 4);          // returns {{1, 2, 3, 4}, {5, 6, 0, 0}}
     * padded.get(1, 3);                                       // returns 0
     *
     * matrix.reshapeAndPad(-1, 6);                            // throws IllegalArgumentException (negative dimension)
     * matrix.reshapeAndPad(1, 4);                             // throws IllegalArgumentException (4 cells cannot hold 6 elements)
     * }</pre>
     *
     * @param newRowCount the number of rows in the reshaped matrix; must be non-negative
     * @param newColumnCount the number of columns in the reshaped matrix; must be non-negative
     * @return a new matrix with the specified dimensions, padded with default values when necessary
     * @throws IllegalArgumentException if either dimension is negative or if the requested shape is too small
     *         to contain all existing elements
     * @see #reshape(int, int)
     * @see #reshapeAndPadToColumnCount(int)
     */
    public abstract M reshapeAndPad(int newRowCount, int newColumnCount) throws IllegalArgumentException;

    /**
     * Returns a new matrix with the elements of this matrix rearranged into the specified number of columns.
     * The number of rows is automatically calculated based on the total element count.
     * Elements are taken in row-major order from the original matrix and placed into the
     * new shape. If the total element count is not evenly divisible by the new column count,
     * the last row will be padded with default values ({@code 0} for numeric types, {@code false} for boolean,
     * {@code '\0'} for char, {@code null} for objects).
     * The original matrix is not modified.
     *
     * <p>The new row count is {@code Math.ceilDiv(elementCount(), newColumnCount)}.
     * Every empty input yields zero rows and the requested width.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * IntMatrix reshaped = matrix.reshapeAndPadToColumnCount(2);                  // returns {{1, 2}, {3, 4}, {5, 6}}
     * reshaped.rowCount();                                                  // returns 3 (ceil(6 / 2))
     *
     * IntMatrix padded = matrix.reshapeAndPadToColumnCount(4);                    // returns {{1, 2, 3, 4}, {5, 6, 0, 0}}
     * padded.get(1, 3);                                                     // returns 0 (trailing cell padded)
     *
     * matrix.reshapeAndPadToColumnCount(0);                                       // throws IllegalArgumentException (newColumnCount <= 0)
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.reshapeAndPadToColumnCount(2);                                  // returns a 0 x 2 matrix
     * }</pre>
     *
     * @param newColumnCount the number of columns in the reshaped matrix (must be positive)
     * @return a new matrix with the specified number of columns
     * @throws IllegalArgumentException if {@code newColumnCount <= 0} or if the implied row count
     *         {@code ceil(elementCount / newColumnCount)} exceeds {@code Integer.MAX_VALUE}
     */
    public M reshapeAndPadToColumnCount(final int newColumnCount) throws IllegalArgumentException {
        if (newColumnCount <= 0) {
            throw new IllegalArgumentException(formatMsg("{} must be positive: {}", cs.newColumnCount, newColumnCount));
        }

        final long newRowCount = Math.ceilDiv(elementCount, newColumnCount);

        if (newRowCount > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    formatMsg("Reshaped row count overflow: ceil({} / {}) = {} exceeds Integer.MAX_VALUE", elementCount, newColumnCount, newRowCount));
        }

        return reshapeAndPad((int) newRowCount, newColumnCount);
    }

    /**
     * Returns a new matrix whose dimensions are exactly {@code newRowCount × newColumnCount},
     * anchored at the top-left corner of this matrix. Newly introduced cells are filled with the
     * element type's default value ({@code 0} for numeric types, {@code false} for boolean,
     * {@code '\0'} for char, {@code null} for object matrices).
     *
     * <ul>
     *   <li><b>If a dimension shrinks</b> — elements beyond the new boundary are discarded
     *       (excess rows removed from the bottom, excess columns removed from the right).</li>
     *   <li><b>If a dimension grows</b> — new cells are filled with the type's default value.</li>
     *   <li><b>Mixed case</b> — each dimension is treated independently, so it is valid
     *       to grow rows while truncating columns, or vice versa.</li>
     * </ul>
     *
     * <p>The original matrix is never modified. The result has independent cell storage, except that
     * a primitive {@code 0 x 0} result is canonicalized to its type's shared empty instance. Subclasses
     * additionally provide a {@code resize} overload that accepts an explicit default value for
     * the newly introduced cells.</p>
     *
     * <p><b>Comparison with {@link #pad(int, int, int, int)}:</b> {@code resize} takes
     * <em>absolute</em> target dimensions and may truncate existing content, while {@code pad}
     * takes <em>relative</em> padding amounts per edge and <em>never truncates</em>.
     * Use {@code pad} when the entire original content must be preserved.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * IntMatrix truncated = matrix.resize(2, 2);              // returns {{1, 2}, {4, 5}}
     * IntMatrix grown = matrix.resize(4, 4);                  // returns a 4 x 4 matrix, new cells 0-filled
     *
     * matrix.resize(-1, 2);                                   // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the row count of the returned matrix; must be {@code >= 0}
     * @param newColumnCount the column count of the returned matrix; must be {@code >= 0}
     * @return a new matrix with the specified dimensions
     * @throws IllegalArgumentException if {@code newRowCount} or {@code newColumnCount} is negative
     * @see #pad(int, int, int, int)
     * @see #reshape(int, int)
     */
    public abstract M resize(int newRowCount, int newColumnCount) throws IllegalArgumentException;

    /**
     * Returns a new matrix with each element repeated the specified number of times in both dimensions.
     * Each element is expanded into a block of size {@code rowRepeats × columnRepeats}.
     * The resulting matrix has dimensions {@code (rowCount * rowRepeats) × (columnCount * columnRepeats)}.
     * The original matrix is not modified. A primitive {@code 0 x 0} result is canonicalized to its
     * type's shared empty instance.
     *
     * <p>This operation is similar to MATLAB's {@code repelem} function. Each element becomes a block,
     * effectively creating a "zoomed in" version of the matrix where each original element
     * occupies multiple positions.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix repeated = matrix.repeatElements(2, 2);       // returns {{1,1,2,2},{1,1,2,2},{3,3,4,4},{3,3,4,4}}
     * repeated.rowCount();                                    // returns 4 (2 * 2)
     * repeated.columnCount();                                 // returns 4 (2 * 2)
     * repeated.get(0, 1);                                     // returns 1
     *
     * IntMatrix sameMatrix = matrix.repeatElements(1, 1);    // returns a copy with identical values
     * sameMatrix.get(1, 1);                                  // returns 4
     *
     * matrix.repeatElements(0, 2);                           // throws IllegalArgumentException (rowRepeats < 1)
     * matrix.repeatElements(2, 0);                           // throws IllegalArgumentException (columnRepeats < 1)
     * }</pre>
     *
     * @param rowRepeats number of times to repeat each element in the row direction (must be positive)
     * @param columnRepeats number of times to repeat each element in the column direction (must be positive)
     * @return a new matrix with repeated elements, with dimensions
     *         {@code (rowCount * rowRepeats) × (columnCount * columnRepeats)}
     * @throws IllegalArgumentException if {@code rowRepeats} or {@code columnRepeats} is not positive,
     *         or if either resulting dimension would overflow {@code Integer.MAX_VALUE}
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repelem.html">MATLAB repelem function</a>
     */
    public abstract M repeatElements(int rowRepeats, int columnRepeats) throws IllegalArgumentException;

    /**
     * Returns a new matrix formed by repeating this matrix the specified number of times in both dimensions.
     * The matrix is repeated {@code rowRepeats} times vertically and {@code columnRepeats} times horizontally.
     * The resulting matrix has dimensions {@code (rowCount * rowRepeats) × (columnCount * columnRepeats)}.
     * The original matrix is not modified. A primitive {@code 0 x 0} result is canonicalized to its
     * type's shared empty instance.
     *
     * <p>This operation is similar to MATLAB's {@code repmat} function. The entire matrix pattern
     * is replicated, creating a repeated arrangement.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix repeated = matrix.repeatMatrix(2, 2);           // returns {{1,2,1,2},{3,4,3,4},{1,2,1,2},{3,4,3,4}}
     * repeated.rowCount();                                      // returns 4 (2 * 2)
     * repeated.columnCount();                                   // returns 4 (2 * 2)
     * repeated.get(0, 2);                                       // returns 1 (pattern repeated, not element repeated)
     *
     * IntMatrix sameMatrix = matrix.repeatMatrix(1, 1);     // returns a copy with identical values
     * sameMatrix.get(1, 0);                                 // returns 3
     *
     * matrix.repeatMatrix(0, 2);                            // throws IllegalArgumentException (rowRepeats < 1)
     * matrix.repeatMatrix(2, 0);                            // throws IllegalArgumentException (columnRepeats < 1)
     * }</pre>
     *
     * @param rowRepeats number of times to repeat the matrix in the row direction (must be positive)
     * @param columnRepeats number of times to repeat the matrix in the column direction (must be positive)
     * @return a new matrix with this matrix repeated, with dimensions
     *         {@code (rowCount * rowRepeats) × (columnCount * columnRepeats)}
     * @throws IllegalArgumentException if {@code rowRepeats} or {@code columnRepeats} is not positive,
     *         or if either resulting dimension would overflow {@code Integer.MAX_VALUE}
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repmat.html">MATLAB repmat function</a>
     */
    public abstract M repeatMatrix(int rowRepeats, int columnRepeats) throws IllegalArgumentException;

    /**
     * Returns a new matrix grown by the specified non-negative pad widths on each side.
     * New cells contain the type's default value, {@code 0} for numeric types, {@code '\0'} for
     * characters, {@code false} for booleans, or {@code null} for references. The original matrix
     * is unchanged. A primitive {@code 0 x 0}
     * result is canonicalized to its type's shared empty instance.
     *
     * <p>The resulting matrix has dimensions
     * {@code (padTop + rowCount + padBottom) × (padLeft + columnCount + padRight)}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix padded = matrix.pad(1, 1, 1, 1);          // 4 x 4 with the 2 x 2 centered and 0-padded
     * padded.rowCount();                                     // returns 4 (1 + 2 + 1)
     * padded.columnCount();                                  // returns 4 (1 + 2 + 1)
     * padded.get(0, 0);                                      // returns 0 (top-left padding)
     * padded.get(1, 1);                                      // returns 1 (original (0,0) shifted to center)
     *
     * IntMatrix unchanged = matrix.pad(0, 0, 0, 0);      // returns a 2 x 2 matrix with the same values
     * unchanged.get(1, 1);                                  // returns 4
     *
     * matrix.pad(-1, 0, 0, 0);                           // throws IllegalArgumentException (negative pad)
     * }</pre>
     *
     * @param padTop number of rows to add above the matrix (must be {@code >= 0})
     * @param padBottom number of rows to add below the matrix (must be {@code >= 0})
     * @param padLeft number of columns to add to the left of the matrix (must be {@code >= 0})
     * @param padRight number of columns to add to the right of the matrix (must be {@code >= 0})
     * @return a new matrix grown by the specified pad widths, with new cells filled with the type's default value;
     *         subclasses additionally provide a {@code pad} overload that accepts an explicit fill value
     * @throws IllegalArgumentException if any pad value is negative or if a resulting dimension overflows {@code Integer.MAX_VALUE}
     * @see #resize(int, int)
     */
    public abstract M pad(int padTop, int padBottom, int padLeft, int padRight) throws IllegalArgumentException;

    /**
     * Returns a new matrix that is a horizontal flip (mirror across the vertical axis) of this matrix.
     * Element at position {@code (i, j)} in this matrix appears at position {@code (i, columnCount - 1 - j)}
     * in the result. This matrix is not modified. A primitive {@code 0 x 0} result is canonicalized to
     * its type's shared empty instance.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * IntMatrix flipped = matrix.flipHorizontally();          // returns {{3, 2, 1}, {6, 5, 4}}
     * flipped.get(0, 0);                                      // returns 3
     * matrix.get(0, 0);                                       // returns 1 (original unchanged)
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{42}});
     * single.flipHorizontally().get(0, 0);                    // returns 42 (1 x 1 unchanged)
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.flipHorizontally().isEmpty();                     // returns true
     * }</pre>
     *
     * @return a new matrix with columns reversed within each row
     * @see #flipHorizontallyInPlace()
     * @see #flipVertically()
     */
    public abstract M flipHorizontally();

    /**
     * Returns a new matrix that is a vertical flip (mirror across the horizontal axis) of this matrix.
     * Element at position {@code (i, j)} in this matrix appears at position {@code (rowCount - 1 - i, j)}
     * in the result. This matrix is not modified. A primitive {@code 0 x 0} result is canonicalized to
     * its type's shared empty instance.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * IntMatrix flipped = matrix.flipVertically();            // returns {{4, 5, 6}, {1, 2, 3}}
     * flipped.get(0, 0);                                      // returns 4
     * matrix.get(0, 0);                                       // returns 1 (original unchanged)
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{1}, {2}, {3}});
     * single.flipVertically().get(0, 0);                      // returns 3 (row order reversed)
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.flipVertically().isEmpty();                       // returns true
     * }</pre>
     *
     * @return a new matrix with rows reversed
     * @see #flipVerticallyInPlace()
     * @see #flipHorizontally()
     */
    public abstract M flipVertically();

    /**
     * Flips this matrix horizontally in place (mirror across the vertical axis).
     * Element at position {@code (i, j)} is moved to position {@code (i, columnCount - 1 - j)}.
     * This method modifies this matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.flipHorizontallyInPlace();                       // matrix becomes {{3, 2, 1}, {6, 5, 4}}
     * matrix.get(0, 0);                                       // returns 3 (this matrix mutated)
     * matrix.get(1, 2);                                       // returns 4
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.flipHorizontallyInPlace();                        // no-op; empty.isEmpty() stays true
     * }</pre>
     *
     * @see #flipHorizontally()
     * @see #flipVerticallyInPlace()
     */
    public abstract void flipHorizontallyInPlace();

    /**
     * Flips this matrix vertically in place (mirror across the horizontal axis).
     * Element at position {@code (i, j)} is moved to position {@code (rowCount - 1 - i, j)}.
     * This method modifies this matrix.
     *
     * <p>This operation swaps row references in constant extra space, even for zero-length rows.
     * A {@link #rowView(int) row view} or a nonempty inner stream obtained from {@link #rowStreams()}
     * follows the same array to its new position. A column stream reads the new row order.
     * For reference matrices, each row keeps its runtime component type.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.flipVerticallyInPlace();                         // matrix becomes {{4, 5, 6}, {1, 2, 3}}
     * matrix.get(0, 0);                                       // returns 4 (this matrix mutated)
     * matrix.get(1, 0);                                       // returns 1
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.flipVerticallyInPlace();                          // no-op; empty.isEmpty() stays true
     * }</pre>
     *
     * @see #flipVertically()
     * @see #flipHorizontallyInPlace()
     */
    public final void flipVerticallyInPlace() {
        for (int top = 0, bottom = rowCount - 1; top < bottom; top++, bottom--) {
            final A row = a[top];
            a[top] = a[bottom];
            a[bottom] = row;
        }
    }

    /**
     * Vertically stacks this matrix with the specified matrix.
     * The matrices must have the same number of columns. The result has rows from this matrix
     * followed by rows from the other matrix. Creates a new matrix; neither input is modified.
     * A primitive {@code 0 x 0} result is canonicalized to its type's shared empty instance.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix top = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix bottom = IntMatrix.wrap(new int[][] {{5, 6}});
     * IntMatrix stacked = top.stackVertically(bottom);        // returns {{1, 2}, {3, 4}, {5, 6}}
     * stacked.rowCount();                                     // returns 3 (2 + 1)
     * stacked.columnCount();                                  // returns 2 (unchanged)
     * stacked.get(2, 0);                                      // returns 5
     *
     * IntMatrix mismatch = IntMatrix.wrap(new int[][] {{7, 8, 9}});
     * top.stackVertically(mismatch);                          // throws IllegalArgumentException (column count mismatch)
     * top.stackVertically((IntMatrix) null);                  // throws IllegalArgumentException (null argument)
     * }</pre>
     *
     * @param other the matrix to stack below this matrix (must not be {@code null})
     * @return a new matrix with combined rows and the same column count
     * @throws IllegalArgumentException if {@code other} is {@code null}, has a different column count,
     *         or the merged row count would overflow {@code Integer.MAX_VALUE}
     * @throws SecurityException for an object matrix if a security manager denies reflective access
     *         while inferring a common element type
     * @see #stackHorizontally(AbstractMatrix)
     */
    public abstract M stackVertically(M other) throws IllegalArgumentException, SecurityException;

    /**
     * Horizontally stacks this matrix with the specified matrix.
     * The matrices must have the same number of rows. The result has columns from this matrix
     * followed by columns from the other matrix. Creates a new matrix; neither input is modified.
     * A primitive {@code 0 x 0} result is canonicalized to its type's shared empty instance.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix left = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix right = IntMatrix.wrap(new int[][] {{5}, {6}});
     * IntMatrix stacked = left.stackHorizontally(right);      // returns {{1, 2, 5}, {3, 4, 6}}
     * stacked.rowCount();                                     // returns 2 (unchanged)
     * stacked.columnCount();                                  // returns 3 (2 + 1)
     * stacked.get(0, 2);                                      // returns 5
     *
     * IntMatrix mismatch = IntMatrix.wrap(new int[][] {{7}, {8}, {9}});
     * left.stackHorizontally(mismatch);                       // throws IllegalArgumentException (row count mismatch)
     * left.stackHorizontally((IntMatrix) null);               // throws IllegalArgumentException (null argument)
     * }</pre>
     *
     * @param other the matrix to stack to the right of this matrix (must not be {@code null})
     * @return a new matrix with combined columns and the same row count
     * @throws IllegalArgumentException if {@code other} is {@code null}, has a different row count,
     *         or the merged column count would overflow {@code Integer.MAX_VALUE}
     * @throws SecurityException for an object matrix if a security manager denies reflective access
     *         while inferring a common element type
     * @see #stackVertically(AbstractMatrix)
     */
    public abstract M stackHorizontally(M other) throws IllegalArgumentException, SecurityException;

    /**
     * Flattens this matrix into a one-dimensional list.
     * Elements are taken in row-major order (row by row from left to right).
     * The returned list has independent storage. For a reference matrix, the list and matrix
     * still refer to the same element objects.
     *
     * <p>For a single pass over the values, {@link #rowMajorStream()} avoids allocating
     * storage for the entire flattened result.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntList flat = matrix.flatten();                        // returns [1, 2, 3, 4] (row-major order)
     * flat.size();                                            // returns 4
     * flat.get(0);                                            // returns 1
     *
     * IntMatrix matrix2 = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix2.flatten();                                      // returns [1, 2, 3, 4, 5, 6]
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.flatten().size();                                 // returns 0 (empty matrix yields empty list)
     * }</pre>
     *
     * @return a new list containing all elements in row-major order with size equal to {@code elementCount}
     * @throws IllegalStateException if the element count exceeds {@code Integer.MAX_VALUE} and therefore
     *         cannot be materialized into a flat array
     */
    public abstract PL flatten() throws IllegalStateException;

    /**
     * Applies the specified operation to a temporary flattened (row-major order) representation of this matrix.
     * The operation receives a single one-dimensional array containing all elements in row-major order. If the
     * operation returns normally, the array is copied back into the matrix in row-major order; if the operation
     * throws, copy-back is not started.
     *
     * <p>This is useful for operations that are easier to perform on a flat array representation,
     * such as sorting all elements, applying statistical transformations, or batch updates.</p>
     *
     * <p><b>&#9888;&#65039; Unsafe API boundary:</b> the supplied action receives a mutable temporary array whose
     * contents can replace matrix state. Copy-back proceeds in row-major order and is skipped entirely if the
     * action throws. Direct changes made by the action through other references to the matrix are not
     * rolled back. For object matrices, the temporary array shares element references, so mutations
     * to those objects are also visible even if the action throws.</p>
     *
     * <p>A zero-row matrix does not invoke {@code action}. A matrix with one or more rows but zero columns invokes
     * {@code action} once with a zero-length array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{3, 1, 4}, {1, 5, 9}});
     * matrix.mutateViaFlatArray(flat -> java.util.Arrays.sort(flat));   // sorts all elements in row-major order
     * matrix.get(0, 0);                                              // returns 1 (matrix becomes {{1, 1, 3}, {4, 5, 9}})
     * matrix.get(1, 2);                                              // returns 9
     *
     * matrix.mutateViaFlatArray(flat -> { for (int i = 0; i < flat.length; i++) flat[i] *= 2; });   // doubles all elements
     * matrix.get(0, 0);                                                                          // returns 2
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * int[] zeroRowCalls = {0};
     * empty.mutateViaFlatArray(flat -> zeroRowCalls[0]++);              // action is not invoked
     * int callbackCount = zeroRowCalls[0];                           // 0
     *
     * // Checked exceptions propagate to the caller (do not wrap in try/catch inside the block)
     * matrix.mutateViaFlatArray(flat -> { throw new java.io.IOException(); });   // throws IOException
     * }</pre>
     *
     * @param <E> the type of exception that the operation might throw
     * @param action the operation to apply to the one-dimensional flattened array (for example {@code int[]} for {@code IntMatrix})
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws IllegalStateException if {@code elementCount()} exceeds {@code Integer.MAX_VALUE} and therefore
     *         cannot be represented by one Java array
     * @throws E if {@code action.accept} throws while operating on the flattened array
     * @throws ArrayStoreException for an object matrix if {@code action} stores an incompatible value into the
     *         flattened array or if a modified value cannot be copied back into its backing row's runtime
     *         component type (in which case rows and cells earlier in row-major order remain updated)
     */
    public abstract <E extends Exception> void mutateViaFlatArray(Throwables.Consumer<? super A, E> action)
            throws IllegalArgumentException, IllegalStateException, E, ArrayStoreException;

    /**
     * Performs the specified action for each element position in the matrix.
     * The action receives the row and column indices for each element.
     * Elements are processed in row-major order (row by row from left to right) when executed sequentially.
     * The current thread's parallel policy, matrix size, and runtime support determine whether the operation is
     * parallelized (the default policy is sequential), in which case the order in which
     * positions are visited is unspecified and the supplied action must be thread-safe. Every position is
     * visited exactly once on successful completion. Distinct coordinates have independent cell storage,
     * but actions that write to shared cells or shared mutable objects must coordinate those writes.
     * If {@code action} throws, sequential execution stops immediately and leaves effects from earlier
     * positions intact; in parallel execution, other concurrent tasks may already have visited or still
     * visit disjoint positions, and no completed side effects are rolled back.
     *
     * <p>This method is useful when you need to access matrix positions without caring about
     * the actual element values, or when the element access logic is handled inside the action.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     *
     * // Count every visited position
     * java.util.concurrent.atomic.AtomicInteger visited = new java.util.concurrent.atomic.AtomicInteger(0);
     * matrix.forEachIndices((i, j) -> visited.incrementAndGet());
     * visited.get();                                          // returns 9 (3 x 3 = 9 positions)
     *
     * // Count elements on the main diagonal
     * java.util.concurrent.atomic.AtomicInteger diagonalCount = new java.util.concurrent.atomic.AtomicInteger(0);
     * matrix.forEachIndices((i, j) -> { if (i == j) diagonalCount.incrementAndGet(); });
     * diagonalCount.get();                                    // returns 3
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.forEachIndices((i, j) -> visited.incrementAndGet());   // no positions; action never invoked
     *
     * matrix.forEachIndices((Throwables.IntBiConsumer<RuntimeException>) null);   // throws IllegalArgumentException (null action)
     * }</pre>
     *
     * @param <E> the type of exception that the action might throw
     * @param action the action to perform for each position, receives (rowIndex, columnIndex)
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action.accept} throws for a visited matrix position
     */
    public <E extends Exception> void forEachIndices(final Throwables.IntBiConsumer<E> action) throws IllegalArgumentException, E {
        forEachIndices(0, rowCount, 0, columnCount, action);
    }

    /**
     * Performs the specified action for each element position in the specified rectangular region of the matrix.
     * The action receives the row and column indices for each element in the region.
     * Elements are processed in row-major order within the specified region when executed sequentially.
     * The current thread's parallel policy, region size, and runtime support determine whether the operation is
     * parallelized (the default policy is sequential), in which case the order in which
     * positions are visited is unspecified and the supplied action must be thread-safe. Every position is
     * visited exactly once on successful completion. Distinct coordinates have independent cell storage,
     * but actions that write to shared cells or shared mutable objects must coordinate those writes.
     * If {@code action} throws, sequential execution stops immediately and leaves effects from earlier
     * positions intact; in parallel execution, other concurrent tasks may already have visited or still
     * visit disjoint positions, and no completed side effects are rolled back.
     *
     * <p>This allows selective processing of matrix subregions without creating a copy.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3, 4, 5}, {6, 7, 8, 9, 10}, {11, 12, 13, 14, 15}});
     *
     * // Process only a 2x2 subregion starting at (1,1)
     * java.util.concurrent.atomic.AtomicInteger visited = new java.util.concurrent.atomic.AtomicInteger(0);
     * matrix.forEachIndices(1, 3, 1, 3, (i, j) -> visited.incrementAndGet());
     * visited.get();                                          // returns 4 (2 rows x 2 cols)
     *
     * // Process only the first column
     * java.util.concurrent.atomic.AtomicInteger colCount = new java.util.concurrent.atomic.AtomicInteger(0);
     * matrix.forEachIndices(0, matrix.rowCount(), 0, 1, (i, j) -> colCount.incrementAndGet());
     * colCount.get();                                         // returns 3 (one per row)
     *
     * // Empty range visits nothing
     * matrix.forEachIndices(1, 1, 0, 5, (i, j) -> visited.incrementAndGet());   // action never invoked
     *
     * matrix.forEachIndices(0, 4, 0, 5, (i, j) -> {});        // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * }</pre>
     *
     * @param <E> the type of exception that the action might throw
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @param action the action to perform for each position, receives (rowIndex, columnIndex)
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         {@code fromRowIndex > toRowIndex}, {@code fromColumnIndex < 0},
     *         {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action.accept} throws for a visited position in the requested region
     */
    public <E extends Exception> void forEachIndices(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex,
            final Throwables.IntBiConsumer<E> action) throws IndexOutOfBoundsException, IllegalArgumentException, E {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);
        N.checkArgNotNull(action, cs.action);

        if (fromRowIndex == toRowIndex || fromColumnIndex == toColumnIndex) {
            return;
        }

        if (Matrices.shouldRunInParallel(this, ((long) (toRowIndex - fromRowIndex)) * (toColumnIndex - fromColumnIndex))) {
            Matrices.forEachIndexInParallel(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, elementBytes(), action);
        } else {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    action.accept(i, j);
                }
            }
        }
    }

    /**
     * Performs the specified action for each element position in the matrix, providing the matrix itself as a parameter.
     * The action receives the row index, column index, and the matrix instance.
     * Elements are processed in row-major order (row by row from left to right) when executed sequentially.
     * The current thread's parallel policy, matrix size, and runtime support determine whether the operation is
     * parallelized (the default policy is sequential), in which case the order in which
     * positions are visited is unspecified and the supplied action must be thread-safe. Every position is
     * visited exactly once on successful completion. Distinct coordinates have independent cell storage,
     * but actions that write to shared cells or shared mutable objects must coordinate those writes.
     * If {@code action} throws, sequential execution stops immediately and leaves effects from earlier
     * positions intact; in parallel execution, other concurrent tasks may already have visited or still
     * visit disjoint positions, and no completed side effects are rolled back.
     *
     * <p>This variant is useful when the action needs access to matrix elements or methods,
     * allowing you to read/write values or use matrix operations within the action.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     *
     * // Sum every element via the supplied matrix reference
     * java.util.concurrent.atomic.AtomicInteger sum = new java.util.concurrent.atomic.AtomicInteger(0);
     * matrix.forEachIndices((i, j, m) -> sum.addAndGet(m.get(i, j)));
     * sum.get();                                              // returns 10 (1 + 2 + 3 + 4)
     *
     * // Force row-major execution for an in-place update whose order should be explicit
     * Matrices.runWithParallelMode(ParallelMode.FORCE_OFF,
     *         () -> matrix.forEachIndices((i, j, m) -> m.set(i, j, i + j)));
     * matrix.get(1, 1);                                       // returns 2 (1 + 1)
     * matrix.get(0, 0);                                       // returns 0
     *
     * matrix.forEachIndices((Throwables.BiIntObjConsumer<IntMatrix, RuntimeException>) null);   // throws IllegalArgumentException (null action)
     * }</pre>
     *
     * @param <E> the type of exception that the action might throw
     * @param action the action to perform, receiving (rowIndex, columnIndex, matrix)
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action.accept} throws for a visited matrix position
     */
    public <E extends Exception> void forEachIndices(final Throwables.BiIntObjConsumer<? super M, E> action) throws IllegalArgumentException, E {
        forEachIndices(0, rowCount, 0, columnCount, action);
    }

    /**
     * Performs the specified action for each element position in the specified rectangular region, providing the matrix itself.
     * The action receives the row index, column index, and the matrix instance for each position in the region.
     * Elements are processed in row-major order within the specified region when executed sequentially.
     * The current thread's parallel policy, region size, and runtime support determine whether the operation is
     * parallelized (the default policy is sequential), in which case the order in which
     * positions are visited is unspecified and the supplied action must be thread-safe. Every position is
     * visited exactly once on successful completion. Distinct coordinates have independent cell storage,
     * but actions that write to shared cells or shared mutable objects must coordinate those writes.
     * If {@code action} throws, sequential execution stops immediately and leaves effects from earlier
     * positions intact; in parallel execution, other concurrent tasks may already have visited or still
     * visit disjoint positions, and no completed side effects are rolled back.
     *
     * <p>This combines region-based iteration with matrix access, allowing you to process
     * a subregion while having access to the entire matrix.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3, 4, 5}, {6, 7, 8, 9, 10}, {11, 12, 13, 14, 15}});
     *
     * // Sum the 2x2 subregion (rows 1-2, cols 1-2): 7 + 8 + 12 + 13
     * java.util.concurrent.atomic.AtomicInteger regionSum = new java.util.concurrent.atomic.AtomicInteger(0);
     * matrix.forEachIndices(1, 3, 1, 3, (i, j, m) -> regionSum.addAndGet(m.get(i, j)));
     * regionSum.get();                                        // returns 40
     *
     * // Negate every element in the first column with explicit row-major execution
     * Matrices.runWithParallelMode(ParallelMode.FORCE_OFF,
     *         () -> matrix.forEachIndices(0, matrix.rowCount(), 0, 1,
     *                 (i, j, m) -> m.set(i, j, -m.get(i, j))));
     * matrix.get(0, 0);                                       // returns -1
     * matrix.get(2, 0);                                       // returns -11
     *
     * matrix.forEachIndices(0, 3, 0, 6, (i, j, m) -> {});     // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * }</pre>
     *
     * @param <E> the type of exception that the action might throw
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @param action the action to perform, receiving (rowIndex, columnIndex, matrix)
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         {@code fromRowIndex > toRowIndex}, {@code fromColumnIndex < 0},
     *         {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action.accept} throws for a visited position in the requested region
     */
    @SuppressWarnings("unchecked")
    public <E extends Exception> void forEachIndices(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex,
            final Throwables.BiIntObjConsumer<? super M, E> action) throws IndexOutOfBoundsException, IllegalArgumentException, E {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);
        N.checkArgNotNull(action, cs.action);

        if (fromRowIndex == toRowIndex || fromColumnIndex == toColumnIndex) {
            return;
        }

        final M matrix = (M) this;

        if (Matrices.shouldRunInParallel(this, ((long) (toRowIndex - fromRowIndex)) * (toColumnIndex - fromColumnIndex))) {
            Matrices.forEachIndexInParallel(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, elementBytes(), (i, j) -> action.accept(i, j, matrix));
        } else {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    action.accept(i, j, matrix);
                }
            }
        }
    }

    /**
     * Returns a stream of points directly above, below, to the left of, and to the right of the
     * specified position (the four cardinal directions). Only includes points that are within
     * matrix bounds; positions at the edges will have fewer than 4 adjacent points.
     *
     * <p>This method is useful for grid traversal algorithms, pathfinding, and neighbor analysis
     * where only orthogonal (non-diagonal) adjacency is considered. Points are returned in the
     * order: up, right, down, left.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.adjacent4Points(0, 0).count();                   // returns 2 (only right and down exist at a corner)
     * // points are Point.of(0, 1) and Point.of(1, 0)
     *
     * // Center position has all 4 neighbors (up, right, down, left)
     * IntMatrix larger = IntMatrix.wrap(new int[3][3]);
     * larger.adjacent4Points(1, 1).count();                   // returns 4: (0,1), (1,2), (2,1), (1,0)
     *
     * // Edge (non-corner) position has 3 neighbors
     * larger.adjacent4Points(0, 1).count();                   // returns 3 (no up)
     *
     * matrix.adjacent4Points(2, 0);                           // throws IndexOutOfBoundsException (row out of bounds)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return a stream of adjacent points in the four cardinal directions (0 to 4 points depending on position)
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0 || rowIndex >= rowCount()}, or
     *         {@code columnIndex < 0 || columnIndex >= columnCount()}
     */
    public Stream<Point> adjacent4Points(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        if (elementCount == 1) {
            return Stream.empty();
        }

        final Point[] points = new Point[4];
        int count = 0;

        if (rowIndex > 0) {
            points[count++] = Point.of(rowIndex - 1, columnIndex); // up
        }
        if (columnIndex < columnCount - 1) {
            points[count++] = Point.of(rowIndex, columnIndex + 1); // right
        }
        if (rowIndex < rowCount - 1) {
            points[count++] = Point.of(rowIndex + 1, columnIndex); // down
        }
        if (columnIndex > 0) {
            points[count++] = Point.of(rowIndex, columnIndex - 1); // left
        }

        return Stream.of(points, 0, count);
    }

    /**
     * Returns a stream of all 8 points adjacent to the specified position, including the points
     * directly above, below, to the left of, to the right of, and diagonally adjacent to the
     * specified position. Only includes points that are within matrix bounds.
     *
     * <p>This method is useful for algorithms requiring full 8-way adjacency, such as
     * certain pathfinding algorithms, cellular automaton simulations (like Conway's Game of Life),
     * or flood fill operations. Points are returned clockwise starting from the top-left:
     * leftUp, up, rightUp, right, rightDown, down, leftDown, left.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[3][3]);
     * matrix.adjacent8Points(1, 1).count();                   // returns 8 (center has all neighbors)
     *
     * // Corner position has only 3 neighbors: (0,1), (1,1), (1,0)
     * matrix.adjacent8Points(0, 0).count();                   // returns 3
     *
     * // Edge (non-corner) position has 5 neighbors
     * matrix.adjacent8Points(0, 1).count();                   // returns 5
     *
     * matrix.adjacent8Points(0, 3);                           // throws IndexOutOfBoundsException (column out of bounds)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return a stream of adjacent points in all 8 directions (0 to 8 points depending on position)
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0 || rowIndex >= rowCount()}, or
     *         {@code columnIndex < 0 || columnIndex >= columnCount()}
     */
    public Stream<Point> adjacent8Points(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        if (elementCount == 1) {
            return Stream.empty();
        }

        final boolean hasUp = rowIndex > 0;
        final boolean hasDown = rowIndex < rowCount - 1;
        final boolean hasLeft = columnIndex > 0;
        final boolean hasRight = columnIndex < columnCount - 1;

        final Point[] points = new Point[8];
        int count = 0;

        if (hasUp && hasLeft) {
            points[count++] = Point.of(rowIndex - 1, columnIndex - 1); // leftUp
        }

        if (hasUp) {
            points[count++] = Point.of(rowIndex - 1, columnIndex); // up
        }

        if (hasUp && hasRight) {
            points[count++] = Point.of(rowIndex - 1, columnIndex + 1); // rightUp
        }

        if (hasRight) {
            points[count++] = Point.of(rowIndex, columnIndex + 1); // right
        }

        if (hasDown && hasRight) {
            points[count++] = Point.of(rowIndex + 1, columnIndex + 1); // rightDown
        }

        if (hasDown) {
            points[count++] = Point.of(rowIndex + 1, columnIndex); // down
        }

        if (hasDown && hasLeft) {
            points[count++] = Point.of(rowIndex + 1, columnIndex - 1); // leftDown
        }

        if (hasLeft) {
            points[count++] = Point.of(rowIndex, columnIndex - 1); // left
        }

        return Stream.of(points, 0, count);
    }

    /**
     * Returns a stream of points along the main diagonal (upper-left to lower-right).
     * The main diagonal consists of elements where row index equals column index and therefore
     * contains {@code min(rowCount, columnCount)} positions for a rectangular matrix.
     *
     * <p>The main diagonal follows {@code (i, i)} until either matrix boundary is reached.
     * It ends at the lower-right corner only when the matrix is square.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.mainDiagonalPoints().toList();                   // returns [(0,0), (1,1), (2,2)]
     * matrix.mainDiagonalPoints().count();                    // returns 3
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{42}});
     * single.mainDiagonalPoints().count();                    // returns 1: [(0,0)]
     *
     * IntMatrix rectangular = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.mainDiagonalPoints().toList();             // returns [(0,0), (1,1)]
     * }</pre>
     *
     * @return a stream of {@link Point} objects representing the main diagonal positions
     */
    @SuppressWarnings("resource")
    public Stream<Point> mainDiagonalPoints() {
        return IndexedStreamIterator.stream(null, 0, diagonalLength(), (ignored, i) -> Point.of(i, i));
    }

    /**
     * Returns a stream of points along the anti-diagonal (upper-right to lower-left).
     * The anti-diagonal starts at the upper-right corner and contains
     * {@code min(rowCount, columnCount)} positions.
     *
     * <p>The anti-diagonal follows {@code (i, columnCount - 1 - i)} until either matrix boundary
     * is reached. It ends at the lower-left corner only when the matrix is square.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.antiDiagonalPoints().toList();                   // returns [(0,2), (1,1), (2,0)]
     * matrix.antiDiagonalPoints().count();                    // returns 3
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{42}});
     * single.antiDiagonalPoints().count();                    // returns 1: [(0,0)]
     *
     * IntMatrix rectangular = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.antiDiagonalPoints().toList();             // returns [(0,2), (1,1)]
     * }</pre>
     *
     * @return a stream of {@link Point} objects representing the anti-diagonal positions
     */
    @SuppressWarnings("resource")
    public Stream<Point> antiDiagonalPoints() {
        final int len = diagonalLength();
        return len == 0 ? Stream.empty() : IndexedStreamIterator.stream(columnCount, 0, len, (columns, i) -> Point.of(i, columns - 1 - i));
    }

    /**
     * Returns the number of elements in either diagonal, stopping at the first matrix boundary.
     *
     * @return {@code min(rowCount, columnCount)}
     */
    final int diagonalLength() {
        return N.min(rowCount, columnCount);
    }

    /**
     * Returns a copy of the main diagonal elements (upper-left to lower-right) as the matrix's
     * underlying array type. For a rectangular matrix the diagonal contains
     * {@code min(rowCount, columnCount)} elements.
     *
     * <p>The returned array is a copy; modifications to it do not affect the matrix.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * int[] diag = matrix.mainDiagonalCopy();                  // returns [1, 5, 9]
     * diag[0] = 99;                                            // copy; does NOT affect the matrix
     * matrix.get(0, 0);                                        // returns 1 (original unchanged)
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{42}});
     * single.mainDiagonalCopy();                               // returns [42]
     *
     * IntMatrix rectangular = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.mainDiagonalCopy();                          // returns [1, 5]
     * }</pre>
     *
     * @return a new array containing {@code min(rowCount, columnCount)} main-diagonal values
     */
    public abstract A mainDiagonalCopy();

    /**
     * Sets the elements on the main diagonal (upper-left to lower-right).
     * The supplied array must contain exactly {@code min(rowCount, columnCount)} elements.
     * A {@link #rowView(int)} of that length is a valid input. Each entry supplies the
     * value at {@code (i, i)}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.setMainDiagonal(new int[] {10, 20, 30});
     * matrix.get(0, 0);                                       // returns 10
     * matrix.get(2, 2);                                       // returns 30
     * matrix.get(0, 1);                                       // returns 2 (off-diagonal unchanged)
     *
     * matrix.setMainDiagonal(new int[] {1, 2});              // throws IllegalArgumentException (wrong diagonal length)
     *
     * IntMatrix rectangular = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.setMainDiagonal(new int[] {7, 8});         // valid; updates (0,0) and (1,1)
     * }</pre>
     *
     * @param mainDiagonal the new values for the main diagonal; must be non-{@code null} and have length
     *        {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null} or its length is not
     *         {@code min(rowCount(), columnCount())}
     * @throws ArrayStoreException for an object matrix if a supplied value is incompatible with
     *         its destination row's runtime component type
     */
    public abstract void setMainDiagonal(A mainDiagonal) throws IllegalArgumentException, ArrayStoreException;

    /**
     * Returns a copy of the anti-diagonal elements (upper-right to lower-left) as the matrix's
     * underlying array type. For a rectangular matrix the diagonal contains
     * {@code min(rowCount, columnCount)} elements and starts at {@code (0, columnCount - 1)}.
     *
     * <p>The returned array is a copy; modifications to it do not affect the matrix.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * int[] diag = matrix.antiDiagonalCopy();                  // returns [3, 5, 7]
     * diag[0] = 99;                                            // copy; does NOT affect the matrix
     * matrix.get(0, 2);                                        // returns 3 (original unchanged)
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{42}});
     * single.antiDiagonalCopy();                               // returns [42]
     *
     * IntMatrix rectangular = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.antiDiagonalCopy();                          // returns [3, 5]
     * }</pre>
     *
     * @return a new array containing {@code min(rowCount, columnCount)} anti-diagonal values
     */
    public abstract A antiDiagonalCopy();

    /**
     * Sets the elements on the anti-diagonal (upper-right to lower-left).
     * The supplied array must contain exactly {@code min(rowCount, columnCount)} elements.
     * Entry {@code i} supplies the value at {@code (i, columnCount - 1 - i)}.
     * If the input is a {@link #rowView(int)} of this matrix, the operation uses the
     * original values even when a write changes an entry that will be read later.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.setAntiDiagonal(new int[] {10, 20, 30});
     * matrix.get(0, 2);                                       // returns 10 (top-right corner)
     * matrix.get(2, 0);                                       // returns 30 (bottom-left corner)
     * matrix.get(0, 0);                                       // returns 1 (off-anti-diagonal unchanged)
     *
     * matrix.setAntiDiagonal(new int[] {1, 2});              // throws IllegalArgumentException (wrong diagonal length)
     *
     * IntMatrix rectangular = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.setAntiDiagonal(new int[] {7, 8});         // valid; updates (0,2) and (1,1)
     *
     * IntMatrix shared = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * shared.setAntiDiagonal(shared.rowView(0));
     * shared.get(0, 1);                                        // returns 1
     * shared.get(1, 0);                                        // returns 2 (the original top-right value)
     * }</pre>
     *
     * @param antiDiagonal the new values for the anti-diagonal; must be non-{@code null} and have length
     *        {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null} or its length is not
     *         {@code min(rowCount(), columnCount())}
     * @throws ArrayStoreException for an object matrix if a supplied value is incompatible with
     *         its destination row's runtime component type
     */
    public abstract void setAntiDiagonal(A antiDiagonal) throws IllegalArgumentException, ArrayStoreException;

    /**
     * Returns a stream of all points in the matrix in row-major order.
     * Points are generated row by row from left to right, top to bottom.
     *
     * <p>This is equivalent to calling {@code rowMajorPoints(0, rowCount)}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.rowMajorPoints().toList();                     // returns [(0,0), (0,1), (1,0), (1,1)]
     * matrix.rowMajorPoints().count();                      // returns 4
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{1, 2, 3}});
     * single.rowMajorPoints().count();                      // returns 3
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.rowMajorPoints().count();                       // returns 0
     * }</pre>
     *
     * @return a stream of all {@link Point} objects in row-major order
     */
    public Stream<Point> rowMajorPoints() {
        return rowMajorPoints(0, rowCount);
    }

    /**
     * Returns a stream of points for a range of rows in row-major order.
     * Points are generated row by row from left to right for the specified row range.
     * A matrix with no columns produces an empty stream without traversing its rows.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3, 4, 5}, {6, 7, 8, 9, 10}, {11, 12, 13, 14, 15}});
     *
     * // Get points from rows 1 and 2 (indices 1 and 2, not including 3)
     * matrix.rowMajorPoints(1, 3).count();                  // returns 10 (2 rows x 5 columns)
     * // points: (1,0), (1,1), (1,2), (1,3), (1,4), (2,0), (2,1), (2,2), (2,3), (2,4)
     *
     * matrix.rowMajorPoints(1, 1).count();                  // returns 0 (empty range)
     *
     * matrix.rowMajorPoints(0, 4);                          // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * matrix.rowMajorPoints(2, 1);                          // throws IndexOutOfBoundsException (fromRowIndex > toRowIndex)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @return a stream of {@link Point} objects in the specified row range, in row-major order
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount}, or {@code fromRowIndex > toRowIndex}
     */
    @SuppressWarnings("resource")
    public Stream<Point> rowMajorPoints(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex || columnCount == 0) {
            return Stream.empty();
        }

        // Delegate to a static helper so the iterator cannot capture this matrix and retain its backing rows.
        return rowMajorPointStream(fromRowIndex, toRowIndex, columnCount);
    }

    /**
     * Creates a lazy row-major stream of {@link Point} coordinates without capturing a matrix instance.
     *
     * @param fromRowIndex the starting row index, inclusive ({@code < toRowIndex})
     * @param toRowIndex the ending row index, exclusive
     * @param columns the positive column count
     * @return a lazy stream of {@link Point} coordinates in row-major order
     */
    private static Stream<Point> rowMajorPointStream(final int fromRowIndex, final int toRowIndex, final int columns) {
        return Stream.of(new PointIterator(fromRowIndex, toRowIndex, columns, true));
    }

    /**
     * Returns a stream of all points in the matrix in column-major order.
     * Points are generated column by column from top to bottom, left to right.
     *
     * <p>This is equivalent to calling {@code columnMajorPoints(0, columnCount)}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.columnMajorPoints().toList();                       // returns [(0,0), (1,0), (0,1), (1,1)]
     * matrix.columnMajorPoints().count();                        // returns 4
     *
     * IntMatrix wide = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * wide.columnMajorPoints().count();                          // returns 6
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.columnMajorPoints().count();                         // returns 0
     * }</pre>
     *
     * @return a stream of all {@link Point} objects in column-major order
     */
    public Stream<Point> columnMajorPoints() {
        return columnMajorPoints(0, columnCount);
    }

    /**
     * Returns a stream of points for a range of columns in column-major order.
     * Points are generated column by column from top to bottom for the specified column range.
     * A matrix with no rows produces an empty stream without traversing its columns.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3, 4, 5}, {6, 7, 8, 9, 10}, {11, 12, 13, 14, 15}});
     *
     * // Get points from columns 1 through 3 (indices 1, 2, 3, not including 4)
     * matrix.columnMajorPoints(1, 4).count();                    // returns 9 (3 columns x 3 rows)
     * // points: (0,1), (1,1), (2,1), (0,2), (1,2), (2,2), (0,3), (1,3), (2,3)
     *
     * matrix.columnMajorPoints(2, 2).count();                    // returns 0 (empty range)
     *
     * matrix.columnMajorPoints(0, 6);                            // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * matrix.columnMajorPoints(3, 1);                            // throws IndexOutOfBoundsException (fromColumnIndex > toColumnIndex)
     * }</pre>
     *
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a stream of {@link Point} objects in the specified column range, in column-major order
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     */
    @SuppressWarnings("resource")
    public Stream<Point> columnMajorPoints(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex || rowCount == 0) {
            return Stream.empty();
        }

        // Delegate to a static helper so the iterator cannot capture this matrix and retain its backing rows.
        return columnMajorPointStream(fromColumnIndex, toColumnIndex, rowCount);
    }

    /**
     * Creates a lazy column-major stream of {@link Point} coordinates without capturing a matrix instance.
     *
     * @param fromColumnIndex the starting column index, inclusive ({@code < toColumnIndex})
     * @param toColumnIndex the ending column index, exclusive
     * @param rows the positive row count
     * @return a lazy stream of {@link Point} coordinates in column-major order
     */
    private static Stream<Point> columnMajorPointStream(final int fromColumnIndex, final int toColumnIndex, final int rows) {
        return Stream.of(new PointIterator(fromColumnIndex, toColumnIndex, rows, false));
    }

    /**
     * Counts positions in the requested traversal order. A group is one row or column and the
     * offset runs along it. Only the mapping to a point depends on the order. Neither traversal
     * needs a reference to the matrix or a division on each call to next().
     */
    private static final class PointIterator extends ObjIteratorEx<Point> {
        private final int end;
        private final int groupSize;
        private final boolean rowMajor;
        private int group;
        private int offset;

        PointIterator(final int from, final int to, final int groupSize, final boolean rowMajor) {
            group = from;
            end = to;
            this.groupSize = groupSize;
            this.rowMajor = rowMajor;
        }

        private long remaining() {
            return (long) (end - group) * groupSize - offset;
        }

        private Point point(final int index, final int position) {
            return rowMajor ? Point.of(index, position) : Point.of(position, index);
        }

        @Override
        public boolean hasNext() {
            return group < end;
        }

        @Override
        public Point next() {
            if (!hasNext()) {
                throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
            }

            final Point result = point(group, offset);
            if (++offset == groupSize) {
                offset = 0;
                group++;
            }

            return result;
        }

        @Override
        public void advance(final long n) {
            advanceReportingEnd(n);
        }

        @Override
        protected boolean advanceReportingEnd(final long n) {
            if (n <= 0) {
                return false;
            }

            // Compare before adding the offset. A skip can be as large as Long.MAX_VALUE.
            final long left = remaining();
            if (n >= left) {
                finish();
                return n > left;
            }

            final long advanced = offset + n;
            group += (int) (advanced / groupSize);
            offset = (int) (advanced % groupSize);
            return false;
        }

        @Override
        public long count() {
            final long left = remaining();
            finish();
            return left;
        }

        @Override
        public List<Point> toList() {
            final List<Point> result = new ArrayList<>(toArrayLength(remaining()));
            for (int i = group, start = offset; i < end; i++, start = 0) {
                for (int j = start; j < groupSize; j++) {
                    result.add(point(i, j));
                }
            }

            finish();
            return result;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T[] toArray(final T[] target) {
            // A range can contain more points than a Java array can hold. Validate its size
            // before the target and reject an incompatible target before allocating or advancing.
            final int len = toArrayLength(remaining());
            final Class<?> componentType = target.getClass().getComponentType();
            if (len > 0 && !componentType.isAssignableFrom(Point.class)) {
                throw new ArrayStoreException("Cannot store " + Point.class.getName() + " in " + target.getClass().getName());
            }

            final T[] result = target.length < len ? newDestinationArray(target, len) : target;
            int k = 0;
            for (int i = group, start = offset; i < end; i++, start = 0) {
                for (int j = start; j < groupSize; j++) {
                    result[k++] = (T) point(i, j);
                }
            }

            finish();
            if (result.length > len) {
                result[len] = null;
            }

            return result;
        }

        private void finish() {
            group = end;
            offset = 0;
        }
    }

    /**
     * Returns a stream of streams where each inner stream represents a row of points.
     * This allows for row-by-row processing of matrix positions.
     *
     * <p>This is equivalent to calling {@code rowPoints(0, rowCount)}. For a matrix with zero columns
     * ({@code N x 0}), the outer stream still yields one empty inner stream per row.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3, 4, 5}, {6, 7, 8, 9, 10}, {11, 12, 13, 14, 15}});
     * matrix.rowPoints().count();                             // returns 3 (one inner stream per row)
     *
     * // Each inner stream has columnCount points
     * List<List<Point>> rows = matrix.rowPoints().map(Stream::toList).toList();
     * rows.get(0).size();                                     // returns 5
     * rows.get(0).get(0);                                     // returns Point.of(0, 0)
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.rowPoints().count();                              // returns 0
     * }</pre>
     *
     * @return a stream of streams, where each inner stream contains {@link Point} objects for one row
     */
    public Stream<Stream<Point>> rowPoints() {
        return rowPoints(0, rowCount);
    }

    /**
     * Returns a stream of streams for a range of rows, where each inner stream represents a row of points.
     * This allows for selective row-by-row processing of matrix positions.
     *
     * <p>For a matrix with zero columns ({@code N x 0}), the outer stream still yields one empty inner
     * stream per row in {@code [fromRowIndex, toRowIndex)}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3, 4, 5}, {6, 7, 8, 9, 10}, {11, 12, 13, 14, 15}});
     *
     * // Process rows 1 and 2 separately
     * matrix.rowPoints(1, 3).count();                         // returns 2 (one inner stream per selected row)
     * List<List<Point>> rows = matrix.rowPoints(1, 3).map(Stream::toList).toList();
     * rows.get(0).get(0);                                     // returns Point.of(1, 0)
     *
     * matrix.rowPoints(1, 1).count();                         // returns 0 (empty range)
     *
     * matrix.rowPoints(0, 4);                                 // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @return a stream of streams, where each inner stream contains {@link Point} objects for one row
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount}, or {@code fromRowIndex > toRowIndex}
     */
    @SuppressWarnings("resource")
    public Stream<Stream<Point>> rowPoints(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex) {
            return Stream.empty();
        }

        if (columnCount == 0) {
            return emptyInnerStreams(toRowIndex - fromRowIndex, Stream::empty);
        }

        // Delegate to a static helper so the iterator cannot capture this matrix and retain its backing rows.
        return rowPointStreams(fromRowIndex, toRowIndex, columnCount);
    }

    /**
     * Creates a lazy outer stream of per-row {@link Point} streams with O(1) {@code count()}/{@code advance(long)}
     * and fail-fast {@code toArray(T[])} validation.
     */
    private static Stream<Stream<Point>> rowPointStreams(final int fromRowIndex, final int toRowIndex, final int columns) {
        return IndexedStreamIterator.stream(columns, fromRowIndex, toRowIndex, (cols, row) -> rowMajorPointStream(row, row + 1, cols));
    }

    /**
     * Returns a stream of streams where each inner stream represents a column of points.
     * This allows for column-by-column processing of matrix positions.
     *
     * <p>This is equivalent to calling {@code columnPoints(0, columnCount)}. For a matrix with zero rows
     * ({@code 0 x N}), the outer stream still yields one empty inner stream per column.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3, 4, 5}, {6, 7, 8, 9, 10}, {11, 12, 13, 14, 15}});
     * matrix.columnPoints().count();                          // returns 5 (one inner stream per column)
     *
     * // Each inner stream has rowCount points
     * List<List<Point>> cols = matrix.columnPoints().map(Stream::toList).toList();
     * cols.get(0).size();                                     // returns 3
     * cols.get(0).get(1);                                     // returns Point.of(1, 0)
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.columnPoints().count();                           // returns 0
     * }</pre>
     *
     * @return a stream of streams, where each inner stream contains {@link Point} objects for one column
     */
    public Stream<Stream<Point>> columnPoints() {
        return columnPoints(0, columnCount);
    }

    /**
     * Returns a stream of streams for a range of columns, where each inner stream represents a column of points.
     * This allows for selective column-by-column processing of matrix positions.
     *
     * <p>For a matrix with zero rows ({@code 0 x N}), the outer stream still yields one empty inner
     * stream per column in {@code [fromColumnIndex, toColumnIndex)}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3, 4, 5}, {6, 7, 8, 9, 10}, {11, 12, 13, 14, 15}});
     *
     * // Process columns 2 through 4 separately
     * matrix.columnPoints(2, 5).count();                      // returns 3 (one inner stream per selected column)
     * List<List<Point>> cols = matrix.columnPoints(2, 5).map(Stream::toList).toList();
     * cols.get(0).get(0);                                     // returns Point.of(0, 2)
     *
     * matrix.columnPoints(2, 2).count();                      // returns 0 (empty range)
     *
     * matrix.columnPoints(0, 6);                              // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * }</pre>
     *
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a stream of streams, where each inner stream contains {@link Point} objects for one column
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     */
    @SuppressWarnings("resource")
    public Stream<Stream<Point>> columnPoints(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex) {
            return Stream.empty();
        }

        if (rowCount == 0) {
            return emptyInnerStreams(toColumnIndex - fromColumnIndex, Stream::empty);
        }

        // Delegate to a static helper so the iterator cannot capture this matrix and retain its backing rows.
        return columnPointStreams(fromColumnIndex, toColumnIndex, rowCount);
    }

    /**
     * Creates a lazy outer stream of per-column {@link Point} streams with O(1) {@code count()}/{@code advance(long)}
     * and fail-fast {@code toArray(T[])} validation.
     */
    private static Stream<Stream<Point>> columnPointStreams(final int fromColumnIndex, final int toColumnIndex, final int rows) {
        return IndexedStreamIterator.stream(rows, fromColumnIndex, toColumnIndex, (height, col) -> columnMajorPointStream(col, col + 1, height));
    }

    /**
     * Returns the {@code min(rowCount, columnCount)} elements along the main diagonal
     * (upper-left toward lower-right).
     *
     * <p>The main diagonal follows {@code (i, i)} until either matrix boundary is reached.
     * It ends at the lower-right corner only when the matrix is square. The returned stream reads
     * lazily from this matrix's live backing storage, so mutations made before an element is consumed
     * are visible to the stream.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.mainDiagonalStream().toArray();                  // returns [1, 5, 9]
     * matrix.mainDiagonalStream().sum();                      // returns 15
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{42}});
     * single.mainDiagonalStream().sum();                      // returns 42
     *
     * IntMatrix rectangular = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.mainDiagonalStream().toArray();            // returns [1, 5]
     * }</pre>
     *
     * @return a stream of the main-diagonal elements
     */
    public abstract ES mainDiagonalStream();

    /**
     * Returns the {@code min(rowCount, columnCount)} elements along the anti-diagonal
     * (upper-right toward lower-left).
     *
     * <p>The anti-diagonal follows {@code (i, columnCount - 1 - i)} until either matrix boundary
     * is reached. It ends at the lower-left corner only when the matrix is square. The returned stream
     * reads lazily from this matrix's live backing storage, so mutations made before an element is
     * consumed are visible to the stream.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.antiDiagonalStream().toArray();                  // returns [3, 5, 7]
     * matrix.antiDiagonalStream().sum();                      // returns 15
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{42}});
     * single.antiDiagonalStream().sum();                      // returns 42
     *
     * IntMatrix rectangular = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.antiDiagonalStream().toArray();            // returns [3, 5]
     * }</pre>
     *
     * @return a stream of anti-diagonal elements
     */
    public abstract ES antiDiagonalStream();

    /**
     * Returns a stream of all elements in row-major order.
     * Elements are streamed row by row from left to right, top to bottom.
     *
     * <p>This is equivalent to calling {@code rowMajorStream(0, rowCount)}. The returned stream reads
     * lazily from this matrix's live backing storage, so mutations made before an element is consumed
     * are visible to the stream.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.rowMajorStream().toArray();                    // returns [1, 2, 3, 4] (row-major)
     * matrix.rowMajorStream().sum();                        // returns 10
     *
     * IntMatrix wide = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * wide.rowMajorStream().count();                        // returns 6
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.rowMajorStream().count();                       // returns 0
     * }</pre>
     *
     * @return a stream of all elements in row-major order
     */
    public abstract ES rowMajorStream();

    /**
     * Returns a stream of elements from a range of rows in row-major order.
     * Elements are streamed row by row from left to right for the specified row range.
     *
     * <p>The returned stream reads lazily from this matrix's live backing storage, so mutations made
     * before an element is consumed are visible to the stream.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}, {5, 6}});
     * matrix.rowMajorStream(1, 3).toArray();                // returns [3, 4, 5, 6]
     * matrix.rowMajorStream(1, 3).count();                  // returns 4
     *
     * matrix.rowMajorStream(1, 1).count();                  // returns 0 (empty range)
     *
     * matrix.rowMajorStream(0, 4);                          // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * matrix.rowMajorStream(2, 1);                          // throws IndexOutOfBoundsException (fromRowIndex > toRowIndex)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @return a stream of elements in the specified row range
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount}, or {@code fromRowIndex > toRowIndex}
     */
    public abstract ES rowMajorStream(int fromRowIndex, int toRowIndex) throws IndexOutOfBoundsException;

    /**
     * Returns a stream of all elements in column-major order.
     * Elements are streamed column by column from top to bottom, left to right.
     *
     * <p>This is equivalent to calling {@code columnMajorStream(0, columnCount)}. The returned stream
     * reads lazily from this matrix's live backing storage, so mutations made before an element is
     * consumed are visible to the stream.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.columnMajorStream().toArray();                      // returns [1, 3, 2, 4] (column-major)
     * matrix.columnMajorStream().sum();                          // returns 10
     *
     * IntMatrix wide = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * wide.columnMajorStream().count();                          // returns 6
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.columnMajorStream().count();                         // returns 0
     * }</pre>
     *
     * @return a stream of all elements in column-major order
     */
    public abstract ES columnMajorStream();

    /**
     * Returns a stream of elements from a range of columns in column-major order.
     * Elements are streamed column by column from top to bottom for the specified column range.
     *
     * <p>The returned stream reads lazily from this matrix's live backing storage, so mutations made
     * before an element is consumed are visible to the stream.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.columnMajorStream(1, 3).toArray();                 // returns [2, 5, 3, 6] (column-major)
     * matrix.columnMajorStream(1, 3).average().orElse(0);       // returns 4.0
     *
     * matrix.columnMajorStream(1, 1).count();                    // returns 0 (empty range)
     *
     * matrix.columnMajorStream(0, 4);                            // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * matrix.columnMajorStream(2, 1);                            // throws IndexOutOfBoundsException (fromColumnIndex > toColumnIndex)
     * }</pre>
     *
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a stream of elements in the specified column range
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     */
    public abstract ES columnMajorStream(int fromColumnIndex, int toColumnIndex) throws IndexOutOfBoundsException;

    /**
     * Returns a stream of row streams.
     * Each element in the outer stream is a stream representing one row of the matrix.
     * This allows for per-row processing using stream operations.
     *
     * <p>This is equivalent to calling {@code rowStreams(0, rowCount)}. The outer stream selects
     * each row when it produces the inner stream. Like {@link #rowView(int)}, a nonempty inner
     * stream follows the same row array even if {@link #flipVerticallyInPlace()} moves it.</p>
     *
     * <p>This yields one stream per row. To instead stream the elements of a single row as one
     * flat stream, use {@link #rowMajorStream(int, int) rowMajorStream(rowIndex, rowIndex + 1)}.
     * Each non-empty inner stream reads lazily from this matrix's live backing storage, so mutations
     * made before an element is consumed are visible to the stream. For a matrix with zero columns
     * ({@code N x 0}), the outer stream still yields one empty inner stream per row.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.rowStreams().count();                            // returns 2 (one inner stream per row)
     *
     * // Sum each row into a list
     * List<Integer> rowSums = matrix.rowStreams().map(s -> s.sum()).toList();
     * rowSums.get(0);                                         // returns 6
     * rowSums.get(1);                                         // returns 15
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.rowStreams().count();                             // returns 0
     * }</pre>
     *
     * @return a stream of row streams
     * @see #rowMajorStream(int, int)
     */
    public abstract RS rowStreams();

    /**
     * Returns a stream of row streams for a range of rows.
     * Each element in the outer stream is a stream representing one row of the matrix
     * within the specified range.
     *
     * <p>Each non-empty inner stream reads lazily from this matrix's live backing storage, so mutations
     * made before an element is consumed are visible to the stream. For a matrix with zero columns
     * ({@code N x 0}), the outer stream still yields one empty inner stream per row in
     * {@code [fromRowIndex, toRowIndex)}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3, 4, 5}, {6, 7, 8, 9, 10}, {11, 12, 13, 14, 15}});
     *
     * // Process only rows 1 and 2
     * matrix.rowStreams(1, 3).count();                        // returns 2 (one inner stream per selected row)
     * List<Integer> maxes = matrix.rowStreams(1, 3).map(s -> s.max().orElse(0)).toList();
     * maxes.get(0);                                           // returns 10 (max of row 1)
     *
     * matrix.rowStreams(1, 1).count();                        // returns 0 (empty range)
     *
     * matrix.rowStreams(0, 4);                                // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @return a stream of row streams for the specified range
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount}, or {@code fromRowIndex > toRowIndex}
     */
    public abstract RS rowStreams(int fromRowIndex, int toRowIndex) throws IndexOutOfBoundsException;

    /**
     * Returns a stream of column streams.
     * Each element in the outer stream is a stream representing one column of the matrix.
     * This allows for per-column processing using stream operations.
     *
     * <p>This is equivalent to calling {@code columnStreams(0, columnCount)}. Each inner stream
     * reads the selected column from the current row order. Reversing the rows before reading a
     * column therefore changes the order in which its values are observed.</p>
     *
     * <p>This yields one stream per column. To instead stream the elements of a single column as one
     * flat stream, use {@link #columnMajorStream(int, int) columnMajorStream(columnIndex, columnIndex + 1)}.
     * Each non-empty inner stream reads lazily from this matrix's live backing storage, so mutations
     * made before an element is consumed are visible to the stream. For a matrix with zero rows
     * ({@code 0 x N}), the outer stream still yields one empty inner stream per column.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.columnStreams().count();                         // returns 2 (one inner stream per column)
     *
     * // Average each column into a list
     * List<Double> colAvgs = matrix.columnStreams().map(s -> s.average().orElse(0)).toList();
     * colAvgs.get(0);                                         // returns 2.0 (avg of column [1.0, 3.0])
     * colAvgs.get(1);                                         // returns 3.0 (avg of column [2.0, 4.0])
     *
     * DoubleMatrix empty = DoubleMatrix.wrap(new double[0][0]);
     * empty.columnStreams().count();                          // returns 0
     * }</pre>
     *
     * @return a stream of column streams
     * @see #columnMajorStream(int, int)
     */
    public abstract RS columnStreams();

    /**
     * Returns a stream of column streams for a range of columns.
     * Each element in the outer stream is a stream representing one column of the matrix
     * within the specified range.
     *
     * <p>Each non-empty inner stream reads lazily from this matrix's live backing storage, so mutations
     * made before an element is consumed are visible to the stream. For a matrix with zero rows
     * ({@code 0 x N}), the outer stream still yields one empty inner stream per column in
     * {@code [fromColumnIndex, toColumnIndex)}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3, 4, 5}, {6, 7, 8, 9, 10}, {11, 12, 13, 14, 15}});
     *
     * // Process columns 2 through 4
     * matrix.columnStreams(2, 5).count();                     // returns 3 (one inner stream per selected column)
     * List<Integer> colSums = matrix.columnStreams(2, 5).map(s -> s.sum()).toList();
     * colSums.get(0);                                         // returns 24 (column 2: 3 + 8 + 13)
     *
     * matrix.columnStreams(2, 2).count();                     // returns 0 (empty range)
     *
     * matrix.columnStreams(0, 6);                             // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * }</pre>
     *
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a stream of column streams for the specified range
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     */
    public abstract RS columnStreams(int fromColumnIndex, int toColumnIndex) throws IndexOutOfBoundsException;

    /**
     * Calls the action once with this matrix, including when it is empty. The action can
     * modify the matrix. Any changes it makes before throwing remain visible.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     *
     * // Capture a value via side effect
     * int[] holder = new int[1];
     * matrix.accept(m -> holder[0] = m.rowCount() * m.columnCount());
     * int elementCount = holder[0];                           // 4
     *
     * // Modify matrix elements in place
     * matrix.accept(m -> { for (int i = 0; i < m.rowCount(); i++) m.set(i, 0, 0); });   // zero the first column
     * matrix.get(0, 0);                                                                 // returns 0
     * matrix.get(1, 0);                                                                 // returns 0
     *
     * // A non-empty matrix passes a validation guard without throwing
     * matrix.accept(m -> { if (m.isEmpty()) throw new IllegalStateException(); });   // no exception
     *
     * matrix.accept((Throwables.Consumer<IntMatrix, RuntimeException>) null);   // throws IllegalArgumentException (null action)
     * }</pre>
     *
     * @param <E> the type of exception that the action might throw
     * @param action the consumer action to perform on this matrix
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action.accept(this)} throws
     */
    @SuppressWarnings("unchecked")
    public <E extends Exception> void accept(final Throwables.Consumer<? super M, E> action) throws IllegalArgumentException, E {
        N.checkArgNotNull(action, cs.action);

        action.accept((M) this);
    }

    /**
     * Calls the function once with this matrix, including when it is empty, and returns
     * its result. The function receives the same mutable instance as {@link #accept(Throwables.Consumer)}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * long count = matrix.apply(AbstractMatrix::elementCount);               // count == 6L
     * matrix.apply(m -> "Matrix " + m.rowCount() + "x" + m.columnCount());   // returns "Matrix 2x3"
     *
     * // Transform matrix into a different representation
     * matrix.apply(IntMatrix::flatten).size();               // returns 6
     *
     * matrix.apply((Throwables.Function<IntMatrix, Long, RuntimeException>) null);   // throws IllegalArgumentException (null mapper)
     * }</pre>
     *
     * @param <R> the result type of the function
     * @param <E> the type of exception that the function might throw
     * @param mapper the function to apply to this matrix
     * @return the result of applying the function to this matrix, which may be {@code null} if {@code mapper} returns {@code null}
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper.apply(this)} throws
     */
    @MayReturnNull
    @SuppressWarnings("unchecked")
    public <R, E extends Exception> R apply(final Throwables.Function<? super M, R, E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        return mapper.apply((M) this);
    }

    /**
     * Appends this matrix's formatted, multi-line rendering to the given {@code output}.
     *
     * <p>This is the non-printing counterpart of {@link #println()}: the same row-per-line rendering
     * (for example {@code "[1, 2]\n[3, 4]"}) is written to {@code output} instead of standard output,
     * with no trailing line separator added. To capture the rendering as a {@code String}, pass a
     * {@link StringBuilder}.</p>
     *
     * <p>A zero-row matrix ({@code 0 x 0} or {@code 0 x N}) appends {@code "[]"}, while an {@code N x 0}
     * matrix appends {@code N} empty bracketed rows ({@code "[]"}) separated by {@code "\n"}. Primitive
     * elements use their standard string representation except {@link CharMatrix}, which quotes and
     * Java-escapes each code unit (for example {@code ['a', '\n']}). Object matrices use
     * {@link N#toString(Object)} for ordinary cells. Reference arrays are rendered by content
     * without recursion, using {@code [...]} for each reference to an enclosing array.</p>
     *
     * <p>An object matrix is appended cell by cell. If a cell fails to render, the preceding
     * cells and the opening bracket or separator for the failing cell have already been written.
     * Even nested array cells are formatted completely before their text is appended.</p>
     *
     * <p>A primitive matrix's rendering reaches an {@code output} other than
     * a {@link StringBuilder} a few thousand characters at a time, so an {@code output} that fails part way may have
     * received less than had been rendered.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * StringBuilder sb = new StringBuilder();
     * matrix.appendTo(sb);                                     // sb.toString() is "[1, 2]\n[3, 4]"
     * }</pre>
     *
     * @param output the destination to append the rendering to; must not be {@code null}
     * @throws IllegalArgumentException if {@code output} is {@code null}
     * @throws UncheckedIOException if {@code output} throws an {@link IOException} while appending
     * @throws RuntimeException if rendering an element or calling {@code output.append} throws an unchecked exception
     * @see #println()
     */
    public void appendTo(final Appendable output) throws IllegalArgumentException, UncheckedIOException, RuntimeException {
        N.checkArgNotNull(output, cs.output);

        try {
            if (rowCount == 0) {
                output.append("[]");
                return;
            }

            if (output instanceof StringBuilder sb) {
                final long chars = minimumRenderingLength(true);
                if (this instanceof Matrix<?> matrix) {
                    matrix.appendRows(sb, chars);
                } else {
                    reserveAdditional(sb, chars);
                    appendPrimitiveRows(sb, ARRAY_PRINT_SEPARATOR, null);
                }
                return;
            }

            if (this instanceof Matrix<?> matrix) {
                matrix.appendRowsTo(output);
            } else {
                // Primitive cells cannot fail to render, so they are staged in bounded chunks: one Appendable call per
                // cell and separator (each synchronized on a StringWriter or PrintStream) made a 1000 x 1000 matrix
                // about 1.8-1.9x slower to append to a StringWriter, and 12-24x slower to a PrintStream.
                final StringBuilder chunk = new StringBuilder(Math.min(APPEND_CHUNK_CHARS + 64, estimateStringCapacity(rowCount, elementCount, 8)));
                appendPrimitiveRows(chunk, ARRAY_PRINT_SEPARATOR, output);
                if (!chunk.isEmpty()) {
                    output.append(chunk.toString());
                }
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Estimates an initial {@link StringBuilder} capacity for formatting a matrix, capped to avoid
     * integer overflow or excessive upfront allocation on huge matrices.
     *
     * @param rowCount the number of rows
     * @param elementCount the total number of elements
     * @param charsPerElement an approximate average character width per element including separators
     * @return a non-negative initial capacity estimate
     */
    static int estimateStringCapacity(final int rowCount, final long elementCount, final int charsPerElement) {
        if (rowCount <= 0) {
            return 2;
        }

        final int maxCapacity = 1 << 24;

        if (elementCount <= 0 || charsPerElement <= 0) {
            return (int) Math.min(maxCapacity, 4L + rowCount * 4L);
        }

        // Cap at 16 Mi chars (~16-32 MB) before multiplying so huge elementCount * charsPerElement cannot overflow long.
        if (rowCount >= (maxCapacity >>> 2) || elementCount >= maxCapacity) {
            return maxCapacity;
        }

        final long estimate = 4L + rowCount * 4L + elementCount * charsPerElement;
        return (int) Math.min(maxCapacity, estimate);
    }

    /** Grow only for characters we know will be written. Even a valid matrix may be too large for one string. */
    static void reserveAdditional(final StringBuilder sb, final long chars) {
        if (chars > 0 && chars <= Integer.MAX_VALUE - sb.length()) {
            sb.ensureCapacity(sb.length() + (int) chars);
        }
    }

    /** Bound initial allocation for large matrices and avoid reserving space for unknown cell text. */
    final int renderingCapacity(final boolean multiline) {
        return (int) Math.min(1 << 24, minimumRenderingLength(multiline));
    }

    /** Counts only the characters guaranteed to appear, including brackets and separators. */
    private long minimumRenderingLength(final boolean multiline) {
        if (rowCount == 0) {
            return 2;
        }

        if (elementCount > Integer.MAX_VALUE) {
            // Even the separators alone exceed a Java string. Avoid overflowing the product below.
            return Long.MAX_VALUE;
        }

        final int minChars;
        if (!elementType.isPrimitive()) {
            minChars = 0; // toString() may return an empty string.
        } else if (elementType == boolean.class) {
            minChars = 4; // true
        } else if (elementType == char.class || elementType == float.class || elementType == double.class) {
            minChars = 3; // 'x', 0.0 or NaN
        } else {
            minChars = 1;
        }

        // For a nonempty row the two brackets cost as much as one more ", " separator.
        final long rowsLength = columnCount == 0 ? 2L * rowCount : (minChars + 2L) * elementCount;
        return rowsLength + (multiline ? rowCount - 1L : 2L * rowCount);
    }

    /** Renders primitive matrices with the same typed loops and character escaping as {@link #appendTo(Appendable)}. */
    final String renderPrimitive(final boolean multiline) {
        if (rowCount == 0) {
            return "[]";
        }

        final StringBuilder sb = Objectory.createStringBuilder(renderingCapacity(multiline));

        try {
            if (!multiline) {
                sb.append('[');
            }

            appendPrimitiveRows(sb, multiline ? ARRAY_PRINT_SEPARATOR : ", ", null);

            if (!multiline) {
                sb.append(']');
            }

            return sb.toString();
        } finally {
            Objectory.recycle(sb);
        }
    }

    /** Flush a staged primitive rendering after this many characters, at the next cell or empty row. */
    private static final int APPEND_CHUNK_CHARS = 8192;

    /**
     * Appends primitive rows without boxing or per-row type dispatch. With a non-null sink,
     * the builder is a bounded staging buffer. Otherwise it is the destination itself.
     */
    private void appendPrimitiveRows(final StringBuilder sb, final String rowSeparator, final Appendable sink) {
        if (columnCount == 0) {
            // No cells will be visited, so check for a full chunk after each empty row.
            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    sb.append(rowSeparator);
                }

                sb.append("[]");
                flushIfFull(sb, sink);
            }
            return;
        }

        switch (a) {
            case int[][] rows -> {
                for (int i = 0; i < rowCount; i++) {
                    if (i > 0) {
                        sb.append(rowSeparator);
                    }
                    appendRow(sb, rows[i], sink);
                }
            }
            case long[][] rows -> {
                for (int i = 0; i < rowCount; i++) {
                    if (i > 0) {
                        sb.append(rowSeparator);
                    }
                    appendRow(sb, rows[i], sink);
                }
            }
            case double[][] rows -> {
                for (int i = 0; i < rowCount; i++) {
                    if (i > 0) {
                        sb.append(rowSeparator);
                    }
                    appendRow(sb, rows[i], sink);
                }
            }
            case float[][] rows -> {
                for (int i = 0; i < rowCount; i++) {
                    if (i > 0) {
                        sb.append(rowSeparator);
                    }
                    appendRow(sb, rows[i], sink);
                }
            }
            case boolean[][] rows -> {
                for (int i = 0; i < rowCount; i++) {
                    if (i > 0) {
                        sb.append(rowSeparator);
                    }
                    appendRow(sb, rows[i], sink);
                }
            }
            case byte[][] rows -> {
                for (int i = 0; i < rowCount; i++) {
                    if (i > 0) {
                        sb.append(rowSeparator);
                    }
                    appendRow(sb, rows[i], sink);
                }
            }
            case short[][] rows -> {
                for (int i = 0; i < rowCount; i++) {
                    if (i > 0) {
                        sb.append(rowSeparator);
                    }
                    appendRow(sb, rows[i], sink);
                }
            }
            case char[][] rows -> {
                for (int i = 0; i < rowCount; i++) {
                    if (i > 0) {
                        sb.append(rowSeparator);
                    }
                    appendRow(sb, rows[i], sink, true);
                }
            }
            default -> throw new AssertionError("Expected a primitive matrix");
        }
    }

    /**
     * Reuse the unboxed row writers for array-valued cells. A char[] within a
     * reference matrix follows Arrays.deepToString, while CharMatrix quotes and
     * escapes its individual code units.
     */
    static void appendPrimitiveArray(final StringBuilder sb, final Object array) {
        switch (array) {
            case int[] row -> appendRow(sb, row, null);
            case long[] row -> appendRow(sb, row, null);
            case double[] row -> appendRow(sb, row, null);
            case float[] row -> appendRow(sb, row, null);
            case boolean[] row -> appendRow(sb, row, null);
            case byte[] row -> appendRow(sb, row, null);
            case short[] row -> appendRow(sb, row, null);
            case char[] row -> appendRow(sb, row, null, false);
            default -> throw new AssertionError("Expected a primitive array");
        }
    }

    private static void appendRow(final StringBuilder sb, final int[] values, final Appendable sink) {
        sb.append('[');
        for (int j = 0; j < values.length; j++) {
            if (j > 0) {
                sb.append(", ");
            }

            sb.append(values[j]);
            flushIfFull(sb, sink);
        }
        sb.append(']');
    }

    private static void appendRow(final StringBuilder sb, final long[] values, final Appendable sink) {
        sb.append('[');
        for (int j = 0; j < values.length; j++) {
            if (j > 0) {
                sb.append(", ");
            }

            sb.append(values[j]);
            flushIfFull(sb, sink);
        }
        sb.append(']');
    }

    private static void appendRow(final StringBuilder sb, final double[] values, final Appendable sink) {
        sb.append('[');
        for (int j = 0; j < values.length; j++) {
            if (j > 0) {
                sb.append(", ");
            }
            // JDK 25 reserves 24 characters for a double and 15 for a float before formatting.
            // Near the end, append the actual text to avoid doubling an exactly sized buffer.
            if (sb.capacity() - sb.length() < 24) {
                sb.append(Double.toString(values[j]));
            } else {
                sb.append(values[j]);
            }
            flushIfFull(sb, sink);
        }
        sb.append(']');
    }

    private static void appendRow(final StringBuilder sb, final float[] values, final Appendable sink) {
        sb.append('[');
        for (int j = 0; j < values.length; j++) {
            if (j > 0) {
                sb.append(", ");
            }
            if (sb.capacity() - sb.length() < 15) {
                sb.append(Float.toString(values[j]));
            } else {
                sb.append(values[j]);
            }
            flushIfFull(sb, sink);
        }
        sb.append(']');
    }

    private static void appendRow(final StringBuilder sb, final boolean[] values, final Appendable sink) {
        sb.append('[');
        for (int j = 0; j < values.length; j++) {
            if (j > 0) {
                sb.append(", ");
            }

            sb.append(values[j]);
            flushIfFull(sb, sink);
        }
        sb.append(']');
    }

    private static void appendRow(final StringBuilder sb, final byte[] values, final Appendable sink) {
        sb.append('[');
        for (int j = 0; j < values.length; j++) {
            if (j > 0) {
                sb.append(", ");
            }

            sb.append(values[j]);
            flushIfFull(sb, sink);
        }
        sb.append(']');
    }

    private static void appendRow(final StringBuilder sb, final short[] values, final Appendable sink) {
        sb.append('[');
        for (int j = 0; j < values.length; j++) {
            if (j > 0) {
                sb.append(", ");
            }

            sb.append(values[j]);
            flushIfFull(sb, sink);
        }
        sb.append(']');
    }

    private static void appendRow(final StringBuilder sb, final char[] values, final Appendable sink, final boolean quoteChars) {
        sb.append('[');
        for (int j = 0; j < values.length; j++) {
            if (j > 0) {
                sb.append(", ");
            }

            if (quoteChars) {
                CharMatrix.appendEscapedChar(sb, values[j]);
            } else {
                sb.append(values[j]);
            }
            flushIfFull(sb, sink);
        }
        sb.append(']');
    }

    private static void flushIfFull(final StringBuilder chunk, final Appendable sink) {
        if (sink != null && chunk.length() >= APPEND_CHUNK_CHARS) {
            // An Appendable can keep the CharSequence, so hand it an immutable copy.
            try {
                sink.append(chunk.toString());
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
            chunk.setLength(0);
        }
    }

    /**
     * Prints this matrix to standard output in a formatted, human-readable manner.
     * Each concrete implementation renders the values of its own element type.
     * This method is primarily intended for debugging and logging purposes.
     *
     * <p>Every matrix type shares the same layout: one row per line, each row rendered as its elements
     * separated by {@code ", "} and enclosed in square brackets; a zero-row matrix prints {@code "[]"}.
     * Values are not padded, so columns are not aligned. Only the per-element rendering differs:
     * <ul>
     *   <li>Primitive matrices display each element's natural string form (for example {@code 1} for
     *       {@code int}, {@code 1.0} for {@code double}, {@code true} for {@code boolean})</li>
     *   <li>{@link CharMatrix} is the exception: each code unit is quoted and Java-escaped, so a row
     *       renders as {@code ['a', 'b']}, and a newline renders as a quoted two-character escape
     *       ({@code \n} between single quotes)</li>
     *   <li>Object matrices use {@link N#toString(Object)} for ordinary values. A {@code null} cell
     *       renders as {@code "null"}. Primitive arrays use the corresponding {@link java.util.Arrays}
     *       formatting, including unquoted characters in a {@code char[]}. Reference arrays are traversed without
     *       recursion, with {@code [...]} marking each reference to an enclosing array within the cell</li>
     * </ul>
     *
     * <p>Output is written to {@code System.out} followed by the platform line separator.
     * Large primitive matrices are written in bounded chunks within a single
     * {@link PrintStream#format(String, Object...) format} call on a standard {@link PrintStream}.
     * Object matrices finish rendering before printing, so a failing element leaves no partial
     * output. Use {@link #appendTo(Appendable)} to omit the trailing separator.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.println();                                        // prints "[1, 2]\n[3, 4]"
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{1, 2, 3}});
     * single.println();                                        // prints "[1, 2, 3]"
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.println();                                         // prints "[]"
     *
     * IntMatrix rowsNoCols = IntMatrix.wrap(new int[2][0]);
     * rowsNoCols.println();                                    // prints "[]\n[]" (two empty rows)
     * }</pre>
     *
     * @throws RuntimeException if rendering an element or writing to {@code System.out} throws an unchecked exception
     * @see #appendTo(Appendable)
     */
    public void println() throws RuntimeException {
        final PrintStream out = System.out;
        if (elementType.isPrimitive() && minimumRenderingLength(true) >= APPEND_CHUNK_CHARS && out.getClass() == PrintStream.class) {
            // A plain PrintStream can use a private lock (e.g. JDK 21). Let the stream hold its
            // own lock across every chunk and the newline. Keep user-defined rendering outside it.
            out.format("%s%n", (Formattable) (formatter, flags, width, precision) -> appendTo(formatter.out()));
        } else {
            out.println(toMultilineString());
        }
    }

    /**
     * Renders this matrix as a multi-line string (one row per line, e.g. {@code "[1, 2]\n[3, 4]"}); a
     * zero-row matrix renders {@code "[]"}. Supplies the rendering for {@link #println()}.
     *
     * @return the formatted multi-line representation of this matrix
     * @throws RuntimeException if rendering an element invokes a {@code toString()} method that throws
     */
    abstract String toMultilineString() throws RuntimeException;

    /**
     * Estimates the byte width of one cell for sizing parallel column bands. Reference matrices use
     * four bytes as a conservative estimate, since JVM reference sizes vary. Wider bands reduce
     * false sharing between worker threads.
     *
     * @return the element width in bytes ({@code 1}, {@code 2}, {@code 4}, or {@code 8})
     */
    abstract int elementBytes();

    /**
     * Returns the length of the given row array.
     * This abstract method must be implemented by concrete subclasses to return the length
     * of their specific array type (e.g., {@code int[]}, {@code double[]}, or {@code Object[]}).
     *
     * @param row the row array whose length is to be determined; may be {@code null}
     * @return the length of the array, or {@code 0} if {@code row} is {@code null}
     */
    abstract int length(A row);

    /**
     * Validates that the specified row index is within the bounds of this matrix (range {@code [0, rowCount)}).
     * This is a helper method used internally to enforce index validity before row access or mutation.
     *
     * @param rowIndex the row index to validate (must be in range [0, rowCount))
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     */
    void checkRowIndex(final int rowIndex) throws IndexOutOfBoundsException {
        if (rowIndex < 0 || rowIndex >= rowCount) {
            throw new IndexOutOfBoundsException(formatMsg(MSG_ROW_INDEX_OUT_OF_BOUNDS, rowIndex, rowCount));
        }
    }

    /**
     * Validates that the specified column index is within the bounds of this matrix (range {@code [0, columnCount)}).
     * This is a helper method used internally to enforce index validity before column access or mutation.
     *
     * @param columnIndex the column index to validate (must be in range [0, columnCount))
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    void checkColumnIndex(final int columnIndex) throws IndexOutOfBoundsException {
        if (columnIndex < 0 || columnIndex >= columnCount) {
            throw new IndexOutOfBoundsException(formatMsg(MSG_COLUMN_INDEX_OUT_OF_BOUNDS, columnIndex, columnCount));
        }
    }

    /**
     * Validates that the specified row and column indices are within the bounds of this matrix.
     * This is a helper method used internally to enforce index validity before element access
     * or neighbor lookup operations.
     *
     * @param rowIndex the row index to validate (must be in range [0, rowCount))
     * @param columnIndex the column index to validate (must be in range [0, columnCount))
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0 || rowIndex >= rowCount()}, or
     *         {@code columnIndex < 0 || columnIndex >= columnCount()}
     */
    void checkRowColumnIndex(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowIndex(rowIndex);
        checkColumnIndex(columnIndex);
    }

    /**
     * An identity-keyed index of positions in a fixed outer array of rows, used by the duplicate-row
     * scan and the aliasing snapshot of {@code copyFrom}.
     *
     * <p>It stores {@code position + 1} in an open-addressing {@code int[]} table (0 marks an empty slot)
     * instead of an {@code IdentityHashMap<A, Integer>}, which boxes an {@code Integer} and holds a key
     * and a value reference per row: on a {@code 300000 x 2} wrap the map made the scan about 3.5x
     * slower and several times larger. The power-of-two table is at most two thirds full, leaving
     * space for linear probing. Above {@link #MAX_TABLE_CAPACITY} entries the index switches to
     * a chained layout with {@link #MAX_CHAINED_BUCKET_COUNT} bucket heads and one {@code int}
     * link per position. This supports any number of entries an array can index.</p>
     */
    static final class RowIdentityIndex {
        /** Conservative upper bound on open addressing so the rounded table length fits in an int. */
        static final int MAX_TABLE_CAPACITY = 1 << 29;

        /** The bucket count of the chained layout: the largest power-of-two {@code int[]} length. */
        static final int MAX_CHAINED_BUCKET_COUNT = 1 << 30;

        /** The outer array whose row identities are indexed. */
        private final Object[] rows;

        /** Open-addressing slots or chained bucket heads storing {@code position + 1} ({@code 0} means empty). */
        private final int[] table;

        /** Unsigned right-shift count mapping a 32-bit Fibonacci product into {@code [0, table.length)}. */
        private final int shift;

        /** Next-entry links ({@code position + 1}) for the chained layout, or {@code null} when open-addressed. */
        private final int[] next;

        /**
         * Creates an identity index sized automatically for up to {@code capacity} entries.
         *
         * @param rows the outer array whose positions are indexed; its elements must not change while this index is used
         * @param capacity the maximum number of positions that will be added; must be at least 1
         * @throws IllegalArgumentException if {@code rows} is {@code null} or {@code capacity < 1}
         */
        RowIdentityIndex(final Object[] rows, final int capacity) throws IllegalArgumentException {
            // An IdentityHashMap cannot serve as the large-input layout: it holds at most 2^29 - 1 entries and then
            // throws IllegalStateException("Capacity exhausted."), which is exactly the range this branch must cover.
            this(rows, capacity, capacity <= MAX_TABLE_CAPACITY ? 0 : MAX_CHAINED_BUCKET_COUNT);
        }

        /**
         * Creates an identity index using either open addressing or explicit power-of-two bucket chaining.
         *
         * @param rows the outer array whose positions are indexed; its elements must not change while this index is used
         * @param capacity the maximum number of positions that will be added; must be at least 1
         * @param chainedBucketCount {@code 0} for the open-addressing layout sized by {@code capacity} (automatically
         *        falling back to {@link #MAX_CHAINED_BUCKET_COUNT} if {@code capacity > MAX_TABLE_CAPACITY}), or a power
         *        of two of at least 2 selecting the chained layout with that many buckets (tests use small counts to force
         *        long chains); a single bucket would need a 32-bit shift, which Java masks to no shift at all
         * @throws IllegalArgumentException if {@code rows} is {@code null}, {@code capacity < 1}, or {@code chainedBucketCount}
         *         is neither {@code 0} nor a power of two {@code >= 2}
         */
        RowIdentityIndex(final Object[] rows, final int capacity, final int chainedBucketCount) throws IllegalArgumentException {
            N.checkArgNotNull(rows, "rows");
            N.checkArgument(capacity >= 1, "capacity must be at least 1, but got: {}", capacity);
            this.rows = rows;

            // Apply the same capacity guard to callers that explicitly request open addressing.
            final int effectiveChainedBuckets = chainedBucketCount == 0 && capacity > MAX_TABLE_CAPACITY ? MAX_CHAINED_BUCKET_COUNT : chainedBucketCount;

            if (effectiveChainedBuckets == 0) {
                // Round up 1.5 slots per entry. Rounding up twice the count would waste
                // half the table just above a power of two (e.g. 300,000 rows).
                final int minSlots = capacity + Math.ceilDiv(capacity, 2);
                table = new int[Integer.highestOneBit(minSlots - 1) << 1];
                next = null;
            } else {
                N.checkArgument(effectiveChainedBuckets >= 2 && Integer.bitCount(effectiveChainedBuckets) == 1,
                        "chainedBucketCount must be 0 or a power of two >= 2, but got: {}", effectiveChainedBuckets);
                table = new int[effectiveChainedBuckets];
                next = new int[rows.length]; // next[position] = 1 + the position added before it to the same bucket, 0 ends the chain
            }

            shift = Integer.numberOfLeadingZeros(table.length - 1);
        }

        /**
         * Indexes {@code rows[position]} unless an identical row is already indexed.
         *
         * <p>Callers should add at most the {@code capacity} distinct entries specified at construction.</p>
         *
         * @param position the position in {@code rows} to index; must be within {@code [0, rows.length)}
         * @return the position of an already indexed row that is the same object, or {@code -1} if the position was added
         * @throws IllegalStateException if the open-addressing table has no free slot
         */
        int add(final int position) {
            final Object row = rows[position];

            if (next != null) {
                final int bucket = slotOf(row);
                final int indexed = indexInChain(table[bucket], row);

                if (indexed < 0) {
                    next[position] = table[bucket];
                    table[bucket] = position + 1;
                }

                return indexed;
            }

            final int mask = table.length - 1;

            // A failed probe must terminate even if a caller underestimated the number of entries.
            final int start = slotOf(row);
            int slot = start;

            do {
                final int entry = table[slot];

                if (entry == 0) {
                    table[slot] = position + 1;
                    return -1;
                } else if (rows[entry - 1] == row) {
                    return entry - 1;
                }

                slot = (slot + 1) & mask;
            } while (slot != start);

            throw new IllegalStateException("Row identity table is full");
        }

        /**
         * Returns the indexed position holding {@code row} itself, or {@code -1} if there is none.
         *
         * @param row the row to look up; may be {@code null}
         * @return the indexed position of {@code row}, or {@code -1}
         */
        int indexOf(final Object row) {
            if (next != null) {
                return indexInChain(table[slotOf(row)], row);
            }

            final int mask = table.length - 1;
            final int start = slotOf(row);
            int slot = start;

            do {
                final int entry = table[slot];

                if (entry == 0) {
                    return -1;
                } else if (rows[entry - 1] == row) {
                    return entry - 1;
                }

                slot = (slot + 1) & mask;
            } while (slot != start);

            return -1;
        }

        /**
         * Searches a bucket chain for {@code row} by object identity.
         *
         * @param head the bucket head ({@code position + 1}, or {@code 0} when empty)
         * @param row the target row reference
         * @return the indexed position holding {@code row}, or {@code -1} if absent
         */
        private int indexInChain(final int head, final Object row) {
            for (int entry = head; entry != 0; entry = next[entry - 1]) {
                if (rows[entry - 1] == row) {
                    return entry - 1;
                }
            }

            return -1;
        }

        /**
         * Maps {@code row}'s identity hash code into {@code [0, table.length)}.
         *
         * @param row the row reference to hash; may be {@code null}
         * @return the initial table slot or bucket index
         */
        private int slotOf(final Object row) {
            // Fibonacci hashing: the multiply spreads identity hash codes, which may be clustered, over the top bits.
            return (System.identityHashCode(row) * 0x9E3779B9) >>> shift;
        }
    }

}
