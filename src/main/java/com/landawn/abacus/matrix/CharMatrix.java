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
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;

import com.landawn.abacus.util.Array;
import com.landawn.abacus.util.Arrays;
import com.landawn.abacus.util.CharList;
import com.landawn.abacus.util.InternalUtil;
import com.landawn.abacus.util.N;
import com.landawn.abacus.util.Objectory;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.u.OptionalChar;
import com.landawn.abacus.util.stream.CharIteratorEx;
import com.landawn.abacus.util.stream.CharStream;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

/**
 * Matrix implementation backed by a rectangular {@code char[][]}.
 *
 * <p>This type specializes {@link AbstractMatrix} for {@code char} values while keeping the data in a
 * validated backing array. The constructor and {@link #wrap(char[]...)} copy the outer array but
 * share its row arrays. {@link #copyOf(char[]...)}, conversions, and mapping operations do not share mutable cell
 * storage with a non-empty source; operations producing a {@code 0 x 0} primitive matrix return that type's
 * shared empty singleton (whereas {@link #boxed()} and {@link #mapToObj(Throwables.CharFunction, Class)}
 * return a typed {@link Matrix} preserving its element type), while {@code 0 x N} and {@code N x 0} results
 * keep their shape.</p>
 *
 * <p>Cells introduced by growth or reshaping default to {@code (char) 0} (the NUL character) unless an overload accepts an
 * explicit fill value. Wrapping arithmetic operations ({@link #add(CharMatrix)}, {@link #subtract(CharMatrix)},
 * {@link #matrixMultiply(CharMatrix)}) compute results on the unsigned 16-bit code unit as {@code int} and cast
 * back to {@code char}, wrapping modulo {@code 65536} (the range {@code [0, 65535]}); for example
 * {@code 'a' + 1 == 'b'} and adding {@code 1} to a cell holding {@code (char) 65535} wraps the cell to {@code 0}.
 * Widening counterparts ({@link #addWidened(CharMatrix)}, {@link #subtractWidened(CharMatrix)},
 * {@link #matrixMultiplyWidened(CharMatrix)}) preserve exact numeric results in {@link IntMatrix} or {@link LongMatrix},
 * and exact counterparts ({@link #addExact(CharMatrix)}, {@link #subtractExact(CharMatrix)},
 * {@link #matrixMultiplyExact(CharMatrix)}) throw {@link ArithmeticException} on overflow or underflow outside
 * {@code [0, 65535]}.</p>
 *
 * <p><b>Aggregations:</b> this class does not provide dedicated reduction methods such as
 * {@code sum()}, {@code min()}, {@code max()} or {@code average()}. Compute such aggregations
 * through the streaming API instead &mdash; for example {@code rowMajorStream().sum()} over all
 * elements, or {@code rowStreams()} / {@code columnStreams()} for per-row or per-column reductions.
 * {@code CharStream.sum()} returns an {@code int} and throws {@link ArithmeticException} when the
 * total does not fit, which can happen once more than 32,768 elements are summed; use
 * {@code rowMajorStream().summaryStatistics().getSum()} for an exact {@code long} total.</p>
 *
 * @see AbstractMatrix
 * @see Matrices
 * @see IntMatrix
 * @see LongMatrix
 * @see DoubleMatrix
 * @see FloatMatrix
 * @see ShortMatrix
 * @see ByteMatrix
 * @see BooleanMatrix
 * @see Matrix
 */
public final class CharMatrix extends AbstractMatrix<char[], CharList, CharStream, Stream<CharStream>, CharMatrix> {

    /**
     * Exclusive upper bound for random value generation: the size of the unsigned 16-bit
     * {@code char} range ({@code Character.MAX_VALUE + 1}, i.e. {@code 65536}).
     */
    private static final int BOUND = Character.MAX_VALUE + 1;

    /** The shared {@code 0 x 0} char matrix returned by {@link #empty()} and public empty-array factories. */
    private static final CharMatrix EMPTY_CHAR_MATRIX = new CharMatrix(new char[0][0]);

    /** Column strip width for {@link #matrixMultiply(CharMatrix)} so active {@code char[]} result slices (~16 KB) stay L1-resident. */
    private static final int MATRIX_MULTIPLY_CHAR_TILE_J = 8192;

    /** Column strip width for {@link #matrixMultiplyWidened(CharMatrix)} so active {@code long[]} result slices (~32 KB) stay L1-resident. */
    private static final int MATRIX_MULTIPLY_WIDENED_TILE_J = 4096;

    /** The uppercase hexadecimal digits used to escape a non-printable UTF-16 code unit as four digits. */
    private static final char[] HEX_DIGITS = "0123456789ABCDEF".toCharArray();

    /**
     * Constructs a {@code CharMatrix} backed by the supplied two-dimensional array.
     *
     * <p><b>&#9888;&#65039; Shared rows:</b> The outer array is copied, but its row arrays are shared.
     * Mutating a row element through either view is visible through the other; replacing a row in the
     * caller's outer array is not. Call {@link #copy()} for independently owned rows.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * char[][] data = {{'a', 'b'}, {'c', 'd'}};
     * CharMatrix matrix = new CharMatrix(data);
     * matrix.get(0, 0);                  // returns 'a'
     * data[0][0] = 'x';                  // backing array is shared
     * matrix.get(0, 0);                  // returns 'x' (mutation is visible)
     *
     * new CharMatrix((char[][]) null);                  // throws IllegalArgumentException
     * new CharMatrix(new char[][] {{'a', 'b'}, {'c'}}); // throws IllegalArgumentException (jagged rows)
     * }</pre>
     *
     * @param a the two-dimensional char array whose rows are shared, must not be {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row of {@code a} is {@code null}, or if the rows have
     *         different lengths (i.e. the array is not rectangular), or if two positions reference the same row array
     */
    public CharMatrix(final char[][] a) throws IllegalArgumentException {
        super(N.checkArgNotNull(a, cs.a), char.class);
    }

    /**
     * Constructs a matrix with an explicit column count, including a matrix with no rows.
     *
     * @param a the rectangular, non-null array of distinct, non-null row arrays
     * @param columnCount the non-negative logical column count
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code columnCount} is negative,
     *         if a row is {@code null} or its length differs from {@code columnCount}, or if two rows are the same array
     */
    CharMatrix(final char[][] a, final int columnCount) throws IllegalArgumentException {
        super(N.checkArgNotNull(a, cs.a), char.class, columnCount);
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
    private CharMatrix(final char[][] a, final int columnCount, final boolean rowsAreKnownDistinct) throws IllegalArgumentException {
        super(N.checkArgNotNull(a, cs.a), char.class, columnCount, rowsAreKnownDistinct);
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
    static CharMatrix wrapResult(final char[][] a, final int columnCount) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        // Every wrapResult(...) call site passes a freshly allocated outer array and freshly allocated rectangular
        // rows owned exclusively by this library, so outer-array cloning, per-row validation, and the duplicate-row
        // scan can be skipped.
        return a.length == 0 && columnCount == 0 ? EMPTY_CHAR_MATRIX : new CharMatrix(a, columnCount, true);
    }

    /**
     * Returns the shared empty {@code 0x0} matrix instance.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.empty();
     * matrix.rowCount();                                                // returns 0
     * matrix.columnCount();                                             // returns 0
     * matrix.isEmpty();                                                 // returns true
     * boolean sameSingleton = CharMatrix.empty() == CharMatrix.empty(); // true (shared singleton)
     * }</pre>
     *
     * @return the shared empty {@code CharMatrix} singleton
     */
    public static CharMatrix empty() {
        return EMPTY_CHAR_MATRIX;
    }

    /**
     * Wraps the supplied two-dimensional char array as {@code CharMatrix}.
     *
     * <p><b>&#9888;&#65039; Shared rows:</b> For a non-empty input, the outer array is copied while its
     * row arrays remain shared. Cell changes are visible in both directions, but later row replacement
     * in the caller's outer array is not. A zero-row input is canonicalized to the shared empty matrix.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * matrix.get(1, 0);                  // returns 'c'
     * matrix.get(0, 1);                  // returns 'b'
     *
     * CharMatrix.wrap((char[][]) null);          // throws IllegalArgumentException
     * CharMatrix.wrap(new char[0][0]).isEmpty(); // returns true
     * }</pre>
     *
     * @param a the two-dimensional char array to wrap, or zero rows for an empty matrix; must not be {@code null}
     * @return a new matrix sharing {@code a}'s rows, or the shared empty matrix if {@code a} has no rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row of {@code a} is {@code null}, or if the rows have
     *         different lengths (i.e. the array is not rectangular), or if two positions reference the same row array
     */
    public static CharMatrix wrap(final char[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);
        return a.length == 0 ? EMPTY_CHAR_MATRIX : new CharMatrix(a);
    }

    /**
     * Creates a {@code CharMatrix} that owns a defensive deep copy of the supplied two-dimensional array.
     *
     * <p>For a non-empty input, unlike {@link #wrap(char[]...)}, which copies the outer array but shares the caller's rows,
     * this factory allocates a new outer array and clones every row. Subsequent modifications to {@code a}
     * (or its rows) are therefore <b>not</b> visible through the returned matrix, and vice versa. A zero-row
     * input is canonicalized to the shared empty matrix, so its outer-array identity is not retained.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * char[][] data = {{'a', 'b'}, {'c', 'd'}};
     * CharMatrix matrix = CharMatrix.copyOf(data);
     * data[0][0] = 'x';
     * matrix.get(0, 0);                       // returns 'a' (copy is independent)
     *
     * CharMatrix.copyOf((char[][]) null);                  // throws IllegalArgumentException
     * CharMatrix.copyOf(new char[][] {{'a', 'b'}, {'c'}}); // throws IllegalArgumentException (non-rectangular)
     * }</pre>
     *
     * <p>Because every row is cloned, an input that repeats the same row array is accepted here,
     * while {@code wrap(...)} would reject it.</p>
     *
     * @param a the two-dimensional char array to copy, or zero rows for an empty matrix; must not be {@code null}
     * @return a new {@code CharMatrix} backed by a deep copy of {@code a}, or the shared empty matrix if {@code a} has no rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row of {@code a} is {@code null}, or if the rows have
     *         different lengths (i.e. the array is not rectangular)
     * @see #wrap(char[]...)
     * @see #copy()
     */
    public static CharMatrix copyOf(final char[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_CHAR_MATRIX;
        }

        if (a.length == 1) {
            final char[] firstRow = a[0];
            N.checkArgument(firstRow != null, "Row 0 cannot be null");
            final int columnCount = firstRow.length;
            return columnCount == 0 ? new CharMatrix(new char[1][0], 0, true) : new CharMatrix(new char[][] { firstRow.clone() }, columnCount, true);
        }

        // Snapshot the outer array so concurrent mutations to `a` cannot swap in a null or jagged row between validation and cloning.
        final char[][] rows = a.clone();

        if (rows[0] == null) {
            throw new IllegalArgumentException("Row 0 cannot be null");
        }

        final int columnCount = rows[0].length;
        final int len = rows.length;

        for (int i = 1; i < len; i++) {
            final char[] row = rows[i];

            if (row == null) {
                throw new IllegalArgumentException(formatMsg("Row {} cannot be null", i));
            }

            if (row.length != columnCount) {
                throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, columnCount, i, row.length));
            }
        }

        if (columnCount == 0) {
            return wrapResult(new char[len][0], 0);
        }

        for (int i = 0; i < len; i++) {
            rows[i] = rows[i].clone();
        }

        return wrapResult(rows, columnCount);
    }

    /**
     * Creates a new {@code 1 x columnCount} matrix filled with random char values drawn uniformly from
     * the full unsigned 16-bit range {@code [0, 65535]}. Values are not constrained to printable
     * characters and may include surrogates and control codes.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.randomRow(5);
     * matrix.rowCount();            // returns 1
     * matrix.columnCount();         // returns 5 (values are random)
     *
     * CharMatrix.randomRow(0).columnCount(); // returns 0 (empty single row)
     * CharMatrix.randomRow(-1);              // throws IllegalArgumentException (negative columnCount)
     * }</pre>
     *
     * @param columnCount the number of columns in the new matrix; must be {@code >= 0}
     * @return a new {@code CharMatrix} of dimensions {@code 1 x columnCount} filled with random values
     * @throws IllegalArgumentException if {@code columnCount} is negative
     * @see #randomRow(int, RandomGenerator)
     * @see #random(int, int)
     */
    public static CharMatrix randomRow(final int columnCount) throws IllegalArgumentException {
        return random(1, columnCount);
    }

    /**
     * Creates a {@code 1 x columnCount} matrix filled with random char values drawn uniformly from
     * the full unsigned 16-bit range {@code [0, 65535]} using the caller-supplied random source.
     * Supplying the source makes generation reproducible when it has a fixed seed. Values are not
     * constrained to printable characters and may include surrogates and control codes.
     * A {@code columnCount} of {@code 0} produces a shape-preserving {@code 1 x 0} matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.randomRow(5, new java.util.Random(42L));
     * matrix.rowCount();            // returns 1
     * matrix.columnCount();         // returns 5 (reproducible with fixed seed)
     *
     * CharMatrix.randomRow(0, new java.util.Random(42L)).columnCount(); // returns 0 (1x0 matrix)
     * CharMatrix.randomRow(5, null);                                    // throws IllegalArgumentException
     * }</pre>
     *
     * @param columnCount the number of columns; must be non-negative
     * @param randomGenerator the random source; must not be {@code null}
     * @return a new {@code 1 x columnCount} matrix filled with random values, including a shape-preserving {@code 1 x 0} result
     * @throws IllegalArgumentException if {@code columnCount} is negative, or if {@code randomGenerator} is {@code null}
     * @throws RuntimeException if {@code randomGenerator.nextInt(int)} fails while generating a matrix element
     * @see #randomRow(int)
     * @see #random(int, int, RandomGenerator)
     */
    public static CharMatrix randomRow(final int columnCount, final RandomGenerator randomGenerator) throws IllegalArgumentException, RuntimeException {
        return random(1, columnCount, randomGenerator);
    }

    /**
     * Creates a new matrix of the specified dimensions filled with random char values drawn
     * uniformly from the full unsigned 16-bit range {@code [0, 65535]}. Values are not
     * constrained to printable characters and may include surrogates and control codes.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.random(2, 3);
     * matrix.rowCount();            // returns 2
     * matrix.columnCount();         // returns 3 (values are random)
     *
     * CharMatrix.random(0, 0).isEmpty(); // returns true
     * CharMatrix.random(-1, 3);          // throws IllegalArgumentException
     * CharMatrix.random(0, 3).columnCount(); // returns 3 (shape is preserved)
     * }</pre>
     *
     * @param rowCount the number of rows in the new matrix; must be {@code >= 0}
     * @param columnCount the number of columns in the new matrix; must be {@code >= 0}
     * @return a new {@code CharMatrix} of dimensions {@code rowCount x columnCount} filled with random values,
     *         or the shared {@link #empty()} instance when both dimensions are zero
     * @throws IllegalArgumentException if {@code rowCount} or {@code columnCount} is negative
     * @see #random(int, int, RandomGenerator)
     * @see #randomRow(int)
     */
    public static CharMatrix random(final int rowCount, final int columnCount) throws IllegalArgumentException {
        N.checkArgument(rowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.rowCount, rowCount);
        N.checkArgument(columnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.columnCount, columnCount);

        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_CHAR_MATRIX;
        }

        final char[][] a = new char[rowCount][columnCount];

        if (rowCount > 0 && columnCount > 0) {
            final ThreadLocalRandom rng = ThreadLocalRandom.current();
            long bits = 0L;
            int available = 0;

            // Unpack four uniform 16-bit chars per 64-bit draw and carry leftover 16-bit chunks across row boundaries
            // so narrow matrices (e.g. N x 1 or N x 3) do not discard 1-3 random chars at the end of every row.
            for (final char[] row : a) {
                int j = 0;

                while (available > 0 && j < columnCount) {
                    row[j++] = (char) bits;
                    bits >>>= 16;
                    available--;
                }

                final int quadLimit = columnCount - 3;

                for (; j < quadLimit; j += 4) {
                    final long word = rng.nextLong();
                    row[j] = (char) word;
                    row[j + 1] = (char) (word >>> 16);
                    row[j + 2] = (char) (word >>> 32);
                    row[j + 3] = (char) (word >>> 48);
                }

                if (j < columnCount) {
                    bits = rng.nextLong();
                    available = 4;

                    do {
                        row[j++] = (char) bits;
                        bits >>>= 16;
                        available--;
                    } while (j < columnCount);
                }
            }
        }

        return wrapResult(a, columnCount);
    }

    /**
     * Creates a matrix of random UTF-16 code units drawn uniformly from the full unsigned 16-bit
     * range {@code [0, 65535]} using the caller-supplied random source. Values are drawn in row-major
     * order (row by row, left to right) via {@link RandomGenerator#nextInt(int)}, making generation
     * reproducible when the source has a fixed seed. Values are not constrained to printable
     * characters and may include surrogates and control codes.
     *
     * <p>A {@code 0 x 0} shape returns the shared {@link #empty()} singleton, while {@code 0 x N}
     * and {@code N x 0} shapes are preserved with independent row storage.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.random(2, 3, new java.util.Random(42L));
     * matrix.rowCount();            // returns 2
     * matrix.columnCount();         // returns 3 (reproducible with fixed seed)
     *
     * boolean sharedEmpty = CharMatrix.random(0, 0, new java.util.Random(42L)) == CharMatrix.empty(); // true
     * CharMatrix.random(0, 3, new java.util.Random(42L)).columnCount();         // returns 3 (0x3 preserved)
     * CharMatrix.random(3, 0, new java.util.Random(42L)).rowCount();            // returns 3 (3x0 preserved)
     * CharMatrix.random(2, 3, null);                                            // throws IllegalArgumentException
     * }</pre>
     *
     * @param rowCount the number of rows; must be non-negative
     * @param columnCount the number of columns; must be non-negative
     * @param randomGenerator the random source; must not be {@code null}
     * @return a matrix with the requested shape: the shared {@link #empty()} singleton for {@code 0 x 0},
     *         otherwise a new matrix (preserving {@code 0 x N} and {@code N x 0} shapes)
     * @throws IllegalArgumentException if {@code rowCount} or {@code columnCount} is negative, or if {@code randomGenerator} is {@code null}
     * @throws RuntimeException if {@code randomGenerator.nextInt(int)} fails while generating a matrix element
     * @see #random(int, int)
     * @see #randomRow(int, RandomGenerator)
     */
    public static CharMatrix random(final int rowCount, final int columnCount, final RandomGenerator randomGenerator)
            throws IllegalArgumentException, RuntimeException {
        N.checkArgument(rowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.rowCount, rowCount);
        N.checkArgument(columnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.columnCount, columnCount);
        N.checkArgNotNull(randomGenerator, cs.randomGenerator);

        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_CHAR_MATRIX;
        }

        final char[][] a = new char[rowCount][columnCount];

        if (columnCount > 0) {
            for (final char[] ea : a) {
                for (int i = 0; i < columnCount; i++) {
                    ea[i] = (char) randomGenerator.nextInt(BOUND);
                }
            }
        }

        return wrapResult(a, columnCount);
    }

    /**
     * Creates a single-row {@code CharMatrix} containing a half-open range of char values.
     * The range is {@code [startInclusive, endExclusive)} with an implicit step of {@code +1}.
     * If {@code endExclusive <= startInclusive}, a {@code 1x0} matrix is returned.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix.range('a', 'e').rowView(0);   // returns ['a', 'b', 'c', 'd']
     * CharMatrix.range('a', 'b').rowView(0);   // returns ['a']
     *
     * int equalBoundsLength = CharMatrix.range('a', 'a').rowView(0).length;      // 0 (empty: start == end)
     * int descendingBoundsLength = CharMatrix.range('e', 'a').rowView(0).length; // 0 (empty: end < start)
     * }</pre>
     *
     * @param startInclusive the starting char value (inclusive)
     * @param endExclusive the ending char value (exclusive)
     * @return a single-row {@code CharMatrix} containing the range of values
     */
    public static CharMatrix range(final char startInclusive, final char endExclusive) {
        final char[] row = ownedRangeRow(Array.range(startInclusive, endExclusive));
        return wrapResult(new char[][] { row }, row.length);
    }

    /**
     * Creates a single-row {@code CharMatrix} containing the half-open range
     * {@code [startInclusive, endExclusive)} stepped by {@code step}.
     * Supports both ascending (positive step) and descending (negative step) sequences.
     * If {@code startInclusive == endExclusive} or the step direction does not advance from
     * {@code startInclusive} toward {@code endExclusive}, a {@code 1x0} matrix is returned.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix.range('a', 'g', 2).rowView(0);   // returns ['a', 'c', 'e']
     * CharMatrix.range('z', 'u', -2).rowView(0);  // returns ['z', 'x', 'v']
     *
     * int wrongDirectionLength = CharMatrix.range('a', 'z', -1).rowView(0).length; // 0 (step direction wrong)
     * CharMatrix.range('a', 'z', 0);                                               // throws IllegalArgumentException (step is zero)
     * }</pre>
     *
     * @param startInclusive the starting char value (inclusive)
     * @param endExclusive the ending char value (exclusive)
     * @param step the step size (must not be zero; can be positive or negative)
     * @return a new {@code 1xn} {@code CharMatrix} of values from {@code startInclusive} stepped by {@code step}
     * @throws IllegalArgumentException if {@code step} is zero
     */
    public static CharMatrix range(final char startInclusive, final char endExclusive, final int step) throws IllegalArgumentException {
        N.checkArgument(step != 0, "Parameter '{}' cannot be zero", cs.step);
        final char[] row = ownedRangeRow(Array.range(startInclusive, endExclusive, step));
        return wrapResult(new char[][] { row }, row.length);
    }

    /**
     * Creates a single-row {@code CharMatrix} containing a closed range of char values.
     * The range is {@code [startInclusive, endInclusive]} with an implicit step of {@code +1}.
     * If {@code endInclusive < startInclusive}, a {@code 1x0} matrix is returned.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix.rangeClosed('a', 'd').rowView(0);   // returns ['a', 'b', 'c', 'd']
     * CharMatrix.rangeClosed('a', 'a').rowView(0);   // returns ['a'] (single element)
     *
     * int descendingBoundsLength = CharMatrix.rangeClosed('d', 'a').rowView(0).length;         // 0 (end < start)
     * int adjacentDescendingBoundsLength = CharMatrix.rangeClosed('b', 'a').rowView(0).length; // 0 (end < start)
     * }</pre>
     *
     * @param startInclusive the starting char value (inclusive)
     * @param endInclusive the ending char value (inclusive)
     * @return a single-row {@code CharMatrix} containing the range of values
     */
    public static CharMatrix rangeClosed(final char startInclusive, final char endInclusive) {
        final char[] row = ownedRangeRow(Array.rangeClosed(startInclusive, endInclusive));
        return wrapResult(new char[][] { row }, row.length);
    }

    /**
     * Creates a single-row {@code CharMatrix} containing the closed range
     * {@code [startInclusive, endInclusive]} stepped by {@code step}.
     * Supports both ascending (positive step) and descending (negative step) sequences.
     * If the step direction does not advance from {@code startInclusive} toward a different {@code endInclusive},
     * a {@code 1x0} matrix is returned. Equal bounds produce a single element for any nonzero step;
     * a zero step is rejected even when the bounds are equal.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix.rangeClosed('a', 'g', 2).rowView(0);    // returns ['a', 'c', 'e', 'g']
     * CharMatrix.rangeClosed('a', 'i', 2).rowView(0);    // returns ['a', 'c', 'e', 'g', 'i']
     * CharMatrix.rangeClosed('z', 'u', -2).rowView(0);   // returns ['z', 'x', 'v']
     *
     * int wrongDirectionLength = CharMatrix.rangeClosed('a', 'z', -1).rowView(0).length; // 0 (step direction wrong)
     * CharMatrix.rangeClosed('a', 'z', 0);                                               // throws IllegalArgumentException (step is zero)
     * }</pre>
     *
     * @param startInclusive the starting char value (inclusive)
     * @param endInclusive the ending char value (inclusive, if reachable by stepping)
     * @param step the step size (must not be zero; can be positive or negative)
     * @return a new {@code 1xn} {@code CharMatrix} of values from {@code startInclusive} stepped by {@code step}
     * @throws IllegalArgumentException if {@code step} is zero
     */
    public static CharMatrix rangeClosed(final char startInclusive, final char endInclusive, final int step) throws IllegalArgumentException {
        N.checkArgument(step != 0, "Parameter '{}' cannot be zero", cs.step);
        final char[] row = ownedRangeRow(Array.rangeClosed(startInclusive, endInclusive, step));
        return wrapResult(new char[][] { row }, row.length);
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
    private static char[] ownedRangeRow(final char[] row) {
        return row.length == 0 ? new char[0] : row;
    }

    /**
     * Creates a square matrix from the specified main diagonal elements (upper-left to lower-right).
     * All other elements (off-diagonal) are set to zero (the null character U+0000). The matrix size is n×n where n is the length
     * of the diagonal array. The main diagonal runs from top-left to bottom-right.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.ofMainDiagonal(new char[] {'a', 'b', 'c'});
     * matrix.get(0, 0);                                         // returns 'a'
     * matrix.get(2, 2);                                         // returns 'c'
     * boolean offDiagonalIsZero = matrix.get(0, 1) == (char) 0; // true (off-diagonal default)
     * CharMatrix.ofMainDiagonal((char[]) null);                   // throws IllegalArgumentException (null array)
     * CharMatrix.ofMainDiagonal(new char[0]).isEmpty();           // returns true
     * // Resulting 3x3 matrix:
     * //   {'a', (char) 0, (char) 0},
     * //   {(char) 0, 'b', (char) 0},
     * //   {(char) 0, (char) 0, 'c'}
     * }</pre>
     *
     * @param mainDiagonal the array of main diagonal elements; must not be {@code null}, but may be empty,
     *        in which case the empty matrix is returned
     * @return a square matrix with the specified main diagonal (n×n where n = diagonal length),
     *         or the shared {@link #empty()} instance if {@code mainDiagonal} is empty
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null}
     * @see #ofAntiDiagonal(char[])
     * @see #ofDiagonals(char[], char[])
     */
    public static CharMatrix ofMainDiagonal(final char[] mainDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(mainDiagonal, cs.mainDiagonal);

        return ofDiagonals(mainDiagonal, null);
    }

    /**
     * Creates a square matrix from the specified anti-diagonal elements (upper-right to lower-left).
     * All other elements (off-diagonal) are set to zero (the null character U+0000). The matrix size is n×n where n is the length
     * of the diagonal array. The anti-diagonal runs from top-right to bottom-left.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.ofAntiDiagonal(new char[] {'a', 'b', 'c'});
     * matrix.get(0, 2);                                             // returns 'a'
     * matrix.get(2, 0);                                             // returns 'c'
     * boolean offAntiDiagonalIsZero = matrix.get(0, 0) == (char) 0; // true (off-anti-diagonal default)
     * CharMatrix.ofAntiDiagonal((char[]) null);                       // throws IllegalArgumentException (null array)
     * CharMatrix.ofAntiDiagonal(new char[0]).isEmpty();               // returns true
     * // Resulting 3x3 matrix:
     * //   {(char) 0, (char) 0, 'a'},
     * //   {(char) 0, 'b', (char) 0},
     * //   {'c', (char) 0, (char) 0}
     * }</pre>
     *
     * @param antiDiagonal the array of anti-diagonal elements; must not be {@code null}, but may be empty,
     *        in which case the empty matrix is returned
     * @return a square matrix with the specified anti-diagonal (n×n where n = diagonal length),
     *         or the shared {@link #empty()} instance if {@code antiDiagonal} is empty
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null}
     * @see #ofMainDiagonal(char[])
     * @see #ofDiagonals(char[], char[])
     */
    public static CharMatrix ofAntiDiagonal(final char[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);

        return ofDiagonals(null, antiDiagonal);
    }

    /**
     * Creates a square matrix from the specified main diagonal and anti-diagonal elements.
     * All other elements are set to zero (the null character U+0000). At least one array must be non-{@code null};
     * if both arrays contain elements, they must have the same length.
     * The resulting matrix has dimensions n×n where n is the length of the non-empty diagonal array.
     * When both diagonals are provided and they overlap (at the center element of odd-sized matrices),
     * the main diagonal value takes precedence.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.ofDiagonals(new char[] {'a', 'b', 'c'}, new char[] {'x', 'y', 'z'});
     * matrix.get(0, 0);            // returns 'a' (main diagonal)
     * matrix.get(0, 2);            // returns 'x' (anti-diagonal)
     * matrix.get(1, 1);            // returns 'b' (overlap: main takes precedence)
     * matrix.get(2, 0);            // returns 'z'
     * // Resulting 3x3 matrix:
     * //   {'a', (char) 0, 'x'},
     * //   {(char) 0, 'b', (char) 0},
     * //   {'z', (char) 0, 'c'}
     *
     * CharMatrix.ofDiagonals((char[]) null, (char[]) null);                      // throws IllegalArgumentException (both null)
     * CharMatrix.ofDiagonals(new char[] {'a', 'b'}, new char[] {'x', 'y', 'z'}); // throws IllegalArgumentException (length mismatch)
     * }</pre>
     *
     * @param mainDiagonal the array of main diagonal elements; may be {@code null} if {@code antiDiagonal} is non-{@code null};
     *        may be empty
     * @param antiDiagonal the array of anti-diagonal elements; may be {@code null} if {@code mainDiagonal} is non-{@code null};
     *        may be empty
     * @return a square matrix with the specified diagonals, or the shared {@link #empty()} instance when both supplied diagonals
     *         are empty or one is {@code null} and the other is empty
     * @throws IllegalArgumentException if both {@code mainDiagonal} and {@code antiDiagonal} are {@code null}, or if both arrays are non-empty and have different lengths
     * @see #ofMainDiagonal(char[])
     * @see #ofAntiDiagonal(char[])
     */
    public static CharMatrix ofDiagonals(final char[] mainDiagonal, final char[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgument(mainDiagonal != null || antiDiagonal != null, "Both '{}' and '{}' cannot be null", cs.mainDiagonal, cs.antiDiagonal);

        final boolean hasMain = N.notEmpty(mainDiagonal);
        final boolean hasAnti = N.notEmpty(antiDiagonal);

        N.checkArgument(!hasMain || !hasAnti || mainDiagonal.length == antiDiagonal.length,
                "The lengths of 'mainDiagonal' and 'antiDiagonal' must be the same: mainDiagonal length={}, antiDiagonal length={}", N.len(mainDiagonal),
                N.len(antiDiagonal));

        if (!hasMain && !hasAnti) {
            return EMPTY_CHAR_MATRIX;
        }

        final int len = hasMain ? mainDiagonal.length : antiDiagonal.length;
        final char[][] result = new char[len][len];

        if (hasMain && hasAnti) {
            for (int i = 0; i < len; i++) {
                final char[] row = result[i];
                // Write anti-diagonal first so mainDiagonal wins at the center cell when len is odd.
                row[len - 1 - i] = antiDiagonal[i];
                row[i] = mainDiagonal[i];
            }
        } else if (hasAnti) {
            for (int i = 0; i < len; i++) {
                result[i][len - 1 - i] = antiDiagonal[i];
            }
        } else {
            for (int i = 0; i < len; i++) {
                result[i][i] = mainDiagonal[i]; // NOSONAR
            }
        }

        return wrapResult(result, len);
    }

    /**
     * Converts a boxed {@link Matrix Matrix&lt;Character&gt;} to a primitive {@code CharMatrix}.
     * {@code null} values in the input matrix are converted to {@code (char) 0} (the null character).
     *
     * <p>This method performs the opposite operation of {@link #boxed()}, converting
     * from object-based {@code Character} values to primitive {@code char} values. This conversion
     * improves memory efficiency and performance when working with large matrices.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Character> boxedMatrix = Matrix.wrap(Character.class, new Character[][] {{'a', 'b'}, {null, 'c'}});
     * CharMatrix primitive = CharMatrix.unbox(boxedMatrix);
     * primitive.get(0, 0);                        // returns 'a'
     * primitive.get(1, 1);                        // returns 'c'
     * primitive.get(1, 0);                        // returns the null character (null mapped to default)
     * CharMatrix.unbox((Matrix<Character>) null); // throws IllegalArgumentException
     * // null is converted to (char) 0: [['a', 'b'], [(char) 0, 'c']]
     * }</pre>
     *
     * @param x the boxed {@code Character} matrix to convert; must not be {@code null}
     * @return the shared {@link #empty()} singleton for a {@code 0 x 0} input, otherwise a new
     *         {@code CharMatrix} with primitive char values (preserving {@code 0 x N} and {@code N x 0} shapes)
     * @throws IllegalArgumentException if {@code x} is {@code null}
     * @see #boxed()
     */
    public static CharMatrix unbox(final Matrix<Character> x) throws IllegalArgumentException {
        N.checkArgNotNull(x, cs.x);

        if (x.rowCount == 0 && x.columnCount == 0) {
            return EMPTY_CHAR_MATRIX;
        }

        final int rows = x.rowCount;
        final int cols = x.columnCount;
        final char[][] result = new char[rows][cols];

        if (rows == 0 || cols == 0) {
            return wrapResult(result, cols);
        }

        // Read via a wildcard view so an Object[][]-backed Matrix<Character> avoids an outer-array
        // ClassCastException while individual elements are still checked as Character.
        final Object[][] src = ((Matrix<?>) x).a;

        if (Matrices.shouldRunInParallel(x, x.elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rows, cols, Character.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final Object[] srcRow = src[i];
                    final char[] dstRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        final Character value = (Character) srcRow[j];
                        dstRow[j] = value == null ? CHAR_0 : value;
                    }
                }
            });
        } else {
            for (int i = 0; i < rows; i++) {
                final Object[] srcRow = src[i];
                final char[] dstRow = result[i];

                for (int j = 0; j < cols; j++) {
                    final Character value = (Character) srcRow[j];
                    dstRow[j] = value == null ? CHAR_0 : value;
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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * matrix.get(0, 1);            // returns 'b'
     * matrix.get(1, 0);            // returns 'c'
     *
     * matrix.get(5, 0);            // throws ArrayIndexOutOfBoundsException (row out of bounds)
     * matrix.get(0, 5);            // throws ArrayIndexOutOfBoundsException (column out of bounds)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return the element at position (rowIndex, columnIndex)
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public char get(final int rowIndex, final int columnIndex) throws ArrayIndexOutOfBoundsException {
        return a[rowIndex][columnIndex];
    }

    /**
     * Returns the element at the specified point.
     * This is a convenience method that accepts a Point object instead of separate row and column indices.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * matrix.get(Point.of(0, 1));      // returns 'b'
     * matrix.get(Point.of(1, 1));      // returns 'd'
     *
     * matrix.get((Point) null);        // throws IllegalArgumentException (null point)
     * matrix.get(Point.of(5, 0));      // throws ArrayIndexOutOfBoundsException (out of bounds)
     * }</pre>
     *
     * @param point the point containing row and column indices (must not be {@code null})
     * @return the char element at the specified point
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)},
     *         or if {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #get(int, int)
     */
    public char get(final Point point) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        return a[point.rowIndex()][point.columnIndex()];
    }

    /**
     * Sets the element at the specified row and column indices.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * matrix.set(0, 1, 'x');
     * matrix.get(0, 1);            // returns 'x' (was 'b')
     * matrix.set(1, 0, 'y');
     * matrix.get(1, 0);            // returns 'y' (was 'c')
     *
     * matrix.set(5, 0, 'z');       // throws ArrayIndexOutOfBoundsException (row out of bounds)
     * matrix.set(0, 5, 'z');       // throws ArrayIndexOutOfBoundsException (column out of bounds)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @param value the value to set
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public void set(final int rowIndex, final int columnIndex, final char value) throws ArrayIndexOutOfBoundsException {
        a[rowIndex][columnIndex] = value;
    }

    /**
     * Sets the element at the specified point to the given value.
     * This is a convenience method that accepts a Point object instead of separate row and column indices.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * matrix.set(Point.of(0, 1), 'x');
     * matrix.get(0, 1);                  // returns 'x' (was 'b')
     * matrix.set(Point.of(1, 1), 'y');
     * matrix.get(1, 1);                  // returns 'y' (was 'd')
     *
     * matrix.set((Point) null, 'z');     // throws IllegalArgumentException (null point)
     * matrix.set(Point.of(5, 0), 'z');   // throws ArrayIndexOutOfBoundsException (out of bounds)
     * }</pre>
     *
     * @param point the point containing row and column indices (must not be {@code null})
     * @param value the new char value to set at the specified point
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)},
     *         or if {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #set(int, int, char)
     */
    public void set(final Point point, final char value) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        a[point.rowIndex()][point.columnIndex()] = value;
    }

    /**
     * Returns the element directly above the specified position, or an empty {@link OptionalChar}
     * if the position is on the top edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalChar} is returned for the top
     * row instead of an out-of-bounds exception.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * matrix.valueAbove(1, 0).get();         // returns 'a'
     * matrix.valueAbove(1, 1).get();         // returns 'b'
     *
     * matrix.valueAbove(0, 0).isPresent();   // returns false (top row, no cell above)
     * matrix.valueAbove(2, 0);               // throws IndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalChar} containing the element at position {@code (rowIndex - 1, columnIndex)},
     *         or empty if {@code rowIndex == 0}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalChar valueAbove(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == 0 ? OptionalChar.empty() : OptionalChar.of(a[rowIndex - 1][columnIndex]);
    }

    /**
     * Returns the element directly below the specified position, or an empty {@link OptionalChar}
     * if the position is on the bottom edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalChar} is returned for the
     * bottom row instead of an out-of-bounds exception.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * matrix.valueBelow(0, 0).get();         // returns 'c'
     * matrix.valueBelow(0, 1).get();         // returns 'd'
     *
     * matrix.valueBelow(1, 0).isPresent();   // returns false (bottom row, no cell below)
     * matrix.valueBelow(2, 0);               // throws IndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalChar} containing the element at position {@code (rowIndex + 1, columnIndex)},
     *         or empty if {@code rowIndex == rowCount - 1}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalChar valueBelow(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == rowCount - 1 ? OptionalChar.empty() : OptionalChar.of(a[rowIndex + 1][columnIndex]);
    }

    /**
     * Returns the element directly to the left of the specified position, or an empty
     * {@link OptionalChar} if the position is on the leftmost edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalChar} is returned for the
     * leftmost column instead of an out-of-bounds exception.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * matrix.valueLeft(0, 1).get();          // returns 'a'
     * matrix.valueLeft(1, 1).get();          // returns 'c'
     *
     * matrix.valueLeft(0, 0).isPresent();    // returns false (leftmost column, no cell to the left)
     * matrix.valueLeft(0, 2);                // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalChar} containing the element at position {@code (rowIndex, columnIndex - 1)},
     *         or empty if {@code columnIndex == 0}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalChar valueLeft(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == 0 ? OptionalChar.empty() : OptionalChar.of(a[rowIndex][columnIndex - 1]);
    }

    /**
     * Returns the element directly to the right of the specified position, or an empty
     * {@link OptionalChar} if the position is on the rightmost edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalChar} is returned for the
     * rightmost column instead of an out-of-bounds exception.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * matrix.valueRight(0, 0).get();         // returns 'b'
     * matrix.valueRight(1, 0).get();         // returns 'd'
     *
     * matrix.valueRight(0, 1).isPresent();   // returns false (rightmost column, no cell to the right)
     * matrix.valueRight(0, 2);               // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalChar} containing the element at position {@code (rowIndex, columnIndex + 1)},
     *         or empty if {@code columnIndex == columnCount - 1}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalChar valueRight(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == columnCount - 1 ? OptionalChar.empty() : OptionalChar.of(a[rowIndex][columnIndex + 1]);
    }

    /**
     * Returns the specified row as a live reference to the underlying {@code char[]} storage.
     *
     * <p><b>&#9888;&#65039; Live view:</b> This method returns the internal array, not a copy. Modifications to the
     * returned array will affect the matrix and vice versa. Use {@link #rowCopy(int)} if you need
     * an independent copy.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * matrix.rowView(0);                      // returns ['a', 'b', 'c']
     * matrix.rowView(1);                      // returns ['d', 'e', 'f']
     *
     * char[] firstRow = matrix.rowView(0);
     * firstRow[0] = 'x';
     * matrix.get(0, 0);                       // returns 'x' (live view is shared)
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
    public char[] rowView(final int rowIndex) throws IndexOutOfBoundsException {
        checkRowIndex(rowIndex);

        return a[rowIndex];
    }

    /**
     * Returns a defensive copy of the specified row as a new {@code char[]}.
     * Changes to the returned array do not affect this matrix and vice versa.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * matrix.rowCopy(0);                      // returns ['a', 'b', 'c']
     * matrix.rowCopy(1);                      // returns ['d', 'e', 'f']
     *
     * char[] firstRow = matrix.rowCopy(0);
     * firstRow[0] = 'x';
     * matrix.get(0, 0);                       // returns 'a' (copy is independent)
     *
     * matrix.rowCopy(-1);                     // throws IndexOutOfBoundsException
     * matrix.rowCopy(2);                      // throws IndexOutOfBoundsException (rowIndex >= rowCount)
     * }</pre>
     *
     * @param rowIndex the index of the row to retrieve (0-based)
     * @return a new char array of length {@code columnCount} containing the values of the specified row
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @see #rowView(int)
     * @see #columnCopy(int)
     */
    @Override
    public char[] rowCopy(final int rowIndex) throws IndexOutOfBoundsException {
        checkRowIndex(rowIndex);

        return a[rowIndex].clone();
    }

    /**
     * Returns a defensive copy of the specified column as a new {@code char[]}.
     *
     * <p>Unlike {@link #rowView(int)}, this method always returns a new array copy since
     * columns are not stored contiguously in memory. Modifications to the returned array
     * will not affect the matrix.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * matrix.columnCopy(0);                   // returns ['a', 'd']
     * matrix.columnCopy(2);                   // returns ['c', 'f']
     *
     * char[] firstColumn = matrix.columnCopy(0);
     * firstColumn[0] = 'x';
     * matrix.get(0, 0);                       // returns 'a' (copy is independent)
     *
     * matrix.columnCopy(-1);                  // throws IndexOutOfBoundsException
     * matrix.columnCopy(3);                   // throws IndexOutOfBoundsException (columnIndex >= columnCount)
     * }</pre>
     *
     * @param columnIndex the index of the column to retrieve (0-based)
     * @return a new char array of length {@code rowCount} containing the values of the specified column
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @see #rowCopy(int)
     * @see #rowView(int)
     */
    @Override
    public char[] columnCopy(final int columnIndex) throws IndexOutOfBoundsException {
        checkColumnIndex(columnIndex);

        final char[] c = new char[rowCount];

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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * matrix.setRow(0, new char[] {'x', 'y', 'z'});
     * matrix.rowView(0);          // returns ['x', 'y', 'z']
     * matrix.rowView(1);          // returns ['d', 'e', 'f'] (unchanged)
     *
     * matrix.setRow(0, new char[] {'x', 'y'});       // throws IllegalArgumentException (length mismatch)
     * matrix.setRow(5, new char[] {'x', 'y', 'z'});  // throws IndexOutOfBoundsException (row out of bounds)
     * }</pre>
     *
     * @param rowIndex the index of the row to set (0-based)
     * @param row the array of values to copy into the row; must be non-{@code null} and of length {@code columnCount}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @throws IllegalArgumentException if {@code row} is {@code null} or if {@code row.length != columnCount}
     */
    public void setRow(final int rowIndex, final char[] row) throws IndexOutOfBoundsException, IllegalArgumentException {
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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * matrix.setColumn(0, new char[] {'x', 'y'});
     * matrix.get(0, 0);           // returns 'x'
     * matrix.get(1, 0);           // returns 'y'
     * // Matrix is now: [['x', 'b', 'c'], ['y', 'e', 'f']]
     *
     * matrix.setColumn(0, new char[] {'x'});       // throws IllegalArgumentException (length mismatch)
     * matrix.setColumn(5, new char[] {'x', 'y'});  // throws IndexOutOfBoundsException (column out of bounds)
     * }</pre>
     *
     * @param columnIndex the index of the column to set (0-based)
     * @param column the array of values to copy into the column; must be non-{@code null} and of length {@code rowCount}
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @throws IllegalArgumentException if {@code column} is {@code null} or if {@code column.length != rowCount}
     */
    public void setColumn(final int columnIndex, final char[] column) throws IndexOutOfBoundsException, IllegalArgumentException {
        checkColumnIndex(columnIndex);
        N.checkArgNotNull(column, cs.column);
        N.checkArgument(column.length == rowCount, MSG_COLUMN_LENGTH_MISMATCH, rowCount, column.length);

        if (rowCount == columnCount) {
            // O(1) aliasing guard: if column aliases backing row a[r], the loop can only overwrite
            // column[columnIndex] (at i == r), so saving and restoring a[columnIndex][columnIndex] suffices.
            final char saved = column[columnIndex];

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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * matrix.updateRow(0, c -> Character.toUpperCase(c));
     * matrix.rowView(0);          // returns ['A', 'B', 'C']
     * matrix.rowView(1);          // returns ['d', 'e', 'f'] (unchanged)
     *
     * matrix.updateRow(0, c -> (char) (c + 1)); // shifts row 0 by +1 -> ['B', 'C', 'D']
     * matrix.updateRow(5, c -> c);              // throws IndexOutOfBoundsException (row out of bounds)
     * matrix.updateRow(0, null);                // throws IllegalArgumentException (operator is null)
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
    public <E extends Exception> void updateRow(final int rowIndex, final Throwables.CharUnaryOperator<E> operator)
            throws IndexOutOfBoundsException, IllegalArgumentException, E {
        checkRowIndex(rowIndex);
        N.checkArgNotNull(operator, cs.operator);

        final char[] row = a[rowIndex];

        for (int i = 0; i < columnCount; i++) {
            row[i] = operator.applyAsChar(row[i]);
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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'A', 'B'}, {'C', 'D'}});
     * matrix.updateColumn(1, c -> Character.toLowerCase(c));
     * matrix.get(0, 1);           // returns 'b'
     * matrix.get(1, 1);           // returns 'd'
     * matrix.get(0, 0);           // returns 'A' (unchanged)
     *
     * matrix.updateColumn(0, c -> (char) (c + 1)); // shifts column 0 by +1
     * matrix.updateColumn(5, c -> c);              // throws IndexOutOfBoundsException (column out of bounds)
     * matrix.updateColumn(0, null);                // throws IllegalArgumentException (operator is null)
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
    public <E extends Exception> void updateColumn(final int columnIndex, final Throwables.CharUnaryOperator<E> operator)
            throws IndexOutOfBoundsException, IllegalArgumentException, E {
        checkColumnIndex(columnIndex);
        N.checkArgNotNull(operator, cs.operator);

        for (int i = 0; i < rowCount; i++) {
            final char[] row = a[i];
            row[columnIndex] = operator.applyAsChar(row[columnIndex]);
        }
    }

    /**
     * Returns a copy of the main diagonal elements (upper-left to lower-right) as an array.
     * Rectangular matrices are supported; the returned length is {@code min(rowCount, columnCount)}.
     *
     * <p>This method extracts the main diagonal elements at positions (0,0), (1,1), (2,2), etc.
     * The returned array is a copy; modifications to it will not affect the matrix.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}, {'g', 'h', 'i'}});
     * matrix.mainDiagonalCopy();   // returns ['a', 'e', 'i']
     *
     * CharMatrix single = CharMatrix.wrap(new char[][] {{'x'}});
     * single.mainDiagonalCopy();   // returns ['x']
     *
     * CharMatrix nonSquare = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * nonSquare.mainDiagonalCopy(); // returns ['a', 'e']
     * }</pre>
     *
     * @return a new char array containing a copy of the main diagonal elements
     */
    @Override
    public char[] mainDiagonalCopy() {
        final int diagonalLength = diagonalLength();
        final char[] res = new char[diagonalLength];

        for (int i = 0; i < diagonalLength; i++) {
            res[i] = a[i][i]; // NOSONAR
        }

        return res;
    }

    /**
     * Sets the elements on the main diagonal (upper-left to lower-right).
     * The diagonal array must have exactly {@code min(rowCount, columnCount)} elements.
     *
     * <p>This method sets the main diagonal elements at positions (0,0), (1,1), (2,2), etc.</p>
     *
     * <p>The supplied array may be one of this matrix's live backing rows (for example a value returned
     * by {@code rowView(k)}): no defensive snapshot is needed because iteration {@code i} writes only
     * {@code (i, i)}, touching {@code rowView(k)} solely at {@code i == k} where {@code rowView(k)[k]}
     * is copied onto itself without disturbing any unread element.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'},
     *                                                 {'d', 'e', 'f'},
     *                                                 {'g', 'h', 'i'}});
     * matrix.setMainDiagonal(new char[] {'x', 'y', 'z'});
     * matrix.mainDiagonalCopy();   // returns ['x', 'y', 'z']
     * matrix.get(0, 1);            // returns 'b' (off-diagonal unchanged)
     *
     * matrix.setMainDiagonal(new char[] {'x', 'y'}); // throws IllegalArgumentException (length mismatch)
     *
     * CharMatrix nonSquare = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * nonSquare.setMainDiagonal(new char[] {'x', 'y'}); // supported for a 2x3 matrix
     * }</pre>
     *
     * @param mainDiagonal the new values; length must equal {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
     */
    @Override
    public void setMainDiagonal(final char[] mainDiagonal) throws IllegalArgumentException {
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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * matrix.updateMainDiagonal(c -> Character.toUpperCase(c));
     * matrix.mainDiagonalCopy();   // returns ['A', 'D']
     * matrix.get(0, 1);            // returns 'b' (off-diagonal unchanged)
     * matrix.get(1, 0);            // returns 'c' (off-diagonal unchanged)
     *
     * matrix.updateMainDiagonal(null);      // throws IllegalArgumentException (operator is null)
     * CharMatrix nonSquare = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * nonSquare.updateMainDiagonal(c -> c); // supported for a rectangular matrix
     * }</pre>
     *
     * @param <E> the type of exception that the operator may throw
     * @param operator the operator to apply to each diagonal element; receives current element value and returns new value
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while transforming a matrix element
     */
    public <E extends Exception> void updateMainDiagonal(final Throwables.CharUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        final int diagonalLength = diagonalLength();

        for (int i = 0; i < diagonalLength; i++) {
            final char[] row = a[i];
            row[i] = operator.applyAsChar(row[i]);
        }
    }

    /**
     * Returns a copy of the anti-diagonal elements (upper-right to lower-left) as an array.
     * Rectangular matrices are supported; the returned length is {@code min(rowCount, columnCount)}.
     *
     * <p>This method extracts the anti-diagonal (secondary diagonal) elements from
     * upper-right toward the lower-left, beginning at {@code (0,columnCount-1)}.
     * The returned array is a copy; modifications to it will not affect the matrix.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'},
     *                                                 {'d', 'e', 'f'},
     *                                                 {'g', 'h', 'i'}});
     * matrix.antiDiagonalCopy();   // returns ['c', 'e', 'g']
     *
     * CharMatrix single = CharMatrix.wrap(new char[][] {{'x'}});
     * single.antiDiagonalCopy();   // returns ['x']
     *
     * CharMatrix nonSquare = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * nonSquare.antiDiagonalCopy(); // returns ['c', 'e']
     * }</pre>
     *
     * @return a new char array containing a copy of the anti-diagonal elements
     */
    @Override
    public char[] antiDiagonalCopy() {
        final int diagonalLength = diagonalLength();
        final char[] res = new char[diagonalLength];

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
     * top-right toward the lower-left, beginning at {@code (0,columnCount-1)}.</p>
     *
     * <p>The supplied array may be one of this matrix's live backing rows (for example a value returned
     * by {@link #rowView(int)}); the values read are still the ones in place when this method was called.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'},
     *                                                 {'d', 'e', 'f'},
     *                                                 {'g', 'h', 'i'}});
     * matrix.setAntiDiagonal(new char[] {'x', 'y', 'z'});
     * matrix.antiDiagonalCopy();   // returns ['x', 'y', 'z']
     * matrix.get(0, 0);            // returns 'a' (off-anti-diagonal unchanged)
     *
     * matrix.setAntiDiagonal(new char[] {'x', 'y'}); // throws IllegalArgumentException (length mismatch)
     *
     * CharMatrix nonSquare = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * nonSquare.setAntiDiagonal(new char[] {'x', 'y'}); // supported for a 2x3 matrix
     * }</pre>
     *
     * @param antiDiagonal the new values; length must equal {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
     */
    @Override
    public void setAntiDiagonal(final char[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);
        final int diagonalLength = diagonalLength();
        N.checkArgument(antiDiagonal.length == diagonalLength, MSG_DIAGONAL_LENGTH_MISMATCH, diagonalLength, antiDiagonal.length);

        if (columnCount == diagonalLength) {
            // O(1) aliasing guard: if antiDiagonal aliases backing row a[r], writing a[r][last - r] can only
            // clobber antiDiagonal[last - r]; reading each symmetric pair (i, j) before writing avoids allocation.
            final int half = diagonalLength >>> 1;

            for (int i = 0, j = diagonalLength - 1; i < half; i++, j--) {
                final char vi = antiDiagonal[i];
                final char vj = antiDiagonal[j];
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
     * Rectangular matrices are supported; exactly {@code min(rowCount, columnCount)} cells are updated.
     *
     * <p>If {@code operator} throws, updates already completed are retained; this method does not
     * roll back changes.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * matrix.updateAntiDiagonal(c -> Character.toUpperCase(c));
     * matrix.antiDiagonalCopy();   // returns ['B', 'C']
     * matrix.get(0, 0);            // returns 'a' (off-anti-diagonal unchanged)
     * matrix.get(1, 1);            // returns 'd' (off-anti-diagonal unchanged)
     *
     * matrix.updateAntiDiagonal(null);      // throws IllegalArgumentException (operator is null)
     * CharMatrix nonSquare = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * nonSquare.updateAntiDiagonal(c -> c); // supported for a rectangular matrix
     * }</pre>
     *
     * @param <E> the type of exception that the operator may throw
     * @param operator the operator to apply to each anti-diagonal element; receives current element value and returns new value
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while transforming a matrix element
     */
    public <E extends Exception> void updateAntiDiagonal(final Throwables.CharUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        final int diagonalLength = diagonalLength();
        final int lastCol = columnCount - 1;

        for (int i = 0; i < diagonalLength; i++) {
            final char[] row = a[i];
            final int col = lastCol - i;
            row[col] = operator.applyAsChar(row[col]);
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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * matrix.updateAll(c -> Character.toUpperCase(c));
     * matrix.rowView(0);          // returns ['A', 'B']
     * matrix.rowView(1);          // returns ['C', 'D']
     *
     * CharMatrix shift = CharMatrix.wrap(new char[][] {{'a', 'b'}});
     * shift.updateAll(c -> (char) (c + 1));
     * shift.rowView(0);           // returns ['b', 'c']
     *
     * CharMatrix.empty().updateAll(c -> c);                                    // no-op on empty matrix (no elements)
     * matrix.updateAll((Throwables.CharUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception that the operator may throw
     * @param operator the operator to apply to each element; receives the current element value
     *             and returns the new value
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while transforming a matrix element
     */
    public <E extends Exception> void updateAll(final Throwables.CharUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Character.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final char[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = operator.applyAsChar(row[j]);
                    }
                }
            });
        } else {
            for (final char[] row : a) {
                for (int j = 0; j < columnCount; j++) {
                    row[j] = operator.applyAsChar(row[j]);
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
     * CharMatrix matrix = CharMatrix.wrap(new char[3][4]);
     * matrix.updateAll((i, j) -> (char)('a' + i * 4 + j));
     * // Result: [['a', 'b', 'c', 'd'],
     * //          ['e', 'f', 'g', 'h'],
     * //          ['i', 'j', 'k', 'l']]
     * matrix.get(0, 0);           // returns 'a'
     * matrix.get(2, 3);           // returns 'l'
     *
     * CharMatrix diag = CharMatrix.wrap(new char[2][2]);
     * diag.updateAll((i, j) -> i == j ? 'X' : '.');
     * diag.rowView(0);            // returns ['X', '.']
     *
     * CharMatrix.empty().updateAll((i, j) -> 'z');                                    // no-op on empty matrix
     * matrix.updateAll((Throwables.IntBiFunction<Character, RuntimeException>) null); // throws IllegalArgumentException
     * matrix.updateAll((i, j) -> (Character) null);                                  // throws NullPointerException (null auto-unboxing)
     * }</pre>
     *
     * @param <E> the type of exception that the mapper may throw
     * @param mapper the function that receives row index and column index (0-based) and returns
     *             the new value for that position; the returned {@code Character} is unboxed, so it
     *             must not be {@code null}
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping matrix coordinates
     * @throws NullPointerException if {@code mapper} returns {@code null} for any position
     */
    public <E extends Exception> void updateAll(final Throwables.IntBiFunction<? extends Character, E> mapper)
            throws IllegalArgumentException, E, NullPointerException {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Character.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final char[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = mapper.apply(i, j);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final char[] row = a[i];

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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'e', 'c'}, {'b', 'f', 'd'}});
     * matrix.replaceIf(c -> c < 'd', 'x');
     * matrix.rowView(0);          // returns ['x', 'e', 'x']
     * matrix.rowView(1);          // returns ['x', 'f', 'd']
     *
     * CharMatrix none = CharMatrix.wrap(new char[][] {{'a', 'b'}});
     * none.replaceIf(c -> c > 'z', '?'); // matches nothing
     * none.rowView(0);                   // returns ['a', 'b'] (unchanged)
     *
     * CharMatrix.empty().replaceIf(c -> true, 'x');                             // no-op on empty matrix
     * matrix.replaceIf((Throwables.CharPredicate<RuntimeException>) null, 'x'); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception that the predicate may throw
     * @param predicate the condition to test each element; elements for which this returns
     *                  {@code true} will be replaced
     * @param newValue the value to use for replacing matching elements
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a matrix element
     */
    public <E extends Exception> void replaceIf(final Throwables.CharPredicate<E> predicate, final char newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Character.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final char[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        if (predicate.test(row[j])) {
                            row[j] = newValue;
                        }
                    }
                }
            });
        } else {
            for (final char[] row : a) {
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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'},
     *                                                 {'d', 'e', 'f'},
     *                                                 {'g', 'h', 'i'}});
     * matrix.replaceIf((i, j) -> i == j, 'X');   // replace main diagonal positions
     * matrix.rowView(0);                         // returns ['X', 'b', 'c']
     * matrix.rowView(2);                         // returns ['g', 'h', 'X']
     *
     * CharMatrix firstCol = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * firstCol.replaceIf((i, j) -> j == 0, '*'); // replace first column
     * firstCol.rowView(0);                       // returns ['*', 'b']
     *
     * CharMatrix.empty().replaceIf((i, j) -> true, 'x');                         // no-op on empty matrix
     * matrix.replaceIf((Throwables.IntBiPredicate<RuntimeException>) null, 'x'); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception that the predicate may throw
     * @param predicate the condition that tests row index and column index (0-based); elements
     *                  at positions for which this returns {@code true} will be replaced
     * @param newValue the value to use for replacing matching elements
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing matrix coordinates
     */
    public <E extends Exception> void replaceIf(final Throwables.IntBiPredicate<E> predicate, final char newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Character.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final char[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        if (predicate.test(i, j)) {
                            row[j] = newValue;
                        }
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final char[] row = a[i];

                for (int j = 0; j < columnCount; j++) {
                    if (predicate.test(i, j)) {
                        row[j] = newValue;
                    }
                }
            }
        }
    }

    /**
     * Creates a new {@code CharMatrix} by applying a transformation function to each element.
     * The original matrix is not modified; a new matrix with transformed values is returned.
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When this operation is not parallelized, elements are processed in row-major order; when it is
     * parallelized, the encounter order is unspecified.
     * If {@code mapper} throws, sequential traversal stops at the failing call; during parallel execution,
     * other callbacks may already be running when a failure occurs.
     * This is the non-mutating counterpart to {@link #updateAll(Throwables.CharUnaryOperator)}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * CharMatrix upper = matrix.map(c -> Character.toUpperCase(c));
     * upper.rowView(0);           // returns ['A', 'B']
     * matrix.get(0, 0);           // returns 'a' (original unchanged)
     *
     * CharMatrix shift = matrix.map(c -> (char) (c + 1));
     * shift.rowView(0);           // returns ['b', 'c']
     *
     * CharMatrix.empty().map(c -> c).isEmpty(); // returns true
     * }</pre>
     *
     * @param <E> the type of exception that the function may throw
     * @param mapper the function to apply to each element; receives the current element value
     *             and returns the transformed value
     * @return a new {@code CharMatrix} with transformed values (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if this matrix is {@code 0 x 0}
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping a matrix element
     * @see #updateAll(Throwables.CharUnaryOperator)
     */
    public <E extends Exception> CharMatrix map(final Throwables.CharUnaryOperator<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_CHAR_MATRIX : wrapResult(new char[rowCount][columnCount], columnCount);
        }

        final char[][] result = new char[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Character.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final char[] row = a[i];
                    final char[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsChar(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final char[] row = a[i];
                final char[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = mapper.applyAsChar(row[j]);
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Creates a new {@link Matrix} by applying a function that converts char values to objects of type {@code R}.
     *
     * <p>This operation may be executed in parallel for better performance on large matrices. If parallelized, the supplied function must be thread-safe.
     * When this operation is not parallelized, elements are processed in row-major order; when it is
     * parallelized, the encounter order is unspecified.
     * If {@code mapper} throws, sequential traversal stops at the failing call; during parallel execution,
     * other callbacks may already be running when a failure occurs.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * Matrix<String> stringMatrix = matrix.mapToObj(c -> String.valueOf(c), String.class);
     * stringMatrix.get(0, 0);     // returns "a"
     * stringMatrix.get(1, 1);     // returns "d"
     *
     * Matrix<Integer> codeUnits = matrix.mapToObj(c -> (int) c, Integer.class);
     * codeUnits.get(0, 0);        // returns 97
     * codeUnits.get(1, 1);        // returns 100
     *
     * CharMatrix.empty().mapToObj(c -> "" + c, String.class).isEmpty(); // returns true
     * }</pre>
     *
     * @param <R> the element type of the resulting matrix
     * @param <E> the type of exception that the function may throw
     * @param mapper the function to convert char values to type {@code R}
     * @param targetElementType the {@code Class} object for type {@code R} (used to allocate the
     *        {@code R[][]} backing array; primitive scalar classes such as {@code int.class} are
     *        normalized to their wrapper classes); must not be {@code null} or {@code void.class}
     * @return a new {@link Matrix Matrix&lt;R&gt;} containing the mapped values (preserving {@code 0 x N} and {@code N x 0} shapes)
     * @throws IllegalArgumentException if {@code mapper} or {@code targetElementType} is {@code null},
     *         or if {@code targetElementType} is {@code void.class} or an array type with 254 or more dimensions
     * @throws E if {@code mapper} throws while mapping a matrix element
     * @throws ArrayStoreException if a mapped value cannot be stored in an array of {@code targetElementType}
     *         (or its wrapper type for a primitive class)
     */
    public <R, E extends Exception> Matrix<R> mapToObj(final Throwables.CharFunction<? extends R, E> mapper, final Class<R> targetElementType)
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
                    final char[] row = a[i];
                    final R[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.apply(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final char[] row = a[i];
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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * matrix.fill('x');
     * matrix.rowView(0);          // returns ['x', 'x']
     * matrix.rowView(1);          // returns ['x', 'x']
     *
     * CharMatrix single = CharMatrix.wrap(new char[][] {{'a'}});
     * single.fill('z');
     * single.get(0, 0);           // returns 'z'
     *
     * CharMatrix.empty().fill('x'); // no-op on an empty matrix
     * }</pre>
     *
     * @param value the value to fill the matrix with
     */
    public void fill(final char value) {
        if (isEmpty()) {
            return;
        }

        for (final char[] row : a) {
            java.util.Arrays.fill(row, value);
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
     * CharMatrix matrix = CharMatrix.wrap(new char[3][3]);
     * matrix.copyFrom(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * // Top-left 2x2 region is copied; the rest keeps the null character (char) 0:
     * //   [['a', 'b', (char) 0], ['c', 'd', (char) 0], [(char) 0, (char) 0, (char) 0]]
     * matrix.get(0, 0);           // returns 'a'
     * matrix.get(1, 1);           // returns 'd'
     *
     * // A source larger than the matrix is silently truncated to fit.
     * CharMatrix small = CharMatrix.wrap(new char[1][1]);
     * small.copyFrom(new char[][] {{'x', 'y'}, {'z', 'w'}});
     * small.get(0, 0);            // returns 'x' (only the top-left cell that fits is copied)
     *
     * matrix.copyFrom((char[][]) null); // throws IllegalArgumentException (null source)
     * }</pre>
     *
     * @param source the two-dimensional array to copy values from; must not be {@code null}
     * @throws IllegalArgumentException if {@code source} is {@code null}
     * @see #copyFrom(int, int, char[][])
     */
    public void copyFrom(final char[][] source) throws IllegalArgumentException {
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
     * CharMatrix matrix = CharMatrix.wrap(new char[3][3]);
     * matrix.copyFrom(1, 1, new char[][] {{'a', 'b'}, {'c', 'd'}});
     * // Result; cells outside the copied region keep the null character (char) 0:
     * //   [[(char) 0, (char) 0, (char) 0], [(char) 0, 'a', 'b'], [(char) 0, 'c', 'd']]
     * matrix.get(1, 1);           // returns 'a'
     * matrix.get(2, 2);           // returns 'd'
     *
     * // A source that overruns the bounds from the start position is clipped.
     * CharMatrix clip = CharMatrix.wrap(new char[2][2]);
     * clip.copyFrom(1, 1, new char[][] {{'x', 'y'}, {'z', 'w'}});
     * clip.get(1, 1);             // returns 'x' (only the in-bounds top-left cell is copied)
     *
     * matrix.copyFrom(0, 0, (char[][]) null); // throws IllegalArgumentException (null source)
     * }</pre>
     *
     * @param destRowIndex the target row index in this matrix (0-based, must satisfy {@code 0 <= destRowIndex <= rowCount})
     * @param destColumnIndex the target column index in this matrix (0-based, must satisfy {@code 0 <= destColumnIndex <= columnCount})
     * @param source the source array to copy values from; must not be {@code null}
     * @throws IndexOutOfBoundsException if {@code destRowIndex < 0} or {@code destRowIndex > rowCount},
     *         or if {@code destColumnIndex < 0} or {@code destColumnIndex > columnCount}
     * @throws IllegalArgumentException if {@code source} is {@code null}
     */
    public void copyFrom(final int destRowIndex, final int destColumnIndex, final char[][] source) throws IndexOutOfBoundsException, IllegalArgumentException {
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

        final char[][] sourceSnapshot = snapshotRowsIfBackingRows(source, destRowIndex, destColumnIndex);
        final int maxCopyCols = columnCount - destColumnIndex;

        for (int i = 0, minLen = Math.min(rowCount - destRowIndex, sourceSnapshot.length); i < minLen; i++) {
            final char[] srcRow = sourceSnapshot[i];

            if (srcRow != null) {
                final int copyLen = Math.min(srcRow.length, maxCopyCols);
                final char[] dstRow = a[i + destRowIndex];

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
     * CharMatrix original = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * CharMatrix copy = original.copy();
     * copy.equals(original);      // returns true (same content)
     *
     * copy.set(0, 0, 'x');        // mutating the copy ...
     * original.get(0, 0);         // returns 'a' (... does not affect the original)
     *
     * CharMatrix.empty().copy().isEmpty(); // returns true
     * }</pre>
     *
     * @return a copy of this matrix with full independence guarantee, or the shared {@link #empty()} instance
     *         if this matrix is {@code 0 x 0} (it has no cells to share)
     */
    @Override
    public CharMatrix copy() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_CHAR_MATRIX;
        }

        final char[][] c = new char[rowCount][];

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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}, {'e', 'f'}});
     * CharMatrix subset = matrix.copyRows(1, 3);
     * subset.rowCount();          // returns 2
     * subset.rowView(0);          // returns ['c', 'd'] -> {{'c', 'd'}, {'e', 'f'}}
     *
     * matrix.copyRows(1, 1).rowCount(); // returns 0 (empty range)
     *
     * matrix.copyRows(-1, 2);           // throws IndexOutOfBoundsException (fromRowIndex < 0)
     * matrix.copyRows(0, 5);            // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @return a new {@code CharMatrix} containing the specified rows (preserving {@code 0 x columnCount}
     *         for an empty range when {@code columnCount > 0}), or the shared {@link #empty()} singleton
     *         if the result is {@code 0 x 0}
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     */
    @Override
    public CharMatrix copyRows(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        final int newRowCount = toRowIndex - fromRowIndex;

        if (newRowCount == 0 && columnCount == 0) {
            return EMPTY_CHAR_MATRIX;
        }

        final char[][] c = new char[newRowCount][];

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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}, {'g', 'h', 'i'}});
     * CharMatrix submatrix = matrix.copyRegion(0, 2, 1, 3);
     * submatrix.get(0, 0);                    // returns 'b'
     * submatrix.get(1, 1);                    // returns 'f' -> {{'b', 'c'}, {'e', 'f'}}
     *
     * matrix.copyRegion(0, 1, 0, 1).get(0, 0);     // returns 'a' (single-cell submatrix)
     *
     * matrix.copyRegion(0, 2, 1, 5);               // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * matrix.copyRegion(-1, 2, 0, 2);              // throws IndexOutOfBoundsException (fromRowIndex < 0)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a new {@code CharMatrix} containing the specified submatrix (preserving {@code 0 x N}
     *         and {@code N x 0} shapes for empty ranges), or the shared {@link #empty()} singleton
     *         if the result is {@code 0 x 0}
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         {@code fromRowIndex > toRowIndex}, {@code fromColumnIndex < 0},
     *         {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     */
    @Override
    public CharMatrix copyRegion(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex)
            throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        final int newRowCount = toRowIndex - fromRowIndex;
        final int newColumnCount = toColumnIndex - fromColumnIndex;

        if (newRowCount == 0 && newColumnCount == 0) {
            return EMPTY_CHAR_MATRIX;
        }

        if (newRowCount == 0) {
            return wrapResult(new char[0][], newColumnCount);
        }

        final char[][] c = new char[newRowCount][];

        if (fromColumnIndex == 0 && toColumnIndex == columnCount) {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                c[i - fromRowIndex] = a[i].clone();
            }
        } else if (newColumnCount == 0) {
            for (int i = 0; i < newRowCount; i++) {
                c[i] = new char[0];
            }
        } else {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final char[] row = new char[newColumnCount];
                System.arraycopy(a[i], fromColumnIndex, row, 0, newColumnCount);
                c[i - fromRowIndex] = row;
            }
        }

        return wrapResult(c, newColumnCount);
    }

    /**
     * Returns a new matrix whose dimensions are exactly {@code newRowCount × newColumnCount},
     * anchored at the top-left corner of this matrix. New cells are filled with {@code (char) 0}.
     *
     * <ul>
     *   <li><b>If a dimension shrinks</b> — elements beyond the new boundary are discarded
     *       (excess rows removed from the bottom, excess columns removed from the right).</li>
     *   <li><b>If a dimension grows</b> — new cells are filled with {@code (char) 0}.</li>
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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}, {'g', 'h', 'i'}});
     *
     * // Grow: both dimensions larger — new cells filled with (char) 0
     * CharMatrix grown = matrix.resize(4, 4);
     * // Result: [['a', 'b', 'c', (char) 0],
     * //          ['d', 'e', 'f', (char) 0],
     * //          ['g', 'h', 'i', (char) 0],
     * //          [(char) 0, (char) 0, (char) 0, (char) 0]]
     *
     * // Truncate: both dimensions smaller — bottom rows and right columns discarded
     * CharMatrix truncated = matrix.resize(2, 2);
     * // Result: [['a', 'b'],
     * //          ['d', 'e']]
     *
     * // Mixed: grow rows, truncate columns
     * CharMatrix mixed = matrix.resize(4, 2);
     * // Result: [['a', 'b'],
     * //          ['d', 'e'],
     * //          ['g', 'h'],
     * //          [(char) 0, (char) 0]]
     *
     * matrix.resize(0, 0).isEmpty(); // returns true
     * matrix.resize(-1, 4);          // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the row count of the returned matrix; must be {@code >= 0}
     * @param newColumnCount the column count of the returned matrix; must be {@code >= 0}
     * @return a new {@code CharMatrix} with the specified dimensions (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if both dimensions are zero
     * @throws IllegalArgumentException if {@code newRowCount} or {@code newColumnCount} is negative
     * @see #resize(int, int, char)
     * @see #pad(int, int, int, int)
     */
    @Override
    public CharMatrix resize(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        return resize(newRowCount, newColumnCount, CHAR_0);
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
     * <p><b>Comparison with {@link #pad(int, int, int, int, char)}:</b>
     * {@code resize} takes <em>absolute</em> target dimensions and may truncate existing content.
     * {@code pad} takes <em>relative</em> padding amounts per edge and <em>never truncates</em>.
     * Use {@code pad} when the entire original content must be preserved.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}, {'g', 'h', 'i'}});
     *
     * // Grow: fill new cells with 'x'
     * CharMatrix grown = matrix.resize(4, 4, 'x');
     * // Result: [['a', 'b', 'c', 'x'],
     * //          ['d', 'e', 'f', 'x'],
     * //          ['g', 'h', 'i', 'x'],
     * //          ['x', 'x', 'x', 'x']]
     *
     * // Truncate: defaultValue is ignored when shrinking
     * CharMatrix truncated = matrix.resize(2, 2, 'x');
     * // Result: [['a', 'b'],
     * //          ['d', 'e']]
     *
     * matrix.resize(0, 0, 'x').isEmpty(); // returns true
     * matrix.resize(3, -1, 'x');          // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the row count of the returned matrix; must be {@code >= 0}
     * @param newColumnCount the column count of the returned matrix; must be {@code >= 0}
     * @param defaultValue the value used to fill cells that are added when a dimension grows;
     *        ignored when neither dimension grows
     * @return a new {@code CharMatrix} with the specified dimensions (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if both dimensions are zero
     * @throws IllegalArgumentException if {@code newRowCount} or {@code newColumnCount} is negative
     * @see #resize(int, int)
     * @see #pad(int, int, int, int, char)
     */
    public CharMatrix resize(final int newRowCount, final int newColumnCount, final char defaultValue) throws IllegalArgumentException {
        N.checkArgument(newRowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newRowCount, newRowCount);
        N.checkArgument(newColumnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newColumnCount, newColumnCount);

        if (newRowCount <= rowCount && newColumnCount <= columnCount) {
            return copyRegion(0, newRowCount, 0, newColumnCount);
        }

        if (newRowCount == 0) {
            return wrapResult(new char[0][], newColumnCount);
        }

        if (newColumnCount == 0) {
            return wrapResult(new char[newRowCount][0], 0);
        }

        final boolean fillDefaultValue = defaultValue != CHAR_0;
        final char[][] b = new char[newRowCount][];
        final int existingRows = Math.min(rowCount, newRowCount);
        final int copyCols = Math.min(columnCount, newColumnCount);
        final boolean fillTrailingCols = fillDefaultValue && copyCols < newColumnCount;

        for (int i = 0; i < existingRows; i++) {
            final char[] dstRow = java.util.Arrays.copyOf(a[i], newColumnCount);

            if (fillTrailingCols) {
                java.util.Arrays.fill(dstRow, copyCols, newColumnCount, defaultValue);
            }

            b[i] = dstRow;
        }

        for (int i = existingRows; i < newRowCount; i++) {
            final char[] dstRow = new char[newColumnCount];

            if (fillDefaultValue) {
                java.util.Arrays.fill(dstRow, defaultValue);
            }

            b[i] = dstRow;
        }

        return wrapResult(b, newColumnCount);
    }

    /**
     * Returns a new matrix formed by surrounding this matrix with padding on all four edges.
     * New cells are filled with {@code (char) 0}.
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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     *
     * // Uniform 1-cell border of (char) 0
     * CharMatrix bordered = matrix.pad(1, 1, 1, 1);
     * // Result: [[(char) 0, (char) 0, (char) 0, (char) 0],
     * //          [(char) 0, 'a',      'b',      (char) 0],
     * //          [(char) 0, 'c',      'd',      (char) 0],
     * //          [(char) 0, (char) 0, (char) 0, (char) 0]]
     *
     * // Asymmetric: 2 columns on the left only, no row padding
     * CharMatrix shifted = matrix.pad(0, 0, 2, 0);
     * // Result: [[(char) 0, (char) 0, 'a', 'b'],
     * //          [(char) 0, (char) 0, 'c', 'd']]
     *
     * matrix.pad(0, 0, 0, 0).equals(matrix); // returns true (no padding -> equal copy)
     * matrix.pad(-1, 0, 0, 0);               // throws IllegalArgumentException (negative padding)
     * }</pre>
     *
     * @param padTop number of padding rows to add above the original matrix; must be {@code >= 0}
     * @param padBottom number of padding rows to add below the original matrix; must be {@code >= 0}
     * @param padLeft number of padding columns to add to the left of the original matrix; must be {@code >= 0}
     * @param padRight number of padding columns to add to the right of the original matrix; must be {@code >= 0}
     * @return a new {@code CharMatrix} with dimensions {@code (padTop + rowCount + padBottom) × (padLeft + columnCount + padRight)}
     *         (preserving {@code 0 x N} and {@code N x 0} shapes), or the shared {@link #empty()} instance if the result is {@code 0 x 0}
     * @throws IllegalArgumentException if any padding parameter is negative or a resulting dimension overflows {@code int}
     * @see #pad(int, int, int, int, char)
     * @see #resize(int, int)
     */
    @Override
    public CharMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight) throws IllegalArgumentException {
        return pad(padTop, padBottom, padLeft, padRight, CHAR_0);
    }

    /**
     * Returns a new matrix formed by surrounding this matrix with padding on all four edges.
     * New cells are filled with {@code defaultValue}.
     *
     * <p>Unlike {@link #resize(int, int, char)}, this method <b>never truncates</b>: the entire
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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     *
     * // Uniform 1-cell border filled with 'x'
     * CharMatrix bordered = matrix.pad(1, 1, 1, 1, 'x');
     * // Result: [['x', 'x', 'x', 'x'],
     * //          ['x', 'a', 'b', 'x'],
     * //          ['x', 'c', 'd', 'x'],
     * //          ['x', 'x', 'x', 'x']]
     *
     * // Asymmetric: 2 columns on the left only, no row padding
     * CharMatrix shifted = matrix.pad(0, 0, 2, 0, ' ');
     * // Result: [[' ', ' ', 'a', 'b'],
     * //          [' ', ' ', 'c', 'd']]
     *
     * matrix.pad(0, 0, 0, 0, 'x').equals(matrix); // returns true (no padding -> equal copy)
     * matrix.pad(0, -1, 0, 0, 'x');               // throws IllegalArgumentException (negative padding)
     * }</pre>
     *
     * @param padTop number of padding rows to add above the original matrix; must be {@code >= 0}
     * @param padBottom number of padding rows to add below the original matrix; must be {@code >= 0}
     * @param padLeft number of padding columns to add to the left of the original matrix; must be {@code >= 0}
     * @param padRight number of padding columns to add to the right of the original matrix; must be {@code >= 0}
     * @param defaultValue the value to fill all new padding cells with
     * @return a new {@code CharMatrix} with dimensions {@code (padTop + rowCount + padBottom) × (padLeft + columnCount + padRight)}
     *         (preserving {@code 0 x N} and {@code N x 0} shapes), or the shared {@link #empty()} instance if the result is {@code 0 x 0}
     * @throws IllegalArgumentException if any padding parameter is negative or a resulting dimension overflows {@code int}
     * @see #pad(int, int, int, int)
     * @see #resize(int, int, char)
     */
    public CharMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight, final char defaultValue)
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
        final char[][] b = new char[newRowCount][newColumnCount];

        if (newRowCount == 0 || newColumnCount == 0) {
            return wrapResult(b, newColumnCount);
        }

        final boolean fillDefaultValue = defaultValue != CHAR_0;
        final int bottomStart = padTop + rowCount;

        if (fillDefaultValue) {
            for (int i = 0; i < padTop; i++) {
                java.util.Arrays.fill(b[i], defaultValue);
            }
        }

        if (columnCount > 0 || fillDefaultValue) {
            for (int i = 0; i < rowCount; i++) {
                final char[] dstRow = b[padTop + i];

                if (columnCount > 0) {
                    System.arraycopy(a[i], 0, dstRow, padLeft, columnCount);
                }

                if (fillDefaultValue) {
                    if (padLeft > 0) {
                        java.util.Arrays.fill(dstRow, 0, padLeft, defaultValue);
                    }

                    if (padRight > 0) {
                        java.util.Arrays.fill(dstRow, padLeft + columnCount, newColumnCount, defaultValue);
                    }
                }
            }
        }

        if (fillDefaultValue) {
            for (int i = bottomStart; i < newRowCount; i++) {
                java.util.Arrays.fill(b[i], defaultValue);
            }
        }

        return wrapResult(b, newColumnCount);
    }

    /**
     * Reverses the order of elements in each row horizontally (in-place).
     * This modifies the matrix directly. Each row is reversed independently.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * matrix.flipHorizontallyInPlace();
     * matrix.rowView(0);          // returns ['c', 'b', 'a']
     * matrix.rowView(1);          // returns ['f', 'e', 'd']
     *
     * CharMatrix single = CharMatrix.wrap(new char[][] {{'x'}});
     * single.flipHorizontallyInPlace();
     * single.get(0, 0);           // returns 'x' (single column unchanged)
     *
     * CharMatrix.empty().flipHorizontallyInPlace(); // no-op on an empty matrix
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

        for (final char[] row : a) {
            N.reverse(row);
        }
    }

    /**
     * Reverses the order of rows in the matrix (vertical flip in-place).
     * This modifies the matrix directly. The first row becomes the last, second becomes second-to-last, etc.
     * Row references are swapped rather than copying element contents, so existing {@link #rowView(int)}
     * references retain their original values and now correspond to the reflected row indices.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}, {'e', 'f'}});
     * matrix.flipVerticallyInPlace();
     * matrix.rowView(0);          // returns ['e', 'f']
     * matrix.rowView(2);          // returns ['a', 'b']
     *
     * CharMatrix single = CharMatrix.wrap(new char[][] {{'x', 'y'}});
     * single.flipVerticallyInPlace();
     * single.rowView(0);          // returns ['x', 'y'] (single row unchanged)
     *
     * CharMatrix.empty().flipVerticallyInPlace(); // no-op on an empty matrix
     * }</pre>
     *
     * @see #flipVertically()
     * @see #flipHorizontallyInPlace()
     */
    @Override
    public void flipVerticallyInPlace() {
        for (int l = 0, h = rowCount - 1; l < h; l++, h--) {
            final char[] tmp = a[l];
            a[l] = a[h];
            a[h] = tmp;
        }
    }

    /**
     * Creates a new matrix that is horizontally flipped (each row reversed).
     * The original matrix is not modified. This is equivalent to reversing each row.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}});
     * CharMatrix flipped = matrix.flipHorizontally();
     * flipped.rowView(0);         // returns ['c', 'b', 'a']
     * matrix.rowView(0);          // returns ['a', 'b', 'c'] (original unchanged)
     *
     * CharMatrix multi = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * multi.flipHorizontally().rowView(1); // returns ['d', 'c']
     *
     * CharMatrix.empty().flipHorizontally().isEmpty(); // returns true
     * }</pre>
     *
     * @return a new {@code CharMatrix} with each row reversed (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if this matrix is {@code 0 x 0}
     * @see #flipHorizontallyInPlace()
     * @see #flipVertically()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public CharMatrix flipHorizontally() {
        if (columnCount < 2) {
            return copy();
        }

        if (rowCount == 0) {
            return wrapResult(new char[0][], columnCount);
        }

        final char[][] c = new char[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final char[] srcRow = a[i];
            final char[] dstRow = new char[columnCount];

            for (int j = 0, k = columnCount - 1; j < columnCount; j++, k--) {
                dstRow[j] = srcRow[k];
            }

            c[i] = dstRow;
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Returns a new matrix that is a vertical flip of this matrix (rows in reversed order).
     * The original matrix is not modified. The first row becomes the last row, etc.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}, {'e', 'f'}});
     * CharMatrix flipped = matrix.flipVertically();
     * flipped.rowView(0);         // returns ['e', 'f']
     * flipped.rowView(2);         // returns ['a', 'b']
     * matrix.rowView(0);          // returns ['a', 'b'] (original unchanged)
     *
     * CharMatrix.empty().flipVertically().isEmpty(); // returns true
     * }</pre>
     *
     * @return a new {@code CharMatrix} with rows reversed (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if this matrix is {@code 0 x 0}
     * @see #flipVerticallyInPlace()
     * @see #flipHorizontally()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public CharMatrix flipVertically() {
        if (rowCount == 0) {
            return columnCount == 0 ? EMPTY_CHAR_MATRIX : wrapResult(new char[0][], columnCount);
        }

        final char[][] c = new char[rowCount][];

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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * CharMatrix rotated = matrix.rotate90();
     * rotated.rowView(0);         // returns ['c', 'a']
     * rotated.rowView(1);         // returns ['d', 'b']
     *
     * // Non-square: a 2x3 matrix rotates to 3x2.
     * CharMatrix wide = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * wide.rotate90().rowView(0); // returns ['d', 'a']
     *
     * CharMatrix.empty().rotate90().isEmpty(); // returns true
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
    public CharMatrix rotate90() {
        if (columnCount == 0) {
            return rowCount == 0 ? EMPTY_CHAR_MATRIX : wrapResult(new char[0][], rowCount);
        }

        final char[][] c = new char[columnCount][rowCount];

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
                            final char[] dstRow = c[i];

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
                            final char[] dstRow = c[i];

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
                final char[] srcRow = a[rowCount - j - 1];

                for (int i = 0; i < columnCount; i++) {
                    c[i][j] = srcRow[i];
                }
            }
        } else {
            for (int i = 0; i < columnCount; i++) {
                final char[] dstRow = c[i];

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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * CharMatrix rotated = matrix.rotate180();
     * rotated.rowView(0);         // returns ['d', 'c']
     * rotated.rowView(1);         // returns ['b', 'a']
     *
     * CharMatrix wide = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * wide.rotate180().rowView(0); // returns ['f', 'e', 'd']
     *
     * CharMatrix.empty().rotate180().isEmpty(); // returns true
     * }</pre>
     *
     * @return a new matrix rotated 180 degrees (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if this matrix is {@code 0 x 0}
     * @see #rotate90()
     * @see #rotate270()
     */
    @Override
    public CharMatrix rotate180() {
        if (rowCount == 0) {
            return columnCount == 0 ? EMPTY_CHAR_MATRIX : wrapResult(new char[0][], columnCount);
        }

        final char[][] c = new char[rowCount][];

        if (columnCount < 2) {
            for (int i = 0; i < rowCount; i++) {
                c[i] = a[rowCount - i - 1].clone();
            }
        } else {
            for (int i = 0; i < rowCount; i++) {
                final char[] srcRow = a[rowCount - i - 1];
                final char[] dstRow = new char[columnCount];

                for (int j = 0, k = columnCount - 1; j < columnCount; j++, k--) {
                    dstRow[j] = srcRow[k];
                }

                c[i] = dstRow;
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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * CharMatrix rotated = matrix.rotate270();
     * rotated.rowView(0);         // returns ['b', 'd']
     * rotated.rowView(1);         // returns ['a', 'c']
     *
     * CharMatrix wide = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * wide.rotate270().rowView(0); // returns ['c', 'f']
     *
     * CharMatrix.empty().rotate270().isEmpty(); // returns true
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
    public CharMatrix rotate270() {
        if (columnCount == 0) {
            return rowCount == 0 ? EMPTY_CHAR_MATRIX : wrapResult(new char[0][], rowCount);
        }

        final char[][] c = new char[columnCount][rowCount];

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
                            final char[] dstRow = c[i];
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
                            final char[] dstRow = c[i];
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
                final char[] srcRow = a[j];

                for (int i = 0; i < columnCount; i++) {
                    c[i][j] = srcRow[columnCount - i - 1];
                }
            }
        } else {
            for (int i = 0; i < columnCount; i++) {
                final char[] dstRow = c[i];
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
     * Creates a new matrix; the original matrix is not modified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * // Original:  Transposed:
     * // a b c      a d
     * // d e f      b e
     * //            c f
     *
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * CharMatrix transposed = matrix.transpose();   // 2x3 becomes 3x2
     * transposed.rowCount();                        // returns 3
     * transposed.rowView(0);                        // returns ['a', 'd']
     * transposed.rowView(2);                        // returns ['c', 'f']
     *
     * // An N x 0 matrix transposes to 0 x N: no elements, but the column count survives.
     * CharMatrix.empty().transpose().isEmpty();               // returns true
     * CharMatrix.wrap(new char[2][0]).transpose().isEmpty();  // returns true (no elements)
     * CharMatrix.wrap(new char[2][0]).transpose().columnCount(); // returns 2
     * }</pre>
     *
     * @return a new matrix with dimensions {@code columnCount x rowCount}; an {@code N x 0} matrix
     *         becomes {@code 0 x N}, a {@code 0 x N} matrix becomes {@code N x 0}, and a {@code 0 x 0}
     *         matrix returns the shared {@link #empty()} instance
     */
    @Override
    public CharMatrix transpose() {
        if (columnCount == 0) {
            return rowCount == 0 ? EMPTY_CHAR_MATRIX : wrapResult(new char[0][], rowCount);
        }

        final char[][] c = new char[columnCount][rowCount];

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
                            final char[] dstRow = c[i];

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
                            final char[] dstRow = c[i];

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
                final char[] srcRow = a[j];

                for (int i = 0; i < columnCount; i++) {
                    c[i][j] = srcRow[i];
                }
            }
        } else {
            for (int i = 0; i < columnCount; i++) {
                final char[] dstRow = c[i];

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
     * Any extra trailing cells in the new shape are filled with {@code (char) 0}.
     * The original matrix is not modified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * CharMatrix reshaped = matrix.reshapeAndPad(3, 2);
     * reshaped.rowView(0);                    // returns ['a', 'b'] -> {{'a', 'b'}, {'c', 'd'}, {'e', 'f'}}
     * reshaped.get(2, 1);                     // returns 'f'
     *
     * CharMatrix extended = matrix.reshapeAndPad(2, 4);
     * extended.get(1, 2);                     // returns (char) 0 (extra trailing cell) -> [['a','b','c','d'],['e','f',(char) 0,(char) 0]]
     *
     * matrix.reshapeAndPad(0, 0);                   // throws IllegalArgumentException (too small for 6 elements)
     * matrix.reshapeAndPad(-1, 6);                  // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the number of rows in the reshaped matrix; must be {@code >= 0}
     * @param newColumnCount the number of columns in the reshaped matrix; must be {@code >= 0}
     * @return a new {@code CharMatrix} with the specified dimensions (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if both dimensions are zero
     * @throws IllegalArgumentException if {@code newRowCount} or {@code newColumnCount} is negative, or if the new shape is too small
     *         to hold every existing element
     */
    @Override
    public CharMatrix reshapeAndPad(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        N.checkArgument(newRowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newRowCount, newRowCount);
        N.checkArgument(newColumnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newColumnCount, newColumnCount);
        N.checkArgument((long) newRowCount * newColumnCount >= elementCount, "New shape [{}x{}={}] is too small to hold all {} elements", newRowCount,
                newColumnCount, (long) newRowCount * newColumnCount, elementCount);

        if (newRowCount == rowCount && newColumnCount == columnCount) {
            return copy();
        }

        if (newRowCount == 0 && newColumnCount == 0) {
            return EMPTY_CHAR_MATRIX;
        }

        if (newRowCount == 0 || newColumnCount == 0 || isEmpty()) {
            return wrapResult(new char[newRowCount][newColumnCount], newColumnCount);
        }

        if (newColumnCount == columnCount) {
            final char[][] c = new char[newRowCount][];

            for (int i = 0; i < rowCount; i++) {
                c[i] = a[i].clone();
            }

            for (int i = rowCount; i < newRowCount; i++) {
                c[i] = new char[columnCount];
            }

            return wrapResult(c, columnCount);
        }

        final char[][] c = new char[newRowCount][newColumnCount];
        final int rowLen = (int) Math.min(newRowCount, ceilDiv(elementCount, newColumnCount));

        if (rowCount == 1) {
            final char[] srcRow0 = a[0];

            for (int i = 0; i < rowLen; i++) {
                System.arraycopy(srcRow0, i * newColumnCount, c[i], 0, (int) Math.min(newColumnCount, elementCount - (long) i * newColumnCount));
            }
        } else {
            // Both sides advance in row-major order, so the relayout is a sequence of
            // contiguous-run copies tracked by a (srcRow, srcColumn) cursor.
            int srcRow = 0;
            int srcColumn = 0;
            char[] src = a[0];

            for (int i = 0; i < rowLen; i++) {
                final char[] dstRow = c[i];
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
     * Repeats each element in both row and column directions.
     * Each element is repeated rowRepeats times vertically and columnRepeats times horizontally.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}});
     * CharMatrix repeated = matrix.repeatElements(2, 3);
     * repeated.rowView(0);        // returns ['a', 'a', 'a', 'b', 'b', 'b']
     * repeated.rowView(1);        // returns ['a', 'a', 'a', 'b', 'b', 'b']
     *
     * matrix.repeatElements(1, 1).rowView(0); // returns ['a', 'b'] (1x1 repeat is a copy)
     * matrix.repeatElements(0, 1);            // throws IllegalArgumentException (repeats must be positive)
     * }</pre>
     *
     * @param rowRepeats the number of times to repeat each element vertically (down the row axis);
     *        must be {@code > 0}
     * @param columnRepeats the number of times to repeat each element horizontally (across the column axis);
     *        must be {@code > 0}
     * @return a new {@code CharMatrix} with dimensions {@code (rowCount * rowRepeats) × (columnCount * columnRepeats)}
     *         (preserving multiplied {@code 0 x N} and {@code N x 0} shapes), or the shared {@link #empty()} instance if this matrix is {@code 0 x 0}
     * @throws IllegalArgumentException if {@code rowRepeats} or {@code columnRepeats} is not positive,
     *         or the resulting dimensions would exceed {@link Integer#MAX_VALUE}
     * @see #repeatMatrix(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repelem.html">MATLAB repelem function</a>
     */
    @Override
    public CharMatrix repeatElements(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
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
            return EMPTY_CHAR_MATRIX;
        }

        if (isEmpty()) {
            return wrapResult(new char[newRowCount][newColumnCount], newColumnCount);
        }

        final char[][] c = new char[newRowCount][];

        for (int i = 0; i < rowCount; i++) {
            final char[] aa = a[i];
            final int baseRow = i * rowRepeats;
            final char[] fr;

            if (columnRepeats == 1) {
                fr = aa.clone();
            } else {
                fr = new char[newColumnCount];

                if (columnRepeats <= 8) {
                    // Inline short element runs to avoid per-element Arrays.fill range checks and call setup.
                    for (int j = 0, offset = 0; j < columnCount; j++) {
                        final char val = aa[j];

                        for (int r = 0; r < columnRepeats; r++) {
                            fr[offset++] = val;
                        }
                    }
                } else {
                    for (int j = 0, offset = 0; j < columnCount; j++, offset += columnRepeats) {
                        java.util.Arrays.fill(fr, offset, offset + columnRepeats, aa[j]);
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
     * Repeats the entire matrix in both row and column directions.
     * The matrix is repeated rowRepeats times vertically and columnRepeats times horizontally.
     *
     * <p>Zero-row or zero-column matrices retain the multiplied dimensions, even though they contain no cells.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * CharMatrix repeated = matrix.repeatMatrix(2, 3);
     * repeated.rowView(0);        // returns ['a', 'b', 'a', 'b', 'a', 'b']
     * repeated.rowView(1);        // returns ['c', 'd', 'c', 'd', 'c', 'd']
     * repeated.rowCount();        // returns 4
     *
     * matrix.repeatMatrix(1, 1).equals(matrix); // returns true (1x1 repeating is a copy)
     * matrix.repeatMatrix(0, 1);                // throws IllegalArgumentException (repeats must be positive)
     * }</pre>
     *
     * @param rowRepeats number of times to repeat the matrix vertically; must be {@code > 0}
     * @param columnRepeats number of times to repeat the matrix horizontally; must be {@code > 0}
     * @return a new {@code CharMatrix} with dimensions {@code (rowCount * rowRepeats) × (columnCount * columnRepeats)}
     *         (preserving multiplied {@code 0 x N} and {@code N x 0} shapes), or the shared {@link #empty()} instance if this matrix is {@code 0 x 0}
     * @throws IllegalArgumentException if {@code rowRepeats} or {@code columnRepeats} is not positive,
     *         or the resulting dimensions would exceed {@link Integer#MAX_VALUE}
     * @see #repeatElements(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repmat.html">MATLAB repmat function</a>
     */
    @Override
    public CharMatrix repeatMatrix(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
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
            return EMPTY_CHAR_MATRIX;
        }

        if (isEmpty()) {
            return wrapResult(new char[newRowCount][newColumnCount], newColumnCount);
        }

        final char[][] c = new char[newRowCount][];

        // Build each horizontally tiled row once and clone it across all vertical repeats while hot in cache.
        for (int j = 0; j < rowCount; j++) {
            final char[] tiledRow;

            if (columnRepeats == 1) {
                tiledRow = a[j].clone();
            } else {
                tiledRow = new char[newColumnCount];
                tileRow(a[j], tiledRow, columnCount, columnRepeats);
            }

            c[j] = tiledRow;

            for (int i = 1, dstRow = j + rowCount; i < rowRepeats; i++, dstRow += rowCount) {
                c[dstRow] = tiledRow.clone();
            }
        }

        return wrapResult(c, newColumnCount);
    }

    /**
     * Returns a new {@link CharList} containing all elements of this matrix in row-major order.
     * The returned list owns its data; modifications to it do not affect this matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}, {'e', 'f'}});
     * matrix.flatten().toArray();   // returns ['a', 'b', 'c', 'd', 'e', 'f']
     *
     * CharMatrix single = CharMatrix.wrap(new char[][] {{'x', 'y', 'z'}});
     * single.flatten().toArray();   // returns ['x', 'y', 'z']
     *
     * CharMatrix.empty().flatten().size(); // returns 0
     * }</pre>
     *
     * @return a new {@link CharList} of all elements in row-major order
     * @throws IllegalStateException if {@code (long) rowCount * columnCount > Integer.MAX_VALUE}
     * @see #rowMajorStream()
     */
    @Override
    public CharList flatten() throws IllegalStateException {
        if (elementCount == 0) {
            return new CharList();
        }

        if (rowCount == 1) {
            return CharList.of(a[0].clone());
        }

        if (elementCount > Integer.MAX_VALUE) {
            throw new IllegalStateException("Matrix too large to flatten: " + rowCount + " x " + columnCount);
        }

        final char[] c = new char[(int) elementCount];

        for (int i = 0, offset = 0; i < rowCount; i++, offset += columnCount) {
            System.arraycopy(a[i], 0, c, offset, columnCount);
        }

        return CharList.of(c);
    }

    /**
     * Exposes the elements of this matrix to {@code action} as a temporary one-dimensional array
     * laid out in row-major order, then propagates any modifications back into the matrix if the
     * action completes normally.
     *
     * <p>This enables operations that need to process all matrix elements together (e.g., sorting all
     * elements across the entire matrix). The shape of this matrix is preserved; only element
     * values change. If the action throws, none of its changes to the temporary array are copied
     * back. Each logical row occupies its own segment in the temporary array, and copy-back proceeds
     * in row-major order.</p>
     *
     * <p>For a matrix with no rows, the action is not invoked. For a matrix with one or more
     * zero-length rows, the action is invoked once with an empty array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'d', 'b'}, {'c', 'a'}});
     * matrix.mutateViaFlatArray(arr -> java.util.Arrays.sort(arr));
     * matrix.rowView(0);          // returns ['a', 'b']
     * matrix.rowView(1);          // returns ['c', 'd']
     *
     * CharMatrix m = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * m.mutateViaFlatArray(arr -> { for (int i = 0; i < arr.length; i++) arr[i] = Character.toUpperCase(arr[i]); });
     * m.rowView(0);               // returns ['A', 'B']
     *
     * CharMatrix.empty().mutateViaFlatArray(arr -> java.util.Arrays.sort(arr)); // no-op on an empty matrix
     * }</pre>
     *
     * @param <E> the exception type that the operation may throw
     * @param action the operation to apply to the temporary flattened array
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws IllegalStateException if {@code elementCount()} exceeds {@link Integer#MAX_VALUE}
     * @throws E if {@code action} throws while modifying the temporary flattened array
     * @see Arrays#mutateViaFlatArray(char[][], Throwables.Consumer)
     */
    @Override
    public <E extends Exception> void mutateViaFlatArray(final Throwables.Consumer<? super char[], E> action)
            throws IllegalArgumentException, IllegalStateException, E {
        N.checkArgNotNull(action, cs.action);

        if (rowCount == 0) {
            return;
        }

        if (elementCount > Integer.MAX_VALUE) {
            throw new IllegalStateException("Matrix too large to flatten: " + rowCount + " x " + columnCount);
        }

        if (columnCount == 0) {
            action.accept(new char[0]);
            return;
        }

        final char[] flat = new char[(int) elementCount];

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
     * CharMatrix a = CharMatrix.wrap(new char[][] {{'a', 'b'}});
     * CharMatrix b = CharMatrix.wrap(new char[][] {{'c', 'd'}});
     * CharMatrix stacked = a.stackVertically(b);
     * stacked.rowView(0);         // returns ['a', 'b']
     * stacked.rowView(1);         // returns ['c', 'd']
     *
     * CharMatrix wrong = CharMatrix.wrap(new char[][] {{'x'}});
     * a.stackVertically(wrong);             // throws IllegalArgumentException (column count mismatch)
     * a.stackVertically((CharMatrix) null); // throws IllegalArgumentException (null argument)
     * }</pre>
     *
     * @param other the matrix to stack below this matrix (must have the same column count)
     * @return a new {@code CharMatrix} with dimensions {@code (this.rowCount + other.rowCount) x this.columnCount}
     *         (preserving {@code 0 x N} and {@code N x 0} shapes), or the shared {@link #empty()} instance if the result is {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null}, if {@code this.columnCount != other.columnCount},
     *         or if the merged row count would exceed {@code Integer.MAX_VALUE}
     * @see #stackHorizontally(CharMatrix)
     */
    @Override
    public CharMatrix stackVertically(final CharMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(columnCount == other.columnCount, MSG_VSTACK_COLUMN_MISMATCH, columnCount, other.columnCount);
        final long mergedRowCount = (long) rowCount + other.rowCount;
        N.checkArgument(mergedRowCount <= Integer.MAX_VALUE, "Merged row count overflow: {} + {} = {}", rowCount, other.rowCount, mergedRowCount);

        if (mergedRowCount == 0 && columnCount == 0) {
            return EMPTY_CHAR_MATRIX;
        }

        final char[][] c = new char[(int) mergedRowCount][];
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
     * CharMatrix a = CharMatrix.wrap(new char[][] {{'a'}, {'b'}});
     * CharMatrix b = CharMatrix.wrap(new char[][] {{'c'}, {'d'}});
     * CharMatrix stacked = a.stackHorizontally(b);
     * stacked.rowView(0);         // returns ['a', 'c']
     * stacked.rowView(1);         // returns ['b', 'd']
     *
     * CharMatrix wrong = CharMatrix.wrap(new char[][] {{'x'}});
     * a.stackHorizontally(wrong);             // throws IllegalArgumentException (row count mismatch)
     * a.stackHorizontally((CharMatrix) null); // throws IllegalArgumentException (null argument)
     * }</pre>
     *
     * @param other the matrix to stack to the right of this matrix (must have the same row count)
     * @return a new {@code CharMatrix} with dimensions {@code this.rowCount x (this.columnCount + other.columnCount)}
     *         (preserving {@code 0 x N} and {@code N x 0} shapes), or the shared {@link #empty()} instance if the result is {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null}, if {@code this.rowCount != other.rowCount},
     *         or if the merged column count would exceed {@code Integer.MAX_VALUE}
     * @see #stackVertically(CharMatrix)
     */
    @Override
    public CharMatrix stackHorizontally(final CharMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(rowCount == other.rowCount, MSG_HSTACK_ROW_MISMATCH, rowCount, other.rowCount);
        final long mergedColumnCount = (long) columnCount + other.columnCount;
        N.checkArgument(mergedColumnCount <= Integer.MAX_VALUE, "Merged column count overflow: {} + {} = {}", columnCount, other.columnCount,
                mergedColumnCount);

        final int newColumnCount = (int) mergedColumnCount;

        if (rowCount == 0 && newColumnCount == 0) {
            return EMPTY_CHAR_MATRIX;
        }

        if (columnCount == 0) {
            return other.copy();
        }

        if (other.columnCount == 0) {
            return copy();
        }

        if (rowCount == 0) {
            return wrapResult(new char[0][], newColumnCount);
        }

        final char[][] c = new char[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final char[] row = new char[newColumnCount];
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
     * <p><b>&#9888;&#65039; Numeric semantics:</b> this operates on the underlying UTF-16 code-unit values of each
     * {@code char}, not on text (e.g. {@code 'a' + 1} yields {@code 'b'}). If you want explicit integer
     * arithmetic, convert with {@link #toIntMatrix()} first.</p>
     *
     * <p><b>Overflow:</b> each result element is computed as {@code (char) (this[i][j] + other[i][j])},
     * so values wrap modulo {@code 65536} on overflow. To preserve the exact wider sum instead, use
     * {@link #addWidened(CharMatrix)}; to fail on overflow rather than silently wrapping, use
     * {@link #addExact(CharMatrix)}.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix a = CharMatrix.wrap(new char[][] {{'a', 'b'}});
     * CharMatrix b = CharMatrix.wrap(new char[][] {{1, 2}});
     * a.add(b).rowView(0);        // returns ['b', 'd'] ('a'+1, 'b'+2)
     *
     * // Wraparound: 65535 + 1 wraps modulo 65536 back to 0.
     * CharMatrix max = CharMatrix.wrap(new char[][] {{(char) 65535}});
     * CharMatrix one = CharMatrix.wrap(new char[][] {{1}});
     * int wrappedValue = max.add(one).get(0, 0); // 0 (wrapped)
     *
     * CharMatrix wrong = CharMatrix.wrap(new char[][] {{'x', 'y', 'z'}});
     * a.add(wrong);               // throws IllegalArgumentException (shape mismatch)
     * a.add((CharMatrix) null);   // throws IllegalArgumentException (null argument)
     * }</pre>
     *
     * @param other the matrix to add to this matrix; must not be {@code null} and must have the same shape
     * @return a new {@code CharMatrix} containing the element-wise sum (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if both matrices are {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null}, or if the matrices have different shapes
     * @see #addWidened(CharMatrix)
     * @see #addExact(CharMatrix)
     * @see #subtract(CharMatrix)
     * @see #zipWith(CharMatrix, Throwables.CharBinaryOperator)
     */
    public CharMatrix add(final CharMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot add matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_CHAR_MATRIX : wrapResult(new char[rowCount][columnCount], columnCount);
        }

        final char[][] otherArray = other.a;
        final char[][] result = new char[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Character.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final char[] row = a[i];
                    final char[] otherRow = otherArray[i];
                    final char[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = (char) (row[j] + otherRow[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final char[] row = a[i];
                final char[] otherRow = otherArray[i];
                final char[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = (char) (row[j] + otherRow[j]);
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Adds corresponding UTF-16 code units without narrowing the sum back to {@code char}.
     * Each element is computed as {@code (int) this[i][j] + (int) other[i][j]}, which lies in {@code [0, 131070]}
     * and never overflows {@code int}.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix max = CharMatrix.wrap(new char[][] {{Character.MAX_VALUE}});
     * CharMatrix one = CharMatrix.wrap(new char[][] {{1}});
     * max.addWidened(one).get(0, 0);   // returns 65536 (no 16-bit wraparound)
     * }</pre>
     *
     * @param other the matrix to add to this matrix; must not be {@code null} and must have the same shape
     * @return a new {@link IntMatrix} containing the exact element-wise sums (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or {@link IntMatrix#empty()} if both matrices are {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #add(CharMatrix)
     * @see #addExact(CharMatrix)
     * @see #subtractWidened(CharMatrix)
     */
    public IntMatrix addWidened(final CharMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot add matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (rowCount == 0 && columnCount == 0) {
            return IntMatrix.empty();
        }

        final int[][] result = new int[rowCount][columnCount];

        if (isEmpty()) {
            return IntMatrix.wrapResult(result, columnCount);
        }

        final char[][] otherArray = other.a;

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final char[] row = a[i];
                    final char[] otherRow = otherArray[i];
                    final int[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = row[j] + otherRow[j];
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final char[] row = a[i];
                final char[] otherRow = otherArray[i];
                final int[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = row[j] + otherRow[j];
                }
            }
        }

        return IntMatrix.wrapResult(result, columnCount);
    }

    /**
     * Adds corresponding UTF-16 code units and throws if any sum exceeds {@code Character.MAX_VALUE} ({@code 65535}).
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix a = CharMatrix.wrap(new char[][] {{'a', 'b'}});
     * CharMatrix b = CharMatrix.wrap(new char[][] {{1, 2}});
     * a.addExact(b).rowCopy(0);   // returns ['b', 'd']
     *
     * CharMatrix.wrap(new char[][] {{Character.MAX_VALUE}})
     *     .addExact(CharMatrix.wrap(new char[][] {{1}}));   // throws ArithmeticException
     * }</pre>
     *
     * @param other the matrix to add to this matrix; must not be {@code null} and must have the same shape
     * @return a new {@code CharMatrix} containing the exact element-wise sums (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if both matrices are {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @throws ArithmeticException if any sum exceeds {@code Character.MAX_VALUE} ({@code 65535})
     * @see #add(CharMatrix)
     * @see #addWidened(CharMatrix)
     * @see #subtractExact(CharMatrix)
     */
    public CharMatrix addExact(final CharMatrix other) throws IllegalArgumentException, ArithmeticException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot add matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_CHAR_MATRIX : wrapResult(new char[rowCount][columnCount], columnCount);
        }

        final char[][] otherArray = other.a;

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            // The exact products' windowed scheduler, so that the rows allocated before an overflow is found stay within
            // its window at any processor count. With the whole result allocated up front, a 2600 x 4096 char sum
            // whose first cell overflowed ran out of a 40 MB heap in which the sequential path reported the overflow.
            final char[][] c = new char[rowCount][];

            Matrices.matrixMultiplyExactInParallel(rowCount, columnCount, Character.BYTES, chunkWidth -> null, (noScratch, fromRow, toRow, fromCol,
                    toCol) -> addOrSubtractExactBlock(a, otherArray, false, c, columnCount, fromRow, toRow, fromCol, toCol));

            return wrapResult(c, columnCount);
        }

        // Allocate rows lazily in sequential mode so an early overflow fails in O(rowCount + columnCount) memory.
        final char[][] c = new char[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final char[] row = a[i];
            final char[] otherRow = otherArray[i];
            final char[] dstRow = new char[columnCount];

            for (int j = 0; j < columnCount; j++) {
                final int sum = row[j] + otherRow[j];

                if ((sum & ~0xFFFF) != 0) {
                    throw new ArithmeticException("char overflow: " + (int) row[j] + " + " + (int) otherRow[j] + " = " + sum);
                }

                dstRow[j] = (char) sum;
            }

            c[i] = dstRow;
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Performs element-wise subtraction ({@code this - other}).
     * The matrices must have the same dimensions. The original matrices are not modified.
     *
     * <p><b>&#9888;&#65039; Numeric semantics:</b> this operates on the underlying UTF-16 code-unit values of each
     * {@code char}, not on text (e.g. {@code 'd' - 1} yields {@code 'c'}). If you want explicit integer
     * arithmetic, convert with {@link #toIntMatrix()} first.</p>
     *
     * <p><b>Overflow:</b> each result element is computed as {@code (char) (this[i][j] - other[i][j])},
     * so values wrap modulo {@code 65536} on underflow (a negative {@code int} difference becomes a
     * large {@code char}). To preserve the exact signed difference instead, use
     * {@link #subtractWidened(CharMatrix)}; to fail on underflow rather than silently wrapping, use
     * {@link #subtractExact(CharMatrix)}.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix a = CharMatrix.wrap(new char[][] {{'d', 'e'}});
     * CharMatrix b = CharMatrix.wrap(new char[][] {{1, 2}});
     * a.subtract(b).rowView(0);   // returns ['c', 'c'] ('d'-1, 'e'-2)
     *
     * // Underflow wraps modulo 65536: 0 - 1 becomes 65535.
     * CharMatrix zero = CharMatrix.wrap(new char[][] {{0}});
     * CharMatrix one = CharMatrix.wrap(new char[][] {{1}});
     * int wrappedValue = zero.subtract(one).get(0, 0); // 65535 (wrapped)
     *
     * CharMatrix wrong = CharMatrix.wrap(new char[][] {{'x', 'y', 'z'}});
     * a.subtract(wrong);               // throws IllegalArgumentException (shape mismatch)
     * a.subtract((CharMatrix) null);   // throws IllegalArgumentException (null argument)
     * }</pre>
     *
     * @param other the matrix to subtract from this matrix; must not be {@code null} and must have the same shape
     * @return a new {@code CharMatrix} containing the element-wise difference {@code this - other}
     *         (preserving {@code 0 x N} and {@code N x 0} shapes), or the shared {@link #empty()} instance if both matrices are {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null}, or if the matrices have different shapes
     * @see #subtractWidened(CharMatrix)
     * @see #subtractExact(CharMatrix)
     * @see #add(CharMatrix)
     * @see #zipWith(CharMatrix, Throwables.CharBinaryOperator)
     */
    public CharMatrix subtract(final CharMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot subtract matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_CHAR_MATRIX : wrapResult(new char[rowCount][columnCount], columnCount);
        }

        if (this == other) {
            return wrapResult(new char[rowCount][columnCount], columnCount);
        }

        final char[][] otherArray = other.a;
        final char[][] result = new char[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Character.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final char[] row = a[i];
                    final char[] otherRow = otherArray[i];
                    final char[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = (char) (row[j] - otherRow[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final char[] row = a[i];
                final char[] otherRow = otherArray[i];
                final char[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = (char) (row[j] - otherRow[j]);
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Subtracts corresponding UTF-16 code units without narrowing the difference back to {@code char}.
     * Each element is computed as {@code (int) this[i][j] - (int) other[i][j]}, which lies in {@code [-65535, 65535]}.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix a = CharMatrix.wrap(new char[][] {{'a', 'd'}});
     * CharMatrix b = CharMatrix.wrap(new char[][] {{'c', 'a'}});
     * a.subtractWidened(b).rowCopy(0);   // returns [-2, 3]
     * }</pre>
     *
     * @param other the matrix to subtract from this matrix; must not be {@code null} and must have the same shape
     * @return a new {@link IntMatrix} containing the exact signed element-wise differences {@code this - other}
     *         (preserving {@code 0 x N} and {@code N x 0} shapes), or {@link IntMatrix#empty()} if both matrices are {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #subtract(CharMatrix)
     * @see #subtractExact(CharMatrix)
     * @see #addWidened(CharMatrix)
     */
    public IntMatrix subtractWidened(final CharMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot subtract matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (rowCount == 0 && columnCount == 0) {
            return IntMatrix.empty();
        }

        final int[][] result = new int[rowCount][columnCount];

        if (this == other || isEmpty()) {
            return IntMatrix.wrapResult(result, columnCount);
        }

        final char[][] otherArray = other.a;

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final char[] row = a[i];
                    final char[] otherRow = otherArray[i];
                    final int[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = row[j] - otherRow[j];
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final char[] row = a[i];
                final char[] otherRow = otherArray[i];
                final int[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = row[j] - otherRow[j];
                }
            }
        }

        return IntMatrix.wrapResult(result, columnCount);
    }

    /**
     * Subtracts corresponding UTF-16 code units and throws if any difference is negative (underflows {@code (char) 0}).
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix a = CharMatrix.wrap(new char[][] {{'d', 'e'}});
     * CharMatrix b = CharMatrix.wrap(new char[][] {{1, 2}});
     * a.subtractExact(b).rowCopy(0);   // returns ['c', 'c']
     *
     * CharMatrix.wrap(new char[][] {{'a'}})
     *     .subtractExact(CharMatrix.wrap(new char[][] {{'b'}}));   // throws ArithmeticException
     * }</pre>
     *
     * @param other the matrix to subtract from this matrix; must not be {@code null} and must have the same shape
     * @return a new {@code CharMatrix} containing the exact element-wise differences {@code this - other}
     *         (preserving {@code 0 x N} and {@code N x 0} shapes), or the shared {@link #empty()} instance if both matrices are {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @throws ArithmeticException if any difference is negative (underflows {@code (char) 0})
     * @see #subtract(CharMatrix)
     * @see #subtractWidened(CharMatrix)
     * @see #addExact(CharMatrix)
     */
    public CharMatrix subtractExact(final CharMatrix other) throws IllegalArgumentException, ArithmeticException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot subtract matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (this == other || isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_CHAR_MATRIX : wrapResult(new char[rowCount][columnCount], columnCount);
        }

        final char[][] otherArray = other.a;

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            // As in addExact: the exact products' windowed scheduler keeps the rows allocated before an overflow is found
            // within its window at any processor count.
            final char[][] c = new char[rowCount][];

            Matrices.matrixMultiplyExactInParallel(rowCount, columnCount, Character.BYTES, chunkWidth -> null, (noScratch, fromRow, toRow, fromCol,
                    toCol) -> addOrSubtractExactBlock(a, otherArray, true, c, columnCount, fromRow, toRow, fromCol, toCol));

            return wrapResult(c, columnCount);
        }

        // Allocate rows lazily in sequential mode so an early underflow fails in O(rowCount + columnCount) memory.
        final char[][] c = new char[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final char[] row = a[i];
            final char[] otherRow = otherArray[i];
            final char[] dstRow = new char[columnCount];

            for (int j = 0; j < columnCount; j++) {
                final int diff = row[j] - otherRow[j];

                if (diff < 0) {
                    throw new ArithmeticException("char underflow: " + (int) row[j] + " - " + (int) otherRow[j] + " = " + diff);
                }

                dstRow[j] = (char) diff;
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
     * <p><b>&#9888;&#65039; Numeric semantics:</b> this operates on the underlying UTF-16 code-unit values of each
     * {@code char}, not on text. If you want explicit integer arithmetic, use
     * {@link #matrixMultiplyWidened(CharMatrix)} (or convert with {@link #toLongMatrix()} first; see the
     * overflow note below for why {@link #toIntMatrix()} is not enough).</p>
     *
     * <p><b>Note:</b> This is the linear-algebra matrix product, not element-wise multiplication.
     * For element-wise multiplication use {@link #zipWith(CharMatrix, Throwables.CharBinaryOperator)}.</p>
     *
     * <p><b>Overflow:</b> each accumulation step is performed with {@code char +=}, which promotes to
     * {@code int} for the multiply-add and then casts the running sum back to {@code char}, so any
     * intermediate or final value outside {@code [0, 65535]} wraps modulo {@code 65536}. To retain the
     * exact 64-bit dot products without wrapping, use {@link #matrixMultiplyWidened(CharMatrix)} (a
     * {@code long} dot product of {@code char} vectors never overflows, whereas an {@code int} one can
     * overflow on a single product, for example {@code 46341 * 46341}); to fail on overflow rather than
     * silently wrapping, use {@link #matrixMultiplyExact(CharMatrix)}.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix a = CharMatrix.wrap(new char[][] {{2, 3}, {4, 5}});
     * CharMatrix b = CharMatrix.wrap(new char[][] {{1, 2}, {3, 4}});
     * CharMatrix product = a.matrixMultiply(b); // standard matrix multiplication
     * int topLeft = product.get(0, 0);          // 11 (2*1 + 3*3)
     * int topRight = product.get(0, 1);         // 16 (2*2 + 3*4)
     * int bottomRight = product.get(1, 1);      // 28 (4*2 + 5*4)
     *
     * CharMatrix wrong = CharMatrix.wrap(new char[][] {{1, 2, 3}}); // 1x3, this.columnCount is 2
     * a.matrixMultiply(wrong);                                    // throws IllegalArgumentException (this.columnCount != other.rowCount)
     * a.matrixMultiply((CharMatrix) null);                        // throws IllegalArgumentException (null argument)
     * }</pre>
     *
     * @param other the matrix to multiply with; must not be {@code null}
     * @return a new {@code CharMatrix} of shape {@code this.rowCount x other.columnCount} containing the matrix product
     *         (preserving {@code 0 x N} and {@code N x 0} shapes, and producing a zero-filled matrix when
     *         {@code this.columnCount == 0}), or the shared {@link #empty()} instance if the result is {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null} or {@code this.columnCount != other.rowCount}
     * @see #matrixMultiplyWidened(CharMatrix)
     * @see #matrixMultiplyExact(CharMatrix)
     */
    public CharMatrix matrixMultiply(final CharMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(columnCount == other.rowCount,
                "Matrix dimensions incompatible for multiplication: this is {}x{}, other is {}x{} (this.columnCount must equal other.rowCount)", rowCount,
                columnCount, other.rowCount, other.columnCount);

        final int newColumnCount = other.columnCount;

        if (rowCount == 0 && newColumnCount == 0) {
            return EMPTY_CHAR_MATRIX;
        }

        final char[][] otherArray = other.a;
        final char[][] result = new char[rowCount][newColumnCount];

        if (rowCount == 0 || columnCount == 0 || newColumnCount == 0) {
            return wrapResult(result, newColumnCount);
        }

        if (Matrices.shouldRunMatrixMultiplyInParallel(this, newColumnCount)) {
            final int commonCount = columnCount;

            Matrices.matrixMultiplyInParallel(rowCount, newColumnCount, Character.BYTES, (fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> {
                multiplyBlock(otherArray, result, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, commonCount);
            });
        } else {
            multiplyBlock(otherArray, result, 0, rowCount, 0, newColumnCount, columnCount);
        }

        return wrapResult(result, newColumnCount);
    }

    /**
     * Multiplies a rectangular block of result cells for {@link #matrixMultiply(CharMatrix)}, strip-mining {@code j}
     * in {@link #MATRIX_MULTIPLY_CHAR_TILE_J}-column strips when wide so active {@code resultRow} slices stay L1-resident.
     */
    private void multiplyBlock(final char[][] right, final char[][] result, final int fromRow, final int toRow, final int fromCol, final int toCol,
            final int innerCount) {
        if (innerCount > 1 && toCol - fromCol > MATRIX_MULTIPLY_CHAR_TILE_J) {
            for (int i = fromRow; i < toRow; i++) {
                final char[] row = a[i];
                final char[] resultRow = result[i];

                for (int j0 = fromCol; j0 < toCol;) {
                    final int jEnd = toCol - j0 > MATRIX_MULTIPLY_CHAR_TILE_J ? j0 + MATRIX_MULTIPLY_CHAR_TILE_J : toCol;

                    for (int k = 0; k < innerCount; k++) {
                        final char aik = row[k];

                        if (aik == 0) {
                            continue;
                        }

                        final char[] otherRow = right[k];

                        for (int j = j0; j < jEnd; j++) {
                            resultRow[j] += aik * otherRow[j];
                        }
                    }

                    j0 = jEnd;
                }
            }
        } else {
            for (int i = fromRow; i < toRow; i++) {
                final char[] row = a[i];
                final char[] resultRow = result[i];

                for (int k = 0; k < innerCount; k++) {
                    final char aik = row[k];

                    if (aik == 0) {
                        continue;
                    }

                    final char[] otherRow = right[k];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] += aik * otherRow[j];
                    }
                }
            }
        }
    }

    /**
     * Multiplies this matrix by {@code other} and returns exact unsigned UTF-16 dot products in a {@link LongMatrix}.
     * Because each product is at most {@code 65535 * 65535 < 2^32} and the inner dimension is at most
     * {@link Integer#MAX_VALUE}, no dot product can ever overflow signed 64-bit {@code long}.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix a = CharMatrix.wrap(new char[][] {{60_000}});
     * CharMatrix b = CharMatrix.wrap(new char[][] {{2}});
     * a.matrixMultiplyWidened(b).get(0, 0);   // returns 120000L (no 16-bit wraparound)
     * }</pre>
     *
     * @param other the right-hand matrix; must not be {@code null} and must have {@code other.rowCount() == this.columnCount()}
     * @return a new {@link LongMatrix} of shape {@code this.rowCount x other.columnCount} containing the exact matrix product
     *         (preserving {@code 0 x N} and {@code N x 0} shapes, and producing a zero-filled matrix when
     *         {@code this.columnCount == 0}), or {@link LongMatrix#empty()} if the result is {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null} or {@code this.columnCount != other.rowCount}
     * @see #matrixMultiply(CharMatrix)
     * @see #matrixMultiplyExact(CharMatrix)
     */
    public LongMatrix matrixMultiplyWidened(final CharMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(columnCount == other.rowCount,
                "Matrix dimensions incompatible for multiplication: this is {}x{}, other is {}x{} (this.columnCount must equal other.rowCount)", rowCount,
                columnCount, other.rowCount, other.columnCount);

        final int resultColumnCount = other.columnCount;

        if (rowCount == 0 && resultColumnCount == 0) {
            return LongMatrix.empty();
        }

        final long[][] result = new long[rowCount][resultColumnCount];

        if (rowCount == 0 || columnCount == 0 || resultColumnCount == 0) {
            return LongMatrix.wrapResult(result, resultColumnCount);
        }

        final char[][] otherArray = other.a;

        if (Matrices.shouldRunMatrixMultiplyInParallel(this, resultColumnCount)) {
            final int innerCount = columnCount;

            Matrices.matrixMultiplyInParallel(rowCount, resultColumnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                multiplyWidenedBlock(otherArray, result, fromRow, toRow, fromCol, toCol, innerCount);
            });
        } else {
            multiplyWidenedBlock(otherArray, result, 0, rowCount, 0, resultColumnCount, columnCount);
        }

        return LongMatrix.wrapResult(result, resultColumnCount);
    }

    /**
     * Multiplies a rectangular block of result cells for {@link #matrixMultiplyWidened(CharMatrix)}, strip-mining {@code j}
     * in {@link #MATRIX_MULTIPLY_WIDENED_TILE_J}-column strips when wide so active {@code long[]} slices stay L1-resident.
     */
    private void multiplyWidenedBlock(final char[][] right, final long[][] result, final int fromRow, final int toRow, final int fromCol, final int toCol,
            final int innerCount) {
        if (innerCount > 1 && toCol - fromCol > MATRIX_MULTIPLY_WIDENED_TILE_J) {
            for (int i = fromRow; i < toRow; i++) {
                final char[] leftRow = a[i];
                final long[] resultRow = result[i];

                for (int j0 = fromCol; j0 < toCol;) {
                    final int jEnd = toCol - j0 > MATRIX_MULTIPLY_WIDENED_TILE_J ? j0 + MATRIX_MULTIPLY_WIDENED_TILE_J : toCol;

                    for (int k = 0; k < innerCount; k++) {
                        final long aik = leftRow[k];

                        if (aik == 0L) {
                            continue;
                        }

                        final char[] otherRow = right[k];

                        for (int j = j0; j < jEnd; j++) {
                            resultRow[j] += aik * otherRow[j];
                        }
                    }

                    j0 = jEnd;
                }
            }
        } else {
            for (int i = fromRow; i < toRow; i++) {
                final char[] leftRow = a[i];
                final long[] resultRow = result[i];

                for (int k = 0; k < innerCount; k++) {
                    final long aik = leftRow[k];

                    if (aik == 0L) {
                        continue;
                    }

                    final char[] otherRow = right[k];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] += aik * otherRow[j];
                    }
                }
            }
        }
    }

    /**
     * Multiplies this matrix by {@code other} using exact unsigned UTF-16 arithmetic and throws if any dot product
     * exceeds {@code Character.MAX_VALUE} ({@code 65535}).
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix a = CharMatrix.wrap(new char[][] {{2, 3}, {4, 5}});
     * CharMatrix b = CharMatrix.wrap(new char[][] {{1, 2}, {3, 4}});
     * CharMatrix product = a.matrixMultiplyExact(b);
     * int topLeft = product.get(0, 0);   // returns 11
     *
     * CharMatrix.wrap(new char[][] {{40_000}})
     *     .matrixMultiplyExact(CharMatrix.wrap(new char[][] {{2}}));   // throws ArithmeticException
     * }</pre>
     *
     * @param other the right-hand matrix; must not be {@code null} and must have {@code other.rowCount() == this.columnCount()}
     * @return a new {@code CharMatrix} of shape {@code this.rowCount x other.columnCount} containing the exact matrix product
     *         (preserving {@code 0 x N} and {@code N x 0} shapes, and producing a zero-filled matrix when
     *         {@code this.columnCount == 0}), or the shared {@link #empty()} instance if the result is {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null} or {@code this.columnCount != other.rowCount}
     * @throws ArithmeticException if any dot product exceeds {@code Character.MAX_VALUE} ({@code 65535})
     * @see #matrixMultiply(CharMatrix)
     * @see #matrixMultiplyWidened(CharMatrix)
     */
    public CharMatrix matrixMultiplyExact(final CharMatrix other) throws IllegalArgumentException, ArithmeticException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(columnCount == other.rowCount,
                "Matrix dimensions incompatible for multiplication: this is {}x{}, other is {}x{} (this.columnCount must equal other.rowCount)", rowCount,
                columnCount, other.rowCount, other.columnCount);

        final int resultColumnCount = other.columnCount;

        if (rowCount == 0 && resultColumnCount == 0) {
            return EMPTY_CHAR_MATRIX;
        }

        if (rowCount == 0) {
            return wrapResult(new char[0][], resultColumnCount);
        }

        if (resultColumnCount == 0 || columnCount == 0) {
            return wrapResult(new char[rowCount][resultColumnCount], resultColumnCount);
        }

        final char[][] otherArray = other.a;
        final int innerCount = columnCount;

        if (Matrices.shouldRunMatrixMultiplyInParallel(this, resultColumnCount)) {
            // As in the sequential path below, a cell is stored only once it is known to fit, and workers stop after the
            // first overflow. Matrices.matrixMultiplyExactInParallel bounds the rows in progress by a number of cells, and
            // each worker reuses one chunk of scratch, so neither depends on the processor count.
            final char[][] result = new char[rowCount][];
            final java.util.concurrent.atomic.AtomicBoolean failed = new java.util.concurrent.atomic.AtomicBoolean();

            Matrices.matrixMultiplyExactInParallel(rowCount, resultColumnCount, Character.BYTES, long[]::new, (accChunk, fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow && !failed.get(); i++) {
                    multiplyExactRowBand(a[i], otherArray, accChunk, innerCount, result, i, resultColumnCount, fromCol, toCol, failed);
                }
            });

            return wrapResult(result, resultColumnCount);
        }

        // Allocate rows lazily and reuse one long[] accumulator row so early overflow uses O(rowCount + resultColumnCount) memory.
        final char[][] result = new char[rowCount][];
        final long[] accRow = new long[resultColumnCount];

        for (int i = 0; i < rowCount; i++) {
            if (i > 0) {
                java.util.Arrays.fill(accRow, 0L);
            }

            final char[] leftRow = a[i];

            for (int k = 0; k < innerCount; k++) {
                final long aik = leftRow[k];

                if (aik == 0L) {
                    continue;
                }

                final char[] otherRow = otherArray[k];

                for (int j = 0; j < resultColumnCount; j++) {
                    accRow[j] += aik * otherRow[j];
                }
            }

            final char[] dstRow = new char[resultColumnCount];

            for (int j = 0; j < resultColumnCount; j++) {
                final long sum = accRow[j];

                if ((sum & ~0xFFFFL) != 0L) {
                    throw new ArithmeticException("char overflow: " + sum);
                }

                dstRow[j] = (char) sum;
            }

            result[i] = dstRow;
        }

        return wrapResult(result, resultColumnCount);
    }

    /**
     * Computes columns {@code [fromColumnIndex, toColumnIndex)} of row {@code rowIndex} of a parallel
     * {@link #matrixMultiplyExact(CharMatrix)} a chunk of {@code accChunk} at a time, storing each chunk once its cells are
     * known to fit. It lives in a method of its own: written inside the kernel's loop over rows, the same work in
     * {@code IntMatrix} was compiled about 2x slower.
     *
     * @param leftRow the left-hand row
     * @param rightRows the right-hand rows
     * @param accChunk the running worker's scratch
     * @param innerCount the shared inner dimension
     * @param result the result rows, {@code null} until allocated
     * @param rowIndex the result row
     * @param resultColumnCount the number of result columns
     * @param fromColumnIndex the first column, inclusive
     * @param toColumnIndex the last column, exclusive
     * @param failed set before an overflow is thrown
     * @throws ArithmeticException if a cell does not fit in a {@code char}
     */
    private static void multiplyExactRowBand(final char[] leftRow, final char[][] rightRows, final long[] accChunk, final int innerCount, final char[][] result,
            final int rowIndex, final int resultColumnCount, final int fromColumnIndex, final int toColumnIndex,
            final java.util.concurrent.atomic.AtomicBoolean failed) throws ArithmeticException {
        char[] dstRow = null;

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
            width = Math.min(accChunk.length, toColumnIndex - from);
            java.util.Arrays.fill(accChunk, 0, width, 0L);

            // The left values before firstNonZero are zero and add nothing.
            for (int k = firstNonZero; k < innerCount; k++) {
                final long aik = leftRow[k];

                if (aik == 0L) {
                    continue;
                }

                final char[] otherRow = rightRows[k];

                for (int b = 0; b < width; b++) {
                    accChunk[b] += aik * otherRow[from + b];
                }
            }

            for (int b = 0; b < width; b++) {
                final long sum = accChunk[b];

                if ((sum & ~0xFFFFL) != 0L) {
                    failed.set(true);
                    throw new ArithmeticException("char overflow: " + sum);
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
                dstRow[from + b] = (char) accChunk[b];
            }
        }
    }

    /**
     * Computes rows {@code [fromRowIndex, toRowIndex)} of a parallel {@link #addExact(CharMatrix)} or
     * {@link #subtractExact(CharMatrix)} in columns {@code [fromColumnIndex, toColumnIndex)}, allocating each result row as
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
     * @throws ArithmeticException if a sum or difference does not fit in a {@code char}
     */
    private static void addOrSubtractExactBlock(final char[][] left, final char[][] right, final boolean subtract, final char[][] result, final int columnCount,
            final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex) throws ArithmeticException {
        final boolean wholeRows = fromColumnIndex == 0 && toColumnIndex == columnCount;

        for (int i = fromRowIndex; i < toRowIndex; i++) {
            final char[] row = left[i];
            final char[] otherRow = right[i];
            final char[] dstRow = resultRow(result, i, columnCount, wholeRows, null);

            if (subtract) {
                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    final int diff = row[j] - otherRow[j];

                    if (diff < 0) {
                        throw new ArithmeticException("char underflow: " + (int) row[j] + " - " + (int) otherRow[j] + " = " + diff);
                    }

                    dstRow[j] = (char) diff;
                }
            } else {
                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    final int sum = row[j] + otherRow[j];

                    if ((sum & ~0xFFFF) != 0) {
                        throw new ArithmeticException("char overflow: " + (int) row[j] + " + " + (int) otherRow[j] + " = " + sum);
                    }

                    dstRow[j] = (char) sum;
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
    private static char[] resultRow(final char[][] result, final int i, final int resultColumnCount, final boolean wholeRow,
            final java.util.concurrent.atomic.AtomicBoolean failed) {
        if (failed != null && failed.get()) {
            return null;
        }

        if (wholeRow) {
            final char[] row = new char[resultColumnCount];
            result[i] = row;
            return row;
        }

        // Most calls find the row allocated, so they skip the lock: a row read without it is the published one or null,
        // and its zeroed elements are visible either way (default values are visible to every thread).
        final char[] allocated = result[i];

        if (allocated != null) {
            return allocated;
        }

        synchronized (result) {
            if (failed != null && failed.get()) {
                return null;
            }

            char[] row = result[i];

            if (row == null) {
                row = new char[resultColumnCount];
                result[i] = row;
            }

            return row;
        }
    }

    /**
     * Converts this primitive char matrix to a boxed {@link Matrix Matrix&lt;Character&gt;}.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix primitive = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * Matrix<Character> boxed = primitive.boxed();
     * boxed.get(0, 0);            // returns Character 'a'
     * boxed.get(1, 1);            // returns Character 'd'
     *
     * CharMatrix.unbox(primitive.boxed()).equals(primitive); // returns true (round-trip)
     * CharMatrix.empty().boxed().isEmpty();                  // returns true
     * }</pre>
     *
     * @return a new {@link Matrix Matrix&lt;Character&gt;} containing the same values as boxed {@code Character} instances
     *         (preserving {@code 0 x N} and {@code N x 0} shapes)
     * @see #unbox(Matrix)
     */
    public Matrix<Character> boxed() {
        final Character[][] c = new Character[rowCount][columnCount];

        if (!isEmpty()) {
            if (Matrices.shouldRunInParallel(this, elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
                Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int i = fromRow; i < toRow; i++) {
                        final char[] aa = a[i];
                        final Character[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = aa[j]; // NOSONAR
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final char[] aa = a[i];
                    final Character[] cc = c[i];

                    for (int j = 0; j < columnCount; j++) {
                        cc[j] = aa[j]; // NOSONAR
                    }
                }
            }
        }

        return Matrix.newResult(c, Character.class, columnCount);
    }

    /**
     * Converts this {@code CharMatrix} to an {@link IntMatrix}.
     * Each char value is widened to its numeric int value (the unsigned 16-bit code unit, in the range 0..65535).
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix charMatrix = CharMatrix.wrap(new char[][] {{'a', 'b'}});
     * IntMatrix intMatrix = charMatrix.toIntMatrix();
     * intMatrix.get(0, 0);        // returns 97
     * intMatrix.get(0, 1);        // returns 98
     *
     * CharMatrix.wrap(new char[][] {{'0'}}).toIntMatrix().get(0, 0); // returns 48 (code unit of '0')
     * CharMatrix.empty().toIntMatrix().isEmpty();                  // returns true
     * }</pre>
     *
     * @return a new {@link IntMatrix} with the same dimensions containing the int values of the characters
     *         (preserving {@code 0 x N} and {@code N x 0} shapes), or {@link IntMatrix#empty()} if this matrix is {@code 0 x 0}
     * @see #toLongMatrix()
     * @see #toFloatMatrix()
     * @see #toDoubleMatrix()
     * @see IntMatrix#from(char[][])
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
                        final char[] aa = a[i];
                        final int[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = aa[j]; // NOSONAR
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final char[] aa = a[i];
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
     * Converts this {@code CharMatrix} to a {@link LongMatrix}.
     * Each char value is widened to its numeric long value (the unsigned 16-bit code unit, in the range 0..65535).
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix charMatrix = CharMatrix.wrap(new char[][] {{'a', 'b'}});
     * LongMatrix longMatrix = charMatrix.toLongMatrix();
     * longMatrix.get(0, 0);       // returns 97L
     * longMatrix.get(0, 1);       // returns 98L
     *
     * CharMatrix.wrap(new char[][] {{'0'}}).toLongMatrix().get(0, 0); // returns 48L
     * CharMatrix.empty().toLongMatrix().isEmpty();                  // returns true
     * }</pre>
     *
     * @return a new {@link LongMatrix} with the same dimensions containing the long values of the characters
     *         (preserving {@code 0 x N} and {@code N x 0} shapes), or {@link LongMatrix#empty()} if this matrix is {@code 0 x 0}
     * @see #toIntMatrix()
     * @see #toFloatMatrix()
     * @see #toDoubleMatrix()
     * @see LongMatrix#from(char[][])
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
                        final char[] aa = a[i];
                        final long[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = aa[j]; // NOSONAR
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final char[] aa = a[i];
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
     * Converts this {@code CharMatrix} to a {@link FloatMatrix}.
     * Each char value is widened to its numeric float value (the unsigned 16-bit code unit, in the range 0..65535).
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix charMatrix = CharMatrix.wrap(new char[][] {{'a', 'b'}});
     * FloatMatrix floatMatrix = charMatrix.toFloatMatrix();
     * floatMatrix.get(0, 0);      // returns 97.0f
     * floatMatrix.get(0, 1);      // returns 98.0f
     *
     * CharMatrix.wrap(new char[][] {{'0'}}).toFloatMatrix().get(0, 0); // returns 48.0f
     * CharMatrix.empty().toFloatMatrix().isEmpty();                  // returns true
     * }</pre>
     *
     * @return a new {@link FloatMatrix} with the same dimensions containing the float values of the characters
     *         (preserving {@code 0 x N} and {@code N x 0} shapes), or {@link FloatMatrix#empty()} if this matrix is {@code 0 x 0}
     * @see #toIntMatrix()
     * @see #toLongMatrix()
     * @see #toDoubleMatrix()
     * @see FloatMatrix#from(char[][])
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
                        final char[] aa = a[i];
                        final float[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = aa[j]; // NOSONAR
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final char[] aa = a[i];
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
     * Converts this {@code CharMatrix} to a {@link DoubleMatrix}.
     * Each char value is widened to its numeric double value (the unsigned 16-bit code unit, in the range 0..65535).
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix charMatrix = CharMatrix.wrap(new char[][] {{'a', 'b'}});
     * DoubleMatrix doubleMatrix = charMatrix.toDoubleMatrix();
     * doubleMatrix.get(0, 0);     // returns 97.0
     * doubleMatrix.get(0, 1);     // returns 98.0
     *
     * CharMatrix.wrap(new char[][] {{'0'}}).toDoubleMatrix().get(0, 0); // returns 48.0
     * CharMatrix.empty().toDoubleMatrix().isEmpty();                  // returns true
     * }</pre>
     *
     * @return a new {@link DoubleMatrix} with the same dimensions containing the double values of the characters
     *         (preserving {@code 0 x N} and {@code N x 0} shapes), or {@link DoubleMatrix#empty()} if this matrix is {@code 0 x 0}
     * @see #toIntMatrix()
     * @see #toLongMatrix()
     * @see #toFloatMatrix()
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
                        final char[] aa = a[i];
                        final double[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = aa[j]; // NOSONAR
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final char[] aa = a[i];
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
     * subtraction, consider using the dedicated methods {@link #add(CharMatrix)} and {@link #subtract(CharMatrix)};
     * for the linear-algebra matrix product (which is not an element-wise operation), use {@link #matrixMultiply(CharMatrix)}.</p>
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When this operation is not parallelized, elements are processed in row-major order; when it is
     * parallelized, the encounter order is unspecified.
     * If {@code zipFunction} throws, sequential traversal stops at the failing call; during parallel execution,
     * other callbacks may already be running when a failure occurs.
     * Creates a new matrix; the original matrices are not modified.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix a = CharMatrix.wrap(new char[][] {{'a', 'b'}});
     * CharMatrix b = CharMatrix.wrap(new char[][] {{'A', 'B'}});
     * a.zipWith(b, (x, y) -> (char) Math.max(x, y)).rowView(0); // returns ['a', 'b'] (lowercase code units are larger)
     * a.zipWith(b, (x, y) -> (char) Math.min(x, y)).rowView(0); // returns ['A', 'B'] (min of each pair)
     *
     * CharMatrix wrong = CharMatrix.wrap(new char[][] {{'x', 'y', 'z'}});
     * a.zipWith(wrong, (x, y) -> x);                                        // throws IllegalArgumentException (different shapes)
     * a.zipWith(b, (Throwables.CharBinaryOperator<RuntimeException>) null); // throws IllegalArgumentException (null function)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function may throw
     * @param other the second matrix (must have the same dimensions as this matrix)
     * @param zipFunction the binary operator to apply to corresponding elements; receives the
     *                    element from this matrix as first argument and the element from
     *                    {@code other} as second argument
     * @return a new {@code CharMatrix} with the results of the element-wise operation (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if both matrices are {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null} or its shape differs from this matrix's shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while combining corresponding matrix elements
     * @see #zipWith(CharMatrix, CharMatrix, Throwables.CharTernaryOperator)
     */
    public <E extends Exception> CharMatrix zipWith(final CharMatrix other, final Throwables.CharBinaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot zip matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_CHAR_MATRIX : wrapResult(new char[rowCount][columnCount], columnCount);
        }

        final char[][] otherData = other.a;
        final char[][] result = new char[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Character.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final char[] row = a[i];
                    final char[] otherRow = otherData[i];
                    final char[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsChar(row[j], otherRow[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final char[] row = a[i];
                final char[] otherRow = otherData[i];
                final char[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = zipFunction.applyAsChar(row[j], otherRow[j]);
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
     * If {@code zipFunction} throws, sequential traversal stops at the failing call; during parallel execution,
     * other callbacks may already be running when a failure occurs.
     * Creates a new matrix; the original matrices are not modified.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix a = CharMatrix.wrap(new char[][] {{'a', 'b'}});
     * CharMatrix b = CharMatrix.wrap(new char[][] {{'c', 'd'}});
     * CharMatrix c = CharMatrix.wrap(new char[][] {{'e', 'f'}});
     * a.zipWith(b, c, (x, y, z) -> (char) Math.max(Math.max(x, y), z)).rowView(0); // returns ['e', 'f'] (max of each triple)
     * a.zipWith(b, c, (x, y, z) -> (char) Math.min(Math.min(x, y), z)).rowView(0); // returns ['a', 'b'] (min of each triple)
     *
     * CharMatrix wrong = CharMatrix.wrap(new char[][] {{'x', 'y', 'z'}});
     * a.zipWith(b, wrong, (x, y, z) -> x);                                      // throws IllegalArgumentException (different shapes)
     * a.zipWith(b, c, (Throwables.CharTernaryOperator<RuntimeException>) null); // throws IllegalArgumentException (null function)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function may throw
     * @param other the second matrix (must have the same dimensions as this matrix)
     * @param third the third matrix (must have the same dimensions as this matrix)
     * @param zipFunction the ternary operator to apply to corresponding elements; receives the
     *                    element from this matrix as first argument, the element from
     *                    {@code other} as second argument, and the element from {@code third}
     *                    as third argument
     * @return a new {@code CharMatrix} with the results of the element-wise operation (preserving {@code 0 x N} and {@code N x 0} shapes),
     *         or the shared {@link #empty()} instance if all three matrices are {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null} or its shape differs from this matrix's shape,
     *         if {@code third} is {@code null} or its shape differs from this matrix's shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while combining corresponding matrix elements
     * @see #zipWith(CharMatrix, Throwables.CharBinaryOperator)
     */
    public <E extends Exception> CharMatrix zipWith(final CharMatrix other, final CharMatrix third, final Throwables.CharTernaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot zip matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);
        N.checkArgNotNull(third, cs.third);
        N.checkArgument(isSameShape(third), "Cannot zip matrices with different shapes: this is {}x{} but third is {}x{}", rowCount, columnCount,
                third.rowCount, third.columnCount);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return rowCount == 0 && columnCount == 0 ? EMPTY_CHAR_MATRIX : wrapResult(new char[rowCount][columnCount], columnCount);
        }

        final char[][] otherData = other.a;
        final char[][] thirdData = third.a;
        final char[][] result = new char[rowCount][columnCount];

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Character.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final char[] row = a[i];
                    final char[] otherRow = otherData[i];
                    final char[] thirdRow = thirdData[i];
                    final char[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsChar(row[j], otherRow[j], thirdRow[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final char[] row = a[i];
                final char[] otherRow = otherData[i];
                final char[] thirdRow = thirdData[i];
                final char[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = zipFunction.applyAsChar(row[j], otherRow[j], thirdRow[j]);
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Returns a stream of elements on the main diagonal (upper-left to lower-right).
     * Rectangular matrices are supported; the stream length is {@code min(rowCount, columnCount)}.
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does not
     * snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}, {'g', 'h', 'i'}});
     * matrix.mainDiagonalStream().toArray();  // returns ['a', 'e', 'i']
     * matrix.mainDiagonalStream().sum();      // returns 303
     *
     * CharMatrix.empty().mainDiagonalStream().count(); // returns 0 (empty stream)
     * CharMatrix nonSquare = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * nonSquare.mainDiagonalStream().toArray(); // returns ['a', 'e']
     * }</pre>
     *
     * @return a CharStream of main-diagonal elements, or an empty stream if the matrix is empty
     */
    @Override
    public CharStream mainDiagonalStream() {
        final int diagonalLength = diagonalLength();

        if (diagonalLength == 0) {
            return CharStream.empty();
        }

        // Delegate to a static helper so the iterator does not capture this matrix and clears rows on exhaustion.
        return mainDiagonalStream(a, diagonalLength);
    }

    /**
     * Creates a live {@link CharStream} over the main diagonal without capturing the enclosing matrix.
     *
     * @param backingRows the matrix's backing rows
     * @param diagonalLength the positive diagonal length
     * @return a stream of main-diagonal elements
     */
    private static CharStream mainDiagonalStream(final char[][] backingRows, final int diagonalLength) {
        return CharStream.of(new RowsBackedCharIterator(backingRows) {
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
            public char nextChar() throws NoSuchElementException {
                if (cursor >= diagonalLength) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int idx = cursor++;
                final char result = rows[idx][idx];

                if (cursor >= diagonalLength) {
                    rows = null;
                }

                return result;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0 || cursor >= diagonalLength) {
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
            public char[] toArray() {
                final int start = cursor;
                final int len = diagonalLength - start;

                if (len == 0) {
                    rows = null;
                    return new char[0];
                }

                final char[][] localRows = rows;
                final char[] result = new char[len];

                for (int i = 0; i < len; i++) {
                    final int idx = start + i;
                    result[i] = localRows[idx][idx];
                }

                cursor = diagonalLength;
                rows = null;
                return result;
            }

            @Override
            public CharList toList() {
                return CharList.of(toArray());
            }
        });
    }

    /**
     * Returns a stream of elements on the anti-diagonal (upper-right to lower-left).
     * Rectangular matrices are supported; the stream length is {@code min(rowCount, columnCount)}.
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does not
     * snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}, {'g', 'h', 'i'}});
     * matrix.antiDiagonalStream().toArray();  // returns ['c', 'e', 'g']
     * matrix.antiDiagonalStream().sum();      // returns 303
     *
     * CharMatrix.empty().antiDiagonalStream().count(); // returns 0 (empty stream)
     * CharMatrix nonSquare = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * nonSquare.antiDiagonalStream().toArray(); // returns ['c', 'e']
     * }</pre>
     *
     * @return a CharStream of anti-diagonal elements, or an empty stream if the matrix is empty
     */
    @Override
    public CharStream antiDiagonalStream() {
        final int diagonalLength = diagonalLength();

        if (diagonalLength == 0) {
            return CharStream.empty();
        }

        // Delegate to a static helper so the iterator does not capture this matrix and clears rows on exhaustion.
        return antiDiagonalStream(a, columnCount, diagonalLength);
    }

    /**
     * Creates a live {@link CharStream} over the anti-diagonal without capturing the enclosing matrix.
     *
     * @param backingRows the matrix's backing rows
     * @param columnCount the positive column count
     * @param diagonalLength the positive diagonal length
     * @return a stream of anti-diagonal elements
     */
    private static CharStream antiDiagonalStream(final char[][] backingRows, final int columnCount, final int diagonalLength) {
        return CharStream.of(new RowsBackedCharIterator(backingRows) {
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
            public char nextChar() throws NoSuchElementException {
                if (cursor >= diagonalLength) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int idx = cursor++;
                final char result = rows[idx][columnCount - idx - 1];

                if (cursor >= diagonalLength) {
                    rows = null;
                }

                return result;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0 || cursor >= diagonalLength) {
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
            public char[] toArray() {
                final int start = cursor;
                final int len = diagonalLength - start;

                if (len == 0) {
                    rows = null;
                    return new char[0];
                }

                final char[][] localRows = rows;
                final char[] result = new char[len];
                final int lastCol = columnCount - 1;

                for (int i = 0; i < len; i++) {
                    final int idx = start + i;
                    result[i] = localRows[idx][lastCol - idx];
                }

                cursor = diagonalLength;
                rows = null;
                return result;
            }

            @Override
            public CharList toList() {
                return CharList.of(toArray());
            }
        });
    }

    /**
     * Returns a stream of all elements in this matrix, traversed in row-major order (left to right, top to bottom).
     * Elements are streamed row by row from the top-left corner to the bottom-right corner.
     *
     * <p>This method is useful for processing all matrix elements sequentially
     * without concern for their row/column positions. The stream supports all
     * standard CharStream operations including sum, average, filter, map, etc.</p>
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does not
     * snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * matrix.rowMajorStream().toArray();    // returns ['a', 'b', 'c', 'd']
     * matrix.rowMajorStream().sum();        // returns 394
     *
     * CharMatrix.empty().rowMajorStream().count();                // returns 0 (empty stream)
     * CharMatrix.wrap(new char[][] {{'x'}}).rowMajorStream().sum(); // returns 120 (single element)
     * }</pre>
     *
     * @return a CharStream of all elements in row-major order, or an empty stream if the matrix is empty
     */
    @Override
    public CharStream rowMajorStream() {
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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}, {'e', 'f'}});
     * matrix.rowMajorStream(1, 3).toArray(); // returns ['c', 'd', 'e', 'f']
     * matrix.rowMajorStream(0, 2).toArray(); // returns ['a', 'b', 'c', 'd']
     *
     * matrix.rowMajorStream(1, 1).count();  // returns 0 (empty range)
     * matrix.rowMajorStream(0, 5);          // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @return a CharStream of elements from the specified row range, or an empty stream if the range is empty or the matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount}, or {@code fromRowIndex > toRowIndex}
     */
    @Override
    public CharStream rowMajorStream(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex || isEmpty()) {
            return CharStream.empty();
        }

        // Delegate to a static helper so the iterator does not capture this matrix and clears rows on exhaustion.
        return rowMajorStream(a, columnCount, fromRowIndex, toRowIndex);
    }

    /**
     * Creates a live row-major {@link CharStream} over a validated row range without capturing the enclosing matrix.
     *
     * @param backingRows the matrix's backing rows
     * @param columnCount the positive column count
     * @param fromRowIndex the starting row index, inclusive
     * @param toRowIndex the ending row index, exclusive
     * @return a row-major stream of elements
     */
    private static CharStream rowMajorStream(final char[][] backingRows, final int columnCount, final int fromRowIndex, final int toRowIndex) {
        return CharStream.of(new RowsBackedCharIterator(backingRows) {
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
            public char nextChar() throws NoSuchElementException {
                if (i >= toRowIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final char result = rows[i][j++];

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
                if (n <= 0 || i >= toRowIndex) {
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
             * {@inheritDoc}
             *
             * @throws IllegalStateException if the number of remaining elements exceeds {@link Integer#MAX_VALUE};
             *         no elements are consumed
             */
            @Override
            public char[] toArray() throws IllegalStateException {
                final int len = toArrayLength((long) (toRowIndex - i) * columnCount - j);

                if (len == 0) {
                    rows = null;
                    return new char[0];
                }

                final char[][] localRows = rows;
                final char[] c = new char[len];
                int row = i;
                int col = j;
                int k = 0;

                while (k < len) {
                    final int chunk = Math.min(columnCount - col, len - k);
                    System.arraycopy(localRows[row], col, c, k, chunk);
                    k += chunk;
                    col += chunk;

                    if (col >= columnCount) {
                        row++;
                        col = 0;
                    }
                }

                i = row;
                j = col;
                rows = null;
                return c;
            }

            /**
             * {@inheritDoc}
             *
             * @throws IllegalStateException if more than {@code Integer.MAX_VALUE} elements remain;
             *         no elements are consumed
             */
            @Override
            public CharList toList() throws IllegalStateException {
                return CharList.of(toArray());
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
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does not
     * snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * matrix.columnMajorStream().toArray();      // returns ['a', 'c', 'b', 'd'] (column-major)
     * matrix.columnMajorStream().sum();          // returns 394
     *
     * CharMatrix.empty().columnMajorStream().count();                // returns 0 (empty stream)
     * CharMatrix.wrap(new char[][] {{'x'}}).columnMajorStream().sum(); // returns 120 (single element)
     * }</pre>
     *
     * @return a CharStream of all elements in column-major order, or an empty stream if the matrix is empty
     */
    @Override
    public CharStream columnMajorStream() {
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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * matrix.columnMajorStream(1, 3).toArray();  // returns ['b', 'e', 'c', 'f']
     * matrix.columnMajorStream(0, 2).toArray();  // returns ['a', 'd', 'b', 'e']
     *
     * matrix.columnMajorStream(1, 1).count();    // returns 0 (empty range)
     * matrix.columnMajorStream(0, 5);            // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * }</pre>
     *
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a CharStream of elements from the specified column range in column-major order,
     *         or an empty stream if the range is empty or the matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
     */
    @Override
    public CharStream columnMajorStream(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex || isEmpty()) {
            return CharStream.empty();
        }

        // Delegate to a static helper so the iterator does not capture this matrix and clears rows on exhaustion.
        return columnMajorStream(a, rowCount, fromColumnIndex, toColumnIndex);
    }

    /**
     * Creates a live column-major {@link CharStream} over a validated column range without capturing the enclosing matrix.
     *
     * @param backingRows the matrix's backing rows
     * @param rowCount the positive row count
     * @param fromColumnIndex the starting column index, inclusive
     * @param toColumnIndex the ending column index, exclusive
     * @return a column-major stream of elements
     */
    private static CharStream columnMajorStream(final char[][] backingRows, final int rowCount, final int fromColumnIndex, final int toColumnIndex) {
        return CharStream.of(new RowsBackedCharIterator(backingRows) {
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
            public char nextChar() throws NoSuchElementException {
                if (j >= toColumnIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final char result = rows[i++][j];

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
                if (n <= 0 || j >= toColumnIndex) {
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
             * {@inheritDoc}
             *
             * @throws IllegalStateException if the number of remaining elements exceeds {@link Integer#MAX_VALUE};
             *         no elements are consumed
             */
            @Override
            public char[] toArray() throws IllegalStateException {
                final int len = toArrayLength((long) (toColumnIndex - j) * rowCount - i);

                if (len == 0) {
                    rows = null;
                    return new char[0];
                }

                final char[][] localRows = rows;
                final char[] c = new char[len];
                int col = j;
                int k = 0;

                if (i > 0) {
                    for (int row = i; row < rowCount; row++) {
                        c[k++] = localRows[row][col];
                    }

                    col++;
                }

                final int fullCols = toColumnIndex - col;

                if (rowCount == 1) {
                    if (fullCols > 0) {
                        System.arraycopy(localRows[0], col, c, k, fullCols);
                    }
                } else if (shouldTileTranspose(rowCount, fullCols)) {
                    // Strip-mine columns outer and rows inner in 32x32 tiles so source row slices and the 32
                    // active write cache lines in c stay L1-resident across wide or tall matrices.
                    for (int col0 = col; col0 < toColumnIndex;) {
                        final int colEnd = toColumnIndex - col0 > TRANSPOSE_TILE_SIZE ? col0 + TRANSPOSE_TILE_SIZE : toColumnIndex;

                        for (int row0 = 0; row0 < rowCount;) {
                            final int rowEnd = rowCount - row0 > TRANSPOSE_TILE_SIZE ? row0 + TRANSPOSE_TILE_SIZE : rowCount;

                            for (int row = row0; row < rowEnd; row++) {
                                final char[] srcRow = localRows[row];
                                int dest = k + row;

                                for (int cc = col0; cc < colEnd; cc++, dest += rowCount) {
                                    c[dest] = srcRow[cc];
                                }
                            }

                            row0 = rowEnd;
                        }

                        k += (colEnd - col0) * rowCount;
                        col0 = colEnd;
                    }
                } else {
                    for (; col < toColumnIndex; col++) {
                        for (int row = 0; row < rowCount; row++) {
                            c[k++] = localRows[row][col];
                        }
                    }
                }

                i = 0;
                j = toColumnIndex;
                rows = null;
                return c;
            }

            /**
             * {@inheritDoc}
             *
             * @throws IllegalStateException if more than {@code Integer.MAX_VALUE} elements remain;
             *         no elements are consumed
             */
            @Override
            public CharList toList() throws IllegalStateException {
                return CharList.of(toArray());
            }
        });
    }

    /**
     * Returns a stream of CharStream objects, where each CharStream represents a complete row.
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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}, {'e', 'f'}});
     * matrix.rowStreams().count();            // returns 3 (one stream per row)
     * matrix.rowStreams()
     *     .mapToInt(row -> row.sum())
     *     .toArray();                         // returns [195, 199, 203]
     *
     * CharMatrix.empty().rowStreams().count();                       // returns 0 (no rows)
     * CharMatrix.wrap(new char[][] {{'a', 'b'}}).rowStreams().count(); // returns 1 (single row)
     * }</pre>
     *
     * @return a Stream of CharStream objects, one for each row in the matrix,
     *         or an empty stream when there are no rows (an {@code N x 0} matrix still yields one
     *         empty stream per row)
     * @see #rowMajorStream(int, int)
     */
    @Override
    public Stream<CharStream> rowStreams() {
        return rowStreams(0, rowCount);
    }

    /**
     * Returns a stream of CharStream objects for a range of rows.
     * Each CharStream in the result represents a complete row within the specified range.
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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}, {'e', 'f'}});
     * matrix.rowStreams(1, 3).count();        // returns 2 (rows 1 and 2)
     * matrix.rowStreams(0, 2)
     *     .mapToInt(row -> row.max().orElse((char) 0))
     *     .toArray();                         // returns [98, 100]
     *
     * matrix.rowStreams(1, 1).count();        // returns 0 (empty range)
     * matrix.rowStreams(0, 5);                // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @return a Stream of CharStream objects for the specified row range,
     *         or an empty stream when the range is empty (an {@code N x 0} matrix still yields one
     *         empty stream per row in the range)
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     */
    @Override
    public Stream<CharStream> rowStreams(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex) {
            return Stream.empty();
        }

        if (columnCount == 0) {
            return emptyInnerStreams(toRowIndex - fromRowIndex, CharStream.class, CharStream::empty);
        }

        // Delegate to a static helper so the iterator does not capture this matrix and clears rows on exhaustion.
        return rowStreams(a, fromRowIndex, toRowIndex);
    }

    /**
     * Creates a stream of live row {@link CharStream}s without capturing the enclosing matrix.
     *
     * @param backingRows the matrix's backing rows
     * @param fromRowIndex the starting row index, inclusive
     * @param toRowIndex the ending row index, exclusive
     * @return a stream of per-row {@link CharStream}s
     */
    private static Stream<CharStream> rowStreams(final char[][] backingRows, final int fromRowIndex, final int toRowIndex) {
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
            public CharStream next() throws NoSuchElementException {
                if (cursor >= toRowIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final CharStream stream = CharStream.of(rows[cursor++]);

                if (cursor >= toRowIndex) {
                    rows = null;
                }

                return stream;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0 || cursor >= toRowIndex) {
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
            public List<CharStream> toList() {
                final int len = toRowIndex - cursor;
                final List<CharStream> result = new ArrayList<>(len);

                if (len > 0) {
                    final char[][] localRows = rows;

                    while (cursor < toRowIndex) {
                        result.add(CharStream.of(localRows[cursor++]));
                    }

                    rows = null;
                }

                return result;
            }

            /**
             * {@inheritDoc}
             *
             * @throws NullPointerException if {@code c} is {@code null}; no elements are consumed
             * @throws ArrayStoreException if a stream cannot be stored in {@code c}; that element remains unconsumed
             */
            @SuppressWarnings("unchecked")
            @Override
            public <A> A[] toArray(A[] c) throws NullPointerException, ArrayStoreException {
                final int len = toRowIndex - cursor;
                c = prepareStreamArray(c, len, CharStream.class, () -> CharStream.of(rows[cursor]));

                if (len > 0) {
                    final char[][] localRows = rows;

                    for (int i = 0; i < len; i++) {
                        c[i] = (A) CharStream.of(localRows[cursor]);
                        cursor++;
                    }

                    rows = null;
                }

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }
        });
    }

    /**
     * Returns a stream of CharStream objects, where each CharStream represents a complete column.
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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * matrix.columnStreams().count();         // returns 3 (one stream per column)
     * matrix.columnStreams()
     *     .mapToInt(col -> col.sum())
     *     .toArray();                         // returns [197, 199, 201]
     *
     * CharMatrix.empty().columnStreams().count();                          // returns 0 (no columns)
     * CharMatrix.wrap(new char[][] {{'a'}, {'b'}}).columnStreams().count();  // returns 1 (single column)
     * }</pre>
     *
     * @return a Stream of CharStream objects, one for each column in the matrix,
     *         or an empty stream when there are no columns (a {@code 0 x N} matrix still yields one
     *         empty stream per column)
     * @see #columnMajorStream(int, int)
     */
    @Override
    public Stream<CharStream> columnStreams() {
        return columnStreams(0, columnCount);
    }

    /**
     * Returns a stream of CharStream objects for a range of columns.
     * Each CharStream in the result represents a complete column within the specified range.
     *
     * <p>This method allows for processing a subset of columns
     * while maintaining the ability to work with complete columns as individual streams.</p>
     *
     * <p>Each inner stream reads its column from this matrix as it is consumed, so later cell changes
     * and row swaps are visible.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'}, {'d', 'e', 'f'}});
     * matrix.columnStreams(1, 3).count();     // returns 2 (columns 1 and 2)
     * matrix.columnStreams(0, 2)
     *     .mapToInt(col -> col.sum())
     *     .toArray();                         // returns [197, 199]
     *
     * matrix.columnStreams(1, 1).count();     // returns 0 (empty range)
     * matrix.columnStreams(0, 5);             // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * }</pre>
     *
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a Stream of CharStream objects for the specified column range,
     *         with empty inner streams when the matrix has no rows
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
     */
    @Override
    public Stream<CharStream> columnStreams(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex) {
            return Stream.empty();
        }

        if (rowCount == 0) {
            return emptyInnerStreams(toColumnIndex - fromColumnIndex, CharStream.class, CharStream::empty);
        }

        // Delegate to a static helper so the iterator does not capture this matrix and clears rows on exhaustion.
        return columnStreams(a, rowCount, fromColumnIndex, toColumnIndex);
    }

    /**
     * Creates a stream of live column {@link CharStream}s without capturing the enclosing matrix.
     *
     * @param backingRows the matrix's backing rows
     * @param rowCount the positive row count
     * @param fromColumnIndex the starting column index, inclusive
     * @param toColumnIndex the ending column index, exclusive
     * @return a stream of per-column {@link CharStream}s
     */
    private static Stream<CharStream> columnStreams(final char[][] backingRows, final int rowCount, final int fromColumnIndex, final int toColumnIndex) {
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
            public CharStream next() throws NoSuchElementException {
                if (cursor >= toColumnIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final CharStream stream = columnStream(rows, rowCount, cursor++);

                if (cursor >= toColumnIndex) {
                    rows = null;
                }

                return stream;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0 || cursor >= toColumnIndex) {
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
            public List<CharStream> toList() {
                final int len = toColumnIndex - cursor;
                final List<CharStream> result = new ArrayList<>(len);

                if (len > 0) {
                    final char[][] localRows = rows;

                    while (cursor < toColumnIndex) {
                        result.add(columnStream(localRows, rowCount, cursor++));
                    }

                    rows = null;
                }

                return result;
            }

            /**
             * {@inheritDoc}
             *
             * @throws NullPointerException if {@code c} is {@code null}; no elements are consumed
             * @throws ArrayStoreException if a stream cannot be stored in {@code c}; that element remains unconsumed
             */
            @SuppressWarnings("unchecked")
            @Override
            public <A> A[] toArray(A[] c) throws NullPointerException, ArrayStoreException {
                final int len = toColumnIndex - cursor;
                c = prepareStreamArray(c, len, CharStream.class, () -> columnStream(rows, rowCount, cursor));

                if (len > 0) {
                    final char[][] localRows = rows;

                    for (int i = 0; i < len; i++) {
                        c[i] = (A) columnStream(localRows, rowCount, cursor);
                        cursor++;
                    }

                    rows = null;
                }

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }
        });
    }

    /**
     * Returns a live {@link CharStream} over the elements in {@code columnIndex} without capturing
     * the enclosing matrix.
     *
     * @param backingRows the matrix's backing rows
     * @param rowCount the positive row count
     * @param columnIndex the validated column index
     * @return a stream traversing rows {@code 0..rowCount - 1} at {@code columnIndex}
     */
    private static CharStream columnStream(final char[][] backingRows, final int rowCount, final int columnIndex) {
        return CharStream.of(new RowsBackedCharIterator(backingRows) {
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
            public char nextChar() throws NoSuchElementException {
                if (cursor >= rowCount) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final char result = rows[cursor++][columnIndex];

                if (cursor >= rowCount) {
                    rows = null;
                }

                return result;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0 || cursor >= rowCount) {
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
            public char[] toArray() {
                final int start = cursor;
                final int len = rowCount - start;

                if (len == 0) {
                    rows = null;
                    return new char[0];
                }

                final char[][] localRows = rows;
                final char[] result = new char[len];

                for (int i = 0; i < len; i++) {
                    result[i] = localRows[start + i][columnIndex];
                }

                cursor = rowCount;
                rows = null;
                return result;
            }

            @Override
            public CharList toList() {
                return CharList.of(toArray());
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
    protected int length(final char[] row) {
        return row == null ? 0 : row.length;
    }

    /**
     * Returns the in-memory byte width of one {@code char} element ({@link Character#BYTES}).
     *
     * @return {@link Character#BYTES} ({@code 2})
     */
    @Override
    int elementBytes() {
        return Character.BYTES;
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
     * or accumulating). Use {@link #map(Throwables.CharUnaryOperator)} to create a new matrix,
     * or {@link #updateAll(Throwables.CharUnaryOperator)} to modify this matrix in place.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * java.util.concurrent.atomic.AtomicInteger count = new java.util.concurrent.atomic.AtomicInteger();
     * matrix.forEach(ch -> count.incrementAndGet());
     * count.get();                // returns 4
     *
     * java.util.concurrent.atomic.AtomicInteger codeUnitSum = new java.util.concurrent.atomic.AtomicInteger();
     * matrix.forEach(codeUnitSum::addAndGet);
     * codeUnitSum.get();          // returns 394 ('a' + 'b' + 'c' + 'd')
     *
     * CharMatrix.empty().forEach(ch -> count.incrementAndGet());
     * count.get();                // still returns 4 (no elements visited)
     * }</pre>
     *
     * @param <E> the type of exception that the action may throw
     * @param action the action to be performed for each element; receives each element value
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a matrix element
     * @see #forEach(int, int, int, int, Throwables.CharConsumer)
     */
    public <E extends Exception> void forEach(final Throwables.CharConsumer<E> action) throws IllegalArgumentException, E {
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
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b', 'c'},
     *                                                 {'d', 'e', 'f'},
     *                                                 {'g', 'h', 'i'}});
     *
     * // Process only the bottom-right 2x2 sub-region (rows 1-2, columns 1-2).
     * StringBuilder sb = new StringBuilder();
     * Matrices.runWithParallelMode(ParallelMode.FORCE_OFF,
     *         () -> matrix.forEach(1, 3, 1, 3, sb::append));
     * sb.toString();              // returns "efhi"
     *
     * // Process the first two rows, last two columns.
     * StringBuilder sb2 = new StringBuilder();
     * Matrices.runWithParallelMode(ParallelMode.FORCE_OFF,
     *         () -> matrix.forEach(0, 2, 1, 3, sb2::append));
     * sb2.toString();             // returns "bcef"
     *
     * matrix.forEach(0, 5, 0, 3, ch -> {}); // throws IndexOutOfBoundsException (toRowIndex > rowCount)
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
            final Throwables.CharConsumer<E> action) throws IndexOutOfBoundsException, IllegalArgumentException, E {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);
        N.checkArgNotNull(action, cs.action);

        if (fromRowIndex == toRowIndex || fromColumnIndex == toColumnIndex) {
            return;
        }

        if (Matrices.shouldRunInParallel(this, ((long) (toRowIndex - fromRowIndex)) * (toColumnIndex - fromColumnIndex))) {
            Matrices.forEachBlockInParallel(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, Character.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final char[] currentRow = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        action.accept(currentRow[j]);
                    }
                }
            });
        } else {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final char[] currentRow = a[i];

                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    action.accept(currentRow[j]);
                }
            }
        }
    }

    /**
     * Renders one row per line using quoted, escaped UTF-16 code units. Control characters,
     * backslash, apostrophe, non-ASCII code units, and surrogate code units therefore cannot alter
     * the output layout or masquerade as delimiters. A zero-row matrix renders as {@code "[]"}.
     *
     * @return the unambiguous multi-line representation of this matrix
     */
    @Override
    String toMultilineString() {
        return escapedString(true);
    }

    /**
     * Renders the validated backing rows using quoted, escaped character values.
     *
     * @param multiline whether to separate rows with line breaks instead of enclosing them in an outer array
     * @return the escaped representation, or {@code "[]"} when this matrix has no rows
     */
    private String escapedString(final boolean multiline) {
        if (rowCount == 0) {
            return "[]";
        }

        final StringBuilder sb = Objectory.createStringBuilder(estimateStringCapacity(rowCount, elementCount, 5));

        try {
            final String rowSeparator = multiline ? ARRAY_PRINT_SEPARATOR : ", ";

            if (!multiline) {
                sb.append('[');
            }

            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    sb.append(rowSeparator);
                }

                sb.append('[');
                final char[] row = a[i];

                for (int j = 0; j < columnCount; j++) {
                    if (j > 0) {
                        sb.append(", ");
                    }

                    appendEscapedChar(sb, row[j]);
                }

                sb.append(']');
            }

            if (!multiline) {
                sb.append(']');
            }

            return sb.toString();
        } finally {
            Objectory.recycle(sb);
        }
    }

    /**
     * Appends a quoted, escaped character to the supplied output.
     *
     * @param output the non-null destination
     * @param value the non-null {@link Character} to append
     * @throws IllegalArgumentException if {@code output} or {@code value} is {@code null}
     * @throws ClassCastException if {@code value} is not a {@code Character}
     * @throws RuntimeException if {@code output} rejects an append operation
     * @throws IOException if {@code output} fails while appending the escaped character
     */
    @Override
    protected void appendElementForOutput(final Appendable output, final Object value)
            throws IllegalArgumentException, ClassCastException, RuntimeException, IOException {
        N.checkArgNotNull(output, cs.output);
        N.checkArgNotNull(value, cs.value);

        appendEscapedCharUnchecked(output, (Character) value);
    }

    /**
     * Appends one escaped, single-quoted character literal to an already-validated destination.
     *
     * @param output the non-null destination
     * @param value the character to append
     * @throws IOException if {@code output} fails while appending
     */
    static void appendEscapedCharUnchecked(final Appendable output, final char value) throws IOException {
        output.append('\'');

        switch (value) {
            case '\b':
                output.append("\\b");
                break;
            case '\t':
                output.append("\\t");
                break;
            case '\n':
                output.append("\\n");
                break;
            case '\f':
                output.append("\\f");
                break;
            case '\r':
                output.append("\\r");
                break;
            case '\'':
                output.append("\\'");
                break;
            case '\\':
                output.append("\\\\");
                break;
            default:
                if (value >= 0x20 && value <= 0x7e) {
                    output.append(value);
                } else {
                    // Render one UTF-16 code unit at a time. In particular, lone surrogates remain
                    // visible and valid surrogate pairs are never silently interpreted as code points.
                    output.append('\\').append('u');
                    output.append(HEX_DIGITS[value >>> 12]);
                    output.append(HEX_DIGITS[(value >>> 8) & 0xf]);
                    output.append(HEX_DIGITS[(value >>> 4) & 0xf]);
                    output.append(HEX_DIGITS[value & 0xf]);
                }
        }

        output.append('\'');
    }

    /**
     * Appends one escaped, single-quoted character literal directly to a {@link StringBuilder},
     * avoiding interface dispatch and checked {@link IOException} handling in hot loops.
     *
     * @param sb the non-null destination builder
     * @param value the character to append
     */
    static void appendEscapedChar(final StringBuilder sb, final char value) {
        switch (value) {
            case '\b':
                sb.append("'\\b'");
                break;
            case '\t':
                sb.append("'\\t'");
                break;
            case '\n':
                sb.append("'\\n'");
                break;
            case '\f':
                sb.append("'\\f'");
                break;
            case '\r':
                sb.append("'\\r'");
                break;
            case '\'':
                sb.append("'\\''");
                break;
            case '\\':
                sb.append("'\\\\'");
                break;
            default:
                if (value >= 0x20 && value <= 0x7e) {
                    sb.append('\'').append(value).append('\'');
                } else {
                    sb.append("'\\u");
                    sb.append(HEX_DIGITS[value >>> 12]);
                    sb.append(HEX_DIGITS[(value >>> 8) & 0xf]);
                    sb.append(HEX_DIGITS[(value >>> 4) & 0xf]);
                    sb.append(HEX_DIGITS[value & 0xf]);
                    sb.append('\'');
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
     * CharMatrix m1 = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * CharMatrix m2 = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * boolean sameHash = m1.hashCode() == m2.hashCode(); // true (equal matrices share a hash code)
     *
     * CharMatrix m3 = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'x'}});
     * boolean sameHashForDifferentContent = m1.hashCode() == m3.hashCode(); // false for these values
     * CharMatrix.empty().hashCode();                                        // returns a stable hash for the empty matrix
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

        for (final char[] row : a) {
            result = 31 * result + java.util.Arrays.hashCode(row);
        }

        return result;
    }

    /**
     * Compares this matrix to the specified object for equality.
     * Returns {@code true} if the given object is also a {@code CharMatrix} with the same dimensions
     * and all corresponding elements are equal. Returns {@code false} for any other type
     * (including primitive matrices of different element types).
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix m1 = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * CharMatrix m2 = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * m1.equals(m2);                          // returns true (same shape and elements)
     *
     * CharMatrix m3 = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'x'}});
     * m1.equals(m3);                          // returns false (different element)
     * m1.equals(null);                        // returns false
     * m1.equals("not a matrix");              // returns false (different type)
     * }</pre>
     *
     * @param obj the object to compare with; may be {@code null}
     * @return {@code true} if {@code obj} is a {@code CharMatrix} with identical shape and elements,
     *         {@code false} otherwise
     */
    @Override
    public boolean equals(final Object obj) {
        if (this == obj) {
            return true;
        }

        if (obj instanceof final CharMatrix another) {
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
     * Returns a compact diagnostic representation with every UTF-16 code unit quoted and escaped.
     * Printable ASCII characters ({@code 0x20} through {@code 0x7E}) other than {@code '\''} and {@code '\\'}
     * appear directly; {@code '\''}, {@code '\\'}, common control escapes, and every other code unit use
     * Java-style escapes. For example, a newline is rendered as a backslash followed by {@code n},
     * and a surrogate is rendered as a four-digit hexadecimal escape. Any zero-row matrix
     * (including {@code 0 x N} with {@code N > 0}) renders as {@code "[]"}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', '\n'}, {'\'', '\\'}});
     * matrix.toString();             // returns "[['a', '\\n'], ['\\'', '\\\\']]"
     *
     * CharMatrix.empty().toString(); // returns "[]"
     * }</pre>
     *
     * @return an unambiguous two-dimensional representation of this matrix, or {@code "[]"} if this matrix has no rows
     * @see #println()
     */
    @Override
    public String toString() {
        return escapedString(false);
    }

    /**
     * Base class for this class's stream iterators. The backing rows are passed to the constructor rather than captured by
     * an anonymous subclass: javac keeps every captured local in a hidden final field, so an iterator that read
     * {@code backingRows} directly (even only to initialize {@code rows}) kept the whole backing array reachable after it
     * cleared {@code rows} on exhaustion. A superclass constructor argument is not captured.
     */
    private abstract static class RowsBackedCharIterator extends CharIteratorEx {
        /** The backing rows, or {@code null} once the iterator no longer needs them. */
        char[][] rows;

        RowsBackedCharIterator(final char[][] rows) {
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
        char[][] rows;

        RowsBackedObjIterator(final char[][] rows) {
            this.rows = rows;
        }
    }
}
