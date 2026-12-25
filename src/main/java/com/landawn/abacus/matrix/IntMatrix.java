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
import java.util.random.RandomGenerator;

import com.landawn.abacus.util.Array;
import com.landawn.abacus.util.Arrays;
import com.landawn.abacus.util.IntList;
import com.landawn.abacus.util.InternalUtil;
import com.landawn.abacus.util.N;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.u.OptionalInt;
import com.landawn.abacus.util.stream.IntIteratorEx;
import com.landawn.abacus.util.stream.IntStream;
import com.landawn.abacus.util.stream.Stream;

/**
 * A mutable, rectangular matrix of {@code int} values with {@code int[][]} storage.
 *
 * <h2>Storage and shape</h2>
 *
 * <p>The constructor and {@link #wrap(int[]...)} require distinct, non-null rows of equal
 * length. They copy the outer array and share the rows. Cell changes are visible in both
 * directions. Replacing a row in the caller's outer array leaves the matrix unchanged.
 * {@link #copyOf(int[]...)} copies each row separately, even when a row appears more than once.</p>
 *
 * <p>Row and column indexes start at zero. Row and column ranges include the start and
 * exclude the end. {@link #rowView(int)} shares a row with the matrix.
 * {@link #rowCopy(int)} and {@link #columnCopy(int)} return independent arrays.</p>
 *
 * <p>{@link #resize(int, int)} and {@link #reshapeAndPad(int, int)} fill new cells with
 * {@code 0}. {@link #reshape(int, int)} preserves the cell count.</p>
 *
 * <p>Maps and conversions allocate independent rows and preserve both dimensions, including
 * {@code 0 x N} and {@code N x 0}. A {@code 0 x 0} primitive result uses the result type's
 * shared empty instance, such as {@link #empty()} for this type.</p>
 *
 * <h2>Arithmetic and reductions</h2>
 *
 * <p>{@link #add(IntMatrix)} and {@link #subtract(IntMatrix)} operate cell by cell.
 * {@link #matrixMultiply(IntMatrix)} computes row-by-column dot products. Results wrap
 * modulo 2<sup>32</sup> in the signed {@code int} range. The corresponding
 * {@link #addExact(IntMatrix)}, {@link #subtractExact(IntMatrix)} and
 * {@link #matrixMultiplyExact(IntMatrix)} methods throw {@link ArithmeticException}
 * if a finished result cell is outside that range.</p>
 *
 * <p>{@link #addWidened(IntMatrix)} and {@link #subtractWidened(IntMatrix)} return exact results
 * in a {@link LongMatrix}. Each individual product in {@link #matrixMultiplyWidened(IntMatrix)}
 * fits in a {@code long}, but the sum can still wrap. {@link #matrixMultiplyWidenedExact(IntMatrix)}
 * checks each completed dot product against the {@code long} range.</p>
 *
 * <p>{@code rowMajorStream().sum()} throws {@link ArithmeticException} if the final total
 * falls outside the {@code int} range. {@code rowMajorStream().asLongStream().sum()} computes
 * a {@code long} total that wraps on overflow.
 * Use {@link #rowStreams()} and {@link #columnStreams()} for per-row and per-column reductions.</p>
 *
 * <h2>Conversions</h2>
 *
 * <p>{@link #boxed()} returns a {@code Matrix<Integer>}. {@link #unbox(Matrix)} converts
 * {@code null} cells to {@code 0}. {@link #mapToObj(Throwables.IntFunction, Class)}
 * maps cells to a reference type. Both {@code boxed()} and {@code mapToObj} retain the
 * result element type even for an empty matrix.</p>
 *
 * <p>{@link #toLongMatrix()} and {@link #toDoubleMatrix()} preserve every {@code int} value.
 * {@link #toFloatMatrix()} can round integers with magnitude greater than 2<sup>24</sup>.</p>
 *
 * <h2>Example</h2>
 *
 * <pre>{@code
 * IntMatrix samples = IntMatrix.wrap(new int[] { 50_000, 30_000 });
 * LongMatrix squaredLength = samples.matrixMultiplyWidenedExact(samples.transpose());
 * assert squaredLength.get(0, 0) == 3_400_000_000L;
 * }</pre>
 *
 * @see AbstractMatrix
 * @see Matrices
 * @see Matrix
 * @see BooleanMatrix
 * @see ByteMatrix
 * @see CharMatrix
 * @see ShortMatrix
 * @see LongMatrix
 * @see FloatMatrix
 * @see DoubleMatrix
 */
public final class IntMatrix extends AbstractMatrix<int[], IntList, IntStream, Stream<IntStream>, IntMatrix> {

    /** The shared {@code 0 x 0} int matrix returned by {@link #empty()} and factories producing a {@code 0 x 0} result. */
    private static final IntMatrix EMPTY_INT_MATRIX = new IntMatrix(new int[0][0]);

    /**
     * The smallest right-hand operand, in bytes, for the cache-blocked {@code matrixMultiply} and
     * {@code matrixMultiplyWidened} kernels. A parallel block counts only the columns it computes. Below this size the
     * plain i-k-j loop measured faster (about 1.2x at {@code 300^3}, 5% at {@code 64 x 512 x 2048}, a 4 MiB right-hand
     * matrix); from 8 MiB the tiled kernels won 1.3-2.2x.
     */
    private static final long MATRIX_MULTIPLY_TILE_MIN_RIGHT_BYTES = 8L << 20;

    /**
     * Constructs a matrix that shares the supplied row arrays.
     * The constructor copies the outer array. Replacing a row in {@code a} leaves the matrix
     * unchanged. Changes to a shared row are visible to both the caller and the matrix.
     * Use {@link #copyOf(int[]...)} for independent rows.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * int[][] data = {{1, 2, 3}, {4, 5, 6}};
     * IntMatrix matrix = new IntMatrix(data);
     * matrix.get(0, 0);                       // returns 1
     * data[0][0] = 10;
     * matrix.get(0, 0);                       // returns 10 (backing array is shared)
     *
     * new IntMatrix(null);                      // throws IllegalArgumentException
     * new IntMatrix(new int[][] {{1}, {2, 3}}); // throws IllegalArgumentException (non-rectangular)
     * }</pre>
     *
     * @param a the rectangular array of distinct rows to share
     * @throws IllegalArgumentException if {@code a} or any row is {@code null}, the rows have different lengths,
     *         or two positions reference the same row array
     * @see #wrap(int[]...)
     */
    public IntMatrix(final int[][] a) throws IllegalArgumentException {
        super(a, int.class);
    }

    /**
     * Constructs a matrix with an explicit logical column count.
     *
     * @param a the row arrays to share; must be non-null, rectangular, and identity-distinct
     * @param columnCount the non-negative logical column count
     * @throws IllegalArgumentException if {@code a} or any row is {@code null}, {@code columnCount}
     *         is negative, a row's length differs from {@code columnCount}, or two positions share a row array
     */
    IntMatrix(final int[][] a, final int columnCount) throws IllegalArgumentException {
        super(a, int.class, columnCount);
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
    private IntMatrix(final int[][] a, final int columnCount, final boolean rowsAreKnownDistinct) throws IllegalArgumentException {
        super(a, int.class, columnCount, rowsAreKnownDistinct);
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
    static IntMatrix wrapResult(final int[][] a, final int columnCount) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        // Every wrapResult(...) call site (here, in the sibling matrix classes, in Matrix and in Matrices) passes
        // a freshly allocated outer array and non-null, rectangular, identity-distinct rows, so cloning the outer
        // array and per-row scanning can be skipped.
        return a.length == 0 && columnCount == 0 ? EMPTY_INT_MATRIX : new IntMatrix(a, columnCount, true);
    }

    /** Returns a zero-filled result for a validated shape, sharing only the 0 x 0 singleton. */
    static IntMatrix newBlankResult(final int rowCount, final int columnCount) {
        return rowCount == 0 && columnCount == 0 ? EMPTY_INT_MATRIX : wrapResult(newRows(rowCount, columnCount), columnCount);
    }

    /**
     * Allocates a validated shape one row at a time. This avoids the cost of a
     * multidimensional allocation on tall matrices and keeps zero-length rows distinct.
     */
    static int[][] newRows(final int rowCount, final int columnCount) {
        final int[][] rows = new int[rowCount][];
        for (int i = 0; i < rowCount; i++) {
            rows[i] = new int[columnCount];
        }
        return rows;
    }

    /**
     * Returns the shared {@code 0 x 0} matrix.
     * A matrix with only one zero dimension is also empty and retains its other dimension.
     *
     * <p>Java arrays with no rows carry no column count. Wrapping or copying
     * {@code new int[0][n]} yields this singleton. To create a {@code 0 x n} matrix,
     * use {@code IntMatrix.empty().resize(0, n)}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.empty();
     * matrix.rowCount();                                              // returns 0
     * matrix.columnCount();                                           // returns 0
     * matrix.isEmpty();                                               // returns true
     * boolean sameSingleton = IntMatrix.empty() == IntMatrix.empty(); // true (shared singleton)
     * }</pre>
     *
     * @return the shared {@code 0 x 0} matrix
     * @see #isEmpty()
     */
    public static IntMatrix empty() {
        return EMPTY_INT_MATRIX;
    }

    /**
     * Wraps the supplied rows in a matrix.
     * The outer array is copied. Replacing a row in {@code a} leaves the matrix unchanged.
     * Changes to a shared row are visible to both the caller and the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.get(0, 1);                       // returns 2
     * matrix.rowCount();                      // returns 2
     *
     * IntMatrix.wrap((int[][]) null);            // throws IllegalArgumentException
     * IntMatrix.wrap().isEmpty();                // returns true (no rows)
     * IntMatrix.wrap(new int[][] {{1, 2}, {3}}); // throws IllegalArgumentException (non-rectangular)
     * }</pre>
     *
     * @param a the rectangular array of distinct rows to share
     * @return a matrix sharing the supplied rows, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null}, the rows have different lengths,
     *         or two positions reference the same row array
     * @see #copyOf(int[]...)
     */
    public static IntMatrix wrap(final int[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);
        return a.length == 0 ? EMPTY_INT_MATRIX : new IntMatrix(a);
    }

    /**
     * Copies the supplied rows into a matrix with independent storage.
     * Each row is copied separately, so the same input array can appear in multiple positions.
     * Changing a cell in the input or the matrix leaves the other unchanged.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * int[][] data = {{1, 2}, {3, 4}};
     * IntMatrix matrix = IntMatrix.copyOf(data);
     * data[0][0] = 10;
     * matrix.get(0, 0);                       // returns 1 (copy is independent)
     *
     * IntMatrix.copyOf((int[][]) null);            // throws IllegalArgumentException
     * IntMatrix.copyOf(new int[][] {{1, 2}, {3}}); // throws IllegalArgumentException (non-rectangular)
     * }</pre>
     *
     * @param a the rectangular array of rows to copy
     * @return a matrix with independent copies of the rows, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null} or the rows have different lengths
     * @see #wrap(int[]...)
     * @see #copy()
     */
    public static IntMatrix copyOf(final int[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_INT_MATRIX;
        }

        final int[][] rows = snapshotRectangularRows(a);
        final int columnCount = rows[0].length;

        for (int i = 0; i < rows.length; i++) {
            rows[i] = columnCount == 0 ? new int[0] : rows[i].clone();
        }

        return wrapResult(rows, columnCount);
    }

    /**
     * Creates a matrix by converting the supplied {@code char} values to {@code int}.
     * Each UTF-16 code unit becomes its unsigned numeric value in {@code [0, 65535]}.
     * For example, {@code 'A'} has the value {@code 65}. The conversion is exact.
     *
     * <p>Each input row is copied into an independent result row, and the conversion may run in
     * parallel for large matrices. Changes to the source array leave the matrix unchanged.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.from(new char[][] {{'A', 'B'}, {'C', 'D'}});
     * matrix.get(0, 0);                       // returns 65 ('A')
     * matrix.get(1, 1);                       // returns 68 ('D')
     *
     * IntMatrix.from((char[][]) null);                  // throws IllegalArgumentException
     * IntMatrix.from(new char[][] {{'A'}, {'B', 'C'}}); // throws IllegalArgumentException (jagged rows)
     * }</pre>
     *
     * @param a the rectangular array of rows to convert
     * @return a matrix with the converted values, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null} or the rows have different lengths
     * @see CharMatrix#toIntMatrix()
     * @see #from(byte[]...)
     * @see #from(short[]...)
     */
    public static IntMatrix from(final char[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_INT_MATRIX;
        }

        if (a.length == 1) {
            final char[] firstRow = a[0];

            if (firstRow == null) {
                throw new IllegalArgumentException("Row 0 cannot be null");
            }

            return fromRows(new char[][] { firstRow }, firstRow.length);
        }

        final char[][] rows = snapshotRectangularRows(a);
        return fromRows(rows, rows[0].length);
    }

    /** Widens a rectangular snapshot or a matrix's own row table, preserving the width even for zero rows. */
    static IntMatrix fromRows(final char[][] rows, final int columnCount) {
        final int rowCount = rows.length;
        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        final int[][] result;
        if (Matrices.shouldRunInParallelUnchecked((long) rowCount * columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            result = newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final char[] sourceRow = rows[i];
                    final int[] targetRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        targetRow[j] = sourceRow[j];
                    }
                }
            });
        } else if (columnCount == 1) {
            result = new int[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = new int[] { rows[i][0] };
            }
        } else {
            result = new int[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = widenRow(rows[i]);
            }
        }

        return wrapResult(result, columnCount);
    }

    private static int[] widenRow(final char[] sourceRow) {
        final int[] targetRow = new int[sourceRow.length];

        for (int j = 0; j < sourceRow.length; j++) {
            targetRow[j] = sourceRow[j];
        }

        return targetRow;
    }

    /**
     * Creates a matrix by converting the supplied {@code byte} values to {@code int}.
     * Java's widening conversion preserves the value and sign of every {@code byte}.
     *
     * <p>Each input row is copied into an independent result row, and the conversion may run in
     * parallel for large matrices. Changes to the source array leave the matrix unchanged.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.from(new byte[][] {{1, 2}, {3, 4}});
     * matrix.get(1, 0);                       // returns 3
     *
     * IntMatrix signed = IntMatrix.from(new byte[][] {{-1, -128}});
     * signed.get(0, 0);                       // returns -1 (sign-extended)
     * signed.get(0, 1);                       // returns -128 (sign-extended)
     *
     * IntMatrix.from((byte[][]) null);            // throws IllegalArgumentException
     * IntMatrix.from(new byte[][] {{1}, {2, 3}}); // throws IllegalArgumentException (jagged rows)
     * }</pre>
     *
     * @param a the rectangular array of rows to convert
     * @return a matrix with the converted values, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null} or the rows have different lengths
     * @see ByteMatrix#toIntMatrix()
     * @see #from(char[]...)
     * @see #from(short[]...)
     */
    public static IntMatrix from(final byte[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_INT_MATRIX;
        }

        if (a.length == 1) {
            final byte[] firstRow = a[0];

            if (firstRow == null) {
                throw new IllegalArgumentException("Row 0 cannot be null");
            }

            return fromRows(new byte[][] { firstRow }, firstRow.length);
        }

        final byte[][] rows = snapshotRectangularRows(a);
        return fromRows(rows, rows[0].length);
    }

    /** Widens a rectangular snapshot or a matrix's own row table, preserving the width even for zero rows. */
    static IntMatrix fromRows(final byte[][] rows, final int columnCount) {
        final int rowCount = rows.length;
        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        final int[][] result;
        if (Matrices.shouldRunInParallelUnchecked((long) rowCount * columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            result = newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final byte[] sourceRow = rows[i];
                    final int[] targetRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        targetRow[j] = sourceRow[j];
                    }
                }
            });
        } else if (columnCount == 1) {
            result = new int[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = new int[] { rows[i][0] };
            }
        } else {
            result = new int[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = widenRow(rows[i]);
            }
        }

        return wrapResult(result, columnCount);
    }

    private static int[] widenRow(final byte[] sourceRow) {
        final int[] targetRow = new int[sourceRow.length];

        for (int j = 0; j < sourceRow.length; j++) {
            targetRow[j] = sourceRow[j];
        }

        return targetRow;
    }

    /**
     * Creates a matrix by converting the supplied {@code short} values to {@code int}.
     * Java's widening conversion preserves the value and sign of every {@code short}.
     *
     * <p>Each input row is copied into an independent result row, and the conversion may run in
     * parallel for large matrices. Changes to the source array leave the matrix unchanged.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.from(new short[][] {{1, 2}, {3, 4}});
     * matrix.get(1, 1);                       // returns 4
     *
     * IntMatrix signed = IntMatrix.from(new short[][] {{-1, -32768}});
     * signed.get(0, 1);                       // returns -32768 (sign-extended)
     *
     * IntMatrix.from((short[][]) null);            // throws IllegalArgumentException
     * IntMatrix.from(new short[][] {{1}, {2, 3}}); // throws IllegalArgumentException (jagged rows)
     * }</pre>
     *
     * @param a the rectangular array of rows to convert
     * @return a matrix with the converted values, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null} or the rows have different lengths
     * @see ShortMatrix#toIntMatrix()
     * @see #from(char[]...)
     * @see #from(byte[]...)
     */
    public static IntMatrix from(final short[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_INT_MATRIX;
        }

        if (a.length == 1) {
            final short[] firstRow = a[0];

            if (firstRow == null) {
                throw new IllegalArgumentException("Row 0 cannot be null");
            }

            return fromRows(new short[][] { firstRow }, firstRow.length);
        }

        final short[][] rows = snapshotRectangularRows(a);
        return fromRows(rows, rows[0].length);
    }

    /** Widens a rectangular snapshot or a matrix's own row table, preserving the width even for zero rows. */
    static IntMatrix fromRows(final short[][] rows, final int columnCount) {
        final int rowCount = rows.length;
        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        final int[][] result;
        if (Matrices.shouldRunInParallelUnchecked((long) rowCount * columnCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            result = newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final short[] sourceRow = rows[i];
                    final int[] targetRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        targetRow[j] = sourceRow[j];
                    }
                }
            });
        } else if (columnCount == 1) {
            result = new int[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = new int[] { rows[i][0] };
            }
        } else {
            result = new int[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = widenRow(rows[i]);
            }
        }

        return wrapResult(result, columnCount);
    }

    private static int[] widenRow(final short[] sourceRow) {
        final int[] targetRow = new int[sourceRow.length];

        for (int j = 0; j < sourceRow.length; j++) {
            targetRow[j] = sourceRow[j];
        }

        return targetRow;
    }

    /**
     * Creates a {@code 1 x columnCount} matrix of random {@code int} values.
     * Values are uniformly distributed over the full {@code int} range.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.randomRow(5);
     * matrix.rowCount();          // returns 1
     * matrix.columnCount();       // returns 5
     *
     * IntMatrix.randomRow(0).columnCount();   // returns 0 (1x0 matrix)
     * IntMatrix.randomRow(-1);                // throws IllegalArgumentException (negative columnCount)
     * }</pre>
     *
     * @param columnCount the non-negative number of columns
     * @return a matrix of shape {@code 1 x columnCount}, including {@code 1 x 0} when the row is empty
     * @throws IllegalArgumentException if {@code columnCount} is negative
     * @see #randomRow(int, RandomGenerator)
     * @see #random(int, int)
     */
    public static IntMatrix randomRow(final int columnCount) throws IllegalArgumentException {
        return randomRow(columnCount, defaultRandomGenerator());
    }

    /**
     * Creates a {@code 1 x columnCount} matrix of random {@code int} values using the supplied generator.
     * With a uniform generator, values are uniformly distributed over the full {@code int} range.
     *
     * <p>Each cell uses one call to {@link RandomGenerator#nextInt()}
     * from left to right.
     * An empty matrix consumes no random values. Use a deterministically seeded generator
     * for reproducible results.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.randomRow(4, new java.util.Random(42L));
     * matrix.rowCount();          // returns 1
     * matrix.columnCount();       // returns 4
     *
     * IntMatrix.randomRow(0, new java.util.Random(42L)).columnCount(); // returns 0 (1x0 matrix)
     * IntMatrix.randomRow(-1, new java.util.Random(42L));              // throws IllegalArgumentException
     * IntMatrix.randomRow(4, null);                                    // throws IllegalArgumentException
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
    public static IntMatrix randomRow(final int columnCount, final RandomGenerator randomGenerator) throws IllegalArgumentException, RuntimeException {
        return random(1, columnCount, randomGenerator);
    }

    /**
     * Creates a {@code rowCount x columnCount} matrix of random {@code int} values.
     * Values are uniformly distributed over the full {@code int} range.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.random(2, 3);
     * matrix.rowCount();          // returns 2
     * matrix.columnCount();       // returns 3
     *
     * IntMatrix.random(0, 0).isEmpty();    // returns true
     * IntMatrix.random(2, -1);             // throws IllegalArgumentException (negative columnCount)
     * IntMatrix.random(-1, 2);             // throws IllegalArgumentException (negative rowCount)
     * }</pre>
     *
     * @param rowCount the non-negative number of rows
     * @param columnCount the non-negative number of columns
     * @return a matrix of shape {@code rowCount x columnCount}, or {@link #empty()} when both dimensions are zero
     * @throws IllegalArgumentException if either dimension is negative
     * @see #random(int, int, RandomGenerator)
     * @see #randomRow(int)
     */
    public static IntMatrix random(final int rowCount, final int columnCount) throws IllegalArgumentException {
        return random(rowCount, columnCount, defaultRandomGenerator());
    }

    /**
     * Creates a {@code rowCount x columnCount} matrix of random {@code int} values using the supplied generator.
     * With a uniform generator, values are uniformly distributed over the full {@code int} range.
     *
     * <p>Each cell uses one call to {@link RandomGenerator#nextInt()}
     * in row-major order.
     * An empty matrix consumes no random values. Use a deterministically seeded generator
     * for reproducible results.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix m1 = IntMatrix.random(2, 3, new java.util.Random(42L));
     * IntMatrix m2 = IntMatrix.random(2, 3, new java.util.Random(42L));
     * m1.equals(m2);                                                   // returns true (reproducible)
     *
     * boolean sharedEmpty = IntMatrix.random(0, 0, new java.util.Random(42L)) == IntMatrix.empty(); // true
     * IntMatrix.random(2, 3, null);                                           // throws IllegalArgumentException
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
    public static IntMatrix random(final int rowCount, final int columnCount, final RandomGenerator randomGenerator)
            throws IllegalArgumentException, RuntimeException {
        checkNonNegativeShape(rowCount, columnCount);
        N.checkArgNotNull(randomGenerator, cs.randomGenerator);

        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        // Draw cell (0, 0) before allocating the outer table and each row's first cell before
        // allocating that row, so a failing generator avoids wasting heap while preserving row-major order.
        final int firstValue = randomGenerator.nextInt();
        final int[][] a = new int[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final int firstCell = i == 0 ? firstValue : randomGenerator.nextInt();
            final int[] row = new int[columnCount];
            row[0] = firstCell;

            for (int j = 1; j < columnCount; j++) {
                row[j] = randomGenerator.nextInt();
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
     * IntMatrix.range(0, 5).columnCount();   // returns 5 -> [[0, 1, 2, 3, 4]]
     * IntMatrix.range(2, 5).get(0, 0);       // returns 2 -> [[2, 3, 4]]
     *
     * IntMatrix.range(5, 0).columnCount();   // returns 0 (start >= end, 1x0 matrix)
     * IntMatrix.range(3, 3).columnCount();   // returns 0 (empty half-open range)
     * }</pre>
     *
     * @param startInclusive the starting value (inclusive)
     * @param endExclusive the ending value (exclusive)
     * @return a matrix of shape {@code 1 x n} where {@code n} is the mathematical count
     *         {@code max(0, (long) endExclusive - startInclusive)} (without 32-bit {@code int} wrap-around)
     * @throws IllegalArgumentException if the resulting range would contain more than {@code Integer.MAX_VALUE} elements
     * @see #rangeClosed(int, int)
     */
    public static IntMatrix range(final int startInclusive, final int endExclusive) throws IllegalArgumentException {
        final int[] row = ownedRangeRow(Array.range(startInclusive, endExclusive));
        return wrapResult(new int[][] { row }, row.length);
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
     * IntMatrix.range(0, 10, 2).columnCount();   // returns 5 -> [[0, 2, 4, 6, 8]]
     * IntMatrix.range(10, 0, -2).get(0, 0);      // returns 10 -> [[10, 8, 6, 4, 2]]
     *
     * IntMatrix.range(0, 10, -1).columnCount();  // returns 0 (step is wrong direction)
     * IntMatrix.range(0, 10, 0);                 // throws IllegalArgumentException (step is zero)
     * }</pre>
     *
     * @param startInclusive the starting value (inclusive)
     * @param endExclusive the ending value (exclusive)
     * @param step the nonzero increment
     * @return a matrix with one row containing the generated values
     * @throws IllegalArgumentException if {@code step} is zero or the range would contain more than
     *         {@code Integer.MAX_VALUE} elements
     * @see #rangeClosed(int, int, int)
     */
    public static IntMatrix range(final int startInclusive, final int endExclusive, final int step) throws IllegalArgumentException {
        N.checkArgument(step != 0, "Parameter '{}' cannot be zero", cs.step);
        final int[] row = ownedRangeRow(Array.range(startInclusive, endExclusive, step));
        return wrapResult(new int[][] { row }, row.length);
    }

    /**
     * Creates a single row of consecutive values starting at {@code startInclusive} with increment {@code 1}.
     * The row includes {@code endInclusive}.
     * The result has shape {@code 1 x 0} if {@code startInclusive > endInclusive}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix.rangeClosed(0, 4).columnCount();   // returns 5 -> [[0, 1, 2, 3, 4]]
     * IntMatrix.rangeClosed(5, 5).get(0, 0);       // returns 5 -> [[5]] (endpoint included)
     *
     * IntMatrix.rangeClosed(5, 0).columnCount();   // returns 0 (start > end, 1x0 matrix)
     * IntMatrix.rangeClosed(3, 2).columnCount();   // returns 0 (descending without step)
     * }</pre>
     *
     * @param startInclusive the starting value (inclusive)
     * @param endInclusive the ending value (inclusive)
     * @return a matrix of shape {@code 1 x n} where {@code n} is the mathematical count
     *         {@code max(0, (long) endInclusive - startInclusive + 1)} (without 32-bit {@code int} wrap-around)
     * @throws IllegalArgumentException if the resulting range would contain more than {@code Integer.MAX_VALUE} elements
     * @see #range(int, int)
     */
    public static IntMatrix rangeClosed(final int startInclusive, final int endInclusive) throws IllegalArgumentException {
        final int[] row = ownedRangeRow(Array.rangeClosed(startInclusive, endInclusive));
        return wrapResult(new int[][] { row }, row.length);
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
     * IntMatrix.rangeClosed(0, 8, 2).columnCount();    // returns 5 -> [[0, 2, 4, 6, 8]]
     * IntMatrix.rangeClosed(0, 9, 2).columnCount();    // returns 5 -> [[0, 2, 4, 6, 8]] (9 not reachable)
     *
     * IntMatrix.rangeClosed(10, 0, -2).get(0, 0);      // returns 10 -> [[10, 8, 6, 4, 2, 0]]
     * IntMatrix.rangeClosed(0, 8, 0);                  // throws IllegalArgumentException (step is zero)
     * }</pre>
     *
     * @param startInclusive the starting value (inclusive)
     * @param endInclusive the ending value (inclusive if reached)
     * @param step the nonzero increment
     * @return a matrix with one row containing the generated values
     * @throws IllegalArgumentException if {@code step} is zero or the range would contain more than
     *         {@code Integer.MAX_VALUE} elements
     * @see #range(int, int, int)
     */
    public static IntMatrix rangeClosed(final int startInclusive, final int endInclusive, final int step) throws IllegalArgumentException {
        N.checkArgument(step != 0, "Parameter '{}' cannot be zero", cs.step);
        final int[] row = ownedRangeRow(Array.rangeClosed(startInclusive, endInclusive, step));
        return wrapResult(new int[][] { row }, row.length);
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
    private static int[] ownedRangeRow(final int[] row) {
        return row.length == 0 ? new int[0] : row;
    }

    /**
     * Creates a square matrix by copying {@code mainDiagonal} onto the main diagonal.
     * The values run from top to bottom starting at the upper-left corner.
     * All other cells contain {@code 0}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.ofMainDiagonal(new int[] {1, 2, 3});
     * matrix.get(0, 0);                       // returns 1
     * matrix.get(1, 1);                       // returns 2
     * matrix.get(0, 1);                       // returns 0 (off-diagonal)
     * // matrix is [[1, 0, 0], [0, 2, 0], [0, 0, 3]]
     *
     * IntMatrix.ofMainDiagonal(null);                    // throws IllegalArgumentException (null array)
     * IntMatrix.ofMainDiagonal(new int[0]).isEmpty();    // returns true
     * }</pre>
     *
     * @param mainDiagonal the values of the main diagonal, in row order
     * @return a square matrix of side length {@code mainDiagonal.length}, or {@link #empty()} for an empty array
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null}
     * @see #ofAntiDiagonal(int[])
     * @see #ofDiagonals(int[], int[])
     */
    public static IntMatrix ofMainDiagonal(final int[] mainDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(mainDiagonal, cs.mainDiagonal);

        return ofDiagonals(mainDiagonal, null);
    }

    /**
     * Creates a square matrix by copying {@code antiDiagonal} onto the anti-diagonal.
     * The values run from top to bottom starting at the upper-right corner.
     * All other cells contain {@code 0}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.ofAntiDiagonal(new int[] {1, 2, 3});
     * matrix.get(0, 2);                       // returns 1
     * matrix.get(2, 0);                       // returns 3
     * matrix.get(0, 0);                       // returns 0 (off anti-diagonal)
     * // matrix is [[0, 0, 1], [0, 2, 0], [3, 0, 0]]
     *
     * IntMatrix.ofAntiDiagonal(null);                    // throws IllegalArgumentException (null array)
     * IntMatrix.ofAntiDiagonal(new int[0]).isEmpty();    // returns true
     * }</pre>
     *
     * @param antiDiagonal the values of the anti-diagonal, in row order
     * @return a square matrix of side length {@code antiDiagonal.length}, or {@link #empty()} for an empty array
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null}
     * @see #ofMainDiagonal(int[])
     * @see #ofDiagonals(int[], int[])
     */
    public static IntMatrix ofAntiDiagonal(final int[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);

        return ofDiagonals(null, antiDiagonal);
    }

    /**
     * Creates a square matrix by copying each diagonal from top to bottom. The main diagonal
     * starts at the upper left and the anti-diagonal starts at the upper right. All other cells
     * contain {@code 0}.
     *
     * <p>At least one array must be non-{@code null}. A {@code null} or empty array supplies
     * no values for that diagonal. If both arrays contain elements, they must have equal length
     * and the main diagonal takes precedence at the center of an odd-sized matrix.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.ofDiagonals(new int[] {1, 2, 3}, new int[] {4, 5, 6});
     * matrix.get(0, 0);                       // returns 1 (main diagonal)
     * matrix.get(0, 2);                       // returns 4 (anti-diagonal)
     * matrix.get(1, 1);                       // returns 2 (overlap: main takes precedence)
     * // matrix is [[1, 0, 4], [0, 2, 0], [6, 0, 3]]
     *
     * IntMatrix.ofDiagonals(null, null);                            // throws IllegalArgumentException (both null)
     * IntMatrix.ofDiagonals(new int[] {1, 2}, new int[] {3, 4, 5}); // throws IllegalArgumentException (length mismatch)
     * }</pre>
     *
     * @param mainDiagonal the main diagonal values, or {@code null} to omit them
     * @param antiDiagonal the anti-diagonal values, or {@code null} to omit them
     * @return a square matrix whose side length is the number of values in either nonempty array,
     *         or {@link #empty()} if neither array contains values
     * @throws IllegalArgumentException if both arrays are {@code null} or two nonempty arrays have different lengths
     * @see #ofMainDiagonal(int[])
     * @see #ofAntiDiagonal(int[])
     */
    public static IntMatrix ofDiagonals(final int[] mainDiagonal, final int[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgument(mainDiagonal != null || antiDiagonal != null, "Both '{}' and '{}' cannot be null", cs.mainDiagonal, cs.antiDiagonal);

        final int mainLength = N.len(mainDiagonal);
        final int antiLength = N.len(antiDiagonal);
        N.checkArgument(mainLength == 0 || antiLength == 0 || mainLength == antiLength,
                "The lengths of 'mainDiagonal' and 'antiDiagonal' must be the same: mainDiagonal length={}, antiDiagonal length={}", mainLength, antiLength);

        final int len = Math.max(mainLength, antiLength);
        if (len == 0) {
            return EMPTY_INT_MATRIX;
        }

        final int[][] result = new int[len][];
        for (int i = 0; i < len; i++) {
            final int[] row = new int[len];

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
     * Converts a {@code Matrix<Integer>} to a primitive {@code IntMatrix}.
     * Each {@code null} cell becomes {@code 0}. The conversion preserves both dimensions
     * and may run in parallel.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> boxed = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * IntMatrix primitive = IntMatrix.unbox(boxed);
     * primitive.get(0, 1);                    // returns 2
     * primitive.get(1, 0);                    // returns 3
     *
     * Matrix<Integer> withNull = Matrix.wrap(Integer.class, new Integer[][] {{1, null}});
     * IntMatrix.unbox(withNull).get(0, 1);     // returns 0 (null becomes 0)
     * IntMatrix.unbox((Matrix<Integer>) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param x the boxed matrix to convert
     * @return a matrix with the same shape as {@code x} and independent rows,
     *         or {@link #empty()} for a {@code 0 x 0} input
     * @throws IllegalArgumentException if {@code x} is {@code null}
     * @throws ClassCastException if an unchecked conversion left a non-null cell of a type other than {@code Integer}
     * @see #boxed()
     */
    public static IntMatrix unbox(final Matrix<Integer> x) throws IllegalArgumentException, ClassCastException {
        N.checkArgNotNull(x, cs.x);

        if (x.isEmpty()) {
            return newBlankResult(x.rowCount, x.columnCount);
        }

        // An unchecked cast can hide incompatible cells. Mapping checks each value as it
        // goes, allocates rows on demand and stops large parallel batches on failure.
        if (x.elementType != Integer.class) {
            return x.mapToInt(value -> value == null ? 0 : value);
        }

        final int rowCount = x.rowCount;
        final int columnCount = x.columnCount;
        final Integer[][] rows = x.a;
        final int[][] result;

        if (Matrices.shouldRunInParallel(x, x.elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
            result = newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final Integer[] sourceRow = rows[i];
                    final int[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        final Integer value = sourceRow[j];
                        resultRow[j] = value == null ? 0 : value;
                    }
                }
            });
        } else if (columnCount == 1) {
            result = new int[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                final Integer value = rows[i][0];
                result[i] = new int[] { value == null ? 0 : value };
            }
        } else {
            result = new int[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                final Integer[] sourceRow = rows[i];
                final int[] resultRow = new int[columnCount];

                for (int j = 0; j < columnCount; j++) {
                    final Integer value = sourceRow[j];
                    resultRow[j] = value == null ? 0 : value;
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.get(0, 1);                       // returns 2
     * matrix.get(1, 0);                       // returns 3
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
    public int get(final int rowIndex, final int columnIndex) throws ArrayIndexOutOfBoundsException {
        return a[rowIndex][columnIndex];
    }

    /**
     * Returns the element at the specified point.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.get(Point.of(0, 1));             // returns 2
     * matrix.get(Point.of(1, 1));             // returns 4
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
    public int get(final Point point) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        return a[point.rowIndex()][point.columnIndex()];
    }

    /**
     * Sets the element at {@code (rowIndex, columnIndex)} to {@code value}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.set(0, 1, 9);
     * matrix.get(0, 1);                       // returns 9 (was 2)
     * matrix.set(1, 0, -5);
     * matrix.get(1, 0);                       // returns -5
     *
     * matrix.set(2, 0, 7);                    // throws ArrayIndexOutOfBoundsException (row out of range)
     * matrix.set(0, -1, 7);                   // throws ArrayIndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @param value the value to store
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #set(Point, int)
     */
    public void set(final int rowIndex, final int columnIndex, final int value) throws ArrayIndexOutOfBoundsException {
        a[rowIndex][columnIndex] = value;
    }

    /**
     * Sets the element at the specified point to {@code value}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.set(Point.of(0, 1), 9);
     * matrix.get(0, 1);                       // returns 9
     * matrix.set(Point.of(1, 1), 0);
     * matrix.get(1, 1);                       // returns 0
     *
     * matrix.set((Point) null, 1);            // throws IllegalArgumentException
     * matrix.set(Point.of(5, 0), 1);          // throws ArrayIndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param point the zero-based row and column indexes
     * @param value the value to store
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)}
     *         or {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #set(int, int, int)
     */
    public void set(final Point point, final int value) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        a[point.rowIndex()][point.columnIndex()] = value;
    }

    /**
     * Returns the element directly above the specified cell, if present.
     * The specified cell must be within the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.valueAbove(1, 0).getAsInt();     // returns 1
     * matrix.valueAbove(1, 1).getAsInt();     // returns 2
     *
     * matrix.valueAbove(0, 0).isPresent();    // returns false (top row, no cell above)
     * matrix.valueAbove(2, 0);                // throws IndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return an {@link OptionalInt} containing the value at {@code (rowIndex - 1, columnIndex)},
     *         or an empty result if the specified cell is on the top edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public OptionalInt valueAbove(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == 0 ? OptionalInt.empty() : OptionalInt.of(a[rowIndex - 1][columnIndex]);
    }

    /**
     * Returns the element directly below the specified cell, if present.
     * The specified cell must be within the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.valueBelow(0, 0).getAsInt();     // returns 3
     * matrix.valueBelow(0, 1).getAsInt();     // returns 4
     *
     * matrix.valueBelow(1, 0).isPresent();    // returns false (bottom row, no cell below)
     * matrix.valueBelow(2, 0);                // throws IndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return an {@link OptionalInt} containing the value at {@code (rowIndex + 1, columnIndex)},
     *         or an empty result if the specified cell is on the bottom edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public OptionalInt valueBelow(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == rowCount - 1 ? OptionalInt.empty() : OptionalInt.of(a[rowIndex + 1][columnIndex]);
    }

    /**
     * Returns the element directly to the left of the specified cell, if present.
     * The specified cell must be within the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.valueLeft(0, 1).getAsInt();      // returns 1
     * matrix.valueLeft(1, 1).getAsInt();      // returns 3
     *
     * matrix.valueLeft(0, 0).isPresent();     // returns false (leftmost column, no cell to the left)
     * matrix.valueLeft(0, 2);                 // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return an {@link OptionalInt} containing the value at {@code (rowIndex, columnIndex - 1)},
     *         or an empty result if the specified cell is on the left edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public OptionalInt valueLeft(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == 0 ? OptionalInt.empty() : OptionalInt.of(a[rowIndex][columnIndex - 1]);
    }

    /**
     * Returns the element directly to the right of the specified cell, if present.
     * The specified cell must be within the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.valueRight(0, 0).getAsInt();     // returns 2
     * matrix.valueRight(1, 0).getAsInt();     // returns 4
     *
     * matrix.valueRight(0, 1).isPresent();    // returns false (rightmost column, no cell to the right)
     * matrix.valueRight(0, 2);                // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return an {@link OptionalInt} containing the value at {@code (rowIndex, columnIndex + 1)},
     *         or an empty result if the specified cell is on the right edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public OptionalInt valueRight(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == columnCount - 1 ? OptionalInt.empty() : OptionalInt.of(a[rowIndex][columnIndex + 1]);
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
     * matrix.rowView(0);                      // returns [1, 2, 3]
     * matrix.rowView(1);                      // returns [4, 5, 6]
     *
     * int[] firstRow = matrix.rowView(0);
     * firstRow[0] = 10;
     * matrix.get(0, 0);                       // returns 10 (live view is shared)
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
    public int[] rowView(final int rowIndex) throws IndexOutOfBoundsException {
        checkRowIndex(rowIndex);

        return a[rowIndex];
    }

    /**
     * Returns a copy of the specified row in left-to-right order.
     * Replacing an entry in the returned array leaves the matrix unchanged.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.rowCopy(0);                      // returns [1, 2, 3]
     * matrix.rowCopy(1);                      // returns [4, 5, 6]
     *
     * int[] firstRow = matrix.rowCopy(0);
     * firstRow[0] = 10;
     * matrix.get(0, 0);                       // returns 1 (copy is independent)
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
    public int[] rowCopy(final int rowIndex) throws IndexOutOfBoundsException {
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.columnCopy(0);                   // returns [1, 4]
     * matrix.columnCopy(2);                   // returns [3, 6]
     *
     * int[] firstColumn = matrix.columnCopy(0);
     * firstColumn[0] = 10;
     * matrix.get(0, 0);                       // returns 1 (copy is independent)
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
    public int[] columnCopy(final int columnIndex) throws IndexOutOfBoundsException {
        checkColumnIndex(columnIndex);

        final int[] c = new int[rowCount];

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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.setRow(0, new int[] {7, 8, 9});
     * matrix.rowCopy(0);                      // returns [7, 8, 9]
     *
     * matrix.setRow(1, new int[] {0, 0, 0});
     * matrix.get(1, 1);                       // returns 0
     *
     * matrix.setRow(0, new int[] {1, 2});     // throws IllegalArgumentException (length != columnCount)
     * matrix.setRow(5, new int[] {1, 2, 3});  // throws IndexOutOfBoundsException (rowIndex out of bounds)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param row the values to copy, in an array of length {@code columnCount}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @throws IllegalArgumentException if {@code row} is {@code null} or {@code row.length != columnCount}
     * @see #rowCopy(int)
     */
    public void setRow(final int rowIndex, final int[] row) throws IndexOutOfBoundsException, IllegalArgumentException {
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.setColumn(0, new int[] {7, 8});
     * matrix.columnCopy(0);                   // returns [7, 8]
     *
     * matrix.setColumn(2, new int[] {0, 0});
     * matrix.get(1, 2);                       // returns 0
     *
     * matrix.setColumn(0, new int[] {1, 2, 3}); // throws IllegalArgumentException (length != rowCount)
     * matrix.setColumn(5, new int[] {1, 2});    // throws IndexOutOfBoundsException (columnIndex out of bounds)
     * }</pre>
     *
     * @param columnIndex the column index (0-based)
     * @param column the values to copy, in an array of length {@code rowCount}
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @throws IllegalArgumentException if {@code column} is {@code null} or {@code column.length != rowCount}
     * @see #columnCopy(int)
     */
    public void setColumn(final int columnIndex, final int[] column) throws IndexOutOfBoundsException, IllegalArgumentException {
        checkColumnIndex(columnIndex);
        N.checkArgNotNull(column, cs.column);
        N.checkArgument(column.length == rowCount, MSG_COLUMN_LENGTH_MISMATCH, rowCount, column.length);

        if (rowCount == columnCount) {
            // Aliasing a backing row is only possible when column.length == columnCount; every write
            // targets index columnIndex, so only column[columnIndex] can be overwritten before it is
            // read (at i == columnIndex). Saving and restoring that single cell avoids an O(N) copy.
            final int saved = column[columnIndex];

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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.updateRow(0, x -> x * 2);
     * matrix.rowCopy(0);                      // returns [2, 4, 6]
     *
     * matrix.updateRow(1, x -> 0);
     * matrix.rowCopy(1);                      // returns [0, 0, 0]
     *
     * matrix.updateRow(5, x -> x);                                                // throws IndexOutOfBoundsException (rowIndex out of bounds)
     * matrix.updateRow(0, (Throwables.IntUnaryOperator<RuntimeException>) null);  // throws IllegalArgumentException (operator is null)
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param rowIndex the row index (0-based)
     * @param operator the function that maps each current value to its replacement
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the row
     */
    public <E extends Exception> void updateRow(final int rowIndex, final Throwables.IntUnaryOperator<E> operator)
            throws IndexOutOfBoundsException, IllegalArgumentException, E {
        checkRowIndex(rowIndex);
        N.checkArgNotNull(operator, cs.operator);

        final int[] row = a[rowIndex];

        for (int i = 0; i < columnCount; i++) {
            row[i] = operator.applyAsInt(row[i]);
        }
    }

    /**
     * Updates the specified column in place by applying {@code operator} to each element.
     * The operator runs sequentially from top to bottom. If an update fails, earlier
     * updates remain in effect.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}, {5, 6}});
     * matrix.updateColumn(0, x -> x + 10);
     * matrix.columnCopy(0);                   // returns [11, 13, 15]
     *
     * matrix.updateColumn(1, x -> -x);
     * matrix.columnCopy(1);                   // returns [-2, -4, -6]
     *
     * matrix.updateColumn(5, x -> x);                                                // throws IndexOutOfBoundsException (columnIndex out of bounds)
     * matrix.updateColumn(0, (Throwables.IntUnaryOperator<RuntimeException>) null);  // throws IllegalArgumentException (operator is null)
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param columnIndex the column index (0-based)
     * @param operator the function that maps each current value to its replacement
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the column
     */
    public <E extends Exception> void updateColumn(final int columnIndex, final Throwables.IntUnaryOperator<E> operator)
            throws IndexOutOfBoundsException, IllegalArgumentException, E {
        checkColumnIndex(columnIndex);
        N.checkArgNotNull(operator, cs.operator);

        for (int i = 0; i < rowCount; i++) {
            final int[] row = a[i];
            row[columnIndex] = operator.applyAsInt(row[columnIndex]);
        }
    }

    /**
     * Returns a copy of the main diagonal in top-to-bottom order.
     * The diagonal starts at the upper-left corner and follows {@code (i, i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.mainDiagonalCopy();              // returns [1, 5, 9]
     *
     * IntMatrix small = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * small.mainDiagonalCopy();               // returns [1, 4]
     *
     * IntMatrix.empty().mainDiagonalCopy();   // returns []
     * IntMatrix rectangular = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.mainDiagonalCopy();         // returns [1, 5]
     * }</pre>
     *
     * @return a new array of length {@code min(rowCount, columnCount)}, empty if either dimension is zero
     * @see #mainDiagonalStream()
     * @see #mainDiagonalPoints()
     */
    @Override
    public int[] mainDiagonalCopy() {
        final int diagonalLength = diagonalLength();
        final int[] res = new int[diagonalLength];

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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.setMainDiagonal(new int[] {9, 8});
     * matrix.mainDiagonalCopy();              // returns [9, 8]
     * matrix.get(1, 1);                       // returns 8 (diagonal element updated)
     *
     * matrix.setMainDiagonal(new int[] {1}); // throws IllegalArgumentException (length != min(rowCount, columnCount))
     * IntMatrix rectangular = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.setMainDiagonal(new int[] {7, 8}); // valid; updates two diagonal cells
     * }</pre>
     *
     * @param mainDiagonal the values to copy, in an array of length {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
     * @see #mainDiagonalCopy()
     */
    @Override
    public void setMainDiagonal(final int[] mainDiagonal) throws IllegalArgumentException {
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.updateMainDiagonal(x -> x * x);
     * matrix.mainDiagonalCopy();              // returns [1, 16]
     * matrix.get(0, 1);                       // returns 2 (off-diagonal unchanged)
     *
     * matrix.updateMainDiagonal((Throwables.IntUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (operator is null)
     * IntMatrix rectangular = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.updateMainDiagonal(x -> -x); // updates two diagonal cells
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param operator the function that maps each current value to its replacement
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the main diagonal
     * @see #mainDiagonalCopy()
     */
    public <E extends Exception> void updateMainDiagonal(final Throwables.IntUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        for (int i = 0, len = diagonalLength(); i < len; i++) {
            final int[] row = a[i];
            row[i] = operator.applyAsInt(row[i]);
        }
    }

    /**
     * Returns a copy of the anti-diagonal in top-to-bottom order.
     * The diagonal starts at the upper-right corner and follows {@code (i, columnCount - 1 - i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.antiDiagonalCopy();              // returns [3, 5, 7]
     *
     * IntMatrix small = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * small.antiDiagonalCopy();               // returns [2, 3]
     *
     * IntMatrix.empty().antiDiagonalCopy();   // returns []
     * IntMatrix rectangular = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.antiDiagonalCopy();         // returns [3, 5]
     * }</pre>
     *
     * @return a new array of length {@code min(rowCount, columnCount)}, empty if either dimension is zero
     * @see #antiDiagonalStream()
     * @see #antiDiagonalPoints()
     */
    @Override
    public int[] antiDiagonalCopy() {
        final int diagonalLength = diagonalLength();
        final int[] res = new int[diagonalLength];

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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.setAntiDiagonal(new int[] {9, 8});
     * matrix.antiDiagonalCopy();              // returns [9, 8]
     * matrix.get(0, 1);                       // returns 9 (anti-diagonal cell)
     *
     * matrix.setAntiDiagonal(new int[] {1}); // throws IllegalArgumentException (length != min(rowCount, columnCount))
     * IntMatrix rectangular = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.setAntiDiagonal(new int[] {7, 8}); // valid; updates (0,2) and (1,1)
     * }</pre>
     *
     * @param antiDiagonal the values to copy, in an array of length {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
     * @see #antiDiagonalCopy()
     */
    @Override
    public void setAntiDiagonal(final int[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);
        final int diagonalLength = diagonalLength();
        N.checkArgument(antiDiagonal.length == diagonalLength, MSG_DIAGONAL_LENGTH_MISMATCH, diagonalLength, antiDiagonal.length);

        if (columnCount == diagonalLength) {
            // Aliasing a backing row is only possible when antiDiagonal.length == columnCount; row k
            // is written only at column (diagonalLength - 1 - k), so reading each symmetric pair (i, j)
            // before writing (a[i][j], a[j][i]) resolves aliasing in O(1) space.
            for (int i = 0, j = diagonalLength - 1; i < j; i++, j--) {
                final int vi = antiDiagonal[i];
                final int vj = antiDiagonal[j];
                a[i][j] = vi;
                a[j][i] = vj;
            }

            if ((diagonalLength & 1) != 0) {
                final int mid = diagonalLength >>> 1;
                a[mid][mid] = antiDiagonal[mid];
            }
        } else {
            final int lastCol = columnCount - 1;

            for (int i = 0; i < diagonalLength; i++) {
                a[i][lastCol - i] = antiDiagonal[i];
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.updateAntiDiagonal(x -> -x);
     * matrix.antiDiagonalCopy();              // returns [-2, -3]
     * matrix.get(0, 0);                       // returns 1 (off anti-diagonal unchanged)
     *
     * matrix.updateAntiDiagonal((Throwables.IntUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (operator is null)
     * IntMatrix rectangular = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.updateAntiDiagonal(x -> -x); // updates two anti-diagonal cells
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param operator the function that maps each current value to its replacement
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the anti-diagonal
     * @see #antiDiagonalCopy()
     */
    public <E extends Exception> void updateAntiDiagonal(final Throwables.IntUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        for (int i = 0, len = diagonalLength(); i < len; i++) {
            final int[] row = a[i];
            final int col = columnCount - i - 1;
            row[col] = operator.applyAsInt(row[col]);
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.updateAll(x -> x * 2);
     * matrix.get(0, 0);                       // returns 2
     * matrix.get(1, 1);                       // returns 8
     *
     * matrix.updateAll(x -> 0);
     * matrix.get(0, 1);                       // returns 0
     *
     * IntMatrix.empty().updateAll(x -> x);                                    // no-op on empty matrix (no elements)
     * matrix.updateAll((Throwables.IntUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param operator the function that supplies the replacement for each cell
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while computing a replacement
     * @see #map(Throwables.IntUnaryOperator)
     */
    public <E extends Exception> void updateAll(final Throwables.IntUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final int[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = operator.applyAsInt(row[j]);
                    }
                }
            });
        } else {
            for (final int[] row : a) {
                for (int j = 0; j < columnCount; j++) {
                    row[j] = operator.applyAsInt(row[j]);
                }
            }
        }
    }

    /**
     * Updates every cell in place by applying {@code mapper} to the zero-based row and column indexes.
     * The returned {@code Integer} is unboxed before it is stored.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code mapper} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If an update fails, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.
     * Completed updates remain in effect.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{0, 0, 0}, {0, 0, 0}});
     * matrix.updateAll((i, j) -> i + j);
     * matrix.get(0, 2);                       // returns 2
     * matrix.get(1, 2);                       // returns 3
     *
     * matrix.updateAll((i, j) -> i * 10 + j);
     * matrix.get(1, 1);                       // returns 11
     *
     * IntMatrix.empty().updateAll((i, j) -> i);                                     // no-op on empty matrix
     * matrix.updateAll((Throwables.IntBiFunction<Integer, RuntimeException>) null); // throws IllegalArgumentException
     * matrix.updateAll((i, j) -> (Integer) null);                                   // throws NullPointerException (null auto-unboxing)
     * }</pre>
     *
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function that supplies the replacement for each cell
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while computing a replacement
     * @throws NullPointerException if {@code mapper} returns {@code null}
     */
    public <E extends Exception> void updateAll(final Throwables.IntBiFunction<? extends Integer, E> mapper)
            throws IllegalArgumentException, E, NullPointerException {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final int[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = mapper.apply(i, j);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final int[] row = a[i];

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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{-1, 2, -3}, {4, -5, 6}});
     * matrix.replaceIf(x -> x < 0, 0);
     * matrix.get(0, 0);                       // returns 0 (-1 replaced)
     * matrix.get(1, 0);                       // returns 4 (unchanged)
     *
     * matrix.replaceIf(x -> x == 0, 99);
     * matrix.get(0, 2);                       // returns 99 (was 0)
     *
     * IntMatrix.empty().replaceIf(x -> true, 1);                             // no-op on empty matrix
     * matrix.replaceIf((Throwables.IntPredicate<RuntimeException>) null, 0); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception the predicate may throw
     * @param predicate the test that selects cells to replace
     * @param newValue the replacement value
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a cell
     */
    public <E extends Exception> void replaceIf(final Throwables.IntPredicate<E> predicate, final int newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final int[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        if (predicate.test(row[j])) {
                            row[j] = newValue;
                        }
                    }
                }
            });
        } else {
            for (final int[] row : a) {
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.replaceIf((i, j) -> i == j, 0);
     * matrix.get(0, 0);                       // returns 0 (diagonal)
     * matrix.get(0, 1);                       // returns 2 (unchanged)
     *
     * matrix.replaceIf((i, j) -> i == 0 || j == 0, -1);
     * matrix.get(0, 1);                       // returns -1 (first row)
     * matrix.get(2, 0);                       // returns -1 (first column)
     *
     * IntMatrix.empty().replaceIf((i, j) -> true, 1);                          // no-op on empty matrix
     * matrix.replaceIf((Throwables.IntBiPredicate<RuntimeException>) null, 0); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception the predicate may throw
     * @param predicate the test that selects cells to replace
     * @param newValue the replacement value
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a cell
     */
    public <E extends Exception> void replaceIf(final Throwables.IntBiPredicate<E> predicate, final int newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final int[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        if (predicate.test(i, j)) {
                            row[j] = newValue;
                        }
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final int[] row = a[i];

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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix squared = matrix.map(x -> x * x);
     * squared.get(1, 1);                      // returns 16
     * matrix.get(1, 1);                       // returns 4 (original unchanged)
     *
     * IntMatrix negated = matrix.map(x -> -x);
     * negated.get(0, 0);                      // returns -1
     *
     * IntMatrix.empty().map(x -> x).isEmpty();                          // returns true
     * matrix.map((Throwables.IntUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function to apply to each cell value
     * @return a matrix of the mapped values with the same shape as this matrix,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping a cell
     * @see #updateAll(Throwables.IntUnaryOperator)
     */
    public <E extends Exception> IntMatrix map(final Throwables.IntUnaryOperator<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final int[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final int[][] result = new int[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final int[] row = rows[i];
                    final int first = mapper.applyAsInt(row[fromCol]);
                    final int[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, int[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsInt(row[j]);
                    }
                }
            });
            return wrapResult(result, cols);
        }

        // A callback may fail at the first cell. Allocate the table and each row only after its first value succeeds.
        int[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final int[] row = rows[i];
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

        return wrapResult(result, cols);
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * LongMatrix longMatrix = matrix.mapToLong(x -> (long) x * 1000000);
     * longMatrix.get(0, 0);                   // returns 1000000L
     * longMatrix.get(1, 1);                   // returns 4000000L
     *
     * IntMatrix big = IntMatrix.wrap(new int[][] {{Integer.MAX_VALUE}});
     * big.mapToLong(x -> (long) x + 1).get(0, 0); // returns 2147483648L (no overflow in long)
     *
     * IntMatrix.empty().mapToLong(x -> (long) x).isEmpty();                    // returns true
     * matrix.mapToLong((Throwables.IntToLongFunction<RuntimeException>) null); // throws IllegalArgumentException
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
    public <E extends Exception> LongMatrix mapToLong(final Throwables.IntToLongFunction<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return LongMatrix.newBlankResult(rowCount, columnCount);
        }

        final int[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final long[][] result = new long[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final int[] row = rows[i];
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
            final int[] row = rows[i];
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{10, 20}, {30, 40}});
     * DoubleMatrix doubleMatrix = matrix.mapToDouble(x -> x * 0.1);
     * doubleMatrix.get(0, 0);                 // returns 1.0
     * doubleMatrix.get(1, 1);                 // returns 4.0
     *
     * matrix.mapToDouble(x -> x / 4.0).get(0, 0); // returns 2.5
     *
     * IntMatrix.empty().mapToDouble(x -> (double) x).isEmpty();                    // returns true
     * matrix.mapToDouble((Throwables.IntToDoubleFunction<RuntimeException>) null); // throws IllegalArgumentException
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
    public <E extends Exception> DoubleMatrix mapToDouble(final Throwables.IntToDoubleFunction<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return DoubleMatrix.newBlankResult(rowCount, columnCount);
        }

        final int[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final double[][] result = new double[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final int[] row = rows[i];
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
            final int[] row = rows[i];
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * Matrix<String> stringMatrix = matrix.mapToObj(x -> String.valueOf(x), String.class);
     * stringMatrix.get(0, 1);                 // returns "2"
     * stringMatrix.get(1, 0);                 // returns "3"
     *
     * Matrix<String> labeled = matrix.mapToObj(x -> "v" + x, String.class);
     * labeled.get(0, 0);                      // returns "v1"
     *
     * IntMatrix.empty().mapToObj(x -> "" + x, String.class).isEmpty();                        // returns true
     * matrix.mapToObj((Throwables.IntFunction<String, RuntimeException>) null, String.class); // throws IllegalArgumentException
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
    public <R, E extends Exception> Matrix<R> mapToObj(final Throwables.IntFunction<? extends R, E> mapper, final Class<R> targetElementType)
            throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(mapper, cs.mapper);
        N.checkArgNotNull(targetElementType, cs.targetElementType);

        final Class<R> resultElementType = Matrices.normalizeElementType(targetElementType);

        if (isEmpty()) {
            return Matrix.newBlankResult(resultElementType, rowCount, columnCount);
        }

        final int[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final R[][] result = ResultRows.newTable(resultElementType, rowCount);
            // Object[] reference slots are 4 bytes under Compressed OOPs; sizing bands for 4-byte elements prevents false sharing.
            Matrices.forEachCallbackBlock(rowCount, cols, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final int[] row = rows[i];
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
            final int[] row = rows[i];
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.fill(5);
     * matrix.get(0, 0);                       // returns 5
     * matrix.get(1, 1);                       // returns 5
     *
     * matrix.fill(0);
     * matrix.get(0, 1);                       // returns 0
     *
     * matrix.fill(Integer.MIN_VALUE);
     * matrix.get(0, 0);                      // returns -2147483648 (boundary value)
     * IntMatrix.empty().fill(7);             // no-op on empty matrix
     * }</pre>
     *
     * @param value the value to store
     */
    public void fill(final int value) {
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{0, 0, 0}, {0, 0, 0}});
     * matrix.copyFrom(new int[][] {{1, 2}, {3, 4}});
     * matrix.get(0, 0);                       // returns 1
     * matrix.get(0, 2);                       // returns 0 (source row is narrower, so this column is not overwritten)
     * // matrix is [[1, 2, 0], [3, 4, 0]]
     *
     * IntMatrix big = IntMatrix.wrap(new int[][] {{0, 0}, {0, 0}});
     * big.copyFrom(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * big.get(1, 1);                          // returns 5 (only overlapping region copied)
     *
     * matrix.copyFrom((int[][]) null);           // throws IllegalArgumentException (source is null)
     * }</pre>
     *
     * @param source the array of rows to copy
     * @throws IllegalArgumentException if {@code source} is {@code null}
     * @see #copyFrom(int, int, int[][])
     */
    public void copyFrom(final int[][] source) throws IllegalArgumentException {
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{0, 0, 0}, {0, 0, 0}, {0, 0, 0}});
     * matrix.copyFrom(1, 1, new int[][] {{1, 2}, {3, 4}});
     * matrix.get(1, 1);                       // returns 1
     * matrix.get(2, 2);                       // returns 4
     * matrix.get(0, 0);                       // returns 0 (outside the copied region)
     * // matrix is [[0, 0, 0], [0, 1, 2], [0, 3, 4]]
     *
     * matrix.copyFrom(0, 0, (int[][]) null);                 // throws IllegalArgumentException (source is null)
     * matrix.copyFrom(-1, 0, new int[][] {{1}});             // throws IndexOutOfBoundsException (destRowIndex < 0)
     * matrix.copyFrom(0, 5, new int[][] {{1}});              // throws IndexOutOfBoundsException (destColumnIndex > columnCount)
     * }</pre>
     *
     * @param destRowIndex the starting row index in {@code [0, rowCount]}
     * @param destColumnIndex the starting column index in {@code [0, columnCount]}
     * @param source the array of rows to copy
     * @throws IndexOutOfBoundsException if {@code destRowIndex} is outside {@code [0, rowCount]}
     *         or {@code destColumnIndex} is outside {@code [0, columnCount]}
     * @throws IllegalArgumentException if {@code source} is {@code null}
     * @see #copyFrom(int[][])
     */
    public void copyFrom(final int destRowIndex, final int destColumnIndex, final int[][] source) throws IndexOutOfBoundsException, IllegalArgumentException {
        copyRowsFrom(destRowIndex, destColumnIndex, source);
    }

    @Override
    void copyRowsForward(final int[][] source, final int destRowIndex, final int destColumnIndex, final int rows, final int columns) {
        for (int i = 0; i < rows; i++) {
            final int[] row = source[i];
            if (row == null || row.length == 0) {
                continue;
            }

            final int[] destination = a[destRowIndex + i];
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
     * IntMatrix original = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix copy = original.copy();
     * copy.get(0, 0);                         // returns 1
     * copy.equals(original);                  // returns true
     *
     * copy.set(0, 0, 99);
     * original.get(0, 0);                     // returns 1 (original unchanged)
     * copy.get(0, 0);                         // returns 99 (copy modified)
     *
     * IntMatrix.empty().copy().isEmpty();    // returns true
     * }</pre>
     *
     * @return a matrix with the same shape and values as this matrix
     * @see #copyRows(int, int)
     * @see #copyColumns(int, int)
     * @see #copyRegion(int, int, int, int)
     */
    @Override
    public IntMatrix copy() {
        return copyRows(0, rowCount);
    }

    /**
     * Returns a copy of the rows in {@code [fromRowIndex, toRowIndex)}.
     * The result has independent rows and retains the column count even when the range is empty.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}, {5, 6}});
     * IntMatrix subset = matrix.copyRows(1, 3);
     * subset.rowCount();                      // returns 2
     * subset.get(0, 0);                       // returns 3 -> {{3, 4}, {5, 6}}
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
    public IntMatrix copyRows(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        final int newRowCount = toRowIndex - fromRowIndex;

        if (newRowCount == 0 && columnCount == 0) {
            return EMPTY_INT_MATRIX;
        }

        final int[][] c = new int[newRowCount][];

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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * IntMatrix submatrix = matrix.copyRegion(0, 2, 1, 3);
     * submatrix.get(0, 0);                    // returns 2
     * submatrix.get(1, 1);                    // returns 6 -> {{2, 3}, {5, 6}}
     *
     * matrix.copyRegion(0, 1, 0, 1).get(0, 0);     // returns 1 (single-cell submatrix)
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
    public IntMatrix copyRegion(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex)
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

        final int[][] c = new int[newRowCount][];

        if (newColumnCount == 1) {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                c[i - fromRowIndex] = new int[] { a[i][fromColumnIndex] };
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
     * and excess columns from the right. New cells are filled with {@code 0}.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p>Use {@link #pad(int, int, int, int)} to add a border without discarding any cells.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     *
     * // Grow: both dimensions larger - new cells filled with 0
     * IntMatrix grown = matrix.resize(4, 4);
     * grown.get(3, 3);                        // returns 0 (new cell)
     * grown.get(0, 0);                        // returns 1 (preserved)
     *
     * // Truncate: both dimensions smaller - bottom rows and right columns discarded
     * IntMatrix truncated = matrix.resize(2, 2);
     * truncated.columnCount();                // returns 2
     * truncated.get(1, 1);                    // returns 5
     *
     * // Mixed: grow rows, truncate columns
     * IntMatrix mixed = matrix.resize(4, 2);
     * mixed.get(3, 0);                        // returns 0 (new row)
     * matrix.resize(-1, 2);                   // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the non-negative number of rows in the result
     * @param newColumnCount the non-negative number of columns in the result
     * @return a matrix of shape {@code newRowCount x newColumnCount} with independent rows
     * @throws IllegalArgumentException if either dimension is negative
     * @see #resize(int, int, int)
     * @see #pad(int, int, int, int)
     * @see #reshape(int, int)
     */
    @Override
    public IntMatrix resize(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        return resize(newRowCount, newColumnCount, 0);
    }

    /**
     * Returns a matrix of the requested shape, keeping overlapping cells at their original coordinates.
     * Rows and columns can grow or shrink independently. Excess rows are removed from the bottom
     * and excess columns from the right. New cells are filled with {@code defaultValue}.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p>Use {@link #pad(int, int, int, int, int)} to add a border without discarding any cells.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     *
     * // Grow: fill new cells with 9
     * IntMatrix grown = matrix.resize(4, 4, 9);
     * grown.get(3, 3);                        // returns 9 (new cell uses defaultValue)
     * grown.get(0, 0);                        // returns 1 (preserved)
     *
     * // Truncate: defaultValue is ignored when shrinking
     * IntMatrix truncated = matrix.resize(2, 2, 9);
     * truncated.get(1, 1);                    // returns 5 (no new cells, default unused)
     *
     * matrix.resize(0, 0, 9).isEmpty();      // returns true
     * matrix.resize(2, -1, 9);               // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the non-negative number of rows in the result
     * @param newColumnCount the non-negative number of columns in the result
     * @param defaultValue the value for new cells
     * @return a matrix of shape {@code newRowCount x newColumnCount} with independent rows
     * @throws IllegalArgumentException if either dimension is negative
     * @see #resize(int, int)
     * @see #pad(int, int, int, int, int)
     */
    public IntMatrix resize(final int newRowCount, final int newColumnCount, final int defaultValue) throws IllegalArgumentException {
        checkNewShape(newRowCount, newColumnCount);

        if (newRowCount <= rowCount && newColumnCount <= columnCount) {
            return copyRegion(0, newRowCount, 0, newColumnCount);
        }

        return copyWithPadding(newRowCount, newColumnCount, 0, 0, defaultValue);
    }

    /**
     * Returns a copy of this matrix with padding on the four edges.
     * The original cell at {@code (i, j)} appears at {@code (padTop + i, padLeft + j)}.
     * All original cells are preserved. New cells are filled with {@code 0}.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p>Use {@link #resize(int, int)} to specify the dimensions of the result directly.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     *
     * // Uniform 1-cell border of 0
     * IntMatrix bordered = matrix.pad(1, 1, 1, 1);
     * bordered.rowCount();                    // returns 4
     * bordered.get(0, 0);                     // returns 0 (border cell)
     * bordered.get(1, 1);                     // returns 1 (original top-left)
     *
     * // Asymmetric: 2 columns on the left only, no row padding
     * IntMatrix shifted = matrix.pad(0, 0, 2, 0);
     * shifted.get(0, 2);                      // returns 1 (original shifted right)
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
     * @see #pad(int, int, int, int, int)
     * @see #resize(int, int)
     */
    @Override
    public IntMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight) throws IllegalArgumentException {
        return pad(padTop, padBottom, padLeft, padRight, 0);
    }

    /**
     * Returns a copy of this matrix with padding on the four edges.
     * The original cell at {@code (i, j)} appears at {@code (padTop + i, padLeft + j)}.
     * All original cells are preserved. New cells are filled with {@code defaultValue}.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p>Use {@link #resize(int, int, int)} to specify the dimensions of the result directly.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     *
     * // Uniform 1-cell border filled with 9
     * IntMatrix bordered = matrix.pad(1, 1, 1, 1, 9);
     * bordered.get(0, 0);                     // returns 9 (border cell)
     * bordered.get(1, 1);                     // returns 1 (original top-left)
     * bordered.get(2, 2);                     // returns 4 (original bottom-right)
     *
     * // Asymmetric: 2 columns on the left only, no row padding
     * IntMatrix shifted = matrix.pad(0, 0, 2, 0, 7);
     * shifted.get(0, 0);                      // returns 7 (left padding)
     * shifted.get(0, 2);                      // returns 1 (original shifted right)
     *
     * matrix.pad(-1, 0, 0, 0, 9);         // throws IllegalArgumentException (negative padding)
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
     * @see #resize(int, int, int)
     */
    public IntMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight, final int defaultValue) throws IllegalArgumentException {
        checkPadding(padTop, padBottom, padLeft, padRight);

        if (padTop == 0 && padBottom == 0 && padLeft == 0 && padRight == 0) {
            return copy();
        }

        return copyWithPadding(padTop + rowCount + padBottom, padLeft + columnCount + padRight, padTop, padLeft, defaultValue);
    }

    /** Copies the retained rectangle and fills only the cells outside it. Both resize and pad validate the dimensions first. */
    private IntMatrix copyWithPadding(final int newRowCount, final int newColumnCount, final int padTop, final int padLeft, final int defaultValue) {
        if (newRowCount == 0 || newColumnCount == 0) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        final boolean fill = defaultValue != 0;
        final int[][] result = new int[newRowCount][];
        final int retainedRows = columnCount == 0 ? 0 : Math.min(rowCount, newRowCount - padTop);
        final int retainedColumns = Math.min(columnCount, newColumnCount - padLeft);
        final int rightStart = padLeft + retainedColumns;
        final boolean fillLeft = fill && padLeft > 0;
        final boolean fillRight = fill && rightStart < newColumnCount;

        for (int i = 0; i < retainedRows; i++) {
            final int[] row = new int[newColumnCount];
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
            final int[] row = new int[newColumnCount];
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.flipHorizontallyInPlace();
     * matrix.rowCopy(0);                      // returns [3, 2, 1]
     * matrix.get(1, 0);                       // returns 6
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{1}});
     * single.flipHorizontallyInPlace();
     * single.get(0, 0);                            // returns 1 (single column unchanged)
     * IntMatrix.empty().flipHorizontallyInPlace(); // no-op on empty matrix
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

        for (final int[] row : a) {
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * IntMatrix flipped = matrix.flipHorizontally();
     * flipped.rowCopy(0);                     // returns [3, 2, 1]
     * matrix.get(0, 0);                       // returns 1 (original unchanged)
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{5}});
     * single.flipHorizontally().get(0, 0);            // returns 5 (single column unchanged)
     * IntMatrix.empty().flipHorizontally().isEmpty(); // returns true
     * }</pre>
     *
     * @return a matrix of shape {@code rowCount x columnCount} with independent rows
     * @see #flipHorizontallyInPlace()
     * @see #flipVertically()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public IntMatrix flipHorizontally() {
        return reverseColumns(false);
    }

    /**
     * Returns a copy of this matrix with the rows in reverse order.
     * The element at {@code (i, j)} appears at {@code (rowCount - 1 - i, j)} in the result.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * IntMatrix flipped = matrix.flipVertically();
     * flipped.rowCopy(0);                     // returns [4, 5, 6]
     * matrix.rowCopy(0);                      // returns [1, 2, 3] (original unchanged)
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{1, 2}});
     * single.flipVertically().rowCopy(0);           // returns [1, 2] (single row unchanged)
     * IntMatrix.empty().flipVertically().isEmpty(); // returns true
     * }</pre>
     *
     * @return a matrix of shape {@code rowCount x columnCount} with independent rows
     * @see #flipVerticallyInPlace()
     * @see #flipHorizontally()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public IntMatrix flipVertically() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_INT_MATRIX;
        }

        final int[][] c = new int[rowCount][];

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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * IntMatrix rotated = matrix.rotate90();
     * rotated.rowCopy(0);                     // returns [7, 4, 1]
     * rotated.get(2, 2);                      // returns 3
     *
     * IntMatrix wide = IntMatrix.wrap(new int[][] {{1, 2, 3}});  // 1x3
     * IntMatrix tall = wide.rotate90();
     * tall.rowCount();                        // returns 3 (dimensions swapped to 3x1)
     * tall.get(0, 0);                         // returns 1
     * IntMatrix.empty().rotate90().isEmpty(); // returns true
     * }</pre>
     *
     * @return a matrix of shape {@code columnCount x rowCount} with independent rows
     * @see #rotate180()
     * @see #rotate270()
     * @see #transpose()
     */
    @Override
    public IntMatrix rotate90() {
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * IntMatrix rotated = matrix.rotate180();
     * rotated.rowCopy(0);                     // returns [9, 8, 7]
     * rotated.get(2, 2);                      // returns 1
     *
     * IntMatrix rect = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * rect.rotate180().rowCopy(0);             // returns [4, 3] (same dimensions)
     * IntMatrix.empty().rotate180().isEmpty(); // returns true
     * }</pre>
     *
     * @return a matrix of shape {@code rowCount x columnCount} with independent rows
     * @see #rotate90()
     * @see #rotate270()
     */
    @Override
    public IntMatrix rotate180() {
        return reverseColumns(true);
    }

    /** A half turn reverses both axes, so only the source row differs from a horizontal flip. */
    private IntMatrix reverseColumns(final boolean reverseRowOrder) {
        if (columnCount < 2) {
            return reverseRowOrder ? flipVertically() : copy();
        }

        final int[][] result = new int[rowCount][];
        final int lastColumn = columnCount - 1;

        for (int i = 0; i < rowCount; i++) {
            final int[] srcRow = a[reverseRowOrder ? rowCount - i - 1 : i];
            final int[] dstRow = new int[columnCount];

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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * IntMatrix rotated = matrix.rotate270();
     * rotated.rowCopy(0);                     // returns [3, 6, 9]
     * rotated.get(2, 2);                      // returns 7
     *
     * IntMatrix wide = IntMatrix.wrap(new int[][] {{1, 2, 3}});  // 1x3
     * IntMatrix tall = wide.rotate270();
     * tall.rowCount();                         // returns 3 (dimensions swapped to 3x1)
     * tall.get(0, 0);                          // returns 3
     * IntMatrix.empty().rotate270().isEmpty(); // returns true
     * }</pre>
     *
     * @return a matrix of shape {@code columnCount x rowCount} with independent rows
     * @see #rotate90()
     * @see #rotate180()
     * @see #transpose()
     */
    @Override
    public IntMatrix rotate270() {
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * IntMatrix transposed = matrix.transpose();
     * transposed.rowCount();                  // returns 3 (2x3 becomes 3x2)
     * transposed.get(0, 1);                   // returns 4 (was at (1,0))
     * transposed.rowCopy(2);                  // returns [3, 6]
     *
     * matrix.transpose().transpose().equals(matrix); // returns true (involution)
     * IntMatrix.empty().transpose().isEmpty();       // returns true
     * }</pre>
     *
     * @return a matrix of shape {@code columnCount x rowCount} with independent rows
     * @see #rotate90()
     * @see #rotate270()
     */
    @Override
    public IntMatrix transpose() {
        return transposeCopy(TransposeOrder.PLAIN);
    }

    /**
     * Copies columns into rows. A clockwise turn reverses the source rows, and a
     * counterclockwise turn reverses the destination rows.
     */
    private IntMatrix transposeCopy(final TransposeOrder order) {
        if (isEmpty()) {
            return newBlankResult(columnCount, rowCount);
        }

        final boolean reverseColumns = order == TransposeOrder.COUNTERCLOCKWISE;
        if (rowCount == 1) {
            // Initialize each one-cell row while allocating it, avoiding a second pass over the output.
            final int[] row = a[0];
            final int[][] vector = new int[columnCount][];
            for (int i = 0; i < columnCount; i++) {
                vector[i] = new int[] { row[reverseColumns ? columnCount - 1 - i : i] };
            }
            return wrapResult(vector, 1);
        }

        final int[][] result = newRows(columnCount, rowCount);
        final boolean reverseRows = order == TransposeOrder.CLOCKWISE;
        final boolean tiled = shouldTileTranspose(rowCount, columnCount);
        if (!tiled && rowCount <= columnCount) {
            // Read each source row once and keep the longer axis inside the loop.
            for (int j = 0; j < rowCount; j++) {
                final int[] srcRow = a[reverseRows ? rowCount - 1 - j : j];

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
    private static void transposeTile(final int[][] src, final int[][] dst, final int row, final int rowEnd, final int col, final int colEnd,
            final boolean reverseRows, final boolean reverseColumns) {
        if (reverseRows) {
            final int lastRow = src.length - 1;

            for (int i = col; i < colEnd; i++) {
                final int[] dstRow = dst[i];

                for (int j = row; j < rowEnd; j++) {
                    dstRow[j] = src[lastRow - j][i];
                }
            }
        } else {
            final int lastColumn = dst.length - 1;

            for (int i = col; i < colEnd; i++) {
                final int[] dstRow = dst[reverseColumns ? lastColumn - i : i];

                for (int j = row; j < rowEnd; j++) {
                    dstRow[j] = src[j][i];
                }
            }
        }
    }

    /**
     * Returns a matrix with the requested shape, preserving all elements in row-major order.
     * The requested shape must satisfy {@code (long) newRowCount * newColumnCount >= elementCount()}.
     * Trailing cells are filled with {@code 0}.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * IntMatrix reshaped = matrix.reshapeAndPad(3, 2);
     * reshaped.rowCopy(0);                    // returns [1, 2] -> [[1, 2], [3, 4], [5, 6]]
     * reshaped.get(2, 1);                     // returns 6
     *
     * IntMatrix extended = matrix.reshapeAndPad(2, 4);
     * extended.get(1, 2);                     // returns 0 (extra trailing cell) -> [[1,2,3,4],[5,6,0,0]]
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
    public IntMatrix reshapeAndPad(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        checkReshapeAndPadShape(newRowCount, newColumnCount);

        if (newRowCount == rowCount && newColumnCount == columnCount) {
            return copy();
        }

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        if (newColumnCount == columnCount) {
            final int[][] c = new int[newRowCount][];

            for (int i = 0; i < rowCount; i++) {
                c[i] = a[i].clone();
            }

            for (int i = rowCount; i < newRowCount; i++) {
                c[i] = new int[columnCount];
            }

            return wrapResult(c, columnCount);
        }

        if (newColumnCount == 1) {
            // Build each single-cell row directly. The shape check guarantees that
            // every source cell fits and that the destination index fits in an int.
            final int[][] c = new int[newRowCount][];
            int dest = 0;

            for (final int[] row : a) {
                for (final int value : row) {
                    c[dest++] = new int[] { value };
                }
            }

            while (dest < newRowCount) {
                c[dest++] = new int[1];
            }

            return wrapResult(c, 1);
        }

        final int[][] c = new int[newRowCount][];
        final int dataRows = (int) Math.ceilDiv(elementCount, newColumnCount);

        if (columnCount == 1) {
            // A scalar load avoids one arraycopy per source cell.
            int src = 0;

            for (int i = 0; i < dataRows; i++) {
                final int[] dstRow = new int[newColumnCount];
                final int limit = Math.min(newColumnCount, rowCount - src);

                for (int j = 0; j < limit; j++) {
                    dstRow[j] = a[src++][0];
                }

                c[i] = dstRow;
            }
        } else if (rowCount == 1) {
            final int[] srcRow = a[0];

            for (int i = 0; i < dataRows; i++) {
                final int offset = i * newColumnCount;
                final int[] dstRow = new int[newColumnCount];
                System.arraycopy(srcRow, offset, dstRow, 0, Math.min(newColumnCount, columnCount - offset));
                c[i] = dstRow;
            }
        } else {
            // Copy contiguous runs and finish each destination row while it is still hot.
            int srcRow = 0;
            int srcColumn = 0;

            for (int i = 0; i < dataRows; i++) {
                final int[] dstRow = new int[newColumnCount];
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
            c[i] = new int[newColumnCount];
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}});
     * IntMatrix repeated = matrix.repeatElements(2, 3);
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
    public IntMatrix repeatElements(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
        checkRepeatShape(rowRepeats, columnRepeats);

        if (rowRepeats == 1 && columnRepeats == 1) {
            return copy();
        }

        final int newRowCount = rowCount * rowRepeats;
        final int newColumnCount = columnCount * columnRepeats;

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        final int[][] c = new int[newRowCount][];

        for (int i = 0; i < rowCount; i++) {
            final int[] sourceRow = a[i];
            final int baseRow = i * rowRepeats;
            final int[] firstRepeatedRow;

            if (columnRepeats == 1) {
                firstRepeatedRow = sourceRow.clone();
            } else {
                firstRepeatedRow = new int[newColumnCount];
                int offset = 0;

                if (columnRepeats <= 8) {
                    // Inline short runs to avoid Arrays.fill call/range-check overhead per element.
                    for (int j = 0; j < columnCount; j++) {
                        final int value = sourceRow[j];

                        for (int r = 0; r < columnRepeats; r++) {
                            firstRepeatedRow[offset++] = value;
                        }
                    }
                } else {
                    for (int j = 0; j < columnCount; j++) {
                        final int value = sourceRow[j];
                        final int nextOffset = offset + columnRepeats;
                        if (value != 0) {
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix repeated = matrix.repeatMatrix(2, 3);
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
    public IntMatrix repeatMatrix(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
        checkRepeatShape(rowRepeats, columnRepeats);

        if (rowRepeats == 1 && columnRepeats == 1) {
            return copy();
        }

        final int newRowCount = rowCount * rowRepeats;
        final int newColumnCount = columnCount * columnRepeats;

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        final int[][] c = new int[newRowCount][];

        // Tile each source row once and immediately clone its vertical repeats while it stays hot in L1/L2.
        for (int j = 0; j < rowCount; j++) {
            final int[] tiledRow;

            if (columnRepeats == 1) {
                tiledRow = a[j].clone();
            } else {
                tiledRow = new int[newColumnCount];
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntList list = matrix.flatten();
     * list.size();                            // returns 4
     * list.get(0);                            // returns 1
     * list.get(3);                            // returns 4 (row-major order)
     *
     * IntMatrix.empty().flatten().size();               // returns 0
     * IntMatrix.wrap(new int[][] {{7}}).flatten().get(0); // returns 7 (single element)
     * }</pre>
     *
     * @return a list of {@link #elementCount()} elements in row-major order
     * @throws IllegalStateException if {@code elementCount()} exceeds {@link Integer#MAX_VALUE}
     * @see #rowMajorStream()
     * @see #mutateViaFlatArray(Throwables.Consumer)
     */
    @Override
    public IntList flatten() throws IllegalStateException {
        return isEmpty() ? new IntList(0) : IntList.of(copyRowMajor(a, 0, 0, flatArrayLength()));
    }

    /** Copies a non-empty row-major range ending at a row boundary. Only the first row can be partial. */
    private static int[] copyRowMajor(final int[][] rows, int row, final int column, final int length) {
        final int width = rows[row].length;
        if (column == 0 && length == width) {
            return rows[row].clone();
        }

        final int[] result = new int[length];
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{5, 3}, {4, 1}});
     * matrix.mutateViaFlatArray(arr -> java.util.Arrays.sort(arr));
     * matrix.rowCopy(0);                      // returns [1, 3]
     * matrix.rowCopy(1);                      // returns [4, 5] (sorted globally, placed back row-major)
     *
     * int[] captured = new int[1];
     * matrix.mutateViaFlatArray(arr -> captured[0] = arr.length);
     * int flattenedLength = captured[0];      // 4 (temporary array length)
     *
     * IntMatrix.empty().mutateViaFlatArray(arr -> { });  // zero rows: action is not invoked
     * }</pre>
     *
     * @param <E> the type of exception the action may throw
     * @param action the action to perform on the temporary array
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws IllegalStateException if {@code elementCount()} exceeds {@link Integer#MAX_VALUE}
     * @throws E if {@code action} throws while processing the array
     * @see #flatten()
     * @see Arrays#mutateViaFlatArray(int[][], Throwables.Consumer)
     */
    @Override
    public <E extends Exception> void mutateViaFlatArray(final Throwables.Consumer<? super int[], E> action)
            throws IllegalArgumentException, IllegalStateException, E {
        N.checkArgNotNull(action, cs.action);

        if (rowCount == 0) {
            return;
        }

        if (columnCount == 0) {
            action.accept(new int[0]);
            return;
        }

        final int[] flat = copyRowMajor(a, 0, 0, flatArrayLength());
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
     * IntMatrix a = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});      // 2x3
     * IntMatrix b = IntMatrix.wrap(new int[][] {{7, 8, 9}, {10, 11, 12}});   // 2x3
     * IntMatrix c = a.stackVertically(b);
     * c.rowCount();                           // returns 4
     * c.rowCopy(2);                           // returns [7, 8, 9]
     * c.get(3, 2);                            // returns 12
     *
     * IntMatrix mismatch = IntMatrix.wrap(new int[][] {{1, 2}});
     * a.stackVertically(mismatch);           // throws IllegalArgumentException (column count differs)
     * a.stackVertically((IntMatrix) null);   // throws IllegalArgumentException (other is null)
     * }</pre>
     *
     * @param other the matrix to place below this matrix
     * @return a matrix of shape {@code (rowCount + other.rowCount) x columnCount}
     * @throws IllegalArgumentException if {@code other} is {@code null}, has a different column count,
     *         or the combined row count exceeds {@code Integer.MAX_VALUE}
     * @see #stackHorizontally(IntMatrix)
     */
    @Override
    public IntMatrix stackVertically(final IntMatrix other) throws IllegalArgumentException {
        final int newRowCount = checkVerticalStackShape(other);

        if (newRowCount == 0 && columnCount == 0) {
            return EMPTY_INT_MATRIX;
        }

        final int[][] c = new int[newRowCount][];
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
     * IntMatrix a = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});      // 2x3
     * IntMatrix b = IntMatrix.wrap(new int[][] {{7, 8, 9}, {10, 11, 12}});   // 2x3
     * IntMatrix c = a.stackHorizontally(b);
     * c.columnCount();                        // returns 6
     * c.rowCopy(0);                           // returns [1, 2, 3, 7, 8, 9]
     * c.get(1, 5);                            // returns 12
     *
     * IntMatrix mismatch = IntMatrix.wrap(new int[][] {{1, 2, 3}});
     * a.stackHorizontally(mismatch);         // throws IllegalArgumentException (row count differs)
     * a.stackHorizontally((IntMatrix) null); // throws IllegalArgumentException (other is null)
     * }</pre>
     *
     * @param other the matrix to place to the right of this matrix
     * @return a matrix of shape {@code rowCount x (columnCount + other.columnCount)}
     * @throws IllegalArgumentException if {@code other} is {@code null}, has a different row count,
     *         or the combined column count exceeds {@code Integer.MAX_VALUE}
     * @see #stackVertically(IntMatrix)
     */
    @Override
    public IntMatrix stackHorizontally(final IntMatrix other) throws IllegalArgumentException {
        final int newColumnCount = checkHorizontalStackShape(other);

        if (columnCount == 0) {
            return other.copy();
        }

        if (other.columnCount == 0) {
            return copy();
        }

        final int[][] c = new int[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final int[] row = new int[newColumnCount];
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
     * <p>Each sum wraps modulo 2<sup>32</sup> on overflow.
     * Use {@link #addWidened(IntMatrix)} for the full {@code long} sum.
     * Use {@link #addExact(IntMatrix)} to throw {@link ArithmeticException} on overflow.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix a = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix b = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});
     * IntMatrix sum = a.add(b);
     * sum.get(0, 0);                          // returns 6
     * sum.get(1, 1);                          // returns 12 -> [[6, 8], [10, 12]]
     *
     * IntMatrix big = IntMatrix.wrap(new int[][] {{Integer.MAX_VALUE}});
     * big.add(IntMatrix.wrap(new int[][] {{1}})).get(0, 0); // returns -2147483648 (int overflow wraps)
     *
     * IntMatrix wrongShape = IntMatrix.wrap(new int[][] {{1, 2, 3}});
     * a.add(wrongShape);                     // throws IllegalArgumentException (different shapes)
     * a.add((IntMatrix) null);               // throws IllegalArgumentException (other is null)
     * }</pre>
     *
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise sum with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #addWidened(IntMatrix)
     * @see #addExact(IntMatrix)
     * @see #subtract(IntMatrix)
     * @see #zipWith(IntMatrix, Throwables.IntBinaryOperator)
     */
    public IntMatrix add(final IntMatrix other) throws IllegalArgumentException {
        return addOrSubtract(other, false);
    }

    /**
     * Adds corresponding cells of this matrix and {@code other}.
     * The matrices must have the same shape. Both inputs remain unchanged.
     * The sum is computed in {@code long}, which represents every possible sum exactly.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix a = IntMatrix.wrap(new int[][] {{Integer.MAX_VALUE, 2}});
     * IntMatrix b = IntMatrix.wrap(new int[][] {{1, 3}});
     * LongMatrix sum = a.addWidened(b);
     * sum.get(0, 0);                          // returns 2147483648L (exact, no int overflow)
     * sum.get(0, 1);                          // returns 5L
     *
     * a.addWidened((IntMatrix) null);         // throws IllegalArgumentException
     * }</pre>
     *
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise sum with the same shape as the inputs,
     *         or {@link LongMatrix#empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #add(IntMatrix)
     * @see #addExact(IntMatrix)
     * @see #subtractWidened(IntMatrix)
     */
    public LongMatrix addWidened(final IntMatrix other) throws IllegalArgumentException {
        return addOrSubtractWidened(other, false);
    }

    /**
     * Adds corresponding cells of this matrix and {@code other}.
     * The matrices must have the same shape. Both inputs remain unchanged.
     * The operation throws if any sum does not fit in an {@code int}, as {@link Math#addExact(int, int)} does.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix a = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix b = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});
     * IntMatrix sum = a.addExact(b);
     * sum.get(0, 0);                          // returns 6
     *
     * IntMatrix max = IntMatrix.wrap(new int[][] {{Integer.MAX_VALUE}});
     * max.addExact(IntMatrix.wrap(new int[][] {{1}})); // throws ArithmeticException (int overflow)
     * }</pre>
     *
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise sum with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @throws ArithmeticException if any sum overflows {@code int}
     * @see #add(IntMatrix)
     * @see #addWidened(IntMatrix)
     * @see #subtractExact(IntMatrix)
     */
    public IntMatrix addExact(final IntMatrix other) throws IllegalArgumentException, ArithmeticException {
        return addOrSubtractExact(other, false);
    }

    /**
     * Subtracts each cell of {@code other} from the corresponding cell of this matrix.
     * The matrices must have the same shape. Both inputs remain unchanged.
     *
     * <p>Each difference wraps modulo 2<sup>32</sup> on overflow.
     * Use {@link #subtractWidened(IntMatrix)} for the full {@code long} difference.
     * Use {@link #subtractExact(IntMatrix)} to throw {@link ArithmeticException} on overflow.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix a = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});
     * IntMatrix b = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix diff = a.subtract(b);
     * diff.get(0, 0);                         // returns 4
     * diff.get(1, 1);                         // returns 4 -> [[4, 4], [4, 4]]
     *
     * IntMatrix min = IntMatrix.wrap(new int[][] {{Integer.MIN_VALUE}});
     * min.subtract(IntMatrix.wrap(new int[][] {{1}})).get(0, 0); // returns 2147483647 (int overflow wraps)
     *
     * IntMatrix wrongShape = IntMatrix.wrap(new int[][] {{1, 2, 3}});
     * a.subtract(wrongShape);                // throws IllegalArgumentException (different shapes)
     * a.subtract((IntMatrix) null);          // throws IllegalArgumentException (other is null)
     * }</pre>
     *
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise difference with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #subtractWidened(IntMatrix)
     * @see #subtractExact(IntMatrix)
     * @see #add(IntMatrix)
     * @see #zipWith(IntMatrix, Throwables.IntBinaryOperator)
     */
    public IntMatrix subtract(final IntMatrix other) throws IllegalArgumentException {
        return addOrSubtract(other, true);
    }

    private IntMatrix addOrSubtract(final IntMatrix other, final boolean subtract) {
        checkSameShape(other, subtract ? "subtract" : "add");

        if (isEmpty() || (subtract && other == this)) {
            return newBlankResult(rowCount, columnCount);
        }

        final int[][] left = a;
        final int[][] right = other.a;
        final int[][] result = newRows(rowCount, columnCount);
        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES,
                    (fromRow, toRow, fromCol, toCol) -> addOrSubtractBlock(left, right, subtract, result, fromRow, toRow, fromCol, toCol));
        } else {
            addOrSubtractBlock(left, right, subtract, result, 0, rowCount, 0, columnCount);
        }

        return wrapResult(result, columnCount);
    }

    private static void addOrSubtractBlock(final int[][] left, final int[][] right, final boolean subtract, final int[][] result, final int fromRow,
            final int toRow, final int fromCol, final int toCol) {
        if (subtract) {
            for (int i = fromRow; i < toRow; i++) {
                final int[] row = left[i];
                final int[] otherRow = right[i];
                final int[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = row[j] - otherRow[j];
                }
            }
        } else {
            for (int i = fromRow; i < toRow; i++) {
                final int[] row = left[i];
                final int[] otherRow = right[i];
                final int[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = row[j] + otherRow[j];
                }
            }
        }
    }

    /**
     * Subtracts each cell of {@code other} from the corresponding cell of this matrix.
     * The matrices must have the same shape. Both inputs remain unchanged.
     * The difference is computed in {@code long}, which represents every possible difference exactly.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix a = IntMatrix.wrap(new int[][] {{Integer.MIN_VALUE, 5}});
     * IntMatrix b = IntMatrix.wrap(new int[][] {{1, 2}});
     * LongMatrix diff = a.subtractWidened(b);
     * diff.get(0, 0);                         // returns -2147483649L (exact, no int underflow)
     * diff.get(0, 1);                         // returns 3L
     *
     * a.subtractWidened((IntMatrix) null);    // throws IllegalArgumentException
     * }</pre>
     *
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise difference with the same shape as the inputs,
     *         or {@link LongMatrix#empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #subtract(IntMatrix)
     * @see #subtractExact(IntMatrix)
     * @see #addWidened(IntMatrix)
     */
    public LongMatrix subtractWidened(final IntMatrix other) throws IllegalArgumentException {
        return addOrSubtractWidened(other, true);
    }

    private LongMatrix addOrSubtractWidened(final IntMatrix other, final boolean subtract) {
        checkSameShape(other, subtract ? "subtract" : "add");

        if (isEmpty() || (subtract && other == this)) {
            return LongMatrix.newBlankResult(rowCount, columnCount);
        }

        final int[][] left = a;
        final int[][] right = other.a;
        final long[][] result = LongMatrix.newRows(rowCount, columnCount);
        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES,
                    (fromRow, toRow, fromCol, toCol) -> addOrSubtractWidenedBlock(left, right, subtract, result, fromRow, toRow, fromCol, toCol));
        } else {
            addOrSubtractWidenedBlock(left, right, subtract, result, 0, rowCount, 0, columnCount);
        }

        return LongMatrix.wrapResult(result, columnCount);
    }

    private static void addOrSubtractWidenedBlock(final int[][] left, final int[][] right, final boolean subtract, final long[][] result, final int fromRow,
            final int toRow, final int fromCol, final int toCol) {
        if (subtract) {
            for (int i = fromRow; i < toRow; i++) {
                final int[] row = left[i];
                final int[] otherRow = right[i];
                final long[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = (long) row[j] - otherRow[j];
                }
            }
        } else {
            for (int i = fromRow; i < toRow; i++) {
                final int[] row = left[i];
                final int[] otherRow = right[i];
                final long[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = (long) row[j] + otherRow[j];
                }
            }
        }
    }

    /**
     * Subtracts each cell of {@code other} from the corresponding cell of this matrix.
     * The matrices must have the same shape. Both inputs remain unchanged.
     * The operation throws if any difference does not fit in an {@code int}, as {@link Math#subtractExact(int, int)} does.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix a = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});
     * IntMatrix b = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix diff = a.subtractExact(b);
     * diff.get(0, 0);                         // returns 4
     *
     * IntMatrix min = IntMatrix.wrap(new int[][] {{Integer.MIN_VALUE}});
     * min.subtractExact(IntMatrix.wrap(new int[][] {{1}})); // throws ArithmeticException (int underflow)
     * }</pre>
     *
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise difference with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @throws ArithmeticException if any difference overflows {@code int}
     * @see #subtract(IntMatrix)
     * @see #subtractWidened(IntMatrix)
     * @see #addExact(IntMatrix)
     */
    public IntMatrix subtractExact(final IntMatrix other) throws IllegalArgumentException, ArithmeticException {
        return addOrSubtractExact(other, true);
    }

    /** Uses the same range checks for whole rows and for disjoint column bands. */
    private IntMatrix addOrSubtractExact(final IntMatrix other, final boolean subtract) throws ArithmeticException {
        checkSameShape(other, subtract ? "subtract" : "add");

        if (isEmpty() || (subtract && other == this)) {
            return newBlankResult(rowCount, columnCount);
        }

        final int[][] left = a;
        final int[][] right = other.a;
        final int cols = columnCount;

        // A tall result can have a large row table. Check for immediate overflow before allocating it in either mode.
        final int firstCell = addOrSubtractExactCell(left[0][0], right[0][0], subtract);

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            // Allocate rows as their first band starts; a shared cancellation flag lets sibling
            // workers stop promptly when any band overflows or throws an error.
            final int[][] result = new int[rowCount][];
            final AtomicBoolean failed = new AtomicBoolean();
            final BooleanSupplier cancelled = failed::get;
            Matrices.matrixMultiplyExactInParallel(rowCount, cols, Integer.BYTES, chunkWidth -> null, (noScratch, fromRow, toRow, fromCol,
                    toCol) -> addOrSubtractExactBlock(left, right, subtract, result, cols, fromRow, toRow, fromCol, toCol, failed, cancelled));

            return wrapResult(result, cols);
        }

        final int[][] result = new int[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final int[] row = left[i];
            final int[] otherRow = right[i];
            final int first = i == 0 ? firstCell : addOrSubtractExactCell(row[0], otherRow[0], subtract);
            final int[] dstRow = new int[cols];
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
     * After checking the first cell separately, {@link #addExact(IntMatrix)} and {@link #subtractExact(IntMatrix)}
     * check at most this many cells per chunk. Parallel workers poll for cancellation between chunks.
     */
    private static final int EXACT_ELEMENTWISE_CHUNK = 16384;

    /** The fewest cells for which {@link #addOrSubtractExactWideRange} is worth its setup. */
    private static final int MIN_EXACT_ELEMENTWISE_WIDTH = 16;

    private static int addOrSubtractExactCell(final int x, final int y, final boolean subtract) throws ArithmeticException {
        return Math.toIntExact(subtract ? (long) x - y : (long) x + y);
    }

    /**
     * Stores the sums or differences of cells {@code [from, to)} in {@code dstRow}.
     *
     * @throws ArithmeticException if a sum or difference does not fit in an {@code int}
     */
    private static void addOrSubtractExactRange(final int[] row, final int[] otherRow, final boolean subtract, final int[] dstRow, final int from, final int to)
            throws ArithmeticException {
        // Keep narrow rows out of the wide loop. If the JVM first compiles that loop for a few cells at a time, it does
        // not vectorize it, and wide rows then stay slow for as long as the program runs.
        if (to - from >= MIN_EXACT_ELEMENTWISE_WIDTH) {
            addOrSubtractExactWideRange(row, otherRow, subtract, dstRow, from, to);
            return;
        }

        for (int j = from; j < to; j++) {
            dstRow[j] = addOrSubtractExactCell(row[j], otherRow[j], subtract);
        }
    }

    /**
     * Stores the sums or differences of cells {@code [from, to)} in {@code dstRow}, then checks all of them at once.
     *
     * <p>{@link Math#addExact(int, int)} branches on every cell, which keeps the JVM from vectorizing the loop. In
     * frequently failing code, recent JVMs also replace its exception with a shared one that has no message.</p>
     *
     * @throws ArithmeticException if a sum or difference does not fit in an {@code int}
     */
    private static void addOrSubtractExactWideRange(final int[] row, final int[] otherRow, final boolean subtract, final int[] dstRow, final int from,
            final int to) throws ArithmeticException {
        // The sign bit is set once some result has overflowed. A sum overflows if its sign differs from the signs of
        // both operands, a difference if the operand signs differ and its own sign differs from the first one's.
        int overflow = 0;

        if (subtract) {
            for (int j = from; j < to; j++) {
                final int x = row[j];
                final int y = otherRow[j];
                final int difference = x - y;
                overflow |= (x ^ y) & (x ^ difference);
                dstRow[j] = difference;
            }
        } else {
            for (int j = from; j < to; j++) {
                final int x = row[j];
                final int y = otherRow[j];
                final int sum = x + y;
                overflow |= (x ^ sum) & (y ^ sum);
                dstRow[j] = sum;
            }
        }

        if (overflow < 0) {
            throw new ArithmeticException("integer overflow");
        }
    }

    /**
     * Length of the chunk of a single right-hand column that a matrix-vector product packs at a time (256 KB of
     * {@code int}s, which stays cache-resident across the left-hand rows): long enough to amortize the packing,
     * and bounded so the product needs no copy of the whole column.
     */
    private static final int MATRIX_VECTOR_CHUNK = Matrices.MAX_EXACT_VECTOR_PACK_BYTES / Integer.BYTES;

    /**
     * The most rows that an exact matrix-vector product whose column takes more than one {@link #MATRIX_VECTOR_CHUNK}
     * carries through all of its chunks before finishing any: only the last chunk finishes a row. With every row going
     * through the first chunk before any finished, a {@code 384 x 65537} product whose first row overflowed took 26-42 ms
     * instead of 4-6; packing the whole column instead held a copy of up to 4 MB, which the general kernel never needed,
     * enough to run a {@code 2 x 1048576} product out of a tight heap. Groups start small and grow up to this many, so an
     * overflow is found after a small multiple of the work up to its row, while the column is packed once per group and
     * the running sums stay within 32 KB.
     */
    private static final int MATRIX_VECTOR_ROW_GROUP = 1 << 12;

    /**
     * Copies {@code length} entries of the single right-hand column, starting at row {@code from}, into {@code rhs}.
     *
     * @param rightRows the right-hand rows, each of length {@code 1}
     * @param from the first right-hand row to copy
     * @param rhs the destination, at least {@code length} long
     * @param length the number of entries to copy
     */
    private static void packColumn(final int[][] rightRows, final int from, final int[] rhs, final int length) {
        for (int t = 0; t < length; t++) {
            rhs[t] = rightRows[from + t][0];
        }
    }

    /**
     * Adds the dot products of rows {@code [fromRow, toRow)} with one packed chunk of the right-hand column to
     * {@code result}, using 4-way unrolled wrapping {@code int} arithmetic.
     *
     * @param leftRows the left-hand rows
     * @param rhs the packed chunk, holding right-hand rows {@code [chunkStart, chunkStart + chunkLength)}
     * @param result the single-column result rows, accumulated in place
     * @param fromRow the first row, inclusive
     * @param toRow the last row, exclusive
     * @param chunkStart the inner index of {@code rhs[0]}
     * @param chunkLength the number of packed entries
     */
    private static void accumulateMatrixVector(final int[][] leftRows, final int[] rhs, final int[][] result, final int fromRow, final int toRow,
            final int chunkStart, final int chunkLength) {
        final int unrolledLimit = chunkLength & ~3;

        for (int i = fromRow; i < toRow; i++) {
            final int[] row = leftRows[i];
            int sum0 = result[i][0];
            int sum1 = 0;
            int sum2 = 0;
            int sum3 = 0;
            int t = 0;

            // 4-way unrolled dot product breaks the serial add dependency chain across four accumulators.
            for (; t < unrolledLimit; t += 4) {
                final int rowOffset = chunkStart + t;
                sum0 += row[rowOffset] * rhs[t];
                sum1 += row[rowOffset + 1] * rhs[t + 1];
                sum2 += row[rowOffset + 2] * rhs[t + 2];
                sum3 += row[rowOffset + 3] * rhs[t + 3];
            }

            int sum = (sum0 + sum1) + (sum2 + sum3);

            for (; t < chunkLength; t++) {
                sum += row[chunkStart + t] * rhs[t];
            }

            result[i][0] = sum;
        }
    }

    /**
     * Adds the widened {@code long} dot products of rows {@code [fromRow, toRow)} with one packed chunk of the
     * right-hand column to {@code result}, using 4-way unrolled wrapping {@code long} arithmetic.
     *
     * @param leftRows the left-hand rows
     * @param rhs the packed chunk, holding right-hand rows {@code [chunkStart, chunkStart + chunkLength)}
     * @param result the single-column widened result rows, accumulated in place
     * @param fromRow the first row, inclusive
     * @param toRow the last row, exclusive
     * @param chunkStart the inner index of {@code rhs[0]}
     * @param chunkLength the number of packed entries
     */
    private static void accumulateMatrixVectorWidened(final int[][] leftRows, final int[] rhs, final long[][] result, final int fromRow, final int toRow,
            final int chunkStart, final int chunkLength) {
        final int unrolledLimit = chunkLength & ~3;

        for (int i = fromRow; i < toRow; i++) {
            final int[] row = leftRows[i];
            long sum0 = result[i][0];
            long sum1 = 0L;
            long sum2 = 0L;
            long sum3 = 0L;
            int t = 0;

            // 4-way unrolled widened dot product breaks the serial add dependency chain across four accumulators.
            for (; t < unrolledLimit; t += 4) {
                final int rowOffset = chunkStart + t;
                sum0 += (long) row[rowOffset] * rhs[t];
                sum1 += (long) row[rowOffset + 1] * rhs[t + 1];
                sum2 += (long) row[rowOffset + 2] * rhs[t + 2];
                sum3 += (long) row[rowOffset + 3] * rhs[t + 3];
            }

            long sum = (sum0 + sum1) + (sum2 + sum3);

            for (; t < chunkLength; t++) {
                sum += (long) row[chunkStart + t] * rhs[t];
            }

            result[i][0] = sum;
        }
    }

    /**
     * Returns the matrix product of this matrix and {@code other}.
     * The column count of this matrix must equal the row count of {@code other}.
     * Result cell {@code (i, j)} is the dot product of row {@code i} of this matrix and
     * column {@code j} of {@code other}. Both inputs remain unchanged.
     *
     * <p>For element-wise multiplication, use {@link #zipWith(IntMatrix, Throwables.IntBinaryOperator)}.</p>
     *
     * <p><b>Overflow:</b> each result holds the low 32 bits of the mathematical dot product,
     * so values wrap modulo 2<sup>32</sup>. {@link #matrixMultiplyWidened(IntMatrix)} keeps the low
     * 64 bits, just as multiplying the {@link #toLongMatrix()} conversions would. Even a {@code long}
     * can overflow here. For example, two terms of {@code (long) Integer.MIN_VALUE * Integer.MIN_VALUE}
     * sum to 2<sup>63</sup>. To check the completed values, use {@link #matrixMultiplyExact(IntMatrix)}
     * or {@link #matrixMultiplyWidenedExact(IntMatrix)}.</p>
     *
     * <p>The operation may be performed in parallel for large matrices. With {@link ParallelMode#AUTO},
     * outer products (one column on the left) estimate work from nonzero left factors because zero
     * factors skip an entire output row.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix a = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix b = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});
     * IntMatrix product = a.matrixMultiply(b);
     * product.get(0, 0);                      // returns 19 (1*5 + 2*7)
     * product.get(1, 1);                      // returns 50 -> [[19, 22], [43, 50]]
     *
     * IntMatrix m2x3 = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});      // 2x3
     * IntMatrix m3x2 = IntMatrix.wrap(new int[][] {{7, 8}, {9, 10}, {11, 12}}); // 3x2
     * m2x3.matrixMultiply(m3x2).rowCount();                                   // returns 2 (result is 2x2)
     *
     * a.matrixMultiply(m3x2);                        // throws IllegalArgumentException (a.columnCount=2 != m3x2.rowCount=3)
     * a.matrixMultiply((IntMatrix) null);            // throws IllegalArgumentException (other is null)
     * }</pre>
     *
     * @param other the right operand, with one row for each column of this matrix
     * @return the product of shape {@code this.rowCount x other.columnCount}. If the inner
     *         dimension is zero, all output cells are zero. A {@code 0 x 0} product uses {@link #empty()}.
     * @throws IllegalArgumentException if {@code other} is {@code null} or {@code this.columnCount != other.rowCount}
     * @see #matrixMultiplyWidened(IntMatrix)
     * @see #matrixMultiplyWidenedExact(IntMatrix)
     * @see #matrixMultiplyExact(IntMatrix)
     */
    public IntMatrix matrixMultiply(final IntMatrix other) throws IllegalArgumentException {
        final int newColumnCount = checkProductShape(other);

        if (isEmpty() || newColumnCount == 0) {
            return newBlankResult(rowCount, newColumnCount);
        }

        if (rowCount == 1 && newColumnCount == 1) {
            return wrapResult(new int[][] { { (int) dotProduct(a[0], other.a) } }, 1);
        }

        final int[][] otherData = other.a;

        if (newColumnCount == 1 && columnCount > 1) {
            final boolean inParallel = Matrices.shouldRunMatrixMultiplyInParallel(this, 1);
            if (!inParallel && rowCount == 2) {
                // Both rows can share each right-hand load without packing the column.
                final int[] first = a[0];
                final int[] second = a[1];
                int sum0 = 0;
                int sum1 = 0;
                for (int k = 0; k < columnCount; k++) {
                    final int factor = otherData[k][0];
                    sum0 += first[k] * factor;
                    sum1 += second[k] * factor;
                }
                return wrapResult(new int[][] { { sum0 }, { sum1 } }, 1);
            }

            // Pack the single right-hand column in bounded cache-resident chunks so every row computes a contiguous
            // dot product instead of chasing otherData[k][0] row pointers on every inner step.
            final int[][] result = newRows(rowCount, 1);
            final int[] rhs = new int[Math.min(columnCount, MATRIX_VECTOR_CHUNK)];

            for (int k0 = 0; k0 < columnCount;) {
                final int chunkLength = Math.min(rhs.length, columnCount - k0);
                packColumn(otherData, k0, rhs, chunkLength);
                final int chunkStart = k0;

                if (inParallel) {
                    Matrices.matrixMultiplyInParallel(rowCount, 1, Integer.BYTES, (fromRowIndex, toRowIndex, fromColumnIndex,
                            toColumnIndex) -> accumulateMatrixVector(a, rhs, result, fromRowIndex, toRowIndex, chunkStart, chunkLength));
                } else {
                    accumulateMatrixVector(a, rhs, result, 0, rowCount, chunkStart, chunkLength);
                }

                k0 += chunkLength;
            }

            return wrapResult(result, 1);
        }

        final int[][] result = newRows(rowCount, newColumnCount);

        final boolean inParallel = columnCount == 1 ? Matrices.shouldRunOuterProductInParallel(this, newColumnCount, i -> a[i][0] != 0)
                : Matrices.shouldRunMatrixMultiplyInParallel(this, newColumnCount);

        if (inParallel) {
            final int[][] leftRows = a;
            final int commonCount = columnCount;

            Matrices.matrixMultiplyInParallel(rowCount, newColumnCount, Integer.BYTES, (fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> {
                final int blockRows = toRowIndex - fromRowIndex;
                final int blockCols = toColumnIndex - fromColumnIndex;

                if (blockRows >= 32
                        && shouldTileMatrixMultiply(Math.max(blockRows, 64), commonCount, blockCols, 64, Integer.BYTES, MATRIX_MULTIPLY_TILE_MIN_RIGHT_BYTES)) {
                    multiplyTiled(leftRows, otherData, result, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, commonCount);
                } else {
                    multiplyBlock(leftRows, otherData, result, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, commonCount);
                }
            });
        } else if (shouldTileMatrixMultiply(rowCount, columnCount, newColumnCount, 64, Integer.BYTES, MATRIX_MULTIPLY_TILE_MIN_RIGHT_BYTES)) {
            multiplyTiled(a, otherData, result, 0, rowCount, 0, newColumnCount, columnCount);
        } else {
            multiplyBlock(a, otherData, result, 0, rowCount, 0, newColumnCount, columnCount);
        }

        return wrapResult(result, newColumnCount);
    }

    // Both sequential and parallel callers pass a zero-filled block. An outer product has
    // only one term per cell, so it can store the product directly without loading the result.
    private static void multiplyBlock(final int[][] left, final int[][] right, final int[][] result, final int fromRow, final int toRow, final int fromColumn,
            final int toColumn, final int innerCount) {
        if (innerCount == 1) {
            final int[] rightRow = right[0];

            for (int i = fromRow; i < toRow; i++) {
                final int factor = left[i][0];
                if (factor == 0) {
                    continue;
                }

                final int[] resultRow = result[i];
                if (factor == 1) {
                    System.arraycopy(rightRow, fromColumn, resultRow, fromColumn, toColumn - fromColumn);
                    continue;
                }

                for (int j = fromColumn; j < toColumn; j++) {
                    resultRow[j] = factor * rightRow[j];
                }
            }

            return;
        }

        for (int i = fromRow; i < toRow; i++) {
            final int[] leftRow = left[i];
            final int[] resultRow = result[i];

            for (int k = 0; k < innerCount; k++) {
                final int factor = leftRow[k];
                if (factor == 0) {
                    continue;
                }

                final int[] rightRow = right[k];
                for (int j = fromColumn; j < toColumn; j++) {
                    resultRow[j] += factor * rightRow[j];
                }
            }
        }
    }

    // With only one output cell, packing the right column cannot benefit another row.
    // A 64-bit sum preserves the low 32 bits even if it wraps. Exact callers prove the sum fits in long first.
    private static long dotProduct(final int[] leftRow, final int[][] rightRows) {
        long sum = 0L;
        for (int k = 0; k < leftRow.length;) {
            while (k < leftRow.length && leftRow[k] == 0) {
                k++;
            }
            if (k == leftRow.length) {
                break;
            }

            // Periodic spikes can hit the start, middle and end of every block. Check
            // full groups for gaps and leave any partial group to the sparse loop.
            final int limit = leftRow.length - (leftRow.length - k) % Matrices.DOT_PRODUCT_GROUP_SIZE;
            int end = k;
            dense: while (end < limit && leftRow[end] != 0) {
                final int next = Matrices.nextChunkEnd(end, limit, Matrices.DENSE_DOT_PRODUCT_CHUNK);
                if (leftRow[(end + next) >>> 1] == 0 || leftRow[next - 1] == 0) {
                    break;
                }
                // A nonzero first sample is enough for this group. Otherwise, check five
                // more positions, both even and odd, before switching to per-term zero checks.
                for (int i = end; i < next; i += Matrices.DOT_PRODUCT_GROUP_SIZE) {
                    if (leftRow[i + 2] == 0 && (leftRow[i + 7] | leftRow[i + 12] | leftRow[i + 17] | leftRow[i + 22] | leftRow[i + 27]) == 0) {
                        break dense;
                    }
                }
                end = next;
            }

            if (end > k) {
                for (; k < end; k++) {
                    sum += (long) leftRow[k] * rightRows[k][0];
                }
            } else {
                // A short cluster may precede a long gap. Resume skipping zeros promptly.
                final int sparseEnd = Matrices.nextChunkEnd(k, leftRow.length, Matrices.SPARSE_DOT_PRODUCT_CHUNK);
                for (; k < sparseEnd; k++) {
                    final long factor = leftRow[k];
                    if (factor != 0) {
                        sum += factor * rightRows[k][0];
                    }
                }
            }
        }
        return sum;
    }

    /**
     * Cache-blocked {@code int} matrix product over {@code [fromRow, toRow) x [fromCol, toCol)}, keeping an
     * {@code IB x JB} result tile (~32 KB) resident in L1 and a {@code KB x JB} right-hand panel hot in L1/L2
     * across all {@code IB} rows. Shared by both sequential and parallel kernels when the right-hand slice
     * outgrows L2. Addition is associative modulo 2<sup>32</sup>, and {@code k} runs in ascending order.
     *
     * @param leftRows the left-hand rows
     * @param rightRows the right-hand rows
     * @param result the destination rows to accumulate into
     * @param fromRow the first result row, inclusive
     * @param toRow the last result row, exclusive
     * @param fromCol the first result column, inclusive
     * @param toCol the last result column, exclusive
     * @param commonCount the shared inner dimension
     */
    static void multiplyTiled(final int[][] leftRows, final int[][] rightRows, final int[][] result, final int fromRow, final int toRow, final int fromCol,
            final int toCol, final int commonCount) {
        final int ib = 32;
        final int kb = 64;
        final int jb = 256;

        for (int i0 = fromRow; i0 < toRow;) {
            final int iEnd = toRow - i0 > ib ? i0 + ib : toRow;

            for (int j0 = fromCol; j0 < toCol;) {
                final int jEnd = toCol - j0 > jb ? j0 + jb : toCol;

                for (int k0 = 0; k0 < commonCount;) {
                    final int kEnd = commonCount - k0 > kb ? k0 + kb : commonCount;

                    for (int i = i0; i < iEnd; i++) {
                        final int[] row = leftRows[i];
                        final int[] resultRow = result[i];

                        for (int k = k0; k < kEnd; k++) {
                            final int aik = row[k];

                            if (aik == 0) {
                                continue;
                            }

                            final int[] otherRow = rightRows[k];

                            for (int j = j0; j < jEnd; j++) {
                                resultRow[j] += aik * otherRow[j];
                            }
                        }
                    }

                    k0 = kEnd;
                }

                j0 = jEnd;
            }

            i0 = iEnd;
        }
    }

    /**
     * Multiplies this matrix by {@code other} using {@code long} products and accumulators.
     * The widened result avoids all per-product {@code int} overflow (every single product fits in a
     * {@code long}), but the accumulated dot product can still overflow {@code long} and wrap &mdash; two
     * terms are enough: {@code [[Integer.MIN_VALUE, Integer.MIN_VALUE]]} times its transpose is
     * 2<sup>63</sup>, which wraps to {@code Long.MIN_VALUE}. Use {@link #matrixMultiplyWidenedExact(IntMatrix)}
     * when that overflow must be reported.
     *
     * <p>The operation may be performed in parallel for large matrices. With {@link ParallelMode#AUTO},
     * outer products (one column on the left) estimate work from nonzero left factors because zero
     * factors skip an entire output row.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix a = IntMatrix.wrap(new int[][] {{100_000, 200_000}});
     * IntMatrix b = IntMatrix.wrap(new int[][] {{100_000}, {200_000}});
     * LongMatrix product = a.matrixMultiplyWidened(b);
     * product.get(0, 0);                      // returns 50_000_000_000L (exceeds int range)
     *
     * a.matrixMultiplyWidened((IntMatrix) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param other the right operand, with one row for each column of this matrix
     * @return the widened product of shape {@code this.rowCount x other.columnCount}. If the inner
     *         dimension is zero, all output cells are zero. A {@code 0 x 0} product uses {@link LongMatrix#empty()}.
     * @throws IllegalArgumentException if {@code other} is {@code null} or {@code this.columnCount != other.rowCount}
     * @see #matrixMultiply(IntMatrix)
     * @see #matrixMultiplyWidenedExact(IntMatrix)
     * @see #matrixMultiplyExact(IntMatrix)
     */
    public LongMatrix matrixMultiplyWidened(final IntMatrix other) throws IllegalArgumentException {
        final int newColumnCount = checkProductShape(other);

        if (isEmpty() || newColumnCount == 0) {
            return LongMatrix.newBlankResult(rowCount, newColumnCount);
        }

        if (rowCount == 1 && newColumnCount == 1) {
            return LongMatrix.wrapResult(new long[][] { { dotProduct(a[0], other.a) } }, 1);
        }

        final int[][] otherArray = other.a;

        if (newColumnCount == 1 && columnCount > 1) {
            final boolean inParallel = Matrices.shouldRunMatrixMultiplyInParallel(this, 1);
            if (!inParallel && rowCount == 2) {
                // Both rows can share each right-hand load without packing the column.
                final int[] first = a[0];
                final int[] second = a[1];
                long sum0 = 0;
                long sum1 = 0;
                for (int k = 0; k < columnCount; k++) {
                    final long factor = otherArray[k][0];
                    sum0 += first[k] * factor;
                    sum1 += second[k] * factor;
                }
                return LongMatrix.wrapResult(new long[][] { { sum0 }, { sum1 } }, 1);
            }

            // Pack the single right-hand column in bounded cache-resident chunks so every row computes a contiguous
            // widened dot product instead of chasing otherArray[k][0] row pointers on every inner step.
            final long[][] result = LongMatrix.newRows(rowCount, 1);
            final int[] rhs = new int[Math.min(columnCount, MATRIX_VECTOR_CHUNK)];

            for (int k0 = 0; k0 < columnCount;) {
                final int chunkLength = Math.min(rhs.length, columnCount - k0);
                packColumn(otherArray, k0, rhs, chunkLength);
                final int chunkStart = k0;

                if (inParallel) {
                    Matrices.matrixMultiplyInParallel(rowCount, 1, Long.BYTES, (fromRowIndex, toRowIndex, fromColumnIndex,
                            toColumnIndex) -> accumulateMatrixVectorWidened(a, rhs, result, fromRowIndex, toRowIndex, chunkStart, chunkLength));
                } else {
                    accumulateMatrixVectorWidened(a, rhs, result, 0, rowCount, chunkStart, chunkLength);
                }

                k0 += chunkLength;
            }

            return LongMatrix.wrapResult(result, 1);
        }

        final long[][] result = LongMatrix.newRows(rowCount, newColumnCount);

        final boolean inParallel = columnCount == 1 ? Matrices.shouldRunOuterProductInParallel(this, newColumnCount, i -> a[i][0] != 0)
                : Matrices.shouldRunMatrixMultiplyInParallel(this, newColumnCount);

        if (inParallel) {
            final int[][] leftRows = a;
            final int commonCount = columnCount;

            Matrices.matrixMultiplyInParallel(rowCount, newColumnCount, Long.BYTES, (fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> {
                final int blockRows = toRowIndex - fromRowIndex;
                final int blockCols = toColumnIndex - fromColumnIndex;

                if (blockRows >= 32
                        && shouldTileMatrixMultiply(Math.max(blockRows, 64), commonCount, blockCols, 64, Integer.BYTES, MATRIX_MULTIPLY_TILE_MIN_RIGHT_BYTES)) {
                    multiplyWidenedTiled(leftRows, otherArray, result, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, commonCount);
                } else {
                    multiplyWidenedBlock(leftRows, otherArray, result, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, commonCount);
                }
            });
        } else if (shouldTileMatrixMultiply(rowCount, columnCount, newColumnCount, 64, Integer.BYTES, MATRIX_MULTIPLY_TILE_MIN_RIGHT_BYTES)) {
            multiplyWidenedTiled(a, otherArray, result, 0, rowCount, 0, newColumnCount, columnCount);
        } else {
            multiplyWidenedBlock(a, otherArray, result, 0, rowCount, 0, newColumnCount, columnCount);
        }

        return LongMatrix.wrapResult(result, newColumnCount);
    }

    // Both sequential and parallel callers pass a zero-filled block. An outer product has
    // only one term per cell, so it can store the product directly without loading the result.
    private static void multiplyWidenedBlock(final int[][] left, final int[][] right, final long[][] result, final int fromRow, final int toRow,
            final int fromColumn, final int toColumn, final int innerCount) {
        if (innerCount == 1) {
            final int[] rightRow = right[0];

            for (int i = fromRow; i < toRow; i++) {
                final long factor = left[i][0];
                if (factor == 0) {
                    continue;
                }

                final long[] resultRow = result[i];
                for (int j = fromColumn; j < toColumn; j++) {
                    resultRow[j] = factor * rightRow[j];
                }
            }

            return;
        }

        for (int i = fromRow; i < toRow; i++) {
            final int[] leftRow = left[i];
            final long[] resultRow = result[i];

            for (int k = 0; k < innerCount; k++) {
                final long factor = leftRow[k];
                if (factor == 0) {
                    continue;
                }

                final int[] rightRow = right[k];
                for (int j = fromColumn; j < toColumn; j++) {
                    resultRow[j] += factor * rightRow[j];
                }
            }
        }
    }

    /**
     * Cache-blocked widened {@code long} matrix product over {@code [fromRow, toRow) x [fromCol, toCol)},
     * keeping an {@code IB x JB} {@code long} result tile (~32 KB) in L1 and a {@code KB x JB} {@code int}
     * right-hand panel (~32 KB) hot in L1/L2 across all {@code IB} rows. Shared by sequential and parallel kernels.
     *
     * @param leftRows the left-hand {@code int} rows
     * @param rightRows the right-hand {@code int} rows
     * @param result the destination {@code long} rows to accumulate into
     * @param fromRow the first result row, inclusive
     * @param toRow the last result row, exclusive
     * @param fromCol the first result column, inclusive
     * @param toCol the last result column, exclusive
     * @param commonCount the shared inner dimension
     */
    static void multiplyWidenedTiled(final int[][] leftRows, final int[][] rightRows, final long[][] result, final int fromRow, final int toRow,
            final int fromCol, final int toCol, final int commonCount) {
        final int ib = 32;
        final int kb = 64;
        final int jb = 128;

        for (int i0 = fromRow; i0 < toRow;) {
            final int iEnd = toRow - i0 > ib ? i0 + ib : toRow;

            for (int j0 = fromCol; j0 < toCol;) {
                final int jEnd = toCol - j0 > jb ? j0 + jb : toCol;

                for (int k0 = 0; k0 < commonCount;) {
                    final int kEnd = commonCount - k0 > kb ? k0 + kb : commonCount;

                    for (int i = i0; i < iEnd; i++) {
                        final int[] leftRow = leftRows[i];
                        final long[] resultRow = result[i];

                        for (int k = k0; k < kEnd; k++) {
                            final long left = leftRow[k];

                            if (left == 0) {
                                continue;
                            }

                            final int[] otherRow = rightRows[k];

                            for (int j = j0; j < jEnd; j++) {
                                resultRow[j] += left * otherRow[j];
                            }
                        }
                    }

                    k0 = kEnd;
                }

                j0 = jEnd;
            }

            i0 = iEnd;
        }
    }

    /** Bound classification for exact matrix products: at least one operand is all zeros. */
    private static final int PRODUCT_ALL_ZERO = 0;

    /** Bound classification for exact matrix products: dot products provably fit in {@code int}. */
    private static final int PRODUCT_FITS_IN_INT = 1;

    /** Bound classification for exact matrix products: dot products provably fit in {@code long} without carry tracking. */
    private static final int PRODUCT_FITS_IN_LONG = 2;

    /** Bound classification for exact matrix products: partial or final sums may exceed {@code long}. */
    private static final int PRODUCT_MAY_OVERFLOW_LONG = 3;

    /**
     * Multiplies this matrix by {@code other} using {@code long} arithmetic and returns the exact product,
     * or reports an overflow if a finished dot product does not fit in a {@code long}.
     *
     * <p>Only finished cell values are checked. A partial sum may pass the {@code long} range as long as
     * later terms bring it back: the product of {@code [[MIN, MIN, MIN]]} and
     * {@code [[MIN], [MIN], [MAX]]} (with {@code MIN}/{@code MAX} the {@code int} bounds) is exactly
     * {@code 4611686020574871552}, although its first two terms alone already sum to 2<sup>63</sup>.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p>For wide results, the checked accumulation uses bounded chunks of columns. Each chunk
     * includes the full inner dimension, so only the completed dot products are checked for overflow.
     * For a two-row matrix times a column vector, both dot products share one pass over the column
     * without copying it.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix a = IntMatrix.wrap(new int[][] {{100_000, 200_000}});
     * IntMatrix b = IntMatrix.wrap(new int[][] {{100_000}, {200_000}});
     * LongMatrix product = a.matrixMultiplyWidenedExact(b);
     * product.get(0, 0);                      // returns 50_000_000_000L
     *
     * IntMatrix row = IntMatrix.wrap(new int[][] {{Integer.MIN_VALUE, Integer.MIN_VALUE}});
     * row.matrixMultiplyWidenedExact(row.transpose()); // throws ArithmeticException (long overflow)
     * }</pre>
     *
     * @param other the right operand, with one row for each column of this matrix
     * @return the exact product of shape {@code this.rowCount x other.columnCount}. If the inner
     *         dimension is zero, all output cells are zero. A {@code 0 x 0} product uses {@link LongMatrix#empty()}.
     * @throws IllegalArgumentException if {@code other} is {@code null} or {@code this.columnCount != other.rowCount}
     * @throws ArithmeticException if a finished dot product does not fit in a {@code long}
     * @see #matrixMultiply(IntMatrix)
     * @see #matrixMultiplyWidened(IntMatrix)
     * @see #matrixMultiplyExact(IntMatrix)
     */
    public LongMatrix matrixMultiplyWidenedExact(final IntMatrix other) throws IllegalArgumentException, ArithmeticException {
        final int resultColumnCount = checkProductShape(other);

        // A zero-row result can still have billions of columns. Skip the per-column carry buffers.
        if (isEmpty() || resultColumnCount == 0) {
            return LongMatrix.newBlankResult(rowCount, resultColumnCount);
        }

        // A single int * int term has magnitude <= 2^62 < Long.MAX_VALUE and cannot overflow long.
        if (columnCount == 1) {
            return matrixMultiplyWidened(other);
        }

        if (rowCount == 1 && resultColumnCount == 1) {
            return LongMatrix.wrapResult(new long[][] { { multiplyWidenedExactCell(a[0], other.a, columnCount) } }, 1);
        }

        if (rowCount == 2 && resultColumnCount == 1) {
            final long[] pair = multiplyExactVectorPair(a, other.a);
            return LongMatrix.wrapResult(new long[][] { { pair[0] }, { pair[1] } }, 1);
        }

        final int overflowBound = classifyProductOverflow(a, other.a, columnCount);

        if (overflowBound == PRODUCT_ALL_ZERO) {
            return LongMatrix.newBlankResult(rowCount, resultColumnCount);
        }

        if (overflowBound <= PRODUCT_FITS_IN_LONG) {
            return matrixMultiplyWidened(other);
        }

        if (rowCount > Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH) {
            // Avoid allocating a large table of row references for a product that overflows in its first cell.
            multiplyWidenedExactCell(a[0], other.a, columnCount);
        }

        final int[] packedColumn = packExactVector(other.a, columnCount, resultColumnCount);
        final boolean inParallel = Matrices.shouldRunMatrixMultiplyInParallel(this, resultColumnCount);

        if (inParallel || resultColumnCount > Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH) {
            return LongMatrix.wrapResult(multiplyWidenedExactInBands(a, other.a, packedColumn, rowCount, columnCount, resultColumnCount, inParallel),
                    resultColumnCount);
        }

        // The row loop lives in a method of its own: next to the early returns above, C2 compiled it about 1.3x slower.
        return LongMatrix.wrapResult(multiplyWidenedExactRows(a, other.a, packedColumn, rowCount, columnCount, resultColumnCount), resultColumnCount);
    }

    /**
     * Computes a dot product against the first right-hand column without allocating scratch space.
     * The local carry allows partial sums outside the {@code long} range as long as the finished sum fits.
     */
    private static long multiplyWidenedExactCell(final int[] leftRow, final int[][] rightRows, final int innerCount) throws ArithmeticException {
        long sum = 0L;
        int carry = 0;

        for (int k = 0; k < innerCount; k++) {
            final long left = leftRow[k];

            if (left == 0L) {
                continue;
            }

            final long term = left * rightRows[k][0];
            final long next = sum + term;
            carry += (int) ((((sum ^ next) & (term ^ next)) >> 63) & ((term >> 63) | 1));
            sum = next;
        }

        if (carry != 0) {
            throw new ArithmeticException("long overflow");
        }

        return sum;
    }

    /**
     * Computes both cells of a two-row exact matrix-vector product in one pass. Reading the column once avoids
     * scanning both operands to classify overflow and then copying the column for only two rows.
     * The low and high halves of each signed product are summed separately, as in {@link #multiplyExactPackedCell}.
     * Even with {@link Integer#MAX_VALUE} terms the unsigned low halves sum to less than 2^63, and the signed
     * high halves, including the carry from the low halves, also fit in a {@code long}.
     *
     * @return the two completed dot products in row order
     * @throws ArithmeticException if either completed dot product exceeds the signed {@code long} range
     */
    private static long[] multiplyExactVectorPair(final int[][] left, final int[][] right) {
        final int[] first = left[0];
        final int[] second = left[1];
        long low0 = 0;
        long high0 = 0;
        long low1 = 0;
        long high1 = 0;

        for (int k = 0; k < first.length; k++) {
            final int x = first[k];
            final int y = second[k];
            if ((x | y) == 0) {
                continue;
            }

            final long factor = right[k][0];
            final long term0 = x * factor;
            final long term1 = y * factor;
            low0 += term0 & 0xFFFFFFFFL;
            high0 += term0 >> 32;
            low1 += term1 & 0xFFFFFFFFL;
            high1 += term1 >> 32;
        }

        high0 += low0 >>> 32;
        high1 += low1 >>> 32;
        if ((int) high0 != high0 || (int) high1 != high1) {
            throw new ArithmeticException("long overflow");
        }

        return new long[] { (high0 << 32) | (low0 & 0xFFFFFFFFL), (high1 << 32) | (low1 & 0xFFFFFFFFL) };
    }

    /**
     * Copies the right-hand column for {@link #multiplyExactPackedCell} when at least three rows can share it.
     * One- and two-row vector products have already read the column directly.
     *
     * @param rightRows the right-hand rows
     * @param innerCount the shared inner dimension
     * @param resultColumnCount the number of result columns
     * @return the column, or {@code null} to read the right-hand rows directly
     */
    private static int[] packExactVector(final int[][] rightRows, final int innerCount, final int resultColumnCount) {
        if (resultColumnCount != 1 || innerCount > MATRIX_VECTOR_CHUNK) {
            return null;
        }

        final int[] column = new int[innerCount];
        packColumn(rightRows, 0, column, innerCount);
        return column;
    }

    /**
     * Computes one cell of an exact matrix-vector product whose sum may exceed {@code long}. The low and high 32 bits
     * of the terms are summed separately. Neither sum can overflow, so no term needs an overflow check and the loop
     * vectorizes: a row of 1,000 terms took 0.3 microseconds, against 5 in {@link #accumulateExactRow}.
     *
     * @param leftRow the left-hand row
     * @param column the packed right-hand column, as long as {@code leftRow}
     * @param firstNonZero the first nonzero index, so the loop skips the prefix already scanned by the caller
     * @param sums receives the finished sum in its first element, wrapped to {@code long}
     * @param carries receives zero in its first element if the sum fits in a {@code long}, otherwise a nonzero value
     */
    private static void multiplyExactPackedCell(final int[] leftRow, final int[] column, final int firstNonZero, final long[] sums, final int[] carries) {
        long low = 0L;
        long high = 0L;

        for (int k = firstNonZero; k < leftRow.length; k++) {
            final long term = (long) leftRow[k] * column[k];
            low += term & 0xFFFFFFFFL;
            high += term >> 32;
        }

        // The exact sum is now high * 2^32 plus the low 32 bits of low.
        high += low >>> 32;
        sums[0] = (high << 32) | (low & 0xFFFFFFFFL);
        carries[0] = (int) high == high ? 0 : 1;
    }

    /**
     * Computes the rows of {@link #matrixMultiplyWidenedExact(IntMatrix)} in bounded chunks when sums may exceed {@code long}.
     *
     * @param leftRows the left-hand rows
     * @param rightRows the right-hand rows
     * @param packedColumn the right-hand column if {@link #packExactVector} packed it, otherwise {@code null}
     * @param rowCount the number of left-hand rows; positive
     * @param innerCount the shared inner dimension; at least {@code 2}
     * @param resultColumnCount the number of result columns; positive
     * @param inParallel whether to distribute independent blocks among workers
     * @return the product rows
     * @throws ArithmeticException if a finished cell does not fit in a {@code long}
     */
    private static long[][] multiplyWidenedExactInBands(final int[][] leftRows, final int[][] rightRows, final int[] packedColumn, final int rowCount,
            final int innerCount, final int resultColumnCount, final boolean inParallel) throws ArithmeticException {
        // Each worker reuses a bounded accumulator and delays result allocation until a chunk fits.
        final long[][] result = new long[rowCount][];
        final AtomicBoolean failed = new AtomicBoolean();

        Matrices.matrixMultiplyExactInBands(inParallel, rowCount, resultColumnCount, Long.BYTES, chunkWidth -> new ExactChunkScratch(chunkWidth, packedColumn),
                (scratch, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> {
                    try {
                        for (int i = fromRowIndex; i < toRowIndex && !failed.get(); i++) {
                            multiplyWidenedExactRowBand(leftRows[i], rightRows, scratch, innerCount, result, i, resultColumnCount, fromColumnIndex,
                                    toColumnIndex, failed);
                        }
                    } catch (final Throwable t) {
                        failed.set(true);
                        throw t;
                    }
                });

        return result;
    }

    /**
     * Computes the rows of {@link #matrixMultiplyWidenedExact(IntMatrix)} for an inner dimension of at least {@code 2}.
     *
     * @param leftRows the left-hand rows
     * @param rightRows the right-hand rows
     * @param packedColumn the right-hand column if {@link #packExactVector} packed it, otherwise {@code null}
     * @param rowCount the number of left-hand rows; positive
     * @param innerCount the shared inner dimension; at least {@code 2}
     * @param resultColumnCount the number of result columns; positive
     * @return the product rows
     * @throws ArithmeticException if a finished cell does not fit in a {@code long}
     */
    private static long[][] multiplyWidenedExactRows(final int[][] leftRows, final int[][] rightRows, final int[] packedColumn, final int rowCount,
            final int innerCount, final int resultColumnCount) throws ArithmeticException {
        // Full-width rows, not column tiles: the kernel's j loop then indexes every array from 0, which C2 vectorizes.
        // Column tiles (an offset into the right-hand rows) measured 2-7x slower. Result rows are allocated lazily, so an
        // overflow in an early row does not waste O(M * N) heap.
        final int[] carries = new int[resultColumnCount];
        final long[][] result = new long[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final int[] leftRow = leftRows[i];
            final long[] resultRow = new long[resultColumnCount];

            final int firstNonZero = firstNonZeroIndex(leftRow);
            if (firstNonZero < innerCount) {
                if (packedColumn != null) {
                    multiplyExactPackedCell(leftRow, packedColumn, firstNonZero, resultRow, carries);
                } else {
                    accumulateExactRow(leftRow, rightRows, resultRow, carries, firstNonZero, resultColumnCount);
                }

                // A row with any non-zero carry throws, so every carry is still zero when the next row starts.
                for (int j = 0; j < resultColumnCount; j++) {
                    if (carries[j] != 0) {
                        throw new ArithmeticException("long overflow");
                    }
                }
            }

            result[i] = resultRow;
        }

        return result;
    }

    /**
     * Multiplies this matrix by {@code other} and returns the exact {@code int} product.
     *
     * <p>Only the completed dot products must fit in an {@code int}. Intermediate sums can leave the
     * {@code int} range, or even the {@code long} range, and later cancel. For example, multiplying
     * {@code [[2000000000, 2000000000, -2000000000]]} by {@code [[1], [1], [1]]} gives
     * {@code [[2000000000]]}, although the first two terms sum to {@code 4000000000}.</p>
     *
     * <p>If any finished cell falls outside the {@code long} range, the exception reports
     * {@code "long overflow"}, as {@link #matrixMultiplyWidenedExact(IntMatrix)} would, even if an
     * earlier cell failed to fit in an {@code int}. Otherwise an out-of-range cell causes
     * {@code "integer overflow"}.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p>For wide results, the checked accumulation uses bounded chunks of columns. Each chunk
     * includes the full inner dimension, so only the completed dot products are checked for overflow.
     * For a two-row matrix times a column vector, both dot products share one pass over the column
     * without copying it.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix a = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix b = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});
     * IntMatrix product = a.matrixMultiplyExact(b);
     * product.get(0, 0);                      // returns 19
     *
     * IntMatrix large = IntMatrix.wrap(new int[][] {{100_000}});
     * large.matrixMultiplyExact(large);       // throws ArithmeticException (integer overflow)
     * }</pre>
     *
     * @param other the right operand, with one row for each column of this matrix
     * @return the exact product of shape {@code this.rowCount x other.columnCount}. If the inner
     *         dimension is zero, all output cells are zero. A {@code 0 x 0} product uses {@link #empty()}.
     * @throws IllegalArgumentException if {@code other} is {@code null} or {@code this.columnCount != other.rowCount}
     * @throws ArithmeticException if a finished result cell does not fit in an {@code int}
     * @see #matrixMultiply(IntMatrix)
     * @see #matrixMultiplyWidened(IntMatrix)
     * @see #matrixMultiplyWidenedExact(IntMatrix)
     */
    public IntMatrix matrixMultiplyExact(final IntMatrix other) throws IllegalArgumentException, ArithmeticException {
        final int resultColumnCount = checkProductShape(other);

        if (isEmpty() || resultColumnCount == 0) {
            return newBlankResult(rowCount, resultColumnCount);
        }

        if (rowCount == 1 && resultColumnCount == 1) {
            // Preserve exception priority: multiplyWidenedExactCell reports "long overflow" first,
            // and Math.toIntExact reports "integer overflow" if the finished long does not fit in int.
            return wrapResult(new int[][] { { Math.toIntExact(multiplyWidenedExactCell(a[0], other.a, columnCount)) } }, 1);
        }

        if (columnCount == 1) {
            // Every cell is a single product, so checking the extreme products decides overflow exactly, before
            // anything is allocated: a parallel product would otherwise allocate the whole result first. When none
            // overflows, the unchecked product is already exact.
            if (!checkIntOuterProduct(a, other.a[0])) {
                return newBlankResult(rowCount, resultColumnCount);
            }

            return matrixMultiply(other);
        }

        if (rowCount == 2 && resultColumnCount == 1) {
            // Check both long sums before narrowing either one: a later long overflow takes precedence.
            final long[] pair = multiplyExactVectorPair(a, other.a);
            return wrapResult(new int[][] { { Math.toIntExact(pair[0]) }, { Math.toIntExact(pair[1]) } }, 1);
        }

        final int overflowBound = classifyProductOverflow(a, other.a, columnCount);

        if (overflowBound == PRODUCT_ALL_ZERO) {
            return newBlankResult(rowCount, resultColumnCount);
        }

        if (overflowBound == PRODUCT_FITS_IN_INT) {
            return matrixMultiply(other);
        }

        // Bound the number of row references allocated on immediate overflow, just as the column
        // chunks bound scratch space. An int failure alone cannot rule out a later long overflow.
        boolean firstCellTooLarge = false;
        if (rowCount > Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH) {
            final long first = multiplyWidenedExactCell(a[0], other.a, columnCount);
            firstCellTooLarge = (int) first != first;
            if (firstCellTooLarge && overflowBound == PRODUCT_FITS_IN_LONG) {
                throw new ArithmeticException("integer overflow");
            }
        }

        final boolean inParallel = Matrices.shouldRunMatrixMultiplyInParallel(this, resultColumnCount);
        final boolean useBands = inParallel || resultColumnCount > Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH;

        if (overflowBound == PRODUCT_FITS_IN_LONG) {
            final int[][] result = resultColumnCount == 1 ? multiplyExactVectorFromLong(a, other.a, rowCount, columnCount, inParallel)
                    : useBands ? multiplyExactFromLongInBands(a, other.a, rowCount, columnCount, resultColumnCount, inParallel)
                            : multiplyExactFromLongRows(a, other.a, rowCount, columnCount, resultColumnCount);
            return wrapResult(result, resultColumnCount);
        }

        final int[] packedColumn = packExactVector(other.a, columnCount, resultColumnCount);
        final int[][] result = useBands || firstCellTooLarge
                ? multiplyExactInBands(a, other.a, packedColumn, rowCount, columnCount, resultColumnCount, inParallel, firstCellTooLarge)
                : multiplyExactRows(a, other.a, packedColumn, rowCount, columnCount, resultColumnCount);

        return wrapResult(result, resultColumnCount);
    }

    /**
     * Checks that every product {@code leftRows[i][0] * rightRow[j]} fits in an {@code int}. A product is linear in
     * each factor, so over the range of the left column and the range of the right row it is largest and smallest at
     * one of the four products of their extreme values. Those extremes are cells, so the check is exact: some product
     * overflows exactly when one of the four does.
     *
     * @param leftRows the left-hand rows, each of length {@code 1}; at least one
     * @param rightRow the only right-hand row; not empty
     * @return {@code false} when either operand is all zero, {@code true} otherwise
     * @throws ArithmeticException if any product overflows {@code int}
     */
    private static boolean checkIntOuterProduct(final int[][] leftRows, final int[] rightRow) throws ArithmeticException {
        int minLeft = leftRows[0][0];
        int maxLeft = minLeft;

        for (final int[] leftRow : leftRows) {
            minLeft = Math.min(minLeft, leftRow[0]);
            maxLeft = Math.max(maxLeft, leftRow[0]);
        }

        if (minLeft == 0 && maxLeft == 0) {
            return false;
        }

        int minRight = rightRow[0];
        int maxRight = minRight;

        for (final int value : rightRow) {
            minRight = Math.min(minRight, value);
            maxRight = Math.max(maxRight, value);
        }

        if (minRight == 0 && maxRight == 0) {
            return false;
        }

        // Each product of two ints fits in a long.
        final long p1 = (long) minLeft * minRight;
        final long p2 = (long) minLeft * maxRight;
        final long p3 = (long) maxLeft * minRight;
        final long p4 = (long) maxLeft * maxRight;

        if (Math.max(Math.max(p1, p2), Math.max(p3, p4)) > Integer.MAX_VALUE || Math.min(Math.min(p1, p2), Math.min(p3, p4)) < Integer.MIN_VALUE) {
            throw new ArithmeticException("integer overflow");
        }

        return true;
    }

    /**
     * Classifies whether {@code left * right} is identically zero, provably fits in {@code int}, provably fits in
     * {@code long} without carry tracking, or may exceed {@code long}.
     *
     * @param left the left-hand rows
     * @param right the right-hand rows
     * @param innerCount the shared inner dimension; must be positive
     * @return one of {@link #PRODUCT_ALL_ZERO}, {@link #PRODUCT_FITS_IN_INT}, {@link #PRODUCT_FITS_IN_LONG},
     *         or {@link #PRODUCT_MAY_OVERFLOW_LONG}
     */
    private static int classifyProductOverflow(final int[][] left, final int[][] right, final int innerCount) {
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

        // Each magnitude is at most 2^31, so the product fits in a signed long.
        final long maxProduct = first * second;

        if (maxProduct <= Integer.MAX_VALUE / innerCount) {
            return PRODUCT_FITS_IN_INT;
        }

        return maxProduct <= Long.MAX_VALUE / innerCount ? PRODUCT_FITS_IN_LONG : PRODUCT_MAY_OVERFLOW_LONG;
    }

    /**
     * Returns the largest absolute value in {@code rows} as a non-negative {@code long} (up to {@code 2^31} for
     * {@link Integer#MIN_VALUE}).
     *
     * @param rows a nonempty, rectangular operand
     * @return the largest absolute element magnitude
     */
    private static long maxAbs(final int[][] rows) {
        int min = 0;
        int max = 0;

        // A right-hand column vector has one scalar per row. Avoid setting up
        // a separate inner loop for every term of the dot product.
        if (rows[0].length == 1) {
            for (final int[] row : rows) {
                min = Math.min(min, row[0]);
                max = Math.max(max, row[0]);
            }
            return Math.max(max, -(long) min);
        }

        for (final int[] row : rows) {
            for (final int value : row) {
                min = Math.min(min, value);
                max = Math.max(max, value);
            }

            if (min == Integer.MIN_VALUE) {
                return -(long) Integer.MIN_VALUE;
            }
        }

        return Math.max(max, -(long) min);
    }

    /**
     * Computes {@link #matrixMultiplyExact(IntMatrix)} rows sequentially when {@code long} accumulation is proven
     * overflow-free, failing fast on the first {@code int} narrowing overflow without carry buffers.
     *
     * @param leftRows the left-hand rows
     * @param rightRows the right-hand rows
     * @param rowCount the number of left-hand rows
     * @param innerCount the shared inner dimension
     * @param resultColumnCount the number of result columns
     * @return the exact product rows
     * @throws ArithmeticException if any finished result cell does not fit in an {@code int}
     */
    private static int[][] multiplyExactFromLongRows(final int[][] leftRows, final int[][] rightRows, final int rowCount, final int innerCount,
            final int resultColumnCount) throws ArithmeticException {
        final long[] sums = new long[resultColumnCount];
        final int[][] result = new int[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final int[] leftRow = leftRows[i];
            final int firstNonZero = firstNonZeroIndex(leftRow);

            if (firstNonZero == innerCount) {
                result[i] = new int[resultColumnCount];
                continue;
            }

            accumulateExactLongSums(leftRow, rightRows, sums, firstNonZero, 0, resultColumnCount);
            final int[] resultRow = new int[resultColumnCount];

            for (int j = 0; j < resultColumnCount; j++) {
                resultRow[j] = Math.toIntExact(sums[j]);
            }

            result[i] = resultRow;
        }

        return result;
    }

    /**
     * Computes {@link #matrixMultiplyExact(IntMatrix)} for a single right-hand column when {@code long} accumulation is
     * proven overflow-free. A one-row group reads the column directly. Larger groups share a packed column in chunks
     * of at most {@link #MATRIX_VECTOR_CHUNK} entries. For longer columns, rows are processed in groups of up to
     * {@link #MATRIX_VECTOR_ROW_GROUP} with one running {@code long} sum per row in the group.
     * Each row is allocated only when its completed sum fits in an {@code int}. In parallel, workers share the
     * packed column and update disjoint sums, so {@link Matrices#matrixMultiplyExactInParallel} needs no per-worker
     * scratch arrays.
     *
     * @param leftRows the left-hand rows
     * @param rightRows the right-hand rows, each of length {@code 1}
     * @param rowCount the number of left-hand rows; positive
     * @param innerCount the shared inner dimension; positive
     * @param inParallel whether to compute the rows of each chunk in parallel
     * @return the exact product rows
     * @throws ArithmeticException if a finished cell does not fit in an {@code int}
     */
    private static int[][] multiplyExactVectorFromLong(final int[][] leftRows, final int[][] rightRows, final int rowCount, final int innerCount,
            final boolean inParallel) throws ArithmeticException {
        final int chunkCap = Math.min(innerCount, MATRIX_VECTOR_CHUNK);
        final boolean multiChunk = innerCount > chunkCap;
        // Allocate rhs and sums lazily so single-row groups read rightRows[k][0] directly without packing.
        int[] rhs = null;
        long[] sums = null;
        final int[][] result = new int[rowCount][];
        final AtomicBoolean failed = inParallel ? new AtomicBoolean() : null;
        // In parallel, a group's rows are split among the workers, so groups start at 16 rows a processor and grow 4x, which
        // keeps the per-group cost (a serial repacking of the column and a parallel call per chunk) small: starting at four
        // rows a processor and doubling, a parallel 300 x 131073 product ran about 18% slower than without groups, and this
        // way about 8% (2-3% on 2000 x 70000), while an overflow in its first row was still found in 7 ms rather than 10.
        int groupRows = inParallel ? (int) Math.min(MATRIX_VECTOR_ROW_GROUP, 16L * Runtime.getRuntime().availableProcessors()) : 1;

        for (int groupStart = 0; groupStart < rowCount;) {
            final int fromRow = groupStart;
            final int toRow = !multiChunk ? rowCount : (int) Math.min(rowCount, (long) groupStart + groupRows);

            if (toRow - fromRow == 1) {
                final int cell = Math.toIntExact(dotProduct(leftRows[fromRow], rightRows));
                result[fromRow] = new int[] { cell };
                groupStart = toRow;
                groupRows = Math.min((inParallel ? 4 : 2) * groupRows, MATRIX_VECTOR_ROW_GROUP);
                continue;
            }

            if (rhs == null) {
                rhs = new int[chunkCap];
            }

            if (multiChunk) {
                if (sums == null) {
                    sums = new long[Math.min(rowCount, MATRIX_VECTOR_ROW_GROUP)];
                } else {
                    java.util.Arrays.fill(sums, 0, toRow - fromRow, 0L);
                }
            }

            final int[] packedRhs = rhs;
            final long[] groupSums = sums;

            for (int k0 = 0; k0 < innerCount;) {
                final int chunkStart = k0;
                final int chunkLength = Math.min(packedRhs.length, innerCount - chunkStart);
                final boolean lastChunk = chunkLength == innerCount - chunkStart;
                packColumn(rightRows, chunkStart, packedRhs, chunkLength);

                if (failed != null) {
                    Matrices.matrixMultiplyExactInParallel(toRow - fromRow, 1, Integer.BYTES, chunkWidth -> null,
                            (noScratch, fromIndex, toIndex, fromColumnIndex, toColumnIndex) -> {
                                try {
                                    multiplyExactVectorRows(leftRows, packedRhs, groupSums, fromRow, result, fromRow + fromIndex, fromRow + toIndex, chunkStart,
                                            chunkLength, lastChunk, failed);
                                } catch (final Throwable t) {
                                    failed.set(true);
                                    throw t;
                                }
                            });
                } else {
                    multiplyExactVectorRows(leftRows, packedRhs, groupSums, fromRow, result, fromRow, toRow, chunkStart, chunkLength, lastChunk, null);
                }

                k0 += chunkLength;
            }

            groupStart = toRow;
            groupRows = Math.min((inParallel ? 4 : 2) * groupRows, MATRIX_VECTOR_ROW_GROUP);
        }

        return result;
    }

    /**
     * Adds the dot products of rows {@code [fromRow, toRow)} with one packed chunk of the right-hand column to their
     * running sums or, for the last chunk, finishes those rows. The 4-way split of each dot product cannot change a
     * finished value that fits in a {@code long}, since two's-complement addition is associative.
     *
     * @param leftRows the left-hand rows
     * @param rhs the packed chunk, holding right-hand rows {@code [chunkStart, chunkStart + chunkLength)}
     * @param sums the running sums of the earlier chunks, one per row of the group, or {@code null} when the column is a
     *        single chunk
     * @param firstGroupRow the row whose running sum is {@code sums[0]}
     * @param result the result rows, {@code null} until finished
     * @param fromRow the first row, inclusive
     * @param toRow the last row, exclusive
     * @param chunkStart the inner index of {@code rhs[0]}
     * @param chunkLength the number of packed entries
     * @param lastChunk whether this chunk ends the inner dimension
     * @param failed in parallel, set before an overflow is thrown and checked before each row; otherwise {@code null}
     * @throws ArithmeticException if a finished cell does not fit in an {@code int}
     */
    private static void multiplyExactVectorRows(final int[][] leftRows, final int[] rhs, final long[] sums, final int firstGroupRow, final int[][] result,
            final int fromRow, final int toRow, final int chunkStart, final int chunkLength, final boolean lastChunk, final AtomicBoolean failed)
            throws ArithmeticException {
        final int unrolledLimit = chunkLength & ~3;

        for (int i = fromRow; i < toRow && (failed == null || !failed.get()); i++) {
            final int[] row = leftRows[i];
            long sum0 = sums == null ? 0L : sums[i - firstGroupRow];
            long sum1 = 0L;
            long sum2 = 0L;
            long sum3 = 0L;
            int t = 0;

            // 4-way unrolled widened dot product breaks the serial add dependency chain across four accumulators.
            for (; t < unrolledLimit; t += 4) {
                final int rowOffset = chunkStart + t;
                sum0 += (long) row[rowOffset] * rhs[t];
                sum1 += (long) row[rowOffset + 1] * rhs[t + 1];
                sum2 += (long) row[rowOffset + 2] * rhs[t + 2];
                sum3 += (long) row[rowOffset + 3] * rhs[t + 3];
            }

            long sum = (sum0 + sum1) + (sum2 + sum3);

            for (; t < chunkLength; t++) {
                sum += (long) row[chunkStart + t] * rhs[t];
            }

            if (!lastChunk) {
                sums[i - firstGroupRow] = sum;
            } else if ((int) sum == sum) {
                result[i] = new int[] { (int) sum };
            } else {
                if (failed != null) {
                    failed.set(true);
                }

                throw new ArithmeticException("integer overflow");
            }
        }
    }

    /**
     * Computes {@link #matrixMultiplyExact(IntMatrix)} rows in bounded chunks when {@code long} accumulation is proven
     * overflow-free.
     *
     * @param leftRows the left-hand rows
     * @param rightRows the right-hand rows
     * @param rowCount the number of left-hand rows
     * @param innerCount the shared inner dimension
     * @param resultColumnCount the number of result columns
     * @param inParallel whether to distribute independent blocks among workers
     * @return the exact product rows
     * @throws ArithmeticException if any finished result cell does not fit in an {@code int}
     */
    private static int[][] multiplyExactFromLongInBands(final int[][] leftRows, final int[][] rightRows, final int rowCount, final int innerCount,
            final int resultColumnCount, final boolean inParallel) throws ArithmeticException {
        // Each worker reuses a bounded accumulator and delays result allocation until a chunk fits.
        final int[][] result = new int[rowCount][];
        final AtomicBoolean failed = new AtomicBoolean();

        Matrices.matrixMultiplyExactInBands(inParallel, rowCount, resultColumnCount, Integer.BYTES, long[]::new,
                (sums, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> {
                    try {
                        for (int i = fromRowIndex; i < toRowIndex && !failed.get(); i++) {
                            multiplyExactFromLongRowBand(leftRows[i], rightRows, sums, innerCount, result, i, resultColumnCount, fromColumnIndex, toColumnIndex,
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
     * Computes {@link #matrixMultiplyExact(IntMatrix)} rows in bounded chunks when dot products may exceed {@code long},
     * preserving the priority of {@code "long overflow"} over {@code "integer overflow"}.
     *
     * @param leftRows the left-hand rows
     * @param rightRows the right-hand rows
     * @param packedColumn the right-hand column if {@link #packExactVector} packed it, otherwise {@code null}
     * @param rowCount the number of left-hand rows
     * @param innerCount the shared inner dimension
     * @param resultColumnCount the number of result columns
     * @param inParallel whether to distribute independent blocks among workers
     * @param firstCellTooLarge whether the first cell is already known to exceed the {@code int} range
     * @return the exact product rows
     * @throws ArithmeticException if any finished result cell does not fit in an {@code int}
     */
    private static int[][] multiplyExactInBands(final int[][] leftRows, final int[][] rightRows, final int[] packedColumn, final int rowCount,
            final int innerCount, final int resultColumnCount, final boolean inParallel, final boolean firstCellTooLarge) throws ArithmeticException {
        // A narrowing failure rules out a result. Keep checking for long overflow, which takes
        // precedence, but never acquire a destination row once the narrowing flag is set.
        final int[][] result = firstCellTooLarge ? null : new int[rowCount][];
        final AtomicBoolean longOverflow = new AtomicBoolean();
        final AtomicBoolean narrowingOverflow = new AtomicBoolean(firstCellTooLarge);

        Matrices.matrixMultiplyExactInBands(inParallel, rowCount, resultColumnCount, Integer.BYTES,
                chunkWidth -> new ExactChunkScratch(chunkWidth, packedColumn), (scratch, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> {
                    try {
                        for (int i = fromRowIndex; i < toRowIndex && !longOverflow.get(); i++) {
                            multiplyExactRowBand(leftRows[i], rightRows, scratch, innerCount, result, i, resultColumnCount, fromColumnIndex, toColumnIndex,
                                    longOverflow, narrowingOverflow);
                        }
                    } catch (final Throwable t) {
                        narrowingOverflow.set(true);
                        longOverflow.set(true);
                        throw t;
                    }
                });

        if (narrowingOverflow.get()) {
            throw new ArithmeticException("integer overflow");
        }

        return result;
    }

    /**
     * Computes the rows of {@link #matrixMultiplyExact(IntMatrix)} for an inner dimension of at least {@code 2}.
     *
     * @param leftRows the left-hand rows
     * @param rightRows the right-hand rows
     * @param packedColumn the right-hand column if {@link #packExactVector} packed it, otherwise {@code null}
     * @param rowCount the number of left-hand rows; positive
     * @param innerCount the shared inner dimension; at least {@code 2}
     * @param resultColumnCount the number of result columns; positive
     * @return the product rows
     * @throws ArithmeticException if a finished cell does not fit in an {@code int} ({@code "long overflow"} if one does
     *         not even fit in a {@code long})
     */
    private static int[][] multiplyExactRows(final int[][] leftRows, final int[][] rightRows, final int[] packedColumn, final int rowCount,
            final int innerCount, final int resultColumnCount) throws ArithmeticException {
        // Only one row needs widened storage; narrow after its long dot products finish. Full-width rows, not column
        // tiles: the kernel's j loop then indexes every array from 0, which C2 vectorizes. Column tiles (an offset into
        // the right-hand rows) measured 2-7x slower.
        final long[] sums = new long[resultColumnCount];
        final int[] carries = new int[resultColumnCount];
        final int[][] result = new int[rowCount][];
        boolean narrowingOverflow = false;

        for (int i = 0; i < rowCount; i++) {
            final int[] leftRow = leftRows[i];

            final int firstNonZero = firstNonZeroIndex(leftRow);
            if (firstNonZero == innerCount) {
                if (!narrowingOverflow) {
                    result[i] = new int[resultColumnCount];
                }

                continue;
            }

            if (packedColumn != null) {
                multiplyExactPackedCell(leftRow, packedColumn, firstNonZero, sums, carries);
            } else {
                accumulateExactRow(leftRow, rightRows, sums, carries, firstNonZero, resultColumnCount);
            }

            if (narrowingOverflow) {
                // Some cell is already known not to fit in an int, so the call can only throw: stop allocating
                // result rows, but keep checking for a long overflow, which is reported first.
                for (int j = 0; j < resultColumnCount; j++) {
                    if (carries[j] != 0) {
                        throw new ArithmeticException("long overflow");
                    }
                }

                continue;
            }

            final int[] resultRow = new int[resultColumnCount];

            for (int j = 0; j < resultColumnCount; j++) {
                // Finished outside the long range: report it at once, ahead of any int narrowing failure.
                // Throwing here also keeps every carry zero for the next row.
                if (carries[j] != 0) {
                    throw new ArithmeticException("long overflow");
                }

                final long value = sums[j];
                resultRow[j] = (int) value;

                if (resultRow[j] != value) {
                    narrowingOverflow = true;
                }
            }

            if (narrowingOverflow) {
                // Once any cell fails int narrowing, the call can only throw; release previously
                // retained rows immediately so GC can reclaim heap while scanning for a long overflow.
                java.util.Arrays.fill(result, 0, i, null);
            } else {
                result[i] = resultRow;
            }
        }

        // Every completed cell fits in a long. A narrower overflow can now be reported.
        if (narrowingOverflow) {
            throw new ArithmeticException("integer overflow");
        }

        return result;
    }

    // Skip a zero prefix once per band, even if the band spans many chunks.
    private static int firstNonZeroIndex(final int[] row) {
        int i = 0;
        while (i < row.length && row[i] == 0) {
            i++;
        }

        return i;
    }

    /**
     * Computes columns {@code [fromColumnIndex, toColumnIndex)} of row {@code rowIndex} of a chunked
     * {@link #matrixMultiplyWidenedExact(IntMatrix)} a chunk of {@code scratch} at a time, storing each chunk once its
     * cells are known to fit. It lives in a method of its own: written inside the kernel's loop over rows, it was compiled about 2x slower (a
     * {@code 512 x 64} by {@code 64 x 512} widened int product took 3.3 ms instead of 1.5 ms).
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
    private static void multiplyWidenedExactRowBand(final int[] leftRow, final int[][] rightRows, final ExactChunkScratch scratch, final int innerCount,
            final long[][] result, final int rowIndex, final int resultColumnCount, final int fromColumnIndex, final int toColumnIndex,
            final AtomicBoolean failed) throws ArithmeticException {
        final int firstNonZero = firstNonZeroIndex(leftRow);
        if (firstNonZero == innerCount) {
            // The new row is already zero. No carry checks, clears or right-hand slices are needed.
            ResultRows.acquire(result, rowIndex, resultColumnCount, fromColumnIndex, toColumnIndex, failed, long[]::new);
            return;
        }

        final long[] sums = scratch.sums;
        final int[] carries = scratch.carries;
        final int[] packedColumn = scratch.packedColumn;
        long[] dstRow = null;

        // Stop between chunks once another worker has failed, before computing or allocating more of this band.
        for (int from = fromColumnIndex, width; from < toColumnIndex && !failed.get(); from += width) {
            width = Math.min(sums.length, toColumnIndex - from);
            if (packedColumn != null) {
                multiplyExactPackedCell(leftRow, packedColumn, firstNonZero, sums, carries);
            } else {
                accumulateExactRowBand(leftRow, rightRows, sums, carries, scratch.rightSlice(from, width), firstNonZero, from, width);
            }

            // A chunk with a non-zero carry throws, so every carry is still zero for the next chunk.
            for (int b = 0; b < width; b++) {
                if (carries[b] != 0) {
                    failed.set(true);
                    throw new ArithmeticException("long overflow");
                }
            }

            if (dstRow == null) {
                // Allocate the row only while no worker has failed: one may have failed while this chunk was computed,
                // or while this band waited for the row's lock.
                dstRow = ResultRows.acquire(result, rowIndex, resultColumnCount, fromColumnIndex, toColumnIndex, failed, long[]::new);

                if (dstRow == null) {
                    return;
                }
            }

            System.arraycopy(sums, 0, dstRow, from, width);
        }
    }

    /**
     * Computes columns {@code [fromColumnIndex, toColumnIndex)} of row {@code rowIndex} of a chunked
     * {@link #matrixMultiplyExact(IntMatrix)} whose dot products are known to fit in a {@code long}, a chunk of
     * {@code sums} at a time, storing each chunk once its cells are known to fit in an {@code int}. It lives in a method of
     * its own, as {@link #multiplyWidenedExactRowBand} does.
     *
     * @param leftRow the left-hand row
     * @param rightRows the right-hand rows
     * @param sums the running worker's scratch
     * @param innerCount the shared inner dimension
     * @param result the result rows, {@code null} until allocated
     * @param rowIndex the result row
     * @param resultColumnCount the number of result columns
     * @param fromColumnIndex the first column, inclusive
     * @param toColumnIndex the last column, exclusive
     * @param failed set before an overflow is thrown
     * @throws ArithmeticException if a cell does not fit in an {@code int}
     */
    private static void multiplyExactFromLongRowBand(final int[] leftRow, final int[][] rightRows, final long[] sums, final int innerCount,
            final int[][] result, final int rowIndex, final int resultColumnCount, final int fromColumnIndex, final int toColumnIndex,
            final AtomicBoolean failed) throws ArithmeticException {
        int[] dstRow = null;

        final int firstNonZero = firstNonZeroIndex(leftRow);

        if (firstNonZero == innerCount) {
            // A row of zero left values has a zero result row, as a new row already is (unless a worker has failed, when it
            // gets none): clearing, checking and writing it chunk by chunk made a parallel product with many such rows
            // slower than the sequential one.
            ResultRows.acquire(result, rowIndex, resultColumnCount, fromColumnIndex, toColumnIndex, failed, int[]::new);
            return;
        }

        // Stop between chunks once another worker has failed, before computing or allocating more of this band.
        for (int from = fromColumnIndex, width; from < toColumnIndex && !failed.get(); from += width) {
            width = Math.min(sums.length, toColumnIndex - from);
            accumulateExactLongSums(leftRow, rightRows, sums, firstNonZero, from, width);

            for (int b = 0; b < width; b++) {
                final long value = sums[b];

                if ((int) value != value) {
                    failed.set(true);
                    throw new ArithmeticException("integer overflow");
                }
            }

            if (dstRow == null) {
                // Allocate the row only while no worker has failed: one may have failed while this chunk was computed,
                // or while this band waited for the row's lock.
                dstRow = ResultRows.acquire(result, rowIndex, resultColumnCount, fromColumnIndex, toColumnIndex, failed, int[]::new);

                if (dstRow == null) {
                    return;
                }
            }

            for (int b = 0; b < width; b++) {
                dstRow[from + b] = (int) sums[b];
            }
        }
    }

    /**
     * Computes columns {@code [fromColumnIndex, toColumnIndex)} of row {@code rowIndex} of a chunked
     * {@link #matrixMultiplyExact(IntMatrix)} whose dot products may exceed a {@code long}, a chunk of {@code scratch} at
     * a time. A chunk is stored once its cells are known to fit in an {@code int}; once some cell of any band does not,
     * nothing more is stored, not even by a band that was waiting for its row's lock, but the cells are still computed,
     * since a {@code long} overflow is reported first. It lives in a method of its own, as
     * {@link #multiplyWidenedExactRowBand} does.
     *
     * @param leftRow the left-hand row
     * @param rightRows the right-hand rows
     * @param scratch the running worker's scratch
     * @param innerCount the shared inner dimension
     * @param result the destination table, or {@code null} if the first cell already failed narrowing
     * @param rowIndex the result row
     * @param resultColumnCount the number of result columns
     * @param fromColumnIndex the first column, inclusive
     * @param toColumnIndex the last column, exclusive
     * @param longOverflow set before a {@code long} overflow is thrown; every band then stops
     * @param narrowingOverflow set once a cell is found not to fit in an {@code int}, and before a {@code long} overflow is
     *        thrown; every band then stores nothing more
     * @throws ArithmeticException if a cell does not fit in a {@code long}
     */
    private static void multiplyExactRowBand(final int[] leftRow, final int[][] rightRows, final ExactChunkScratch scratch, final int innerCount,
            final int[][] result, final int rowIndex, final int resultColumnCount, final int fromColumnIndex, final int toColumnIndex,
            final AtomicBoolean longOverflow, final AtomicBoolean narrowingOverflow) throws ArithmeticException {
        if (longOverflow.get()) {
            return;
        }

        final int firstNonZero = firstNonZeroIndex(leftRow);
        if (firstNonZero == innerCount) {
            // The new row is already zero. No carry checks, clears or right-hand slices are needed.
            if (!narrowingOverflow.get()) {
                ResultRows.acquire(result, rowIndex, resultColumnCount, fromColumnIndex, toColumnIndex, narrowingOverflow, int[]::new);
            }
            return;
        }

        final long[] sums = scratch.sums;
        final int[] carries = scratch.carries;
        final int[] packedColumn = scratch.packedColumn;
        int[] dstRow = null;

        // Stop between chunks once another worker has failed, before computing or allocating more of this band.
        for (int from = fromColumnIndex, width; from < toColumnIndex && !longOverflow.get(); from += width) {
            width = Math.min(sums.length, toColumnIndex - from);
            if (packedColumn != null) {
                multiplyExactPackedCell(leftRow, packedColumn, firstNonZero, sums, carries);
            } else {
                accumulateExactRowBand(leftRow, rightRows, sums, carries, scratch.rightSlice(from, width), firstNonZero, from, width);
            }
            boolean fitsInInt = true;

            // A chunk with a non-zero carry throws, so every carry is still zero for the next chunk.
            for (int b = 0; b < width; b++) {
                if (carries[b] != 0) {
                    // A cell beyond long does not fit in an int either: setting both flags stops every band's stores as well
                    // as its work, and this exception is still the one reported.
                    narrowingOverflow.set(true);
                    longOverflow.set(true);
                    throw new ArithmeticException("long overflow");
                }

                final long value = sums[b];

                if ((int) value != value) {
                    fitsInInt = false;
                }
            }

            if (!fitsInInt) {
                narrowingOverflow.set(true);
            }

            if (narrowingOverflow.get()) {
                continue;
            }

            if (dstRow == null) {
                // Allocate the row only while no cell has failed to fit: one may have failed while this chunk was computed,
                // or while this band waited for the row's lock. The narrowing flag is the guard, since a long overflow sets
                // it too; without a row, keep computing, since a long overflow is reported first.
                dstRow = ResultRows.acquire(result, rowIndex, resultColumnCount, fromColumnIndex, toColumnIndex, narrowingOverflow, int[]::new);

                if (dstRow == null) {
                    continue;
                }
            }

            for (int b = 0; b < width; b++) {
                dstRow[from + b] = (int) sums[b];
            }
        }
    }

    /**
     * Reusable sums and wrap counts for one chunk of an exact product that may exceed the {@code long} range.
     * {@link #accumulateExactRowBand} also uses a slice of a right-hand row for chunks starting after column zero.
     */
    private static final class ExactChunkScratch {
        final long[] sums;
        final int[] carries;
        /** The right-hand column if {@link #packExactVector} packed it, shared by all workers; otherwise {@code null}. */
        final int[] packedColumn;
        private int[] rightSlice;

        ExactChunkScratch(final int chunkWidth, final int[] packedColumn) {
            sums = new long[chunkWidth];
            carries = new int[chunkWidth];
            this.packedColumn = packedColumn;
        }

        // Keep the carry loop zero-based without allocating a full chunk for a short tail.
        // A worker may later receive a wider band, so grow on demand.
        int[] rightSlice(final int fromColumn, final int width) {
            if (fromColumn != 0 && (rightSlice == null || rightSlice.length < width)) {
                rightSlice = new int[width];
            }

            return rightSlice;
        }
    }

    /**
     * Computes rows {@code [fromRowIndex, toRowIndex)} and columns {@code [fromColumnIndex, toColumnIndex)}
     * of {@link #addExact(IntMatrix)} or {@link #subtractExact(IntMatrix)}. Each row belongs to a single
     * block or is shared by disjoint bands.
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
     * @throws ArithmeticException if a sum or difference does not fit in an {@code int}
     */
    static void addOrSubtractExactBlock(final int[][] left, final int[][] right, final boolean subtract, final int[][] result, final int columnCount,
            final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex, final AtomicBoolean failed)
            throws ArithmeticException {
        addOrSubtractExactBlock(left, right, subtract, result, columnCount, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, failed, failed::get);
    }

    /**
     * Computes rows {@code [fromRowIndex, toRowIndex)} and columns {@code [fromColumnIndex, toColumnIndex)}
     * of {@link #addExact(IntMatrix)} or {@link #subtractExact(IntMatrix)}, polling {@code cancelled}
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
     * @throws ArithmeticException if a sum or difference does not fit in an {@code int}
     */
    static void addOrSubtractExactBlock(final int[][] left, final int[][] right, final boolean subtract, final int[][] result, final int columnCount,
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

    private static void computeExactBlock(final int[][] left, final int[][] right, final boolean subtract, final int[][] result, final int columnCount,
            final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex, final AtomicBoolean failed,
            final BooleanSupplier cancelled) throws ArithmeticException {
        // The first cell is read before the column loop. An empty band can start at columnCount.
        if (fromColumnIndex == toColumnIndex) {
            return;
        }

        for (int i = fromRowIndex; i < toRowIndex && !cancelled.getAsBoolean(); i++) {
            final int[] row = left[i];
            final int[] otherRow = right[i];
            final int first = addOrSubtractExactCell(row[fromColumnIndex], otherRow[fromColumnIndex], subtract);
            final int[] dstRow = ResultRows.acquire(result, i, columnCount, fromColumnIndex, toColumnIndex, failed, int[]::new);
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

    // An int product always fits in long, so the first term overwrites any previous scratch values
    // and cannot create a carry. Leave carry tracking to the remaining terms where it is needed.
    private static void initializeExactSums(final long factor, final int[] right, final long[] sums, final int fromColumn, final int width) {
        for (int j = 0; j < width; j++) {
            sums[j] = factor * right[fromColumn + j];
        }
    }

    /** Computes a row or column band when all partial sums are known to fit in a long. */
    private static void accumulateExactLongSums(final int[] leftRow, final int[][] rightRows, final long[] sums, final int firstNonZero, final int fromColumn,
            final int width) {
        initializeExactSums(leftRow[firstNonZero], rightRows[firstNonZero], sums, fromColumn, width);

        for (int k = firstNonZero + 1; k < leftRow.length; k++) {
            final long left = leftRow[k];
            if (left == 0L) {
                continue;
            }

            final int[] rightRow = rightRows[k];
            for (int j = 0; j < width; j++) {
                sums[j] += left * rightRow[fromColumn + j];
            }
        }
    }

    /**
     * Computes one left-hand row's dot products for the result columns
     * {@code [fromColumnIndex, fromColumnIndex + width)} in {@code sums}, counting wraps in {@code carries} as
     * {@link #accumulateExactRow(int[], int[][], long[], int[], int, int)} does. For columns starting after zero,
     * the kernel copies the remaining right-hand slices into {@code rightSlice} after the first product.
     * Zero-based array indexes allow the JVM to vectorize the carry loop.
     *
     * @param leftRow the left-hand row
     * @param rightRows the right-hand matrix rows
     * @param sums the running (wrapping) sums for the band, one per band column
     * @param carries the net number of wraps for each band column; zero on entry
     * @param rightSlice a buffer of at least {@code width} elements for one right-hand row's slice, unless
     *        {@code fromColumnIndex} is {@code 0}
     * @param firstNonZero the first nonzero index in the left row
     * @param fromColumnIndex the first result column of the band
     * @param width the number of columns in the band
     */
    private static void accumulateExactRowBand(final int[] leftRow, final int[][] rightRows, final long[] sums, final int[] carries, final int[] rightSlice,
            final int firstNonZero, final int fromColumnIndex, final int width) {
        initializeExactSums(leftRow[firstNonZero], rightRows[firstNonZero], sums, fromColumnIndex, width);

        for (int k = firstNonZero + 1; k < leftRow.length; k++) {
            final long left = leftRow[k];

            if (left == 0) {
                continue;
            }

            final int[] right;

            if (fromColumnIndex == 0) {
                right = rightRows[k];
            } else {
                System.arraycopy(rightRows[k], fromColumnIndex, rightSlice, 0, width);
                right = rightSlice;
            }

            for (int j = 0; j < width; j++) {
                final long term = left * right[j];
                final long sum = sums[j];
                final long next = sum + term;
                carries[j] += (int) ((((sum ^ next) & (term ^ next)) >> 63) & ((term >> 63) | 1));
                sums[j] = next;
            }
        }
    }

    /**
     * Computes one left-hand row's dot products in {@code sums}, visiting the inner dimension
     * in ascending order, and counts every wrap of a partial sum past the {@code long} range in {@code carries}.
     *
     * <p>A single {@code int * int} term fits in a {@code long}, but two of them can already overflow it,
     * and later terms may bring the sum back (for example {@code MIN*MIN + MIN*MIN + MIN*MAX + MIN*MAX}
     * is {@code 2^32}). Failing on the first wrap, as {@code Math.addExact} does, would reject such exact
     * results depending on term order. Instead each wrap adds {@code +1} or {@code -1} to the cell's carry,
     * so a cell's exact dot product is {@code sums[j]} plus {@code carries[j]} times 2<sup>64</sup>: it fits
     * in a {@code long} exactly when {@code carries[j]} is zero, and {@code sums[j]} is then its value.
     * A carry cannot overflow, since there is at most one wrap per term.</p>
     *
     * <p>This hot loop is kept out of {@link #matrixMultiplyExact(IntMatrix)} on purpose: written inline
     * in the row loop, it was compiled about 30% slower in most JVM runs, while as a small method of its
     * own it compiles consistently. Every array is indexed by the same {@code j} from {@code 0}: a column-tile
     * variant indexing the right-hand rows at an offset was not vectorized and ran 2-7x slower.</p>
     *
     * @param leftRow the left-hand row
     * @param rightRows the right-hand matrix's rows; at least {@code leftRow.length} rows of
     *        at least {@code resultColumnCount} elements
     * @param sums the running (wrapping) sums for the result row, one per result column
     * @param carries the net number of wraps for each result column; zero on entry
     * @param firstNonZero the first nonzero index in the left row
     * @param resultColumnCount the number of result columns
     */
    private static void accumulateExactRow(final int[] leftRow, final int[][] rightRows, final long[] sums, final int[] carries, final int firstNonZero,
            final int resultColumnCount) {
        initializeExactSums(leftRow[firstNonZero], rightRows[firstNonZero], sums, 0, resultColumnCount);

        for (int k = firstNonZero + 1; k < leftRow.length; k++) {
            final long left = leftRow[k];

            if (left == 0) {
                continue;
            }

            final int[] rightRow = rightRows[k];

            for (int j = 0; j < resultColumnCount; j++) {
                final long term = left * rightRow[j];
                final long sum = sums[j];
                final long next = sum + term;

                // Same test as Math.addExact: the add wrapped iff sum and term share a sign that next lacks, so the
                // first shift yields -1 (all bits) for a wrap and 0 otherwise. A wrap moves in the direction of
                // term's sign, which (term >> 63) | 1 gives as -1 or +1. Kept branch-free on purpose: measured as
                // fast as the Math.addExact loop it replaced, and about twice as fast in matrixMultiplyWidenedExact.
                carries[j] += (int) ((((sum ^ next) & (term ^ next)) >> 63) & ((term >> 63) | 1));

                sums[j] = next;
            }
        }
    }

    /**
     * Returns a {@code Matrix<Integer>} containing the boxed values of this matrix.
     * The conversion preserves both dimensions and may run in parallel.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix primitive = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * Matrix<Integer> boxed = primitive.boxed();
     * boxed.get(0, 1);                        // returns Integer 2
     * boxed.get(1, 0);                        // returns Integer 3
     *
     * IntMatrix.unbox(primitive.boxed()).equals(primitive); // returns true (round-trip)
     * IntMatrix.empty().boxed().isEmpty();                  // returns true
     * }</pre>
     *
     * @return a new {@code Matrix<Integer>} with independent rows and the same shape and values,
     *         retaining {@code Integer.class} as its element type even when empty
     * @see #unbox(Matrix)
     */
    public Matrix<Integer> boxed() {
        final Integer[][] result = new Integer[rowCount][];

        if (!isEmpty() && Matrices.shouldRunInParallel(this, elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
            for (int i = 0; i < rowCount; i++) {
                result[i] = new Integer[columnCount];
            }

            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final int[] sourceRow = a[i];
                    final Integer[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = sourceRow[j]; // NOSONAR
                    }
                }
            });
        } else if (columnCount == 1) {
            for (int i = 0; i < rowCount; i++) {
                result[i] = new Integer[] { a[i][0] };
            }
        } else {
            for (int i = 0; i < rowCount; i++) {
                final int[] sourceRow = a[i];
                final Integer[] resultRow = new Integer[columnCount];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = sourceRow[j]; // NOSONAR
                }

                result[i] = resultRow;
            }
        }

        return Matrix.newResult(result, null, columnCount);
    }

    /**
     * Converts each cell to {@code long} and returns the result in a {@link LongMatrix}.
     * Java's widening conversion preserves the value and sign of every {@code int}.
     *
     * <p>The conversion preserves both dimensions and may run in parallel.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix intMatrix = IntMatrix.wrap(new int[][] {{1, 2}});
     * LongMatrix longMatrix = intMatrix.toLongMatrix();
     * longMatrix.get(0, 0);                   // returns 1L
     * longMatrix.get(0, 1);                   // returns 2L
     *
     * IntMatrix max = IntMatrix.wrap(new int[][] {{Integer.MAX_VALUE}});
     * max.toLongMatrix().get(0, 0);               // returns 2147483647L (exact widening)
     * IntMatrix.empty().toLongMatrix().isEmpty(); // returns true
     * }</pre>
     *
     * @return a matrix with the same shape and independent rows, or {@link LongMatrix#empty()} for a {@code 0 x 0} input
     * @see #mapToLong(Throwables.IntToLongFunction)
     * @see #toFloatMatrix()
     * @see #toDoubleMatrix()
     * @see LongMatrix#from(int[]...)
     */
    public LongMatrix toLongMatrix() {
        return LongMatrix.fromRows(a, columnCount);
    }

    /**
     * Converts each cell to {@code float} and returns the result in a {@link FloatMatrix}.
     * A {@code float} has 24 bits of significand precision. Integers with magnitude greater than
     * 2<sup>24</sup> may round to the nearest representable value. For example,
     * {@code Integer.MAX_VALUE} rounds to 2<sup>31</sup>. All {@code int} values are within the finite
     * range of {@code float}.
     *
     * <p>The conversion preserves both dimensions and may run in parallel.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix intMatrix = IntMatrix.wrap(new int[][] {{1, 2}});
     * FloatMatrix floatMatrix = intMatrix.toFloatMatrix();
     * floatMatrix.get(0, 0);                  // returns 1.0f
     * floatMatrix.get(0, 1);                  // returns 2.0f
     *
     * IntMatrix big = IntMatrix.wrap(new int[][] {{16_777_217}});
     * big.toFloatMatrix().get(0, 0);               // returns 1.6777216E7f (precision lost beyond 2^24)
     * IntMatrix.empty().toFloatMatrix().isEmpty(); // returns true
     * }</pre>
     *
     * @return a matrix with the same shape and independent rows, or {@link FloatMatrix#empty()} for a {@code 0 x 0} input
     * @see #toLongMatrix()
     * @see #toDoubleMatrix()
     * @see FloatMatrix#from(int[]...)
     */
    public FloatMatrix toFloatMatrix() {
        return FloatMatrix.fromRows(a, columnCount);
    }

    /**
     * Converts each cell to {@code double} and returns the result in a {@link DoubleMatrix}.
     * Every {@code int} value is exactly representable with the 53 bits of significand precision
     * of a {@code double}.
     *
     * <p>The conversion preserves both dimensions and may run in parallel.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix intMatrix = IntMatrix.wrap(new int[][] {{1, 2}});
     * DoubleMatrix doubleMatrix = intMatrix.toDoubleMatrix();
     * doubleMatrix.get(0, 0);                 // returns 1.0
     * doubleMatrix.get(0, 1);                 // returns 2.0
     *
     * IntMatrix max = IntMatrix.wrap(new int[][] {{Integer.MAX_VALUE}});
     * max.toDoubleMatrix().get(0, 0);               // returns 2.147483647E9 (exact widening)
     * IntMatrix.empty().toDoubleMatrix().isEmpty(); // returns true
     * }</pre>
     *
     * @return a matrix with the same shape and independent rows, or {@link DoubleMatrix#empty()} for a {@code 0 x 0} input
     * @see #mapToDouble(Throwables.IntToDoubleFunction)
     * @see #toLongMatrix()
     * @see #toFloatMatrix()
     * @see DoubleMatrix#from(int[]...)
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
     * IntMatrix a = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix b = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});
     *
     * IntMatrix product = a.zipWith(b, (x, y) -> x * y);
     * product.get(0, 1);                      // returns 12 -> [[5, 12], [21, 32]]
     *
     * IntMatrix max = a.zipWith(b, Math::max);
     * max.get(0, 0);                          // returns 5 -> [[5, 6], [7, 8]]
     *
     * IntMatrix wrongShape = IntMatrix.wrap(new int[][] {{1, 2, 3}});
     * a.zipWith(wrongShape, (x, y) -> x + y);                              // throws IllegalArgumentException (different shapes)
     * a.zipWith(b, (Throwables.IntBinaryOperator<RuntimeException>) null); // throws IllegalArgumentException (null function)
     * }</pre>
     *
     * @param <E> the type of exception the zip function may throw
     * @param other the second matrix
     * @param zipFunction the function to apply to corresponding values
     * @return a matrix of the combined values with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if an input matrix or {@code zipFunction} is {@code null} or the shapes differ
     * @throws E if {@code zipFunction} throws while combining values
     * @see #zipWith(IntMatrix, IntMatrix, Throwables.IntTernaryOperator)
     * @see #add(IntMatrix)
     * @see #subtract(IntMatrix)
     * @see #matrixMultiply(IntMatrix)
     */
    public <E extends Exception> IntMatrix zipWith(final IntMatrix other, final Throwables.IntBinaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        checkZipShape(other);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final int[][] rows = a;
        final int[][] otherData = other.a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final int[][] result = new int[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final int[] row = rows[i];
                    final int[] otherRow = otherData[i];
                    final int first = zipFunction.applyAsInt(row[fromCol], otherRow[fromCol]);
                    final int[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, int[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsInt(row[j], otherRow[j]);
                    }
                }
            });
            return wrapResult(result, cols);
        }

        int[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final int[] row = rows[i];
            final int[] otherRow = otherData[i];
            final int first = zipFunction.applyAsInt(row[0], otherRow[0]);
            if (result == null) {
                result = new int[rowCount][];
            }

            final int[] resultRow = new int[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = zipFunction.applyAsInt(row[j], otherRow[j]);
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
     * IntMatrix a = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix b = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});
     * IntMatrix c = IntMatrix.wrap(new int[][] {{9, 10}, {11, 12}});
     *
     * IntMatrix sum = a.zipWith(b, c, (x, y, z) -> x + y + z);
     * sum.get(0, 0);                          // returns 15 -> [[15, 18], [21, 24]]
     *
     * IntMatrix weighted = a.zipWith(b, c, (x, y, z) -> x * 2 + y * 3 + z * 5);
     * weighted.get(0, 0);                     // returns 62 -> [[62, 72], [82, 92]]
     *
     * IntMatrix wrongShape = IntMatrix.wrap(new int[][] {{1, 2, 3}});
     * a.zipWith(wrongShape, c, (x, y, z) -> x);                                // throws IllegalArgumentException (different shapes)
     * a.zipWith(b, c, (Throwables.IntTernaryOperator<RuntimeException>) null); // throws IllegalArgumentException (null function)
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
     * @see #zipWith(IntMatrix, Throwables.IntBinaryOperator)
     */
    public <E extends Exception> IntMatrix zipWith(final IntMatrix other, final IntMatrix third, final Throwables.IntTernaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        checkZipShape(other, third);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final int[][] rows = a;
        final int[][] otherData = other.a;
        final int[][] thirdData = third.a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final int[][] result = new int[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final int[] row = rows[i];
                    final int[] otherRow = otherData[i];
                    final int[] thirdRow = thirdData[i];
                    final int first = zipFunction.applyAsInt(row[fromCol], otherRow[fromCol], thirdRow[fromCol]);
                    final int[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, int[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsInt(row[j], otherRow[j], thirdRow[j]);
                    }
                }
            });
            return wrapResult(result, cols);
        }

        int[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final int[] row = rows[i];
            final int[] otherRow = otherData[i];
            final int[] thirdRow = thirdData[i];
            final int first = zipFunction.applyAsInt(row[0], otherRow[0], thirdRow[0]);
            if (result == null) {
                result = new int[rowCount][];
            }

            final int[] resultRow = new int[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = zipFunction.applyAsInt(row[j], otherRow[j], thirdRow[j]);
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.mainDiagonalStream().toArray();  // returns [1, 5, 9]
     * matrix.mainDiagonalStream().sum();      // returns 15
     *
     * IntMatrix.empty().mainDiagonalStream().count(); // returns 0 (empty stream)
     * IntMatrix rectangular = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.mainDiagonalStream().toArray(); // returns [1, 5]
     * }</pre>
     *
     * @return a stream of {@code min(rowCount, columnCount)} elements, empty if either dimension is zero
     * @see #mainDiagonalCopy()
     * @see #mainDiagonalPoints()
     */
    @Override
    public IntStream mainDiagonalStream() {
        return isEmpty() ? IntStream.empty() : lineStream(a, diagonalLength(), 0, 1);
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.antiDiagonalStream().toArray();  // returns [3, 5, 7]
     * matrix.antiDiagonalStream().sum();      // returns 15
     *
     * IntMatrix.empty().antiDiagonalStream().count(); // returns 0 (empty stream)
     * IntMatrix rectangular = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.antiDiagonalStream().toArray(); // returns [3, 5]
     * }</pre>
     *
     * @return a stream of {@code min(rowCount, columnCount)} elements, empty if either dimension is zero
     * @see #antiDiagonalCopy()
     * @see #antiDiagonalPoints()
     */
    @Override
    public IntStream antiDiagonalStream() {
        return isEmpty() ? IntStream.empty() : lineStream(a, diagonalLength(), columnCount - 1, -1);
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
    private static IntStream lineStream(final int[][] backingRows, final int end, final int firstColumn, final int columnStep) {
        return IntStream.of(new RowsBackedIntIterator(backingRows) {
            private int cursor;

            private int columnAt(final int row) {
                return firstColumn + row * columnStep;
            }

            @Override
            public boolean hasNext() {
                return cursor < end;
            }

            @Override
            public int nextInt() throws NoSuchElementException {
                if (cursor >= end) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int row = cursor++;
                final int value = rows[row][columnAt(row)];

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
            public int[] toArray() {
                final int[] result = new int[end - cursor];
                final int[][] data = rows;

                for (int i = 0, row = cursor; row < end; i++, row++) {
                    result[i] = data[row][columnAt(row)];
                }

                cursor = end;
                rows = null;
                return result;
            }

            @Override
            public IntList toList() {
                return IntList.of(toArray());
            }
        });
    }

    /**
     * Returns a stream of all elements in row-major order.
     * The stream visits rows from top to bottom and reads each row from left to right.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     *
     * <p>Calling {@code toArray()} or {@code toIntList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.
     * The boxed {@code toList()} collects values incrementally and does not perform this size check.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.rowMajorStream().toArray();    // returns [1, 2, 3, 4]
     * matrix.rowMajorStream().sum();        // returns 10
     *
     * IntMatrix.empty().rowMajorStream().count();             // returns 0 (empty stream)
     * IntMatrix.wrap(new int[][] {{7}}).rowMajorStream().sum(); // returns 7 (single element)
     * }</pre>
     *
     * @return a stream of the elements, empty if the matrix is empty
     * @see #rowMajorStream(int, int)
     * @see #rowStreams()
     * @see #rowMajorPoints()
     */
    @Override
    public IntStream rowMajorStream() {
        return rowMajorStream(0, rowCount);
    }

    /**
     * Returns a stream of elements from the rows in {@code [fromRowIndex, toRowIndex)} in row-major order.
     * The stream visits rows from top to bottom and reads each row from left to right.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     *
     * <p>Calling {@code toArray()} or {@code toIntList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.
     * The boxed {@code toList()} collects values incrementally and does not perform this size check.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}, {5, 6}});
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
    public IntStream rowMajorStream(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex || isEmpty()) {
            return IntStream.empty();
        }

        return IntStream.of(rowMajorIterator(a, columnCount, fromRowIndex, toRowIndex));
    }

    /**
     * Creates a static row-major iterator so {@code IntMatrix.this} is not captured and the
     * backing row array can be cleared once traversal completes.
     *
     * @param backingRows the matrix's backing rows
     * @param columnCount the matrix's column count
     * @param fromRowIndex the starting row index (inclusive)
     * @param toRowIndex the ending row index (exclusive)
     * @return a row-major iterator over the specified row range
     */
    private static IntIteratorEx rowMajorIterator(final int[][] backingRows, final int columnCount, final int fromRowIndex, final int toRowIndex) {
        return new RowsBackedIntIterator(backingRows) {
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
            public int nextInt() throws NoSuchElementException {
                if (i >= toRowIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int result = rows[i][j++];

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

                if (n >= remainingCount()) {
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
                final long result = remainingCount();
                i = toRowIndex;
                j = 0;
                rows = null;
                return result;
            }

            /**
             * Consumes the remaining elements into an array.
             *
             * @return the remaining elements in traversal order
             * @throws IllegalStateException if more than {@code Integer.MAX_VALUE} elements remain
             */
            @Override
            public int[] toArray() throws IllegalStateException {
                // count() is terminal and consumes the iterator, so sizing must not call it.
                final int len = toArrayLength(remainingCount());
                final int[] result = len == 0 ? new int[0] : copyRowMajor(rows, i, j, len);
                i = toRowIndex;
                j = 0;
                rows = null;
                return result;
            }

            private long remainingCount() {
                return (long) (toRowIndex - i) * columnCount - j;
            }

            @Override
            public IntList toList() {
                return IntList.of(toArray());
            }
        };
    }

    /**
     * Returns a stream of all elements in column-major order.
     * The stream visits columns from left to right and reads each column from top to bottom.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     *
     * <p>Calling {@code toArray()} or {@code toIntList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.
     * The boxed {@code toList()} collects values incrementally and does not perform this size check.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.columnMajorStream().toArray();      // returns [1, 3, 2, 4] (column-major)
     * matrix.columnMajorStream().sum();          // returns 10
     *
     * IntMatrix.empty().columnMajorStream().count();             // returns 0 (empty stream)
     * IntMatrix.wrap(new int[][] {{7}}).columnMajorStream().sum(); // returns 7 (single element)
     * }</pre>
     *
     * @return a stream of the elements, empty if the matrix is empty
     * @see #columnMajorStream(int, int)
     * @see #columnStreams()
     * @see #columnMajorPoints()
     */
    @Override
    public IntStream columnMajorStream() {
        return columnMajorStream(0, columnCount);
    }

    /**
     * Returns a stream of elements from the columns in {@code [fromColumnIndex, toColumnIndex)} in column-major order.
     * The stream visits columns from left to right and reads each column from top to bottom.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     *
     * <p>Calling {@code toArray()} or {@code toIntList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.
     * The boxed {@code toList()} collects values incrementally and does not perform this size check.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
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
    public IntStream columnMajorStream(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex || isEmpty()) {
            return IntStream.empty();
        }

        return IntStream.of(columnMajorIterator(a, rowCount, fromColumnIndex, toColumnIndex));
    }

    /**
     * Creates a static column-major iterator so {@code IntMatrix.this} is not captured and the
     * backing row array can be cleared once traversal completes.
     *
     * @param backingRows the matrix's backing rows
     * @param rowCount the matrix's row count
     * @param fromColumnIndex the starting column index (inclusive)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a column-major iterator over the specified column range
     */
    private static IntIteratorEx columnMajorIterator(final int[][] backingRows, final int rowCount, final int fromColumnIndex, final int toColumnIndex) {
        return new RowsBackedIntIterator(backingRows) {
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
            public int nextInt() throws NoSuchElementException {
                if (j >= toColumnIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int result = rows[i++][j];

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

                if (n >= remainingCount()) {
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
                final long result = remainingCount();
                i = 0;
                j = toColumnIndex;
                rows = null;
                return result;
            }

            /**
             * Consumes the remaining elements into an array.
             *
             * @return the remaining elements in traversal order
             * @throws IllegalStateException if more than {@code Integer.MAX_VALUE} elements remain
             */
            @Override
            public int[] toArray() throws IllegalStateException {
                // count() is terminal and consumes the iterator, so sizing must not call it.
                final int len = toArrayLength(remainingCount());
                final int[] c = new int[len];

                if (len == 0) {
                    return c;
                }

                final int[][] backing = rows;
                int k = 0;
                int col = j;

                if (i > 0) {
                    for (int row = i; row < rowCount; row++) {
                        c[k++] = backing[row][col];
                    }

                    col++;
                }

                final int fullCols = toColumnIndex - col;

                if (shouldTileTranspose(rowCount, fullCols)) {
                    // Tile remaining full columns in TRANSPOSE_TILE_SIZE blocks with col outer and row inner so
                    // writes into c are contiguous (stride 1), avoiding power-of-2 set-associative cache thrashing.
                    for (int colTile = col; colTile < toColumnIndex;) {
                        final int colEnd = toColumnIndex - colTile > TRANSPOSE_TILE_SIZE ? colTile + TRANSPOSE_TILE_SIZE : toColumnIndex;

                        for (int rowTile = 0; rowTile < rowCount;) {
                            final int rowEnd = rowCount - rowTile > TRANSPOSE_TILE_SIZE ? rowTile + TRANSPOSE_TILE_SIZE : rowCount;

                            for (int cIdx = colTile; cIdx < colEnd; cIdx++) {
                                int dst = k + (cIdx - col) * rowCount + rowTile;

                                for (int row = rowTile; row < rowEnd; row++) {
                                    c[dst++] = backing[row][cIdx];
                                }
                            }

                            rowTile = rowEnd;
                        }

                        colTile = colEnd;
                    }
                } else if (rowCount == 1) {
                    System.arraycopy(backing[0], col, c, k, fullCols);
                } else {
                    for (; col < toColumnIndex; col++) {
                        for (int row = 0; row < rowCount; row++) {
                            c[k++] = backing[row][col];
                        }
                    }
                }

                i = 0;
                j = toColumnIndex;
                rows = null;

                return c;
            }

            private long remainingCount() {
                return (long) (toColumnIndex - j) * rowCount - i;
            }

            @Override
            public IntList toList() {
                return IntList.of(toArray());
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}, {5, 6}});
     * matrix.rowStreams().count();            // returns 3 (one stream per row)
     * matrix.rowStreams()
     *     .mapToInt(row -> row.sum())
     *     .toArray();                         // returns [3, 7, 11]
     *
     * IntMatrix.empty().rowStreams().count();                  // returns 0 (no rows)
     * IntMatrix.wrap(new int[][] {{7, 8}}).rowStreams().count(); // returns 1 (single row)
     * }</pre>
     *
     * @return one stream per row, with empty inner streams when there are no columns
     * @see #rowMajorStream(int, int)
     * @see #rowStreams(int, int)
     * @see #rowPoints()
     */
    @Override
    public Stream<IntStream> rowStreams() {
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}, {5, 6}});
     * matrix.rowStreams(1, 3).count();        // returns 2 (rows 1 and 2)
     * matrix.rowStreams(0, 2)
     *     .mapToInt(row -> row.max().orElse(0))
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
    public Stream<IntStream> rowStreams(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex) {
            return Stream.empty();
        }

        if (columnCount == 0) {
            return emptyInnerStreams(toRowIndex - fromRowIndex, IntStream::empty);
        }

        return IndexedStreamIterator.stream(a, fromRowIndex, toRowIndex, (rows, index) -> IntStream.of(rows[index]));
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.columnStreams().count();         // returns 3 (one stream per column)
     * matrix.columnStreams()
     *     .mapToInt(col -> col.sum())
     *     .toArray();                         // returns [5, 7, 9]
     *
     * IntMatrix.empty().columnStreams().count();                    // returns 0 (no columns)
     * IntMatrix.wrap(new int[][] {{7}, {8}}).columnStreams().count(); // returns 1 (single column)
     * }</pre>
     *
     * @return one stream per column, with empty inner streams when there are no rows
     * @see #columnMajorStream(int, int)
     * @see #columnStreams(int, int)
     * @see #columnPoints()
     */
    @Override
    public Stream<IntStream> columnStreams() {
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.columnStreams(1, 3).count();     // returns 2 (columns 1 and 2)
     * matrix.columnStreams(0, 2)
     *     .mapToInt(col -> col.sum())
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
    public Stream<IntStream> columnStreams(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex) {
            return Stream.empty();
        }

        if (rowCount == 0) {
            return emptyInnerStreams(toColumnIndex - fromColumnIndex, IntStream::empty);
        }

        return IndexedStreamIterator.stream(a, fromColumnIndex, toColumnIndex, (rows, index) -> lineStream(rows, rows.length, index, 0));
    }

    @Override
    int elementBytes() {
        return Integer.BYTES;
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
    int length(final int[] row) {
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     *
     * java.util.concurrent.atomic.AtomicInteger sum = new java.util.concurrent.atomic.AtomicInteger();
     * matrix.forEach(sum::addAndGet);
     * sum.get();                              // 10 (sum of all elements)
     *
     * java.util.concurrent.atomic.AtomicInteger count = new java.util.concurrent.atomic.AtomicInteger();
     * matrix.forEach(value -> count.incrementAndGet());
     * count.get();                            // 4 (number of elements)
     *
     * java.util.concurrent.atomic.AtomicInteger emptySum = new java.util.concurrent.atomic.AtomicInteger();
     * IntMatrix.empty().forEach(emptySum::addAndGet);
     * emptySum.get();                                                  // 0 (no elements visited)
     * matrix.forEach((Throwables.IntConsumer<RuntimeException>) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception the action may throw
     * @param action the action to perform for each cell
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a cell
     * @see #forEach(int, int, int, int, Throwables.IntConsumer)
     * @see #map(Throwables.IntUnaryOperator)
     * @see #updateAll(Throwables.IntUnaryOperator)
     */
    public <E extends Exception> void forEach(final Throwables.IntConsumer<E> action) throws IllegalArgumentException, E {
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     *
     * java.util.concurrent.atomic.AtomicInteger center = new java.util.concurrent.atomic.AtomicInteger();
     * matrix.forEach(1, 2, 1, 2, center::set);
     * int centerValue = center.get();          // 5 (center element only)
     *
     * java.util.concurrent.atomic.AtomicInteger subSum = new java.util.concurrent.atomic.AtomicInteger();
     * matrix.forEach(0, 2, 1, 3, subSum::addAndGet);
     * int selectedSum = subSum.get();          // 16 (2 + 3 + 5 + 6)
     *
     * matrix.forEach(0, 5, 0, 3, value -> { });                                    // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * matrix.forEach(0, 2, 0, 2, (Throwables.IntConsumer<RuntimeException>) null); // throws IllegalArgumentException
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
     * @see #forEach(Throwables.IntConsumer)
     */
    public <E extends Exception> void forEach(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex,
            final Throwables.IntConsumer<E> action) throws IndexOutOfBoundsException, IllegalArgumentException, E {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);
        N.checkArgNotNull(action, cs.action);

        if (fromRowIndex == toRowIndex || fromColumnIndex == toColumnIndex) {
            return;
        }

        if (Matrices.shouldRunInParallel(this, ((long) (toRowIndex - fromRowIndex)) * (toColumnIndex - fromColumnIndex))) {
            Matrices.forEachCallbackBlock(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, Integer.BYTES, 1, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final int[] currentRow = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        action.accept(currentRow[j]);
                    }
                }
            });
        } else {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final int[] currentRow = a[i];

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
     * IntMatrix matrix1 = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix matrix2 = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * boolean sameHash = matrix1.hashCode() == matrix2.hashCode(); // true (equal content)
     *
     * IntMatrix different = IntMatrix.wrap(new int[][] {{1, 2}, {3, 5}});
     * boolean sameHashForDifferentContent = matrix1.hashCode() == different.hashCode(); // false for these values
     * IntMatrix.empty().hashCode();                                                     // returns a stable hash for the empty matrix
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

        for (final int[] row : a) {
            result = 31 * result + java.util.Arrays.hashCode(row);
        }

        return result;
    }

    /**
     * Compares this matrix with the specified object by type, shape and cell values.
     * Only another {@code IntMatrix} with the same dimensions and equal corresponding cells
     * can be equal to this matrix. Both dimensions matter even when the matrices are empty.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix m1 = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix m2 = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * m1.equals(m2);                          // returns true (same shape and elements)
     *
     * IntMatrix m3 = IntMatrix.wrap(new int[][] {{1, 2}, {3, 5}});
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

        if (obj instanceof final IntMatrix another) {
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
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * matrix.toString();                      // returns "[[1, 2], [3, 4]]"
     *
     * IntMatrix single = IntMatrix.wrap(new int[][] {{7}});
     * single.toString();                     // returns "[[7]]"
     * IntMatrix.empty().toString();          // returns "[]"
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
    private abstract static class RowsBackedIntIterator extends IntIteratorEx {
        /** The backing rows, or {@code null} once the iterator no longer needs them. */
        int[][] rows;

        RowsBackedIntIterator(final int[][] rows) {
            this.rows = rows;
        }
    }
}
