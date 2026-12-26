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

import java.util.NoSuchElementException;
import java.util.random.RandomGenerator;

import com.landawn.abacus.util.Arrays;
import com.landawn.abacus.util.FloatList;
import com.landawn.abacus.util.InternalUtil;
import com.landawn.abacus.util.N;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.u.OptionalFloat;
import com.landawn.abacus.util.stream.FloatIteratorEx;
import com.landawn.abacus.util.stream.FloatStream;
import com.landawn.abacus.util.stream.Stream;

/**
 * A mutable, rectangular matrix of single-precision values with {@code float[][]} storage.
 *
 * <h2>Storage and shape</h2>
 *
 * <p>The constructor and {@link #wrap(float[]...)} require distinct, non-null rows of equal
 * length. They copy the outer array and share the rows. Cell changes are visible in both
 * directions. Replacing a row in the caller's outer array leaves the matrix unchanged.
 * {@link #copyOf(float[]...)} copies each row separately, even when a row appears more than once.</p>
 *
 * <p>Row and column indexes start at zero. Row and column ranges include the start and
 * exclude the end. {@link #rowView(int)} shares a row with the matrix.
 * {@link #rowCopy(int)} and {@link #columnCopy(int)} return independent arrays.</p>
 *
 * <p>{@link #resize(int, int)} and {@link #reshapeAndPad(int, int)} fill new cells with
 * {@code 0.0f}. {@link #reshape(int, int)} preserves the cell count.</p>
 *
 * <p>Maps and conversions allocate independent rows and preserve both dimensions, including
 * {@code 0 x N} and {@code N x 0}. A {@code 0 x 0} primitive result uses the result type's
 * shared empty instance, such as {@link #empty()} for this type.</p>
 *
 * <h2>Arithmetic and reductions</h2>
 *
 * <p>{@link #add(FloatMatrix)} and {@link #subtract(FloatMatrix)} operate cell by cell.
 * {@link #matrixMultiply(FloatMatrix)} accumulates each dot product in {@code float} precision
 * in increasing inner-index order. {@link #addWidened(FloatMatrix)},
 * {@link #subtractWidened(FloatMatrix)}, and {@link #matrixMultiplyWidened(FloatMatrix)} perform
 * the corresponding operations in {@code double} precision and return a {@link DoubleMatrix}
 * directly without allocating temporary widened operands. Under IEEE 754, multiplying zero by
 * infinity produces NaN.
 * {@link #equals(Object)} uses {@link Float#floatToIntBits(float)} semantics. All NaN values
 * compare equal. The two signed zeros compare unequal.</p>
 *
 * <p>{@code rowMajorStream().sum()} returns a {@code double} total. Use
 * {@link #rowStreams()} and {@link #columnStreams()} for per-row and per-column reductions.</p>
 *
 * <h2>Conversions</h2>
 *
 * <p>{@link #boxed()} returns a {@code Matrix<Float>}. {@link #unbox(Matrix)} converts
 * {@code null} cells to {@code 0.0f}. {@link #mapToObj(Throwables.FloatFunction, Class)}
 * maps cells to a reference type. Both {@code boxed()} and {@code mapToObj} retain the
 * result element type even for an empty matrix.</p>
 *
 * <p>{@link #toDoubleMatrix()} preserves every finite {@code float} value.
 * {@link #toIntMatrix()} and {@link #toLongMatrix()} use Java's narrowing conversions.</p>
 *
 * <p>{@code IntMatrix.range(...).toFloatMatrix()} represents every integer from
 * &minus;2<sup>24</sup> to 2<sup>24</sup> inclusive. Beyond that range, adjacent integers
 * can round to the same {@code float}, as {@code 16_777_216} and {@code 16_777_217} do.
 * For fractional steps, compute each value from its index to avoid cumulative rounding error.</p>
 *
 * <h2>Example</h2>
 *
 * <pre>{@code
 * FloatMatrix indices = IntMatrix.range(0, 4).toFloatMatrix();
 * FloatMatrix times = indices.map(i -> i * 0.25f);
 * assert times.get(0, 3) == 0.75f;
 * assert times.rowMajorStream().sum() == 1.5;
 * }</pre>
 *
 * @see AbstractMatrix
 * @see Matrices
 * @see Matrix
 * @see BooleanMatrix
 * @see ByteMatrix
 * @see CharMatrix
 * @see ShortMatrix
 * @see IntMatrix
 * @see LongMatrix
 * @see DoubleMatrix
 */
public final class FloatMatrix extends AbstractMatrix<float[], FloatList, FloatStream, Stream<FloatStream>, FloatMatrix> {

    /** The shared {@code 0 x 0} float matrix returned by {@link #empty()} and factories producing a {@code 0 x 0} result. */
    private static final FloatMatrix EMPTY_FLOAT_MATRIX = new FloatMatrix(new float[0][0]);

    /**
     * Bounded chunk length for packing a single right-hand column during floating-point matrix-vector
     * products (16 KB of {@code float}s, fitting in L1 cache while preserving strictly ascending {@code k} order).
     */
    private static final int MATRIX_VECTOR_PACK_CHUNK = 4096;

    /**
     * Number of right-hand cells (256 KB of {@code float}s) a matrix product reads for every row before moving to the next inner
     * indexes. It reads eight right-hand rows if those have more cells.
     */
    private static final int MATRIX_MULTIPLY_BLOCK_CELLS = 1 << 16;

    /**
     * Result width from which a product combines four inner indexes per result row instead of sharing one inner index among
     * four result rows. Both visit the inner indexes in ascending order, so the choice does not affect any result.
     */
    private static final int MATRIX_MULTIPLY_ROW_KERNEL_MIN_COLUMNS = 32;

    /**
     * Constructs a matrix that shares the supplied row arrays.
     * The constructor copies the outer array. Replacing a row in {@code a} leaves the matrix
     * unchanged. Changes to a shared row are visible to both the caller and the matrix.
     * Use {@link #copyOf(float[]...)} for independent rows.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * float[][] data = {{1.0f, 2.0f}, {3.0f, 4.0f}};
     * FloatMatrix matrix = new FloatMatrix(data);
     * matrix.get(0, 0);                          // returns 1.0f
     * data[0][0] = 9.0f;                         // the first row is shared
     * matrix.get(0, 0);                          // returns 9.0f (change is visible)
     *
     * new FloatMatrix(null);                                 // throws IllegalArgumentException
     * new FloatMatrix(new float[0][0]).isEmpty();            // returns true
     * new FloatMatrix(new float[][] {{1.0f}, {2.0f, 3.0f}}); // throws IllegalArgumentException (not rectangular)
     * }</pre>
     *
     * @param a the rectangular array of distinct rows to share
     * @throws IllegalArgumentException if {@code a} or any row is {@code null}, the rows have different lengths,
     *         or two positions reference the same row array
     * @see #wrap(float[]...)
     */
    public FloatMatrix(final float[][] a) throws IllegalArgumentException {
        super(a, float.class);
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
        super(a, float.class, columnCount);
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
        super(a, float.class, columnCount, rowsAreKnownDistinct);
    }

    /**
     * Canonicalizes a derived result: a genuinely {@code 0 x 0} result becomes the shared empty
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

    /** Returns a zero-filled result for a validated shape, sharing only the 0 x 0 singleton. */
    static FloatMatrix newBlankResult(final int rowCount, final int columnCount) {
        return rowCount == 0 && columnCount == 0 ? EMPTY_FLOAT_MATRIX : wrapResult(newRows(rowCount, columnCount), columnCount);
    }

    /**
     * Allocates a validated shape one row at a time. This avoids the cost of a
     * multidimensional allocation on tall matrices and keeps zero-length rows distinct.
     */
    static float[][] newRows(final int rowCount, final int columnCount) {
        final float[][] rows = new float[rowCount][];
        for (int i = 0; i < rowCount; i++) {
            rows[i] = new float[columnCount];
        }
        return rows;
    }

    /**
     * Returns the shared {@code 0 x 0} matrix.
     * A matrix with only one zero dimension is also empty and retains its other dimension.
     *
     * <p>Java arrays with no rows carry no column count. Wrapping or copying
     * {@code new float[0][n]} yields this singleton. To create a {@code 0 x n} matrix,
     * use {@code FloatMatrix.empty().resize(0, n)}.</p>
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
     * @return the shared {@code 0 x 0} matrix
     * @see #isEmpty()
     */
    public static FloatMatrix empty() {
        return EMPTY_FLOAT_MATRIX;
    }

    /**
     * Wraps the supplied rows in a matrix.
     * The outer array is copied. Replacing a row in {@code a} leaves the matrix unchanged.
     * Changes to a shared row are visible to both the caller and the matrix.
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
     * @param a the rectangular array of distinct rows to share
     * @return a matrix sharing the supplied rows, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null}, the rows have different lengths,
     *         or two positions reference the same row array
     * @see #copyOf(float[]...)
     */
    public static FloatMatrix wrap(final float[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);
        return a.length == 0 ? EMPTY_FLOAT_MATRIX : new FloatMatrix(a);
    }

    /**
     * Copies the supplied rows into a matrix with independent storage.
     * Each row is copied separately, so the same input array can appear in multiple positions.
     * Changing a cell in the input or the matrix leaves the other unchanged.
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
     * @param a the rectangular array of rows to copy
     * @return a matrix with independent copies of the rows, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null} or the rows have different lengths
     * @see #wrap(float[]...)
     * @see #copy()
     */
    public static FloatMatrix copyOf(final float[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        final float[][] rows = snapshotRectangularRows(a);
        final int columnCount = rows[0].length;

        for (int i = 0; i < rows.length; i++) {
            rows[i] = columnCount == 0 ? new float[0] : rows[i].clone();
        }

        return wrapResult(rows, columnCount);
    }

    /**
     * Creates a matrix by converting the supplied {@code int} values to {@code float}.
     * A {@code float} has 24 bits of significand precision. Integers with magnitude greater than
     * 2<sup>24</sup> may round to the nearest representable value. For example,
     * {@code Integer.MAX_VALUE} rounds to 2<sup>31</sup>. All {@code int} values are within the finite
     * range of {@code float}.
     *
     * <p>Repeated input rows are allowed. Each occurrence becomes an independent result row.
     * Later changes to the source array leave the matrix unchanged.
     * The conversion may run in parallel for large matrices.</p>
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
     * @param a the rectangular array of rows to convert
     * @return a matrix with the converted values, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null} or the rows have different lengths
     * @see IntMatrix#toFloatMatrix()
     * @see #from(long[]...)
     * @see #from(byte[]...)
     * @see #from(short[]...)
     * @see #from(char[]...)
     */
    public static FloatMatrix from(final int[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        if (a.length == 1) {
            final int[] firstRow = requireRow(a[0], 0);
            return fromRows(new int[][] { firstRow }, firstRow.length);
        }

        final int[][] rows = snapshotRectangularRows(a);
        return fromRows(rows, rows[0].length);
    }

    /** Converts a validated snapshot or matrix backing rows, retaining the width of zero-row inputs. */
    static FloatMatrix fromRows(final int[][] rows, final int columnCount) {
        final int rowCount = rows.length;
        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        final float[][] result;
        if (Matrices.shouldRunInParallelUnchecked((long) rowCount * columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            result = newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final int[] sourceRow = rows[i];
                    final float[] targetRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        targetRow[j] = sourceRow[j]; // NOSONAR
                    }
                }
            });
        } else if (columnCount == 1) {
            result = new float[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = new float[] { rows[i][0] }; // NOSONAR
            }
        } else {
            result = new float[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = widenRow(rows[i]);
            }
        }

        return wrapResult(result, columnCount);
    }

    private static float[] widenRow(final int[] sourceRow) {
        final float[] targetRow = new float[sourceRow.length];

        for (int j = 0; j < sourceRow.length; j++) {
            targetRow[j] = sourceRow[j]; // NOSONAR
        }

        return targetRow;
    }

    /**
     * Creates a matrix by converting the supplied {@code long} values to {@code float}.
     * A {@code float} has 24 bits of significand precision. Integers with magnitude greater than
     * 2<sup>24</sup> may round to the nearest representable value. For example,
     * {@code Long.MAX_VALUE} rounds to 2<sup>63</sup>. All {@code long} values are within the finite
     * range of {@code float}.
     *
     * <p>Repeated input rows are allowed. Each occurrence becomes an independent result row.
     * Later changes to the source array leave the matrix unchanged.
     * The conversion may run in parallel for large matrices.</p>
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
     * @param a the rectangular array of rows to convert
     * @return a matrix with the converted values, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null} or the rows have different lengths
     * @see LongMatrix#toFloatMatrix()
     * @see #from(int[]...)
     * @see #from(byte[]...)
     * @see #from(short[]...)
     * @see #from(char[]...)
     */
    public static FloatMatrix from(final long[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        if (a.length == 1) {
            final long[] firstRow = requireRow(a[0], 0);
            return fromRows(new long[][] { firstRow }, firstRow.length);
        }

        final long[][] rows = snapshotRectangularRows(a);
        return fromRows(rows, rows[0].length);
    }

    /** Converts a validated snapshot or matrix backing rows, retaining the width of zero-row inputs. */
    static FloatMatrix fromRows(final long[][] rows, final int columnCount) {
        final int rowCount = rows.length;
        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        final float[][] result;
        if (Matrices.shouldRunInParallelUnchecked((long) rowCount * columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            result = newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] sourceRow = rows[i];
                    final float[] targetRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        targetRow[j] = sourceRow[j]; // NOSONAR
                    }
                }
            });
        } else if (columnCount == 1) {
            result = new float[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = new float[] { rows[i][0] }; // NOSONAR
            }
        } else {
            result = new float[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = widenRow(rows[i]);
            }
        }

        return wrapResult(result, columnCount);
    }

    private static float[] widenRow(final long[] sourceRow) {
        final float[] targetRow = new float[sourceRow.length];

        for (int j = 0; j < sourceRow.length; j++) {
            targetRow[j] = sourceRow[j]; // NOSONAR
        }

        return targetRow;
    }

    /**
     * Creates a matrix by converting the supplied {@code byte} values to {@code float}.
     * Every {@code byte} value is exactly representable with the 24 bits of significand precision
     * of a {@code float}.
     *
     * <p>Repeated input rows are allowed. Each occurrence becomes an independent result row.
     * Later changes to the source array leave the matrix unchanged.
     * The conversion may run in parallel for large matrices.</p>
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
     * @param a the rectangular array of rows to convert
     * @return a matrix with the converted values, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null} or the rows have different lengths
     * @see ByteMatrix#toFloatMatrix()
     * @see #from(int[]...)
     * @see #from(long[]...)
     * @see #from(short[]...)
     * @see #from(char[]...)
     */
    public static FloatMatrix from(final byte[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        if (a.length == 1) {
            final byte[] firstRow = requireRow(a[0], 0);
            return fromRows(new byte[][] { firstRow }, firstRow.length);
        }

        final byte[][] rows = snapshotRectangularRows(a);
        return fromRows(rows, rows[0].length);
    }

    /** Converts a validated snapshot or matrix backing rows, retaining the width of zero-row inputs. */
    static FloatMatrix fromRows(final byte[][] rows, final int columnCount) {
        final int rowCount = rows.length;
        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        final float[][] result;
        if (Matrices.shouldRunInParallelUnchecked((long) rowCount * columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            result = newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final byte[] sourceRow = rows[i];
                    final float[] targetRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        targetRow[j] = sourceRow[j]; // NOSONAR
                    }
                }
            });
        } else if (columnCount == 1) {
            result = new float[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = new float[] { rows[i][0] }; // NOSONAR
            }
        } else {
            result = new float[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = widenRow(rows[i]);
            }
        }

        return wrapResult(result, columnCount);
    }

    private static float[] widenRow(final byte[] sourceRow) {
        final float[] targetRow = new float[sourceRow.length];

        for (int j = 0; j < sourceRow.length; j++) {
            targetRow[j] = sourceRow[j]; // NOSONAR
        }

        return targetRow;
    }

    /**
     * Creates a matrix by converting the supplied {@code short} values to {@code float}.
     * Every {@code short} value is exactly representable with the 24 bits of significand precision
     * of a {@code float}.
     *
     * <p>Repeated input rows are allowed. Each occurrence becomes an independent result row.
     * Later changes to the source array leave the matrix unchanged.
     * The conversion may run in parallel for large matrices.</p>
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
     * @param a the rectangular array of rows to convert
     * @return a matrix with the converted values, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null} or the rows have different lengths
     * @see ShortMatrix#toFloatMatrix()
     * @see #from(int[]...)
     * @see #from(long[]...)
     * @see #from(byte[]...)
     * @see #from(char[]...)
     */
    public static FloatMatrix from(final short[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        if (a.length == 1) {
            final short[] firstRow = requireRow(a[0], 0);
            return fromRows(new short[][] { firstRow }, firstRow.length);
        }

        final short[][] rows = snapshotRectangularRows(a);
        return fromRows(rows, rows[0].length);
    }

    /** Converts a validated snapshot or matrix backing rows, retaining the width of zero-row inputs. */
    static FloatMatrix fromRows(final short[][] rows, final int columnCount) {
        final int rowCount = rows.length;
        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        final float[][] result;
        if (Matrices.shouldRunInParallelUnchecked((long) rowCount * columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            result = newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final short[] sourceRow = rows[i];
                    final float[] targetRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        targetRow[j] = sourceRow[j]; // NOSONAR
                    }
                }
            });
        } else if (columnCount == 1) {
            result = new float[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = new float[] { rows[i][0] }; // NOSONAR
            }
        } else {
            result = new float[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = widenRow(rows[i]);
            }
        }

        return wrapResult(result, columnCount);
    }

    private static float[] widenRow(final short[] sourceRow) {
        final float[] targetRow = new float[sourceRow.length];

        for (int j = 0; j < sourceRow.length; j++) {
            targetRow[j] = sourceRow[j]; // NOSONAR
        }

        return targetRow;
    }

    /**
     * Creates a matrix by converting the supplied {@code char} values to {@code float}.
     * Each UTF-16 code unit becomes its unsigned numeric value in {@code [0, 65535]}.
     * For example, {@code 'A'} has the value {@code 65}. The conversion is exact.
     *
     * <p>Repeated input rows are allowed. Each occurrence becomes an independent result row.
     * Later changes to the source array leave the matrix unchanged.
     * The conversion may run in parallel for large matrices.</p>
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
     * @param a the rectangular array of rows to convert
     * @return a matrix with the converted values, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null} or the rows have different lengths
     * @see CharMatrix#toFloatMatrix()
     * @see #from(int[]...)
     * @see #from(long[]...)
     * @see #from(byte[]...)
     * @see #from(short[]...)
     */
    public static FloatMatrix from(final char[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        if (a.length == 1) {
            final char[] firstRow = requireRow(a[0], 0);
            return fromRows(new char[][] { firstRow }, firstRow.length);
        }

        final char[][] rows = snapshotRectangularRows(a);
        return fromRows(rows, rows[0].length);
    }

    /** Converts a validated snapshot or matrix backing rows, retaining the width of zero-row inputs. */
    static FloatMatrix fromRows(final char[][] rows, final int columnCount) {
        final int rowCount = rows.length;
        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        final float[][] result;
        if (Matrices.shouldRunInParallelUnchecked((long) rowCount * columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            result = newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final char[] sourceRow = rows[i];
                    final float[] targetRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        targetRow[j] = sourceRow[j]; // NOSONAR
                    }
                }
            });
        } else if (columnCount == 1) {
            result = new float[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = new float[] { rows[i][0] }; // NOSONAR
            }
        } else {
            result = new float[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = widenRow(rows[i]);
            }
        }

        return wrapResult(result, columnCount);
    }

    private static float[] widenRow(final char[] sourceRow) {
        final float[] targetRow = new float[sourceRow.length];

        for (int j = 0; j < sourceRow.length; j++) {
            targetRow[j] = sourceRow[j]; // NOSONAR
        }

        return targetRow;
    }

    /**
     * Creates a {@code 1 x columnCount} matrix of random {@code float} values.
     * Values are uniformly distributed in {@code [0.0f, 1.0f)}.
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
     * @param columnCount the non-negative number of columns
     * @return a matrix of shape {@code 1 x columnCount}, including {@code 1 x 0} when the row is empty
     * @throws IllegalArgumentException if {@code columnCount} is negative
     * @see #randomRow(int, RandomGenerator)
     * @see #random(int, int)
     */
    public static FloatMatrix randomRow(final int columnCount) throws IllegalArgumentException {
        return randomRow(columnCount, defaultRandomGenerator());
    }

    /**
     * Creates a {@code 1 x columnCount} matrix of random {@code float} values using the supplied generator.
     * With a uniform generator, values are uniformly distributed in {@code [0.0f, 1.0f)}.
     *
     * <p>Each cell uses one call to {@link RandomGenerator#nextFloat()}
     * from left to right.
     * An empty matrix consumes no random values. Use a deterministically seeded generator
     * for reproducible results.</p>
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
     * @param columnCount the non-negative number of columns
     * @param randomGenerator the source of random values
     * @return a matrix of shape {@code 1 x columnCount}, including {@code 1 x 0} when the row is empty
     * @throws IllegalArgumentException if {@code columnCount} is negative or {@code randomGenerator} is {@code null}
     * @throws RuntimeException if the generator throws while producing a value
     * @see #randomRow(int)
     * @see #random(int, int, RandomGenerator)
     */
    public static FloatMatrix randomRow(final int columnCount, final RandomGenerator randomGenerator) throws IllegalArgumentException, RuntimeException {
        return random(1, columnCount, randomGenerator);
    }

    /**
     * Creates a {@code rowCount x columnCount} matrix of random {@code float} values.
     * Values are uniformly distributed in {@code [0.0f, 1.0f)}.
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
     * @param rowCount the non-negative number of rows
     * @param columnCount the non-negative number of columns
     * @return a matrix of shape {@code rowCount x columnCount}, or {@link #empty()} when both dimensions are zero
     * @throws IllegalArgumentException if either dimension is negative
     * @see #random(int, int, RandomGenerator)
     * @see #randomRow(int)
     */
    public static FloatMatrix random(final int rowCount, final int columnCount) throws IllegalArgumentException {
        return random(rowCount, columnCount, defaultRandomGenerator());
    }

    /**
     * Creates a {@code rowCount x columnCount} matrix of random {@code float} values using the supplied generator.
     * With a uniform generator, values are uniformly distributed in {@code [0.0f, 1.0f)}.
     *
     * <p>Each cell uses one call to {@link RandomGenerator#nextFloat()}
     * in row-major order.
     * An empty matrix consumes no random values. Use a deterministically seeded generator
     * for reproducible results.</p>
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
     * @param rowCount the non-negative number of rows
     * @param columnCount the non-negative number of columns
     * @param randomGenerator the source of random values
     * @return a matrix of shape {@code rowCount x columnCount}, or {@link #empty()} when both dimensions are zero
     * @throws IllegalArgumentException if either dimension is negative or {@code randomGenerator} is {@code null}
     * @throws RuntimeException if the generator throws while producing a value
     * @see #random(int, int)
     * @see #randomRow(int, RandomGenerator)
     */
    public static FloatMatrix random(final int rowCount, final int columnCount, final RandomGenerator randomGenerator)
            throws IllegalArgumentException, RuntimeException {
        checkNonNegativeShape(rowCount, columnCount);
        N.checkArgNotNull(randomGenerator, cs.randomGenerator);

        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        // Draw cell (0, 0) before allocating the outer table and each row's first cell before
        // allocating that row, so a failing generator avoids wasting heap while preserving row-major order.
        final float firstValue = randomGenerator.nextFloat();
        final float[][] a = new float[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final float firstCell = i == 0 ? firstValue : randomGenerator.nextFloat();
            final float[] row = new float[columnCount];
            row[0] = firstCell;

            for (int j = 1; j < columnCount; j++) {
                row[j] = randomGenerator.nextFloat();
            }

            a[i] = row;
        }

        return wrapResult(a, columnCount);
    }

    /**
     * Creates a square matrix by copying {@code mainDiagonal} onto the main diagonal.
     * The values run from top to bottom starting at the upper-left corner.
     * All other cells contain {@code 0.0f}.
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
     * @param mainDiagonal the values of the main diagonal, in row order
     * @return a square matrix of side length {@code mainDiagonal.length}, or {@link #empty()} for an empty array
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null}
     * @see #ofAntiDiagonal(float[])
     * @see #ofDiagonals(float[], float[])
     */
    public static FloatMatrix ofMainDiagonal(final float[] mainDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(mainDiagonal, cs.mainDiagonal);

        return ofDiagonals(mainDiagonal, null);
    }

    /**
     * Creates a square matrix by copying {@code antiDiagonal} onto the anti-diagonal.
     * The values run from top to bottom starting at the upper-right corner.
     * All other cells contain {@code 0.0f}.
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
     * @param antiDiagonal the values of the anti-diagonal, in row order
     * @return a square matrix of side length {@code antiDiagonal.length}, or {@link #empty()} for an empty array
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null}
     * @see #ofMainDiagonal(float[])
     * @see #ofDiagonals(float[], float[])
     */
    public static FloatMatrix ofAntiDiagonal(final float[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);

        return ofDiagonals(null, antiDiagonal);
    }

    /**
     * Creates a square matrix by copying each diagonal from top to bottom. The main diagonal
     * starts at the upper left and the anti-diagonal starts at the upper right. All other cells
     * contain {@code 0.0f}.
     *
     * <p>At least one array must be non-{@code null}. A {@code null} or empty array supplies
     * no values for that diagonal. If both arrays contain elements, they must have equal length
     * and the main diagonal takes precedence at the center of an odd-sized matrix.</p>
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
     * @param mainDiagonal the main diagonal values, or {@code null} to omit them
     * @param antiDiagonal the anti-diagonal values, or {@code null} to omit them
     * @return a square matrix whose side length is the number of values in either nonempty array,
     *         or {@link #empty()} if neither array contains values
     * @throws IllegalArgumentException if both arrays are {@code null} or two nonempty arrays have different lengths
     * @see #ofMainDiagonal(float[])
     * @see #ofAntiDiagonal(float[])
     */
    public static FloatMatrix ofDiagonals(final float[] mainDiagonal, final float[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgument(mainDiagonal != null || antiDiagonal != null, "Both '{}' and '{}' cannot be null", cs.mainDiagonal, cs.antiDiagonal);

        final int mainLength = N.len(mainDiagonal);
        final int antiLength = N.len(antiDiagonal);
        N.checkArgument(mainLength == 0 || antiLength == 0 || mainLength == antiLength,
                "The lengths of 'mainDiagonal' and 'antiDiagonal' must be the same: mainDiagonal length={}, antiDiagonal length={}", mainLength, antiLength);

        final int len = Math.max(mainLength, antiLength);
        if (len == 0) {
            return EMPTY_FLOAT_MATRIX;
        }

        final float[][] result = new float[len][];
        for (int i = 0; i < len; i++) {
            final float[] row = new float[len];

            // Write the main diagonal last so it wins at the shared center of an odd-sized matrix.
            if (antiLength != 0) {
                row[len - 1 - i] = antiDiagonal[i];
            }
            if (mainLength != 0) {
                row[i] = mainDiagonal[i];
            }

            result[i] = row;
        }

        return wrapResult(result, len);
    }

    /**
     * Converts a {@code Matrix<Float>} to a primitive {@code FloatMatrix}.
     * Each {@code null} cell becomes {@code 0.0f}. The conversion preserves both dimensions
     * and may run in parallel.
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
     * @param x the boxed matrix to convert
     * @return a matrix with the same shape as {@code x} and independent rows,
     *         or {@link #empty()} for a {@code 0 x 0} input
     * @throws IllegalArgumentException if {@code x} is {@code null}
     * @throws ClassCastException if an unchecked conversion left a non-null cell of a type other than {@code Float}
     * @see #boxed()
     */
    public static FloatMatrix unbox(final Matrix<Float> x) throws IllegalArgumentException, ClassCastException {
        N.checkArgNotNull(x, cs.x);

        if (x.isEmpty()) {
            return newBlankResult(x.rowCount, x.columnCount);
        }

        // An unchecked cast can hide incompatible cells. Mapping checks each value as it
        // goes, allocates rows on demand and stops large parallel batches on failure.
        if (x.elementType != Float.class) {
            return x.mapToFloat(value -> value == null ? 0f : value);
        }

        final int rowCount = x.rowCount;
        final int columnCount = x.columnCount;
        final Float[][] rows = x.a;
        final float[][] result;

        if (Matrices.shouldRunInParallel(x, x.elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
            result = newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final Float[] sourceRow = rows[i];
                    final float[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        final Float value = sourceRow[j];
                        if (value != null) {
                            resultRow[j] = value;
                        }
                    }
                }
            });
        } else if (columnCount == 1) {
            result = new float[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                final Float value = rows[i][0];
                result[i] = new float[] { value == null ? 0f : value };
            }
        } else {
            result = new float[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                final Float[] sourceRow = rows[i];
                final float[] resultRow = new float[columnCount];

                for (int j = 0; j < columnCount; j++) {
                    final Float value = sourceRow[j];
                    if (value != null) {
                        resultRow[j] = value;
                    }
                }

                result[i] = resultRow;
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Returns the element at {@code (rowIndex, columnIndex)}.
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
     * @return the element at {@code (rowIndex, columnIndex)}
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #get(Point)
     */
    public float get(final int rowIndex, final int columnIndex) throws ArrayIndexOutOfBoundsException {
        return a[rowIndex][columnIndex];
    }

    /**
     * Returns the element at the specified point.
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
     * @param point the zero-based row and column indexes
     * @return the element at the specified point
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)}
     *         or {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #get(int, int)
     */
    public float get(final Point point) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        return a[point.rowIndex()][point.columnIndex()];
    }

    /**
     * Sets the element at {@code (rowIndex, columnIndex)} to {@code value}.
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
     * @param value the value to store
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #set(Point, float)
     */
    public void set(final int rowIndex, final int columnIndex, final float value) throws ArrayIndexOutOfBoundsException {
        a[rowIndex][columnIndex] = value;
    }

    /**
     * Sets the element at the specified point to {@code value}.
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
     * @param point the zero-based row and column indexes
     * @param value the value to store
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)}
     *         or {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #set(int, int, float)
     */
    public void set(final Point point, final float value) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        a[point.rowIndex()][point.columnIndex()] = value;
    }

    /**
     * Returns the element directly above the specified cell, if present.
     * The specified cell must be within the matrix.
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
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return an {@link OptionalFloat} containing the value at {@code (rowIndex - 1, columnIndex)},
     *         or an empty result if the specified cell is on the top edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public OptionalFloat valueAbove(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == 0 ? OptionalFloat.empty() : OptionalFloat.of(a[rowIndex - 1][columnIndex]);
    }

    /**
     * Returns the element directly below the specified cell, if present.
     * The specified cell must be within the matrix.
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
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return an {@link OptionalFloat} containing the value at {@code (rowIndex + 1, columnIndex)},
     *         or an empty result if the specified cell is on the bottom edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public OptionalFloat valueBelow(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == rowCount - 1 ? OptionalFloat.empty() : OptionalFloat.of(a[rowIndex + 1][columnIndex]);
    }

    /**
     * Returns the element directly to the left of the specified cell, if present.
     * The specified cell must be within the matrix.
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
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return an {@link OptionalFloat} containing the value at {@code (rowIndex, columnIndex - 1)},
     *         or an empty result if the specified cell is on the left edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public OptionalFloat valueLeft(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == 0 ? OptionalFloat.empty() : OptionalFloat.of(a[rowIndex][columnIndex - 1]);
    }

    /**
     * Returns the element directly to the right of the specified cell, if present.
     * The specified cell must be within the matrix.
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
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return an {@link OptionalFloat} containing the value at {@code (rowIndex, columnIndex + 1)},
     *         or an empty result if the specified cell is on the right edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public OptionalFloat valueRight(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == columnCount - 1 ? OptionalFloat.empty() : OptionalFloat.of(a[rowIndex][columnIndex + 1]);
    }

    /**
     * Returns the live array backing the specified row.
     * Changes to the array are visible through the matrix and vice versa. After
     * {@link #flipVerticallyInPlace()}, the array backs the row at the reflected index.
     * Use {@link #rowCopy(int)} for an independent array.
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
     * @param rowIndex the row index (0-based)
     * @return the live row array of length {@code columnCount}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @see #rowCopy(int)
     * @see #unsafeBackingArray()
     */
    @Override
    public float[] rowView(final int rowIndex) throws IndexOutOfBoundsException {
        checkRowIndex(rowIndex);

        return a[rowIndex];
    }

    /**
     * Returns a copy of the specified row in left-to-right order.
     * Replacing an entry in the returned array leaves the matrix unchanged.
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
     * @param rowIndex the row index (0-based)
     * @return a new array of length {@code columnCount}, empty when there are no columns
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
     * Returns a copy of the specified column in top-to-bottom order.
     * Replacing an entry in the returned array leaves the matrix unchanged.
     *
     * <p>Each row has its own array, so a column spans multiple arrays. To traverse a single
     * column without copying it, use
     * {@link #columnMajorStream(int, int) columnMajorStream(columnIndex, columnIndex + 1)}.</p>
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
     * @param columnIndex the column index (0-based)
     * @return a new array of length {@code rowCount}, empty when there are no rows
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
     * Copies the values of {@code row} into the specified row.
     * The existing backing array stays in place, so a previously obtained {@link #rowView(int)}
     * reflects the new values.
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
     * @param rowIndex the row index (0-based)
     * @param row the values to copy, in an array of length {@code columnCount}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @throws IllegalArgumentException if {@code row} is {@code null} or {@code row.length != columnCount}
     * @see #rowCopy(int)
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
     * Copies {@code column} into the specified column from top to bottom.
     * If {@code column} is a {@link #rowView(int)} of this matrix, the operation uses the
     * original values even when a write changes an entry that will be read later.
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
     * @param columnIndex the column index (0-based)
     * @param column the values to copy, in an array of length {@code rowCount}
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @throws IllegalArgumentException if {@code column} is {@code null} or {@code column.length != rowCount}
     * @see #columnCopy(int)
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
     * Updates the specified row in place by applying {@code operator} to each element.
     * The operator runs sequentially from left to right. If an update fails, earlier
     * updates remain in effect.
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
     * matrix.updateRow(5, x -> x);                                                          // throws IndexOutOfBoundsException (row out of range)
     * matrix.updateRow(0, (Throwables.FloatUnaryOperator<RuntimeException>) null);          // throws IllegalArgumentException (operator is null)
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param rowIndex the row index (0-based)
     * @param operator the function that maps each current value to its replacement
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the row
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
     * Updates the specified column in place by applying {@code operator} to each element.
     * The operator runs sequentially from top to bottom. If an update fails, earlier
     * updates remain in effect.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}, {5.0f, 6.0f}});
     * matrix.updateColumn(0, x -> x + 10.0f);   // column 0 becomes [11.0f, 13.0f, 15.0f]
     * matrix.get(0, 0);                         // returns 11.0f
     * matrix.get(2, 0);                         // returns 15.0f
     * matrix.get(0, 1);                         // returns 2.0f (column 1 unchanged)
     *
     * matrix.updateColumn(5, x -> x);                                                  // throws IndexOutOfBoundsException (column out of range)
     * matrix.updateColumn(0, (Throwables.FloatUnaryOperator<RuntimeException>) null);  // throws IllegalArgumentException (operator is null)
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param columnIndex the column index (0-based)
     * @param operator the function that maps each current value to its replacement
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the column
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
     * Returns a copy of the main diagonal in top-to-bottom order.
     * The diagonal starts at the upper-left corner and follows {@code (i, i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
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
     * @return a new array of length {@code min(rowCount, columnCount)}, empty if either dimension is zero
     * @see #mainDiagonalStream()
     * @see #mainDiagonalPoints()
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
     * Copies {@code mainDiagonal} onto the main diagonal from top to bottom.
     * Entry {@code i} supplies the value at {@code (i, i)}.
     * If the input is a {@link #rowView(int)} of this matrix, the operation uses the
     * original values of that row.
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
     * @param mainDiagonal the values to copy, in an array of length {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
     * @see #mainDiagonalCopy()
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
     * Updates the main diagonal in place by applying {@code operator} from top to bottom.
     * The diagonal starts at the upper-left corner and follows {@code (i, i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     * The operator runs sequentially. If an update fails, earlier updates remain in effect.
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
     * matrix.updateMainDiagonal((Throwables.FloatUnaryOperator<RuntimeException>) null);     // throws IllegalArgumentException (operator is null)
     * FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}}).updateMainDiagonal(x -> x);         // supported
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param operator the function that maps each current value to its replacement
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the main diagonal
     * @see #mainDiagonalCopy()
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
     * Returns a copy of the anti-diagonal in top-to-bottom order.
     * The diagonal starts at the upper-right corner and follows {@code (i, columnCount - 1 - i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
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
     * @return a new array of length {@code min(rowCount, columnCount)}, empty if either dimension is zero
     * @see #antiDiagonalStream()
     * @see #antiDiagonalPoints()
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
     * Sets the anti-diagonal using values supplied in top-to-bottom order.
     * Entry {@code i} supplies the value at {@code (i, columnCount - 1 - i)}.
     * If the input is a {@link #rowView(int)} of this matrix, the operation uses the
     * original values of that row.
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
     * @param antiDiagonal the values to copy, in an array of length {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
     * @see #antiDiagonalCopy()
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
     * Updates the anti-diagonal in place by applying {@code operator} from top to bottom.
     * The diagonal starts at the upper-right corner and follows {@code (i, columnCount - 1 - i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     * The operator runs sequentially. If an update fails, earlier updates remain in effect.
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
     * matrix.updateAntiDiagonal((Throwables.FloatUnaryOperator<RuntimeException>) null);         // throws IllegalArgumentException (operator is null)
     * FloatMatrix.wrap(new float[][] {{1.0f, 2.0f, 3.0f}}).updateAntiDiagonal(x -> x);             // supported
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param operator the function that maps each current value to its replacement
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the anti-diagonal
     * @see #antiDiagonalCopy()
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
     * Updates every cell in place by applying {@code operator} to the current cell value.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code operator} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If an update fails, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.
     * Completed updates remain in effect.</p>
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
     * @param <E> the type of exception the operator may throw
     * @param operator the function that supplies the replacement for each cell
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while computing a replacement
     * @see #map(Throwables.FloatUnaryOperator)
     */
    public <E extends Exception> void updateAll(final Throwables.FloatUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * Updates every cell in place by applying {@code mapper} to the zero-based row and column indexes.
     * The returned {@code Float} is unboxed before it is stored.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code mapper} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If an update fails, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.
     * Completed updates remain in effect.</p>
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
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function that supplies the replacement for each cell
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while computing a replacement
     * @throws NullPointerException if {@code mapper} returns {@code null}
     */
    public <E extends Exception> void updateAll(final Throwables.IntBiFunction<? extends Float, E> mapper)
            throws IllegalArgumentException, E, NullPointerException {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * Replaces each matching cell in place with {@code newValue}.
     * The predicate tests the current cell value. Nonmatching cells are left unchanged.
     *
     * <p>Use {@link Float#isNaN(float)} to match {@code NaN}, which fails equality and ordering
     * comparisons, and {@link Float#isInfinite(float)} to match either infinity.</p>
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code predicate} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the predicate throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.
     * Completed updates remain in effect.</p>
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
     * @param <E> the type of exception the predicate may throw
     * @param predicate the test that selects cells to replace
     * @param newValue the replacement value, including {@code NaN}, infinities and signed zero
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a cell
     */
    public <E extends Exception> void replaceIf(final Throwables.FloatPredicate<E> predicate, final float newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * Replaces each matching cell in place with {@code newValue}.
     * The predicate tests the zero-based row and column indexes. Nonmatching cells are left unchanged.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code predicate} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the predicate throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.
     * Completed updates remain in effect.</p>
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
     * @param <E> the type of exception the predicate may throw
     * @param predicate the test that selects cells to replace
     * @param newValue the replacement value, including {@code NaN}, infinities and signed zero
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a cell
     */
    public <E extends Exception> void replaceIf(final Throwables.IntBiPredicate<E> predicate, final float newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * Returns a matrix obtained by applying {@code mapper} to each cell value.
     * The result has the same shape as this matrix and independent rows.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code mapper} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function to apply to each cell value
     * @return a matrix of the mapped values with the same shape as this matrix,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping a cell
     * @see #updateAll(Throwables.FloatUnaryOperator)
     */
    public <E extends Exception> FloatMatrix map(final Throwables.FloatUnaryOperator<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final float[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final float[][] result = new float[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] row = rows[i];
                    final float first = mapper.applyAsFloat(row[fromCol]);
                    final float[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, float[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsFloat(row[j]);
                    }
                }
            });
            return wrapResult(result, cols);
        }

        // A callback may fail at the first cell. Allocate the table and each row only after its first value succeeds.
        float[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final float[] row = rows[i];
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

        return wrapResult(result, cols);
    }

    /**
     * Returns an {@link IntMatrix} obtained by applying {@code mapper} to each cell value.
     * The result has the same shape as this matrix and independent rows.
     * The mapper controls how values are converted to {@code int}.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code mapper} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function to apply to each cell value
     * @return a matrix of the mapped values with the same shape as this matrix,
     *         or {@link IntMatrix#empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping a cell
     * @see #toIntMatrix()
     */
    public <E extends Exception> IntMatrix mapToInt(final Throwables.FloatToIntFunction<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return IntMatrix.newBlankResult(rowCount, columnCount);
        }

        final float[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final int[][] result = new int[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] row = rows[i];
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
            final float[] row = rows[i];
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
     * The mapper controls how values are converted to {@code long}.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code mapper} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function to apply to each cell value
     * @return a matrix of the mapped values with the same shape as this matrix,
     *         or {@link LongMatrix#empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping a cell
     * @see #toLongMatrix()
     */
    public <E extends Exception> LongMatrix mapToLong(final Throwables.FloatToLongFunction<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return LongMatrix.newBlankResult(rowCount, columnCount);
        }

        final float[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final long[][] result = new long[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] row = rows[i];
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
            final float[] row = rows[i];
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
     * Returns a {@link DoubleMatrix} obtained by applying {@code mapper} to each cell value.
     * The result has the same shape as this matrix and independent rows.
     * The mapper controls how values are converted to {@code double}.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code mapper} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function to apply to each cell value
     * @return a matrix of the mapped values with the same shape as this matrix,
     *         or {@link DoubleMatrix#empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping a cell
     * @see #toDoubleMatrix()
     */
    public <E extends Exception> DoubleMatrix mapToDouble(final Throwables.FloatToDoubleFunction<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return DoubleMatrix.newBlankResult(rowCount, columnCount);
        }

        final float[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final double[][] result = new double[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] row = rows[i];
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
            final float[] row = rows[i];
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
     * @param <R> the element type of the result
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function to apply to each cell value
     * @param targetElementType the runtime element type for the result, with primitive scalar types
     *        normalized to their wrapper classes
     * @return a matrix of the mapped values with the same shape as this matrix
     * @throws IllegalArgumentException if {@code mapper} or {@code targetElementType} is {@code null},
     *         or if {@code targetElementType} is {@code void.class} or an array type with at least 254 dimensions
     * @throws E if {@code mapper} throws while mapping a cell
     * @throws ArrayStoreException if a mapped value is incompatible with the normalized result element type
     */
    public <R, E extends Exception> Matrix<R> mapToObj(final Throwables.FloatFunction<? extends R, E> mapper, final Class<R> targetElementType)
            throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(mapper, cs.mapper);
        N.checkArgNotNull(targetElementType, cs.targetElementType);

        final Class<R> resultElementType = Matrices.normalizeElementType(targetElementType);

        if (isEmpty()) {
            return Matrix.newBlankResult(resultElementType, rowCount, columnCount);
        }

        final float[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final R[][] result = ResultRows.newTable(resultElementType, rowCount);
            Matrices.forEachCallbackBlock(rowCount, cols, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] row = rows[i];
                    final R first = mapper.apply(row[fromCol]);
                    ResultRows.checkElementType(resultElementType, first);

                    final R[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, resultElementType);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = mapper.apply(row[j]);
                    }
                }
            });
            return Matrix.newResult(result, null, cols);
        }

        R[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final float[] row = rows[i];
            final R first = mapper.apply(row[0]);
            ResultRows.checkElementType(resultElementType, first);
            if (result == null) {
                result = ResultRows.newTable(resultElementType, rowCount);
            }

            final R[] resultRow = Matrix.newIndependentRow(resultElementType, cols);
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = mapper.apply(row[j]);
            }

            result[i] = resultRow;
        }

        return Matrix.newResult(result, null, cols);
    }

    /**
     * Sets every cell of this matrix to {@code value} in place.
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
     * @param value the value to store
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
     * Copies values from {@code source} into this matrix starting at {@code (0, 0)}.
     * Each source row can have a different length. Only cells that fit are copied.
     * A {@code null} row leaves the corresponding destination row unchanged.
     *
     * <p>Source rows may be live arrays returned by {@link #rowView(int)}.
     * Overlapping copies use the row references and values in place when the call began.</p>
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
     * @param source the array of rows to copy
     * @throws IllegalArgumentException if {@code source} is {@code null}
     * @see #copyFrom(int, int, float[][])
     */
    public void copyFrom(final float[][] source) throws IllegalArgumentException {
        copyFrom(0, 0, source);
    }

    /**
     * Copies values from {@code source} into this matrix starting at {@code (destRowIndex, destColumnIndex)}.
     * Each source row can have a different length. Only cells that fit are copied.
     * A {@code null} row leaves the corresponding destination row unchanged.
     * Starting at {@code rowCount} or {@code columnCount} copies no cells.
     *
     * <p>Source rows may be live arrays returned by {@link #rowView(int)}.
     * Overlapping copies use the row references and values in place when the call began.</p>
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
     * @param destRowIndex the starting row index in {@code [0, rowCount]}
     * @param destColumnIndex the starting column index in {@code [0, columnCount]}
     * @param source the array of rows to copy
     * @throws IndexOutOfBoundsException if {@code destRowIndex} is outside {@code [0, rowCount]}
     *         or {@code destColumnIndex} is outside {@code [0, columnCount]}
     * @throws IllegalArgumentException if {@code source} is {@code null}
     * @see #copyFrom(float[][])
     */
    public void copyFrom(final int destRowIndex, final int destColumnIndex, final float[][] source) throws IndexOutOfBoundsException, IllegalArgumentException {
        copyRowsFrom(destRowIndex, destColumnIndex, source);
    }

    @Override
    void copyRowsForward(final float[][] source, final int destRowIndex, final int destColumnIndex, final int rows, final int columns) {
        for (int i = 0; i < rows; i++) {
            final float[] row = source[i];
            if (row == null || row.length == 0) {
                continue;
            }

            final float[] destination = a[destRowIndex + i];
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
     * A {@code 0 x 0} result uses {@link #empty()}.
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
     * @return a matrix with the same shape and values as this matrix
     * @see #copyRows(int, int)
     * @see #copyColumns(int, int)
     * @see #copyRegion(int, int, int, int)
     */
    @Override
    public FloatMatrix copy() {
        return copyRows(0, rowCount);
    }

    /**
     * Returns a copy of the rows in {@code [fromRowIndex, toRowIndex)}.
     * The result has independent rows and retains the column count even when the range is empty.
     * A {@code 0 x 0} result uses {@link #empty()}.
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
     * @return a matrix of shape {@code (toRowIndex - fromRowIndex) x columnCount}
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     * @see #copyColumns(int, int)
     * @see #copyRegion(int, int, int, int)
     */
    @Override
    public FloatMatrix copyRows(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        final int newRowCount = toRowIndex - fromRowIndex;

        if (newRowCount == 0 || columnCount == 0) {
            return newBlankResult(newRowCount, columnCount);
        }

        final float[][] c = new float[newRowCount][];

        for (int i = fromRowIndex; i < toRowIndex; i++) {
            c[i - fromRowIndex] = a[i].clone();
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Returns a copy of the rectangular region defined by the given row and column ranges.
     * The result has independent rows. An empty range sets only its own dimension to zero.
     * A {@code 0 x 0} result uses {@link #empty()}.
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
     * @return a matrix of shape {@code (toRowIndex - fromRowIndex) x (toColumnIndex - fromColumnIndex)}
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         {@code fromRowIndex > toRowIndex}, {@code fromColumnIndex < 0},
     *         {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     * @see #copyRows(int, int)
     * @see #copyColumns(int, int)
     */
    @Override
    public FloatMatrix copyRegion(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex)
            throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        final int newRowCount = toRowIndex - fromRowIndex;
        final int newColumnCount = toColumnIndex - fromColumnIndex;

        if (newColumnCount == columnCount) {
            return copyRows(fromRowIndex, toRowIndex);
        }

        if (newRowCount == 0 || newColumnCount == 0) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        final float[][] c = new float[newRowCount][];

        if (newColumnCount == 1) {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                c[i - fromRowIndex] = new float[] { a[i][fromColumnIndex] };
            }
        } else {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                c[i - fromRowIndex] = java.util.Arrays.copyOfRange(a[i], fromColumnIndex, toColumnIndex);
            }
        }

        return wrapResult(c, newColumnCount);
    }

    /**
     * Returns a matrix of the requested shape, keeping overlapping cells at their original coordinates.
     * Rows and columns can grow or shrink independently. Excess rows are removed from the bottom
     * and excess columns from the right. New cells are filled with {@code 0.0f}.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p>Use {@link #pad(int, int, int, int)} to add a border without discarding any cells.</p>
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
     * @param newRowCount the non-negative number of rows in the result
     * @param newColumnCount the non-negative number of columns in the result
     * @return a matrix of shape {@code newRowCount x newColumnCount} with independent rows
     * @throws IllegalArgumentException if either dimension is negative
     * @see #resize(int, int, float)
     * @see #pad(int, int, int, int)
     * @see #reshape(int, int)
     */
    @Override
    public FloatMatrix resize(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        return resize(newRowCount, newColumnCount, 0);
    }

    /**
     * Returns a matrix of the requested shape, keeping overlapping cells at their original coordinates.
     * Rows and columns can grow or shrink independently. Excess rows are removed from the bottom
     * and excess columns from the right. New cells are filled with {@code defaultValue}.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p>Use {@link #pad(int, int, int, int, float)} to add a border without discarding any cells.</p>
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
     * @param newRowCount the non-negative number of rows in the result
     * @param newColumnCount the non-negative number of columns in the result
     * @param defaultValue the value for new cells, including {@code NaN}, infinities and signed zero
     * @return a matrix of shape {@code newRowCount x newColumnCount} with independent rows
     * @throws IllegalArgumentException if either dimension is negative
     * @see #resize(int, int)
     * @see #pad(int, int, int, int, float)
     */
    public FloatMatrix resize(final int newRowCount, final int newColumnCount, final float defaultValue) throws IllegalArgumentException {
        checkNewShape(newRowCount, newColumnCount);

        if (newRowCount <= rowCount && newColumnCount <= columnCount) {
            return copyRegion(0, newRowCount, 0, newColumnCount);
        }

        return copyWithPadding(newRowCount, newColumnCount, 0, 0, defaultValue);
    }

    /**
     * Returns a copy of this matrix with padding on the four edges.
     * The original cell at {@code (i, j)} appears at {@code (padTop + i, padLeft + j)}.
     * All original cells are preserved. New cells are filled with {@code 0.0f}.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p>Use {@link #resize(int, int)} to specify the dimensions of the result directly.</p>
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
     * @param padTop the non-negative number of rows to add above the matrix
     * @param padBottom the non-negative number of rows to add below the matrix
     * @param padLeft the non-negative number of columns to add on the left
     * @param padRight the non-negative number of columns to add on the right
     * @return a matrix of shape {@code (padTop + rowCount + padBottom) x (padLeft + columnCount + padRight)}
     *         with independent rows
     * @throws IllegalArgumentException if any padding width is negative or a resulting dimension exceeds
     *         {@code Integer.MAX_VALUE}
     * @see #pad(int, int, int, int, float)
     * @see #resize(int, int)
     */
    @Override
    public FloatMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight) throws IllegalArgumentException {
        return pad(padTop, padBottom, padLeft, padRight, 0);
    }

    /**
     * Returns a copy of this matrix with padding on the four edges.
     * The original cell at {@code (i, j)} appears at {@code (padTop + i, padLeft + j)}.
     * All original cells are preserved. New cells are filled with {@code defaultValue}.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p>Use {@link #resize(int, int, float)} to specify the dimensions of the result directly.</p>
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
     * @param padTop the non-negative number of rows to add above the matrix
     * @param padBottom the non-negative number of rows to add below the matrix
     * @param padLeft the non-negative number of columns to add on the left
     * @param padRight the non-negative number of columns to add on the right
     * @param defaultValue the value for new cells, including {@code NaN}, infinities and signed zero
     * @return a matrix of shape {@code (padTop + rowCount + padBottom) x (padLeft + columnCount + padRight)}
     *         with independent rows
     * @throws IllegalArgumentException if any padding width is negative or a resulting dimension exceeds
     *         {@code Integer.MAX_VALUE}
     * @see #pad(int, int, int, int)
     * @see #resize(int, int, float)
     */
    public FloatMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight, final float defaultValue)
            throws IllegalArgumentException {
        checkPadding(padTop, padBottom, padLeft, padRight);

        if (padTop == 0 && padBottom == 0 && padLeft == 0 && padRight == 0) {
            return copy();
        }

        return copyWithPadding(padTop + rowCount + padBottom, padLeft + columnCount + padRight, padTop, padLeft, defaultValue);
    }

    /** Copies the retained rectangle and fills only the cells outside it. Both resize and pad validate the dimensions first. */
    private FloatMatrix copyWithPadding(final int newRowCount, final int newColumnCount, final int padTop, final int padLeft, final float defaultValue) {
        if (newRowCount == 0 || newColumnCount == 0) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        // Negative zero has to be written even though it compares equal to the initial positive zero.
        final boolean fill = Float.floatToRawIntBits(defaultValue) != 0;
        final float[][] result = new float[newRowCount][];
        final int retainedRows = columnCount == 0 ? 0 : Math.min(rowCount, newRowCount - padTop);
        final int retainedColumns = Math.min(columnCount, newColumnCount - padLeft);
        final int rightStart = padLeft + retainedColumns;
        final boolean fillLeft = fill && padLeft > 0;
        final boolean fillRight = fill && rightStart < newColumnCount;

        for (int i = 0; i < retainedRows; i++) {
            final float[] row = new float[newColumnCount];
            System.arraycopy(a[i], 0, row, padLeft, retainedColumns);
            if (fillLeft) {
                java.util.Arrays.fill(row, 0, padLeft, defaultValue);
            }
            if (fillRight) {
                java.util.Arrays.fill(row, rightStart, newColumnCount, defaultValue);
            }
            result[padTop + i] = row;
        }

        // Walk the top and bottom padding as one range, skipping the retained rows.
        final int paddingRows = newRowCount - retainedRows;
        for (int i = 0; i < paddingRows; i++) {
            final float[] row = new float[newColumnCount];
            if (fill) {
                java.util.Arrays.fill(row, defaultValue);
            }
            result[i < padTop ? i : i + retainedRows] = row;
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
     * Returns a copy of this matrix with the elements of each row in reverse order.
     * The element at {@code (i, j)} appears at {@code (i, columnCount - 1 - j)} in the result.
     * A {@code 0 x 0} result uses {@link #empty()}.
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
     * @return a matrix of shape {@code rowCount x columnCount} with independent rows
     * @see #flipHorizontallyInPlace()
     * @see #flipVertically()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public FloatMatrix flipHorizontally() {
        return reverseColumns(false);
    }

    /**
     * Returns a copy of this matrix with the rows in reverse order.
     * The element at {@code (i, j)} appears at {@code (rowCount - 1 - i, j)} in the result.
     * A {@code 0 x 0} result uses {@link #empty()}.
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
     * @return a matrix of shape {@code rowCount x columnCount} with independent rows
     * @see #flipVerticallyInPlace()
     * @see #flipHorizontally()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public FloatMatrix flipVertically() {
        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final float[][] c = new float[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            c[i] = a[rowCount - i - 1].clone();
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Returns a copy of this matrix rotated 90 degrees clockwise.
     * The element at {@code (i, j)} appears at {@code (j, rowCount - 1 - i)} in the result.
     * The dimensions swap even for empty matrices, so {@code 0 x N} becomes {@code N x 0} and vice versa.
     * A {@code 0 x 0} result uses {@link #empty()}.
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
     * @return a matrix of shape {@code columnCount x rowCount} with independent rows
     * @see #rotate180()
     * @see #rotate270()
     * @see #transpose()
     */
    @Override
    public FloatMatrix rotate90() {
        return transposeCopy(TransposeOrder.CLOCKWISE);
    }

    /**
     * Returns a copy of this matrix rotated 180 degrees.
     * The element at {@code (i, j)} appears at {@code (rowCount - 1 - i, columnCount - 1 - j)} in the result.
     * This is equivalent to {@code rotate90().rotate90()}.
     * A {@code 0 x 0} result uses {@link #empty()}.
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
     * @return a matrix of shape {@code rowCount x columnCount} with independent rows
     * @see #rotate90()
     * @see #rotate270()
     */
    @Override
    public FloatMatrix rotate180() {
        return reverseColumns(true);
    }

    /** A half turn reverses both axes. A horizontal flip only reverses the cells within each row. */
    private FloatMatrix reverseColumns(final boolean reverseRowOrder) {
        if (columnCount < 2) {
            return reverseRowOrder ? flipVertically() : copy();
        }

        final float[][] result = new float[rowCount][];
        final int lastColumn = columnCount - 1;

        for (int i = 0; i < rowCount; i++) {
            final float[] srcRow = a[reverseRowOrder ? rowCount - i - 1 : i];
            final float[] dstRow = new float[columnCount];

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
     * A {@code 0 x 0} result uses {@link #empty()}.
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
     * @return a matrix of shape {@code columnCount x rowCount} with independent rows
     * @see #rotate90()
     * @see #rotate180()
     * @see #transpose()
     */
    @Override
    public FloatMatrix rotate270() {
        return transposeCopy(TransposeOrder.COUNTERCLOCKWISE);
    }

    /**
     * Returns the transpose of this matrix.
     * The element at {@code (i, j)} appears at {@code (j, i)} in the result.
     * The dimensions swap even for empty matrices, so {@code 0 x N} becomes {@code N x 0} and vice versa.
     * A {@code 0 x 0} result uses {@link #empty()}.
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
     * @return a matrix of shape {@code columnCount x rowCount} with independent rows
     * @see #rotate90()
     * @see #rotate270()
     */
    @Override
    public FloatMatrix transpose() {
        return transposeCopy(TransposeOrder.PLAIN);
    }

    /**
     * Copies the transpose, optionally reversing one source axis for a quarter turn.
     * Each output row has its own storage, including the empty rows of a transposed rowless matrix.
     */
    private FloatMatrix transposeCopy(final TransposeOrder order) {
        if (isEmpty()) {
            return newBlankResult(columnCount, rowCount);
        }

        final boolean reverseColumns = order == TransposeOrder.COUNTERCLOCKWISE;
        if (rowCount == 1) {
            // Initialize each one-cell row while allocating it, avoiding a second pass over the output.
            final float[] row = a[0];
            final float[][] vector = new float[columnCount][];
            for (int i = 0; i < columnCount; i++) {
                vector[i] = new float[] { row[reverseColumns ? columnCount - 1 - i : i] };
            }
            return wrapResult(vector, 1);
        }

        final float[][] result = newRows(columnCount, rowCount);
        final boolean reverseRows = order == TransposeOrder.CLOCKWISE;
        final boolean tiled = shouldTileTranspose(rowCount, columnCount);
        if (!tiled && rowCount <= columnCount) {
            // Read each source row once and keep the longer axis inside the loop.
            for (int j = 0; j < rowCount; j++) {
                final float[] srcRow = a[reverseRows ? rowCount - 1 - j : j];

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

        // Tile both axes whenever shouldTileTranspose holds so tall-wide matrices (e.g. 100 x 65)
        // keep destination writes cache-resident instead of streaming all columns per row strip.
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

    /** Keep writes contiguous in each destination row and select the direction outside the inner loop. */
    private static void transposeTile(final float[][] src, final float[][] dst, final int row, final int rowEnd, final int col, final int colEnd,
            final boolean reverseRows, final boolean reverseColumns) {
        if (reverseRows) {
            final int lastRow = src.length - 1;

            for (int i = col; i < colEnd; i++) {
                final float[] dstRow = dst[i];

                for (int j = row; j < rowEnd; j++) {
                    dstRow[j] = src[lastRow - j][i];
                }
            }
        } else {
            final int lastColumn = dst.length - 1;

            for (int i = col; i < colEnd; i++) {
                final float[] dstRow = dst[reverseColumns ? lastColumn - i : i];

                for (int j = row; j < rowEnd; j++) {
                    dstRow[j] = src[j][i];
                }
            }
        }
    }

    /**
     * Returns a matrix with the requested shape, preserving all elements in row-major order.
     * The requested shape must satisfy {@code (long) newRowCount * newColumnCount >= elementCount()}.
     * Trailing cells are filled with {@code 0.0f}.
     * A {@code 0 x 0} result uses {@link #empty()}.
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
    public FloatMatrix reshapeAndPad(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        checkReshapeAndPadShape(newRowCount, newColumnCount);

        if (newRowCount == rowCount && newColumnCount == columnCount) {
            return copy();
        }

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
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

        // A column vector on either side leaves just one element per arraycopy.
        // Build each single-cell row directly, including independent rows for any padding.
        if (newColumnCount == 1) {
            final float[][] c = new float[newRowCount][];
            int dest = 0;

            for (final float[] row : a) {
                for (final float value : row) {
                    c[dest++] = new float[] { value };
                }
            }

            while (dest < newRowCount) {
                c[dest++] = new float[1];
            }

            return wrapResult(c, 1);
        }

        final float[][] c = new float[newRowCount][];
        final int dataRows = (int) Math.ceilDiv(elementCount, newColumnCount);

        if (columnCount == 1) {
            // A scalar load avoids one arraycopy per source cell.
            int src = 0;

            for (int i = 0; i < dataRows; i++) {
                final float[] dstRow = new float[newColumnCount];
                final int limit = Math.min(newColumnCount, rowCount - src);

                for (int j = 0; j < limit; j++) {
                    dstRow[j] = a[src++][0];
                }

                c[i] = dstRow;
            }
        } else if (rowCount == 1) {
            final float[] srcRow = a[0];

            for (int i = 0; i < dataRows; i++) {
                final int offset = i * newColumnCount;
                final float[] dstRow = new float[newColumnCount];
                System.arraycopy(srcRow, offset, dstRow, 0, Math.min(newColumnCount, columnCount - offset));
                c[i] = dstRow;
            }
        } else {
            // Copy contiguous runs and finish each destination row while it is still hot.
            int srcRow = 0;
            int srcColumn = 0;

            for (int i = 0; i < dataRows; i++) {
                final float[] dstRow = new float[newColumnCount];
                final int rowLength = (int) Math.min(newColumnCount, elementCount - (long) i * newColumnCount);
                int copied = 0;

                while (copied < rowLength) {
                    final int chunk = Math.min(columnCount - srcColumn, rowLength - copied);
                    System.arraycopy(a[srcRow], srcColumn, dstRow, copied, chunk);
                    copied += chunk;
                    srcColumn += chunk;

                    if (srcColumn == columnCount) {
                        srcColumn = 0;
                        srcRow++;
                    }
                }

                c[i] = dstRow;
            }
        }

        for (int i = dataRows; i < newRowCount; i++) {
            c[i] = new float[newColumnCount];
        }

        return wrapResult(c, newColumnCount);
    }

    /**
     * Returns a matrix in which each element expands into a {@code rowRepeats x columnRepeats} block.
     * Each dimension scales independently, even when the other dimension is zero.
     * A {@code 0 x 0} result uses {@link #empty()}.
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
     * @param rowRepeats the positive number of rows in each block
     * @param columnRepeats the positive number of columns in each block
     * @return a matrix of shape {@code (rowCount * rowRepeats) x (columnCount * columnRepeats)} with independent rows
     * @throws IllegalArgumentException if either repeat count is less than one or a resulting dimension exceeds
     *         {@code Integer.MAX_VALUE}
     * @see #repeatMatrix(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repelem.html">MATLAB repelem function</a>
     */
    @Override
    public FloatMatrix repeatElements(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
        checkRepeatShape(rowRepeats, columnRepeats);

        if (rowRepeats == 1 && columnRepeats == 1) {
            return copy();
        }

        final int newRowCount = rowCount * rowRepeats;
        final int newColumnCount = columnCount * columnRepeats;

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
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
                        final float value = sourceRow[j];
                        // Preserve -0.0f by comparing raw IEEE-754 bits rather than value != 0.0f.
                        if (Float.floatToRawIntBits(value) != 0) {
                            java.util.Arrays.fill(firstRepeatedRow, offset, offset + columnRepeats, value);
                        }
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
     * Returns a matrix formed by tiling this entire matrix {@code rowRepeats} times vertically
     * and {@code columnRepeats} times horizontally.
     * Each dimension scales independently, even when the other dimension is zero.
     * A {@code 0 x 0} result uses {@link #empty()}.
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
     * @param rowRepeats the positive number of times to repeat the matrix vertically
     * @param columnRepeats the positive number of times to repeat the matrix horizontally
     * @return a matrix of shape {@code (rowCount * rowRepeats) x (columnCount * columnRepeats)} with independent rows
     * @throws IllegalArgumentException if either repeat count is less than one or a resulting dimension exceeds
     *         {@code Integer.MAX_VALUE}
     * @see #repeatElements(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repmat.html">MATLAB repmat function</a>
     */
    @Override
    public FloatMatrix repeatMatrix(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
        checkRepeatShape(rowRepeats, columnRepeats);

        if (rowRepeats == 1 && columnRepeats == 1) {
            return copy();
        }

        final int newRowCount = rowCount * rowRepeats;
        final int newColumnCount = columnCount * columnRepeats;

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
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
     * Returns a list of all elements in row-major order.
     * The list has independent storage. Replacing an entry in the list leaves the matrix unchanged.
     *
     * <p>For a single pass over the elements, {@link #rowMajorStream()} avoids allocating
     * storage for the entire list.</p>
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
     * @return a list of {@link #elementCount()} elements in row-major order
     * @throws IllegalStateException if {@code elementCount()} exceeds {@link Integer#MAX_VALUE}
     * @see #rowMajorStream()
     * @see #mutateViaFlatArray(Throwables.Consumer)
     */
    @Override
    public FloatList flatten() throws IllegalStateException {
        return isEmpty() ? new FloatList(0) : FloatList.of(copyRowMajor(a, 0, 0, flatArrayLength()));
    }

    /** Copies a non-empty row-major range ending at a row boundary. Only the first row can be partial. */
    private static float[] copyRowMajor(final float[][] rows, int row, final int column, final int length) {
        final int width = rows[row].length;
        if (column == 0 && length == width) {
            return rows[row].clone();
        }

        final float[] result = new float[length];
        if (width == 1) {
            // A scalar load avoids one arraycopy call per element on a column vector.
            for (int i = 0; i < length; i++) {
                result[i] = rows[row + i][0];
            }
        } else {
            int offset = 0;
            if (column != 0) {
                offset = width - column;
                System.arraycopy(rows[row++], column, result, 0, offset);
            }

            for (; offset < length; offset += width) {
                System.arraycopy(rows[row++], 0, result, offset, width);
            }
        }

        return result;
    }

    /**
     * Passes a temporary array of all elements in row-major order to {@code action}.
     * If the action returns normally, the matrix copies the values back in the same order.
     * If the action throws, the matrix skips this step. Changes made directly through other
     * references to the matrix remain in effect.
     *
     * <p>A matrix with no rows skips the action. A matrix with at least one row and no columns
     * calls the action once with a zero-length array.</p>
     *
     * <p>When the action sorts the array with {@link java.util.Arrays#sort(float[])}, negative
     * zero precedes positive zero and all NaNs follow positive infinity.</p>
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
     * @param <E> the type of exception the action may throw
     * @param action the action to perform on the temporary array
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws IllegalStateException if {@code elementCount()} exceeds {@link Integer#MAX_VALUE}
     * @throws E if {@code action} throws while processing the array
     * @see #flatten()
     * @see Arrays#mutateViaFlatArray(float[][], Throwables.Consumer)
     */
    @Override
    public <E extends Exception> void mutateViaFlatArray(final Throwables.Consumer<? super float[], E> action)
            throws IllegalArgumentException, IllegalStateException, E {
        N.checkArgNotNull(action, cs.action);

        if (rowCount == 0) {
            return;
        }

        if (columnCount == 0) {
            action.accept(new float[0]);
            return;
        }

        final float[] flat = copyRowMajor(a, 0, 0, flatArrayLength());
        action.accept(flat);

        if (columnCount == 1) {
            for (int i = 0; i < rowCount; i++) {
                a[i][0] = flat[i];
            }
        } else {
            for (int i = 0, offset = 0; i < rowCount; i++, offset += columnCount) {
                System.arraycopy(flat, offset, a[i], 0, columnCount);
            }
        }
    }

    /**
     * Returns a matrix formed by placing {@code other} below this matrix.
     * The matrices must have the same column count. The result has independent rows.
     * A {@code 0 x 0} result uses {@link #empty()}.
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
     * @param other the matrix to place below this matrix
     * @return a matrix of shape {@code (rowCount + other.rowCount) x columnCount}
     * @throws IllegalArgumentException if {@code other} is {@code null}, has a different column count,
     *         or the combined row count exceeds {@code Integer.MAX_VALUE}
     * @see #stackHorizontally(FloatMatrix)
     */
    @Override
    public FloatMatrix stackVertically(final FloatMatrix other) throws IllegalArgumentException {
        final int newRowCount = checkVerticalStackShape(other);

        if (newRowCount == 0 || columnCount == 0) {
            return newBlankResult(newRowCount, columnCount);
        }

        final float[][] c = new float[newRowCount][];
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
     * Returns a matrix formed by placing {@code other} to the right of this matrix.
     * The matrices must have the same row count. The result has independent rows.
     * A {@code 0 x 0} result uses {@link #empty()}.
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
     * @param other the matrix to place to the right of this matrix
     * @return a matrix of shape {@code rowCount x (columnCount + other.columnCount)}
     * @throws IllegalArgumentException if {@code other} is {@code null}, has a different row count,
     *         or the combined column count exceeds {@code Integer.MAX_VALUE}
     * @see #stackVertically(FloatMatrix)
     */
    @Override
    public FloatMatrix stackHorizontally(final FloatMatrix other) throws IllegalArgumentException {
        final int newColumnCount = checkHorizontalStackShape(other);

        if (columnCount == 0) {
            return other.copy();
        }

        if (other.columnCount == 0) {
            return copy();
        }

        final float[][] c = new float[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final float[] row = new float[newColumnCount];
            System.arraycopy(a[i], 0, row, 0, columnCount);
            System.arraycopy(other.a[i], 0, row, columnCount, other.columnCount);
            c[i] = row;
        }

        return wrapResult(c, newColumnCount);
    }

    /**
     * Adds corresponding cells of this matrix and {@code other}.
     * The matrices must have the same shape. Both inputs remain unchanged.
     *
     * <p><b>Floating-point notes:</b> Adding {@code +Infinity} and {@code -Infinity} produces
     * {@code NaN}. If either operand is {@code NaN}, the result at that position is {@code NaN}.
     * No exception is thrown for these cases.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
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
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise sum with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #addWidened(FloatMatrix)
     * @see #subtract(FloatMatrix)
     * @see #zipWith(FloatMatrix, Throwables.FloatBinaryOperator)
     */
    public FloatMatrix add(final FloatMatrix other) throws IllegalArgumentException {
        return addOrSubtract(other, false);
    }

    /**
     * Adds corresponding cells of this matrix and {@code other}.
     * The matrices must have the same shape. Both inputs remain unchanged.
     * The sum is computed in {@code double} without allocating widened copies of the inputs.
     * For finite operands, the sum is exact if it fits in the 53 significant bits of a {@code double}.
     * Otherwise it rounds to the nearest {@code double}, with ties to even.
     * A {@code NaN} operand or the sum of opposite infinities produces {@code NaN}.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix a = FloatMatrix.wrap(new float[][] {{16_777_216.0f, 1.5f}});
     * FloatMatrix b = FloatMatrix.wrap(new float[][] {{1.0f, 2.5f}});
     * DoubleMatrix sum = a.addWidened(b);
     * sum.get(0, 0);                     // returns 16777217.0 (no float rounding loss)
     * sum.get(0, 1);                     // returns 4.0
     *
     * a.addWidened((FloatMatrix) null);  // throws IllegalArgumentException
     * }</pre>
     *
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise sum with the same shape as the inputs,
     *         or {@link DoubleMatrix#empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #add(FloatMatrix)
     * @see #subtractWidened(FloatMatrix)
     */
    public DoubleMatrix addWidened(final FloatMatrix other) throws IllegalArgumentException {
        return addOrSubtractWidened(other, false);
    }

    /**
     * Subtracts each cell of {@code other} from the corresponding cell of this matrix.
     * The matrices must have the same shape. Both inputs remain unchanged.
     *
     * <p><b>Floating-point notes:</b> Subtracting {@code +Infinity} from {@code +Infinity}
     * (or {@code -Infinity} from {@code -Infinity}) produces {@code NaN}. If either operand is
     * {@code NaN}, the result at that position is {@code NaN}. No exception is thrown for these cases.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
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
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise difference with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #subtractWidened(FloatMatrix)
     * @see #add(FloatMatrix)
     * @see #zipWith(FloatMatrix, Throwables.FloatBinaryOperator)
     */
    public FloatMatrix subtract(final FloatMatrix other) throws IllegalArgumentException {
        return addOrSubtract(other, true);
    }

    /**
     * Subtracts each cell of {@code other} from the corresponding cell of this matrix.
     * The matrices must have the same shape. Both inputs remain unchanged.
     * The difference is computed in {@code double} without allocating widened copies of the inputs.
     * For finite operands, the difference is exact if it fits in the 53 significant bits of a {@code double}.
     * Otherwise it rounds to the nearest {@code double}, with ties to even.
     * A {@code NaN} operand or the difference of equal infinities produces {@code NaN}.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix a = FloatMatrix.wrap(new float[][] {{33_554_432.0f, 5.0f}});
     * FloatMatrix b = FloatMatrix.wrap(new float[][] {{1.0f, 2.5f}});
     * DoubleMatrix diff = a.subtractWidened(b);
     * diff.get(0, 0);                       // returns 33554431.0
     * a.subtract(b).get(0, 0);              // rounds to 33554432.0f in float precision
     * diff.get(0, 1);                       // returns 2.5
     *
     * a.subtractWidened((FloatMatrix) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise difference with the same shape as the inputs,
     *         or {@link DoubleMatrix#empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #subtract(FloatMatrix)
     * @see #addWidened(FloatMatrix)
     */
    public DoubleMatrix subtractWidened(final FloatMatrix other) throws IllegalArgumentException {
        return addOrSubtractWidened(other, true);
    }

    private FloatMatrix addOrSubtract(final FloatMatrix other, final boolean subtract) {
        checkSameShape(other, subtract ? "subtract" : "add");

        // Self-subtraction must still evaluate infinities and NaNs.
        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final float[][] left = a;
        final float[][] right = other.a;
        final float[][] result = newRows(rowCount, columnCount);
        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Float.BYTES,
                    (fromRow, toRow, fromCol, toCol) -> addOrSubtractBlock(left, right, subtract, result, fromRow, toRow, fromCol, toCol));
        } else {
            addOrSubtractBlock(left, right, subtract, result, 0, rowCount, 0, columnCount);
        }

        return wrapResult(result, columnCount);
    }

    private static void addOrSubtractBlock(final float[][] left, final float[][] right, final boolean subtract, final float[][] result, final int fromRow,
            final int toRow, final int fromCol, final int toCol) {
        if (subtract) {
            for (int i = fromRow; i < toRow; i++) {
                final float[] row = left[i];
                final float[] otherRow = right[i];
                final float[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = row[j] - otherRow[j];
                }
            }
        } else {
            for (int i = fromRow; i < toRow; i++) {
                final float[] row = left[i];
                final float[] otherRow = right[i];
                final float[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = row[j] + otherRow[j];
                }
            }
        }
    }

    private DoubleMatrix addOrSubtractWidened(final FloatMatrix other, final boolean subtract) {
        checkSameShape(other, subtract ? "subtract" : "add");

        // Self-subtraction must still evaluate infinities and NaNs.
        if (isEmpty()) {
            return DoubleMatrix.newBlankResult(rowCount, columnCount);
        }

        final float[][] left = a;
        final float[][] right = other.a;
        final double[][] result = DoubleMatrix.newRows(rowCount, columnCount);
        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Double.BYTES,
                    (fromRow, toRow, fromCol, toCol) -> addOrSubtractWidenedBlock(left, right, subtract, result, fromRow, toRow, fromCol, toCol));
        } else {
            addOrSubtractWidenedBlock(left, right, subtract, result, 0, rowCount, 0, columnCount);
        }

        return DoubleMatrix.wrapResult(result, columnCount);
    }

    private static void addOrSubtractWidenedBlock(final float[][] left, final float[][] right, final boolean subtract, final double[][] result,
            final int fromRow, final int toRow, final int fromCol, final int toCol) {
        if (subtract) {
            for (int i = fromRow; i < toRow; i++) {
                final float[] row = left[i];
                final float[] otherRow = right[i];
                final double[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = (double) row[j] - otherRow[j];
                }
            }
        } else {
            for (int i = fromRow; i < toRow; i++) {
                final float[] row = left[i];
                final float[] otherRow = right[i];
                final double[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = (double) row[j] + otherRow[j];
                }
            }
        }
    }

    /**
     * Returns the matrix product of this matrix and {@code other}.
     * The column count of this matrix must equal the row count of {@code other}.
     * Result cell {@code (i, j)} is the dot product of row {@code i} of this matrix and
     * column {@code j} of {@code other}. Both inputs remain unchanged.
     *
     * <p>Products and partial sums are accumulated as {@code float}, which has limited precision (~7 decimal
     * digits). Each multiplication and addition can round, so the error can grow with the inner dimension. Use
     * {@link #matrixMultiplyWidened(FloatMatrix)} to accumulate dot products directly in {@code double}
     * precision without allocating intermediate {@link DoubleMatrix} operands.</p>
     *
     * <p>For element-wise multiplication, use {@link #zipWith(FloatMatrix, Throwables.FloatBinaryOperator)}.</p>
     *
     * <p>Each dot product starts at {@code +0.0f} and adds products in increasing inner-index
     * order in both sequential and parallel execution. A single product of {@code -0.0f}
     * therefore gives a result of {@code +0.0f}. All terms participate, including zeros.
     * Multiplying zero by infinity or adding opposite infinities produces {@code NaN}.
     * The raw bits of a {@code NaN} result are unspecified.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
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
     * @param other the right operand, with one row for each column of this matrix
     * @return the product of shape {@code this.rowCount x other.columnCount}. If the inner
     *         dimension is zero, all output cells are zero. A {@code 0 x 0} product uses {@link #empty()}.
     * @throws IllegalArgumentException if {@code other} is {@code null} or {@code this.columnCount != other.rowCount}
     * @see #matrixMultiplyWidened(FloatMatrix)
     */
    public FloatMatrix matrixMultiply(final FloatMatrix other) throws IllegalArgumentException {
        final int newColumnCount = checkProductShape(other);

        if (isEmpty() || newColumnCount == 0) {
            return newBlankResult(rowCount, newColumnCount);
        }

        final float[][] leftMatrix = a;
        final float[][] otherMatrix = other.a;
        final float[][] result = newRows(rowCount, newColumnCount);

        if (Matrices.shouldRunMatrixMultiplyInParallel(this, newColumnCount)) {
            final int commonCount = columnCount;

            // The sequential kernel below, restricted to one block of result cells.
            Matrices.matrixMultiplyInParallel(rowCount, newColumnCount, Float.BYTES, (fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> {
                multiplyBlock(leftMatrix, otherMatrix, result, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, commonCount);
            });
        } else {
            multiplyBlock(leftMatrix, otherMatrix, result, 0, rowCount, 0, newColumnCount, columnCount);
        }

        return wrapResult(result, newColumnCount);
    }

    /**
     * Multiplies this matrix by {@code other} using {@code double} products and accumulators, returning
     * a {@link DoubleMatrix} directly without allocating temporary widened operand matrices.
     *
     * <p>The product of any two finite {@code float} values fits exactly in a {@code double}.
     * Additions can still round. Each dot product starts at {@code +0.0} and includes every
     * term in increasing inner-index order. Both sequential and parallel execution give the
     * same result as {@code this.toDoubleMatrix().matrixMultiply(other.toDoubleMatrix())}
     * according to {@link DoubleMatrix#equals(Object)}, which distinguishes signed zeros
     * and treats all NaNs as equal.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * FloatMatrix a = FloatMatrix.wrap(new float[][] {{16_777_216.0f, 1.0f}});
     * FloatMatrix b = FloatMatrix.wrap(new float[][] {{1.0f}, {1.0f}});
     * DoubleMatrix product = a.matrixMultiplyWidened(b);
     * product.get(0, 0);                         // returns 16777217.0 (exact in double, rounds in float)
     *
     * a.matrixMultiplyWidened((FloatMatrix) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param other the right operand, with one row for each column of this matrix
     * @return the widened product of shape {@code this.rowCount x other.columnCount}. If the inner
     *         dimension is zero, all output cells are zero. A {@code 0 x 0} product uses {@link DoubleMatrix#empty()}.
     * @throws IllegalArgumentException if {@code other} is {@code null} or {@code this.columnCount != other.rowCount}
     * @see #matrixMultiply(FloatMatrix)
     * @see #toDoubleMatrix()
     */
    public DoubleMatrix matrixMultiplyWidened(final FloatMatrix other) throws IllegalArgumentException {
        final int newColumnCount = checkProductShape(other);

        if (isEmpty() || newColumnCount == 0) {
            return DoubleMatrix.newBlankResult(rowCount, newColumnCount);
        }

        final float[][] leftMatrix = a;
        final float[][] otherMatrix = other.a;
        final double[][] result = DoubleMatrix.newRows(rowCount, newColumnCount);

        if (Matrices.shouldRunMatrixMultiplyInParallel(this, newColumnCount)) {
            final int commonCount = columnCount;

            Matrices.matrixMultiplyInParallel(rowCount, newColumnCount, Double.BYTES, (fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> {
                multiplyWidenedBlock(leftMatrix, otherMatrix, result, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, commonCount);
            });
        } else {
            multiplyWidenedBlock(leftMatrix, otherMatrix, result, 0, rowCount, 0, newColumnCount, columnCount);
        }

        return DoubleMatrix.wrapResult(result, newColumnCount);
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
            final int blockRows = toRowIndex - fromRowIndex;

            if (blockRows == 1) {
                final float[] row = left[fromRowIndex];
                float sum = 0.0f;

                for (int k = 0; k < commonCount; k++) {
                    sum += row[k] * right[k][fromColumnIndex];
                }

                result[fromRowIndex][fromColumnIndex] = sum;
                return;
            }

            // Always add in increasing k order, including zero terms that can produce NaN.
            final int packSize = Matrices.floatingPointVectorPackSize(blockRows, commonCount, MATRIX_VECTOR_PACK_CHUNK);
            final float[] rhs = packSize == 0 ? null : new float[packSize];
            final int unrollLimit = toRowIndex - 3;

            for (int k0 = 0; k0 < commonCount;) {
                final int end = rhs == null ? commonCount : Matrices.nextChunkEnd(k0, commonCount, rhs.length);

                if (rhs != null) {
                    for (int k = k0; k < end; k++) {
                        rhs[k - k0] = right[k][fromColumnIndex];
                    }
                }

                int i = fromRowIndex;

                for (; i < unrollLimit; i += 4) {
                    final float[] row0 = left[i];
                    final float[] row1 = left[i + 1];
                    final float[] row2 = left[i + 2];
                    final float[] row3 = left[i + 3];
                    float sum0 = result[i][fromColumnIndex];
                    float sum1 = result[i + 1][fromColumnIndex];
                    float sum2 = result[i + 2][fromColumnIndex];
                    float sum3 = result[i + 3][fromColumnIndex];

                    for (int k = k0; k < end; k++) {
                        final float b = rhs == null ? right[k][fromColumnIndex] : rhs[k - k0];
                        sum0 += row0[k] * b;
                        sum1 += row1[k] * b;
                        sum2 += row2[k] * b;
                        sum3 += row3[k] * b;
                    }

                    result[i][fromColumnIndex] = sum0;
                    result[i + 1][fromColumnIndex] = sum1;
                    result[i + 2][fromColumnIndex] = sum2;
                    result[i + 3][fromColumnIndex] = sum3;
                }

                // A final group can contain one to three rows. Share each right-hand
                // load across them while preserving the order of additions in each row.
                if (i < toRowIndex) {
                    final int remaining = toRowIndex - i;
                    final float[] row0 = left[i];
                    final float[] row1 = remaining >= 2 ? left[i + 1] : null;
                    final float[] row2 = remaining == 3 ? left[i + 2] : null;
                    float sum0 = result[i][fromColumnIndex];
                    float sum1 = row1 == null ? 0 : result[i + 1][fromColumnIndex];
                    float sum2 = row2 == null ? 0 : result[i + 2][fromColumnIndex];

                    for (int k = k0; k < end; k++) {
                        final float b = rhs == null ? right[k][fromColumnIndex] : rhs[k - k0];
                        sum0 += row0[k] * b;
                        if (row1 != null) {
                            sum1 += row1[k] * b;
                        }
                        if (row2 != null) {
                            sum2 += row2[k] * b;
                        }
                    }

                    result[i][fromColumnIndex] = sum0;
                    if (row1 != null) {
                        result[i + 1][fromColumnIndex] = sum1;
                    }
                    if (row2 != null) {
                        result[i + 2][fromColumnIndex] = sum2;
                    }
                }

                k0 = end;
            }

            return;
        }

        // Accumulate aik * bkj into +0.0f-initialized result rows in ascending k order. Do not skip aik == 0.0f: in
        // IEEE-754, 0.0f * NaN and 0.0f * +/-Infinity evaluate to NaN rather than 0.0f, so skipping zero left terms
        // would drop NaN propagation.
        // Deliberately NOT column-tiled: tiling the j loop breaks the contiguous streaming read of right[k].

        // The row kernel takes the inner indexes that form whole groups of four, and the loops below take the rest.
        // Narrow results leave it alone altogether: the JIT compiler may keep a loop scalar once it has mostly seen it
        // run for a few cells, and later wide products would then take two to three times as long.
        final int groupedCount = colCount < MATRIX_MULTIPLY_ROW_KERNEL_MIN_COLUMNS ? 0 : commonCount & -4;

        if (groupedCount > 0) {
            // Every row consumes one cache-sized block of right-hand rows before the next block is read, so a large
            // right-hand matrix is not streamed from memory again for each row. A block holds whole groups of four.
            final int innerBlock = Math.max(8, (MATRIX_MULTIPLY_BLOCK_CELLS / colCount) & -4);

            for (int k0 = 0; k0 < groupedCount;) {
                final int end = Matrices.nextChunkEnd(k0, groupedCount, innerBlock);

                for (int i = fromRowIndex; i < toRowIndex; i++) {
                    multiplyRow(left[i], right, result[i], k0, end, fromColumnIndex, toColumnIndex);
                }

                k0 = end;
            }

            if (groupedCount == commonCount) {
                return;
            }
        }

        // Share each right-hand cell among four result rows while those rows fit in cache (up to four 32 KB rows).
        int i = fromRowIndex;

        if (colCount <= 8192) {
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

                for (int k = groupedCount; k < commonCount; k++) {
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

            for (int k = groupedCount; k < commonCount; k++) {
                final float aik = row[k];
                final float[] otherRow = right[k];

                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    resultRow[j] += aik * otherRow[j];
                }
            }
        }
    }

    /**
     * Adds the terms of inner indexes {@code [fromInnerIndex, toInnerIndex)}, a multiple of four, to one result row.
     * Taking four at a time saves three of every four loads and stores of the result. The sum in the loop has no
     * parentheses on purpose: it is evaluated from left to right, which adds the terms in ascending {@code k} order.
     */
    private static void multiplyRow(final float[] row, final float[][] right, final float[] resultRow, final int fromInnerIndex, final int toInnerIndex,
            final int fromColumnIndex, final int toColumnIndex) {
        for (int k = fromInnerIndex; k < toInnerIndex; k += 4) {
            final float a0 = row[k];
            final float a1 = row[k + 1];
            final float a2 = row[k + 2];
            final float a3 = row[k + 3];
            final float[] otherRow0 = right[k];
            final float[] otherRow1 = right[k + 1];
            final float[] otherRow2 = right[k + 2];
            final float[] otherRow3 = right[k + 3];

            for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                resultRow[j] = resultRow[j] + a0 * otherRow0[j] + a1 * otherRow1[j] + a2 * otherRow2[j] + a3 * otherRow3[j];
            }
        }
    }

    /**
     * Accumulates the widened {@code double} product {@code (double) left * (double) right} into {@code result}
     * over {@code [fromRowIndex, toRowIndex) x [fromColumnIndex, toColumnIndex)} in strictly ascending {@code k} order.
     */
    private static void multiplyWidenedBlock(final float[][] left, final float[][] right, final double[][] result, final int fromRowIndex, final int toRowIndex,
            final int fromColumnIndex, final int toColumnIndex, final int commonCount) {
        final int colCount = toColumnIndex - fromColumnIndex;

        if (colCount == 1) {
            final int blockRows = toRowIndex - fromRowIndex;

            if (blockRows == 1) {
                final float[] row = left[fromRowIndex];
                double sum = 0.0;

                for (int k = 0; k < commonCount; k++) {
                    sum += (double) row[k] * right[k][fromColumnIndex];
                }

                result[fromRowIndex][fromColumnIndex] = sum;
                return;
            }

            // Always add in increasing k order, including zero terms that can produce NaN.
            // Keep scratch in float and widen b before multiplying to avoid rounding the product to float.
            final int packSize = Matrices.floatingPointVectorPackSize(blockRows, commonCount, MATRIX_VECTOR_PACK_CHUNK);
            final float[] rhs = packSize == 0 ? null : new float[packSize];
            final int unrollLimit = toRowIndex - 3;

            for (int k0 = 0; k0 < commonCount;) {
                final int end = rhs == null ? commonCount : Matrices.nextChunkEnd(k0, commonCount, rhs.length);

                if (rhs != null) {
                    for (int k = k0; k < end; k++) {
                        rhs[k - k0] = right[k][fromColumnIndex];
                    }
                }

                int i = fromRowIndex;

                for (; i < unrollLimit; i += 4) {
                    final float[] row0 = left[i];
                    final float[] row1 = left[i + 1];
                    final float[] row2 = left[i + 2];
                    final float[] row3 = left[i + 3];
                    double sum0 = result[i][fromColumnIndex];
                    double sum1 = result[i + 1][fromColumnIndex];
                    double sum2 = result[i + 2][fromColumnIndex];
                    double sum3 = result[i + 3][fromColumnIndex];

                    for (int k = k0; k < end; k++) {
                        final double b = rhs == null ? right[k][fromColumnIndex] : rhs[k - k0];
                        sum0 += row0[k] * b;
                        sum1 += row1[k] * b;
                        sum2 += row2[k] * b;
                        sum3 += row3[k] * b;
                    }

                    result[i][fromColumnIndex] = sum0;
                    result[i + 1][fromColumnIndex] = sum1;
                    result[i + 2][fromColumnIndex] = sum2;
                    result[i + 3][fromColumnIndex] = sum3;
                }

                // A final group can contain one to three rows. Share each right-hand
                // load across them while preserving the order of additions in each row.
                if (i < toRowIndex) {
                    final int remaining = toRowIndex - i;
                    final float[] row0 = left[i];
                    final float[] row1 = remaining >= 2 ? left[i + 1] : null;
                    final float[] row2 = remaining == 3 ? left[i + 2] : null;
                    double sum0 = result[i][fromColumnIndex];
                    double sum1 = row1 == null ? 0 : result[i + 1][fromColumnIndex];
                    double sum2 = row2 == null ? 0 : result[i + 2][fromColumnIndex];

                    for (int k = k0; k < end; k++) {
                        final double b = rhs == null ? right[k][fromColumnIndex] : rhs[k - k0];
                        sum0 += row0[k] * b;
                        if (row1 != null) {
                            sum1 += row1[k] * b;
                        }
                        if (row2 != null) {
                            sum2 += row2[k] * b;
                        }
                    }

                    result[i][fromColumnIndex] = sum0;
                    if (row1 != null) {
                        result[i + 1][fromColumnIndex] = sum1;
                    }
                    if (row2 != null) {
                        result[i + 2][fromColumnIndex] = sum2;
                    }
                }

                k0 = end;
            }

            return;
        }

        // As in multiplyBlock, group four consecutive terms to reduce result traffic for wide rows.
        // Only the result is widened. The right-hand block still contains floats.
        final int groupedCount = colCount < MATRIX_MULTIPLY_ROW_KERNEL_MIN_COLUMNS ? 0 : commonCount & -4;

        if (groupedCount > 0) {
            final int innerBlock = Math.max(8, (MATRIX_MULTIPLY_BLOCK_CELLS / colCount) & -4);

            for (int k0 = 0; k0 < groupedCount;) {
                final int end = Matrices.nextChunkEnd(k0, groupedCount, innerBlock);

                for (int i = fromRowIndex; i < toRowIndex; i++) {
                    multiplyWidenedRow(left[i], right, result[i], k0, end, fromColumnIndex, toColumnIndex);
                }

                k0 = end;
            }

            if (groupedCount == commonCount) {
                return;
            }
        }

        int i = fromRowIndex;

        if (colCount <= 4096) {
            final int unrollLimit = toRowIndex - 3;

            for (; i < unrollLimit; i += 4) {
                final float[] row0 = left[i];
                final float[] row1 = left[i + 1];
                final float[] row2 = left[i + 2];
                final float[] row3 = left[i + 3];
                final double[] res0 = result[i];
                final double[] res1 = result[i + 1];
                final double[] res2 = result[i + 2];
                final double[] res3 = result[i + 3];

                for (int k = groupedCount; k < commonCount; k++) {
                    final double a0 = row0[k];
                    final double a1 = row1[k];
                    final double a2 = row2[k];
                    final double a3 = row3[k];
                    final float[] otherRow = right[k];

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
            final float[] row = left[i];
            final double[] resultRow = result[i];

            for (int k = groupedCount; k < commonCount; k++) {
                final double aik = row[k];
                final float[] otherRow = right[k];

                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    resultRow[j] += aik * otherRow[j];
                }
            }
        }
    }

    // Widen each left factor before multiplication and keep the additions left-associative.
    // Grouping products before adding them to the running sum could change rounding after cancellation.
    private static void multiplyWidenedRow(final float[] row, final float[][] right, final double[] resultRow, final int fromInnerIndex, final int toInnerIndex,
            final int fromColumnIndex, final int toColumnIndex) {
        for (int k = fromInnerIndex; k < toInnerIndex; k += 4) {
            final double a0 = row[k];
            final double a1 = row[k + 1];
            final double a2 = row[k + 2];
            final double a3 = row[k + 3];
            final float[] otherRow0 = right[k];
            final float[] otherRow1 = right[k + 1];
            final float[] otherRow2 = right[k + 2];
            final float[] otherRow3 = right[k + 3];

            for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                resultRow[j] = resultRow[j] + a0 * otherRow0[j] + a1 * otherRow1[j] + a2 * otherRow2[j] + a3 * otherRow3[j];
            }
        }
    }

    /**
     * Returns a {@code Matrix<Float>} containing the boxed values of this matrix.
     * The conversion preserves both dimensions and may run in parallel.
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
     * @return a new {@code Matrix<Float>} with independent rows and the same shape and values,
     *         retaining {@code Float.class} as its element type even when empty
     * @see #unbox(Matrix)
     */
    public Matrix<Float> boxed() {
        final Float[][] result = new Float[rowCount][];

        if (!isEmpty() && Matrices.shouldRunInParallel(this, elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
            for (int i = 0; i < rowCount; i++) {
                result[i] = new Float[columnCount];
            }

            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] sourceRow = a[i];
                    final Float[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = sourceRow[j]; // NOSONAR
                    }
                }
            });
        } else if (columnCount == 1) {
            for (int i = 0; i < rowCount; i++) {
                result[i] = new Float[] { a[i][0] };
            }
        } else {
            for (int i = 0; i < rowCount; i++) {
                final float[] sourceRow = a[i];
                final Float[] resultRow = new Float[columnCount];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = sourceRow[j]; // NOSONAR
                }

                result[i] = resultRow;
            }
        }

        return Matrix.newResult(result, null, columnCount);
    }

    /**
     * Converts each cell to {@code double} and returns the result in a {@link DoubleMatrix}.
     * Finite values convert exactly, including the sign of zero. Infinities retain their signs.
     * A NaN remains a NaN, although its raw bits can change.
     *
     * <p>The conversion preserves both dimensions and may run in parallel.</p>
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
     * @return a matrix with the same shape and independent rows, or {@link DoubleMatrix#empty()} for a {@code 0 x 0} input
     * @see #mapToDouble(Throwables.FloatToDoubleFunction)
     * @see #toIntMatrix()
     * @see #toLongMatrix()
     * @see DoubleMatrix#from(float[]...)
     */
    public DoubleMatrix toDoubleMatrix() {
        return DoubleMatrix.fromRows(a, columnCount);
    }

    /**
     * Converts each cell to {@code int} and returns the result in an {@link IntMatrix}.
     * Java's narrowing conversion truncates fractions toward zero and converts {@code NaN} to zero.
     * Values outside the {@code int} range, including infinities, become {@link Integer#MIN_VALUE}
     * or {@link Integer#MAX_VALUE}, whichever is closer.
     *
     * <p>The conversion preserves both dimensions and may run in parallel.</p>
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
     * @return a matrix with the same shape and independent rows, or {@link IntMatrix#empty()} for a {@code 0 x 0} input
     * @see #mapToInt(Throwables.FloatToIntFunction)
     * @see #toDoubleMatrix()
     * @see #toLongMatrix()
     */
    public IntMatrix toIntMatrix() {
        if (isEmpty()) {
            return IntMatrix.newBlankResult(rowCount, columnCount);
        }

        final int[][] result;
        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            result = IntMatrix.newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] sourceRow = a[i];
                    final int[] targetRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        targetRow[j] = (int) sourceRow[j];
                    }
                }
            });
        } else if (columnCount == 1) {
            result = new int[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = new int[] { (int) a[i][0] };
            }
        } else {
            result = new int[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                final float[] sourceRow = a[i];
                final int[] targetRow = new int[columnCount];

                for (int j = 0; j < columnCount; j++) {
                    targetRow[j] = (int) sourceRow[j];
                }

                result[i] = targetRow;
            }
        }

        return IntMatrix.wrapResult(result, columnCount);
    }

    /**
     * Converts each cell to {@code long} and returns the result in a {@link LongMatrix}.
     * Java's narrowing conversion truncates fractions toward zero and converts {@code NaN} to zero.
     * Values outside the {@code long} range, including infinities, become {@link Long#MIN_VALUE}
     * or {@link Long#MAX_VALUE}, whichever is closer.
     *
     * <p>The conversion preserves both dimensions and may run in parallel.</p>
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
     * @return a matrix with the same shape and independent rows, or {@link LongMatrix#empty()} for a {@code 0 x 0} input
     * @see #mapToLong(Throwables.FloatToLongFunction)
     * @see #toDoubleMatrix()
     * @see #toIntMatrix()
     */
    public LongMatrix toLongMatrix() {
        if (isEmpty()) {
            return LongMatrix.newBlankResult(rowCount, columnCount);
        }

        final long[][] result;
        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            result = LongMatrix.newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] sourceRow = a[i];
                    final long[] targetRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        targetRow[j] = (long) sourceRow[j];
                    }
                }
            });
        } else if (columnCount == 1) {
            result = new long[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = new long[] { (long) a[i][0] };
            }
        } else {
            result = new long[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                final float[] sourceRow = a[i];
                final long[] targetRow = new long[columnCount];

                for (int j = 0; j < columnCount; j++) {
                    targetRow[j] = (long) sourceRow[j];
                }

                result[i] = targetRow;
            }
        }

        return LongMatrix.wrapResult(result, columnCount);
    }

    /**
     * Combines corresponding cells of two matrices of the same shape.
     * At each position, {@code zipFunction} receives the values from
     * this matrix and {@code other}, in that order. The result has independent rows.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code zipFunction} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * @param <E> the type of exception the zip function may throw
     * @param other the second matrix
     * @param zipFunction the function to apply to corresponding values
     * @return a matrix of the combined values with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if an input matrix or {@code zipFunction} is {@code null} or the shapes differ
     * @throws E if {@code zipFunction} throws while combining values
     * @see #zipWith(FloatMatrix, FloatMatrix, Throwables.FloatTernaryOperator)
     * @see #add(FloatMatrix)
     * @see #subtract(FloatMatrix)
     * @see #matrixMultiply(FloatMatrix)
     */
    public <E extends Exception> FloatMatrix zipWith(final FloatMatrix other, final Throwables.FloatBinaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        checkZipShape(other);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final float[][] rows = a;
        final float[][] secondMatrix = other.a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final float[][] result = new float[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] row = rows[i];
                    final float[] otherRow = secondMatrix[i];
                    final float first = zipFunction.applyAsFloat(row[fromCol], otherRow[fromCol]);
                    final float[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, float[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsFloat(row[j], otherRow[j]);
                    }
                }
            });
            return wrapResult(result, cols);
        }

        float[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final float[] row = rows[i];
            final float[] otherRow = secondMatrix[i];
            final float first = zipFunction.applyAsFloat(row[0], otherRow[0]);
            if (result == null) {
                result = new float[rowCount][];
            }

            final float[] resultRow = new float[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = zipFunction.applyAsFloat(row[j], otherRow[j]);
            }

            result[i] = resultRow;
        }

        return wrapResult(result, cols);
    }

    /**
     * Combines corresponding cells of three matrices of the same shape.
     * At each position, {@code zipFunction} receives the values from
     * this matrix, {@code other} and {@code third}, in that order. The result has independent rows.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code zipFunction} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * FloatMatrix fma = matrix1.zipWith(matrix2, matrix3, Math::fma);
     * fma.get(0, 0);                                                                    // returns 8.0f (1*3 + 5)
     * matrix1.zipWith(matrix2, FloatMatrix.wrap(new float[][] {{1.0f}}), (a, b, c) -> a); // throws IllegalArgumentException (shape mismatch)
     * }</pre>
     *
     * @param <E> the type of exception the zip function may throw
     * @param other the second matrix
     * @param third the third matrix
     * @param zipFunction the function to apply to corresponding values
     * @return a matrix of the combined values with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if an input matrix or {@code zipFunction} is {@code null} or the shapes differ
     * @throws E if {@code zipFunction} throws while combining values
     * @see #zipWith(FloatMatrix, Throwables.FloatBinaryOperator)
     */
    public <E extends Exception> FloatMatrix zipWith(final FloatMatrix other, final FloatMatrix third, final Throwables.FloatTernaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        checkZipShape(other, third);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final float[][] rows = a;
        final float[][] secondMatrix = other.a;
        final float[][] thirdMatrix = third.a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final float[][] result = new float[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Float.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final float[] row = rows[i];
                    final float[] otherRow = secondMatrix[i];
                    final float[] thirdRow = thirdMatrix[i];
                    final float first = zipFunction.applyAsFloat(row[fromCol], otherRow[fromCol], thirdRow[fromCol]);
                    final float[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, float[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsFloat(row[j], otherRow[j], thirdRow[j]);
                    }
                }
            });
            return wrapResult(result, cols);
        }

        float[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final float[] row = rows[i];
            final float[] otherRow = secondMatrix[i];
            final float[] thirdRow = thirdMatrix[i];
            final float first = zipFunction.applyAsFloat(row[0], otherRow[0], thirdRow[0]);
            if (result == null) {
                result = new float[rowCount][];
            }

            final float[] resultRow = new float[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = zipFunction.applyAsFloat(row[j], otherRow[j], thirdRow[j]);
            }

            result[i] = resultRow;
        }

        return wrapResult(result, cols);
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
     * @return a stream of {@code min(rowCount, columnCount)} elements, empty if either dimension is zero
     * @see #mainDiagonalCopy()
     * @see #mainDiagonalPoints()
     */
    @Override
    public FloatStream mainDiagonalStream() {
        return isEmpty() ? FloatStream.empty() : lineStream(a, diagonalLength(), 0, 1);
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
     * @return a stream of {@code min(rowCount, columnCount)} elements, empty if either dimension is zero
     * @see #antiDiagonalCopy()
     * @see #antiDiagonalPoints()
     */
    @Override
    public FloatStream antiDiagonalStream() {
        return isEmpty() ? FloatStream.empty() : lineStream(a, diagonalLength(), columnCount - 1, -1);
    }

    /**
     * Traverses one cell per row. The column step is 1 for the main diagonal, -1 for
     * the anti-diagonal and 0 for a single column. Only the iterator's clearable
     * field may retain the rows, so the iterator body must never capture backingRows.
     *
     * @param backingRows the live row arrays
     * @param end number of rows to visit from row zero
     * @param firstColumn column in the first row
     * @param columnStep change in column per row
     * @return a stream over the selected cells
     */
    private static FloatStream lineStream(final float[][] backingRows, final int end, final int firstColumn, final int columnStep) {
        return FloatStream.of(new RowsBackedFloatIterator(backingRows) {
            private int cursor;

            private int columnAt(final int row) {
                return firstColumn + row * columnStep;
            }

            @Override
            public boolean hasNext() {
                return cursor < end;
            }

            @Override
            public float nextFloat() throws NoSuchElementException {
                if (cursor >= end) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int row = cursor++;
                final float value = rows[row][columnAt(row)];

                if (cursor == end) {
                    rows = null;
                }

                return value;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0) {
                    return;
                }

                final int remaining = end - cursor;

                if (n < remaining) {
                    cursor += (int) n;
                } else {
                    cursor = end;
                    rows = null;
                }
            }

            @Override
            public long count() {
                final int remaining = end - cursor;
                cursor = end;
                rows = null;
                return remaining;
            }

            @Override
            public float[] toArray() {
                final float[] result = new float[end - cursor];
                final float[][] data = rows;

                for (int i = 0, row = cursor; row < end; i++, row++) {
                    result[i] = data[row][columnAt(row)];
                }

                cursor = end;
                rows = null;
                return result;
            }

            @Override
            public FloatList toList() {
                return FloatList.of(toArray());
            }
        });
    }

    /**
     * Returns a stream of all elements in row-major order.
     * The stream visits rows from top to bottom and reads each row from left to right.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     *
     * <p>Calling {@code toArray()} or {@code toFloatList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.
     * The boxed {@code toList()} collects values incrementally and does not perform this size check.</p>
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
     * @return a stream of the elements, empty if the matrix is empty
     * @see #rowMajorStream(int, int)
     * @see #rowStreams()
     * @see #rowMajorPoints()
     */
    @Override
    public FloatStream rowMajorStream() {
        return rowMajorStream(0, rowCount);
    }

    /**
     * Returns a stream of elements from the rows in {@code [fromRowIndex, toRowIndex)} in row-major order.
     * The stream visits rows from top to bottom and reads each row from left to right.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     *
     * <p>Calling {@code toArray()} or {@code toFloatList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.
     * The boxed {@code toList()} collects values incrementally and does not perform this size check.</p>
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
     * @return a stream of the selected elements, empty if the range or the matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     * @see #rowMajorStream()
     * @see #rowStreams(int, int)
     * @see #rowMajorPoints(int, int)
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
                final float[] result = len == 0 ? new float[0] : copyRowMajor(rows, i, j, len);
                i = toRowIndex;
                j = 0;
                rows = null;
                return result;
            }

            @Override
            public FloatList toList() {
                return FloatList.of(toArray());
            }
        });
    }

    /**
     * Returns a stream of all elements in column-major order.
     * The stream visits columns from left to right and reads each column from top to bottom.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     *
     * <p>Calling {@code toArray()} or {@code toFloatList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.
     * The boxed {@code toList()} collects values incrementally and does not perform this size check.</p>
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
     * @return a stream of the elements, empty if the matrix is empty
     * @see #columnMajorStream(int, int)
     * @see #columnStreams()
     * @see #columnMajorPoints()
     */
    @Override
    public FloatStream columnMajorStream() {
        return columnMajorStream(0, columnCount);
    }

    /**
     * Returns a stream of elements from the columns in {@code [fromColumnIndex, toColumnIndex)} in column-major order.
     * The stream visits columns from left to right and reads each column from top to bottom.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     *
     * <p>Calling {@code toArray()} or {@code toFloatList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.
     * The boxed {@code toList()} collects values incrementally and does not perform this size check.</p>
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
     * @return a stream of the selected elements, empty if the range or the matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
     * @see #columnMajorStream()
     * @see #columnStreams(int, int)
     * @see #columnMajorPoints(int, int)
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
                    System.arraycopy(data[0], col, c, k, fullCols);
                } else if (shouldTileTranspose(rowCount, fullCols)) {
                    // Strip-mine columns outer and rows inner in 32x32 tiles with col outer and r inner so
                    // writes into c are contiguous (stride 1), avoiding power-of-2 set-associative cache thrashing.
                    int baseOffset = k;

                    for (int col0 = col; col0 < toColumnIndex;) {
                        final int colEnd = toColumnIndex - col0 > TRANSPOSE_TILE_SIZE ? col0 + TRANSPOSE_TILE_SIZE : toColumnIndex;

                        for (int row0 = 0; row0 < rowCount;) {
                            final int rowEnd = rowCount - row0 > TRANSPOSE_TILE_SIZE ? row0 + TRANSPOSE_TILE_SIZE : rowCount;

                            for (int colIdx = col0; colIdx < colEnd; colIdx++) {
                                int dstIdx = baseOffset + (colIdx - col0) * rowCount + row0;

                                for (int r = row0; r < rowEnd; r++) {
                                    c[dstIdx++] = data[r][colIdx];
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
     * Returns one stream per row, from top to bottom.
     * Each inner stream reads its row from left to right.
     *
     * <p>Each inner stream stays attached to the row array selected when the outer stream
     * produces it, even after {@link #flipVerticallyInPlace()}. Changes to unread cells
     * in that array remain visible. A retained stream can keep the array alive after a
     * terminal operation. To keep only summaries, reduce each row before collecting.</p>
     *
     * <p>For a single row as a flat stream, use
     * {@link #rowMajorStream(int, int) rowMajorStream(rowIndex, rowIndex + 1)}.</p>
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
     * @return one stream per row, with empty inner streams when there are no columns
     * @see #rowMajorStream(int, int)
     * @see #rowStreams(int, int)
     * @see #rowPoints()
     */
    @Override
    public Stream<FloatStream> rowStreams() {
        return rowStreams(0, rowCount);
    }

    /**
     * Returns one stream per row in {@code [fromRowIndex, toRowIndex)}, from top to bottom.
     * Each inner stream reads its row from left to right.
     *
     * <p>Each inner stream stays attached to the row array selected when the outer stream
     * produces it, even after {@link #flipVerticallyInPlace()}. Changes to unread cells
     * in that array remain visible. A retained stream can keep the array alive after a
     * terminal operation. To keep only summaries, reduce each row before collecting.</p>
     *
     * <p>For a single row as a flat stream, use
     * {@link #rowMajorStream(int, int) rowMajorStream(rowIndex, rowIndex + 1)}.</p>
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
     * @return one stream per selected row, with empty inner streams when there are no columns
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     * @see #rowMajorStream(int, int)
     * @see #rowStreams()
     * @see #rowPoints(int, int)
     */
    @Override
    public Stream<FloatStream> rowStreams(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex) {
            return Stream.empty();
        }

        if (columnCount == 0) {
            return emptyInnerStreams(toRowIndex - fromRowIndex, FloatStream::empty);
        }

        return IndexedStreamIterator.stream(a, fromRowIndex, toRowIndex, (rows, index) -> FloatStream.of(rows[index]));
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
     * FloatMatrix matrix = FloatMatrix.wrap(new float[][] {{1.0f, 2.0f}, {3.0f, 4.0f}});
     * matrix.columnStreams().count();                                   // returns 2 (one stream per column)
     * matrix.columnStreams().map(FloatStream::sum).toList();            // returns [4.0, 6.0]
     * matrix.columnStreams().map(FloatStream::toArray).toList().get(0); // returns [1.0f, 3.0f]
     *
     * FloatMatrix.empty().columnStreams().count();  // returns 0 (no columns)
     * }</pre>
     *
     * @return one stream per column, with empty inner streams when there are no rows
     * @see #columnMajorStream(int, int)
     * @see #columnStreams(int, int)
     * @see #columnPoints()
     */
    @Override
    public Stream<FloatStream> columnStreams() {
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
     * @return one stream per selected column, with empty inner streams when there are no rows
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
     * @see #columnMajorStream(int, int)
     * @see #columnStreams()
     * @see #columnPoints(int, int)
     */
    @Override
    public Stream<FloatStream> columnStreams(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex) {
            return Stream.empty();
        }

        if (rowCount == 0) {
            return emptyInnerStreams(toColumnIndex - fromColumnIndex, FloatStream::empty);
        }

        return IndexedStreamIterator.stream(a, fromColumnIndex, toColumnIndex, (rows, index) -> lineStream(rows, rows.length, index, 0));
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
    int length(final float[] row) {
        return row == null ? 0 : row.length;
    }

    @Override
    int elementBytes() {
        return Float.BYTES;
    }

    /**
     * Calls {@code action} with the cell value
     * for each cell in this matrix.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code action} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * @param <E> the type of exception the action may throw
     * @param action the action to perform for each cell
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a cell
     * @see #forEach(int, int, int, int, Throwables.FloatConsumer)
     * @see #map(Throwables.FloatUnaryOperator)
     * @see #updateAll(Throwables.FloatUnaryOperator)
     */
    public <E extends Exception> void forEach(final Throwables.FloatConsumer<E> action) throws IllegalArgumentException, E {
        forEach(0, rowCount, 0, columnCount, action);
    }

    /**
     * Calls {@code action} with the cell value
     * for each cell in the specified rectangular region.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code action} must be thread-safe.
     * On normal completion, each selected cell is visited exactly once. If the callback throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.</p>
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
     * @see #forEach(Throwables.FloatConsumer)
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
            Matrices.forEachCallbackBlock(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, Float.BYTES, 1, (fromRow, toRow, fromCol, toCol) -> {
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
        return renderPrimitive(true);
    }

    /**
     * Returns a hash code based on the shape and values of this matrix.
     * For a matrix with zero rows, the hash includes the logical column count.
     * Hashing follows {@link Float#floatToIntBits(float)}. All NaNs hash alike, and
     * positive and negative zero contribute different values.
     * Changing a cell can change the hash code.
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
     * @return a hash code consistent with {@link #equals(Object)}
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
     * Compares this matrix with the specified object by type, shape and cell values.
     * Only another {@code FloatMatrix} with the same dimensions and equal corresponding cells
     * can be equal to this matrix. Both dimensions matter even when the matrices are empty.
     * Comparison follows {@link Float#floatToIntBits(float)}. All NaNs compare equal, and
     * positive and negative zero compare unequal.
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
     * @param obj the object to compare with this matrix, possibly {@code null}
     * @return {@code true} if the types, dimensions and corresponding values match
     * @see #hashCode()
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
     * Returns a compact representation of this matrix in two-dimensional array format.
     * Each row is enclosed in brackets, with elements separated by a comma and a space.
     * A matrix with no rows renders as {@code "[]"}. A matrix with no columns shows each
     * empty row, for example {@code "[[], []]"} for a {@code 2 x 0} matrix.
     *
     * <p>Use {@link #println()} to print each row on a separate line.</p>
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
     * @return the formatted matrix
     * @see #println()
     */
    @Override
    public String toString() {
        return renderPrimitive(false);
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
}
