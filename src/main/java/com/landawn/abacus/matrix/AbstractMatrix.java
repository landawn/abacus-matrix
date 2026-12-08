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
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

import com.landawn.abacus.annotation.MayReturnNull;
import com.landawn.abacus.annotation.SuppressFBWarnings;
import com.landawn.abacus.util.IOUtil;
import com.landawn.abacus.util.InternalUtil;
import com.landawn.abacus.util.N;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

/**
 * Shared implementation base for the matrix types in this package.
 *
 * <p>An {@code AbstractMatrix} wraps a validated rectangular row-array backing structure and
 * centralizes behavior common to both primitive and object matrices, including shape validation,
 * coordinate navigation, row and column access, reshaping, and stream-oriented traversal.</p>
 *
 * <p>Several APIs intentionally cross the usual defensive-copy boundary for performance-sensitive code:
 * {@link #rowView(int)} and the rows returned by {@link #unsafeBackingArray()} expose live element storage, while
 * {@link #mutateViaFlatArray(Throwables.Consumer)} lets callers mutate the matrix through a temporary
 * flattened array that is copied back afterward.
 * Callers that need isolation should prefer
 * copy-producing operations such as {@link #copy()}, {@link #flatten()}, and {@link #rowCopy(int)}.</p>
 *
 * <p>Per-element iteration uses two complementary entry points. The index-only
 * {@link #forEachIndices(Throwables.IntBiConsumer)} is declared here because its action signature
 * is the same for every matrix type. The value-receiving {@code forEach(Consumer)} variant is
 * declared on each concrete subclass instead, because the consumer type is primitive-specialized
 * (for example {@link IntMatrix#forEach(Throwables.IntConsumer)},
 * {@link Matrix#forEach(Throwables.Consumer)}). When iterating by element use the subclass
 * {@code forEach}; when iterating by position use {@code forEachIndices}.</p>
 *
 * <p><b>Reader/writer naming:</b> methods that read a row, column, or diagonal are named
 * {@code <artifact>View} when they expose live backing storage (for example {@link #rowView(int)}) and
 * {@code <artifact>Copy} when they return an independent copy (for example {@link #rowCopy(int)},
 * {@link #columnCopy(int)}, {@link #mainDiagonalCopy()}); there is deliberately no {@code get*} form, so
 * that the copy-versus-view distinction is always explicit at the call site. The corresponding writers
 * are named {@code set<Artifact>} for wholesale replacement (for example {@code setRow}, {@code setColumn},
 * {@code setMainDiagonal}) and {@code update<Artifact>} for operator-based, in-place transformation
 * (for example {@code updateRow}, {@code updateColumn}, {@code updateAll}).</p>
 *
 * <p><b>Element-wise zipping:</b> the instance {@code zipWith} methods combine this matrix with one or two
 * others of compatible shape and, for {@link Matrix}, an optional target element type. Their static
 * counterparts live in {@link Matrices} and exist only for {@link ByteMatrix}, {@link IntMatrix},
 * {@link LongMatrix}, {@link DoubleMatrix}, and {@link Matrix} ({@link BooleanMatrix}, {@link CharMatrix},
 * {@link ShortMatrix}, and {@link FloatMatrix} offer {@code zipWith} only): {@code Matrices.zip} combines
 * two, three, or a collection of such matrices, while {@code Matrices.zipToInt}, {@code zipToLong},
 * {@code zipToDouble}, and {@code zipToObj} produce a differently typed result. Use the instance
 * {@code zipWith} for fluent two- or three-matrix combinations (including {@link Matrix}'s target-type
 * overloads), and the {@link Matrices} helpers when combining a collection or using a primitive
 * cross-type specialization.</p>
 *
 * <p><b>Primitive conversions:</b> each non-boolean primitive matrix (including {@link CharMatrix})
 * converts to the {@code int}, {@code long}, {@code float}, and {@code double} matrix types (every such
 * type except its own) through {@code toIntMatrix}, {@code toLongMatrix}, {@code toFloatMatrix}, and
 * {@code toDoubleMatrix}. These use Java primitive conversion casts, so a narrowing one (for example
 * {@code LongMatrix.toIntMatrix()} or {@code DoubleMatrix.toLongMatrix()}) may lose information.
 * {@link BooleanMatrix} converts only through {@code toIntMatrix} ({@code false} to {@code 0}, {@code true}
 * to {@code 1}); chain a conversion on that result for a wider type.
 * Conversions targeting {@code byte}, {@code char}, {@code short}, or {@code boolean} are intentionally
 * omitted; obtain those through {@link Matrix}'s {@code mapToByte}, {@code mapToChar}, {@code mapToShort},
 * or {@code mapToBoolean} (for example {@code m.boxed().mapToByte(...)}), or by constructing the target
 * matrix directly.</p>
 *
 * @param <A> the array type used for internal row storage (for example {@code int[]}, {@code double[]}, or {@code Object[]})
 * @param <PL> the flattened list type returned by {@link #flatten()} (for example {@code IntList} or {@code List<T>})
 * @param <ES> the element stream type returned by element-streaming methods such as {@link #rowMajorStream()}
 * @param <RS> the stream-of-streams type returned by {@link #rowStreams()} and {@link #columnStreams()}
 * @param <M> the concrete matrix type used for fluent return values
 */
public abstract sealed class AbstractMatrix<A, PL, ES, RS, M extends AbstractMatrix<A, PL, ES, RS, M>>
        permits BooleanMatrix, CharMatrix, ByteMatrix, ShortMatrix, DoubleMatrix, FloatMatrix, IntMatrix, LongMatrix, Matrix {

    /**
     * Row separator inserted between rows when a matrix is rendered as text, for example by
     * {@link #println()} and {@link #appendTo(Appendable)}.
     * Fixed to the Unix line separator ({@code "\n"}) so that printed output is consistent
     * across platforms.
     */
    protected static final String ARRAY_PRINT_SEPARATOR = IOUtil.LINE_SEPARATOR_UNIX;

    /**
     * Returns the current thread's non-cryptographic default generator for convenience random factories.
     * Callers that need reproducibility or stronger randomness should use an overload accepting a
     * {@link RandomGenerator}.
     *
     * @return {@link ThreadLocalRandom#current()}, the calling thread's generator
     */
    protected static RandomGenerator defaultRandomGenerator() {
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
    protected static final String MSG_ROW_INDEX_OUT_OF_BOUNDS = "Row index {} is out of bounds. Valid range is [0, {})";

    /** Exception message format for column index out of bounds. Arguments: columnIndex, columnCount */
    protected static final String MSG_COLUMN_INDEX_OUT_OF_BOUNDS = "Column index {} is out of bounds. Valid range is [0, {})";

    /** Exception message format for row length mismatch. Arguments: expected, actual */
    protected static final String MSG_ROW_LENGTH_MISMATCH = "Row length mismatch: expected {} columns but got {}";

    /** Exception message format for column length mismatch. Arguments: expected, actual */
    protected static final String MSG_COLUMN_LENGTH_MISMATCH = "Column length mismatch: expected {} rows but got {}";

    /** Exception message format for diagonal array length mismatch. Arguments: expected, actual */
    protected static final String MSG_DIAGONAL_LENGTH_MISMATCH = "Diagonal array length must equal min(rowCount, columnCount): expected {} but got {}";

    /** Exception message format for non-rectangular input. Arguments: expectedColumnCount, rowIndex, actualColumnCount */
    protected static final String MSG_NOT_RECTANGULAR = "Matrix must be rectangular: expected {} columns per row, but row {} has {} columns";

    /** Exception message format for stackVertically column count mismatch. Arguments: thisColumnCount, otherColumnCount */
    protected static final String MSG_VSTACK_COLUMN_MISMATCH = "Column count mismatch for stackVertically: this matrix has {} columns but other has {}";

    /** Exception message format for stackHorizontally row count mismatch. Arguments: thisRowCount, otherRowCount */
    protected static final String MSG_HSTACK_ROW_MISMATCH = "Row count mismatch for stackHorizontally: this matrix has {} rows but other has {}";

    /** Exception message format for negative dimension. Arguments: paramName, value */
    protected static final String MSG_NEGATIVE_DIMENSION = "{} cannot be negative: {}";

    /** Exception message format for non-positive repeats. Arguments: rowRepeats, columnRepeats */
    protected static final String MSG_REPEATS_NOT_POSITIVE = "rowRepeats and columnRepeats must be positive: rowRepeats={}, columnRepeats={}";

    /** Exception message format for duplicate row storage. Arguments: currentRowIndex, firstRowIndex */
    protected static final String MSG_DUPLICATE_ROW = "Rows must have independent storage: row {} is the same array as row {}";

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
     * The internal structural snapshot of the supplied two-dimensional array. Row arrays remain
     * shared with callers, but the outer array is never exposed directly.
     */
    final A[] a;

    /**
     * The element type tracked for this matrix. For primitive matrices this is the matching
     * primitive class (e.g. {@code int.class}); for {@link Matrix} it is the backing array
     * component type, or an explicit element type selected by the factory.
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
    protected AbstractMatrix(final A[] a, final Class<?> elementType) throws IllegalArgumentException {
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
    protected AbstractMatrix(final A[] a, final Class<?> elementType, final int explicitColumnCount) throws IllegalArgumentException {
        this(a, elementType, explicitColumnCount, false);
    }

    /**
     * Maximum row count for which duplicate-row validation uses an inline pairwise identity scan
     * instead of allocating a {@link RowIdentityIndex}.
     */
    static final int SMALL_ROW_IDENTITY_SCAN_LIMIT = 16;

    /** Tile edge size for cache-blocked transpose and 90/270-degree rotations on large matrices. */
    static final int TRANSPOSE_TILE_SIZE = 32;

    /**
     * The dimension that at least one axis must reach before transpose, 90/270-degree rotations and the column-major
     * {@code toArray} copy switch to cache-blocked loops; see {@link #shouldTileTranspose(int, int)}.
     */
    static final int TRANSPOSE_TILE_THRESHOLD = 64;

    /**
     * The fewest elements both axes need before a transpose-like copy is tiled. A tile of an {@code N x 2} or
     * {@code N x 3} matrix runs an inner loop of only 2-3 iterations, which measured 1.5-2x slower than the untiled
     * loop that keeps the short axis inner; from 4 up, tiling is neutral or faster.
     */
    static final int TRANSPOSE_TILE_MIN_SIDE = 4;

    /**
     * Cells per unit of work estimate passed to {@link Matrices#shouldRunInParallel(AbstractMatrix, long)} for
     * non-callback primitive array kernels (element-wise arithmetic/logical ops and primitive-to-primitive conversions),
     * keeping L1-resident inputs (e.g. {@code 91 x 91}) sequential under {@link ParallelMode#AUTO} while parallelizing
     * from {@code 16 * 8192 = 131,072} cells (and at any non-empty size under {@link ParallelMode#FORCE_ON}).
     */
    static final int PRIMITIVE_OP_CELLS_PER_WORK_UNIT = 16;

    /**
     * Cells per unit of work estimate passed to {@link Matrices#shouldRunInParallel(AbstractMatrix, long)} for
     * {@code boxed()} and {@code unbox(Matrix)}, keeping small inputs sequential under {@link ParallelMode#AUTO}
     * while parallelizing from {@code 8 * 8192 = 65,536} cells.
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
     * Constructs a matrix, optionally trusting library-allocated storage.
     *
     * <p>Pass {@code true} for {@code rowsAreKnownDistinct} only when this library allocated both the
     * outer array and every row array itself -- {@code new T[rowCount][columnCount]}, a per-row
     * {@code clone()}, or {@code newIndependentRow(...)} -- because those allocations guarantee
     * ownership of the outer array, non-null rectangular rows of length {@code explicitColumnCount},
     * and identity-distinct rows by construction. Skipping the outer-array clone, per-row scan, and
     * identity-table build eliminates O(rowCount) overhead on every derived matrix operation.</p>
     *
     * @param a the row arrays; must be non-{@code null} and rectangular
     * @param elementType the matrix element type; must be non-{@code null}
     * @param explicitColumnCount the logical column count; must be non-negative and, when rows
     *        are present, equal to every row's length
     * @param rowsAreKnownDistinct {@code true} only for freshly allocated outer and row arrays this library owns exclusively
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
     * Unified constructor implementation that validates {@code a} and {@code elementType} before cloning
     * the outer array once, then infers or verifies the logical column count against that private snapshot
     * so concurrent mutation of {@code a[0]} cannot open a TOCTOU window.
     */
    @SuppressFBWarnings("CT_CONSTRUCTOR_THROW")
    private AbstractMatrix(final A[] a, final Class<?> elementType, final int explicitColumnCount, final boolean inferColumns,
            final boolean rowsAreKnownDistinct) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(elementType, cs.elementType);

        if (!inferColumns) {
            N.checkArgument(explicitColumnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.columnCount, explicitColumnCount);
        }

        final A[] validatedRows;
        final int resolvedColumnCount;

        if (rowsAreKnownDistinct) {
            // Library-owned result factories allocate a fresh outer array and fresh rectangular rows,
            // so cloning the outer array and re-scanning every row would only duplicate guaranteed invariants.
            validatedRows = a;
            resolvedColumnCount = inferColumns ? (a.length == 0 ? 0 : length(a[0])) : explicitColumnCount;
        } else {
            // The logical shape is cached, so retaining the caller's outer array would let a row
            // replacement silently invalidate every bounds and traversal invariant in this class.
            validatedRows = a.clone();

            final int len = validatedRows.length;

            if (inferColumns) {
                if (len == 0) {
                    resolvedColumnCount = 0;
                } else {
                    final A firstRow = validatedRows[0];
                    N.checkArgument(firstRow != null, "Row 0 cannot be null");
                    resolvedColumnCount = length(firstRow);
                }
            } else {
                resolvedColumnCount = explicitColumnCount;
            }

            final RowIdentityIndex seenRows = len > SMALL_ROW_IDENTITY_SCAN_LIMIT ? new RowIdentityIndex(validatedRows, len) : null;

            // Validate the snapshot, not the caller's array: a concurrent write to `a` between the
            // clone above and this loop would otherwise let an invalid row reach `this.a` unchecked.
            for (int i = 0; i < len; i++) {
                final A row = validatedRows[i];
                N.checkArgument(row != null, "Row {} cannot be null", i);

                final int rowLength = length(row);

                if (rowLength != resolvedColumnCount) {
                    throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, resolvedColumnCount, i, rowLength));
                }

                if (seenRows != null) {
                    final int firstIndex = seenRows.add(i);

                    if (firstIndex >= 0) {
                        // One physical row cannot represent two independently addressable logical rows:
                        // updating either position would necessarily and invisibly update the other.
                        throw new IllegalArgumentException(formatMsg(MSG_DUPLICATE_ROW, i, firstIndex));
                    }
                } else {
                    // For small matrices, pairwise identity checks avoid allocating RowIdentityIndex and
                    // computing System.identityHashCode for every row array.
                    for (int j = 0; j < i; j++) {
                        if (validatedRows[j] == row) {
                            throw new IllegalArgumentException(formatMsg(MSG_DUPLICATE_ROW, i, j));
                        }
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

    /**
     * Snapshots a source row only if it aliases a row in the prefix that the caller will modify.
     * The caller supplies a validated exclusive row bound.
     *
     * @param source the candidate source row, possibly {@code null}
     * @param toRowIndex the exclusive upper bound of the destination rows
     * @return the original row, or an independent snapshot of an affected backing row
     */
    final A snapshotIfBackingRow(final A source, final int toRowIndex) {
        if (source == null || length(source) != columnCount) {
            return source;
        }

        for (int i = 0; i < toRowIndex; i++) {
            if (a[i] == source) {
                return copyArrayPrefix(source, columnCount);
            }
        }

        return source;
    }

    /**
     * Prepares the source rows used by a bounded {@code copyFrom} operation. Only rows that will
     * actually be read and that alias a destination row being written are snapshotted. Each
     * snapshot contains only the prefix that can fit at the destination column; repeated source
     * references share a single snapshot. Unused rows are not inspected or copied.
     *
     * <p>The caller validates the destination indices before invoking this helper. A single-row
     * copy needs no snapshot because the subsequent array copy handles overlap within that row.</p>
     *
     * @param source source rows, possibly containing {@code null}; may itself be {@code null} only
     *        when this matrix has no rows
     * @param destRowIndex validated destination row index, inclusive
     * @param destColumnIndex validated destination column index, inclusive
     * @return the original source when no snapshot is needed, otherwise a new outer array holding
     *         only the source rows that will be copied, in which each row that aliases a destination
     *         row is replaced by a snapshot of its copied prefix
     * @throws IllegalArgumentException if source is {@code null} and this matrix has backing rows
     */
    @SuppressWarnings("unchecked")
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

        // Every backing row has exactly columnCount elements, so a block whose copied rows are all
        // narrower, wider, or null -- the usual sub-block paste -- cannot alias this matrix and needs no table.
        int firstCandidate = -1;

        for (int i = 0; i < copiedRows; i++) {
            if (length(source[i]) == columnCount) {
                firstCandidate = i;
                break;
            }
        }

        if (firstCandidate < 0) {
            return source;
        }

        A[] snapshot = null;
        Object[] prefixes = null; // by written row, so repeated references to one row share a single snapshot

        if (copiedRows <= SMALL_ROW_IDENTITY_SCAN_LIMIT) {
            // For small copies, scanning written destination rows directly avoids allocating RowIdentityIndex
            // and calling System.identityHashCode while preserving identical prefix-sharing semantics.
            for (int i = firstCandidate; i < copiedRows; i++) {
                final A row = source[i];

                if (row == null || length(row) != columnCount) {
                    continue;
                }

                for (int k = 0; k < copiedRows; k++) {
                    if (a[destRowIndex + k] == row) {
                        if (length(source[k]) > 0) {
                            if (snapshot == null) {
                                snapshot = java.util.Arrays.copyOf(source, copiedRows);
                                prefixes = new Object[copiedRows];
                            }

                            if (prefixes[k] == null) {
                                prefixes[k] = copyArrayPrefix(row, copiedColumns);
                            }

                            snapshot[i] = (A) prefixes[k];
                        }

                        // Backing rows are identity-distinct, so at most one destination slot can match row.
                        break;
                    }
                }
            }

            return snapshot == null ? source : snapshot;
        }

        // A row is at risk only if this copy writes to it. The index scales with the overlap,
        // never with the unrelated rows of the matrix or an oversized source block.
        final RowIdentityIndex writtenRows = new RowIdentityIndex(a, copiedRows);

        for (int i = 0; i < copiedRows; i++) {
            if (length(source[i]) > 0) {
                writtenRows.add(destRowIndex + i);
            }
        }

        for (int i = firstCandidate; i < copiedRows; i++) {
            final A row = source[i];
            final int position = row == null || length(row) != columnCount ? -1 : writtenRows.indexOf(row);

            if (position >= 0) {
                if (snapshot == null) {
                    snapshot = java.util.Arrays.copyOf(source, copiedRows);
                    prefixes = new Object[copiedRows];
                }

                final int written = position - destRowIndex;

                if (prefixes[written] == null) {
                    prefixes[written] = copyArrayPrefix(row, copiedColumns);
                }

                snapshot[i] = (A) prefixes[written];
            }
        }

        return snapshot == null ? source : snapshot;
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
    protected static int toArrayLength(final long count) throws IllegalStateException {
        if (count < 0) {
            throw new IllegalStateException("Matrix stream element count cannot be negative: " + count);
        }

        if (count > Integer.MAX_VALUE) {
            throw new IllegalStateException("Matrix stream too large to convert to array: " + count + " elements");
        }

        return (int) count;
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
     * Validates and, if necessary, allocates the destination array for a stream-of-streams
     * {@code toArray(A[])} operation.
     *
     * <p>When {@code len > 0} and {@code target}'s component type is not a supertype of
     * {@code baseStreamClass}, this method probes only the first element via {@code firstElement}
     * before allocating a resized array so an incompatible target array fails with
     * {@link ArrayStoreException} without wasting a large throwaway allocation.</p>
     *
     * @param <A> the destination array element type
     * @param target the caller-supplied destination array; must not be {@code null}
     * @param len the non-negative number of elements to store
     * @param baseStreamClass the stream interface or base class guaranteed to be produced by the iterator
     * @param firstElement supplier for a sample element used only when {@code len > 0} and
     *        {@code target}'s component type is narrower than or unrelated to {@code baseStreamClass}
     * @return {@code target} if it is large enough (or {@code len == 0}), otherwise a newly allocated
     *         array of length {@code len} with the same runtime type as {@code target}
     * @throws NullPointerException if {@code target} is {@code null}
     * @throws ArrayStoreException if {@code len > 0} and the sampled element cannot be stored in {@code target}
     */
    static <A> A[] prepareStreamArray(final A[] target, final int len, final Class<?> baseStreamClass, final Supplier<?> firstElement)
            throws NullPointerException, ArrayStoreException {
        if (target == null) {
            throw new NullPointerException();
        }

        if (len == 0) {
            return target;
        }

        final Class<?> componentType = target.getClass().getComponentType();

        if (!componentType.isAssignableFrom(baseStreamClass)) {
            // Target may be a concrete subclass array (e.g. ArrayIntStream[]) or an incompatible type (e.g. String[]);
            // probe only the first element before resizing to avoid a large throwaway allocation on ArrayStoreException.
            final Object sample = firstElement.get();

            if (sample != null && !componentType.isInstance(sample)) {
                throw new ArrayStoreException(sample.getClass().getName());
            }
        }

        return target.length < len ? newDestinationArray(target, len) : target;
    }

    /**
     * Creates a lazy outer stream yielding {@code streamCount} empty inner streams without capturing any
     * matrix instance or backing row storage (used by {@code rowStreams} on {@code N x 0} matrices and
     * {@code columnStreams} on {@code 0 x N} matrices).
     *
     * @param <S> the inner stream type
     * @param streamCount the positive number of empty inner streams to emit
     * @param baseStreamClass the stream interface or base class guaranteed to be produced
     * @param emptyStreamSupplier supplier returning an empty inner stream instance
     * @return a lazy stream of {@code streamCount} empty inner streams
     */
    static <S> Stream<S> emptyInnerStreams(final int streamCount, final Class<?> baseStreamClass, final Supplier<S> emptyStreamSupplier) {
        return Stream.of(new ObjIteratorEx<S>() {
            private int remaining = streamCount;

            @Override
            public boolean hasNext() {
                return remaining > 0;
            }

            @Override
            public S next() {
                if (remaining <= 0) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                remaining--;
                return emptyStreamSupplier.get();
            }

            @Override
            public void advance(final long n) {
                if (n <= 0 || remaining <= 0) {
                    return;
                }

                remaining = n >= remaining ? 0 : remaining - (int) n;
            }

            @Override
            protected boolean advanceReportingEnd(final long n) {
                if (n <= 0) {
                    return false;
                }

                final boolean pastEnd = n > remaining;
                remaining = n >= remaining ? 0 : remaining - (int) n;
                return pastEnd;
            }

            @Override
            public long count() {
                final int rem = remaining;
                remaining = 0;
                return rem;
            }

            @Override
            public List<S> toList() {
                final int len = remaining;
                remaining = 0;
                final List<S> list = new ArrayList<>(len);

                // StreamBase instances are single-use/closeable, so every row/column slot must receive its own fresh empty stream.
                for (int i = 0; i < len; i++) {
                    list.add(emptyStreamSupplier.get());
                }

                return list;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T> T[] toArray(T[] c) throws NullPointerException, ArrayStoreException {
                final int len = remaining;
                c = prepareStreamArray(c, len, baseStreamClass, emptyStreamSupplier);
                remaining = 0;

                for (int i = 0; i < len; i++) {
                    c[i] = (T) emptyStreamSupplier.get();
                }

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }
        });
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
    protected static void checkNonNegativeShape(final int rowCount, final int columnCount) throws IllegalArgumentException {
        N.checkArgument(rowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.rowCount, rowCount);
        N.checkArgument(columnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.columnCount, columnCount);
    }

    /**
     * Returns {@code ceil(dividend / divisor)} for a non-negative {@code dividend} and a positive {@code divisor};
     * that is, the smallest non-negative integer {@code n} such that {@code n * divisor >= dividend}.
     *
     * <p>Used by reshape operations to compute the number of rows required to hold every element for a fixed
     * column count.</p>
     *
     * @param dividend the non-negative dividend (for example the matrix element count)
     * @param divisor the positive divisor (for example the target column count)
     * @return {@code ceil(dividend / divisor)}
     * @throws ArithmeticException if {@code divisor} is zero
     */
    protected static long ceilDiv(final long dividend, final long divisor) throws ArithmeticException {
        return Math.ceilDiv(dividend, divisor);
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
    protected static String formatMsg(final String template, final Object... args) throws RuntimeException {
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
     * For object matrices, this returns the backing array component type, or an explicit element type selected by the factory;
     * it may be a supertype of individual stored values.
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
     * Returns a new matrix that is the transpose of this matrix.
     * The transpose operation swaps rows and columns, so the element at position {@code (i, j)}
     * in the original matrix appears at position {@code (j, i)} in the transposed matrix. The resulting
     * matrix has dimensions swapped ({@code rowCount × columnCount} becomes {@code columnCount × rowCount}).
     * The original matrix is not modified. A primitive {@code 0 x 0} result is canonicalized to its
     * type's shared empty instance.
     *
     * <p>Transpose formula: element at position {@code (i, j)} in the original matrix
     * moves to position {@code (j, i)} in the transposed matrix.</p>
     *
     * <p>The transpose is a fundamental matrix operation used in linear algebra,
     * statistics, and many matrix algorithms.</p>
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
        N.checkArgument(newRowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newRowCount, newRowCount);
        N.checkArgument(newColumnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newColumnCount, newColumnCount);
        final long newElementCount = (long) newRowCount * newColumnCount;
        N.checkArgument(newElementCount == elementCount, "New shape [{}x{}={}] must contain exactly the existing {} elements", newRowCount, newColumnCount,
                newElementCount, elementCount);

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
     * <p>The new row count is calculated as: {@code ceiling(elementCount / newColumnCount)}</p>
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
        N.checkArgument(newColumnCount > 0, "{} must be positive: {}", cs.newColumnCount, newColumnCount);

        final long newRowCount = ceilDiv(elementCount, newColumnCount);

        N.checkArgument(newRowCount <= Integer.MAX_VALUE, "Reshaped row count overflow: ceil({} / {}) = {} exceeds Integer.MAX_VALUE", elementCount,
                newColumnCount, newRowCount);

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
     * Newly introduced cells are filled with the type's default value (e.g. {@code 0} for primitives,
     * {@code null} for object matrices). The original matrix is not modified. A primitive {@code 0 x 0}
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
     * Row arrays are reordered rather than their contents being copied, so existing row views
     * retain their contents and refer to the reflected row positions afterward.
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
    public abstract void flipVerticallyInPlace();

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
     * The returned list is a new instance; modifications to it do not affect this matrix.
     *
     * <p>The flattening operation converts a two-dimensional matrix structure into a one-dimensional sequence,
     * which is useful for operations that work on linear data structures.</p>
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
     * @throws ArrayStoreException for an object matrix if a modified value cannot be copied back
     *         into its backing row's runtime component type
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
        N.checkArgNotNull(action, cs.action);

        if (elementCount == 0) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(0, rowCount, 0, columnCount, elementBytes(), (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    for (int j = fromCol; j < toCol; j++) {
                        action.accept(i, j);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                for (int j = 0; j < columnCount; j++) {
                    action.accept(i, j);
                }
            }
        }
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
            Matrices.forEachBlockInParallel(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, elementBytes(), (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    for (int j = fromCol; j < toCol; j++) {
                        action.accept(i, j);
                    }
                }
            });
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
    @SuppressWarnings("unchecked")
    public <E extends Exception> void forEachIndices(final Throwables.BiIntObjConsumer<? super M, E> action) throws IllegalArgumentException, E {
        N.checkArgNotNull(action, cs.action);

        if (elementCount == 0) {
            return;
        }

        final M matrix = (M) this;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(0, rowCount, 0, columnCount, elementBytes(), (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    for (int j = fromCol; j < toCol; j++) {
                        action.accept(i, j, matrix);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                for (int j = 0; j < columnCount; j++) {
                    action.accept(i, j, matrix);
                }
            }
        }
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
            Matrices.forEachBlockInParallel(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, elementBytes(), (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    for (int j = fromCol; j < toCol; j++) {
                        action.accept(i, j, matrix);
                    }
                }
            });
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

        return count == 0 ? Stream.empty() : Stream.of(points, 0, count);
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

        final boolean hasUp = rowIndex > 0;
        final boolean hasDown = rowIndex < rowCount - 1;
        final boolean hasLeft = columnIndex > 0;
        final boolean hasRight = columnIndex < columnCount - 1;

        if (!hasUp && !hasDown && !hasLeft && !hasRight) {
            return Stream.empty();
        }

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
        final int len = diagonalLength();
        return len == 0 ? Stream.empty() : diagonalPointStream(len, columnCount, false);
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
        return len == 0 ? Stream.empty() : diagonalPointStream(len, columnCount, true);
    }

    /**
     * Creates a lazy main-diagonal or anti-diagonal stream of {@link Point} coordinates without
     * capturing a matrix instance, supporting O(1) {@code count()} and {@code advance(long)} and
     * fail-fast {@code toArray(T[])} assignability checks before allocation or consumption.
     */
    private static Stream<Point> diagonalPointStream(final int diagonalLen, final int columns, final boolean anti) {
        return Stream.of(new ObjIteratorEx<Point>() {
            private int cursor = 0;

            @Override
            public boolean hasNext() {
                return cursor < diagonalLen;
            }

            @Override
            public Point next() {
                if (cursor >= diagonalLen) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int i = cursor++;
                return Point.of(i, anti ? columns - 1 - i : i);
            }

            @Override
            public void advance(final long n) {
                if (n <= 0 || cursor >= diagonalLen) {
                    return;
                }

                final int rem = diagonalLen - cursor;
                cursor = n >= rem ? diagonalLen : cursor + (int) n;
            }

            @Override
            protected boolean advanceReportingEnd(final long n) {
                if (n <= 0) {
                    return false;
                }

                final int rem = diagonalLen - cursor;
                final boolean pastEnd = n > rem;
                cursor = n >= rem ? diagonalLen : cursor + (int) n;
                return pastEnd;
            }

            @Override
            public long count() {
                final int rem = diagonalLen - cursor;
                cursor = diagonalLen;
                return rem;
            }

            @Override
            public List<Point> toList() {
                final int start = cursor;
                final int len = diagonalLen - start;
                cursor = diagonalLen;
                final List<Point> list = new ArrayList<>(len);

                if (anti) {
                    for (int i = start; i < diagonalLen; i++) {
                        list.add(Point.of(i, columns - 1 - i));
                    }
                } else {
                    for (int i = start; i < diagonalLen; i++) {
                        list.add(Point.of(i, i));
                    }
                }

                return list;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T> T[] toArray(T[] c) throws NullPointerException, ArrayStoreException {
                if (c == null) {
                    throw new NullPointerException();
                }

                final int start = cursor;
                final int len = diagonalLen - start;

                if (len > 0 && !c.getClass().getComponentType().isAssignableFrom(Point.class)) {
                    throw new ArrayStoreException("Cannot store " + Point.class.getName() + " in " + c.getClass().getName());
                }

                if (c.length < len) {
                    c = newDestinationArray(c, len);
                }

                cursor = diagonalLen;
                int k = 0;

                if (anti) {
                    for (int i = start; i < diagonalLen; i++) {
                        c[k++] = (T) Point.of(i, columns - 1 - i);
                    }
                } else {
                    for (int i = start; i < diagonalLen; i++) {
                        c[k++] = (T) Point.of(i, i);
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
     * Returns the number of elements in either diagonal, stopping at the first matrix boundary.
     *
     * @return {@code min(rowCount, columnCount)}
     */
    protected final int diagonalLength() {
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
        return Stream.of(new ObjIteratorEx<Point>() {
            private int row = fromRowIndex;
            private int col = 0;

            private long remaining() {
                return row >= toRowIndex ? 0L : ((long) (toRowIndex - row)) * columns - col;
            }

            @Override
            public boolean hasNext() {
                return row < toRowIndex;
            }

            @Override
            public Point next() {
                if (row >= toRowIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final Point point = Point.of(row, col);

                if (++col == columns) {
                    col = 0;
                    row++;
                }

                return point;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0 || row >= toRowIndex) {
                    return;
                }

                final long rem = remaining();

                if (n >= rem) {
                    row = toRowIndex;
                    col = 0;
                    return;
                }

                final long offset = col + n;
                row += (int) (offset / columns);
                col = (int) (offset % columns);
            }

            @Override
            protected boolean advanceReportingEnd(final long n) {
                if (n <= 0) {
                    return false;
                }

                final boolean pastEnd = n > remaining();
                advance(n);
                return pastEnd;
            }

            @Override
            public long count() {
                final long rem = remaining();
                row = toRowIndex;
                col = 0;
                return rem;
            }

            /**
             * {@inheritDoc}
             *
             * @throws IllegalStateException if the number of remaining elements exceeds {@link Integer#MAX_VALUE};
             *         no elements are consumed
             */
            @Override
            public List<Point> toList() throws IllegalStateException {
                final int len = toArrayLength(remaining());
                final List<Point> list = new ArrayList<>(len);

                while (row < toRowIndex) {
                    for (int c = col; c < columns; c++) {
                        list.add(Point.of(row, c));
                    }

                    row++;
                    col = 0;
                }

                return list;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T> T[] toArray(T[] c) throws IllegalStateException, NullPointerException, ArrayStoreException {
                final int len = toArrayLength(remaining());

                // State before argument, as the throws clause orders them: a too-large remainder throws
                // IllegalStateException even for a null array.
                if (c == null) {
                    throw new NullPointerException();
                }

                if (len > 0 && !c.getClass().getComponentType().isAssignableFrom(Point.class)) {
                    throw new ArrayStoreException("Cannot store " + Point.class.getName() + " in " + c.getClass().getName());
                }

                if (c.length < len) {
                    c = newDestinationArray(c, len);
                }

                // Point.class assignability was verified upfront, so the fill loop cannot throw
                // ArrayStoreException; hoisting the cursor avoids per-element field writes before exhaustion.
                int k = 0;
                int r = row;
                int cIdx = col;

                while (r < toRowIndex) {
                    for (; cIdx < columns; cIdx++) {
                        c[k++] = (T) Point.of(r, cIdx);
                    }

                    r++;
                    cIdx = 0;
                }

                row = toRowIndex;
                col = 0;

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }
        });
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
        return Stream.of(new ObjIteratorEx<Point>() {
            private int row = 0;
            private int col = fromColumnIndex;

            private long remaining() {
                return col >= toColumnIndex ? 0L : ((long) (toColumnIndex - col)) * rows - row;
            }

            @Override
            public boolean hasNext() {
                return col < toColumnIndex;
            }

            @Override
            public Point next() {
                if (col >= toColumnIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final Point point = Point.of(row, col);

                if (++row == rows) {
                    row = 0;
                    col++;
                }

                return point;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0 || col >= toColumnIndex) {
                    return;
                }

                final long rem = remaining();

                if (n >= rem) {
                    row = 0;
                    col = toColumnIndex;
                    return;
                }

                final long offset = row + n;
                col += (int) (offset / rows);
                row = (int) (offset % rows);
            }

            @Override
            protected boolean advanceReportingEnd(final long n) {
                if (n <= 0) {
                    return false;
                }

                final boolean pastEnd = n > remaining();
                advance(n);
                return pastEnd;
            }

            @Override
            public long count() {
                final long rem = remaining();
                row = 0;
                col = toColumnIndex;
                return rem;
            }

            /**
             * {@inheritDoc}
             *
             * @throws IllegalStateException if the number of remaining elements exceeds {@link Integer#MAX_VALUE};
             *         no elements are consumed
             */
            @Override
            public List<Point> toList() throws IllegalStateException {
                final int len = toArrayLength(remaining());
                final List<Point> list = new ArrayList<>(len);

                while (col < toColumnIndex) {
                    for (int r = row; r < rows; r++) {
                        list.add(Point.of(r, col));
                    }

                    row = 0;
                    col++;
                }

                return list;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T> T[] toArray(T[] c) throws IllegalStateException, NullPointerException, ArrayStoreException {
                final int len = toArrayLength(remaining());

                // State before argument, as the throws clause orders them: a too-large remainder throws
                // IllegalStateException even for a null array.
                if (c == null) {
                    throw new NullPointerException();
                }

                if (len > 0 && !c.getClass().getComponentType().isAssignableFrom(Point.class)) {
                    throw new ArrayStoreException("Cannot store " + Point.class.getName() + " in " + c.getClass().getName());
                }

                if (c.length < len) {
                    c = newDestinationArray(c, len);
                }

                // Point.class assignability was verified upfront, so the fill loop cannot throw
                // ArrayStoreException; hoisting the cursor avoids per-element field writes before exhaustion.
                int k = 0;
                int r = row;
                int cIdx = col;

                while (cIdx < toColumnIndex) {
                    for (; r < rows; r++) {
                        c[k++] = (T) Point.of(r, cIdx);
                    }

                    r = 0;
                    cIdx++;
                }

                row = 0;
                col = toColumnIndex;

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }
        });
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
            return emptyInnerStreams(toRowIndex - fromRowIndex, Stream.class, Stream::empty);
        }

        // Delegate to a static helper so the iterator cannot capture this matrix and retain its backing rows.
        return rowPointStreams(fromRowIndex, toRowIndex, columnCount);
    }

    /**
     * Creates a lazy outer stream of per-row {@link Point} streams with O(1) {@code count()}/{@code advance(long)}
     * and fail-fast {@code toArray(T[])} validation.
     */
    private static Stream<Stream<Point>> rowPointStreams(final int fromRowIndex, final int toRowIndex, final int columns) {
        return Stream.of(new ObjIteratorEx<Stream<Point>>() {
            private int cursor = fromRowIndex;

            @Override
            public boolean hasNext() {
                return cursor < toRowIndex;
            }

            @Override
            public Stream<Point> next() {
                if (cursor >= toRowIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int r = cursor++;
                return rowMajorPointStream(r, r + 1, columns);
            }

            @Override
            public void advance(final long n) {
                if (n <= 0 || cursor >= toRowIndex) {
                    return;
                }

                final int rem = toRowIndex - cursor;
                cursor = n >= rem ? toRowIndex : cursor + (int) n;
            }

            @Override
            protected boolean advanceReportingEnd(final long n) {
                if (n <= 0) {
                    return false;
                }

                final int rem = toRowIndex - cursor;
                final boolean pastEnd = n > rem;
                cursor = n >= rem ? toRowIndex : cursor + (int) n;
                return pastEnd;
            }

            @Override
            public long count() {
                final int rem = toRowIndex - cursor;
                cursor = toRowIndex;
                return rem;
            }

            @Override
            public List<Stream<Point>> toList() {
                final int start = cursor;
                final List<Stream<Point>> list = new ArrayList<>(toRowIndex - start);
                cursor = toRowIndex;

                for (int r = start; r < toRowIndex; r++) {
                    list.add(rowMajorPointStream(r, r + 1, columns));
                }

                return list;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T> T[] toArray(T[] c) throws NullPointerException, ArrayStoreException {
                final int start = cursor;
                final int len = toRowIndex - start;
                c = prepareStreamArray(c, len, Stream.class, () -> rowMajorPointStream(start, start + 1, columns));
                cursor = toRowIndex;

                for (int k = 0; k < len; k++) {
                    final int r = start + k;
                    c[k] = (T) rowMajorPointStream(r, r + 1, columns);
                }

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }
        });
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
            return emptyInnerStreams(toColumnIndex - fromColumnIndex, Stream.class, Stream::empty);
        }

        // Delegate to a static helper so the iterator cannot capture this matrix and retain its backing rows.
        return columnPointStreams(fromColumnIndex, toColumnIndex, rowCount);
    }

    /**
     * Creates a lazy outer stream of per-column {@link Point} streams with O(1) {@code count()}/{@code advance(long)}
     * and fail-fast {@code toArray(T[])} validation.
     */
    private static Stream<Stream<Point>> columnPointStreams(final int fromColumnIndex, final int toColumnIndex, final int rows) {
        return Stream.of(new ObjIteratorEx<Stream<Point>>() {
            private int cursor = fromColumnIndex;

            @Override
            public boolean hasNext() {
                return cursor < toColumnIndex;
            }

            @Override
            public Stream<Point> next() {
                if (cursor >= toColumnIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int col = cursor++;
                return columnMajorPointStream(col, col + 1, rows);
            }

            @Override
            public void advance(final long n) {
                if (n <= 0 || cursor >= toColumnIndex) {
                    return;
                }

                final int rem = toColumnIndex - cursor;
                cursor = n >= rem ? toColumnIndex : cursor + (int) n;
            }

            @Override
            protected boolean advanceReportingEnd(final long n) {
                if (n <= 0) {
                    return false;
                }

                final int rem = toColumnIndex - cursor;
                final boolean pastEnd = n > rem;
                cursor = n >= rem ? toColumnIndex : cursor + (int) n;
                return pastEnd;
            }

            @Override
            public long count() {
                final int rem = toColumnIndex - cursor;
                cursor = toColumnIndex;
                return rem;
            }

            @Override
            public List<Stream<Point>> toList() {
                final int start = cursor;
                final List<Stream<Point>> list = new ArrayList<>(toColumnIndex - start);
                cursor = toColumnIndex;

                for (int col = start; col < toColumnIndex; col++) {
                    list.add(columnMajorPointStream(col, col + 1, rows));
                }

                return list;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T> T[] toArray(T[] c) throws NullPointerException, ArrayStoreException {
                final int start = cursor;
                final int len = toColumnIndex - start;
                c = prepareStreamArray(c, len, Stream.class, () -> columnMajorPointStream(start, start + 1, rows));
                cursor = toColumnIndex;

                for (int k = 0; k < len; k++) {
                    final int col = start + k;
                    c[k] = (T) columnMajorPointStream(col, col + 1, rows);
                }

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }
        });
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
    public abstract ES rowMajorStream(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException;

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
    public abstract ES columnMajorStream(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException;

    /**
     * Returns a stream of row streams.
     * Each element in the outer stream is a stream representing one row of the matrix.
     * This allows for per-row processing using stream operations.
     *
     * <p>This is equivalent to calling {@code rowStreams(0, rowCount)}.</p>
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
    public abstract RS rowStreams(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException;

    /**
     * Returns a stream of column streams.
     * Each element in the outer stream is a stream representing one column of the matrix.
     * This allows for per-column processing using stream operations.
     *
     * <p>This is equivalent to calling {@code columnStreams(0, columnCount)}.</p>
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
    public abstract RS columnStreams(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException;

    /**
     * Executes the specified action with this matrix as the parameter.
     * This method enables the functional programming pattern of passing the matrix to a consumer function
     * for side-effect operations such as logging, validation, or modification.
     *
     * <p>This method is useful for performing operations on the matrix without returning a value,
     * such as printing, logging, or passing to utility methods that expect a consumer.</p>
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
     * Applies the specified function to this matrix and returns the result.
     * This method enables fluent-style transformations where the matrix needs to be passed to a function.
     *
     * <p>This method is useful for extracting values from the matrix or transforming it
     * into a different type while maintaining a fluent interface.</p>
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
     * Java-escapes each code unit (for example {@code ['a', '\n']}); object matrices format elements with
     * {@link N#toString(Object)}, except that an {@code Object[]} element is formatted with
     * {@link N#deepToString(Object[])}, so an array that (directly or indirectly) contains itself renders the
     * repeated reference as {@code [...]} instead of overflowing the stack.</p>
     *
     * <p>An object matrix is appended cell by cell. A primitive matrix's rendering reaches an {@code output} other than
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

            // Never build the complete rendering first: that can temporarily double the memory needed for a
            // large matrix and defeats Appendable's purpose for writers and other incremental sinks.
            // Dispatch once on the outer 2D array type (AbstractMatrix is sealed to Matrix and the
            // 8 primitive matrices) and fast-path StringBuilder to avoid per-element String allocations.
            if (a instanceof Object[][] rows) {
                // Appended cell by cell, so everything rendered before an element's toString() throws has reached output.
                if (output instanceof StringBuilder sb) {
                    // An element may render as "" (an empty CharSequence), so only the brackets, separators and line breaks
                    // are certain: four million empty strings are exactly 8,000,000 characters.
                    ensureStringBuilderCapacity(sb, 0);
                }

                for (int i = 0; i < rowCount; i++) {
                    if (i > 0) {
                        output.append(ARRAY_PRINT_SEPARATOR);
                    }

                    output.append('[');
                    final Object[] values = rows[i];

                    for (int j = 0; j < values.length; j++) {
                        if (j > 0) {
                            output.append(", ");
                        }

                        output.append(formatCellValue(values[j]));
                    }

                    output.append(']');
                }
            } else if (output instanceof StringBuilder sb) {
                appendPrimitiveRowsToStringBuilder(sb);
            } else {
                // Primitive cells cannot fail to render, so they are staged in bounded chunks: one Appendable call per
                // cell and separator (each synchronized on a StringWriter or PrintStream) made a 1000 x 1000 matrix
                // about 1.8-1.9x slower to append to a StringWriter, and 12-24x slower to a PrintStream.
                appendPrimitiveRowsInChunks(output);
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

    /**
     * Pre-sizes {@code sb} overflow-safely for appending this matrix's formatted rendering, reducing
     * repeated backing-buffer reallocations during {@link #appendTo(Appendable)}.
     *
     * <p>The requested capacity is the builder's current length plus a lower bound on the rendering length.
     * A row with {@code c >= 1} columns needs at least {@code (minElementChars + 2) * c} characters for its
     * elements, brackets and separators. A row with no columns needs two characters for {@code []}.
     * Each newline between rows adds one character.</p>
     *
     * <p>A builder with enough remaining capacity for the rendering needs no growth. When growth is required,
     * {@link StringBuilder#ensureCapacity(int)} may allocate more than requested. An earlier estimate of eight
     * characters per {@code int} caused a builder sized exactly for 4,000,000 zeros to grow and run out of memory.</p>
     *
     * @param sb the non-{@code null} destination builder
     * @param minElementChars the fewest characters any element can render as: {@code 1} for an integral value,
     *        {@code 3} for a {@code char} ({@code 'x'}), {@code float} or {@code double} ({@code 0.0}), {@code 4} for a
     *        {@code boolean} ({@code true}), and {@code 0} for a generic element (whose {@code toString()} may be empty)
     */
    private void ensureStringBuilderCapacity(final StringBuilder sb, final int minElementChars) {
        if (rowCount == 0) {
            return;
        }

        // "[" + "]" per row, plus for c >= 1 columns: c elements of at least minElementChars and c - 1 separators of 2.
        final long minRowChars = columnCount == 0 ? 2L : (minElementChars + 2L) * columnCount;
        final long remainingBudget = (long) Integer.MAX_VALUE - sb.length() - (rowCount - 1L);

        // Compare by division so minRowChars * rowCount cannot overflow signed 64-bit long on huge logical shapes.
        if (remainingBudget >= 0 && minRowChars <= remainingBudget / rowCount) {
            sb.ensureCapacity((int) (sb.length() + minRowChars * rowCount + (rowCount - 1L)));
        }
    }

    /**
     * Appends all rows of a primitive matrix directly to a {@link StringBuilder}, avoiding
     * per-element {@link String#valueOf} allocations and per-row type dispatch.
     *
     * @param sb the non-{@code null} destination builder
     */
    private void appendPrimitiveRowsToStringBuilder(final StringBuilder sb) {
        if (a instanceof int[][] rows) {
            ensureStringBuilderCapacity(sb, 1);

            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    sb.append(ARRAY_PRINT_SEPARATOR);
                }

                sb.append('[');
                final int[] values = rows[i];

                for (int j = 0; j < values.length; j++) {
                    if (j > 0) {
                        sb.append(", ");
                    }

                    sb.append(values[j]);
                }

                sb.append(']');
            }
        } else if (a instanceof long[][] rows) {
            ensureStringBuilderCapacity(sb, 1);

            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    sb.append(ARRAY_PRINT_SEPARATOR);
                }

                sb.append('[');
                final long[] values = rows[i];

                for (int j = 0; j < values.length; j++) {
                    if (j > 0) {
                        sb.append(", ");
                    }

                    sb.append(values[j]);
                }

                sb.append(']');
            }
        } else if (a instanceof double[][] rows) {
            // Every double renders as at least 3 characters (e.g., "0.0", "NaN").
            ensureStringBuilderCapacity(sb, 3);

            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    sb.append(ARRAY_PRINT_SEPARATOR);
                }

                sb.append('[');
                final double[] values = rows[i];

                for (int j = 0; j < values.length; j++) {
                    if (j > 0) {
                        sb.append(", ");
                    }

                    sb.append(values[j]);
                }

                sb.append(']');
            }
        } else if (a instanceof float[][] rows) {
            // Every float renders as at least 3 characters (e.g., "0.0", "NaN").
            ensureStringBuilderCapacity(sb, 3);

            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    sb.append(ARRAY_PRINT_SEPARATOR);
                }

                sb.append('[');
                final float[] values = rows[i];

                for (int j = 0; j < values.length; j++) {
                    if (j > 0) {
                        sb.append(", ");
                    }

                    sb.append(values[j]);
                }

                sb.append(']');
            }
        } else if (a instanceof boolean[][] rows) {
            // Every boolean renders as "true" (4) or "false" (5).
            ensureStringBuilderCapacity(sb, 4);

            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    sb.append(ARRAY_PRINT_SEPARATOR);
                }

                sb.append('[');
                final boolean[] values = rows[i];

                for (int j = 0; j < values.length; j++) {
                    if (j > 0) {
                        sb.append(", ");
                    }

                    sb.append(values[j]);
                }

                sb.append(']');
            }
        } else if (a instanceof byte[][] rows) {
            ensureStringBuilderCapacity(sb, 1);

            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    sb.append(ARRAY_PRINT_SEPARATOR);
                }

                sb.append('[');
                final byte[] values = rows[i];

                for (int j = 0; j < values.length; j++) {
                    if (j > 0) {
                        sb.append(", ");
                    }

                    sb.append(values[j]);
                }

                sb.append(']');
            }
        } else if (a instanceof short[][] rows) {
            ensureStringBuilderCapacity(sb, 1);

            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    sb.append(ARRAY_PRINT_SEPARATOR);
                }

                sb.append('[');
                final short[] values = rows[i];

                for (int j = 0; j < values.length; j++) {
                    if (j > 0) {
                        sb.append(", ");
                    }

                    sb.append(values[j]);
                }

                sb.append(']');
            }
        } else if (a instanceof char[][] rows) {
            // Every quoted/escaped char renders as at least 3 characters (e.g., "'a'").
            ensureStringBuilderCapacity(sb, 3);

            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    sb.append(ARRAY_PRINT_SEPARATOR);
                }

                sb.append('[');
                final char[] values = rows[i];

                for (int j = 0; j < values.length; j++) {
                    if (j > 0) {
                        sb.append(", ");
                    }

                    CharMatrix.appendEscapedChar(sb, values[j]);
                }

                sb.append(']');
            }
        }
    }

    /**
     * The number of characters of a primitive matrix's rendering that {@link #appendTo(Appendable)} stages in a local
     * buffer before passing them, as one {@code String}, to a destination other than a {@link StringBuilder}.
     */
    private static final int APPEND_CHUNK_CHARS = 8192;

    /**
     * Appends all rows of a primitive matrix to a generic {@link Appendable} through a bounded staging buffer,
     * hoisting type dispatch out of the row loop. Whenever the buffer holds at least {@link #APPEND_CHUNK_CHARS}
     * characters, they are passed to {@code output} as one {@code String} (so an {@code Appendable} that keeps the
     * {@code CharSequence} it receives never sees the buffer change) and the buffer is cleared; the rest is passed on
     * at the end. The loops mirror {@link #appendPrimitiveRowsToStringBuilder(StringBuilder)}, which skips the
     * per-cell buffer check.
     *
     * @param output the non-{@code null} destination
     * @throws IOException if {@code output.append} throws an I/O exception
     */
    private void appendPrimitiveRowsInChunks(final Appendable output) throws IOException {
        final StringBuilder chunk = new StringBuilder((int) Math.min(APPEND_CHUNK_CHARS + 64L, estimateStringCapacity(rowCount, elementCount, 8)));

        if (columnCount == 0) {
            // Every element type renders a row without cells as "[]", and the loops below check the buffer only after a cell.
            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    chunk.append(ARRAY_PRINT_SEPARATOR);
                }

                chunk.append("[]");

                if (chunk.length() >= APPEND_CHUNK_CHARS) {
                    passChunk(chunk, output);
                }
            }
        } else if (a instanceof int[][] rows) {
            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    chunk.append(ARRAY_PRINT_SEPARATOR);
                }

                chunk.append('[');
                final int[] values = rows[i];

                for (int j = 0; j < values.length; j++) {
                    if (j > 0) {
                        chunk.append(", ");
                    }

                    chunk.append(values[j]);

                    if (chunk.length() >= APPEND_CHUNK_CHARS) {
                        passChunk(chunk, output);
                    }
                }

                chunk.append(']');
            }
        } else if (a instanceof long[][] rows) {
            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    chunk.append(ARRAY_PRINT_SEPARATOR);
                }

                chunk.append('[');
                final long[] values = rows[i];

                for (int j = 0; j < values.length; j++) {
                    if (j > 0) {
                        chunk.append(", ");
                    }

                    chunk.append(values[j]);

                    if (chunk.length() >= APPEND_CHUNK_CHARS) {
                        passChunk(chunk, output);
                    }
                }

                chunk.append(']');
            }
        } else if (a instanceof double[][] rows) {
            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    chunk.append(ARRAY_PRINT_SEPARATOR);
                }

                chunk.append('[');
                final double[] values = rows[i];

                for (int j = 0; j < values.length; j++) {
                    if (j > 0) {
                        chunk.append(", ");
                    }

                    chunk.append(values[j]);

                    if (chunk.length() >= APPEND_CHUNK_CHARS) {
                        passChunk(chunk, output);
                    }
                }

                chunk.append(']');
            }
        } else if (a instanceof float[][] rows) {
            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    chunk.append(ARRAY_PRINT_SEPARATOR);
                }

                chunk.append('[');
                final float[] values = rows[i];

                for (int j = 0; j < values.length; j++) {
                    if (j > 0) {
                        chunk.append(", ");
                    }

                    chunk.append(values[j]);

                    if (chunk.length() >= APPEND_CHUNK_CHARS) {
                        passChunk(chunk, output);
                    }
                }

                chunk.append(']');
            }
        } else if (a instanceof boolean[][] rows) {
            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    chunk.append(ARRAY_PRINT_SEPARATOR);
                }

                chunk.append('[');
                final boolean[] values = rows[i];

                for (int j = 0; j < values.length; j++) {
                    if (j > 0) {
                        chunk.append(", ");
                    }

                    chunk.append(values[j]);

                    if (chunk.length() >= APPEND_CHUNK_CHARS) {
                        passChunk(chunk, output);
                    }
                }

                chunk.append(']');
            }
        } else if (a instanceof byte[][] rows) {
            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    chunk.append(ARRAY_PRINT_SEPARATOR);
                }

                chunk.append('[');
                final byte[] values = rows[i];

                for (int j = 0; j < values.length; j++) {
                    if (j > 0) {
                        chunk.append(", ");
                    }

                    chunk.append(values[j]);

                    if (chunk.length() >= APPEND_CHUNK_CHARS) {
                        passChunk(chunk, output);
                    }
                }

                chunk.append(']');
            }
        } else if (a instanceof short[][] rows) {
            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    chunk.append(ARRAY_PRINT_SEPARATOR);
                }

                chunk.append('[');
                final short[] values = rows[i];

                for (int j = 0; j < values.length; j++) {
                    if (j > 0) {
                        chunk.append(", ");
                    }

                    chunk.append(values[j]);

                    if (chunk.length() >= APPEND_CHUNK_CHARS) {
                        passChunk(chunk, output);
                    }
                }

                chunk.append(']');
            }
        } else if (a instanceof char[][] rows) {
            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    chunk.append(ARRAY_PRINT_SEPARATOR);
                }

                chunk.append('[');
                final char[] values = rows[i];

                for (int j = 0; j < values.length; j++) {
                    if (j > 0) {
                        chunk.append(", ");
                    }

                    CharMatrix.appendEscapedChar(chunk, values[j]);

                    if (chunk.length() >= APPEND_CHUNK_CHARS) {
                        passChunk(chunk, output);
                    }
                }

                chunk.append(']');
            }
        }

        if (chunk.length() > 0) {
            output.append(chunk.toString());
        }
    }

    /**
     * Passes the staged characters to {@code sink} as one {@code String} and clears the staging buffer.
     *
     * @param chunk the non-{@code null} staging buffer
     * @param sink the non-{@code null} destination
     * @throws IOException if {@code sink} throws an I/O exception
     */
    private static void passChunk(final StringBuilder chunk, final Appendable sink) throws IOException {
        sink.append(chunk.toString());
        chunk.setLength(0);
    }

    /**
     * Formats a single generic cell value as text, routing {@code Object[]} values through
     * {@link N#deepToString(Object[])} so cyclic reference-array graphs render safely as {@code "[...]"}
     * instead of recursing until {@link StackOverflowError}.
     *
     * @param value the cell value to render, possibly {@code null}
     * @return the rendered string form
     */
    static String formatCellValue(final Object value) {
        return value instanceof Object[] arr ? N.deepToString(arr) : N.toString(value);
    }

    /**
     * Appends one rendered element using this matrix's textual element contract. Subclasses may override
     * when their textual contract is not the element's ordinary string form (for example escaped chars
     * in {@link CharMatrix}).
     *
     * <p>Because {@code AbstractMatrix} is sealed, {@link #appendTo(Appendable)} bypasses per-cell calls
     * to this hook and runs specialized type-dispatched loops for {@link Matrix} and the primitive
     * matrix implementations that mirror the same textual contract (including {@link CharMatrix}
     * escaping).</p>
     *
     * @param output the non-{@code null} destination
     * @param value the boxed element value, possibly {@code null}
     * @throws IllegalArgumentException if {@code output} is {@code null}
     * @throws RuntimeException if rendering {@code value} or calling {@code output.append} throws an unchecked exception
     * @throws IOException if {@code output.append} throws an I/O exception
     */
    protected void appendElementForOutput(final Appendable output, final Object value) throws IllegalArgumentException, RuntimeException, IOException {
        N.checkArgNotNull(output, cs.output);
        output.append(formatCellValue(value));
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
     *   <li>Object matrices render elements using {@link N#toString(Object)}, which formats array-valued
     *       elements by content and ordinary objects through their {@code toString()} method;
     *       a {@code null} element is rendered as {@code "null"}. An {@code Object[]} element is rendered with
     *       {@link N#deepToString(Object[])} instead, so an array that contains itself renders the repeated
     *       reference as {@code [...]} rather than overflowing the stack</li>
     * </ul>
     *
     * <p>Output is written to {@code System.out} followed by a trailing line separator. To capture the
     * formatted rendering without a trailing line separator instead of printing it, use
     * {@link #appendTo(Appendable)}.</p>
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
        N.println(toMultilineString());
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
     * Returns the in-memory byte width of one cell in this matrix's row arrays, used to size parallel
     * column bands at least two cache lines wide to prevent false sharing across worker threads.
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
    protected abstract int length(A row);

    /**
     * Validates that the specified row index is within the bounds of this matrix (range {@code [0, rowCount)}).
     * This is a helper method used internally to enforce index validity before row access or mutation.
     *
     * @param rowIndex the row index to validate (must be in range [0, rowCount))
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     */
    protected void checkRowIndex(final int rowIndex) throws IndexOutOfBoundsException {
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
    protected void checkColumnIndex(final int columnIndex) throws IndexOutOfBoundsException {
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
    protected void checkRowColumnIndex(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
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
     * slower and several times larger. The table length is a power of two of at least twice the
     * capacity, so linear probing always reaches an empty slot. Above {@link #MAX_TABLE_CAPACITY}
     * entries that length would exceed the maximum array length, so such (multi-gigabyte) inputs
     * switch to a chained layout instead: {@link #MAX_CHAINED_BUCKET_COUNT} bucket heads plus one
     * {@code int} link per position, which holds any number of entries an array can index.</p>
     */
    static final class RowIdentityIndex {
        /** The largest capacity whose table length, at most four slots per entry, stays below {@code 2^31}. */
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

            // Fall back to chaining if a direct 3-arg caller requests open-addressing above MAX_TABLE_CAPACITY,
            // since highestOneBit(capacity - 1) << 2 would otherwise overflow to Integer.MIN_VALUE.
            final int effectiveChainedBuckets = chainedBucketCount == 0 && capacity > MAX_TABLE_CAPACITY ? MAX_CHAINED_BUCKET_COUNT : chainedBucketCount;

            if (effectiveChainedBuckets == 0) {
                table = new int[Integer.highestOneBit(Math.max(capacity, 2) - 1) << 2];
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
         * <p>Callers must add at most the {@code capacity} distinct entries specified at construction;
         * in open-addressing mode, exceeding the configured capacity can exhaust empty slots and cause
         * probing to fail to terminate.</p>
         *
         * @param position the position in {@code rows} to index; must be within {@code [0, rows.length)}
         * @return the position of an already indexed row that is the same object, or {@code -1} if the position was added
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

            for (int slot = slotOf(row);; slot = (slot + 1) & mask) {
                final int entry = table[slot];

                if (entry == 0) {
                    table[slot] = position + 1;
                    return -1;
                } else if (rows[entry - 1] == row) {
                    return entry - 1;
                }
            }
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

            for (int slot = slotOf(row);; slot = (slot + 1) & mask) {
                final int entry = table[slot];

                if (entry == 0) {
                    return -1;
                } else if (rows[entry - 1] == row) {
                    return entry - 1;
                }
            }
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
