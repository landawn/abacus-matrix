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
import java.io.StringWriter;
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
 * The common base class for mutable, rectangular matrices of primitive and reference values.
 *
 * <h2>Storage and shape</h2>
 *
 * <p>Row and column indexes start at zero. Row and column ranges include the start and
 * exclude the end. Each row is a distinct, non-null array of the same length.
 * The {@code View} suffix signals live storage, as in {@link #rowView(int)}.
 * {@link #unsafeBackingArray()} copies the outer array and shares the rows. Methods with
 * the {@code Copy} suffix, such as {@link #rowCopy(int)}, {@link #columnCopy(int)} and
 * {@link #mainDiagonalCopy()}, return independent arrays. {@link #flatten()} and {@link #copy()}
 * also provide independent cell storage. For a {@link Matrix} these copies still share the
 * referenced objects. A primitive {@code 0 x 0} result uses the result type's shared
 * empty instance.</p>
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
 * <p>Element streams read live storage. A flat stream follows coordinates, so a vertical
 * flip can change which row it reads next. An inner stream already obtained from
 * {@link #rowStreams()} follows its selected row array across the flip. For a stable
 * snapshot, stream a {@link #copy()} or use {@link #rowCopy(int)} for a single row.
 * Coordinate streams such as {@link #rowMajorPoints()} need only the dimensions.</p>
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
     * instead of allocating a {@link RowIdentityIndex}. {@code copyFrom} applies the same limit when it
     * looks for source rows that are also destination rows.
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
     * Returns whether the supplied dimensions and right-hand operand size meet the thresholds
     * for cache-blocked integral matrix multiplication. Sequential callers pass the actual dimensions.
     * Parallel callers check for at least 32 rows in a block, then pass {@code max(blockRows, 64)}
     * so the 64-element minimum applies only to the inner dimension and block width. The size check
     * counts only the right-hand columns used by the block.
     *
     * <p>While the right-hand matrix stays cache-resident, the plain i-k-j loop, with its longer vectorized {@code j}
     * runs, is faster; tiling only wins once it outgrows the cache, at a size each kernel measures for itself.</p>
     *
     * @param rowCount the actual row count or the adjusted count for a parallel block
     * @param innerCount the shared inner dimension
     * @param resultColumnCount the number of columns in the result or block
     * @param minDimension the minimum for each supplied dimension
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
                final int firstRowLength = length(requireRow(validatedRows[0], 0));
                resolvedColumnCount = inferColumns ? firstRowLength : explicitColumnCount;
                if (firstRowLength != resolvedColumnCount) {
                    throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, resolvedColumnCount, 0, firstRowLength));
                }

                // Validate the private snapshot, since the caller can replace entries in its own array.
                RowIdentityIndex seenRows = null;
                for (int i = 1; i < len; i++) {
                    final int rowLength = length(requireRow(validatedRows[i], i));
                    if (rowLength != resolvedColumnCount) {
                        throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, resolvedColumnCount, i, rowLength));
                    }

                    seenRows = checkRowIdentity(validatedRows, i, seenRows);
                }
            }
        }

        this.a = validatedRows;
        this.elementType = elementType;
        rowCount = validatedRows.length;
        columnCount = resolvedColumnCount;
        elementCount = (long) resolvedColumnCount * rowCount;
    }

    /**
     * Checks one row of a private snapshot, in index order starting at row 1.
     * Returns the identity index to pass to the next check, or null during the initial scan.
     */
    static RowIdentityIndex checkRowIdentity(final Object[] rows, final int index, RowIdentityIndex seenRows) {
        // Delay the full-size table until a small prefix has passed validation. A malformed
        // second row should not require hashing or allocating space for millions of rows.
        if (index == SMALL_ROW_IDENTITY_SCAN_LIMIT) {
            seenRows = new RowIdentityIndex(rows, rows.length);
            for (int i = 0; i < index; i++) {
                seenRows.add(i);
            }
        }

        final int firstIndex = seenRows == null ? lastIndexOfRow(rows, rows[index], 0, index) : seenRows.add(index);
        if (firstIndex >= 0) {
            throw new IllegalArgumentException(formatMsg(MSG_DUPLICATE_ROW, index, firstIndex));
        }

        return seenRows;
    }

    /** Validates the row reference already read by a constructor or converting factory. */
    static <R> R requireRow(final R row, final int index) {
        if (row == null) {
            throw new IllegalArgumentException("Row " + index + " cannot be null");
        }
        return row;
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
        final int columns = java.lang.reflect.Array.getLength(requireRow(rows[0], 0));
        for (int i = 1; i < rows.length; i++) {
            final int length = java.lang.reflect.Array.getLength(requireRow(rows[i], i));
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

        // Prepare and copy the rows in one pass, since a short saved prefix also needs its original
        // row for the suffix. The pass uses a private row table if the copy would overwrite unread
        // entries of the source array, or if it detects that the number of possible reads changed.
        // The latter only guards the read index. Callers must still leave the source unchanged.
        snapshotRows(source, destRowIndex, destColumnIndex, true);
    }

    /** Each destination row is written once, so the suffix beyond an earlier short write is still live. */
    private void copyRowsWithShortPrefixes(final A[] source, final A[] prepared, final int start, final int column, final int first, final int rows,
            final int columns) {
        for (int i = first; i < rows; i++) {
            final A row = prepared[i];
            final int count = Math.min(length(row), columns);
            if (count == 0) {
                continue;
            }

            // The target can be the source table itself, so read the original reference before writing.
            // Finish both parts in order since a covariant destination can reject a value in either part.
            final A original = source[i];
            final A target = a[start + i];
            System.arraycopy(row, 0, target, column, count);
            if (count < columns && row != original) {
                System.arraycopy(original, count, target, column + count, columns - count);
            }
        }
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
        if (first == 0 && shift == rows - 1 && source[rows - 1] == a[start] && copyReversedRows(source, start, column, rows, columns)) {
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

    // A reversal needs neither an identity index nor a cycle table. Check every pair
    // before writing, including the runtime row types so stores are safe in either order.
    private boolean copyReversedRows(final A[] source, final int start, final int column, final int rows, final int columns) {
        final int last = start + rows - 1;
        for (int i = 0; i < rows; i++) {
            if (source[i] != a[last - i] || a[start + i].getClass() != a[last - i].getClass()) {
                return false;
            }
        }

        // Use the private outer array after validation. The caller's table can itself be a destination row.
        final int chunkSize = Math.min(columns, MAX_ROW_COPY_CHUNK);
        final Object scratch = java.lang.reflect.Array.newInstance(elementType, chunkSize);
        for (int top = start, bottom = last; top < bottom; top++, bottom--) {
            // A positive column offset can overwrite the next chunk. Start at the right.
            for (int end = columns; end > 0;) {
                final int count = Math.min(end, chunkSize);
                final int from = end - count;
                System.arraycopy(a[top], from, scratch, 0, count);
                System.arraycopy(a[bottom], from, a[top], column + from, count);
                System.arraycopy(scratch, 0, a[bottom], column + from, count);
                end = from;
            }
        }
        if ((rows & 1) != 0 && column != 0) {
            final A middle = a[start + rows / 2];
            System.arraycopy(middle, 0, middle, column, columns);
        }
        return true;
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
     * Prepares the source rows for a bounded, top-to-bottom copy without copying them. Only tests
     * call this method, to check which rows are saved. {@code copyFrom} prepares and copies the rows
     * in one pass.
     *
     * <p>Only a read after a potentially overlapping write needs a saved prefix. Repeated reads
     * after that write share one prefix. Rows outside the copied range are ignored.</p>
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
     *         only the source rows that will be copied, with at-risk reads replaced by saved prefixes.
     *         A replacement shorter than the copy width uses the original row for its untouched suffix.
     *         Replacements have the full copy width if they were prepared from a private row table,
     *         since the caller cannot read the original rows from that table.
     * @throws IllegalArgumentException if source is {@code null} and this matrix has backing rows
     */
    final A[] snapshotRowsIfBackingRows(final A[] source, final int destRowIndex, final int destColumnIndex) throws IllegalArgumentException {
        return snapshotRows(source, destRowIndex, destColumnIndex, false);
    }

    /**
     * Prepares the source rows for an ordered copy, and copies them if requested. Uses a private copy
     * of the source array if the ordered copy would overwrite its unread entries.
     *
     * @param source source rows, possibly containing {@code null}; may itself be {@code null} only
     *        when this matrix has no rows
     * @param destRowIndex validated destination row index, inclusive
     * @param destColumnIndex validated destination column index, inclusive
     * @param copy {@code true} to copy the rows into this matrix, or {@code false} to only prepare them
     * @return {@code null} if {@code copy} is {@code true}, otherwise the source or saved prefixes to use
     *         with the original rows during a forward copy
     * @throws IllegalArgumentException if source is {@code null} and this matrix has backing rows
     */
    private A[] snapshotRows(final A[] source, final int destRowIndex, final int destColumnIndex, final boolean copy) throws IllegalArgumentException {
        if (a.length == 0) {
            return copy ? null : source;
        }

        N.checkArgNotNull(source, cs.source);
        final int copiedRows = Math.min(rowCount - destRowIndex, source.length);
        final int copiedColumns = columnCount - destColumnIndex;

        if (copiedRows <= 1 || copiedColumns == 0) {
            if (copy && copiedRows > 0 && copiedColumns > 0) {
                copyRowsForward(source, destRowIndex, destColumnIndex, copiedRows, copiedColumns);
            }
            return copy ? null : source;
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

        if (snapshot != null) {
            // Read only from the private table, since the copy overwrites the source array. The table
            // keeps the original rows, so a copy made here needs only short prefixes. A caller that
            // only prepares the rows does not get the table and needs full-width rows instead.
            return snapshotRowsWithPolicy(snapshot, destRowIndex, destColumnIndex, copiedRows, copiedColumns, copy, copy);
        }

        return snapshotRowsWithPolicy(source, destRowIndex, destColumnIndex, copiedRows, copiedColumns, true, copy);
    }

    /**
     * Prepares the rows of a source array whose unread entries the ordered copy does not overwrite,
     * and copies them if requested. Skips the snapshot if no write can change a later read.
     *
     * @param source the caller's source array or a private copy of it
     * @param destRowIndex first destination row
     * @param destColumnIndex first destination column
     * @param copiedRows number of rows to copy; at least two
     * @param copiedColumns number of columns that fit at the destination; must be positive
     * @param allowShortPrefixes {@code true} to save only up to the end of the write that puts a row at
     *        risk, or {@code false} to save the full copy width
     * @param copy {@code true} to copy the rows into this matrix, or {@code false} to only prepare them
     * @return {@code null} if {@code copy} is {@code true}, otherwise the source or saved prefixes to use
     *         with the original rows during a forward copy
     */
    private A[] snapshotRowsWithPolicy(final A[] source, final int destRowIndex, final int destColumnIndex, final int copiedRows, final int copiedColumns,
            final boolean allowShortPrefixes, final boolean copy) {
        // The source prefix [0, copiedColumns) is disjoint from every row write in this case.
        // The outer array above is different: its unread references can extend beyond that prefix.
        if (destColumnIndex >= copiedColumns) {
            if (copy) {
                copyRowsForward(source, destRowIndex, destColumnIndex, copiedRows, copiedColumns);
                return null;
            }
            return source;
        }

        if (copiedRows > SMALL_ROW_IDENTITY_SCAN_LIMIT && destRowIndex + copiedRows < rowCount) {
            // A contiguous slice moved up never overwrites an unread physical row. Row arrays
            // compare by identity, so this shallow range comparison needs no identity table.
            final int start = lastIndexOfRow(a, source[0], destRowIndex + 1, Math.min(destRowIndex + copiedRows, rowCount - copiedRows + 1));
            if (start >= 0 && java.util.Arrays.equals(a, start, start + copiedRows, source, 0, copiedRows)) {
                if (copy) {
                    copyRowsForward(source, destRowIndex, destColumnIndex, copiedRows, copiedColumns);
                    return null;
                }
                return source;
            }
        }

        if ((copy || destColumnIndex == 0) && repeatsOneRow(source, copiedRows)) {
            if (!copy) {
                return source;
            }
            if (destColumnIndex == 0 || length(source[0]) != columnCount) {
                copyRowsForward(source, destRowIndex, destColumnIndex, copiedRows, copiedColumns);
            } else {
                copyRepeatedRow(source[0], destRowIndex, destColumnIndex, copiedRows, copiedColumns);
            }
            return null;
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
            if (copy) {
                copyRowsForward(source, destRowIndex, destColumnIndex, copiedRows, copiedColumns);
                return null;
            }
            return source;
        }

        return snapshotRowReads(source, destRowIndex, destColumnIndex, firstWrite, lastCandidate, candidates, allowShortPrefixes, copy);
    }

    private static boolean repeatsOneRow(final Object[] source, final int rows) {
        final Object first = source[0];
        for (int i = rows - 1; i > 0; i--) {
            if (source[i] != first) {
                return false;
            }
        }
        return true;
    }

    private void copyRepeatedRow(final A row, final int start, final int column, final int rows, final int columns) {
        // A self-copy moves the original prefix intact to the right. Read it there for
        // the remaining destinations, keeping row order in case a narrower row rejects a value.
        int from = 0;
        for (int i = start; i < start + rows; i++) {
            System.arraycopy(row, from, a[i], column, columns);
            if (a[i] == row) {
                from = column;
            }
        }
    }

    /**
     * Saves the prefixes at risk between the first write and the last possible aliased read,
     * and copies the rows if requested.
     *
     * <p>If the source array is itself a destination row and writing that row could overwrite
     * unread row references, the caller must pass a private copy of the array. The caller can
     * use the original array if the write reaches only references already read, including the
     * current one.</p>
     *
     * <p>If this method detects a count mismatch while indexing possible reads, it retries
     * once with a private copy of the source array.</p>
     *
     * @param source source rows for the ordered copy
     * @param destRowIndex first destination row
     * @param destColumnIndex first destination column
     * @param firstWrite first source position that could change a destination row
     * @param lastCandidate last source position that could read an overwritten row
     * @param candidates number of such positions after the first write, including repeated reads
     * @param allowShortPrefixes {@code true} to save only up to the end of the write that puts a row at
     *        risk, or {@code false} to save the full copy width. A retry saves short prefixes only if it
     *        also copies the rows.
     * @param copy {@code true} to copy the rows into this matrix, or {@code false} to only prepare them
     * @return {@code null} if {@code copy} is {@code true}, otherwise the source or saved prefixes to use
     *         with the original rows during a forward copy
     */
    final A[] snapshotRowReads(final A[] source, final int destRowIndex, final int destColumnIndex, final int firstWrite, final int lastCandidate,
            final int candidates, final boolean allowShortPrefixes, final boolean copy) {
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
                // A copy made here reads the suffix after a short prefix from this table. A caller that
                // only prepares the rows does not get the table, and the changed source may no longer
                // hold the original row, so save full-width rows for it.
                final A[] stable = java.util.Arrays.copyOf(source, copiedRows);
                return snapshotRowsWithPolicy(stable, destRowIndex, destColumnIndex, copiedRows, copiedColumns, copy, copy);
            }
        }

        A[] snapshot = null;
        int firstShortPrefix = copiedRows;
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
                    final A saved = snapshot[lastRead];
                    snapshot[i] = saved;
                    // `row` has length == columnCount >= copiedColumns, so a shorter cached entry is
                    // always a saved short prefix from an earlier write to that backing row.
                    if (allowShortPrefixes && length(saved) < copiedColumns && i < firstShortPrefix) {
                        firstShortPrefix = i;
                    }
                }
            }

            final A target = a[destination];
            final int lastRead = reads == null ? lastIndexOfRow(source, target, scanStart, lastCandidate + 1) : reads.indexOf(target);
            if (lastRead > i) {
                if (snapshot == null) {
                    snapshot = java.util.Arrays.copyOf(source, copiedRows);
                }
                // A one-cell write to a wide row need not duplicate the entire row. Stop at the
                // write's end if the copy can still read the untouched suffix from the original row.
                final int written = Math.min(length(row), copiedColumns);
                final int prefix = allowShortPrefixes ? Math.min(copiedColumns, destColumnIndex + written) : copiedColumns;
                snapshot[lastRead] = copyArrayPrefix(target, prefix);
                if (prefix < copiedColumns && lastRead < firstShortPrefix) {
                    firstShortPrefix = lastRead;
                }
            }
        }

        final A[] prepared = snapshot == null ? source : snapshot;
        if (copy) {
            if (firstShortPrefix < copiedRows) {
                copyRowsForward(prepared, destRowIndex, destColumnIndex, firstShortPrefix, copiedColumns);
                copyRowsWithShortPrefixes(source, prepared, destRowIndex, destColumnIndex, firstShortPrefix, copiedRows, copiedColumns);
            } else {
                copyRowsForward(prepared, destRowIndex, destColumnIndex, copiedRows, copiedColumns);
            }
            return null;
        }
        return prepared;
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
     * <p>For a {@link Matrix}, this is the component type of a {@link #rowCopy(int)}.
     * A {@link #rowView(int)} can have a narrower component type if the matrix was
     * constructed without an explicit element type.</p>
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
     * Returns a new outer array containing this matrix's live rows in their current order.
     * Reordering or replacing entries in the returned array leaves the matrix unchanged.
     * Writing to a shared row changes the corresponding cell in both the array and the matrix.
     * A later {@link #flipVerticallyInPlace()} changes the matrix's row order while the
     * returned array keeps the order it had at the time of this call.
     *
     * <p>For a zero-row matrix, retain {@link #columnCount()} separately. The returned
     * array alone cannot distinguish {@code 0 x 0} from {@code 0 x N}. Use {@link #copy()}
     * for independent row storage that preserves both dimensions.</p>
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
     * @return a new array of length {@code rowCount}, with one live array of length {@code columnCount} per row
     * @see #rowView(int)
     * @see #rowCopy(int)
     */
    public A[] unsafeBackingArray() {
        return a.clone();
    }

    /**
     * Returns the live array backing the specified row.
     * Changes to the array are visible through the matrix and vice versa. After
     * {@link #flipVerticallyInPlace()}, the array backs the row at the reflected index.
     * Use {@link #rowCopy(int)} for an independent array.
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
     * @param rowIndex the row index (0-based)
     * @return the live row array of length {@code columnCount}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @see #rowCopy(int)
     * @see #unsafeBackingArray()
     */
    public abstract A rowView(int rowIndex) throws IndexOutOfBoundsException;

    /**
     * Returns a copy of the specified row in left-to-right order.
     * Replacing an entry in the returned array leaves the matrix unchanged.
     * For reference matrices, the array shares the referenced objects.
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
     * @param rowIndex the row index (0-based)
     * @return a new array of length {@code columnCount}, empty when there are no columns
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @see #rowView(int)
     * @see #columnCopy(int)
     */
    public abstract A rowCopy(int rowIndex) throws IndexOutOfBoundsException;

    /**
     * Returns a copy of the specified column in top-to-bottom order.
     * Replacing an entry in the returned array leaves the matrix unchanged.
     * For reference matrices, the array shares the referenced objects.
     *
     * <p>Each row has its own array, so a column spans multiple arrays. To traverse a single
     * column without copying it, use
     * {@link #columnMajorStream(int, int) columnMajorStream(columnIndex, columnIndex + 1)}.</p>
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
     * @param columnIndex the column index (0-based)
     * @return a new array of length {@code rowCount}, empty when there are no rows
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @see #rowCopy(int)
     * @see #rowView(int)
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
     * <p>Note: An empty matrix has zero elements. This includes shapes such as {@code 0 x 0},
     * {@code rowCount x 0}, and {@code 0 x columnCount}, so an empty matrix does not necessarily have zero rows.</p>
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
     * Returns a copy of this matrix with independent rows.
     * Replacing a cell in one matrix leaves the other matrix unchanged.
     * For reference matrices, the copy shares the referenced objects.
     * A primitive {@code 0 x 0} result uses its type's shared empty instance.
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
     * @return a matrix with the same shape and values as this matrix
     * @see #copyRows(int, int)
     * @see #copyColumns(int, int)
     * @see #copyRegion(int, int, int, int)
     */
    public abstract M copy();

    /**
     * Returns a copy of the rows in {@code [fromRowIndex, toRowIndex)}.
     * The result has independent rows and retains the column count even when the range is empty.
     * For reference matrices, the copy shares the referenced objects.
     * A primitive {@code 0 x 0} result uses its type's shared empty instance.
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
     * @return a matrix of shape {@code (toRowIndex - fromRowIndex) x columnCount}
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     * @see #copyColumns(int, int)
     * @see #copyRegion(int, int, int, int)
     */
    public abstract M copyRows(int fromRowIndex, int toRowIndex) throws IndexOutOfBoundsException;

    /**
     * Returns a copy of the columns in {@code [fromColumnIndex, toColumnIndex)}.
     * The result has independent rows and retains the row count even when the range is empty.
     * For reference matrices, the copy shares the referenced objects.
     * A primitive {@code 0 x 0} result uses its type's shared empty instance.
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
     * @return a matrix of shape {@code rowCount x (toColumnIndex - fromColumnIndex)}
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
     * @see #copyRows(int, int)
     * @see #copyRegion(int, int, int, int)
     */
    public M copyColumns(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        return copyRegion(0, rowCount, fromColumnIndex, toColumnIndex);
    }

    /**
     * Returns a copy of the rectangular region defined by the given row and column ranges.
     * The result has independent rows. An empty range sets only its own dimension to zero.
     * For reference matrices, the copy shares the referenced objects.
     * A primitive {@code 0 x 0} result uses its type's shared empty instance.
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
     * @return a matrix of shape {@code (toRowIndex - fromRowIndex) x (toColumnIndex - fromColumnIndex)}
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         {@code fromRowIndex > toRowIndex}, {@code fromColumnIndex < 0},
     *         {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     * @see #copyRows(int, int)
     * @see #copyColumns(int, int)
     */
    public abstract M copyRegion(int fromRowIndex, int toRowIndex, int fromColumnIndex, int toColumnIndex) throws IndexOutOfBoundsException;

    /**
     * Returns a copy of this matrix rotated 90 degrees clockwise.
     * The element at {@code (i, j)} appears at {@code (j, rowCount - 1 - i)} in the result.
     * The dimensions swap even for empty matrices, so {@code 0 x N} becomes {@code N x 0} and vice versa.
     * A primitive {@code 0 x 0} result uses its type's shared empty instance.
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
     * @return a matrix of shape {@code columnCount x rowCount} with independent rows
     * @see #rotate180()
     * @see #rotate270()
     * @see #transpose()
     */
    public abstract M rotate90();

    /**
     * Returns a copy of this matrix rotated 180 degrees.
     * The element at {@code (i, j)} appears at {@code (rowCount - 1 - i, columnCount - 1 - j)} in the result.
     * This is equivalent to {@code rotate90().rotate90()}.
     * A primitive {@code 0 x 0} result uses its type's shared empty instance.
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
     * @return a matrix of shape {@code rowCount x columnCount} with independent rows
     * @see #rotate90()
     * @see #rotate270()
     */
    public abstract M rotate180();

    /**
     * Returns a copy of this matrix rotated 270 degrees clockwise (90 degrees counterclockwise).
     * The element at {@code (i, j)} appears at {@code (columnCount - 1 - j, i)} in the result.
     * The dimensions swap even for empty matrices, so {@code 0 x N} becomes {@code N x 0} and vice versa.
     * A primitive {@code 0 x 0} result uses its type's shared empty instance.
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
     * @return a matrix of shape {@code columnCount x rowCount} with independent rows
     * @see #rotate90()
     * @see #rotate180()
     * @see #transpose()
     */
    public abstract M rotate270();

    /**
     * Returns the transpose of this matrix.
     * The element at {@code (i, j)} appears at {@code (j, i)} in the result.
     * The dimensions swap even for empty matrices, so {@code 0 x N} becomes {@code N x 0} and vice versa.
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
     * @return a matrix of shape {@code columnCount x rowCount} with independent rows
     * @see #rotate90()
     * @see #rotate270()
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
     * Returns a matrix with the requested shape and the same elements in row-major order.
     * The requested shape must satisfy {@code (long) newRowCount * newColumnCount == elementCount()}.
     * A primitive {@code 0 x 0} result uses its type's shared empty instance.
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
     * @param newRowCount the non-negative number of rows in the result
     * @param newColumnCount the non-negative number of columns in the result
     * @return a matrix of shape {@code newRowCount x newColumnCount} with independent rows
     * @throws IllegalArgumentException if either dimension is negative or the requested shape changes the element count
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
     * Returns a matrix with the requested shape, preserving all elements in row-major order.
     * The requested shape must satisfy {@code (long) newRowCount * newColumnCount >= elementCount()}.
     * Trailing cells are filled with the element type's default value.
     * The default is {@code 0} for numeric types, {@code '\0'} for characters,
     * {@code false} for booleans and {@code null} for references.
     * A primitive {@code 0 x 0} result uses its type's shared empty instance.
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
     * @param newRowCount the non-negative number of rows in the result
     * @param newColumnCount the non-negative number of columns in the result
     * @return a matrix of shape {@code newRowCount x newColumnCount} with independent rows
     * @throws IllegalArgumentException if either dimension is negative or the requested shape is too small
     *         to hold all existing elements
     * @see #reshape(int, int)
     * @see #reshapeAndPadToColumnCount(int)
     * @see #resize(int, int)
     */
    public abstract M reshapeAndPad(int newRowCount, int newColumnCount) throws IllegalArgumentException;

    /**
     * Returns a matrix with the requested width, filling rows in row-major order.
     * The result has {@code Math.ceilDiv(elementCount(), newColumnCount)} rows. An empty
     * input yields zero rows and the requested width. If the final row is incomplete,
     * the remaining cells receive the element type's default value.
     * The default is {@code 0} for numeric types, {@code '\0'} for characters,
     * {@code false} for booleans and {@code null} for references.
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
     * @see #reshape(int, int)
     * @see #reshapeAndPad(int, int)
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
     * Returns a matrix of the requested shape, keeping overlapping cells at their original coordinates.
     * Rows and columns can grow or shrink independently. Excess rows are removed from the bottom
     * and excess columns from the right. New cells receive the
     * element type's default value.
     * The default is {@code 0} for numeric types, {@code '\0'} for characters,
     * {@code false} for booleans and {@code null} for references.
     * A primitive {@code 0 x 0} result uses its type's shared empty instance.
     * Each concrete matrix type also provides a {@code resize} overload that accepts a fill value.
     *
     * <p>Use {@link #pad(int, int, int, int)} to add a border without discarding any cells.</p>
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
     * @param newRowCount the non-negative number of rows in the result
     * @param newColumnCount the non-negative number of columns in the result
     * @return a matrix of shape {@code newRowCount x newColumnCount} with independent rows
     * @throws IllegalArgumentException if either dimension is negative
     * @see #pad(int, int, int, int)
     * @see #reshape(int, int)
     */
    public abstract M resize(int newRowCount, int newColumnCount) throws IllegalArgumentException;

    /**
     * Returns a matrix in which each element expands into a {@code rowRepeats x columnRepeats} block.
     * Each dimension scales independently, even when the other dimension is zero.
     * A primitive {@code 0 x 0} result uses its type's shared empty instance.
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
     * @param rowRepeats the positive number of rows in each block
     * @param columnRepeats the positive number of columns in each block
     * @return a matrix of shape {@code (rowCount * rowRepeats) x (columnCount * columnRepeats)} with independent rows
     * @throws IllegalArgumentException if either repeat count is less than one or a resulting dimension exceeds
     *         {@code Integer.MAX_VALUE}
     * @see #repeatMatrix(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repelem.html">MATLAB repelem function</a>
     */
    public abstract M repeatElements(int rowRepeats, int columnRepeats) throws IllegalArgumentException;

    /**
     * Returns a matrix formed by tiling this entire matrix {@code rowRepeats} times vertically
     * and {@code columnRepeats} times horizontally.
     * Each dimension scales independently, even when the other dimension is zero.
     * A primitive {@code 0 x 0} result uses its type's shared empty instance.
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
     * @param rowRepeats the positive number of times to repeat the matrix vertically
     * @param columnRepeats the positive number of times to repeat the matrix horizontally
     * @return a matrix of shape {@code (rowCount * rowRepeats) x (columnCount * columnRepeats)} with independent rows
     * @throws IllegalArgumentException if either repeat count is less than one or a resulting dimension exceeds
     *         {@code Integer.MAX_VALUE}
     * @see #repeatElements(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repmat.html">MATLAB repmat function</a>
     */
    public abstract M repeatMatrix(int rowRepeats, int columnRepeats) throws IllegalArgumentException;

    /**
     * Returns a copy of this matrix with padding on the four edges.
     * The original cell at {@code (i, j)} appears at {@code (padTop + i, padLeft + j)}.
     * All original cells are preserved. New cells receive the
     * element type's default value.
     * The default is {@code 0} for numeric types, {@code '\0'} for characters,
     * {@code false} for booleans and {@code null} for references.
     * A primitive {@code 0 x 0} result uses its type's shared empty instance.
     * Each concrete matrix type also provides a {@code pad} overload that accepts a fill value.
     *
     * <p>Use {@link #resize(int, int)} to specify the dimensions of the result directly.</p>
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
     * @param padTop the non-negative number of rows to add above the matrix
     * @param padBottom the non-negative number of rows to add below the matrix
     * @param padLeft the non-negative number of columns to add on the left
     * @param padRight the non-negative number of columns to add on the right
     * @return a matrix of shape {@code (padTop + rowCount + padBottom) x (padLeft + columnCount + padRight)}
     *         with independent rows
     * @throws IllegalArgumentException if any padding width is negative or a resulting dimension exceeds
     *         {@code Integer.MAX_VALUE}
     * @see #resize(int, int)
     */
    public abstract M pad(int padTop, int padBottom, int padLeft, int padRight) throws IllegalArgumentException;

    /**
     * Returns a copy of this matrix with the elements of each row in reverse order.
     * The element at {@code (i, j)} appears at {@code (i, columnCount - 1 - j)} in the result.
     * A primitive {@code 0 x 0} result uses its type's shared empty instance.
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
     * @return a matrix of shape {@code rowCount x columnCount} with independent rows
     * @see #flipHorizontallyInPlace()
     * @see #flipVertically()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    public abstract M flipHorizontally();

    /**
     * Returns a copy of this matrix with the rows in reverse order.
     * The element at {@code (i, j)} appears at {@code (rowCount - 1 - i, j)} in the result.
     * A primitive {@code 0 x 0} result uses its type's shared empty instance.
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
     * @return a matrix of shape {@code rowCount x columnCount} with independent rows
     * @see #flipVerticallyInPlace()
     * @see #flipHorizontally()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    public abstract M flipVertically();

    /**
     * Reverses the elements of each row in place.
     * The element at {@code (i, j)} moves to {@code (i, columnCount - 1 - j)}.
     * Existing {@linkplain #rowView(int) row views} reflect the reversed order.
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
     * Reverses the rows in place.
     * The element at {@code (i, j)} moves to {@code (rowCount - 1 - i, j)}.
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
     * Returns a matrix formed by placing {@code other} below this matrix.
     * The matrices must have the same column count. The result has independent rows.
     * A primitive {@code 0 x 0} result uses its type's shared empty instance.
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
     * @param other the matrix to place below this matrix
     * @return a matrix of shape {@code (rowCount + other.rowCount) x columnCount}
     * @throws IllegalArgumentException if {@code other} is {@code null}, has a different column count,
     *         or the combined row count exceeds {@code Integer.MAX_VALUE}
     * @throws SecurityException for an object matrix if a security manager denies reflective access
     *         while inferring a common element type
     * @see #stackHorizontally(AbstractMatrix)
     */
    public abstract M stackVertically(M other) throws IllegalArgumentException, SecurityException;

    /**
     * Returns a matrix formed by placing {@code other} to the right of this matrix.
     * The matrices must have the same row count. The result has independent rows.
     * A primitive {@code 0 x 0} result uses its type's shared empty instance.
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
     * @param other the matrix to place to the right of this matrix
     * @return a matrix of shape {@code rowCount x (columnCount + other.columnCount)}
     * @throws IllegalArgumentException if {@code other} is {@code null}, has a different row count,
     *         or the combined column count exceeds {@code Integer.MAX_VALUE}
     * @throws SecurityException for an object matrix if a security manager denies reflective access
     *         while inferring a common element type
     * @see #stackVertically(AbstractMatrix)
     */
    public abstract M stackHorizontally(M other) throws IllegalArgumentException, SecurityException;

    /**
     * Returns a list of all elements in row-major order.
     * The list has independent storage. Replacing an entry in the list leaves the matrix unchanged.
     * For reference matrices, the list and the matrix share the referenced objects.
     *
     * <p>For a single pass over the elements, {@link #rowMajorStream()} avoids allocating
     * storage for the entire list.</p>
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
     * @return a list of {@link #elementCount()} elements in row-major order
     * @throws IllegalStateException if {@code elementCount()} exceeds {@link Integer#MAX_VALUE}
     * @see #rowMajorStream()
     * @see #mutateViaFlatArray(Throwables.Consumer)
     */
    public abstract PL flatten() throws IllegalStateException;

    /**
     * Passes a temporary array of all elements in row-major order to {@code action}.
     * If the action returns normally, the matrix copies the values back in the same order.
     * If the action throws, the matrix skips this step. Changes made directly through other
     * references to the matrix remain in effect.
     * For reference matrices, the temporary array shares the referenced objects, so changes to
     * those objects remain visible even if the action throws.
     *
     * <p>A matrix with no rows skips the action. A matrix with at least one row and no columns
     * calls the action once with a zero-length array.</p>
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
     * @param <E> the type of exception the action may throw
     * @param action the action to perform on the temporary array
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws IllegalStateException if {@code elementCount()} exceeds {@link Integer#MAX_VALUE}
     * @throws E if {@code action} throws while processing the array
     * @throws ArrayStoreException for a reference matrix if a value is incompatible with the temporary array or
     *         its destination row. If copying back fails, cells already written remain updated.
     * @see #flatten()
     */
    public abstract <E extends Exception> void mutateViaFlatArray(Throwables.Consumer<? super A, E> action)
            throws IllegalArgumentException, IllegalStateException, E, ArrayStoreException;

    /**
     * Calls {@code action} with the row and column indexes
     * for each cell in this matrix.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code action} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
     *
     * <p>Distinct coordinates have independent storage. Parallel actions that modify the same
     * cell or a shared object must coordinate those writes. If a call fails, the effects of earlier
     * calls are preserved.</p>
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
     * @param <E> the type of exception the action may throw
     * @param action the action to perform for each cell
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a cell
     * @see #forEachIndices(int, int, int, int, Throwables.IntBiConsumer)
     */
    public <E extends Exception> void forEachIndices(final Throwables.IntBiConsumer<E> action) throws IllegalArgumentException, E {
        forEachIndices(0, rowCount, 0, columnCount, action);
    }

    /**
     * Calls {@code action} with the row and column indexes
     * for each cell in the specified rectangular region.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code action} must be thread-safe.
     * On normal completion, each selected cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
     *
     * <p>Distinct coordinates have independent storage. Parallel actions that modify the same
     * cell or a shared object must coordinate those writes. If a call fails, the effects of earlier
     * calls are preserved.</p>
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
     * @see #forEachIndices(Throwables.IntBiConsumer)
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
     * Calls {@code action} with the row index, column index and this matrix
     * for each cell in this matrix.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code action} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
     *
     * <p>Distinct coordinates have independent storage. Parallel actions that modify the same
     * cell or a shared object must coordinate those writes. If a call fails, the effects of earlier
     * calls are preserved.</p>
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
     * @param <E> the type of exception the action may throw
     * @param action the action to perform for each cell
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a cell
     * @see #forEachIndices(int, int, int, int, Throwables.BiIntObjConsumer)
     */
    public <E extends Exception> void forEachIndices(final Throwables.BiIntObjConsumer<? super M, E> action) throws IllegalArgumentException, E {
        forEachIndices(0, rowCount, 0, columnCount, action);
    }

    /**
     * Calls {@code action} with the row index, column index and this matrix
     * for each cell in the specified rectangular region.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code action} must be thread-safe.
     * On normal completion, each selected cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
     *
     * <p>Distinct coordinates have independent storage. Parallel actions that modify the same
     * cell or a shared object must coordinate those writes. If a call fails, the effects of earlier
     * calls are preserved.</p>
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
     * @see #forEachIndices(Throwables.BiIntObjConsumer)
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
     * Returns a lazy stream of the horizontal and vertical neighbors of a cell.
     * Counting the neighbors does not construct any points.
     *
     * <p>Points appear clockwise starting above the cell, then to the right, below and to the
     * left. Out-of-bounds neighbors are skipped. A {@code 1 x 1} matrix has no neighbors.</p>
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
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent8Points(int, int)
     */
    public Stream<Point> adjacent4Points(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        return adjacentPoints(rowIndex, columnIndex, false);
    }

    /**
     * Returns a lazy stream of the horizontal, vertical and diagonal neighbors of a cell.
     * Counting the neighbors does not construct any points.
     *
     * <p>Points appear clockwise starting at the upper left. Out-of-bounds neighbors
     * are skipped. For a single row or column this gives the same points in the same
     * order as {@link #adjacent4Points(int, int)}.</p>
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
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public Stream<Point> adjacent8Points(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        return adjacentPoints(rowIndex, columnIndex, true);
    }

    // Bits 0 through 7 run clockwise from the upper left. The odd bits are the cardinal directions.
    private static final int ALL_DIRECTIONS = 0b1111_1111;
    private static final int CARDINAL_DIRECTIONS = 0b1010_1010;
    private static final int[] NEIGHBOR_ROWS = { -1, -1, -1, 0, 1, 1, 1, 0 };
    private static final int[] NEIGHBOR_COLUMNS = { -1, 0, 1, 1, 1, 0, -1, -1 };

    private Stream<Point> adjacentPoints(final int row, final int column, final boolean includeDiagonals) {
        checkRowColumnIndex(row, column);

        int directions = includeDiagonals ? ALL_DIRECTIONS : CARDINAL_DIRECTIONS;
        if (row == 0) {
            directions &= ~0b0000_0111;
        }
        if (column == columnCount - 1) {
            directions &= ~0b0001_1100;
        }
        if (row == rowCount - 1) {
            directions &= ~0b0111_0000;
        }
        if (column == 0) {
            directions &= ~0b1100_0001;
        }

        if (directions == 0) {
            return Stream.empty();
        }

        return neighborStream(row, column, directions);
    }

    private static Stream<Point> neighborStream(final int row, final int column, final int mask) {
        // Keep only the coordinates and mask. Counting or skipping neighbors does
        // not need an array of points or a reference to the matrix.
        return Stream.of(new IndexedStreamIterator<Void, Point>(null, 0, Integer.bitCount(mask)) {
            @Override
            Point valueAt(final Void ignored, final int index) {
                // On an edge, expand places the bit at the requested valid direction.
                final int direction = switch (mask) {
                    case ALL_DIRECTIONS -> index;
                    case CARDINAL_DIRECTIONS -> 2 * index + 1;
                    default -> Integer.numberOfTrailingZeros(Integer.expand(1 << index, mask));
                };
                return Point.of(row + NEIGHBOR_ROWS[direction], column + NEIGHBOR_COLUMNS[direction]);
            }
        });
    }

    /**
     * Returns a stream of positions on the main diagonal in top-to-bottom order.
     * The diagonal starts at the upper-left corner and follows {@code (i, i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.mainDiagonalPoints().toList();                   // coordinates (0,0), (1,1), (2,2)
     * matrix.mainDiagonalPoints().count();                    // returns 3
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{42}});
     * single.mainDiagonalPoints().count();                    // returns 1: [(0,0)]
     *
     * IntMatrix rectangular = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.mainDiagonalPoints().toList();              // coordinates (0,0), (1,1)
     * }</pre>
     *
     * @return a stream of {@code min(rowCount, columnCount)} points, empty if either dimension is zero
     * @see #mainDiagonalStream()
     * @see #mainDiagonalCopy()
     */
    @SuppressWarnings("resource")
    public Stream<Point> mainDiagonalPoints() {
        return IndexedStreamIterator.stream(null, 0, diagonalLength(), (ignored, i) -> Point.of(i, i));
    }

    /**
     * Returns a stream of positions on the anti-diagonal in top-to-bottom order.
     * The diagonal starts at the upper-right corner and follows {@code (i, columnCount - 1 - i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.antiDiagonalPoints().toList();                   // coordinates (0,2), (1,1), (2,0)
     * matrix.antiDiagonalPoints().count();                    // returns 3
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{42}});
     * single.antiDiagonalPoints().count();                    // returns 1: [(0,0)]
     *
     * IntMatrix rectangular = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.antiDiagonalPoints().toList();              // coordinates (0,2), (1,1)
     * }</pre>
     *
     * @return a stream of {@code min(rowCount, columnCount)} points, empty if either dimension is zero
     * @see #antiDiagonalStream()
     * @see #antiDiagonalCopy()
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
     * Returns a copy of the main diagonal in top-to-bottom order.
     * The diagonal starts at the upper-left corner and follows {@code (i, i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     * For reference matrices, the array shares the referenced objects.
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
     * @return a new array of length {@code min(rowCount, columnCount)}, empty if either dimension is zero
     * @see #mainDiagonalStream()
     * @see #mainDiagonalPoints()
     */
    public abstract A mainDiagonalCopy();

    /**
     * Copies {@code mainDiagonal} onto the main diagonal from top to bottom.
     * Entry {@code i} supplies the value at {@code (i, i)}.
     * If the input is a {@link #rowView(int)} of this matrix, the operation uses the
     * original values of that row.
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
     * @param mainDiagonal the values to copy, in an array of length {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
     * @throws ArrayStoreException for a reference matrix if a value is incompatible with the destination row's
     *         runtime component type. Earlier writes remain in effect.
     * @see #mainDiagonalCopy()
     */
    public abstract void setMainDiagonal(A mainDiagonal) throws IllegalArgumentException, ArrayStoreException;

    /**
     * Returns a copy of the anti-diagonal in top-to-bottom order.
     * The diagonal starts at the upper-right corner and follows {@code (i, columnCount - 1 - i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     * For reference matrices, the array shares the referenced objects.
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
     * @return a new array of length {@code min(rowCount, columnCount)}, empty if either dimension is zero
     * @see #antiDiagonalStream()
     * @see #antiDiagonalPoints()
     */
    public abstract A antiDiagonalCopy();

    /**
     * Sets the anti-diagonal using values supplied in top-to-bottom order.
     * Entry {@code i} supplies the value at {@code (i, columnCount - 1 - i)}.
     * If the input is a {@link #rowView(int)} of this matrix, the operation uses the
     * original values of that row.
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
     * @param antiDiagonal the values to copy, in an array of length {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
     * @throws ArrayStoreException for a reference matrix if a value is incompatible with the destination row's
     *         runtime component type. Earlier writes remain in effect.
     * @see #antiDiagonalCopy()
     */
    public abstract void setAntiDiagonal(A antiDiagonal) throws IllegalArgumentException, ArrayStoreException;

    /**
     * Returns a stream of all positions in row-major order.
     * The stream visits rows from top to bottom and reads each row from left to right.
     *
     * <p>Calling {@code toArray(...)} or {@code toList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} points remain.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.rowMajorPoints().toList();                     // coordinates (0,0), (0,1), (1,0), (1,1)
     * matrix.rowMajorPoints().count();                      // returns 4
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{1, 2, 3}});
     * single.rowMajorPoints().count();                      // returns 3
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.rowMajorPoints().count();                       // returns 0
     * }</pre>
     *
     * @return a stream of the positions, empty if the matrix is empty
     * @see #rowMajorStream()
     * @see #rowPoints()
     */
    public Stream<Point> rowMajorPoints() {
        return rowMajorPoints(0, rowCount);
    }

    /**
     * Returns a stream of positions from the rows in {@code [fromRowIndex, toRowIndex)} in row-major order.
     * The stream visits rows from top to bottom and reads each row from left to right.
     * Each point retains its row index in the original matrix.
     *
     * <p>Calling {@code toArray(...)} or {@code toList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} points remain.</p>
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
     * @return a stream of the selected positions, empty if the range or the matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     * @see #rowMajorStream(int, int)
     * @see #rowPoints(int, int)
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
     * Returns a stream of all positions in column-major order.
     * The stream visits columns from left to right and reads each column from top to bottom.
     *
     * <p>Calling {@code toArray(...)} or {@code toList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} points remain.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.columnMajorPoints().toList();                       // coordinates (0,0), (1,0), (0,1), (1,1)
     * matrix.columnMajorPoints().count();                        // returns 4
     *
     * IntMatrix wide = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * wide.columnMajorPoints().count();                          // returns 6
     *
     * IntMatrix empty = IntMatrix.wrap(new int[0][0]);
     * empty.columnMajorPoints().count();                         // returns 0
     * }</pre>
     *
     * @return a stream of the positions, empty if the matrix is empty
     * @see #columnMajorStream()
     * @see #columnPoints()
     */
    public Stream<Point> columnMajorPoints() {
        return columnMajorPoints(0, columnCount);
    }

    /**
     * Returns a stream of positions from the columns in {@code [fromColumnIndex, toColumnIndex)} in column-major order.
     * The stream visits columns from left to right and reads each column from top to bottom.
     * Each point retains its column index in the original matrix.
     *
     * <p>Calling {@code toArray(...)} or {@code toList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} points remain.</p>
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
     * @return a stream of the selected positions, empty if the range or the matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
     * @see #columnMajorStream(int, int)
     * @see #columnPoints(int, int)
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
     * Returns one stream of positions per row, from top to bottom.
     * Each inner stream reads its row from left to right.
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
     * @return one stream of points per row, with empty inner streams when there are no columns
     * @see #rowMajorPoints()
     * @see #rowStreams()
     */
    public Stream<Stream<Point>> rowPoints() {
        return rowPoints(0, rowCount);
    }

    /**
     * Returns one stream of positions per row in {@code [fromRowIndex, toRowIndex)}, from top to bottom.
     * Each inner stream reads its row from left to right.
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
     * @return one stream of points per selected row, with empty inner streams when there are no columns
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     * @see #rowMajorPoints(int, int)
     * @see #rowStreams(int, int)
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
     * Returns one stream of positions per column, from left to right.
     * Each inner stream reads its column from top to bottom.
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
     * @return one stream of points per column, with empty inner streams when there are no rows
     * @see #columnMajorPoints()
     * @see #columnStreams()
     */
    public Stream<Stream<Point>> columnPoints() {
        return columnPoints(0, columnCount);
    }

    /**
     * Returns one stream of positions per column in {@code [fromColumnIndex, toColumnIndex)}, from left to right.
     * Each inner stream reads its column from top to bottom.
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
     * @return one stream of points per selected column, with empty inner streams when there are no rows
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
     * @see #columnMajorPoints(int, int)
     * @see #columnStreams(int, int)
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
     * Returns a stream of the main diagonal elements in top-to-bottom order.
     * The diagonal starts at the upper-left corner and follows {@code (i, i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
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
     * @return a stream of {@code min(rowCount, columnCount)} elements, empty if either dimension is zero
     * @see #mainDiagonalCopy()
     * @see #mainDiagonalPoints()
     */
    public abstract ES mainDiagonalStream();

    /**
     * Returns a stream of the anti-diagonal elements in top-to-bottom order.
     * The diagonal starts at the upper-right corner and follows {@code (i, columnCount - 1 - i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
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
     * @return a stream of {@code min(rowCount, columnCount)} elements, empty if either dimension is zero
     * @see #antiDiagonalCopy()
     * @see #antiDiagonalPoints()
     */
    public abstract ES antiDiagonalStream();

    /**
     * Returns a stream of all elements in row-major order.
     * The stream visits rows from top to bottom and reads each row from left to right.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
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
     * @return a stream of the elements, empty if the matrix is empty
     * @see #rowMajorStream(int, int)
     * @see #rowStreams()
     * @see #rowMajorPoints()
     */
    public abstract ES rowMajorStream();

    /**
     * Returns a stream of elements from the rows in {@code [fromRowIndex, toRowIndex)} in row-major order.
     * The stream visits rows from top to bottom and reads each row from left to right.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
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
     * @return a stream of the selected elements, empty if the range or the matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     * @see #rowMajorStream()
     * @see #rowStreams(int, int)
     * @see #rowMajorPoints(int, int)
     */
    public abstract ES rowMajorStream(int fromRowIndex, int toRowIndex) throws IndexOutOfBoundsException;

    /**
     * Returns a stream of all elements in column-major order.
     * The stream visits columns from left to right and reads each column from top to bottom.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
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
     * @return a stream of the elements, empty if the matrix is empty
     * @see #columnMajorStream(int, int)
     * @see #columnStreams()
     * @see #columnMajorPoints()
     */
    public abstract ES columnMajorStream();

    /**
     * Returns a stream of elements from the columns in {@code [fromColumnIndex, toColumnIndex)} in column-major order.
     * The stream visits columns from left to right and reads each column from top to bottom.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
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
     * @return a stream of the selected elements, empty if the range or the matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
     * @see #columnMajorStream()
     * @see #columnStreams(int, int)
     * @see #columnMajorPoints(int, int)
     */
    public abstract ES columnMajorStream(int fromColumnIndex, int toColumnIndex) throws IndexOutOfBoundsException;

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
     * @return one stream per row, with empty inner streams when there are no columns
     * @see #rowMajorStream(int, int)
     * @see #rowStreams(int, int)
     * @see #rowPoints()
     */
    public abstract RS rowStreams();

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
     * @return one stream per selected row, with empty inner streams when there are no columns
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     * @see #rowMajorStream(int, int)
     * @see #rowStreams()
     * @see #rowPoints(int, int)
     */
    public abstract RS rowStreams(int fromRowIndex, int toRowIndex) throws IndexOutOfBoundsException;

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
     * @return one stream per column, with empty inner streams when there are no rows
     * @see #columnMajorStream(int, int)
     * @see #columnStreams(int, int)
     * @see #columnPoints()
     */
    public abstract RS columnStreams();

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
     * @return one stream per selected column, with empty inner streams when there are no rows
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
     * @see #columnMajorStream(int, int)
     * @see #columnStreams()
     * @see #columnPoints(int, int)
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
     * <p>Rows are separated by a single line feed ({@code '\n'}) on every platform.
     * No separator follows the last row. Pass a {@link StringBuilder} to collect the
     * text in memory. This method leaves the destination open.</p>
     *
     * <p>A zero-row matrix ({@code 0 x 0} or {@code 0 x N}) appends {@code "[]"}, while an {@code N x 0}
     * matrix appends {@code N} empty bracketed rows ({@code "[]"}) separated by {@code "\n"}. Primitive
     * elements use their standard string representation except {@link CharMatrix}, which quotes and
     * Java-escapes each code unit (for example {@code ['a', '\n']}).</p>
     *
     * <p>In a reference matrix, arrays are rendered by content and collections in iteration
     * order. The same rules apply at every level of nesting, including collections inside arrays.
     * A reference to an enclosing container appears as {@code [...]}. Repeated siblings
     * are rendered in full. Character sequences are treated as text even when they also
     * implement {@link java.util.Collection}.</p>
     *
     * <p>An object matrix is appended cell by cell. If a cell fails to render, the preceding
     * cells and the opening bracket or separator for the failing cell have already been written.
     * Nested arrays and collections are formatted completely before their text is appended.</p>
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
                // StringWriter.append converts a mutable sequence to a String before copying
                // it into its buffer. Only an exact StringWriter has no overriding callbacks.
                final Appendable sink = output.getClass() == StringWriter.class ? ((StringWriter) output).getBuffer() : output;
                appendPrimitiveRows(chunk, ARRAY_PRINT_SEPARATOR, sink);
                if (!chunk.isEmpty()) {
                    appendChunk(chunk, sink);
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

    // JDK 25 reserves 24 characters for a double and 15 for a float before formatting.
    // Near the end, append the actual text to avoid doubling an exactly sized buffer.
    static void appendDouble(final StringBuilder sb, final double value) {
        if (sb.capacity() - sb.length() < 24) {
            sb.append(Double.toString(value));
        } else {
            sb.append(value);
        }
    }

    static void appendFloat(final StringBuilder sb, final float value) {
        if (sb.capacity() - sb.length() < 15) {
            sb.append(Float.toString(value));
        } else {
            sb.append(value);
        }
    }

    private static void appendRow(final StringBuilder sb, final double[] values, final Appendable sink) {
        sb.append('[');
        for (int j = 0; j < values.length; j++) {
            if (j > 0) {
                sb.append(", ");
            }
            appendDouble(sb, values[j]);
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
            appendFloat(sb, values[j]);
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
            try {
                appendChunk(chunk, sink);
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
            chunk.setLength(0);
        }
    }

    private static void appendChunk(final StringBuilder chunk, final Appendable sink) throws IOException {
        // StringBuffer copies the characters immediately. Other destinations may keep the sequence.
        sink.append(sink instanceof StringBuffer ? chunk : chunk.toString());
    }

    /**
     * Prints this matrix to standard output in a formatted, human-readable manner.
     * Each concrete implementation renders the values of its own element type.
     * This method is primarily intended for debugging and logging purposes.
     *
     * <p>Every matrix type shares the same layout: one row per line, each row rendered as its elements
     * separated by {@code ", "} and enclosed in square brackets; a zero-row matrix prints {@code "[]"}.
     * Values are not padded, so columns are not aligned. Only the per-element rendering differs:</p>
     * <ul>
     *   <li>Primitive matrices display each element's natural string form (for example {@code 1} for
     *       {@code int}, {@code 1.0} for {@code double}, {@code true} for {@code boolean}).</li>
     *   <li>{@link CharMatrix} is the exception: each code unit is quoted and Java-escaped, so a row
     *       renders as {@code ['a', 'b']}, and a newline renders as a quoted two-character escape
     *       ({@code \n} between single quotes).</li>
     *   <li>Object matrices render {@code null} as {@code "null"}. Primitive arrays use the corresponding
     *       {@link java.util.Arrays} formatting, including unquoted characters in a {@code char[]}.
     *       Reference arrays and collection cells use the same cycle handling as {@link #appendTo(Appendable)}.</li>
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
     * scan and by {@code copyFrom} to permute rows in place or save the values an overlapping copy still needs.
     *
     * <p>It stores {@code position + 1} in an open-addressing table (0 marks an empty slot).
     * Positions in arrays of up to 65,535 rows fit in a {@code char[]}, halving the table payload.
     * Larger inputs use an {@code int[]}. Both layouts store positions directly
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

        /** Exactly one table stores {@code position + 1}. Chained bucket heads always use the full-width table. */
        private final int[] table;
        private final char[] compact;

        /** Unsigned right-shift count mapping a 32-bit Fibonacci product to a table slot. */
        private final int shift;
        private final int mask;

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
                final int slots = Integer.highestOneBit(minSlots - 1) << 1;
                // Capacity counts entries, but a sparse index may refer to positions anywhere in rows.
                compact = rows.length <= Character.MAX_VALUE ? new char[slots] : null;
                table = compact == null ? new int[slots] : null;
                mask = slots - 1;
                next = null;
            } else {
                N.checkArgument(effectiveChainedBuckets >= 2 && Integer.bitCount(effectiveChainedBuckets) == 1,
                        "chainedBucketCount must be 0 or a power of two >= 2, but got: {}", effectiveChainedBuckets);
                table = new int[effectiveChainedBuckets];
                compact = null;
                mask = effectiveChainedBuckets - 1;
                next = new int[rows.length]; // next[position] = 1 + the position added before it to the same bucket, 0 ends the chain
            }

            shift = Integer.numberOfLeadingZeros(mask);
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

            // A failed probe must terminate even if a caller underestimated the number of entries.
            final int start = slotOf(row);
            int slot = start;

            do {
                final int entry = compact == null ? table[slot] : compact[slot];

                if (entry == 0) {
                    if (compact == null) {
                        table[slot] = position + 1;
                    } else {
                        compact[slot] = (char) (position + 1);
                    }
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

            final int start = slotOf(row);
            int slot = start;

            do {
                final int entry = compact == null ? table[slot] : compact[slot];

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
         * Maps {@code row}'s identity hash code into a table slot.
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
