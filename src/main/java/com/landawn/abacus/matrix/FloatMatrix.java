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
import java.util.List;
import java.util.NoSuchElementException;
import java.util.random.RandomGenerator;

import com.landawn.abacus.util.Arrays;
import com.landawn.abacus.util.FloatList;
import com.landawn.abacus.util.InternalUtil;
import com.landawn.abacus.util.N;
import com.landawn.abacus.util.Objectory;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.u.OptionalFloat;
import com.landawn.abacus.util.stream.FloatIteratorEx;
import com.landawn.abacus.util.stream.FloatStream;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

/**
 * Matrix implementation backed by a rectangular {@code float[][]}.
 *
 * <p>This type specializes {@link AbstractMatrix} for {@code float} values while keeping the data in
 * a validated backing array. The constructor and {@link #wrap(float[]...)} copy the outer array but
 * share its row arrays. {@link #copyOf(float[]...)}, conversions, and mapping operations do not share mutable
 * cell storage with a non-empty source; operations producing a {@code 0 x 0} primitive matrix return that
 * type's shared empty singleton (while {@link #boxed()} and {@link #mapToObj(Throwables.FloatFunction, Class)}
 * return a newly allocated typed {@link Matrix}), and {@code 0 x N} and {@code N x 0} results keep their shape.</p>
 *
 * <p>Cells introduced by growth or reshaping default to {@code 0.0f} unless an overload accepts an
 * explicit fill value.</p>
 *
 * <p><b>IEEE 754 semantics:</b> elements are IEEE 754 single-precision values. Be aware that
 * {@code NaN != NaN} under {@code ==}, that {@code +0.0f} and {@code -0.0f} compare equal under
 * {@code ==} but have different bit patterns, and that {@code +Infinity}/{@code -Infinity}
 * propagate through arithmetic. Equality on this matrix uses
 * {@link Float#floatToIntBits(float)} semantics (so {@code NaN} equals {@code NaN} and
 * {@code +0.0f} does <em>not</em> equal {@code -0.0f}); see {@link #equals(Object)}.</p>
 *
 * <p><b>Aggregations:</b> this class does not provide dedicated reduction methods such as
 * {@code sum()}, {@code min()}, {@code max()} or {@code average()}. Compute such aggregations
 * through the streaming API instead &mdash; for example {@code rowMajorStream().sum()} over all
 * elements, or {@code rowStreams()} / {@code columnStreams()} for per-row or per-column reductions.</p>
 *
 * <p><b>No numeric ranges:</b> unlike the integral matrix types, this class intentionally omits the
 * {@code range}/{@code rangeClosed} factories. Generating a floating-point sequence by repeated addition
 * of a step accumulates rounding error and rarely lands exactly on the intended endpoint, so the
 * operation is left out rather than offering a subtly lossy result. Build such a matrix from an explicit
 * {@code float[][]}, or widen an integral range with {@code IntMatrix.range(...).toFloatMatrix()}. That conversion
 * is exact for every value whose magnitude is at most {@code 16_777_216} (2<sup>24</sup>). Beyond it, only some
 * {@code int} values are representable ({@code 16_777_218} is, {@code 16_777_217} is not) and the others round to the
 * nearest {@code float}, so neighboring range values can collide (for example
 * {@code IntMatrix.range(16_777_216, 16_777_220).toFloatMatrix()} holds {@code 1.6777216E7f} twice).</p>
 *
 * @see AbstractMatrix
 * @see Matrices
 * @see IntMatrix
 * @see LongMatrix
 * @see DoubleMatrix
 * @see ShortMatrix
 * @see ByteMatrix
 * @see CharMatrix
 * @see BooleanMatrix
 * @see Matrix
 */
public final class FloatMatrix extends AbstractMatrix<float[], FloatList, FloatStream, Stream<FloatStream>, FloatMatrix> {

    /** The shared {@code 0 x 0} float matrix returned by {@link #empty()} and factories producing a {@code 0 x 0} result. */
    private static final FloatMatrix EMPTY_FLOAT_MATRIX = new FloatMatrix(new float[0][0]);

    /**
     * Constructs a {@code FloatMatrix} backed by the supplied two-dimensional array.
     *
     * <p><b>&#9888;&#65039; Shared rows:</b> The outer array is copied, but its row arrays are shared.
     * Mutating a row element through either view is visible through the other; replacing a row in the
     * caller's outer array is not. Call {@link #copy()} for independently owned rows.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * float[][] data = {{1.0f, 2.0f}, {3.0f, 4.0f}};
     * FloatMatrix matrix = new FloatMatrix(data);
     * matrix.get(0, 0);                          // returns 1.0f
     * data[0][0] = 9.0f;                         // backing array is shared
     * matrix.get(0, 0);                          // returns 9.0f (change is visible)
     *
     * new FloatMatrix(null);                                 // throws IllegalArgumentException
     * new FloatMatrix(new float[0][0]).isEmpty();            // returns true
     * new FloatMatrix(new float[][] {{1.0f}, {2.0f, 3.0f}}); // throws IllegalArgumentException (not rectangular)
     * }</pre>
     *
     * @param a the two-dimensional float array to wrap, must not be {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row of {@code a} is {@code null}, or if the rows have
     *         different lengths (i.e. the array is not rectangular), or if two positions reference the same row array
     */
    public FloatMatrix(final float[][] a) throws IllegalArgumentException {
        super(N.checkArgNotNull(a, cs.a), float.class);
    }

    /**
     * Constructs a matrix with an explicit logical column count.
     *
     * @param a the row arrays to share; must be non-null, rectangular, and identity-distinct
     * @param columnCount the non-negative logical column count
     * @throws IllegalArgumentException if {@code a} or any row is {@code null}, {@code columnCount}
     *         is negative, a row's length differs from {@code columnCount}, or two positions share a row array
     */
    FloatMatrix(final float[][] a, final int columnCount) throws IllegalArgumentException {
        super(N.checkArgNotNull(a, cs.a), float.class, columnCount);
    }

    /**
     * Constructs a matrix, optionally trusting library-allocated storage.
     *
     * <p>When {@code rowsAreKnownDistinct} is {@code true}, the caller's freshly allocated outer array and
     * non-null, rectangular, identity-distinct rows are trusted directly without cloning the outer array
     * or scanning rows.</p>
     *
     * @param a the row arrays; must be non-{@code null} and rectangular
     * @param columnCount the non-negative logical column count
     * @param rowsAreKnownDistinct {@code true} only for freshly allocated outer and row arrays this library owns exclusively
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code columnCount} is negative, or,
     *         when {@code rowsAreKnownDistinct} is {@code false}, if any row of {@code a} is {@code null},
     *         its length differs from {@code columnCount}, or two logical rows share the same array object
     */
    private FloatMatrix(final float[][] a, final int columnCount, final boolean rowsAreKnownDistinct) throws IllegalArgumentException {
        super(N.checkArgNotNull(a, cs.a), float.class, columnCount, rowsAreKnownDistinct);
    }

    /**
     * Canonicalises a derived result: a genuinely {@code 0 x 0} result becomes the shared empty
     * instance, while {@code 0 x N} and {@code N x 0} results keep their logical shape. Callers
     * must supply a freshly allocated outer array and non-{@code null}, rectangular, identity-distinct
     * rows of length {@code columnCount}; this helper trusts the supplied storage directly without
     * cloning the outer array or scanning rows.
     *
     * @param a the freshly allocated backing rows of the result; must be non-{@code null}, rectangular,
     *        and identity-distinct
     * @param columnCount the result's non-negative logical column count
     * @return the shared empty matrix when the result is {@code 0 x 0}, otherwise a new matrix
     * @throws IllegalArgumentException if {@code a} is {@code null} or {@code columnCount} is negative
     */
    static FloatMatrix wrapResult(final float[][] a, final int columnCount) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        // Every wrapResult(...) call site (here, in the sibling matrix classes, in Matrix, and in Matrices) passes
        // a freshly allocated outer array and freshly allocated rectangular rows, so outer-array cloning and per-row scanning are skipped.
        return a.length == 0 && columnCount == 0 ? EMPTY_FLOAT_MATRIX : new FloatMatrix(a, columnCount, true);
    }

    /**
     * Returns the shared empty {@code 0x0} matrix instance.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.empty();
     * matrix.rowCount();                                                  // returns 0
     * matrix.columnCount();                                               // returns 0
     * matrix.isEmpty();                                                   // returns true
     * boolean sameSingleton = FloatMatrix.empty() == FloatMatrix.empty(); // true (shared singleton)
     * }</pre>
     *
     * @return the shared empty {@code FloatMatrix} singleton
     */
    public static FloatMatrix empty() {
        return EMPTY_FLOAT_MATRIX;
    }

    /**
     * Wraps the supplied two-dimensional float array as {@code FloatMatrix}.
     *
     * <p><b>&#9888;&#65039; Shared rows:</b> For an input with at least one row, the outer array is copied while its
     * row arrays remain shared. Cell changes are visible in both directions, but later row replacement
     * in the caller's outer array is not. A zero-row input is canonicalized to the shared empty matrix.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.get(0, 1);                         // returns 2.0f
     * matrix.rowCount();                        // returns 2
     *
     * FloatMatrix.wrap((float[][]) null);                     // throws IllegalArgumentException
     * FloatMatrix.wrap(new float[0][0]).columnCount();        // returns 0
     * FloatMatrix.wrap(new float[][] {{1.0f}, {2.0f, 3.0f}}); // throws IllegalArgumentException (not rectangular)
     * }</pre>
     *
     * @param a the two-dimensional float array to wrap, or a zero-row array for an empty matrix; must not be {@code null}
     * @return a new {@code FloatMatrix} sharing {@code a}'s rows, or the shared empty matrix if {@code a} has zero rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row of {@code a} is {@code null}, or if the rows have
     *         different lengths (i.e. the array is not rectangular), or if two positions reference the same row array
     */
    public static FloatMatrix wrap(final float[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);
        return a.length == 0 ? EMPTY_FLOAT_MATRIX : new FloatMatrix(a);
    }

    /**
     * Creates a {@code FloatMatrix} that owns a defensive deep copy of the supplied two-dimensional array.
     *
     * <p>For an input with at least one row, unlike {@link #wrap(float[]...)}, which copies the outer array but shares the caller's rows,
     * this factory allocates a new outer array and clones every row. Subsequent modifications to {@code a} (or its rows)
     * are therefore <b>not</b> visible through the returned matrix, and vice versa. A zero-row input is canonicalized to the shared
     * empty matrix, so its outer-array identity is not retained.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * float[][] data = {{1.0f, 2.0f}, {3.0f, 4.0f}};
     * FloatMatrix matrix = FloatMatrix.copyOf(data);
     * data[0][0] = 10.0f;
     * matrix.get(0, 0);                       // returns 1.0f (copy is independent)
     *
     * FloatMatrix.copyOf((float[][]) null);                     // throws IllegalArgumentException
     * FloatMatrix.copyOf(new float[][] {{1.0f, 2.0f}, {3.0f}}); // throws IllegalArgumentException (non-rectangular)
     * }</pre>
     *
     * <p>Because every row is cloned, an input that repeats the same row array is accepted here,
     * while {@code wrap(...)} would reject it.</p>
     *
     * @param a the two-dimensional float array to copy, or a zero-row array for an empty matrix; must not be {@code null}
     * @return a new {@code FloatMatrix} backed by a deep copy of {@code a}, or the shared empty matrix if {@code a} has zero rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row of {@code a} is {@code null}, or if the rows have
     *         different lengths (i.e. the array is not rectangular)
     * @see #wrap(float[]...)
     * @see #copy()
     */
    public static FloatMatrix copyOf(final float[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        if (a.length == 1) {
            final float[] firstRow = a[0];

            if (firstRow == null) {
                throw new IllegalArgumentException("Row 0 cannot be null");
            }

            final int columnCount = firstRow.length;
            return wrapResult(new float[][] { columnCount == 0 ? new float[0] : firstRow.clone() }, columnCount);
        }

        // Snapshot outer array before validation so concurrent writes to `a` cannot swap a validated row.
        final float[][] rows = a.clone();
        final float[] firstRow = rows[0];

        if (firstRow == null) {
            throw new IllegalArgumentException("Row 0 cannot be null");
        }

        final int columnCount = firstRow.length;

        for (int i = 1, len = rows.length; i < len; i++) {
            final float[] row = rows[i];

            if (row == null) {
                throw new IllegalArgumentException("Row " + i + " cannot be null");
            }

            if (row.length != columnCount) {
                throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, columnCount, i, row.length));
            }
        }

        if (columnCount == 0) {
            for (int i = 0, len = rows.length; i < len; i++) {
                rows[i] = new float[0];
            }
        } else {
            for (int i = 0, len = rows.length; i < len; i++) {
                rows[i] = rows[i].clone();
            }
        }

        return wrapResult(rows, columnCount);
    }

    /**
     * Creates a {@code FloatMatrix} from a two-dimensional int array by converting int values to float.
     * Each int value is converted to the nearest representable float value.
     *
     * <p><b>&#9888;&#65039; Precision:</b> Int values requiring more than 24 significant bits may lose precision when
     * converted to float, whose significand precision is 24 bits including the implicit leading bit. For example,
     * {@code Integer.MAX_VALUE} (2147483647) cannot be represented exactly as a float.</p>
     *
     * <p>All rows must be non-{@code null} and have the same length as the first row (rectangular array required).
     * The returned matrix owns a freshly allocated backing array; subsequent modifications to {@code a} do not
     * affect it.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.from(new int[][] {{1, 2}, {3, 4}});
     * matrix.get(1, 0);                              // returns 3.0f
     * matrix.rowCount();                             // returns 2
     *
     * // Precision: 16_777_217 has 25 significant bits and rounds when stored as float
     * FloatMatrix.from(new int[][] {{16777217}}).get(0, 0); // returns 1.6777216E7f (rounded)
     * FloatMatrix.from((int[][]) null);                     // throws IllegalArgumentException
     * FloatMatrix.from(new int[0][0]).columnCount();        // returns 0
     * FloatMatrix.from(new int[][] {{1}, {2, 3}});          // throws IllegalArgumentException (rows differ in length)
     * }</pre>
     *
     * @param a the two-dimensional int array to convert to a float matrix, or a zero-row array for an empty matrix; must not be {@code null}
     * @return a new {@code FloatMatrix} with converted values, or the shared empty {@code FloatMatrix} if {@code a} has zero rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row is {@code null}, or if rows have different lengths (non-rectangular array)
     * @see IntMatrix#toFloatMatrix()
     * @see #from(long[][])
     * @see #from(byte[][])
     * @see #from(short[][])
     * @see #from(char[][])
     */
    public static FloatMatrix from(final int[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        if (a.length == 1) {
            final int[] firstRow = a[0];

            if (firstRow == null) {
                throw new IllegalArgumentException("Row 0 cannot be null");
            }

            final int columnCount = firstRow.length;

            if (columnCount == 0) {
                return new FloatMatrix(new float[1][0], 0, true);
            }

            final float[] row = new float[columnCount];

            if (Matrices.shouldRunInParallel(EMPTY_FLOAT_MATRIX, columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
                Matrices.forEachBlockInParallel(1, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = firstRow[j]; // NOSONAR
                    }
                });
            } else {
                for (int j = 0; j < columnCount; j++) {
                    row[j] = firstRow[j]; // NOSONAR
                }
            }

            return new FloatMatrix(new float[][] { row }, columnCount, true);
        }

        // Snapshot outer array before validation so concurrent writes to `a` cannot swap a validated row.
        final int[][] rows = a.clone();
        final int[] firstRow = rows[0];

        if (firstRow == null) {
            throw new IllegalArgumentException("Row 0 cannot be null");
        }

        final int columnCount = firstRow.length;
        final int rowCount = rows.length;

        for (int i = 1; i < rowCount; i++) {
            final int[] row = rows[i];

            if (row == null) {
                throw new IllegalArgumentException("Row " + i + " cannot be null");
            }

            if (row.length != columnCount) {
                throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, columnCount, i, row.length));
            }
        }

        if (columnCount == 0) {
            return new FloatMatrix(new float[rowCount][0], 0, true);
        }

        final float[][] result = new float[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(EMPTY_FLOAT_MATRIX, (long) rowCount * columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final int[] sourceRow = rows[i];
                    final float[] targetRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        targetRow[j] = sourceRow[j]; // NOSONAR
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final int[] sourceRow = rows[i];
                final float[] targetRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    targetRow[j] = sourceRow[j]; // NOSONAR
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Creates a {@code FloatMatrix} from a two-dimensional {@code long} array by converting each
     * {@code long} value to {@code float}. Each value is converted to the nearest representable
     * IEEE-754 single-precision {@code float} value ({@code (float) value}).
     *
     * <p><b>&#9888;&#65039; Precision:</b> {@code long} values requiring more than 24 significant bits convert to the
     * nearest representable IEEE-754 {@code float} (whose significand precision is 24 bits including the implicit
     * leading bit) and may lose precision; for example, {@code Long.MAX_VALUE} rounds to {@code 9.223372E18f}.
     * Every {@code long} magnitude is within {@link Float#MAX_VALUE}, so conversion never overflows to
     * {@code Infinity}.</p>
     *
     * <p>All rows must be non-{@code null} and have the same length as the first row (rectangular array required).
     * The returned matrix owns a freshly allocated backing array; subsequent modifications to {@code a} do not
     * affect it.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.from(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.get(1, 0);                                    // returns 3.0f
     * matrix.rowCount();                                   // returns 2
     *
     * // Precision: 16_777_217L has 25 significant bits and rounds to the nearest float
     * FloatMatrix.from(new long[][] {{16_777_217L}}).get(0, 0); // returns 1.6777216E7f (rounded)
     * FloatMatrix.from((long[][]) null);                        // throws IllegalArgumentException
     * FloatMatrix.from(new long[0][0]).columnCount();           // returns 0
     * FloatMatrix.from(new long[][] {{1L}, {2L, 3L}});          // throws IllegalArgumentException (rows differ in length)
     * }</pre>
     *
     * @param a the two-dimensional long array to convert to a float matrix, or a zero-row array for an empty matrix; must not be {@code null}
     * @return a new {@code FloatMatrix} with converted values, or the shared empty {@code FloatMatrix} if {@code a} has zero rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row is {@code null}, or if rows have different lengths (non-rectangular array)
     * @see LongMatrix#toFloatMatrix()
     * @see #from(int[][])
     * @see #from(byte[][])
     * @see #from(short[][])
     * @see #from(char[][])
     */
    public static FloatMatrix from(final long[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        if (a.length == 1) {
            final long[] firstRow = a[0];

            if (firstRow == null) {
                throw new IllegalArgumentException("Row 0 cannot be null");
            }

            final int columnCount = firstRow.length;

            if (columnCount == 0) {
                return new FloatMatrix(new float[1][0], 0, true);
            }

            final float[] row = new float[columnCount];

            if (Matrices.shouldRunInParallel(EMPTY_FLOAT_MATRIX, columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
                Matrices.forEachBlockInParallel(1, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = firstRow[j]; // NOSONAR
                    }
                });
            } else {
                for (int j = 0; j < columnCount; j++) {
                    row[j] = firstRow[j]; // NOSONAR
                }
            }

            return new FloatMatrix(new float[][] { row }, columnCount, true);
        }

        // Snapshot outer array before validation so concurrent writes to `a` cannot swap a validated row.
        final long[][] rows = a.clone();
        final long[] firstRow = rows[0];

        if (firstRow == null) {
            throw new IllegalArgumentException("Row 0 cannot be null");
        }

        final int columnCount = firstRow.length;
        final int rowCount = rows.length;

        for (int i = 1; i < rowCount; i++) {
            final long[] row = rows[i];

            if (row == null) {
                throw new IllegalArgumentException("Row " + i + " cannot be null");
            }

            if (row.length != columnCount) {
                throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, columnCount, i, row.length));
            }
        }

        if (columnCount == 0) {
            return new FloatMatrix(new float[rowCount][0], 0, true);
        }

        final float[][] result = new float[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(EMPTY_FLOAT_MATRIX, (long) rowCount * columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] sourceRow = rows[i];
                    final float[] targetRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        targetRow[j] = sourceRow[j]; // NOSONAR
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final long[] sourceRow = rows[i];
                final float[] targetRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    targetRow[j] = sourceRow[j]; // NOSONAR
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Creates a {@code FloatMatrix} from a two-dimensional {@code byte} array by widening each
     * signed {@code byte} value ({@code -128..127}) to {@code float}. Because every 8-bit integer fits
     * well within IEEE-754 {@code float}'s 24-bit significand, this widening conversion is exact and lossless.
     *
     * <p>All rows must be non-{@code null} and have the same length as the first row (rectangular array required).
     * The returned matrix owns a freshly allocated backing array; subsequent modifications to {@code a} do not
     * affect it.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.from(new byte[][] {{1, -2}, {3, -128}});
     * matrix.get(0, 1);                             // returns -2.0f
     * matrix.get(1, 1);                             // returns -128.0f
     *
     * FloatMatrix.from((byte[][]) null);            // throws IllegalArgumentException
     * FloatMatrix.from(new byte[0][0]).isEmpty();   // returns true
     * FloatMatrix.from(new byte[][] {{1}, {2, 3}}); // throws IllegalArgumentException (rows differ in length)
     * }</pre>
     *
     * @param a the two-dimensional byte array to convert to a float matrix, or a zero-row array for an empty matrix; must not be {@code null}
     * @return a new {@code FloatMatrix} with widened values, or the shared empty {@code FloatMatrix} if {@code a} has zero rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row is {@code null}, or if rows have different lengths (non-rectangular array)
     * @see ByteMatrix#toFloatMatrix()
     * @see #from(short[][])
     * @see #from(char[][])
     * @see #from(int[][])
     * @see #from(long[][])
     */
    public static FloatMatrix from(final byte[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        if (a.length == 1) {
            final byte[] firstRow = a[0];

            if (firstRow == null) {
                throw new IllegalArgumentException("Row 0 cannot be null");
            }

            final int columnCount = firstRow.length;

            if (columnCount == 0) {
                return new FloatMatrix(new float[1][0], 0, true);
            }

            final float[] row = new float[columnCount];

            if (Matrices.shouldRunInParallel(EMPTY_FLOAT_MATRIX, columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
                Matrices.forEachBlockInParallel(1, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = firstRow[j]; // NOSONAR
                    }
                });
            } else {
                for (int j = 0; j < columnCount; j++) {
                    row[j] = firstRow[j]; // NOSONAR
                }
            }

            return new FloatMatrix(new float[][] { row }, columnCount, true);
        }

        // Snapshot outer array before validation so concurrent writes to `a` cannot swap a validated row.
        final byte[][] rows = a.clone();
        final byte[] firstRow = rows[0];

        if (firstRow == null) {
            throw new IllegalArgumentException("Row 0 cannot be null");
        }

        final int columnCount = firstRow.length;
        final int rowCount = rows.length;

        for (int i = 1; i < rowCount; i++) {
            final byte[] row = rows[i];

            if (row == null) {
                throw new IllegalArgumentException("Row " + i + " cannot be null");
            }

            if (row.length != columnCount) {
                throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, columnCount, i, row.length));
            }
        }

        if (columnCount == 0) {
            return new FloatMatrix(new float[rowCount][0], 0, true);
        }

        final float[][] result = new float[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(EMPTY_FLOAT_MATRIX, (long) rowCount * columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final byte[] sourceRow = rows[i];
                    final float[] targetRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        targetRow[j] = sourceRow[j]; // NOSONAR
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final byte[] sourceRow = rows[i];
                final float[] targetRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    targetRow[j] = sourceRow[j]; // NOSONAR
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Creates a {@code FloatMatrix} from a two-dimensional {@code short} array by widening each
     * signed {@code short} value ({@code -32768..32767}) to {@code float}. Because every 16-bit integer fits
     * within IEEE-754 {@code float}'s 24-bit significand, this widening conversion is exact and lossless.
     *
     * <p>All rows must be non-{@code null} and have the same length as the first row (rectangular array required).
     * The returned matrix owns a freshly allocated backing array; subsequent modifications to {@code a} do not
     * affect it.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.from(new short[][] {{1, -2}, {300, -32768}});
     * matrix.get(1, 0);                              // returns 300.0f
     * matrix.get(1, 1);                              // returns -32768.0f
     *
     * FloatMatrix.from((short[][]) null);            // throws IllegalArgumentException
     * FloatMatrix.from(new short[0][0]).isEmpty();   // returns true
     * FloatMatrix.from(new short[][] {{1}, {2, 3}}); // throws IllegalArgumentException (rows differ in length)
     * }</pre>
     *
     * @param a the two-dimensional short array to convert to a float matrix, or a zero-row array for an empty matrix; must not be {@code null}
     * @return a new {@code FloatMatrix} with widened values, or the shared empty {@code FloatMatrix} if {@code a} has zero rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row is {@code null}, or if rows have different lengths (non-rectangular array)
     * @see ShortMatrix#toFloatMatrix()
     * @see #from(byte[][])
     * @see #from(char[][])
     * @see #from(int[][])
     * @see #from(long[][])
     */
    public static FloatMatrix from(final short[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        if (a.length == 1) {
            final short[] firstRow = a[0];

            if (firstRow == null) {
                throw new IllegalArgumentException("Row 0 cannot be null");
            }

            final int columnCount = firstRow.length;

            if (columnCount == 0) {
                return new FloatMatrix(new float[1][0], 0, true);
            }

            final float[] row = new float[columnCount];

            if (Matrices.shouldRunInParallel(EMPTY_FLOAT_MATRIX, columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
                Matrices.forEachBlockInParallel(1, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = firstRow[j]; // NOSONAR
                    }
                });
            } else {
                for (int j = 0; j < columnCount; j++) {
                    row[j] = firstRow[j]; // NOSONAR
                }
            }

            return new FloatMatrix(new float[][] { row }, columnCount, true);
        }

        // Snapshot outer array before validation so concurrent writes to `a` cannot swap a validated row.
        final short[][] rows = a.clone();
        final short[] firstRow = rows[0];

        if (firstRow == null) {
            throw new IllegalArgumentException("Row 0 cannot be null");
        }

        final int columnCount = firstRow.length;
        final int rowCount = rows.length;

        for (int i = 1; i < rowCount; i++) {
            final short[] row = rows[i];

            if (row == null) {
                throw new IllegalArgumentException("Row " + i + " cannot be null");
            }

            if (row.length != columnCount) {
                throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, columnCount, i, row.length));
            }
        }

        if (columnCount == 0) {
            return new FloatMatrix(new float[rowCount][0], 0, true);
        }

        final float[][] result = new float[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(EMPTY_FLOAT_MATRIX, (long) rowCount * columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final short[] sourceRow = rows[i];
                    final float[] targetRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        targetRow[j] = sourceRow[j]; // NOSONAR
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final short[] sourceRow = rows[i];
                final float[] targetRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    targetRow[j] = sourceRow[j]; // NOSONAR
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Creates a {@code FloatMatrix} from a two-dimensional {@code char} array by widening each
     * {@code char} as its unsigned 16-bit UTF-16 code unit ({@code 0..65535}, for example {@code 'A'} becomes
     * {@code 65.0f}) to {@code float}. Because every 16-bit code unit fits within IEEE-754 {@code float}'s
     * 24-bit significand, this widening conversion is exact and lossless.
     *
     * <p>All rows must be non-{@code null} and have the same length as the first row (rectangular array required).
     * The returned matrix owns a freshly allocated backing array; subsequent modifications to {@code a} do not
     * affect it.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.from(new char[][] {{'A', 'B'}, {'0', Character.MAX_VALUE}});
     * matrix.get(0, 0);                                    // returns 65.0f ('A')
     * matrix.get(1, 1);                                    // returns 65535.0f (Character.MAX_VALUE)
     *
     * FloatMatrix.from((char[][]) null);                   // throws IllegalArgumentException
     * FloatMatrix.from(new char[0][0]).isEmpty();          // returns true
     * FloatMatrix.from(new char[][] {{'A'}, {'B', 'C'}});  // throws IllegalArgumentException (rows differ in length)
     * }</pre>
     *
     * @param a the two-dimensional char array to convert to a float matrix, or a zero-row array for an empty matrix; must not be {@code null}
     * @return a new {@code FloatMatrix} with widened values, or the shared empty {@code FloatMatrix} if {@code a} has zero rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row is {@code null}, or if rows have different lengths (non-rectangular array)
     * @see CharMatrix#toFloatMatrix()
     * @see #from(byte[][])
     * @see #from(short[][])
     * @see #from(int[][])
     * @see #from(long[][])
     */
    public static FloatMatrix from(final char[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        if (a.length == 1) {
            final char[] firstRow = a[0];

            if (firstRow == null) {
                throw new IllegalArgumentException("Row 0 cannot be null");
            }

            final int columnCount = firstRow.length;

            if (columnCount == 0) {
                return new FloatMatrix(new float[1][0], 0, true);
            }

            final float[] row = new float[columnCount];

            if (Matrices.shouldRunInParallel(EMPTY_FLOAT_MATRIX, columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
                Matrices.forEachBlockInParallel(1, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = firstRow[j]; // NOSONAR
                    }
                });
            } else {
                for (int j = 0; j < columnCount; j++) {
                    row[j] = firstRow[j]; // NOSONAR
                }
            }

            return new FloatMatrix(new float[][] { row }, columnCount, true);
        }

        // Snapshot outer array before validation so concurrent writes to `a` cannot swap a validated row.
        final char[][] rows = a.clone();
        final char[] firstRow = rows[0];

        if (firstRow == null) {
            throw new IllegalArgumentException("Row 0 cannot be null");
        }

        final int columnCount = firstRow.length;
        final int rowCount = rows.length;

        for (int i = 1; i < rowCount; i++) {
            final char[] row = rows[i];

            if (row == null) {
                throw new IllegalArgumentException("Row " + i + " cannot be null");
            }

            if (row.length != columnCount) {
                throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, columnCount, i, row.length));
            }
        }

        if (columnCount == 0) {
            return new FloatMatrix(new float[rowCount][0], 0, true);
        }

        final float[][] result = new float[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(EMPTY_FLOAT_MATRIX, (long) rowCount * columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final char[] sourceRow = rows[i];
                    final float[] targetRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        targetRow[j] = sourceRow[j]; // NOSONAR
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final char[] sourceRow = rows[i];
                final float[] targetRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    targetRow[j] = sourceRow[j]; // NOSONAR
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Creates a new {@code 1 x columnCount} matrix filled with random float values
     * uniformly distributed in {@code [0.0f, 1.0f)}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.randomRow(5);
     * matrix.rowCount();                                                                      // returns 1
     * matrix.columnCount();                                                                   // returns 5
     * boolean firstValueInUnitInterval = matrix.get(0, 0) >= 0.0f && matrix.get(0, 0) < 1.0f; // true
     *
     * FloatMatrix.randomRow(0).columnCount(); // returns 0 (empty row)
     * FloatMatrix.randomRow(-1);              // throws IllegalArgumentException (negative columnCount)
     * }</pre>
     *
     * @param columnCount the number of columns in the new matrix
     * @return a new {@code FloatMatrix} of dimensions {@code 1 x columnCount} filled with random values in {@code [0.0f, 1.0f)}
     * @throws IllegalArgumentException if {@code columnCount} is negative
     * @see #random(int, int)
     */
    public static FloatMatrix randomRow(final int columnCount) throws IllegalArgumentException {
        return randomRow(columnCount, defaultRandomGenerator());
    }

    /**
     * Creates a {@code 1 x columnCount} matrix filled with random float values uniformly distributed
     * in {@code [0.0f, 1.0f)}, generated via {@link RandomGenerator#nextFloat()} from the
     * caller-supplied random source. Supplying the source makes generation reproducible when it has a
     * fixed seed.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.randomRow(3, new java.util.Random(42L));
     * matrix.rowCount();                                                                      // returns 1
     * matrix.columnCount();                                                                   // returns 3
     * boolean firstValueInUnitInterval = matrix.get(0, 0) >= 0.0f && matrix.get(0, 0) < 1.0f; // true
     *
     * FloatMatrix.randomRow(0, new java.util.Random(42L)).columnCount(); // returns 0 (1 x 0 matrix)
     * FloatMatrix.randomRow(-1, new java.util.Random(42L));              // throws IllegalArgumentException (negative columnCount)
     * FloatMatrix.randomRow(3, null);                                    // throws IllegalArgumentException (null generator)
     * }</pre>
     *
     * @param columnCount the number of columns; must be non-negative
     * @param randomGenerator the random source; must not be {@code null}
     * @return a new {@code 1 x columnCount} {@code FloatMatrix} filled with random values in {@code [0.0f, 1.0f)}
     * @throws IllegalArgumentException if {@code columnCount} is negative, or if {@code randomGenerator} is {@code null}
     * @throws RuntimeException if {@code randomGenerator} throws while generating a matrix element
     * @see #randomRow(int)
     * @see #random(int, int, RandomGenerator)
     */
    public static FloatMatrix randomRow(final int columnCount, final RandomGenerator randomGenerator) throws IllegalArgumentException, RuntimeException {
        return random(1, columnCount, randomGenerator);
    }

    /**
     * Creates a new matrix of the specified dimensions filled with random float values
     * uniformly distributed in {@code [0.0f, 1.0f)}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.random(2, 3);
     * matrix.rowCount();                                                                        // returns 2
     * matrix.columnCount();                                                                     // returns 3
     * boolean sampledValueInUnitInterval = matrix.get(1, 2) >= 0.0f && matrix.get(1, 2) < 1.0f; // true
     *
     * FloatMatrix.random(0, 0).isEmpty(); // returns true
     * FloatMatrix.random(-1, 3);          // throws IllegalArgumentException (negative rowCount)
     * }</pre>
     *
     * @param rowCount the number of rows in the new matrix
     * @param columnCount the number of columns in the new matrix
     * @return a new {@code FloatMatrix} of dimensions {@code rowCount x columnCount} filled with random values in {@code [0.0f, 1.0f)},
     *         or the shared {@link #empty()} singleton when both dimensions are {@code 0}
     * @throws IllegalArgumentException if {@code rowCount} or {@code columnCount} is negative
     * @see #random(int, int, RandomGenerator)
     * @see #randomRow(int)
     */
    public static FloatMatrix random(final int rowCount, final int columnCount) throws IllegalArgumentException {
        return random(rowCount, columnCount, defaultRandomGenerator());
    }

    /**
     * Creates a {@code rowCount x columnCount} matrix filled with random float values uniformly
     * distributed in {@code [0.0f, 1.0f)}, generated via {@link RandomGenerator#nextFloat()} from the
     * caller-supplied random source. The source is consumed once per cell in row-major order, so a
     * fixed seed reproduces the matrix. A {@code 0 x 0} request returns the shared {@link #empty()}
     * singleton without consuming the generator; {@code 0 x N} and {@code N x 0} requests preserve
     * their exact shape without consuming the generator.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.random(2, 3, new java.util.Random(42L));
     * matrix.rowCount();                                                                        // returns 2
     * matrix.columnCount();                                                                     // returns 3
     * boolean sampledValueInUnitInterval = matrix.get(1, 2) >= 0.0f && matrix.get(1, 2) < 1.0f; // true
     *
     * boolean sharedEmpty = FloatMatrix.random(0, 0, new java.util.Random(42L)) == FloatMatrix.empty(); // true (shared 0 x 0 singleton)
     * FloatMatrix.random(-1, 3, new java.util.Random(42L));                       // throws IllegalArgumentException (negative rowCount)
     * FloatMatrix.random(2, 3, null);                                             // throws IllegalArgumentException (null generator)
     * }</pre>
     *
     * @param rowCount the number of rows; must be non-negative
     * @param columnCount the number of columns; must be non-negative
     * @param randomGenerator the random source; must not be {@code null}
     * @return a new {@code rowCount x columnCount} {@code FloatMatrix} filled with random values in {@code [0.0f, 1.0f)},
     *         or the shared {@link #empty()} singleton when both dimensions are {@code 0}
     * @throws IllegalArgumentException if {@code rowCount} or {@code columnCount} is negative,
     *         or if {@code randomGenerator} is {@code null}
     * @throws RuntimeException if {@code randomGenerator} throws while generating a matrix element
     * @see #random(int, int)
     * @see #randomRow(int, RandomGenerator)
     */
    public static FloatMatrix random(final int rowCount, final int columnCount, final RandomGenerator randomGenerator)
            throws IllegalArgumentException, RuntimeException {
        N.checkArgument(rowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.rowCount, rowCount);
        N.checkArgument(columnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.columnCount, columnCount);
        N.checkArgNotNull(randomGenerator, cs.randomGenerator);

        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        final float[][] a = new float[rowCount][columnCount];

        if (columnCount > 0) {
            for (final float[] ea : a) {
                for (int i = 0; i < columnCount; i++) {
                    ea[i] = randomGenerator.nextFloat();
                }
            }
        }

        return wrapResult(a, columnCount);
    }

    /**
     * Creates a square matrix from the specified main diagonal elements (upper-left to lower-right).
     * All other elements are set to zero. The matrix size is n×n where n is the length
     * of the diagonal array.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.ofMainDiagonal(new float[] {1.0f, 2.0f, 3.0f});
     * // Creates 3x3 matrix:
     * // [[1.0, 0.0, 0.0],
     * //  [0.0, 2.0, 0.0],
     * //  [0.0, 0.0, 3.0]]
     * matrix.get(1, 1);                                       // returns 2.0f
     * matrix.get(0, 1);                                       // returns 0.0f (off-diagonal)
     *
     * FloatMatrix.ofMainDiagonal(new float[] {5.0f}).get(0, 0); // returns 5.0f (1x1 matrix)
     * FloatMatrix.ofMainDiagonal(null);                         // throws IllegalArgumentException (null array)
     * FloatMatrix.ofMainDiagonal(new float[0]).isEmpty();       // returns true
     * }</pre>
     *
     * @param mainDiagonal the array of main-diagonal elements; must not be {@code null}, but may be empty
     * @return a new {@code n x n} {@code FloatMatrix} (where {@code n = mainDiagonal.length}) with
     *         the supplied values on the main diagonal and {@code 0.0f} elsewhere; the shared empty
     *         matrix if {@code mainDiagonal} is empty
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null}
     * @see #ofAntiDiagonal(float[])
     * @see #ofDiagonals(float[], float[])
     */
    public static FloatMatrix ofMainDiagonal(final float[] mainDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(mainDiagonal, cs.mainDiagonal);

        return ofDiagonals(mainDiagonal, null);
    }

    /**
     * Creates a square matrix from the specified anti-diagonal elements (upper-right to lower-left).
     * All other elements are set to zero. The matrix size is n×n where n is the length
     * of the diagonal array.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.ofAntiDiagonal(new float[] {1.0f, 2.0f, 3.0f});
     * // Creates 3x3 matrix:
     * // [[0.0, 0.0, 1.0],
     * //  [0.0, 2.0, 0.0],
     * //  [3.0, 0.0, 0.0]]
     * matrix.get(0, 2);                                       // returns 1.0f
     * matrix.get(0, 0);                                       // returns 0.0f (off anti-diagonal)
     *
     * FloatMatrix.ofAntiDiagonal(new float[] {5.0f}).get(0, 0); // returns 5.0f (1x1 matrix)
     * FloatMatrix.ofAntiDiagonal(null);                         // throws IllegalArgumentException (null array)
     * FloatMatrix.ofAntiDiagonal(new float[0]).isEmpty();       // returns true
     * }</pre>
     *
     * @param antiDiagonal the array of anti-diagonal elements; must not be {@code null}, but may be empty
     * @return a new {@code n x n} {@code FloatMatrix} (where {@code n = antiDiagonal.length}) with
     *         the supplied values on the anti-diagonal and {@code 0.0f} elsewhere; the shared empty
     *         matrix if {@code antiDiagonal} is empty
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null}
     * @see #ofMainDiagonal(float[])
     * @see #ofDiagonals(float[], float[])
     */
    public static FloatMatrix ofAntiDiagonal(final float[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);

        return ofDiagonals(null, antiDiagonal);
    }

    /**
     * Creates a square matrix from the specified main diagonal and anti-diagonal elements.
     * All other elements are set to zero. At least one array must be non-{@code null}; if both arrays
     * contain elements, they must have the same length.
     * The resulting matrix has dimensions n×n where n is the length of the non-empty diagonal array.
     * When both diagonals are provided and they overlap (at the center element of odd-sized matrices),
     * the main diagonal value takes precedence.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.ofDiagonals(new float[] {1.0f, 2.0f, 3.0f}, new float[] {4.0f, 5.0f, 6.0f});
     * // Creates 3x3 matrix with both diagonals set:
     * //   {1.0, 0.0, 4.0},
     * //   {0.0, 2.0, 0.0},
     * //   {6.0, 0.0, 3.0}
     * matrix.get(0, 0);    // returns 1.0f (main diagonal)
     * matrix.get(0, 2);    // returns 4.0f (anti-diagonal)
     *
     * // Odd-sized center: main diagonal wins over anti-diagonal at the shared cell (1,1)
     * FloatMatrix.ofDiagonals(new float[] {1.0f, 2.0f, 3.0f}, new float[] {7.0f, 8.0f, 9.0f}).get(1, 1); // returns 2.0f
     * FloatMatrix.ofDiagonals(null, null);                                                               // throws IllegalArgumentException (both null)
     * FloatMatrix.ofDiagonals(new float[] {1.0f}, new float[] {1.0f, 2.0f});                             // throws IllegalArgumentException (length mismatch)
     * }</pre>
     *
     * @param mainDiagonal the array of main diagonal elements; may be {@code null} if {@code antiDiagonal} is non-{@code null};
     *        may be empty
     * @param antiDiagonal the array of anti-diagonal elements; may be {@code null} if {@code mainDiagonal} is non-{@code null};
     *        may be empty
     * @return a square matrix with the specified diagonals, or the shared empty matrix when both supplied diagonals are empty or one is {@code null} and the other is empty
     * @throws IllegalArgumentException if both {@code mainDiagonal} and {@code antiDiagonal} are {@code null}, or if both arrays are non-empty and have different lengths
     * @see #ofMainDiagonal(float[])
     * @see #ofAntiDiagonal(float[])
     */
    public static FloatMatrix ofDiagonals(final float[] mainDiagonal, final float[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgument(mainDiagonal != null || antiDiagonal != null, "Both '{}' and '{}' cannot be null", cs.mainDiagonal, cs.antiDiagonal);

        N.checkArgument(N.isEmpty(mainDiagonal) || N.isEmpty(antiDiagonal) || mainDiagonal.length == antiDiagonal.length,
                "The lengths of 'mainDiagonal' and 'antiDiagonal' must be the same: mainDiagonal length={}, antiDiagonal length={}", N.len(mainDiagonal),
                N.len(antiDiagonal));

        final boolean hasMain = N.notEmpty(mainDiagonal);
        final boolean hasAnti = N.notEmpty(antiDiagonal);

        if (!hasMain && !hasAnti) {
            return EMPTY_FLOAT_MATRIX;
        }

        final int len = hasMain ? mainDiagonal.length : antiDiagonal.length;
        final float[][] result = new float[len][len];

        if (hasMain && hasAnti) {
            for (int i = 0, j = len - 1; i < len; i++, j--) {
                final float[] row = result[i];
                // Write anti-diagonal first so mainDiagonal wins at the center cell when len is odd.
                row[j] = antiDiagonal[i];
                row[i] = mainDiagonal[i];
            }
        } else if (hasAnti) {
            for (int i = 0, j = len - 1; i < len; i++, j--) {
                result[i][j] = antiDiagonal[i];
            }
        } else {
            for (int i = 0; i < len; i++) {
                result[i][i] = mainDiagonal[i]; // NOSONAR
            }
        }

        return wrapResult(result, len);
    }

    /**
     * Converts a boxed {@code Matrix<Float>} to a primitive {@code FloatMatrix}. This conversion
     * improves memory efficiency and performance when working with large matrices.
     * {@code null} elements in the input matrix are converted to {@code 0.0f}.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Float> boxed = Matrix.wrap(Float.class, new Float[][] {{1.0f, 2.0f}, {null, 4.0f}});
     * FloatMatrix primitive = FloatMatrix.unbox(boxed);
     * primitive.get(0, 1);                          // returns 2.0f
     * primitive.get(1, 0);                          // returns 0.0f (null converted to 0.0f)
     *
     * FloatMatrix.unbox(Matrix.empty(Float.class)).isEmpty(); // returns true
     * FloatMatrix.unbox(null);                                // throws IllegalArgumentException
     * }</pre>
     *
     * @param x the boxed {@code Matrix<Float>} to convert; must not be {@code null}
     * @return a new {@code FloatMatrix} with primitive float values, with the same shape as {@code x}
     *         ({@code null} elements become {@code 0.0f})
     * @throws IllegalArgumentException if {@code x} is {@code null}
     * @see #boxed()
     */
    public static FloatMatrix unbox(final Matrix<Float> x) throws IllegalArgumentException {
        N.checkArgNotNull(x, cs.x);

        if (x.rowCount == 0 && x.columnCount == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        final int rowCount = x.rowCount;
        final int columnCount = x.columnCount;
        final float[][] result = new float[rowCount][columnCount];

        if (rowCount > 0 && columnCount > 0) {
            final Object[][] src = x.a;

            if (Matrices.shouldRunInParallel(x, x.elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
                Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int i = fromRow; i < toRow; i++) {
                        final Object[] srcRow = src[i];
                        final float[] dstRow = result[i];

                        for (int j = fromCol; j < toCol; j++) {
                            final Object value = srcRow[j];
                            dstRow[j] = value == null ? 0f : (Float) value;
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final Object[] srcRow = src[i];
                    final float[] dstRow = result[i];

                    for (int j = 0; j < columnCount; j++) {
                        final Object value = srcRow[j];
                        dstRow[j] = value == null ? 0f : (Float) value;
                    }
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Returns the element at the specified row and column indices.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.get(0, 1);    // returns 2.0f
     * matrix.get(1, 0);    // returns 3.0f
     *
     * matrix.get(2, 0);    // throws ArrayIndexOutOfBoundsException (row out of range)
     * matrix.get(0, 5);    // throws ArrayIndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return the element at position {@code (rowIndex, columnIndex)}
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public float get(final int rowIndex, final int columnIndex) throws ArrayIndexOutOfBoundsException {
        return a[rowIndex][columnIndex];
    }

    /**
     * Returns the element at the specified point.
     * This is a convenience method that accepts a Point object instead of separate row and column indices.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.get(Point.of(0, 1));   // returns 2.0f
     * matrix.get(Point.of(1, 0));   // returns 3.0f
     *
     * matrix.get(Point.of(5, 0));   // throws ArrayIndexOutOfBoundsException (out of range)
     * matrix.get((Point) null);     // throws IllegalArgumentException (null point)
     * }</pre>
     *
     * @param point the point containing row and column indices (must not be {@code null})
     * @return the float element at the specified point
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)},
     *         or {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #get(int, int)
     */
    public float get(final Point point) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        return a[point.rowIndex()][point.columnIndex()];
    }

    /**
     * Sets the element at the specified row and column indices.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.set(0, 1, 9.0f);
     * matrix.get(0, 1);              // returns 9.0f (value updated)
     *
     * matrix.set(1, 0, Float.NaN);
     * Float.isNaN(matrix.get(1, 0)); // returns true
     * matrix.set(5, 0, 1.0f);        // throws ArrayIndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @param value the new value to set at the specified position
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public void set(final int rowIndex, final int columnIndex, final float value) throws ArrayIndexOutOfBoundsException {
        a[rowIndex][columnIndex] = value;
    }

    /**
     * Sets the element at the specified point to the given value.
     * This is a convenience method that accepts a Point object instead of separate row and column indices.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.set(Point.of(0, 1), 9.0f);
     * matrix.get(Point.of(0, 1));       // returns 9.0f (value updated)
     *
     * matrix.set(Point.of(5, 0), 1.0f); // throws ArrayIndexOutOfBoundsException (out of range)
     * matrix.set((Point) null, 1.0f);   // throws IllegalArgumentException (null point)
     * }</pre>
     *
     * @param point the point containing row and column indices (must not be {@code null})
     * @param value the new float value to set at the specified point
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)},
     *         or {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #set(int, int, float)
     */
    public void set(final Point point, final float value) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        a[point.rowIndex()][point.columnIndex()] = value;
    }

    /**
     * Returns the element directly above the specified position, or an empty {@link OptionalFloat}
     * if the position is on the top edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalFloat} is returned for the top
     * row instead of an out-of-bounds exception.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.valueAbove(1, 0).getAsFloat();   // returns 1.0f
     * matrix.valueAbove(1, 1).getAsFloat();   // returns 2.0f
     *
     * matrix.valueAbove(0, 0).isPresent();    // returns false (top row, no cell above)
     * matrix.valueAbove(2, 0);                // throws IndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalFloat} containing the element at position {@code (rowIndex - 1, columnIndex)},
     *         or empty if {@code rowIndex == 0}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalFloat valueAbove(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == 0 ? OptionalFloat.empty() : OptionalFloat.of(a[rowIndex - 1][columnIndex]);
    }

    /**
     * Returns the element directly below the specified position, or an empty {@link OptionalFloat}
     * if the position is on the bottom edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalFloat} is returned for the
     * bottom row instead of an out-of-bounds exception.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.valueBelow(0, 0).getAsFloat();   // returns 3.0f
     * matrix.valueBelow(0, 1).getAsFloat();   // returns 4.0f
     *
     * matrix.valueBelow(1, 0).isPresent();    // returns false (bottom row, no cell below)
     * matrix.valueBelow(2, 0);                // throws IndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalFloat} containing the element at position {@code (rowIndex + 1, columnIndex)},
     *         or empty if {@code rowIndex == rowCount - 1}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalFloat valueBelow(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == rowCount - 1 ? OptionalFloat.empty() : OptionalFloat.of(a[rowIndex + 1][columnIndex]);
    }

    /**
     * Returns the element directly to the left of the specified position, or an empty
     * {@link OptionalFloat} if the position is on the leftmost edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalFloat} is returned for the
     * leftmost column instead of an out-of-bounds exception.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.valueLeft(0, 1).getAsFloat();    // returns 1.0f
     * matrix.valueLeft(1, 1).getAsFloat();    // returns 3.0f
     *
     * matrix.valueLeft(0, 0).isPresent();     // returns false (leftmost column, no cell to the left)
     * matrix.valueLeft(0, 2);                 // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalFloat} containing the element at position {@code (rowIndex, columnIndex - 1)},
     *         or empty if {@code columnIndex == 0}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalFloat valueLeft(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == 0 ? OptionalFloat.empty() : OptionalFloat.of(a[rowIndex][columnIndex - 1]);
    }

    /**
     * Returns the element directly to the right of the specified position, or an empty
     * {@link OptionalFloat} if the position is on the rightmost edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalFloat} is returned for the
     * rightmost column instead of an out-of-bounds exception.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.valueRight(0, 0).getAsFloat();   // returns 2.0f
     * matrix.valueRight(1, 0).getAsFloat();   // returns 4.0f
     *
     * matrix.valueRight(0, 1).isPresent();    // returns false (rightmost column, no cell to the right)
     * matrix.valueRight(0, 2);                // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalFloat} containing the element at position {@code (rowIndex, columnIndex + 1)},
     *         or empty if {@code columnIndex == columnCount - 1}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalFloat valueRight(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == columnCount - 1 ? OptionalFloat.empty() : OptionalFloat.of(a[rowIndex][columnIndex + 1]);
    }

    /**
     * Returns the specified row as a live reference to the underlying {@code float[]} storage.
     *
     * <p><b>&#9888;&#65039; Live view:</b> This method returns the internal array, not a copy. Modifications to the
     * returned array will affect the matrix and vice versa. Use {@link #rowCopy(int)} if you need
     * an independent copy.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}, {4.0f, 5.0f, 6.0f}});
     * matrix.rowView(0);                      // returns [1.0f, 2.0f, 3.0f]
     * matrix.rowView(1);                      // returns [4.0f, 5.0f, 6.0f]
     *
     * float[] firstRow = matrix.rowView(0);
     * firstRow[0] = 99.0f;
     * matrix.get(0, 0);                       // returns 99.0f (live view is shared)
     *
     * matrix.rowView(-1);                     // throws IndexOutOfBoundsException
     * matrix.rowView(2);                      // throws IndexOutOfBoundsException (rowIndex >= rowCount)
     * }</pre>
     *
     * @param rowIndex the index of the row to retrieve (0-based)
     * @return the specified row as a direct reference to internal storage
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @see #rowCopy(int)
     */
    @Override
    public float[] rowView(final int rowIndex) throws IndexOutOfBoundsException {
        checkRowIndex(rowIndex);

        return a[rowIndex];
    }

    /**
     * Returns a defensive copy of the specified row as a new {@code float[]}.
     * Changes to the returned array do not affect this matrix and vice versa.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}, {4.0f, 5.0f, 6.0f}});
     * matrix.rowCopy(0);                      // returns [1.0f, 2.0f, 3.0f]
     * matrix.rowCopy(1);                      // returns [4.0f, 5.0f, 6.0f]
     *
     * float[] firstRow = matrix.rowCopy(0);
     * firstRow[0] = 99.0f;
     * matrix.get(0, 0);                       // returns 1.0f (copy is independent)
     *
     * matrix.rowCopy(-1);                     // throws IndexOutOfBoundsException
     * matrix.rowCopy(2);                      // throws IndexOutOfBoundsException (rowIndex >= rowCount)
     * }</pre>
     *
     * @param rowIndex the index of the row to retrieve (0-based)
     * @return a new float array of length {@code columnCount} containing the values of the specified row
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @see #rowView(int)
     * @see #columnCopy(int)
     */
    @Override
    public float[] rowCopy(final int rowIndex) throws IndexOutOfBoundsException {
        checkRowIndex(rowIndex);

        return a[rowIndex].clone();
    }

    /**
     * Returns a defensive copy of the specified column as a new {@code float[]}.
     *
     * <p>Unlike {@link #rowView(int)}, this method always returns a new array copy since
     * columns are not stored contiguously in memory. Modifications to the returned array
     * will not affect the matrix.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}, {4.0f, 5.0f, 6.0f}});
     * matrix.columnCopy(0);                   // returns [1.0f, 4.0f]
     * matrix.columnCopy(2);                   // returns [3.0f, 6.0f]
     *
     * float[] firstColumn = matrix.columnCopy(0);
     * firstColumn[0] = 99.0f;
     * matrix.get(0, 0);                       // returns 1.0f (copy is independent)
     *
     * matrix.columnCopy(-1);                  // throws IndexOutOfBoundsException
     * matrix.columnCopy(3);                   // throws IndexOutOfBoundsException (columnIndex >= columnCount)
     * }</pre>
     *
     * @param columnIndex the index of the column to retrieve (0-based)
     * @return a new float array of length {@code rowCount} containing the values of the specified column
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @see #rowCopy(int)
     * @see #rowView(int)
     */
    @Override
    public float[] columnCopy(final int columnIndex) throws IndexOutOfBoundsException {
        checkColumnIndex(columnIndex);

        final float[] columnValues = new float[rowCount];

        for (int i = 0; i < rowCount; i++) {
            columnValues[i] = a[i][columnIndex];
        }

        return columnValues;
    }

    /**
     * Sets the values of the specified row by copying from the provided array.
     * All elements in the row are replaced with values from the provided array.
     *
     * <p>The values from the source array are copied into the matrix row.
     * The source array must have exactly the same length as the number of columns in the matrix.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}, {4.0f, 5.0f, 6.0f}});
     * matrix.setRow(0, new float[] {7.0f, 8.0f, 9.0f});
     * matrix.get(0, 0);                              // returns 7.0f
     * matrix.get(0, 2);                              // returns 9.0f
     *
     * matrix.setRow(0, new float[] {1.0f, 2.0f});       // throws IllegalArgumentException (length != columnCount)
     * matrix.setRow(5, new float[] {1.0f, 2.0f, 3.0f}); // throws IndexOutOfBoundsException (row out of range)
     * matrix.setRow(0, (float[]) null);                 // throws IllegalArgumentException
     * }</pre>
     *
     * @param rowIndex the index of the row to set (0-based)
     * @param row the array of values to copy into the row; must have length equal to the number of columns
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @throws IllegalArgumentException if {@code row} is {@code null} or if {@code row.length != columnCount}
     */
    public void setRow(final int rowIndex, final float[] row) throws IndexOutOfBoundsException, IllegalArgumentException {
        checkRowIndex(rowIndex);
        N.checkArgNotNull(row, cs.row);
        N.checkArgument(row.length == columnCount, MSG_ROW_LENGTH_MISMATCH, columnCount, row.length);

        if (row == a[rowIndex] || columnCount == 0) {
            return;
        }

        System.arraycopy(row, 0, a[rowIndex], 0, columnCount);
    }

    /**
     * Sets the values of the specified column by copying from the provided array.
     * All elements in the column are replaced with values from the provided array.
     *
     * <p>The values from the source array are copied into the matrix column.
     * The source array must have exactly the same length as the number of rows in the matrix.</p>
     *
     * <p>If the supplied array is one of this matrix's live backing rows (for example a value returned
     * by {@link #rowView(int)}), the values read are still the ones in place when
     * this method was called.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}, {4.0f, 5.0f, 6.0f}});
     * matrix.setColumn(0, new float[] {7.0f, 8.0f});
     * matrix.get(0, 0);                              // returns 7.0f
     * matrix.get(1, 0);                              // returns 8.0f
     *
     * matrix.setColumn(0, new float[] {1.0f});       // throws IllegalArgumentException (length != rowCount)
     * matrix.setColumn(5, new float[] {1.0f, 2.0f}); // throws IndexOutOfBoundsException (column out of range)
     * matrix.setColumn(0, (float[]) null);           // throws IllegalArgumentException
     * }</pre>
     *
     * @param columnIndex the index of the column to set (0-based)
     * @param column the array of values to copy into the column; must have length equal to the number of rows
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @throws IllegalArgumentException if {@code column} is {@code null} or if {@code column.length != rowCount}
     */
    public void setColumn(final int columnIndex, final float[] column) throws IndexOutOfBoundsException, IllegalArgumentException {
        checkColumnIndex(columnIndex);
        N.checkArgNotNull(column, cs.column);
        N.checkArgument(column.length == rowCount, MSG_COLUMN_LENGTH_MISMATCH, rowCount, column.length);

        if (rowCount == columnCount) {
            // O(1) aliasing guard: column can alias a backing row a[r] only when rowCount == columnCount,
            // and because rows are identity-distinct, only column[columnIndex] can be overwritten (by the write at i == r); that
            // matters only when r < columnIndex, where it would be read afterward, and the saved copy covers every case.
            final float saved = column[columnIndex];

            for (int i = 0; i < rowCount; i++) {
                a[i][columnIndex] = column[i];
            }

            a[columnIndex][columnIndex] = saved;
        } else {
            for (int i = 0; i < rowCount; i++) {
                a[i][columnIndex] = column[i];
            }
        }
    }

    /**
     * Updates all elements in a row in-place by applying the specified operator to each element.
     * This modifies the matrix directly.
     *
     * <p>The operator is applied to each element in the specified row sequentially
     * from left to right (column {@code 0} to column {@code columnCount - 1}).</p>
     *
     * <p>If the operator throws, updates already completed are retained; this method does not
     * roll them back.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}, {4.0f, 5.0f, 6.0f}});
     * matrix.updateRow(0, x -> x * 2);   // matrix row 0 is now [2.0f, 4.0f, 6.0f]
     * matrix.get(0, 1);                  // returns 4.0f
     * matrix.get(1, 0);                  // returns 4.0f (row 1 unchanged)
     *
     * matrix.updateRow(0, x -> x / 0.0f);                                               // row 0 becomes Infinity values
     * boolean rowValueIsPositiveInfinity = matrix.get(0, 0) == Float.POSITIVE_INFINITY; // true
     * matrix.updateRow(5, x -> x);                                                      // throws IndexOutOfBoundsException (row out of range)
     * matrix.updateRow(0, null);                                                        // throws IllegalArgumentException (operator is null)
     * }</pre>
     *
     * @param <E> the type of exception that the operator may throw
     * @param rowIndex the index of the row to update (0-based)
     * @param operator the operator to apply to each element in the row; receives the current
     *             element value and returns the new value
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating an element in the selected row
     */
    public <E extends Exception> void updateRow(final int rowIndex, final Throwables.FloatUnaryOperator<E> operator)
            throws IndexOutOfBoundsException, IllegalArgumentException, E {
        checkRowIndex(rowIndex);
        N.checkArgNotNull(operator, cs.operator);

        final float[] row = a[rowIndex];

        for (int i = 0; i < columnCount; i++) {
            row[i] = operator.applyAsFloat(row[i]);
        }
    }

    /**
     * Updates all elements in a column in-place by applying the specified operator to each element.
     * This modifies the matrix directly.
     *
     * <p>The operator is applied to each element in the specified column sequentially
     * from top to bottom (row {@code 0} to row {@code rowCount - 1}).</p>
     *
     * <p>If the operator throws, updates already completed are retained; this method does not
     * roll them back.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}, {5.0f, 6.0f}});
     * matrix.updateColumn(0, x -> x + 10.0f);   // column 0 becomes [11.0f, 13.0f, 15.0f]
     * matrix.get(0, 0);                         // returns 11.0f
     * matrix.get(2, 0);                         // returns 15.0f
     * matrix.get(0, 1);                         // returns 2.0f (column 1 unchanged)
     *
     * matrix.updateColumn(5, x -> x);           // throws IndexOutOfBoundsException (column out of range)
     * matrix.updateColumn(0, null);             // throws IllegalArgumentException (operator is null)
     * }</pre>
     *
     * @param <E> the type of exception that the operator may throw
     * @param columnIndex the index of the column to update (0-based)
     * @param operator the operator to apply to each element in the column; receives the current
     *             element value and returns the new value
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating an element in the selected column
     */
    public <E extends Exception> void updateColumn(final int columnIndex, final Throwables.FloatUnaryOperator<E> operator)
            throws IndexOutOfBoundsException, IllegalArgumentException, E {
        checkColumnIndex(columnIndex);
        N.checkArgNotNull(operator, cs.operator);

        for (int i = 0; i < rowCount; i++) {
            final float[] row = a[i];
            row[columnIndex] = operator.applyAsFloat(row[columnIndex]);
        }
    }

    /**
     * Returns a copy of the main diagonal elements (upper-left to lower-right) as an array.
     * Rectangular matrices contribute {@code min(rowCount, columnCount)} elements.
     *
     * <p>This method extracts the main diagonal elements at positions (0,0), (1,1), (2,2), etc.
     * The returned array is a copy; modifications to it will not affect the matrix.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}, {4.0f, 5.0f, 6.0f}, {7.0f, 8.0f, 9.0f}});
     * matrix.mainDiagonalCopy();   // returns [1.0f, 5.0f, 9.0f]
     *
     * FloatMatrix.wrap(new float[][] {{5.0f}}).mainDiagonalCopy();             // returns [5.0f] (1x1)
     * FloatMatrix.empty().mainDiagonalCopy();                                // returns [] (empty, square 0x0)
     * FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}}).mainDiagonalCopy(); // returns [1.0f]
     * }</pre>
     *
     * @return a new float array containing a copy of the main diagonal elements
     */
    @Override
    public float[] mainDiagonalCopy() {
        final int diagonalLength = diagonalLength();
        final float[] diagonal = new float[diagonalLength];

        for (int i = 0; i < diagonalLength; i++) {
            diagonal[i] = a[i][i]; // NOSONAR
        }

        return diagonal;
    }

    /**
     * Sets the elements on the main diagonal (upper-left to lower-right).
     * The input length must equal {@code min(rowCount, columnCount)}.
     *
     * <p>This method sets the main diagonal elements at positions (0,0), (1,1), (2,2), etc.</p>
     *
     * <p>The supplied array may be one of this matrix's live backing rows (for example a value returned
     * by {@link #rowView(int)}); because only cell {@code (k, k)} is written in row {@code k} and
     * index {@code k} is already read at that step, the values read are still the ones in place when
     * this method was called.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.setMainDiagonal(new float[] {9.0f, 8.0f});
     * matrix.get(0, 0);                              // returns 9.0f
     * matrix.get(1, 1);                              // returns 8.0f
     * matrix.get(0, 1);                              // returns 2.0f (off-diagonal unchanged)
     *
     * matrix.setMainDiagonal(new float[] {1.0f});                                             // throws IllegalArgumentException (length != min(rowCount, columnCount))
     * FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}}).setMainDiagonal(new float[] {1.0f}); // supported
     * }</pre>
     *
     * @param mainDiagonal the new values for the main diagonal; must be non-{@code null} and of length {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null} or its length is not equal to {@code min(rowCount, columnCount)}
     */
    @Override
    public void setMainDiagonal(final float[] mainDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(mainDiagonal, cs.mainDiagonal);
        final int diagonalLength = diagonalLength();
        N.checkArgument(mainDiagonal.length == diagonalLength, MSG_DIAGONAL_LENGTH_MISMATCH, diagonalLength, mainDiagonal.length);

        for (int i = 0; i < diagonalLength; i++) {
            a[i][i] = mainDiagonal[i];
        }
    }

    /**
     * Updates the values on the main diagonal (upper-left to lower-right) by applying the specified operator.
     * Rectangular matrices update {@code min(rowCount, columnCount)} elements.
     *
     * <p>If the operator throws, updates already completed are retained; this method does not
     * roll them back.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.updateMainDiagonal(x -> x * x);   // squares the diagonal: (0,0)->1, (1,1)->16
     * matrix.get(0, 0);                        // returns 1.0f
     * matrix.get(1, 1);                        // returns 16.0f
     * matrix.get(0, 1);                        // returns 2.0f (off-diagonal unchanged)
     *
     * matrix.updateMainDiagonal(x -> x / 0.0f);                                              // 1.0f/0.0f -> Infinity at (0,0)
     * boolean diagonalValueIsPositiveInfinity = matrix.get(0, 0) == Float.POSITIVE_INFINITY; // true
     * matrix.updateMainDiagonal(null);                                                       // throws IllegalArgumentException (operator is null)
     * FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}}).updateMainDiagonal(x -> x);         // supported
     * }</pre>
     *
     * @param <E> the type of exception that the operator may throw
     * @param operator the operator to apply to each diagonal element; receives current element value and returns new value
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating a main-diagonal element
     */
    public <E extends Exception> void updateMainDiagonal(final Throwables.FloatUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        final int diagonalLength = diagonalLength();

        for (int i = 0; i < diagonalLength; i++) {
            final float[] row = a[i];
            row[i] = operator.applyAsFloat(row[i]);
        }
    }

    /**
     * Returns a copy of the anti-diagonal elements (upper-right to lower-left) as an array.
     * Rectangular matrices contribute {@code min(rowCount, columnCount)} elements.
     *
     * <p>This method extracts the anti-diagonal (secondary diagonal) elements from
     * the top-right corner toward the lower-left, at positions {@code (i, columnCount - 1 - i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     * The returned array is a copy; modifications to it will not affect the matrix.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}, {4.0f, 5.0f, 6.0f}, {7.0f, 8.0f, 9.0f}});
     * matrix.antiDiagonalCopy();   // returns [3.0f, 5.0f, 7.0f]
     *
     * FloatMatrix.wrap(new float[][] {{5.0f}}).antiDiagonalCopy();             // returns [5.0f] (1x1)
     * FloatMatrix.empty().antiDiagonalCopy();                                // returns [] (empty, square 0x0)
     * FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}}).antiDiagonalCopy(); // returns [3.0f]
     * }</pre>
     *
     * @return a new float array containing a copy of the anti-diagonal elements
     */
    @Override
    public float[] antiDiagonalCopy() {
        final int diagonalLength = diagonalLength();
        final float[] diagonal = new float[diagonalLength];

        for (int i = 0; i < diagonalLength; i++) {
            diagonal[i] = a[i][columnCount - i - 1];
        }

        return diagonal;
    }

    /**
     * Sets the elements on the anti-diagonal (upper-right to lower-left).
     * The input length must equal {@code min(rowCount, columnCount)}.
     *
     * <p>This method sets the anti-diagonal (secondary diagonal) elements from
     * the top-right corner toward the lower-left, at positions {@code (i, columnCount - 1 - i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.</p>
     *
     * <p>The supplied array may be one of this matrix's live backing rows (for example a value returned
     * by {@link #rowView(int)}); the values read are still the ones in place when this method was called.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.setAntiDiagonal(new float[] {9.0f, 8.0f});
     * matrix.get(0, 1);                              // returns 9.0f
     * matrix.get(1, 0);                              // returns 8.0f
     * matrix.get(0, 0);                              // returns 1.0f (off anti-diagonal unchanged)
     *
     * matrix.setAntiDiagonal(new float[] {1.0f});                                             // throws IllegalArgumentException (length != min(rowCount, columnCount))
     * FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}}).setAntiDiagonal(new float[] {1.0f}); // supported
     * }</pre>
     *
     * @param antiDiagonal the new values for the anti-diagonal; must be non-{@code null} and of length {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null} or its length is not equal to {@code min(rowCount, columnCount)}
     */
    @Override
    public void setAntiDiagonal(final float[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);
        final int diagonalLength = diagonalLength();
        N.checkArgument(antiDiagonal.length == diagonalLength, MSG_DIAGONAL_LENGTH_MISMATCH, diagonalLength, antiDiagonal.length);

        if (columnCount == diagonalLength) {
            // O(1) aliasing guard: antiDiagonal can alias a written backing row a[r] only when columnCount == diagonalLength.
            // Because row r writes only column j = diagonalLength - 1 - r, reading both ends of each symmetric pair (i, j)
            // before writing guarantees the original values are observed without allocating a snapshot.
            final int half = diagonalLength >>> 1;

            for (int i = 0, j = diagonalLength - 1; i < half; i++, j--) {
                final float vi = antiDiagonal[i];
                final float vj = antiDiagonal[j];
                a[i][j] = vi;
                a[j][i] = vj;
            }

            if ((diagonalLength & 1) != 0) {
                a[half][half] = antiDiagonal[half];
            }
        } else {
            for (int i = 0; i < diagonalLength; i++) {
                a[i][columnCount - i - 1] = antiDiagonal[i];
            }
        }
    }

    /**
     * Updates the values on the anti-diagonal (upper-right to lower-left) by applying the specified operator.
     * Rectangular matrices update {@code min(rowCount, columnCount)} elements.
     *
     * <p>If the operator throws, updates already completed are retained; this method does not
     * roll them back.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.updateAntiDiagonal(x -> -x);   // negates anti-diagonal: (0,1)->-2, (1,0)->-3
     * matrix.get(0, 1);                     // returns -2.0f
     * matrix.get(1, 0);                     // returns -3.0f
     * matrix.get(0, 0);                     // returns 1.0f (off anti-diagonal unchanged)
     *
     * matrix.updateAntiDiagonal(x -> x / 0.0f);                                                  // -2.0f/0.0f -> -Infinity at (0,1)
     * boolean antiDiagonalValueIsNegativeInfinity = matrix.get(0, 1) == Float.NEGATIVE_INFINITY; // true
     * matrix.updateAntiDiagonal(null);                                                           // throws IllegalArgumentException (operator is null)
     * FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}}).updateAntiDiagonal(x -> x);             // supported
     * }</pre>
     *
     * @param <E> the type of exception that the operator may throw
     * @param operator the operator to apply to each anti-diagonal element; receives current element value and returns new value
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating an anti-diagonal element
     */
    public <E extends Exception> void updateAntiDiagonal(final Throwables.FloatUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        final int diagonalLength = diagonalLength();

        for (int i = 0; i < diagonalLength; i++) {
            final float[] row = a[i];
            final int col = columnCount - i - 1;
            row[col] = operator.applyAsFloat(row[col]);
        }
    }

    /**
     * Updates all elements in the matrix in-place by applying the specified operator.
     * This modifies the matrix directly.
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When this operation is not parallelized, elements are processed in row-major order;
     * when it is parallelized, the encounter order is unspecified.</p>
     *
     * <p>If evaluating the operator throws, completed updates are retained;
     * this method does not roll them back. Sequential execution stops at the failing element in
     * row-major order. With parallel execution, the set of completed updates is unspecified.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.updateAll(x -> x * 2);   // matrix is now [[2.0f, 4.0f], [6.0f, 8.0f]]
     * matrix.get(0, 0);               // returns 2.0f
     * matrix.get(1, 1);               // returns 8.0f
     *
     * matrix.updateAll(x -> 0.0f / 0.0f);        // every cell becomes NaN
     * Float.isNaN(matrix.get(0, 0));             // returns true
     * FloatMatrix.empty().updateAll(x -> x * 2); // no-op on empty matrix (no exception)
     * }</pre>
     *
     * @param <E> the type of exception that the operator may throw
     * @param operator the operator to apply to each element; receives the current element value
     *             and returns the new value
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating a matrix element
     */
    public <E extends Exception> void updateAll(final Throwables.FloatUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = operator.applyAsFloat(row[j]);
                    }
                }
            });
        } else {
            for (final float[] row : a) {
                for (int j = 0; j < columnCount; j++) {
                    row[j] = operator.applyAsFloat(row[j]);
                }
            }
        }
    }

    /**
     * Updates all elements in the matrix in-place based on their position (row and column indices).
     * This modifies the matrix directly.
     *
     * <p>The mapper receives the row and column indices for each element and returns the new value
     * for that position. This is useful for initializing matrices based on position patterns or
     * mathematical formulas. The operation may be performed in parallel for large matrices. If parallelized, the supplied function must be thread-safe.
     * When this operation is not parallelized, positions are processed in row-major order;
     * when it is parallelized, the encounter order is unspecified.</p>
     *
     * <p>If evaluating the mapper throws (or returns {@code null} when unboxed), completed updates are retained;
     * this method does not roll them back. Sequential execution stops at the failing element in
     * row-major order. With parallel execution, the set of completed updates is unspecified.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{0.0f, 0.0f, 0.0f}, {0.0f, 0.0f, 0.0f}});
     * matrix.updateAll((i, j) -> (float) (i + j));   // matrix is now [[0.0f, 1.0f, 2.0f], [1.0f, 2.0f, 3.0f]]
     * matrix.get(1, 2);                              // returns 3.0f
     *
     * matrix.updateAll((i, j) -> i * 10.0f + j);     // position encoding: [[0.0f, 1.0f, 2.0f], [10.0f, 11.0f, 12.0f]]
     * matrix.get(1, 1);                              // returns 11.0f
     *
     * FloatMatrix.empty().updateAll((i, j) -> 1.0f);                               // no-op on empty matrix (no exception)
     * matrix.updateAll((Throwables.IntBiFunction<Float, RuntimeException>) null); // throws IllegalArgumentException
     * matrix.updateAll((i, j) -> (Float) null);                                   // throws NullPointerException (null auto-unboxing)
     * }</pre>
     *
     * @param <E> the type of exception that the mapper may throw
     * @param mapper the function that receives row index and column index (0-based) and returns
     *             the new value for that position; the returned {@code Float} is unboxed, so it
     *             must not be {@code null}
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while computing a value for a matrix position
     * @throws NullPointerException if {@code mapper} returns {@code null} for a matrix position
     */
    public <E extends Exception> void updateAll(final Throwables.IntBiFunction<? extends Float, E> mapper)
            throws IllegalArgumentException, E, NullPointerException {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = mapper.apply(i, j);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final float[] row = a[i];

                for (int j = 0; j < columnCount; j++) {
                    row[j] = mapper.apply(i, j);
                }
            }
        }
    }

    /**
     * Conditionally replaces elements in-place based on a predicate.
     * All elements that satisfy the predicate are replaced with the specified new value.
     * This modifies the matrix directly.
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When this operation is not parallelized, elements are processed in row-major order;
     * when it is parallelized, the encounter order is unspecified.</p>
     *
     * <p><b>Floating-point note:</b> {@code NaN} fails ordering comparisons such as {@code <},
     * {@code >}, {@code <=}, {@code >=} and is not equal to itself under {@code ==}. To match
     * {@code NaN} cells use {@link Float#isNaN(float)} (e.g. {@code x -> Float.isNaN(x)}); to
     * match {@code +/-Infinity} use {@link Float#isInfinite(float)}.</p>
     *
     * <p>If evaluating the predicate throws, completed updates are retained;
     * this method does not roll them back. Sequential execution stops at the failing element in
     * row-major order. With parallel execution, the set of completed updates is unspecified.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{-1.0f, 2.0f, -3.0f}, {4.0f, -5.0f, 6.0f}});
     * matrix.replaceIf(x -> x < 0, 0.0f);       // matrix is now [[0.0f, 2.0f, 0.0f], [4.0f, 0.0f, 6.0f]]
     * matrix.get(0, 0);                         // returns 0.0f
     *
     * matrix.replaceIf(x -> x > 3.0f, 99.0f);   // matrix is now [[0.0f, 2.0f, 0.0f], [99.0f, 0.0f, 99.0f]]
     * matrix.get(1, 0);                         // returns 99.0f
     *
     * // NaN note: ordering comparisons fail on NaN, so use Float.isNaN to match it
     * FloatMatrix nans = FloatMatrix.wrap(new float[][] {{Float.NaN, 1.0f}});
     * nans.replaceIf(x -> Float.isNaN(x), 0.0f);   // NaN cell replaced with 0.0f
     * nans.get(0, 0);                              // returns 0.0f
     * matrix.replaceIf(x -> x == 0.0f, Float.NaN); // matching cells set to NaN
     * Float.isNaN(matrix.get(0, 0));               // returns true
     * }</pre>
     *
     * @param <E> the type of exception that the predicate may throw
     * @param predicate the condition to test each element; elements for which this returns
     *                  {@code true} will be replaced; must not be {@code null}
     * @param newValue the value to use for replacing matching elements (may be {@code NaN},
     *                 {@code +/-Infinity}, or {@code -0.0f})
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a matrix element
     */
    public <E extends Exception> void replaceIf(final Throwables.FloatPredicate<E> predicate, final float newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        if (predicate.test(row[j])) {
                            row[j] = newValue;
                        }
                    }
                }
            });
        } else {
            for (final float[] row : a) {
                for (int j = 0; j < columnCount; j++) {
                    if (predicate.test(row[j])) {
                        row[j] = newValue;
                    }
                }
            }
        }
    }

    /**
     * Conditionally replaces elements in-place based on their position (row and column indices).
     * Elements at positions that satisfy the predicate are replaced with the specified new value.
     * This modifies the matrix directly.
     *
     * <p>This is useful for position-based replacements such as setting diagonals, borders,
     * or specific regions. The operation may be performed in parallel for large matrices. If parallelized, the supplied function must be thread-safe.
     * When this operation is not parallelized, elements are processed in row-major order;
     * when it is parallelized, the encounter order is unspecified.</p>
     *
     * <p>Nonmatching positions perform no write.</p>
     *
     * <p>If evaluating the predicate throws, completed updates are retained;
     * this method does not roll them back. Sequential execution stops at the failing element in
     * row-major order. With parallel execution, the set of completed updates is unspecified.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}, {4.0f, 5.0f, 6.0f}, {7.0f, 8.0f, 9.0f}});
     * matrix.replaceIf((i, j) -> i == j, 0.0f);   // main diagonal -> 0: [[0,2,3],[4,0,6],[7,8,0]]
     * matrix.get(1, 1);                           // returns 0.0f
     *
     * matrix.replaceIf((i, j) -> i == 0 || j == 0, 99.0f); // first row/column -> 99
     * matrix.get(0, 0);                                    // returns 99.0f
     * matrix.get(2, 2);                                    // returns 0.0f (unchanged by this step)
     * FloatMatrix.empty().replaceIf((i, j) -> true, 1.0f); // no-op on empty matrix (no exception)
     * }</pre>
     *
     * @param <E> the type of exception that the predicate may throw
     * @param predicate the condition to test each position; receives row index and column index (0-based)
     *                  and returns {@code true} if the element at that position should be replaced;
     *                  must not be {@code null}
     * @param newValue the value to use for replacing at matching positions (may be {@code NaN},
     *                 {@code +/-Infinity}, or {@code -0.0f})
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a matrix position
     */
    public <E extends Exception> void replaceIf(final Throwables.IntBiPredicate<E> predicate, final float newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        if (predicate.test(i, j)) {
                            row[j] = newValue;
                        }
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final float[] row = a[i];

                for (int j = 0; j < columnCount; j++) {
                    if (predicate.test(i, j)) {
                        row[j] = newValue;
                    }
                }
            }
        }
    }

    /**
     * Creates a new {@code FloatMatrix} by applying the specified function to each element of this matrix.
     * The original matrix is not modified. Each element is transformed independently by the function,
     * and the results are collected into a new matrix with the same dimensions. The operation may be
     * performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized,
     * the encounter order is unspecified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * FloatMatrix squared = matrix.map(f -> f * f);
     * squared.get(1, 1);                   // returns 16.0f
     * matrix.get(1, 1);                    // returns 4.0f (original unchanged)
     *
     * FloatMatrix recip = matrix.map(f -> 1.0f / f);
     * recip.get(0, 0);                     // returns 1.0f
     * FloatMatrix divZero = matrix.map(f -> f / 0.0f);
     * boolean mappedValueIsPositiveInfinity = divZero.get(0, 0) == Float.POSITIVE_INFINITY; // true
     * FloatMatrix.empty().map(f -> f).isEmpty();                                            // returns true
     * }</pre>
     *
     * @param <E> the exception type that the function may throw
     * @param mapper the mapping function to apply to each element; must not be {@code null}
     * @return a new {@code FloatMatrix} with the mapped values (same dimensions as the original)
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while converting a matrix element
     * @see #updateAll(Throwables.FloatUnaryOperator)
     */
    public <E extends Exception> FloatMatrix map(final Throwables.FloatUnaryOperator<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_FLOAT_MATRIX : wrapResult(new float[rowCount][columnCount], columnCount);
        }

        final float[][] result = new float[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] row = a[i];
                    final float[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsFloat(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final float[] row = a[i];
                final float[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = mapper.applyAsFloat(row[j]);
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Creates a new {@code IntMatrix} by applying a function that converts float values to int.
     * This operation may be executed in parallel for better performance on large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized,
     * the encounter order is unspecified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.6f, 2.4f}, {3.7f, 4.2f}});
     * IntMatrix truncated = matrix.mapToInt(f -> (int) f);
     * truncated.get(0, 0);                 // returns 1 (1.6 truncated toward zero)
     * truncated.get(1, 1);                 // returns 4 (4.2 truncated toward zero)
     *
     * FloatMatrix.empty().mapToInt(f -> (int) f).isEmpty();                    // returns true
     * matrix.mapToInt((Throwables.FloatToIntFunction<RuntimeException>) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception that the function may throw
     * @param mapper the function to convert float values to int; must not be {@code null}
     * @return a new {@link IntMatrix} with the converted values
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while converting a matrix element
     * @see #toIntMatrix()
     */
    public <E extends Exception> IntMatrix mapToInt(final Throwables.FloatToIntFunction<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? IntMatrix.empty() : IntMatrix.wrapResult(new int[rowCount][columnCount], columnCount);
        }

        final int[][] result = new int[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] row = a[i];
                    final int[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsInt(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final float[] row = a[i];
                final int[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = mapper.applyAsInt(row[j]);
                }
            }
        }

        return IntMatrix.wrapResult(result, columnCount);
    }

    /**
     * Creates a new {@code LongMatrix} by applying a function that converts float values to long.
     * This operation may be executed in parallel for better performance on large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized,
     * the encounter order is unspecified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.6f, 2.4f}, {3.7f, 4.2f}});
     * LongMatrix truncated = matrix.mapToLong(f -> (long) f);
     * truncated.get(0, 0);                 // returns 1L (1.6 truncated toward zero)
     * truncated.get(1, 1);                 // returns 4L (4.2 truncated toward zero)
     *
     * FloatMatrix.empty().mapToLong(f -> (long) f).isEmpty();                    // returns true
     * matrix.mapToLong((Throwables.FloatToLongFunction<RuntimeException>) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception that the function may throw
     * @param mapper the function to convert float values to long; must not be {@code null}
     * @return a new {@link LongMatrix} with the converted values
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while converting a matrix element
     * @see #toLongMatrix()
     */
    public <E extends Exception> LongMatrix mapToLong(final Throwables.FloatToLongFunction<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? LongMatrix.empty() : LongMatrix.wrapResult(new long[rowCount][columnCount], columnCount);
        }

        final long[][] result = new long[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] row = a[i];
                    final long[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsLong(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final float[] row = a[i];
                final long[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = mapper.applyAsLong(row[j]);
                }
            }
        }

        return LongMatrix.wrapResult(result, columnCount);
    }

    /**
     * Creates a new {@code DoubleMatrix} by applying a function that converts float values to double.
     * This operation may be executed in parallel for better performance on large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized,
     * the encounter order is unspecified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * DoubleMatrix scaled = matrix.mapToDouble(f -> f * 2.0);
     * scaled.get(0, 0);                    // returns 2.0
     * scaled.get(1, 1);                    // returns 8.0
     *
     * FloatMatrix.empty().mapToDouble(f -> (double) f).isEmpty();                    // returns true
     * matrix.mapToDouble((Throwables.FloatToDoubleFunction<RuntimeException>) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception that the function may throw
     * @param mapper the function to convert float values to double; must not be {@code null}
     * @return a new {@link DoubleMatrix} with the converted values
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while converting a matrix element
     * @see #toDoubleMatrix()
     */
    public <E extends Exception> DoubleMatrix mapToDouble(final Throwables.FloatToDoubleFunction<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? DoubleMatrix.empty() : DoubleMatrix.wrapResult(new double[rowCount][columnCount], columnCount);
        }

        final double[][] result = new double[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] row = a[i];
                    final double[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsDouble(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final float[] row = a[i];
                final double[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = mapper.applyAsDouble(row[j]);
                }
            }
        }

        return DoubleMatrix.wrapResult(result, columnCount);
    }

    /**
     * Creates a new object {@code Matrix} by applying the specified function to each element of this matrix.
     * The original matrix is not modified. Each {@code float} element is independently converted to an object
     * of type {@code R} by the function, and the results are collected into a new {@code Matrix} with the same dimensions.
     * The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized,
     * the encounter order is unspecified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * Matrix<String> labels = matrix.mapToObj(f -> "v" + f, String.class);
     * labels.get(0, 0);                   // returns "v1.0"
     * labels.get(1, 1);                   // returns "v4.0"
     *
     * Matrix<Integer> ints = matrix.mapToObj(f -> (int) f, Integer.class);
     * ints.get(1, 0);                                                 // returns 3
     * FloatMatrix.empty().mapToObj(f -> "x", String.class).isEmpty(); // returns true
     * }</pre>
     *
     * @param <R> the type of elements in the resulting matrix
     * @param <E> the exception type that the function may throw
     * @param mapper the mapping function that converts each {@code float} element to type {@code R}; must not be {@code null}
     * @param targetElementType the class object representing the target element type (used for array creation);
     *        must not be {@code null} or {@code void.class}, and must have fewer than 254 array dimensions
     * @return a new {@code Matrix<R>} with the mapped values (same dimensions as the original)
     * @throws IllegalArgumentException if {@code mapper} or {@code targetElementType} is {@code null},
     *         or {@code targetElementType} is {@code void.class} or an array type with at least 254 dimensions
     * @throws E if {@code mapper} throws while converting a matrix element
     * @throws ArrayStoreException if a non-null value returned by {@code mapper} is incompatible with
     *         {@code targetElementType}, after a primitive scalar type is replaced by its wrapper type
     */
    public <R, E extends Exception> Matrix<R> mapToObj(final Throwables.FloatFunction<? extends R, E> mapper, final Class<R> targetElementType)
            throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(mapper, cs.mapper);
        N.checkArgNotNull(targetElementType, cs.targetElementType);

        final R[][] result = Matrices.newMatrixArray(rowCount, columnCount, targetElementType);

        if (isEmpty()) {
            return Matrix.newResult(result, targetElementType, columnCount);
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] row = a[i];
                    final R[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.apply(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final float[] row = a[i];
                final R[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = mapper.apply(row[j]);
                }
            }
        }

        return Matrix.newResult(result, targetElementType, columnCount);
    }

    /**
     * Fills the entire matrix with the specified value in-place.
     * This method modifies the matrix directly, setting every element to the same value.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.fill(0.0f);
     * matrix.get(0, 0);              // returns 0.0f
     * matrix.get(1, 1);              // returns 0.0f
     *
     * FloatMatrix ones = FloatMatrix.wrap(new float[3][3]);
     * ones.fill(1.0f);
     * ones.get(2, 2);               // returns 1.0f
     * matrix.fill(Float.NaN);
     * Float.isNaN(matrix.get(0, 0));  // returns true
     * FloatMatrix.empty().fill(1.0f); // no-op on empty matrix (no exception)
     * }</pre>
     *
     * @param value the value to fill the matrix with
     */
    public void fill(final float value) {
        if (isEmpty()) {
            return;
        }

        for (int i = 0; i < rowCount; i++) {
            java.util.Arrays.fill(a[i], value);
        }
    }

    /**
     * Copies values into this matrix from another two-dimensional array, starting at position {@code (0, 0)}.
     * Equivalent to {@code copyFrom(0, 0, source)}.
     * The source array can be smaller than this matrix; only the overlapping region is copied.
     * If the source array is larger, only the portion that fits is copied. {@code null} rows in
     * {@code source} are skipped (the corresponding row of this matrix is left unchanged).
     * The matrix is modified in-place.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[3][3]);
     * matrix.copyFrom(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.get(0, 0);                              // returns 1.0f
     * matrix.get(1, 1);                              // returns 4.0f
     * matrix.get(2, 2);                              // returns 0.0f (outside the copied region)
     *
     * // Source larger than matrix: only the portion that fits is copied
     * FloatMatrix small = FloatMatrix.wrap(new float[1][1]);
     * small.copyFrom(new float[][] {{7.0f, 8.0f}, {9.0f, 10.0f}});
     * small.get(0, 0);                               // returns 7.0f
     * matrix.copyFrom((float[][]) null);                 // throws IllegalArgumentException (null source)
     * }</pre>
     *
     * @param source the two-dimensional array to copy values from; must not be {@code null}
     * @throws IllegalArgumentException if {@code source} is {@code null}
     * @see #copyFrom(int, int, float[][])
     */
    public void copyFrom(final float[][] source) throws IllegalArgumentException {
        copyFrom(0, 0, source);
    }

    /**
     * Copies values into a region of this matrix from another two-dimensional array, starting at the
     * specified destination position.
     * The source array can extend beyond this matrix's bounds; only the overlapping region is copied.
     * The matrix is modified in-place. {@code null} rows in {@code source} are skipped (the
     * corresponding destination row is left unchanged). Elements outside the matrix bounds are ignored.
     * Source rows may be this matrix's own backing rows (for example arrays returned by {@link #rowView(int)});
     * overlapping copies still read every source value as it was when this method was called.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[3][3]);
     * matrix.copyFrom(1, 1, new float[][] {{9.0f, 8.0f}, {7.0f, 6.0f}});
     * matrix.get(1, 1);                              // returns 9.0f
     * matrix.get(2, 2);                              // returns 6.0f
     * matrix.get(0, 0);                              // returns 0.0f (outside the copied region)
     *
     * matrix.copyFrom(3, 0, new float[][] {{1.0f}});    // destRowIndex == rowCount: nothing copied (no exception)
     * matrix.copyFrom(-1, 0, new float[][] {{1.0f}});   // throws IndexOutOfBoundsException (negative destRowIndex)
     * matrix.copyFrom(0, 0, (float[][]) null);          // throws IllegalArgumentException (null source)
     * }</pre>
     *
     * @param destRowIndex the target row index in this matrix (0-based, must satisfy {@code 0 <= destRowIndex <= rowCount})
     * @param destColumnIndex the target column index in this matrix (0-based, must satisfy {@code 0 <= destColumnIndex <= columnCount})
     * @param source the source array to copy values from; must not be {@code null}
     * @throws IndexOutOfBoundsException if {@code destRowIndex < 0} or {@code destRowIndex > rowCount},
     *         or if {@code destColumnIndex < 0} or {@code destColumnIndex > columnCount}
     * @throws IllegalArgumentException if {@code source} is {@code null}
     */
    public void copyFrom(final int destRowIndex, final int destColumnIndex, final float[][] source) throws IndexOutOfBoundsException, IllegalArgumentException {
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

        final float[][] sourceSnapshot = snapshotRowsIfBackingRows(source, destRowIndex, destColumnIndex);
        final int maxCols = columnCount - destColumnIndex;

        for (int i = 0, minLen = Math.min(rowCount - destRowIndex, sourceSnapshot.length); i < minLen; i++) {
            final float[] srcRow = sourceSnapshot[i];

            if (srcRow != null) {
                final int copyLen = Math.min(srcRow.length, maxCols);
                final float[] dstRow = a[i + destRowIndex];

                if (copyLen > 0 && (srcRow != dstRow || destColumnIndex != 0)) {
                    System.arraycopy(srcRow, 0, dstRow, destColumnIndex, copyLen);
                }
            }
        }
    }

    /**
     * Returns a copy of this matrix.
     * The returned matrix is a completely independent copy; modifications to one
     * do not affect the other.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix original = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * FloatMatrix copy = original.copy();
     * copy.get(0, 0);                       // returns 1.0f
     * copy.equals(original);                // returns true
     *
     * copy.set(0, 0, 99.0f);
     * original.get(0, 0);                   // returns 1.0f (original unchanged)
     * copy.get(0, 0);                       // returns 99.0f (copy modified)
     *
     * FloatMatrix.empty().copy().isEmpty(); // returns true
     * }</pre>
     *
     * @return a copy of this matrix with full independence guarantee, or the shared {@link #empty()} instance
     *         if this matrix is {@code 0 x 0} (it has no cells to share)
     */
    @Override
    public FloatMatrix copy() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        final float[][] c = new float[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            c[i] = a[i].clone();
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Creates a copy of a row range from this matrix.
     * The returned matrix contains only the specified rows and is completely independent from the original matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}, {5.0f, 6.0f}});
     * FloatMatrix subset = matrix.copyRows(1, 3);
     * subset.rowCount();                         // returns 2
     * subset.get(0, 0);                          // returns 3.0f -> {{3.0f, 4.0f}, {5.0f, 6.0f}}
     *
     * matrix.copyRows(1, 1).rowCount();              // returns 0 (empty range)
     *
     * matrix.copyRows(-1, 2);                        // throws IndexOutOfBoundsException (fromRowIndex < 0)
     * matrix.copyRows(0, 5);                         // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @return a new {@code FloatMatrix} containing the specified rows (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} singleton if the result is {@code 0 x 0}
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     */
    @Override
    public FloatMatrix copyRows(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex && columnCount == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        final float[][] c = new float[toRowIndex - fromRowIndex][];

        for (int i = fromRowIndex; i < toRowIndex; i++) {
            c[i - fromRowIndex] = a[i].clone();
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Creates a copy of a submatrix defined by row and column ranges.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}, {4.0f, 5.0f, 6.0f}, {7.0f, 8.0f, 9.0f}});
     * FloatMatrix submatrix = matrix.copyRegion(0, 2, 1, 3);
     * submatrix.get(0, 0);                         // returns 2.0f
     * submatrix.get(1, 1);                         // returns 6.0f -> {{2.0f, 3.0f}, {5.0f, 6.0f}}
     *
     * matrix.copyRegion(0, 1, 0, 1).get(0, 0);           // returns 1.0f (single-cell submatrix)
     *
     * matrix.copyRegion(0, 2, 1, 5);                     // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * matrix.copyRegion(-1, 2, 0, 2);                    // throws IndexOutOfBoundsException (fromRowIndex < 0)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a new {@code FloatMatrix} containing the specified submatrix (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} singleton if the result is {@code 0 x 0}
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         {@code fromRowIndex > toRowIndex}, {@code fromColumnIndex < 0},
     *         {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     */
    @Override
    public FloatMatrix copyRegion(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex)
            throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        final int newRowCount = toRowIndex - fromRowIndex;
        final int newColumnCount = toColumnIndex - fromColumnIndex;

        if (newRowCount == 0) {
            return newColumnCount == 0 ? EMPTY_FLOAT_MATRIX : wrapResult(new float[0][newColumnCount], newColumnCount);
        }

        if (newColumnCount == 0) {
            return wrapResult(new float[newRowCount][0], 0);
        }

        final float[][] c = new float[newRowCount][];

        if (newColumnCount == columnCount) {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                c[i - fromRowIndex] = a[i].clone();
            }
        } else {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                c[i - fromRowIndex] = java.util.Arrays.copyOfRange(a[i], fromColumnIndex, toColumnIndex);
            }
        }

        return wrapResult(c, newColumnCount);
    }

    /**
     * Returns a new matrix whose dimensions are exactly {@code newRowCount × newColumnCount},
     * anchored at the top-left corner of this matrix. New cells are filled with {@code 0.0f}.
     *
     * <ul>
     *   <li><b>If a dimension shrinks</b> — elements beyond the new boundary are discarded
     *       (excess rows removed from the bottom, excess columns removed from the right).</li>
     *   <li><b>If a dimension grows</b> — new cells are filled with {@code 0.0f}.</li>
     *   <li><b>Mixed case</b> — each dimension is treated independently, so it is valid
     *       to grow rows while truncating columns, or vice versa.</li>
     * </ul>
     *
     * <p>The original matrix is never modified. The result has independent cell storage; a
     * {@code 0 x 0} result uses the shared empty matrix.</p>
     *
     * <p><b>Comparison with {@link #pad(int, int, int, int)}:</b>
     * {@code resize} takes <em>absolute</em> target dimensions and may truncate existing content.
     * {@code pad} takes <em>relative</em> padding amounts per edge and <em>never truncates</em>.
     * Use {@code pad} when the entire original content must be preserved.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}, {4.0f, 5.0f, 6.0f}, {7.0f, 8.0f, 9.0f}});
     *
     * // Grow: both dimensions larger — new cells filled with 0.0f
     * FloatMatrix grown = matrix.resize(4, 4);
     * // Result: [[1.0, 2.0, 3.0, 0.0],
     * //          [4.0, 5.0, 6.0, 0.0],
     * //          [7.0, 8.0, 9.0, 0.0],
     * //          [0.0, 0.0, 0.0, 0.0]]
     *
     * // Truncate: both dimensions smaller — bottom rows and right columns discarded
     * FloatMatrix truncated = matrix.resize(2, 2);
     * // Result: [[1.0, 2.0],
     * //          [4.0, 5.0]]
     *
     * // Mixed: grow rows, truncate columns
     * FloatMatrix mixed = matrix.resize(4, 2);
     * // Result: [[1.0, 2.0],
     * //          [4.0, 5.0],
     * //          [7.0, 8.0],
     * //          [0.0, 0.0]]
     *
     * grown.get(3, 3);               // returns 0.0f (new cell)
     * truncated.rowCount();          // returns 2
     * matrix.resize(0, 0).isEmpty(); // returns true
     * matrix.resize(-1, 2);          // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the row count of the returned matrix; must be {@code >= 0}
     * @param newColumnCount the column count of the returned matrix; must be {@code >= 0}
     * @return a new {@code FloatMatrix} with the specified dimensions
     * @throws IllegalArgumentException if {@code newRowCount} or {@code newColumnCount} is negative
     * @see #resize(int, int, float)
     * @see #pad(int, int, int, int)
     */
    @Override
    public FloatMatrix resize(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        return resize(newRowCount, newColumnCount, 0);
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
     * <p>The original matrix is never modified. The result has independent cell storage; a
     * {@code 0 x 0} result uses the shared empty matrix.</p>
     *
     * <p><b>Comparison with {@link #pad(int, int, int, int, float)}:</b>
     * {@code resize} takes <em>absolute</em> target dimensions and may truncate existing content.
     * {@code pad} takes <em>relative</em> padding amounts per edge and <em>never truncates</em>.
     * Use {@code pad} when the entire original content must be preserved.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}, {4.0f, 5.0f, 6.0f}, {7.0f, 8.0f, 9.0f}});
     *
     * // Grow: both dimensions larger — new cells filled with 9.0f
     * FloatMatrix grown = matrix.resize(4, 4, 9.0f);
     * // Result: [[1.0, 2.0, 3.0, 9.0],
     * //          [4.0, 5.0, 6.0, 9.0],
     * //          [7.0, 8.0, 9.0, 9.0],
     * //          [9.0, 9.0, 9.0, 9.0]]
     *
     * // Truncate: both dimensions smaller — bottom rows and right columns discarded
     * FloatMatrix truncated = matrix.resize(2, 2, 9.0f);
     * // Result: [[1.0, 2.0],
     * //          [4.0, 5.0]]
     *
     * // Mixed: grow rows, truncate columns
     * FloatMatrix mixed = matrix.resize(4, 2, 9.0f);
     * // Result: [[1.0, 2.0],
     * //          [4.0, 5.0],
     * //          [7.0, 8.0],
     * //          [9.0, 9.0]]
     *
     * grown.get(3, 3);                          // returns 9.0f (new cell uses defaultValue)
     * grown.get(0, 0);                          // returns 1.0f (original content preserved)
     * matrix.resize(4, 4, Float.NaN).get(3, 3); // returns NaN (verify with Float.isNaN)
     * matrix.resize(2, -1, 9.0f);               // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the row count of the returned matrix; must be {@code >= 0}
     * @param newColumnCount the column count of the returned matrix; must be {@code >= 0}
     * @param defaultValue the float value used to fill any newly created cells (may be {@code NaN},
     *                     {@code +/-Infinity}, or {@code -0.0f})
     * @return a new {@code FloatMatrix} with the specified dimensions
     * @throws IllegalArgumentException if {@code newRowCount} or {@code newColumnCount} is negative
     * @see #resize(int, int)
     * @see #pad(int, int, int, int, float)
     */
    public FloatMatrix resize(final int newRowCount, final int newColumnCount, final float defaultValue) throws IllegalArgumentException {
        N.checkArgument(newRowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newRowCount, newRowCount);
        N.checkArgument(newColumnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newColumnCount, newColumnCount);

        if (newRowCount <= rowCount && newColumnCount <= columnCount) {
            return copyRegion(0, newRowCount, 0, newColumnCount);
        }

        if (newRowCount == 0) {
            return wrapResult(new float[0][newColumnCount], newColumnCount);
        }

        if (newColumnCount == 0) {
            return wrapResult(new float[newRowCount][0], 0);
        }

        // Compare raw IEEE-754 bits so -0.0f (which compares == 0.0f) is still written into newly allocated +0.0f cells.
        final boolean fillDefaultValue = Float.floatToRawIntBits(defaultValue) != 0;
        final float[][] b = new float[newRowCount][];
        final int existingRows = columnCount == 0 ? 0 : Math.min(rowCount, newRowCount);

        if (fillDefaultValue && columnCount < newColumnCount) {
            for (int i = 0; i < existingRows; i++) {
                final float[] row = java.util.Arrays.copyOf(a[i], newColumnCount);
                java.util.Arrays.fill(row, columnCount, newColumnCount, defaultValue);
                b[i] = row;
            }
        } else {
            for (int i = 0; i < existingRows; i++) {
                b[i] = java.util.Arrays.copyOf(a[i], newColumnCount);
            }
        }

        if (fillDefaultValue) {
            if (existingRows < newRowCount) {
                final float[] template = new float[newColumnCount];
                java.util.Arrays.fill(template, defaultValue);
                b[existingRows] = template;

                for (int i = existingRows + 1; i < newRowCount; i++) {
                    b[i] = template.clone();
                }
            }
        } else {
            for (int i = existingRows; i < newRowCount; i++) {
                b[i] = new float[newColumnCount];
            }
        }

        return wrapResult(b, newColumnCount);
    }

    /**
     * Returns a new matrix formed by adding {@code 0.0f}-filled padding around every edge of this matrix.
     * The original content is preserved in its entirety at the interior of the result.
     *
     * <p>The result dimensions are:</p>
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
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}});
     *
     * // Uniform border of 1 cell on every side
     * FloatMatrix bordered = matrix.pad(1, 1, 1, 1);
     * // Result: [[0.0, 0.0, 0.0, 0.0],
     * //          [0.0, 1.0, 2.0, 0.0],
     * //          [0.0, 0.0, 0.0, 0.0]]
     * bordered.rowCount();            // returns 3
     * bordered.columnCount();         // returns 4
     * bordered.get(1, 1);             // returns 1.0f (original content preserved)
     * bordered.get(0, 0);             // returns 0.0f (new padding cell)
     *
     * matrix.pad(0, 0, 0, 0).equals(matrix); // returns true (no padding -> copy)
     * matrix.pad(-1, 0, 0, 0);               // throws IllegalArgumentException (negative padding)
     * }</pre>
     *
     * @param padTop number of rows to add above; must be {@code >= 0}
     * @param padBottom number of rows to add below; must be {@code >= 0}
     * @param padLeft number of columns to add to the left; must be {@code >= 0}
     * @param padRight number of columns to add to the right; must be {@code >= 0}
     * @return a new {@code FloatMatrix} with dimensions {@code (padTop+rowCount+padBottom) × (padLeft+columnCount+padRight)}
     * @throws IllegalArgumentException if any padding parameter is negative or if a resulting
     *         dimension would overflow {@code Integer.MAX_VALUE}
     * @see #pad(int, int, int, int, float)
     * @see #resize(int, int)
     */
    @Override
    public FloatMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight) throws IllegalArgumentException {
        return pad(padTop, padBottom, padLeft, padRight, 0);
    }

    /**
     * Returns a new matrix formed by adding {@code defaultValue}-filled padding around every edge
     * of this matrix. The original content is preserved in its entirety at the interior of the result.
     *
     * <p>The result dimensions are:</p>
     * <ul>
     *   <li>Rows: {@code padTop + this.rowCount + padBottom}</li>
     *   <li>Columns: {@code padLeft + this.columnCount + padRight}</li>
     * </ul>
     *
     * <p><b>Unlike {@link #resize(int, int, float)}, this method never truncates existing content.</b>
     * All elements of the original matrix appear unchanged in the result.</p>
     *
     * <p><b>Typical uses:</b> zero-padding before convolution, adding sentinel borders, or creating
     * asymmetric margins (e.g. more padding on one side than another).</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}});
     *
     * // Asymmetric padding: 2 columns on the left, 1 on the right
     * FloatMatrix padded = matrix.pad(1, 1, 2, 1, 9.0f);
     * // Result: [[9.0, 9.0, 9.0, 9.0, 9.0],
     * //          [9.0, 9.0, 1.0, 2.0, 9.0],
     * //          [9.0, 9.0, 9.0, 9.0, 9.0]]
     *
     * // Uniform border of 1 cell on every side
     * FloatMatrix bordered = matrix.pad(1, 1, 1, 1, 0.0f);
     * // Result: [[0.0, 0.0, 0.0, 0.0],
     * //          [0.0, 1.0, 2.0, 0.0],
     * //          [0.0, 0.0, 0.0, 0.0]]
     *
     * padded.get(1, 2);                               // returns 1.0f (original content preserved)
     * padded.get(0, 0);                               // returns 9.0f (padding uses defaultValue)
     * matrix.pad(1, 0, 0, 0, Float.NaN).get(0, 0); // returns NaN (verify with Float.isNaN)
     * matrix.pad(0, -1, 0, 0, 9.0f);               // throws IllegalArgumentException (negative padding)
     * }</pre>
     *
     * @param padTop number of rows to add above; must be {@code >= 0}
     * @param padBottom number of rows to add below; must be {@code >= 0}
     * @param padLeft number of columns to add to the left; must be {@code >= 0}
     * @param padRight number of columns to add to the right; must be {@code >= 0}
     * @param defaultValue the float value used to fill all newly added cells (may be {@code NaN},
     *                     {@code +/-Infinity}, or {@code -0.0f})
     * @return a new {@code FloatMatrix} with dimensions {@code (padTop+rowCount+padBottom) × (padLeft+columnCount+padRight)}
     * @throws IllegalArgumentException if any padding parameter is negative or if a resulting
     *         dimension would overflow {@code Integer.MAX_VALUE}
     * @see #pad(int, int, int, int)
     * @see #resize(int, int, float)
     */
    public FloatMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight, final float defaultValue)
            throws IllegalArgumentException {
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

        if (newRowCount == 0 || newColumnCount == 0) {
            return wrapResult(new float[newRowCount][newColumnCount], newColumnCount);
        }

        // Compare raw IEEE-754 bits so -0.0f (which compares == 0.0f) is still written into newly allocated +0.0f cells.
        final boolean fillDefaultValue = Float.floatToRawIntBits(defaultValue) != 0;

        if (!fillDefaultValue) {
            final float[][] b = new float[newRowCount][newColumnCount];

            if (columnCount > 0) {
                for (int i = 0; i < rowCount; i++) {
                    System.arraycopy(a[i], 0, b[padTop + i], padLeft, columnCount);
                }
            }

            return wrapResult(b, newColumnCount);
        }

        final float[][] b = new float[newRowCount][];

        if (columnCount == 0 || rowCount == 0) {
            // Every cell in the padded matrix receives defaultValue; fill one template row and clone it.
            final float[] template = new float[newColumnCount];
            java.util.Arrays.fill(template, defaultValue);
            b[0] = template;

            for (int i = 1; i < newRowCount; i++) {
                b[i] = template.clone();
            }

            return wrapResult(b, newColumnCount);
        }

        float[] filledRowTemplate = null;
        boolean templateUsed = false;

        if (padTop + padBottom > 0) {
            filledRowTemplate = new float[newColumnCount];
            java.util.Arrays.fill(filledRowTemplate, defaultValue);
        }

        if (padTop > 0) {
            b[0] = filledRowTemplate;
            templateUsed = true;

            for (int i = 1; i < padTop; i++) {
                b[i] = filledRowTemplate.clone();
            }
        }

        final int middleEnd = padTop + rowCount;
        final int rightStart = padLeft + columnCount;

        for (int i = 0; i < rowCount; i++) {
            final float[] dstRow = new float[newColumnCount];
            System.arraycopy(a[i], 0, dstRow, padLeft, columnCount);

            if (padLeft > 0) {
                java.util.Arrays.fill(dstRow, 0, padLeft, defaultValue);
            }

            if (padRight > 0) {
                java.util.Arrays.fill(dstRow, rightStart, newColumnCount, defaultValue);
            }

            b[padTop + i] = dstRow;
        }

        if (padBottom > 0) {
            int i = middleEnd;

            if (!templateUsed) {
                b[i++] = filledRowTemplate;
            }

            for (; i < newRowCount; i++) {
                b[i] = filledRowTemplate.clone();
            }
        }

        return wrapResult(b, newColumnCount);
    }

    /**
     * Reverses the order of elements in each row in-place (horizontal flip).
     * This modifies the current matrix; each row is reversed left-to-right.
     *
     * <p>This is an in-place operation that modifies the current matrix.
     * For a non-destructive version that returns a new matrix, use {@link #flipHorizontally()}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}});
     * matrix.flipHorizontallyInPlace();   // row becomes [3.0f, 2.0f, 1.0f]
     * matrix.get(0, 0);                   // returns 3.0f
     * matrix.get(0, 2);                   // returns 1.0f
     *
     * FloatMatrix single = FloatMatrix.wrap(new float[][] {{5.0f}});
     * single.flipHorizontallyInPlace();
     * single.get(0, 0);                              // returns 5.0f (single column, unchanged)
     * FloatMatrix.empty().flipHorizontallyInPlace(); // no-op on empty matrix (no exception)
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

        for (final float[] row : a) {
            N.reverse(row);
        }
    }

    /**
     * Reverses the order of rows in-place (vertical flip).
     * This modifies the current matrix; the order of rows is reversed top-to-bottom
     * while the order of elements within each row remains unchanged.
     *
     * <p>This is an in-place operation that modifies the current matrix.
     * Row references are swapped rather than copying row contents, so existing row views
     * (obtained via {@link #rowView(int)}) retain their elements and refer to the reflected row positions afterward.
     * For a non-destructive version that returns a new matrix, use {@link #flipVertically()}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f}, {2.0f}, {3.0f}});
     * matrix.flipVerticallyInPlace();   // rows reversed: [[3.0f], [2.0f], [1.0f]]
     * matrix.get(0, 0);                 // returns 3.0f
     * matrix.get(2, 0);                 // returns 1.0f
     *
     * FloatMatrix single = FloatMatrix.wrap(new float[][] {{5.0f}});
     * single.flipVerticallyInPlace();
     * single.get(0, 0);                            // returns 5.0f (single row, unchanged)
     * FloatMatrix.empty().flipVerticallyInPlace(); // no-op on empty matrix (no exception)
     * }</pre>
     *
     * @see #flipVertically()
     * @see #flipHorizontallyInPlace()
     */
    @Override
    public void flipVerticallyInPlace() {
        for (int l = 0, h = rowCount - 1; l < h; l++, h--) {
            final float[] tmp = a[l];
            a[l] = a[h];
            a[h] = tmp;
        }
    }

    /**
     * Returns a new matrix that is a horizontal flip of this matrix (columns in reversed order).
     * Each row is reversed left-to-right (the leftmost element becomes rightmost).
     * The original matrix is not modified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}, {4.0f, 5.0f, 6.0f}});
     * FloatMatrix flipped = matrix.flipHorizontally();  // [[3.0f, 2.0f, 1.0f], [6.0f, 5.0f, 4.0f]]
     * flipped.get(0, 0);                                // returns 3.0f
     * flipped.get(1, 2);                                // returns 4.0f
     * matrix.get(0, 0);                                 // returns 1.0f (original unchanged)
     * FloatMatrix.empty().flipHorizontally().isEmpty(); // returns true
     * }</pre>
     *
     * @return a new {@code FloatMatrix} with each row reversed
     * @see #flipHorizontallyInPlace()
     * @see #flipVertically()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public FloatMatrix flipHorizontally() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        if (columnCount < 2) {
            return copy();
        }

        final float[][] c = new float[rowCount][columnCount];
        final int lastCol = columnCount - 1;

        for (int i = 0; i < rowCount; i++) {
            final float[] srcRow = a[i];
            final float[] dstRow = c[i];

            for (int j = 0; j < columnCount; j++) {
                dstRow[j] = srcRow[lastCol - j];
            }
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Returns a new matrix that is a vertical flip of this matrix (rows in reversed order).
     * The topmost row becomes bottommost.
     * The original matrix is not modified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}, {5.0f, 6.0f}});
     * FloatMatrix flipped = matrix.flipVertically();  // [[5.0f, 6.0f], [3.0f, 4.0f], [1.0f, 2.0f]]
     * flipped.get(0, 0);                              // returns 5.0f
     * flipped.get(2, 1);                              // returns 2.0f
     * matrix.get(0, 0);                               // returns 1.0f (original unchanged)
     * FloatMatrix.empty().flipVertically().isEmpty(); // returns true
     * }</pre>
     *
     * @return a new {@code FloatMatrix} with rows reversed
     * @see #flipVerticallyInPlace()
     * @see #flipHorizontally()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public FloatMatrix flipVertically() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        final float[][] c = new float[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            c[i] = a[rowCount - i - 1].clone();
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Returns a new matrix that is this matrix rotated 90 degrees clockwise.
     * The resulting matrix has dimensions swapped (rows become columns), with the first
     * row of the result being the first column of the original read from bottom to top.
     * The original matrix is not modified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * FloatMatrix rotated = matrix.rotate90();   // {{3.0, 1.0}, {4.0, 2.0}}
     * rotated.get(0, 0);                         // returns 3.0f
     * rotated.get(1, 1);                         // returns 2.0f
     *
     * // Non-square: 2x3 rotates to 3x2
     * FloatMatrix wide = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}, {4.0f, 5.0f, 6.0f}});
     * wide.rotate90().rowCount();               // returns 3
     * wide.rotate90().get(0, 0);                // returns 4.0f
     * FloatMatrix.empty().rotate90().isEmpty(); // returns true
     * }</pre>
     *
     * @return a new matrix rotated 90 degrees clockwise (dimensions {@code columnCount × rowCount});
     *         an {@code N x 0} matrix becomes {@code 0 x N} (retaining {@code N} as its logical column count),
     *         a {@code 0 x N} matrix becomes {@code N x 0}, and a {@code 0 x 0} matrix returns {@link #empty()}
     * @see #rotate180()
     * @see #rotate270()
     * @see #transpose()
     */
    @Override
    public FloatMatrix rotate90() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        final float[][] c = new float[columnCount][rowCount];

        if (isEmpty()) {
            return wrapResult(c, rowCount);
        }

        final int lastRow = rowCount - 1;

        if (shouldTileTranspose(rowCount, columnCount)) {
            // Put whichever matrix has more rows on the outer tile loop so its row headers are swept once,
            // while keeping destination row i outer and sequential writes into dstRow innermost inside each tile.
            if (rowCount <= columnCount) {
                for (int bi = 0; bi < columnCount;) {
                    final int iEnd = columnCount - bi > TRANSPOSE_TILE_SIZE ? bi + TRANSPOSE_TILE_SIZE : columnCount;

                    for (int bj = 0; bj < rowCount;) {
                        final int jEnd = rowCount - bj > TRANSPOSE_TILE_SIZE ? bj + TRANSPOSE_TILE_SIZE : rowCount;

                        for (int i = bi; i < iEnd; i++) {
                            final float[] dstRow = c[i];

                            for (int j = bj; j < jEnd; j++) {
                                dstRow[j] = a[lastRow - j][i];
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
                            final float[] dstRow = c[i];

                            for (int j = bj; j < jEnd; j++) {
                                dstRow[j] = a[lastRow - j][i];
                            }
                        }

                        bi = iEnd;
                    }

                    bj = jEnd;
                }
            }
        } else if (rowCount <= columnCount) {
            // Untiled: keep the longer axis inner to avoid high per-iteration outer-loop overhead on 2 x N and N x 2 shapes.
            for (int j = 0; j < rowCount; j++) {
                final float[] srcRow = a[lastRow - j];

                for (int i = 0; i < columnCount; i++) {
                    c[i][j] = srcRow[i];
                }
            }
        } else {
            for (int i = 0; i < columnCount; i++) {
                final float[] dstRow = c[i];

                for (int j = 0; j < rowCount; j++) {
                    dstRow[j] = a[lastRow - j][i];
                }
            }
        }

        return wrapResult(c, rowCount);
    }

    /**
     * Returns a new matrix that is this matrix rotated 180 degrees.
     * This is equivalent to flipping both horizontally and vertically, reversing the
     * order of all elements. The resulting matrix has the same dimensions as the original.
     * The original matrix is not modified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * FloatMatrix rotated = matrix.rotate180();   // {{4.0, 3.0}, {2.0, 1.0}}
     * rotated.get(0, 0);                          // returns 4.0f
     * rotated.get(1, 1);                          // returns 1.0f
     *
     * FloatMatrix wide = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}});
     * wide.rotate180().get(0, 0);                // returns 3.0f
     * FloatMatrix.empty().rotate180().isEmpty(); // returns true
     * }</pre>
     *
     * @return a new matrix that is this matrix rotated 180 degrees
     * @see #rotate90()
     * @see #rotate270()
     */
    @Override
    public FloatMatrix rotate180() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        if (columnCount < 2) {
            return flipVertically();
        }

        final float[][] c = new float[rowCount][columnCount];
        final int lastCol = columnCount - 1;

        for (int i = 0; i < rowCount; i++) {
            final float[] srcRow = a[rowCount - i - 1];
            final float[] dstRow = c[i];

            for (int j = 0; j < columnCount; j++) {
                dstRow[j] = srcRow[lastCol - j];
            }
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Returns a new matrix that is this matrix rotated 270 degrees clockwise.
     * This is equivalent to rotating 90 degrees counter-clockwise.
     * The resulting matrix has dimensions swapped (rows become columns), with the first
     * row of the result being the last column of the original read from top to bottom.
     * The original matrix is not modified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * FloatMatrix rotated = matrix.rotate270();   // {{2.0, 4.0}, {1.0, 3.0}}
     * rotated.get(0, 0);                          // returns 2.0f
     * rotated.get(1, 1);                          // returns 3.0f
     *
     * // Non-square: 2x3 rotates to 3x2
     * FloatMatrix wide = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}, {4.0f, 5.0f, 6.0f}});
     * wide.rotate270().rowCount();               // returns 3
     * wide.rotate270().get(0, 0);                // returns 3.0f
     * FloatMatrix.empty().rotate270().isEmpty(); // returns true
     * }</pre>
     *
     * @return a new matrix rotated 270 degrees clockwise (dimensions {@code columnCount × rowCount});
     *         an {@code N x 0} matrix becomes {@code 0 x N} (retaining {@code N} as its logical column count),
     *         a {@code 0 x N} matrix becomes {@code N x 0}, and a {@code 0 x 0} matrix returns {@link #empty()}
     * @see #rotate90()
     * @see #rotate180()
     * @see #transpose()
     */
    @Override
    public FloatMatrix rotate270() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        final float[][] c = new float[columnCount][rowCount];

        if (isEmpty()) {
            return wrapResult(c, rowCount);
        }

        final int lastCol = columnCount - 1;

        if (shouldTileTranspose(rowCount, columnCount)) {
            // Put whichever matrix has more rows on the outer tile loop so its row headers are swept once,
            // while keeping destination row i outer and sequential writes into dstRow innermost inside each tile.
            if (rowCount <= columnCount) {
                for (int bi = 0; bi < columnCount;) {
                    final int iEnd = columnCount - bi > TRANSPOSE_TILE_SIZE ? bi + TRANSPOSE_TILE_SIZE : columnCount;

                    for (int bj = 0; bj < rowCount;) {
                        final int jEnd = rowCount - bj > TRANSPOSE_TILE_SIZE ? bj + TRANSPOSE_TILE_SIZE : rowCount;

                        for (int i = bi; i < iEnd; i++) {
                            final float[] dstRow = c[i];
                            final int srcCol = lastCol - i;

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
                            final float[] dstRow = c[i];
                            final int srcCol = lastCol - i;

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
            // Untiled: keep the longer axis inner to avoid high per-iteration outer-loop overhead on 2 x N and N x 2 shapes.
            for (int j = 0; j < rowCount; j++) {
                final float[] srcRow = a[j];

                for (int i = 0; i < columnCount; i++) {
                    c[i][j] = srcRow[lastCol - i];
                }
            }
        } else {
            for (int i = 0; i < columnCount; i++) {
                final float[] dstRow = c[i];
                final int srcCol = lastCol - i;

                for (int j = 0; j < rowCount; j++) {
                    dstRow[j] = a[j][srcCol];
                }
            }
        }

        return wrapResult(c, rowCount);
    }

    /**
     * Returns a new matrix that is the transpose of this matrix.
     * The element at position {@code (i, j)} in this matrix appears at position {@code (j, i)}
     * in the result. The resulting matrix has dimensions swapped: {@code columnCount x rowCount}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * // Original:      Transposed:
     * // 1.0f 2.0f 3.0f  1.0f 4.0f
     * // 4.0f 5.0f 6.0f  2.0f 5.0f
     * //                 3.0f 6.0f
     *
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}, {4.0f, 5.0f, 6.0f}});
     * FloatMatrix transposed = matrix.transpose(); // 2×3 becomes 3×2
     * transposed.rowCount();                       // returns 3
     * transposed.columnCount();                    // returns 2
     * transposed.get(0, 1);                        // returns 4.0f (was at (1,0))
     * transposed.get(2, 0);                        // returns 3.0f (was at (0,2))
     * FloatMatrix.empty().transpose().isEmpty();   // returns true
     * }</pre>
     *
     * @return a new {@code FloatMatrix} that is the transpose of this matrix with dimensions
     *         {@code columnCount × rowCount}, including exact degenerate shapes
     */
    @Override
    public FloatMatrix transpose() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        final float[][] c = new float[columnCount][rowCount];

        if (isEmpty()) {
            return wrapResult(c, rowCount);
        }

        if (shouldTileTranspose(rowCount, columnCount)) {
            // Put whichever matrix has more rows on the outer tile loop so its row headers are swept once,
            // while keeping destination row i outer and sequential writes into dstRow innermost inside each tile.
            if (rowCount <= columnCount) {
                for (int bi = 0; bi < columnCount;) {
                    final int iEnd = columnCount - bi > TRANSPOSE_TILE_SIZE ? bi + TRANSPOSE_TILE_SIZE : columnCount;

                    for (int bj = 0; bj < rowCount;) {
                        final int jEnd = rowCount - bj > TRANSPOSE_TILE_SIZE ? bj + TRANSPOSE_TILE_SIZE : rowCount;

                        for (int i = bi; i < iEnd; i++) {
                            final float[] dstRow = c[i];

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
                            final float[] dstRow = c[i];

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
            // Untiled: keep the longer axis inner to avoid high per-iteration outer-loop overhead on 2 x N and N x 2 shapes.
            for (int j = 0; j < rowCount; j++) {
                final float[] srcRow = a[j];

                for (int i = 0; i < columnCount; i++) {
                    c[i][j] = srcRow[i];
                }
            }
        } else {
            for (int i = 0; i < columnCount; i++) {
                final float[] dstRow = c[i];

                for (int j = 0; j < rowCount; j++) {
                    dstRow[j] = a[j][i];
                }
            }
        }

        return wrapResult(c, rowCount);
    }

    /**
     * Reshapes this matrix to the specified dimensions and pads any extra trailing cells.
     * Elements are taken in row-major order from this matrix and placed into the new shape.
     * The new shape must have at least as many total cells as the original
     * ({@code (long) newRowCount * newColumnCount >= elementCount()}).
     * Any extra trailing cells in the new shape are filled with {@code 0.0f}.
     * The original matrix is not modified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}, {4.0f, 5.0f, 6.0f}});
     * FloatMatrix reshaped = matrix.reshapeAndPad(3, 2);   // [[1.0f, 2.0f], [3.0f, 4.0f], [5.0f, 6.0f]]
     * reshaped.get(1, 0);                            // returns 3.0f
     * reshaped.get(2, 1);                            // returns 6.0f
     *
     * FloatMatrix extended = matrix.reshapeAndPad(2, 4);   // [[1,2,3,4], [5,6,0,0]] (extra cells are 0.0f)
     * extended.get(1, 2);                            // returns 0.0f
     * matrix.reshapeAndPad(2, 2);                          // throws IllegalArgumentException (shape too small for 6 elements)
     * matrix.reshapeAndPad(-1, 6);                         // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the number of rows in the reshaped matrix; must be {@code >= 0}
     * @param newColumnCount the number of columns in the reshaped matrix; must be {@code >= 0}
     * @return a new {@code FloatMatrix} with the specified dimensions
     * @throws IllegalArgumentException if a dimension is negative or the total cell count
     *         {@code (long) newRowCount * newColumnCount} is too small to hold every existing element
     */
    @Override
    public FloatMatrix reshapeAndPad(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        N.checkArgument(newRowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newRowCount, newRowCount);
        N.checkArgument(newColumnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newColumnCount, newColumnCount);
        N.checkArgument((long) newRowCount * newColumnCount >= elementCount, "New shape [{}x{}={}] is too small to hold all {} elements", newRowCount,
                newColumnCount, (long) newRowCount * newColumnCount, elementCount);

        if (newRowCount == rowCount && newColumnCount == columnCount) {
            return copy();
        }

        if (newRowCount == 0 && newColumnCount == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        if (newRowCount == 0 || newColumnCount == 0 || isEmpty()) {
            return wrapResult(new float[newRowCount][newColumnCount], newColumnCount);
        }

        if (newColumnCount == columnCount) {
            final float[][] c = new float[newRowCount][];

            for (int i = 0; i < rowCount; i++) {
                c[i] = a[i].clone();
            }

            for (int i = rowCount; i < newRowCount; i++) {
                c[i] = new float[columnCount];
            }

            return wrapResult(c, newColumnCount);
        }

        final float[][] c = new float[newRowCount][newColumnCount];
        final int rowLen = (int) N.min(newRowCount, ceilDiv(elementCount, newColumnCount));

        if (rowCount == 1) {
            final float[] srcRow = a[0];

            for (int i = 0; i < rowLen; i++) {
                final float[] dstRow = c[i];
                System.arraycopy(srcRow, i * newColumnCount, dstRow, 0, (int) N.min(newColumnCount, elementCount - (long) i * newColumnCount));
            }
        } else {
            // Both sides advance in row-major order, so the relayout is a sequence of
            // contiguous-run copies tracked by a (srcRowIndex, srcColumn) cursor.
            int srcRowIndex = 0;
            int srcColumn = 0;
            float[] srcRow = a[0];

            for (int i = 0; i < rowLen; i++) {
                final int rowLength = (int) N.min(newColumnCount, elementCount - (long) i * newColumnCount);
                final float[] dstRow = c[i];
                int copied = 0;

                while (copied < rowLength) {
                    final int chunk = N.min(columnCount - srcColumn, rowLength - copied);
                    System.arraycopy(srcRow, srcColumn, dstRow, copied, chunk);
                    copied += chunk;
                    srcColumn += chunk;

                    if (srcColumn == columnCount) {
                        srcColumn = 0;
                        srcRowIndex++;

                        if (srcRowIndex < rowCount) {
                            srcRow = a[srcRowIndex];
                        }
                    }
                }
            }
        }

        return wrapResult(c, newColumnCount);
    }

    /**
     * Repeats elements in both row and column directions.
     * Each element is repeated to form a block of size {@code rowRepeats × columnRepeats}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}});
     * FloatMatrix repeated = matrix.repeatElements(2, 3);
     * // Result: [[1.0, 1.0, 1.0, 2.0, 2.0, 2.0],
     * //          [1.0, 1.0, 1.0, 2.0, 2.0, 2.0]]
     * repeated.rowCount();               // returns 2
     * repeated.columnCount();            // returns 6
     * repeated.get(1, 3);                // returns 2.0f
     *
     * matrix.repeatElements(1, 1).equals(matrix); // returns true (no change)
     * matrix.repeatElements(0, 2);                // throws IllegalArgumentException (repeats must be positive)
     * }</pre>
     *
     * @param rowRepeats number of times to repeat each element in row direction; must be {@code > 0}
     * @param columnRepeats number of times to repeat each element in column direction; must be {@code > 0}
     * @return a new {@code FloatMatrix} with dimensions {@code (rowCount * rowRepeats) × (columnCount * columnRepeats)}
     * @throws IllegalArgumentException if {@code rowRepeats} or {@code columnRepeats} is not positive,
     *         or if either resulting dimension would overflow {@code Integer.MAX_VALUE}
     * @see #repeatMatrix(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repelem.html">MATLAB repelem function</a>
     */
    @Override
    public FloatMatrix repeatElements(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
        N.checkArgument(rowRepeats > 0 && columnRepeats > 0, MSG_REPEATS_NOT_POSITIVE, rowRepeats, columnRepeats);

        // Check for overflow before allocation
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

        if (newRowCount == 0 && newColumnCount == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        if (isEmpty()) {
            return wrapResult(new float[newRowCount][newColumnCount], newColumnCount);
        }

        final float[][] c = new float[newRowCount][];

        for (int i = 0; i < rowCount; i++) {
            final float[] sourceRow = a[i];
            final int baseRow = i * rowRepeats;
            final float[] firstRepeatedRow;

            if (columnRepeats == 1) {
                firstRepeatedRow = sourceRow.clone();
            } else {
                firstRepeatedRow = new float[newColumnCount];

                if (columnRepeats <= 8) {
                    // Inline fill for small repeat counts avoids per-element Arrays.fill call overhead.
                    for (int j = 0, offset = 0; j < columnCount; j++) {
                        final float value = sourceRow[j];

                        for (int r = 0; r < columnRepeats; r++) {
                            firstRepeatedRow[offset++] = value;
                        }
                    }
                } else {
                    for (int j = 0, offset = 0; j < columnCount; j++, offset += columnRepeats) {
                        java.util.Arrays.fill(firstRepeatedRow, offset, offset + columnRepeats, sourceRow[j]);
                    }
                }
            }

            c[baseRow] = firstRepeatedRow;

            for (int k = 1; k < rowRepeats; k++) {
                c[baseRow + k] = firstRepeatedRow.clone();
            }
        }

        return wrapResult(c, newColumnCount);
    }

    /**
     * Repeats the entire matrix in a repeated pattern.
     * The matrix is repeated as a whole {@code rowRepeats} times vertically and {@code columnRepeats} times horizontally.
     * Zero dimensions are preserved: a {@code 0 x N} matrix remains rowless, and an {@code N x 0}
     * matrix produces {@code N * rowRepeats} empty rows. No cells are copied for either shape.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * FloatMatrix repeated = matrix.repeatMatrix(2, 3);
     * // Result: [[1.0, 2.0, 1.0, 2.0, 1.0, 2.0],
     * //          [3.0, 4.0, 3.0, 4.0, 3.0, 4.0],
     * //          [1.0, 2.0, 1.0, 2.0, 1.0, 2.0],
     * //          [3.0, 4.0, 3.0, 4.0, 3.0, 4.0]]
     * repeated.rowCount();               // returns 4
     * repeated.columnCount();            // returns 6
     * repeated.get(2, 3);                // returns 2.0f (repeated copy)
     *
     * matrix.repeatMatrix(1, 1).equals(matrix); // returns true (single repeat)
     * matrix.repeatMatrix(2, 0);                // throws IllegalArgumentException (repeats must be positive)
     * }</pre>
     *
     * @param rowRepeats number of times to repeat the matrix vertically; must be {@code > 0}
     * @param columnRepeats number of times to repeat the matrix horizontally; must be {@code > 0}
     * @return a new {@code FloatMatrix} with dimensions {@code (rowCount * rowRepeats) × (columnCount * columnRepeats)}
     * @throws IllegalArgumentException if {@code rowRepeats} or {@code columnRepeats} is not positive,
     *         or if either resulting dimension would overflow {@code Integer.MAX_VALUE}
     * @see #repeatElements(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repmat.html">MATLAB repmat function</a>
     */
    @Override
    public FloatMatrix repeatMatrix(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
        N.checkArgument(rowRepeats > 0 && columnRepeats > 0, MSG_REPEATS_NOT_POSITIVE, rowRepeats, columnRepeats);

        // Check for overflow before allocation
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

        if (newRowCount == 0 && newColumnCount == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        if (isEmpty()) {
            return wrapResult(new float[newRowCount][newColumnCount], newColumnCount);
        }

        final float[][] c = new float[newRowCount][];

        // Tile each source row once and immediately clone all vertical repeats while it stays hot in L1/L2 cache.
        for (int j = 0; j < rowCount; j++) {
            final float[] tiledRow;

            if (columnRepeats == 1) {
                tiledRow = a[j].clone();
            } else {
                tiledRow = new float[newColumnCount];
                tileRow(a[j], tiledRow, columnCount, columnRepeats);
            }

            c[j] = tiledRow;

            for (int i = 1; i < rowRepeats; i++) {
                c[i * rowCount + j] = tiledRow.clone();
            }
        }

        return wrapResult(c, newColumnCount);
    }

    /**
     * Returns a new {@link FloatList} containing all elements of this matrix in row-major order.
     * The returned list owns its data; modifications to it do not affect this matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * FloatList list = matrix.flatten();   // FloatList [1.0f, 2.0f, 3.0f, 4.0f]
     * list.size();                         // returns 4
     * list.get(2);                         // returns 3.0f
     *
     * FloatMatrix.empty().flatten().size();                    // returns 0
     * FloatMatrix.wrap(new float[][] {{5.0f}}).flatten().get(0); // returns 5.0f
     * }</pre>
     *
     * @return a new {@link FloatList} of all elements in row-major order
     * @throws IllegalStateException if {@code (long) rowCount * columnCount > Integer.MAX_VALUE}
     * @see #rowMajorStream()
     */
    @Override
    public FloatList flatten() throws IllegalStateException {
        if (isEmpty()) {
            return new FloatList(0);
        }

        if (rowCount == 1) {
            return FloatList.of(a[0].clone());
        }

        // Check for overflow before allocation
        if (elementCount > Integer.MAX_VALUE) {
            throw new IllegalStateException("Matrix too large to flatten: " + rowCount + " x " + columnCount);
        }

        final float[] flattenedArray = new float[(int) elementCount];

        for (int i = 0; i < rowCount; i++) {
            System.arraycopy(a[i], 0, flattenedArray, i * columnCount, columnCount);
        }

        return FloatList.of(flattenedArray);
    }

    /**
     * Flattens all elements of this matrix into a single one-dimensional array, applies the given
     * operation to that flattened array, and then copies the (possibly modified) elements back
     * into the matrix in row-major order.
     *
     * <p>This enables operations that need all matrix elements together (e.g., sorting across the
     * entire matrix). When sorting with {@link java.util.Arrays#sort(float[])},
     * note that {@code NaN} is ordered greater than all other values (including {@code +Infinity})
     * and {@code -0.0f} is ordered less than {@code +0.0f}.</p>
     *
     * <p>The action receives a temporary array. Its mutations are copied back only if the action
     * returns normally; if the action throws, those mutations are discarded. An action is not invoked
     * when this matrix has zero rows, while an {@code n x 0} matrix with {@code n > 0} invokes it once
     * with an empty array. Write-back proceeds in row-major order.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{5.0f, 3.0f}, {4.0f, 1.0f}});
     * matrix.mutateViaFlatArray(arr -> java.util.Arrays.sort(arr)); // sort temporary array, then copy back row-major
     * matrix.get(0, 0);                                          // returns 1.0f
     * matrix.get(1, 1);                                          // returns 5.0f
     *
     * FloatMatrix counts = FloatMatrix.wrap(new float[][] {{0.0f, 0.0f}});
     * counts.mutateViaFlatArray(arr -> { for (int k = 0; k < arr.length; k++) arr[k] = k; });
     * counts.get(0, 1);                                                       // returns 1.0f
     * FloatMatrix.empty().mutateViaFlatArray(arr -> java.util.Arrays.sort(arr)); // zero rows: action is not invoked
     * }</pre>
     *
     * @param <E> the type of exception that the action may throw
     * @param action the operation to apply to the temporary flattened array
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws IllegalStateException if {@code elementCount()} exceeds {@link Integer#MAX_VALUE} and therefore
     *         cannot be represented by one Java array
     * @throws E if {@code action} throws while processing the temporary flattened array
     * @see Arrays#mutateViaFlatArray(float[][], Throwables.Consumer)
     */
    @Override
    public <E extends Exception> void mutateViaFlatArray(final Throwables.Consumer<? super float[], E> action)
            throws IllegalArgumentException, IllegalStateException, E {
        N.checkArgNotNull(action, cs.action);

        if (rowCount == 0) {
            return;
        }

        if (elementCount > Integer.MAX_VALUE) {
            throw new IllegalStateException("Matrix too large to flatten: " + rowCount + " x " + columnCount);
        }

        if (columnCount == 0) {
            action.accept(new float[0]);
            return;
        }

        final float[] flat = new float[(int) elementCount];

        for (int i = 0, offset = 0; i < rowCount; i++, offset += columnCount) {
            System.arraycopy(a[i], 0, flat, offset, columnCount);
        }

        action.accept(flat);

        for (int i = 0, offset = 0; i < rowCount; i++, offset += columnCount) {
            System.arraycopy(flat, offset, a[i], 0, columnCount);
        }
    }

    /**
     * Stacks this matrix vertically with another matrix (vertical concatenation).
     * The matrices must have the same number of columns. The result has rows from this matrix
     * on top and rows from the other matrix below.
     *
     * <p>This operation is also known as vertical concatenation or rbind (bind by rows).
     * Creates a new matrix; the original matrices are not modified.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix a = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * FloatMatrix b = FloatMatrix.wrap(new float[][] {{5.0f, 6.0f}, {7.0f, 8.0f}});
     * FloatMatrix stacked = a.stackVertically(b);
     * // Result: [[1.0, 2.0], [3.0, 4.0], [5.0, 6.0], [7.0, 8.0]]
     * stacked.rowCount();                // returns 4
     * stacked.get(2, 0);                 // returns 5.0f
     *
     * FloatMatrix c = FloatMatrix.wrap(new float[][] {{9.0f, 8.0f, 7.0f}});
     * a.stackVertically(c);                  // throws IllegalArgumentException (column count mismatch: 2 vs 3)
     * a.stackVertically((FloatMatrix) null); // throws IllegalArgumentException (null other)
     * }</pre>
     *
     * @param other the matrix to stack below this matrix (must have the same column count)
     * @return a new FloatMatrix with dimensions (this.rowCount + other.rowCount) x this.columnCount
     * @throws IllegalArgumentException if {@code other} is {@code null}, if {@code this.columnCount != other.columnCount},
     *         or if the merged row count would exceed {@code Integer.MAX_VALUE}
     * @see #stackHorizontally(FloatMatrix)
     */
    @Override
    public FloatMatrix stackVertically(final FloatMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(columnCount == other.columnCount, MSG_VSTACK_COLUMN_MISMATCH, columnCount, other.columnCount);
        final long mergedRowCount = (long) rowCount + other.rowCount;
        N.checkArgument(mergedRowCount <= Integer.MAX_VALUE, "Merged row count overflow: {} + {} = {}", rowCount, other.rowCount, mergedRowCount);

        if (mergedRowCount == 0 && columnCount == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        final float[][] c = new float[(int) mergedRowCount][];
        int j = 0;

        for (int i = 0; i < rowCount; i++) {
            c[j++] = a[i].clone();
        }

        for (int i = 0; i < other.rowCount; i++) {
            c[j++] = other.a[i].clone();
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Stacks this matrix horizontally with another matrix (horizontal concatenation).
     * The matrices must have the same number of rows. The result has columns from this matrix
     * on the left and columns from the other matrix on the right.
     *
     * <p>This operation is also known as horizontal concatenation or cbind (bind by columns).
     * Creates a new matrix; the original matrices are not modified.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix a = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * FloatMatrix b = FloatMatrix.wrap(new float[][] {{5.0f, 6.0f}, {7.0f, 8.0f}});
     * FloatMatrix stacked = a.stackHorizontally(b);
     * // Result: [[1.0, 2.0, 5.0, 6.0], [3.0, 4.0, 7.0, 8.0]]
     * stacked.columnCount();             // returns 4
     * stacked.get(0, 2);                 // returns 5.0f
     *
     * FloatMatrix c = FloatMatrix.wrap(new float[][] {{9.0f, 8.0f}});
     * a.stackHorizontally(c);                  // throws IllegalArgumentException (row count mismatch: 2 vs 1)
     * a.stackHorizontally((FloatMatrix) null); // throws IllegalArgumentException (null other)
     * }</pre>
     *
     * @param other the matrix to stack to the right of this matrix (must have the same row count)
     * @return a new FloatMatrix with dimensions this.rowCount x (this.columnCount + other.columnCount)
     * @throws IllegalArgumentException if {@code other} is {@code null}, if {@code this.rowCount != other.rowCount},
     *         or if the merged column count would exceed {@code Integer.MAX_VALUE}
     * @see #stackVertically(FloatMatrix)
     */
    @Override
    public FloatMatrix stackHorizontally(final FloatMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(rowCount == other.rowCount, MSG_HSTACK_ROW_MISMATCH, rowCount, other.rowCount);
        final long mergedColumnCount = (long) columnCount + other.columnCount;
        N.checkArgument(mergedColumnCount <= Integer.MAX_VALUE, "Merged column count overflow: {} + {} = {}", columnCount, other.columnCount,
                mergedColumnCount);

        if (columnCount == 0) {
            return other.copy();
        }

        if (other.columnCount == 0) {
            return copy();
        }

        final int targetColumnCount = (int) mergedColumnCount;

        if (rowCount == 0) {
            return wrapResult(new float[0][targetColumnCount], targetColumnCount);
        }

        final float[][] c = new float[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final float[] row = new float[targetColumnCount];
            System.arraycopy(a[i], 0, row, 0, columnCount);
            System.arraycopy(other.a[i], 0, row, columnCount, other.columnCount);
            c[i] = row;
        }

        return wrapResult(c, targetColumnCount);
    }

    /**
     * Performs element-wise addition of this matrix with another matrix.
     * The matrices must have the same dimensions (same number of rows and columns).
     * The original matrices are not modified.
     *
     * <p><b>Floating-point notes:</b> Adding {@code +Infinity} and {@code -Infinity} produces
     * {@code NaN}. If either operand is {@code NaN}, the result at that position is {@code NaN}.
     * No exception is thrown for these cases.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix a = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * FloatMatrix b = FloatMatrix.wrap(new float[][] {{5.0f, 6.0f}, {7.0f, 8.0f}});
     * FloatMatrix sum = a.add(b);        // [[6.0, 8.0], [10.0, 12.0]]
     * sum.get(1, 1);                     // returns 12.0f
     *
     * // +Infinity + -Infinity yields NaN
     * FloatMatrix p = FloatMatrix.wrap(new float[][] {{Float.POSITIVE_INFINITY}});
     * FloatMatrix n = FloatMatrix.wrap(new float[][] {{Float.NEGATIVE_INFINITY}});
     * Float.isNaN(p.add(n).get(0, 0));                           // returns true
     * a.add(FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}})); // throws IllegalArgumentException (shape mismatch)
     * a.add((FloatMatrix) null);                                 // throws IllegalArgumentException (null other)
     * }</pre>
     *
     * @param other the matrix to add to this matrix; must not be {@code null}
     * @return a new {@code FloatMatrix} containing the element-wise sum (same dimensions as the inputs)
     * @throws IllegalArgumentException if {@code other} is {@code null} or the matrices have different dimensions
     * @see #subtract(FloatMatrix)
     * @see #zipWith(FloatMatrix, Throwables.FloatBinaryOperator)
     */
    public FloatMatrix add(final FloatMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot add matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_FLOAT_MATRIX : wrapResult(new float[rowCount][columnCount], columnCount);
        }

        final float[][] otherMatrix = other.a;
        final float[][] result = new float[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] row = a[i];
                    final float[] otherRow = otherMatrix[i];
                    final float[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = row[j] + otherRow[j];
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final float[] row = a[i];
                final float[] otherRow = otherMatrix[i];
                final float[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = row[j] + otherRow[j];
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Performs element-wise subtraction of another matrix from this matrix.
     * The matrices must have the same dimensions (same number of rows and columns).
     * The original matrices are not modified.
     *
     * <p><b>Floating-point notes:</b> Subtracting {@code +Infinity} from {@code +Infinity}
     * (or {@code -Infinity} from {@code -Infinity}) produces {@code NaN}. If either operand is
     * {@code NaN}, the result at that position is {@code NaN}. No exception is thrown for these cases.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix a = FloatMatrix.wrap(new float[][] {{5.0f, 6.0f}, {7.0f, 8.0f}});
     * FloatMatrix b = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * FloatMatrix diff = a.subtract(b);  // [[4.0, 4.0], [4.0, 4.0]]
     * diff.get(0, 0);                    // returns 4.0f
     *
     * // +Infinity - +Infinity yields NaN
     * FloatMatrix p = FloatMatrix.wrap(new float[][] {{Float.POSITIVE_INFINITY}});
     * Float.isNaN(p.subtract(p).get(0, 0));               // returns true
     * a.subtract(FloatMatrix.wrap(new float[][] {{1.0f}})); // throws IllegalArgumentException (shape mismatch)
     * a.subtract((FloatMatrix) null);                     // throws IllegalArgumentException (null other)
     * }</pre>
     *
     * @param other the matrix to subtract from this matrix; must not be {@code null}
     * @return a new {@code FloatMatrix} containing the element-wise difference (same dimensions as the inputs)
     * @throws IllegalArgumentException if {@code other} is {@code null} or the matrices have different dimensions
     * @see #add(FloatMatrix)
     * @see #zipWith(FloatMatrix, Throwables.FloatBinaryOperator)
     */
    public FloatMatrix subtract(final FloatMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot subtract matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_FLOAT_MATRIX : wrapResult(new float[rowCount][columnCount], columnCount);
        }

        final float[][] otherMatrix = other.a;
        final float[][] result = new float[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] row = a[i];
                    final float[] otherRow = otherMatrix[i];
                    final float[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = row[j] - otherRow[j];
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final float[] row = a[i];
                final float[] otherRow = otherMatrix[i];
                final float[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = row[j] - otherRow[j];
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Performs matrix multiplication of this matrix with another matrix.
     * The number of columns in this matrix must equal the number of rows in {@code other}.
     * The resulting matrix has dimensions {@code this.rowCount × other.columnCount}.
     * The original matrices are not modified.
     *
     * <p>This operation uses standard matrix multiplication where each element (i,j) in the result
     * is computed as the dot product of row i from this matrix and column j from the other matrix.
     * Products and partial sums are accumulated as {@code float}. Since float has limited precision
     * (~7 decimal digits), accumulated rounding errors may occur for large matrices. Consider using
     * {@link #toDoubleMatrix()} for higher precision if needed.</p>
     *
     * <p><b>Note:</b> This is the linear-algebra matrix product, not element-wise multiplication.
     * For element-wise multiplication use {@link #zipWith(FloatMatrix, Throwables.FloatBinaryOperator)}.</p>
     *
     * <p><b>Floating-point notes:</b> Standard IEEE-754 arithmetic applies. Each result cell is
     * initialized to {@code +0.0f} and accumulated in strictly ascending inner-index {@code k} order
     * ({@code sum += this[i][k] * other[k][j]}) without skipping zero terms, so IEEE-754
     * {@code 0.0f * Infinity = NaN} and {@code 0.0f * NaN = NaN} propagation and rounding are
     * preserved identically in sequential and parallel execution modes. Intermediate sums of
     * {@code +Infinity} and {@code -Infinity} also produce {@code NaN}; no exception is thrown for
     * these cases.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix a = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * FloatMatrix b = FloatMatrix.wrap(new float[][] {{5.0f, 6.0f}, {7.0f, 8.0f}});
     * FloatMatrix product = a.matrixMultiply(b); // [[19.0, 22.0], [43.0, 50.0]]
     * product.get(0, 0);                         // returns 19.0f
     * product.get(1, 1);                         // returns 50.0f
     *
     * // 2x3 times 3x2 yields a 2x2 product
     * FloatMatrix m = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}, {4.0f, 5.0f, 6.0f}});
     * FloatMatrix n = FloatMatrix.wrap(new float[][] {{1.0f, 0.0f}, {0.0f, 1.0f}, {1.0f, 1.0f}});
     * m.matrixMultiply(n).get(0, 0);                                        // returns 4.0f
     * a.matrixMultiply(FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}})); // throws IllegalArgumentException (columnCount != other.rowCount)
     * a.matrixMultiply((FloatMatrix) null);                                 // throws IllegalArgumentException (null other)
     * }</pre>
     *
     * @param other the matrix to multiply with this matrix; must not be {@code null}
     * @return a new {@code FloatMatrix} containing the matrix product with dimensions {@code this.rowCount × other.columnCount}
     * @throws IllegalArgumentException if {@code other} is {@code null} or if the matrix dimensions
     *         are incompatible ({@code this.columnCount != other.rowCount})
     */
    public FloatMatrix matrixMultiply(final FloatMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(columnCount == other.rowCount,
                "Matrix dimensions incompatible for multiplication: this is {}x{}, other is {}x{} (this.columnCount must equal other.rowCount)", rowCount,
                columnCount, other.rowCount, other.columnCount);

        final float[][] otherMatrix = other.a;
        final int newColumnCount = other.columnCount;

        if (rowCount == 0 && newColumnCount == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        final float[][] result = new float[rowCount][newColumnCount];

        if (rowCount == 0 || columnCount == 0 || newColumnCount == 0) {
            return wrapResult(result, newColumnCount);
        }

        if (Matrices.shouldRunMatrixMultiplyInParallel(this, newColumnCount)) {
            final int commonCount = columnCount;

            // The sequential kernel below, restricted to one block of result cells.
            Matrices.matrixMultiplyInParallel(rowCount, newColumnCount, Float.BYTES, (fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> {
                multiplyBlock(a, otherMatrix, result, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, commonCount);
            });
        } else {
            multiplyBlock(a, otherMatrix, result, 0, rowCount, 0, newColumnCount, columnCount);
        }

        return wrapResult(result, newColumnCount);
    }

    /**
     * Accumulates the matrix product {@code left * right} into {@code result} for rows
     * {@code [fromRowIndex, toRowIndex)} and columns {@code [fromColumnIndex, toColumnIndex)}.
     *
     * @param left the left operand backing rows
     * @param right the right operand backing rows
     * @param result the pre-allocated zero-initialized destination backing rows
     * @param fromRowIndex starting row index in {@code left} and {@code result} (inclusive)
     * @param toRowIndex ending row index in {@code left} and {@code result} (exclusive)
     * @param fromColumnIndex starting column index in {@code right} and {@code result} (inclusive)
     * @param toColumnIndex ending column index in {@code right} and {@code result} (exclusive)
     * @param commonCount shared inner dimension ({@code left}'s column count and {@code right}'s row count)
     */
    private static void multiplyBlock(final float[][] left, final float[][] right, final float[][] result, final int fromRowIndex, final int toRowIndex,
            final int fromColumnIndex, final int toColumnIndex, final int commonCount) {
        final int colCount = toColumnIndex - fromColumnIndex;

        if (colCount == 1) {
            // Single-column fast path: start at +0.0f and accumulate aik * bkj in ascending k = 0..commonCount - 1
            // order without skipping aik == 0.0f (0.0f * NaN and 0.0f * +/-Infinity produce NaN in IEEE-754, not 0.0f).
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final float[] row = left[i];
                float sum = 0.0f;

                for (int k = 0; k < commonCount; k++) {
                    sum += row[k] * right[k][fromColumnIndex];
                }

                result[i][fromColumnIndex] = sum;
            }

            return;
        }

        // Plain i-k-j loop over +0.0f-initialized result rows, accumulating aik * bkj in ascending
        // k = 0..commonCount - 1 order. Do not skip aik == 0.0f: in IEEE-754, 0.0f * NaN and 0.0f * +/-Infinity
        // evaluate to NaN rather than 0.0f, so skipping zero left terms would drop NaN propagation.
        // Deliberately NOT column-tiled: tiling the j loop breaks the contiguous streaming read of
        // right[k] and measured ~2x slower for results wider than the tile (e.g. 8x2048 * 2048x8192).
        int i = fromRowIndex;

        if (colCount <= 4096) {
            // 4-row unrolling while 4 result rows stay hot in L1/L2 cache: reuses each right[k][j] load across
            // 4 independent +0.0f-seeded row accumulators in ascending k = 0..commonCount - 1 order.
            final int unrollLimit = toRowIndex - 3;

            for (; i < unrollLimit; i += 4) {
                final float[] row0 = left[i];
                final float[] row1 = left[i + 1];
                final float[] row2 = left[i + 2];
                final float[] row3 = left[i + 3];
                final float[] res0 = result[i];
                final float[] res1 = result[i + 1];
                final float[] res2 = result[i + 2];
                final float[] res3 = result[i + 3];

                for (int k = 0; k < commonCount; k++) {
                    final float a0 = row0[k];
                    final float a1 = row1[k];
                    final float a2 = row2[k];
                    final float a3 = row3[k];
                    final float[] otherRow = right[k];

                    for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                        final float bkj = otherRow[j];
                        res0[j] += a0 * bkj;
                        res1[j] += a1 * bkj;
                        res2[j] += a2 * bkj;
                        res3[j] += a3 * bkj;
                    }
                }
            }
        }

        for (; i < toRowIndex; i++) {
            final float[] row = left[i];
            final float[] resultRow = result[i];

            for (int k = 0; k < commonCount; k++) {
                final float aik = row[k];
                final float[] otherRow = right[k];

                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    resultRow[j] += aik * otherRow[j];
                }
            }
        }
    }

    /**
     * Converts this primitive float matrix to a boxed {@link Matrix Matrix&lt;Float&gt;}.
     * Each primitive {@code float} element is autoboxed to a non-{@code null} {@link Float}, so the
     * returned matrix has the same dimensions and values as this matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix primitive = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * Matrix<Float> boxed = primitive.boxed();
     * boxed.get(0, 1);                   // returns Float 2.0f
     * boxed.rowCount();                  // returns 2
     *
     * // Round-trips with unbox
     * FloatMatrix.unbox(boxed).equals(primitive); // returns true
     * FloatMatrix.empty().boxed().isEmpty();      // returns true
     * }</pre>
     *
     * @return a new {@code Matrix<Float>} containing boxed {@code Float} values with the same shape as this matrix
     * @see #unbox(Matrix)
     */
    public Matrix<Float> boxed() {
        final Float[][] c = new Float[rowCount][columnCount];

        if (!isEmpty()) {
            if (Matrices.shouldRunInParallel(this, elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
                Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int i = fromRow; i < toRow; i++) {
                        final float[] sourceRow = a[i];
                        final Float[] targetRow = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            targetRow[j] = sourceRow[j]; // NOSONAR
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final float[] sourceRow = a[i];
                    final Float[] targetRow = c[i];

                    for (int j = 0; j < columnCount; j++) {
                        targetRow[j] = sourceRow[j]; // NOSONAR
                    }
                }
            }
        }

        return Matrix.newResult(c, Float.class, columnCount);
    }

    /**
     * Converts this float matrix to a double matrix.
     * Each float value is widened to double precision without loss of information,
     * since every float value can be represented exactly as a double.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix floatMatrix = FloatMatrix.wrap(new float[][] {{1.5f, 2.5f}});
     * DoubleMatrix doubleMatrix = floatMatrix.toDoubleMatrix();
     * doubleMatrix.get(0, 0);            // returns 1.5 (exact widening)
     * doubleMatrix.get(0, 1);            // returns 2.5
     *
     * // NaN is preserved across widening
     * Double.isNaN(FloatMatrix.wrap(new float[][] {{Float.NaN}}).toDoubleMatrix().get(0, 0)); // returns true
     * FloatMatrix.empty().toDoubleMatrix().isEmpty();                                       // returns true
     * }</pre>
     *
     * @return a new {@code DoubleMatrix} with values widened from {@code float} to {@code double}, with the same shape as this matrix
     * @see DoubleMatrix#from(float[][])
     */
    public DoubleMatrix toDoubleMatrix() {
        if (rowCount == 0 && columnCount == 0) {
            return DoubleMatrix.empty();
        }

        final double[][] c = new double[rowCount][columnCount];

        if (!isEmpty()) {
            if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
                Matrices.forEachBlockInParallel(rowCount, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int i = fromRow; i < toRow; i++) {
                        final float[] sourceRow = a[i];
                        final double[] targetRow = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            targetRow[j] = sourceRow[j];
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final float[] sourceRow = a[i];
                    final double[] targetRow = c[i];

                    for (int j = 0; j < columnCount; j++) {
                        targetRow[j] = sourceRow[j];
                    }
                }
            }
        }

        return DoubleMatrix.wrapResult(c, columnCount);
    }

    /**
     * Converts this float matrix to an int matrix.
     * Each float value is narrowed to int by Java's float-to-int casting rules:
     * the fractional part is discarded (truncation toward zero) and special
     * values are mapped as follows:
     *
     * <ul>
     *   <li>{@code NaN} becomes {@code 0}.</li>
     *   <li>{@code +Infinity} and values greater than {@code Integer.MAX_VALUE}
     *       saturate to {@code Integer.MAX_VALUE}.</li>
     *   <li>{@code -Infinity} and values less than {@code Integer.MIN_VALUE}
     *       saturate to {@code Integer.MIN_VALUE}.</li>
     * </ul>
     *
     * <p><b>&#9888;&#65039; Warning:</b> This is a narrowing conversion that may lose information.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix floatMatrix = FloatMatrix.wrap(new float[][] {{1.9f, 2.1f}, {3.5f, 4.0f}});
     * IntMatrix intMatrix = floatMatrix.toIntMatrix();   // truncation toward zero: [[1, 2], [3, 4]]
     * intMatrix.get(0, 0);                               // returns 1
     * intMatrix.get(1, 0);                               // returns 3
     *
     * // Special values saturate; NaN becomes 0
     * FloatMatrix special = FloatMatrix.wrap(new float[][] {{Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}});
     * IntMatrix conv = special.toIntMatrix();
     * conv.get(0, 0);                    // returns 0 (NaN -> 0)
     * conv.get(0, 1);                    // returns Integer.MAX_VALUE
     * conv.get(0, 2);                    // returns Integer.MIN_VALUE
     * }</pre>
     *
     * @return a new {@code IntMatrix} with values converted from float to int
     */
    public IntMatrix toIntMatrix() {
        if (rowCount == 0 && columnCount == 0) {
            return IntMatrix.empty();
        }

        final int[][] c = new int[rowCount][columnCount];

        if (!isEmpty()) {
            if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
                Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int i = fromRow; i < toRow; i++) {
                        final float[] aa = a[i];
                        final int[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = (int) aa[j];
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final float[] aa = a[i];
                    final int[] cc = c[i];

                    for (int j = 0; j < columnCount; j++) {
                        cc[j] = (int) aa[j];
                    }
                }
            }
        }

        return IntMatrix.wrapResult(c, columnCount);
    }

    /**
     * Converts this float matrix to a long matrix.
     * Each float value is narrowed to long by Java's float-to-long casting rules:
     * the fractional part is discarded (truncation toward zero) and special
     * values are mapped as follows:
     *
     * <ul>
     *   <li>{@code NaN} becomes {@code 0L}.</li>
     *   <li>{@code +Infinity} and values greater than {@code Long.MAX_VALUE}
     *       saturate to {@code Long.MAX_VALUE}.</li>
     *   <li>{@code -Infinity} and values less than {@code Long.MIN_VALUE}
     *       saturate to {@code Long.MIN_VALUE}.</li>
     * </ul>
     *
     * <p><b>&#9888;&#65039; Warning:</b> This is a narrowing conversion that may lose information.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix floatMatrix = FloatMatrix.wrap(new float[][] {{1.9f, 2.1f}, {3.5f, 4.0f}});
     * LongMatrix longMatrix = floatMatrix.toLongMatrix();   // truncation toward zero: [[1, 2], [3, 4]]
     * longMatrix.get(0, 0);                                 // returns 1L
     * longMatrix.get(1, 0);                                 // returns 3L
     *
     * // Special values saturate; NaN becomes 0
     * FloatMatrix special = FloatMatrix.wrap(new float[][] {{Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}});
     * LongMatrix conv = special.toLongMatrix();
     * conv.get(0, 0);                    // returns 0L (NaN -> 0L)
     * conv.get(0, 1);                    // returns Long.MAX_VALUE
     * conv.get(0, 2);                    // returns Long.MIN_VALUE
     * }</pre>
     *
     * @return a new {@code LongMatrix} with values converted from float to long
     */
    public LongMatrix toLongMatrix() {
        if (rowCount == 0 && columnCount == 0) {
            return LongMatrix.empty();
        }

        final long[][] c = new long[rowCount][columnCount];

        if (!isEmpty()) {
            if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
                Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int i = fromRow; i < toRow; i++) {
                        final float[] aa = a[i];
                        final long[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = (long) aa[j];
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final float[] aa = a[i];
                    final long[] cc = c[i];

                    for (int j = 0; j < columnCount; j++) {
                        cc[j] = (long) aa[j];
                    }
                }
            }
        }

        return LongMatrix.wrapResult(c, columnCount);
    }

    /**
     * Performs element-wise operation on two matrices using a binary operator.
     * The matrices must have the same dimensions. Corresponding elements from both matrices
     * are combined using the provided function to produce the result matrix.
     *
     * <p>This is a generalized element-wise operation. For the common element-wise operations of addition and
     * subtraction, consider using the dedicated methods {@link #add(FloatMatrix)} and {@link #subtract(FloatMatrix)};
     * for the linear-algebra matrix product (which is not an element-wise operation), use {@link #matrixMultiply(FloatMatrix)}.</p>
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     * Creates a new matrix; the original matrices are not modified.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix1 = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}});
     * FloatMatrix matrix2 = FloatMatrix.wrap(new float[][] {{3.0f, 4.0f}});
     * FloatMatrix product = matrix1.zipWith(matrix2, (a, b) -> a * b); // element-wise multiply: [[3.0f, 8.0f]]
     * product.get(0, 1);                                               // returns 8.0f
     *
     * FloatMatrix maxes = matrix1.zipWith(matrix2, Math::max);
     * maxes.get(0, 0);                   // returns 3.0f
     * // Division by zero yields Infinity element-wise
     * FloatMatrix zeros = FloatMatrix.wrap(new float[][] {{0.0f, 0.0f}});
     * boolean quotientIsPositiveInfinity = matrix1.zipWith(zeros, (a, b) -> a / b).get(0, 0) == Float.POSITIVE_INFINITY; // true
     * matrix1.zipWith(FloatMatrix.wrap(new float[][] {{1.0f}}), (a, b) -> a + b);                                          // throws IllegalArgumentException (shape mismatch)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function may throw
     * @param other the second matrix (must have the same dimensions as this matrix)
     * @param zipFunction the binary operator to apply to corresponding elements; receives the
     *                    element from this matrix as first argument and the element from
     *                    {@code other} as second argument
     * @return a new {@code FloatMatrix} with the results of the element-wise operation
     * @throws IllegalArgumentException if {@code other} is {@code null}, if its shape differs from this matrix's shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while combining values at a matrix position
     * @see #zipWith(FloatMatrix, FloatMatrix, Throwables.FloatTernaryOperator)
     */
    public <E extends Exception> FloatMatrix zipWith(final FloatMatrix other, final Throwables.FloatBinaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot zip matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_FLOAT_MATRIX : wrapResult(new float[rowCount][columnCount], columnCount);
        }

        final float[][] secondMatrix = other.a;
        final float[][] result = new float[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] row = a[i];
                    final float[] otherRow = secondMatrix[i];
                    final float[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsFloat(row[j], otherRow[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final float[] row = a[i];
                final float[] otherRow = secondMatrix[i];
                final float[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = zipFunction.applyAsFloat(row[j], otherRow[j]);
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Performs element-wise operation on three matrices using a ternary operator.
     * All matrices must have the same dimensions. Corresponding elements from all three matrices
     * are combined using the provided function to produce the result matrix.
     *
     * <p>This is useful for operations that combine three matrices, such as weighted averages,
     * conditional selection, or mathematical formulas involving three variables.</p>
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     * Creates a new matrix; the original matrices are not modified.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix1 = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}});
     * FloatMatrix matrix2 = FloatMatrix.wrap(new float[][] {{3.0f, 4.0f}});
     * FloatMatrix matrix3 = FloatMatrix.wrap(new float[][] {{5.0f, 6.0f}});
     * FloatMatrix sum = matrix1.zipWith(matrix2, matrix3, (a, b, c) -> a + b + c);
     * sum.get(0, 0);                     // returns 9.0f
     * sum.get(0, 1);                     // returns 12.0f
     *
     * FloatMatrix fma = matrix1.zipWith(matrix2, matrix3, (a, b, c) -> a * b + c);
     * fma.get(0, 0);                                                                    // returns 8.0f (1*3 + 5)
     * matrix1.zipWith(matrix2, FloatMatrix.wrap(new float[][] {{1.0f}}), (a, b, c) -> a); // throws IllegalArgumentException (shape mismatch)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function may throw
     * @param other the second matrix (must have the same dimensions as this matrix)
     * @param third the third matrix (must have the same dimensions as this matrix)
     * @param zipFunction the ternary operator to apply to corresponding elements; receives the
     *                    element from this matrix as first argument, the element from
     *                    {@code other} as second argument, and the element from {@code third}
     *                    as third argument
     * @return a new {@code FloatMatrix} with the results of the element-wise operation
     * @throws IllegalArgumentException if {@code other} is {@code null} or its shape differs from this matrix's shape,
     *         if {@code third} is {@code null} or its shape differs from this matrix's shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while combining values at a matrix position
     * @see #zipWith(FloatMatrix, Throwables.FloatBinaryOperator)
     */
    public <E extends Exception> FloatMatrix zipWith(final FloatMatrix other, final FloatMatrix third, final Throwables.FloatTernaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot zip matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);
        N.checkArgNotNull(third, cs.third);
        N.checkArgument(isSameShape(third), "Cannot zip matrices with different shapes: this is {}x{} but third is {}x{}", rowCount, columnCount,
                third.rowCount, third.columnCount);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_FLOAT_MATRIX : wrapResult(new float[rowCount][columnCount], columnCount);
        }

        final float[][] secondMatrix = other.a;
        final float[][] thirdMatrix = third.a;
        final float[][] result = new float[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] row = a[i];
                    final float[] otherRow = secondMatrix[i];
                    final float[] thirdRow = thirdMatrix[i];
                    final float[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsFloat(row[j], otherRow[j], thirdRow[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final float[] row = a[i];
                final float[] otherRow = secondMatrix[i];
                final float[] thirdRow = thirdMatrix[i];
                final float[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = zipFunction.applyAsFloat(row[j], otherRow[j], thirdRow[j]);
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Returns a stream of elements on the main diagonal (upper-left to lower-right).
     * Rectangular matrices contribute {@code min(rowCount, columnCount)} elements.
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does
     * not snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f},
     *                                                     {4.0f, 5.0f, 6.0f},
     *                                                     {7.0f, 8.0f, 9.0f}});
     * matrix.mainDiagonalStream().toArray();   // returns [1.0f, 5.0f, 9.0f]
     * matrix.mainDiagonalStream().sum();       // returns 15.0
     *
     * FloatMatrix.empty().mainDiagonalStream().count();                        // returns 0 (empty stream)
     * FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}}).mainDiagonalStream().toArray(); // returns [1.0f]
     * }</pre>
     *
     * @return a FloatStream of main-diagonal elements, or an empty stream if the matrix is empty
     */
    @Override
    public FloatStream mainDiagonalStream() {
        if (isEmpty()) {
            return FloatStream.empty();
        }

        return mainDiagonalStreamOf(a, diagonalLength());
    }

    /**
     * Creates a live main-diagonal stream backed only by {@code backingRows} without capturing {@code FloatMatrix.this};
     * clears its reference to {@code backingRows} once exhausted.
     *
     * @param backingRows the matrix's backing rows
     * @param toIndex the number of diagonal elements to traverse
     * @return a {@code FloatStream} over the main diagonal
     */
    private static FloatStream mainDiagonalStreamOf(final float[][] backingRows, final int toIndex) {
        return FloatStream.of(new RowsBackedFloatIterator(backingRows) {
            private int cursor = 0;

            @Override
            public boolean hasNext() {
                return cursor < toIndex;
            }

            /**
             * Returns the next item in this iterator's traversal.
             *
             * @return the next item
             * @throws NoSuchElementException if no items remain in this iterator
             */
            @Override
            public float nextFloat() throws NoSuchElementException {
                if (cursor >= toIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int idx = cursor++;
                final float result = rows[idx][idx];

                if (cursor >= toIndex) {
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
            public long count() {
                final long remaining = toIndex - cursor;
                cursor = toIndex;
                rows = null;
                return remaining;
            }

            @Override
            public float[] toArray() {
                final int start = cursor;
                final int len = toIndex - start;
                final float[] result = new float[len];

                if (len > 0) {
                    final float[][] data = rows;

                    for (int i = 0; i < len; i++) {
                        final int idx = start + i;
                        result[i] = data[idx][idx];
                    }

                    cursor = toIndex;
                    rows = null;
                }

                return result;
            }

            @Override
            public FloatList toList() {
                return FloatList.of(toArray());
            }
        });
    }

    /**
     * Returns a stream of elements on the anti-diagonal (upper-right to lower-left).
     * Rectangular matrices contribute {@code min(rowCount, columnCount)} elements.
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does
     * not snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f},
     *                                                     {4.0f, 5.0f, 6.0f},
     *                                                     {7.0f, 8.0f, 9.0f}});
     * matrix.antiDiagonalStream().toArray();   // returns [3.0f, 5.0f, 7.0f]
     * matrix.antiDiagonalStream().sum();       // returns 15.0
     *
     * FloatMatrix.empty().antiDiagonalStream().count();                        // returns 0 (empty stream)
     * FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}}).antiDiagonalStream().toArray(); // returns [3.0f]
     * }</pre>
     *
     * @return a FloatStream of anti-diagonal elements, or an empty stream if the matrix is empty
     */
    @Override
    public FloatStream antiDiagonalStream() {
        if (isEmpty()) {
            return FloatStream.empty();
        }

        return antiDiagonalStreamOf(a, diagonalLength(), columnCount);
    }

    /**
     * Creates a live anti-diagonal stream backed only by {@code backingRows} without capturing {@code FloatMatrix.this};
     * clears its reference to {@code backingRows} once exhausted.
     *
     * @param backingRows the matrix's backing rows
     * @param toIndex the number of anti-diagonal elements to traverse
     * @param columnCount the matrix's logical column count
     * @return a {@code FloatStream} over the anti-diagonal
     */
    private static FloatStream antiDiagonalStreamOf(final float[][] backingRows, final int toIndex, final int columnCount) {
        final int lastCol = columnCount - 1;

        return FloatStream.of(new RowsBackedFloatIterator(backingRows) {
            private int cursor = 0;

            @Override
            public boolean hasNext() {
                return cursor < toIndex;
            }

            /**
             * Returns the next item in this iterator's traversal.
             *
             * @return the next item
             * @throws NoSuchElementException if no items remain in this iterator
             */
            @Override
            public float nextFloat() throws NoSuchElementException {
                if (cursor >= toIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int idx = cursor++;
                final float result = rows[idx][lastCol - idx];

                if (cursor >= toIndex) {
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
            public long count() {
                final long remaining = toIndex - cursor;
                cursor = toIndex;
                rows = null;
                return remaining;
            }

            @Override
            public float[] toArray() {
                final int start = cursor;
                final int len = toIndex - start;
                final float[] result = new float[len];

                if (len > 0) {
                    final float[][] data = rows;

                    for (int i = 0; i < len; i++) {
                        final int idx = start + i;
                        result[i] = data[idx][lastCol - idx];
                    }

                    cursor = toIndex;
                    rows = null;
                }

                return result;
            }

            @Override
            public FloatList toList() {
                return FloatList.of(toArray());
            }
        });
    }

    /**
     * Returns a stream of all elements in this matrix, traversed in row-major order (left to right, top to bottom).
     * Elements are streamed row by row from the top-left corner to the bottom-right corner.
     *
     * <p>This method is useful for processing all matrix elements sequentially
     * without concern for their row/column positions. The stream supports all
     * standard FloatStream operations including sum, average, filter, map, etc.</p>
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does
     * not snapshot cell values. Changes made before an element is read are visible in the traversal.
     * Materializing the stream via {@code toArray()} or {@code toList()} throws {@link IllegalStateException}
     * if more than {@link Integer#MAX_VALUE} elements remain.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.rowMajorStream().toArray();   // returns [1.0f, 2.0f, 3.0f, 4.0f]
     * matrix.rowMajorStream().sum();       // returns 10.0
     *
     * FloatMatrix.empty().rowMajorStream().count();                      // returns 0 (empty stream)
     * FloatMatrix.wrap(new float[][] {{5.0f}}).rowMajorStream().toArray(); // returns [5.0f]
     * }</pre>
     *
     * @return a FloatStream of all elements in row-major order, or an empty stream if the matrix is empty
     */
    @Override
    public FloatStream rowMajorStream() {
        return rowMajorStream(0, rowCount);
    }

    /**
     * Returns a stream of elements from a range of rows in row-major order.
     * Elements are streamed row by row from the starting row (inclusive) to
     * the ending row (exclusive), with each row streamed from left to right.
     *
     * <p>This method allows for efficient processing of a subset of matrix rows.
     * The stream maintains the row-major order, meaning all elements from one row
     * are streamed before moving to the next row.</p>
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does
     * not snapshot cell values. Changes made before an element is read are visible in the traversal.
     * Materializing the stream via {@code toArray()} or {@code toList()} throws {@link IllegalStateException}
     * if more than {@link Integer#MAX_VALUE} elements remain.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}, {5.0f, 6.0f}});
     * matrix.rowMajorStream(1, 3).toArray();   // returns [3.0f, 4.0f, 5.0f, 6.0f]
     * matrix.rowMajorStream(0, 1).toArray();   // returns [1.0f, 2.0f]
     *
     * matrix.rowMajorStream(1, 1).count();     // returns 0 (empty range)
     * matrix.rowMajorStream(0, 5);             // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @return a FloatStream of elements from the specified row range in row-major order,
     *         or an empty stream if the range or matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount}, or {@code fromRowIndex > toRowIndex}
     */
    @Override
    public FloatStream rowMajorStream(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex || isEmpty()) {
            return FloatStream.empty();
        }

        return rowMajorStreamOf(a, fromRowIndex, toRowIndex, columnCount);
    }

    /**
     * Creates a live row-major element stream backed only by {@code backingRows} without capturing {@code FloatMatrix.this};
     * clears its reference to {@code backingRows} once exhausted.
     *
     * @param backingRows the matrix's backing rows
     * @param fromRowIndex the starting row index (inclusive)
     * @param toRowIndex the ending row index (exclusive)
     * @param columnCount the matrix's positive column count
     * @return a {@code FloatStream} traversing {@code [fromRowIndex, toRowIndex)} in row-major order
     */
    private static FloatStream rowMajorStreamOf(final float[][] backingRows, final int fromRowIndex, final int toRowIndex, final int columnCount) {
        return FloatStream.of(new RowsBackedFloatIterator(backingRows) {
            private int i = fromRowIndex;
            private int j = 0;

            @Override
            public boolean hasNext() {
                return i < toRowIndex;
            }

            /**
             * Returns the next item in this iterator's traversal.
             *
             * @return the next item
             * @throws NoSuchElementException if no items remain in this iterator
             */
            @Override
            public float nextFloat() throws NoSuchElementException {
                if (i >= toRowIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final float result = rows[i][j++];

                if (j >= columnCount) {
                    i++;
                    j = 0;

                    if (i >= toRowIndex) {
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

                if (n >= (long) (toRowIndex - i) * columnCount - j) {
                    i = toRowIndex;
                    j = 0;
                    rows = null;
                } else {
                    i += (int) ((n + j) / columnCount);
                    j = (int) ((n + j) % columnCount);
                }
            }

            @Override
            public long count() {
                final long remaining = (long) (toRowIndex - i) * columnCount - j;
                i = toRowIndex;
                j = 0;
                rows = null;
                return remaining;
            }

            /**
             * Consumes the remaining elements into an array.
             *
             * @return the remaining elements in traversal order
             * @throws IllegalStateException if more than {@code Integer.MAX_VALUE} elements remain
             */
            @Override
            public float[] toArray() throws IllegalStateException {
                final int len = toArrayLength((long) (toRowIndex - i) * columnCount - j);
                final float[] c = new float[len];

                if (len == 0) {
                    rows = null;
                    return c;
                }

                final float[][] data = rows;
                int row = i;
                int col = j;
                int k = 0;

                while (k < len) {
                    final int chunk = Math.min(columnCount - col, len - k);
                    System.arraycopy(data[row], col, c, k, chunk);
                    k += chunk;
                    col += chunk;

                    if (col >= columnCount) {
                        row++;
                        col = 0;
                    }
                }

                i = toRowIndex;
                j = 0;
                rows = null;
                return c;
            }

            @Override
            public FloatList toList() {
                return FloatList.of(toArray());
            }
        });
    }

    /**
     * Returns a stream of all elements in this matrix, traversed in column-major order (top to bottom, left to right).
     * Elements are streamed column by column from the top-left corner to the bottom-right corner.
     *
     * <p>This method provides an alternative way to iterate through matrix
     * elements compared to the row-major order of {@link #rowMajorStream()}.</p>
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does
     * not snapshot cell values. Changes made before an element is read are visible in the traversal.
     * Materializing the stream via {@code toArray()} or {@code toList()} throws {@link IllegalStateException}
     * if more than {@link Integer#MAX_VALUE} elements remain.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.columnMajorStream().toArray();   // returns [1.0f, 3.0f, 2.0f, 4.0f]
     * matrix.columnMajorStream().sum();       // returns 10.0
     *
     * FloatMatrix.empty().columnMajorStream().count();                      // returns 0 (empty stream)
     * FloatMatrix.wrap(new float[][] {{5.0f}}).columnMajorStream().toArray(); // returns [5.0f]
     * }</pre>
     *
     * @return a FloatStream of all elements in column-major order, or an empty stream if the matrix is empty
     */
    @Override
    public FloatStream columnMajorStream() {
        return columnMajorStream(0, columnCount);
    }

    /**
     * Returns a stream of elements from a range of columns in column-major order.
     * Elements are streamed column by column from the starting column (inclusive)
     * to the ending column (exclusive), with each column streamed from top to bottom.
     *
     * <p>This method allows for efficient processing of a
     * subset of matrix columns in column-major order.</p>
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does
     * not snapshot cell values. Changes made before an element is read are visible in the traversal.
     * Materializing the stream via {@code toArray()} or {@code toList()} throws {@link IllegalStateException}
     * if more than {@link Integer#MAX_VALUE} elements remain.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}, {4.0f, 5.0f, 6.0f}});
     * matrix.columnMajorStream(1, 3).toArray();   // returns [2.0f, 5.0f, 3.0f, 6.0f]
     * matrix.columnMajorStream(0, 1).toArray();   // returns [1.0f, 4.0f]
     *
     * matrix.columnMajorStream(1, 1).count();     // returns 0 (empty range)
     * matrix.columnMajorStream(0, 5);             // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * }</pre>
     *
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a FloatStream of elements from the specified column range in column-major order,
     *         or an empty stream if the range or matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
     */
    @Override
    public FloatStream columnMajorStream(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex || isEmpty()) {
            return FloatStream.empty();
        }

        return columnMajorStreamOf(a, rowCount, fromColumnIndex, toColumnIndex);
    }

    /**
     * Creates a live column-major element stream backed only by {@code backingRows} without capturing {@code FloatMatrix.this};
     * clears its reference to {@code backingRows} once exhausted.
     *
     * @param backingRows the matrix's backing rows
     * @param rowCount the matrix's positive row count
     * @param fromColumnIndex the starting column index (inclusive)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a {@code FloatStream} traversing {@code [fromColumnIndex, toColumnIndex)} in column-major order
     */
    private static FloatStream columnMajorStreamOf(final float[][] backingRows, final int rowCount, final int fromColumnIndex, final int toColumnIndex) {
        return FloatStream.of(new RowsBackedFloatIterator(backingRows) {
            private int i = 0;
            private int j = fromColumnIndex;

            @Override
            public boolean hasNext() {
                return j < toColumnIndex;
            }

            /**
             * Returns the next item in this iterator's traversal.
             *
             * @return the next item
             * @throws NoSuchElementException if no items remain in this iterator
             */
            @Override
            public float nextFloat() throws NoSuchElementException {
                if (j >= toColumnIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final float result = rows[i++][j];

                if (i >= rowCount) {
                    i = 0;
                    j++;

                    if (j >= toColumnIndex) {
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

                if (n >= (long) (toColumnIndex - j) * rowCount - i) {
                    i = 0;
                    j = toColumnIndex;
                    rows = null;
                } else {
                    final long offset = n + i;
                    i = (int) (offset % rowCount);
                    j += (int) (offset / rowCount);
                }
            }

            @Override
            public long count() {
                final long remaining = (long) (toColumnIndex - j) * rowCount - i;
                i = 0;
                j = toColumnIndex;
                rows = null;
                return remaining;
            }

            /**
             * Consumes the remaining elements into an array.
             *
             * @return the remaining elements in traversal order
             * @throws IllegalStateException if more than {@code Integer.MAX_VALUE} elements remain
             */
            @Override
            public float[] toArray() throws IllegalStateException {
                int row = i;
                int col = j;
                final int len = toArrayLength((long) (toColumnIndex - col) * rowCount - row);
                final float[] c = new float[len];

                if (len == 0) {
                    rows = null;
                    return c;
                }

                final float[][] data = rows;
                int k = 0;

                if (row > 0) {
                    for (; row < rowCount; row++) {
                        c[k++] = data[row][col];
                    }

                    col++;
                }

                final int fullCols = toColumnIndex - col;

                if (rowCount == 1) {
                    if (fullCols > 0) {
                        System.arraycopy(data[0], col, c, k, fullCols);
                    }
                } else if (shouldTileTranspose(rowCount, fullCols)) {
                    // Strip-mine columns outer and rows inner in 32x32 tiles so source row slices and the 32
                    // active write cache lines in c stay L1-resident across wide or tall matrices.
                    int baseOffset = k;

                    for (int col0 = col; col0 < toColumnIndex;) {
                        final int colEnd = toColumnIndex - col0 > TRANSPOSE_TILE_SIZE ? col0 + TRANSPOSE_TILE_SIZE : toColumnIndex;

                        for (int row0 = 0; row0 < rowCount;) {
                            final int rowEnd = rowCount - row0 > TRANSPOSE_TILE_SIZE ? row0 + TRANSPOSE_TILE_SIZE : rowCount;

                            for (int r = row0; r < rowEnd; r++) {
                                final float[] srcRow = data[r];
                                int dstIdx = baseOffset + r;

                                for (int colIdx = col0; colIdx < colEnd; colIdx++, dstIdx += rowCount) {
                                    c[dstIdx] = srcRow[colIdx];
                                }
                            }

                            row0 = rowEnd;
                        }

                        baseOffset += (colEnd - col0) * rowCount;
                        col0 = colEnd;
                    }
                } else {
                    for (; col < toColumnIndex; col++) {
                        for (int r = 0; r < rowCount; r++) {
                            c[k++] = data[r][col];
                        }
                    }
                }

                i = 0;
                j = toColumnIndex;
                rows = null;
                return c;
            }

            @Override
            public FloatList toList() {
                return FloatList.of(toArray());
            }
        });
    }

    /**
     * Returns a stream of FloatStream objects, where each FloatStream represents a complete row.
     * This creates a stream of streams, allowing for row-by-row processing of the matrix.
     *
     * <p>This method is useful for operations that need to process entire rows as units,
     * such as row-wise transformations, filtering rows based on conditions, or mapping
     * rows to other values.</p>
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
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.rowStreams().count();                                   // returns 2 (one stream per row)
     * matrix.rowStreams().map(FloatStream::sum).toList();            // returns [3.0, 7.0]
     * matrix.rowStreams().map(FloatStream::toArray).toList().get(0); // returns [1.0f, 2.0f]
     *
     * FloatMatrix.empty().rowStreams().count();     // returns 0 (no rows)
     * }</pre>
     *
     * @return a Stream of FloatStream objects, one for each row in the matrix,
     *         or an empty stream when there are no rows (an {@code N x 0} matrix still yields one
     *         empty stream per row)
     * @see #rowMajorStream(int, int)
     */
    @Override
    public Stream<FloatStream> rowStreams() {
        return rowStreams(0, rowCount);
    }

    /**
     * Returns a stream of FloatStream objects for a range of rows.
     * Each FloatStream in the result represents a complete row within the specified range.
     *
     * <p>This method allows for processing a subset of rows while maintaining the
     * ability to work with complete rows as individual streams.</p>
     *
     * <p>Each inner stream binds to the backing row selected when that inner stream is produced.
     * Later row swaps do not retarget an already produced row stream; cell changes in its backing
     * row remain visible until the corresponding elements are consumed.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f}, {2.0f}, {3.0f}});
     * matrix.rowStreams(1, 3).count();                                   // returns 2 (rows 1 and 2)
     * matrix.rowStreams(1, 3).map(FloatStream::toArray).toList().get(0); // returns [2.0f]
     *
     * matrix.rowStreams(1, 1).count();              // returns 0 (empty range)
     * matrix.rowStreams(0, 5);                      // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @return a Stream of FloatStream objects, one per selected row; empty only when the range
     *         is empty, with an empty inner stream for each row of an {@code N x 0} matrix
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     */
    @Override
    public Stream<FloatStream> rowStreams(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex) {
            return Stream.empty();
        }

        if (columnCount == 0) {
            return emptyInnerStreams(toRowIndex - fromRowIndex, FloatStream.class, FloatStream::empty);
        }

        return rowStreamsOf(a, fromRowIndex, toRowIndex);
    }

    /**
     * Creates a stream of row streams for positive-column matrices backed only by {@code backingRows}
     * without capturing {@code FloatMatrix.this}; clears its reference to {@code backingRows} once exhausted.
     *
     * @param backingRows the matrix's backing rows
     * @param fromRowIndex the starting row index (inclusive)
     * @param toRowIndex the ending row index (exclusive)
     * @return a {@code Stream<FloatStream>} over {@code [fromRowIndex, toRowIndex)}
     */
    private static Stream<FloatStream> rowStreamsOf(final float[][] backingRows, final int fromRowIndex, final int toRowIndex) {
        return Stream.of(new RowsBackedObjIterator<>(backingRows) {
            private final int toIndex = toRowIndex;
            private int cursor = fromRowIndex;

            @Override
            public boolean hasNext() {
                return cursor < toIndex;
            }

            /**
             * Returns the next item in this iterator's traversal.
             *
             * @return the next item
             * @throws NoSuchElementException if no items remain in this iterator
             */
            @Override
            public FloatStream next() throws NoSuchElementException {
                if (cursor >= toIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final FloatStream stream = FloatStream.of(rows[cursor++]);

                if (cursor >= toIndex) {
                    rows = null;
                }

                return stream;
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
            public List<FloatStream> toList() {
                final int len = toIndex - cursor;
                final List<FloatStream> result = new ArrayList<>(len);
                final float[][] data = rows;

                while (cursor < toIndex) {
                    result.add(FloatStream.of(data[cursor++]));
                }

                rows = null;
                return result;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <A> A[] toArray(A[] c) throws NullPointerException, ArrayStoreException {
                final int len = toIndex - cursor;
                final float[][] data = rows;
                c = prepareStreamArray(c, len, FloatStream.class, () -> FloatStream.of(data[cursor]));

                for (int k = 0; k < len; k++) {
                    c[k] = (A) FloatStream.of(data[cursor++]);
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
     * Returns a stream of FloatStream objects, where each FloatStream represents a complete column.
     * This creates a stream of streams, allowing for column-by-column processing of the matrix.
     *
     * <p>This method is useful for operations that need to process
     * entire columns as units, such as column-wise statistics, transformations, or filtering
     * columns based on conditions.</p>
     *
     * <p>This yields one stream per column. To instead stream the elements of a single column as one
     * flat stream, use {@link #columnMajorStream(int, int) columnMajorStream(columnIndex, columnIndex + 1)}.</p>
     *
     * <p>Each inner stream reads its column from this matrix as it is consumed, so cell changes
     * and row swaps made before an element is read are visible. No cell values are snapshotted.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.columnStreams().count();                                   // returns 2 (one stream per column)
     * matrix.columnStreams().map(FloatStream::sum).toList();            // returns [4.0, 6.0]
     * matrix.columnStreams().map(FloatStream::toArray).toList().get(0); // returns [1.0f, 3.0f]
     *
     * FloatMatrix.empty().columnStreams().count();  // returns 0 (no columns)
     * }</pre>
     *
     * @return a Stream of FloatStream objects, one for each column in the matrix,
     *         or an empty stream when there are no columns (a {@code 0 x N} matrix still yields one
     *         empty stream per column)
     * @see #columnMajorStream(int, int)
     */
    @Override
    public Stream<FloatStream> columnStreams() {
        return columnStreams(0, columnCount);
    }

    /**
     * Returns a stream of FloatStream objects for a range of columns.
     * Each FloatStream in the result represents a complete column within the specified range.
     *
     * <p>This method allows for processing a subset of columns
     * while maintaining the ability to work with complete columns as individual streams.</p>
     *
     * <p>Each inner stream reads its column from this matrix as it is consumed, so cell changes
     * and row swaps made before an element is read are visible. No cell values are snapshotted.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}, {4.0f, 5.0f, 6.0f}});
     * matrix.columnStreams(1, 3).count();                                   // returns 2 (columns 1 and 2)
     * matrix.columnStreams(1, 3).map(FloatStream::toArray).toList().get(0); // returns [2.0f, 5.0f]
     *
     * matrix.columnStreams(1, 1).count();           // returns 0 (empty range)
     * matrix.columnStreams(0, 5);                   // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * }</pre>
     *
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a Stream of FloatStream objects, one per selected column; empty only when the range
     *         is empty, with an empty inner stream for each column of a {@code 0 x N} matrix
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
     */
    @Override
    public Stream<FloatStream> columnStreams(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex) {
            return Stream.empty();
        }

        if (rowCount == 0) {
            return emptyInnerStreams(toColumnIndex - fromColumnIndex, FloatStream.class, FloatStream::empty);
        }

        return columnStreamsOf(a, rowCount, fromColumnIndex, toColumnIndex);
    }

    /**
     * Creates a stream of column streams for positive-row matrices backed only by {@code backingRows}
     * without capturing {@code FloatMatrix.this}; clears its reference to {@code backingRows} once exhausted.
     *
     * @param backingRows the matrix's backing rows
     * @param rowCount the matrix's positive row count
     * @param fromColumnIndex the starting column index (inclusive)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a {@code Stream<FloatStream>} over {@code [fromColumnIndex, toColumnIndex)}
     */
    private static Stream<FloatStream> columnStreamsOf(final float[][] backingRows, final int rowCount, final int fromColumnIndex, final int toColumnIndex) {
        return Stream.of(new RowsBackedObjIterator<>(backingRows) {
            private final int toIndex = toColumnIndex;
            private int cursor = fromColumnIndex;

            @Override
            public boolean hasNext() {
                return cursor < toIndex;
            }

            /**
             * Returns the next item in this iterator's traversal.
             *
             * @return the next item
             * @throws NoSuchElementException if no items remain in this iterator
             */
            @Override
            public FloatStream next() throws NoSuchElementException {
                if (cursor >= toIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final FloatStream stream = columnStreamOf(rows, rowCount, cursor++);

                if (cursor >= toIndex) {
                    rows = null;
                }

                return stream;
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
            public List<FloatStream> toList() {
                final int len = toIndex - cursor;
                final List<FloatStream> result = new ArrayList<>(len);
                final float[][] data = rows;

                while (cursor < toIndex) {
                    result.add(columnStreamOf(data, rowCount, cursor++));
                }

                rows = null;
                return result;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <A> A[] toArray(A[] c) throws NullPointerException, ArrayStoreException {
                final int len = toIndex - cursor;
                final float[][] data = rows;
                c = prepareStreamArray(c, len, FloatStream.class, () -> columnStreamOf(data, rowCount, cursor));

                for (int k = 0; k < len; k++) {
                    c[k] = (A) columnStreamOf(data, rowCount, cursor++);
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
     * Returns a live element stream over the specified column backed only by {@code backingRows}
     * without capturing {@code FloatMatrix.this}; clears its reference to {@code backingRows} once exhausted.
     *
     * @param backingRows the matrix's backing rows
     * @param rowCount the matrix's row count
     * @param columnIndex the validated 0-based column index
     * @return a {@code FloatStream} reading {@code backingRows[0..rowCount)[columnIndex]} on demand,
     *         or an empty stream when {@code rowCount == 0}
     */
    private static FloatStream columnStreamOf(final float[][] backingRows, final int rowCount, final int columnIndex) {
        if (rowCount == 0) {
            return FloatStream.empty();
        }

        return FloatStream.of(new RowsBackedFloatIterator(backingRows) {
            private final int toIndex = rowCount;
            private int cursor = 0;

            @Override
            public boolean hasNext() {
                return cursor < toIndex;
            }

            /**
             * Returns the next item in this iterator's traversal.
             *
             * @return the next item
             * @throws NoSuchElementException if no items remain in this iterator
             */
            @Override
            public float nextFloat() throws NoSuchElementException {
                if (cursor >= toIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final float result = rows[cursor++][columnIndex];

                if (cursor >= toIndex) {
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
            public long count() {
                final long remaining = toIndex - cursor;
                cursor = toIndex;
                rows = null;
                return remaining;
            }

            @Override
            public float[] toArray() {
                final int start = cursor;
                final int len = toIndex - start;
                final float[] result = new float[len];

                if (len > 0) {
                    final float[][] data = rows;

                    for (int i = 0; i < len; i++) {
                        result[i] = data[start + i][columnIndex];
                    }

                    cursor = toIndex;
                    rows = null;
                }

                return result;
            }

            @Override
            public FloatList toList() {
                return FloatList.of(toArray());
            }
        });
    }

    /**
     * Returns the length of the given row array.
     * This is a hook {@link AbstractMatrix} calls to measure a row: during construction, to validate the rectangular
     * shape of the backing array, and when {@code copyFrom} checks whether a source row is one of this matrix's rows.
     *
     * @param row the row array to measure; may be {@code null}
     * @return the length of {@code row}, or {@code 0} if {@code row} is {@code null}
     */
    @Override
    protected int length(final float[] row) {
        return row == null ? 0 : row.length;
    }

    @Override
    int elementBytes() {
        return Float.BYTES;
    }

    /**
     * Performs the specified action for each element in this matrix.
     * Elements are processed in row-major order (row by row, left to right) when executed sequentially.
     *
     * <p>The operation may be parallelized internally for large matrices to improve performance,
     * based on internal heuristics. If parallelized, the order of execution is not guaranteed,
     * but each element is processed exactly once when this method completes normally.
     * If the action throws, processing may stop before all elements are visited. If parallelized,
     * {@code action} must be thread-safe.</p>
     *
     * <p><b>Note:</b> This method is for side-effect operations only (like printing, collecting,
     * or accumulating). Use {@link #map(Throwables.FloatUnaryOperator)} to create a transformed matrix,
     * or {@link #updateAll(Throwables.FloatUnaryOperator)} to modify this matrix in place.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * java.util.concurrent.atomic.DoubleAdder sum = new java.util.concurrent.atomic.DoubleAdder();
     * matrix.forEach(value -> sum.add(value));
     * sum.sum();                          // returns 10.0
     *
     * java.util.concurrent.atomic.AtomicInteger count = new java.util.concurrent.atomic.AtomicInteger();
     * matrix.forEach(value -> count.incrementAndGet());
     * count.get();                       // returns 4
     * FloatMatrix.empty().forEach(value -> count.incrementAndGet());
     * count.get();                       // still returns 4 (no elements)
     * }</pre>
     *
     * @param <E> the type of exception that the action may throw
     * @param action the action to perform on each element; must not be {@code null}
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a matrix element
     * @see #forEach(int, int, int, int, Throwables.FloatConsumer)
     */
    public <E extends Exception> void forEach(final Throwables.FloatConsumer<E> action) throws IllegalArgumentException, E {
        N.checkArgNotNull(action, cs.action);

        forEach(0, rowCount, 0, columnCount, action);
    }

    /**
     * Performs the specified action for each element in the specified sub-matrix region.
     * Elements are processed in row-major order within the specified bounds when executed sequentially.
     *
     * <p>This method allows for processing a rectangular subset of the matrix.
     * The operation may be parallelized internally if the sub-matrix is large enough
     * to benefit from parallel processing; if parallelized, the order in which elements are
     * visited is unspecified and the action must be thread-safe. Each selected element is visited
     * exactly once when this method completes normally; an exception can leave some elements unvisited.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f},
     *                                                     {4.0f, 5.0f, 6.0f},
     *                                                     {7.0f, 8.0f, 9.0f}});
     * java.util.concurrent.atomic.DoubleAdder sum = new java.util.concurrent.atomic.DoubleAdder();
     * matrix.forEach(0, 2, 0, 2, sum::add);   // visits 1.0f, 2.0f, 4.0f, 5.0f
     * float selectedSum = sum.floatValue();   // 12.0f
     *
     * java.util.concurrent.atomic.AtomicInteger count = new java.util.concurrent.atomic.AtomicInteger();
     * matrix.forEach(1, 3, 1, 3, value -> count.incrementAndGet());
     * int selectedCount = count.get();         // 4 (2x2 sub-region)
     * matrix.forEach(0, 5, 0, 2, value -> {}); // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * }</pre>
     *
     * @param <E> the type of exception that the action may throw
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @param action the action to perform on each element; must not be {@code null}
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         {@code fromRowIndex > toRowIndex}, {@code fromColumnIndex < 0},
     *         {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing an element in the selected region
     */
    public <E extends Exception> void forEach(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex,
            final Throwables.FloatConsumer<E> action) throws IndexOutOfBoundsException, IllegalArgumentException, E {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);
        N.checkArgNotNull(action, cs.action);

        if (fromRowIndex == toRowIndex || fromColumnIndex == toColumnIndex) {
            return;
        }

        if (Matrices.shouldRunInParallel(this, ((long) (toRowIndex - fromRowIndex)) * (toColumnIndex - fromColumnIndex))) {
            Matrices.forEachBlockInParallel(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] currentRow = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        action.accept(currentRow[j]);
                    }
                }
            });
        } else {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final float[] currentRow = a[i];

                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    action.accept(currentRow[j]);
                }
            }
        }
    }

    /**
     * Renders this matrix as a multi-line string (one row per line, e.g. {@code "[1.0, 2.0]\n[3.0, 4.0]"}); a
     * zero-row matrix renders {@code "[]"}. Supplies the rendering for {@link #println()}.
     *
     * @return the formatted multi-line representation of this matrix
     */
    @Override
    String toMultilineString() {
        if (rowCount == 0) {
            return "[]";
        }

        final StringBuilder sb = Objectory.createStringBuilder(estimateStringCapacity(rowCount, elementCount, 8));

        try {
            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    sb.append(ARRAY_PRINT_SEPARATOR);
                }

                final float[] row = a[i];
                sb.append('[');

                for (int j = 0; j < columnCount; j++) {
                    if (j > 0) {
                        sb.append(", ");
                    }

                    sb.append(row[j]);
                }

                sb.append(']');
            }

            return sb.toString();
        } finally {
            Objectory.recycle(sb);
        }
    }

    /**
     * Returns a hash code value for this matrix.
     * The hash code is computed from the deep contents of the internal two-dimensional array using
     * {@link Float#floatToIntBits(float)} semantics (the same rule used by
     * {@link java.util.Arrays#hashCode(float[])}, so all {@code NaN} bit patterns hash identically
     * while {@code +0.0f} and {@code -0.0f} hash differently). A matrix with no rows but some columns
     * has no contents to hash, so its column count participates instead, keeping {@code 0 x 3} and
     * {@code 0 x 5} -- which {@code equals} distinguishes -- apart.
     * Matrices with the same dimensions and element values will have equal hash codes,
     * consistent with the {@link #equals(Object)} method.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix1 = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * FloatMatrix matrix2 = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * boolean sameHash = matrix1.hashCode() == matrix2.hashCode(); // true (equal content)
     *
     * FloatMatrix matrix3 = FloatMatrix.wrap(new float[][] {{9.0f, 2.0f}, {3.0f, 4.0f}});
     * boolean sameHashForDifferentContent = matrix1.hashCode() == matrix3.hashCode(); // false for these values
     * FloatMatrix.empty().hashCode();                                                 // returns 1 (stable hash of the empty matrix)
     * }</pre>
     *
     * @return a hash code value for this matrix
     */
    @Override
    public int hashCode() {
        // A zero-row matrix carries its column count outside the backing array, and equals() compares
        // it, so it must take part in the hash; every other shape is already distinguished by the data.
        if (rowCount == 0 && columnCount > 0) {
            return 961 + columnCount;
        }

        if (columnCount == 0 && rowCount > 0) {
            // Each empty row hashes to 1; compute rowCount iterations of r = 31 * r + 1 via O(log rowCount) affine exponentiation.
            return emptyRowsHashCode(rowCount);
        }

        int result = 1;

        for (final float[] row : a) {
            result = 31 * result + java.util.Arrays.hashCode(row);
        }

        return result;
    }

    /**
     * Compares this matrix to the specified object for equality.
     * Returns {@code true} if the given object is also a {@code FloatMatrix} with the same dimensions
     * (same {@code rowCount} and {@code columnCount}) and all corresponding elements are equal.
     *
     * <p>Element comparison uses {@link Float#floatToIntBits(float)} semantics
     * (the same rule used by {@link java.util.Arrays#equals(float[], float[])}):
     * {@code NaN} <em>is</em> considered equal to {@code NaN}, and {@code +0.0f} is
     * <em>not</em> considered equal to {@code -0.0f}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix m1 = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * FloatMatrix m2 = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * m1.equals(m2);                                                         // returns true
     * m1.equals(FloatMatrix.wrap(new float[][] {{9.0f, 2.0f}, {3.0f, 4.0f}})); // returns false (different content)
     *
     * // floatToIntBits semantics: NaN equals NaN, but +0.0f does NOT equal -0.0f
     * FloatMatrix.wrap(new float[][] {{Float.NaN}}).equals(FloatMatrix.wrap(new float[][] {{Float.NaN}})); // returns true
     * FloatMatrix.wrap(new float[][] {{0.0f}}).equals(FloatMatrix.wrap(new float[][] {{-0.0f}}));          // returns false
     * m1.equals(null);                                                                                 // returns false
     * m1.equals("not a matrix");                                                                       // returns false
     * }</pre>
     *
     * @param obj the object to compare with (may be {@code null})
     * @return {@code true} if {@code obj} is a {@code FloatMatrix} of the same shape and content, {@code false} otherwise
     */
    @Override
    public boolean equals(final Object obj) {
        if (this == obj) {
            return true;
        }

        if (obj instanceof final FloatMatrix another) {
            if (columnCount != another.columnCount || rowCount != another.rowCount) {
                return false;
            }

            if (columnCount == 0) {
                return true;
            }

            for (int i = 0; i < rowCount; i++) {
                if (!java.util.Arrays.equals(a[i], another.a[i])) {
                    return false;
                }
            }

            return true;
        }

        return false;
    }

    /**
     * Returns a string representation of this matrix in a compact two-dimensional array format.
     * The output shows all matrix elements with rows enclosed in brackets and
     * elements separated by commas and spaces. Any zero-row matrix (including {@code 0 x 0} and
     * {@code 0 x N}) renders as {@code "[]"}.
     *
     * <p>The format is suitable for debugging and logging. For pretty-printed output
     * with each row on a separate line, use {@link #println()} instead.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.toString();            // returns "[[1.0, 2.0], [3.0, 4.0]]"
     *
     * FloatMatrix.empty().toString();                                                  // returns "[]"
     * FloatMatrix.wrap(new float[][] {{Float.NaN, Float.NEGATIVE_INFINITY}}).toString(); // returns "[[NaN, -Infinity]]"
     * }</pre>
     *
     * @return a string representation of this matrix in two-dimensional array format
     * @see #println()
     */
    @Override
    public String toString() {
        if (rowCount == 0) {
            return "[]";
        }

        final StringBuilder sb = Objectory.createStringBuilder(estimateStringCapacity(rowCount, elementCount, 8));

        try {
            sb.append('[');

            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    sb.append(", ");
                }

                final float[] row = a[i];
                sb.append('[');

                for (int j = 0; j < columnCount; j++) {
                    if (j > 0) {
                        sb.append(", ");
                    }

                    sb.append(row[j]);
                }

                sb.append(']');
            }

            sb.append(']');
            return sb.toString();
        } finally {
            Objectory.recycle(sb);
        }
    }

    /**
     * Base class for this class's stream iterators. The backing rows are passed to the constructor rather than captured by
     * an anonymous subclass: javac keeps every captured local in a hidden final field, so an iterator that read
     * {@code backingRows} directly (even only to initialize {@code rows}) kept the whole backing array reachable after it
     * cleared {@code rows} on exhaustion. A superclass constructor argument is not captured.
     */
    private abstract static class RowsBackedFloatIterator extends FloatIteratorEx {
        /** The backing rows, or {@code null} once the iterator no longer needs them. */
        float[][] rows;

        RowsBackedFloatIterator(final float[][] rows) {
            this.rows = rows;
        }
    }

    /**
     * Base class for this class's stream iterators. The backing rows are passed to the constructor rather than captured by
     * an anonymous subclass: javac keeps every captured local in a hidden final field, so an iterator that read
     * {@code backingRows} directly (even only to initialize {@code rows}) kept the whole backing array reachable after it
     * cleared {@code rows} on exhaustion. A superclass constructor argument is not captured.
     *
     * @param <T> the element type
     */
    private abstract static class RowsBackedObjIterator<T> extends ObjIteratorEx<T> {
        /** The backing rows, or {@code null} once the iterator no longer needs them. */
        float[][] rows;

        RowsBackedObjIterator(final float[][] rows) {
            this.rows = rows;
        }
    }
}
