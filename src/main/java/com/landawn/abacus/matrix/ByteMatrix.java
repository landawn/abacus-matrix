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
import com.landawn.abacus.util.ByteList;
import com.landawn.abacus.util.InternalUtil;
import com.landawn.abacus.util.N;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.u.OptionalByte;
import com.landawn.abacus.util.stream.ByteIteratorEx;
import com.landawn.abacus.util.stream.ByteStream;
import com.landawn.abacus.util.stream.Stream;

/**
 * A mutable, rectangular matrix of {@code byte} values with {@code byte[][]} storage.
 *
 * <h2>Storage and shape</h2>
 *
 * <p>The constructor and {@link #wrap(byte[]...)} require distinct, non-null rows of equal
 * length. They copy the outer array and share the rows. Cell changes are visible in both
 * directions. Replacing a row in the caller's outer array leaves the matrix unchanged.
 * {@link #copyOf(byte[]...)} copies each row separately, even when a row appears more than once.</p>
 *
 * <p>Row and column indexes start at zero. {@link #resize(int, int)} and
 * {@link #reshapeAndPad(int, int)} fill new cells with {@code 0}. {@link #reshape(int, int)}
 * preserves the cell count.</p>
 *
 * <p>Maps and conversions allocate independent rows and preserve both dimensions, including
 * {@code 0 x N} and {@code N x 0}. A {@code 0 x 0} primitive result uses the result type's
 * shared {@link #empty()} instance.</p>
 *
 * <h2>Arithmetic and reductions</h2>
 *
 * <p>{@link #add(ByteMatrix)} and {@link #subtract(ByteMatrix)} operate cell by cell.
 * {@link #matrixMultiply(ByteMatrix)} computes row-by-column dot products. Results wrap
 * modulo 2<sup>8</sup> in the signed {@code byte} range. The corresponding
 * {@link #addExact(ByteMatrix)}, {@link #subtractExact(ByteMatrix)} and
 * {@link #matrixMultiplyExact(ByteMatrix)} methods throw {@link ArithmeticException}
 * if a finished result cell is outside that range.</p>
 *
 * <p>{@link #addWidened(ByteMatrix)} and {@link #subtractWidened(ByteMatrix)} return an
 * {@link IntMatrix}. {@link #matrixMultiplyWidened(ByteMatrix)} returns exact dot products in
 * a {@link LongMatrix}. The {@code map} and {@code zipWith} operators return {@code byte}
 * values, so the operator must narrow any {@code int} calculation itself.</p>
 *
 * <p>{@code rowMajorStream().sum()} returns an {@code int} and throws {@link ArithmeticException}
 * on overflow. This can occur with more than 16,777,216 cells. Use
 * {@code rowMajorStream().summaryStatistics().getSum()} for a {@code long} total with
 * overflow checking. Use
 * {@link #rowStreams()} and {@link #columnStreams()} for per-row and per-column reductions.</p>
 *
 * <h2>Conversions</h2>
 *
 * <p>{@link #boxed()} returns a {@code Matrix<Byte>}. {@link #unbox(Matrix)} converts
 * {@code null} cells to {@code 0}. {@link #mapToObj(Throwables.ByteFunction, Class)}
 * maps cells to a reference type. Both {@code boxed()} and {@code mapToObj} retain the
 * result element type even for an empty matrix.</p>
 *
 * <p>{@link #toIntMatrix()}, {@link #toLongMatrix()}, {@link #toFloatMatrix()} and
 * {@link #toDoubleMatrix()} preserve every {@code byte} value.</p>
 *
 * <h2>Example</h2>
 *
 * <pre>{@code
 * ByteMatrix samples = ByteMatrix.wrap(new byte[] { 100, 110 });
 * IntMatrix doubled = samples.addWidened(samples);
 * assert doubled.get(0, 0) == 200;
 * assert samples.add(samples).get(0, 0) == -56;
 * }</pre>
 *
 * @see AbstractMatrix
 * @see Matrices
 * @see Matrix
 * @see BooleanMatrix
 * @see CharMatrix
 * @see ShortMatrix
 * @see IntMatrix
 * @see LongMatrix
 * @see FloatMatrix
 * @see DoubleMatrix
 */
public final class ByteMatrix extends AbstractMatrix<byte[], ByteList, ByteStream, Stream<ByteStream>, ByteMatrix> {

    /** L1-resident column strip width (16 KB of {@code byte} elements) for strip-mined matrix multiplication. */
    private static final int MATRIX_MULTIPLY_BYTE_TILE_J = 16384;

    /** L1-resident column strip width (16 KB of {@code long} elements) for strip-mined widened matrix multiplication. */
    private static final int MATRIX_MULTIPLY_LONG_TILE_J = 2048;

    /** Chunk size for packing the right-hand column during matrix-vector multiplication (4 KB of {@code byte}s). */
    private static final int MATRIX_VECTOR_PACK_CHUNK = 4096;

    /** The shared {@code 0 x 0} byte matrix returned by {@link #empty()} and by operations that produce a {@code 0 x 0} result. */
    private static final ByteMatrix EMPTY_BYTE_MATRIX = new ByteMatrix(new byte[0][0]);

    /**
     * Constructs a {@code ByteMatrix} backed by the supplied two-dimensional array.
     *
     * <p><b>&#9888;&#65039; Shared rows:</b> The outer array is copied, but its row arrays are shared.
     * Mutating a row element through either view is visible through the other; replacing a row in the
     * caller's outer array is not. Call {@link #copy()} for independently owned rows.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * byte[][] data = {{1, 2, 3}, {4, 5, 6}};
     * ByteMatrix matrix = new ByteMatrix(data);
     * matrix.get(0, 0);                                  // returns (byte) 1
     * data[0][0] = (byte) 99;                            // also mutates the matrix (no copy)
     * matrix.get(0, 0);                                  // returns (byte) 99
     *
     * new ByteMatrix((byte[][]) null);                   // throws IllegalArgumentException
     *
     * new ByteMatrix(new byte[][] {{1, 2}, {3}});        // throws IllegalArgumentException (not rectangular)
     * }</pre>
     *
     * @param a the two-dimensional byte array whose rows are shared, must not be {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row of {@code a} is {@code null}, or if the rows have
     *         different lengths (i.e. the array is not rectangular), or if two positions reference the same row array
     */
    public ByteMatrix(final byte[][] a) throws IllegalArgumentException {
        super(a, byte.class);
    }

    /**
     * Constructs a matrix with an explicit column count, including a matrix with no rows.
     *
     * @param a the rectangular, non-null array of distinct, non-null row arrays
     * @param columnCount the non-negative logical column count
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code columnCount} is negative,
     *         if a row is {@code null} or its length differs from {@code columnCount}, or if two rows are the same array
     */
    ByteMatrix(final byte[][] a, final int columnCount) throws IllegalArgumentException {
        super(a, byte.class, columnCount);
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
    private ByteMatrix(final byte[][] a, final int columnCount, final boolean rowsAreKnownDistinct) throws IllegalArgumentException {
        super(a, byte.class, columnCount, rowsAreKnownDistinct);
    }

    /**
     * Wraps a freshly allocated library result array without cloning the outer array or re-scanning rows.
     *
     * @param a the freshly allocated outer array of non-{@code null}, rectangular, identity-distinct row arrays
     * @param columnCount the non-negative logical column count
     * @return the shared empty matrix for a {@code 0 x 0} result, otherwise a new matrix retaining {@code a} directly
     * @throws IllegalArgumentException if {@code a} is {@code null} or {@code columnCount} is negative
     */
    static ByteMatrix wrapResult(final byte[][] a, final int columnCount) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        // Every wrapResult(...) call site passes a freshly allocated outer array and freshly allocated rectangular rows,
        // so outer-array cloning, per-row bounds checks, and duplicate-row scanning can all be skipped.
        return a.length == 0 && columnCount == 0 ? EMPTY_BYTE_MATRIX : new ByteMatrix(a, columnCount, true);
    }

    /** Returns a zero-filled result for a validated shape, sharing only the 0 x 0 singleton. */
    static ByteMatrix newBlankResult(final int rowCount, final int columnCount) {
        return rowCount == 0 && columnCount == 0 ? EMPTY_BYTE_MATRIX : wrapResult(newRows(rowCount, columnCount), columnCount);
    }

    /**
     * Allocates a validated shape one row at a time. This avoids the cost of a
     * multidimensional allocation on tall matrices and keeps zero-length rows distinct.
     */
    static byte[][] newRows(final int rowCount, final int columnCount) {
        final byte[][] rows = new byte[rowCount][];
        for (int i = 0; i < rowCount; i++) {
            rows[i] = new byte[columnCount];
        }
        return rows;
    }

    /**
     * Returns the shared empty {@code 0x0} matrix instance.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.empty();
     * matrix.rowCount();                                                // returns 0
     * matrix.columnCount();                                             // returns 0
     * matrix.elementCount();                                            // returns 0L
     * matrix.isEmpty();                                                 // returns true
     * boolean sameSingleton = ByteMatrix.empty() == ByteMatrix.empty(); // true (same shared singleton)
     * }</pre>
     *
     * @return the shared empty {@code ByteMatrix} singleton
     */
    public static ByteMatrix empty() {
        return EMPTY_BYTE_MATRIX;
    }

    /**
     * Wraps the supplied two-dimensional byte array as {@code ByteMatrix}.
     *
     * <p><b>&#9888;&#65039; Shared rows:</b> When {@code a} has at least one row, the outer array is copied while its
     * row arrays remain shared. Cell changes are visible in both directions, but later row replacement
     * in the caller's outer array is not. A zero-row input is canonicalized to the shared empty matrix.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.rowCount();                                 // returns 2
     * matrix.get(1, 2);                                  // returns (byte) 6
     *
     * ByteMatrix.wrap((byte[][]) null);                    // throws IllegalArgumentException
     *
     * ByteMatrix none = ByteMatrix.wrap(new byte[0][0]);
     * none.rowCount();                                   // returns 0
     *
     * ByteMatrix.wrap(new byte[][] {{1, 2}, {3}});         // throws IllegalArgumentException (not rectangular)
     * }</pre>
     *
     * @param a the two-dimensional byte array to wrap, or a zero-row array for an empty matrix; must not be {@code null}
     * @return a new matrix sharing {@code a}'s rows, or the shared empty matrix if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row of {@code a} is {@code null}, or if the rows have
     *         different lengths (i.e. the array is not rectangular), or if two positions reference the same row array
     */
    public static ByteMatrix wrap(final byte[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);
        return a.length == 0 ? EMPTY_BYTE_MATRIX : new ByteMatrix(a);
    }

    /**
     * Creates a {@code ByteMatrix} that owns a defensive deep copy of the supplied two-dimensional array.
     *
     * <p>When {@code a} has at least one row, unlike {@link #wrap(byte[]...)}, which copies the outer array but shares the caller's rows,
     * this factory allocates a new outer array and clones every row. Subsequent modifications to {@code a}
     * (or its rows) are therefore <b>not</b> visible through the returned matrix, and vice versa. A zero-row
     * input is canonicalized to the shared empty matrix, so its outer-array identity is not retained.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * byte[][] data = {{1, 2}, {3, 4}};
     * ByteMatrix matrix = ByteMatrix.copyOf(data);
     * data[0][0] = 10;
     * matrix.get(0, 0);                       // returns (byte) 1 (copy is independent)
     *
     * ByteMatrix.copyOf((byte[][]) null);            // throws IllegalArgumentException
     * ByteMatrix.copyOf(new byte[][] {{1, 2}, {3}}); // throws IllegalArgumentException (non-rectangular)
     * }</pre>
     *
     * <p>Because every row is cloned, an input that repeats the same row array is accepted here,
     * while {@code wrap(...)} would reject it.</p>
     *
     * @param a the two-dimensional byte array to copy, or a zero-row array for an empty matrix; must not be {@code null}
     * @return a new {@code ByteMatrix} backed by a deep copy of {@code a}, or the shared empty matrix if {@code a} has no rows
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row of {@code a} is {@code null}, or if the rows have
     *         different lengths (i.e. the array is not rectangular)
     * @see #wrap(byte[]...)
     * @see #copy()
     */
    public static ByteMatrix copyOf(final byte[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_BYTE_MATRIX;
        }

        final byte[][] rows = snapshotRectangularRows(a);
        final int columnCount = rows[0].length;

        for (int i = 0; i < rows.length; i++) {
            rows[i] = columnCount == 0 ? new byte[0] : rows[i].clone();
        }

        return wrapResult(rows, columnCount);
    }

    /**
     * Creates a new {@code 1 x columnCount} matrix filled with random byte values uniformly distributed
     * across the full byte range {@code [Byte.MIN_VALUE, Byte.MAX_VALUE]}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.randomRow(5);
     * matrix.rowCount();             // returns 1
     * matrix.columnCount();          // returns 5 (values are random in [-128, 127])
     *
     * ByteMatrix none = ByteMatrix.randomRow(0);
     * none.columnCount();            // returns 0 (1x0 matrix)
     *
     * ByteMatrix.randomRow(-1);      // throws IllegalArgumentException (negative columnCount)
     * }</pre>
     *
     * @param columnCount the number of columns in the new matrix; must be {@code >= 0}
     * @return a new {@code ByteMatrix} of dimensions {@code 1 x columnCount} filled with random values
     * @throws IllegalArgumentException if {@code columnCount} is negative
     * @see #randomRow(int, RandomGenerator)
     * @see #random(int, int)
     */
    public static ByteMatrix randomRow(final int columnCount) throws IllegalArgumentException {
        return random(1, columnCount);
    }

    /**
     * Creates a {@code 1 x columnCount} matrix filled with random byte values uniformly distributed
     * across the full byte range {@code [Byte.MIN_VALUE, Byte.MAX_VALUE]} using the caller-supplied
     * random source. Supplying the source makes generation reproducible when it has a fixed seed.
     *
     * <p>When {@code columnCount > 0}, the row is filled with a single call to
     * {@link RandomGenerator#nextBytes(byte[]) randomGenerator.nextBytes(byte[])}; when
     * {@code columnCount == 0}, {@code randomGenerator} is not invoked. The matrix stores a
     * copy of the generated bytes, so a retained buffer cannot modify the row later.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix m1 = ByteMatrix.randomRow(5, new java.util.Random(42L));
     * ByteMatrix m2 = ByteMatrix.randomRow(5, new java.util.Random(42L));
     * m1.equals(m2);                                // returns true (reproducible with same seed)
     *
     * ByteMatrix.randomRow(0, new java.util.Random(42L)).columnCount(); // returns 0 (1x0 matrix)
     * ByteMatrix.randomRow(-1, new java.util.Random(42L));              // throws IllegalArgumentException
     * ByteMatrix.randomRow(5, null);                                    // throws IllegalArgumentException
     * }</pre>
     *
     * @param columnCount the number of columns; must be non-negative
     * @param randomGenerator the random source; must not be {@code null}
     * @return the generated single-row matrix
     * @throws IllegalArgumentException if {@code columnCount} is negative, or if {@code randomGenerator} is {@code null}
     * @throws RuntimeException if {@code randomGenerator.nextBytes(byte[])} fails while generating matrix elements
     * @see #randomRow(int)
     * @see #random(int, int, RandomGenerator)
     */
    public static ByteMatrix randomRow(final int columnCount, final RandomGenerator randomGenerator) throws IllegalArgumentException, RuntimeException {
        return random(1, columnCount, randomGenerator);
    }

    /**
     * Creates a new matrix of the specified dimensions filled with random byte values uniformly
     * distributed across the full byte range {@code [Byte.MIN_VALUE, Byte.MAX_VALUE]}.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.random(2, 3);
     * matrix.rowCount();             // returns 2
     * matrix.columnCount();          // returns 3 (values are random in [-128, 127])
     *
     * ByteMatrix none = ByteMatrix.random(0, 0);
     * none.isEmpty();                // returns true
     *
     * ByteMatrix.random(-1, 3);      // throws IllegalArgumentException (negative rowCount)
     * ByteMatrix.random(0, 3).columnCount(); // returns 3 (shape is preserved)
     * }</pre>
     *
     * @param rowCount the number of rows in the new matrix; must be {@code >= 0}
     * @param columnCount the number of columns in the new matrix; must be {@code >= 0}
     * @return a new {@code ByteMatrix} of dimensions {@code rowCount x columnCount} filled with random values,
     *         or the shared {@link #empty()} instance when both dimensions are zero
     * @throws IllegalArgumentException if {@code rowCount} or {@code columnCount} is negative
     * @see #random(int, int, RandomGenerator)
     * @see #randomRow(int)
     */
    public static ByteMatrix random(final int rowCount, final int columnCount) throws IllegalArgumentException {
        checkNonNegativeShape(rowCount, columnCount);

        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        final byte[][] a = newRows(rowCount, columnCount);
        fillWithRandomBytes(a, ThreadLocalRandom.current());

        return wrapResult(a, columnCount);
    }

    /**
     * Fills {@code rows} in row-major order with the bytes of {@code rnd.nextLong()}, lowest byte first, carrying the
     * leftover bytes of one row's last draw into the next row, so that every drawn byte is used and {@code nextLong()} is
     * called {@code ceil(cells / 8)} times. As in {@code ShortMatrix} and {@code CharMatrix}: {@code ThreadLocalRandom}
     * inherits {@code Random.nextBytes(byte[])}, which draws only four bytes per {@code nextInt()} through a generic
     * per-byte loop.
     *
     * @param rows the rows to fill, all of the same length
     * @param rnd the source of the random bits
     */
    static void fillWithRandomBytes(final byte[][] rows, final RandomGenerator rnd) {
        long bits = 0;
        int available = 0;

        for (final byte[] row : rows) {
            final int columnCount = row.length;
            int j = 0;

            while (available > 0 && j < columnCount) {
                row[j++] = (byte) bits;
                bits >>>= Byte.SIZE;
                available--;
            }

            for (final int limit = columnCount - 7; j < limit; j += 8) {
                final long chunk = rnd.nextLong();
                row[j] = (byte) chunk;
                row[j + 1] = (byte) (chunk >>> 8);
                row[j + 2] = (byte) (chunk >>> 16);
                row[j + 3] = (byte) (chunk >>> 24);
                row[j + 4] = (byte) (chunk >>> 32);
                row[j + 5] = (byte) (chunk >>> 40);
                row[j + 6] = (byte) (chunk >>> 48);
                row[j + 7] = (byte) (chunk >>> 56);
            }

            if (j < columnCount) {
                bits = rnd.nextLong();
                available = 8;

                do {
                    row[j++] = (byte) bits;
                    bits >>>= Byte.SIZE;
                    available--;
                } while (j < columnCount);
            }
        }
    }

    /**
     * Creates a matrix filled with random byte values uniformly distributed across the full byte
     * range {@code [Byte.MIN_VALUE, Byte.MAX_VALUE]} using the caller-supplied random source.
     * Supplying a seeded source makes generation reproducible.
     *
     * <p>When {@code rowCount > 0 && columnCount > 0}, each row is filled by calling
     * {@link RandomGenerator#nextBytes(byte[]) randomGenerator.nextBytes(byte[])} once per row in
     * ascending row order ({@code 0} to {@code rowCount - 1}). The buffer passed to the generator
     * may be reused across calls. Each row stores its own copy of the generated bytes. When
     * {@code rowCount == 0 || columnCount == 0} ({@code elementCount == 0}),
     * {@code randomGenerator} is not invoked.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix m1 = ByteMatrix.random(2, 3, new java.util.Random(42L));
     * ByteMatrix m2 = ByteMatrix.random(2, 3, new java.util.Random(42L));
     * m1.equals(m2);                                  // returns true (reproducible with same seed)
     *
     * ByteMatrix.random(0, 3, new java.util.Random(1L)).columnCount(); // returns 3 (shape preserved)
     * ByteMatrix.random(0, 0, new java.util.Random(1L)).isEmpty();     // returns true
     * ByteMatrix.random(2, 3, null);                                   // throws IllegalArgumentException
     * }</pre>
     *
     * @param rowCount the number of rows; must be non-negative
     * @param columnCount the number of columns; must be non-negative
     * @param randomGenerator the random source; must not be {@code null}
     * @return a matrix with the requested shape, including shape-preserving {@code 0 x N} and
     *         {@code N x 0} results, or the shared {@link #empty()} instance when both dimensions are zero
     * @throws IllegalArgumentException if {@code rowCount} or {@code columnCount} is negative, or if {@code randomGenerator} is {@code null}
     * @throws RuntimeException if {@code randomGenerator.nextBytes(byte[])} fails while generating matrix elements
     * @see #random(int, int)
     * @see #randomRow(int, RandomGenerator)
     */
    public static ByteMatrix random(final int rowCount, final int columnCount, final RandomGenerator randomGenerator)
            throws IllegalArgumentException, RuntimeException {
        checkNonNegativeShape(rowCount, columnCount);
        N.checkArgNotNull(randomGenerator, cs.randomGenerator);

        if (rowCount == 0 || columnCount == 0) {
            return newBlankResult(rowCount, columnCount);
        }

        final Class<?> genClass = randomGenerator.getClass();
        if (genClass == java.util.Random.class || genClass == java.util.SplittableRandom.class || randomGenerator instanceof ThreadLocalRandom) {
            // Standard JDK generators never retain the passed array, so fill freshly owned rows directly.
            final byte[][] a = new byte[rowCount][];
            for (int i = 0; i < rowCount; i++) {
                final byte[] row = new byte[columnCount];
                randomGenerator.nextBytes(row);
                a[i] = row;
            }
            return wrapResult(a, columnCount);
        }

        // A custom generator may retain the array passed to nextBytes. Never give it a backing row,
        // and draw row 0 before allocating the outer table so an immediate failure avoids throwaway storage.
        final byte[] buffer = new byte[columnCount];
        randomGenerator.nextBytes(buffer);
        final byte[][] a = new byte[rowCount][];
        a[0] = buffer.clone();
        for (int i = 1; i < rowCount; i++) {
            randomGenerator.nextBytes(buffer);
            a[i] = buffer.clone();
        }

        return wrapResult(a, columnCount);
    }

    /**
     * Creates a single-row {@code ByteMatrix} containing a half-open range of byte values.
     * The range is {@code [startInclusive, endExclusive)} with an implicit step of {@code +1}.
     * If {@code endExclusive <= startInclusive}, a {@code 1x0} matrix is returned.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix range = ByteMatrix.range((byte) 1, (byte) 5);
     * range.rowView(0);                                  // returns [1, 2, 3, 4]
     * range.columnCount();                               // returns 4
     *
     * ByteMatrix single = ByteMatrix.range((byte) 3, (byte) 4);
     * single.rowView(0);                                  // returns [3]
     *
     * ByteMatrix empty = ByteMatrix.range((byte) 5, (byte) 5);
     * empty.columnCount();                               // returns 0 (start == end -> 1x0)
     *
     * ByteMatrix reversed = ByteMatrix.range((byte) 5, (byte) 1);
     * reversed.columnCount();                            // returns 0 (start > end -> 1x0)
     * }</pre>
     *
     * @param startInclusive the starting byte value (inclusive)
     * @param endExclusive the ending byte value (exclusive)
     * @return a single-row {@code ByteMatrix} containing the range of values
     */
    public static ByteMatrix range(final byte startInclusive, final byte endExclusive) {
        final byte[] row = ownedRangeRow(Array.range(startInclusive, endExclusive));
        return wrapResult(new byte[][] { row }, row.length);
    }

    /**
     * Creates a single-row {@code ByteMatrix} containing the half-open range
     * {@code [startInclusive, endExclusive)} stepped by {@code step}.
     * Supports both ascending (positive step) and descending (negative step) sequences.
     * If the step direction does not advance from {@code startInclusive} toward {@code endExclusive},
     * a {@code 1x0} matrix is returned.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix range = ByteMatrix.range((byte) 0, (byte) 10, (byte) 2);
     * range.rowView(0);                                          // returns [0, 2, 4, 6, 8]
     *
     * ByteMatrix desc = ByteMatrix.range((byte) 10, (byte) 0, (byte) -2);
     * desc.rowView(0);                                           // returns [10, 8, 6, 4, 2]
     *
     * ByteMatrix wrongDir = ByteMatrix.range((byte) 0, (byte) 10, (byte) -1);
     * wrongDir.columnCount();                                   // returns 0 (step points away from end -> 1x0)
     *
     * ByteMatrix.range((byte) 0, (byte) 10, (byte) 0);          // throws IllegalArgumentException (step is zero)
     * }</pre>
     *
     * @param startInclusive the starting byte value (inclusive)
     * @param endExclusive the ending byte value (exclusive)
     * @param step the step size (must not be zero; can be positive or negative)
     * @return a new {@code 1 × n} {@code ByteMatrix} of values from {@code startInclusive} stepped by {@code step}
     * @throws IllegalArgumentException if {@code step} is zero
     */
    public static ByteMatrix range(final byte startInclusive, final byte endExclusive, final byte step) throws IllegalArgumentException {
        N.checkArgument(step != 0, "Parameter '{}' cannot be zero", cs.step);

        final byte[] row = ownedRangeRow(Array.range(startInclusive, endExclusive, step));
        return wrapResult(new byte[][] { row }, row.length);
    }

    /**
     * Creates a single-row {@code ByteMatrix} containing a closed range of byte values.
     * The range is {@code [startInclusive, endInclusive]} with an implicit step of {@code +1}.
     * If {@code endInclusive < startInclusive}, a {@code 1x0} matrix is returned.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix range = ByteMatrix.rangeClosed((byte) 1, (byte) 4);
     * range.rowView(0);                                   // returns [1, 2, 3, 4]
     *
     * ByteMatrix single = ByteMatrix.rangeClosed((byte) 7, (byte) 7);
     * single.rowView(0);                                  // returns [7] (end is inclusive)
     *
     * ByteMatrix empty = ByteMatrix.rangeClosed((byte) 5, (byte) 1);
     * empty.columnCount();                               // returns 0 (start > end -> 1x0)
     *
     * ByteMatrix.rangeClosed((byte) 0, (byte) 3).columnCount();   // returns 4
     * }</pre>
     *
     * @param startInclusive the starting byte value (inclusive)
     * @param endInclusive the ending byte value (inclusive)
     * @return a single-row {@code ByteMatrix} containing the range of values
     */
    public static ByteMatrix rangeClosed(final byte startInclusive, final byte endInclusive) {
        final byte[] row = ownedRangeRow(Array.rangeClosed(startInclusive, endInclusive));
        return wrapResult(new byte[][] { row }, row.length);
    }

    /**
     * Creates a single-row {@code ByteMatrix} containing the closed range
     * {@code [startInclusive, endInclusive]} stepped by {@code step}.
     * Supports both ascending (positive step) and descending (negative step) sequences.
     * The end value is included only if it is reachable by stepping from start. If the step direction
     * does not advance from {@code startInclusive} toward a different {@code endInclusive}, a {@code 1x0} matrix is returned.
     * Equal bounds produce a single element for any nonzero step; a zero step is rejected even when the bounds are equal.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix range = ByteMatrix.rangeClosed((byte) 0, (byte) 8, (byte) 2);
     * range.rowView(0);                                          // returns [0, 2, 4, 6, 8]
     *
     * ByteMatrix partial = ByteMatrix.rangeClosed((byte) 0, (byte) 9, (byte) 2);
     * partial.rowView(0);                                        // returns [0, 2, 4, 6, 8] (9 not reachable)
     *
     * ByteMatrix desc = ByteMatrix.rangeClosed((byte) 10, (byte) 0, (byte) -2);
     * desc.rowView(0);                                           // returns [10, 8, 6, 4, 2, 0]
     *
     * ByteMatrix.rangeClosed((byte) 0, (byte) 8, (byte) 0);     // throws IllegalArgumentException (step is zero)
     * }</pre>
     *
     * @param startInclusive the starting byte value (inclusive)
     * @param endInclusive the ending byte value (inclusive, if reachable by stepping)
     * @param step the step size (must not be zero; can be positive or negative)
     * @return a new {@code 1 × n} {@code ByteMatrix} of values from {@code startInclusive} stepped by {@code step}
     * @throws IllegalArgumentException if {@code step} is zero
     */
    public static ByteMatrix rangeClosed(final byte startInclusive, final byte endInclusive, final byte step) throws IllegalArgumentException {
        N.checkArgument(step != 0, "Parameter '{}' cannot be zero", cs.step);

        final byte[] row = ownedRangeRow(Array.rangeClosed(startInclusive, endInclusive, step));
        return wrapResult(new byte[][] { row }, row.length);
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
    private static byte[] ownedRangeRow(final byte[] row) {
        return row.length == 0 ? new byte[0] : row;
    }

    /**
     * Creates a square matrix from the specified main diagonal elements (upper-left to lower-right).
     * All other elements are set to zero.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.ofMainDiagonal(new byte[] {1, 2, 3});
     * matrix.get(0, 0);                       // returns (byte) 1
     * matrix.get(1, 1);                       // returns (byte) 2
     * matrix.get(0, 1);                       // returns (byte) 0 (off-diagonal)
     * // matrix is [[1, 0, 0], [0, 2, 0], [0, 0, 3]]
     *
     * ByteMatrix.ofMainDiagonal(null);                    // throws IllegalArgumentException (null array)
     * ByteMatrix.ofMainDiagonal(new byte[0]).isEmpty();   // returns true
     * }</pre>
     *
     * @param mainDiagonal the array of main-diagonal elements; must not be {@code null}, but may be empty
     * @return a new {@code n x n} {@code ByteMatrix} (where {@code n = mainDiagonal.length}) with
     *         the supplied values on the main diagonal and {@code 0} elsewhere; the shared empty
     *         matrix if {@code mainDiagonal} is empty
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null}
     * @see #ofAntiDiagonal(byte[])
     * @see #ofDiagonals(byte[], byte[])
     */
    public static ByteMatrix ofMainDiagonal(final byte[] mainDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(mainDiagonal, cs.mainDiagonal);

        return ofDiagonals(mainDiagonal, null);
    }

    /**
     * Creates a square matrix from the specified anti-diagonal elements (upper-right to lower-left).
     * All other elements are set to zero.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.ofAntiDiagonal(new byte[] {1, 2, 3});
     * matrix.get(0, 2);                       // returns (byte) 1
     * matrix.get(2, 0);                       // returns (byte) 3
     * matrix.get(0, 0);                       // returns (byte) 0 (off anti-diagonal)
     * // matrix is [[0, 0, 1], [0, 2, 0], [3, 0, 0]]
     *
     * ByteMatrix.ofAntiDiagonal(null);                    // throws IllegalArgumentException (null array)
     * ByteMatrix.ofAntiDiagonal(new byte[0]).isEmpty();   // returns true
     * }</pre>
     *
     * @param antiDiagonal the array of anti-diagonal elements; must not be {@code null}, but may be empty
     * @return a new {@code n x n} {@code ByteMatrix} (where {@code n = antiDiagonal.length}) with
     *         the supplied values on the anti-diagonal and {@code 0} elsewhere; the shared empty
     *         matrix if {@code antiDiagonal} is empty
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null}
     * @see #ofMainDiagonal(byte[])
     * @see #ofDiagonals(byte[], byte[])
     */
    public static ByteMatrix ofAntiDiagonal(final byte[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);

        return ofDiagonals(null, antiDiagonal);
    }

    /**
     * Creates a square matrix from the specified main diagonal and anti-diagonal elements.
     * All other elements are set to zero. At least one array must be non-{@code null}; if both arrays
     * contain elements, they must have the same length.
     * The resulting matrix has dimensions {@code n×n} where {@code n} is the length of the non-empty diagonal array.
     * When both diagonals are provided and they overlap (at the center element of odd-sized matrices),
     * the main diagonal value takes precedence.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.ofDiagonals(new byte[] {1, 2, 3}, new byte[] {4, 5, 6});
     * matrix.get(0, 0);                       // returns (byte) 1 (main diagonal)
     * matrix.get(0, 2);                       // returns (byte) 4 (anti-diagonal)
     * matrix.get(1, 1);                       // returns (byte) 2 (overlap: main takes precedence)
     * // matrix is [[1, 0, 4], [0, 2, 0], [6, 0, 3]]
     *
     * ByteMatrix.ofDiagonals(null, null);                              // throws IllegalArgumentException (both null)
     * ByteMatrix.ofDiagonals(new byte[] {1, 2}, new byte[] {3, 4, 5}); // throws IllegalArgumentException (length mismatch)
     * }</pre>
     *
     * @param mainDiagonal the array of main diagonal elements; may be {@code null} if {@code antiDiagonal} is non-{@code null};
     *        may be empty
     * @param antiDiagonal the array of anti-diagonal elements; may be {@code null} if {@code mainDiagonal} is non-{@code null};
     *        may be empty
     * @return a square matrix with the specified diagonals, or an empty matrix when both supplied diagonals are empty or one is {@code null} and the other is empty
     * @throws IllegalArgumentException if both {@code mainDiagonal} and {@code antiDiagonal} are {@code null}, or if both arrays are non-empty and have different lengths
     * @see #ofMainDiagonal(byte[])
     * @see #ofAntiDiagonal(byte[])
     */
    public static ByteMatrix ofDiagonals(final byte[] mainDiagonal, final byte[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgument(mainDiagonal != null || antiDiagonal != null, "Both '{}' and '{}' cannot be null", cs.mainDiagonal, cs.antiDiagonal);

        final boolean hasMain = N.notEmpty(mainDiagonal);
        final boolean hasAnti = N.notEmpty(antiDiagonal);

        N.checkArgument(!hasMain || !hasAnti || mainDiagonal.length == antiDiagonal.length,
                "The lengths of 'mainDiagonal' and 'antiDiagonal' must be the same: mainDiagonal length={}, antiDiagonal length={}", N.len(mainDiagonal),
                N.len(antiDiagonal));

        final int len = hasMain ? mainDiagonal.length : (hasAnti ? antiDiagonal.length : 0);

        if (len == 0) {
            return EMPTY_BYTE_MATRIX;
        }

        final byte[][] result = newRows(len, len);

        if (hasMain && hasAnti) {
            // Write anti-diagonal first so mainDiagonal wins at the center cell when len is odd.
            for (int i = 0; i < len; i++) {
                final byte[] row = result[i];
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
     * Converts a boxed {@code Matrix<Byte>} to a primitive {@code ByteMatrix}.
     * {@code null} entries in the input matrix are converted to {@code 0}.
     *
     * <p>This method performs the opposite operation of {@link #boxed()}, converting
     * from object-based {@code Byte} values to primitive {@code byte} values. This conversion
     * improves memory efficiency and performance when working with large matrices.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Byte> boxed = Matrix.wrap(Byte.class, new Byte[][] {{1, 2}, {null, 4}});
     * ByteMatrix primitive = ByteMatrix.unbox(boxed);
     * primitive.get(0, 1);                               // returns (byte) 2
     * primitive.get(1, 0);                               // returns (byte) 0 (null becomes 0)
     *
     * Matrix<Byte> emptyBoxed = Matrix.empty(Byte.class);
     * ByteMatrix.unbox(emptyBoxed).isEmpty();            // returns true
     *
     * ByteMatrix.unbox((Matrix<Byte>) null);             // throws IllegalArgumentException
     * }</pre>
     *
     * @param x the boxed {@code Matrix<Byte>} to convert; must not be {@code null}
     * @return a {@code ByteMatrix} with the same shape as {@code x}, using the shared {@link #empty()}
     *         instance for {@code 0 x 0} and independent rows for every other shape
     * @throws IllegalArgumentException if {@code x} is {@code null}
     * @throws ClassCastException if an unchecked conversion left a non-null cell of a type other than {@code Byte}
     * @see #boxed()
     */
    public static ByteMatrix unbox(final Matrix<Byte> x) throws IllegalArgumentException, ClassCastException {
        N.checkArgNotNull(x, cs.x);

        if (x.isEmpty()) {
            return newBlankResult(x.rowCount, x.columnCount);
        }

        // An unchecked cast can hide incompatible cells. Mapping checks each value as it
        // goes, allocates rows on demand and stops large parallel batches on failure.
        if (x.elementType != Byte.class) {
            return x.mapToByte(value -> value == null ? BYTE_0 : value);
        }

        final int rowCount = x.rowCount;
        final int columnCount = x.columnCount;
        final byte[][] result = newRows(rowCount, columnCount);

        final Byte[][] src = x.a;

        if (Matrices.shouldRunInParallel(x, x.elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final Byte[] srcRow = src[i];
                    final byte[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        final Byte value = srcRow[j];
                        resultRow[j] = value == null ? BYTE_0 : value.byteValue();
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final Byte[] srcRow = src[i];
                final byte[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    final Byte value = srcRow[j];
                    resultRow[j] = value == null ? BYTE_0 : value.byteValue();
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Returns the element at the specified row and column indices.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * matrix.get(0, 1);                  // returns (byte) 2
     * matrix.get(1, 0);                  // returns (byte) 3
     * matrix.get(2, 0);                  // throws ArrayIndexOutOfBoundsException (row out of bounds)
     * matrix.get(0, 5);                  // throws ArrayIndexOutOfBoundsException (column out of bounds)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @return the byte element at position {@code (rowIndex, columnIndex)}
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public byte get(final int rowIndex, final int columnIndex) throws ArrayIndexOutOfBoundsException {
        return a[rowIndex][columnIndex];
    }

    /**
     * Returns the element at the specified point.
     * This is a convenience method that accepts a Point object instead of separate row and column indices.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * matrix.get(Point.of(0, 1));        // returns (byte) 2
     * matrix.get(Point.of(1, 1));        // returns (byte) 4
     * matrix.get(Point.of(5, 0));        // throws ArrayIndexOutOfBoundsException (row out of bounds)
     * matrix.get((Point) null);          // throws IllegalArgumentException (point is null)
     * }</pre>
     *
     * @param point the point containing row and column indices (must not be {@code null})
     * @return the byte element at the specified point
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)},
     *         or if {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #get(int, int)
     */
    public byte get(final Point point) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        return a[point.rowIndex()][point.columnIndex()];
    }

    /**
     * Sets the element at the specified row and column indices.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * matrix.set(0, 1, (byte) 9);
     * matrix.get(0, 1);                  // returns (byte) 9
     * matrix.set(1, 0, (byte) -5);
     * matrix.get(1, 0);                  // returns (byte) -5
     * matrix.set(2, 0, (byte) 1);        // throws ArrayIndexOutOfBoundsException (row out of bounds)
     * matrix.set(0, 9, (byte) 1);        // throws ArrayIndexOutOfBoundsException (column out of bounds)
     * }</pre>
     *
     * @param rowIndex the row index (0-based)
     * @param columnIndex the column index (0-based)
     * @param value the new byte value to store at the specified position
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public void set(final int rowIndex, final int columnIndex, final byte value) throws ArrayIndexOutOfBoundsException {
        a[rowIndex][columnIndex] = value;
    }

    /**
     * Sets the element at the specified point to the given value.
     * This is a convenience method that accepts a Point object instead of separate row and column indices.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * matrix.set(Point.of(0, 1), (byte) 9);
     * matrix.get(Point.of(0, 1));        // returns (byte) 9
     * matrix.set(Point.of(1, 0), (byte) 7);
     * matrix.get(1, 0);                       // returns (byte) 7
     * matrix.set(Point.of(5, 0), (byte) 1);   // throws ArrayIndexOutOfBoundsException (out of bounds)
     * matrix.set((Point) null, (byte) 1);     // throws IllegalArgumentException (point is null)
     * }</pre>
     *
     * @param point the point containing row and column indices (must not be {@code null})
     * @param value the new byte value to set at the specified point
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)},
     *         or if {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #set(int, int, byte)
     */
    public void set(final Point point, final byte value) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        a[point.rowIndex()][point.columnIndex()] = value;
    }

    /**
     * Returns the element directly above the specified position, or an empty {@link OptionalByte}
     * if the position is on the top edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalByte} is returned for the top
     * row instead of an out-of-bounds exception.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * matrix.valueAbove(1, 0).get();        // returns (byte) 1
     * matrix.valueAbove(1, 1).get();        // returns (byte) 2
     *
     * matrix.valueAbove(0, 0).isPresent();  // returns false (top row, no cell above)
     * matrix.valueAbove(2, 0);              // throws IndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalByte} containing the element at position {@code (rowIndex - 1, columnIndex)},
     *         or empty if {@code rowIndex == 0}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalByte valueAbove(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == 0 ? OptionalByte.empty() : OptionalByte.of(a[rowIndex - 1][columnIndex]);
    }

    /**
     * Returns the element directly below the specified position, or an empty {@link OptionalByte}
     * if the position is on the bottom edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalByte} is returned for the
     * bottom row instead of an out-of-bounds exception.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * matrix.valueBelow(0, 0).get();        // returns (byte) 3
     * matrix.valueBelow(0, 1).get();        // returns (byte) 4
     *
     * matrix.valueBelow(1, 0).isPresent();  // returns false (bottom row, no cell below)
     * matrix.valueBelow(2, 0);              // throws IndexOutOfBoundsException (row out of range)
     * }</pre>
     *
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalByte} containing the element at position {@code (rowIndex + 1, columnIndex)},
     *         or empty if {@code rowIndex == rowCount - 1}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalByte valueBelow(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == rowCount - 1 ? OptionalByte.empty() : OptionalByte.of(a[rowIndex + 1][columnIndex]);
    }

    /**
     * Returns the element directly to the left of the specified position, or an empty
     * {@link OptionalByte} if the position is on the leftmost edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalByte} is returned for the
     * leftmost column instead of an out-of-bounds exception.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * matrix.valueLeft(0, 1).get();         // returns (byte) 1
     * matrix.valueLeft(1, 1).get();         // returns (byte) 3
     *
     * matrix.valueLeft(0, 0).isPresent();   // returns false (leftmost column, no cell to the left)
     * matrix.valueLeft(0, 2);               // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalByte} containing the element at position {@code (rowIndex, columnIndex - 1)},
     *         or empty if {@code columnIndex == 0}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalByte valueLeft(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == 0 ? OptionalByte.empty() : OptionalByte.of(a[rowIndex][columnIndex - 1]);
    }

    /**
     * Returns the element directly to the right of the specified position, or an empty
     * {@link OptionalByte} if the position is on the rightmost edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalByte} is returned for the
     * rightmost column instead of an out-of-bounds exception.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * matrix.valueRight(0, 0).get();        // returns (byte) 2
     * matrix.valueRight(1, 0).get();        // returns (byte) 4
     *
     * matrix.valueRight(0, 1).isPresent();  // returns false (rightmost column, no cell to the right)
     * matrix.valueRight(0, 2);              // throws IndexOutOfBoundsException (column out of range)
     * }</pre>
     *
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalByte} containing the element at position {@code (rowIndex, columnIndex + 1)},
     *         or empty if {@code columnIndex == columnCount - 1}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalByte valueRight(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == columnCount - 1 ? OptionalByte.empty() : OptionalByte.of(a[rowIndex][columnIndex + 1]);
    }

    /**
     * Returns the specified row as a live reference to the underlying {@code byte[]} storage.
     *
     * <p><b>&#9888;&#65039; Live view:</b> This method returns the internal array, not a copy. Modifications to the
     * returned array will affect the matrix and vice versa. Use {@link #rowCopy(int)} if you need
     * an independent copy.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.rowView(0);                      // returns [1, 2, 3]
     * matrix.rowView(1);                      // returns [4, 5, 6]
     *
     * byte[] firstRow = matrix.rowView(0);
     * firstRow[0] = (byte) 10;
     * matrix.get(0, 0);                       // returns (byte) 10 (live view is shared)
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
    public byte[] rowView(final int rowIndex) throws IndexOutOfBoundsException {
        checkRowIndex(rowIndex);

        return a[rowIndex];
    }

    /**
     * Returns a defensive copy of the specified row as a new {@code byte[]}.
     * Changes to the returned array do not affect this matrix and vice versa.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.rowCopy(0);                      // returns [1, 2, 3]
     * matrix.rowCopy(1);                      // returns [4, 5, 6]
     *
     * byte[] firstRow = matrix.rowCopy(0);
     * firstRow[0] = (byte) 10;
     * matrix.get(0, 0);                       // returns (byte) 1 (copy is independent)
     *
     * matrix.rowCopy(-1);                     // throws IndexOutOfBoundsException
     * matrix.rowCopy(2);                      // throws IndexOutOfBoundsException (rowIndex >= rowCount)
     * }</pre>
     *
     * @param rowIndex the index of the row to retrieve (0-based)
     * @return a new byte array of length {@code columnCount} containing the values of the specified row
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @see #rowView(int)
     * @see #columnCopy(int)
     */
    @Override
    public byte[] rowCopy(final int rowIndex) throws IndexOutOfBoundsException {
        checkRowIndex(rowIndex);

        return a[rowIndex].clone();
    }

    /**
     * Returns a defensive copy of the specified column as a new {@code byte[]}.
     *
     * <p>Unlike {@link #rowView(int)}, this method always returns a new array copy since
     * columns are not stored contiguously in memory. Modifications to the returned array
     * will not affect the matrix.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.columnCopy(0);                   // returns [1, 4]
     * matrix.columnCopy(2);                   // returns [3, 6]
     *
     * byte[] firstColumn = matrix.columnCopy(0);
     * firstColumn[0] = (byte) 10;
     * matrix.get(0, 0);                       // returns (byte) 1 (copy is independent)
     *
     * matrix.columnCopy(-1);                  // throws IndexOutOfBoundsException
     * matrix.columnCopy(3);                   // throws IndexOutOfBoundsException (columnIndex >= columnCount)
     * }</pre>
     *
     * @param columnIndex the index of the column to retrieve (0-based)
     * @return a new byte array of length {@code rowCount} containing the values of the specified column
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @see #rowCopy(int)
     * @see #rowView(int)
     */
    @Override
    public byte[] columnCopy(final int columnIndex) throws IndexOutOfBoundsException {
        checkColumnIndex(columnIndex);

        final byte[] c = new byte[rowCount];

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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.setRow(0, new byte[] {7, 8, 9});
     * matrix.rowCopy(0);                      // returns [7, 8, 9]
     *
     * matrix.setRow(1, new byte[] {0, 0, 0});
     * matrix.get(1, 1);                       // returns (byte) 0
     *
     * matrix.setRow(0, new byte[] {1, 2});     // throws IllegalArgumentException (length != columnCount)
     * matrix.setRow(5, new byte[] {1, 2, 3});  // throws IndexOutOfBoundsException (rowIndex out of bounds)
     * }</pre>
     *
     * @param rowIndex the index of the row to set (0-based)
     * @param row the array of values to copy into the row; must be non-{@code null} and of length {@code columnCount}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @throws IllegalArgumentException if {@code row} is {@code null} or if {@code row.length != columnCount}
     */
    public void setRow(final int rowIndex, final byte[] row) throws IndexOutOfBoundsException, IllegalArgumentException {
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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.setColumn(0, new byte[] {7, 8});
     * matrix.columnCopy(0);                   // returns [7, 8]
     *
     * matrix.setColumn(2, new byte[] {0, 0});
     * matrix.get(1, 2);                       // returns (byte) 0
     *
     * matrix.setColumn(0, new byte[] {1, 2, 3}); // throws IllegalArgumentException (length != rowCount)
     * matrix.setColumn(5, new byte[] {1, 2});    // throws IndexOutOfBoundsException (columnIndex out of bounds)
     * }</pre>
     *
     * @param columnIndex the index of the column to set (0-based)
     * @param column the array of values to copy into the column; must be non-{@code null} and of length {@code rowCount}
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @throws IllegalArgumentException if {@code column} is {@code null} or if {@code column.length != rowCount}
     */
    public void setColumn(final int columnIndex, final byte[] column) throws IndexOutOfBoundsException, IllegalArgumentException {
        checkColumnIndex(columnIndex);
        N.checkArgNotNull(column, cs.column);
        N.checkArgument(column.length == rowCount, MSG_COLUMN_LENGTH_MISMATCH, rowCount, column.length);

        if (rowCount == columnCount) {
            // Aliasing is only possible when square (column == a[k] for some k). The loop modifies column
            // only at i == k by writing column[columnIndex]; when k < columnIndex that overwrites the value
            // read at i == columnIndex. Saving and restoring that single cell preserves snapshot semantics in O(1).
            final byte saved = column[columnIndex];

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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.updateRow(0, b -> (byte) (b * 2));
     * matrix.rowView(0);                          // returns [2, 4, 6]
     *
     * matrix.updateRow(1, b -> (byte) (b + 10));
     * matrix.rowView(1);                          // returns [14, 15, 16]
     *
     * matrix.updateRow(5, b -> b);               // throws IndexOutOfBoundsException (row out of bounds)
     * matrix.updateRow(0, (Throwables.ByteUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (operator is null)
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
    public <E extends Exception> void updateRow(final int rowIndex, final Throwables.ByteUnaryOperator<E> operator)
            throws IndexOutOfBoundsException, IllegalArgumentException, E {
        checkRowIndex(rowIndex);
        N.checkArgNotNull(operator, cs.operator);

        final byte[] row = a[rowIndex];

        for (int i = 0; i < columnCount; i++) {
            row[i] = operator.applyAsByte(row[i]);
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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.updateColumn(1, b -> (byte) (b + 10));
     * matrix.columnCopy(1);                       // returns [12, 15]
     *
     * matrix.updateColumn(0, b -> (byte) (b * 0));
     * matrix.columnCopy(0);                       // returns [0, 0]
     *
     * matrix.updateColumn(9, b -> b);            // throws IndexOutOfBoundsException (column out of bounds)
     * matrix.updateColumn(0, (Throwables.ByteUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (operator is null)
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
    public <E extends Exception> void updateColumn(final int columnIndex, final Throwables.ByteUnaryOperator<E> operator)
            throws IndexOutOfBoundsException, IllegalArgumentException, E {
        checkColumnIndex(columnIndex);
        N.checkArgNotNull(operator, cs.operator);

        for (int i = 0; i < rowCount; i++) {
            final byte[] row = a[i];
            row[columnIndex] = operator.applyAsByte(row[columnIndex]);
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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.mainDiagonalCopy();                   // returns [1, 5, 9]
     *
     * ByteMatrix small = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * small.mainDiagonalCopy();                    // returns [1, 4]
     *
     * ByteMatrix.empty().mainDiagonalCopy();       // returns []
     * ByteMatrix nonSquare = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * nonSquare.mainDiagonalCopy();                // returns [1, 5]
     * }</pre>
     *
     * @return a new byte array containing a copy of the main diagonal elements
     */
    @Override
    public byte[] mainDiagonalCopy() {
        final int diagonalLength = diagonalLength();
        final byte[] res = new byte[diagonalLength];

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
     * <p>The supplied array may be one of this matrix's live backing rows (for example {@link #rowView(int) rowView(k)})
     * without snapshotting: {@code mainDiagonal[i]} is written to {@code a[i][i]}, so at {@code i == k}
     * it writes {@code a[k][k]} to itself without clobbering any unread element.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * matrix.setMainDiagonal(new byte[] {9, 8});
     * matrix.mainDiagonalCopy();              // returns [9, 8]
     * matrix.get(1, 1);                       // returns (byte) 8 (diagonal element updated)
     *
     * matrix.setMainDiagonal(new byte[] {1}); // throws IllegalArgumentException (wrong length)
     * ByteMatrix nonSquare = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * nonSquare.setMainDiagonal(new byte[] {1, 2}); // supported for a 2x3 matrix
     * }</pre>
     *
     * @param mainDiagonal the new values; length must equal {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
     */
    @Override
    public void setMainDiagonal(final byte[] mainDiagonal) throws IllegalArgumentException {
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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * matrix.updateMainDiagonal(b -> (byte) (b * b));
     * matrix.mainDiagonalCopy();                   // returns [1, 16]
     * matrix.get(0, 1);                            // returns (byte) 2 (off-diagonal unchanged)
     *
     * matrix.updateMainDiagonal((Throwables.ByteUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (operator is null)
     * ByteMatrix nonSquare = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * nonSquare.updateMainDiagonal(b -> b);       // supported for a rectangular matrix
     * }</pre>
     *
     * @param <E> the type of exception that the operator may throw
     * @param operator the operator to apply to each diagonal element; receives current element value and returns new value
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while transforming a matrix element
     */
    public <E extends Exception> void updateMainDiagonal(final Throwables.ByteUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        final int diagonalLength = diagonalLength();

        for (int i = 0; i < diagonalLength; i++) {
            final byte[] row = a[i];
            row[i] = operator.applyAsByte(row[i]);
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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.antiDiagonalCopy();                   // returns [3, 5, 7]
     *
     * ByteMatrix small = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * small.antiDiagonalCopy();                    // returns [2, 3]
     *
     * ByteMatrix.empty().antiDiagonalCopy();       // returns []
     * ByteMatrix nonSquare = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * nonSquare.antiDiagonalCopy();                // returns [3, 5]
     * }</pre>
     *
     * @return a new byte array containing a copy of the anti-diagonal elements
     */
    @Override
    public byte[] antiDiagonalCopy() {
        final int diagonalLength = diagonalLength();
        final byte[] res = new byte[diagonalLength];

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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * matrix.setAntiDiagonal(new byte[] {9, 8});
     * matrix.antiDiagonalCopy();              // returns [9, 8]
     * matrix.get(0, 1);                       // returns (byte) 9 (anti-diagonal cell)
     *
     * matrix.setAntiDiagonal(new byte[] {1}); // throws IllegalArgumentException (wrong length)
     * ByteMatrix nonSquare = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * nonSquare.setAntiDiagonal(new byte[] {1, 2}); // supported for a 2x3 matrix
     * }</pre>
     *
     * @param antiDiagonal the new values; length must equal {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null} or its length differs from
     *         {@code min(rowCount, columnCount)}
     */
    @Override
    public void setAntiDiagonal(final byte[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);
        final int diagonalLength = diagonalLength();
        N.checkArgument(antiDiagonal.length == diagonalLength, MSG_DIAGONAL_LENGTH_MISMATCH, diagonalLength, antiDiagonal.length);

        if (columnCount == diagonalLength) {
            // Aliasing is only possible when columnCount == diagonalLength (antiDiagonal == a[k] for k < diagonalLength).
            // Writing row k modifies column j = diagonalLength - 1 - k, which is only ever read when writing row j.
            // Reading each symmetric pair (i, j) before writing both cells preserves snapshot semantics in O(1) space.
            final int half = diagonalLength >>> 1;

            for (int i = 0, j = diagonalLength - 1; i < half; i++, j--) {
                final byte v1 = antiDiagonal[i];
                final byte v2 = antiDiagonal[j];
                a[i][j] = v1;
                a[j][i] = v2;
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
     * Rectangular matrices are supported; exactly {@code min(rowCount, columnCount)} cells are updated.
     *
     * <p>If {@code operator} throws, updates already completed are retained; this method does not
     * roll back changes.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * matrix.updateAntiDiagonal(b -> (byte) -b);
     * matrix.antiDiagonalCopy();                   // returns [-2, -3]
     * matrix.get(0, 0);                            // returns (byte) 1 (off anti-diagonal unchanged)
     *
     * matrix.updateAntiDiagonal((Throwables.ByteUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException (operator is null)
     * ByteMatrix nonSquare = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * nonSquare.updateAntiDiagonal(b -> b);       // supported for a rectangular matrix
     * }</pre>
     *
     * @param <E> the type of exception that the operator may throw
     * @param operator the operator to apply to each anti-diagonal element; receives current element value and returns new value
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while transforming a matrix element
     */
    public <E extends Exception> void updateAntiDiagonal(final Throwables.ByteUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        final int diagonalLength = diagonalLength();

        for (int i = 0; i < diagonalLength; i++) {
            final byte[] row = a[i];
            final int col = columnCount - i - 1;
            row[col] = operator.applyAsByte(row[col]);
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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * matrix.updateAll(b -> (byte) (b * 2));
     * matrix.rowView(0);                          // returns [2, 4]
     * matrix.rowView(1);                          // returns [6, 8]
     *
     * // Byte overflow wraps modulo 256
     * ByteMatrix big = ByteMatrix.wrap(new byte[][] {{127}});
     * big.updateAll(b -> (byte) (b + 1));
     * big.get(0, 0);                              // returns (byte) -128 (127 + 1 wraps)
     *
     * ByteMatrix.empty().updateAll(b -> (byte) 9);                               // no-op on empty matrix (no elements)
     * matrix.updateAll((Throwables.ByteUnaryOperator<RuntimeException>) null);   // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception that the operator may throw
     * @param operator the operator to apply to each element; receives the current element value
     *             and returns the new value
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while transforming a matrix element
     */
    public <E extends Exception> void updateAll(final Throwables.ByteUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final byte[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = operator.applyAsByte(row[j]);
                    }
                }
            });
        } else {
            for (final byte[] row : a) {
                for (int j = 0; j < columnCount; j++) {
                    row[j] = operator.applyAsByte(row[j]);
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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{0, 0}, {0, 0}});
     * matrix.updateAll((i, j) -> (byte) (i + j));
     * matrix.rowView(0);                          // returns [0, 1]
     * matrix.rowView(1);                          // returns [1, 2]
     *
     * ByteMatrix idx = ByteMatrix.wrap(new byte[][] {{0, 0, 0}});
     * idx.updateAll((i, j) -> (byte) j);
     * idx.rowView(0);                             // returns [0, 1, 2]
     *
     * ByteMatrix.empty().updateAll((i, j) -> (byte) 9);                            // no-op on empty matrix
     * matrix.updateAll((Throwables.IntBiFunction<Byte, RuntimeException>) null);   // throws IllegalArgumentException
     * matrix.updateAll((i, j) -> (Byte) null);                                     // throws NullPointerException (null auto-unboxing)
     * }</pre>
     *
     * @param <E> the type of exception that the mapper may throw
     * @param mapper the function that receives row index and column index (0-based) and returns
     *             the new value for that position; the returned {@code Byte} is unboxed, so it
     *             must not be {@code null}
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping matrix coordinates
     * @throws NullPointerException if {@code mapper} returns {@code null} for any position
     */
    public <E extends Exception> void updateAll(final Throwables.IntBiFunction<? extends Byte, E> mapper)
            throws IllegalArgumentException, E, NullPointerException {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final byte[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = mapper.apply(i, j);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final byte[] row = a[i];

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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{-1, 2, -3}, {4, -5, 6}});
     * matrix.replaceIf(b -> b < 0, (byte) 0);
     * matrix.get(0, 0);                       // returns (byte) 0 (-1 replaced)
     * matrix.get(1, 0);                       // returns (byte) 4 (unchanged)
     *
     * matrix.replaceIf(b -> b == 0, (byte) 99);
     * matrix.get(0, 2);                       // returns (byte) 99 (was 0)
     *
     * ByteMatrix.empty().replaceIf(b -> true, (byte) 1);                             // no-op on empty matrix
     * matrix.replaceIf((Throwables.BytePredicate<RuntimeException>) null, (byte) 0); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception that the predicate may throw
     * @param predicate the condition to test each element; elements for which this returns
     *                  {@code true} will be replaced
     * @param newValue the value to use for replacing matching elements
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a matrix element
     */
    public <E extends Exception> void replaceIf(final Throwables.BytePredicate<E> predicate, final byte newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final byte[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        if (predicate.test(row[j])) {
                            row[j] = newValue;
                        }
                    }
                }
            });
        } else {
            for (final byte[] row : a) {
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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.replaceIf((i, j) -> i == j, (byte) 0);
     * matrix.get(0, 0);                       // returns (byte) 0 (diagonal)
     * matrix.get(0, 1);                       // returns (byte) 2 (unchanged)
     *
     * matrix.replaceIf((i, j) -> i == 0 || j == 0, (byte) -1);
     * matrix.get(0, 1);                       // returns (byte) -1 (first row)
     * matrix.get(2, 0);                       // returns (byte) -1 (first column)
     *
     * ByteMatrix.empty().replaceIf((i, j) -> true, (byte) 1);                          // no-op on empty matrix
     * matrix.replaceIf((Throwables.IntBiPredicate<RuntimeException>) null, (byte) 0);  // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception that the predicate may throw
     * @param predicate the condition that tests row index and column index (0-based); elements
     *                  at positions for which this returns {@code true} will be replaced
     * @param newValue the value to use for replacing matching elements
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing matrix coordinates
     */
    public <E extends Exception> void replaceIf(final Throwables.IntBiPredicate<E> predicate, final byte newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachCallbackBlock(rowCount, columnCount, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final byte[] row = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        if (predicate.test(i, j)) {
                            row[j] = newValue;
                        }
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final byte[] row = a[i];

                for (int j = 0; j < columnCount; j++) {
                    if (predicate.test(i, j)) {
                        row[j] = newValue;
                    }
                }
            }
        }
    }

    /**
     * Creates a new ByteMatrix by applying a transformation function to each element.
     * The original matrix is not modified; a new matrix with transformed values is returned.
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the
     * encounter order is unspecified. If {@code mapper} throws, sequential traversal stops at the
     * failing call, whereas during parallel execution other callbacks may already be running when a
     * failure occurs. This is the non-mutating counterpart to {@link #updateAll(Throwables.ByteUnaryOperator)}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * ByteMatrix doubled = matrix.map(b -> (byte) (b * 2));
     * doubled.get(1, 1);                      // returns (byte) 8
     * matrix.get(1, 1);                       // returns (byte) 4 (original unchanged)
     *
     * // Byte overflow wraps modulo 256
     * ByteMatrix big = ByteMatrix.wrap(new byte[][] {{100}});
     * big.map(b -> (byte) (b + 50)).get(0, 0);   // returns (byte) -106 (150 wraps)
     *
     * ByteMatrix.empty().map(b -> b).isEmpty();                          // returns true
     * matrix.map((Throwables.ByteUnaryOperator<RuntimeException>) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception that the function may throw
     * @param mapper the function to apply to each element; receives the current element value
     *             and returns the transformed value
     * @return a new {@code ByteMatrix} with transformed values, or the shared {@link #empty()}
     *         instance if this matrix is {@code 0 x 0}
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while mapping a matrix element
     * @see #updateAll(Throwables.ByteUnaryOperator)
     */
    public <E extends Exception> ByteMatrix map(final Throwables.ByteUnaryOperator<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final byte[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final byte[][] result = new byte[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final byte[] row = rows[i];
                    final byte first = mapper.applyAsByte(row[fromCol]);
                    final byte[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, byte[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsByte(row[j]);
                    }
                }
            });
            return wrapResult(result, cols);
        }

        final byte[] firstSrcRow = rows[0];
        final byte firstCell = mapper.applyAsByte(firstSrcRow[0]);
        final byte[][] result = new byte[rowCount][];
        final byte[] firstResultRow = new byte[cols];
        firstResultRow[0] = firstCell;
        for (int j = 1; j < cols; j++) {
            firstResultRow[j] = mapper.applyAsByte(firstSrcRow[j]);
        }
        result[0] = firstResultRow;

        for (int i = 1; i < rowCount; i++) {
            final byte[] row = rows[i];
            final byte first = mapper.applyAsByte(row[0]);
            final byte[] resultRow = new byte[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = mapper.applyAsByte(row[j]);
            }

            result[i] = resultRow;
        }

        return wrapResult(result, cols);
    }

    /**
     * Creates a new Matrix by applying a function that converts byte values to objects of type R.
     *
     * <p>This operation may be executed in parallel for better performance on large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the
     * encounter order is unspecified. If {@code mapper} throws, sequential traversal stops at the
     * failing call, whereas during parallel execution other callbacks may already be running when a
     * failure occurs.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * Matrix<String> stringMatrix = matrix.mapToObj(b -> String.valueOf(b), String.class);
     * stringMatrix.get(0, 1);                 // returns "2"
     * stringMatrix.get(1, 0);                 // returns "3"
     *
     * Matrix<String> labeled = matrix.mapToObj(b -> "v" + b, String.class);
     * labeled.get(0, 0);                      // returns "v1"
     *
     * ByteMatrix.empty().mapToObj(b -> "" + b, String.class).isEmpty();                         // returns true
     * matrix.mapToObj((Throwables.ByteFunction<String, RuntimeException>) null, String.class);  // throws IllegalArgumentException
     * }</pre>
     *
     * @param <R> the element type of the resulting matrix
     * @param <E> the type of exception that the function may throw
     * @param mapper the function to convert byte values to type {@code R}
     * @param targetElementType the {@code Class} object for type {@code R} (used to allocate the
     *        {@code R[][]} backing array); primitive scalar classes (such as {@code int.class}) are
     *        normalized to their wrapper classes; must not be {@code null} or {@code void.class}
     * @return a new {@link Matrix Matrix&lt;R&gt;} containing the mapped values
     * @throws IllegalArgumentException if {@code mapper} or {@code targetElementType} is {@code null},
     *         or if {@code targetElementType} is {@code void.class} or an array type with 254 or more dimensions
     * @throws E if {@code mapper} throws while mapping a matrix element
     * @throws ArrayStoreException if a mapped value cannot be stored in an array of {@code targetElementType}
     *         (or its wrapper type for a primitive class)
     */
    public <R, E extends Exception> Matrix<R> mapToObj(final Throwables.ByteFunction<? extends R, E> mapper, final Class<R> targetElementType)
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

        final byte[][] rows = a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final R[][] result = ResultRows.newTable(resultElementType, rowCount);
            Matrices.forEachCallbackBlock(rowCount, cols, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final byte[] row = rows[i];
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

        final byte[] firstSrcRow = rows[0];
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
            final byte[] row = rows[i];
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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * matrix.fill((byte) 5);
     * matrix.get(0, 0);                       // returns (byte) 5
     * matrix.get(1, 1);                       // returns (byte) 5
     *
     * matrix.fill((byte) 0);
     * matrix.get(0, 1);                       // returns (byte) 0
     *
     * matrix.fill(Byte.MIN_VALUE);
     * matrix.get(0, 0);                      // returns (byte) -128 (boundary value)
     * ByteMatrix.empty().fill((byte) 7);     // no-op on empty matrix
     * }</pre>
     *
     * @param value the value to fill the matrix with
     */
    public void fill(final byte value) {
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
     * The matrix is modified in-place.
     * Source rows may be this matrix's own backing rows (for example arrays returned by {@link #rowView(int)});
     * overlapping copies still read every source value as it was when this method was called.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{0, 0, 0}, {0, 0, 0}});
     * matrix.copyFrom(new byte[][] {{1, 2}, {3, 4}});
     * matrix.get(0, 0);                       // returns (byte) 1
     * matrix.get(0, 2);                       // returns (byte) 0 (source row is narrower, so this column is not overwritten)
     * // matrix is [[1, 2, 0], [3, 4, 0]]
     *
     * ByteMatrix big = ByteMatrix.wrap(new byte[][] {{0, 0}, {0, 0}});
     * big.copyFrom(new byte[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * big.get(1, 1);                          // returns (byte) 5 (only overlapping region copied)
     *
     * matrix.copyFrom((byte[][]) null);           // throws IllegalArgumentException (source is null)
     * }</pre>
     *
     * @param source the two-dimensional array to copy values from; must not be {@code null}
     * @throws IllegalArgumentException if {@code source} is {@code null}
     * @see #copyFrom(int, int, byte[][])
     */
    public void copyFrom(final byte[][] source) throws IllegalArgumentException {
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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{0, 0, 0}, {0, 0, 0}, {0, 0, 0}});
     * matrix.copyFrom(1, 1, new byte[][] {{1, 2}, {3, 4}});
     * matrix.get(1, 1);                       // returns (byte) 1
     * matrix.get(2, 2);                       // returns (byte) 4
     * matrix.get(0, 0);                       // returns (byte) 0 (outside the copied region)
     * // matrix is [[0, 0, 0], [0, 1, 2], [0, 3, 4]]
     *
     * matrix.copyFrom(0, 0, (byte[][]) null);                // throws IllegalArgumentException (source is null)
     * matrix.copyFrom(-1, 0, new byte[][] {{1}});            // throws IndexOutOfBoundsException (destRowIndex < 0)
     * matrix.copyFrom(0, 5, new byte[][] {{1}});             // throws IndexOutOfBoundsException (destColumnIndex > columnCount)
     * }</pre>
     *
     * @param destRowIndex the target row index in this matrix (0-based, must satisfy {@code 0 <= destRowIndex <= rowCount})
     * @param destColumnIndex the target column index in this matrix (0-based, must satisfy {@code 0 <= destColumnIndex <= columnCount})
     * @param source the source array to copy values from; must not be {@code null}
     * @throws IndexOutOfBoundsException if {@code destRowIndex < 0} or {@code destRowIndex > rowCount},
     *         or if {@code destColumnIndex < 0} or {@code destColumnIndex > columnCount}
     * @throws IllegalArgumentException if {@code source} is {@code null}
     */
    public void copyFrom(final int destRowIndex, final int destColumnIndex, final byte[][] source) throws IndexOutOfBoundsException, IllegalArgumentException {
        copyRowsFrom(destRowIndex, destColumnIndex, source);
    }

    @Override
    void copyRowsForward(final byte[][] source, final int destRowIndex, final int destColumnIndex, final int rows, final int columns) {
        for (int i = 0; i < rows; i++) {
            final byte[] row = source[i];
            if (row == null || row.length == 0) {
                continue;
            }

            final byte[] destination = a[destRowIndex + i];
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
     * ByteMatrix original = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * ByteMatrix copy = original.copy();
     * copy.get(0, 0);                         // returns (byte) 1
     * copy.equals(original);                  // returns true
     *
     * copy.set(0, 0, (byte) 99);
     * original.get(0, 0);                     // returns (byte) 1 (original unchanged)
     * copy.get(0, 0);                         // returns (byte) 99 (copy modified)
     *
     * ByteMatrix.empty().copy().isEmpty();    // returns true
     * }</pre>
     *
     * @return a copy of this matrix with full independence guarantee, or the shared {@link #empty()} instance
     *         if this matrix is {@code 0 x 0} (it has no cells to share)
     */
    @Override
    public ByteMatrix copy() {
        return copyRows(0, rowCount);
    }

    /**
     * Creates a copy of a row range from this matrix.
     * The returned matrix contains only the specified rows and is completely independent from the original matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}, {5, 6}});
     * ByteMatrix subset = matrix.copyRows(1, 3);
     * subset.rowCount();                      // returns 2
     * subset.get(0, 0);                       // returns (byte) 3 -> {{3, 4}, {5, 6}}
     *
     * matrix.copyRows(1, 1).rowCount();          // returns 0 (empty range)
     *
     * matrix.copyRows(-1, 2);                     // throws IndexOutOfBoundsException (fromRowIndex < 0)
     * matrix.copyRows(0, 5);                      // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @return a new {@code ByteMatrix} containing the specified rows with dimensions
     *         {@code (toRowIndex - fromRowIndex) x columnCount}; an empty range preserves
     *         {@code columnCount} as a {@code 0 x columnCount} matrix, or returns the shared
     *         {@link #empty()} instance when the resulting shape is {@code 0 x 0}
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     */
    @Override
    public ByteMatrix copyRows(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        final int newRowCount = toRowIndex - fromRowIndex;

        if (newRowCount == 0 && columnCount == 0) {
            return EMPTY_BYTE_MATRIX;
        }

        final byte[][] c = new byte[newRowCount][];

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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * ByteMatrix submatrix = matrix.copyRegion(0, 2, 1, 3);
     * submatrix.get(0, 0);                    // returns (byte) 2
     * submatrix.get(1, 1);                    // returns (byte) 6 -> {{2, 3}, {5, 6}}
     *
     * matrix.copyRegion(0, 1, 0, 1).get(0, 0);     // returns (byte) 1 (single-cell submatrix)
     *
     * matrix.copyRegion(0, 2, 1, 5);               // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * matrix.copyRegion(-1, 2, 0, 2);              // throws IndexOutOfBoundsException (fromRowIndex < 0)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a new {@code ByteMatrix} containing the specified submatrix with dimensions
     *         {@code (toRowIndex - fromRowIndex) x (toColumnIndex - fromColumnIndex)}; an empty
     *         row or column range preserves the non-zero dimension, or returns the shared
     *         {@link #empty()} instance when the resulting shape is {@code 0 x 0}
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         {@code fromRowIndex > toRowIndex}, {@code fromColumnIndex < 0},
     *         {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     */
    @Override
    public ByteMatrix copyRegion(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex)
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

        final byte[][] c = new byte[newRowCount][];

        for (int i = fromRowIndex; i < toRowIndex; i++) {
            c[i - fromRowIndex] = java.util.Arrays.copyOfRange(a[i], fromColumnIndex, toColumnIndex);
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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     *
     * // Grow: both dimensions larger — new cells filled with 0
     * ByteMatrix grown = matrix.resize(4, 4);
     * grown.get(3, 3);                        // returns (byte) 0 (new cell)
     * grown.get(0, 0);                        // returns (byte) 1 (preserved)
     *
     * // Truncate: both dimensions smaller — bottom rows and right columns discarded
     * ByteMatrix truncated = matrix.resize(2, 2);
     * truncated.columnCount();                // returns 2
     * truncated.get(1, 1);                    // returns (byte) 5
     *
     * // Mixed: grow rows, truncate columns
     * ByteMatrix mixed = matrix.resize(4, 2);
     * mixed.get(3, 0);                        // returns (byte) 0 (new row)
     * matrix.resize(-1, 2);                   // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the row count of the returned matrix; must be {@code >= 0}
     * @param newColumnCount the column count of the returned matrix; must be {@code >= 0}
     * @return a new {@code ByteMatrix} with the specified dimensions, or the shared {@link #empty()}
     *         instance when both {@code newRowCount} and {@code newColumnCount} are zero
     * @throws IllegalArgumentException if {@code newRowCount} or {@code newColumnCount} is negative
     * @see #resize(int, int, byte)
     * @see #pad(int, int, int, int)
     */
    @Override
    public ByteMatrix resize(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        return resize(newRowCount, newColumnCount, BYTE_0);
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
     * <p><b>Comparison with {@link #pad(int, int, int, int, byte)}:</b>
     * {@code resize} takes <em>absolute</em> target dimensions and may truncate existing content.
     * {@code pad} takes <em>relative</em> padding amounts per edge and <em>never truncates</em>.
     * Use {@code pad} when the entire original content must be preserved.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     *
     * // Grow: fill new cells with 9
     * ByteMatrix grown = matrix.resize(4, 4, (byte) 9);
     * grown.get(3, 3);                        // returns (byte) 9 (new cell uses defaultValue)
     * grown.get(0, 0);                        // returns (byte) 1 (preserved)
     *
     * // Truncate: defaultValue is ignored when shrinking
     * ByteMatrix truncated = matrix.resize(2, 2, (byte) 9);
     * truncated.get(1, 1);                    // returns (byte) 5 (no new cells, default unused)
     *
     * matrix.resize(0, 0, (byte) 9).isEmpty(); // returns true
     * matrix.resize(2, -1, (byte) 9);          // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the row count of the returned matrix; must be {@code >= 0}
     * @param newColumnCount the column count of the returned matrix; must be {@code >= 0}
     * @param defaultValue the value used to fill cells that are added when a dimension grows;
     *        ignored when neither dimension grows
     * @return a new {@code ByteMatrix} with the specified dimensions, or the shared {@link #empty()}
     *         instance when both {@code newRowCount} and {@code newColumnCount} are zero
     * @throws IllegalArgumentException if {@code newRowCount} or {@code newColumnCount} is negative
     * @see #resize(int, int)
     * @see #pad(int, int, int, int, byte)
     */
    public ByteMatrix resize(final int newRowCount, final int newColumnCount, final byte defaultValue) throws IllegalArgumentException {
        checkNewShape(newRowCount, newColumnCount);

        if (newRowCount <= rowCount && newColumnCount <= columnCount) {
            return copyRegion(0, newRowCount, 0, newColumnCount);
        }

        return copyWithPadding(newRowCount, newColumnCount, 0, 0, defaultValue);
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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     *
     * // Uniform 1-cell border of 0
     * ByteMatrix bordered = matrix.pad(1, 1, 1, 1);
     * bordered.rowCount();                    // returns 4
     * bordered.get(0, 0);                     // returns (byte) 0 (border cell)
     * bordered.get(1, 1);                     // returns (byte) 1 (original top-left)
     *
     * // Asymmetric: 2 columns on the left only, no row padding
     * ByteMatrix shifted = matrix.pad(0, 0, 2, 0);
     * shifted.get(0, 2);                      // returns (byte) 1 (original shifted right)
     *
     * matrix.pad(0, 0, 0, 0).equals(matrix); // returns true (no padding -> copy)
     * matrix.pad(-1, 0, 0, 0);               // throws IllegalArgumentException (negative padding)
     * }</pre>
     *
     * @param padTop number of padding rows to add above the original matrix; must be {@code >= 0}
     * @param padBottom number of padding rows to add below the original matrix; must be {@code >= 0}
     * @param padLeft number of padding columns to add to the left of the original matrix; must be {@code >= 0}
     * @param padRight number of padding columns to add to the right of the original matrix; must be {@code >= 0}
     * @return a new ByteMatrix with dimensions {@code (padTop + rowCount + padBottom) × (padLeft + columnCount + padRight)}
     * @throws IllegalArgumentException if any padding parameter is negative or a resulting dimension overflows {@code int}
     * @see #pad(int, int, int, int, byte)
     * @see #resize(int, int)
     */
    @Override
    public ByteMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight) throws IllegalArgumentException {
        return pad(padTop, padBottom, padLeft, padRight, BYTE_0);
    }

    /**
     * Returns a new matrix formed by surrounding this matrix with padding on all four edges.
     * New cells are filled with {@code defaultValue}.
     *
     * <p>Unlike {@link #resize(int, int, byte)}, this method <b>never truncates</b>: the entire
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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     *
     * // Uniform 1-cell border filled with 9
     * ByteMatrix bordered = matrix.pad(1, 1, 1, 1, (byte) 9);
     * bordered.get(0, 0);                     // returns (byte) 9 (border cell)
     * bordered.get(1, 1);                     // returns (byte) 1 (original top-left)
     * bordered.get(2, 2);                     // returns (byte) 4 (original bottom-right)
     *
     * // Asymmetric: 2 columns on the left only, no row padding
     * ByteMatrix shifted = matrix.pad(0, 0, 2, 0, (byte) 7);
     * shifted.get(0, 0);                      // returns (byte) 7 (left padding)
     * shifted.get(0, 2);                      // returns (byte) 1 (original shifted right)
     *
     * matrix.pad(-1, 0, 0, 0, (byte) 9);  // throws IllegalArgumentException (negative padding)
     * }</pre>
     *
     * @param padTop number of padding rows to add above the original matrix; must be {@code >= 0}
     * @param padBottom number of padding rows to add below the original matrix; must be {@code >= 0}
     * @param padLeft number of padding columns to add to the left of the original matrix; must be {@code >= 0}
     * @param padRight number of padding columns to add to the right of the original matrix; must be {@code >= 0}
     * @param defaultValue the value to fill all new padding cells with
     * @return a new ByteMatrix with dimensions {@code (padTop + rowCount + padBottom) × (padLeft + columnCount + padRight)}
     * @throws IllegalArgumentException if any padding parameter is negative or a resulting dimension overflows {@code int}
     * @see #pad(int, int, int, int)
     * @see #resize(int, int, byte)
     */
    public ByteMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight, final byte defaultValue)
            throws IllegalArgumentException {
        checkPadding(padTop, padBottom, padLeft, padRight);

        if (padTop == 0 && padBottom == 0 && padLeft == 0 && padRight == 0) {
            return copy();
        }

        return copyWithPadding(padTop + rowCount + padBottom, padLeft + columnCount + padRight, padTop, padLeft, defaultValue);
    }

    /** Copies the retained rectangle and fills only the cells outside it. Both resize and pad validate the dimensions first. */
    private ByteMatrix copyWithPadding(final int newRowCount, final int newColumnCount, final int padTop, final int padLeft, final byte defaultValue) {
        if (newRowCount == 0 || newColumnCount == 0) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        final boolean fill = defaultValue != BYTE_0;
        final byte[][] result = new byte[newRowCount][];
        final int retainedRows = columnCount == 0 ? 0 : Math.min(rowCount, newRowCount - padTop);
        final int retainedColumns = Math.min(columnCount, newColumnCount - padLeft);
        final int rightStart = padLeft + retainedColumns;
        final boolean fillLeft = fill && padLeft > 0;
        final boolean fillRight = fill && rightStart < newColumnCount;

        for (int i = 0; i < retainedRows; i++) {
            final byte[] row = new byte[newColumnCount];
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
            final byte[] row = new byte[newColumnCount];
            if (fill) {
                java.util.Arrays.fill(row, defaultValue);
            }
            result[i < padTop ? i : i + retainedRows] = row;
        }

        return wrapResult(result, newColumnCount);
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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.flipHorizontallyInPlace();
     * matrix.rowView(0);                      // returns [3, 2, 1]
     * matrix.get(1, 0);                       // returns (byte) 6
     *
     * ByteMatrix single = ByteMatrix.wrap(new byte[][] {{1}});
     * single.flipHorizontallyInPlace();
     * single.get(0, 0);                             // returns (byte) 1 (single column unchanged)
     * ByteMatrix.empty().flipHorizontallyInPlace(); // no-op on empty matrix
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

        for (final byte[] row : a) {
            N.reverse(row);
        }
    }

    /**
     * Returns a new matrix that is a horizontal flip of this matrix (columns in reversed order).
     * Each row is reversed left-to-right (the leftmost element becomes rightmost).
     * The original matrix is not modified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * ByteMatrix flipped = matrix.flipHorizontally();
     * flipped.rowView(0);                     // returns [3, 2, 1]
     * matrix.get(0, 0);                       // returns (byte) 1 (original unchanged)
     *
     * ByteMatrix single = ByteMatrix.wrap(new byte[][] {{5}});
     * single.flipHorizontally().get(0, 0);             // returns (byte) 5 (single column unchanged)
     * ByteMatrix.empty().flipHorizontally().isEmpty(); // returns true
     * }</pre>
     *
     * @return a new ByteMatrix with each row reversed
     * @see #flipHorizontallyInPlace()
     * @see #flipVertically()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public ByteMatrix flipHorizontally() {
        return reverseColumns(false);
    }

    /**
     * Returns a new matrix that is a vertical flip of this matrix (rows in reversed order).
     * The topmost row becomes bottommost.
     * The original matrix is not modified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * ByteMatrix flipped = matrix.flipVertically();
     * flipped.rowView(0);                     // returns [4, 5, 6]
     * matrix.rowView(0);                      // returns [1, 2, 3] (original unchanged)
     *
     * ByteMatrix single = ByteMatrix.wrap(new byte[][] {{1, 2}});
     * single.flipVertically().rowView(0);            // returns [1, 2] (single row unchanged)
     * ByteMatrix.empty().flipVertically().isEmpty(); // returns true
     * }</pre>
     *
     * @return a new ByteMatrix with rows reversed
     * @see #flipVerticallyInPlace()
     * @see #flipHorizontally()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public ByteMatrix flipVertically() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_BYTE_MATRIX;
        }

        final byte[][] c = new byte[rowCount][];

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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * ByteMatrix rotated = matrix.rotate90();
     * rotated.rowView(0);                     // returns [7, 4, 1]
     * rotated.get(2, 2);                      // returns (byte) 3
     *
     * ByteMatrix wide = ByteMatrix.wrap(new byte[][] {{1, 2, 3}});  // 1x3
     * ByteMatrix tall = wide.rotate90();
     * tall.rowCount();                         // returns 3 (dimensions swapped to 3x1)
     * tall.get(0, 0);                          // returns (byte) 1
     * ByteMatrix.empty().rotate90().isEmpty(); // returns true
     * }</pre>
     *
     * @return a new matrix rotated 90 degrees clockwise (dimensions {@code columnCount × rowCount});
     *         an {@code N x 0} matrix becomes {@code 0 x N} and a {@code 0 x N} matrix becomes
     *         {@code N x 0} (or the shared {@link #empty()} instance for {@code 0 x 0})
     * @see #rotate180()
     * @see #rotate270()
     * @see #transpose()
     */
    @Override
    public ByteMatrix rotate90() {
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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * ByteMatrix rotated = matrix.rotate180();
     * rotated.rowView(0);                     // returns [9, 8, 7]
     * rotated.get(2, 2);                      // returns (byte) 1
     *
     * ByteMatrix rect = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * rect.rotate180().rowView(0);              // returns [4, 3] (same dimensions)
     * ByteMatrix.empty().rotate180().isEmpty(); // returns true
     * }</pre>
     *
     * @return a new matrix that is this matrix rotated 180 degrees
     * @see #rotate90()
     * @see #rotate270()
     */
    @Override
    public ByteMatrix rotate180() {
        return reverseColumns(true);
    }

    /** A half turn reverses both axes, so only the source row differs from a horizontal flip. */
    private ByteMatrix reverseColumns(final boolean reverseRowOrder) {
        if (columnCount < 2) {
            return reverseRowOrder ? flipVertically() : copy();
        }

        final byte[][] result = new byte[rowCount][];
        final int lastColumn = columnCount - 1;

        for (int i = 0; i < rowCount; i++) {
            final byte[] srcRow = a[reverseRowOrder ? rowCount - i - 1 : i];
            final byte[] dstRow = new byte[columnCount];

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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * ByteMatrix rotated = matrix.rotate270();
     * rotated.rowView(0);                     // returns [3, 6, 9]
     * rotated.get(2, 2);                      // returns (byte) 7
     *
     * ByteMatrix wide = ByteMatrix.wrap(new byte[][] {{1, 2, 3}});  // 1x3
     * ByteMatrix tall = wide.rotate270();
     * tall.rowCount();                          // returns 3 (dimensions swapped to 3x1)
     * tall.get(0, 0);                           // returns (byte) 3
     * ByteMatrix.empty().rotate270().isEmpty(); // returns true
     * }</pre>
     *
     * @return a new matrix rotated 270 degrees clockwise (dimensions {@code columnCount × rowCount});
     *         an {@code N x 0} matrix becomes {@code 0 x N} and a {@code 0 x N} matrix becomes
     *         {@code N x 0} (or the shared {@link #empty()} instance for {@code 0 x 0})
     * @see #rotate90()
     * @see #rotate180()
     * @see #transpose()
     */
    @Override
    public ByteMatrix rotate270() {
        return transposeCopy(TransposeOrder.COUNTERCLOCKWISE);
    }

    /**
     * Returns a new matrix that is the transpose of this matrix.
     * The element at position {@code (i, j)} in this matrix appears at position {@code (j, i)}
     * in the result. The resulting matrix has dimensions swapped: {@code columnCount x rowCount}.
     * The original matrix is not modified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * ByteMatrix transposed = matrix.transpose();
     * transposed.rowCount();                  // returns 3 (2x3 becomes 3x2)
     * transposed.get(0, 1);                   // returns (byte) 4 (was at (1,0))
     * transposed.rowView(2);                  // returns [3, 6]
     *
     * matrix.transpose().transpose().equals(matrix); // returns true (involution)
     * ByteMatrix.empty().transpose().isEmpty();      // returns true
     * }</pre>
     *
     * @return a new matrix with dimensions {@code columnCount x rowCount}; an {@code N x 0} matrix
     *         becomes {@code 0 x N} and a {@code 0 x N} matrix becomes {@code N x 0} (or the shared
     *         {@link #empty()} instance for {@code 0 x 0})
     */
    @Override
    public ByteMatrix transpose() {
        return transposeCopy(TransposeOrder.PLAIN);
    }

    /**
     * Copies columns into rows. A clockwise turn reverses the source rows, and a
     * counterclockwise turn reverses the destination rows.
     */
    private ByteMatrix transposeCopy(final TransposeOrder order) {
        if (isEmpty()) {
            return newBlankResult(columnCount, rowCount);
        }

        final byte[][] result = newRows(columnCount, rowCount);

        final boolean reverseRows = order == TransposeOrder.CLOCKWISE;
        final boolean reverseColumns = order == TransposeOrder.COUNTERCLOCKWISE;
        final boolean tiled = shouldTileTranspose(rowCount, columnCount);
        if (!tiled && rowCount <= columnCount) {
            // Read each source row once and keep the long axis inside the loop for wide vectors.
            for (int j = 0; j < rowCount; j++) {
                final byte[] srcRow = a[reverseRows ? rowCount - 1 - j : j];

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
    private static void transposeTile(final byte[][] src, final byte[][] dst, final int row, final int rowEnd, final int col, final int colEnd,
            final boolean reverseRows, final boolean reverseColumns) {
        if (reverseRows) {
            final int lastRow = src.length - 1;

            for (int i = col; i < colEnd; i++) {
                final byte[] dstRow = dst[i];

                for (int j = row; j < rowEnd; j++) {
                    dstRow[j] = src[lastRow - j][i];
                }
            }
        } else {
            final int lastColumn = dst.length - 1;

            for (int i = col; i < colEnd; i++) {
                final byte[] dstRow = dst[reverseColumns ? lastColumn - i : i];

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
     * Any extra trailing cells in the new shape are filled with {@code (byte) 0}.
     * The original matrix is not modified.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * ByteMatrix reshaped = matrix.reshapeAndPad(3, 2);
     * reshaped.rowView(0);                    // returns [1, 2] -> [[1, 2], [3, 4], [5, 6]]
     * reshaped.get(2, 1);                     // returns (byte) 6
     *
     * ByteMatrix extended = matrix.reshapeAndPad(2, 4);
     * extended.get(1, 2);                     // returns (byte) 0 (extra trailing cell) -> [[1,2,3,4],[5,6,0,0]]
     *
     * matrix.reshapeAndPad(0, 0);                   // throws IllegalArgumentException (too small for 6 elements)
     * matrix.reshapeAndPad(-1, 6);                  // throws IllegalArgumentException (negative dimension)
     * }</pre>
     *
     * @param newRowCount the number of rows in the reshaped matrix; must be {@code >= 0}
     * @param newColumnCount the number of columns in the reshaped matrix; must be {@code >= 0}
     * @return a new {@code ByteMatrix} with the specified dimensions, or the shared {@link #empty()}
     *         instance when both {@code newRowCount} and {@code newColumnCount} are zero
     * @throws IllegalArgumentException if {@code newRowCount} or {@code newColumnCount} is negative, or if the new shape is too small
     *         to hold every existing element
     */
    @Override
    public ByteMatrix reshapeAndPad(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        checkReshapeAndPadShape(newRowCount, newColumnCount);

        if (newRowCount == rowCount && newColumnCount == columnCount) {
            return copy();
        }

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        if (newColumnCount == columnCount) {
            final byte[][] c = new byte[newRowCount][];

            for (int i = 0; i < rowCount; i++) {
                c[i] = a[i].clone();
            }

            for (int i = rowCount; i < newRowCount; i++) {
                c[i] = new byte[columnCount];
            }

            return wrapResult(c, columnCount);
        }

        if (newColumnCount == 1) {
            // Build each single-cell row directly. The shape check guarantees that
            // every source cell fits and that the destination index fits in an int.
            final byte[][] c = new byte[newRowCount][];
            int dest = 0;

            for (final byte[] row : a) {
                for (final byte value : row) {
                    c[dest++] = new byte[] { value };
                }
            }

            while (dest < newRowCount) {
                c[dest++] = new byte[1];
            }

            return wrapResult(c, 1);
        }

        final byte[][] c = newRows(newRowCount, newColumnCount);
        final int rowLen = (int) Math.ceilDiv(elementCount, newColumnCount);

        if (columnCount == 1) {
            // A scalar load avoids one arraycopy per source cell.
            int src = 0;

            for (int i = 0; i < rowLen; i++) {
                final byte[] dstRow = c[i];
                final int limit = Math.min(newColumnCount, rowCount - src);

                for (int j = 0; j < limit; j++) {
                    dstRow[j] = a[src++][0];
                }
            }
        } else if (rowCount == 1) {
            final byte[] firstRow = a[0];

            for (int i = 0; i < rowLen; i++) {
                System.arraycopy(firstRow, i * newColumnCount, c[i], 0, (int) N.min(newColumnCount, elementCount - (long) i * newColumnCount));
            }
        } else {
            // Both sides advance in row-major order, so the relayout is a sequence of
            // contiguous-run copies tracked by a (srcRow, srcColumn) cursor.
            int srcRow = 0;
            int srcColumn = 0;
            byte[] src = a[0];

            for (int i = 0; i < rowLen; i++) {
                final byte[] destRow = c[i];
                final int rowLength = (int) N.min(newColumnCount, elementCount - (long) i * newColumnCount);
                int copied = 0;

                while (copied < rowLength) {
                    final int chunk = N.min(columnCount - srcColumn, rowLength - copied);
                    System.arraycopy(src, srcColumn, destRow, copied, chunk);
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
     * Repeats elements in both row and column directions.
     * Each element is repeated to form a block of size rowRepeats x columnRepeats.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}});
     * ByteMatrix repeated = matrix.repeatElements(2, 3);
     * repeated.rowCount();                    // returns 2
     * repeated.rowView(0);                    // returns [1, 1, 1, 2, 2, 2]
     *
     * matrix.repeatElements(1, 2).rowView(0); // returns [1, 1, 2, 2]
     *
     * matrix.repeatElements(0, 3);           // throws IllegalArgumentException (not positive)
     * matrix.repeatElements(2, -1);          // throws IllegalArgumentException (not positive)
     * }</pre>
     *
     * @param rowRepeats number of times to repeat each element in row direction; must be {@code > 0}
     * @param columnRepeats number of times to repeat each element in column direction; must be {@code > 0}
     * @return a matrix of shape {@code (rowCount * rowRepeats) × (columnCount * columnRepeats)}.
     *         Each dimension scales independently, including when one is zero. A {@code 0 x 0} result uses {@link #empty()}.
     * @throws IllegalArgumentException if {@code rowRepeats} or {@code columnRepeats} is not positive,
     *         or if the resulting dimensions would overflow {@code Integer.MAX_VALUE}
     * @see #repeatMatrix(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repelem.html">MATLAB repelem function</a>
     */
    @Override
    public ByteMatrix repeatElements(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
        checkRepeatShape(rowRepeats, columnRepeats);

        if (rowRepeats == 1 && columnRepeats == 1) {
            return copy();
        }

        final int newRowCount = rowCount * rowRepeats;
        final int newColumnCount = columnCount * columnRepeats;

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        final byte[][] c = new byte[newRowCount][];

        for (int i = 0; i < rowCount; i++) {
            final byte[] aa = a[i];
            final int baseRow = i * rowRepeats;
            final byte[] fr;

            if (columnRepeats == 1) {
                fr = aa.clone();
            } else {
                fr = new byte[newColumnCount];

                if (columnRepeats <= 8) {
                    // Small repeat counts avoid Arrays.fill call/range-check overhead per element.
                    for (int j = 0, offset = 0; j < columnCount; j++) {
                        final byte val = aa[j];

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
     * Repeats the entire matrix in a repeated pattern.
     * The matrix is repeated as a whole rowRepeats times vertically and columnRepeats times horizontally.
     *
     * <p>Zero-row or zero-column matrices retain the multiplied dimensions, even though they contain no cells.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * ByteMatrix repeated = matrix.repeatMatrix(2, 3);
     * repeated.rowCount();                    // returns 4
     * repeated.rowView(0);                    // returns [1, 2, 1, 2, 1, 2]
     *
     * matrix.repeatMatrix(1, 2).rowView(0);  // returns [1, 2, 1, 2]
     *
     * matrix.repeatMatrix(0, 3);             // throws IllegalArgumentException (not positive)
     * matrix.repeatMatrix(2, -1);            // throws IllegalArgumentException (not positive)
     * }</pre>
     *
     * @param rowRepeats number of times to repeat the matrix vertically; must be {@code > 0}
     * @param columnRepeats number of times to repeat the matrix horizontally; must be {@code > 0}
     * @return a matrix of shape {@code (rowCount * rowRepeats) × (columnCount * columnRepeats)}.
     *         Each dimension scales independently, including when one is zero. A {@code 0 x 0} result uses {@link #empty()}.
     * @throws IllegalArgumentException if {@code rowRepeats} or {@code columnRepeats} is not positive,
     *         or if the resulting dimensions would overflow {@code Integer.MAX_VALUE}
     * @see #repeatElements(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repmat.html">MATLAB repmat function</a>
     */
    @Override
    public ByteMatrix repeatMatrix(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
        checkRepeatShape(rowRepeats, columnRepeats);

        if (rowRepeats == 1 && columnRepeats == 1) {
            return copy();
        }

        final int newRowCount = rowCount * rowRepeats;
        final int newColumnCount = columnCount * columnRepeats;

        if (isEmpty()) {
            return newBlankResult(newRowCount, newColumnCount);
        }

        final byte[][] c = new byte[newRowCount][];

        // Outer-j keeps each tiled row hot in cache while cloning its vertical repeats and avoids zero-filling rows before overwriting.
        for (int j = 0; j < rowCount; j++) {
            final byte[] tiledRow;

            if (columnRepeats == 1) {
                tiledRow = a[j].clone();
            } else {
                tiledRow = new byte[newColumnCount];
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
     * Returns a new {@link ByteList} containing all elements of this matrix in row-major order.
     * The returned list owns its data; modifications to it do not affect this matrix.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * ByteList list = matrix.flatten();
     * list.size();                            // returns 4
     * list.get(0);                            // returns (byte) 1
     * list.get(3);                            // returns (byte) 4 (row-major order)
     *
     * ByteMatrix.empty().flatten().size();                // returns 0
     * ByteMatrix.wrap(new byte[][] {{7}}).flatten().get(0); // returns (byte) 7 (single element)
     * }</pre>
     *
     * @return a new {@link ByteList} of all elements in row-major order
     * @throws IllegalStateException if {@code (long) rowCount * columnCount > Integer.MAX_VALUE}
     * @see #rowMajorStream()
     */
    @Override
    public ByteList flatten() throws IllegalStateException {
        return isEmpty() ? new ByteList(0) : ByteList.of(copyRowMajor(a, 0, 0, flatArrayLength()));
    }

    /** Copies a non-empty row-major range ending at a row boundary. Only the first row can be partial. */
    private static byte[] copyRowMajor(final byte[][] rows, int row, final int column, final int length) {
        final int width = rows[row].length;
        if (column == 0 && length == width) {
            return rows[row].clone();
        }

        final byte[] result = new byte[length];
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
     * with an empty array. Write-back proceeds in row-major order.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{5, 3}, {4, 1}});
     * matrix.mutateViaFlatArray(arr -> java.util.Arrays.sort(arr));
     * matrix.rowView(0);                      // returns [1, 3]
     * matrix.rowView(1);                      // returns [4, 5] (sorted globally, placed back row-major)
     *
     * int[] captured = new int[1];
     * matrix.mutateViaFlatArray(arr -> captured[0] = arr.length);
     * int flattenedLength = captured[0];      // 4 (temporary array length)
     *
     * ByteMatrix.empty().mutateViaFlatArray(arr -> { });  // zero rows: action is not invoked
     * }</pre>
     *
     * @param <E> the type of exception that the operation may throw
     * @param action the operation to apply to the temporary flattened array
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws IllegalStateException if the element count exceeds {@link Integer#MAX_VALUE}
     * @throws E if {@code action} throws while modifying the temporary flattened array
     * @see Arrays#mutateViaFlatArray(byte[][], Throwables.Consumer)
     */
    @Override
    public <E extends Exception> void mutateViaFlatArray(final Throwables.Consumer<? super byte[], E> action)
            throws IllegalArgumentException, IllegalStateException, E {
        N.checkArgNotNull(action, cs.action);

        if (rowCount == 0) {
            return;
        }

        if (columnCount == 0) {
            action.accept(new byte[0]);
            return;
        }

        final byte[] flat = copyRowMajor(a, 0, 0, flatArrayLength());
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
     * ByteMatrix a = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});      // 2x3
     * ByteMatrix b = ByteMatrix.wrap(new byte[][] {{7, 8, 9}, {10, 11, 12}});   // 2x3
     * ByteMatrix c = a.stackVertically(b);
     * c.rowCount();                           // returns 4
     * c.rowView(2);                           // returns [7, 8, 9]
     * c.get(3, 2);                            // returns (byte) 12
     *
     * ByteMatrix mismatch = ByteMatrix.wrap(new byte[][] {{1, 2}});
     * a.stackVertically(mismatch);           // throws IllegalArgumentException (column count differs)
     * a.stackVertically((ByteMatrix) null);  // throws IllegalArgumentException (other is null)
     * }</pre>
     *
     * @param other the matrix to stack below this matrix (must have the same column count)
     * @return a new ByteMatrix with dimensions (this.rowCount + other.rowCount) x this.columnCount
     * @throws IllegalArgumentException if {@code other} is {@code null}, if {@code this.columnCount != other.columnCount},
     *         or if the merged row count would exceed {@code Integer.MAX_VALUE}
     * @see #stackHorizontally(ByteMatrix)
     */
    @Override
    public ByteMatrix stackVertically(final ByteMatrix other) throws IllegalArgumentException {
        final int newRowCount = checkVerticalStackShape(other);

        if (newRowCount == 0 && columnCount == 0) {
            return EMPTY_BYTE_MATRIX;
        }

        final byte[][] c = new byte[newRowCount][];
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
     * ByteMatrix a = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});      // 2x3
     * ByteMatrix b = ByteMatrix.wrap(new byte[][] {{7, 8, 9}, {10, 11, 12}});   // 2x3
     * ByteMatrix c = a.stackHorizontally(b);
     * c.columnCount();                        // returns 6
     * c.rowView(0);                           // returns [1, 2, 3, 7, 8, 9]
     * c.get(1, 5);                            // returns (byte) 12
     *
     * ByteMatrix mismatch = ByteMatrix.wrap(new byte[][] {{1, 2, 3}});
     * a.stackHorizontally(mismatch);          // throws IllegalArgumentException (row count differs)
     * a.stackHorizontally((ByteMatrix) null); // throws IllegalArgumentException (other is null)
     * }</pre>
     *
     * @param other the matrix to stack to the right of this matrix (must have the same row count)
     * @return a new ByteMatrix with dimensions this.rowCount x (this.columnCount + other.columnCount)
     * @throws IllegalArgumentException if {@code other} is {@code null}, if {@code this.rowCount != other.rowCount},
     *         or if the merged column count would exceed {@code Integer.MAX_VALUE}
     * @see #stackVertically(ByteMatrix)
     */
    @Override
    public ByteMatrix stackHorizontally(final ByteMatrix other) throws IllegalArgumentException {
        final int newColumnCount = checkHorizontalStackShape(other);

        if (columnCount == 0) {
            return other.copy();
        }

        if (other.columnCount == 0) {
            return copy();
        }

        final byte[][] c = new byte[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final byte[] row = new byte[newColumnCount];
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
     * <p><b>Overflow:</b> the sum {@code a[i][j] + other[i][j]} is computed as an {@code int} and
     * narrowed back to {@code byte} via an explicit cast, so values outside the byte range
     * {@code [-128, 127]} wrap modulo 256. For example,
     * {@code (byte) ((byte) 127 + (byte) 1) == (byte) -128}.
     * Use {@link #addWidened(ByteMatrix)} for an exact {@code int} result or
     * {@link #addExact(ByteMatrix)} to reject values outside the byte range.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix a = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * ByteMatrix b = ByteMatrix.wrap(new byte[][] {{5, 6}, {7, 8}});
     * ByteMatrix sum = a.add(b);
     * sum.get(0, 0);                          // returns (byte) 6
     * sum.get(1, 1);                          // returns (byte) 12 -> [[6, 8], [10, 12]]
     *
     * // Byte overflow wraps modulo 256
     * ByteMatrix big = ByteMatrix.wrap(new byte[][] {{127}});
     * big.add(ByteMatrix.wrap(new byte[][] {{1}})).get(0, 0); // returns (byte) -128 (127 + 1 wraps)
     *
     * ByteMatrix wrongShape = ByteMatrix.wrap(new byte[][] {{1, 2, 3}});
     * a.add(wrongShape);                     // throws IllegalArgumentException (different shapes)
     * a.add((ByteMatrix) null);              // throws IllegalArgumentException (other is null)
     * }</pre>
     *
     * @param other the matrix to add to this matrix; must not be {@code null} and must have the same shape
     * @return a new {@code ByteMatrix} containing the element-wise sum
     * @throws IllegalArgumentException if {@code other} is {@code null}, or if the matrices have different shapes
     * @see #subtract(ByteMatrix)
     * @see #zipWith(ByteMatrix, Throwables.ByteBinaryOperator)
     * @see #addWidened(ByteMatrix)
     * @see #addExact(ByteMatrix)
     */
    public ByteMatrix add(final ByteMatrix other) throws IllegalArgumentException {
        return addOrSubtract(other, false);
    }

    /**
     * Adds corresponding elements without narrowing the result to {@code byte}.
     * The matrices must have the same dimensions. The original matrices are not modified.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix a = ByteMatrix.wrap(new byte[][] {{100, -100}});
     * ByteMatrix b = ByteMatrix.wrap(new byte[][] {{100, -100}});
     * IntMatrix sum = a.addWidened(b);
     * sum.get(0, 0);                                 // returns 200 (no byte wraparound)
     * sum.get(0, 1);                                 // returns -200
     *
     * a.addWidened((ByteMatrix) null);               // throws IllegalArgumentException
     * a.addWidened(ByteMatrix.wrap(new byte[][] {{1}})); // throws IllegalArgumentException (different shapes)
     * }</pre>
     *
     * @param other the matrix to add; must be non-{@code null} and have the same shape
     * @return an {@link IntMatrix} containing the exact element-wise sums
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #add(ByteMatrix)
     * @see #addExact(ByteMatrix)
     */
    public IntMatrix addWidened(final ByteMatrix other) throws IllegalArgumentException {
        return addOrSubtractWidened(other, false);
    }

    /**
     * Adds corresponding elements and throws if any mathematical sum is outside the {@code byte} range.
     * The matrices must have the same dimensions. The original matrices are not modified.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix a = ByteMatrix.wrap(new byte[][] {{10, 20}});
     * ByteMatrix b = ByteMatrix.wrap(new byte[][] {{30, 40}});
     * ByteMatrix sum = a.addExact(b);
     * sum.get(0, 1);                                 // returns (byte) 60
     *
     * ByteMatrix max = ByteMatrix.wrap(new byte[][] {{127}});
     * max.addExact(ByteMatrix.wrap(new byte[][] {{1}})); // throws ArithmeticException (128 overflows byte)
     * }</pre>
     *
     * @param other the matrix to add; must be non-{@code null} and have the same shape
     * @return a {@code ByteMatrix} containing the exact element-wise sums
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @throws ArithmeticException if any sum is outside {@code [-128, 127]}
     * @see #add(ByteMatrix)
     * @see #addWidened(ByteMatrix)
     */
    public ByteMatrix addExact(final ByteMatrix other) throws IllegalArgumentException, ArithmeticException {
        return addOrSubtractExact(other, false);
    }

    /**
     * Performs element-wise subtraction ({@code this - other}).
     * The matrices must have the same dimensions. The original matrices are not modified.
     *
     * <p><b>Overflow:</b> the difference {@code a[i][j] - other[i][j]} is computed as an {@code int}
     * and narrowed back to {@code byte} via an explicit cast, so values outside the byte range
     * {@code [-128, 127]} wrap modulo 256. For example,
     * {@code (byte) ((byte) -128 - (byte) 1) == (byte) 127}. Use
     * {@link #subtractWidened(ByteMatrix)} or {@link #subtractExact(ByteMatrix)} to avoid silent wraparound.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix a = ByteMatrix.wrap(new byte[][] {{5, 6}, {7, 8}});
     * ByteMatrix b = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * ByteMatrix diff = a.subtract(b);
     * diff.get(0, 0);                         // returns (byte) 4
     * diff.get(1, 1);                         // returns (byte) 4 -> [[4, 4], [4, 4]]
     *
     * // Byte underflow wraps modulo 256
     * ByteMatrix min = ByteMatrix.wrap(new byte[][] {{-128}});
     * min.subtract(ByteMatrix.wrap(new byte[][] {{1}})).get(0, 0); // returns (byte) 127 (-128 - 1 wraps)
     *
     * ByteMatrix wrongShape = ByteMatrix.wrap(new byte[][] {{1, 2, 3}});
     * a.subtract(wrongShape);                // throws IllegalArgumentException (different shapes)
     * a.subtract((ByteMatrix) null);         // throws IllegalArgumentException (other is null)
     * }</pre>
     *
     * @param other the matrix to subtract from this matrix; must not be {@code null} and must have the same shape
     * @return a new {@code ByteMatrix} containing the element-wise difference {@code this - other}
     * @throws IllegalArgumentException if {@code other} is {@code null}, or if the matrices have different shapes
     * @see #add(ByteMatrix)
     * @see #zipWith(ByteMatrix, Throwables.ByteBinaryOperator)
     * @see #subtractWidened(ByteMatrix)
     * @see #subtractExact(ByteMatrix)
     */
    public ByteMatrix subtract(final ByteMatrix other) throws IllegalArgumentException {
        return addOrSubtract(other, true);
    }

    private ByteMatrix addOrSubtract(final ByteMatrix other, final boolean subtract) {
        checkSameShape(other, subtract ? "subtract" : "add");

        if (isEmpty() || (subtract && other == this)) {
            return newBlankResult(rowCount, columnCount);
        }

        final byte[][] left = a;
        final byte[][] right = other.a;
        final byte[][] result = newRows(rowCount, columnCount);
        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Byte.BYTES,
                    (fromRow, toRow, fromCol, toCol) -> addOrSubtractBlock(left, right, subtract, result, fromRow, toRow, fromCol, toCol));
        } else {
            addOrSubtractBlock(left, right, subtract, result, 0, rowCount, 0, columnCount);
        }

        return wrapResult(result, columnCount);
    }

    private static void addOrSubtractBlock(final byte[][] left, final byte[][] right, final boolean subtract, final byte[][] result, final int fromRow,
            final int toRow, final int fromCol, final int toCol) {
        if (subtract) {
            for (int i = fromRow; i < toRow; i++) {
                final byte[] row = left[i];
                final byte[] otherRow = right[i];
                final byte[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = (byte) (row[j] - otherRow[j]);
                }
            }
        } else {
            for (int i = fromRow; i < toRow; i++) {
                final byte[] row = left[i];
                final byte[] otherRow = right[i];
                final byte[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = (byte) (row[j] + otherRow[j]);
                }
            }
        }
    }

    /**
     * Subtracts corresponding elements without narrowing the result to {@code byte}.
     * The matrices must have the same dimensions. The original matrices are not modified.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix a = ByteMatrix.wrap(new byte[][] {{-100, 100}});
     * ByteMatrix b = ByteMatrix.wrap(new byte[][] {{100, -100}});
     * IntMatrix diff = a.subtractWidened(b);
     * diff.get(0, 0);                                     // returns -200 (no byte wraparound)
     * diff.get(0, 1);                                     // returns 200
     *
     * a.subtractWidened((ByteMatrix) null);               // throws IllegalArgumentException
     * a.subtractWidened(ByteMatrix.wrap(new byte[][] {{1}})); // throws IllegalArgumentException (different shapes)
     * }</pre>
     *
     * @param other the matrix to subtract; must be non-{@code null} and have the same shape
     * @return an {@link IntMatrix} containing the exact element-wise differences
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @see #subtract(ByteMatrix)
     * @see #subtractExact(ByteMatrix)
     */
    public IntMatrix subtractWidened(final ByteMatrix other) throws IllegalArgumentException {
        return addOrSubtractWidened(other, true);
    }

    private IntMatrix addOrSubtractWidened(final ByteMatrix other, final boolean subtract) {
        checkSameShape(other, subtract ? "subtract" : "add");

        if (isEmpty() || (subtract && other == this)) {
            return IntMatrix.newBlankResult(rowCount, columnCount);
        }

        final byte[][] left = a;
        final byte[][] right = other.a;
        final int[][] result = IntMatrix.newRows(rowCount, columnCount);
        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES,
                    (fromRow, toRow, fromCol, toCol) -> addOrSubtractWidenedBlock(left, right, subtract, result, fromRow, toRow, fromCol, toCol));
        } else {
            addOrSubtractWidenedBlock(left, right, subtract, result, 0, rowCount, 0, columnCount);
        }

        return IntMatrix.wrapResult(result, columnCount);
    }

    private static void addOrSubtractWidenedBlock(final byte[][] left, final byte[][] right, final boolean subtract, final int[][] result, final int fromRow,
            final int toRow, final int fromCol, final int toCol) {
        if (subtract) {
            for (int i = fromRow; i < toRow; i++) {
                final byte[] row = left[i];
                final byte[] otherRow = right[i];
                final int[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = row[j] - otherRow[j];
                }
            }
        } else {
            for (int i = fromRow; i < toRow; i++) {
                final byte[] row = left[i];
                final byte[] otherRow = right[i];
                final int[] resultRow = result[i];

                for (int j = fromCol; j < toCol; j++) {
                    resultRow[j] = row[j] + otherRow[j];
                }
            }
        }
    }

    /**
     * Subtracts corresponding elements and throws if any mathematical difference is outside the {@code byte} range.
     * The matrices must have the same dimensions. The original matrices are not modified.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix a = ByteMatrix.wrap(new byte[][] {{50, 40}});
     * ByteMatrix b = ByteMatrix.wrap(new byte[][] {{10, 60}});
     * ByteMatrix diff = a.subtractExact(b);
     * diff.get(0, 1);                                       // returns (byte) -20
     *
     * ByteMatrix min = ByteMatrix.wrap(new byte[][] {{-128}});
     * min.subtractExact(ByteMatrix.wrap(new byte[][] {{1}})); // throws ArithmeticException (-129 underflows byte)
     * }</pre>
     *
     * @param other the matrix to subtract; must be non-{@code null} and have the same shape
     * @return a {@code ByteMatrix} containing the exact element-wise differences
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @throws ArithmeticException if any difference is outside {@code [-128, 127]}
     * @see #subtract(ByteMatrix)
     * @see #subtractWidened(ByteMatrix)
     */
    public ByteMatrix subtractExact(final ByteMatrix other) throws IllegalArgumentException, ArithmeticException {
        return addOrSubtractExact(other, true);
    }

    /** Uses the same range checks for whole rows and for disjoint column bands. */
    private ByteMatrix addOrSubtractExact(final ByteMatrix other, final boolean subtract) throws ArithmeticException {
        checkSameShape(other, subtract ? "subtract" : "add");

        if (isEmpty() || (subtract && other == this)) {
            return newBlankResult(rowCount, columnCount);
        }

        final byte[][] left = a;
        final byte[][] right = other.a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            final byte[][] result = new byte[rowCount][];
            final AtomicBoolean failed = new AtomicBoolean();
            final BooleanSupplier cancelled = failed::get;
            Matrices.matrixMultiplyExactInParallel(rowCount, cols, Byte.BYTES, chunkWidth -> null, (noScratch, fromRow, toRow, fromCol, toCol) -> {
                try {
                    addOrSubtractExactBlock(left, right, subtract, result, cols, fromRow, toRow, fromCol, toCol, failed, cancelled);
                } catch (final Throwable t) {
                    failed.set(true);
                    throw t;
                }
            });
            return wrapResult(result, cols);
        }

        final byte firstCell = toByteExact(subtract ? left[0][0] - right[0][0] : left[0][0] + right[0][0]);
        final byte[][] result = new byte[rowCount][];
        final byte[] firstRow = new byte[cols];
        firstRow[0] = firstCell;

        if (subtract) {
            final byte[] row0 = left[0];
            final byte[] otherRow0 = right[0];
            for (int j = 1; j < cols; j++) {
                firstRow[j] = toByteExact(row0[j] - otherRow0[j]);
            }
            result[0] = firstRow;

            for (int i = 1; i < rowCount; i++) {
                final byte[] row = left[i];
                final byte[] otherRow = right[i];
                final byte first = toByteExact(row[0] - otherRow[0]);
                final byte[] dstRow = new byte[cols];
                dstRow[0] = first;
                for (int j = 1; j < cols; j++) {
                    dstRow[j] = toByteExact(row[j] - otherRow[j]);
                }
                result[i] = dstRow;
            }
        } else {
            final byte[] row0 = left[0];
            final byte[] otherRow0 = right[0];
            for (int j = 1; j < cols; j++) {
                firstRow[j] = toByteExact(row0[j] + otherRow0[j]);
            }
            result[0] = firstRow;

            for (int i = 1; i < rowCount; i++) {
                final byte[] row = left[i];
                final byte[] otherRow = right[i];
                final byte first = toByteExact(row[0] + otherRow[0]);
                final byte[] dstRow = new byte[cols];
                dstRow[0] = first;
                for (int j = 1; j < cols; j++) {
                    dstRow[j] = toByteExact(row[j] + otherRow[j]);
                }
                result[i] = dstRow;
            }
        }

        return wrapResult(result, cols);
    }

    /**
     * Performs matrix multiplication (Cayley product) with another matrix.
     * The number of columns in this matrix must equal the number of rows in {@code other}.
     * Result has shape {@code this.rowCount x other.columnCount}. The original matrices are not modified.
     *
     * <p><b>Note:</b> This is the linear-algebra matrix product, not element-wise multiplication.
     * For element-wise multiplication use {@link #zipWith(ByteMatrix, Throwables.ByteBinaryOperator)}.</p>
     *
     * <p>Each multiply-add is evaluated as an {@code int} and cast back to {@code byte}.
     * Only the low eight bits are stored, so sums wrap modulo 256 and the result is in
     * {@code [-128, 127]}. Use {@link #matrixMultiplyWidened(ByteMatrix)}
     * for a {@code long} result or {@link #matrixMultiplyExact(ByteMatrix)} to reject an out-of-range byte result.</p>
     *
     * <p>Degenerate shapes follow standard matrix-product dimensions: multiplying an {@code M x 0} matrix
     * by a {@code 0 x N} matrix produces an {@code M x N} zero matrix, multiplying a {@code 0 x K} matrix
     * by a {@code K x N} matrix produces a {@code 0 x N} matrix, and a {@code 0 x 0} result returns
     * the shared {@link #empty()} instance.</p>
     *
     * <p>With {@link ParallelMode#AUTO}, outer products (one column on the left) estimate work
     * from nonzero left factors because zero factors skip an entire output row.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix a = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * ByteMatrix b = ByteMatrix.wrap(new byte[][] {{5, 6}, {7, 8}});
     * ByteMatrix product = a.matrixMultiply(b);
     * product.get(0, 0);                      // returns (byte) 19 (1*5 + 2*7)
     * product.get(1, 1);                      // returns (byte) 50 -> [[19, 22], [43, 50]]
     *
     * ByteMatrix m2x3 = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});      // 2x3
     * ByteMatrix m3x2 = ByteMatrix.wrap(new byte[][] {{7, 8}, {9, 10}, {11, 12}}); // 3x2
     * m2x3.matrixMultiply(m3x2).rowCount();                                      // returns 2 (result is 2x2)
     *
     * a.matrixMultiply(m3x2);                        // throws IllegalArgumentException (a.columnCount=2 != m3x2.rowCount=3)
     * a.matrixMultiply((ByteMatrix) null);           // throws IllegalArgumentException (other is null)
     * }</pre>
     *
     * @param other the matrix to multiply with; must not be {@code null}
     * @return a {@code ByteMatrix} of shape {@code this.rowCount x other.columnCount} containing the matrix product
     * @throws IllegalArgumentException if {@code other} is {@code null} or {@code this.columnCount != other.rowCount}
     * @see #matrixMultiplyWidened(ByteMatrix)
     * @see #matrixMultiplyExact(ByteMatrix)
     */
    public ByteMatrix matrixMultiply(final ByteMatrix other) throws IllegalArgumentException {
        final int newColumnCount = checkProductShape(other);

        if (isEmpty() || newColumnCount == 0) {
            return newBlankResult(rowCount, newColumnCount);
        }

        final byte[][] result = newRows(rowCount, newColumnCount);
        final byte[][] leftArray = a;
        final byte[][] otherArray = other.a;

        // With one inner column a zero left value skips an entire result row.
        final boolean inParallel = columnCount == 1 ? Matrices.shouldRunOuterProductInParallel(this, newColumnCount, i -> leftArray[i][0] != 0)
                : Matrices.shouldRunMatrixMultiplyInParallel(this, newColumnCount);

        if (inParallel) {
            final int commonCount = columnCount;

            Matrices.matrixMultiplyInParallel(rowCount, newColumnCount, Byte.BYTES, (fromRowIndex, toRowIndex, fromColumnIndex,
                    toColumnIndex) -> multiplyBlock(leftArray, otherArray, result, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, commonCount));
        } else {
            multiplyBlock(leftArray, otherArray, result, 0, rowCount, 0, newColumnCount, columnCount);
        }

        return wrapResult(result, newColumnCount);
    }

    /**
     * Multiplies a block of result cells for {@link #matrixMultiply(ByteMatrix)}, using direct stores for
     * outer products ({@code innerCount == 1}), chunk-packed dot products for matrix-vector blocks, and
     * {@link #MATRIX_MULTIPLY_BYTE_TILE_J}-column strip-mining for wide blocks so the active slice of
     * {@code resultRow} stays L1-resident (~16 KB) across all {@code k}.
     */
    private static void multiplyBlock(final byte[][] left, final byte[][] right, final byte[][] result, final int fromRow, final int toRow,
            final int fromColumn, final int toColumn, final int innerCount) {
        // The non-exact product keeps the low 8 bits after each multiply-add.
        if (innerCount == 1) {
            final byte[] otherRow = right[0];

            for (int i = fromRow; i < toRow; i++) {
                final int aik = left[i][0];

                if (aik == 0) {
                    continue;
                }

                final byte[] resultRow = result[i];

                for (int j = fromColumn; j < toColumn; j++) {
                    resultRow[j] = (byte) (aik * otherRow[j]);
                }
            }
            return;
        }

        if (toColumn - fromColumn == 1 && toRow - fromRow > 1) {
            final int packSize = Math.min(innerCount, MATRIX_VECTOR_PACK_CHUNK);
            final byte[] rhs = new byte[packSize];

            for (int k0 = 0; k0 < innerCount;) {
                final int kEnd = Matrices.nextChunkEnd(k0, innerCount, packSize);
                final int len = kEnd - k0;

                for (int p = 0; p < len; p++) {
                    rhs[p] = right[k0 + p][fromColumn];
                }

                for (int i = fromRow; i < toRow; i++) {
                    final byte[] row = left[i];
                    int sum = k0 == 0 ? 0 : result[i][fromColumn];

                    for (int p = 0; p < len; p++) {
                        sum += row[k0 + p] * rhs[p];
                    }

                    result[i][fromColumn] = (byte) sum;
                }

                // Advance to kEnd (never past innerCount) to avoid int wrap near Integer.MAX_VALUE.
                k0 = kEnd;
            }
            return;
        }

        if (toColumn - fromColumn > MATRIX_MULTIPLY_BYTE_TILE_J) {
            // Strip-mine j outside k so the active byte[] resultRow slice stays L1-resident (16 KB) across all k,
            // while preserving ascending k accumulation order for every result cell.
            for (int i = fromRow; i < toRow; i++) {
                final byte[] row = left[i];
                int firstNonZero = 0;

                while (firstNonZero < innerCount && row[firstNonZero] == 0) {
                    firstNonZero++;
                }

                if (firstNonZero == innerCount) {
                    continue;
                }

                final byte[] resultRow = result[i];

                for (int j0 = fromColumn; j0 < toColumn;) {
                    final int jMax = toColumn - j0 > MATRIX_MULTIPLY_BYTE_TILE_J ? j0 + MATRIX_MULTIPLY_BYTE_TILE_J : toColumn;

                    for (int k = firstNonZero; k < innerCount; k++) {
                        final int aik = row[k];

                        if (aik == 0) {
                            continue;
                        }

                        final byte[] otherRow = right[k];

                        for (int j = j0; j < jMax; j++) {
                            resultRow[j] = (byte) (resultRow[j] + aik * otherRow[j]);
                        }
                    }

                    j0 = jMax;
                }
            }
        } else {
            for (int i = fromRow; i < toRow; i++) {
                final byte[] row = left[i];
                final byte[] resultRow = result[i];

                for (int k = 0; k < innerCount; k++) {
                    final int aik = row[k];

                    if (aik == 0) {
                        continue;
                    }

                    final byte[] otherRow = right[k];

                    for (int j = fromColumn; j < toColumn; j++) {
                        resultRow[j] = (byte) (resultRow[j] + aik * otherRow[j]);
                    }
                }
            }
        }
    }

    /**
     * Computes the matrix product in {@code long} precision instead of narrowing each result to {@code byte}.
     * A dot product of two {@code byte} vectors whose length is representable by Java arrays cannot
     * overflow {@code long}, so every result cell is exact.
     *
     * <p>Degenerate shapes follow standard matrix-product dimensions: multiplying an {@code M x 0} matrix
     * by a {@code 0 x N} matrix produces an {@code M x N} zero matrix, multiplying a {@code 0 x K} matrix
     * by a {@code K x N} matrix produces a {@code 0 x N} matrix, and a {@code 0 x 0} result returns
     * {@link LongMatrix#empty()}.</p>
     *
     * <p>With {@link ParallelMode#AUTO}, outer products (one column on the left) estimate work
     * from nonzero left factors because zero factors skip an entire output row.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix a = ByteMatrix.wrap(new byte[][] {{100, 100}});
     * ByteMatrix b = ByteMatrix.wrap(new byte[][] {{100}, {100}});
     * LongMatrix product = a.matrixMultiplyWidened(b);
     * product.get(0, 0);                                       // returns 20000L (exact, no byte wraparound)
     *
     * a.matrixMultiplyWidened((ByteMatrix) null);              // throws IllegalArgumentException
     * a.matrixMultiplyWidened(ByteMatrix.wrap(new byte[][] {{1}})); // throws IllegalArgumentException (incompatible shapes)
     * }</pre>
     *
     * @param other the right operand; must be non-{@code null} and satisfy {@code this.columnCount == other.rowCount}
     * @return a {@link LongMatrix} of shape {@code this.rowCount x other.columnCount} containing the widened matrix product
     * @throws IllegalArgumentException if {@code other} is {@code null} or {@code this.columnCount != other.rowCount}
     * @see #matrixMultiply(ByteMatrix)
     * @see #matrixMultiplyExact(ByteMatrix)
     */
    public LongMatrix matrixMultiplyWidened(final ByteMatrix other) throws IllegalArgumentException {
        final int newColumnCount = checkProductShape(other);

        if (isEmpty() || newColumnCount == 0) {
            return LongMatrix.newBlankResult(rowCount, newColumnCount);
        }

        final long[][] result = LongMatrix.newRows(rowCount, newColumnCount);

        final byte[][] otherArray = other.a;

        // i-k-j loop order, as in ShortMatrix and IntMatrix, so the right-hand rows are read sequentially; the rows are
        // additionally hoisted out of the inner loops. The largest possible byte dot product still fits in long for any
        // Java-array length.
        final boolean inParallel = columnCount == 1 ? Matrices.shouldRunOuterProductInParallel(this, newColumnCount, i -> a[i][0] != 0)
                : Matrices.shouldRunMatrixMultiplyInParallel(this, newColumnCount);

        if (inParallel) {
            final int commonCount = columnCount;

            Matrices.matrixMultiplyInParallel(rowCount, newColumnCount, Long.BYTES, (fromRowIndex, toRowIndex, fromColumnIndex,
                    toColumnIndex) -> multiplyWidenedBlock(a, otherArray, result, commonCount, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex));
        } else {
            multiplyWidenedBlock(a, otherArray, result, columnCount, 0, rowCount, 0, newColumnCount);
        }

        return LongMatrix.wrapResult(result, newColumnCount);
    }

    /**
     * Computes one row/column block of {@link #matrixMultiplyWidened(ByteMatrix)} with the i-k-j loop order.
     *
     * <p>{@code aik} is a {@code long}, so each product is a 64-bit multiply added straight into the {@code long}
     * result row. Narrower variants measured slower: {@code int} products widened into {@code long} ran about 3x
     * slower, and an {@code int} accumulator strip at a column offset 3-5x slower, as C2 vectorized neither.</p>
     */
    private static void multiplyWidenedBlock(final byte[][] leftArray, final byte[][] rightArray, final long[][] result, final int commonCount,
            final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex) {
        if (commonCount == 1) {
            final byte[] rightRow = rightArray[0];

            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final long aik = leftArray[i][0];

                if (aik == 0L) {
                    continue;
                }

                final long[] resultRow = result[i];

                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    resultRow[j] = aik * rightRow[j];
                }
            }
            return;
        }

        if (toColumnIndex - fromColumnIndex == 1 && toRowIndex - fromRowIndex > 1) {
            final int packSize = Math.min(commonCount, MATRIX_VECTOR_PACK_CHUNK);
            final byte[] rhs = new byte[packSize];

            for (int k0 = 0; k0 < commonCount;) {
                final int kEnd = Matrices.nextChunkEnd(k0, commonCount, packSize);
                final int len = kEnd - k0;

                for (int p = 0; p < len; p++) {
                    rhs[p] = rightArray[k0 + p][fromColumnIndex];
                }

                for (int i = fromRowIndex; i < toRowIndex; i++) {
                    final byte[] leftRow = leftArray[i];
                    long sum = k0 == 0 ? 0L : result[i][fromColumnIndex];

                    for (int p = 0; p < len; p++) {
                        sum += ((long) leftRow[k0 + p]) * rhs[p];
                    }

                    result[i][fromColumnIndex] = sum;
                }

                // Advance to kEnd (never past commonCount) to avoid int wrap near Integer.MAX_VALUE.
                k0 = kEnd;
            }
            return;
        }

        if (toColumnIndex - fromColumnIndex > MATRIX_MULTIPLY_LONG_TILE_J) {
            // Strip-mine j outside k so the active long[] resultRow slice stays L1-resident (16 KB) across all k.
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final byte[] leftRow = leftArray[i];
                int firstNonZero = 0;

                while (firstNonZero < commonCount && leftRow[firstNonZero] == 0) {
                    firstNonZero++;
                }

                if (firstNonZero == commonCount) {
                    continue;
                }

                final long[] resultRow = result[i];

                for (int j0 = fromColumnIndex; j0 < toColumnIndex;) {
                    final int jMax = toColumnIndex - j0 > MATRIX_MULTIPLY_LONG_TILE_J ? j0 + MATRIX_MULTIPLY_LONG_TILE_J : toColumnIndex;

                    for (int k = firstNonZero; k < commonCount; k++) {
                        final long aik = leftRow[k];

                        if (aik == 0) {
                            continue;
                        }

                        final byte[] rightRow = rightArray[k];

                        for (int j = j0; j < jMax; j++) {
                            resultRow[j] += aik * rightRow[j];
                        }
                    }

                    j0 = jMax;
                }
            }
        } else {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final byte[] leftRow = leftArray[i];
                final long[] resultRow = result[i];

                for (int k = 0; k < commonCount; k++) {
                    final long aik = leftRow[k];

                    if (aik == 0) {
                        continue;
                    }

                    final byte[] rightRow = rightArray[k];

                    for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                        resultRow[j] += aik * rightRow[j];
                    }
                }
            }
        }
    }

    /**
     * Computes the mathematical matrix product and throws if any final cell is outside the {@code byte} range.
     * The dot products are accumulated before the range check, so cancellation is handled correctly.
     *
     * <p>For an outer product ({@code this.columnCount() == 1}), the method checks the range
     * before allocating the result and reports the first overflow in row-major order.
     * The operation may be performed in parallel for large matrices.</p>
     *
     * <p>For wide results, the checked accumulation uses bounded chunks of columns. Each chunk
     * includes the full inner dimension, so only the completed dot products are checked for overflow.</p>
     *
     * <p>Degenerate shapes follow standard matrix-product dimensions: multiplying an {@code M x 0} matrix
     * by a {@code 0 x N} matrix produces an {@code M x N} zero matrix, multiplying a {@code 0 x K} matrix
     * by a {@code K x N} matrix produces a {@code 0 x N} matrix, and a {@code 0 x 0} result returns
     * the shared {@link #empty()} instance.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix a = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * ByteMatrix b = ByteMatrix.wrap(new byte[][] {{5, 6}, {7, 8}});
     * ByteMatrix product = a.matrixMultiplyExact(b);
     * product.get(0, 0);                                       // returns (byte) 19
     * product.get(1, 1);                                       // returns (byte) 50
     *
     * // Cancellation works because range validation happens on the final dot product
     * ByteMatrix c = ByteMatrix.wrap(new byte[][] {{100, -100}});
     * ByteMatrix d = ByteMatrix.wrap(new byte[][] {{2}, {2}});
     * c.matrixMultiplyExact(d).get(0, 0);                      // returns (byte) 0 (200 - 200)
     *
     * ByteMatrix big = ByteMatrix.wrap(new byte[][] {{20}});
     * big.matrixMultiplyExact(ByteMatrix.wrap(new byte[][] {{10}})); // throws ArithmeticException (200 overflows byte)
     * }</pre>
     *
     * @param other the right operand; must be non-{@code null} and satisfy {@code this.columnCount == other.rowCount}
     * @return a {@code ByteMatrix} of shape {@code this.rowCount x other.columnCount} containing the exact matrix product
     * @throws IllegalArgumentException if {@code other} is {@code null} or {@code this.columnCount != other.rowCount}
     * @throws ArithmeticException if any result cell is outside {@code [-128, 127]}
     * @see #matrixMultiply(ByteMatrix)
     * @see #matrixMultiplyWidened(ByteMatrix)
     */
    public ByteMatrix matrixMultiplyExact(final ByteMatrix other) throws IllegalArgumentException, ArithmeticException {
        final int newColumnCount = checkProductShape(other);

        if (isEmpty() || newColumnCount == 0) {
            return newBlankResult(rowCount, newColumnCount);
        }

        if (columnCount == 1) {
            final byte[] right = other.a[0];
            checkOuterProduct(i -> a[i][0], j -> right[j], other.columnCount, Byte.MIN_VALUE, Byte.MAX_VALUE);
            return matrixMultiply(other);
        }

        final byte[][] leftArray = a;
        final byte[][] otherArray = other.a;
        final int innerCount = columnCount;

        if (rowCount == 1 && newColumnCount == 1) {
            final byte[] leftRow = leftArray[0];
            long sum = 0L;

            for (int k = 0; k < innerCount; k++) {
                sum += ((long) leftRow[k]) * otherArray[k][0];
            }

            return wrapResult(new byte[][] { { toByteExact(sum) } }, 1);
        }

        final boolean inParallel = Matrices.shouldRunMatrixMultiplyInParallel(this, newColumnCount);

        if (inParallel || newColumnCount > Matrices.MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH) {
            // Bound the temporary sums even for a single wide row. Each worker reuses one chunk.
            final byte[][] result = new byte[rowCount][];
            final AtomicBoolean failed = new AtomicBoolean();

            Matrices.matrixMultiplyExactInBands(inParallel, rowCount, newColumnCount, Byte.BYTES, long[]::new, (sums, fromRow, toRow, fromCol, toCol) -> {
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

        if (newColumnCount == 1) {
            return multiplyExactVectorSequential(leftArray, otherArray, rowCount, innerCount);
        }

        // Whole rows avoid chunk bookkeeping on the narrow sequential path.
        final byte[][] result = new byte[rowCount][];
        final long[] sums = new long[newColumnCount];
        boolean sumsDirty = false;

        for (int i = 0; i < rowCount; i++) {
            final byte[] leftRow = leftArray[i];
            int firstNonZero = 0;

            while (firstNonZero < innerCount && leftRow[firstNonZero] == 0) {
                firstNonZero++;
            }

            if (firstNonZero == innerCount) {
                result[i] = new byte[newColumnCount];
                continue;
            }

            if (sumsDirty) {
                java.util.Arrays.fill(sums, 0L);
            }

            accumulateExactRow(leftRow, otherArray, sums, innerCount, firstNonZero);
            sumsDirty = true;

            for (int j = 0; j < newColumnCount; j++) {
                // Check only complete dot products because out-of-range partial sums may still cancel.
                final long sum = sums[j];
                if ((byte) sum != sum) {
                    throw new ArithmeticException("byte overflow: " + sum);
                }
            }

            final byte[] dstRow = new byte[newColumnCount];

            for (int j = 0; j < newColumnCount; j++) {
                dstRow[j] = (byte) sums[j];
            }

            result[i] = dstRow;
        }

        return wrapResult(result, newColumnCount);
    }

    /** Sequential exact matrix-vector multiply packing {@code right[*][0]} when it fits in the L1 pack chunk. */
    private static ByteMatrix multiplyExactVectorSequential(final byte[][] left, final byte[][] right, final int rowCount, final int innerCount)
            throws ArithmeticException {
        if (innerCount <= MATRIX_VECTOR_PACK_CHUNK) {
            final byte[] rhs = new byte[innerCount];
            for (int k = 0; k < innerCount; k++) {
                rhs[k] = right[k][0];
            }

            long firstSum = 0L;
            final byte[] row0 = left[0];
            for (int k = 0; k < innerCount; k++) {
                firstSum += ((long) row0[k]) * rhs[k];
            }
            final byte firstByte = toByteExact(firstSum);

            final byte[][] result = new byte[rowCount][];
            result[0] = new byte[] { firstByte };

            for (int i = 1; i < rowCount; i++) {
                final byte[] leftRow = left[i];
                long sum = 0L;
                for (int k = 0; k < innerCount; k++) {
                    sum += ((long) leftRow[k]) * rhs[k];
                }
                result[i] = new byte[] { toByteExact(sum) };
            }

            return wrapResult(result, 1);
        }

        final byte[][] result = new byte[rowCount][];
        for (int i = 0; i < rowCount; i++) {
            final byte[] leftRow = left[i];
            long sum = 0L;
            for (int k = 0; k < innerCount; k++) {
                final long aik = leftRow[k];
                if (aik != 0L) {
                    sum += aik * right[k][0];
                }
            }
            result[i] = new byte[] { toByteExact(sum) };
        }
        return wrapResult(result, 1);
    }

    /**
     * Adds the products of {@code leftRow} and the right-hand rows to {@code sums}, the dot products of one row of a
     * {@link #matrixMultiplyExact(ByteMatrix)} result, in ascending {@code k} order starting at {@code firstNonZero}.
     * Unchecked {@code long} arithmetic is safe: each product is at most 2^14 in magnitude and there are fewer than
     * 2^31 terms, so a partial sum never exceeds 2^45.
     *
     * <p>{@code left} is a {@code long}, as in {@link #multiplyWidenedBlock}: {@code int} products accumulated into an
     * {@code int[]} row (an earlier variant, used while the dot products could not overflow {@code int}) measured 5-8x
     * slower on JDK 21 and 25. The loop is a method of its own because, written inline in {@code matrixMultiplyExact},
     * the same loop ran 6-10x slower in some runs, depending on how C2 compiled it.</p>
     */
    private static void accumulateExactRow(final byte[] leftRow, final byte[][] rightRows, final long[] sums, final int innerCount, final int firstNonZero) {
        final int width = sums.length;

        for (int k = firstNonZero; k < innerCount; k++) {
            final long left = leftRow[k];

            if (left == 0) {
                continue;
            }

            final byte[] rightRow = rightRows[k];

            for (int j = 0; j < width; j++) {
                sums[j] += left * rightRow[j];
            }
        }
    }

    /**
     * Computes columns {@code [fromColumnIndex, toColumnIndex)} of row {@code rowIndex} of a chunked
     * {@link #matrixMultiplyExact(ByteMatrix)} a chunk of {@code sums} at a time, storing each chunk once its cells are
     * known to fit. It lives in a method of its own, as in {@code ShortMatrix} and {@code IntMatrix}: written inside the
     * kernel's loop over rows, the same work in {@code IntMatrix} was compiled about 2x slower.
     */
    private static void multiplyExactRowBand(final byte[] leftRow, final byte[][] rightRows, final long[] sums, final int innerCount, final byte[][] result,
            final int rowIndex, final int resultColumnCount, final int fromColumnIndex, final int toColumnIndex, final AtomicBoolean failed)
            throws ArithmeticException {
        byte[] dstRow = null;

        int firstNonZero = 0;

        while (firstNonZero < innerCount && leftRow[firstNonZero] == 0) {
            firstNonZero++;
        }

        if (firstNonZero == innerCount) {
            // A row of zero left values has a zero result row, as a new row already is (unless a worker has failed, when it
            // gets none): clearing, checking and writing it chunk by chunk made a parallel product with many such rows
            // slower than the sequential one.
            ResultRows.acquire(result, rowIndex, resultColumnCount, fromColumnIndex, toColumnIndex, failed, byte[]::new);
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

                final byte[] rightRow = rightRows[k];

                // Unchecked is safe for the same reason as in the sequential path: no partial sum can overflow long.
                for (int b = 0; b < width; b++) {
                    sums[b] += left * rightRow[from + b];
                }
            }

            for (int b = 0; b < width; b++) {
                final long sum = sums[b];

                if ((byte) sum != sum) {
                    failed.set(true);
                    throw new ArithmeticException("byte overflow: " + sum);
                }
            }

            if (dstRow == null) {
                // Allocate the row only while no worker has failed: one may have failed while this chunk was computed,
                // or while this band waited for the row's lock.
                dstRow = ResultRows.acquire(result, rowIndex, resultColumnCount, fromColumnIndex, toColumnIndex, failed, byte[]::new);

                if (dstRow == null) {
                    return;
                }
            }

            for (int b = 0; b < width; b++) {
                dstRow[from + b] = (byte) sums[b];
            }
        }
    }

    /**
     * Computes rows {@code [fromRowIndex, toRowIndex)} and columns {@code [fromColumnIndex, toColumnIndex)}
     * of {@link #addExact(ByteMatrix)} or {@link #subtractExact(ByteMatrix)}. Each row belongs to a single
     * block or is shared by disjoint bands. The operation is selected outside the inner loop.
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
     * @throws ArithmeticException if a sum or difference does not fit in a {@code byte}
     */
    static void addOrSubtractExactBlock(final byte[][] left, final byte[][] right, final boolean subtract, final byte[][] result, final int columnCount,
            final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex, final AtomicBoolean failed)
            throws ArithmeticException {
        addOrSubtractExactBlock(left, right, subtract, result, columnCount, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, failed, failed::get);
    }

    /**
     * Computes rows {@code [fromRowIndex, toRowIndex)} and columns {@code [fromColumnIndex, toColumnIndex)}
     * of {@link #addExact(ByteMatrix)} or {@link #subtractExact(ByteMatrix)}, polling {@code cancelled}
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
     * @throws ArithmeticException if a sum or difference does not fit in a {@code byte}
     */
    static void addOrSubtractExactBlock(final byte[][] left, final byte[][] right, final boolean subtract, final byte[][] result, final int columnCount,
            final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex, final AtomicBoolean failed,
            final BooleanSupplier cancelled) throws ArithmeticException {
        final int cancelChunk = 16384;

        if (subtract) {
            for (int i = fromRowIndex; i < toRowIndex && !cancelled.getAsBoolean(); i++) {
                final byte[] row = left[i];
                final byte[] otherRow = right[i];
                final byte first = toByteExact(row[fromColumnIndex] - otherRow[fromColumnIndex]);
                final byte[] dstRow = ResultRows.acquire(result, i, columnCount, fromColumnIndex, toColumnIndex, failed, byte[]::new);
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
                        dstRow[j] = toByteExact(row[j] - otherRow[j]);
                    }
                    j0 = jEnd;
                }
            }
        } else {
            for (int i = fromRowIndex; i < toRowIndex && !cancelled.getAsBoolean(); i++) {
                final byte[] row = left[i];
                final byte[] otherRow = right[i];
                final byte first = toByteExact(row[fromColumnIndex] + otherRow[fromColumnIndex]);
                final byte[] dstRow = ResultRows.acquire(result, i, columnCount, fromColumnIndex, toColumnIndex, failed, byte[]::new);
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
                        dstRow[j] = toByteExact(row[j] + otherRow[j]);
                    }
                    j0 = jEnd;
                }
            }
        }
    }

    /**
     * Narrows an {@code int} value to {@code byte} without overflow.
     *
     * @param value the value to narrow
     * @return the value as a {@code byte}
     * @throws ArithmeticException if {@code value} is less than {@link Byte#MIN_VALUE}
     *         or greater than {@link Byte#MAX_VALUE}
     */
    private static byte toByteExact(final int value) throws ArithmeticException {
        if ((byte) value != value) {
            throw new ArithmeticException("byte overflow: " + value);
        }

        return (byte) value;
    }

    /**
     * Narrows a {@code long} value to {@code byte} without overflow.
     *
     * @param value the value to narrow
     * @return the value as a {@code byte}
     * @throws ArithmeticException if {@code value} is less than {@link Byte#MIN_VALUE}
     *         or greater than {@link Byte#MAX_VALUE}
     */
    private static byte toByteExact(final long value) throws ArithmeticException {
        if ((byte) value != value) {
            throw new ArithmeticException("byte overflow: " + value);
        }

        return (byte) value;
    }

    /**
     * Converts this primitive byte matrix to a boxed {@link Matrix Matrix&lt;Byte&gt;}.
     * Each byte value is converted to its corresponding Byte wrapper object.
     *
     * <p>This conversion is useful when you need to work with APIs that require
     * object types rather than primitives, or when you need {@code null} values in the matrix.
     * Note that boxing incurs memory overhead and may impact performance.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix primitive = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * Matrix<Byte> boxed = primitive.boxed();
     * boxed.get(0, 0);                            // returns Byte 1
     * boxed.get(1, 1);                            // returns Byte 4
     * boxed.set(0, 0, null);                      // boxed matrix can hold null values
     * boxed.get(0, 0);                            // returns null
     *
     * ByteMatrix.empty().boxed().isEmpty();      // returns true
     * }</pre>
     *
     * @return a new {@code Matrix<Byte>} with independent rows and the same shape and values,
     *         retaining {@code Byte.class} as its element type even when empty
     * @see #unbox(Matrix)
     */
    public Matrix<Byte> boxed() {
        // Individual allocations avoid the JVM's multidimensional array overhead on tall matrices.
        final Byte[][] c = new Byte[rowCount][];
        for (int i = 0; i < rowCount; i++) {
            c[i] = new Byte[columnCount];
        }

        if (!isEmpty()) {
            if (Matrices.shouldRunInParallel(this, elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
                Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int i = fromRow; i < toRow; i++) {
                        final byte[] aa = a[i];
                        final Byte[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = aa[j]; // NOSONAR
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final byte[] aa = a[i];
                    final Byte[] cc = c[i];

                    for (int j = 0; j < columnCount; j++) {
                        cc[j] = aa[j]; // NOSONAR
                    }
                }
            }
        }

        return Matrix.newResult(c, Byte.class, columnCount);
    }

    /**
     * Converts this ByteMatrix to an IntMatrix by widening each byte value to int.
     * Each byte value is promoted to a 32-bit integer with sign extension.
     * This is a lossless conversion that preserves all values and their signs.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix byteMatrix = ByteMatrix.wrap(new byte[][] {{1, -2}, {127, -128}});
     * IntMatrix intMatrix = byteMatrix.toIntMatrix();
     * intMatrix.get(0, 1);                        // returns -2 (sign preserved)
     * intMatrix.get(1, 1);                        // returns -128 (sign extension)
     * intMatrix.rowCount();                       // returns 2
     *
     * ByteMatrix.empty().toIntMatrix().isEmpty(); // returns true
     * }</pre>
     *
     * @return an {@link IntMatrix} with the same shape and the converted values,
     *         or {@link IntMatrix#empty()} for a {@code 0 x 0} input
     * @see #toLongMatrix()
     * @see #toFloatMatrix()
     * @see #toDoubleMatrix()
     * @see IntMatrix#from(byte[][])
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
                        final byte[] aa = a[i];
                        final int[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = aa[j]; // NOSONAR
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final byte[] aa = a[i];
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
     * Converts this ByteMatrix to a LongMatrix by widening each byte value to long.
     * Each byte value is promoted to a 64-bit long integer with sign extension.
     * This is a lossless conversion that preserves all values and their signs.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix byteMatrix = ByteMatrix.wrap(new byte[][] {{1, -2}, {127, -128}});
     * LongMatrix longMatrix = byteMatrix.toLongMatrix();
     * longMatrix.get(0, 1);                       // returns -2L (sign preserved)
     * longMatrix.get(1, 1);                       // returns -128L (sign extension)
     * longMatrix.rowCount();                      // returns 2
     *
     * ByteMatrix.empty().toLongMatrix().isEmpty();   // returns true
     * }</pre>
     *
     * @return a {@link LongMatrix} with the same shape and the converted values,
     *         or {@link LongMatrix#empty()} for a {@code 0 x 0} input
     * @see #toIntMatrix()
     * @see #toFloatMatrix()
     * @see #toDoubleMatrix()
     * @see LongMatrix#from(byte[][])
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
                        final byte[] aa = a[i];
                        final long[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = aa[j]; // NOSONAR
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final byte[] aa = a[i];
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
     * Converts this ByteMatrix to a FloatMatrix by converting each byte value to float.
     * Each byte value is converted to a 32-bit floating-point number.
     * This is a lossless conversion since all byte values can be exactly represented as floats.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix byteMatrix = ByteMatrix.wrap(new byte[][] {{1, -2}, {127, -128}});
     * FloatMatrix floatMatrix = byteMatrix.toFloatMatrix();
     * floatMatrix.get(0, 0);                      // returns 1.0f
     * floatMatrix.get(1, 1);                      // returns -128.0f
     * floatMatrix.rowCount();                     // returns 2
     *
     * ByteMatrix.empty().toFloatMatrix().isEmpty();   // returns true
     * }</pre>
     *
     * @return a {@link FloatMatrix} with the same shape and the converted values,
     *         or {@link FloatMatrix#empty()} for a {@code 0 x 0} input
     * @see #toIntMatrix()
     * @see #toLongMatrix()
     * @see #toDoubleMatrix()
     * @see FloatMatrix#from(byte[][])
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
                        final byte[] aa = a[i];
                        final float[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = aa[j]; // NOSONAR
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final byte[] aa = a[i];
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
     * Converts this ByteMatrix to a DoubleMatrix by converting each byte value to double.
     * Each byte value is converted to a 64-bit double-precision floating-point number.
     * This is a lossless conversion since all byte values can be exactly represented as doubles.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix byteMatrix = ByteMatrix.wrap(new byte[][] {{1, -2}, {127, -128}});
     * DoubleMatrix doubleMatrix = byteMatrix.toDoubleMatrix();
     * doubleMatrix.get(0, 0);                     // returns 1.0
     * doubleMatrix.get(1, 1);                     // returns -128.0
     * doubleMatrix.rowCount();                    // returns 2
     *
     * ByteMatrix.empty().toDoubleMatrix().isEmpty();   // returns true
     * }</pre>
     *
     * @return a {@link DoubleMatrix} with the same shape and the converted values,
     *         or {@link DoubleMatrix#empty()} for a {@code 0 x 0} input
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
                        final byte[] aa = a[i];
                        final double[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = aa[j]; // NOSONAR
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final byte[] aa = a[i];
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
     * subtraction, consider using the dedicated methods {@link #add(ByteMatrix)} and {@link #subtract(ByteMatrix)};
     * for the linear-algebra matrix product (which is not an element-wise operation), use {@link #matrixMultiply(ByteMatrix)}.</p>
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the
     * encounter order is unspecified. If {@code zipFunction} throws, sequential traversal stops at the
     * failing call, whereas during parallel execution other callbacks may already be running when a
     * failure occurs. Creates a new matrix; the original matrices are not modified.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix a = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * ByteMatrix b = ByteMatrix.wrap(new byte[][] {{5, 6}, {7, 8}});
     *
     * ByteMatrix product = a.zipWith(b, (x, y) -> (byte) (x * y));
     * product.get(0, 1);                      // returns (byte) 12 -> [[5, 12], [21, 32]]
     *
     * ByteMatrix max = a.zipWith(b, (x, y) -> (byte) Math.max(x, y));
     * max.get(0, 0);                          // returns (byte) 5 -> [[5, 6], [7, 8]]
     *
     * ByteMatrix wrongShape = ByteMatrix.wrap(new byte[][] {{1, 2, 3}});
     * a.zipWith(wrongShape, (x, y) -> (byte) (x + y));                       // throws IllegalArgumentException (different shapes)
     * a.zipWith(b, (Throwables.ByteBinaryOperator<RuntimeException>) null);  // throws IllegalArgumentException (null function)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function may throw
     * @param other the second matrix (must have the same dimensions as this matrix)
     * @param zipFunction the binary operator to apply to corresponding elements; receives the
     *                    element from this matrix as first argument and the element from
     *                    {@code other} as second argument
     * @return a new {@code ByteMatrix} with the results of the element-wise operation, or the shared
     *         {@link #empty()} instance if the matrices are {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null}, if the matrices have different shapes,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while combining corresponding matrix elements
     * @see #zipWith(ByteMatrix, ByteMatrix, Throwables.ByteTernaryOperator)
     */
    public <E extends Exception> ByteMatrix zipWith(final ByteMatrix other, final Throwables.ByteBinaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        checkZipShape(other);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final byte[][] rows = a;
        final byte[][] b = other.a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final byte[][] result = new byte[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final byte[] row = rows[i];
                    final byte[] otherRow = b[i];
                    final byte first = zipFunction.applyAsByte(row[fromCol], otherRow[fromCol]);
                    final byte[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, byte[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsByte(row[j], otherRow[j]);
                    }
                }
            });
            return wrapResult(result, cols);
        }

        final byte[] firstLeftRow = rows[0];
        final byte[] firstRightRow = b[0];
        final byte firstCell = zipFunction.applyAsByte(firstLeftRow[0], firstRightRow[0]);
        final byte[][] result = new byte[rowCount][];
        final byte[] firstResultRow = new byte[cols];
        firstResultRow[0] = firstCell;
        for (int j = 1; j < cols; j++) {
            firstResultRow[j] = zipFunction.applyAsByte(firstLeftRow[j], firstRightRow[j]);
        }
        result[0] = firstResultRow;

        for (int i = 1; i < rowCount; i++) {
            final byte[] row = rows[i];
            final byte[] otherRow = b[i];
            final byte first = zipFunction.applyAsByte(row[0], otherRow[0]);
            final byte[] resultRow = new byte[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = zipFunction.applyAsByte(row[j], otherRow[j]);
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
     * When executed sequentially, elements are processed in row-major order; when parallelized, the
     * encounter order is unspecified. If {@code zipFunction} throws, sequential traversal stops at the
     * failing call, whereas during parallel execution other callbacks may already be running when a
     * failure occurs. Creates a new matrix; the original matrices are not modified.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix a = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * ByteMatrix b = ByteMatrix.wrap(new byte[][] {{5, 6}, {7, 8}});
     * ByteMatrix c = ByteMatrix.wrap(new byte[][] {{9, 10}, {11, 12}});
     *
     * ByteMatrix sum = a.zipWith(b, c, (x, y, z) -> (byte) (x + y + z));
     * sum.get(0, 0);                          // returns (byte) 15 -> [[15, 18], [21, 24]]
     *
     * ByteMatrix middle = a.zipWith(b, c, (x, y, z) -> y);
     * middle.get(0, 0);                       // returns (byte) 5 -> [[5, 6], [7, 8]]
     *
     * ByteMatrix wrongShape = ByteMatrix.wrap(new byte[][] {{1, 2, 3}});
     * a.zipWith(wrongShape, c, (x, y, z) -> x);                                 // throws IllegalArgumentException (different shapes)
     * a.zipWith(b, c, (Throwables.ByteTernaryOperator<RuntimeException>) null); // throws IllegalArgumentException (null function)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function may throw
     * @param other the second matrix (must have the same dimensions as this matrix)
     * @param third the third matrix (must have the same dimensions as this matrix)
     * @param zipFunction the ternary operator to apply to corresponding elements; receives the
     *                    element from this matrix as first argument, the element from
     *                    {@code other} as second argument, and the element from {@code third}
     *                    as third argument
     * @return a new {@code ByteMatrix} with the results of the element-wise operation, or the shared
     *         {@link #empty()} instance if the matrices are {@code 0 x 0}
     * @throws IllegalArgumentException if {@code other} is {@code null} or its shape differs from this matrix's shape,
     *         if {@code third} is {@code null} or its shape differs from this matrix's shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while combining corresponding matrix elements
     * @see #zipWith(ByteMatrix, Throwables.ByteBinaryOperator)
     */
    public <E extends Exception> ByteMatrix zipWith(final ByteMatrix other, final ByteMatrix third, final Throwables.ByteTernaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        checkZipShape(other, third);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (isEmpty()) {
            return newBlankResult(rowCount, columnCount);
        }

        final byte[][] rows = a;
        final byte[][] b = other.a;
        final byte[][] c = third.a;
        final int cols = columnCount;

        if (Matrices.shouldRunInParallel(this)) {
            final byte[][] result = new byte[rowCount][];
            Matrices.forEachCallbackBlock(rowCount, cols, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final byte[] row = rows[i];
                    final byte[] otherRow = b[i];
                    final byte[] thirdRow = c[i];
                    final byte first = zipFunction.applyAsByte(row[fromCol], otherRow[fromCol], thirdRow[fromCol]);
                    final byte[] resultRow = ResultRows.acquire(result, i, cols, fromCol, toCol, byte[]::new);
                    resultRow[fromCol] = first;

                    for (int j = fromCol + 1; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsByte(row[j], otherRow[j], thirdRow[j]);
                    }
                }
            });
            return wrapResult(result, cols);
        }

        final byte[] firstLeftRow = rows[0];
        final byte[] firstRightRow = b[0];
        final byte[] firstThirdRow = c[0];
        final byte firstCell = zipFunction.applyAsByte(firstLeftRow[0], firstRightRow[0], firstThirdRow[0]);
        final byte[][] result = new byte[rowCount][];
        final byte[] firstResultRow = new byte[cols];
        firstResultRow[0] = firstCell;
        for (int j = 1; j < cols; j++) {
            firstResultRow[j] = zipFunction.applyAsByte(firstLeftRow[j], firstRightRow[j], firstThirdRow[j]);
        }
        result[0] = firstResultRow;

        for (int i = 1; i < rowCount; i++) {
            final byte[] row = rows[i];
            final byte[] otherRow = b[i];
            final byte[] thirdRow = c[i];
            final byte first = zipFunction.applyAsByte(row[0], otherRow[0], thirdRow[0]);
            final byte[] resultRow = new byte[cols];
            resultRow[0] = first;

            for (int j = 1; j < cols; j++) {
                resultRow[j] = zipFunction.applyAsByte(row[j], otherRow[j], thirdRow[j]);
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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.mainDiagonalStream().toArray();  // returns [1, 5, 9]
     * matrix.mainDiagonalStream().sum();      // returns 15
     *
     * ByteMatrix.empty().mainDiagonalStream().count(); // returns 0 (empty stream)
     * ByteMatrix nonSquare = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * nonSquare.mainDiagonalStream().toArray(); // returns [1, 5]
     * }</pre>
     *
     * @return a ByteStream of main-diagonal elements, or an empty stream if either dimension is zero
     */
    @Override
    public ByteStream mainDiagonalStream() {
        return isEmpty() ? ByteStream.empty() : lineStream(a, diagonalLength(), 0, 1);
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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     * matrix.antiDiagonalStream().toArray();  // returns [3, 5, 7]
     * matrix.antiDiagonalStream().sum();      // returns 15
     *
     * ByteMatrix.empty().antiDiagonalStream().count(); // returns 0 (empty stream)
     * ByteMatrix nonSquare = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * nonSquare.antiDiagonalStream().toArray(); // returns [3, 5]
     * }</pre>
     *
     * @return a ByteStream of anti-diagonal elements, or an empty stream if either dimension is zero
     */
    @Override
    public ByteStream antiDiagonalStream() {
        return isEmpty() ? ByteStream.empty() : lineStream(a, diagonalLength(), columnCount - 1, -1);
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
    private static ByteStream lineStream(final byte[][] backingRows, final int end, final int firstColumn, final int columnStep) {
        return ByteStream.of(new RowsBackedByteIterator(backingRows) {
            private int cursor;

            private int columnAt(final int row) {
                return firstColumn + row * columnStep;
            }

            @Override
            public boolean hasNext() {
                return cursor < end;
            }

            @Override
            public byte nextByte() throws NoSuchElementException {
                if (cursor >= end) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int row = cursor++;
                final byte value = rows[row][columnAt(row)];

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
            public byte[] toArray() {
                final byte[] result = new byte[end - cursor];
                final byte[][] data = rows;

                for (int i = 0, row = cursor; row < end; i++, row++) {
                    result[i] = data[row][columnAt(row)];
                }

                cursor = end;
                rows = null;
                return result;
            }

            @Override
            public ByteList toList() {
                return ByteList.of(toArray());
            }
        });
    }

    /**
     * Returns a stream of all elements in this matrix, traversed in row-major order (left to right, top to bottom).
     * Elements are streamed row by row from the top-left corner to the bottom-right corner.
     *
     * <p>This method is useful for processing all matrix elements sequentially
     * without concern for their row/column positions. The stream supports all
     * standard ByteStream operations including sum, average, filter, map, etc.</p>
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does not
     * snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
     *
     * <p>Calling {@code toArray()} or {@code toByteList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.
     * The boxed {@code toList()} collects values incrementally and does not perform this size check.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * matrix.rowMajorStream().toArray();    // returns [1, 2, 3, 4]
     * matrix.rowMajorStream().sum();        // returns 10
     *
     * ByteMatrix.empty().rowMajorStream().count();              // returns 0 (empty stream)
     * ByteMatrix.wrap(new byte[][] {{7}}).rowMajorStream().sum(); // returns 7 (single element)
     * }</pre>
     *
     * @return a ByteStream of all elements in row-major order, or an empty stream if the matrix is empty
     */
    @Override
    public ByteStream rowMajorStream() {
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
     * <p>Calling {@code toArray()} or {@code toByteList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.
     * The boxed {@code toList()} collects values incrementally and does not perform this size check.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}, {5, 6}});
     * matrix.rowMajorStream(1, 3).toArray(); // returns [3, 4, 5, 6]
     * matrix.rowMajorStream(0, 2).toArray(); // returns [1, 2, 3, 4]
     *
     * matrix.rowMajorStream(1, 1).count();  // returns 0 (empty range)
     * matrix.rowMajorStream(0, 5);          // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @return a ByteStream of elements from the specified row range, or an empty stream if the range or matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount}, or {@code fromRowIndex > toRowIndex}
     */
    @Override
    public ByteStream rowMajorStream(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex || isEmpty()) {
            return ByteStream.empty();
        }

        return rowMajorStream(a, columnCount, fromRowIndex, toRowIndex);
    }

    /**
     * Creates a live row-major {@link ByteStream} without capturing the enclosing matrix instance.
     *
     * @param backingRows the matrix backing rows
     * @param columnCount the positive column count
     * @param fromRowIndex the validated inclusive starting row index
     * @param toRowIndex the validated exclusive ending row index
     * @return a row-major stream over {@code backingRows[fromRowIndex..toRowIndex)}
     */
    private static ByteStream rowMajorStream(final byte[][] backingRows, final int columnCount, final int fromRowIndex, final int toRowIndex) {
        return ByteStream.of(new RowsBackedByteIterator(backingRows) {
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
            public byte nextByte() throws NoSuchElementException {
                if (i >= toRowIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final byte result = rows[i][j++];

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
             * {@inheritDoc}
             *
             * @throws IllegalStateException if the number of remaining elements exceeds {@link Integer#MAX_VALUE};
             *         no elements are consumed
             */
            @Override
            public byte[] toArray() throws IllegalStateException {
                // count() is terminal and consumes the iterator, so sizing must not call it.
                final int len = toArrayLength((long) (toRowIndex - i) * columnCount - j);
                final byte[] result = len == 0 ? new byte[0] : copyRowMajor(rows, i, j, len);
                i = toRowIndex;
                j = 0;
                rows = null;
                return result;
            }

            @Override
            public ByteList toList() {
                return ByteList.of(toArray());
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
     * <p>Calling {@code toArray()} or {@code toByteList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.
     * The boxed {@code toList()} collects values incrementally and does not perform this size check.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * matrix.columnMajorStream().toArray();      // returns [1, 3, 2, 4] (column-major)
     * matrix.columnMajorStream().sum();          // returns 10
     *
     * ByteMatrix.empty().columnMajorStream().count();              // returns 0 (empty stream)
     * ByteMatrix.wrap(new byte[][] {{7}}).columnMajorStream().sum(); // returns 7 (single element)
     * }</pre>
     *
     * @return a ByteStream of all elements in column-major order, or an empty stream if the matrix is empty
     */
    @Override
    public ByteStream columnMajorStream() {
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
     * <p>Calling {@code toArray()} or {@code toByteList()} directly on this stream throws
     * {@link IllegalStateException} if more than {@link Integer#MAX_VALUE} elements remain.
     * The boxed {@code toList()} collects values incrementally and does not perform this size check.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.columnMajorStream(1, 3).toArray();  // returns [2, 5, 3, 6]
     * matrix.columnMajorStream(0, 2).toArray();  // returns [1, 4, 2, 5]
     *
     * matrix.columnMajorStream(1, 1).count();    // returns 0 (empty range)
     * matrix.columnMajorStream(0, 5);            // throws IndexOutOfBoundsException (toColumnIndex > columnCount)
     * }</pre>
     *
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @return a ByteStream of elements from the specified column range in column-major order,
     *         or an empty stream if the range or matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
     */
    @Override
    public ByteStream columnMajorStream(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex || isEmpty()) {
            return ByteStream.empty();
        }

        return columnMajorStream(a, rowCount, fromColumnIndex, toColumnIndex);
    }

    /**
     * Creates a live column-major {@link ByteStream} without capturing the enclosing matrix instance.
     *
     * @param backingRows the matrix backing rows
     * @param rowCount the positive row count
     * @param fromColumnIndex the validated inclusive starting column index
     * @param toColumnIndex the validated exclusive ending column index
     * @return a column-major stream over columns {@code [fromColumnIndex, toColumnIndex)}
     */
    private static ByteStream columnMajorStream(final byte[][] backingRows, final int rowCount, final int fromColumnIndex, final int toColumnIndex) {
        return ByteStream.of(new RowsBackedByteIterator(backingRows) {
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
            public byte nextByte() throws NoSuchElementException {
                if (j >= toColumnIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final byte result = rows[i++][j];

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
             * {@inheritDoc}
             *
             * @throws IllegalStateException if the number of remaining elements exceeds {@link Integer#MAX_VALUE};
             *         no elements are consumed
             */
            @Override
            public byte[] toArray() throws IllegalStateException {
                // count() is terminal and consumes the iterator, so sizing must not call it.
                final int len = toArrayLength((long) (toColumnIndex - j) * rowCount - i);
                final byte[] c = new byte[len];

                if (len == 0) {
                    return c;
                }

                final byte[][] backing = rows;
                int k = 0;
                int colStart = j;

                if (i > 0) {
                    for (int row = i; row < rowCount; row++) {
                        c[k++] = backing[row][colStart];
                    }

                    colStart++;
                }

                final int fullCols = toColumnIndex - colStart;

                if (rowCount == 1) {
                    System.arraycopy(backing[0], colStart, c, k, fullCols);
                } else if (shouldTileTranspose(rowCount, fullCols)) {
                    // Tile columns outer and rows inner with col outer / r inner inside each tile so
                    // writes to c are contiguous (stride 1, avoiding 4K L1D set-conflict thrashing on
                    // power-of-2 rowCounts) while the 32 active source row slices stay L1-resident.
                    for (int c0 = colStart; c0 < toColumnIndex;) {
                        final int cEnd = toColumnIndex - c0 > TRANSPOSE_TILE_SIZE ? c0 + TRANSPOSE_TILE_SIZE : toColumnIndex;

                        for (int r0 = 0; r0 < rowCount;) {
                            final int rEnd = rowCount - r0 > TRANSPOSE_TILE_SIZE ? r0 + TRANSPOSE_TILE_SIZE : rowCount;

                            for (int col = c0; col < cEnd; col++) {
                                int dest = k + (col - c0) * rowCount + r0;

                                for (int r = r0; r < rEnd; r++) {
                                    c[dest++] = backing[r][col];
                                }
                            }

                            r0 = rEnd;
                        }

                        k += (cEnd - c0) * rowCount;
                        c0 = cEnd;
                    }
                } else {
                    for (int col = colStart; col < toColumnIndex; col++) {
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

            @Override
            public ByteList toList() {
                return ByteList.of(toArray());
            }
        });
    }

    /**
     * Returns a stream of ByteStream objects, where each ByteStream represents a complete row.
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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}, {5, 6}});
     * matrix.rowStreams().count();            // returns 3 (one stream per row)
     * matrix.rowStreams()
     *     .mapToInt(row -> row.sum())
     *     .toArray();                         // returns [3, 7, 11]
     *
     * ByteMatrix.empty().rowStreams().count();                   // returns 0 (no rows)
     * ByteMatrix.wrap(new byte[][] {{7, 8}}).rowStreams().count(); // returns 1 (single row)
     * }</pre>
     *
     * @return a Stream of ByteStream objects, one for each row in the matrix,
     *         or an empty stream when there are no rows (an {@code N x 0} matrix still yields one
     *         empty stream per row)
     * @see #rowMajorStream(int, int)
     */
    @Override
    public Stream<ByteStream> rowStreams() {
        return rowStreams(0, rowCount);
    }

    /**
     * Returns a stream of ByteStream objects for a range of rows.
     * Each ByteStream in the result represents a complete row within the specified range.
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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}, {5, 6}});
     * matrix.rowStreams(1, 3).count();        // returns 2 (rows 1 and 2)
     * matrix.rowStreams(0, 2)
     *     .mapToInt(row -> row.max().orElse((byte) 0))
     *     .toArray();                         // returns [2, 4]
     *
     * matrix.rowStreams(1, 1).count();        // returns 0 (empty range)
     * matrix.rowStreams(0, 5);                // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @return a Stream of ByteStream objects for the specified row range,
     *         with empty inner streams when the matrix has no columns (an {@code N x 0} matrix)
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     */
    @Override
    public Stream<ByteStream> rowStreams(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex) {
            return Stream.empty();
        }

        if (columnCount == 0) {
            return emptyInnerStreams(toRowIndex - fromRowIndex, ByteStream::empty);
        }

        return IndexedStreamIterator.stream(a, fromRowIndex, toRowIndex, (rows, index) -> ByteStream.of(rows[index]));
    }

    /**
     * Returns a stream of ByteStream objects, where each ByteStream represents a complete column.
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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
     * matrix.columnStreams().count();         // returns 3 (one stream per column)
     * matrix.columnStreams()
     *     .mapToInt(col -> col.sum())
     *     .toArray();                         // returns [5, 7, 9]
     *
     * ByteMatrix.empty().columnStreams().count();                     // returns 0 (no columns)
     * ByteMatrix.wrap(new byte[][] {{7}, {8}}).columnStreams().count(); // returns 1 (single column)
     * }</pre>
     *
     * @return a Stream of ByteStream objects, one for each column in the matrix,
     *         or an empty stream when there are no columns (a {@code 0 x N} matrix still yields one
     *         empty stream per column)
     * @see #columnMajorStream(int, int)
     */
    @Override
    public Stream<ByteStream> columnStreams() {
        return columnStreams(0, columnCount);
    }

    /**
     * Returns a stream of ByteStream objects for a range of columns.
     * Each ByteStream in the result represents a complete column within the specified range.
     *
     * <p>This method allows for processing a subset of columns
     * while maintaining the ability to work with complete columns as individual streams.</p>
     *
     * <p>Each inner stream reads its column from this matrix as it is consumed, so later cell changes
     * and row swaps are visible.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}});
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
     * @return a Stream of ByteStream objects for the specified column range,
     *         with empty inner streams when the matrix has no rows
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
     */
    @Override
    public Stream<ByteStream> columnStreams(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex) {
            return Stream.empty();
        }

        if (rowCount == 0) {
            return emptyInnerStreams(toColumnIndex - fromColumnIndex, ByteStream::empty);
        }

        return IndexedStreamIterator.stream(a, fromColumnIndex, toColumnIndex, (rows, index) -> lineStream(rows, rows.length, index, 0));
    }

    /**
     * Returns the in-memory byte width of one {@code byte} cell ({@link Byte#BYTES}).
     *
     * @return {@link Byte#BYTES}
     */
    @Override
    int elementBytes() {
        return Byte.BYTES;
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
    int length(final byte[] row) {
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
     * or accumulating). Use {@link #map(Throwables.ByteUnaryOperator)} to create a new matrix,
     * or {@link #updateAll(Throwables.ByteUnaryOperator)} to modify this matrix in place.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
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
     * ByteMatrix.empty().forEach(emptySum::addAndGet);
     * emptySum.get();                                                   // 0 (no elements visited)
     * matrix.forEach((Throwables.ByteConsumer<RuntimeException>) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception that the action may throw
     * @param action the action to be performed for each element; receives each element value
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a matrix element
     * @see #forEach(int, int, int, int, Throwables.ByteConsumer)
     */
    public <E extends Exception> void forEach(final Throwables.ByteConsumer<E> action) throws IllegalArgumentException, E {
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
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
     *
     * java.util.concurrent.atomic.AtomicInteger center = new java.util.concurrent.atomic.AtomicInteger();
     * matrix.forEach(1, 2, 1, 2, center::set);
     * int centerValue = center.get();          // 5 (center element only)
     *
     * java.util.concurrent.atomic.AtomicInteger subSum = new java.util.concurrent.atomic.AtomicInteger();
     * matrix.forEach(0, 2, 1, 3, subSum::addAndGet);
     * int selectedSum = subSum.get();          // 16 (2 + 3 + 5 + 6)
     *
     * matrix.forEach(0, 5, 0, 3, value -> { });                                     // throws IndexOutOfBoundsException (toRowIndex > rowCount)
     * matrix.forEach(0, 2, 0, 2, (Throwables.ByteConsumer<RuntimeException>) null); // throws IllegalArgumentException
     * }</pre>
     *
     * @param <E> the type of exception that the action may throw
     * @param fromRowIndex the starting row index (inclusive, 0-based)
     * @param toRowIndex the ending row index (exclusive)
     * @param fromColumnIndex the starting column index (inclusive, 0-based)
     * @param toColumnIndex the ending column index (exclusive)
     * @param action the action to be performed for each element in the sub-matrix
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount}, or {@code fromRowIndex > toRowIndex},
     *         or if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a matrix element
     */
    public <E extends Exception> void forEach(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex,
            final Throwables.ByteConsumer<E> action) throws IndexOutOfBoundsException, IllegalArgumentException, E {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);
        N.checkArgNotNull(action, cs.action);

        if (fromRowIndex == toRowIndex || fromColumnIndex == toColumnIndex) {
            return;
        }

        if (Matrices.shouldRunInParallel(this, ((long) (toRowIndex - fromRowIndex)) * (toColumnIndex - fromColumnIndex))) {
            Matrices.forEachCallbackBlock(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, Byte.BYTES, 1, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final byte[] currentRow = a[i];

                    for (int j = fromCol; j < toCol; j++) {
                        action.accept(currentRow[j]);
                    }
                }
            });
        } else {
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                final byte[] currentRow = a[i];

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
     * Returns a hash code value for this matrix.
     * The hash code is computed from the deep contents of the internal two-dimensional array. A matrix
     * with no rows but some columns has no contents to hash, so its column count participates instead, keeping
     * {@code 0 x 3} and {@code 0 x 5} -- which {@code equals} distinguishes -- apart.
     * Matrices with the same dimensions and element values will have equal hash codes,
     * consistent with the {@link #equals(Object)} method.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix1 = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * ByteMatrix matrix2 = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * boolean sameHash = matrix1.hashCode() == matrix2.hashCode(); // true (equal content)
     *
     * ByteMatrix different = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 5}});
     * boolean sameHashForDifferentContent = matrix1.hashCode() == different.hashCode(); // false for these values
     * ByteMatrix.empty().hashCode();                                                    // returns a stable hash for the empty matrix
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

        for (final byte[] row : a) {
            result = 31 * result + java.util.Arrays.hashCode(row);
        }

        return result;
    }

    /**
     * Compares this matrix to the specified object for equality.
     * Returns {@code true} if the given object is also a {@code ByteMatrix} with the same dimensions
     * and all corresponding elements are equal. Returns {@code false} for any other type
     * (including primitive matrices of different element types).
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix m1 = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * ByteMatrix m2 = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * m1.equals(m2);                          // returns true (same shape and elements)
     *
     * ByteMatrix m3 = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 5}});
     * m1.equals(m3);                          // returns false (different element)
     * m1.equals(null);                        // returns false
     * m1.equals("not a matrix");              // returns false (different type)
     * }</pre>
     *
     * @param obj the object to compare with; may be {@code null}
     * @return {@code true} if {@code obj} is a {@code ByteMatrix} with identical shape and elements,
     *         {@code false} otherwise
     */
    @Override
    public boolean equals(final Object obj) {
        if (this == obj) {
            return true;
        }

        if (obj instanceof final ByteMatrix another) {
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
     * elements separated by commas and spaces. Any zero-row matrix (including both {@code 0 x 0}
     * and {@code 0 x N} matrices) renders as {@code "[]"}, whereas an {@code N x 0} matrix renders
     * its {@code N} empty rows (for example {@code "[[], []]"} for {@code 2 x 0}).
     *
     * <p>The format is suitable for debugging and logging. For pretty-printed output
     * with each row on a separate line, use {@link #println()} instead.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix matrix = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * matrix.toString();                      // returns "[[1, 2], [3, 4]]"
     *
     * ByteMatrix single = ByteMatrix.wrap(new byte[][] {{7}});
     * single.toString();                     // returns "[[7]]"
     * ByteMatrix.empty().toString();         // returns "[]"
     * }</pre>
     *
     * @return a string representation of this matrix in two-dimensional array format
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
    private abstract static class RowsBackedByteIterator extends ByteIteratorEx {
        /** The backing rows, or {@code null} once the iterator no longer needs them. */
        byte[][] rows;

        RowsBackedByteIterator(final byte[][] rows) {
            this.rows = rows;
        }
    }
}
