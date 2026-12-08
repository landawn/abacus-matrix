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
import java.util.random.RandomGenerator;

import com.landawn.abacus.util.Array;
import com.landawn.abacus.util.Arrays;
import com.landawn.abacus.util.InternalUtil;
import com.landawn.abacus.util.N;
import com.landawn.abacus.util.Objectory;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.ShortList;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.u.OptionalShort;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.ShortIteratorEx;
import com.landawn.abacus.util.stream.ShortStream;
import com.landawn.abacus.util.stream.Stream;

/**
 * Matrix implementation backed by a rectangular {@code short[][]}.
 *
 * <p>This type specializes {@link AbstractMatrix} for {@code short} values while keeping the data in
 * a validated backing array. The constructor and {@link #wrap(short[]...)} snapshot the outer array
 * structure but share each row array, so cell changes remain visible through both views while caller
 * row reassignment does not change the matrix. Duplicate row identities are rejected.
 * {@link #copyOf(short[]...)}, conversions, and mapping operations do not share mutable cell storage.
 * Operations producing a {@code 0 x 0} matrix return the shared empty singleton, while {@code 0 x N}
 * and {@code N x 0} results keep their shape.</p>
 *
 * <p>Cells introduced by growth or reshaping default to {@code 0} unless an overload accepts an
 * explicit fill value.</p>
 *
 * <p><b>Short arithmetic:</b> the built-in short arithmetic operations ({@link #add(ShortMatrix)},
 * {@link #subtract(ShortMatrix)}, and {@link #matrixMultiply(ShortMatrix)}) store results as {@code short}
 * values. Results outside {@code [Short.MIN_VALUE, Short.MAX_VALUE]} wrap modulo 65536 (including
 * intermediate accumulations in {@code matrixMultiply}). Use {@link #addWidened(ShortMatrix)},
 * {@link #subtractWidened(ShortMatrix)}, or {@link #matrixMultiplyWidened(ShortMatrix)} to retain the
 * full magnitude, or the corresponding {@code *Exact} methods to report overflow. The
 * {@code zipWith}/{@code map} variants store whatever {@code short} the supplied operator returns,
 * so any narrowing of an {@code int} computation must be performed inside the operator itself.</p>
 *
 * <p><b>Aggregations:</b> this class does not provide dedicated reduction methods such as
 * {@code sum()}, {@code min()}, {@code max()} or {@code average()}. Compute such aggregations
 * through the streaming API instead &mdash; for example {@code rowMajorStream().sum()} over all
 * elements, or {@code rowStreams()} / {@code columnStreams()} for per-row or per-column reductions.
 * {@code ShortStream.sum()} returns an {@code int} and throws {@link ArithmeticException} when the
 * total does not fit, which can happen once more than 65,536 elements are summed; use
 * {@code rowMajorStream().summaryStatistics().getSum()} for an exact {@code long} total.</p>
 *
 * @see AbstractMatrix
 * @see Matrices
 * @see IntMatrix
 * @see LongMatrix
 * @see DoubleMatrix
 * @see FloatMatrix
 * @see ByteMatrix
 * @see CharMatrix
 * @see BooleanMatrix
 * @see Matrix
 */
public final class ShortMatrix extends AbstractMatrix<short[], ShortList, ShortStream, Stream<ShortStream>, ShortMatrix> {

    /** The number of distinct {@code short} values, used as the bound for full-range random generation. */
    private static final int BOUND = Short.MAX_VALUE - Short.MIN_VALUE + 1;

    /** The shared {@code 0 x 0} short matrix returned by {@link #empty()} and operations that produce a {@code 0 x 0} result. */
    private static final ShortMatrix EMPTY_SHORT_MATRIX = new ShortMatrix(new short[0][0]);

    /** L1-resident column strip width (~16 KB of {@code short} elements) for strip-mined matrix multiplication. */
    private static final int MATRIX_MULTIPLY_SHORT_TILE_J = 8192;

    /**
     * Constructs a {@code ShortMatrix} that shares the supplied row arrays.
     *
     * <p>The outer array is shallow-copied and its rows are validated. Element changes through a supplied row
     * remain visible through the matrix and vice versa, but replacing an entry in the caller's outer
     * array does not replace a matrix row. Call {@link #copy()} for independent cell storage.</p>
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
     * @param a the two-dimensional short array whose rows are shared; must not be {@code null}
     * @throws IllegalArgumentException if {@code a} or a row is {@code null}, the rows have different lengths,
     *         or two positions reference the same row array
     */
    public ShortMatrix(final short[][] a) throws IllegalArgumentException {
        super(N.checkArgNotNull(a, cs.a), short.class);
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
        super(N.checkArgNotNull(a, cs.a), short.class, columnCount);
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
        super(N.checkArgNotNull(a, cs.a), short.class, columnCount, rowsAreKnownDistinct);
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

    /**
     * Returns the shared empty {@code 0x0} matrix instance.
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
     * @return the shared empty {@code ShortMatrix} singleton
     */
    public static ShortMatrix empty() {
        return EMPTY_SHORT_MATRIX;
    }

    /**
     * Wraps the supplied two-dimensional short array as {@code ShortMatrix}.
     *
     * <p>The outer array is shallow-copied, while its distinct row arrays remain shared. Element
     * changes are therefore visible in both directions, but outer-array row replacement is isolated.
     * A zero-row input is canonicalized to the shared {@code 0 x 0} matrix.</p>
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
     * @param a the two-dimensional short array to wrap, or a zero-row array for an empty matrix; must not be {@code null}
     * @return a new matrix sharing the rows of {@code a}, or the shared empty matrix if {@code a} has no rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} or a row is {@code null}, the rows have different lengths,
     *         or two positions reference the same row array
     */
    public static ShortMatrix wrap(final short[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);
        return a.length == 0 ? EMPTY_SHORT_MATRIX : new ShortMatrix(a);
    }

    /**
     * Creates a {@code ShortMatrix} from the supplied two-dimensional array.
     *
     * <p>When {@code a} has at least one row, unlike {@link #wrap(short[]...)}, which shares the caller's row arrays, this factory clones
     * every row and stores those clones in a newly allocated outer array. Subsequent modifications to {@code a} (or its rows)
     * are therefore <b>not</b> visible through the returned matrix, and vice versa. A zero-row input is canonicalized to the
     * shared empty matrix, so the identity of the supplied outer array is not retained.</p>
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
     * <p>Because every row is cloned, an input that repeats the same row array is accepted here,
     * while {@code wrap(...)} would reject it.</p>
     *
     * @param a the two-dimensional short array to copy, or a zero-row array for an empty matrix; must not be {@code null}
     * @return a new {@code ShortMatrix} backed by a deep copy of {@code a}, or the shared empty matrix if {@code a} has no rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row of {@code a} is {@code null}, or if the rows have
     *         different lengths (i.e. the array is not rectangular)
     * @see #wrap(short[]...)
     * @see #copy()
     */
    public static ShortMatrix copyOf(final short[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_SHORT_MATRIX;
        }

        // Snapshot the outer array before validation so a concurrent write to `a` cannot swap in a null
        // or jagged row between the check pass and the clone pass.
        final short[][] rows = a.clone();
        final short[] firstRow = rows[0];

        if (firstRow == null) {
            throw new IllegalArgumentException("Row 0 cannot be null");
        }

        final int columnCount = firstRow.length;
        final int len = rows.length;

        for (int i = 1; i < len; i++) {
            final short[] row = rows[i];

            if (row == null) {
                throw new IllegalArgumentException(formatMsg("Row {} cannot be null", i));
            }

            if (row.length != columnCount) {
                throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, columnCount, i, row.length));
            }
        }

        if (columnCount == 0) {
            for (int i = 0; i < len; i++) {
                rows[i] = new short[0];
            }
        } else {
            for (int i = 0; i < len; i++) {
                rows[i] = rows[i].clone();
            }
        }

        return wrapResult(rows, columnCount);
    }

    /**
     * Creates a new {@code 1 x columnCount} matrix filled with pseudo-random {@code short} values
     * drawn uniformly from the entire {@code short} range.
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
     * @param columnCount the number of columns in the new matrix; must be {@code >= 0}
     * @return a new {@code ShortMatrix} of dimensions {@code 1 x columnCount} filled with random values
     * @throws IllegalArgumentException if {@code columnCount} is negative
     * @see #randomRow(int, RandomGenerator)
     * @see #random(int, int)
     */
    public static ShortMatrix randomRow(final int columnCount) throws IllegalArgumentException {
        return random(1, columnCount);
    }

    /**
     * Creates a one-row matrix using the supplied source of randomness.
     *
     * <p>When {@code columnCount > 0}, elements are drawn from left to right (column {@code 0} to
     * {@code columnCount - 1}) by calling {@code (short) (randomGenerator.nextInt(65536) + Short.MIN_VALUE)}
     * once per cell. When {@code columnCount == 0}, {@code randomGenerator} is not invoked.</p>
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
     * @param columnCount the number of columns; must be non-negative
     * @param randomGenerator the source of randomness; must not be {@code null}
     * @return a new {@code 1 x columnCount} matrix
     * @throws IllegalArgumentException if {@code columnCount} is negative or {@code randomGenerator} is {@code null}
     * @throws RuntimeException if {@code randomGenerator.nextInt(int)} fails while generating a matrix element
     * @see #randomRow(int)
     * @see #random(int, int, RandomGenerator)
     */
    public static ShortMatrix randomRow(final int columnCount, final RandomGenerator randomGenerator) throws IllegalArgumentException, RuntimeException {
        return random(1, columnCount, randomGenerator);
    }

    /**
     * Creates a new matrix of the specified dimensions filled with pseudo-random {@code short} values
     * drawn uniformly from the entire {@code short} range.
     *
     * <p>When {@code rowCount == 0 || columnCount == 0} ({@code elementCount == 0}), no random values
     * are drawn.</p>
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
     * @param rowCount the number of rows in the new matrix; must be {@code >= 0}
     * @param columnCount the number of columns in the new matrix; must be {@code >= 0}
     * @return a new {@code ShortMatrix} of dimensions {@code rowCount x columnCount} filled with random values,
     *         or the shared empty matrix if both dimensions are {@code 0}
     * @throws IllegalArgumentException if {@code rowCount} or {@code columnCount} is negative
     * @see #random(int, int, RandomGenerator)
     * @see #randomRow(int)
     */
    public static ShortMatrix random(final int rowCount, final int columnCount) throws IllegalArgumentException {
        N.checkArgument(rowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.rowCount, rowCount);
        N.checkArgument(columnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.columnCount, columnCount);

        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_SHORT_MATRIX;
        }

        final short[][] a = new short[rowCount][columnCount];

        if (rowCount > 0 && columnCount > 0) {
            // Unpack four uniform 16-bit shorts per nextLong() and carry leftover 16-bit chunks across row boundaries.
            final ThreadLocalRandom rnd = ThreadLocalRandom.current();
            long bits = 0;
            int available = 0;

            for (final short[] row : a) {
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
            }
        }

        return wrapResult(a, columnCount);
    }

    /**
     * Creates a matrix whose values are drawn uniformly from the complete {@code short} range by
     * the supplied source of randomness. Supplying the generator makes reproducible generation
     * possible when it has a deterministic seed.
     *
     * <p>When {@code rowCount > 0 && columnCount > 0}, elements are drawn in row-major order
     * (row {@code 0} to {@code rowCount - 1}, column {@code 0} to {@code columnCount - 1}) by calling
     * {@code (short) (randomGenerator.nextInt(65536) + Short.MIN_VALUE)} once per cell. When
     * {@code rowCount == 0 || columnCount == 0} ({@code elementCount == 0}), {@code randomGenerator}
     * is not invoked.</p>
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
     * @param rowCount the number of rows; must be non-negative
     * @param columnCount the number of columns; must be non-negative
     * @param randomGenerator the source of randomness; must not be {@code null}
     * @return a new matrix with the requested shape (including {@code 0 x columnCount} and {@code rowCount x 0}),
     *         or the shared empty matrix if both dimensions are {@code 0}
     * @throws IllegalArgumentException if either dimension is negative or {@code randomGenerator} is {@code null}
     * @throws RuntimeException if {@code randomGenerator.nextInt(int)} fails while generating a matrix element
     * @see #random(int, int)
     * @see #randomRow(int, RandomGenerator)
     */
    public static ShortMatrix random(final int rowCount, final int columnCount, final RandomGenerator randomGenerator)
            throws IllegalArgumentException, RuntimeException {
        N.checkArgument(rowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.rowCount, rowCount);
        N.checkArgument(columnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.columnCount, columnCount);
        N.checkArgNotNull(randomGenerator, cs.randomGenerator);

        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_SHORT_MATRIX;
        }

        final short[][] a = new short[rowCount][columnCount];

        if (columnCount > 0) {
            for (final short[] ea : a) {
                for (int i = 0; i < columnCount; i++) {
                    ea[i] = (short) (randomGenerator.nextInt(BOUND) + Short.MIN_VALUE);
                }
            }
        }

        return wrapResult(a, columnCount);
    }

    /**
     * Creates a 1-row {@code ShortMatrix} containing the half-open range
     * {@code [startInclusive, endExclusive)} with step {@code 1}.
     * If {@code startInclusive >= endExclusive}, a {@code 1x0} matrix is returned.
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
     * @return a new {@code 1xn} {@code ShortMatrix} where {@code n = max(0, endExclusive - startInclusive)}
     */
    public static ShortMatrix range(final short startInclusive, final short endExclusive) {
        final short[] row = ownedRangeRow(Array.range(startInclusive, endExclusive));
        return wrapResult(new short[][] { row }, row.length);
    }

    /**
     * Creates a 1-row {@code ShortMatrix} containing the half-open range
     * {@code [startInclusive, endExclusive)} stepped by {@code step}.
     * The step size can be positive (for ascending sequences) or negative (for descending sequences).
     * If the step direction does not advance from {@code startInclusive} toward {@code endExclusive},
     * a {@code 1x0} matrix is returned.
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
     * @param step the step size (must not be zero; positive for ascending, negative for descending)
     * @return a new {@code 1xn} {@code ShortMatrix} of values from {@code startInclusive} stepped by {@code step}
     * @throws IllegalArgumentException if {@code step} is zero
     */
    public static ShortMatrix range(final short startInclusive, final short endExclusive, final short step) throws IllegalArgumentException {
        N.checkArgument(step != 0, "Parameter '{}' cannot be zero", cs.step);

        final short[] row = ownedRangeRow(Array.range(startInclusive, endExclusive, step));
        return wrapResult(new short[][] { row }, row.length);
    }

    /**
     * Creates a 1-row {@code ShortMatrix} containing the closed range
     * {@code [startInclusive, endInclusive]} with step {@code 1}.
     * Unlike {@link #range(short, short)} this includes {@code endInclusive}.
     * If {@code startInclusive > endInclusive}, a {@code 1x0} matrix is returned.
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
     * @return a new {@code 1xn} {@code ShortMatrix} where {@code n = max(0, endInclusive - startInclusive + 1)}
     */
    public static ShortMatrix rangeClosed(final short startInclusive, final short endInclusive) {
        final short[] row = ownedRangeRow(Array.rangeClosed(startInclusive, endInclusive));
        return wrapResult(new short[][] { row }, row.length);
    }

    /**
     * Creates a 1-row {@code ShortMatrix} containing the closed range
     * {@code [startInclusive, endInclusive]} stepped by {@code step}.
     * The step size can be positive (for ascending sequences) or negative (for descending sequences).
     * {@code endInclusive} is included only if it is reachable from {@code startInclusive} via {@code step};
     * otherwise the last element is the reachable value nearest to {@code endInclusive} without stepping past it.
     * If the bounds differ and the step direction does not advance toward {@code endInclusive}, a {@code 1x0} matrix is returned.
     * Equal bounds produce a single element for any nonzero step; a zero step is rejected even when the bounds are equal.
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
     * @param endInclusive the ending value (inclusive, if reachable by stepping)
     * @param step the step size (must not be zero; positive for ascending, negative for descending)
     * @return a new {@code 1xn} {@code ShortMatrix} of values from {@code startInclusive} stepped by {@code step}
     * @throws IllegalArgumentException if {@code step} is zero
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
     * Creates a square matrix from the specified main diagonal elements (upper-left to lower-right).
     * All other elements are set to zero.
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
     * @param mainDiagonal the array of main-diagonal elements; must not be {@code null}, but may be empty
     * @return a new {@code n x n} {@code ShortMatrix} (where {@code n = mainDiagonal.length}) with
     *         the supplied values on the main diagonal and {@code 0} elsewhere; the shared empty
     *         matrix if {@code mainDiagonal} is empty
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null}
     * @see #ofAntiDiagonal(short[])
     * @see #ofDiagonals(short[], short[])
     */
    public static ShortMatrix ofMainDiagonal(final short[] mainDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(mainDiagonal, cs.mainDiagonal);

        return ofDiagonals(mainDiagonal, null);
    }

    /**
     * Creates a square matrix from the specified anti-diagonal elements (upper-right to lower-left).
     * All other elements are set to zero.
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
     * @param antiDiagonal the array of anti-diagonal elements; must not be {@code null}, but may be empty
     * @return a new {@code n x n} {@code ShortMatrix} (where {@code n = antiDiagonal.length}) with
     *         the supplied values on the anti-diagonal and {@code 0} elsewhere; the shared empty
     *         matrix if {@code antiDiagonal} is empty
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null}
     * @see #ofMainDiagonal(short[])
     * @see #ofDiagonals(short[], short[])
     */
    public static ShortMatrix ofAntiDiagonal(final short[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);

        return ofDiagonals(null, antiDiagonal);
    }

    /**
     * Creates a square matrix from the specified main diagonal and anti-diagonal elements.
     * All other elements are set to zero. At least one array must be non-{@code null}; if both arrays
     * contain elements, they must have the same length.
     * The resulting matrix has dimensions {@code n x n}, where {@code n} is the length of the
     * non-empty diagonal array. If neither input contains any elements, the shared empty matrix is returned.
     * When both diagonals are provided and they overlap (at the center element of odd-sized matrices),
     * the main diagonal value takes precedence.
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
     * @param mainDiagonal the array of main-diagonal elements; may be {@code null} if {@code antiDiagonal} is non-{@code null};
     *        may be empty
     * @param antiDiagonal the array of anti-diagonal elements; may be {@code null} if {@code mainDiagonal} is non-{@code null};
     *        may be empty
     * @return a square matrix with the specified diagonals, or an empty matrix when both supplied diagonals are empty or one is {@code null} and the other is empty
     * @throws IllegalArgumentException if both {@code mainDiagonal} and {@code antiDiagonal} are {@code null}, or if both arrays are non-empty and have different lengths
     * @see #ofMainDiagonal(short[])
     * @see #ofAntiDiagonal(short[])
     */
    public static ShortMatrix ofDiagonals(final short[] mainDiagonal, final short[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgument(mainDiagonal != null || antiDiagonal != null, "Both '{}' and '{}' cannot be null", cs.mainDiagonal, cs.antiDiagonal);

        final boolean hasMain = N.notEmpty(mainDiagonal);
        final boolean hasAnti = N.notEmpty(antiDiagonal);

        N.checkArgument(!hasMain || !hasAnti || mainDiagonal.length == antiDiagonal.length,
                "The lengths of 'mainDiagonal' and 'antiDiagonal' must be the same: mainDiagonal length={}, antiDiagonal length={}", N.len(mainDiagonal),
                N.len(antiDiagonal));

        final int len = hasMain ? mainDiagonal.length : (hasAnti ? antiDiagonal.length : 0);

        if (len == 0) {
            return EMPTY_SHORT_MATRIX;
        }

        final short[][] result = new short[len][len];

        if (hasMain && hasAnti) {
            // Write anti-diagonal first so mainDiagonal wins at the center cell when len is odd.
            for (int i = 0; i < len; i++) {
                final short[] row = result[i];
                row[len - 1 - i] = antiDiagonal[i];
                row[i] = mainDiagonal[i];
            }
        } else if (hasMain) {
            for (int i = 0; i < len; i++) {
                result[i][i] = mainDiagonal[i]; // NOSONAR
            }
        } else {
            for (int i = 0; i < len; i++) {
                result[i][len - 1 - i] = antiDiagonal[i];
            }
        }

        return wrapResult(result, len);
    }

    /**
     * Converts a boxed {@link Matrix Matrix&lt;Short&gt;} to a primitive {@code ShortMatrix}.
     * {@code null} elements in the source are converted to {@code 0}.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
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
     * @param x the boxed {@code Short} matrix to convert; must not be {@code null}
     * @return a new {@code ShortMatrix} with primitive short values and the same shape as {@code x}
     *         (preserving degenerate {@code 0 x N} and {@code N x 0} shapes), or the shared
     *         {@link #empty()} instance if {@code x} is {@code 0 x 0}
     * @throws IllegalArgumentException if {@code x} is {@code null}
     * @see #boxed()
     */
    public static ShortMatrix unbox(final Matrix<Short> x) throws IllegalArgumentException {
        N.checkArgNotNull(x, cs.x);

        final int rows = x.rowCount;
        final int cols = x.columnCount;

        if (rows == 0 && cols == 0) {
            return EMPTY_SHORT_MATRIX;
        }

        final short[][] result = new short[rows][cols];

        if (rows == 0 || cols == 0) {
            return wrapResult(result, cols);
        }

        // Read as Object[][] to tolerate a heap-polluted Matrix<Short> backed by Object[][];
        // each element is checked via (Short) cast just like mapToShort.
        final Object[][] src = x.a;

        if (Matrices.shouldRunInParallel(x, x.elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rows, cols, Short.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final Object[] srcRow = src[i];
                    final short[] dstRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        final Short value = (Short) srcRow[j];
                        dstRow[j] = value == null ? SHORT_0 : value;
                    }
                }
            });
        } else {
            for (int i = 0; i < rows; i++) {
                final Object[] srcRow = src[i];
                final short[] dstRow = result[i];

                for (int j = 0; j < cols; j++) {
                    final Short value = (Short) srcRow[j];
                    dstRow[j] = value == null ? SHORT_0 : value;
                }
            }
        }

        return wrapResult(result, cols);
    }

    /**
     * Returns the element at the specified row and column indices.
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
     * @return the element at position {@code (rowIndex, columnIndex)}
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public short get(final int rowIndex, final int columnIndex) throws ArrayIndexOutOfBoundsException {
        return a[rowIndex][columnIndex];
    }

    /**
     * Returns the element at the specified point.
     * This is a convenience method that accepts a Point object instead of separate row and column indices.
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
     * @param point the point containing row and column indices (must not be {@code null})
     * @return the short element at the specified point
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)},
     *         or if {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #get(int, int)
     */
    public short get(final Point point) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        return a[point.rowIndex()][point.columnIndex()];
    }

    /**
     * Sets the element at the specified row and column indices.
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
     * @param value the value to set
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public void set(final int rowIndex, final int columnIndex, final short value) throws ArrayIndexOutOfBoundsException {
        a[rowIndex][columnIndex] = value;
    }

    /**
     * Sets the element at the specified point to the given value.
     * This is a convenience method that accepts a Point object instead of separate row and column indices.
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
     * @param point the point containing row and column indices (must not be {@code null})
     * @param value the new short value to set at the specified point
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)},
     *         or if {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #set(int, int, short)
     */
    public void set(final Point point, final short value) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        a[point.rowIndex()][point.columnIndex()] = value;
    }

    /**
     * Returns the element directly above the specified position, or an empty {@link OptionalShort}
     * if the position is on the top edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalShort} is returned for the top
     * row instead of an out-of-bounds exception.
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
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalShort} containing the element at position {@code (rowIndex - 1, columnIndex)},
     *         or empty if {@code rowIndex == 0}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalShort valueAbove(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == 0 ? OptionalShort.empty() : OptionalShort.of(a[rowIndex - 1][columnIndex]);
    }

    /**
     * Returns the element directly below the specified position, or an empty {@link OptionalShort}
     * if the position is on the bottom edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalShort} is returned for the
     * bottom row instead of an out-of-bounds exception.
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
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalShort} containing the element at position {@code (rowIndex + 1, columnIndex)},
     *         or empty if {@code rowIndex == rowCount - 1}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalShort valueBelow(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == rowCount - 1 ? OptionalShort.empty() : OptionalShort.of(a[rowIndex + 1][columnIndex]);
    }

    /**
     * Returns the element directly to the left of the specified position, or an empty
     * {@link OptionalShort} if the position is on the leftmost edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalShort} is returned for the
     * leftmost column instead of an out-of-bounds exception.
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
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalShort} containing the element at position {@code (rowIndex, columnIndex - 1)},
     *         or empty if {@code columnIndex == 0}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalShort valueLeft(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == 0 ? OptionalShort.empty() : OptionalShort.of(a[rowIndex][columnIndex - 1]);
    }

    /**
     * Returns the element directly to the right of the specified position, or an empty
     * {@link OptionalShort} if the position is on the rightmost edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalShort} is returned for the
     * rightmost column instead of an out-of-bounds exception.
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
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalShort} containing the element at position {@code (rowIndex, columnIndex + 1)},
     *         or empty if {@code columnIndex == columnCount - 1}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalShort valueRight(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == columnCount - 1 ? OptionalShort.empty() : OptionalShort.of(a[rowIndex][columnIndex + 1]);
    }

    /**
     * Returns the specified row as a live reference to the underlying {@code short[]} storage.
     *
     * <p><b>&#9888;&#65039; Live view:</b> This method returns the internal array, not a copy. Modifications to the
     * returned array will affect the matrix and vice versa. Use {@link #rowCopy(int)} if you need
     * an independent copy.</p>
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
     * @param rowIndex the index of the row to retrieve (0-based)
     * @return the specified row as a direct reference to internal storage
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @see #rowCopy(int)
     */
    @Override
    public short[] rowView(final int rowIndex) throws IndexOutOfBoundsException {
        checkRowIndex(rowIndex);

        return a[rowIndex];
    }

    /**
     * Returns a defensive copy of the specified row as a new {@code short[]}.
     * Changes to the returned array do not affect this matrix and vice versa.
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
     * @param rowIndex the index of the row to retrieve (0-based)
     * @return a new short array of length {@code columnCount} containing the values of the specified row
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
     * Returns a defensive copy of the specified column as a new {@code short[]}.
     *
     * <p>Unlike {@link #rowView(int)}, this method always returns a new array copy since
     * columns are not stored contiguously in memory. Modifications to the returned array
     * will not affect the matrix.</p>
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
     * @param columnIndex the index of the column to retrieve (0-based)
     * @return a new short array of length {@code rowCount} containing the values of the specified column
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
     * Sets the values of the specified row by copying from the provided array.
     * All elements in the row are replaced with values from the provided array.
     *
     * <p>The values from the source array are copied into the matrix row.
     * The source array must have exactly the same length as the number of columns in the matrix.</p>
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
     * @param rowIndex the index of the row to set (0-based)
     * @param row the array of values to copy into the row; must be non-{@code null} and of length {@code columnCount}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @throws IllegalArgumentException if {@code row} is {@code null} or if {@code row.length != columnCount}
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
     * @param columnIndex the index of the column to set (0-based)
     * @param column the array of values to copy into the column; must be non-{@code null} and of length {@code rowCount}
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @throws IllegalArgumentException if {@code column} is {@code null} or if {@code column.length != rowCount}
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.updateRow(0, x -> (short) (x * 2));
     * matrix.rowCopy(0);                      // returns [2, 4, 6]
     *
     * matrix.updateRow(1, x -> (short) 0);
     * matrix.rowCopy(1);                      // returns [0, 0, 0]
     *
     * matrix.updateRow(5, x -> x);           // throws IndexOutOfBoundsException (rowIndex out of bounds)
     * matrix.updateRow(0, null);             // throws IllegalArgumentException (operator is null)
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
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}, {5, 6}});
     * matrix.updateColumn(0, x -> (short) (x + 10));
     * matrix.columnCopy(0);                   // returns [11, 13, 15]
     *
     * matrix.updateColumn(1, x -> (short) -x);
     * matrix.columnCopy(1);                   // returns [-2, -4, -6]
     *
     * matrix.updateColumn(5, x -> x);        // throws IndexOutOfBoundsException (columnIndex out of bounds)
     * matrix.updateColumn(0, null);          // throws IllegalArgumentException (operator is null)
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
     * Returns a copy of the main diagonal elements (upper-left to lower-right) as an array.
     * Rectangular matrices have {@code min(rowCount, columnCount)} diagonal elements.
     *
     * <p>This method extracts the main diagonal elements at positions (0,0), (1,1), (2,2), etc.
     * The returned array is a copy; modifications to it will not affect the matrix.</p>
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
     * @return a new short array containing a copy of the main diagonal elements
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
     * Sets the elements on the main diagonal (upper-left to lower-right).
     * The supplied array must have exactly {@code min(rowCount, columnCount)} elements.
     *
     * <p>This method sets the main diagonal elements at positions (0,0), (1,1), (2,2), etc.</p>
     *
     * <p>The supplied array may be one of this matrix's live backing rows (for example a value returned
     * by {@link #rowView(int)}); each index {@code i} writes only to row {@code i}, so every value read
     * is still the one in place when this method was called.</p>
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
     * @param mainDiagonal the new values for the main diagonal; must be non-{@code null} and have the diagonal length
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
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
     * Updates the values on the main diagonal (upper-left to lower-right) by applying the specified operator.
     * Rectangular matrices update {@code min(rowCount, columnCount)} elements.
     *
     * <p>If {@code operator} throws, updates already completed are retained; this method does not
     * roll back changes.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * matrix.updateMainDiagonal(x -> (short) (x * x));
     * matrix.mainDiagonalCopy();              // returns [1, 16]
     * matrix.get(0, 1);                       // returns 2 (off-diagonal unchanged)
     *
     * matrix.updateMainDiagonal(null);       // throws IllegalArgumentException (operator is null)
     * ShortMatrix rectangular = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.updateMainDiagonal(x -> (short) -x); // updates two diagonal cells
     * }</pre>
     *
     * @param <E> the type of exception that the operator may throw
     * @param operator the operator to apply to each diagonal element; receives current element value and returns new value
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while transforming a matrix element
     */
    public <E extends Exception> void updateMainDiagonal(final Throwables.ShortUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        for (int i = 0, len = diagonalLength(); i < len; i++) {
            final short[] row = a[i];
            row[i] = operator.applyAsShort(row[i]);
        }
    }

    /**
     * Returns a copy of the anti-diagonal elements (upper-right to lower-left) as an array.
     * Rectangular matrices have {@code min(rowCount, columnCount)} anti-diagonal elements, starting
     * at the top-right corner.
     *
     * <p>This method extracts the anti-diagonal (secondary diagonal) elements from
     * upper-right toward the lower-left, at positions {@code (i, columnCount - i - 1)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     * The returned array is a copy; modifications to it will not affect the matrix.</p>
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
     * @return a new short array containing a copy of the anti-diagonal elements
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
     * Sets the elements on the anti-diagonal (upper-right to lower-left).
     * The supplied array must have exactly {@code min(rowCount, columnCount)} elements.
     *
     * <p>This method sets the anti-diagonal (secondary diagonal) elements from
     * top-right toward the lower-left, at positions {@code (i, columnCount - i - 1)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.</p>
     *
     * <p>The supplied array may be one of this matrix's live backing rows (for example a value returned
     * by {@link #rowView(int)}); the values read are still the ones in place when this method was called.</p>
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
     * @param antiDiagonal the new values for the anti-diagonal; must be non-{@code null} and have the diagonal length
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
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
     * Updates the values on the anti-diagonal (upper-right to lower-left) by applying the specified operator.
     * Rectangular matrices update {@code min(rowCount, columnCount)} elements.
     *
     * <p>If {@code operator} throws, updates already completed are retained; this method does not
     * roll back changes.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * matrix.updateAntiDiagonal(x -> (short) -x);
     * matrix.antiDiagonalCopy();              // returns [-2, -3]
     * matrix.get(0, 0);                       // returns 1 (off anti-diagonal unchanged)
     *
     * matrix.updateAntiDiagonal(null);       // throws IllegalArgumentException (operator is null)
     * ShortMatrix rectangular = ShortMatrix.wrap(new short[][] {{1, 2, 3}, {4, 5, 6}});
     * rectangular.updateAntiDiagonal(x -> (short) -x); // updates two anti-diagonal cells
     * }</pre>
     *
     * @param <E> the type of exception that the operator may throw
     * @param operator the operator to apply to each anti-diagonal element; receives current element value and returns new value
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while transforming a matrix element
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
     * Updates all elements in the matrix in-place by applying the specified operator.
     * This modifies the matrix directly.
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When this operation is not parallelized, elements are processed in row-major order; when it is
     * parallelized, the encounter order is unspecified.</p>
     *
     * <p>If {@code operator} throws, updates already completed are retained; this method does not
     * roll back changes. Sequential traversal stops at the failing call. During parallel execution,
     * other callbacks may already be running when a failure occurs.</p>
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
     * @param <E> the type of exception that the operator may throw
     * @param operator the operator to apply to each element; receives the current element value
     *             and returns the new value
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while transforming a matrix element
     */
    public <E extends Exception> void updateAll(final Throwables.ShortUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Short.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * @param <E> the type of exception that the mapper may throw
     * @param mapper the function that receives row index and column index (0-based) and returns
     *             the new value for that position; the returned {@code Short} is unboxed, so it
     *             must not be {@code null}
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping matrix coordinates
     * @throws NullPointerException if {@code mapper} returns {@code null} for any position
     */
    public <E extends Exception> void updateAll(final Throwables.IntBiFunction<? extends Short, E> mapper)
            throws IllegalArgumentException, E, NullPointerException {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Short.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * Conditionally replaces elements in-place based on a predicate.
     * All elements that satisfy the predicate are replaced with the specified new value.
     * This modifies the matrix directly.
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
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
     * @param <E> the type of exception that the predicate may throw
     * @param predicate the condition to test each element; elements for which this returns
     *                  {@code true} will be replaced
     * @param newValue the value to use for replacing matching elements
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a matrix element
     */
    public <E extends Exception> void replaceIf(final Throwables.ShortPredicate<E> predicate, final short newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Short.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * @param <E> the type of exception that the predicate may throw
     * @param predicate the condition that tests row index and column index (0-based); elements
     *                  at positions for which this returns {@code true} will be replaced
     * @param newValue the value to use for replacing matching elements
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing matrix coordinates
     */
    public <E extends Exception> void replaceIf(final Throwables.IntBiPredicate<E> predicate, final short newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Short.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * Creates a new ShortMatrix by applying a transformation function to each element.
     * The original matrix is not modified; a new matrix with transformed values is returned.
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When this operation is not parallelized, elements are processed in row-major order; when it is
     * parallelized, the encounter order is unspecified.
     * This is the non-mutating counterpart to {@link #updateAll(Throwables.ShortUnaryOperator)}.</p>
     *
     * <p>If {@code mapper} throws, sequential traversal stops at the failing call. During parallel
     * execution, other callbacks may already be running when a failure occurs.</p>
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
     * @param <E> the type of exception that the function may throw
     * @param mapper the function to apply to each element; receives the current element value
     *             and returns the transformed value
     * @return a new ShortMatrix with transformed values
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping a matrix element
     * @see #updateAll(Throwables.ShortUnaryOperator)
     */
    public <E extends Exception> ShortMatrix map(final Throwables.ShortUnaryOperator<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_SHORT_MATRIX : wrapResult(new short[rowCount][columnCount], columnCount);
        }

        final short[][] result = new short[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Short.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final short[] row = a[i];
                    final short[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsShort(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final short[] row = a[i];
                final short[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = mapper.applyAsShort(row[j]);
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Creates a new Matrix by applying a function that converts short values to objects of type R.
     *
     * <p>This operation may be executed in parallel for better performance on large matrices. If parallelized, the supplied function must be thread-safe.
     * When this operation is not parallelized, elements are processed in row-major order; when it is
     * parallelized, the encounter order is unspecified.</p>
     *
     * <p>If {@code mapper} throws, sequential traversal stops at the failing call. During parallel
     * execution, other callbacks may already be running when a failure occurs.</p>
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
     * @param <R> the element type of the resulting matrix
     * @param <E> the type of exception that the function may throw
     * @param mapper the function to convert short values to type {@code R}
     * @param targetElementType the {@code Class} object for type {@code R} (used to allocate the
     *        {@code R[][]} backing array); primitive scalar classes (such as {@code int.class}) are
     *        normalized to their wrapper classes (while primitive array classes such as {@code int[].class}
     *        retain their exact component type); must not be {@code null} or {@code void.class}
     * @return a new {@link Matrix Matrix&lt;R&gt;} containing the mapped values
     * @throws IllegalArgumentException if {@code mapper} or {@code targetElementType} is {@code null},
     *         or if {@code targetElementType} is {@code void.class} or an array type with 254 or more dimensions
     * @throws E if {@code mapper} throws while mapping a matrix element
     * @throws ArrayStoreException if a mapped value cannot be stored in an array of {@code targetElementType}
     *         (or its wrapper type for a primitive class)
     */
    public <R, E extends Exception> Matrix<R> mapToObj(final Throwables.ShortFunction<? extends R, E> mapper, final Class<R> targetElementType)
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
                    final short[] row = a[i];
                    final R[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.apply(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final short[] row = a[i];
                final R[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = mapper.apply(row[j]);
                }
            }
        }

        return Matrix.newResult(result, targetElementType, columnCount);
    }

    /**
     * Fills all elements of the matrix with the specified value.
     * The matrix is modified in-place.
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
     * @param value the value to fill the matrix with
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
     * Copies values into this matrix from another two-dimensional array, starting at position {@code (0, 0)}.
     * Equivalent to {@code copyFrom(0, 0, source)}.
     * The source array can be smaller than this matrix; only the overlapping region is copied.
     * If the source array is larger, only the portion that fits is copied. {@code null} rows in
     * {@code source} are skipped (the corresponding row of this matrix is left unchanged).
     * Rows of {@code source} may be live backing rows of this matrix (for example arrays returned by
     * {@link #rowView(int)}); aliased rows are snapshotted safely so every source value read is as it
     * was when this method was called.
     * The matrix is modified in-place.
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
     * @param source the two-dimensional array to copy values from; must not be {@code null}
     * @throws IllegalArgumentException if {@code source} is {@code null}
     * @see #copyFrom(int, int, short[][])
     */
    public void copyFrom(final short[][] source) throws IllegalArgumentException {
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
     * @param destRowIndex the target row index in this matrix (0-based, must satisfy {@code 0 <= destRowIndex <= rowCount})
     * @param destColumnIndex the target column index in this matrix (0-based, must satisfy {@code 0 <= destColumnIndex <= columnCount})
     * @param source the source array to copy values from; must not be {@code null}
     * @throws IndexOutOfBoundsException if {@code destRowIndex < 0} or {@code destRowIndex > rowCount},
     *         or if {@code destColumnIndex < 0} or {@code destColumnIndex > columnCount}
     * @throws IllegalArgumentException if {@code source} is {@code null}
     */
    public void copyFrom(final int destRowIndex, final int destColumnIndex, final short[][] source) throws IndexOutOfBoundsException, IllegalArgumentException {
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

        final short[][] sourceSnapshot = snapshotRowsIfBackingRows(source, destRowIndex, destColumnIndex);
        final int maxCopyCols = columnCount - destColumnIndex;

        for (int i = 0, minLen = Math.min(rowCount - destRowIndex, sourceSnapshot.length); i < minLen; i++) {
            final short[] srcRow = sourceSnapshot[i];

            if (srcRow != null) {
                final short[] dstRow = a[i + destRowIndex];
                final int copyLen = Math.min(srcRow.length, maxCopyCols);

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
     * @return a copy of this matrix with full independence guarantee, or the shared {@link #empty()} instance
     *         if this matrix is {@code 0 x 0} (it has no cells to share)
     */
    @Override
    public ShortMatrix copy() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_SHORT_MATRIX;
        }

        final short[][] c = new short[rowCount][];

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
     * @return a new {@code ShortMatrix} containing the specified rows with shape
     *         {@code (toRowIndex - fromRowIndex) x columnCount} (preserving degenerate {@code 0 x N}
     *         and {@code N x 0} shapes), or the shared {@link #empty()} instance if the result is {@code 0 x 0}
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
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
     * Creates a copy of a submatrix defined by row and column ranges.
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
     * @return a new {@code ShortMatrix} containing the specified submatrix with shape
     *         {@code (toRowIndex - fromRowIndex) x (toColumnIndex - fromColumnIndex)} (preserving degenerate
     *         {@code 0 x N} and {@code N x 0} shapes), or the shared {@link #empty()} instance if the result is {@code 0 x 0}
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         {@code fromRowIndex > toRowIndex}, {@code fromColumnIndex < 0},
     *         {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     */
    @Override
    public ShortMatrix copyRegion(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex)
            throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        final int newRowCount = toRowIndex - fromRowIndex;
        final int newColumnCount = toColumnIndex - fromColumnIndex;

        if (newRowCount == 0 && newColumnCount == 0) {
            return EMPTY_SHORT_MATRIX;
        }

        if (newRowCount == 0) {
            return wrapResult(new short[0][], newColumnCount);
        }

        if (newColumnCount == 0) {
            return wrapResult(new short[newRowCount][0], 0);
        }

        final short[][] c = new short[newRowCount][];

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
     * anchored at the top-left corner of this matrix. New cells are filled with {@code 0}.
     *
     * <ul>
     *   <li><b>If a dimension shrinks</b> — elements beyond the new boundary are discarded
     *       (excess rows removed from the bottom, excess columns removed from the right).</li>
     *   <li><b>If a dimension grows</b> — new cells are filled with {@code 0}.</li>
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
     * @param newRowCount the row count of the returned matrix; must be {@code >= 0}
     * @param newColumnCount the column count of the returned matrix; must be {@code >= 0}
     * @return a new ShortMatrix with the specified dimensions
     * @throws IllegalArgumentException if {@code newRowCount} or {@code newColumnCount} is negative
     * @see #resize(int, int, short)
     * @see #pad(int, int, int, int)
     */
    @Override
    public ShortMatrix resize(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        return resize(newRowCount, newColumnCount, SHORT_0);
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
     * <p><b>Comparison with {@link #pad(int, int, int, int, short)}:</b>
     * {@code resize} takes <em>absolute</em> target dimensions and may truncate existing content.
     * {@code pad} takes <em>relative</em> padding amounts per edge and <em>never truncates</em>.
     * Use {@code pad} when the entire original content must be preserved.</p>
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
     * @param newRowCount the row count of the returned matrix; must be {@code >= 0}
     * @param newColumnCount the column count of the returned matrix; must be {@code >= 0}
     * @param defaultValue the value used to fill cells that are added when a dimension grows;
     *        ignored when neither dimension grows
     * @return a new ShortMatrix with the specified dimensions
     * @throws IllegalArgumentException if {@code newRowCount} or {@code newColumnCount} is negative
     * @see #resize(int, int)
     * @see #pad(int, int, int, int, short)
     */
    public ShortMatrix resize(final int newRowCount, final int newColumnCount, final short defaultValue) throws IllegalArgumentException {
        N.checkArgument(newRowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newRowCount, newRowCount);
        N.checkArgument(newColumnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newColumnCount, newColumnCount);

        if (newRowCount <= rowCount && newColumnCount <= columnCount) {
            return copyRegion(0, newRowCount, 0, newColumnCount);
        }

        if (newColumnCount == 0) {
            return wrapResult(new short[newRowCount][0], 0);
        }

        final boolean fillDefaultValue = defaultValue != SHORT_0;
        final short[][] result = new short[newRowCount][];
        final int copiedRowCount = Math.min(rowCount, newRowCount);
        final boolean fillTrailingCols = fillDefaultValue && columnCount < newColumnCount;

        for (int i = 0; i < copiedRowCount; i++) {
            final short[] row = java.util.Arrays.copyOf(a[i], newColumnCount);

            if (fillTrailingCols) {
                java.util.Arrays.fill(row, columnCount, newColumnCount, defaultValue);
            }

            result[i] = row;
        }

        for (int i = copiedRowCount; i < newRowCount; i++) {
            final short[] row = new short[newColumnCount];

            if (fillDefaultValue) {
                java.util.Arrays.fill(row, defaultValue);
            }

            result[i] = row;
        }

        return wrapResult(result, newColumnCount);
    }

    /**
     * Returns a new matrix formed by surrounding this matrix with padding on all four edges.
     * New cells are filled with {@code 0}.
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
     * @param padTop number of padding rows to add above the original matrix; must be {@code >= 0}
     * @param padBottom number of padding rows to add below the original matrix; must be {@code >= 0}
     * @param padLeft number of padding columns to add to the left of the original matrix; must be {@code >= 0}
     * @param padRight number of padding columns to add to the right of the original matrix; must be {@code >= 0}
     * @return a new ShortMatrix with dimensions {@code (padTop + rowCount + padBottom) × (padLeft + columnCount + padRight)}
     * @throws IllegalArgumentException if any padding parameter is negative or either resulting dimension overflows {@code int}
     * @see #pad(int, int, int, int, short)
     * @see #resize(int, int)
     */
    @Override
    public ShortMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight) throws IllegalArgumentException {
        return pad(padTop, padBottom, padLeft, padRight, SHORT_0);
    }

    /**
     * Returns a new matrix formed by surrounding this matrix with padding on all four edges.
     * New cells are filled with {@code defaultValue}.
     *
     * <p>Unlike {@link #resize(int, int, short)}, this method <b>never truncates</b>: the entire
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
     * a data region, creating convolution-safe buffers.</p>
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
     * @param padTop number of padding rows to add above the original matrix; must be {@code >= 0}
     * @param padBottom number of padding rows to add below the original matrix; must be {@code >= 0}
     * @param padLeft number of padding columns to add to the left of the original matrix; must be {@code >= 0}
     * @param padRight number of padding columns to add to the right of the original matrix; must be {@code >= 0}
     * @param defaultValue the value to fill all new padding cells with
     * @return a new ShortMatrix with dimensions {@code (padTop + rowCount + padBottom) × (padLeft + columnCount + padRight)}
     * @throws IllegalArgumentException if any padding parameter is negative or either resulting dimension overflows {@code int}
     * @see #pad(int, int, int, int)
     * @see #resize(int, int, short)
     */
    public ShortMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight, final short defaultValue)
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
        final boolean fillDefaultValue = defaultValue != SHORT_0 && newColumnCount > 0;

        if (newRowCount == 0 || newColumnCount == 0 || ((rowCount == 0 || columnCount == 0) && !fillDefaultValue)) {
            return wrapResult(new short[newRowCount][newColumnCount], newColumnCount);
        }

        if (rowCount == 0 || columnCount == 0) {
            // Every cell in the padded matrix is defaultValue: fill one template row and clone the rest.
            final short[][] b = new short[newRowCount][];
            final short[] template = new short[newColumnCount];
            java.util.Arrays.fill(template, defaultValue);
            b[0] = template;

            for (int i = 1; i < newRowCount; i++) {
                b[i] = template.clone();
            }

            return wrapResult(b, newColumnCount);
        }

        if (!fillDefaultValue) {
            if (padLeft == 0 && padRight == 0) {
                final short[][] b = new short[newRowCount][];

                for (int i = 0; i < padTop; i++) {
                    b[i] = new short[newColumnCount];
                }

                for (int i = 0; i < rowCount; i++) {
                    b[padTop + i] = a[i].clone();
                }

                for (int i = padTop + rowCount; i < newRowCount; i++) {
                    b[i] = new short[newColumnCount];
                }

                return wrapResult(b, newColumnCount);
            }

            final short[][] b = new short[newRowCount][newColumnCount];

            for (int i = 0; i < rowCount; i++) {
                System.arraycopy(a[i], 0, b[padTop + i], padLeft, columnCount);
            }

            return wrapResult(b, newColumnCount);
        }

        final short[][] b = new short[newRowCount][];
        short[] filledRowTemplate = null;

        if (padTop + padBottom > 0) {
            filledRowTemplate = new short[newColumnCount];
            java.util.Arrays.fill(filledRowTemplate, defaultValue);
        }

        boolean templateUsed = false;

        if (padTop > 0) {
            b[0] = filledRowTemplate;
            templateUsed = true;

            for (int i = 1; i < padTop; i++) {
                b[i] = filledRowTemplate.clone();
            }
        }

        final int rightStart = padLeft + columnCount;

        if (padLeft == 0 && padRight == 0) {
            for (int i = 0; i < rowCount; i++) {
                b[padTop + i] = a[i].clone();
            }
        } else {
            for (int i = 0; i < rowCount; i++) {
                final short[] destRow = new short[newColumnCount];
                System.arraycopy(a[i], 0, destRow, padLeft, columnCount);

                if (padLeft > 0) {
                    java.util.Arrays.fill(destRow, 0, padLeft, defaultValue);
                }

                if (padRight > 0) {
                    java.util.Arrays.fill(destRow, rightStart, newColumnCount, defaultValue);
                }

                b[padTop + i] = destRow;
            }
        }

        if (padBottom > 0) {
            int i = padTop + rowCount;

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
     * Reverses the order of rows in-place (vertical flip).
     * This modifies the current matrix; the order of rows is reversed top-to-bottom
     * while the order of elements within each row remains unchanged.
     *
     * <p>This is an in-place operation that modifies the current matrix.
     * For a non-destructive version that returns a new matrix, use {@link #flipVertically()}.</p>
     *
     * <p>This operation swaps backing row array references rather than copying elements. Any live row
     * reference previously obtained via {@link #rowView(int)} or {@link #unsafeBackingArray()} therefore
     * moves with its row to the reflected row index.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix matrix = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}, {5, 6}});
     * matrix.flipVerticallyInPlace();
     * matrix.rowCopy(0);                      // returns [5, 6]
     * matrix.rowCopy(2);                      // returns [1, 2]
     *
     * ShortMatrix single = ShortMatrix.wrap(new short[][] {{1, 2}});
     * single.flipVerticallyInPlace();
     * single.rowCopy(0);                           // returns [1, 2] (single row unchanged)
     * ShortMatrix.empty().flipVerticallyInPlace(); // no-op on empty matrix
     * }</pre>
     *
     * @see #flipVertically()
     * @see #flipHorizontallyInPlace()
     */
    @Override
    public void flipVerticallyInPlace() {
        for (int l = 0, h = rowCount - 1; l < h; l++, h--) {
            final short[] tmp = a[l];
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
     * @return a new ShortMatrix with each row reversed
     * @see #flipHorizontallyInPlace()
     * @see #flipVertically()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public ShortMatrix flipHorizontally() {
        if (columnCount < 2) {
            return copy();
        }

        final short[][] c = new short[rowCount][columnCount];
        final int lastCol = columnCount - 1;

        for (int i = 0; i < rowCount; i++) {
            final short[] srcRow = a[i];
            final short[] dstRow = c[i];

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
     * @return a new ShortMatrix with rows reversed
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
     * Returns a new matrix that is this matrix rotated 90 degrees clockwise.
     * The resulting matrix has dimensions swapped (rows become columns), with the first
     * row of the result being the first column of the original read from bottom to top.
     * The original matrix is not modified.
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
     * @return a new matrix rotated 90 degrees clockwise with shape {@code columnCount x rowCount}
     *         (so an {@code N x 0} matrix rotates to {@code 0 x N}, and a {@code 0 x N} matrix rotates
     *         to {@code N x 0}), or the shared {@link #empty()} instance if this matrix is {@code 0 x 0}
     * @see #rotate180()
     * @see #rotate270()
     * @see #transpose()
     */
    @Override
    public ShortMatrix rotate90() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_SHORT_MATRIX;
        }

        final short[][] c = new short[columnCount][rowCount];

        if (isEmpty()) {
            return wrapResult(c, rowCount);
        }

        if (shouldTileTranspose(rowCount, columnCount)) {
            // Put whichever matrix has more rows on the outer tile loop so its row headers are swept once,
            // while keeping destination row i outer inside each tile for sequential stores into dstRow.
            if (rowCount <= columnCount) {
                for (int bi = 0; bi < columnCount;) {
                    final int iEnd = columnCount - bi > TRANSPOSE_TILE_SIZE ? bi + TRANSPOSE_TILE_SIZE : columnCount;

                    for (int bj = 0; bj < rowCount;) {
                        final int jEnd = rowCount - bj > TRANSPOSE_TILE_SIZE ? bj + TRANSPOSE_TILE_SIZE : rowCount;

                        for (int i = bi; i < iEnd; i++) {
                            final short[] dstRow = c[i];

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
                            final short[] dstRow = c[i];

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
            for (int j = 0; j < rowCount; j++) {
                final short[] srcRow = a[rowCount - j - 1];

                for (int i = 0; i < columnCount; i++) {
                    c[i][j] = srcRow[i];
                }
            }
        } else {
            for (int i = 0; i < columnCount; i++) {
                final short[] dstRow = c[i];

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
     * The original matrix is not modified.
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
     * @return a new matrix that is this matrix rotated 180 degrees
     * @see #rotate90()
     * @see #rotate270()
     */
    @Override
    public ShortMatrix rotate180() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_SHORT_MATRIX;
        }

        if (columnCount < 2) {
            return flipVertically();
        }

        final short[][] c = new short[rowCount][columnCount];
        final int lastCol = columnCount - 1;

        for (int i = 0; i < rowCount; i++) {
            final short[] srcRow = a[rowCount - i - 1];
            final short[] dstRow = c[i];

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
     * @return a new matrix rotated 270 degrees clockwise with shape {@code columnCount x rowCount}
     *         (so an {@code N x 0} matrix rotates to {@code 0 x N}, and a {@code 0 x N} matrix rotates
     *         to {@code N x 0}), or the shared {@link #empty()} instance if this matrix is {@code 0 x 0}
     * @see #rotate90()
     * @see #rotate180()
     * @see #transpose()
     */
    @Override
    public ShortMatrix rotate270() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_SHORT_MATRIX;
        }

        final short[][] c = new short[columnCount][rowCount];

        if (isEmpty()) {
            return wrapResult(c, rowCount);
        }

        if (shouldTileTranspose(rowCount, columnCount)) {
            // Put whichever matrix has more rows on the outer tile loop so its row headers are swept once,
            // while keeping destination row i outer inside each tile for sequential stores into dstRow.
            if (rowCount <= columnCount) {
                for (int bi = 0; bi < columnCount;) {
                    final int iEnd = columnCount - bi > TRANSPOSE_TILE_SIZE ? bi + TRANSPOSE_TILE_SIZE : columnCount;

                    for (int bj = 0; bj < rowCount;) {
                        final int jEnd = rowCount - bj > TRANSPOSE_TILE_SIZE ? bj + TRANSPOSE_TILE_SIZE : rowCount;

                        for (int i = bi; i < iEnd; i++) {
                            final short[] dstRow = c[i];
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
                            final short[] dstRow = c[i];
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
            for (int j = 0; j < rowCount; j++) {
                final short[] srcRow = a[j];

                for (int i = 0; i < columnCount; i++) {
                    c[i][j] = srcRow[columnCount - i - 1];
                }
            }
        } else {
            for (int i = 0; i < columnCount; i++) {
                final short[] dstRow = c[i];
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
     * The original matrix is not modified.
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
     * @return a new {@code ShortMatrix} of shape {@code columnCount x rowCount} (so an {@code N x 0}
     *         matrix transposes to {@code 0 x N}, and a {@code 0 x N} matrix transposes to {@code N x 0}),
     *         or the shared {@link #empty()} instance if this matrix is {@code 0 x 0}
     */
    @Override
    public ShortMatrix transpose() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_SHORT_MATRIX;
        }

        final short[][] c = new short[columnCount][rowCount];

        if (isEmpty()) {
            return wrapResult(c, rowCount);
        }

        if (shouldTileTranspose(rowCount, columnCount)) {
            // Put whichever matrix has more rows on the outer tile loop so its row headers are swept once,
            // while keeping destination row i outer inside each tile for sequential stores into dstRow.
            if (rowCount <= columnCount) {
                for (int bi = 0; bi < columnCount;) {
                    final int iEnd = columnCount - bi > TRANSPOSE_TILE_SIZE ? bi + TRANSPOSE_TILE_SIZE : columnCount;

                    for (int bj = 0; bj < rowCount;) {
                        final int jEnd = rowCount - bj > TRANSPOSE_TILE_SIZE ? bj + TRANSPOSE_TILE_SIZE : rowCount;

                        for (int i = bi; i < iEnd; i++) {
                            final short[] dstRow = c[i];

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
                            final short[] dstRow = c[i];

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
            for (int j = 0; j < rowCount; j++) {
                final short[] srcRow = a[j];

                for (int i = 0; i < columnCount; i++) {
                    c[i][j] = srcRow[i];
                }
            }
        } else {
            for (int i = 0; i < columnCount; i++) {
                final short[] dstRow = c[i];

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
     * Any extra trailing cells in the new shape are filled with {@code 0}.
     * The original matrix is not modified.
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
     * @param newRowCount the number of rows in the reshaped matrix; must be {@code >= 0}
     * @param newColumnCount the number of columns in the reshaped matrix; must be {@code >= 0}
     * @return a new {@code ShortMatrix} with the specified dimensions
     * @throws IllegalArgumentException if either dimension is negative or the new shape is too small to hold every existing element
     */
    @Override
    public ShortMatrix reshapeAndPad(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        N.checkArgument(newRowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newRowCount, newRowCount);
        N.checkArgument(newColumnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newColumnCount, newColumnCount);
        N.checkArgument((long) newRowCount * newColumnCount >= elementCount, "New shape [{}x{}={}] is too small to hold all {} elements", newRowCount,
                newColumnCount, (long) newRowCount * newColumnCount, elementCount);

        if (newRowCount == rowCount && newColumnCount == columnCount) {
            return copy();
        }

        if (newRowCount == 0 && newColumnCount == 0) {
            return EMPTY_SHORT_MATRIX;
        }

        if (newRowCount == 0 || newColumnCount == 0 || isEmpty()) {
            return wrapResult(new short[newRowCount][newColumnCount], newColumnCount);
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

        final short[][] c = new short[newRowCount][newColumnCount];
        final int rowLen = (int) Math.min(newRowCount, ceilDiv(elementCount, newColumnCount));

        if (rowCount == 1) {
            final short[] srcRow0 = a[0];

            for (int i = 0; i < rowLen; i++) {
                final short[] dstRow = c[i];
                System.arraycopy(srcRow0, i * newColumnCount, dstRow, 0, (int) Math.min(newColumnCount, elementCount - (long) i * newColumnCount));
            }
        } else {
            // Both sides advance in row-major order, so the relayout is a sequence of
            // contiguous-run copies tracked by a (srcRow, srcColumn) cursor.
            int srcRow = 0;
            int srcColumn = 0;
            short[] currentSrcRow = a[0];

            for (int i = 0; i < rowLen; i++) {
                final short[] dstRow = c[i];
                final int rowLength = (int) Math.min(newColumnCount, elementCount - (long) i * newColumnCount);
                int copied = 0;

                while (copied < rowLength) {
                    final int chunk = Math.min(columnCount - srcColumn, rowLength - copied);
                    System.arraycopy(currentSrcRow, srcColumn, dstRow, copied, chunk);
                    copied += chunk;
                    srcColumn += chunk;

                    if (srcColumn == columnCount) {
                        srcColumn = 0;
                        srcRow++;

                        if (srcRow < rowCount) {
                            currentSrcRow = a[srcRow];
                        }
                    }
                }
            }
        }

        return wrapResult(c, newColumnCount);
    }

    /**
     * Repeats elements in both row and column directions.
     * Each element is repeated to form a block of size rowRepeats x columnRepeats.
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
     * @param rowRepeats number of times to repeat each element in row direction; must be {@code > 0}
     * @param columnRepeats number of times to repeat each element in column direction; must be {@code > 0}
     * @return a new {@code ShortMatrix} with dimensions {@code (rowCount * rowRepeats) × (columnCount * columnRepeats)}
     * @throws IllegalArgumentException if rowRepeats or columnRepeats is not positive,
     *         or if the resulting dimensions would overflow {@code Integer.MAX_VALUE}
     * @see #repeatMatrix(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repelem.html">MATLAB repelem function</a>
     */
    @Override
    public ShortMatrix repeatElements(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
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
            return EMPTY_SHORT_MATRIX;
        }

        if (isEmpty()) {
            return wrapResult(new short[newRowCount][newColumnCount], newColumnCount);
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

                if (columnRepeats <= 8) {
                    for (int j = 0, offset = 0; j < columnCount; j++, offset += columnRepeats) {
                        final short val = sourceRow[j];

                        for (int r = 0; r < columnRepeats; r++) {
                            firstRepeatedRow[offset + r] = val;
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
     * The matrix is repeated as a whole rowRepeats times vertically and columnRepeats times horizontally.
     *
     * <p>Zero-row or zero-column matrices retain the multiplied dimensions, even though they contain no cells.</p>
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
     * @param rowRepeats number of times to repeat the matrix vertically; must be {@code > 0}
     * @param columnRepeats number of times to repeat the matrix horizontally; must be {@code > 0}
     * @return a new {@code ShortMatrix} with dimensions {@code (rowCount * rowRepeats) × (columnCount * columnRepeats)}
     * @throws IllegalArgumentException if rowRepeats or columnRepeats is not positive,
     *         or if the resulting dimensions would overflow {@code Integer.MAX_VALUE}
     * @see #repeatElements(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repmat.html">MATLAB repmat function</a>
     */
    @Override
    public ShortMatrix repeatMatrix(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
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
            return EMPTY_SHORT_MATRIX;
        }

        if (isEmpty()) {
            return wrapResult(new short[newRowCount][newColumnCount], newColumnCount);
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
     * Returns a new {@link ShortList} containing all elements of this matrix in row-major order.
     * The returned list owns its data; modifications to it do not affect this matrix.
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
     * @return a new {@link ShortList} of all elements in row-major order
     * @throws IllegalStateException if {@code (long) rowCount * columnCount > Integer.MAX_VALUE}
     * @see #rowMajorStream()
     */
    @Override
    public ShortList flatten() throws IllegalStateException {
        // Check for overflow before allocation
        if (elementCount > Integer.MAX_VALUE) {
            throw new IllegalStateException("Matrix too large to flatten: " + rowCount + " x " + columnCount);
        }

        if (elementCount == 0) {
            return new ShortList();
        }

        if (rowCount == 1) {
            return ShortList.of(a[0].clone());
        }

        final short[] result = new short[(int) elementCount];

        for (int i = 0, offset = 0; i < rowCount; i++, offset += columnCount) {
            System.arraycopy(a[i], 0, result, offset, columnCount);
        }

        return ShortList.of(result);
    }

    /**
     * Exposes the elements of this matrix to {@code action} as a temporary one-dimensional array
     * laid out in row-major order, then propagates any modifications back into the matrix if the
     * action completes normally.
     *
     * <p>This enables operations that need to process all matrix elements together (e.g., sorting all
     * elements across the entire matrix). The shape of this matrix is preserved; only element
     * values change. If the action throws, none of its changes to the temporary array are copied
     * back.</p>
     *
     * <p>For a matrix with no rows, the action is not invoked. For a matrix with one or more
     * zero-length rows, the action is invoked once with an empty array.</p>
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
     * ShortMatrix.empty().mutateViaFlatArray(arr -> { });  // no-op on empty matrix
     * }</pre>
     *
     * @param <E> the type of exception that the operation may throw
     * @param action the operation to apply to the temporary flattened array
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws IllegalStateException if the number of matrix elements exceeds {@link Integer#MAX_VALUE}
     * @throws E if {@code action} throws while modifying the temporary flattened array
     * @see Arrays#mutateViaFlatArray(short[][], Throwables.Consumer)
     */
    @Override
    public <E extends Exception> void mutateViaFlatArray(final Throwables.Consumer<? super short[], E> action)
            throws IllegalArgumentException, IllegalStateException, E {
        N.checkArgNotNull(action, cs.action);

        if (rowCount == 0) {
            return;
        }

        if (elementCount > Integer.MAX_VALUE) {
            throw new IllegalStateException("Matrix too large to flatten: " + rowCount + " x " + columnCount);
        }

        if (columnCount == 0) {
            action.accept(new short[0]);
            return;
        }

        final short[] flat = new short[(int) elementCount];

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
     * @param other the matrix to stack below this matrix (must have the same column count)
     * @return a new ShortMatrix with dimensions (this.rowCount + other.rowCount) x this.columnCount
     * @throws IllegalArgumentException if {@code other} is {@code null}, if {@code this.columnCount != other.columnCount},
     *         or if the merged row count would exceed {@code Integer.MAX_VALUE}
     * @see #stackHorizontally(ShortMatrix)
     */
    @Override
    public ShortMatrix stackVertically(final ShortMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(columnCount == other.columnCount, MSG_VSTACK_COLUMN_MISMATCH, columnCount, other.columnCount);
        final long mergedRowCount = (long) rowCount + other.rowCount;
        N.checkArgument(mergedRowCount <= Integer.MAX_VALUE, "Merged row count overflow: {} + {} = {}", rowCount, other.rowCount, mergedRowCount);

        if (mergedRowCount == 0 && columnCount == 0) {
            return EMPTY_SHORT_MATRIX;
        }

        final short[][] c = new short[(int) mergedRowCount][];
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
     * @param other the matrix to stack to the right of this matrix (must have the same row count)
     * @return a new ShortMatrix with dimensions this.rowCount x (this.columnCount + other.columnCount)
     * @throws IllegalArgumentException if {@code other} is {@code null}, if {@code this.rowCount != other.rowCount},
     *         or if the merged column count would exceed {@code Integer.MAX_VALUE}
     * @see #stackVertically(ShortMatrix)
     */
    @Override
    public ShortMatrix stackHorizontally(final ShortMatrix other) throws IllegalArgumentException {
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
            return wrapResult(new short[0][], newColumnCount);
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
     * Performs element-wise addition with another matrix.
     * The matrices must have the same dimensions. The original matrices are not modified.
     *
     * <p><b>Overflow:</b> each pair of elements is added using Java numeric promotion to {@code int}
     * and the sum is stored as a {@code short}, so values outside the short range
     * {@code [-32768, 32767]} wrap modulo 65536. Use {@link #addWidened(ShortMatrix)} for an exact
     * {@code int} result, or {@link #addExact(ShortMatrix)} to throw on overflow rather than silently
     * wrapping.</p>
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
     * @param other the matrix to add to this matrix; must not be {@code null} and must have the same shape
     * @return a new {@code ShortMatrix} containing the element-wise sum
     * @throws IllegalArgumentException if {@code other} is {@code null}, or if the matrices have different shapes
     * @see #subtract(ShortMatrix)
     * @see #zipWith(ShortMatrix, Throwables.ShortBinaryOperator)
     * @see #addWidened(ShortMatrix)
     * @see #addExact(ShortMatrix)
     */
    public ShortMatrix add(final ShortMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot add matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_SHORT_MATRIX : wrapResult(new short[rowCount][columnCount], columnCount);
        }

        final short[][] otherArray = other.a;
        final short[][] result = new short[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Short.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final short[] row = a[i];
                    final short[] otherRow = otherArray[i];
                    final short[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = (short) (row[j] + otherRow[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final short[] row = a[i];
                final short[] otherRow = otherArray[i];
                final short[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = (short) (row[j] + otherRow[j]);
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Adds corresponding elements without narrowing the result to {@code short}.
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
     * @param other the matrix to add to this matrix; must not be {@code null} and must have the same shape
     * @return the exact element-wise sums in an {@link IntMatrix}
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #add(ShortMatrix)
     * @see #addExact(ShortMatrix)
     * @see #subtractWidened(ShortMatrix)
     */
    public IntMatrix addWidened(final ShortMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot add matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? IntMatrix.empty() : IntMatrix.wrapResult(new int[rowCount][columnCount], columnCount);
        }

        final short[][] otherArray = other.a;
        final int[][] result = new int[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final short[] row = a[i];
                    final short[] otherRow = otherArray[i];
                    final int[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = row[j] + otherRow[j];
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final short[] row = a[i];
                final short[] otherRow = otherArray[i];
                final int[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = row[j] + otherRow[j];
                }
            }
        }

        return IntMatrix.wrapResult(result, columnCount);
    }

    /**
     * Adds corresponding elements and throws if any sum is outside the {@code short} range.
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
     * @param other the matrix to add to this matrix; must not be {@code null} and must have the same shape
     * @return the exact element-wise sums
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @throws ArithmeticException if any sum cannot be represented as a {@code short}
     * @see #add(ShortMatrix)
     * @see #addWidened(ShortMatrix)
     * @see #subtractExact(ShortMatrix)
     */
    public ShortMatrix addExact(final ShortMatrix other) throws IllegalArgumentException, ArithmeticException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot add matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_SHORT_MATRIX : wrapResult(new short[rowCount][columnCount], columnCount);
        }

        final short[][] otherArray = other.a;

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            // The exact products' windowed scheduler, so that the rows allocated before an overflow is found stay within
            // its window at any processor count. With the whole result allocated up front, a 2600 x 4096 short sum
            // whose first cell overflowed ran out of a 40 MB heap in which the sequential path reported the overflow.
            final short[][] c = new short[rowCount][];

            Matrices.matrixMultiplyExactInParallel(rowCount, columnCount, Short.BYTES, chunkWidth -> null, (noScratch, fromRow, toRow, fromCol,
                    toCol) -> addOrSubtractExactBlock(a, otherArray, false, c, columnCount, fromRow, toRow, fromCol, toCol));

            return wrapResult(c, columnCount);
        }

        // Allocate each destination row lazily so an early overflow uses O(rowCount + columnCount) memory.
        final short[][] c = new short[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final short[] row = a[i];
            final short[] otherRow = otherArray[i];
            final short[] dstRow = new short[columnCount];

            for (int j = 0; j < columnCount; j++) {
                dstRow[j] = toShortExact(row[j] + otherRow[j]);
            }

            c[i] = dstRow;
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Performs element-wise subtraction ({@code this - other}).
     * The matrices must have the same dimensions. The original matrices are not modified.
     *
     * <p><b>Overflow:</b> each pair of elements is subtracted using Java numeric promotion to {@code int}
     * and the difference is stored as a {@code short}, so values outside the short range
     * {@code [-32768, 32767]} wrap modulo 65536. Use {@link #subtractWidened(ShortMatrix)} for an exact
     * {@code int} result, or {@link #subtractExact(ShortMatrix)} to throw on overflow rather than
     * silently wrapping.</p>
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
     * @param other the matrix to subtract from this matrix; must not be {@code null} and must have the same shape
     * @return a new {@code ShortMatrix} containing the element-wise difference {@code this - other}
     * @throws IllegalArgumentException if {@code other} is {@code null}, or if the matrices have different shapes
     * @see #add(ShortMatrix)
     * @see #zipWith(ShortMatrix, Throwables.ShortBinaryOperator)
     * @see #subtractWidened(ShortMatrix)
     * @see #subtractExact(ShortMatrix)
     */
    public ShortMatrix subtract(final ShortMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot subtract matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (other == this || isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_SHORT_MATRIX : wrapResult(new short[rowCount][columnCount], columnCount);
        }

        final short[][] otherArray = other.a;
        final short[][] result = new short[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Short.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final short[] row = a[i];
                    final short[] otherRow = otherArray[i];
                    final short[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = (short) (row[j] - otherRow[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final short[] row = a[i];
                final short[] otherRow = otherArray[i];
                final short[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = (short) (row[j] - otherRow[j]);
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Subtracts corresponding elements without narrowing the result to {@code short}.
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
     * @param other the matrix to subtract from this matrix; must not be {@code null} and must have the same shape
     * @return the exact element-wise differences in an {@link IntMatrix}
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #subtract(ShortMatrix)
     * @see #subtractExact(ShortMatrix)
     * @see #addWidened(ShortMatrix)
     */
    public IntMatrix subtractWidened(final ShortMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot subtract matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (other == this || isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? IntMatrix.empty() : IntMatrix.wrapResult(new int[rowCount][columnCount], columnCount);
        }

        final short[][] otherArray = other.a;
        final int[][] result = new int[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final short[] row = a[i];
                    final short[] otherRow = otherArray[i];
                    final int[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = row[j] - otherRow[j];
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final short[] row = a[i];
                final short[] otherRow = otherArray[i];
                final int[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = row[j] - otherRow[j];
                }
            }
        }

        return IntMatrix.wrapResult(result, columnCount);
    }

    /**
     * Subtracts corresponding elements and throws if any difference is outside the {@code short} range.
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
     * @param other the matrix to subtract from this matrix; must not be {@code null} and must have the same shape
     * @return the exact element-wise differences
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @throws ArithmeticException if any difference cannot be represented as a {@code short}
     * @see #subtract(ShortMatrix)
     * @see #subtractWidened(ShortMatrix)
     * @see #addExact(ShortMatrix)
     */
    public ShortMatrix subtractExact(final ShortMatrix other) throws IllegalArgumentException, ArithmeticException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot subtract matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (other == this || isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_SHORT_MATRIX : wrapResult(new short[rowCount][columnCount], columnCount);
        }

        final short[][] otherArray = other.a;

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            // As in addExact: the exact products' windowed scheduler keeps the rows allocated before an overflow is found
            // within its window at any processor count.
            final short[][] c = new short[rowCount][];

            Matrices.matrixMultiplyExactInParallel(rowCount, columnCount, Short.BYTES, chunkWidth -> null, (noScratch, fromRow, toRow, fromCol,
                    toCol) -> addOrSubtractExactBlock(a, otherArray, true, c, columnCount, fromRow, toRow, fromCol, toCol));

            return wrapResult(c, columnCount);
        }

        // Allocate each destination row lazily so an early overflow uses O(rowCount + columnCount) memory.
        final short[][] c = new short[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final short[] row = a[i];
            final short[] otherRow = otherArray[i];
            final short[] dstRow = new short[columnCount];

            for (int j = 0; j < columnCount; j++) {
                dstRow[j] = toShortExact(row[j] - otherRow[j]);
            }

            c[i] = dstRow;
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Performs matrix multiplication (Cayley product) with another matrix.
     * The number of columns in this matrix must equal the number of rows in {@code other}.
     * Result has shape {@code this.rowCount x other.columnCount}. The original matrices are not modified.
     *
     * <p><b>Note:</b> This is the linear-algebra matrix product, not element-wise multiplication.
     * For element-wise multiplication use {@link #zipWith(ShortMatrix, Throwables.ShortBinaryOperator)}.</p>
     *
     * <p><b>Overflow:</b> each partial product is computed with Java numeric promotion to {@code int}
     * and accumulated into a {@code short} cell, so intermediate sums wrap modulo 65536 and the final
     * result is always in the short range {@code [-32768, 32767]}. Use
     * {@link #matrixMultiplyWidened(ShortMatrix)} for an exact {@code long} result, or
     * {@link #matrixMultiplyExact(ShortMatrix)} to throw when any final dot product falls outside the
     * {@code short} range.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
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
     * @param other the matrix to multiply with; must not be {@code null}
     * @return a new {@code ShortMatrix} of shape {@code this.rowCount x other.columnCount} containing the matrix product
     *         (preserving degenerate {@code 0 x N} and {@code N x 0} shapes, and producing a zero-filled matrix when
     *         {@code this.columnCount == 0}), or the shared {@link #empty()} instance if the result is {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null} or {@code this.columnCount != other.rowCount}
     * @see #matrixMultiplyWidened(ShortMatrix)
     * @see #matrixMultiplyExact(ShortMatrix)
     */
    public ShortMatrix matrixMultiply(final ShortMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(columnCount == other.rowCount,
                "Matrix dimensions incompatible for multiplication: this is {}x{}, other is {}x{} (this.columnCount must equal other.rowCount)", rowCount,
                columnCount, other.rowCount, other.columnCount);

        final int newColumnCount = other.columnCount;

        if (rowCount == 0 && newColumnCount == 0) {
            return EMPTY_SHORT_MATRIX;
        }

        final short[][] result = new short[rowCount][newColumnCount];

        if (rowCount == 0 || columnCount == 0 || newColumnCount == 0) {
            return wrapResult(result, newColumnCount);
        }

        final short[][] otherArray = other.a;

        if (Matrices.shouldRunMatrixMultiplyInParallel(this, newColumnCount)) {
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
        final int colSpan = toColumnIndex - fromColumnIndex;

        if (commonCount > 1 && colSpan > MATRIX_MULTIPLY_SHORT_TILE_J) {
            // Strip-mine j outside k so the active short[] resultRow slice stays L1-resident (~16 KB) across all k,
            // while preserving ascending k accumulation order for every result cell.
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final short[] row = leftRows[i];
                final short[] resultRow = resultRows[i];

                for (int j0 = fromColumnIndex; j0 < toColumnIndex;) {
                    final int jMax = toColumnIndex - j0 > MATRIX_MULTIPLY_SHORT_TILE_J ? j0 + MATRIX_MULTIPLY_SHORT_TILE_J : toColumnIndex;

                    for (int k = 0; k < commonCount; k++) {
                        final int aik = row[k];

                        if (aik == 0) {
                            continue;
                        }

                        final short[] otherRow = rightRows[k];

                        for (int j = j0; j < jMax; j++) {
                            resultRow[j] += aik * otherRow[j];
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
                        resultRow[j] += aik * otherRow[j];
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
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ShortMatrix a = ShortMatrix.wrap(new short[][] {{30_000}});
     * ShortMatrix b = ShortMatrix.wrap(new short[][] {{2}});
     * a.matrixMultiplyWidened(b).get(0, 0);   // returns 60000L (no short overflow)
     * }</pre>
     *
     * @param other the right-hand matrix; must not be {@code null} and must have {@code other.rowCount() == this.columnCount()}
     * @return the matrix product in a {@link LongMatrix} of shape {@code this.rowCount x other.columnCount}
     *         (preserving degenerate {@code 0 x N} and {@code N x 0} shapes, and producing a zero-filled matrix when
     *         {@code this.columnCount == 0}), or {@link LongMatrix#empty()} if the result is {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null} or the inner dimensions differ
     * @see #matrixMultiply(ShortMatrix)
     * @see #matrixMultiplyExact(ShortMatrix)
     */
    public LongMatrix matrixMultiplyWidened(final ShortMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(columnCount == other.rowCount,
                "Matrix dimensions incompatible for multiplication: this is {}x{}, other is {}x{} (this.columnCount must equal other.rowCount)", rowCount,
                columnCount, other.rowCount, other.columnCount);

        final int newColumnCount = other.columnCount;

        if (rowCount == 0 && newColumnCount == 0) {
            return LongMatrix.empty();
        }

        final long[][] result = new long[rowCount][newColumnCount];

        if (rowCount == 0 || columnCount == 0 || newColumnCount == 0) {
            return LongMatrix.wrapResult(result, newColumnCount);
        }

        final short[][] otherArray = other.a;

        // The largest possible short dot product still fits in long for any Java-array length.
        if (Matrices.shouldRunMatrixMultiplyInParallel(this, newColumnCount)) {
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
     * Multiplies a block of result cells for {@link #matrixMultiplyWidened(ShortMatrix)} with the i-k-j loop order.
     *
     * <p>{@code left} is a {@code long}, so each product is a 64-bit multiply added straight into the {@code long}
     * result row. {@code int} products widened into {@code long} measured about 3.5x slower (C2 did not vectorize
     * the mixed-width loop), and strip-mining {@code j} did not pay for its extra loop overhead.</p>
     *
     * @param leftRows left operand rows
     * @param rightRows right operand rows
     * @param resultRows widened result rows to accumulate into
     * @param fromRowIndex first result row, inclusive
     * @param toRowIndex last result row, exclusive
     * @param fromColumnIndex first result column, inclusive
     * @param toColumnIndex last result column, exclusive
     * @param commonCount shared inner dimension
     */
    private static void multiplyWidenedBlock(final short[][] leftRows, final short[][] rightRows, final long[][] resultRows, final int fromRowIndex,
            final int toRowIndex, final int fromColumnIndex, final int toColumnIndex, final int commonCount) {
        for (int i = fromRowIndex; i < toRowIndex; i++) {
            final short[] leftRow = leftRows[i];
            final long[] resultRow = resultRows[i];

            for (int k = 0; k < commonCount; k++) {
                final long left = leftRow[k];

                if (left == 0) {
                    continue;
                }

                final short[] otherRow = rightRows[k];

                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    resultRow[j] += left * otherRow[j];
                }
            }
        }
    }

    /**
     * Multiplies this matrix by {@code other} and throws if any final dot product is outside the
     * {@code short} range. Intermediate dot products are accumulated in {@code long}, so values that
     * temporarily exceed the short range but later cancel are accepted.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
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
     * @param other the right-hand matrix; must not be {@code null} and must have {@code other.rowCount() == this.columnCount()}
     * @return the exact matrix product as a {@code ShortMatrix} of shape {@code this.rowCount x other.columnCount}
     *         (preserving degenerate {@code 0 x N} and {@code N x 0} shapes, and producing a zero-filled matrix when
     *         {@code this.columnCount == 0}), or the shared {@link #empty()} instance if the result is {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null} or the inner dimensions differ
     * @throws ArithmeticException if any result cell cannot be represented as a {@code short}
     * @see #matrixMultiply(ShortMatrix)
     * @see #matrixMultiplyWidened(ShortMatrix)
     */
    public ShortMatrix matrixMultiplyExact(final ShortMatrix other) throws IllegalArgumentException, ArithmeticException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(columnCount == other.rowCount,
                "Matrix dimensions incompatible for multiplication: this is {}x{}, other is {}x{} (this.columnCount must equal other.rowCount)", rowCount,
                columnCount, other.rowCount, other.columnCount);

        final int newColumnCount = other.columnCount;

        if (rowCount == 0 && newColumnCount == 0) {
            return EMPTY_SHORT_MATRIX;
        }

        if (rowCount == 0 || newColumnCount == 0 || columnCount == 0) {
            return wrapResult(new short[rowCount][newColumnCount], newColumnCount);
        }

        final short[][] otherArray = other.a;

        // An outer product (inner dimension 1) does work only for its non-zero left values: a row of zero left values just
        // gets a new zero row, which the sequential loop made twice as fast as the parallel scheduler (a 128 x 1 by
        // 1 x 65536 short product of zero left values took 0.7-0.8 ms sequentially and 1.4-1.7 ms on four processors),
        // so AUTO sizes an outer product by those values.
        final boolean inParallel = columnCount == 1 ? Matrices.shouldRunOuterProductInParallel(this, newColumnCount, i -> a[i][0] != 0)
                : Matrices.shouldRunMatrixMultiplyInParallel(this, newColumnCount);

        if (inParallel) {
            // As in the sequential path below, a cell is stored only once it is known to fit, and workers stop after the
            // first overflow. Matrices.matrixMultiplyExactInParallel bounds the rows in progress by a number of cells, and
            // each worker reuses one chunk of scratch, so neither depends on the processor count.
            final short[][] result = new short[rowCount][];
            final int innerCount = columnCount;
            final java.util.concurrent.atomic.AtomicBoolean failed = new java.util.concurrent.atomic.AtomicBoolean();

            Matrices.matrixMultiplyExactInParallel(rowCount, newColumnCount, Short.BYTES, long[]::new, (sums, fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow && !failed.get(); i++) {
                    multiplyExactRowBand(a[i], otherArray, sums, innerCount, result, i, newColumnCount, fromCol, toCol, failed);
                }
            });

            return wrapResult(result, newColumnCount);
        }

        final short[][] c = new short[rowCount][];

        if (columnCount == 1) {
            // Outer product: compute exact 32-bit products directly without allocating a temporary long[] accumulator.
            final short[] rightRow = otherArray[0];

            for (int i = 0; i < rowCount; i++) {
                final short[] dstRow = new short[newColumnCount];
                final int left = a[i][0];

                if (left != 0) {
                    for (int j = 0; j < newColumnCount; j++) {
                        dstRow[j] = toShortExact(left * rightRow[j]);
                    }
                }

                c[i] = dstRow;
            }

            return wrapResult(c, newColumnCount);
        }

        // A row of long sums is reused for every row. One wider than Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH is
        // accumulated a chunk at a time, as each parallel worker does: a row of sums as wide as the result (8 bytes a
        // column) ran a [[1, 1]] by 2 x 4000000 product out of a 48 MB heap that held the result.
        // Narrower rows keep the whole-row loop, which ran narrow rows about 1.5x faster than the chunked kernel.
        // A long left operand, not column tiles of int products: those were not vectorized and measured 3.5-4x slower.
        if (newColumnCount > Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH) {
            final long[] sums = new long[Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH];
            final java.util.concurrent.atomic.AtomicBoolean failed = new java.util.concurrent.atomic.AtomicBoolean();

            for (int i = 0; i < rowCount; i++) {
                multiplyExactRowBand(a[i], otherArray, sums, columnCount, c, i, newColumnCount, 0, newColumnCount, failed);
            }
        } else {
            final long[] sums = new long[newColumnCount];

            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    java.util.Arrays.fill(sums, 0L);
                }

                accumulateExactRow(a[i], otherArray, sums, columnCount);

                final short[] dstRow = new short[newColumnCount];

                for (int j = 0; j < newColumnCount; j++) {
                    // Check only complete dot products: out-of-range partial sums may still cancel.
                    dstRow[j] = toShortExact(sums[j]);
                }

                c[i] = dstRow;
            }
        }

        return wrapResult(c, newColumnCount);
    }

    /**
     * Adds the products of {@code leftRow} and the right-hand rows to {@code sums}, the dot products of one row of a
     * {@link #matrixMultiplyExact(ShortMatrix)} result, in ascending {@code k} order. Unchecked {@code long} arithmetic is
     * safe: each product is at most 2^30 in magnitude and there are fewer than 2^31 terms, so a partial sum never exceeds
     * 2^61.
     *
     * <p>The loop is a method of its own, as in {@code ByteMatrix}: written inline in {@code matrixMultiplyExact}, the same
     * loop was compiled 2-8x slower in some runs (a sequential 600 x 600 x 600 product took 49-222 ms instead of 24-48 ms
     * once the method also held a parallel branch).</p>
     *
     * @param leftRow the left-hand row
     * @param rightRows the right-hand rows
     * @param sums the running dot products of the result row, one per result column
     * @param innerCount the shared inner dimension
     */
    private static void accumulateExactRow(final short[] leftRow, final short[][] rightRows, final long[] sums, final int innerCount) {
        final int width = sums.length;

        for (int k = 0; k < innerCount; k++) {
            final long left = leftRow[k];

            if (left == 0) {
                continue;
            }

            final short[] rightRow = rightRows[k];

            for (int j = 0; j < width; j++) {
                sums[j] += left * rightRow[j];
            }
        }
    }

    /**
     * Computes columns {@code [fromColumnIndex, toColumnIndex)} of row {@code rowIndex} of a parallel
     * {@link #matrixMultiplyExact(ShortMatrix)} a chunk of {@code sums} at a time, storing each chunk once its cells are
     * known to fit. It lives in a method of its own, as in {@code CharMatrix} and {@code IntMatrix}: written inside the
     * kernel's loop over rows, the same work in {@code IntMatrix} was compiled about 2x slower.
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
     * @throws ArithmeticException if a cell does not fit in a {@code short}
     */
    private static void multiplyExactRowBand(final short[] leftRow, final short[][] rightRows, final long[] sums, final int innerCount, final short[][] result,
            final int rowIndex, final int resultColumnCount, final int fromColumnIndex, final int toColumnIndex,
            final java.util.concurrent.atomic.AtomicBoolean failed) throws ArithmeticException {
        short[] dstRow = null;

        int firstNonZero = 0;

        while (firstNonZero < innerCount && leftRow[firstNonZero] == 0) {
            firstNonZero++;
        }

        if (firstNonZero == innerCount) {
            // A row of zero left values has a zero result row, as a new row already is (unless a worker has failed, when it
            // gets none): clearing, checking and writing it chunk by chunk made a parallel product with many such rows
            // slower than the sequential one.
            resultRow(result, rowIndex, resultColumnCount, fromColumnIndex == 0 && toColumnIndex == resultColumnCount, failed);
            return;
        }

        // Stop between chunks once another worker has failed, before computing or allocating more of this band.
        for (int from = fromColumnIndex, width; from < toColumnIndex && !failed.get(); from += width) {
            width = Math.min(sums.length, toColumnIndex - from);
            java.util.Arrays.fill(sums, 0, width, 0L);

            // The left values before firstNonZero are zero and add nothing.
            for (int k = firstNonZero; k < innerCount; k++) {
                final long left = leftRow[k];

                if (left == 0) {
                    continue;
                }

                final short[] rightRow = rightRows[k];

                // Unchecked is safe for the same reason as in the sequential path: no partial sum can overflow long.
                for (int b = 0; b < width; b++) {
                    sums[b] += left * rightRow[from + b];
                }
            }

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
                dstRow = resultRow(result, rowIndex, resultColumnCount, fromColumnIndex == 0 && toColumnIndex == resultColumnCount, failed);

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
     * Computes rows {@code [fromRowIndex, toRowIndex)} of a parallel {@link #addExact(ShortMatrix)} or
     * {@link #subtractExact(ShortMatrix)} in columns {@code [fromColumnIndex, toColumnIndex)}, allocating each result row as
     * the first block of it starts. It lives in a method of its own, as the exact products' row kernels do (written
     * inside the scheduler's lambda, their loops were compiled about 2x slower).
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
     * @throws ArithmeticException if a sum or difference does not fit in a {@code short}
     */
    private static void addOrSubtractExactBlock(final short[][] left, final short[][] right, final boolean subtract, final short[][] result,
            final int columnCount, final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex)
            throws ArithmeticException {
        final boolean wholeRows = fromColumnIndex == 0 && toColumnIndex == columnCount;

        for (int i = fromRowIndex; i < toRowIndex; i++) {
            final short[] row = left[i];
            final short[] otherRow = right[i];
            final short[] dstRow = resultRow(result, i, columnCount, wholeRows, null);

            if (subtract) {
                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    dstRow[j] = toShortExact(row[j] - otherRow[j]);
                }
            } else {
                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    dstRow[j] = toShortExact(row[j] + otherRow[j]);
                }
            }
        }
    }

    /**
     * Returns row {@code i} of the result of a parallel exact product, sum or difference, allocating it on first use, or
     * {@code null} once {@code failed} is set, so that a band that has seen a failure allocates no row. A task covering
     * the whole row is its only writer and allocates it without a lock; the bands of a shared row allocate it under one,
     * and check {@code failed} again under it, since a band may have waited for the lock while another worker failed. A
     * band that already has its row checks the flag only before each chunk, so after a failure it may still write the
     * chunk it was computing; its result is discarded with the rest.
     *
     * @param result the result rows, {@code null} until allocated
     * @param i the row index
     * @param resultColumnCount the number of result columns
     * @param wholeRow whether the calling task covers the whole row
     * @param failed set once a worker has failed, or {@code null} for a task that never stops early
     * @return row {@code i}, or {@code null} if {@code failed} is set
     */
    private static short[] resultRow(final short[][] result, final int i, final int resultColumnCount, final boolean wholeRow,
            final java.util.concurrent.atomic.AtomicBoolean failed) {
        if (failed != null && failed.get()) {
            return null;
        }

        if (wholeRow) {
            final short[] row = new short[resultColumnCount];
            result[i] = row;
            return row;
        }

        // Most calls find the row allocated, so they skip the lock: a row read without it is the published one or null,
        // and its zeroed elements are visible either way (default values are visible to every thread).
        final short[] allocated = result[i];

        if (allocated != null) {
            return allocated;
        }

        synchronized (result) {
            if (failed != null && failed.get()) {
                return null;
            }

            short[] row = result[i];

            if (row == null) {
                row = new short[resultColumnCount];
                result[i] = row;
            }

            return row;
        }
    }

    /**
     * Converts this primitive short matrix to a boxed {@link Matrix Matrix&lt;Short&gt;}.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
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
     * @return a new {@link Matrix Matrix&lt;Short&gt;} containing the same values as boxed {@code Short} instances
     *         with the same shape (preserving degenerate {@code 0 x N} and {@code N x 0} shapes)
     * @see #unbox(Matrix)
     */
    public Matrix<Short> boxed() {
        final Short[][] c = new Short[rowCount][columnCount];

        if (!isEmpty()) {
            if (Matrices.shouldRunInParallel(this, elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
                Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int i = fromRow; i < toRow; i++) {
                        final short[] aa = a[i];
                        final Short[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = aa[j]; // NOSONAR
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final short[] aa = a[i];
                    final Short[] cc = c[i];

                    for (int j = 0; j < columnCount; j++) {
                        cc[j] = aa[j]; // NOSONAR
                    }
                }
            }
        }

        return Matrix.newResult(c, Short.class, columnCount);
    }

    /**
     * Converts this short matrix to an int matrix.
     * Each short value is promoted to a 32-bit integer with sign extension.
     * This is a lossless conversion that preserves all values and their signs.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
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
     * @return a new {@code IntMatrix} with values converted from short to int and the same shape
     *         (preserving degenerate {@code 0 x N} and {@code N x 0} shapes), or {@link IntMatrix#empty()}
     *         if this matrix is {@code 0 x 0}
     * @see IntMatrix#from(short[][])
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
                        final short[] aa = a[i];
                        final int[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = aa[j]; // NOSONAR
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final short[] aa = a[i];
                    final int[] cc = c[i];

                    for (int j = 0; j < columnCount; j++) {
                        cc[j] = aa[j]; // NOSONAR
                    }
                }
            }
        }

        return IntMatrix.wrapResult(c, columnCount);
    }

    /**
     * Converts this short matrix to a long matrix.
     * Each short value is promoted to a 64-bit long integer with sign extension.
     * This is a lossless conversion that preserves all values and their signs.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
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
     * @return a new {@code LongMatrix} with values converted from short to long and the same shape
     *         (preserving degenerate {@code 0 x N} and {@code N x 0} shapes), or {@link LongMatrix#empty()}
     *         if this matrix is {@code 0 x 0}
     * @see LongMatrix#from(short[][])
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
                        final short[] aa = a[i];
                        final long[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = aa[j]; // NOSONAR
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final short[] aa = a[i];
                    final long[] cc = c[i];

                    for (int j = 0; j < columnCount; j++) {
                        cc[j] = aa[j]; // NOSONAR
                    }
                }
            }
        }

        return LongMatrix.wrapResult(c, columnCount);
    }

    /**
     * Converts this short matrix to a float matrix.
     * Each short value is converted to a 32-bit floating-point number.
     * This is a lossless conversion since all short values can be exactly represented as floats.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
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
     * @return a new {@code FloatMatrix} with values converted from short to float and the same shape
     *         (preserving degenerate {@code 0 x N} and {@code N x 0} shapes), or {@link FloatMatrix#empty()}
     *         if this matrix is {@code 0 x 0}
     * @see FloatMatrix#from(short[][])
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
                        final short[] aa = a[i];
                        final float[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = aa[j]; // NOSONAR
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final short[] aa = a[i];
                    final float[] cc = c[i];

                    for (int j = 0; j < columnCount; j++) {
                        cc[j] = aa[j]; // NOSONAR
                    }
                }
            }
        }

        return FloatMatrix.wrapResult(c, columnCount);
    }

    /**
     * Converts this short matrix to a double matrix.
     * Each short value is converted to a 64-bit double-precision floating-point number.
     * This is a lossless conversion since all short values can be exactly represented as doubles.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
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
     * @return a new {@code DoubleMatrix} with values converted from short to double and the same shape
     *         (preserving degenerate {@code 0 x N} and {@code N x 0} shapes), or {@link DoubleMatrix#empty()}
     *         if this matrix is {@code 0 x 0}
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
                        final short[] aa = a[i];
                        final double[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = aa[j]; // NOSONAR
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final short[] aa = a[i];
                    final double[] cc = c[i];

                    for (int j = 0; j < columnCount; j++) {
                        cc[j] = aa[j]; // NOSONAR
                    }
                }
            }
        }

        return DoubleMatrix.wrapResult(c, columnCount);
    }

    /**
     * Performs element-wise operation on two matrices using a binary operator.
     * The matrices must have the same dimensions. Corresponding elements from both matrices
     * are combined using the provided function to produce the result matrix.
     *
     * <p>This is a generalized element-wise operation. For the common element-wise operations of addition and
     * subtraction, consider using the dedicated methods {@link #add(ShortMatrix)} and {@link #subtract(ShortMatrix)};
     * for the linear-algebra matrix product (which is not an element-wise operation), use {@link #matrixMultiply(ShortMatrix)}.</p>
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When this operation is not parallelized, elements are processed in row-major order; when it is
     * parallelized, the encounter order is unspecified.
     * Creates a new matrix; the original matrices are not modified.</p>
     *
     * <p>If {@code zipFunction} throws, sequential traversal stops at the failing call. During parallel
     * execution, other callbacks may already be running when a failure occurs.</p>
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
     * @param <E> the type of exception that the zip function may throw
     * @param other the second matrix (must have the same dimensions as this matrix)
     * @param zipFunction the binary operator to apply to corresponding elements; receives the
     *                    element from this matrix as first argument and the element from
     *                    {@code other} as second argument
     * @return a new {@code ShortMatrix} with the results of the element-wise operation
     * @throws IllegalArgumentException if {@code other} is {@code null} or its shape differs from this matrix's shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while combining corresponding matrix elements
     * @see #zipWith(ShortMatrix, ShortMatrix, Throwables.ShortTernaryOperator)
     */
    public <E extends Exception> ShortMatrix zipWith(final ShortMatrix other, final Throwables.ShortBinaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot zip matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_SHORT_MATRIX : wrapResult(new short[rowCount][columnCount], columnCount);
        }

        final short[][] arrayB = other.a;
        final short[][] result = new short[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Short.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final short[] row = a[i];
                    final short[] otherRow = arrayB[i];
                    final short[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsShort(row[j], otherRow[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final short[] row = a[i];
                final short[] otherRow = arrayB[i];
                final short[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = zipFunction.applyAsShort(row[j], otherRow[j]);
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
     * When this operation is not parallelized, elements are processed in row-major order; when it is
     * parallelized, the encounter order is unspecified.
     * Creates a new matrix; the original matrices are not modified.</p>
     *
     * <p>If {@code zipFunction} throws, sequential traversal stops at the failing call. During parallel
     * execution, other callbacks may already be running when a failure occurs.</p>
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
     * @param <E> the type of exception that the zip function may throw
     * @param other the second matrix (must have the same dimensions as this matrix)
     * @param third the third matrix (must have the same dimensions as this matrix)
     * @param zipFunction the ternary operator to apply to corresponding elements; receives the
     *                    element from this matrix as first argument, the element from
     *                    {@code other} as second argument, and the element from {@code third}
     *                    as third argument
     * @return a new {@code ShortMatrix} with the results of the element-wise operation
     * @throws IllegalArgumentException if {@code other} is {@code null} or its shape differs from this matrix's shape,
     *         if {@code third} is {@code null} or its shape differs from this matrix's shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while combining corresponding matrix elements
     * @see #zipWith(ShortMatrix, Throwables.ShortBinaryOperator)
     */
    public <E extends Exception> ShortMatrix zipWith(final ShortMatrix other, final ShortMatrix third, final Throwables.ShortTernaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot zip matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);
        N.checkArgNotNull(third, cs.third);
        N.checkArgument(isSameShape(third), "Cannot zip matrices with different shapes: this is {}x{} but third is {}x{}", rowCount, columnCount,
                third.rowCount, third.columnCount);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_SHORT_MATRIX : wrapResult(new short[rowCount][columnCount], columnCount);
        }

        final short[][] arrayB = other.a;
        final short[][] arrayC = third.a;
        final short[][] result = new short[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Short.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final short[] row = a[i];
                    final short[] otherRow = arrayB[i];
                    final short[] thirdRow = arrayC[i];
                    final short[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsShort(row[j], otherRow[j], thirdRow[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final short[] row = a[i];
                final short[] otherRow = arrayB[i];
                final short[] thirdRow = arrayC[i];
                final short[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = zipFunction.applyAsShort(row[j], otherRow[j], thirdRow[j]);
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Returns a stream of elements on the main diagonal (upper-left to lower-right).
     * Rectangular matrices produce {@code min(rowCount, columnCount)} elements.
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does not
     * snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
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
     * @return a stream of the main-diagonal elements
     */
    @Override
    public ShortStream mainDiagonalStream() {
        final int diagonalLength = diagonalLength();

        if (diagonalLength == 0) {
            return ShortStream.empty();
        }

        return ShortStream.of(mainDiagonalIterator(a, diagonalLength));
    }

    /**
     * Creates a static-factory iterator over main-diagonal elements so the stream never retains
     * {@code ShortMatrix.this} and releases the backing row array once exhausted.
     *
     * @param backingRows the matrix's backing rows
     * @param diagonalLength the positive number of diagonal elements
     * @return an iterator traversing the main diagonal
     */
    private static ShortIteratorEx mainDiagonalIterator(final short[][] backingRows, final int diagonalLength) {
        return new RowsBackedShortIterator(backingRows) {
            private final int toIndex = diagonalLength;
            private int cursor = 0;

            @Override
            public boolean hasNext() {
                return cursor < toIndex;
            }

            /**
             * {@inheritDoc}
             *
             * @throws NoSuchElementException if no elements remain in this iterator
             */
            @Override
            public short nextShort() throws NoSuchElementException {
                if (cursor >= toIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final short result = rows[cursor][cursor++];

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
                final long result = toIndex - cursor; // NOSONAR
                cursor = toIndex;
                rows = null;
                return result;
            }

            @Override
            public short[] toArray() {
                final int len = toIndex - cursor;
                final short[] result = new short[len];

                if (len == 0) {
                    return result;
                }

                final short[][] backing = rows;
                int index = cursor;

                for (int i = 0; i < len; i++, index++) {
                    result[i] = backing[index][index];
                }

                cursor = toIndex;
                rows = null;
                return result;
            }

            @Override
            public ShortList toList() {
                return ShortList.of(toArray());
            }
        };
    }

    /**
     * Returns a stream of elements on the anti-diagonal (upper-right to lower-left).
     * Rectangular matrices produce {@code min(rowCount, columnCount)} elements, starting at the
     * top-right corner.
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does not
     * snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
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
     * @return a stream of the anti-diagonal elements
     */
    @Override
    public ShortStream antiDiagonalStream() {
        final int diagonalLength = diagonalLength();

        if (diagonalLength == 0) {
            return ShortStream.empty();
        }

        return ShortStream.of(antiDiagonalIterator(a, diagonalLength, columnCount));
    }

    /**
     * Creates a static-factory iterator over anti-diagonal elements so the stream never retains
     * {@code ShortMatrix.this} and releases the backing row array once exhausted.
     *
     * @param backingRows the matrix's backing rows
     * @param diagonalLength the positive number of anti-diagonal elements
     * @param columnCount the logical column count of the matrix
     * @return an iterator traversing the anti-diagonal
     */
    private static ShortIteratorEx antiDiagonalIterator(final short[][] backingRows, final int diagonalLength, final int columnCount) {
        return new RowsBackedShortIterator(backingRows) {
            private final int toIndex = diagonalLength;
            private int cursor = 0;

            @Override
            public boolean hasNext() {
                return cursor < toIndex;
            }

            /**
             * {@inheritDoc}
             *
             * @throws NoSuchElementException if no elements remain in this iterator
             */
            @Override
            public short nextShort() throws NoSuchElementException {
                if (cursor >= toIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final short result = rows[cursor][columnCount - cursor - 1];
                cursor++;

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
                final long result = toIndex - cursor; // NOSONAR
                cursor = toIndex;
                rows = null;
                return result;
            }

            @Override
            public short[] toArray() {
                final int len = toIndex - cursor;
                final short[] result = new short[len];

                if (len == 0) {
                    return result;
                }

                final short[][] backing = rows;
                int index = cursor;

                for (int i = 0; i < len; i++, index++) {
                    result[i] = backing[index][columnCount - index - 1];
                }

                cursor = toIndex;
                rows = null;
                return result;
            }

            @Override
            public ShortList toList() {
                return ShortList.of(toArray());
            }
        };
    }

    /**
     * Returns a stream of all elements in this matrix, traversed in row-major order (left to right, top to bottom).
     * Elements are streamed row by row from the top-left corner to the bottom-right corner.
     *
     * <p>This method is useful for processing all matrix elements sequentially
     * without concern for their row/column positions. The stream supports all
     * standard ShortStream operations including sum, average, filter, map, etc.</p>
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does not
     * snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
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
     * @return a ShortStream of all elements in row-major order, or an empty stream if the matrix is empty
     */
    @Override
    public ShortStream rowMajorStream() {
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
     * @return a ShortStream of elements from the specified row range, or an empty stream if the range or matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount}, or {@code fromRowIndex > toRowIndex}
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
                final short[] c = new short[len];

                if (len == 0) {
                    return c;
                }

                final short[][] backing = rows;
                int row = i;
                int col = j;
                int k = 0;

                while (k < len) {
                    final int chunk = Math.min(columnCount - col, len - k);
                    System.arraycopy(backing[row], col, c, k, chunk);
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
     * Returns a stream of all elements in this matrix, traversed in column-major order (top to bottom, left to right).
     * Elements are streamed column by column from the top-left corner to the bottom-right corner.
     *
     * <p>This method provides an alternative way to iterate through matrix
     * elements compared to the row-major order of {@link #rowMajorStream()}.</p>
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does not
     * snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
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
     * @return a ShortStream of all elements in column-major order, or an empty stream if the matrix is empty
     */
    @Override
    public ShortStream columnMajorStream() {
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
     * @return a ShortStream of elements from the specified column range in column-major order,
     *         or an empty stream if the range or matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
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

                if (shouldTileTranspose(rowCount, fullCols)) {
                    // Cache-blocked tiling over remaining full columns keeps source rows and strided destination runs in L1.
                    for (int r0 = 0; r0 < rowCount;) {
                        final int rMax = rowCount - r0 > TRANSPOSE_TILE_SIZE ? r0 + TRANSPOSE_TILE_SIZE : rowCount;

                        for (int c0 = col; c0 < toColumnIndex;) {
                            final int cMax = toColumnIndex - c0 > TRANSPOSE_TILE_SIZE ? c0 + TRANSPOSE_TILE_SIZE : toColumnIndex;

                            for (int r = r0; r < rMax; r++) {
                                final short[] srcRow = backing[r];
                                int dst = k + (c0 - col) * rowCount + r;

                                for (int cc = c0; cc < cMax; cc++, dst += rowCount) {
                                    c[dst] = srcRow[cc];
                                }
                            }

                            c0 = cMax;
                        }

                        r0 = rMax;
                    }
                } else if (rowCount == 1) {
                    System.arraycopy(backing[0], col, c, k, fullCols);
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
     * Returns a stream of ShortStream objects, where each ShortStream represents a complete row.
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
     * row remain visible.</p>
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
     * @return a Stream of ShortStream objects, one for each row in the matrix,
     *         or an empty stream when there are no rows (an {@code N x 0} matrix still yields one
     *         empty stream per row)
     * @see #rowMajorStream(int, int)
     */
    @Override
    public Stream<ShortStream> rowStreams() {
        return rowStreams(0, rowCount);
    }

    /**
     * Returns a stream of ShortStream objects for a range of rows.
     * Each ShortStream in the result represents a complete row within the specified range.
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
     * @return a Stream of ShortStream objects, one per selected row; empty only when the range
     *         is empty, with an empty inner stream for each row of an {@code N x 0} matrix
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     */
    @Override
    public Stream<ShortStream> rowStreams(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex) {
            return Stream.empty();
        }

        if (columnCount == 0) {
            return emptyInnerStreams(toRowIndex - fromRowIndex, ShortStream.class, ShortStream::empty);
        }

        return Stream.of(rowStreamsIterator(a, fromRowIndex, toRowIndex));
    }

    /**
     * Creates a static-factory iterator yielding one {@link ShortStream} per row so the stream never
     * retains {@code ShortMatrix.this} and releases the backing row array once exhausted.
     *
     * @param backingRows the matrix's backing rows
     * @param fromRowIndex the starting row index (inclusive)
     * @param toRowIndex the ending row index (exclusive)
     * @return an iterator yielding row streams for {@code [fromRowIndex, toRowIndex)}
     */
    private static ObjIteratorEx<ShortStream> rowStreamsIterator(final short[][] backingRows, final int fromRowIndex, final int toRowIndex) {
        return new RowsBackedObjIterator<>(backingRows) {
            private final int toIndex = toRowIndex;
            private int cursor = fromRowIndex;

            @Override
            public boolean hasNext() {
                return cursor < toIndex;
            }

            /**
             * {@inheritDoc}
             *
             * @throws NoSuchElementException if no elements remain in this iterator
             */
            @Override
            public ShortStream next() throws NoSuchElementException {
                if (cursor >= toIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final ShortStream result = ShortStream.of(rows[cursor++]);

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
                final long result = toIndex - cursor; // NOSONAR
                cursor = toIndex;
                rows = null;
                return result;
            }

            @Override
            public List<ShortStream> toList() {
                final int size = toIndex - cursor;
                final List<ShortStream> result = new ArrayList<>(size);
                final short[][] backing = rows;

                for (int index = cursor; index < toIndex; index++) {
                    result.add(ShortStream.of(backing[index]));
                }

                cursor = toIndex;
                rows = null;
                return result;
            }

            @SuppressWarnings("unchecked")
            @Override
            public <A> A[] toArray(A[] c) throws NullPointerException, ArrayStoreException {
                final int len = toIndex - cursor;
                final short[][] backing = rows;
                c = prepareStreamArray(c, len, ShortStream.class, () -> ShortStream.of(backing[cursor]));

                for (int k = 0; k < len; k++) {
                    c[k] = (A) ShortStream.of(backing[cursor]);
                    cursor++;
                }

                rows = null;

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }
        };
    }

    /**
     * Returns a stream of ShortStream objects, where each ShortStream represents a complete column.
     * This creates a stream of streams, allowing for column-by-column processing of the matrix.
     *
     * <p>This method is useful for operations that need to process
     * entire columns as units, such as column-wise statistics, transformations, or filtering
     * columns based on conditions.</p>
     *
     * <p>This yields one stream per column. To instead stream the elements of a single column as one
     * flat stream, use {@link #columnMajorStream(int, int) columnMajorStream(columnIndex, columnIndex + 1)}.</p>
     *
     * <p>Each inner stream reads its column from this matrix as it is consumed, so later cell changes
     * and row swaps are visible.</p>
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
     * @return a Stream of ShortStream objects, one for each column in the matrix,
     *         or an empty stream when there are no columns (a {@code 0 x N} matrix still yields one
     *         empty stream per column)
     * @see #columnMajorStream(int, int)
     */
    @Override
    public Stream<ShortStream> columnStreams() {
        return columnStreams(0, columnCount);
    }

    /**
     * Returns a stream of ShortStream objects for a range of columns.
     * Each ShortStream in the result represents a complete column within the specified range.
     *
     * <p>This method allows for processing a subset of columns
     * while maintaining the ability to work with complete columns as individual streams.</p>
     *
     * <p>Each inner stream reads its column from this matrix as it is consumed, so later cell changes
     * and row swaps are visible.</p>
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
     * @return a Stream of ShortStream objects for the specified column range,
     *         with empty inner streams when the matrix has no rows
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
     */
    @Override
    public Stream<ShortStream> columnStreams(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex) {
            return Stream.empty();
        }

        if (rowCount == 0) {
            return emptyInnerStreams(toColumnIndex - fromColumnIndex, ShortStream.class, ShortStream::empty);
        }

        return Stream.of(columnStreamsIterator(a, rowCount, fromColumnIndex, toColumnIndex));
    }

    /**
     * Creates a static-factory iterator yielding one {@link ShortStream} per column so the stream never
     * retains {@code ShortMatrix.this} and releases the backing row array once exhausted.
     *
     * @param backingRows the matrix's backing rows
     * @param rowCount the positive number of rows in the matrix
     * @param fromColumnIndex the starting column index (inclusive)
     * @param toColumnIndex the ending column index (exclusive)
     * @return an iterator yielding column streams for {@code [fromColumnIndex, toColumnIndex)}
     */
    private static ObjIteratorEx<ShortStream> columnStreamsIterator(final short[][] backingRows, final int rowCount, final int fromColumnIndex,
            final int toColumnIndex) {
        return new RowsBackedObjIterator<>(backingRows) {
            private final int toIndex = toColumnIndex;
            private int cursor = fromColumnIndex;

            @Override
            public boolean hasNext() {
                return cursor < toIndex;
            }

            /**
             * {@inheritDoc}
             *
             * @throws NoSuchElementException if no elements remain in this iterator
             */
            @Override
            public ShortStream next() throws NoSuchElementException {
                if (cursor >= toIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final ShortStream result = columnStream(rows, rowCount, cursor++);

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
                final long result = toIndex - cursor; // NOSONAR
                cursor = toIndex;
                rows = null;
                return result;
            }

            @Override
            public List<ShortStream> toList() {
                final int size = toIndex - cursor;
                final List<ShortStream> result = new ArrayList<>(size);
                final short[][] backing = rows;

                for (int index = cursor; index < toIndex; index++) {
                    result.add(columnStream(backing, rowCount, index));
                }

                cursor = toIndex;
                rows = null;
                return result;
            }

            @SuppressWarnings("unchecked")
            @Override
            public <A> A[] toArray(A[] c) throws NullPointerException, ArrayStoreException {
                final int len = toIndex - cursor;
                final short[][] backing = rows;
                c = prepareStreamArray(c, len, ShortStream.class, () -> columnStream(backing, rowCount, cursor));

                for (int k = 0; k < len; k++) {
                    c[k] = (A) columnStream(backing, rowCount, cursor);
                    cursor++;
                }

                rows = null;

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }
        };
    }

    /**
     * Returns a live {@link ShortStream} over the elements in {@code columnIndex}.
     * Static so the returned stream never captures {@code ShortMatrix.this} and releases the
     * backing row array once exhausted.
     *
     * @param backingRows the matrix's backing rows
     * @param rowCount the number of rows in the matrix
     * @param columnIndex the validated column index
     * @return a stream traversing rows {@code 0..rowCount - 1} at {@code columnIndex}, or an empty stream when {@code rowCount == 0}
     */
    private static ShortStream columnStream(final short[][] backingRows, final int rowCount, final int columnIndex) {
        if (rowCount == 0) {
            return ShortStream.empty();
        }

        return ShortStream.of(new RowsBackedShortIterator(backingRows) {
            private final int toIndex2 = rowCount;
            private int cursor2 = 0;

            @Override
            public boolean hasNext() {
                return cursor2 < toIndex2;
            }

            /**
             * {@inheritDoc}
             *
             * @throws NoSuchElementException if no elements remain in this iterator
             */
            @Override
            public short nextShort() throws NoSuchElementException {
                if (cursor2 >= toIndex2) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final short result = rows[cursor2++][columnIndex];

                if (cursor2 >= toIndex2) {
                    rows = null;
                }

                return result;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0) {
                    return;
                }

                if (n < toIndex2 - cursor2) {
                    cursor2 += (int) n;
                } else {
                    cursor2 = toIndex2;
                    rows = null;
                }
            }

            @Override
            public long count() {
                final long result = toIndex2 - cursor2; // NOSONAR
                cursor2 = toIndex2;
                rows = null;
                return result;
            }

            @Override
            public short[] toArray() {
                final int len = toIndex2 - cursor2;
                final short[] result = new short[len];

                if (len == 0) {
                    return result;
                }

                final short[][] backing = rows;

                for (int i = 0; i < len; i++) {
                    result[i] = backing[cursor2 + i][columnIndex];
                }

                cursor2 = toIndex2;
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
    protected int length(final short[] row) {
        return row == null ? 0 : row.length;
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
     * or accumulating). Use {@link #map(Throwables.ShortUnaryOperator)} to create a new matrix,
     * or {@link #updateAll(Throwables.ShortUnaryOperator)} to modify this matrix in place.</p>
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
     * @param <E> the type of exception that the action may throw
     * @param action the action to be performed for each element; receives each element value
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a matrix element
     * @see #forEach(int, int, int, int, Throwables.ShortConsumer)
     */
    public <E extends Exception> void forEach(final Throwables.ShortConsumer<E> action) throws IllegalArgumentException, E {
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
            final Throwables.ShortConsumer<E> action) throws IndexOutOfBoundsException, IllegalArgumentException, E {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);
        N.checkArgNotNull(action, cs.action);

        if (fromRowIndex == toRowIndex || fromColumnIndex == toColumnIndex) {
            return;
        }

        if (Matrices.shouldRunInParallel(this, ((long) (toRowIndex - fromRowIndex)) * (toColumnIndex - fromColumnIndex))) {
            Matrices.forEachBlockInParallel(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, Short.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
        if (rowCount == 0) {
            return "[]";
        } else {
            final StringBuilder sb = Objectory.createStringBuilder(estimateStringCapacity(rowCount, elementCount, 6));

            try {
                for (int i = 0; i < rowCount; i++) {
                    if (i > 0) {
                        sb.append(ARRAY_PRINT_SEPARATOR);
                    }

                    final short[] row = a[i];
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
     * ShortMatrix matrix1 = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * ShortMatrix matrix2 = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 4}});
     * boolean sameHash = matrix1.hashCode() == matrix2.hashCode(); // true (equal content)
     *
     * ShortMatrix different = ShortMatrix.wrap(new short[][] {{1, 2}, {3, 5}});
     * boolean sameHashForDifferentContent = matrix1.hashCode() == different.hashCode(); // false for these values
     * ShortMatrix.empty().hashCode();                                                   // returns a stable hash for the empty matrix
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

        for (final short[] row : a) {
            result = 31 * result + java.util.Arrays.hashCode(row);
        }

        return result;
    }

    /**
     * Compares this matrix to the specified object for equality.
     * Returns {@code true} if the given object is also a {@code ShortMatrix} with the same dimensions
     * and all corresponding elements are equal. Returns {@code false} for any other type
     * (including primitive matrices of different element types).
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
     * @param obj the object to compare with; may be {@code null}
     * @return {@code true} if {@code obj} is a {@code ShortMatrix} with identical shape and elements,
     *         {@code false} otherwise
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
     * Returns a string representation of this matrix in a compact two-dimensional array format.
     * The output shows all matrix elements with rows enclosed in brackets and
     * elements separated by commas and spaces.
     *
     * <p>The format is suitable for debugging and logging. For pretty-printed output
     * with each row on a separate line, use {@link #println()} instead.</p>
     *
     * <p>Any zero-row matrix ({@code 0 x 0} or {@code 0 x N}) renders as {@code "[]"}, while an
     * {@code N x 0} matrix renders one empty bracket pair per row (for example {@code "[[], []]"}
     * for {@code 2 x 0}).</p>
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
     * @return a string representation of this matrix in two-dimensional array format
     * @see #println()
     */
    @Override
    public String toString() {
        if (rowCount == 0) {
            return "[]";
        }

        final StringBuilder sb = Objectory.createStringBuilder(estimateStringCapacity(rowCount, elementCount, 6));

        try {
            sb.append('[');

            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    sb.append(", ");
                }

                sb.append('[');
                final short[] row = a[i];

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
    private abstract static class RowsBackedShortIterator extends ShortIteratorEx {
        /** The backing rows, or {@code null} once the iterator no longer needs them. */
        short[][] rows;

        RowsBackedShortIterator(final short[][] rows) {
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
        short[][] rows;

        RowsBackedObjIterator(final short[][] rows) {
            this.rows = rows;
        }
    }
}
