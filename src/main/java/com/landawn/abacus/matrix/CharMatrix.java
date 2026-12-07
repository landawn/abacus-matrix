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
 * explicit fill value. Arithmetic operations (e.g. {@link #add(CharMatrix)}, {@link #subtract(CharMatrix)},
 * {@link #matrixMultiply(CharMatrix)}) compute results on the unsigned 16-bit code unit as {@code int} and cast
 * back to {@code char}, so values wrap modulo {@code 65536} (the range {@code [0, 65535]}); for example
 * {@code 'a' + 1 == 'b'} and adding {@code 1} to a cell holding {@code (char) 65535} wraps the cell to {@code 0}.</p>
 *
 * <p><b>Aggregations:</b> this class does not provide dedicated reduction methods such as
 * {@code sum()}, {@code min()}, {@code max()} or {@code average()}. Compute such aggregations
 * through the streaming API instead &mdash; for example {@code rowMajorStream().sum()} over all
 * elements, or {@code rowStreams()} / {@code columnStreams()} for per-row or per-column reductions.
 * {@code CharStream.sum()} returns an {@code int} and throws {@link ArithmeticException} when the
 * total does not fit, which can happen once more than 32,768 elements are summed; use
 * {@code rowMajorStream().summaryStatistics().getSum()} for an exact {@code long} total.</p>
 *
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
    static final int BOUND = Character.MAX_VALUE + 1;
    /** The shared {@code 0 x 0} char matrix returned by {@link #empty()} and public empty-array factories. */
    private static final CharMatrix EMPTY_CHAR_MATRIX = new CharMatrix(new char[0][0]);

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
        super(N.checkArgNotNull(a, "Matrix array cannot be null"), char.class);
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
        super(N.checkArgNotNull(a, "Matrix array cannot be null"), char.class, columnCount);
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
        super(N.checkArgNotNull(a, "Matrix array cannot be null"), char.class, columnCount, rowsAreKnownDistinct);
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
     * @param a the two-dimensional char array to wrap, or empty for an empty matrix; must not be {@code null}
     * @return a new matrix sharing {@code a}'s rows, or the shared empty matrix if {@code a} is empty
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row of {@code a} is {@code null}, or if the rows have
     *         different lengths (i.e. the array is not rectangular), or if two positions reference the same row array
     */
    public static CharMatrix wrap(final char[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, "Matrix array cannot be null");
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
     * @param a the two-dimensional char array to copy, or empty for an empty matrix; must not be {@code null}
     * @return a new {@code CharMatrix} backed by a deep copy of {@code a}, or the shared empty matrix if {@code a} is empty
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row of {@code a} is {@code null}, or if the rows have
     *         different lengths (i.e. the array is not rectangular)
     * @see #wrap(char[]...)
     * @see #copy()
     */
    public static CharMatrix copyOf(final char[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, "Matrix array cannot be null");

        if (a.length == 0) {
            return EMPTY_CHAR_MATRIX;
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
            for (int i = 0; i < len; i++) {
                rows[i] = new char[0];
            }
        } else {
            for (int i = 0; i < len; i++) {
                rows[i] = rows[i].clone();
            }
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
            final int fullQuads = columnCount & ~3;

            // Unpack four uniform 16-bit chars per 64-bit draw to reduce RNG calls by 4x.
            for (final char[] row : a) {
                int j = 0;

                for (; j < fullQuads; j += 4) {
                    final long bits = rng.nextLong();
                    row[j] = (char) bits;
                    row[j + 1] = (char) (bits >>> 16);
                    row[j + 2] = (char) (bits >>> 32);
                    row[j + 3] = (char) (bits >>> 48);
                }

                if (j < columnCount) {
                    long bits = rng.nextLong();

                    for (; j < columnCount; j++) {
                        row[j] = (char) bits;
                        bits >>>= 16;
                    }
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
     *         or an empty matrix if {@code mainDiagonal} is empty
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
     *         or an empty matrix if {@code antiDiagonal} is empty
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
     * @return a square matrix with the specified diagonals, or an empty matrix when both supplied diagonals are empty or one is {@code null} and the other is empty
     * @throws IllegalArgumentException if both {@code mainDiagonal} and {@code antiDiagonal} are {@code null}, or if both arrays are non-empty and have different lengths
     * @see #ofMainDiagonal(char[])
     * @see #ofAntiDiagonal(char[])
     */
    public static CharMatrix ofDiagonals(final char[] mainDiagonal, final char[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgument(mainDiagonal != null || antiDiagonal != null, "Both 'mainDiagonal' and 'antiDiagonal' can't be null");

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

        if (Matrices.shouldRunInParallel(x)) {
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
     * Creates a new CharMatrix by applying a transformation function to each element.
     * The original matrix is not modified; a new matrix with transformed values is returned.
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When this operation is not parallelized, elements are processed in row-major order; when it is
     * parallelized, the encounter order is unspecified.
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
     * @return a new CharMatrix with transformed values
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
     * Creates a new Matrix by applying a function that converts char values to objects of type R.
     *
     * <p>This operation may be executed in parallel for better performance on large matrices. If parallelized, the supplied function must be thread-safe.
     * When this operation is not parallelized, elements are processed in row-major order; when it is
     * parallelized, the encounter order is unspecified.</p>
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
     * @return a new {@link Matrix Matrix&lt;R&gt;} containing the mapped values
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
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * @return a new CharMatrix with the specified dimensions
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
     * @return a new CharMatrix with the specified dimensions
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
     * @return a new CharMatrix with dimensions {@code (padTop + rowCount + padBottom) × (padLeft + columnCount + padRight)}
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
     * @return a new CharMatrix with dimensions {@code (padTop + rowCount + padBottom) × (padLeft + columnCount + padRight)}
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
     * @return a new CharMatrix with each row reversed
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
     * @return a new matrix that is a vertical flip of this matrix (rows in reversed order)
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
     *         an {@code N x 0} matrix becomes {@code 0 x N} and a {@code 0 x N} matrix becomes {@code N x 0}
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
            // Cache-blocked tiling keeps both source rows and destination rows resident in L1/L2 cache,
            // including tall or wide rectangular matrices where only one axis exceeds the threshold.
            for (int j0 = 0; j0 < rowCount;) {
                final int jMax = rowCount - j0 > TRANSPOSE_TILE_SIZE ? j0 + TRANSPOSE_TILE_SIZE : rowCount;

                for (int i0 = 0; i0 < columnCount;) {
                    final int iMax = columnCount - i0 > TRANSPOSE_TILE_SIZE ? i0 + TRANSPOSE_TILE_SIZE : columnCount;

                    for (int j = j0; j < jMax; j++) {
                        final char[] srcRow = a[rowCount - j - 1];

                        for (int i = i0; i < iMax; i++) {
                            c[i][j] = srcRow[i];
                        }
                    }

                    i0 = iMax;
                }

                j0 = jMax;
            }
        } else if (rowCount > columnCount) {
            // Keep the smaller dimension in the inner loop so the strided working set is min(rowCount, columnCount) rows.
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
     * @return a new matrix that is this matrix rotated 180 degrees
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
     *         an {@code N x 0} matrix becomes {@code 0 x N} and a {@code 0 x N} matrix becomes {@code N x 0}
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
            // Cache-blocked tiling keeps both source rows and destination rows resident in L1/L2 cache,
            // including tall or wide rectangular matrices where only one axis exceeds the threshold.
            for (int j0 = 0; j0 < rowCount;) {
                final int jMax = rowCount - j0 > TRANSPOSE_TILE_SIZE ? j0 + TRANSPOSE_TILE_SIZE : rowCount;

                for (int i0 = 0; i0 < columnCount;) {
                    final int iMax = columnCount - i0 > TRANSPOSE_TILE_SIZE ? i0 + TRANSPOSE_TILE_SIZE : columnCount;

                    for (int j = j0; j < jMax; j++) {
                        final char[] srcRow = a[j];

                        for (int i = i0; i < iMax; i++) {
                            c[i][j] = srcRow[columnCount - i - 1];
                        }
                    }

                    i0 = iMax;
                }

                j0 = jMax;
            }
        } else if (rowCount > columnCount) {
            // Keep the smaller dimension in the inner loop so the strided working set is min(rowCount, columnCount) rows.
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
     *         becomes {@code 0 x N} and a {@code 0 x N} matrix becomes {@code N x 0}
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
            // Cache-blocked tiling keeps both source rows and destination rows resident in L1/L2 cache,
            // including tall or wide rectangular matrices where only one axis exceeds the threshold.
            for (int j0 = 0; j0 < rowCount;) {
                final int jMax = rowCount - j0 > TRANSPOSE_TILE_SIZE ? j0 + TRANSPOSE_TILE_SIZE : rowCount;

                for (int i0 = 0; i0 < columnCount;) {
                    final int iMax = columnCount - i0 > TRANSPOSE_TILE_SIZE ? i0 + TRANSPOSE_TILE_SIZE : columnCount;

                    for (int j = j0; j < jMax; j++) {
                        final char[] srcRow = a[j];

                        for (int i = i0; i < iMax; i++) {
                            c[i][j] = srcRow[i];
                        }
                    }

                    i0 = iMax;
                }

                j0 = jMax;
            }
        } else if (rowCount > columnCount) {
            // Keep the smaller dimension in the inner loop so the strided working set is min(rowCount, columnCount) rows.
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
     * @return a new {@code CharMatrix} with the specified dimensions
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

        final char[][] c = new char[newRowCount][newColumnCount];

        if (newRowCount == 0 || newColumnCount == 0 || isEmpty()) {
            return wrapResult(c, newColumnCount);
        }

        final int rowLen = (int) Math.min(newRowCount, ceilDiv(elementCount, newColumnCount));

        if (a.length == 1) {
            final char[] srcRow0 = a[0];

            for (int i = 0; i < rowLen; i++) {
                System.arraycopy(srcRow0, i * newColumnCount, c[i], 0, (int) Math.min(newColumnCount, elementCount - (long) i * newColumnCount));
            }
        } else {
            // Both sides advance in row-major order, so the relayout is a sequence of
            // contiguous-run copies tracked by a (srcRow, srcColumn) cursor.
            int srcRow = 0;
            int srcColumn = 0;

            for (int i = 0; i < rowLen; i++) {
                final char[] dstRow = c[i];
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
        if (elementCount > Integer.MAX_VALUE) {
            throw new IllegalStateException("Matrix too large to flatten: " + rowCount + " x " + columnCount);
        }

        if (elementCount == 0) {
            return new CharList();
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
     * zero-length rows, the action is invoked once with an empty array. See
     * {@link Arrays#mutateViaFlatArray(char[][], Throwables.Consumer)} for the exact semantics of the
     * underlying operation.</p>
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
     * @throws ArithmeticException if the number of matrix elements exceeds {@link Integer#MAX_VALUE}
     * @throws E if {@code action} throws while modifying the temporary flattened array
     * @see Arrays#mutateViaFlatArray(char[][], Throwables.Consumer)
     */
    @Override
    public <E extends Exception> void mutateViaFlatArray(final Throwables.Consumer<? super char[], E> action)
            throws IllegalArgumentException, ArithmeticException, E {
        N.checkArgNotNull(action, cs.action);

        Arrays.mutateViaFlatArray(a, action);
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
     * @return a new CharMatrix with dimensions (this.rowCount + other.rowCount) x this.columnCount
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
     * @return a new CharMatrix with dimensions this.rowCount x (this.columnCount + other.columnCount)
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
     * so values wrap modulo {@code 65536} on overflow. If you need a non-wrapping result, call
     * {@link #toIntMatrix()} first and add there.</p>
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
     * @return a new {@code CharMatrix} containing the element-wise sum
     * @throws IllegalArgumentException if {@code other} is {@code null}, or if the matrices have different shapes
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

        if (Matrices.shouldRunInParallel(this)) {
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
     * Performs element-wise subtraction ({@code this - other}).
     * The matrices must have the same dimensions. The original matrices are not modified.
     *
     * <p><b>&#9888;&#65039; Numeric semantics:</b> this operates on the underlying UTF-16 code-unit values of each
     * {@code char}, not on text (e.g. {@code 'd' - 1} yields {@code 'c'}). If you want explicit integer
     * arithmetic, convert with {@link #toIntMatrix()} first.</p>
     *
     * <p><b>Overflow:</b> each result element is computed as {@code (char) (this[i][j] - other[i][j])},
     * so values wrap modulo {@code 65536} on underflow (a negative {@code int} difference becomes a
     * large {@code char}). If you need a non-wrapping result, call {@link #toIntMatrix()} first and
     * subtract there.</p>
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
     * @throws IllegalArgumentException if {@code other} is {@code null}, or if the matrices have different shapes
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

        if (Matrices.shouldRunInParallel(this)) {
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
     * Performs matrix multiplication (Cayley product) with another matrix.
     * The number of columns in this matrix must equal the number of rows in {@code other}.
     * Result has shape {@code this.rowCount x other.columnCount}. The original matrices are not modified.
     *
     * <p><b>&#9888;&#65039; Numeric semantics:</b> this operates on the underlying UTF-16 code-unit values of each
     * {@code char}, not on text. If you want explicit integer arithmetic, convert with
     * {@link #toLongMatrix()} first (see the overflow note below for why {@link #toIntMatrix()} is not enough).</p>
     *
     * <p><b>Note:</b> This is the linear-algebra matrix product, not element-wise multiplication.
     * For element-wise multiplication use {@link #zipWith(CharMatrix, Throwables.CharBinaryOperator)}.</p>
     *
     * <p><b>Overflow:</b> each accumulation step is performed with {@code char +=}, which promotes to
     * {@code int} for the multiply-add and then casts the running sum back to {@code char}, so any
     * intermediate or final value outside {@code [0, 65535]} wraps modulo {@code 65536}. For inputs
     * that may overflow, convert to long first via {@link #toLongMatrix()} and multiply there; a
     * {@code long} product of {@code char} values cannot overflow. Converting via {@link #toIntMatrix()}
     * is not enough, because a single product of two code units above {@code 46340} already exceeds
     * {@link Integer#MAX_VALUE}.</p>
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
     * @throws IllegalArgumentException if {@code other} is {@code null} or {@code this.columnCount != other.rowCount}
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

            // The sequential kernel below, restricted to one block of result cells.
            Matrices.matrixMultiplyInParallel(rowCount, newColumnCount, Character.BYTES, (fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> {
                for (int i = fromRowIndex; i < toRowIndex; i++) {
                    final char[] row = a[i];
                    final char[] resultRow = result[i];

                    for (int k = 0; k < commonCount; k++) {
                        final char aik = row[k];

                        if (aik == 0) {
                            continue;
                        }

                        final char[] otherRow = otherArray[k];

                        for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                            resultRow[j] += aik * otherRow[j];
                        }
                    }
                }
            });
        } else {
            // i-k-j loop order with hoisted rows: accumulates each result cell in ascending k order,
            // exactly as every block of the parallel kernel does. No cache-blocked variant: a 32 x 64 x 256 tiling measured
            // 1.1-3x slower than this loop at every size tried, up to a 2048 x 2048 (8 MiB) right-hand matrix.
            for (int i = 0; i < rowCount; i++) {
                final char[] row = a[i];
                final char[] resultRow = result[i];

                for (int k = 0; k < columnCount; k++) {
                    final char aik = row[k];

                    if (aik == 0) {
                        continue;
                    }

                    final char[] otherRow = otherArray[k];

                    for (int j = 0; j < newColumnCount; j++) {
                        resultRow[j] += aik * otherRow[j];
                    }
                }
            }
        }

        return wrapResult(result, newColumnCount);
    }

    /**
     * Converts this primitive char matrix to a boxed {@link Matrix Matrix&lt;Character&gt;}.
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
     * @see #unbox(Matrix)
     */
    public Matrix<Character> boxed() {
        final Character[][] c = new Character[rowCount][columnCount];

        if (!isEmpty()) {
            if (Matrices.shouldRunInParallel(this)) {
                Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * Converts this CharMatrix to an IntMatrix.
     * Each char value is widened to its numeric int value (the unsigned 16-bit code unit, in the range 0..65535).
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
     * @return a new IntMatrix with the same dimensions containing the int values of the characters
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
            if (Matrices.shouldRunInParallel(this)) {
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
     * Converts this CharMatrix to a LongMatrix.
     * Each char value is widened to its numeric long value (the unsigned 16-bit code unit, in the range 0..65535).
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
     * @return a new LongMatrix with the same dimensions containing the long values of the characters
     * @see #toIntMatrix()
     * @see #toFloatMatrix()
     * @see #toDoubleMatrix()
     */
    public LongMatrix toLongMatrix() {
        if (rowCount == 0 && columnCount == 0) {
            return LongMatrix.empty();
        }

        final long[][] c = new long[rowCount][columnCount];

        if (!isEmpty()) {
            if (Matrices.shouldRunInParallel(this)) {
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
     * Converts this CharMatrix to a FloatMatrix.
     * Each char value is widened to its numeric float value (the unsigned 16-bit code unit, in the range 0..65535).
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
     * @return a new FloatMatrix with the same dimensions containing the float values of the characters
     * @see #toIntMatrix()
     * @see #toLongMatrix()
     * @see #toDoubleMatrix()
     */
    public FloatMatrix toFloatMatrix() {
        if (rowCount == 0 && columnCount == 0) {
            return FloatMatrix.empty();
        }

        final float[][] c = new float[rowCount][columnCount];

        if (!isEmpty()) {
            if (Matrices.shouldRunInParallel(this)) {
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
     * Converts this CharMatrix to a DoubleMatrix.
     * Each char value is widened to its numeric double value (the unsigned 16-bit code unit, in the range 0..65535).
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
     * @return a new DoubleMatrix with the same dimensions containing the double values of the characters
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
            if (Matrices.shouldRunInParallel(this)) {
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
     * @return a new {@code CharMatrix} with the results of the element-wise operation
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
     * @return a new {@code CharMatrix} with the results of the element-wise operation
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
            public char nextChar() throws NoSuchElementException {
                if (cursor >= toIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int idx = cursor++;
                final char result = rows[idx][idx];

                if (cursor >= toIndex) {
                    rows = null;
                }

                return result;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0 || cursor >= toIndex) {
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
            public char[] toArray() {
                final int start = cursor;
                final int len = toIndex - start;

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

                cursor = toIndex;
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
            public char nextChar() throws NoSuchElementException {
                if (cursor >= toIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int idx = cursor++;
                final char result = rows[idx][columnCount - idx - 1];

                if (cursor >= toIndex) {
                    rows = null;
                }

                return result;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0 || cursor >= toIndex) {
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
            public char[] toArray() {
                final int start = cursor;
                final int len = toIndex - start;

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

                cursor = toIndex;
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

                if (shouldTileTranspose(rowCount, fullCols)) {
                    // Cache-blocked tiling reads contiguous row slices into column-major output slots,
                    // avoiding cache thrashing on large column-major materializations.
                    for (int r0 = 0; r0 < rowCount;) {
                        final int rMax = rowCount - r0 > TRANSPOSE_TILE_SIZE ? r0 + TRANSPOSE_TILE_SIZE : rowCount;

                        for (int c0 = col; c0 < toColumnIndex;) {
                            final int cMax = toColumnIndex - c0 > TRANSPOSE_TILE_SIZE ? c0 + TRANSPOSE_TILE_SIZE : toColumnIndex;

                            for (int r = r0; r < rMax; r++) {
                                final char[] srcRow = localRows[r];
                                int dest = k + (c0 - col) * rowCount + r;

                                for (int cc = c0; cc < cMax; cc++, dest += rowCount) {
                                    c[dest] = srcRow[cc];
                                }
                            }

                            c0 = cMax;
                        }

                        r0 = rMax;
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
            return emptyCharStreams(toRowIndex - fromRowIndex);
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
            public CharStream next() throws NoSuchElementException {
                if (cursor >= toIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final CharStream stream = CharStream.of(rows[cursor++]);

                if (cursor >= toIndex) {
                    rows = null;
                }

                return stream;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0 || cursor >= toIndex) {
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
            public List<CharStream> toList() {
                final int len = toIndex - cursor;
                final List<CharStream> result = new ArrayList<>(len);

                if (len > 0) {
                    final char[][] localRows = rows;

                    while (cursor < toIndex) {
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
                final int len = toIndex - cursor;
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
            return emptyCharStreams(toColumnIndex - fromColumnIndex);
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
            public CharStream next() throws NoSuchElementException {
                if (cursor >= toIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final CharStream stream = columnStream(rows, rowCount, cursor++);

                if (cursor >= toIndex) {
                    rows = null;
                }

                return stream;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0 || cursor >= toIndex) {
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
            public List<CharStream> toList() {
                final int len = toIndex - cursor;
                final List<CharStream> result = new ArrayList<>(len);

                if (len > 0) {
                    final char[][] localRows = rows;

                    while (cursor < toIndex) {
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
                final int len = toIndex - cursor;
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
            public char nextChar() throws NoSuchElementException {
                if (cursor2 >= toIndex2) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final char result = rows[cursor2++][columnIndex];

                if (cursor2 >= toIndex2) {
                    rows = null;
                }

                return result;
            }

            @Override
            public void advance(final long n) {
                if (n <= 0 || cursor2 >= toIndex2) {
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
                final long remaining = toIndex2 - cursor2;
                cursor2 = toIndex2;
                rows = null;
                return remaining;
            }

            @Override
            public char[] toArray() {
                final int start = cursor2;
                final int len = toIndex2 - start;

                if (len == 0) {
                    rows = null;
                    return new char[0];
                }

                final char[][] localRows = rows;
                final char[] result = new char[len];

                for (int i = 0; i < len; i++) {
                    result[i] = localRows[start + i][columnIndex];
                }

                cursor2 = toIndex2;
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
     * Creates a stream yielding {@code count} empty {@link CharStream}s without retaining any matrix storage.
     *
     * @param count the positive number of empty inner streams to yield
     * @return a stream of {@code count} empty {@link CharStream}s
     */
    private static Stream<CharStream> emptyCharStreams(final int count) {
        return Stream.of(new ObjIteratorEx<>() {
            private int remaining = count;

            @Override
            public boolean hasNext() {
                return remaining > 0;
            }

            /**
             * {@inheritDoc}
             *
             * @throws NoSuchElementException if no elements remain in this iterator
             */
            @Override
            public CharStream next() throws NoSuchElementException {
                if (remaining <= 0) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                remaining--;
                return CharStream.empty();
            }

            @Override
            public void advance(final long n) {
                if (n <= 0) {
                    return;
                }

                remaining = n < remaining ? remaining - (int) n : 0;
            }

            @Override
            public long count() {
                final long r = remaining;
                remaining = 0;
                return r;
            }

            @Override
            public List<CharStream> toList() {
                final int len = remaining;
                final List<CharStream> result = new ArrayList<>(len);

                for (int i = 0; i < len; i++) {
                    result.add(CharStream.empty());
                }

                remaining = 0;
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
                final int len = remaining;
                c = prepareStreamArray(c, len, CharStream.class, CharStream::empty);

                for (int i = 0; i < len; i++) {
                    c[i] = (A) CharStream.empty();
                    remaining--;
                }

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }
        });
    }

    /**
     * Returns the length of the given row array.
     * This is a hook called by {@link AbstractMatrix} during construction to determine the column
     * count of each row when validating the rectangular shape of the backing array.
     *
     * @param row the row array to measure; may be {@code null}
     * @return the length of {@code row}, or {@code 0} if {@code row} is {@code null}
     */
    @Override
    protected int length(final char[] row) {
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
     * Appends one UTF-16 code unit with quotes and escapes.
     *
     * @param output the non-null destination
     * @param value the character to append
     * @throws IllegalArgumentException if {@code output} is {@code null}
     * @throws RuntimeException if {@code output} rejects an append operation
     * @throws IOException if {@code output} fails while appending a quote, escape, or character
     */
    static void appendEscapedChar(final Appendable output, final char value) throws IllegalArgumentException, RuntimeException, IOException {
        N.checkArgNotNull(output, cs.output);
        appendEscapedCharUnchecked(output, value);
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
