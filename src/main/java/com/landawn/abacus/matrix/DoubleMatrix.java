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
import com.landawn.abacus.util.DoubleList;
import com.landawn.abacus.util.InternalUtil;
import com.landawn.abacus.util.N;
import com.landawn.abacus.util.Objectory;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.u.OptionalDouble;
import com.landawn.abacus.util.stream.DoubleIteratorEx;
import com.landawn.abacus.util.stream.DoubleStream;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

/**
 * Matrix implementation backed by a rectangular {@code double[][]}.
 *
 * <p>This type specializes {@link AbstractMatrix} for {@code double} values while keeping the data in
 * a validated backing array. The constructor and {@link #wrap(double[]...)} copy the outer array but
 * share its row arrays. {@link #copyOf(double[]...)}, conversions, and mapping operations do not share mutable
 * cell storage with a non-empty source; operations producing a {@code 0 x 0} primitive matrix return that
 * type's shared empty singleton (while {@link #boxed()} and {@link #mapToObj(Throwables.DoubleFunction, Class)}
 * return a typed {@link Matrix}), and {@code 0 x N} and {@code N x 0} results keep their shape.</p>
 *
 * <p>Cells introduced by growth or reshaping default to {@code 0.0d} unless an overload accepts an
 * explicit fill value.</p>
 *
 * <p><b>IEEE 754 semantics:</b> elements are IEEE 754 double-precision values. Be aware that
 * {@code NaN != NaN} under {@code ==}, that {@code +0.0} and {@code -0.0} compare equal under
 * {@code ==} but have different bit patterns, and that {@code +Infinity}/{@code -Infinity}
 * propagate through arithmetic. Equality on this matrix uses
 * {@link Double#doubleToLongBits(double)} semantics (so {@code NaN} equals {@code NaN} and
 * {@code +0.0} does <em>not</em> equal {@code -0.0}); see {@link #equals(Object)}.</p>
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
 * {@code double[][]}, or widen an integral range with {@code IntMatrix.range(...).toDoubleMatrix()} or
 * {@code LongMatrix.range(...).toDoubleMatrix()}.</p>
 *
 * @see AbstractMatrix
 * @see Matrices
 * @see IntMatrix
 * @see LongMatrix
 * @see FloatMatrix
 * @see ShortMatrix
 * @see ByteMatrix
 * @see CharMatrix
 * @see BooleanMatrix
 * @see Matrix
 */
public final class DoubleMatrix extends AbstractMatrix<double[], DoubleList, DoubleStream, Stream<DoubleStream>, DoubleMatrix> {

    /** The shared {@code 0 x 0} double matrix returned by {@link #empty()} and factories producing a {@code 0 x 0} result. */
    private static final DoubleMatrix EMPTY_DOUBLE_MATRIX = new DoubleMatrix(new double[0][0]);

    /**
     * Constructs a {@code DoubleMatrix} backed by the supplied two-dimensional array.
     *
     * <p><b>&#9888;&#65039; Shared rows:</b> The outer array is copied, but its row arrays are shared.
     * Mutating a row element through either view is visible through the other; replacing a row in the
     * caller's outer array is not. Call {@link #copy()} for independently owned rows.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * double[][] data = {{1.0, 2.0}, {3.0, 4.0}};
     * DoubleMatrix matrix = new DoubleMatrix(data);
     * matrix.rowCount();           // returns 2
     * matrix.columnCount();        // returns 2
     * data[0][0] = 9.0;
     * matrix.get(0, 0);            // returns 9.0 (backing array is shared)
     *
     * new DoubleMatrix((double[][]) null); // throws IllegalArgumentException
     *
     * new DoubleMatrix(new double[][] {{1.0, 2.0}, {3.0}}); // throws IllegalArgumentException (non-rectangular)
     * }</pre>
     *
     * @param a the two-dimensional double array to wrap, must not be {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row of {@code a} is {@code null}, or if the rows have
     *         different lengths (i.e. the array is not rectangular), or if two positions reference the same row array
     */
    public DoubleMatrix(final double[][] a) throws IllegalArgumentException {
        super(N.checkArgNotNull(a, cs.a), double.class);
    }

    /**
     * Constructs a matrix with an explicit logical column count.
     *
     * @param a the row arrays to share; must be non-null, rectangular, and identity-distinct
     * @param columnCount the non-negative logical column count
     * @throws IllegalArgumentException if {@code a} or any row is {@code null}, {@code columnCount}
     *         is negative, a row's length differs from {@code columnCount}, or two positions share a row array
     */
    DoubleMatrix(final double[][] a, final int columnCount) throws IllegalArgumentException {
        super(N.checkArgNotNull(a, cs.a), double.class, columnCount);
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
    private DoubleMatrix(final double[][] a, final int columnCount, final boolean rowsAreKnownDistinct) throws IllegalArgumentException {
        super(N.checkArgNotNull(a, cs.a), double.class, columnCount, rowsAreKnownDistinct);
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
    static DoubleMatrix wrapResult(final double[][] a, final int columnCount) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        // Every wrapResult(...) call site (here, in the sibling matrix classes, in Matrix, and in Matrices) passes
        // a freshly allocated outer array and freshly allocated rectangular rows, so outer-array cloning and per-row scanning are skipped.
        return a.length == 0 && columnCount == 0 ? EMPTY_DOUBLE_MATRIX : new DoubleMatrix(a, columnCount, true);
    }

    /**
     * Returns the shared empty {@code 0x0} matrix instance.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.empty();
     * matrix.rowCount();                                                    // returns 0
     * matrix.columnCount();                                                 // returns 0
     * matrix.isEmpty();                                                     // returns true
     * matrix.get(0, 0);                                                     // throws ArrayIndexOutOfBoundsException (no elements)
     * boolean sameSingleton = DoubleMatrix.empty() == DoubleMatrix.empty(); // true (same shared singleton)
     * }</pre>
     *
     * @return the shared empty {@code DoubleMatrix} singleton
     */
    public static DoubleMatrix empty() {
        return EMPTY_DOUBLE_MATRIX;
    }

    /**
     * Wraps the supplied two-dimensional double array as {@code DoubleMatrix}.
     *
     * <p><b>&#9888;&#65039; Shared rows:</b> For an input with at least one row, the outer array is copied while its
     * row arrays remain shared. Cell changes are visible in both directions, but later row replacement
     * in the caller's outer array is not. A zero-row input is canonicalized to the shared empty matrix.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.get(1, 1);            // returns 4.0
     * matrix.rowCount();           // returns 2
     *
     * DoubleMatrix.wrap((double[][]) null);  // throws IllegalArgumentException
     *
     * DoubleMatrix none = DoubleMatrix.wrap();
     * none.isEmpty();              // returns true (no rows supplied)
     *
     * DoubleMatrix.wrap(new double[][] {{1.0}, {2.0, 3.0}}); // throws IllegalArgumentException (non-rectangular)
     * }</pre>
     *
     * @param a the two-dimensional double array to wrap, or a zero-row array for an empty matrix; must not be {@code null}
     * @return a new {@code DoubleMatrix} sharing {@code a}'s rows, or the shared empty matrix if {@code a} has no rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row of {@code a} is {@code null}, or if the rows have
     *         different lengths (i.e. the array is not rectangular), or if two positions reference the same row array
     */
    public static DoubleMatrix wrap(final double[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);
        return a.length == 0 ? EMPTY_DOUBLE_MATRIX : new DoubleMatrix(a);
    }

    /**
     * Creates a {@code DoubleMatrix} that owns a defensive deep copy of the supplied two-dimensional array.
     *
     * <p>For an input with at least one row, unlike {@link #wrap(double[]...)}, which copies the outer array but shares the caller's rows,
     * this factory allocates a new outer array and clones every row. Subsequent modifications to {@code a} (or its rows)
     * are therefore <b>not</b> visible through the returned matrix, and vice versa. A zero-row input is canonicalized to the shared
     * empty matrix, so its outer-array identity is not retained.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * double[][] data = {{1, 2}, {3, 4}};
     * DoubleMatrix matrix = DoubleMatrix.copyOf(data);
     * data[0][0] = 10;
     * matrix.get(0, 0);                       // returns 1.0 (copy is independent)
     *
     * DoubleMatrix.copyOf((double[][]) null);            // throws IllegalArgumentException
     * DoubleMatrix.copyOf(new double[][] {{1, 2}, {3}}); // throws IllegalArgumentException (non-rectangular)
     * }</pre>
     *
     * <p>Because every row is cloned, an input that repeats the same row array is accepted here,
     * while {@code wrap(...)} would reject it.</p>
     *
     * @param a the two-dimensional double array to copy, or a zero-row array for an empty matrix; must not be {@code null}
     * @return a new {@code DoubleMatrix} backed by a deep copy of {@code a}, or the shared empty matrix if {@code a} has no rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row of {@code a} is {@code null}, or if the rows have
     *         different lengths (i.e. the array is not rectangular)
     * @see #wrap(double[]...)
     * @see #copy()
     */
    public static DoubleMatrix copyOf(final double[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_DOUBLE_MATRIX;
        }

        if (a.length == 1) {
            final double[] firstRow = a[0];

            if (firstRow == null) {
                throw new IllegalArgumentException("Row 0 cannot be null");
            }

            final int columnCount = firstRow.length;
            return wrapResult(new double[][] { columnCount == 0 ? new double[0] : firstRow.clone() }, columnCount);
        }

        // Snapshot outer array before validating so concurrent mutation of `a` cannot violate
        // the validated non-null and rectangularity invariants before rows are cloned.
        final double[][] rows = a.clone();
        final double[] firstRow = rows[0];

        if (firstRow == null) {
            throw new IllegalArgumentException("Row 0 cannot be null");
        }

        final int columnCount = firstRow.length;

        for (int i = 1, len = rows.length; i < len; i++) {
            final double[] row = rows[i];

            if (row == null) {
                throw new IllegalArgumentException("Row " + i + " cannot be null");
            }

            if (row.length != columnCount) {
                throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, columnCount, i, row.length));
            }
        }

        if (columnCount == 0) {
            for (int i = 0, len = rows.length; i < len; i++) {
                rows[i] = new double[0];
            }
        } else {
            for (int i = 0, len = rows.length; i < len; i++) {
                rows[i] = rows[i].clone();
            }
        }

        return wrapResult(rows, columnCount);
    }

    /**
     * Creates a {@code DoubleMatrix} from a two-dimensional int array by converting int values to double.
     * The widening conversion is exact: every {@code int} needs at most 31 significant bits, which fit
     * in a {@code double}'s 53-bit significand, so no precision is lost (unlike {@link #from(long[][])}).
     *
     * <p>All rows must have the same length as the first row (rectangular array required).</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.from(new int[][] {{1, 2}, {3, 4}});
     * matrix.get(0, 1);            // returns 2.0
     * matrix.get(1, 0);            // returns 3.0
     *
     * // Exact even at the int extremes:
     * DoubleMatrix extremes = DoubleMatrix.from(new int[][] {{Integer.MAX_VALUE, Integer.MIN_VALUE}});
     * extremes.get(0, 0);          // returns 2.147483647E9
     * extremes.get(0, 1);          // returns -2.147483648E9
     *
     * DoubleMatrix.from((int[][]) null); // throws IllegalArgumentException
     *
     * DoubleMatrix.from(new int[][] {{1, 2}, {3}}); // throws IllegalArgumentException (rows differ in length)
     * }</pre>
     *
     * @param a the two-dimensional int array to convert to a double matrix, or a zero-row array for an empty matrix; must not be {@code null}
     * @return a new {@code DoubleMatrix} with converted values, or the shared empty {@code DoubleMatrix} if {@code a} has no rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row is {@code null}, or if rows have different lengths (non-rectangular array)
     * @see IntMatrix#toDoubleMatrix()
     */
    public static DoubleMatrix from(final int[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_DOUBLE_MATRIX;
        }

        if (a.length == 1) {
            final int[] firstRow = a[0];

            if (firstRow == null) {
                throw new IllegalArgumentException("Row 0 cannot be null");
            }

            final int columnCount = firstRow.length;

            if (columnCount == 0) {
                return new DoubleMatrix(new double[1][0], 0, true);
            }

            final double[] row = new double[columnCount];

            if (Matrices.shouldRunInParallel(EMPTY_DOUBLE_MATRIX, columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
                Matrices.forEachBlockInParallel(1, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = firstRow[j]; // NOSONAR
                    }
                });
            } else {
                for (int j = 0; j < columnCount; j++) {
                    row[j] = firstRow[j]; // NOSONAR
                }
            }

            return new DoubleMatrix(new double[][] { row }, columnCount, true);
        }

        // Snapshot outer array before validating so concurrent mutation cannot bypass rectangularity checks.
        final int[][] rows = a.clone();
        final int[] firstRow = rows[0];

        if (firstRow == null) {
            throw new IllegalArgumentException("Row 0 cannot be null");
        }

        final int columnCount = firstRow.length;
        final int rowCount = rows.length;

        // Validate all rows have the same length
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
            return new DoubleMatrix(new double[rowCount][0], 0, true);
        }

        final double[][] c = new double[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(EMPTY_DOUBLE_MATRIX, (long) rowCount * columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final int[] aa = rows[i];
                    final double[] cc = c[i];

                    for (int j = fromCol; j < toCol; j++) {
                        cc[j] = aa[j]; // NOSONAR
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final int[] aa = rows[i];
                final double[] cc = c[i];

                for (int j = 0; j < columnCount; j++) {
                    cc[j] = aa[j]; // NOSONAR
                }
            }
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Creates a {@code DoubleMatrix} from a two-dimensional long array by converting long values to double.
     *
     * <p>All rows must have the same length as the first row (rectangular array required).</p>
     *
     * <p><b>&#9888;&#65039; Precision:</b> Long values that require more than 53 bits of precision may lose precision when
     * converted to double, since a double has 53 bits of significand precision (52 stored fraction bits
     * plus an implicit leading bit for normal values). For example,
     * {@code Long.MAX_VALUE} (9223372036854775807) cannot be represented exactly as a double.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.from(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.get(1, 0);            // returns 3.0
     * matrix.get(0, 1);            // returns 2.0
     *
     * DoubleMatrix.from((long[][]) null); // throws IllegalArgumentException
     *
     * // Precision loss for values requiring more than 53 bits of precision:
     * DoubleMatrix big = DoubleMatrix.from(new long[][] {{Long.MAX_VALUE}});
     * big.get(0, 0);               // returns 9.223372036854776E18 (not exact)
     *
     * DoubleMatrix.from(new long[][] {{1L}, {2L, 3L}}); // throws IllegalArgumentException (rows differ in length)
     * }</pre>
     *
     * @param a the two-dimensional long array to convert to a double matrix, or a zero-row array for an empty matrix; must not be {@code null}
     * @return a new {@code DoubleMatrix} with converted values, or the shared empty {@code DoubleMatrix} if {@code a} has no rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row is {@code null}, or if rows have different lengths (non-rectangular array)
     * @see LongMatrix#toDoubleMatrix()
     */
    public static DoubleMatrix from(final long[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_DOUBLE_MATRIX;
        }

        if (a.length == 1) {
            final long[] firstRow = a[0];

            if (firstRow == null) {
                throw new IllegalArgumentException("Row 0 cannot be null");
            }

            final int columnCount = firstRow.length;

            if (columnCount == 0) {
                return new DoubleMatrix(new double[1][0], 0, true);
            }

            final double[] row = new double[columnCount];

            if (Matrices.shouldRunInParallel(EMPTY_DOUBLE_MATRIX, columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
                Matrices.forEachBlockInParallel(1, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = firstRow[j]; // NOSONAR
                    }
                });
            } else {
                for (int j = 0; j < columnCount; j++) {
                    row[j] = firstRow[j]; // NOSONAR
                }
            }

            return new DoubleMatrix(new double[][] { row }, columnCount, true);
        }

        // Snapshot outer array before validating so concurrent mutation cannot bypass rectangularity checks.
        final long[][] rows = a.clone();
        final long[] firstRow = rows[0];

        if (firstRow == null) {
            throw new IllegalArgumentException("Row 0 cannot be null");
        }

        final int columnCount = firstRow.length;
        final int rowCount = rows.length;

        // Validate all rows have the same length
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
            return new DoubleMatrix(new double[rowCount][0], 0, true);
        }

        final double[][] c = new double[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(EMPTY_DOUBLE_MATRIX, (long) rowCount * columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] aa = rows[i];
                    final double[] cc = c[i];

                    for (int j = fromCol; j < toCol; j++) {
                        cc[j] = aa[j]; // NOSONAR
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final long[] aa = rows[i];
                final double[] cc = c[i];

                for (int j = 0; j < columnCount; j++) {
                    cc[j] = aa[j]; // NOSONAR
                }
            }
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Creates a {@code DoubleMatrix} from a two-dimensional float array by widening float values to double.
     * The widening conversion is exact for finite values, {@code NaN}, and {@code +/-Infinity};
     * no precision is lost since every {@code float} is representable as a {@code double}.
     *
     * <p>All rows must have the same length as the first row (rectangular array required).</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.from(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.get(1, 1);            // returns 4.0
     * matrix.get(0, 0);            // returns 1.0
     *
     * DoubleMatrix.from((float[][]) null); // throws IllegalArgumentException
     *
     * // Special float values widen exactly:
     * DoubleMatrix special = DoubleMatrix.from(new float[][] {{Float.NaN, Float.POSITIVE_INFINITY}});
     * Double.isNaN(special.get(0, 0));                                                   // returns true
     * boolean positiveInfinityPreserved = special.get(0, 1) == Double.POSITIVE_INFINITY; // true
     *
     * DoubleMatrix.from(new float[][] {{1.0f}, {2.0f, 3.0f}}); // throws IllegalArgumentException (rows differ in length)
     * }</pre>
     *
     * @param a the two-dimensional float array to convert to a double matrix, or a zero-row array for an empty matrix; must not be {@code null}
     * @return a new {@code DoubleMatrix} with converted values, or the shared empty {@code DoubleMatrix} if {@code a} has no rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row is {@code null}, or if rows have different lengths (non-rectangular array)
     * @see FloatMatrix#toDoubleMatrix()
     */
    public static DoubleMatrix from(final float[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_DOUBLE_MATRIX;
        }

        if (a.length == 1) {
            final float[] firstRow = a[0];

            if (firstRow == null) {
                throw new IllegalArgumentException("Row 0 cannot be null");
            }

            final int columnCount = firstRow.length;

            if (columnCount == 0) {
                return new DoubleMatrix(new double[1][0], 0, true);
            }

            final double[] row = new double[columnCount];

            if (Matrices.shouldRunInParallel(EMPTY_DOUBLE_MATRIX, columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
                Matrices.forEachBlockInParallel(1, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = firstRow[j]; // NOSONAR
                    }
                });
            } else {
                for (int j = 0; j < columnCount; j++) {
                    row[j] = firstRow[j]; // NOSONAR
                }
            }

            return new DoubleMatrix(new double[][] { row }, columnCount, true);
        }

        // Snapshot outer array before validating so concurrent mutation cannot bypass rectangularity checks.
        final float[][] rows = a.clone();
        final float[] firstRow = rows[0];

        if (firstRow == null) {
            throw new IllegalArgumentException("Row 0 cannot be null");
        }

        final int columnCount = firstRow.length;
        final int rowCount = rows.length;

        // Validate all rows have the same length
        for (int i = 1; i < rowCount; i++) {
            final float[] row = rows[i];

            if (row == null) {
                throw new IllegalArgumentException("Row " + i + " cannot be null");
            }

            if (row.length != columnCount) {
                throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, columnCount, i, row.length));
            }
        }

        if (columnCount == 0) {
            return new DoubleMatrix(new double[rowCount][0], 0, true);
        }

        final double[][] c = new double[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(EMPTY_DOUBLE_MATRIX, (long) rowCount * columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] aa = rows[i];
                    final double[] cc = c[i];

                    for (int j = fromCol; j < toCol; j++) {
                        cc[j] = aa[j]; // NOSONAR
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final float[] aa = rows[i];
                final double[] cc = c[i];

                for (int j = 0; j < columnCount; j++) {
                    cc[j] = aa[j]; // NOSONAR
                }
            }
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Creates a new {@code 1 x columnCount} matrix filled with random double values
     * uniformly distributed in {@code [0.0, 1.0)}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.randomRow(5);
     * matrix.rowCount();                                                                    // returns 1
     * matrix.columnCount();                                                                 // returns 5
     * boolean firstValueInUnitInterval = matrix.get(0, 0) >= 0.0 && matrix.get(0, 0) < 1.0; // true
     *
     * DoubleMatrix.randomRow(0).columnCount(); // returns 0 (empty row)
     * DoubleMatrix.randomRow(-1);              // throws IllegalArgumentException (negative columnCount)
     * }</pre>
     *
     * @param columnCount the number of columns in the new matrix
     * @return a new {@code DoubleMatrix} of dimensions {@code 1 x columnCount} filled with random values in {@code [0.0, 1.0)}
     * @throws IllegalArgumentException if {@code columnCount} is negative
     * @see #random(int, int)
     */
    public static DoubleMatrix randomRow(final int columnCount) throws IllegalArgumentException {
        return randomRow(columnCount, defaultRandomGenerator());
    }

    /**
     * Creates a new {@code 1 x columnCount} matrix filled with random double values uniformly
     * distributed in {@code [0.0, 1.0)} via {@link RandomGenerator#nextDouble()} using the
     * caller-supplied random source. Supplying a fixed-seed source makes generation reproducible.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.randomRow(3, new java.util.Random(42L));
     * matrix.rowCount();                                                                    // returns 1
     * matrix.columnCount();                                                                 // returns 3
     * boolean firstValueInUnitInterval = matrix.get(0, 0) >= 0.0 && matrix.get(0, 0) < 1.0; // true
     *
     * DoubleMatrix.randomRow(0, new java.util.Random(42L)).columnCount(); // returns 0 (1 x 0 matrix)
     * DoubleMatrix.randomRow(-1, new java.util.Random(42L));              // throws IllegalArgumentException
     * DoubleMatrix.randomRow(3, null);                                    // throws IllegalArgumentException
     * }</pre>
     *
     * @param columnCount the number of columns; must be non-negative
     * @param randomGenerator the random source; must not be {@code null}
     * @return a new {@code 1 x columnCount} {@code DoubleMatrix} filled with random values in {@code [0.0, 1.0)}
     * @throws IllegalArgumentException if {@code columnCount} is negative, or if {@code randomGenerator} is {@code null}
     * @throws RuntimeException if {@code randomGenerator} throws while generating a matrix element
     * @see #randomRow(int)
     * @see #random(int, int, RandomGenerator)
     */
    public static DoubleMatrix randomRow(final int columnCount, final RandomGenerator randomGenerator) throws IllegalArgumentException, RuntimeException {
        return random(1, columnCount, randomGenerator);
    }

    /**
     * Creates a new matrix of the specified dimensions filled with random double values
     * uniformly distributed in {@code [0.0, 1.0)}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.random(2, 3);
     * matrix.rowCount();                                                                      // returns 2
     * matrix.columnCount();                                                                   // returns 3
     * boolean sampledValueInUnitInterval = matrix.get(1, 2) >= 0.0 && matrix.get(1, 2) < 1.0; // true
     *
     * DoubleMatrix.random(0, 0).isEmpty(); // returns true
     * DoubleMatrix.random(-1, 3);          // throws IllegalArgumentException (negative rowCount)
     * }</pre>
     *
     * @param rowCount the number of rows in the new matrix
     * @param columnCount the number of columns in the new matrix
     * @return a new {@code DoubleMatrix} of dimensions {@code rowCount x columnCount} filled with random values in {@code [0.0, 1.0)},
     *         or the shared {@link #empty()} singleton when both dimensions are {@code 0}
     * @throws IllegalArgumentException if {@code rowCount} or {@code columnCount} is negative
     * @see #random(int, int, RandomGenerator)
     * @see #randomRow(int)
     */
    public static DoubleMatrix random(final int rowCount, final int columnCount) throws IllegalArgumentException {
        return random(rowCount, columnCount, defaultRandomGenerator());
    }

    /**
     * Creates a new {@code rowCount x columnCount} matrix filled with random double values uniformly
     * distributed in {@code [0.0, 1.0)} via {@link RandomGenerator#nextDouble()} using the
     * caller-supplied random source. The source is consumed once per cell in row-major order, so a
     * fixed seed reproduces the matrix. A {@code 0 x 0} request returns the shared {@link #empty()}
     * singleton, while {@code 0 x N} and {@code N x 0} requests return a new matrix keeping that shape;
     * none of these consume the generator.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.random(2, 3, new java.util.Random(42L));
     * matrix.rowCount();                                                                      // returns 2
     * matrix.columnCount();                                                                   // returns 3
     * boolean sampledValueInUnitInterval = matrix.get(1, 2) >= 0.0 && matrix.get(1, 2) < 1.0; // true
     *
     * boolean sharedEmpty = DoubleMatrix.random(0, 0, new java.util.Random(42L)) == DoubleMatrix.empty(); // true (0x0 singleton)
     * DoubleMatrix.random(-1, 3, new java.util.Random(42L));                        // throws IllegalArgumentException
     * DoubleMatrix.random(2, 3, null);                                              // throws IllegalArgumentException
     * }</pre>
     *
     * @param rowCount the number of rows; must be non-negative
     * @param columnCount the number of columns; must be non-negative
     * @param randomGenerator the random source; must not be {@code null}
     * @return a new {@code rowCount x columnCount} {@code DoubleMatrix} filled with random values in
     *         {@code [0.0, 1.0)} (preserving {@code 0 x N} and {@code N x 0} shapes without consuming the generator),
     *         or the shared {@link #empty()} singleton when both dimensions are {@code 0}
     * @throws IllegalArgumentException if {@code rowCount} or {@code columnCount} is negative,
     *         or if {@code randomGenerator} is {@code null}
     * @throws RuntimeException if {@code randomGenerator} throws while generating a matrix element
     * @see #random(int, int)
     * @see #randomRow(int, RandomGenerator)
     */
    public static DoubleMatrix random(final int rowCount, final int columnCount, final RandomGenerator randomGenerator)
            throws IllegalArgumentException, RuntimeException {
        N.checkArgument(rowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.rowCount, rowCount);
        N.checkArgument(columnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.columnCount, columnCount);
        N.checkArgNotNull(randomGenerator, cs.randomGenerator);

        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_DOUBLE_MATRIX;
        }

        final double[][] a = new double[rowCount][columnCount];

        if (rowCount == 0 || columnCount == 0) {
            return wrapResult(a, columnCount);
        }

        for (final double[] ea : a) {
            for (int i = 0; i < columnCount; i++) {
                ea[i] = randomGenerator.nextDouble();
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
     * DoubleMatrix matrix = DoubleMatrix.ofMainDiagonal(new double[] {1.0, 2.0, 3.0});
     * // Creates 3x3 matrix:
     * // [[1.0, 0.0, 0.0],
     * //  [0.0, 2.0, 0.0],
     * //  [0.0, 0.0, 3.0]]
     * matrix.get(1, 1);                                       // returns 2.0
     * matrix.get(0, 1);                                       // returns 0.0 (off-diagonal)
     *
     * DoubleMatrix.ofMainDiagonal(new double[] {5.0}).get(0, 0); // returns 5.0 (1x1 matrix)
     * DoubleMatrix.ofMainDiagonal(null);                         // throws IllegalArgumentException (null array)
     * DoubleMatrix.ofMainDiagonal(new double[0]).isEmpty();      // returns true
     * }</pre>
     *
     * @param mainDiagonal the array of main-diagonal elements; must not be {@code null}, but may be empty
     * @return a new {@code n x n} {@code DoubleMatrix} (where {@code n = mainDiagonal.length}) with
     *         the supplied values on the main diagonal and {@code 0.0} elsewhere; the shared empty
     *         matrix if {@code mainDiagonal} is empty
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null}
     * @see #ofAntiDiagonal(double[])
     * @see #ofDiagonals(double[], double[])
     */
    public static DoubleMatrix ofMainDiagonal(final double[] mainDiagonal) throws IllegalArgumentException {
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
     * DoubleMatrix matrix = DoubleMatrix.ofAntiDiagonal(new double[] {1.0, 2.0, 3.0});
     * // Creates 3x3 matrix:
     * // [[0.0, 0.0, 1.0],
     * //  [0.0, 2.0, 0.0],
     * //  [3.0, 0.0, 0.0]]
     * matrix.get(0, 2);                                       // returns 1.0
     * matrix.get(0, 0);                                       // returns 0.0 (off anti-diagonal)
     *
     * DoubleMatrix.ofAntiDiagonal(new double[] {5.0}).get(0, 0); // returns 5.0 (1x1 matrix)
     * DoubleMatrix.ofAntiDiagonal(null);                         // throws IllegalArgumentException (null array)
     * DoubleMatrix.ofAntiDiagonal(new double[0]).isEmpty();      // returns true
     * }</pre>
     *
     * @param antiDiagonal the array of anti-diagonal elements; must not be {@code null}, but may be empty
     * @return a new {@code n x n} {@code DoubleMatrix} (where {@code n = antiDiagonal.length}) with
     *         the supplied values on the anti-diagonal and {@code 0.0} elsewhere; the shared empty
     *         matrix if {@code antiDiagonal} is empty
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null}
     * @see #ofMainDiagonal(double[])
     * @see #ofDiagonals(double[], double[])
     */
    public static DoubleMatrix ofAntiDiagonal(final double[] antiDiagonal) throws IllegalArgumentException {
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
     * DoubleMatrix matrix = DoubleMatrix.ofDiagonals(new double[] {1.0, 2.0, 3.0}, new double[] {4.0, 5.0, 6.0});
     * // Creates 3x3 matrix with both diagonals set:
     * //   {1.0, 0.0, 4.0},
     * //   {0.0, 2.0, 0.0},
     * //   {6.0, 0.0, 3.0}
     * matrix.get(0, 0);    // returns 1.0 (main diagonal)
     * matrix.get(0, 2);    // returns 4.0 (anti-diagonal)
     *
     * // Odd-sized center: main diagonal wins over anti-diagonal at the shared cell (1,1)
     * DoubleMatrix.ofDiagonals(new double[] {1.0, 2.0, 3.0}, new double[] {7.0, 8.0, 9.0}).get(1, 1); // returns 2.0
     * DoubleMatrix.ofDiagonals(null, null);                                                           // throws IllegalArgumentException (both null)
     * DoubleMatrix.ofDiagonals(new double[] {1.0}, new double[] {1.0, 2.0});                          // throws IllegalArgumentException (length mismatch)
     * }</pre>
     *
     * @param mainDiagonal the array of main diagonal elements; may be {@code null} if {@code antiDiagonal} is non-{@code null};
     *        may be empty
     * @param antiDiagonal the array of anti-diagonal elements; may be {@code null} if {@code mainDiagonal} is non-{@code null};
     *        may be empty
     * @return a square matrix with the specified diagonals, or the shared empty matrix when both supplied diagonals are empty or one is {@code null} and the other is empty
     * @throws IllegalArgumentException if both {@code mainDiagonal} and {@code antiDiagonal} are {@code null}, or if both arrays are non-empty and have different lengths
     * @see #ofMainDiagonal(double[])
     * @see #ofAntiDiagonal(double[])
     */
    public static DoubleMatrix ofDiagonals(final double[] mainDiagonal, final double[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgument(mainDiagonal != null || antiDiagonal != null, "Both '{}' and '{}' cannot be null", cs.mainDiagonal, cs.antiDiagonal);

        N.checkArgument(N.isEmpty(mainDiagonal) || N.isEmpty(antiDiagonal) || mainDiagonal.length == antiDiagonal.length,
                "The lengths of 'mainDiagonal' and 'antiDiagonal' must be the same: mainDiagonal length={}, antiDiagonal length={}", N.len(mainDiagonal),
                N.len(antiDiagonal));

        final boolean hasMain = N.notEmpty(mainDiagonal);
        final boolean hasAnti = N.notEmpty(antiDiagonal);

        if (!hasMain && !hasAnti) {
            return EMPTY_DOUBLE_MATRIX;
        }

        final int len = hasMain ? mainDiagonal.length : antiDiagonal.length;
        final double[][] result = new double[len][len];

        if (hasMain && hasAnti) {
            for (int i = 0, j = len - 1; i < len; i++, j--) {
                final double[] row = result[i];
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
     * Converts a boxed {@code Matrix<Double>} to a primitive {@code DoubleMatrix}. This conversion
     * improves memory efficiency and performance when working with large matrices.
     * {@code null} elements in the input matrix are converted to {@code 0.0}.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Double> boxed = Matrix.wrap(Double.class, new Double[][] {{1.0, 2.0}, {3.0, null}});
     * DoubleMatrix primitive = DoubleMatrix.unbox(boxed);
     * primitive.get(0, 1);         // returns 2.0
     * primitive.get(1, 1);         // returns 0.0 (null became 0.0)
     *
     * DoubleMatrix emptyResult = DoubleMatrix.unbox(Matrix.empty(Double.class));
     * emptyResult.isEmpty();       // returns true
     *
     * DoubleMatrix.unbox((Matrix<Double>) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param x the boxed {@code Matrix<Double>} to convert; must not be {@code null}
     * @return a new {@code DoubleMatrix} with primitive double values, with the same shape as {@code x}
     *         ({@code null} elements become {@code 0.0})
     * @throws IllegalArgumentException if {@code x} is {@code null}
     * @see #boxed()
     */
    public static DoubleMatrix unbox(final Matrix<Double> x) throws IllegalArgumentException {
        N.checkArgNotNull(x, cs.x);

        final int rowCount = x.rowCount;
        final int columnCount = x.columnCount;

        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_DOUBLE_MATRIX;
        }

        final double[][] c = new double[rowCount][columnCount];

        if (rowCount == 0 || columnCount == 0) {
            return wrapResult(c, columnCount);
        }

        final Object[][] src = x.a;

        if (Matrices.shouldRunInParallel(x, x.elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final Object[] srcRow = src[i];
                    final double[] dstRow = c[i];

                    for (int j = fromCol; j < toCol; j++) {
                        final Object value = srcRow[j];
                        dstRow[j] = value == null ? 0d : (Double) value;
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final Object[] srcRow = src[i];
                final double[] dstRow = c[i];

                for (int j = 0; j < columnCount; j++) {
                    final Object value = srcRow[j];
                    dstRow[j] = value == null ? 0d : (Double) value;
                }
            }
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Returns the element at the specified row and column indices.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.get(0, 1);    // returns 2.0
     * matrix.get(1, 0);    // returns 3.0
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
    public double get(final int rowIndex, final int columnIndex) throws ArrayIndexOutOfBoundsException {
        return a[rowIndex][columnIndex];
    }

    /**
     * Returns the element at the specified point.
     * This is a convenience method that accepts a Point object instead of separate row and column indices.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.get(Point.of(0, 1));   // returns 2.0
     * matrix.get(Point.of(1, 0));   // returns 3.0
     *
     * matrix.get(Point.of(5, 0));   // throws ArrayIndexOutOfBoundsException (out of range)
     * matrix.get((Point) null);     // throws IllegalArgumentException (null point)
     * }</pre>
     *
     * @param point the point containing row and column indices (must not be {@code null})
     * @return the double element at the specified point
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)},
     *         or {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #get(int, int)
     */
    public double get(final Point point) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        return a[point.rowIndex()][point.columnIndex()];
    }

    /**
     * Sets the element at the specified row and column indices.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.set(0, 1, 9.0);
     * matrix.get(0, 1);              // returns 9.0 (value updated)
     *
     * matrix.set(1, 0, Double.NaN);
     * Double.isNaN(matrix.get(1, 0)); // returns true
     * matrix.set(5, 0, 1.0);          // throws ArrayIndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @param value the new value to set at the specified position
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public void set(final int rowIndex, final int columnIndex, final double value) throws ArrayIndexOutOfBoundsException {
        a[rowIndex][columnIndex] = value;
    }

    /**
     * Sets the element at the specified point to the given value.
     * This is a convenience method that accepts a Point object instead of separate row and column indices.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.set(Point.of(0, 1), 9.0);
     * matrix.get(Point.of(0, 1));       // returns 9.0 (value updated)
     *
     * matrix.set(Point.of(5, 0), 1.0); // throws ArrayIndexOutOfBoundsException (out of range)
     * matrix.set((Point) null, 1.0);   // throws IllegalArgumentException (null point)
     * }</pre>
     *
     * @param point the point containing row and column indices (must not be {@code null})
     * @param value the new double value to set at the specified point
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)},
     *         or {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #set(int, int, double)
     */
    public void set(final Point point, final double value) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        a[point.rowIndex()][point.columnIndex()] = value;
    }

    /**
     * Returns the element directly above the specified position, or an empty {@link OptionalDouble}
     * if the position is on the top edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalDouble} is returned for the top
     * row instead of an out-of-bounds exception.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.valueAbove(1, 0).getAsDouble();  // returns 1.0
     * matrix.valueAbove(1, 1).getAsDouble();  // returns 2.0
     *
     * matrix.valueAbove(0, 0).isPresent();    // returns false (top row, no cell above)
     * matrix.valueAbove(2, 0);                // throws IndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalDouble} containing the element at position {@code (rowIndex - 1, columnIndex)},
     *         or empty if {@code rowIndex == 0}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalDouble valueAbove(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == 0 ? OptionalDouble.empty() : OptionalDouble.of(a[rowIndex - 1][columnIndex]);
    }

    /**
     * Returns the element directly below the specified position, or an empty {@link OptionalDouble}
     * if the position is on the bottom edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalDouble} is returned for the
     * bottom row instead of an out-of-bounds exception.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.valueBelow(0, 0).getAsDouble();  // returns 3.0
     * matrix.valueBelow(0, 1).getAsDouble();  // returns 4.0
     *
     * matrix.valueBelow(1, 0).isPresent();    // returns false (bottom row, no cell below)
     * matrix.valueBelow(2, 0);                // throws IndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalDouble} containing the element at position {@code (rowIndex + 1, columnIndex)},
     *         or empty if {@code rowIndex == rowCount - 1}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalDouble valueBelow(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == rowCount - 1 ? OptionalDouble.empty() : OptionalDouble.of(a[rowIndex + 1][columnIndex]);
    }

    /**
     * Returns the element directly to the left of the specified position, or an empty
     * {@link OptionalDouble} if the position is on the leftmost edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalDouble} is returned for the
     * leftmost column instead of an out-of-bounds exception.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.valueLeft(0, 1).getAsDouble();   // returns 1.0
     * matrix.valueLeft(1, 1).getAsDouble();   // returns 3.0
     *
     * matrix.valueLeft(0, 0).isPresent();     // returns false (leftmost column, no cell to the left)
     * matrix.valueLeft(0, 2);                 // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalDouble} containing the element at position {@code (rowIndex, columnIndex - 1)},
     *         or empty if {@code columnIndex == 0}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalDouble valueLeft(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == 0 ? OptionalDouble.empty() : OptionalDouble.of(a[rowIndex][columnIndex - 1]);
    }

    /**
     * Returns the element directly to the right of the specified position, or an empty
     * {@link OptionalDouble} if the position is on the rightmost edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalDouble} is returned for the
     * rightmost column instead of an out-of-bounds exception.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.valueRight(0, 0).getAsDouble();  // returns 2.0
     * matrix.valueRight(1, 0).getAsDouble();  // returns 4.0
     *
     * matrix.valueRight(0, 1).isPresent();    // returns false (rightmost column, no cell to the right)
     * matrix.valueRight(0, 2);                // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalDouble} containing the element at position {@code (rowIndex, columnIndex + 1)},
     *         or empty if {@code columnIndex == columnCount - 1}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalDouble valueRight(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == columnCount - 1 ? OptionalDouble.empty() : OptionalDouble.of(a[rowIndex][columnIndex + 1]);
    }

    /**
     * Returns the specified row as a live reference to the underlying {@code double[]} storage.
     *
     * <p><b>&#9888;&#65039; Live view:</b> This method returns the internal array, not a copy. Modifications to the
     * returned array will affect the matrix and vice versa. Use {@link #rowCopy(int)} if you need
     * an independent copy.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}, {4.0, 5.0, 6.0}});
     * matrix.rowView(0);                      // returns [1.0, 2.0, 3.0]
     * matrix.rowView(1);                      // returns [4.0, 5.0, 6.0]
     *
     * double[] firstRow = matrix.rowView(0);
     * firstRow[0] = 99.0;
     * matrix.get(0, 0);                       // returns 99.0 (live view is shared)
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
    public double[] rowView(final int rowIndex) throws IndexOutOfBoundsException {
        checkRowIndex(rowIndex);

        return a[rowIndex];
    }

    /**
     * Returns a defensive copy of the specified row as a new {@code double[]}.
     * Changes to the returned array do not affect this matrix and vice versa.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}, {4.0, 5.0, 6.0}});
     * matrix.rowCopy(0);                      // returns [1.0, 2.0, 3.0]
     * matrix.rowCopy(1);                      // returns [4.0, 5.0, 6.0]
     *
     * double[] firstRow = matrix.rowCopy(0);
     * firstRow[0] = 99.0;
     * matrix.get(0, 0);                       // returns 1.0 (copy is independent)
     *
     * matrix.rowCopy(-1);                     // throws IndexOutOfBoundsException
     * matrix.rowCopy(2);                      // throws IndexOutOfBoundsException (rowIndex >= rowCount)
     * }</pre>
     *
     * @param rowIndex the index of the row to retrieve (0-based)
     * @return a new double array of length {@code columnCount} containing the values of the specified row
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @see #rowView(int)
     * @see #columnCopy(int)
     */
    @Override
    public double[] rowCopy(final int rowIndex) throws IndexOutOfBoundsException {
        checkRowIndex(rowIndex);

        return a[rowIndex].clone();
    }

    /**
     * Returns a defensive copy of the specified column as a new {@code double[]}.
     *
     * <p>Unlike {@link #rowView(int)}, this method always returns a new array copy since
     * columns are not stored contiguously in memory. Modifications to the returned array
     * will not affect the matrix.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}, {4.0, 5.0, 6.0}});
     * matrix.columnCopy(0);                   // returns [1.0, 4.0]
     * matrix.columnCopy(2);                   // returns [3.0, 6.0]
     *
     * double[] firstColumn = matrix.columnCopy(0);
     * firstColumn[0] = 99.0;
     * matrix.get(0, 0);                       // returns 1.0 (copy is independent)
     *
     * matrix.columnCopy(-1);                  // throws IndexOutOfBoundsException
     * matrix.columnCopy(3);                   // throws IndexOutOfBoundsException (columnIndex >= columnCount)
     * }</pre>
     *
     * @param columnIndex the index of the column to retrieve (0-based)
     * @return a new double array of length {@code rowCount} containing the values of the specified column
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @see #rowCopy(int)
     * @see #rowView(int)
     */
    @Override
    public double[] columnCopy(final int columnIndex) throws IndexOutOfBoundsException {
        checkColumnIndex(columnIndex);

        final double[] c = new double[rowCount];

        for (int i = 0; i < rowCount; i++) {
            c[i] = a[i][columnIndex];
        }

        return c;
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}, {4.0, 5.0, 6.0}});
     * matrix.setRow(0, new double[] {7.0, 8.0, 9.0});
     * matrix.get(0, 0);                              // returns 7.0
     * matrix.get(0, 2);                              // returns 9.0
     *
     * matrix.setRow(0, new double[] {1.0, 2.0});       // throws IllegalArgumentException (length != columnCount)
     * matrix.setRow(5, new double[] {1.0, 2.0, 3.0});  // throws IndexOutOfBoundsException (row out of range)
     * matrix.setRow(0, (double[]) null);               // throws IllegalArgumentException
     * }</pre>
     *
     * @param rowIndex the index of the row to set (0-based)
     * @param row the array of values to copy into the row; must have length equal to the number of columns
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @throws IllegalArgumentException if {@code row} is {@code null} or if {@code row.length != columnCount}
     */
    public void setRow(final int rowIndex, final double[] row) throws IndexOutOfBoundsException, IllegalArgumentException {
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
     * <p>The supplied array may be one of this matrix's live backing rows (for example a value returned
     * by {@link #rowView(int)}); the values read are still the ones in place when this method was called.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}, {4.0, 5.0, 6.0}});
     * matrix.setColumn(0, new double[] {7.0, 8.0});
     * matrix.get(0, 0);                              // returns 7.0
     * matrix.get(1, 0);                              // returns 8.0
     *
     * matrix.setColumn(0, new double[] {1.0});       // throws IllegalArgumentException (length != rowCount)
     * matrix.setColumn(5, new double[] {1.0, 2.0});  // throws IndexOutOfBoundsException (column out of range)
     * matrix.setColumn(0, (double[]) null);          // throws IllegalArgumentException
     * }</pre>
     *
     * @param columnIndex the index of the column to set (0-based)
     * @param column the array of values to copy into the column; must have length equal to the number of rows
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @throws IllegalArgumentException if {@code column} is {@code null} or if {@code column.length != rowCount}
     */
    public void setColumn(final int columnIndex, final double[] column) throws IndexOutOfBoundsException, IllegalArgumentException {
        checkColumnIndex(columnIndex);
        N.checkArgNotNull(column, cs.column);
        N.checkArgument(column.length == rowCount, MSG_COLUMN_LENGTH_MISMATCH, rowCount, column.length);

        if (rowCount == columnCount) {
            // Aliasing is only possible when column.length == columnCount (square matrix). If column aliases some
            // backing row a[r], writing a[r][columnIndex] can only clobber column[columnIndex], which matters only when
            // r < columnIndex (it is read afterward).
            // Saving column[columnIndex] up front and writing a[columnIndex][columnIndex] afterward handles all cases in O(1).
            final double saved = column[columnIndex];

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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}, {4.0, 5.0, 6.0}});
     * matrix.updateRow(0, x -> x * 2);   // matrix row 0 is now [2.0, 4.0, 6.0]
     * matrix.get(0, 1);                  // returns 4.0
     * matrix.get(1, 0);                  // returns 4.0 (row 1 unchanged)
     *
     * matrix.updateRow(0, x -> x / 0.0);                                                 // row 0 becomes Infinity values
     * boolean rowValueIsPositiveInfinity = matrix.get(0, 0) == Double.POSITIVE_INFINITY; // true
     * matrix.updateRow(5, x -> x);                                                       // throws IndexOutOfBoundsException (row out of range)
     * matrix.updateRow(0, null);                                                         // throws IllegalArgumentException (operator is null)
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
    public <E extends Exception> void updateRow(final int rowIndex, final Throwables.DoubleUnaryOperator<E> operator)
            throws IndexOutOfBoundsException, IllegalArgumentException, E {
        checkRowIndex(rowIndex);
        N.checkArgNotNull(operator, cs.operator);

        final double[] row = a[rowIndex];

        for (int i = 0; i < columnCount; i++) {
            row[i] = operator.applyAsDouble(row[i]);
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}, {5.0, 6.0}});
     * matrix.updateColumn(0, x -> x + 10.0);   // column 0 becomes [11.0, 13.0, 15.0]
     * matrix.get(0, 0);                        // returns 11.0
     * matrix.get(2, 0);                        // returns 15.0
     * matrix.get(0, 1);                        // returns 2.0 (column 1 unchanged)
     *
     * matrix.updateColumn(5, x -> x);          // throws IndexOutOfBoundsException (column out of range)
     * matrix.updateColumn(0, null);            // throws IllegalArgumentException (operator is null)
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
    public <E extends Exception> void updateColumn(final int columnIndex, final Throwables.DoubleUnaryOperator<E> operator)
            throws IndexOutOfBoundsException, IllegalArgumentException, E {
        checkColumnIndex(columnIndex);
        N.checkArgNotNull(operator, cs.operator);

        for (final double[] row : a) {
            row[columnIndex] = operator.applyAsDouble(row[columnIndex]);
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}, {4.0, 5.0, 6.0}, {7.0, 8.0, 9.0}});
     * matrix.mainDiagonalCopy();   // returns [1.0, 5.0, 9.0]
     *
     * DoubleMatrix.wrap(new double[][] {{5.0}}).mainDiagonalCopy();             // returns [5.0] (1x1)
     * DoubleMatrix.empty().mainDiagonalCopy();                                // returns [] (empty, square 0x0)
     * DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}}).mainDiagonalCopy();   // returns [1.0]
     * }</pre>
     *
     * @return a new double array containing a copy of the main diagonal elements
     */
    @Override
    public double[] mainDiagonalCopy() {
        final int diagonalLength = diagonalLength();
        final double[] res = new double[diagonalLength];

        for (int i = 0; i < diagonalLength; i++) {
            res[i] = a[i][i]; // NOSONAR
        }

        return res;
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.setMainDiagonal(new double[] {9.0, 8.0});
     * matrix.get(0, 0);                              // returns 9.0
     * matrix.get(1, 1);                              // returns 8.0
     * matrix.get(0, 1);                              // returns 2.0 (off-diagonal unchanged)
     *
     * matrix.setMainDiagonal(new double[] {1.0});                                             // throws IllegalArgumentException (length != min(rowCount, columnCount))
     * DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}}).setMainDiagonal(new double[] {1.0});  // supported
     * }</pre>
     *
     * @param mainDiagonal the new values for the main diagonal; must be non-{@code null} and of length {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null} or its length is not equal to {@code min(rowCount, columnCount)}
     */
    @Override
    public void setMainDiagonal(final double[] mainDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(mainDiagonal, cs.mainDiagonal);
        final int diagonalLength = diagonalLength();
        N.checkArgument(N.len(mainDiagonal) == diagonalLength, MSG_DIAGONAL_LENGTH_MISMATCH, diagonalLength, N.len(mainDiagonal));

        for (int i = 0; i < diagonalLength; i++) {
            a[i][i] = mainDiagonal[i];
        }
    }

    /**
     * Updates the values on the main diagonal (upper-left to lower-right) by applying the specified operator.
     * Rectangular matrices update {@code min(rowCount, columnCount)} elements.
     *
     * <p>The operator is applied sequentially from top to bottom (positions {@code (0, 0)} through
     * {@code (min(rowCount, columnCount) - 1, min(rowCount, columnCount) - 1)}). If the operator throws,
     * updates already completed are retained; this method does not roll them back.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.updateMainDiagonal(x -> x * x);   // squares the diagonal: (0,0)->1, (1,1)->16
     * matrix.get(0, 0);                        // returns 1.0
     * matrix.get(1, 1);                        // returns 16.0
     * matrix.get(0, 1);                        // returns 2.0 (off-diagonal unchanged)
     *
     * matrix.updateMainDiagonal(x -> x / 0.0);                                                // 1.0/0.0 -> Infinity at (0,0)
     * boolean diagonalValueIsPositiveInfinity = matrix.get(0, 0) == Double.POSITIVE_INFINITY; // true
     * matrix.updateMainDiagonal(null);                                                        // throws IllegalArgumentException (operator is null)
     * DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}}).updateMainDiagonal(x -> x);           // supported
     * }</pre>
     *
     * @param <E> the type of exception that the operator may throw
     * @param operator the operator to apply to each diagonal element; receives current element value and returns new value
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating a main-diagonal element
     */
    public <E extends Exception> void updateMainDiagonal(final Throwables.DoubleUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        final int diagonalLength = diagonalLength();

        for (int i = 0; i < diagonalLength; i++) {
            final double[] row = a[i];
            row[i] = operator.applyAsDouble(row[i]);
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}, {4.0, 5.0, 6.0}, {7.0, 8.0, 9.0}});
     * matrix.antiDiagonalCopy();   // returns [3.0, 5.0, 7.0]
     *
     * DoubleMatrix.wrap(new double[][] {{5.0}}).antiDiagonalCopy();             // returns [5.0] (1x1)
     * DoubleMatrix.empty().antiDiagonalCopy();                                // returns [] (empty, square 0x0)
     * DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}}).antiDiagonalCopy();   // returns [3.0]
     * }</pre>
     *
     * @return a new double array containing a copy of the anti-diagonal elements
     */
    @Override
    public double[] antiDiagonalCopy() {
        final int diagonalLength = diagonalLength();
        final double[] res = new double[diagonalLength];

        for (int i = 0; i < diagonalLength; i++) {
            res[i] = a[i][columnCount - i - 1];
        }

        return res;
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.setAntiDiagonal(new double[] {9.0, 8.0});
     * matrix.get(0, 1);                              // returns 9.0
     * matrix.get(1, 0);                              // returns 8.0
     * matrix.get(0, 0);                              // returns 1.0 (off anti-diagonal unchanged)
     *
     * matrix.setAntiDiagonal(new double[] {1.0});                                             // throws IllegalArgumentException (length != min(rowCount, columnCount))
     * DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}}).setAntiDiagonal(new double[] {1.0});  // supported
     * }</pre>
     *
     * @param antiDiagonal the new values for the anti-diagonal; must be non-{@code null} and of length {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null} or its length is not equal to {@code min(rowCount, columnCount)}
     */
    @Override
    public void setAntiDiagonal(final double[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);
        final int diagonalLength = diagonalLength();
        N.checkArgument(antiDiagonal.length == diagonalLength, MSG_DIAGONAL_LENGTH_MISMATCH, diagonalLength, antiDiagonal.length);

        if (columnCount == diagonalLength) {
            // Aliasing is only possible when columnCount == diagonalLength. In that case, writing row i at column
            // j = diagonalLength - 1 - i and row j at column i can only overwrite antiDiagonal[j] and antiDiagonal[i];
            // reading each symmetric pair (i, j) before writing handles any aliased backing row in O(1) with zero allocation.
            final int half = diagonalLength >>> 1;

            for (int i = 0, j = diagonalLength - 1; i < half; i++, j--) {
                final double vi = antiDiagonal[i];
                final double vj = antiDiagonal[j];
                a[i][j] = vi;
                a[j][i] = vj;
            }

            if ((diagonalLength & 1) != 0) {
                a[half][half] = antiDiagonal[half];
            }
        } else {
            final int lastCol = columnCount - 1;

            for (int i = 0; i < diagonalLength; i++) {
                a[i][lastCol - i] = antiDiagonal[i];
            }
        }
    }

    /**
     * Updates the values on the anti-diagonal (upper-right to lower-left) by applying the specified operator.
     * Rectangular matrices update {@code min(rowCount, columnCount)} elements.
     *
     * <p>The operator is applied sequentially from top to bottom (positions {@code (0, columnCount - 1)}
     * through {@code (i, columnCount - 1 - i)} for {@code i = min(rowCount, columnCount) - 1}). If the
     * operator throws, updates already completed are retained; this method does not roll them back.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.updateAntiDiagonal(x -> -x);   // negates anti-diagonal: (0,1)->-2, (1,0)->-3
     * matrix.get(0, 1);                     // returns -2.0
     * matrix.get(1, 0);                     // returns -3.0
     * matrix.get(0, 0);                     // returns 1.0 (off anti-diagonal unchanged)
     *
     * matrix.updateAntiDiagonal(x -> x / 0.0);                                                    // -2.0/0.0 -> -Infinity at (0,1)
     * boolean antiDiagonalValueIsNegativeInfinity = matrix.get(0, 1) == Double.NEGATIVE_INFINITY; // true
     * matrix.updateAntiDiagonal(null);                                                            // throws IllegalArgumentException (operator is null)
     * DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}}).updateAntiDiagonal(x -> x);               // supported
     * }</pre>
     *
     * @param <E> the type of exception that the operator may throw
     * @param operator the operator to apply to each anti-diagonal element; receives current element value and returns new value
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating an anti-diagonal element
     */
    public <E extends Exception> void updateAntiDiagonal(final Throwables.DoubleUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        final int diagonalLength = diagonalLength();

        for (int i = 0; i < diagonalLength; i++) {
            final double[] row = a[i];
            final int col = columnCount - i - 1;
            row[col] = operator.applyAsDouble(row[col]);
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.updateAll(x -> x * 2);   // matrix is now [[2.0, 4.0], [6.0, 8.0]]
     * matrix.get(0, 0);               // returns 2.0
     * matrix.get(1, 1);               // returns 8.0
     *
     * matrix.updateAll(x -> 0.0 / 0.0);           // every cell becomes NaN
     * Double.isNaN(matrix.get(0, 0));             // returns true
     * DoubleMatrix.empty().updateAll(x -> x * 2); // no-op on empty matrix (no exception)
     * }</pre>
     *
     * @param <E> the type of exception that the operator may throw
     * @param operator the operator to apply to each element; receives the current element value
     *             and returns the new value
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating a matrix element
     */
    public <E extends Exception> void updateAll(final Throwables.DoubleUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final double[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = operator.applyAsDouble(row[j]);
                    }
                }
            });
        } else {
            for (final double[] row : a) {
                for (int j = 0; j < columnCount; j++) {
                    row[j] = operator.applyAsDouble(row[j]);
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
     * mathematical formulas. The operation may be performed in parallel for large matrices. If parallelized,
     * the supplied function must be thread-safe. When this operation is not parallelized, positions are
     * processed in row-major order; when it is parallelized, the encounter order is unspecified.</p>
     *
     * <p>If evaluating the mapper throws (or returns {@code null} when unboxed), completed updates are retained;
     * this method does not roll them back. Sequential execution stops at the failing element in
     * row-major order. With parallel execution, the set of completed updates is unspecified.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{0.0, 0.0, 0.0}, {0.0, 0.0, 0.0}});
     * matrix.updateAll((i, j) -> (double) (i + j));   // matrix is now [[0.0, 1.0, 2.0], [1.0, 2.0, 3.0]]
     * matrix.get(1, 2);                               // returns 3.0
     *
     * matrix.updateAll((i, j) -> i * 10.0 + j);      // position encoding: [[0.0, 1.0, 2.0], [10.0, 11.0, 12.0]]
     * matrix.get(1, 1);                              // returns 11.0
     *
     * DoubleMatrix.empty().updateAll((i, j) -> 1.0);                                // no-op on empty matrix (no exception)
     * matrix.updateAll((Throwables.IntBiFunction<Double, RuntimeException>) null); // throws IllegalArgumentException
     * matrix.updateAll((i, j) -> (Double) null);                                   // throws NullPointerException (null auto-unboxing)
     * }</pre>
     *
     * @param <E> the type of exception that the mapper may throw
     * @param mapper the function that receives row index and column index (0-based) and returns
     *             the new value for that position; the returned {@code Double} is unboxed, so it
     *             must not be {@code null}
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while computing a value for a matrix position
     * @throws NullPointerException if {@code mapper} returns {@code null} for a matrix position
     */
    public <E extends Exception> void updateAll(final Throwables.IntBiFunction<? extends Double, E> mapper)
            throws IllegalArgumentException, E, NullPointerException {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final double[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = mapper.apply(i, j);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final double[] row = a[i];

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
     * When this operation is not parallelized, elements are tested in row-major order;
     * when it is parallelized, the encounter order is unspecified.</p>
     *
     * <p><b>Floating-point note:</b> {@code NaN} fails ordering comparisons such as {@code <},
     * {@code >}, {@code <=}, {@code >=} and is not equal to itself under {@code ==}. To match
     * {@code NaN} cells use {@link Double#isNaN(double)} (e.g. {@code x -> Double.isNaN(x)}); to
     * match {@code +/-Infinity} use {@link Double#isInfinite(double)}.</p>
     *
     * <p>If evaluating the predicate throws, completed updates are retained;
     * this method does not roll them back. Sequential execution stops at the failing element in
     * row-major order. With parallel execution, the set of completed updates is unspecified.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{-1.0, 2.0, -3.0}, {4.0, -5.0, 6.0}});
     * matrix.replaceIf(x -> x < 0, 0.0);        // matrix is now [[0.0, 2.0, 0.0], [4.0, 0.0, 6.0]]
     * matrix.get(0, 0);                         // returns 0.0
     *
     * matrix.replaceIf(x -> x > 3.0, 99.0);     // matrix is now [[0.0, 2.0, 0.0], [99.0, 0.0, 99.0]]
     * matrix.get(1, 0);                         // returns 99.0
     *
     * // NaN note: ordering comparisons fail on NaN, so use Double.isNaN to match it
     * DoubleMatrix nans = DoubleMatrix.wrap(new double[][] {{Double.NaN, 1.0}});
     * nans.replaceIf(x -> Double.isNaN(x), 0.0);   // NaN cell replaced with 0.0
     * nans.get(0, 0);                              // returns 0.0
     * matrix.replaceIf(x -> x == 0.0, Double.NaN); // matching cells set to NaN
     * Double.isNaN(matrix.get(0, 0));              // returns true
     * }</pre>
     *
     * @param <E> the type of exception that the predicate may throw
     * @param predicate the condition to test each element; elements for which this returns
     *                  {@code true} will be replaced; must not be {@code null}
     * @param newValue the value to use for replacing matching elements (may be {@code NaN},
     *                 {@code +/-Infinity}, or {@code -0.0})
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a matrix element
     */
    public <E extends Exception> void replaceIf(final Throwables.DoublePredicate<E> predicate, final double newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final double[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        if (predicate.test(row[j])) {
                            row[j] = newValue;
                        }
                    }
                }
            });
        } else {
            for (final double[] row : a) {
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
     * When this operation is not parallelized, positions are tested in row-major order;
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}, {4.0, 5.0, 6.0}, {7.0, 8.0, 9.0}});
     * matrix.replaceIf((i, j) -> i == j, 0.0);   // main diagonal -> 0: [[0,2,3],[4,0,6],[7,8,0]]
     * matrix.get(1, 1);                          // returns 0.0
     *
     * matrix.replaceIf((i, j) -> i == 0 || j == 0, 99.0);  // first row/column -> 99
     * matrix.get(0, 0);                                    // returns 99.0
     * matrix.get(2, 2);                                    // returns 0.0 (unchanged by this step)
     * DoubleMatrix.empty().replaceIf((i, j) -> true, 1.0); // no-op on empty matrix (no exception)
     * }</pre>
     *
     * @param <E> the type of exception that the predicate may throw
     * @param predicate the condition to test each position; receives row index and column index (0-based)
     *                  and returns {@code true} if the element at that position should be replaced;
     *                  must not be {@code null}
     * @param newValue the value to use for replacing at matching positions (may be {@code NaN},
     *                 {@code +/-Infinity}, or {@code -0.0})
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a matrix position
     */
    public <E extends Exception> void replaceIf(final Throwables.IntBiPredicate<E> predicate, final double newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final double[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        if (predicate.test(i, j)) {
                            row[j] = newValue;
                        }
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final double[] row = a[i];

                for (int j = 0; j < columnCount; j++) {
                    if (predicate.test(i, j)) {
                        row[j] = newValue;
                    }
                }
            }
        }
    }

    /**
     * Creates a new {@code DoubleMatrix} by applying the specified function to each element of this matrix.
     * The original matrix is not modified. Each element is transformed independently by the function,
     * and the results are collected into a new matrix with the same dimensions. The operation may be
     * performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized,
     * the encounter order is unspecified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * DoubleMatrix squared = matrix.map(d -> d * d);
     * squared.get(1, 1);                   // returns 16.0
     * matrix.get(1, 1);                    // returns 4.0 (original unchanged)
     *
     * DoubleMatrix recip = matrix.map(d -> 1.0 / d);
     * recip.get(0, 0);                     // returns 1.0
     * DoubleMatrix divZero = matrix.map(d -> d / 0.0);
     * boolean mappedValueIsPositiveInfinity = divZero.get(0, 0) == Double.POSITIVE_INFINITY; // true
     * DoubleMatrix.empty().map(d -> d).isEmpty();                                            // returns true
     * }</pre>
     *
     * @param <E> the exception type that the function may throw
     * @param mapper the mapping function to apply to each element; must not be {@code null}
     * @return a new {@code DoubleMatrix} with the mapped values (same dimensions as the original)
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while converting a matrix element
     * @see #updateAll(Throwables.DoubleUnaryOperator)
     */
    public <E extends Exception> DoubleMatrix map(final Throwables.DoubleUnaryOperator<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_DOUBLE_MATRIX : wrapResult(new double[rowCount][columnCount], columnCount);
        }

        final double[][] result = new double[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final double[] row = a[i];
                    final double[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsDouble(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final double[] row = a[i];
                final double[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = mapper.applyAsDouble(row[j]);
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Creates a new {@code IntMatrix} by applying a function that converts double values to int.
     * This operation may be executed in parallel for better performance on large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized,
     * the encounter order is unspecified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.6, 2.4}, {3.7, 4.2}});
     * IntMatrix rounded = matrix.mapToInt(d -> (int) Math.round(d));
     * rounded.get(0, 0);                   // returns 2
     * rounded.get(1, 0);                   // returns 4
     *
     * matrix.mapToInt(d -> (int) d).get(1, 1); // returns 4 (4.2 truncated toward zero)
     *
     * DoubleMatrix.empty().mapToInt(d -> (int) d).isEmpty();                    // returns true
     * matrix.mapToInt((Throwables.DoubleToIntFunction<RuntimeException>) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception that the function may throw
     * @param mapper the function to convert double values to int; must not be {@code null}
     * @return a new {@link IntMatrix} with the converted values
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while converting a matrix element
     * @see #toIntMatrix()
     */
    public <E extends Exception> IntMatrix mapToInt(final Throwables.DoubleToIntFunction<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? IntMatrix.empty() : IntMatrix.wrapResult(new int[rowCount][columnCount], columnCount);
        }

        final int[][] result = new int[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final double[] row = a[i];
                    final int[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsInt(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final double[] row = a[i];
                final int[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = mapper.applyAsInt(row[j]);
                }
            }
        }

        return IntMatrix.wrapResult(result, columnCount);
    }

    /**
     * Creates a new {@code LongMatrix} by applying a function that converts double values to long.
     * This operation may be executed in parallel for better performance on large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized,
     * the encounter order is unspecified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.6, 2.4}, {3.7, 4.2}});
     * LongMatrix rounded = matrix.mapToLong(d -> Math.round(d));
     * rounded.get(0, 0);                   // returns 2L
     * rounded.get(1, 0);                   // returns 4L
     *
     * matrix.mapToLong(d -> (long) d).get(1, 1); // returns 4L (4.2 truncated toward zero)
     *
     * DoubleMatrix.empty().mapToLong(d -> (long) d).isEmpty();                    // returns true
     * matrix.mapToLong((Throwables.DoubleToLongFunction<RuntimeException>) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception that the function may throw
     * @param mapper the function to convert double values to long; must not be {@code null}
     * @return a new {@link LongMatrix} with the converted values
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while converting a matrix element
     * @see #toLongMatrix()
     */
    public <E extends Exception> LongMatrix mapToLong(final Throwables.DoubleToLongFunction<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? LongMatrix.empty() : LongMatrix.wrapResult(new long[rowCount][columnCount], columnCount);
        }

        final long[][] result = new long[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final double[] row = a[i];
                    final long[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsLong(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final double[] row = a[i];
                final long[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = mapper.applyAsLong(row[j]);
                }
            }
        }

        return LongMatrix.wrapResult(result, columnCount);
    }

    /**
     * Creates a new object {@code Matrix} by applying the specified function to each element of this matrix.
     * The original matrix is not modified. Each {@code double} element is independently converted to an object
     * of type {@code R} by the function, and the results are collected into a new {@code Matrix} with the same dimensions.
     * The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized,
     * the encounter order is unspecified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * Matrix<String> labels = matrix.mapToObj(d -> "v" + d, String.class);
     * labels.get(0, 0);                   // returns "v1.0"
     * labels.get(1, 1);                   // returns "v4.0"
     *
     * Matrix<Integer> ints = matrix.mapToObj(d -> (int) d, Integer.class);
     * ints.get(1, 0);                                                  // returns 3
     * DoubleMatrix.empty().mapToObj(d -> "x", String.class).isEmpty(); // returns true
     * }</pre>
     *
     * @param <R> the type of elements in the resulting matrix
     * @param <E> the exception type that the function may throw
     * @param mapper the mapping function that converts each {@code double} element to type {@code R}; must not be {@code null}
     * @param targetElementType the class object representing the target element type (used for array creation);
     *        must not be {@code null} or {@code void.class}, and must have fewer than 254 array dimensions
     * @return a new {@code Matrix<R>} with the mapped values (same dimensions as the original)
     * @throws IllegalArgumentException if {@code mapper} or {@code targetElementType} is {@code null},
     *         or {@code targetElementType} is {@code void.class} or an array type with at least 254 dimensions
     * @throws E if {@code mapper} throws while converting a matrix element
     * @throws ArrayStoreException if a non-null value returned by {@code mapper} is incompatible with
     *         {@code targetElementType}, after a primitive scalar type is replaced by its wrapper type
     */
    public <R, E extends Exception> Matrix<R> mapToObj(final Throwables.DoubleFunction<? extends R, E> mapper, final Class<R> targetElementType)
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
                    final double[] row = a[i];
                    final R[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.apply(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final double[] row = a[i];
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.fill(0.0);
     * matrix.get(0, 0);              // returns 0.0
     * matrix.get(1, 1);              // returns 0.0
     *
     * DoubleMatrix ones = DoubleMatrix.wrap(new double[3][3]);
     * ones.fill(1.0);
     * ones.get(2, 2);               // returns 1.0
     * matrix.fill(Double.NaN);
     * Double.isNaN(matrix.get(0, 0)); // returns true
     * DoubleMatrix.empty().fill(1.0); // no-op on empty matrix (no exception)
     * }</pre>
     *
     * @param value the value to fill the matrix with
     */
    public void fill(final double value) {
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[3][3]);
     * matrix.copyFrom(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.get(0, 0);                              // returns 1.0
     * matrix.get(1, 1);                              // returns 4.0
     * matrix.get(2, 2);                              // returns 0.0 (outside the copied region)
     *
     * // Source larger than matrix: only the portion that fits is copied
     * DoubleMatrix small = DoubleMatrix.wrap(new double[1][1]);
     * small.copyFrom(new double[][] {{7.0, 8.0}, {9.0, 10.0}});
     * small.get(0, 0);                               // returns 7.0
     * matrix.copyFrom((double[][]) null);                // throws IllegalArgumentException (null source)
     * }</pre>
     *
     * @param source the two-dimensional array to copy values from; must not be {@code null}
     * @throws IllegalArgumentException if {@code source} is {@code null}
     * @see #copyFrom(int, int, double[][])
     */
    public void copyFrom(final double[][] source) throws IllegalArgumentException {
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[3][3]);
     * matrix.copyFrom(1, 1, new double[][] {{9.0, 8.0}, {7.0, 6.0}});
     * matrix.get(1, 1);                              // returns 9.0
     * matrix.get(2, 2);                              // returns 6.0
     * matrix.get(0, 0);                              // returns 0.0 (outside the copied region)
     *
     * matrix.copyFrom(3, 0, new double[][] {{1.0}});    // destRowIndex == rowCount: nothing copied (no exception)
     * matrix.copyFrom(-1, 0, new double[][] {{1.0}});   // throws IndexOutOfBoundsException (negative destRowIndex)
     * matrix.copyFrom(0, 0, (double[][]) null);         // throws IllegalArgumentException (null source)
     * }</pre>
     *
     * @param destRowIndex the target row index in this matrix (0-based, must satisfy {@code 0 <= destRowIndex <= rowCount})
     * @param destColumnIndex the target column index in this matrix (0-based, must satisfy {@code 0 <= destColumnIndex <= columnCount})
     * @param source the source array to copy values from; must not be {@code null}
     * @throws IndexOutOfBoundsException if {@code destRowIndex < 0} or {@code destRowIndex > rowCount},
     *         or if {@code destColumnIndex < 0} or {@code destColumnIndex > columnCount}
     * @throws IllegalArgumentException if {@code source} is {@code null}
     */
    public void copyFrom(final int destRowIndex, final int destColumnIndex, final double[][] source)
            throws IndexOutOfBoundsException, IllegalArgumentException {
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

        final double[][] sourceSnapshot = snapshotRowsIfBackingRows(source, destRowIndex, destColumnIndex);
        final int maxColumns = columnCount - destColumnIndex;

        for (int i = 0, minLen = Math.min(rowCount - destRowIndex, sourceSnapshot.length); i < minLen; i++) {
            // Bind once so a concurrent write to sourceSnapshot[i] cannot turn a non-null row into null before copying.
            final double[] srcRow = sourceSnapshot[i];

            if (srcRow != null) {
                final int copyLen = Math.min(srcRow.length, maxColumns);
                final double[] dstRow = a[i + destRowIndex];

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
     * DoubleMatrix original = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * DoubleMatrix copy = original.copy();
     * copy.get(0, 0);                       // returns 1.0
     * copy.equals(original);                // returns true
     *
     * copy.set(0, 0, 99.0);
     * original.get(0, 0);                   // returns 1.0 (original unchanged)
     * copy.get(0, 0);                       // returns 99.0 (copy modified)
     *
     * DoubleMatrix.empty().copy().isEmpty(); // returns true
     * }</pre>
     *
     * @return a copy of this matrix with full independence guarantee, or the shared {@link #empty()} instance
     *         if this matrix is {@code 0 x 0} (it has no cells to share)
     */
    @Override
    public DoubleMatrix copy() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_DOUBLE_MATRIX;
        }

        final double[][] c = new double[rowCount][];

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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}, {5.0, 6.0}});
     * DoubleMatrix subset = matrix.copyRows(1, 3);
     * subset.rowCount();                         // returns 2
     * subset.get(0, 0);                          // returns 3.0 -> {{3.0, 4.0}, {5.0, 6.0}}
     *
     * matrix.copyRows(1, 1).rowCount();              // returns 0 (empty range)
     *
     * matrix.copyRows(-1, 2);                        // throws IndexOutOfBoundsException (fromRowIndex < 0)
     * matrix.copyRows(0, 5);                         // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @return a new {@code DoubleMatrix} containing the specified rows (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} singleton if the result is {@code 0 x 0}
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     */
    @Override
    public DoubleMatrix copyRows(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        final int newRowCount = toRowIndex - fromRowIndex;

        if (newRowCount == 0 && columnCount == 0) {
            return EMPTY_DOUBLE_MATRIX;
        }

        final double[][] c = new double[newRowCount][];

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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}, {4.0, 5.0, 6.0}, {7.0, 8.0, 9.0}});
     * DoubleMatrix submatrix = matrix.copyRegion(0, 2, 1, 3);
     * submatrix.get(0, 0);                         // returns 2.0
     * submatrix.get(1, 1);                         // returns 6.0 -> {{2.0, 3.0}, {5.0, 6.0}}
     *
     * matrix.copyRegion(0, 1, 0, 1).get(0, 0);           // returns 1.0 (single-cell submatrix)
     *
     * matrix.copyRegion(0, 2, 1, 5);                     // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * matrix.copyRegion(-1, 2, 0, 2);                    // throws IndexOutOfBoundsException (fromRowIndex < 0)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a new {@code DoubleMatrix} containing the specified submatrix (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} singleton if the result is {@code 0 x 0}
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         {@code fromRowIndex > toRowIndex}, {@code fromColumnIndex < 0},
     *         {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     */
    @Override
    public DoubleMatrix copyRegion(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex)
            throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        final int newRowCount = toRowIndex - fromRowIndex;
        final int newColumnCount = toColumnIndex - fromColumnIndex;

        if (newRowCount == 0) {
            return newColumnCount == 0 ? EMPTY_DOUBLE_MATRIX : wrapResult(new double[0][newColumnCount], newColumnCount);
        }

        if (newColumnCount == 0) {
            return wrapResult(new double[newRowCount][0], 0);
        }

        final double[][] c = new double[newRowCount][];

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
     * anchored at the top-left corner of this matrix. New cells are filled with {@code 0.0}.
     *
     * <ul>
     *   <li><b>If a dimension shrinks</b> — elements beyond the new boundary are discarded
     *       (excess rows removed from the bottom, excess columns removed from the right).</li>
     *   <li><b>If a dimension grows</b> — new cells are filled with {@code 0.0}.</li>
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}, {4.0, 5.0, 6.0}, {7.0, 8.0, 9.0}});
     *
     * // Grow: both dimensions larger — new cells filled with 0.0
     * DoubleMatrix grown = matrix.resize(4, 4);
     * // Result: [[1.0, 2.0, 3.0, 0.0],
     * //          [4.0, 5.0, 6.0, 0.0],
     * //          [7.0, 8.0, 9.0, 0.0],
     * //          [0.0, 0.0, 0.0, 0.0]]
     *
     * // Truncate: both dimensions smaller — bottom rows and right columns discarded
     * DoubleMatrix truncated = matrix.resize(2, 2);
     * // Result: [[1.0, 2.0],
     * //          [4.0, 5.0]]
     *
     * // Mixed: grow rows, truncate columns
     * DoubleMatrix mixed = matrix.resize(4, 2);
     * // Result: [[1.0, 2.0],
     * //          [4.0, 5.0],
     * //          [7.0, 8.0],
     * //          [0.0, 0.0]]
     *
     * grown.get(3, 3);               // returns 0.0 (new cell)
     * truncated.rowCount();          // returns 2
     * matrix.resize(0, 0).isEmpty(); // returns true
     * matrix.resize(-1, 2);          // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the row count of the returned matrix; must be {@code >= 0}
     * @param newColumnCount the column count of the returned matrix; must be {@code >= 0}
     * @return a new {@code DoubleMatrix} with the specified dimensions
     * @throws IllegalArgumentException if {@code newRowCount} or {@code newColumnCount} is negative
     * @see #resize(int, int, double)
     * @see #pad(int, int, int, int)
     */
    @Override
    public DoubleMatrix resize(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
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
     * <p><b>Comparison with {@link #pad(int, int, int, int, double)}:</b>
     * {@code resize} takes <em>absolute</em> target dimensions and may truncate existing content.
     * {@code pad} takes <em>relative</em> padding amounts per edge and <em>never truncates</em>.
     * Use {@code pad} when the entire original content must be preserved.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}, {4.0, 5.0, 6.0}, {7.0, 8.0, 9.0}});
     *
     * // Grow: both dimensions larger — new cells filled with 9.0
     * DoubleMatrix grown = matrix.resize(4, 4, 9.0);
     * // Result: [[1.0, 2.0, 3.0, 9.0],
     * //          [4.0, 5.0, 6.0, 9.0],
     * //          [7.0, 8.0, 9.0, 9.0],
     * //          [9.0, 9.0, 9.0, 9.0]]
     *
     * // Truncate: both dimensions smaller — bottom rows and right columns discarded
     * DoubleMatrix truncated = matrix.resize(2, 2, 9.0);
     * // Result: [[1.0, 2.0],
     * //          [4.0, 5.0]]
     *
     * // Mixed: grow rows, truncate columns
     * DoubleMatrix mixed = matrix.resize(4, 2, 9.0);
     * // Result: [[1.0, 2.0],
     * //          [4.0, 5.0],
     * //          [7.0, 8.0],
     * //          [9.0, 9.0]]
     *
     * grown.get(3, 3);                           // returns 9.0 (new cell uses defaultValue)
     * grown.get(0, 0);                           // returns 1.0 (original content preserved)
     * matrix.resize(4, 4, Double.NaN).get(3, 3); // returns NaN (verify with Double.isNaN)
     * matrix.resize(2, -1, 9.0);                 // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the row count of the returned matrix; must be {@code >= 0}
     * @param newColumnCount the column count of the returned matrix; must be {@code >= 0}
     * @param defaultValue the double value used to fill any newly created cells (may be {@code NaN},
     *                     {@code +/-Infinity}, or {@code -0.0})
     * @return a new {@code DoubleMatrix} with the specified dimensions
     * @throws IllegalArgumentException if {@code newRowCount} or {@code newColumnCount} is negative
     * @see #resize(int, int)
     * @see #pad(int, int, int, int, double)
     */
    public DoubleMatrix resize(final int newRowCount, final int newColumnCount, final double defaultValue) throws IllegalArgumentException {
        N.checkArgument(newRowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newRowCount, newRowCount);
        N.checkArgument(newColumnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newColumnCount, newColumnCount);

        if (newRowCount <= rowCount && newColumnCount <= columnCount) {
            return copyRegion(0, newRowCount, 0, newColumnCount);
        }

        if (newRowCount == 0) {
            return wrapResult(new double[0][newColumnCount], newColumnCount);
        }

        if (newColumnCount == 0) {
            return wrapResult(new double[newRowCount][0], 0);
        }

        // Compare raw IEEE-754 bits so -0.0 (which compares == 0.0) is still written into newly allocated +0.0 cells.
        final boolean fillDefaultValue = Double.doubleToRawLongBits(defaultValue) != 0L;
        final double[][] b = new double[newRowCount][];
        final int existingRows = columnCount == 0 ? 0 : Math.min(rowCount, newRowCount);

        if (fillDefaultValue && columnCount < newColumnCount) {
            for (int i = 0; i < existingRows; i++) {
                final double[] row = java.util.Arrays.copyOf(a[i], newColumnCount);
                java.util.Arrays.fill(row, columnCount, newColumnCount, defaultValue);
                b[i] = row;
            }
        } else {
            for (int i = 0; i < existingRows; i++) {
                b[i] = java.util.Arrays.copyOf(a[i], newColumnCount);
            }
        }

        if (fillDefaultValue) {
            for (int i = existingRows; i < newRowCount; i++) {
                final double[] row = new double[newColumnCount];
                java.util.Arrays.fill(row, defaultValue);
                b[i] = row;
            }
        } else {
            for (int i = existingRows; i < newRowCount; i++) {
                b[i] = new double[newColumnCount];
            }
        }

        return wrapResult(b, newColumnCount);
    }

    /**
     * Returns a new matrix formed by adding {@code 0.0}-filled padding around every edge of this matrix.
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}});
     *
     * // Uniform border of 1 cell on every side
     * DoubleMatrix bordered = matrix.pad(1, 1, 1, 1);
     * // Result: [[0.0, 0.0, 0.0, 0.0],
     * //          [0.0, 1.0, 2.0, 0.0],
     * //          [0.0, 0.0, 0.0, 0.0]]
     * bordered.rowCount();            // returns 3
     * bordered.columnCount();         // returns 4
     * bordered.get(1, 1);             // returns 1.0 (original content preserved)
     * bordered.get(0, 0);             // returns 0.0 (new padding cell)
     *
     * matrix.pad(0, 0, 0, 0).equals(matrix); // returns true (no padding -> copy)
     * matrix.pad(-1, 0, 0, 0);               // throws IllegalArgumentException (negative padding)
     * }</pre>
     *
     * @param padTop number of rows to add above; must be {@code >= 0}
     * @param padBottom number of rows to add below; must be {@code >= 0}
     * @param padLeft number of columns to add to the left; must be {@code >= 0}
     * @param padRight number of columns to add to the right; must be {@code >= 0}
     * @return a new {@code DoubleMatrix} with dimensions {@code (padTop+rowCount+padBottom) × (padLeft+columnCount+padRight)}
     * @throws IllegalArgumentException if any padding parameter is negative or if a resulting
     *         dimension would overflow {@code Integer.MAX_VALUE}
     * @see #pad(int, int, int, int, double)
     * @see #resize(int, int)
     */
    @Override
    public DoubleMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight) throws IllegalArgumentException {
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
     * <p><b>Unlike {@link #resize(int, int, double)}, this method never truncates existing content.</b>
     * All elements of the original matrix appear unchanged in the result.</p>
     *
     * <p><b>Typical uses:</b> zero-padding before convolution, adding sentinel borders, or creating
     * asymmetric margins (e.g. more padding on one side than another).</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}});
     *
     * // Asymmetric padding: 2 columns on the left, 1 on the right
     * DoubleMatrix padded = matrix.pad(1, 1, 2, 1, 9.0);
     * // Result: [[9.0, 9.0, 9.0, 9.0, 9.0],
     * //          [9.0, 9.0, 1.0, 2.0, 9.0],
     * //          [9.0, 9.0, 9.0, 9.0, 9.0]]
     *
     * // Uniform border of 1 cell on every side
     * DoubleMatrix bordered = matrix.pad(1, 1, 1, 1, 0.0);
     * // Result: [[0.0, 0.0, 0.0, 0.0],
     * //          [0.0, 1.0, 2.0, 0.0],
     * //          [0.0, 0.0, 0.0, 0.0]]
     *
     * padded.get(1, 2);                                // returns 1.0 (original content preserved)
     * padded.get(0, 0);                                // returns 9.0 (padding uses defaultValue)
     * matrix.pad(1, 0, 0, 0, Double.NaN).get(0, 0); // returns NaN (verify with Double.isNaN)
     * matrix.pad(0, -1, 0, 0, 9.0);                 // throws IllegalArgumentException (negative padding)
     * }</pre>
     *
     * @param padTop number of rows to add above; must be {@code >= 0}
     * @param padBottom number of rows to add below; must be {@code >= 0}
     * @param padLeft number of columns to add to the left; must be {@code >= 0}
     * @param padRight number of columns to add to the right; must be {@code >= 0}
     * @param defaultValue the double value used to fill all newly added cells (may be {@code NaN},
     *                     {@code +/-Infinity}, or {@code -0.0})
     * @return a new {@code DoubleMatrix} with dimensions {@code (padTop+rowCount+padBottom) × (padLeft+columnCount+padRight)}
     * @throws IllegalArgumentException if any padding parameter is negative or if a resulting
     *         dimension would overflow {@code Integer.MAX_VALUE}
     * @see #pad(int, int, int, int)
     * @see #resize(int, int, double)
     */
    public DoubleMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight, final double defaultValue)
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
        final double[][] b = new double[newRowCount][newColumnCount];

        if (newRowCount == 0 || newColumnCount == 0) {
            return wrapResult(b, newColumnCount);
        }

        // Compare raw IEEE-754 bits so -0.0 (which compares == 0.0) is still written into newly allocated +0.0 cells.
        final boolean fillDefaultValue = Double.doubleToRawLongBits(defaultValue) != 0L;
        final int middleEnd = padTop + rowCount;

        if (fillDefaultValue) {
            for (int i = 0; i < padTop; i++) {
                java.util.Arrays.fill(b[i], defaultValue);
            }
        }

        if (columnCount > 0 || fillDefaultValue) {
            final int rightStart = padLeft + columnCount;

            for (int i = padTop; i < middleEnd; i++) {
                final double[] dstRow = b[i];

                if (columnCount > 0) {
                    System.arraycopy(a[i - padTop], 0, dstRow, padLeft, columnCount);
                }

                if (fillDefaultValue) {
                    if (padLeft > 0) {
                        java.util.Arrays.fill(dstRow, 0, padLeft, defaultValue);
                    }

                    if (padRight > 0) {
                        java.util.Arrays.fill(dstRow, rightStart, newColumnCount, defaultValue);
                    }
                }
            }
        }

        if (fillDefaultValue) {
            for (int i = middleEnd; i < newRowCount; i++) {
                java.util.Arrays.fill(b[i], defaultValue);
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}});
     * matrix.flipHorizontallyInPlace();   // row becomes [3.0, 2.0, 1.0]
     * matrix.get(0, 0);                   // returns 3.0
     * matrix.get(0, 2);                   // returns 1.0
     *
     * DoubleMatrix single = DoubleMatrix.wrap(new double[][] {{5.0}});
     * single.flipHorizontallyInPlace();
     * single.get(0, 0);                               // returns 5.0 (single column, unchanged)
     * DoubleMatrix.empty().flipHorizontallyInPlace(); // no-op on empty matrix (no exception)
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

        for (final double[] row : a) {
            N.reverse(row);
        }
    }

    /**
     * Reverses the order of rows in-place (vertical flip).
     * This modifies the current matrix; the order of rows is reversed top-to-bottom
     * while the order of elements within each row remains unchanged.
     *
     * <p>This is an in-place operation that swaps internal row-array references rather than copying
     * elements, so any previously obtained {@link #rowView(int)} reference (or an inner row stream already
     * handed out) continues to refer to the same underlying array, which now occupies the reflected row index.
     * A row-major or {@code rowStreams} stream that has not yet reached a row reads it through the swapped
     * outer array, so it sees the reflected rows.
     * For a non-destructive version that returns a new matrix, use {@link #flipVertically()}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0}, {2.0}, {3.0}});
     * matrix.flipVerticallyInPlace();   // rows reversed: [[3.0], [2.0], [1.0]]
     * matrix.get(0, 0);                 // returns 3.0
     * matrix.get(2, 0);                 // returns 1.0
     *
     * DoubleMatrix single = DoubleMatrix.wrap(new double[][] {{5.0}});
     * single.flipVerticallyInPlace();
     * single.get(0, 0);                             // returns 5.0 (single row, unchanged)
     * DoubleMatrix.empty().flipVerticallyInPlace(); // no-op on empty matrix (no exception)
     * }</pre>
     *
     * @see #flipVertically()
     * @see #flipHorizontallyInPlace()
     */
    @Override
    public void flipVerticallyInPlace() {
        for (int l = 0, h = rowCount - 1; l < h; l++, h--) {
            final double[] tmp = a[l];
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}, {4.0, 5.0, 6.0}});
     * DoubleMatrix flipped = matrix.flipHorizontally();  // [[3.0, 2.0, 1.0], [6.0, 5.0, 4.0]]
     * flipped.get(0, 0);                                 // returns 3.0
     * flipped.get(1, 2);                                 // returns 4.0
     * matrix.get(0, 0);                                  // returns 1.0 (original unchanged)
     * DoubleMatrix.empty().flipHorizontally().isEmpty(); // returns true
     * }</pre>
     *
     * @return a new {@code DoubleMatrix} with each row reversed
     * @see #flipHorizontallyInPlace()
     * @see #flipVertically()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public DoubleMatrix flipHorizontally() {
        if (columnCount < 2) {
            return copy();
        }

        if (rowCount == 0) {
            return wrapResult(new double[0][columnCount], columnCount);
        }

        final double[][] c = new double[rowCount][columnCount];
        final int lastCol = columnCount - 1;

        for (int i = 0; i < rowCount; i++) {
            final double[] srcRow = a[i];
            final double[] dstRow = c[i];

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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}, {5.0, 6.0}});
     * DoubleMatrix flipped = matrix.flipVertically();  // [[5.0, 6.0], [3.0, 4.0], [1.0, 2.0]]
     * flipped.get(0, 0);                               // returns 5.0
     * flipped.get(2, 1);                               // returns 2.0
     * matrix.get(0, 0);                                // returns 1.0 (original unchanged)
     * DoubleMatrix.empty().flipVertically().isEmpty(); // returns true
     * }</pre>
     *
     * @return a new {@code DoubleMatrix} with rows reversed
     * @see #flipVerticallyInPlace()
     * @see #flipHorizontally()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public DoubleMatrix flipVertically() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_DOUBLE_MATRIX;
        }

        final double[][] c = new double[rowCount][];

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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * DoubleMatrix rotated = matrix.rotate90();   // {{3.0, 1.0}, {4.0, 2.0}}
     * rotated.get(0, 0);                          // returns 3.0
     * rotated.get(1, 1);                          // returns 2.0
     *
     * // Non-square: 2x3 rotates to 3x2
     * DoubleMatrix wide = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}, {4.0, 5.0, 6.0}});
     * wide.rotate90().rowCount();                // returns 3
     * wide.rotate90().get(0, 0);                 // returns 4.0
     * DoubleMatrix.empty().rotate90().isEmpty(); // returns true
     * }</pre>
     *
     * @return a new matrix rotated 90 degrees clockwise (dimensions {@code columnCount × rowCount});
     *         a {@code 0 x N} matrix becomes {@code N x 0}, an {@code N x 0} matrix becomes {@code 0 x N}
     *         (retaining {@code N} as its logical column count), and a {@code 0 x 0} matrix returns {@link #empty()}
     * @see #rotate180()
     * @see #rotate270()
     * @see #transpose()
     */
    @Override
    public DoubleMatrix rotate90() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_DOUBLE_MATRIX;
        }

        final double[][] c = new double[columnCount][rowCount];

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
                            final double[] dstRow = c[i];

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
                            final double[] dstRow = c[i];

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
                final double[] srcRow = a[lastRow - j];

                for (int i = 0; i < columnCount; i++) {
                    c[i][j] = srcRow[i];
                }
            }
        } else {
            for (int i = 0; i < columnCount; i++) {
                final double[] dstRow = c[i];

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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * DoubleMatrix rotated = matrix.rotate180();   // {{4.0, 3.0}, {2.0, 1.0}}
     * rotated.get(0, 0);                           // returns 4.0
     * rotated.get(1, 1);                           // returns 1.0
     *
     * DoubleMatrix wide = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}});
     * wide.rotate180().get(0, 0);                 // returns 3.0
     * DoubleMatrix.empty().rotate180().isEmpty(); // returns true
     * }</pre>
     *
     * @return a new matrix that is this matrix rotated 180 degrees
     * @see #rotate90()
     * @see #rotate270()
     */
    @Override
    public DoubleMatrix rotate180() {
        if (columnCount < 2) {
            return flipVertically();
        }

        if (rowCount == 0) {
            return wrapResult(new double[0][columnCount], columnCount);
        }

        final double[][] c = new double[rowCount][columnCount];
        final int lastCol = columnCount - 1;

        for (int i = 0; i < rowCount; i++) {
            final double[] srcRow = a[rowCount - i - 1];
            final double[] dstRow = c[i];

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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * DoubleMatrix rotated = matrix.rotate270();   // {{2.0, 4.0}, {1.0, 3.0}}
     * rotated.get(0, 0);                           // returns 2.0
     * rotated.get(1, 1);                           // returns 3.0
     *
     * // Non-square: 2x3 rotates to 3x2
     * DoubleMatrix wide = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}, {4.0, 5.0, 6.0}});
     * wide.rotate270().rowCount();                // returns 3
     * wide.rotate270().get(0, 0);                 // returns 3.0
     * DoubleMatrix.empty().rotate270().isEmpty(); // returns true
     * }</pre>
     *
     * @return a new matrix rotated 270 degrees clockwise (dimensions {@code columnCount × rowCount});
     *         a {@code 0 x N} matrix becomes {@code N x 0}, an {@code N x 0} matrix becomes {@code 0 x N}
     *         (retaining {@code N} as its logical column count), and a {@code 0 x 0} matrix returns {@link #empty()}
     * @see #rotate90()
     * @see #rotate180()
     * @see #transpose()
     */
    @Override
    public DoubleMatrix rotate270() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_DOUBLE_MATRIX;
        }

        final double[][] c = new double[columnCount][rowCount];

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
                            final double[] dstRow = c[i];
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
                            final double[] dstRow = c[i];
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
                final double[] srcRow = a[j];

                for (int i = 0; i < columnCount; i++) {
                    c[i][j] = srcRow[lastCol - i];
                }
            }
        } else {
            for (int i = 0; i < columnCount; i++) {
                final double[] dstRow = c[i];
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
     * // 1.0 2.0 3.0    1.0 4.0
     * // 4.0 5.0 6.0    2.0 5.0
     * //                3.0 6.0
     *
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}, {4.0, 5.0, 6.0}});
     * DoubleMatrix transposed = matrix.transpose(); // 2×3 becomes 3×2
     * transposed.rowCount();                        // returns 3
     * transposed.columnCount();                     // returns 2
     * transposed.get(0, 1);                         // returns 4.0 (was at (1,0))
     * transposed.get(2, 0);                         // returns 3.0 (was at (0,2))
     * DoubleMatrix.empty().transpose().isEmpty();   // returns true
     * }</pre>
     *
     * @return a new {@code DoubleMatrix} that is the transpose of this matrix with dimensions
     *         {@code columnCount × rowCount}, including exact degenerate shapes
     */
    @Override
    public DoubleMatrix transpose() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_DOUBLE_MATRIX;
        }

        final double[][] c = new double[columnCount][rowCount];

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
                            final double[] dstRow = c[i];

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
                            final double[] dstRow = c[i];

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
                final double[] srcRow = a[j];

                for (int i = 0; i < columnCount; i++) {
                    c[i][j] = srcRow[i];
                }
            }
        } else {
            for (int i = 0; i < columnCount; i++) {
                final double[] dstRow = c[i];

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
     * Any extra trailing cells in the new shape are filled with {@code 0.0}.
     * The original matrix is not modified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}, {4.0, 5.0, 6.0}});
     * DoubleMatrix reshaped = matrix.reshapeAndPad(3, 2);   // [[1.0, 2.0], [3.0, 4.0], [5.0, 6.0]]
     * reshaped.get(2, 1);                             // returns 6.0
     * reshaped.rowCount();                            // returns 3
     *
     * DoubleMatrix extended = matrix.reshapeAndPad(2, 4);   // [[1.0, 2.0, 3.0, 4.0], [5.0, 6.0, 0.0, 0.0]]
     * extended.get(1, 3);                             // returns 0.0 (padded slot)
     *
     * matrix.reshapeAndPad(1, 3);        // throws IllegalArgumentException (too small for 6 elements)
     * matrix.reshapeAndPad(-1, 6);       // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the number of rows in the reshaped matrix; must be {@code >= 0}
     * @param newColumnCount the number of columns in the reshaped matrix; must be {@code >= 0}
     * @return a new {@code DoubleMatrix} with the specified dimensions
     * @throws IllegalArgumentException if a dimension is negative or the total cell count
     *         {@code (long) newRowCount * newColumnCount} is too small to hold every existing element
     */
    @Override
    public DoubleMatrix reshapeAndPad(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        N.checkArgument(newRowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newRowCount, newRowCount);
        N.checkArgument(newColumnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newColumnCount, newColumnCount);
        final long newElementCount = (long) newRowCount * newColumnCount;
        N.checkArgument(newElementCount >= elementCount, "New shape [{}x{}={}] is too small to hold all {} elements", newRowCount, newColumnCount,
                newElementCount, elementCount);

        if (newRowCount == rowCount && newColumnCount == columnCount) {
            return copy();
        }

        if (newRowCount == 0 && newColumnCount == 0) {
            return EMPTY_DOUBLE_MATRIX;
        }

        if (newRowCount == 0 || newColumnCount == 0 || isEmpty()) {
            return wrapResult(new double[newRowCount][newColumnCount], newColumnCount);
        }

        if (newColumnCount == columnCount) {
            final double[][] c = new double[newRowCount][];

            for (int i = 0; i < rowCount; i++) {
                c[i] = a[i].clone();
            }

            for (int i = rowCount; i < newRowCount; i++) {
                c[i] = new double[newColumnCount];
            }

            return wrapResult(c, newColumnCount);
        }

        final double[][] c = new double[newRowCount][newColumnCount];
        final int rowLen = (int) N.min(newRowCount, ceilDiv(elementCount, newColumnCount));

        if (rowCount == 1) {
            final double[] srcRow = a[0];

            for (int i = 0; i < rowLen; i++) {
                System.arraycopy(srcRow, i * newColumnCount, c[i], 0, (int) N.min(newColumnCount, elementCount - (long) i * newColumnCount));
            }
        } else {
            // Both sides advance in row-major order, so the relayout is a sequence of
            // contiguous-run copies tracked by a (srcRowIndex, srcColumn) cursor.
            int srcRowIndex = 0;
            int srcColumn = 0;
            double[] srcRow = a[0];

            for (int i = 0; i < rowLen; i++) {
                final int rowLength = (int) N.min(newColumnCount, elementCount - (long) i * newColumnCount);
                final double[] dstRow = c[i];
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}});
     * DoubleMatrix repeated = matrix.repeatElements(2, 3);
     * // Result: [[1.0, 1.0, 1.0, 2.0, 2.0, 2.0],
     * //          [1.0, 1.0, 1.0, 2.0, 2.0, 2.0]]
     * repeated.rowCount();               // returns 2
     * repeated.columnCount();            // returns 6
     * repeated.get(1, 3);                // returns 2.0
     *
     * matrix.repeatElements(1, 1).equals(matrix); // returns true (no change)
     * matrix.repeatElements(0, 2);                // throws IllegalArgumentException (repeats must be positive)
     * }</pre>
     *
     * @param rowRepeats number of times to repeat each element in row direction; must be {@code > 0}
     * @param columnRepeats number of times to repeat each element in column direction; must be {@code > 0}
     * @return a new {@code DoubleMatrix} with dimensions {@code (rowCount * rowRepeats) × (columnCount * columnRepeats)}
     * @throws IllegalArgumentException if {@code rowRepeats} or {@code columnRepeats} is not positive,
     *         or if either resulting dimension would overflow {@code Integer.MAX_VALUE}
     * @see #repeatMatrix(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repelem.html">MATLAB repelem function</a>
     */
    @Override
    public DoubleMatrix repeatElements(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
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

        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_DOUBLE_MATRIX;
        }

        final int newRowCount = rowCount * rowRepeats;
        final int newColumnCount = columnCount * columnRepeats;

        if (isEmpty()) {
            return wrapResult(new double[newRowCount][newColumnCount], newColumnCount);
        }

        final double[][] c = new double[newRowCount][];

        for (int i = 0; i < rowCount; i++) {
            final double[] aa = a[i];
            final int destRowBase = i * rowRepeats;
            final double[] fr;

            if (columnRepeats == 1) {
                fr = aa.clone();
            } else {
                fr = new double[newColumnCount];

                if (columnRepeats <= 8) {
                    // Inline short fills to avoid per-element Arrays.fill call overhead.
                    for (int j = 0, offset = 0; j < columnCount; j++) {
                        final double v = aa[j];

                        for (int r = 0; r < columnRepeats; r++) {
                            fr[offset++] = v;
                        }
                    }
                } else {
                    for (int j = 0, offset = 0; j < columnCount; j++, offset += columnRepeats) {
                        java.util.Arrays.fill(fr, offset, offset + columnRepeats, aa[j]);
                    }
                }
            }

            c[destRowBase] = fr;

            for (int k = 1; k < rowRepeats; k++) {
                c[destRowBase + k] = fr.clone();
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * DoubleMatrix repeated = matrix.repeatMatrix(2, 3);
     * // Result: [[1.0, 2.0, 1.0, 2.0, 1.0, 2.0],
     * //          [3.0, 4.0, 3.0, 4.0, 3.0, 4.0],
     * //          [1.0, 2.0, 1.0, 2.0, 1.0, 2.0],
     * //          [3.0, 4.0, 3.0, 4.0, 3.0, 4.0]]
     * repeated.rowCount();               // returns 4
     * repeated.columnCount();            // returns 6
     * repeated.get(2, 3);                // returns 2.0 (repeated copy)
     *
     * matrix.repeatMatrix(1, 1).equals(matrix); // returns true (single repeat)
     * matrix.repeatMatrix(2, 0);                // throws IllegalArgumentException (repeats must be positive)
     * }</pre>
     *
     * @param rowRepeats number of times to repeat the matrix vertically; must be {@code > 0}
     * @param columnRepeats number of times to repeat the matrix horizontally; must be {@code > 0}
     * @return a new {@code DoubleMatrix} with dimensions {@code (rowCount * rowRepeats) × (columnCount * columnRepeats)}
     * @throws IllegalArgumentException if {@code rowRepeats} or {@code columnRepeats} is not positive,
     *         or if either resulting dimension would overflow {@code Integer.MAX_VALUE}
     * @see #repeatElements(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repmat.html">MATLAB repmat function</a>
     */
    @Override
    public DoubleMatrix repeatMatrix(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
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
            return EMPTY_DOUBLE_MATRIX;
        }

        if (isEmpty()) {
            return wrapResult(new double[newRowCount][newColumnCount], newColumnCount);
        }

        final double[][] c = new double[newRowCount][];

        // Tile each source row once and immediately clone all vertical repeats while it stays hot in L1/L2 cache.
        for (int j = 0; j < rowCount; j++) {
            final double[] tiledRow;

            if (columnRepeats == 1) {
                tiledRow = a[j].clone();
            } else {
                tiledRow = new double[newColumnCount];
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
     * Returns a new {@link DoubleList} containing all elements of this matrix in row-major order.
     * The returned list owns its data; modifications to it do not affect this matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * DoubleList list = matrix.flatten();   // DoubleList [1.0, 2.0, 3.0, 4.0]
     * list.size();                          // returns 4
     * list.get(2);                          // returns 3.0
     *
     * DoubleMatrix.empty().flatten().size();                    // returns 0
     * DoubleMatrix.wrap(new double[][] {{5.0}}).flatten().get(0); // returns 5.0
     * }</pre>
     *
     * @return a new {@link DoubleList} of all elements in row-major order
     * @throws IllegalStateException if {@code (long) rowCount * columnCount > Integer.MAX_VALUE}
     * @see #rowMajorStream()
     */
    @Override
    public DoubleList flatten() throws IllegalStateException {
        // Check for overflow before allocation
        if (elementCount > Integer.MAX_VALUE) {
            throw new IllegalStateException("Matrix too large to flatten: " + rowCount + " x " + columnCount);
        }

        if (isEmpty()) {
            return new DoubleList(0);
        }

        if (rowCount == 1) {
            return DoubleList.of(a[0].clone());
        }

        final double[] c = new double[(int) elementCount];

        for (int i = 0; i < rowCount; i++) {
            System.arraycopy(a[i], 0, c, i * columnCount, columnCount);
        }

        return DoubleList.of(c);
    }

    /**
     * Flattens all elements of this matrix into a single one-dimensional array, applies the given
     * operation to that flattened array, and then copies the (possibly modified) elements back
     * into the matrix in row-major order.
     *
     * <p>This enables operations that need all matrix elements together (e.g., sorting across the
     * entire matrix). When sorting with {@link java.util.Arrays#sort(double[])},
     * note that {@code NaN} is ordered greater than all other values (including {@code +Infinity})
     * and {@code -0.0} is ordered less than {@code +0.0}.</p>
     *
     * <p>The action receives a temporary array. Its mutations are copied back only if the action
     * returns normally; if the action throws, those mutations are discarded. An action is not invoked
     * when this matrix has zero rows, while an {@code n x 0} matrix with {@code n > 0} invokes it once
     * with an empty array. Write-back proceeds in row-major order.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{5.0, 3.0}, {4.0, 1.0}});
     * matrix.mutateViaFlatArray(arr -> java.util.Arrays.sort(arr)); // sort temporary array, then copy back row-major
     * matrix.get(0, 0);                                          // returns 1.0
     * matrix.get(1, 1);                                          // returns 5.0
     *
     * DoubleMatrix counts = DoubleMatrix.wrap(new double[][] {{0.0, 0.0}});
     * counts.mutateViaFlatArray(arr -> { for (int k = 0; k < arr.length; k++) arr[k] = k; });
     * counts.get(0, 1);                                                        // returns 1.0
     * DoubleMatrix.empty().mutateViaFlatArray(arr -> java.util.Arrays.sort(arr)); // zero rows: action is not invoked
     * }</pre>
     *
     * @param <E> the type of exception that the action may throw
     * @param action the operation to apply to the temporary flattened array
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws IllegalStateException if {@code elementCount()} exceeds {@link Integer#MAX_VALUE} and therefore
     *         cannot be represented by one Java array
     * @throws E if {@code action} throws while processing the temporary flattened array
     * @see Arrays#mutateViaFlatArray(double[][], Throwables.Consumer)
     */
    @Override
    public <E extends Exception> void mutateViaFlatArray(final Throwables.Consumer<? super double[], E> action)
            throws IllegalArgumentException, IllegalStateException, E {
        N.checkArgNotNull(action, cs.action);

        if (rowCount == 0) {
            return;
        }

        if (elementCount > Integer.MAX_VALUE) {
            throw new IllegalStateException("Matrix too large to flatten: " + rowCount + " x " + columnCount);
        }

        if (columnCount == 0) {
            action.accept(new double[0]);
            return;
        }

        final double[] flat = new double[(int) elementCount];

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
     * DoubleMatrix a = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * DoubleMatrix b = DoubleMatrix.wrap(new double[][] {{5.0, 6.0}, {7.0, 8.0}});
     * DoubleMatrix stacked = a.stackVertically(b);
     * // Result: [[1.0, 2.0], [3.0, 4.0], [5.0, 6.0], [7.0, 8.0]]
     * stacked.rowCount();                // returns 4
     * stacked.get(2, 0);                 // returns 5.0
     *
     * DoubleMatrix c = DoubleMatrix.wrap(new double[][] {{9.0, 8.0, 7.0}});
     * a.stackVertically(c);                   // throws IllegalArgumentException (column count mismatch: 2 vs 3)
     * a.stackVertically((DoubleMatrix) null); // throws IllegalArgumentException (null other)
     * }</pre>
     *
     * @param other the matrix to stack below this matrix (must have the same column count)
     * @return a new DoubleMatrix with dimensions (this.rowCount + other.rowCount) x this.columnCount
     * @throws IllegalArgumentException if {@code other} is {@code null}, if {@code this.columnCount != other.columnCount},
     *         or if the merged row count would exceed {@code Integer.MAX_VALUE}
     * @see #stackHorizontally(DoubleMatrix)
     */
    @Override
    public DoubleMatrix stackVertically(final DoubleMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(columnCount == other.columnCount, MSG_VSTACK_COLUMN_MISMATCH, columnCount, other.columnCount);
        final long mergedRowCount = (long) rowCount + other.rowCount;
        N.checkArgument(mergedRowCount <= Integer.MAX_VALUE, "Merged row count overflow: {} + {} = {}", rowCount, other.rowCount, mergedRowCount);

        final int newRowCount = (int) mergedRowCount;

        if (newRowCount == 0 && columnCount == 0) {
            return EMPTY_DOUBLE_MATRIX;
        }

        final double[][] c = new double[newRowCount][];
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
     * DoubleMatrix a = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * DoubleMatrix b = DoubleMatrix.wrap(new double[][] {{5.0, 6.0}, {7.0, 8.0}});
     * DoubleMatrix stacked = a.stackHorizontally(b);
     * // Result: [[1.0, 2.0, 5.0, 6.0], [3.0, 4.0, 7.0, 8.0]]
     * stacked.columnCount();             // returns 4
     * stacked.get(0, 2);                 // returns 5.0
     *
     * DoubleMatrix c = DoubleMatrix.wrap(new double[][] {{9.0, 8.0}});
     * a.stackHorizontally(c);                   // throws IllegalArgumentException (row count mismatch: 2 vs 1)
     * a.stackHorizontally((DoubleMatrix) null); // throws IllegalArgumentException (null other)
     * }</pre>
     *
     * @param other the matrix to stack to the right of this matrix (must have the same row count)
     * @return a new DoubleMatrix with dimensions this.rowCount x (this.columnCount + other.columnCount)
     * @throws IllegalArgumentException if {@code other} is {@code null}, if {@code this.rowCount != other.rowCount},
     *         or if the merged column count would exceed {@code Integer.MAX_VALUE}
     * @see #stackVertically(DoubleMatrix)
     */
    @Override
    public DoubleMatrix stackHorizontally(final DoubleMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(rowCount == other.rowCount, MSG_HSTACK_ROW_MISMATCH, rowCount, other.rowCount);
        final long mergedColumnCount = (long) columnCount + other.columnCount;
        N.checkArgument(mergedColumnCount <= Integer.MAX_VALUE, "Merged column count overflow: {} + {} = {}", columnCount, other.columnCount,
                mergedColumnCount);

        final int newColumnCount = (int) mergedColumnCount;

        if (columnCount == 0) {
            return other.copy();
        }

        if (other.columnCount == 0) {
            return copy();
        }

        if (rowCount == 0) {
            return wrapResult(new double[0][newColumnCount], newColumnCount);
        }

        final double[][] c = new double[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final double[] dstRow = new double[newColumnCount];
            System.arraycopy(a[i], 0, dstRow, 0, columnCount);
            System.arraycopy(other.a[i], 0, dstRow, columnCount, other.columnCount);
            c[i] = dstRow;
        }

        return wrapResult(c, newColumnCount);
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
     * DoubleMatrix a = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * DoubleMatrix b = DoubleMatrix.wrap(new double[][] {{5.0, 6.0}, {7.0, 8.0}});
     * DoubleMatrix sum = a.add(b);        // [[6.0, 8.0], [10.0, 12.0]]
     * sum.get(1, 1);                      // returns 12.0
     *
     * // +Infinity + -Infinity yields NaN
     * DoubleMatrix p = DoubleMatrix.wrap(new double[][] {{Double.POSITIVE_INFINITY}});
     * DoubleMatrix n = DoubleMatrix.wrap(new double[][] {{Double.NEGATIVE_INFINITY}});
     * Double.isNaN(p.add(n).get(0, 0));                          // returns true
     * a.add(DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}}));  // throws IllegalArgumentException (shape mismatch)
     * a.add((DoubleMatrix) null);                                // throws IllegalArgumentException (null other)
     * }</pre>
     *
     * @param other the matrix to add to this matrix; must not be {@code null}
     * @return a new {@code DoubleMatrix} containing the element-wise sum (same dimensions as the inputs)
     * @throws IllegalArgumentException if {@code other} is {@code null} or the matrices have different dimensions
     * @see #subtract(DoubleMatrix)
     * @see #zipWith(DoubleMatrix, Throwables.DoubleBinaryOperator)
     */
    public DoubleMatrix add(final DoubleMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot add matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_DOUBLE_MATRIX : wrapResult(new double[rowCount][columnCount], columnCount);
        }

        final double[][] otherData = other.a;
        final double[][] result = new double[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final double[] row = a[i];
                    final double[] otherRow = otherData[i];
                    final double[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = row[j] + otherRow[j];
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final double[] row = a[i];
                final double[] otherRow = otherData[i];
                final double[] resultRow = result[i];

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
     * DoubleMatrix a = DoubleMatrix.wrap(new double[][] {{5.0, 6.0}, {7.0, 8.0}});
     * DoubleMatrix b = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * DoubleMatrix diff = a.subtract(b);  // [[4.0, 4.0], [4.0, 4.0]]
     * diff.get(0, 0);                     // returns 4.0
     *
     * // +Infinity - +Infinity yields NaN
     * DoubleMatrix p = DoubleMatrix.wrap(new double[][] {{Double.POSITIVE_INFINITY}});
     * Double.isNaN(p.subtract(p).get(0, 0));                // returns true
     * a.subtract(DoubleMatrix.wrap(new double[][] {{1.0}}));  // throws IllegalArgumentException (shape mismatch)
     * a.subtract((DoubleMatrix) null);                      // throws IllegalArgumentException (null other)
     * }</pre>
     *
     * @param other the matrix to subtract from this matrix; must not be {@code null}
     * @return a new {@code DoubleMatrix} containing the element-wise difference (same dimensions as the inputs)
     * @throws IllegalArgumentException if {@code other} is {@code null} or the matrices have different dimensions
     * @see #add(DoubleMatrix)
     * @see #zipWith(DoubleMatrix, Throwables.DoubleBinaryOperator)
     */
    public DoubleMatrix subtract(final DoubleMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot subtract matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_DOUBLE_MATRIX : wrapResult(new double[rowCount][columnCount], columnCount);
        }

        final double[][] otherData = other.a;
        final double[][] result = new double[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final double[] row = a[i];
                    final double[] otherRow = otherData[i];
                    final double[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = row[j] - otherRow[j];
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final double[] row = a[i];
                final double[] otherRow = otherData[i];
                final double[] resultRow = result[i];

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
     * Products and partial sums are accumulated as {@code double}. Accumulated rounding errors may
     * occur for large matrices, since {@code double} has finite precision (~15-16 decimal digits).</p>
     *
     * <p><b>Note:</b> This is the linear-algebra matrix product, not element-wise multiplication.
     * For element-wise multiplication use {@link #zipWith(DoubleMatrix, Throwables.DoubleBinaryOperator)}.</p>
     *
     * <p><b>Floating-point notes:</b> Standard IEEE-754 arithmetic applies. Each result cell is
     * initialized to {@code +0.0d} and accumulated in strictly ascending inner-index {@code k} order
     * ({@code sum += this[i][k] * other[k][j]}) without skipping zero terms, so IEEE-754
     * {@code 0.0d * Infinity = NaN} and {@code 0.0d * NaN = NaN} propagation and rounding are
     * preserved identically in sequential and parallel execution modes. Intermediate sums of
     * {@code +Infinity} and {@code -Infinity} also produce {@code NaN}; no exception is thrown for
     * these cases.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix a = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * DoubleMatrix b = DoubleMatrix.wrap(new double[][] {{5.0, 6.0}, {7.0, 8.0}});
     * DoubleMatrix product = a.matrixMultiply(b); // [[19.0, 22.0], [43.0, 50.0]]
     * product.get(0, 0);                          // returns 19.0
     * product.get(1, 1);                          // returns 50.0
     *
     * // 2x3 times 3x2 yields a 2x2 product
     * DoubleMatrix m = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}, {4.0, 5.0, 6.0}});
     * DoubleMatrix n = DoubleMatrix.wrap(new double[][] {{1.0, 0.0}, {0.0, 1.0}, {1.0, 1.0}});
     * m.matrixMultiply(n).get(0, 0);                                       // returns 4.0
     * a.matrixMultiply(DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}})); // throws IllegalArgumentException (columnCount != other.rowCount)
     * a.matrixMultiply((DoubleMatrix) null);                               // throws IllegalArgumentException (null other)
     * }</pre>
     *
     * @param other the matrix to multiply with this matrix; must not be {@code null}
     * @return a new {@code DoubleMatrix} containing the matrix product with dimensions {@code this.rowCount × other.columnCount}
     * @throws IllegalArgumentException if {@code other} is {@code null} or if the matrix dimensions
     *         are incompatible ({@code this.columnCount != other.rowCount})
     */
    public DoubleMatrix matrixMultiply(final DoubleMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(columnCount == other.rowCount,
                "Matrix dimensions incompatible for multiplication: this is {}x{}, other is {}x{} (this.columnCount must equal other.rowCount)", rowCount,
                columnCount, other.rowCount, other.columnCount);

        final double[][] otherData = other.a;
        final int newColumnCount = other.columnCount;

        if (rowCount == 0 && newColumnCount == 0) {
            return EMPTY_DOUBLE_MATRIX;
        }

        final double[][] result = new double[rowCount][newColumnCount];

        if (rowCount == 0 || columnCount == 0 || newColumnCount == 0) {
            return wrapResult(result, newColumnCount);
        }

        if (Matrices.shouldRunMatrixMultiplyInParallel(this, newColumnCount)) {
            final int commonCount = columnCount;

            // The sequential kernel below, restricted to one block of result cells.
            Matrices.matrixMultiplyInParallel(rowCount, newColumnCount, Double.BYTES, (fromRowIndex, toRowIndex, fromColumnIndex,
                    toColumnIndex) -> multiplyBlock(a, otherData, result, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, commonCount));
        } else {
            multiplyBlock(a, otherData, result, 0, rowCount, 0, newColumnCount, columnCount);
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
    private static void multiplyBlock(final double[][] left, final double[][] right, final double[][] result, final int fromRowIndex, final int toRowIndex,
            final int fromColumnIndex, final int toColumnIndex, final int commonCount) {
        final int colCount = toColumnIndex - fromColumnIndex;

        if (colCount == 1) {
            // Single-column fast path: start at +0.0d and accumulate aik * bkj in ascending k = 0..commonCount - 1
            // order without skipping aik == 0.0d (0.0d * NaN and 0.0d * +/-Infinity produce NaN in IEEE-754, not 0.0d).
            final int col = fromColumnIndex;

            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final double[] row = left[i];
                double sum = 0.0;

                for (int k = 0; k < commonCount; k++) {
                    sum += row[k] * right[k][col];
                }

                result[i][col] = sum;
            }

            return;
        }

        // Plain i-k-j loop over +0.0d-initialized result rows with 4-row unrolling while 4 active output rows fit
        // in cache, accumulating aik * bkj in ascending k = 0..commonCount - 1 order. Do not skip aik == 0.0d:
        // in IEEE-754, 0.0d * NaN and 0.0d * +/-Infinity evaluate to NaN rather than 0.0d, so skipping zero left
        // terms would drop NaN propagation.
        // Deliberately NOT column-tiled: tiling the j loop breaks the contiguous streaming read of
        // right[k] and measured ~2x slower for results wider than the tile (e.g. 8x2048 * 2048x8192).
        // The unroll covers rows of up to 4096 doubles (four 32 KB output rows): widening it from 2048 measured
        // 2.1-2.7x faster on 32x512x2560, 64x1024x3000 and 256x256x4096 products (sequential, order-balanced runs).
        int i = fromRowIndex;

        if (colCount <= 4096) {
            final int unrollLimit = toRowIndex - 3;

            for (; i < unrollLimit; i += 4) {
                final double[] row0 = left[i];
                final double[] row1 = left[i + 1];
                final double[] row2 = left[i + 2];
                final double[] row3 = left[i + 3];
                final double[] res0 = result[i];
                final double[] res1 = result[i + 1];
                final double[] res2 = result[i + 2];
                final double[] res3 = result[i + 3];

                for (int k = 0; k < commonCount; k++) {
                    final double a0 = row0[k];
                    final double a1 = row1[k];
                    final double a2 = row2[k];
                    final double a3 = row3[k];
                    final double[] otherRow = right[k];

                    for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                        final double bkj = otherRow[j];
                        res0[j] += a0 * bkj;
                        res1[j] += a1 * bkj;
                        res2[j] += a2 * bkj;
                        res3[j] += a3 * bkj;
                    }
                }
            }
        }

        for (; i < toRowIndex; i++) {
            final double[] row = left[i];
            final double[] resultRow = result[i];

            for (int k = 0; k < commonCount; k++) {
                final double aik = row[k];
                final double[] otherRow = right[k];

                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    resultRow[j] += aik * otherRow[j];
                }
            }
        }
    }

    /**
     * Converts this primitive double matrix to a boxed {@link Matrix Matrix&lt;Double&gt;}.
     * Each primitive {@code double} element is autoboxed to a non-{@code null} {@link Double}, so the
     * returned matrix has the same dimensions and values as this matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix primitive = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * Matrix<Double> boxed = primitive.boxed();
     * boxed.get(0, 1);                   // returns Double 2.0
     * boxed.rowCount();                  // returns 2
     *
     * // Round-trips with unbox
     * DoubleMatrix.unbox(boxed).equals(primitive); // returns true
     * DoubleMatrix.empty().boxed().isEmpty();      // returns true
     * }</pre>
     *
     * @return a new {@code Matrix<Double>} containing boxed {@code Double} values with the same shape as this matrix
     * @see #unbox(Matrix)
     */
    public Matrix<Double> boxed() {
        final Double[][] c = new Double[rowCount][columnCount];

        if (!isEmpty()) {
            if (Matrices.shouldRunInParallel(this, elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
                Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int i = fromRow; i < toRow; i++) {
                        final double[] aa = a[i];
                        final Double[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = aa[j]; // NOSONAR
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final double[] aa = a[i];
                    final Double[] cc = c[i];

                    for (int j = 0; j < columnCount; j++) {
                        cc[j] = aa[j]; // NOSONAR
                    }
                }
            }
        }

        return Matrix.newResult(c, Double.class, columnCount);
    }

    /**
     * Converts this double matrix to an int matrix.
     * Each double value is narrowed to int by Java's double-to-int casting rules:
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
     * DoubleMatrix doubleMatrix = DoubleMatrix.wrap(new double[][] {{1.9, 2.1}, {3.5, 4.0}});
     * IntMatrix intMatrix = doubleMatrix.toIntMatrix();
     * intMatrix.get(0, 0);         // returns 1 (1.9 truncated toward zero)
     * intMatrix.get(1, 0);         // returns 3 (3.5 truncated toward zero)
     *
     * // Special values saturate / map per double-to-int casting:
     * DoubleMatrix special = DoubleMatrix.wrap(new double[][] {{Double.NaN, Double.POSITIVE_INFINITY}});
     * IntMatrix s = special.toIntMatrix();
     * s.get(0, 0);                 // returns 0 (NaN -> 0)
     * s.get(0, 1);                 // returns Integer.MAX_VALUE (+Infinity saturates)
     * }</pre>
     *
     * @return a new {@code IntMatrix} with values converted from double to int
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
                        final double[] aa = a[i];
                        final int[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = (int) aa[j];
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final double[] aa = a[i];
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
     * Converts this double matrix to a long matrix.
     * Each double value is narrowed to long by Java's double-to-long casting rules:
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
     * DoubleMatrix doubleMatrix = DoubleMatrix.wrap(new double[][] {{1.9, 2.1}, {3.5, 4.0}});
     * LongMatrix longMatrix = doubleMatrix.toLongMatrix();
     * longMatrix.get(0, 0);        // returns 1L (1.9 truncated toward zero)
     * longMatrix.get(1, 0);        // returns 3L (3.5 truncated toward zero)
     *
     * // Special values saturate / map per double-to-long casting:
     * DoubleMatrix special = DoubleMatrix.wrap(new double[][] {{Double.NaN, Double.NEGATIVE_INFINITY}});
     * LongMatrix s = special.toLongMatrix();
     * s.get(0, 0);                 // returns 0L (NaN -> 0)
     * s.get(0, 1);                 // returns Long.MIN_VALUE (-Infinity saturates)
     * }</pre>
     *
     * @return a new {@code LongMatrix} with values converted from double to long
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
                        final double[] aa = a[i];
                        final long[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = (long) aa[j];
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final double[] aa = a[i];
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
     * Converts this double matrix to a float matrix.
     * Each double value is narrowed to float by casting.
     *
     * <p><b>&#9888;&#65039; Warning:</b> This is a narrowing conversion that may lose precision.
     * Double values that cannot be exactly represented as float will be rounded
     * to the nearest float value. Values whose magnitude is too large to round to a
     * finite float (beyond the float rounding range, e.g. {@code Double.MAX_VALUE})
     * become {@code Float.POSITIVE_INFINITY} or {@code Float.NEGATIVE_INFINITY};
     * values only slightly above {@link Float#MAX_VALUE} round down to
     * {@code Float.MAX_VALUE}. {@code NaN} doubles remain {@code NaN}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix doubleMatrix = DoubleMatrix.wrap(new double[][] {{1.5, 2.5}, {3.0, 4.0}});
     * FloatMatrix floatMatrix = doubleMatrix.toFloatMatrix();
     * floatMatrix.get(0, 0);       // returns 1.5f
     * floatMatrix.get(1, 1);       // returns 4.0f
     *
     * // Magnitudes far beyond Float.MAX_VALUE overflow to Infinity:
     * DoubleMatrix big = DoubleMatrix.wrap(new double[][] {{Double.MAX_VALUE}});
     * boolean narrowedValueIsPositiveInfinity = big.toFloatMatrix().get(0, 0) == Float.POSITIVE_INFINITY; // true
     * }</pre>
     *
     * @return a new {@code FloatMatrix} with values converted from double to float
     */
    public FloatMatrix toFloatMatrix() {
        if (rowCount == 0 && columnCount == 0) {
            return FloatMatrix.empty();
        }

        final float[][] c = new float[rowCount][columnCount];

        if (!isEmpty()) {
            if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
                Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int i = fromRow; i < toRow; i++) {
                        final double[] aa = a[i];
                        final float[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = (float) aa[j];
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final double[] aa = a[i];
                    final float[] cc = c[i];

                    for (int j = 0; j < columnCount; j++) {
                        cc[j] = (float) aa[j];
                    }
                }
            }
        }

        return FloatMatrix.wrapResult(c, columnCount);
    }

    /**
     * Performs element-wise operation on two matrices using a binary operator.
     * The matrices must have the same dimensions. Corresponding elements from both matrices
     * are combined using the provided function to produce the result matrix.
     *
     * <p>This is a generalized element-wise operation. For the common element-wise operations of addition and
     * subtraction, consider using the dedicated methods {@link #add(DoubleMatrix)} and {@link #subtract(DoubleMatrix)};
     * for the linear-algebra matrix product (which is not an element-wise operation), use {@link #matrixMultiply(DoubleMatrix)}.</p>
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     * Creates a new matrix; the original matrices are not modified.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix1 = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}});
     * DoubleMatrix matrix2 = DoubleMatrix.wrap(new double[][] {{3.0, 4.0}});
     * DoubleMatrix product = matrix1.zipWith(matrix2, (a, b) -> a * b); // element-wise multiply: [[3.0, 8.0]]
     * product.get(0, 1);                                                // returns 8.0
     *
     * DoubleMatrix maxes = matrix1.zipWith(matrix2, Math::max);
     * maxes.get(0, 0);                   // returns 3.0
     * // Division by zero yields Infinity element-wise
     * DoubleMatrix zeros = DoubleMatrix.wrap(new double[][] {{0.0, 0.0}});
     * boolean quotientIsPositiveInfinity = matrix1.zipWith(zeros, (a, b) -> a / b).get(0, 0) == Double.POSITIVE_INFINITY; // true
     * matrix1.zipWith(DoubleMatrix.wrap(new double[][] {{1.0}}), (a, b) -> a + b);                                          // throws IllegalArgumentException (shape mismatch)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function may throw
     * @param other the second matrix (must have the same dimensions as this matrix)
     * @param zipFunction the binary operator to apply to corresponding elements; receives the
     *                    element from this matrix as first argument and the element from
     *                    {@code other} as second argument
     * @return a new {@code DoubleMatrix} with the results of the element-wise operation
     * @throws IllegalArgumentException if {@code other} is {@code null}, if its shape differs from this matrix's shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while combining values at a matrix position
     * @see #zipWith(DoubleMatrix, DoubleMatrix, Throwables.DoubleTernaryOperator)
     */
    public <E extends Exception> DoubleMatrix zipWith(final DoubleMatrix other, final Throwables.DoubleBinaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot zip matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_DOUBLE_MATRIX : wrapResult(new double[rowCount][columnCount], columnCount);
        }

        final double[][] otherData = other.a;
        final double[][] result = new double[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final double[] row = a[i];
                    final double[] otherRow = otherData[i];
                    final double[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsDouble(row[j], otherRow[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final double[] row = a[i];
                final double[] otherRow = otherData[i];
                final double[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = zipFunction.applyAsDouble(row[j], otherRow[j]);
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
     * DoubleMatrix matrix1 = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}});
     * DoubleMatrix matrix2 = DoubleMatrix.wrap(new double[][] {{3.0, 4.0}});
     * DoubleMatrix matrix3 = DoubleMatrix.wrap(new double[][] {{5.0, 6.0}});
     * DoubleMatrix sum = matrix1.zipWith(matrix2, matrix3, (a, b, c) -> a + b + c);
     * sum.get(0, 0);                     // returns 9.0
     * sum.get(0, 1);                     // returns 12.0
     *
     * DoubleMatrix fma = matrix1.zipWith(matrix2, matrix3, (a, b, c) -> a * b + c);
     * fma.get(0, 0);                                                                     // returns 8.0 (1*3 + 5)
     * matrix1.zipWith(matrix2, DoubleMatrix.wrap(new double[][] {{1.0}}), (a, b, c) -> a); // throws IllegalArgumentException (shape mismatch)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function may throw
     * @param other the second matrix (must have the same dimensions as this matrix)
     * @param third the third matrix (must have the same dimensions as this matrix)
     * @param zipFunction the ternary operator to apply to corresponding elements; receives the
     *                    element from this matrix as first argument, the element from
     *                    {@code other} as second argument, and the element from {@code third}
     *                    as third argument
     * @return a new {@code DoubleMatrix} with the results of the element-wise operation
     * @throws IllegalArgumentException if {@code other} is {@code null} or its shape differs from this matrix's shape,
     *         if {@code third} is {@code null} or its shape differs from this matrix's shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while combining values at a matrix position
     * @see #zipWith(DoubleMatrix, Throwables.DoubleBinaryOperator)
     */
    public <E extends Exception> DoubleMatrix zipWith(final DoubleMatrix other, final DoubleMatrix third, final Throwables.DoubleTernaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot zip matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);
        N.checkArgNotNull(third, cs.third);
        N.checkArgument(isSameShape(third), "Cannot zip matrices with different shapes: this is {}x{} but third is {}x{}", rowCount, columnCount,
                third.rowCount, third.columnCount);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_DOUBLE_MATRIX : wrapResult(new double[rowCount][columnCount], columnCount);
        }

        final double[][] otherData = other.a;
        final double[][] thirdData = third.a;
        final double[][] result = new double[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final double[] row = a[i];
                    final double[] otherRow = otherData[i];
                    final double[] thirdRow = thirdData[i];
                    final double[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsDouble(row[j], otherRow[j], thirdRow[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final double[] row = a[i];
                final double[] otherRow = otherData[i];
                final double[] thirdRow = thirdData[i];
                final double[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = zipFunction.applyAsDouble(row[j], otherRow[j], thirdRow[j]);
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0},
     *                                                       {4.0, 5.0, 6.0},
     *                                                       {7.0, 8.0, 9.0}});
     * matrix.mainDiagonalStream().toArray();   // returns [1.0, 5.0, 9.0]
     * matrix.mainDiagonalStream().sum();       // returns 15.0
     *
     * DoubleMatrix.empty().mainDiagonalStream().count();                      // returns 0 (empty stream)
     * DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}}).mainDiagonalStream().toArray(); // returns [1.0]
     * }</pre>
     *
     * @return a DoubleStream of main-diagonal elements, or an empty stream if the matrix is empty
     */
    @Override
    public DoubleStream mainDiagonalStream() {
        if (isEmpty()) {
            return DoubleStream.empty();
        }

        return mainDiagonalStream(a, diagonalLength());
    }

    /**
     * Returns a live element stream over the main diagonal without retaining the enclosing matrix instance.
     *
     * @param backingRows the matrix's backing rows
     * @param diagonalLength the positive number of diagonal elements to emit
     * @return a {@code DoubleStream} reading {@code backingRows[i][i]} on demand
     */
    private static DoubleStream mainDiagonalStream(final double[][] backingRows, final int diagonalLength) {
        return DoubleStream.of(new RowsBackedDoubleIterator(backingRows) {
            private int cursor = 0;

            @Override
            public boolean hasNext() {
                return cursor < diagonalLength;
            }

            /**
             * Returns the next item in this iterator's traversal.
             *
             * @return the next item
             * @throws NoSuchElementException if no items remain in this iterator
             */
            @Override
            public double nextDouble() throws NoSuchElementException {
                if (cursor >= diagonalLength) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int idx = cursor++;
                final double value = rows[idx][idx];

                if (cursor >= diagonalLength) {
                    rows = null;
                }

                return value;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0) {
                    return;
                }

                if (n < diagonalLength - cursor) {
                    cursor += (int) n;
                } else {
                    cursor = diagonalLength;
                    rows = null;
                }
            }

            @Override
            public long count() {
                final long remaining = diagonalLength - cursor;
                cursor = diagonalLength;
                rows = null;
                return remaining;
            }

            @Override
            public double[] toArray() {
                final int start = cursor;
                final int len = diagonalLength - start;
                final double[] result = new double[len];

                if (len > 0) {
                    final double[][] src = rows;

                    for (int i = 0; i < len; i++) {
                        final int idx = start + i;
                        result[i] = src[idx][idx];
                    }

                    cursor = diagonalLength;
                }

                rows = null;
                return result;
            }

            @Override
            public DoubleList toList() {
                return DoubleList.of(toArray());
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0},
     *                                                       {4.0, 5.0, 6.0},
     *                                                       {7.0, 8.0, 9.0}});
     * matrix.antiDiagonalStream().toArray();   // returns [3.0, 5.0, 7.0]
     * matrix.antiDiagonalStream().sum();       // returns 15.0
     *
     * DoubleMatrix.empty().antiDiagonalStream().count();                      // returns 0 (empty stream)
     * DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}}).antiDiagonalStream().toArray(); // returns [3.0]
     * }</pre>
     *
     * @return a DoubleStream of anti-diagonal elements, or an empty stream if the matrix is empty
     */
    @Override
    public DoubleStream antiDiagonalStream() {
        if (isEmpty()) {
            return DoubleStream.empty();
        }

        return antiDiagonalStream(a, diagonalLength(), columnCount);
    }

    /**
     * Returns a live element stream over the anti-diagonal without retaining the enclosing matrix instance.
     *
     * @param backingRows the matrix's backing rows
     * @param diagonalLength the positive number of anti-diagonal elements to emit
     * @param columnCount the matrix's positive column count
     * @return a {@code DoubleStream} reading {@code backingRows[i][columnCount - 1 - i]} on demand
     */
    private static DoubleStream antiDiagonalStream(final double[][] backingRows, final int diagonalLength, final int columnCount) {
        return DoubleStream.of(new RowsBackedDoubleIterator(backingRows) {
            private final int lastCol = columnCount - 1;
            private int cursor = 0;

            @Override
            public boolean hasNext() {
                return cursor < diagonalLength;
            }

            /**
             * Returns the next item in this iterator's traversal.
             *
             * @return the next item
             * @throws NoSuchElementException if no items remain in this iterator
             */
            @Override
            public double nextDouble() throws NoSuchElementException {
                if (cursor >= diagonalLength) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int idx = cursor++;
                final double result = rows[idx][lastCol - idx];

                if (cursor >= diagonalLength) {
                    rows = null;
                }

                return result;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0) {
                    return;
                }

                if (n < diagonalLength - cursor) {
                    cursor += (int) n;
                } else {
                    cursor = diagonalLength;
                    rows = null;
                }
            }

            @Override
            public long count() {
                final long remaining = diagonalLength - cursor;
                cursor = diagonalLength;
                rows = null;
                return remaining;
            }

            @Override
            public double[] toArray() {
                final int start = cursor;
                final int len = diagonalLength - start;
                final double[] result = new double[len];

                if (len > 0) {
                    final double[][] src = rows;

                    for (int i = 0; i < len; i++) {
                        final int idx = start + i;
                        result[i] = src[idx][lastCol - idx];
                    }

                    cursor = diagonalLength;
                }

                rows = null;
                return result;
            }

            @Override
            public DoubleList toList() {
                return DoubleList.of(toArray());
            }
        });
    }

    /**
     * Returns a stream of all elements in this matrix, traversed in row-major order (left to right, top to bottom).
     * Elements are streamed row by row from the top-left corner to the bottom-right corner.
     *
     * <p>This method is useful for processing all matrix elements sequentially
     * without concern for their row/column positions. The stream supports all
     * standard DoubleStream operations including sum, average, filter, map, etc.</p>
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does
     * not snapshot cell values. Changes made before an element is read are visible in the traversal.
     * Materializing the stream via {@code toArray()} or {@code toList()} throws {@link IllegalStateException}
     * if more than {@link Integer#MAX_VALUE} elements remain.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.rowMajorStream().toArray();   // returns [1.0, 2.0, 3.0, 4.0]
     * matrix.rowMajorStream().sum();       // returns 10.0
     *
     * DoubleMatrix.empty().rowMajorStream().count();                      // returns 0 (empty stream)
     * DoubleMatrix.wrap(new double[][] {{5.0}}).rowMajorStream().toArray(); // returns [5.0]
     * }</pre>
     *
     * @return a DoubleStream of all elements in row-major order, or an empty stream if the matrix is empty
     */
    @Override
    public DoubleStream rowMajorStream() {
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}, {5.0, 6.0}});
     * matrix.rowMajorStream(1, 3).toArray();   // returns [3.0, 4.0, 5.0, 6.0]
     * matrix.rowMajorStream(0, 1).toArray();   // returns [1.0, 2.0]
     *
     * matrix.rowMajorStream(1, 1).count();     // returns 0 (empty range)
     * matrix.rowMajorStream(0, 5);             // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @return a DoubleStream of elements from the specified row range, or an empty stream if the range or matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount}, or {@code fromRowIndex > toRowIndex}
     */
    @Override
    public DoubleStream rowMajorStream(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex || isEmpty()) {
            return DoubleStream.empty();
        }

        return rowMajorStream(a, fromRowIndex, toRowIndex, columnCount);
    }

    /**
     * Returns a live row-major element stream over {@code [fromRowIndex, toRowIndex)} without
     * retaining the enclosing matrix instance.
     *
     * @param backingRows the matrix's backing rows
     * @param fromRowIndex the validated starting row index (inclusive)
     * @param toRowIndex the validated ending row index (exclusive)
     * @param columnCount the matrix's positive column count
     * @return a {@code DoubleStream} over the selected rows in row-major order
     */
    private static DoubleStream rowMajorStream(final double[][] backingRows, final int fromRowIndex, final int toRowIndex, final int columnCount) {
        return DoubleStream.of(new RowsBackedDoubleIterator(backingRows) {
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
            public double nextDouble() throws NoSuchElementException {
                if (i >= toRowIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final double result = rows[i][j++];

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
                    final long offset = n + j;
                    i += (int) (offset / columnCount);
                    j = (int) (offset % columnCount);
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
            public double[] toArray() throws IllegalStateException {
                final int len = toArrayLength((long) (toRowIndex - i) * columnCount - j);
                final double[] c = new double[len];

                if (len == 0) {
                    rows = null;
                    return c;
                }

                final double[][] src = rows;
                int row = i;
                int col = j;
                int k = 0;

                while (k < len) {
                    final int chunk = N.min(columnCount - col, len - k);
                    System.arraycopy(src[row], col, c, k, chunk);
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
            public DoubleList toList() {
                return DoubleList.of(toArray());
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.columnMajorStream().toArray();   // returns [1.0, 3.0, 2.0, 4.0]
     * matrix.columnMajorStream().sum();       // returns 10.0
     *
     * DoubleMatrix.empty().columnMajorStream().count();                      // returns 0 (empty stream)
     * DoubleMatrix.wrap(new double[][] {{5.0}}).columnMajorStream().toArray(); // returns [5.0]
     * }</pre>
     *
     * @return a DoubleStream of all elements in column-major order, or an empty stream if the matrix is empty
     */
    @Override
    public DoubleStream columnMajorStream() {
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}, {4.0, 5.0, 6.0}});
     * matrix.columnMajorStream(1, 3).toArray();   // returns [2.0, 5.0, 3.0, 6.0]
     * matrix.columnMajorStream(0, 1).toArray();   // returns [1.0, 4.0]
     *
     * matrix.columnMajorStream(1, 1).count();     // returns 0 (empty range)
     * matrix.columnMajorStream(0, 5);             // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * }</pre>
     *
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a DoubleStream of elements from the specified column range in column-major order,
     *         or an empty stream if the range or matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
     */
    @Override
    public DoubleStream columnMajorStream(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex || isEmpty()) {
            return DoubleStream.empty();
        }

        return columnMajorStream(a, rowCount, fromColumnIndex, toColumnIndex);
    }

    /**
     * Returns a live column-major element stream over {@code [fromColumnIndex, toColumnIndex)} without
     * retaining the enclosing matrix instance.
     *
     * @param backingRows the matrix's backing rows
     * @param rowCount the matrix's positive row count
     * @param fromColumnIndex the validated starting column index (inclusive)
     * @param toColumnIndex the validated ending column index (exclusive)
     * @return a {@code DoubleStream} over the selected columns in column-major order
     */
    private static DoubleStream columnMajorStream(final double[][] backingRows, final int rowCount, final int fromColumnIndex, final int toColumnIndex) {
        return DoubleStream.of(new RowsBackedDoubleIterator(backingRows) {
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
            public double nextDouble() throws NoSuchElementException {
                if (j >= toColumnIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final double result = rows[i++][j];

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
            public double[] toArray() throws IllegalStateException {
                final int len = toArrayLength((long) (toColumnIndex - j) * rowCount - i);
                final double[] c = new double[len];

                if (len == 0) {
                    rows = null;
                    return c;
                }

                final double[][] src = rows;
                int k = 0;
                int col = j;

                if (i > 0) {
                    for (int r = i; r < rowCount; r++) {
                        c[k++] = src[r][col];
                    }

                    col++;
                }

                final int fullCols = toColumnIndex - col;

                if (rowCount == 1) {
                    if (fullCols > 0) {
                        System.arraycopy(src[0], col, c, k, fullCols);
                    }
                } else if (shouldTileTranspose(rowCount, fullCols)) {
                    // Cache-block remaining full columns so strided reads across row-major arrays stay L1/L2 cache-resident.
                    int baseOffset = k;

                    for (int col0 = col; col0 < toColumnIndex;) {
                        final int colEnd = toColumnIndex - col0 > TRANSPOSE_TILE_SIZE ? col0 + TRANSPOSE_TILE_SIZE : toColumnIndex;

                        for (int row0 = 0; row0 < rowCount;) {
                            final int rowEnd = rowCount - row0 > TRANSPOSE_TILE_SIZE ? row0 + TRANSPOSE_TILE_SIZE : rowCount;

                            for (int r = row0; r < rowEnd; r++) {
                                final double[] srcRow = src[r];
                                int destIndex = baseOffset + r;

                                for (int colIdx = col0; colIdx < colEnd; colIdx++) {
                                    c[destIndex] = srcRow[colIdx];
                                    destIndex += rowCount;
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
                            c[k++] = src[r][col];
                        }
                    }
                }

                i = 0;
                j = toColumnIndex;
                rows = null;
                return c;
            }

            @Override
            public DoubleList toList() {
                return DoubleList.of(toArray());
            }
        });
    }

    /**
     * Returns a stream of DoubleStream objects, where each DoubleStream represents a complete row.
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.rowStreams().count();                                    // returns 2 (one stream per row)
     * matrix.rowStreams().map(DoubleStream::sum).toList();            // returns [3.0, 7.0]
     * matrix.rowStreams().map(DoubleStream::toArray).toList().get(0); // returns [1.0, 2.0]
     *
     * DoubleMatrix.empty().rowStreams().count();     // returns 0 (no rows)
     * }</pre>
     *
     * @return a Stream of DoubleStream objects, one for each row in the matrix,
     *         or an empty stream when there are no rows (an {@code N x 0} matrix still yields one
     *         empty stream per row)
     * @see #rowMajorStream(int, int)
     */
    @Override
    public Stream<DoubleStream> rowStreams() {
        return rowStreams(0, rowCount);
    }

    /**
     * Returns a stream of DoubleStream objects for a range of rows.
     * Each DoubleStream in the result represents a complete row within the specified range.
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0}, {2.0}, {3.0}});
     * matrix.rowStreams(1, 3).count();                                    // returns 2 (rows 1 and 2)
     * matrix.rowStreams(1, 3).map(DoubleStream::toArray).toList().get(0); // returns [2.0]
     *
     * matrix.rowStreams(1, 1).count();              // returns 0 (empty range)
     * matrix.rowStreams(0, 5);                      // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @return a Stream of DoubleStream objects, one per selected row; empty only when the range
     *         is empty, with an empty inner stream for each row of an {@code N x 0} matrix
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     */
    @Override
    public Stream<DoubleStream> rowStreams(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex) {
            return Stream.empty();
        }

        if (columnCount == 0) {
            return emptyInnerStreams(toRowIndex - fromRowIndex, DoubleStream.class, DoubleStream::empty);
        }

        return rowStreams(a, fromRowIndex, toRowIndex);
    }

    /**
     * Returns a stream of row streams for positive-column matrices over {@code [fromRowIndex, toRowIndex)}
     * without retaining the enclosing matrix instance.
     *
     * @param backingRows the matrix's backing rows
     * @param fromRowIndex the validated starting row index (inclusive)
     * @param toRowIndex the validated ending row index (exclusive)
     * @return a {@code Stream<DoubleStream>} emitting one stream per selected row
     */
    private static Stream<DoubleStream> rowStreams(final double[][] backingRows, final int fromRowIndex, final int toRowIndex) {
        return Stream.of(new RowsBackedObjIterator<>(backingRows) {
            private int cursor = fromRowIndex;

            @Override
            public boolean hasNext() {
                return cursor < toRowIndex;
            }

            /**
             * Returns the next item in this iterator's traversal.
             *
             * @return the next item
             * @throws NoSuchElementException if no items remain in this iterator
             */
            @Override
            public DoubleStream next() throws NoSuchElementException {
                if (cursor >= toRowIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final DoubleStream stream = DoubleStream.of(rows[cursor++]);

                if (cursor >= toRowIndex) {
                    rows = null;
                }

                return stream;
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
            public List<DoubleStream> toList() {
                final int len = toRowIndex - cursor;
                final List<DoubleStream> result = new ArrayList<>(len);
                final double[][] src = rows;

                while (cursor < toRowIndex) {
                    result.add(DoubleStream.of(src[cursor++]));
                }

                rows = null;
                return result;
            }

            @SuppressWarnings("unchecked")
            @Override
            public <A> A[] toArray(A[] c) throws NullPointerException, ArrayStoreException {
                final int len = toRowIndex - cursor;
                final double[][] src = rows;
                c = prepareStreamArray(c, len, DoubleStream.class, () -> DoubleStream.of(src[cursor]));

                for (int k = 0; k < len; k++) {
                    c[k] = (A) DoubleStream.of(src[cursor++]);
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
     * Returns a stream of DoubleStream objects, where each DoubleStream represents a complete column.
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.columnStreams().count();                                    // returns 2 (one stream per column)
     * matrix.columnStreams().map(DoubleStream::sum).toList();            // returns [4.0, 6.0]
     * matrix.columnStreams().map(DoubleStream::toArray).toList().get(0); // returns [1.0, 3.0]
     *
     * DoubleMatrix.empty().columnStreams().count();  // returns 0 (no columns)
     * }</pre>
     *
     * @return a Stream of DoubleStream objects, one for each column in the matrix,
     *         or an empty stream when there are no columns (a {@code 0 x N} matrix still yields one
     *         empty stream per column)
     * @see #columnMajorStream(int, int)
     */
    @Override
    public Stream<DoubleStream> columnStreams() {
        return columnStreams(0, columnCount);
    }

    /**
     * Returns a stream of DoubleStream objects for a range of columns.
     * Each DoubleStream in the result represents a complete column within the specified range.
     *
     * <p>This method allows for processing a subset of columns
     * while maintaining the ability to work with complete columns as individual streams.</p>
     *
     * <p>Each inner stream reads its column from this matrix as it is consumed, so cell changes
     * and row swaps made before an element is read are visible. No cell values are snapshotted.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}, {4.0, 5.0, 6.0}});
     * matrix.columnStreams(1, 3).count();                                    // returns 2 (columns 1 and 2)
     * matrix.columnStreams(1, 3).map(DoubleStream::toArray).toList().get(0); // returns [2.0, 5.0]
     *
     * matrix.columnStreams(1, 1).count();           // returns 0 (empty range)
     * matrix.columnStreams(0, 5);                   // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * }</pre>
     *
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a Stream of DoubleStream objects, one per selected column; empty only when the range
     *         is empty, with an empty inner stream for each column of a {@code 0 x N} matrix
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
     */
    @Override
    public Stream<DoubleStream> columnStreams(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex) {
            return Stream.empty();
        }

        if (rowCount == 0) {
            return emptyInnerStreams(toColumnIndex - fromColumnIndex, DoubleStream.class, DoubleStream::empty);
        }

        return columnStreams(a, fromColumnIndex, toColumnIndex);
    }

    /**
     * Returns a stream of column streams for positive-row matrices over {@code [fromColumnIndex, toColumnIndex)}
     * without retaining the enclosing matrix instance.
     *
     * @param backingRows the matrix's backing rows
     * @param fromColumnIndex the validated starting column index (inclusive)
     * @param toColumnIndex the validated ending column index (exclusive)
     * @return a {@code Stream<DoubleStream>} emitting one stream per selected column
     */
    private static Stream<DoubleStream> columnStreams(final double[][] backingRows, final int fromColumnIndex, final int toColumnIndex) {
        return Stream.of(new RowsBackedObjIterator<>(backingRows) {
            private int cursor = fromColumnIndex;

            @Override
            public boolean hasNext() {
                return cursor < toColumnIndex;
            }

            /**
             * Returns the next item in this iterator's traversal.
             *
             * @return the next item
             * @throws NoSuchElementException if no items remain in this iterator
             */
            @Override
            public DoubleStream next() throws NoSuchElementException {
                if (cursor >= toColumnIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final DoubleStream stream = columnStream(rows, cursor++);

                if (cursor >= toColumnIndex) {
                    rows = null;
                }

                return stream;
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
            public List<DoubleStream> toList() {
                final int len = toColumnIndex - cursor;
                final List<DoubleStream> result = new ArrayList<>(len);
                final double[][] src = rows;

                while (cursor < toColumnIndex) {
                    result.add(columnStream(src, cursor++));
                }

                rows = null;
                return result;
            }

            @SuppressWarnings("unchecked")
            @Override
            public <A> A[] toArray(A[] c) throws NullPointerException, ArrayStoreException {
                final int len = toColumnIndex - cursor;
                final double[][] src = rows;
                c = prepareStreamArray(c, len, DoubleStream.class, () -> columnStream(src, cursor));

                for (int k = 0; k < len; k++) {
                    c[k] = (A) columnStream(src, cursor++);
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
     * Returns a live element stream over the specified column without retaining the enclosing matrix instance.
     *
     * @param backingRows the matrix's backing rows
     * @param columnIndex the validated 0-based column index
     * @return a {@code DoubleStream} reading {@code backingRows[0..rowCount)[columnIndex]} on demand,
     *         or an empty stream when {@code backingRows.length == 0}
     */
    private static DoubleStream columnStream(final double[][] backingRows, final int columnIndex) {
        final int rowCount = backingRows.length;

        if (rowCount == 0) {
            return DoubleStream.empty();
        }

        return DoubleStream.of(new RowsBackedDoubleIterator(backingRows) {
            private int cursor = 0;

            @Override
            public boolean hasNext() {
                return cursor < rowCount;
            }

            /**
             * Returns the next item in this iterator's traversal.
             *
             * @return the next item
             * @throws NoSuchElementException if no items remain in this iterator
             */
            @Override
            public double nextDouble() throws NoSuchElementException {
                if (cursor >= rowCount) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final double value = rows[cursor++][columnIndex];

                if (cursor >= rowCount) {
                    rows = null;
                }

                return value;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0) {
                    return;
                }

                if (n < rowCount - cursor) {
                    cursor += (int) n;
                } else {
                    cursor = rowCount;
                    rows = null;
                }
            }

            @Override
            public long count() {
                final long remaining = rowCount - cursor;
                cursor = rowCount;
                rows = null;
                return remaining;
            }

            @Override
            public double[] toArray() {
                final int start = cursor;
                final int len = rowCount - start;
                final double[] result = new double[len];

                if (len > 0) {
                    final double[][] src = rows;

                    for (int i = 0; i < len; i++) {
                        result[i] = src[start + i][columnIndex];
                    }

                    cursor = rowCount;
                }

                rows = null;
                return result;
            }

            @Override
            public DoubleList toList() {
                return DoubleList.of(toArray());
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
    protected int length(final double[] row) {
        return row == null ? 0 : row.length;
    }

    @Override
    int elementBytes() {
        return Double.BYTES;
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
     * or accumulating). Use {@link #map(Throwables.DoubleUnaryOperator)} to create a transformed matrix,
     * or {@link #updateAll(Throwables.DoubleUnaryOperator)} to modify this matrix in place.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * java.util.concurrent.atomic.DoubleAdder sum = new java.util.concurrent.atomic.DoubleAdder();
     * matrix.forEach(value -> sum.add(value));
     * sum.sum();                          // returns 10.0
     *
     * java.util.concurrent.atomic.AtomicInteger count = new java.util.concurrent.atomic.AtomicInteger();
     * matrix.forEach(value -> count.incrementAndGet());
     * count.get();                       // returns 4
     * DoubleMatrix.empty().forEach(value -> count.incrementAndGet());
     * count.get();                       // still returns 4 (no elements)
     * }</pre>
     *
     * @param <E> the type of exception that the action may throw
     * @param action the action to perform on each element; must not be {@code null}
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a matrix element
     * @see #forEach(int, int, int, int, Throwables.DoubleConsumer)
     */
    public <E extends Exception> void forEach(final Throwables.DoubleConsumer<E> action) throws IllegalArgumentException, E {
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
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0},
     *                                                       {4.0, 5.0, 6.0},
     *                                                       {7.0, 8.0, 9.0}});
     * java.util.concurrent.atomic.DoubleAdder sum = new java.util.concurrent.atomic.DoubleAdder();
     * matrix.forEach(0, 2, 0, 2, sum::add);   // visits 1.0, 2.0, 4.0, 5.0
     * double selectedSum = sum.sum();         // 12.0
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
            final Throwables.DoubleConsumer<E> action) throws IndexOutOfBoundsException, IllegalArgumentException, E {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);
        N.checkArgNotNull(action, cs.action);

        if (fromRowIndex == toRowIndex || fromColumnIndex == toColumnIndex) {
            return;
        }

        if (Matrices.shouldRunInParallel(this, ((long) (toRowIndex - fromRowIndex)) * (toColumnIndex - fromColumnIndex))) {
            Matrices.forEachBlockInParallel(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final double[] currentRow = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        action.accept(currentRow[j]);
                    }
                }
            });
        } else {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final double[] currentRow = a[i];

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

        final StringBuilder sb = Objectory.createStringBuilder(estimateStringCapacity(rowCount, elementCount, 10));

        try {
            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    sb.append(ARRAY_PRINT_SEPARATOR);
                }

                final double[] row = a[i];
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
     * {@link Double#doubleToLongBits(double)} semantics (the same rule used by
     * {@link java.util.Arrays#hashCode(double[])}), so all {@code NaN} bit patterns hash identically
     * while {@code +0.0} and {@code -0.0} hash differently, matching {@link #equals(Object)}. A matrix
     * with no rows but some columns has no contents to hash, so its column count participates instead, keeping
     * {@code 0 x 3} and {@code 0 x 5} -- which {@code equals} distinguishes -- apart.
     * Matrices with the same dimensions and element values will have equal hash codes,
     * consistent with the {@link #equals(Object)} method.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix1 = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * DoubleMatrix matrix2 = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * boolean sameHash = matrix1.hashCode() == matrix2.hashCode(); // true (equal content)
     *
     * DoubleMatrix matrix3 = DoubleMatrix.wrap(new double[][] {{9.0, 2.0}, {3.0, 4.0}});
     * boolean sameHashForDifferentContent = matrix1.hashCode() == matrix3.hashCode(); // false for these values
     * DoubleMatrix.empty().hashCode();                                                // returns 1 (stable hash of the empty matrix)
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
            return emptyRowsHashCode(rowCount);
        }

        int result = 1;

        for (final double[] row : a) {
            result = 31 * result + java.util.Arrays.hashCode(row);
        }

        return result;
    }

    /**
     * Compares this matrix to the specified object for equality.
     * Returns {@code true} if the given object is also a {@code DoubleMatrix} with the same dimensions
     * (same {@code rowCount} and {@code columnCount}) and all corresponding elements are equal.
     *
     * <p>Element comparison uses {@link Double#doubleToLongBits(double)} semantics
     * (the same rule used by {@link java.util.Arrays#equals(double[], double[])}):
     * {@code NaN} <em>is</em> considered equal to {@code NaN}, and {@code +0.0} is
     * <em>not</em> considered equal to {@code -0.0}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix m1 = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * DoubleMatrix m2 = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * m1.equals(m2);                                                       // returns true
     * m1.equals(DoubleMatrix.wrap(new double[][] {{9.0, 2.0}, {3.0, 4.0}})); // returns false (different content)
     *
     * // doubleToLongBits semantics: NaN equals NaN, but +0.0 does NOT equal -0.0
     * DoubleMatrix.wrap(new double[][] {{Double.NaN}}).equals(DoubleMatrix.wrap(new double[][] {{Double.NaN}})); // returns true
     * DoubleMatrix.wrap(new double[][] {{0.0}}).equals(DoubleMatrix.wrap(new double[][] {{-0.0}}));              // returns false
     * m1.equals(null);                                                                                       // returns false
     * m1.equals("not a matrix");                                                                             // returns false
     * }</pre>
     *
     * @param obj the object to compare with (may be {@code null})
     * @return {@code true} if {@code obj} is a {@code DoubleMatrix} of the same shape and content, {@code false} otherwise
     */
    @Override
    public boolean equals(final Object obj) {
        if (this == obj) {
            return true;
        }

        if (obj instanceof final DoubleMatrix another) {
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
     * elements separated by commas and spaces. Any zero-row matrix (including {@code 0 x N})
     * renders as {@code "[]"}, while an {@code N x 0} matrix renders {@code N} empty bracket pairs
     * (for example {@code "[[], []]"} for {@code 2 x 0}).
     *
     * <p>The format is suitable for debugging and logging. For pretty-printed output
     * with each row on a separate line, use {@link #println()} instead.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix matrix = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * matrix.toString();            // returns "[[1.0, 2.0], [3.0, 4.0]]"
     *
     * DoubleMatrix.empty().toString();                                                     // returns "[]"
     * DoubleMatrix.wrap(new double[][] {{Double.NaN, Double.NEGATIVE_INFINITY}}).toString(); // returns "[[NaN, -Infinity]]"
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

        final StringBuilder sb = Objectory.createStringBuilder(estimateStringCapacity(rowCount, elementCount, 10));

        try {
            sb.append('[');

            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    sb.append(", ");
                }

                final double[] row = a[i];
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
    private abstract static class RowsBackedDoubleIterator extends DoubleIteratorEx {
        /** The backing rows, or {@code null} once the iterator no longer needs them. */
        double[][] rows;

        RowsBackedDoubleIterator(final double[][] rows) {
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
        double[][] rows;

        RowsBackedObjIterator(final double[][] rows) {
            this.rows = rows;
        }
    }
}
