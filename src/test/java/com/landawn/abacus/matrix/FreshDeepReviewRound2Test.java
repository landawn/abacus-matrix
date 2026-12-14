/*
 * Copyright (C) 2026 HaiYang Li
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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.random.RandomGenerator;

import org.junit.jupiter.api.Test;

import com.landawn.abacus.TestBase;
import com.landawn.abacus.util.Throwables;
import com.landawn.abacus.util.stream.ObjIteratorEx;
import com.landawn.abacus.util.stream.Stream;

/**
 * Regression and design verification tests for the deep line-by-line review round 2 fixes across all
 * matrix classes under {@code com.landawn.abacus.matrix}.
 */
public class FreshDeepReviewRound2Test extends TestBase {

    private static <T> T under(final ParallelMode mode, final Throwables.Supplier<T, RuntimeException> action) {
        return Matrices.callWithParallelMode(mode, action);
    }

    private static void under(final ParallelMode mode, final Throwables.Runnable<RuntimeException> action) {
        Matrices.runWithParallelMode(mode, action);
    }

    // ==================== 1. ResultRows ====================

    @Test
    void resultRowsAcquireLockFreeContendedAndCancellation() throws Exception {
        // Cancelled before acquire returns null without allocating.
        final int[][] cancelled = new int[1][];
        final AtomicBoolean failed = new AtomicBoolean(true);
        assertNull(ResultRows.acquire(cancelled, 0, 128, 0, 64, failed, int[]::new));
        assertNull(cancelled[0]);

        final String[][] cancelledRef = new String[1][];
        assertNull(ResultRows.acquire(cancelledRef, 0, 128, 0, 64, failed, String.class));
        assertNull(cancelledRef[0]);

        // Contended concurrent acquisition of the same split row shares one exact row array safely.
        final int threads = 8;
        final int stripe = 32;
        final int cols = threads * stripe;
        final int[][] intRows = new int[1][];
        final String[][] refRows = new String[1][];
        final AtomicBoolean active = new AtomicBoolean(false);
        final CountDownLatch ready = new CountDownLatch(threads);
        final CountDownLatch go = new CountDownLatch(1);

        final ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            final List<Future<int[]>> intFutures = new ArrayList<>();
            final List<Future<String[]>> refFutures = new ArrayList<>();

            for (int t = 0; t < threads; t++) {
                final int fromCol = t * stripe;
                final int toCol = fromCol + stripe;
                intFutures.add(pool.submit((Callable<int[]>) () -> {
                    ready.countDown();
                    go.await();
                    final int[] row = ResultRows.acquire(intRows, 0, cols, fromCol, toCol, active, int[]::new);
                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = j + 1;
                    }
                    return row;
                }));
                refFutures.add(pool.submit((Callable<String[]>) () -> {
                    final String[] row = ResultRows.acquire(refRows, 0, cols, fromCol, toCol, active, String.class);
                    for (int j = fromCol; j < toCol; j++) {
                        row[j] = "v" + j;
                    }
                    return row;
                }));
            }

            ready.await();
            go.countDown();

            final int[] expectedIntRow = intFutures.get(0).get();
            for (final Future<int[]> f : intFutures) {
                assertSame(expectedIntRow, f.get());
            }
            for (int j = 0; j < cols; j++) {
                assertEquals(j + 1, expectedIntRow[j]);
            }

            final String[] expectedRefRow = refFutures.get(0).get();
            for (final Future<String[]> f : refFutures) {
                assertSame(expectedRefRow, f.get());
            }
            for (int j = 0; j < cols; j++) {
                assertEquals("v" + j, expectedRefRow[j]);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ==================== 2. AbstractMatrix ====================

    @Test
    void abstractMatrixNullRowZeroAntiDiagonalPrintlnAndAppendableImmutability() {
        // Row 0 null is validated immediately before allocating RowIdentityIndex even on tall inputs.
        final int[][] tallNullRow0 = new int[10_000][];
        assertEquals("Row 0 cannot be null", assertThrows(IllegalArgumentException.class, () -> IntMatrix.wrap(tallNullRow0)).getMessage());

        // antiDiagonalPoints() on empty and degenerate shapes returns an empty stream without boxing overhead.
        assertEquals(0L, IntMatrix.empty().antiDiagonalPoints().count());
        assertEquals(0L, IntMatrix.empty().resize(0, 5).antiDiagonalPoints().count());
        assertEquals(0L, IntMatrix.empty().resize(5, 0).antiDiagonalPoints().count());

        // checkOuterProduct short-circuit on zero right columns produces an N x 0 result cleanly.
        final IntMatrix left3x1 = IntMatrix.wrap(new int[][] { { 1 }, { 0 }, { 2 } });
        final IntMatrix right1x0 = IntMatrix.empty().resize(1, 0);
        final IntMatrix outerEmpty = left3x1.matrixMultiply(right1x0);
        assertEquals(3, outerEmpty.rowCount());
        assertEquals(0, outerEmpty.columnCount());

        // println() snapshots System.out and writes multiline rendering + newline.
        final PrintStream originalOut = System.out;
        final ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(baos, true, StandardCharsets.UTF_8));
            IntMatrix.wrap(new int[][] { { 1, 2 }, { 3, 4 } }).println();
        } finally {
            System.setOut(originalOut);
        }
        assertEquals("[1, 2]\n[3, 4]" + System.lineSeparator(), baos.toString(StandardCharsets.UTF_8));

        // Matrix.appendTo(Appendable) exposes immutable CharSequences even when Appendable retains raw references.
        final List<CharSequence> retained = new ArrayList<>();
        final Appendable retaining = new Appendable() {
            @Override
            public Appendable append(final CharSequence csq) {
                retained.add(csq);
                return this;
            }

            @Override
            public Appendable append(final CharSequence csq, final int start, final int end) {
                retained.add(csq.subSequence(start, end));
                return this;
            }

            @Override
            public Appendable append(final char c) {
                retained.add(String.valueOf(c));
                return this;
            }
        };

        final Object[] cyclic = new Object[2];
        cyclic[0] = "cyc";
        cyclic[1] = cyclic;
        final Matrix<Object> rich = Matrix.wrap(Object.class, new Object[][] { { new Object[] { "a", "b" }, new int[] { 10, 20 }, List.of("x", "y") },
                { new Object[] { "c", "d" }, new long[] { 30L, 40L }, cyclic } });
        rich.appendTo(retaining);

        final StringBuilder rebuilt = new StringBuilder();
        for (final CharSequence seq : retained) {
            rebuilt.append(seq);
        }
        assertEquals(rich.toMultilineString(), rebuilt.toString());

        // N x 0 and 0 x N Matrix appendTo(Appendable).
        final StringBuilder nx0Out = new StringBuilder();
        Matrix.empty(String.class).resize(3, 0).appendTo(nx0Out);
        assertEquals("[]\n[]\n[]", nx0Out.toString());

        final java.io.StringWriter nx0Writer = new java.io.StringWriter();
        Matrix.empty(String.class).resize(3, 0).appendTo(nx0Writer);
        assertEquals("[]\n[]\n[]", nx0Writer.toString());
    }

    // ==================== 3. Matrices ====================

    @Test
    void matricesShouldRunInParallelAndValidationOrderAndNarrowRowBatching() {
        assertThrows(IllegalArgumentException.class, () -> Matrices.shouldRunInParallel(-1L));

        assertFalse(under(ParallelMode.FORCE_OFF, () -> Matrices.shouldRunInParallel(10_000_000L)));
        assertFalse(under(ParallelMode.AUTO, () -> Matrices.shouldRunInParallel(0L)));
        assertFalse(under(ParallelMode.AUTO, () -> Matrices.shouldRunInParallel(10L)));
        assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, under(ParallelMode.AUTO, () -> Matrices.shouldRunInParallel(10_000_000L)));
        assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, under(ParallelMode.FORCE_ON, () -> Matrices.shouldRunInParallel(0L)));
        assertEquals(Matrices.IS_PARALLEL_STREAM_SUPPORTED, under(ParallelMode.FORCE_ON, () -> Matrices.shouldRunInParallel(1L)));

        // forEachCallbackBlock validates shape/range bounds BEFORE elementBytes / arrayCount.
        assertTrue(assertThrows(IllegalArgumentException.class, () -> Matrices.forEachCallbackBlock(-1, 2, 0, (r0, r1, c0, c1) -> {
        })).getMessage().contains("rowCount"));
        assertThrows(IndexOutOfBoundsException.class, () -> Matrices.forEachCallbackBlock(5, 2, 0, 2, 0, 0, (r0, r1, c0, c1) -> {
        }));
        assertThrows(IllegalArgumentException.class, () -> Matrices.forEachCallbackBlock(0, 2, 0, 2, 0, 1, (r0, r1, c0, c1) -> {
        }));

        // ParallelIndexTraversal narrow-row batching visits every coordinate exactly once.
        for (final int cols : new int[] { 1, 2, 3 }) {
            final int rows = 500;
            final int[][] hits = new int[rows][cols];
            Matrices.forEachIndices(0, rows, 0, cols, (i, j) -> hits[i][j]++, true);
            for (int i = 0; i < rows; i++) {
                for (int j = 0; j < cols; j++) {
                    assertEquals(1, hits[i][j], "Missed or duplicated (" + i + "," + j + ") for cols=" + cols);
                }
            }
        }
    }

    @Test
    void matricesZipParallelThreadConfinedReuseWildcardsAndStacking() {
        // Thread-confined reuse in parallel: zero concurrent aliasing and bounded array allocations (< total cells).
        final IntMatrix a = IntMatrix.random(16, 64, new Random(101));
        final IntMatrix b = IntMatrix.random(16, 64, new Random(202));
        final ConcurrentHashMap<int[], AtomicBoolean> inUse = new ConcurrentHashMap<>();
        final ConcurrentHashMap<int[], Thread> owners = new ConcurrentHashMap<>();

        // Also verifies Collection<? extends IntMatrix> wildcard compatibility.
        final Collection<? extends IntMatrix> wildcardInts = List.of(a, b);
        final LongMatrix zippedShared = under(ParallelMode.FORCE_ON, () -> Matrices.zipToLong(wildcardInts, arr -> {
            final AtomicBoolean busy = inUse.computeIfAbsent(arr, k -> new AtomicBoolean(false));
            assertTrue(busy.compareAndSet(false, true), "Concurrent aliasing detected on shared zip array");
            try {
                final Thread prev = owners.putIfAbsent(arr, Thread.currentThread());
                assertTrue(prev == null || prev == Thread.currentThread(), "Shared zip array migrated across threads");
                return (long) arr[0] + arr[1];
            } finally {
                busy.set(false);
            }
        }, true));

        assertEquals(a.addWidened(b), zippedShared);
        assertTrue(owners.size() < 16 * 64, "Expected thread-confined reuse (< 1024 arrays), got " + owners.size());

        // shareIntermediateArray == false gives a distinct array for every cell.
        final Set<int[]> distinctUnshared = ConcurrentHashMap.newKeySet();
        final LongMatrix zippedUnshared = under(ParallelMode.FORCE_ON, () -> Matrices.zipToLong(wildcardInts, arr -> {
            assertTrue(distinctUnshared.add(arr));
            return (long) arr[0] + arr[1];
        }, false));
        assertEquals(zippedShared, zippedUnshared);
        assertEquals(16 * 64, distinctUnshared.size());

        // N-ary stacking diagnostic names matrices[0] and matrices[2]; null element still takes precedence.
        final Matrix<Integer> m2x2 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2 }, { 3, 4 } });
        final Matrix<Integer> m2x3 = Matrix.wrap(Integer.class, new Integer[][] { { 1, 2, 3 }, { 4, 5, 6 } });
        assertEquals("Column count mismatch for stackVertically: matrices[0] has 2 columns but matrices[2] has 3",
                assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(List.of(m2x2, m2x2, m2x3), Number.class)).getMessage());
        assertEquals("matrices[3] is null",
                assertThrows(IllegalArgumentException.class, () -> Matrices.stackVertically(Arrays.asList(m2x2, m2x2, m2x3, null), Number.class)).getMessage());

        // Horizontal stack single-non-empty-operand fast path (copyStackedRows count == 1 when multiple operands include 0-width matrices):
        // covers both exact row-type cloning (IntMatrix) and covariant row-type widening (Matrix<Number> backed by Integer[]).
        final IntMatrix empty2x0 = IntMatrix.empty().resize(2, 0);
        final IntMatrix nonEmpty2x2 = IntMatrix.wrap(new int[][] { { 7, 8 }, { 9, 10 } });
        final IntMatrix hCount1 = Matrices.stackHorizontally(List.of(empty2x0, nonEmpty2x2, empty2x0));
        assertEquals(nonEmpty2x2, hCount1);
        assertNotSame(nonEmpty2x2.rowView(0), hCount1.rowView(0));

        final Matrix<Number> covEmpty2x0 = Matrix.empty(Number.class).resize(2, 0);
        final Matrix<Number> covInts2x2 = new Matrix<>(new Number[][] { new Integer[] { 1, 2 }, new Integer[] { 3, 4 } });
        final Matrix<Number> hCount1Widened = Matrices.stackHorizontally(List.of(covEmpty2x0, covInts2x2, covEmpty2x0), Number.class);
        assertEquals(Number[].class, hCount1Widened.rowView(0).getClass());
        hCount1Widened.set(0, 0, 2.5d);
        assertEquals(2.5d, hCount1Widened.get(0, 0));
        assertEquals(1, covInts2x2.get(0, 0));

        final Matrix<Object> objEmpty2x0 = Matrix.empty(Object.class).resize(2, 0);
        final Matrix<Object> objNonEmpty = Matrix.wrap(Object.class, new Object[][] { { "a" }, { "b" } });
        final Matrix<Object> hCount1Obj = Matrices.stackHorizontally(List.of(objEmpty2x0, objNonEmpty));
        assertEquals(objNonEmpty, hCount1Obj);
        assertNotSame(objNonEmpty.rowView(0), hCount1Obj.rowView(0));

        // Covariant String[] rows widened specifically to Object[] in copyStackedRows count == 1 (Matrices.java:2919).
        final Matrix<Object> covStrings2x2 = new Matrix<>(new Object[][] { new String[] { "x", "y" }, new String[] { "z", "w" } });
        final Matrix<Object> hCount1ObjWidened = Matrices.stackHorizontally(List.of(objEmpty2x0, covStrings2x2), Object.class);
        assertEquals(Object[].class, hCount1ObjWidened.rowView(0).getClass());
        hCount1ObjWidened.set(0, 0, 123);
        assertEquals(123, hCount1ObjWidened.get(0, 0));
        assertEquals("x", covStrings2x2.get(0, 0));

        // Non-reflective primitive allocateRows stacking for all 8 primitive matrix types.
        assertEquals(2, Matrices.stackVertically(List.of(BooleanMatrix.wrap(new boolean[][] { { true } }), BooleanMatrix.wrap(new boolean[][] { { false } })))
                .rowCount());
        assertEquals(2, Matrices.stackHorizontally(List.of(BooleanMatrix.wrap(new boolean[][] { { true } }), BooleanMatrix.wrap(new boolean[][] { { false } })))
                .columnCount());
        assertEquals(2, Matrices.stackVertically(List.of(ByteMatrix.wrap(new byte[][] { { 1 } }), ByteMatrix.wrap(new byte[][] { { 2 } }))).rowCount());
        assertEquals(2, Matrices.stackHorizontally(List.of(ByteMatrix.wrap(new byte[][] { { 1 } }), ByteMatrix.wrap(new byte[][] { { 2 } }))).columnCount());
        assertEquals(2, Matrices.stackVertically(List.of(CharMatrix.wrap(new char[][] { { 'a' } }), CharMatrix.wrap(new char[][] { { 'b' } }))).rowCount());
        assertEquals(2,
                Matrices.stackHorizontally(List.of(CharMatrix.wrap(new char[][] { { 'a' } }), CharMatrix.wrap(new char[][] { { 'b' } }))).columnCount());
        assertEquals(2, Matrices.stackVertically(List.of(ShortMatrix.wrap(new short[][] { { 1 } }), ShortMatrix.wrap(new short[][] { { 2 } }))).rowCount());
        assertEquals(2,
                Matrices.stackHorizontally(List.of(ShortMatrix.wrap(new short[][] { { 1 } }), ShortMatrix.wrap(new short[][] { { 2 } }))).columnCount());
        assertEquals(2, Matrices.stackVertically(List.of(IntMatrix.wrap(new int[][] { { 1 } }), IntMatrix.wrap(new int[][] { { 2 } }))).rowCount());
        assertEquals(2, Matrices.stackHorizontally(List.of(IntMatrix.wrap(new int[][] { { 1 } }), IntMatrix.wrap(new int[][] { { 2 } }))).columnCount());
        assertEquals(2, Matrices.stackVertically(List.of(LongMatrix.wrap(new long[][] { { 1L } }), LongMatrix.wrap(new long[][] { { 2L } }))).rowCount());
        assertEquals(2, Matrices.stackHorizontally(List.of(LongMatrix.wrap(new long[][] { { 1L } }), LongMatrix.wrap(new long[][] { { 2L } }))).columnCount());
        assertEquals(2, Matrices.stackVertically(List.of(FloatMatrix.wrap(new float[][] { { 1f } }), FloatMatrix.wrap(new float[][] { { 2f } }))).rowCount());
        assertEquals(2,
                Matrices.stackHorizontally(List.of(FloatMatrix.wrap(new float[][] { { 1f } }), FloatMatrix.wrap(new float[][] { { 2f } }))).columnCount());
        assertEquals(2,
                Matrices.stackVertically(List.of(DoubleMatrix.wrap(new double[][] { { 1d } }), DoubleMatrix.wrap(new double[][] { { 2d } }))).rowCount());
        assertEquals(2,
                Matrices.stackHorizontally(List.of(DoubleMatrix.wrap(new double[][] { { 1d } }), DoubleMatrix.wrap(new double[][] { { 2d } }))).columnCount());
    }

    // ==================== 4. Matrix ====================

    @Test
    void matrixUnaryMapBinaryCompatibilityOfDiagonalsBackEdgeDedupAndFailFast() throws NoSuchMethodException {
        // Binary compatibility: 1-arg Matrix.map retains exact JVM descriptor (Throwables.UnaryOperator) -> Matrix.
        assertEquals(Matrix.class, Matrix.class.getMethod("map", Throwables.UnaryOperator.class).getReturnType());

        final Matrix<String> strings = Matrix.wrap(String.class, new String[][] { { "ab", "cde" }, { "", "f" } });
        final Matrix<String> mapped = strings.map(s -> "len=" + s.length());
        assertEquals(String.class, mapped.elementType());
        assertEquals(Matrix.wrap(String.class, new String[][] { { "len=2", "len=3" }, { "len=0", "len=1" } }), mapped);

        // 2-arg map accepts PECS Function<? super T, ? extends R, E>.
        final Throwables.Function<CharSequence, String, RuntimeException> lenLabel = cs -> "len=" + cs.length();
        assertEquals(mapped, strings.map(lenLabel, String.class));

        // rowCopy normalizes covariant backing storage to exact elementType[].
        final Number[][] covariantRows = new Number[][] { new Integer[] { 1, 2 } };
        final Matrix<Number> cov = new Matrix<>(covariantRows);
        final Number[] rowCopy = cov.rowCopy(0);
        assertEquals(Number[].class, rowCopy.getClass());
        rowCopy[0] = 3.5d;
        assertEquals(3.5d, rowCopy[0]);

        // ofDiagonals fused single-pass: main-only, anti-only, even both, odd both (main takes center).
        assertEquals(Matrix.wrap(Integer.class, new Integer[][] { { 1, null }, { null, 2 } }), Matrix.ofDiagonals(new Integer[] { 1, 2 }, null));
        assertEquals(Matrix.wrap(Integer.class, new Integer[][] { { null, 3 }, { 4, null } }), Matrix.ofDiagonals(null, new Integer[] { 3, 4 }));
        final Matrix<Integer> oddDiag = Matrix.ofDiagonals(new Integer[] { 1, 2, 3 }, new Integer[] { 7, 8, 9 });
        assertEquals(2, oddDiag.get(1, 1));
        assertEquals(7, oddDiag.get(0, 2));
        assertEquals(9, oddDiag.get(2, 0));

        // mutateViaFlatArray on 1-column matrix.
        final Matrix<Integer> colVec = Matrix.wrap(Integer.class, new Integer[][] { { 3 }, { 1 }, { 2 } });
        colVec.mutateViaFlatArray(Arrays::sort);
        assertArrayEquals(new Integer[] { 1, 2, 3 }, colVec.columnCopy(0));

        // repeatElements preserves nulls and handles both short (<= 8) and long (> 8) repeats.
        final Matrix<String> withNull = Matrix.wrap(String.class, new String[][] { { null, "x" } });
        final Matrix<String> repShort = withNull.repeatElements(2, 3);
        assertArrayEquals(new String[] { null, null, null, "x", "x", "x" }, repShort.rowCopy(1));
        final Matrix<String> repLong = withNull.repeatElements(2, 12);
        for (int j = 0; j < 12; j++) {
            assertNull(repLong.get(0, j));
            assertEquals("x", repLong.get(1, 12 + j));
        }

        // ArrayFrame.backReferenceTo: >64 duplicate back-edges from one source AND >64 distinct sources.
        final Object[] dupRoot1 = new Object[80];
        final Object[] dupChild1 = new Object[80];
        final Object[] dupRoot2 = new Object[80];
        final Object[] dupChild2 = new Object[80];
        for (int i = 0; i < 80; i++) {
            dupChild1[i] = dupRoot1;
            dupChild2[i] = dupRoot2;
        }
        dupRoot1[0] = dupChild1;
        dupRoot1[1] = dupChild1;
        dupRoot2[0] = dupChild2;
        dupRoot2[1] = dupChild2;
        final Matrix<Object> mDup1 = Matrix.wrap(Object.class, new Object[][] { { dupRoot1 } });
        final Matrix<Object> mDup2 = Matrix.wrap(Object.class, new Object[][] { { dupRoot2 } });
        assertEquals(mDup1, mDup2);
        assertEquals(mDup1.hashCode(), mDup2.hashCode());

        // >64 distinct back-edge sources hitting MAX_BACK_EDGES overflow sentinel.
        final Object[] manyRoot1 = new Object[70];
        final Object[] manyRoot2 = new Object[70];
        for (int i = 0; i < 70; i++) {
            manyRoot1[i] = new Object[] { manyRoot1, i };
            manyRoot2[i] = new Object[] { manyRoot2, i };
        }
        final Matrix<Object> mMany1 = Matrix.wrap(Object.class, new Object[][] { { manyRoot1 } });
        final Matrix<Object> mMany2 = Matrix.wrap(Object.class, new Object[][] { { manyRoot2 } });
        assertEquals(mMany1, mMany2);
        assertEquals(mMany1.hashCode(), mMany2.hashCode());
        ((Object[]) manyRoot2[69])[1] = 999;
        assertNotEquals(mMany1, mMany2);

        // Fail-fast on throwing mapper and ArrayStoreException in both sequential and parallel modes.
        final Matrix<Integer> nums = IntMatrix.random(8, 8, new Random(7)).boxed();
        for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
            under(mode, () -> {
                assertThrows(IllegalStateException.class, () -> nums.map(v -> {
                    throw new IllegalStateException("boom");
                }));
                assertThrows(IllegalStateException.class, () -> nums.mapToDouble(v -> {
                    throw new IllegalStateException("boom");
                }));
                @SuppressWarnings({ "rawtypes", "unchecked" })
                final Throwables.Function rawBad = v -> "not-an-integer";
                assertThrows(ArrayStoreException.class, () -> nums.map(rawBad, Integer.class));
                assertThrows(IllegalStateException.class, () -> nums.zipWith(nums, (x, y) -> {
                    throw new IllegalStateException("zip boom");
                }));
            });
        }
    }

    // ==================== 5. All 9 Matrix Types: Transpose + ColumnMajorStream ====================

    @Test
    void allNineMatrixClassesTransposeRotationsAndColumnMajorTiledParity() {
        // Shapes exercise TRANSPOSE_TILE_MIN_SIDE=2, tall-wide (65x64, 100x65), narrow (100x3, 3x100), and power-of-2 heights (64x64, 128x65).
        final int[][] shapes = { { 2, 70 }, { 70, 2 }, { 3, 70 }, { 70, 3 }, { 64, 64 }, { 65, 64 }, { 100, 65 }, { 128, 65 } };

        for (final int[] shape : shapes) {
            final int rows = shape[0];
            final int cols = shape[1];
            final boolean[][] bools = new boolean[rows][cols];
            final byte[][] bytes = new byte[rows][cols];
            final char[][] chars = new char[rows][cols];
            final short[][] shorts = new short[rows][cols];
            final int[][] ints = new int[rows][cols];
            final long[][] longs = new long[rows][cols];
            final float[][] floats = new float[rows][cols];
            final double[][] doubles = new double[rows][cols];
            final Integer[][] objs = new Integer[rows][cols];

            for (int i = 0; i < rows; i++) {
                for (int j = 0; j < cols; j++) {
                    final int v = i * 131 + j * 17 + 1;
                    bools[i][j] = (v & 3) == 0;
                    bytes[i][j] = (byte) v;
                    chars[i][j] = (char) (32 + (v % 95));
                    shorts[i][j] = (short) v;
                    ints[i][j] = v;
                    longs[i][j] = v * 1_000_003L;
                    floats[i][j] = v * 0.25f;
                    doubles[i][j] = v * 0.125d;
                    objs[i][j] = v;
                }
            }

            final BooleanMatrix bm = BooleanMatrix.wrap(bools);
            final ByteMatrix bym = ByteMatrix.wrap(bytes);
            final CharMatrix cm = CharMatrix.wrap(chars);
            final ShortMatrix sm = ShortMatrix.wrap(shorts);
            final IntMatrix im = IntMatrix.wrap(ints);
            final LongMatrix lm = LongMatrix.wrap(longs);
            final FloatMatrix fm = FloatMatrix.wrap(floats);
            final DoubleMatrix dm = DoubleMatrix.wrap(doubles);
            final Matrix<Integer> om = Matrix.wrap(Integer.class, objs);

            // Transpose / rotate90 / rotate270 spot-check against exact coordinate formulas.
            final BooleanMatrix bt = bm.transpose();
            final ByteMatrix byt = bym.transpose();
            final CharMatrix ct = cm.transpose();
            final ShortMatrix st = sm.transpose();
            final IntMatrix it = im.transpose();
            final IntMatrix ir90 = im.rotate90();
            final IntMatrix ir270 = im.rotate270();
            final LongMatrix lt = lm.transpose();
            final FloatMatrix ft = fm.transpose();
            final DoubleMatrix dt = dm.transpose();
            final Matrix<Integer> ot = om.transpose();

            for (int i = 0; i < rows; i++) {
                for (int j = 0; j < cols; j++) {
                    assertEquals(bools[i][j], bt.get(j, i));
                    assertEquals(bytes[i][j], byt.get(j, i));
                    assertEquals(chars[i][j], ct.get(j, i));
                    assertEquals(shorts[i][j], st.get(j, i));
                    assertEquals(ints[i][j], it.get(j, i));
                    assertEquals(ints[rows - 1 - i][j], ir90.get(j, i));
                    assertEquals(ints[i][cols - 1 - j], ir270.get(j, i));
                    assertEquals(longs[i][j], lt.get(j, i));
                    assertEquals(floats[i][j], ft.get(j, i));
                    assertEquals(doubles[i][j], dt.get(j, i));
                    assertEquals(objs[i][j], ot.get(j, i));
                }
            }

            // Column-major toArray() and partial-advance toArray() parity.
            final int total = rows * cols;
            final int skip = 7;
            final int[] expectedIntColMajor = new int[total];
            int idx = 0;
            for (int j = 0; j < cols; j++) {
                for (int i = 0; i < rows; i++) {
                    expectedIntColMajor[idx++] = ints[i][j];
                }
            }

            assertArrayEquals(expectedIntColMajor, im.columnMajorStream().toArray());
            assertArrayEquals(Arrays.copyOfRange(expectedIntColMajor, skip, total), im.columnMajorStream().skip(skip).toArray());

            final Boolean[] bCol = bm.columnMajorStream().toArray(Boolean[]::new);
            final List<Boolean> bColList = bm.columnMajorStream().toList();
            final byte[] byCol = bym.columnMajorStream().toArray();
            final char[] cCol = cm.columnMajorStream().toArray();
            final short[] sCol = sm.columnMajorStream().toArray();
            final long[] lCol = lm.columnMajorStream().toArray();
            final float[] fCol = fm.columnMajorStream().toArray();
            final double[] dCol = dm.columnMajorStream().toArray();
            final Object[] oCol = om.columnMajorStream().toArray();
            final double[] dColPartial = dm.columnMajorStream().skip(skip).toArray();

            assertEquals(total, bCol.length);
            assertEquals(total, bColList.size());
            assertEquals(total - skip, dColPartial.length);
            for (int k = 0; k < total; k++) {
                final int j = k / rows;
                final int i = k % rows;
                assertEquals(bools[i][j], bCol[k]);
                assertEquals(bools[i][j], bColList.get(k));
                assertEquals(bytes[i][j], byCol[k]);
                assertEquals(chars[i][j], cCol[k]);
                assertEquals(shorts[i][j], sCol[k]);
                assertEquals(longs[i][j], lCol[k]);
                assertEquals(floats[i][j], fCol[k]);
                assertEquals(doubles[i][j], dCol[k]);
                assertEquals(objs[i][j], oCol[k]);
                if (k >= skip) {
                    assertEquals(doubles[i][j], dColPartial[k - skip]);
                }
            }
        }
    }

    // ==================== 6. BooleanMatrix ====================

    @Test
    void booleanMatrixContainsValuePrefixProbeRowStreamsAndColumnMajorFastPath() {
        // containsValue prefix probe (<64 on row 0), exact boundary (63 vs 64 on row 0), far parallel index, and <=64 / 65-cell misses.
        final boolean[][] wide = new boolean[2][20_000];
        final BooleanMatrix bm = BooleanMatrix.wrap(wide);

        for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
            under(mode, () -> {
                assertFalse(bm.anyTrue());
                assertTrue(bm.noneTrue());
                assertFalse(bm.allTrue());

                // Row 0 hits directly test the 64-cell prefix probe boundaries (0, 63 inside probe; 64 just past probe).
                for (final int pos : new int[] { 0, 63, 64, 5_000, 19_999 }) {
                    wide[0][pos] = true;
                    assertTrue(bm.anyTrue(), "Expected row-0 hit at col " + pos + " under " + mode);
                    assertFalse(bm.noneTrue(), "Expected noneTrue=false at row-0 col " + pos + " under " + mode);
                    wide[0][pos] = false;
                }

                // Row 1 hit exercises parallel block scanning well beyond the prefix probe.
                wide[1][15_000] = true;
                assertTrue(bm.anyTrue(), "Expected row-1 hit under " + mode);
                wide[1][15_000] = false;

                // Small matrices <= 64 cells and 65 cells (exhausting probe without restarting sequential scan).
                assertFalse(BooleanMatrix.wrap(new boolean[4][16]).anyTrue());
                assertFalse(BooleanMatrix.wrap(new boolean[1][65]).anyTrue());
                final boolean[][] sixtyFiveHit = new boolean[1][65];
                sixtyFiveHit[0][64] = true;
                assertTrue(BooleanMatrix.wrap(sixtyFiveHit).anyTrue());
            });
        }

        // columnMajorStream().toList() strictly enforces 1x backing-array allocation (rejects both 2x and 3x regressions)
        // calibrated against a single Object[1024 * 1024] allocation on the active JVM (compressed or uncompressed oops).
        final BooleanMatrix largeBools = BooleanMatrix.wrap(new boolean[1024][1024]);
        final List<Boolean> warm = largeBools.columnMajorStream().toList();
        assertEquals(1024 * 1024, warm.size());
        final java.lang.management.ThreadMXBean mx = java.lang.management.ManagementFactory.getThreadMXBean();
        if (mx instanceof com.sun.management.ThreadMXBean sunMx && sunMx.isThreadAllocatedMemorySupported() && sunMx.isThreadAllocatedMemoryEnabled()) {
            final long tid = Thread.currentThread().threadId();

            // Measure exact size of one backing Object[1024 * 1024] on this JVM (~4 MiB compressed, ~8 MiB uncompressed).
            final long baseBefore = sunMx.getThreadAllocatedBytes(tid);
            final Object[] baselineArray = new Object[1024 * 1024];
            final long baseAfter = sunMx.getThreadAllocatedBytes(tid);
            assertEquals(1024 * 1024, baselineArray.length);
            assertTrue(baseBefore >= 0 && baseAfter > baseBefore, "Thread allocation tracking must report positive bytes");
            final long oneArrayBytes = baseAfter - baseBefore;

            final long before = sunMx.getThreadAllocatedBytes(tid);
            final List<Boolean> colList = largeBools.columnMajorStream().toList();
            final long after = sunMx.getThreadAllocatedBytes(tid);
            assertEquals(1024 * 1024, colList.size());
            assertTrue(before >= 0 && after > before, "Thread allocation tracking must report positive bytes");
            final long allocated = after - before;
            assertTrue(allocated >= oneArrayBytes, "Measured allocation unexpectedly below one backing array: " + allocated);
            assertTrue(allocated < oneArrayBytes + (1L << 20),
                    "Expected single backing-array allocation (< " + (oneArrayBytes + (1L << 20)) + " bytes), got " + allocated);
        }

        // Each Boolean row stream has an independent cursor for partial reads and retries.
        final BooleanMatrix m = BooleanMatrix.wrap(new boolean[][] { { true, false, true, false }, { false, true, false, true } });
        final List<Stream<Boolean>> rows = m.rowStreams().toList();
        assertEquals(2, rows.size());

        @SuppressWarnings("unchecked")
        final ObjIteratorEx<Boolean> it0 = (ObjIteratorEx<Boolean>) rows.get(0).iterator();
        assertTrue(it0.hasNext());
        assertEquals(Boolean.TRUE, it0.next());
        it0.advance(1);
        assertEquals(List.of(Boolean.TRUE, Boolean.FALSE), it0.toList());
        assertFalse(it0.hasNext());

        @SuppressWarnings("unchecked")
        final ObjIteratorEx<Boolean> it1 = (ObjIteratorEx<Boolean>) rows.get(1).iterator();
        // Incompatible destination array fails fast without consuming elements.
        assertThrows(ArrayStoreException.class, () -> it1.toArray(new String[0]));
        assertEquals(4L, it1.count());

        // rowCount == 1 columnMajorStream().toArray() & toList().
        final BooleanMatrix singleRow = BooleanMatrix.wrap(new boolean[][] { { true, false, true, true, false } });
        assertArrayEquals(new Boolean[] { true, false, true, true, false }, singleRow.columnMajorStream().toArray(Boolean[]::new));
        assertEquals(List.of(true, false, true, true, false), singleRow.columnMajorStream().toList());
    }

    // ==================== 7. Integral Matrices: Char, Byte, Short, Int, Long ====================

    @Test
    void charByteShortMatrixArithmeticAndByteRandomCustomGenerator() {
        // CharMatrix: 1x1 exact, matrix-vector (>2048), widened strip-mining (>2048 cols), outer product with zero rows.
        assertEquals(CharMatrix.wrap(new char[][] { { 60_000 } }),
                CharMatrix.wrap(new char[][] { { 200 } }).matrixMultiplyExact(CharMatrix.wrap(new char[][] { { 300 } })));
        assertThrows(ArithmeticException.class, () -> CharMatrix.wrap(new char[][] { { 300 } }).matrixMultiplyExact(CharMatrix.wrap(new char[][] { { 300 } })));

        final char[][] cLeft = new char[5][2500];
        final char[][] cVec = new char[2500][1];
        for (int k = 0; k < 2500; k++) {
            cVec[k][0] = (char) ((k % 3) + 1);
            cLeft[0][k] = (char) (k % 2);
            cLeft[1][k] = 0; // all-zero row
            cLeft[2][k] = (char) ((k + 1) % 2);
            cLeft[3][k] = (char) (k % 3);
            cLeft[4][k] = (char) ((k % 2) + 1);
        }
        final CharMatrix cmLeft = CharMatrix.wrap(cLeft);
        final CharMatrix cmVec = CharMatrix.wrap(cVec);
        final CharMatrix cmVecPlain = cmLeft.matrixMultiply(cmVec);
        final CharMatrix cmVecPlainPar = under(ParallelMode.FORCE_ON, () -> cmLeft.matrixMultiply(cmVec));
        final LongMatrix cmVecWidened = cmLeft.matrixMultiplyWidened(cmVec);
        final CharMatrix cmVecExact = cmLeft.matrixMultiplyExact(cmVec);
        final CharMatrix cmVecPar = under(ParallelMode.FORCE_ON, () -> cmLeft.matrixMultiplyExact(cmVec));
        assertEquals(cmVecPlain, cmVecPlainPar);
        assertEquals(cmVecExact, cmVecPar);
        for (int i = 0; i < 5; i++) {
            assertEquals((char) cmVecWidened.get(i, 0), cmVecPlain.get(i, 0));
            assertEquals(cmVecWidened.get(i, 0), cmVecExact.get(i, 0));
        }

        // Ordinary CharMatrix packed vector with 16-bit wraparound across chunk boundaries (>2048).
        final char[][] cWrapLeft = new char[3][2049];
        final char[][] cWrapRight = new char[2049][1];
        for (int k = 0; k < 2049; k++) {
            cWrapLeft[0][k] = 50;
            cWrapLeft[1][k] = (char) (k & 7);
            cWrapLeft[2][k] = 100;
            cWrapRight[k][0] = 3;
        }
        final CharMatrix cWrapProd = CharMatrix.wrap(cWrapLeft).matrixMultiply(CharMatrix.wrap(cWrapRight));
        assertEquals((char) (2049 * 50 * 3), cWrapProd.get(0, 0));
        assertEquals((char) (2049 * 100 * 3), cWrapProd.get(2, 0));

        // ByteMatrix.random: exact reproducibility with standard Random, SplittableRandom, ThreadLocalRandom, and custom generator fail-fast.
        final ByteMatrix r1 = ByteMatrix.random(4, 17, new Random(12345L));
        final ByteMatrix r2 = ByteMatrix.random(4, 17, new Random(12345L));
        assertEquals(r1, r2);
        assertEquals(ByteMatrix.random(3, 19, new SplittableRandom(99L)), ByteMatrix.random(3, 19, new SplittableRandom(99L)));
        assertEquals(3, ByteMatrix.random(3, 7, ThreadLocalRandom.current()).rowCount());

        // Custom generator that retains the byte[] passed to nextBytes must not alias the matrix's rows.
        final List<byte[]> capturedBuffers = new ArrayList<>();
        final RandomGenerator retainingRng = new RandomGenerator() {
            private byte next = 1;

            @Override
            public long nextLong() {
                return next++;
            }

            @Override
            public void nextBytes(final byte[] bytes) {
                capturedBuffers.add(bytes);
                Arrays.fill(bytes, next++);
            }
        };
        final ByteMatrix customRandom = ByteMatrix.random(3, 8, retainingRng);
        assertEquals(3, capturedBuffers.size());
        assertSame(capturedBuffers.get(0), capturedBuffers.get(1));
        assertSame(capturedBuffers.get(1), capturedBuffers.get(2));
        Arrays.fill(capturedBuffers.get(0), (byte) 99);
        assertEquals((byte) 1, customRandom.get(0, 0));
        assertEquals((byte) 2, customRandom.get(1, 0));
        assertEquals((byte) 3, customRandom.get(2, 0));

        // Custom generator throwing on row 0 fails fast before allocating the outer table.
        final RandomGenerator failingRng = new RandomGenerator() {
            @Override
            public long nextLong() {
                throw new IllegalStateException("rng fail");
            }

            @Override
            public void nextBytes(final byte[] bytes) {
                throw new IllegalStateException("rng fail");
            }
        };
        assertThrows(IllegalStateException.class, () -> ByteMatrix.random(100, 100, failingRng));

        // ByteMatrix / ShortMatrix 1x1 exact and matrix-vector exact across chunk boundaries (including >4096 sequential fallback).
        assertEquals(ByteMatrix.wrap(new byte[][] { { 120 } }),
                ByteMatrix.wrap(new byte[][] { { 10 } }).matrixMultiplyExact(ByteMatrix.wrap(new byte[][] { { 12 } })));
        assertThrows(ArithmeticException.class, () -> ByteMatrix.wrap(new byte[][] { { 16 } }).matrixMultiplyExact(ByteMatrix.wrap(new byte[][] { { 16 } })));

        // ByteMatrix sequential exact-vector fallback for innerCount > MATRIX_VECTOR_PACK_CHUNK (4096), plus packed plain/widened > 4096.
        final byte[][] bLargeLeft = new byte[4][4200];
        final byte[][] bLargeVec = new byte[4200][1];
        for (int k = 0; k < 4200; k++) {
            bLargeVec[k][0] = 1;
        }
        bLargeLeft[0][0] = 10;
        bLargeLeft[0][4199] = 20;
        bLargeLeft[1][100] = -50;
        bLargeLeft[2][2000] = 127;
        bLargeLeft[3][4199] = -128;
        final ByteMatrix bmLargeLeft = ByteMatrix.wrap(bLargeLeft);
        final ByteMatrix bmLargeVec = ByteMatrix.wrap(bLargeVec);
        final ByteMatrix bmLargeExactSeq = under(ParallelMode.FORCE_OFF, () -> bmLargeLeft.matrixMultiplyExact(bmLargeVec));
        final ByteMatrix bmLargeExactPar = under(ParallelMode.FORCE_ON, () -> bmLargeLeft.matrixMultiplyExact(bmLargeVec));
        assertEquals(ByteMatrix.wrap(new byte[][] { { 30 }, { -50 }, { 127 }, { -128 } }), bmLargeExactSeq);
        assertEquals(bmLargeExactSeq, bmLargeExactPar);
        assertEquals(bmLargeExactSeq, bmLargeLeft.matrixMultiply(bmLargeVec));
        assertEquals(30L, bmLargeLeft.matrixMultiplyWidened(bmLargeVec).get(0, 0));

        // Overflow on later row in >4096 sequential ByteMatrix exact-vector fallback.
        bLargeLeft[2][4199] = 1; // row 2 sum becomes 128 -> byte overflow
        assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_OFF, () -> bmLargeLeft.matrixMultiplyExact(bmLargeVec)));

        assertEquals(ShortMatrix.wrap(new short[][] { { 30_000 } }),
                ShortMatrix.wrap(new short[][] { { 150 } }).matrixMultiplyExact(ShortMatrix.wrap(new short[][] { { 200 } })));
        assertThrows(ArithmeticException.class,
                () -> ShortMatrix.wrap(new short[][] { { 200 } }).matrixMultiplyExact(ShortMatrix.wrap(new short[][] { { 200 } })));

        // ShortMatrix widened strip-mining (>2048 cols) and exact vector (>2048 inner).
        final short[][] sLeft = new short[4][2500];
        final short[][] sVec = new short[2500][1];
        for (int k = 0; k < 2500; k++) {
            sLeft[0][k] = 1;
            sLeft[1][k] = 0;
            sLeft[2][k] = (short) ((k % 3) - 1);
            sLeft[3][k] = (short) (k % 2);
            sVec[k][0] = 2;
        }
        final ShortMatrix smLeft = ShortMatrix.wrap(sLeft);
        final ShortMatrix smVec = ShortMatrix.wrap(sVec);
        final ShortMatrix smExact = smLeft.matrixMultiplyExact(smVec);
        assertEquals(smExact, smLeft.matrixMultiply(smVec));
        assertEquals(smExact, under(ParallelMode.FORCE_ON, () -> smLeft.matrixMultiplyExact(smVec)));
        assertEquals(5000L, smLeft.matrixMultiplyWidened(smVec).get(0, 0));
    }

    @Test
    void intMatrixFromOverloadsExact1x1PrecedenceTiledMultiplyAndVectorKernels() {
        // from(char/byte/short): 1-row sequential & parallel, multi-row sequential & parallel, degenerate shapes.
        final char[] wideCharRow = new char[200];
        final byte[] wideByteRow = new byte[200];
        final short[] wideShortRow = new short[200];
        for (int j = 0; j < 200; j++) {
            wideCharRow[j] = (char) (j * 200);
            wideByteRow[j] = (byte) (j - 100);
            wideShortRow[j] = (short) (j * 150 - 15_000);
        }
        final char[][] multiChar = new char[8][64];
        final byte[][] multiByte = new byte[8][64];
        final short[][] multiShort = new short[8][64];
        for (int i = 0; i < 8; i++) {
            for (int j = 0; j < 64; j++) {
                multiChar[i][j] = (char) (i * 1000 + j);
                multiByte[i][j] = (byte) (i * 10 + j - 60);
                multiShort[i][j] = (short) (i * 1000 + j - 4000);
            }
        }
        for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
            under(mode, () -> {
                final IntMatrix ic = IntMatrix.from(new char[][] { wideCharRow });
                final IntMatrix ib = IntMatrix.from(new byte[][] { wideByteRow });
                final IntMatrix is = IntMatrix.from(new short[][] { wideShortRow });
                assertEquals(Character.MAX_VALUE, IntMatrix.from(new char[][] { { Character.MAX_VALUE } }).get(0, 0));
                assertEquals(Byte.MIN_VALUE, IntMatrix.from(new byte[][] { { Byte.MIN_VALUE } }).get(0, 0));
                assertEquals(Short.MIN_VALUE, IntMatrix.from(new short[][] { { Short.MIN_VALUE } }).get(0, 0));
                for (int j = 0; j < 200; j++) {
                    assertEquals(wideCharRow[j], ic.get(0, j));
                    assertEquals(wideByteRow[j], ib.get(0, j));
                    assertEquals(wideShortRow[j], is.get(0, j));
                }

                // Multi-row parallel & sequential from(char/byte/short) paths.
                final IntMatrix icMulti = IntMatrix.from(multiChar);
                final IntMatrix ibMulti = IntMatrix.from(multiByte);
                final IntMatrix isMulti = IntMatrix.from(multiShort);
                for (int i = 0; i < 8; i++) {
                    for (int j = 0; j < 64; j++) {
                        assertEquals(multiChar[i][j], icMulti.get(i, j));
                        assertEquals(multiByte[i][j], ibMulti.get(i, j));
                        assertEquals(multiShort[i][j], isMulti.get(i, j));
                    }
                }
            });
        }

        assertThrows(IllegalArgumentException.class, () -> IntMatrix.from(new byte[][] { null }));
        assertThrows(IllegalArgumentException.class, () -> IntMatrix.from(new short[][] { null }));
        assertThrows(IllegalArgumentException.class, () -> IntMatrix.from(new char[][] { null }));
        assertEquals(1, IntMatrix.from(new byte[1][0]).rowCount());
        assertEquals(0, IntMatrix.from(new byte[1][0]).columnCount());
        assertEquals(1, IntMatrix.from(new short[1][0]).rowCount());
        assertEquals(0, IntMatrix.from(new short[1][0]).columnCount());
        assertEquals(1, IntMatrix.from(new char[1][0]).rowCount());
        assertEquals(0, IntMatrix.from(new char[1][0]).columnCount());

        // Sequential multi-row IntMatrix.addExact (both valid and row-1 overflow).
        final IntMatrix addSeqA = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, 5, 6 }, { 7, 8, 9 } });
        final IntMatrix addSeqB = IntMatrix.wrap(new int[][] { { 10, 20, 30 }, { 40, 50, 60 }, { 70, 80, 90 } });
        assertEquals(IntMatrix.wrap(new int[][] { { 11, 22, 33 }, { 44, 55, 66 }, { 77, 88, 99 } }),
                under(ParallelMode.FORCE_OFF, () -> addSeqA.addExact(addSeqB)));
        final IntMatrix addSeqOverflow = IntMatrix.wrap(new int[][] { { 1, 2, 3 }, { 4, Integer.MAX_VALUE, 6 }, { 7, 8, 9 } });
        assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_OFF, () -> addSeqOverflow.addExact(addSeqB)));

        // 1x1 matrixMultiplyExact: "long overflow" must take priority over "integer overflow".
        final IntMatrix big1x5 = IntMatrix
                .wrap(new int[][] { { Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE } });
        final IntMatrix big5x1 = IntMatrix
                .wrap(new int[][] { { Integer.MAX_VALUE }, { Integer.MAX_VALUE }, { Integer.MAX_VALUE }, { Integer.MAX_VALUE }, { Integer.MAX_VALUE } });
        final ArithmeticException longOverflowEx = assertThrows(ArithmeticException.class, () -> big1x5.matrixMultiplyExact(big5x1));
        assertEquals("long overflow", longOverflowEx.getMessage());
        assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> big1x5.matrixMultiplyWidenedExact(big5x1)).getMessage());

        // 1x1 integer overflow (fits in long, overflows int).
        final ArithmeticException intOverflowEx = assertThrows(ArithmeticException.class,
                () -> IntMatrix.wrap(new int[][] { { 100_000 } }).matrixMultiplyExact(IntMatrix.wrap(new int[][] { { 100_000 } })));
        assertEquals("integer overflow", intOverflowEx.getMessage());

        // Multi-row exact multiply where row 0 has integer overflow and row 1 has long overflow -> "long overflow" wins!
        final IntMatrix mixedOverflowLeft = IntMatrix.wrap(
                new int[][] { { 100_000, 0, 0, 0, 0 }, { Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE } });
        final IntMatrix mixedOverflowRight = IntMatrix.wrap(new int[][] { { Integer.MAX_VALUE, 100_000 }, { Integer.MAX_VALUE, 0 }, { Integer.MAX_VALUE, 0 },
                { Integer.MAX_VALUE, 0 }, { Integer.MAX_VALUE, 0 } });
        assertEquals("long overflow", assertThrows(ArithmeticException.class, () -> mixedOverflowLeft.matrixMultiplyExact(mixedOverflowRight)).getMessage());

        // Direct small-heap test of IntMatrix.multiplyTiled & multiplyWidenedTiled (< 500 KiB on any CPU count),
        // exercising multi-tile i, j, k blocks, tail tiles, and zero rows deterministically.
        final int directM = 70;
        final int directK = 140;
        final int directN = 300;
        final int[][] dLeft = new int[directM][directK];
        final int[][] dRight = new int[directK][directN];
        final Random dRng = new Random(91);
        for (int i = 0; i < directM; i++) {
            if (i % 9 == 0) {
                continue; // zero row
            }
            for (int k = 0; k < directK; k++) {
                dLeft[i][k] = (k % 5 == 0) ? 0 : dRng.nextInt(200) - 100;
            }
        }
        for (int k = 0; k < directK; k++) {
            for (int j = 0; j < directN; j++) {
                dRight[k][j] = dRng.nextInt(200) - 100;
            }
        }
        final int[][] directTiledInt = IntMatrix.newRows(directM, directN);
        final long[][] directTiledLong = LongMatrix.newRows(directM, directN);
        IntMatrix.multiplyTiled(dLeft, dRight, directTiledInt, 0, directM, 0, directN, directK);
        IntMatrix.multiplyWidenedTiled(dLeft, dRight, directTiledLong, 0, directM, 0, directN, directK);
        final IntMatrix refDirectInt = under(ParallelMode.FORCE_OFF, () -> IntMatrix.wrap(dLeft).matrixMultiply(IntMatrix.wrap(dRight)));
        final LongMatrix refDirectLong = under(ParallelMode.FORCE_OFF, () -> IntMatrix.wrap(dLeft).matrixMultiplyWidened(IntMatrix.wrap(dRight)));
        assertEquals(refDirectInt, IntMatrix.wrap(directTiledInt));
        assertEquals(refDirectLong, LongMatrix.wrap(directTiledLong));

        // Parallel fallback branch: blockRows >= 32 && !shouldTileMatrixMultiply(...) (IntMatrix:4264 & 4442) at tiny heap (~128 KiB even on 64 cores).
        final int tiledRows = 32 * Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT;
        final int[][] tallTinyLeft = new int[tiledRows][4];
        final int[][] tinyRight = { { 1, 2, 3, 4 }, { 5, 6, 7, 8 }, { 9, 10, 11, 12 }, { 13, 14, 15, 16 } };
        for (int i = 0; i < tiledRows; i++) {
            tallTinyLeft[i][0] = i % 7;
            tallTinyLeft[i][3] = 1;
        }
        final IntMatrix tallTinyL = IntMatrix.wrap(tallTinyLeft);
        final IntMatrix tinyR = IntMatrix.wrap(tinyRight);
        final IntMatrix fallbackIntProd = under(ParallelMode.FORCE_ON, () -> tallTinyL.matrixMultiply(tinyR));
        final LongMatrix fallbackWideProd = under(ParallelMode.FORCE_ON, () -> tallTinyL.matrixMultiplyWidened(tinyR));
        assertEquals((0 % 7) * 1 + 13, fallbackIntProd.get(0, 0));
        assertEquals(((tiledRows - 1) % 7) * 4L + 16L, fallbackWideProd.get(tiledRows - 1, 3));

        // End-to-end parallel tiled dispatch (blockRows >= 32 && right >= 8 MiB): run sequentially (never holding both results
        // simultaneously) and gate on available heap so high-core / tight-heap CI hosts (e.g., 64 cores with -Xmx128m) cannot OOM.
        final int tiledInner = 2048;
        final int tiledCols = 1024; // 2048 * 1024 * 4 = 8 MiB == MATRIX_MULTIPLY_TILE_MIN_RIGHT_BYTES
        final long requiredIntHeap = ((long) tiledRows * tiledInner * Integer.BYTES) + ((long) tiledInner * tiledCols * Integer.BYTES)
                + ((long) tiledRows * tiledCols * Long.BYTES);
        if (Runtime.getRuntime().maxMemory() >= requiredIntHeap * 3L) {
            final int[][] sparseIntLeft = new int[tiledRows][tiledInner];
            final int[][] intRightData = new int[tiledInner][tiledCols];
            for (int j = 0; j < tiledCols; j++) {
                intRightData[0][j] = j + 1;
                intRightData[100][j] = (j % 7) - 3;
                intRightData[tiledInner - 1][j] = 100_000 + j;
            }
            for (int i = 0; i < tiledRows; i++) {
                sparseIntLeft[i][0] = (i % 5) + 1;
                sparseIntLeft[i][100] = -2;
                sparseIntLeft[i][tiledInner - 1] = 3;
            }
            final IntMatrix tiledIntL = IntMatrix.wrap(sparseIntLeft);
            final IntMatrix tiledIntR = IntMatrix.wrap(intRightData);

            IntMatrix tiledIntProd = under(ParallelMode.FORCE_ON, () -> tiledIntL.matrixMultiply(tiledIntR));
            for (final int i : new int[] { 0, 31, 32, tiledRows / 2, tiledRows - 1 }) {
                for (final int j : new int[] { 0, 127, 128, tiledCols - 1 }) {
                    final long expected = (long) sparseIntLeft[i][0] * intRightData[0][j] + (long) sparseIntLeft[i][100] * intRightData[100][j]
                            + (long) sparseIntLeft[i][tiledInner - 1] * intRightData[tiledInner - 1][j];
                    assertEquals((int) expected, tiledIntProd.get(i, j));
                }
            }
            tiledIntProd = null; // Release int result before allocating widened long result.

            final LongMatrix tiledIntWideProd = under(ParallelMode.FORCE_ON, () -> tiledIntL.matrixMultiplyWidened(tiledIntR));
            for (final int i : new int[] { 0, 31, 32, tiledRows / 2, tiledRows - 1 }) {
                for (final int j : new int[] { 0, 127, 128, tiledCols - 1 }) {
                    final long expected = (long) sparseIntLeft[i][0] * intRightData[0][j] + (long) sparseIntLeft[i][100] * intRightData[100][j]
                            + (long) sparseIntLeft[i][tiledInner - 1] * intRightData[tiledInner - 1][j];
                    assertEquals(expected, tiledIntWideProd.get(i, j));
                }
            }
        }

        // Matrix-vector exact (single-row skip-pack and multi-row >4096 inner dim).
        final int[][] vLeft = new int[5][5000];
        final int[][] vRight = new int[5000][1];
        for (int k = 0; k < 5000; k++) {
            vLeft[0][k] = 1;
            vLeft[1][k] = 0; // zero row
            vLeft[2][k] = (k % 5) - 2;
            vLeft[3][k] = 3;
            vLeft[4][k] = -1;
            vRight[k][0] = 2;
        }
        final IntMatrix ivLeft = IntMatrix.wrap(vLeft);
        final IntMatrix ivRight = IntMatrix.wrap(vRight);
        assertEquals(ivLeft.matrixMultiplyExact(ivRight), under(ParallelMode.FORCE_ON, () -> ivLeft.matrixMultiplyExact(ivRight)));
        assertEquals(10_000, ivLeft.copyRows(0, 1).matrixMultiplyExact(ivRight).get(0, 0));
    }

    @Test
    void longMatrix160BitCarry2EdgeCasesAndFromOverloadsAndOuterZero() {
        // Construct dot-product terms that specifically trigger unsigned carry-out from sumHi1 + carry0 (sumHi1 == -1L && carry0 == 1L)
        // in 160-bit exact accumulation:
        // Term 0: (-1L) * (1L) = -1 -> (top=-1, hi=-1, lo=-1)
        // Term 1: (1L << 32) * (1L << 32) = 2^64 -> hi=+1, lo=0 -> triggers carry from hi = -1 + 1? Better:
        // Term 0: (-1L << 32) * (1L << 32) = -2^64 -> (top=-1, hi=-1, lo=0)
        // Term 1: (1L << 32) * (1L << 32) -> wait: we need lo overflow (carry0 == 1L) WHILE sumHi1 == -1L!
        // Let's pick exact 128-bit terms:
        //   p0 = -(2^64 + 1) = (-1L) * ... -> e.g. (-1L) * 1L => (hi=-1, lo=0xFFFF_FFFF_FFFF_FFFF)
        //   p1 = +1L * 1L => (hi=0, lo=1)
        //   lo0 + lo1 = 0xFFFF_FFFF_FFFF_FFFF + 1 = 0 with carry0 = 1!
        //   sumHi1 = hi0 + hi1 = -1L + 0L = -1L!
        //   newHi = sumHi1 + carry0 = -1L + 1L = 0L!
        //   carry2 = (sumHi1 & ~newHi) >>> 63 = (-1L & ~0L) >>> 63 = 1L!
        //   top = -1L + 0L + 0L + carry2(=1L) = 0L -> exact total = 0!
        // And repeat with large magnitudes (+/- 2^62 * +/- 2^62 = +/- 2^124) cancelling back into Long.MAX_VALUE / Long.MIN_VALUE!
        final long[] leftVec = { -1L, 1L, -(1L << 62), 1L << 62, Long.MIN_VALUE, Long.MIN_VALUE, Long.MAX_VALUE, -Long.MAX_VALUE, -3L, 3L, Long.MAX_VALUE };
        final long[] rightVec = { 1L, 1L, 1L << 62, 1L << 62, -2L, 2L, Long.MAX_VALUE, Long.MAX_VALUE, 1L, 1L, 1L };
        // Exact BigInteger reference: should equal Long.MAX_VALUE exactly!
        BigInteger exactSum = BigInteger.ZERO;
        for (int k = 0; k < leftVec.length; k++) {
            exactSum = exactSum.add(BigInteger.valueOf(leftVec[k]).multiply(BigInteger.valueOf(rightVec[k])));
        }
        assertEquals(BigInteger.valueOf(Long.MAX_VALUE), exactSum);

        // 1. 1xK * Kx1 (multiplyExactVectorCell)
        final long[][] rightCol = new long[rightVec.length][1];
        for (int k = 0; k < rightVec.length; k++) {
            rightCol[k][0] = rightVec[k];
        }
        final LongMatrix rColMat = LongMatrix.wrap(rightCol);
        assertEquals(Long.MAX_VALUE, LongMatrix.wrap(new long[][] { leftVec }).matrixMultiplyExact(rColMat).get(0, 0));

        // 2. 4xK * Kx1 (multiplyExactPackedVectorCell, sequential and parallel)
        final long[][] fourRows = new long[4][leftVec.length];
        fourRows[0] = leftVec.clone();
        fourRows[1] = new long[leftVec.length]; // zero row
        fourRows[2] = leftVec.clone();
        fourRows[2][leftVec.length - 1] = Long.MIN_VALUE; // exact total = Long.MIN_VALUE
        fourRows[3] = leftVec.clone();
        final LongMatrix mFour = LongMatrix.wrap(fourRows);
        for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
            final LongMatrix res = under(mode, () -> mFour.matrixMultiplyExact(rColMat));
            assertEquals(Long.MAX_VALUE, res.get(0, 0));
            assertEquals(0L, res.get(1, 0));
            assertEquals(Long.MIN_VALUE, res.get(2, 0));
            assertEquals(Long.MAX_VALUE, res.get(3, 0));
        }

        // 3. 4xK * Kx4 (accumulateExactRow) and 4. 32xK * Kx32 (accumulateExactRowBand in parallel)
        final long[][] right4 = new long[rightVec.length][4];
        for (int k = 0; k < rightVec.length; k++) {
            for (int j = 0; j < 4; j++) {
                right4[k][j] = rightVec[k];
            }
        }
        final LongMatrix r4Mat = LongMatrix.wrap(right4);
        final LongMatrix exact4x4 = mFour.matrixMultiplyExact(r4Mat);
        for (int j = 0; j < 4; j++) {
            assertEquals(Long.MAX_VALUE, exact4x4.get(0, j));
            assertEquals(0L, exact4x4.get(1, j));
            assertEquals(Long.MIN_VALUE, exact4x4.get(2, j));
        }

        final long[][] left32 = new long[32][leftVec.length];
        final long[][] right32 = new long[rightVec.length][32];
        for (int i = 0; i < 32; i++) {
            left32[i] = i % 2 == 0 ? leftVec.clone() : new long[leftVec.length];
        }
        for (int k = 0; k < rightVec.length; k++) {
            Arrays.fill(right32[k], rightVec[k]);
        }
        final LongMatrix exact32Par = under(ParallelMode.FORCE_ON, () -> LongMatrix.wrap(left32).matrixMultiplyExact(LongMatrix.wrap(right32)));
        for (int i = 0; i < 32; i++) {
            assertEquals(i % 2 == 0 ? Long.MAX_VALUE : 0L, exact32Par.get(i, 31));
        }

        // Pushing +1 over Long.MAX_VALUE overflows cleanly across ALL 4 exact kernels:
        // 1) 1xK * Kx1 scalar vector, 2) 4xK * Kx1 packed vector (seq & par), 3) 4xK * Kx4 row, 4) 32xK * Kx32 parallel band.
        final long[] overflowLeft = Arrays.copyOf(leftVec, leftVec.length + 1);
        final long[][] overflowRightCol = new long[rightVec.length + 1][1];
        overflowLeft[leftVec.length] = 1L;
        for (int k = 0; k < rightVec.length; k++) {
            overflowRightCol[k][0] = rightVec[k];
        }
        overflowRightCol[rightVec.length][0] = 1L;
        final LongMatrix ovfRCol = LongMatrix.wrap(overflowRightCol);

        // Kernel 1: 1xK * Kx1
        assertThrows(ArithmeticException.class, () -> LongMatrix.wrap(new long[][] { overflowLeft }).matrixMultiplyExact(ovfRCol));

        // Kernel 2: 4xK * Kx1 (row 2 overflows) in sequential and parallel
        final long[][] ovfFour = new long[4][overflowLeft.length];
        ovfFour[0] = Arrays.copyOf(leftVec, overflowLeft.length);
        ovfFour[1] = new long[overflowLeft.length];
        ovfFour[2] = overflowLeft.clone();
        ovfFour[3] = Arrays.copyOf(leftVec, overflowLeft.length);
        final LongMatrix ovfFourMat = LongMatrix.wrap(ovfFour);
        assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_OFF, () -> ovfFourMat.matrixMultiplyExact(ovfRCol)));
        assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_ON, () -> ovfFourMat.matrixMultiplyExact(ovfRCol)));

        // Kernel 3: 4xK * Kx4 (sequential accumulateExactRow)
        final long[][] ovfRight4 = new long[overflowRightCol.length][4];
        for (int k = 0; k < overflowRightCol.length; k++) {
            Arrays.fill(ovfRight4[k], overflowRightCol[k][0]);
        }
        assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_OFF, () -> ovfFourMat.matrixMultiplyExact(LongMatrix.wrap(ovfRight4))));

        // Kernel 4: 32xK * Kx32 (parallel accumulateExactRowBand)
        final long[][] ovfLeft32 = new long[32][overflowLeft.length];
        final long[][] ovfRight32 = new long[overflowRightCol.length][32];
        for (int i = 0; i < 32; i++) {
            ovfLeft32[i] = i == 17 ? overflowLeft.clone() : Arrays.copyOf(leftVec, overflowLeft.length);
        }
        for (int k = 0; k < overflowRightCol.length; k++) {
            Arrays.fill(ovfRight32[k], overflowRightCol[k][0]);
        }
        assertThrows(ArithmeticException.class,
                () -> under(ParallelMode.FORCE_ON, () -> LongMatrix.wrap(ovfLeft32).matrixMultiplyExact(LongMatrix.wrap(ovfRight32))));

        // End-to-end parallel packed exact-vector overflow test (~4 MiB); deterministic mid-execution
        // cancellation is verified directly against multiplyExactPackedVectorBlock below.
        final int packedCancelRows = 4096;
        final int packedCancelK = 128;
        final long[][] packedCancelLeft = new long[packedCancelRows][packedCancelK];
        final long[][] packedCancelRight = new long[packedCancelK][1];
        for (int k = 0; k < packedCancelK; k++) {
            packedCancelRight[k][0] = 2L;
        }
        for (int i = 0; i < packedCancelRows; i++) {
            Arrays.fill(packedCancelLeft[i], 1L);
        }
        packedCancelLeft[packedCancelRows / 2][0] = Long.MAX_VALUE;
        assertThrows(ArithmeticException.class,
                () -> under(ParallelMode.FORCE_ON, () -> LongMatrix.wrap(packedCancelLeft).matrixMultiplyExact(LongMatrix.wrap(packedCancelRight))));

        // Large-inner-dimension (> MATRIX_VECTOR_CHUNK = 65536) LongMatrix exact-vector fallback (non-packed path, seq & par overflow).
        final int largeK = 65_540;
        final int exactProcs = Math.min(Runtime.getRuntime().availableProcessors(), Matrices.MATRIX_MULTIPLY_EXACT_MAX_WORKERS);
        final int desiredUnpackedRows = Math.max(32, 12 * exactProcs + 4); // >= 3 rows per block in ExactBandScheduler
        final long unpackedBytes = (long) desiredUnpackedRows * largeK * Long.BYTES;
        final int unpackedCancelRows = Runtime.getRuntime().maxMemory() >= unpackedBytes * 4L ? desiredUnpackedRows : 32;
        final long[][] longBigLeft = new long[unpackedCancelRows][largeK];
        final long[][] longBigVec = new long[largeK][1];
        for (int k = 0; k < largeK; k++) {
            longBigVec[k][0] = 1L;
        }
        longBigLeft[0][0] = 7L;
        longBigLeft[0][largeK - 1] = 11L;
        longBigLeft[2][30_000] = -5L;
        longBigLeft[3][largeK - 1] = Long.MAX_VALUE;
        for (int i = 4; i < unpackedCancelRows; i++) {
            Arrays.fill(longBigLeft[i], 1L);
        }
        final LongMatrix lmBigSmallL = LongMatrix.wrap(Arrays.copyOf(longBigLeft, 4));
        final LongMatrix lmBigR = LongMatrix.wrap(longBigVec);
        final LongMatrix lmBigSeq = under(ParallelMode.FORCE_OFF, () -> lmBigSmallL.matrixMultiplyExact(lmBigR));
        final LongMatrix lmBigPar = under(ParallelMode.FORCE_ON, () -> lmBigSmallL.matrixMultiplyExact(lmBigR));
        assertEquals(LongMatrix.wrap(new long[][] { { 18L }, { 0L }, { -5L }, { Long.MAX_VALUE } }), lmBigSeq);
        assertEquals(lmBigSeq, lmBigPar);
        // Sequential overflow on the 4-row slice.
        longBigLeft[1][0] = Long.MAX_VALUE;
        longBigLeft[1][1] = 1L;
        assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_OFF, () -> lmBigSmallL.matrixMultiplyExact(lmBigR)));
        // End-to-end parallel overflow on the full unpacked matrix; deterministic sibling cancellation is verified below.
        longBigLeft[1][0] = 1L;
        longBigLeft[unpackedCancelRows / 2][0] = Long.MAX_VALUE;
        assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_ON, () -> LongMatrix.wrap(longBigLeft).matrixMultiplyExact(lmBigR)));

        // Deterministic (timing-independent) cancellation verification for both LongMatrix exact-vector block helpers:
        // covers pre-entry cancellation, cancellation after 1 and 3 rows, sibling-overflow cancellation sharing the
        // same AtomicBoolean, nonzero fromRowIndex, normal completion, and local overflow after valid rows.
        final long[][] detRows = new long[][] { { 0L, 0L }, { 1L, 2L }, { 2L, 3L }, { 3L, 4L }, { 4L, 5L }, { 5L, 6L }, { 6L, 7L } };
        final long[][] detOvfRows = new long[][] { { 0L, 0L }, { 1L, 2L }, { Long.MAX_VALUE, 1L }, { 3L, 4L } };
        final long[] detRhsPacked = new long[] { 2L, 3L };
        final long[][] detRhsCol = new long[][] { { 2L }, { 3L } };
        final long[] detExpected = new long[] { 0L, 8L, 13L, 18L, 23L, 28L, 33L };

        for (final boolean packed : new boolean[] { true, false }) {
            // 1. Cancellation before first row (both 7-arg pre-set AtomicBoolean and 8-arg BooleanSupplier).
            final long[][] preOut7 = new long[7][];
            preOut7[0] = new long[] { 0L };
            if (packed) {
                LongMatrix.multiplyExactPackedVectorBlock(detRows, detRhsPacked, 2, preOut7, 0, 6, new AtomicBoolean(true));
            } else {
                LongMatrix.multiplyExactVectorBlock(detRows, detRhsCol, 2, preOut7, 0, 6, new AtomicBoolean(true));
            }
            for (int r = 1; r <= 6; r++) {
                assertNull(preOut7[r]);
            }

            // 2. Cancellation after 1 completed row (fails if !cancelled.getAsBoolean() is hoisted outside the row loop).
            final long[][] afterOneOut = new long[7][];
            afterOneOut[0] = new long[] { 0L };
            final AtomicBoolean afterOneFlag = new AtomicBoolean(false);
            final BooleanSupplier cancelAfterOne = cancelOnCheck(afterOneFlag, 2);
            if (packed) {
                LongMatrix.multiplyExactPackedVectorBlock(detRows, detRhsPacked, 2, afterOneOut, 0, 4, afterOneFlag, cancelAfterOne);
            } else {
                LongMatrix.multiplyExactVectorBlock(detRows, detRhsCol, 2, afterOneOut, 0, 4, afterOneFlag, cancelAfterOne);
            }
            assertTrue(afterOneFlag.get());
            assertArrayEquals(new long[] { detExpected[1] }, afterOneOut[1]);
            for (int r = 2; r <= 6; r++) {
                assertNull(afterOneOut[r]);
            }

            // 3. Cancellation after 3 completed rows preserves completed prefix and leaves trailing rows null.
            final long[][] afterThreeOut = new long[7][];
            afterThreeOut[0] = new long[] { 0L };
            final AtomicBoolean afterThreeFlag = new AtomicBoolean(false);
            final BooleanSupplier cancelAfterThree = cancelOnCheck(afterThreeFlag, 4);
            if (packed) {
                LongMatrix.multiplyExactPackedVectorBlock(detRows, detRhsPacked, 2, afterThreeOut, 0, 6, afterThreeFlag, cancelAfterThree);
            } else {
                LongMatrix.multiplyExactVectorBlock(detRows, detRhsCol, 2, afterThreeOut, 0, 6, afterThreeFlag, cancelAfterThree);
            }
            assertTrue(afterThreeFlag.get());
            for (int r = 1; r <= 3; r++) {
                assertArrayEquals(new long[] { detExpected[r] }, afterThreeOut[r]);
            }
            for (int r = 4; r <= 6; r++) {
                assertNull(afterThreeOut[r]);
            }

            // 4. Cancellation by a sibling worker following overflow on the shared AtomicBoolean between rows.
            final long[][] activeOut = new long[7][];
            activeOut[0] = new long[] { 0L };
            final long[][] siblingOut = new long[4][];
            siblingOut[0] = new long[] { 0L };
            final AtomicBoolean sharedFailed = new AtomicBoolean(false);
            final AtomicInteger activeChecks = new AtomicInteger();
            final BooleanSupplier triggerSiblingOverflowOnSecondRow = () -> {
                if (activeChecks.incrementAndGet() == 2) {
                    assertThrows(ArithmeticException.class, () -> {
                        if (packed) {
                            LongMatrix.multiplyExactPackedVectorBlock(detOvfRows, detRhsPacked, 2, siblingOut, 0, 3, sharedFailed);
                        } else {
                            LongMatrix.multiplyExactVectorBlock(detOvfRows, detRhsCol, 2, siblingOut, 0, 3, sharedFailed);
                        }
                    });
                    assertTrue(sharedFailed.get());
                }
                return sharedFailed.get();
            };
            if (packed) {
                LongMatrix.multiplyExactPackedVectorBlock(detRows, detRhsPacked, 2, activeOut, 0, 4, sharedFailed, triggerSiblingOverflowOnSecondRow);
            } else {
                LongMatrix.multiplyExactVectorBlock(detRows, detRhsCol, 2, activeOut, 0, 4, sharedFailed, triggerSiblingOverflowOnSecondRow);
            }
            assertTrue(sharedFailed.get());
            assertArrayEquals(new long[] { detExpected[1] }, activeOut[1]);
            assertNull(activeOut[2]);
            assertNull(activeOut[3]);
            assertNull(activeOut[4]);
            assertArrayEquals(new long[] { detExpected[1] }, siblingOut[1]);
            assertNull(siblingOut[2]);
            assertNull(siblingOut[3]);

            // 5. Cancellation with nonzero fromRowIndex leaves rows outside [fromRowIndex + 1, toRowIndex + 1) untouched.
            final long[][] offsetOut = new long[7][];
            final long[] sentinel0 = new long[] { -1L };
            final long[] sentinel1 = new long[] { -2L };
            final long[] sentinel2 = new long[] { -3L };
            offsetOut[0] = sentinel0;
            offsetOut[1] = sentinel1;
            offsetOut[2] = sentinel2;
            final AtomicBoolean offsetFlag = new AtomicBoolean(false);
            final BooleanSupplier cancelOffsetAfterOne = cancelOnCheck(offsetFlag, 2);
            if (packed) {
                LongMatrix.multiplyExactPackedVectorBlock(detRows, detRhsPacked, 2, offsetOut, 2, 6, offsetFlag, cancelOffsetAfterOne);
            } else {
                LongMatrix.multiplyExactVectorBlock(detRows, detRhsCol, 2, offsetOut, 2, 6, offsetFlag, cancelOffsetAfterOne);
            }
            assertSame(sentinel0, offsetOut[0]);
            assertSame(sentinel1, offsetOut[1]);
            assertSame(sentinel2, offsetOut[2]);
            assertArrayEquals(new long[] { detExpected[3] }, offsetOut[3]);
            assertNull(offsetOut[4]);
            assertNull(offsetOut[5]);
            assertNull(offsetOut[6]);

            // 6. Normal completion populates every assigned row without setting failed.
            final long[][] okOut = new long[7][];
            okOut[0] = new long[] { 0L };
            final AtomicBoolean okFlag = new AtomicBoolean(false);
            if (packed) {
                LongMatrix.multiplyExactPackedVectorBlock(detRows, detRhsPacked, 2, okOut, 0, 6, okFlag);
            } else {
                LongMatrix.multiplyExactVectorBlock(detRows, detRhsCol, 2, okOut, 0, 6, okFlag);
            }
            assertFalse(okFlag.get());
            for (int r = 1; r <= 6; r++) {
                assertArrayEquals(new long[] { detExpected[r] }, okOut[r]);
            }

            // 7. Local overflow after valid row preserves prefix, sets failed=true, propagates exception, leaves trailing rows null.
            final long[][] ovfOut = new long[4][];
            ovfOut[0] = new long[] { 0L };
            final AtomicBoolean ovfFlag = new AtomicBoolean(false);
            assertThrows(ArithmeticException.class, () -> {
                if (packed) {
                    LongMatrix.multiplyExactPackedVectorBlock(detOvfRows, detRhsPacked, 2, ovfOut, 0, 3, ovfFlag);
                } else {
                    LongMatrix.multiplyExactVectorBlock(detOvfRows, detRhsCol, 2, ovfOut, 0, 3, ovfFlag);
                }
            });
            assertTrue(ovfFlag.get());
            assertArrayEquals(new long[] { detExpected[1] }, ovfOut[1]);
            assertNull(ovfOut[2]);
            assertNull(ovfOut[3]);
        }

        // Direct small-heap test of LongMatrix.multiplyUncheckedTiled (< 500 KiB on any CPU count).
        final int lDirectM = 70;
        final int lDirectK = 140;
        final int lDirectN = 200;
        final long[][] ldLeft = new long[lDirectM][lDirectK];
        final long[][] ldRight = new long[lDirectK][lDirectN];
        final Random ldRng = new Random(93);
        for (int i = 0; i < lDirectM; i++) {
            if (i % 7 == 0) {
                continue;
            }
            for (int k = 0; k < lDirectK; k++) {
                ldLeft[i][k] = (k % 4 == 0) ? 0L : ldRng.nextInt(500) - 250;
            }
        }
        for (int k = 0; k < lDirectK; k++) {
            for (int j = 0; j < lDirectN; j++) {
                ldRight[k][j] = ldRng.nextInt(500) - 250;
            }
        }
        final long[][] ldTiledOut = LongMatrix.newRows(lDirectM, lDirectN);
        LongMatrix.multiplyUncheckedTiled(ldLeft, ldRight, ldTiledOut, 0, lDirectM, 0, lDirectN, lDirectK);
        assertEquals(under(ParallelMode.FORCE_OFF, () -> LongMatrix.wrap(ldLeft).matrixMultiply(LongMatrix.wrap(ldRight))), LongMatrix.wrap(ldTiledOut));

        // Parallel fallback branch: blockRows >= 32 && !shouldTileMatrixMultiply(...) (LongMatrix:4254) at tiny heap (~256 KiB even on 64 cores).
        final int lTiledRows = 32 * Matrices.MATRIX_MULTIPLY_TARGET_TASK_COUNT;
        final long[][] lTallTinyLeft = new long[lTiledRows][4];
        final long[][] lTinyRight = { { 1L, 2L, 3L, 4L }, { 5L, 6L, 7L, 8L }, { 9L, 10L, 11L, 12L }, { 13L, 14L, 15L, 16L } };
        for (int i = 0; i < lTiledRows; i++) {
            lTallTinyLeft[i][0] = i % 5;
            lTallTinyLeft[i][3] = 1L;
        }
        final LongMatrix lFallbackProd = under(ParallelMode.FORCE_ON, () -> LongMatrix.wrap(lTallTinyLeft).matrixMultiply(LongMatrix.wrap(lTinyRight)));
        assertEquals(13L, lFallbackProd.get(0, 0));
        assertEquals(((lTiledRows - 1) % 5) * 4L + 16L, lFallbackProd.get(lTiledRows - 1, 3));

        // End-to-end parallel tiled LongMatrix.matrixMultiply (blockRows >= 32 && right >= 3 MiB), heap-guarded for tight CI heaps.
        final int lTiledInner = 768;
        final int lTiledCols = 512; // 768 * 512 * 8 = 3 MiB == MATMUL_TILE_MIN_RIGHT_BYTES
        final long requiredLongHeap = ((long) lTiledRows * lTiledInner * Long.BYTES) + ((long) lTiledInner * lTiledCols * Long.BYTES)
                + ((long) lTiledRows * lTiledCols * Long.BYTES);
        if (Runtime.getRuntime().maxMemory() >= requiredLongHeap * 3L) {
            final long[][] sparseLongLeft = new long[lTiledRows][lTiledInner];
            final long[][] longRightData = new long[lTiledInner][lTiledCols];
            for (int j = 0; j < lTiledCols; j++) {
                longRightData[0][j] = j + 1L;
                longRightData[128][j] = (j % 5) - 2L;
                longRightData[lTiledInner - 1][j] = 1_000_000L + j;
            }
            for (int i = 0; i < lTiledRows; i++) {
                sparseLongLeft[i][0] = (i % 7) + 1L;
                sparseLongLeft[i][128] = -3L;
                sparseLongLeft[i][lTiledInner - 1] = 2L;
            }
            final LongMatrix tiledLongProd = under(ParallelMode.FORCE_ON, () -> LongMatrix.wrap(sparseLongLeft).matrixMultiply(LongMatrix.wrap(longRightData)));
            for (final int i : new int[] { 0, 31, 32, lTiledRows - 1 }) {
                for (final int j : new int[] { 0, 127, 128, lTiledCols - 1 }) {
                    final long expected = sparseLongLeft[i][0] * longRightData[0][j] + sparseLongLeft[i][128] * longRightData[128][j]
                            + sparseLongLeft[i][lTiledInner - 1] * longRightData[lTiledInner - 1][j];
                    assertEquals(expected, tiledLongProd.get(i, j));
                }
            }
        }

        // Sequential multi-row LongMatrix.addExact & subtractExact (both valid and row-1 overflow).
        final LongMatrix lSeqA = LongMatrix.wrap(new long[][] { { 10L, 20L }, { 30L, 40L }, { 50L, 60L } });
        final LongMatrix lSeqB = LongMatrix.wrap(new long[][] { { 1L, 2L }, { 3L, 4L }, { 5L, 6L } });
        assertEquals(LongMatrix.wrap(new long[][] { { 11L, 22L }, { 33L, 44L }, { 55L, 66L } }), under(ParallelMode.FORCE_OFF, () -> lSeqA.addExact(lSeqB)));
        assertEquals(LongMatrix.wrap(new long[][] { { 9L, 18L }, { 27L, 36L }, { 45L, 54L } }),
                under(ParallelMode.FORCE_OFF, () -> lSeqA.subtractExact(lSeqB)));
        final LongMatrix lAddOvf = LongMatrix.wrap(new long[][] { { 10L, 20L }, { 30L, Long.MAX_VALUE }, { 50L, 60L } });
        final LongMatrix lSubOvf = LongMatrix.wrap(new long[][] { { 10L, 20L }, { 30L, Long.MIN_VALUE }, { 50L, 60L } });
        assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_OFF, () -> lAddOvf.addExact(lSeqB)));
        assertThrows(ArithmeticException.class, () -> under(ParallelMode.FORCE_OFF, () -> lSubOvf.subtractExact(lSeqB)));

        // All-zero outer product exact succeeds without overflow even against Long.MAX_VALUE.
        final LongMatrix zeroOuter = LongMatrix.wrap(new long[5][1]).matrixMultiplyExact(LongMatrix.wrap(new long[][] { { Long.MAX_VALUE, Long.MIN_VALUE } }));
        assertEquals(LongMatrix.wrap(new long[5][2]), zeroOuter);

        // LongMatrix.from(int/char/byte/short) 1-row and parallel.
        assertEquals(LongMatrix.wrap(new long[][] { { Integer.MIN_VALUE, Integer.MAX_VALUE } }),
                under(ParallelMode.FORCE_ON, () -> LongMatrix.from(new int[][] { { Integer.MIN_VALUE, Integer.MAX_VALUE } })));
        assertEquals(LongMatrix.wrap(new long[][] { { 0L, 65535L } }),
                under(ParallelMode.FORCE_ON, () -> LongMatrix.from(new char[][] { { 0, Character.MAX_VALUE } })));
        assertEquals(LongMatrix.wrap(new long[][] { { -128L, 127L } }),
                under(ParallelMode.FORCE_ON, () -> LongMatrix.from(new byte[][] { { Byte.MIN_VALUE, Byte.MAX_VALUE } })));
        assertEquals(LongMatrix.wrap(new long[][] { { -32768L, 32767L } }),
                under(ParallelMode.FORCE_ON, () -> LongMatrix.from(new short[][] { { Short.MIN_VALUE, Short.MAX_VALUE } })));
    }

    // ==================== 8. FloatMatrix ====================

    @Test
    void floatMatrixWidenedArithmeticMatrixVectorParityAndNegativeZeroRepeat() {
        // addWidened & subtractWidened preserve >24-bit precision.
        final FloatMatrix a = FloatMatrix.wrap(new float[][] { { 16_777_216.0f, Float.POSITIVE_INFINITY }, { -0.0f, Float.NaN } });
        final FloatMatrix b = FloatMatrix.wrap(new float[][] { { 1.0f, Float.NEGATIVE_INFINITY }, { -0.0f, 2.0f } });

        // Empty-shape FloatMatrix widened add/subtract preserve exact degenerate shapes and share DoubleMatrix.empty() for 0x0.
        assertSame(DoubleMatrix.empty(), FloatMatrix.empty().addWidened(FloatMatrix.empty()));
        assertSame(DoubleMatrix.empty(), FloatMatrix.empty().subtractWidened(FloatMatrix.empty()));
        final FloatMatrix f0x3 = FloatMatrix.empty().resize(0, 3);
        final FloatMatrix f3x0 = FloatMatrix.empty().resize(3, 0);
        assertEquals(0, f0x3.addWidened(f0x3).rowCount());
        assertEquals(3, f0x3.addWidened(f0x3).columnCount());
        assertEquals(3, f3x0.subtractWidened(f3x0).rowCount());
        assertEquals(0, f3x0.subtractWidened(f3x0).columnCount());

        for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
            under(mode, () -> {
                final DoubleMatrix sum = a.addWidened(b);
                final DoubleMatrix refSum = a.toDoubleMatrix().add(b.toDoubleMatrix());
                assertEquals(16_777_217.0d, sum.get(0, 0));
                assertDoubleMatricesEqualByLongBits(refSum, sum);

                final DoubleMatrix diff = a.subtractWidened(b);
                final DoubleMatrix refDiff = a.toDoubleMatrix().subtract(b.toDoubleMatrix());
                assertEquals(16_777_215.0d, diff.get(0, 0));
                assertDoubleMatricesEqualByLongBits(refDiff, diff);
            });
        }

        // matrixMultiplyWidened bitwise parity with toDoubleMatrix().matrixMultiply(...) including NaN/Inf/0*Inf/-0.0f and >4096 inner dim.
        final Random rng = new Random(77);
        for (final int[] dims : new int[][] { { 1, 5000, 1 }, { 7, 5000, 1 }, { 9, 64, 13 }, { 3, 0, 4 }, { 0, 5, 3 }, { 0, 0, 0 } }) {
            final int m = dims[0];
            final int k = dims[1];
            final int n = dims[2];
            final float[][] lhs = new float[m][k];
            final float[][] rhs = new float[k][n];
            for (int i = 0; i < m; i++) {
                for (int t = 0; t < k; t++) {
                    lhs[i][t] = (rng.nextFloat() - 0.5f) * 100f;
                }
            }
            for (int t = 0; t < k; t++) {
                for (int j = 0; j < n; j++) {
                    rhs[t][j] = (rng.nextFloat() - 0.5f) * 100f;
                }
            }
            if (m > 0 && k > 2 && n > 0) {
                lhs[0][0] = 0.0f;
                rhs[0][0] = Float.POSITIVE_INFINITY; // 0 * Inf = NaN must NOT be skipped!
                if (m > 1) {
                    lhs[1][1] = -0.0f;
                    rhs[1][0] = 0.0f;
                }
            }

            final FloatMatrix fmL = m == 0 ? FloatMatrix.empty().resize(0, k) : FloatMatrix.wrap(lhs);
            final FloatMatrix fmR = k == 0 ? FloatMatrix.empty().resize(0, n) : FloatMatrix.wrap(rhs);
            final DoubleMatrix refWide = fmL.toDoubleMatrix().matrixMultiply(fmR.toDoubleMatrix());

            for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
                assertDoubleMatricesEqualByLongBits(refWide, under(mode, () -> fmL.matrixMultiplyWidened(fmR)));

                // Also verify float matrixMultiply chunk-packed 4-row-unrolled matrix-vector is 100% IEEE-754 bit-identical to naive ascending-k!
                final FloatMatrix prod = under(mode, () -> fmL.matrixMultiply(fmR));
                if (n == 1 && m > 0 && k > 0) {
                    for (int i = 0; i < m; i++) {
                        float expected = 0.0f;
                        for (int t = 0; t < k; t++) {
                            expected += lhs[i][t] * rhs[t][0];
                        }
                        assertEquals(Float.floatToRawIntBits(expected), Float.floatToRawIntBits(prod.get(i, 0)),
                                "Bitwise mismatch at row " + i + " for shape " + Arrays.toString(dims));
                    }
                }
            }
        }

        // Null and shape checks for widened float ops.
        assertThrows(IllegalArgumentException.class, () -> a.addWidened(null));
        assertThrows(IllegalArgumentException.class, () -> a.subtractWidened(null));
        assertThrows(IllegalArgumentException.class, () -> a.matrixMultiplyWidened(null));
        assertThrows(IllegalArgumentException.class, () -> a.addWidened(FloatMatrix.wrap(new float[][] { { 1f } })));
        assertThrows(IllegalArgumentException.class, () -> a.matrixMultiplyWidened(FloatMatrix.wrap(new float[][] { { 1f } })));

        // repeatElements preserves -0.0f sign bit even when columnRepeats > 8!
        final FloatMatrix signedZeros = FloatMatrix.wrap(new float[][] { { -0.0f, 0.0f, 1.5f } });
        for (final int rep : new int[] { 3, 16 }) {
            final FloatMatrix repeated = signedZeros.repeatElements(2, rep);
            for (int j = 0; j < rep; j++) {
                assertEquals(Float.floatToRawIntBits(-0.0f), Float.floatToRawIntBits(repeated.get(1, j)));
                assertEquals(Float.floatToRawIntBits(0.0f), Float.floatToRawIntBits(repeated.get(1, rep + j)));
                assertEquals(1.5f, repeated.get(1, 2 * rep + j));
            }
        }

        // unbox with nulls in sequential and parallel.
        final Matrix<Float> boxedWithNulls = Matrix.wrap(Float.class, new Float[][] { { 1.5f, null }, { null, -2.5f } });
        assertEquals(FloatMatrix.wrap(new float[][] { { 1.5f, 0f }, { 0f, -2.5f } }), under(ParallelMode.FORCE_ON, () -> FloatMatrix.unbox(boxedWithNulls)));
    }

    // ==================== 9. DoubleMatrix ====================

    @Test
    void doubleMatrixFromByteShortCharMatrixVectorParityAndNegativeZeroRepeat() {
        // from(byte[]...), from(short[]...), from(char[]...): extremes, 1-row, multi-row, degenerate, parallel, independence.
        final byte[][] bData = { { Byte.MIN_VALUE, -1, 0, Byte.MAX_VALUE }, { 10, 20, 30, 40 } };
        final short[][] sData = { { Short.MIN_VALUE, -1, 0, Short.MAX_VALUE }, { 100, 200, 300, 400 } };
        final char[][] cData = { { 0, 'A', 1000, Character.MAX_VALUE }, { '0', 'Z', 500, 65534 } };

        for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
            under(mode, () -> {
                final DoubleMatrix db = DoubleMatrix.from(bData);
                final DoubleMatrix ds = DoubleMatrix.from(sData);
                final DoubleMatrix dc = DoubleMatrix.from(cData);
                assertEquals(-128.0d, db.get(0, 0));
                assertEquals(127.0d, db.get(0, 3));
                assertEquals(-32768.0d, ds.get(0, 0));
                assertEquals(32767.0d, ds.get(0, 3));
                assertEquals(0.0d, dc.get(0, 0));
                assertEquals(65535.0d, dc.get(0, 3));

                // 1-row fast path
                assertEquals(-128.0d, DoubleMatrix.from(new byte[][] { bData[0] }).get(0, 0));
                assertEquals(-32768.0d, DoubleMatrix.from(new short[][] { sData[0] }).get(0, 0));
                assertEquals(65535.0d, DoubleMatrix.from(new char[][] { cData[0] }).get(0, 3));
            });
        }

        // Empty and degenerate shapes + validation.
        assertSame(DoubleMatrix.empty(), DoubleMatrix.from(new byte[0][]));
        assertSame(DoubleMatrix.empty(), DoubleMatrix.from(new short[0][]));
        assertSame(DoubleMatrix.empty(), DoubleMatrix.from(new char[0][]));
        assertEquals(2, DoubleMatrix.from(new byte[2][0]).rowCount());
        assertEquals(0, DoubleMatrix.from(new byte[2][0]).columnCount());
        assertEquals(1, DoubleMatrix.from(new short[1][0]).rowCount());
        assertEquals(1, DoubleMatrix.from(new char[1][0]).rowCount());

        assertThrows(IllegalArgumentException.class, () -> DoubleMatrix.from((byte[][]) null));
        assertThrows(IllegalArgumentException.class, () -> DoubleMatrix.from((short[][]) null));
        assertThrows(IllegalArgumentException.class, () -> DoubleMatrix.from((char[][]) null));
        assertThrows(IllegalArgumentException.class, () -> DoubleMatrix.from(new byte[][] { null }));
        assertThrows(IllegalArgumentException.class, () -> DoubleMatrix.from(new short[][] { { 1 }, { 1, 2 } }));
        assertThrows(IllegalArgumentException.class, () -> DoubleMatrix.from(new char[][] { { 'a' }, { 'b', 'c' } }));

        // Chunk-packed 4-row-unrolled matrix-vector bitwise IEEE-754 parity (>2048 inner dim).
        final Random rng = new Random(88);
        for (final int[] dims : new int[][] { { 1, 3000 }, { 4, 3000 }, { 7, 5000 } }) {
            final int m = dims[0];
            final int k = dims[1];
            final double[][] lhs = new double[m][k];
            final double[][] rhs = new double[k][1];
            for (int i = 0; i < m; i++) {
                for (int t = 0; t < k; t++) {
                    lhs[i][t] = (rng.nextDouble() - 0.5d) * 1e6;
                }
            }
            for (int t = 0; t < k; t++) {
                rhs[t][0] = (rng.nextDouble() - 0.5d) * 1e6;
            }
            lhs[0][0] = 0.0d;
            rhs[0][0] = Double.POSITIVE_INFINITY; // 0 * Inf = NaN preserved

            final DoubleMatrix dmL = DoubleMatrix.wrap(lhs);
            final DoubleMatrix dmR = DoubleMatrix.wrap(rhs);
            for (final ParallelMode mode : new ParallelMode[] { ParallelMode.FORCE_OFF, ParallelMode.FORCE_ON }) {
                final DoubleMatrix prod = under(mode, () -> dmL.matrixMultiply(dmR));
                for (int i = 0; i < m; i++) {
                    double expected = 0.0d;
                    for (int t = 0; t < k; t++) {
                        expected += lhs[i][t] * rhs[t][0];
                    }
                    assertEquals(Double.doubleToRawLongBits(expected), Double.doubleToRawLongBits(prod.get(i, 0)));
                }
            }
        }

        // repeatElements preserves -0.0d sign bit for columnRepeats <= 8 and > 8!
        final DoubleMatrix signedZeros = DoubleMatrix.wrap(new double[][] { { -0.0d, 0.0d, 2.5d } });
        for (final int rep : new int[] { 3, 16 }) {
            final DoubleMatrix repeated = signedZeros.repeatElements(2, rep);
            for (int j = 0; j < rep; j++) {
                assertEquals(Double.doubleToRawLongBits(-0.0d), Double.doubleToRawLongBits(repeated.get(1, j)));
                assertEquals(Double.doubleToRawLongBits(0.0d), Double.doubleToRawLongBits(repeated.get(1, rep + j)));
                assertEquals(2.5d, repeated.get(1, 2 * rep + j));
            }
        }

        // unbox with nulls in sequential and parallel.
        final Matrix<Double> boxedWithNulls = Matrix.wrap(Double.class, new Double[][] { { 1.5d, null }, { null, -2.5d } });
        assertEquals(DoubleMatrix.wrap(new double[][] { { 1.5d, 0d }, { 0d, -2.5d } }), under(ParallelMode.FORCE_ON, () -> DoubleMatrix.unbox(boxedWithNulls)));
    }

    // ==================== 10. Typed-null Javadoc snippet compilation checks ====================

    @Test
    void typedNullJavadocExamplesCompileAndThrowIllegalArgumentException() {
        final BooleanMatrix bm = BooleanMatrix.wrap(new boolean[][] { { true } });
        final ByteMatrix bym = ByteMatrix.wrap(new byte[][] { { 1 } });
        final CharMatrix cm = CharMatrix.wrap(new char[][] { { 'a' } });
        final ShortMatrix sm = ShortMatrix.wrap(new short[][] { { 1 } });
        final IntMatrix im = IntMatrix.wrap(new int[][] { { 1 } });
        final LongMatrix lm = LongMatrix.wrap(new long[][] { { 1L } });
        final FloatMatrix fm = FloatMatrix.wrap(new float[][] { { 1f } });
        final DoubleMatrix dm = DoubleMatrix.wrap(new double[][] { { 1d } });
        final Matrix<String> om = Matrix.wrap(String.class, new String[][] { { "a" } });

        assertThrows(IllegalArgumentException.class, () -> bm.updateRow(0, (Throwables.BooleanUnaryOperator<RuntimeException>) null));
        assertThrows(IllegalArgumentException.class, () -> bym.updateRow(0, (Throwables.ByteUnaryOperator<RuntimeException>) null));
        assertThrows(IllegalArgumentException.class, () -> cm.updateRow(0, (Throwables.CharUnaryOperator<RuntimeException>) null));
        assertThrows(IllegalArgumentException.class, () -> sm.updateRow(0, (Throwables.ShortUnaryOperator<RuntimeException>) null));
        assertThrows(IllegalArgumentException.class, () -> im.updateRow(0, (Throwables.IntUnaryOperator<RuntimeException>) null));
        assertThrows(IllegalArgumentException.class, () -> lm.updateRow(0, (Throwables.LongUnaryOperator<RuntimeException>) null));
        assertThrows(IllegalArgumentException.class, () -> fm.updateRow(0, (Throwables.FloatUnaryOperator<RuntimeException>) null));
        assertThrows(IllegalArgumentException.class, () -> dm.updateRow(0, (Throwables.DoubleUnaryOperator<RuntimeException>) null));
        assertThrows(IllegalArgumentException.class, () -> om.updateRow(0, (Throwables.UnaryOperator<String, RuntimeException>) null));
        assertThrows(IllegalArgumentException.class, () -> om.map((Throwables.UnaryOperator<String, RuntimeException>) null));
    }

    // ==================== 11. Multi-chunk exact-add/sub cancellation & near-MAX_VALUE chunk-step safety ====================

    @Test
    void exactAddSubMultiChunkCancellationAndNearMaxValueBoundaryArithmetic() throws Exception {
        // 1. Multi-chunk execution (> 2 * 16,384 cols within a single band) for BOTH add and subtract across all 5 integral classes.
        final int cols = 40_000;
        final AtomicBoolean active = new AtomicBoolean(false);

        final byte[][] bL = new byte[1][cols];
        final byte[][] bR = new byte[1][cols];
        Arrays.fill(bL[0], (byte) 5);
        Arrays.fill(bR[0], (byte) 2);
        final byte[][] bAddOut = new byte[1][];
        final byte[][] bSubOut = new byte[1][];
        ByteMatrix.addOrSubtractExactBlock(bL, bR, false, bAddOut, cols, 0, 1, 0, cols, active);
        ByteMatrix.addOrSubtractExactBlock(bL, bR, true, bSubOut, cols, 0, 1, 0, cols, active);
        assertEquals((byte) 7, bAddOut[0][cols - 1]);
        assertEquals((byte) 3, bSubOut[0][cols - 1]);

        final char[][] cL = new char[1][cols];
        final char[][] cR = new char[1][cols];
        Arrays.fill(cL[0], (char) 10);
        Arrays.fill(cR[0], (char) 3);
        final char[][] cAddOut = new char[1][];
        final char[][] cSubOut = new char[1][];
        CharMatrix.addOrSubtractExactBlock(cL, cR, false, cAddOut, cols, 0, 1, 0, cols, active);
        CharMatrix.addOrSubtractExactBlock(cL, cR, true, cSubOut, cols, 0, 1, 0, cols, active);
        assertEquals((char) 13, cAddOut[0][cols - 1]);
        assertEquals((char) 7, cSubOut[0][cols - 1]);

        final short[][] sL = new short[1][cols];
        final short[][] sR = new short[1][cols];
        Arrays.fill(sL[0], (short) 20);
        Arrays.fill(sR[0], (short) 6);
        final short[][] sAddOut = new short[1][];
        final short[][] sSubOut = new short[1][];
        ShortMatrix.addOrSubtractExactBlock(sL, sR, false, sAddOut, cols, 0, 1, 0, cols, active);
        ShortMatrix.addOrSubtractExactBlock(sL, sR, true, sSubOut, cols, 0, 1, 0, cols, active);
        assertEquals((short) 26, sAddOut[0][cols - 1]);
        assertEquals((short) 14, sSubOut[0][cols - 1]);

        final int[][] iL = new int[1][cols];
        final int[][] iR = new int[1][cols];
        Arrays.fill(iL[0], 30);
        Arrays.fill(iR[0], 11);
        final int[][] iAddOut = new int[1][];
        final int[][] iSubOut = new int[1][];
        IntMatrix.addOrSubtractExactBlock(iL, iR, false, iAddOut, cols, 0, 1, 0, cols, active);
        IntMatrix.addOrSubtractExactBlock(iL, iR, true, iSubOut, cols, 0, 1, 0, cols, active);
        assertEquals(41, iAddOut[0][cols - 1]);
        assertEquals(19, iSubOut[0][cols - 1]);

        final long[][] lL = new long[1][cols];
        final long[][] lR = new long[1][cols];
        Arrays.fill(lL[0], 50L);
        Arrays.fill(lR[0], 17L);
        final long[][] lAddOut = new long[1][];
        final long[][] lSubOut = new long[1][];
        LongMatrix.addOrSubtractExactBlock(lL, lR, false, lAddOut, cols, 0, 1, 0, cols, active);
        LongMatrix.addOrSubtractExactBlock(lL, lR, true, lSubOut, cols, 0, 1, 0, cols, active);
        assertEquals(67L, lAddOut[0][cols - 1]);
        assertEquals(33L, lSubOut[0][cols - 1]);

        // 2. Deterministic (timing-independent, race-free) cancellation verification across all 5 integral matrix
        // classes and both add/subtract paths. Exercises: pre-entry cancellation, cancellation after 1 chunk,
        // after 2 chunks, before the final partial chunk (after 3 chunks), nonzero fromColumnIndex, exact preservation
        // of every computed cell before the boundary, zero writes after the boundary, and normal completion.
        final int cancelChunk = 16_384;
        final int bandSpan = 60_000; // 1 initial cell + 3 full chunks (49,152) + 1 partial chunk (10,847)
        final int totalCols = 65_000;
        final int offsetFromCol = 3_000;
        final int offsetToCol = offsetFromCol + bandSpan;

        final AtomicBoolean preCancelled = new AtomicBoolean(true);
        for (final boolean subtract : new boolean[] { false, true }) {
            final byte[][] bPreOut = new byte[1][];
            ByteMatrix.addOrSubtractExactBlock(bL, bR, subtract, bPreOut, cols, 0, 1, 0, cols, preCancelled);
            assertNull(bPreOut[0]);

            final char[][] cPreOut = new char[1][];
            CharMatrix.addOrSubtractExactBlock(cL, cR, subtract, cPreOut, cols, 0, 1, 0, cols, preCancelled);
            assertNull(cPreOut[0]);

            final short[][] sPreOut = new short[1][];
            ShortMatrix.addOrSubtractExactBlock(sL, sR, subtract, sPreOut, cols, 0, 1, 0, cols, preCancelled);
            assertNull(sPreOut[0]);

            final int[][] iPreOut = new int[1][];
            IntMatrix.addOrSubtractExactBlock(iL, iR, subtract, iPreOut, cols, 0, 1, 0, cols, preCancelled);
            assertNull(iPreOut[0]);

            final long[][] lPreOut = new long[1][];
            LongMatrix.addOrSubtractExactBlock(lL, lR, subtract, lPreOut, cols, 0, 1, 0, cols, preCancelled);
            assertNull(lPreOut[0]);
        }

        // ByteMatrix deterministic chunk cancellation (add & subtract)
        {
            final byte[][] left = new byte[1][totalCols];
            final byte[][] right = new byte[1][totalCols];
            for (int j = 0; j < totalCols; j++) {
                left[0][j] = (byte) ((j % 7) + 10);
                right[0][j] = (byte) ((j % 5) + 1);
            }
            for (final boolean subtract : new boolean[] { false, true }) {
                for (final int completedChunks : new int[] { 0, 1, 2, 3, -1 }) {
                    final byte[][] out = new byte[1][];
                    final AtomicBoolean flag = new AtomicBoolean(false);
                    final BooleanSupplier supplier = completedChunks < 0 ? flag::get : cancelOnCheck(flag, completedChunks + 1);
                    ByteMatrix.addOrSubtractExactBlock(left, right, subtract, out, bandSpan, 0, 1, 0, bandSpan, flag, supplier);
                    if (completedChunks == 0) {
                        assertNull(out[0]);
                    } else {
                        final int writtenEnd = completedChunks < 0 ? bandSpan : 1 + completedChunks * cancelChunk;
                        for (int j = 0; j < writtenEnd; j++) {
                            final byte expected = (byte) (subtract ? left[0][j] - right[0][j] : left[0][j] + right[0][j]);
                            assertEquals(expected, out[0][j]);
                        }
                        for (int j = writtenEnd; j < bandSpan; j++) {
                            assertEquals((byte) 0, out[0][j]);
                        }
                    }
                }
                // Nonzero starting column with cancellation after 1 completed chunk
                final byte[][] offOut = new byte[1][];
                final AtomicBoolean offFlag = new AtomicBoolean(false);
                ByteMatrix.addOrSubtractExactBlock(left, right, subtract, offOut, totalCols, 0, 1, offsetFromCol, offsetToCol, offFlag,
                        cancelOnCheck(offFlag, 2));
                final int writtenEnd = offsetFromCol + 1 + cancelChunk;
                for (int j = 0; j < offsetFromCol; j++) {
                    assertEquals((byte) 0, offOut[0][j]);
                }
                for (int j = offsetFromCol; j < writtenEnd; j++) {
                    final byte expected = (byte) (subtract ? left[0][j] - right[0][j] : left[0][j] + right[0][j]);
                    assertEquals(expected, offOut[0][j]);
                }
                for (int j = writtenEnd; j < totalCols; j++) {
                    assertEquals((byte) 0, offOut[0][j]);
                }
            }
        }

        // CharMatrix deterministic chunk cancellation (add & subtract)
        {
            final char[][] left = new char[1][totalCols];
            final char[][] right = new char[1][totalCols];
            for (int j = 0; j < totalCols; j++) {
                left[0][j] = (char) ((j % 7) + 20);
                right[0][j] = (char) ((j % 5) + 1);
            }
            for (final boolean subtract : new boolean[] { false, true }) {
                for (final int completedChunks : new int[] { 0, 1, 2, 3, -1 }) {
                    final char[][] out = new char[1][];
                    final AtomicBoolean flag = new AtomicBoolean(false);
                    final BooleanSupplier supplier = completedChunks < 0 ? flag::get : cancelOnCheck(flag, completedChunks + 1);
                    CharMatrix.addOrSubtractExactBlock(left, right, subtract, out, bandSpan, 0, 1, 0, bandSpan, flag, supplier);
                    if (completedChunks == 0) {
                        assertNull(out[0]);
                    } else {
                        final int writtenEnd = completedChunks < 0 ? bandSpan : 1 + completedChunks * cancelChunk;
                        for (int j = 0; j < writtenEnd; j++) {
                            final char expected = (char) (subtract ? left[0][j] - right[0][j] : left[0][j] + right[0][j]);
                            assertEquals(expected, out[0][j]);
                        }
                        for (int j = writtenEnd; j < bandSpan; j++) {
                            assertEquals((char) 0, out[0][j]);
                        }
                    }
                }
                final char[][] offOut = new char[1][];
                final AtomicBoolean offFlag = new AtomicBoolean(false);
                CharMatrix.addOrSubtractExactBlock(left, right, subtract, offOut, totalCols, 0, 1, offsetFromCol, offsetToCol, offFlag,
                        cancelOnCheck(offFlag, 2));
                final int writtenEnd = offsetFromCol + 1 + cancelChunk;
                for (int j = 0; j < offsetFromCol; j++) {
                    assertEquals((char) 0, offOut[0][j]);
                }
                for (int j = offsetFromCol; j < writtenEnd; j++) {
                    final char expected = (char) (subtract ? left[0][j] - right[0][j] : left[0][j] + right[0][j]);
                    assertEquals(expected, offOut[0][j]);
                }
                for (int j = writtenEnd; j < totalCols; j++) {
                    assertEquals((char) 0, offOut[0][j]);
                }
            }
        }

        // ShortMatrix deterministic chunk cancellation (add & subtract)
        {
            final short[][] left = new short[1][totalCols];
            final short[][] right = new short[1][totalCols];
            for (int j = 0; j < totalCols; j++) {
                left[0][j] = (short) ((j % 7) + 30);
                right[0][j] = (short) ((j % 5) + 1);
            }
            for (final boolean subtract : new boolean[] { false, true }) {
                for (final int completedChunks : new int[] { 0, 1, 2, 3, -1 }) {
                    final short[][] out = new short[1][];
                    final AtomicBoolean flag = new AtomicBoolean(false);
                    final BooleanSupplier supplier = completedChunks < 0 ? flag::get : cancelOnCheck(flag, completedChunks + 1);
                    ShortMatrix.addOrSubtractExactBlock(left, right, subtract, out, bandSpan, 0, 1, 0, bandSpan, flag, supplier);
                    if (completedChunks == 0) {
                        assertNull(out[0]);
                    } else {
                        final int writtenEnd = completedChunks < 0 ? bandSpan : 1 + completedChunks * cancelChunk;
                        for (int j = 0; j < writtenEnd; j++) {
                            final short expected = (short) (subtract ? left[0][j] - right[0][j] : left[0][j] + right[0][j]);
                            assertEquals(expected, out[0][j]);
                        }
                        for (int j = writtenEnd; j < bandSpan; j++) {
                            assertEquals((short) 0, out[0][j]);
                        }
                    }
                }
                final short[][] offOut = new short[1][];
                final AtomicBoolean offFlag = new AtomicBoolean(false);
                ShortMatrix.addOrSubtractExactBlock(left, right, subtract, offOut, totalCols, 0, 1, offsetFromCol, offsetToCol, offFlag,
                        cancelOnCheck(offFlag, 2));
                final int writtenEnd = offsetFromCol + 1 + cancelChunk;
                for (int j = 0; j < offsetFromCol; j++) {
                    assertEquals((short) 0, offOut[0][j]);
                }
                for (int j = offsetFromCol; j < writtenEnd; j++) {
                    final short expected = (short) (subtract ? left[0][j] - right[0][j] : left[0][j] + right[0][j]);
                    assertEquals(expected, offOut[0][j]);
                }
                for (int j = writtenEnd; j < totalCols; j++) {
                    assertEquals((short) 0, offOut[0][j]);
                }
            }
        }

        // IntMatrix deterministic chunk cancellation (add & subtract)
        {
            final int[][] left = new int[1][totalCols];
            final int[][] right = new int[1][totalCols];
            for (int j = 0; j < totalCols; j++) {
                left[0][j] = (j % 7) + 40;
                right[0][j] = (j % 5) + 1;
            }
            for (final boolean subtract : new boolean[] { false, true }) {
                for (final int completedChunks : new int[] { 0, 1, 2, 3, -1 }) {
                    final int[][] out = new int[1][];
                    final AtomicBoolean flag = new AtomicBoolean(false);
                    final BooleanSupplier supplier = completedChunks < 0 ? flag::get : cancelOnCheck(flag, completedChunks + 1);
                    IntMatrix.addOrSubtractExactBlock(left, right, subtract, out, bandSpan, 0, 1, 0, bandSpan, flag, supplier);
                    if (completedChunks == 0) {
                        assertNull(out[0]);
                    } else {
                        final int writtenEnd = completedChunks < 0 ? bandSpan : 1 + completedChunks * cancelChunk;
                        for (int j = 0; j < writtenEnd; j++) {
                            final int expected = subtract ? left[0][j] - right[0][j] : left[0][j] + right[0][j];
                            assertEquals(expected, out[0][j]);
                        }
                        for (int j = writtenEnd; j < bandSpan; j++) {
                            assertEquals(0, out[0][j]);
                        }
                    }
                }
                final int[][] offOut = new int[1][];
                final AtomicBoolean offFlag = new AtomicBoolean(false);
                IntMatrix.addOrSubtractExactBlock(left, right, subtract, offOut, totalCols, 0, 1, offsetFromCol, offsetToCol, offFlag,
                        cancelOnCheck(offFlag, 2));
                final int writtenEnd = offsetFromCol + 1 + cancelChunk;
                for (int j = 0; j < offsetFromCol; j++) {
                    assertEquals(0, offOut[0][j]);
                }
                for (int j = offsetFromCol; j < writtenEnd; j++) {
                    final int expected = subtract ? left[0][j] - right[0][j] : left[0][j] + right[0][j];
                    assertEquals(expected, offOut[0][j]);
                }
                for (int j = writtenEnd; j < totalCols; j++) {
                    assertEquals(0, offOut[0][j]);
                }
            }
        }

        // LongMatrix deterministic chunk cancellation (add & subtract)
        {
            final long[][] left = new long[1][totalCols];
            final long[][] right = new long[1][totalCols];
            for (int j = 0; j < totalCols; j++) {
                left[0][j] = (j % 7) + 50L;
                right[0][j] = (j % 5) + 1L;
            }
            for (final boolean subtract : new boolean[] { false, true }) {
                for (final int completedChunks : new int[] { 0, 1, 2, 3, -1 }) {
                    final long[][] out = new long[1][];
                    final AtomicBoolean flag = new AtomicBoolean(false);
                    final BooleanSupplier supplier = completedChunks < 0 ? flag::get : cancelOnCheck(flag, completedChunks + 1);
                    LongMatrix.addOrSubtractExactBlock(left, right, subtract, out, bandSpan, 0, 1, 0, bandSpan, flag, supplier);
                    if (completedChunks == 0) {
                        assertNull(out[0]);
                    } else {
                        final int writtenEnd = completedChunks < 0 ? bandSpan : 1 + completedChunks * cancelChunk;
                        for (int j = 0; j < writtenEnd; j++) {
                            final long expected = subtract ? left[0][j] - right[0][j] : left[0][j] + right[0][j];
                            assertEquals(expected, out[0][j]);
                        }
                        for (int j = writtenEnd; j < bandSpan; j++) {
                            assertEquals(0L, out[0][j]);
                        }
                    }
                }
                final long[][] offOut = new long[1][];
                final AtomicBoolean offFlag = new AtomicBoolean(false);
                LongMatrix.addOrSubtractExactBlock(left, right, subtract, offOut, totalCols, 0, 1, offsetFromCol, offsetToCol, offFlag,
                        cancelOnCheck(offFlag, 2));
                final int writtenEnd = offsetFromCol + 1 + cancelChunk;
                for (int j = 0; j < offsetFromCol; j++) {
                    assertEquals(0L, offOut[0][j]);
                }
                for (int j = offsetFromCol; j < writtenEnd; j++) {
                    final long expected = subtract ? left[0][j] - right[0][j] : left[0][j] + right[0][j];
                    assertEquals(expected, offOut[0][j]);
                }
                for (int j = writtenEnd; j < totalCols; j++) {
                    assertEquals(0L, offOut[0][j]);
                }
            }
        }

        // 3. Direct boundary checks on production Matrices.nextChunkEnd (shared by all 6 checkChunk/cancelChunk loops
        // and all 6 packed matrix-vector loops) near Integer.MAX_VALUE, plus end-to-end verification through
        // Matrices.forEachBlockInParallel(1, Integer.MAX_VALUE - 8, ...).
        assertEquals(4096, Matrices.nextChunkEnd(0, Integer.MAX_VALUE, 4096));
        assertEquals(Integer.MAX_VALUE - 1, Matrices.nextChunkEnd(Integer.MAX_VALUE - 4097, Integer.MAX_VALUE, 4096));
        assertEquals(Integer.MAX_VALUE, Matrices.nextChunkEnd(Integer.MAX_VALUE - 4096, Integer.MAX_VALUE, 4096));
        assertEquals(Integer.MAX_VALUE, Matrices.nextChunkEnd(Integer.MAX_VALUE - 4095, Integer.MAX_VALUE, 4096));
        assertEquals(Integer.MAX_VALUE, Matrices.nextChunkEnd(Integer.MAX_VALUE - 1, Integer.MAX_VALUE, 16384));

        final int nearMaxCols = Integer.MAX_VALUE - 8;
        for (final int chunk : new int[] { 4096, 16384 }) {
            final AtomicLong totalCovered = new AtomicLong();
            Matrices.forEachBlockInParallel(1, nearMaxCols, Byte.BYTES, (fromRow, toRow, fromCol, toCol) -> {
                assertEquals(0, fromRow);
                assertEquals(1, toRow);
                long bandSum = 0L;
                for (int j0 = fromCol; j0 < toCol;) {
                    final int jEnd = Matrices.nextChunkEnd(j0, toCol, chunk);
                    assertTrue(j0 >= 0 && jEnd > j0 && jEnd <= toCol, "Overflow in chunk bounds: j0=" + j0 + ", jEnd=" + jEnd);
                    bandSum += (long) jEnd - j0;
                    j0 = jEnd;
                }
                totalCovered.addAndGet(bandSum);
            });
            assertEquals((long) nearMaxCols, totalCovered.get());
        }

        // 4. Packed matrix-vector chunk progression using production Matrices.nextChunkEnd near Integer.MAX_VALUE:
        // verifies the tail iterations terminate cleanly at k0 == innerCount with zero int wraparound.
        for (final int packSize : new int[] { 2048, 4096 }) {
            for (final int innerCount : new int[] { Integer.MAX_VALUE, Integer.MAX_VALUE - 1, Integer.MAX_VALUE - 100 }) {
                final int start = innerCount - 3 * packSize - 7;
                long processed = 0L;
                int k0 = start;
                while (k0 < innerCount) {
                    final int kEnd = Matrices.nextChunkEnd(k0, innerCount, packSize);
                    final int len = kEnd - k0;
                    assertTrue(len > 0 && len <= packSize);
                    assertTrue(k0 >= 0 && kEnd > k0 && kEnd <= innerCount);
                    processed += len;
                    k0 = kEnd;
                }
                assertEquals(innerCount, k0);
                assertEquals((long) innerCount - start, processed);
            }
        }
    }

    private static BooleanSupplier cancelOnCheck(final AtomicBoolean flag, final int triggerCheck) {
        final AtomicInteger checks = new AtomicInteger();
        return () -> {
            if (checks.incrementAndGet() >= triggerCheck) {
                flag.set(true);
            }
            return flag.get();
        };
    }

    private static void assertDoubleMatricesEqualByLongBits(final DoubleMatrix expected, final DoubleMatrix actual) {
        assertEquals(expected.rowCount(), actual.rowCount());
        assertEquals(expected.columnCount(), actual.columnCount());
        for (int i = 0; i < expected.rowCount(); i++) {
            for (int j = 0; j < expected.columnCount(); j++) {
                final double e = expected.get(i, j);
                final double a = actual.get(i, j);
                if (Double.isNaN(e)) {
                    assertTrue(Double.isNaN(a), "Expected NaN at (" + i + "," + j + "), got " + a);
                } else {
                    assertEquals(Double.doubleToRawLongBits(e), Double.doubleToRawLongBits(a),
                            "Bit mismatch at (" + i + "," + j + "): expected " + e + " got " + a);
                }
            }
        }
    }
}
