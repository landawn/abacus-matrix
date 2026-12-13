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
import com.landawn.abacus.util.CharList;
import com.landawn.abacus.util.InternalUtil;
import com.landawn.abacus.util.N;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.u.OptionalChar;
import com.landawn.abacus.util.stream.CharIteratorEx;
import com.landawn.abacus.util.stream.CharStream;
import com.landawn.abacus.util.stream.Stream;

/**
 * A mutable, rectangular matrix of UTF-16 code units with {@code char[][]} storage.
 *
 * <h2>Storage and shape</h2>
 *
 * <p>The constructor and {@link #wrap(char[]...)} require distinct, non-null rows of equal
 * length. They copy the outer array and share the rows. Cell changes are visible in both
 * directions. Replacing a row in the caller's outer array leaves the matrix unchanged.
 * {@link #copyOf(char[]...)} copies each row separately, even when a row appears more than once.</p>
 *
 * <p>Row and column indexes start at zero. {@link #resize(int, int)} and
 * {@link #reshapeAndPad(int, int)} fill new cells with {@code '\0'} (NUL). {@link #reshape(int, int)}
 * preserves the cell count.</p>
 *
 * <p>Maps and conversions allocate independent rows and preserve both dimensions, including
 * {@code 0 x N} and {@code N x 0}. A {@code 0 x 0} primitive result uses the result type's
 * shared {@link #empty()} instance.</p>
 *
 * <h2>Arithmetic and reductions</h2>
 *
 * <p>{@link #add(CharMatrix)} and {@link #subtract(CharMatrix)} operate cell by cell.
 * {@link #matrixMultiply(CharMatrix)} computes row-by-column dot products. Results wrap
 * modulo 2<sup>16</sup> in the unsigned range {@code [0, 65535]}. The corresponding
 * {@link #addExact(CharMatrix)}, {@link #subtractExact(CharMatrix)} and
 * {@link #matrixMultiplyExact(CharMatrix)} methods throw {@link ArithmeticException}
 * if a finished result cell is outside that range.</p>
 *
 * <p>{@link #addWidened(CharMatrix)} and {@link #subtractWidened(CharMatrix)} return an
 * {@link IntMatrix}. {@link #matrixMultiplyWidened(CharMatrix)} returns exact dot products in
 * a {@link LongMatrix}. The {@code map} and {@code zipWith} operators return {@code char}
 * values, so the operator must narrow any {@code int} calculation itself.</p>
 *
 * <p>{@code rowMajorStream().sum()} returns an {@code int} and throws {@link ArithmeticException}
 * on overflow. This can occur with more than 32,768 cells. Use
 * {@code rowMajorStream().summaryStatistics().getSum()} for a {@code long} total with
 * overflow checking. Use
 * {@link #rowStreams()} and {@link #columnStreams()} for per-row and per-column reductions.</p>
 *
 * <h2>Conversions</h2>
 *
 * <p>{@link #boxed()} returns a {@code Matrix<Character>}. {@link #unbox(Matrix)} converts
 * {@code null} cells to {@code '\0'} (NUL). {@link #mapToObj(Throwables.CharFunction, Class)}
 * maps cells to a reference type. Both {@code boxed()} and {@code mapToObj} retain the
 * result element type even for an empty matrix.</p>
 *
 * <p>{@link #toIntMatrix()}, {@link #toLongMatrix()}, {@link #toFloatMatrix()} and
 * {@link #toDoubleMatrix()} preserve every unsigned UTF-16 code unit as a numeric value.</p>
 *
 * <h2>Example</h2>
 *
 * <pre>{@code
 * CharMatrix letters = CharMatrix.wrap(new char[] { 'A', 'B' });
 * IntMatrix codes = letters.toIntMatrix();
 * assert codes.get(0, 0) == 65;
 * assert codes.get(0, 1) == 66;
 * }</pre>
 *
 * @see AbstractMatrix
 * @see Matrices
 * @see Matrix
 * @see BooleanMatrix
 * @see ByteMatrix
 * @see ShortMatrix
 * @see IntMatrix
 * @see LongMatrix
 * @see FloatMatrix
 * @see DoubleMatrix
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

    /** Column strip width for {@link #matrixMultiplyWidened(CharMatrix)} so active {@code long[]} result slices (~16 KB) stay L1-resident. */
    private static final int MATRIX_MULTIPLY_WIDENED_TILE_J = 2048;

    /** Chunk size for packing the right-hand column during matrix-vector multiplication (4 KB of {@code char}s). */
    private static final int MATRIX_VECTOR_PACK_CHUNK = 2048;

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

    /** Returns a zero-filled result for a validated shape, sharing only the 0 x 0 singleton. */
    static CharMatrix newBlankResult(final int rowCount, final int columnCount) {
        return rowCount == 0 && columnCount == 0 ? EMPTY_CHAR_MATRIX : wrapResult(newRows(rowCount, columnCount), columnCount);
    }

    /**
     * Allocates a validated shape one row at a time. This avoids the cost of a
     * multidimensional allocation on tall matrices and keeps zero-length rows distinct.
     */
    static char[][] newRows(final int rowCount, final int columnCount) {
        final char[][] rows = new char[rowCount][];
        for (int i = 0; i < rowCount; i++) {
            rows[i] = new char[columnCount];
        }
        return rows;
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
     * <p><b>&#9888;&#65039; Shared rows:</b> For an input with at least one row (including {@code N x 0}),
     * the outer array is copied while its row arrays remain shared. Cell changes are visible in both
     * directions, but later row replacement in the caller's outer array is not. A zero-row input is
     * canonicalized to the shared empty matrix.</p>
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
     * <p>For an input with at least one row (including {@code N x 0}), unlike {@link #wrap(char[]...)},
     * which copies the outer array but shares the caller's rows, this factory allocates a new outer array
     * and clones every row. Subsequent modifications to {@code a} (or its rows) are therefore <b>not</b>
     * visible through the returned matrix, and vice versa. A zero-row input is canonicalized to the shared
     * empty matrix, so its outer-array identity is not retained.</p>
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

        final char[][] rows = snapshotRectangularRows(a);
        final int columnCount = rows[0].length;

        for (int i = 0; i < rows.length; i++) {
            rows[i] = columnCount == 0 ? new char[0] : rows[i].clone();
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
        checkNonNegativeShape(rowCount, columnCount);

        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        final char[][] a = newRows(rowCount, columnCount);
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
        checkNonNegativeShape(rowCount, columnCount);
        N.checkArgNotNull(randomGenerator, cs.randomGenerator);

        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        // Draw cell (0, 0) before allocating the outer table and first row so a failing generator
        // does not trigger large throwaway allocations.
        final char firstCell = (char) randomGenerator.nextInt(BOUND);
        final char[][] a = new char[rowCount][];
        final char[] firstRow = new char[columnCount];
        firstRow[0] = firstCell;
        for (int j = 1; j < columnCount; j++) {
            firstRow[j] = (char) randomGenerator.nextInt(BOUND);
        }
        a[0] = firstRow;

        for (int i = 1; i < rowCount; i++) {
            final char first = (char) randomGenerator.nextInt(BOUND);
            final char[] row = new char[columnCount];
            row[0] = first;

            for (int j = 1; j < columnCount; j++) {
                row[j] = (char) randomGenerator.nextInt(BOUND);
            }

            a[i] = row;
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
        final char[][] result = newRows(len, len);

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
     * @return a {@code CharMatrix} with the same shape as {@code x}, using the shared {@link #empty()}
     *         instance for {@code 0 x 0} and independent rows for every other shape
     * @throws IllegalArgumentException if {@code x} is {@code null}
     * @throws ClassCastException if an unchecked conversion left a non-null cell of a type other than {@code Character}
     * @see #boxed()
     */
    public static CharMatrix unbox(final Matrix<Character> x) throws IllegalArgumentException, ClassCastException {
        N.checkArgNotNull(x, cs.x);

        if (x.isEmpty()) {
            return newBlankResult(x.rowCount, x.columnCount);
        }

        // An unchecked cast can hide incompatible cells. Mapping checks each value as it
        // goes, allocates rows on demand and stops large parallel batches on failure.
        if (x.elementType != Character.class) {
            return x.mapToChar(value -> value == null ? CHAR_0 : value);
        }

        final int rows = x.rowCount;
        final int cols = x.columnCount;
        final char[][] result = newRows(rows, cols);

        final Character[][] src = x.a;

        if (Matrices.shouldRunInParallel(x, x.elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rows, cols, Character.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final Character[] srcRow = src[i];
                    final char[] dstRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        final Character value = srcRow[j];
                        dstRow[j] = value == null ? CHAR_0 : value;
                    }
                }
            });
        } else {
            for (int i = 0; i < rows; i++) {
                final Character[] srcRow = src[i];
                final char[] dstRow = result[i];

                for (int j = 0; j < cols; j++) {
                    final Character value = srcRow[j];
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
     * matrix.updateRow(0, (Throwables.CharUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (operator is null)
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
     * matrix.updateColumn(0, (Throwables.CharUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (operator is null)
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
     * The operator runs sequentially from top to bottom, once for each of the
     * {@code min(rowCount, columnCount)} diagonal cells. If it throws, this method retains earlier
     * updates and stops without writing the failing cell or any subsequent cell.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * matrix.updateMainDiagonal(c -> Character.toUpperCase(c));
     * matrix.mainDiagonalCopy();   // returns ['A', 'D']
     * matrix.get(0, 1);            // returns 'b' (off-diagonal unchanged)
     * matrix.get(1, 0);            // returns 'c' (off-diagonal unchanged)
     *
     * matrix.updateMainDiagonal((Throwables.CharUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (operator is null)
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
     * The operator runs sequentially from top to bottom, once for each of the
     * {@code min(rowCount, columnCount)} diagonal cells. If it throws, this method retains earlier
     * updates and stops without writing the failing cell or any subsequent cell.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * CharMatrix matrix = CharMatrix.wrap(new char[][] {{'a', 'b'}, {'c', 'd'}});
     * matrix.updateAntiDiagonal(c -> Character.toUpperCase(c));
     * matrix.antiDiagonalCopy();   // returns ['B', 'C']
     * matrix.get(0, 0);            // returns 'a' (off-anti-diagonal unchanged)
     * matrix.get(1, 1);            // returns 'd' (off-anti-diagonal unchanged)
     *
     * matrix.updateAntiDiagonal((Throwables.CharUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (operator is null)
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
            Matrices.forEachCallbackBlock(rowCount, columnCount, Character.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * <p>If {@code mapper} throws or returns {@code null}, completed updates are retained.
     * Sequential traversal stops at the failing cell without writing it. During parallel execution,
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
            Matrices.forEachCallbackBlock(rowCount, columnCount, Character.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
            Matrices.forEachCallbackBlock(rowCount, columnCount, Character.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
            Matrices.forEachCallbackBlock(rowCount, columnCount, Character.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
            return newBlankResult(rowCount, columnCount);
        }

        final char[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final char[][] result = new char[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Character.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final char[] row = rows[i];
                    final char first = mapper.applyAsChar(row[fromCol]);
                    final char[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, char[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsChar(row[j]);
                    }
                }
            });
            return wrapResult(result, cols);
        }

        final char[] firstSrcRow = rows[0];
        final char firstCell = mapper.applyAsChar(firstSrcRow[0]);
        final char[][] result = new char[rowCount][];
        final char[] firstResultRow = new char[cols];
        firstResultRow[0] = firstCell;
        for (int j = 1; j < cols; j++) {
            firstResultRow[j] = mapper.applyAsChar(firstSrcRow[j]);
        }
        result[0] = firstResultRow;

        for (int i = 1; i < rowCount; i++) {
            final char[] row = rows[i];
            final char first = mapper.applyAsChar(row[0]);
            final char[] resultRow = new char[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = mapper.applyAsChar(row[j]);
            }

            result[i] = resultRow;
        }

        return wrapResult(result, cols);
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

        final Class<R> resultElementType = Matrices.normalizeElementType(targetElementType);

        if (isEmpty()) {
            final R[][] emptyResult = ResultRows.newTable(resultElementType, rowCount);
            for (int i = 0; i < rowCount; i++) {
                emptyResult[i] = Matrix.newIndependentRow(resultElementType, 0);
            }
            return Matrix.newResult(emptyResult, null, columnCount);
        }

        final char[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final R[][] result = ResultRows.newTable(resultElementType, rowCount);
            Matrices.forEachCallbackBlock(rowCount, cols, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final char[] row = rows[i];
                    final R first = mapper.apply(row[fromCol]);
                    if (first != null && !resultElementType.isInstance(first)) {
                        throw new ArrayStoreException(first.getClass().getName());
                    }

                    final R[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, resultElementType);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = mapper.apply(row[j]);
                    }
                }
            });
            return Matrix.newResult(result, null, cols);
        }

        final char[] firstSrcRow = rows[0];
        final R firstCell = mapper.apply(firstSrcRow[0]);
        if (firstCell != null && !resultElementType.isInstance(firstCell)) {
            throw new ArrayStoreException(firstCell.getClass().getName());
        }

        final R[][] result = ResultRows.newTable(resultElementType, rowCount);
        final R[] firstResultRow = Matrix.newIndependentRow(resultElementType, cols);
        firstResultRow[0] = firstCell;
        for (int j = 1; j < cols; j++) {
            firstResultRow[j] = mapper.apply(firstSrcRow[j]);
        }
        result[0] = firstResultRow;

        for (int i = 1; i < rowCount; i++) {
            final char[] row = rows[i];
            final R first = mapper.apply(row[0]);
            if (first != null && !resultElementType.isInstance(first)) {
                throw new ArrayStoreException(first.getClass().getName());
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
        copyRowsFrom(destRowIndex, destColumnIndex, source);
    }

    @Override
    void copyRowsForward(final char[][] source, final int destRowIndex, final int destColumnIndex, final int rows, final int columns) {
        for (int i = 0; i < rows; i++) {
            final char[] row = source[i];
            if (row == null || row.length == 0) {
                continue;
            }

            final char[] destination = a[destRowIndex + i];
            if (columns == 1 || row.length == 1) {
                destination[destColumnIndex] = row[0];
            } else if (row != destination || destColumnIndex != 0) {
                System.arraycopy(row, 0, destination, destColumnIndex, Math.min(row.length, columns));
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
        return copyRows(0, rowCount);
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

        if (newColumnCount == columnCount) {
            return copyRows(fromRowIndex, toRowIndex);
        }

        if (newRowCount == 0) {
            return newColumnCount == 0 ? EMPTY_CHAR_MATRIX : wrapResult(new char[0][], newColumnCount);
        }

        if (newColumnCount == 0) {
            return newBlankResult(newRowCount, 0);
        }

        final char[][] c = new char[newRowCount][];

        for (int i = fromRowIndex; i < toRowIndex; i++) {
            c[i - fromRowIndex] = java.util.Arrays.copyOfRange(a[i], fromColumnIndex, toColumnIndex);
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
        checkNewShape(newRowCount, newColumnCount);

        if (newRowCount <= rowCount && newColumnCount <= columnCount) {
            return copyRegion(0, newRowCount, 0, newColumnCount);
        }

        return copyWithPadding(newRowCount, newColumnCount, 0, 0, defaultValue);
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
        checkPadding(padTop, padBottom, padLeft, padRight);

        if (padTop == 0 && padBottom == 0 && padLeft == 0 && padRight == 0) {
            return copy();
        }

        return copyWithPadding(padTop + rowCount + padBottom, padLeft + columnCount + padRight, padTop, padLeft, defaultValue);
    }

    /** Copies the retained rectangle and fills only the cells outside it. Both resize and pad validate the dimensions first. */
    private CharMatrix copyWithPadding(final int newRowCount, final int newColumnCount, final int padTop, final int padLeft, final char defaultValue) {
        if (newRowCount == 0 || newColumnCount == 0) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        final boolean fill = defaultValue != CHAR_0;
        final char[][] result = new char[newRowCount][];
        final int retainedRows = columnCount == 0 ? 0 : Math.min(rowCount, newRowCount - padTop);
        final int retainedColumns = Math.min(columnCount, newColumnCount - padLeft);
        final int rightStart = padLeft + retainedColumns;
        final boolean fillLeft = fill && padLeft > 0;
        final boolean fillRight = fill && rightStart < newColumnCount;

        for (int i = 0; i < retainedRows; i++) {
            final char[] row = new char[newColumnCount];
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
            final char[] row = new char[newColumnCount];
            if (fill) {
                java.util.Arrays.fill(row, defaultValue);
            }
            result[i < padTop ? i : i + retainedRows] = row;
        }

        return wrapResult(result, newColumnCount);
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
        return reverseColumns(false);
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
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_CHAR_MATRIX;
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
        return transposeCopy(TransposeOrder.CLOCKWISE);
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
        return reverseColumns(true);
    }

    /** A half turn reverses both axes. A horizontal flip only reverses the cells within each row. */
    private CharMatrix reverseColumns(final boolean reverseRowOrder) {
        if (columnCount < 2) {
            return reverseRowOrder ? flipVertically() : copy();
        }

        final char[][] result = new char[rowCount][];
        final int lastColumn = columnCount - 1;

        for (int i = 0; i < rowCount; i++) {
            final char[] srcRow = a[reverseRowOrder ? rowCount - i - 1 : i];
            final char[] dstRow = new char[columnCount];

            for (int j = 0; j < columnCount; j++) {
                dstRow[j] = srcRow[lastColumn - j];
            }

            result[i] = dstRow;
        }

        return wrapResult(result, columnCount);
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
        return transposeCopy(TransposeOrder.COUNTERCLOCKWISE);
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
        return transposeCopy(TransposeOrder.PLAIN);
    }

    /**
     * Copies the transpose, optionally reversing one source axis for a quarter turn.
     * Each output row has its own storage, including the empty rows of a transposed rowless matrix.
     */
    private CharMatrix transposeCopy(final TransposeOrder order) {
        if (isEmpty()) {
            return newBlankResult(columnCount, rowCount);
        }

        final char[][] result = newRows(columnCount, rowCount);

        final boolean reverseRows = order == TransposeOrder.CLOCKWISE;
        final boolean reverseColumns = order == TransposeOrder.COUNTERCLOCKWISE;
        final boolean tiled = shouldTileTranspose(rowCount, columnCount);
        if (!tiled && rowCount <= columnCount) {
            // Read each source row once and keep the long axis inside the loop for wide vectors.
            for (int j = 0; j < rowCount; j++) {
                final char[] srcRow = a[reverseRows ? rowCount - 1 - j : j];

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
    private static void transposeTile(final char[][] src, final char[][] dst, final int row, final int rowEnd, final int col, final int colEnd,
            final boolean reverseRows, final boolean reverseColumns) {
        if (reverseRows) {
            final int lastRow = src.length - 1;

            for (int i = col; i < colEnd; i++) {
                final char[] dstRow = dst[i];

                for (int j = row; j < rowEnd; j++) {
                    dstRow[j] = src[lastRow - j][i];
                }
            }
        } else {
            final int lastColumn = dst.length - 1;

            for (int i = col; i < colEnd; i++) {
                final char[] dstRow = dst[reverseColumns ? lastColumn - i : i];

                for (int j = row; j < rowEnd; j++) {
                    dstRow[j] = src[j][i];
                }
            }
        }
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
        checkReshapeAndPadShape(newRowCount, newColumnCount);

        if (newRowCount == rowCount && newColumnCount == columnCount) {
            return copy();
        }

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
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

        // A column vector on either side leaves just one element per arraycopy.
        // Build each single-cell row directly, including independent rows for any padding.
        if (newColumnCount == 1) {
            final char[][] c = new char[newRowCount][];
            int dest = 0;

            for (final char[] row : a) {
                for (final char value : row) {
                    c[dest++] = new char[] { value };
                }
            }

            while (dest < newRowCount) {
                c[dest++] = new char[1];
            }

            return wrapResult(c, 1);
        }

        final char[][] c = newRows(newRowCount, newColumnCount);
        final int rowLen = (int) Math.ceilDiv(elementCount, newColumnCount);

        if (columnCount == 1) {
            int src = 0;

            for (int i = 0; i < rowLen; i++) {
                final char[] dstRow = c[i];
                final int limit = Math.min(newColumnCount, rowCount - src);

                for (int j = 0; j < limit; j++) {
                    dstRow[j] = a[src++][0];
                }
            }
        } else if (rowCount == 1) {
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
        checkRepeatShape(rowRepeats, columnRepeats);

        if (rowRepeats == 1 && columnRepeats == 1) {
            return copy();
        }

        final int newRowCount = rowCount * rowRepeats;
        final int newColumnCount = columnCount * columnRepeats;

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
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
        checkRepeatShape(rowRepeats, columnRepeats);

        if (rowRepeats == 1 && columnRepeats == 1) {
            return copy();
        }

        final int newRowCount = rowCount * rowRepeats;
        final int newColumnCount = columnCount * columnRepeats;

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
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
        return isEmpty() ? new CharList(0) : CharList.of(copyRowMajor(a, 0, 0, flatArrayLength()));
    }

    /** Copies a non-empty row-major range ending at a row boundary. Only the first row can be partial. */
    private static char[] copyRowMajor(final char[][] rows, int row, final int column, final int length) {
        final int width = rows[row].length;
        if (column == 0 && length == width) {
            return rows[row].clone();
        }

        final char[] result = new char[length];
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

        if (columnCount == 0) {
            action.accept(new char[0]);
            return;
        }

        final char[] flat = copyRowMajor(a, 0, 0, flatArrayLength());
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
        final int newRowCount = checkVerticalStackShape(other);

        if (newRowCount == 0 && columnCount == 0) {
            return EMPTY_CHAR_MATRIX;
        }

        final char[][] c = new char[newRowCount][];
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
        final int newColumnCount = checkHorizontalStackShape(other);

        if (columnCount == 0) {
            return other.copy();
        }

        if (other.columnCount == 0) {
            return copy();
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
     * {@code char}, not on text (e.g. {@code (char) ('a' + 1)} yields {@code 'b'}). If you want explicit integer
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
        return addOrSubtract(other, false);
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
        return addOrSubtractWidened(other, false);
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
        return addOrSubtractExact(other, false);
    }

    /**
     * Performs element-wise subtraction ({@code this - other}).
     * The matrices must have the same dimensions. The original matrices are not modified.
     *
     * <p><b>&#9888;&#65039; Numeric semantics:</b> this operates on the underlying UTF-16 code-unit values of each
     * {@code char}, not on text (e.g. {@code (char) ('d' - 1)} yields {@code 'c'}). If you want explicit integer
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
        return addOrSubtract(other, true);
    }

    private CharMatrix addOrSubtract(final CharMatrix other, final boolean subtract) {
        checkSameShape(other, subtract ? "subtract" : "add");

        if (isEmpty() || (subtract && other == this)) {
            return newBlankResult(rowCount, columnCount);
        }

        final char[][] left = a;
        final char[][] right = other.a;
        final char[][] result = newRows(rowCount, columnCount);
        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Character.BYTES,
                    (fromRow, toRow, fromCol, toCol) -> addOrSubtractBlock(left, right, subtract, result, fromRow, toRow, fromCol, toCol));
        } else {
            addOrSubtractBlock(left, right, subtract, result, 0, rowCount, 0, columnCount);
        }

        return wrapResult(result, columnCount);
    }

    private static void addOrSubtractBlock(final char[][] left, final char[][] right, final boolean subtract, final char[][] result, final int fromRow,
            final int toRow, final int fromCol, final int toCol) {
        if (subtract) {
            for (int i = fromRow; i < toRow; i++) {
                final char[] row = left[i];
                final char[] otherRow = right[i];
                final char[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = (char) (row[j] - otherRow[j]);
                }
            }
        } else {
            for (int i = fromRow; i < toRow; i++) {
                final char[] row = left[i];
                final char[] otherRow = right[i];
                final char[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = (char) (row[j] + otherRow[j]);
                }
            }
        }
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
        return addOrSubtractWidened(other, true);
    }

    private IntMatrix addOrSubtractWidened(final CharMatrix other, final boolean subtract) {
        checkSameShape(other, subtract ? "subtract" : "add");

        if (isEmpty() || (subtract && other == this)) {
            return IntMatrix.newBlankResult(rowCount, columnCount);
        }

        final char[][] left = a;
        final char[][] right = other.a;
        final int[][] result = IntMatrix.newRows(rowCount, columnCount);
        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES,
                    (fromRow, toRow, fromCol, toCol) -> addOrSubtractWidenedBlock(left, right, subtract, result, fromRow, toRow, fromCol, toCol));
        } else {
            addOrSubtractWidenedBlock(left, right, subtract, result, 0, rowCount, 0, columnCount);
        }

        return IntMatrix.wrapResult(result, columnCount);
    }

    private static void addOrSubtractWidenedBlock(final char[][] left, final char[][] right, final boolean subtract, final int[][] result, final int fromRow,
            final int toRow, final int fromCol, final int toCol) {
        if (subtract) {
            for (int i = fromRow; i < toRow; i++) {
                final char[] row = left[i];
                final char[] otherRow = right[i];
                final int[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = row[j] - otherRow[j];
                }
            }
        } else {
            for (int i = fromRow; i < toRow; i++) {
                final char[] row = left[i];
                final char[] otherRow = right[i];
                final int[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = row[j] + otherRow[j];
                }
            }
        }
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
        return addOrSubtractExact(other, true);
    }

    /** Applies the same checked arithmetic to an entire matrix or to disjoint blocks of a parallel result. */
    private CharMatrix addOrSubtractExact(final CharMatrix other, final boolean subtract) {
        checkSameShape(other, subtract ? "subtract" : "add");

        if (isEmpty() || (subtract && this == other)) {
            return newBlankResult(rowCount, columnCount);
        }

        final char[][] left = a;
        final char[][] right = other.a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            // Allocate rows only as their blocks start and share a failure flag so an overflow or OOM
            // immediately cancels sibling workers before they compute or allocate more rows.
            final char[][] result = new char[rowCount][];
            final AtomicBoolean failed = new AtomicBoolean();
            final BooleanSupplier cancelled = failed::get;
            Matrices.matrixMultiplyExactInParallel(rowCount, cols, Character.BYTES, chunkWidth -> null, (noScratch, fromRow, toRow, fromCol, toCol) -> {
                try {
                    addOrSubtractExactBlock(left, right, subtract, result, cols, fromRow, toRow, fromCol, toCol, failed, cancelled);
                } catch (final Throwable t) {
                    failed.set(true);
                    throw t;
                }
            });
            return wrapResult(result, cols);
        }

        // Validate cell (0, 0) before allocating the outer table and first row so immediate overflow
        // on a large matrix does not allocate throwaway storage first.
        final char firstCell = subtract ? subtractExactCell(left[0][0], right[0][0]) : addExactCell(left[0][0], right[0][0]);
        final char[][] result = new char[rowCount][];
        final char[] firstRow = new char[cols];
        firstRow[0] = firstCell;

        if (subtract) {
            final char[] row0 = left[0];
            final char[] otherRow0 = right[0];
            for (int j = 1; j < cols; j++) {
                firstRow[j] = subtractExactCell(row0[j], otherRow0[j]);
            }
            result[0] = firstRow;

            for (int i = 1; i < rowCount; i++) {
                final char[] row = left[i];
                final char[] otherRow = right[i];
                final char first = subtractExactCell(row[0], otherRow[0]);
                final char[] dstRow = new char[cols];
                dstRow[0] = first;
                for (int j = 1; j < cols; j++) {
                    dstRow[j] = subtractExactCell(row[j], otherRow[j]);
                }
                result[i] = dstRow;
            }
        } else {
            final char[] row0 = left[0];
            final char[] otherRow0 = right[0];
            for (int j = 1; j < cols; j++) {
                firstRow[j] = addExactCell(row0[j], otherRow0[j]);
            }
            result[0] = firstRow;

            for (int i = 1; i < rowCount; i++) {
                final char[] row = left[i];
                final char[] otherRow = right[i];
                final char first = addExactCell(row[0], otherRow[0]);
                final char[] dstRow = new char[cols];
                dstRow[0] = first;
                for (int j = 1; j < cols; j++) {
                    dstRow[j] = addExactCell(row[j], otherRow[j]);
                }
                result[i] = dstRow;
            }
        }

        return wrapResult(result, cols);
    }

    private static char addExactCell(final char x, final char y) throws ArithmeticException {
        final int sum = x + y;
        if ((sum & ~0xFFFF) != 0) {
            throw new ArithmeticException("char overflow: " + (int) x + " + " + (int) y + " = " + sum);
        }
        return (char) sum;
    }

    private static char subtractExactCell(final char x, final char y) throws ArithmeticException {
        final int diff = x - y;
        if (diff < 0) {
            throw new ArithmeticException("char underflow: " + (int) x + " - " + (int) y + " = " + diff);
        }
        return (char) diff;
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
     * <p>Each multiply-add is evaluated as an {@code int} and cast back to {@code char}.
     * The low 16 bits give the result modulo 65536, even when the product itself overflows
     * an {@code int}, as in {@code 46341 * 46341}. A dot product of {@code char} vectors always
     * fits in a {@code long}. Use {@link #matrixMultiplyWidened(CharMatrix)} to retain that
     * exact value or {@link #matrixMultiplyExact(CharMatrix)} to reject a result above 65535.</p>
     *
     * <p>With {@link ParallelMode#AUTO}, outer products (one column on the left) estimate work
     * from nonzero left factors because zero factors skip an entire output row.</p>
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
        final int newColumnCount = checkProductShape(other);

        if (isEmpty() || newColumnCount == 0) {
            return newBlankResult(rowCount, newColumnCount);
        }

        final char[][] leftArray = a;
        final char[][] otherArray = other.a;
        final char[][] result = newRows(rowCount, newColumnCount);

        // With one inner column a zero left value skips an entire result row.
        final boolean inParallel = columnCount == 1 ? Matrices.shouldRunOuterProductInParallel(this, newColumnCount, i -> leftArray[i][0] != 0)
                : Matrices.shouldRunMatrixMultiplyInParallel(this, newColumnCount);

        if (inParallel) {
            final int commonCount = columnCount;

            Matrices.matrixMultiplyInParallel(rowCount, newColumnCount, Character.BYTES, (fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> {
                multiplyBlock(leftArray, otherArray, result, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, commonCount);
            });
        } else {
            multiplyBlock(leftArray, otherArray, result, 0, rowCount, 0, newColumnCount, columnCount);
        }

        return wrapResult(result, newColumnCount);
    }

    /**
     * Multiplies a rectangular block of result cells for {@link #matrixMultiply(CharMatrix)}, using direct stores for
     * outer products ({@code innerCount == 1}), chunk-packed dot products for matrix-vector blocks, and
     * {@link #MATRIX_MULTIPLY_CHAR_TILE_J}-column strip-mining for wide blocks so active {@code char[]} slices stay L1-resident.
     */
    private static void multiplyBlock(final char[][] left, final char[][] right, final char[][] result, final int fromRow, final int toRow, final int fromCol,
            final int toCol, final int innerCount) {
        // The non-exact product keeps the low 16 bits after each multiply-add, including when the int product wraps.
        if (innerCount == 1) {
            final char[] otherRow = right[0];

            for (int i = fromRow; i < toRow; i++) {
                final char aik = left[i][0];

                if (aik == 0) {
                    continue;
                }

                final char[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = (char) (aik * otherRow[j]);
                }
            }
            return;
        }

        if (toCol - fromCol == 1 && toRow - fromRow > 1) {
            // Pack the single right-hand column in bounded L1-sized chunks so each left row dot product
            // scans two contiguous arrays instead of chasing right[k] pointers per row.
            final int packSize = Math.min(innerCount, MATRIX_VECTOR_PACK_CHUNK);
            final char[] rhs = new char[packSize];

            for (int k0 = 0; k0 < innerCount;) {
                final int kEnd = Matrices.nextChunkEnd(k0, innerCount, packSize);
                final int len = kEnd - k0;

                for (int p = 0; p < len; p++) {
                    rhs[p] = right[k0 + p][fromCol];
                }

                for (int i = fromRow; i < toRow; i++) {
                    final char[] row = left[i];
                    int sum = k0 == 0 ? 0 : result[i][fromCol];

                    for (int p = 0; p < len; p++) {
                        sum += row[k0 + p] * rhs[p];
                    }

                    result[i][fromCol] = (char) sum;
                }

                // Advance to kEnd (never past innerCount) to avoid int wrap near Integer.MAX_VALUE.
                k0 = kEnd;
            }
            return;
        }

        if (toCol - fromCol > MATRIX_MULTIPLY_CHAR_TILE_J) {
            for (int i = fromRow; i < toRow; i++) {
                final char[] row = left[i];
                int firstNonZero = 0;

                while (firstNonZero < innerCount && row[firstNonZero] == 0) {
                    firstNonZero++;
                }

                if (firstNonZero == innerCount) {
                    continue;
                }

                final char[] resultRow = result[i];

                for (int j0 = fromCol; j0 < toCol;) {
                    final int jEnd = toCol - j0 > MATRIX_MULTIPLY_CHAR_TILE_J ? j0 + MATRIX_MULTIPLY_CHAR_TILE_J : toCol;

                    for (int k = firstNonZero; k < innerCount; k++) {
                        final char aik = row[k];

                        if (aik == 0) {
                            continue;
                        }

                        final char[] otherRow = right[k];

                        for (int j = j0; j < jEnd; j++) {
                            resultRow[j] = (char) (resultRow[j] + aik * otherRow[j]);
                        }
                    }

                    j0 = jEnd;
                }
            }
        } else {
            for (int i = fromRow; i < toRow; i++) {
                final char[] row = left[i];
                final char[] resultRow = result[i];

                for (int k = 0; k < innerCount; k++) {
                    final char aik = row[k];

                    if (aik == 0) {
                        continue;
                    }

                    final char[] otherRow = right[k];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = (char) (resultRow[j] + aik * otherRow[j]);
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
     * <p>With {@link ParallelMode#AUTO}, outer products (one column on the left) estimate work
     * from nonzero left factors because zero factors skip an entire output row.</p>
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
        final int resultColumnCount = checkProductShape(other);

        if (isEmpty() || resultColumnCount == 0) {
            return LongMatrix.newBlankResult(rowCount, resultColumnCount);
        }

        final long[][] result = LongMatrix.newRows(rowCount, resultColumnCount);
        final char[][] leftArray = a;
        final char[][] otherArray = other.a;

        final boolean inParallel = columnCount == 1 ? Matrices.shouldRunOuterProductInParallel(this, resultColumnCount, i -> leftArray[i][0] != 0)
                : Matrices.shouldRunMatrixMultiplyInParallel(this, resultColumnCount);

        if (inParallel) {
            final int innerCount = columnCount;

            Matrices.matrixMultiplyInParallel(rowCount, resultColumnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                multiplyWidenedBlock(leftArray, otherArray, result, fromRow, toRow, fromCol, toCol, innerCount);
            });
        } else {
            multiplyWidenedBlock(leftArray, otherArray, result, 0, rowCount, 0, resultColumnCount, columnCount);
        }

        return LongMatrix.wrapResult(result, resultColumnCount);
    }

    /**
     * Multiplies a rectangular block of result cells for {@link #matrixMultiplyWidened(CharMatrix)}, using direct stores
     * for outer products, chunk-packed dot products for matrix-vector blocks, and {@link #MATRIX_MULTIPLY_WIDENED_TILE_J}-column
     * strip-mining for wide blocks so active {@code long[]} slices stay L1-resident.
     */
    private static void multiplyWidenedBlock(final char[][] left, final char[][] right, final long[][] result, final int fromRow, final int toRow,
            final int fromCol, final int toCol, final int innerCount) {
        if (innerCount == 1) {
            final char[] otherRow = right[0];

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

        if (toCol - fromCol == 1 && toRow - fromRow > 1) {
            final int packSize = Math.min(innerCount, MATRIX_VECTOR_PACK_CHUNK);
            final char[] rhs = new char[packSize];

            for (int k0 = 0; k0 < innerCount;) {
                final int kEnd = Matrices.nextChunkEnd(k0, innerCount, packSize);
                final int len = kEnd - k0;

                for (int p = 0; p < len; p++) {
                    rhs[p] = right[k0 + p][fromCol];
                }

                for (int i = fromRow; i < toRow; i++) {
                    final char[] leftRow = left[i];
                    long sum = k0 == 0 ? 0L : result[i][fromCol];

                    for (int p = 0; p < len; p++) {
                        sum += ((long) leftRow[k0 + p]) * rhs[p];
                    }

                    result[i][fromCol] = sum;
                }

                // Advance to kEnd (never past innerCount) to avoid int wrap near Integer.MAX_VALUE.
                k0 = kEnd;
            }
            return;
        }

        if (toCol - fromCol > MATRIX_MULTIPLY_WIDENED_TILE_J) {
            for (int i = fromRow; i < toRow; i++) {
                final char[] leftRow = left[i];
                int firstNonZero = 0;

                while (firstNonZero < innerCount && leftRow[firstNonZero] == 0) {
                    firstNonZero++;
                }

                if (firstNonZero == innerCount) {
                    continue;
                }

                final long[] resultRow = result[i];

                for (int j0 = fromCol; j0 < toCol;) {
                    final int jEnd = toCol - j0 > MATRIX_MULTIPLY_WIDENED_TILE_J ? j0 + MATRIX_MULTIPLY_WIDENED_TILE_J : toCol;

                    for (int k = firstNonZero; k < innerCount; k++) {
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
                final char[] leftRow = left[i];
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
     * <p>For an outer product ({@code this.columnCount() == 1}), the method checks the range
     * before allocating the result and reports the first overflow in row-major order.
     * The operation may be performed in parallel for large matrices.</p>
     *
     * <p>For wide results, the checked accumulation uses bounded chunks of columns. Each chunk
     * includes the full inner dimension, so only the completed dot products are checked for overflow.</p>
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
        final int resultColumnCount = checkProductShape(other);

        if (isEmpty() || resultColumnCount == 0) {
            return newBlankResult(rowCount, resultColumnCount);
        }

        if (columnCount == 1) {
            final char[] right = other.a[0];
            checkOuterProduct(i -> a[i][0], j -> right[j], other.columnCount, Character.MIN_VALUE, Character.MAX_VALUE);
            return matrixMultiply(other);
        }

        final char[][] leftArray = a;
        final char[][] otherArray = other.a;
        final int innerCount = columnCount;

        if (rowCount == 1 && resultColumnCount == 1) {
            final char[] leftRow = leftArray[0];
            long sum = 0L;

            for (int k = 0; k < innerCount; k++) {
                sum += ((long) leftRow[k]) * otherArray[k][0];
            }

            if ((sum & ~0xFFFFL) != 0L) {
                throw new ArithmeticException("char overflow: " + sum);
            }

            return wrapResult(new char[][] { { (char) sum } }, 1);
        }

        final boolean inParallel = Matrices.shouldRunMatrixMultiplyInParallel(this, resultColumnCount);

        if (inParallel || resultColumnCount > Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH) {
            // Each worker reuses a bounded accumulator and delays result allocation until a chunk fits.
            final char[][] result = new char[rowCount][];
            final AtomicBoolean failed = new AtomicBoolean();

            Matrices.matrixMultiplyExactInBands(inParallel, rowCount, resultColumnCount, Character.BYTES, long[]::new,
                    (accChunk, fromRow, toRow, fromCol, toCol) -> {
                        try {
                            for (int i = fromRow; i < toRow && !failed.get(); i++) {
                                multiplyExactRowBand(leftArray[i], otherArray, accChunk, innerCount, result, i, resultColumnCount, fromCol, toCol, failed);
                            }
                        } catch (final Throwable t) {
                            failed.set(true);
                            throw t;
                        }
                    });

            return wrapResult(result, resultColumnCount);
        }

        if (resultColumnCount == 1) {
            return multiplyExactVectorSequential(leftArray, otherArray, rowCount, innerCount);
        }

        // Allocate rows lazily and reuse one long[] accumulator row so early overflow uses O(rowCount + resultColumnCount) memory.
        final char[][] result = new char[rowCount][];
        final long[] accRow = new long[resultColumnCount];
        boolean accDirty = false;

        for (int i = 0; i < rowCount; i++) {
            final char[] leftRow = leftArray[i];
            int firstNonZero = 0;

            while (firstNonZero < innerCount && leftRow[firstNonZero] == 0) {
                firstNonZero++;
            }

            if (firstNonZero == innerCount) {
                result[i] = new char[resultColumnCount];
                continue;
            }

            if (accDirty) {
                java.util.Arrays.fill(accRow, 0L);
            }

            // Keep the inner multiply-add loop in a dedicated static helper so HotSpot C2 compiles it cleanly
            // without OSR/inlining interference from the outer row-allocation loop.
            accumulateExactRow(leftRow, otherArray, accRow, innerCount, resultColumnCount, firstNonZero);
            accDirty = true;

            for (int j = 0; j < resultColumnCount; j++) {
                final long sum = accRow[j];

                if ((sum & ~0xFFFFL) != 0L) {
                    throw new ArithmeticException("char overflow: " + sum);
                }
            }

            final char[] dstRow = new char[resultColumnCount];

            for (int j = 0; j < resultColumnCount; j++) {
                dstRow[j] = (char) accRow[j];
            }

            result[i] = dstRow;
        }

        return wrapResult(result, resultColumnCount);
    }

    /** Accumulates one non-zero left row into {@code accRow} starting at {@code firstNonZero}. */
    private static void accumulateExactRow(final char[] leftRow, final char[][] rightRows, final long[] accRow, final int innerCount,
            final int resultColumnCount, final int firstNonZero) {
        for (int k = firstNonZero; k < innerCount; k++) {
            final long aik = leftRow[k];

            if (aik == 0L) {
                continue;
            }

            final char[] otherRow = rightRows[k];

            for (int j = 0; j < resultColumnCount; j++) {
                accRow[j] += aik * otherRow[j];
            }
        }
    }

    /** Sequential exact matrix-vector multiply packing {@code right[*][0]} in bounded chunks when {@code innerCount} fits. */
    private static CharMatrix multiplyExactVectorSequential(final char[][] left, final char[][] right, final int rowCount, final int innerCount)
            throws ArithmeticException {
        if (innerCount <= MATRIX_VECTOR_PACK_CHUNK) {
            final char[] rhs = new char[innerCount];
            for (int k = 0; k < innerCount; k++) {
                rhs[k] = right[k][0];
            }

            // Validate row 0 before allocating the outer table so an immediate overflow avoids throwaway allocation.
            long firstSum = 0L;
            final char[] row0 = left[0];
            for (int k = 0; k < innerCount; k++) {
                firstSum += ((long) row0[k]) * rhs[k];
            }
            if ((firstSum & ~0xFFFFL) != 0L) {
                throw new ArithmeticException("char overflow: " + firstSum);
            }

            final char[][] result = new char[rowCount][];
            result[0] = new char[] { (char) firstSum };

            for (int i = 1; i < rowCount; i++) {
                final char[] leftRow = left[i];
                long sum = 0L;
                for (int k = 0; k < innerCount; k++) {
                    sum += ((long) leftRow[k]) * rhs[k];
                }
                if ((sum & ~0xFFFFL) != 0L) {
                    throw new ArithmeticException("char overflow: " + sum);
                }
                result[i] = new char[] { (char) sum };
            }

            return wrapResult(result, 1);
        }

        final char[][] result = new char[rowCount][];
        for (int i = 0; i < rowCount; i++) {
            final char[] leftRow = left[i];
            long sum = 0L;
            for (int k = 0; k < innerCount; k++) {
                final long aik = leftRow[k];
                if (aik != 0L) {
                    sum += aik * right[k][0];
                }
            }
            if ((sum & ~0xFFFFL) != 0L) {
                throw new ArithmeticException("char overflow: " + sum);
            }
            result[i] = new char[] { (char) sum };
        }
        return wrapResult(result, 1);
    }

    /**
     * Computes columns {@code [fromColumnIndex, toColumnIndex)} of row {@code rowIndex} of a chunked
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
            final int rowIndex, final int resultColumnCount, final int fromColumnIndex, final int toColumnIndex, final AtomicBoolean failed)
            throws ArithmeticException {
        char[] dstRow = null;

        int firstNonZero = 0;

        while (firstNonZero < innerCount && leftRow[firstNonZero] == 0) {
            firstNonZero++;
        }

        if (firstNonZero == innerCount) {
            // A row of zero left values has a zero result row, as a new row already is (unless a worker has failed, when it
            // gets none): clearing, checking and writing it chunk by chunk made a parallel product with many such rows
            // slower than the sequential one.
            ResultRows.acquire(result, rowIndex, resultColumnCount, fromColumnIndex, toColumnIndex, failed, char[]::new);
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
                dstRow = ResultRows.acquire(result, rowIndex, resultColumnCount, fromColumnIndex, toColumnIndex, failed, char[]::new);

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
     * Computes rows {@code [fromRowIndex, toRowIndex)} and columns {@code [fromColumnIndex, toColumnIndex)}
     * for {@link #addExact(CharMatrix)} or {@link #subtractExact(CharMatrix)}. Blocks covering different
     * columns of the same row share a single destination allocated by the first block.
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
     * @param failed shared cancellation flag set when any worker fails
     * @throws ArithmeticException if a sum or difference does not fit in a {@code char}
     */
    static void addOrSubtractExactBlock(final char[][] left, final char[][] right, final boolean subtract, final char[][] result, final int columnCount,
            final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex, final AtomicBoolean failed)
            throws ArithmeticException {
        addOrSubtractExactBlock(left, right, subtract, result, columnCount, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, failed, failed::get);
    }

    /**
     * Computes rows {@code [fromRowIndex, toRowIndex)} and columns {@code [fromColumnIndex, toColumnIndex)}
     * for {@link #addExact(CharMatrix)} or {@link #subtractExact(CharMatrix)}, polling {@code cancelled}
     * before each row and between chunks.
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
     * @param failed shared cancellation flag passed to {@link ResultRows}
     * @param cancelled supplier polled before each row and between chunks to stop early on cancellation
     * @throws ArithmeticException if a sum or difference does not fit in a {@code char}
     */
    static void addOrSubtractExactBlock(final char[][] left, final char[][] right, final boolean subtract, final char[][] result, final int columnCount,
            final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex, final AtomicBoolean failed,
            final BooleanSupplier cancelled) throws ArithmeticException {
        final int cancelChunk = 16384;

        if (subtract) {
            for (int i = fromRowIndex; i < toRowIndex && !cancelled.getAsBoolean(); i++) {
                final char[] row = left[i];
                final char[] otherRow = right[i];
                final char first = subtractExactCell(row[fromColumnIndex], otherRow[fromColumnIndex]);
                final char[] dstRow = ResultRows.acquire(result, i, columnCount, fromColumnIndex, toColumnIndex, failed, char[]::new);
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
                        dstRow[j] = subtractExactCell(row[j], otherRow[j]);
                    }
                    j0 = jEnd;
                }
            }
        } else {
            for (int i = fromRowIndex; i < toRowIndex && !cancelled.getAsBoolean(); i++) {
                final char[] row = left[i];
                final char[] otherRow = right[i];
                final char first = addExactCell(row[fromColumnIndex], otherRow[fromColumnIndex]);
                final char[] dstRow = ResultRows.acquire(result, i, columnCount, fromColumnIndex, toColumnIndex, failed, char[]::new);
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
                        dstRow[j] = addExactCell(row[j], otherRow[j]);
                    }
                    j0 = jEnd;
                }
            }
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
     * @return a new {@code Matrix<Character>} with independent rows and the same shape and values,
     *         retaining {@code Character.class} as its element type even when empty
     * @see #unbox(Matrix)
     */
    public Matrix<Character> boxed() {
        // Individual allocations avoid the JVM's multidimensional array overhead on tall matrices.
        final Character[][] c = new Character[rowCount][];
        for (int i = 0; i < rowCount; i++) {
            c[i] = new Character[columnCount];
        }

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

        final int[][] c = IntMatrix.newRows(rowCount, columnCount);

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

        final long[][] c = LongMatrix.newRows(rowCount, columnCount);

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

        final float[][] c = FloatMatrix.newRows(rowCount, columnCount);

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

        final double[][] c = DoubleMatrix.newRows(rowCount, columnCount);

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
        checkZipShape(other);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final char[][] rows = a;
        final char[][] otherData = other.a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final char[][] result = new char[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Character.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final char[] row = rows[i];
                    final char[] otherRow = otherData[i];
                    final char first = zipFunction.applyAsChar(row[fromCol], otherRow[fromCol]);
                    final char[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, char[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsChar(row[j], otherRow[j]);
                    }
                }
            });
            return wrapResult(result, cols);
        }

        final char[] firstLeftRow = rows[0];
        final char[] firstRightRow = otherData[0];
        final char firstCell = zipFunction.applyAsChar(firstLeftRow[0], firstRightRow[0]);
        final char[][] result = new char[rowCount][];
        final char[] firstResultRow = new char[cols];
        firstResultRow[0] = firstCell;
        for (int j = 1; j < cols; j++) {
            firstResultRow[j] = zipFunction.applyAsChar(firstLeftRow[j], firstRightRow[j]);
        }
        result[0] = firstResultRow;

        for (int i = 1; i < rowCount; i++) {
            final char[] row = rows[i];
            final char[] otherRow = otherData[i];
            final char first = zipFunction.applyAsChar(row[0], otherRow[0]);
            final char[] resultRow = new char[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = zipFunction.applyAsChar(row[j], otherRow[j]);
            }

            result[i] = resultRow;
        }

        return wrapResult(result, cols);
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
        checkZipShape(other, third);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final char[][] rows = a;
        final char[][] otherData = other.a;
        final char[][] thirdData = third.a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final char[][] result = new char[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Character.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final char[] row = rows[i];
                    final char[] otherRow = otherData[i];
                    final char[] thirdRow = thirdData[i];
                    final char first = zipFunction.applyAsChar(row[fromCol], otherRow[fromCol], thirdRow[fromCol]);
                    final char[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, char[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsChar(row[j], otherRow[j], thirdRow[j]);
                    }
                }
            });
            return wrapResult(result, cols);
        }

        final char[] firstLeftRow = rows[0];
        final char[] firstRightRow = otherData[0];
        final char[] firstThirdRow = thirdData[0];
        final char firstCell = zipFunction.applyAsChar(firstLeftRow[0], firstRightRow[0], firstThirdRow[0]);
        final char[][] result = new char[rowCount][];
        final char[] firstResultRow = new char[cols];
        firstResultRow[0] = firstCell;
        for (int j = 1; j < cols; j++) {
            firstResultRow[j] = zipFunction.applyAsChar(firstLeftRow[j], firstRightRow[j], firstThirdRow[j]);
        }
        result[0] = firstResultRow;

        for (int i = 1; i < rowCount; i++) {
            final char[] row = rows[i];
            final char[] otherRow = otherData[i];
            final char[] thirdRow = thirdData[i];
            final char first = zipFunction.applyAsChar(row[0], otherRow[0], thirdRow[0]);
            final char[] resultRow = new char[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = zipFunction.applyAsChar(row[j], otherRow[j], thirdRow[j]);
            }

            result[i] = resultRow;
        }

        return wrapResult(result, cols);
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
        return isEmpty() ? CharStream.empty() : lineStream(a, diagonalLength(), 0, 1);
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
        return isEmpty() ? CharStream.empty() : lineStream(a, diagonalLength(), columnCount - 1, -1);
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
    private static CharStream lineStream(final char[][] backingRows, final int end, final int firstColumn, final int columnStep) {
        return CharStream.of(new RowsBackedCharIterator(backingRows) {
            private int cursor;

            private int columnAt(final int row) {
                return firstColumn + row * columnStep;
            }

            @Override
            public boolean hasNext() {
                return cursor < end;
            }

            @Override
            public char nextChar() throws NoSuchElementException {
                if (cursor >= end) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int row = cursor++;
                final char value = rows[row][columnAt(row)];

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
            public char[] toArray() {
                final char[] result = new char[end - cursor];
                final char[][] data = rows;

                for (int i = 0, row = cursor; row < end; i++, row++) {
                    result[i] = data[row][columnAt(row)];
                }

                cursor = end;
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
     * snapshot cell values. Changes made before an element is read are visible in the traversal.
     * Calling {@code toArray()} or {@code toCharList()} directly on this stream throws {@link IllegalStateException}
     * if more than {@link Integer#MAX_VALUE} elements remain. The boxed {@code toList()} collects values
     * incrementally and does not perform this size check.</p>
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
     * snapshot cell values. Changes made before an element is read are visible in the traversal.
     * Calling {@code toArray()} or {@code toCharList()} directly on this stream throws {@link IllegalStateException}
     * if more than {@link Integer#MAX_VALUE} elements remain. The boxed {@code toList()} collects values
     * incrementally and does not perform this size check.</p>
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
                final char[] result = len == 0 ? new char[0] : copyRowMajor(rows, i, j, len);
                i = toRowIndex;
                j = 0;
                rows = null;
                return result;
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
     * snapshot cell values. Changes made before an element is read are visible in the traversal.
     * Calling {@code toArray()} or {@code toCharList()} directly on this stream throws {@link IllegalStateException}
     * if more than {@link Integer#MAX_VALUE} elements remain. The boxed {@code toList()} collects values
     * incrementally and does not perform this size check.</p>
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
     * snapshot cell values. Changes made before an element is read are visible in the traversal.
     * Calling {@code toArray()} or {@code toCharList()} directly on this stream throws {@link IllegalStateException}
     * if more than {@link Integer#MAX_VALUE} elements remain. The boxed {@code toList()} collects values
     * incrementally and does not perform this size check.</p>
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
                    System.arraycopy(localRows[0], col, c, k, fullCols);
                } else if (shouldTileTranspose(rowCount, fullCols)) {
                    // Strip-mine columns outer and rows inner in 32x32 tiles with cc outer / row inner
                    // inside each tile so writes to c are contiguous (stride 1, avoiding 4K L1D set-conflict
                    // thrashing on power-of-2 rowCounts) while the 32 active source row slices stay L1-resident.
                    for (int col0 = col; col0 < toColumnIndex;) {
                        final int colEnd = toColumnIndex - col0 > TRANSPOSE_TILE_SIZE ? col0 + TRANSPOSE_TILE_SIZE : toColumnIndex;

                        for (int row0 = 0; row0 < rowCount;) {
                            final int rowEnd = rowCount - row0 > TRANSPOSE_TILE_SIZE ? row0 + TRANSPOSE_TILE_SIZE : rowCount;

                            for (int cc = col0; cc < colEnd; cc++) {
                                int dest = k + (cc - col0) * rowCount + row0;

                                for (int row = row0; row < rowEnd; row++) {
                                    c[dest++] = localRows[row][cc];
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
     * <p>Each nonempty inner stream stays attached to the row selected when the outer stream
     * produces it. Later row swaps leave that choice unchanged. Updates to unconsumed cells
     * in the selected row remain visible. A collected inner stream can keep its array alive even
     * after a terminal operation. To retain only a summary per row, map each stream to its
     * summary before collecting.</p>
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
     * <p>Each nonempty inner stream stays attached to the row selected when the outer stream
     * produces it. Later row swaps leave that choice unchanged. Updates to unconsumed cells
     * in the selected row remain visible. A collected inner stream can keep its array alive even
     * after a terminal operation. To retain only a summary per row, map each stream to its
     * summary before collecting.</p>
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
            return emptyInnerStreams(toRowIndex - fromRowIndex, CharStream::empty);
        }

        return IndexedStreamIterator.stream(a, fromRowIndex, toRowIndex, (rows, index) -> CharStream.of(rows[index]));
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
            return emptyInnerStreams(toColumnIndex - fromColumnIndex, CharStream::empty);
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
    int length(final char[] row) {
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
            Matrices.forEachCallbackBlock(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, Character.BYTES, 1, (fromRow, toRow, fromCol, toCol) -> {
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
        return renderPrimitive(true);
    }

    /**
     * Appends one escaped, single-quoted character literal directly to a {@link StringBuilder},
     * avoiding interface dispatch and checked I/O exception handling in hot loops.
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
        return renderPrimitive(false);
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
}
