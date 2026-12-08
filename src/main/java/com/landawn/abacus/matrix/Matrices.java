/*
 * Copyright (C) 2020 HaiYang Li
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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntFunction;
import java.util.function.IntPredicate;

import com.landawn.abacus.annotation.MayReturnNull;
import com.landawn.abacus.logging.Logger;
import com.landawn.abacus.logging.LoggerFactory;
import com.landawn.abacus.util.ClassUtil;
import com.landawn.abacus.util.ExceptionUtil;
import com.landawn.abacus.util.IntList;
import com.landawn.abacus.util.InternalUtil;
import com.landawn.abacus.util.N;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.stream.IntIteratorEx;
import com.landawn.abacus.util.stream.IntStream;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

/**
 * Utility and policy holder shared by the matrix implementations in this package.
 *
 * <p>This class is non-instantiable and exposes static helpers for:</p>
 * <ul>
 * <li>Configuring and querying the per-thread {@link ParallelMode} that drives automatic
 *     parallelization decisions for matrix operations ({@link #getParallelMode()},
 *     {@link #setParallelMode(ParallelMode)},
 *     {@link #runWithParallelMode(ParallelMode, Throwables.Runnable)},
 *     {@link #callWithParallelMode(ParallelMode, Throwables.Supplier)}, and
 *     {@link #shouldRunInParallel(AbstractMatrix, long)}).</li>
 * <li>Shape-checking utilities ({@link #isSameShape(AbstractMatrix, AbstractMatrix)} and overloads).</li>
 * <li>Index traversal helpers ({@link #forEachIndices(int, int, Throwables.IntBiConsumer, boolean) forEachIndices},
 *     {@link #mapIndices(int, int, Throwables.IntBiFunction, boolean) mapIndices}, and
 *     {@link #mapIndicesToInt(int, int, Throwables.IntBinaryOperator, boolean) mapIndicesToInt}).</li>
 * <li>A Cartesian product helper
 *     ({@link #forEachCartesianIndices(AbstractMatrix, AbstractMatrix, Throwables.IntTriConsumer) forEachCartesianIndices})
 *     used to express matrix multiplication; the product arithmetic itself lives on the matrix classes.</li>
 * <li>n-ary stacking helpers ({@link #stackVertically(Collection)}, {@link #stackVertically(Collection, Class)},
 *     {@link #stackHorizontally(Collection)}, and {@link #stackHorizontally(Collection, Class)}).</li>
 * <li>Element-wise zipping helpers across the various typed matrices ({@link ByteMatrix}, {@link IntMatrix},
 *     {@link LongMatrix}, {@link DoubleMatrix}, and the generic {@link Matrix}).</li>
 * </ul>
 *
 * <p>The {@code zip}, {@code zipToInt}, {@code zipToLong}, {@code zipToDouble}, and {@code zipToObj}
 * methods here are the static, multi-matrix counterparts to the instance {@code zipWith} methods on the
 * individual matrix classes: use {@code zipWith} to combine a matrix with one or two others of compatible
 * shape, and these helpers to combine a whole collection of matrices or to produce a differently
 * typed result.</p>
 *
 * <p>Primitive-valued results with shape {@code 0 x 0} may reuse the corresponding matrix type's
 * shared empty instance, whereas degenerate {@code 0 x N} and {@code N x 0} shapes are preserved.
 * For the untyped n-ary stacking overloads, a single-element collection containing the shared
 * {@link Matrix#empty()} instance is returned as-is; all other non-empty results have independent
 * row storage.</p>
 *
 * <p>The class also provides {@link #newMatrixArray(int, int, Class)} for typed backing-array
 * allocation, plus package-private helpers for overflow-safe work-size calculations used by
 * matrix multiplication and related operations.</p>
 */
public final class Matrices {

    /** Logger for this class. */
    static final Logger logger = LoggerFactory.getLogger(Matrices.class);

    /** Minimum estimated work count for automatic parallelization under {@link ParallelMode#AUTO}. */
    static final int MIN_COUNT_FOR_PARALLEL = 8192;

    /**
     * Whether parallel stream support is available in the runtime environment.
     * Detected once at class initialization; when {@code false}, all parallelization requests
     * fall back to sequential execution.
     */
    static final boolean IS_PARALLEL_STREAM_SUPPORTED;

    /**
     * Per-thread {@link ParallelMode} override for threads that opt out of the default
     * {@link ParallelMode#FORCE_OFF} policy. An absent ({@code null}) entry represents
     * {@link ParallelMode#FORCE_OFF}, which prevents pooled threads from retaining a reference to
     * {@link ParallelMode} (and its class loader) after resetting to {@code FORCE_OFF}.
     *
     * <p>Lookups and updates touch only the current thread's entry. A process-wide count of threads holding a
     * non-default mode, which let lookups skip the {@code ThreadLocal} while it was zero, was removed: every
     * {@code FORCE_OFF -> AUTO -> FORCE_OFF} scope wrote it twice, so eight threads changing modes contended on it
     * (about 20x slower than this), and a thread that exited in a non-default mode disabled the shortcut for good.</p>
     */
    private static final ThreadLocal<ParallelMode> PARALLEL_MODE_TL = new ThreadLocal<>();

    static {
        boolean tmp = false;

        try {
            if (ClassUtil.forName("com.landawn.abacus.util.stream.ParallelArrayIntStream") != null
                    && ClassUtil.forName("com.landawn.abacus.util.stream.ParallelIteratorIntStream") != null) {
                tmp = true;
            }
        } catch (final Exception | LinkageError e) {
            if (logger.isDebugEnabled()) {
                logger.debug("Parallel stream support detection failed; matrix operations will fall back to sequential execution", e);
            }
        }

        IS_PARALLEL_STREAM_SUPPORTED = tmp;
    }

    /** Prevents instantiation of this static utility class. */
    private Matrices() {
        // Utility class; not instantiable.
    }

    /**
     * Returns the parallel processing setting for the current thread.
     *
     * <p>The parallel processing setting is thread-local, allowing different threads to have
     * independent parallelization behaviors. This enables fine-grained control over parallel
     * execution in multithreaded applications.</p>
     *
     * <p>The returned value guides operations that consult
     * {@link #shouldRunInParallel(AbstractMatrix)} or
     * {@link #shouldRunInParallel(AbstractMatrix, long)}:</p>
     * <ul>
     * <li>{@link ParallelMode#FORCE_ON} - requests parallel execution whenever the runtime supports it.</li>
     * <li>{@link ParallelMode#FORCE_OFF} - selects sequential execution for policy-aware operations.</li>
     * <li>{@link ParallelMode#AUTO} - decides from runtime support and the operation's estimated work count
     *     (current threshold: 8192).</li>
     * </ul>
     *
     * <p>Explicit traversal overloads with an {@code inParallel} argument are controlled by that
     * argument instead. Individual operations may also use a subset or multiply-add work estimate.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrices.getParallelMode();                          // returns ParallelMode.FORCE_OFF (the default)
     *
     * Matrices.setParallelMode(ParallelMode.FORCE_ON);
     * Matrices.getParallelMode();                          // returns ParallelMode.FORCE_ON
     *
     * Matrices.setParallelMode(ParallelMode.FORCE_OFF);
     * Matrices.getParallelMode();                          // returns ParallelMode.FORCE_OFF
     *
     * Matrices.setParallelMode(ParallelMode.AUTO);         // opt in to size-based automatic parallelism
     * Matrices.getParallelMode();                          // returns ParallelMode.AUTO
     * }</pre>
     *
     * @return the current {@link ParallelMode} setting for this thread, never {@code null}
     * @see #setParallelMode(ParallelMode)
     * @see ParallelMode
     */
    public static ParallelMode getParallelMode() {
        final ParallelMode mode = PARALLEL_MODE_TL.get();
        return mode == null ? ParallelMode.FORCE_OFF : mode;
    }

    /**
     * Sets the parallel processing behavior for matrix operations in the current thread.
     *
     * <p>This method configures a thread-local setting used by operations that consult
     * {@link #shouldRunInParallel(AbstractMatrix)} or
     * {@link #shouldRunInParallel(AbstractMatrix, long)}. The setting only affects the current
     * thread, allowing different threads to have independent parallelization strategies. Explicit
     * traversal overloads with an {@code inParallel} argument remain controlled by that argument.</p>
     *
     * <p>Available settings:</p>
     * <ul>
     * <li>{@link ParallelMode#FORCE_ON} - requests parallel processing for policy-aware operations when
     *     the runtime supports it, regardless of work size.</li>
     * <li>{@link ParallelMode#FORCE_OFF} - selects sequential processing for policy-aware operations,
     *     regardless of work size.</li>
     * <li>{@link ParallelMode#AUTO} - decides from runtime support and the work count estimated by each
     *     operation. The current threshold is 8192 work items; an operation may estimate a subset,
     *     Cartesian product, or another workload rather than using the matrix's element count.</li>
     * </ul>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrices.setParallelMode(ParallelMode.FORCE_ON);
     * Matrices.getParallelMode();                          // returns ParallelMode.FORCE_ON
     *
     * Matrices.setParallelMode(ParallelMode.FORCE_OFF);    // reset to the default
     * Matrices.getParallelMode();                          // returns ParallelMode.FORCE_OFF
     *
     * Matrices.setParallelMode(null);                      // throws IllegalArgumentException
     * }</pre>
     *
     * @param parallelMode the {@link ParallelMode} setting to apply to the current thread, must not be {@code null}
     * @throws IllegalArgumentException if {@code parallelMode} is {@code null}
     * @see #getParallelMode()
     * @see ParallelMode
     */
    public static void setParallelMode(final ParallelMode parallelMode) throws IllegalArgumentException {
        N.checkArgNotNull(parallelMode, cs.parallelMode);

        // Represent FORCE_OFF by removing the ThreadLocal entry so pooled threads do not pin
        // ParallelMode.class / its ClassLoader.
        if (parallelMode == ParallelMode.FORCE_OFF) {
            PARALLEL_MODE_TL.remove();
        } else {
            PARALLEL_MODE_TL.set(parallelMode);
        }
    }

    /**
     * Determines whether the given matrix should be processed using parallel execution.
     *
     * <p>This method evaluates whether parallel processing should be used for operations on the
     * specified matrix, using its total element count as the work estimate. The decision considers:</p>
     * <ul>
     * <li>The current thread's {@link ParallelMode} setting</li>
     * <li>Whether parallel stream support is available in the runtime environment</li>
     * <li>The total number of elements in the matrix (rows × columns), consulted only under
     *     {@link ParallelMode#AUTO}</li>
     * </ul>
     *
     * <p>This is a convenience method that delegates to {@link #shouldRunInParallel(AbstractMatrix, long)}
     * using the matrix's total element count as the work-item count.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix small = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});  // 4 elements
     * IntMatrix large = IntMatrix.wrap(new int[200][200]);             // 40000 elements
     *
     * Matrices.setParallelMode(ParallelMode.FORCE_OFF);
     * Matrices.shouldRunInParallel(small);                    // returns false (forced off)
     * Matrices.shouldRunInParallel(large);                    // returns false (forced off)
     *
     * Matrices.setParallelMode(ParallelMode.AUTO);         // opt in to AUTO; the
     *                                                      // small matrix is never parallelized
     * Matrices.shouldRunInParallel(small);                    // returns false (4 < 8192)
     *
     * Matrices.shouldRunInParallel((IntMatrix) null);         // throws IllegalArgumentException
     * }</pre>
     *
     * @param m the matrix to evaluate for parallelization, must not be {@code null}
     * @return {@code true} if parallel processing should be used for this matrix; {@code false} for sequential processing
     * @throws IllegalArgumentException if {@code m} is {@code null}
     * @see #shouldRunInParallel(AbstractMatrix, long)
     * @see #setParallelMode(ParallelMode)
     */
    public static boolean shouldRunInParallel(final AbstractMatrix<?, ?, ?, ?, ?> m) throws IllegalArgumentException {
        N.checkArgNotNull(m, cs.m);
        return shouldRunInParallel(m, m.elementCount);
    }

    /**
     * Determines whether a matrix operation should be processed using parallel execution
     * based on the supplied work-item count and current parallel settings.
     *
     * <p>This method makes the parallelization decision using a multifactor evaluation:</p>
     * <ol>
     * <li><b>Runtime Support:</b> Parallel streams must be available in the runtime environment.
     *     If not supported, always returns {@code false}.</li>
     * <li><b>Thread Setting:</b> Checks the current thread's {@link ParallelMode} setting:
     *     <ul>
     *     <li>{@link ParallelMode#FORCE_ON} - returns {@code true} whenever runtime support is available.</li>
     *     <li>{@link ParallelMode#FORCE_OFF} - always returns {@code false}.</li>
     *     <li>{@link ParallelMode#AUTO} - decides based on the supplied work-item count.</li>
     *     </ul>
     * </li>
     * <li><b>Work Count:</b> When using {@code AUTO} setting, returns {@code true} only if
     *     {@code count >= 8192}. This threshold balances the overhead of parallel execution
     *     against the performance benefits for larger workloads. Callers may pass the matrix
     *     element count, a subset size, a multiply-add product, or another work estimate.</li>
     * </ol>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix matrix = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     *
     * Matrices.setParallelMode(ParallelMode.FORCE_OFF);
     * Matrices.shouldRunInParallel(matrix, 100000L);          // returns false (forced off, count ignored)
     *
     * Matrices.setParallelMode(ParallelMode.AUTO);         // opt in to automatic selection
     * Matrices.shouldRunInParallel(matrix, 5000L);         // returns false (5000 < 8192)
     *
     * Matrices.shouldRunInParallel((IntMatrix) null, 100L);   // throws IllegalArgumentException
     * Matrices.shouldRunInParallel(matrix, -1L);              // throws IllegalArgumentException
     * }</pre>
     *
     * @param m the matrix being evaluated; only checked for {@code null}, the matrix's own
     *          element count is not consulted (the supplied {@code count} drives the decision)
     * @param count the non-negative number of work items to process; typically the total element count or a subset being operated on
     * @return {@code true} if parallel processing should be used; {@code false} for sequential processing
     * @throws IllegalArgumentException if {@code m} is {@code null} or {@code count} is negative
     * @see #setParallelMode(ParallelMode)
     * @see ParallelMode
     */
    public static boolean shouldRunInParallel(final AbstractMatrix<?, ?, ?, ?, ?> m, final long count) throws IllegalArgumentException {
        N.checkArgNotNull(m, cs.m);
        N.checkArgument(count >= 0, AbstractMatrix.MSG_NEGATIVE_DIMENSION, cs.count, count);

        if (!IS_PARALLEL_STREAM_SUPPORTED) {
            return false;
        }

        final ParallelMode mode = getParallelMode();
        return mode == ParallelMode.FORCE_ON || (mode == ParallelMode.AUTO && count >= MIN_COUNT_FOR_PARALLEL);
    }

    /**
     * Returns the product of two {@code long} values, clamped to the nearest {@code long} endpoint
     * when the mathematical result is outside the representable range.
     *
     * @param left the first factor
     * @param right the second factor
     * @return {@code left * right}, {@link Long#MIN_VALUE} on negative underflow, or
     *         {@link Long#MAX_VALUE} on positive overflow
     */
    private static long saturatedMultiply(final long left, final long right) {
        if (left == 0 || right == 0) {
            return 0;
        }

        // Special case: Long.MIN_VALUE / -1 silently overflows to Long.MIN_VALUE in Java,
        // so the divide-back overflow check below would falsely report no overflow when
        // computing (-1) * Long.MIN_VALUE. Detect this case explicitly. The mathematical
        // result is +2^63 which saturates to Long.MAX_VALUE.
        if ((left == -1 && right == Long.MIN_VALUE) || (right == -1 && left == Long.MIN_VALUE)) {
            return Long.MAX_VALUE;
        }

        final long result = left * right;

        // Check for overflow: dividing the product back by one operand must reproduce the other.
        // 'left' is guaranteed non-zero here (the zero case returned above), so this division is safe.
        if (result / left != right) {
            // Determine saturation direction based on sign of operands
            return (left ^ right) < 0 ? Long.MIN_VALUE : Long.MAX_VALUE;
        }

        return result;
    }

    /**
     * Chooses the execution mode for an exact outer product (inner dimension 1), whose work is its non-zero left values
     * times its result columns: a row of zero left values only gets a new zero row, which the sequential loop allocates
     * faster than the parallel scheduler. Only {@link ParallelMode#AUTO} looks at the left values; the other modes, and a
     * JVM without parallel streams, decide without them, so that a sequential product that overflows in its first row is
     * not delayed by a pass over every row (counting all of a {@code 2000000 x 1} byte column took 2.6-2.9 ms where the
     * product failed in 0.2-0.3). Even AUTO counts only a sample: the leading rows, enough to reach the parallel threshold
     * four times over (at least 1,024 of them), stopping as soon as it is reached, and otherwise extrapolating the sample
     * to every row. A column whose non-zero values all come after the sample may therefore run sequentially.
     *
     * @param m the left matrix, of one column
     * @param resultColumnCount the number of result columns; positive
     * @param isNonZeroLeft whether the left value of a row is not zero
     * @return {@code true} if the product should use the parallel path
     */
    static boolean shouldRunOuterProductInParallel(final AbstractMatrix<?, ?, ?, ?, ?> m, final int resultColumnCount,
            final IntPredicate isNonZeroLeft) {
        if (!IS_PARALLEL_STREAM_SUPPORTED || getParallelMode() != ParallelMode.AUTO) {
            return shouldRunInParallel(m, 0);
        }

        // AUTO runs in parallel once the work reaches MIN_COUNT_FOR_PARALLEL, that is once this many left values are non-zero.
        final int needed = (MIN_COUNT_FOR_PARALLEL - 1) / resultColumnCount + 1;
        final int sampleRows = Math.min(m.rowCount, Math.max(1024, 4 * needed));
        int count = 0;

        for (int i = 0; i < sampleRows; i++) {
            if (isNonZeroLeft.test(i) && ++count >= needed) {
                return true;
            }
        }

        return (long) count * m.rowCount / sampleRows >= needed;
    }

    /**
     * Chooses the execution mode for a matrix product from its multiply-add work estimate.
     * The estimate is saturated so a product larger than {@link Long#MAX_VALUE} cannot wrap to
     * a negative value and incorrectly fall below the automatic parallelization threshold.
     *
     * @param m the left matrix, whose element count is {@code rowCount * commonDimension}; must not be {@code null}
     * @param resultColumnCount the number of columns in the product; must be non-negative
     * @return {@code true} if the product should use the parallel multiplication path
     * @throws IllegalArgumentException if {@code m} is {@code null} or {@code resultColumnCount} is negative
     */
    static boolean shouldRunMatrixMultiplyInParallel(final AbstractMatrix<?, ?, ?, ?, ?> m, final int resultColumnCount) throws IllegalArgumentException {
        N.checkArgNotNull(m, cs.m);
        N.checkArgument(resultColumnCount >= 0, AbstractMatrix.MSG_NEGATIVE_DIMENSION, cs.resultColumnCount, resultColumnCount);

        return shouldRunInParallel(m, saturatedMultiply(m.elementCount, resultColumnCount));
    }

    /**
     * The task count {@link #matrixMultiplyInParallel} aims for: a product with at least this many result rows runs as this many
     * groups of rows, and one with fewer splits its rows into column bands toward it.
     */
    static final int MATRIX_MULTIPLY_TARGET_TASK_COUNT = Math.max(64, 4 * Runtime.getRuntime().availableProcessors());

    /** The narrowest result-column band {@link #matrixMultiplyInParallel} hands out, in bytes: two cache lines. */
    static final int MATRIX_MULTIPLY_MIN_BAND_BYTES = 128;

    /**
     * The most scratch, in bytes, that the workers of
     * {@link #matrixMultiplyExactInParallel(int, int, int, IntFunction, ExactBandKernel)} make in all, one chunk of at most
     * 28 bytes a column each: see {@link #MATRIX_MULTIPLY_EXACT_CHUNK_WIDTH}.
     */
    static final long MATRIX_MULTIPLY_EXACT_SCRATCH_BYTES = 8L << 20;

    /**
     * The widest chunk an exact-product kernel accumulates at a time: as wide as ran as fast as whole rows. The sequential
     * {@code ByteMatrix} and {@code ShortMatrix} exact products use chunks this wide, and
     * {@link #MATRIX_MULTIPLY_EXACT_CHUNK_WIDTH} is at most this.
     */
    static final int MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH = 1 << 14;

    /**
     * The most result columns a parallel exact-product kernel accumulates at a time. Each worker of
     * {@link #matrixMultiplyExactInParallel(int, int, int, IntFunction, ExactBandKernel)}, one per processor, makes scratch
     * for one chunk (at most 28 bytes a column) and reuses it for every band it computes, so the chunk is as wide as keeps
     * all of it within {@link #MATRIX_MULTIPLY_EXACT_SCRATCH_BYTES}, from 1,024 to 16,384 columns. With scratch as wide as
     * a result row, a {@code 64 x 2} by {@code 2 x 1800000} int product held about 22 MB per running task and ran out of
     * a 64 MB heap on four cores, where the sequential product reported its overflow; with fresh scratch per band, a
     * product whose every cell had to be computed allocated about 64 times as much as the sequential product. Chunks of
     * 2,048 columns ran about 1.6x slower than whole rows, and chunks of 16,384 as fast.
     */
    static final int MATRIX_MULTIPLY_EXACT_CHUNK_WIDTH = (int) Math.max(1 << 10,
            Math.min(MATRIX_MULTIPLY_EXACT_MAX_CHUNK_WIDTH, MATRIX_MULTIPLY_EXACT_SCRATCH_BYTES / (28L * Runtime.getRuntime().availableProcessors())));

    /**
     * The most result cells in the rows that {@link #matrixMultiplyExactInParallel(int, int, int, IntFunction, ExactBandKernel)}
     * keeps in progress at once, unless one row has more, in which case rows are computed one at a time. An exact kernel
     * allocates a result row once a chunk of it fits, so the rows in progress may be allocated in vain when a later chunk
     * overflows. Bounding them by cells rather than by tasks keeps that independent of the processor count: bounded by a
     * task count, four rows of 1,800,000 {@code long} cells were in progress at once on 128 processors and ran out of a
     * 64 MB heap.
     */
    static final int MATRIX_MULTIPLY_EXACT_WINDOW_CELLS = 1 << 18;

    /**
     * The least work, in cell operations (cells times the caller's per-cell cost), that
     * {@link #forEachBlockInParallel(int, int, int, int, int, int, BlockAction)} gives one task, except under the two-task floor
     * that method describes. Element-wise callbacks cost about one operation per cell, unlike a matrix-product cell, so smaller tasks
     * spend more time being scheduled than computing.
     */
    static final int MIN_PARALLEL_BLOCK_WORK = 1024;

    /**
     * The most inputs a parallel collection-zip task hoists into its own buffer of row references. Above it,
     * the task reads {@code matrices[k].a[i][j]} directly, so temporary memory stays bounded however many
     * matrices are folded: one buffer of {@code size} references per task ran a 16-thread fold of 1,500,000
     * matrices out of a 64 MB heap. The sequential path is not capped: its single buffer per call is no larger
     * than the input snapshot every fold already takes, and the direct reads made it 2-3x slower.
     */
    static final int MAX_HOISTED_FOLD_INPUTS = 1024;

    /**
     * Computes the blocks of a matrix product, one block of result cells per parallel task.
     *
     * @see #matrixMultiplyInParallel(int, int, int, MatrixMultiplyBlockKernel)
     */
    @FunctionalInterface
    interface MatrixMultiplyBlockKernel {
        /**
         * Accumulates the result cells of rows {@code [fromRowIndex, toRowIndex)} and columns
         * {@code [fromColumnIndex, toColumnIndex)}.
         *
         * @param fromRowIndex the first result row, inclusive
         * @param toRowIndex the last result row, exclusive
         * @param fromColumnIndex the first result column, inclusive
         * @param toColumnIndex the last result column, exclusive
         */
        void multiply(int fromRowIndex, int toRowIndex, int fromColumnIndex, int toColumnIndex);
    }

    /**
     * Runs a matrix-product kernel in parallel over disjoint blocks of result cells, each block a group
     * of consecutive full-width result rows or one column band of a result row. The inner dimension is
     * never split, so no two tasks write the same cell, and a kernel that accumulates it in ascending
     * order produces exactly the sequential i-k-j result, floating point included.
     *
     * <p>A product with at least {@link #MATRIX_MULTIPLY_TARGET_TASK_COUNT} rows gets that many tasks,
     * each a group of consecutive full-width rows (group sizes differ by at most one row): one task per
     * row cost more than a narrow row's whole product, so a tall, narrow product ran several times slower
     * than the sequential loop. A product with fewer rows also splits each row into column bands until there are
     * about that many tasks, so a {@code 1 x 100000} by {@code 100000 x 64} product still runs on
     * several cores. A band is never narrower than {@link #MATRIX_MULTIPLY_MIN_BAND_BYTES}, though:
     * every task rewrites its result cells once per inner index, and two tasks sharing a cache line of
     * a result row make it bounce between cores on each of those writes (8-cell {@code byte} bands
     * measured 4x slower than the sequential loop). A product that yields a single block runs it on
     * the calling thread.</p>
     *
     * <p>The kernel runs once per block, not once per multiply-add. A per-element lambda through
     * {@link #forEachCartesianIndices(AbstractMatrix, AbstractMatrix, Throwables.IntTriConsumer, boolean)}
     * cannot index hoisted rows, and once several matrix types share that call site it is no longer
     * inlined: a {@code 300 x 300 x 300} float product then ran about 30x slower than this kernel and
     * about 7x slower than the sequential loop.</p>
     *
     * @param rowCount the number of result rows; must not be negative
     * @param resultColumnCount the number of result columns; must not be negative
     * @param elementBytes the size in bytes of one result element, which sets the narrowest band; must be positive
     * @param kernel the block kernel; must be safe to run concurrently on disjoint blocks
     * @throws IllegalArgumentException if {@code rowCount < 0}, {@code resultColumnCount < 0}, {@code elementBytes <= 0}, or {@code kernel} is {@code null}
     */
    static void matrixMultiplyInParallel(final int rowCount, final int resultColumnCount, final int elementBytes, final MatrixMultiplyBlockKernel kernel)
            throws IllegalArgumentException {
        N.checkArgument(rowCount >= 0, AbstractMatrix.MSG_NEGATIVE_DIMENSION, cs.rowCount, rowCount);
        N.checkArgument(resultColumnCount >= 0, AbstractMatrix.MSG_NEGATIVE_DIMENSION, cs.resultColumnCount, resultColumnCount);
        N.checkArgument(elementBytes > 0, "elementBytes must be positive: {}", elementBytes);
        N.checkArgNotNull(kernel, "kernel");

        if (rowCount == 0 || resultColumnCount == 0) {
            return;
        }

        if (!IS_PARALLEL_STREAM_SUPPORTED) {
            kernel.multiply(0, rowCount, 0, resultColumnCount);
            return;
        }

        // Bands split a row evenly (their widths differ by at most one column), and there are at most
        // resultColumnCount / minBandWidth of them, so none is narrower than minBandWidth.
        final int minBandWidth = Math.max(1, MATRIX_MULTIPLY_MIN_BAND_BYTES / elementBytes);
        final int bandCount = rowCount >= MATRIX_MULTIPLY_TARGET_TASK_COUNT ? 1
                : Math.max(1, Math.min((MATRIX_MULTIPLY_TARGET_TASK_COUNT - 1) / rowCount + 1, resultColumnCount / minBandWidth));
        // Either bandCount is 1 (full-width rows), or rowCount < the target and bandCount <= ceil(target / rowCount),
        // so the product stays below twice the target: it cannot overflow.
        final int taskCount = rowCount * bandCount;

        if (taskCount == 1) {
            kernel.multiply(0, 1, 0, resultColumnCount);
            return;
        }

        if (bandCount == 1) {
            // Groups of consecutive full-width rows whose sizes differ by at most one row. One task per row cost more than a
            // narrow row's whole product: a 1000000 x 4 by 4 x 2 double product took about 3x the sequential loop's time.
            final int groupCount = Math.min(rowCount, MATRIX_MULTIPLY_TARGET_TASK_COUNT);
            //noinspection resource
            IntStream.range(0, groupCount)
                    .parallel()
                    .forEach(group -> kernel.multiply((int) ((long) group * rowCount / groupCount), (int) ((long) (group + 1) * rowCount / groupCount), 0,
                            resultColumnCount));
            return;
        }

        //noinspection resource
        IntStream.range(0, taskCount).parallel().forEach(task -> {
            final int rowIndex = task / bandCount;
            final long band = task % bandCount;
            kernel.multiply(rowIndex, rowIndex + 1, (int) (band * resultColumnCount / bandCount), (int) ((band + 1) * resultColumnCount / bandCount));
        });
    }

    /**
     * Computes one block of an exact matrix product (a band of columns of a run of result rows) with the scratch of the
     * worker running it.
     *
     * @param <S> the type of a worker's scratch
     * @see #matrixMultiplyExactInParallel(int, int, int, IntFunction, ExactBandKernel)
     */
    @FunctionalInterface
    interface ExactBandKernel<S> {
        /**
         * Computes the cells of result rows {@code [fromRowIndex, toRowIndex)} in columns
         * {@code [fromColumnIndex, toColumnIndex)}.
         *
         * @param scratch the running worker's scratch, which no other block uses meanwhile
         * @param fromRowIndex the first result row, inclusive
         * @param toRowIndex the last result row, exclusive
         * @param fromColumnIndex the first result column, inclusive
         * @param toColumnIndex the last result column, exclusive
         */
        void multiply(S scratch, int fromRowIndex, int toRowIndex, int fromColumnIndex, int toColumnIndex);
    }

    /**
     * Runs an exact matrix-product kernel in parallel over blocks of result cells, keeping both its working memory and the
     * result rows it may allocate in vain before an overflow independent of the processor count.
     *
     * <p>Every result row is split into the same number of even bands: enough that the rows in progress hold about four
     * per worker, but none narrower than {@link #MATRIX_MULTIPLY_MIN_BAND_BYTES}. Workers take blocks as they finish
     * others, so that is enough to keep them busy, while wider bands cost less per column (each copies its slice of the
     * right-hand rows). When a row is a single band, a block spans enough rows for about 4,096 cells (fewer if the window
     * would then hold fewer than about four blocks per worker): a block per one-column row cost each cell two atomic
     * updates and a lock, and ran ten times slower than the sequential product.</p>
     *
     * <p>Workers, one per processor, take the blocks in row order, and a worker waits before starting a block of rows
     * beyond the window that starts at the oldest unfinished one. The window holds
     * {@link #MATRIX_MULTIPLY_EXACT_WINDOW_CELLS} cells, or one row if a row has more. Each worker makes its scratch once,
     * with {@code newScratch}, for chunks as wide as the narrower of {@link #MATRIX_MULTIPLY_EXACT_CHUNK_WIDTH} and a band,
     * and passes it to the kernel for every block it computes.</p>
     *
     * <p>The inner dimension is never split, so a kernel that accumulates it in ascending order produces exactly the
     * sequential result. An exception from the kernel or from {@code newScratch} stops every worker and is rethrown.</p>
     *
     * <p>The exact element-wise sums and differences run on it too, with no scratch: each block allocates its result rows
     * as it starts, so the window bounds what an overflow leaves allocated in vain.</p>
     *
     * @param <S> the type of a worker's scratch
     * @param rowCount the number of result rows; must not be negative
     * @param resultColumnCount the number of result columns; must not be negative
     * @param elementBytes the size in bytes of one result element, which sets the narrowest band; must be positive
     * @param newScratch makes one worker's scratch, given the widest chunk the kernel is to accumulate at a time, or
     *        returns {@code null} for a kernel that needs none; must not be {@code null}
     * @param kernel the block kernel; must be safe to run concurrently on disjoint blocks; must not be {@code null}
     * @throws IllegalArgumentException if {@code rowCount < 0}, {@code resultColumnCount < 0}, {@code elementBytes <= 0}, or
     *         {@code newScratch} or {@code kernel} is {@code null}
     */
    static <S> void matrixMultiplyExactInParallel(final int rowCount, final int resultColumnCount, final int elementBytes,
            final IntFunction<? extends S> newScratch, final ExactBandKernel<S> kernel) throws IllegalArgumentException {
        N.checkArgument(rowCount >= 0, AbstractMatrix.MSG_NEGATIVE_DIMENSION, cs.rowCount, rowCount);
        N.checkArgument(resultColumnCount >= 0, AbstractMatrix.MSG_NEGATIVE_DIMENSION, cs.resultColumnCount, resultColumnCount);
        N.checkArgument(elementBytes > 0, "elementBytes must be positive: {}", elementBytes);
        N.checkArgNotNull(newScratch, "newScratch");
        N.checkArgNotNull(kernel, "kernel");

        if (rowCount == 0 || resultColumnCount == 0) {
            return;
        }

        final int processors = IS_PARALLEL_STREAM_SUPPORTED ? Runtime.getRuntime().availableProcessors() : 1;
        final ExactBandScheduler<S> scheduler = new ExactBandScheduler<>(rowCount, resultColumnCount, elementBytes, processors, newScratch, kernel);
        final int workerCount = (int) Math.min(scheduler.unitTotal, processors);

        if (workerCount == 1) {
            scheduler.work();
        } else {
            // A worker takes blocks until none is left, so one beyond the stream's threads finds none and makes no scratch.
            //noinspection resource
            IntStream.range(0, workerCount).parallel().forEach(worker -> scheduler.work());
        }
    }

    /**
     * Hands the blocks of an exact matrix product to workers in row order, within a window of rows.
     *
     * @param <S> the type of a worker's scratch
     * @see #matrixMultiplyExactInParallel(int, int, int, IntFunction, ExactBandKernel)
     */
    private static final class ExactBandScheduler<S> {
        /** The fewest cells a block of one-band rows spans, unless the window would then hold too few blocks. */
        private static final int MIN_BLOCK_CELLS = 1 << 12;

        private final int rowCount;
        private final int resultColumnCount;
        private final int bandCount;
        /** The rows of one block; more than one only when a row is a single band. */
        private final int blockRows;
        /** The blocks of rows in the window, at least one. */
        private final int windowBlocks;
        /** The number of blocks: row blocks times bands. */
        private final long unitTotal;
        /** The widest chunk a kernel accumulates at a time: the narrower of the chunk limit and the widest band. */
        private final int chunkWidth;
        private final IntFunction<? extends S> newScratch;
        private final ExactBandKernel<S> kernel;
        private final AtomicLong nextUnit = new AtomicLong();
        /** The finished bands of each row block in the window, at index {@code rowBlock % windowBlocks}. */
        private final AtomicIntegerArray finishedBands;
        /** Every row block before this one is finished; blocks from it on, up to the window, may run. */
        private volatile int oldestUnfinishedRowBlock;
        /** Set once a kernel or {@code newScratch} has thrown, so that every worker stops. */
        private volatile boolean stopped;

        ExactBandScheduler(final int rowCount, final int resultColumnCount, final int elementBytes, final int workerCount,
                final IntFunction<? extends S> newScratch, final ExactBandKernel<S> kernel) {
            this.rowCount = rowCount;
            this.resultColumnCount = resultColumnCount;
            this.newScratch = newScratch;
            this.kernel = kernel;
            final int windowRows = Math.min(rowCount, Math.max(1, MATRIX_MULTIPLY_EXACT_WINDOW_CELLS / resultColumnCount));
            // Enough bands that a window holds about four per worker, none narrower than minBandWidth.
            final int minBandWidth = Math.max(1, MATRIX_MULTIPLY_MIN_BAND_BYTES / elementBytes);
            bandCount = Math.max(1, Math.min((4 * workerCount - 1) / windowRows + 1, resultColumnCount / minBandWidth));
            // One-band rows go in blocks of about MIN_BLOCK_CELLS cells, while the window still holds about four per worker.
            blockRows = bandCount > 1 ? 1 : Math.max(1, Math.min((MIN_BLOCK_CELLS - 1) / resultColumnCount + 1, windowRows / (4 * workerCount)));
            windowBlocks = Math.max(1, windowRows / blockRows);
            unitTotal = ((rowCount - 1L) / blockRows + 1) * bandCount;
            chunkWidth = Math.min(MATRIX_MULTIPLY_EXACT_CHUNK_WIDTH, (resultColumnCount - 1) / bandCount + 1);
            finishedBands = new AtomicIntegerArray(windowBlocks);
        }

        /** Takes and computes blocks until none is left or a worker has failed. */
        void work() {
            S scratch = null;
            // A flag rather than a null check: newScratch may return null for a kernel that needs none, and it is still made
            // only once per worker.
            boolean scratchMade = false;

            while (!stopped) {
                final long unit = nextUnit.getAndIncrement();

                if (unit >= unitTotal) {
                    return;
                }

                final int rowBlock = (int) (unit / bandCount);
                final long band = unit % bandCount;

                // Everything from taking a block to counting it finished may fail (making scratch can run out of memory):
                // a block that never finishes would keep the window from moving, so every other worker must stop too.
                try {
                    if (!awaitWindow(rowBlock)) {
                        return;
                    }

                    if (!scratchMade) {
                        scratch = newScratch.apply(chunkWidth);
                        scratchMade = true;
                    }

                    final int fromRowIndex = (int) ((long) rowBlock * blockRows);
                    kernel.multiply(scratch, fromRowIndex, (int) Math.min(rowCount, (long) fromRowIndex + blockRows),
                            (int) (band * resultColumnCount / bandCount), (int) ((band + 1) * resultColumnCount / bandCount));
                    finishBand(rowBlock);
                } catch (final RuntimeException | Error e) {
                    stopped = true;
                    throw e;
                }
            }
        }

        /**
         * Waits until {@code rowBlock} is within the window. The blocks it waits for were all taken before this one, by
         * workers now computing them, so it waits about a block's time.
         *
         * @return {@code false} if a worker failed meanwhile
         */
        private boolean awaitWindow(final int rowBlock) {
            for (int spins = 0; rowBlock - oldestUnfinishedRowBlock >= windowBlocks; spins++) {
                if (stopped) {
                    return false;
                }

                if (spins < 100) {
                    Thread.onSpinWait();
                } else {
                    Thread.yield();
                }
            }

            return true;
        }

        /** Counts a finished band of {@code rowBlock}, and moves the window past every row block that is now finished. */
        private void finishBand(final int rowBlock) {
            if (finishedBands.incrementAndGet(rowBlock % windowBlocks) == bandCount) {
                synchronized (this) {
                    final int rowBlockCount = (int) ((rowCount - 1L) / blockRows + 1);
                    int oldest = oldestUnfinishedRowBlock;

                    // Row blocks finish in any order. A finished block's slot is emptied before the window moves past it,
                    // so it is empty when the block windowBlocks later, which shares it, may start.
                    while (oldest < rowBlockCount && finishedBands.get(oldest % windowBlocks) == bandCount) {
                        finishedBands.set(oldest % windowBlocks, 0);
                        oldest++;
                    }

                    oldestUnfinishedRowBlock = oldest;
                }
            }
        }
    }

    /**
     * Processes one rectangular block of matrix cells in parallel.
     *
     * @param <E> the type of exception that the block action might throw
     * @see #forEachBlockInParallel(int, int, int, BlockAction)
     */
    @FunctionalInterface
    interface BlockAction<E extends Exception> {
        /**
         * Processes rows {@code [fromRow, toRow)} and columns {@code [fromColumn, toColumn)}.
         *
         * @param fromRow the first row index, inclusive
         * @param toRow the last row index, exclusive
         * @param fromColumn the first column index, inclusive
         * @param toColumn the last column index, exclusive
         * @throws E if an error occurs while processing the block
         */
        void accept(int fromRow, int toRow, int fromColumn, int toColumn) throws E;
    }

    /**
     * Runs {@code action} in parallel over disjoint cache-line-friendly blocks covering
     * {@code [0, rowCount) x [0, columnCount)}.
     *
     * @param <E> the type of exception that the block action might throw
     * @param rowCount the number of rows; must not be negative
     * @param columnCount the number of columns; must not be negative
     * @param elementBytes the size in bytes of one output element, which bounds the narrowest column band; must be positive
     * @param action the block action; must be safe to run concurrently on disjoint blocks
     * @throws IllegalArgumentException if {@code rowCount < 0}, {@code columnCount < 0}, {@code elementBytes <= 0}, or {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a block
     * @see #forEachBlockInParallel(int, int, int, int, BlockAction)
     */
    static <E extends Exception> void forEachBlockInParallel(final int rowCount, final int columnCount, final int elementBytes, final BlockAction<E> action)
            throws IllegalArgumentException, E {
        forEachBlockInParallel(rowCount, columnCount, elementBytes, 1, action);
    }

    /**
     * Runs {@code action} in parallel over disjoint cache-line-friendly blocks covering
     * {@code [0, rowCount) x [0, columnCount)}, sizing the blocks for {@code cellCost} operations per cell.
     *
     * @param <E> the type of exception that the block action might throw
     * @param rowCount the number of rows; must not be negative
     * @param columnCount the number of columns; must not be negative
     * @param elementBytes the size in bytes of one output element, which bounds the narrowest column band; must be positive
     * @param cellCost about how many callback operations each cell costs, such as the number of matrices a collection zip folds;
     *        must be positive
     * @param action the block action; must be safe to run concurrently on disjoint blocks
     * @throws IllegalArgumentException if {@code rowCount < 0}, {@code columnCount < 0}, {@code elementBytes <= 0},
     *         {@code cellCost <= 0}, or {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a block
     * @see #forEachBlockInParallel(int, int, int, int, int, int, BlockAction)
     */
    static <E extends Exception> void forEachBlockInParallel(final int rowCount, final int columnCount, final int elementBytes, final int cellCost,
            final BlockAction<E> action) throws IllegalArgumentException, E {
        N.checkArgument(rowCount >= 0, AbstractMatrix.MSG_NEGATIVE_DIMENSION, cs.rowCount, rowCount);
        N.checkArgument(columnCount >= 0, AbstractMatrix.MSG_NEGATIVE_DIMENSION, cs.columnCount, columnCount);
        forEachBlockInParallel(0, rowCount, 0, columnCount, elementBytes, cellCost, action);
    }

    /**
     * Runs {@code action} in parallel over disjoint cache-line-friendly blocks covering
     * {@code [fromRowIndex, toRowIndex) x [fromColumnIndex, toColumnIndex)}, for a callback that costs about one operation per cell.
     *
     * @param <E> the type of exception that the block action might throw
     * @param fromRowIndex the starting row index, inclusive ({@code >= 0})
     * @param toRowIndex the ending row index, exclusive ({@code >= fromRowIndex})
     * @param fromColumnIndex the starting column index, inclusive ({@code >= 0})
     * @param toColumnIndex the ending column index, exclusive ({@code >= fromColumnIndex})
     * @param elementBytes the size in bytes of one output element, which bounds the narrowest column band; must be positive
     * @param action the block action; must be safe to run concurrently on disjoint blocks
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code fromRowIndex > toRowIndex}, {@code fromColumnIndex < 0},
     *         or {@code fromColumnIndex > toColumnIndex}
     * @throws IllegalArgumentException if {@code elementBytes <= 0} or {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a block
     * @see #forEachBlockInParallel(int, int, int, int, int, int, BlockAction)
     */
    static <E extends Exception> void forEachBlockInParallel(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex,
            final int elementBytes, final BlockAction<E> action) throws IndexOutOfBoundsException, IllegalArgumentException, E {
        forEachBlockInParallel(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, elementBytes, 1, action);
    }

    /**
     * Runs {@code action} in parallel over disjoint cache-line-friendly blocks covering
     * {@code [fromRowIndex, toRowIndex) x [fromColumnIndex, toColumnIndex)}.
     *
     * <p>The work of the region is its cell count times {@code cellCost}. The region is split into at most
     * {@link #MATRIX_MULTIPLY_TARGET_TASK_COUNT} rectangular tasks of at least {@link #MIN_PARALLEL_BLOCK_WORK} work each. When
     * there are at least as many rows as desired tasks, the region is partitioned into full-width groups of consecutive rows if at
     * least two groups reach the minimum work; otherwise it falls back to a two-way cut into either two full-height column bands
     * (when each half is at least the minimum band width) or two full-width row groups, choosing whichever leaves the larger smaller
     * half. When there are fewer rows than desired tasks, each row is split into even column bands.</p>
     *
     * <p>The one exception is the two-task floor: a region that cannot be cut into two rectangles that each reach the minimum, but
     * whose shape allows a cut at all, still gets two tasks so that a forced-parallel run can use a second thread. That cut is a
     * single row or column cut, whichever leaves the larger smaller half ({@code 3 x 683} splits into {@code 1023 + 1026} cells).</p>
     *
     * <p>A column band is never narrower than {@code (MATRIX_MULTIPLY_MIN_BAND_BYTES / elementBytes) / cellCost} columns, both
     * divisions rounded down, nor narrower than one column. A cheap element-wise result written by two tasks sharing a cache line
     * bounces between their cores; a costlier cell is written once per {@code cellCost} operations, so its bands may be narrower.
     * A region that yields a single block runs on the calling thread.</p>
     *
     * @param <E> the type of exception that the block action might throw
     * @param fromRowIndex the starting row index, inclusive ({@code >= 0})
     * @param toRowIndex the ending row index, exclusive ({@code >= fromRowIndex})
     * @param fromColumnIndex the starting column index, inclusive ({@code >= 0})
     * @param toColumnIndex the ending column index, exclusive ({@code >= fromColumnIndex})
     * @param elementBytes the size in bytes of one output element, which bounds the narrowest column band; must be positive
     * @param cellCost about how many callback operations each cell costs, such as the number of matrices a collection zip folds;
     *        must be positive
     * @param action the block action; must be safe to run concurrently on disjoint blocks
     * @throws IndexOutOfBoundsException if {@code fromRowIndex < 0}, {@code fromRowIndex > toRowIndex}, {@code fromColumnIndex < 0},
     *         or {@code fromColumnIndex > toColumnIndex}
     * @throws IllegalArgumentException if {@code elementBytes <= 0}, {@code cellCost <= 0}, or {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a block
     */
    static <E extends Exception> void forEachBlockInParallel(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex,
            final int elementBytes, final int cellCost, final BlockAction<E> action) throws IndexOutOfBoundsException, IllegalArgumentException, E {
        if (fromRowIndex < 0 || fromRowIndex > toRowIndex) {
            throw new IndexOutOfBoundsException(AbstractMatrix.formatMsg("Invalid row range: [{}, {})", fromRowIndex, toRowIndex));
        }

        if (fromColumnIndex < 0 || fromColumnIndex > toColumnIndex) {
            throw new IndexOutOfBoundsException(AbstractMatrix.formatMsg("Invalid column range: [{}, {})", fromColumnIndex, toColumnIndex));
        }

        N.checkArgument(elementBytes > 0, "elementBytes must be positive: {}", elementBytes);
        N.checkArgument(cellCost > 0, "cellCost must be positive: {}", cellCost);
        N.checkArgNotNull(action, cs.action);

        final int rowCount = toRowIndex - fromRowIndex;
        final int columnCount = toColumnIndex - fromColumnIndex;

        if (rowCount == 0 || columnCount == 0) {
            return;
        }

        if (!IS_PARALLEL_STREAM_SUPPORTED) {
            action.accept(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex);
            return;
        }

        // A task must do enough work to pay for its scheduling: one task per row made a 100000 x 3 map/add/updateAll 4-40x
        // slower than the sequential loop. Work is cells x cellCost, so a collection zip folding 128 matrices of 1 x 64 still
        // splits (sizing by output cells alone ran its whole fold on the calling thread). Aim for about
        // MATRIX_MULTIPLY_TARGET_TASK_COUNT tasks of at least MIN_PARALLEL_BLOCK_WORK work each, but at least two, so a
        // forced-parallel run can still use a second thread.
        final long work = saturatedMultiply((long) rowCount * columnCount, cellCost);
        final int desiredTaskCount = (int) Math.min(MATRIX_MULTIPLY_TARGET_TASK_COUNT, Math.max(2, work / MIN_PARALLEL_BLOCK_WORK));
        // The fewest cells that reach MIN_PARALLEL_BLOCK_WORK; at least 1.
        final int minTaskCells = (MIN_PARALLEL_BLOCK_WORK - 1) / cellCost + 1;
        // The narrowest column band: (MATRIX_MULTIPLY_MIN_BAND_BYTES / elementBytes) / cellCost columns, both divisions rounded
        // down, and at least one column. Narrower bands would let two tasks keep rewriting the same cache line of a cheap
        // element-wise result; a costlier cell writes its result once per cellCost operations, so its bands may be narrower.
        final int minBandWidth = Math.max(1, MATRIX_MULTIPLY_MIN_BAND_BYTES / elementBytes / cellCost);

        if (rowCount >= desiredTaskCount) {
            // Full-width groups of consecutive rows. Group sizes differ by at most one row, and capping the group count at
            // rowCount / minGroupRows keeps every group at least minGroupRows rows, hence at least minTaskCells cells.
            final int minGroupRows = (minTaskCells - 1) / columnCount + 1;
            final int groupCount = Math.min(desiredTaskCount, rowCount / minGroupRows);

            if (groupCount >= 2) {
                runRowGroupsInParallel(fromRowIndex, rowCount, fromColumnIndex, toColumnIndex, groupCount, action);
                return;
            }

            // Too few rows for two groups that each reach the minimum. Then desiredTaskCount is 2: rowCount < 2 x minGroupRows
            // caps the cells at 3 x minTaskCells - 3, so the work stays below 3 x MIN_PARALLEL_BLOCK_WORK. So make one cut, row or column, whichever leaves the larger smaller half. When any
            // two rectangles can reach the minimum this picks them, since the row cut cannot: 3 x 800 splits into two 3 x 400
            // bands rather than 800 + 1600 cells. Otherwise it is the two-task floor at its most even: 3 x 683 splits into
            // 1023 + 1026 cells rather than 683 + 1366. rowCount >= desiredTaskCount >= 2, so the row cut always exists; the
            // column cut needs two bands of at least minBandWidth.
            final long smallerRowHalf = (long) (rowCount / 2) * columnCount;
            final long smallerColumnHalf = columnCount / 2 >= minBandWidth ? (long) rowCount * (columnCount / 2) : -1;

            if (smallerColumnHalf > smallerRowHalf) {
                runFullHeightBandsInParallel(fromRowIndex, toRowIndex, fromColumnIndex, columnCount, 2, action);
            } else {
                runRowGroupsInParallel(fromRowIndex, rowCount, fromColumnIndex, toColumnIndex, 2, action);
            }

            return;
        }

        // Fewer rows than tasks: split each row into even column bands (widths differ by at most one column). Rounding the bands
        // per row DOWN keeps rowCount x bandCount <= desiredTaskCount, and both width caps below are floors, so every band is at
        // least minBandWidth and (outside the two-task floor) at least minTaskCells wide. A row left unsplit holds more than
        // MIN_PARALLEL_BLOCK_WORK work, since rowCount < desiredTaskCount <= work / MIN_PARALLEL_BLOCK_WORK there.
        final int maxBandsByWidth = columnCount / minBandWidth;
        int bandCount = Math.min(desiredTaskCount / rowCount, Math.min(maxBandsByWidth, columnCount / Math.max(minBandWidth, minTaskCells)));

        if (rowCount == 1 && bandCount < 2) {
            // The two-task floor: split a single row in two when the cache-line minimum allows it.
            bandCount = Math.min(2, maxBandsByWidth);
        }

        final int bands = Math.max(1, bandCount);
        final int taskCount = rowCount * bands;

        if (taskCount == 1) {
            action.accept(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex);
            return;
        }

        //noinspection resource
        IntStream.range(0, taskCount).parallel().forEach(task -> {
            final int rowIndex = fromRowIndex + task / bands;
            final long band = task % bands;
            action.accept(rowIndex, rowIndex + 1, fromColumnIndex + (int) (band * columnCount / bands),
                    fromColumnIndex + (int) ((band + 1) * columnCount / bands));
        });
    }

    /**
     * Runs {@code action} in parallel on {@code groupCount} full-width groups of consecutive rows whose sizes differ by at most one row.
     *
     * @param <E> the type of exception that the block action might throw
     * @param fromRowIndex the first row of the region, inclusive
     * @param rowCount the number of rows in the region; at least {@code groupCount}
     * @param fromColumnIndex the first column of the region, inclusive
     * @param toColumnIndex the last column of the region, exclusive
     * @param groupCount the number of groups; at least 2
     * @param action the block action
     * @throws E if {@code action} throws while processing a block
     */
    private static <E extends Exception> void runRowGroupsInParallel(final int fromRowIndex, final int rowCount, final int fromColumnIndex,
            final int toColumnIndex, final int groupCount, final BlockAction<E> action) throws E {
        //noinspection resource
        IntStream.range(0, groupCount).parallel().forEach(task -> {
            final int groupFromRow = fromRowIndex + (int) ((long) task * rowCount / groupCount);
            final int groupToRow = fromRowIndex + (int) ((long) (task + 1) * rowCount / groupCount);
            action.accept(groupFromRow, groupToRow, fromColumnIndex, toColumnIndex);
        });
    }

    /**
     * Runs {@code action} in parallel on {@code bandCount} full-height column bands whose widths differ by at most one column.
     *
     * @param <E> the type of exception that the block action might throw
     * @param fromRowIndex the first row of the region, inclusive
     * @param toRowIndex the last row of the region, exclusive
     * @param fromColumnIndex the first column of the region, inclusive
     * @param columnCount the number of columns in the region; at least {@code bandCount}
     * @param bandCount the number of bands; at least 2
     * @param action the block action
     * @throws E if {@code action} throws while processing a block
     */
    private static <E extends Exception> void runFullHeightBandsInParallel(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex,
            final int columnCount, final int bandCount, final BlockAction<E> action) throws E {
        //noinspection resource
        IntStream.range(0, bandCount).parallel().forEach(band -> {
            action.accept(fromRowIndex, toRowIndex, fromColumnIndex + (int) ((long) band * columnCount / bandCount),
                    fromColumnIndex + (int) ((long) (band + 1) * columnCount / bandCount));
        });
    }

    /**
     * Checks if two matrices have the same shape (identical dimensions).
     *
     * <p>Two matrices are considered to have the same shape if and only if they have
     * the same number of rows AND the same number of columns. This is a fundamental
     * requirement for many matrix operations such as element-wise addition, subtraction,
     * and comparison.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix m1 = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});         // 2x2 matrix
     * IntMatrix m2 = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});         // 2x2 matrix
     * IntMatrix m3 = IntMatrix.wrap(new int[][] {{1, 2, 3}, {4, 5, 6}});   // 2x3 matrix
     *
     * Matrices.isSameShape(m1, m2);                        // returns true  (both 2x2)
     * Matrices.isSameShape(m1, m3);                        // returns false (2x2 vs 2x3)
     * Matrices.isSameShape(m1, m1);                        // returns true  (same instance)
     * Matrices.isSameShape(m1, (IntMatrix) null);          // throws IllegalArgumentException
     * }</pre>
     *
     * @param a the first matrix to compare, must not be {@code null}
     * @param b the second matrix to compare, must not be {@code null}
     * @return {@code true} if both matrices have the same number of rows and columns; {@code false} otherwise
     * @throws IllegalArgumentException if {@code a} or {@code b} is {@code null}
     */
    public static boolean isSameShape(final AbstractMatrix<?, ?, ?, ?, ?> a, final AbstractMatrix<?, ?, ?, ?, ?> b) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        return a.rowCount == b.rowCount && a.columnCount == b.columnCount;
    }

    /**
     * Checks if three matrices have the same shape (identical dimensions).
     *
     * <p>Three matrices are considered to have the same shape if they all have the same
     * number of rows AND the same number of columns. This method is commonly used to
     * validate inputs for ternary matrix operations.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix m1 = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});        // 2x2
     * IntMatrix m2 = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});        // 2x2
     * IntMatrix m3 = IntMatrix.wrap(new int[][] {{9, 10}, {11, 12}});     // 2x2
     * IntMatrix m4 = IntMatrix.wrap(new int[][] {{1, 2, 3}});             // 1x3
     *
     * Matrices.isSameShape(m1, m2, m3);                    // returns true  (all 2x2)
     * Matrices.isSameShape(m1, m2, m4);                    // returns false (2x2 vs 1x3)
     * Matrices.isSameShape(m1, m1, m1);                    // returns true  (same instance)
     * Matrices.isSameShape(m1, m2, (IntMatrix) null);      // throws IllegalArgumentException
     * }</pre>
     *
     * @param a the first matrix to compare, must not be {@code null}
     * @param b the second matrix to compare, must not be {@code null}
     * @param c the third matrix to compare, must not be {@code null}
     * @return {@code true} if all three matrices have the same number of rows and columns; {@code false} otherwise
     * @throws IllegalArgumentException if {@code a}, {@code b}, or {@code c} is {@code null}
     */
    public static boolean isSameShape(final AbstractMatrix<?, ?, ?, ?, ?> a, final AbstractMatrix<?, ?, ?, ?, ?> b, final AbstractMatrix<?, ?, ?, ?, ?> c)
            throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        N.checkArgNotNull(c, cs.c);
        return a.rowCount == b.rowCount && a.rowCount == c.rowCount && a.columnCount == b.columnCount && a.columnCount == c.columnCount;
    }

    /**
     * Checks if all matrices in a collection have the same shape (identical dimensions).
     *
     * <p>This method verifies that all matrices in the collection have the same number of
     * rows and columns. It is particularly useful for validating inputs before performing
     * operations that require multiple matrices of the same shape, such as element-wise
     * aggregations or zip operations.</p>
     *
     * <p>Special cases:</p>
     * <ul>
     * <li>{@code null} or empty collection: returns {@code true} (vacuous truth).</li>
     * <li>Single matrix: returns {@code true} (trivially same shape) when the matrix is non-{@code null};
     *     returns {@code false} if the single element is {@code null}.</li>
     * <li>Multiple matrices: returns {@code true} only if all are non-{@code null} and have identical dimensions.</li>
     * </ul>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix m1 = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});       // 2x2
     * IntMatrix m2 = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});       // 2x2
     * IntMatrix m3 = IntMatrix.wrap(new int[][] {{1, 2, 3}});            // 1x3
     *
     * Matrices.isSameShape(Arrays.asList(m1, m2));               // returns true  (both 2x2)
     * Matrices.isSameShape(Arrays.asList(m1, m3));               // returns false (2x2 vs 1x3)
     * Matrices.isSameShape(Arrays.asList(m1));                   // returns true  (single non-null)
     * Matrices.isSameShape(Collections.<IntMatrix> emptyList()); // returns true  (vacuous)
     * Matrices.isSameShape((Collection<IntMatrix>) null);        // returns true  (vacuous)
     * Matrices.isSameShape(Arrays.asList((IntMatrix) null));     // returns false (single null element)
     * }</pre>
     *
     * @param matrices the collection of matrices to check, may be {@code null} or empty
     * @return {@code true} if all matrices have the same number of rows and columns, or if the collection
     *         is {@code null} or empty; {@code false} if any matrix has different dimensions or if any
     *         element in the collection is {@code null}
     */
    public static boolean isSameShape(final Collection<? extends AbstractMatrix<?, ?, ?, ?, ?>> matrices) {
        if (N.isEmpty(matrices)) {
            return true;
        }

        final Iterator<? extends AbstractMatrix<?, ?, ?, ?, ?>> iterator = matrices.iterator();

        if (!iterator.hasNext()) {
            return true;
        }

        final AbstractMatrix<?, ?, ?, ?, ?> first = iterator.next();

        if (first == null) {
            return false;
        }

        final int rowCount = first.rowCount;
        final int columnCount = first.columnCount;
        AbstractMatrix<?, ?, ?, ?, ?> next = null;

        while (iterator.hasNext()) {
            next = iterator.next();

            if (next == null || next.rowCount != rowCount || next.columnCount != columnCount) {
                return false;
            }
        }

        return true;
    }

    /**
     * Creates a new two-dimensional array with the specified dimensions and element type.
     *
     * <p>This utility method constructs a properly typed two-dimensional array at runtime, handling the
     * complexity of creating generic arrays in Java. The method automatically wraps primitive
     * scalar types to their corresponding wrapper classes (e.g., {@code int} becomes {@code Integer}).
     * Array-valued element types retain their exact runtime type, including primitive arrays such as
     * {@code int[]}. The scalar token {@code void.class} is rejected with an {@code IllegalArgumentException};
     * {@code Void.class} is a valid reference element type.</p>
     *
     * <p>The resulting array is fully initialized with all row arrays allocated. Each element
     * is initialized to {@code null} (the default value for reference types, including primitive
     * wrapper types).</p>
     *
     * <p>Both dimensions may be zero independently. Java arrays cannot encode a column count when
     * there are no rows, so callers that wrap a returned {@code 0 x N} array as a matrix must pass
     * the column count through a shape-aware matrix factory.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Double[][] doubles = Matrices.newMatrixArray(3, 4, Double.class);
     * // doubles.length == 3, doubles[0].length == 4, every element is null
     *
     * Integer[][] ints = Matrices.newMatrixArray(2, 5, int.class);  // primitive auto-wrapped
     * // ints.length == 2, ints[0].length == 5
     *
     * String[][] empty = Matrices.newMatrixArray(0, 3, String.class);
     * // empty.length == 0; the requested column count is meaningful to a shape-aware caller
     *
     * Matrices.newMatrixArray(2, 3, null);                 // throws IllegalArgumentException (null type)
     * Matrices.newMatrixArray(2, 3, void.class);           // throws IllegalArgumentException (invalid scalar type)
     * Matrices.newMatrixArray(-1, 3, String.class);        // throws IllegalArgumentException (negative rowCount)
     * }</pre>
     *
     * @param <T> the element type of the array
     * @param rowCount the number of rows in the two-dimensional array, must be non-negative
     * @param columnCount the number of columns in each row, must be non-negative
     * @param targetElementType the class of the element type; primitive scalar types will be auto-wrapped, must not be {@code null}
     *        or {@code void.class}
     * @return a new two-dimensional array of type {@code T[][]} with the specified dimensions, never {@code null}
     * @throws IllegalArgumentException if {@code rowCount} or {@code columnCount} is negative, or if {@code targetElementType} is {@code null}
     *         or {@code void.class}, or if adding two array dimensions to {@code targetElementType} would exceed the JVM limit of 255.
     */
    @SuppressWarnings("unchecked")
    public static <T> T[][] newMatrixArray(final int rowCount, final int columnCount, final Class<T> targetElementType) throws IllegalArgumentException {
        AbstractMatrix.checkNonNegativeShape(rowCount, columnCount);
        N.checkArgNotNull(targetElementType, cs.targetElementType);

        final Class<T> eleType = normalizeElementType(targetElementType);
        int elementDimensions = 0;

        for (Class<?> type = eleType; type.isArray(); type = type.getComponentType()) {
            elementDimensions++;
        }

        // Checked before anything is allocated: the row-by-row path below would otherwise try to allocate a first row
        // (possibly huge) before the outer array's dimension check, and report OutOfMemoryError instead.
        if (elementDimensions + 2 > 255) {
            throw new IllegalArgumentException(
                    AbstractMatrix.formatMsg("Element type {} has too many array dimensions for a matrix array (the JVM limit is 255)", eleType.getName()));
        }

        if (eleType == Object.class) {
            if (rowCount <= 8) {
                return (T[][]) new Object[rowCount][columnCount];
            }

            final Object[][] result = new Object[rowCount][];

            for (int i = 0; i < rowCount; i++) {
                result[i] = new Object[columnCount];
            }

            return (T[][]) result;
        }

        if (rowCount <= 8) {
            // Array.newInstance(eleType, rowCount, columnCount) always allocates a fresh outer array even when
            // rowCount == 0 (unlike N.newArray which can return a cached shared empty array), creates identity-distinct
            // rows even when columnCount == 0, and skips inner allocations when rowCount == 0.
            return (T[][]) java.lang.reflect.Array.newInstance(eleType, rowCount, columnCount);
        }

        // Above a handful of rows, the multi-dimensional native call allocates each row on a C++ slow path,
        // measuring up to 7x slower than one intrinsified one-dimensional allocation per row.
        final T[][] result = (T[][]) java.lang.reflect.Array.newInstance(eleType.arrayType(), rowCount);

        for (int i = 0; i < rowCount; i++) {
            result[i] = (T[]) java.lang.reflect.Array.newInstance(eleType, columnCount);
        }

        return result;
    }

    /**
     * Returns the wrapper type for a primitive <i>scalar</i> element type, and {@code elementType}
     * unchanged otherwise.
     *
     * <p>{@code ClassUtil.wrap} also rewrites primitive <i>array</i> types ({@code int[]} to
     * {@code Integer[]}), which would make a {@code Matrix<int[]>}'s declared element type disagree with
     * its real {@code int[][]} storage. Only scalars have a wrapper worth applying here.</p>
     *
     * <p>{@code void.class} is rejected: it cannot be an array component type, and scalar normalization
     * intentionally does not convert it to {@code Void.class}.</p>
     *
     * @param <T> the element type
     * @param elementType the requested element type; must not be {@code null}
     * @return the wrapper type for a primitive scalar, otherwise {@code elementType}
     * @throws IllegalArgumentException if {@code elementType} is {@code null} or {@code void.class}
     */
    @SuppressWarnings("unchecked")
    private static <T> Class<T> normalizeElementType(final Class<T> elementType) throws IllegalArgumentException {
        N.checkArgNotNull(elementType, cs.elementType);
        // Same message as Matrix's element-type entry points, so every void.class rejection reads alike.
        N.checkArgument(elementType != void.class, "Element type cannot be void.class");

        return elementType.isPrimitive() ? (Class<T>) ClassUtil.wrap(elementType) : elementType;
    }

    /**
     * Executes the specified action with a temporary parallel processing setting, then
     * restores the original setting.
     *
     * <p>This method provides a safe way to temporarily change the parallel processing behavior
     * for a specific operation without affecting the thread-local setting for subsequent operations.
     * The original {@link ParallelMode} setting is always restored, even if the action throws
     * an exception.</p>
     *
     * <p>This is particularly useful when you need to force parallel or sequential execution for
     * a specific block of code without manually managing the setting changes.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrices.setParallelMode(ParallelMode.AUTO);         // current mode is AUTO
     *
     * ParallelMode[] seen = new ParallelMode[1];
     * Matrices.runWithParallelMode(ParallelMode.FORCE_ON,
     *         () -> seen[0] = Matrices.getParallelMode());
     * // seen[0] == ParallelMode.FORCE_ON   (mode applied inside the action)
     * Matrices.getParallelMode();                          // returns ParallelMode.AUTO (restored afterward)
     *
     * // The original mode is restored even when the action throws
     * try {
     *     Matrices.runWithParallelMode(ParallelMode.FORCE_OFF, () -> { throw new RuntimeException("boom"); });
     * } catch (RuntimeException e) {
     *     // expected: the exception propagates out of runWithParallelMode
     * }
     * Matrices.getParallelMode();                          // returns ParallelMode.AUTO (still restored)
     *
     * Matrices.runWithParallelMode(ParallelMode.FORCE_ON, null);   // throws IllegalArgumentException (null action)
     * }</pre>
     *
     * @param <E> the type of exception that the action might throw
     * @param parallelMode the temporary {@link ParallelMode} setting to use during action execution, must not be {@code null}
     * @param action the action to execute, must not be {@code null}
     * @throws IllegalArgumentException if {@code parallelMode} or {@code action} is {@code null}
     * @throws E if {@code action} throws while the requested parallel mode is active
     * @see #setParallelMode(ParallelMode)
     * @see #getParallelMode()
     */
    public static <E extends Exception> void runWithParallelMode(final ParallelMode parallelMode, final Throwables.Runnable<E> action)
            throws IllegalArgumentException, E {
        N.checkArgNotNull(parallelMode, cs.parallelMode);
        N.checkArgNotNull(action, cs.action);

        final ParallelMode original = Matrices.getParallelMode();
        if (parallelMode != original) {
            Matrices.setParallelMode(parallelMode);
        }

        try {
            action.run();
        } finally {
            Matrices.setParallelMode(original);
        }
    }

    /**
     * Evaluates the specified supplier with a temporary parallel processing setting, returns its
     * result, and restores the original setting even if the supplier throws an exception.
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix a = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix b = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});
     * IntMatrix product = Matrices.callWithParallelMode(ParallelMode.FORCE_ON,
     *         () -> a.matrixMultiply(b));
     * // product is [[19, 22], [43, 50]], and the caller's previous ParallelMode is restored
     * }</pre>
     *
     * @param <R> the result type produced by {@code supplier}
     * @param <E> the type of exception that {@code supplier} might throw
     * @param parallelMode the temporary {@link ParallelMode} setting to use during evaluation, must not be {@code null}
     * @param supplier the value-producing callback to execute, must not be {@code null}
     * @return the value returned by {@code supplier.get()}, which may be {@code null}
     * @throws IllegalArgumentException if {@code parallelMode} or {@code supplier} is {@code null}
     * @throws E if {@code supplier.get()} throws while the requested parallel mode is active
     * @see #runWithParallelMode(ParallelMode, Throwables.Runnable)
     * @see #setParallelMode(ParallelMode)
     * @see #getParallelMode()
     */
    @MayReturnNull
    public static <R, E extends Exception> R callWithParallelMode(final ParallelMode parallelMode, final Throwables.Supplier<? extends R, E> supplier)
            throws IllegalArgumentException, E {
        N.checkArgNotNull(parallelMode, cs.parallelMode);
        N.checkArgNotNull(supplier, cs.supplier);

        final ParallelMode original = Matrices.getParallelMode();
        if (parallelMode != original) {
            Matrices.setParallelMode(parallelMode);
        }

        try {
            return supplier.get();
        } finally {
            Matrices.setParallelMode(original);
        }
    }

    /**
     * Executes an action for each position in a matrix grid defined by rows and columns.
     *
     * <p>This method iterates over all positions in a matrix of the specified dimensions,
     * executing the provided action with the row and column indices (i, j) for each position.
     * Sequential and parallel visitation order match
     * {@link #forEachIndices(int, int, int, int, Throwables.IntBiConsumer, boolean)}.</p>
     *
     * <p>This is a convenience method that delegates to
     * {@link #forEachIndices(int, int, int, int, Throwables.IntBiConsumer, boolean)} with the full
     * range of rows and columns (starting from 0).</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * int[][] result = new int[2][3];
     * Matrices.forEachIndices(2, 3, (i, j) -> result[i][j] = i * 10 + j, false);
     * // result is now [[0, 1, 2], [10, 11, 12]]
     *
     * java.util.concurrent.atomic.AtomicInteger count = new java.util.concurrent.atomic.AtomicInteger();
     * Matrices.forEachIndices(3, 4, (i, j) -> count.incrementAndGet(), false);
     * count.get();                                         // == 12  (3 * 4 positions visited)
     *
     * Matrices.forEachIndices(0, 0, (i, j) -> count.incrementAndGet(), false);
     * // no-op: nothing visited for a 0x0 grid
     *
     * Matrices.forEachIndices(-1, 3, (i, j) -> {}, false); // throws IllegalArgumentException (negative rowCount)
     * Matrices.forEachIndices(2, 3, null, false);          // throws IllegalArgumentException (null action)
     * }</pre>
     *
     * @param <E> the type of exception that the action might throw
     * @param rowCount the number of rows to iterate over, must be non-negative
     * @param columnCount the number of columns to iterate over, must be non-negative
     * @param action the action to execute for each position (i, j), receives row index and column index, must not be {@code null}
     *        and must be thread-safe if parallel execution is requested
     * @param inParallel {@code true} to execute in parallel; {@code false} for sequential execution
     *        (if parallel streams are unavailable in the runtime, execution falls back to sequential)
     * @throws IllegalArgumentException if {@code rowCount} or {@code columnCount} is negative, or if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a visited index pair
     * @see #forEachIndices(int, int, int, int, Throwables.IntBiConsumer, boolean)
     */
    public static <E extends Exception> void forEachIndices(final int rowCount, final int columnCount, final Throwables.IntBiConsumer<E> action,
            final boolean inParallel) throws IllegalArgumentException, E {
        N.checkArgument(rowCount >= 0, AbstractMatrix.MSG_NEGATIVE_DIMENSION, cs.rowCount, rowCount);
        N.checkArgument(columnCount >= 0, AbstractMatrix.MSG_NEGATIVE_DIMENSION, cs.columnCount, columnCount);
        N.checkArgNotNull(action, cs.action);

        forEachIndices(0, rowCount, 0, columnCount, action, inParallel);
    }

    /**
     * Executes an action for each position in a specified subregion of a matrix grid.
     *
     * <p>This method iterates over a rectangular region defined by the row and column index ranges,
     * executing the provided action with the (i, j) indices for each position in the region.</p>
     *
     * <p>Visitation order:</p>
     * <ul>
     * <li>Sequential mode: stable row-major order (outer loop over rows).</li>
     * <li>Parallel mode (when parallel streams are available): the region is split into rectangular blocks
     *     (groups of whole rows, column bands of a row, or two full-height column bands), as the instance
     *     {@code forEachIndices} methods do;
     *     each block is visited in row-major order, and the encounter order across blocks is unspecified.
     *     If parallel streams are unavailable, execution falls back to row-major order.</li>
     * </ul>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * int[][] result = new int[5][5];
     * Matrices.forEachIndices(1, 3, 2, 4, (i, j) -> result[i][j] = i + j, false);
     * // Only the subregion rows 1..2, cols 2..3 is written:
     * // result[1][2] == 3, result[1][3] == 4, result[2][2] == 4, result[2][3] == 5
     * // all other cells remain 0
     *
     * java.util.concurrent.atomic.AtomicInteger count = new java.util.concurrent.atomic.AtomicInteger();
     * Matrices.forEachIndices(1, 3, 2, 4, (i, j) -> count.incrementAndGet(), false);
     * count.get();                                         // == 4  (2 rows * 2 cols)
     *
     * Matrices.forEachIndices(3, 1, 0, 2, (i, j) -> {}, false);   // throws IndexOutOfBoundsException (toRow < fromRow)
     * Matrices.forEachIndices(0, 2, 0, 2, null, false);           // throws IllegalArgumentException (null action)
     * }</pre>
     *
     * @param <E> the type of exception that the action might throw
     * @param fromRowIndex the starting row index (inclusive), must be non-negative
     * @param toRowIndex the ending row index (exclusive), must be greater than or equal to {@code fromRowIndex}
     * @param fromColumnIndex the starting column index (inclusive), must be non-negative
     * @param toColumnIndex the ending column index (exclusive), must be greater than or equal to {@code fromColumnIndex}
     * @param action the action to execute for each position (i, j), receives row index and column index, must not be {@code null}
     *        and must be thread-safe if parallel execution is requested
     * @param inParallel {@code true} to execute in parallel; {@code false} for sequential execution
     *        (if parallel streams are unavailable in the runtime, execution falls back to sequential)
     * @throws IndexOutOfBoundsException if any index is negative, if {@code toRowIndex} is less than {@code fromRowIndex}, or if {@code
     *         toColumnIndex} is less than {@code fromColumnIndex}
     * @throws IllegalArgumentException if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a visited index pair
     */
    public static <E extends Exception> void forEachIndices(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex,
            final Throwables.IntBiConsumer<E> action, final boolean inParallel) throws IndexOutOfBoundsException, IllegalArgumentException, E {
        N.checkFromToIndex(fromRowIndex, toRowIndex, Integer.MAX_VALUE);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, Integer.MAX_VALUE);
        N.checkArgNotNull(action, cs.action);

        final int rowCount = toRowIndex - fromRowIndex;
        final int columnCount = toColumnIndex - fromColumnIndex;

        if (rowCount == 0 || columnCount == 0) {
            return;
        }

        if (inParallel && IS_PARALLEL_STREAM_SUPPORTED && (rowCount > 1 || columnCount > 1)) {
            // The same blocks as the instance forEachIndices overloads: one task per row or per column cost a 3 x 300000
            // region about 60x the instance overload's time (and walked each column task down the rows).
            forEachBlockInParallel(fromRowIndex, toRowIndex, fromColumnIndex, toColumnIndex, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                for (int i = fromRow; i < toRow; i++) {
                    for (int j = fromCol; j < toCol; j++) {
                        action.accept(i, j);
                    }
                }
            });
        } else {
            // A sequential traversal has one stable contract regardless of aspect ratio. This is
            // also cache-friendly because the physical backing layout is row-major.
            for (int i = fromRowIndex; i < toRowIndex; i++) {
                for (int j = fromColumnIndex; j < toColumnIndex; j++) {
                    action.accept(i, j);
                }
            }
        }
    }

    /**
     * Executes a function for each position in a matrix grid and returns the results as a stream.
     *
     * <p>This method lazily applies the provided function to positions (i, j) in a matrix of the
     * specified dimensions and exposes the results as a {@link Stream}. Sequential and parallel
     * encounter order match {@link #mapIndices(int, int, int, int, Throwables.IntBiFunction, boolean)}.</p>
     *
     * <p>This is a convenience method that delegates to
     * {@link #mapIndices(int, int, int, int, Throwables.IntBiFunction, boolean)} with the full
     * range of rows and columns (starting from 0).</p>
     *
     * <p>If {@code mapper} throws a checked exception, it is wrapped in a {@code RuntimeException}
     * and rethrown when the returned stream is consumed. Runtime exceptions from {@code mapper}
     * are rethrown as-is.</p>
     *
     * <p>When at most {@code Integer.MAX_VALUE} positions remain, the stream's {@code toList()} and {@code toArray()} call
     * the mapper for the first position before allocating their result at its exact size, so a mapper that fails at once
     * reports its own exception even for a huge grid. With more positions they throw {@code IllegalStateException} without
     * calling the mapper, since no list or array can hold the result. A mapper may call {@code hasNext()} on the stream's
     * iterator and gets the answer repeated {@code next()} calls would give; it must not advance that iterator itself.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrices.mapIndices(2, 3, (i, j) -> i + "," + j, false).toList();
     * // returns ["0,0", "0,1", "0,2", "1,0", "1,1", "1,2"]  (row-major)
     *
     * Matrices.mapIndices(2, 2, (i, j) -> i * 10 + j, false).toList();
     * // returns [0, 1, 10, 11]
     *
     * Matrices.mapIndices(0, 5, (i, j) -> i + j, false).toList();
     * // returns []  (no rows to iterate)
     *
     * Matrices.mapIndices(2, 3, null, false);              // throws IllegalArgumentException (null mapper)
     * }</pre>
     *
     * @param <T> the type of elements in the result stream
     * @param rowCount the number of rows to iterate over, must be non-negative
     * @param columnCount the number of columns to iterate over, must be non-negative
     * @param mapper the function to apply at each position (i, j), receives row index and column index, must not be {@code null}
     *        and must be thread-safe if parallel execution is requested
     * @param inParallel {@code true} to execute in parallel; {@code false} for sequential execution
     *        (if parallel streams are unavailable in the runtime, execution falls back to sequential)
     * @return a {@link Stream} of results from applying the function at each position, never {@code null}
     * @throws IllegalArgumentException if {@code rowCount} or {@code columnCount} is negative, or if {@code mapper} is {@code null}
     * @see #mapIndices(int, int, int, int, Throwables.IntBiFunction, boolean)
     */
    public static <T> Stream<T> mapIndices(final int rowCount, final int columnCount, final Throwables.IntBiFunction<? extends T, ? extends Exception> mapper,
            final boolean inParallel) throws IllegalArgumentException {
        N.checkArgument(rowCount >= 0, AbstractMatrix.MSG_NEGATIVE_DIMENSION, cs.rowCount, rowCount);
        N.checkArgument(columnCount >= 0, AbstractMatrix.MSG_NEGATIVE_DIMENSION, cs.columnCount, columnCount);
        N.checkArgNotNull(mapper, cs.mapper);

        return mapIndices(0, rowCount, 0, columnCount, mapper, inParallel);
    }

    /**
     * Executes a function for each position in a specified subregion of a matrix grid and
     * returns the results as a stream.
     *
     * <p>This method lazily applies the provided function to positions (i, j) in the rectangular
     * region defined by the row and column index ranges, exposing the results as a {@link Stream}.</p>
     *
     * <p>The stream is lazy and has row-major encounter order. Requesting parallel execution marks
     * the returned stream parallel when supported, including for an empty region. The mapper runs lazily
     * as positions are pulled from the stream; a terminal {@code count()} can bypass it, but positions
     * skipped with {@code skip} may still be evaluated. A parallel stream pulls positions, and therefore
     * mapper calls, from one shared synchronized source, so mapper invocations do not overlap; only
     * downstream stages run concurrently.</p>
     *
     * <p>If {@code mapper} throws a checked exception, it is wrapped in a {@code RuntimeException}
     * and rethrown when the returned stream is consumed. Runtime exceptions from {@code mapper}
     * are rethrown as-is.</p>
     *
     * <p>When at most {@code Integer.MAX_VALUE} positions remain, the stream's {@code toList()} and {@code toArray()} call
     * the mapper for the first position before allocating their result at its exact size, so a mapper that fails at once
     * reports its own exception even for a huge grid. With more positions they throw {@code IllegalStateException} without
     * calling the mapper, since no list or array can hold the result. A mapper may call {@code hasNext()} on the stream's
     * iterator and gets the answer repeated {@code next()} calls would give; it must not advance that iterator itself.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrices.mapIndices(1, 3, 2, 4, (i, j) -> i + "," + j, false).toList();
     * // returns ["1,2", "1,3", "2,2", "2,3"]  (subregion rows 1..2, cols 2..3, row-major)
     *
     * Matrices.mapIndices(0, 2, 0, 2, (i, j) -> i * 10 + j, false).toList();
     * // returns [0, 1, 10, 11]
     *
     * Matrices.mapIndices(2, 1, 0, 2, (i, j) -> i + j, false);    // throws IndexOutOfBoundsException (toRow < fromRow)
     * Matrices.mapIndices(0, 2, 0, 2, null, false);               // throws IllegalArgumentException (null mapper)
     * }</pre>
     *
     * @param <T> the type of elements in the result stream
     * @param fromRowIndex the starting row index (inclusive), must be non-negative
     * @param toRowIndex the ending row index (exclusive), must be greater than or equal to {@code fromRowIndex}
     * @param fromColumnIndex the starting column index (inclusive), must be non-negative
     * @param toColumnIndex the ending column index (exclusive), must be greater than or equal to {@code fromColumnIndex}
     * @param mapper the function to apply at each position (i, j), receives row index and column index, must not be {@code null}
     *        and must be thread-safe if parallel execution is requested
     * @param inParallel {@code true} to execute in parallel; {@code false} for sequential execution
     *        (if parallel streams are unavailable in the runtime, execution falls back to sequential)
     * @return a {@link Stream} of results from applying the function at each position, never {@code null}
     * @throws IndexOutOfBoundsException if any index is negative, if {@code toRowIndex} is less than {@code fromRowIndex}, or if {@code
     *         toColumnIndex} is less than {@code fromColumnIndex}
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     */
    @SuppressWarnings("resource")
    public static <T> Stream<T> mapIndices(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex,
            final Throwables.IntBiFunction<? extends T, ? extends Exception> mapper, final boolean inParallel)
            throws IndexOutOfBoundsException, IllegalArgumentException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, Integer.MAX_VALUE);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, Integer.MAX_VALUE);
        N.checkArgNotNull(mapper, cs.mapper);

        final int rowCount = toRowIndex - fromRowIndex;
        final int columnCount = toColumnIndex - fromColumnIndex;

        final long total = (long) rowCount * columnCount;

        if (total == 0) {
            return inParallel && IS_PARALLEL_STREAM_SUPPORTED ? Stream.<T> empty().parallel() : Stream.empty();
        }

        final ObjIteratorEx<T> iterator = createMapIndicesIterator(fromRowIndex, toColumnIndex, fromColumnIndex, columnCount, total, mapper);

        final Stream<T> result = Stream.of(iterator);
        return inParallel && IS_PARALLEL_STREAM_SUPPORTED ? result.parallel() : result;
    }

    /**
     * Builds the {@link ObjIteratorEx} for {@link #mapIndices(int, int, int, int, Throwables.IntBiFunction, boolean)}
     * without capturing {@code mapper} in a hidden {@code final} closure field, allowing the mapper reference
     * to be cleared as soon as the iterator reaches exhaustion.
     */
    private static <T> ObjIteratorEx<T> createMapIndicesIterator(final int fromRowIndex, final int toColumnIndex, final int fromColumnIndex,
            final int columnCount, final long total, final Throwables.IntBiFunction<? extends T, ? extends Exception> initialMapper) {
        abstract class MapperBackedObjIterator extends ObjIteratorEx<T> {
            Throwables.IntBiFunction<? extends T, ? extends Exception> fn;

            MapperBackedObjIterator(final Throwables.IntBiFunction<? extends T, ? extends Exception> fn) {
                this.fn = fn;
            }
        }

        return new MapperBackedObjIterator(initialMapper) {
            private long cursor;
            private int row = fromRowIndex;
            private int col = fromColumnIndex;

            @Override
            public boolean hasNext() {
                return cursor < total;
            }

            @Override
            public T next() throws NoSuchElementException, RuntimeException {
                if (!hasNext()) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final Throwables.IntBiFunction<? extends T, ? extends Exception> activeMapper = fn;
                if (++cursor == total) {
                    fn = null;
                }

                final int i = row;
                final int j = col++;

                if (col == toColumnIndex) {
                    col = fromColumnIndex;
                    row++;
                }

                try {
                    return activeMapper.apply(i, j);
                } catch (final Exception e) {
                    throw ExceptionUtil.toRuntimeException(e, true);
                }
            }

            @Override
            public void advance(final long n) {
                if (n > 0) {
                    cursor = n < total - cursor ? cursor + n : total;

                    if (cursor < total) {
                        row = fromRowIndex + (int) (cursor / columnCount);
                        col = fromColumnIndex + (int) (cursor % columnCount);
                    } else {
                        fn = null;
                    }
                }
            }

            @Override
            protected boolean advanceReportingEnd(final long n) {
                if (n <= 0) {
                    return false;
                }

                final boolean pastEnd = n > total - cursor;
                advance(n);
                return pastEnd;
            }

            @Override
            public long count() {
                final long remaining = total - cursor;
                cursor = total;
                fn = null;
                return remaining;
            }

            @Override
            public List<T> toList() throws IllegalStateException, RuntimeException {
                final int len = AbstractMatrix.toArrayLength(total - cursor);
                List<T> list = null;
                final Throwables.IntBiFunction<? extends T, ? extends Exception> activeMapper = fn;
                long cur = cursor;
                int r = row;
                int c = col;

                try {
                    for (int k = 0; k < len; k++) {
                        final int i = r;
                        final int j = c++;

                        if (c == toColumnIndex) {
                            c = fromColumnIndex;
                            r++;
                        }

                        cursor = ++cur;

                        final T value;
                        try {
                            value = activeMapper.apply(i, j);
                        } catch (final Exception e) {
                            throw ExceptionUtil.toRuntimeException(e, true);
                        }

                        if (list == null) {
                            list = new ArrayList<>(len);
                        }

                        list.add(value);
                    }
                } finally {
                    cursor = cur;
                    row = r;
                    col = c;

                    if (cur == total) {
                        fn = null;
                    }
                }

                return list == null ? new ArrayList<>(0) : list;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <A> A[] toArray(final A[] a) throws IllegalStateException, NullPointerException, ArrayStoreException, RuntimeException {
                final int len = AbstractMatrix.toArrayLength(total - cursor);

                if (a == null) {
                    throw new NullPointerException();
                }

                A[] dest = a.length < len ? null : a;
                final Throwables.IntBiFunction<? extends T, ? extends Exception> activeMapper = fn;
                long cur = cursor;
                int r = row;
                int c = col;

                try {
                    for (int k = 0; k < len; k++) {
                        final int i = r;
                        final int j = c++;

                        if (c == toColumnIndex) {
                            c = fromColumnIndex;
                            r++;
                        }

                        cursor = ++cur;

                        final T value;
                        try {
                            value = activeMapper.apply(i, j);
                        } catch (final Exception e) {
                            throw ExceptionUtil.toRuntimeException(e, true);
                        }

                        if (dest == null) {
                            // Verify component-type assignability on the first mapped element before allocating len slots,
                            // preventing a huge throwaway allocation (or OutOfMemoryError) when ArrayStoreException is inevitable.
                            if (value != null && a.getClass() != Object[].class && !a.getClass().getComponentType().isInstance(value)) {
                                throw new ArrayStoreException(value.getClass().getName());
                            }

                            dest = AbstractMatrix.newDestinationArray(a, len);
                        }

                        dest[k] = (A) value;
                    }
                } finally {
                    cursor = cur;
                    row = r;
                    col = c;

                    if (cur == total) {
                        fn = null;
                    }
                }

                if (dest == null) {
                    dest = a;
                }

                if (dest.length > len) {
                    dest[len] = null;
                }

                return dest;
            }
        };
    }

    /**
     * Executes a function that returns {@code int} values for each position in a matrix grid
     * and returns the results as an {@link IntStream}.
     *
     * <p>This method lazily applies the provided integer binary operator to positions (i, j) in a
     * matrix of the specified dimensions and exposes the results as an {@link IntStream},
     * avoiding boxing overhead of a generic {@link Stream}.</p>
     *
     * <p>This is a convenience method that delegates to
     * {@link #mapIndicesToInt(int, int, int, int, Throwables.IntBinaryOperator, boolean)} with the
     * full range of rows and columns (starting from 0). Sequential and parallel encounter order
     * match that overload.</p>
     *
     * <p>If {@code mapper} throws a checked exception, it is wrapped in a {@code RuntimeException}
     * and rethrown when the returned stream is consumed. Runtime exceptions from {@code mapper}
     * are rethrown as-is.</p>
     *
     * <p>When at most {@code Integer.MAX_VALUE} positions remain, the stream's {@code toArray()} calls the mapper for the
     * first position before allocating the result array at its exact size, so a mapper that fails at once reports its own
     * exception even for a huge grid. With more positions it throws {@code IllegalStateException} without calling the
     * mapper, since no array can hold the result. ({@code toList()} builds a boxed list that grows as it is filled.) A
     * mapper may call {@code hasNext()} on the stream's iterator and gets the answer repeated {@code nextInt()} calls would
     * give; it must not advance that iterator itself.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrices.mapIndicesToInt(2, 3, (i, j) -> i + j, false).toArray();
     * // returns [0, 1, 2, 1, 2, 3]  (row-major)
     *
     * Matrices.mapIndicesToInt(2, 2, (i, j) -> i * 10 + j, false).toArray();
     * // returns [0, 1, 10, 11]
     *
     * Matrices.mapIndicesToInt(0, 5, (i, j) -> i + j, false).toArray();
     * // returns []  (no rows to iterate)
     *
     * Matrices.mapIndicesToInt(2, 3, null, false);         // throws IllegalArgumentException (null mapper)
     * }</pre>
     *
     * @param rowCount the number of rows to iterate over, must be non-negative
     * @param columnCount the number of columns to iterate over, must be non-negative
     * @param mapper the function to apply at each position (i, j), receives row index and column index, must not be {@code null}
     *        and must be thread-safe if parallel execution is requested
     * @param inParallel {@code true} to execute in parallel; {@code false} for sequential execution
     *        (if parallel streams are unavailable in the runtime, execution falls back to sequential)
     * @return an {@link IntStream} of results from applying the function at each position, never {@code null}
     * @throws IllegalArgumentException if {@code rowCount} or {@code columnCount} is negative, or if {@code mapper} is {@code null}
     * @see #mapIndicesToInt(int, int, int, int, Throwables.IntBinaryOperator, boolean)
     */
    public static IntStream mapIndicesToInt(final int rowCount, final int columnCount, final Throwables.IntBinaryOperator<? extends Exception> mapper,
            final boolean inParallel) throws IllegalArgumentException {
        N.checkArgument(rowCount >= 0, AbstractMatrix.MSG_NEGATIVE_DIMENSION, cs.rowCount, rowCount);
        N.checkArgument(columnCount >= 0, AbstractMatrix.MSG_NEGATIVE_DIMENSION, cs.columnCount, columnCount);
        N.checkArgNotNull(mapper, cs.mapper);

        return mapIndicesToInt(0, rowCount, 0, columnCount, mapper, inParallel);
    }

    /**
     * Executes a function that returns {@code int} values for each position in a specified
     * subregion of a matrix grid and returns the results as an {@link IntStream}.
     *
     * <p>This method lazily applies the provided integer binary operator to positions (i, j) in the
     * rectangular region defined by the row and column index ranges, exposing the results as
     * an {@link IntStream} and avoiding boxing overhead of a generic {@link Stream}.</p>
     *
     * <p>The stream is lazy and has row-major encounter order. Requesting parallel execution marks
     * the returned stream parallel when supported, including for an empty region. The mapper runs lazily
     * as positions are pulled from the stream; a terminal {@code count()} can bypass it, but positions
     * skipped with {@code skip} may still be evaluated. A parallel stream pulls positions, and therefore
     * mapper calls, from one shared synchronized source, so mapper invocations do not overlap; only
     * downstream stages run concurrently.</p>
     *
     * <p>If {@code mapper} throws a checked exception, it is wrapped in a {@code RuntimeException}
     * and rethrown when the returned stream is consumed. Runtime exceptions from {@code mapper}
     * are rethrown as-is.</p>
     *
     * <p>When at most {@code Integer.MAX_VALUE} positions remain, the stream's {@code toArray()} calls the mapper for the
     * first position before allocating the result array at its exact size, so a mapper that fails at once reports its own
     * exception even for a huge grid. With more positions it throws {@code IllegalStateException} without calling the
     * mapper, since no array can hold the result. ({@code toList()} builds a boxed list that grows as it is filled.) A
     * mapper may call {@code hasNext()} on the stream's iterator and gets the answer repeated {@code nextInt()} calls would
     * give; it must not advance that iterator itself.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrices.mapIndicesToInt(1, 3, 2, 4, (i, j) -> i * j, false).toArray();
     * // returns [2, 3, 4, 6]  (subregion rows 1..2, cols 2..3: 1*2,1*3,2*2,2*3)
     *
     * Matrices.mapIndicesToInt(0, 2, 0, 2, (i, j) -> i + j, false).toArray();
     * // returns [0, 1, 1, 2]
     *
     * Matrices.mapIndicesToInt(2, 1, 0, 2, (i, j) -> i * j, false);   // throws IndexOutOfBoundsException (toRow < fromRow)
     * Matrices.mapIndicesToInt(0, 2, 0, 2, null, false);              // throws IllegalArgumentException (null mapper)
     * }</pre>
     *
     * @param fromRowIndex the starting row index (inclusive), must be non-negative
     * @param toRowIndex the ending row index (exclusive), must be greater than or equal to {@code fromRowIndex}
     * @param fromColumnIndex the starting column index (inclusive), must be non-negative
     * @param toColumnIndex the ending column index (exclusive), must be greater than or equal to {@code fromColumnIndex}
     * @param mapper the function to apply at each position (i, j), receives row index and column index, must not be {@code null}
     *        and must be thread-safe if parallel execution is requested
     * @param inParallel {@code true} to execute in parallel; {@code false} for sequential execution
     *        (if parallel streams are unavailable in the runtime, execution falls back to sequential)
     * @return an {@link IntStream} of results from applying the function at each position, never {@code null}
     * @throws IndexOutOfBoundsException if any index is negative, if {@code toRowIndex} is less than {@code fromRowIndex}, or if {@code
     *         toColumnIndex} is less than {@code fromColumnIndex}
     * @throws IllegalArgumentException if {@code mapper} is {@code null}
     */
    @SuppressWarnings("resource")
    public static IntStream mapIndicesToInt(final int fromRowIndex, final int toRowIndex, final int fromColumnIndex, final int toColumnIndex,
            final Throwables.IntBinaryOperator<? extends Exception> mapper, final boolean inParallel)
            throws IndexOutOfBoundsException, IllegalArgumentException {
        N.checkFromToIndex(fromRowIndex, toRowIndex, Integer.MAX_VALUE);
        N.checkFromToIndex(fromColumnIndex, toColumnIndex, Integer.MAX_VALUE);
        N.checkArgNotNull(mapper, cs.mapper);

        final int rowCount = toRowIndex - fromRowIndex;
        final int columnCount = toColumnIndex - fromColumnIndex;

        final long total = (long) rowCount * columnCount;

        if (total == 0) {
            return inParallel && IS_PARALLEL_STREAM_SUPPORTED ? IntStream.empty().parallel() : IntStream.empty();
        }

        final IntIteratorEx iterator = createMapIndicesToIntIterator(fromRowIndex, toColumnIndex, fromColumnIndex, columnCount, total, mapper);

        final IntStream result = IntStream.of(iterator);
        return inParallel && IS_PARALLEL_STREAM_SUPPORTED ? result.parallel() : result;
    }

    /**
     * Builds the {@link IntIteratorEx} for {@link #mapIndicesToInt(int, int, int, int, Throwables.IntBinaryOperator, boolean)}
     * without capturing {@code mapper} in a hidden {@code final} closure field, clearing the mapper reference on exhaustion.
     */
    private static IntIteratorEx createMapIndicesToIntIterator(final int fromRowIndex, final int toColumnIndex, final int fromColumnIndex,
            final int columnCount, final long total, final Throwables.IntBinaryOperator<? extends Exception> initialMapper) {
        abstract class MapperBackedIntIterator extends IntIteratorEx {
            Throwables.IntBinaryOperator<? extends Exception> fn;

            MapperBackedIntIterator(final Throwables.IntBinaryOperator<? extends Exception> fn) {
                this.fn = fn;
            }
        }

        return new MapperBackedIntIterator(initialMapper) {
            private long cursor;
            private int row = fromRowIndex;
            private int col = fromColumnIndex;

            @Override
            public boolean hasNext() {
                return cursor < total;
            }

            @Override
            public int nextInt() throws NoSuchElementException, RuntimeException {
                if (!hasNext()) {
                    throw new NoSuchElementException(InternalUtil.ERROR_MSG_FOR_NO_SUCH_EX);
                }

                final Throwables.IntBinaryOperator<? extends Exception> activeMapper = fn;
                if (++cursor == total) {
                    fn = null;
                }

                final int i = row;
                final int j = col++;

                if (col == toColumnIndex) {
                    col = fromColumnIndex;
                    row++;
                }

                try {
                    return activeMapper.applyAsInt(i, j);
                } catch (final Exception e) {
                    throw ExceptionUtil.toRuntimeException(e, true);
                }
            }

            @Override
            public void advance(final long n) {
                if (n > 0) {
                    cursor = n < total - cursor ? cursor + n : total;

                    if (cursor < total) {
                        row = fromRowIndex + (int) (cursor / columnCount);
                        col = fromColumnIndex + (int) (cursor % columnCount);
                    } else {
                        fn = null;
                    }
                }
            }

            @Override
            public long count() {
                final long remaining = total - cursor;
                cursor = total;
                fn = null;
                return remaining;
            }

            @Override
            public int[] toArray() throws IllegalStateException, RuntimeException {
                final int len = AbstractMatrix.toArrayLength(total - cursor);

                if (len == 0) {
                    fn = null;
                    return new int[0];
                }

                final Throwables.IntBinaryOperator<? extends Exception> activeMapper = fn;
                long cur = cursor;
                int r = row;
                int c = col;
                final int[] array;

                try {
                    final int firstRow = r;
                    final int firstColumn = c++;

                    if (c == toColumnIndex) {
                        c = fromColumnIndex;
                        r++;
                    }

                    cursor = ++cur;

                    try {
                        final int first = activeMapper.applyAsInt(firstRow, firstColumn);
                        array = new int[len];
                        array[0] = first;
                    } catch (final Exception e) {
                        throw ExceptionUtil.toRuntimeException(e, true);
                    }

                    for (int k = 1; k < len; k++) {
                        final int i = r;
                        final int j = c++;

                        if (c == toColumnIndex) {
                            c = fromColumnIndex;
                            r++;
                        }

                        cursor = ++cur;

                        try {
                            array[k] = activeMapper.applyAsInt(i, j);
                        } catch (final Exception e) {
                            throw ExceptionUtil.toRuntimeException(e, true);
                        }
                    }
                } finally {
                    cursor = cur;
                    row = r;
                    col = c;

                    if (cur == total) {
                        fn = null;
                    }
                }

                return array;
            }

            @Override
            public IntList toList() throws IllegalStateException, RuntimeException {
                return IntList.of(toArray());
            }
        };
    }

    /**
     * Performs matrix multiplication iteration using a custom accumulator function.
     *
     * <p>This method iterates through all the positions required for matrix multiplication,
     * calling the provided action for each (i, j, k) triple. It does NOT perform the actual
     * multiplication arithmetic; that must be implemented in the action. This provides maximum
     * flexibility for custom multiplication algorithms.</p>
     *
     * <p>For standard matrix multiplication {@code C = A × B}, the action would typically accumulate:
     * {@code C[i][j] += A[i][k] * B[k][j]}.</p>
     *
     * <p>Index meanings:</p>
     * <ul>
     * <li>{@code i} - row index in matrix {@code a} (and result matrix {@code C}).</li>
     * <li>{@code j} - column index in matrix {@code b} (and result matrix {@code C}).</li>
     * <li>{@code k} - common dimension (columns in {@code a}, rows in {@code b}).</li>
     * </ul>
     *
     * <p>The matrices must satisfy the multiplication constraint: {@code a.columnCount == b.rowCount}.
     * The resulting matrix would have dimensions {@code a.rowCount × b.columnCount}.</p>
     *
     * <p>Parallelization is automatically determined based on the total number of multiply-add
     * operations ({@code a.rowCount * a.columnCount * b.columnCount}, saturated against
     * {@link Long#MAX_VALUE}) and the current thread settings via
     * {@link #shouldRunInParallel(AbstractMatrix, long)}. When parallelized, the {@code k} dimension
     * is never parallelized (parallelism runs over the larger of {@code i} and {@code j}), so no two
     * concurrent tasks accumulate into the same {@code (i, j)} cell; see
     * {@link #forEachCartesianIndices(AbstractMatrix, AbstractMatrix, Throwables.IntTriConsumer, boolean)}
     * for full visitation-order details.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix a = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});   // 2x2
     * IntMatrix b = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});   // 2x2
     * int[][] result = new int[2][2];
     * Matrices.forEachCartesianIndices(a, b, (i, j, k) -> result[i][j] += a.get(i, k) * b.get(k, j));
     * // result is the matrix product [[19, 22], [43, 50]]
     *
     * IntMatrix p = IntMatrix.wrap(new int[][] {{1, 2, 3}});        // 1x3
     * IntMatrix q = IntMatrix.wrap(new int[][] {{4}, {5}, {6}});    // 3x1
     * int[][] dot = new int[1][1];
     * Matrices.forEachCartesianIndices(p, q, (i, j, k) -> dot[i][j] += p.get(i, k) * q.get(k, j));
     * // dot[0][0] == 32  (1*4 + 2*5 + 3*6)
     *
     * IntMatrix bad = IntMatrix.wrap(new int[][] {{1, 2, 3}});      // 1x3, b is 2x2
     * Matrices.forEachCartesianIndices(bad, b, (i, j, k) -> {});  // throws IllegalArgumentException (3 != 2)
     * Matrices.forEachCartesianIndices(a, b, null);               // throws IllegalArgumentException (null action)
     * }</pre>
     *
     * @param <E> the type of exception that {@code action} might throw
     * @param a the first matrix (left operand), must not be {@code null}
     * @param b the second matrix (right operand), must not be {@code null}
     * @param action the accumulator function called for each (i, j, k) triple in the multiplication, must not be {@code null} and must be thread-safe if execution is parallelized
     * @throws IllegalArgumentException if {@code a} or {@code b} is {@code null}, if matrix dimensions are incompatible ({@code a.columnCount !=
     *         b.rowCount}), or if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a visited index triple
     * @see #forEachCartesianIndices(AbstractMatrix, AbstractMatrix, Throwables.IntTriConsumer, boolean)
     */
    public static <E extends Exception> void forEachCartesianIndices(final AbstractMatrix<?, ?, ?, ?, ?> a, final AbstractMatrix<?, ?, ?, ?, ?> b,
            final Throwables.IntTriConsumer<E> action) throws IllegalArgumentException, E {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);

        if (a.columnCount != b.rowCount) {
            throw new IllegalArgumentException(
                    AbstractMatrix.formatMsg("Matrix dimensions incompatible for multiplication: a is {}x{}, b is {}x{} (a.columnCount must equal b.rowCount)",
                            a.rowCount, a.columnCount, b.rowCount, b.columnCount));
        }

        N.checkArgNotNull(action, cs.action);

        forEachCartesianIndices(a, b, action, shouldRunMatrixMultiplyInParallel(a, b.columnCount));
    }

    /**
     * Performs matrix multiplication iteration using a custom accumulator function with explicit
     * control over parallel execution.
     *
     * <p>This method provides the same iteration functionality as
     * {@link #forEachCartesianIndices(AbstractMatrix, AbstractMatrix, Throwables.IntTriConsumer)} but with
     * explicit control over whether to use parallel processing.</p>
     *
     * <p>In sequential mode, the outermost loop is the smallest among {@code a.rowCount},
     * {@code a.columnCount} (= {@code b.rowCount}), and {@code b.columnCount}; the relative order of the
     * remaining two dimensions follows the same size heuristic. Callers must not rely on a fixed
     * (i, j, k) visitation order beyond that policy.</p>
     *
     * <p>When parallel execution is requested and supported, the outermost loop is parallelized while inner
     * loops remain sequential. To avoid concurrent writes to the same accumulator cell, the
     * {@code k} loop (over {@code a.columnCount} = {@code b.rowCount}) is never parallelized: the
     * parallel loop runs over the larger of {@code i} ({@code a.rowCount}) and {@code j}
     * ({@code b.columnCount}). Each parallel iteration therefore targets an independent set of output
     * cells. If parallel streams are unavailable, sequential execution is used even when
     * {@code inParallel} is {@code true}.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix a = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});   // 2x2
     * IntMatrix b = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});   // 2x2
     * int[][] result = new int[2][2];
     * Matrices.forEachCartesianIndices(a, b, (i, j, k) -> result[i][j] += a.get(i, k) * b.get(k, j), false);
     * // result is the matrix product [[19, 22], [43, 50]]  (same outcome whether parallel or not)
     *
     * IntMatrix bad = IntMatrix.wrap(new int[][] {{1, 2, 3}});             // 1x3, b is 2x2
     * Matrices.forEachCartesianIndices(bad, b, (i, j, k) -> {}, false);  // throws IllegalArgumentException (3 != 2)
     * Matrices.forEachCartesianIndices(a, b, null, false);               // throws IllegalArgumentException (null action)
     * }</pre>
     *
     * @param <E> the type of exception that {@code action} might throw
     * @param a the first matrix (left operand), must not be {@code null}
     * @param b the second matrix (right operand), must not be {@code null}
     * @param action the accumulator function called for each (i, j, k) triple in the multiplication, must not be {@code null} and must be thread-safe if execution is parallelized
     * @param inParallel {@code true} to request parallel execution when parallel stream support is available; {@code false} for sequential execution
     * @throws IllegalArgumentException if {@code a} or {@code b} is {@code null}, if matrix dimensions are incompatible ({@code a.columnCount !=
     *         b.rowCount}), or if {@code action} is {@code null}
     * @throws E if {@code action} throws while processing a visited index triple
     * @see #forEachCartesianIndices(AbstractMatrix, AbstractMatrix, Throwables.IntTriConsumer)
     */
    public static <E extends Exception> void forEachCartesianIndices(final AbstractMatrix<?, ?, ?, ?, ?> a, final AbstractMatrix<?, ?, ?, ?, ?> b,
            final Throwables.IntTriConsumer<E> action, // NOSONAR
            final boolean inParallel) throws IllegalArgumentException, E {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);

        if (a.columnCount != b.rowCount) {
            throw new IllegalArgumentException(
                    AbstractMatrix.formatMsg("Matrix dimensions incompatible for multiplication: a is {}x{}, b is {}x{} (a.columnCount must equal b.rowCount)",
                            a.rowCount, a.columnCount, b.rowCount, b.columnCount));
        }

        N.checkArgNotNull(action, cs.action);

        final int rowCountA = a.rowCount;
        final int columnCountA = a.columnCount;
        final int columnCountB = b.columnCount;

        if (rowCountA == 0 || columnCountA == 0 || columnCountB == 0) {
            return;
        }

        if (inParallel && IS_PARALLEL_STREAM_SUPPORTED && (rowCountA > 1 || columnCountB > 1)) {
            // Partition the parallelized outer axis into contiguous slices (capped at 2 * MATRIX_MULTIPLY_TARGET_TASK_COUNT)
            // instead of pulling one index per synchronized range step, eliminating lock contention on tall or wide products
            // while keeping k strictly sequential so no two tasks touch the same (i, j) cell.
            if (rowCountA >= columnCountB) {
                final int groupCount = Math.min(rowCountA, MATRIX_MULTIPLY_TARGET_TASK_COUNT * 2);
                final boolean kOuter = N.min(columnCountA, columnCountB) == columnCountA;
                //noinspection resource
                IntStream.range(0, groupCount).parallel().forEach(group -> {
                    final int fromRow = (int) (((long) group * rowCountA) / groupCount);
                    final int toRow = (int) (((long) (group + 1) * rowCountA) / groupCount);

                    if (kOuter) {
                        for (int i = fromRow; i < toRow; i++) {
                            for (int k = 0; k < columnCountA; k++) {
                                for (int j = 0; j < columnCountB; j++) {
                                    action.accept(i, j, k);
                                }
                            }
                        }
                    } else {
                        for (int i = fromRow; i < toRow; i++) {
                            for (int j = 0; j < columnCountB; j++) {
                                for (int k = 0; k < columnCountA; k++) {
                                    action.accept(i, j, k);
                                }
                            }
                        }
                    }
                });
            } else {
                final int groupCount = Math.min(columnCountB, MATRIX_MULTIPLY_TARGET_TASK_COUNT * 2);
                final boolean iOuter = N.min(rowCountA, columnCountA) == rowCountA;
                //noinspection resource
                IntStream.range(0, groupCount).parallel().forEach(group -> {
                    final int fromCol = (int) (((long) group * columnCountB) / groupCount);
                    final int toCol = (int) (((long) (group + 1) * columnCountB) / groupCount);

                    if (iOuter) {
                        for (int j = fromCol; j < toCol; j++) {
                            for (int i = 0; i < rowCountA; i++) {
                                for (int k = 0; k < columnCountA; k++) {
                                    action.accept(i, j, k);
                                }
                            }
                        }
                    } else {
                        for (int j = fromCol; j < toCol; j++) {
                            for (int k = 0; k < columnCountA; k++) {
                                for (int i = 0; i < rowCountA; i++) {
                                    action.accept(i, j, k);
                                }
                            }
                        }
                    }
                });
            }
        } else {
            if (N.min(rowCountA, columnCountA, columnCountB) == rowCountA) {
                if (N.min(columnCountA, columnCountB) == columnCountA) {
                    for (int i = 0; i < rowCountA; i++) {
                        for (int k = 0; k < columnCountA; k++) {
                            for (int j = 0; j < columnCountB; j++) {
                                action.accept(i, j, k);
                            }
                        }
                    }
                } else {
                    for (int i = 0; i < rowCountA; i++) {
                        for (int j = 0; j < columnCountB; j++) {
                            for (int k = 0; k < columnCountA; k++) {
                                action.accept(i, j, k);
                            }
                        }
                    }
                }
            } else if (N.min(rowCountA, columnCountA, columnCountB) == columnCountA) {
                if (N.min(rowCountA, columnCountB) == rowCountA) {
                    for (int k = 0; k < columnCountA; k++) {
                        for (int i = 0; i < rowCountA; i++) {
                            for (int j = 0; j < columnCountB; j++) {
                                action.accept(i, j, k);
                            }
                        }
                    }
                } else {
                    for (int k = 0; k < columnCountA; k++) {
                        for (int j = 0; j < columnCountB; j++) {
                            for (int i = 0; i < rowCountA; i++) {
                                action.accept(i, j, k);
                            }
                        }
                    }
                }
            } else {
                if (N.min(rowCountA, columnCountA) == rowCountA) {
                    for (int j = 0; j < columnCountB; j++) {
                        for (int i = 0; i < rowCountA; i++) {
                            for (int k = 0; k < columnCountA; k++) {
                                action.accept(i, j, k);
                            }
                        }
                    }
                } else {
                    for (int j = 0; j < columnCountB; j++) {
                        for (int k = 0; k < columnCountA; k++) {
                            for (int i = 0; i < rowCountA; i++) {
                                action.accept(i, j, k);
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Stacks the given matrices vertically (row-wise concatenation), n-ary form.
     *
     * <p>All matrices must have the same column count. The result has the rows of the first
     * matrix on top, followed by the rows of each subsequent matrix in iteration order.
     * Equivalent to chaining {@link AbstractMatrix#stackVertically(AbstractMatrix)} calls,
     * but avoids the boilerplate when stacking three or more matrices.</p>
     *
     * <p>All inputs are copied into one result allocation in encounter order. For {@link Matrix} inputs
     * whose element types differ, the result's element type is resolved left to right, each step combining
     * the type resolved so far with the next input's element type exactly as the pairwise operation would, so
     * the final element type can depend on the input order. To choose the result's element type explicitly,
     * use the overload that takes a target element type.</p>
     *
     * <p>A single input is normally copied. When that input is the shared {@link Matrix#empty()}
     * instance, it is returned as-is because it has no mutable cells. A collection of two or more
     * such inputs produces a new {@code Object}-typed matrix. Primitive {@code 0 x 0} results may
     * reuse their type's shared empty instance.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix a = IntMatrix.wrap(new int[][] {{1, 2}});
     * IntMatrix b = IntMatrix.wrap(new int[][] {{3, 4}});
     * IntMatrix c = IntMatrix.wrap(new int[][] {{5, 6}});
     * IntMatrix stacked = Matrices.stackVertically(Arrays.asList(a, b, c));
     * // stacked is 3x2: [[1, 2], [3, 4], [5, 6]]  (stacked.get(2, 1) == 6)
     *
     * IntMatrix single = Matrices.stackVertically(Arrays.asList(a));
     * // single is a 1x2 copy of a: [[1, 2]]
     *
     * IntMatrix wide = IntMatrix.wrap(new int[][] {{7, 8, 9}});           // 1x3, mismatched columns
     * Matrices.stackVertically(Arrays.asList(a, wide));                 // throws IllegalArgumentException (2 cols vs 3 cols)
     * Matrices.stackVertically(Collections.<IntMatrix> emptyList());    // throws IllegalArgumentException (empty)
     * }</pre>
     *
     * @param <M> the matrix type
     * @param matrices the matrices to stack vertically, must not be {@code null}, empty, or contain {@code null} elements
     * @return a matrix containing the rows of all input matrices, never {@code null}; normally a new
     *         instance, with the shared empty-instance exceptions described above
     * @throws IllegalArgumentException if {@code matrices} is {@code null}, empty, contains {@code null} elements, contains matrices with
     *         mismatched column counts, or the combined row count exceeds {@code Integer.MAX_VALUE}
     * @throws SecurityException if a security manager denies access to type metadata while inferring the common runtime element type
     * @see AbstractMatrix#stackVertically(AbstractMatrix)
     * @see #stackVertically(Collection, Class)
     * @see #stackHorizontally(Collection)
     */
    public static <M extends AbstractMatrix<?, ?, ?, ?, M>> M stackVertically(final Collection<? extends M> matrices)
            throws IllegalArgumentException, SecurityException {
        return stack(snapshotNonEmptyMatrices(matrices, cs.matrices), true);
    }

    /**
     * Stacks the given matrices horizontally (column-wise concatenation), n-ary form.
     *
     * <p>All matrices must have the same row count. The result has the columns of the first
     * matrix on the left, followed by the columns of each subsequent matrix in iteration order.
     * Equivalent to chaining {@link AbstractMatrix#stackHorizontally(AbstractMatrix)} calls,
     * but avoids the boilerplate when stacking three or more matrices.</p>
     *
     * <p>All inputs are copied into one result allocation in encounter order. For {@link Matrix} inputs
     * whose element types differ, the result's element type is resolved left to right, each step combining
     * the type resolved so far with the next input's element type exactly as the pairwise operation would, so
     * the final element type can depend on the input order. To choose the result's element type explicitly,
     * use the overload that takes a target element type.</p>
     *
     * <p>A single input is normally copied. When that input is the shared {@link Matrix#empty()}
     * instance, it is returned as-is because it has no mutable cells. A collection of two or more
     * such inputs produces a new {@code Object}-typed matrix. Primitive {@code 0 x 0} results may
     * reuse their type's shared empty instance.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix a = IntMatrix.wrap(new int[][] {{1}, {2}});
     * IntMatrix b = IntMatrix.wrap(new int[][] {{3}, {4}});
     * IntMatrix c = IntMatrix.wrap(new int[][] {{5}, {6}});
     * IntMatrix stacked = Matrices.stackHorizontally(Arrays.asList(a, b, c));
     * // stacked is 2x3: [[1, 3, 5], [2, 4, 6]]  (stacked.get(1, 2) == 6)
     *
     * IntMatrix single = Matrices.stackHorizontally(Arrays.asList(a));
     * // single is a 2x1 copy of a: [[1], [2]]
     *
     * IntMatrix tall = IntMatrix.wrap(new int[][] {{7}, {8}, {9}});       // 3x1, mismatched rows
     * Matrices.stackHorizontally(Arrays.asList(a, tall));               // throws IllegalArgumentException (2 rows vs 3 rows)
     * Matrices.stackHorizontally(Collections.<IntMatrix> emptyList());  // throws IllegalArgumentException (empty)
     * }</pre>
     *
     * @param <M> the matrix type
     * @param matrices the matrices to stack horizontally, must not be {@code null}, empty, or contain {@code null} elements
     * @return a matrix containing the columns of all input matrices, never {@code null}; normally a new
     *         instance, with the shared empty-instance exceptions described above
     * @throws IllegalArgumentException if {@code matrices} is {@code null}, empty, contains {@code null} elements, contains matrices with
     *         mismatched row counts, or the combined column count exceeds {@code Integer.MAX_VALUE}
     * @throws SecurityException if a security manager denies access to type metadata while inferring the common runtime element type
     * @see AbstractMatrix#stackHorizontally(AbstractMatrix)
     * @see #stackHorizontally(Collection, Class)
     * @see #stackVertically(Collection)
     */
    public static <M extends AbstractMatrix<?, ?, ?, ?, M>> M stackHorizontally(final Collection<? extends M> matrices)
            throws IllegalArgumentException, SecurityException {
        return stack(snapshotNonEmptyMatrices(matrices, cs.matrices), false);
    }

    /**
     * Stacks a non-empty collection of generic {@link Matrix} instances vertically into a new matrix
     * whose rows have the exact writable runtime component type {@code targetElementType}.
     *
     * <p>Unlike {@link #stackVertically(Collection)}, this overload never infers the result's element type
     * from the inputs: every input element is copied into rows of exactly {@code targetElementType},
     * which must be able to store every input matrix's runtime element type.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> ints = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}});
     * Matrix<Double> doubles = Matrix.wrap(Double.class, new Double[][] {{3.5, 4.5}});
     * Matrix<Number> stacked = Matrices.stackVertically(Arrays.asList(ints, doubles), Number.class);
     * // stacked.elementType() == Number.class, stacked.rowCount() == 2
     * }</pre>
     *
     * @param <T> the element type of the stacked result matrix
     * @param matrices the matrices to stack vertically; must not be {@code null}, empty, or contain {@code null} elements
     * @param targetElementType the exact runtime element type of the result matrix; primitive scalar types are auto-wrapped,
     *        must not be {@code null} or {@code void.class}, and must be assignable from every input matrix's runtime element type
     * @return a newly allocated {@link Matrix} containing all rows in encounter order
     * @throws IllegalArgumentException if {@code matrices} is {@code null}, empty, or contains {@code null} elements; if column counts differ;
     *         if the combined row count exceeds {@code Integer.MAX_VALUE}; if {@code targetElementType} is {@code null}, {@code void.class}, or
     *         cannot safely store an input matrix's runtime element type
     * @see Matrix#stackVertically(Matrix, Class)
     * @see #stackHorizontally(Collection, Class)
     */
    public static <T> Matrix<T> stackVertically(final Collection<? extends Matrix<? extends T>> matrices, final Class<T> targetElementType)
            throws IllegalArgumentException {
        return stackTypedMatrices(matrices, targetElementType, true);
    }

    /**
     * Stacks a non-empty collection of generic {@link Matrix} instances horizontally into a new matrix
     * whose rows have the exact writable runtime component type {@code targetElementType}.
     *
     * <p>Unlike {@link #stackHorizontally(Collection)}, this overload never infers the result's element type
     * from the inputs: every input element is copied into rows of exactly {@code targetElementType},
     * which must be able to store every input matrix's runtime element type.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> ints = Matrix.wrap(Integer.class, new Integer[][] {{1}, {2}});
     * Matrix<Double> doubles = Matrix.wrap(Double.class, new Double[][] {{3.5}, {4.5}});
     * Matrix<Number> stacked = Matrices.stackHorizontally(Arrays.asList(ints, doubles), Number.class);
     * // stacked.elementType() == Number.class, stacked.columnCount() == 2
     * }</pre>
     *
     * @param <T> the element type of the stacked result matrix
     * @param matrices the matrices to stack horizontally; must not be {@code null}, empty, or contain {@code null} elements
     * @param targetElementType the exact runtime element type of the result matrix; primitive scalar types are auto-wrapped,
     *        must not be {@code null} or {@code void.class}, and must be assignable from every input matrix's runtime element type
     * @return a newly allocated {@link Matrix} containing all columns in encounter order
     * @throws IllegalArgumentException if {@code matrices} is {@code null}, empty, or contains {@code null} elements; if row counts differ;
     *         if the combined column count exceeds {@code Integer.MAX_VALUE}; if {@code targetElementType} is {@code null}, {@code void.class}, or
     *         cannot safely store an input matrix's runtime element type
     * @see Matrix#stackHorizontally(Matrix, Class)
     * @see #stackVertically(Collection, Class)
     */
    public static <T> Matrix<T> stackHorizontally(final Collection<? extends Matrix<? extends T>> matrices, final Class<T> targetElementType)
            throws IllegalArgumentException {
        return stackTypedMatrices(matrices, targetElementType, false);
    }

    /**
     * Validates and stacks generic matrices into explicitly typed storage in a single pass.
     *
     * @param <T> the result element type
     * @param matrices the matrix collection to validate and stack
     * @param targetElementType the requested result element type
     * @param vertically {@code true} for vertical stacking; {@code false} for horizontal stacking
     * @return a newly allocated {@link Matrix} with runtime element type {@code normalizeElementType(targetElementType)}
     * @throws IllegalArgumentException if any argument, dimension, or element-type constraint is violated
     */
    @SuppressWarnings("unchecked")
    private static <T> Matrix<T> stackTypedMatrices(final Collection<? extends Matrix<? extends T>> matrices, final Class<T> targetElementType,
            final boolean vertically) throws IllegalArgumentException {
        // Validate the collection in signature order before taking the snapshot, then re-run the same checks on the
        // snapshot so a collection mutated in between cannot slip invalid input past them.
        N.checkArgNotEmpty(matrices, cs.matrices);
        checkStackDimensions(matrices, vertically);
        N.checkArgNotNull(targetElementType, cs.targetElementType);
        final Class<T> normalizedTargetType = normalizeElementType(targetElementType);
        checkStackElementTypes(matrices, normalizedTargetType);

        final Matrix<?>[] snapshot = matrices.toArray((Matrix<?>[]) EMPTY_OBJECT_MATRICES);
        final int mergedDimension = checkStackDimensions(snapshot, vertically);
        checkStackElementTypes(snapshot, normalizedTargetType);

        return copyStackedMatrices(snapshot, mergedDimension, normalizedTargetType, vertically);
    }

    /**
     * Validates that {@code matrices} is non-empty, contains no {@code null} elements, shares the first matrix's column
     * count (vertical) or row count (horizontal), and that the concatenated dimension does not exceed {@code Integer.MAX_VALUE}.
     *
     * <p>Every element is scanned for {@code null} in the same pass before any dimension or overflow error is thrown, so a
     * later {@code null} element always takes precedence over an earlier dimension mismatch.</p>
     *
     * @param matrices the matrices to validate; must not be {@code null}
     * @param vertically {@code true} for vertical stacking; {@code false} for horizontal stacking
     * @return the validated merged row count (vertical) or merged column count (horizontal)
     * @throws IllegalArgumentException if {@code matrices} is empty or contains {@code null}, if a required dimension differs, or if the
     *         concatenated dimension exceeds {@code Integer.MAX_VALUE}
     */
    private static int checkStackDimensions(final Iterable<? extends AbstractMatrix<?, ?, ?, ?, ?>> matrices, final boolean vertically)
            throws IllegalArgumentException {
        final Iterator<? extends AbstractMatrix<?, ?, ?, ?, ?>> it = matrices.iterator();

        if (!it.hasNext()) {
            throw new IllegalArgumentException("'" + cs.matrices + "' cannot be null or empty");
        }

        final AbstractMatrix<?, ?, ?, ?, ?> first = it.next();

        if (first == null) {
            throw new IllegalArgumentException(cs.matrices + "[0] is null");
        }

        long accumulated = vertically ? first.rowCount : first.columnCount;
        IllegalArgumentException dimensionError = null;
        int idx = 1;

        // Fuse null and dimension/overflow validation into one pass while deferring dimension errors so a
        // later null element is still reported before an earlier shape or overflow mismatch.
        while (it.hasNext()) {
            final AbstractMatrix<?, ?, ?, ?, ?> current = it.next();

            if (current == null) {
                throw new IllegalArgumentException(cs.matrices + "[" + idx + "] is null");
            }

            if (dimensionError == null) {
                if (vertically) {
                    if (first.columnCount != current.columnCount) {
                        dimensionError = new IllegalArgumentException(
                                AbstractMatrix.formatMsg(AbstractMatrix.MSG_VSTACK_COLUMN_MISMATCH, first.columnCount, current.columnCount));
                    } else {
                        final long merged = accumulated + current.rowCount;
                        if (merged > Integer.MAX_VALUE) {
                            dimensionError = new IllegalArgumentException(
                                    AbstractMatrix.formatMsg("Merged row count overflow: {} + {} = {}", accumulated, current.rowCount, merged));
                        } else {
                            accumulated = merged;
                        }
                    }
                } else {
                    if (first.rowCount != current.rowCount) {
                        dimensionError = new IllegalArgumentException(
                                AbstractMatrix.formatMsg(AbstractMatrix.MSG_HSTACK_ROW_MISMATCH, first.rowCount, current.rowCount));
                    } else {
                        final long merged = accumulated + current.columnCount;
                        if (merged > Integer.MAX_VALUE) {
                            dimensionError = new IllegalArgumentException(
                                    AbstractMatrix.formatMsg("Merged column count overflow: {} + {} = {}", accumulated, current.columnCount, merged));
                        } else {
                            accumulated = merged;
                        }
                    }
                }
            }

            idx++;
        }

        if (dimensionError != null) {
            throw dimensionError;
        }

        return (int) accumulated;
    }

    /**
     * Indexed-array counterpart of {@link #checkStackDimensions(Iterable, boolean)} for snapshotted inputs,
     * avoiding wrapper list and iterator allocations.
     *
     * @param matrices the snapshotted matrices to validate; must not be {@code null}
     * @param vertically {@code true} for vertical stacking; {@code false} for horizontal stacking
     * @return the validated merged row count (vertical) or merged column count (horizontal)
     * @throws IllegalArgumentException if {@code matrices} is empty or contains {@code null}, if a required dimension differs, or if the
     *         concatenated dimension exceeds {@code Integer.MAX_VALUE}
     */
    private static int checkStackDimensions(final AbstractMatrix<?, ?, ?, ?, ?>[] matrices, final boolean vertically) throws IllegalArgumentException {
        if (matrices.length == 0) {
            throw new IllegalArgumentException("'" + cs.matrices + "' cannot be null or empty");
        }

        final AbstractMatrix<?, ?, ?, ?, ?> first = matrices[0];

        if (first == null) {
            throw new IllegalArgumentException(cs.matrices + "[0] is null");
        }

        long accumulated = vertically ? first.rowCount : first.columnCount;
        IllegalArgumentException dimensionError = null;

        for (int i = 1; i < matrices.length; i++) {
            final AbstractMatrix<?, ?, ?, ?, ?> current = matrices[i];

            if (current == null) {
                throw new IllegalArgumentException(cs.matrices + "[" + i + "] is null");
            }

            if (dimensionError == null) {
                if (vertically) {
                    if (first.columnCount != current.columnCount) {
                        dimensionError = new IllegalArgumentException(
                                AbstractMatrix.formatMsg(AbstractMatrix.MSG_VSTACK_COLUMN_MISMATCH, first.columnCount, current.columnCount));
                    } else {
                        final long merged = accumulated + current.rowCount;
                        if (merged > Integer.MAX_VALUE) {
                            dimensionError = new IllegalArgumentException(
                                    AbstractMatrix.formatMsg("Merged row count overflow: {} + {} = {}", accumulated, current.rowCount, merged));
                        } else {
                            accumulated = merged;
                        }
                    }
                } else {
                    if (first.rowCount != current.rowCount) {
                        dimensionError = new IllegalArgumentException(
                                AbstractMatrix.formatMsg(AbstractMatrix.MSG_HSTACK_ROW_MISMATCH, first.rowCount, current.rowCount));
                    } else {
                        final long merged = accumulated + current.columnCount;
                        if (merged > Integer.MAX_VALUE) {
                            dimensionError = new IllegalArgumentException(
                                    AbstractMatrix.formatMsg("Merged column count overflow: {} + {} = {}", accumulated, current.columnCount, merged));
                        } else {
                            accumulated = merged;
                        }
                    }
                }
            }
        }

        if (dimensionError != null) {
            throw dimensionError;
        }

        return (int) accumulated;
    }

    /**
     * Verifies that every matrix has a runtime element type that {@code normalizedTargetType} can store.
     *
     * @param matrices the matrices to check; must not be {@code null}
     * @param normalizedTargetType the validated, normalized target element type
     * @throws IllegalArgumentException if a matrix is {@code null} or its runtime element type is not assignable to
     *         {@code normalizedTargetType}
     */
    private static void checkStackElementTypes(final Iterable<? extends Matrix<?>> matrices, final Class<?> normalizedTargetType)
            throws IllegalArgumentException {
        int idx = 0;

        for (final Matrix<?> m : matrices) {
            if (m == null) {
                throw new IllegalArgumentException(cs.matrices + "[" + idx + "] is null");
            }

            if (!normalizedTargetType.isAssignableFrom(m.elementType)) {
                throw new IllegalArgumentException(AbstractMatrix.formatMsg("Target element type {} cannot safely store {}[{}]'s runtime element type {}",
                        normalizedTargetType.getTypeName(), cs.matrices, idx, m.elementType.getTypeName()));
            }

            idx++;
        }
    }

    /**
     * Indexed-array counterpart of {@link #checkStackElementTypes(Iterable, Class)} for snapshotted inputs.
     *
     * @param matrices the snapshotted matrices to check; must not be {@code null}
     * @param normalizedTargetType the validated, normalized target element type
     * @throws IllegalArgumentException if a matrix is {@code null} or its runtime element type is not assignable to
     *         {@code normalizedTargetType}
     */
    private static void checkStackElementTypes(final Matrix<?>[] matrices, final Class<?> normalizedTargetType) throws IllegalArgumentException {
        for (int i = 0; i < matrices.length; i++) {
            final Matrix<?> m = matrices[i];

            if (m == null) {
                throw new IllegalArgumentException(cs.matrices + "[" + i + "] is null");
            }

            if (!normalizedTargetType.isAssignableFrom(m.elementType)) {
                throw new IllegalArgumentException(AbstractMatrix.formatMsg("Target element type {} cannot safely store {}[{}]'s runtime element type {}",
                        normalizedTargetType.getTypeName(), cs.matrices, i, m.elementType.getTypeName()));
            }
        }
    }

    /**
     * Copies a validated non-empty snapshot of generic matrices into one newly allocated {@link Matrix} of {@code resultElementType}.
     *
     * @param <T> the result element type
     * @param snapshot the validated non-empty, dimension-compatible matrix snapshot (every element must be a {@link Matrix})
     * @param mergedDimension the pre-validated total row count (vertical) or total column count (horizontal)
     * @param resultElementType the validated, normalized result element type assignable from every input
     * @param vertically {@code true} for vertical stacking; {@code false} for horizontal stacking
     * @return the newly allocated stacked matrix
     */
    @SuppressWarnings("unchecked")
    private static <T> Matrix<T> copyStackedMatrices(final AbstractMatrix<?, ?, ?, ?, ?>[] snapshot, final int mergedDimension,
            final Class<T> resultElementType, final boolean vertically) {
        final AbstractMatrix<?, ?, ?, ?, ?> first = snapshot[0];

        if (vertically) {
            final int resultColumns = first.columnCount;

            if (resultColumns == 0) {
                return Matrix.newResult(newMatrixArray(mergedDimension, 0, resultElementType), resultElementType, 0);
            }

            // Validate dimension depth through newMatrixArray(0, ...) when array-typed, then allocate only the outer T[][]
            // and clone exact-typed source rows directly instead of pre-zeroing inner rows and overwriting them.
            if (resultElementType.isArray()) {
                newMatrixArray(0, resultColumns, resultElementType);
            }

            final Class<?> resultRowType = resultElementType.arrayType();
            final T[][] result = resultElementType == Object.class ? (T[][]) new Object[mergedDimension][]
                    : (T[][]) java.lang.reflect.Array.newInstance(resultRowType, mergedDimension);
            int dstRow = 0;

            for (final AbstractMatrix<?, ?, ?, ?, ?> m : snapshot) {
                for (final Object srcRow : m.a) {
                    if (srcRow.getClass() == resultRowType) {
                        result[dstRow++] = ((T[]) srcRow).clone();
                    } else {
                        final T[] copy = resultElementType == Object.class ? (T[]) new Object[resultColumns]
                                : (T[]) java.lang.reflect.Array.newInstance(resultElementType, resultColumns);
                        System.arraycopy(srcRow, 0, copy, 0, resultColumns);
                        result[dstRow++] = copy;
                    }
                }
            }

            return Matrix.newResult(result, resultElementType, resultColumns);
        } else {
            final int resultRows = first.rowCount;
            final T[][] result = newMatrixArray(resultRows, mergedDimension, resultElementType);

            if (mergedDimension > 0) {
                for (int r = 0; r < resultRows; r++) {
                    final T[] dstRow = result[r];
                    int dstCol = 0;
                    for (final AbstractMatrix<?, ?, ?, ?, ?> m : snapshot) {
                        if (m.columnCount > 0) {
                            System.arraycopy(m.a[r], 0, dstRow, dstCol, m.columnCount);
                            dstCol += m.columnCount;
                        }
                    }
                }
            }

            return Matrix.newResult(result, resultElementType, mergedDimension);
        }
    }

    /**
     * Stacks a validated, non-empty snapshot of matrices in encounter order. A single input is
     * copied, except that the shared {@link Matrix#empty()} instance is returned as-is.
     *
     * @param <M> the concrete matrix type
     * @param matrices the matrices to stack; must be non-{@code null}, non-empty, contain no
     *                 {@code null} elements, and have dimensions compatible with the selected direction
     * @param vertically {@code true} to append rows; {@code false} to append columns
     * @return the vertically or horizontally stacked matrix
     * @throws IllegalArgumentException if the matrices have incompatible dimensions, or if the combined row (vertical) or column (horizontal)
     *         count exceeds {@code Integer.MAX_VALUE}
     * @throws SecurityException if a security manager denies access to type metadata while inferring the common runtime element type
     */
    private static <M extends AbstractMatrix<?, ?, ?, ?, M>> M stack(final M[] matrices, final boolean vertically)
            throws IllegalArgumentException, SecurityException {
        if (matrices.length == 1) {
            final M only = matrices[0];

            // The shared Object-typed empty matrix has no cells that a caller can mutate.
            return only instanceof Matrix<?> matrix && matrix.isSharedEmptyMatrix() ? only : only.copy();
        }

        // Matrix<T> inputs with differing element types preserve the exact left-to-right pairwise common-type
        // resolution while copying cells in a single pass instead of O(k^2 * N) intermediate allocations.
        if (!hasCompatibleStackStorage(matrices)) {
            final int mergedDimension = checkStackDimensions(matrices, vertically);

            // Raw or unchecked collections mixing distinct AbstractMatrix subclasses (e.g. IntMatrix and DoubleMatrix)
            // cannot be stacked; fail explicitly with IllegalArgumentException instead of synthetic-bridge ClassCastException.
            final Class<?> firstClass = matrices[0].getClass();
            for (int i = 1; i < matrices.length; i++) {
                if (matrices[i].getClass() != firstClass) {
                    throw new IllegalArgumentException(AbstractMatrix.formatMsg("Cannot stack matrices of different types: {}[0] is {} but {}[{}] is {}",
                            cs.matrices, firstClass.getName(), cs.matrices, i, matrices[i].getClass().getName()));
                }
            }

            // Every matrix class is final, and inputs of one primitive matrix class always have compatible storage, so these
            // are Matrix inputs whose element types differ.
            Class<?> mergedType = matrices[0].elementType;
            for (int i = 1; i < matrices.length; i++) {
                mergedType = resolveCommonAssignableType(mergedType, matrices[i].elementType);
            }

            @SuppressWarnings("unchecked")
            final M singlePassResult = (M) copyStackedMatrices(matrices, mergedDimension, (Class<Object>) mergedType, vertically);
            return singlePassResult;
        }

        return stackCompatibleStorage(matrices, vertically);
    }

    /**
     * Stacks storage-compatible matrices with one result allocation and one pass over the inputs.
     * Pairwise folding repeatedly copied cells, making n-ary stacking needlessly super-linear.
     *
     * @param <M> the concrete matrix type
     * @param matrices the validated non-empty snapshot of non-null matrices with compatible storage
     * @param vertically whether to append rows instead of columns
     * @return a new matrix containing all input rows or columns in array order
     * @throws IllegalArgumentException if the column counts (vertical) or row counts (horizontal) differ, or if the combined row (vertical) or
     *         column (horizontal) count exceeds {@code Integer.MAX_VALUE}
     */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static <M extends AbstractMatrix<?, ?, ?, ?, M>> M stackCompatibleStorage(final M[] matrices, final boolean vertically)
            throws IllegalArgumentException {
        final AbstractMatrix first = matrices[0];
        final Object[] resultRows;
        final int resultColumnCount;

        if (vertically) {
            long totalRows = 0;

            for (final M matrix : matrices) {
                if (matrix.columnCount != first.columnCount) {
                    throw new IllegalArgumentException(
                            AbstractMatrix.formatMsg(AbstractMatrix.MSG_VSTACK_COLUMN_MISMATCH, first.columnCount, matrix.columnCount));
                }

                final long merged = totalRows + matrix.rowCount;
                if (merged > Integer.MAX_VALUE) {
                    throw new IllegalArgumentException(AbstractMatrix.formatMsg("Merged row count overflow: {} + {} = {}", totalRows, matrix.rowCount, merged));
                }
                totalRows = merged;
            }

            resultColumnCount = first.columnCount;
            final Class<?> resultRowType = first.a.getClass().getComponentType();
            // Allocate every copied row from the RESULT's row type, not the source row's. A covariant
            // source row (a Long[] row inside a Matrix<Number>) would otherwise be carried into the
            // result, which would then reject writes the pairwise stackVertically(M) accepts.
            final Class<?> copiedRowComponentType = resultRowType.getComponentType();

            if (resultColumnCount == 0) {
                // Allocate all identity-distinct 0-length rows in one native call and skip per-row cloning.
                resultRows = (Object[]) java.lang.reflect.Array.newInstance(copiedRowComponentType, (int) totalRows, 0);
            } else {
                resultRows = (Object[]) java.lang.reflect.Array.newInstance(resultRowType, (int) totalRows);
                int targetRow = 0;

                for (final M matrix : matrices) {
                    for (final Object sourceRow : matrix.a) {
                        if (sourceRow.getClass() == resultRowType) {
                            resultRows[targetRow++] = cloneRow(sourceRow);
                        } else {
                            final Object copy = java.lang.reflect.Array.newInstance(copiedRowComponentType, resultColumnCount);
                            System.arraycopy(sourceRow, 0, copy, 0, resultColumnCount);
                            resultRows[targetRow++] = copy;
                        }
                    }
                }
            }
        } else {
            long totalColumns = 0;

            for (final M matrix : matrices) {
                if (matrix.rowCount != first.rowCount) {
                    throw new IllegalArgumentException(AbstractMatrix.formatMsg(AbstractMatrix.MSG_HSTACK_ROW_MISMATCH, first.rowCount, matrix.rowCount));
                }

                final long merged = totalColumns + matrix.columnCount;
                if (merged > Integer.MAX_VALUE) {
                    throw new IllegalArgumentException(
                            AbstractMatrix.formatMsg("Merged column count overflow: {} + {} = {}", totalColumns, matrix.columnCount, merged));
                }
                totalColumns = merged;
            }

            resultColumnCount = (int) totalColumns;
            final Class<?> resultRowType = first.a.getClass().getComponentType();
            final Class<?> componentType = resultRowType.getComponentType();

            if (first.rowCount <= 8) {
                resultRows = (Object[]) java.lang.reflect.Array.newInstance(componentType, first.rowCount, resultColumnCount);
            } else {
                // Avoid the native multi-dimensional C++ slow path when allocating many rows.
                resultRows = (Object[]) java.lang.reflect.Array.newInstance(resultRowType, first.rowCount);
                for (int i = 0; i < first.rowCount; i++) {
                    resultRows[i] = java.lang.reflect.Array.newInstance(componentType, resultColumnCount);
                }
            }

            if (resultColumnCount > 0) {
                for (int i = 0; i < first.rowCount; i++) {
                    final Object resultRow = resultRows[i];
                    int targetColumn = 0;

                    for (final M matrix : matrices) {
                        if (matrix.columnCount > 0) {
                            System.arraycopy(matrix.a[i], 0, resultRow, targetColumn, matrix.columnCount);
                            targetColumn += matrix.columnCount;
                        }
                    }
                }
            }
        }

        return (M) newMatrixLike(first, resultRows, resultColumnCount);
    }

    /**
     * Clones a single-dimensional backing row array directly without reflective array creation.
     *
     * @param sourceRow the non-{@code null} row array whose exact runtime type already matches the result row type
     * @return a newly allocated shallow copy of {@code sourceRow}
     */
    private static Object cloneRow(final Object sourceRow) {
        if (sourceRow instanceof final int[] row) {
            return row.clone();
        } else if (sourceRow instanceof final double[] row) {
            return row.clone();
        } else if (sourceRow instanceof final long[] row) {
            return row.clone();
        } else if (sourceRow instanceof final float[] row) {
            return row.clone();
        } else if (sourceRow instanceof final boolean[] row) {
            return row.clone();
        } else if (sourceRow instanceof final byte[] row) {
            return row.clone();
        } else if (sourceRow instanceof final short[] row) {
            return row.clone();
        } else if (sourceRow instanceof final char[] row) {
            return row.clone();
        }

        return ((Object[]) sourceRow).clone();
    }

    /**
     * Wraps freshly allocated rows in the same concrete matrix type as {@code template}.
     *
     * @param template a supported, non-null matrix whose type matches {@code rows}
     * @param rows rectangular, identity-distinct rows of the template's runtime array type
     * @param columnCount the non-negative logical column count matching every row
     * @return the new matrix
     * @throws IllegalArgumentException if the template has an unsupported matrix type, or, for a {@link Matrix} template, the rows'
     *         runtime component type does not match its element type; the rows' shape and identity are trusted, not re-validated
     */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static AbstractMatrix newMatrixLike(final AbstractMatrix template, final Object[] rows, final int columnCount) throws IllegalArgumentException {
        if (template instanceof BooleanMatrix) {
            return BooleanMatrix.wrapResult((boolean[][]) rows, columnCount);
        } else if (template instanceof ByteMatrix) {
            return ByteMatrix.wrapResult((byte[][]) rows, columnCount);
        } else if (template instanceof CharMatrix) {
            return CharMatrix.wrapResult((char[][]) rows, columnCount);
        } else if (template instanceof ShortMatrix) {
            return ShortMatrix.wrapResult((short[][]) rows, columnCount);
        } else if (template instanceof IntMatrix) {
            return IntMatrix.wrapResult((int[][]) rows, columnCount);
        } else if (template instanceof LongMatrix) {
            return LongMatrix.wrapResult((long[][]) rows, columnCount);
        } else if (template instanceof FloatMatrix) {
            return FloatMatrix.wrapResult((float[][]) rows, columnCount);
        } else if (template instanceof DoubleMatrix) {
            return DoubleMatrix.wrapResult((double[][]) rows, columnCount);
        } else if (template instanceof Matrix<?> matrix) {
            return Matrix.newResult((Object[][]) rows, (Class<Object>) matrix.elementType, columnCount);
        }

        throw new IllegalArgumentException("Unsupported matrix type: " + template.getClass().getName());
    }

    /**
     * Checks whether all matrices in the snapshot share the same runtime storage: the same
     * matrix class and, for generic {@link Matrix} instances, the same runtime element type.
     * Only then may n-ary stacking copy the inputs directly into one result allocation.
     *
     * @param matrices the matrices to check, must be non-empty and contain no {@code null} elements
     * @return {@code true} if all matrices have compatible storage for direct stacking
     */
    private static boolean hasCompatibleStackStorage(final AbstractMatrix<?, ?, ?, ?, ?>[] matrices) {
        final AbstractMatrix<?, ?, ?, ?, ?> first = matrices[0];
        final Class<?> matrixClass = first.getClass();
        final Class<?> elementType = first instanceof Matrix<?> ? ((Matrix<?>) first).elementType : null;

        for (int i = 1; i < matrices.length; i++) {
            final AbstractMatrix<?, ?, ?, ?, ?> current = matrices[i];

            if (current.getClass() != matrixClass || (elementType != null && ((Matrix<?>) current).elementType != elementType)) {
                return false;
            }
        }

        return true;
    }

    /**
     * Combines two {@link ByteMatrix} objects element-wise using a binary operator.
     *
     * <p>This method performs element-wise combination of two byte matrices using the provided
     * binary operator. For each position (i, j), the function is called with the corresponding
     * elements from both matrices: {@code zipFunction.applyAsByte(a[i][j], b[i][j])}.</p>
     *
     * <p>Both matrices must have identical dimensions (same number of rows and columns).
     * The operation delegates to the {@link ByteMatrix#zipWith(ByteMatrix, Throwables.ByteBinaryOperator)} method.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix m1 = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * ByteMatrix m2 = ByteMatrix.wrap(new byte[][] {{5, 6}, {7, 8}});
     *
     * ByteMatrix sum = Matrices.zip(m1, m2, (a, b) -> (byte) (a + b));
     * // sum is [[6, 8], [10, 12]]  (sum.get(1, 1) == 12)
     *
     * ByteMatrix max = Matrices.zip(m1, m2, (a, b) -> (byte) Math.max(a, b));
     * // max is [[5, 6], [7, 8]]  (max.get(0, 0) == 5)
     *
     * ByteMatrix wrong = ByteMatrix.wrap(new byte[][] {{1, 2, 3}});      // 1x3, different shape
     * Matrices.zip(m1, wrong, (a, b) -> (byte) (a + b));               // throws IllegalArgumentException (shape mismatch)
     * Matrices.zip(m1, (ByteMatrix) null, (a, b) -> (byte) (a + b));   // throws IllegalArgumentException (null b)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param a the first matrix, must not be {@code null}
     * @param b the second matrix, must not be {@code null} and must have the same shape as {@code a}
     * @param zipFunction the binary operator to combine corresponding elements from both matrices, must not be {@code null} and must be thread-safe if execution is parallelized
     * @return a {@link ByteMatrix} containing the results of applying the function to each pair of elements, never {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code b} is {@code null} or its shape differs from {@code a}'s shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @see #zip(ByteMatrix, ByteMatrix, ByteMatrix, Throwables.ByteTernaryOperator)
     * @see #zip(Collection, Throwables.ByteBinaryOperator)
     * @see ByteMatrix#zipWith(ByteMatrix, Throwables.ByteBinaryOperator)
     */
    public static <E extends Exception> ByteMatrix zip(final ByteMatrix a, final ByteMatrix b, final Throwables.ByteBinaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        checkShapeForZip(a, b);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        return a.zipWith(b, zipFunction);
    }

    /**
     * Combines three {@link ByteMatrix} objects element-wise using a ternary operator.
     *
     * <p>This method performs element-wise combination of three byte matrices using the provided
     * ternary operator. For each position (i, j), the function is called with the corresponding
     * elements from all three matrices: {@code zipFunction.applyAsByte(a[i][j], b[i][j], c[i][j])}.</p>
     *
     * <p>All three matrices must have identical dimensions (same number of rows and columns).
     * The operation delegates to the {@link ByteMatrix#zipWith(ByteMatrix, ByteMatrix, Throwables.ByteTernaryOperator)} method.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix m1 = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * ByteMatrix m2 = ByteMatrix.wrap(new byte[][] {{5, 6}, {7, 8}});
     * ByteMatrix m3 = ByteMatrix.wrap(new byte[][] {{10, 20}, {30, 40}});
     *
     * ByteMatrix result = Matrices.zip(m1, m2, m3, (a, b, c) -> (byte) (a + b + c));
     * // result is [[16, 28], [40, 52]]  (result.get(1, 1) == 52)
     *
     * ByteMatrix min = Matrices.zip(m1, m2, m3, (a, b, c) -> (byte) Math.min(a, Math.min(b, c)));
     * // min is [[1, 2], [3, 4]]  (min.get(0, 0) == 1)
     *
     * ByteMatrix wrong = ByteMatrix.wrap(new byte[][] {{1, 2, 3}});       // 1x3, different shape
     * Matrices.zip(m1, m2, wrong, (a, b, c) -> (byte) (a + b + c));     // throws IllegalArgumentException (shape mismatch)
     * Matrices.zip(m1, m2, (ByteMatrix) null, (a, b, c) -> (byte) 0);   // throws IllegalArgumentException (null c)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param a the first matrix, must not be {@code null}
     * @param b the second matrix, must not be {@code null} and must have the same shape as {@code a}
     * @param c the third matrix, must not be {@code null} and must have the same shape as {@code a} and {@code b}
     * @param zipFunction the ternary operator to combine corresponding elements from all three matrices, must not be {@code null} and must be thread-safe if execution is parallelized
     * @return a {@link ByteMatrix} containing the results of applying the function to each triple of elements, never {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code b} is {@code null} or its shape differs from {@code a}'s shape,
     *         if {@code c} is {@code null} or its shape differs from {@code a}'s shape, or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @see #zip(ByteMatrix, ByteMatrix, Throwables.ByteBinaryOperator)
     * @see #zip(Collection, Throwables.ByteBinaryOperator)
     * @see ByteMatrix#zipWith(ByteMatrix, ByteMatrix, Throwables.ByteTernaryOperator)
     */
    public static <E extends Exception> ByteMatrix zip(final ByteMatrix a, final ByteMatrix b, final ByteMatrix c,
            final Throwables.ByteTernaryOperator<E> zipFunction) throws IllegalArgumentException, E {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        checkShapeForZip(a, b);
        N.checkArgNotNull(c, cs.c);
        checkThirdShapeForZip(a, c);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        return a.zipWith(b, c, zipFunction);
    }

    /**
     * Combines multiple {@link ByteMatrix} objects element-wise using a binary operator applied as a left fold.
     *
     * <p>This method combines an arbitrary number of byte matrices by folding the binary operator
     * left-to-right across all matrices at each cell position. For a collection of matrices [m1, m2, m3, ...],
     * the result at position (i, j) is computed as:</p>
     * <pre>{@code
     * // result[i][j] = zipFunction(zipFunction(m1[i][j], m2[i][j]), m3[i][j])...
     * }</pre>
     *
     * <p>Within any single cell, matrices are folded sequentially in collection iteration order; distinct
     * cells may be processed in parallel according to the current thread's {@link ParallelMode} setting
     * ({@link #getParallelMode()}).</p>
     *
     * <p>All matrices in the collection must have identical dimensions. The operation is optimized
     * for single and two-element collections:</p>
     * <ul>
     * <li>One matrix: Returns a copy of that matrix without invoking {@code zipFunction}</li>
     * <li>Two matrices: Directly applies the binary operator</li>
     * <li>Three or more: Folds the operator left-to-right across the matrices at each cell</li>
     * </ul>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix m1 = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * ByteMatrix m2 = ByteMatrix.wrap(new byte[][] {{5, 6}, {7, 8}});
     * ByteMatrix m3 = ByteMatrix.wrap(new byte[][] {{9, 10}, {11, 12}});
     *
     * ByteMatrix sum = Matrices.zip(Arrays.asList(m1, m2, m3), (a, b) -> (byte) (a + b));
     * // sum is [[15, 18], [21, 24]]  (sum.get(0, 0) == 15)
     *
     * ByteMatrix copy = Matrices.zip(Arrays.asList(m1), (a, b) -> (byte) (a + b));
     * // copy is a copy of m1: [[1, 2], [3, 4]]  (binary op never invoked for a single matrix)
     *
     * ByteMatrix wrong = ByteMatrix.wrap(new byte[][] {{1, 2, 3}});                   // different shape
     * Matrices.zip(Arrays.asList(m1, wrong), (a, b) -> (byte) (a + b));             // throws IllegalArgumentException (shape mismatch)
     * Matrices.zip(Collections.<ByteMatrix> emptyList(), (a, b) -> (byte) (a + b)); // throws IllegalArgumentException (empty)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the binary operator to fold elements left-to-right at each cell, must not be {@code null} and must be thread-safe if execution is parallelized
     * @return a {@link ByteMatrix} containing the combined results, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while combining values from two or more matrices at a visited cell
     * @see #zip(ByteMatrix, ByteMatrix, Throwables.ByteBinaryOperator)
     * @see #zip(ByteMatrix, ByteMatrix, ByteMatrix, Throwables.ByteTernaryOperator)
     * @see #zipToObj(Collection, Throwables.ByteNFunction, Class)
     */
    public static <E extends Exception> ByteMatrix zip(final Collection<ByteMatrix> coll, final Throwables.ByteBinaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        checkShapeForZip(coll);
        N.checkArgNotNull(zipFunction, cs.zipFunction);
        final ByteMatrix[] matrices = snapshotSameShapeForZip(coll, EMPTY_BYTE_MATRICES);

        final int size = matrices.length;

        if (size == 1) {
            return matrices[0].copy();
        } else if (size == 2) {
            return matrices[0].zipWith(matrices[1], zipFunction);
        }

        final int rowCount = matrices[0].rowCount;
        final int columnCount = matrices[0].columnCount;

        if (rowCount == 0 && columnCount == 0) {
            return ByteMatrix.empty();
        }

        final byte[][] result = new byte[rowCount][columnCount];

        if (rowCount > 0 && columnCount > 0) {
            if (Matrices.shouldRunInParallel(matrices[0], saturatedMultiply(matrices[0].elementCount, size))) {
                forEachBlockInParallel(rowCount, columnCount, Byte.BYTES, size, (fromRow, toRow, fromCol, toCol) -> {
                    // Hoisting one row reference per input keeps the inner loop on plain arrays, but only pays off when
                    // the band is wider than 1 column and stays bounded to MAX_HOISTED_FOLD_INPUTS per task.
                    if (toCol - fromCol > 1 && size <= MAX_HOISTED_FOLD_INPUTS) {
                        final byte[][] rows = new byte[size][];

                        for (int i = fromRow; i < toRow; i++) {
                            for (int k = 0; k < size; k++) {
                                rows[k] = matrices[k].a[i];
                            }

                            final byte[] firstRow = rows[0];
                            final byte[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                byte zipped = firstRow[j];

                                for (int k = 1; k < size; k++) {
                                    zipped = zipFunction.applyAsByte(zipped, rows[k][j]);
                                }

                                resultRow[j] = zipped;
                            }
                        }
                    } else {
                        for (int i = fromRow; i < toRow; i++) {
                            final byte[] firstRow = matrices[0].a[i];
                            final byte[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                byte zipped = firstRow[j];

                                for (int k = 1; k < size; k++) {
                                    zipped = zipFunction.applyAsByte(zipped, matrices[k].a[i][j]);
                                }

                                resultRow[j] = zipped;
                            }
                        }
                    }
                });
            } else if (columnCount > 1) {
                // One reused buffer holds the current row of every input, so the inner loops index plain arrays. It needs no
                // MAX_HOISTED_FOLD_INPUTS cap: a single buffer per call is no larger than the input snapshot, while reading
                // matrices[k].a[i][j] per cell made sequential folds of more than 1024 inputs 2-3x slower.
                final byte[][] rows = new byte[size][];

                for (int i = 0; i < rowCount; i++) {
                    for (int k = 0; k < size; k++) {
                        rows[k] = matrices[k].a[i];
                    }

                    final byte[] firstRow = rows[0];
                    final byte[] resultRow = result[i];

                    for (int j = 0; j < columnCount; j++) {
                        byte zipped = firstRow[j];

                        for (int k = 1; k < size; k++) {
                            zipped = zipFunction.applyAsByte(zipped, rows[k][j]);
                        }

                        resultRow[j] = zipped;
                    }
                }
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final byte[] firstRow = matrices[0].a[i];
                    final byte[] resultRow = result[i];

                    for (int j = 0; j < columnCount; j++) {
                        byte zipped = firstRow[j];

                        for (int k = 1; k < size; k++) {
                            zipped = zipFunction.applyAsByte(zipped, matrices[k].a[i][j]);
                        }

                        resultRow[j] = zipped;
                    }
                }
            }
        }

        return ByteMatrix.wrapResult(result, columnCount);
    }

    /**
     * Combines two {@link ByteMatrix} objects element-wise using a function that returns {@code Integer} values,
     * producing an {@link IntMatrix}.
     *
     * <p>This method performs element-wise combination of two byte matrices using a function that
     * takes two {@code byte} values and returns an {@code Integer}. The result is collected into
     * an {@link IntMatrix}. This is useful for operations that widen from bytes to integers, such
     * as computing sums or differences that may exceed byte range.</p>
     *
     * <p>Both matrices must have identical dimensions. Execution is automatically parallelized
     * according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}); for
     * empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * not invoked.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix m1 = ByteMatrix.wrap(new byte[][] {{100, 120}, {-50, 80}});
     * ByteMatrix m2 = ByteMatrix.wrap(new byte[][] {{60, 40}, {-30, 90}});
     *
     * IntMatrix sum = Matrices.zipToInt(m1, m2, (a, b) -> a + b);
     * // sum is [[160, 160], [-80, 170]]  (sum.get(0, 0) == 160, no byte overflow)
     *
     * IntMatrix diff = Matrices.zipToInt(m1, m2, (a, b) -> a - b);
     * // diff is [[40, 80], [-20, -10]]  (diff.get(1, 1) == -10)
     *
     * ByteMatrix wrong = ByteMatrix.wrap(new byte[][] {{1, 2, 3}});       // different shape
     * Matrices.zipToInt(m1, wrong, (a, b) -> a + b);                    // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToInt(m1, (ByteMatrix) null, (a, b) -> a + b);        // throws IllegalArgumentException (null b)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param a the first matrix, must not be {@code null}
     * @param b the second matrix, must not be {@code null} and must have the same shape as {@code a}
     * @param zipFunction the function to combine corresponding elements, takes two bytes and returns a non-{@code null} {@code Integer}; must not be {@code null} and must be thread-safe if execution is parallelized
     * @return an {@link IntMatrix} with the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code b} is {@code null} or its shape differs from {@code a}'s shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws NullPointerException if {@code zipFunction} returns {@code null} for any position
     * @see #zipToInt(ByteMatrix, ByteMatrix, ByteMatrix, Throwables.ByteTriFunction)
     * @see #zipToInt(Collection, Throwables.ByteNFunction)
     */
    public static <E extends Exception> IntMatrix zipToInt(final ByteMatrix a, final ByteMatrix b, final Throwables.ByteBiFunction<Integer, E> zipFunction)
            throws IllegalArgumentException, E, NullPointerException {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        checkShapeForZip(a, b);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        final int rowCount = a.rowCount;
        final int columnCount = a.columnCount;

        if (rowCount == 0 && columnCount == 0) {
            return IntMatrix.empty();
        }

        final byte[][] aa = a.a;
        final byte[][] ba = b.a;
        final int[][] result = new int[rowCount][columnCount];

        if (rowCount > 0 && columnCount > 0) {
            if (Matrices.shouldRunInParallel(a)) {
                forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int i = fromRow; i < toRow; i++) {
                        final byte[] aRow = aa[i];
                        final byte[] bRow = ba[i];
                        final int[] resultRow = result[i];

                        for (int j = fromCol; j < toCol; j++) {
                            resultRow[j] = zipFunction.apply(aRow[j], bRow[j]);
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final byte[] aRow = aa[i];
                    final byte[] bRow = ba[i];
                    final int[] resultRow = result[i];

                    for (int j = 0; j < columnCount; j++) {
                        resultRow[j] = zipFunction.apply(aRow[j], bRow[j]);
                    }
                }
            }
        }

        return IntMatrix.wrapResult(result, columnCount);
    }

    /**
     * Combines three {@link ByteMatrix} objects element-wise using a function that returns {@code Integer} values,
     * producing an {@link IntMatrix}.
     *
     * <p>This method performs element-wise combination of three byte matrices using a function that
     * takes three {@code byte} values and returns an {@code Integer}. For each position (i, j), the
     * function is called with elements from all three matrices:
     * {@code zipFunction.apply(a[i][j], b[i][j], c[i][j])}. The result is collected into an
     * {@link IntMatrix}.</p>
     *
     * <p>This is useful for ternary operations that widen from bytes to integers, avoiding byte
     * overflow and providing greater precision.</p>
     *
     * <p>All three matrices must have identical dimensions. Execution is automatically parallelized
     * according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}); for
     * empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * not invoked.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix m1 = ByteMatrix.wrap(new byte[][] {{10, 20}, {30, 40}});
     * ByteMatrix m2 = ByteMatrix.wrap(new byte[][] {{5, 10}, {15, 20}});
     * ByteMatrix m3 = ByteMatrix.wrap(new byte[][] {{2, 3}, {4, 5}});
     *
     * IntMatrix weighted = Matrices.zipToInt(m1, m2, m3, (a, b, c) -> a * 2 + b * 3 + c);
     * // weighted.get(0, 0) == 10*2 + 5*3 + 2 == 37
     *
     * IntMatrix total = Matrices.zipToInt(m1, m2, m3, (a, b, c) -> a + b + c);
     * // total is [[17, 33], [49, 65]]  (total.get(1, 1) == 65)
     *
     * ByteMatrix wrong = ByteMatrix.wrap(new byte[][] {{1, 2, 3}});       // different shape
     * Matrices.zipToInt(m1, m2, wrong, (a, b, c) -> a + b + c);         // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToInt(m1, m2, (ByteMatrix) null, (a, b, c) -> 0);     // throws IllegalArgumentException (null c)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param a the first matrix, must not be {@code null}
     * @param b the second matrix, must not be {@code null} and must have the same shape as {@code a}
     * @param c the third matrix, must not be {@code null} and must have the same shape as {@code a} and {@code b}
     * @param zipFunction the function to combine corresponding elements, takes three bytes and returns a non-{@code null} {@code Integer}; must not be {@code null} and must be thread-safe if execution is parallelized
     * @return an {@link IntMatrix} with the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code b} is {@code null} or its shape differs from {@code a}'s shape,
     *         if {@code c} is {@code null} or its shape differs from {@code a}'s shape, or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws NullPointerException if {@code zipFunction} returns {@code null} for any position
     * @see #zipToInt(ByteMatrix, ByteMatrix, Throwables.ByteBiFunction)
     * @see #zipToInt(Collection, Throwables.ByteNFunction)
     */
    public static <E extends Exception> IntMatrix zipToInt(final ByteMatrix a, final ByteMatrix b, final ByteMatrix c,
            final Throwables.ByteTriFunction<Integer, E> zipFunction) throws IllegalArgumentException, E, NullPointerException {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        checkShapeForZip(a, b);
        N.checkArgNotNull(c, cs.c);
        checkThirdShapeForZip(a, c);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        final int rowCount = a.rowCount;
        final int columnCount = a.columnCount;

        if (rowCount == 0 && columnCount == 0) {
            return IntMatrix.empty();
        }

        final byte[][] aa = a.a;
        final byte[][] ba = b.a;
        final byte[][] ca = c.a;
        final int[][] result = new int[rowCount][columnCount];

        if (rowCount > 0 && columnCount > 0) {
            if (Matrices.shouldRunInParallel(a)) {
                forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int i = fromRow; i < toRow; i++) {
                        final byte[] aRow = aa[i];
                        final byte[] bRow = ba[i];
                        final byte[] cRow = ca[i];
                        final int[] resultRow = result[i];

                        for (int j = fromCol; j < toCol; j++) {
                            resultRow[j] = zipFunction.apply(aRow[j], bRow[j], cRow[j]);
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final byte[] aRow = aa[i];
                    final byte[] bRow = ba[i];
                    final byte[] cRow = ca[i];
                    final int[] resultRow = result[i];

                    for (int j = 0; j < columnCount; j++) {
                        resultRow[j] = zipFunction.apply(aRow[j], bRow[j], cRow[j]);
                    }
                }
            }
        }

        return IntMatrix.wrapResult(result, columnCount);
    }

    /**
     * Combines multiple {@link ByteMatrix} objects element-wise using a function that returns {@code Integer} values,
     * producing an {@link IntMatrix}.
     *
     * <p>This method combines an arbitrary number of byte matrices by applying a function that takes
     * an array of bytes (one from each matrix at each position) and returns an {@code Integer}.
     * At each position (i, j), an array containing [m1[i][j], m2[i][j], m3[i][j], ...] is passed
     * to the zip function.</p>
     *
     * <p>This is a convenience method that calls
     * {@link #zipToInt(Collection, Throwables.ByteNFunction, boolean)} with
     * {@code shareIntermediateArray = false}.</p>
     *
     * <p>All matrices in the collection must have identical dimensions. Execution is automatically
     * parallelized according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}).
     * For empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * never invoked; for a single non-empty matrix, {@code zipFunction} is invoked at each cell with
     * a one-element array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix m1 = ByteMatrix.wrap(new byte[][] {{100, 100}, {100, 100}});
     * ByteMatrix m2 = ByteMatrix.wrap(new byte[][] {{100, 100}, {100, 100}});
     * ByteMatrix m3 = ByteMatrix.wrap(new byte[][] {{100, 100}, {100, 100}});
     *
     * IntMatrix sum = Matrices.zipToInt(Arrays.asList(m1, m2, m3), arr -> {
     *     int total = 0;
     *     for (byte b : arr) total += b;
     *     return total;
     * });
     * // sum.get(0, 0) == 300  (300 would overflow a byte, but fits in int)
     *
     * IntMatrix count = Matrices.zipToInt(Arrays.asList(m1, m2, m3), arr -> arr.length);
     * // count.get(0, 0) == 3
     *
     * ByteMatrix wrong = ByteMatrix.wrap(new byte[][] {{1, 2, 3}});        // different shape
     * Matrices.zipToInt(Arrays.asList(m1, wrong), arr -> 0);             // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToInt(Collections.<ByteMatrix> emptyList(), arr -> 0); // throws IllegalArgumentException (empty)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the function that takes an array of bytes and returns a non-{@code null} {@code Integer}; must not be {@code null} and must be thread-safe if execution is parallelized
     * @return an {@link IntMatrix} with the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws NullPointerException if {@code zipFunction} returns {@code null} for any position
     * @see #zipToInt(Collection, Throwables.ByteNFunction, boolean)
     * @see #zipToInt(ByteMatrix, ByteMatrix, Throwables.ByteBiFunction)
     */
    public static <E extends Exception> IntMatrix zipToInt(final Collection<ByteMatrix> coll, final Throwables.ByteNFunction<Integer, E> zipFunction)
            throws IllegalArgumentException, E, NullPointerException {
        return zipToInt(coll, zipFunction, false);
    }

    /**
     * Combines multiple {@link ByteMatrix} objects element-wise using a function that returns {@code Integer} values,
     * with control over intermediate array sharing.
     *
     * <p>This method combines byte matrices by applying a function that takes an array of bytes
     * (one from each matrix at each position) and returns an {@code Integer}. The {@code shareIntermediateArray}
     * parameter controls memory optimization:</p>
     * <ul>
     * <li>{@code true} and sequential execution: Reuses the same intermediate array for all positions,
     *     reducing memory allocations but requiring the zip function to not retain references to the array</li>
     * <li>{@code false} or parallel execution: Creates a new array for each position, safer but uses more memory</li>
     * </ul>
     *
     * <p><b>&#9888;&#65039; Warning:</b> When {@code shareIntermediateArray} is {@code true}, the zip function must NOT
     * store references to the array, as it will be mutated for subsequent positions. Only use this
     * optimization if the function immediately processes and discards the array.</p>
     *
     * <p>All matrices in the collection must have identical dimensions. Execution is automatically
     * parallelized according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}).
     * For empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * never invoked; for a single non-empty matrix, {@code zipFunction} is invoked at each cell with
     * a one-element array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix m1 = ByteMatrix.wrap(new byte[][] {{10, 20}, {30, 40}});
     * ByteMatrix m2 = ByteMatrix.wrap(new byte[][] {{20, 40}, {60, 80}});
     * ByteMatrix m3 = ByteMatrix.wrap(new byte[][] {{30, 60}, {90, 120}});
     *
     * IntMatrix avg = Matrices.zipToInt(Arrays.asList(m1, m2, m3), arr -> {
     *     int sum = 0;
     *     for (byte b : arr) sum += b;
     *     return sum / arr.length;
     * }, true);
     * // avg.get(0, 0) == (10 + 20 + 30) / 3 == 20
     *
     * IntMatrix maxVal = Matrices.zipToInt(Arrays.asList(m1, m2, m3), arr -> {
     *     int m = arr[0];
     *     for (byte b : arr) m = Math.max(m, b);
     *     return m;
     * }, false);
     * // maxVal.get(1, 1) == 120
     *
     * ByteMatrix wrong = ByteMatrix.wrap(new byte[][] {{1, 2, 3}});               // different shape
     * Matrices.zipToInt(Arrays.asList(m1, wrong), arr -> 0, false);             // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToInt(Collections.<ByteMatrix> emptyList(), arr -> 0, false); // throws IllegalArgumentException (empty)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the function that takes an array of bytes and returns a non-{@code null} {@code Integer}; must not be {@code null} and must be thread-safe if execution is parallelized
     * @param shareIntermediateArray {@code true} to reuse the intermediate array (sequential execution only);
     *                               {@code false} to create new arrays for each position
     * @return an {@link IntMatrix} with the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws NullPointerException if {@code zipFunction} returns {@code null} for any position
     * @see #zipToInt(Collection, Throwables.ByteNFunction)
     * @see #zipToInt(ByteMatrix, ByteMatrix, Throwables.ByteBiFunction)
     */
    public static <E extends Exception> IntMatrix zipToInt(final Collection<ByteMatrix> coll, final Throwables.ByteNFunction<Integer, E> zipFunction,
            final boolean shareIntermediateArray) throws IllegalArgumentException, E, NullPointerException {
        checkShapeForZip(coll);
        N.checkArgNotNull(zipFunction, cs.zipFunction);
        final ByteMatrix[] matrices = snapshotSameShapeForZip(coll, EMPTY_BYTE_MATRICES);

        final int size = matrices.length;
        final int rowCount = matrices[0].rowCount;
        final int columnCount = matrices[0].columnCount;

        if (rowCount == 0 && columnCount == 0) {
            return IntMatrix.empty();
        }

        final int[][] result = new int[rowCount][columnCount];

        if (rowCount > 0 && columnCount > 0) {
            if (Matrices.shouldRunInParallel(matrices[0], saturatedMultiply(matrices[0].elementCount, size))) {
                forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, size, (fromRow, toRow, fromCol, toCol) -> {
                    // Hoisting one row reference per input saves 1.5-3.5x on the per-cell gather, but only pays off when
                    // the band is wider than 1 column and stays bounded to MAX_HOISTED_FOLD_INPUTS per task.
                    if (toCol - fromCol > 1 && size <= MAX_HOISTED_FOLD_INPUTS) {
                        final byte[][] rows = new byte[size][];

                        for (int i = fromRow; i < toRow; i++) {
                            for (int k = 0; k < size; k++) {
                                rows[k] = matrices[k].a[i];
                            }

                            final int[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                final byte[] tmp = new byte[size]; // concurrent calls never share a callback array

                                for (int k = 0; k < size; k++) {
                                    tmp[k] = rows[k][j];
                                }

                                resultRow[j] = zipFunction.apply(tmp);
                            }
                        }
                    } else {
                        for (int i = fromRow; i < toRow; i++) {
                            final int[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                final byte[] tmp = new byte[size]; // concurrent calls never share a callback array

                                for (int k = 0; k < size; k++) {
                                    tmp[k] = matrices[k].a[i][j];
                                }

                                resultRow[j] = zipFunction.apply(tmp);
                            }
                        }
                    }
                });
            } else {
                // An unshared callback array is allocated fresh, about 2x cheaper than cloning a zeroed template.
                final byte[] sharedArray = shareIntermediateArray ? new byte[size] : null;

                if (columnCount > 1) {
                    // One reused buffer holds the current row of every input, so the inner loops index plain arrays. It needs no
                    // MAX_HOISTED_FOLD_INPUTS cap: a single buffer per call is no larger than the input snapshot, while reading
                    // matrices[k].a[i][j] per cell made sequential folds of more than 1024 inputs 2-3x slower.
                    final byte[][] rows = new byte[size][];

                    for (int i = 0; i < rowCount; i++) {
                        for (int k = 0; k < size; k++) {
                            rows[k] = matrices[k].a[i];
                        }

                        final int[] resultRow = result[i];

                        for (int j = 0; j < columnCount; j++) {
                            final byte[] tmp = sharedArray == null ? new byte[size] : sharedArray;

                            for (int k = 0; k < size; k++) {
                                tmp[k] = rows[k][j];
                            }

                            resultRow[j] = zipFunction.apply(tmp);
                        }
                    }
                } else {
                    for (int i = 0; i < rowCount; i++) {
                        final int[] resultRow = result[i];

                        for (int j = 0; j < columnCount; j++) {
                            final byte[] tmp = sharedArray == null ? new byte[size] : sharedArray;

                            for (int k = 0; k < size; k++) {
                                tmp[k] = matrices[k].a[i][j];
                            }

                            resultRow[j] = zipFunction.apply(tmp);
                        }
                    }
                }
            }
        }

        return IntMatrix.wrapResult(result, columnCount);
    }

    /**
     * Combines multiple {@link ByteMatrix} objects element-wise using a function that operates on byte arrays.
     *
     * <p>This method combines an arbitrary number of byte matrices by applying a function that takes
     * an array of bytes (one from each matrix at each position) and produces a result of any type.
     * At each position (i, j), an array containing [m1[i][j], m2[i][j], m3[i][j], ...] is passed
     * to the zip function.</p>
     *
     * <p>This is a convenience method that calls
     * {@link #zipToObj(Collection, Throwables.ByteNFunction, boolean, Class)} with
     * {@code shareIntermediateArray = false}.</p>
     *
     * <p>All matrices in the collection must have identical dimensions. Execution is automatically
     * parallelized according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}).
     * For empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * never invoked; for a single non-empty matrix, {@code zipFunction} is invoked at each cell with
     * a one-element array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix m1 = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * ByteMatrix m2 = ByteMatrix.wrap(new byte[][] {{5, 6}, {7, 8}});
     * ByteMatrix m3 = ByteMatrix.wrap(new byte[][] {{9, 10}, {11, 12}});
     *
     * Matrix<Integer> sum = Matrices.zipToObj(Arrays.asList(m1, m2, m3), arr -> {
     *     int s = 0;
     *     for (byte b : arr) s += b;
     *     return s;
     * }, Integer.class);
     * // sum is [[15, 18], [21, 24]]  (sum.get(0, 0) == 15)
     *
     * Matrix<Integer> count = Matrices.zipToObj(Arrays.asList(m1, m2, m3), arr -> arr.length, Integer.class);
     * // count is filled with 3 at every position (count.get(0, 0) == 3)
     *
     * ByteMatrix wrong = ByteMatrix.wrap(new byte[][] {{1, 2, 3}});                       // different shape
     * Matrices.zipToObj(Arrays.asList(m1, wrong), arr -> 0, Integer.class);             // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToObj(Collections.<ByteMatrix> emptyList(), arr -> 0, Integer.class); // throws IllegalArgumentException (empty)
     * }</pre>
     *
     * @param <R> the type of elements in the result matrix
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the function that takes an array of bytes (one from each matrix) and returns a result of type R, must not be {@code null} and must be thread-safe if execution is parallelized
     * @param targetElementType the class of the result element type; primitive scalar types will be auto-wrapped, must not be {@code null}
     *        or {@code void.class}
     * @return a new {@link Matrix} of type R containing the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} or {@code targetElementType} is {@code null}; if {@code targetElementType} is {@code void.class},
     *         or if adding two array dimensions to {@code targetElementType} would exceed the JVM limit of 255.
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if the {@code zipFunction} result for a visited cell is not assignable to {@code targetElementType} after
     *         primitive scalar normalization
     * @see #zipToObj(Collection, Throwables.ByteNFunction, boolean, Class)
     * @see #zip(Collection, Throwables.ByteBinaryOperator)
     */
    public static <R, E extends Exception> Matrix<R> zipToObj(final Collection<ByteMatrix> coll, final Throwables.ByteNFunction<? extends R, E> zipFunction,
            final Class<R> targetElementType) throws IllegalArgumentException, E, ArrayStoreException {
        return zipToObj(coll, zipFunction, false, targetElementType);
    }

    /**
     * Combines multiple {@link ByteMatrix} objects element-wise using a function that operates on byte arrays,
     * with control over intermediate array sharing.
     *
     * <p>This method combines byte matrices by applying a function that takes an array of bytes
     * (one from each matrix at each position). The {@code shareIntermediateArray} parameter controls
     * memory optimization:</p>
     * <ul>
     * <li>{@code true} and sequential execution: Reuses the same intermediate array for all positions,
     *     reducing memory allocations but requiring the zip function to not retain references to the array</li>
     * <li>{@code false} or parallel execution: Creates a new array for each position, safer but uses more memory</li>
     * </ul>
     *
     * <p><b>&#9888;&#65039; Warning:</b> When {@code shareIntermediateArray} is {@code true}, the zip function must NOT
     * store references to the array, as it will be mutated for subsequent positions. Only use this
     * optimization if the function immediately processes and discards the array.</p>
     *
     * <p>All matrices in the collection must have identical dimensions. Execution is automatically
     * parallelized according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}).
     * For empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * never invoked; for a single non-empty matrix, {@code zipFunction} is invoked at each cell with
     * a one-element array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * ByteMatrix m1 = ByteMatrix.wrap(new byte[][] {{1, 2}, {3, 4}});
     * ByteMatrix m2 = ByteMatrix.wrap(new byte[][] {{5, 6}, {7, 8}});
     * ByteMatrix m3 = ByteMatrix.wrap(new byte[][] {{8, 8}, {8, 8}});
     *
     * Matrix<Integer> xor = Matrices.zipToObj(Arrays.asList(m1, m2, m3),
     *     arr -> arr[0] ^ arr[1] ^ arr[2], true, Integer.class);
     * // xor.get(0, 0) == (1 ^ 5 ^ 8) == 12
     *
     * Matrix<Integer> sum = Matrices.zipToObj(Arrays.asList(m1, m2, m3), arr -> {
     *     int s = 0;
     *     for (byte b : arr) s += b;
     *     return s;
     * }, false, Integer.class);
     * // sum.get(0, 0) == 1 + 5 + 8 == 14
     *
     * ByteMatrix wrong = ByteMatrix.wrap(new byte[][] {{1, 2, 3}});                    // different shape
     * Matrices.zipToObj(Arrays.asList(m1, wrong), arr -> 0, false, Integer.class);   // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToObj(Arrays.asList(m1, m2), arr -> 0, false, null);               // throws IllegalArgumentException (null type)
     * }</pre>
     *
     * @param <R> the type of elements in the result matrix
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the function that takes an array of bytes (one from each matrix) and returns a result of type R, must not be {@code null} and must be thread-safe if execution is parallelized
     * @param shareIntermediateArray {@code true} to reuse the intermediate array (sequential execution only);
     *                               {@code false} to create new arrays for each position
     * @param targetElementType the class of the result element type; primitive scalar types will be auto-wrapped, must not be {@code null}
     *        or {@code void.class}
     * @return a new {@link Matrix} of type R containing the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} or {@code targetElementType} is {@code null}; if {@code targetElementType} is {@code void.class},
     *         or if adding two array dimensions to {@code targetElementType} would exceed the JVM limit of 255.
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if the {@code zipFunction} result for a visited cell is not assignable to {@code targetElementType} after
     *         primitive scalar normalization
     * @see #zipToObj(Collection, Throwables.ByteNFunction, Class)
     * @see #zip(Collection, Throwables.ByteBinaryOperator)
     */
    public static <R, E extends Exception> Matrix<R> zipToObj(final Collection<ByteMatrix> coll, final Throwables.ByteNFunction<? extends R, E> zipFunction,
            final boolean shareIntermediateArray, final Class<R> targetElementType) throws IllegalArgumentException, E, ArrayStoreException {
        checkShapeForZip(coll);
        N.checkArgNotNull(zipFunction, cs.zipFunction);
        N.checkArgNotNull(targetElementType, cs.targetElementType);
        final Class<R> normalizedTargetType = normalizeElementType(targetElementType);
        final ByteMatrix[] matrices = snapshotSameShapeForZip(coll, EMPTY_BYTE_MATRICES);

        final int size = matrices.length;
        final int rowCount = matrices[0].rowCount;
        final int columnCount = matrices[0].columnCount;
        final R[][] result = newMatrixArray(rowCount, columnCount, normalizedTargetType);

        if (rowCount > 0 && columnCount > 0) {
            if (Matrices.shouldRunInParallel(matrices[0], saturatedMultiply(matrices[0].elementCount, size))) {
                forEachBlockInParallel(rowCount, columnCount, Long.BYTES, size, (fromRow, toRow, fromCol, toCol) -> {
                    // Hoisting one row reference per input saves 1.5-3.5x on the per-cell gather, but only pays off when
                    // the band is wider than 1 column and stays bounded to MAX_HOISTED_FOLD_INPUTS per task.
                    if (toCol - fromCol > 1 && size <= MAX_HOISTED_FOLD_INPUTS) {
                        final byte[][] rows = new byte[size][];

                        for (int i = fromRow; i < toRow; i++) {
                            for (int k = 0; k < size; k++) {
                                rows[k] = matrices[k].a[i];
                            }

                            final R[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                final byte[] tmp = new byte[size]; // concurrent calls never share a callback array

                                for (int k = 0; k < size; k++) {
                                    tmp[k] = rows[k][j];
                                }

                                resultRow[j] = zipFunction.apply(tmp);
                            }
                        }
                    } else {
                        for (int i = fromRow; i < toRow; i++) {
                            final R[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                final byte[] tmp = new byte[size]; // concurrent calls never share a callback array

                                for (int k = 0; k < size; k++) {
                                    tmp[k] = matrices[k].a[i][j];
                                }

                                resultRow[j] = zipFunction.apply(tmp);
                            }
                        }
                    }
                });
            } else {
                // An unshared callback array is allocated fresh, about 2x cheaper than cloning a zeroed template.
                final byte[] sharedArray = shareIntermediateArray ? new byte[size] : null;

                if (columnCount > 1) {
                    // One reused buffer holds the current row of every input, so the inner loops index plain arrays. It needs no
                    // MAX_HOISTED_FOLD_INPUTS cap: a single buffer per call is no larger than the input snapshot, while reading
                    // matrices[k].a[i][j] per cell made sequential folds of more than 1024 inputs 2-3x slower.
                    final byte[][] rows = new byte[size][];

                    for (int i = 0; i < rowCount; i++) {
                        for (int k = 0; k < size; k++) {
                            rows[k] = matrices[k].a[i];
                        }

                        final R[] resultRow = result[i];

                        for (int j = 0; j < columnCount; j++) {
                            final byte[] tmp = sharedArray == null ? new byte[size] : sharedArray;

                            for (int k = 0; k < size; k++) {
                                tmp[k] = rows[k][j];
                            }

                            resultRow[j] = zipFunction.apply(tmp);
                        }
                    }
                } else {
                    for (int i = 0; i < rowCount; i++) {
                        final R[] resultRow = result[i];

                        for (int j = 0; j < columnCount; j++) {
                            final byte[] tmp = sharedArray == null ? new byte[size] : sharedArray;

                            for (int k = 0; k < size; k++) {
                                tmp[k] = matrices[k].a[i][j];
                            }

                            resultRow[j] = zipFunction.apply(tmp);
                        }
                    }
                }
            }
        }

        return Matrix.newResult(result, normalizedTargetType, columnCount);
    }

    /**
     * Combines two {@link IntMatrix} objects element-wise using a binary operator.
     *
     * <p>This method performs element-wise combination of two integer matrices using the provided
     * binary operator. For each position (i, j), the function is called with the corresponding
     * elements from both matrices: {@code zipFunction.applyAsInt(a[i][j], b[i][j])}.</p>
     *
     * <p>Both matrices must have identical dimensions (same number of rows and columns).
     * The operation delegates to the {@link IntMatrix#zipWith(IntMatrix, Throwables.IntBinaryOperator)} method.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix m1 = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix m2 = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});
     *
     * IntMatrix sum = Matrices.zip(m1, m2, (a, b) -> a + b);
     * // sum is [[6, 8], [10, 12]]  (sum.get(1, 1) == 12)
     *
     * IntMatrix max = Matrices.zip(m1, m2, Integer::max);
     * // max is [[5, 6], [7, 8]]  (max.get(0, 0) == 5)
     *
     * IntMatrix wrong = IntMatrix.wrap(new int[][] {{1, 2, 3}}); // different shape
     * Matrices.zip(m1, wrong, (a, b) -> a + b);                // throws IllegalArgumentException (shape mismatch)
     * Matrices.zip(m1, (IntMatrix) null, (a, b) -> a + b);     // throws IllegalArgumentException (null b)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param a the first matrix, must not be {@code null}
     * @param b the second matrix, must not be {@code null} and must have the same shape as {@code a}
     * @param zipFunction the binary operator to combine corresponding elements from both matrices, must not be {@code null} and must be thread-safe if execution is parallelized
     * @return an {@link IntMatrix} containing the results of applying the function to each pair of elements, never {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code b} is {@code null} or its shape differs from {@code a}'s shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @see #zip(IntMatrix, IntMatrix, IntMatrix, Throwables.IntTernaryOperator)
     * @see #zip(Collection, Throwables.IntBinaryOperator)
     * @see IntMatrix#zipWith(IntMatrix, Throwables.IntBinaryOperator)
     */
    public static <E extends Exception> IntMatrix zip(final IntMatrix a, final IntMatrix b, final Throwables.IntBinaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        checkShapeForZip(a, b);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        return a.zipWith(b, zipFunction);
    }

    /**
     * Combines three {@link IntMatrix} objects element-wise using a ternary operator.
     *
     * <p>This method performs element-wise combination of three integer matrices using the provided
     * ternary operator. For each position (i, j), the function is called with the corresponding
     * elements from all three matrices: {@code zipFunction.applyAsInt(a[i][j], b[i][j], c[i][j])}.</p>
     *
     * <p>All three matrices must have identical dimensions (same number of rows and columns).
     * The operation delegates to the {@link IntMatrix#zipWith(IntMatrix, IntMatrix, Throwables.IntTernaryOperator)} method.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix m1 = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix m2 = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});
     * IntMatrix m3 = IntMatrix.wrap(new int[][] {{10, 20}, {30, 40}});
     *
     * IntMatrix weighted = Matrices.zip(m1, m2, m3, (a, b, c) -> a * 2 + b * 3 + c);
     * // weighted.get(0, 0) == 1*2 + 5*3 + 10 == 27
     *
     * IntMatrix total = Matrices.zip(m1, m2, m3, (a, b, c) -> a + b + c);
     * // total is [[16, 28], [40, 52]]  (total.get(1, 1) == 52)
     *
     * IntMatrix wrong = IntMatrix.wrap(new int[][] {{1, 2, 3}}); // different shape
     * Matrices.zip(m1, m2, wrong, (a, b, c) -> a + b + c);     // throws IllegalArgumentException (shape mismatch)
     * Matrices.zip(m1, m2, (IntMatrix) null, (a, b, c) -> 0);  // throws IllegalArgumentException (null c)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param a the first matrix, must not be {@code null}
     * @param b the second matrix, must not be {@code null} and must have the same shape as {@code a}
     * @param c the third matrix, must not be {@code null} and must have the same shape as {@code a} and {@code b}
     * @param zipFunction the ternary operator to combine corresponding elements from all three matrices, must not be {@code null} and must be thread-safe if execution is parallelized
     * @return an {@link IntMatrix} containing the results of applying the function to each triple of elements, never {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code b} is {@code null} or its shape differs from {@code a}'s shape,
     *         if {@code c} is {@code null} or its shape differs from {@code a}'s shape, or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @see #zip(IntMatrix, IntMatrix, Throwables.IntBinaryOperator)
     * @see #zip(Collection, Throwables.IntBinaryOperator)
     * @see IntMatrix#zipWith(IntMatrix, IntMatrix, Throwables.IntTernaryOperator)
     */
    public static <E extends Exception> IntMatrix zip(final IntMatrix a, final IntMatrix b, final IntMatrix c,
            final Throwables.IntTernaryOperator<E> zipFunction) throws IllegalArgumentException, E {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        checkShapeForZip(a, b);
        N.checkArgNotNull(c, cs.c);
        checkThirdShapeForZip(a, c);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        return a.zipWith(b, c, zipFunction);
    }

    /**
     * Combines multiple {@link IntMatrix} objects element-wise using a binary operator applied as a left fold.
     *
     * <p>This method combines an arbitrary number of integer matrices by folding the binary operator
     * left-to-right across all matrices at each cell position. For a collection of matrices [m1, m2, m3, ...],
     * the result at position (i, j) is computed as:</p>
     * <pre>{@code
     * // result[i][j] = zipFunction(zipFunction(m1[i][j], m2[i][j]), m3[i][j])...
     * }</pre>
     *
     * <p>Within any single cell, matrices are folded sequentially in collection iteration order; distinct
     * cells may be processed in parallel according to the current thread's {@link ParallelMode} setting
     * ({@link #getParallelMode()}).</p>
     *
     * <p>All matrices in the collection must have identical dimensions. The operation is optimized
     * for single and two-element collections:</p>
     * <ul>
     * <li>One matrix: Returns a copy of that matrix without invoking {@code zipFunction}</li>
     * <li>Two matrices: Directly applies the binary operator</li>
     * <li>Three or more: Folds the operator left-to-right across the matrices at each cell</li>
     * </ul>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix m1 = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix m2 = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});
     * IntMatrix m3 = IntMatrix.wrap(new int[][] {{9, 10}, {11, 12}});
     *
     * IntMatrix sum = Matrices.zip(Arrays.asList(m1, m2, m3), (a, b) -> a + b);
     * // sum is [[15, 18], [21, 24]]  (sum.get(0, 0) == 15)
     *
     * IntMatrix max = Matrices.zip(Arrays.asList(m1, m2, m3), Integer::max);
     * // max is [[9, 10], [11, 12]]  (max.get(1, 1) == 12)
     *
     * IntMatrix copy = Matrices.zip(Arrays.asList(m1), (a, b) -> a + b);
     * // copy is a copy of m1: [[1, 2], [3, 4]]  (binary op never invoked for a single matrix)
     *
     * IntMatrix wrong = IntMatrix.wrap(new int[][] {{1, 2, 3}});            // different shape
     * Matrices.zip(Arrays.asList(m1, wrong), (a, b) -> a + b);            // throws IllegalArgumentException (shape mismatch)
     * Matrices.zip(Collections.<IntMatrix> emptyList(), (a, b) -> a + b); // throws IllegalArgumentException (empty)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the binary operator to fold elements left-to-right at each cell, must not be {@code null} and must be thread-safe if execution is parallelized
     * @return an {@link IntMatrix} containing the combined results, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while combining values from two or more matrices at a visited cell
     * @see #zip(IntMatrix, IntMatrix, Throwables.IntBinaryOperator)
     * @see #zip(IntMatrix, IntMatrix, IntMatrix, Throwables.IntTernaryOperator)
     * @see #zipToObj(Collection, Throwables.IntNFunction, Class)
     */
    public static <E extends Exception> IntMatrix zip(final Collection<IntMatrix> coll, final Throwables.IntBinaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        checkShapeForZip(coll);
        N.checkArgNotNull(zipFunction, cs.zipFunction);
        final IntMatrix[] matrices = snapshotSameShapeForZip(coll, EMPTY_INT_MATRICES);

        final int size = matrices.length;

        if (size == 1) {
            return matrices[0].copy();
        } else if (size == 2) {
            return matrices[0].zipWith(matrices[1], zipFunction);
        }

        final int rowCount = matrices[0].rowCount;
        final int columnCount = matrices[0].columnCount;

        if (rowCount == 0 && columnCount == 0) {
            return IntMatrix.empty();
        }

        final int[][] result = new int[rowCount][columnCount];

        if (rowCount > 0 && columnCount > 0) {
            if (Matrices.shouldRunInParallel(matrices[0], saturatedMultiply(matrices[0].elementCount, size))) {
                forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, size, (fromRow, toRow, fromCol, toCol) -> {
                    // Hoisting one row reference per input keeps the inner loop on plain arrays, but only pays off when
                    // the band is wider than 1 column and stays bounded to MAX_HOISTED_FOLD_INPUTS per task.
                    if (toCol - fromCol > 1 && size <= MAX_HOISTED_FOLD_INPUTS) {
                        final int[][] rows = new int[size][];

                        for (int i = fromRow; i < toRow; i++) {
                            for (int k = 0; k < size; k++) {
                                rows[k] = matrices[k].a[i];
                            }

                            final int[] firstRow = rows[0];
                            final int[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                int zipped = firstRow[j];

                                for (int k = 1; k < size; k++) {
                                    zipped = zipFunction.applyAsInt(zipped, rows[k][j]);
                                }

                                resultRow[j] = zipped;
                            }
                        }
                    } else {
                        for (int i = fromRow; i < toRow; i++) {
                            final int[] firstRow = matrices[0].a[i];
                            final int[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                int zipped = firstRow[j];

                                for (int k = 1; k < size; k++) {
                                    zipped = zipFunction.applyAsInt(zipped, matrices[k].a[i][j]);
                                }

                                resultRow[j] = zipped;
                            }
                        }
                    }
                });
            } else if (columnCount > 1) {
                // One reused buffer holds the current row of every input, so the inner loops index plain arrays. It needs no
                // MAX_HOISTED_FOLD_INPUTS cap: a single buffer per call is no larger than the input snapshot, while reading
                // matrices[k].a[i][j] per cell made sequential folds of more than 1024 inputs 2-3x slower.
                final int[][] rows = new int[size][];

                for (int i = 0; i < rowCount; i++) {
                    for (int k = 0; k < size; k++) {
                        rows[k] = matrices[k].a[i];
                    }

                    final int[] firstRow = rows[0];
                    final int[] resultRow = result[i];

                    for (int j = 0; j < columnCount; j++) {
                        int zipped = firstRow[j];

                        for (int k = 1; k < size; k++) {
                            zipped = zipFunction.applyAsInt(zipped, rows[k][j]);
                        }

                        resultRow[j] = zipped;
                    }
                }
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final int[] firstRow = matrices[0].a[i];
                    final int[] resultRow = result[i];

                    for (int j = 0; j < columnCount; j++) {
                        int zipped = firstRow[j];

                        for (int k = 1; k < size; k++) {
                            zipped = zipFunction.applyAsInt(zipped, matrices[k].a[i][j]);
                        }

                        resultRow[j] = zipped;
                    }
                }
            }
        }

        return IntMatrix.wrapResult(result, columnCount);
    }

    /**
     * Combines two {@link IntMatrix} objects element-wise using a function that returns {@code Long} values,
     * producing a {@link LongMatrix}.
     *
     * <p>This method performs element-wise combination of two integer matrices using a function that
     * takes two {@code int} values and returns a {@code Long}. This is useful for operations that may
     * exceed integer range, such as computing products or sums of large integers.</p>
     *
     * <p>Both matrices must have identical dimensions. Execution is automatically parallelized
     * according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}); for
     * empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * not invoked.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix m1 = IntMatrix.wrap(new int[][] {{100000, 200000}});
     * IntMatrix m2 = IntMatrix.wrap(new int[][] {{100000, 200000}});
     *
     * LongMatrix product = Matrices.zipToLong(m1, m2, (a, b) -> (long) a * b);
     * // product.get(0, 0) == 10000000000L  (would overflow an int, fits in long)
     *
     * LongMatrix sum = Matrices.zipToLong(m1, m2, (a, b) -> (long) a + b);
     * // sum.get(0, 1) == 400000L
     *
     * IntMatrix wrong = IntMatrix.wrap(new int[][] {{1}, {2}});           // different shape
     * Matrices.zipToLong(m1, wrong, (a, b) -> (long) a + b);            // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToLong(m1, (IntMatrix) null, (a, b) -> (long) a + b); // throws IllegalArgumentException (null b)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param a the first matrix, must not be {@code null}
     * @param b the second matrix, must not be {@code null} and must have the same shape as {@code a}
     * @param zipFunction the function to combine corresponding elements, takes two ints and returns a non-{@code null} {@code Long}; must not be {@code null} and must be thread-safe if execution is parallelized
     * @return a {@link LongMatrix} with the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code b} is {@code null} or its shape differs from {@code a}'s shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws NullPointerException if {@code zipFunction} returns {@code null} for any position
     * @see #zipToLong(IntMatrix, IntMatrix, IntMatrix, Throwables.IntTriFunction)
     * @see #zipToLong(Collection, Throwables.IntNFunction)
     */
    public static <E extends Exception> LongMatrix zipToLong(final IntMatrix a, final IntMatrix b, final Throwables.IntBiFunction<Long, E> zipFunction)
            throws IllegalArgumentException, E, NullPointerException {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        checkShapeForZip(a, b);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        final int rowCount = a.rowCount;
        final int columnCount = a.columnCount;

        if (rowCount == 0 && columnCount == 0) {
            return LongMatrix.empty();
        }

        final int[][] aa = a.a;
        final int[][] ba = b.a;
        final long[][] result = new long[rowCount][columnCount];

        if (rowCount > 0 && columnCount > 0) {
            if (Matrices.shouldRunInParallel(a)) {
                forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int i = fromRow; i < toRow; i++) {
                        final int[] aRow = aa[i];
                        final int[] bRow = ba[i];
                        final long[] resultRow = result[i];

                        for (int j = fromCol; j < toCol; j++) {
                            resultRow[j] = zipFunction.apply(aRow[j], bRow[j]);
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final int[] aRow = aa[i];
                    final int[] bRow = ba[i];
                    final long[] resultRow = result[i];

                    for (int j = 0; j < columnCount; j++) {
                        resultRow[j] = zipFunction.apply(aRow[j], bRow[j]);
                    }
                }
            }
        }

        return LongMatrix.wrapResult(result, columnCount);
    }

    /**
     * Combines three {@link IntMatrix} objects element-wise using a function that returns {@code Long} values,
     * producing a {@link LongMatrix}.
     *
     * <p>This method performs element-wise combination of three integer matrices using a function that
     * takes three {@code int} values and returns a {@code Long}. For each position (i, j), the function
     * is called with elements from all three matrices: {@code zipFunction.apply(a[i][j], b[i][j], c[i][j])}.
     * This is useful for ternary operations that may exceed integer range.</p>
     *
     * <p>All three matrices must have identical dimensions. Execution is automatically parallelized
     * according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}); for
     * empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * not invoked.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix m1 = IntMatrix.wrap(new int[][] {{100000, 200000}});
     * IntMatrix m2 = IntMatrix.wrap(new int[][] {{300000, 400000}});
     * IntMatrix m3 = IntMatrix.wrap(new int[][] {{500000, 600000}});
     *
     * LongMatrix result = Matrices.zipToLong(m1, m2, m3, (a, b, c) -> (long) a * b + c);
     * // result.get(0, 0) == 100000L * 300000L + 500000L == 30000500000L  (overflows int, fits in long)
     *
     * LongMatrix sum = Matrices.zipToLong(m1, m2, m3, (a, b, c) -> (long) a + b + c);
     * // sum.get(0, 1) == 1200000L
     *
     * IntMatrix wrong = IntMatrix.wrap(new int[][] {{1}, {2}});           // different shape
     * Matrices.zipToLong(m1, m2, wrong, (a, b, c) -> (long) a + b + c); // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToLong(m1, m2, (IntMatrix) null, (a, b, c) -> 0L);    // throws IllegalArgumentException (null c)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param a the first matrix, must not be {@code null}
     * @param b the second matrix, must not be {@code null} and must have the same shape as {@code a}
     * @param c the third matrix, must not be {@code null} and must have the same shape as {@code a} and {@code b}
     * @param zipFunction the function to combine corresponding elements, takes three ints and returns a non-{@code null} {@code Long}; must not be {@code null} and must be thread-safe if execution is parallelized
     * @return a {@link LongMatrix} with the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code b} is {@code null} or its shape differs from {@code a}'s shape,
     *         if {@code c} is {@code null} or its shape differs from {@code a}'s shape, or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws NullPointerException if {@code zipFunction} returns {@code null} for any position
     * @see #zipToLong(IntMatrix, IntMatrix, Throwables.IntBiFunction)
     * @see #zipToLong(Collection, Throwables.IntNFunction)
     */
    public static <E extends Exception> LongMatrix zipToLong(final IntMatrix a, final IntMatrix b, final IntMatrix c,
            final Throwables.IntTriFunction<Long, E> zipFunction) throws IllegalArgumentException, E, NullPointerException {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        checkShapeForZip(a, b);
        N.checkArgNotNull(c, cs.c);
        checkThirdShapeForZip(a, c);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        final int rowCount = a.rowCount;
        final int columnCount = a.columnCount;

        if (rowCount == 0 && columnCount == 0) {
            return LongMatrix.empty();
        }

        final int[][] aa = a.a;
        final int[][] ba = b.a;
        final int[][] ca = c.a;
        final long[][] result = new long[rowCount][columnCount];

        if (rowCount > 0 && columnCount > 0) {
            if (Matrices.shouldRunInParallel(a)) {
                forEachBlockInParallel(rowCount, columnCount, Long.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int i = fromRow; i < toRow; i++) {
                        final int[] aRow = aa[i];
                        final int[] bRow = ba[i];
                        final int[] cRow = ca[i];
                        final long[] resultRow = result[i];

                        for (int j = fromCol; j < toCol; j++) {
                            resultRow[j] = zipFunction.apply(aRow[j], bRow[j], cRow[j]);
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final int[] aRow = aa[i];
                    final int[] bRow = ba[i];
                    final int[] cRow = ca[i];
                    final long[] resultRow = result[i];

                    for (int j = 0; j < columnCount; j++) {
                        resultRow[j] = zipFunction.apply(aRow[j], bRow[j], cRow[j]);
                    }
                }
            }
        }

        return LongMatrix.wrapResult(result, columnCount);
    }

    /**
     * Combines multiple {@link IntMatrix} objects element-wise using a function that returns {@code Long} values.
     *
     * <p>This method combines an arbitrary number of integer matrices by applying a function that takes
     * an array of integers (one from each matrix at each position) and returns a {@code Long}.
     * This is useful for aggregation operations that may exceed integer range.</p>
     *
     * <p>This is a convenience method that calls
     * {@link #zipToLong(Collection, Throwables.IntNFunction, boolean)} with
     * {@code shareIntermediateArray = false}.</p>
     *
     * <p>All matrices in the collection must have identical dimensions. Execution is automatically
     * parallelized according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}).
     * For empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * never invoked; for a single non-empty matrix, {@code zipFunction} is invoked at each cell with
     * a one-element array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix m1 = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix m2 = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});
     * IntMatrix m3 = IntMatrix.wrap(new int[][] {{9, 10}, {11, 12}});
     *
     * LongMatrix sum = Matrices.zipToLong(Arrays.asList(m1, m2, m3), arr -> {
     *     long total = 0;
     *     for (int i : arr) total += i;
     *     return total;
     * });
     * // sum is [[15, 18], [21, 24]]  (sum.get(0, 0) == 15L)
     *
     * LongMatrix count = Matrices.zipToLong(Arrays.asList(m1, m2, m3), arr -> (long) arr.length);
     * // count.get(0, 0) == 3L
     *
     * IntMatrix wrong = IntMatrix.wrap(new int[][] {{1, 2, 3}});            // different shape
     * Matrices.zipToLong(Arrays.asList(m1, wrong), arr -> 0L);            // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToLong(Collections.<IntMatrix> emptyList(), arr -> 0L); // throws IllegalArgumentException (empty)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the function that takes an array of integers and returns a non-{@code null} {@code Long}; must not be {@code null} and must be thread-safe if execution is parallelized
     * @return a {@link LongMatrix} with the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws NullPointerException if {@code zipFunction} returns {@code null} for any position
     * @see #zipToLong(Collection, Throwables.IntNFunction, boolean)
     * @see #zipToLong(IntMatrix, IntMatrix, Throwables.IntBiFunction)
     */
    public static <E extends Exception> LongMatrix zipToLong(final Collection<IntMatrix> coll, final Throwables.IntNFunction<Long, E> zipFunction)
            throws IllegalArgumentException, E, NullPointerException {
        return zipToLong(coll, zipFunction, false);
    }

    /**
     * Combines multiple {@link IntMatrix} objects element-wise using a function that returns {@code Long} values,
     * with control over intermediate array sharing.
     *
     * <p>This method combines integer matrices by applying a function that takes an array of integers
     * (one from each matrix at each position) and returns a {@code Long}. The {@code shareIntermediateArray}
     * parameter controls memory optimization:</p>
     * <ul>
     * <li>{@code true} and sequential execution: Reuses the same intermediate array for all positions,
     *     reducing memory allocations but requiring the zip function to not retain references to the array</li>
     * <li>{@code false} or parallel execution: Creates a new array for each position, safer but uses more memory</li>
     * </ul>
     *
     * <p><b>&#9888;&#65039; Warning:</b> When {@code shareIntermediateArray} is {@code true}, the zip function must NOT
     * store references to the array, as it will be mutated for subsequent positions. Only use this
     * optimization if the function immediately processes and discards the array.</p>
     *
     * <p>All matrices in the collection must have identical dimensions. Execution is automatically
     * parallelized according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}).
     * For empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * never invoked; for a single non-empty matrix, {@code zipFunction} is invoked at each cell with
     * a one-element array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix m1 = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix m2 = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});
     * IntMatrix m3 = IntMatrix.wrap(new int[][] {{9, 10}, {11, 12}});
     *
     * LongMatrix product = Matrices.zipToLong(Arrays.asList(m1, m2, m3), arr -> {
     *     long result = 1L;
     *     for (int i : arr) result *= i;
     *     return result;
     * }, true);
     * // product.get(0, 0) == 1L * 5L * 9L == 45L
     *
     * LongMatrix sum = Matrices.zipToLong(Arrays.asList(m1, m2, m3), arr -> {
     *     long total = 0;
     *     for (int i : arr) total += i;
     *     return total;
     * }, false);
     * // sum.get(1, 1) == 4L + 8L + 12L == 24L
     *
     * IntMatrix wrong = IntMatrix.wrap(new int[][] {{1, 2, 3}});                   // different shape
     * Matrices.zipToLong(Arrays.asList(m1, wrong), arr -> 0L, false);            // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToLong(Collections.<IntMatrix> emptyList(), arr -> 0L, false); // throws IllegalArgumentException (empty)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the function that takes an array of integers and returns a non-{@code null} {@code Long}; must not be {@code null} and must be thread-safe if execution is parallelized
     * @param shareIntermediateArray {@code true} to reuse the intermediate array (sequential execution only);
     *                               {@code false} to create new arrays for each position
     * @return a {@link LongMatrix} with the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws NullPointerException if {@code zipFunction} returns {@code null} for any position
     * @see #zipToLong(Collection, Throwables.IntNFunction)
     * @see #zipToLong(IntMatrix, IntMatrix, Throwables.IntBiFunction)
     */
    public static <E extends Exception> LongMatrix zipToLong(final Collection<IntMatrix> coll, final Throwables.IntNFunction<Long, E> zipFunction,
            final boolean shareIntermediateArray) throws IllegalArgumentException, E, NullPointerException {
        checkShapeForZip(coll);
        N.checkArgNotNull(zipFunction, cs.zipFunction);
        final IntMatrix[] matrices = snapshotSameShapeForZip(coll, EMPTY_INT_MATRICES);

        final int size = matrices.length;
        final int rowCount = matrices[0].rowCount;
        final int columnCount = matrices[0].columnCount;

        if (rowCount == 0 && columnCount == 0) {
            return LongMatrix.empty();
        }

        final long[][] result = new long[rowCount][columnCount];

        if (rowCount > 0 && columnCount > 0) {
            if (Matrices.shouldRunInParallel(matrices[0], saturatedMultiply(matrices[0].elementCount, size))) {
                forEachBlockInParallel(rowCount, columnCount, Long.BYTES, size, (fromRow, toRow, fromCol, toCol) -> {
                    // Hoisting one row reference per input saves 1.5-3.5x on the per-cell gather, but only pays off when
                    // the band is wider than 1 column and stays bounded to MAX_HOISTED_FOLD_INPUTS per task.
                    if (toCol - fromCol > 1 && size <= MAX_HOISTED_FOLD_INPUTS) {
                        final int[][] rows = new int[size][];

                        for (int i = fromRow; i < toRow; i++) {
                            for (int k = 0; k < size; k++) {
                                rows[k] = matrices[k].a[i];
                            }

                            final long[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                final int[] tmp = new int[size]; // concurrent calls never share a callback array

                                for (int k = 0; k < size; k++) {
                                    tmp[k] = rows[k][j];
                                }

                                resultRow[j] = zipFunction.apply(tmp);
                            }
                        }
                    } else {
                        for (int i = fromRow; i < toRow; i++) {
                            final long[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                final int[] tmp = new int[size]; // concurrent calls never share a callback array

                                for (int k = 0; k < size; k++) {
                                    tmp[k] = matrices[k].a[i][j];
                                }

                                resultRow[j] = zipFunction.apply(tmp);
                            }
                        }
                    }
                });
            } else {
                // An unshared callback array is allocated fresh, about 2x cheaper than cloning a zeroed template.
                final int[] sharedArray = shareIntermediateArray ? new int[size] : null;

                if (columnCount > 1) {
                    // One reused buffer holds the current row of every input, so the inner loops index plain arrays. It needs no
                    // MAX_HOISTED_FOLD_INPUTS cap: a single buffer per call is no larger than the input snapshot, while reading
                    // matrices[k].a[i][j] per cell made sequential folds of more than 1024 inputs 2-3x slower.
                    final int[][] rows = new int[size][];

                    for (int i = 0; i < rowCount; i++) {
                        for (int k = 0; k < size; k++) {
                            rows[k] = matrices[k].a[i];
                        }

                        final long[] resultRow = result[i];

                        for (int j = 0; j < columnCount; j++) {
                            final int[] tmp = sharedArray == null ? new int[size] : sharedArray;

                            for (int k = 0; k < size; k++) {
                                tmp[k] = rows[k][j];
                            }

                            resultRow[j] = zipFunction.apply(tmp);
                        }
                    }
                } else {
                    for (int i = 0; i < rowCount; i++) {
                        final long[] resultRow = result[i];

                        for (int j = 0; j < columnCount; j++) {
                            final int[] tmp = sharedArray == null ? new int[size] : sharedArray;

                            for (int k = 0; k < size; k++) {
                                tmp[k] = matrices[k].a[i][j];
                            }

                            resultRow[j] = zipFunction.apply(tmp);
                        }
                    }
                }
            }
        }

        return LongMatrix.wrapResult(result, columnCount);
    }

    /**
     * Combines two {@link IntMatrix} objects element-wise using a function that returns {@code Double} values,
     * producing a {@link DoubleMatrix}.
     *
     * <p>This method performs element-wise combination of two integer matrices using a function that
     * takes two {@code int} values and returns a {@code Double}. This is useful for operations requiring
     * floating-point precision, such as division or statistical calculations.</p>
     *
     * <p>Both matrices must have identical dimensions. Execution is automatically parallelized
     * according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}); for
     * empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * not invoked.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix m1 = IntMatrix.wrap(new int[][] {{10, 20}, {30, 40}});
     * IntMatrix m2 = IntMatrix.wrap(new int[][] {{4, 5}, {6, 8}});
     *
     * DoubleMatrix ratio = Matrices.zipToDouble(m1, m2, (a, b) -> (double) a / b);
     * // ratio.get(0, 0) == 2.5  (10.0 / 4)
     *
     * DoubleMatrix mid = Matrices.zipToDouble(m1, m2, (a, b) -> (a + b) / 2.0);
     * // mid.get(0, 0) == 7.0  ((10 + 4) / 2)
     *
     * IntMatrix wrong = IntMatrix.wrap(new int[][] {{1, 2, 3}});          // different shape
     * Matrices.zipToDouble(m1, wrong, (a, b) -> (double) a / b);        // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToDouble(m1, (IntMatrix) null, (a, b) -> 0.0);        // throws IllegalArgumentException (null b)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param a the first matrix, must not be {@code null}
     * @param b the second matrix, must not be {@code null} and must have the same shape as {@code a}
     * @param zipFunction the function to combine corresponding elements, takes two ints and returns a non-{@code null} {@code Double}; must not be {@code null} and must be thread-safe if execution is parallelized
     * @return a {@link DoubleMatrix} with the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code b} is {@code null} or its shape differs from {@code a}'s shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws NullPointerException if {@code zipFunction} returns {@code null} for any position
     * @see #zipToDouble(IntMatrix, IntMatrix, IntMatrix, Throwables.IntTriFunction)
     * @see #zipToDouble(Collection, Throwables.IntNFunction)
     */
    public static <E extends Exception> DoubleMatrix zipToDouble(final IntMatrix a, final IntMatrix b, final Throwables.IntBiFunction<Double, E> zipFunction)
            throws IllegalArgumentException, E, NullPointerException {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        checkShapeForZip(a, b);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        final int rowCount = a.rowCount;
        final int columnCount = a.columnCount;

        if (rowCount == 0 && columnCount == 0) {
            return DoubleMatrix.empty();
        }

        final int[][] aa = a.a;
        final int[][] ba = b.a;
        final double[][] result = new double[rowCount][columnCount];

        if (rowCount > 0 && columnCount > 0) {
            if (Matrices.shouldRunInParallel(a)) {
                forEachBlockInParallel(rowCount, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int i = fromRow; i < toRow; i++) {
                        final int[] aRow = aa[i];
                        final int[] bRow = ba[i];
                        final double[] resultRow = result[i];

                        for (int j = fromCol; j < toCol; j++) {
                            resultRow[j] = zipFunction.apply(aRow[j], bRow[j]);
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final int[] aRow = aa[i];
                    final int[] bRow = ba[i];
                    final double[] resultRow = result[i];

                    for (int j = 0; j < columnCount; j++) {
                        resultRow[j] = zipFunction.apply(aRow[j], bRow[j]);
                    }
                }
            }
        }

        return DoubleMatrix.wrapResult(result, columnCount);
    }

    /**
     * Combines three {@link IntMatrix} objects element-wise using a function that returns {@code Double} values,
     * producing a {@link DoubleMatrix}.
     *
     * <p>This method performs element-wise combination of three integer matrices using a function that
     * takes three {@code int} values and returns a {@code Double}. For each position (i, j), the function
     * is called with elements from all three matrices.</p>
     *
     * <p>All three matrices must have identical dimensions. Execution is automatically parallelized
     * according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}); for
     * empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * not invoked.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix m1 = IntMatrix.wrap(new int[][] {{10, 20}});
     * IntMatrix m2 = IntMatrix.wrap(new int[][] {{4, 4}});
     * IntMatrix m3 = IntMatrix.wrap(new int[][] {{2, 6}});
     *
     * DoubleMatrix result = Matrices.zipToDouble(m1, m2, m3, (a, b, c) -> (double) (a + b) / c);
     * // result.get(0, 0) == 7.0  ((10 + 4) / 2)
     * // result.get(0, 1) == 4.0  ((20 + 4) / 6)
     *
     * DoubleMatrix sum = Matrices.zipToDouble(m1, m2, m3, (a, b, c) -> (double) (a + b + c));
     * // sum.get(0, 0) == 16.0
     *
     * IntMatrix wrong = IntMatrix.wrap(new int[][] {{1, 2, 3}});          // different shape
     * Matrices.zipToDouble(m1, m2, wrong, (a, b, c) -> 0.0);            // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToDouble(m1, m2, (IntMatrix) null, (a, b, c) -> 0.0); // throws IllegalArgumentException (null c)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param a the first matrix, must not be {@code null}
     * @param b the second matrix, must not be {@code null} and must have the same shape as {@code a}
     * @param c the third matrix, must not be {@code null} and must have the same shape as {@code a} and {@code b}
     * @param zipFunction the function to combine corresponding elements, takes three ints and returns a non-{@code null} {@code Double}; must not be {@code null} and must be thread-safe if execution is parallelized
     * @return a {@link DoubleMatrix} with the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code b} is {@code null} or its shape differs from {@code a}'s shape,
     *         if {@code c} is {@code null} or its shape differs from {@code a}'s shape, or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws NullPointerException if {@code zipFunction} returns {@code null} for any position
     * @see #zipToDouble(IntMatrix, IntMatrix, Throwables.IntBiFunction)
     * @see #zipToDouble(Collection, Throwables.IntNFunction)
     */
    public static <E extends Exception> DoubleMatrix zipToDouble(final IntMatrix a, final IntMatrix b, final IntMatrix c,
            final Throwables.IntTriFunction<Double, E> zipFunction) throws IllegalArgumentException, E, NullPointerException {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        checkShapeForZip(a, b);
        N.checkArgNotNull(c, cs.c);
        checkThirdShapeForZip(a, c);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        final int rowCount = a.rowCount;
        final int columnCount = a.columnCount;

        if (rowCount == 0 && columnCount == 0) {
            return DoubleMatrix.empty();
        }

        final int[][] aa = a.a;
        final int[][] ba = b.a;
        final int[][] ca = c.a;
        final double[][] result = new double[rowCount][columnCount];

        if (rowCount > 0 && columnCount > 0) {
            if (Matrices.shouldRunInParallel(a)) {
                forEachBlockInParallel(rowCount, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int i = fromRow; i < toRow; i++) {
                        final int[] aRow = aa[i];
                        final int[] bRow = ba[i];
                        final int[] cRow = ca[i];
                        final double[] resultRow = result[i];

                        for (int j = fromCol; j < toCol; j++) {
                            resultRow[j] = zipFunction.apply(aRow[j], bRow[j], cRow[j]);
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final int[] aRow = aa[i];
                    final int[] bRow = ba[i];
                    final int[] cRow = ca[i];
                    final double[] resultRow = result[i];

                    for (int j = 0; j < columnCount; j++) {
                        resultRow[j] = zipFunction.apply(aRow[j], bRow[j], cRow[j]);
                    }
                }
            }
        }

        return DoubleMatrix.wrapResult(result, columnCount);
    }

    /**
     * Combines multiple {@link IntMatrix} objects element-wise using a function that returns {@code Double} values.
     *
     * <p>This method combines an arbitrary number of integer matrices by applying a function that takes
     * an array of integers (one from each matrix at each position) and returns a {@code Double}.
     * This is a convenience method that calls {@link #zipToDouble(Collection, Throwables.IntNFunction, boolean)}
     * with {@code shareIntermediateArray = false}.</p>
     *
     * <p>All matrices in the collection must have identical dimensions. Execution is automatically
     * parallelized according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}).
     * For empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * never invoked; for a single non-empty matrix, {@code zipFunction} is invoked at each cell with
     * a one-element array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix m1 = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix m2 = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});
     * IntMatrix m3 = IntMatrix.wrap(new int[][] {{9, 10}, {11, 12}});
     *
     * DoubleMatrix avg = Matrices.zipToDouble(Arrays.asList(m1, m2, m3),
     *     arr -> java.util.Arrays.stream(arr).average().orElse(0.0));
     * // avg.get(0, 0) == 5.0  ((1 + 5 + 9) / 3)
     *
     * DoubleMatrix sum = Matrices.zipToDouble(Arrays.asList(m1, m2, m3),
     *     arr -> (double) java.util.Arrays.stream(arr).sum());
     * // sum.get(1, 1) == 24.0
     *
     * IntMatrix wrong = IntMatrix.wrap(new int[][] {{1, 2, 3}});               // different shape
     * Matrices.zipToDouble(Arrays.asList(m1, wrong), arr -> 0.0);            // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToDouble(Collections.<IntMatrix> emptyList(), arr -> 0.0); // throws IllegalArgumentException (empty)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the function that takes an array of integers and returns a non-{@code null} {@code Double}; must not be {@code null} and must be thread-safe if execution is parallelized
     * @return a {@link DoubleMatrix} with the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws NullPointerException if {@code zipFunction} returns {@code null} for any position
     * @see #zipToDouble(Collection, Throwables.IntNFunction, boolean)
     * @see #zipToDouble(IntMatrix, IntMatrix, Throwables.IntBiFunction)
     */
    public static <E extends Exception> DoubleMatrix zipToDouble(final Collection<IntMatrix> coll, final Throwables.IntNFunction<Double, E> zipFunction)
            throws IllegalArgumentException, E, NullPointerException {
        return zipToDouble(coll, zipFunction, false);
    }

    /**
     * Combines multiple {@link IntMatrix} objects element-wise using a function that returns {@code Double} values,
     * with control over intermediate array sharing.
     *
     * <p>This method combines integer matrices by applying a function that takes an array of integers
     * (one from each matrix at each position) and returns a {@code Double}. The {@code shareIntermediateArray}
     * parameter controls memory optimization:</p>
     * <ul>
     * <li>{@code true} and sequential execution: Reuses the same intermediate array for all positions,
     *     reducing memory allocations but requiring the zip function to not retain references to the array</li>
     * <li>{@code false} or parallel execution: Creates a new array for each position, safer but uses more memory</li>
     * </ul>
     *
     * <p><b>&#9888;&#65039; Warning:</b> When {@code shareIntermediateArray} is {@code true}, the zip function must NOT
     * store references to the array, as it will be mutated for subsequent positions. Only use this
     * optimization if the function immediately processes and discards the array.</p>
     *
     * <p>All matrices in the collection must have identical dimensions. Execution is automatically
     * parallelized according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}).
     * For empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * never invoked; for a single non-empty matrix, {@code zipFunction} is invoked at each cell with
     * a one-element array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix m1 = IntMatrix.wrap(new int[][] {{2, 2}});
     * IntMatrix m2 = IntMatrix.wrap(new int[][] {{4, 4}});
     * IntMatrix m3 = IntMatrix.wrap(new int[][] {{6, 6}});
     *
     * DoubleMatrix avg = Matrices.zipToDouble(Arrays.asList(m1, m2, m3),
     *     arr -> java.util.Arrays.stream(arr).average().orElse(0.0), true);
     * // avg.get(0, 0) == 4.0  ((2 + 4 + 6) / 3)
     *
     * DoubleMatrix range = Matrices.zipToDouble(Arrays.asList(m1, m2, m3), arr -> {
     *     int max = java.util.Arrays.stream(arr).max().orElse(0);
     *     int min = java.util.Arrays.stream(arr).min().orElse(0);
     *     return (double) (max - min);
     * }, false);
     * // range.get(0, 0) == 4.0  (6 - 2)
     *
     * IntMatrix wrong = IntMatrix.wrap(new int[][] {{1, 2, 3}});                      // different shape
     * Matrices.zipToDouble(Arrays.asList(m1, wrong), arr -> 0.0, false);            // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToDouble(Collections.<IntMatrix> emptyList(), arr -> 0.0, false); // throws IllegalArgumentException (empty)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the function that takes an array of integers and returns a non-{@code null} {@code Double}; must not be {@code null} and must be thread-safe if execution is parallelized
     * @param shareIntermediateArray {@code true} to reuse the intermediate array (sequential execution only);
     *                               {@code false} to create new arrays for each position
     * @return a {@link DoubleMatrix} with the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws NullPointerException if {@code zipFunction} returns {@code null} for any position
     * @see #zipToDouble(Collection, Throwables.IntNFunction)
     * @see #zipToDouble(IntMatrix, IntMatrix, Throwables.IntBiFunction)
     */
    public static <E extends Exception> DoubleMatrix zipToDouble(final Collection<IntMatrix> coll, final Throwables.IntNFunction<Double, E> zipFunction,
            final boolean shareIntermediateArray) throws IllegalArgumentException, E, NullPointerException {
        checkShapeForZip(coll);
        N.checkArgNotNull(zipFunction, cs.zipFunction);
        final IntMatrix[] matrices = snapshotSameShapeForZip(coll, EMPTY_INT_MATRICES);

        final int size = matrices.length;
        final int rowCount = matrices[0].rowCount;
        final int columnCount = matrices[0].columnCount;

        if (rowCount == 0 && columnCount == 0) {
            return DoubleMatrix.empty();
        }

        final double[][] result = new double[rowCount][columnCount];

        if (rowCount > 0 && columnCount > 0) {
            if (Matrices.shouldRunInParallel(matrices[0], saturatedMultiply(matrices[0].elementCount, size))) {
                forEachBlockInParallel(rowCount, columnCount, Double.BYTES, size, (fromRow, toRow, fromCol, toCol) -> {
                    // Hoisting one row reference per input saves 1.5-3.5x on the per-cell gather, but only pays off when
                    // the band is wider than 1 column and stays bounded to MAX_HOISTED_FOLD_INPUTS per task.
                    if (toCol - fromCol > 1 && size <= MAX_HOISTED_FOLD_INPUTS) {
                        final int[][] rows = new int[size][];

                        for (int i = fromRow; i < toRow; i++) {
                            for (int k = 0; k < size; k++) {
                                rows[k] = matrices[k].a[i];
                            }

                            final double[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                final int[] tmp = new int[size]; // concurrent calls never share a callback array

                                for (int k = 0; k < size; k++) {
                                    tmp[k] = rows[k][j];
                                }

                                resultRow[j] = zipFunction.apply(tmp);
                            }
                        }
                    } else {
                        for (int i = fromRow; i < toRow; i++) {
                            final double[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                final int[] tmp = new int[size]; // concurrent calls never share a callback array

                                for (int k = 0; k < size; k++) {
                                    tmp[k] = matrices[k].a[i][j];
                                }

                                resultRow[j] = zipFunction.apply(tmp);
                            }
                        }
                    }
                });
            } else {
                // An unshared callback array is allocated fresh, about 2x cheaper than cloning a zeroed template.
                final int[] sharedArray = shareIntermediateArray ? new int[size] : null;

                if (columnCount > 1) {
                    // One reused buffer holds the current row of every input, so the inner loops index plain arrays. It needs no
                    // MAX_HOISTED_FOLD_INPUTS cap: a single buffer per call is no larger than the input snapshot, while reading
                    // matrices[k].a[i][j] per cell made sequential folds of more than 1024 inputs 2-3x slower.
                    final int[][] rows = new int[size][];

                    for (int i = 0; i < rowCount; i++) {
                        for (int k = 0; k < size; k++) {
                            rows[k] = matrices[k].a[i];
                        }

                        final double[] resultRow = result[i];

                        for (int j = 0; j < columnCount; j++) {
                            final int[] tmp = sharedArray == null ? new int[size] : sharedArray;

                            for (int k = 0; k < size; k++) {
                                tmp[k] = rows[k][j];
                            }

                            resultRow[j] = zipFunction.apply(tmp);
                        }
                    }
                } else {
                    for (int i = 0; i < rowCount; i++) {
                        final double[] resultRow = result[i];

                        for (int j = 0; j < columnCount; j++) {
                            final int[] tmp = sharedArray == null ? new int[size] : sharedArray;

                            for (int k = 0; k < size; k++) {
                                tmp[k] = matrices[k].a[i][j];
                            }

                            resultRow[j] = zipFunction.apply(tmp);
                        }
                    }
                }
            }
        }

        return DoubleMatrix.wrapResult(result, columnCount);
    }

    /**
     * Combines multiple {@link IntMatrix} objects element-wise using a function that operates on integer arrays.
     *
     * <p>This method combines an arbitrary number of integer matrices by applying a function that takes
     * an array of integers (one from each matrix at each position) and produces a result of any type.
     * At each position (i, j), an array containing [m1[i][j], m2[i][j], m3[i][j], ...] is passed
     * to the zip function.</p>
     *
     * <p>This is a convenience method that calls
     * {@link #zipToObj(Collection, Throwables.IntNFunction, boolean, Class)} with
     * {@code shareIntermediateArray = false}.</p>
     *
     * <p>All matrices in the collection must have identical dimensions. Execution is automatically
     * parallelized according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}).
     * For empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * never invoked; for a single non-empty matrix, {@code zipFunction} is invoked at each cell with
     * a one-element array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix m1 = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix m2 = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});
     * IntMatrix m3 = IntMatrix.wrap(new int[][] {{9, 10}, {11, 12}});
     *
     * Matrix<Integer> sum = Matrices.zipToObj(Arrays.asList(m1, m2, m3),
     *     arr -> java.util.Arrays.stream(arr).sum(), Integer.class);
     * // sum is [[15, 18], [21, 24]]  (sum.get(0, 0) == 15)
     *
     * Matrix<String> joined = Matrices.zipToObj(Arrays.asList(m1, m2, m3),
     *     arr -> arr[0] + "-" + arr[1] + "-" + arr[2], String.class);
     * // joined.get(0, 0) equals "1-5-9"
     *
     * IntMatrix wrong = IntMatrix.wrap(new int[][] {{1, 2, 3}});                         // different shape
     * Matrices.zipToObj(Arrays.asList(m1, wrong), arr -> 0, Integer.class);            // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToObj(Collections.<IntMatrix> emptyList(), arr -> 0, Integer.class); // throws IllegalArgumentException (empty)
     * }</pre>
     *
     * @param <R> the type of elements in the result matrix
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the function that takes an array of integers (one from each matrix) and returns a result of type R, must not be {@code null} and must be thread-safe if execution is parallelized
     * @param targetElementType the class of the result element type; primitive scalar types will be auto-wrapped, must not be {@code null}
     *        or {@code void.class}
     * @return a new {@link Matrix} of type R containing the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} or {@code targetElementType} is {@code null}; if {@code targetElementType} is {@code void.class},
     *         or if adding two array dimensions to {@code targetElementType} would exceed the JVM limit of 255.
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if the {@code zipFunction} result for a visited cell is not assignable to {@code targetElementType} after
     *         primitive scalar normalization
     * @see #zipToObj(Collection, Throwables.IntNFunction, boolean, Class)
     * @see #zip(Collection, Throwables.IntBinaryOperator)
     */
    public static <R, E extends Exception> Matrix<R> zipToObj(final Collection<IntMatrix> coll, final Throwables.IntNFunction<? extends R, E> zipFunction,
            final Class<R> targetElementType) throws IllegalArgumentException, E, ArrayStoreException {
        return zipToObj(coll, zipFunction, false, targetElementType);
    }

    /**
     * Combines multiple {@link IntMatrix} objects element-wise using a function that operates on integer arrays,
     * with control over intermediate array sharing.
     *
     * <p>This method combines integer matrices by applying a function that takes an array of integers
     * (one from each matrix at each position). The {@code shareIntermediateArray} parameter controls
     * memory optimization:</p>
     * <ul>
     * <li>{@code true} and sequential execution: Reuses the same intermediate array for all positions,
     *     reducing memory allocations but requiring the zip function to not retain references to the array</li>
     * <li>{@code false} or parallel execution: Creates a new array for each position, safer but uses more memory</li>
     * </ul>
     *
     * <p><b>&#9888;&#65039; Warning:</b> When {@code shareIntermediateArray} is {@code true}, the zip function must NOT
     * store references to the array, as it will be mutated for subsequent positions. Only use this
     * optimization if the function immediately processes and discards the array.</p>
     *
     * <p>All matrices in the collection must have identical dimensions. Execution is automatically
     * parallelized according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}).
     * For empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * never invoked; for a single non-empty matrix, {@code zipFunction} is invoked at each cell with
     * a one-element array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * IntMatrix m1 = IntMatrix.wrap(new int[][] {{1, 2}, {3, 4}});
     * IntMatrix m2 = IntMatrix.wrap(new int[][] {{5, 6}, {7, 8}});
     * IntMatrix m3 = IntMatrix.wrap(new int[][] {{9, 10}, {11, 12}});
     *
     * Matrix<Double> median = Matrices.zipToObj(Arrays.asList(m1, m2, m3), arr -> {
     *     int[] sorted = java.util.Arrays.copyOf(arr, arr.length);
     *     java.util.Arrays.sort(sorted);
     *     return (double) sorted[sorted.length / 2];
     * }, false, Double.class);
     * // median.get(0, 0) == 5.0  (median of {1, 5, 9})
     *
     * Matrix<Integer> sum = Matrices.zipToObj(Arrays.asList(m1, m2, m3),
     *     arr -> java.util.Arrays.stream(arr).sum(), true, Integer.class);
     * // sum.get(0, 0) == 15
     *
     * IntMatrix wrong = IntMatrix.wrap(new int[][] {{1, 2, 3}});                       // different shape
     * Matrices.zipToObj(Arrays.asList(m1, wrong), arr -> 0, false, Integer.class);   // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToObj(Arrays.asList(m1, m2), arr -> 0, false, null);               // throws IllegalArgumentException (null type)
     * }</pre>
     *
     * @param <R> the type of elements in the result matrix
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the function that takes an array of integers (one from each matrix) and returns a result of type R, must not be {@code null} and must be thread-safe if execution is parallelized
     * @param shareIntermediateArray {@code true} to reuse the intermediate array (sequential execution only);
     *                               {@code false} to create new arrays for each position
     * @param targetElementType the class of the result element type; primitive scalar types will be auto-wrapped, must not be {@code null}
     *        or {@code void.class}
     * @return a new {@link Matrix} of type R containing the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} or {@code targetElementType} is {@code null}; if {@code targetElementType} is {@code void.class},
     *         or if adding two array dimensions to {@code targetElementType} would exceed the JVM limit of 255.
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if the {@code zipFunction} result for a visited cell is not assignable to {@code targetElementType} after
     *         primitive scalar normalization
     * @see #zipToObj(Collection, Throwables.IntNFunction, Class)
     * @see #zip(Collection, Throwables.IntBinaryOperator)
     */
    public static <R, E extends Exception> Matrix<R> zipToObj(final Collection<IntMatrix> coll, final Throwables.IntNFunction<? extends R, E> zipFunction,
            final boolean shareIntermediateArray, final Class<R> targetElementType) throws IllegalArgumentException, E, ArrayStoreException {
        checkShapeForZip(coll);
        N.checkArgNotNull(zipFunction, cs.zipFunction);
        N.checkArgNotNull(targetElementType, cs.targetElementType);
        final Class<R> normalizedTargetType = normalizeElementType(targetElementType);
        final IntMatrix[] matrices = snapshotSameShapeForZip(coll, EMPTY_INT_MATRICES);

        final int size = matrices.length;
        final int rowCount = matrices[0].rowCount;
        final int columnCount = matrices[0].columnCount;
        final R[][] result = newMatrixArray(rowCount, columnCount, normalizedTargetType);

        if (rowCount > 0 && columnCount > 0) {
            if (Matrices.shouldRunInParallel(matrices[0], saturatedMultiply(matrices[0].elementCount, size))) {
                forEachBlockInParallel(rowCount, columnCount, Long.BYTES, size, (fromRow, toRow, fromCol, toCol) -> {
                    // Hoisting one row reference per input saves 1.5-3.5x on the per-cell gather, but only pays off when
                    // the band is wider than 1 column and stays bounded to MAX_HOISTED_FOLD_INPUTS per task.
                    if (toCol - fromCol > 1 && size <= MAX_HOISTED_FOLD_INPUTS) {
                        final int[][] rows = new int[size][];

                        for (int i = fromRow; i < toRow; i++) {
                            for (int k = 0; k < size; k++) {
                                rows[k] = matrices[k].a[i];
                            }

                            final R[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                final int[] tmp = new int[size]; // concurrent calls never share a callback array

                                for (int k = 0; k < size; k++) {
                                    tmp[k] = rows[k][j];
                                }

                                resultRow[j] = zipFunction.apply(tmp);
                            }
                        }
                    } else {
                        for (int i = fromRow; i < toRow; i++) {
                            final R[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                final int[] tmp = new int[size]; // concurrent calls never share a callback array

                                for (int k = 0; k < size; k++) {
                                    tmp[k] = matrices[k].a[i][j];
                                }

                                resultRow[j] = zipFunction.apply(tmp);
                            }
                        }
                    }
                });
            } else {
                // An unshared callback array is allocated fresh, about 2x cheaper than cloning a zeroed template.
                final int[] sharedArray = shareIntermediateArray ? new int[size] : null;

                if (columnCount > 1) {
                    // One reused buffer holds the current row of every input, so the inner loops index plain arrays. It needs no
                    // MAX_HOISTED_FOLD_INPUTS cap: a single buffer per call is no larger than the input snapshot, while reading
                    // matrices[k].a[i][j] per cell made sequential folds of more than 1024 inputs 2-3x slower.
                    final int[][] rows = new int[size][];

                    for (int i = 0; i < rowCount; i++) {
                        for (int k = 0; k < size; k++) {
                            rows[k] = matrices[k].a[i];
                        }

                        final R[] resultRow = result[i];

                        for (int j = 0; j < columnCount; j++) {
                            final int[] tmp = sharedArray == null ? new int[size] : sharedArray;

                            for (int k = 0; k < size; k++) {
                                tmp[k] = rows[k][j];
                            }

                            resultRow[j] = zipFunction.apply(tmp);
                        }
                    }
                } else {
                    for (int i = 0; i < rowCount; i++) {
                        final R[] resultRow = result[i];

                        for (int j = 0; j < columnCount; j++) {
                            final int[] tmp = sharedArray == null ? new int[size] : sharedArray;

                            for (int k = 0; k < size; k++) {
                                tmp[k] = matrices[k].a[i][j];
                            }

                            resultRow[j] = zipFunction.apply(tmp);
                        }
                    }
                }
            }
        }

        return Matrix.newResult(result, normalizedTargetType, columnCount);
    }

    /**
     * Combines two {@link LongMatrix} objects element-wise using a binary operator.
     *
     * <p>This method performs element-wise combination of two long matrices using the provided
     * binary operator. For each position (i, j), the function is called with the corresponding
     * elements from both matrices: {@code zipFunction.applyAsLong(a[i][j], b[i][j])}.</p>
     *
     * <p>Both matrices must have identical dimensions (same number of rows and columns).
     * The operation delegates to the {@link LongMatrix#zipWith(LongMatrix, Throwables.LongBinaryOperator)} method.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix m1 = LongMatrix.wrap(new long[][] {{100L, 200L}, {300L, 400L}});
     * LongMatrix m2 = LongMatrix.wrap(new long[][] {{50L, 60L}, {70L, 80L}});
     *
     * LongMatrix sum = Matrices.zip(m1, m2, (a, b) -> a + b);
     * // sum is [[150, 260], [370, 480]]  (sum.get(0, 0) == 150L)
     *
     * LongMatrix max = Matrices.zip(m1, m2, Long::max);
     * // max is [[100, 200], [300, 400]]  (max.get(1, 1) == 400L)
     *
     * LongMatrix wrong = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}}); // different shape
     * Matrices.zip(m1, wrong, (a, b) -> a + b);                      // throws IllegalArgumentException (shape mismatch)
     * Matrices.zip(m1, (LongMatrix) null, (a, b) -> a + b);          // throws IllegalArgumentException (null b)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param a the first matrix, must not be {@code null}
     * @param b the second matrix, must not be {@code null} and must have the same shape as {@code a}
     * @param zipFunction the binary operator to combine corresponding elements from both matrices, must not be {@code null} and must be thread-safe if execution is parallelized
     * @return a {@link LongMatrix} containing the results of applying the function to each pair of elements, never {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code b} is {@code null} or its shape differs from {@code a}'s shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @see #zip(LongMatrix, LongMatrix, LongMatrix, Throwables.LongTernaryOperator)
     * @see #zip(Collection, Throwables.LongBinaryOperator)
     * @see LongMatrix#zipWith(LongMatrix, Throwables.LongBinaryOperator)
     */
    public static <E extends Exception> LongMatrix zip(final LongMatrix a, final LongMatrix b, final Throwables.LongBinaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        checkShapeForZip(a, b);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        return a.zipWith(b, zipFunction);
    }

    /**
     * Combines three {@link LongMatrix} objects element-wise using a ternary operator.
     *
     * <p>This method performs element-wise combination of three long matrices using the provided
     * ternary operator. For each position (i, j), the function is called with the corresponding
     * elements from all three matrices: {@code zipFunction.applyAsLong(a[i][j], b[i][j], c[i][j])}.</p>
     *
     * <p>All three matrices must have identical dimensions (same number of rows and columns).
     * The operation delegates to the {@link LongMatrix#zipWith(LongMatrix, LongMatrix, Throwables.LongTernaryOperator)} method.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix m1 = LongMatrix.wrap(new long[][] {{1L, 2L}});
     * LongMatrix m2 = LongMatrix.wrap(new long[][] {{3L, 4L}});
     * LongMatrix m3 = LongMatrix.wrap(new long[][] {{5L, 6L}});
     *
     * LongMatrix result = Matrices.zip(m1, m2, m3, (a, b, c) -> a * b + c);
     * // result is [[8, 14]]  (result.get(0, 0) == 1*3 + 5 == 8, result.get(0, 1) == 2*4 + 6 == 14)
     *
     * LongMatrix sum = Matrices.zip(m1, m2, m3, (a, b, c) -> a + b + c);
     * // sum.get(0, 0) == 9L
     *
     * LongMatrix wrong = LongMatrix.wrap(new long[][] {{1L}, {2L}}); // different shape
     * Matrices.zip(m1, m2, wrong, (a, b, c) -> a + b + c);         // throws IllegalArgumentException (shape mismatch)
     * Matrices.zip(m1, m2, (LongMatrix) null, (a, b, c) -> 0L);    // throws IllegalArgumentException (null c)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param a the first matrix, must not be {@code null}
     * @param b the second matrix, must not be {@code null} and must have the same shape as {@code a}
     * @param c the third matrix, must not be {@code null} and must have the same shape as {@code a} and {@code b}
     * @param zipFunction the ternary operator to combine corresponding elements from all three matrices, must not be {@code null} and must be thread-safe if execution is parallelized
     * @return a {@link LongMatrix} containing the results of applying the function to each triple of elements, never {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code b} is {@code null} or its shape differs from {@code a}'s shape,
     *         if {@code c} is {@code null} or its shape differs from {@code a}'s shape, or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @see #zip(LongMatrix, LongMatrix, Throwables.LongBinaryOperator)
     * @see #zip(Collection, Throwables.LongBinaryOperator)
     * @see LongMatrix#zipWith(LongMatrix, LongMatrix, Throwables.LongTernaryOperator)
     */
    public static <E extends Exception> LongMatrix zip(final LongMatrix a, final LongMatrix b, final LongMatrix c,
            final Throwables.LongTernaryOperator<E> zipFunction) throws IllegalArgumentException, E {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        checkShapeForZip(a, b);
        N.checkArgNotNull(c, cs.c);
        checkThirdShapeForZip(a, c);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        return a.zipWith(b, c, zipFunction);
    }

    /**
     * Combines multiple {@link LongMatrix} objects element-wise using a binary operator applied as a left fold.
     *
     * <p>This method combines an arbitrary number of long matrices by folding the binary operator
     * left-to-right across all matrices at each cell position. For a collection of matrices [m1, m2, m3, ...],
     * the result at position (i, j) is computed as:</p>
     * <pre>{@code
     * // result[i][j] = zipFunction(zipFunction(m1[i][j], m2[i][j]), m3[i][j])...
     * }</pre>
     *
     * <p>Within any single cell, matrices are folded sequentially in collection iteration order; distinct
     * cells may be processed in parallel according to the current thread's {@link ParallelMode} setting
     * ({@link #getParallelMode()}).</p>
     *
     * <p>All matrices in the collection must have identical dimensions. The operation is optimized
     * for single and two-element collections:</p>
     * <ul>
     * <li>One matrix: Returns a copy of that matrix without invoking {@code zipFunction}</li>
     * <li>Two matrices: Directly applies the binary operator</li>
     * <li>Three or more: Folds the operator left-to-right across the matrices at each cell</li>
     * </ul>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix m1 = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * LongMatrix m2 = LongMatrix.wrap(new long[][] {{5L, 6L}, {7L, 8L}});
     * LongMatrix m3 = LongMatrix.wrap(new long[][] {{9L, 10L}, {11L, 12L}});
     *
     * LongMatrix sum = Matrices.zip(Arrays.asList(m1, m2, m3), (a, b) -> a + b);
     * // sum is [[15, 18], [21, 24]]  (sum.get(0, 0) == 15L)
     *
     * LongMatrix min = Matrices.zip(Arrays.asList(m1, m2, m3), Long::min);
     * // min is [[1, 2], [3, 4]]  (min.get(0, 0) == 1L)
     *
     * LongMatrix copy = Matrices.zip(Arrays.asList(m1), (a, b) -> a + b);
     * // copy is a copy of m1: [[1, 2], [3, 4]]  (binary op never invoked for a single matrix)
     *
     * LongMatrix wrong = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}});       // different shape
     * Matrices.zip(Arrays.asList(m1, wrong), (a, b) -> a + b);             // throws IllegalArgumentException (shape mismatch)
     * Matrices.zip(Collections.<LongMatrix> emptyList(), (a, b) -> a + b); // throws IllegalArgumentException (empty)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the binary operator to fold elements left-to-right at each cell, must not be {@code null} and must be thread-safe if execution is parallelized
     * @return a {@link LongMatrix} containing the combined results, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while combining values from two or more matrices at a visited cell
     * @see #zip(LongMatrix, LongMatrix, Throwables.LongBinaryOperator)
     * @see #zip(LongMatrix, LongMatrix, LongMatrix, Throwables.LongTernaryOperator)
     * @see #zipToObj(Collection, Throwables.LongNFunction, Class)
     */
    public static <E extends Exception> LongMatrix zip(final Collection<LongMatrix> coll, final Throwables.LongBinaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        checkShapeForZip(coll);
        N.checkArgNotNull(zipFunction, cs.zipFunction);
        final LongMatrix[] matrices = snapshotSameShapeForZip(coll, EMPTY_LONG_MATRICES);

        final int size = matrices.length;

        if (size == 1) {
            return matrices[0].copy();
        } else if (size == 2) {
            return matrices[0].zipWith(matrices[1], zipFunction);
        }

        final int rowCount = matrices[0].rowCount;
        final int columnCount = matrices[0].columnCount;

        if (rowCount == 0 && columnCount == 0) {
            return LongMatrix.empty();
        }

        final long[][] result = new long[rowCount][columnCount];

        if (rowCount > 0 && columnCount > 0) {
            if (Matrices.shouldRunInParallel(matrices[0], saturatedMultiply(matrices[0].elementCount, size))) {
                forEachBlockInParallel(rowCount, columnCount, Long.BYTES, size, (fromRow, toRow, fromCol, toCol) -> {
                    // Hoisting one row reference per input keeps the inner loop on plain arrays, but only pays off when
                    // the band is wider than 1 column and stays bounded to MAX_HOISTED_FOLD_INPUTS per task.
                    if (toCol - fromCol > 1 && size <= MAX_HOISTED_FOLD_INPUTS) {
                        final long[][] rows = new long[size][];

                        for (int i = fromRow; i < toRow; i++) {
                            for (int k = 0; k < size; k++) {
                                rows[k] = matrices[k].a[i];
                            }

                            final long[] firstRow = rows[0];
                            final long[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                long zipped = firstRow[j];

                                for (int k = 1; k < size; k++) {
                                    zipped = zipFunction.applyAsLong(zipped, rows[k][j]);
                                }

                                resultRow[j] = zipped;
                            }
                        }
                    } else {
                        for (int i = fromRow; i < toRow; i++) {
                            final long[] firstRow = matrices[0].a[i];
                            final long[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                long zipped = firstRow[j];

                                for (int k = 1; k < size; k++) {
                                    zipped = zipFunction.applyAsLong(zipped, matrices[k].a[i][j]);
                                }

                                resultRow[j] = zipped;
                            }
                        }
                    }
                });
            } else if (columnCount > 1) {
                // One reused buffer holds the current row of every input, so the inner loops index plain arrays. It needs no
                // MAX_HOISTED_FOLD_INPUTS cap: a single buffer per call is no larger than the input snapshot, while reading
                // matrices[k].a[i][j] per cell made sequential folds of more than 1024 inputs 2-3x slower.
                final long[][] rows = new long[size][];

                for (int i = 0; i < rowCount; i++) {
                    for (int k = 0; k < size; k++) {
                        rows[k] = matrices[k].a[i];
                    }

                    final long[] firstRow = rows[0];
                    final long[] resultRow = result[i];

                    for (int j = 0; j < columnCount; j++) {
                        long zipped = firstRow[j];

                        for (int k = 1; k < size; k++) {
                            zipped = zipFunction.applyAsLong(zipped, rows[k][j]);
                        }

                        resultRow[j] = zipped;
                    }
                }
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final long[] firstRow = matrices[0].a[i];
                    final long[] resultRow = result[i];

                    for (int j = 0; j < columnCount; j++) {
                        long zipped = firstRow[j];

                        for (int k = 1; k < size; k++) {
                            zipped = zipFunction.applyAsLong(zipped, matrices[k].a[i][j]);
                        }

                        resultRow[j] = zipped;
                    }
                }
            }
        }

        return LongMatrix.wrapResult(result, columnCount);
    }

    /**
     * Combines two {@link LongMatrix} objects element-wise using a function that returns {@code Double} values,
     * producing a {@link DoubleMatrix}.
     *
     * <p>This method performs element-wise combination of two long matrices using a function that
     * takes two {@code long} values and returns a {@code Double}. This is useful for operations requiring
     * floating-point precision, such as division or statistical calculations on long values.</p>
     *
     * <p>Both matrices must have identical dimensions. Execution is automatically parallelized
     * according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}); for
     * empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * not invoked.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix m1 = LongMatrix.wrap(new long[][] {{100L, 200L}, {300L, 400L}});
     * LongMatrix m2 = LongMatrix.wrap(new long[][] {{4L, 5L}, {6L, 8L}});
     *
     * DoubleMatrix ratio = Matrices.zipToDouble(m1, m2, (a, b) -> (double) a / b);
     * // ratio.get(0, 0) == 25.0  (100.0 / 4)
     *
     * DoubleMatrix mid = Matrices.zipToDouble(m1, m2, (a, b) -> (a + b) / 2.0);
     * // mid.get(0, 0) == 52.0  ((100 + 4) / 2)
     *
     * LongMatrix wrong = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}});    // different shape
     * Matrices.zipToDouble(m1, wrong, (a, b) -> (double) a / b);        // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToDouble(m1, (LongMatrix) null, (a, b) -> 0.0);       // throws IllegalArgumentException (null b)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param a the first matrix, must not be {@code null}
     * @param b the second matrix, must not be {@code null} and must have the same shape as {@code a}
     * @param zipFunction the function to combine corresponding elements, takes two longs and returns a non-{@code null} {@code Double}; must not be {@code null} and must be thread-safe if execution is parallelized
     * @return a {@link DoubleMatrix} with the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code b} is {@code null} or its shape differs from {@code a}'s shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws NullPointerException if {@code zipFunction} returns {@code null} for any position
     * @see #zipToDouble(LongMatrix, LongMatrix, LongMatrix, Throwables.LongTriFunction)
     * @see #zipToDouble(Collection, Throwables.LongNFunction)
     */
    public static <E extends Exception> DoubleMatrix zipToDouble(final LongMatrix a, final LongMatrix b, final Throwables.LongBiFunction<Double, E> zipFunction)
            throws IllegalArgumentException, E, NullPointerException {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        checkShapeForZip(a, b);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        final int rowCount = a.rowCount;
        final int columnCount = a.columnCount;

        if (rowCount == 0 && columnCount == 0) {
            return DoubleMatrix.empty();
        }

        final long[][] aa = a.a;
        final long[][] ba = b.a;
        final double[][] result = new double[rowCount][columnCount];

        if (rowCount > 0 && columnCount > 0) {
            if (Matrices.shouldRunInParallel(a)) {
                forEachBlockInParallel(rowCount, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int i = fromRow; i < toRow; i++) {
                        final long[] aRow = aa[i];
                        final long[] bRow = ba[i];
                        final double[] resultRow = result[i];

                        for (int j = fromCol; j < toCol; j++) {
                            resultRow[j] = zipFunction.apply(aRow[j], bRow[j]);
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final long[] aRow = aa[i];
                    final long[] bRow = ba[i];
                    final double[] resultRow = result[i];

                    for (int j = 0; j < columnCount; j++) {
                        resultRow[j] = zipFunction.apply(aRow[j], bRow[j]);
                    }
                }
            }
        }

        return DoubleMatrix.wrapResult(result, columnCount);
    }

    /**
     * Combines three {@link LongMatrix} objects element-wise using a function that returns {@code Double} values,
     * producing a {@link DoubleMatrix}.
     *
     * <p>This method performs element-wise combination of three long matrices using a function that
     * takes three {@code long} values and returns a {@code Double}. For each position (i, j), the function
     * is called with elements from all three matrices.</p>
     *
     * <p>All three matrices must have identical dimensions. Execution is automatically parallelized
     * according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}); for
     * empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * not invoked.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix m1 = LongMatrix.wrap(new long[][] {{100L, 200L}});
     * LongMatrix m2 = LongMatrix.wrap(new long[][] {{10L, 40L}});
     * LongMatrix m3 = LongMatrix.wrap(new long[][] {{2L, 6L}});
     *
     * DoubleMatrix result = Matrices.zipToDouble(m1, m2, m3, (a, b, c) -> (double) (a + b) / c);
     * // result.get(0, 0) == 55.0  ((100 + 10) / 2)
     * // result.get(0, 1) == 40.0  ((200 + 40) / 6)
     *
     * DoubleMatrix sum = Matrices.zipToDouble(m1, m2, m3, (a, b, c) -> (double) (a + b + c));
     * // sum.get(0, 0) == 112.0
     *
     * LongMatrix wrong = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}});     // different shape
     * Matrices.zipToDouble(m1, m2, wrong, (a, b, c) -> 0.0);             // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToDouble(m1, m2, (LongMatrix) null, (a, b, c) -> 0.0); // throws IllegalArgumentException (null c)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param a the first matrix, must not be {@code null}
     * @param b the second matrix, must not be {@code null} and must have the same shape as {@code a}
     * @param c the third matrix, must not be {@code null} and must have the same shape as {@code a} and {@code b}
     * @param zipFunction the function to combine corresponding elements, takes three longs and returns a non-{@code null} {@code Double}; must not be {@code null} and must be thread-safe if execution is parallelized
     * @return a {@link DoubleMatrix} with the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code b} is {@code null} or its shape differs from {@code a}'s shape,
     *         if {@code c} is {@code null} or its shape differs from {@code a}'s shape, or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws NullPointerException if {@code zipFunction} returns {@code null} for any position
     * @see #zipToDouble(LongMatrix, LongMatrix, Throwables.LongBiFunction)
     * @see #zipToDouble(Collection, Throwables.LongNFunction)
     */
    public static <E extends Exception> DoubleMatrix zipToDouble(final LongMatrix a, final LongMatrix b, final LongMatrix c,
            final Throwables.LongTriFunction<Double, E> zipFunction) throws IllegalArgumentException, E, NullPointerException {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        checkShapeForZip(a, b);
        N.checkArgNotNull(c, cs.c);
        checkThirdShapeForZip(a, c);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        final int rowCount = a.rowCount;
        final int columnCount = a.columnCount;

        if (rowCount == 0 && columnCount == 0) {
            return DoubleMatrix.empty();
        }

        final long[][] aa = a.a;
        final long[][] ba = b.a;
        final long[][] ca = c.a;
        final double[][] result = new double[rowCount][columnCount];

        if (rowCount > 0 && columnCount > 0) {
            if (Matrices.shouldRunInParallel(a)) {
                forEachBlockInParallel(rowCount, columnCount, Double.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                    for (int i = fromRow; i < toRow; i++) {
                        final long[] aRow = aa[i];
                        final long[] bRow = ba[i];
                        final long[] cRow = ca[i];
                        final double[] resultRow = result[i];

                        for (int j = fromCol; j < toCol; j++) {
                            resultRow[j] = zipFunction.apply(aRow[j], bRow[j], cRow[j]);
                        }
                    }
                });
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final long[] aRow = aa[i];
                    final long[] bRow = ba[i];
                    final long[] cRow = ca[i];
                    final double[] resultRow = result[i];

                    for (int j = 0; j < columnCount; j++) {
                        resultRow[j] = zipFunction.apply(aRow[j], bRow[j], cRow[j]);
                    }
                }
            }
        }

        return DoubleMatrix.wrapResult(result, columnCount);
    }

    /**
     * Combines multiple {@link LongMatrix} objects element-wise using a function that returns {@code Double} values.
     *
     * <p>This method combines an arbitrary number of long matrices by applying a function that takes
     * an array of longs (one from each matrix at each position) and returns a {@code Double}.
     * This is a convenience method that calls {@link #zipToDouble(Collection, Throwables.LongNFunction, boolean)}
     * with {@code shareIntermediateArray = false}.</p>
     *
     * <p>All matrices in the collection must have identical dimensions. Execution is automatically
     * parallelized according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}).
     * For empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * never invoked; for a single non-empty matrix, {@code zipFunction} is invoked at each cell with
     * a one-element array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix m1 = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * LongMatrix m2 = LongMatrix.wrap(new long[][] {{5L, 6L}, {7L, 8L}});
     * LongMatrix m3 = LongMatrix.wrap(new long[][] {{9L, 10L}, {11L, 12L}});
     *
     * DoubleMatrix avg = Matrices.zipToDouble(Arrays.asList(m1, m2, m3),
     *     arr -> java.util.Arrays.stream(arr).average().orElse(0.0));
     * // avg.get(0, 0) == 5.0  ((1 + 5 + 9) / 3)
     *
     * DoubleMatrix sum = Matrices.zipToDouble(Arrays.asList(m1, m2, m3),
     *     arr -> (double) java.util.Arrays.stream(arr).sum());
     * // sum.get(1, 1) == 24.0
     *
     * LongMatrix wrong = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}});          // different shape
     * Matrices.zipToDouble(Arrays.asList(m1, wrong), arr -> 0.0);             // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToDouble(Collections.<LongMatrix> emptyList(), arr -> 0.0); // throws IllegalArgumentException (empty)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the function that takes an array of longs and returns a non-{@code null} {@code Double}; must not be {@code null} and must be thread-safe if execution is parallelized
     * @return a {@link DoubleMatrix} with the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws NullPointerException if {@code zipFunction} returns {@code null} for any position
     * @see #zipToDouble(Collection, Throwables.LongNFunction, boolean)
     * @see #zipToDouble(LongMatrix, LongMatrix, Throwables.LongBiFunction)
     */
    public static <E extends Exception> DoubleMatrix zipToDouble(final Collection<LongMatrix> coll, final Throwables.LongNFunction<Double, E> zipFunction)
            throws IllegalArgumentException, E, NullPointerException {
        return zipToDouble(coll, zipFunction, false);
    }

    /**
     * Combines multiple {@link LongMatrix} objects element-wise using a function that returns {@code Double} values,
     * with control over intermediate array sharing.
     *
     * <p>This method combines long matrices by applying a function that takes an array of longs
     * (one from each matrix at each position) and returns a {@code Double}. The {@code shareIntermediateArray}
     * parameter controls memory optimization:</p>
     * <ul>
     * <li>{@code true} and sequential execution: Reuses the same intermediate array for all positions,
     *     reducing memory allocations but requiring the zip function to not retain references to the array</li>
     * <li>{@code false} or parallel execution: Creates a new array for each position, safer but uses more memory</li>
     * </ul>
     *
     * <p><b>&#9888;&#65039; Warning:</b> When {@code shareIntermediateArray} is {@code true}, the zip function must NOT
     * store references to the array, as it will be mutated for subsequent positions. Only use this
     * optimization if the function immediately processes and discards the array.</p>
     *
     * <p>All matrices in the collection must have identical dimensions. Execution is automatically
     * parallelized according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}).
     * For empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * never invoked; for a single non-empty matrix, {@code zipFunction} is invoked at each cell with
     * a one-element array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix m1 = LongMatrix.wrap(new long[][] {{2L, 2L}});
     * LongMatrix m2 = LongMatrix.wrap(new long[][] {{4L, 4L}});
     * LongMatrix m3 = LongMatrix.wrap(new long[][] {{6L, 6L}});
     *
     * DoubleMatrix variance = Matrices.zipToDouble(Arrays.asList(m1, m2, m3), arr -> {
     *     double mean = java.util.Arrays.stream(arr).average().orElse(0);
     *     return java.util.Arrays.stream(arr).mapToDouble(v -> Math.pow(v - mean, 2)).average().orElse(0);
     * }, true);
     * // variance.get(0, 0) == 8.0/3 == 2.6666...  (values {2, 4, 6}, mean 4)
     *
     * DoubleMatrix avg = Matrices.zipToDouble(Arrays.asList(m1, m2, m3),
     *     arr -> java.util.Arrays.stream(arr).average().orElse(0.0), false);
     * // avg.get(0, 0) == 4.0
     *
     * LongMatrix wrong = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}});                 // different shape
     * Matrices.zipToDouble(Arrays.asList(m1, wrong), arr -> 0.0, false);             // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToDouble(Collections.<LongMatrix> emptyList(), arr -> 0.0, false); // throws IllegalArgumentException (empty)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the function that takes an array of longs and returns a non-{@code null} {@code Double}; must not be {@code null} and must be thread-safe if execution is parallelized
     * @param shareIntermediateArray {@code true} to reuse the intermediate array (sequential execution only);
     *                               {@code false} to create new arrays for each position
     * @return a {@link DoubleMatrix} with the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws NullPointerException if {@code zipFunction} returns {@code null} for any position
     * @see #zipToDouble(Collection, Throwables.LongNFunction)
     * @see #zipToDouble(LongMatrix, LongMatrix, Throwables.LongBiFunction)
     */
    public static <E extends Exception> DoubleMatrix zipToDouble(final Collection<LongMatrix> coll, final Throwables.LongNFunction<Double, E> zipFunction,
            final boolean shareIntermediateArray) throws IllegalArgumentException, E, NullPointerException {
        checkShapeForZip(coll);
        N.checkArgNotNull(zipFunction, cs.zipFunction);
        final LongMatrix[] matrices = snapshotSameShapeForZip(coll, EMPTY_LONG_MATRICES);

        final int size = matrices.length;
        final int rowCount = matrices[0].rowCount;
        final int columnCount = matrices[0].columnCount;

        if (rowCount == 0 && columnCount == 0) {
            return DoubleMatrix.empty();
        }

        final double[][] result = new double[rowCount][columnCount];

        if (rowCount > 0 && columnCount > 0) {
            if (Matrices.shouldRunInParallel(matrices[0], saturatedMultiply(matrices[0].elementCount, size))) {
                forEachBlockInParallel(rowCount, columnCount, Double.BYTES, size, (fromRow, toRow, fromCol, toCol) -> {
                    // Hoisting one row reference per input saves 1.5-3.5x on the per-cell gather, but only pays off when
                    // the band is wider than 1 column and stays bounded to MAX_HOISTED_FOLD_INPUTS per task.
                    if (toCol - fromCol > 1 && size <= MAX_HOISTED_FOLD_INPUTS) {
                        final long[][] rows = new long[size][];

                        for (int i = fromRow; i < toRow; i++) {
                            for (int k = 0; k < size; k++) {
                                rows[k] = matrices[k].a[i];
                            }

                            final double[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                final long[] tmp = new long[size]; // concurrent calls never share a callback array

                                for (int k = 0; k < size; k++) {
                                    tmp[k] = rows[k][j];
                                }

                                resultRow[j] = zipFunction.apply(tmp);
                            }
                        }
                    } else {
                        for (int i = fromRow; i < toRow; i++) {
                            final double[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                final long[] tmp = new long[size]; // concurrent calls never share a callback array

                                for (int k = 0; k < size; k++) {
                                    tmp[k] = matrices[k].a[i][j];
                                }

                                resultRow[j] = zipFunction.apply(tmp);
                            }
                        }
                    }
                });
            } else {
                // An unshared callback array is allocated fresh, about 2x cheaper than cloning a zeroed template.
                final long[] sharedArray = shareIntermediateArray ? new long[size] : null;

                if (columnCount > 1) {
                    // One reused buffer holds the current row of every input, so the inner loops index plain arrays. It needs no
                    // MAX_HOISTED_FOLD_INPUTS cap: a single buffer per call is no larger than the input snapshot, while reading
                    // matrices[k].a[i][j] per cell made sequential folds of more than 1024 inputs 2-3x slower.
                    final long[][] rows = new long[size][];

                    for (int i = 0; i < rowCount; i++) {
                        for (int k = 0; k < size; k++) {
                            rows[k] = matrices[k].a[i];
                        }

                        final double[] resultRow = result[i];

                        for (int j = 0; j < columnCount; j++) {
                            final long[] tmp = sharedArray == null ? new long[size] : sharedArray;

                            for (int k = 0; k < size; k++) {
                                tmp[k] = rows[k][j];
                            }

                            resultRow[j] = zipFunction.apply(tmp);
                        }
                    }
                } else {
                    for (int i = 0; i < rowCount; i++) {
                        final double[] resultRow = result[i];

                        for (int j = 0; j < columnCount; j++) {
                            final long[] tmp = sharedArray == null ? new long[size] : sharedArray;

                            for (int k = 0; k < size; k++) {
                                tmp[k] = matrices[k].a[i][j];
                            }

                            resultRow[j] = zipFunction.apply(tmp);
                        }
                    }
                }
            }
        }

        return DoubleMatrix.wrapResult(result, columnCount);
    }

    /**
     * Combines multiple {@link LongMatrix} objects element-wise using a function that operates on long arrays.
     *
     * <p>This method combines an arbitrary number of long matrices by applying a function that takes
     * an array of longs (one from each matrix at each position) and produces a result of any type.
     * This is a convenience method that calls {@link #zipToObj(Collection, Throwables.LongNFunction, boolean, Class)}
     * with {@code shareIntermediateArray = false}.</p>
     *
     * <p>All matrices in the collection must have identical dimensions. Execution is automatically
     * parallelized according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}).
     * For empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * never invoked; for a single non-empty matrix, {@code zipFunction} is invoked at each cell with
     * a one-element array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix m1 = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * LongMatrix m2 = LongMatrix.wrap(new long[][] {{5L, 6L}, {7L, 8L}});
     * LongMatrix m3 = LongMatrix.wrap(new long[][] {{9L, 10L}, {11L, 12L}});
     *
     * Matrix<Long> range = Matrices.zipToObj(Arrays.asList(m1, m2, m3), arr -> {
     *     long max = java.util.Arrays.stream(arr).max().orElse(0L);
     *     long min = java.util.Arrays.stream(arr).min().orElse(0L);
     *     return max - min;
     * }, Long.class);
     * // range.get(0, 0) == 8L  (9 - 1)
     *
     * Matrix<Long> sum = Matrices.zipToObj(Arrays.asList(m1, m2, m3),
     *     arr -> java.util.Arrays.stream(arr).sum(), Long.class);
     * // sum.get(0, 0) == 15L
     *
     * LongMatrix wrong = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}});                  // different shape
     * Matrices.zipToObj(Arrays.asList(m1, wrong), arr -> 0L, Long.class);             // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToObj(Collections.<LongMatrix> emptyList(), arr -> 0L, Long.class); // throws IllegalArgumentException (empty)
     * }</pre>
     *
     * @param <R> the type of elements in the result matrix
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the function that takes an array of longs (one from each matrix) and returns a result of type R, must not be {@code null} and must be thread-safe if execution is parallelized
     * @param targetElementType the class of the result element type; primitive scalar types will be auto-wrapped, must not be {@code null}
     *        or {@code void.class}
     * @return a new {@link Matrix} of type R containing the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} or {@code targetElementType} is {@code null}; if {@code targetElementType} is {@code void.class},
     *         or if adding two array dimensions to {@code targetElementType} would exceed the JVM limit of 255.
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if the {@code zipFunction} result for a visited cell is not assignable to {@code targetElementType} after
     *         primitive scalar normalization
     * @see #zipToObj(Collection, Throwables.LongNFunction, boolean, Class)
     * @see #zip(Collection, Throwables.LongBinaryOperator)
     */
    public static <R, E extends Exception> Matrix<R> zipToObj(final Collection<LongMatrix> coll, final Throwables.LongNFunction<? extends R, E> zipFunction,
            final Class<R> targetElementType) throws IllegalArgumentException, E, ArrayStoreException {
        return zipToObj(coll, zipFunction, false, targetElementType);
    }

    /**
     * Combines multiple {@link LongMatrix} objects element-wise using a function that operates on long arrays,
     * with control over intermediate array sharing.
     *
     * <p>This method combines long matrices by applying a function that takes an array of longs
     * (one from each matrix at each position). The {@code shareIntermediateArray} parameter controls
     * memory optimization:</p>
     * <ul>
     * <li>{@code true} and sequential execution: Reuses the same intermediate array for all positions,
     *     reducing memory allocations but requiring the zip function to not retain references to the array</li>
     * <li>{@code false} or parallel execution: Creates a new array for each position, safer but uses more memory</li>
     * </ul>
     *
     * <p><b>&#9888;&#65039; Warning:</b> When {@code shareIntermediateArray} is {@code true}, the zip function must NOT
     * store references to the array, as it will be mutated for subsequent positions. Only use this
     * optimization if the function immediately processes and discards the array.</p>
     *
     * <p>All matrices in the collection must have identical dimensions. Execution is automatically
     * parallelized according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}).
     * For empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * never invoked; for a single non-empty matrix, {@code zipFunction} is invoked at each cell with
     * a one-element array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * LongMatrix m1 = LongMatrix.wrap(new long[][] {{1L, 2L}, {3L, 4L}});
     * LongMatrix m2 = LongMatrix.wrap(new long[][] {{5L, 6L}, {7L, 8L}});
     * LongMatrix m3 = LongMatrix.wrap(new long[][] {{9L, 10L}, {11L, 12L}});
     *
     * Matrix<java.math.BigInteger> sums = Matrices.zipToObj(Arrays.asList(m1, m2, m3),
     *     arr -> java.math.BigInteger.valueOf(java.util.Arrays.stream(arr).sum()), true, java.math.BigInteger.class);
     * // sums.get(0, 0) equals BigInteger.valueOf(15)
     *
     * Matrix<Long> product = Matrices.zipToObj(Arrays.asList(m1, m2, m3), arr -> {
     *     long p = 1L;
     *     for (long v : arr) p *= v;
     *     return p;
     * }, false, Long.class);
     * // product.get(0, 0) == 1L * 5L * 9L == 45L
     *
     * LongMatrix wrong = LongMatrix.wrap(new long[][] {{1L, 2L, 3L}});                // different shape
     * Matrices.zipToObj(Arrays.asList(m1, wrong), arr -> 0L, false, Long.class);    // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToObj(Arrays.asList(m1, m2), arr -> 0L, false, null);             // throws IllegalArgumentException (null type)
     * }</pre>
     *
     * @param <R> the type of elements in the result matrix
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the function that takes an array of longs (one from each matrix) and returns a result of type R, must not be {@code null} and must be thread-safe if execution is parallelized
     * @param shareIntermediateArray {@code true} to reuse the intermediate array (sequential execution only);
     *                               {@code false} to create new arrays for each position
     * @param targetElementType the class of the result element type; primitive scalar types will be auto-wrapped, must not be {@code null}
     *        or {@code void.class}
     * @return a new {@link Matrix} of type R containing the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} or {@code targetElementType} is {@code null}; if {@code targetElementType} is {@code void.class},
     *         or if adding two array dimensions to {@code targetElementType} would exceed the JVM limit of 255.
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if the {@code zipFunction} result for a visited cell is not assignable to {@code targetElementType} after
     *         primitive scalar normalization
     * @see #zipToObj(Collection, Throwables.LongNFunction, Class)
     * @see #zip(Collection, Throwables.LongBinaryOperator)
     */
    public static <R, E extends Exception> Matrix<R> zipToObj(final Collection<LongMatrix> coll, final Throwables.LongNFunction<? extends R, E> zipFunction,
            final boolean shareIntermediateArray, final Class<R> targetElementType) throws IllegalArgumentException, E, ArrayStoreException {
        checkShapeForZip(coll);
        N.checkArgNotNull(zipFunction, cs.zipFunction);
        N.checkArgNotNull(targetElementType, cs.targetElementType);
        final Class<R> normalizedTargetType = normalizeElementType(targetElementType);
        final LongMatrix[] matrices = snapshotSameShapeForZip(coll, EMPTY_LONG_MATRICES);

        final int size = matrices.length;
        final int rowCount = matrices[0].rowCount;
        final int columnCount = matrices[0].columnCount;
        final R[][] result = newMatrixArray(rowCount, columnCount, normalizedTargetType);

        if (rowCount > 0 && columnCount > 0) {
            if (Matrices.shouldRunInParallel(matrices[0], saturatedMultiply(matrices[0].elementCount, size))) {
                forEachBlockInParallel(rowCount, columnCount, Long.BYTES, size, (fromRow, toRow, fromCol, toCol) -> {
                    // Hoisting one row reference per input saves 1.5-3.5x on the per-cell gather, but only pays off when
                    // the band is wider than 1 column and stays bounded to MAX_HOISTED_FOLD_INPUTS per task.
                    if (toCol - fromCol > 1 && size <= MAX_HOISTED_FOLD_INPUTS) {
                        final long[][] rows = new long[size][];

                        for (int i = fromRow; i < toRow; i++) {
                            for (int k = 0; k < size; k++) {
                                rows[k] = matrices[k].a[i];
                            }

                            final R[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                final long[] tmp = new long[size]; // concurrent calls never share a callback array

                                for (int k = 0; k < size; k++) {
                                    tmp[k] = rows[k][j];
                                }

                                resultRow[j] = zipFunction.apply(tmp);
                            }
                        }
                    } else {
                        for (int i = fromRow; i < toRow; i++) {
                            final R[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                final long[] tmp = new long[size]; // concurrent calls never share a callback array

                                for (int k = 0; k < size; k++) {
                                    tmp[k] = matrices[k].a[i][j];
                                }

                                resultRow[j] = zipFunction.apply(tmp);
                            }
                        }
                    }
                });
            } else {
                // An unshared callback array is allocated fresh, about 2x cheaper than cloning a zeroed template.
                final long[] sharedArray = shareIntermediateArray ? new long[size] : null;

                if (columnCount > 1) {
                    // One reused buffer holds the current row of every input, so the inner loops index plain arrays. It needs no
                    // MAX_HOISTED_FOLD_INPUTS cap: a single buffer per call is no larger than the input snapshot, while reading
                    // matrices[k].a[i][j] per cell made sequential folds of more than 1024 inputs 2-3x slower.
                    final long[][] rows = new long[size][];

                    for (int i = 0; i < rowCount; i++) {
                        for (int k = 0; k < size; k++) {
                            rows[k] = matrices[k].a[i];
                        }

                        final R[] resultRow = result[i];

                        for (int j = 0; j < columnCount; j++) {
                            final long[] tmp = sharedArray == null ? new long[size] : sharedArray;

                            for (int k = 0; k < size; k++) {
                                tmp[k] = rows[k][j];
                            }

                            resultRow[j] = zipFunction.apply(tmp);
                        }
                    }
                } else {
                    for (int i = 0; i < rowCount; i++) {
                        final R[] resultRow = result[i];

                        for (int j = 0; j < columnCount; j++) {
                            final long[] tmp = sharedArray == null ? new long[size] : sharedArray;

                            for (int k = 0; k < size; k++) {
                                tmp[k] = matrices[k].a[i][j];
                            }

                            resultRow[j] = zipFunction.apply(tmp);
                        }
                    }
                }
            }
        }

        return Matrix.newResult(result, normalizedTargetType, columnCount);
    }

    /**
     * Combines two {@link DoubleMatrix} objects element-wise using a binary operator.
     *
     * <p>This method performs element-wise combination of two double matrices using the provided
     * binary operator. For each position (i, j), the function is called with the corresponding
     * elements from both matrices: {@code zipFunction.applyAsDouble(a[i][j], b[i][j])}.</p>
     *
     * <p>Both matrices must have identical dimensions (same number of rows and columns).
     * The operation delegates to the {@link DoubleMatrix#zipWith(DoubleMatrix, Throwables.DoubleBinaryOperator)} method.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix m1 = DoubleMatrix.wrap(new double[][] {{1.5, 2.5}, {3.5, 4.5}});
     * DoubleMatrix m2 = DoubleMatrix.wrap(new double[][] {{0.5, 1.0}, {1.5, 2.0}});
     *
     * DoubleMatrix product = Matrices.zip(m1, m2, (a, b) -> a * b);
     * // product.get(0, 0) == 0.75  (1.5 * 0.5)
     *
     * DoubleMatrix sum = Matrices.zip(m1, m2, (a, b) -> a + b);
     * // sum is [[2.0, 3.5], [5.0, 6.5]]  (sum.get(0, 0) == 2.0)
     *
     * DoubleMatrix wrong = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}}); // different shape
     * Matrices.zip(m1, wrong, (a, b) -> a + b);                               // throws IllegalArgumentException (shape mismatch)
     * Matrices.zip(m1, (DoubleMatrix) null, (a, b) -> a + b);                 // throws IllegalArgumentException (null b)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param a the first matrix, must not be {@code null}
     * @param b the second matrix, must not be {@code null} and must have the same shape as {@code a}
     * @param zipFunction the binary operator to combine corresponding elements from both matrices, must not be {@code null} and must be thread-safe if execution is parallelized
     * @return a {@link DoubleMatrix} containing the results of applying the function to each pair of elements, never {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code b} is {@code null} or its shape differs from {@code a}'s shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @see #zip(DoubleMatrix, DoubleMatrix, DoubleMatrix, Throwables.DoubleTernaryOperator)
     * @see #zip(Collection, Throwables.DoubleBinaryOperator)
     * @see DoubleMatrix#zipWith(DoubleMatrix, Throwables.DoubleBinaryOperator)
     */
    public static <E extends Exception> DoubleMatrix zip(final DoubleMatrix a, final DoubleMatrix b, final Throwables.DoubleBinaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        checkShapeForZip(a, b);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        return a.zipWith(b, zipFunction);
    }

    /**
     * Combines three {@link DoubleMatrix} objects element-wise using a ternary operator.
     *
     * <p>This method performs element-wise combination of three double matrices using the provided
     * ternary operator. For each position (i, j), the function is called with the corresponding
     * elements from all three matrices: {@code zipFunction.applyAsDouble(a[i][j], b[i][j], c[i][j])}.</p>
     *
     * <p>All three matrices must have identical dimensions (same number of rows and columns).
     * The operation delegates to the {@link DoubleMatrix#zipWith(DoubleMatrix, DoubleMatrix, Throwables.DoubleTernaryOperator)} method.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix m1 = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}});
     * DoubleMatrix m2 = DoubleMatrix.wrap(new double[][] {{3.0, 4.0}});
     * DoubleMatrix m3 = DoubleMatrix.wrap(new double[][] {{0.5, 0.25}});
     *
     * DoubleMatrix result = Matrices.zip(m1, m2, m3, (a, b, c) -> (a + b) * c);
     * // result.get(0, 0) == 2.0   ((1.0 + 3.0) * 0.5)
     * // result.get(0, 1) == 1.5   ((2.0 + 4.0) * 0.25)
     *
     * DoubleMatrix sum = Matrices.zip(m1, m2, m3, (a, b, c) -> a + b + c);
     * // sum.get(0, 0) == 4.5
     *
     * DoubleMatrix wrong = DoubleMatrix.wrap(new double[][] {{1.0}, {2.0}}); // different shape
     * Matrices.zip(m1, m2, wrong, (a, b, c) -> a + b + c);                 // throws IllegalArgumentException (shape mismatch)
     * Matrices.zip(m1, m2, (DoubleMatrix) null, (a, b, c) -> 0.0);         // throws IllegalArgumentException (null c)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param a the first matrix, must not be {@code null}
     * @param b the second matrix, must not be {@code null} and must have the same shape as {@code a}
     * @param c the third matrix, must not be {@code null} and must have the same shape as {@code a} and {@code b}
     * @param zipFunction the ternary operator to combine corresponding elements from all three matrices, must not be {@code null} and must be thread-safe if execution is parallelized
     * @return a {@link DoubleMatrix} containing the results of applying the function to each triple of elements, never {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code b} is {@code null} or its shape differs from {@code a}'s shape,
     *         if {@code c} is {@code null} or its shape differs from {@code a}'s shape, or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @see #zip(DoubleMatrix, DoubleMatrix, Throwables.DoubleBinaryOperator)
     * @see #zip(Collection, Throwables.DoubleBinaryOperator)
     * @see DoubleMatrix#zipWith(DoubleMatrix, DoubleMatrix, Throwables.DoubleTernaryOperator)
     */
    public static <E extends Exception> DoubleMatrix zip(final DoubleMatrix a, final DoubleMatrix b, final DoubleMatrix c,
            final Throwables.DoubleTernaryOperator<E> zipFunction) throws IllegalArgumentException, E {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        checkShapeForZip(a, b);
        N.checkArgNotNull(c, cs.c);
        checkThirdShapeForZip(a, c);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        return a.zipWith(b, c, zipFunction);
    }

    /**
     * Combines multiple {@link DoubleMatrix} objects element-wise using a binary operator applied as a left fold.
     *
     * <p>This method combines an arbitrary number of double matrices by folding the binary operator
     * left-to-right across all matrices at each cell position. For a collection of matrices [m1, m2, m3, ...],
     * the result at position (i, j) is computed as:</p>
     * <pre>{@code
     * // result[i][j] = zipFunction(zipFunction(m1[i][j], m2[i][j]), m3[i][j])...
     * }</pre>
     *
     * <p>Within any single cell, matrices are folded sequentially in collection iteration order; distinct
     * cells may be processed in parallel according to the current thread's {@link ParallelMode} setting
     * ({@link #getParallelMode()}).</p>
     *
     * <p>All matrices in the collection must have identical dimensions. The operation is optimized
     * for single and two-element collections:</p>
     * <ul>
     * <li>One matrix: Returns a copy of that matrix without invoking {@code zipFunction}</li>
     * <li>Two matrices: Directly applies the binary operator</li>
     * <li>Three or more: Folds the operator left-to-right across the matrices at each cell</li>
     * </ul>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix m1 = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * DoubleMatrix m2 = DoubleMatrix.wrap(new double[][] {{5.0, 6.0}, {7.0, 8.0}});
     * DoubleMatrix m3 = DoubleMatrix.wrap(new double[][] {{9.0, 10.0}, {11.0, 12.0}});
     *
     * DoubleMatrix sum = Matrices.zip(Arrays.asList(m1, m2, m3), (a, b) -> a + b);
     * // sum is [[15.0, 18.0], [21.0, 24.0]]  (sum.get(0, 0) == 15.0)
     *
     * DoubleMatrix max = Matrices.zip(Arrays.asList(m1, m2, m3), Math::max);
     * // max.get(1, 1) == 12.0
     *
     * DoubleMatrix copy = Matrices.zip(Arrays.asList(m1), (a, b) -> a + b);
     * // copy is a copy of m1: [[1.0, 2.0], [3.0, 4.0]]  (binary op never invoked for a single matrix)
     *
     * DoubleMatrix wrong = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}}); // different shape
     * Matrices.zip(Arrays.asList(m1, wrong), (a, b) -> a + b);                // throws IllegalArgumentException (shape mismatch)
     * Matrices.zip(Collections.<DoubleMatrix> emptyList(), (a, b) -> a + b);  // throws IllegalArgumentException (empty)
     * }</pre>
     *
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the binary operator to fold elements left-to-right at each cell, must not be {@code null} and must be thread-safe if execution is parallelized
     * @return a {@link DoubleMatrix} containing the combined results, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while combining values from two or more matrices at a visited cell
     * @see #zip(DoubleMatrix, DoubleMatrix, Throwables.DoubleBinaryOperator)
     * @see #zip(DoubleMatrix, DoubleMatrix, DoubleMatrix, Throwables.DoubleTernaryOperator)
     * @see #zipToObj(Collection, Throwables.DoubleNFunction, Class)
     */
    public static <E extends Exception> DoubleMatrix zip(final Collection<DoubleMatrix> coll, final Throwables.DoubleBinaryOperator<E> zipFunction)
            throws IllegalArgumentException, E {
        checkShapeForZip(coll);
        N.checkArgNotNull(zipFunction, cs.zipFunction);
        final DoubleMatrix[] matrices = snapshotSameShapeForZip(coll, EMPTY_DOUBLE_MATRICES);

        final int size = matrices.length;

        if (size == 1) {
            return matrices[0].copy();
        } else if (size == 2) {
            return matrices[0].zipWith(matrices[1], zipFunction);
        }

        final int rowCount = matrices[0].rowCount;
        final int columnCount = matrices[0].columnCount;

        if (rowCount == 0 && columnCount == 0) {
            return DoubleMatrix.empty();
        }

        final double[][] result = new double[rowCount][columnCount];

        if (rowCount > 0 && columnCount > 0) {
            if (Matrices.shouldRunInParallel(matrices[0], saturatedMultiply(matrices[0].elementCount, size))) {
                forEachBlockInParallel(rowCount, columnCount, Double.BYTES, size, (fromRow, toRow, fromCol, toCol) -> {
                    // Hoisting one row reference per input keeps the inner loop on plain arrays, but only pays off when
                    // the band is wider than 1 column and stays bounded to MAX_HOISTED_FOLD_INPUTS per task.
                    if (toCol - fromCol > 1 && size <= MAX_HOISTED_FOLD_INPUTS) {
                        final double[][] rows = new double[size][];

                        for (int i = fromRow; i < toRow; i++) {
                            for (int k = 0; k < size; k++) {
                                rows[k] = matrices[k].a[i];
                            }

                            final double[] firstRow = rows[0];
                            final double[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                double zipped = firstRow[j];

                                for (int k = 1; k < size; k++) {
                                    zipped = zipFunction.applyAsDouble(zipped, rows[k][j]);
                                }

                                resultRow[j] = zipped;
                            }
                        }
                    } else {
                        for (int i = fromRow; i < toRow; i++) {
                            final double[] firstRow = matrices[0].a[i];
                            final double[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                double zipped = firstRow[j];

                                for (int k = 1; k < size; k++) {
                                    zipped = zipFunction.applyAsDouble(zipped, matrices[k].a[i][j]);
                                }

                                resultRow[j] = zipped;
                            }
                        }
                    }
                });
            } else if (columnCount > 1) {
                // One reused buffer holds the current row of every input, so the inner loops index plain arrays. It needs no
                // MAX_HOISTED_FOLD_INPUTS cap: a single buffer per call is no larger than the input snapshot, while reading
                // matrices[k].a[i][j] per cell made sequential folds of more than 1024 inputs 2-3x slower.
                final double[][] rows = new double[size][];

                for (int i = 0; i < rowCount; i++) {
                    for (int k = 0; k < size; k++) {
                        rows[k] = matrices[k].a[i];
                    }

                    final double[] firstRow = rows[0];
                    final double[] resultRow = result[i];

                    for (int j = 0; j < columnCount; j++) {
                        double zipped = firstRow[j];

                        for (int k = 1; k < size; k++) {
                            zipped = zipFunction.applyAsDouble(zipped, rows[k][j]);
                        }

                        resultRow[j] = zipped;
                    }
                }
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final double[] firstRow = matrices[0].a[i];
                    final double[] resultRow = result[i];

                    for (int j = 0; j < columnCount; j++) {
                        double zipped = firstRow[j];

                        for (int k = 1; k < size; k++) {
                            zipped = zipFunction.applyAsDouble(zipped, matrices[k].a[i][j]);
                        }

                        resultRow[j] = zipped;
                    }
                }
            }
        }

        return DoubleMatrix.wrapResult(result, columnCount);
    }

    /**
     * Combines multiple {@link DoubleMatrix} objects element-wise using a function that operates on double arrays.
     *
     * <p>This method combines an arbitrary number of double matrices by applying a function that takes
     * an array of doubles (one from each matrix at each position) and produces a result of any type.
     * This is a convenience method that calls {@link #zipToObj(Collection, Throwables.DoubleNFunction, boolean, Class)}
     * with {@code shareIntermediateArray = false}.</p>
     *
     * <p>All matrices in the collection must have identical dimensions. Execution is automatically
     * parallelized according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}).
     * For empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * never invoked; for a single non-empty matrix, {@code zipFunction} is invoked at each cell with
     * a one-element array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix m1 = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * DoubleMatrix m2 = DoubleMatrix.wrap(new double[][] {{5.0, 6.0}, {7.0, 8.0}});
     * DoubleMatrix m3 = DoubleMatrix.wrap(new double[][] {{9.0, 10.0}, {11.0, 12.0}});
     *
     * Matrix<Double> avg = Matrices.zipToObj(Arrays.asList(m1, m2, m3),
     *     arr -> java.util.Arrays.stream(arr).average().orElse(0.0), Double.class);
     * // avg.get(0, 0) == 5.0  ((1.0 + 5.0 + 9.0) / 3)
     *
     * Matrix<Double> sum = Matrices.zipToObj(Arrays.asList(m1, m2, m3),
     *     arr -> java.util.Arrays.stream(arr).sum(), Double.class);
     * // sum.get(1, 1) == 24.0
     *
     * DoubleMatrix wrong = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}});              // different shape
     * Matrices.zipToObj(Arrays.asList(m1, wrong), arr -> 0.0, Double.class);               // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToObj(Collections.<DoubleMatrix> emptyList(), arr -> 0.0, Double.class); // throws IllegalArgumentException (empty)
     * }</pre>
     *
     * @param <R> the type of elements in the result matrix
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the function that takes an array of doubles (one from each matrix) and returns a result of type R, must not be {@code null} and must be thread-safe if execution is parallelized
     * @param targetElementType the class of the result element type; primitive scalar types will be auto-wrapped, must not be {@code null}
     *        or {@code void.class}
     * @return a new {@link Matrix} of type R containing the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} or {@code targetElementType} is {@code null}; if {@code targetElementType} is {@code void.class},
     *         or if adding two array dimensions to {@code targetElementType} would exceed the JVM limit of 255.
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if the {@code zipFunction} result for a visited cell is not assignable to {@code targetElementType} after
     *         primitive scalar normalization
     * @see #zipToObj(Collection, Throwables.DoubleNFunction, boolean, Class)
     * @see #zip(Collection, Throwables.DoubleBinaryOperator)
     */
    public static <R, E extends Exception> Matrix<R> zipToObj(final Collection<DoubleMatrix> coll, final Throwables.DoubleNFunction<? extends R, E> zipFunction,
            final Class<R> targetElementType) throws IllegalArgumentException, E, ArrayStoreException {
        return zipToObj(coll, zipFunction, false, targetElementType);
    }

    /**
     * Combines multiple {@link DoubleMatrix} objects element-wise using a function that operates on double arrays,
     * with control over intermediate array sharing.
     *
     * <p>This method combines double matrices by applying a function that takes an array of doubles
     * (one from each matrix at each position). The {@code shareIntermediateArray} parameter controls
     * memory optimization:</p>
     * <ul>
     * <li>{@code true} and sequential execution: Reuses the same intermediate array for all positions,
     *     reducing memory allocations but requiring the zip function to not retain references to the array</li>
     * <li>{@code false} or parallel execution: Creates a new array for each position, safer but uses more memory</li>
     * </ul>
     *
     * <p><b>&#9888;&#65039; Warning:</b> When {@code shareIntermediateArray} is {@code true}, the zip function must NOT
     * store references to the array, as it will be mutated for subsequent positions. Only use this
     * optimization if the function immediately processes and discards the array.</p>
     *
     * <p>All matrices in the collection must have identical dimensions. Execution is automatically
     * parallelized according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}).
     * For empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * never invoked; for a single non-empty matrix, {@code zipFunction} is invoked at each cell with
     * a one-element array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * DoubleMatrix m1 = DoubleMatrix.wrap(new double[][] {{1.0, 2.0}, {3.0, 4.0}});
     * DoubleMatrix m2 = DoubleMatrix.wrap(new double[][] {{5.0, 6.0}, {7.0, 8.0}});
     * DoubleMatrix m3 = DoubleMatrix.wrap(new double[][] {{9.0, 10.0}, {11.0, 12.0}});
     *
     * Matrix<Double> avg = Matrices.zipToObj(Arrays.asList(m1, m2, m3),
     *     arr -> java.util.Arrays.stream(arr).average().orElse(0.0), true, Double.class);
     * // avg.get(0, 0) == 5.0  ((1.0 + 5.0 + 9.0) / 3)
     *
     * Matrix<Double> max = Matrices.zipToObj(Arrays.asList(m1, m2, m3),
     *     arr -> java.util.Arrays.stream(arr).max().orElse(0.0), false, Double.class);
     * // max.get(1, 1) == 12.0
     *
     * DoubleMatrix wrong = DoubleMatrix.wrap(new double[][] {{1.0, 2.0, 3.0}});        // different shape
     * Matrices.zipToObj(Arrays.asList(m1, wrong), arr -> 0.0, false, Double.class);  // throws IllegalArgumentException (shape mismatch)
     * Matrices.zipToObj(Arrays.asList(m1, m2), arr -> 0.0, false, null);             // throws IllegalArgumentException (null type)
     * }</pre>
     *
     * @param <R> the type of elements in the result matrix
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the function that takes an array of doubles (one from each matrix) and returns a result of type R, must not be {@code null} and must be thread-safe if execution is parallelized
     * @param shareIntermediateArray {@code true} to reuse the intermediate array (sequential execution only);
     *                               {@code false} to create new arrays for each position
     * @param targetElementType the class of the result element type; primitive scalar types will be auto-wrapped, must not be {@code null}
     *        or {@code void.class}
     * @return a new {@link Matrix} of type R containing the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} or {@code targetElementType} is {@code null}; if {@code targetElementType} is {@code void.class},
     *         or if adding two array dimensions to {@code targetElementType} would exceed the JVM limit of 255.
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if the {@code zipFunction} result for a visited cell is not assignable to {@code targetElementType} after
     *         primitive scalar normalization
     * @see #zipToObj(Collection, Throwables.DoubleNFunction, Class)
     * @see #zip(Collection, Throwables.DoubleBinaryOperator)
     */
    public static <R, E extends Exception> Matrix<R> zipToObj(final Collection<DoubleMatrix> coll, final Throwables.DoubleNFunction<? extends R, E> zipFunction,
            final boolean shareIntermediateArray, final Class<R> targetElementType) throws IllegalArgumentException, E, ArrayStoreException {
        checkShapeForZip(coll);
        N.checkArgNotNull(zipFunction, cs.zipFunction);
        N.checkArgNotNull(targetElementType, cs.targetElementType);
        final Class<R> normalizedTargetType = normalizeElementType(targetElementType);
        final DoubleMatrix[] matrices = snapshotSameShapeForZip(coll, EMPTY_DOUBLE_MATRICES);

        final int size = matrices.length;
        final int rowCount = matrices[0].rowCount;
        final int columnCount = matrices[0].columnCount;
        final R[][] result = newMatrixArray(rowCount, columnCount, normalizedTargetType);

        if (rowCount > 0 && columnCount > 0) {
            if (Matrices.shouldRunInParallel(matrices[0], saturatedMultiply(matrices[0].elementCount, size))) {
                forEachBlockInParallel(rowCount, columnCount, Long.BYTES, size, (fromRow, toRow, fromCol, toCol) -> {
                    // Hoisting one row reference per input saves 1.5-3.5x on the per-cell gather, but only pays off when
                    // the band is wider than 1 column and stays bounded to MAX_HOISTED_FOLD_INPUTS per task.
                    if (toCol - fromCol > 1 && size <= MAX_HOISTED_FOLD_INPUTS) {
                        final double[][] rows = new double[size][];

                        for (int i = fromRow; i < toRow; i++) {
                            for (int k = 0; k < size; k++) {
                                rows[k] = matrices[k].a[i];
                            }

                            final R[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                final double[] tmp = new double[size]; // concurrent calls never share a callback array

                                for (int k = 0; k < size; k++) {
                                    tmp[k] = rows[k][j];
                                }

                                resultRow[j] = zipFunction.apply(tmp);
                            }
                        }
                    } else {
                        for (int i = fromRow; i < toRow; i++) {
                            final R[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                final double[] tmp = new double[size]; // concurrent calls never share a callback array

                                for (int k = 0; k < size; k++) {
                                    tmp[k] = matrices[k].a[i][j];
                                }

                                resultRow[j] = zipFunction.apply(tmp);
                            }
                        }
                    }
                });
            } else {
                // An unshared callback array is allocated fresh, about 2x cheaper than cloning a zeroed template.
                final double[] sharedArray = shareIntermediateArray ? new double[size] : null;

                if (columnCount > 1) {
                    // One reused buffer holds the current row of every input, so the inner loops index plain arrays. It needs no
                    // MAX_HOISTED_FOLD_INPUTS cap: a single buffer per call is no larger than the input snapshot, while reading
                    // matrices[k].a[i][j] per cell made sequential folds of more than 1024 inputs 2-3x slower.
                    final double[][] rows = new double[size][];

                    for (int i = 0; i < rowCount; i++) {
                        for (int k = 0; k < size; k++) {
                            rows[k] = matrices[k].a[i];
                        }

                        final R[] resultRow = result[i];

                        for (int j = 0; j < columnCount; j++) {
                            final double[] tmp = sharedArray == null ? new double[size] : sharedArray;

                            for (int k = 0; k < size; k++) {
                                tmp[k] = rows[k][j];
                            }

                            resultRow[j] = zipFunction.apply(tmp);
                        }
                    }
                } else {
                    for (int i = 0; i < rowCount; i++) {
                        final R[] resultRow = result[i];

                        for (int j = 0; j < columnCount; j++) {
                            final double[] tmp = sharedArray == null ? new double[size] : sharedArray;

                            for (int k = 0; k < size; k++) {
                                tmp[k] = matrices[k].a[i][j];
                            }

                            resultRow[j] = zipFunction.apply(tmp);
                        }
                    }
                }
            }
        }

        return Matrix.newResult(result, normalizedTargetType, columnCount);
    }

    /**
     * Combines two generic {@link Matrix} objects element-wise using a binary function.
     *
     * <p>This method performs element-wise combination of two matrices with potentially different
     * element types. For each position (i, j), the function is called with elements from both matrices:
     * {@code zipFunction.apply(a[i][j], b[i][j])}. The result matrix uses the first matrix's runtime
     * element type.</p>
     *
     * <p>Both matrices must have identical dimensions (same number of rows and columns).
     * This operation delegates to the {@link Matrix#zipWith(Matrix, Throwables.BiFunction)} method.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> names = Matrix.wrap(String.class, new String[][] {{"Alice", "Bob"}, {"Carol", "Dave"}});
     * Matrix<String> tags = Matrix.wrap(String.class, new String[][] {{"x", "y"}, {"z", "w"}});
     *
     * Matrix<String> result = Matrices.zip(names, tags, (name, tag) -> name + ":" + tag);
     * // result.get(0, 0) equals "Alice:x", result.get(1, 1) equals "Dave:w"
     *
     * Matrix<String> upper = Matrices.zip(names, tags, (name, tag) -> name.toUpperCase());
     * // upper.get(0, 0) equals "ALICE"
     *
     * Matrix<String> wrong = Matrix.wrap(String.class, new String[][] {{"a", "b", "c"}}); // different shape
     * Matrices.zip(names, wrong, (x, y) -> x + y);                        // throws IllegalArgumentException (shape mismatch)
     * Matrices.zip(names, (Matrix<String>) null, (x, y) -> x + y);        // throws IllegalArgumentException (null b)
     * }</pre>
     *
     * @param <A> the element type of the first matrix and the result matrix
     * @param <B> the element type of the second matrix
     * @param <E> the type of exception that the zip function might throw
     * @param a the first matrix, must not be {@code null}
     * @param b the second matrix, must not be {@code null} and must have the same shape as {@code a}
     * @param zipFunction the function to combine corresponding elements from both matrices, must not be {@code null} and must be thread-safe if execution is parallelized
     * @return a new {@link Matrix} of type A containing the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code b} is {@code null} or its shape differs from {@code a}'s shape,
     *         or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if {@code zipFunction} returns a value that is not assignable to the first matrix's runtime element type
     * @see #zip(Matrix, Matrix, Throwables.BiFunction, Class)
     * @see #zip(Matrix, Matrix, Matrix, Throwables.TriFunction)
     * @see Matrix#zipWith(Matrix, Throwables.BiFunction)
     */
    public static <A, B, E extends Exception> Matrix<A> zip(final Matrix<A> a, final Matrix<B> b,
            final Throwables.BiFunction<? super A, ? super B, ? extends A, E> zipFunction) throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        checkShapeForZip(a, b);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        return a.zipWith(b, zipFunction);
    }

    /**
     * Combines two generic {@link Matrix} objects element-wise using a binary function, producing
     * a result matrix with a potentially different element type.
     *
     * <p>This method performs element-wise combination of two matrices with potentially different
     * element types (A and B). For each position (i, j), the function is called with elements from both matrices:
     * {@code zipFunction.apply(a[i][j], b[i][j])}. The result matrix has element type R, which may differ
     * from both input types.</p>
     *
     * <p>Both matrices must have identical dimensions (same number of rows and columns).
     * This operation delegates to the {@link Matrix#zipWith(Matrix, Throwables.BiFunction, Class)} method.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> numbers = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * Matrix<String> labels = Matrix.wrap(String.class, new String[][] {{"A", "B"}, {"C", "D"}});
     *
     * Matrix<String> result = Matrices.zip(numbers, labels, (num, label) -> label + ":" + num, String.class);
     * // result.get(0, 0) equals "A:1", result.get(1, 1) equals "D:4"
     *
     * Matrix<Integer> sum = Matrices.zip(numbers, numbers, (x, y) -> x + y, Integer.class);
     * // sum.get(0, 0) == 2  (1 + 1)
     *
     * Matrix<String> wrong = Matrix.wrap(String.class, new String[][] {{"a", "b", "c"}}); // different shape
     * Matrices.zip(numbers, wrong, (n, s) -> n + s, String.class);         // throws IllegalArgumentException (shape mismatch)
     * Matrices.zip(numbers, labels, (n, s) -> s + n, null);                // throws IllegalArgumentException (null type)
     * }</pre>
     *
     * @param <A> the element type of the first matrix
     * @param <B> the element type of the second matrix
     * @param <R> the element type of the result matrix
     * @param <E> the type of exception that the zip function might throw
     * @param a the first matrix, must not be {@code null}
     * @param b the second matrix, must not be {@code null} and must have the same shape as {@code a}
     * @param zipFunction the function to combine corresponding elements from both matrices, must not be {@code null} and must be thread-safe if execution is parallelized
     * @param targetElementType the class of the result element type; primitive scalar types will be auto-wrapped, must not be {@code null}
     *        or {@code void.class}
     * @return a new {@link Matrix} of type R containing the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code b} is {@code null} or its shape differs from {@code a}'s shape,
     *         or if {@code zipFunction} or {@code targetElementType} is {@code null}; if {@code targetElementType} is {@code void.class}, or if
     *         adding two array dimensions to {@code targetElementType} would exceed the JVM limit of 255.
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if the {@code zipFunction} result for a visited cell is not assignable to {@code targetElementType} after
     *         primitive scalar normalization
     * @see #zip(Matrix, Matrix, Throwables.BiFunction)
     * @see #zip(Matrix, Matrix, Matrix, Throwables.TriFunction, Class)
     * @see Matrix#zipWith(Matrix, Throwables.BiFunction, Class)
     */
    public static <A, B, R, E extends Exception> Matrix<R> zip(final Matrix<A> a, final Matrix<B> b,
            final Throwables.BiFunction<? super A, ? super B, ? extends R, E> zipFunction, final Class<R> targetElementType)
            throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        checkShapeForZip(a, b);
        N.checkArgNotNull(zipFunction, cs.zipFunction);
        N.checkArgNotNull(targetElementType, cs.targetElementType);

        return a.zipWith(b, zipFunction, targetElementType);
    }

    /**
     * Combines three generic {@link Matrix} objects element-wise using a ternary function.
     *
     * <p>This method performs element-wise combination of three matrices with potentially different
     * element types. For each position (i, j), the function is called with the corresponding
     * elements from all three matrices: {@code zipFunction.apply(a[i][j], b[i][j], c[i][j])}.
     * The result matrix uses the first matrix's runtime element type.</p>
     *
     * <p>All three matrices must have identical dimensions (same number of rows and columns).
     * This operation delegates to the {@link Matrix#zipWith(Matrix, Matrix, Throwables.TriFunction)} method.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}});
     * Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] {{3, 4}});
     * Matrix<Integer> m3 = Matrix.wrap(Integer.class, new Integer[][] {{5, 6}});
     *
     * Matrix<Integer> result = Matrices.zip(m1, m2, m3, (a, b, c) -> (a + b) * c);
     * // result.get(0, 0) == 20  ((1 + 3) * 5), result.get(0, 1) == 36  ((2 + 4) * 6)
     *
     * Matrix<Integer> sum = Matrices.zip(m1, m2, m3, (a, b, c) -> a + b + c);
     * // sum.get(0, 0) == 9
     *
     * Matrix<Integer> wrong = Matrix.wrap(Integer.class, new Integer[][] {{1}, {2}}); // different shape
     * Matrices.zip(m1, m2, wrong, (a, b, c) -> a + b + c);           // throws IllegalArgumentException (shape mismatch)
     * Matrices.zip(m1, m2, (Matrix<Integer>) null, (a, b, c) -> 0);  // throws IllegalArgumentException (null c)
     * }</pre>
     *
     * @param <A> the element type of the first matrix and the result matrix
     * @param <B> the element type of the second matrix
     * @param <C> the element type of the third matrix
     * @param <E> the type of exception that the zip function might throw
     * @param a the first matrix, must not be {@code null}
     * @param b the second matrix, must not be {@code null} and must have the same shape as {@code a}
     * @param c the third matrix, must not be {@code null} and must have the same shape as {@code a} and {@code b}
     * @param zipFunction the function to combine corresponding elements from all three matrices, must not be {@code null} and must be thread-safe if execution is parallelized
     * @return a new {@link Matrix} of type A containing the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code b} is {@code null} or its shape differs from {@code a}'s shape,
     *         if {@code c} is {@code null} or its shape differs from {@code a}'s shape, or if {@code zipFunction} is {@code null}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if {@code zipFunction} returns a value that is not assignable to the first matrix's runtime element type
     * @see #zip(Matrix, Matrix, Throwables.BiFunction)
     * @see #zip(Matrix, Matrix, Matrix, Throwables.TriFunction, Class)
     * @see Matrix#zipWith(Matrix, Matrix, Throwables.TriFunction)
     */
    public static <A, B, C, E extends Exception> Matrix<A> zip(final Matrix<A> a, final Matrix<B> b, final Matrix<C> c,
            final Throwables.TriFunction<? super A, ? super B, ? super C, ? extends A, E> zipFunction) throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        checkShapeForZip(a, b);
        N.checkArgNotNull(c, cs.c);
        checkThirdShapeForZip(a, c);
        N.checkArgNotNull(zipFunction, cs.zipFunction);

        return a.zipWith(b, c, zipFunction);
    }

    /**
     * Combines three generic {@link Matrix} objects element-wise using a ternary function, producing
     * a result matrix with a potentially different element type.
     *
     * <p>This method performs element-wise combination of three matrices with potentially different
     * element types (A, B, and C). For each position (i, j), the function is called with elements
     * from all three matrices: {@code zipFunction.apply(a[i][j], b[i][j], c[i][j])}. The result
     * matrix has element type R, which may differ from all input types.</p>
     *
     * <p>All three matrices must have identical dimensions (same number of rows and columns).
     * This operation delegates to the {@link Matrix#zipWith(Matrix, Matrix, Throwables.TriFunction, Class)} method.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> numbers = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}});
     * Matrix<String> units = Matrix.wrap(String.class, new String[][] {{"kg", "m"}});
     * Matrix<Boolean> valid = Matrix.wrap(Boolean.class, new Boolean[][] {{true, false}});
     *
     * Matrix<String> result = Matrices.zip(numbers, units, valid,
     *     (num, unit, isValid) -> isValid ? num + unit : "N/A", String.class);
     * // result.get(0, 0) equals "1kg", result.get(0, 1) equals "N/A"
     *
     * Matrix<Integer> lengths = Matrices.zip(numbers, units, valid,
     *     (num, unit, isValid) -> num + unit.length(), Integer.class);
     * // lengths.get(0, 0) == 3  (1 + "kg".length())
     *
     * Matrix<String> wrong = Matrix.wrap(String.class, new String[][] {{"a"}, {"b"}}); // different shape
     * Matrices.zip(numbers, units, wrong, (n, u, w) -> "" + n, String.class); // throws IllegalArgumentException (shape mismatch)
     * Matrices.zip(numbers, units, valid, (n, u, v) -> "" + n, null);         // throws IllegalArgumentException (null type)
     * }</pre>
     *
     * @param <A> the element type of the first matrix
     * @param <B> the element type of the second matrix
     * @param <C> the element type of the third matrix
     * @param <R> the element type of the result matrix
     * @param <E> the type of exception that the zip function might throw
     * @param a the first matrix, must not be {@code null}
     * @param b the second matrix, must not be {@code null} and must have the same shape as {@code a}
     * @param c the third matrix, must not be {@code null} and must have the same shape as {@code a} and {@code b}
     * @param zipFunction the function to combine corresponding elements from all three matrices, must not be {@code null} and must be thread-safe if execution is parallelized
     * @param targetElementType the class of the result element type; primitive scalar types will be auto-wrapped, must not be {@code null}
     *        or {@code void.class}
     * @return a new {@link Matrix} of type R containing the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code a} is {@code null}, if {@code b} is {@code null} or its shape differs from {@code a}'s shape,
     *         if {@code c} is {@code null} or its shape differs from {@code a}'s shape, or if {@code zipFunction} or {@code targetElementType}
     *         is {@code null}; if {@code targetElementType} is {@code void.class}, or if adding two array dimensions to {@code
     *         targetElementType} would exceed the JVM limit of 255.
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if the {@code zipFunction} result for a visited cell is not assignable to {@code targetElementType} after
     *         primitive scalar normalization
     * @see #zip(Matrix, Matrix, Throwables.BiFunction, Class)
     * @see #zip(Matrix, Matrix, Matrix, Throwables.TriFunction)
     * @see Matrix#zipWith(Matrix, Matrix, Throwables.TriFunction, Class)
     */
    public static <A, B, C, R, E extends Exception> Matrix<R> zip(final Matrix<A> a, final Matrix<B> b, final Matrix<C> c,
            final Throwables.TriFunction<? super A, ? super B, ? super C, ? extends R, E> zipFunction, final Class<R> targetElementType)
            throws IllegalArgumentException, E, ArrayStoreException {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(b, cs.b);
        checkShapeForZip(a, b);
        N.checkArgNotNull(c, cs.c);
        checkThirdShapeForZip(a, c);
        N.checkArgNotNull(zipFunction, cs.zipFunction);
        N.checkArgNotNull(targetElementType, cs.targetElementType);

        return a.zipWith(b, c, zipFunction, targetElementType);
    }

    /**
     * Combines multiple generic {@link Matrix} objects element-wise using a binary operator applied sequentially.
     *
     * <p>This method combines an arbitrary number of matrices by applying the binary operator
     * sequentially across all matrices at each position. For a collection of matrices [m1, m2, m3, ...],
     * the result at position (i, j) is computed as:</p>
     * <pre>{@code
     * // result[i][j] = zipFunction(zipFunction(m1[i][j], m2[i][j]), m3[i][j])...
     * }</pre>
     *
     * <p>Within any single cell, matrices are folded sequentially in collection iteration order; distinct
     * cells may be processed in parallel according to the current thread's {@link ParallelMode} setting
     * ({@link #getParallelMode()}).</p>
     *
     * <p>All matrices in the collection must have identical dimensions. Their element types need not
     * be identical; the result matrix uses a deterministically ranked common type assignable from every input
     * matrix's element type. This heuristic need not select the most specific possible type. Every input
     * contributes its declared element type, including an empty one.
     * The operation is optimized for single-element collections:</p>
     * <ul>
     * <li>One matrix: Returns a copy of that matrix without invoking {@code zipFunction}</li>
     * <li>Two or more: Applies the operator sequentially per cell, accumulating results (left fold)</li>
     * </ul>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<String> m1 = Matrix.wrap(String.class, new String[][] {{"a", "b"}, {"c", "d"}});
     * Matrix<String> m2 = Matrix.wrap(String.class, new String[][] {{"1", "2"}, {"3", "4"}});
     * Matrix<String> m3 = Matrix.wrap(String.class, new String[][] {{"x", "y"}, {"z", "w"}});
     *
     * Matrix<String> joined = Matrices.zip(Arrays.asList(m1, m2, m3), (a, b) -> a + b);
     * // joined.get(0, 0) equals "a1x", joined.get(1, 1) equals "d4w"
     *
     * Matrix<String> first = Matrices.zip(Arrays.asList(m1, m2), (a, b) -> a);
     * // first.get(0, 0) equals "a"  (always keeps the left value)
     *
     * Matrix<String> copy = Matrices.zip(Arrays.asList(m1), (a, b) -> a + b);
     * // copy is a copy of m1: [["a", "b"], ["c", "d"]]  (binary op never invoked for a single matrix)
     *
     * Matrix<String> wrong = Matrix.wrap(String.class, new String[][] {{"a", "b", "c"}}); // different shape
     * Matrices.zip(Arrays.asList(m1, wrong), (a, b) -> a + b);                 // throws IllegalArgumentException (shape mismatch)
     * Matrices.zip(Collections.<Matrix<String>> emptyList(), (a, b) -> a + b); // throws IllegalArgumentException (empty)
     * }</pre>
     *
     * @param <T> the element type of the matrices
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the binary operator to combine elements sequentially, must not be {@code null} and must be thread-safe if execution is parallelized
     * @return a newly allocated {@link Matrix} of type T containing the combined results, never
     *         {@code null}; it has the same shape as the inputs, including an explicit {@code 0 x N} shape
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} is {@code null}
     * @throws SecurityException if a security manager denies access to type metadata while inferring the common runtime element type
     * @throws E if {@code zipFunction} throws while combining values from two or more matrices at a visited cell
     * @throws ArrayStoreException if the final combined value for a visited cell cannot be stored in
     *         the result's inferred common runtime element type
     * @see #zip(Matrix, Matrix, Throwables.BiFunction)
     * @see #zip(Collection, Throwables.BinaryOperator, Class)
     * @deprecated the result element type is inferred from a runtime heuristic over the inputs; use
     *             {@link #zip(Collection, Throwables.BinaryOperator, Class)} and state it explicitly.
     */
    @Deprecated
    @SuppressWarnings("unchecked")
    public static <T, E extends Exception> Matrix<T> zip(final Collection<? extends Matrix<? extends T>> coll,
            final Throwables.BinaryOperator<T, E> zipFunction) throws IllegalArgumentException, SecurityException, E, ArrayStoreException {
        checkShapeForZip(coll);
        N.checkArgNotNull(zipFunction, cs.zipFunction);
        final Matrix<T>[] matrices = (Matrix<T>[]) snapshotSameShapeForZip(coll, (Matrix<?>[]) EMPTY_OBJECT_MATRICES);

        return zip(matrices, zipFunction, resolveCommonElementType(matrices), false);
    }

    /**
     * Combines a non-empty collection of same-shaped matrices with a left-to-right binary fold,
     * storing every result in rows whose exact runtime component type is {@code elementType}.
     * Supplying the type explicitly avoids guessing a writable array type from potentially
     * heterogeneous input implementations.
     *
     * <p>For a collection of matrices {@code [m1, m2, m3, ...]}, the result at each cell {@code (i, j)}
     * is computed left-to-right in collection iteration order:</p>
     * <pre>{@code
     * // result[i][j] = zipFunction(zipFunction(m1[i][j], m2[i][j]), m3[i][j])...
     * }</pre>
     *
     * <p>Within any single cell, matrices are folded sequentially in collection iteration order; distinct
     * cells may be processed in parallel according to the current thread's {@link ParallelMode} setting
     * ({@link #getParallelMode()}).</p>
     *
     * <p>Special cases:</p>
     * <ul>
     * <li>Single-matrix collection: returns a newly allocated copy whose backing rows have exact runtime
     *     component type {@code elementType} (after primitive scalar normalization) without invoking
     *     {@code zipFunction}.</li>
     * <li>Empty-shape matrices ({@code rowCount == 0} or {@code columnCount == 0}): {@code zipFunction} is
     *     never invoked, and because empty matrices contribute no elements, their declared element types do
     *     not constrain {@code elementType}; the result still has exact runtime element type
     *     {@code elementType} and preserves {@code 0 x N} and {@code N x 0} shapes.</li>
     * </ul>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] {{5, 6}, {7, 8}});
     * Matrix<Integer> m3 = Matrix.wrap(Integer.class, new Integer[][] {{9, 10}, {11, 12}});
     *
     * Matrix<Integer> sum = Matrices.zip(Arrays.asList(m1, m2, m3), Integer::sum, Integer.class);
     * // sum.get(0, 0) == 15, sum.get(1, 1) == 24
     * }</pre>
     *
     * @param <T> the element type of the input and result matrices
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the binary operator to fold elements left-to-right at each cell, must not be {@code null} and must be thread-safe if execution is parallelized
     * @param elementType the exact writable result and accepted input supertype; primitive scalar types will be auto-wrapped, must not be {@code null}
     *        or {@code void.class}, and must be assignable from every non-empty input matrix's runtime element type
     * @return a newly allocated {@link Matrix} of type T containing the combined results, never {@code null}; it has the same shape as the inputs,
     *         including an explicit {@code 0 x N} shape
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} or {@code elementType} is {@code null}; if a non-empty matrix's declared element type is not
     *         assignable to {@code elementType} after primitive scalar normalization; if {@code elementType} is {@code void.class}, or if adding
     *         two array dimensions to {@code elementType} would exceed the JVM limit of 255
     * @throws E if {@code zipFunction} throws while combining values from two or more matrices at a visited cell
     * @throws ArrayStoreException if the final combined value for a visited cell cannot be stored in
     *         the result's normalized runtime element type
     * @see #zip(Matrix, Matrix, Throwables.BiFunction)
     * @see #zip(Collection, Throwables.Function, Class, Class)
     */
    @SuppressWarnings("unchecked")
    public static <T, E extends Exception> Matrix<T> zip(final Collection<? extends Matrix<? extends T>> coll,
            final Throwables.BinaryOperator<T, E> zipFunction, final Class<T> elementType) throws IllegalArgumentException, E, ArrayStoreException {
        checkShapeForZip(coll);
        N.checkArgNotNull(zipFunction, cs.zipFunction);
        N.checkArgNotNull(elementType, cs.elementType);
        final Class<T> normalizedElementType = normalizeElementType(elementType);
        checkCompatibleElementTypes(coll, normalizedElementType, "element type");
        final Matrix<T>[] matrices = (Matrix<T>[]) snapshotSameShapeForZip(coll, (Matrix<?>[]) EMPTY_OBJECT_MATRICES);

        return zip(matrices, zipFunction, normalizedElementType, true);
    }

    /**
     * Combines a validated snapshot of same-shaped generic matrices with a left-to-right binary fold.
     *
     * @param <T> the element type of the input and result matrices
     * @param <E> the type of exception that the zip function might throw
     * @param matrices the validated, non-empty, null-free, same-shaped matrix snapshot
     * @param zipFunction the non-{@code null} binary operator
     * @param normalizedElementType the non-{@code null}, normalized result and input supertype
     * @param checkElementTypes whether to re-verify element-type assignability on {@code matrices}
     * @return a newly allocated {@link Matrix} containing the combined results
     * @throws IllegalArgumentException if a non-empty matrix's element type is incompatible with {@code normalizedElementType}, or if array
     *         allocation exceeds 255 dimensions
     * @throws E if {@code zipFunction} throws while combining values from two or more matrices
     * @throws ArrayStoreException if a combined value cannot be stored in the result rows
     */
    @SuppressWarnings("unchecked")
    private static <T, E extends Exception> Matrix<T> zip(final Matrix<T>[] matrices, final Throwables.BinaryOperator<T, E> zipFunction,
            final Class<T> normalizedElementType, final boolean checkElementTypes) throws IllegalArgumentException, E, ArrayStoreException {
        if (checkElementTypes) {
            checkCompatibleElementTypes(matrices, normalizedElementType, "element type");
        }

        final int size = matrices.length;
        final int rowCount = matrices[0].rowCount;
        final int columnCount = matrices[0].columnCount;

        if (size == 1 && rowCount > 0 && columnCount > 0) {
            // Check 2-D array dimension limits when array-typed, then allocate only the outer T[][] and clone rows whose
            // runtime type already matches normalizedElementType[].
            if (normalizedElementType.isArray()) {
                newMatrixArray(0, columnCount, normalizedElementType);
            }

            final T[][] source = matrices[0].a;
            final Class<?> expectedRowType = matrices[0].elementType == normalizedElementType ? source.getClass().getComponentType()
                    : normalizedElementType.arrayType();
            final T[][] result = (T[][]) java.lang.reflect.Array.newInstance(expectedRowType, rowCount);

            for (int i = 0; i < rowCount; i++) {
                final T[] srcRow = source[i];

                if (srcRow.getClass() == expectedRowType) {
                    result[i] = srcRow.clone();
                } else {
                    final T[] copy = (T[]) java.lang.reflect.Array.newInstance(normalizedElementType, columnCount);
                    System.arraycopy(srcRow, 0, copy, 0, columnCount);
                    result[i] = copy;
                }
            }

            return Matrix.newResult(result, normalizedElementType, columnCount);
        }

        final T[][] result = newMatrixArray(rowCount, columnCount, normalizedElementType);

        if (rowCount > 0 && columnCount > 0) {
            if (size == 2) {
                final T[][] aa = matrices[0].a;
                final T[][] ba = matrices[1].a;

                if (Matrices.shouldRunInParallel(matrices[0])) {
                    forEachBlockInParallel(rowCount, columnCount, Integer.BYTES, 1, (fromRow, toRow, fromCol, toCol) -> {
                        for (int i = fromRow; i < toRow; i++) {
                            final T[] aRow = aa[i];
                            final T[] bRow = ba[i];
                            final T[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                resultRow[j] = zipFunction.apply(aRow[j], bRow[j]);
                            }
                        }
                    });
                } else {
                    for (int i = 0; i < rowCount; i++) {
                        final T[] aRow = aa[i];
                        final T[] bRow = ba[i];
                        final T[] resultRow = result[i];

                        for (int j = 0; j < columnCount; j++) {
                            resultRow[j] = zipFunction.apply(aRow[j], bRow[j]);
                        }
                    }
                }
            } else if (Matrices.shouldRunInParallel(matrices[0], saturatedMultiply(matrices[0].elementCount, size))) {
                forEachBlockInParallel(rowCount, columnCount, Long.BYTES, size, (fromRow, toRow, fromCol, toCol) -> {
                    // Hoisting one row reference per input keeps the inner loop on plain arrays, but only pays off when
                    // the band is wider than 1 column and stays bounded to MAX_HOISTED_FOLD_INPUTS per task.
                    if (toCol - fromCol > 1 && size <= MAX_HOISTED_FOLD_INPUTS) {
                        final T[][] rows = (T[][]) new Object[size][]; // T erases to Object, so this buffer accepts every input's row array

                        for (int i = fromRow; i < toRow; i++) {
                            for (int k = 0; k < size; k++) {
                                rows[k] = matrices[k].a[i];
                            }

                            final T[] firstRow = rows[0];
                            final T[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                T zipped = firstRow[j];

                                for (int k = 1; k < size; k++) {
                                    zipped = zipFunction.apply(zipped, rows[k][j]);
                                }

                                resultRow[j] = zipped;
                            }
                        }
                    } else {
                        for (int i = fromRow; i < toRow; i++) {
                            final T[] firstRow = matrices[0].a[i];
                            final T[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                T zipped = firstRow[j];

                                for (int k = 1; k < size; k++) {
                                    zipped = zipFunction.apply(zipped, matrices[k].a[i][j]);
                                }

                                resultRow[j] = zipped;
                            }
                        }
                    }
                });
            } else if (columnCount > 1) {
                // One reused buffer holds the current row of every input, so the inner loops index plain arrays. It needs no
                // MAX_HOISTED_FOLD_INPUTS cap: a single buffer per call is no larger than the input snapshot, while reading
                // matrices[k].a[i][j] per cell made sequential folds of more than 1024 inputs 2-3x slower.
                final T[][] rows = (T[][]) new Object[size][]; // T erases to Object, so this buffer accepts every input's row array

                for (int i = 0; i < rowCount; i++) {
                    for (int k = 0; k < size; k++) {
                        rows[k] = matrices[k].a[i];
                    }

                    final T[] firstRow = rows[0];
                    final T[] resultRow = result[i];

                    for (int j = 0; j < columnCount; j++) {
                        T zipped = firstRow[j];

                        for (int k = 1; k < size; k++) {
                            zipped = zipFunction.apply(zipped, rows[k][j]);
                        }

                        resultRow[j] = zipped;
                    }
                }
            } else {
                for (int i = 0; i < rowCount; i++) {
                    final T[] firstRow = matrices[0].a[i];
                    final T[] resultRow = result[i];

                    for (int j = 0; j < columnCount; j++) {
                        T zipped = firstRow[j];

                        for (int k = 1; k < size; k++) {
                            zipped = zipFunction.apply(zipped, matrices[k].a[i][j]);
                        }

                        resultRow[j] = zipped;
                    }
                }
            }
        }

        return Matrix.newResult(result, normalizedElementType, columnCount);
    }

    /**
     * Combines multiple generic {@link Matrix} objects element-wise using a function that operates on arrays.
     *
     * <p>This method combines an arbitrary number of matrices by applying a function that takes
     * an array of values (one from each matrix at each position) and produces a result of any type.
     * At each position (i, j), an array containing [m1[i][j], m2[i][j], m3[i][j], ...] is passed
     * to the zip function.</p>
     *
     * <p>This is a convenience method that calls
     * {@link #zip(Collection, Throwables.Function, boolean, Class)} with
     * {@code shareIntermediateArray = false}.</p>
     *
     * <p>All matrices in the collection must have identical dimensions. Execution is automatically
     * parallelized according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}).
     * For empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * never invoked; for a single non-empty matrix, {@code zipFunction} is invoked at each cell with
     * a one-element array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] {{5, 6}, {7, 8}});
     * Matrix<Integer> m3 = Matrix.wrap(Integer.class, new Integer[][] {{9, 10}, {11, 12}});
     *
     * Matrix<Integer> sum = Matrices.zip(Arrays.asList(m1, m2, m3),
     *     arr -> arr[0] + arr[1] + arr[2], Integer.class);
     * // sum.get(0, 0) == 15, sum.get(1, 1) == 24
     *
     * Matrix<String> joined = Matrices.zip(Arrays.asList(m1, m2, m3),
     *     arr -> arr[0] + "-" + arr[1] + "-" + arr[2], String.class);
     * // joined.get(0, 0) equals "1-5-9"
     *
     * Matrix<Integer> wrong = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}}); // different shape
     * Matrices.zip(Arrays.asList(m1, wrong), arr -> 0, Integer.class);                  // throws IllegalArgumentException (shape mismatch)
     * Matrices.zip(Collections.<Matrix<Integer>> emptyList(), arr -> 0, Integer.class); // throws IllegalArgumentException (empty)
     * }</pre>
     *
     * @param <T> the element type of the input matrices
     * @param <R> the element type of the result matrix
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the function that takes an array of values (one from each matrix) and returns a result of type R, must not be {@code null} and must be thread-safe if execution is parallelized
     * @param targetElementType the class of the result element type; primitive scalar types will be auto-wrapped, must not be {@code null}
     *        or {@code void.class}
     * @return a new {@link Matrix} of type R containing the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} or {@code targetElementType} is {@code null}; if {@code targetElementType} is {@code void.class},
     *         or if adding two array dimensions to {@code targetElementType} would exceed the JVM limit of 255.
     * @throws SecurityException if a security manager denies access to type metadata while inferring the common runtime element type
     * @throws ClassCastException if the inferred callback-array type is incompatible with the array type accepted by {@code zipFunction}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if {@code zipFunction} stores a value incompatible with the inferred callback array
     *         or returns a value not assignable to the normalized {@code targetElementType}
     * @see #zip(Collection, Throwables.Function, Class, Class)
     * @see #zip(Collection, Throwables.BinaryOperator, Class)
     * @deprecated the per-cell input array type is inferred from a runtime heuristic over the inputs; use
     *             {@link #zip(Collection, Throwables.Function, Class, Class)} and state it explicitly.
     */
    @Deprecated
    public static <T, R, E extends Exception> Matrix<R> zip(final Collection<? extends Matrix<? extends T>> coll,
            final Throwables.Function<? super T[], ? extends R, E> zipFunction, final Class<R> targetElementType)
            throws IllegalArgumentException, SecurityException, ClassCastException, E, ArrayStoreException {
        return zip(coll, zipFunction, false, targetElementType);
    }

    /**
     * Combines each cell position by passing a typed array containing one value per matrix to
     * {@code zipFunction}. Both array component types are explicit so neither input callback
     * storage nor result storage depends on a runtime common-type heuristic.
     *
     * <p>This is a convenience method that delegates to
     * {@link #zip(Collection, Throwables.Function, boolean, Class, Class)} with
     * {@code shareIntermediateArray = false}.</p>
     *
     * <p>All matrices in {@code coll} must have identical dimensions. At each cell position {@code (i, j)},
     * {@code zipFunction} receives a newly allocated array of exact runtime component type {@code inputElementType}
     * (after primitive scalar normalization) populated in collection iteration order. Execution is automatically
     * parallelized according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}). For empty-shape
     * matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is never invoked; for a
     * single non-empty matrix, {@code zipFunction} is invoked at each cell with a one-element array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] {{5, 6}, {7, 8}});
     *
     * Matrix<String> joined = Matrices.zip(Arrays.asList(m1, m2),
     *     arr -> arr[0] + "-" + arr[1], Integer.class, String.class);
     * // joined.get(0, 0) equals "1-5", joined.get(1, 1) equals "4-8"
     * }</pre>
     *
     * @param <T> the element type of the input matrices
     * @param <R> the element type of the result matrix
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the function that takes an array of values (one from each matrix) and returns a result of type R, must not be {@code null} and must be thread-safe if execution is parallelized
     * @param inputElementType the exact runtime component type of the callback array; primitive scalar types will be auto-wrapped, must not be {@code null}
     *        or {@code void.class}, and must be assignable from every non-empty input matrix's runtime element type
     * @param targetElementType the class of the result element type; primitive scalar types will be auto-wrapped, must not be {@code null}
     *        or {@code void.class}
     * @return a newly allocated {@link Matrix} of type R containing the combined values, never {@code null}; it has the same shape as the inputs,
     *         including an explicit {@code 0 x N} shape
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction}, {@code inputElementType}, or {@code targetElementType} is {@code null}; if a non-empty input
     *         matrix's declared element type is not assignable to {@code inputElementType} after primitive scalar normalization; if
     *         {@code inputElementType} or {@code targetElementType} is {@code void.class}; or if allocating the callback array or result rows
     *         would exceed the JVM limit of 255 array dimensions
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if {@code zipFunction} stores a value incompatible with the callback array or returns a value not assignable
     *         to {@code targetElementType} after primitive scalar normalization
     * @see #zip(Collection, Throwables.Function, boolean, Class, Class)
     * @see #zip(Collection, Throwables.BinaryOperator, Class)
     */
    public static <T, R, E extends Exception> Matrix<R> zip(final Collection<? extends Matrix<? extends T>> coll,
            final Throwables.Function<? super T[], ? extends R, E> zipFunction, final Class<T> inputElementType, final Class<R> targetElementType)
            throws IllegalArgumentException, E, ArrayStoreException {
        return zip(coll, zipFunction, false, inputElementType, targetElementType);
    }

    /**
     * Combines multiple generic {@link Matrix} objects element-wise using a function that operates on arrays,
     * with control over intermediate array sharing.
     *
     * <p>This method combines an arbitrary number of matrices by applying a function that takes
     * an array of values (one from each matrix at each position) and produces a result. At each
     * position (i, j), an array containing [m1[i][j], m2[i][j], m3[i][j], ...] is passed to the
     * zip function.</p>
     *
     * <p>The {@code shareIntermediateArray} parameter controls memory optimization:</p>
     * <ul>
     * <li>{@code true} and sequential execution: Reuses the same intermediate array for all positions,
     *     reducing memory allocations but requiring the zip function to not retain references to the array</li>
     * <li>{@code false} or parallel execution: Creates a new array for each position, safer but uses more memory</li>
     * </ul>
     *
     * <p><b>&#9888;&#65039; Warning:</b> When {@code shareIntermediateArray} is {@code true}, the zip function must NOT
     * store references to the array, as it will be mutated for subsequent positions. Only use this
     * optimization if the function immediately processes and discards the array. The runtime component
     * type of the array passed to {@code zipFunction} is the resolved common element type of the input
     * matrices (which may be more specific than the static {@code T}), so the function should treat the
     * array as read-only: writing an element of an incompatible type into it would throw an
     * {@code ArrayStoreException}.</p>
     *
     * <p>All matrices in the collection must have identical dimensions. Execution is automatically
     * parallelized according to the current thread's {@link ParallelMode} ({@link #getParallelMode()}).
     * For empty matrices ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is
     * never invoked; for a single non-empty matrix, {@code zipFunction} is invoked at each cell with
     * a one-element array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] {{5, 6}, {7, 8}});
     * Matrix<Integer> m3 = Matrix.wrap(Integer.class, new Integer[][] {{9, 10}, {11, 12}});
     *
     * Matrix<Double> avg = Matrices.zip(Arrays.asList(m1, m2, m3),
     *     arr -> java.util.Arrays.stream(arr).mapToInt(i -> i).average().orElse(0.0), true, Double.class);
     * // avg.get(0, 0) == 5.0  ((1 + 5 + 9) / 3)
     *
     * Matrix<Integer> max = Matrices.zip(Arrays.asList(m1, m2, m3),
     *     arr -> java.util.Arrays.stream(arr).max(Integer::compare).orElse(0), false, Integer.class);
     * // max.get(1, 1) == 12
     *
     * Matrix<Integer> wrong = Matrix.wrap(Integer.class, new Integer[][] {{1, 2, 3}}); // different shape
     * Matrices.zip(Arrays.asList(m1, wrong), arr -> 0, false, Integer.class);   // throws IllegalArgumentException (shape mismatch)
     * Matrices.zip(Arrays.asList(m1, m2), arr -> 0, false, null);               // throws IllegalArgumentException (null type)
     * }</pre>
     *
     * @param <T> the element type of the input matrices
     * @param <R> the element type of the result matrix
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the function that takes an array of values (one from each matrix) and returns a result of type R, must not be {@code null} and must be thread-safe if execution is parallelized
     * @param shareIntermediateArray {@code true} to reuse the intermediate array (sequential execution only);
     *                               {@code false} to create new arrays for each position
     * @param targetElementType the class of the result element type; primitive scalar types will be auto-wrapped, must not be {@code null}
     *        or {@code void.class}
     * @return a new {@link Matrix} of type R containing the combined values, never {@code null}
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction} or {@code targetElementType} is {@code null}; if {@code targetElementType} is {@code void.class},
     *         or if adding two array dimensions to {@code targetElementType} would exceed the JVM limit of 255.
     * @throws SecurityException if a security manager denies access to type metadata while inferring the common runtime element type
     * @throws ClassCastException if the inferred callback-array type is incompatible with the array type accepted by {@code zipFunction}
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if {@code zipFunction} stores a value incompatible with the inferred callback array
     *         or returns a value not assignable to the normalized {@code targetElementType}
     * @see #zip(Collection, Throwables.Function, boolean, Class, Class)
     * @see #zip(Collection, Throwables.BinaryOperator, Class)
     * @deprecated the per-cell input array type is inferred from a runtime heuristic over the inputs; use
     *             {@link #zip(Collection, Throwables.Function, boolean, Class, Class)} and state it explicitly.
     */
    @Deprecated
    @SuppressWarnings("unchecked")
    public static <T, R, E extends Exception> Matrix<R> zip(final Collection<? extends Matrix<? extends T>> coll,
            final Throwables.Function<? super T[], ? extends R, E> zipFunction, final boolean shareIntermediateArray, final Class<R> targetElementType)
            throws IllegalArgumentException, SecurityException, ClassCastException, E, ArrayStoreException {
        checkShapeForZip(coll);
        N.checkArgNotNull(zipFunction, cs.zipFunction);
        N.checkArgNotNull(targetElementType, cs.targetElementType);
        final Class<R> normalizedTargetType = normalizeElementType(targetElementType);
        final Matrix<T>[] matrices = (Matrix<T>[]) snapshotSameShapeForZip(coll, (Matrix<?>[]) EMPTY_OBJECT_MATRICES);

        return zip(matrices, zipFunction, shareIntermediateArray, resolveCommonElementType(matrices), normalizedTargetType);
    }

    /**
     * Combines multiple generic {@link Matrix} objects element-wise using explicit callback-array and
     * result element types, with optional sequential callback-array reuse.
     *
     * <p>All matrices in {@code coll} must have identical dimensions. At each cell position {@code (i, j)},
     * {@code zipFunction} receives an array of exact runtime component type {@code inputElementType}
     * (after primitive scalar normalization) populated in collection iteration order:
     * {@code [m1[i][j], m2[i][j], m3[i][j], ...]}. Execution is automatically parallelized according to
     * the current thread's {@link ParallelMode} ({@link #getParallelMode()}). For empty-shape matrices
     * ({@code rowCount == 0} or {@code columnCount == 0}), {@code zipFunction} is never invoked; for a
     * single non-empty matrix, {@code zipFunction} is invoked at each cell with a one-element array.</p>
     *
     * <p>The {@code shareIntermediateArray} parameter controls memory optimization:</p>
     * <ul>
     * <li>{@code true} and sequential execution: Reuses the same intermediate array for all positions,
     *     reducing memory allocations but requiring {@code zipFunction} not to retain references to the array.</li>
     * <li>{@code false} or parallel execution: Allocates a distinct callback array for every cell.</li>
     * </ul>
     *
     * <p><b>&#9888;&#65039; Warning:</b> When {@code shareIntermediateArray} is {@code true}, {@code zipFunction}
     * must NOT store references to the array, as its contents are overwritten for subsequent positions. Only use
     * this optimization if the function immediately processes and discards the array.</p>
     *
     * <p><b>Usage Examples:</b></p>
     * <pre>{@code
     * Matrix<Integer> m1 = Matrix.wrap(Integer.class, new Integer[][] {{1, 2}, {3, 4}});
     * Matrix<Integer> m2 = Matrix.wrap(Integer.class, new Integer[][] {{5, 6}, {7, 8}});
     *
     * Matrix<Double> avg = Matrices.zip(Arrays.asList(m1, m2),
     *     arr -> (arr[0] + arr[1]) / 2.0, true, Integer.class, Double.class);
     * // avg.get(0, 0) == 3.0, avg.get(1, 1) == 6.0
     * }</pre>
     *
     * @param <T> the element type of the input matrices
     * @param <R> the element type of the result matrix
     * @param <E> the type of exception that the zip function might throw
     * @param coll the collection of same-shaped matrices to combine, must not be {@code null}, empty, or contain {@code null} elements
     * @param zipFunction the function that takes an array of values (one from each matrix in iteration order) and returns a result of type R, must not be {@code null} and must be thread-safe if execution is parallelized
     * @param shareIntermediateArray {@code true} to reuse the intermediate array (sequential execution only);
     *                               {@code false} to create new arrays for each position
     * @param inputElementType the exact runtime component type of the callback array; primitive scalar types will be auto-wrapped, must not be {@code null}
     *        or {@code void.class}, and must be assignable from every non-empty input matrix's runtime element type
     * @param targetElementType the class of the result element type; primitive scalar types will be auto-wrapped, must not be {@code null}
     *        or {@code void.class}
     * @return a newly allocated {@link Matrix} of type R containing the combined values, never {@code null}; it has the same shape as the inputs,
     *         including an explicit {@code 0 x N} shape
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, or contains {@code null} elements; if matrices have different
     *         shapes; if {@code zipFunction}, {@code inputElementType}, or {@code targetElementType} is {@code null}; if a non-empty input
     *         matrix's declared element type is not assignable to {@code inputElementType} after primitive scalar normalization; if
     *         {@code inputElementType} or {@code targetElementType} is {@code void.class}; or if allocating the callback array or result rows
     *         would exceed the JVM limit of 255 array dimensions
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if {@code zipFunction} stores a value incompatible with the callback array or returns a value not assignable
     *         to {@code targetElementType} after primitive scalar normalization
     * @see #zip(Collection, Throwables.Function, Class, Class)
     * @see #zip(Collection, Throwables.BinaryOperator, Class)
     */
    @SuppressWarnings("unchecked")
    public static <T, R, E extends Exception> Matrix<R> zip(final Collection<? extends Matrix<? extends T>> coll,
            final Throwables.Function<? super T[], ? extends R, E> zipFunction, final boolean shareIntermediateArray, final Class<T> inputElementType,
            final Class<R> targetElementType) throws IllegalArgumentException, E, ArrayStoreException {
        checkShapeForZip(coll);
        N.checkArgNotNull(zipFunction, cs.zipFunction);
        N.checkArgNotNull(inputElementType, cs.inputElementType);
        final Class<T> normalizedInputType = normalizeElementType(inputElementType);
        // The assignability check comes first: it names the offending input, which the dimension check cannot.
        checkCompatibleElementTypes(coll, normalizedInputType, "input element type");
        // Validate 1-D callback-array dimensionality without allocating a throwaway array before validating targetElementType
        // so a 255-D inputElementType is rejected in signature order even for empty matrices.
        if (normalizedInputType.isArray()) {
            int inputDims = 0;
            for (Class<?> type = normalizedInputType; type.isArray(); type = type.getComponentType()) {
                inputDims++;
            }
            if (inputDims + 1 > 255) {
                throw new IllegalArgumentException(AbstractMatrix.formatMsg(
                        "Input element type {} has too many array dimensions for a callback array (the JVM limit is 255)", normalizedInputType.getName()));
            }
        }
        N.checkArgNotNull(targetElementType, cs.targetElementType);
        final Class<R> normalizedTargetType = normalizeElementType(targetElementType);
        final Matrix<T>[] matrices = (Matrix<T>[]) snapshotSameShapeForZip(coll, (Matrix<?>[]) EMPTY_OBJECT_MATRICES);
        checkCompatibleElementTypes(matrices, normalizedInputType, "input element type");

        return zip(matrices, zipFunction, shareIntermediateArray, normalizedInputType, normalizedTargetType);
    }

    /**
     * Combines a validated snapshot of same-shaped generic matrices by passing a typed callback array per cell.
     *
     * @param <T> the element type of the input matrices
     * @param <R> the element type of the result matrix
     * @param <E> the type of exception that the zip function might throw
     * @param matrices the validated, non-empty, null-free, same-shaped matrix snapshot
     * @param zipFunction the non-{@code null} per-cell aggregation function
     * @param shareIntermediateArray whether sequential execution may reuse one callback array
     * @param normalizedInputType the non-{@code null}, normalized callback-array component type
     * @param normalizedTargetType the non-{@code null}, normalized result component type
     * @return a newly allocated {@link Matrix} containing the combined values
     * @throws IllegalArgumentException if allocating the callback array or result rows exceeds 255 dimensions
     * @throws E if {@code zipFunction} throws while processing a visited cell
     * @throws ArrayStoreException if {@code zipFunction} writes an incompatible value into the callback array or returns an incompatible result
     */
    @SuppressWarnings("unchecked")
    private static <T, R, E extends Exception> Matrix<R> zip(final Matrix<T>[] matrices, final Throwables.Function<? super T[], ? extends R, E> zipFunction,
            final boolean shareIntermediateArray, final Class<T> normalizedInputType, final Class<R> normalizedTargetType)
            throws IllegalArgumentException, E, ArrayStoreException {
        final int size = matrices.length;
        final int rowCount = matrices[0].rowCount;
        final int columnCount = matrices[0].columnCount;
        final R[][] result = newMatrixArray(rowCount, columnCount, normalizedTargetType);

        if (rowCount > 0 && columnCount > 0) {
            final boolean isObjectArray = normalizedInputType == Object.class;

            if (Matrices.shouldRunInParallel(matrices[0], saturatedMultiply(matrices[0].elementCount, size))) {
                // Parallel calls never share a callback array. Allocate Object[] directly when possible;
                // otherwise clone a single typed template array instead of reflective Array.newInstance per cell.
                final T[] intermediateArray = isObjectArray ? null : N.newArray(normalizedInputType, size);

                forEachBlockInParallel(rowCount, columnCount, Long.BYTES, size, (fromRow, toRow, fromCol, toCol) -> {
                    // Hoisting one row reference per input saves 1.5-3.5x on the per-cell gather, but only pays off when
                    // the band is wider than 1 column and stays bounded to MAX_HOISTED_FOLD_INPUTS per task.
                    if (toCol - fromCol > 1 && size <= MAX_HOISTED_FOLD_INPUTS) {
                        final T[][] rows = (T[][]) new Object[size][]; // T erases to Object, so this buffer accepts every input's row array

                        for (int i = fromRow; i < toRow; i++) {
                            for (int k = 0; k < size; k++) {
                                rows[k] = matrices[k].a[i];
                            }

                            final R[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                // concurrent calls never share a callback array
                                final T[] tmp = isObjectArray ? (T[]) new Object[size] : intermediateArray.clone();

                                for (int k = 0; k < size; k++) {
                                    tmp[k] = rows[k][j];
                                }

                                resultRow[j] = zipFunction.apply(tmp);
                            }
                        }
                    } else {
                        for (int i = fromRow; i < toRow; i++) {
                            final R[] resultRow = result[i];

                            for (int j = fromCol; j < toCol; j++) {
                                // concurrent calls never share a callback array
                                final T[] tmp = isObjectArray ? (T[]) new Object[size] : intermediateArray.clone();

                                for (int k = 0; k < size; k++) {
                                    tmp[k] = matrices[k].a[i][j];
                                }

                                resultRow[j] = zipFunction.apply(tmp);
                            }
                        }
                    }
                });
            } else {
                // Skip template allocation when unshared Object[] callback arrays can be allocated directly.
                final T[] intermediateArray = (!shareIntermediateArray && isObjectArray) ? null
                        : (isObjectArray ? (T[]) new Object[size] : N.newArray(normalizedInputType, size));

                if (columnCount > 1) {
                    // One reused buffer holds the current row of every input, so the inner loops index plain arrays. It needs no
                    // MAX_HOISTED_FOLD_INPUTS cap: a single buffer per call is no larger than the input snapshot, while reading
                    // matrices[k].a[i][j] per cell made sequential folds of more than 1024 inputs 2-3x slower.
                    final T[][] rows = (T[][]) new Object[size][]; // T erases to Object, so this buffer accepts every input's row array

                    for (int i = 0; i < rowCount; i++) {
                        for (int k = 0; k < size; k++) {
                            rows[k] = matrices[k].a[i];
                        }

                        final R[] resultRow = result[i];

                        for (int j = 0; j < columnCount; j++) {
                            final T[] tmp = shareIntermediateArray ? intermediateArray : (isObjectArray ? (T[]) new Object[size] : intermediateArray.clone());

                            for (int k = 0; k < size; k++) {
                                tmp[k] = rows[k][j];
                            }

                            resultRow[j] = zipFunction.apply(tmp);
                        }
                    }
                } else {
                    for (int i = 0; i < rowCount; i++) {
                        final R[] resultRow = result[i];

                        for (int j = 0; j < columnCount; j++) {
                            final T[] tmp = shareIntermediateArray ? intermediateArray : (isObjectArray ? (T[]) new Object[size] : intermediateArray.clone());

                            for (int k = 0; k < size; k++) {
                                tmp[k] = matrices[k].a[i][j];
                            }

                            resultRow[j] = zipFunction.apply(tmp);
                        }
                    }
                }
            }
        }

        return Matrix.newResult(result, normalizedTargetType, columnCount);
    }

    /**
     * Checks the runtime element types of zip inputs before allocating callback or result arrays.
     *
     * @param matrices the matrices to check; must not be {@code null}
     * @param expectedType the non-null, normalized element supertype
     * @param roleLabel the diagnostic label for {@code expectedType} (e.g. {@code "input element type"} or {@code "element type"})
     * @throws IllegalArgumentException if a matrix is {@code null}, or a non-empty matrix declares an element type that is not assignable to
     *         {@code expectedType}
     */
    private static void checkCompatibleElementTypes(final Iterable<? extends Matrix<?>> matrices, final Class<?> expectedType, final String roleLabel)
            throws IllegalArgumentException {
        int i = 0;

        for (final Matrix<?> matrix : matrices) {
            if (matrix == null) {
                throw new IllegalArgumentException(cs.coll + "[" + i + "] is null");
            }

            // An empty matrix contributes no value to a callback array, so its placeholder token
            // cannot cause an ArrayStoreException and need not constrain the requested input type.
            if (matrix.elementCount > 0 && !expectedType.isAssignableFrom(matrix.elementType)) {
                throw new IllegalArgumentException(cs.coll + "[" + i + "] declares element type " + matrix.elementType.getTypeName()
                        + ", which is not assignable to " + roleLabel + " " + expectedType.getTypeName());
            }

            i++;
        }
    }

    /**
     * Indexed-array counterpart of {@link #checkCompatibleElementTypes(Iterable, Class, String)} for snapshotted inputs.
     *
     * @param matrices the snapshotted matrices to check; must not be {@code null}
     * @param expectedType the non-null, normalized element supertype
     * @param roleLabel the diagnostic label for {@code expectedType} (e.g. {@code "input element type"} or {@code "element type"})
     * @throws IllegalArgumentException if a matrix is {@code null}, or a non-empty matrix declares an element type that is not assignable to
     *         {@code expectedType}
     */
    private static void checkCompatibleElementTypes(final Matrix<?>[] matrices, final Class<?> expectedType, final String roleLabel)
            throws IllegalArgumentException {
        for (int i = 0; i < matrices.length; i++) {
            final Matrix<?> matrix = matrices[i];

            if (matrix == null) {
                throw new IllegalArgumentException(cs.coll + "[" + i + "] is null");
            }

            // An empty matrix contributes no value to a callback array, so its placeholder token
            // cannot cause an ArrayStoreException and need not constrain the requested input type.
            if (matrix.elementCount > 0 && !expectedType.isAssignableFrom(matrix.elementType)) {
                throw new IllegalArgumentException(cs.coll + "[" + i + "] declares element type " + matrix.elementType.getTypeName()
                        + ", which is not assignable to " + roleLabel + " " + expectedType.getTypeName());
            }
        }
    }

    /**
     * Resolves a deterministically ranked assignable common reference type for the two input reference types.
     *
     * <p>A {@code null} argument is ignored ({@link Object} is returned when both are {@code null}), and
     * when either type is assignable from the other, that type is returned without ranking.</p>
     *
     * <p>Otherwise this search considers both superclasses and interfaces. It ranks candidates by total inheritance
     * distance, then by type category and public-method count, with specificity and name breaking remaining
     * ties. Because distance takes priority, the result need not be the most specific possible common type.
     * {@link Object} is returned when no candidate is selected.</p>
     *
     * <p>When both inputs are reference-array types, their component types are resolved
     * recursively and the common component is wrapped back into an array type. Preserving
     * that array dimension keeps the resolved runtime type compatible with array-valued
     * matrix elements.</p>
     *
     * @param left the first reference type, may be {@code null}
     * @param right the second reference type, may be {@code null}
     * @return the selected common assignable reference type, never {@code null}
     * @throws SecurityException if a security manager denies access to type metadata while inferring the common runtime element type
     */
    static Class<?> resolveCommonAssignableType(final Class<?> left, final Class<?> right) throws SecurityException {
        if (left == null) {
            return right == null ? Object.class : right;
        }

        if ((right == null) || left.isAssignableFrom(right)) {
            return left;
        }

        if (right.isAssignableFrom(left)) {
            return right;
        }

        if (left.isArray() && right.isArray() && !left.getComponentType().isPrimitive() && !right.getComponentType().isPrimitive()) {
            return resolveCommonAssignableType(left.getComponentType(), right.getComponentType()).arrayType();
        }

        final Map<Class<?>, Integer> leftDistances = collectTypeDistances(left);
        final Map<Class<?>, Integer> rightDistances = collectTypeDistances(right);
        final List<Class<?>> bestCandidates = new ArrayList<>();
        int bestDistance = Integer.MAX_VALUE;
        int bestPenalty = Integer.MAX_VALUE;
        int bestMethodCount = Integer.MIN_VALUE;

        for (final Map.Entry<Class<?>, Integer> entry : leftDistances.entrySet()) {
            final Class<?> candidate = entry.getKey();
            final Integer rightDistance = rightDistances.get(candidate);

            if (rightDistance == null || !candidate.isAssignableFrom(left) || !candidate.isAssignableFrom(right)) {
                continue;
            }

            final int totalDistance = entry.getValue() + rightDistance;
            if (totalDistance > bestDistance) {
                continue;
            }

            // Prune using a lower-bound penalty before calling candidate.getMethods(), which clones the public method array.
            final int minPenalty = candidate == Object.class ? 3 : (candidate.isInterface() ? 1 : 0);
            if (totalDistance == bestDistance && minPenalty > bestPenalty) {
                continue;
            }

            // Object.class has unique penalty 3, so its method count is never used to break ties.
            final int methodCount = candidate == Object.class ? 0 : candidate.getMethods().length;
            final int typePenalty = commonTypePenalty(candidate, methodCount);
            final boolean betterRank = totalDistance < bestDistance || (totalDistance == bestDistance && typePenalty < bestPenalty)
                    || (totalDistance == bestDistance && typePenalty == bestPenalty && methodCount > bestMethodCount);

            if (betterRank) {
                bestCandidates.clear();
                bestCandidates.add(candidate);
                bestDistance = totalDistance;
                bestPenalty = typePenalty;
                bestMethodCount = methodCount;
            } else if (totalDistance == bestDistance && typePenalty == bestPenalty && methodCount == bestMethodCount) {
                bestCandidates.add(candidate);
            }
        }

        return selectMostSpecificCommonType(bestCandidates);
    }

    /**
     * Resolves a deterministically ranked common element type shared by all the given matrices.
     *
     * <p>An element type that is assignable from every other matrix element type is returned directly.
     * Otherwise this method ranks the types that are assignable from every original matrix element
     * type using the distance-first ranking described by {@link #resolveCommonAssignableType(Class, Class)}.
     * Considering all inputs together keeps the result independent of matrix order. The result need not be
     * the most specific possible common type; {@link Object} is returned when no candidate is selected. Empty matrices
     * participate because their declared runtime element type still constrains the component type
     * of the resulting backing array. When every input element type is a reference-array
     * type, component types are resolved recursively and the common component is wrapped back into
     * an array type, preserving the element-array dimensionality.</p>
     *
     * @param <T> the static element type of the matrices
     * @param matrices the matrices whose element types are reconciled; must not be {@code null}, empty, or contain {@code null} elements
     * @return the selected type assignable from every matrix's element type, never {@code null}
     * @throws IllegalArgumentException if {@code matrices} is {@code null} or contains a {@code null} matrix
     * @throws ArrayIndexOutOfBoundsException if {@code matrices} is empty, leaving no first element type to reconcile
     * @throws SecurityException if a security manager denies access to type metadata while inferring the common runtime element type
     * @see #resolveCommonAssignableType(Class, Class)
     */
    @SuppressWarnings("unchecked")
    static <T> Class<T> resolveCommonElementType(final Matrix<T>[] matrices)
            throws IllegalArgumentException, ArrayIndexOutOfBoundsException, SecurityException {
        N.checkArgNotNull(matrices, cs.matrices);

        // Indexing matrices[0] first preserves ArrayIndexOutOfBoundsException on empty input.
        final Matrix<T> first = matrices[0];
        if (first == null) {
            N.checkArgNotNull(first, cs.matrices + "[0]");
        }

        // Fast-path homogeneous element types in a single O(N) pass with zero allocations; only collect
        // distinct types into a set if a differing element type is encountered.
        final Class<?> firstType = first.elementType;
        Set<Class<?>> distinctTypes = null;

        for (int i = 1; i < matrices.length; i++) {
            final Matrix<T> matrix = matrices[i];
            if (matrix == null) {
                N.checkArgNotNull(matrix, cs.matrices + "[" + i + "]");
            }

            final Class<?> type = matrix.elementType;

            if (distinctTypes == null) {
                if (type != firstType) {
                    distinctTypes = new LinkedHashSet<>();
                    distinctTypes.add(firstType);
                    distinctTypes.add(type);
                }
            } else {
                distinctTypes.add(type);
            }
        }

        if (distinctTypes == null) {
            return (Class<T>) firstType;
        }

        return (Class<T>) resolveCommonType(distinctTypes.toArray(new Class<?>[0]));
    }

    /**
     * Selects a deterministic common reference type assignable from every supplied type. Reference
     * array dimensions are preserved when all inputs are reference-array types.
     *
     * @param types the non-empty array of non-{@code null} reference types to reconcile
     * @return a common assignable type, or {@link Object} when no more specific type is selected
     * @throws ArrayIndexOutOfBoundsException if {@code types} is empty, leaving no first type for the candidate search
     * @throws SecurityException if a security manager denies access to type metadata while inferring the common runtime element type
     */
    private static Class<?> resolveCommonType(final Class<?>[] types) throws ArrayIndexOutOfBoundsException, SecurityException {
        // An input type assignable from every other input is the most specific common type, exactly as the
        // two-type resolveCommonAssignableType returns it. Because Class.isAssignableFrom is antisymmetric
        // and transitive on reference types, at most one distinct type can be assignable from all others.
        // Pass 1 keeps superCandidate whenever !superCandidate.isAssignableFrom(type): if a global supertype
        // M exists, any earlier C != M fails C.isAssignableFrom(M) by antisymmetry, so superCandidate becomes
        // M upon visiting M and never changes afterward. Pass 2 verifies M against every input in O(N) total.
        Class<?> superCandidate = types[0];

        for (int i = 1; i < types.length; i++) {
            final Class<?> type = types[i];

            if (!superCandidate.isAssignableFrom(type)) {
                superCandidate = type;
            }
        }

        boolean isCommonSupertype = true;

        for (final Class<?> type : types) {
            if (!superCandidate.isAssignableFrom(type)) {
                isCommonSupertype = false;
                break;
            }
        }

        if (isCommonSupertype) {
            return superCandidate;
        }

        boolean allReferenceArrays = true;

        for (final Class<?> type : types) {
            if (!type.isArray() || type.getComponentType().isPrimitive()) {
                allReferenceArrays = false;
                break;
            }
        }

        if (allReferenceArrays) {
            final Class<?>[] componentTypes = new Class<?>[types.length];

            for (int i = 0; i < types.length; i++) {
                componentTypes[i] = types[i].getComponentType();
            }

            return resolveCommonType(componentTypes).arrayType();
        }

        // Not presized: the map holds one entry per DISTINCT type, often two or three however many matrices there are.
        final Map<Class<?>, Map<Class<?>, Integer>> distancesByType = new LinkedHashMap<>();

        for (final Class<?> type : types) {
            distancesByType.computeIfAbsent(type, Matrices::collectTypeDistances);
        }

        final Map<Class<?>, Integer> candidates = distancesByType.get(types[0]);
        final List<Class<?>> bestCandidates = new ArrayList<>();
        long bestDistance = Long.MAX_VALUE;
        int bestPenalty = Integer.MAX_VALUE;
        int bestMethodCount = Integer.MIN_VALUE;

        for (final Class<?> candidate : candidates.keySet()) {
            long totalDistance = 0;
            boolean commonToAll = true;

            // Sum over distinct input types rather than raw occurrences so duplicate element types do not skew distance weights.
            for (final Map<Class<?>, Integer> distances : distancesByType.values()) {
                final Integer distance = distances.get(candidate);

                if (distance == null) {
                    commonToAll = false;
                    break;
                }

                totalDistance += distance;
            }

            if (!commonToAll || totalDistance > bestDistance) {
                continue;
            }

            // Prune using a lower-bound penalty before calling candidate.getMethods(), which clones the public method array.
            final int minPenalty = candidate == Object.class ? 3 : (candidate.isInterface() ? 1 : 0);
            if (totalDistance == bestDistance && minPenalty > bestPenalty) {
                continue;
            }

            // Object.class has unique penalty 3, so its method count is never used to break ties.
            final int methodCount = candidate == Object.class ? 0 : candidate.getMethods().length;
            final int typePenalty = commonTypePenalty(candidate, methodCount);
            final boolean betterRank = totalDistance < bestDistance || (totalDistance == bestDistance && typePenalty < bestPenalty)
                    || (totalDistance == bestDistance && typePenalty == bestPenalty && methodCount > bestMethodCount);

            if (betterRank) {
                bestCandidates.clear();
                bestCandidates.add(candidate);
                bestDistance = totalDistance;
                bestPenalty = typePenalty;
                bestMethodCount = methodCount;
            } else if (totalDistance == bestDistance && typePenalty == bestPenalty && methodCount == bestMethodCount) {
                bestCandidates.add(candidate);
            }
        }

        return selectMostSpecificCommonType(bestCandidates);
    }

    /**
     * Selects a stable most-specific type from candidates that have the same primary rank.
     * Strict supertypes are discarded before lexicographic comparison so the result cannot
     * depend on the order in which a type graph was traversed.
     *
     * @param candidates the equally ranked common types
     * @return the selected common type, or {@link Object} when the list is empty
     */
    private static Class<?> selectMostSpecificCommonType(final List<Class<?>> candidates) {
        final int size = candidates.size();

        if (size == 0) {
            return Object.class;
        }

        if (size == 1) {
            return candidates.get(0);
        }

        Class<?> best = null;

        outer: for (final Class<?> candidate : candidates) {
            for (final Class<?> other : candidates) {
                if (candidate != other && candidate.isAssignableFrom(other) && !other.isAssignableFrom(candidate)) {
                    continue outer;
                }
            }

            if (best == null || candidate.getName().compareTo(best.getName()) < 0) {
                best = candidate;
            }
        }

        return best == null ? Object.class : best;
    }

    /**
     * Returns each class or interface reachable from {@code startType} through superclass and
     * superinterface relationships, together with its minimum edge distance from {@code startType}.
     * The returned map includes {@code startType} at distance zero.
     *
     * @param startType the non-{@code null} type from which distances are measured
     * @return the reachable types and their minimum non-negative distances
     */
    private static Map<Class<?>, Integer> collectTypeDistances(final Class<?> startType) {
        final Map<Class<?>, Integer> distances = new LinkedHashMap<>();
        final Deque<Class<?>> queue = new ArrayDeque<>();
        distances.put(startType, 0);
        queue.add(startType);

        while (!queue.isEmpty()) {
            final Class<?> current = queue.removeFirst();
            final int nextDistance = distances.get(current) + 1;

            final Class<?> superClass = current.getSuperclass();

            if (superClass != null && distances.putIfAbsent(superClass, nextDistance) == null) {
                queue.addLast(superClass);
            }

            for (final Class<?> intf : current.getInterfaces()) {
                if (distances.putIfAbsent(intf, nextDistance) == null) {
                    queue.addLast(intf);
                }
            }
        }

        return distances;
    }

    /**
     * Returns the preference penalty used when equally distant common types are compared. Classes
     * (other than {@link Object}) are preferred to behavioral interfaces, which are preferred to
     * marker interfaces and {@link Object}.
     *
     * @param type the non-{@code null} candidate type
     * @param methodCount the precomputed number of public methods on {@code type}
     * @return the candidate's non-negative preference penalty; lower values are preferred
     */
    private static int commonTypePenalty(final Class<?> type, final int methodCount) {
        if (type == Object.class) {
            return 3;
        }

        if (type.isInterface()) {
            return methodCount == 0 ? 2 : 1;
        }

        return 0;
    }

    /** Shared empty array template used when snapshotting {@link ByteMatrix} collections. */
    private static final ByteMatrix[] EMPTY_BYTE_MATRICES = new ByteMatrix[0];

    /** Shared empty array template used when snapshotting {@link IntMatrix} collections. */
    private static final IntMatrix[] EMPTY_INT_MATRICES = new IntMatrix[0];

    /** Shared empty array template used when snapshotting {@link LongMatrix} collections. */
    private static final LongMatrix[] EMPTY_LONG_MATRICES = new LongMatrix[0];

    /** Shared empty array template used when snapshotting {@link DoubleMatrix} collections. */
    private static final DoubleMatrix[] EMPTY_DOUBLE_MATRICES = new DoubleMatrix[0];

    /** Shared empty array template used when snapshotting generic {@link Matrix} collections. */
    @SuppressWarnings("rawtypes")
    private static final Matrix[] EMPTY_OBJECT_MATRICES = new Matrix[0];

    /** Shared empty array template used when snapshotting {@link AbstractMatrix} collections. */
    private static final AbstractMatrix<?, ?, ?, ?, ?>[] EMPTY_ABSTRACT_MATRICES = new AbstractMatrix<?, ?, ?, ?, ?>[0];

    /**
     * Verifies that two matrices are non-{@code null} and have identical dimensions.
     *
     * @param a the first matrix; must not be {@code null}
     * @param b the second matrix; must not be {@code null}
     * @throws IllegalArgumentException if either matrix is {@code null} or their dimensions differ
     */
    private static void checkShapeForZip(final AbstractMatrix<?, ?, ?, ?, ?> a, final AbstractMatrix<?, ?, ?, ?, ?> b) throws IllegalArgumentException {
        if (!isSameShape(a, b)) {
            throw new IllegalArgumentException(AbstractMatrix.formatMsg("Cannot zip matrices with different shapes: first is {}x{} but second is {}x{}",
                    a.rowCount, a.columnCount, b.rowCount, b.columnCount));
        }
    }

    /**
     * Verifies that the third matrix of a ternary zip is non-{@code null} and has the same dimensions
     * as the first. The second matrix is verified separately by {@link #checkShapeForZip(AbstractMatrix, AbstractMatrix)}
     * so that each argument is validated in signature order.
     *
     * @param a the first matrix; must not be {@code null}
     * @param c the third matrix; must not be {@code null}
     * @throws IllegalArgumentException if either matrix is {@code null} or their dimensions differ
     */
    private static void checkThirdShapeForZip(final AbstractMatrix<?, ?, ?, ?, ?> a, final AbstractMatrix<?, ?, ?, ?, ?> c) throws IllegalArgumentException {
        N.checkArgNotNull(a, cs.a);
        N.checkArgNotNull(c, cs.c);

        if (a.rowCount != c.rowCount || a.columnCount != c.columnCount) {
            throw new IllegalArgumentException(AbstractMatrix.formatMsg("Cannot zip matrices with different shapes: first is {}x{} but third is {}x{}",
                    a.rowCount, a.columnCount, c.rowCount, c.columnCount));
        }
    }

    /**
     * Validates that {@code coll} is non-{@code null}, non-empty, contains no {@code null} elements,
     * and that every matrix has the same shape as the first, in a single pass without allocating a
     * snapshot array.
     *
     * <p>Every element is checked for {@code null} before any shape mismatch is thrown, so a later
     * {@code null} element is always reported in preference to an earlier shape mismatch.
     * {@link #snapshotSameShapeForZip(Collection, AbstractMatrix[])} runs the same fused validation
     * on its snapshot.</p>
     *
     * @param coll the matrix collection to validate
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, contains a {@code null} element, or contains matrices of
     *         different shapes
     */
    private static void checkShapeForZip(final Collection<? extends AbstractMatrix<?, ?, ?, ?, ?>> coll) throws IllegalArgumentException {
        N.checkArgNotNull(coll, cs.coll);

        final Iterator<? extends AbstractMatrix<?, ?, ?, ?, ?>> iterator = coll.iterator();

        if (!iterator.hasNext()) {
            throw new IllegalArgumentException("'" + cs.coll + "' cannot be null or empty");
        }

        final AbstractMatrix<?, ?, ?, ?, ?> first = iterator.next();

        if (first == null) {
            throw new IllegalArgumentException(cs.coll + "[0] is null");
        }

        final int rowCount = first.rowCount;
        final int columnCount = first.columnCount;
        int mismatchIdx = -1;
        int mismatchRowCount = 0;
        int mismatchColumnCount = 0;
        int idx = 1;

        // Fuse null and shape checks into a single pass while deferring any shape-mismatch throw until
        // every element has been checked for null, preserving null-before-shape-mismatch precedence.
        while (iterator.hasNext()) {
            final AbstractMatrix<?, ?, ?, ?, ?> current = iterator.next();

            if (current == null) {
                throw new IllegalArgumentException(cs.coll + "[" + idx + "] is null");
            }

            if (mismatchIdx < 0 && (current.rowCount != rowCount || current.columnCount != columnCount)) {
                mismatchIdx = idx;
                mismatchRowCount = current.rowCount;
                mismatchColumnCount = current.columnCount;
            }

            idx++;
        }

        if (mismatchIdx >= 0) {
            throw new IllegalArgumentException(AbstractMatrix.formatMsg("Cannot zip matrices with different shapes: {}[0] is {}x{} but {}[{}] is {}x{}",
                    cs.coll, rowCount, columnCount, cs.coll, mismatchIdx, mismatchRowCount, mismatchColumnCount));
        }
    }

    /**
     * Snapshots a matrix collection once, verifying in a single indexed pass that it is non-{@code null},
     * non-empty, contains no {@code null} elements, and that every matrix has the same shape as the first.
     *
     * @param <M> the concrete matrix type
     * @param coll the matrix collection to snapshot and validate
     * @param emptyArray a zero-length typed array matching {@code M[]}
     * @return the validated non-empty snapshot array
     * @throws IllegalArgumentException if {@code coll} is {@code null}, empty, contains a {@code null} element, or contains matrices of
     *         different shapes
     */
    private static <M extends AbstractMatrix<?, ?, ?, ?, ?>> M[] snapshotSameShapeForZip(final Collection<? extends M> coll, final M[] emptyArray)
            throws IllegalArgumentException {
        N.checkArgNotNull(coll, cs.coll);
        final M[] matrices = coll.toArray(emptyArray);

        if (matrices.length == 0) {
            throw new IllegalArgumentException("'" + cs.coll + "' cannot be null or empty");
        }

        final M first = matrices[0];

        if (first == null) {
            throw new IllegalArgumentException(cs.coll + "[0] is null");
        }

        final int rowCount = first.rowCount;
        final int columnCount = first.columnCount;
        int mismatchIdx = -1;
        int mismatchRowCount = 0;
        int mismatchColumnCount = 0;

        for (int i = 1; i < matrices.length; i++) {
            final M current = matrices[i];

            if (current == null) {
                throw new IllegalArgumentException(cs.coll + "[" + i + "] is null");
            }

            if (mismatchIdx < 0 && (current.rowCount != rowCount || current.columnCount != columnCount)) {
                mismatchIdx = i;
                mismatchRowCount = current.rowCount;
                mismatchColumnCount = current.columnCount;
            }
        }

        if (mismatchIdx >= 0) {
            throw new IllegalArgumentException(AbstractMatrix.formatMsg("Cannot zip matrices with different shapes: {}[0] is {}x{} but {}[{}] is {}x{}",
                    cs.coll, rowCount, columnCount, cs.coll, mismatchIdx, mismatchRowCount, mismatchColumnCount));
        }

        return matrices;
    }

    /**
     * Snapshots a matrix collection once, verifying that it is non-{@code null}, non-empty,
     * and contains no {@code null} elements.
     *
     * @param <M> the concrete matrix type
     * @param matrices the collection to snapshot and validate
     * @param argName the caller's parameter name, reported if validation fails
     * @return the validated non-empty snapshot array
     * @throws IllegalArgumentException if {@code matrices} is {@code null}, empty, or contains a {@code null} element
     */
    @SuppressWarnings("unchecked")
    private static <M extends AbstractMatrix<?, ?, ?, ?, M>> M[] snapshotNonEmptyMatrices(final Collection<? extends M> matrices, final String argName)
            throws IllegalArgumentException {
        N.checkArgNotEmpty(matrices, argName);
        final AbstractMatrix<?, ?, ?, ?, ?>[] snapshot = matrices.toArray(EMPTY_ABSTRACT_MATRICES);

        if (snapshot.length == 0) {
            throw new IllegalArgumentException("'" + argName + "' cannot be null or empty");
        }

        for (int i = 0; i < snapshot.length; i++) {
            if (snapshot[i] == null) {
                throw new IllegalArgumentException(argName + "[" + i + "] is null");
            }
        }

        return (M[]) snapshot;
    }
}
