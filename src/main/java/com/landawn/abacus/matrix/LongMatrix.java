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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.IntFunction;
import java.util.random.RandomGenerator;

import com.landawn.abacus.util.Array;
import com.landawn.abacus.util.Arrays;
import com.landawn.abacus.util.InternalUtil;
import com.landawn.abacus.util.LongList;
import com.landawn.abacus.util.N;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.u.OptionalLong;
import com.landawn.abacus.util.stream.LongIteratorEx;
import com.landawn.abacus.util.stream.LongStream;
import com.landawn.abacus.util.stream.Stream;

/**
 * A mutable, rectangular matrix of {@code long} values with {@code long[][]} storage.
 *
 * <h2>Storage and shape</h2>
 *
 * <p>The constructor and {@link #wrap(long[]...)} require distinct, non-null rows of equal
 * length. They copy the outer array and share the rows. Cell changes are visible in both
 * directions. Replacing a row in the caller's outer array leaves the matrix unchanged.
 * {@link #copyOf(long[]...)} copies each row separately, even when a row appears more than once.</p>
 *
 * <p>Row and column indexes start at zero. Row and column ranges include the start and
 * exclude the end. {@link #rowView(int)} shares a row with the matrix.
 * {@link #rowCopy(int)} and {@link #columnCopy(int)} return independent arrays.</p>
 *
 * <p>{@link #resize(int, int)} and {@link #reshapeAndPad(int, int)} fill new cells with
 * {@code 0L}. {@link #reshape(int, int)} preserves the cell count.</p>
 *
 * <p>Maps and conversions allocate independent rows and preserve both dimensions, including
 * {@code 0 x N} and {@code N x 0}. A {@code 0 x 0} primitive result uses the result type's
 * shared empty instance, such as {@link #empty()} for this type.</p>
 *
 * <h2>Arithmetic and reductions</h2>
 *
 * <p>{@link #add(LongMatrix)} and {@link #subtract(LongMatrix)} operate cell by cell.
 * {@link #matrixMultiply(LongMatrix)} computes row-by-column dot products. Results wrap
 * modulo 2<sup>64</sup> in the signed {@code long} range. The corresponding
 * {@link #addExact(LongMatrix)}, {@link #subtractExact(LongMatrix)} and
 * {@link #matrixMultiplyExact(LongMatrix)} methods throw {@link ArithmeticException}
 * if a finished result cell is outside that range.</p>
 *
 * <p>{@link #matrixMultiplyExact(LongMatrix)} checks the completed dot product. Intermediate
 * values may exceed the {@code long} range if subsequent terms bring the result back into range.</p>
 *
 * <p>{@code rowMajorStream().sum()} returns a {@code long} and wraps on overflow. Use
 * {@link #rowStreams()} and {@link #columnStreams()} for per-row and per-column reductions.</p>
 *
 * <h2>Conversions</h2>
 *
 * <p>{@link #boxed()} returns a {@code Matrix<Long>}. {@link #unbox(Matrix)} converts
 * {@code null} cells to {@code 0L}. {@link #mapToObj(Throwables.LongFunction, Class)}
 * maps cells to a reference type. Both {@code boxed()} and {@code mapToObj} retain the
 * result element type even for an empty matrix.</p>
 *
 * <p>{@link #toIntMatrix()} retains the low 32 bits. {@link #toFloatMatrix()} and
 * {@link #toDoubleMatrix()} can round integers with magnitudes greater than 2<sup>24</sup>
 * and 2<sup>53</sup>, respectively.</p>
 *
 * <h2>Example</h2>
 *
 * <pre>{@code
 * LongMatrix values = LongMatrix.wrap(new long[] { Long.MAX_VALUE, 1, -1 });
 * LongMatrix weights = LongMatrix.wrap(new long[] { 1 }, new long[] { 1 }, new long[] { 1 });
 * LongMatrix total = values.matrixMultiplyExact(weights);
 * assert total.get(0, 0) == Long.MAX_VALUE;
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
 * @see FloatMatrix
 * @see DoubleMatrix
 */
public final class LongMatrix extends AbstractMatrix<long[], LongList, LongStream, Stream<LongStream>, LongMatrix> {

    /** The shared {@code 0 x 0} long matrix returned by {@link #empty()} and factories producing a {@code 0 x 0} result. */
    private static final LongMatrix EMPTY_LONG_MATRIX = new LongMatrix(new long[0][0]);

    /**
     * Constructs a matrix that shares the supplied row arrays.
     * The constructor copies the outer array. Replacing a row in {@code a} leaves the matrix
     * unchanged. Changes to a shared row are visible to both the caller and the matrix.
     * Use {@link #copyOf(long[]...)} for independent rows.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * long[][] data = {{1L, 2L, 3L}, {4L, 5L, 6L}};
     * LongMatrix matrix = new LongMatrix(data);
     * matrix.get(0, 0);                       // returns 1L
     * data[0][0] = 10L;
     * matrix.get(0, 0);                       // returns 10L (backing array is shared)
     *
     * new LongMatrix(null);                          // throws IllegalArgumentException
     * new LongMatrix(new long[][] {{1L}, {2L, 3L}}); // throws IllegalArgumentException (non-rectangular)
     * }</pre>
     *
     * @param a the rectangular array of distinct rows to share
     * @throws IllegalArgumentException if {@code a} or any row is {@code null}, the rows have different lengths,
     *         or two positions reference the same row array
     * @see #wrap(long[]...)
     */
    public LongMatrix(final long[][] a) throws IllegalArgumentException {
        super(a, long.class);
    }

    /**
     * Constructs a matrix with an explicit logical column count.
     *
     * @param a the row arrays to share; must be non-null, rectangular, and identity-distinct
     * @param columnCount the non-negative logical column count
     * @throws IllegalArgumentException if {@code a} or any row is {@code null}, {@code columnCount}
     *         is negative, a row's length differs from {@code columnCount}, or two positions share a row array
     */
    LongMatrix(final long[][] a, final int columnCount) throws IllegalArgumentException {
        super(a, long.class, columnCount);
    }

    /**
     * Constructs a matrix, optionally trusting library-allocated storage.
     *
     * <p>When {@code rowsAreKnownDistinct} is {@code true}, the caller's freshly allocated outer array
     * and non-null, rectangular, identity-distinct rows of length {@code columnCount} are trusted
     * directly without cloning the outer array or scanning per-row.</p>
     *
     * @param a the non-null rectangular array whose rows are shared
     * @param columnCount the non-negative logical column count
     * @param rowsAreKnownDistinct {@code true} only for freshly allocated outer and row arrays owned exclusively by this library
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code columnCount} is negative,
     *         or, when {@code rowsAreKnownDistinct} is {@code false}, if any row of {@code a} is {@code null},
     *         a row's length differs from {@code columnCount}, or two positions share a row array
     */
    private LongMatrix(final long[][] a, final int columnCount, final boolean rowsAreKnownDistinct) throws IllegalArgumentException {
        super(a, long.class, columnCount, rowsAreKnownDistinct);
    }

    /**
     * Canonicalizes a derived result: a genuinely {@code 0 x 0} result becomes the shared empty
     * instance, while {@code 0 x N} and {@code N x 0} results keep their logical shape. Callers
     * must supply a freshly allocated outer array and non-null, rectangular, identity-distinct rows
     * of length {@code columnCount}; this helper trusts those invariants without cloning the outer
     * array or scanning per-row.
     *
     * @param a the freshly allocated non-{@code null} outer array of non-{@code null}, rectangular, identity-distinct rows
     * @param columnCount the result's non-negative logical column count
     * @return the shared empty matrix when the result is {@code 0 x 0}, otherwise a new matrix
     * @throws IllegalArgumentException if {@code a} is {@code null} or {@code columnCount} is negative
     */
    static LongMatrix wrapResult(final long[][] a, final int columnCount) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        // Every wrapResult(...) call site (here, in the sibling matrix classes, in Matrix and in Matrices) passes
        // a freshly allocated outer array and non-null, rectangular, identity-distinct rows, so cloning the outer
        // array and per-row scanning can be skipped.
        return a.length == 0 && columnCount == 0 ? EMPTY_LONG_MATRIX : new LongMatrix(a, columnCount, true);
    }

    /** Returns a zero-filled result for a validated shape, sharing only the 0 x 0 singleton. */
    static LongMatrix newBlankResult(final int rowCount, final int columnCount) {
        return rowCount == 0 && columnCount == 0 ? EMPTY_LONG_MATRIX : wrapResult(newRows(rowCount, columnCount), columnCount);
    }

    /**
     * Allocates a validated shape one row at a time. This avoids the cost of a
     * multidimensional allocation on tall matrices and keeps zero-length rows distinct.
     */
    static long[][] newRows(final int rowCount, final int columnCount) {
        final long[][] rows = new long[rowCount][];
        for (int i = 0; i < rowCount; i++) {
            rows[i] = new long[columnCount];
        }
        return rows;
    }

    /**
     * Returns the shared {@code 0 x 0} matrix.
     * A matrix with only one zero dimension is also empty and retains its other dimension.
     *
     * <p>Java arrays with no rows carry no column count. Wrapping or copying
     * {@code new long[0][n]} yields this singleton. To create a {@code 0 x n} matrix,
     * use {@code LongMatrix.empty().resize(0, n)}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.empty();
     * matrix.rowCount();                                                // returns 0
     * matrix.columnCount();                                             // returns 0
     * matrix.isEmpty();                                                 // returns true
     * boolean sameSingleton = LongMatrix.empty() == LongMatrix.empty(); // true (shared singleton)
     * }</pre>
     *
     * @return the shared {@code 0 x 0} matrix
     * @see #isEmpty()
     */
    public static LongMatrix empty() {
        return EMPTY_LONG_MATRIX;
    }

    /**
     * Wraps the supplied rows in a matrix.
     * The outer array is copied. Replacing a row in {@code a} leaves the matrix unchanged.
     * Changes to a shared row are visible to both the caller and the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.get(0, 1);                       // returns 2L
     * matrix.rowCount();                      // returns 2
     *
     * LongMatrix.wrap((long[][]) null);               // throws IllegalArgumentException
     * LongMatrix.wrap().isEmpty();                    // returns true (no rows)
     * LongMatrix.wrap(new long[][] {{1L, 2L}, {3L}}); // throws IllegalArgumentException (non-rectangular)
     * }</pre>
     *
     * @param a the rectangular array of distinct rows to share
     * @return a matrix sharing the supplied rows, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null}, the rows have different lengths,
     *         or two positions reference the same row array
     * @see #copyOf(long[]...)
     */
    public static LongMatrix wrap(final long[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);
        return a.length == 0 ? EMPTY_LONG_MATRIX : new LongMatrix(a);
    }

    /**
     * Copies the supplied rows into a matrix with independent storage.
     * Each row is copied separately, so the same input array can appear in multiple positions.
     * Changing a cell in the input or the matrix leaves the other unchanged.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * long[][] data = {{1L, 2L}, {3L, 4L}};
     * LongMatrix matrix = LongMatrix.copyOf(data);
     * data[0][0] = 10L;
     * matrix.get(0, 0);                       // returns 1L (copy is independent)
     *
     * LongMatrix.copyOf((long[][]) null);               // throws IllegalArgumentException
     * LongMatrix.copyOf(new long[][] {{1L, 2L}, {3L}}); // throws IllegalArgumentException (non-rectangular)
     * }</pre>
     *
     * @param a the rectangular array of rows to copy
     * @return a matrix with independent copies of the rows, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null} or the rows have different lengths
     * @see #wrap(long[]...)
     * @see #copy()
     */
    public static LongMatrix copyOf(final long[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_LONG_MATRIX;
        }

        final long[][] rows = snapshotRectangularRows(a);
        final int columnCount = rows[0].length;

        for (int i = 0; i < rows.length; i++) {
            rows[i] = columnCount == 0 ? new long[0] : rows[i].clone();
        }

        return wrapResult(rows, columnCount);
    }

    /**
     * Creates a matrix by converting the supplied {@code int} values to {@code long}.
     * Java's widening conversion preserves the value and sign of every {@code int}.
     *
     * <p>Repeated input rows are allowed. Each occurrence becomes an independent result row.
     * Later changes to the source array leave the matrix unchanged.
     * The conversion may run in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.from(new int[][] {{1, 2}, {3, 4}});
     * matrix.get(0, 0);                       // returns 1L (int 1 widened to long)
     * matrix.get(1, 1);                       // returns 4L
     *
     * LongMatrix.from((int[][]) null);                 // throws IllegalArgumentException
     * LongMatrix.from(new int[][] {{1}, {2, 3}});      // throws IllegalArgumentException (jagged rows)
     * }</pre>
     *
     * @param a the rectangular array of rows to convert
     * @return a matrix with the converted values, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null} or the rows have different lengths
     * @see IntMatrix#toLongMatrix()
     * @see #from(char[]...)
     * @see #from(byte[]...)
     * @see #from(short[]...)
     */
    public static LongMatrix from(final int[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_LONG_MATRIX;
        }

        if (a.length == 1) {
            final int[] firstRow = requireRow(a[0], 0);
            return fromRows(new int[][] { firstRow }, firstRow.length);
        }

        final int[][] rows = snapshotRectangularRows(a);
        return fromRows(rows, rows[0].length);
    }

    /** Widens a rectangular snapshot or a matrix's own row table, preserving the width even for zero rows. */
    static LongMatrix fromRows(final int[][] rows, final int columnCount) {
        final int rowCount = rows.length;
        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        final long[][] result;
        if (Matrices.shouldRunInParallelUnchecked((long) rowCount * columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            result = newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final int[] sourceRow = rows[i];
                    final long[] targetRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        targetRow[j] = sourceRow[j];
                    }
                }
            });
        } else if (columnCount == 1) {
            result = new long[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = new long[] { rows[i][0] };
            }
        } else {
            result = new long[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = widenRow(rows[i]);
            }
        }

        return wrapResult(result, columnCount);
    }

    private static long[] widenRow(final int[] sourceRow) {
        final long[] targetRow = new long[sourceRow.length];

        for (int j = 0; j < sourceRow.length; j++) {
            targetRow[j] = sourceRow[j];
        }

        return targetRow;
    }

    /**
     * Creates a matrix by converting the supplied {@code char} values to {@code long}.
     * Each UTF-16 code unit becomes its unsigned numeric value in {@code [0, 65535]}.
     * For example, {@code 'A'} has the value {@code 65}. The conversion is exact.
     *
     * <p>Repeated input rows are allowed. Each occurrence becomes an independent result row.
     * Later changes to the source array leave the matrix unchanged.
     * The conversion may run in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.from(new char[][] {{'A', 'B'}, {'C', 'D'}});
     * matrix.get(0, 0);                       // returns 65L ('A')
     * matrix.get(1, 1);                       // returns 68L ('D')
     *
     * LongMatrix.from((char[][]) null);                  // throws IllegalArgumentException
     * LongMatrix.from(new char[][] {{'A'}, {'B', 'C'}}); // throws IllegalArgumentException (jagged rows)
     * }</pre>
     *
     * @param a the rectangular array of rows to convert
     * @return a matrix with the converted values, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null} or the rows have different lengths
     * @see CharMatrix#toLongMatrix()
     * @see #from(int[]...)
     * @see #from(byte[]...)
     * @see #from(short[]...)
     */
    public static LongMatrix from(final char[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_LONG_MATRIX;
        }

        if (a.length == 1) {
            final char[] firstRow = requireRow(a[0], 0);
            return fromRows(new char[][] { firstRow }, firstRow.length);
        }

        final char[][] rows = snapshotRectangularRows(a);
        return fromRows(rows, rows[0].length);
    }

    /** Widens a rectangular snapshot or a matrix's own row table, preserving the width even for zero rows. */
    static LongMatrix fromRows(final char[][] rows, final int columnCount) {
        final int rowCount = rows.length;
        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        final long[][] result;
        if (Matrices.shouldRunInParallelUnchecked((long) rowCount * columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            result = newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final char[] sourceRow = rows[i];
                    final long[] targetRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        targetRow[j] = sourceRow[j];
                    }
                }
            });
        } else if (columnCount == 1) {
            result = new long[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = new long[] { rows[i][0] };
            }
        } else {
            result = new long[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = widenRow(rows[i]);
            }
        }

        return wrapResult(result, columnCount);
    }

    private static long[] widenRow(final char[] sourceRow) {
        final long[] targetRow = new long[sourceRow.length];

        for (int j = 0; j < sourceRow.length; j++) {
            targetRow[j] = sourceRow[j];
        }

        return targetRow;
    }

    /**
     * Creates a matrix by converting the supplied {@code byte} values to {@code long}.
     * Java's widening conversion preserves the value and sign of every {@code byte}.
     *
     * <p>Repeated input rows are allowed. Each occurrence becomes an independent result row.
     * Later changes to the source array leave the matrix unchanged.
     * The conversion may run in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.from(new byte[][] {{1, 2}, {3, 4}});
     * matrix.get(1, 0);                       // returns 3L
     *
     * LongMatrix signed = LongMatrix.from(new byte[][] {{-1, -128}});
     * signed.get(0, 0);                       // returns -1L (sign-extended)
     * signed.get(0, 1);                       // returns -128L (sign-extended)
     *
     * LongMatrix.from((byte[][]) null);            // throws IllegalArgumentException
     * LongMatrix.from(new byte[][] {{1}, {2, 3}}); // throws IllegalArgumentException (jagged rows)
     * }</pre>
     *
     * @param a the rectangular array of rows to convert
     * @return a matrix with the converted values, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null} or the rows have different lengths
     * @see ByteMatrix#toLongMatrix()
     * @see #from(int[]...)
     * @see #from(char[]...)
     * @see #from(short[]...)
     */
    public static LongMatrix from(final byte[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_LONG_MATRIX;
        }

        if (a.length == 1) {
            final byte[] firstRow = requireRow(a[0], 0);
            return fromRows(new byte[][] { firstRow }, firstRow.length);
        }

        final byte[][] rows = snapshotRectangularRows(a);
        return fromRows(rows, rows[0].length);
    }

    /** Widens a rectangular snapshot or a matrix's own row table, preserving the width even for zero rows. */
    static LongMatrix fromRows(final byte[][] rows, final int columnCount) {
        final int rowCount = rows.length;
        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        final long[][] result;
        if (Matrices.shouldRunInParallelUnchecked((long) rowCount * columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            result = newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final byte[] sourceRow = rows[i];
                    final long[] targetRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        targetRow[j] = sourceRow[j];
                    }
                }
            });
        } else if (columnCount == 1) {
            result = new long[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = new long[] { rows[i][0] };
            }
        } else {
            result = new long[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = widenRow(rows[i]);
            }
        }

        return wrapResult(result, columnCount);
    }

    private static long[] widenRow(final byte[] sourceRow) {
        final long[] targetRow = new long[sourceRow.length];

        for (int j = 0; j < sourceRow.length; j++) {
            targetRow[j] = sourceRow[j];
        }

        return targetRow;
    }

    /**
     * Creates a matrix by converting the supplied {@code short} values to {@code long}.
     * Java's widening conversion preserves the value and sign of every {@code short}.
     *
     * <p>Repeated input rows are allowed. Each occurrence becomes an independent result row.
     * Later changes to the source array leave the matrix unchanged.
     * The conversion may run in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.from(new short[][] {{1, 2}, {3, 4}});
     * matrix.get(1, 1);                       // returns 4L
     *
     * LongMatrix signed = LongMatrix.from(new short[][] {{-1, -32768}});
     * signed.get(0, 1);                       // returns -32768L (sign-extended)
     *
     * LongMatrix.from((short[][]) null);            // throws IllegalArgumentException
     * LongMatrix.from(new short[][] {{1}, {2, 3}}); // throws IllegalArgumentException (jagged rows)
     * }</pre>
     *
     * @param a the rectangular array of rows to convert
     * @return a matrix with the converted values, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null} or the rows have different lengths
     * @see ShortMatrix#toLongMatrix()
     * @see #from(int[]...)
     * @see #from(char[]...)
     * @see #from(byte[]...)
     */
    public static LongMatrix from(final short[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_LONG_MATRIX;
        }

        if (a.length == 1) {
            final short[] firstRow = requireRow(a[0], 0);
            return fromRows(new short[][] { firstRow }, firstRow.length);
        }

        final short[][] rows = snapshotRectangularRows(a);
        return fromRows(rows, rows[0].length);
    }

    /** Widens a rectangular snapshot or a matrix's own row table, preserving the width even for zero rows. */
    static LongMatrix fromRows(final short[][] rows, final int columnCount) {
        final int rowCount = rows.length;
        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        final long[][] result;
        if (Matrices.shouldRunInParallelUnchecked((long) rowCount * columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            result = newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final short[] sourceRow = rows[i];
                    final long[] targetRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        targetRow[j] = sourceRow[j];
                    }
                }
            });
        } else if (columnCount == 1) {
            result = new long[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = new long[] { rows[i][0] };
            }
        } else {
            result = new long[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = widenRow(rows[i]);
            }
        }

        return wrapResult(result, columnCount);
    }

    private static long[] widenRow(final short[] sourceRow) {
        final long[] targetRow = new long[sourceRow.length];

        for (int j = 0; j < sourceRow.length; j++) {
            targetRow[j] = sourceRow[j];
        }

        return targetRow;
    }

    /**
     * Creates a {@code 1 x columnCount} matrix of random {@code long} values.
     * Values are uniformly distributed over the full {@code long} range.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.randomRow(5);
     * matrix.rowCount();          // returns 1
     * matrix.columnCount();       // returns 5
     *
     * LongMatrix.randomRow(0).columnCount();   // returns 0 (1x0 matrix)
     * LongMatrix.randomRow(-1);                // throws IllegalArgumentException (negative columnCount)
     * }</pre>
     *
     * @param columnCount the non-negative number of columns
     * @return a matrix of shape {@code 1 x columnCount}, including {@code 1 x 0} when the row is empty
     * @throws IllegalArgumentException if {@code columnCount} is negative
     * @see #randomRow(int, RandomGenerator)
     * @see #random(int, int)
     */
    public static LongMatrix randomRow(final int columnCount) throws IllegalArgumentException {
        return randomRow(columnCount, defaultRandomGenerator());
    }

    /**
     * Creates a {@code 1 x columnCount} matrix of random {@code long} values using the supplied generator.
     * With a uniform generator, values are uniformly distributed over the full {@code long} range.
     *
     * <p>Each cell uses one call to {@link RandomGenerator#nextLong()}
     * from left to right.
     * An empty matrix consumes no random values. Use a deterministically seeded generator
     * for reproducible results.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.randomRow(4, new java.util.Random(42L));
     * matrix.rowCount();          // returns 1
     * matrix.columnCount();       // returns 4
     *
     * LongMatrix.randomRow(0, new java.util.Random(42L)).columnCount(); // returns 0 (1x0 matrix)
     * LongMatrix.randomRow(-1, new java.util.Random(42L));              // throws IllegalArgumentException
     * LongMatrix.randomRow(4, null);                                    // throws IllegalArgumentException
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
    public static LongMatrix randomRow(final int columnCount, final RandomGenerator randomGenerator) throws IllegalArgumentException, RuntimeException {
        return random(1, columnCount, randomGenerator);
    }

    /**
     * Creates a {@code rowCount x columnCount} matrix of random {@code long} values.
     * Values are uniformly distributed over the full {@code long} range.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.random(2, 3);
     * matrix.rowCount();          // returns 2
     * matrix.columnCount();       // returns 3
     *
     * LongMatrix.random(0, 0).isEmpty();    // returns true (shared empty singleton)
     * LongMatrix.random(2, -1);             // throws IllegalArgumentException (negative columnCount)
     * LongMatrix.random(-1, 2);             // throws IllegalArgumentException (negative rowCount)
     * }</pre>
     *
     * @param rowCount the non-negative number of rows
     * @param columnCount the non-negative number of columns
     * @return a matrix of shape {@code rowCount x columnCount}, or {@link #empty()} when both dimensions are zero
     * @throws IllegalArgumentException if either dimension is negative
     * @see #random(int, int, RandomGenerator)
     * @see #randomRow(int)
     */
    public static LongMatrix random(final int rowCount, final int columnCount) throws IllegalArgumentException {
        return random(rowCount, columnCount, defaultRandomGenerator());
    }

    /**
     * Creates a {@code rowCount x columnCount} matrix of random {@code long} values using the supplied generator.
     * With a uniform generator, values are uniformly distributed over the full {@code long} range.
     *
     * <p>Each cell uses one call to {@link RandomGenerator#nextLong()}
     * in row-major order.
     * An empty matrix consumes no random values. Use a deterministically seeded generator
     * for reproducible results.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix m1 = LongMatrix.random(2, 3, new java.util.Random(42L));
     * LongMatrix m2 = LongMatrix.random(2, 3, new java.util.Random(42L));
     * m1.equals(m2);                                                     // returns true (reproducible)
     *
     * boolean sharedEmpty = LongMatrix.random(0, 0, new java.util.Random(42L)) == LongMatrix.empty(); // true
     * LongMatrix.random(2, 3, null);                                            // throws IllegalArgumentException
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
    public static LongMatrix random(final int rowCount, final int columnCount, final RandomGenerator randomGenerator)
            throws IllegalArgumentException, RuntimeException {
        checkNonNegativeShape(rowCount, columnCount);
        N.checkArgNotNull(randomGenerator, cs.randomGenerator);

        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        // Draw cell (0, 0) before allocating the outer table and each row's first cell before
        // allocating that row, so a failing generator avoids wasting heap while preserving row-major order.
        final long firstValue = randomGenerator.nextLong();
        final long[][] a = new long[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final long firstCell = i == 0 ? firstValue : randomGenerator.nextLong();
            final long[] row = new long[columnCount];
            row[0] = firstCell;

            for (int j = 1; j < columnCount; j++) {
                row[j] = randomGenerator.nextLong();
            }

            a[i] = row;
        }

        return wrapResult(a, columnCount);
    }

    /**
     * Creates a single row of consecutive values starting at {@code startInclusive} with increment {@code 1}.
     * The row excludes {@code endExclusive}.
     * The result has shape {@code 1 x 0} if {@code startInclusive >= endExclusive}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix.range(0L, 5L).columnCount();   // returns 5 -> [[0, 1, 2, 3, 4]]
     * LongMatrix.range(2L, 5L).get(0, 0);       // returns 2L -> [[2, 3, 4]]
     *
     * LongMatrix.range(5L, 0L).columnCount();   // returns 0 (start >= end, 1x0 matrix)
     * LongMatrix.range(3L, 3L).columnCount();   // returns 0 (empty half-open range)
     * }</pre>
     *
     * @param startInclusive the starting value (inclusive)
     * @param endExclusive the ending value (exclusive)
     * @return a matrix of shape {@code 1 x n} where {@code n} is the mathematical count
     *         {@code max(0, endExclusive - startInclusive)} (without 64-bit {@code long} wrap-around)
     * @throws IllegalArgumentException if the resulting range would contain more than {@code Integer.MAX_VALUE} elements
     * @see #rangeClosed(long, long)
     */
    public static LongMatrix range(final long startInclusive, final long endExclusive) throws IllegalArgumentException {
        final long[] row = ownedRangeRow(Array.range(startInclusive, endExclusive));
        return wrapResult(new long[][] { row }, row.length);
    }

    /**
     * Creates a single row of values starting at {@code startInclusive} with increment {@code step}.
     * The row excludes {@code endExclusive}.
     * A positive step produces ascending values and a negative step produces descending values.
     * If the step points away from the end, the result has shape {@code 1 x 0}.
     * Equal bounds produce an empty row for any nonzero step.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix.range(0L, 10L, 2L).columnCount();   // returns 5 -> [[0, 2, 4, 6, 8]]
     * LongMatrix.range(10L, 0L, -2L).get(0, 0);      // returns 10L -> [[10, 8, 6, 4, 2]]
     *
     * LongMatrix.range(0L, 10L, -1L).columnCount();  // returns 0 (step is wrong direction)
     * LongMatrix.range(0L, 10L, 0L);                 // throws IllegalArgumentException (step is zero)
     * }</pre>
     *
     * @param startInclusive the starting value (inclusive)
     * @param endExclusive the ending value (exclusive)
     * @param step the nonzero increment
     * @return a matrix with one row containing the generated values
     * @throws IllegalArgumentException if {@code step} is zero or the range would contain more than
     *         {@code Integer.MAX_VALUE} elements
     * @see #rangeClosed(long, long, long)
     */
    public static LongMatrix range(final long startInclusive, final long endExclusive, final long step) throws IllegalArgumentException {
        N.checkArgument(step != 0, "Parameter '{}' cannot be zero", cs.step);
        final long[] row = ownedRangeRow(Array.range(startInclusive, endExclusive, step));
        return wrapResult(new long[][] { row }, row.length);
    }

    /**
     * Creates a single row of consecutive values starting at {@code startInclusive} with increment {@code 1}.
     * The row includes {@code endInclusive}.
     * The result has shape {@code 1 x 0} if {@code startInclusive > endInclusive}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix.rangeClosed(0L, 4L).columnCount();   // returns 5 -> [[0, 1, 2, 3, 4]]
     * LongMatrix.rangeClosed(5L, 5L).get(0, 0);       // returns 5L -> [[5]] (endpoint included)
     *
     * LongMatrix.rangeClosed(5L, 0L).columnCount();   // returns 0 (start > end, 1x0 matrix)
     * LongMatrix.rangeClosed(3L, 2L).columnCount();   // returns 0 (descending without step)
     * }</pre>
     *
     * @param startInclusive the starting value (inclusive)
     * @param endInclusive the ending value (inclusive)
     * @return a matrix of shape {@code 1 x n} where {@code n} is the mathematical count
     *         {@code max(0, endInclusive - startInclusive + 1)} (without 64-bit {@code long} wrap-around)
     * @throws IllegalArgumentException if the resulting range would contain more than {@code Integer.MAX_VALUE} elements
     * @see #range(long, long)
     */
    public static LongMatrix rangeClosed(final long startInclusive, final long endInclusive) throws IllegalArgumentException {
        final long[] row = ownedRangeRow(Array.rangeClosed(startInclusive, endInclusive));
        return wrapResult(new long[][] { row }, row.length);
    }

    /**
     * Creates a single row of values starting at {@code startInclusive} with increment {@code step}.
     * The row includes {@code endInclusive} only if a step lands on it.
     * A positive step produces ascending values and a negative step produces descending values.
     * If the step points away from the end, the result has shape {@code 1 x 0}.
     * Equal bounds produce one value for any nonzero step.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix.rangeClosed(0L, 8L, 2L).columnCount();    // returns 5 -> [[0, 2, 4, 6, 8]]
     * LongMatrix.rangeClosed(0L, 9L, 2L).columnCount();    // returns 5 -> [[0, 2, 4, 6, 8]] (9 not reachable)
     *
     * LongMatrix.rangeClosed(10L, 0L, -2L).get(0, 0);      // returns 10L -> [[10, 8, 6, 4, 2, 0]]
     * LongMatrix.rangeClosed(0L, 8L, 0L);                  // throws IllegalArgumentException (step is zero)
     * }</pre>
     *
     * @param startInclusive the starting value (inclusive)
     * @param endInclusive the ending value (inclusive if reached)
     * @param step the nonzero increment
     * @return a matrix with one row containing the generated values
     * @throws IllegalArgumentException if {@code step} is zero or the range would contain more than
     *         {@code Integer.MAX_VALUE} elements
     * @see #range(long, long, long)
     */
    public static LongMatrix rangeClosed(final long startInclusive, final long endInclusive, final long step) throws IllegalArgumentException {
        N.checkArgument(step != 0, "Parameter '{}' cannot be zero", cs.step);
        final long[] row = ownedRangeRow(Array.rangeClosed(startInclusive, endInclusive, step));
        return wrapResult(new long[][] { row }, row.length);
    }

    /**
     * Returns {@code row}, or a new zero-length array in place of the shared empty-array constant that
     * {@code Array.range} and {@code Array.rangeClosed} return for an empty range. Every other factory
     * allocates its own rows; without this, rows taken from two independently created empty range
     * matrices would be the same array and could not be wrapped together.
     *
     * @param row the range values
     * @return {@code row}, or a new zero-length array if {@code row} is empty
     */
    private static long[] ownedRangeRow(final long[] row) {
        return row.length == 0 ? new long[0] : row;
    }

    /**
     * Creates a square matrix by copying {@code mainDiagonal} onto the main diagonal.
     * The values run from top to bottom starting at the upper-left corner.
     * All other cells contain {@code 0L}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.ofMainDiagonal(new long[] {1L, 2L, 3L});
     * matrix.get(0, 0);                       // returns 1L
     * matrix.get(1, 1);                       // returns 2L
     * matrix.get(0, 1);                       // returns 0L (off-diagonal)
     * // matrix is [[1, 0, 0], [0, 2, 0], [0, 0, 3]]
     *
     * LongMatrix.ofMainDiagonal(null);                    // throws IllegalArgumentException (null array)
     * LongMatrix.ofMainDiagonal(new long[0]).isEmpty();   // returns true
     * }</pre>
     *
     * @param mainDiagonal the values of the main diagonal, in row order
     * @return a square matrix of side length {@code mainDiagonal.length}, or {@link #empty()} for an empty array
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null}
     * @see #ofAntiDiagonal(long[])
     * @see #ofDiagonals(long[], long[])
     */
    public static LongMatrix ofMainDiagonal(final long[] mainDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(mainDiagonal, cs.mainDiagonal);

        return ofDiagonals(mainDiagonal, null);
    }

    /**
     * Creates a square matrix by copying {@code antiDiagonal} onto the anti-diagonal.
     * The values run from top to bottom starting at the upper-right corner.
     * All other cells contain {@code 0L}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.ofAntiDiagonal(new long[] {1L, 2L, 3L});
     * matrix.get(0, 2);                       // returns 1L
     * matrix.get(2, 0);                       // returns 3L
     * matrix.get(0, 0);                       // returns 0L (off anti-diagonal)
     * // matrix is [[0, 0, 1], [0, 2, 0], [3, 0, 0]]
     *
     * LongMatrix.ofAntiDiagonal(null);                    // throws IllegalArgumentException (null array)
     * LongMatrix.ofAntiDiagonal(new long[0]).isEmpty();   // returns true
     * }</pre>
     *
     * @param antiDiagonal the values of the anti-diagonal, in row order
     * @return a square matrix of side length {@code antiDiagonal.length}, or {@link #empty()} for an empty array
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null}
     * @see #ofMainDiagonal(long[])
     * @see #ofDiagonals(long[], long[])
     */
    public static LongMatrix ofAntiDiagonal(final long[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);

        return ofDiagonals(null, antiDiagonal);
    }

    /**
     * Creates a square matrix by copying each diagonal from top to bottom. The main diagonal
     * starts at the upper left and the anti-diagonal starts at the upper right. All other cells
     * contain {@code 0L}.
     *
     * <p>At least one array must be non-{@code null}. A {@code null} or empty array supplies
     * no values for that diagonal. If both arrays contain elements, they must have equal length
     * and the main diagonal takes precedence at the center of an odd-sized matrix.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.ofDiagonals(new long[] {1L, 2L, 3L}, new long[] {4L, 5L, 6L});
     * matrix.get(0, 0);                       // returns 1L (main diagonal)
     * matrix.get(0, 2);                       // returns 4L (anti-diagonal)
     * matrix.get(1, 1);                       // returns 2L (overlap: main takes precedence)
     * // matrix is [[1, 0, 4], [0, 2, 0], [6, 0, 3]]
     *
     * LongMatrix.ofDiagonals(null, null);                                   // throws IllegalArgumentException (both null)
     * LongMatrix.ofDiagonals(new long[] {1L, 2L}, new long[] {3L, 4L, 5L}); // throws IllegalArgumentException (length mismatch)
     * }</pre>
     *
     * @param mainDiagonal the main diagonal values, or {@code null} to omit them
     * @param antiDiagonal the anti-diagonal values, or {@code null} to omit them
     * @return a square matrix whose side length is the number of values in either nonempty array,
     *         or {@link #empty()} if neither array contains values
     * @throws IllegalArgumentException if both arrays are {@code null} or two nonempty arrays have different lengths
     * @see #ofMainDiagonal(long[])
     * @see #ofAntiDiagonal(long[])
     */
    public static LongMatrix ofDiagonals(final long[] mainDiagonal, final long[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgument(mainDiagonal != null || antiDiagonal != null, "Both '{}' and '{}' cannot be null", cs.mainDiagonal, cs.antiDiagonal);

        final int mainLength = N.len(mainDiagonal);
        final int antiLength = N.len(antiDiagonal);
        N.checkArgument(mainLength == 0 || antiLength == 0 || mainLength == antiLength,
                "The lengths of 'mainDiagonal' and 'antiDiagonal' must be the same: mainDiagonal length={}, antiDiagonal length={}", mainLength, antiLength);

        final int len = Math.max(mainLength, antiLength);
        if (len == 0) {
            return EMPTY_LONG_MATRIX;
        }

        final long[][] result = new long[len][];
        for (int i = 0; i < len; i++) {
            final long[] row = new long[len];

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
     * Converts a {@code Matrix<Long>} to a primitive {@code LongMatrix}.
     * Each {@code null} cell becomes {@code 0L}. The conversion preserves both dimensions
     * and may run in parallel.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Long> boxed = Matrix.wrap(Long.class, new Long[][] {{1L, 2L}, {3L, 4L}});
     * LongMatrix primitive = LongMatrix.unbox(boxed);
     * primitive.get(0, 1);                    // returns 2L
     * primitive.get(1, 0);                    // returns 3L
     *
     * Matrix<Long> withNull = Matrix.wrap(Long.class, new Long[][] {{1L, null}});
     * LongMatrix.unbox(withNull).get(0, 1);     // returns 0L (null becomes 0L)
     * LongMatrix.unbox((Matrix<Long>) null);    // throws IllegalArgumentException
     * }</pre>
     *
     * @param x the boxed matrix to convert
     * @return a matrix with the same shape as {@code x} and independent rows,
     *         or {@link #empty()} for a {@code 0 x 0} input
     * @throws IllegalArgumentException if {@code x} is {@code null}
     * @throws ClassCastException if an unchecked conversion left a non-null cell of a type other than {@code Long}
     * @see #boxed()
     */
    public static LongMatrix unbox(final Matrix<Long> x) throws IllegalArgumentException, ClassCastException {
        N.checkArgNotNull(x, cs.x);

        if (x.isEmpty()) {
            return newBlankResult(x.rowCount, x.columnCount);
        }

        // An unchecked cast can hide incompatible cells. Mapping checks each value as it
        // goes, allocates rows on demand and stops large parallel batches on failure.
        if (x.elementType != Long.class) {
            return x.mapToLong(value -> value == null ? 0L : value);
        }

        final int rowCount = x.rowCount;
        final int columnCount = x.columnCount;
        final Long[][] rows = x.a;
        final long[][] result;

        if (Matrices.shouldRunInParallel(x, x.elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
            result = newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final Long[] sourceRow = rows[i];
                    final long[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        final Long value = sourceRow[j];
                        resultRow[j] = value == null ? 0L : value;
                    }
                }
            });
        } else if (columnCount == 1) {
            result = new long[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                final Long value = rows[i][0];
                result[i] = new long[] { value == null ? 0L : value };
            }
        } else {
            result = new long[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                final Long[] sourceRow = rows[i];
                final long[] resultRow = new long[columnCount];

                for (int j = 0; j < columnCount; j++) {
                    final Long value = sourceRow[j];
                    resultRow[j] = value == null ? 0L : value;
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.get(0, 1);                       // returns 2L
     * matrix.get(1, 0);                       // returns 3L
     *
     * matrix.get(2, 0);                       // throws ArrayIndexOutOfBoundsException (row out of range)
     * matrix.get(0, -1);                      // throws ArrayIndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return the element at {@code (rowIndex, columnIndex)}
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #get(Point)
     */
    public long get(final int rowIndex, final int columnIndex) throws ArrayIndexOutOfBoundsException {
        return a[rowIndex][columnIndex];
    }

    /**
     * Returns the element at the specified point.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.get(Point.of(0, 1));             // returns 2L
     * matrix.get(Point.of(1, 1));             // returns 4L
     *
     * matrix.get((Point) null);               // throws IllegalArgumentException
     * matrix.get(Point.of(5, 0));             // throws ArrayIndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param point the zero-based row and column indexes
     * @return the element at the specified point
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)}
     *         or {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #get(int, int)
     */
    public long get(final Point point) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        return a[point.rowIndex()][point.columnIndex()];
    }

    /**
     * Sets the element at {@code (rowIndex, columnIndex)} to {@code value}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.set(0, 1, 9L);
     * matrix.get(0, 1);                       // returns 9L (was 2L)
     * matrix.set(1, 0, -5L);
     * matrix.get(1, 0);                       // returns -5L
     *
     * matrix.set(2, 0, 7L);                   // throws ArrayIndexOutOfBoundsException (row out of range)
     * matrix.set(0, -1, 7L);                  // throws ArrayIndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @param value the value to store
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #set(Point, long)
     */
    public void set(final int rowIndex, final int columnIndex, final long value) throws ArrayIndexOutOfBoundsException {
        a[rowIndex][columnIndex] = value;
    }

    /**
     * Sets the element at the specified point to {@code value}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.set(Point.of(0, 1), 9L);
     * matrix.get(0, 1);                       // returns 9L
     * matrix.set(Point.of(1, 1), 0L);
     * matrix.get(1, 1);                       // returns 0L
     *
     * matrix.set((Point) null, 1L);           // throws IllegalArgumentException
     * matrix.set(Point.of(5, 0), 1L);         // throws ArrayIndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param point the zero-based row and column indexes
     * @param value the value to store
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)}
     *         or {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #set(int, int, long)
     */
    public void set(final Point point, final long value) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        a[point.rowIndex()][point.columnIndex()] = value;
    }

    /**
     * Returns the element directly above the specified cell, if present.
     * The specified cell must be within the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.valueAbove(1, 0).getAsLong();    // returns 1L
     * matrix.valueAbove(1, 1).getAsLong();    // returns 2L
     *
     * matrix.valueAbove(0, 0).isPresent();    // returns false (top row, no cell above)
     * matrix.valueAbove(2, 0);                // throws IndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return an {@link OptionalLong} containing the value at {@code (rowIndex - 1, columnIndex)},
     *         or an empty result if the specified cell is on the top edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public OptionalLong valueAbove(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == 0 ? OptionalLong.empty() : OptionalLong.of(a[rowIndex - 1][columnIndex]);
    }

    /**
     * Returns the element directly below the specified cell, if present.
     * The specified cell must be within the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.valueBelow(0, 0).getAsLong();    // returns 3L
     * matrix.valueBelow(0, 1).getAsLong();    // returns 4L
     *
     * matrix.valueBelow(1, 0).isPresent();    // returns false (bottom row, no cell below)
     * matrix.valueBelow(2, 0);                // throws IndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return an {@link OptionalLong} containing the value at {@code (rowIndex + 1, columnIndex)},
     *         or an empty result if the specified cell is on the bottom edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public OptionalLong valueBelow(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == rowCount - 1 ? OptionalLong.empty() : OptionalLong.of(a[rowIndex + 1][columnIndex]);
    }

    /**
     * Returns the element directly to the left of the specified cell, if present.
     * The specified cell must be within the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.valueLeft(0, 1).getAsLong();     // returns 1L
     * matrix.valueLeft(1, 1).getAsLong();     // returns 3L
     *
     * matrix.valueLeft(0, 0).isPresent();     // returns false (leftmost column, no cell to the left)
     * matrix.valueLeft(0, 2);                 // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return an {@link OptionalLong} containing the value at {@code (rowIndex, columnIndex - 1)},
     *         or an empty result if the specified cell is on the left edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public OptionalLong valueLeft(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == 0 ? OptionalLong.empty() : OptionalLong.of(a[rowIndex][columnIndex - 1]);
    }

    /**
     * Returns the element directly to the right of the specified cell, if present.
     * The specified cell must be within the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.valueRight(0, 0).getAsLong();    // returns 2L
     * matrix.valueRight(1, 0).getAsLong();    // returns 4L
     *
     * matrix.valueRight(0, 1).isPresent();    // returns false (rightmost column, no cell to the right)
     * matrix.valueRight(0, 2);                // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return an {@link OptionalLong} containing the value at {@code (rowIndex, columnIndex + 1)},
     *         or an empty result if the specified cell is on the right edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public OptionalLong valueRight(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == columnCount - 1 ? OptionalLong.empty() : OptionalLong.of(a[rowIndex][columnIndex + 1]);
    }

    /**
     * Returns the live array backing the specified row.
     * Changes to the array are visible through the matrix and vice versa. After
     * {@link #flipVerticallyInPlace()}, the array backs the row at the reflected index.
     * Use {@link #rowCopy(int)} for an independent array.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * matrix.rowView(0);                      // returns [1, 2, 3]
     * matrix.rowView(1);                      // returns [4, 5, 6]
     *
     * long[] firstRow = matrix.rowView(0);
     * firstRow[0] = 10L;
     * matrix.get(0, 0);                       // returns 10L (live view is shared)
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
    public long[] rowView(final int rowIndex) throws IndexOutOfBoundsException {
        checkRowIndex(rowIndex);

        return a[rowIndex];
    }

    /**
     * Returns a copy of the specified row in left-to-right order.
     * Replacing an entry in the returned array leaves the matrix unchanged.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * matrix.rowCopy(0);                      // returns [1, 2, 3]
     * matrix.rowCopy(1);                      // returns [4, 5, 6]
     *
     * long[] firstRow = matrix.rowCopy(0);
     * firstRow[0] = 10L;
     * matrix.get(0, 0);                       // returns 1L (copy is independent)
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
    public long[] rowCopy(final int rowIndex) throws IndexOutOfBoundsException {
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * matrix.columnCopy(0);                   // returns [1, 4]
     * matrix.columnCopy(2);                   // returns [3, 6]
     *
     * long[] firstColumn = matrix.columnCopy(0);
     * firstColumn[0] = 10L;
     * matrix.get(0, 0);                       // returns 1L (copy is independent)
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
    public long[] columnCopy(final int columnIndex) throws IndexOutOfBoundsException {
        checkColumnIndex(columnIndex);

        final long[] c = new long[rowCount];

        for (int i = 0; i < rowCount; i++) {
            c[i] = a[i][columnIndex];
        }

        return c;
    }

    /**
     * Copies the values of {@code row} into the specified row.
     * The existing backing array stays in place, so a previously obtained {@link #rowView(int)}
     * reflects the new values.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * matrix.setRow(0, new long[] {7L, 8L, 9L});
     * matrix.rowCopy(0);                      // returns [7, 8, 9]
     *
     * matrix.setRow(1, new long[] {0L, 0L, 0L});
     * matrix.get(1, 1);                       // returns 0L
     *
     * matrix.setRow(0, new long[] {1L, 2L});      // throws IllegalArgumentException (length != columnCount)
     * matrix.setRow(5, new long[] {1L, 2L, 3L});  // throws IndexOutOfBoundsException (rowIndex out of bounds)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param row the values to copy, in an array of length {@code columnCount}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @throws IllegalArgumentException if {@code row} is {@code null} or {@code row.length != columnCount}
     * @see #rowCopy(int)
     */
    public void setRow(final int rowIndex, final long[] row) throws IndexOutOfBoundsException, IllegalArgumentException {
        checkRowIndex(rowIndex);
        N.checkArgNotNull(row, cs.row);
        N.checkArgument(row.length == columnCount, MSG_ROW_LENGTH_MISMATCH, columnCount, row.length);

        final long[] targetRow = a[rowIndex];

        if (row == targetRow || columnCount == 0) {
            return;
        }

        System.arraycopy(row, 0, targetRow, 0, columnCount);
    }

    /**
     * Copies {@code column} into the specified column from top to bottom.
     * If {@code column} is a {@link #rowView(int)} of this matrix, the operation uses the
     * original values even when a write changes an entry that will be read later.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * matrix.setColumn(0, new long[] {7L, 8L});
     * matrix.columnCopy(0);                   // returns [7, 8]
     *
     * matrix.setColumn(2, new long[] {0L, 0L});
     * matrix.get(1, 2);                       // returns 0L
     *
     * matrix.setColumn(0, new long[] {1L, 2L, 3L}); // throws IllegalArgumentException (length != rowCount)
     * matrix.setColumn(5, new long[] {1L, 2L});     // throws IndexOutOfBoundsException (columnIndex out of bounds)
     * }</pre>
     *
     * @param columnIndex the column index (0-based)
     * @param column the values to copy, in an array of length {@code rowCount}
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @throws IllegalArgumentException if {@code column} is {@code null} or {@code column.length != rowCount}
     * @see #columnCopy(int)
     */
    public void setColumn(final int columnIndex, final long[] column) throws IndexOutOfBoundsException, IllegalArgumentException {
        checkColumnIndex(columnIndex);
        N.checkArgNotNull(column, cs.column);
        N.checkArgument(column.length == rowCount, MSG_COLUMN_LENGTH_MISMATCH, rowCount, column.length);

        if (rowCount == columnCount) {
            // Aliasing with a backing row a[r] is only possible when rowCount == columnCount.
            // Iteration i == r overwrites only column[columnIndex], which is only read at i == columnIndex,
            // so saving column[columnIndex] and restoring a[columnIndex][columnIndex] preserves original values in O(1).
            final long saved = column[columnIndex];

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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * matrix.updateRow(0, x -> x * 2);
     * matrix.rowCopy(0);                      // returns [2, 4, 6]
     *
     * matrix.updateRow(1, x -> 0);
     * matrix.rowCopy(1);                      // returns [0, 0, 0]
     *
     * matrix.updateRow(5, x -> x);                                                 // throws IndexOutOfBoundsException (rowIndex out of bounds)
     * matrix.updateRow(0, (Throwables.LongUnaryOperator<RuntimeException>) null);  // throws IllegalArgumentException (operator is null)
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param rowIndex the row index (0-based)
     * @param operator the function that maps each current value to its replacement
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the row
     */
    public <E extends Exception> void updateRow(final int rowIndex, final Throwables.LongUnaryOperator<E> operator)
            throws IndexOutOfBoundsException, IllegalArgumentException, E {
        checkRowIndex(rowIndex);
        N.checkArgNotNull(operator, cs.operator);

        final long[] row = a[rowIndex];

        for (int i = 0; i < columnCount; i++) {
            row[i] = operator.applyAsLong(row[i]);
        }
    }

    /**
     * Updates the specified column in place by applying {@code operator} to each element.
     * The operator runs sequentially from top to bottom. If an update fails, earlier
     * updates remain in effect.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}, {5L, 6L}});
     * matrix.updateColumn(0, x -> x + 10L);
     * matrix.columnCopy(0);                   // returns [11, 13, 15]
     *
     * matrix.updateColumn(1, x -> -x);
     * matrix.columnCopy(1);                   // returns [-2, -4, -6]
     *
     * matrix.updateColumn(5, x -> x);                                                 // throws IndexOutOfBoundsException (columnIndex out of bounds)
     * matrix.updateColumn(0, (Throwables.LongUnaryOperator<RuntimeException>) null);  // throws IllegalArgumentException (operator is null)
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param columnIndex the column index (0-based)
     * @param operator the function that maps each current value to its replacement
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the column
     */
    public <E extends Exception> void updateColumn(final int columnIndex, final Throwables.LongUnaryOperator<E> operator)
            throws IndexOutOfBoundsException, IllegalArgumentException, E {
        checkColumnIndex(columnIndex);
        N.checkArgNotNull(operator, cs.operator);

        for (int i = 0; i < rowCount; i++) {
            final long[] row = a[i];
            row[columnIndex] = operator.applyAsLong(row[columnIndex]);
        }
    }

    /**
     * Returns a copy of the main diagonal in top-to-bottom order.
     * The diagonal starts at the upper-left corner and follows {@code (i, i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}, {7L, 8L, 9L}});
     * matrix.mainDiagonalCopy();              // returns [1, 5, 9]
     *
     * LongMatrix small = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * small.mainDiagonalCopy();               // returns [1, 4]
     *
     * LongMatrix.empty().mainDiagonalCopy();   // returns []
     * LongMatrix rectangular = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * rectangular.mainDiagonalCopy();         // returns [1, 5]
     * }</pre>
     *
     * @return a new array of length {@code min(rowCount, columnCount)}, empty if either dimension is zero
     * @see #mainDiagonalStream()
     * @see #mainDiagonalPoints()
     */
    @Override
    public long[] mainDiagonalCopy() {
        final int diagonalLength = diagonalLength();
        final long[] res = new long[diagonalLength];

        for (int i = 0; i < diagonalLength; i++) {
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.setMainDiagonal(new long[] {9L, 8L});
     * matrix.mainDiagonalCopy();              // returns [9, 8]
     * matrix.get(1, 1);                       // returns 8L (diagonal element updated)
     *
     * matrix.setMainDiagonal(new long[] {1L}); // throws IllegalArgumentException (length != min(rowCount, columnCount))
     * LongMatrix rectangular = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * rectangular.setMainDiagonal(new long[] {7L, 8L}); // supported; updates (0,0) and (1,1)
     * }</pre>
     *
     * @param mainDiagonal the values to copy, in an array of length {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
     * @see #mainDiagonalCopy()
     */
    @Override
    public void setMainDiagonal(final long[] mainDiagonal) throws IllegalArgumentException {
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.updateMainDiagonal(x -> x * x);
     * matrix.mainDiagonalCopy();              // returns [1, 16]
     * matrix.get(0, 1);                       // returns 2L (off-diagonal unchanged)
     *
     * matrix.updateMainDiagonal((Throwables.LongUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (operator is null)
     * LongMatrix rectangular = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * rectangular.updateMainDiagonal(x -> x + 1); // supported; updates two cells
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param operator the function that maps each current value to its replacement
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the main diagonal
     * @see #mainDiagonalCopy()
     */
    public <E extends Exception> void updateMainDiagonal(final Throwables.LongUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        final int diagonalLength = diagonalLength();

        for (int i = 0; i < diagonalLength; i++) {
            final long[] row = a[i];
            row[i] = operator.applyAsLong(row[i]);
        }
    }

    /**
     * Returns a copy of the anti-diagonal in top-to-bottom order.
     * The diagonal starts at the upper-right corner and follows {@code (i, columnCount - 1 - i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}, {7L, 8L, 9L}});
     * matrix.antiDiagonalCopy();              // returns [3, 5, 7]
     *
     * LongMatrix small = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * small.antiDiagonalCopy();               // returns [2, 3]
     *
     * LongMatrix.empty().antiDiagonalCopy();   // returns []
     * LongMatrix rectangular = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * rectangular.antiDiagonalCopy();         // returns [3, 5]
     * }</pre>
     *
     * @return a new array of length {@code min(rowCount, columnCount)}, empty if either dimension is zero
     * @see #antiDiagonalStream()
     * @see #antiDiagonalPoints()
     */
    @Override
    public long[] antiDiagonalCopy() {
        final int diagonalLength = diagonalLength();
        final long[] res = new long[diagonalLength];

        for (int i = 0; i < diagonalLength; i++) {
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.setAntiDiagonal(new long[] {9L, 8L});
     * matrix.antiDiagonalCopy();              // returns [9, 8]
     * matrix.get(0, 1);                       // returns 9L (anti-diagonal cell)
     *
     * matrix.setAntiDiagonal(new long[] {1L}); // throws IllegalArgumentException (length != min(rowCount, columnCount))
     * LongMatrix rectangular = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * rectangular.setAntiDiagonal(new long[] {7L, 8L}); // supported; updates (0,2) and (1,1)
     * }</pre>
     *
     * @param antiDiagonal the values to copy, in an array of length {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
     * @see #antiDiagonalCopy()
     */
    @Override
    public void setAntiDiagonal(final long[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);
        final int diagonalLength = diagonalLength();
        N.checkArgument(antiDiagonal.length == diagonalLength, MSG_DIAGONAL_LENGTH_MISMATCH, diagonalLength, antiDiagonal.length);

        if (columnCount == diagonalLength) {
            // Aliasing with a written backing row a[r] (r < diagonalLength) is only possible when
            // columnCount == diagonalLength. Writing a[r][j] (j = diagonalLength - 1 - r) mutates only
            // antiDiagonal[j], so reading each symmetric pair (i, j) before writing preserves original values in O(1).
            for (int i = 0, j = diagonalLength - 1; i < j; i++, j--) {
                final long vi = antiDiagonal[i];
                final long vj = antiDiagonal[j];
                a[i][j] = vi;
                a[j][i] = vj;
            }

            if ((diagonalLength & 1) != 0) {
                final int mid = diagonalLength >>> 1;
                a[mid][mid] = antiDiagonal[mid];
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.updateAntiDiagonal(x -> -x);
     * matrix.antiDiagonalCopy();              // returns [-2, -3]
     * matrix.get(0, 0);                       // returns 1L (off anti-diagonal unchanged)
     *
     * matrix.updateAntiDiagonal((Throwables.LongUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (operator is null)
     * LongMatrix rectangular = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * rectangular.updateAntiDiagonal(x -> -x); // supported; updates two cells
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param operator the function that maps each current value to its replacement
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the anti-diagonal
     * @see #antiDiagonalCopy()
     */
    public <E extends Exception> void updateAntiDiagonal(final Throwables.LongUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        final int diagonalLength = diagonalLength();

        for (int i = 0; i < diagonalLength; i++) {
            final long[] row = a[i];
            final int col = columnCount - i - 1;
            row[col] = operator.applyAsLong(row[col]);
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.updateAll(x -> x * 2);
     * matrix.get(0, 0);                       // returns 2L
     * matrix.get(1, 1);                       // returns 8L
     *
     * matrix.updateAll(x -> 0);
     * matrix.get(0, 1);                       // returns 0L
     *
     * LongMatrix.empty().updateAll(x -> x);                                    // no-op on empty matrix (no elements)
     * matrix.updateAll((Throwables.LongUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param operator the function that supplies the replacement for each cell
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while computing a replacement
     * @see #map(Throwables.LongUnaryOperator)
     */
    public <E extends Exception> void updateAll(final Throwables.LongUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = operator.applyAsLong(row[j]);
                    }
                }
            });
        } else {
            for (final long[] row : a) {
                for (int j = 0; j < columnCount; j++) {
                    row[j] = operator.applyAsLong(row[j]);
                }
            }
        }
    }

    /**
     * Updates every cell in place by applying {@code mapper} to the zero-based row and column indexes.
     * The returned {@code Long} is unboxed before it is stored.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code mapper} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If an update fails, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.
     * Completed updates remain in effect.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{0L, 0L, 0L}, {0L, 0L, 0L}});
     * matrix.updateAll((i, j) -> (long) (i + j));
     * matrix.get(0, 2);                       // returns 2L
     * matrix.get(1, 2);                       // returns 3L
     *
     * matrix.updateAll((i, j) -> i * 10L + j);
     * matrix.get(1, 1);                       // returns 11L
     *
     * LongMatrix.empty().updateAll((i, j) -> (long) i);                          // no-op on empty matrix
     * matrix.updateAll((Throwables.IntBiFunction<Long, RuntimeException>) null); // throws IllegalArgumentException
     * matrix.updateAll((i, j) -> (Long) null);                                   // throws NullPointerException (null auto-unboxing)
     * }</pre>
     *
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function that supplies the replacement for each cell
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while computing a replacement
     * @throws NullPointerException if {@code mapper} returns {@code null}
     */
    public <E extends Exception> void updateAll(final Throwables.IntBiFunction<? extends Long, E> mapper)
            throws IllegalArgumentException, E, NullPointerException {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = mapper.apply(i, j);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final long[] row = a[i];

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
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code predicate} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If the predicate throws, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.
     * Completed updates remain in effect.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{-1L, 2L, -3L}, {4L, -5L, 6L}});
     * matrix.replaceIf(x -> x < 0, 0L);
     * matrix.get(0, 0);                       // returns 0L (-1 replaced)
     * matrix.get(1, 0);                       // returns 4L (unchanged)
     *
     * matrix.replaceIf(x -> x == 0, 99L);
     * matrix.get(0, 2);                       // returns 99L (was 0)
     *
     * LongMatrix.empty().replaceIf(x -> true, 1L);                             // no-op on empty matrix
     * matrix.replaceIf((Throwables.LongPredicate<RuntimeException>) null, 0L); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception the predicate may throw
     * @param predicate the test that selects cells to replace
     * @param newValue the replacement value
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a cell
     */
    public <E extends Exception> void replaceIf(final Throwables.LongPredicate<E> predicate, final long newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        if (predicate.test(row[j])) {
                            row[j] = newValue;
                        }
                    }
                }
            });
        } else {
            for (final long[] row : a) {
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}, {7L, 8L, 9L}});
     * matrix.replaceIf((i, j) -> i == j, 0L);
     * matrix.get(0, 0);                       // returns 0L (diagonal)
     * matrix.get(0, 1);                       // returns 2L (unchanged)
     *
     * matrix.replaceIf((i, j) -> i == 0 || j == 0, -1L);
     * matrix.get(0, 1);                       // returns -1L (first row)
     * matrix.get(2, 0);                       // returns -1L (first column)
     *
     * LongMatrix.empty().replaceIf((i, j) -> true, 1L);                         // no-op on empty matrix
     * matrix.replaceIf((Throwables.IntBiPredicate<RuntimeException>) null, 0L); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception the predicate may throw
     * @param predicate the test that selects cells to replace
     * @param newValue the replacement value
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a cell
     */
    public <E extends Exception> void replaceIf(final Throwables.IntBiPredicate<E> predicate, final long newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        if (predicate.test(i, j)) {
                            row[j] = newValue;
                        }
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final long[] row = a[i];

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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * LongMatrix squared = matrix.map(x -> x * x);
     * squared.get(1, 1);                      // returns 16L
     * matrix.get(1, 1);                       // returns 4L (original unchanged)
     *
     * LongMatrix negated = matrix.map(x -> -x);
     * negated.get(0, 0);                      // returns -1L
     *
     * LongMatrix.empty().map(x -> x).isEmpty();                          // returns true
     * matrix.map((Throwables.LongUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function to apply to each cell value
     * @return a matrix of the mapped values with the same shape as this matrix,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping a cell
     * @see #updateAll(Throwables.LongUnaryOperator)
     */
    public <E extends Exception> LongMatrix map(final Throwables.LongUnaryOperator<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final long[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final long[][] result = new long[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] row = rows[i];
                    final long first = mapper.applyAsLong(row[fromCol]);
                    final long[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, long[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsLong(row[j]);
                    }
                }
            });
            return wrapResult(result, cols);
        }

        // A callback may fail at the first cell. Allocate the table and each row only after its first value succeeds.
        long[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final long[] row = rows[i];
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{123L, 256L}, {300L, 401L}});
     * IntMatrix intMatrix = matrix.mapToInt(x -> (int) (x % 100));
     * intMatrix.get(0, 0);                    // returns 23
     * intMatrix.get(1, 0);                    // returns 0 ((int)(300 % 100))
     *
     * LongMatrix big = LongMatrix.wrap(new long[][] {{Long.MAX_VALUE}});
     * big.mapToInt(x -> (int) x).get(0, 0);   // returns -1 (narrowing keeps low 32 bits)
     *
     * LongMatrix.empty().mapToInt(x -> (int) x).isEmpty();                    // returns true
     * matrix.mapToInt((Throwables.LongToIntFunction<RuntimeException>) null); // throws IllegalArgumentException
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
    public <E extends Exception> IntMatrix mapToInt(final Throwables.LongToIntFunction<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return IntMatrix.newBlankResult(rowCount, columnCount);
        }

        final long[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final int[][] result = new int[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] row = rows[i];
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
            final long[] row = rows[i];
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{4L, 9L}, {16L, 25L}});
     * DoubleMatrix doubleMatrix = matrix.mapToDouble(x -> Math.sqrt(x));
     * doubleMatrix.get(0, 0);                 // returns 2.0
     * doubleMatrix.get(1, 1);                 // returns 5.0
     *
     * matrix.mapToDouble(x -> x / 2.0).get(0, 0); // returns 2.0
     *
     * LongMatrix.empty().mapToDouble(x -> (double) x).isEmpty();                    // returns true
     * matrix.mapToDouble((Throwables.LongToDoubleFunction<RuntimeException>) null); // throws IllegalArgumentException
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
    public <E extends Exception> DoubleMatrix mapToDouble(final Throwables.LongToDoubleFunction<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return DoubleMatrix.newBlankResult(rowCount, columnCount);
        }

        final long[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final double[][] result = new double[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] row = rows[i];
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
            final long[] row = rows[i];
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * Matrix<String> stringMatrix = matrix.mapToObj(x -> String.valueOf(x), String.class);
     * stringMatrix.get(0, 1);                 // returns "2"
     * stringMatrix.get(1, 0);                 // returns "3"
     *
     * Matrix<String> labeled = matrix.mapToObj(x -> "v" + x, String.class);
     * labeled.get(0, 0);                      // returns "v1"
     *
     * LongMatrix.empty().mapToObj(x -> "" + x, String.class).isEmpty();                        // returns true
     * matrix.mapToObj((Throwables.LongFunction<String, RuntimeException>) null, String.class); // throws IllegalArgumentException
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
    public <R, E extends Exception> Matrix<R> mapToObj(final Throwables.LongFunction<? extends R, E> mapper, final Class<R> targetElementType)
            throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(mapper, cs.mapper);
        N.checkArgNotNull(targetElementType, cs.targetElementType);

        final Class<R> resultElementType = Matrices.normalizeElementType(targetElementType);

        if (isEmpty()) {
            return Matrix.newBlankResult(resultElementType, rowCount, columnCount);
        }

        final long[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final R[][] result = ResultRows.newTable(resultElementType, rowCount);
            // Object[] reference slots are 4 bytes under Compressed OOPs; sizing bands for 4-byte elements prevents false sharing.
            Matrices.forEachCallbackBlock(rowCount, cols, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] row = rows[i];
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
            final long[] row = rows[i];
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.fill(5L);
     * matrix.get(0, 0);                       // returns 5L
     * matrix.get(1, 1);                       // returns 5L
     *
     * matrix.fill(0L);
     * matrix.get(0, 1);                       // returns 0L
     *
     * matrix.fill(Long.MIN_VALUE);
     * matrix.get(0, 0);                      // returns -9223372036854775808L (boundary value)
     * LongMatrix.empty().fill(7L);           // no-op on empty matrix
     * }</pre>
     *
     * @param value the value to store
     */
    public void fill(final long value) {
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{0L, 0L, 0L}, {0L, 0L, 0L}});
     * matrix.copyFrom(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.get(0, 0);                       // returns 1L
     * matrix.get(0, 2);                       // returns 0L (source row is narrower, so this column is not overwritten)
     * // matrix is [[1, 2, 0], [3, 4, 0]]
     *
     * LongMatrix big = LongMatrix.wrap(new long[][] {{0L, 0L}, {0L, 0L}});
     * big.copyFrom(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}, {7L, 8L, 9L}});
     * big.get(1, 1);                          // returns 5L (only overlapping region copied)
     *
     * matrix.copyFrom((long[][]) null);          // throws IllegalArgumentException (source is null)
     * }</pre>
     *
     * @param source the array of rows to copy
     * @throws IllegalArgumentException if {@code source} is {@code null}
     * @see #copyFrom(int, int, long[][])
     */
    public void copyFrom(final long[][] source) throws IllegalArgumentException {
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{0L, 0L, 0L}, {0L, 0L, 0L}, {0L, 0L, 0L}});
     * matrix.copyFrom(1, 1, new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.get(1, 1);                       // returns 1L
     * matrix.get(2, 2);                       // returns 4L
     * matrix.get(0, 0);                       // returns 0L (outside the copied region)
     * // matrix is [[0, 0, 0], [0, 1, 2], [0, 3, 4]]
     *
     * matrix.copyFrom(0, 0, (long[][]) null);                // throws IllegalArgumentException (source is null)
     * matrix.copyFrom(-1, 0, new long[][] {{1L}});           // throws IndexOutOfBoundsException (destRowIndex < 0)
     * matrix.copyFrom(0, 5, new long[][] {{1L}});            // throws IndexOutOfBoundsException (destColumnIndex > columnCount)
     * }</pre>
     *
     * @param destRowIndex the starting row index in {@code [0, rowCount]}
     * @param destColumnIndex the starting column index in {@code [0, columnCount]}
     * @param source the array of rows to copy
     * @throws IndexOutOfBoundsException if {@code destRowIndex} is outside {@code [0, rowCount]}
     *         or {@code destColumnIndex} is outside {@code [0, columnCount]}
     * @throws IllegalArgumentException if {@code source} is {@code null}
     * @see #copyFrom(long[][])
     */
    public void copyFrom(final int destRowIndex, final int destColumnIndex, final long[][] source) throws IndexOutOfBoundsException, IllegalArgumentException {
        copyRowsFrom(destRowIndex, destColumnIndex, source);
    }

    @Override
    void copyRowsForward(final long[][] source, final int destRowIndex, final int destColumnIndex, final int rows, final int columns) {
        for (int i = 0; i < rows; i++) {
            final long[] row = source[i];
            if (row == null || row.length == 0) {
                continue;
            }

            final long[] destination = a[destRowIndex + i];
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
     * LongMatrix original = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * LongMatrix copy = original.copy();
     * copy.get(0, 0);                         // returns 1L
     * copy.equals(original);                  // returns true
     *
     * copy.set(0, 0, 99L);
     * original.get(0, 0);                     // returns 1L (original unchanged)
     * copy.get(0, 0);                         // returns 99L (copy modified)
     *
     * LongMatrix.empty().copy().isEmpty();    // returns true
     * }</pre>
     *
     * @return a matrix with the same shape and values as this matrix
     * @see #copyRows(int, int)
     * @see #copyColumns(int, int)
     * @see #copyRegion(int, int, int, int)
     */
    @Override
    public LongMatrix copy() {
        return copyRows(0, rowCount);
    }

    /**
     * Returns a copy of the rows in {@code [fromRowIndex, toRowIndex)}.
     * The result has independent rows and retains the column count even when the range is empty.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}, {5L, 6L}});
     * LongMatrix subset = matrix.copyRows(1, 3);
     * subset.rowCount();                      // returns 2
     * subset.get(0, 0);                       // returns 3L -> {{3, 4}, {5, 6}}
     *
     * matrix.copyRows(1, 1).rowCount();          // returns 0 (empty range)
     *
     * matrix.copyRows(-1, 2);                     // throws IndexOutOfBoundsException (fromRowIndex < 0)
     * matrix.copyRows(0, 5);                      // throws IndexOutOfBoundsException (toRowIndex > rowCount)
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
    public LongMatrix copyRows(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        final int newRowCount = toRowIndex - fromRowIndex;

        if (newRowCount == 0 || columnCount == 0) {
            return newBlankResult(newRowCount, columnCount);
        }

        final long[][] c = new long[newRowCount][];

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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}, {7L, 8L, 9L}});
     * LongMatrix submatrix = matrix.copyRegion(0, 2, 1, 3);
     * submatrix.get(0, 0);                    // returns 2L
     * submatrix.get(1, 1);                    // returns 6L -> {{2, 3}, {5, 6}}
     *
     * matrix.copyRegion(0, 1, 0, 1).get(0, 0);     // returns 1L (single-cell submatrix)
     *
     * matrix.copyRegion(0, 2, 1, 5);               // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * matrix.copyRegion(-1, 2, 0, 2);              // throws IndexOutOfBoundsException (fromRowIndex < 0)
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
    public LongMatrix copyRegion(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex)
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

        final long[][] c = new long[newRowCount][];

        if (newColumnCount == 1) {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                c[i - fromRowIndex] = new long[] { a[i][fromColumnIndex] };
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
     * and excess columns from the right. New cells are filled with {@code 0L}.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p>Use {@link #pad(int, int, int, int)} to add a border without discarding any cells.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}, {7L, 8L, 9L}});
     *
     * // Grow: both dimensions larger — new cells filled with 0L
     * LongMatrix grown = matrix.resize(4, 4);
     * grown.get(3, 3);                        // returns 0L (new cell)
     * grown.get(0, 0);                        // returns 1L (preserved)
     *
     * // Truncate: both dimensions smaller — bottom rows and right columns discarded
     * LongMatrix truncated = matrix.resize(2, 2);
     * truncated.columnCount();                // returns 2
     * truncated.get(1, 1);                    // returns 5L
     *
     * // Mixed: grow rows, truncate columns
     * LongMatrix mixed = matrix.resize(4, 2);
     * mixed.get(3, 0);                        // returns 0L (new row)
     * matrix.resize(-1, 2);                   // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the non-negative number of rows in the result
     * @param newColumnCount the non-negative number of columns in the result
     * @return a matrix of shape {@code newRowCount x newColumnCount} with independent rows
     * @throws IllegalArgumentException if either dimension is negative
     * @see #resize(int, int, long)
     * @see #pad(int, int, int, int)
     * @see #reshape(int, int)
     */
    @Override
    public LongMatrix resize(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        return resize(newRowCount, newColumnCount, 0);
    }

    /**
     * Returns a matrix of the requested shape, keeping overlapping cells at their original coordinates.
     * Rows and columns can grow or shrink independently. Excess rows are removed from the bottom
     * and excess columns from the right. New cells are filled with {@code defaultValue}.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p>Use {@link #pad(int, int, int, int, long)} to add a border without discarding any cells.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}, {7L, 8L, 9L}});
     *
     * // Grow: fill new cells with 9L
     * LongMatrix grown = matrix.resize(4, 4, 9L);
     * grown.get(3, 3);                        // returns 9L (new cell uses defaultValue)
     * grown.get(0, 0);                        // returns 1L (preserved)
     *
     * // Truncate: defaultValue is ignored when shrinking
     * LongMatrix truncated = matrix.resize(2, 2, 9L);
     * truncated.get(1, 1);                    // returns 5L (no new cells, default unused)
     *
     * matrix.resize(0, 0, 9L).isEmpty();     // returns true
     * matrix.resize(2, -1, 9L);              // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the non-negative number of rows in the result
     * @param newColumnCount the non-negative number of columns in the result
     * @param defaultValue the value for new cells
     * @return a matrix of shape {@code newRowCount x newColumnCount} with independent rows
     * @throws IllegalArgumentException if either dimension is negative
     * @see #resize(int, int)
     * @see #pad(int, int, int, int, long)
     */
    public LongMatrix resize(final int newRowCount, final int newColumnCount, final long defaultValue) throws IllegalArgumentException {
        checkNewShape(newRowCount, newColumnCount);

        if (newRowCount <= rowCount && newColumnCount <= columnCount) {
            return copyRegion(0, newRowCount, 0, newColumnCount);
        }

        return copyWithPadding(newRowCount, newColumnCount, 0, 0, defaultValue);
    }

    /**
     * Returns a copy of this matrix with padding on the four edges.
     * The original cell at {@code (i, j)} appears at {@code (padTop + i, padLeft + j)}.
     * All original cells are preserved. New cells are filled with {@code 0L}.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p>Use {@link #resize(int, int)} to specify the dimensions of the result directly.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     *
     * // Uniform 1-cell border of 0L
     * LongMatrix bordered = matrix.pad(1, 1, 1, 1);
     * bordered.rowCount();                    // returns 4
     * bordered.get(0, 0);                     // returns 0L (border cell)
     * bordered.get(1, 1);                     // returns 1L (original top-left)
     *
     * // Asymmetric: 2 columns on the left only, no row padding
     * LongMatrix shifted = matrix.pad(0, 0, 2, 0);
     * shifted.get(0, 2);                      // returns 1L (original shifted right)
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
     * @see #pad(int, int, int, int, long)
     * @see #resize(int, int)
     */
    @Override
    public LongMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight) throws IllegalArgumentException {
        return pad(padTop, padBottom, padLeft, padRight, 0);
    }

    /**
     * Returns a copy of this matrix with padding on the four edges.
     * The original cell at {@code (i, j)} appears at {@code (padTop + i, padLeft + j)}.
     * All original cells are preserved. New cells are filled with {@code defaultValue}.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p>Use {@link #resize(int, int, long)} to specify the dimensions of the result directly.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     *
     * // Uniform 1-cell border filled with 9L
     * LongMatrix bordered = matrix.pad(1, 1, 1, 1, 9L);
     * bordered.get(0, 0);                     // returns 9L (border cell)
     * bordered.get(1, 1);                     // returns 1L (original top-left)
     * bordered.get(2, 2);                     // returns 4L (original bottom-right)
     *
     * // Asymmetric: 2 columns on the left only, no row padding
     * LongMatrix shifted = matrix.pad(0, 0, 2, 0, 7L);
     * shifted.get(0, 0);                      // returns 7L (left padding)
     * shifted.get(0, 2);                      // returns 1L (original shifted right)
     *
     * matrix.pad(-1, 0, 0, 0, 9L);        // throws IllegalArgumentException (negative padding)
     * }</pre>
     *
     * @param padTop the non-negative number of rows to add above the matrix
     * @param padBottom the non-negative number of rows to add below the matrix
     * @param padLeft the non-negative number of columns to add on the left
     * @param padRight the non-negative number of columns to add on the right
     * @param defaultValue the value for new cells
     * @return a matrix of shape {@code (padTop + rowCount + padBottom) x (padLeft + columnCount + padRight)}
     *         with independent rows
     * @throws IllegalArgumentException if any padding width is negative or a resulting dimension exceeds
     *         {@code Integer.MAX_VALUE}
     * @see #pad(int, int, int, int)
     * @see #resize(int, int, long)
     */
    public LongMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight, final long defaultValue)
            throws IllegalArgumentException {
        checkPadding(padTop, padBottom, padLeft, padRight);

        if (padTop == 0 && padBottom == 0 && padLeft == 0 && padRight == 0) {
            return copy();
        }

        return copyWithPadding(padTop + rowCount + padBottom, padLeft + columnCount + padRight, padTop, padLeft, defaultValue);
    }

    /** Copies the retained rectangle and fills only the cells outside it. Both resize and pad validate the dimensions first. */
    private LongMatrix copyWithPadding(final int newRowCount, final int newColumnCount, final int padTop, final int padLeft, final long defaultValue) {
        if (newRowCount == 0 || newColumnCount == 0) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        final boolean fill = defaultValue != 0L;
        final long[][] result = new long[newRowCount][];
        final int retainedRows = columnCount == 0 ? 0 : Math.min(rowCount, newRowCount - padTop);
        final int retainedColumns = Math.min(columnCount, newColumnCount - padLeft);
        final int rightStart = padLeft + retainedColumns;
        final boolean fillLeft = fill && padLeft > 0;
        final boolean fillRight = fill && rightStart < newColumnCount;

        for (int i = 0; i < retainedRows; i++) {
            final long[] row = new long[newColumnCount];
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
            final long[] row = new long[newColumnCount];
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * matrix.flipHorizontallyInPlace();
     * matrix.rowCopy(0);                      // returns [3, 2, 1]
     * matrix.get(1, 0);                       // returns 6L
     *
     * LongMatrix single = LongMatrix.wrap(new long[][] {{1L}});
     * single.flipHorizontallyInPlace();
     * single.get(0, 0);                             // returns 1L (single column unchanged)
     * LongMatrix.empty().flipHorizontallyInPlace(); // no-op on empty matrix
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

        for (final long[] row : a) {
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * LongMatrix flipped = matrix.flipHorizontally();
     * flipped.rowCopy(0);                     // returns [3, 2, 1]
     * matrix.get(0, 0);                       // returns 1L (original unchanged)
     *
     * LongMatrix single = LongMatrix.wrap(new long[][] {{5L}});
     * single.flipHorizontally().get(0, 0);             // returns 5L (single column unchanged)
     * LongMatrix.empty().flipHorizontally().isEmpty(); // returns true
     * }</pre>
     *
     * @return a matrix of shape {@code rowCount x columnCount} with independent rows
     * @see #flipHorizontallyInPlace()
     * @see #flipVertically()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public LongMatrix flipHorizontally() {
        return reverseColumns(false);
    }

    /**
     * Returns a copy of this matrix with the rows in reverse order.
     * The element at {@code (i, j)} appears at {@code (rowCount - 1 - i, j)} in the result.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * LongMatrix flipped = matrix.flipVertically();
     * flipped.rowCopy(0);                     // returns [4, 5, 6]
     * matrix.rowCopy(0);                      // returns [1, 2, 3] (original unchanged)
     *
     * LongMatrix single = LongMatrix.wrap(new long[][] {{1L, 2L}});
     * single.flipVertically().rowCopy(0);            // returns [1, 2] (single row unchanged)
     * LongMatrix.empty().flipVertically().isEmpty(); // returns true
     * }</pre>
     *
     * @return a matrix of shape {@code rowCount x columnCount} with independent rows
     * @see #flipVerticallyInPlace()
     * @see #flipHorizontally()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public LongMatrix flipVertically() {
        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final long[][] c = new long[rowCount][];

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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}, {7L, 8L, 9L}});
     * LongMatrix rotated = matrix.rotate90();
     * rotated.rowCopy(0);                     // returns [7, 4, 1]
     * rotated.get(2, 2);                      // returns 3L
     *
     * LongMatrix wide = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}});  // 1x3
     * LongMatrix tall = wide.rotate90();
     * tall.rowCount();                         // returns 3 (dimensions swapped to 3x1)
     * tall.get(0, 0);                          // returns 1L
     * LongMatrix.empty().rotate90().isEmpty(); // returns true
     * }</pre>
     *
     * @return a matrix of shape {@code columnCount x rowCount} with independent rows
     * @see #rotate180()
     * @see #rotate270()
     * @see #transpose()
     */
    @Override
    public LongMatrix rotate90() {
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}, {7L, 8L, 9L}});
     * LongMatrix rotated = matrix.rotate180();
     * rotated.rowCopy(0);                     // returns [9, 8, 7]
     * rotated.get(2, 2);                      // returns 1L
     *
     * LongMatrix rect = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * rect.rotate180().rowCopy(0);              // returns [4, 3] (same dimensions)
     * LongMatrix.empty().rotate180().isEmpty(); // returns true
     * }</pre>
     *
     * @return a matrix of shape {@code rowCount x columnCount} with independent rows
     * @see #rotate90()
     * @see #rotate270()
     */
    @Override
    public LongMatrix rotate180() {
        return reverseColumns(true);
    }

    /** A half turn reverses both axes, so only the source row differs from a horizontal flip. */
    private LongMatrix reverseColumns(final boolean reverseRowOrder) {
        if (columnCount < 2) {
            return reverseRowOrder ? flipVertically() : copy();
        }

        final long[][] result = new long[rowCount][];
        final int lastColumn = columnCount - 1;

        for (int i = 0; i < rowCount; i++) {
            final long[] srcRow = a[reverseRowOrder ? rowCount - i - 1 : i];
            final long[] dstRow = new long[columnCount];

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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}, {7L, 8L, 9L}});
     * LongMatrix rotated = matrix.rotate270();
     * rotated.rowCopy(0);                     // returns [3, 6, 9]
     * rotated.get(2, 2);                      // returns 7L
     *
     * LongMatrix wide = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}});  // 1x3
     * LongMatrix tall = wide.rotate270();
     * tall.rowCount();                          // returns 3 (dimensions swapped to 3x1)
     * tall.get(0, 0);                           // returns 3L
     * LongMatrix.empty().rotate270().isEmpty(); // returns true
     * }</pre>
     *
     * @return a matrix of shape {@code columnCount x rowCount} with independent rows
     * @see #rotate90()
     * @see #rotate180()
     * @see #transpose()
     */
    @Override
    public LongMatrix rotate270() {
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * LongMatrix transposed = matrix.transpose();
     * transposed.rowCount();                  // returns 3 (2x3 becomes 3x2)
     * transposed.get(0, 1);                   // returns 4L (was at (1,0))
     * transposed.rowCopy(2);                  // returns [3, 6]
     *
     * matrix.transpose().transpose().equals(matrix); // returns true (involution)
     * LongMatrix.empty().transpose().isEmpty();      // returns true
     * }</pre>
     *
     * @return a matrix of shape {@code columnCount x rowCount} with independent rows
     * @see #rotate90()
     * @see #rotate270()
     */
    @Override
    public LongMatrix transpose() {
        return transposeCopy(TransposeOrder.PLAIN);
    }

    /**
     * Copies columns into rows. A clockwise turn reverses the source rows, and a
     * counterclockwise turn reverses the destination rows.
     */
    private LongMatrix transposeCopy(final TransposeOrder order) {
        if (isEmpty()) {
            return newBlankResult(columnCount, rowCount);
        }

        final boolean reverseColumns = order == TransposeOrder.COUNTERCLOCKWISE;
        if (rowCount == 1) {
            // Initialize each one-cell row while allocating it, avoiding a second pass over the output.
            final long[] row = a[0];
            final long[][] vector = new long[columnCount][];
            for (int i = 0; i < columnCount; i++) {
                vector[i] = new long[] { row[reverseColumns ? columnCount - 1 - i : i] };
            }
            return wrapResult(vector, 1);
        }

        final long[][] result = newRows(columnCount, rowCount);
        final boolean reverseRows = order == TransposeOrder.CLOCKWISE;
        final boolean tiled = shouldTileTranspose(rowCount, columnCount);
        if (!tiled && rowCount <= columnCount) {
            // Read each source row once and keep the longer axis inside the loop.
            for (int j = 0; j < rowCount; j++) {
                final long[] srcRow = a[reverseRows ? rowCount - 1 - j : j];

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

    /** Writes contiguous destination slices, choosing the source direction once per tile. */
    private static void transposeTile(final long[][] src, final long[][] dst, final int row, final int rowEnd, final int col, final int colEnd,
            final boolean reverseRows, final boolean reverseColumns) {
        if (reverseRows) {
            final int lastRow = src.length - 1;

            for (int i = col; i < colEnd; i++) {
                final long[] dstRow = dst[i];

                for (int j = row; j < rowEnd; j++) {
                    dstRow[j] = src[lastRow - j][i];
                }
            }
        } else {
            final int lastColumn = dst.length - 1;

            for (int i = col; i < colEnd; i++) {
                final long[] dstRow = dst[reverseColumns ? lastColumn - i : i];

                for (int j = row; j < rowEnd; j++) {
                    dstRow[j] = src[j][i];
                }
            }
        }
    }

    /**
     * Returns a matrix with the requested shape, preserving all elements in row-major order.
     * The requested shape must satisfy {@code (long) newRowCount * newColumnCount >= elementCount()}.
     * Trailing cells are filled with {@code 0L}.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * LongMatrix reshaped = matrix.reshapeAndPad(3, 2);
     * reshaped.rowCopy(0);                    // returns [1, 2] -> [[1, 2], [3, 4], [5, 6]]
     * reshaped.get(2, 1);                     // returns 6L
     *
     * LongMatrix extended = matrix.reshapeAndPad(2, 4);
     * extended.get(1, 2);                     // returns 0L (extra trailing cell) -> [[1,2,3,4],[5,6,0,0]]
     *
     * matrix.reshapeAndPad(0, 0);                   // throws IllegalArgumentException (too small for 6 elements)
     * matrix.reshapeAndPad(-1, 6);                  // throws IllegalArgumentException (negative dimension)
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
    public LongMatrix reshapeAndPad(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        checkReshapeAndPadShape(newRowCount, newColumnCount);

        if (newRowCount == rowCount && newColumnCount == columnCount) {
            return copy();
        }

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        if (newColumnCount == columnCount) {
            final long[][] c = new long[newRowCount][];

            for (int i = 0; i < rowCount; i++) {
                c[i] = a[i].clone();
            }

            for (int i = rowCount; i < newRowCount; i++) {
                c[i] = new long[newColumnCount];
            }

            return wrapResult(c, newColumnCount);
        }

        if (newColumnCount == 1) {
            // Build each single-cell row directly. The shape check guarantees that
            // every source cell fits and that the destination index fits in an int.
            final long[][] c = new long[newRowCount][];
            int dest = 0;

            for (final long[] row : a) {
                for (final long value : row) {
                    c[dest++] = new long[] { value };
                }
            }

            while (dest < newRowCount) {
                c[dest++] = new long[1];
            }

            return wrapResult(c, 1);
        }

        final long[][] c = new long[newRowCount][];
        final int dataRows = (int) Math.ceilDiv(elementCount, newColumnCount);

        if (columnCount == 1) {
            // A scalar load avoids one arraycopy per source cell.
            int src = 0;

            for (int i = 0; i < dataRows; i++) {
                final long[] dstRow = new long[newColumnCount];
                final int limit = Math.min(newColumnCount, rowCount - src);

                for (int j = 0; j < limit; j++) {
                    dstRow[j] = a[src++][0];
                }

                c[i] = dstRow;
            }
        } else if (rowCount == 1) {
            final long[] srcRow = a[0];

            for (int i = 0; i < dataRows; i++) {
                final int offset = i * newColumnCount;
                final long[] dstRow = new long[newColumnCount];
                System.arraycopy(srcRow, offset, dstRow, 0, Math.min(newColumnCount, columnCount - offset));
                c[i] = dstRow;
            }
        } else {
            // Copy contiguous runs and finish each destination row while it is still hot.
            int srcRow = 0;
            int srcColumn = 0;

            for (int i = 0; i < dataRows; i++) {
                final long[] dstRow = new long[newColumnCount];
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
            c[i] = new long[newColumnCount];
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}});
     * LongMatrix repeated = matrix.repeatElements(2, 3);
     * repeated.rowCount();                    // returns 2
     * repeated.rowCopy(0);                    // returns [1, 1, 1, 2, 2, 2]
     *
     * matrix.repeatElements(1, 2).rowCopy(0); // returns [1, 1, 2, 2]
     *
     * matrix.repeatElements(0, 3);           // throws IllegalArgumentException (not positive)
     * matrix.repeatElements(2, -1);          // throws IllegalArgumentException (not positive)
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
    public LongMatrix repeatElements(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
        checkRepeatShape(rowRepeats, columnRepeats);

        if (rowRepeats == 1 && columnRepeats == 1) {
            return copy();
        }

        final int newRowCount = rowCount * rowRepeats;
        final int newColumnCount = columnCount * columnRepeats;

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        final long[][] c = new long[newRowCount][];

        for (int i = 0; i < rowCount; i++) {
            final long[] sourceRow = a[i];
            final int baseRow = i * rowRepeats;
            final long[] firstRepeatedRow;

            if (columnRepeats == 1) {
                firstRepeatedRow = sourceRow.clone();
            } else {
                firstRepeatedRow = new long[newColumnCount];
                int offset = 0;

                if (columnRepeats <= 8) {
                    // Inline short runs to avoid Arrays.fill call/range-check overhead per element.
                    for (int j = 0; j < columnCount; j++) {
                        final long value = sourceRow[j];

                        for (int r = 0; r < columnRepeats; r++) {
                            firstRepeatedRow[offset++] = value;
                        }
                    }
                } else {
                    for (int j = 0; j < columnCount; j++) {
                        final long value = sourceRow[j];
                        final int nextOffset = offset + columnRepeats;
                        if (value != 0L) {
                            java.util.Arrays.fill(firstRepeatedRow, offset, nextOffset, value);
                        }
                        offset = nextOffset;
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * LongMatrix repeated = matrix.repeatMatrix(2, 3);
     * repeated.rowCount();                    // returns 4
     * repeated.rowCopy(0);                    // returns [1, 2, 1, 2, 1, 2]
     *
     * matrix.repeatMatrix(1, 2).rowCopy(0);  // returns [1, 2, 1, 2]
     *
     * matrix.repeatMatrix(0, 3);             // throws IllegalArgumentException (not positive)
     * matrix.repeatMatrix(2, -1);            // throws IllegalArgumentException (not positive)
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
    public LongMatrix repeatMatrix(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
        checkRepeatShape(rowRepeats, columnRepeats);

        if (rowRepeats == 1 && columnRepeats == 1) {
            return copy();
        }

        final int newRowCount = rowCount * rowRepeats;
        final int newColumnCount = columnCount * columnRepeats;

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        final long[][] c = new long[newRowCount][];

        for (int j = 0; j < rowCount; j++) {
            final long[] baseRow;

            if (columnRepeats == 1) {
                baseRow = a[j].clone();
            } else {
                baseRow = new long[newColumnCount];
                tileRow(a[j], baseRow, columnCount, columnRepeats);
            }

            c[j] = baseRow;

            // Clone every vertical copy of row j while baseRow is still hot in L1/L2 cache.
            for (int i = 1, dstRow = rowCount + j; i < rowRepeats; i++, dstRow += rowCount) {
                c[dstRow] = baseRow.clone();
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * LongList list = matrix.flatten();
     * list.size();                            // returns 4
     * list.get(0);                            // returns 1L
     * list.get(3);                            // returns 4L (row-major order)
     *
     * LongMatrix.empty().flatten().size();                 // returns 0
     * LongMatrix.wrap(new long[][] {{7L}}).flatten().get(0); // returns 7L (single element)
     * }</pre>
     *
     * @return a list of {@link #elementCount()} elements in row-major order
     * @throws IllegalStateException if {@code elementCount()} exceeds {@link Integer#MAX_VALUE}
     * @see #rowMajorStream()
     * @see #mutateViaFlatArray(Throwables.Consumer)
     */
    @Override
    public LongList flatten() throws IllegalStateException {
        return isEmpty() ? new LongList(0) : LongList.of(copyRowMajor(a, 0, 0, flatArrayLength()));
    }

    /** Copies a non-empty row-major range ending at a row boundary. Only the first row can be partial. */
    private static long[] copyRowMajor(final long[][] rows, int row, final int column, final int length) {
        final int width = rows[row].length;
        if (column == 0 && length == width) {
            return rows[row].clone();
        }

        final long[] result = new long[length];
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
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{5L, 3L}, {4L, 1L}});
     * matrix.mutateViaFlatArray(arr -> java.util.Arrays.sort(arr));
     * matrix.rowCopy(0);                      // returns [1, 3]
     * matrix.rowCopy(1);                      // returns [4, 5] (sorted globally, placed back row-major)
     *
     * int[] captured = new int[1];
     * matrix.mutateViaFlatArray(arr -> captured[0] = arr.length);
     * int flattenedLength = captured[0];      // 4 (temporary array length)
     *
     * LongMatrix.empty().mutateViaFlatArray(arr -> { });  // zero rows: action is not invoked
     * }</pre>
     *
     * @param <E> the type of exception the action may throw
     * @param action the action to perform on the temporary array
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws IllegalStateException if {@code elementCount()} exceeds {@link Integer#MAX_VALUE}
     * @throws E if {@code action} throws while processing the array
     * @see #flatten()
     * @see Arrays#mutateViaFlatArray(long[][], Throwables.Consumer)
     */
    @Override
    public <E extends Exception> void mutateViaFlatArray(final Throwables.Consumer<? super long[], E> action)
            throws IllegalArgumentException, IllegalStateException, E {
        N.checkArgNotNull(action, cs.action);

        if (rowCount == 0) {
            return;
        }

        if (columnCount == 0) {
            action.accept(new long[0]);
            return;
        }

        final long[] flat = copyRowMajor(a, 0, 0, flatArrayLength());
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
     * LongMatrix a = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});      // 2x3
     * LongMatrix b = LongMatrix.wrap(new long[][] {{7L, 8L, 9L}, {10L, 11L, 12L}});   // 2x3
     * LongMatrix c = a.stackVertically(b);
     * c.rowCount();                           // returns 4
     * c.rowCopy(2);                           // returns [7, 8, 9]
     * c.get(3, 2);                            // returns 12L
     *
     * LongMatrix mismatch = LongMatrix.wrap(new long[][] {{1L, 2L}});
     * a.stackVertically(mismatch);           // throws IllegalArgumentException (column count differs)
     * a.stackVertically((LongMatrix) null);  // throws IllegalArgumentException (other is null)
     * }</pre>
     *
     * @param other the matrix to place below this matrix
     * @return a matrix of shape {@code (rowCount + other.rowCount) x columnCount}
     * @throws IllegalArgumentException if {@code other} is {@code null}, has a different column count,
     *         or the combined row count exceeds {@code Integer.MAX_VALUE}
     * @see #stackHorizontally(LongMatrix)
     */
    @Override
    public LongMatrix stackVertically(final LongMatrix other) throws IllegalArgumentException {
        final int newRowCount = checkVerticalStackShape(other);

        if (newRowCount == 0 || columnCount == 0) {
            return newBlankResult(newRowCount, columnCount);
        }

        final long[][] c = new long[newRowCount][];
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
     * LongMatrix a = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});      // 2x3
     * LongMatrix b = LongMatrix.wrap(new long[][] {{7L, 8L, 9L}, {10L, 11L, 12L}});   // 2x3
     * LongMatrix c = a.stackHorizontally(b);
     * c.columnCount();                        // returns 6
     * c.rowCopy(0);                           // returns [1, 2, 3, 7, 8, 9]
     * c.get(1, 5);                            // returns 12L
     *
     * LongMatrix mismatch = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}});
     * a.stackHorizontally(mismatch);          // throws IllegalArgumentException (row count differs)
     * a.stackHorizontally((LongMatrix) null); // throws IllegalArgumentException (other is null)
     * }</pre>
     *
     * @param other the matrix to place to the right of this matrix
     * @return a matrix of shape {@code rowCount x (columnCount + other.columnCount)}
     * @throws IllegalArgumentException if {@code other} is {@code null}, has a different row count,
     *         or the combined column count exceeds {@code Integer.MAX_VALUE}
     * @see #stackVertically(LongMatrix)
     */
    @Override
    public LongMatrix stackHorizontally(final LongMatrix other) throws IllegalArgumentException {
        final int newColumnCount = checkHorizontalStackShape(other);

        if (columnCount == 0) {
            return other.copy();
        }

        if (other.columnCount == 0) {
            return copy();
        }

        final long[][] c = new long[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final long[] row = new long[newColumnCount];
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
     * <p>Each sum wraps modulo 2<sup>64</sup> on overflow.
     * Use {@link #addExact(LongMatrix)} to throw {@link ArithmeticException} on overflow.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix a = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * LongMatrix b = LongMatrix.wrap(new long[][] {{5L, 6L}, {7L, 8L}});
     * LongMatrix sum = a.add(b);
     * sum.get(0, 0);                          // returns 6L
     * sum.get(1, 1);                          // returns 12L -> [[6, 8], [10, 12]]
     *
     * LongMatrix big = LongMatrix.wrap(new long[][] {{Long.MAX_VALUE}});
     * big.add(LongMatrix.wrap(new long[][] {{1L}})).get(0, 0); // returns -9223372036854775808L (long overflow wraps)
     *
     * LongMatrix wrongShape = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}});
     * a.add(wrongShape);                     // throws IllegalArgumentException (different shapes)
     * a.add((LongMatrix) null);              // throws IllegalArgumentException (other is null)
     * }</pre>
     *
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise sum with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #addExact(LongMatrix)
     * @see #subtract(LongMatrix)
     * @see #zipWith(LongMatrix, Throwables.LongBinaryOperator)
     */
    public LongMatrix add(final LongMatrix other) throws IllegalArgumentException {
        return addOrSubtract(other, false);
    }

    /**
     * Adds corresponding cells of this matrix and {@code other}.
     * The matrices must have the same shape. Both inputs remain unchanged.
     * The operation checks each sum against the {@code long} range.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix a = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * LongMatrix b = LongMatrix.wrap(new long[][] {{5L, 6L}, {7L, 8L}});
     * LongMatrix sum = a.addExact(b);
     * sum.get(0, 0);                          // returns 6L
     * sum.get(1, 1);                          // returns 12L
     *
     * LongMatrix big = LongMatrix.wrap(new long[][] {{Long.MAX_VALUE}});
     * big.addExact(LongMatrix.wrap(new long[][] {{1L}})); // throws ArithmeticException (long overflow)
     * }</pre>
     *
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise sum with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @throws ArithmeticException if any element sum overflows {@code long}
     * @see #add(LongMatrix)
     * @see #subtractExact(LongMatrix)
     * @see #matrixMultiplyExact(LongMatrix)
     */
    public LongMatrix addExact(final LongMatrix other) throws IllegalArgumentException, ArithmeticException {
        return addOrSubtractExact(other, false);
    }

    /**
     * Subtracts each cell of {@code other} from the corresponding cell of this matrix.
     * The matrices must have the same shape. Both inputs remain unchanged.
     *
     * <p>Each difference wraps modulo 2<sup>64</sup> on overflow.
     * Use {@link #subtractExact(LongMatrix)} to throw {@link ArithmeticException} on overflow.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix a = LongMatrix.wrap(new long[][] {{5L, 6L}, {7L, 8L}});
     * LongMatrix b = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * LongMatrix diff = a.subtract(b);
     * diff.get(0, 0);                         // returns 4L
     * diff.get(1, 1);                         // returns 4L -> [[4, 4], [4, 4]]
     *
     * LongMatrix min = LongMatrix.wrap(new long[][] {{Long.MIN_VALUE}});
     * min.subtract(LongMatrix.wrap(new long[][] {{1L}})).get(0, 0); // returns 9223372036854775807L (long overflow wraps)
     *
     * LongMatrix wrongShape = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}});
     * a.subtract(wrongShape);                // throws IllegalArgumentException (different shapes)
     * a.subtract((LongMatrix) null);         // throws IllegalArgumentException (other is null)
     * }</pre>
     *
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise difference with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #subtractExact(LongMatrix)
     * @see #add(LongMatrix)
     * @see #zipWith(LongMatrix, Throwables.LongBinaryOperator)
     */
    public LongMatrix subtract(final LongMatrix other) throws IllegalArgumentException {
        return addOrSubtract(other, true);
    }

    private LongMatrix addOrSubtract(final LongMatrix other, final boolean subtract) {
        checkSameShape(other, subtract ? "subtract" : "add");

        if (isEmpty() || (subtract && other == this)) {
            return newBlankResult(rowCount, columnCount);
        }

        final long[][] left = a;
        final long[][] right = other.a;
        final long[][] result = newRows(rowCount, columnCount);
        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES,
                    (fromRow, toRow, fromCol, toCol) -> addOrSubtractBlock(left, right, subtract, result, fromRow, toRow, fromCol, toCol));
        } else {
            addOrSubtractBlock(left, right, subtract, result, 0, rowCount, 0, columnCount);
        }

        return wrapResult(result, columnCount);
    }

    private static void addOrSubtractBlock(final long[][] left, final long[][] right, final boolean subtract, final long[][] result, final int fromRow,
            final int toRow, final int fromCol, final int toCol) {
        if (subtract) {
            for (int i = fromRow; i < toRow; i++) {
                final long[] row = left[i];
                final long[] otherRow = right[i];
                final long[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = row[j] - otherRow[j];
                }
            }
        } else {
            for (int i = fromRow; i < toRow; i++) {
                final long[] row = left[i];
                final long[] otherRow = right[i];
                final long[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = row[j] + otherRow[j];
                }
            }
        }
    }

    /**
     * Subtracts each cell of {@code other} from the corresponding cell of this matrix.
     * The matrices must have the same shape. Both inputs remain unchanged.
     * The operation checks each difference against the {@code long} range.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix a = LongMatrix.wrap(new long[][] {{5L, 6L}, {7L, 8L}});
     * LongMatrix b = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * LongMatrix diff = a.subtractExact(b);
     * diff.get(0, 0);                         // returns 4L
     * diff.get(1, 1);                         // returns 4L
     *
     * LongMatrix min = LongMatrix.wrap(new long[][] {{Long.MIN_VALUE}});
     * min.subtractExact(LongMatrix.wrap(new long[][] {{1L}})); // throws ArithmeticException (long overflow)
     * }</pre>
     *
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise difference with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @throws ArithmeticException if any element difference overflows {@code long}
     * @see #subtract(LongMatrix)
     * @see #addExact(LongMatrix)
     * @see #matrixMultiplyExact(LongMatrix)
     */
    public LongMatrix subtractExact(final LongMatrix other) throws IllegalArgumentException, ArithmeticException {
        return addOrSubtractExact(other, true);
    }

    /** Uses the same range checks for whole rows and for disjoint column bands. */
    private LongMatrix addOrSubtractExact(final LongMatrix other, final boolean subtract) throws ArithmeticException {
        checkSameShape(other, subtract ? "subtract" : "add");

        if (isEmpty() || (subtract && other == this)) {
            return newBlankResult(rowCount, columnCount);
        }

        final long[][] left = a;
        final long[][] right = other.a;
        final int cols = columnCount;

        // A tall result can have a large row table. Check for immediate overflow before allocating it in either mode.
        final long firstCell = addOrSubtractExactCell(left[0][0], right[0][0], subtract);

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            // Allocate rows as their first band starts; a shared cancellation flag lets sibling
            // workers stop promptly when any band overflows or throws an error.
            final long[][] result = new long[rowCount][];
            final AtomicBoolean failed = new AtomicBoolean();
            final BooleanSupplier cancelled = failed::get;
            Matrices.matrixMultiplyExactInParallel(rowCount, cols, Long.BYTES, chunkWidth -> null, (noScratch, fromRow, toRow, fromCol,
                    toCol) -> addOrSubtractExactBlock(left, right, subtract, result, cols, fromRow, toRow, fromCol, toCol, failed, cancelled));

            return wrapResult(result, cols);
        }

        final long[][] result = new long[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final long[] row = left[i];
            final long[] otherRow = right[i];
            final long first = i == 0 ? firstCell : addOrSubtractExactCell(row[0], otherRow[0], subtract);
            final long[] dstRow = new long[cols];
            dstRow[0] = first;

            for (int j0 = 1; j0 < cols;) {
                final int jEnd = Matrices.nextChunkEnd(j0, cols, EXACT_ELEMENTWISE_CHUNK);
                addOrSubtractExactRange(row, otherRow, subtract, dstRow, j0, jEnd);
                j0 = jEnd;
            }

            result[i] = dstRow;
        }

        return wrapResult(result, cols);
    }

    /**
     * After checking the first cell separately, {@link #addExact(LongMatrix)} and {@link #subtractExact(LongMatrix)}
     * check at most this many cells per chunk. Parallel workers poll for cancellation between chunks.
     */
    private static final int EXACT_ELEMENTWISE_CHUNK = 16384;

    /** The fewest cells for which {@link #addOrSubtractExactWideRange} is worth its setup. */
    private static final int MIN_EXACT_ELEMENTWISE_WIDTH = 16;

    private static long addOrSubtractExactCell(final long x, final long y, final boolean subtract) throws ArithmeticException {
        final long value = subtract ? x - y : x + y;
        // Use the same sign-bit tests as the wide loop, even on JVMs that omit messages for repeated intrinsic failures.
        final long overflow = subtract ? (x ^ y) & (x ^ value) : (x ^ value) & (y ^ value);
        if (overflow < 0) {
            throw new ArithmeticException("long overflow");
        }

        return value;
    }

    private static void addOrSubtractExactRange(final long[] row, final long[] otherRow, final boolean subtract, final long[] dstRow, final int from,
            final int to) throws ArithmeticException {
        // Keep the loop profile for wide, vectorizable ranges separate from short rows and tails.
        if (to - from >= MIN_EXACT_ELEMENTWISE_WIDTH) {
            addOrSubtractExactWideRange(row, otherRow, subtract, dstRow, from, to);
            return;
        }

        for (int j = from; j < to; j++) {
            dstRow[j] = addOrSubtractExactCell(row[j], otherRow[j], subtract);
        }
    }

    private static void addOrSubtractExactWideRange(final long[] row, final long[] otherRow, final boolean subtract, final long[] dstRow, final int from,
            final int to) throws ArithmeticException {
        // OR the overflow bits so the loop needs only one branch per chunk. A sum overflows when its sign
        // differs from both operands. A difference overflows when the operands differ in sign and the result
        // changes the sign of x. The caller discards the whole result if any chunk fails.
        long overflow = 0;

        if (subtract) {
            for (int j = from; j < to; j++) {
                final long x = row[j];
                final long y = otherRow[j];
                final long difference = x - y;
                overflow |= (x ^ y) & (x ^ difference);
                dstRow[j] = difference;
            }
        } else {
            for (int j = from; j < to; j++) {
                final long x = row[j];
                final long y = otherRow[j];
                final long sum = x + y;
                overflow |= (x ^ sum) & (y ^ sum);
                dstRow[j] = sum;
            }
        }

        if (overflow < 0) {
            throw new ArithmeticException("long overflow");
        }
    }

    /**
     * Length of the chunk of a single right-hand column that a matrix-vector product packs at a time (512 KB of
     * {@code long}s, which stays cache-resident across the left-hand rows): long enough to amortize the packing,
     * and bounded so the product needs no copy of the whole column.
     */
    private static final int MATRIX_VECTOR_CHUNK = 1 << 16;

    /**
     * Copies {@code length} entries of the single right-hand column, starting at row {@code from}, into {@code rhs}.
     *
     * @param rightRows the right-hand rows, each of length {@code 1}
     * @param from the first right-hand row to copy
     * @param rhs the destination, at least {@code length} long
     * @param length the number of entries to copy
     */
    private static void packColumn(final long[][] rightRows, final int from, final long[] rhs, final int length) {
        for (int t = 0; t < length; t++) {
            rhs[t] = rightRows[from + t][0];
        }
    }

    /**
     * Adds the dot products of rows {@code [fromRow, toRow)} with one packed chunk of the right-hand column to
     * {@code result}, using 4-way unrolled wrapping {@code long} arithmetic (exact modulo 2<sup>64</sup> in any order).
     *
     * @param leftRows the left-hand rows
     * @param rhs the packed chunk, holding right-hand rows {@code [chunkStart, chunkStart + chunkLength)}
     * @param result the single-column result rows, accumulated in place
     * @param fromRow the first row, inclusive
     * @param toRow the last row, exclusive
     * @param chunkStart the inner index of {@code rhs[0]}
     * @param chunkLength the number of packed entries
     */
    private static void accumulateMatrixVector(final long[][] leftRows, final long[] rhs, final long[][] result, final int fromRow, final int toRow,
            final int chunkStart, final int chunkLength) {
        final int unrolledLimit = chunkLength & ~3;

        for (int i = fromRow; i < toRow; i++) {
            final long[] row = leftRows[i];
            long sum0 = result[i][0];
            long sum1 = 0L;
            long sum2 = 0L;
            long sum3 = 0L;
            int t = 0;

            // 4-way unrolled dot product breaks the serial add dependency chain across four accumulators.
            for (; t < unrolledLimit; t += 4) {
                final int rowOffset = chunkStart + t;
                sum0 += row[rowOffset] * rhs[t];
                sum1 += row[rowOffset + 1] * rhs[t + 1];
                sum2 += row[rowOffset + 2] * rhs[t + 2];
                sum3 += row[rowOffset + 3] * rhs[t + 3];
            }

            long sum = (sum0 + sum1) + (sum2 + sum3);

            for (; t < chunkLength; t++) {
                sum += row[chunkStart + t] * rhs[t];
            }

            result[i][0] = sum;
        }
    }

    /** Row block size for cache-blocked sequential {@code long} matrix multiplication. */
    private static final int MATMUL_TILE_I = 32;

    /** Inner-dimension block size for cache-blocked sequential {@code long} matrix multiplication. */
    private static final int MATMUL_TILE_K = 64;

    /** Column block size for cache-blocked sequential {@code long} matrix multiplication. */
    private static final int MATMUL_TILE_J = 128;

    /**
     * Minimum dimension on all three axes before switching to cache-blocked sequential matrix multiplication; the
     * right-hand operand must also reach {@link #MATMUL_TILE_MIN_RIGHT_BYTES}.
     */
    private static final int MATMUL_TILE_THRESHOLD = 64;

    /** Column strip width (16 KB of {@code long}s) for narrow-row wide-result products that stay below 3D tiling. */
    private static final int MATMUL_WIDE_STRIP_J = 2048;

    /**
     * The smallest right-hand operand, in bytes, for the cache-blocked kernel. Below it the plain i-k-j loop
     * measured faster (about 1.5x at {@code 1000 x 64 x 1000} and at {@code 300^3}); at {@code 700^3} (3.7 MiB) the
     * tiled kernel was about 10% faster.
     */
    private static final long MATMUL_TILE_MIN_RIGHT_BYTES = 3L << 20;

    /**
     * Returns the matrix product of this matrix and {@code other}.
     * The column count of this matrix must equal the row count of {@code other}.
     * Result cell {@code (i, j)} is the dot product of row {@code i} of this matrix and
     * column {@code j} of {@code other}. Both inputs remain unchanged.
     *
     * <p>For element-wise multiplication, use {@link #zipWith(LongMatrix, Throwables.LongBinaryOperator)}.</p>
     *
     * <p><b>Overflow:</b> each result holds the low 64 bits of the mathematical dot product,
     * so values wrap modulo 2<sup>64</sup>. Use {@link #matrixMultiplyExact(LongMatrix)} to
     * reject a finished dot product outside the {@code long} range.</p>
     *
     * <p>The operation may be performed in parallel for large matrices. With {@link ParallelMode#AUTO},
     * outer products (one column on the left) estimate work from nonzero left factors because zero
     * factors skip an entire output row.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix a = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * LongMatrix b = LongMatrix.wrap(new long[][] {{5L, 6L}, {7L, 8L}});
     * LongMatrix product = a.matrixMultiply(b);
     * product.get(0, 0);                      // returns 19L (1*5 + 2*7)
     * product.get(1, 1);                      // returns 50L -> [[19, 22], [43, 50]]
     *
     * LongMatrix m2x3 = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});      // 2x3
     * LongMatrix m3x2 = LongMatrix.wrap(new long[][] {{7L, 8L}, {9L, 10L}, {11L, 12L}}); // 3x2
     * m2x3.matrixMultiply(m3x2).rowCount();                                            // returns 2 (result is 2x2)
     *
     * a.matrixMultiply(m3x2);                        // throws IllegalArgumentException (a.columnCount=2 != m3x2.rowCount=3)
     * a.matrixMultiply((LongMatrix) null);           // throws IllegalArgumentException (other is null)
     * }</pre>
     *
     * @param other the right operand, with one row for each column of this matrix
     * @return the product of shape {@code this.rowCount x other.columnCount}. If the inner
     *         dimension is zero, all output cells are zero. A {@code 0 x 0} product uses {@link #empty()}.
     * @throws IllegalArgumentException if {@code other} is {@code null} or {@code this.columnCount != other.rowCount}
     * @see #matrixMultiplyExact(LongMatrix)
     */
    public LongMatrix matrixMultiply(final LongMatrix other) throws IllegalArgumentException {
        final int newColumnCount = checkProductShape(other);

        if (isEmpty() || newColumnCount == 0) {
            return newBlankResult(rowCount, newColumnCount);
        }

        final long[][] otherArray = other.a;

        if (rowCount == 1 && newColumnCount == 1) {
            final long[] row = a[0];
            final long cell;

            if (columnCount == 1) {
                cell = row[0] * otherArray[0][0];
            } else {
                long sum0 = 0L;
                long sum1 = 0L;
                long sum2 = 0L;
                long sum3 = 0L;
                int k = 0;
                final int unrolledLimit = columnCount & ~3;

                for (; k < unrolledLimit; k += 4) {
                    sum0 += row[k] * otherArray[k][0];
                    sum1 += row[k + 1] * otherArray[k + 1][0];
                    sum2 += row[k + 2] * otherArray[k + 2][0];
                    sum3 += row[k + 3] * otherArray[k + 3][0];
                }

                long sum = (sum0 + sum1) + (sum2 + sum3);

                for (; k < columnCount; k++) {
                    sum += row[k] * otherArray[k][0];
                }

                cell = sum;
            }

            return wrapResult(new long[][] { { cell } }, 1);
        }

        if (newColumnCount == 1 && columnCount > 1) {
            final boolean inParallel = Matrices.shouldRunMatrixMultiplyInParallel(this, 1);
            if (!inParallel && rowCount == 2) {
                // Both rows can share each right-hand load without packing the column.
                final long[] first = a[0];
                final long[] second = a[1];
                long sum0 = 0;
                long sum1 = 0;
                for (int k = 0; k < columnCount; k++) {
                    final long factor = otherArray[k][0];
                    sum0 += first[k] * factor;
                    sum1 += second[k] * factor;
                }
                return wrapResult(new long[][] { { sum0 }, { sum1 } }, 1);
            }

            // Pack the single right-hand column so every row runs a contiguous dot product in a register instead of
            // chasing otherArray[k][0] row references on every inner step. The column is packed one bounded chunk at a
            // time: a full copy of a 1,600,000 x 1 vector ran a 2-row product out of an 80 MB heap.
            final long[][] result = newRows(rowCount, 1);
            final long[] rhs = new long[Math.min(columnCount, MATRIX_VECTOR_CHUNK)];

            // Advance by the chunk actually processed, never past columnCount: adding a full chunk length after a short
            // final chunk would overflow int for an inner dimension above Integer.MAX_VALUE - MATRIX_VECTOR_CHUNK.
            for (int k0 = 0; k0 < columnCount;) {
                final int chunkLength = Math.min(rhs.length, columnCount - k0);
                packColumn(otherArray, k0, rhs, chunkLength);
                final int chunkStart = k0;

                if (inParallel) {
                    Matrices.matrixMultiplyInParallel(rowCount, 1, Long.BYTES, (fromRowIndex, toRowIndex, fromColumnIndex,
                            toColumnIndex) -> accumulateMatrixVector(a, rhs, result, fromRowIndex, toRowIndex, chunkStart, chunkLength));
                } else {
                    accumulateMatrixVector(a, rhs, result, 0, rowCount, chunkStart, chunkLength);
                }

                k0 += chunkLength;
            }

            return wrapResult(result, 1);
        }

        final long[][] result = newRows(rowCount, newColumnCount);

        final boolean inParallel = columnCount == 1 ? Matrices.shouldRunOuterProductInParallel(this, newColumnCount, i -> a[i][0] != 0)
                : Matrices.shouldRunMatrixMultiplyInParallel(this, newColumnCount);

        if (inParallel) {
            final long[][] leftRows = a;
            final int commonCount = columnCount;

            Matrices.matrixMultiplyInParallel(rowCount, newColumnCount, Long.BYTES, (fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> {
                final int blockRows = toRowIndex - fromRowIndex;
                final int blockCols = toColumnIndex - fromColumnIndex;

                if (blockRows >= MATMUL_TILE_I && shouldTileMatrixMultiply(Math.max(blockRows, MATMUL_TILE_THRESHOLD), commonCount, blockCols,
                        MATMUL_TILE_THRESHOLD, Long.BYTES, MATMUL_TILE_MIN_RIGHT_BYTES)) {
                    multiplyUncheckedTiled(leftRows, otherArray, result, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, commonCount);
                } else {
                    multiplyUncheckedBlock(leftRows, otherArray, result, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, commonCount);
                }
            });
        } else if (shouldTileMatrixMultiply(rowCount, columnCount, newColumnCount, MATMUL_TILE_THRESHOLD, Long.BYTES, MATMUL_TILE_MIN_RIGHT_BYTES)) {
            multiplyUncheckedTiled(a, otherArray, result, 0, rowCount, 0, newColumnCount, columnCount);
        } else {
            multiplyUncheckedBlock(a, otherArray, result, 0, rowCount, 0, newColumnCount, columnCount);
        }

        return wrapResult(result, newColumnCount);
    }

    /**
     * Accumulates {@code left * right} into {@code result} over {@code [fromRow, toRow) x [fromCol, toCol)}
     * with hoisted row references, direct stores for outer products ({@code innerCount == 1}), and
     * L1-resident column strip-mining for narrow-row wide-result products.
     */
    private static void multiplyUncheckedBlock(final long[][] left, final long[][] right, final long[][] result, final int fromRow, final int toRow,
            final int fromCol, final int toCol, final int innerCount) {
        if (innerCount == 1) {
            final long[] otherRow = right[0];

            for (int i = fromRow; i < toRow; i++) {
                final long aik = left[i][0];

                if (aik == 0L) {
                    continue;
                }

                final long[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = aik * otherRow[j];
                }
            }

            return;
        }

        if (toCol - fromCol > MATMUL_WIDE_STRIP_J) {
            for (int i = fromRow; i < toRow; i++) {
                final long[] row = left[i];
                final int firstNonZero = firstNonZeroIndex(row, innerCount);

                if (firstNonZero == innerCount) {
                    continue;
                }

                final long[] resultRow = result[i];

                for (int j0 = fromCol; j0 < toCol;) {
                    final int jEnd = toCol - j0 > MATMUL_WIDE_STRIP_J ? j0 + MATMUL_WIDE_STRIP_J : toCol;

                    for (int k = firstNonZero; k < innerCount; k++) {
                        final long aik = row[k];

                        if (aik == 0L) {
                            continue;
                        }

                        final long[] otherRow = right[k];

                        for (int j = j0; j < jEnd; j++) {
                            resultRow[j] += aik * otherRow[j];
                        }
                    }

                    j0 = jEnd;
                }
            }

            return;
        }

        for (int i = fromRow; i < toRow; i++) {
            final long[] row = left[i];
            final long[] resultRow = result[i];

            for (int k = 0; k < innerCount; k++) {
                final long aik = row[k];

                if (aik == 0L) {
                    continue;
                }

                final long[] otherRow = right[k];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] += aik * otherRow[j];
                }
            }
        }
    }

    /**
     * Accumulates {@code left * right} into {@code result} over {@code [fromRow, toRow) x [fromCol, toCol)}
     * using cache-blocked {@code (i, j, k)} tiling with ascending {@code k}, keeping each destination strip
     * in L1 cache and reusing each {@code KB x JB} tile of {@code right} across {@code IB} rows in L2 cache
     * while preserving contiguous inner-{@code j} auto-vectorization. Shared by both sequential and parallel kernels.
     *
     * @param left the left-hand rows
     * @param right the right-hand rows
     * @param result the destination rows to accumulate into
     * @param fromRow the first result row, inclusive
     * @param toRow the last result row, exclusive
     * @param fromCol the first result column, inclusive
     * @param toCol the last result column, exclusive
     * @param innerCount the shared inner dimension
     */
    static void multiplyUncheckedTiled(final long[][] left, final long[][] right, final long[][] result, final int fromRow, final int toRow, final int fromCol,
            final int toCol, final int innerCount) {
        // Cache-blocked (i, j, k) tiling with ascending k keeps result strips resident in L1 and
        // reuses each MATMUL_TILE_K x MATMUL_TILE_J right-hand tile across MATMUL_TILE_I rows in L2.
        for (int iBlock = fromRow; iBlock < toRow;) {
            final int iLimit = toRow - iBlock > MATMUL_TILE_I ? iBlock + MATMUL_TILE_I : toRow;

            for (int jBlock = fromCol; jBlock < toCol;) {
                final int jLimit = toCol - jBlock > MATMUL_TILE_J ? jBlock + MATMUL_TILE_J : toCol;

                for (int kBlock = 0; kBlock < innerCount;) {
                    final int kLimit = innerCount - kBlock > MATMUL_TILE_K ? kBlock + MATMUL_TILE_K : innerCount;

                    for (int i = iBlock; i < iLimit; i++) {
                        final long[] row = left[i];
                        final long[] resultRow = result[i];

                        for (int k = kBlock; k < kLimit; k++) {
                            final long aik = row[k];

                            if (aik == 0L) {
                                continue;
                            }

                            final long[] otherRow = right[k];

                            for (int j = jBlock; j < jLimit; j++) {
                                resultRow[j] += aik * otherRow[j];
                            }
                        }
                    }

                    kBlock = kLimit;
                }

                jBlock = jLimit;
            }

            iBlock = iLimit;
        }
    }

    private static int firstNonZeroIndex(final long[] row, final int limit) {
        int k = 0;
        while (k < limit && row[k] == 0L) {
            k++;
        }

        return k;
    }

    /** Bound classification for {@link #matrixMultiplyExact(LongMatrix)}: at least one operand is all zeros. */
    private static final int PRODUCT_ALL_ZERO = 0;

    /** Bound classification for {@link #matrixMultiplyExact(LongMatrix)}: product provably cannot overflow {@code long}. */
    private static final int PRODUCT_CANNOT_OVERFLOW = 1;

    /**
     * Bound classification for {@link #matrixMultiplyExact(LongMatrix)}: a finished cell can overflow {@code long}, but
     * every partial sum fits in 128 bits, so the accumulators need no third word.
     */
    private static final int PRODUCT_FITS_IN_128_BITS = 2;

    /** Bound classification for {@link #matrixMultiplyExact(LongMatrix)}: 160-bit checked arithmetic is required. */
    private static final int PRODUCT_MAY_OVERFLOW = 3;

    /**
     * Multiplies this matrix by {@code other} and returns the exact {@code long} product.
     * The original matrices are not modified.
     *
     * <p>Only the completed dot products must fit in a {@code long}. Individual products and
     * partial sums may exceed that range and later cancel. For example, multiplying
     * {@code [[Long.MAX_VALUE, 1L, -1L]]} by {@code [[1L], [1L], [1L]]} gives
     * {@code [[Long.MAX_VALUE]]}, although the first two terms sum to 2<sup>63</sup>.</p>
     *
     * <p>The checked accumulator uses 128-bit or 160-bit signed arithmetic, combining
     * {@link Math#multiplyHigh(long, long)} with unsigned carry propagation. When the operand
     * magnitudes guarantee that all results fit, the method can use the faster
     * {@link #matrixMultiply(LongMatrix)} directly.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p>For wide results, the checked accumulation uses bounded chunks of columns. Each chunk
     * includes the full inner dimension, so only the completed dot products are checked for overflow.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix a = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * LongMatrix b = LongMatrix.wrap(new long[][] {{5L, 6L}, {7L, 8L}});
     * LongMatrix product = a.matrixMultiplyExact(b);
     * product.get(0, 0);                      // returns 19L
     * product.get(1, 1);                      // returns 50L
     *
     * LongMatrix cancel = LongMatrix.wrap(new long[][] {{Long.MAX_VALUE, 1L, -1L}});
     * cancel.matrixMultiplyExact(LongMatrix.wrap(new long[][] {{1L}, {1L}, {1L}})).get(0, 0); // returns Long.MAX_VALUE
     *
     * LongMatrix huge = LongMatrix.wrap(new long[][] {{Long.MAX_VALUE, 1L}});
     * huge.matrixMultiplyExact(LongMatrix.wrap(new long[][] {{1L}, {1L}})); // throws ArithmeticException (long overflow)
     * }</pre>
     *
     * @param other the right operand, with one row for each column of this matrix
     * @return the exact product of shape {@code this.rowCount x other.columnCount}. If the inner
     *         dimension is zero, all output cells are zero. A {@code 0 x 0} product uses {@link #empty()}.
     * @throws IllegalArgumentException if {@code other} is {@code null} or {@code this.columnCount != other.rowCount}
     * @throws ArithmeticException if any finished dot-product result cell does not fit in a {@code long}
     * @see #matrixMultiply(LongMatrix)
     * @see #addExact(LongMatrix)
     * @see #subtractExact(LongMatrix)
     */
    public LongMatrix matrixMultiplyExact(final LongMatrix other) throws IllegalArgumentException, ArithmeticException {
        final int resultColumnCount = checkProductShape(other);

        if (isEmpty() || resultColumnCount == 0) {
            return newBlankResult(rowCount, resultColumnCount);
        }

        final long[][] otherArray = other.a;

        if (rowCount == 1 && resultColumnCount == 1) {
            final long cell = columnCount == 1 ? multiplyExactCell(a[0][0], otherArray[0][0]) : multiplyExactVectorCell(a[0], otherArray, columnCount);
            return wrapResult(new long[][] { { cell } }, 1);
        }

        if (columnCount == 1) {
            // Every cell is a single product, so checking the extreme products decides overflow exactly before
            // anything is allocated, and short-circuits all-zero operands without running the multiply kernel.
            final int outerBound = classifyOuterProduct(a, otherArray[0]);

            if (outerBound == PRODUCT_ALL_ZERO) {
                return newBlankResult(rowCount, resultColumnCount);
            }

            if (outerBound == PRODUCT_MAY_OVERFLOW) {
                throw new ArithmeticException("long overflow");
            }

            return matrixMultiply(other);
        }

        // Classify overflow BEFORE allocating result rows so an early overflow never retains an O(M * N) matrix.
        final int overflowBound = classifyProductOverflow(a, otherArray, columnCount);

        if (overflowBound == PRODUCT_ALL_ZERO) {
            return newBlankResult(rowCount, resultColumnCount);
        }

        if (overflowBound == PRODUCT_CANNOT_OVERFLOW) {
            return matrixMultiply(other);
        }

        if (resultColumnCount == 1) {
            // Evaluate row 0 before allocating result[] or packing rhs so an immediate overflow wastes zero heap.
            final long firstCell = multiplyExactVectorCell(a[0], otherArray, columnCount);
            final long[][] result = new long[rowCount][];
            result[0] = new long[] { firstCell };

            if (rowCount == 2) {
                result[1] = new long[] { multiplyExactVectorCell(a[1], otherArray, columnCount) };
                return wrapResult(result, 1);
            }

            final long[][] leftRows = a;
            final int innerCount = columnCount;
            final boolean inParallel = Matrices.shouldRunMatrixMultiplyInParallel(this, 1);

            if (innerCount <= MATRIX_VECTOR_CHUNK) {
                // Pack the bounded column once so every remaining row reads contiguous memory.
                final long[] rhs = new long[innerCount];
                packColumn(otherArray, 0, rhs, innerCount);

                if (inParallel) {
                    final AtomicBoolean failed = new AtomicBoolean();
                    final BooleanSupplier cancelled = failed::get;
                    Matrices.matrixMultiplyExactInParallel(rowCount - 1, 1, Long.BYTES, chunkWidth -> null,
                            (noScratch, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> multiplyExactPackedVectorBlock(leftRows, rhs, innerCount,
                                    result, fromRowIndex, toRowIndex, failed, cancelled));
                } else {
                    for (int i = 1; i < rowCount; i++) {
                        result[i] = new long[] { multiplyExactPackedVectorCell(leftRows[i], rhs, innerCount) };
                    }
                }
            } else if (inParallel) {
                // As in the sequential path below, a row is allocated only after its cell is computed, and workers stop
                // after the first failure. The kernel needs no scratch.
                final AtomicBoolean failed = new AtomicBoolean();
                final BooleanSupplier cancelled = failed::get;

                Matrices.matrixMultiplyExactInParallel(rowCount - 1, 1, Long.BYTES, chunkWidth -> null, (noScratch, fromRowIndex, toRowIndex, fromColumnIndex,
                        toColumnIndex) -> multiplyExactVectorBlock(leftRows, otherArray, innerCount, result, fromRowIndex, toRowIndex, failed, cancelled));
            } else {
                for (int i = 1; i < rowCount; i++) {
                    result[i] = new long[] { multiplyExactVectorCell(leftRows[i], otherArray, innerCount) };
                }
            }

            return wrapResult(result, 1);
        }

        if (rowCount > Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH) {
            // Avoid allocating a large table of row references for a product that overflows in its first cell.
            multiplyExactVectorCell(a[0], otherArray, columnCount);
        }

        final boolean fitsIn128Bits = overflowBound == PRODUCT_FITS_IN_128_BITS;
        final boolean inParallel = Matrices.shouldRunMatrixMultiplyInParallel(this, resultColumnCount);

        if (inParallel || resultColumnCount > Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH) {
            return wrapResult(multiplyExactInBands(a, otherArray, rowCount, columnCount, resultColumnCount, fitsIn128Bits, inParallel), resultColumnCount);
        }

        return wrapResult(multiplyExactRows(a, otherArray, rowCount, columnCount, resultColumnCount, fitsIn128Bits), resultColumnCount);
    }

    /**
     * Computes exact packed matrix-vector cells for rows {@code [fromRowIndex + 1, toRowIndex + 1)} into
     * {@code result}, stopping early once {@code failed} is set and signalling {@code failed} on any failure.
     *
     * @param leftRows the left-hand matrix rows
     * @param rhs the packed right-hand column vector of length {@code innerCount}
     * @param innerCount the shared inner dimension
     * @param result the destination rows, with row 0 already populated
     * @param fromRowIndex the zero-based scheduler start index (maps to row {@code fromRowIndex + 1}), inclusive
     * @param toRowIndex the zero-based scheduler end index (maps to row {@code toRowIndex + 1}), exclusive
     * @param failed shared cancellation flag checked before each row and set on failure
     * @throws ArithmeticException if a dot product does not fit in a {@code long}
     */
    static void multiplyExactPackedVectorBlock(final long[][] leftRows, final long[] rhs, final int innerCount, final long[][] result, final int fromRowIndex,
            final int toRowIndex, final AtomicBoolean failed) throws ArithmeticException {
        multiplyExactPackedVectorBlock(leftRows, rhs, innerCount, result, fromRowIndex, toRowIndex, failed, failed::get);
    }

    /**
     * Computes exact packed matrix-vector cells for rows {@code [fromRowIndex + 1, toRowIndex + 1)} into
     * {@code result}, polling {@code cancelled} before each row and setting {@code failed} on any failure.
     *
     * @param leftRows the left-hand matrix rows
     * @param rhs the packed right-hand column vector of length {@code innerCount}
     * @param innerCount the shared inner dimension
     * @param result the destination rows, with row 0 already populated
     * @param fromRowIndex the zero-based scheduler start index (maps to row {@code fromRowIndex + 1}), inclusive
     * @param toRowIndex the zero-based scheduler end index (maps to row {@code toRowIndex + 1}), exclusive
     * @param failed shared cancellation flag set on failure
     * @param cancelled supplier polled before each row to stop early on cancellation
     * @throws ArithmeticException if a dot product does not fit in a {@code long}
     */
    static void multiplyExactPackedVectorBlock(final long[][] leftRows, final long[] rhs, final int innerCount, final long[][] result, final int fromRowIndex,
            final int toRowIndex, final AtomicBoolean failed, final BooleanSupplier cancelled) throws ArithmeticException {
        try {
            for (int i = fromRowIndex; i < toRowIndex && !cancelled.getAsBoolean(); i++) {
                final int row = i + 1;
                result[row] = new long[] { multiplyExactPackedVectorCell(leftRows[row], rhs, innerCount) };
            }
        } catch (final Throwable t) {
            failed.set(true);
            throw t;
        }
    }

    /**
     * Computes exact unpacked matrix-vector cells for rows {@code [fromRowIndex + 1, toRowIndex + 1)} into
     * {@code result}, stopping early once {@code failed} is set and signalling {@code failed} on any failure.
     *
     * @param leftRows the left-hand matrix rows
     * @param otherArray the right-hand single-column matrix rows
     * @param innerCount the shared inner dimension
     * @param result the destination rows, with row 0 already populated
     * @param fromRowIndex the zero-based scheduler start index (maps to row {@code fromRowIndex + 1}), inclusive
     * @param toRowIndex the zero-based scheduler end index (maps to row {@code toRowIndex + 1}), exclusive
     * @param failed shared cancellation flag checked before each row and set on failure
     * @throws ArithmeticException if a dot product does not fit in a {@code long}
     */
    static void multiplyExactVectorBlock(final long[][] leftRows, final long[][] otherArray, final int innerCount, final long[][] result,
            final int fromRowIndex, final int toRowIndex, final AtomicBoolean failed) throws ArithmeticException {
        multiplyExactVectorBlock(leftRows, otherArray, innerCount, result, fromRowIndex, toRowIndex, failed, failed::get);
    }

    /**
     * Computes exact unpacked matrix-vector cells for rows {@code [fromRowIndex + 1, toRowIndex + 1)} into
     * {@code result}, polling {@code cancelled} before each row and setting {@code failed} on any failure.
     *
     * @param leftRows the left-hand matrix rows
     * @param otherArray the right-hand single-column matrix rows
     * @param innerCount the shared inner dimension
     * @param result the destination rows, with row 0 already populated
     * @param fromRowIndex the zero-based scheduler start index (maps to row {@code fromRowIndex + 1}), inclusive
     * @param toRowIndex the zero-based scheduler end index (maps to row {@code toRowIndex + 1}), exclusive
     * @param failed shared cancellation flag set on failure
     * @param cancelled supplier polled before each row to stop early on cancellation
     * @throws ArithmeticException if a dot product does not fit in a {@code long}
     */
    static void multiplyExactVectorBlock(final long[][] leftRows, final long[][] otherArray, final int innerCount, final long[][] result,
            final int fromRowIndex, final int toRowIndex, final AtomicBoolean failed, final BooleanSupplier cancelled) throws ArithmeticException {
        try {
            for (int i = fromRowIndex; i < toRowIndex && !cancelled.getAsBoolean(); i++) {
                final int row = i + 1;
                result[row] = new long[] { multiplyExactVectorCell(leftRows[row], otherArray, innerCount) };
            }
        } catch (final Throwable t) {
            failed.set(true);
            throw t;
        }
    }

    /**
     * Classifies an outer product {@code leftRows[i][0] * rightRow[j]} as identically zero, guaranteed to fit in
     * {@code long}, or overflowing {@code long}. A product is linear in each factor, so its extremes occur at one of
     * the four products of the operands' min/max values.
     */
    private static int classifyOuterProduct(final long[][] leftRows, final long[] rightRow) {
        long minLeft = leftRows[0][0];
        long maxLeft = minLeft;

        for (final long[] leftRow : leftRows) {
            minLeft = Math.min(minLeft, leftRow[0]);
            maxLeft = Math.max(maxLeft, leftRow[0]);
        }

        if (minLeft == 0L && maxLeft == 0L) {
            return PRODUCT_ALL_ZERO;
        }

        long minRight = rightRow[0];
        long maxRight = minRight;

        for (final long value : rightRow) {
            minRight = Math.min(minRight, value);
            maxRight = Math.max(maxRight, value);
        }

        if (minRight == 0L && maxRight == 0L) {
            return PRODUCT_ALL_ZERO;
        }

        return productFitsInLong(minLeft, minRight) && productFitsInLong(minLeft, maxRight) && productFitsInLong(maxLeft, minRight)
                && productFitsInLong(maxLeft, maxRight) ? PRODUCT_CANNOT_OVERFLOW : PRODUCT_MAY_OVERFLOW;
    }

    /**
     * Returns whether {@code x * y} fits in a {@code long}: the high 64 bits of the exact 128-bit product must be the
     * sign extension of its low 64 bits.
     *
     * @param x the first factor
     * @param y the second factor
     * @return {@code true} if the product does not overflow
     */
    private static boolean productFitsInLong(final long x, final long y) {
        return Math.multiplyHigh(x, y) == (x * y) >> 63;
    }

    // Unlike Math.multiplyExact, this keeps the exception message in frequently failing code.
    private static long multiplyExactCell(final long x, final long y) throws ArithmeticException {
        if (!productFitsInLong(x, y)) {
            throw new ArithmeticException("long overflow");
        }

        return x * y;
    }

    /**
     * Classifies whether the matrix product of {@code left} and {@code right} is identically zero,
     * provably cannot overflow {@code long}, or requires 128-bit or 160-bit exact accumulation.
     *
     * <p>When {@code innerCount * max|left| * max|right| <= Long.MAX_VALUE}, every product of a left
     * and a right element is at most {@code max|left| * max|right|} in magnitude, and every partial or
     * final dot-product sum of at most {@code innerCount} such products stays within
     * {@code [-Long.MAX_VALUE, Long.MAX_VALUE]}, so unchecked {@code long} arithmetic produces the
     * exact mathematical values.</p>
     *
     * @param left the left-hand rows
     * @param right the right-hand rows
     * @param innerCount the shared inner dimension; must be positive
     * @return {@link #PRODUCT_ALL_ZERO} if either operand contains only zeros,
     *         {@link #PRODUCT_CANNOT_OVERFLOW} if the product provably cannot overflow,
     *         {@link #PRODUCT_FITS_IN_128_BITS} if 128-bit exact accumulation is enough, or
     *         {@link #PRODUCT_MAY_OVERFLOW} if 160-bit exact accumulation is needed
     */
    private static int classifyProductOverflow(final long[][] left, final long[][] right, final int innerCount) {
        // Both operand sizes include innerCount. Scan the smaller one first so a zero
        // row or column vector can short-circuit without reading the entire matrix.
        final boolean leftFirst = left.length <= right[0].length;
        final long first = maxAbs(leftFirst ? left : right);
        if (first == 0) {
            return PRODUCT_ALL_ZERO;
        }

        final long second = left == right ? first : maxAbs(leftFirst ? right : left);
        if (second == 0) {
            return PRODUCT_ALL_ZERO;
        }

        // A negative magnitude denotes Long.MIN_VALUE. Check for zero first because
        // even a product containing Long.MIN_VALUE may have only zero cells.
        if (first > 0 && second > 0 && first <= (Long.MAX_VALUE / innerCount) / second) {
            return PRODUCT_CANNOT_OVERFLOW;
        }

        // Factors below 2^x and 2^y in magnitude and fewer than 2^z terms keep every partial sum below 2^(x + y + z), so
        // it fits in 128 signed bits when x + y + z <= 127. The -1 that stands for Long.MIN_VALUE counts as 64 bits.
        final int unusedBits = Long.numberOfLeadingZeros(first) + Long.numberOfLeadingZeros(second) + Long.numberOfLeadingZeros(innerCount);
        return 3 * Long.SIZE - unusedBits <= 127 ? PRODUCT_FITS_IN_128_BITS : PRODUCT_MAY_OVERFLOW;
    }

    /**
     * Returns the largest absolute value in {@code rows}, or {@code -1} if some element is
     * {@code Long.MIN_VALUE}, whose absolute value is not representable.
     *
     * @param rows a nonempty, rectangular operand
     * @return the largest absolute value, or {@code -1}
     */
    private static long maxAbs(final long[][] rows) {
        long min = 0;
        long max = 0;

        // A right-hand column vector has one scalar per row. Avoid setting up
        // a separate inner loop for every term of the dot product.
        if (rows[0].length == 1) {
            for (final long[] row : rows) {
                min = Math.min(min, row[0]);
                max = Math.max(max, row[0]);
            }
            return min == Long.MIN_VALUE ? -1 : Math.max(max, -min);
        }

        for (final long[] row : rows) {
            for (final long value : row) {
                min = Math.min(min, value);
                max = Math.max(max, value);
            }

            if (min == Long.MIN_VALUE) {
                return -1;
            }
        }

        return Math.max(max, -min);
    }

    /**
     * Computes the exact dot product against the first right-hand column using a scalar
     * 160-bit signed two's-complement accumulator {@code (lo, hi, carry)} in local registers.
     *
     * @param leftRow the left-hand row
     * @param rightRows the right-hand rows, each with at least one column
     * @param innerCount the shared inner dimension
     * @return the exact dot product
     * @throws ArithmeticException if the finished mathematical dot product does not fit in a {@code long}
     */
    private static long multiplyExactVectorCell(final long[] leftRow, final long[][] rightRows, final int innerCount) throws ArithmeticException {
        long lo = 0L;
        long hi = 0L;
        int carry = 0;

        for (int k = 0; k < innerCount; k++) {
            final long aik = leftRow[k];

            if (aik == 0L) {
                continue;
            }

            final long bkj = rightRows[k][0];

            if (bkj == 0L) {
                continue;
            }

            // Exact 128-bit signed product (including Long.MIN_VALUE * Long.MIN_VALUE == +2^126 and Long.MIN_VALUE * -1 == +2^63),
            // sign-extended to 160 bits and accumulated with unsigned 64-bit carry propagation.
            final long prodLo = aik * bkj;
            final long prodHi = Math.multiplyHigh(aik, bkj);
            final int prodSign = (int) (prodHi >> 63);

            final long newLo = lo + prodLo;
            final long carry0 = (((lo & prodLo) | ((lo | prodLo) & ~newLo)) >>> 63);
            final long sumHi1 = hi + prodHi;
            final long carry1 = (((hi & prodHi) | ((hi | prodHi) & ~sumHi1)) >>> 63);
            final long newHi = sumHi1 + carry0;
            // carry0 is in {0, 1} so its MSB is 0; unsigned wrap of (sumHi1 + carry0) occurs iff sumHi1 == -1L and carry0 == 1L,
            // equivalently MSB(sumHi1) == 1 && MSB(newHi) == 0, which simplifies to (sumHi1 & ~newHi) >>> 63.
            final long carry2 = (sumHi1 & ~newHi) >>> 63;

            lo = newLo;
            hi = newHi;
            carry += prodSign + (int) (carry1 + carry2);
        }

        // Bits 63..159 must all match the sign bit of lo for the 160-bit two's-complement value to fit in signed 64-bit long.
        final long signExt = lo >> 63;

        if (hi != signExt || carry != (int) signExt) {
            throw new ArithmeticException("long overflow");
        }

        return lo;
    }

    /**
     * Exact 160-bit dot product against a packed single-column right-hand vector {@code rhs}, avoiding
     * per-element {@code rightRows[k][0]} pointer chasing across many left-hand rows.
     */
    private static long multiplyExactPackedVectorCell(final long[] leftRow, final long[] rhs, final int innerCount) throws ArithmeticException {
        long lo = 0L;
        long hi = 0L;
        int carry = 0;

        for (int k = 0; k < innerCount; k++) {
            final long aik = leftRow[k];

            if (aik == 0L) {
                continue;
            }

            final long bkj = rhs[k];

            if (bkj == 0L) {
                continue;
            }

            final long prodLo = aik * bkj;
            final long prodHi = Math.multiplyHigh(aik, bkj);
            final int prodSign = (int) (prodHi >> 63);

            final long newLo = lo + prodLo;
            final long carry0 = (((lo & prodLo) | ((lo | prodLo) & ~newLo)) >>> 63);
            final long sumHi1 = hi + prodHi;
            final long carry1 = (((hi & prodHi) | ((hi | prodHi) & ~sumHi1)) >>> 63);
            final long newHi = sumHi1 + carry0;
            // carry0 is in {0, 1} (MSB == 0), so unsigned wrap occurs iff MSB(sumHi1) == 1 && MSB(newHi) == 0.
            final long carry2 = (sumHi1 & ~newHi) >>> 63;

            lo = newLo;
            hi = newHi;
            carry += prodSign + (int) (carry1 + carry2);
        }

        final long signExt = lo >> 63;

        if (hi != signExt || carry != (int) signExt) {
            throw new ArithmeticException("long overflow");
        }

        return lo;
    }

    /**
     * Computes {@link #matrixMultiplyExact(LongMatrix)} sequentially. Each result row holds
     * the low 64 bits of its 128-bit or 160-bit accumulators. Only the upper bits need reusable scratch.
     *
     * @param leftRows the left-hand rows
     * @param rightRows the right-hand rows
     * @param rowCount the number of left-hand rows
     * @param innerCount the shared inner dimension
     * @param resultColumnCount the number of result columns
     * @param fitsIn128Bits whether 128-bit accumulators cannot wrap
     * @return the exact product rows
     * @throws ArithmeticException if any finished result cell overflows {@code long}
     */
    private static long[][] multiplyExactRows(final long[][] leftRows, final long[][] rightRows, final int rowCount, final int innerCount,
            final int resultColumnCount, final boolean fitsIn128Bits) throws ArithmeticException {
        final long[][] result = new long[rowCount][];
        final long[] hi = new long[resultColumnCount];
        final int[] carry = fitsIn128Bits ? null : new int[resultColumnCount];

        for (int i = 0; i < rowCount; i++) {
            final long[] leftRow = leftRows[i];
            final int firstNonZero = firstNonZeroIndex(leftRow, innerCount);

            if (firstNonZero == innerCount) {
                result[i] = new long[resultColumnCount];
                continue;
            }

            // Once the sign extension checks pass, the low word is already the exact result.
            final long[] lo = new long[resultColumnCount];

            if (fitsIn128Bits) {
                accumulateExactRow128(leftRow, rightRows, lo, hi, null, firstNonZero, 0, resultColumnCount);
            } else {
                accumulateExactRow(leftRow, rightRows, lo, hi, carry, firstNonZero, innerCount, resultColumnCount);
            }

            if (!fitInLong(lo, hi, carry, resultColumnCount)) {
                throw new ArithmeticException("long overflow");
            }

            result[i] = lo;
        }

        return result;
    }

    /**
     * Returns whether the first {@code width} accumulators all fit in a {@code long}: every word above {@code lo} must
     * extend its sign.
     *
     * @param lo the low 64-bit words of the accumulators
     * @param hi the middle 64-bit words of the accumulators
     * @param carry the top words of 160-bit accumulators, or {@code null} for 128-bit ones
     * @param width the number of leading accumulators to check
     * @return {@code true} if all checked accumulators fit in signed 64-bit {@code long} values
     */
    private static boolean fitInLong(final long[] lo, final long[] hi, final int[] carry, final int width) {
        long excess = 0L;

        for (int j = 0; j < width; j++) {
            excess |= hi[j] ^ (lo[j] >> 63);
        }

        if (carry != null) {
            for (int j = 0; j < width; j++) {
                excess |= carry[j] ^ (lo[j] >> 63);
            }
        }

        return excess == 0L;
    }

    /**
     * Computes {@link #matrixMultiplyExact(LongMatrix)} rows in bounded chunks using per-worker accumulators.
     *
     * @param leftRows the left-hand rows
     * @param rightRows the right-hand rows
     * @param rowCount the number of left-hand rows
     * @param innerCount the shared inner dimension
     * @param resultColumnCount the number of result columns
     * @param fitsIn128Bits whether 128-bit accumulators cannot wrap
     * @param inParallel whether to distribute independent blocks among workers
     * @return the exact product rows
     * @throws ArithmeticException if any finished result cell overflows {@code long}
     */
    private static long[][] multiplyExactInBands(final long[][] leftRows, final long[][] rightRows, final int rowCount, final int innerCount,
            final int resultColumnCount, final boolean fitsIn128Bits, final boolean inParallel) throws ArithmeticException {
        // Each worker reuses a bounded accumulator and delays result allocation until a chunk fits.
        final long[][] result = new long[rowCount][];
        final AtomicBoolean failed = new AtomicBoolean();

        final IntFunction<ExactChunkScratch> newScratch = fitsIn128Bits ? chunkWidth -> new ExactChunkScratch(chunkWidth, null) : ExactChunkScratch::new;

        Matrices.matrixMultiplyExactInBands(inParallel, rowCount, resultColumnCount, Long.BYTES, newScratch,
                (scratch, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> {
                    try {
                        for (int i = fromRowIndex; i < toRowIndex && !failed.get(); i++) {
                            multiplyExactRowBand(leftRows[i], rightRows, scratch, innerCount, result, i, resultColumnCount, fromColumnIndex, toColumnIndex,
                                    failed);
                        }
                    } catch (final Throwable t) {
                        failed.set(true);
                        throw t;
                    }
                });

        return result;
    }

    /**
     * Computes columns {@code [fromColumnIndex, toColumnIndex)} of row {@code rowIndex} of a chunked
     * {@link #matrixMultiplyExact(LongMatrix)} a chunk of {@code scratch} at a time, storing each chunk once its cells are
     * known to fit. It lives in a method of its own: written inside the kernel's loop over rows, the same work in
     * {@code IntMatrix} was compiled about 2x slower.
     *
     * @param leftRow the left-hand row
     * @param rightRows the right-hand rows
     * @param scratch the running worker's scratch
     * @param innerCount the shared inner dimension
     * @param result the result rows, {@code null} until allocated
     * @param rowIndex the result row
     * @param resultColumnCount the number of result columns
     * @param fromColumnIndex the first column, inclusive
     * @param toColumnIndex the last column, exclusive
     * @param failed set before an overflow is thrown
     * @throws ArithmeticException if a cell does not fit in a {@code long}
     */
    private static void multiplyExactRowBand(final long[] leftRow, final long[][] rightRows, final ExactChunkScratch scratch, final int innerCount,
            final long[][] result, final int rowIndex, final int resultColumnCount, final int fromColumnIndex, final int toColumnIndex,
            final AtomicBoolean failed) throws ArithmeticException {
        final int firstNonZero = firstNonZeroIndex(leftRow, innerCount);

        if (firstNonZero == innerCount) {
            // The new row is already zero. No carry checks or clears are needed.
            ResultRows.acquire(result, rowIndex, resultColumnCount, fromColumnIndex, toColumnIndex, failed, long[]::new);
            return;
        }

        final long[] lo = scratch.lo;
        final long[] hi = scratch.hi;
        final int[] carry = scratch.carry;
        long[] dstRow = null;

        // Stop between chunks once another worker has failed, before computing or allocating more of this band.
        for (int from = fromColumnIndex, width; from < toColumnIndex && !failed.get(); from += width) {
            width = Math.min(lo.length, toColumnIndex - from);

            if (carry == null) {
                accumulateExactRow128(leftRow, rightRows, lo, hi, scratch.rightSlice(from, width), firstNonZero, from, width);
            } else {
                accumulateExactRowBand(leftRow, rightRows, lo, hi, carry, firstNonZero, from, width);
            }

            if (!fitInLong(lo, hi, carry, width)) {
                failed.set(true);
                throw new ArithmeticException("long overflow");
            }

            if (dstRow == null) {
                // Allocate the row only while no worker has failed: one may have failed while this chunk was computed,
                // or while this band waited for the row's lock.
                dstRow = ResultRows.acquire(result, rowIndex, resultColumnCount, fromColumnIndex, toColumnIndex, failed, long[]::new);

                if (dstRow == null) {
                    return;
                }
            }

            System.arraycopy(lo, 0, dstRow, from, width);
        }
    }

    /**
     * Reusable 128-bit or 160-bit accumulators for one chunk of a wide or parallel {@link #matrixMultiplyExact(LongMatrix)}.
     * The 128-bit kernel uses a zero-based slice of the right-hand row for chunks after column zero.
     */
    private static final class ExactChunkScratch {
        final long[] lo;
        final long[] hi;
        /** The top words of 160-bit accumulators, or {@code null} for 128-bit ones. */
        final int[] carry;
        private long[] rightSlice;

        ExactChunkScratch(final int chunkWidth) {
            this(chunkWidth, new int[chunkWidth]);
        }

        ExactChunkScratch(final int chunkWidth, final int[] carry) {
            lo = new long[chunkWidth];
            hi = new long[chunkWidth];
            this.carry = carry;
        }

        // Keep the carry loop zero-based without allocating a full chunk for a short tail.
        // A worker may later receive a wider band, so grow on demand.
        long[] rightSlice(final int fromColumn, final int width) {
            if (fromColumn != 0 && (rightSlice == null || rightSlice.length < width)) {
                rightSlice = new long[width];
            }

            return rightSlice;
        }
    }

    /**
     * Computes rows {@code [fromRowIndex, toRowIndex)} and columns {@code [fromColumnIndex, toColumnIndex)}
     * of {@link #addExact(LongMatrix)} or {@link #subtractExact(LongMatrix)}. Each row belongs to a single
     * block or is shared by disjoint bands. Wide ranges check overflow once per chunk.
     * An empty column range reads no cells and allocates no result rows.
     *
     * @param left the left-hand rows
     * @param right the right-hand rows
     * @param subtract whether to compute {@code left - right} rather than {@code left + right}
     * @param result the result rows, {@code null} until allocated
     * @param columnCount the number of columns
     * @param fromRowIndex the first row, inclusive
     * @param toRowIndex the last row, exclusive
     * @param fromColumnIndex the first column, inclusive
     * @param toColumnIndex the last column, exclusive
     * @param failed shared cancellation flag set before this block propagates a failure
     * @throws ArithmeticException if a sum or difference does not fit in a {@code long}
     */
    static void addOrSubtractExactBlock(final long[][] left, final long[][] right, final boolean subtract, final long[][] result, final int columnCount,
            final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex, final AtomicBoolean failed)
            throws ArithmeticException {
        addOrSubtractExactBlock(left, right, subtract, result, columnCount, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, failed, failed::get);
    }

    /**
     * Computes rows {@code [fromRowIndex, toRowIndex)} and columns {@code [fromColumnIndex, toColumnIndex)}
     * of {@link #addExact(LongMatrix)} or {@link #subtractExact(LongMatrix)}, polling {@code cancelled}
     * before each row and between chunks.
     * An empty column range reads no cells and allocates no result rows.
     *
     * @param left the left-hand rows
     * @param right the right-hand rows
     * @param subtract whether to compute {@code left - right} rather than {@code left + right}
     * @param result the result rows, {@code null} until allocated
     * @param columnCount the number of columns
     * @param fromRowIndex the first row, inclusive
     * @param toRowIndex the last row, exclusive
     * @param fromColumnIndex the first column, inclusive
     * @param toColumnIndex the last column, exclusive
     * @param failed shared cancellation flag set before this block propagates a failure
     * @param cancelled supplier polled before each row and between chunks to stop early on cancellation
     * @throws ArithmeticException if a sum or difference does not fit in a {@code long}
     */
    static void addOrSubtractExactBlock(final long[][] left, final long[][] right, final boolean subtract, final long[][] result, final int columnCount,
            final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex, final AtomicBoolean failed,
            final BooleanSupplier cancelled) throws ArithmeticException {
        // Signal here so all callers stop sibling blocks, including direct calls outside the scheduler.
        try {
            computeExactBlock(left, right, subtract, result, columnCount, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, failed, cancelled);
        } catch (final Throwable t) {
            failed.set(true);
            throw t;
        }
    }

    private static void computeExactBlock(final long[][] left, final long[][] right, final boolean subtract, final long[][] result, final int columnCount,
            final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex, final AtomicBoolean failed,
            final BooleanSupplier cancelled) throws ArithmeticException {
        // The first cell is read before the column loop. An empty band can start at columnCount.
        if (fromColumnIndex == toColumnIndex) {
            return;
        }

        for (int i = fromRowIndex; i < toRowIndex && !cancelled.getAsBoolean(); i++) {
            final long[] row = left[i];
            final long[] otherRow = right[i];
            final long first = addOrSubtractExactCell(row[fromColumnIndex], otherRow[fromColumnIndex], subtract);
            final long[] dstRow = ResultRows.acquire(result, i, columnCount, fromColumnIndex, toColumnIndex, failed, long[]::new);
            if (dstRow == null) {
                return;
            }
            dstRow[fromColumnIndex] = first;

            for (int j0 = fromColumnIndex + 1; j0 < toColumnIndex;) {
                if (j0 > fromColumnIndex + 1 && cancelled.getAsBoolean()) {
                    return;
                }
                final int jEnd = Matrices.nextChunkEnd(j0, toColumnIndex, EXACT_ELEMENTWISE_CHUNK);
                addOrSubtractExactRange(row, otherRow, subtract, dstRow, j0, jEnd);
                j0 = jEnd;
            }
        }
    }

    // Seed every accumulator from the first nonzero factor, including products with a zero right value.
    // The full 128-bit product fits exactly. Its high word supplies the sign extension into bits 128..159.
    private static void initializeExactSums(final long factor, final long[] right, final long[] lo, final long[] hi, final int[] carry, final int fromColumn,
            final int width) {
        for (int j = 0; j < width; j++) {
            final long value = right[fromColumn + j];
            final long high = Math.multiplyHigh(factor, value);
            lo[j] = factor * value;
            hi[j] = high;
            carry[j] = (int) (high >> 63);
        }
    }

    /**
     * Accumulates one left-hand row's exact mathematical dot products across all {@code resultColumnCount}
     * columns into the 160-bit signed two's-complement accumulators {@code (lo, hi, carry)}.
     *
     * <p>Each running sum represents {@code (lo[j] mod 2^64) + (hi[j] mod 2^64) * 2^64 + carry[j] * 2^128}.
     * Because {@code innerCount <= Integer.MAX_VALUE < 2^31} and each {@code long * long} product has
     * magnitude at most {@code 2^126}, the magnitude of any partial or final sum is strictly less than
     * {@code 2^157 < 2^159} and never overflows 160-bit signed two's-complement.</p>
     *
     * @param leftRow the left-hand row
     * @param rightRows the right-hand matrix rows
     * @param lo low 64 bits of each 160-bit accumulator, overwritten
     * @param hi middle 64 bits of each 160-bit accumulator, overwritten
     * @param carry signed top 32 bits of each 160-bit accumulator, overwritten
     * @param firstNonZero the first nonzero index in {@code leftRow}
     * @param innerCount the shared inner dimension
     * @param resultColumnCount the number of result columns
     */
    private static void accumulateExactRow(final long[] leftRow, final long[][] rightRows, final long[] lo, final long[] hi, final int[] carry,
            final int firstNonZero, final int innerCount, final int resultColumnCount) {
        initializeExactSums(leftRow[firstNonZero], rightRows[firstNonZero], lo, hi, carry, 0, resultColumnCount);

        for (int k = firstNonZero + 1; k < innerCount; k++) {
            final long aik = leftRow[k];

            if (aik == 0L) {
                continue;
            }

            final long[] rightRow = rightRows[k];

            for (int j = 0; j < resultColumnCount; j++) {
                final long bkj = rightRow[j];

                if (bkj == 0L) {
                    continue;
                }

                // Exact 128-bit signed product sign-extended to 160 bits: works for Long.MIN_VALUE * Long.MIN_VALUE
                // (prodHi = 0x4000_0000_0000_0000L, prodLo = 0L) and Long.MIN_VALUE * -1 (prodHi = 0L, prodLo = Long.MIN_VALUE).
                final long prodLo = aik * bkj;
                final long prodHi = Math.multiplyHigh(aik, bkj);
                final int prodSign = (int) (prodHi >> 63);

                final long prevLo = lo[j];
                final long newLo = prevLo + prodLo;
                // Unsigned carry out of bit 63: ((x & y) | ((x | y) & ~(x + y))) >>> 63
                final long carry0 = (((prevLo & prodLo) | ((prevLo | prodLo) & ~newLo)) >>> 63);
                final long prevHi = hi[j];
                final long sumHi1 = prevHi + prodHi;
                final long carry1 = (((prevHi & prodHi) | ((prevHi | prodHi) & ~sumHi1)) >>> 63);
                final long newHi = sumHi1 + carry0;
                // carry0 is in {0, 1} (MSB == 0), so unsigned wrap occurs iff MSB(sumHi1) == 1 && MSB(newHi) == 0.
                final long carry2 = (sumHi1 & ~newHi) >>> 63;

                lo[j] = newLo;
                hi[j] = newHi;
                carry[j] += prodSign + (int) (carry1 + carry2);
            }
        }
    }

    /**
     * Accumulates one left-hand row's exact mathematical dot products for column band
     * {@code [fromColumnIndex, fromColumnIndex + bandWidth)} into 160-bit accumulators {@code (lo, hi, carry)}.
     * The first nonzero left factor overwrites the scratch values from the previous band.
     * Reading each right row directly at its column offset avoids a copy even for a narrow final band.
     *
     * @param leftRow the left-hand row
     * @param rightRows the right-hand matrix rows
     * @param lo low 64 bits of each band accumulator, overwritten
     * @param hi middle 64 bits of each band accumulator, overwritten
     * @param carry signed top 32 bits of each band accumulator, overwritten
     * @param firstNonZero the first nonzero index in the left row
     * @param fromColumnIndex starting column index of the band
     * @param bandWidth number of columns in the band
     */
    private static void accumulateExactRowBand(final long[] leftRow, final long[][] rightRows, final long[] lo, final long[] hi, final int[] carry,
            final int firstNonZero, final int fromColumnIndex, final int bandWidth) {
        initializeExactSums(leftRow[firstNonZero], rightRows[firstNonZero], lo, hi, carry, fromColumnIndex, bandWidth);

        for (int k = firstNonZero + 1; k < leftRow.length; k++) {
            final long aik = leftRow[k];

            if (aik == 0L) {
                continue;
            }

            final long[] rightRow = rightRows[k];

            for (int b = 0; b < bandWidth; b++) {
                final long bkj = rightRow[fromColumnIndex + b];

                if (bkj == 0L) {
                    continue;
                }

                final long prodLo = aik * bkj;
                final long prodHi = Math.multiplyHigh(aik, bkj);
                final int prodSign = (int) (prodHi >> 63);

                final long prevLo = lo[b];
                final long newLo = prevLo + prodLo;
                final long carry0 = (((prevLo & prodLo) | ((prevLo | prodLo) & ~newLo)) >>> 63);
                final long prevHi = hi[b];
                final long sumHi1 = prevHi + prodHi;
                final long carry1 = (((prevHi & prodHi) | ((prevHi | prodHi) & ~sumHi1)) >>> 63);
                final long newHi = sumHi1 + carry0;
                // carry0 is in {0, 1} (MSB == 0), so unsigned wrap occurs iff MSB(sumHi1) == 1 && MSB(newHi) == 0.
                final long carry2 = (sumHi1 & ~newHi) >>> 63;

                lo[b] = newLo;
                hi[b] = newHi;
                carry[b] += prodSign + (int) (carry1 + carry2);
            }
        }
    }

    /**
     * Accumulates the same dot products as {@link #accumulateExactRowBand} into 128-bit accumulators {@code (lo, hi)}.
     * The caller has checked that they cannot wrap. Without the third word, the loop takes about half the time.
     *
     * @param leftRow the left-hand row
     * @param rightRows the right-hand matrix rows
     * @param lo low 64 bits of each accumulator, overwritten
     * @param hi high 64 bits of each accumulator, overwritten
     * @param rightSlice a buffer of at least {@code bandWidth} elements for one right-hand row's slice, unless
     *        {@code fromColumnIndex} is {@code 0}
     * @param firstNonZero the first nonzero index in the left row
     * @param fromColumnIndex starting column index of the band
     * @param bandWidth number of columns in the band
     */
    private static void accumulateExactRow128(final long[] leftRow, final long[][] rightRows, final long[] lo, final long[] hi, final long[] rightSlice,
            final int firstNonZero, final int fromColumnIndex, final int bandWidth) {
        final long firstFactor = leftRow[firstNonZero];
        final long[] firstRightRow = rightRows[firstNonZero];

        for (int b = 0; b < bandWidth; b++) {
            final long bkj = firstRightRow[fromColumnIndex + b];
            lo[b] = firstFactor * bkj;
            hi[b] = Math.multiplyHigh(firstFactor, bkj);
        }

        for (int k = firstNonZero + 1; k < leftRow.length; k++) {
            final long aik = leftRow[k];

            if (aik == 0L) {
                continue;
            }

            final long[] rightRow;

            if (fromColumnIndex == 0) {
                rightRow = rightRows[k];
            } else {
                System.arraycopy(rightRows[k], fromColumnIndex, rightSlice, 0, bandWidth);
                rightRow = rightSlice;
            }

            for (int b = 0; b < bandWidth; b++) {
                final long bkj = rightRow[b];

                if (bkj == 0L) {
                    continue;
                }

                final long prodLo = aik * bkj;
                final long prevLo = lo[b];
                final long newLo = prevLo + prodLo;

                lo[b] = newLo;
                hi[b] += Math.multiplyHigh(aik, bkj) + (((prevLo & prodLo) | ((prevLo | prodLo) & ~newLo)) >>> 63);
            }
        }
    }

    /**
     * Returns a {@code Matrix<Long>} containing the boxed values of this matrix.
     * The conversion preserves both dimensions and may run in parallel.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix primitive = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * Matrix<Long> boxed = primitive.boxed();
     * boxed.get(0, 1);                        // returns Long 2
     * boxed.get(1, 0);                        // returns Long 3
     *
     * LongMatrix.unbox(primitive.boxed()).equals(primitive); // returns true (round-trip)
     * LongMatrix.empty().boxed().isEmpty();                  // returns true
     * }</pre>
     *
     * @return a new {@code Matrix<Long>} with independent rows and the same shape and values,
     *         retaining {@code Long.class} as its element type even when empty
     * @see #unbox(Matrix)
     */
    public Matrix<Long> boxed() {
        final Long[][] result = new Long[rowCount][];

        if (!isEmpty() && Matrices.shouldRunInParallel(this, elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
            for (int i = 0; i < rowCount; i++) {
                result[i] = new Long[columnCount];
            }

            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] sourceRow = a[i];
                    final Long[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = sourceRow[j]; // NOSONAR
                    }
                }
            });
        } else if (columnCount == 1) {
            for (int i = 0; i < rowCount; i++) {
                result[i] = new Long[] { a[i][0] };
            }
        } else {
            for (int i = 0; i < rowCount; i++) {
                final long[] sourceRow = a[i];
                final Long[] resultRow = new Long[columnCount];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = sourceRow[j]; // NOSONAR
                }

                result[i] = resultRow;
            }
        }

        return Matrix.newResult(result, null, columnCount);
    }

    /**
     * Converts each cell to {@code int} and returns the result in an {@link IntMatrix}.
     * Java's narrowing conversion retains the low 32 bits. Values outside the {@code int} range
     * wrap modulo 2<sup>32</sup> and can change sign. For example, {@code (int) Long.MAX_VALUE}
     * is {@code -1}. Use {@code mapToInt(Math::toIntExact)} to reject values outside
     * the {@code int} range with {@link ArithmeticException}.
     *
     * <p>The conversion preserves both dimensions and may run in parallel.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix longMatrix = LongMatrix.wrap(new long[][] {{1L, 2L}});
     * IntMatrix intMatrix = longMatrix.toIntMatrix();
     * intMatrix.get(0, 0);                    // returns 1
     * intMatrix.get(0, 1);                    // returns 2
     *
     * LongMatrix max = LongMatrix.wrap(new long[][] {{Long.MAX_VALUE}});
     * max.toIntMatrix().get(0, 0);                // returns -1 (narrowing keeps low 32 bits)
     * max.mapToInt(Math::toIntExact);             // throws ArithmeticException
     * LongMatrix.empty().toIntMatrix().isEmpty(); // returns true
     * }</pre>
     *
     * @return a matrix with the same shape and independent rows, or {@link IntMatrix#empty()} for a {@code 0 x 0} input
     * @see #mapToInt(Throwables.LongToIntFunction)
     * @see #toFloatMatrix()
     * @see #toDoubleMatrix()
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
                    final long[] sourceRow = a[i];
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
                final long[] sourceRow = a[i];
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
     * Converts each cell to {@code float} and returns the result in a {@link FloatMatrix}.
     * A {@code float} has 24 bits of significand precision. Integers with magnitude greater than
     * 2<sup>24</sup> may round to the nearest representable value. For example,
     * {@code Long.MAX_VALUE} rounds to 2<sup>63</sup>. All {@code long} values are within the finite
     * range of {@code float}.
     *
     * <p>The conversion preserves both dimensions and may run in parallel.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix longMatrix = LongMatrix.wrap(new long[][] {{1L, 2L}});
     * FloatMatrix floatMatrix = longMatrix.toFloatMatrix();
     * floatMatrix.get(0, 0);                  // returns 1.0f
     * floatMatrix.get(0, 1);                  // returns 2.0f
     *
     * LongMatrix big = LongMatrix.wrap(new long[][] {{16_777_217L}});
     * big.toFloatMatrix().get(0, 0);                // returns 1.6777216E7f (precision lost beyond 2^24)
     * LongMatrix.empty().toFloatMatrix().isEmpty(); // returns true
     * }</pre>
     *
     * @return a matrix with the same shape and independent rows, or {@link FloatMatrix#empty()} for a {@code 0 x 0} input
     * @see #toIntMatrix()
     * @see #toDoubleMatrix()
     * @see FloatMatrix#from(long[]...)
     */
    public FloatMatrix toFloatMatrix() {
        return FloatMatrix.fromRows(a, columnCount);
    }

    /**
     * Converts each cell to {@code double} and returns the result in a {@link DoubleMatrix}.
     * A {@code double} has 53 bits of significand precision. Integers with magnitude greater than
     * 2<sup>53</sup> may round to the nearest representable value. For example,
     * {@code Long.MAX_VALUE} rounds to 2<sup>63</sup>. All {@code long} values are within the finite
     * range of {@code double}.
     *
     * <p>The conversion preserves both dimensions and may run in parallel.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix longMatrix = LongMatrix.wrap(new long[][] {{1L, 2L}});
     * DoubleMatrix doubleMatrix = longMatrix.toDoubleMatrix();
     * doubleMatrix.get(0, 0);                 // returns 1.0
     * doubleMatrix.get(0, 1);                 // returns 2.0
     *
     * LongMatrix max = LongMatrix.wrap(new long[][] {{Long.MAX_VALUE}});
     * max.toDoubleMatrix().get(0, 0);                // returns 9.223372036854776E18 (precision lost beyond 2^53)
     * LongMatrix.empty().toDoubleMatrix().isEmpty(); // returns true
     * }</pre>
     *
     * @return a matrix with the same shape and independent rows, or {@link DoubleMatrix#empty()} for a {@code 0 x 0} input
     * @see #mapToDouble(Throwables.LongToDoubleFunction)
     * @see #toIntMatrix()
     * @see #toFloatMatrix()
     * @see DoubleMatrix#from(long[]...)
     */
    public DoubleMatrix toDoubleMatrix() {
        return DoubleMatrix.fromRows(a, columnCount);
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
     * LongMatrix a = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * LongMatrix b = LongMatrix.wrap(new long[][] {{5L, 6L}, {7L, 8L}});
     *
     * LongMatrix product = a.zipWith(b, (x, y) -> x * y);
     * product.get(0, 1);                      // returns 12L -> [[5, 12], [21, 32]]
     *
     * LongMatrix max = a.zipWith(b, Math::max);
     * max.get(0, 0);                          // returns 5L -> [[5, 6], [7, 8]]
     *
     * LongMatrix wrongShape = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}});
     * a.zipWith(wrongShape, (x, y) -> x + y);                               // throws IllegalArgumentException (different shapes)
     * a.zipWith(b, (Throwables.LongBinaryOperator<RuntimeException>) null); // throws IllegalArgumentException (null function)
     * }</pre>
     *
     * @param <E> the type of exception the zip function may throw
     * @param other the second matrix
     * @param zipFunction the function to apply to corresponding values
     * @return a matrix of the combined values with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if an input matrix or {@code zipFunction} is {@code null} or the shapes differ
     * @throws E if {@code zipFunction} throws while combining values
     * @see #zipWith(LongMatrix, LongMatrix, Throwables.LongTernaryOperator)
     * @see #add(LongMatrix)
     * @see #subtract(LongMatrix)
     * @see #matrixMultiply(LongMatrix)
     */
    public <E extends Exception> LongMatrix zipWith(final LongMatrix other, final Throwables.LongBinaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        checkZipShape(other);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final long[][] rows = a;
        final long[][] b = other.a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final long[][] result = new long[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] row = rows[i];
                    final long[] otherRow = b[i];
                    final long first = zipFunction.applyAsLong(row[fromCol], otherRow[fromCol]);
                    final long[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, long[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsLong(row[j], otherRow[j]);
                    }
                }
            });
            return wrapResult(result, cols);
        }

        long[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final long[] row = rows[i];
            final long[] otherRow = b[i];
            final long first = zipFunction.applyAsLong(row[0], otherRow[0]);
            if (result == null) {
                result = new long[rowCount][];
            }

            final long[] resultRow = new long[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = zipFunction.applyAsLong(row[j], otherRow[j]);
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
     * LongMatrix a = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * LongMatrix b = LongMatrix.wrap(new long[][] {{5L, 6L}, {7L, 8L}});
     * LongMatrix c = LongMatrix.wrap(new long[][] {{9L, 10L}, {11L, 12L}});
     *
     * LongMatrix sum = a.zipWith(b, c, (x, y, z) -> x + y + z);
     * sum.get(0, 0);                          // returns 15L -> [[15, 18], [21, 24]]
     *
     * LongMatrix weighted = a.zipWith(b, c, (x, y, z) -> x * 2 + y * 3 + z * 5);
     * weighted.get(0, 0);                     // returns 62L -> [[62, 72], [82, 92]]
     *
     * LongMatrix wrongShape = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}});
     * a.zipWith(wrongShape, c, (x, y, z) -> x);                                 // throws IllegalArgumentException (different shapes)
     * a.zipWith(b, c, (Throwables.LongTernaryOperator<RuntimeException>) null); // throws IllegalArgumentException (null function)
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
     * @see #zipWith(LongMatrix, Throwables.LongBinaryOperator)
     */
    public <E extends Exception> LongMatrix zipWith(final LongMatrix other, final LongMatrix third, final Throwables.LongTernaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        checkZipShape(other, third);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final long[][] rows = a;
        final long[][] b = other.a;
        final long[][] c = third.a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final long[][] result = new long[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] row = rows[i];
                    final long[] otherRow = b[i];
                    final long[] thirdRow = c[i];
                    final long first = zipFunction.applyAsLong(row[fromCol], otherRow[fromCol], thirdRow[fromCol]);
                    final long[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, long[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsLong(row[j], otherRow[j], thirdRow[j]);
                    }
                }
            });
            return wrapResult(result, cols);
        }

        long[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final long[] row = rows[i];
            final long[] otherRow = b[i];
            final long[] thirdRow = c[i];
            final long first = zipFunction.applyAsLong(row[0], otherRow[0], thirdRow[0]);
            if (result == null) {
                result = new long[rowCount][];
            }

            final long[] resultRow = new long[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = zipFunction.applyAsLong(row[j], otherRow[j], thirdRow[j]);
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}, {7L, 8L, 9L}});
     * matrix.mainDiagonalStream().toArray();  // returns [1, 5, 9]
     * matrix.mainDiagonalStream().sum();      // returns 15L
     *
     * LongMatrix.empty().mainDiagonalStream().count(); // returns 0 (empty stream)
     * LongMatrix rectangular = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * rectangular.mainDiagonalStream().toArray(); // returns [1, 5]
     * }</pre>
     *
     * @return a stream of {@code min(rowCount, columnCount)} elements, empty if either dimension is zero
     * @see #mainDiagonalCopy()
     * @see #mainDiagonalPoints()
     */
    @Override
    public LongStream mainDiagonalStream() {
        return isEmpty() ? LongStream.empty() : lineStream(a, diagonalLength(), 0, 1);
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}, {7L, 8L, 9L}});
     * matrix.antiDiagonalStream().toArray();  // returns [3, 5, 7]
     * matrix.antiDiagonalStream().sum();      // returns 15L
     *
     * LongMatrix.empty().antiDiagonalStream().count(); // returns 0 (empty stream)
     * LongMatrix rectangular = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * rectangular.antiDiagonalStream().toArray(); // returns [3, 5]
     * }</pre>
     *
     * @return a stream of {@code min(rowCount, columnCount)} elements, empty if either dimension is zero
     * @see #antiDiagonalCopy()
     * @see #antiDiagonalPoints()
     */
    @Override
    public LongStream antiDiagonalStream() {
        return isEmpty() ? LongStream.empty() : lineStream(a, diagonalLength(), columnCount - 1, -1);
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
    private static LongStream lineStream(final long[][] backingRows, final int end, final int firstColumn, final int columnStep) {
        return LongStream.of(new RowsBackedLongIterator(backingRows) {
            private int cursor;

            private int columnAt(final int row) {
                return firstColumn + row * columnStep;
            }

            @Override
            public boolean hasNext() {
                return cursor < end;
            }

            @Override
            public long nextLong() throws NoSuchElementException {
                if (cursor >= end) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int row = cursor++;
                final long value = rows[row][columnAt(row)];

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
            public long[] toArray() {
                final long[] result = new long[end - cursor];
                final long[][] data = rows;

                for (int i = 0, row = cursor; row < end; i++, row++) {
                    result[i] = data[row][columnAt(row)];
                }

                cursor = end;
                rows = null;
                return result;
            }

            @Override
            public LongList toList() {
                return LongList.of(toArray());
            }
        });
    }

    /**
     * Returns a stream of all elements in row-major order.
     * The stream visits rows from top to bottom and reads each row from left to right.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     *
     * <p>Calling {@code toArray()} or {@code toLongList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.
     * The boxed {@code toList()} collects values incrementally and does not perform this size check.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.rowMajorStream().toArray();    // returns [1, 2, 3, 4]
     * matrix.rowMajorStream().sum();        // returns 10L
     *
     * LongMatrix.empty().rowMajorStream().count();               // returns 0 (empty stream)
     * LongMatrix.wrap(new long[][] {{7L}}).rowMajorStream().sum(); // returns 7L (single element)
     * }</pre>
     *
     * @return a stream of the elements, empty if the matrix is empty
     * @see #rowMajorStream(int, int)
     * @see #rowStreams()
     * @see #rowMajorPoints()
     */
    @Override
    public LongStream rowMajorStream() {
        return rowMajorStream(0, rowCount);
    }

    /**
     * Returns a stream of elements from the rows in {@code [fromRowIndex, toRowIndex)} in row-major order.
     * The stream visits rows from top to bottom and reads each row from left to right.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     *
     * <p>Calling {@code toArray()} or {@code toLongList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.
     * The boxed {@code toList()} collects values incrementally and does not perform this size check.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}, {5L, 6L}});
     * matrix.rowMajorStream(1, 3).toArray(); // returns [3, 4, 5, 6]
     * matrix.rowMajorStream(0, 2).toArray(); // returns [1, 2, 3, 4]
     *
     * matrix.rowMajorStream(1, 1).count();  // returns 0 (empty range)
     * matrix.rowMajorStream(0, 5);          // throws IndexOutOfBoundsException (toRowIndex > rowCount)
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
    public LongStream rowMajorStream(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex || isEmpty()) {
            return LongStream.empty();
        }

        return LongStream.of(rowMajorIterator(a, fromRowIndex, toRowIndex, columnCount));
    }

    /**
     * Creates a static row-major iterator that captures only the backing row array (never
     * {@code LongMatrix.this}) and releases it upon exhaustion.
     *
     * @param backingRows the matrix's backing rows array
     * @param fromRowIndex the starting row index (inclusive)
     * @param toRowIndex the ending row index (exclusive)
     * @param columnCount the matrix's column count
     * @return a {@link LongIteratorEx} traversing rows {@code [fromRowIndex, toRowIndex)} in row-major order
     */
    private static LongIteratorEx rowMajorIterator(final long[][] backingRows, final int fromRowIndex, final int toRowIndex, final int columnCount) {
        return new RowsBackedLongIterator(backingRows) {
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
            public long nextLong() throws NoSuchElementException {
                if (i >= toRowIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final long result = rows[i][j++];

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
            public long[] toArray() throws IllegalStateException {
                // count() is terminal and consumes the iterator, so sizing must not call it.
                final int len = toArrayLength((long) (toRowIndex - i) * columnCount - j);
                final long[] result = len == 0 ? new long[0] : copyRowMajor(rows, i, j, len);
                i = toRowIndex;
                j = 0;
                rows = null;
                return result;
            }

            @Override
            public LongList toList() {
                return LongList.of(toArray());
            }
        };
    }

    /**
     * Returns a stream of all elements in column-major order.
     * The stream visits columns from left to right and reads each column from top to bottom.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     *
     * <p>Calling {@code toArray()} or {@code toLongList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.
     * The boxed {@code toList()} collects values incrementally and does not perform this size check.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.columnMajorStream().toArray();      // returns [1, 3, 2, 4] (column-major)
     * matrix.columnMajorStream().sum();          // returns 10L
     *
     * LongMatrix.empty().columnMajorStream().count();               // returns 0 (empty stream)
     * LongMatrix.wrap(new long[][] {{7L}}).columnMajorStream().sum(); // returns 7L (single element)
     * }</pre>
     *
     * @return a stream of the elements, empty if the matrix is empty
     * @see #columnMajorStream(int, int)
     * @see #columnStreams()
     * @see #columnMajorPoints()
     */
    @Override
    public LongStream columnMajorStream() {
        return columnMajorStream(0, columnCount);
    }

    /**
     * Returns a stream of elements from the columns in {@code [fromColumnIndex, toColumnIndex)} in column-major order.
     * The stream visits columns from left to right and reads each column from top to bottom.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     *
     * <p>Calling {@code toArray()} or {@code toLongList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.
     * The boxed {@code toList()} collects values incrementally and does not perform this size check.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * matrix.columnMajorStream(1, 3).toArray();  // returns [2, 5, 3, 6]
     * matrix.columnMajorStream(0, 2).toArray();  // returns [1, 4, 2, 5]
     *
     * matrix.columnMajorStream(1, 1).count();    // returns 0 (empty range)
     * matrix.columnMajorStream(0, 5);            // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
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
    public LongStream columnMajorStream(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex || isEmpty()) {
            return LongStream.empty();
        }

        return LongStream.of(columnMajorIterator(a, rowCount, fromColumnIndex, toColumnIndex));
    }

    /**
     * Creates a static column-major iterator that captures only the backing row array (never
     * {@code LongMatrix.this}) and releases it upon exhaustion.
     *
     * @param backingRows the matrix's backing rows array
     * @param rowCount the matrix's row count
     * @param fromColumnIndex the starting column index (inclusive)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a {@link LongIteratorEx} traversing columns {@code [fromColumnIndex, toColumnIndex)} in column-major order
     */
    private static LongIteratorEx columnMajorIterator(final long[][] backingRows, final int rowCount, final int fromColumnIndex, final int toColumnIndex) {
        return new RowsBackedLongIterator(backingRows) {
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
            public long nextLong() throws NoSuchElementException {
                if (j >= toColumnIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final long result = rows[i++][j];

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
            public long[] toArray() throws IllegalStateException {
                // count() is terminal and consumes the iterator, so sizing must not call it.
                final int len = toArrayLength((long) (toColumnIndex - j) * rowCount - i);
                final long[] c = new long[len];

                if (len == 0) {
                    return c;
                }

                final long[][] backing = rows;
                int k = 0;
                int row = i;
                int startCol = j;

                if (row > 0) {
                    // Drain the partially consumed first column before tiling remaining full columns.
                    for (; row < rowCount; row++) {
                        c[k++] = backing[row][startCol];
                    }

                    startCol++;
                }

                final int fullCols = toColumnIndex - startCol;

                if (shouldTileTranspose(rowCount, fullCols)) {
                    // Cache-blocked 32x32 tiling with col outer and row inner keeps output writes contiguous
                    // (stride 1), avoiding power-of-2 set-associative cache thrashing on tall matrices.
                    for (int colBlock = startCol; colBlock < toColumnIndex;) {
                        final int colLimit = toColumnIndex - colBlock > TRANSPOSE_TILE_SIZE ? colBlock + TRANSPOSE_TILE_SIZE : toColumnIndex;

                        for (int rowBlock = 0; rowBlock < rowCount;) {
                            final int rowLimit = rowCount - rowBlock > TRANSPOSE_TILE_SIZE ? rowBlock + TRANSPOSE_TILE_SIZE : rowCount;

                            for (int col = colBlock; col < colLimit; col++) {
                                int dst = k + (col - startCol) * rowCount + rowBlock;

                                for (int r = rowBlock; r < rowLimit; r++) {
                                    c[dst++] = backing[r][col];
                                }
                            }

                            rowBlock = rowLimit;
                        }

                        colBlock = colLimit;
                    }
                } else if (rowCount == 1) {
                    System.arraycopy(backing[0], startCol, c, k, fullCols);
                } else {
                    for (int col = startCol; col < toColumnIndex; col++) {
                        for (int r = 0; r < rowCount; r++) {
                            c[k++] = backing[r][col];
                        }
                    }
                }

                i = 0;
                j = toColumnIndex;
                rows = null;

                return c;
            }

            @Override
            public LongList toList() {
                return LongList.of(toArray());
            }
        };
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}, {5L, 6L}});
     * matrix.rowStreams().count();            // returns 3 (one stream per row)
     * matrix.rowStreams()
     *     .mapToLong(row -> row.sum())
     *     .toArray();                         // returns [3, 7, 11]
     *
     * LongMatrix.empty().rowStreams().count();                     // returns 0 (no rows)
     * LongMatrix.wrap(new long[][] {{7L, 8L}}).rowStreams().count(); // returns 1 (single row)
     * }</pre>
     *
     * @return one stream per row, with empty inner streams when there are no columns
     * @see #rowMajorStream(int, int)
     * @see #rowStreams(int, int)
     * @see #rowPoints()
     */
    @Override
    public Stream<LongStream> rowStreams() {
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}, {5L, 6L}});
     * matrix.rowStreams(1, 3).count();        // returns 2 (rows 1 and 2)
     * matrix.rowStreams(0, 2)
     *     .mapToLong(row -> row.max().orElse(0))
     *     .toArray();                         // returns [2, 4]
     *
     * matrix.rowStreams(1, 1).count();        // returns 0 (empty range)
     * matrix.rowStreams(0, 5);                // throws IndexOutOfBoundsException (toRowIndex > rowCount)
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
    public Stream<LongStream> rowStreams(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex) {
            return Stream.empty();
        }

        if (columnCount == 0) {
            return emptyInnerStreams(toRowIndex - fromRowIndex, LongStream::empty);
        }

        return IndexedStreamIterator.stream(a, fromRowIndex, toRowIndex, (rows, index) -> LongStream.of(rows[index]));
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * matrix.columnStreams().count();         // returns 3 (one stream per column)
     * matrix.columnStreams()
     *     .mapToLong(col -> col.sum())
     *     .toArray();                         // returns [5, 7, 9]
     *
     * LongMatrix.empty().columnStreams().count();                       // returns 0 (no columns)
     * LongMatrix.wrap(new long[][] {{7L}, {8L}}).columnStreams().count(); // returns 1 (single column)
     * }</pre>
     *
     * @return one stream per column, with empty inner streams when there are no rows
     * @see #columnMajorStream(int, int)
     * @see #columnStreams(int, int)
     * @see #columnPoints()
     */
    @Override
    public Stream<LongStream> columnStreams() {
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * matrix.columnStreams(1, 3).count();     // returns 2 (columns 1 and 2)
     * matrix.columnStreams(0, 2)
     *     .mapToLong(col -> col.sum())
     *     .toArray();                         // returns [5, 7]
     *
     * matrix.columnStreams(1, 1).count();     // returns 0 (empty range)
     * matrix.columnStreams(0, 5);             // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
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
    public Stream<LongStream> columnStreams(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex) {
            return Stream.empty();
        }

        if (rowCount == 0) {
            return emptyInnerStreams(toColumnIndex - fromColumnIndex, LongStream::empty);
        }

        return IndexedStreamIterator.stream(a, fromColumnIndex, toColumnIndex, (rows, index) -> lineStream(rows, rows.length, index, 0));
    }

    @Override
    int elementBytes() {
        return Long.BYTES;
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
    int length(final long[] row) {
        return row == null ? 0 : row.length;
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     *
     * java.util.concurrent.atomic.AtomicLong sum = new java.util.concurrent.atomic.AtomicLong();
     * matrix.forEach(sum::addAndGet);
     * sum.get();                              // 10L (sum of all elements)
     *
     * java.util.concurrent.atomic.AtomicInteger count = new java.util.concurrent.atomic.AtomicInteger();
     * matrix.forEach(value -> count.incrementAndGet());
     * count.get();                            // 4 (number of elements)
     *
     * java.util.concurrent.atomic.AtomicLong emptySum = new java.util.concurrent.atomic.AtomicLong();
     * LongMatrix.empty().forEach(emptySum::addAndGet);
     * emptySum.get();                                                   // 0L (no elements visited)
     * matrix.forEach((Throwables.LongConsumer<RuntimeException>) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception the action may throw
     * @param action the action to perform for each cell
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a cell
     * @see #forEach(int, int, int, int, Throwables.LongConsumer)
     * @see #map(Throwables.LongUnaryOperator)
     * @see #updateAll(Throwables.LongUnaryOperator)
     */
    public <E extends Exception> void forEach(final Throwables.LongConsumer<E> action) throws IllegalArgumentException, E {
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}, {7L, 8L, 9L}});
     *
     * java.util.concurrent.atomic.AtomicLong center = new java.util.concurrent.atomic.AtomicLong();
     * matrix.forEach(1, 2, 1, 2, center::set);
     * long centerValue = center.get();         // 5L (center element only)
     *
     * java.util.concurrent.atomic.AtomicLong subSum = new java.util.concurrent.atomic.AtomicLong();
     * matrix.forEach(0, 2, 1, 3, subSum::addAndGet);
     * long selectedSum = subSum.get();         // 16L (2 + 3 + 5 + 6)
     *
     * matrix.forEach(0, 5, 0, 3, value -> { });                                     // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * matrix.forEach(0, 2, 0, 2, (Throwables.LongConsumer<RuntimeException>) null); // throws IllegalArgumentException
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
     * @see #forEach(Throwables.LongConsumer)
     */
    public <E extends Exception> void forEach(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex,
            final Throwables.LongConsumer<E> action) throws IndexOutOfBoundsException, IllegalArgumentException, E {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);
        N.checkArgNotNull(action, cs.action);

        if (fromRowIndex == toRowIndex || fromColumnIndex == toColumnIndex) {
            return;
        }

        if (Matrices.shouldRunInParallel(this, ((long) (toRowIndex - fromRowIndex)) * (toColumnIndex - fromColumnIndex))) {
            Matrices.forEachCallbackBlock(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, Long.BYTES, 1, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] currentRow = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        action.accept(currentRow[j]);
                    }
                }
            });
        } else {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final long[] currentRow = a[i];

                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    action.accept(currentRow[j]);
                }
            }
        }
    }

    /**
     * Renders this matrix as a multi-line string (one row per line, e.g. {@code "[1, 2]\n[3, 4]"}); a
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
     * Changing a cell can change the hash code.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix1 = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * LongMatrix matrix2 = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * boolean sameHash = matrix1.hashCode() == matrix2.hashCode(); // true (equal content)
     *
     * LongMatrix different = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 5L}});
     * boolean sameHashForDifferentContent = matrix1.hashCode() == different.hashCode(); // false for these values
     * LongMatrix.empty().hashCode();                                                    // returns a stable hash for the empty matrix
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
            return emptyRowsHashCode(rowCount);
        }

        int result = 1;

        for (final long[] row : a) {
            result = 31 * result + java.util.Arrays.hashCode(row);
        }

        return result;
    }

    /**
     * Compares this matrix with the specified object by type, shape and cell values.
     * Only another {@code LongMatrix} with the same dimensions and equal corresponding cells
     * can be equal to this matrix. Both dimensions matter even when the matrices are empty.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix m1 = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * LongMatrix m2 = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * m1.equals(m2);                          // returns true (same shape and elements)
     *
     * LongMatrix m3 = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 5L}});
     * m1.equals(m3);                          // returns false (different element)
     * m1.equals(null);                        // returns false
     * m1.equals("not a matrix");              // returns false (different type)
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

        if (obj instanceof final LongMatrix another) {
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.toString();                      // returns "[[1, 2], [3, 4]]"
     *
     * LongMatrix single = LongMatrix.wrap(new long[][] {{7L}});
     * single.toString();                     // returns "[[7]]"
     * LongMatrix.empty().toString();         // returns "[]"
     * LongMatrix.wrap(new long[2][0]).toString(); // returns "[[], []]"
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
    private abstract static class RowsBackedLongIterator extends LongIteratorEx {
        /** The backing rows, or {@code null} once the iterator no longer needs them. */
        long[][] rows;

        RowsBackedLongIterator(final long[][] rows) {
            this.rows = rows;
        }
    }
}
