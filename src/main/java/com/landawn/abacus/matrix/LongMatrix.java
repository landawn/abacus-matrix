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
import java.util.random.RandomGenerator;

import com.landawn.abacus.util.Array;
import com.landawn.abacus.util.Arrays;
import com.landawn.abacus.util.InternalUtil;
import com.landawn.abacus.util.LongList;
import com.landawn.abacus.util.N;
import com.landawn.abacus.util.Objectory;
import com.landawn.abacus.util.Sheet.Point;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.u.OptionalLong;
import com.landawn.abacus.util.stream.LongIteratorEx;
import com.landawn.abacus.util.stream.LongStream;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

/**
 * Matrix implementation backed by a rectangular {@code long[][]}.
 *
 * <p>This type specializes {@link AbstractMatrix} for {@code long} values while keeping the data in a
 * validated backing array. The constructor and {@link #wrap(long[]...)} copy the outer array but share
 * its row arrays. {@link #copyOf(long[]...)}, conversions, and mapping operations do not share mutable cell
 * storage with a non-empty source; primitive-matrix operations producing a {@code 0 x 0} matrix return the
 * target type's shared empty singleton (whereas {@link #boxed()} and
 * {@link #mapToObj(Throwables.LongFunction, Class)} allocate a typed {@code 0 x 0} {@link Matrix}), while
 * {@code 0 x N} and {@code N x 0} results keep their shape.</p>
 *
 * <p>Cells introduced by growth or reshaping default to {@code 0L} unless an overload accepts an
 * explicit fill value. Arithmetic operations (e.g. {@link #add(LongMatrix)}, {@link #subtract(LongMatrix)},
 * {@link #matrixMultiply(LongMatrix)}) follow standard Java {@code long} semantics: overflow silently wraps
 * around modulo 2<sup>64</sup>. Use the corresponding {@code *Exact} methods to report overflow.</p>
 *
 * <p><b>Aggregations:</b> this class does not provide dedicated reduction methods such as
 * {@code sum()}, {@code min()}, {@code max()} or {@code average()}. Compute such aggregations
 * through the streaming API instead &mdash; for example {@code rowMajorStream().sum()} over all
 * elements, or {@code rowStreams()} / {@code columnStreams()} for per-row or per-column reductions.
 * Like {@link #add(LongMatrix)}, {@code LongStream.sum()} does not detect overflow: a total outside
 * the {@code long} range wraps around silently.</p>
 *
 * @see IntMatrix
 * @see DoubleMatrix
 * @see FloatMatrix
 * @see ShortMatrix
 * @see ByteMatrix
 * @see CharMatrix
 * @see BooleanMatrix
 * @see Matrix
 * @see AbstractMatrix
 * @see Matrices
 */
public final class LongMatrix extends AbstractMatrix<long[], LongList, LongStream, Stream<LongStream>, LongMatrix> {

    /** The shared {@code 0 x 0} long matrix returned by {@link #empty()} and factories producing a {@code 0 x 0} result. */
    private static final LongMatrix EMPTY_LONG_MATRIX = new LongMatrix(new long[0][0]);

    /**
     * Constructs a {@code LongMatrix} backed by the supplied two-dimensional array.
     *
     * <p><b>&#9888;&#65039; Shared rows:</b> The outer array is copied, but its row arrays are shared.
     * Mutating a row element through either view is visible through the other; replacing a row in the
     * caller's outer array is not. Call {@link #copy()} for independently owned rows.</p>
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
     * @param a the two-dimensional long array to wrap, must not be {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row of {@code a} is {@code null}, or if the rows have
     *         different lengths (i.e. the array is not rectangular), or if two positions reference the same row array
     */
    public LongMatrix(final long[][] a) throws IllegalArgumentException {
        super(N.checkArgNotNull(a, cs.a), long.class);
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
        super(N.checkArgNotNull(a, cs.a), long.class, columnCount);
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
        super(N.checkArgNotNull(a, cs.a), long.class, columnCount, rowsAreKnownDistinct);
    }

    /**
     * Canonicalises a derived result: a genuinely {@code 0 x 0} result becomes the shared empty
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

    /**
     * Returns the shared empty {@code 0x0} matrix instance.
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
     * @return the shared empty {@code LongMatrix} singleton
     */
    public static LongMatrix empty() {
        return EMPTY_LONG_MATRIX;
    }

    /**
     * Wraps the supplied two-dimensional long array as {@code LongMatrix}.
     *
     * <p><b>&#9888;&#65039; Shared rows:</b> For a non-empty input, the outer array is copied while its
     * row arrays remain shared. Cell changes are visible in both directions, but later row replacement
     * in the caller's outer array is not. A zero-row input is canonicalized to the shared empty matrix.</p>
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
     * @param a the two-dimensional long array to wrap, or empty for an empty matrix; must not be {@code null}
     * @return a new {@code LongMatrix} sharing {@code a}'s rows, or the shared empty matrix if {@code a} has no rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row of {@code a} is {@code null}, or if the rows have
     *         different lengths (i.e. the array is not rectangular), or if two positions reference the same row array
     * @see #copyOf(long[]...)
     */
    public static LongMatrix wrap(final long[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);
        return a.length == 0 ? EMPTY_LONG_MATRIX : new LongMatrix(a);
    }

    /**
     * Creates a {@code LongMatrix} from the supplied two-dimensional array.
     *
     * <p>For a non-empty input, unlike {@link #wrap(long[]...)}, which copies the outer array but shares the caller's rows, this factory clones
     * every row and stores those clones in a newly allocated outer array. Subsequent modifications to {@code a} (or its rows)
     * are therefore <b>not</b> visible through the returned matrix, and vice versa. A zero-row input is canonicalized to the
     * shared empty matrix, so the identity of the supplied outer array is not retained.</p>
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
     * <p>Because every row is cloned, an input that repeats the same row array is accepted here,
     * while {@code wrap(...)} would reject it.</p>
     *
     * @param a the two-dimensional long array to copy, or empty for an empty matrix; must not be {@code null}
     * @return a new {@code LongMatrix} backed by a deep copy of {@code a}, or the shared empty matrix if {@code a} has no rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if any row of {@code a} is {@code null}, or if the rows have
     *         different lengths (i.e. the array is not rectangular)
     * @see #wrap(long[]...)
     * @see #copy()
     */
    public static LongMatrix copyOf(final long[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_LONG_MATRIX;
        }

        // Snapshot the outer array so concurrent writes to the caller's array cannot bypass validation
        // or swap a validated row before it is cloned.
        final long[][] rows = a.clone();
        final long[] firstRow = rows[0];
        N.checkArgument(firstRow != null, "Row 0 cannot be null");
        final int columnCount = firstRow.length;
        final int rowCount = rows.length;

        for (int i = 1; i < rowCount; i++) {
            final long[] row = rows[i];

            if (row == null) {
                throw new IllegalArgumentException("Row " + i + " cannot be null");
            }

            if (row.length != columnCount) {
                throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, columnCount, i, row.length));
            }
        }

        if (columnCount == 0) {
            for (int i = 0; i < rowCount; i++) {
                rows[i] = new long[0];
            }

            return wrapResult(rows, 0);
        }

        for (int i = 0; i < rowCount; i++) {
            rows[i] = rows[i].clone();
        }

        return wrapResult(rows, columnCount);
    }

    /**
     * Creates a {@code LongMatrix} from a two-dimensional {@code int} array by widening each
     * {@code int} to {@code long} (the conversion preserves the exact numeric value, with no data loss).
     *
     * <p>All rows must have the same length as the first row (rectangular array required). The
     * returned matrix owns a freshly-allocated backing array; modifications to {@code a} after
     * construction do not affect it.</p>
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
     * @param a the two-dimensional int array to convert, or empty for an empty matrix; must not be {@code null}
     * @return a new {@code LongMatrix} with the widened values, or the shared empty matrix if {@code a} has no rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if the first row is {@code null}, or if any other row is {@code null}
     *         or has a length different from the first row
     * @see IntMatrix#toLongMatrix()
     */
    public static LongMatrix from(final int[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_LONG_MATRIX;
        }

        // Snapshot the outer array so concurrent writes to the caller's array cannot swap rows
        // between validation and widening.
        final int[][] rows = a.clone();
        final int[] firstRow = rows[0];
        N.checkArgument(firstRow != null, "Row 0 cannot be null");

        final int columnCount = firstRow.length;
        final int rowCount = rows.length;

        for (int i = 1; i < rowCount; i++) {
            final int[] row = rows[i];

            if (row == null) {
                throw new IllegalArgumentException("Row " + i + " cannot be null");
            }

            if (row.length != columnCount) {
                throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, columnCount, i, row.length));
            }
        }

        if (columnCount == 0) {
            return new LongMatrix(new long[rowCount][0], 0, true);
        }

        final long[][] result = new long[rowCount][columnCount];

        for (int i = 0; i < rowCount; i++) {
            final int[] sourceRow = rows[i];
            final long[] targetRow = result[i];

            for (int j = 0; j < columnCount; j++) {
                targetRow[j] = sourceRow[j]; // NOSONAR
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Creates a {@code LongMatrix} from a two-dimensional {@code char} array by widening each
     * {@code char} to {@code long} using its unsigned 16-bit numeric value (for example {@code 'A'} becomes {@code 65L}).
     *
     * <p>All rows must have the same length as the first row (rectangular array required). The
     * returned matrix owns a freshly-allocated backing array; modifications to {@code a} after
     * construction do not affect it.</p>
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
     * @param a the two-dimensional char array to convert, or empty for an empty matrix; must not be {@code null}
     * @return a new {@code LongMatrix} with the widened values, or the shared empty matrix if {@code a} has no rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if the first row is {@code null}, or if any other row is {@code null}
     *         or has a length different from the first row
     * @see CharMatrix#toLongMatrix()
     */
    public static LongMatrix from(final char[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_LONG_MATRIX;
        }

        // Snapshot the outer array so concurrent writes to the caller's array cannot swap rows
        // between validation and widening.
        final char[][] rows = a.clone();
        final char[] firstRow = rows[0];
        N.checkArgument(firstRow != null, "Row 0 cannot be null");

        final int columnCount = firstRow.length;
        final int rowCount = rows.length;

        for (int i = 1; i < rowCount; i++) {
            final char[] row = rows[i];

            if (row == null) {
                throw new IllegalArgumentException("Row " + i + " cannot be null");
            }

            if (row.length != columnCount) {
                throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, columnCount, i, row.length));
            }
        }

        if (columnCount == 0) {
            return new LongMatrix(new long[rowCount][0], 0, true);
        }

        final long[][] result = new long[rowCount][columnCount];

        for (int i = 0; i < rowCount; i++) {
            final char[] sourceRow = rows[i];
            final long[] targetRow = result[i];

            for (int j = 0; j < columnCount; j++) {
                targetRow[j] = sourceRow[j]; // NOSONAR
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Creates a {@code LongMatrix} from a two-dimensional {@code byte} array by sign-extending each
     * {@code byte} to {@code long} (negative bytes therefore yield negative longs).
     *
     * <p>All rows must have the same length as the first row (rectangular array required). The
     * returned matrix owns a freshly-allocated backing array; modifications to {@code a} after
     * construction do not affect it.</p>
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
     * @param a the two-dimensional byte array to convert, or empty for an empty matrix; must not be {@code null}
     * @return a new {@code LongMatrix} with the widened values, or the shared empty matrix if {@code a} has no rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if the first row is {@code null}, or if any other row is {@code null}
     *         or has a length different from the first row
     * @see ByteMatrix#toLongMatrix()
     */
    public static LongMatrix from(final byte[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_LONG_MATRIX;
        }

        // Snapshot the outer array so concurrent writes to the caller's array cannot swap rows
        // between validation and widening.
        final byte[][] rows = a.clone();
        final byte[] firstRow = rows[0];
        N.checkArgument(firstRow != null, "Row 0 cannot be null");

        final int columnCount = firstRow.length;
        final int rowCount = rows.length;

        for (int i = 1; i < rowCount; i++) {
            final byte[] row = rows[i];

            if (row == null) {
                throw new IllegalArgumentException("Row " + i + " cannot be null");
            }

            if (row.length != columnCount) {
                throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, columnCount, i, row.length));
            }
        }

        if (columnCount == 0) {
            return new LongMatrix(new long[rowCount][0], 0, true);
        }

        final long[][] result = new long[rowCount][columnCount];

        for (int i = 0; i < rowCount; i++) {
            final byte[] sourceRow = rows[i];
            final long[] targetRow = result[i];

            for (int j = 0; j < columnCount; j++) {
                targetRow[j] = sourceRow[j]; // NOSONAR
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Creates a {@code LongMatrix} from a two-dimensional {@code short} array by sign-extending each
     * {@code short} to {@code long} (negative shorts therefore yield negative longs).
     *
     * <p>All rows must have the same length as the first row (rectangular array required). The
     * returned matrix owns a freshly-allocated backing array; modifications to {@code a} after
     * construction do not affect it.</p>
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
     * @param a the two-dimensional short array to convert, or empty for an empty matrix; must not be {@code null}
     * @return a new {@code LongMatrix} with the widened values, or the shared empty matrix if {@code a} has no rows ({@code a.length == 0})
     * @throws IllegalArgumentException if {@code a} is {@code null}, if the first row is {@code null}, or if any other row is {@code null}
     *         or has a length different from the first row
     * @see ShortMatrix#toLongMatrix()
     */
    public static LongMatrix from(final short[]... a) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);

        if (a.length == 0) {
            return EMPTY_LONG_MATRIX;
        }

        // Snapshot the outer array so concurrent writes to the caller's array cannot swap rows
        // between validation and widening.
        final short[][] rows = a.clone();
        final short[] firstRow = rows[0];
        N.checkArgument(firstRow != null, "Row 0 cannot be null");

        final int columnCount = firstRow.length;
        final int rowCount = rows.length;

        for (int i = 1; i < rowCount; i++) {
            final short[] row = rows[i];

            if (row == null) {
                throw new IllegalArgumentException("Row " + i + " cannot be null");
            }

            if (row.length != columnCount) {
                throw new IllegalArgumentException(formatMsg(MSG_NOT_RECTANGULAR, columnCount, i, row.length));
            }
        }

        if (columnCount == 0) {
            return new LongMatrix(new long[rowCount][0], 0, true);
        }

        final long[][] result = new long[rowCount][columnCount];

        for (int i = 0; i < rowCount; i++) {
            final short[] sourceRow = rows[i];
            final long[] targetRow = result[i];

            for (int j = 0; j < columnCount; j++) {
                targetRow[j] = sourceRow[j]; // NOSONAR
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Creates a new {@code 1 x columnCount} matrix filled with pseudo-random {@code long} values
     * drawn uniformly from the entire {@code long} range from left to right (row-major order).
     * When {@code columnCount} is {@code 0}, the default generator is not invoked.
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
     * @param columnCount the number of columns in the new matrix; must be {@code >= 0}
     * @return a new {@code LongMatrix} of dimensions {@code 1 x columnCount} filled with random values
     * @throws IllegalArgumentException if {@code columnCount} is negative
     * @see #randomRow(int, RandomGenerator)
     * @see #random(int, int)
     */
    public static LongMatrix randomRow(final int columnCount) throws IllegalArgumentException {
        return randomRow(columnCount, defaultRandomGenerator());
    }

    /**
     * Creates a {@code 1 x columnCount} matrix using the caller-supplied random source, drawing values
     * from left to right (row-major order). Supplying the source makes generation reproducible when it
     * has a fixed seed. When {@code columnCount} is {@code 0}, the generator is not invoked.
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
     * @param columnCount the number of columns; must be non-negative
     * @param randomGenerator the random source; must not be {@code null}
     * @return a new {@code 1 x columnCount} matrix
     * @throws IllegalArgumentException if {@code columnCount} is negative, or if {@code randomGenerator} is {@code null}
     * @throws RuntimeException if {@code randomGenerator} throws while generating a matrix element
     * @see #randomRow(int)
     * @see #random(int, int, RandomGenerator)
     */
    public static LongMatrix randomRow(final int columnCount, final RandomGenerator randomGenerator) throws IllegalArgumentException, RuntimeException {
        return random(1, columnCount, randomGenerator);
    }

    /**
     * Creates a new matrix of the specified dimensions filled with pseudo-random {@code long} values
     * drawn uniformly from the entire {@code long} range in row-major order.
     * When either dimension is {@code 0} (zero elements), the default generator is not invoked.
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
     * @param rowCount the number of rows in the new matrix; must be {@code >= 0}
     * @param columnCount the number of columns in the new matrix; must be {@code >= 0}
     * @return a new {@code LongMatrix} with the requested shape (preserving {@code 0 x columnCount}
     *         and {@code rowCount x 0} shapes), or the shared {@link #empty()} singleton when both dimensions are zero
     * @throws IllegalArgumentException if {@code rowCount} or {@code columnCount} is negative
     * @see #random(int, int, RandomGenerator)
     * @see #randomRow(int)
     */
    public static LongMatrix random(final int rowCount, final int columnCount) throws IllegalArgumentException {
        return random(rowCount, columnCount, defaultRandomGenerator());
    }

    /**
     * Creates a {@code rowCount x columnCount} matrix using the caller-supplied random source.
     * The source is consumed once per cell in row-major order, so a fixed seed reproduces the matrix.
     * When either dimension is {@code 0} (zero elements), the generator is not invoked.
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
     * @param rowCount the number of rows; must be non-negative
     * @param columnCount the number of columns; must be non-negative
     * @param randomGenerator the random source; must not be {@code null}
     * @return a new matrix with the requested shape (including {@code 0 x columnCount} and {@code rowCount x 0}),
     *         or the shared {@link #empty()} singleton when both dimensions are zero
     * @throws IllegalArgumentException if {@code rowCount} or {@code columnCount} is negative, or if {@code randomGenerator} is {@code null}
     * @throws RuntimeException if {@code randomGenerator} throws while generating a matrix element
     * @see #random(int, int)
     * @see #randomRow(int, RandomGenerator)
     */
    public static LongMatrix random(final int rowCount, final int columnCount, final RandomGenerator randomGenerator)
            throws IllegalArgumentException, RuntimeException {
        N.checkArgument(rowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.rowCount, rowCount);
        N.checkArgument(columnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.columnCount, columnCount);
        N.checkArgNotNull(randomGenerator, cs.randomGenerator);

        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        final long[][] a = new long[rowCount][columnCount];

        if (columnCount > 0) {
            for (final long[] ea : a) {
                for (int i = 0; i < columnCount; i++) {
                    ea[i] = randomGenerator.nextLong();
                }
            }
        }

        return wrapResult(a, columnCount);
    }

    /**
     * Creates a 1-row {@code LongMatrix} containing the half-open range
     * {@code [startInclusive, endExclusive)} with step {@code 1}.
     * If {@code startInclusive >= endExclusive}, a {@code 1x0} matrix is returned.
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
     * @return a new {@code 1xn} {@code LongMatrix} where {@code n} is the mathematical count
     *         {@code max(0, endExclusive - startInclusive)} (without 64-bit {@code long} wrap-around)
     * @throws IllegalArgumentException if the resulting range would contain more than {@code Integer.MAX_VALUE} elements
     */
    public static LongMatrix range(final long startInclusive, final long endExclusive) throws IllegalArgumentException {
        final long[] row = ownedRangeRow(Array.range(startInclusive, endExclusive));
        return wrapResult(new long[][] { row }, row.length);
    }

    /**
     * Creates a 1-row {@code LongMatrix} containing the half-open range
     * {@code [startInclusive, endExclusive)} stepped by {@code step}.
     * The step size can be positive (for ascending sequences) or negative (for descending sequences).
     * If the step direction does not advance from {@code startInclusive} toward {@code endExclusive},
     * a {@code 1x0} matrix is returned.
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
     * @param step the step size (must not be zero; positive for ascending, negative for descending)
     * @return a new {@code 1xn} {@code LongMatrix} of values from {@code startInclusive} stepped by {@code step}
     * @throws IllegalArgumentException if {@code step} is zero, or if the resulting range would contain more than {@code Integer.MAX_VALUE} elements
     */
    public static LongMatrix range(final long startInclusive, final long endExclusive, final long step) throws IllegalArgumentException {
        N.checkArgument(step != 0, "Parameter '{}' cannot be zero", cs.step);
        final long[] row = ownedRangeRow(Array.range(startInclusive, endExclusive, step));
        return wrapResult(new long[][] { row }, row.length);
    }

    /**
     * Creates a 1-row {@code LongMatrix} containing the closed range
     * {@code [startInclusive, endInclusive]} with step {@code 1}.
     * Unlike {@link #range(long, long)} this includes {@code endInclusive}.
     * If {@code startInclusive > endInclusive}, a {@code 1x0} matrix is returned.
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
     * @return a new {@code 1xn} {@code LongMatrix} where {@code n} is the mathematical count
     *         {@code max(0, endInclusive - startInclusive + 1)} (without 64-bit {@code long} wrap-around)
     * @throws IllegalArgumentException if the resulting range would contain more than {@code Integer.MAX_VALUE} elements
     */
    public static LongMatrix rangeClosed(final long startInclusive, final long endInclusive) throws IllegalArgumentException {
        final long[] row = ownedRangeRow(Array.rangeClosed(startInclusive, endInclusive));
        return wrapResult(new long[][] { row }, row.length);
    }

    /**
     * Creates a 1-row {@code LongMatrix} containing the closed range
     * {@code [startInclusive, endInclusive]} stepped by {@code step}.
     * The step size can be positive (for ascending sequences) or negative (for descending sequences).
     * {@code endInclusive} is included only if it is reachable from {@code startInclusive} via {@code step};
     * otherwise the last element is the reachable value nearest to {@code endInclusive} without stepping past it.
     * Equal endpoints produce a {@code 1x1} matrix containing that endpoint for any nonzero step.
     * If the endpoints differ and the step direction does not advance toward {@code endInclusive},
     * a {@code 1x0} matrix is returned.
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
     * @param endInclusive the ending value (inclusive, if reachable by stepping)
     * @param step the step size (must not be zero; positive for ascending, negative for descending)
     * @return a new {@code 1xn} {@code LongMatrix} of values from {@code startInclusive} stepped by {@code step}
     * @throws IllegalArgumentException if {@code step} is zero, or if the resulting range would contain more than {@code Integer.MAX_VALUE} elements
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
     * Creates a square matrix from the specified main diagonal elements (upper-left to lower-right).
     * All other elements are set to zero.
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
     * @param mainDiagonal the array of main-diagonal elements; must not be {@code null}, but may be empty
     * @return a new {@code n x n} {@code LongMatrix} (where {@code n = mainDiagonal.length}) with
     *         the supplied values on the main diagonal and {@code 0L} elsewhere; the shared empty
     *         matrix if {@code mainDiagonal} is empty
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null}
     * @see #ofAntiDiagonal(long[])
     * @see #ofDiagonals(long[], long[])
     */
    public static LongMatrix ofMainDiagonal(final long[] mainDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(mainDiagonal, cs.mainDiagonal);

        return ofDiagonals(mainDiagonal, null);
    }

    /**
     * Creates a square matrix from the specified anti-diagonal elements (upper-right to lower-left).
     * All other elements are set to zero.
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
     * @param antiDiagonal the array of anti-diagonal elements; must not be {@code null}, but may be empty
     * @return a new {@code n x n} {@code LongMatrix} (where {@code n = antiDiagonal.length}) with
     *         the supplied values on the anti-diagonal and {@code 0L} elsewhere; the shared empty
     *         matrix if {@code antiDiagonal} is empty
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null}
     * @see #ofMainDiagonal(long[])
     * @see #ofDiagonals(long[], long[])
     */
    public static LongMatrix ofAntiDiagonal(final long[] antiDiagonal) throws IllegalArgumentException {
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
     * @param mainDiagonal the array of main-diagonal elements; may be {@code null} if {@code antiDiagonal} is non-{@code null};
     *        may be empty
     * @param antiDiagonal the array of anti-diagonal elements; may be {@code null} if {@code mainDiagonal} is non-{@code null};
     *        may be empty
     * @return a square matrix with the specified diagonals, or an empty matrix when both supplied diagonals are empty or one is {@code null} and the other is empty
     * @throws IllegalArgumentException if both {@code mainDiagonal} and {@code antiDiagonal} are {@code null}, or if both arrays are non-empty and have different lengths
     * @see #ofMainDiagonal(long[])
     * @see #ofAntiDiagonal(long[])
     */
    public static LongMatrix ofDiagonals(final long[] mainDiagonal, final long[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgument(mainDiagonal != null || antiDiagonal != null, "Both '{}' and '{}' cannot be null", cs.mainDiagonal, cs.antiDiagonal);

        final boolean hasMain = N.notEmpty(mainDiagonal);
        final boolean hasAnti = N.notEmpty(antiDiagonal);

        N.checkArgument(!hasMain || !hasAnti || mainDiagonal.length == antiDiagonal.length,
                "The lengths of 'mainDiagonal' and 'antiDiagonal' must be the same: mainDiagonal length={}, antiDiagonal length={}", N.len(mainDiagonal),
                N.len(antiDiagonal));

        final int len = hasMain ? mainDiagonal.length : (hasAnti ? antiDiagonal.length : 0);

        if (len == 0) {
            return EMPTY_LONG_MATRIX;
        }

        final long[][] result = new long[len][len];

        if (hasMain && hasAnti) {
            // Write anti-diagonal first so mainDiagonal wins at the center cell when len is odd.
            for (int i = 0, j = len - 1; i < len; i++, j--) {
                final long[] row = result[i];
                row[j] = antiDiagonal[i];
                row[i] = mainDiagonal[i];
            }
        } else if (hasMain) {
            for (int i = 0; i < len; i++) {
                result[i][i] = mainDiagonal[i]; // NOSONAR
            }
        } else {
            for (int i = 0, j = len - 1; i < len; i++, j--) {
                result[i][j] = antiDiagonal[i];
            }
        }

        return wrapResult(result, len);
    }

    /**
     * Converts a boxed {@link Matrix Matrix&lt;Long&gt;} to a primitive {@code LongMatrix}.
     * {@code null} elements in the source are converted to {@code 0L}.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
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
     * @param x the boxed {@code Long} matrix to convert; must not be {@code null}
     * @return a new {@code LongMatrix} with primitive long values and the same shape as {@code x},
     *         or the shared {@link #empty()} instance if {@code x} is {@code 0 x 0}
     * @throws IllegalArgumentException if {@code x} is {@code null}
     * @see #boxed()
     */
    public static LongMatrix unbox(final Matrix<Long> x) throws IllegalArgumentException {
        N.checkArgNotNull(x, cs.x);

        final int rowCount = x.rowCount;
        final int columnCount = x.columnCount;

        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        final long[][] result = new long[rowCount][columnCount];

        if (x.isEmpty()) {
            return wrapResult(result, columnCount);
        }

        // Read backing storage via wildcard Matrix<?> so an Object[][]-backed Matrix<Long> never fails checkcast.
        final Object[][] src = ((Matrix<?>) x).a;

        if (Matrices.shouldRunInParallel(x, x.elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final Object[] srcRow = src[i];
                    final long[] dstRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        final Long value = (Long) srcRow[j];
                        dstRow[j] = value == null ? 0L : value;
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final Object[] srcRow = src[i];
                final long[] dstRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    final Long value = (Long) srcRow[j];
                    dstRow[j] = value == null ? 0L : value;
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
     * @return the element at position {@code (rowIndex, columnIndex)}
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public long get(final int rowIndex, final int columnIndex) throws ArrayIndexOutOfBoundsException {
        return a[rowIndex][columnIndex];
    }

    /**
     * Returns the element at the specified point.
     * This is a convenience method that accepts a Point object instead of separate row and column indices.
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
     * @param point the point containing row and column indices (must not be {@code null})
     * @return the long element at the specified point
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)},
     *         or {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #get(int, int)
     */
    public long get(final Point point) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        return a[point.rowIndex()][point.columnIndex()];
    }

    /**
     * Sets the element at the specified row and column indices.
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
     * @param value the value to set
     * @throws ArrayIndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public void set(final int rowIndex, final int columnIndex, final long value) throws ArrayIndexOutOfBoundsException {
        a[rowIndex][columnIndex] = value;
    }

    /**
     * Sets the element at the specified point to the given value.
     * This is a convenience method that accepts a Point object instead of separate row and column indices.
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
     * @param point the point containing row and column indices (must not be {@code null})
     * @param value the new long value to set at the specified point
     * @throws IllegalArgumentException if {@code point} is {@code null}
     * @throws ArrayIndexOutOfBoundsException if {@code point.rowIndex()} is outside {@code [0, rowCount)},
     *         or {@code point.columnIndex()} is outside {@code [0, columnCount)}
     * @see #set(int, int, long)
     */
    public void set(final Point point, final long value) throws IllegalArgumentException, ArrayIndexOutOfBoundsException {
        N.checkArgNotNull(point, cs.point);

        a[point.rowIndex()][point.columnIndex()] = value;
    }

    /**
     * Returns the element directly above the specified position, or an empty {@link OptionalLong}
     * if the position is on the top edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalLong} is returned for the top
     * row instead of an out-of-bounds exception.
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
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalLong} containing the element at position {@code (rowIndex - 1, columnIndex)},
     *         or empty if {@code rowIndex == 0}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalLong valueAbove(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == 0 ? OptionalLong.empty() : OptionalLong.of(a[rowIndex - 1][columnIndex]);
    }

    /**
     * Returns the element directly below the specified position, or an empty {@link OptionalLong}
     * if the position is on the bottom edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalLong} is returned for the
     * bottom row instead of an out-of-bounds exception.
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
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalLong} containing the element at position {@code (rowIndex + 1, columnIndex)},
     *         or empty if {@code rowIndex == rowCount - 1}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalLong valueBelow(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return rowIndex == rowCount - 1 ? OptionalLong.empty() : OptionalLong.of(a[rowIndex + 1][columnIndex]);
    }

    /**
     * Returns the element directly to the left of the specified position, or an empty
     * {@link OptionalLong} if the position is on the leftmost edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalLong} is returned for the
     * leftmost column instead of an out-of-bounds exception.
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
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalLong} containing the element at position {@code (rowIndex, columnIndex - 1)},
     *         or empty if {@code columnIndex == 0}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalLong valueLeft(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == 0 ? OptionalLong.empty() : OptionalLong.of(a[rowIndex][columnIndex - 1]);
    }

    /**
     * Returns the element directly to the right of the specified position, or an empty
     * {@link OptionalLong} if the position is on the rightmost edge of the matrix.
     * This method provides safe edge handling: an empty {@code OptionalLong} is returned for the
     * rightmost column instead of an out-of-bounds exception.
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
     * @param rowIndex the row index of the reference cell (0-based)
     * @param columnIndex the column index of the reference cell (0-based)
     * @return an {@link OptionalLong} containing the element at position {@code (rowIndex, columnIndex + 1)},
     *         or empty if {@code columnIndex == columnCount - 1}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount},
     *         or {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     */
    public OptionalLong valueRight(final int rowIndex, final int columnIndex) throws IndexOutOfBoundsException {
        checkRowColumnIndex(rowIndex, columnIndex);

        return columnIndex == columnCount - 1 ? OptionalLong.empty() : OptionalLong.of(a[rowIndex][columnIndex + 1]);
    }

    /**
     * Returns the specified row as a live reference to the underlying {@code long[]} storage.
     *
     * <p><b>&#9888;&#65039; Live view:</b> This method returns the internal array, not a copy. Modifications to the
     * returned array will affect the matrix and vice versa. Use {@link #rowCopy(int)} if you need
     * an independent copy.</p>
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
     * @param rowIndex the index of the row to retrieve (0-based)
     * @return the specified row as a direct reference to internal storage
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @see #rowCopy(int)
     */
    @Override
    public long[] rowView(final int rowIndex) throws IndexOutOfBoundsException {
        checkRowIndex(rowIndex);

        return a[rowIndex];
    }

    /**
     * Returns a defensive copy of the specified row as a new {@code long[]}.
     * Changes to the returned array do not affect this matrix and vice versa.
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
     * @param rowIndex the index of the row to retrieve (0-based)
     * @return a new long array of length {@code columnCount} containing the values of the specified row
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
     * Returns a defensive copy of the specified column as a new {@code long[]}.
     *
     * <p>Unlike {@link #rowView(int)}, this method always returns a new array copy since
     * columns are not stored contiguously in memory. Modifications to the returned array
     * will not affect the matrix.</p>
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
     * @param columnIndex the index of the column to retrieve (0-based)
     * @return a new long array of length {@code rowCount} containing the values of the specified column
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
     * Sets the values of the specified row by copying from the provided array.
     * All elements in the row are replaced with values from the provided array.
     *
     * <p>The values from the source array are copied into the matrix row.
     * The source array must have exactly the same length as the number of columns in the matrix.</p>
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
     * @param rowIndex the index of the row to set (0-based)
     * @param row the array of values to copy into the row; must be non-{@code null} and of length {@code columnCount}
     * @throws IndexOutOfBoundsException if {@code rowIndex < 0} or {@code rowIndex >= rowCount}
     * @throws IllegalArgumentException if {@code row} is {@code null} or if {@code row.length != columnCount}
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
     * Sets the values of the specified column by copying from the provided array.
     * All elements in the column are replaced with values from the provided array.
     *
     * <p>The values from the source array are copied into the matrix column.
     * The source array must have exactly the same length as the number of rows in the matrix.</p>
     *
     * <p>If the supplied array is one of this matrix's live backing rows (for example a value returned
     * by {@code rowView(int)}), the values read are still the ones in place when this method was called.</p>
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
     * @param columnIndex the index of the column to set (0-based)
     * @param column the array of values to copy into the column; must be non-{@code null} and of length {@code rowCount}
     * @throws IndexOutOfBoundsException if {@code columnIndex < 0} or {@code columnIndex >= columnCount}
     * @throws IllegalArgumentException if {@code column} is {@code null} or if {@code column.length != rowCount}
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
     * Updates all elements in a row in-place by applying the specified operator to each element.
     * This modifies the matrix directly.
     *
     * <p>The operator is applied to each element in the specified row sequentially
     * from left to right (column {@code 0} to column {@code columnCount - 1}).</p>
     *
     * <p>If the operator throws, updates already completed are retained; this method does not
     * roll them back.</p>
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
     * @throws E if {@code operator} throws while updating an element in the selected row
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
     * Updates all elements in a column in-place by applying the specified operator to each element.
     * This modifies the matrix directly.
     *
     * <p>The operator is applied to each element in the specified column sequentially
     * from top to bottom (row {@code 0} to row {@code rowCount - 1}).</p>
     *
     * <p>If the operator throws, updates already completed are retained; this method does not
     * roll them back.</p>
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
     * @throws E if {@code operator} throws while updating an element in the selected column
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
     * Returns the {@code min(rowCount, columnCount)} main-diagonal elements as an independent array.
     *
     * <p>This method extracts the main diagonal elements at positions (0,0), (1,1), (2,2), etc.
     * The returned array is a copy; modifications to it will not affect the matrix.</p>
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
     * @return a new long array containing a copy of the main diagonal elements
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
     * Sets all {@code min(rowCount, columnCount)} main-diagonal elements.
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
     * @param mainDiagonal the new values; length must equal {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code mainDiagonal} is {@code null} or its length is not
     *         {@code min(rowCount, columnCount)}
     */
    @Override
    public void setMainDiagonal(final long[] mainDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(mainDiagonal, cs.mainDiagonal);
        final int diagonalLength = diagonalLength();
        N.checkArgument(N.len(mainDiagonal) == diagonalLength, MSG_DIAGONAL_LENGTH_MISMATCH, diagonalLength, N.len(mainDiagonal));

        for (int i = 0; i < diagonalLength; i++) {
            a[i][i] = mainDiagonal[i];
        }
    }

    /**
     * Updates all {@code min(rowCount, columnCount)} main-diagonal values.
     *
     * <p>If the operator throws, updates already completed are retained; this method does not
     * roll them back.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.updateMainDiagonal(x -> x * x);
     * matrix.mainDiagonalCopy();              // returns [1, 16]
     * matrix.get(0, 1);                       // returns 2L (off-diagonal unchanged)
     *
     * matrix.updateMainDiagonal(null);       // throws IllegalArgumentException (operator is null)
     * LongMatrix rectangular = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * rectangular.updateMainDiagonal(x -> x + 1); // supported; updates two cells
     * }</pre>
     *
     * @param <E> the type of exception that the operator may throw
     * @param operator the operator to apply to each diagonal element; receives current element value and returns new value
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating a main-diagonal element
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
     * Returns the {@code min(rowCount, columnCount)} anti-diagonal elements, beginning at the
     * upper-right corner, as an independent array.
     *
     * <p>This method extracts the anti-diagonal (secondary diagonal) elements from
     * the top-right corner toward the lower-left, at positions {@code (i, columnCount - 1 - i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.
     * The returned array is a copy; modifications to it will not affect the matrix.</p>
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
     * @return a new long array containing a copy of the anti-diagonal elements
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
     * Sets all {@code min(rowCount, columnCount)} anti-diagonal elements, beginning at the upper-right corner.
     *
     * <p>This method sets the anti-diagonal (secondary diagonal) elements from
     * the top-right corner toward the lower-left, at positions {@code (i, columnCount - 1 - i)}
     * for {@code 0 <= i < min(rowCount, columnCount)}.</p>
     *
     * <p>The supplied array may be one of this matrix's live backing rows (for example a value returned
     * by {@code rowView(int)}); the values read are still the ones in place when this method was called.</p>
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
     * @param antiDiagonal the new values for the anti-diagonal; must be non-{@code null} and of length {@code min(rowCount, columnCount)}
     * @throws IllegalArgumentException if {@code antiDiagonal} is {@code null} or its length is not
     *         {@code min(rowCount, columnCount)}
     */
    @Override
    public void setAntiDiagonal(final long[] antiDiagonal) throws IllegalArgumentException {
        N.checkArgNotNull(antiDiagonal, cs.antiDiagonal);
        final int diagonalLength = diagonalLength();
        N.checkArgument(N.len(antiDiagonal) == diagonalLength, MSG_DIAGONAL_LENGTH_MISMATCH, diagonalLength, N.len(antiDiagonal));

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
     * Updates all {@code min(rowCount, columnCount)} anti-diagonal values.
     *
     * <p>If the operator throws, updates already completed are retained; this method does not
     * roll them back.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * matrix.updateAntiDiagonal(x -> -x);
     * matrix.antiDiagonalCopy();              // returns [-2, -3]
     * matrix.get(0, 0);                       // returns 1L (off anti-diagonal unchanged)
     *
     * matrix.updateAntiDiagonal(null);       // throws IllegalArgumentException (operator is null)
     * LongMatrix rectangular = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}, {4L, 5L, 6L}});
     * rectangular.updateAntiDiagonal(x -> -x); // supported; updates two cells
     * }</pre>
     *
     * @param <E> the type of exception that the operator may throw
     * @param operator the operator to apply to each anti-diagonal element; receives current element value and returns new value
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating an anti-diagonal element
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
     * Updates all elements in the matrix in-place by applying the specified operator.
     * This modifies the matrix directly.
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When this operation is not parallelized, elements are processed in row-major order; when it is
     * parallelized, the encounter order is unspecified.</p>
     *
     * <p>If evaluating the operator fails, completed updates are retained;
     * this method does not roll them back. Sequential execution stops at the failing element in
     * row-major order. With parallel execution, the set of completed updates is unspecified.</p>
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
     * @param <E> the type of exception that the operator may throw
     * @param operator the operator to apply to each element; receives the current element value
     *             and returns the new value
     * @throws IllegalArgumentException if {@code operator} is {@code null}
     * @throws E if {@code operator} throws while updating a matrix element
     */
    public <E extends Exception> void updateAll(final Throwables.LongUnaryOperator<E> operator) throws IllegalArgumentException, E {
        N.checkArgNotNull(operator, cs.operator);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * Updates all elements in the matrix in-place based on their position (row and column indices).
     * This modifies the matrix directly.
     *
     * <p>The mapper receives the row and column indices for each element and returns the new value
     * for that position. This is useful for initializing matrices based on position patterns or
     * mathematical formulas. The operation may be performed in parallel for large matrices. If parallelized, the supplied function must be thread-safe.
     * When this operation is not parallelized, positions are visited in row-major order; when it is
     * parallelized, the encounter order is unspecified.</p>
     *
     * <p>If evaluating a callback or storing its result fails, completed updates are retained;
     * this method does not roll them back. Sequential execution stops at the failing element in
     * row-major order. With parallel execution, the set of completed updates is unspecified.</p>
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
     * @param <E> the type of exception that the mapper may throw
     * @param mapper the function that receives row index and column index (0-based) and returns
     *             the new value for that position; the returned {@code Long} is unboxed, so it
     *             must not be {@code null}
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while computing a value for a matrix position
     * @throws NullPointerException if {@code mapper} returns {@code null} for a matrix position
     */
    public <E extends Exception> void updateAll(final Throwables.IntBiFunction<? extends Long, E> mapper)
            throws IllegalArgumentException, E, NullPointerException {
        N.checkArgNotNull(mapper, cs.mapper);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * Conditionally replaces elements in-place based on a predicate.
     * All elements that satisfy the predicate are replaced with the specified new value.
     * This modifies the matrix directly.
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When this operation is not parallelized, elements are visited in row-major order; when it is
     * parallelized, the encounter order is unspecified.</p>
     *
     * <p>If evaluating the predicate fails, completed updates are retained;
     * this method does not roll them back. Sequential execution stops at the failing element in
     * row-major order. With parallel execution, the set of completed updates is unspecified.</p>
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
     * @param <E> the type of exception that the predicate may throw
     * @param predicate the condition to test each element; elements for which this returns
     *                  {@code true} will be replaced
     * @param newValue the value to use for replacing matching elements
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a matrix element
     */
    public <E extends Exception> void replaceIf(final Throwables.LongPredicate<E> predicate, final long newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * Conditionally replaces elements in-place based on their position (row and column indices).
     * Elements at positions that satisfy the predicate are replaced with the specified new value.
     * This modifies the matrix directly.
     *
     * <p>This is useful for position-based replacements such as setting diagonals, borders,
     * or specific regions. The operation may be performed in parallel for large matrices. If parallelized, the supplied function must be thread-safe.
     * When this operation is not parallelized, positions are visited in row-major order; when it is
     * parallelized, the encounter order is unspecified.</p>
     *
     * <p>Nonmatching positions perform no write.</p>
     *
     * <p>If evaluating the predicate fails, completed updates are retained;
     * this method does not roll them back. Sequential execution stops at the failing element in
     * row-major order. With parallel execution, the set of completed updates is unspecified.</p>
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
     * @param <E> the type of exception that the predicate may throw
     * @param predicate the condition that tests row index and column index (0-based); elements
     *                  at positions for which this returns {@code true} will be replaced
     * @param newValue the value to use for replacing matching elements
     * @throws IllegalArgumentException if {@code predicate} is {@code null}
     * @throws E if {@code predicate} throws while testing a matrix position
     */
    public <E extends Exception> void replaceIf(final Throwables.IntBiPredicate<E> predicate, final long newValue) throws IllegalArgumentException, E {
        N.checkArgNotNull(predicate, cs.predicate);

        if (isEmpty()) {
            return;
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
     * Creates a new LongMatrix by applying a transformation function to each element.
     * The original matrix is not modified; a new matrix with transformed values is returned.
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
     * Unlike {@link #updateAll(Throwables.LongUnaryOperator)}, this method leaves the source matrix unchanged.</p>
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
     * @param <E> the type of exception that the function may throw
     * @param mapper the function to apply to each element; receives the current element value
     *             and returns the transformed value
     * @return a new {@code LongMatrix} with transformed values
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while converting a matrix element
     * @see #updateAll(Throwables.LongUnaryOperator)
     */
    public <E extends Exception> LongMatrix map(final Throwables.LongUnaryOperator<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        final long[][] result = new long[rowCount][columnCount];

        if (isEmpty()) {
            return wrapResult(result, columnCount);
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] row = a[i];
                    final long[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsLong(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final long[] row = a[i];
                final long[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = mapper.applyAsLong(row[j]);
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Creates a new IntMatrix by applying a function that converts long values to int.
     * This operation may be executed in parallel for better performance on large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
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
     * @param <E> the type of exception that the function may throw
     * @param mapper the function to convert long values to int
     * @return a new {@link IntMatrix} with the converted values
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while converting a matrix element
     * @see #toIntMatrix()
     */
    public <E extends Exception> IntMatrix mapToInt(final Throwables.LongToIntFunction<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (rowCount == 0 && columnCount == 0) {
            return IntMatrix.empty();
        }

        final int[][] result = new int[rowCount][columnCount];

        if (isEmpty()) {
            return IntMatrix.wrapResult(result, columnCount);
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] row = a[i];
                    final int[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsInt(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final long[] row = a[i];
                final int[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = mapper.applyAsInt(row[j]);
                }
            }
        }

        return IntMatrix.wrapResult(result, columnCount);
    }

    /**
     * Creates a new DoubleMatrix by applying a function that converts long values to double.
     * This operation may be executed in parallel for better performance on large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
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
     * @param <E> the type of exception that the function may throw
     * @param mapper the function to convert long values to double
     * @return a new {@link DoubleMatrix} with the converted values
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     * @throws E if {@code mapper} throws while converting a matrix element
     * @see #toDoubleMatrix()
     */
    public <E extends Exception> DoubleMatrix mapToDouble(final Throwables.LongToDoubleFunction<E> mapper) throws IllegalArgumentException, E {
        N.checkArgNotNull(mapper, cs.mapper);

        if (rowCount == 0 && columnCount == 0) {
            return DoubleMatrix.empty();
        }

        final double[][] result = new double[rowCount][columnCount];

        if (isEmpty()) {
            return DoubleMatrix.wrapResult(result, columnCount);
        }

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] row = a[i];
                    final double[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.applyAsDouble(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final long[] row = a[i];
                final double[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = mapper.applyAsDouble(row[j]);
                }
            }
        }

        return DoubleMatrix.wrapResult(result, columnCount);
    }

    /**
     * Creates a new Matrix by applying a function that converts long values to objects of type R.
     * This operation may be executed in parallel for better performance on large matrices. If parallelized, the supplied function must be thread-safe.
     * When executed sequentially, elements are processed in row-major order; when parallelized, the encounter order is unspecified.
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
     * @param <R> the element type of the resulting matrix
     * @param <E> the type of exception that the function may throw
     * @param mapper the function to convert long values to type {@code R}
     * @param targetElementType the {@code Class} object for type {@code R} (used to allocate the
     *        {@code R[][]} backing array); must not be {@code null} or {@code void.class},
     *        and must have fewer than 254 array dimensions
     * @return a new {@link Matrix Matrix&lt;R&gt;} containing the mapped values
     * @throws IllegalArgumentException if {@code mapper} or {@code targetElementType} is {@code null},
     *         or {@code targetElementType} is {@code void.class} or an array type with at least 254 dimensions
     * @throws E if {@code mapper} throws while converting a matrix element
     * @throws ArrayStoreException if a non-null value returned by {@code mapper} is incompatible with
     *         {@code targetElementType}, after a primitive scalar type is replaced by its wrapper type
     */
    public <R, E extends Exception> Matrix<R> mapToObj(final Throwables.LongFunction<? extends R, E> mapper, final Class<R> targetElementType)
            throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(mapper, cs.mapper);
        N.checkArgNotNull(targetElementType, cs.targetElementType);

        final R[][] result = Matrices.newMatrixArray(rowCount, columnCount, targetElementType);

        if (isEmpty()) {
            return Matrix.newResult(result, targetElementType, columnCount);
        }

        if (Matrices.shouldRunInParallel(this)) {
            // Object[] reference slots are 4 bytes under Compressed OOPs; sizing bands for 4-byte elements prevents false sharing.
            Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] row = a[i];
                    final R[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = mapper.apply(row[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final long[] row = a[i];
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
     * @param value the value to fill the matrix with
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
     * Copies values into this matrix from another two-dimensional array, starting at position {@code (0, 0)}.
     * Equivalent to {@code copyFrom(0, 0, source)}.
     * The source array can be smaller than this matrix; only the overlapping region is copied.
     * If the source array is larger, only the portion that fits is copied. {@code null} rows in
     * {@code source} are skipped (the corresponding row of this matrix is left unchanged).
     * The matrix is modified in-place.
     * Source rows may be this matrix's own live backing rows (for example arrays returned by {@code rowView(int)});
     * overlapping copies still read every source value as it was when this method was called.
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
     * @param source the two-dimensional array to copy values from; must not be {@code null}
     * @throws IllegalArgumentException if {@code source} is {@code null}
     * @see #copyFrom(int, int, long[][])
     */
    public void copyFrom(final long[][] source) throws IllegalArgumentException {
        copyFrom(0, 0, source);
    }

    /**
     * Copies values into a region of this matrix from another two-dimensional array, starting at the
     * specified destination position.
     * The source array can extend beyond this matrix's bounds; only the overlapping region is copied.
     * The matrix is modified in-place. {@code null} rows in {@code source} are skipped (the
     * corresponding destination row is left unchanged). Elements outside the matrix bounds are ignored.
     * Source rows may be this matrix's own backing rows (for example arrays returned by {@code rowView(int)});
     * overlapping copies still read every source value as it was when this method was called.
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
     * @param destRowIndex the target row index in this matrix (0-based, must satisfy {@code 0 <= destRowIndex <= rowCount})
     * @param destColumnIndex the target column index in this matrix (0-based, must satisfy {@code 0 <= destColumnIndex <= columnCount})
     * @param source the source array to copy values from; must not be {@code null}
     * @throws IndexOutOfBoundsException if {@code destRowIndex < 0} or {@code destRowIndex > rowCount},
     *         or if {@code destColumnIndex < 0} or {@code destColumnIndex > columnCount}
     * @throws IllegalArgumentException if {@code source} is {@code null}
     */
    public void copyFrom(final int destRowIndex, final int destColumnIndex, final long[][] source) throws IndexOutOfBoundsException, IllegalArgumentException {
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

        final long[][] sourceSnapshot = snapshotRowsIfBackingRows(source, destRowIndex, destColumnIndex);
        final int maxCopyCols = columnCount - destColumnIndex;

        for (int i = 0, minLen = Math.min(rowCount - destRowIndex, sourceSnapshot.length); i < minLen; i++) {
            final long[] srcRow = sourceSnapshot[i];

            if (srcRow != null) {
                final int copyLen = Math.min(srcRow.length, maxCopyCols);
                final long[] dstRow = a[i + destRowIndex];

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
     * @return a copy of this matrix with full independence guarantee, or the shared {@link #empty()} instance
     *         if this matrix is {@code 0 x 0} (it has no cells to share)
     */
    @Override
    public LongMatrix copy() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        final long[][] c = new long[rowCount][];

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
     * @return a new {@code LongMatrix} containing the specified rows (an empty range preserves the
     *         {@code 0 x columnCount} shape, or returns the shared {@link #empty()} singleton when {@code columnCount == 0})
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     */
    @Override
    public LongMatrix copyRows(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        final int newRowCount = toRowIndex - fromRowIndex;

        if (newRowCount == 0 && columnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        final long[][] c = new long[newRowCount][];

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
     * @return a new {@code LongMatrix} containing the specified submatrix (preserving degenerate
     *         {@code 0 x N} and {@code N x 0} shapes), or the shared {@link #empty()} singleton when
     *         both selected dimensions are zero
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         {@code fromRowIndex > toRowIndex}, {@code fromColumnIndex < 0},
     *         {@code toColumnIndex > columnCount}, or {@code fromColumnIndex > toColumnIndex}
     */
    @Override
    public LongMatrix copyRegion(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex)
            throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        final int newRowCount = toRowIndex - fromRowIndex;
        final int newColumnCount = toColumnIndex - fromColumnIndex;

        if (newRowCount == 0 && newColumnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        if (newColumnCount == 0) {
            return wrapResult(new long[newRowCount][0], 0);
        }

        final long[][] c = new long[newRowCount][];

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
     * anchored at the top-left corner of this matrix. New cells are filled with {@code 0L}.
     *
     * <ul>
     *   <li><b>If a dimension shrinks</b> — elements beyond the new boundary are discarded
     *       (excess rows removed from the bottom, excess columns removed from the right).</li>
     *   <li><b>If a dimension grows</b> — new cells are filled with {@code 0L}.</li>
     *   <li><b>Mixed case</b> — each dimension is treated independently, so it is valid
     *       to grow rows while truncating columns, or vice versa.</li>
     * </ul>
     *
     * <p>The original matrix is never modified. The result has independent cell storage; a
     * {@code 0 x 0} result uses the shared empty matrix.</p>
     *
     * <p><b>Comparison with {@link #pad(int, int, int, int)}:</b>
     * {@code resize} takes <em>absolute</em> target dimensions and may truncate existing content.
     * {@code pad} takes <em>relative</em> padding amounts per edge and <em>never truncates</em>.
     * Use {@code pad} when the entire original content must be preserved.</p>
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
     * @param newRowCount the row count of the returned matrix; must be {@code >= 0}
     * @param newColumnCount the column count of the returned matrix; must be {@code >= 0}
     * @return a new LongMatrix with the specified dimensions
     * @throws IllegalArgumentException if {@code newRowCount} or {@code newColumnCount} is negative
     * @see #resize(int, int, long)
     * @see #pad(int, int, int, int)
     */
    @Override
    public LongMatrix resize(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        return resize(newRowCount, newColumnCount, 0);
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
     * <p>The original matrix is never modified. The result has independent cell storage; a
     * {@code 0 x 0} result uses the shared empty matrix.</p>
     *
     * <p><b>Comparison with {@link #pad(int, int, int, int, long)}:</b>
     * {@code resize} takes <em>absolute</em> target dimensions and may truncate existing content.
     * {@code pad} takes <em>relative</em> padding amounts per edge and <em>never truncates</em>.
     * Use {@code pad} when the entire original content must be preserved.</p>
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
     * @param newRowCount the row count of the returned matrix; must be {@code >= 0}
     * @param newColumnCount the column count of the returned matrix; must be {@code >= 0}
     * @param defaultValue the value used to fill cells that are added when a dimension grows;
     *        ignored when neither dimension grows
     * @return a new LongMatrix with the specified dimensions
     * @throws IllegalArgumentException if {@code newRowCount} or {@code newColumnCount} is negative
     * @see #resize(int, int)
     * @see #pad(int, int, int, int, long)
     */
    public LongMatrix resize(final int newRowCount, final int newColumnCount, final long defaultValue) throws IllegalArgumentException {
        N.checkArgument(newRowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newRowCount, newRowCount);
        N.checkArgument(newColumnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newColumnCount, newColumnCount);

        if (newRowCount <= rowCount && newColumnCount <= columnCount) {
            return copyRegion(0, newRowCount, 0, newColumnCount);
        }

        if (newColumnCount == 0) {
            return wrapResult(new long[newRowCount][0], 0);
        }

        final long[][] b = new long[newRowCount][];
        final int copiedRows = Math.min(rowCount, newRowCount);
        final boolean fillDefaultValue = defaultValue != 0;
        final boolean fillRight = fillDefaultValue && columnCount < newColumnCount;

        for (int i = 0; i < copiedRows; i++) {
            final long[] row = java.util.Arrays.copyOf(a[i], newColumnCount);

            if (fillRight) {
                java.util.Arrays.fill(row, columnCount, newColumnCount, defaultValue);
            }

            b[i] = row;
        }

        for (int i = copiedRows; i < newRowCount; i++) {
            final long[] row = new long[newColumnCount];

            if (fillDefaultValue) {
                java.util.Arrays.fill(row, defaultValue);
            }

            b[i] = row;
        }

        return wrapResult(b, newColumnCount);
    }

    /**
     * Returns a new matrix formed by surrounding this matrix with padding on all four edges.
     * New cells are filled with {@code 0L}.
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
     * @param padTop number of padding rows to add above the original matrix; must be {@code >= 0}
     * @param padBottom number of padding rows to add below the original matrix; must be {@code >= 0}
     * @param padLeft number of padding columns to add to the left of the original matrix; must be {@code >= 0}
     * @param padRight number of padding columns to add to the right of the original matrix; must be {@code >= 0}
     * @return a new LongMatrix with dimensions {@code (padTop + rowCount + padBottom) × (padLeft + columnCount + padRight)}
     * @throws IllegalArgumentException if any padding parameter is negative or if a resulting
     *         dimension would overflow {@code Integer.MAX_VALUE}
     * @see #pad(int, int, int, int, long)
     * @see #resize(int, int)
     */
    @Override
    public LongMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight) throws IllegalArgumentException {
        return pad(padTop, padBottom, padLeft, padRight, 0);
    }

    /**
     * Returns a new matrix formed by surrounding this matrix with padding on all four edges.
     * New cells are filled with {@code defaultValue}.
     *
     * <p>Unlike {@link #resize(int, int, long)}, this method <b>never truncates</b>: the entire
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
     * @param padTop number of padding rows to add above the original matrix; must be {@code >= 0}
     * @param padBottom number of padding rows to add below the original matrix; must be {@code >= 0}
     * @param padLeft number of padding columns to add to the left of the original matrix; must be {@code >= 0}
     * @param padRight number of padding columns to add to the right of the original matrix; must be {@code >= 0}
     * @param defaultValue the value to fill all new padding cells with
     * @return a new LongMatrix with dimensions {@code (padTop + rowCount + padBottom) × (padLeft + columnCount + padRight)}
     * @throws IllegalArgumentException if any padding parameter is negative or if a resulting
     *         dimension would overflow {@code Integer.MAX_VALUE}
     * @see #pad(int, int, int, int)
     * @see #resize(int, int, long)
     */
    public LongMatrix pad(final int padTop, final int padBottom, final int padLeft, final int padRight, final long defaultValue)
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
        final long[][] b = new long[newRowCount][newColumnCount];

        if (newRowCount == 0 || newColumnCount == 0) {
            return wrapResult(b, newColumnCount);
        }

        final boolean fillDefaultValue = defaultValue != 0;

        if (fillDefaultValue) {
            for (int i = 0; i < padTop; i++) {
                java.util.Arrays.fill(b[i], defaultValue);
            }
        }

        final int rightStart = padLeft + columnCount;

        for (int i = 0; i < rowCount; i++) {
            final long[] destRow = b[padTop + i];

            if (columnCount > 0) {
                System.arraycopy(a[i], 0, destRow, padLeft, columnCount);
            }

            if (fillDefaultValue) {
                if (padLeft > 0) {
                    java.util.Arrays.fill(destRow, 0, padLeft, defaultValue);
                }

                if (padRight > 0) {
                    java.util.Arrays.fill(destRow, rightStart, newColumnCount, defaultValue);
                }
            }
        }

        if (fillDefaultValue) {
            for (int i = padTop + rowCount; i < newRowCount; i++) {
                java.util.Arrays.fill(b[i], defaultValue);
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
     * Reverses the order of rows in-place (vertical flip).
     * This modifies the current matrix; the order of rows is reversed top-to-bottom
     * while the order of elements within each row remains unchanged.
     *
     * <p>Row arrays are swapped by reference rather than copying their contents, so any existing
     * {@link #rowView(int)} references retain their elements and refer to the reflected row indices
     * afterward.</p>
     *
     * <p>This is an in-place operation that modifies the current matrix.
     * For a non-destructive version that returns a new matrix, use {@link #flipVertically()}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}, {5L, 6L}});
     * matrix.flipVerticallyInPlace();
     * matrix.rowCopy(0);                      // returns [5, 6]
     * matrix.rowCopy(2);                      // returns [1, 2]
     *
     * LongMatrix single = LongMatrix.wrap(new long[][] {{1L, 2L}});
     * single.flipVerticallyInPlace();
     * single.rowCopy(0);                          // returns [1, 2] (single row unchanged)
     * LongMatrix.empty().flipVerticallyInPlace(); // no-op on empty matrix
     * }</pre>
     *
     * @see #flipVertically()
     * @see #flipHorizontallyInPlace()
     */
    @Override
    public void flipVerticallyInPlace() {
        for (int l = 0, h = rowCount - 1; l < h; l++, h--) {
            final long[] tmp = a[l];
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
     * @return a new LongMatrix with each row reversed
     * @see #flipHorizontallyInPlace()
     * @see #flipVertically()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public LongMatrix flipHorizontally() {
        if (rowCount == 0 || columnCount < 2) {
            return copy();
        }

        final long[][] c = new long[rowCount][columnCount];
        final int lastCol = columnCount - 1;

        for (int i = 0; i < rowCount; i++) {
            final long[] src = a[i];
            final long[] dst = c[i];

            for (int j = 0; j < columnCount; j++) {
                dst[j] = src[lastCol - j];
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
     * @return a new LongMatrix with rows reversed
     * @see #flipVerticallyInPlace()
     * @see #flipHorizontally()
     * @see <a href="https://www.mathworks.com/help/matlab/ref/flip.html#btz149s-1">MATLAB flip function</a>
     */
    @Override
    public LongMatrix flipVertically() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        final long[][] c = new long[rowCount][];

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
     * @return a new matrix rotated 90 degrees clockwise (dimensions {@code columnCount × rowCount});
     *         an {@code N x 0} matrix becomes {@code 0 x N} (retaining {@code N} as its logical column count),
     *         a {@code 0 x N} matrix becomes {@code N x 0}, and a {@code 0 x 0} matrix returns the shared {@link #empty()} singleton
     * @see #rotate180()
     * @see #rotate270()
     * @see #transpose()
     */
    @Override
    public LongMatrix rotate90() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        final long[][] c = new long[columnCount][rowCount];

        if (isEmpty()) {
            return wrapResult(c, rowCount);
        }

        final int lastRow = rowCount - 1;

        if (shouldTileTranspose(rowCount, columnCount)) {
            // Put whichever matrix (a vs c) has more rows on the outer tile loop to avoid re-walking a huge
            // outer row-pointer array, while keeping sequential writes into dstRow innermost in every tile.
            if (rowCount <= columnCount) {
                for (int colBlock = 0; colBlock < columnCount;) {
                    final int colLimit = columnCount - colBlock > TRANSPOSE_TILE_SIZE ? colBlock + TRANSPOSE_TILE_SIZE : columnCount;

                    for (int rowBlock = 0; rowBlock < rowCount;) {
                        final int rowLimit = rowCount - rowBlock > TRANSPOSE_TILE_SIZE ? rowBlock + TRANSPOSE_TILE_SIZE : rowCount;

                        for (int i = colBlock; i < colLimit; i++) {
                            final long[] dstRow = c[i];

                            for (int j = rowBlock; j < rowLimit; j++) {
                                dstRow[j] = a[lastRow - j][i];
                            }
                        }

                        rowBlock = rowLimit;
                    }

                    colBlock = colLimit;
                }
            } else {
                for (int rowBlock = 0; rowBlock < rowCount;) {
                    final int rowLimit = rowCount - rowBlock > TRANSPOSE_TILE_SIZE ? rowBlock + TRANSPOSE_TILE_SIZE : rowCount;

                    for (int colBlock = 0; colBlock < columnCount;) {
                        final int colLimit = columnCount - colBlock > TRANSPOSE_TILE_SIZE ? colBlock + TRANSPOSE_TILE_SIZE : columnCount;

                        for (int i = colBlock; i < colLimit; i++) {
                            final long[] dstRow = c[i];

                            for (int j = rowBlock; j < rowLimit; j++) {
                                dstRow[j] = a[lastRow - j][i];
                            }
                        }

                        colBlock = colLimit;
                    }

                    rowBlock = rowLimit;
                }
            }
        } else if (rowCount > columnCount) {
            // Keep the smaller dimension inner so only min(rowCount, columnCount) strided rows stay live in L1 cache.
            for (int j = 0; j < rowCount; j++) {
                final long[] srcRow = a[lastRow - j];

                for (int i = 0; i < columnCount; i++) {
                    c[i][j] = srcRow[i];
                }
            }
        } else {
            for (int i = 0; i < columnCount; i++) {
                final long[] dstRow = c[i];

                for (int j = 0; j < rowCount; j++) {
                    dstRow[j] = a[lastRow - j][i];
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
     * @return a new matrix that is this matrix rotated 180 degrees
     * @see #rotate90()
     * @see #rotate270()
     */
    @Override
    public LongMatrix rotate180() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        if (columnCount < 2) {
            return flipVertically();
        }

        final long[][] c = new long[rowCount][columnCount];
        final int lastCol = columnCount - 1;

        for (int i = 0; i < rowCount; i++) {
            final long[] src = a[rowCount - i - 1];
            final long[] dst = c[i];

            for (int j = 0; j < columnCount; j++) {
                dst[j] = src[lastCol - j];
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
     * @return a new matrix rotated 270 degrees clockwise (dimensions {@code columnCount × rowCount});
     *         an {@code N x 0} matrix becomes {@code 0 x N} (retaining {@code N} as its logical column count),
     *         a {@code 0 x N} matrix becomes {@code N x 0}, and a {@code 0 x 0} matrix returns the shared {@link #empty()} singleton
     * @see #rotate90()
     * @see #rotate180()
     * @see #transpose()
     */
    @Override
    public LongMatrix rotate270() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        final long[][] c = new long[columnCount][rowCount];

        if (isEmpty()) {
            return wrapResult(c, rowCount);
        }

        final int lastCol = columnCount - 1;

        if (shouldTileTranspose(rowCount, columnCount)) {
            // Put whichever matrix (a vs c) has more rows on the outer tile loop to avoid re-walking a huge
            // outer row-pointer array, while keeping sequential writes into dstRow innermost in every tile.
            if (rowCount <= columnCount) {
                for (int colBlock = 0; colBlock < columnCount;) {
                    final int colLimit = columnCount - colBlock > TRANSPOSE_TILE_SIZE ? colBlock + TRANSPOSE_TILE_SIZE : columnCount;

                    for (int rowBlock = 0; rowBlock < rowCount;) {
                        final int rowLimit = rowCount - rowBlock > TRANSPOSE_TILE_SIZE ? rowBlock + TRANSPOSE_TILE_SIZE : rowCount;

                        for (int i = colBlock; i < colLimit; i++) {
                            final long[] dstRow = c[i];
                            final int srcCol = lastCol - i;

                            for (int j = rowBlock; j < rowLimit; j++) {
                                dstRow[j] = a[j][srcCol];
                            }
                        }

                        rowBlock = rowLimit;
                    }

                    colBlock = colLimit;
                }
            } else {
                for (int rowBlock = 0; rowBlock < rowCount;) {
                    final int rowLimit = rowCount - rowBlock > TRANSPOSE_TILE_SIZE ? rowBlock + TRANSPOSE_TILE_SIZE : rowCount;

                    for (int colBlock = 0; colBlock < columnCount;) {
                        final int colLimit = columnCount - colBlock > TRANSPOSE_TILE_SIZE ? colBlock + TRANSPOSE_TILE_SIZE : columnCount;

                        for (int i = colBlock; i < colLimit; i++) {
                            final long[] dstRow = c[i];
                            final int srcCol = lastCol - i;

                            for (int j = rowBlock; j < rowLimit; j++) {
                                dstRow[j] = a[j][srcCol];
                            }
                        }

                        colBlock = colLimit;
                    }

                    rowBlock = rowLimit;
                }
            }
        } else if (rowCount > columnCount) {
            // Keep the smaller dimension inner so only min(rowCount, columnCount) strided rows stay live in L1 cache.
            for (int j = 0; j < rowCount; j++) {
                final long[] srcRow = a[j];

                for (int i = 0; i < columnCount; i++) {
                    c[i][j] = srcRow[lastCol - i];
                }
            }
        } else {
            for (int i = 0; i < columnCount; i++) {
                final long[] dstRow = c[i];
                final int srcCol = lastCol - i;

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
     * @return a new {@code LongMatrix} of shape {@code columnCount x rowCount} that is the transpose
     *         of this matrix; an {@code N x 0} matrix becomes {@code 0 x N} (retaining {@code N} as its
     *         logical column count), a {@code 0 x N} matrix becomes {@code N x 0}, and a {@code 0 x 0}
     *         matrix returns the shared {@link #empty()} singleton
     */
    @Override
    public LongMatrix transpose() {
        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        final long[][] c = new long[columnCount][rowCount];

        if (isEmpty()) {
            return wrapResult(c, rowCount);
        }

        if (shouldTileTranspose(rowCount, columnCount)) {
            // Put whichever matrix (a vs c) has more rows on the outer tile loop to avoid re-walking a huge
            // outer row-pointer array, while keeping sequential writes into dstRow innermost in every tile.
            if (rowCount <= columnCount) {
                for (int colBlock = 0; colBlock < columnCount;) {
                    final int colLimit = columnCount - colBlock > TRANSPOSE_TILE_SIZE ? colBlock + TRANSPOSE_TILE_SIZE : columnCount;

                    for (int rowBlock = 0; rowBlock < rowCount;) {
                        final int rowLimit = rowCount - rowBlock > TRANSPOSE_TILE_SIZE ? rowBlock + TRANSPOSE_TILE_SIZE : rowCount;

                        for (int i = colBlock; i < colLimit; i++) {
                            final long[] dstRow = c[i];

                            for (int j = rowBlock; j < rowLimit; j++) {
                                dstRow[j] = a[j][i];
                            }
                        }

                        rowBlock = rowLimit;
                    }

                    colBlock = colLimit;
                }
            } else {
                for (int rowBlock = 0; rowBlock < rowCount;) {
                    final int rowLimit = rowCount - rowBlock > TRANSPOSE_TILE_SIZE ? rowBlock + TRANSPOSE_TILE_SIZE : rowCount;

                    for (int colBlock = 0; colBlock < columnCount;) {
                        final int colLimit = columnCount - colBlock > TRANSPOSE_TILE_SIZE ? colBlock + TRANSPOSE_TILE_SIZE : columnCount;

                        for (int i = colBlock; i < colLimit; i++) {
                            final long[] dstRow = c[i];

                            for (int j = rowBlock; j < rowLimit; j++) {
                                dstRow[j] = a[j][i];
                            }
                        }

                        colBlock = colLimit;
                    }

                    rowBlock = rowLimit;
                }
            }
        } else if (rowCount > columnCount) {
            // Keep the smaller dimension inner so only min(rowCount, columnCount) strided rows stay live in L1 cache.
            for (int j = 0; j < rowCount; j++) {
                final long[] srcRow = a[j];

                for (int i = 0; i < columnCount; i++) {
                    c[i][j] = srcRow[i];
                }
            }
        } else {
            for (int i = 0; i < columnCount; i++) {
                final long[] dstRow = c[i];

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
     * Any extra trailing cells in the new shape are filled with {@code 0L}.
     * The original matrix is not modified.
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
     * @param newRowCount the number of rows in the reshaped matrix; must be {@code >= 0}
     * @param newColumnCount the number of columns in the reshaped matrix; must be {@code >= 0}
     * @return a new {@code LongMatrix} with the specified dimensions
     * @throws IllegalArgumentException if a dimension is negative or the total cell count
     *         {@code (long) newRowCount * newColumnCount} is too small to hold every existing element
     */
    @Override
    public LongMatrix reshapeAndPad(final int newRowCount, final int newColumnCount) throws IllegalArgumentException {
        N.checkArgument(newRowCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newRowCount, newRowCount);
        N.checkArgument(newColumnCount >= 0, MSG_NEGATIVE_DIMENSION, cs.newColumnCount, newColumnCount);
        N.checkArgument((long) newRowCount * newColumnCount >= elementCount, "New shape [{}x{}={}] is too small to hold all {} elements", newRowCount,
                newColumnCount, (long) newRowCount * newColumnCount, elementCount);

        if (newRowCount == 0 && newColumnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        if (newRowCount == rowCount && newColumnCount == columnCount) {
            return copy();
        }

        if (newRowCount == 0 || newColumnCount == 0 || isEmpty()) {
            return wrapResult(new long[newRowCount][newColumnCount], newColumnCount);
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

        final long[][] c = new long[newRowCount][newColumnCount];
        final int rowLen = (int) Math.min(newRowCount, ceilDiv(elementCount, newColumnCount));

        if (rowCount == 1) {
            final long[] srcRow = a[0];

            for (int i = 0; i < rowLen; i++) {
                System.arraycopy(srcRow, i * newColumnCount, c[i], 0, (int) Math.min(newColumnCount, elementCount - (long) i * newColumnCount));
            }
        } else {
            // Both sides advance in row-major order, so the relayout is a sequence of
            // contiguous-run copies tracked by a (srcRowIndex, srcColumn) cursor.
            int srcRowIndex = 0;
            int srcColumn = 0;
            long[] srcRow = a[0];

            for (int i = 0; i < rowLen; i++) {
                final long[] dstRow = c[i];
                final int rowLength = (int) Math.min(newColumnCount, elementCount - (long) i * newColumnCount);
                int copied = 0;

                while (copied < rowLength) {
                    final int chunk = Math.min(columnCount - srcColumn, rowLength - copied);
                    System.arraycopy(srcRow, srcColumn, dstRow, copied, chunk);
                    copied += chunk;
                    srcColumn += chunk;

                    if (srcColumn == columnCount) {
                        srcColumn = 0;
                        srcRowIndex++;

                        if (srcRowIndex < rowCount) {
                            srcRow = a[srcRowIndex];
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
     * Zero dimensions scale identically: a {@code 0 x N} matrix produces a {@code 0 x (N * columnRepeats)}
     * matrix, an {@code N x 0} matrix produces an {@code (N * rowRepeats) x 0} matrix, and a {@code 0 x 0}
     * matrix returns the shared {@link #empty()} singleton.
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
     * @param rowRepeats number of times to repeat each element in row direction; must be {@code > 0}
     * @param columnRepeats number of times to repeat each element in column direction; must be {@code > 0}
     * @return a new {@code LongMatrix} with dimensions {@code (rowCount * rowRepeats) × (columnCount * columnRepeats)}
     * @throws IllegalArgumentException if {@code rowRepeats} or {@code columnRepeats} is not positive,
     *         or if the resulting dimensions would overflow {@code Integer.MAX_VALUE}
     * @see #repeatMatrix(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repelem.html">MATLAB repelem function</a>
     */
    @Override
    public LongMatrix repeatElements(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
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
            return EMPTY_LONG_MATRIX;
        }

        if (isEmpty()) {
            return wrapResult(new long[newRowCount][newColumnCount], newColumnCount);
        }

        final long[][] c = new long[newRowCount][];

        for (int i = 0; i < rowCount; i++) {
            final long[] aa = a[i];
            final int baseRow = i * rowRepeats;
            final long[] fr;

            if (columnRepeats == 1) {
                fr = aa.clone();
            } else {
                fr = new long[newColumnCount];

                if (columnRepeats <= 8) {
                    // Inline short fills to avoid per-element Arrays.fill call overhead.
                    for (int j = 0, offset = 0; j < columnCount; j++, offset += columnRepeats) {
                        final long v = aa[j];

                        for (int r = 0; r < columnRepeats; r++) {
                            fr[offset + r] = v;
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
     * The matrix is repeated as a whole {@code rowRepeats} times vertically and {@code columnRepeats} times horizontally.
     * Zero dimensions scale identically: a {@code 0 x N} matrix produces a {@code 0 x (N * columnRepeats)}
     * matrix, an {@code N x 0} matrix produces an {@code (N * rowRepeats) x 0} matrix, and a {@code 0 x 0}
     * matrix returns the shared {@link #empty()} singleton. No cells are copied for any empty shape.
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
     * @param rowRepeats number of times to repeat the matrix vertically; must be {@code > 0}
     * @param columnRepeats number of times to repeat the matrix horizontally; must be {@code > 0}
     * @return a new {@code LongMatrix} with dimensions {@code (rowCount * rowRepeats) × (columnCount * columnRepeats)}
     * @throws IllegalArgumentException if {@code rowRepeats} or {@code columnRepeats} is not positive,
     *         or if the resulting dimensions would overflow {@code Integer.MAX_VALUE}
     * @see #repeatElements(int, int)
     * @see <a href="https://www.mathworks.com/help/matlab/ref/repmat.html">MATLAB repmat function</a>
     */
    @Override
    public LongMatrix repeatMatrix(final int rowRepeats, final int columnRepeats) throws IllegalArgumentException {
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
            return EMPTY_LONG_MATRIX;
        }

        if (isEmpty()) {
            return wrapResult(new long[newRowCount][newColumnCount], newColumnCount);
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
     * Returns a new {@link LongList} containing all elements of this matrix in row-major order.
     * The returned list owns its data; modifications to it do not affect this matrix.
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
     * @return a new {@link LongList} of all elements in row-major order
     * @throws IllegalStateException if {@code (long) rowCount * columnCount > Integer.MAX_VALUE}
     * @see #rowMajorStream()
     */
    @Override
    public LongList flatten() throws IllegalStateException {
        if (elementCount > Integer.MAX_VALUE) {
            throw new IllegalStateException("Matrix too large to flatten: " + rowCount + " x " + columnCount);
        }

        if (elementCount == 0) {
            return new LongList();
        }

        if (rowCount == 1) {
            return LongList.of(a[0].clone());
        }

        final long[] c = new long[(int) elementCount];

        for (int i = 0, offset = 0; i < rowCount; i++, offset += columnCount) {
            System.arraycopy(a[i], 0, c, offset, columnCount);
        }

        return LongList.of(c);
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
     * LongMatrix matrix = LongMatrix.wrap(new long[][] {{5L, 3L}, {4L, 1L}});
     * matrix.mutateViaFlatArray(arr -> java.util.Arrays.sort(arr));
     * matrix.rowCopy(0);                      // returns [1, 3]
     * matrix.rowCopy(1);                      // returns [4, 5] (sorted globally, placed back row-major)
     *
     * int[] captured = new int[1];
     * matrix.mutateViaFlatArray(arr -> captured[0] = arr.length);
     * int flattenedLength = captured[0];      // 4 (temporary array length)
     *
     * LongMatrix.empty().mutateViaFlatArray(arr -> { });  // no-op on empty matrix
     * }</pre>
     *
     * @param <E> the type of exception that the operation may throw
     * @param action the operation to apply to the temporary flattened array
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws IllegalStateException if the number of matrix elements exceeds {@link Integer#MAX_VALUE}
     * @throws E if {@code action} throws while processing the temporary flattened array
     * @see Arrays#mutateViaFlatArray(long[][], Throwables.Consumer)
     */
    @Override
    public <E extends Exception> void mutateViaFlatArray(final Throwables.Consumer<? super long[], E> action)
            throws IllegalArgumentException, IllegalStateException, E {
        N.checkArgNotNull(action, cs.action);

        if (rowCount == 0) {
            return;
        }

        if (elementCount > Integer.MAX_VALUE) {
            throw new IllegalStateException("Matrix too large to flatten: " + rowCount + " x " + columnCount);
        }

        if (columnCount == 0) {
            action.accept(new long[0]);
            return;
        }

        final long[] flat = new long[(int) elementCount];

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
     * @param other the matrix to stack below this matrix (must have the same column count)
     * @return a new LongMatrix with dimensions (this.rowCount + other.rowCount) x this.columnCount
     * @throws IllegalArgumentException if {@code other} is {@code null}, if {@code this.columnCount != other.columnCount},
     *         or if the merged row count would exceed {@code Integer.MAX_VALUE}
     * @see #stackHorizontally(LongMatrix)
     */
    @Override
    public LongMatrix stackVertically(final LongMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(columnCount == other.columnCount, MSG_VSTACK_COLUMN_MISMATCH, columnCount, other.columnCount);
        final long mergedRowCount = (long) rowCount + other.rowCount;
        N.checkArgument(mergedRowCount <= Integer.MAX_VALUE, "Merged row count overflow: {} + {} = {}", rowCount, other.rowCount, mergedRowCount);

        if (mergedRowCount == 0 && columnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        final long[][] c = new long[(int) mergedRowCount][];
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
     * @param other the matrix to stack to the right of this matrix (must have the same row count)
     * @return a new LongMatrix with dimensions this.rowCount x (this.columnCount + other.columnCount)
     * @throws IllegalArgumentException if {@code other} is {@code null}, if {@code this.rowCount != other.rowCount},
     *         or if the merged column count would exceed {@code Integer.MAX_VALUE}
     * @see #stackVertically(LongMatrix)
     */
    @Override
    public LongMatrix stackHorizontally(final LongMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(rowCount == other.rowCount, MSG_HSTACK_ROW_MISMATCH, rowCount, other.rowCount);
        final long mergedColumnCount = (long) columnCount + other.columnCount;
        N.checkArgument(mergedColumnCount <= Integer.MAX_VALUE, "Merged column count overflow: {} + {} = {}", columnCount, other.columnCount,
                mergedColumnCount);

        if (rowCount == 0 && mergedColumnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        if (columnCount == 0) {
            return other.copy();
        }

        if (other.columnCount == 0) {
            return copy();
        }

        final int newColumnCount = (int) mergedColumnCount;

        if (rowCount == 0) {
            return wrapResult(new long[0][newColumnCount], newColumnCount);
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
     * Performs element-wise addition with another matrix.
     * The matrices must have the same dimensions. The original matrices are not modified.
     *
     * <p><b>Overflow:</b> arithmetic uses standard Java {@code long} addition, which silently
     * wraps around modulo 2<sup>64</sup> on overflow.
     * To be told about an overflow rather than silently wrapping, use {@link #addExact(LongMatrix)}.</p>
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
     * @param other the matrix to add to this matrix; must not be {@code null} and must have the same shape
     * @return a new {@code LongMatrix} containing the element-wise sum
     * @throws IllegalArgumentException if {@code other} is {@code null}, or if the matrices have different shapes
     * @see #subtract(LongMatrix)
     * @see #zipWith(LongMatrix, Throwables.LongBinaryOperator)
     * @see #addExact(LongMatrix)
     */
    public LongMatrix add(final LongMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot add matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        final long[][] result = new long[rowCount][columnCount];

        if (isEmpty()) {
            return wrapResult(result, columnCount);
        }

        final long[][] otherArray = other.a;

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] row = a[i];
                    final long[] otherRow = otherArray[i];
                    final long[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = row[j] + otherRow[j];
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final long[] row = a[i];
                final long[] otherRow = otherArray[i];
                final long[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = row[j] + otherRow[j];
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Adds corresponding elements and throws instead of silently wrapping on {@code long} overflow.
     * The original matrices are not modified.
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
     * @param other the matrix to add; must be non-{@code null} and have the same shape
     * @return the exact element-wise sum
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @throws ArithmeticException if any element sum overflows {@code long}
     * @see #add(LongMatrix)
     * @see #subtractExact(LongMatrix)
     * @see #matrixMultiplyExact(LongMatrix)
     */
    public LongMatrix addExact(final LongMatrix other) throws IllegalArgumentException, ArithmeticException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot add matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        if (isEmpty()) {
            return wrapResult(new long[rowCount][columnCount], columnCount);
        }

        final long[][] otherArray = other.a;

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            // The exact products' windowed scheduler, so that the rows allocated before an overflow is found stay within
            // its window at any processor count. With the whole result allocated up front, a 650 x 4096 long sum
            // whose first cell overflowed ran out of a 40 MB heap in which the sequential path reported the overflow.
            final long[][] c = new long[rowCount][];

            Matrices.matrixMultiplyExactInParallel(rowCount, columnCount, Long.BYTES, chunkWidth -> null, (noScratch, fromRow, toRow, fromCol,
                    toCol) -> addOrSubtractExactBlock(a, otherArray, false, c, columnCount, fromRow, toRow, fromCol, toCol));

            return wrapResult(c, columnCount);
        }

        // Allocate each destination row lazily so an early overflow uses O(rowCount + columnCount) memory.
        final long[][] c = new long[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final long[] row = a[i];
            final long[] otherRow = otherArray[i];
            final long[] dstRow = new long[columnCount];

            for (int j = 0; j < columnCount; j++) {
                dstRow[j] = Math.addExact(row[j], otherRow[j]);
            }

            c[i] = dstRow;
        }

        return wrapResult(c, columnCount);
    }

    /**
     * Performs element-wise subtraction ({@code this - other}).
     * The matrices must have the same dimensions. The original matrices are not modified.
     *
     * <p><b>Overflow:</b> arithmetic uses standard Java {@code long} subtraction, which silently
     * wraps around modulo 2<sup>64</sup> on overflow.
     * To be told about an overflow rather than silently wrapping, use
     * {@link #subtractExact(LongMatrix)}.</p>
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
     * @param other the matrix to subtract from this matrix; must not be {@code null} and must have the same shape
     * @return a new {@code LongMatrix} containing the element-wise difference {@code this - other}
     * @throws IllegalArgumentException if {@code other} is {@code null}, or if the matrices have different shapes
     * @see #add(LongMatrix)
     * @see #zipWith(LongMatrix, Throwables.LongBinaryOperator)
     * @see #subtractExact(LongMatrix)
     */
    public LongMatrix subtract(final LongMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot subtract matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        final long[][] result = new long[rowCount][columnCount];

        if (isEmpty() || other == this) {
            return wrapResult(result, columnCount);
        }

        final long[][] otherArray = other.a;

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] row = a[i];
                    final long[] otherRow = otherArray[i];
                    final long[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = row[j] - otherRow[j];
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final long[] row = a[i];
                final long[] otherRow = otherArray[i];
                final long[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = row[j] - otherRow[j];
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Subtracts corresponding elements ({@code this - other}) and throws instead of silently wrapping on {@code long} overflow.
     * The original matrices are not modified.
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
     * @param other the matrix to subtract; must be non-{@code null} and have the same shape
     * @return the exact element-wise difference {@code this - other}
     * @throws IllegalArgumentException if {@code other} is {@code null} or has a different shape
     * @throws ArithmeticException if any element difference overflows {@code long}
     * @see #subtract(LongMatrix)
     * @see #addExact(LongMatrix)
     * @see #matrixMultiplyExact(LongMatrix)
     */
    public LongMatrix subtractExact(final LongMatrix other) throws IllegalArgumentException, ArithmeticException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot subtract matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);

        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        if (isEmpty() || other == this) {
            return wrapResult(new long[rowCount][columnCount], columnCount);
        }

        final long[][] otherArray = other.a;

        if (Matrices.shouldRunInParallel(this, elementCount / PRIMITIVE_OP_CELLS_PER_WORK_UNIT)) {
            // As in addExact: the exact products' windowed scheduler keeps the rows allocated before an overflow is found
            // within its window at any processor count.
            final long[][] c = new long[rowCount][];

            Matrices.matrixMultiplyExactInParallel(rowCount, columnCount, Long.BYTES, chunkWidth -> null, (noScratch, fromRow, toRow, fromCol,
                    toCol) -> addOrSubtractExactBlock(a, otherArray, true, c, columnCount, fromRow, toRow, fromCol, toCol));

            return wrapResult(c, columnCount);
        }

        // Allocate each destination row lazily so an early overflow uses O(rowCount + columnCount) memory.
        final long[][] c = new long[rowCount][];

        for (int i = 0; i < rowCount; i++) {
            final long[] row = a[i];
            final long[] otherRow = otherArray[i];
            final long[] dstRow = new long[columnCount];

            for (int j = 0; j < columnCount; j++) {
                dstRow[j] = Math.subtractExact(row[j], otherRow[j]);
            }

            c[i] = dstRow;
        }

        return wrapResult(c, columnCount);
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

    /**
     * The smallest right-hand operand, in bytes, for the cache-blocked sequential kernel. Below it the plain i-k-j loop
     * measured faster (about 1.5x at {@code 1000 x 64 x 1000} and at {@code 300^3}); at {@code 700^3} (3.7 MiB) the
     * tiled kernel was about 10% faster.
     */
    private static final long MATMUL_TILE_MIN_RIGHT_BYTES = 3L << 20;

    /**
     * Performs matrix multiplication (Cayley product) with another matrix.
     * The number of columns in this matrix must equal the number of rows in {@code other}.
     * Result has shape {@code this.rowCount x other.columnCount}. The original matrices are not modified.
     *
     * <p><b>Note:</b> This is the linear-algebra matrix product, not element-wise multiplication.
     * For element-wise multiplication use {@link #zipWith(LongMatrix, Throwables.LongBinaryOperator)}.</p>
     *
     * <p><b>Overflow:</b> both the per-step products {@code a[i][k] * other[k][j]} and the
     * accumulating sums use standard Java {@code long} arithmetic, which silently wraps modulo
     * 2<sup>64</sup>.
     * To be told about an overflow rather than silently wrapping, use
     * {@link #matrixMultiplyExact(LongMatrix)}.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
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
     * @param other the matrix to multiply with; must not be {@code null}
     * @return a new {@code LongMatrix} of shape {@code this.rowCount x other.columnCount} containing the matrix product
     * @throws IllegalArgumentException if {@code other} is {@code null} or if
     *         {@code this.columnCount != other.rowCount}
     * @see #matrixMultiplyExact(LongMatrix)
     */
    public LongMatrix matrixMultiply(final LongMatrix other) throws IllegalArgumentException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(columnCount == other.rowCount,
                "Matrix dimensions incompatible for multiplication: this is {}x{}, other is {}x{} (this.columnCount must equal other.rowCount)", rowCount,
                columnCount, other.rowCount, other.columnCount);

        final int newColumnCount = other.columnCount;

        if (rowCount == 0 && newColumnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        if (rowCount == 0 || columnCount == 0 || newColumnCount == 0) {
            return wrapResult(new long[rowCount][newColumnCount], newColumnCount);
        }

        final long[][] otherArray = other.a;

        if (newColumnCount == 1 && rowCount > 1) {
            // Pack the single right-hand column so every row runs a contiguous dot product in a register instead of
            // chasing otherArray[k][0] row references on every inner step. The column is packed one bounded chunk at a
            // time: a full copy of a 1,600,000 x 1 vector ran a 2-row product out of an 80 MB heap.
            final long[][] result = new long[rowCount][1];
            final boolean inParallel = Matrices.shouldRunMatrixMultiplyInParallel(this, 1);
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

        final long[][] result = new long[rowCount][newColumnCount];

        if (Matrices.shouldRunMatrixMultiplyInParallel(this, newColumnCount)) {
            final int commonCount = columnCount;

            // The sequential kernel below, restricted to one block of result cells.
            Matrices.matrixMultiplyInParallel(rowCount, newColumnCount, Long.BYTES, (fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> {
                for (int i = fromRowIndex; i < toRowIndex; i++) {
                    final long[] row = a[i];
                    final long[] resultRow = result[i];

                    for (int k = 0; k < commonCount; k++) {
                        final long aik = row[k];

                        if (aik == 0) {
                            continue;
                        }

                        final long[] otherRow = otherArray[k];

                        for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                            resultRow[j] += aik * otherRow[j];
                        }
                    }
                }
            });
        } else if (shouldTileMatrixMultiply(rowCount, columnCount, newColumnCount, MATMUL_TILE_THRESHOLD, Long.BYTES, MATMUL_TILE_MIN_RIGHT_BYTES)) {
            multiplyUncheckedTiled(a, otherArray, result, rowCount, columnCount, newColumnCount);
        } else {
            multiplyUnchecked(a, otherArray, result, rowCount, columnCount, newColumnCount);
        }

        return wrapResult(result, newColumnCount);
    }

    /**
     * Accumulates {@code left * right} into {@code result} using a sequential {@code i-k-j} loop
     * with hoisted row references and ascending {@code k}.
     *
     * @param left the left-hand matrix rows
     * @param right the right-hand matrix rows
     * @param result the zero-initialized destination rows
     * @param rowCount the number of rows in {@code left} and {@code result}
     * @param innerCount the shared inner dimension
     * @param resultColumnCount the number of columns in {@code right} and {@code result}
     */
    private static void multiplyUnchecked(final long[][] left, final long[][] right, final long[][] result, final int rowCount, final int innerCount,
            final int resultColumnCount) {
        for (int i = 0; i < rowCount; i++) {
            final long[] row = left[i];
            final long[] resultRow = result[i];

            for (int k = 0; k < innerCount; k++) {
                final long aik = row[k];

                if (aik == 0) {
                    continue;
                }

                final long[] otherRow = right[k];

                for (int j = 0; j < resultColumnCount; j++) {
                    resultRow[j] += aik * otherRow[j];
                }
            }
        }
    }

    /**
     * Accumulates {@code left * right} into {@code result} using cache-blocked {@code (i, j, k)}
     * tiling with ascending {@code k}, keeping each destination strip in L1 cache and reusing each
     * {@code KB x JB} tile of {@code right} across {@code IB} rows in L2 cache while preserving
     * contiguous inner-{@code j} auto-vectorization.
     *
     * <p>It only pays off once {@code right} no longer fits in L2: for a smaller right-hand matrix the shorter
     * {@code j} runs made it about 1.5x slower than {@code multiplyUnchecked}, so callers gate it with
     * {@link AbstractMatrix#shouldTileMatrixMultiply(int, int, int, int, int, long)}.</p>
     *
     * @param left the left-hand matrix rows
     * @param right the right-hand matrix rows
     * @param result the zero-initialized destination rows
     * @param rowCount the number of rows in {@code left} and {@code result}
     * @param innerCount the shared inner dimension
     * @param resultColumnCount the number of columns in {@code right} and {@code result}
     */
    private static void multiplyUncheckedTiled(final long[][] left, final long[][] right, final long[][] result, final int rowCount, final int innerCount,
            final int resultColumnCount) {
        // Cache-blocked (i, j, k) tiling with ascending k keeps result strips resident in L1 and
        // reuses each MATMUL_TILE_K x MATMUL_TILE_J right-hand tile across MATMUL_TILE_I rows in L2.
        for (int iBlock = 0; iBlock < rowCount;) {
            final int iLimit = rowCount - iBlock > MATMUL_TILE_I ? iBlock + MATMUL_TILE_I : rowCount;

            for (int jBlock = 0; jBlock < resultColumnCount;) {
                final int jLimit = resultColumnCount - jBlock > MATMUL_TILE_J ? jBlock + MATMUL_TILE_J : resultColumnCount;

                for (int kBlock = 0; kBlock < innerCount;) {
                    final int kLimit = innerCount - kBlock > MATMUL_TILE_K ? kBlock + MATMUL_TILE_K : innerCount;

                    for (int i = iBlock; i < iLimit; i++) {
                        final long[] row = left[i];
                        final long[] resultRow = result[i];

                        for (int k = kBlock; k < kLimit; k++) {
                            final long aik = row[k];

                            if (aik == 0) {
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

    /** Bound classification for {@link #matrixMultiplyExact(LongMatrix)}: at least one operand is all zeros. */
    private static final int PRODUCT_ALL_ZERO = 0;

    /** Bound classification for {@link #matrixMultiplyExact(LongMatrix)}: product provably cannot overflow {@code long}. */
    private static final int PRODUCT_CANNOT_OVERFLOW = 1;

    /** Bound classification for {@link #matrixMultiplyExact(LongMatrix)}: checked arithmetic is required. */
    private static final int PRODUCT_MAY_OVERFLOW = 2;

    /**
     * Multiplies this matrix by {@code other} and returns the exact {@code long} product.
     * The original matrices are not modified.
     *
     * <p>Overflow is determined solely by the exact mathematical dot product of each finished result cell,
     * not by intermediate products or partial sums. When operand magnitudes may exceed {@code long} during
     * summation, each dot product is accumulated in exact 160-bit signed two's-complement arithmetic
     * ({@link Math#multiplyHigh(long, long)} with unsigned 64-bit carry propagation) and checked against
     * the {@code long} range only after all {@code columnCount} terms have been summed. For example, the
     * product of {@code [[Long.MAX_VALUE, 1L, -1L]]} and {@code [[1L], [1L], [1L]]} returns
     * {@code [[Long.MAX_VALUE]]} rather than throwing on the intermediate sum {@code Long.MAX_VALUE + 1}.</p>
     *
     * <p>When the operands' magnitudes rule out any overflow ({@code columnCount * max|this| * max|other|}
     * fits in {@code long}), the product is delegated to the fast unchecked multiplication kernel, which yields
     * identical exact values.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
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
     * @param other the right operand; must be non-{@code null} and dimensionally compatible
     * @return the exact matrix product
     * @throws IllegalArgumentException if {@code other} is {@code null} or {@code columnCount != other.rowCount}
     * @throws ArithmeticException if any finished dot-product result cell does not fit in a {@code long}
     * @see #matrixMultiply(LongMatrix)
     * @see #addExact(LongMatrix)
     * @see #subtractExact(LongMatrix)
     */
    public LongMatrix matrixMultiplyExact(final LongMatrix other) throws IllegalArgumentException, ArithmeticException {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(columnCount == other.rowCount,
                "Matrix dimensions incompatible for multiplication: this is {}x{}, other is {}x{} (this.columnCount must equal other.rowCount)", rowCount,
                columnCount, other.rowCount, other.columnCount);

        final int resultColumnCount = other.columnCount;

        if (rowCount == 0 && resultColumnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        if (rowCount == 0 || columnCount == 0 || resultColumnCount == 0) {
            return wrapResult(new long[rowCount][resultColumnCount], resultColumnCount);
        }

        final long[][] otherArray = other.a;

        if (rowCount == 1 && resultColumnCount == 1) {
            final long cell = columnCount == 1 ? Math.multiplyExact(a[0][0], otherArray[0][0]) : multiplyExactVectorCell(a[0], otherArray, columnCount);
            return wrapResult(new long[][] { { cell } }, 1);
        }

        if (columnCount == 1) {
            // Every cell is a single product, so checking the extreme products decides overflow exactly, before
            // anything is allocated, and no wide accumulators are needed. When none overflows, the unchecked
            // product is already exact.
            if (!outerProductFitsInLong(a, otherArray[0])) {
                throw new ArithmeticException("long overflow");
            }

            return matrixMultiply(other);
        }

        if (resultColumnCount == 1) {
            // The right-hand column's largest magnitude bounds every product. Computed without copying the column.
            long minRhs = 0;
            long maxRhs = 0;

            for (int k = 0; k < columnCount; k++) {
                final long value = otherArray[k][0];
                minRhs = Math.min(minRhs, value);
                maxRhs = Math.max(maxRhs, value);
            }

            final long maxAbsRhs = minRhs == Long.MIN_VALUE ? -1 : Math.max(maxRhs, -minRhs);

            if (maxAbsRhs == 0) {
                return wrapResult(new long[rowCount][1], 1);
            }

            final int overflowBound = classifyProductOverflow(a, maxAbsRhs, columnCount);

            if (overflowBound == PRODUCT_ALL_ZERO) {
                return wrapResult(new long[rowCount][1], 1);
            }

            if (overflowBound == PRODUCT_CANNOT_OVERFLOW) {
                return matrixMultiply(other);
            }

            if (Matrices.shouldRunMatrixMultiplyInParallel(this, 1)) {
                // As in the sequential path below, a row is allocated only after its cell is computed, and workers stop
                // after the first overflow. The scheduler hands out blocks of thousands of rows: one task per row ran
                // over six times slower than the sequential product. The kernel needs no scratch.
                final long[][] result = new long[rowCount][];
                final java.util.concurrent.atomic.AtomicBoolean failed = new java.util.concurrent.atomic.AtomicBoolean();

                Matrices.matrixMultiplyExactInParallel(rowCount, 1, Long.BYTES, chunkWidth -> null,
                        (noScratch, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> {
                            for (int i = fromRowIndex; i < toRowIndex && !failed.get(); i++) {
                                final long cell;

                                try {
                                    cell = multiplyExactVectorCell(a[i], otherArray, columnCount);
                                } catch (final ArithmeticException e) {
                                    failed.set(true);
                                    throw e;
                                }

                                result[i] = new long[] { cell };
                            }
                        });

                return wrapResult(result, 1);
            }

            // Allocate each result row lazily after its exact dot product succeeds so an early overflow
            // avoids retaining an upfront row-per-element allocation.
            final long[][] result = new long[rowCount][];

            for (int i = 0; i < rowCount; i++) {
                result[i] = new long[] { multiplyExactVectorCell(a[i], otherArray, columnCount) };
            }

            return wrapResult(result, 1);
        }

        // Classify overflow BEFORE allocating result rows so an early overflow never retains an O(M * N) matrix.
        final int overflowBound = classifyProductOverflow(a, otherArray, columnCount);

        if (overflowBound == PRODUCT_ALL_ZERO) {
            return wrapResult(new long[rowCount][resultColumnCount], resultColumnCount);
        }

        if (overflowBound == PRODUCT_CANNOT_OVERFLOW) {
            return matrixMultiply(other);
        }

        if (Matrices.shouldRunMatrixMultiplyInParallel(this, resultColumnCount)) {
            return wrapResult(multiplyExactInParallel(a, otherArray, rowCount, columnCount, resultColumnCount), resultColumnCount);
        }

        return wrapResult(multiplyExactRows(a, otherArray, rowCount, columnCount, resultColumnCount), resultColumnCount);
    }

    /**
     * Returns whether every product {@code leftRows[i][0] * rightRow[j]} fits in a {@code long}. A product is linear in
     * each factor, so over the range of the left column and the range of the right row it is largest and smallest at
     * one of the four products of their extreme values. Those extremes are cells, so the check is exact: some product
     * overflows exactly when one of the four does.
     *
     * @param leftRows the left-hand rows, each of length {@code 1}; at least one
     * @param rightRow the only right-hand row; not empty
     * @return {@code true} if no product overflows {@code long}
     */
    private static boolean outerProductFitsInLong(final long[][] leftRows, final long[] rightRow) {
        long minLeft = leftRows[0][0];
        long maxLeft = minLeft;

        for (final long[] leftRow : leftRows) {
            minLeft = Math.min(minLeft, leftRow[0]);
            maxLeft = Math.max(maxLeft, leftRow[0]);
        }

        long minRight = rightRow[0];
        long maxRight = minRight;

        for (final long value : rightRow) {
            minRight = Math.min(minRight, value);
            maxRight = Math.max(maxRight, value);
        }

        return productFitsInLong(minLeft, minRight) && productFitsInLong(minLeft, maxRight) && productFitsInLong(maxLeft, minRight)
                && productFitsInLong(maxLeft, maxRight);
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

    /**
     * Classifies whether the matrix product of {@code left} and {@code right} is identically zero,
     * provably cannot overflow {@code long}, or requires wider exact accumulation.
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
     *         {@link #PRODUCT_CANNOT_OVERFLOW} if the product provably cannot overflow, or
     *         {@link #PRODUCT_MAY_OVERFLOW} if 160-bit exact accumulation is needed
     */
    private static int classifyProductOverflow(final long[][] left, final long[][] right, final int innerCount) {
        final long maxLeft = maxAbs(left);

        if (maxLeft == 0) {
            return PRODUCT_ALL_ZERO;
        }

        final long maxRight = left == right ? maxLeft : maxAbs(right);

        if (maxRight == 0) {
            return PRODUCT_ALL_ZERO;
        }

        if (maxLeft < 0 || maxRight < 0) {
            // -1 marks a Long.MIN_VALUE element; checking maxRight == 0 above first still lets
            // a Long.MIN_VALUE operand multiplied by an all-zero operand short-circuit safely to zero.
            return PRODUCT_MAY_OVERFLOW;
        }

        return maxLeft <= Long.MAX_VALUE / maxRight && maxLeft * maxRight <= Long.MAX_VALUE / innerCount ? PRODUCT_CANNOT_OVERFLOW : PRODUCT_MAY_OVERFLOW;
    }

    /**
     * Classifies overflow for {@code left * right} when the right operand's {@code maxAbs} has
     * already been computed (for example while scanning a single-column vector).
     *
     * @param left the left-hand rows
     * @param maxRight the precomputed {@code maxAbs} of the right operand, or {@code -1} if it contains {@code Long.MIN_VALUE}
     * @param innerCount the shared inner dimension; must be positive
     * @return {@link #PRODUCT_ALL_ZERO}, {@link #PRODUCT_CANNOT_OVERFLOW}, or {@link #PRODUCT_MAY_OVERFLOW}
     */
    private static int classifyProductOverflow(final long[][] left, final long maxRight, final int innerCount) {
        if (maxRight == 0) {
            return PRODUCT_ALL_ZERO;
        }

        final long maxLeft = maxAbs(left);

        if (maxLeft == 0) {
            return PRODUCT_ALL_ZERO;
        }

        if (maxLeft < 0 || maxRight < 0) {
            return PRODUCT_MAY_OVERFLOW;
        }

        return maxLeft <= Long.MAX_VALUE / maxRight && maxLeft * maxRight <= Long.MAX_VALUE / innerCount ? PRODUCT_CANNOT_OVERFLOW : PRODUCT_MAY_OVERFLOW;
    }

    /**
     * Returns the largest absolute value in {@code rows}, or {@code -1} if some element is
     * {@code Long.MIN_VALUE}, whose absolute value is not representable.
     *
     * @param rows the rows to scan
     * @return the largest absolute value, or {@code -1}
     */
    private static long maxAbs(final long[][] rows) {
        long min = 0;
        long max = 0;

        for (final long[] row : rows) {
            for (final long value : row) {
                min = Math.min(min, value);
                max = Math.max(max, value);
            }
        }

        return min == Long.MIN_VALUE ? -1 : Math.max(max, -min);
    }

    /**
     * Computes one exact dot-product cell for a single-column right-hand operand using a scalar
     * 160-bit signed two's-complement accumulator {@code (lo, hi, carry)} in local registers.
     *
     * @param leftRow the left-hand row
     * @param rightRows the single-column right-hand rows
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
            final long carry2 = (((sumHi1 & carry0) | ((sumHi1 | carry0) & ~newHi)) >>> 63);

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
     * Computes {@link #matrixMultiplyExact(LongMatrix)} rows sequentially with reusable 160-bit accumulators
     * and lazy per-row destination allocation so an early row overflow uses {@code O(rowCount + resultColumnCount)}
     * peak memory instead of {@code O(rowCount * resultColumnCount)}.
     *
     * @param leftRows the left-hand rows
     * @param rightRows the right-hand rows
     * @param rowCount the number of left-hand rows
     * @param innerCount the shared inner dimension
     * @param resultColumnCount the number of result columns
     * @return the exact product rows
     * @throws ArithmeticException if any finished result cell overflows {@code long}
     */
    private static long[][] multiplyExactRows(final long[][] leftRows, final long[][] rightRows, final int rowCount, final int innerCount,
            final int resultColumnCount) throws ArithmeticException {
        final long[][] result = new long[rowCount][];
        final long[] lo = new long[resultColumnCount];
        final long[] hi = new long[resultColumnCount];
        final int[] carry = new int[resultColumnCount];

        for (int i = 0; i < rowCount; i++) {
            if (i > 0) {
                java.util.Arrays.fill(lo, 0L);
                java.util.Arrays.fill(hi, 0L);
                java.util.Arrays.fill(carry, 0);
            }

            accumulateExactRow(leftRows[i], rightRows, lo, hi, carry, innerCount, resultColumnCount);

            for (int j = 0; j < resultColumnCount; j++) {
                final long signExt = lo[j] >> 63;

                if (hi[j] != signExt || carry[j] != (int) signExt) {
                    throw new ArithmeticException("long overflow");
                }
            }

            result[i] = i == rowCount - 1 ? lo : lo.clone();
        }

        return result;
    }

    /**
     * Computes {@link #matrixMultiplyExact(LongMatrix)} rows in parallel using per-block 160-bit accumulators.
     *
     * @param leftRows the left-hand rows
     * @param rightRows the right-hand rows
     * @param rowCount the number of left-hand rows
     * @param innerCount the shared inner dimension
     * @param resultColumnCount the number of result columns
     * @return the exact product rows
     * @throws ArithmeticException if any finished result cell overflows {@code long}
     */
    private static long[][] multiplyExactInParallel(final long[][] leftRows, final long[][] rightRows, final int rowCount, final int innerCount,
            final int resultColumnCount) throws ArithmeticException {
        // As in the sequential path, a cell is stored only once it is known to fit, and workers stop after the first
        // overflow. Matrices.matrixMultiplyExactInParallel bounds the rows in progress by a number of cells, and each
        // worker reuses one chunk of 160-bit accumulators, so neither depends on the processor count.
        final long[][] result = new long[rowCount][];
        final java.util.concurrent.atomic.AtomicBoolean failed = new java.util.concurrent.atomic.AtomicBoolean();

        Matrices.matrixMultiplyExactInParallel(rowCount, resultColumnCount, Long.BYTES, ExactChunkScratch::new,
                (scratch, fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex) -> {
                    for (int i = fromRowIndex; i < toRowIndex && !failed.get(); i++) {
                        multiplyExactRowBand(leftRows[i], rightRows, scratch, innerCount, result, i, resultColumnCount, fromColumnIndex, toColumnIndex, failed);
                    }
                });

        return result;
    }

    /**
     * Computes columns {@code [fromColumnIndex, toColumnIndex)} of row {@code rowIndex} of a parallel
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
            final java.util.concurrent.atomic.AtomicBoolean failed) throws ArithmeticException {
        final long[] lo = scratch.lo;
        final long[] hi = scratch.hi;
        final int[] carry = scratch.carry;
        long[] dstRow = null;

        // Stop between chunks once another worker has failed, before computing or allocating more of this band.
        for (int from = fromColumnIndex, width; from < toColumnIndex && !failed.get(); from += width) {
            width = Math.min(lo.length, toColumnIndex - from);
            java.util.Arrays.fill(lo, 0, width, 0L);
            java.util.Arrays.fill(hi, 0, width, 0L);
            java.util.Arrays.fill(carry, 0, width, 0);
            accumulateExactRowBand(leftRow, rightRows, lo, hi, carry, scratch.rightSlice, innerCount, from, width);

            for (int b = 0; b < width; b++) {
                final long signExt = lo[b] >> 63;

                if (hi[b] != signExt || carry[b] != (int) signExt) {
                    failed.set(true);
                    throw new ArithmeticException("long overflow");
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

            System.arraycopy(lo, 0, dstRow, from, width);
        }
    }

    /**
     * One worker's scratch for a parallel {@link #matrixMultiplyExact(LongMatrix)}: a chunk of 160-bit accumulators and
     * one right-hand row's slice (see {@link #accumulateExactRowBand}).
     */
    private static final class ExactChunkScratch {
        final long[] lo;
        final long[] hi;
        final int[] carry;
        final long[] rightSlice;

        ExactChunkScratch(final int chunkWidth) {
            lo = new long[chunkWidth];
            hi = new long[chunkWidth];
            carry = new int[chunkWidth];
            rightSlice = new long[chunkWidth];
        }
    }

    /**
     * Computes rows {@code [fromRowIndex, toRowIndex)} of a parallel {@link #addExact(LongMatrix)} or
     * {@link #subtractExact(LongMatrix)} in columns {@code [fromColumnIndex, toColumnIndex)}, allocating each result row as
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
     * @throws ArithmeticException if a sum or difference does not fit in a {@code long}
     */
    private static void addOrSubtractExactBlock(final long[][] left, final long[][] right, final boolean subtract, final long[][] result, final int columnCount,
            final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex) throws ArithmeticException {
        final boolean wholeRows = fromColumnIndex == 0 && toColumnIndex == columnCount;

        for (int i = fromRowIndex; i < toRowIndex; i++) {
            final long[] row = left[i];
            final long[] otherRow = right[i];
            final long[] dstRow = resultRow(result, i, columnCount, wholeRows, null);

            if (subtract) {
                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    dstRow[j] = Math.subtractExact(row[j], otherRow[j]);
                }
            } else {
                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    dstRow[j] = Math.addExact(row[j], otherRow[j]);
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
    private static long[] resultRow(final long[][] result, final int i, final int resultColumnCount, final boolean wholeRow,
            final java.util.concurrent.atomic.AtomicBoolean failed) {
        if (failed != null && failed.get()) {
            return null;
        }

        if (wholeRow) {
            final long[] row = new long[resultColumnCount];
            result[i] = row;
            return row;
        }

        // Most calls find the row allocated, so they skip the lock: a row read without it is the published one or null,
        // and its zeroed elements are visible either way (default values are visible to every thread).
        final long[] allocated = result[i];

        if (allocated != null) {
            return allocated;
        }

        synchronized (result) {
            if (failed != null && failed.get()) {
                return null;
            }

            long[] row = result[i];

            if (row == null) {
                row = new long[resultColumnCount];
                result[i] = row;
            }

            return row;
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
     * @param lo low 64 bits of each 160-bit accumulator (zero on entry)
     * @param hi middle 64 bits of each 160-bit accumulator (zero on entry)
     * @param carry signed top 32 bits of each 160-bit accumulator (zero on entry)
     * @param innerCount the shared inner dimension
     * @param resultColumnCount the number of result columns
     */
    private static void accumulateExactRow(final long[] leftRow, final long[][] rightRows, final long[] lo, final long[] hi, final int[] carry,
            final int innerCount, final int resultColumnCount) {
        for (int k = 0; k < innerCount; k++) {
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
                final long carry2 = (((sumHi1 & carry0) | ((sumHi1 | carry0) & ~newHi)) >>> 63);

                lo[j] = newLo;
                hi[j] = newHi;
                carry[j] += prodSign + (int) (carry1 + carry2);
            }
        }
    }

    /**
     * Accumulates one left-hand row's exact mathematical dot products for column band
     * {@code [fromColumnIndex, fromColumnIndex + bandWidth)} into 160-bit accumulators {@code (lo, hi, carry)}. Unless the
     * band starts at column {@code 0}, each right-hand row's slice is first copied into {@code rightSlice}, so the loop
     * indexes every array from {@code 0}: indexing the right-hand rows at an offset instead ran about 1.4x slower.
     *
     * @param leftRow the left-hand row
     * @param rightRows the right-hand matrix rows
     * @param lo low 64 bits of each band accumulator (zero on entry)
     * @param hi middle 64 bits of each band accumulator (zero on entry)
     * @param carry signed top 32 bits of each band accumulator (zero on entry)
     * @param rightSlice a buffer of at least {@code bandWidth} elements for one right-hand row's slice, unless
     *        {@code fromColumnIndex} is {@code 0}
     * @param innerCount the shared inner dimension
     * @param fromColumnIndex starting column index of the band
     * @param bandWidth number of columns in the band
     */
    private static void accumulateExactRowBand(final long[] leftRow, final long[][] rightRows, final long[] lo, final long[] hi, final int[] carry,
            final long[] rightSlice, final int innerCount, final int fromColumnIndex, final int bandWidth) {
        for (int k = 0; k < innerCount; k++) {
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
                final long prodHi = Math.multiplyHigh(aik, bkj);
                final int prodSign = (int) (prodHi >> 63);

                final long prevLo = lo[b];
                final long newLo = prevLo + prodLo;
                final long carry0 = (((prevLo & prodLo) | ((prevLo | prodLo) & ~newLo)) >>> 63);
                final long prevHi = hi[b];
                final long sumHi1 = prevHi + prodHi;
                final long carry1 = (((prevHi & prodHi) | ((prevHi | prodHi) & ~sumHi1)) >>> 63);
                final long newHi = sumHi1 + carry0;
                final long carry2 = (((sumHi1 & carry0) | ((sumHi1 | carry0) & ~newHi)) >>> 63);

                lo[b] = newLo;
                hi[b] = newHi;
                carry[b] += prodSign + (int) (carry1 + carry2);
            }
        }
    }

    /**
     * Converts this primitive long matrix to a boxed {@link Matrix Matrix&lt;Long&gt;}.
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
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
     * @return a new {@link Matrix Matrix&lt;Long&gt;} containing the same values as boxed {@code Long} instances
     * @see #unbox(Matrix)
     */
    public Matrix<Long> boxed() {
        final Long[][] c = new Long[rowCount][columnCount];

        if (!isEmpty()) {
            if (Matrices.shouldRunInParallel(this, elementCount / BOXED_CELLS_PER_WORK_UNIT)) {
                // Object[] reference slots are 4 bytes under Compressed OOPs; sizing bands for 4-byte elements prevents false sharing.
                Matrices.forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int i = fromRow; i < toRow; i++) {
                        final long[] aa = a[i];
                        final Long[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = aa[j]; // NOSONAR
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final long[] aa = a[i];
                    final Long[] cc = c[i];

                    for (int j = 0; j < columnCount; j++) {
                        cc[j] = aa[j]; // NOSONAR
                    }
                }
            }
        }

        return Matrix.newResult(c, Long.class, columnCount);
    }

    /**
     * Converts this {@code long} matrix to an {@link IntMatrix}.
     * Each long value is narrowed to int by a Java primitive narrowing cast, which discards
     * all but the low-order 32 bits (per JLS §5.1.3).
     *
     * <p><b>&#9888;&#65039; Warning:</b> This is a narrowing conversion that may lose information.
     * Values outside the int range ({@code Integer.MIN_VALUE} to {@code Integer.MAX_VALUE})
     * wrap around modulo 2<sup>32</sup> rather than being clamped; the resulting int may have a
     * different sign than the original long (e.g. {@code (int) Long.MAX_VALUE} is {@code -1}).</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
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
     * LongMatrix.empty().toIntMatrix().isEmpty(); // returns true
     * }</pre>
     *
     * @return a new {@link IntMatrix} with the narrowed values
     * @see #mapToInt(Throwables.LongToIntFunction)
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
                        final long[] aa = a[i];
                        final int[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = (int) aa[j];
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final long[] aa = a[i];
                    final int[] cc = c[i];

                    for (int j = 0; j < columnCount; j++) {
                        cc[j] = (int) aa[j];
                    }
                }
            }
        }

        return IntMatrix.wrapResult(c, columnCount);
    }

    /**
     * Converts this {@code long} matrix to a {@link FloatMatrix}.
     * Each long value is converted to float by Java's standard {@code long}-to-{@code float} widening
     * primitive conversion (which may lose precision despite being a widening conversion).
     *
     * <p><b>&#9888;&#65039; Warning:</b> Precision loss may occur for large long values. The {@code float} type has
     * only 24 bits of significand precision, so long values with absolute values greater than 2<sup>24</sup>
     * ({@code 16_777_216}) may be rounded.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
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
     * @return a new {@link FloatMatrix} with the converted values
     * @see FloatMatrix#from(long[]...)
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
                        final long[] aa = a[i];
                        final float[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = aa[j]; // NOSONAR
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final long[] aa = a[i];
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
     * Converts this {@code long} matrix to a {@link DoubleMatrix}.
     * Each long value is converted to double by Java's standard {@code long}-to-{@code double} widening
     * primitive conversion (which may lose precision despite being a widening conversion).
     *
     * <p><b>&#9888;&#65039; Warning:</b> Precision loss may occur for large long values. The {@code double} type has
     * only 53 bits of significand precision, so long values with absolute values greater than 2<sup>53</sup>
     * ({@code 9_007_199_254_740_992}) may be rounded.</p>
     *
     * <p>The operation may be performed in parallel for large matrices.</p>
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
     * @return a new {@link DoubleMatrix} with the converted values
     * @see #mapToDouble(Throwables.LongToDoubleFunction)
     * @see DoubleMatrix#from(long[]...)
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
                        final long[] aa = a[i];
                        final double[] cc = c[i];

                        for (int j = fromCol; j < toCol; j++) {
                            cc[j] = aa[j]; // NOSONAR
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final long[] aa = a[i];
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
     * subtraction, consider using the dedicated methods {@link #add(LongMatrix)} and {@link #subtract(LongMatrix)};
     * for the linear-algebra matrix product (which is not an element-wise operation), use {@link #matrixMultiply(LongMatrix)}.</p>
     *
     * <p>The operation may be performed in parallel for large matrices to improve performance. When executed sequentially,
     * elements are processed in row-major order; when parallelized, the encounter order is unspecified and the supplied
     * function must be thread-safe. Creates a new matrix; the original matrices are not modified.</p>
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
     * @param <E> the type of exception that the zip function may throw
     * @param other the second matrix (must have the same dimensions as this matrix)
     * @param zipFunction the binary operator to apply to corresponding elements; receives the
     *                    element from this matrix as first argument and the element from
     *                    {@code other} as second argument
     * @return a new {@code LongMatrix} with the results of the element-wise operation
     * @throws IllegalArgumentException if {@code other} is {@code null} or its shape differs from this matrix's shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while combining values at a matrix position
     * @see #zipWith(LongMatrix, LongMatrix, Throwables.LongTernaryOperator)
     */
    public <E extends Exception> LongMatrix zipWith(final LongMatrix other, final Throwables.LongBinaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot zip matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        final long[][] result = new long[rowCount][columnCount];

        if (isEmpty()) {
            return wrapResult(result, columnCount);
        }

        final long[][] b = other.a;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] row = a[i];
                    final long[] otherRow = b[i];
                    final long[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsLong(row[j], otherRow[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final long[] row = a[i];
                final long[] otherRow = b[i];
                final long[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = zipFunction.applyAsLong(row[j], otherRow[j]);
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
     * <p>The operation may be performed in parallel for large matrices to improve performance. When executed sequentially,
     * elements are processed in row-major order; when parallelized, the encounter order is unspecified and the supplied
     * function must be thread-safe. Creates a new matrix; the original matrices are not modified.</p>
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
     * @param <E> the type of exception that the zip function may throw
     * @param other the second matrix (must have the same dimensions as this matrix)
     * @param third the third matrix (must have the same dimensions as this matrix)
     * @param zipFunction the ternary operator to apply to corresponding elements; receives the
     *                    element from this matrix as first argument, the element from
     *                    {@code other} as second argument, and the element from {@code third}
     *                    as third argument
     * @return a new {@code LongMatrix} with the results of the element-wise operation
     * @throws IllegalArgumentException if {@code other} is {@code null} or its shape differs from this matrix's shape,
     *         if {@code third} is {@code null} or its shape differs from this matrix's shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while combining values at a matrix position
     * @see #zipWith(LongMatrix, Throwables.LongBinaryOperator)
     */
    public <E extends Exception> LongMatrix zipWith(final LongMatrix other, final LongMatrix third, final Throwables.LongTernaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        N.checkArgNotNull(other, cs.other);
        N.checkArgument(isSameShape(other), "Cannot zip matrices with different shapes: this is {}x{} but other is {}x{}", rowCount, columnCount,
                other.rowCount, other.columnCount);
        N.checkArgNotNull(third, cs.third);
        N.checkArgument(isSameShape(third), "Cannot zip matrices with different shapes: this is {}x{} but third is {}x{}", rowCount, columnCount,
                third.rowCount, third.columnCount);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        if (rowCount == 0 && columnCount == 0) {
            return EMPTY_LONG_MATRIX;
        }

        final long[][] result = new long[rowCount][columnCount];

        if (isEmpty()) {
            return wrapResult(result, columnCount);
        }

        final long[][] b = other.a;
        final long[][] c = third.a;

        if (Matrices.shouldRunInParallel(this)) {
            Matrices.forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    final long[] row = a[i];
                    final long[] otherRow = b[i];
                    final long[] thirdRow = c[i];
                    final long[] resultRow = result[i];

                    for (int j = fromCol; j < toCol; j++) {
                        resultRow[j] = zipFunction.applyAsLong(row[j], otherRow[j], thirdRow[j]);
                    }
                }
            });
        } else {
            for (int i = 0; i < rowCount; i++) {
                final long[] row = a[i];
                final long[] otherRow = b[i];
                final long[] thirdRow = c[i];
                final long[] resultRow = result[i];

                for (int j = 0; j < columnCount; j++) {
                    resultRow[j] = zipFunction.applyAsLong(row[j], otherRow[j], thirdRow[j]);
                }
            }
        }

        return wrapResult(result, columnCount);
    }

    /**
     * Returns the {@code min(rowCount, columnCount)} main-diagonal elements.
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does
     * not snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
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
     * @return a LongStream of {@code min(rowCount, columnCount)} main-diagonal elements,
     *         empty when either dimension is zero
     */
    @Override
    public LongStream mainDiagonalStream() {
        if (isEmpty()) {
            return LongStream.empty();
        }

        return LongStream.of(mainDiagonalIterator(a, diagonalLength()));
    }

    /**
     * Creates a static main-diagonal iterator that captures only the backing row array (never
     * {@code LongMatrix.this}) and releases it upon exhaustion.
     *
     * @param backingRows the matrix's backing rows array
     * @param toIndex the number of diagonal elements ({@code min(rowCount, columnCount)})
     * @return a {@link LongIteratorEx} traversing the main diagonal
     */
    private static LongIteratorEx mainDiagonalIterator(final long[][] backingRows, final int toIndex) {
        return new RowsBackedLongIterator(backingRows) {
            private int cursor = 0;

            @Override
            public boolean hasNext() {
                return cursor < toIndex;
            }

            /**
             * Returns the next item in this iterator's traversal.
             *
             * @return the next item
             * @throws NoSuchElementException if no items remain in this iterator
             */
            @Override
            public long nextLong() throws NoSuchElementException {
                if (cursor >= toIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int idx = cursor++;
                final long result = rows[idx][idx];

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

                if (n >= toIndex - cursor) {
                    cursor = toIndex;
                    rows = null;
                } else {
                    cursor += (int) n;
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
            public long[] toArray() {
                final int start = cursor;
                final int len = toIndex - start;

                if (len == 0) {
                    return new long[0];
                }

                final long[] result = new long[len];
                final long[][] backing = rows;

                for (int i = 0; i < len; i++) {
                    final int idx = start + i;
                    result[i] = backing[idx][idx];
                }

                cursor = toIndex;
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
     * Returns the {@code min(rowCount, columnCount)} anti-diagonal elements, beginning at the upper-right corner.
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does
     * not snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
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
     * @return a LongStream of {@code min(rowCount, columnCount)} anti-diagonal elements,
     *         empty when either dimension is zero
     */
    @Override
    public LongStream antiDiagonalStream() {
        if (isEmpty()) {
            return LongStream.empty();
        }

        return LongStream.of(antiDiagonalIterator(a, diagonalLength(), columnCount));
    }

    /**
     * Creates a static anti-diagonal iterator that captures only the backing row array (never
     * {@code LongMatrix.this}) and releases it upon exhaustion.
     *
     * @param backingRows the matrix's backing rows array
     * @param toIndex the number of diagonal elements ({@code min(rowCount, columnCount)})
     * @param columnCount the matrix's column count
     * @return a {@link LongIteratorEx} traversing the anti-diagonal
     */
    private static LongIteratorEx antiDiagonalIterator(final long[][] backingRows, final int toIndex, final int columnCount) {
        return new RowsBackedLongIterator(backingRows) {
            private int cursor = 0;

            @Override
            public boolean hasNext() {
                return cursor < toIndex;
            }

            /**
             * Returns the next item in this iterator's traversal.
             *
             * @return the next item
             * @throws NoSuchElementException if no items remain in this iterator
             */
            @Override
            public long nextLong() throws NoSuchElementException {
                if (cursor >= toIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int idx = cursor++;
                final long result = rows[idx][columnCount - idx - 1];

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

                if (n >= toIndex - cursor) {
                    cursor = toIndex;
                    rows = null;
                } else {
                    cursor += (int) n;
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
            public long[] toArray() {
                final int start = cursor;
                final int len = toIndex - start;

                if (len == 0) {
                    return new long[0];
                }

                final long[] result = new long[len];
                final long[][] backing = rows;
                final int lastCol = columnCount - 1;

                for (int i = 0; i < len; i++) {
                    final int idx = start + i;
                    result[i] = backing[idx][lastCol - idx];
                }

                cursor = toIndex;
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
     * Returns a stream of all elements in this matrix, traversed in row-major order (left to right, top to bottom).
     * Elements are streamed row by row from the top-left corner to the bottom-right corner.
     *
     * <p>This method is useful for processing all matrix elements sequentially
     * without concern for their row/column positions. The stream supports all
     * standard LongStream operations including sum, average, filter, map, etc.</p>
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does
     * not snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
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
     * @return a LongStream of all elements in row-major order, or an empty stream if the matrix is empty
     */
    @Override
    public LongStream rowMajorStream() {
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
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does
     * not snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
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
     * @return a LongStream of elements from the specified row range, or an empty stream if the range or matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount}, or {@code fromRowIndex > toRowIndex}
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
                final long[] c = new long[len];

                if (len == 0) {
                    return c;
                }

                final long[][] backing = rows;
                int k = 0;
                int row = i;
                int col = j;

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

                i = row;
                j = col;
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
     * Returns a stream of all elements in this matrix, traversed in column-major order (top to bottom, left to right).
     * Elements are streamed column by column from the top-left corner to the bottom-right corner.
     *
     * <p>This method provides an alternative way to iterate through matrix
     * elements compared to the row-major order of {@link #rowMajorStream()}.</p>
     *
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does
     * not snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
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
     * @return a LongStream of all elements in column-major order, or an empty stream if the matrix is empty
     */
    @Override
    public LongStream columnMajorStream() {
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
     * <p>The stream reads this matrix's live backing storage as elements are consumed; it does
     * not snapshot cell values. Changes made before an element is read are visible in the traversal.</p>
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
     * @return a LongStream of elements from the specified column range in column-major order,
     *         or an empty stream if the range or matrix is empty
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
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
                    // Cache-blocked 32x32 tiling reads contiguous row segments while writing column-major output.
                    for (int rowBlock = 0; rowBlock < rowCount;) {
                        final int rowLimit = rowCount - rowBlock > TRANSPOSE_TILE_SIZE ? rowBlock + TRANSPOSE_TILE_SIZE : rowCount;

                        for (int colBlock = startCol; colBlock < toColumnIndex;) {
                            final int colLimit = toColumnIndex - colBlock > TRANSPOSE_TILE_SIZE ? colBlock + TRANSPOSE_TILE_SIZE : toColumnIndex;
                            final int baseOffset = k + (colBlock - startCol) * rowCount + rowBlock;

                            for (int r = rowBlock; r < rowLimit; r++) {
                                final long[] srcRow = backing[r];
                                int dst = baseOffset + (r - rowBlock);

                                for (int col = colBlock; col < colLimit; col++) {
                                    c[dst] = srcRow[col];
                                    dst += rowCount;
                                }
                            }

                            colBlock = colLimit;
                        }

                        rowBlock = rowLimit;
                    }
                } else if (rowCount == 1 && fullCols > 0) {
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
     * Returns a stream of LongStream objects, where each LongStream represents a complete row.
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
     * row remain visible until the corresponding elements are consumed.</p>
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
     * @return a Stream of LongStream objects, one for each row in the matrix,
     *         or an empty stream when there are no rows (an {@code N x 0} matrix still yields one
     *         empty stream per row)
     * @see #rowMajorStream(int, int)
     */
    @Override
    public Stream<LongStream> rowStreams() {
        return rowStreams(0, rowCount);
    }

    /**
     * Returns a stream of LongStream objects for a range of rows.
     * Each LongStream in the result represents a complete row within the specified range.
     *
     * <p>This method allows for processing a subset of rows while maintaining the
     * ability to work with complete rows as individual streams.</p>
     *
     * <p>Each inner stream binds to the backing row selected when that inner stream is produced.
     * Later row swaps do not retarget an already produced row stream; cell changes in its backing
     * row remain visible until the corresponding elements are consumed.</p>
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
     * @return a Stream of LongStream objects, one per selected row; empty only when the range
     *         is empty, with an empty inner stream for each row of an {@code N x 0} matrix
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code toRowIndex > rowCount},
     *         or {@code fromRowIndex > toRowIndex}
     */
    @Override
    public Stream<LongStream> rowStreams(final int fromRowIndex, final int toRowIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, rowCount);

        if (fromRowIndex == toRowIndex) {
            return Stream.empty();
        }

        if (columnCount == 0) {
            return emptyInnerStreams(toRowIndex - fromRowIndex, LongStream.class, LongStream::empty);
        }

        return Stream.of(rowStreamIterator(a, fromRowIndex, toRowIndex));
    }

    /**
     * Creates a static iterator yielding one {@link LongStream} per row in {@code [fromRowIndex, toRowIndex)} of a
     * matrix with at least one column ({@code rowStreams} serves {@code N x 0} matrices without it). Captures only
     * {@code backingRows} and clears it upon exhaustion.
     *
     * @param backingRows the matrix's backing rows array
     * @param fromRowIndex the starting row index (inclusive)
     * @param toRowIndex the ending row index (exclusive)
     * @return an {@link ObjIteratorEx} of per-row {@link LongStream} instances
     */
    private static ObjIteratorEx<LongStream> rowStreamIterator(final long[][] backingRows, final int fromRowIndex, final int toRowIndex) {
        return new RowsBackedObjIterator<>(backingRows) {
            private int cursor = fromRowIndex;

            @Override
            public boolean hasNext() {
                return cursor < toRowIndex;
            }

            /**
             * Returns the next item in this iterator's traversal.
             *
             * @return the next item
             * @throws NoSuchElementException if no items remain in this iterator
             */
            @Override
            public LongStream next() throws NoSuchElementException {
                if (cursor >= toRowIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int idx = cursor++;
                final LongStream result = LongStream.of(rows[idx]);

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

                if (n >= toRowIndex - cursor) {
                    cursor = toRowIndex;
                    rows = null;
                } else {
                    cursor += (int) n;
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
            public List<LongStream> toList() {
                final int len = toRowIndex - cursor;
                final List<LongStream> result = new ArrayList<>(len);
                final long[][] backing = rows;

                for (int idx = cursor; idx < toRowIndex; idx++) {
                    result.add(LongStream.of(backing[idx]));
                }

                cursor = toRowIndex;
                rows = null;
                return result;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <A> A[] toArray(A[] c) throws NullPointerException, ArrayStoreException {
                final int start = cursor;
                final int len = toRowIndex - start;
                final long[][] backing = rows;
                c = prepareStreamArray(c, len, LongStream.class, () -> LongStream.of(backing[start]));

                if (len > 0) {
                    for (int k = 0; k < len; k++) {
                        c[k] = (A) LongStream.of(backing[start + k]);
                    }

                    cursor = toRowIndex;
                    rows = null;
                }

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }
        };
    }

    /**
     * Returns a stream of LongStream objects, where each LongStream represents a complete column.
     * This creates a stream of streams, allowing for column-by-column processing of the matrix.
     *
     * <p>This method is useful for operations that need to process
     * entire columns as units, such as column-wise statistics, transformations, or filtering
     * columns based on conditions.</p>
     *
     * <p>This yields one stream per column. To instead stream the elements of a single column as one
     * flat stream, use {@link #columnMajorStream(int, int) columnMajorStream(columnIndex, columnIndex + 1)}.</p>
     *
     * <p>Each inner stream reads its column from this matrix as it is consumed, so cell changes
     * and row swaps made before an element is read are visible. No cell values are snapshotted.</p>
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
     * @return a Stream of LongStream objects, one for each column in the matrix,
     *         or an empty stream when there are no columns (a {@code 0 x N} matrix still yields one
     *         empty stream per column)
     * @see #columnMajorStream(int, int)
     */
    @Override
    public Stream<LongStream> columnStreams() {
        return columnStreams(0, columnCount);
    }

    /**
     * Returns a stream of LongStream objects for a range of columns.
     * Each LongStream in the result represents a complete column within the specified range.
     *
     * <p>This method allows for processing a subset of columns
     * while maintaining the ability to work with complete columns as individual streams.</p>
     *
     * <p>Each inner stream reads its column from this matrix as it is consumed, so cell changes
     * and row swaps made before an element is read are visible. No cell values are snapshotted.</p>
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
     * @return a Stream of LongStream objects, one per selected column; empty only when the range
     *         is empty, with an empty inner stream for each column of a {@code 0 x N} matrix
     * @throws IndexOutOfBoundsException if {@code fromColumnIndex < 0}, {@code toColumnIndex > columnCount},
     *         or {@code fromColumnIndex > toColumnIndex}
     */
    @Override
    public Stream<LongStream> columnStreams(final int fromColumnIndex, final int toColumnIndex) throws IndexOutOfBoundsException {
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, columnCount);

        if (fromColumnIndex == toColumnIndex) {
            return Stream.empty();
        }

        if (rowCount == 0) {
            return emptyInnerStreams(toColumnIndex - fromColumnIndex, LongStream.class, LongStream::empty);
        }

        return Stream.of(columnStreamIterator(a, rowCount, fromColumnIndex, toColumnIndex));
    }

    /**
     * Creates a static iterator yielding one {@link LongStream} per column in {@code [fromColumnIndex, toColumnIndex)} of
     * a matrix with at least one row ({@code columnStreams} serves {@code 0 x N} matrices without it). Captures only
     * {@code backingRows} and clears it upon exhaustion.
     *
     * @param backingRows the matrix's backing rows array
     * @param rowCount the matrix's row count; positive
     * @param fromColumnIndex the starting column index (inclusive)
     * @param toColumnIndex the ending column index (exclusive)
     * @return an {@link ObjIteratorEx} of per-column {@link LongStream} instances
     */
    private static ObjIteratorEx<LongStream> columnStreamIterator(final long[][] backingRows, final int rowCount, final int fromColumnIndex,
            final int toColumnIndex) {
        return new RowsBackedObjIterator<>(backingRows) {
            private int cursor = fromColumnIndex;

            @Override
            public boolean hasNext() {
                return cursor < toColumnIndex;
            }

            /**
             * Returns the next item in this iterator's traversal.
             *
             * @return the next item
             * @throws NoSuchElementException if no items remain in this iterator
             */
            @Override
            public LongStream next() throws NoSuchElementException {
                if (cursor >= toColumnIndex) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final int col = cursor++;
                final LongStream result = columnStream(rows, rowCount, col);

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

                if (n >= toColumnIndex - cursor) {
                    cursor = toColumnIndex;
                    rows = null;
                } else {
                    cursor += (int) n;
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
            public List<LongStream> toList() {
                final int len = toColumnIndex - cursor;
                final List<LongStream> result = new ArrayList<>(len);
                final long[][] backing = rows;

                for (int col = cursor; col < toColumnIndex; col++) {
                    result.add(columnStream(backing, rowCount, col));
                }

                cursor = toColumnIndex;
                rows = null;
                return result;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <A> A[] toArray(A[] c) throws NullPointerException, ArrayStoreException {
                final int start = cursor;
                final int len = toColumnIndex - start;
                final long[][] backing = rows;
                c = prepareStreamArray(c, len, LongStream.class, () -> columnStream(backing, rowCount, start));

                if (len > 0) {
                    for (int k = 0; k < len; k++) {
                        c[k] = (A) columnStream(backing, rowCount, start + k);
                    }

                    cursor = toColumnIndex;
                    rows = null;
                }

                if (c.length > len) {
                    c[len] = null;
                }

                return c;
            }
        };
    }

    /**
     * Returns a live {@link LongStream} over the elements in {@code columnIndex}.
     *
     * @param backingRows the matrix's backing rows array
     * @param rowCount the matrix's row count
     * @param columnIndex the validated column index
     * @return a stream traversing rows {@code 0..rowCount - 1} at {@code columnIndex}, or an empty stream when {@code rowCount == 0}
     */
    private static LongStream columnStream(final long[][] backingRows, final int rowCount, final int columnIndex) {
        if (rowCount == 0) {
            return LongStream.empty();
        }

        return LongStream.of(new RowsBackedLongIterator(backingRows) {
            private int cursor = 0;

            @Override
            public boolean hasNext() {
                return cursor < rowCount;
            }

            /**
             * Returns the next item in this iterator's traversal.
             *
             * @return the next item
             * @throws NoSuchElementException if no items remain in this iterator
             */
            @Override
            public long nextLong() throws NoSuchElementException {
                if (cursor >= rowCount) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final long result = rows[cursor++][columnIndex];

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

                if (n >= rowCount - cursor) {
                    cursor = rowCount;
                    rows = null;
                } else {
                    cursor += (int) n;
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
            public long[] toArray() {
                final int start = cursor;
                final int len = rowCount - start;

                if (len == 0) {
                    return new long[0];
                }

                final long[] result = new long[len];
                final long[][] backing = rows;

                for (int i = 0; i < len; i++) {
                    result[i] = backing[start + i][columnIndex];
                }

                cursor = rowCount;
                rows = null;
                return result;
            }

            @Override
            public LongList toList() {
                return LongList.of(toArray());
            }
        });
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
    protected int length(final long[] row) {
        return row == null ? 0 : row.length;
    }

    /**
     * Performs the specified action for each element in this matrix.
     * Elements are processed in row-major order (row by row, left to right) when executed sequentially.
     *
     * <p>The operation may be parallelized internally for large matrices to improve performance,
     * based on internal heuristics. If parallelized, the order of execution is not guaranteed,
     * but each element is processed exactly once when this method completes normally.
     * If the action throws, processing may stop before all elements are visited. If parallelized,
     * {@code action} must be thread-safe.</p>
     *
     * <p><b>Note:</b> This method is for side-effect operations only (like printing, collecting,
     * or accumulating). Use {@link #map(Throwables.LongUnaryOperator)} to create a transformed matrix,
     * or {@link #updateAll(Throwables.LongUnaryOperator)} to modify this matrix in place.</p>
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
     * @param <E> the type of exception that the action may throw
     * @param action the action to be performed for each element; receives each element value
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a matrix element
     * @see #forEach(int, int, int, int, Throwables.LongConsumer)
     */
    public <E extends Exception> void forEach(final Throwables.LongConsumer<E> action) throws IllegalArgumentException, E {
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
     * visited is unspecified and the action must be thread-safe. Each selected element is visited
     * exactly once when this method completes normally; an exception can leave some elements unvisited.</p>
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
     * @throws E if {@code action} throws while processing an element in the selected region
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
            Matrices.forEachBlockInParallel(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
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
        if (rowCount == 0) {
            return "[]";
        }

        final StringBuilder sb = Objectory.createStringBuilder(estimateStringCapacity(rowCount, elementCount, 8));

        try {
            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    sb.append(ARRAY_PRINT_SEPARATOR);
                }

                final long[] row = a[i];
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
     * LongMatrix matrix1 = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * LongMatrix matrix2 = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * boolean sameHash = matrix1.hashCode() == matrix2.hashCode(); // true (equal content)
     *
     * LongMatrix different = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 5L}});
     * boolean sameHashForDifferentContent = matrix1.hashCode() == different.hashCode(); // false for these values
     * LongMatrix.empty().hashCode();                                                    // returns a stable hash for the empty matrix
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

        for (final long[] row : a) {
            result = 31 * result + java.util.Arrays.hashCode(row);
        }

        return result;
    }

    /**
     * Compares this matrix to the specified object for equality.
     * Returns {@code true} if the given object is also a {@code LongMatrix} with the same dimensions
     * and all corresponding elements are equal. Returns {@code false} for any other type
     * (including primitive matrices of different element types).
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
     * @param obj the object to compare with; may be {@code null}
     * @return {@code true} if {@code obj} is a {@code LongMatrix} with identical shape and elements,
     *         {@code false} otherwise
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
     * Returns a string representation of this matrix in a compact two-dimensional array format.
     * The output shows all matrix elements with rows enclosed in brackets and
     * elements separated by commas and spaces. Any zero-row matrix ({@code 0 x 0} or {@code 0 x N})
     * renders as {@code "[]"}, while an {@code N x 0} matrix renders {@code N} empty bracket pairs
     * inside the outer brackets (for example {@code "[[], []]"} for {@code 2 x 0}).
     *
     * <p>The format is suitable for debugging and logging. For pretty-printed output
     * with each row on a separate line, use {@link #println()} instead.</p>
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
     * @return a string representation of this matrix in two-dimensional array format
     * @see #println()
     */
    @Override
    public String toString() {
        if (rowCount == 0) {
            return "[]";
        }

        final StringBuilder sb = Objectory.createStringBuilder(estimateStringCapacity(rowCount, elementCount, 8));

        try {
            sb.append('[');

            for (int i = 0; i < rowCount; i++) {
                if (i > 0) {
                    sb.append(", ");
                }

                final long[] row = a[i];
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
     */
    private abstract static class RowsBackedLongIterator extends LongIteratorEx {
        /** The backing rows, or {@code null} once the iterator no longer needs them. */
        long[][] rows;

        RowsBackedLongIterator(final long[][] rows) {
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
        long[][] rows;

        RowsBackedObjIterator(final long[][] rows) {
            this.rows = rows;
        }
    }
}
