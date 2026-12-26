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

/**
 * Thread-local parallelization policy consulted by {@link Matrices} when automatic matrix operations
 * decide whether to execute in parallel.
 *
 * <p>The active value for the current thread is set through
 * {@link Matrices#setParallelMode(ParallelMode)}, retrieved through {@link Matrices#getParallelMode()},
 * and consulted by helpers such as {@link Matrices#shouldRunInParallel(AbstractMatrix, long)}. The three
 * available policies trade off explicit control against automatic heuristics:</p>
 * <ul>
 *   <li>{@link #FORCE_ON} requests parallel execution irrespective of operation size when the required
 *       runtime support is present.</li>
 *   <li>{@link #FORCE_OFF} keeps automatic operations that consult this policy sequential. This is the
 *       default for every thread.</li>
 *   <li>{@link #AUTO} combines runtime support with the operation's work-count threshold.</li>
 * </ul>
 *
 * <p>Overloads with an explicit {@code inParallel} argument use it independently of this policy.
 * Passing {@code false} selects sequential execution even under {@link #FORCE_ON}.
 * For {@link Matrices#mapIndices(int, int, com.landawn.abacus.util.Throwables.IntBiFunction, boolean) mapIndices}
 * and {@link Matrices#mapIndicesToInt(int, int, com.landawn.abacus.util.Throwables.IntBinaryOperator, boolean) mapIndicesToInt},
 * passing {@code true} requests a parallel stream for downstream operations. Source mapper
 * calls may move between threads but do not overlap. A terminal {@code count()} can skip
 * the mapper entirely.</p>
 *
 * <p>The mode is local to the current thread. A callback running on a worker thread uses that
 * worker's own setting for nested matrix operations. A callback running on the caller uses
 * the caller's setting. To give every invocation the same policy for nested operations,
 * apply the desired mode inside the callback.</p>
 *
 * <p>The calling thread waits for the workers of a parallel operation. If it is interrupted before or during that wait, the
 * operation can throw {@link com.landawn.abacus.exception.UncheckedInterruptedException} once its running tasks
 * have finished, with the interrupt status of the thread set. An in-place operation may then have changed only some
 * cells. Sequential execution does not check the interrupt status.</p>
 *
 * <p>On pooled or otherwise reused threads, prefer
 * {@link Matrices#runWithParallelMode(ParallelMode, com.landawn.abacus.util.Throwables.Runnable)} or
 * {@link Matrices#callWithParallelMode(ParallelMode, com.landawn.abacus.util.Throwables.Supplier)}
 * to restore the previous setting when the action completes, including when it throws.</p>
 *
 * <pre>{@code
 * IntMatrix data = IntMatrix.wrap(new int[] { 2, 4, 6 });
 * IntMatrix doubled = Matrices.callWithParallelMode(ParallelMode.AUTO, () -> data.add(data));
 * }</pre>
 *
 * @see Matrices#setParallelMode(ParallelMode)
 * @see Matrices#getParallelMode()
 * @see Matrices#shouldRunInParallel(AbstractMatrix, long)
 * @see Matrices#runWithParallelMode(ParallelMode, com.landawn.abacus.util.Throwables.Runnable)
 * @see Matrices#callWithParallelMode(ParallelMode, com.landawn.abacus.util.Throwables.Supplier)
 */
public enum ParallelMode {
    /**
     * Requests parallel execution for automatic operations on the current thread regardless of operation
     * size, provided the runtime supports it.
     *
     * <p>This mode bypasses only the work-count threshold used by {@link #AUTO}, so even small matrices may
     * be processed in parallel when otherwise eligible. It is most useful when the per-element work is
     * expensive enough that the fixed overhead of parallel dispatch is worthwhile at small element counts.
     * Work can still run entirely on the calling thread, for example when there is only one block
     * or the JVM has only one available processor. A positive scheduling decision from
     * {@link Matrices#shouldRunInParallel(long)} makes no guarantee of a thread switch or of
     * any callback at all for an empty region.</p>
     */
    FORCE_ON,

    /**
     * Selects sequential execution for automatic operations that consult the current thread's policy.
     *
     * <p>This is the default mode for every thread. Use it to keep those operations on the calling thread and
     * retain their documented sequential visitation order, for example when running inside a context that already
     * manages its own parallelism or when debugging. Explicit overloads with an {@code inParallel} argument remain
     * controlled by that argument.</p>
     */
    FORCE_OFF,

    /**
     * Uses parallel execution for automatic operations on the current thread only when the runtime supports
     * it and the operation-specific work count meets the threshold checked by
     * {@link Matrices#shouldRunInParallel(AbstractMatrix, long)}.
     *
     * <p>The threshold is 8192 work units. The work count can differ from the number of
     * output cells. For example, an element-wise callback can count each cell as one
     * work unit, while a primitive addition counts groups of 16 cells. A collection fold may count
     * every input cell. An integral outer product can skip entire rows for zero left factors,
     * so it may estimate work from a sample of the left column. These estimates affect scheduling
     * only. Every thread starts at {@link #FORCE_OFF}.</p>
     */
    AUTO
}
