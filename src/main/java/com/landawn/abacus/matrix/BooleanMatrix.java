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
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;
import java.util.random.RandomGenerator;

import com.landawn.abacus.util.Arrays;
import com.landawn.abacus.util.BooleanList;
import com.landawn.abacus.util.InternalUtil;
import com.landawn.abacus.util.N;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.u.OptionalBoolean;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

/**
 * A mutable, rectangular matrix of {@code boolean} values with {@code boolean[][]} storage.
 *
 * <h2>Storage and shape</h2>
 *
 * <p>The constructor and {@link #wrap(boolean[]...)} require distinct, non-null rows of equal
 * length. They copy the outer array and share the rows. Cell changes are visible in both
 * directions. Replacing a row in the caller's outer array leaves the matrix unchanged.
 * {@link #copyOf(boolean[]...)} copies each row separately, even when a row appears more than once.</p>
 *
 * <p>Row and column indexes start at zero. Row and column ranges include the start and
 * exclude the end. {@link #rowView(int)} shares a row with the matrix.
 * {@link #rowCopy(int)} and {@link #columnCopy(int)} return independent arrays.</p>
 *
 * <p>{@link #resize(int, int)} and {@link #reshapeAndPad(int, int)} fill new cells with
 * {@code false}. {@link #reshape(int, int)} preserves the cell count.
 * Neighbor lookups such as {@link #valueAbove(int, int)} return {@link OptionalBoolean}.</p>
 *
 * <p>Maps and conversions allocate independent rows and preserve both dimensions, including
 * {@code 0 x N} and {@code N x 0}. A {@code 0 x 0} primitive result uses the result type's
 * shared empty instance, such as {@link #empty()} for this type.</p>
 *
 * <h2>Logic and reductions</h2>
 *
 * <p>{@link #and(BooleanMatrix)}, {@link #or(BooleanMatrix)} and {@link #xor(BooleanMatrix)}
 * combine corresponding cells of equally shaped matrices. {@link #not()} inverts each cell.
 * These operations leave their inputs unchanged.</p>
 *
 * <p>{@link #countTrue()} counts the true cells. On any empty shape, {@link #allTrue()} and
 * {@link #noneTrue()} both return {@code true}, and {@link #anyTrue()} returns {@code false}.
 * {@link #rowMajorStream()} visits boxed values in row order. Use
 * {@link #rowStreams()} and {@link #columnStreams()} for per-row and per-column reductions.</p>
 *
 * <h2>Conversions</h2>
 *
 * <p>{@link #boxed()} returns a {@code Matrix<Boolean>}. {@link #unbox(Matrix)} converts
 * {@code null} cells to {@code false}. {@link #mapToObj(Throwables.BooleanFunction, Class)}
 * maps cells to a reference type. Both {@code boxed()} and {@code mapToObj} retain the
 * result element type even for an empty matrix.</p>
 *
 * <p>{@link #toIntMatrix()} converts {@code false} to {@code 0} and {@code true} to {@code 1}
 * without boxing. Convert the resulting {@link IntMatrix} to obtain a wider numeric type.</p>
 *
 * <h2>Example</h2>
 *
 * <pre>{@code
 * BooleanMatrix enabled = BooleanMatrix.wrap(new boolean[] { true, true, false });
 * BooleanMatrix visible = BooleanMatrix.wrap(new boolean[] { true, false, true });
 * BooleanMatrix selected = enabled.and(visible);
 * assert selected.countTrue() == 1;
 * assert selected.toIntMatrix().get(0, 0) == 1;
 * }</pre>
 *
 * @see AbstractMatrix
 * @see Matrices
 * @see Matrix
 * @see ByteMatrix
 * @see CharMatrix
 * @see ShortMatrix
 * @see IntMatrix
 * @see LongMatrix
 * @see FloatMatrix
 * @see DoubleMatrix
 */
public final class BooleanMatrix extends AbstractMatrix<boolean[], BooleanList, Stream<Boolean>, Stream<Stream<Boolean>>, BooleanMatrix> {

    /** The shared {@code 0 x 0} boolean matrix returned by {@link #empty()} and operations that produce a {@code 0 x 0} result. */
    private static final BooleanMatrix EMPTY_BOOLEAN_MATRIX = new BooleanMatrix(new boolean[0][0]);

    /**
     * How many cells a cell-by-cell scan reads per unit of the work estimate passed to
     * {@link Matrices#shouldRunInParallel(AbstractMatrix, long)}. This covers {@link #countTrue()}, and {@link #allTrue()} and
     * {@link #anyTrue()} on rows shorter than {@link #MIN_VECTOR_SCAN_LENGTH}. Under {@link ParallelMode#AUTO} these scans run in
     * parallel from 64 x {@code MIN_COUNT_FOR_PARALLEL} (524,288) cells.
     */
    private static final int COUNT_TRUE_CELLS_PER_WORK_UNIT = 64;

    /** The shortest range that {@link #containsValue(boolean[], int, int, boolean)} compares with a bulk array operation. */
    private static final int MIN_VECTOR_SCAN_LENGTH = 32;

    /**
     * The counterpart of {@link #COUNT_TRUE_CELLS_PER_WORK_UNIT} for {@link #allTrue()} and {@link #anyTrue()} on rows of at least
     * {@link #MIN_VECTOR_SCAN_LENGTH} cells: the bulk comparison is so fast that a parallel scan pays off from about 2,000,000 cells.
     */
    private static final int VECTOR_SCAN_CELLS_PER_WORK_UNIT = 256;

    /**
     * Constructs a matrix that shares the supplied row arrays.
     * The constructor copies the outer array. Replacing a row in {@code a} leaves the matrix
     * unchanged. Changes to a shared row are visible to both the caller and the matrix.
     * Use {@link #copyOf(boolean[]...)} for independent rows.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * boolean[][] data = {{true, false, true}, {false, true, false}};
     * BooleanMatrix matrix = new BooleanMatrix(data);
     * matrix.rowCount();               // returns 2
     * matrix.columnCount();            // returns 3
     * data[0][0] = false;              // also mutates the matrix through the shared first row
     * matrix.get(0, 0);                // returns false
     *
     * new BooleanMatrix(null);                                    // throws IllegalArgumentException
     * new BooleanMatrix(new boolean[0][0]).columnCount();         // returns 0
     * new BooleanMatrix(new boolean[][] {{true}, {true, false}}); // throws IllegalArgumentException (jagged rows)
     * }</pre>
     *
     * @param a the rectangular array of distinct rows to share
     * @throws IllegalArgumentException if {@code a} or any row is {@code null}, the rows have different lengths,
     *         or two positions reference the same row array
     * @see #wrap(boolean[]...)
     */
    public BooleanMatrix(final boolean[][] a) throws IllegalArgumentException {
        super(a, boolean.class);
    }

    /**
     * Constructs a matrix with an explicit column count, including a matrix with no rows.
     *
     * @param a the rectangular, non-null array of distinct, non-null row arrays
     * @param columnCount the non-negative logical column count
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code columnCount} is negative,
     *         if a row is {@code null} or its length differs from {@code columnCount}, or if two rows are the same array
     */
    BooleanMatrix(final boolean[][] a, final int columnCount) throws IllegalArgumentException {
        super(a, boolean.class, columnCount);
    }

    /**
     * Constructs a matrix, optionally trusting library-allocated storage.
     *
     * @param a the rectangular, non-null array of non-null row arrays
     * @param columnCount the non-negative logical column count
     * @param rowsAreKnownDistinct {@code true} only when {@code a} and every row in {@code a} are freshly allocated
     *        by this library (retaining {@code a} directly and trusting non-null, rectangular, identity-distinct rows)
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code columnCount} is negative, or,
     *         when {@code rowsAreKnownDistinct} is {@code false}, if a row is {@code null}, its length differs
     *         from {@code columnCount}, or two rows are the same array
     */
    private BooleanMatrix(final boolean[][] a, final int columnCount, final boolean rowsAreKnownDistinct) throws IllegalArgumentException {
        super(a, boolean.class, columnCount, rowsAreKnownDistinct);
    }

    /**
     * Wraps a library-owned derived result array without re-cloning or re-scanning rows.
     *
     * @param a a freshly allocated outer array of freshly allocated, non-null, rectangular, identity-distinct rows
     *        owned exclusively by this library
     * @param columnCount the non-negative logical column count matching every row's length
     * @return the shared empty matrix for a {@code 0 x 0} result, otherwise a new matrix retaining {@code a}
     * @throws IllegalArgumentException if {@code a} is {@code null} or {@code columnCount} is negative
     */
    static BooleanMatrix wrapResult(final boolean[][] a, final int columnCount) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        // Every wrapResult(...) call site passes a freshly allocated outer array and freshly allocated rectangular
        // rows owned exclusively by this library, so outer-array cloning, per-row validation, and the duplicate-row
        // scan can be skipped.
        return a.length == 0 && columnCount == 0 ? EMPTY_BOOLEAN_MATRIX : new BooleanMatrix(a, columnCount, true);
    }

    /** Returns a zero-filled result for a validated shape, sharing only the 0 x 0 singleton. */
    static BooleanMatrix newBlankResult(final int rowCount, final int columnCount) {
        return rowCount == 0 && columnCount == 0 ? EMPTY_BOOLEAN_MATRIX : wrapResult(newRows(rowCount, columnCount), columnCount);
    }

    /**
     * Allocates a validated shape one row at a time. This avoids the cost of a
     * multidimensional allocation on tall matrices and keeps zero-length rows distinct.
     */
    static boolean[][] newRows(final int rowCount, final int columnCount) {
        final boolean[][] rows = new boolean[rowCount][];
        for (int i = 0; i < rowCount; i++) {
            rows[i] = new boolean[columnCount];
        }
        return rows;
    }

    /**
     * Returns the shared {@code 0 x 0} matrix.
     * A matrix with only one zero dimension is also empty and retains its other dimension.
     *
     * <p>Java arrays with no rows carry no column count. Wrapping or copying
     * {@code new boolean[0][n]} yields this singleton. To create a {@code 0 x n} matrix,
     * use {@code BooleanMatrix.empty().resize(0, n)}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.empty();
     * matrix.rowCount();          // returns 0
     * matrix.columnCount();       // returns 0
     * matrix.isEmpty();           // returns true
     * matrix.countTrue();         // returns 0
     *
     * boolean sameSingleton = BooleanMatrix.empty() == BooleanMatrix.empty(); // true (shared singleton)
     * matrix.get(0, 0);                                                       // throws ArrayIndexOutOfBoundsException (no elements)
     * }</pre>
     *
     * @return the shared {@code 0 x 0} matrix
     * @see #isEmpty()
     */
    public static BooleanMatrix empty() {
        return EMPTY_BOOLEAN_MATRIX;
    }

    /**
     * Wraps the supplied rows in a matrix.
     * The outer array is copied. Replacing a row in {@code a} leaves the matrix unchanged.
     * Changes to a shared row are visible to both the caller and the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * matrix.get(0, 1);                               // returns false
     * matrix.get(1, 0);                               // returns false
     * matrix.rowCount();                              // returns 2
     *
     * BooleanMatrix.wrap((boolean[][]) null);                      // throws IllegalArgumentException
     * BooleanMatrix.wrap().isEmpty();                              // returns true (no rows -> empty singleton)
     * BooleanMatrix.wrap(new boolean[][] {{true}, {true, false}}); // throws IllegalArgumentException (jagged rows)
     * }</pre>
     *
     * @param a the rectangular array of distinct rows to share
     * @return a matrix sharing the supplied rows, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null}, the rows have different lengths,
     *         or two positions reference the same row array
     * @see #copyOf(boolean[]...)
     */
    public static BooleanMatrix wrap(final boolean[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);
        return a.length == 0 ? EMPTY_BOOLEAN_MATRIX : new BooleanMatrix(a);
    }

    /**
     * Copies the supplied rows into a matrix with independent storage.
     * Each row is copied separately, so the same input array can appear in multiple positions.
     * Changing a cell in the input or the matrix leaves the other unchanged.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * boolean[][] data = {{true, false}, {false, true}};
     * BooleanMatrix matrix = BooleanMatrix.copyOf(data);
     * data[0][0] = false;
     * matrix.get(0, 0);                       // returns true (copy is independent)
     *
     * BooleanMatrix.copyOf((boolean[][]) null);                      // throws IllegalArgumentException
     * BooleanMatrix.copyOf(new boolean[][] {{true, false}, {true}}); // throws IllegalArgumentException (non-rectangular)
     * }</pre>
     *
     * @param a the rectangular array of rows to copy
     * @return a matrix with independent copies of the rows, or {@link #empty()} if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} or any row is {@code null} or the rows have different lengths
     * @see #wrap(boolean[]...)
     * @see #copy()
     */
    public static BooleanMatrix copyOf(final boolean[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_BOOLEAN_MATRIX;
        }

        final boolean[][] rows = snapshotRectangularRows(a);
        final int columnCount = rows[0].length;

        for (int i = 0; i < rows.length; i++) {
            rows[i] = columnCount == 0 ? new boolean[0] : rows[i].clone();
        }

        return wrapResult(rows, columnCount);
    }

    /**
     * Creates a {@code 1 x columnCount} matrix of random {@code boolean} values.
     * Both boolean values are equally likely.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.randomRow(5);
     * matrix.rowCount();          // returns 1
     * matrix.columnCount();       // returns 5 (each cell a random boolean)
     *
     * BooleanMatrix.randomRow(0).columnCount();   // returns 0 (empty row)
     * BooleanMatrix.randomRow(0).rowCount();      // returns 1
     * BooleanMatrix.randomRow(-1);                // throws IllegalArgumentException (negative columnCount)
     * }</pre>
     *
     * @param columnCount the non-negative number of columns
     * @return a matrix of shape {@code 1 x columnCount}, including {@code 1 x 0} when the row is empty
     * @throws IllegalArgumentException if {@code columnCount} is negative
     * @see #randomRow(int, RandomGenerator)
     * @see #random(int, int)
     */
    public static BooleanMatrix randomRow(final int columnCount) throws IllegalArgumentException {
        return random(1, columnCount);
    }

    /**
     * Creates a {@code 1 x columnCount} matrix of random {@code boolean} values using the supplied generator.
     * With a uniform generator, both boolean values are equally likely.
     *
     * <p>Each cell uses one call to {@link RandomGenerator#nextBoolean()}
     * from left to right.
     * An empty matrix consumes no random values. Use a deterministically seeded generator
     * for reproducible results.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix a = BooleanMatrix.randomRow(4, new java.util.Random(42));
     * BooleanMatrix b = BooleanMatrix.randomRow(4, new java.util.Random(42));
     * a.equals(b);   // returns true (same seed produces identical rows)
     *
     * BooleanMatrix.randomRow(0, new java.util.Random(42)).columnCount(); // returns 0
     * BooleanMatrix.randomRow(-1, new java.util.Random(42));              // throws IllegalArgumentException
     * BooleanMatrix.randomRow(4, null);                                   // throws IllegalArgumentException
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
    public static BooleanMatrix randomRow(final int columnCount, final RandomGenerator randomGenerator) throws IllegalArgumentException, RuntimeException {
        return random(1, columnCount, randomGenerator);
    }

    /**
     * Creates a {@code rowCount x columnCount} matrix of random {@code boolean} values.
     * Both boolean values are equally likely.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.random(2, 3);
     * matrix.rowCount();          // returns 2
     * matrix.columnCount();       // returns 3 (each cell a random boolean)
     *
     * BooleanMatrix.random(0, 0).isEmpty();        // returns true
     * BooleanMatrix.random(0, 3).columnCount();    // returns 3 (shape is preserved)
     * BooleanMatrix.random(3, 0).columnCount();    // returns 0
     * BooleanMatrix.random(-1, 3);                 // throws IllegalArgumentException (negative rowCount)
     * BooleanMatrix.random(2, -1);                 // throws IllegalArgumentException (negative columnCount)
     * }</pre>
     *
     * @param rowCount the non-negative number of rows
     * @param columnCount the non-negative number of columns
     * @return a matrix of shape {@code rowCount x columnCount}, or {@link #empty()} when both dimensions are zero
     * @throws IllegalArgumentException if either dimension is negative
     * @see #random(int, int, RandomGenerator)
     * @see #randomRow(int)
     */
    public static BooleanMatrix random(final int rowCount, final int columnCount) throws IllegalArgumentException {
        checkNonNegativeShape(rowCount, columnCount);

        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        final boolean[][] a = new boolean[rowCount][];

        // Unpack 64 independent random bits per nextLong() call instead of invoking nextBoolean() per cell.
        final ThreadLocalRandom rng = ThreadLocalRandom.current();
        long bits = 0L;
        int remainingBits = 0;

        for (int i = 0; i < rowCount; i++) {
            final boolean[] row = new boolean[columnCount];
            int j = 0;

            while (remainingBits > 0 && j < columnCount) {
                row[j++] = (bits & 1L) != 0L;
                bits >>>= 1;
                remainingBits--;
            }

            final int limit = columnCount - 63;

            for (; j < limit; j += 64) {
                long word = rng.nextLong();

                for (int b = 0; b < 64; b++) {
                    row[j + b] = (word & 1L) != 0L;
                    word >>>= 1;
                }
            }

            if (j < columnCount) {
                bits = rng.nextLong();
                remainingBits = 64;

                while (j < columnCount) {
                    row[j++] = (bits & 1L) != 0L;
                    bits >>>= 1;
                    remainingBits--;
                }
            }

            a[i] = row;
        }

        return wrapResult(a, columnCount);
    }

    /**
     * Creates a {@code rowCount x columnCount} matrix of random {@code boolean} values using the supplied generator.
     * With a uniform generator, both boolean values are equally likely.
     *
     * <p>Each cell uses one call to {@link RandomGenerator#nextBoolean()}
     * in row-major order.
     * An empty matrix consumes no random values. Use a deterministically seeded generator
     * for reproducible results.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix a = BooleanMatrix.random(2, 3, new java.util.Random(42));
     * BooleanMatrix b = BooleanMatrix.random(2, 3, new java.util.Random(42));
     * a.equals(b);   // returns true (same seed produces identical matrices)
     *
     * BooleanMatrix.random(0, 3, new java.util.Random(42)).columnCount(); // returns 3 (shape preserved)
     * BooleanMatrix.random(-1, 3, new java.util.Random(42));              // throws IllegalArgumentException
     * BooleanMatrix.random(2, 3, null);                                   // throws IllegalArgumentException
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
    public static BooleanMatrix random(final int rowCount, final int columnCount, final RandomGenerator randomGenerator)
            throws IllegalArgumentException, RuntimeException {
        checkNonNegativeShape(rowCount, columnCount);
        N.checkArgNotNull(randomGenerator, cs.randomGenerator);

        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        // Draw cell (0, 0) before allocating the outer table and each row's first cell before
        // allocating that row, so a failing generator avoids wasting heap while preserving row-major order.
        final boolean firstValue = randomGenerator.nextBoolean();
        final boolean[][] a = new boolean[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final boolean firstCell = i == 0 ? firstValue : randomGenerator.nextBoolean();
            final boolean[] row = new boolean[columnCount];
            row[0] = firstCell;

            for (int j = 1; j < columnCount; j++) {
                row[j] = randomGenerator.nextBoolean();
            }

            a[i] = row;
        }

        return wrapResult(a, columnCount);
    }

    /**
     * Creates a square matrix by copying {@code mainDiagonal} onto the main diagonal.
     * The values run from top to bottom starting at the upper-left corner.
     * All other cells contain {@code false}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.ofMainDiagonal(new boolean[] {true, false, true});
     * // Resulting 3x3 matrix:
     * //   {true,  false, false},
     * //   {false, false, false},
     * //   {false, false, true}
     * matrix.get(0, 0);          // returns true
     * matrix.get(1, 1);          // returns false
     * matrix.get(2, 2);          // returns true
     * matrix.get(0, 2);          // returns false (off-diagonal)
     *
     * BooleanMatrix.ofMainDiagonal((boolean[]) null);             // throws IllegalArgumentException (null array)
     * BooleanMatrix.ofMainDiagonal(new boolean[0]).isEmpty();     // returns true
     * }</pre>
     *
     * @param mainDiagonal the values of the main diagonal, in row order
     * @return a square matrix of side length {@code mainDiagonal.length}, or {@link #empty()} for an empty array
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null}
     * @see #ofAntiDiagonal(boolean[])
     * @see #ofDiagonals(boolean[], boolean[])
     */
    public static BooleanMatrix ofMainDiagonal(final boolean[] mainDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(mainDiagonal, cs.mainDiagonal);

        return ofDiagonals(mainDiagonal, null);
    }

    /**
     * Creates a square matrix by copying {@code antiDiagonal} onto the anti-diagonal.
     * The values run from top to bottom starting at the upper-right corner.
     * All other cells contain {@code false}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.ofAntiDiagonal(new boolean[] {true, false, true});
     * // Resulting 3x3 matrix:
     * //   {false, false, true},
     * //   {false, false, false},
     * //   {true,  false, false}
     * matrix.get(0, 2);          // returns true
     * matrix.get(1, 1);          // returns false
     * matrix.get(2, 0);          // returns true
     * matrix.get(0, 0);          // returns false (off-anti-diagonal)
     *
     * BooleanMatrix.ofAntiDiagonal((boolean[]) null);             // throws IllegalArgumentException (null array)
     * BooleanMatrix.ofAntiDiagonal(new boolean[0]).isEmpty();     // returns true
     * }</pre>
     *
     * @param antiDiagonal the values of the anti-diagonal, in row order
     * @return a square matrix of side length {@code antiDiagonal.length}, or {@link #empty()} for an empty array
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null}
     * @see #ofMainDiagonal(boolean[])
     * @see #ofDiagonals(boolean[], boolean[])
     */
    public static BooleanMatrix ofAntiDiagonal(final boolean[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);

        return ofDiagonals(null, antiDiagonal);
    }

    /**
     * Creates a square matrix by copying each diagonal from top to bottom. The main diagonal
     * starts at the upper left and the anti-diagonal starts at the upper right. All other cells
     * contain {@code false}.
     *
     * <p>At least one array must be non-{@code null}. A {@code null} or empty array supplies
     * no values for that diagonal. If both arrays contain elements, they must have equal length
     * and the main diagonal takes precedence at the center of an odd-sized matrix.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.ofDiagonals(new boolean[] {true, true, true}, new boolean[] {true, false, true});
     * // Resulting 3x3 matrix (main diagonal takes precedence at center):
     * //   {true,  false, true},
     * //   {false, true,  false},
     * //   {true,  false, true}
     * matrix.get(0, 0);          // returns true  (main diagonal)
     * matrix.get(0, 2);          // returns true  (anti-diagonal)
     * matrix.get(1, 1);          // returns true  (main wins over anti-diagonal's false at center)
     *
     * BooleanMatrix.ofDiagonals(null, null);                                        // throws IllegalArgumentException (both null)
     * BooleanMatrix.ofDiagonals(new boolean[] {true}, new boolean[] {true, false}); // throws IllegalArgumentException (length mismatch)
     * }</pre>
     *
     * @param mainDiagonal the main diagonal values, or {@code null} to omit them
     * @param antiDiagonal the anti-diagonal values, or {@code null} to omit them
     * @return a square matrix whose side length is the number of values in either nonempty array,
     *         or {@link #empty()} if neither array contains values
     * @throws IllegalArgumentException if both arrays are {@code null} or two nonempty arrays have different lengths
     * @see #ofMainDiagonal(boolean[])
     * @see #ofAntiDiagonal(boolean[])
     */
    public static BooleanMatrix ofDiagonals(final boolean[] mainDiagonal, final boolean[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgument(mainDiagonal != null || antiDiagonal != null, "Both '{}' and '{}' cannot be null", cs.mainDiagonal, cs.antiDiagonal);

        final int mainLength = N.len(mainDiagonal);
        final int antiLength = N.len(antiDiagonal);
        N.checkArgument(mainLength == 0 || antiLength == 0 || mainLength == antiLength,
                "The lengths of 'mainDiagonal' and 'antiDiagonal' must be the same: mainDiagonal length={}, antiDiagonal length={}", mainLength, antiLength);

        final int len = Math.max(mainLength, antiLength);
        if (len == 0) {
            return EMPTY_BOOLEAN_MATRIX;
        }

        final boolean[][] result = new boolean[len][];
        for (int i = 0; i < len; i++) {
            final boolean[] row = new boolean[len];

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
     * Converts a {@code Matrix<Boolean>} to a primitive {@code BooleanMatrix}.
     * Each {@code null} cell becomes {@code false}. The conversion preserves both dimensions
     * and may run in parallel.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Boolean> boxed = Matrix.wrap(Boolean.class, new Boolean[][] {{true, false}, {null, true}});
     * BooleanMatrix primitive = BooleanMatrix.unbox(boxed);
     * primitive.get(0, 0);          // returns true
     * primitive.get(1, 0);          // returns false (null -> false)
     * primitive.get(1, 1);          // returns true
     *
     * BooleanMatrix.unbox(Matrix.empty(Boolean.class)).isEmpty();   // returns true
     * BooleanMatrix.unbox((Matrix<Boolean>) null);                   // throws IllegalArgumentException
     * }</pre>
     *
     * @param x the boxed matrix to convert
     * @return a matrix with the same shape as {@code x} and independent rows,
     *         or {@link #empty()} for a {@code 0 x 0} input
     * @throws IllegalArgumentException if {@code x} is {@code null}
     * @throws ClassCastException if an unchecked conversion left a non-null cell of a type other than {@code Boolean}
     * @see #boxed()
     */
    public static BooleanMatrix unbox(final Matrix<Boolean> x) throws IllegalArgumentException, ClassCastException {
        N.checkArgNotNull(x, cs.x);

        if (x.isEmpty()) {
            return newBlankResult(x.rowCount, x.columnCount);
        }

        // An unchecked cast can hide incompatible cells. Mapping checks each value as it
        // goes, allocates rows on demand and stops large parallel batches on failure.
        if (x.elementType != Boolean.class) {
            return x.mapToBoolean(value -> value != null && value);
        }

        final int rowCount = x.rowCount;
        final int columnCount = x.columnCount;
        final Boolean[][] rows = x.a;
        final boolean[][] result;

        if (Matrices.shouldRunInParallel(x, x.elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
            result = newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final Boolean[] sourceRow = rows[i];
                    final boolean[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        final Boolean value = sourceRow[j];
                        resultRow[j] = value != null && value;
                    }
                }
            });
        } else if (columnCount == 1) {
            result = new boolean[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                final Boolean value = rows[i][0];
                result[i] = new boolean[] { value != null && value };
            }
        } else {
            result = new boolean[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                final Boolean[] sourceRow = rows[i];
                final boolean[] resultRow = new boolean[columnCount];

                for (int j = 0; j < columnCount; j++) {
                    final Boolean value = sourceRow[j];
                    resultRow[j] = value != null && value;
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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * matrix.get(0, 0);          // returns true
     * matrix.get(0, 1);          // returns false
     *
     * matrix.get(2, 0);          // throws ArrayIndexOutOfBoundsException (row out of range)
     * matrix.get(0, 5);          // throws ArrayIndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return the element at {@code (rowIndex, columnIndex)}
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #get(Point)
     */
    public boolean get(final int rowIndex, final int columnIndex) throws ArrayIndexOutOfBoundsException { // NOSONAR
        return a[rowIndex][columnIndex];
    }

    /**
     * Returns the element at the specified point.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * matrix.get(Point.of(0, 0));          // returns true
     * matrix.get(Point.of(0, 1));          // returns false
     *
     * matrix.get(Point.of(5, 0));          // throws ArrayIndexOutOfBoundsException (out of range)
     * matrix.get((Point) null);            // throws IllegalArgumentException (null point)
     * }</pre>
     *
     * @param point the zero-based row and column indexes
     * @return the element at the specified point
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)}
     *         or {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #get(int, int)
     */
    public boolean get(final Point point) throws IllegalArgumentException, ArrayIndexOutOfBoundsException { // NOSONAR
        N.checkArgNotNull(point, cs.point);

        return a[point.rowIndex()][point.columnIndex()];
    }

    /**
     * Sets the element at {@code (rowIndex, columnIndex)} to {@code value}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * matrix.set(0, 1, true);
     * matrix.get(0, 1);          // returns true (was false)
     * matrix.set(1, 1, false);
     * matrix.get(1, 1);          // returns false (was true)
     *
     * matrix.set(2, 0, true);    // throws ArrayIndexOutOfBoundsException (row out of range)
     * matrix.set(0, 5, true);    // throws ArrayIndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @param value the value to store
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #set(Point, boolean)
     */
    public void set(final int rowIndex, final int columnIndex, final boolean value) throws ArrayIndexOutOfBoundsException {
        a[rowIndex][columnIndex] = value;
    }

    /**
     * Sets the element at the specified point to {@code value}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * matrix.set(Point.of(1, 0), true);
     * matrix.get(1, 0);          // returns true (was false)
     * matrix.set(Point.of(0, 0), false);
     * matrix.get(0, 0);          // returns false (was true)
     *
     * matrix.set(Point.of(5, 0), true);   // throws ArrayIndexOutOfBoundsException (out of range)
     * matrix.set((Point) null, true);     // throws IllegalArgumentException (null point)
     * }</pre>
     *
     * @param point the zero-based row and column indexes
     * @param value the value to store
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)}
     *         or {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #set(int, int, boolean)
     */
    public void set(final Point point, final boolean value) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        a[point.rowIndex()][point.columnIndex()] = value;
    }

    /**
     * Returns the element directly above the specified cell, if present.
     * The specified cell must be within the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * matrix.valueAbove(1, 0).get();       // returns true  (element at (0, 0))
     * matrix.valueAbove(1, 1).get();       // returns false (element at (0, 1))
     * matrix.valueAbove(0, 0).isEmpty();   // returns true  (no row above the top row)
     *
     * matrix.valueAbove(5, 0);             // throws IndexOutOfBoundsException (row out of range)
     * matrix.valueAbove(1, 9);             // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return an {@link OptionalBoolean} containing the value at {@code (rowIndex - 1, columnIndex)},
     *         or an empty result if the specified cell is on the top edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public OptionalBoolean valueAbove(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == 0 ? OptionalBoolean.empty() : OptionalBoolean.of(a[rowIndex - 1][columnIndex]);
    }

    /**
     * Returns the element directly below the specified cell, if present.
     * The specified cell must be within the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * matrix.valueBelow(0, 0).get();       // returns false (element at (1, 0))
     * matrix.valueBelow(0, 1).get();       // returns true  (element at (1, 1))
     * matrix.valueBelow(1, 0).isEmpty();   // returns true  (no row below the bottom row)
     *
     * matrix.valueBelow(5, 0);             // throws IndexOutOfBoundsException (row out of range)
     * matrix.valueBelow(0, 9);             // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return an {@link OptionalBoolean} containing the value at {@code (rowIndex + 1, columnIndex)},
     *         or an empty result if the specified cell is on the bottom edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public OptionalBoolean valueBelow(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == rowCount - 1 ? OptionalBoolean.empty() : OptionalBoolean.of(a[rowIndex + 1][columnIndex]);
    }

    /**
     * Returns the element directly to the left of the specified cell, if present.
     * The specified cell must be within the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * matrix.valueLeft(0, 1).get();        // returns true  (element at (0, 0))
     * matrix.valueLeft(1, 1).get();        // returns false (element at (1, 0))
     * matrix.valueLeft(0, 0).isEmpty();    // returns true  (no column to the left of column 0)
     *
     * matrix.valueLeft(5, 1);              // throws IndexOutOfBoundsException (row out of range)
     * matrix.valueLeft(0, 9);              // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return an {@link OptionalBoolean} containing the value at {@code (rowIndex, columnIndex - 1)},
     *         or an empty result if the specified cell is on the left edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public OptionalBoolean valueLeft(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == 0 ? OptionalBoolean.empty() : OptionalBoolean.of(a[rowIndex][columnIndex - 1]);
    }

    /**
     * Returns the element directly to the right of the specified cell, if present.
     * The specified cell must be within the matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * matrix.valueRight(0, 0).get();       // returns false (element at (0, 1))
     * matrix.valueRight(1, 0).get();       // returns true  (element at (1, 1))
     * matrix.valueRight(0, 1).isEmpty();   // returns true  (no column to the right of the last column)
     *
     * matrix.valueRight(5, 0);             // throws IndexOutOfBoundsException (row out of range)
     * matrix.valueRight(0, 9);             // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return an {@link OptionalBoolean} containing the value at {@code (rowIndex, columnIndex + 1)},
     *         or an empty result if the specified cell is on the right edge
     * @throws IndexOutOfBoundsException if {@code rowIndex} is outside {@code [0, rowCount)}
     *         or {@code columnIndex} is outside {@code [0, columnCount)}
     * @see #adjacent4Points(int, int)
     */
    public OptionalBoolean valueRight(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == columnCount - 1 ? OptionalBoolean.empty() : OptionalBoolean.of(a[rowIndex][columnIndex + 1]);
    }

    /**
     * Returns the live array backing the specified row.
     * Changes to the array are visible through the matrix and vice versa. After
     * {@link #flipVerticallyInPlace()}, the array backs the row at the reflected index.
     * Use {@link #rowCopy(int)} for an independent array.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false, false}, {false, true, false}});
     * boolean[] firstRow = matrix.rowView(0);   // returns [true, false, false] (live reference)
     * firstRow[0] = false;                      // mutates the matrix in place
     * matrix.get(0, 0);                         // returns false
     *
     * matrix.rowView(-1);   // throws IndexOutOfBoundsException (negative index)
     * matrix.rowView(2);    // throws IndexOutOfBoundsException (index >= rowCount)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @return the live row array of length {@code columnCount}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @see #rowCopy(int)
     * @see #unsafeBackingArray()
     */
    @Override
    public boolean[] rowView(final int rowIndex) throws IndexOutOfBoundsException {
        checkRowIndex(rowIndex);

        return a[rowIndex];
    }

    /**
     * Returns a copy of the specified row in left-to-right order.
     * Replacing an entry in the returned array leaves the matrix unchanged.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false, false}, {false, true, false}});
     * boolean[] firstRow = matrix.rowCopy(0);   // returns [true, false, false] (independent copy)
     * firstRow[0] = false;                      // does NOT affect the matrix
     * matrix.get(0, 0);                         // returns true (unchanged)
     *
     * matrix.rowCopy(-1);   // throws IndexOutOfBoundsException (negative index)
     * matrix.rowCopy(2);    // throws IndexOutOfBoundsException (index >= rowCount)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @return a new array of length {@code columnCount}, empty when there are no columns
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @see #rowView(int)
     * @see #columnCopy(int)
     */
    @Override
    public boolean[] rowCopy(final int rowIndex) throws IndexOutOfBoundsException {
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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false, false}, {false, true, false}});
     * boolean[] firstColumn = matrix.columnCopy(0);   // returns [true, false] (independent copy)
     * boolean[] secondColumn = matrix.columnCopy(1);  // returns [false, true]
     * firstColumn[0] = false;                         // does NOT affect the matrix
     * matrix.get(0, 0);                               // returns true (unchanged)
     *
     * matrix.columnCopy(-1);   // throws IndexOutOfBoundsException (negative index)
     * matrix.columnCopy(3);    // throws IndexOutOfBoundsException (index >= columnCount)
     * }</pre>
     *
     * @param columnIndex the column index (0-based)
     * @return a new array of length {@code rowCount}, empty when there are no rows
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @see #rowCopy(int)
     * @see #rowView(int)
     */
    @Override
    public boolean[] columnCopy(final int columnIndex) throws IndexOutOfBoundsException {
        checkColumnIndex(columnIndex);

        final boolean[] c = new boolean[rowCount];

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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false, false}, {false, true, false}});
     * matrix.setRow(0, new boolean[] {false, true, true});
     * matrix.get(0, 0);          // returns false
     * matrix.get(0, 1);          // returns true
     *
     * matrix.setRow(0, new boolean[] {true, false});      // throws IllegalArgumentException (length != columnCount)
     * matrix.setRow(5, new boolean[] {true, true, true}); // throws IndexOutOfBoundsException (row index out of bounds)
     * matrix.setRow(0, (boolean[]) null);                 // throws IllegalArgumentException (null row)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param row the values to copy, in an array of length {@code columnCount}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @throws IllegalArgumentException if {@code row} is {@code null} or {@code row.length != columnCount}
     * @see #rowCopy(int)
     */
    public void setRow(final int rowIndex, final boolean[] row) throws IndexOutOfBoundsException, IllegalArgumentException {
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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false, false}, {false, true, false}});
     * matrix.setColumn(0, new boolean[] {false, true});
     * matrix.get(0, 0);          // returns false
     * matrix.get(1, 0);          // returns true
     *
     * matrix.setColumn(0, new boolean[] {true});        // throws IllegalArgumentException (length != rowCount)
     * matrix.setColumn(5, new boolean[] {true, true});  // throws IndexOutOfBoundsException (column index out of bounds)
     * matrix.setColumn(0, (boolean[]) null);            // throws IllegalArgumentException (null column)
     * }</pre>
     *
     * @param columnIndex the column index (0-based)
     * @param column the values to copy, in an array of length {@code rowCount}
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @throws IllegalArgumentException if {@code column} is {@code null} or {@code column.length != rowCount}
     * @see #columnCopy(int)
     */
    public void setColumn(final int columnIndex, final boolean[] column) throws IndexOutOfBoundsException, IllegalArgumentException {
        checkColumnIndex(columnIndex);
        N.checkArgNotNull(column, cs.column);
        N.checkArgument(column.length == rowCount, MSG_COLUMN_LENGTH_MISMATCH, rowCount, column.length);

        // Backing rows are identity-distinct and have length columnCount, so `column` can alias at most one
        // row a[k] and only when rowCount == columnCount. The loop writes only index columnIndex in a[k],
        // so saving column[columnIndex] beforehand restores its original value in O(1) space.
        if (rowCount == columnCount) {
            final boolean saved = column[columnIndex];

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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false, true}, {false, true, false}});
     * matrix.updateRow(0, val -> !val);   // inverts all values in row 0
     * matrix.get(0, 0);                   // returns false (was true)
     * matrix.get(0, 1);                   // returns true  (was false)
     *
     * matrix.updateRow(1, val -> true);   // sets every cell in row 1 to true
     * matrix.get(1, 0);                   // returns true
     *
     * matrix.updateRow(5, val -> val);    // throws IndexOutOfBoundsException (row out of bounds)
     * matrix.updateRow(0, (Throwables.BooleanUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (null operator)
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param rowIndex the row index (0-based)
     * @param operator the function that maps each current value to its replacement
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the row
     */
    public <E extends Exception> void updateRow(final int rowIndex, final Throwables.BooleanUnaryOperator<E> operator)
            throws IndexOutOfBoundsException, IllegalArgumentException, E {
        checkRowIndex(rowIndex);
        N.checkArgNotNull(operator, cs.operator);

        final boolean[] row = a[rowIndex];

        for (int i = 0; i < columnCount; i++) {
            row[i] = operator.applyAsBoolean(row[i]);
        }
    }

    /**
     * Updates the specified column in place by applying {@code operator} to each element.
     * The operator runs sequentially from top to bottom. If an update fails, earlier
     * updates remain in effect.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false, true}, {false, true, false}});
     * matrix.updateColumn(1, val -> !val);   // inverts column 1 ([false, true] -> [true, false])
     * matrix.get(0, 1);                      // returns true  (was false)
     * matrix.get(1, 1);                      // returns false (was true)
     *
     * matrix.updateColumn(0, val -> false);  // sets every cell in column 0 to false
     * matrix.get(0, 0);                      // returns false
     *
     * matrix.updateColumn(5, val -> val);    // throws IndexOutOfBoundsException (column out of bounds)
     * matrix.updateColumn(0, (Throwables.BooleanUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (null operator)
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param columnIndex the column index (0-based)
     * @param operator the function that maps each current value to its replacement
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the column
     */
    public <E extends Exception> void updateColumn(final int columnIndex, final Throwables.BooleanUnaryOperator<E> operator)
            throws IndexOutOfBoundsException, IllegalArgumentException, E {
        checkColumnIndex(columnIndex);
        N.checkArgNotNull(operator, cs.operator);

        for (final boolean[] row : a) {
            row[columnIndex] = operator.applyAsBoolean(row[columnIndex]);
        }
    }

    /**
     * Returns a copy of the main diagonal in top-to-bottom order.
     * The diagonal starts at the upper-left corner and follows {@code (i, i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {
     *     {true,  false, false},
     *     {false, true,  false},
     *     {false, false, false}
     * });
     * boolean[] diagonal = matrix.mainDiagonalCopy();   // returns [true, true, false]
     * diagonal[0] = false;                              // copy is independent; matrix unchanged
     * matrix.get(0, 0);                                 // returns true
     *
     * BooleanMatrix wide = BooleanMatrix.wrap(new boolean[][] {{true, false, true}});
     * wide.mainDiagonalCopy();   // returns [true]
     * }</pre>
     *
     * @return a new array of length {@code min(rowCount, columnCount)}, empty if either dimension is zero
     * @see #mainDiagonalStream()
     * @see #mainDiagonalPoints()
     */
    @Override
    public boolean[] mainDiagonalCopy() {
        final int diagonalLength = diagonalLength();
        final boolean[] res = new boolean[diagonalLength];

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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {
     *     {true,  false, false},
     *     {false, true,  false},
     *     {false, false, true}
     * });
     * matrix.setMainDiagonal(new boolean[] {false, true, false});
     * matrix.get(0, 0);          // returns false
     * matrix.get(1, 1);          // returns true
     * matrix.get(2, 2);          // returns false
     *
     * matrix.setMainDiagonal(new boolean[] {true, true});   // throws IllegalArgumentException (wrong length)
     * BooleanMatrix wide = BooleanMatrix.wrap(new boolean[][] {{true, false, true}});
     * wide.setMainDiagonal(new boolean[] {true});           // supported for a 1x3 matrix
     * }</pre>
     *
     * @param mainDiagonal the values to copy, in an array of length {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
     * @see #mainDiagonalCopy()
     */
    @Override
    public void setMainDiagonal(final boolean[] mainDiagonal) throws IllegalArgumentException {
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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {
     *     {true,  false, false},
     *     {false, true,  false},
     *     {false, false, false}
     * });
     * matrix.updateMainDiagonal(val -> !val);   // invert diagonal [true, true, false] -> [false, false, true]
     * matrix.get(0, 0);                         // returns false
     * matrix.get(2, 2);                         // returns true
     *
     * matrix.updateMainDiagonal((Throwables.BooleanUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (null operator)
     * BooleanMatrix wide = BooleanMatrix.wrap(new boolean[][] {{true, false, true}});
     * wide.updateMainDiagonal(val -> !val);     // updates its single main-diagonal cell
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param operator the function that maps each current value to its replacement
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the main diagonal
     * @see #mainDiagonalCopy()
     */
    public <E extends Exception> void updateMainDiagonal(final Throwables.BooleanUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        final int diagonalLength = diagonalLength();

        for (int i = 0; i < diagonalLength; i++) {
            a[i][i] = operator.applyAsBoolean(a[i][i]);
        }
    }

    /**
     * Returns a copy of the anti-diagonal in top-to-bottom order.
     * The diagonal starts at the upper-right corner and follows {@code (i, columnCount - 1 - i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {
     *     {true,  false, true},
     *     {false, true,  false},
     *     {false, false, false}
     * });
     * boolean[] antiDiag = matrix.antiDiagonalCopy();   // returns [true, true, false] (a[0][2], a[1][1], a[2][0])
     * antiDiag[0] = false;                              // copy is independent; matrix unchanged
     * matrix.get(0, 2);                                 // returns true
     *
     * BooleanMatrix wide = BooleanMatrix.wrap(new boolean[][] {{true, false, true}});
     * wide.antiDiagonalCopy();   // returns [true] (the top-right cell)
     * }</pre>
     *
     * @return a new array of length {@code min(rowCount, columnCount)}, empty if either dimension is zero
     * @see #antiDiagonalStream()
     * @see #antiDiagonalPoints()
     */
    @Override
    public boolean[] antiDiagonalCopy() {
        final int diagonalLength = diagonalLength();
        final boolean[] res = new boolean[diagonalLength];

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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {
     *     {true,  false, false},
     *     {false, true,  false},
     *     {false, false, true}
     * });
     * matrix.setAntiDiagonal(new boolean[] {true, false, true});
     * matrix.get(0, 2);          // returns true
     * matrix.get(1, 1);          // returns false
     * matrix.get(2, 0);          // returns true
     *
     * matrix.setAntiDiagonal(new boolean[] {true, true});   // throws IllegalArgumentException (wrong length)
     * BooleanMatrix wide = BooleanMatrix.wrap(new boolean[][] {{true, false, true}});
     * wide.setAntiDiagonal(new boolean[] {true});           // supported for a 1x3 matrix
     * }</pre>
     *
     * @param antiDiagonal the values to copy, in an array of length {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
     * @see #antiDiagonalCopy()
     */
    @Override
    public void setAntiDiagonal(final boolean[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);
        final int diagonalLength = diagonalLength();
        N.checkArgument(antiDiagonal.length == diagonalLength, MSG_DIAGONAL_LENGTH_MISMATCH, diagonalLength, antiDiagonal.length);

        // Backing rows are identity-distinct and have length columnCount, so `antiDiagonal` can alias at most
        // one row a[k] and only when columnCount == diagonalLength. In that case writing a[k][diagonalLength - 1 - k]
        // can affect only the symmetric mate index, so reading both ends of each (i, j) pair before writing
        // avoids clobbering an unread element in O(1) space.
        if (columnCount == diagonalLength) {
            for (int i = 0, j = diagonalLength - 1; i < j; i++, j--) {
                final boolean vi = antiDiagonal[i];
                final boolean vj = antiDiagonal[j];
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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {
     *     {true,  false, true},
     *     {false, true,  false},
     *     {true,  false, false}
     * });
     * matrix.updateAntiDiagonal(val -> !val);   // invert anti-diagonal [true, true, true] -> [false, false, false]
     * matrix.get(0, 2);                         // returns false
     * matrix.get(2, 0);                         // returns false
     *
     * matrix.updateAntiDiagonal((Throwables.BooleanUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (null operator)
     * BooleanMatrix wide = BooleanMatrix.wrap(new boolean[][] {{true, false, true}});
     * wide.updateAntiDiagonal(val -> !val);     // updates its single anti-diagonal cell
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param operator the function that maps each current value to its replacement
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating the anti-diagonal
     * @see #antiDiagonalCopy()
     */
    public <E extends Exception> void updateAntiDiagonal(final Throwables.BooleanUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        final int diagonalLength = diagonalLength();

        for (int i = 0; i < diagonalLength; i++) {
            a[i][columnCount - i - 1] = operator.applyAsBoolean(a[i][columnCount - i - 1]);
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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * matrix.updateAll(val -> !val);   // inverts every element
     * matrix.get(0, 0);                // returns false (was true)
     * matrix.get(0, 1);                // returns true  (was false)
     *
     * matrix.updateAll(val -> true);   // sets every element to true
     * matrix.countTrue();              // returns 4
     *
     * matrix.updateAll((Throwables.BooleanUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (null operator)
     * BooleanMatrix.empty().updateAll(val -> !val);                               // no-op on empty matrix
     * }</pre>
     *
     * @param <E> the type of exception the operator may throw
     * @param operator the function that supplies the replacement for each cell
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while computing a replacement
     * @see #map(Throwables.BooleanUnaryOperator)
     */
    public <E extends Exception> void updateAll(final Throwables.BooleanUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final boolean[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = operator.applyAsBoolean(row[j]);
                    }
                }
            });
        } else {
            for (final boolean[] row : a) {
                for (int j = 0; j < columnCount; j++) {
                    row[j] = operator.applyAsBoolean(row[j]);
                }
            }
        }
    }

    /**
     * Updates every cell in place by applying {@code mapper} to the zero-based row and column indexes.
     * The returned {@code Boolean} is unboxed before it is stored.
     *
     * <p>By default, traversal is sequential in row-major order. If {@link ParallelMode}
     * enables parallel execution, the order is unspecified and {@code mapper} must be thread-safe.
     * On normal completion, each cell is visited exactly once. If an update fails, sequential
     * traversal stops at that cell. In parallel, other calls may already be running.
     * Completed updates remain in effect.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[3][3]);
     * matrix.updateAll((i, j) -> i == j);   // sets main diagonal to true, others to false
     * matrix.get(0, 0);                     // returns true
     * matrix.get(0, 1);                     // returns false
     * matrix.countTrue();                   // returns 3
     *
     * matrix.updateAll((i, j) -> (i + j) % 2 == 0);   // checkerboard pattern
     * matrix.get(0, 0);                               // returns true
     * matrix.get(0, 1);                               // returns false
     *
     * matrix.updateAll((Throwables.IntBiFunction<Boolean, RuntimeException>) null); // throws IllegalArgumentException (null mapper)
     * matrix.updateAll((i, j) -> (Boolean) null);                                   // throws NullPointerException (null auto-unboxing)
     * }</pre>
     *
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function that supplies the replacement for each cell
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while computing a replacement
     * @throws NullPointerException if {@code mapper} returns {@code null}
     */
    public <E extends Exception> void updateAll(final Throwables.IntBiFunction<? extends Boolean, E> mapper)
            throws IllegalArgumentException, E, NullPointerException {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final boolean[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = mapper.apply(i, j);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final boolean[] row = a[i];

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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * matrix.replaceIf(val -> val == false, true);   // replace every false with true
     * matrix.countTrue();                            // returns 4 (all cells now true)
     *
     * BooleanMatrix matrix2 = BooleanMatrix.wrap(new boolean[][] {{true, false}, {true, false}});
     * matrix2.replaceIf(val -> val, false);         // replace every true with false
     * matrix2.anyTrue();                            // returns false
     *
     * matrix.replaceIf((Throwables.BooleanPredicate<RuntimeException>) null, true); // throws IllegalArgumentException (null predicate)
     * BooleanMatrix.empty().replaceIf(val -> true, false);                          // no-op on empty matrix
     * }</pre>
     *
     * @param <E> the type of exception the predicate may throw
     * @param predicate the test that selects cells to replace
     * @param newValue the replacement value
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a cell
     */
    public <E extends Exception> void replaceIf(final Throwables.BooleanPredicate<E> predicate, final boolean newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final boolean[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        if (predicate.test(row[j])) {
                            row[j] = newValue;
                        }
                    }
                }
            });
        } else {
            for (final boolean[] row : a) {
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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[3][3]);   // all false
     * matrix.replaceIf((i, j) -> i == j, true);                     // set main diagonal to true
     * matrix.get(1, 1);                                             // returns true
     * matrix.get(0, 1);                                             // returns false
     *
     * matrix.replaceIf((i, j) -> i < j, true);    // also set upper triangle to true
     * matrix.get(0, 2);                           // returns true
     * matrix.get(2, 0);                           // returns false (lower triangle untouched)
     *
     * matrix.replaceIf((Throwables.IntBiPredicate<RuntimeException>) null, true); // throws IllegalArgumentException (null predicate)
     * }</pre>
     *
     * @param <E> the type of exception the predicate may throw
     * @param predicate the test that selects cells to replace
     * @param newValue the replacement value
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a cell
     */
    public <E extends Exception> void replaceIf(final Throwables.IntBiPredicate<E> predicate, final boolean newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final boolean[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        if (predicate.test(i, j)) {
                            row[j] = newValue;
                        }
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final boolean[] row = a[i];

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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * BooleanMatrix inverted = matrix.map(val -> !val);   // new matrix with inverted values
     * inverted.get(0, 0);                                 // returns false
     * matrix.get(0, 0);                                   // returns true (original unchanged)
     *
     * BooleanMatrix allFalse = matrix.map(val -> false);
     * allFalse.anyTrue();        // returns false
     *
     * matrix.map((Throwables.BooleanUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (null mapper)
     * BooleanMatrix.empty().map(val -> !val).isEmpty();                     // returns true
     * }</pre>
     *
     * @param <E> the type of exception the mapper may throw
     * @param mapper the function to apply to each cell value
     * @return a matrix of the mapped values with the same shape as this matrix,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping a cell
     * @see #updateAll(Throwables.BooleanUnaryOperator)
     */
    public <E extends Exception> BooleanMatrix map(final Throwables.BooleanUnaryOperator<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final boolean[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final boolean[][] result = new boolean[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final boolean[] row = rows[i];
                    final boolean first = mapper.applyAsBoolean(row[fromCol]);
                    final boolean[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, boolean[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsBoolean(row[j]);
                    }
                }
            });
            return wrapResult(result, cols);
        }

        // A callback may fail at the first cell. Allocate the table and each row only after its first value succeeds.
        boolean[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final boolean[] row = rows[i];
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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     *
     * Matrix<String> stringMatrix = matrix.mapToObj(val -> val ? "YES" : "NO", String.class);
     * stringMatrix.get(0, 0);    // returns "YES"
     * stringMatrix.get(0, 1);    // returns "NO"
     *
     * Matrix<Integer> intMatrix = matrix.mapToObj(val -> val ? 1 : 0, Integer.class);
     * intMatrix.get(1, 1);       // returns 1
     * intMatrix.get(1, 0);       // returns 0
     *
     * matrix.mapToObj(val -> val ? "Y" : "N", (Class<String>) null);      // throws IllegalArgumentException (null type)
     * BooleanMatrix.empty().mapToObj(val -> "x", String.class).isEmpty(); // returns true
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
    public <R, E extends Exception> Matrix<R> mapToObj(final Throwables.BooleanFunction<? extends R, E> mapper, final Class<R> targetElementType)
            throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(mapper, cs.mapper);
        N.checkArgNotNull(targetElementType, cs.targetElementType);

        final Class<R> resultElementType = Matrices.normalizeElementType(targetElementType);

        if (isEmpty()) {
            return Matrix.newBlankResult(resultElementType, rowCount, columnCount);
        }

        final boolean[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final R[][] result = ResultRows.newTable(resultElementType, rowCount);
            Matrices.forEachCallbackBlock(rowCount, cols, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final boolean[] row = rows[i];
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
            final boolean[] row = rows[i];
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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * matrix.fill(true);         // sets every element to true
     * matrix.countTrue();        // returns 4
     * matrix.allTrue();          // returns true
     *
     * matrix.fill(false);        // sets every element to false
     * matrix.anyTrue();          // returns false
     *
     * BooleanMatrix.empty().fill(true); // no-op on empty matrix (no exception)
     * }</pre>
     *
     * @param value the value to store
     */
    public void fill(final boolean value) {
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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[3][3]);   // 3x3 of false
     * matrix.copyFrom(new boolean[][] {{true, true}, {true, true}});    // overwrite top-left 2x2
     * matrix.get(0, 0);                                             // returns true
     * matrix.get(1, 1);                                             // returns true
     * matrix.get(2, 2);                                             // returns false (outside the copied region)
     *
     * matrix.copyFrom((boolean[][]) null);   // throws IllegalArgumentException (null source)
     * matrix.copyFrom(new boolean[0][0]);    // no-op (empty source copies nothing)
     * }</pre>
     *
     * @param source the array of rows to copy
     * @throws IllegalArgumentException if {@code source} is {@code null}
     * @see #copyFrom(int, int, boolean[][])
     */
    public void copyFrom(final boolean[][] source) throws IllegalArgumentException {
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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[4][4]);        // 4x4 of false
     * matrix.copyFrom(1, 1, new boolean[][] {{true, true}, {true, true}});   // 2x2 block at (1,1)
     * matrix.get(1, 1);                                                  // returns true
     * matrix.get(2, 2);                                                  // returns true
     * matrix.get(0, 0);                                                  // returns false (outside the copied region)
     *
     * matrix.copyFrom(1, 2, new boolean[][] {{true, true, true}});   // only columns 2-3 fit; the third value is clipped
     * matrix.copyFrom(-1, 0, new boolean[][] {{true}});              // throws IndexOutOfBoundsException (negative index)
     * matrix.copyFrom(0, 0, (boolean[][]) null);                     // throws IllegalArgumentException (null source)
     * }</pre>
     *
     * @param destRowIndex the starting row index in {@code [0, rowCount]}
     * @param destColumnIndex the starting column index in {@code [0, columnCount]}
     * @param source the array of rows to copy
     * @throws IndexOutOfBoundsException if {@code destRowIndex} is outside {@code [0, rowCount]}
     *         or {@code destColumnIndex} is outside {@code [0, columnCount]}
     * @throws IllegalArgumentException if {@code source} is {@code null}
     * @see #copyFrom(boolean[][])
     */
    public void copyFrom(final int destRowIndex, final int destColumnIndex, final boolean[][] source)
            throws IndexOutOfBoundsException, IllegalArgumentException {
        copyRowsFrom(destRowIndex, destColumnIndex, source);
    }

    @Override
    void copyRowsForward(final boolean[][] source, final int destRowIndex, final int destColumnIndex, final int rows, final int columns) {
        for (int i = 0; i < rows; i++) {
            final boolean[] row = source[i];
            if (row == null || row.length == 0) {
                continue;
            }

            final boolean[] destination = a[destRowIndex + i];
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
     * BooleanMatrix original = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * BooleanMatrix copy = original.copy();
     * copy.equals(original);     // returns true (same content)
     * copy.set(0, 0, false);     // mutating the copy does NOT affect the original
     * original.get(0, 0);        // returns true  (unchanged)
     * copy.get(0, 0);            // returns false (modified copy)
     *
     * BooleanMatrix.empty().copy().isEmpty();   // returns true
     * }</pre>
     *
     * @return a matrix with the same shape and values as this matrix
     * @see #copyRows(int, int)
     * @see #copyColumns(int, int)
     * @see #copyRegion(int, int, int, int)
     */
    @Override
    public BooleanMatrix copy() {
        return copyRows(0, rowCount);
    }

    /**
     * Returns a copy of the rows in {@code [fromRowIndex, toRowIndex)}.
     * The result has independent rows and retains the column count even when the range is empty.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {
     *     {true,  false},
     *     {false, true},
     *     {true,  true}
     * });
     * BooleanMatrix subset = matrix.copyRows(1, 3);   // rows 1 and 2
     * subset.rowCount();                          // returns 2
     * subset.get(0, 1);                           // returns true  (original row 1, column 1)
     * subset.get(1, 0);                           // returns true  (original row 2, column 0)
     *
     * matrix.copyRows(0, 0).rowCount();   // returns 0 (empty range)
     * matrix.copyRows(1, 5);              // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * matrix.copyRows(2, 1);              // throws IndexOutOfBoundsException (fromRowIndex > toRowIndex)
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
    public BooleanMatrix copyRows(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        final int newRowCount = toRowIndex - fromRowIndex;

        if (newRowCount == 0 || columnCount == 0) {
            return newBlankResult(newRowCount, columnCount);
        }

        final boolean[][] c = new boolean[newRowCount][];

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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {
     *     {true,  false, true,  false},
     *     {false, true,  false, true},
     *     {true,  true,  false, false}
     * });
     * BooleanMatrix subMatrix = matrix.copyRegion(0, 2, 1, 3);   // rows 0-1, columns 1-2
     * subMatrix.get(0, 0);                                 // returns false (original (0,1))
     * subMatrix.get(1, 1);                                 // returns false (original (1,2))
     *
     * BooleanMatrix col = matrix.copyRegion(0, 3, 2, 3);   // all rows, column 2 only
     * col.columnCount();                             // returns 1
     * col.get(0, 0);                                 // returns true
     *
     * matrix.copyRegion(0, 2, 1, 9);   // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * matrix.copyRegion(0, 2, 3, 1);   // throws IndexOutOfBoundsException (fromColumnIndex > toColumnIndex)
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
    public BooleanMatrix copyRegion(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex)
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

        final boolean[][] c = new boolean[newRowCount][];

        if (newColumnCount == 1) {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                c[i - fromRowIndex] = new boolean[] { a[i][fromColumnIndex] };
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
     * and excess columns from the right. New cells are filled with {@code false}.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p>Use {@link #pad(int, int, int, int)} to add a border without discarding any cells.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {
     *     {true,  false, true},
     *     {false, true,  false},
     *     {true,  false, true}
     * });
     *
     * // Grow: both dimensions larger — new cells filled with false
     * BooleanMatrix grown = matrix.resize(4, 4);
     * // Result: [[true,  false, true,  false],
     * //          [false, true,  false, false],
     * //          [true,  false, true,  false],
     * //          [false, false, false, false]]
     *
     * // Truncate: both dimensions smaller — bottom rows and right columns discarded
     * BooleanMatrix truncated = matrix.resize(2, 2);
     * // Result: [[true,  false],
     * //          [false, true]]
     *
     * grown.get(0, 0);           // returns true  (preserved cell)
     * grown.get(3, 3);           // returns false (new cell)
     * truncated.rowCount();      // returns 2
     * truncated.get(1, 1);       // returns true
     *
     * // Mixed: grow rows, truncate columns
     * BooleanMatrix mixed = matrix.resize(4, 2);
     * mixed.rowCount();          // returns 4
     * mixed.columnCount();       // returns 2
     * mixed.get(3, 0);           // returns false (new row)
     *
     * matrix.resize(0, 0).isEmpty();   // returns true
     * matrix.resize(-1, 2);            // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the non-negative number of rows in the result
     * @param newColumnCount the non-negative number of columns in the result
     * @return a matrix of shape {@code newRowCount x newColumnCount} with independent rows
     * @throws IllegalArgumentException if either dimension is negative
     * @see #resize(int, int, boolean)
     * @see #pad(int, int, int, int)
     * @see #reshape(int, int)
     */
    @Override
    public BooleanMatrix resize(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        return resize(newRowCount, newColumnCount, false);
    }

    /**
     * Returns a matrix of the requested shape, keeping overlapping cells at their original coordinates.
     * Rows and columns can grow or shrink independently. Excess rows are removed from the bottom
     * and excess columns from the right. New cells are filled with {@code defaultValue}.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p>Use {@link #pad(int, int, int, int, boolean)} to add a border without discarding any cells.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {
     *     {true,  false, true},
     *     {false, true,  false},
     *     {true,  false, true}
     * });
     *
     * // Grow: fill new cells with true
     * BooleanMatrix grown = matrix.resize(4, 4, true);
     * // Result: [[true,  false, true,  true],
     * //          [false, true,  false, true],
     * //          [true,  false, true,  true],
     * //          [true,  true,  true,  true]]
     *
     * grown.get(0, 3);           // returns true  (new cell filled with defaultValue)
     * grown.get(3, 3);           // returns true  (new cell)
     * grown.get(0, 0);           // returns true  (preserved cell)
     *
     * // Truncate: defaultValue is ignored when shrinking
     * BooleanMatrix truncated = matrix.resize(2, 2, true);
     * truncated.rowCount();      // returns 2
     * truncated.get(0, 1);       // returns false (preserved, defaultValue not applied)
     *
     * matrix.resize(0, 0, true).isEmpty();   // returns true
     * matrix.resize(2, -1, true);            // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the non-negative number of rows in the result
     * @param newColumnCount the non-negative number of columns in the result
     * @param defaultValue the value for new cells
     * @return a matrix of shape {@code newRowCount x newColumnCount} with independent rows
     * @throws IllegalArgumentException if either dimension is negative
     * @see #resize(int, int)
     * @see #pad(int, int, int, int, boolean)
     */
    public BooleanMatrix resize(final int newRowCount, final int newColumnCount, final boolean defaultValue) throws IllegalArgumentException {
        checkNewShape(newRowCount, newColumnCount);

        if (newRowCount <= rowCount && newColumnCount <= columnCount) {
            return copyRegion(0, newRowCount, 0, newColumnCount);
        }

        return copyWithPadding(newRowCount, newColumnCount, 0, 0, defaultValue);
    }

    /**
     * Returns a copy of this matrix with padding on the four edges.
     * The original cell at {@code (i, j)} appears at {@code (padTop + i, padLeft + j)}.
     * All original cells are preserved. New cells are filled with {@code false}.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p>Use {@link #resize(int, int)} to specify the dimensions of the result directly.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, true}, {true, true}});
     *
     * // Uniform 1-cell border of false
     * BooleanMatrix bordered = matrix.pad(1, 1, 1, 1);
     * // Result: [[false, false, false, false],
     * //          [false, true,  true,  false],
     * //          [false, true,  true,  false],
     * //          [false, false, false, false]]
     *
     * bordered.rowCount();       // returns 4
     * bordered.get(0, 0);        // returns false (padding cell)
     * bordered.get(1, 1);        // returns true  (original content)
     *
     * // Asymmetric: 2 columns on the left only, no row padding
     * BooleanMatrix shifted = matrix.pad(0, 0, 2, 0);
     * shifted.columnCount();     // returns 4
     * shifted.get(0, 0);         // returns false (padding)
     * shifted.get(0, 2);         // returns true  (original content)
     *
     * matrix.pad(0, 0, 0, 0).equals(matrix);   // returns true (no padding)
     * matrix.pad(-1, 0, 0, 0);                 // throws IllegalArgumentException (negative padding)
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
     * @see #pad(int, int, int, int, boolean)
     * @see #resize(int, int)
     */
    @Override
    public BooleanMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight) throws IllegalArgumentException {
        return pad(padTop, padBottom, padLeft, padRight, false);
    }

    /**
     * Returns a copy of this matrix with padding on the four edges.
     * The original cell at {@code (i, j)} appears at {@code (padTop + i, padLeft + j)}.
     * All original cells are preserved. New cells are filled with {@code defaultValue}.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p>Use {@link #resize(int, int, boolean)} to specify the dimensions of the result directly.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, true}, {true, true}});
     *
     * // Uniform 1-cell border filled with false
     * BooleanMatrix bordered = matrix.pad(1, 1, 1, 1, false);
     * // Result: [[false, false, false, false],
     * //          [false, true,  true,  false],
     * //          [false, true,  true,  false],
     * //          [false, false, false, false]]
     *
     * bordered.get(0, 0);        // returns false (padding filled with defaultValue)
     * bordered.get(1, 1);        // returns true  (original content)
     *
     * // Asymmetric: 2 columns on the left only, no row padding, fill with true
     * BooleanMatrix shifted = matrix.pad(0, 0, 2, 0, true);
     * shifted.columnCount();     // returns 4
     * shifted.get(0, 0);         // returns true  (padding filled with true)
     * shifted.get(0, 2);         // returns true  (original content)
     *
     * matrix.pad(0, 0, 0, 0, true).equals(matrix);   // returns true (no padding)
     * matrix.pad(0, -1, 0, 0, true);                 // throws IllegalArgumentException (negative padding)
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
     * @see #resize(int, int, boolean)
     */
    public BooleanMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight, final boolean defaultValue)
            throws IllegalArgumentException {
        checkPadding(padTop, padBottom, padLeft, padRight);

        if (padTop == 0 && padBottom == 0 && padLeft == 0 && padRight == 0) {
            return copy();
        }

        return copyWithPadding(padTop + rowCount + padBottom, padLeft + columnCount + padRight, padTop, padLeft, defaultValue);
    }

    /** Copies the retained rectangle and fills only the cells outside it. Both resize and pad validate the dimensions first. */
    private BooleanMatrix copyWithPadding(final int newRowCount, final int newColumnCount, final int padTop, final int padLeft, final boolean defaultValue) {
        if (newRowCount == 0 || newColumnCount == 0) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        final boolean[][] result = new boolean[newRowCount][];
        final int retainedRows = columnCount == 0 ? 0 : Math.min(rowCount, newRowCount - padTop);
        final int retainedColumns = Math.min(columnCount, newColumnCount - padLeft);
        final int rightStart = padLeft + retainedColumns;
        final boolean fillLeft = defaultValue && padLeft > 0;
        final boolean fillRight = defaultValue && rightStart < newColumnCount;

        for (int i = 0; i < retainedRows; i++) {
            final boolean[] row = new boolean[newColumnCount];
            System.arraycopy(a[i], 0, row, padLeft, retainedColumns);
            if (fillLeft) {
                java.util.Arrays.fill(row, 0, padLeft, true);
            }
            if (fillRight) {
                java.util.Arrays.fill(row, rightStart, newColumnCount, true);
            }
            result[padTop + i] = row;
        }

        // Walk the top and bottom padding as one range, skipping the retained rows.
        // A true fill needs only one Arrays.fill; clone that template row for later indices.
        final int paddingRows = newRowCount - retainedRows;
        boolean[] template = null;
        for (int i = 0; i < paddingRows; i++) {
            final int index = i < padTop ? i : i + retainedRows;
            if (!defaultValue) {
                result[index] = new boolean[newColumnCount];
            } else if (template == null) {
                template = new boolean[newColumnCount];
                java.util.Arrays.fill(template, true);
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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, true, false}, {false, true, true}});
     * matrix.flipHorizontallyInPlace();   // reverses each row in place
     * matrix.get(0, 0);                   // returns false (was true)
     * matrix.get(0, 2);                   // returns true  (was false)
     * matrix.get(1, 0);                   // returns true  (was false)
     *
     * BooleanMatrix empty = BooleanMatrix.empty();
     * empty.flipHorizontallyInPlace();    // no-op on empty matrix
     * empty.isEmpty();                    // returns true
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

        for (final boolean[] row : a) {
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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false, false}, {true, true, false}});
     * BooleanMatrix flipped = matrix.flipHorizontally();   // new matrix; original unchanged
     * flipped.get(0, 0);                                   // returns false (was the rightmost of row 0)
     * flipped.get(0, 2);                                   // returns true  (was the leftmost of row 0)
     * matrix.get(0, 0);                                    // returns true  (original unchanged)
     *
     * BooleanMatrix.empty().flipHorizontally().isEmpty();   // returns true
     * }</pre>
     *
     * @return a matrix of shape {@code rowCount x columnCount} with independent rows
     * @see #flipHorizontallyInPlace()
     * @see #flipVertically()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public BooleanMatrix flipHorizontally() {
        return reverseColumns(false);
    }

    /**
     * Returns a copy of this matrix with the rows in reverse order.
     * The element at {@code (i, j)} appears at {@code (rowCount - 1 - i, j)} in the result.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false, false}, {true, true, false}});
     * BooleanMatrix flipped = matrix.flipVertically();   // new matrix; original unchanged
     * flipped.get(0, 1);                                 // returns true  (was the bottom row)
     * flipped.get(1, 1);                                 // returns false (was the top row)
     * matrix.get(0, 1);                                  // returns false (original unchanged)
     *
     * BooleanMatrix.empty().flipVertically().isEmpty();   // returns true
     * }</pre>
     *
     * @return a matrix of shape {@code rowCount x columnCount} with independent rows
     * @see #flipVerticallyInPlace()
     * @see #flipHorizontally()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public BooleanMatrix flipVertically() {
        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final boolean[][] c = new boolean[rowCount][];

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
     * // Original (2x3):          Rotated 90 clockwise (3x2):
     * // true  false false       true  true
     * // true  true  false       true  false
     * //                         false false
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false, false}, {true, true, false}});
     * BooleanMatrix rotated = matrix.rotate90();
     * rotated.rowCount();        // returns 3
     * rotated.columnCount();     // returns 2
     * rotated.get(0, 0);         // returns true
     * rotated.get(2, 0);         // returns false
     *
     * BooleanMatrix.empty().rotate90().isEmpty();                 // returns true
     * BooleanMatrix.wrap(new boolean[3][0]).rotate90().isEmpty();   // returns true (3 x 0 becomes 0 x 3)
     * }</pre>
     *
     * @return a matrix of shape {@code columnCount x rowCount} with independent rows
     * @see #rotate180()
     * @see #rotate270()
     * @see #transpose()
     */
    @Override
    public BooleanMatrix rotate90() {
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
     * // Original (2x3):          Rotated 180 (2x3):
     * // true  false false       false true  true
     * // true  true  false       false false true
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false, false}, {true, true, false}});
     * BooleanMatrix rotated = matrix.rotate180();
     * rotated.rowCount();        // returns 2
     * rotated.columnCount();     // returns 3
     * rotated.get(0, 0);         // returns false
     * rotated.get(0, 2);         // returns true
     *
     * BooleanMatrix.empty().rotate180().isEmpty();                     // returns true
     * BooleanMatrix.wrap(new boolean[3][0]).rotate180().columnCount();   // returns 0
     * }</pre>
     *
     * @return a matrix of shape {@code rowCount x columnCount} with independent rows
     * @see #rotate90()
     * @see #rotate270()
     */
    @Override
    public BooleanMatrix rotate180() {
        return reverseColumns(true);
    }

    /** A half turn reverses both axes. A horizontal flip only reverses the cells within each row. */
    private BooleanMatrix reverseColumns(final boolean reverseRowOrder) {
        if (columnCount < 2) {
            return reverseRowOrder ? flipVertically() : copy();
        }

        final boolean[][] result = new boolean[rowCount][];
        final int lastColumn = columnCount - 1;

        for (int i = 0; i < rowCount; i++) {
            final boolean[] srcRow = a[reverseRowOrder ? rowCount - i - 1 : i];
            final boolean[] dstRow = new boolean[columnCount];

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
     * // Original (2x3):          Rotated 270 clockwise (3x2):
     * // true  false false       false false
     * // true  true  false       false true
     * //                         true  true
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false, false}, {true, true, false}});
     * BooleanMatrix rotated = matrix.rotate270();
     * rotated.rowCount();        // returns 3
     * rotated.columnCount();     // returns 2
     * rotated.get(0, 0);         // returns false
     * rotated.get(2, 0);         // returns true
     *
     * BooleanMatrix.empty().rotate270().isEmpty();                 // returns true
     * BooleanMatrix.wrap(new boolean[3][0]).rotate270().isEmpty();   // returns true (3 x 0 becomes 0 x 3)
     * }</pre>
     *
     * @return a matrix of shape {@code columnCount x rowCount} with independent rows
     * @see #rotate90()
     * @see #rotate180()
     * @see #transpose()
     */
    @Override
    public BooleanMatrix rotate270() {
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
     * // Original (2x3):     Transposed (3x2):
     * // true  false false   true  false
     * // false true  false   false true
     * //                     false false
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false, false}, {false, true, false}});
     * BooleanMatrix transposed = matrix.transpose();  // 2x3 becomes 3x2
     * transposed.rowCount();                          // returns 3
     * transposed.columnCount();                       // returns 2
     * transposed.get(0, 0);                           // returns true  (original (0,0))
     * transposed.get(1, 1);                           // returns true  (original (1,1))
     *
     * BooleanMatrix.empty().transpose().isEmpty();                 // returns true
     * BooleanMatrix.wrap(new boolean[3][0]).transpose().isEmpty();      // returns true (no elements)
     * BooleanMatrix.wrap(new boolean[3][0]).transpose().columnCount();  // returns 3 (N x 0 -> 0 x N)
     * }</pre>
     *
     * @return a matrix of shape {@code columnCount x rowCount} with independent rows
     * @see #rotate90()
     * @see #rotate270()
     */
    @Override
    public BooleanMatrix transpose() {
        return transposeCopy(TransposeOrder.PLAIN);
    }

    /**
     * Copies the transpose, optionally reversing one source axis for a quarter turn.
     * Each output row has its own storage, including the empty rows of a transposed rowless matrix.
     */
    private BooleanMatrix transposeCopy(final TransposeOrder order) {
        if (isEmpty()) {
            return newBlankResult(columnCount, rowCount);
        }

        final boolean reverseColumns = order == TransposeOrder.COUNTERCLOCKWISE;
        if (rowCount == 1) {
            // Initialize each one-cell row while allocating it, avoiding a second pass over the output.
            final boolean[] row = a[0];
            final boolean[][] vector = new boolean[columnCount][];
            for (int i = 0; i < columnCount; i++) {
                vector[i] = new boolean[] { row[reverseColumns ? columnCount - 1 - i : i] };
            }
            return wrapResult(vector, 1);
        }

        final boolean[][] result = newRows(columnCount, rowCount);
        final boolean reverseRows = order == TransposeOrder.CLOCKWISE;
        final boolean tiled = shouldTileTranspose(rowCount, columnCount);
        if (!tiled && rowCount <= columnCount) {
            // Read each source row once and keep the longer axis inside the loop.
            for (int j = 0; j < rowCount; j++) {
                final boolean[] srcRow = a[reverseRows ? rowCount - 1 - j : j];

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

    /** Keep writes contiguous in each destination row and select the direction outside the inner loop. */
    private static void transposeTile(final boolean[][] src, final boolean[][] dst, final int row, final int rowEnd, final int col, final int colEnd,
            final boolean reverseRows, final boolean reverseColumns) {
        if (reverseRows) {
            final int lastRow = src.length - 1;

            for (int i = col; i < colEnd; i++) {
                final boolean[] dstRow = dst[i];

                for (int j = row; j < rowEnd; j++) {
                    dstRow[j] = src[lastRow - j][i];
                }
            }
        } else {
            final int lastColumn = dst.length - 1;

            for (int i = col; i < colEnd; i++) {
                final boolean[] dstRow = dst[reverseColumns ? lastColumn - i : i];

                for (int j = row; j < rowEnd; j++) {
                    dstRow[j] = src[j][i];
                }
            }
        }
    }

    /**
     * Returns a matrix with the requested shape, preserving all elements in row-major order.
     * The requested shape must satisfy {@code (long) newRowCount * newColumnCount >= elementCount()}.
     * Trailing cells are filled with {@code false}.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false, true, false}});
     * BooleanMatrix reshaped = matrix.reshapeAndPad(2, 2);   // row-major fill
     * reshaped.rowCount();                             // returns 2
     * reshaped.get(0, 0);                              // returns true
     * reshaped.get(1, 0);                              // returns true
     *
     * BooleanMatrix bigger = matrix.reshapeAndPad(2, 3);   // 6 cells > 4 elements -> trailing false
     * bigger.get(1, 2);                              // returns false (unfilled trailing cell)
     * matrix.reshapeAndPad(1, 3);                          // throws IllegalArgumentException (3 cells cannot hold 4 elements)
     * matrix.reshapeAndPad(-1, 4);                         // throws IllegalArgumentException (negative dimension)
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
    public BooleanMatrix reshapeAndPad(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        checkReshapeAndPadShape(newRowCount, newColumnCount);

        if (newRowCount == rowCount && newColumnCount == columnCount) {
            return copy();
        }

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        if (newColumnCount == columnCount) {
            final boolean[][] c = new boolean[newRowCount][];

            for (int i = 0; i < rowCount; i++) {
                c[i] = a[i].clone();
            }

            for (int i = rowCount; i < newRowCount; i++) {
                c[i] = new boolean[columnCount];
            }

            return wrapResult(c, columnCount);
        }

        // A column vector on either side leaves just one element per arraycopy.
        // Build each single-cell row directly, including independent rows for any padding.
        if (newColumnCount == 1) {
            final boolean[][] c = new boolean[newRowCount][];
            int dest = 0;

            for (final boolean[] row : a) {
                for (final boolean value : row) {
                    c[dest++] = new boolean[] { value };
                }
            }

            while (dest < newRowCount) {
                c[dest++] = new boolean[1];
            }

            return wrapResult(c, 1);
        }

        final boolean[][] c = new boolean[newRowCount][];
        final int dataRows = (int) Math.ceilDiv(elementCount, newColumnCount);

        if (columnCount == 1) {
            // A scalar load avoids one arraycopy per source cell.
            int src = 0;

            for (int i = 0; i < dataRows; i++) {
                final boolean[] dstRow = new boolean[newColumnCount];
                final int limit = Math.min(newColumnCount, rowCount - src);

                for (int j = 0; j < limit; j++) {
                    dstRow[j] = a[src++][0];
                }

                c[i] = dstRow;
            }
        } else if (rowCount == 1) {
            final boolean[] srcRow = a[0];

            for (int i = 0; i < dataRows; i++) {
                final int offset = i * newColumnCount;
                final boolean[] dstRow = new boolean[newColumnCount];
                System.arraycopy(srcRow, offset, dstRow, 0, Math.min(newColumnCount, columnCount - offset));
                c[i] = dstRow;
            }
        } else {
            // Copy contiguous runs and finish each destination row while it is still hot.
            int srcRow = 0;
            int srcColumn = 0;

            for (int i = 0; i < dataRows; i++) {
                final boolean[] dstRow = new boolean[newColumnCount];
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
            c[i] = new boolean[newColumnCount];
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
     * // [[true, false]] with repeatElements(2, 3) becomes:
     * // [[true, true, true, false, false, false],
     * //  [true, true, true, false, false, false]]
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}});
     * BooleanMatrix repeated = matrix.repeatElements(2, 3);
     * repeated.rowCount();       // returns 2
     * repeated.columnCount();    // returns 6
     * repeated.get(0, 2);        // returns true  (block expanded from (0,0))
     * repeated.get(0, 3);        // returns false (block expanded from (0,1))
     *
     * matrix.repeatElements(0, 1);   // throws IllegalArgumentException (rowRepeats not positive)
     * matrix.repeatElements(1, 0);   // throws IllegalArgumentException (columnRepeats not positive)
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
    public BooleanMatrix repeatElements(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
        checkRepeatShape(rowRepeats, columnRepeats);

        if (rowRepeats == 1 && columnRepeats == 1) {
            return copy();
        }

        final int newRowCount = rowCount * rowRepeats;
        final int newColumnCount = columnCount * columnRepeats;

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        final boolean[][] c = new boolean[newRowCount][];

        for (int i = 0; i < rowCount; i++) {
            final boolean[] aa = a[i];
            final int baseRow = i * rowRepeats;
            final boolean[] fr;

            if (columnRepeats == 1) {
                fr = aa.clone();
            } else {
                fr = new boolean[newColumnCount];

                if (columnRepeats <= 8) {
                    // For short runs, unconditional writes avoid branch mispredictions on dense random data.
                    for (int j = 0, offset = 0; j < columnCount; j++, offset += columnRepeats) {
                        final boolean value = aa[j];

                        for (int r = 0; r < columnRepeats; r++) {
                            fr[offset + r] = value;
                        }
                    }
                } else {
                    for (int j = 0, offset = 0; j < columnCount; j++, offset += columnRepeats) {
                        // Freshly allocated rows are already false, so only true cells need filling.
                        if (aa[j]) {
                            java.util.Arrays.fill(fr, offset, offset + columnRepeats, true);
                        }
                    }
                }
            }

            c[baseRow] = fr;

            for (int k = 1; k < rowRepeats; k++) {
                c[baseRow + k] = fr.clone();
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
     * // [[true, false]] with repeatMatrix(2, 3) becomes:
     * // [[true, false, true, false, true, false],
     * //  [true, false, true, false, true, false]]
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}});
     * BooleanMatrix repeated = matrix.repeatMatrix(2, 3);
     * repeated.rowCount();          // returns 2
     * repeated.columnCount();       // returns 6
     * repeated.get(0, 0);           // returns true
     * repeated.get(0, 2);           // returns true  (repeat boundary starts next copy of original pattern)
     *
     * matrix.repeatMatrix(0, 1);   // throws IllegalArgumentException (rowRepeats not positive)
     * matrix.repeatMatrix(1, 0);   // throws IllegalArgumentException (columnRepeats not positive)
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
    public BooleanMatrix repeatMatrix(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
        checkRepeatShape(rowRepeats, columnRepeats);

        if (rowRepeats == 1 && columnRepeats == 1) {
            return copy();
        }

        final int newRowCount = rowCount * rowRepeats;
        final int newColumnCount = columnCount * columnRepeats;

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        final boolean[][] c = new boolean[newRowCount][];

        // Outer-j keeps each tiled template row hot in cache while cloning all of its vertical repeats.
        for (int j = 0; j < rowCount; j++) {
            final boolean[] tiled;

            if (columnRepeats == 1) {
                tiled = a[j].clone();
            } else {
                tiled = new boolean[newColumnCount];
                tileRow(a[j], tiled, columnCount, columnRepeats);
            }

            c[j] = tiled;

            for (int i = 1; i < rowRepeats; i++) {
                c[i * rowCount + j] = tiled.clone();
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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * BooleanList list = matrix.flatten();   // row-major: [true, false, false, true]
     * list.size();                           // returns 4
     * list.get(0);                           // returns true
     * list.get(1);                           // returns false
     *
     * BooleanMatrix.empty().flatten().size();   // returns 0
     * }</pre>
     *
     * @return a list of {@link #elementCount()} elements in row-major order
     * @throws IllegalStateException if {@code elementCount()} exceeds {@link Integer#MAX_VALUE}
     * @see #rowMajorStream()
     * @see #mutateViaFlatArray(Throwables.Consumer)
     */
    @Override
    public BooleanList flatten() throws IllegalStateException {
        return isEmpty() ? new BooleanList(0) : BooleanList.of(copyRowMajor());
    }

    private boolean[] copyRowMajor() {
        if (rowCount == 1) {
            return a[0].clone();
        }

        final boolean[] result = new boolean[flatArrayLength()];
        if (columnCount == 1) {
            for (int i = 0; i < rowCount; i++) {
                result[i] = a[i][0];
            }
        } else {
            for (int i = 0, offset = 0; i < rowCount; i++, offset += columnCount) {
                System.arraycopy(a[i], 0, result, offset, columnCount);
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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * matrix.mutateViaFlatArray(arr -> java.util.Arrays.fill(arr, true));   // temporary row-major array, then copied back
     * matrix.countTrue();                                                // returns 4 (all elements now true)
     * matrix.get(0, 1);                                                  // returns true (was false)
     *
     * int[] seen = {0};
     * matrix.mutateViaFlatArray(arr -> seen[0] = arr.length);   // flattened length equals total element count
     * // seen[0] is now 4
     *
     * BooleanMatrix.empty().mutateViaFlatArray(arr -> seen[0] = -1);   // no-op: action is not invoked when the matrix has zero rows
     * // seen[0] is still 4
     * }</pre>
     *
     * @param <E> the type of exception the action may throw
     * @param action the action to perform on the temporary array
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws IllegalStateException if {@code elementCount()} exceeds {@link Integer#MAX_VALUE}
     * @throws E if {@code action} throws while processing the array
     * @see #flatten()
     * @see Arrays#mutateViaFlatArray(boolean[][], Throwables.Consumer)
     */
    @Override
    public <E extends Exception> void mutateViaFlatArray(final Throwables.Consumer<? super boolean[], E> action)
            throws IllegalArgumentException, IllegalStateException, E {
        N.checkArgNotNull(action, cs.action);

        if (rowCount == 0) {
            return;
        }

        if (columnCount == 0) {
            action.accept(new boolean[0]);
            return;
        }

        final boolean[] flat = copyRowMajor();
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
     * Applies logical AND to corresponding cells of this matrix and {@code other}.
     * The matrices must have the same shape. Both inputs remain unchanged.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix a = BooleanMatrix.wrap(new boolean[][] {{true, false}, {true, true}});
     * BooleanMatrix b = BooleanMatrix.wrap(new boolean[][] {{true, true}, {false, true}});
     * BooleanMatrix result = a.and(b);   // element-wise AND
     * result.get(0, 0);                  // returns true  (true && true)
     * result.get(0, 1);                  // returns false (false && true)
     * result.get(1, 0);                  // returns false (true && false)
     *
     * a.and((BooleanMatrix) null);                                 // throws IllegalArgumentException (null other)
     * a.and(BooleanMatrix.wrap(new boolean[][] {{true}}));           // throws IllegalArgumentException (shape mismatch)
     * }</pre>
     *
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise logical AND with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #or(BooleanMatrix)
     * @see #xor(BooleanMatrix)
     * @see #zipWith(BooleanMatrix, Throwables.BooleanBinaryOperator)
     */
    public BooleanMatrix and(final BooleanMatrix other) throws IllegalArgumentException {
        checkSameShape(other, "AND");

        if (this == other) {
            return copy();
        }

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final boolean[][] otherData = other.a;
        final boolean[][] result;

        // Non-short-circuit '&': both operands are plain array reads with no side effects, and unlike
        // '&&' it compiles without a data-dependent branch, so the loop vectorizes (up to ~70x faster on
        // mixed data). 'or' uses '|' for the same reason.
        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            result = newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final boolean[] row = a[i];
                    final boolean[] otherRow = otherData[i];
                    final boolean[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = row[j] & otherRow[j];
                    }
                }
            });
        } else {
            result = new boolean[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                final boolean[] row = a[i];
                final boolean[] otherRow = otherData[i];
                final boolean[] resultRow = new boolean[columnCount];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = row[j] & otherRow[j];
                }

                result[i] = resultRow;
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Applies logical OR to corresponding cells of this matrix and {@code other}.
     * The matrices must have the same shape. Both inputs remain unchanged.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix a = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, false}});
     * BooleanMatrix b = BooleanMatrix.wrap(new boolean[][] {{false, true}, {false, true}});
     * BooleanMatrix result = a.or(b);   // element-wise OR
     * result.get(0, 0);                 // returns true  (true || false)
     * result.get(0, 1);                 // returns true  (false || true)
     * result.get(1, 0);                 // returns false (false || false)
     *
     * a.or((BooleanMatrix) null);                                 // throws IllegalArgumentException (null other)
     * a.or(BooleanMatrix.wrap(new boolean[][] {{true}}));           // throws IllegalArgumentException (shape mismatch)
     * }</pre>
     *
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise logical OR with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #and(BooleanMatrix)
     * @see #xor(BooleanMatrix)
     * @see #zipWith(BooleanMatrix, Throwables.BooleanBinaryOperator)
     */
    public BooleanMatrix or(final BooleanMatrix other) throws IllegalArgumentException {
        checkSameShape(other, "OR");

        if (this == other) {
            return copy();
        }

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final boolean[][] otherData = other.a;
        final boolean[][] result;

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            result = newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final boolean[] row = a[i];
                    final boolean[] otherRow = otherData[i];
                    final boolean[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = row[j] | otherRow[j];
                    }
                }
            });
        } else {
            result = new boolean[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                final boolean[] row = a[i];
                final boolean[] otherRow = otherData[i];
                final boolean[] resultRow = new boolean[columnCount];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = row[j] | otherRow[j];
                }

                result[i] = resultRow;
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Applies logical XOR to corresponding cells of this matrix and {@code other}.
     * The matrices must have the same shape. Both inputs remain unchanged.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix a = BooleanMatrix.wrap(new boolean[][] {{true, false}, {true, true}});
     * BooleanMatrix b = BooleanMatrix.wrap(new boolean[][] {{true, true}, {false, true}});
     * BooleanMatrix result = a.xor(b);   // element-wise XOR
     * result.get(0, 0);                  // returns false (true ^ true)
     * result.get(0, 1);                  // returns true  (false ^ true)
     * result.get(1, 1);                  // returns false (true ^ true)
     *
     * a.xor((BooleanMatrix) null);                                 // throws IllegalArgumentException (null other)
     * a.xor(BooleanMatrix.wrap(new boolean[][] {{true}}));           // throws IllegalArgumentException (shape mismatch)
     * }</pre>
     *
     * @param other the right operand, with the same shape as this matrix
     * @return the element-wise logical XOR with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #and(BooleanMatrix)
     * @see #or(BooleanMatrix)
     * @see #zipWith(BooleanMatrix, Throwables.BooleanBinaryOperator)
     */
    public BooleanMatrix xor(final BooleanMatrix other) throws IllegalArgumentException {
        checkSameShape(other, "XOR");

        if (this == other || isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final boolean[][] otherData = other.a;
        final boolean[][] result;

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            result = newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final boolean[] row = a[i];
                    final boolean[] otherRow = otherData[i];
                    final boolean[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = row[j] ^ otherRow[j];
                    }
                }
            });
        } else {
            result = new boolean[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                final boolean[] row = a[i];
                final boolean[] otherRow = otherData[i];
                final boolean[] resultRow = new boolean[columnCount];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = row[j] ^ otherRow[j];
                }

                result[i] = resultRow;
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Returns a {@code BooleanMatrix} whose elements are the logical negation ({@code !value})
     * of the corresponding elements in this matrix.
     * The original matrix is not modified.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * BooleanMatrix negated = matrix.not();
     * negated.get(0, 0);         // returns false
     * negated.get(0, 1);         // returns true
     * matrix.get(0, 0);          // returns true (original unchanged)
     *
     * BooleanMatrix.empty().not().isEmpty();   // returns true
     * }</pre>
     *
     * @return a new {@code BooleanMatrix} containing the logically negated values (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if this matrix is {@code 0 x 0}
     * @see #notInPlace()
     * @see #xor(BooleanMatrix)
     */
    public BooleanMatrix not() {
        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final boolean[][] result;

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            result = newRows(rowCount, columnCount);
            Matrices.forEachBlockInParallel(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final boolean[] row = a[i];
                    final boolean[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = !row[j];
                    }
                }
            });
        } else {
            result = new boolean[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                final boolean[] row = a[i];
                final boolean[] resultRow = new boolean[columnCount];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = !row[j];
                }

                result[i] = resultRow;
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Inverts every cell in place. Existing {@linkplain #rowView(int) row views} and
     * arrays shared through {@link #wrap(boolean[]...)} reflect the changes.
     * Use {@link #not()} to obtain an independent result.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * matrix.notInPlace();
     * matrix.get(0, 0);          // returns false (was true)
     * matrix.get(0, 1);          // returns true  (was false)
     *
     * BooleanMatrix.empty().notInPlace();   // no-op on empty matrix
     * }</pre>
     *
     * @see #not()
     */
    public void notInPlace() {
        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final boolean[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = !row[j];
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final boolean[] row = a[i];

                for (int j = 0; j < columnCount; j++) {
                    row[j] = !row[j];
                }
            }
        }
    }

    /**
     * Counts the number of {@code true} elements in this matrix.
     *
     * <p>The result is a {@code long} because {@link #elementCount()} can exceed
     * {@link Integer#MAX_VALUE}. An empty matrix has a count of zero.</p>
     *
     * <p>The count may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false, true}, {false, true, false}});
     * matrix.countTrue();        // returns 3
     *
     * BooleanMatrix.wrap(new boolean[][] {{true, true}, {true, true}}).countTrue();   // returns 4
     * BooleanMatrix.wrap(new boolean[][] {{false, false}}).countTrue();               // returns 0
     * BooleanMatrix.empty().countTrue();                                            // returns 0
     * }</pre>
     *
     * @return the number of {@code true} elements in this matrix, as a non-negative {@code long}
     * @see #countFalse()
     */
    public long countTrue() {
        if (isEmpty()) {
            return 0;
        }

        // Counting runs branch-free at well under a nanosecond per cell, so the work estimate is scaled down: under AUTO,
        // splitting a 91 x 91 matrix cost about 14x the sequential count, and it only pays off from about 500k cells.
        if (Matrices.shouldRunInParallel(this, elementCount / COUNT_TRUE_CELLS_PER_WORK_UNIT)) {
            final LongAdder total = new LongAdder();

            Matrices.forEachBlockInParallel(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                long blockCount = 0;

                for (int i = fromRow; i < toRow; i++) {
                    final boolean[] row = a[i];
                    int rowCountOfTrue = 0;

                    for (int j = fromCol; j < toCol; j++) {
                        rowCountOfTrue += row[j] ? 1 : 0;
                    }

                    blockCount += rowCountOfTrue;
                }

                total.add(blockCount);
            });

            return total.sum();
        }

        long count = 0;

        for (int i = 0; i < rowCount; i++) {
            final boolean[] row = a[i];
            // A branch-free int sum per row: C2 compiles it without a data-dependent branch but, unlike the and/or/xor
            // kernels, does not auto-vectorize it; on mixed data it runs 2-3x faster than a branchy long increment.
            // The int cannot overflow, because a row holds at most Integer.MAX_VALUE elements.
            int rowCountOfTrue = 0;

            for (int j = 0; j < columnCount; j++) {
                rowCountOfTrue += row[j] ? 1 : 0;
            }

            count += rowCountOfTrue;
        }

        return count;
    }

    /**
     * Counts the number of {@code false} elements in this matrix.
     *
     * <p>The count may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false, true}, {false, false, false}});
     * matrix.countFalse();       // returns 4
     *
     * BooleanMatrix.wrap(new boolean[][] {{true, true}}).countFalse();   // returns 0
     * BooleanMatrix.empty().countFalse();                                // returns 0
     * }</pre>
     *
     * @return the number of {@code false} elements in this matrix, as a non-negative {@code long}
     * @see #countTrue()
     */
    public long countFalse() {
        return elementCount - countTrue();
    }

    /**
     * Returns {@code true} if all elements in this matrix are {@code true}.
     * Returns {@code true} for an empty matrix (vacuous truth).
     *
     * <p>The check may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix allTrue = BooleanMatrix.wrap(new boolean[][] {{true, true}, {true, true}});
     * allTrue.allTrue();         // returns true
     *
     * BooleanMatrix mixed = BooleanMatrix.wrap(new boolean[][] {{true, false}, {true, true}});
     * mixed.allTrue();           // returns false
     *
     * BooleanMatrix.wrap(new boolean[][] {{false, false}}).allTrue();   // returns false
     * BooleanMatrix.empty().allTrue();                                // returns true (vacuous truth)
     * }</pre>
     *
     * @return {@code true} if every element is {@code true}, or if the matrix is empty
     * @see #anyTrue()
     * @see #noneTrue()
     */
    public boolean allTrue() {
        return !containsValue(false);
    }

    /**
     * Returns {@code true} if any element in this matrix is {@code true}.
     * Returns {@code false} for an empty matrix.
     *
     * <p>The check may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix allFalse = BooleanMatrix.wrap(new boolean[][] {{false, false}, {false, false}});
     * allFalse.anyTrue();        // returns false
     *
     * BooleanMatrix mixed = BooleanMatrix.wrap(new boolean[][] {{false, true}, {false, false}});
     * mixed.anyTrue();           // returns true
     *
     * BooleanMatrix.wrap(new boolean[][] {{true, true}}).anyTrue();   // returns true
     * BooleanMatrix.empty().anyTrue();                              // returns false
     * }</pre>
     *
     * @return {@code true} if at least one element is {@code true}
     * @see #noneTrue()
     * @see #allTrue()
     */
    public boolean anyTrue() {
        return containsValue(true);
    }

    private boolean containsValue(final boolean value) {
        if (isEmpty()) {
            return false;
        }

        final boolean[][] rows = a;
        final int cols = columnCount;
        final int cellsPerWorkUnit = cols < MIN_VECTOR_SCAN_LENGTH ? COUNT_TRUE_CELLS_PER_WORK_UNIT : VECTOR_SCAN_CELLS_PER_WORK_UNIT;

        if (Matrices.shouldRunInParallel(this, elementCount / cellsPerWorkUnit)) {
            // Probe the first 64 cells sequentially so an early match avoids
            // parallel task scheduling overhead. On a miss, the parallel scan
            // restarts at (0, 0), re-reading at most 64 cells to keep block
            // partitioning simple and symmetric.
            int probed = 0;
            for (int i = 0; i < rowCount && probed < 64; i++) {
                final int limit = Math.min(cols, 64 - probed);
                if (containsValue(rows[i], 0, limit, value)) {
                    return true;
                }
                probed += limit;
            }

            if (probed >= elementCount) {
                return false;
            }

            final AtomicBoolean found = new AtomicBoolean(false);
            final int checkChunk = 4096;

            Matrices.forEachBlockInParallel(rowCount, cols, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    if (found.get()) {
                        return;
                    }

                    final boolean[] row = rows[i];

                    // Compute jEnd via subtraction and advance j0 = jEnd to avoid int wrap near Integer.MAX_VALUE.
                    for (int j0 = fromCol; j0 < toCol;) {
                        if (j0 > fromCol && found.get()) {
                            return;
                        }

                        final int jEnd = Matrices.nextChunkEnd(j0, toCol, checkChunk);

                        if (containsValue(row, j0, jEnd, value)) {
                            found.set(true);
                            return;
                        }

                        j0 = jEnd;
                    }
                }
            });

            return found.get();
        }

        for (final boolean[] row : rows) {
            if (containsValue(row, 0, cols, value)) {
                return true;
            }
        }

        return false;
    }

    /**
     * Returns whether {@code row} holds {@code value} in the non-empty range {@code [from, to)}.
     * C2 does not vectorize a loop with an early exit, but {@code Arrays.equals} is an intrinsic. A range that does
     * not start with {@code value} lacks it exactly when every cell equals its right neighbor.
     */
    private static boolean containsValue(final boolean[] row, final int from, final int to, final boolean value) {
        if (to - from < MIN_VECTOR_SCAN_LENGTH) {
            for (int j = from; j < to; j++) {
                if (row[j] == value) {
                    return true;
                }
            }

            return false;
        }

        return row[from] == value || !java.util.Arrays.equals(row, from, to - 1, row, from + 1, to);
    }

    /**
     * Returns {@code true} if no element in this matrix is {@code true} (that is, every element is {@code false}).
     * Returns {@code true} for an empty matrix (vacuous truth).
     *
     * <p>The check may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix allFalse = BooleanMatrix.wrap(new boolean[][] {{false, false}, {false, false}});
     * allFalse.noneTrue();       // returns true
     *
     * BooleanMatrix mixed = BooleanMatrix.wrap(new boolean[][] {{false, true}, {false, false}});
     * mixed.noneTrue();          // returns false
     *
     * BooleanMatrix.empty().noneTrue();   // returns true (vacuous truth)
     * }</pre>
     *
     * @return {@code true} if no element in this matrix is {@code true}, or if the matrix is empty; {@code false} otherwise
     * @see #anyTrue()
     * @see #allTrue()
     * @see #countFalse()
     */
    public boolean noneTrue() {
        return !anyTrue();
    }

    /**
     * Returns a matrix formed by placing {@code other} below this matrix.
     * The matrices must have the same column count. The result has independent rows.
     * A {@code 0 x 0} result uses {@link #empty()}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix top = BooleanMatrix.wrap(new boolean[][] {{true, false}});
     * BooleanMatrix bottom = BooleanMatrix.wrap(new boolean[][] {{false, true}});
     * BooleanMatrix stacked = top.stackVertically(bottom);
     * stacked.rowCount();        // returns 2
     * stacked.get(0, 0);         // returns true  (from top)
     * stacked.get(1, 1);         // returns true  (from bottom)
     *
     * BooleanMatrix m1 = BooleanMatrix.wrap(new boolean[][] {{true, true}});
     * BooleanMatrix m2 = BooleanMatrix.wrap(new boolean[][] {{false, false}});
     * BooleanMatrix combined = m1.stackVertically(m2).stackVertically(m1);
     * combined.rowCount();       // returns 3
     *
     * top.stackVertically((BooleanMatrix) null);                         // throws IllegalArgumentException (null other)
     * top.stackVertically(BooleanMatrix.wrap(new boolean[][] {{true}}));   // throws IllegalArgumentException (column mismatch)
     * }</pre>
     *
     * @param other the matrix to place below this matrix
     * @return a matrix of shape {@code (rowCount + other.rowCount) x columnCount}
     * @throws IllegalArgumentException if {@code other} is {@code null}, has a different column count,
     *         or the combined row count exceeds {@code Integer.MAX_VALUE}
     * @see #stackHorizontally(BooleanMatrix)
     */
    @Override
    public BooleanMatrix stackVertically(final BooleanMatrix other) throws IllegalArgumentException {
        final int newRowCount = checkVerticalStackShape(other);

        if (newRowCount == 0 || columnCount == 0) {
            return newBlankResult(newRowCount, columnCount);
        }

        final boolean[][] c = new boolean[newRowCount][];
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
     * BooleanMatrix left = BooleanMatrix.wrap(new boolean[][] {{true}, {false}});
     * BooleanMatrix right = BooleanMatrix.wrap(new boolean[][] {{false}, {true}});
     * BooleanMatrix stacked = left.stackHorizontally(right);
     * stacked.columnCount();     // returns 2
     * stacked.get(0, 0);         // returns true  (from left)
     * stacked.get(0, 1);         // returns false (from right)
     *
     * BooleanMatrix col1 = BooleanMatrix.wrap(new boolean[][] {{true}, {true}, {false}});
     * BooleanMatrix col2 = BooleanMatrix.wrap(new boolean[][] {{false}, {true}, {true}});
     * BooleanMatrix wide = col1.stackHorizontally(col2);
     * wide.columnCount();        // returns 2
     *
     * left.stackHorizontally((BooleanMatrix) null);                          // throws IllegalArgumentException (null other)
     * left.stackHorizontally(BooleanMatrix.wrap(new boolean[][] {{true}}));    // throws IllegalArgumentException (row mismatch)
     * }</pre>
     *
     * @param other the matrix to place to the right of this matrix
     * @return a matrix of shape {@code rowCount x (columnCount + other.columnCount)}
     * @throws IllegalArgumentException if {@code other} is {@code null}, has a different row count,
     *         or the combined column count exceeds {@code Integer.MAX_VALUE}
     * @see #stackVertically(BooleanMatrix)
     */
    @Override
    public BooleanMatrix stackHorizontally(final BooleanMatrix other) throws IllegalArgumentException {
        final int newColumnCount = checkHorizontalStackShape(other);

        if (columnCount == 0) {
            return other.copy();
        }

        if (other.columnCount == 0) {
            return copy();
        }

        final boolean[][] c = new boolean[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final boolean[] dst = new boolean[newColumnCount];
            System.arraycopy(a[i], 0, dst, 0, columnCount);
            System.arraycopy(other.a[i], 0, dst, columnCount, other.columnCount);
            c[i] = dst;
        }

        return wrapResult(c, newColumnCount);
    }

    /**
     * Returns a {@code Matrix<Boolean>} containing the boxed values of this matrix.
     * The conversion preserves both dimensions and may run in parallel.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix primitive = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * Matrix<Boolean> boxed = primitive.boxed();
     * boxed.rowCount();          // returns 2
     * boxed.get(0, 0);           // returns Boolean.TRUE
     * boxed.get(0, 1);           // returns Boolean.FALSE
     * boxed.set(0, 0, null);     // boxed form can hold null values
     * boxed.get(0, 0);           // returns null
     *
     * BooleanMatrix.empty().boxed().isEmpty();   // returns true
     * }</pre>
     *
     * @return a new {@code Matrix<Boolean>} with independent rows and the same shape and values,
     *         retaining {@code Boolean.class} as its element type even when empty
     * @see #unbox(Matrix)
     */
    public Matrix<Boolean> boxed() {
        final Boolean[][] result = new Boolean[rowCount][];

        if (!isEmpty() && Matrices.shouldRunInParallel(this, elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
            for (int i = 0; i < rowCount; i++) {
                result[i] = new Boolean[columnCount];
            }

            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final boolean[] sourceRow = a[i];
                    final Boolean[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = sourceRow[j]; // NOSONAR
                    }
                }
            });
        } else if (columnCount == 1) {
            for (int i = 0; i < rowCount; i++) {
                result[i] = new Boolean[] { a[i][0] };
            }
        } else {
            for (int i = 0; i < rowCount; i++) {
                final boolean[] sourceRow = a[i];
                final Boolean[] resultRow = new Boolean[columnCount];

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
     * The value {@code false} becomes {@code 0} and {@code true} becomes {@code 1}.
     *
     * <p>The conversion preserves both dimensions and may run in parallel.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix mask = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * IntMatrix indicators = mask.toIntMatrix();
     * indicators.get(0, 0);      // returns 1
     * indicators.get(0, 1);      // returns 0
     *
     * BooleanMatrix.empty().toIntMatrix().isEmpty();   // returns true
     * }</pre>
     *
     * @return a matrix with the same shape and independent rows, or {@link IntMatrix#empty()} for a {@code 0 x 0} input
     * @see #boxed()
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
                    final boolean[] sourceRow = a[i];
                    final int[] targetRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        targetRow[j] = sourceRow[j] ? 1 : 0;
                    }
                }
            });
        } else if (columnCount == 1) {
            result = new int[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                result[i] = new int[] { a[i][0] ? 1 : 0 };
            }
        } else {
            result = new int[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                final boolean[] sourceRow = a[i];
                final int[] targetRow = new int[columnCount];

                for (int j = 0; j < columnCount; j++) {
                    targetRow[j] = sourceRow[j] ? 1 : 0;
                }

                result[i] = targetRow;
            }
        }

        return IntMatrix.wrapResult(result, columnCount);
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
     * BooleanMatrix a = BooleanMatrix.wrap(new boolean[][] {{true, false}, {true, true}});
     * BooleanMatrix b = BooleanMatrix.wrap(new boolean[][] {{true, true}, {false, true}});
     *
     * BooleanMatrix and = a.zipWith(b, (x, y) -> x && y);   // element-wise AND
     * and.get(0, 0);                                        // returns true
     * and.get(1, 0);                                        // returns false
     *
     * BooleanMatrix or = a.zipWith(b, (x, y) -> x || y);    // element-wise OR
     * or.allTrue();                                         // returns true
     *
     * a.zipWith(BooleanMatrix.wrap(new boolean[][] {{true}}), (x, y) -> x ^ y);  // throws IllegalArgumentException (shape mismatch)
     * a.zipWith(b, (Throwables.BooleanBinaryOperator<RuntimeException>) null); // throws IllegalArgumentException (null function)
     * }</pre>
     *
     * @param <E> the type of exception the zip function may throw
     * @param other the second matrix
     * @param zipFunction the function to apply to corresponding values
     * @return a matrix of the combined values with the same shape as the inputs,
     *         or {@link #empty()} for a {@code 0 x 0} result
     * @throws IllegalArgumentException if an input matrix or {@code zipFunction} is {@code null} or the shapes differ
     * @throws E if {@code zipFunction} throws while combining values
     * @see #zipWith(BooleanMatrix, BooleanMatrix, Throwables.BooleanTernaryOperator)
     * @see #and(BooleanMatrix)
     * @see #or(BooleanMatrix)
     * @see #xor(BooleanMatrix)
     */
    public <E extends Exception> BooleanMatrix zipWith(final BooleanMatrix other, final Throwables.BooleanBinaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        checkZipShape(other);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final boolean[][] rows = a;
        final boolean[][] otherData = other.a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final boolean[][] result = new boolean[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final boolean[] row = rows[i];
                    final boolean[] otherRow = otherData[i];
                    final boolean first = zipFunction.applyAsBoolean(row[fromCol], otherRow[fromCol]);
                    final boolean[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, boolean[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsBoolean(row[j], otherRow[j]);
                    }
                }
            });
            return wrapResult(result, cols);
        }

        boolean[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final boolean[] row = rows[i];
            final boolean[] otherRow = otherData[i];
            final boolean first = zipFunction.applyAsBoolean(row[0], otherRow[0]);
            if (result == null) {
                result = new boolean[rowCount][];
            }

            final boolean[] resultRow = new boolean[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = zipFunction.applyAsBoolean(row[j], otherRow[j]);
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
     * BooleanMatrix a = BooleanMatrix.wrap(new boolean[][] {{true, false}, {true, true}});
     * BooleanMatrix b = BooleanMatrix.wrap(new boolean[][] {{true, true}, {false, true}});
     * BooleanMatrix c = BooleanMatrix.wrap(new boolean[][] {{false, true}, {true, false}});
     *
     * BooleanMatrix majority = a.zipWith(b, c, (x, y, z) -> (x && y) || (x && z) || (y && z));
     * majority.get(0, 0);        // returns true  (true, true, false -> 2 trues)
     * majority.get(0, 1);        // returns true  (false, true, true -> 2 trues)
     *
     * BooleanMatrix conditional = a.zipWith(b, c, (x, y, z) -> x ? y : z);   // if a then b else c
     * conditional.get(0, 0);                                                 // returns true  (a is true -> b)
     * conditional.get(1, 0);                                                 // returns false (a is true -> b)
     *
     * a.zipWith(b, BooleanMatrix.wrap(new boolean[][] {{true}}), (x, y, z) -> x); // throws IllegalArgumentException (shape mismatch)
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
     * @see #zipWith(BooleanMatrix, Throwables.BooleanBinaryOperator)
     */
    public <E extends Exception> BooleanMatrix zipWith(final BooleanMatrix other, final BooleanMatrix third,
            final Throwables.BooleanTernaryOperator<E> zipFunction) throws IllegalArgumentException, E {
        checkZipShape(other, third);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final boolean[][] rows = a;
        final boolean[][] otherData = other.a;
        final boolean[][] thirdData = third.a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final boolean[][] result = new boolean[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final boolean[] row = rows[i];
                    final boolean[] otherRow = otherData[i];
                    final boolean[] thirdRow = thirdData[i];
                    final boolean first = zipFunction.applyAsBoolean(row[fromCol], otherRow[fromCol], thirdRow[fromCol]);
                    final boolean[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, boolean[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsBoolean(row[j], otherRow[j], thirdRow[j]);
                    }
                }
            });
            return wrapResult(result, cols);
        }

        boolean[][] result = null;
        for (int i = 0; i < rowCount; i++) {
            final boolean[] row = rows[i];
            final boolean[] otherRow = otherData[i];
            final boolean[] thirdRow = thirdData[i];
            final boolean first = zipFunction.applyAsBoolean(row[0], otherRow[0], thirdRow[0]);
            if (result == null) {
                result = new boolean[rowCount][];
            }

            final boolean[] resultRow = new boolean[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = zipFunction.applyAsBoolean(row[j], otherRow[j], thirdRow[j]);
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
     * The stream contains boxed {@code Boolean} values.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {
     *     {true,  false, false},
     *     {false, true,  false},
     *     {false, false, false}
     * });
     * matrix.mainDiagonalStream().toList();                 // returns [true, true, false]
     * matrix.mainDiagonalStream().filter(b -> b).count();   // returns 2
     *
     * BooleanMatrix.empty().mainDiagonalStream().count();   // returns 0 (empty stream)
     * BooleanMatrix wide = BooleanMatrix.wrap(new boolean[][] {{true, false, true}});
     * wide.mainDiagonalStream().toList();   // returns [true]
     * }</pre>
     *
     * @return a stream of {@code min(rowCount, columnCount)} elements, empty if either dimension is zero
     * @see #mainDiagonalCopy()
     * @see #mainDiagonalPoints()
     */
    @Override
    public Stream<Boolean> mainDiagonalStream() {
        return isEmpty() ? Stream.empty() : lineStream(a, diagonalLength(), 0, 1);
    }

    /**
     * Validates a destination before resizing or consuming any Boolean elements. Empty iterators
     * accept any array component type because the only possible write is a null terminator.
     */
    private static <A> A[] prepareBooleanArray(final A[] target, final int len) {
        if (target == null) {
            throw new NullPointerException();
        }

        if (len > 0 && !target.getClass().getComponentType().isAssignableFrom(Boolean.class)) {
            throw new ArrayStoreException("Cannot store " + Boolean.class.getName() + " in " + target.getClass().getName());
        }

        return target.length < len ? newDestinationArray(target, len) : target;
    }

    /**
     * Returns a stream of the anti-diagonal elements in top-to-bottom order.
     * The diagonal starts at the upper-right corner and follows {@code (i, columnCount - 1 - i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     * The stream contains boxed {@code Boolean} values.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {
     *     {false, false, true},
     *     {false, true,  false},
     *     {true,  false, false}
     * });
     * matrix.antiDiagonalStream().toList();                 // returns [true, true, true] (a[0][2], a[1][1], a[2][0])
     * matrix.antiDiagonalStream().filter(b -> b).count();   // returns 3
     *
     * BooleanMatrix.empty().antiDiagonalStream().count();   // returns 0 (empty stream)
     * BooleanMatrix wide = BooleanMatrix.wrap(new boolean[][] {{true, false, true}});
     * wide.antiDiagonalStream().toList();   // returns [true]
     * }</pre>
     *
     * @return a stream of {@code min(rowCount, columnCount)} elements, empty if either dimension is zero
     * @see #antiDiagonalCopy()
     * @see #antiDiagonalPoints()
     */
    @Override
    public Stream<Boolean> antiDiagonalStream() {
        return isEmpty() ? Stream.empty() : lineStream(a, diagonalLength(), columnCount - 1, -1);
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
    private static Stream<Boolean> lineStream(final boolean[][] backingRows, final int end, final int firstColumn, final int columnStep) {
        return Stream.of(new RowsBackedObjIterator(backingRows) {
            private int cursor;

            private int columnAt(final int row) {
                return firstColumn + row * columnStep;
            }

            @Override
            public boolean hasNext() {
                return cursor < end;
            }

            @Override
            public Boolean next() throws NoSuchElementException {
                if (cursor >= end) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int row = cursor++;
                final boolean value = rows[row][columnAt(row)];

                if (cursor == end) {
                    rows = null;
                }

                return value;
            }

            @Override
            protected boolean advanceReportingEnd(final long n) {
                if (n <= 0) {
                    return false;
                }

                final int remaining = end - cursor;

                if (n < remaining) {
                    cursor += (int) n;
                } else {
                    cursor = end;
                    rows = null;
                }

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
            @SuppressWarnings("unchecked")
            public <A> A[] toArray(final A[] target) {
                final int length = end - cursor;
                final A[] result = prepareBooleanArray(target, length);
                final boolean[][] data = rows;

                for (int i = 0, row = cursor; row < end; i++, row++) {
                    result[i] = (A) (Boolean) data[row][columnAt(row)];
                }

                if (result.length > length) {
                    result[length] = null;
                }

                cursor = end;
                rows = null;
                return result;
            }

            @Override
            public List<Boolean> toList() {
                final List<Boolean> result = new ArrayList<>(end - cursor);
                final boolean[][] data = rows;

                for (int row = cursor; row < end; row++) {
                    result.add(data[row][columnAt(row)]);
                }

                cursor = end;
                rows = null;
                return result;
            }
        });
    }

    /**
     * Returns a stream of all elements in row-major order.
     * The stream visits rows from top to bottom and reads each row from left to right.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     * The stream contains boxed {@code Boolean} values.
     *
     * <p>Calling {@code toArray(...)} or {@code toList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * matrix.rowMajorStream().toList();                 // returns [true, false, false, true]
     * matrix.rowMajorStream().filter(b -> b).count();   // returns 2
     * matrix.rowMajorStream().findFirst().get();        // returns true
     *
     * BooleanMatrix.empty().rowMajorStream().count();   // returns 0 (empty stream)
     * }</pre>
     *
     * @return a stream of the elements, empty if the matrix is empty
     * @see #rowMajorStream(int, int)
     * @see #rowStreams()
     * @see #rowMajorPoints()
     */
    @Override
    public Stream<Boolean> rowMajorStream() {
        return rowMajorStream(0, rowCount);
    }

    /**
     * Returns a stream of elements from the rows in {@code [fromRowIndex, toRowIndex)} in row-major order.
     * The stream visits rows from top to bottom and reads each row from left to right.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     * The stream contains boxed {@code Boolean} values.
     *
     * <p>Calling {@code toArray(...)} or {@code toList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {
     *     {true,  false},
     *     {false, true},
     *     {true,  true}
     * });
     * matrix.rowMajorStream(1, 3).toList();                 // returns [false, true, true, true] (rows 1 and 2)
     * matrix.rowMajorStream(0, 2).filter(b -> b).count();   // returns 2 (rows 0 and 1)
     * matrix.rowMajorStream(1, 1).count();                  // returns 0 (empty range)
     *
     * matrix.rowMajorStream(0, 9);   // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * matrix.rowMajorStream(2, 1);   // throws IndexOutOfBoundsException (fromRowIndex > toRowIndex)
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
    public Stream<Boolean> rowMajorStream(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex || isEmpty()) {
            return Stream.empty();
        }

        return rowMajorStream(a, columnCount, fromRowIndex, toRowIndex);
    }

    /**
     * Creates a static row-major stream iterator backed directly by {@code backingRows} so the
     * enclosing {@code BooleanMatrix} is not retained and {@code backingRows} is released on exhaustion.
     *
     * @param backingRows the matrix's backing row array
     * @param columnCount the positive column count
     * @param fromRowIndex the starting row index (inclusive)
     * @param toRowIndex the ending row index (exclusive, strictly greater than {@code fromRowIndex})
     * @return a {@code Stream<Boolean>} in row-major order over the selected rows
     */
    private static Stream<Boolean> rowMajorStream(final boolean[][] backingRows, final int columnCount, final int fromRowIndex, final int toRowIndex) {
        return Stream.of(new RowsBackedObjIterator(backingRows) {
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
            public Boolean next() throws NoSuchElementException {
                if (i >= toRowIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final boolean result = rows[i][j++];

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
            protected boolean advanceReportingEnd(final long n) {
                if (n <= 0) {
                    return false;
                }

                final long remaining = (long) (toRowIndex - i) * columnCount - j;
                final boolean pastEnd = n > remaining;

                if (n >= remaining) {
                    i = toRowIndex;
                    j = 0;
                    rows = null;
                } else {
                    final long offset = n + j;
                    i += (int) (offset / columnCount);
                    j = (int) (offset % columnCount);
                }

                return pastEnd;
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
             * {@inheritDoc}
             *
             * @throws IllegalStateException if the number of remaining elements exceeds {@link Integer#MAX_VALUE};
             *         no elements are consumed
             * @throws NullPointerException if {@code c} is {@code null}; no elements are consumed
             * @throws ArrayStoreException if elements remain and {@code c} cannot hold {@code Boolean} values; no elements are consumed
             */
            @SuppressWarnings("unchecked")
            @Override
            public <A> A[] toArray(A[] c) throws IllegalStateException, NullPointerException, ArrayStoreException {
                final int len = toArrayLength((long) (toRowIndex - i) * columnCount - j);
                c = prepareBooleanArray(c, len);

                if (len > 0) {
                    // Boolean is final and component assignability was pre-verified above, so stores cannot fail;
                    // hoist cursors into locals and commit the exhausted state once after the loop.
                    final boolean[][] localRows = rows;
                    int rowIdx = i;
                    int colIdx = j;
                    int k = 0;

                    while (rowIdx < toRowIndex) {
                        final boolean[] row = localRows[rowIdx++];

                        for (; colIdx < columnCount; colIdx++) {
                            c[k++] = (A) (Boolean) row[colIdx];
                        }

                        colIdx = 0;
                    }

                    i = toRowIndex;
                    j = 0;
                    rows = null;
                }

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }

            /**
             * {@inheritDoc}
             *
             * @throws IllegalStateException if the number of remaining elements exceeds {@link Integer#MAX_VALUE};
             *         no elements are consumed
             */
            @Override
            public List<Boolean> toList() throws IllegalStateException {
                final int len = toArrayLength((long) (toRowIndex - i) * columnCount - j);
                final List<Boolean> list = new ArrayList<>(len);

                if (len > 0) {
                    final boolean[][] localRows = rows;
                    int rowIdx = i;
                    int colIdx = j;

                    while (rowIdx < toRowIndex) {
                        final boolean[] row = localRows[rowIdx++];

                        for (; colIdx < columnCount; colIdx++) {
                            list.add(row[colIdx]);
                        }

                        colIdx = 0;
                    }

                    i = toRowIndex;
                    j = 0;
                    rows = null;
                }

                return list;
            }
        });
    }

    /**
     * Returns a stream of all elements in column-major order.
     * The stream visits columns from left to right and reads each column from top to bottom.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     * The stream contains boxed {@code Boolean} values.
     *
     * <p>Calling {@code toArray(...)} or {@code toList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false, true}, {true, true, false}});
     * matrix.columnMajorStream().toList();                // returns [true, true, false, true, true, false] (column-major)
     * matrix.columnMajorStream().filter(b -> b).count();  // returns 4
     * matrix.columnMajorStream().findFirst().get();       // returns true
     *
     * BooleanMatrix.empty().columnMajorStream().count();   // returns 0 (empty stream)
     * }</pre>
     *
     * @return a stream of the elements, empty if the matrix is empty
     * @see #columnMajorStream(int, int)
     * @see #columnStreams()
     * @see #columnMajorPoints()
     */
    @Override
    public Stream<Boolean> columnMajorStream() {
        return columnMajorStream(0, columnCount);
    }

    /**
     * Returns a stream of elements from the columns in {@code [fromColumnIndex, toColumnIndex)} in column-major order.
     * The stream visits columns from left to right and reads each column from top to bottom.
     * The stream reads each cell when it reaches that position, so changes made before
     * the read are visible.
     * The stream contains boxed {@code Boolean} values.
     *
     * <p>Calling {@code toArray(...)} or {@code toList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {
     *     {true,  false, true},
     *     {false, true,  false}
     * });
     * matrix.columnMajorStream(1, 3).toList();                 // returns [false, true, true, false] (columns 1 and 2, column-major)
     * matrix.columnMajorStream(0, 2).filter(b -> b).count();   // returns 2
     * matrix.columnMajorStream(1, 1).count();                  // returns 0 (empty range)
     *
     * matrix.columnMajorStream(0, 9);   // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * matrix.columnMajorStream(3, 1);   // throws IndexOutOfBoundsException (fromColumnIndex > toColumnIndex)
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
    public Stream<Boolean> columnMajorStream(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex || isEmpty()) {
            return Stream.empty();
        }

        return columnMajorStream(a, rowCount, fromColumnIndex, toColumnIndex);
    }

    /**
     * Creates a static column-major stream iterator backed directly by {@code backingRows} so the
     * enclosing {@code BooleanMatrix} is not retained and {@code backingRows} is released on exhaustion.
     *
     * @param backingRows the matrix's backing row array
     * @param rowCount the positive row count
     * @param fromColumnIndex the starting column index (inclusive)
     * @param toColumnIndex the ending column index (exclusive, strictly greater than {@code fromColumnIndex})
     * @return a {@code Stream<Boolean>} in column-major order over the selected columns
     */
    private static Stream<Boolean> columnMajorStream(final boolean[][] backingRows, final int rowCount, final int fromColumnIndex, final int toColumnIndex) {
        return Stream.of(new RowsBackedObjIterator(backingRows) {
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
            public Boolean next() throws NoSuchElementException {
                if (j >= toColumnIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final boolean result = rows[i++][j];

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
            protected boolean advanceReportingEnd(final long n) {
                if (n <= 0) {
                    return false;
                }

                final long remaining = (long) (toColumnIndex - j) * rowCount - i;
                final boolean pastEnd = n > remaining;

                if (n >= remaining) {
                    i = 0;
                    j = toColumnIndex;
                    rows = null;
                } else {
                    final long offset = n + i;
                    i = (int) (offset % rowCount);
                    j += (int) (offset / rowCount);
                }

                return pastEnd;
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
             * {@inheritDoc}
             *
             * @throws IllegalStateException if the number of remaining elements exceeds {@link Integer#MAX_VALUE};
             *         no elements are consumed
             * @throws NullPointerException if {@code c} is {@code null}; no elements are consumed
             * @throws ArrayStoreException if elements remain and {@code c} cannot hold {@code Boolean} values; no elements are consumed
             */
            @SuppressWarnings("unchecked")
            @Override
            public <A> A[] toArray(A[] c) throws IllegalStateException, NullPointerException, ArrayStoreException {
                final int len = toArrayLength((long) (toColumnIndex - j) * rowCount - i);
                c = prepareBooleanArray(c, len);

                if (len > 0) {
                    // Boolean is final and component assignability was pre-verified above, so stores cannot fail;
                    // hoist cursors into locals and commit the exhausted state once after the loop.
                    final boolean[][] localRows = rows;
                    int rowIdx = i;
                    int colIdx = j;
                    int k = 0;

                    if (rowIdx > 0) {
                        for (; rowIdx < rowCount; rowIdx++) {
                            c[k++] = (A) (Boolean) localRows[rowIdx][colIdx];
                        }

                        colIdx++;
                    }

                    final int fullCols = toColumnIndex - colIdx;

                    if (rowCount == 1) {
                        final boolean[] singleRow = localRows[0];

                        for (; colIdx < toColumnIndex; colIdx++) {
                            c[k++] = (A) (Boolean) singleRow[colIdx];
                        }
                    } else if (shouldTileTranspose(rowCount, fullCols)) {
                        copyColumnMajorTiled(localRows, rowCount, colIdx, fullCols, c, k);
                    } else {
                        for (; colIdx < toColumnIndex; colIdx++) {
                            for (int r = 0; r < rowCount; r++) {
                                c[k++] = (A) (Boolean) localRows[r][colIdx];
                            }
                        }
                    }

                    i = 0;
                    j = toColumnIndex;
                    rows = null;
                }

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }

            /**
             * {@inheritDoc}
             *
             * @throws IllegalStateException if the number of remaining elements exceeds {@link Integer#MAX_VALUE};
             *         no elements are consumed
             */
            @Override
            public List<Boolean> toList() throws IllegalStateException {
                final int len = toArrayLength((long) (toColumnIndex - j) * rowCount - i);

                if (len == 0) {
                    return new ArrayList<>(0);
                }

                // Populate one pre-sized ArrayList directly so peak memory stays 1x (ArrayList(Arrays.asList(Boolean[]))
                // would allocate 3 full-sized backing arrays: Boolean[], its clone in Arrays$ArrayList.toArray(), and Object[]).
                final boolean[][] localRows = rows;
                int rowIdx = i;
                int colIdx = j;
                final List<Boolean> list = new ArrayList<>(len);

                while (colIdx < toColumnIndex) {
                    for (; rowIdx < rowCount; rowIdx++) {
                        list.add(localRows[rowIdx][colIdx]);
                    }

                    rowIdx = 0;
                    colIdx++;
                }

                i = 0;
                j = toColumnIndex;
                rows = null;
                return list;
            }
        });
    }

    /**
     * Cache-blocked 32x32 column-major scatter with {@code col} outer and {@code r} inner inside
     * each tile so writes to {@code dst} are strictly contiguous (stride 1, avoiding 4K L1D
     * set-conflict thrashing on power-of-2 row counts) while the 32 active source row slices stay L1-resident.
     */
    @SuppressWarnings("unchecked")
    private static <A> void copyColumnMajorTiled(final boolean[][] localRows, final int rowCount, final int colIdx, final int fullCols, final A[] dst,
            final int dstOffset) {
        for (int jj = 0; jj < fullCols;) {
            final int jEnd = fullCols - jj > TRANSPOSE_TILE_SIZE ? jj + TRANSPOSE_TILE_SIZE : fullCols;

            for (int ii = 0; ii < rowCount;) {
                final int iEnd = rowCount - ii > TRANSPOSE_TILE_SIZE ? ii + TRANSPOSE_TILE_SIZE : rowCount;

                for (int col = jj; col < jEnd; col++) {
                    final int srcCol = colIdx + col;
                    int out = dstOffset + col * rowCount + ii;

                    for (int r = ii; r < iEnd; r++) {
                        dst[out++] = (A) (Boolean) localRows[r][srcCol];
                    }
                }

                ii = iEnd;
            }

            jj = jEnd;
        }
    }

    /**
     * Returns one stream per row, from top to bottom.
     * Each inner stream reads its row from left to right.
     * Each value is boxed as a {@code Boolean}.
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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {
     *     {true,  false, true},
     *     {false, false, false},
     *     {true,  true,  true}
     * });
     * matrix.rowStreams().count();   // returns 3 (one inner stream per row)
     *
     * long rowsWithTrue = matrix.rowStreams().filter(row -> row.anyMatch(b -> b)).count();
     * // rowsWithTrue is 2
     *
     * int[] rowTrueCounts = matrix.rowStreams()
     *     .mapToInt(row -> (int) row.filter(b -> b).count())
     *     .toArray();   // [2, 0, 3]
     *
     * BooleanMatrix.empty().rowStreams().count();   // returns 0 (empty stream)
     * }</pre>
     *
     * @return one stream per row, with empty inner streams when there are no columns
     * @see #rowMajorStream(int, int)
     * @see #rowStreams(int, int)
     * @see #rowPoints()
     */
    @Override
    public Stream<Stream<Boolean>> rowStreams() {
        return rowStreams(0, rowCount);
    }

    /**
     * Returns one stream per row in {@code [fromRowIndex, toRowIndex)}, from top to bottom.
     * Each inner stream reads its row from left to right.
     * Each value is boxed as a {@code Boolean}.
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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {
     *     {true,  true,  false},
     *     {false, true,  true},
     *     {true,  false, true}
     * });
     * matrix.rowStreams(1, 3).count();   // returns 2 (rows 1 and 2)
     *
     * int[] trueCounts = matrix.rowStreams(1, 3)
     *     .mapToInt(row -> (int) row.filter(b -> b).count())
     *     .toArray();   // [2, 2]
     *
     * matrix.rowStreams(1, 1).count();   // returns 0 (empty range)
     * matrix.rowStreams(0, 9);           // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * matrix.rowStreams(2, 1);           // throws IndexOutOfBoundsException (fromRowIndex > toRowIndex)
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
    public Stream<Stream<Boolean>> rowStreams(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex) {
            return Stream.empty();
        }

        if (columnCount == 0) {
            return emptyInnerStreams(toRowIndex - fromRowIndex, Stream::empty);
        }

        // Keep each inner stream bound to its original row across vertical flips without
        // allocating a 1-element boolean[][] wrapper per row, releasing the row on exhaustion.
        return IndexedStreamIterator.stream(a, fromRowIndex, toRowIndex, (rows, index) -> IndexedStreamIterator.row(rows[index]));
    }

    /**
     * Returns one stream per column, from left to right.
     * Each inner stream reads its column from top to bottom.
     * Each value is boxed as a {@code Boolean}.
     *
     * <p>Each inner stream reads its column from the matrix as it goes. Changes to unread
     * cells and changes to row order, including {@link #flipVerticallyInPlace()}, remain visible.</p>
     *
     * <p>For a single column as a flat stream, use
     * {@link #columnMajorStream(int, int) columnMajorStream(columnIndex, columnIndex + 1)}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {
     *     {true, false, true},
     *     {true, true,  false}
     * });
     * matrix.columnStreams().count();   // returns 3 (one inner stream per column)
     *
     * java.util.List<Boolean> allTrueColumns = matrix.columnStreams()
     *     .map(col -> col.allMatch(b -> b))
     *     .toList();   // [true, false, false]
     *
     * long[] colTrueCounts = matrix.columnStreams()
     *     .mapToLong(col -> col.filter(b -> b).count())
     *     .toArray();   // [2, 1, 1]
     *
     * BooleanMatrix.empty().columnStreams().count();   // returns 0 (empty stream)
     * }</pre>
     *
     * @return one stream per column, with empty inner streams when there are no rows
     * @see #columnMajorStream(int, int)
     * @see #columnStreams(int, int)
     * @see #columnPoints()
     */
    @Override
    public Stream<Stream<Boolean>> columnStreams() {
        return columnStreams(0, columnCount);
    }

    /**
     * Returns one stream per column in {@code [fromColumnIndex, toColumnIndex)}, from left to right.
     * Each inner stream reads its column from top to bottom.
     * Each value is boxed as a {@code Boolean}.
     *
     * <p>Each inner stream reads its column from the matrix as it goes. Changes to unread
     * cells and changes to row order, including {@link #flipVerticallyInPlace()}, remain visible.</p>
     *
     * <p>For a single column as a flat stream, use
     * {@link #columnMajorStream(int, int) columnMajorStream(columnIndex, columnIndex + 1)}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {
     *     {true,  false, true,  false},
     *     {false, true,  false, true}
     * });
     * matrix.columnStreams(2, 4).count();   // returns 2 (columns 2 and 3)
     *
     * long[] colTrueCounts = matrix.columnStreams(2, 4)
     *     .mapToLong(col -> col.filter(b -> b).count())
     *     .toArray();   // [1, 1]
     *
     * matrix.columnStreams(1, 1).count();   // returns 0 (empty range)
     * matrix.columnStreams(0, 9);           // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * matrix.columnStreams(3, 1);           // throws IndexOutOfBoundsException (fromColumnIndex > toColumnIndex)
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
    public Stream<Stream<Boolean>> columnStreams(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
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
     * Returns the length of the given row array.
     * This is a hook {@link AbstractMatrix} calls to measure a row: during construction, to validate the rectangular
     * shape of the backing array, and when {@code copyFrom} checks whether a source row is one of this matrix's rows.
     *
     * @param row the row array to measure; may be {@code null}
     * @return the length of {@code row}, or {@code 0} if {@code row} is {@code null}
     */
    @Override
    int length(final boolean[] row) {
        return row == null ? 0 : row.length;
    }

    /** Uses one byte per boolean array element to estimate parallel block sizes. */
    @Override
    int elementBytes() {
        return Byte.BYTES;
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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     *
     * java.util.concurrent.atomic.AtomicInteger trueCount = new java.util.concurrent.atomic.AtomicInteger();
     * matrix.forEach(value -> { if (value) trueCount.incrementAndGet(); });
     * // trueCount.get() is now 2
     *
     * java.util.concurrent.atomic.AtomicInteger visited = new java.util.concurrent.atomic.AtomicInteger();
     * matrix.forEach(value -> visited.incrementAndGet());
     * // visited.get() is now 4
     *
     * matrix.forEach((Throwables.BooleanConsumer<RuntimeException>) null); // throws IllegalArgumentException (null action)
     * BooleanMatrix.empty().forEach(value -> trueCount.incrementAndGet()); // no-op on empty matrix
     * }</pre>
     *
     * @param <E> the type of exception the action may throw
     * @param action the action to perform for each cell
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a cell
     * @see #forEach(int, int, int, int, Throwables.BooleanConsumer)
     * @see #map(Throwables.BooleanUnaryOperator)
     * @see #updateAll(Throwables.BooleanUnaryOperator)
     */
    public <E extends Exception> void forEach(final Throwables.BooleanConsumer<E> action) throws IllegalArgumentException, E {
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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {
     *     {true,  false, true},
     *     {false, true,  false},
     *     {true,  true,  true}
     * });
     *
     * java.util.List<Boolean> topLeft = new java.util.ArrayList<>();
     * Matrices.runWithParallelMode(ParallelMode.FORCE_OFF,
     *         () -> matrix.forEach(0, 2, 0, 2, value -> topLeft.add(value)));
     * // topLeft is now [true, false, false, true] (top-left 2x2, row-major)
     *
     * int[] bottomRowTrue = {0};
     * Matrices.runWithParallelMode(ParallelMode.FORCE_OFF,
     *         () -> matrix.forEach(2, 3, 0, 3, value -> { if (value) bottomRowTrue[0]++; }));
     * // bottomRowTrue[0] is now 3
     *
     * matrix.forEach(0, 9, 0, 3, value -> {});                                         // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * matrix.forEach(0, 2, 0, 2, (Throwables.BooleanConsumer<RuntimeException>) null); // throws IllegalArgumentException (null action)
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
     * @see #forEach(Throwables.BooleanConsumer)
     */
    public <E extends Exception> void forEach(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex,
            final Throwables.BooleanConsumer<E> action) throws IndexOutOfBoundsException, IllegalArgumentException, E {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);
        N.checkArgNotNull(action, cs.action);

        if (fromRowIndex == toRowIndex || fromColumnIndex == toColumnIndex) {
            return;
        }

        if (Matrices.shouldRunInParallel(this, ((long) (toRowIndex - fromRowIndex)) * (toColumnIndex - fromColumnIndex))) {
            Matrices.forEachCallbackBlock(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, Byte.BYTES, 1, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final boolean[] currentRow = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        action.accept(currentRow[j]);
                    }
                }
            });
        } else {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final boolean[] currentRow = a[i];

                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    action.accept(currentRow[j]);
                }
            }
        }
    }

    /**
     * Renders this matrix as a multi-line string (one row per line, e.g. {@code "[true, false]\n[false, true]"}); a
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
     * BooleanMatrix matrix1 = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * BooleanMatrix matrix2 = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * boolean sameHash = matrix1.hashCode() == matrix2.hashCode(); // true (same content)
     *
     * BooleanMatrix matrix3 = BooleanMatrix.wrap(new boolean[][] {{false, false}, {false, false}});
     * boolean sameHashForDifferentContent = matrix1.hashCode() == matrix3.hashCode(); // false for these values
     * BooleanMatrix.empty().hashCode();                                               // returns 1 (stable hash of the empty matrix)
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

        for (final boolean[] row : a) {
            result = 31 * result + java.util.Arrays.hashCode(row);
        }

        return result;
    }

    /**
     * Compares this matrix with the specified object by type, shape and cell values.
     * Only another {@code BooleanMatrix} with the same dimensions and equal corresponding cells
     * can be equal to this matrix. Both dimensions matter even when the matrices are empty.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix m1 = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * BooleanMatrix m2 = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * m1.equals(m2);             // returns true (same shape and content)
     *
     * BooleanMatrix m3 = BooleanMatrix.wrap(new boolean[][] {{true, true}, {false, true}});
     * m1.equals(m3);                                                // returns false (different content)
     * m1.equals(BooleanMatrix.wrap(new boolean[][] {{true, false}})); // returns false (different shape)
     * m1.equals((Object) null);                                     // returns false
     * m1.equals("not a matrix");                                    // returns false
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

        if (obj instanceof final BooleanMatrix another) {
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
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {false, true}});
     * matrix.toString();                                       // returns "[[true, false], [false, true]]"
     * BooleanMatrix.wrap(new boolean[][] {{true}}).toString();   // returns "[[true]]"
     *
     * BooleanMatrix.empty().toString();   // returns "[]"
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
    private abstract static class RowsBackedObjIterator extends ObjIteratorEx<Boolean> {
        /** The backing rows, or {@code null} once the iterator no longer needs them. */
        boolean[][] rows;

        RowsBackedObjIterator(final boolean[][] rows) {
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
