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

/**
 * Mutable, rectangular, array-backed matrices for Java primitive and reference values.
 *
 * <h2>Matrix types</h2>
 *
 * <p>{@link com.landawn.abacus.matrix.Matrix} stores reference values. The primitive-specialized
 * implementations are {@link com.landawn.abacus.matrix.BooleanMatrix},
 * {@link com.landawn.abacus.matrix.ByteMatrix}, {@link com.landawn.abacus.matrix.CharMatrix},
 * {@link com.landawn.abacus.matrix.ShortMatrix}, {@link com.landawn.abacus.matrix.IntMatrix},
 * {@link com.landawn.abacus.matrix.LongMatrix}, {@link com.landawn.abacus.matrix.FloatMatrix}, and
 * {@link com.landawn.abacus.matrix.DoubleMatrix}. They share shape, traversal, transformation, and
 * rendering behavior through {@link com.landawn.abacus.matrix.AbstractMatrix}. Static operations that
 * combine matrices or control execution policy are provided by {@link com.landawn.abacus.matrix.Matrices}.</p>
 *
 * <p>All concrete types support element access, row and column access, copying, resizing, reshaping,
 * transposition, rotation, repetition, stacking, mapping, zipping, and row-major and column-major
 * traversal. Every primitive specialization supports boxing via {@code boxed()} and unboxing via static
 * {@code unbox(Matrix)}. {@link com.landawn.abacus.matrix.BooleanMatrix} provides boolean operations and reductions and
 * converts to an {@link com.landawn.abacus.matrix.IntMatrix} of {@code 0} and {@code 1} values through
 * {@code toIntMatrix()}.</p>
 *
 * <h2>Choosing an arithmetic operation</h2>
 *
 * <p>For numeric and character matrices, {@code add} and {@code subtract} combine cells at the
 * same coordinates. {@code matrixMultiply} takes the dot product of each left row and right column.
 * To multiply corresponding cells, use {@code zipWith}. Ordinary arithmetic returns the operand
 * type, so integral results can wrap. For example, adding one to {@code Byte.MAX_VALUE} yields
 * {@code Byte.MIN_VALUE} with {@code add}, yields {@code 128} with {@code addWidened}, and
 * throws {@link ArithmeticException} with {@code addExact}.</p>
 *
 * <table>
 * <caption>Arithmetic alternatives by operand type</caption>
 * <thead><tr><th>Operands</th><th>{@code addWidened} and {@code subtractWidened}</th>
 * <th>{@code matrixMultiplyWidened}</th><th>{@code addExact}, {@code subtractExact}, {@code matrixMultiplyExact}</th></tr></thead>
 * <tbody>
 * <tr><td>{@code ByteMatrix}, {@code CharMatrix}, {@code ShortMatrix}</td><td>{@code IntMatrix}</td><td>{@code LongMatrix}</td><td>Operand type</td></tr>
 * <tr><td>{@code IntMatrix}</td><td>{@code LongMatrix}</td><td>{@code LongMatrix}</td><td>{@code IntMatrix}</td></tr>
 * <tr><td>{@code LongMatrix}</td><td>Unavailable</td><td>Unavailable</td><td>{@code LongMatrix}</td></tr>
 * <tr><td>{@code FloatMatrix}</td><td>{@code DoubleMatrix}</td><td>{@code DoubleMatrix}</td><td>Unavailable</td></tr>
 * <tr><td>{@code DoubleMatrix}</td><td>Unavailable</td><td>Unavailable</td><td>Unavailable</td></tr>
 * </tbody>
 * </table>
 *
 * <p>Exact products check each completed dot product. Intermediate terms may exceed the result
 * type's range and cancel. A widened {@code int} product can still overflow a {@code long} during
 * summation. Use {@link com.landawn.abacus.matrix.IntMatrix#matrixMultiplyWidenedExact(IntMatrix)}
 * for a checked {@code long} result. Floating-point products accumulate terms in ascending inner-index
 * order even during parallel execution, including zero terms that can produce {@code NaN}.</p>
 *
 * <p>Product dimensions follow the same rule for empty operands. Multiplying an {@code M x 0}
 * matrix by a {@code 0 x N} matrix gives an {@code M x N} matrix of zeros, since every dot
 * product has zero terms. The two inner dimensions must match even if the result has no cells.</p>
 *
 * <h2>Shape and indexing</h2>
 *
 * <p>A matrix is backed by a rectangular two-dimensional array. Every row is non-{@code null} and has
 * the same length. Rows and columns use zero-based indexes. Parameters named {@code fromRowIndex},
 * {@code toRowIndex}, {@code fromColumnIndex}, and {@code toColumnIndex} describe half-open ranges; the
 * {@code from} index is included and the {@code to} index is excluded.</p>
 *
 * <p>All three empty shapes have zero cells, but their dimensions still matter. A matrix carries its
 * logical width separately because a Java array with zero rows cannot encode a column count.</p>
 *
 * <table>
 * <caption>Empty shapes for positive {@code N}</caption>
 * <thead><tr><th>Shape</th><th>Transpose</th><th>Row streams</th><th>Column streams</th><th>{@code mutateViaFlatArray} calls</th></tr></thead>
 * <tbody>
 * <tr><td>{@code 0 x 0}</td><td>{@code 0 x 0}</td><td>None</td><td>None</td><td>None</td></tr>
 * <tr><td>{@code 0 x N}</td><td>{@code N x 0}</td><td>None</td><td>N empty streams</td><td>None</td></tr>
 * <tr><td>{@code N x 0}</td><td>{@code 0 x N}</td><td>N empty streams</td><td>None</td><td>One, with an empty array</td></tr>
 * </tbody>
 * </table>
 *
 * <p>Conversions between matrix types and element-wise maps preserve both dimensions. An empty row slice keeps the original
 * width. Primitive operations returning a {@code 0 x 0} result use the result type's shared empty instance.
 * Copies and shape transformations of a reference matrix preserve its runtime element type.
 * Explicitly typed maps and conversions use their requested result type even when empty.
 * The factories {@link com.landawn.abacus.matrix.Matrix#empty()}, {@code Matrix.empty(Object.class)}
 * and {@code Matrix.empty(Object.class, 0)} share a {@code Matrix<Object>} instance.
 * Stacking that instance alone through a collection overload without a target type returns
 * it unchanged. Supplying a target type always creates a new reference matrix.</p>
 *
 * <p>Because a bare {@code T[][]} loses this information, a zero-row array obtained from
 * {@link com.landawn.abacus.matrix.Matrices#newMatrixArray(int, int, Class)} or from
 * {@link com.landawn.abacus.matrix.AbstractMatrix#unsafeBackingArray()} must be paired with the column
 * count by the caller. The {@code wrap(...)} and {@code copyOf(...)} factories therefore report
 * {@code 0 x 0} for a zero-row input. Use {@link com.landawn.abacus.matrix.Matrix#empty(Class, int)}
 * for a {@code 0 x N} reference matrix or, for example, {@code IntMatrix.empty().resize(0, n)}
 * for a primitive matrix.</p>
 *
 * <h2>Storage ownership and mutation</h2>
 *
 * <p>Public constructors take a private snapshot of the <i>outer</i> array and validate its rows,
 * while sharing the row arrays themselves. Writing a cell through the caller's row is therefore visible through
 * the matrix and vice versa, but replacing a whole row in either outer array is not.
 * {@link com.landawn.abacus.matrix.Matrix#wrap(Class, Object[][])} does the same, as do the primitive
 * {@code wrap(...)} factories when the input has at least one row. A primitive {@code wrap(...)} factory
 * canonicalizes a zero-row input to its shared {@code 0 x 0} singleton instead of allocating a new matrix
 * instance. Primitive {@code copyOf(...)} factories do the same for zero-row inputs and copy
 * every row of non-empty inputs. {@link com.landawn.abacus.matrix.Matrix#copyOf(Class, Object[][])} always creates an
 * independent outer array and independently copies every row, including a new outer array for a zero-row input.
 * Use {@code copyOf(...)} to copy an input array or {@link com.landawn.abacus.matrix.AbstractMatrix#copy()} to copy a matrix. For reference matrices,
 * these operations copy the array structure but share the referenced element objects.</p>
 *
 * <p>Choose a reference matrix's runtime type according to the values you intend to write.
 * For example, {@code Matrix.wrap(Number.class, rows)} requires each row to be a
 * {@code Number[]}, with exactly that runtime type. If the rows are {@code Integer[]} and
 * {@code Double[]}, use {@code Matrix.copyOf(Number.class, rows)} to obtain independent
 * rows that can store either kind of number. A primitive scalar token such as {@code int.class}
 * selects the wrapper type {@code Integer.class}. An array token such as {@code int[].class}
 * describes one array-valued cell.</p>
 *
 * <p>Equality and hashing compare array-valued cells by content, including nested primitive arrays.
 * For cyclic arrays, the contents must match and corresponding back references must reach
 * the same nesting level within each cell.
 * Equality, hashing and rendering walk nested reference arrays without recursion. Rendering displays
 * a reference to an enclosing array as {@code [...]}. A shared sibling array appears in full each time.
 * Modifying a cell or a mutable value it references can change the hash code, so avoid such changes
 * while a matrix is a key in a hash table.</p>
 *
 * <p>For multi-line text, {@link com.landawn.abacus.matrix.AbstractMatrix#appendTo(Appendable)}
 * separates rows with line feeds and leaves the last row unterminated.
 * {@link com.landawn.abacus.matrix.AbstractMatrix#println()} also writes a final platform line
 * separator. Both expand collections in iteration order, including those inside arrays,
 * and mark cycles through nested collections and arrays with {@code [...]}. The single-line
 * {@link com.landawn.abacus.matrix.Matrix#toString()} uses each collection's own string
 * representation. For deeply nested or cyclic collections, prefer the multi-line methods.</p>
 *
 * <p>Rows must be rectangular <i>and</i> identity-distinct: no two logical rows may be the same array
 * object, because one physical row cannot represent two independently addressable logical rows. Construction
 * rejects a repeat with {@code IllegalArgumentException}, so {@code wrap(row, row)} throws while
 * {@code copyOf(row, row)} succeeds (it copies each row independently). Every logical coordinate therefore names
 * exactly one storage cell, and a value transformation visits each cell exactly once on successful completion,
 * whether it runs sequentially or in parallel.</p>
 *
 * <p>Bulk writes accept live rows as inputs and use the values those rows held when the call began.
 * For example, {@code m.setColumn(0, m.rowView(1))} on a square matrix with at least two rows copies
 * the original values of row 1. The same holds for {@code copyFrom} when source and destination rows
 * overlap or a source row appears more than once. A contiguous move can copy in the safe direction,
 * and a row permutation can use a bounded buffer. If every source entry refers to the same live
 * row, later reads can use its shifted values after a self-copy. Other ordered copies may
 * save a prefix of each row at risk of being overwritten. Later reads of the same row share that copy.
 * A reference row with a narrower runtime type can reject a value with {@code ArrayStoreException}.
 * Earlier writes in row-major order remain visible. These guarantees assume that the
 * caller leaves both the matrix and source arrays unchanged during the copy.</p>
 *
 * <p>Methods whose names end in {@code View}, such as {@link com.landawn.abacus.matrix.AbstractMatrix#rowView(int)},
 * expose live element storage, as do the rows of the new outer array returned by
 * {@link com.landawn.abacus.matrix.AbstractMatrix#unsafeBackingArray()}; replacing an entry of that outer array
 * does not affect the matrix. Methods whose names end in {@code Copy}, together with
 * {@link com.landawn.abacus.matrix.AbstractMatrix#flatten()}, return independent containers.</p>
 *
 * <p>On a matrix instance, methods named {@code set*}, {@code update*}, {@code fill}, {@code replaceIf},
 * {@code copyFrom}, or ending in {@code InPlace} modify the receiver. The specialized {@code mutateViaFlatArray} operation lets
 * its action modify the matrix through a temporary flattened array. Shape transformations whose names do not
 * end in {@code InPlace}, arithmetic operations, {@code map}, {@code zipWith}, and {@code copy} leave the
 * receiver unchanged and return a separate matrix instead, except that a {@code 0 x 0} primitive result is
 * the shared empty instance of the returned matrix type. Matrix instances are mutable and are not thread-safe.</p>
 *
 * <h2>Exceptions and null handling</h2>
 *
 * <p>Argument validation follows one convention throughout the package. An invalid argument value, such as a
 * negative size or count, a zero {@code step}, mismatched shapes, a result dimension beyond
 * {@code Integer.MAX_VALUE}, a non-rectangular array, or a row-sharing array given to a constructor or a
 * {@code wrap(...)} factory (a {@code copyOf(...)} factory copies each row instead), is rejected with
 * {@code IllegalArgumentException}. A row index, column index, or index range outside the matrix is rejected with
 * {@code IndexOutOfBoundsException}; the element accessors {@code get} and {@code set}, by index or by
 * {@code Point}, leave bounds checking to the array access and throw its subclass
 * {@code ArrayIndexOutOfBoundsException}. A matrix method that gathers every element into one Java array or list,
 * such as {@code flatten()} or {@code mutateViaFlatArray(...)}, throws {@code IllegalStateException} when there are
 * more than {@code Integer.MAX_VALUE} elements. The {@code *Exact} arithmetic methods throw {@code ArithmeticException}
 * on overflow, a {@link com.landawn.abacus.matrix.Matrix} write throws {@code ArrayStoreException} for a value its
 * row storage cannot hold, and an exhausted iterator throws {@code NoSuchElementException}.</p>
 *
 * <p>The public matrix operations report a missing required argument with {@code IllegalArgumentException}.
 * The same applies to a {@code null} element of an array or collection
 * argument that must be null-free, such as a {@code null} row passed to a constructor or factory, or a
 * {@code null} matrix in a collection passed to the {@link com.landawn.abacus.matrix.Matrices} stacking and
 * zipping helpers.</p>
 *
 * <p>Some parameters deliberately accept {@code null}, and their documentation says so. {@code equals(null)}
 * returns {@code false}. {@code ofDiagonals(...)} accepts a {@code null} for one of its two diagonals.
 * {@code copyFrom(...)} skips {@code null} rows of its source. Each primitive {@code unbox(Matrix)}
 * factory converts {@code null} element cells in its boxed input matrix to the target primitive type's
 * default value ({@code false}, {@code 0}, {@code '\0'}, or {@code 0.0}).
 * {@link com.landawn.abacus.matrix.Matrices#isSameShape(java.util.Collection)} returns {@code true} for a
 * {@code null} collection and {@code false} when the collection contains a {@code null} element. A
 * {@link com.landawn.abacus.matrix.Matrix} stores {@code null} as an ordinary element value.</p>
 *
 * <p>{@code NullPointerException} is thrown when a caller-supplied function returns {@code null} and the
 * result has to be unboxed to a primitive. This applies to the primitive {@code updateAll(...)} overloads
 * whose mapper returns a boxed value and to {@code Matrices.zipToInt}, {@code zipToLong}, and
 * {@code zipToDouble}. Each of these methods documents the exception. Object-valued stream iterators
 * (including element streams of {@link com.landawn.abacus.matrix.Matrix} and
 * {@link com.landawn.abacus.matrix.BooleanMatrix}, coordinate-point streams, and row/column
 * stream-of-streams) also follow the inherited {@code toArray(A[])} contract and throw
 * {@code NullPointerException} for a {@code null} target array. Enum methods such as
 * {@link com.landawn.abacus.matrix.ParallelMode#valueOf(String)} retain their standard Java null handling.
 * A {@code NullPointerException} thrown by a caller-supplied callback or output destination is not
 * converted into an argument-validation exception.</p>
 *
 * <h2>Traversal and parallel execution</h2>
 *
 * <p>Row-major and column-major streams read the live matrix in its current row order.
 * A nonempty inner row stream selects its backing row when the outer stream produces it.
 * It stays attached to that array across a vertical flip. An inner column stream follows
 * the current row order. Coordinate streams depend only on the dimensions and do not
 * retain the matrix. Coordinates in a subrange keep their original indexes. For example,
 * the first point of {@code m.rowMajorPoints(2, 4)} is {@code Point.of(2, 0)} when
 * the matrix has at least four rows and one column.</p>
 *
 * <p>Holding onto a stream or iterator after a short-circuiting operation can keep the
 * matrix's rows or a mapper reachable. For large inputs, retain the result of the terminal
 * operation and let the stream and iterator go out of scope.</p>
 *
 * <p>Array-backed primitive row streams can retain their arrays even after consumption. For
 * example, use {@code ints.rowStreams().mapToInt(row -> row.sum()).toArray()} to store one
 * sum per row without keeping the intermediate streams. For an integer element stream,
 * {@code toIntList()} stores primitive values and {@code toList()} builds a boxed list.
 * Calling {@code toArray()} or a primitive list operation such as {@code toIntList()} directly on a
 * matrix element stream throws {@code IllegalStateException} if more than {@code Integer.MAX_VALUE}
 * elements remain.</p>
 *
 * <p>Sequential callback-based operations visit elements in the order documented by the method.
 * An operation may execute in parallel
 * according to the current thread's {@link com.landawn.abacus.matrix.ParallelMode}, runtime support,
 * and the amount of work involved. In that case, callback invocation order is unspecified and the
 * callback must be thread-safe. Every thread starts in {@link com.landawn.abacus.matrix.ParallelMode#FORCE_OFF},
 * so these operations run sequentially until the caller opts in to
 * {@link com.landawn.abacus.matrix.ParallelMode#AUTO} or {@link com.landawn.abacus.matrix.ParallelMode#FORCE_ON}.
 * The {@link com.landawn.abacus.matrix.Matrices} index helpers that take an explicit {@code inParallel} argument
 * follow that argument independently of the thread's mode.</p>
 *
 * <p>Parallel index traversal checks for failure between batches. Large parallel maps, zips,
 * updates and element traversals do so too. When a callback throws, other batches may still
 * finish. Earlier writes and other side effects are not rolled back. A failed map or zip
 * discards its result. Result rows are allocated as work reaches them, so an early failure
 * can avoid allocating the remaining rows. In a matrix product traversal each output cell
 * has one owner, so its common-dimension indices still arrive in ascending order.</p>
 *
 * <p>Use {@link com.landawn.abacus.matrix.Matrices#setParallelMode(ParallelMode)} to configure the
 * current thread, {@link com.landawn.abacus.matrix.Matrices#shouldRunInParallel(long)} to query the
 * current thread's parallelization policy for a given work estimate, or
 * {@link com.landawn.abacus.matrix.Matrices#runWithParallelMode(ParallelMode, com.landawn.abacus.util.Throwables.Runnable)}
 * and its value-returning counterpart
 * {@link com.landawn.abacus.matrix.Matrices#callWithParallelMode(ParallelMode, com.landawn.abacus.util.Throwables.Supplier)}
 * to apply a mode for the duration of an action and restore the previous mode afterward.</p>
 *
 * <h2>Example</h2>
 *
 * <pre>{@code
 * int[][] source = {
 *     { 1, 2, 3 },
 *     { 4, 5, 6 }
 * };
 *
 * IntMatrix wrapped = IntMatrix.wrap(source);    // shares source's row arrays
 * IntMatrix owned = IntMatrix.copyOf(source);    // owns its row arrays
 * source[0][0] = 10;
 *
 * wrapped.get(0, 0);                             // returns 10
 * owned.get(0, 0);                               // returns 1
 *
 * IntMatrix right = IntMatrix.wrap(new int[][] {
 *     { 7, 8 },
 *     { 9, 10 },
 *     { 11, 12 }
 * });
 * IntMatrix product = owned.matrixMultiply(right);
 * // product is [[58, 64], [139, 154]]
 * }</pre>
 *
 * @see com.landawn.abacus.matrix.AbstractMatrix
 * @see com.landawn.abacus.matrix.Matrix
 * @see com.landawn.abacus.matrix.Matrices
 * @see com.landawn.abacus.matrix.ParallelMode
 */
package com.landawn.abacus.matrix;
