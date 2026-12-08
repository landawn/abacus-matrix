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
import com.landawn.abacus.util.Objectory;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.u.OptionalBoolean;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

/**
 * Matrix implementation backed by a rectangular {@code boolean[][]}.
 *
 * <p>This type specializes {@link AbstractMatrix} for {@code boolean} values while keeping the data in
 * a validated backing array. The constructor and {@link #wrap(boolean[]...)} copy the outer array but
 * share its row arrays. {@link #copyOf(boolean[]...)}, conversions, and mapping operations do not share mutable cell
 * storage with a non-empty source; {@code 0 x 0} operations returning {@code BooleanMatrix} reuse the shared
 * {@link #empty()} singleton (whereas {@link #toIntMatrix()} returns {@link IntMatrix#empty()}, and
 * {@link #boxed()} and {@link #mapToObj(Throwables.BooleanFunction, Class)} return a newly allocated typed
 * {@code 0 x 0} {@link Matrix}, since only {@link Matrix#empty()} and {@code Matrix.empty(Object.class)} share an
 * {@code Object}-typed singleton), while {@code 0 x N} and {@code N x 0} results keep their shape.</p>
 *
 * <p>Cells introduced by growth or reshaping default to {@code false} unless an overload accepts an
 * explicit fill value. Optional return values use {@link OptionalBoolean}.</p>
 *
 * <p>This is the {@code boolean} sibling of {@link ByteMatrix}, {@link IntMatrix}, {@link LongMatrix},
 * and the other primitive-element matrix classes in this package.</p>
 *
 * <p><b>Conversions:</b> {@link #toIntMatrix()} converts {@code false} to {@code 0} and {@code true} to {@code 1}
 * directly without boxing, and {@link #boxed()} produces a {@code Matrix<Boolean>}. Wider or floating-point
 * matrix representations can be obtained by chaining conversions on {@link #toIntMatrix()} or mapping explicitly
 * via {@link #mapToObj(Throwables.BooleanFunction, Class)}.</p>
 *
 * @see AbstractMatrix
 * @see Matrices
 * @see IntMatrix
 * @see LongMatrix
 * @see DoubleMatrix
 * @see FloatMatrix
 * @see ShortMatrix
 * @see ByteMatrix
 * @see CharMatrix
 * @see Matrix
 */
public final class BooleanMatrix extends AbstractMatrix<boolean[], BooleanList, Stream<Boolean>, Stream<Stream<Boolean>>, BooleanMatrix> {

    /** The shared {@code 0 x 0} boolean matrix returned by {@link #empty()} and public empty-array factories. */
    private static final BooleanMatrix EMPTY_BOOLEAN_MATRIX = new BooleanMatrix(new boolean[0][0]);

    /**
     * How many cells {@link #countTrue()}, {@link #allTrue()} and {@link #anyTrue()} scan per unit of the work estimate
     * passed to {@link Matrices#shouldRunInParallel(AbstractMatrix, long)}: under {@link ParallelMode#AUTO} they run in
     * parallel from 64 x {@code MIN_COUNT_FOR_PARALLEL} (524,288) cells.
     */
    private static final int COUNT_TRUE_CELLS_PER_WORK_UNIT = 64;

    /**
     * Constructs a {@code BooleanMatrix} backed by the supplied two-dimensional array.
     *
     * <p><b>&#9888;&#65039; Shared rows:</b> The outer array is copied, but its row arrays are shared.
     * Mutating a row element through either view is visible through the other; replacing a row in the
     * caller's outer array is not. Call {@link #copy()} for independently owned rows.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * boolean[][] data = {{true, false, true}, {false, true, false}};
     * BooleanMatrix matrix = new BooleanMatrix(data);
     * matrix.rowCount();               // returns 2
     * matrix.columnCount();            // returns 3
     * data[0][0] = false;              // also mutates the matrix (no defensive copy)
     * matrix.get(0, 0);                // returns false
     *
     * new BooleanMatrix(null);                                    // throws IllegalArgumentException
     * new BooleanMatrix(new boolean[0][0]).columnCount();         // returns 0
     * new BooleanMatrix(new boolean[][] {{true}, {true, false}}); // throws IllegalArgumentException (jagged rows)
     * }</pre>
     *
     * @param a the two-dimensional boolean array whose rows are shared, must not be {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row of {@code a} is {@code null}, or if the rows have
     *         different lengths (i.e. the array is not rectangular), or if two positions reference the same row array
     */
    public BooleanMatrix(final boolean[][] a) throws IllegalArgumentException {
        super(N.checkArgNotNull(a, cs.a), boolean.class);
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
        super(N.checkArgNotNull(a, cs.a), boolean.class, columnCount);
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
        super(N.checkArgNotNull(a, cs.a), boolean.class, columnCount, rowsAreKnownDistinct);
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

    /**
     * Returns the shared empty {@code 0x0} matrix instance.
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
     * @return the shared empty {@code BooleanMatrix} singleton
     */
    public static BooleanMatrix empty() {
        return EMPTY_BOOLEAN_MATRIX;
    }

    /**
     * Wraps the supplied two-dimensional boolean array as {@code BooleanMatrix}.
     *
     * <p><b>&#9888;&#65039; Shared rows:</b> For a non-empty input, the outer array is copied while its
     * row arrays remain shared. Cell changes are visible in both directions, but later row replacement
     * in the caller's outer array is not. A zero-row input is canonicalized to the shared empty matrix.</p>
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
     * @param a the two-dimensional boolean array to wrap, or zero rows for an empty matrix; must not be {@code null}
     * @return a new matrix sharing {@code a}'s rows, or the shared empty matrix if {@code a} has no rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row of {@code a} is {@code null}, or if the rows have
     *         different lengths (i.e. the array is not rectangular), or if two positions reference the same row array
     */
    public static BooleanMatrix wrap(final boolean[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);
        return a.length == 0 ? EMPTY_BOOLEAN_MATRIX : new BooleanMatrix(a);
    }

    /**
     * Creates a {@code BooleanMatrix} that owns a defensive deep copy of the supplied two-dimensional array.
     *
     * <p>For a non-empty input, unlike {@link #wrap(boolean[]...)}, which copies the outer array but shares the caller's rows,
     * this factory allocates a new outer array and clones every row. Subsequent modifications to {@code a}
     * (or its rows) are therefore <b>not</b> visible through the returned matrix, and vice versa. A zero-row
     * input is canonicalized to the shared empty matrix, so its outer-array identity is not retained.</p>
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
     * <p>Because every row is cloned, an input that repeats the same row array is accepted here,
     * while {@code wrap(...)} would reject it.</p>
     *
     * @param a the two-dimensional boolean array to copy, or zero rows for an empty matrix; must not be {@code null}
     * @return a new {@code BooleanMatrix} backed by a deep copy of {@code a}, or the shared empty matrix if {@code a} has no rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row of {@code a} is {@code null}, or if the rows have
     *         different lengths (i.e. the array is not rectangular)
     * @see #wrap(boolean[]...)
     * @see #copy()
     */
    public static BooleanMatrix copyOf(final boolean[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_BOOLEAN_MATRIX;
        }

        if (a.length == 1) {
            final boolean[] firstRow = a[0];
            N.checkArgument(firstRow != null, "Row 0 cannot be null");
            final int columnCount = firstRow.length;
            return columnCount == 0 ? new BooleanMatrix(new boolean[1][0], 0, true)
                    : new BooleanMatrix(new boolean[][] { firstRow.clone() }, columnCount, true);
        }

        // Snapshot the outer array once so concurrent mutation of `a` cannot swap a validated row
        // for null or a differently sized array between validation and cloning.
        final boolean[][] rows = a.clone();
        final boolean[] firstRow = rows[0];
        N.checkArgument(firstRow != null, "Row 0 cannot be null");
        final int columnCount = firstRow.length;

        for (int i = 1, len = rows.length; i < len; i++) {
            final boolean[] row = rows[i];

            if (row == null) {
                throw new IllegalArgumentException(formatMsg("Row {} cannot be null", i));
            }

            if (row.length != columnCount) {
                throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, columnCount, i, row.length));
            }
        }

        if (columnCount == 0) {
            // new boolean[rowCount][0] already allocates distinct zero-length row arrays.
            return wrapResult(new boolean[rows.length][0], 0);
        }

        for (int i = 0, len = rows.length; i < len; i++) {
            rows[i] = rows[i].clone();
        }

        return wrapResult(rows, columnCount);
    }

    /**
     * Creates a new {@code 1 x columnCount} matrix filled with pseudo-randomly generated boolean values.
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
     * @param columnCount the number of columns in the new matrix; must be {@code >= 0}
     * @return a new {@code BooleanMatrix} of dimensions {@code 1 x columnCount} filled with random values
     * @throws IllegalArgumentException if {@code columnCount} is negative
     * @see #random(int, int)
     */
    public static BooleanMatrix randomRow(final int columnCount) throws IllegalArgumentException {
        return random(1, columnCount);
    }

    /**
     * Creates a {@code 1 x columnCount} matrix using the caller-supplied random source, drawing one
     * {@link RandomGenerator#nextBoolean()} value per cell from left to right (row-major order).
     * Supplying the source makes generation reproducible when it has a fixed seed. When
     * {@code columnCount} is {@code 0}, the generator is not invoked.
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
     * @param columnCount the number of columns; must be non-negative
     * @param randomGenerator the random source; must not be {@code null}
     * @return the generated single-row matrix
     * @throws IllegalArgumentException if {@code columnCount} is negative, or if {@code randomGenerator} is {@code null}
     * @throws RuntimeException if {@code randomGenerator.nextBoolean()} fails while generating a matrix element
     * @see #randomRow(int)
     * @see #random(int, int, RandomGenerator)
     */
    public static BooleanMatrix randomRow(final int columnCount, final RandomGenerator randomGenerator) throws IllegalArgumentException, RuntimeException {
        return random(1, columnCount, randomGenerator);
    }

    /**
     * Creates a new matrix of the specified dimensions filled with pseudo-randomly generated boolean values.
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
     * @param rowCount the number of rows in the new matrix; must be {@code >= 0}
     * @param columnCount the number of columns in the new matrix; must be {@code >= 0}
     * @return a new {@code BooleanMatrix} of dimensions {@code rowCount × columnCount} filled with random values,
     *         or the shared {@link #empty()} instance when both dimensions are zero
     * @throws IllegalArgumentException if {@code rowCount} or {@code columnCount} is negative
     * @see #random(int, int, RandomGenerator)
     * @see #randomRow(int)
     */
    public static BooleanMatrix random(final int rowCount, final int columnCount) throws IllegalArgumentException {
        N.checkArgument(rowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.rowCount, rowCount);
        N.checkArgument(columnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.columnCount, columnCount);

        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_BOOLEAN_MATRIX;
        }

        final boolean[][] a = new boolean[rowCount][columnCount];

        if (columnCount == 0) {
            return wrapResult(a, 0);
        }

        // Unpack 64 independent random bits per nextLong() call instead of invoking nextBoolean() per cell.
        final ThreadLocalRandom rng = ThreadLocalRandom.current();
        long bits = 0L;
        int remainingBits = 0;

        for (final boolean[] row : a) {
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
        }

        return wrapResult(a, columnCount);
    }

    /**
     * Creates a matrix of random boolean values using the caller-supplied random source.
     * The source is consumed by one {@link RandomGenerator#nextBoolean()} call per cell in row-major order,
     * so a fixed seed reproduces the matrix. When either dimension is {@code 0} (zero elements), the
     * generator is not invoked.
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
     * @param rowCount the number of rows; must be non-negative
     * @param columnCount the number of columns; must be non-negative
     * @param randomGenerator the random source; must not be {@code null}
     * @return a matrix with the requested shape, including a shape-preserving {@code 0 x N} result,
     *         or the shared {@link #empty()} instance when both dimensions are zero
     * @throws IllegalArgumentException if {@code rowCount} or {@code columnCount} is negative, or if {@code randomGenerator} is {@code null}
     * @throws RuntimeException if {@code randomGenerator.nextBoolean()} fails while generating a matrix element
     * @see #random(int, int)
     * @see #randomRow(int, RandomGenerator)
     */
    public static BooleanMatrix random(final int rowCount, final int columnCount, final RandomGenerator randomGenerator)
            throws IllegalArgumentException, RuntimeException {
        N.checkArgument(rowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.rowCount, rowCount);
        N.checkArgument(columnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.columnCount, columnCount);
        N.checkArgNotNull(randomGenerator, cs.randomGenerator);

        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_BOOLEAN_MATRIX;
        }

        final boolean[][] a = new boolean[rowCount][columnCount];

        if (columnCount == 0) {
            return wrapResult(a, 0);
        }

        for (final boolean[] ea : a) {
            for (int i = 0; i < columnCount; i++) {
                ea[i] = randomGenerator.nextBoolean();
            }
        }

        return wrapResult(a, columnCount);
    }

    /**
     * Creates a square matrix from the specified main diagonal elements (upper-left to lower-right).
     * All other elements are set to {@code false}.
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
     * @param mainDiagonal the array of main diagonal elements; must not be {@code null}, but may be empty,
     *        in which case an empty matrix is returned
     * @return a square matrix with the specified main diagonal ({@code n × n} where {@code n}
     *         is the diagonal length), or an empty matrix if {@code mainDiagonal} is empty
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null}
     * @see #ofAntiDiagonal(boolean[])
     * @see #ofDiagonals(boolean[], boolean[])
     */
    public static BooleanMatrix ofMainDiagonal(final boolean[] mainDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(mainDiagonal, cs.mainDiagonal);

        return ofDiagonals(mainDiagonal, null);
    }

    /**
     * Creates a square matrix from the specified anti-diagonal elements (upper-right to lower-left).
     * All other elements are set to {@code false}.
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
     * @param antiDiagonal the array of anti-diagonal elements; must not be {@code null}, but may be empty,
     *        in which case an empty matrix is returned
     * @return a square matrix with the specified anti-diagonal ({@code n × n} where {@code n}
     *         is the diagonal length), or an empty matrix if {@code antiDiagonal} is empty
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null}
     * @see #ofMainDiagonal(boolean[])
     * @see #ofDiagonals(boolean[], boolean[])
     */
    public static BooleanMatrix ofAntiDiagonal(final boolean[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);

        return ofDiagonals(null, antiDiagonal);
    }

    /**
     * Creates a square matrix from the specified main diagonal and anti-diagonal elements.
     * All other elements are set to {@code false}. At least one array must be non-{@code null}; if both
     * arrays contain elements, they must have the same length. An empty array is treated the same as
     * {@code null} (absent), so passing one non-empty diagonal and one empty array uses only the
     * non-empty diagonal. The resulting matrix has dimensions {@code n × n} where {@code n} is the length
     * of the non-empty diagonal array. When both diagonals are provided and they overlap (at the
     * center element of an odd-sized matrix), the main diagonal value takes precedence.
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
     * @param mainDiagonal the array of main diagonal elements; may be {@code null} if {@code antiDiagonal} is non-{@code null};
     *        may be empty (treated equivalently to {@code null})
     * @param antiDiagonal the array of anti-diagonal elements; may be {@code null} if {@code mainDiagonal} is non-{@code null};
     *        may be empty (treated equivalently to {@code null})
     * @return a square matrix with the specified diagonals, or the shared {@link #empty()} matrix when both supplied diagonals
     *         are empty or one is {@code null} and the other is empty
     * @throws IllegalArgumentException if both {@code mainDiagonal} and {@code antiDiagonal} are {@code null}, or if both arrays are non-empty and have different lengths
     * @see #ofMainDiagonal(boolean[])
     * @see #ofAntiDiagonal(boolean[])
     */
    public static BooleanMatrix ofDiagonals(final boolean[] mainDiagonal, final boolean[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgument(mainDiagonal != null || antiDiagonal != null, "Both '{}' and '{}' cannot be null", cs.mainDiagonal, cs.antiDiagonal);

        final boolean hasMain = N.notEmpty(mainDiagonal);
        final boolean hasAnti = N.notEmpty(antiDiagonal);

        N.checkArgument(!hasMain || !hasAnti || mainDiagonal.length == antiDiagonal.length,
                "The lengths of 'mainDiagonal' and 'antiDiagonal' must be the same: mainDiagonal length={}, antiDiagonal length={}", N.len(mainDiagonal),
                N.len(antiDiagonal));

        if (!hasMain && !hasAnti) {
            return EMPTY_BOOLEAN_MATRIX;
        }

        final int len = hasMain ? mainDiagonal.length : antiDiagonal.length;
        final boolean[][] result = new boolean[len][len];

        if (hasMain && hasAnti) {
            for (int i = 0, j = len - 1; i < len; i++, j--) {
                final boolean[] row = result[i];
                // Write anti-diagonal first so main-diagonal wins at the center cell when len is odd.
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
     * Converts a boxed {@code Matrix<Boolean>} to a primitive {@code BooleanMatrix}.
     * {@code null} values in the input matrix are converted to {@code false}.
     *
     * <p>This method performs the opposite operation of {@link #boxed()}, converting
     * from object-based {@code Boolean} values to primitive {@code boolean} values. This conversion
     * improves memory efficiency and performance when working with large matrices.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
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
     * @param x the boxed {@code Matrix<Boolean>} to convert; must not be {@code null}
     * @return a new {@code BooleanMatrix} with primitive boolean values (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if {@code x} is {@code 0 x 0}
     * @throws IllegalArgumentException if {@code x} is {@code null}
     * @see #boxed()
     */
    public static BooleanMatrix unbox(final Matrix<Boolean> x) throws IllegalArgumentException {
        N.checkArgNotNull(x, cs.x);

        if (x.rowCount == 0 && x.columnCount == 0) {
            return EMPTY_BOOLEAN_MATRIX;
        }

        final boolean[][] result = new boolean[x.rowCount][x.columnCount];

        if (x.isEmpty()) {
            return wrapResult(result, x.columnCount);
        }

        // Read via Object[][] rather than Boolean[][] so erased Object[][]-backed Matrix<Boolean> inputs still work.
        final Object[][] src = x.a;

        if (Matrices.shouldRunInParallel(x, x.elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(x.rowCount, x.columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final Object[] srcRow = src[i];
                    final boolean[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        final Boolean v = (Boolean) srcRow[j];
                        resultRow[j] = v != null && v;
                    }
                }
            });
        } else {
            for (int i = 0; i < x.rowCount; i++) {
                final Object[] srcRow = src[i];
                final boolean[] resultRow = result[i];

                for (int j = 0; j < x.columnCount; j++) {
                    final Boolean v = (Boolean) srcRow[j];
                    resultRow[j] = v != null && v;
                }
            }
        }

        return wrapResult(result, x.columnCount);
    }

    /**
     * Returns the element at the specified row and column indices.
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
     * @return the boolean element at position {@code (rowIndex, columnIndex)}
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public boolean get(final int rowIndex, final int columnIndex) throws ArrayIndexOutOfBoundsException { // NOSONAR
        return a[rowIndex][columnIndex];
    }

    /**
     * Returns the element at the specified point.
     * This is a convenience method that accepts a Point object instead of separate row and column indices.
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
     * @param point the point containing row and column indices (must not be {@code null})
     * @return the boolean element at the specified point
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)},
     *         or if {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #get(int, int)
     */
    public boolean get(final Point point) throws IllegalArgumentException, ArrayIndexOutOfBoundsException { // NOSONAR
        N.checkArgNotNull(point, cs.point);

        return a[point.rowIndex()][point.columnIndex()];
    }

    /**
     * Sets the element at the specified row and column indices.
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
     * @param value the value to set
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public void set(final int rowIndex, final int columnIndex, final boolean value) throws ArrayIndexOutOfBoundsException {
        a[rowIndex][columnIndex] = value;
    }

    /**
     * Sets the element at the specified point to the given value.
     * This is a convenience method that accepts a Point object instead of separate row and column indices.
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
     * @param point the point containing row and column indices (must not be {@code null})
     * @param value the new boolean value to set at the specified point
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)},
     *         or if {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #set(int, int, boolean)
     */
    public void set(final Point point, final boolean value) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        a[point.rowIndex()][point.columnIndex()] = value;
    }

    /**
     * Returns the element directly above the specified position, or an empty {@link OptionalBoolean}
     * if the position is on the top edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalBoolean} is returned for the top
     * row instead of an out-of-bounds exception.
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
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalBoolean} containing the element at position {@code (rowIndex - 1, columnIndex)},
     *         or empty if {@code rowIndex == 0}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalBoolean valueAbove(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == 0 ? OptionalBoolean.empty() : OptionalBoolean.of(a[rowIndex - 1][columnIndex]);
    }

    /**
     * Returns the element directly below the specified position, or an empty {@link OptionalBoolean}
     * if the position is on the bottom edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalBoolean} is returned for the
     * bottom row instead of an out-of-bounds exception.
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
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalBoolean} containing the element at position {@code (rowIndex + 1, columnIndex)},
     *         or empty if {@code rowIndex == rowCount - 1}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalBoolean valueBelow(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == rowCount - 1 ? OptionalBoolean.empty() : OptionalBoolean.of(a[rowIndex + 1][columnIndex]);
    }

    /**
     * Returns the element directly to the left of the specified position, or an empty
     * {@link OptionalBoolean} if the position is on the leftmost edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalBoolean} is returned for the
     * leftmost column instead of an out-of-bounds exception.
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
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalBoolean} containing the element at position {@code (rowIndex, columnIndex - 1)},
     *         or empty if {@code columnIndex == 0}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalBoolean valueLeft(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == 0 ? OptionalBoolean.empty() : OptionalBoolean.of(a[rowIndex][columnIndex - 1]);
    }

    /**
     * Returns the element directly to the right of the specified position, or an empty
     * {@link OptionalBoolean} if the position is on the rightmost edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalBoolean} is returned for the
     * rightmost column instead of an out-of-bounds exception.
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
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalBoolean} containing the element at position {@code (rowIndex, columnIndex + 1)},
     *         or empty if {@code columnIndex == columnCount - 1}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalBoolean valueRight(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == columnCount - 1 ? OptionalBoolean.empty() : OptionalBoolean.of(a[rowIndex][columnIndex + 1]);
    }

    /**
     * Returns the specified row as a live reference to the underlying {@code boolean[]} storage.
     *
     * <p><b>&#9888;&#65039; Live view:</b> This method returns a reference to the internal array, not a copy.
     * Modifications to the returned array will affect the matrix. If you need an independent
     * copy, use {@link #rowCopy(int)} instead.</p>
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
     * @param rowIndex the index of the row to retrieve (0-based)
     * @return the specified row array (direct reference to internal storage)
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @see #rowCopy(int)
     */
    @Override
    public boolean[] rowView(final int rowIndex) throws IndexOutOfBoundsException {
        checkRowIndex(rowIndex);

        return a[rowIndex];
    }

    /**
     * Returns a defensive copy of the specified row as a new {@code boolean[]}.
     * Changes to the returned array do not affect this matrix and vice versa.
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
     * @param rowIndex the index of the row to retrieve (0-based)
     * @return a new boolean array containing the values from the specified row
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
     * Returns a defensive copy of the specified column as a new {@code boolean[]}.
     *
     * <p>Unlike {@link #rowView(int)}, this method always returns a new array copy since
     * columns are not stored contiguously in memory. Modifications to the returned array
     * will not affect the matrix.</p>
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
     * @param columnIndex the index of the column to retrieve (0-based)
     * @return a new boolean array containing the values from the specified column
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
     * Sets the values of the specified row by copying from the provided array.
     * All elements in the row are replaced with values from the provided array.
     *
     * <p>The values from the source array are copied into the matrix row.
     * The source array must have exactly the same length as the number of columns in the matrix.</p>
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
     * @param rowIndex the index of the row to set (0-based)
     * @param row the array of values to copy into the row; must have length equal to the number of columns
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @throws IllegalArgumentException if {@code row} is {@code null} or if {@code row.length} does not match the column count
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
     * @param columnIndex the index of the column to set (0-based)
     * @param column the array of values to copy into the column; must have length equal to the number of rows
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @throws IllegalArgumentException if {@code column} is {@code null} or if {@code column.length} does not match the row count
     */
    public void setColumn(final int columnIndex, final boolean[] column) throws IndexOutOfBoundsException, IllegalArgumentException {
        checkColumnIndex(columnIndex);
        N.checkArgNotNull(column, cs.column);
        N.checkArgument(column.length == rowCount, MSG_COLUMN_LENGTH_MISMATCH, rowCount, column.length);

        if (rowCount == 0) {
            return;
        }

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
     * Updates all elements in a row in-place by applying the specified operator to each element.
     * This modifies the matrix directly.
     *
     * <p>The operator is applied to each element in the specified row sequentially
     * from left to right (column {@code 0} to column {@code columnCount - 1}).</p>
     *
     * <p>If {@code operator} throws, updates already completed are retained; this method does not
     * roll back changes.</p>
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
     * matrix.updateRow(0, null);          // throws IllegalArgumentException (null operator)
     * }</pre>
     *
     * @param <E> the type of exception that the operator may throw
     * @param rowIndex the index of the row to update (0-based)
     * @param operator the operator to apply to each element in the row; receives the current
     *             element value and returns the new value
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while transforming a matrix element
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
     * Updates all elements in a column in-place by applying the specified operator to each element.
     * This modifies the matrix directly.
     *
     * <p>The operator is applied to each element in the specified column sequentially
     * from top to bottom (row {@code 0} to row {@code rowCount - 1}).</p>
     *
     * <p>If {@code operator} throws, updates already completed are retained; this method does not
     * roll back changes.</p>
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
     * matrix.updateColumn(0, null);          // throws IllegalArgumentException (null operator)
     * }</pre>
     *
     * @param <E> the type of exception that the operator may throw
     * @param columnIndex the index of the column to update (0-based)
     * @param operator the operator to apply to each element in the column; receives the current
     *             element value and returns the new value
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while transforming a matrix element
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
     * Returns a copy of the main diagonal elements (upper-left to lower-right).
     * Rectangular matrices are supported; the returned length is {@code min(rowCount, columnCount)}.
     *
     * <p>This method extracts the main diagonal elements at positions {@code (0,0), (1,1), (2,2), ...}.
     * The returned array is a copy; modifications to it will not affect the matrix.</p>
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
     * @return a new boolean array containing a copy of the main diagonal elements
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
     * Sets the elements on the main diagonal (upper-left to lower-right).
     * The diagonal array must have exactly {@code min(rowCount, columnCount)} elements.
     *
     * <p>This method sets the main diagonal elements at positions {@code (0,0), (1,1), (2,2), ...}.</p>
     *
     * <p>The supplied array may be one of this matrix's live backing rows (for example a value returned
     * by {@link #rowView(int) rowView(k)}): no defensive snapshot is needed because iteration {@code i} writes only
     * {@code (i, i)}, touching {@code rowView(k)} solely at {@code i == k} where {@code rowView(k)[k]}
     * is copied onto itself without disturbing any unread element.</p>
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
     * @param mainDiagonal the new values; length must equal {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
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
     * Updates the values on the main diagonal (upper-left to lower-right) by applying the specified operator.
     * Rectangular matrices are supported; exactly {@code min(rowCount, columnCount)} cells are updated.
     *
     * <p>If {@code operator} throws, updates already completed are retained; this method does not
     * roll back changes.</p>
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
     * @param <E> the type of exception that the operator may throw
     * @param operator the operator to apply to each diagonal element; receives the current element value and returns the new value
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while transforming a matrix element
     */
    public <E extends Exception> void updateMainDiagonal(final Throwables.BooleanUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        final int diagonalLength = diagonalLength();

        for (int i = 0; i < diagonalLength; i++) {
            a[i][i] = operator.applyAsBoolean(a[i][i]);
        }
    }

    /**
     * Returns a copy of the elements on the anti-diagonal (upper-right to lower-left).
     * Rectangular matrices are supported; the returned length is {@code min(rowCount, columnCount)}.
     *
     * <p>This method extracts the anti-diagonal (secondary diagonal) elements from
     * top-right toward the lower-left, at positions {@code (0,columnCount-1)},
     * {@code (1,columnCount-2)}, and so on.
     * The returned array is a copy; modifications to it will not affect the matrix.</p>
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
     * @return a new boolean array containing a copy of the anti-diagonal elements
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
     * Sets the elements on the anti-diagonal (upper-right to lower-left).
     * The diagonal array must have exactly {@code min(rowCount, columnCount)} elements.
     *
     * <p>This method sets the anti-diagonal (secondary diagonal) elements from
     * top-right toward the lower-left, at positions {@code (0,columnCount-1)},
     * {@code (1,columnCount-2)}, and so on.</p>
     *
     * <p>The supplied array may be one of this matrix's live backing rows (for example a value returned
     * by {@link #rowView(int)}); the values read are still the ones in place when this method was called.</p>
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
     * @param antiDiagonal the new values; length must equal {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
     */
    @Override
    public void setAntiDiagonal(final boolean[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);
        final int diagonalLength = diagonalLength();
        N.checkArgument(antiDiagonal.length == diagonalLength, MSG_DIAGONAL_LENGTH_MISMATCH, diagonalLength, antiDiagonal.length);

        if (diagonalLength == 0) {
            return;
        }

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
     * Updates the values on the anti-diagonal (upper-right to lower-left) by applying the specified operator.
     * Rectangular matrices are supported; exactly {@code min(rowCount, columnCount)} cells are updated.
     *
     * <p>If {@code operator} throws, updates already completed are retained; this method does not
     * roll back changes.</p>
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
     * @param <E> the type of exception that the operator may throw
     * @param operator the operator to apply to each anti-diagonal element; receives the current element value and returns the new value
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while transforming a matrix element
     */
    public <E extends Exception> void updateAntiDiagonal(final Throwables.BooleanUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        final int diagonalLength = diagonalLength();

        for (int i = 0; i < diagonalLength; i++) {
            a[i][columnCount - i - 1] = operator.applyAsBoolean(a[i][columnCount - i - 1]);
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
     * <p>If {@code operator} throws, updates already completed are retained; this method does not
     * roll back changes. Sequential traversal stops at the failing call. During parallel execution,
     * other callbacks may already be running when a failure occurs.</p>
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
     * @param <E> the type of exception that the operator may throw
     * @param operator the operator to apply to each element; receives the current element value
     *             and returns the new value
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while transforming a matrix element
     */
    public <E extends Exception> void updateAll(final Throwables.BooleanUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * Updates all elements in the matrix in-place based on their position (row and column indices).
     * This modifies the matrix directly.
     *
     * <p>The mapper receives the row and column indices for each element and returns the new value
     * for that position. This is useful for initializing matrices based on position patterns or
     * mathematical formulas. The operation may be performed in parallel for large matrices. If parallelized, the supplied function must be thread-safe.
     * When this operation is not parallelized, elements are processed in row-major order; when it is
     * parallelized, the encounter order is unspecified.</p>
     *
     * <p>If {@code mapper} throws, updates already completed are retained; this method does not
     * roll back changes. Sequential traversal stops at the failing call. During parallel execution,
     * other callbacks may already be running when a failure occurs.</p>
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
     * @param <E> the type of exception that the mapper may throw
     * @param mapper the function that receives row index and column index (0-based) and returns
     *             the new value for that position; the returned {@code Boolean} is unboxed, so it
     *             must not be {@code null}
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping matrix coordinates
     * @throws NullPointerException if {@code mapper} returns {@code null} for any position
     */
    public <E extends Exception> void updateAll(final Throwables.IntBiFunction<? extends Boolean, E> mapper)
            throws IllegalArgumentException, E, NullPointerException {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * Conditionally replaces elements in-place based on a predicate.
     * All elements that satisfy the predicate are replaced with the specified new value.
     * This modifies the matrix directly.
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When this operation is not parallelized, elements are processed in row-major order; when it is
     * parallelized, the encounter order is unspecified.</p>
     *
     * <p>If {@code predicate} throws, updates already completed are retained; this method does not
     * roll back changes. Sequential traversal stops at the failing call. During parallel execution,
     * other callbacks may already be running when a failure occurs.</p>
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
     * @param <E> the type of exception that the predicate may throw
     * @param predicate the condition to test each element; elements for which this returns
     *                  {@code true} will be replaced
     * @param newValue the value to use for replacing matching elements
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a matrix element
     */
    public <E extends Exception> void replaceIf(final Throwables.BooleanPredicate<E> predicate, final boolean newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * Conditionally replaces elements in-place based on their position (row and column indices).
     * Elements at positions that satisfy the predicate are replaced with the specified new value.
     * This modifies the matrix directly.
     *
     * <p>This is useful for position-based replacements such as setting diagonals, borders,
     * or specific regions. The operation may be performed in parallel for large matrices. If parallelized, the supplied function must be thread-safe.
     * When this operation is not parallelized, elements are processed in row-major order; when it is
     * parallelized, the encounter order is unspecified.</p>
     *
     * <p>Nonmatching positions perform no write.</p>
     *
     * <p>If {@code predicate} throws, updates already completed are retained; this method does not
     * roll back changes. Sequential traversal stops at the failing call. During parallel execution,
     * other callbacks may already be running when a failure occurs.</p>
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
     * @param <E> the type of exception that the predicate may throw
     * @param predicate the condition that tests row index and column index (0-based); elements
     *                  at positions for which this returns {@code true} will be replaced
     * @param newValue the value to use for replacing matching elements
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing matrix coordinates
     */
    public <E extends Exception> void replaceIf(final Throwables.IntBiPredicate<E> predicate, final boolean newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * Creates a new {@code BooleanMatrix} by applying a transformation function to each element.
     * The original matrix is not modified; a new matrix with transformed values is returned.
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     * If {@code mapper} throws, sequential traversal stops at the failing call; during parallel execution, other callbacks may already
     * be running when a failure occurs. This is the non-mutating counterpart to {@link #updateAll(Throwables.BooleanUnaryOperator)}.</p>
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
     * @param <E> the type of exception that the function may throw
     * @param mapper the function to apply to each element; receives the current element value
     *             and returns the transformed value
     * @return a new {@code BooleanMatrix} with transformed values (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if this matrix is {@code 0 x 0}
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping a matrix element
     * @see #updateAll(Throwables.BooleanUnaryOperator)
     */
    public <E extends Exception> BooleanMatrix map(final Throwables.BooleanUnaryOperator<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_BOOLEAN_MATRIX : wrapResult(new boolean[rowCount][columnCount], columnCount);
        }

        final boolean[][] result = new boolean[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final boolean[] row = a[i];
                    final boolean[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsBoolean(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final boolean[] row = a[i];
                final boolean[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = mapper.applyAsBoolean(row[j]);
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Creates a new {@code Matrix} by applying a function that converts boolean values to objects of type {@code R}.
     *
     * <p>This operation may be executed in parallel for better performance on large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     * If {@code mapper} throws, sequential traversal stops at the failing call; during parallel execution, other callbacks may already
     * be running when a failure occurs.</p>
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
     * @param <R> the type of elements in the resulting matrix
     * @param <E> the type of exception that the function may throw
     * @param mapper the function to convert boolean values to type {@code R}
     * @param targetElementType the {@code Class} object for type {@code R} (used to allocate the
     *        {@code R[][]} backing array); primitive scalar classes are normalized to their wrapper types,
     *        while array types retain their exact runtime component type and must have fewer than 254 dimensions
     *        so the two-dimensional backing array stays within the JVM 255-dimension limit; must not be {@code null}
     *        or {@code void.class}
     * @return a new {@code Matrix<R>} containing the converted values (preserving {@code 0 x N} and {@code N x 0} shapes)
     * @throws IllegalArgumentException if {@code mapper} or {@code targetElementType} is {@code null},
     *         or if {@code targetElementType} is {@code void.class} or an array type with 254 or more dimensions
     * @throws E if {@code mapper} throws while mapping a matrix element
     * @throws ArrayStoreException if a mapped value cannot be stored in an array of {@code targetElementType}
     *         (or its wrapper type for a primitive class)
     */
    public <R, E extends Exception> Matrix<R> mapToObj(final Throwables.BooleanFunction<? extends R, E> mapper, final Class<R> targetElementType)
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
                    final boolean[] row = a[i];
                    final R[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.apply(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final boolean[] row = a[i];
                final R[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = mapper.apply(row[j]);
                }
            }
        }

        return Matrix.newResult(result, targetElementType, columnCount);
    }

    /**
     * Fills all elements in the matrix with the specified value.
     * This method modifies the matrix in-place.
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
     * @param value the boolean value to fill the matrix with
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
     * Copies values into this matrix from another two-dimensional array, starting at position {@code (0, 0)}.
     * Equivalent to {@code copyFrom(0, 0, source)}.
     * The source array can be smaller than this matrix; only the overlapping region is copied.
     * If the source array is larger, only the portion that fits is copied. {@code null} rows in
     * {@code source} are skipped (the corresponding row of this matrix is left unchanged).
     * Source rows may be this matrix's own backing rows (for example arrays returned by {@link #rowView(int)});
     * overlapping copies still read every source value as it was when this method was called.
     * The matrix is modified in-place.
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
     * @param source the two-dimensional boolean array to copy values from; must not be {@code null}
     * @throws IllegalArgumentException if {@code source} is {@code null}
     * @see #copyFrom(int, int, boolean[][])
     */
    public void copyFrom(final boolean[][] source) throws IllegalArgumentException {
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
     * @param destRowIndex the target row index in this matrix (0-based, must satisfy {@code 0 <= destRowIndex <= rowCount})
     * @param destColumnIndex the target column index in this matrix (0-based, must satisfy {@code 0 <= destColumnIndex <= columnCount})
     * @param source the source array to copy values from; must not be {@code null}
     * @throws IndexOutOfBoundsException if {@code destRowIndex < 0} or {@code destRowIndex > rowCount},
     *         or if {@code destColumnIndex < 0} or {@code destColumnIndex > columnCount}
     * @throws IllegalArgumentException if {@code source} is {@code null}
     */
    public void copyFrom(final int destRowIndex, final int destColumnIndex, final boolean[][] source)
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

        final boolean[][] sourceSnapshot = snapshotRowsIfBackingRows(source, destRowIndex, destColumnIndex);
        final int maxCopyColumns = columnCount - destColumnIndex;

        for (int i = 0, minLen = Math.min(rowCount - destRowIndex, sourceSnapshot.length); i < minLen; i++) {
            // Read each source row once so a concurrent write cannot null it out after the check.
            final boolean[] srcRow = sourceSnapshot[i];

            if (srcRow != null) {
                final int copyLen = Math.min(srcRow.length, maxCopyColumns);
                final boolean[] dstRow = a[i + destRowIndex];

                if (copyLen > 0 && !(srcRow == dstRow && destColumnIndex == 0)) {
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
     * @return a copy of this matrix with full independence guarantee, or the shared {@link #empty()} instance
     *         if this matrix is {@code 0 x 0} (it has no cells to share)
     */
    @Override
    public BooleanMatrix copy() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_BOOLEAN_MATRIX;
        }

        if (columnCount == 0) {
            return wrapResult(new boolean[rowCount][0], 0);
        }

        final boolean[][] c = new boolean[rowCount][];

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
     * @return a new {@code BooleanMatrix} containing the specified rows (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if the result is {@code 0 x 0}
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     */
    @Override
    public BooleanMatrix copyRows(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        final int newRowCount = toRowIndex - fromRowIndex;

        if (newRowCount == 0 && columnCount == 0) {
            return EMPTY_BOOLEAN_MATRIX;
        }

        if (columnCount == 0) {
            return wrapResult(new boolean[newRowCount][0], 0);
        }

        final boolean[][] c = new boolean[newRowCount][];

        for (int i = fromRowIndex; i < toRowIndex; i++) {
            c[i - fromRowIndex] = a[i].clone();
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Creates a copy of a rectangular region from this matrix.
     * The returned matrix contains only the elements in the specified row and column range,
     * preserving their relative positions from the original matrix.
     *
     * <p>This method is useful for extracting sub-matrices or working with specific regions
     * of a larger matrix. The copy is independent of the original matrix - modifications to
     * either will not affect the other.</p>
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
     * @return a new {@code BooleanMatrix} containing the specified rectangular region (preserving {@code 0 x N}
     *         and {@code N x 0} shapes for empty slices), or the shared {@link #empty()} singleton if the result is {@code 0 x 0}
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         {@code fromRowIndex > toRowIndex}, {@code fromColumnIndex < 0},
     *         {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     */
    @Override
    public BooleanMatrix copyRegion(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex)
            throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        final int newRowCount = toRowIndex - fromRowIndex;
        final int newColumnCount = toColumnIndex - fromColumnIndex;

        if (newRowCount == 0 && newColumnCount == 0) {
            return EMPTY_BOOLEAN_MATRIX;
        }

        if (newRowCount == 0) {
            return wrapResult(new boolean[0][], newColumnCount);
        }

        if (newColumnCount == 0) {
            return wrapResult(new boolean[newRowCount][0], 0);
        }

        final boolean[][] c = new boolean[newRowCount][];

        if (fromColumnIndex == 0 && toColumnIndex == columnCount) {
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
     * anchored at the top-left corner of this matrix. New cells are filled with {@code false}.
     *
     * <ul>
     *   <li><b>If a dimension shrinks</b> — elements beyond the new boundary are discarded
     *       (excess rows removed from the bottom, excess columns removed from the right).</li>
     *   <li><b>If a dimension grows</b> — new cells are filled with {@code false}.</li>
     *   <li><b>Mixed case</b> — each dimension is treated independently, so it is valid
     *       to grow rows while truncating columns, or vice versa.</li>
     * </ul>
     *
     * <p>The original matrix is never modified; the result has independent cell storage.</p>
     *
     * <p><b>Comparison with {@link #pad(int, int, int, int)}:</b>
     * {@code resize} takes <em>absolute</em> target dimensions and may truncate existing content.
     * {@code pad} takes <em>relative</em> padding amounts per edge and <em>never truncates</em>.
     * Use {@code pad} when the entire original content must be preserved.</p>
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
     * @param newRowCount the row count of the returned matrix; must be {@code >= 0}
     * @param newColumnCount the column count of the returned matrix; must be {@code >= 0}
     * @return a new {@code BooleanMatrix} with the specified dimensions (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if both dimensions are zero
     * @throws IllegalArgumentException if {@code newRowCount} or {@code newColumnCount} is negative
     * @see #resize(int, int, boolean)
     * @see #pad(int, int, int, int)
     */
    @Override
    public BooleanMatrix resize(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        return resize(newRowCount, newColumnCount, false);
    }

    /**
     * Returns a new matrix whose dimensions are exactly {@code newRowCount × newColumnCount},
     * anchored at the top-left corner of this matrix.
     *
     * <ul>
     *   <li><b>If a dimension shrinks</b> — elements beyond the new boundary are discarded.
     *       If neither dimension grows, {@code defaultValue} is not used.</li>
     *   <li><b>If a dimension grows</b> — new cells are filled with {@code defaultValue}.</li>
     *   <li><b>Mixed case</b> — each dimension is treated independently, so it is valid
     *       to grow rows while truncating columns, or vice versa.</li>
     * </ul>
     *
     * <p>The original matrix is never modified; the result has independent cell storage.</p>
     *
     * <p><b>Comparison with {@link #pad(int, int, int, int, boolean)}:</b>
     * {@code resize} takes <em>absolute</em> target dimensions and may truncate existing content.
     * {@code pad} takes <em>relative</em> padding amounts per edge and <em>never truncates</em>.
     * Use {@code pad} when the entire original content must be preserved.</p>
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
     * @param newRowCount the row count of the returned matrix; must be {@code >= 0}
     * @param newColumnCount the column count of the returned matrix; must be {@code >= 0}
     * @param defaultValue the value used to fill cells that are added when a dimension grows;
     *        ignored when neither dimension grows
     * @return a new {@code BooleanMatrix} with the specified dimensions (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if both dimensions are zero
     * @throws IllegalArgumentException if {@code newRowCount} or {@code newColumnCount} is negative
     * @see #resize(int, int)
     * @see #pad(int, int, int, int, boolean)
     */
    public BooleanMatrix resize(final int newRowCount, final int newColumnCount, final boolean defaultValue) throws IllegalArgumentException {
        N.checkArgument(newRowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newRowCount, newRowCount);
        N.checkArgument(newColumnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newColumnCount, newColumnCount);

        if (newRowCount <= rowCount && newColumnCount <= columnCount) {
            return copyRegion(0, newRowCount, 0, newColumnCount);
        }

        if (newRowCount == 0) {
            return wrapResult(new boolean[0][], newColumnCount);
        }

        if (newColumnCount == 0) {
            return wrapResult(new boolean[newRowCount][0], 0);
        }

        final boolean[][] b = new boolean[newRowCount][];
        final int copiedRows = Math.min(rowCount, newRowCount);
        final boolean fillNewColumns = defaultValue && columnCount < newColumnCount;

        for (int i = 0; i < copiedRows; i++) {
            final boolean[] row = java.util.Arrays.copyOf(a[i], newColumnCount);

            if (fillNewColumns) {
                java.util.Arrays.fill(row, columnCount, newColumnCount, true);
            }

            b[i] = row;
        }

        for (int i = copiedRows; i < newRowCount; i++) {
            final boolean[] row = new boolean[newColumnCount];

            if (defaultValue) {
                java.util.Arrays.fill(row, true);
            }

            b[i] = row;
        }

        return wrapResult(b, newColumnCount);
    }

    /**
     * Returns a new matrix formed by surrounding this matrix with padding on all four edges.
     * New cells are filled with {@code false}.
     *
     * <p>Unlike {@link #resize(int, int)}, this method <b>never truncates</b>: the entire content
     * of this matrix is always present in the result. Each parameter specifies how many rows or
     * columns of padding to add on that edge. The original matrix occupies the interior starting
     * at row {@code padTop}, column {@code padLeft}.</p>
     *
     * <p>Result dimensions:</p>
     * <ul>
     *   <li>Rows: {@code padTop + this.rowCount + padBottom}</li>
     *   <li>Columns: {@code padLeft + this.columnCount + padRight}</li>
     * </ul>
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
     * @param padTop number of padding rows to add above the original matrix; must be {@code >= 0}
     * @param padBottom number of padding rows to add below the original matrix; must be {@code >= 0}
     * @param padLeft number of padding columns to add to the left of the original matrix; must be {@code >= 0}
     * @param padRight number of padding columns to add to the right of the original matrix; must be {@code >= 0}
     * @return a new {@code BooleanMatrix} with dimensions {@code (padTop + rowCount + padBottom) × (padLeft + columnCount + padRight)}
     *         (preserving {@code 0 x N} and {@code N x 0} shapes), or the shared {@link #empty()} instance if the result is {@code 0 x 0}
     * @throws IllegalArgumentException if any padding parameter is negative or a resulting dimension overflows {@code int}
     * @see #pad(int, int, int, int, boolean)
     * @see #resize(int, int)
     */
    @Override
    public BooleanMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight) throws IllegalArgumentException {
        return pad(padTop, padBottom, padLeft, padRight, false);
    }

    /**
     * Returns a new matrix formed by surrounding this matrix with padding on all four edges.
     * New cells are filled with {@code defaultValue}.
     *
     * <p>Unlike {@link #resize(int, int, boolean)}, this method <b>never truncates</b>: the entire
     * content of this matrix is always present in the result. Each parameter specifies how many
     * rows or columns of padding to add on that edge. The original matrix occupies the interior
     * starting at row {@code padTop}, column {@code padLeft}.</p>
     *
     * <p>Result dimensions:</p>
     * <ul>
     *   <li>Rows: {@code padTop + this.rowCount + padBottom}</li>
     *   <li>Columns: {@code padLeft + this.columnCount + padRight}</li>
     * </ul>
     *
     * <p><b>Typical uses:</b> border padding in image/grid processing, adding margins around
     * a data region, marking regions with sentinel values.</p>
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
     * @param padTop number of padding rows to add above the original matrix; must be {@code >= 0}
     * @param padBottom number of padding rows to add below the original matrix; must be {@code >= 0}
     * @param padLeft number of padding columns to add to the left of the original matrix; must be {@code >= 0}
     * @param padRight number of padding columns to add to the right of the original matrix; must be {@code >= 0}
     * @param defaultValue the value to fill all new padding cells with
     * @return a new {@code BooleanMatrix} with dimensions {@code (padTop + rowCount + padBottom) × (padLeft + columnCount + padRight)}
     *         (preserving {@code 0 x N} and {@code N x 0} shapes), or the shared {@link #empty()} instance if the result is {@code 0 x 0}
     * @throws IllegalArgumentException if any padding parameter is negative or a resulting dimension overflows {@code int}
     * @see #pad(int, int, int, int)
     * @see #resize(int, int, boolean)
     */
    public BooleanMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight, final boolean defaultValue)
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
        final boolean[][] b = new boolean[newRowCount][newColumnCount];

        if (newRowCount == 0 || newColumnCount == 0) {
            return wrapResult(b, newColumnCount);
        }

        if (defaultValue) {
            for (int i = 0; i < padTop; i++) {
                java.util.Arrays.fill(b[i], true);
            }
        }

        final int rightStart = padLeft + columnCount;

        for (int i = 0; i < rowCount; i++) {
            final boolean[] dstRow = b[padTop + i];

            if (columnCount > 0) {
                System.arraycopy(a[i], 0, dstRow, padLeft, columnCount);
            }

            if (defaultValue) {
                if (padLeft > 0) {
                    java.util.Arrays.fill(dstRow, 0, padLeft, true);
                }

                if (padRight > 0) {
                    java.util.Arrays.fill(dstRow, rightStart, newColumnCount, true);
                }
            }
        }

        if (defaultValue) {
            for (int i = padTop + rowCount; i < newRowCount; i++) {
                java.util.Arrays.fill(b[i], true);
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
     * Reverses the order of rows in-place (vertical flip).
     * This modifies the current matrix; the order of rows is reversed top-to-bottom
     * while the order of elements within each row remains unchanged.
     *
     * <p>This is an in-place operation that modifies the current matrix.
     * Row arrays are reordered by swapping references rather than copying their contents, so any
     * previously obtained {@link #rowView(int)} retains its values and refers to the reflected row
     * position afterward. For a non-destructive version that returns a new matrix, use {@link #flipVertically()}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * BooleanMatrix matrix = BooleanMatrix.wrap(new boolean[][] {{true, false}, {true, true}, {false, true}});
     * matrix.flipVerticallyInPlace();   // reverses the row order in place
     * matrix.get(0, 0);                 // returns false (was the bottom row)
     * matrix.get(0, 1);                 // returns true
     * matrix.get(2, 0);                 // returns true  (was the top row)
     *
     * BooleanMatrix empty = BooleanMatrix.empty();
     * empty.flipVerticallyInPlace();    // no-op on empty matrix
     * empty.isEmpty();                  // returns true
     * }</pre>
     *
     * @see #flipVertically()
     * @see #flipHorizontallyInPlace()
     */
    @Override
    public void flipVerticallyInPlace() {
        for (int l = 0, h = rowCount - 1; l < h; l++, h--) {
            final boolean[] tmp = a[l];
            a[l] = a[h];
            a[h] = tmp;
        }
    }

    /**
     * Creates a horizontally flipped copy of this matrix.
     * Each row is reversed left-to-right (the leftmost element becomes rightmost).
     * Creates a new matrix; the original matrix is not modified.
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
     * @return a new {@code BooleanMatrix} with each row reversed (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if this matrix is {@code 0 x 0}
     * @see #flipHorizontallyInPlace()
     * @see #flipVertically()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public BooleanMatrix flipHorizontally() {
        if (columnCount < 2) {
            return copy();
        }

        final boolean[][] c = new boolean[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final boolean[] src = a[i];
            final boolean[] dst = new boolean[columnCount];

            for (int j = 0, k = columnCount - 1; j < columnCount; j++, k--) {
                dst[j] = src[k];
            }

            c[i] = dst;
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Returns a new matrix that is a vertical flip of this matrix (rows in reversed order).
     * The rows are reversed top-to-bottom (the topmost row becomes bottommost).
     * Creates a new matrix; the original matrix is not modified.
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
     * @return a new {@code BooleanMatrix} with rows reversed (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if this matrix is {@code 0 x 0}
     * @see #flipVerticallyInPlace()
     * @see #flipHorizontally()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public BooleanMatrix flipVertically() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_BOOLEAN_MATRIX;
        }

        if (columnCount == 0) {
            return wrapResult(new boolean[rowCount][0], 0);
        }

        final boolean[][] c = new boolean[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            c[i] = a[rowCount - 1 - i].clone();
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Returns a new matrix that is this matrix rotated 90 degrees clockwise.
     * The resulting matrix has dimensions swapped (rows become columns), with the first
     * row of the result being the first column of the original read from bottom to top.
     * Creates a new matrix; the original matrix is not modified.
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
     * @return a new matrix rotated 90 degrees clockwise (dimensions {@code columnCount × rowCount});
     *         an {@code N x 0} matrix becomes {@code 0 x N}, a {@code 0 x N} matrix becomes {@code N x 0},
     *         and a {@code 0 x 0} matrix returns the shared {@link #empty()} instance
     * @see #rotate180()
     * @see #rotate270()
     * @see #transpose()
     */
    @Override
    public BooleanMatrix rotate90() {
        if (columnCount == 0) {
            return rowCount == 0 ? EMPTY_BOOLEAN_MATRIX : wrapResult(new boolean[0][], rowCount);
        }

        final boolean[][] c = new boolean[columnCount][rowCount];

        if (rowCount == 0) {
            return wrapResult(c, 0);
        }

        if (shouldTileTranspose(rowCount, columnCount)) {
            // Put whichever matrix has more rows on the outer tile loop so its row headers are swept once,
            // while keeping destination row i outer inside each tile for sequential writes into dstRow.
            if (rowCount <= columnCount) {
                for (int bi = 0; bi < columnCount;) {
                    final int iEnd = columnCount - bi > TRANSPOSE_TILE_SIZE ? bi + TRANSPOSE_TILE_SIZE : columnCount;

                    for (int bj = 0; bj < rowCount;) {
                        final int jEnd = rowCount - bj > TRANSPOSE_TILE_SIZE ? bj + TRANSPOSE_TILE_SIZE : rowCount;

                        for (int i = bi; i < iEnd; i++) {
                            final boolean[] dstRow = c[i];

                            for (int j = bj; j < jEnd; j++) {
                                dstRow[j] = a[rowCount - j - 1][i];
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
                            final boolean[] dstRow = c[i];

                            for (int j = bj; j < jEnd; j++) {
                                dstRow[j] = a[rowCount - j - 1][i];
                            }
                        }

                        bi = iEnd;
                    }

                    bj = jEnd;
                }
            }
        } else if (rowCount <= columnCount) {
            // Untiled: keep the longer axis inner so narrow 2-row or 2-column inputs do not spin on a tiny inner loop.
            for (int j = 0; j < rowCount; j++) {
                final boolean[] srcRow = a[rowCount - j - 1];

                for (int i = 0; i < columnCount; i++) {
                    c[i][j] = srcRow[i];
                }
            }
        } else {
            for (int i = 0; i < columnCount; i++) {
                final boolean[] dstRow = c[i];

                for (int j = 0; j < rowCount; j++) {
                    dstRow[j] = a[rowCount - j - 1][i];
                }
            }
        }

        return wrapResult(c, rowCount);
    }

    /**
     * Returns a new matrix that is this matrix rotated 180 degrees.
     * This is equivalent to flipping both horizontally and vertically, reversing the
     * order of all elements. The resulting matrix has the same dimensions as the original.
     * Creates a new matrix; the original matrix is not modified.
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
     * @return a new matrix rotated 180 degrees (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if this matrix is {@code 0 x 0}
     * @see #rotate90()
     * @see #rotate270()
     */
    @Override
    public BooleanMatrix rotate180() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_BOOLEAN_MATRIX;
        }

        if (columnCount == 0) {
            return wrapResult(new boolean[rowCount][0], 0);
        }

        final boolean[][] c = new boolean[rowCount][];

        if (columnCount == 1) {
            for (int i = 0; i < rowCount; i++) {
                c[i] = a[rowCount - i - 1].clone();
            }
        } else {
            for (int i = 0; i < rowCount; i++) {
                final boolean[] src = a[rowCount - i - 1];
                final boolean[] dst = new boolean[columnCount];

                for (int j = 0, k = columnCount - 1; j < columnCount; j++, k--) {
                    dst[j] = src[k];
                }

                c[i] = dst;
            }
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Returns a new matrix that is this matrix rotated 270 degrees clockwise (or 90 degrees counter-clockwise).
     * The resulting matrix has dimensions swapped (rows become columns), with the first
     * row of the result being the last column of the original read from top to bottom.
     * Creates a new matrix; the original matrix is not modified.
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
     * @return a new matrix rotated 270 degrees clockwise (dimensions {@code columnCount × rowCount});
     *         an {@code N x 0} matrix becomes {@code 0 x N}, a {@code 0 x N} matrix becomes {@code N x 0},
     *         and a {@code 0 x 0} matrix returns the shared {@link #empty()} instance
     * @see #rotate90()
     * @see #rotate180()
     * @see #transpose()
     */
    @Override
    public BooleanMatrix rotate270() {
        if (columnCount == 0) {
            return rowCount == 0 ? EMPTY_BOOLEAN_MATRIX : wrapResult(new boolean[0][], rowCount);
        }

        final boolean[][] c = new boolean[columnCount][rowCount];

        if (rowCount == 0) {
            return wrapResult(c, 0);
        }

        if (shouldTileTranspose(rowCount, columnCount)) {
            // Put whichever matrix has more rows on the outer tile loop so its row headers are swept once,
            // while keeping destination row i outer inside each tile for sequential writes into dstRow.
            if (rowCount <= columnCount) {
                for (int bi = 0; bi < columnCount;) {
                    final int iEnd = columnCount - bi > TRANSPOSE_TILE_SIZE ? bi + TRANSPOSE_TILE_SIZE : columnCount;

                    for (int bj = 0; bj < rowCount;) {
                        final int jEnd = rowCount - bj > TRANSPOSE_TILE_SIZE ? bj + TRANSPOSE_TILE_SIZE : rowCount;

                        for (int i = bi; i < iEnd; i++) {
                            final boolean[] dstRow = c[i];
                            final int srcCol = columnCount - i - 1;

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
                            final boolean[] dstRow = c[i];
                            final int srcCol = columnCount - i - 1;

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
            // Untiled: keep the longer axis inner so narrow 2-row or 2-column inputs do not spin on a tiny inner loop.
            for (int j = 0; j < rowCount; j++) {
                final boolean[] srcRow = a[j];

                for (int i = 0; i < columnCount; i++) {
                    c[i][j] = srcRow[columnCount - i - 1];
                }
            }
        } else {
            for (int i = 0; i < columnCount; i++) {
                final boolean[] dstRow = c[i];
                final int srcCol = columnCount - i - 1;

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
     * @return a new matrix with dimensions {@code columnCount × rowCount}; an {@code N x 0} matrix becomes {@code 0 x N},
     *         a {@code 0 x N} matrix becomes {@code N x 0}, and a {@code 0 x 0} matrix returns the shared {@link #empty()} instance
     */
    @Override
    public BooleanMatrix transpose() {
        if (columnCount == 0) {
            return rowCount == 0 ? EMPTY_BOOLEAN_MATRIX : wrapResult(new boolean[0][], rowCount);
        }

        final boolean[][] c = new boolean[columnCount][rowCount];

        if (rowCount == 0) {
            return wrapResult(c, 0);
        }

        if (shouldTileTranspose(rowCount, columnCount)) {
            // Put whichever matrix has more rows on the outer tile loop so its row headers are swept once,
            // while keeping destination row i outer inside each tile for sequential writes into dstRow.
            if (rowCount <= columnCount) {
                for (int bi = 0; bi < columnCount;) {
                    final int iEnd = columnCount - bi > TRANSPOSE_TILE_SIZE ? bi + TRANSPOSE_TILE_SIZE : columnCount;

                    for (int bj = 0; bj < rowCount;) {
                        final int jEnd = rowCount - bj > TRANSPOSE_TILE_SIZE ? bj + TRANSPOSE_TILE_SIZE : rowCount;

                        for (int i = bi; i < iEnd; i++) {
                            final boolean[] dstRow = c[i];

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
                            final boolean[] dstRow = c[i];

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
            // Untiled: keep the longer axis inner so narrow 2-row or 2-column inputs do not spin on a tiny inner loop.
            for (int j = 0; j < rowCount; j++) {
                final boolean[] srcRow = a[j];

                for (int i = 0; i < columnCount; i++) {
                    c[i][j] = srcRow[i];
                }
            }
        } else {
            for (int i = 0; i < columnCount; i++) {
                final boolean[] dstRow = c[i];

                for (int j = 0; j < rowCount; j++) {
                    dstRow[j] = a[j][i];
                }
            }
        }

        return wrapResult(c, rowCount);
    }

    /**
     * Reshapes this matrix to the specified dimensions.
     * Elements are read from the original matrix in row-major order (row by row, left to right)
     * and placed into the new matrix shape in the same order. The new shape must have at least
     * as many total elements as the original ({@code (long) newRowCount * newColumnCount >= elementCount()}).
     *
     * <p>If the new shape has greater capacity than the number of source elements, trailing positions
     * in the result are left as {@code false}. The original matrix is not modified.</p>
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
     * @param newRowCount the number of rows in the reshaped matrix; must be non-negative
     * @param newColumnCount the number of columns in the reshaped matrix; must be non-negative
     * @return a new {@code BooleanMatrix} with the specified dimensions (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if both dimensions are zero
     * @throws IllegalArgumentException if {@code newRowCount} or {@code newColumnCount} is negative, or if the new shape is too small
     *         to hold every existing element
     */
    @Override
    public BooleanMatrix reshapeAndPad(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        N.checkArgument(newRowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newRowCount, newRowCount);
        N.checkArgument(newColumnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newColumnCount, newColumnCount);
        N.checkArgument((long) newRowCount * newColumnCount >= elementCount, "New shape [{}x{}={}] is too small to hold all {} elements", newRowCount,
                newColumnCount, (long) newRowCount * newColumnCount, elementCount);

        if (newRowCount == rowCount && newColumnCount == columnCount) {
            return copy();
        }

        if (newRowCount == 0 && newColumnCount == 0) {
            return EMPTY_BOOLEAN_MATRIX;
        }

        if (newRowCount == 0 || newColumnCount == 0 || isEmpty()) {
            return wrapResult(new boolean[newRowCount][newColumnCount], newColumnCount);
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

        final boolean[][] c = new boolean[newRowCount][newColumnCount];
        final int rowLen = (int) Math.min(newRowCount, ceilDiv(elementCount, newColumnCount));

        if (rowCount == 1) {
            final boolean[] src = a[0];

            for (int i = 0; i < rowLen; i++) {
                System.arraycopy(src, i * newColumnCount, c[i], 0, (int) Math.min(newColumnCount, elementCount - (long) i * newColumnCount));
            }
        } else {
            // Both sides advance in row-major order, so the relayout is a sequence of
            // contiguous-run copies tracked by a (srcRow, srcColumn) cursor.
            int srcRow = 0;
            int srcColumn = 0;
            boolean[] src = a[0];

            for (int i = 0; i < rowLen; i++) {
                final boolean[] dstRow = c[i];
                final int rowLength = (int) Math.min(newColumnCount, elementCount - (long) i * newColumnCount);
                int copied = 0;

                while (copied < rowLength) {
                    final int chunk = Math.min(columnCount - srcColumn, rowLength - copied);
                    System.arraycopy(src, srcColumn, dstRow, copied, chunk);
                    copied += chunk;
                    srcColumn += chunk;

                    if (srcColumn == columnCount) {
                        srcColumn = 0;
                        src = ++srcRow < rowCount ? a[srcRow] : null;
                    }
                }
            }
        }

        return wrapResult(c, newColumnCount);
    }

    /**
     * Repeats each element in the matrix the specified number of times in both dimensions.
     * Each element is expanded into a {@code rowRepeats × columnRepeats} block.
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
     * @param rowRepeats number of times to repeat each element vertically; must be {@code > 0}
     * @param columnRepeats number of times to repeat each element horizontally; must be {@code > 0}
     * @return a new {@code BooleanMatrix} with dimensions {@code (rowCount * rowRepeats) × (columnCount * columnRepeats)}
     *         (preserving multiplied {@code 0 x N} and {@code N x 0} shapes), or the shared {@link #empty()} instance if this matrix is {@code 0 x 0}
     * @throws IllegalArgumentException if {@code rowRepeats} or {@code columnRepeats} is not positive,
     *         or if either resulting dimension would overflow {@code Integer.MAX_VALUE}
     * @see #repeatMatrix(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repelem.html">MATLAB repelem function</a>
     */
    @Override
    public BooleanMatrix repeatElements(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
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
            return EMPTY_BOOLEAN_MATRIX;
        }

        if (isEmpty()) {
            return wrapResult(new boolean[newRowCount][newColumnCount], newColumnCount);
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
                    for (int j = 0, offset = 0; j < columnCount; j++, offset += columnRepeats) {
                        // Freshly allocated rows are already false, so only true cells need filling.
                        if (aa[j]) {
                            for (int r = 0; r < columnRepeats; r++) {
                                fr[offset + r] = true;
                            }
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
     * Repeats the entire matrix the specified number of times in both dimensions.
     * The matrix is repeated {@code rowRepeats} times vertically and {@code columnRepeats} times horizontally.
     *
     * <p>Zero-row or zero-column matrices retain the multiplied dimensions, even though they contain no cells.</p>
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
     * @param rowRepeats number of times to repeat the matrix vertically; must be {@code > 0}
     * @param columnRepeats number of times to repeat the matrix horizontally; must be {@code > 0}
     * @return a new {@code BooleanMatrix} with dimensions {@code (rowCount * rowRepeats) × (columnCount * columnRepeats)}
     *         (preserving multiplied {@code 0 x N} and {@code N x 0} shapes), or the shared {@link #empty()} instance if this matrix is {@code 0 x 0}
     * @throws IllegalArgumentException if {@code rowRepeats} or {@code columnRepeats} is not positive,
     *         or if either resulting dimension would overflow {@code Integer.MAX_VALUE}
     * @see #repeatElements(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repmat.html">MATLAB repmat function</a>
     */
    @Override
    public BooleanMatrix repeatMatrix(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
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
            return EMPTY_BOOLEAN_MATRIX;
        }

        if (isEmpty()) {
            return wrapResult(new boolean[newRowCount][newColumnCount], newColumnCount);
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
     * Returns a new {@link BooleanList} containing all elements of this matrix in row-major order.
     * The returned list owns its data; modifications to it do not affect this matrix.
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
     * @return a new {@code BooleanList} of all elements in row-major order
     * @throws IllegalStateException if {@code (long) rowCount * columnCount > Integer.MAX_VALUE}
     * @see #rowMajorStream()
     */
    @Override
    public BooleanList flatten() throws IllegalStateException {
        if (isEmpty()) {
            return new BooleanList();
        }

        if (rowCount == 1) {
            return BooleanList.of(a[0].clone());
        }

        // Check for overflow before allocation
        if (elementCount > Integer.MAX_VALUE) {
            throw new IllegalStateException("Matrix too large to flatten: " + rowCount + " x " + columnCount);
        }

        final boolean[] c = new boolean[(int) elementCount];

        for (int i = 0, offset = 0; i < rowCount; i++, offset += columnCount) {
            System.arraycopy(a[i], 0, c, offset, columnCount);
        }

        return BooleanList.of(c);
    }

    /**
     * Exposes the elements of this matrix to {@code action} as a single one-dimensional array
     * laid out in row-major order, then propagates any modifications back into the matrix.
     *
     * <p>This enables operations that need all matrix elements together (e.g., sorting all
     * elements across the entire matrix). The shape of this matrix is preserved; only element
     * values change.</p>
     *
     * <p>The action receives a temporary array. Its mutations are copied back only if the action
     * returns normally; if the action throws, those mutations are discarded. An action is not invoked
     * when this matrix has zero rows, while an {@code n x 0} matrix with {@code n > 0} invokes it once
     * with an empty array.</p>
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
     * @param <E> the type of exception that the operation may throw
     * @param action the operation to apply to the temporary flattened array; must not be {@code null}
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws IllegalStateException if {@code elementCount()} exceeds {@link Integer#MAX_VALUE}
     * @throws E if {@code action} throws while modifying the temporary flattened array
     * @see Arrays#mutateViaFlatArray(boolean[][], Throwables.Consumer)
     */
    @Override
    public <E extends Exception> void mutateViaFlatArray(final Throwables.Consumer<? super boolean[], E> action)
            throws IllegalArgumentException, IllegalStateException, E {
        N.checkArgNotNull(action, cs.action);

        if (rowCount == 0) {
            return;
        }

        if (elementCount > Integer.MAX_VALUE) {
            throw new IllegalStateException("Matrix too large to flatten: " + rowCount + " x " + columnCount);
        }

        if (columnCount == 0) {
            action.accept(new boolean[0]);
            return;
        }

        final boolean[] flat = new boolean[(int) elementCount];

        for (int i = 0, offset = 0; i < rowCount; i++, offset += columnCount) {
            System.arraycopy(a[i], 0, flat, offset, columnCount);
        }

        action.accept(flat);

        for (int i = 0, offset = 0; i < rowCount; i++, offset += columnCount) {
            System.arraycopy(flat, offset, a[i], 0, columnCount);
        }
    }

    /**
     * Performs element-wise logical AND of this matrix with another matrix.
     * The matrices must have the same dimensions. The original matrices are not modified.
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
     * @param other the matrix to AND with this matrix
     * @return a new {@code BooleanMatrix} containing the element-wise logical AND (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if both matrices are {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null} or the matrices have different dimensions
     * @see #or(BooleanMatrix)
     * @see #xor(BooleanMatrix)
     * @see #zipWith(BooleanMatrix, Throwables.BooleanBinaryOperator)
     */
    public BooleanMatrix and(final BooleanMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot AND matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (this == other) {
            return copy();
        }

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_BOOLEAN_MATRIX : wrapResult(new boolean[rowCount][columnCount], columnCount);
        }

        final boolean[][] otherData = other.a;
        final boolean[][] result = new boolean[rowCount][columnCount];

        // Non-short-circuit '&': both operands are plain array reads with no side effects, and unlike
        // '&&' it compiles without a data-dependent branch, so the loop vectorizes (up to ~70x faster on
        // mixed data). 'or' uses '|' for the same reason.
        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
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
            for (int i = 0; i < rowCount; i++) {
                final boolean[] row = a[i];
                final boolean[] otherRow = otherData[i];
                final boolean[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = row[j] & otherRow[j];
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Performs element-wise logical OR of this matrix with another matrix.
     * The matrices must have the same dimensions. The original matrices are not modified.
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
     * @param other the matrix to OR with this matrix
     * @return a new {@code BooleanMatrix} containing the element-wise logical OR (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if both matrices are {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null} or the matrices have different dimensions
     * @see #and(BooleanMatrix)
     * @see #xor(BooleanMatrix)
     * @see #zipWith(BooleanMatrix, Throwables.BooleanBinaryOperator)
     */
    public BooleanMatrix or(final BooleanMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot OR matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount, other.rowCount,
                other.columnCount);

        if (this == other) {
            return copy();
        }

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_BOOLEAN_MATRIX : wrapResult(new boolean[rowCount][columnCount], columnCount);
        }

        final boolean[][] otherData = other.a;
        final boolean[][] result = new boolean[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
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
            for (int i = 0; i < rowCount; i++) {
                final boolean[] row = a[i];
                final boolean[] otherRow = otherData[i];
                final boolean[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = row[j] | otherRow[j];
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Performs element-wise logical XOR of this matrix with another matrix.
     * The matrices must have the same dimensions. The original matrices are not modified.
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
     * @param other the matrix to XOR with this matrix
     * @return a new {@code BooleanMatrix} containing the element-wise logical XOR (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if both matrices are {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null} or the matrices have different dimensions
     * @see #and(BooleanMatrix)
     * @see #or(BooleanMatrix)
     * @see #zipWith(BooleanMatrix, Throwables.BooleanBinaryOperator)
     */
    public BooleanMatrix xor(final BooleanMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot XOR matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (this == other || isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_BOOLEAN_MATRIX : wrapResult(new boolean[rowCount][columnCount], columnCount);
        }

        final boolean[][] otherData = other.a;
        final boolean[][] result = new boolean[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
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
            for (int i = 0; i < rowCount; i++) {
                final boolean[] row = a[i];
                final boolean[] otherRow = otherData[i];
                final boolean[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = row[j] ^ otherRow[j];
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Returns a new {@code BooleanMatrix} whose elements are the logical negation ({@code !value})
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
            return rowCount == 0 && columnCount == 0 ? EMPTY_BOOLEAN_MATRIX : wrapResult(new boolean[rowCount][columnCount], columnCount);
        }

        final boolean[][] result = new boolean[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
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
            for (int i = 0; i < rowCount; i++) {
                final boolean[] row = a[i];
                final boolean[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = !row[j];
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Logically negates every element of this matrix in place ({@code value = !value}).
     * This modifies the matrix directly; it is a no-op if this matrix is empty.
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
     * <p>The result is a {@code long} because a matrix can contain up to
     * {@code (long) rowCount * columnCount} elements, a product that may exceed
     * {@link Integer#MAX_VALUE}. An {@code int} accumulator would silently
     * overflow for sufficiently large matrices.</p>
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
     * <p>The count may be performed in parallel for large matrices.</p>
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
        if (isEmpty()) {
            return true;
        }

        if (Matrices.shouldRunInParallel(this, elementCount / COUNT_TRUE_CELLS_PER_WORK_UNIT)) {
            final AtomicBoolean foundFalse = new AtomicBoolean(false);

            Matrices.forEachBlockInParallel(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                if (foundFalse.get()) {
                    return;
                }

                for (int i = fromRow; i < toRow; i++) {
                    if (foundFalse.get()) {
                        return;
                    }

                    final boolean[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        if (!row[j]) {
                            foundFalse.set(true);
                            return;
                        }
                    }
                }
            });

            return !foundFalse.get();
        }

        for (int i = 0; i < rowCount; i++) {
            final boolean[] row = a[i];

            for (int j = 0; j < columnCount; j++) {
                if (!row[j]) {
                    return false;
                }
            }
        }

        return true;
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
        if (isEmpty()) {
            return false;
        }

        if (Matrices.shouldRunInParallel(this, elementCount / COUNT_TRUE_CELLS_PER_WORK_UNIT)) {
            final AtomicBoolean foundTrue = new AtomicBoolean(false);

            Matrices.forEachBlockInParallel(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                if (foundTrue.get()) {
                    return;
                }

                for (int i = fromRow; i < toRow; i++) {
                    if (foundTrue.get()) {
                        return;
                    }

                    final boolean[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        if (row[j]) {
                            foundTrue.set(true);
                            return;
                        }
                    }
                }
            });

            return foundTrue.get();
        }

        for (int i = 0; i < rowCount; i++) {
            final boolean[] row = a[i];

            for (int j = 0; j < columnCount; j++) {
                if (row[j]) {
                    return true;
                }
            }
        }

        return false;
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
     * Stacks this matrix vertically with another matrix (vertical concatenation).
     * The matrices must have the same number of columns. The result has rows from this matrix
     * on top and rows from the other matrix below.
     *
     * <p>This operation is also known as vertical concatenation or rbind (bind by rows).
     * Creates a new matrix; the original matrices are not modified.</p>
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
     * @param other the matrix to stack below this matrix (must have the same column count)
     * @return a new {@code BooleanMatrix} with dimensions {@code (this.rowCount + other.rowCount) × this.columnCount}
     *         (preserving {@code 0 x N} and {@code N x 0} shapes), or the shared {@link #empty()} instance if the result is {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null}, if
     *         {@code this.columnCount != other.columnCount}, or if the merged row count would
     *         overflow {@code Integer.MAX_VALUE}
     * @see #stackHorizontally(BooleanMatrix)
     */
    @Override
    public BooleanMatrix stackVertically(final BooleanMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(columnCount == other.columnCount, MSG_VSTACK_COLUMN_MISMATCH, columnCount, other.columnCount);
        final long mergedRowCount = (long) rowCount + other.rowCount;
        N.checkArgument(mergedRowCount <= Integer.MAX_VALUE, "Merged row count overflow: {} + {} = {}", rowCount, other.rowCount, mergedRowCount);

        if (mergedRowCount == 0 && columnCount == 0) {
            return EMPTY_BOOLEAN_MATRIX;
        }

        if (columnCount == 0) {
            return wrapResult(new boolean[(int) mergedRowCount][0], 0);
        }

        final boolean[][] c = new boolean[(int) mergedRowCount][];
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
     * @param other the matrix to stack to the right of this matrix (must have the same row count)
     * @return a new {@code BooleanMatrix} with dimensions {@code this.rowCount × (this.columnCount + other.columnCount)}
     *         (preserving {@code 0 x N} and {@code N x 0} shapes), or the shared {@link #empty()} instance if the result is {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null}, if
     *         {@code this.rowCount != other.rowCount}, or if the merged column count would
     *         overflow {@code Integer.MAX_VALUE}
     * @see #stackVertically(BooleanMatrix)
     */
    @Override
    public BooleanMatrix stackHorizontally(final BooleanMatrix other) throws IllegalArgumentException {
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

        final int newColumnCount = (int) mergedColumnCount;

        if (rowCount == 0) {
            return wrapResult(new boolean[0][], newColumnCount);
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
     * Converts this primitive boolean matrix to a boxed {@link Matrix Matrix&lt;Boolean&gt;}.
     * Each {@code boolean} value is converted to its corresponding {@code Boolean} wrapper object.
     *
     * <p>This conversion is useful when you need to work with APIs that require
     * object types rather than primitives, or when you need {@code null} values in the matrix.
     * Note that boxing incurs memory overhead and may impact performance.</p>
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
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * @return a new {@code Matrix<Boolean>} with the same dimensions and values as this matrix
     * @see #unbox(Matrix)
     */
    public Matrix<Boolean> boxed() {
        final Boolean[][] c = new Boolean[rowCount][columnCount];

        if (!isEmpty()) {
            // Boxing a boolean only stores a cached Boolean, so the work estimate is scaled down: under AUTO, splitting a
            // 91 x 91 matrix made it about 3x slower; it pays off from about 300 x 300.
            if (Matrices.shouldRunInParallel(this, elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
                Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int i = fromRow; i < toRow; i++) {
                        final boolean[] aa = a[i];
                        final Boolean[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = aa[j]; // NOSONAR
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final boolean[] aa = a[i];
                    final Boolean[] cc = c[i];

                    for (int j = 0; j < columnCount; j++) {
                        cc[j] = aa[j]; // NOSONAR
                    }
                }
            }
        }

        return Matrix.newResult(c, Boolean.class, columnCount);
    }

    /**
     * Converts this {@code BooleanMatrix} to an {@link IntMatrix} by mapping {@code false} to {@code 0}
     * and {@code true} to {@code 1}.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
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
     * @return a new {@link IntMatrix} of the same shape with {@code 0} for {@code false} and {@code 1} for {@code true}
     *         (preserving {@code 0 x N} and {@code N x 0} shapes), or {@link IntMatrix#empty()} if this matrix is {@code 0 x 0}
     * @see #boxed()
     */
    public IntMatrix toIntMatrix() {
        if (rowCount == 0 && columnCount == 0) {
            return IntMatrix.empty();
        }

        final int[][] result = new int[rowCount][columnCount];

        if (!isEmpty()) {
            if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
                Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int i = fromRow; i < toRow; i++) {
                        final boolean[] row = a[i];
                        final int[] resultRow = result[i];

                        for (int j = fromCol; j < toCol; j++) {
                            resultRow[j] = row[j] ? 1 : 0;
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final boolean[] row = a[i];
                    final int[] resultRow = result[i];

                    for (int j = 0; j < columnCount; j++) {
                        resultRow[j] = row[j] ? 1 : 0;
                    }
                }
            }
        }

        return IntMatrix.wrapResult(result, columnCount);
    }

    /**
     * Performs element-wise operation on two matrices using a binary operator.
     * The matrices must have the same dimensions. Corresponding elements from both matrices
     * are combined using the provided function to produce the result matrix.
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     * If {@code zipFunction} throws, sequential traversal stops at the failing call; during parallel execution, other callbacks may already
     * be running when a failure occurs. Creates a new matrix; the original matrices are not modified.</p>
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
     * @param <E> the type of exception that the function may throw
     * @param other the second matrix (must have the same dimensions as this matrix)
     * @param zipFunction the binary operator to apply to corresponding elements; receives the
     *                    element from this matrix as first argument and the element from
     *                    {@code other} as second argument
     * @return a new {@code BooleanMatrix} with the results of the element-wise operation (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if both matrices are {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null} or its shape differs from this matrix's shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while combining corresponding matrix elements
     * @see #zipWith(BooleanMatrix, BooleanMatrix, Throwables.BooleanTernaryOperator)
     */
    public <E extends Exception> BooleanMatrix zipWith(final BooleanMatrix other, final Throwables.BooleanBinaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot zip matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_BOOLEAN_MATRIX : wrapResult(new boolean[rowCount][columnCount], columnCount);
        }

        final boolean[][] otherData = other.a;
        final boolean[][] result = new boolean[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final boolean[] row = a[i];
                    final boolean[] otherRow = otherData[i];
                    final boolean[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsBoolean(row[j], otherRow[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final boolean[] row = a[i];
                final boolean[] otherRow = otherData[i];
                final boolean[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = zipFunction.applyAsBoolean(row[j], otherRow[j]);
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
     * <p>This is useful for operations that combine three matrices, such as majority vote,
     * conditional selection, or other three-operand logical expressions.</p>
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     * If {@code zipFunction} throws, sequential traversal stops at the failing call; during parallel execution, other callbacks may already
     * be running when a failure occurs. Creates a new matrix; the original matrices are not modified.</p>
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
     * @param <E> the type of exception that the function may throw
     * @param other the second matrix (must have the same dimensions as this matrix)
     * @param third the third matrix (must have the same dimensions as this matrix)
     * @param zipFunction the ternary operator to apply to corresponding elements; receives the
     *                    element from this matrix as first argument, the element from {@code other}
     *                    as second argument, and the element from {@code third} as third argument
     * @return a new {@code BooleanMatrix} with the results of the element-wise operation (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if all three matrices are {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null} or its shape differs from this matrix's shape,
     *         if {@code third} is {@code null} or its shape differs from this matrix's shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while combining corresponding matrix elements
     * @see #zipWith(BooleanMatrix, Throwables.BooleanBinaryOperator)
     */
    public <E extends Exception> BooleanMatrix zipWith(final BooleanMatrix other, final BooleanMatrix third,
            final Throwables.BooleanTernaryOperator<E> zipFunction) throws IllegalArgumentException, E {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot zip matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);
        N.checkArgNotNull(third, cs.third);
        N.checkArgument(isSameShape(third), "Cannot zip matrices with different shapes: this is {}x{} but third is {}x{}", rowCount, columnCount,
                third.rowCount, third.columnCount);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_BOOLEAN_MATRIX : wrapResult(new boolean[rowCount][columnCount], columnCount);
        }

        final boolean[][] otherData = other.a;
        final boolean[][] thirdData = third.a;
        final boolean[][] result = new boolean[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final boolean[] row = a[i];
                    final boolean[] otherRow = otherData[i];
                    final boolean[] thirdRow = thirdData[i];
                    final boolean[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsBoolean(row[j], otherRow[j], thirdRow[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final boolean[] row = a[i];
                final boolean[] otherRow = otherData[i];
                final boolean[] thirdRow = thirdData[i];
                final boolean[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = zipFunction.applyAsBoolean(row[j], otherRow[j], thirdRow[j]);
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Returns a stream of Boolean values from the main diagonal (upper-left to lower-right).
     * Rectangular matrices are supported; the stream length is {@code min(rowCount, columnCount)}.
     *
     * <p>This method streams the diagonal elements starting from position (0,0) and
     * proceeding for {@code min(rowCount, columnCount)} positions.
     * This is useful for operations on diagonal matrices or extracting diagonal elements.
     * Because there is no primitive {@code BooleanStream}, this returns a {@code Stream<Boolean>}
     * with boxed values.</p>
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does not
     * snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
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
     * @return a {@code Stream<Boolean>} containing the diagonal elements from top-left toward the lower-right,
     *         or an empty stream if the matrix has no diagonal
     */
    @Override
    public Stream<Boolean> mainDiagonalStream() {
        final int diagonalLength = diagonalLength();

        if (diagonalLength == 0) {
            return Stream.empty();
        }

        return mainDiagonalStream(a, diagonalLength);
    }

    /**
     * Creates a static main-diagonal stream iterator backed directly by {@code backingRows} so the
     * enclosing {@code BooleanMatrix} is not retained and {@code backingRows} is released on exhaustion.
     *
     * @param backingRows the matrix's backing row array
     * @param diagonalLength the positive diagonal length {@code min(rowCount, columnCount)}
     * @return a {@code Stream<Boolean>} over the main diagonal
     */
    private static Stream<Boolean> mainDiagonalStream(final boolean[][] backingRows, final int diagonalLength) {
        return Stream.of(new RowsBackedObjIterator<>(backingRows) {
            private int cursor = 0;

            @Override
            public boolean hasNext() {
                return cursor < diagonalLength;
            }

            /**
             * {@inheritDoc}
             *
             * @throws NoSuchElementException if no elements remain in this iterator
             */
            @Override
            public Boolean next() throws NoSuchElementException {
                if (cursor >= diagonalLength) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final Boolean result = rows[cursor][cursor++];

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
            protected boolean advanceReportingEnd(final long n) {
                if (n <= 0) {
                    return false;
                }

                final int remaining = diagonalLength - cursor;
                final boolean pastEnd = n > remaining;

                if (n < remaining) {
                    cursor += (int) n;
                } else {
                    cursor = diagonalLength;
                    rows = null;
                }

                return pastEnd;
            }

            @Override
            public long count() {
                final long remaining = diagonalLength - cursor;
                cursor = diagonalLength;
                rows = null;
                return remaining;
            }

            /**
             * {@inheritDoc}
             *
             * @throws NullPointerException if {@code c} is {@code null}; no elements are consumed
             * @throws ArrayStoreException if a value cannot be stored in {@code c}; that value remains unconsumed
             */
            @SuppressWarnings("unchecked")
            @Override
            public <A> A[] toArray(A[] c) throws NullPointerException, ArrayStoreException {
                if (c == null) {
                    throw new NullPointerException();
                }

                final int len = diagonalLength - cursor;

                if (len > 0 && !c.getClass().getComponentType().isAssignableFrom(Boolean.class)) {
                    throw new ArrayStoreException("Cannot store " + Boolean.class.getName() + " in " + c.getClass().getName());
                }

                if (c.length < len) {
                    c = newDestinationArray(c, len);
                }

                if (len > 0) {
                    // Boolean is final and component assignability was pre-verified above, so stores cannot fail;
                    // hoist cursors into locals and commit the exhausted state once after the loop.
                    final boolean[][] localRows = rows;

                    for (int k = 0, idx = cursor; k < len; k++, idx++) {
                        c[k] = (A) (Boolean) localRows[idx][idx];
                    }

                    cursor = diagonalLength;
                    rows = null;
                }

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }

            @Override
            public List<Boolean> toList() {
                final int len = diagonalLength - cursor;
                final List<Boolean> list = new ArrayList<>(len);

                if (len > 0) {
                    final boolean[][] localRows = rows;

                    for (int idx = cursor; idx < diagonalLength; idx++) {
                        list.add(localRows[idx][idx]);
                    }

                    cursor = diagonalLength;
                    rows = null;
                }

                return list;
            }
        });
    }

    /**
     * Returns a stream of Boolean values from the anti-diagonal (upper-right to lower-left).
     * Rectangular matrices are supported; the stream length is {@code min(rowCount, columnCount)}.
     *
     * <p>This method streams the anti-diagonal elements starting at
     * {@code (0,columnCount-1)} and moving one row down and one column left.
     * This is useful for operations involving the secondary diagonal of a matrix.
     * Because there is no primitive {@code BooleanStream}, this returns a {@code Stream<Boolean>}
     * with boxed values.</p>
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does not
     * snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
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
     * @return a {@code Stream<Boolean>} containing the anti-diagonal elements from top-right toward the lower-left,
     *         or an empty stream if the matrix has no diagonal
     */
    @Override
    public Stream<Boolean> antiDiagonalStream() {
        final int diagonalLength = diagonalLength();

        if (diagonalLength == 0) {
            return Stream.empty();
        }

        return antiDiagonalStream(a, columnCount, diagonalLength);
    }

    /**
     * Creates a static anti-diagonal stream iterator backed directly by {@code backingRows} so the
     * enclosing {@code BooleanMatrix} is not retained and {@code backingRows} is released on exhaustion.
     *
     * @param backingRows the matrix's backing row array
     * @param columnCount the matrix's column count
     * @param diagonalLength the positive diagonal length {@code min(rowCount, columnCount)}
     * @return a {@code Stream<Boolean>} over the anti-diagonal
     */
    private static Stream<Boolean> antiDiagonalStream(final boolean[][] backingRows, final int columnCount, final int diagonalLength) {
        return Stream.of(new RowsBackedObjIterator<>(backingRows) {
            private int cursor = 0;

            @Override
            public boolean hasNext() {
                return cursor < diagonalLength;
            }

            /**
             * {@inheritDoc}
             *
             * @throws NoSuchElementException if no elements remain in this iterator
             */
            @Override
            public Boolean next() throws NoSuchElementException {
                if (cursor >= diagonalLength) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final Boolean result = rows[cursor][columnCount - cursor - 1];
                cursor++;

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
            protected boolean advanceReportingEnd(final long n) {
                if (n <= 0) {
                    return false;
                }

                final int remaining = diagonalLength - cursor;
                final boolean pastEnd = n > remaining;

                if (n < remaining) {
                    cursor += (int) n;
                } else {
                    cursor = diagonalLength;
                    rows = null;
                }

                return pastEnd;
            }

            @Override
            public long count() {
                final long remaining = diagonalLength - cursor;
                cursor = diagonalLength;
                rows = null;
                return remaining;
            }

            /**
             * {@inheritDoc}
             *
             * @throws NullPointerException if {@code c} is {@code null}; no elements are consumed
             * @throws ArrayStoreException if a value cannot be stored in {@code c}; that value remains unconsumed
             */
            @SuppressWarnings("unchecked")
            @Override
            public <A> A[] toArray(A[] c) throws NullPointerException, ArrayStoreException {
                if (c == null) {
                    throw new NullPointerException();
                }

                final int len = diagonalLength - cursor;

                if (len > 0 && !c.getClass().getComponentType().isAssignableFrom(Boolean.class)) {
                    throw new ArrayStoreException("Cannot store " + Boolean.class.getName() + " in " + c.getClass().getName());
                }

                if (c.length < len) {
                    c = newDestinationArray(c, len);
                }

                if (len > 0) {
                    // Boolean is final and component assignability was pre-verified above, so stores cannot fail;
                    // hoist cursors into locals and commit the exhausted state once after the loop.
                    final boolean[][] localRows = rows;

                    for (int k = 0, idx = cursor, col = columnCount - cursor - 1; k < len; k++, idx++, col--) {
                        c[k] = (A) (Boolean) localRows[idx][col];
                    }

                    cursor = diagonalLength;
                    rows = null;
                }

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }

            @Override
            public List<Boolean> toList() {
                final int len = diagonalLength - cursor;
                final List<Boolean> list = new ArrayList<>(len);

                if (len > 0) {
                    final boolean[][] localRows = rows;

                    for (int idx = cursor, col = columnCount - cursor - 1; idx < diagonalLength; idx++, col--) {
                        list.add(localRows[idx][col]);
                    }

                    cursor = diagonalLength;
                    rows = null;
                }

                return list;
            }
        });
    }

    /**
     * Returns a stream of all elements in this matrix, traversed in row-major order (left to right, top to bottom).
     * Elements are streamed row by row from left to right, starting from the
     * top-left corner and proceeding to the bottom-right corner.
     *
     * <p>This method is useful for processing all matrix elements sequentially
     * without concern for their row/column positions. Because there is no primitive
     * {@code BooleanStream}, this returns a {@code Stream<Boolean>} with boxed values.</p>
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does not
     * snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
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
     * @return a {@code Stream<Boolean>} of all elements in row-major order, or an empty stream if the matrix is empty
     */
    @Override
    public Stream<Boolean> rowMajorStream() {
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
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does not
     * snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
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
     * @return a {@code Stream<Boolean>} of elements from the specified row range, or an empty stream if the range or matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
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
        return Stream.of(new RowsBackedObjIterator<>(backingRows) {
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
             * @throws ArrayStoreException if a value cannot be stored in {@code c}; that value remains unconsumed
             */
            @SuppressWarnings("unchecked")
            @Override
            public <A> A[] toArray(A[] c) throws IllegalStateException, NullPointerException, ArrayStoreException {
                final int len = toArrayLength((long) (toRowIndex - i) * columnCount - j);

                // State before argument, as the throws clause orders them: a too-large remainder throws
                // IllegalStateException even for a null array.
                if (c == null) {
                    throw new NullPointerException();
                }

                if (len > 0 && !c.getClass().getComponentType().isAssignableFrom(Boolean.class)) {
                    throw new ArrayStoreException("Cannot store " + Boolean.class.getName() + " in " + c.getClass().getName());
                }

                if (c.length < len) {
                    c = newDestinationArray(c, len);
                }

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
     * Returns a stream of all elements in this matrix, traversed in column-major order (top to bottom, left to right).
     * Elements are streamed column by column from top to bottom, starting from
     * the leftmost column and proceeding to the rightmost column.
     *
     * <p>This method provides an alternative way to iterate through matrix
     * elements compared to the row-major order of {@link #rowMajorStream()}. Because there is no primitive
     * {@code BooleanStream}, this returns a {@code Stream<Boolean>} with boxed values.</p>
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does not
     * snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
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
     * @return a {@code Stream<Boolean>} of all elements in column-major order, or an empty stream if the matrix is empty
     */
    @Override
    public Stream<Boolean> columnMajorStream() {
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
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does not
     * snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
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
     * @return a {@code Stream<Boolean>} of elements from the specified column range in column-major order,
     *         or an empty stream if the range or matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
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
        return Stream.of(new RowsBackedObjIterator<>(backingRows) {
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
             * @throws ArrayStoreException if a value cannot be stored in {@code c}; that value remains unconsumed
             */
            @SuppressWarnings("unchecked")
            @Override
            public <A> A[] toArray(A[] c) throws IllegalStateException, NullPointerException, ArrayStoreException {
                final int len = toArrayLength((long) (toColumnIndex - j) * rowCount - i);

                // State before argument, as the throws clause orders them: a too-large remainder throws
                // IllegalStateException even for a null array.
                if (c == null) {
                    throw new NullPointerException();
                }

                if (len > 0 && !c.getClass().getComponentType().isAssignableFrom(Boolean.class)) {
                    throw new ArrayStoreException("Cannot store " + Boolean.class.getName() + " in " + c.getClass().getName());
                }

                if (c.length < len) {
                    c = newDestinationArray(c, len);
                }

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

                    if (shouldTileTranspose(rowCount, fullCols)) {
                        // Cache-blocked 32x32 tiling reads source rows sequentially within each tile while
                        // scattering into column-major slots of `c`, avoiding strided cache misses.
                        for (int jj = 0; jj < fullCols;) {
                            final int jEnd = fullCols - jj > TRANSPOSE_TILE_SIZE ? jj + TRANSPOSE_TILE_SIZE : fullCols;

                            for (int ii = 0; ii < rowCount;) {
                                final int iEnd = rowCount - ii > TRANSPOSE_TILE_SIZE ? ii + TRANSPOSE_TILE_SIZE : rowCount;

                                for (int r = ii; r < iEnd; r++) {
                                    final boolean[] srcRow = localRows[r];
                                    int dst = k + jj * rowCount + r;

                                    for (int col = jj; col < jEnd; col++, dst += rowCount) {
                                        c[dst] = (A) (Boolean) srcRow[colIdx + col];
                                    }
                                }

                                ii = iEnd;
                            }

                            jj = jEnd;
                        }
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
                final List<Boolean> list = new ArrayList<>(len);

                if (len > 0) {
                    final boolean[][] localRows = rows;
                    int rowIdx = i;
                    int colIdx = j;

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
                }

                return list;
            }
        });
    }

    /**
     * Returns a stream of {@code Stream<Boolean>} objects, where each inner stream represents a complete row.
     * This creates a stream of streams, allowing for row-by-row processing of the matrix.
     *
     * <p>This method is useful for operations that need to process entire rows as units,
     * such as row-wise transformations, filtering rows based on conditions, or mapping
     * rows to other values. Because there is no primitive {@code BooleanStream}, each inner
     * stream is a {@code Stream<Boolean>} with boxed values.</p>
     *
     * <p>This yields one stream per row. To instead stream the elements of a single row as one
     * flat stream, use {@link #rowMajorStream(int, int) rowMajorStream(rowIndex, rowIndex + 1)}.</p>
     *
     * <p>Each inner stream binds to the backing row selected when that inner stream is produced.
     * Later row swaps do not retarget an already produced row stream; cell changes in its backing
     * row remain visible.</p>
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
     * @return a {@code Stream<Stream<Boolean>>}, one inner stream per row in the matrix,
     *         or an empty stream when there are no rows (an {@code N x 0} matrix still yields one
     *         empty stream per row)
     * @see #rowMajorStream(int, int)
     */
    @Override
    public Stream<Stream<Boolean>> rowStreams() {
        return rowStreams(0, rowCount);
    }

    /**
     * Returns a stream of {@code Stream<Boolean>} objects for a range of rows.
     * Each inner stream in the result represents a complete row within the specified range.
     *
     * <p>This method allows for processing a subset of rows while maintaining the
     * ability to work with complete rows as individual streams.</p>
     *
     * <p>Each inner stream binds to the backing row selected when that inner stream is produced.
     * Later row swaps do not retarget an already produced row stream; cell changes in its backing
     * row remain visible.</p>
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
     * @return a {@code Stream<Stream<Boolean>>} for the specified row range,
     *         or an empty stream if the range is empty (an {@code N x 0} matrix still yields one
     *         empty stream per row in the range)
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     */
    @Override
    public Stream<Stream<Boolean>> rowStreams(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex) {
            return Stream.empty();
        }

        if (columnCount == 0) {
            @SuppressWarnings({ "rawtypes", "unchecked" })
            final Class<Stream<Boolean>> streamClass = (Class) Stream.class;
            return emptyInnerStreams(toRowIndex - fromRowIndex, streamClass, Stream::empty);
        }

        return rowStreams(a, fromRowIndex, toRowIndex);
    }

    /**
     * Creates a static row-streams iterator backed directly by {@code backingRows} so the enclosing
     * {@code BooleanMatrix} is not retained and {@code backingRows} is released on exhaustion.
     *
     * @param backingRows the matrix's backing row array
     * @param fromRowIndex the starting row index (inclusive)
     * @param toRowIndex the ending row index (exclusive, strictly greater than {@code fromRowIndex})
     * @return a {@code Stream<Stream<Boolean>>} yielding one stream per selected row
     */
    private static Stream<Stream<Boolean>> rowStreams(final boolean[][] backingRows, final int fromRowIndex, final int toRowIndex) {
        return Stream.of(new RowsBackedObjIterator<>(backingRows) {
            private int cursor = fromRowIndex;

            @Override
            public boolean hasNext() {
                return cursor < toRowIndex;
            }

            /**
             * {@inheritDoc}
             *
             * @throws NoSuchElementException if no elements remain in this iterator
             */
            @Override
            public Stream<Boolean> next() throws NoSuchElementException {
                if (cursor >= toRowIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final Stream<Boolean> result = Stream.of(rows[cursor++]);

                if (cursor >= toRowIndex) {
                    rows = null;
                }

                return result;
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

            /**
             * {@inheritDoc}
             *
             * @throws NullPointerException if {@code c} is {@code null}; no elements are consumed
             * @throws ArrayStoreException if a value cannot be stored in {@code c}; that value remains unconsumed
             */
            @SuppressWarnings("unchecked")
            @Override
            public <A> A[] toArray(A[] c) throws NullPointerException, ArrayStoreException {
                final int len = toRowIndex - cursor;
                c = prepareStreamArray(c, len, Stream.class, () -> Stream.of(rows[cursor]));

                if (len > 0) {
                    final boolean[][] localRows = rows;

                    for (int k = 0; k < len; k++) {
                        c[k] = (A) Stream.of(localRows[cursor]);
                        cursor++;
                    }

                    rows = null;
                }

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }

            @Override
            public List<Stream<Boolean>> toList() {
                final int len = toRowIndex - cursor;
                final List<Stream<Boolean>> list = new ArrayList<>(len);

                if (len > 0) {
                    final boolean[][] localRows = rows;

                    for (int idx = cursor; idx < toRowIndex; idx++) {
                        list.add(Stream.of(localRows[idx]));
                    }

                    cursor = toRowIndex;
                    rows = null;
                }

                return list;
            }
        });
    }

    /**
     * Returns a stream of {@code Stream<Boolean>} objects, where each inner stream represents a complete column.
     * This creates a stream of streams, allowing for column-by-column processing of the matrix.
     *
     * <p>This method is useful for operations that need to process
     * entire columns as units, such as column-wise statistics, transformations, or filtering
     * columns based on conditions. Because there is no primitive {@code BooleanStream}, each inner
     * stream is a {@code Stream<Boolean>} with boxed values.</p>
     *
     * <p>This yields one stream per column. To instead stream the elements of a single column as one
     * flat stream, use {@link #columnMajorStream(int, int) columnMajorStream(columnIndex, columnIndex + 1)}.</p>
     *
     * <p>Each inner stream reads its column from this matrix as it is consumed, so later cell changes
     * and row swaps are visible.</p>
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
     * @return a {@code Stream<Stream<Boolean>>}, one inner stream per column in the matrix,
     *         with empty inner streams when the matrix has no rows
     */
    @Override
    public Stream<Stream<Boolean>> columnStreams() {
        return columnStreams(0, columnCount);
    }

    /**
     * Returns a stream of {@code Stream<Boolean>} objects for a range of columns.
     * Each inner stream in the result represents a complete column within the specified range.
     *
     * <p>This method allows for processing a subset of columns
     * while maintaining the ability to work with complete columns as individual streams.</p>
     *
     * <p>Each inner stream reads its column from this matrix as it is consumed, so later cell changes
     * and row swaps are visible.</p>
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
     * @return a {@code Stream<Stream<Boolean>>} for the specified column range,
     *         with empty inner streams when the matrix has no rows
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
     */
    @Override
    public Stream<Stream<Boolean>> columnStreams(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex) {
            return Stream.empty();
        }

        if (rowCount == 0) {
            @SuppressWarnings({ "rawtypes", "unchecked" })
            final Class<Stream<Boolean>> streamClass = (Class) Stream.class;
            return emptyInnerStreams(toColumnIndex - fromColumnIndex, streamClass, Stream::empty);
        }

        return columnStreams(a, rowCount, fromColumnIndex, toColumnIndex);
    }

    /**
     * Creates a static column-streams iterator backed directly by {@code backingRows} so the enclosing
     * {@code BooleanMatrix} is not retained and {@code backingRows} is released on exhaustion.
     *
     * @param backingRows the matrix's backing row array
     * @param rowCount the positive row count
     * @param fromColumnIndex the starting column index (inclusive)
     * @param toColumnIndex the ending column index (exclusive, strictly greater than {@code fromColumnIndex})
     * @return a {@code Stream<Stream<Boolean>>} yielding one stream per selected column
     */
    private static Stream<Stream<Boolean>> columnStreams(final boolean[][] backingRows, final int rowCount, final int fromColumnIndex,
            final int toColumnIndex) {
        return Stream.of(new RowsBackedObjIterator<>(backingRows) {
            private int cursor = fromColumnIndex;

            @Override
            public boolean hasNext() {
                return cursor < toColumnIndex;
            }

            /**
             * {@inheritDoc}
             *
             * @throws NoSuchElementException if no elements remain in this iterator
             */
            @Override
            public Stream<Boolean> next() throws NoSuchElementException {
                if (cursor >= toColumnIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final Stream<Boolean> result = columnStream(rows, rowCount, cursor++);

                if (cursor >= toColumnIndex) {
                    rows = null;
                }

                return result;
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

            /**
             * {@inheritDoc}
             *
             * @throws NullPointerException if {@code c} is {@code null}; no elements are consumed
             * @throws ArrayStoreException if a value cannot be stored in {@code c}; that value remains unconsumed
             */
            @SuppressWarnings("unchecked")
            @Override
            public <A> A[] toArray(A[] c) throws NullPointerException, ArrayStoreException {
                final int len = toColumnIndex - cursor;
                c = prepareStreamArray(c, len, Stream.class, () -> columnStream(rows, rowCount, cursor));

                if (len > 0) {
                    final boolean[][] localRows = rows;

                    for (int k = 0; k < len; k++) {
                        c[k] = (A) columnStream(localRows, rowCount, cursor);
                        cursor++;
                    }

                    rows = null;
                }

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }

            @Override
            public List<Stream<Boolean>> toList() {
                final int len = toColumnIndex - cursor;
                final List<Stream<Boolean>> list = new ArrayList<>(len);

                if (len > 0) {
                    final boolean[][] localRows = rows;

                    for (int idx = cursor; idx < toColumnIndex; idx++) {
                        list.add(columnStream(localRows, rowCount, idx));
                    }

                    cursor = toColumnIndex;
                    rows = null;
                }

                return list;
            }
        });
    }

    /**
     * Creates a static single-column stream iterator backed directly by {@code backingRows}, hoisted
     * out of {@link #columnStreams(int, int)} to avoid retaining the outer iterator or enclosing matrix
     * and to release {@code backingRows} on exhaustion.
     *
     * @param backingRows the matrix's backing row array
     * @param rowCount the row count
     * @param columnIndex the column index to stream
     * @return a {@code Stream<Boolean>} over the specified column
     */
    private static Stream<Boolean> columnStream(final boolean[][] backingRows, final int rowCount, final int columnIndex) {
        if (rowCount == 0) {
            return Stream.empty();
        }

        return Stream.of(new RowsBackedObjIterator<>(backingRows) {
            private int cursor = 0;

            @Override
            public boolean hasNext() {
                return cursor < rowCount;
            }

            /**
             * {@inheritDoc}
             *
             * @throws NoSuchElementException if no elements remain in this iterator
             */
            @Override
            public Boolean next() throws NoSuchElementException {
                if (cursor >= rowCount) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final Boolean result = rows[cursor++][columnIndex];

                if (cursor >= rowCount) {
                    rows = null;
                }

                return result;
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
            protected boolean advanceReportingEnd(final long n) {
                if (n <= 0) {
                    return false;
                }

                final int remaining = rowCount - cursor;
                final boolean pastEnd = n > remaining;

                if (n < remaining) {
                    cursor += (int) n;
                } else {
                    cursor = rowCount;
                    rows = null;
                }

                return pastEnd;
            }

            @Override
            public long count() {
                final long remaining = rowCount - cursor;
                cursor = rowCount;
                rows = null;
                return remaining;
            }

            /**
             * {@inheritDoc}
             *
             * @throws NullPointerException if {@code c} is {@code null}; no elements are consumed
             * @throws ArrayStoreException if a value cannot be stored in {@code c}; that value remains unconsumed
             */
            @SuppressWarnings("unchecked")
            @Override
            public <A> A[] toArray(A[] c) throws NullPointerException, ArrayStoreException {
                if (c == null) {
                    throw new NullPointerException();
                }

                final int len = rowCount - cursor;

                if (len > 0 && !c.getClass().getComponentType().isAssignableFrom(Boolean.class)) {
                    throw new ArrayStoreException("Cannot store " + Boolean.class.getName() + " in " + c.getClass().getName());
                }

                if (c.length < len) {
                    c = newDestinationArray(c, len);
                }

                if (len > 0) {
                    // Boolean is final and component assignability was pre-verified above, so stores cannot fail;
                    // hoist cursors into locals and commit the exhausted state once after the loop.
                    final boolean[][] localRows = rows;

                    for (int k = 0, idx = cursor; k < len; k++, idx++) {
                        c[k] = (A) (Boolean) localRows[idx][columnIndex];
                    }

                    cursor = rowCount;
                    rows = null;
                }

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }

            @Override
            public List<Boolean> toList() {
                final int len = rowCount - cursor;
                final List<Boolean> list = new ArrayList<>(len);

                if (len > 0) {
                    final boolean[][] localRows = rows;

                    for (int idx = cursor; idx < rowCount; idx++) {
                        list.add(localRows[idx][columnIndex]);
                    }

                    cursor = rowCount;
                    rows = null;
                }

                return list;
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
    protected int length(final boolean[] row) {
        return row == null ? 0 : row.length;
    }

    @Override
    int elementBytes() {
        return Byte.BYTES;
    }

    /**
     * Performs the specified action for each element in this matrix.
     * Elements are processed in row-major order (row by row, left to right) when executed sequentially.
     *
     * <p>The operation may be parallelized internally for large matrices to improve performance,
     * based on internal heuristics. If parallelized, the order of execution is not guaranteed,
     * but all elements are processed exactly once on successful completion. If parallelized,
     * {@code action} must be thread-safe.</p>
     *
     * <p>If {@code action} throws, sequential traversal stops at the failing call. During parallel
     * execution, other callbacks may already be running when a failure occurs.</p>
     *
     * <p><b>Note:</b> This method is for side-effect operations only (like printing, collecting,
     * or accumulating). Use {@link #map(Throwables.BooleanUnaryOperator)} to create a new matrix,
     * or {@link #updateAll(Throwables.BooleanUnaryOperator)} to modify this matrix in place.</p>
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
     * @param <E> the type of exception that the action may throw
     * @param action the action to be performed for each element; receives each element value
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a matrix element
     * @see #forEach(int, int, int, int, Throwables.BooleanConsumer)
     */
    public <E extends Exception> void forEach(final Throwables.BooleanConsumer<E> action) throws IllegalArgumentException, E {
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
     * visited is unspecified and the action must be thread-safe, but every selected element is
     * visited exactly once on successful completion.</p>
     *
     * <p>If {@code action} throws, sequential traversal stops at the failing call. During parallel
     * execution, other callbacks may already be running when a failure occurs.</p>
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
     * @param <E> the type of exception that the action may throw
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @param action the action to be performed for each element in the sub-matrix
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         {@code fromRowIndex > toRowIndex}, {@code fromColumnIndex < 0},
     *         {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a matrix element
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
            Matrices.forEachBlockInParallel(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
        if (rowCount == 0) {
            return "[]";
        }

        final StringBuilder sb = Objectory.createStringBuilder(estimateStringCapacity(rowCount, elementCount, 7));

        try {
            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    sb.append(ARRAY_PRINT_SEPARATOR);
                }

                final boolean[] row = a[i];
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
     * The hash code is computed from the deep contents of the internal two-dimensional array. A matrix
     * with no rows but some columns has no contents to hash, so its column count participates instead, keeping
     * {@code 0 x 3} and {@code 0 x 5} -- which {@code equals} distinguishes -- apart.
     * Matrices with the same dimensions and element values will have equal hash codes,
     * consistent with the {@link #equals(Object)} method.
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

        for (final boolean[] row : a) {
            result = 31 * result + java.util.Arrays.hashCode(row);
        }

        return result;
    }

    /**
     * Compares this matrix to the specified object for equality.
     * Returns {@code true} if and only if the given object is also a {@code BooleanMatrix} with the
     * same dimensions and all corresponding elements are equal. Consistent with {@link #hashCode()}.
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
     * @param obj the object to compare with; may be {@code null}
     * @return {@code true} if {@code obj} is a {@code BooleanMatrix} of the same shape and content,
     *         {@code false} otherwise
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
     * Returns a string representation of this matrix in a compact two-dimensional array format.
     * The output shows all matrix elements with rows enclosed in brackets and
     * elements separated by commas and spaces; any zero-row matrix (including {@code 0 x 0} and
     * {@code 0 x N}) renders as {@code "[]"}.
     *
     * <p>The format is suitable for debugging and logging. For pretty-printed output
     * with each row on a separate line, use {@link #println()} instead.</p>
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
     * @return a string representation of this matrix in two-dimensional array format ({@code "[]"} when {@code rowCount == 0})
     * @see #println()
     */
    @Override
    public String toString() {
        if (rowCount == 0) {
            return "[]";
        }

        final StringBuilder sb = Objectory.createStringBuilder(estimateStringCapacity(rowCount, elementCount, 7));

        try {
            sb.append('[');

            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    sb.append(", ");
                }

                final boolean[] row = a[i];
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
     *
     * @param <T> the element type
     */
    private abstract static class RowsBackedObjIterator<T> extends ObjIteratorEx<T> {
        /** The backing rows, or {@code null} once the iterator no longer needs them. */
        boolean[][] rows;

        RowsBackedObjIterator(final boolean[][] rows) {
            this.rows = rows;
        }
    }
}
