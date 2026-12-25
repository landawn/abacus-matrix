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
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.random.RandomGenerator;

import com.landawn.abacus.util.Array;
import com.landawn.abacus.util.Arrays;
import com.landawn.abacus.util.InternalUtil;
import com.landawn.abacus.util.N;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.ShortList;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.u.OptionalShort;
import com.landawn.abacus.util.stream.ShortIteratorEx;
import com.landawn.abacus.util.stream.ShortStream;
import com.landawn.abacus.util.stream.Stream;

/**
 * A mutable, rectangular matrix of {@code short} values with {@code short[][]} storage.
 *
 * <h2>Storage and shape</h2>
 *
 * <p>The constructor and {@link #wrap(short[]...)} require distinct, non-null rows of equal
 * length. They copy the outer array and share the rows. Cell changes are visible in both
 * directions. Replacing a row in the caller's outer array leaves the matrix unchanged.
 * {@link #copyOf(short[]...)} copies each row separately, even when a row appears more than once.</p>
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
 * <p>{@link #add(ShortMatrix)} and {@link #subtract(ShortMatrix)} operate cell by cell.
 * {@link #matrixMultiply(ShortMatrix)} computes row-by-column dot products. Results wrap
 * modulo 2<sup>16</sup> in the signed {@code short} range. The corresponding
 * {@link #addExact(ShortMatrix)}, {@link #subtractExact(ShortMatrix)} and
 * {@link #matrixMultiplyExact(ShortMatrix)} methods throw {@link ArithmeticException}
 * if a finished result cell is outside that range.</p>
 *
 * <p>{@link #addWidened(ShortMatrix)} and {@link #subtractWidened(ShortMatrix)} return an
 * {@link IntMatrix}. {@link #matrixMultiplyWidened(ShortMatrix)} returns exact dot products in
 * a {@link LongMatrix}. The {@code map} and {@code zipWith} operators return {@code short}
 * values, so the operator must narrow any {@code int} calculation itself.</p>
 *
 * <p>{@code rowMajorStream().sum()} throws {@link ArithmeticException} if the final total
 * falls outside the {@code int} range. This can occur with more than 65,536 cells.
 * For a {@code long} total, use {@code rowMajorStream().summaryStatistics().getSum()},
 * which checks the running total for {@code long} overflow. Use {@link #rowStreams()} and
 * {@link #columnStreams()} for per-row and per-column reductions.</p>
 *
 * <h2>Conversions</h2>
 *
 * <p>{@link #boxed()} returns a {@code Matrix<Short>}. {@link #unbox(Matrix)} converts
 * {@code null} cells to {@code 0}. {@link #mapToObj(Throwables.ShortFunction, Class)}
 * maps cells to a reference type. Both {@code boxed()} and {@code mapToObj} retain the
 * result element type even for an empty matrix.</p>
 *
 * <p>{@link #toIntMatrix()}, {@link #toLongMatrix()}, {@link #toFloatMatrix()} and
 * {@link #toDoubleMatrix()} preserve every {@code short} value.</p>
 *
 * <h2>Example</h2>
 *
 * <pre>{@code
 * ShortMatrix samples = ShortMatrix.wrap(new short[] { 300, 400 });
 * LongMatrix squaredLength = samples.matrixMultiplyWidened(samples.transpose());
 * assert squaredLength.get(0, 0) == 250_000L;
 * }</pre>
 *
 * @see AbstractMatrix
 * @see Matrices
 * @see Matrix
 * @see BooleanMatrix
 * @see ByteMatrix
 * @see CharMatrix
 * @see IntMatrix
 * @see LongMatrix
 * @see FloatMatrix
 * @see DoubleMatrix
 */
public final class ShortMatrix extends AbstractMatrix<short[], ShortList, ShortStream, Stream<ShortStream>, ShortMatrix> {

    /** The number of distinct {@code short} values, used as the bound for full-range random generation. */
    private static final int BOUND = Short.MAX_VALUE - Short.MIN_VALUE + 1;

    /** The shared {@code 0 x 0} short matrix returned by {@link #empty()} and operations that produce a {@code 0 x 0} result. */
    private static final ShortMatrix EMPTY_SHORT_MATRIX = new ShortMatrix(new short[0][0]);

    /** L1-resident column strip width (~16 KB of {@code short} elements) for strip-mined matrix multiplication. */
    private static final int MATRIX_MULTIPLY_SHORT_TILE_J = 8192;

    /** L1-resident column strip width (~16 KB of {@code long} elements) for strip-mined widened matrix multiplication. */
    private static final int MATRIX_MULTIPLY_LONG_TILE_J = 2048;

    /** Chunk size for packing the right-hand column during matrix-vector multiplication (4 KB of {@code short}s). */
    private static final int MATRIX_VECTOR_PACK_CHUNK = 2048;

    /** The fewest inner cells for which a parallel exact matrix-vector product uses {@link #longDotProduct}. */
    private static final int LONG_DOT_PRODUCT_LENGTH = 256;

    /**
     * Constructs a matrix that shares the supplied row arrays.
     * The constructor copies the outer array. Replacing a row in {@code a} leaves the matrix
     * unchanged. Changes to a shared row are visible to both the caller and the matrix.
     * Use {@link #copyOf(short[]...)} for independent rows.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * short[][] data = {{1, 2}, {3, 4}};
     * ShortMatrix matrix = new ShortMatrix(data);
     * matrix.get(0, 0);                            // returns (short) 1
     * data[0][0] = 99;                             // shared storage: matrix.get(0, 0) now returns (short) 99
     *
     * new ShortMatrix((short[][]) null);              // throws IllegalArgumentException
     * new ShortMatrix(new short[0][0]).columnCount(); // returns 0
     * new ShortMatrix(new short[][] {{1, 2}, {3}});   // throws IllegalArgumentException (jagged rows)
     * }</pre>
     *
     * @param a the rectangular array of distinct rows to share
     * @throws IllegalArgumentException if {@code a} or any row is {@code null}, the rows have different lengths,
     *         or two positions reference the same row array
     * @see #wrap(short[]...)
     */
    public ShortMatrix(final short[][] a) throws IllegalArgumentException {
        super(a, short.class);
    }

    /**
     * Constructs a matrix with an explicit column count, including a matrix with no rows.
     *
     * @param a the rectangular, non-null array of distinct, non-null row arrays
     * @param columnCount the non-negative logical column count
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code columnCount} is negative,
     *         if a row is {@code null} or its length differs from {@code columnCount}, or if two rows are the same array
     */
    ShortMatrix(final short[][] a, final int columnCount) throws IllegalArgumentException {
        super(a, short.class, columnCount);
    }

    /**
     * Constructs a matrix, optionally trusting library-allocated outer and row arrays.
     *
     * @param a the freshly allocated outer array of non-{@code null}, rectangular, identity-distinct row arrays
     *        when {@code rowsAreKnownDistinct} is {@code true}; otherwise the array of row arrays to snapshot and validate
     * @param columnCount the non-negative logical column count
     * @param rowsAreKnownDistinct {@code true} only when the caller owns a freshly allocated outer array whose rows are
     *        already known to be non-{@code null}, of length {@code columnCount}, and identity-distinct (skipping
     *        outer-array cloning and per-row scanning)
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code columnCount} is negative, or,
     *         when {@code rowsAreKnownDistinct} is {@code false}, if any row of {@code a} is {@code null}, its length
     *         differs from {@code columnCount}, or two logical rows are the same array object
     */
    private ShortMatrix(final short[][] a, final int columnCount, final boolean rowsAreKnownDistinct) throws IllegalArgumentException {
        super(a, short.class, columnCount, rowsAreKnownDistinct);
    }

    /**
     * Wraps a freshly allocated library result array without cloning the outer array or re-scanning rows.
     *
     * @param a the freshly allocated outer array of non-{@code null}, rectangular, identity-distinct row arrays
     * @param columnCount the non-negative logical column count
     * @return the shared empty matrix when the result is {@code 0 x 0}, otherwise a new matrix retaining {@code a} directly
     * @throws IllegalArgumentException if {@code a} is {@code null} or {@code columnCount} is negative
     */
    static ShortMatrix wrapResult(final short[][] a, final int columnCount) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        // Every wrapResult(...) call site passes a freshly allocated outer array and freshly allocated rectangular rows,
        // so outer-array cloning, per-row bounds checks, and duplicate-row scanning can all be skipped.
        return a.length == 0 && columnCount == 0 ? EMPTY_SHORT_MATRIX : new ShortMatrix(a, columnCount, true);
    }

    /** Returns a zero-filled result for a validated shape, sharing only the 0 x 0 singleton. */
    static ShortMatrix newBlankResult(final int rowCount, final int columnCount) {
        return rowCount == 0 && columnCount == 0 ? EMPTY_SHORT_MATRIX : wrapResult(newRows(rowCount, columnCount), columnCount);
    }

    /**
     * Allocates a validated shape one row at a time. This avoids the cost of a
     * multidimensional allocation on tall matrices and keeps zero-length rows distinct.
     */
    static short[][] newRows(final int rowCount, final int columnCount) {
        final short[][] rows = new short[rowCount][];
        for (int i = 0; i < rowCount; i++) {
            rows[i] = new short[columnCount];
        }
        return rows;
    }

    /**
     * Returns the shared {@code 0 x 0} matrix.
     * A matrix with only one zero dimension is also empty and retains its other dimension.
     *
     * <p>Java arrays with no rows carry no column count. Wrapping or copying
     * {@code new short[0][n]} yields this singleton. To create a {@code 0 x n} matrix,
     * use {@code ShortMatrix.empty().resize(0, n)}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.empty();
     * matrix.rowCount();                                                  // returns 0
     * matrix.columnCount();                                               // returns 0
     * matrix.isEmpty();                                                   // returns true
     * matrix.elementCount();                                              // returns 0L
     * boolean sameSingleton = ShortMatrix.empty() == ShortMatrix.empty(); // true (same shared singleton)
     * }</pre>
     *
     * @return the shared {@code 0 x 0} matrix
     * @see #isEmpty()
     */
    public static ShortMatrix empty() {
        return EMPTY_SHORT_MATRIX;
    }

    /**
     * Wraps the supplied rows in a matrix.
     * The outer array is copied. Replacing a row in {@code a} leaves the matrix unchanged.
     * Changes to a shared row are visible to both the caller and the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * matrix.get(0, 1);                          // returns (short) 2
     * matrix.rowCount();                         // returns 2
     *
     * ShortMatrix.wrap((short[][]) null);             // throws IllegalArgumentException
     * ShortMatrix.wrap(new short[0][0]).isEmpty();    // returns true (empty input -> empty matrix)
     * ShortMatrix.wrap(new short[][] {{1, 2}, {3}});  // throws IllegalArgumentException (jagged rows)
     * }</pre>
     *
     * @param a the rectangular array of distinct rows to share
     * @return a matrix sharing the supplied rows, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null}, the rows have different lengths,
     *         or two positions reference the same row array
     * @see #copyOf(short[]...)
     */
    public static ShortMatrix wrap(final short[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);
        return a.length == 0 ? EMPTY_SHORT_MATRIX : new ShortMatrix(a);
    }

    /**
     * Copies the supplied rows into a matrix with independent storage.
     * Each row is copied separately, so the same input array can appear in multiple positions.
     * Changing a cell in the input or the matrix leaves the other unchanged.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * short[][] data = {{1, 2}, {3, 4}};
     * ShortMatrix matrix = ShortMatrix.copyOf(data);
     * data[0][0] = 10;
     * matrix.get(0, 0);                       // returns (short) 1 (copy is independent)
     *
     * ShortMatrix.copyOf((short[][]) null);            // throws IllegalArgumentException
     * ShortMatrix.copyOf(new short[][] {{1, 2}, {3}}); // throws IllegalArgumentException (non-rectangular)
     * }</pre>
     *
     * @param a the rectangular array of rows to copy
     * @return a matrix with independent copies of the rows, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null} or the rows have different lengths
     * @see #wrap(short[]...)
     * @see #copy()
     */
    public static ShortMatrix copyOf(final short[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_SHORT_MATRIX;
        }

        final short[][] rows = snapshotRectangularRows(a);
        final int columnCount = rows[0].length;

        for (int i = 0; i < rows.length; i++) {
            rows[i] = columnCount == 0 ? new short[0] : rows[i].clone();
        }

        return wrapResult(rows, columnCount);
    }

    /**
     * Creates a {@code 1 x columnCount} matrix of random {@code short} values.
     * Values are uniformly distributed over the full {@code short} range.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.randomRow(5);
     * matrix.rowCount();          // returns 1
     * matrix.columnCount();       // returns 5
     *
     * ShortMatrix.randomRow(0).columnCount();   // returns 0 (1x0 matrix)
     * ShortMatrix.randomRow(-1);                // throws IllegalArgumentException (negative columnCount)
     * }</pre>
     *
     * @param columnCount the non-negative number of columns
     * @return a matrix of shape {@code 1 x columnCount}, including {@code 1 x 0} when the row is empty
     * @throws IllegalArgumentException if {@code columnCount} is negative
     * @see #randomRow(int, RandomGenerator)
     * @see #random(int, int)
     */
    public static ShortMatrix randomRow(final int columnCount) throws IllegalArgumentException {
        return random(1, columnCount);
    }

    /**
     * Creates a {@code 1 x columnCount} matrix of random {@code short} values using the supplied generator.
     * With a uniform generator, values are uniformly distributed over the full {@code short} range.
     *
     * <p>Each cell uses {@code (short) (randomGenerator.nextInt(65536) + Short.MIN_VALUE)}
     * from left to right.
     * An empty matrix consumes no random values. Use a deterministically seeded generator
     * for reproducible results.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.randomRow(4, new java.util.Random(42L));
     * matrix.rowCount();          // returns 1
     * matrix.columnCount();       // returns 4
     *
     * ShortMatrix.randomRow(0, new java.util.Random(42L)).columnCount(); // returns 0 (1x0 matrix)
     * ShortMatrix.randomRow(-1, new java.util.Random(42L));              // throws IllegalArgumentException
     * ShortMatrix.randomRow(4, null);                                    // throws IllegalArgumentException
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
    public static ShortMatrix randomRow(final int columnCount, final RandomGenerator randomGenerator) throws IllegalArgumentException, RuntimeException {
        return random(1, columnCount, randomGenerator);
    }

    /**
     * Creates a {@code rowCount x columnCount} matrix of random {@code short} values.
     * Values are uniformly distributed over the full {@code short} range.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.random(2, 3);
     * matrix.rowCount();          // returns 2
     * matrix.columnCount();       // returns 3
     *
     * ShortMatrix.random(0, 0).isEmpty();    // returns true (shared empty singleton)
     * ShortMatrix.random(2, -1);             // throws IllegalArgumentException (negative columnCount)
     * ShortMatrix.random(-1, 2);             // throws IllegalArgumentException (negative rowCount)
     * }</pre>
     *
     * @param rowCount the non-negative number of rows
     * @param columnCount the non-negative number of columns
     * @return a matrix of shape {@code rowCount x columnCount}, or {@link #empty()} when both dimensions are zero
     * @throws IllegalArgumentException if either dimension is negative
     * @see #random(int, int, RandomGenerator)
     * @see #randomRow(int)
     */
    public static ShortMatrix random(final int rowCount, final int columnCount) throws IllegalArgumentException {
        checkNonNegativeShape(rowCount, columnCount);

        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        final short[][] a = new short[rowCount][];
        // Unpack four uniform 16-bit shorts per nextLong() and carry leftover 16-bit chunks across row boundaries.
        final ThreadLocalRandom rnd = ThreadLocalRandom.current();
        long bits = 0;
        int available = 0;

        for (int i = 0; i < rowCount; i++) {
            final short[] row = new short[columnCount];
            int j = 0;

            while (available > 0 && j < columnCount) {
                row[j++] = (short) bits;
                bits >>>= Short.SIZE;
                available--;
            }

            for (final int limit = columnCount - 3; j < limit; j += 4) {
                final long chunk = rnd.nextLong();
                row[j] = (short) chunk;
                row[j + 1] = (short) (chunk >>> 16);
                row[j + 2] = (short) (chunk >>> 32);
                row[j + 3] = (short) (chunk >>> 48);
            }

            if (j < columnCount) {
                bits = rnd.nextLong();
                available = 4;

                do {
                    row[j++] = (short) bits;
                    bits >>>= Short.SIZE;
                    available--;
                } while (j < columnCount);
            }

            a[i] = row;
        }

        return wrapResult(a, columnCount);
    }

    /**
     * Creates a {@code rowCount x columnCount} matrix of random {@code short} values using the supplied generator.
     * With a uniform generator, values are uniformly distributed over the full {@code short} range.
     *
     * <p>Each cell uses {@code (short) (randomGenerator.nextInt(65536) + Short.MIN_VALUE)}
     * in row-major order.
     * An empty matrix consumes no random values. Use a deterministically seeded generator
     * for reproducible results.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix m1 = ShortMatrix.random(2, 3, new java.util.Random(42L));
     * ShortMatrix m2 = ShortMatrix.random(2, 3, new java.util.Random(42L));
     * m1.equals(m2);                                                     // returns true (reproducible)
     *
     * boolean sharedEmpty = ShortMatrix.random(0, 0, new java.util.Random(42L)) == ShortMatrix.empty(); // true
     * ShortMatrix.random(2, 3, null);                                             // throws IllegalArgumentException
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
    public static ShortMatrix random(final int rowCount, final int columnCount, final RandomGenerator randomGenerator)
            throws IllegalArgumentException, RuntimeException {
        checkNonNegativeShape(rowCount, columnCount);
        N.checkArgNotNull(randomGenerator, cs.randomGenerator);

        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        // Draw cell (0, 0) before allocating the outer table and each row's first cell before
        // allocating that row, so a failing generator avoids wasting heap while preserving row-major order.
        final short firstValue = (short) (randomGenerator.nextInt(BOUND) + Short.MIN_VALUE);
        final short[][] a = new short[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final short firstCell = i == 0 ? firstValue : (short) (randomGenerator.nextInt(BOUND) + Short.MIN_VALUE);
            final short[] row = new short[columnCount];
            row[0] = firstCell;

            for (int j = 1; j < columnCount; j++) {
                row[j] = (short) (randomGenerator.nextInt(BOUND) + Short.MIN_VALUE);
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
     * ShortMatrix matrix = ShortMatrix.range((short) 0, (short) 5);
     * matrix.rowCopy(0);                                   // returns [0, 1, 2, 3, 4]
     * matrix.columnCount();                                // returns 5
     *
     * ShortMatrix.range((short) 5, (short) 0).columnCount();   // returns 0 (start >= end -> 1x0 matrix)
     * ShortMatrix.range((short) 3, (short) 4).columnCount();   // returns 1 (single value [[3]])
     * }</pre>
     *
     * @param startInclusive the starting value (inclusive)
     * @param endExclusive the ending value (exclusive)
     * @return a matrix with one row containing the generated values
     * @see #rangeClosed(short, short)
     */
    public static ShortMatrix range(final short startInclusive, final short endExclusive) {
        final short[] row = ownedRangeRow(Array.range(startInclusive, endExclusive));
        return wrapResult(new short[][] { row }, row.length);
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
     * ShortMatrix.range((short) 0, (short) 10, (short) 2).rowCopy(0);    // returns [0, 2, 4, 6, 8]
     * ShortMatrix.range((short) 10, (short) 0, (short) -2).rowCopy(0);   // returns [10, 8, 6, 4, 2]
     *
     * ShortMatrix.range((short) 0, (short) 10, (short) -1).columnCount();   // returns 0 (step is wrong direction)
     * ShortMatrix.range((short) 0, (short) 10, (short) 0);                  // throws IllegalArgumentException (zero step)
     * }</pre>
     *
     * @param startInclusive the starting value (inclusive)
     * @param endExclusive the ending value (exclusive)
     * @param step the nonzero increment
     * @return a matrix with one row containing the generated values
     * @throws IllegalArgumentException if {@code step} is zero
     * @see #rangeClosed(short, short, short)
     */
    public static ShortMatrix range(final short startInclusive, final short endExclusive, final short step) throws IllegalArgumentException {
        N.checkArgument(step != 0, "Parameter '{}' cannot be zero", cs.step);

        final short[] row = ownedRangeRow(Array.range(startInclusive, endExclusive, step));
        return wrapResult(new short[][] { row }, row.length);
    }

    /**
     * Creates a single row of consecutive values starting at {@code startInclusive} with increment {@code 1}.
     * The row includes {@code endInclusive}.
     * The result has shape {@code 1 x 0} if {@code startInclusive > endInclusive}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix.rangeClosed((short) 0, (short) 4).rowCopy(0);    // returns [0, 1, 2, 3, 4]
     * ShortMatrix.rangeClosed((short) 5, (short) 5).rowCopy(0);    // returns [5] (single element)
     *
     * ShortMatrix.rangeClosed((short) 5, (short) 0).columnCount();   // returns 0 (start > end -> 1x0 matrix)
     * ShortMatrix.rangeClosed((short) 0, (short) 0).columnCount();   // returns 1 (single element [[0]])
     * }</pre>
     *
     * @param startInclusive the starting value (inclusive)
     * @param endInclusive the ending value (inclusive)
     * @return a matrix with one row containing the generated values
     * @see #range(short, short)
     */
    public static ShortMatrix rangeClosed(final short startInclusive, final short endInclusive) {
        final short[] row = ownedRangeRow(Array.rangeClosed(startInclusive, endInclusive));
        return wrapResult(new short[][] { row }, row.length);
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
     * ShortMatrix.rangeClosed((short) 0, (short) 8, (short) 2).rowCopy(0);    // returns [0, 2, 4, 6, 8]
     * ShortMatrix.rangeClosed((short) 0, (short) 9, (short) 2).rowCopy(0);    // returns [0, 2, 4, 6, 8] (9 not reachable)
     * ShortMatrix.rangeClosed((short) 10, (short) 0, (short) -2).rowCopy(0);  // returns [10, 8, 6, 4, 2, 0]
     *
     * ShortMatrix.rangeClosed((short) 0, (short) 8, (short) -2).columnCount();   // returns 0 (wrong direction)
     * ShortMatrix.rangeClosed((short) 0, (short) 8, (short) 0);                  // throws IllegalArgumentException (zero step)
     * }</pre>
     *
     * @param startInclusive the starting value (inclusive)
     * @param endInclusive the ending value (inclusive if reached)
     * @param step the nonzero increment
     * @return a matrix with one row containing the generated values
     * @throws IllegalArgumentException if {@code step} is zero
     * @see #range(short, short, short)
     */
    public static ShortMatrix rangeClosed(final short startInclusive, final short endInclusive, final short step) throws IllegalArgumentException {
        N.checkArgument(step != 0, "Parameter '{}' cannot be zero", cs.step);

        final short[] row = ownedRangeRow(Array.rangeClosed(startInclusive, endInclusive, step));
        return wrapResult(new short[][] { row }, row.length);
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
    private static short[] ownedRangeRow(final short[] row) {
        return row.length == 0 ? new short[0] : row;
    }

    /**
     * Creates a square matrix by copying {@code mainDiagonal} onto the main diagonal.
     * The values run from top to bottom starting at the upper-left corner.
     * All other cells contain {@code 0}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.ofMainDiagonal(new short[] {1, 2, 3});
     * matrix.get(0, 0);                       // returns (short) 1
     * matrix.get(1, 1);                       // returns (short) 2
     * matrix.get(0, 1);                       // returns (short) 0 (off-diagonal)
     * // matrix is [[1, 0, 0], [0, 2, 0], [0, 0, 3]]
     *
     * ShortMatrix.ofMainDiagonal((short[]) null);             // throws IllegalArgumentException (null array)
     * ShortMatrix.ofMainDiagonal(new short[0]).isEmpty();     // returns true
     * }</pre>
     *
     * @param mainDiagonal the values of the main diagonal, in row order
     * @return a square matrix of side length {@code mainDiagonal.length}, or {@link #empty()} for an empty array
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null}
     * @see #ofAntiDiagonal(short[])
     * @see #ofDiagonals(short[], short[])
     */
    public static ShortMatrix ofMainDiagonal(final short[] mainDiagonal) throws IllegalArgumentException {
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
     * ShortMatrix matrix = ShortMatrix.ofAntiDiagonal(new short[] {1, 2, 3});
     * matrix.get(0, 2);                       // returns (short) 1
     * matrix.get(2, 0);                       // returns (short) 3
     * matrix.get(0, 0);                       // returns (short) 0 (off anti-diagonal)
     * // matrix is [[0, 0, 1], [0, 2, 0], [3, 0, 0]]
     *
     * ShortMatrix.ofAntiDiagonal((short[]) null);             // throws IllegalArgumentException (null array)
     * ShortMatrix.ofAntiDiagonal(new short[0]).isEmpty();     // returns true
     * }</pre>
     *
     * @param antiDiagonal the values of the anti-diagonal, in row order
     * @return a square matrix of side length {@code antiDiagonal.length}, or {@link #empty()} for an empty array
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null}
     * @see #ofMainDiagonal(short[])
     * @see #ofDiagonals(short[], short[])
     */
    public static ShortMatrix ofAntiDiagonal(final short[] antiDiagonal) throws IllegalArgumentException {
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
     * ShortMatrix matrix = ShortMatrix.ofDiagonals(new short[] {1, 2, 3}, new short[] {4, 5, 6});
     * matrix.get(0, 0);                       // returns (short) 1 (main diagonal)
     * matrix.get(0, 2);                       // returns (short) 4 (anti-diagonal)
     * matrix.get(1, 1);                       // returns (short) 2 (overlap: main takes precedence)
     * // matrix is [[1, 0, 4], [0, 2, 0], [6, 0, 3]]
     *
     * ShortMatrix.ofDiagonals((short[]) null, (short[]) null);             // throws IllegalArgumentException (both null)
     * ShortMatrix.ofDiagonals(new short[] {1, 2}, new short[] {3, 4, 5});  // throws IllegalArgumentException (length mismatch)
     * }</pre>
     *
     * @param mainDiagonal the main diagonal values, or {@code null} to omit them
     * @param antiDiagonal the anti-diagonal values, or {@code null} to omit them
     * @return a square matrix whose side length is the number of values in either nonempty array,
     *         or {@link #empty()} if neither array contains values
     * @throws IllegalArgumentException if both arrays are {@code null} or two nonempty arrays have different lengths
     * @see #ofMainDiagonal(short[])
     * @see #ofAntiDiagonal(short[])
     */
    public static ShortMatrix ofDiagonals(final short[] mainDiagonal, final short[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgument(mainDiagonal != null || antiDiagonal != null, "Both '{}' and '{}' cannot be null", cs.mainDiagonal, cs.antiDiagonal);

        final int mainLength = N.len(mainDiagonal);
        final int antiLength = N.len(antiDiagonal);
        N.checkArgument(mainLength == 0 || antiLength == 0 || mainLength == antiLength,
                "The lengths of 'mainDiagonal' and 'antiDiagonal' must be the same: mainDiagonal length={}, antiDiagonal length={}", mainLength, antiLength);

        final int len = Math.max(mainLength, antiLength);
        if (len == 0) {
            return EMPTY_SHORT_MATRIX;
        }

        final short[][] result = new short[len][];
        for (int i = 0; i < len; i++) {
            final short[] row = new short[len];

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
     * Converts a {@code Matrix<Short>} to a primitive {@code ShortMatrix}.
     * Each {@code null} cell becomes {@code 0}. The conversion preserves both dimensions
     * and may run in parallel.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Short> boxed = Matrix.wrap(Short.class, new Short[][] {{1, 2}, {3, 4}});
     * ShortMatrix primitive = ShortMatrix.unbox(boxed);
     * primitive.get(0, 1);                    // returns (short) 2
     * primitive.get(1, 0);                    // returns (short) 3
     *
     * Matrix<Short> withNull = Matrix.wrap(Short.class, new Short[][] {{1, null}});
     * ShortMatrix.unbox(withNull).get(0, 1);     // returns 0 (null becomes 0)
     * ShortMatrix.unbox((Matrix<Short>) null);   // throws IllegalArgumentException
     * }</pre>
     *
     * @param x the boxed matrix to convert
     * @return a matrix with the same shape as {@code x} and independent rows,
     *         or {@link #empty()} for a {@code 0 x 0} input
     * @throws IllegalArgumentException if {@code x} is {@code null}
     * @throws ClassCastException if an unchecked conversion left a non-null cell of a type other than {@code Short}
     * @see #boxed()
     */
    public static ShortMatrix unbox(final Matrix<Short> x) throws IllegalArgumentException, ClassCastException {
        N.checkArgNotNull(x, cs.x);

        if (x.isEmpty()) {
            return newBlankResult(x.rowCount, x.columnCount);
        }

        // An unchecked cast can hide incompatible cells. Mapping checks each value as it
        // goes, allocates rows on demand and stops large parallel batches on failure.
        if (x.elementType != Short.class) {
            return x.mapToShort(value -> value == null ? SHORT_0 : value);
        }

        final int rowCount = x.rowCount;
        final int columnCount = x.columnCount;
        final Short[][] rows = x.a;
        final short[][] result;

        if (Matrices.shouldRunInParallel(x, x.elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
            result = newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Short.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final Short[] sourceRow = rows[i];
                    final short[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        final Short value = sourceRow[j];
                        resultRow[j] = value == null ? SHORT_0 : value;
                    }
                }
            });
        } else if (columnCount == 1) {
            result = new short[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                final Short value = rows[i][0];
                result[i] = new short[] { value == null ? SHORT_0 : value };
            }
        } else {
            result = new short[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                final Short[] sourceRow = rows[i];
                final short[] resultRow = new short[columnCount];

                for (int j = 0; j < columnCount; j++) {
                    final Short value = sourceRow[j];
                    resultRow[j] = value == null ? SHORT_0 : value;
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * matrix.get(0, 1);   // returns (short) 2
     * matrix.get(1, 0);   // returns (short) 3
     * matrix.get(2, 0);   // throws ArrayIndexOutOfBoundsException (row out of bounds)
     * matrix.get(0, 5);   // throws ArrayIndexOutOfBoundsException (column out of bounds)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return the element at {@code (rowIndex, columnIndex)}
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #get(Point)
     */
    public short get(final int rowIndex, final int columnIndex) throws ArrayIndexOutOfBoundsException {
        return a[rowIndex][columnIndex];
    }

    /**
     * Returns the element at the specified point.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * matrix.get(Point.of(0, 1));   // returns (short) 2
     * matrix.get(Point.of(1, 1));   // returns (short) 4
     * matrix.get(Point.of(5, 0));   // throws ArrayIndexOutOfBoundsException (out of bounds)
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
    public short get(final Point point) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        return a[point.rowIndex()][point.columnIndex()];
    }

    /**
     * Sets the element at {@code (rowIndex, columnIndex)} to {@code value}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * matrix.set(0, 1, (short) 9);
     * matrix.get(0, 1);                   // returns (short) 9 (cell updated)
     * matrix.set(1, 0, (short) -5);
     * matrix.get(1, 0);                   // returns (short) -5
     * matrix.set(2, 0, (short) 1);        // throws ArrayIndexOutOfBoundsException (row out of bounds)
     * matrix.set(0, 5, (short) 1);        // throws ArrayIndexOutOfBoundsException (column out of bounds)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @param value the value to store
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #set(Point, short)
     */
    public void set(final int rowIndex, final int columnIndex, final short value) throws ArrayIndexOutOfBoundsException {
        a[rowIndex][columnIndex] = value;
    }

    /**
     * Sets the element at the specified point to {@code value}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * matrix.set(Point.of(0, 1), (short) 9);
     * matrix.get(Point.of(0, 1));               // returns (short) 9 (cell updated)
     * matrix.set(Point.of(1, 1), (short) 7);
     * matrix.get(1, 1);                         // returns (short) 7
     * matrix.set(Point.of(5, 0), (short) 1);    // throws ArrayIndexOutOfBoundsException (out of bounds)
     * matrix.set((Point) null, (short) 1);      // throws IllegalArgumentException (null point)
     * }</pre>
     *
     * @param point the zero-based row and column indexes
     * @param value the value to store
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)}
     *         or {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #set(int, int, short)
     */
    public void set(final Point point, final short value) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        a[point.rowIndex()][point.columnIndex()] = value;
    }

    /**
     * Returns the element directly above the specified cell, if present.
     * The specified cell must be within the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * matrix.valueAbove(1, 0).getAsShort();          // returns (short) 1
     * matrix.valueAbove(1, 1).getAsShort();          // returns (short) 2
     *
     * matrix.valueAbove(0, 0).isPresent();    // returns false (top row, no cell above)
     * matrix.valueAbove(2, 0);                // throws IndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return an {@link OptionalShort} containing the value at {@code (rowIndex - 1, columnIndex)},
     *         or an empty result if the specified cell is on the top edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public OptionalShort valueAbove(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == 0 ? OptionalShort.empty() : OptionalShort.of(a[rowIndex - 1][columnIndex]);
    }

    /**
     * Returns the element directly below the specified cell, if present.
     * The specified cell must be within the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * matrix.valueBelow(0, 0).getAsShort();          // returns (short) 3
     * matrix.valueBelow(0, 1).getAsShort();          // returns (short) 4
     *
     * matrix.valueBelow(1, 0).isPresent();    // returns false (bottom row, no cell below)
     * matrix.valueBelow(2, 0);                // throws IndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return an {@link OptionalShort} containing the value at {@code (rowIndex + 1, columnIndex)},
     *         or an empty result if the specified cell is on the bottom edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public OptionalShort valueBelow(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == rowCount - 1 ? OptionalShort.empty() : OptionalShort.of(a[rowIndex + 1][columnIndex]);
    }

    /**
     * Returns the element directly to the left of the specified cell, if present.
     * The specified cell must be within the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * matrix.valueLeft(0, 1).getAsShort();           // returns (short) 1
     * matrix.valueLeft(1, 1).getAsShort();           // returns (short) 3
     *
     * matrix.valueLeft(0, 0).isPresent();     // returns false (leftmost column, no cell to the left)
     * matrix.valueLeft(0, 2);                 // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return an {@link OptionalShort} containing the value at {@code (rowIndex, columnIndex - 1)},
     *         or an empty result if the specified cell is on the left edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public OptionalShort valueLeft(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == 0 ? OptionalShort.empty() : OptionalShort.of(a[rowIndex][columnIndex - 1]);
    }

    /**
     * Returns the element directly to the right of the specified cell, if present.
     * The specified cell must be within the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * matrix.valueRight(0, 0).getAsShort();          // returns (short) 2
     * matrix.valueRight(1, 0).getAsShort();          // returns (short) 4
     *
     * matrix.valueRight(0, 1).isPresent();    // returns false (rightmost column, no cell to the right)
     * matrix.valueRight(0, 2);                // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return an {@link OptionalShort} containing the value at {@code (rowIndex, columnIndex + 1)},
     *         or an empty result if the specified cell is on the right edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public OptionalShort valueRight(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == columnCount - 1 ? OptionalShort.empty() : OptionalShort.of(a[rowIndex][columnIndex + 1]);
    }

    /**
     * Returns the live array backing the specified row.
     * Changes to the array are visible through the matrix and vice versa. After
     * {@link #flipVerticallyInPlace()}, the array backs the row at the reflected index.
     * Use {@link #rowCopy(int)} for an independent array.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.rowView(0);                      // returns [1, 2, 3]
     * matrix.rowView(1);                      // returns [4, 5, 6]
     *
     * short[] firstRow = matrix.rowView(0);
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
    public short[] rowView(final int rowIndex) throws IndexOutOfBoundsException {
        checkRowIndex(rowIndex);

        return a[rowIndex];
    }

    /**
     * Returns a copy of the specified row in left-to-right order.
     * Replacing an entry in the returned array leaves the matrix unchanged.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.rowCopy(0);                      // returns [1, 2, 3]
     * matrix.rowCopy(1);                      // returns [4, 5, 6]
     *
     * short[] firstRow = matrix.rowCopy(0);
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
    public short[] rowCopy(final int rowIndex) throws IndexOutOfBoundsException {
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.columnCopy(0);                   // returns [1, 4]
     * matrix.columnCopy(2);                   // returns [3, 6]
     *
     * short[] firstColumn = matrix.columnCopy(0);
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
    public short[] columnCopy(final int columnIndex) throws IndexOutOfBoundsException {
        checkColumnIndex(columnIndex);

        final short[] result = new short[rowCount];

        for (int i = 0; i < rowCount; i++) {
            result[i] = a[i][columnIndex];
        }

        return result;
    }

    /**
     * Copies the values of {@code row} into the specified row.
     * The existing backing array stays in place, so a previously obtained {@link #rowView(int)}
     * reflects the new values.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.setRow(0, new short[] {7, 8, 9});
     * matrix.rowCopy(0);                      // returns [7, 8, 9]
     *
     * matrix.setRow(1, new short[] {0, 0, 0});
     * matrix.get(1, 1);                       // returns 0
     *
     * matrix.setRow(0, new short[] {1, 2});     // throws IllegalArgumentException (length != columnCount)
     * matrix.setRow(5, new short[] {1, 2, 3});  // throws IndexOutOfBoundsException (rowIndex out of bounds)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param row the values to copy, in an array of length {@code columnCount}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @throws IllegalArgumentException if {@code row} is {@code null} or {@code row.length != columnCount}
     * @see #rowCopy(int)
     */
    public void setRow(final int rowIndex, final short[] row) throws IndexOutOfBoundsException, IllegalArgumentException {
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.setColumn(0, new short[] {7, 8});
     * matrix.columnCopy(0);                   // returns [7, 8]
     *
     * matrix.setColumn(2, new short[] {0, 0});
     * matrix.get(1, 2);                       // returns 0
     *
     * matrix.setColumn(0, new short[] {1, 2, 3}); // throws IllegalArgumentException (length != rowCount)
     * matrix.setColumn(5, new short[] {1, 2});    // throws IndexOutOfBoundsException (columnIndex out of bounds)
     * }</pre>
     *
     * @param columnIndex the column index (0-based)
     * @param column the values to copy, in an array of length {@code rowCount}
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @throws IllegalArgumentException if {@code column} is {@code null} or {@code column.length != rowCount}
     * @see #columnCopy(int)
     */
    public void setColumn(final int columnIndex, final short[] column) throws IndexOutOfBoundsException, IllegalArgumentException {
        checkColumnIndex(columnIndex);
        N.checkArgNotNull(column, cs.column);
        N.checkArgument(column.length == rowCount, MSG_COLUMN_LENGTH_MISMATCH, rowCount, column.length);

        if (rowCount == columnCount) {
            // Aliasing is only possible on square matrices (column.length == rowCount == columnCount).
            // Because rows are identity-distinct, if column == a[r], only iteration i == r mutates column,
            // overwriting only column[columnIndex]; saving and restoring a[columnIndex][columnIndex] handles aliasing in O(1).
            final short saved = column[columnIndex];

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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.updateRow(0, x -> (short) (x * 2));
     * matrix.rowCopy(0);                      // returns [2, 4, 6]
     *
     * matrix.updateRow(1, x -> (short) 0);
     * matrix.rowCopy(1);                      // returns [0, 0, 0]
     *
     * matrix.updateRow(5, x -> x);           // throws IndexOutOfBoundsException (rowIndex out of bounds)
     * matrix.updateRow(0, (Throwables.ShortUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (operator is null)
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param rowIndex the row index (0-based)
     * @param operator the function that maps each current value to its replacement
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the row
     */
    public <E extends Exception> void updateRow(final int rowIndex, final Throwables.ShortUnaryOperator<E> operator)
            throws IndexOutOfBoundsException, IllegalArgumentException, E {
        checkRowIndex(rowIndex);
        N.checkArgNotNull(operator, cs.operator);

        final short[] row = a[rowIndex];

        for (int i = 0; i < columnCount; i++) {
            row[i] = operator.applyAsShort(row[i]);
        }
    }

    /**
     * Updates the specified column in place by applying {@code operator} to each element.
     * The operator runs sequentially from top to bottom. If an update fails, earlier
     * updates remain in effect.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}, {5, 6}});
     * matrix.updateColumn(0, x -> (short) (x + 10));
     * matrix.columnCopy(0);                   // returns [11, 13, 15]
     *
     * matrix.updateColumn(1, x -> (short) -x);
     * matrix.columnCopy(1);                   // returns [-2, -4, -6]
     *
     * matrix.updateColumn(5, x -> x);        // throws IndexOutOfBoundsException (columnIndex out of bounds)
     * matrix.updateColumn(0, (Throwables.ShortUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (operator is null)
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param columnIndex the column index (0-based)
     * @param operator the function that maps each current value to its replacement
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the column
     */
    public <E extends Exception> void updateColumn(final int columnIndex, final Throwables.ShortUnaryOperator<E> operator)
            throws IndexOutOfBoundsException, IllegalArgumentException, E {
        checkColumnIndex(columnIndex);
        N.checkArgNotNull(operator, cs.operator);

        for (int i = 0; i < rowCount; i++) {
            final short[] row = a[i];
            row[columnIndex] = operator.applyAsShort(row[columnIndex]);
        }
    }

    /**
     * Returns a copy of the main diagonal in top-to-bottom order.
     * The diagonal starts at the upper-left corner and follows {@code (i, i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.mainDiagonalCopy();              // returns [1, 5, 9]
     *
     * ShortMatrix small = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * small.mainDiagonalCopy();               // returns [1, 4]
     *
     * ShortMatrix.empty().mainDiagonalCopy();   // returns []
     * ShortMatrix rectangular = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.mainDiagonalCopy();         // returns [1, 5]
     * }</pre>
     *
     * @return a new array of length {@code min(rowCount, columnCount)}, empty if either dimension is zero
     * @see #mainDiagonalStream()
     * @see #mainDiagonalPoints()
     */
    @Override
    public short[] mainDiagonalCopy() {
        final int diagonalLength = diagonalLength();
        final short[] result = new short[diagonalLength];

        for (int i = 0; i < diagonalLength; i++) {
            result[i] = a[i][i]; // NOSONAR
        }

        return result;
    }

    /**
     * Copies {@code mainDiagonal} onto the main diagonal from top to bottom.
     * Entry {@code i} supplies the value at {@code (i, i)}.
     * If the input is a {@link #rowView(int)} of this matrix, the operation uses the
     * original values of that row.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * matrix.setMainDiagonal(new short[] {9, 8});
     * matrix.mainDiagonalCopy();              // returns [9, 8]
     * matrix.get(1, 1);                       // returns 8 (diagonal element updated)
     *
     * matrix.setMainDiagonal(new short[] {1}); // throws IllegalArgumentException (length != min(rowCount, columnCount))
     * ShortMatrix rectangular = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.setMainDiagonal(new short[] {7, 8}); // valid; updates two diagonal cells
     * }</pre>
     *
     * @param mainDiagonal the values to copy, in an array of length {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
     * @see #mainDiagonalCopy()
     */
    @Override
    public void setMainDiagonal(final short[] mainDiagonal) throws IllegalArgumentException {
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * matrix.updateMainDiagonal(x -> (short) (x * x));
     * matrix.mainDiagonalCopy();              // returns [1, 16]
     * matrix.get(0, 1);                       // returns 2 (off-diagonal unchanged)
     *
     * matrix.updateMainDiagonal((Throwables.ShortUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (operator is null)
     * ShortMatrix rectangular = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.updateMainDiagonal(x -> (short) -x); // updates two diagonal cells
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param operator the function that maps each current value to its replacement
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the main diagonal
     * @see #mainDiagonalCopy()
     */
    public <E extends Exception> void updateMainDiagonal(final Throwables.ShortUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        for (int i = 0, len = diagonalLength(); i < len; i++) {
            final short[] row = a[i];
            row[i] = operator.applyAsShort(row[i]);
        }
    }

    /**
     * Returns a copy of the anti-diagonal in top-to-bottom order.
     * The diagonal starts at the upper-right corner and follows {@code (i, columnCount - 1 - i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.antiDiagonalCopy();              // returns [3, 5, 7]
     *
     * ShortMatrix small = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * small.antiDiagonalCopy();               // returns [2, 3]
     *
     * ShortMatrix.empty().antiDiagonalCopy();   // returns []
     * ShortMatrix rectangular = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.antiDiagonalCopy();         // returns [3, 5]
     * }</pre>
     *
     * @return a new array of length {@code min(rowCount, columnCount)}, empty if either dimension is zero
     * @see #antiDiagonalStream()
     * @see #antiDiagonalPoints()
     */
    @Override
    public short[] antiDiagonalCopy() {
        final int diagonalLength = diagonalLength();
        final short[] result = new short[diagonalLength];

        for (int i = 0; i < diagonalLength; i++) {
            result[i] = a[i][columnCount - i - 1];
        }

        return result;
    }

    /**
     * Sets the anti-diagonal using values supplied in top-to-bottom order.
     * Entry {@code i} supplies the value at {@code (i, columnCount - 1 - i)}.
     * If the input is a {@link #rowView(int)} of this matrix, the operation uses the
     * original values of that row.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * matrix.setAntiDiagonal(new short[] {9, 8});
     * matrix.antiDiagonalCopy();              // returns [9, 8]
     * matrix.get(0, 1);                       // returns 9 (anti-diagonal cell)
     *
     * matrix.setAntiDiagonal(new short[] {1}); // throws IllegalArgumentException (length != min(rowCount, columnCount))
     * ShortMatrix rectangular = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.setAntiDiagonal(new short[] {7, 8}); // valid; updates (0,2) and (1,1)
     * }</pre>
     *
     * @param antiDiagonal the values to copy, in an array of length {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
     * @see #antiDiagonalCopy()
     */
    @Override
    public void setAntiDiagonal(final short[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);
        final int diagonalLength = diagonalLength();
        N.checkArgument(antiDiagonal.length == diagonalLength, MSG_DIAGONAL_LENGTH_MISMATCH, diagonalLength, antiDiagonal.length);

        if (columnCount == diagonalLength) {
            // Aliasing is only possible when antiDiagonal.length == columnCount. If antiDiagonal == a[r],
            // writing row r only mutates antiDiagonal[diagonalLength - 1 - r], so reading each symmetric
            // pair (i, j) before writing (a[i][j], a[j][i]) avoids clobbering in O(1) space.
            final int half = diagonalLength >>> 1;

            for (int i = 0; i < half; i++) {
                final int j = diagonalLength - 1 - i;
                final short vi = antiDiagonal[i];
                final short vj = antiDiagonal[j];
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * matrix.updateAntiDiagonal(x -> (short) -x);
     * matrix.antiDiagonalCopy();              // returns [-2, -3]
     * matrix.get(0, 0);                       // returns 1 (off anti-diagonal unchanged)
     *
     * matrix.updateAntiDiagonal((Throwables.ShortUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (operator is null)
     * ShortMatrix rectangular = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.updateAntiDiagonal(x -> (short) -x); // updates two anti-diagonal cells
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param operator the function that maps each current value to its replacement
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the anti-diagonal
     * @see #antiDiagonalCopy()
     */
    public <E extends Exception> void updateAntiDiagonal(final Throwables.ShortUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        for (int i = 0, len = diagonalLength(); i < len; i++) {
            final short[] row = a[i];
            final int col = columnCount - i - 1;
            row[col] = operator.applyAsShort(row[col]);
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * matrix.updateAll(x -> (short) (x * 2));
     * matrix.get(0, 0);                       // returns 2
     * matrix.get(1, 1);                       // returns 8
     *
     * matrix.updateAll(x -> (short) 0);
     * matrix.get(0, 1);                       // returns 0
     *
     * ShortMatrix.empty().updateAll(x -> x);                                      // no-op on empty matrix (no elements)
     * matrix.updateAll((Throwables.ShortUnaryOperator<RuntimeException>) null);   // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param operator the function that supplies the replacement for each cell
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while computing a replacement
     * @see #map(Throwables.ShortUnaryOperator)
     */
    public <E extends Exception> void updateAll(final Throwables.ShortUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Short.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final short[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = operator.applyAsShort(row[j]);
                    }
                }
            });
        } else {
            for (final short[] row : a) {
                for (int j = 0; j < columnCount; j++) {
                    row[j] = operator.applyAsShort(row[j]);
                }
            }
        }
    }

    /**
     * Updates every cell in place by applying {@code mapper} to the zero-based row and column indexes.
     * The returned {@code Short} is unboxed before it is stored.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code mapper} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If an update fails, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.
     * Completed updates remain in effect.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{0, 0, 0}, {0, 0, 0}});
     * matrix.updateAll((i, j) -> (short) (i + j));
     * matrix.get(0, 2);                       // returns 2
     * matrix.get(1, 2);                       // returns 3
     *
     * matrix.updateAll((i, j) -> (short) (i * 10 + j));
     * matrix.get(1, 1);                       // returns 11
     *
     * ShortMatrix.empty().updateAll((i, j) -> (short) i);                             // no-op on empty matrix
     * matrix.updateAll((Throwables.IntBiFunction<Short, RuntimeException>) null);     // throws IllegalArgumentException
     * matrix.updateAll((i, j) -> (Short) null);                                      // throws NullPointerException (null auto-unboxing)
     * }</pre>
     *
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function that supplies the replacement for each cell
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while computing a replacement
     * @throws NullPointerException if {@code mapper} returns {@code null}
     */
    public <E extends Exception> void updateAll(final Throwables.IntBiFunction<? extends Short, E> mapper)
            throws IllegalArgumentException, E, NullPointerException {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Short.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final short[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = mapper.apply(i, j);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final short[] row = a[i];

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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{-1, 2, -3}, {4, -5, 6}});
     * matrix.replaceIf(x -> x < 0, (short) 0);
     * matrix.get(0, 0);                       // returns 0 (-1 replaced)
     * matrix.get(1, 0);                       // returns 4 (unchanged)
     *
     * matrix.replaceIf(x -> x == 0, (short) 99);
     * matrix.get(0, 2);                       // returns 99 (was 0)
     *
     * ShortMatrix.empty().replaceIf(x -> true, (short) 1);                             // no-op on empty matrix
     * matrix.replaceIf((Throwables.ShortPredicate<RuntimeException>) null, (short) 0); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception the predicate may throw
     * @param predicate the test that selects cells to replace
     * @param newValue the replacement value
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a cell
     */
    public <E extends Exception> void replaceIf(final Throwables.ShortPredicate<E> predicate, final short newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Short.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final short[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        if (predicate.test(row[j])) {
                            row[j] = newValue;
                        }
                    }
                }
            });
        } else {
            for (final short[] row : a) {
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.replaceIf((i, j) -> i == j, (short) 0);
     * matrix.get(0, 0);                       // returns 0 (diagonal)
     * matrix.get(0, 1);                       // returns 2 (unchanged)
     *
     * matrix.replaceIf((i, j) -> i == 0 || j == 0, (short) -1);
     * matrix.get(0, 1);                       // returns -1 (first row)
     * matrix.get(2, 0);                       // returns -1 (first column)
     *
     * ShortMatrix.empty().replaceIf((i, j) -> true, (short) 1);                        // no-op on empty matrix
     * matrix.replaceIf((Throwables.IntBiPredicate<RuntimeException>) null, (short) 0); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception the predicate may throw
     * @param predicate the test that selects cells to replace
     * @param newValue the replacement value
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a cell
     */
    public <E extends Exception> void replaceIf(final Throwables.IntBiPredicate<E> predicate, final short newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Short.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final short[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        if (predicate.test(i, j)) {
                            row[j] = newValue;
                        }
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final short[] row = a[i];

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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * ShortMatrix squared = matrix.map(x -> (short) (x * x));
     * squared.get(1, 1);                      // returns 16
     * matrix.get(1, 1);                       // returns 4 (original unchanged)
     *
     * ShortMatrix negated = matrix.map(x -> (short) -x);
     * negated.get(0, 0);                      // returns -1
     *
     * ShortMatrix.empty().map(x -> x).isEmpty();                          // returns true
     * matrix.map((Throwables.ShortUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function to apply to each cell value
     * @return a matrix of the mapped values with the same shape as this matrix,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping a cell
     * @see #updateAll(Throwables.ShortUnaryOperator)
     */
    public <E extends Exception> ShortMatrix map(final Throwables.ShortUnaryOperator<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final short[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final short[][] result = new short[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Short.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final short[] row = rows[i];
                    final short first = mapper.applyAsShort(row[fromCol]);
                    final short[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, short[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsShort(row[j]);
                    }
                }
            });
            return wrapResult(result, cols);
        }

        // A callback may fail at the first cell. Allocate the table and each row only after its first value succeeds.
        short[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final short[] row = rows[i];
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

        return wrapResult(result, cols);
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * Matrix<String> stringMatrix = matrix.mapToObj(x -> String.valueOf(x), String.class);
     * stringMatrix.get(0, 1);                 // returns "2"
     * stringMatrix.get(1, 0);                 // returns "3"
     *
     * Matrix<String> labeled = matrix.mapToObj(x -> "v" + x, String.class);
     * labeled.get(0, 0);                      // returns "v1"
     *
     * ShortMatrix.empty().mapToObj(x -> "" + x, String.class).isEmpty();                        // returns true
     * matrix.mapToObj((Throwables.ShortFunction<String, RuntimeException>) null, String.class); // throws IllegalArgumentException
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
    public <R, E extends Exception> Matrix<R> mapToObj(final Throwables.ShortFunction<? extends R, E> mapper, final Class<R> targetElementType)
            throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(mapper, cs.mapper);
        N.checkArgNotNull(targetElementType, cs.targetElementType);

        final Class<R> resultElementType = Matrices.normalizeElementType(targetElementType);

        if (isEmpty()) {
            return Matrix.newBlankResult(resultElementType, rowCount, columnCount);
        }

        final short[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final R[][] result = ResultRows.newTable(resultElementType, rowCount);
            Matrices.forEachCallbackBlock(rowCount, cols, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final short[] row = rows[i];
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
            final short[] row = rows[i];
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * matrix.fill((short) 5);
     * matrix.get(0, 0);                       // returns 5
     * matrix.get(1, 1);                       // returns 5
     *
     * matrix.fill((short) 0);
     * matrix.get(0, 1);                       // returns 0
     *
     * matrix.fill(Short.MIN_VALUE);
     * matrix.get(0, 0);                      // returns -32768 (boundary value)
     * ShortMatrix.empty().fill((short) 7);   // no-op on empty matrix
     * }</pre>
     *
     * @param value the value to store
     */
    public void fill(final short value) {
        if (isEmpty()) {
            return;
        }

        for (final short[] row : a) {
            java.util.Arrays.fill(row, value);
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{0, 0, 0}, {0, 0, 0}});
     * matrix.copyFrom(new short[][] {{1, 2}, {3, 4}});
     * matrix.get(0, 0);                       // returns 1
     * matrix.get(0, 2);                       // returns 0 (source row is narrower, so this column is not overwritten)
     * // matrix is [[1, 2, 0], [3, 4, 0]]
     *
     * ShortMatrix big = ShortMatrix.wrap(new short[][] {{0, 0}, {0, 0}});
     * big.copyFrom(new short[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * big.get(1, 1);                          // returns 5 (only overlapping region copied)
     *
     * matrix.copyFrom((short[][]) null);         // throws IllegalArgumentException (source is null)
     * }</pre>
     *
     * @param source the array of rows to copy
     * @throws IllegalArgumentException if {@code source} is {@code null}
     * @see #copyFrom(int, int, short[][])
     */
    public void copyFrom(final short[][] source) throws IllegalArgumentException {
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{0, 0, 0}, {0, 0, 0}, {0, 0, 0}});
     * matrix.copyFrom(1, 1, new short[][] {{1, 2}, {3, 4}});
     * matrix.get(1, 1);                       // returns 1
     * matrix.get(2, 2);                       // returns 4
     * matrix.get(0, 0);                       // returns 0 (outside the copied region)
     * // matrix is [[0, 0, 0], [0, 1, 2], [0, 3, 4]]
     *
     * matrix.copyFrom(0, 0, (short[][]) null);               // throws IllegalArgumentException (source is null)
     * matrix.copyFrom(-1, 0, new short[][] {{1}});           // throws IndexOutOfBoundsException (destRowIndex < 0)
     * matrix.copyFrom(0, 5, new short[][] {{1}});            // throws IndexOutOfBoundsException (destColumnIndex > columnCount)
     * }</pre>
     *
     * @param destRowIndex the starting row index in {@code [0, rowCount]}
     * @param destColumnIndex the starting column index in {@code [0, columnCount]}
     * @param source the array of rows to copy
     * @throws IndexOutOfBoundsException if {@code destRowIndex} is outside {@code [0, rowCount]}
     *         or {@code destColumnIndex} is outside {@code [0, columnCount]}
     * @throws IllegalArgumentException if {@code source} is {@code null}
     * @see #copyFrom(short[][])
     */
    public void copyFrom(final int destRowIndex, final int destColumnIndex, final short[][] source) throws IndexOutOfBoundsException, IllegalArgumentException {
        copyRowsFrom(destRowIndex, destColumnIndex, source);
    }

    @Override
    void copyRowsForward(final short[][] source, final int destRowIndex, final int destColumnIndex, final int rows, final int columns) {
        for (int i = 0; i < rows; i++) {
            final short[] row = source[i];
            if (row == null || row.length == 0) {
                continue;
            }

            final short[] destination = a[destRowIndex + i];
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
     * ShortMatrix original = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * ShortMatrix copy = original.copy();
     * copy.get(0, 0);                         // returns 1
     * copy.equals(original);                  // returns true
     *
     * copy.set(0, 0, (short) 99);
     * original.get(0, 0);                     // returns 1 (original unchanged)
     * copy.get(0, 0);                         // returns 99 (copy modified)
     *
     * ShortMatrix.empty().copy().isEmpty();    // returns true
     * }</pre>
     *
     * @return a matrix with the same shape and values as this matrix
     * @see #copyRows(int, int)
     * @see #copyColumns(int, int)
     * @see #copyRegion(int, int, int, int)
     */
    @Override
    public ShortMatrix copy() {
        return copyRows(0, rowCount);
    }

    /**
     * Returns a copy of the rows in {@code [fromRowIndex, toRowIndex)}.
     * The result has independent rows and retains the column count even when the range is empty.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}, {5, 6}});
     * ShortMatrix subset = matrix.copyRows(1, 3);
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
    public ShortMatrix copyRows(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        final int newRowCount = toRowIndex - fromRowIndex;

        if (newRowCount == 0 && columnCount == 0) {
            return EMPTY_SHORT_MATRIX;
        }

        final short[][] c = new short[newRowCount][];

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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * ShortMatrix submatrix = matrix.copyRegion(0, 2, 1, 3);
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
    public ShortMatrix copyRegion(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex)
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

        final short[][] c = new short[newRowCount][];

        if (newColumnCount == 1) {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                c[i - fromRowIndex] = new short[] { a[i][fromColumnIndex] };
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     *
     * // Grow: both dimensions larger — new cells filled with 0
     * ShortMatrix grown = matrix.resize(4, 4);
     * grown.get(3, 3);                        // returns 0 (new cell)
     * grown.get(0, 0);                        // returns 1 (preserved)
     *
     * // Truncate: both dimensions smaller — bottom rows and right columns discarded
     * ShortMatrix truncated = matrix.resize(2, 2);
     * truncated.columnCount();                // returns 2
     * truncated.get(1, 1);                    // returns 5
     *
     * // Mixed: grow rows, truncate columns
     * ShortMatrix mixed = matrix.resize(4, 2);
     * mixed.get(3, 0);                        // returns 0 (new row)
     * matrix.resize(-1, 2);                   // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the non-negative number of rows in the result
     * @param newColumnCount the non-negative number of columns in the result
     * @return a matrix of shape {@code newRowCount x newColumnCount} with independent rows
     * @throws IllegalArgumentException if either dimension is negative
     * @see #resize(int, int, short)
     * @see #pad(int, int, int, int)
     * @see #reshape(int, int)
     */
    @Override
    public ShortMatrix resize(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        return resize(newRowCount, newColumnCount, SHORT_0);
    }

    /**
     * Returns a matrix of the requested shape, keeping overlapping cells at their original coordinates.
     * Rows and columns can grow or shrink independently. Excess rows are removed from the bottom
     * and excess columns from the right. New cells are filled with {@code defaultValue}.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p>Use {@link #pad(int, int, int, int, short)} to add a border without discarding any cells.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     *
     * // Grow: fill new cells with 9
     * ShortMatrix grown = matrix.resize(4, 4, (short) 9);
     * grown.get(3, 3);                        // returns 9 (new cell uses defaultValue)
     * grown.get(0, 0);                        // returns 1 (preserved)
     *
     * // Truncate: defaultValue is ignored when shrinking
     * ShortMatrix truncated = matrix.resize(2, 2, (short) 9);
     * truncated.get(1, 1);                    // returns 5 (no new cells, default unused)
     *
     * matrix.resize(0, 0, (short) 9).isEmpty();  // returns true
     * matrix.resize(2, -1, (short) 9);           // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the non-negative number of rows in the result
     * @param newColumnCount the non-negative number of columns in the result
     * @param defaultValue the value for new cells
     * @return a matrix of shape {@code newRowCount x newColumnCount} with independent rows
     * @throws IllegalArgumentException if either dimension is negative
     * @see #resize(int, int)
     * @see #pad(int, int, int, int, short)
     */
    public ShortMatrix resize(final int newRowCount, final int newColumnCount, final short defaultValue) throws IllegalArgumentException {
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     *
     * // Uniform 1-cell border of 0
     * ShortMatrix bordered = matrix.pad(1, 1, 1, 1);
     * bordered.rowCount();                    // returns 4
     * bordered.get(0, 0);                     // returns 0 (border cell)
     * bordered.get(1, 1);                     // returns 1 (original top-left)
     *
     * // Asymmetric: 2 columns on the left only, no row padding
     * ShortMatrix shifted = matrix.pad(0, 0, 2, 0);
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
     * @see #pad(int, int, int, int, short)
     * @see #resize(int, int)
     */
    @Override
    public ShortMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight) throws IllegalArgumentException {
        return pad(padTop, padBottom, padLeft, padRight, SHORT_0);
    }

    /**
     * Returns a copy of this matrix with padding on the four edges.
     * The original cell at {@code (i, j)} appears at {@code (padTop + i, padLeft + j)}.
     * All original cells are preserved. New cells are filled with {@code defaultValue}.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p>Use {@link #resize(int, int, short)} to specify the dimensions of the result directly.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     *
     * // Uniform 1-cell border filled with 9
     * ShortMatrix bordered = matrix.pad(1, 1, 1, 1, (short) 9);
     * bordered.get(0, 0);                     // returns 9 (border cell)
     * bordered.get(1, 1);                     // returns 1 (original top-left)
     * bordered.get(2, 2);                     // returns 4 (original bottom-right)
     *
     * // Asymmetric: 2 columns on the left only, no row padding
     * ShortMatrix shifted = matrix.pad(0, 0, 2, 0, (short) 7);
     * shifted.get(0, 0);                      // returns 7 (left padding)
     * shifted.get(0, 2);                      // returns 1 (original shifted right)
     *
     * matrix.pad(-1, 0, 0, 0, (short) 9); // throws IllegalArgumentException (negative padding)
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
     * @see #resize(int, int, short)
     */
    public ShortMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight, final short defaultValue)
            throws IllegalArgumentException {
        checkPadding(padTop, padBottom, padLeft, padRight);

        if (padTop == 0 && padBottom == 0 && padLeft == 0 && padRight == 0) {
            return copy();
        }

        return copyWithPadding(padTop + rowCount + padBottom, padLeft + columnCount + padRight, padTop, padLeft, defaultValue);
    }

    /** Copies the retained rectangle and fills only the cells outside it. Both resize and pad validate the dimensions first. */
    private ShortMatrix copyWithPadding(final int newRowCount, final int newColumnCount, final int padTop, final int padLeft, final short defaultValue) {
        if (newRowCount == 0 || newColumnCount == 0) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        final boolean fill = defaultValue != SHORT_0;
        final short[][] result = new short[newRowCount][];
        final int retainedRows = columnCount == 0 ? 0 : Math.min(rowCount, newRowCount - padTop);
        final int retainedColumns = Math.min(columnCount, newColumnCount - padLeft);
        final int rightStart = padLeft + retainedColumns;
        final boolean fillLeft = fill && padLeft > 0;
        final boolean fillRight = fill && rightStart < newColumnCount;

        for (int i = 0; i < retainedRows; i++) {
            final short[] row = new short[newColumnCount];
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
            final short[] row = new short[newColumnCount];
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.flipHorizontallyInPlace();
     * matrix.rowCopy(0);                      // returns [3, 2, 1]
     * matrix.get(1, 0);                       // returns 6
     *
     * ShortMatrix single = ShortMatrix.wrap(new short[][] {{1}});
     * single.flipHorizontallyInPlace();
     * single.get(0, 0);                              // returns 1 (single column unchanged)
     * ShortMatrix.empty().flipHorizontallyInPlace(); // no-op on empty matrix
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

        for (final short[] row : a) {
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * ShortMatrix flipped = matrix.flipHorizontally();
     * flipped.rowCopy(0);                     // returns [3, 2, 1]
     * matrix.get(0, 0);                       // returns 1 (original unchanged)
     *
     * ShortMatrix single = ShortMatrix.wrap(new short[][] {{5}});
     * single.flipHorizontally().get(0, 0);              // returns 5 (single column unchanged)
     * ShortMatrix.empty().flipHorizontally().isEmpty(); // returns true
     * }</pre>
     *
     * @return a matrix of shape {@code rowCount x columnCount} with independent rows
     * @see #flipHorizontallyInPlace()
     * @see #flipVertically()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public ShortMatrix flipHorizontally() {
        return reverseColumns(false);
    }

    /**
     * Returns a copy of this matrix with the rows in reverse order.
     * The element at {@code (i, j)} appears at {@code (rowCount - 1 - i, j)} in the result.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * ShortMatrix flipped = matrix.flipVertically();
     * flipped.rowCopy(0);                     // returns [4, 5, 6]
     * matrix.rowCopy(0);                      // returns [1, 2, 3] (original unchanged)
     *
     * ShortMatrix single = ShortMatrix.wrap(new short[][] {{1, 2}});
     * single.flipVertically().rowCopy(0);             // returns [1, 2] (single row unchanged)
     * ShortMatrix.empty().flipVertically().isEmpty(); // returns true
     * }</pre>
     *
     * @return a matrix of shape {@code rowCount x columnCount} with independent rows
     * @see #flipVerticallyInPlace()
     * @see #flipHorizontally()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public ShortMatrix flipVertically() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_SHORT_MATRIX;
        }

        final short[][] c = new short[rowCount][];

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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * ShortMatrix rotated = matrix.rotate90();
     * rotated.rowCopy(0);                     // returns [7, 4, 1]
     * rotated.get(2, 2);                      // returns 3
     *
     * ShortMatrix wide = ShortMatrix.wrap(new short[][] {{1, 2, 3}});  // 1x3
     * ShortMatrix tall = wide.rotate90();
     * tall.rowCount();                          // returns 3 (dimensions swapped to 3x1)
     * tall.get(0, 0);                           // returns 1
     * ShortMatrix.empty().rotate90().isEmpty(); // returns true
     * }</pre>
     *
     * @return a matrix of shape {@code columnCount x rowCount} with independent rows
     * @see #rotate180()
     * @see #rotate270()
     * @see #transpose()
     */
    @Override
    public ShortMatrix rotate90() {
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * ShortMatrix rotated = matrix.rotate180();
     * rotated.rowCopy(0);                     // returns [9, 8, 7]
     * rotated.get(2, 2);                      // returns 1
     *
     * ShortMatrix rect = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * rect.rotate180().rowCopy(0);               // returns [4, 3] (same dimensions)
     * ShortMatrix.empty().rotate180().isEmpty(); // returns true
     * }</pre>
     *
     * @return a matrix of shape {@code rowCount x columnCount} with independent rows
     * @see #rotate90()
     * @see #rotate270()
     */
    @Override
    public ShortMatrix rotate180() {
        return reverseColumns(true);
    }

    /** A half turn reverses both axes, so only the source row differs from a horizontal flip. */
    private ShortMatrix reverseColumns(final boolean reverseRowOrder) {
        if (columnCount < 2) {
            return reverseRowOrder ? flipVertically() : copy();
        }

        final short[][] result = new short[rowCount][];
        final int lastColumn = columnCount - 1;

        for (int i = 0; i < rowCount; i++) {
            final short[] srcRow = a[reverseRowOrder ? rowCount - i - 1 : i];
            final short[] dstRow = new short[columnCount];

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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * ShortMatrix rotated = matrix.rotate270();
     * rotated.rowCopy(0);                     // returns [3, 6, 9]
     * rotated.get(2, 2);                      // returns 7
     *
     * ShortMatrix wide = ShortMatrix.wrap(new short[][] {{1, 2, 3}});  // 1x3
     * ShortMatrix tall = wide.rotate270();
     * tall.rowCount();                           // returns 3 (dimensions swapped to 3x1)
     * tall.get(0, 0);                            // returns 3
     * ShortMatrix.empty().rotate270().isEmpty(); // returns true
     * }</pre>
     *
     * @return a matrix of shape {@code columnCount x rowCount} with independent rows
     * @see #rotate90()
     * @see #rotate180()
     * @see #transpose()
     */
    @Override
    public ShortMatrix rotate270() {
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * ShortMatrix transposed = matrix.transpose();
     * transposed.rowCount();                  // returns 3 (2x3 becomes 3x2)
     * transposed.get(0, 1);                   // returns 4 (was at (1,0))
     * transposed.rowCopy(2);                  // returns [3, 6]
     *
     * matrix.transpose().transpose().equals(matrix); // returns true (involution)
     * ShortMatrix.empty().transpose().isEmpty();     // returns true
     * }</pre>
     *
     * @return a matrix of shape {@code columnCount x rowCount} with independent rows
     * @see #rotate90()
     * @see #rotate270()
     */
    @Override
    public ShortMatrix transpose() {
        return transposeCopy(TransposeOrder.PLAIN);
    }

    /**
     * Copies columns into rows. A clockwise turn reverses the source rows, and a
     * counterclockwise turn reverses the destination rows.
     */
    private ShortMatrix transposeCopy(final TransposeOrder order) {
        if (isEmpty()) {
            return newBlankResult(columnCount, rowCount);
        }

        final boolean reverseColumns = order == TransposeOrder.COUNTERCLOCKWISE;
        if (rowCount == 1) {
            // Initialize each one-cell row while allocating it, avoiding a second pass over the output.
            final short[] row = a[0];
            final short[][] vector = new short[columnCount][];
            for (int i = 0; i < columnCount; i++) {
                vector[i] = new short[] { row[reverseColumns ? columnCount - 1 - i : i] };
            }
            return wrapResult(vector, 1);
        }

        final short[][] result = newRows(columnCount, rowCount);
        final boolean reverseRows = order == TransposeOrder.CLOCKWISE;
        final boolean tiled = shouldTileTranspose(rowCount, columnCount);
        if (!tiled && rowCount <= columnCount) {
            // Read each source row once and keep the longer axis inside the loop.
            for (int j = 0; j < rowCount; j++) {
                final short[] srcRow = a[reverseRows ? rowCount - 1 - j : j];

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

        // Tile both dimensions whenever tiling is active so tall-wide matrices do not scatter
        // across columnCount destination rows at once and thrash L1D/TLB.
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
    private static void transposeTile(final short[][] src, final short[][] dst, final int row, final int rowEnd, final int col, final int colEnd,
            final boolean reverseRows, final boolean reverseColumns) {
        if (reverseRows) {
            final int lastRow = src.length - 1;

            for (int i = col; i < colEnd; i++) {
                final short[] dstRow = dst[i];

                for (int j = row; j < rowEnd; j++) {
                    dstRow[j] = src[lastRow - j][i];
                }
            }
        } else {
            final int lastColumn = dst.length - 1;

            for (int i = col; i < colEnd; i++) {
                final short[] dstRow = dst[reverseColumns ? lastColumn - i : i];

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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * ShortMatrix reshaped = matrix.reshapeAndPad(3, 2);
     * reshaped.rowCopy(0);                    // returns [1, 2] -> [[1, 2], [3, 4], [5, 6]]
     * reshaped.get(2, 1);                     // returns 6
     *
     * ShortMatrix extended = matrix.reshapeAndPad(2, 4);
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
    public ShortMatrix reshapeAndPad(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        checkReshapeAndPadShape(newRowCount, newColumnCount);

        if (newRowCount == rowCount && newColumnCount == columnCount) {
            return copy();
        }

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        if (newColumnCount == columnCount) {
            final short[][] c = new short[newRowCount][];

            for (int i = 0; i < rowCount; i++) {
                c[i] = a[i].clone();
            }

            for (int i = rowCount; i < newRowCount; i++) {
                c[i] = new short[columnCount];
            }

            return wrapResult(c, columnCount);
        }

        if (newColumnCount == 1) {
            // Build each single-cell row directly. The shape check guarantees that
            // every source cell fits and that the destination index fits in an int.
            final short[][] c = new short[newRowCount][];
            int dest = 0;

            for (final short[] row : a) {
                for (final short value : row) {
                    c[dest++] = new short[] { value };
                }
            }

            while (dest < newRowCount) {
                c[dest++] = new short[1];
            }

            return wrapResult(c, 1);
        }

        final short[][] c = new short[newRowCount][];
        final int dataRows = (int) Math.ceilDiv(elementCount, newColumnCount);

        if (columnCount == 1) {
            // A scalar load avoids one arraycopy per source cell.
            int src = 0;

            for (int i = 0; i < dataRows; i++) {
                final short[] dstRow = new short[newColumnCount];
                final int limit = Math.min(newColumnCount, rowCount - src);

                for (int j = 0; j < limit; j++) {
                    dstRow[j] = a[src++][0];
                }

                c[i] = dstRow;
            }
        } else if (rowCount == 1) {
            final short[] srcRow = a[0];

            for (int i = 0; i < dataRows; i++) {
                final int offset = i * newColumnCount;
                final short[] dstRow = new short[newColumnCount];
                System.arraycopy(srcRow, offset, dstRow, 0, Math.min(newColumnCount, columnCount - offset));
                c[i] = dstRow;
            }
        } else {
            // Copy contiguous runs and finish each destination row while it is still hot.
            int srcRow = 0;
            int srcColumn = 0;

            for (int i = 0; i < dataRows; i++) {
                final short[] dstRow = new short[newColumnCount];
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
            c[i] = new short[newColumnCount];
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}});
     * ShortMatrix repeated = matrix.repeatElements(2, 3);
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
    public ShortMatrix repeatElements(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
        checkRepeatShape(rowRepeats, columnRepeats);

        if (rowRepeats == 1 && columnRepeats == 1) {
            return copy();
        }

        final int newRowCount = rowCount * rowRepeats;
        final int newColumnCount = columnCount * columnRepeats;

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        // Allocate rows lazily and clone repeated rows to skip upfront zero-filling of destination storage.
        final short[][] c = new short[newRowCount][];

        for (int i = 0; i < rowCount; i++) {
            final short[] sourceRow = a[i];
            final int baseRow = i * rowRepeats;
            final short[] firstRepeatedRow;

            if (columnRepeats == 1) {
                firstRepeatedRow = sourceRow.clone();
            } else {
                firstRepeatedRow = new short[newColumnCount];
                int offset = 0;

                if (columnRepeats <= 8) {
                    // Inline short runs to avoid Arrays.fill call/range-check overhead per element.
                    for (int j = 0; j < columnCount; j++) {
                        final short value = sourceRow[j];

                        for (int r = 0; r < columnRepeats; r++) {
                            firstRepeatedRow[offset++] = value;
                        }
                    }
                } else {
                    for (int j = 0; j < columnCount; j++) {
                        final short value = sourceRow[j];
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * ShortMatrix repeated = matrix.repeatMatrix(2, 3);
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
    public ShortMatrix repeatMatrix(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
        checkRepeatShape(rowRepeats, columnRepeats);

        if (rowRepeats == 1 && columnRepeats == 1) {
            return copy();
        }

        final int newRowCount = rowCount * rowRepeats;
        final int newColumnCount = columnCount * columnRepeats;

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        // Outer-j keeps each tiled template row hot in L1 while cloning all vertical repeats,
        // and lazy row allocation via clone() avoids zero-filling every destination row upfront.
        final short[][] c = new short[newRowCount][];

        for (int j = 0; j < rowCount; j++) {
            final short[] templateRow;

            if (columnRepeats == 1) {
                templateRow = a[j].clone();
            } else {
                templateRow = new short[newColumnCount];
                tileRow(a[j], templateRow, columnCount, columnRepeats);
            }

            c[j] = templateRow;

            for (int i = 1; i < rowRepeats; i++) {
                c[i * rowCount + j] = templateRow.clone();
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * ShortList list = matrix.flatten();
     * list.size();                            // returns 4
     * list.get(0);                            // returns 1
     * list.get(3);                            // returns 4 (row-major order)
     *
     * ShortMatrix.empty().flatten().size();                 // returns 0
     * ShortMatrix.wrap(new short[][] {{7}}).flatten().get(0); // returns 7 (single element)
     * }</pre>
     *
     * @return a list of {@link #elementCount()} elements in row-major order
     * @throws IllegalStateException if {@code elementCount()} exceeds {@link Integer#MAX_VALUE}
     * @see #rowMajorStream()
     * @see #mutateViaFlatArray(Throwables.Consumer)
     */
    @Override
    public ShortList flatten() throws IllegalStateException {
        return isEmpty() ? new ShortList(0) : ShortList.of(copyRowMajor(a, 0, 0, flatArrayLength()));
    }

    /** Copies a non-empty row-major range ending at a row boundary. Only the first row can be partial. */
    private static short[] copyRowMajor(final short[][] rows, int row, final int column, final int length) {
        final int width = rows[row].length;
        if (column == 0 && length == width) {
            return rows[row].clone();
        }

        final short[] result = new short[length];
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{5, 3}, {4, 1}});
     * matrix.mutateViaFlatArray(arr -> java.util.Arrays.sort(arr));
     * matrix.rowCopy(0);                      // returns [1, 3]
     * matrix.rowCopy(1);                      // returns [4, 5] (sorted globally, placed back row-major)
     *
     * int[] captured = new int[1];
     * matrix.mutateViaFlatArray(arr -> captured[0] = arr.length);
     * int flattenedLength = captured[0];      // 4 (temporary array length)
     *
     * ShortMatrix.empty().mutateViaFlatArray(arr -> { });  // zero rows: action is not invoked
     * }</pre>
     *
     * @param <E> the type of exception the action may throw
     * @param action the action to perform on the temporary array
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws IllegalStateException if {@code elementCount()} exceeds {@link Integer#MAX_VALUE}
     * @throws E if {@code action} throws while processing the array
     * @see #flatten()
     * @see Arrays#mutateViaFlatArray(short[][], Throwables.Consumer)
     */
    @Override
    public <E extends Exception> void mutateViaFlatArray(final Throwables.Consumer<? super short[], E> action)
            throws IllegalArgumentException, IllegalStateException, E {
        N.checkArgNotNull(action, cs.action);

        if (rowCount == 0) {
            return;
        }

        if (columnCount == 0) {
            action.accept(new short[0]);
            return;
        }

        final short[] flat = copyRowMajor(a, 0, 0, flatArrayLength());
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
     * ShortMatrix a = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});      // 2x3
     * ShortMatrix b = ShortMatrix.wrap(new short[][] {{7, 8, 9}, {10, 11, 12}});   // 2x3
     * ShortMatrix c = a.stackVertically(b);
     * c.rowCount();                           // returns 4
     * c.rowCopy(2);                           // returns [7, 8, 9]
     * c.get(3, 2);                            // returns 12
     *
     * ShortMatrix mismatch = ShortMatrix.wrap(new short[][] {{1, 2}});
     * a.stackVertically(mismatch);           // throws IllegalArgumentException (column count differs)
     * a.stackVertically((ShortMatrix) null); // throws IllegalArgumentException (other is null)
     * }</pre>
     *
     * @param other the matrix to place below this matrix
     * @return a matrix of shape {@code (rowCount + other.rowCount) x columnCount}
     * @throws IllegalArgumentException if {@code other} is {@code null}, has a different column count,
     *         or the combined row count exceeds {@code Integer.MAX_VALUE}
     * @see #stackHorizontally(ShortMatrix)
     */
    @Override
    public ShortMatrix stackVertically(final ShortMatrix other) throws IllegalArgumentException {
        final int newRowCount = checkVerticalStackShape(other);

        if (newRowCount == 0 && columnCount == 0) {
            return EMPTY_SHORT_MATRIX;
        }

        final short[][] c = new short[newRowCount][];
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
     * ShortMatrix a = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});      // 2x3
     * ShortMatrix b = ShortMatrix.wrap(new short[][] {{7, 8, 9}, {10, 11, 12}});   // 2x3
     * ShortMatrix c = a.stackHorizontally(b);
     * c.columnCount();                        // returns 6
     * c.rowCopy(0);                           // returns [1, 2, 3, 7, 8, 9]
     * c.get(1, 5);                            // returns 12
     *
     * ShortMatrix mismatch = ShortMatrix.wrap(new short[][] {{1, 2, 3}});
     * a.stackHorizontally(mismatch);           // throws IllegalArgumentException (row count differs)
     * a.stackHorizontally((ShortMatrix) null); // throws IllegalArgumentException (other is null)
     * }</pre>
     *
     * @param other the matrix to place to the right of this matrix
     * @return a matrix of shape {@code rowCount x (columnCount + other.columnCount)}
     * @throws IllegalArgumentException if {@code other} is {@code null}, has a different row count,
     *         or the combined column count exceeds {@code Integer.MAX_VALUE}
     * @see #stackVertically(ShortMatrix)
     */
    @Override
    public ShortMatrix stackHorizontally(final ShortMatrix other) throws IllegalArgumentException {
        final int newColumnCount = checkHorizontalStackShape(other);

        if (columnCount == 0) {
            return other.copy();
        }

        if (other.columnCount == 0) {
            return copy();
        }

        final short[][] c = new short[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final short[] row = new short[newColumnCount];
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
     * <p>Each sum wraps modulo 2<sup>16</sup> on overflow. For example,
     * adding one to {@link Short#MAX_VALUE} gives {@link Short#MIN_VALUE}.
     * Use {@link #addWidened(ShortMatrix)} for the full {@code int} sum or
     * {@link #addExact(ShortMatrix)} to reject overflow.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix a = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * ShortMatrix b = ShortMatrix.wrap(new short[][] {{5, 6}, {7, 8}});
     * ShortMatrix sum = a.add(b);
     * sum.get(0, 0);                          // returns 6
     * sum.get(1, 1);                          // returns 12 -> [[6, 8], [10, 12]]
     *
     * ShortMatrix big = ShortMatrix.wrap(new short[][] {{32767}});
     * big.add(ShortMatrix.wrap(new short[][] {{1}})).get(0, 0); // returns -32768 (short overflow wraps)
     *
     * ShortMatrix wrongShape = ShortMatrix.wrap(new short[][] {{1, 2, 3}});
     * a.add(wrongShape);                     // throws IllegalArgumentException (different shapes)
     * a.add((ShortMatrix) null);             // throws IllegalArgumentException (other is null)
     * }</pre>
     *
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise sum with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #addWidened(ShortMatrix)
     * @see #addExact(ShortMatrix)
     * @see #subtract(ShortMatrix)
     * @see #zipWith(ShortMatrix, Throwables.ShortBinaryOperator)
     */
    public ShortMatrix add(final ShortMatrix other) throws IllegalArgumentException {
        return addOrSubtract(other, false);
    }

    /**
     * Adds corresponding cells of this matrix and {@code other}.
     * The matrices must have the same shape. Both inputs remain unchanged.
     * The sum is computed in {@code int}, which represents every possible sum exactly.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix max = ShortMatrix.wrap(new short[][] {{Short.MAX_VALUE}});
     * ShortMatrix one = ShortMatrix.wrap(new short[][] {{1}});
     * max.addWidened(one).get(0, 0);          // returns 32768 (no short overflow)
     * }</pre>
     *
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise sum with the same shape as the inputs,
     *         or {@link IntMatrix#empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #add(ShortMatrix)
     * @see #addExact(ShortMatrix)
     * @see #subtractWidened(ShortMatrix)
     */
    public IntMatrix addWidened(final ShortMatrix other) throws IllegalArgumentException {
        return addOrSubtractWidened(other, false);
    }

    /**
     * Adds corresponding cells of this matrix and {@code other}.
     * The matrices must have the same shape. Both inputs remain unchanged.
     * The operation checks each sum against the {@code short} range.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix a = ShortMatrix.wrap(new short[][] {{1, 2}});
     * ShortMatrix b = ShortMatrix.wrap(new short[][] {{3, 4}});
     * a.addExact(b).rowCopy(0);               // returns [4, 6]
     *
     * ShortMatrix.wrap(new short[][] {{Short.MAX_VALUE}})
     *     .addExact(ShortMatrix.wrap(new short[][] {{1}})); // throws ArithmeticException
     * }</pre>
     *
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise sum with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @throws ArithmeticException if any sum cannot be represented as a {@code short}
     * @see #add(ShortMatrix)
     * @see #addWidened(ShortMatrix)
     * @see #subtractExact(ShortMatrix)
     */
    public ShortMatrix addExact(final ShortMatrix other) throws IllegalArgumentException, ArithmeticException {
        return addOrSubtractExact(other, false);
    }

    /**
     * Subtracts each cell of {@code other} from the corresponding cell of this matrix.
     * The matrices must have the same shape. Both inputs remain unchanged.
     *
     * <p>Each difference wraps modulo 2<sup>16</sup> on overflow. For example,
     * subtracting one from {@link Short#MIN_VALUE} gives {@link Short#MAX_VALUE}.
     * Use {@link #subtractWidened(ShortMatrix)} for the full {@code int} difference or
     * {@link #subtractExact(ShortMatrix)} to reject overflow.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix a = ShortMatrix.wrap(new short[][] {{5, 6}, {7, 8}});
     * ShortMatrix b = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * ShortMatrix diff = a.subtract(b);
     * diff.get(0, 0);                         // returns 4
     * diff.get(1, 1);                         // returns 4 -> [[4, 4], [4, 4]]
     *
     * ShortMatrix min = ShortMatrix.wrap(new short[][] {{-32768}});
     * min.subtract(ShortMatrix.wrap(new short[][] {{1}})).get(0, 0); // returns 32767 (short overflow wraps)
     *
     * ShortMatrix wrongShape = ShortMatrix.wrap(new short[][] {{1, 2, 3}});
     * a.subtract(wrongShape);                // throws IllegalArgumentException (different shapes)
     * a.subtract((ShortMatrix) null);        // throws IllegalArgumentException (other is null)
     * }</pre>
     *
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise difference with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #subtractWidened(ShortMatrix)
     * @see #subtractExact(ShortMatrix)
     * @see #add(ShortMatrix)
     * @see #zipWith(ShortMatrix, Throwables.ShortBinaryOperator)
     */
    public ShortMatrix subtract(final ShortMatrix other) throws IllegalArgumentException {
        return addOrSubtract(other, true);
    }

    private ShortMatrix addOrSubtract(final ShortMatrix other, final boolean subtract) {
        checkSameShape(other, subtract ? "subtract" : "add");

        if (isEmpty() || (subtract && other == this)) {
            return newBlankResult(rowCount, columnCount);
        }

        final short[][] left = a;
        final short[][] right = other.a;
        final short[][] result = newRows(rowCount, columnCount);
        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Short.BYTES,
                    (fromRow, toRow, fromCol, toCol) -> addOrSubtractBlock(left, right, subtract, result, fromRow, toRow, fromCol, toCol));
        } else {
            addOrSubtractBlock(left, right, subtract, result, 0, rowCount, 0, columnCount);
        }

        return wrapResult(result, columnCount);
    }

    private static void addOrSubtractBlock(final short[][] left, final short[][] right, final boolean subtract, final short[][] result, final int fromRow,
            final int toRow, final int fromCol, final int toCol) {
        if (subtract) {
            for (int i = fromRow; i < toRow; i++) {
                final short[] row = left[i];
                final short[] otherRow = right[i];
                final short[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = (short) (row[j] - otherRow[j]);
                }
            }
        } else {
            for (int i = fromRow; i < toRow; i++) {
                final short[] row = left[i];
                final short[] otherRow = right[i];
                final short[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = (short) (row[j] + otherRow[j]);
                }
            }
        }
    }

    /**
     * Subtracts each cell of {@code other} from the corresponding cell of this matrix.
     * The matrices must have the same shape. Both inputs remain unchanged.
     * The difference is computed in {@code int}, which represents every possible difference exactly.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix min = ShortMatrix.wrap(new short[][] {{Short.MIN_VALUE}});
     * ShortMatrix one = ShortMatrix.wrap(new short[][] {{1}});
     * min.subtractWidened(one).get(0, 0);     // returns -32769 (no short underflow)
     * }</pre>
     *
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise difference with the same shape as the inputs,
     *         or {@link IntMatrix#empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #subtract(ShortMatrix)
     * @see #subtractExact(ShortMatrix)
     * @see #addWidened(ShortMatrix)
     */
    public IntMatrix subtractWidened(final ShortMatrix other) throws IllegalArgumentException {
        return addOrSubtractWidened(other, true);
    }

    private IntMatrix addOrSubtractWidened(final ShortMatrix other, final boolean subtract) {
        checkSameShape(other, subtract ? "subtract" : "add");

        if (isEmpty() || (subtract && other == this)) {
            return IntMatrix.newBlankResult(rowCount, columnCount);
        }

        final short[][] left = a;
        final short[][] right = other.a;
        final int[][] result = IntMatrix.newRows(rowCount, columnCount);
        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES,
                    (fromRow, toRow, fromCol, toCol) -> addOrSubtractWidenedBlock(left, right, subtract, result, fromRow, toRow, fromCol, toCol));
        } else {
            addOrSubtractWidenedBlock(left, right, subtract, result, 0, rowCount, 0, columnCount);
        }

        return IntMatrix.wrapResult(result, columnCount);
    }

    private static void addOrSubtractWidenedBlock(final short[][] left, final short[][] right, final boolean subtract, final int[][] result, final int fromRow,
            final int toRow, final int fromCol, final int toCol) {
        if (subtract) {
            for (int i = fromRow; i < toRow; i++) {
                final short[] row = left[i];
                final short[] otherRow = right[i];
                final int[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = row[j] - otherRow[j];
                }
            }
        } else {
            for (int i = fromRow; i < toRow; i++) {
                final short[] row = left[i];
                final short[] otherRow = right[i];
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
     * The operation checks each difference against the {@code short} range.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix a = ShortMatrix.wrap(new short[][] {{5, 6}});
     * ShortMatrix b = ShortMatrix.wrap(new short[][] {{1, 2}});
     * a.subtractExact(b).rowCopy(0);          // returns [4, 4]
     *
     * ShortMatrix.wrap(new short[][] {{Short.MIN_VALUE}})
     *     .subtractExact(ShortMatrix.wrap(new short[][] {{1}})); // throws ArithmeticException
     * }</pre>
     *
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise difference with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @throws ArithmeticException if any difference cannot be represented as a {@code short}
     * @see #subtract(ShortMatrix)
     * @see #subtractWidened(ShortMatrix)
     * @see #addExact(ShortMatrix)
     */
    public ShortMatrix subtractExact(final ShortMatrix other) throws IllegalArgumentException, ArithmeticException {
        return addOrSubtractExact(other, true);
    }

    /** Uses the same range checks for whole rows and for disjoint column bands. */
    private ShortMatrix addOrSubtractExact(final ShortMatrix other, final boolean subtract) throws ArithmeticException {
        checkSameShape(other, subtract ? "subtract" : "add");

        if (isEmpty() || (subtract && other == this)) {
            return newBlankResult(rowCount, columnCount);
        }

        final short[][] left = a;
        final short[][] right = other.a;
        final int cols = columnCount;

        // A tall result can have a large row table. Check for immediate overflow before allocating it in either mode.
        final short firstCell = toShortExact(subtract ? left[0][0] - right[0][0] : left[0][0] + right[0][0]);

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            final short[][] result = new short[rowCount][];
            final AtomicBoolean failed = new AtomicBoolean();
            final BooleanSupplier cancelled = failed::get;
            Matrices.matrixMultiplyExactInParallel(rowCount, cols, Short.BYTES, chunkWidth -> null, (noScratch, fromRow, toRow, fromCol,
                    toCol) -> addOrSubtractExactBlock(left, right, subtract, result, cols, fromRow, toRow, fromCol, toCol, failed, cancelled));

            return wrapResult(result, cols);
        }

        final short[][] result = new short[rowCount][];

        if (subtract) {
            for (int i = 0; i < rowCount; i++) {
                final short[] row = left[i];
                final short[] otherRow = right[i];
                final short first = i == 0 ? firstCell : toShortExact(row[0] - otherRow[0]);
                final short[] dstRow = new short[cols];
                dstRow[0] = first;
                for (int j = 1; j < cols; j++) {
                    dstRow[j] = toShortExact(row[j] - otherRow[j]);
                }
                result[i] = dstRow;
            }
        } else {
            for (int i = 0; i < rowCount; i++) {
                final short[] row = left[i];
                final short[] otherRow = right[i];
                final short first = i == 0 ? firstCell : toShortExact(row[0] + otherRow[0]);
                final short[] dstRow = new short[cols];
                dstRow[0] = first;
                for (int j = 1; j < cols; j++) {
                    dstRow[j] = toShortExact(row[j] + otherRow[j]);
                }
                result[i] = dstRow;
            }
        }

        return wrapResult(result, cols);
    }

    /**
     * Returns the matrix product of this matrix and {@code other}.
     * The column count of this matrix must equal the row count of {@code other}.
     * Result cell {@code (i, j)} is the dot product of row {@code i} of this matrix and
     * column {@code j} of {@code other}. Both inputs remain unchanged.
     *
     * <p>For element-wise multiplication, use {@link #zipWith(ShortMatrix, Throwables.ShortBinaryOperator)}.</p>
     *
     * <p>Each result holds the low 16 bits of the mathematical dot product.
     * Values wrap modulo 65536 into the range {@code [-32768, 32767]}. Use
     * {@link #matrixMultiplyWidened(ShortMatrix)} for an exact {@code long} result, or
     * {@link #matrixMultiplyExact(ShortMatrix)} to throw when any final dot product falls outside the
     * {@code short} range.</p>
     *
     * <p>The operation may be performed in parallel for large matrices. With {@link ParallelMode#AUTO},
     * outer products (one column on the left) estimate work from nonzero left factors because zero
     * factors skip an entire output row.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix a = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * ShortMatrix b = ShortMatrix.wrap(new short[][] {{5, 6}, {7, 8}});
     * ShortMatrix product = a.matrixMultiply(b);
     * product.get(0, 0);                      // returns 19 (1*5 + 2*7)
     * product.get(1, 1);                      // returns 50 -> [[19, 22], [43, 50]]
     *
     * ShortMatrix m2x3 = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});      // 2x3
     * ShortMatrix m3x2 = ShortMatrix.wrap(new short[][] {{7, 8}, {9, 10}, {11, 12}}); // 3x2
     * m2x3.matrixMultiply(m3x2).rowCount();                                         // returns 2 (result is 2x2)
     *
     * a.matrixMultiply(m3x2);                        // throws IllegalArgumentException (a.columnCount=2 != m3x2.rowCount=3)
     * a.matrixMultiply((ShortMatrix) null);          // throws IllegalArgumentException (other is null)
     * }</pre>
     *
     * @param other the right operand, with one row for each column of this matrix
     * @return the product of shape {@code this.rowCount x other.columnCount}. If the inner
     *         dimension is zero, all output cells are zero. A {@code 0 x 0} product uses {@link #empty()}.
     * @throws IllegalArgumentException if {@code other} is {@code null} or {@code this.columnCount != other.rowCount}
     * @see #matrixMultiplyWidened(ShortMatrix)
     * @see #matrixMultiplyExact(ShortMatrix)
     */
    public ShortMatrix matrixMultiply(final ShortMatrix other) throws IllegalArgumentException {
        final int newColumnCount = checkProductShape(other);

        if (isEmpty() || newColumnCount == 0) {
            return newBlankResult(rowCount, newColumnCount);
        }

        if (rowCount == 1 && newColumnCount == 1) {
            return wrapResult(new short[][] { { (short) dotProduct(a[0], other.a) } }, 1);
        }

        final short[][] result = newRows(rowCount, newColumnCount);

        final short[][] otherArray = other.a;

        // With one inner column a zero left value skips an entire result row.
        final boolean inParallel = columnCount == 1 ? Matrices.shouldRunOuterProductInParallel(this, newColumnCount, i -> a[i][0] != 0)
                : Matrices.shouldRunMatrixMultiplyInParallel(this, newColumnCount);

        if (inParallel) {
            final int commonCount = columnCount;

            // The sequential kernel below, restricted to one block of result cells.
            Matrices.matrixMultiplyInParallel(rowCount, newColumnCount, Short.BYTES, (fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> {
                multiplyBlock(a, otherArray, result, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, commonCount);
            });
        } else {
            multiplyBlock(a, otherArray, result, 0, rowCount, 0, newColumnCount, columnCount);
        }

        return wrapResult(result, newColumnCount);
    }

    // Dot the left row with the first right-hand column without packing the column.
    // Even the longest Java row has fewer than 2^31 terms of magnitude at most 2^30, so the sum fits in long.
    private static long dotProduct(final short[] leftRow, final short[][] rightRows) {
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
     * Returns the dot product of a left-hand row and a packed right-hand column of the same length.
     * Call it only for at least {@link #LONG_DOT_PRODUCT_LENGTH} cells: C2 compiles the loop for the lengths it has seen,
     * and after many short rows it runs several times slower on long ones. The {@code long} sum lets it vectorize.
     */
    private static long longDotProduct(final short[] row, final short[] column) {
        long sum = 0L;
        for (int k = 0; k < row.length; k++) {
            sum += (long) row[k] * column[k];
        }
        return sum;
    }

    /** Returns a shared copy of the column, or {@code null} for direct reads when the copy would exceed the scratch budget. */
    private static short[] packColumn(final short[][] rows) {
        if (rows.length > Matrices.MAX_EXACT_VECTOR_PACK_BYTES / Short.BYTES) {
            return null;
        }

        final short[] column = new short[rows.length];
        for (int k = 0; k < column.length; k++) {
            column[k] = rows[k][0];
        }
        return column;
    }

    /**
     * Multiplies a block of result cells for {@link #matrixMultiply(ShortMatrix)}, strip-mining {@code j}
     * outside {@code k} when the active column span exceeds {@link #MATRIX_MULTIPLY_SHORT_TILE_J} so the
     * active slice of {@code resultRow} stays L1-resident across all {@code k}.
     *
     * @param leftRows left operand rows
     * @param rightRows right operand rows
     * @param resultRows result rows to accumulate into
     * @param fromRowIndex first result row, inclusive
     * @param toRowIndex last result row, exclusive
     * @param fromColumnIndex first result column, inclusive
     * @param toColumnIndex last result column, exclusive
     * @param commonCount shared inner dimension
     */
    private static void multiplyBlock(final short[][] leftRows, final short[][] rightRows, final short[][] resultRows, final int fromRowIndex,
            final int toRowIndex, final int fromColumnIndex, final int toColumnIndex, final int commonCount) {
        // The non-exact product keeps the low 16 bits after each multiply-add.
        if (commonCount == 1) {
            final short[] otherRow = rightRows[0];

            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final int aik = leftRows[i][0];

                if (aik == 0) {
                    continue;
                }

                final short[] resultRow = resultRows[i];

                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    resultRow[j] = (short) (aik * otherRow[j]);
                }
            }
            return;
        }

        final int colSpan = toColumnIndex - fromColumnIndex;

        if (colSpan == 1 && toRowIndex - fromRowIndex > 1) {
            if (toRowIndex - fromRowIndex == 2) {
                // Both rows can share each right-hand load without packing the column.
                final short[] first = leftRows[fromRowIndex];
                final short[] second = leftRows[fromRowIndex + 1];
                int sum0 = 0;
                int sum1 = 0;
                for (int k = 0; k < commonCount; k++) {
                    final int factor = rightRows[k][fromColumnIndex];
                    sum0 += first[k] * factor;
                    sum1 += second[k] * factor;
                }
                resultRows[fromRowIndex][fromColumnIndex] = (short) sum0;
                resultRows[fromRowIndex + 1][fromColumnIndex] = (short) sum1;
                return;
            }

            final int packSize = Math.min(commonCount, MATRIX_VECTOR_PACK_CHUNK);
            final short[] rhs = new short[packSize];

            for (int k0 = 0; k0 < commonCount;) {
                final int kEnd = Matrices.nextChunkEnd(k0, commonCount, packSize);
                final int len = kEnd - k0;

                for (int p = 0; p < len; p++) {
                    rhs[p] = rightRows[k0 + p][fromColumnIndex];
                }

                for (int i = fromRowIndex; i < toRowIndex; i++) {
                    final short[] row = leftRows[i];
                    int sum = k0 == 0 ? 0 : resultRows[i][fromColumnIndex];

                    for (int p = 0; p < len; p++) {
                        sum += row[k0 + p] * rhs[p];
                    }

                    resultRows[i][fromColumnIndex] = (short) sum;
                }

                // Advance to kEnd (never past commonCount) to avoid int wrap near Integer.MAX_VALUE.
                k0 = kEnd;
            }
            return;
        }

        if (colSpan > MATRIX_MULTIPLY_SHORT_TILE_J) {
            // Strip-mine j outside k so the active short[] resultRow slice stays L1-resident (~16 KB) across all k,
            // while preserving ascending k accumulation order for every result cell.
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final short[] row = leftRows[i];
                int firstNonZero = 0;

                while (firstNonZero < commonCount && row[firstNonZero] == 0) {
                    firstNonZero++;
                }

                if (firstNonZero == commonCount) {
                    continue;
                }

                final short[] resultRow = resultRows[i];

                for (int j0 = fromColumnIndex; j0 < toColumnIndex;) {
                    final int jMax = toColumnIndex - j0 > MATRIX_MULTIPLY_SHORT_TILE_J ? j0 + MATRIX_MULTIPLY_SHORT_TILE_J : toColumnIndex;

                    for (int k = firstNonZero; k < commonCount; k++) {
                        final int aik = row[k];

                        if (aik == 0) {
                            continue;
                        }

                        final short[] otherRow = rightRows[k];

                        for (int j = j0; j < jMax; j++) {
                            resultRow[j] = (short) (resultRow[j] + aik * otherRow[j]);
                        }
                    }

                    j0 = jMax;
                }
            }
        } else {
            // i-k-j loop order with hoisted rows: accumulates each result cell in ascending k order.
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final short[] row = leftRows[i];
                final short[] resultRow = resultRows[i];

                for (int k = 0; k < commonCount; k++) {
                    final int aik = row[k];

                    if (aik == 0) {
                        continue;
                    }

                    final short[] otherRow = rightRows[k];

                    for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                        resultRow[j] = (short) (resultRow[j] + aik * otherRow[j]);
                    }
                }
            }
        }
    }

    /**
     * Multiplies this matrix by {@code other} and returns exact {@code long} dot products.
     * A dot product of two {@code short} vectors whose length is representable by Java arrays
     * cannot overflow {@code long}.
     *
     * <p>The operation may be performed in parallel for large matrices. With {@link ParallelMode#AUTO},
     * outer products (one column on the left) estimate work from nonzero left factors because zero
     * factors skip an entire output row.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix a = ShortMatrix.wrap(new short[][] {{30_000}});
     * ShortMatrix b = ShortMatrix.wrap(new short[][] {{2}});
     * a.matrixMultiplyWidened(b).get(0, 0);   // returns 60000L (no short overflow)
     * }</pre>
     *
     * @param other the right operand, with one row for each column of this matrix
     * @return the widened product of shape {@code this.rowCount x other.columnCount}. If the inner
     *         dimension is zero, all output cells are zero. A {@code 0 x 0} product uses {@link LongMatrix#empty()}.
     * @throws IllegalArgumentException if {@code other} is {@code null} or {@code this.columnCount != other.rowCount}
     * @see #matrixMultiply(ShortMatrix)
     * @see #matrixMultiplyExact(ShortMatrix)
     */
    public LongMatrix matrixMultiplyWidened(final ShortMatrix other) throws IllegalArgumentException {
        final int newColumnCount = checkProductShape(other);

        if (isEmpty() || newColumnCount == 0) {
            return LongMatrix.newBlankResult(rowCount, newColumnCount);
        }

        if (rowCount == 1 && newColumnCount == 1) {
            return LongMatrix.wrapResult(new long[][] { { dotProduct(a[0], other.a) } }, 1);
        }

        final long[][] result = LongMatrix.newRows(rowCount, newColumnCount);

        final short[][] otherArray = other.a;

        // The largest possible short dot product still fits in long for any Java-array length.
        final boolean inParallel = columnCount == 1 ? Matrices.shouldRunOuterProductInParallel(this, newColumnCount, i -> a[i][0] != 0)
                : Matrices.shouldRunMatrixMultiplyInParallel(this, newColumnCount);

        if (inParallel) {
            final int commonCount = columnCount;

            Matrices.matrixMultiplyInParallel(rowCount, newColumnCount, Long.BYTES, (fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> {
                multiplyWidenedBlock(a, otherArray, result, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, commonCount);
            });
        } else {
            multiplyWidenedBlock(a, otherArray, result, 0, rowCount, 0, newColumnCount, columnCount);
        }

        return LongMatrix.wrapResult(result, newColumnCount);
    }

    /**
     * Multiplies a block of result cells for {@link #matrixMultiplyWidened(ShortMatrix)} using direct stores for
     * outer products and packed chunks for single-column blocks with multiple rows. Wide blocks use strips of
     * {@link #MATRIX_MULTIPLY_LONG_TILE_J} columns so active {@code long[]} slices stay L1-resident (~16 KB).
     *
     * <p>{@code left} is a {@code long}, so each product is a 64-bit multiply added straight into the {@code long}
     * result row ({@code int} products widened into {@code long} measured about 3.5x slower because C2 did not
     * vectorize the mixed-width loop).</p>
     */
    private static void multiplyWidenedBlock(final short[][] leftRows, final short[][] rightRows, final long[][] resultRows, final int fromRowIndex,
            final int toRowIndex, final int fromColumnIndex, final int toColumnIndex, final int commonCount) {
        if (commonCount == 1) {
            final short[] otherRow = rightRows[0];

            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final long left = leftRows[i][0];

                if (left == 0L) {
                    continue;
                }

                final long[] resultRow = resultRows[i];

                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    resultRow[j] = left * otherRow[j];
                }
            }
            return;
        }

        final int colSpan = toColumnIndex - fromColumnIndex;

        if (colSpan == 1 && toRowIndex - fromRowIndex > 1) {
            if (toRowIndex - fromRowIndex == 2) {
                // Both rows can share each right-hand load without packing the column.
                final short[] first = leftRows[fromRowIndex];
                final short[] second = leftRows[fromRowIndex + 1];
                long sum0 = 0;
                long sum1 = 0;
                for (int k = 0; k < commonCount; k++) {
                    final long factor = rightRows[k][fromColumnIndex];
                    sum0 += first[k] * factor;
                    sum1 += second[k] * factor;
                }
                resultRows[fromRowIndex][fromColumnIndex] = sum0;
                resultRows[fromRowIndex + 1][fromColumnIndex] = sum1;
                return;
            }

            final int packSize = Math.min(commonCount, MATRIX_VECTOR_PACK_CHUNK);
            final short[] rhs = new short[packSize];

            for (int k0 = 0; k0 < commonCount;) {
                final int kEnd = Matrices.nextChunkEnd(k0, commonCount, packSize);
                final int len = kEnd - k0;

                for (int p = 0; p < len; p++) {
                    rhs[p] = rightRows[k0 + p][fromColumnIndex];
                }

                for (int i = fromRowIndex; i < toRowIndex; i++) {
                    final short[] leftRow = leftRows[i];
                    long sum = k0 == 0 ? 0L : resultRows[i][fromColumnIndex];

                    for (int p = 0; p < len; p++) {
                        sum += ((long) leftRow[k0 + p]) * rhs[p];
                    }

                    resultRows[i][fromColumnIndex] = sum;
                }

                // Advance to kEnd (never past commonCount) to avoid int wrap near Integer.MAX_VALUE.
                k0 = kEnd;
            }
            return;
        }

        if (colSpan > MATRIX_MULTIPLY_LONG_TILE_J) {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final short[] leftRow = leftRows[i];
                int firstNonZero = 0;

                while (firstNonZero < commonCount && leftRow[firstNonZero] == 0) {
                    firstNonZero++;
                }

                if (firstNonZero == commonCount) {
                    continue;
                }

                final long[] resultRow = resultRows[i];

                for (int j0 = fromColumnIndex; j0 < toColumnIndex;) {
                    final int jMax = toColumnIndex - j0 > MATRIX_MULTIPLY_LONG_TILE_J ? j0 + MATRIX_MULTIPLY_LONG_TILE_J : toColumnIndex;

                    for (int k = firstNonZero; k < commonCount; k++) {
                        final long left = leftRow[k];

                        if (left == 0L) {
                            continue;
                        }

                        final short[] otherRow = rightRows[k];

                        for (int j = j0; j < jMax; j++) {
                            resultRow[j] += left * otherRow[j];
                        }
                    }

                    j0 = jMax;
                }
            }
        } else {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final short[] leftRow = leftRows[i];
                final long[] resultRow = resultRows[i];

                for (int k = 0; k < commonCount; k++) {
                    final long left = leftRow[k];

                    if (left == 0L) {
                        continue;
                    }

                    final short[] otherRow = rightRows[k];

                    for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                        resultRow[j] += left * otherRow[j];
                    }
                }
            }
        }
    }

    /**
     * Multiplies this matrix by {@code other} and throws if any final dot product is outside the
     * {@code short} range. Intermediate dot products are accumulated in {@code long}, so values that
     * temporarily exceed the short range but later cancel are accepted.
     *
     * <p>For an outer product ({@code this.columnCount() == 1}), the method checks the range
     * before allocating the result and reports the first overflow in row-major order.
     * The operation may be performed in parallel for large matrices.</p>
     *
     * <p>For wide results, the checked accumulation uses bounded chunks of columns. Each chunk
     * includes the full inner dimension, so only the completed dot products are checked for overflow.
     * A single right-hand column is read directly if it is too long for the bounded packing buffer.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix a = ShortMatrix.wrap(new short[][] {{30_000, 30_000}});
     * ShortMatrix b = ShortMatrix.wrap(new short[][] {{2}, {-1}});
     * a.matrixMultiplyExact(b).get(0, 0);     // returns (short) 30000 (intermediate 60000 cancels)
     *
     * ShortMatrix.wrap(new short[][] {{30_000}})
     *     .matrixMultiplyExact(ShortMatrix.wrap(new short[][] {{2}})); // throws ArithmeticException
     * }</pre>
     *
     * @param other the right operand, with one row for each column of this matrix
     * @return the exact product of shape {@code this.rowCount x other.columnCount}. If the inner
     *         dimension is zero, all output cells are zero. A {@code 0 x 0} product uses {@link #empty()}.
     * @throws IllegalArgumentException if {@code other} is {@code null} or {@code this.columnCount != other.rowCount}
     * @throws ArithmeticException if any result cell cannot be represented as a {@code short}
     * @see #matrixMultiply(ShortMatrix)
     * @see #matrixMultiplyWidened(ShortMatrix)
     */
    public ShortMatrix matrixMultiplyExact(final ShortMatrix other) throws IllegalArgumentException, ArithmeticException {
        final int newColumnCount = checkProductShape(other);

        if (isEmpty() || newColumnCount == 0) {
            return newBlankResult(rowCount, newColumnCount);
        }

        if (rowCount == 1 && newColumnCount == 1) {
            return wrapResult(new short[][] { { toShortExact(dotProduct(a[0], other.a)) } }, 1);
        }

        if (columnCount == 1) {
            final short[] right = other.a[0];
            if (!checkOuterProduct(i -> a[i][0], j -> right[j], other.columnCount, Short.MIN_VALUE, Short.MAX_VALUE)) {
                return newBlankResult(rowCount, newColumnCount);
            }
            return matrixMultiply(other);
        }

        final short[][] leftArray = a;
        final short[][] otherArray = other.a;
        final int innerCount = columnCount;

        final boolean inParallel = Matrices.shouldRunMatrixMultiplyInParallel(this, newColumnCount);

        if (newColumnCount == 1) {
            // A few rows can cost less to skip through than a long column costs to pack.
            if (rowCount >= 16 && innerCount >= (inParallel ? LONG_DOT_PRODUCT_LENGTH : MATRIX_VECTOR_PACK_CHUNK + 1)) {
                return multiplyExactLongColumn(inParallel, leftArray, otherArray, rowCount);
            }

            if (!inParallel) {
                return multiplyExactVectorSequential(leftArray, otherArray, rowCount, innerCount);
            }
        }

        if (rowCount > Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH) {
            // The result table alone would exceed a chunk of row references. Check one complete
            // dot product before allocating it. Repeating that one cell is cheap on tall products.
            toShortExact(dotProduct(leftArray[0], otherArray));
        }

        if (inParallel || newColumnCount > Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH) {
            // Bound the temporary sums even for a single wide row. Each worker reuses one chunk.
            final short[][] result = new short[rowCount][];
            final AtomicBoolean failed = new AtomicBoolean();

            Matrices.matrixMultiplyExactInBands(inParallel, rowCount, newColumnCount, Short.BYTES, long[]::new, (sums, fromRow, toRow, fromCol, toCol) -> {
                try {
                    for (int i = fromRow; i < toRow && !failed.get(); i++) {
                        multiplyExactRowBand(leftArray[i], otherArray, sums, innerCount, result, i, newColumnCount, fromCol, toCol, failed);
                    }
                } catch (final Throwable t) {
                    failed.set(true);
                    throw t;
                }
            });

            return wrapResult(result, newColumnCount);
        }

        // Whole rows avoid chunk bookkeeping on the narrow sequential path.
        final short[][] result = new short[rowCount][];
        long[] sums = null;

        for (int i = 0; i < rowCount; i++) {
            final short[] leftRow = leftArray[i];
            int firstNonZero = 0;

            while (firstNonZero < innerCount && leftRow[firstNonZero] == 0) {
                firstNonZero++;
            }

            if (firstNonZero == innerCount) {
                result[i] = new short[newColumnCount];
                continue;
            }

            // Zero rows need only their result storage. The first nonzero factor overwrites every sum.
            if (sums == null) {
                sums = new long[newColumnCount];
            }

            accumulateExactRow(leftRow, otherArray, sums, firstNonZero, 0, newColumnCount);

            for (int j = 0; j < newColumnCount; j++) {
                // Check only complete dot products because out-of-range partial sums may still cancel.
                final long sum = sums[j];
                if ((short) sum != sum) {
                    throw new ArithmeticException("short overflow: " + sum);
                }
            }

            final short[] dstRow = new short[newColumnCount];

            for (int j = 0; j < newColumnCount; j++) {
                dstRow[j] = (short) sums[j];
            }

            result[i] = dstRow;
        }

        return wrapResult(result, newColumnCount);
    }

    /** Checks the first dot product before allocating the result table or packing a reusable right column. */
    private static ShortMatrix multiplyExactVectorSequential(final short[][] left, final short[][] right, final int rowCount, final int innerCount)
            throws ArithmeticException {
        if (rowCount == 3 && innerCount <= MATRIX_VECTOR_PACK_CHUNK) {
            // Read the column once. Check the completed sums in row order before allocating the result.
            final short[] firstRow = left[0];
            final short[] secondRow = left[1];
            final short[] thirdRow = left[2];
            long firstSum = 0;
            long secondSum = 0;
            long thirdSum = 0;

            for (int k = 0; k < innerCount; k++) {
                final int factor = right[k][0];
                firstSum += firstRow[k] * factor;
                secondSum += secondRow[k] * factor;
                thirdSum += thirdRow[k] * factor;
            }

            final short first = toShortExact(firstSum);
            final short second = toShortExact(secondSum);
            final short third = toShortExact(thirdSum);
            return wrapResult(new short[][] { { first }, { second }, { third } }, 1);
        }

        final short first = toShortExact(dotProduct(left[0], right));
        final short[][] result = new short[rowCount][];
        result[0] = new short[] { first };

        if (rowCount > 3 && innerCount <= MATRIX_VECTOR_PACK_CHUNK) {
            final short[] rhs = new short[innerCount];
            for (int k = 0; k < innerCount; k++) {
                rhs[k] = right[k][0];
            }

            for (int i = 1; i < rowCount; i++) {
                final short[] leftRow = left[i];
                long sum = 0L;
                for (int k = 0; k < innerCount; k++) {
                    sum += (long) leftRow[k] * rhs[k];
                }

                result[i] = new short[] { toShortExact(sum) };
            }
        } else {
            for (int i = 1; i < rowCount; i++) {
                result[i] = new short[] { toShortExact(dotProduct(left[i], right)) };
            }
        }

        return wrapResult(result, 1);
    }

    /** Checks the first dot product before allocating the result or an optional column shared by all workers. */
    private static ShortMatrix multiplyExactLongColumn(final boolean inParallel, final short[][] left, final short[][] right, final int rowCount)
            throws ArithmeticException {
        final short first = toShortExact(dotProduct(left[0], right));
        final short[][] result = new short[rowCount][];
        result[0] = new short[] { first };
        final short[] column = packColumn(right);

        if (!inParallel) {
            for (int i = 1; i < rowCount; i++) {
                final long sum = column == null ? dotProduct(left[i], right) : longDotProduct(left[i], column);
                result[i] = new short[] { toShortExact(sum) };
            }

            return wrapResult(result, 1);
        }

        final AtomicBoolean failed = new AtomicBoolean();

        Matrices.matrixMultiplyExactInParallel(rowCount, 1, Short.BYTES, chunkWidth -> null, (noScratch, fromRow, toRow, fromCol, toCol) -> {
            try {
                for (int i = Math.max(1, fromRow); i < toRow && !failed.get(); i++) {
                    final long sum = column == null ? dotProduct(left[i], right) : longDotProduct(left[i], column);
                    result[i] = new short[] { toShortExact(sum) };
                }
            } catch (final Throwable t) {
                failed.set(true);
                throw t;
            }
        });

        return wrapResult(result, 1);
    }

    /**
     * Computes {@code width} completed dot products starting at {@code fromColumn} in ascending inner-index order.
     * The active portion of {@code sums} is overwritten, so each worker can reuse it across rows and chunks.
     * Unchecked {@code long} arithmetic is safe: each product is at most 2^30 in magnitude and there are fewer than
     * 2^31 terms, so a partial sum never exceeds 2^61.
     *
     * <p>The loop is a method of its own, as in {@code ByteMatrix}: written inline in {@code matrixMultiplyExact}, the same
     * loop was compiled 2-8x slower in some runs (a sequential 600 x 600 x 600 product took 49-222 ms instead of 24-48 ms
     * once the method also held a parallel branch).</p>
     */
    private static void accumulateExactRow(final short[] leftRow, final short[][] rightRows, final long[] sums, final int firstNonZero, final int fromColumn,
            final int width) {
        // Initialize with the first nonzero factor to avoid clearing scratch or adding the first product to zero.
        final long factor = leftRow[firstNonZero];
        final short[] firstRow = rightRows[firstNonZero];
        for (int j = 0; j < width; j++) {
            sums[j] = factor * firstRow[fromColumn + j];
        }

        for (int k = firstNonZero + 1; k < leftRow.length; k++) {
            final long left = leftRow[k];
            if (left == 0) {
                continue;
            }

            final short[] rightRow = rightRows[k];
            for (int j = 0; j < width; j++) {
                sums[j] += left * rightRow[fromColumn + j];
            }
        }
    }

    /**
     * Computes columns {@code [fromColumnIndex, toColumnIndex)} of row {@code rowIndex} of a chunked
     * {@link #matrixMultiplyExact(ShortMatrix)} a chunk of {@code sums} at a time, storing each chunk once its cells are
     * known to fit. It lives in a method of its own, as in {@code CharMatrix} and {@code IntMatrix}: written inside the
     * kernel's loop over rows, the same work in {@code IntMatrix} was compiled about 2x slower.
     */
    private static void multiplyExactRowBand(final short[] leftRow, final short[][] rightRows, final long[] sums, final int innerCount, final short[][] result,
            final int rowIndex, final int resultColumnCount, final int fromColumnIndex, final int toColumnIndex, final AtomicBoolean failed)
            throws ArithmeticException {
        short[] dstRow = null;

        int firstNonZero = 0;

        while (firstNonZero < innerCount && leftRow[firstNonZero] == 0) {
            firstNonZero++;
        }

        if (firstNonZero == innerCount) {
            // A row of zero left values has a zero result row, as a new row already is (unless a worker has failed, when it
            // gets none): clearing, checking and writing it chunk by chunk made a parallel product with many such rows
            // slower than the sequential one.
            ResultRows.acquire(result, rowIndex, resultColumnCount, fromColumnIndex, toColumnIndex, failed, short[]::new);
            return;
        }

        // Stop between chunks once another worker has failed, before computing or allocating more of this band.
        for (int from = fromColumnIndex, width; from < toColumnIndex && !failed.get(); from += width) {
            width = Math.min(sums.length, toColumnIndex - from);
            accumulateExactRow(leftRow, rightRows, sums, firstNonZero, from, width);

            for (int b = 0; b < width; b++) {
                final long sum = sums[b];

                if ((short) sum != sum) {
                    failed.set(true);
                    throw new ArithmeticException("short overflow: " + sum);
                }
            }

            if (dstRow == null) {
                // Allocate the row only while no worker has failed: one may have failed while this chunk was computed,
                // or while this band waited for the row's lock.
                dstRow = ResultRows.acquire(result, rowIndex, resultColumnCount, fromColumnIndex, toColumnIndex, failed, short[]::new);

                if (dstRow == null) {
                    return;
                }
            }

            for (int b = 0; b < width; b++) {
                dstRow[from + b] = (short) sums[b];
            }
        }
    }

    /**
     * Computes rows {@code [fromRowIndex, toRowIndex)} and columns {@code [fromColumnIndex, toColumnIndex)}
     * of {@link #addExact(ShortMatrix)} or {@link #subtractExact(ShortMatrix)}. Each row belongs to a single
     * block or is shared by disjoint bands. The operation is selected outside the inner loop.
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
     * @throws ArithmeticException if a sum or difference does not fit in a {@code short}
     */
    static void addOrSubtractExactBlock(final short[][] left, final short[][] right, final boolean subtract, final short[][] result, final int columnCount,
            final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex, final AtomicBoolean failed)
            throws ArithmeticException {
        addOrSubtractExactBlock(left, right, subtract, result, columnCount, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, failed, failed::get);
    }

    /**
     * Computes rows {@code [fromRowIndex, toRowIndex)} and columns {@code [fromColumnIndex, toColumnIndex)}
     * of {@link #addExact(ShortMatrix)} or {@link #subtractExact(ShortMatrix)}, polling {@code cancelled}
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
     * @throws ArithmeticException if a sum or difference does not fit in a {@code short}
     */
    static void addOrSubtractExactBlock(final short[][] left, final short[][] right, final boolean subtract, final short[][] result, final int columnCount,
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

    private static void computeExactBlock(final short[][] left, final short[][] right, final boolean subtract, final short[][] result, final int columnCount,
            final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex, final AtomicBoolean failed,
            final BooleanSupplier cancelled) throws ArithmeticException {
        // The first cell is read before the column loop. An empty band can start at columnCount.
        if (fromColumnIndex == toColumnIndex) {
            return;
        }

        final int cancelChunk = 16384;

        if (subtract) {
            for (int i = fromRowIndex; i < toRowIndex && !cancelled.getAsBoolean(); i++) {
                final short[] row = left[i];
                final short[] otherRow = right[i];
                final short first = toShortExact(row[fromColumnIndex] - otherRow[fromColumnIndex]);
                final short[] dstRow = ResultRows.acquire(result, i, columnCount, fromColumnIndex, toColumnIndex, failed, short[]::new);
                if (dstRow == null) {
                    return;
                }
                dstRow[fromColumnIndex] = first;

                // Compute jEnd via subtraction and advance j0 = jEnd to avoid int wrap near Integer.MAX_VALUE.
                for (int j0 = fromColumnIndex + 1; j0 < toColumnIndex;) {
                    if (j0 > fromColumnIndex + 1 && cancelled.getAsBoolean()) {
                        return;
                    }
                    final int jEnd = Matrices.nextChunkEnd(j0, toColumnIndex, cancelChunk);
                    for (int j = j0; j < jEnd; j++) {
                        dstRow[j] = toShortExact(row[j] - otherRow[j]);
                    }
                    j0 = jEnd;
                }
            }
        } else {
            for (int i = fromRowIndex; i < toRowIndex && !cancelled.getAsBoolean(); i++) {
                final short[] row = left[i];
                final short[] otherRow = right[i];
                final short first = toShortExact(row[fromColumnIndex] + otherRow[fromColumnIndex]);
                final short[] dstRow = ResultRows.acquire(result, i, columnCount, fromColumnIndex, toColumnIndex, failed, short[]::new);
                if (dstRow == null) {
                    return;
                }
                dstRow[fromColumnIndex] = first;

                // Compute jEnd via subtraction and advance j0 = jEnd to avoid int wrap near Integer.MAX_VALUE.
                for (int j0 = fromColumnIndex + 1; j0 < toColumnIndex;) {
                    if (j0 > fromColumnIndex + 1 && cancelled.getAsBoolean()) {
                        return;
                    }
                    final int jEnd = Matrices.nextChunkEnd(j0, toColumnIndex, cancelChunk);
                    for (int j = j0; j < jEnd; j++) {
                        dstRow[j] = toShortExact(row[j] + otherRow[j]);
                    }
                    j0 = jEnd;
                }
            }
        }
    }

    /**
     * Returns a {@code Matrix<Short>} containing the boxed values of this matrix.
     * The conversion preserves both dimensions and may run in parallel.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix primitive = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * Matrix<Short> boxed = primitive.boxed();
     * boxed.get(0, 1);                        // returns Short 2
     * boxed.get(1, 0);                        // returns Short 3
     *
     * ShortMatrix.unbox(primitive.boxed()).equals(primitive); // returns true (round-trip)
     * ShortMatrix.empty().boxed().isEmpty();                  // returns true
     * }</pre>
     *
     * @return a new {@code Matrix<Short>} with independent rows and the same shape and values,
     *         retaining {@code Short.class} as its element type even when empty
     * @see #unbox(Matrix)
     */
    public Matrix<Short> boxed() {
        final Short[][] result = new Short[rowCount][];

        if (!isEmpty() && Matrices.shouldRunInParallel(this, elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
            for (int i = 0; i < rowCount; i++) {
                result[i] = new Short[columnCount];
            }

            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final short[] sourceRow = a[i];
                    final Short[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = sourceRow[j]; // NOSONAR
                    }
                }
            });
        } else if (columnCount == 1) {
            for (int i = 0; i < rowCount; i++) {
                result[i] = new Short[] { a[i][0] };
            }
        } else {
            for (int i = 0; i < rowCount; i++) {
                final short[] sourceRow = a[i];
                final Short[] resultRow = new Short[columnCount];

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
     * Java's widening conversion preserves the value and sign of every {@code short}.
     *
     * <p>The conversion preserves both dimensions and may run in parallel.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix shortMatrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * IntMatrix intMatrix = shortMatrix.toIntMatrix();
     * intMatrix.get(0, 1);                 // returns 2
     * intMatrix.get(1, 1);                 // returns 4
     *
     * ShortMatrix neg = ShortMatrix.wrap(new short[][] {{-5}});
     * neg.toIntMatrix().get(0, 0);                   // returns -5 (sign preserved)
     * ShortMatrix.empty().toIntMatrix().isEmpty();   // returns true
     * }</pre>
     *
     * @return a matrix with the same shape and independent rows, or {@link IntMatrix#empty()} for a {@code 0 x 0} input
     * @see #toLongMatrix()
     * @see #toFloatMatrix()
     * @see #toDoubleMatrix()
     * @see IntMatrix#from(short[]...)
     */
    public IntMatrix toIntMatrix() {
        return IntMatrix.fromRows(a, columnCount);
    }

    /**
     * Converts each cell to {@code long} and returns the result in a {@link LongMatrix}.
     * Java's widening conversion preserves the value and sign of every {@code short}.
     *
     * <p>The conversion preserves both dimensions and may run in parallel.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix shortMatrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * LongMatrix longMatrix = shortMatrix.toLongMatrix();
     * longMatrix.get(0, 1);               // returns 2L
     * longMatrix.get(1, 1);               // returns 4L
     *
     * ShortMatrix neg = ShortMatrix.wrap(new short[][] {{-5}});
     * neg.toLongMatrix().get(0, 0);                   // returns -5L (sign preserved)
     * ShortMatrix.empty().toLongMatrix().isEmpty();   // returns true
     * }</pre>
     *
     * @return a matrix with the same shape and independent rows, or {@link LongMatrix#empty()} for a {@code 0 x 0} input
     * @see #toIntMatrix()
     * @see #toFloatMatrix()
     * @see #toDoubleMatrix()
     * @see LongMatrix#from(short[]...)
     */
    public LongMatrix toLongMatrix() {
        return LongMatrix.fromRows(a, columnCount);
    }

    /**
     * Converts each cell to {@code float} and returns the result in a {@link FloatMatrix}.
     * Every {@code short} value is exactly representable with the 24 bits of significand precision
     * of a {@code float}.
     *
     * <p>The conversion preserves both dimensions and may run in parallel.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix shortMatrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * FloatMatrix floatMatrix = shortMatrix.toFloatMatrix();
     * floatMatrix.get(0, 1);              // returns 2.0f
     * floatMatrix.get(1, 1);              // returns 4.0f
     *
     * ShortMatrix neg = ShortMatrix.wrap(new short[][] {{-7}});
     * neg.toFloatMatrix().get(0, 0);                   // returns -7.0f
     * ShortMatrix.empty().toFloatMatrix().isEmpty();   // returns true
     * }</pre>
     *
     * @return a matrix with the same shape and independent rows, or {@link FloatMatrix#empty()} for a {@code 0 x 0} input
     * @see #toIntMatrix()
     * @see #toLongMatrix()
     * @see #toDoubleMatrix()
     * @see FloatMatrix#from(short[]...)
     */
    public FloatMatrix toFloatMatrix() {
        return FloatMatrix.fromRows(a, columnCount);
    }

    /**
     * Converts each cell to {@code double} and returns the result in a {@link DoubleMatrix}.
     * Every {@code short} value is exactly representable with the 53 bits of significand precision
     * of a {@code double}.
     *
     * <p>The conversion preserves both dimensions and may run in parallel.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix shortMatrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * DoubleMatrix doubleMatrix = shortMatrix.toDoubleMatrix();
     * doubleMatrix.get(0, 1);             // returns 2.0
     * doubleMatrix.get(1, 1);             // returns 4.0
     *
     * ShortMatrix neg = ShortMatrix.wrap(new short[][] {{-7}});
     * neg.toDoubleMatrix().get(0, 0);                   // returns -7.0
     * ShortMatrix.empty().toDoubleMatrix().isEmpty();   // returns true
     * }</pre>
     *
     * @return a matrix with the same shape and independent rows, or {@link DoubleMatrix#empty()} for a {@code 0 x 0} input
     * @see #toIntMatrix()
     * @see #toLongMatrix()
     * @see #toFloatMatrix()
     * @see DoubleMatrix#from(short[]...)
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
     * ShortMatrix a = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * ShortMatrix b = ShortMatrix.wrap(new short[][] {{5, 6}, {7, 8}});
     *
     * ShortMatrix product = a.zipWith(b, (x, y) -> (short) (x * y));
     * product.get(0, 1);                      // returns 12 -> [[5, 12], [21, 32]]
     *
     * ShortMatrix max = a.zipWith(b, (x, y) -> (short) Math.max(x, y));
     * max.get(0, 0);                          // returns 5 -> [[5, 6], [7, 8]]
     *
     * ShortMatrix wrongShape = ShortMatrix.wrap(new short[][] {{1, 2, 3}});
     * a.zipWith(wrongShape, (x, y) -> x);                                    // throws IllegalArgumentException (different shapes)
     * a.zipWith(b, (Throwables.ShortBinaryOperator<RuntimeException>) null); // throws IllegalArgumentException (null function)
     * }</pre>
     *
     * @param <E> the type of exception the zip function may throw
     * @param other the second matrix
     * @param zipFunction the function to apply to corresponding values
     * @return a matrix of the combined values with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if an input matrix or {@code zipFunction} is {@code null} or the shapes differ
     * @throws E if {@code zipFunction} throws while combining values
     * @see #zipWith(ShortMatrix, ShortMatrix, Throwables.ShortTernaryOperator)
     * @see #add(ShortMatrix)
     * @see #subtract(ShortMatrix)
     * @see #matrixMultiply(ShortMatrix)
     */
    public <E extends Exception> ShortMatrix zipWith(final ShortMatrix other, final Throwables.ShortBinaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        checkZipShape(other);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final short[][] rows = a;
        final short[][] arrayB = other.a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final short[][] result = new short[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Short.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final short[] row = rows[i];
                    final short[] otherRow = arrayB[i];
                    final short first = zipFunction.applyAsShort(row[fromCol], otherRow[fromCol]);
                    final short[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, short[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsShort(row[j], otherRow[j]);
                    }
                }
            });
            return wrapResult(result, cols);
        }

        short[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final short[] row = rows[i];
            final short[] otherRow = arrayB[i];
            final short first = zipFunction.applyAsShort(row[0], otherRow[0]);
            if (result == null) {
                result = new short[rowCount][];
            }

            final short[] resultRow = new short[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = zipFunction.applyAsShort(row[j], otherRow[j]);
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
     * ShortMatrix a = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * ShortMatrix b = ShortMatrix.wrap(new short[][] {{5, 6}, {7, 8}});
     * ShortMatrix c = ShortMatrix.wrap(new short[][] {{9, 10}, {11, 12}});
     *
     * ShortMatrix sum = a.zipWith(b, c, (x, y, z) -> (short) (x + y + z));
     * sum.get(0, 0);                          // returns 15 -> [[15, 18], [21, 24]]
     *
     * ShortMatrix weighted = a.zipWith(b, c, (x, y, z) -> (short) (x * 2 + y * 3 + z * 5));
     * weighted.get(0, 0);                     // returns 62 -> [[62, 72], [82, 92]]
     *
     * ShortMatrix wrongShape = ShortMatrix.wrap(new short[][] {{1, 2, 3}});
     * a.zipWith(wrongShape, c, (x, y, z) -> x);                                  // throws IllegalArgumentException (different shapes)
     * a.zipWith(b, c, (Throwables.ShortTernaryOperator<RuntimeException>) null); // throws IllegalArgumentException (null function)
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
     * @see #zipWith(ShortMatrix, Throwables.ShortBinaryOperator)
     */
    public <E extends Exception> ShortMatrix zipWith(final ShortMatrix other, final ShortMatrix third, final Throwables.ShortTernaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        checkZipShape(other, third);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final short[][] rows = a;
        final short[][] arrayB = other.a;
        final short[][] arrayC = third.a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final short[][] result = new short[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Short.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final short[] row = rows[i];
                    final short[] otherRow = arrayB[i];
                    final short[] thirdRow = arrayC[i];
                    final short first = zipFunction.applyAsShort(row[fromCol], otherRow[fromCol], thirdRow[fromCol]);
                    final short[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, short[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsShort(row[j], otherRow[j], thirdRow[j]);
                    }
                }
            });
            return wrapResult(result, cols);
        }

        short[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final short[] row = rows[i];
            final short[] otherRow = arrayB[i];
            final short[] thirdRow = arrayC[i];
            final short first = zipFunction.applyAsShort(row[0], otherRow[0], thirdRow[0]);
            if (result == null) {
                result = new short[rowCount][];
            }

            final short[] resultRow = new short[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = zipFunction.applyAsShort(row[j], otherRow[j], thirdRow[j]);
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.mainDiagonalStream().toArray();  // returns [1, 5, 9]
     * matrix.mainDiagonalStream().sum();      // returns 15
     *
     * ShortMatrix.empty().mainDiagonalStream().count(); // returns 0 (empty stream)
     * ShortMatrix rectangular = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.mainDiagonalStream().toArray(); // returns [1, 5]
     * }</pre>
     *
     * @return a stream of {@code min(rowCount, columnCount)} elements, empty if either dimension is zero
     * @see #mainDiagonalCopy()
     * @see #mainDiagonalPoints()
     */
    @Override
    public ShortStream mainDiagonalStream() {
        return isEmpty() ? ShortStream.empty() : lineStream(a, diagonalLength(), 0, 1);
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.antiDiagonalStream().toArray();  // returns [3, 5, 7]
     * matrix.antiDiagonalStream().sum();      // returns 15
     *
     * ShortMatrix.empty().antiDiagonalStream().count(); // returns 0 (empty stream)
     * ShortMatrix rectangular = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.antiDiagonalStream().toArray(); // returns [3, 5]
     * }</pre>
     *
     * @return a stream of {@code min(rowCount, columnCount)} elements, empty if either dimension is zero
     * @see #antiDiagonalCopy()
     * @see #antiDiagonalPoints()
     */
    @Override
    public ShortStream antiDiagonalStream() {
        return isEmpty() ? ShortStream.empty() : lineStream(a, diagonalLength(), columnCount - 1, -1);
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
    private static ShortStream lineStream(final short[][] backingRows, final int end, final int firstColumn, final int columnStep) {
        return ShortStream.of(new RowsBackedShortIterator(backingRows) {
            private int cursor;

            private int columnAt(final int row) {
                return firstColumn + row * columnStep;
            }

            @Override
            public boolean hasNext() {
                return cursor < end;
            }

            @Override
            public short nextShort() throws NoSuchElementException {
                if (cursor >= end) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int row = cursor++;
                final short value = rows[row][columnAt(row)];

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
            public short[] toArray() {
                final short[] result = new short[end - cursor];
                final short[][] data = rows;

                for (int i = 0, row = cursor; row < end; i++, row++) {
                    result[i] = data[row][columnAt(row)];
                }

                cursor = end;
                rows = null;
                return result;
            }

            @Override
            public ShortList toList() {
                return ShortList.of(toArray());
            }
        });
    }

    /**
     * Returns a stream of all elements in row-major order.
     * The stream visits rows from top to bottom and reads each row from left to right.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     *
     * <p>Calling {@code toArray()} or {@code toShortList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.
     * The boxed {@code toList()} collects values incrementally and does not perform this size check.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * matrix.rowMajorStream().toArray();    // returns [1, 2, 3, 4]
     * matrix.rowMajorStream().sum();        // returns 10
     *
     * ShortMatrix.empty().rowMajorStream().count();               // returns 0 (empty stream)
     * ShortMatrix.wrap(new short[][] {{7}}).rowMajorStream().sum(); // returns 7 (single element)
     * }</pre>
     *
     * @return a stream of the elements, empty if the matrix is empty
     * @see #rowMajorStream(int, int)
     * @see #rowStreams()
     * @see #rowMajorPoints()
     */
    @Override
    public ShortStream rowMajorStream() {
        return rowMajorStream(0, rowCount);
    }

    /**
     * Returns a stream of elements from the rows in {@code [fromRowIndex, toRowIndex)} in row-major order.
     * The stream visits rows from top to bottom and reads each row from left to right.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     *
     * <p>Calling {@code toArray()} or {@code toShortList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.
     * The boxed {@code toList()} collects values incrementally and does not perform this size check.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}, {5, 6}});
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
    public ShortStream rowMajorStream(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex || isEmpty()) {
            return ShortStream.empty();
        }

        return ShortStream.of(rowMajorIterator(a, fromRowIndex, toRowIndex, columnCount));
    }

    /**
     * Creates a static-factory row-major iterator so the stream never retains {@code ShortMatrix.this}
     * and releases the backing row array once exhausted.
     *
     * @param backingRows the matrix's backing rows
     * @param fromRowIndex the starting row index (inclusive)
     * @param toRowIndex the ending row index (exclusive)
     * @param columnCount the positive number of columns per row
     * @return an iterator traversing {@code [fromRowIndex, toRowIndex)} in row-major order
     */
    private static ShortIteratorEx rowMajorIterator(final short[][] backingRows, final int fromRowIndex, final int toRowIndex, final int columnCount) {
        return new RowsBackedShortIterator(backingRows) {
            private int i = fromRowIndex;
            private int j = 0;

            @Override
            public boolean hasNext() {
                return i < toRowIndex;
            }

            /**
             * {@inheritDoc}
             *
             * @throws NoSuchElementException if no elements remain in this iterator
             */
            @Override
            public short nextShort() throws NoSuchElementException {
                if (i >= toRowIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final short result = rows[i][j++];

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
             * {@inheritDoc}
             *
             * @throws IllegalStateException if the number of remaining elements exceeds {@link Integer#MAX_VALUE};
             *         no elements are consumed
             */
            @Override
            public short[] toArray() throws IllegalStateException {
                // count() is terminal and consumes the iterator, so sizing must not call it.
                final int len = toArrayLength(remainingCount());
                final short[] result = len == 0 ? new short[0] : copyRowMajor(rows, i, j, len);
                i = toRowIndex;
                j = 0;
                rows = null;
                return result;
            }

            private long remainingCount() {
                return (long) (toRowIndex - i) * columnCount - j;
            }

            @Override
            public ShortList toList() {
                return ShortList.of(toArray());
            }
        };
    }

    /**
     * Returns a stream of all elements in column-major order.
     * The stream visits columns from left to right and reads each column from top to bottom.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     *
     * <p>Calling {@code toArray()} or {@code toShortList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.
     * The boxed {@code toList()} collects values incrementally and does not perform this size check.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * matrix.columnMajorStream().toArray();      // returns [1, 3, 2, 4] (column-major)
     * matrix.columnMajorStream().sum();          // returns 10
     *
     * ShortMatrix.empty().columnMajorStream().count();               // returns 0 (empty stream)
     * ShortMatrix.wrap(new short[][] {{7}}).columnMajorStream().sum(); // returns 7 (single element)
     * }</pre>
     *
     * @return a stream of the elements, empty if the matrix is empty
     * @see #columnMajorStream(int, int)
     * @see #columnStreams()
     * @see #columnMajorPoints()
     */
    @Override
    public ShortStream columnMajorStream() {
        return columnMajorStream(0, columnCount);
    }

    /**
     * Returns a stream of elements from the columns in {@code [fromColumnIndex, toColumnIndex)} in column-major order.
     * The stream visits columns from left to right and reads each column from top to bottom.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     *
     * <p>Calling {@code toArray()} or {@code toShortList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.
     * The boxed {@code toList()} collects values incrementally and does not perform this size check.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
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
    public ShortStream columnMajorStream(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex || isEmpty()) {
            return ShortStream.empty();
        }

        return ShortStream.of(columnMajorIterator(a, rowCount, fromColumnIndex, toColumnIndex));
    }

    /**
     * Creates a static-factory column-major iterator so the stream never retains {@code ShortMatrix.this}
     * and releases the backing row array once exhausted.
     *
     * @param backingRows the matrix's backing rows
     * @param rowCount the positive number of rows
     * @param fromColumnIndex the starting column index (inclusive)
     * @param toColumnIndex the ending column index (exclusive)
     * @return an iterator traversing {@code [fromColumnIndex, toColumnIndex)} in column-major order
     */
    private static ShortIteratorEx columnMajorIterator(final short[][] backingRows, final int rowCount, final int fromColumnIndex, final int toColumnIndex) {
        return new RowsBackedShortIterator(backingRows) {
            private int i = 0;
            private int j = fromColumnIndex;

            @Override
            public boolean hasNext() {
                return j < toColumnIndex;
            }

            /**
             * {@inheritDoc}
             *
             * @throws NoSuchElementException if no elements remain in this iterator
             */
            @Override
            public short nextShort() throws NoSuchElementException {
                if (j >= toColumnIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final short result = rows[i++][j];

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
             * {@inheritDoc}
             *
             * @throws IllegalStateException if the number of remaining elements exceeds {@link Integer#MAX_VALUE};
             *         no elements are consumed
             */
            @Override
            public short[] toArray() throws IllegalStateException {
                // count() is terminal and consumes the iterator, so sizing must not call it.
                final int len = toArrayLength(remainingCount());
                final short[] c = new short[len];

                if (len == 0) {
                    return c;
                }

                final short[][] backing = rows;
                int k = 0;
                int row = i;
                int col = j;

                // Drain any partially consumed leading column first so all remaining columns are full-height.
                if (row > 0) {
                    for (; row < rowCount; row++) {
                        c[k++] = backing[row][col];
                    }

                    col++;
                }

                final int fullCols = toColumnIndex - col;

                if (rowCount == 1) {
                    System.arraycopy(backing[0], col, c, k, fullCols);
                } else if (shouldTileTranspose(rowCount, fullCols)) {
                    // Tile columns outer and rows inner with cc outer / r inner inside each tile so
                    // writes to c are contiguous (stride 1, avoiding 4K L1D set-conflict thrashing on
                    // power-of-2 rowCounts) while the 32 active source row slices stay L1-resident.
                    for (int c0 = col; c0 < toColumnIndex;) {
                        final int cMax = toColumnIndex - c0 > TRANSPOSE_TILE_SIZE ? c0 + TRANSPOSE_TILE_SIZE : toColumnIndex;

                        for (int r0 = 0; r0 < rowCount;) {
                            final int rMax = rowCount - r0 > TRANSPOSE_TILE_SIZE ? r0 + TRANSPOSE_TILE_SIZE : rowCount;

                            for (int cc = c0; cc < cMax; cc++) {
                                int dst = k + (cc - c0) * rowCount + r0;

                                for (int r = r0; r < rMax; r++) {
                                    c[dst++] = backing[r][cc];
                                }
                            }

                            r0 = rMax;
                        }

                        k += (cMax - c0) * rowCount;
                        c0 = cMax;
                    }
                } else {
                    for (int cc = col; cc < toColumnIndex; cc++) {
                        for (int r = 0; r < rowCount; r++) {
                            c[k++] = backing[r][cc];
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
            public ShortList toList() {
                return ShortList.of(toArray());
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}, {5, 6}});
     * matrix.rowStreams().count();            // returns 3 (one stream per row)
     * matrix.rowStreams()
     *     .mapToInt(row -> row.sum())
     *     .toArray();                         // returns [3, 7, 11]
     *
     * ShortMatrix.empty().rowStreams().count();                    // returns 0 (no rows)
     * ShortMatrix.wrap(new short[][] {{7, 8}}).rowStreams().count(); // returns 1 (single row)
     * }</pre>
     *
     * @return one stream per row, with empty inner streams when there are no columns
     * @see #rowMajorStream(int, int)
     * @see #rowStreams(int, int)
     * @see #rowPoints()
     */
    @Override
    public Stream<ShortStream> rowStreams() {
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}, {5, 6}});
     * matrix.rowStreams(1, 3).count();        // returns 2 (rows 1 and 2)
     * matrix.rowStreams(0, 2)
     *     .mapToInt(row -> row.max().orElse((short) 0))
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
    public Stream<ShortStream> rowStreams(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex) {
            return Stream.empty();
        }

        if (columnCount == 0) {
            return emptyInnerStreams(toRowIndex - fromRowIndex, ShortStream::empty);
        }

        return IndexedStreamIterator.stream(a, fromRowIndex, toRowIndex, (rows, index) -> ShortStream.of(rows[index]));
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.columnStreams().count();         // returns 3 (one stream per column)
     * matrix.columnStreams()
     *     .mapToInt(col -> col.sum())
     *     .toArray();                         // returns [5, 7, 9]
     *
     * ShortMatrix.empty().columnStreams().count();                      // returns 0 (no columns)
     * ShortMatrix.wrap(new short[][] {{7}, {8}}).columnStreams().count(); // returns 1 (single column)
     * }</pre>
     *
     * @return one stream per column, with empty inner streams when there are no rows
     * @see #columnMajorStream(int, int)
     * @see #columnStreams(int, int)
     * @see #columnPoints()
     */
    @Override
    public Stream<ShortStream> columnStreams() {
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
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
    public Stream<ShortStream> columnStreams(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex) {
            return Stream.empty();
        }

        if (rowCount == 0) {
            return emptyInnerStreams(toColumnIndex - fromColumnIndex, ShortStream::empty);
        }

        return IndexedStreamIterator.stream(a, fromColumnIndex, toColumnIndex, (rows, index) -> lineStream(rows, rows.length, index, 0));
    }

    /**
     * Narrows an {@code int} value to {@code short} without overflow.
     *
     * @param value the value to narrow
     * @return the value as a {@code short}
     * @throws ArithmeticException if {@code value} is less than {@link Short#MIN_VALUE}
     *         or greater than {@link Short#MAX_VALUE}
     */
    private static short toShortExact(final int value) throws ArithmeticException {
        if ((short) value != value) {
            throw new ArithmeticException("short overflow: " + value);
        }

        return (short) value;
    }

    /**
     * Narrows a {@code long} value to {@code short} without overflow.
     *
     * @param value the value to narrow
     * @return the value as a {@code short}
     * @throws ArithmeticException if {@code value} is less than {@link Short#MIN_VALUE}
     *         or greater than {@link Short#MAX_VALUE}
     */
    private static short toShortExact(final long value) throws ArithmeticException {
        if ((short) value != value) {
            throw new ArithmeticException("short overflow: " + value);
        }

        return (short) value;
    }

    /**
     * Returns the in-memory byte width of one {@code short} cell ({@link Short#BYTES}).
     *
     * @return {@link Short#BYTES}
     */
    @Override
    int elementBytes() {
        return Short.BYTES;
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
    int length(final short[] row) {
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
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
     * ShortMatrix.empty().forEach(emptySum::addAndGet);
     * emptySum.get();                                                    // 0 (no elements visited)
     * matrix.forEach((Throwables.ShortConsumer<RuntimeException>) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception the action may throw
     * @param action the action to perform for each cell
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a cell
     * @see #forEach(int, int, int, int, Throwables.ShortConsumer)
     * @see #map(Throwables.ShortUnaryOperator)
     * @see #updateAll(Throwables.ShortUnaryOperator)
     */
    public <E extends Exception> void forEach(final Throwables.ShortConsumer<E> action) throws IllegalArgumentException, E {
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     *
     * java.util.concurrent.atomic.AtomicInteger center = new java.util.concurrent.atomic.AtomicInteger();
     * matrix.forEach(1, 2, 1, 2, center::set);
     * int centerValue = center.get();          // 5 (center element only)
     *
     * java.util.concurrent.atomic.AtomicInteger subSum = new java.util.concurrent.atomic.AtomicInteger();
     * matrix.forEach(0, 2, 1, 3, subSum::addAndGet);
     * int selectedSum = subSum.get();          // 16 (2 + 3 + 5 + 6)
     *
     * matrix.forEach(0, 5, 0, 3, value -> { });                                      // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * matrix.forEach(0, 2, 0, 2, (Throwables.ShortConsumer<RuntimeException>) null); // throws IllegalArgumentException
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
     * @see #forEach(Throwables.ShortConsumer)
     */
    public <E extends Exception> void forEach(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex,
            final Throwables.ShortConsumer<E> action) throws IndexOutOfBoundsException, IllegalArgumentException, E {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);
        N.checkArgNotNull(action, cs.action);

        if (fromRowIndex == toRowIndex || fromColumnIndex == toColumnIndex) {
            return;
        }

        if (Matrices.shouldRunInParallel(this, ((long) (toRowIndex - fromRowIndex)) * (toColumnIndex - fromColumnIndex))) {
            Matrices.forEachCallbackBlock(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, Short.BYTES, 1, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final short[] currentRow = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        action.accept(currentRow[j]);
                    }
                }
            });
        } else {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final short[] currentRow = a[i];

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
     * ShortMatrix matrix1 = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * ShortMatrix matrix2 = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * boolean sameHash = matrix1.hashCode() == matrix2.hashCode(); // true (equal content)
     *
     * ShortMatrix different = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 5}});
     * boolean sameHashForDifferentContent = matrix1.hashCode() == different.hashCode(); // false for these values
     * ShortMatrix.empty().hashCode();                                                   // returns a stable hash for the empty matrix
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

        for (final short[] row : a) {
            result = 31 * result + java.util.Arrays.hashCode(row);
        }

        return result;
    }

    /**
     * Compares this matrix with the specified object by type, shape and cell values.
     * Only another {@code ShortMatrix} with the same dimensions and equal corresponding cells
     * can be equal to this matrix. Both dimensions matter even when the matrices are empty.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix m1 = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * ShortMatrix m2 = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * m1.equals(m2);                          // returns true (same shape and elements)
     *
     * ShortMatrix m3 = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 5}});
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

        if (obj instanceof final ShortMatrix another) {
            if (rowCount != another.rowCount || columnCount != another.columnCount) {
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * matrix.toString();                      // returns "[[1, 2], [3, 4]]"
     *
     * ShortMatrix single = ShortMatrix.wrap(new short[][] {{7}});
     * single.toString();                     // returns "[[7]]"
     * ShortMatrix.empty().toString();        // returns "[]"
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
    private abstract static class RowsBackedShortIterator extends ShortIteratorEx {
        /** The backing rows, or {@code null} once the iterator no longer needs them. */
        short[][] rows;

        RowsBackedShortIterator(final short[][] rows) {
            this.rows = rows;
        }
    }
}
